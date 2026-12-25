package com.alejandro.mtomobile.feature.field

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.alejandro.mtofield.grpc.v1.ClosePossessionRequest
import com.alejandro.mtofield.grpc.v1.CommandState
import com.alejandro.mtofield.grpc.v1.EvacuateNow
import com.alejandro.mtofield.grpc.v1.EventResult
import com.alejandro.mtofield.grpc.v1.FieldCommand
import com.alejandro.mtofield.grpc.v1.FieldServiceGrpcKt
import com.alejandro.mtofield.grpc.v1.IssueCommandRequest
import com.alejandro.mtofield.grpc.v1.IssueCommandResponse
import com.alejandro.mtofield.grpc.v1.Join
import com.alejandro.mtofield.grpc.v1.OpenPossessionRequest
import com.alejandro.mtofield.grpc.v1.Possession
import com.alejandro.mtofield.grpc.v1.PossessionBoard
import com.alejandro.mtofield.grpc.v1.SupervisorMessage
import com.alejandro.mtofield.grpc.v1.SyncResult
import com.alejandro.mtofield.grpc.v1.TeamMessage
import com.alejandro.mtofield.grpc.v1.TeamState
import com.alejandro.mtofield.grpc.v1.WatchPossessionBoardRequest
import com.alejandro.mtofield.grpc.v1.Welcome
import com.alejandro.mtofield.grpc.v1.WindowChanged
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.TokenSet
import com.alejandro.mtomobile.core.auth.oidc.OidcClient
import com.alejandro.mtomobile.core.auth.oidc.PendingAuthorization
import com.alejandro.mtomobile.core.auth.oidc.TokenResult
import com.alejandro.mtomobile.core.auth.store.TokenStore
import com.alejandro.mtomobile.core.database.FieldCommandEntity
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.alejandro.mtomobile.core.database.TaskCompletion
import com.alejandro.mtomobile.core.database.TaskDefect
import com.alejandro.mtomobile.core.database.TaskEventDraft
import com.alejandro.mtomobile.core.database.TaskEventOutcomes
import com.alejandro.mtomobile.feature.field.data.FieldAlerts
import com.alejandro.mtomobile.feature.field.data.FieldAnswer
import com.alejandro.mtomobile.feature.field.data.FieldBoardEnd
import com.alejandro.mtomobile.feature.field.data.FieldBoardState
import com.alejandro.mtomobile.feature.field.data.FieldChannelFactory
import com.alejandro.mtomobile.feature.field.data.FieldDeviceInfo
import com.alejandro.mtomobile.feature.field.data.FieldKinds
import com.alejandro.mtomobile.feature.field.data.FieldLink
import com.alejandro.mtomobile.feature.field.data.FieldLinkState
import com.alejandro.mtomobile.feature.field.data.FieldPresence
import com.alejandro.mtomobile.feature.field.data.FieldStop
import com.alejandro.mtomobile.feature.field.data.FieldSupervisor
import com.alejandro.mtomobile.feature.field.data.FieldTimings
import com.alejandro.mtomobile.feature.field.data.FieldWait
import com.google.protobuf.Timestamp
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.ServerInterceptors
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.ZoneId
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * El corte en vivo de punta a punta en JVM: el stub de verdad contra un mto-field simulado en proceso, y la
 * base de verdad. El simulado hace lo que importa del real: `Welcome` tras el `Join`, reenvía lo posterior a
 * `last_command_sequence`, contesta cada evento con su `EventResult`, descarta lo repetido, y se le puede cortar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FieldLayerTest {

    private val now = Instant.parse("2026-12-22T22:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val service = FakeField()
    private val name = "field-" + UUID.randomUUID()
    private val server = InProcessServerBuilder.forName(name).directExecutor().addService(ServerInterceptors.intercept(service, service.tokens)).build()
    private val alerts = CopyOnWriteArrayList<FieldCommandEntity>()
    private val presence = CopyOnWriteArrayList<String>()
    private var tokenSerial = 0
    /** Lo que el canal le dice a la cola de mantenimiento. */
    private val tasksApplied = CopyOnWriteArrayList<String>()
    private val tasksReturned = CopyOnWriteArrayList<Triple<String, String, String?>>()
    private lateinit var database: MtoDatabase
    private lateinit var link: FieldLink
    private lateinit var supervisor: FieldSupervisor
    /** El reloj del responsable se mueve: una orden que no llega caduca. */
    private val supervisorClock = object : Clock() {
        @Volatile var at: Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = at
    }

    @Before
    fun start() {
        server.start()
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MtoDatabase::class.java).allowMainThreadQueries().build()
        val sessions = SessionManager(Oidc(), Store(token()), clock, scope)
        runBlocking { sessions.accessToken() }
        val timings = FieldTimings(heartbeat = 40, retryMin = 20, retryMax = 60, possessionRetry = 40, unaryTimeout = 3_000, orderRetry = 20, orderTtl = 120_000)
        val channels = FieldChannelFactory { InProcessChannelBuilder.forName(name).directExecutor().build() }
        supervisor = FieldSupervisor(database, channels, sessions, supervisorClock, timings, scope)
        link = FieldLink(
            database, channels, sessions, clock,
            FieldAlerts { alerts += it },
            object : FieldPresence {
                override fun onJoined() { presence += "joined" }
                override fun onLeft() { presence += "left" }
            },
            FieldDeviceInfo { 87 }, timings,
            {
                object : TaskEventOutcomes {
                    override suspend fun applied(shiftId: String, orderId: String, taskId: String) { tasksApplied += taskId }
                    override suspend fun returned(shiftId: String, orderId: String, taskId: String, origin: String, reason: String?) { tasksReturned += Triple(taskId, origin, reason) }
                }
            },
            scope,
        )
    }

    @After
    fun stop() {
        scope.cancel()
        server.shutdownNow()
        database.close()
    }

    @Test
    fun aDeviceJoinsTheCutHearsItsOrdersAndAcknowledgesTheEvacuation() = runBlocking {
        link.reportKp(" 34,271 ")
        link.join("s-1", "SH-000001")
        await { link.state.value == FieldLinkState.Live }

        // Entra con su Join y su token; el servicio le dice el corte, cuándo acaba y su hora.
        assertEquals("s-1" to 0L, service.joins.single().let { it.shiftId to it.lastCommandSequence })
        assertTrue(service.tokens.seen.single().startsWith("Bearer "))
        val session = database.fieldDao().sessionOnce("s-1")!!
        assertEquals("po-1", session.possessionId)
        assertEquals(now.plusSeconds(3600).toEpochMilli(), session.endsAt)
        // El reloj del servidor va 5 s por delante: con ese desfase se hace la cuenta atrás.
        assertEquals(5_000L, session.clockOffset)
        assertEquals(listOf("joined"), presence.toList())

        // Late: su kp, tal como se dijo, y su batería. Un latido va con secuencia 0.
        await { service.heartbeats().size >= 2 }
        assertEquals(Triple("34.271", 87, 0L), service.heartbeats().first().let { Triple(it.heartbeat.kp, it.heartbeat.batteryPct, it.sequence) })

        // Un mensaje, un cambio de ventana y el desalojo.
        service.issue { setSupervisorMessage(SupervisorMessage.newBuilder().setAuthor("campo.responsable").setText("Tren de trabajos en la via 2")) }
        service.issue { setWindowChanged(WindowChanged.newBuilder().setEndsAt(stamp(now.plusSeconds(1800)))) }
        val evacuation = service.issue(requiresAck = true) { setEvacuateNow(EvacuateNow.newBuilder().setReason("Tormenta electrica").setClearBy(stamp(now.plusSeconds(600)))) }
        await { alerts.size == 3 }
        val commands = database.fieldDao().commands("s-1").first()
        assertEquals(listOf(FieldKinds.EVACUATE, FieldKinds.WINDOW, FieldKinds.MESSAGE), commands.map { it.kind })
        assertEquals("Tormenta electrica", commands.first().text)
        assertTrue(commands.first().requiresAck)
        assertEquals(now.plusSeconds(600).toEpochMilli(), commands.first().deadline)
        assertEquals("campo.responsable", commands.last().author)
        // La ventana nueva es el final del corte.
        assertEquals(now.plusSeconds(1800).toEpochMilli(), database.fieldDao().sessionOnce("s-1")!!.endsAt)

        // Acusa el desalojo y dice que está fuera de la vía: cada cosa una vez, con su secuencia.
        link.acknowledge(evacuation, accepted = true, reason = null)
        link.acknowledge(evacuation, accepted = false, reason = "otra vez")
        link.clearOfTrack(earthingRemoved = true)
        link.clearOfTrack(earthingRemoved = false)
        await { database.fieldDao().events("s-1").first().count { it.state == FieldKinds.APPLIED } == 2 }
        val events = service.events()
        assertEquals(listOf(1L, 2L), events.map { it.sequence })
        assertEquals(Triple(evacuation, true, ""), events[0].commandAck.let { Triple(it.commandId, it.accepted, it.reason) })
        assertTrue(events[1].clearOfTrack.earthingRemoved)
        assertEquals(now.epochSecond, events[0].occurredAt.seconds)
        assertEquals(true, database.fieldDao().command(evacuation)!!.accepted)
        assertTrue(database.fieldDao().sessionOnce("s-1")!!.clearOfTrack)
        assertEquals(0, database.fieldDao().pendingEventCount().first())

        // El supervisor cierra el corte: el stream acaba sin error y no se reintenta.
        service.close()
        await { link.state.value == FieldLinkState.Stopped(FieldStop.POSSESSION_CLOSED) }
        assertEquals(listOf("joined", "left"), presence.toList())
        assertNull(database.fieldDao().activeSession().first())
    }

    @Test
    fun aCutOfCoverageLosesNoOrderAndNoAcknowledgement() = runBlocking {
        link.join("s-1", "SH-000001")
        await { link.state.value == FieldLinkState.Live }
        val first = service.issue(requiresAck = true) { setEvacuateNow(EvacuateNow.newBuilder().setReason("Desalojo")) }
        await { alerts.size == 1 }

        // Se cae la red. Sin canal, la persona acusa igualmente, y el supervisor manda otro mensaje.
        service.reachable = false
        service.cut()
        await { link.state.value == FieldLinkState.Waiting(FieldWait.NO_NETWORK) }
        link.acknowledge(first, accepted = false, reason = " Vehiculo averiado ")
        assertEquals(1, database.fieldDao().pendingEventCount().first())
        service.issue { setSupervisorMessage(SupervisorMessage.newBuilder().setText("Sigue en pie")) }

        // Vuelve: el Join dice por dónde iba, el servicio reenvía solo lo de después, y el acuse guardado sube.
        service.reachable = true
        await { link.state.value == FieldLinkState.Live && alerts.size == 2 }
        assertEquals(1L, service.joins.last().lastCommandSequence)
        await { database.fieldDao().pendingEventCount().first() == 0 }
        assertEquals(Triple(first, false, "Vehiculo averiado"), service.events().single().commandAck.let { Triple(it.commandId, it.accepted, it.reason) })
        // Ninguna orden dos veces, ninguna perdida.
        assertEquals(listOf("Sigue en pie", "Desalojo"), database.fieldDao().commands("s-1").first().map { it.text })

        // Otro corte justo después de mandar un acuse cuya confirmación no llega: se vuelve a mandar, y el servicio lo descarta por repetido.
        service.swallowResults = true
        link.clearOfTrack(earthingRemoved = false)
        await { service.received.count { it.hasClearOfTrack() } == 1 }
        service.swallowResults = false
        service.cut()
        await { database.fieldDao().pendingEventCount().first() == 0 }
        assertEquals(1, service.events().count { it.hasClearOfTrack() })
        assertEquals(listOf(1L, 2L), service.events().map { it.sequence })

        // Salir es decisión de la persona; volver a entrar reanuda por donde iba.
        link.leave()
        assertEquals(FieldLinkState.Idle, link.state.value)
        val joins = service.joins.size
        link.join("s-1", "SH-000001")
        await { service.joins.size > joins && link.state.value == FieldLinkState.Live }
        assertTrue(service.joins.last().lastCommandSequence >= 2L)
        // Siempre con el mismo dispositivo.
        assertEquals(1, service.received.map { it.deviceId }.toSet().size)
    }

    @Test
    fun whatTheServiceRefusesStopsAndWhatIsNotReadyYetIsWaitedFor() = runBlocking {
        // El supervisor aún no ha abierto el corte: se espera y se vuelve a intentar solo.
        service.refusal = FakeFieldRefusals.refusal(Status.FAILED_PRECONDITION, FieldLink.SHIFT_NOT_IN_OPEN_POSSESSION)
        link.join("s-1", "SH-000001")
        await { link.state.value == FieldLinkState.Waiting(FieldWait.NO_POSSESSION) }
        service.refusal = null
        await { link.state.value == FieldLinkState.Live }

        // El token caduca bajo el stream: se pide otro y se reanuda, sin perder el sitio.
        val tokens = service.tokens.seen.size
        val joins = service.joins.size
        service.cut(FakeFieldRefusals.refusal(Status.UNAUTHENTICATED, "TOKEN_EXPIRED"))
        // «En vivo» tiene que ser del stream nuevo (su `Join` llegó), no lo que quedaba dicho del que murió.
        await { service.tokens.seen.size > tokens && service.joins.size > joins && link.state.value == FieldLinkState.Live }
        assertFalse(service.tokens.seen.last() == service.tokens.seen[tokens - 1])

        // Otro stream del mismo dispositivo lo sustituye: no se pelea por el sitio.
        service.cut(FakeFieldRefusals.refusal(Status.ABORTED, "SUPERSEDED"))
        await { link.state.value == FieldLinkState.Stopped(FieldStop.SUPERSEDED) }

        // El turno es de otro equipo; el dispositivo, de otra persona; sin el permiso.
        for ((refusal, stop) in listOf(
            FakeFieldRefusals.refusal(Status.PERMISSION_DENIED, FieldLink.TEAM_NOT_ALLOWED) to FieldStop.TEAM_NOT_ALLOWED,
            FakeFieldRefusals.refusal(Status.PERMISSION_DENIED, FieldLink.DEVICE_NOT_YOURS) to FieldStop.DEVICE_NOT_YOURS,
            StatusException(Status.PERMISSION_DENIED) to FieldStop.NOT_ALLOWED,
        )) {
            service.refusal = refusal
            link.join("s-1", "SH-000001")
            await { link.state.value == FieldLinkState.Stopped(stop) }
        }
        // Un turno en el que ya se estuvo y que ya no está en un corte abierto: el corte se cerró mientras tanto.
        service.refusal = FakeFieldRefusals.refusal(Status.FAILED_PRECONDITION, FieldLink.SHIFT_NOT_IN_OPEN_POSSESSION)
        link.join("s-1", "SH-000001")
        await { link.state.value == FieldLinkState.Stopped(FieldStop.POSSESSION_CLOSED) }
    }

    @Test
    fun theSupervisorOpensThePossessionGivesItsOrdersOnceWatchesTheBoardAndClosesIt() = runBlocking {
        // Sin corte conocido no hay nada que ordenar ni que cerrar.
        supervisor.message("s-1", "nadie lo oye")
        assertTrue(database.fieldDao().outgoing("s-1").first().isEmpty())
        assertEquals(FieldAnswer.Refused(FieldLink.POSSESSION_NOT_OPEN), supervisor.close("s-1"))

        // Abre el corte del turno: el servicio dice cuál es y cuándo acaba, y queda en el dispositivo.
        assertEquals(FieldAnswer.Done, supervisor.open("s-1", "SH-000001"))
        assertEquals(listOf("s-1"), service.opened.single().shiftIdsList)
        assertFalse(service.opened.single().hasEndsAt())
        assertEquals("po-1" to now.plusSeconds(3600).toEpochMilli(), database.fieldDao().sessionOnce("s-1")!!.let { it.possessionId to it.endsAt })
        // Abrirlo otra vez es un no del servicio, con su motivo.
        assertEquals(FieldLink.SHIFT_ALREADY_IN_OPEN_POSSESSION, (supervisor.open("s-1", "SH-000001") as FieldAnswer.Refused).reason)

        // Un dispositivo del equipo está dentro.
        link.join("s-1", "SH-000001")
        await { link.state.value == FieldLinkState.Live }

        // Un mensaje: sale con quien lo da, recortado, y el equipo lo oye.
        supervisor.message("s-1", "  Tren de trabajos en la via 2 ")
        await { sent().singleOrNull()?.state == FieldKinds.APPLIED }
        val message = service.issued.single()
        assertEquals(Triple("po-1", "luis.gil", "Tren de trabajos en la via 2"), Triple(message.possessionId, message.supervisorMessage.author, message.supervisorMessage.text))
        await { alerts.size == 1 }

        // El desalojo, con la respuesta perdida: se repite con la misma clave y el servicio lo da una sola vez.
        service.loseAnswers = true
        supervisor.evacuate("s-1", "Tormenta electrica", now.plusSeconds(600).toEpochMilli())
        await { service.issued.count { it.hasEvacuateNow() } >= 2 }
        assertEquals(FieldKinds.PENDING, sent().first().state)
        service.loseAnswers = false
        await { sent().first().state == FieldKinds.APPLIED }
        val evacuations = service.issued.filter { it.hasEvacuateNow() }
        assertEquals(1, evacuations.map { it.idempotencyKey }.toSet().size)
        assertEquals("Tormenta electrica" to now.plusSeconds(600).epochSecond, evacuations.first().evacuateNow.let { it.reason to it.clearBy.seconds })
        await { alerts.size == 2 }
        assertEquals(1, database.fieldDao().commands("s-1").first().count { it.kind == FieldKinds.EVACUATE })

        // El cambio de ventana: quien lo da ve el final nuevo.
        supervisor.changeWindow("s-1", now.plusSeconds(1800).toEpochMilli())
        await { sent().first().state == FieldKinds.APPLIED && sent().size == 3 }
        assertEquals(now.plusSeconds(1800).epochSecond, service.issued.last().windowChanged.endsAt.seconds)
        assertEquals(now.plusSeconds(1800).toEpochMilli(), database.fieldDao().sessionOnce("s-1")!!.endsAt)

        // El tablero: quién está, dónde, y quién falta por acusar. Un corte de red deja el último a la vista y vuelve solo.
        val boards = MutableStateFlow(FieldBoardState())
        val watching = launch { supervisor.board("s-1", "po-1").collect { boards.value = it } }
        service.board.value = PossessionBoard.newBuilder().setVersion(1).setEndsAt(stamp(now.plusSeconds(1800)))
            .addTeams(TeamState.newBuilder().setShiftId("s-1").setTeamCode("A").setLiveness(TeamState.Liveness.CONNECTED).setKp("34.271").setBatteryPct(87).setLastSeen(stamp(now)))
            .addCommands(CommandState.newBuilder().setCommandId("c-2").setKind("EVACUATE_NOW").setIssuedAt(stamp(now)).addPending("A").addSentTo("A")).build()
        await { boards.value.live && boards.value.board?.version == 1L }
        val board = boards.value.board!!
        assertEquals(listOf("A", "CONNECTED", "34.271", "87", "false"), board.teams.single().let { listOf(it.teamCode, it.liveness, it.kp, it.batteryPct.toString(), it.clearOfTrack.toString()) })
        assertEquals(listOf("A") to emptyList<String>(), board.commands.single().let { it.pending to it.ackedBy })
        assertFalse(board.allClear)
        assertTrue(service.tokens.seen.all { it.startsWith("Bearer ") })
        service.boardCut.value++
        await { !boards.value.live && boards.value.board?.version == 1L }
        service.board.value = service.board.value!!.toBuilder().setVersion(2).setAllClear(true).build()
        await { boards.value.live && boards.value.board?.version == 2L }

        // Una orden que no llega al servicio no sale sola pasado su plazo: queda a la vista, sin emitir, y se quita.
        service.unaryDown = true
        val before = service.issued.size
        supervisor.message("s-1", "Llega tarde")
        await { sent().first().state == FieldKinds.PENDING }
        supervisorClock.at = now.plusSeconds(180)
        await { sent().first().let { it.state == FieldKinds.REJECTED && it.reason == FieldSupervisor.EXPIRED } }
        service.unaryDown = false
        supervisor.flush()
        assertEquals(before, service.issued.size)
        // Sin respuesta al cerrar: no se sabe, y el corte sigue siendo el del turno.
        service.unaryDown = true
        assertEquals(FieldAnswer.NoAnswer, supervisor.close("s-1"))
        service.unaryDown = false
        supervisor.discard(sent().first().key)
        assertEquals(3, sent().size)
        // Una emitida no se quita.
        supervisor.discard(sent().first().key)
        assertEquals(3, sent().size)

        // Cerrar con un equipo en la vía: el servicio dice quién; a la fuerza, con su motivo.
        service.pendingTeams = "A, B"
        assertEquals(FieldAnswer.Refused(FieldLink.POSSESSION_NOT_ALL_CLEAR, "A, B"), supervisor.close("s-1"))
        assertEquals(FieldAnswer.Done, supervisor.close("s-1", force = true, reason = " Equipo A sin cobertura, confirmado por radio "))
        assertEquals(Triple("po-1", true, "Equipo A sin cobertura, confirmado por radio"), service.closed.last().let { Triple(it.possessionId, it.force, it.reason) })
        // El corte deja de ser el del turno, el tablero se acaba y el equipo sale.
        await { boards.value.ended == FieldBoardEnd.CLOSED }
        await { link.state.value == FieldLinkState.Stopped(FieldStop.POSSESSION_CLOSED) }
        assertNull(database.fieldDao().sessionOnce("s-1")!!.possessionId)
        assertEquals(0L, database.fieldDao().sessionOnce("s-1")!!.lastCommandSequence)
        watching.cancel()
    }

    @Test
    fun aCloseWhoseAnswerWasLostIsDoneAndTheBoardOfSomeoneNotAllowedEnds() = runBlocking {
        assertEquals(FieldAnswer.Done, supervisor.open("s-1", "SH-000001", endsAt = now.plusSeconds(7200).toEpochMilli()))
        assertEquals(now.plusSeconds(7200).epochSecond, service.opened.single().endsAt.seconds)
        // El servicio cerró, pero la respuesta no llegó: repetirlo es «ya no está abierto», que es estar cerrado.
        service.loseAnswers = true
        assertEquals(FieldAnswer.NoAnswer, supervisor.close("s-1"))
        service.loseAnswers = false
        assertEquals("po-1", database.fieldDao().sessionOnce("s-1")!!.possessionId)
        assertEquals(FieldAnswer.Done, supervisor.close("s-1"))
        assertNull(database.fieldDao().sessionOnce("s-1")!!.possessionId)

        // Sin permiso para el tablero, se dice y no se insiste; un token caducado se renueva.
        service.boardRefusal = StatusException(Status.PERMISSION_DENIED)
        assertEquals(FieldBoardEnd.NOT_ALLOWED, supervisor.board("s-1", "po-9").first { it.ended != null }.ended)
        service.boardRefusal = null
        service.unaryRefusals += FakeFieldRefusals.refusal(Status.UNAUTHENTICATED, "TOKEN_EXPIRED")
        val tokens = service.tokens.seen.size
        assertEquals(FieldAnswer.Done, supervisor.open("s-1", "SH-000001"))
        assertEquals(2, service.tokens.seen.size - tokens)
        assertFalse(service.tokens.seen.last() == service.tokens.seen[tokens])
        // Lo que el servicio rechaza de una orden queda con su motivo, y no para a la siguiente.
        service.unaryRefusals += FakeFieldRefusals.refusal(Status.FAILED_PRECONDITION, FieldLink.POSSESSION_NOT_OPEN)
        supervisor.message("s-1", "uno")
        supervisor.message("s-1", "dos")
        await { sent().none { it.state == FieldKinds.PENDING } && sent().size == 2 }
        assertEquals(listOf("dos" to FieldKinds.APPLIED, "uno" to FieldKinds.REJECTED), sent().map { it.text to it.state })
        assertEquals(FieldLink.POSSESSION_NOT_OPEN, sent().last().reason)
    }

    @Test
    fun theVehicleAndTheTrackOfTheDeviceTravelInTheChannelAndARefusedVehicleIsSaid() = runBlocking {
        link.join("s-1", "SH-000001")
        await { link.state.value == FieldLinkState.Live }
        // Sin vehículo elegido no se dice ninguno, y la vía es la única del turno.
        assertEquals("", service.joins.single().vehicleId)
        await { service.heartbeats().isNotEmpty() }
        assertEquals(0L, service.heartbeats().first().heartbeat.trackId)

        // El vehículo viaja en el `Join`: elegirlo es volver a entrar. La vía, en cada latido.
        link.travelIn("s-1", "v-1", 7)
        await { service.joins.last().vehicleId == "v-1" && link.state.value == FieldLinkState.Live }
        await { service.heartbeats().last().heartbeat.trackId == 7L }
        // Cambiar solo de vía no reabre el canal.
        val joins = service.joins.size
        link.travelIn("s-1", "v-1", 8)
        await { service.heartbeats().last().heartbeat.trackId == 8L }
        assertEquals(joins, service.joins.size)

        // Un vehículo que no es del turno: el servicio lo dice, se deja de mandar y queda dicho.
        service.strangers += "v-9"
        link.travelIn("s-1", "v-9", 8)
        await { database.fieldDao().sessionOnce("s-1")!!.vehicleRefused }
        assertNull(database.fieldDao().sessionOnce("s-1")!!.vehicleId)
        // Elegir otro borra el aviso.
        link.travelIn("s-1", "v-1", 8)
        await { service.joins.last().vehicleId == "v-1" }
        assertFalse(database.fieldDao().sessionOnce("s-1")!!.vehicleRefused)
    }

    @Test
    fun tasksGoThroughTheChannelInTheCutTheBacklogIsUploadedInOrderAndWhatIsNotCarriedGoesBack() = runBlocking {
        fun started(operation: Long, task: String) = TaskEventDraft(operation, "s-1", "o-1", task, now.toEpochMilli(), "START_TASK\n{}")
        fun completed(operation: Long, task: String) =
            TaskEventDraft(operation, "s-1", "o-1", task, now.toEpochMilli(), "COMPLETE_TASK\n{}", TaskCompletion("Revisado", false, listOf(TaskDefect("HIGH", "Hilo alto"))))

        // Fuera del corte el canal no se queda nada: la tarea va por la API de mantenimiento.
        assertFalse(link.offer(started(1, "tk-1")))
        link.join("s-1", "SH-000001")
        await { link.state.value == FieldLinkState.Live }

        // Dentro, sí: sale en vivo con su secuencia, y la misma operación ofrecida dos veces viaja una.
        assertTrue(link.offer(started(1, "tk-1")))
        assertTrue(link.offer(started(1, "tk-1")))
        assertTrue(link.offer(completed(2, "tk-1")))
        await { tasksApplied.size == 2 }
        val live = service.events()
        assertEquals(listOf(1L, 2L), live.map { it.sequence })
        assertEquals("o-1" to "tk-1", live[0].taskStarted.let { it.orderId to it.taskId })
        val completion = live[1].taskCompleted
        assertEquals(listOf("tk-1", "Revisado", "false", "DEFECT_SEVERITY_HIGH", "Hilo alto"), listOf(completion.taskId, completion.notes, completion.workComplete.toString(), completion.defectsList.single().severity.name, completion.defectsList.single().description))
        assertTrue(service.syncs.isEmpty())

        // Sin cobertura se apuntan dos tareas y un acuse. Al volver, lo atrasado sube por `SyncBufferedEvents`, con su
        // `Join` delante y en orden, antes de seguir en vivo; el resultado de cada una llega por el canal.
        val order = service.issue(requiresAck = true) { setEvacuateNow(EvacuateNow.newBuilder().setReason("Desalojo")) }
        await { alerts.size == 1 }
        service.reachable = false
        service.cut()
        await { link.state.value == FieldLinkState.Waiting(FieldWait.NO_NETWORK) }
        assertTrue(link.offer(started(3, "tk-2")))
        link.acknowledge(order, accepted = true, reason = null)
        assertTrue(link.offer(completed(4, "tk-2")))
        // mto-maintenance dirá que no a la última.
        service.rejectTasks["tk-2"] = "TRN-001: Task 2 is CANCELLED"
        service.reachable = true
        await { tasksReturned.size == 1 && database.fieldDao().pendingEventCount().first() == 0 }
        val upload = service.syncs.single()
        assertTrue(upload.first().hasJoin())
        assertEquals(listOf(3L, 4L, 5L), upload.drop(1).map { it.sequence })
        assertEquals(1, upload.map { it.deviceId }.toSet().size)
        // Cada evento, una vez en el servicio.
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), service.events().map { it.sequence })
        // Lo rechazado vuelve a la cola de mantenimiento con su motivo y su operación, una vez.
        assertEquals(Triple("tk-2", "START_TASK\n{}", "TRN-001: Task 2 is CANCELLED"), tasksReturned.first())
        await { tasksReturned.size == 2 }
        assertEquals("COMPLETE_TASK\n{}", tasksReturned[1].second)
        service.rejectTasks.clear()

        // Al servicio le falta algo por debajo que ya no va a subir: rechaza la tarea en vivo con BACKLOG_PENDING. No es
        // un no: el stream se reabre y la tarea sube por la subida, que admite el hueco.
        service.backlogPending = true
        val joins = service.joins.size
        assertTrue(link.offer(started(5, "tk-3")))
        await { service.syncs.size == 2 && tasksApplied.contains("tk-3") }
        assertTrue(service.joins.size > joins)
        assertEquals(2, tasksReturned.size)
        assertEquals(listOf(6L), service.syncs.last().drop(1).map { it.sequence })

        // La persona sale del corte con una tarea sin llevar: vuelve a la cola de mantenimiento, sin motivo, y sale por la API.
        service.reachable = false
        service.cut()
        await { link.state.value == FieldLinkState.Waiting(FieldWait.NO_NETWORK) }
        assertTrue(link.offer(started(6, "tk-4")))
        link.leave()
        assertEquals(Triple("tk-4", "START_TASK\n{}", null), tasksReturned.last())
        assertEquals(0, database.fieldDao().pendingEventCount().first())
        assertFalse(link.offer(started(7, "tk-5")))
    }

    @Test
    fun theCountdownAndTheReasonOfAClosureAreRead() {
        // La hora que escribe el responsable es la próxima vez que el reloj la marque.
        val zone = ZoneOffset.UTC
        assertEquals(Instant.parse("2026-12-22T23:40:00Z"), com.alejandro.mtomobile.feature.field.ui.parseClockTime(" 23:40 ", now, zone))
        assertEquals(Instant.parse("2026-12-23T05:05:00Z"), com.alejandro.mtomobile.feature.field.ui.parseClockTime("505", now, zone))
        assertEquals(Instant.parse("2026-12-23T22:00:00Z"), com.alejandro.mtomobile.feature.field.ui.parseClockTime("22.00", now, zone))
        assertNull(com.alejandro.mtomobile.feature.field.ui.parseClockTime("25:00", now, zone))
        assertNull(com.alejandro.mtomobile.feature.field.ui.parseClockTime("pronto", now, zone))
        assertEquals("1:05:09", com.alejandro.mtomobile.feature.field.ui.formatDuration(java.time.Duration.ofSeconds(3909)))
        assertEquals("5:09", com.alejandro.mtomobile.feature.field.ui.formatDuration(java.time.Duration.ofSeconds(309)))
        assertEquals("0:00", com.alejandro.mtomobile.feature.field.ui.formatDuration(java.time.Duration.ofSeconds(-5)))
        // El motivo viaja en los detalles binarios del estado; si no, en su descripción; si no está, nada.
        val refused = FakeFieldRefusals.refusal(Status.PERMISSION_DENIED, FieldLink.TEAM_NOT_ALLOWED)
        assertEquals(FieldLink.TEAM_NOT_ALLOWED, FieldLink.reasonOf(refused.status, refused.trailers))
        assertEquals(FieldLink.DEVICE_NOT_YOURS, FieldLink.reasonOf(Status.PERMISSION_DENIED.withDescription("DEVICE_NOT_YOURS"), null))
        assertNull(FieldLink.reasonOf(Status.PERMISSION_DENIED, Metadata()))
    }

    // ---- apoyo

    private suspend fun await(condition: suspend () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }

    private suspend fun sent() = database.fieldDao().outgoing("s-1").first()

    private fun stamp(at: Instant): Timestamp = Timestamp.newBuilder().setSeconds(at.epochSecond).build()

    private fun token(): TokenSet {
        val payload = """{"sub":"u-1","preferred_username":"luis.gil","jti":"${++tokenSerial}","exp":${now.epochSecond + 3600},"resource_access":{"mto-field-api":{"roles":["field-team"]}}}"""
        val encoder = Base64.getUrlEncoder().withoutPadding()
        return TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r", null, now.epochSecond + 3600)
    }

    /** Keycloak: cada renovación da un token distinto. */
    private inner class Oidc : OidcClient {
        override fun authorizationUrl(pending: PendingAuthorization) = "auth"
        override suspend fun exchangeCode(code: String, codeVerifier: String): TokenResult = error("no se canjea aquí")
        override suspend fun refresh(refreshToken: String): TokenResult = TokenResult.Success(token())
        override fun endSessionUrl(idToken: String?): String? = null
    }

    private class Store(private var tokens: TokenSet) : TokenStore {
        override suspend fun readTokens() = tokens
        override suspend fun writeTokens(tokens: TokenSet) { this.tokens = tokens }
        override suspend fun readPending(): PendingAuthorization? = null
        override suspend fun writePending(pending: PendingAuthorization) = Unit
        override suspend fun clearPending() = Unit
        override suspend fun clear() = Unit
    }

    /** mto-field simulado: lo que importa de su `TeamChannel`. */
    private inner class FakeField : FieldServiceGrpcKt.FieldServiceCoroutineImplBase() {
        val tokens = Tokens()
        val joins = CopyOnWriteArrayList<Join>()
        val received = CopyOnWriteArrayList<TeamMessage>()
        private val stored = CopyOnWriteArrayList<TeamMessage>()
        private val log = CopyOnWriteArrayList<FieldCommand>()
        @Volatile var refusal: StatusException? = null
        @Volatile var reachable = true
        @Volatile var swallowResults = false
        @Volatile private var live: Channel<FieldCommand>? = null

        fun heartbeats() = received.filter { it.hasHeartbeat() }

        // ---- las tareas y la subida de lo atrasado
        val syncs = CopyOnWriteArrayList<List<TeamMessage>>()
        /** Lo que mto-maintenance dirá que no, por tarea. */
        val rejectTasks = java.util.concurrent.ConcurrentHashMap<String, String>()
        /** Por el canal vivo no se admite una tarea: hay algo sin subir por debajo. */
        @Volatile var backlogPending = false

        private fun taskOf(message: TeamMessage): String? = when {
            message.hasTaskStarted() -> message.taskStarted.taskId
            message.hasTaskCompleted() -> message.taskCompleted.taskId
            else -> null
        }

        /** Guarda un evento una vez y contesta su resultado por la secuencia de órdenes. */
        private fun store(message: TeamMessage) {
            if (stored.none { it.sequence == message.sequence }) stored += message
            if (swallowResults) return
            val refusal = taskOf(message)?.let { rejectTasks[it] }
            issue {
                setEventResult(
                    EventResult.newBuilder().setSequence(message.sequence).apply {
                        if (refusal == null) setOutcome(EventResult.Outcome.APPLIED) else setOutcome(EventResult.Outcome.REJECTED).setReason(refusal)
                    },
                )
            }
        }

        override suspend fun syncBufferedEvents(requests: Flow<TeamMessage>): SyncResult {
            if (!reachable) throw StatusException(Status.UNAVAILABLE)
            val messages = ArrayList<TeamMessage>()
            requests.collect { messages += it }
            if (messages.firstOrNull()?.hasJoin() != true) throw StatusException(Status.FAILED_PRECONDITION.withDescription("JOIN_REQUIRED"))
            val events = messages.drop(1)
            if (events.zipWithNext().any { (a, b) -> b.sequence <= a.sequence }) throw StatusException(Status.INVALID_ARGUMENT.withDescription("OUT_OF_ORDER"))
            syncs += messages
            events.forEach(::store)
            return SyncResult.newBuilder().setLastAppliedSequence(stored.maxOfOrNull { it.sequence } ?: 0).setApplied(events.size).build()
        }

        // ---- lo del responsable
        val opened = CopyOnWriteArrayList<OpenPossessionRequest>()
        val closed = CopyOnWriteArrayList<ClosePossessionRequest>()
        val issued = CopyOnWriteArrayList<IssueCommandRequest>()
        private val byKey = java.util.concurrent.ConcurrentHashMap<String, IssueCommandResponse>()
        val board = MutableStateFlow<PossessionBoard?>(null)
        val boardCut = MutableStateFlow(0)
        /** Vehículos que no son del turno. */
        val strangers = CopyOnWriteArrayList<String>()
        val unaryRefusals = java.util.concurrent.ConcurrentLinkedQueue<StatusException>()
        @Volatile var boardRefusal: StatusException? = null
        @Volatile var unaryDown = false
        /** El servicio hace lo pedido y la respuesta se pierde. */
        @Volatile var loseAnswers = false
        @Volatile var pendingTeams = ""
        @Volatile private var open = false

        private fun unary() {
            if (unaryDown) throw StatusException(Status.UNAVAILABLE)
            unaryRefusals.poll()?.let { throw it }
        }

        override suspend fun openPossession(request: OpenPossessionRequest): Possession {
            unary()
            if (open) throw FakeFieldRefusals.refusal(Status.FAILED_PRECONDITION, FieldLink.SHIFT_ALREADY_IN_OPEN_POSSESSION)
            opened += request
            open = true
            return Possession.newBuilder().setId("po-1").setCode("PO-000001").addAllShiftIds(request.shiftIdsList)
                .setEndsAt(if (request.hasEndsAt()) request.endsAt else stamp(now.plusSeconds(3600))).build()
        }

        override suspend fun closePossession(request: ClosePossessionRequest): Possession {
            unary()
            if (!open) throw FakeFieldRefusals.refusal(Status.FAILED_PRECONDITION, FieldLink.POSSESSION_NOT_OPEN)
            if (pendingTeams.isNotEmpty() && !request.force) {
                throw FakeFieldRefusals.refusal(Status.FAILED_PRECONDITION, FieldLink.POSSESSION_NOT_ALL_CLEAR, "Possession po-1 still has teams on the track: $pendingTeams")
            }
            closed += request
            open = false
            close()
            if (loseAnswers) throw StatusException(Status.UNAVAILABLE)
            return Possession.newBuilder().setId(request.possessionId).build()
        }

        override suspend fun issueCommand(request: IssueCommandRequest): IssueCommandResponse {
            unary()
            issued += request
            // La clave de idempotencia: lo ya emitido se devuelve, no se emite otra vez.
            val response = byKey.getOrPut(request.idempotencyKey) {
                val id = issue(requiresAck = request.hasEvacuateNow()) {
                    when {
                        request.hasEvacuateNow() -> setEvacuateNow(request.evacuateNow)
                        request.hasWindowChanged() -> setWindowChanged(request.windowChanged)
                        else -> setSupervisorMessage(request.supervisorMessage)
                    }
                }
                IssueCommandResponse.newBuilder().setCommandId(id).build()
            }
            if (loseAnswers) throw StatusException(Status.UNAVAILABLE)
            return response
        }

        override fun watchPossessionBoard(request: WatchPossessionBoardRequest): Flow<PossessionBoard> = channelFlow {
            boardRefusal?.let { throw it }
            val cuts = boardCut.value
            launch { boardCut.first { it != cuts }.let { close(StatusException(Status.UNAVAILABLE)) } }
            // Se cierra sin error cuando el corte se cierra.
            launch { while (open) delay(10); close() }
            board.collect { it?.let { board -> send(board) } }
        }

        /** Los eventos guardados, sin repetidos: lo que el servicio de verdad tendría. */
        fun events(): List<TeamMessage> = stored.toList()

        /** Una orden del supervisor: toma su número y sale por el stream vivo, si lo hay. */
        @Synchronized
        fun issue(requiresAck: Boolean = false, build: FieldCommand.Builder.() -> Unit): String {
            val command = FieldCommand.newBuilder().setCommandId("c-${log.size + 1}").setSequence(log.size + 1L).setIssuedAt(stamp(now)).setRequiresAck(requiresAck).apply(build).build()
            log += command
            live?.trySend(command)
            return command.commandId
        }

        fun cut(cause: StatusException = StatusException(Status.UNAVAILABLE)) {
            live?.close(cause)
        }

        fun close() {
            live?.close()
        }

        override fun teamChannel(requests: Flow<TeamMessage>): Flow<FieldCommand> = channelFlow {
            if (!reachable) throw StatusException(Status.UNAVAILABLE)
            refusal?.let { throw it }
            val out = Channel<FieldCommand>(Channel.UNLIMITED)
            val reader = launch {
                requests.collect { message ->
                    received += message
                    when {
                        message.hasJoin() -> {
                            joins += message.join
                            if (message.join.vehicleId in strangers) {
                                issue { setEventResult(EventResult.newBuilder().setSequence(0).setOutcome(EventResult.Outcome.REJECTED).setReason("VEHICLE_NOT_IN_SHIFT: not a vehicle of the shift")) }
                            }
                            val applied = stored.maxOfOrNull { it.sequence } ?: 0
                            // El `Welcome`, lo posterior a lo que el dispositivo dice tener, en orden, y después lo nuevo:
                            // todo por la misma cola, y el stream ya es el vivo antes de que el `Welcome` salga. Si no,
                            // el dispositivo podía verse «en vivo» antes de que al simulado se le pudiera cortar ese stream.
                            synchronized(this@FakeField) {
                                out.trySend(
                                    FieldCommand.newBuilder().setWelcome(
                                        Welcome.newBuilder().setPossessionId("po-1").setServerTime(stamp(now.plusSeconds(5))).setEndsAt(stamp(now.plusSeconds(3600))).setLastAppliedSequence(applied),
                                    ).build(),
                                )
                                log.filter { it.sequence > message.join.lastCommandSequence }.forEach { out.trySend(it) }
                                live = out
                            }
                        }
                        message.sequence > 0 -> {
                            if (backlogPending && taskOf(message) != null) {
                                issue { setEventResult(EventResult.newBuilder().setSequence(message.sequence).setOutcome(EventResult.Outcome.REJECTED).setReason("BACKLOG_PENDING: upload #${message.sequence} leaves a gap")) }
                            } else {
                                // Lo repetido se descarta por (dispositivo, secuencia).
                                store(message)
                            }
                        }
                    }
                }
            }
            try {
                for (command in out) send(command)
            } finally {
                if (live === out) live = null
                reader.cancel()
            }
        }
    }

    /** Un cierre con su motivo como lo manda el real: dentro de los detalles binarios del estado. */
    private object FakeFieldRefusals {
        fun refusal(status: Status, reason: String, description: String = "Join refused"): StatusException {
            val trailers = Metadata()
            trailers.put(Metadata.Key.of("grpc-status-details-bin", Metadata.BINARY_BYTE_MARSHALLER), ("\u0008\u0007\u0012\u0003msg\u001a" + "type.googleapis.com/google.rpc.ErrorInfo" + reason + "mto-field").toByteArray(Charsets.ISO_8859_1))
            return StatusException(status.withDescription(description), trailers)
        }
    }

    private class Tokens : ServerInterceptor {
        val seen = CopyOnWriteArrayList<String>()
        override fun <Q, A> interceptCall(call: ServerCall<Q, A>, headers: Metadata, next: ServerCallHandler<Q, A>): ServerCall.Listener<Q> {
            seen += headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)).orEmpty()
            return next.startCall(call, headers)
        }
    }
}
