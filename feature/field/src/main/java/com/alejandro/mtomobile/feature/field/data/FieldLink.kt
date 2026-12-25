package com.alejandro.mtomobile.feature.field.data

import androidx.room.withTransaction
import com.alejandro.mtofield.grpc.v1.ClearOfTrack
import com.alejandro.mtofield.grpc.v1.CommandAck
import com.alejandro.mtofield.grpc.v1.DefectSeverity
import com.alejandro.mtofield.grpc.v1.EventResult
import com.alejandro.mtofield.grpc.v1.FieldCommand
import com.alejandro.mtofield.grpc.v1.FieldServiceGrpcKt
import com.alejandro.mtofield.grpc.v1.Heartbeat
import com.alejandro.mtofield.grpc.v1.Join
import com.alejandro.mtofield.grpc.v1.InlineDefect
import com.alejandro.mtofield.grpc.v1.TaskCompleted
import com.alejandro.mtofield.grpc.v1.TaskStarted
import com.alejandro.mtofield.grpc.v1.TeamMessage
import com.alejandro.mtomobile.core.auth.AccessToken
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.database.FieldCommandEntity
import com.alejandro.mtomobile.core.database.FieldDeviceEntity
import com.alejandro.mtomobile.core.database.FieldEventEntity
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.alejandro.mtomobile.core.database.TaskCompletion
import com.alejandro.mtomobile.core.database.TaskEventChannel
import com.alejandro.mtomobile.core.database.TaskEventDraft
import com.alejandro.mtomobile.core.database.TaskEventOutcomes
import com.google.protobuf.Timestamp
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Dónde está mto-field: es gRPC y no va por el gateway. */
data class FieldConfig(val host: String, val port: Int, val tls: Boolean)

/** El canal gRPC hacia mto-field. En los tests, uno en proceso. */
fun interface FieldChannelFactory {
    fun create(): ManagedChannel
}

/** Los tiempos del enlace. El latido, cada 10 s: el servidor da a un equipo por callado a los 30 y por desconectado a los 60. */
data class FieldTimings(
    val heartbeat: Long = 10_000,
    val retryMin: Long = 1_000,
    val retryMax: Long = 15_000,
    val possessionRetry: Long = 15_000,
    /** Lo que espera una llamada del supervisor (abrir, cerrar, una orden) antes de darla por no contestada. */
    val unaryTimeout: Long = 10_000,
    /** Cada cuánto se reintenta una orden del supervisor que no llegó. */
    val orderRetry: Long = 2_000,
    /** Lo que vive una orden sin emitir: pasado esto no sale sola, porque un desalojo que llega tarde es otra orden. */
    val orderTtl: Long = 120_000,
)

/** Lo que el dispositivo cuenta de sí en cada latido. */
fun interface FieldDeviceInfo {
    fun batteryPct(): Int
}

/** Una orden nueva ha llegado: quien lo oye avisa a la persona (un desalojo, con todo el ruido que pueda). */
fun interface FieldAlerts {
    fun onCommand(command: FieldCommandEntity)
}

/** El enlace vive mientras se está en un corte: quien lo oye mantiene la aplicación despierta (un servicio en primer plano). */
interface FieldPresence {
    fun onJoined()
    fun onLeft()
}

enum class FieldWait { CONNECTING, NO_NETWORK, NO_POSSESSION }

enum class FieldStop { POSSESSION_CLOSED, TEAM_NOT_ALLOWED, DEVICE_NOT_YOURS, SUPERSEDED, NOT_ALLOWED, SIGNED_OUT }

sealed interface FieldLinkState {
    data object Idle : FieldLinkState
    /** Aún no hay canal: conectando, sin cobertura, o el supervisor todavía no ha abierto el corte. Se sigue intentando solo. */
    data class Waiting(val why: FieldWait) : FieldLinkState
    data object Live : FieldLinkState
    /** Se acabó y no se reintenta: el corte se cerró, o el servicio dijo que no. */
    data class Stopped(val why: FieldStop) : FieldLinkState
}

