package com.alejandro.mtomobile.feature.field.data

import androidx.room.withTransaction
import com.alejandro.mtofield.grpc.v1.ClosePossessionRequest
import com.alejandro.mtofield.grpc.v1.EvacuateNow
import com.alejandro.mtofield.grpc.v1.FieldServiceGrpcKt
import com.alejandro.mtofield.grpc.v1.IssueCommandRequest
import com.alejandro.mtofield.grpc.v1.OpenPossessionRequest
import com.alejandro.mtofield.grpc.v1.PossessionBoard
import com.alejandro.mtofield.grpc.v1.SupervisorMessage
import com.alejandro.mtofield.grpc.v1.TeamState
import com.alejandro.mtofield.grpc.v1.WatchPossessionBoardRequest
import com.alejandro.mtofield.grpc.v1.WindowChanged
import com.alejandro.mtomobile.core.auth.AccessToken
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.database.FieldOutgoingEntity
import com.alejandro.mtomobile.core.database.FieldSessionEntity
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.google.protobuf.Timestamp
import io.grpc.Metadata
import io.grpc.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Cómo acabó una llamada del supervisor. */
sealed interface FieldAnswer {
    data object Done : FieldAnswer

    /** No se sabe: sin cobertura, o el servicio no contestó a tiempo. Se puede repetir. */
    data object NoAnswer : FieldAnswer

    /** El servicio dijo que no: su motivo (`POSSESSION_NOT_ALL_CLEAR`…) y lo que añade (los equipos que faltan). */
    data class Refused(val reason: String?, val detail: String? = null) : FieldAnswer
}

/** Un equipo en el tablero. [liveness]: `CONNECTED`, `STALE`, `DISCONNECTED`, o lo que diga el servicio. */
data class FieldBoardTeam(
    val shiftId: String,
    val teamCode: String,
    val liveness: String,
    val lastSeen: Long?,
    val kp: String,
    val batteryPct: Int,
    val clearOfTrack: Boolean,
)

/** Una orden en el tablero, con quién la ha acusado y a quién le falta (por código de equipo). */
data class FieldBoardCommand(
    val id: String,
    val kind: String,
    val issuedAt: Long?,
    val ackedBy: List<String>,
    val pending: List<String>,
    val sentTo: List<String>,
    val queuedFor: List<String>,
)

data class FieldBoard(
    val version: Long,
    val endsAt: Long?,
    val allClear: Boolean,
    val teams: List<FieldBoardTeam>,
    val commands: List<FieldBoardCommand>,
    /** Cuándo llegó, en el reloj del dispositivo: un tablero sin conexión dice de cuándo es. */
    val receivedAt: Long,
)

enum class FieldBoardEnd { CLOSED, NOT_ALLOWED }

/** El tablero tal como se tiene: el último que llegó, si el stream sigue vivo, y si se acabó, por qué. */
data class FieldBoardState(val board: FieldBoard? = null, val live: Boolean = false, val ended: FieldBoardEnd? = null)

/**
 * Lo que hace el responsable del corte desde el dispositivo: abrirlo, cerrarlo, dar órdenes y ver el tablero
 * (`OpenPossession`, `ClosePossession`, `IssueCommand` y `WatchPossessionBoard` de mto-field).
 *
 * Lo que no se rompe:
 * - **Una orden se guarda antes de mandarse**, con su clave de idempotencia, que es la misma en cada intento:
 *   repetirla tras una respuesta perdida no manda dos desalojos.
 * - **Una orden que no llega se reintenta sola, pero poco tiempo** ([FieldTimings.orderTtl]). Pasado ese plazo
 *   queda rechazada a la vista y no sale: un desalojo emitido una hora después es otra decisión, y la toma una persona.
 * - **Abrir y cerrar no se guardan**: son de quien está delante y con cobertura. Un reintento tras una respuesta
 *   perdida lo contesta el servicio («ya está abierto», «ya no está abierto»), y eso es que ya estaba hecho.
 * - **El tablero no se guarda en la base**: es lo que hay ahora, y solo vale mientras llega. Sin conexión se
 *   enseña el último con su hora.
 */
