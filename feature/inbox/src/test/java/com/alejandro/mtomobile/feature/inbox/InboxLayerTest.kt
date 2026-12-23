package com.alejandro.mtomobile.feature.inbox

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.TokenSet
import com.alejandro.mtomobile.core.auth.oidc.OidcClient
import com.alejandro.mtomobile.core.auth.oidc.PendingAuthorization
import com.alejandro.mtomobile.core.auth.oidc.TokenResult
import com.alejandro.mtomobile.core.auth.store.TokenStore
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.alejandro.mtomobile.core.network.ApiConfig
import com.alejandro.mtomobile.core.network.ApiErrorInterceptor
import com.alejandro.mtomobile.core.network.BearerInterceptor
import com.alejandro.mtomobile.core.network.CorrelationIdInterceptor
import com.alejandro.mtomobile.core.network.NetworkModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.CopyOnWriteArrayList

/** La bandeja de avisos en JVM: Retrofit de verdad contra un mto-notification simulado, y la base de verdad. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxLayerTest {

    private val now = Instant.parse("2026-12-23T08:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = MockWebServer()
    private val service = Service()
    private val announced = CopyOnWriteArrayList<String>()
    private var syncRequests = 0
    private lateinit var database: MtoDatabase
    private lateinit var repository: InboxRepository

    @Before
    fun start() {
        server.dispatcher = service
        server.start()
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MtoDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun stop() {
        server.close()
        database.close()
        scope.cancel()
    }

    @Test
    fun whatIsNewSoundsOnceAndWhatWasAlreadyThereNeverDoes() = runBlocking {
        val sync = synchronizer()
        assertEquals(InboxSync.DONE, sync.sync())

        // La primera vez: la bandeja entera, lo más reciente primero, y nada suena (ya estaba ahí).
        assertEquals(listOf("n-2", "n-1"), repository.items.first().map { it.id })
        assertEquals(1, repository.unread.first())
        assertTrue(announced.isEmpty())
        assertEquals("createdAt,desc", service.inboxRequests.single().queryParameter("sort"))

        // Llega uno nuevo: suena una vez, aunque se vuelva a preguntar.
        service.items += """{"id":"n-3","category":"MAINTENANCE","severity":"CRITICAL","title":"Orden urgente MO-000012","body":"Rotura de hilo","link":"/mantenimiento/ordenes/x","createdAt":"2026-12-23T07:59:00Z","read":false}"""
        assertEquals(InboxSync.DONE, sync.sync())
        assertEquals(InboxSync.DONE, sync.sync())
        assertEquals(listOf("Orden urgente MO-000012"), announced.toList())
        assertEquals(listOf("n-3", "n-2", "n-1"), repository.items.first().map { it.id })
        assertEquals(2, repository.unread.first())

        // Lo que deja de estar en la bandeja se va del dispositivo.
        service.items.removeIf { it.contains("n-1") }
        sync.sync()
        assertEquals(listOf("n-3", "n-2"), repository.items.first().map { it.id })
    }

    @Test
    fun whatIsReadOnTheDeviceIsToldToTheServiceWhenThereIsCoverage() = runBlocking {
        val sync = synchronizer()
        sync.sync()
        service.down = true

        // Sin cobertura: leído aquí al momento, y se pide una sincronización.
        repository.markRead("n-2")
        assertEquals(0, repository.unread.first())
        assertEquals(1, syncRequests)
        assertEquals(InboxSync.OFFLINE, sync.sync())
        assertTrue(repository.items.first().first().read)

        // Con cobertura se le dice al servicio; una pasada más no lo repite.
        service.down = false
        assertEquals(InboxSync.DONE, sync.sync())
        assertEquals(InboxSync.DONE, sync.sync())
        assertEquals(listOf("/api/notifications/inbox/n-2/read"), service.reads.toList())
        assertEquals(0, repository.unread.first())

        // Uno que ya no es suyo (NTF-404): no hay nada que marcar, y no se reintenta.
        service.items += """{"id":"n-9","title":"De otro","createdAt":"2026-12-23T07:00:00Z","read":false}"""
        sync.sync()
        service.items.removeIf { it.contains("n-9") }
        repository.markAllRead()
        assertEquals(InboxSync.DONE, sync.sync())
        assertEquals(InboxSync.DONE, sync.sync())
        assertEquals(1, service.reads.count { it.endsWith("/n-9/read") })
        assertEquals(listOf("n-2", "n-1"), repository.items.first().map { it.id })
    }

    @Test
    fun withoutThePermissionNothingIsAsked() = runBlocking {
        val sync = synchronizer(allowed = false)
        assertEquals(InboxSync.NOT_ALLOWED, sync.sync())
        assertEquals(0, server.requestCount)
        assertEquals(false, repository.allowed.first())
    }

    private fun synchronizer(allowed: Boolean = true): InboxSynchronizer {
        val roles = if (allowed) "\"notification-inbox\"" else ""
        val payload = """{"sub":"u-1","preferred_username":"luis.gil","exp":${now.epochSecond + 3600},"resource_access":{"mto-notification-api":{"roles":[$roles]}}}"""
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val token = TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r", null, now.epochSecond + 3600)
        val sessions = SessionManager(NoOidc, FixedStore(token), clock, scope)
        runBlocking { sessions.accessToken() }
        val client = NetworkModule.apiHttpClient(ApiErrorInterceptor(), CorrelationIdInterceptor(), BearerInterceptor(sessions))
        val api = NetworkModule.retrofit(ApiConfig(server.url("/").toString()), client, NetworkModule.json()).create(InboxApi::class.java)
        val synchronizer = InboxSynchronizer(
            api, database.inboxDao(), database.syncStateDao(), LocalDataOwner(database, Dispatchers.Unconfined), sessions, { announced += it.title }, clock,
        )
        repository = InboxRepository(database.inboxDao(), synchronizer, sessions, { syncRequests++ }, scope)
        return synchronizer
    }

    /** mto-notification simulado: la bandeja de la persona, con claves de más. */
    private class Service : Dispatcher() {
        val items = CopyOnWriteArrayList(
            listOf(
                """{"id":"n-2","ruleKey":"r","category":"PRODUCTION","severity":"WARNING","title":"Parte rechazado","body":"Falta la firma","createdAt":"2026-12-23T06:00:00Z","read":false,"readAt":null}""",
                """{"id":"n-1","category":"STOCK","severity":"INFO","title":"Bajo minimo","createdAt":"2026-12-22T06:00:00Z","read":true}""",
            ),
        )
        val inboxRequests = CopyOnWriteArrayList<okhttp3.HttpUrl>()
        val reads = CopyOnWriteArrayList<String>()
        @Volatile var down = false

        private fun json(code: Int, body: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (down) return json(503, """{"status":503}""")
            val path = request.url.encodedPath
            if (request.method == "POST") {
                reads += path
                val id = path.substringBeforeLast("/read").substringAfterLast('/')
                val item = items.firstOrNull { it.contains("\"id\":\"$id\"") } ?: return json(404, """{"status":404,"errorCode":"NTF-404","message":"No es tuya"}""")
                items[items.indexOf(item)] = item.replace("\"read\":false", "\"read\":true")
                return json(200, item)
            }
            inboxRequests += request.url
            // La más reciente primero, como la ordena el servicio.
            val sorted = items.sortedByDescending { Regex("\"createdAt\":\"([^\"]+)\"").find(it)!!.groupValues[1] }
            return json(200, """{"content":[${sorted.joinToString(",")}],"page":{"number":0,"size":100,"totalElements":${items.size},"totalPages":1}}""")
        }
    }

    private object NoOidc : OidcClient {
        override fun authorizationUrl(pending: PendingAuthorization) = "auth"
        override suspend fun exchangeCode(code: String, codeVerifier: String): TokenResult = error("no se canjea aquí")
        override suspend fun refresh(refreshToken: String): TokenResult = error("no se renueva aquí")
        override fun endSessionUrl(idToken: String?): String? = null
    }

    private class FixedStore(private val tokens: TokenSet) : TokenStore {
        override suspend fun readTokens() = tokens
        override suspend fun writeTokens(tokens: TokenSet) = Unit
        override suspend fun readPending(): PendingAuthorization? = null
        override suspend fun writePending(pending: PendingAuthorization) = Unit
        override suspend fun clearPending() = Unit
        override suspend fun clear() = Unit
    }
}
