package com.alejandro.mtomobile.feature.field

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.alejandro.mtofield.grpc.v1.EvacuateNow
import com.alejandro.mtofield.grpc.v1.EventResult
import com.alejandro.mtofield.grpc.v1.FieldCommand
import com.alejandro.mtofield.grpc.v1.FieldServiceGrpcKt
import com.alejandro.mtofield.grpc.v1.Join
import com.alejandro.mtofield.grpc.v1.SupervisorMessage
import com.alejandro.mtofield.grpc.v1.TeamMessage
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
import com.alejandro.mtomobile.feature.field.data.FieldAlerts
import com.alejandro.mtomobile.feature.field.data.FieldChannelFactory
import com.alejandro.mtomobile.feature.field.data.FieldDeviceInfo
import com.alejandro.mtomobile.feature.field.data.FieldKinds
import com.alejandro.mtomobile.feature.field.data.FieldLink
import com.alejandro.mtomobile.feature.field.data.FieldLinkState
import com.alejandro.mtomobile.feature.field.data.FieldPresence
import com.alejandro.mtomobile.feature.field.data.FieldStop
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
    private lateinit var database: MtoDatabase
    private lateinit var link: FieldLink

    @Before
    fun start() {
        server.start()
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MtoDatabase::class.java).allowMainThreadQueries().build()
        val sessions = SessionManager(Oidc(), Store(token()), clock, scope)
        runBlocking { sessions.accessToken() }
        link = FieldLink(
            database, FieldChannelFactory { InProcessChannelBuilder.forName(name).directExecutor().build() }, sessions, clock,
            FieldAlerts { alerts += it },
            object : FieldPresence {
                override fun onJoined() { presence += "joined" }
                override fun onLeft() { presence += "left" }
            },
            FieldDeviceInfo { 87 }, FieldTimings(heartbeat = 40, retryMin = 20, retryMax = 60, possessionRetry = 40), scope,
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
    fun theCountdownAndTheReasonOfAClosureAreRead() {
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
                            // Lo repetido se descarta por (dispositivo, secuencia).
                            if (stored.none { it.sequence == message.sequence }) stored += message
                            if (!swallowResults) {
                                issue { setEventResult(EventResult.newBuilder().setSequence(message.sequence).setOutcome(EventResult.Outcome.APPLIED)) }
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
        fun refusal(status: Status, reason: String): StatusException {
            val trailers = Metadata()
            trailers.put(Metadata.Key.of("grpc-status-details-bin", Metadata.BINARY_BYTE_MARSHALLER), ("\u0008\u0007\u0012\u0003msg\u001a" + "type.googleapis.com/google.rpc.ErrorInfo" + reason + "mto-field").toByteArray(Charsets.ISO_8859_1))
            return StatusException(status.withDescription("Join refused"), trailers)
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