@Singleton
class FieldSupervisor @Inject constructor(
    private val database: MtoDatabase,
    private val channels: FieldChannelFactory,
    private val sessions: SessionManager,
    private val clock: Clock,
    private val timings: FieldTimings,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val dao get() = database.fieldDao()
    private val flushing = Mutex()

    /** Abre el corte de un turno. Sin [endsAt], hasta el fin previsto del turno, que lo pone el servicio. */
    suspend fun open(shiftId: String, shiftCode: String, endsAt: Long? = null): FieldAnswer {
        val request = OpenPossessionRequest.newBuilder().addShiftIds(shiftId).apply { if (endsAt != null) setEndsAt(stamp(endsAt)) }.build()
        return when (val result = call { stub, headers -> stub.openPossession(request, headers) }) {
            is Call.Ok -> {
                val possession = result.value
                database.withTransaction {
                    val session = dao.sessionOnce(shiftId) ?: FieldSessionEntity(shiftId, shiftCode, active = false)
                    // Un corte nuevo: sus órdenes se numeran desde el principio.
                    dao.saveSession(session.copy(possessionId = possession.id, endsAt = possession.endsAt.millis(), lastCommandSequence = 0, clearOfTrack = false))
                }
                FieldAnswer.Done
            }
            Call.NoAnswer -> FieldAnswer.NoAnswer
            is Call.Refused -> FieldAnswer.Refused(result.reason, result.detail)
        }
    }

    /** Cierra el corte. Con equipos aún en la vía hace falta [force] y un motivo, que queda registrado. */
    suspend fun close(shiftId: String, force: Boolean = false, reason: String? = null): FieldAnswer {
        val possessionId = dao.sessionOnce(shiftId)?.possessionId ?: return FieldAnswer.Refused(FieldLink.POSSESSION_NOT_OPEN)
        val request = ClosePossessionRequest.newBuilder().setPossessionId(possessionId).setForce(force).setReason(reason?.trim().orEmpty()).build()
        return when (val result = call { stub, headers -> stub.closePossession(request, headers) }) {
            is Call.Ok -> closed(shiftId)
            Call.NoAnswer -> FieldAnswer.NoAnswer
            is Call.Refused -> when (result.reason) {
                // Ya no está abierto: la respuesta de un cierre anterior se perdió, o lo cerró otra persona.
                FieldLink.POSSESSION_NOT_OPEN, FieldLink.POSSESSION_NOT_FOUND -> closed(shiftId)
                // «… still has teams on the track: A, B»: quiénes faltan.
                FieldLink.POSSESSION_NOT_ALL_CLEAR -> FieldAnswer.Refused(result.reason, result.detail?.substringAfterLast(": ", "")?.takeIf(String::isNotBlank))
                else -> FieldAnswer.Refused(result.reason, result.detail)
            }
        }
    }

    private suspend fun closed(shiftId: String): FieldAnswer {
        dao.forgetPossession(shiftId)
        return FieldAnswer.Done
    }

    /** Un mensaje a todos los equipos del corte. */
    suspend fun message(shiftId: String, text: String) = issue(shiftId, FieldKinds.MESSAGE, text, null)

    /** El desalojo: por qué y para cuándo hay que estar fuera. */
    suspend fun evacuate(shiftId: String, reason: String, clearBy: Long?) = issue(shiftId, FieldKinds.EVACUATE, reason, clearBy)

    /** El corte acaba a otra hora. */
    suspend fun changeWindow(shiftId: String, endsAt: Long) = issue(shiftId, FieldKinds.WINDOW, null, endsAt)

    private suspend fun issue(shiftId: String, kind: String, text: String?, deadline: Long?) {
        val possessionId = dao.sessionOnce(shiftId)?.possessionId ?: return
        dao.insertOutgoing(
            FieldOutgoingEntity(
                key = UUID.randomUUID().toString(), shiftId = shiftId, possessionId = possessionId, kind = kind,
                text = text?.trim()?.takeIf(String::isNotEmpty), deadline = deadline, createdAt = clock.millis(),
            ),
        )
        flush()
    }

    /** Quita de la vista una orden que no se emitió. Una emitida no se quita: está dada. */
    suspend fun discard(key: String) = dao.discardOutgoing(key)

    /** Manda lo que falte, en su orden, y sigue intentándolo mientras quede algo sin contestar y dentro de su plazo. */
    fun flush() {
        scope.launch {
            flushing.withLock {
                while (!pass()) delay(timings.orderRetry)
            }
        }
    }

    /** Una pasada. `true` si no queda nada por emitir. */
    private suspend fun pass(): Boolean {
        for (order in dao.pendingOutgoing()) {
            if (clock.millis() - order.createdAt > timings.orderTtl) {
                dao.resolveOutgoing(order.key, FieldKinds.REJECTED, EXPIRED)
                continue
            }
            val request = IssueCommandRequest.newBuilder().setPossessionId(order.possessionId).setIdempotencyKey(order.key).apply {
                when (order.kind) {
                    FieldKinds.EVACUATE -> setEvacuateNow(EvacuateNow.newBuilder().setReason(order.text.orEmpty()).apply { order.deadline?.let { setClearBy(stamp(it)) } })
                    FieldKinds.WINDOW -> setWindowChanged(WindowChanged.newBuilder().setEndsAt(stamp(order.deadline ?: 0)))
                    else -> setSupervisorMessage(SupervisorMessage.newBuilder().setAuthor(author()).setText(order.text.orEmpty()))
                }
            }.build()
            when (val result = call { stub, headers -> stub.issueCommand(request, headers) }) {
                is Call.Ok -> database.withTransaction {
                    dao.resolveOutgoing(order.key, FieldKinds.APPLIED, null)
                    // Quien cambia la ventana ve su final nuevo aunque no esté en el canal del equipo.
                    if (order.kind == FieldKinds.WINDOW) dao.sessionOnce(order.shiftId)?.let { dao.saveSession(it.copy(endsAt = order.deadline)) }
                }
                // Sin respuesta la pasada para: las órdenes salen en el orden en que se dieron.
                Call.NoAnswer -> return false
                is Call.Refused -> dao.resolveOutgoing(order.key, FieldKinds.REJECTED, result.reason ?: result.detail)
            }
        }
        return true
    }

    /**
     * El tablero del corte mientras alguien lo mire: quién está conectado y en qué kp, quién está fuera de la vía
     * y quién ha acusado cada orden. Un corte de red se reintenta solo, con el último tablero a la vista.
     */
    fun board(shiftId: String, possessionId: String): Flow<FieldBoardState> = flow {
        var last: FieldBoard? = null
        emit(FieldBoardState())
        val channel = channels.create()
        try {
            var wait = timings.retryMin
            var rejected: String? = null
            var unauthenticated = 0
            while (true) {
                val token = when (val access = sessions.accessToken(rejected)) {
                    is AccessToken.Available -> access.value
                    is AccessToken.Unreachable -> {
                        emit(FieldBoardState(last))
                        delay(wait)
                        wait = (wait * 2).coerceAtMost(timings.retryMax)
                        continue
                    }
                    AccessToken.SignedOut -> return@flow emit(FieldBoardState(last, ended = FieldBoardEnd.NOT_ALLOWED))
                }
                try {
                    val request = WatchPossessionBoardRequest.newBuilder().setPossessionId(possessionId).build()
                    FieldServiceGrpcKt.FieldServiceCoroutineStub(channel).watchPossessionBoard(request, fieldHeaders(token)).collect { received ->
                        last = received.toBoard()
                        wait = timings.retryMin
                        unauthenticated = 0
                        emit(FieldBoardState(last, live = true))
                    }
                    // El servicio cerró el stream sin error: el corte se cerró.
                    return@flow ended(shiftId, possessionId, last)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    when (Status.fromThrowable(e).code) {
                        Status.Code.UNAUTHENTICATED -> {
                            if (++unauthenticated > MAX_UNAUTHENTICATED) return@flow emit(FieldBoardState(last, ended = FieldBoardEnd.NOT_ALLOWED))
                            rejected = token
                            emit(FieldBoardState(last))
                            delay(timings.retryMin)
                        }
                        Status.Code.PERMISSION_DENIED -> return@flow emit(FieldBoardState(last, ended = FieldBoardEnd.NOT_ALLOWED))
                        Status.Code.NOT_FOUND, Status.Code.FAILED_PRECONDITION -> return@flow ended(shiftId, possessionId, last)
                        else -> {
                            emit(FieldBoardState(last))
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

    /** El corte que se miraba se cerró: si sigue siendo el del turno, deja de serlo. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<FieldBoardState>.ended(shiftId: String, possessionId: String, last: FieldBoard?) {
        if (dao.sessionOnce(shiftId)?.possessionId == possessionId) dao.forgetPossession(shiftId)
        emit(FieldBoardState(last, ended = FieldBoardEnd.CLOSED))
    }

    private fun author(): String = (sessions.state.value as? SessionState.SignedIn)?.session?.username.orEmpty()

    private fun PossessionBoard.toBoard() = FieldBoard(
        version = version, endsAt = endsAt.millis(), allClear = allClear,
        teams = teamsList.map {
            FieldBoardTeam(
                it.shiftId, it.teamCode,
                // Un estado que esta aplicación no conoce se queda con su número: no rompe el tablero.
                if (it.liveness == TeamState.Liveness.UNRECOGNIZED) "UNKNOWN" else it.liveness.name,
                it.lastSeen.millis(), it.kp, it.batteryPct, it.clearOfTrack,
            )
        },
        commands = commandsList.map { FieldBoardCommand(it.commandId, it.kind, it.issuedAt.millis(), it.ackedByList, it.pendingList, it.sentToList, it.queuedForList) },
        receivedAt = clock.millis(),
    )

    // ---- una llamada unaria

    private sealed interface Call<out T> {
        data class Ok<T>(val value: T) : Call<T>
        data object NoAnswer : Call<Nothing>
        data class Refused(val reason: String?, val detail: String?) : Call<Nothing>
    }

    /** Una llamada con su token y su plazo. Un token caducado se renueva y se repite una vez. */
    private suspend fun <T> call(block: suspend (FieldServiceGrpcKt.FieldServiceCoroutineStub, Metadata) -> T): Call<T> {
        val channel = channels.create()
        try {
            var rejected: String? = null
            repeat(2) {
                val token = when (val access = sessions.accessToken(rejected)) {
                    is AccessToken.Available -> access.value
                    is AccessToken.Unreachable -> return Call.NoAnswer
                    AccessToken.SignedOut -> return Call.Refused(SIGNED_OUT, null)
                }
                try {
                    return Call.Ok(withTimeout(timings.unaryTimeout) { block(FieldServiceGrpcKt.FieldServiceCoroutineStub(channel), fieldHeaders(token)) })
                } catch (e: TimeoutCancellationException) {
                    return Call.NoAnswer
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val status = Status.fromThrowable(e)
                    when (status.code) {
                        Status.Code.UNAUTHENTICATED -> rejected = token
                        // Lo que no dice ni sí ni no: la red, el plazo, el servicio caído o reiniciándose.
                        Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED, Status.Code.UNKNOWN, Status.Code.CANCELLED, Status.Code.INTERNAL, Status.Code.RESOURCE_EXHAUSTED ->
                            return Call.NoAnswer
                        else -> return Call.Refused(
                            FieldLink.reasonOf(status, Status.trailersFromThrowable(e)) ?: status.code.name, status.description?.takeIf(String::isNotBlank),
                        )
                    }
                }
            }
            return Call.Refused(SIGNED_OUT, null)
        } finally {
            channel.shutdownNow()
        }
    }

    private fun stamp(at: Long): Timestamp = Timestamp.newBuilder().setSeconds(at / 1000).setNanos(((at % 1000) * 1_000_000).toInt()).build()

    private fun Timestamp.millis(): Long? = if (seconds == 0L && nanos == 0) null else seconds * 1000 + nanos / 1_000_000

    companion object {
        private const val MAX_UNAUTHENTICATED = 3

        /** La orden no llegó al servicio dentro de su plazo y ya no sale sola. */
        const val EXPIRED = "EXPIRED"
        const val SIGNED_OUT = "SIGNED_OUT"
    }
}