object FieldKinds {
    const val EVACUATE = "EVACUATE"
    const val MESSAGE = "MESSAGE"
    const val WINDOW = "WINDOW"
    const val ACK = "ACK"
    const val CLEAR_OF_TRACK = "CLEAR_OF_TRACK"
    const val TASK_STARTED = "TASK_STARTED"
    const val TASK_COMPLETED = "TASK_COMPLETED"
    /** Una tarea que el canal no llevó y volvió a la cola de mantenimiento. */
    const val RETURNED = "RETURNED"
    const val PENDING = "PENDING"
    const val APPLIED = "APPLIED"
    const val REJECTED = "REJECTED"
}

/** El token en la cabecera de una llamada a mto-field. */
internal fun fieldHeaders(token: String): Metadata =
    Metadata().apply { put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer $token") }

/**
 * El canal en vivo del dispositivo con el supervisor del corte (`TeamChannel` de mto-field): un stream para toda
 * la noche, por el que suben los latidos, los acuses y el «fuera de vía», y bajan las órdenes.
 *
 * Lo que no se rompe:
 * - **Lo que el dispositivo dice se guarda antes de mandarse**, con su secuencia, que nunca retrocede. Lo que el
 *   servicio no ha confirmado se vuelve a mandar al reanudar: él descarta lo repetido por `(dispositivo, secuencia)`.
 * - **Ninguna orden se pierde ni se repite**: cada una se guarda con la marca `lastCommandSequence` en la misma
 *   transacción, y al reanudar el `Join` dice por dónde se iba; el servicio reenvía lo de después.
 * - **Un corte de red no es el final**: se reintenta solo, con espera creciente. Solo paran que el corte se cierre
 *   o un no del servicio (otro equipo, el dispositivo es de otra persona, otro stream del mismo dispositivo).
 * - **Un stream muere con su token**: `UNAUTHENTICATED` es pedir otro token y volver a entrar.
 * - **Una tarea va por aquí solo mientras el dispositivo está en el corte de su turno** ([offer]): la cola de
 *   mantenimiento se la ofrece, y si el canal se la queda, `mto-field` la pasa a mantenimiento. Lo que el canal no
 *   sabe llevar (el material, el checklist) sigue por la API. Lo que el servicio rechaza, y lo que quedó sin llevar
 *   cuando el corte se acaba o la persona sale, vuelve a la cola de mantenimiento ([TaskEventOutcomes]).
 * - **Lo atrasado con tareas sube por `SyncBufferedEvents`, en orden**, antes de seguir en vivo: por el canal vivo
 *   el servicio no admite una tarea con algo sin subir por debajo (`BACKLOG_PENDING`).
 */
@Singleton
class FieldLink @Inject constructor(
    private val database: MtoDatabase,
    private val channels: FieldChannelFactory,
    private val sessions: SessionManager,
    private val clock: Clock,
    private val alerts: FieldAlerts,
    private val presence: FieldPresence,
    private val device: FieldDeviceInfo,
    private val timings: FieldTimings,
    /** La cola de mantenimiento, a la que vuelve una tarea que el canal no lleva. Perezosa: ella también conoce este canal. */
    private val outcomes: Provider<TaskEventOutcomes>,
    @param:ApplicationScope private val scope: CoroutineScope,
) : TaskEventChannel {
    private val dao get() = database.fieldDao()

    /** El servicio dijo que le falta algo por debajo de una tarea (`BACKLOG_PENDING`): desde entonces las tareas suben por `SyncBufferedEvents`. */
    @Volatile
    private var gapped = false
    private val lifecycle = Mutex()
    private var job: Job? = null

    private val _state = MutableStateFlow<FieldLinkState>(FieldLinkState.Idle)
    val state: StateFlow<FieldLinkState> = _state.asStateFlow()

    /** El kp que la persona dice, para el próximo latido. Vacío, no se dice. */
    private val kp = MutableStateFlow("")

    fun reportKp(value: String) {
        kp.value = value.trim().replace(',', '.')
    }

    /** Entra en el corte de un turno. Si ya se estuvo en él, reanuda por donde iba. */
    suspend fun join(shiftId: String, shiftCode: String) = lifecycle.withLock {
        job?.cancelAndJoin()
        dao.activate(shiftId, shiftCode)
        deviceId()
        start(shiftId)
    }

    /** Vuelve al corte en el que se estaba, si la aplicación se reinició en medio. */
    suspend fun resume() = lifecycle.withLock {
        if (job?.isActive == true) return@withLock
        val active = dao.activeSession().first() ?: return@withLock
        start(active.shiftId)
    }

    /**
     * En qué vehículo del turno va el dispositivo y en qué vía está. El vehículo viaja en el `Join`, así que
     * cambiarlo con el canal abierto es volver a entrar; la vía viaja en cada latido.
     */
    suspend fun travelIn(shiftId: String, vehicleId: String?, trackId: Long?) = lifecycle.withLock {
        val session = dao.sessionOnce(shiftId) ?: return@withLock
        val vehicle = vehicleId?.takeIf(String::isNotBlank)
        if (session.vehicleId == vehicle && session.trackId == trackId) return@withLock
        dao.saveSession(session.copy(vehicleId = vehicle, trackId = trackId, vehicleRefused = false))
        if (session.vehicleId != vehicle && session.active && job?.isActive == true) {
            job?.cancelAndJoin()
            start(shiftId)
        }
    }

    /** Sale del corte por decisión de la persona. Lo guardado se queda: puede volver a entrar. */
    suspend fun leave() = lifecycle.withLock {
        job?.cancelAndJoin()
        job = null
        val shiftId = dao.activeSession().first()?.shiftId
        dao.deactivateSessions()
        shiftId?.let { returnTasks(it) }
        _state.value = FieldLinkState.Idle
        presence.onLeft()
    }

    private fun start(shiftId: String) {
        _state.value = FieldLinkState.Waiting(FieldWait.CONNECTING)
        presence.onJoined()
        job = scope.launch { run(shiftId) }
    }

    // ---- lo que dice la persona

    /** Acusa una orden: «recibido» o «no puedo», una vez. Se guarda aquí y sale en cuanto haya canal. */
    suspend fun acknowledge(commandId: String, accepted: Boolean, reason: String?) = database.withTransaction {
        val command = dao.command(commandId)?.takeIf { it.accepted == null } ?: return@withTransaction
        dao.insertEvent(
            FieldEventEntity(
                sequence = nextSequence(), shiftId = command.shiftId, kind = FieldKinds.ACK, commandId = commandId, accepted = accepted,
                reason = reason?.trim()?.takeIf(String::isNotEmpty), occurredAt = clock.millis(),
            ),
        )
        dao.answerCommand(commandId, accepted)
    }

    /** El equipo está fuera de la vía. */
    suspend fun clearOfTrack(earthingRemoved: Boolean) = database.withTransaction {
        val session = dao.activeSession().first()?.takeIf { !it.clearOfTrack } ?: return@withTransaction
        dao.insertEvent(
            FieldEventEntity(sequence = nextSequence(), shiftId = session.shiftId, kind = FieldKinds.CLEAR_OF_TRACK, earthingRemoved = earthingRemoved, occurredAt = clock.millis()),
        )
        dao.saveSession(session.copy(clearOfTrack = true))
    }

    /**
     * Una tarea iniciada o completada que la cola de mantenimiento ofrece al canal. Se la queda solo con el
     * dispositivo dentro del corte de ese turno; se guarda con su secuencia, como un acuse, y sale en cuanto haya canal.
     */
    override suspend fun offer(draft: TaskEventDraft): Boolean = database.withTransaction {
        dao.sessionOnce(draft.shiftId)?.takeIf { it.active && it.possessionId != null } ?: return@withTransaction false
        // Ofrecida dos veces (la aplicación se cerró entre guardarla aquí y quitarla de su cola): una sola vez en el canal.
        if (dao.eventsOfOperation(draft.operationId) > 0) return@withTransaction true
        dao.insertEvent(
            FieldEventEntity(
                sequence = nextSequence(), shiftId = draft.shiftId, kind = if (draft.completion == null) FieldKinds.TASK_STARTED else FieldKinds.TASK_COMPLETED,
                occurredAt = draft.occurredAt, orderId = draft.orderId, taskId = draft.taskId, detail = draft.completion?.let(::encode), origin = draft.origin,
                operationId = draft.operationId,
            ),
        )
        true
    }

    /** El canal se acaba para este turno: las tareas que no llegó a llevar vuelven a la cola de mantenimiento, en la misma transacción. */
    private suspend fun returnTasks(shiftId: String) = database.withTransaction {
        dao.pendingTaskEvents(shiftId).forEach { event ->
            dao.resolveEvent(event.sequence, FieldKinds.RETURNED, null)
            outcomes.get().returned(shiftId, event.orderId.orEmpty(), event.taskId.orEmpty(), event.origin.orEmpty(), null)
        }
    }

    private fun encode(completion: TaskCompletion): String = JSONObject().apply {
        put("notes", completion.notes ?: JSONObject.NULL)
        put("workComplete", completion.workComplete)
        put("defects", JSONArray().apply { completion.defects.forEach { put(JSONObject().put("severity", it.severity).put("description", it.description)) } })
    }.toString()

    private suspend fun nextSequence(): Long = dao.takeSequence { UUID.randomUUID().toString() }

    private suspend fun deviceId(): String = database.withTransaction {
        dao.device()?.deviceId ?: UUID.randomUUID().toString().also { dao.saveDevice(FieldDeviceEntity(deviceId = it, nextSequence = 1)) }
    }

    // ---- el canal

    private suspend fun run(shiftId: String) {
        val channel = channels.create()
        try {
            var wait = timings.retryMin
            var unauthenticated = 0
            var rejected: String? = null
            while (true) {
                val token = when (val access = sessions.accessToken(rejected)) {
                    is AccessToken.Available -> access.value
                    // Sin cobertura ni para renovar el token: como cualquier corte de red.
                    is AccessToken.Unreachable -> {
                        _state.value = FieldLinkState.Waiting(FieldWait.NO_NETWORK)
                        delay(wait)
                        wait = (wait * 2).coerceAtMost(timings.retryMax)
                        continue
                    }
                    AccessToken.SignedOut -> return stop(shiftId, FieldStop.SIGNED_OUT)
                }
                try {
                    stream(channel, shiftId, token) {
                        wait = timings.retryMin
                        unauthenticated = 0
                    }
                    // El servicio cerró el stream sin error: el corte se cerró.
                    return stop(shiftId, FieldStop.POSSESSION_CLOSED)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val status = Status.fromThrowable(e)
                    val reason = reasonOf(status, Status.trailersFromThrowable(e))
                    when {
                        status.code == Status.Code.UNAUTHENTICATED -> {
                            // El token caducó bajo el stream (o al abrirlo): otro, y a reanudar. Si ni el nuevo vale, se acabó.
                            if (++unauthenticated > MAX_UNAUTHENTICATED) return stop(shiftId, FieldStop.SIGNED_OUT)
                            rejected = token
                            // Mientras se pide otro token no hay stream: no se dice «en vivo» de uno que ya murió.
                            _state.value = FieldLinkState.Waiting(FieldWait.CONNECTING)
                            delay(timings.retryMin)
                        }
                        status.code == Status.Code.PERMISSION_DENIED -> return stop(shiftId, 
                            when (reason) {
                                TEAM_NOT_ALLOWED -> FieldStop.TEAM_NOT_ALLOWED
                                DEVICE_NOT_YOURS -> FieldStop.DEVICE_NOT_YOURS
                                else -> FieldStop.NOT_ALLOWED
                            },
                        )
                        status.code == Status.Code.ABORTED -> return stop(shiftId, FieldStop.SUPERSEDED)
                        status.code == Status.Code.FAILED_PRECONDITION -> {
                            // El turno no está en un corte abierto. Si ya se estuvo dentro, es que se cerró; si no, aún no lo han abierto.
                            val wasIn = dao.sessionOnce(shiftId)?.possessionId != null
                            if (wasIn || reason != SHIFT_NOT_IN_OPEN_POSSESSION) return stop(shiftId, FieldStop.POSSESSION_CLOSED)
                            _state.value = FieldLinkState.Waiting(FieldWait.NO_POSSESSION)
                            delay(timings.possessionRetry)
                        }
                        else -> {
                            _state.value = FieldLinkState.Waiting(FieldWait.NO_NETWORK)
                            delay(wait)
                            wait = (wait * 2).coerceAtMost(timings.retryMax)
                        }
                    }
                }
            }
        } finally {
            channel.shutdownNow()
        }
    }

    private suspend fun stop(shiftId: String, why: FieldStop) {
        dao.deactivateSessions()
        returnTasks(shiftId)
        // Un corte cerrado no vuelve: si el turno entra en otro, es otro corte, con su numeración de órdenes desde el principio.
        if (why == FieldStop.POSSESSION_CLOSED) dao.forgetPossession(shiftId)
        _state.value = FieldLinkState.Stopped(why)
        presence.onLeft()
    }

    /** Un stream, de su `Join` a su final. Vuelve sin error solo si el servicio lo cierra (el corte se cerró). */
    private suspend fun stream(channel: ManagedChannel, shiftId: String, token: String, onWelcome: () -> Unit) = coroutineScope {
        val deviceId = deviceId()
        val session = dao.sessionOnce(shiftId) ?: return@coroutineScope
        val outgoing = Channel<TeamMessage>(Channel.UNLIMITED)
        outgoing.send(
            message(deviceId, 0, clock.millis()).setJoin(
                Join.newBuilder().setShiftId(shiftId).setLastCommandSequence(session.lastCommandSequence).setVehicleId(session.vehicleId.orEmpty()),
            ).build(),
        )
        // Lo atrasado es lo que ya estaba sin subir al abrir este stream; lo que se diga después va en vivo, detrás.
        val behind = dao.pendingEventsOnce(shiftId).mapTo(HashSet()) { it.sequence }
        val welcomed = CompletableDeferred<Unit>()
        val headers = fieldHeaders(token)
        val stub = FieldServiceGrpcKt.FieldServiceCoroutineStub(channel)
        val sender = launch {
            welcomed.await()
            launch {
                while (true) {
                    // La vía se lee en cada latido: la persona puede cambiarla sin volver a entrar. Sin ella, 0: la única del turno.
                    val trackId = dao.sessionOnce(shiftId)?.trackId ?: 0L
                    outgoing.send(
                        message(deviceId, 0, clock.millis())
                            .setHeartbeat(Heartbeat.newBuilder().setKp(kp.value).setBatteryPct(device.batteryPct()).setTrackId(trackId)).build(),
                    )
                    delay(timings.heartbeat)
                }
            }
            // Lo atrasado: lo que quedó sin subir antes de este stream. Si trae tareas, sube primero por
            // `SyncBufferedEvents`, en orden: en vivo el servicio no admite una tarea con algo sin subir por debajo.
            dao.pendingEventsOnce(shiftId).filter { it.sequence in behind }.let { backlog ->
                if (backlog.any { it.taskId != null }) upload(stub, headers, deviceId, shiftId, backlog)
            }
            // Lo que el servicio aún no ha confirmado, en su orden; cada evento, una vez por stream.
            val sent = HashSet<Long>()
            dao.pendingEvents(shiftId).collect { events ->
                val fresh = events.filter { it.sequence !in sent }
                // El servicio dijo que le falta algo por debajo que este dispositivo ya no va a subir: las tareas siguen por la subida, que admite el hueco.
                if (gapped && fresh.any { it.taskId != null }) {
                    upload(stub, headers, deviceId, shiftId, fresh)
                } else {
                    fresh.forEach { sent.add(it.sequence); outgoing.send(it.toMessage(deviceId)) }
                }
            }
        }
        stub.teamChannel(outgoing.consumeAsFlow(), headers).collect { command ->
            apply(shiftId, command)?.let(alerts::onCommand)
            if (command.hasWelcome()) {
                onWelcome()
                _state.value = FieldLinkState.Live
                welcomed.complete(Unit)
            }
        }
        sender.cancel()
    }

    /**
     * Sube eventos por `SyncBufferedEvents`: su `Join` y después cada uno, en orden creciente. Si acaba sin error, el
     * servicio los tiene todos (guardados, repetidos o rechazados): dejan de estar por subir, y el resultado de cada
     * uno llega por el canal, como el de cualquier evento.
     */
    private suspend fun upload(stub: FieldServiceGrpcKt.FieldServiceCoroutineStub, headers: Metadata, deviceId: String, shiftId: String, events: List<FieldEventEntity>) {
        stub.syncBufferedEvents(
            flow {
                emit(message(deviceId, 0, clock.millis()).setJoin(Join.newBuilder().setShiftId(shiftId)).build())
                events.forEach { emit(it.toMessage(deviceId)) }
            },
            headers,
        )
        database.withTransaction { events.forEach { dao.markStoredOne(it.sequence) } }
    }

    /** Guarda una orden con su marca, en una transacción. Devuelve la que hay que avisar: una nueva de las que se enseñan. */
    private suspend fun apply(shiftId: String, command: FieldCommand): FieldCommandEntity? {
        val after = ArrayList<suspend () -> Unit>()
        val shown = store(shiftId, command, after)
        after.forEach { it() }
        return shown
    }

    private suspend fun store(shiftId: String, command: FieldCommand, after: MutableList<suspend () -> Unit>): FieldCommandEntity? = database.withTransaction {
        val session = dao.sessionOnce(shiftId) ?: return@withTransaction null
        if (command.hasWelcome()) {
            val welcome = command.welcome
            dao.saveSession(
                session.copy(
                    possessionId = welcome.possessionId, endsAt = welcome.endsAt.millis(),
                    clockOffset = (welcome.serverTime.millis() ?: clock.millis()) - clock.millis(),
                ),
            )
            // Lo que el servicio ya tiene guardado no hay que volver a mandarlo, y la secuencia propia sigue después.
            dao.raiseSequence(welcome.lastAppliedSequence)
            dao.markStored(shiftId, welcome.lastAppliedSequence)
            return@withTransaction null
        }
        // Lo ya aplicado (el servicio puede reenviar al reanudar) no se repite.
        if (command.sequence <= session.lastCommandSequence) return@withTransaction null
        var next = session.copy(lastCommandSequence = command.sequence)
        val shown = when {
            command.hasEvacuateNow() -> entity(shiftId, command, FieldKinds.EVACUATE, command.evacuateNow.reason, null, command.evacuateNow.clearBy.millis())
            command.hasSupervisorMessage() -> entity(shiftId, command, FieldKinds.MESSAGE, command.supervisorMessage.text, command.supervisorMessage.author, null)
            command.hasWindowChanged() -> {
                next = next.copy(endsAt = command.windowChanged.endsAt.millis())
                entity(shiftId, command, FieldKinds.WINDOW, null, null, command.windowChanged.endsAt.millis())
            }
            else -> null
        }
        if (command.hasEventResult()) {
            val result = command.eventResult
            // El vehículo dicho en el `Join` no es de este turno: el servicio lo dice con un resultado sin evento (secuencia 0).
            if (result.sequence == 0L && result.outcome == EventResult.Outcome.REJECTED && VEHICLE_NOT_IN_SHIFT in result.reason) {
                next = next.copy(vehicleId = null, vehicleRefused = true)
            }
            val event = dao.event(result.sequence)
            val reason = result.reason.takeIf(String::isNotEmpty)
            val task = event?.taskId
            when {
                // Una tarea devuelta a la cola de mantenimiento ya no es del canal: lo que se diga de ella aquí no cuenta.
                event?.state == FieldKinds.RETURNED -> Unit
                // Al servicio le falta algo por debajo: la tarea sigue por subir, y el stream se reabre para subirla por su sitio.
                result.outcome == EventResult.Outcome.REJECTED && task != null && reason?.startsWith(BACKLOG_PENDING) == true -> {
                    gapped = true
                    after += { throw StatusException(Status.UNAVAILABLE.withDescription(BACKLOG_PENDING)) }
                }
                result.outcome == EventResult.Outcome.REJECTED -> {
                    dao.resolveEvent(result.sequence, FieldKinds.REJECTED, reason)
                    // Un no a una tarea vuelve a la cola de mantenimiento, donde la persona lo ve y decide; una vez.
                    if (task != null && event.state != FieldKinds.REJECTED) {
                        outcomes.get().returned(shiftId, event.orderId.orEmpty(), task, event.origin.orEmpty(), reason ?: FieldKinds.REJECTED)
                    }
                }
                else -> {
                    // PENDING_SYNC: el servicio lo tiene y lo resolverá; para el dispositivo ya no está por subir.
                    dao.resolveEvent(result.sequence, FieldKinds.APPLIED, null)
                    if (task != null && result.outcome == EventResult.Outcome.APPLIED) after += { outcomes.get().applied(shiftId, event.orderId.orEmpty(), task) }
                }
            }
        }
        shown?.let { dao.insertCommand(it) }
        dao.saveSession(next)
        shown
    }

    private fun entity(shiftId: String, command: FieldCommand, kind: String, text: String?, author: String?, deadline: Long?) = FieldCommandEntity(
        commandId = command.commandId, shiftId = shiftId, sequence = command.sequence, kind = kind, text = text?.takeIf(String::isNotEmpty),
        author = author?.takeIf(String::isNotEmpty), issuedAt = command.issuedAt.millis(), deadline = deadline, requiresAck = command.requiresAck,
    )

    private fun message(deviceId: String, sequence: Long, at: Long): TeamMessage.Builder =
        TeamMessage.newBuilder().setDeviceId(deviceId).setSequence(sequence).setOccurredAt(Timestamp.newBuilder().setSeconds(at / 1000).setNanos(((at % 1000) * 1_000_000).toInt()))

    private fun FieldEventEntity.toMessage(deviceId: String): TeamMessage {
        val builder = message(deviceId, sequence, occurredAt)
        return when (kind) {
            FieldKinds.ACK -> builder.setCommandAck(CommandAck.newBuilder().setCommandId(commandId.orEmpty()).setAccepted(accepted == true).setReason(reason.orEmpty()))
            FieldKinds.TASK_STARTED -> builder.setTaskStarted(TaskStarted.newBuilder().setOrderId(orderId.orEmpty()).setTaskId(taskId.orEmpty()))
            FieldKinds.TASK_COMPLETED -> {
                val stored = JSONObject(detail ?: "{}")
                val defects = stored.optJSONArray("defects") ?: JSONArray()
                builder.setTaskCompleted(
                    TaskCompleted.newBuilder().setOrderId(orderId.orEmpty()).setTaskId(taskId.orEmpty())
                        .setNotes(if (stored.isNull("notes")) "" else stored.optString("notes")).setWorkComplete(stored.optBoolean("workComplete", true))
                        .addAllDefects(
                            (0 until defects.length()).map { defects.getJSONObject(it) }
                                .map { InlineDefect.newBuilder().setSeverity(severityOf(it.optString("severity"))).setDescription(it.optString("description")).build() },
                        ),
                )
            }
            else -> builder.setClearOfTrack(ClearOfTrack.newBuilder().setEarthingRemoved(earthingRemoved == true))
        }.build()
    }

    /** `HIGH` → `DEFECT_SEVERITY_HIGH`. Una que el contrato no conoce viaja sin decir, y mantenimiento pone la suya. */
    private fun severityOf(name: String): DefectSeverity =
        runCatching { DefectSeverity.valueOf("DEFECT_SEVERITY_$name") }.getOrDefault(DefectSeverity.DEFECT_SEVERITY_UNSPECIFIED)

    private fun Timestamp.millis(): Long? = if (seconds == 0L && nanos == 0) null else seconds * 1000 + nanos / 1_000_000

    companion object {
        private val DETAILS: Metadata.Key<ByteArray> = Metadata.Key.of("grpc-status-details-bin", Metadata.BINARY_BYTE_MARSHALLER)
        private const val MAX_UNAUTHENTICATED = 3
        const val TEAM_NOT_ALLOWED = "TEAM_NOT_ALLOWED"
        const val DEVICE_NOT_YOURS = "DEVICE_NOT_YOURS"
        const val SHIFT_NOT_IN_OPEN_POSSESSION = "SHIFT_NOT_IN_OPEN_POSSESSION"
        const val VEHICLE_NOT_IN_SHIFT = "VEHICLE_NOT_IN_SHIFT"
        const val BACKLOG_PENDING = "BACKLOG_PENDING"
        const val SHIFT_ALREADY_IN_OPEN_POSSESSION = "SHIFT_ALREADY_IN_OPEN_POSSESSION"
        const val POSSESSION_NOT_ALL_CLEAR = "POSSESSION_NOT_ALL_CLEAR"
        const val POSSESSION_NOT_OPEN = "POSSESSION_NOT_OPEN"
        const val POSSESSION_NOT_FOUND = "POSSESSION_NOT_FOUND"
        const val SHIFT_NOT_WORKABLE = "SHIFT_NOT_WORKABLE"
        const val INVALID_POSSESSION_REQUEST = "INVALID_POSSESSION_REQUEST"
        const val MAINTENANCE_REJECTED = "MAINTENANCE_REJECTED"
        const val MAINTENANCE_UNAVAILABLE = "MAINTENANCE_UNAVAILABLE"
        private val REASONS = listOf(
            TEAM_NOT_ALLOWED, DEVICE_NOT_YOURS, SHIFT_NOT_IN_OPEN_POSSESSION, SHIFT_ALREADY_IN_OPEN_POSSESSION, POSSESSION_NOT_ALL_CLEAR,
            "POSSESSION_CLOSED", POSSESSION_NOT_OPEN, POSSESSION_NOT_FOUND, SHIFT_NOT_WORKABLE, INVALID_POSSESSION_REQUEST, MAINTENANCE_REJECTED,
            MAINTENANCE_UNAVAILABLE, "TOKEN_EXPIRED", "SUPERSEDED",
        )

        /**
         * El motivo de un cierre (`google.rpc.ErrorInfo.reason`). Viaja en los detalles del estado, que con los
         * mensajes "lite" no se pueden desempaquetar: se busca por su nombre, en mayúsculas y único, en los bytes
         * de los detalles y en la descripción.
         */
        internal fun reasonOf(status: Status, trailers: Metadata?): String? {
            val details = trailers?.get(DETAILS)?.let { String(it, Charsets.ISO_8859_1) }.orEmpty()
            val text = details + " " + status.description.orEmpty()
            return REASONS.firstOrNull { it in text }
        }
    }
}
