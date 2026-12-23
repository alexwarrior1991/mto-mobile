package com.alejandro.mtomobile.core.network

import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.TokenSet
import com.alejandro.mtomobile.core.auth.oidc.OidcClient
import com.alejandro.mtomobile.core.auth.oidc.PendingAuthorization
import com.alejandro.mtomobile.core.auth.oidc.TokenResult
import com.alejandro.mtomobile.core.auth.store.TokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

/** La cadena de interceptores real contra un gateway simulado: el Bearer, la correlación y cada fallo con su tipo. */
class NetworkLayerTest {

    private val now = 1_800_000_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = MockWebServer()
    private val oidc = FakeOidc()

    @Before
    fun start() = server.start()

    @After
    fun stop() {
        server.close()
        scope.cancel()
    }

    @Test
    fun everyCallCarriesTheBearerAndANewCorrelationId() {
        server.enqueue(MockResponse.Builder().code(200).build())
        server.enqueue(MockResponse.Builder().code(200).build())
        val client = client(token("a", expiresIn = 300))

        client.newCall(get()).execute().close()
        client.newCall(get()).execute().close()

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("Bearer ${token("a", 300).accessToken}", first.headers["Authorization"])
        assertTrue(first.headers[CORRELATION_HEADER]!!.length == 36)
        assertNotEquals(first.headers[CORRELATION_HEADER], second.headers[CORRELATION_HEADER])
    }

    @Test
    fun a401RenewsTheTokenAndRepeatsOnce() {
        server.enqueue(MockResponse.Builder().code(401).build())
        server.enqueue(MockResponse.Builder().code(200).build())
        oidc.onRefresh = { TokenResult.Success(token("b", 300)) }

        client(token("a", 300)).newCall(get()).execute().close()

        server.takeRequest()
        assertEquals("Bearer ${token("b", 300).accessToken}", server.takeRequest().headers["Authorization"])
        assertEquals(1, oidc.refreshes)
    }

    @Test
    fun aSecond401IsASessionThatNoLongerWorks() {
        server.enqueue(MockResponse.Builder().code(401).build())
        server.enqueue(MockResponse.Builder().code(401).build())
        oidc.onRefresh = { TokenResult.Success(token("b", 300)) }

        assertThrows(ApiException.SessionExpired::class.java) { client(token("a", 300)).newCall(get()).execute() }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun withNobodyInNoCallGoesOut() {
        assertThrows(ApiException.SessionExpired::class.java) { client(null).newCall(get()).execute() }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun keycloakNotAnsweringIsUnreachableAndTheCallNeverLeaves() {
        oidc.onRefresh = { TokenResult.Unreachable(IOException("sin red")) }
        assertThrows(ApiException.Unreachable::class.java) { client(token("a", expiresIn = -60)).newCall(get()).execute() }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aConflictOfProductionKeepsItsCodeItsDetailAndItsReference() {
        server.enqueue(
            json(409, """{"status":409,"error":"Conflict","message":"El elemento ya esta hecho","errorCode":"PRG-001","correlationId":"ref-1"}"""),
        )
        val e = assertThrows(ApiException.Conflict::class.java) { client(token("a", 300)).newCall(get()).execute() }
        assertEquals("PRG-001", e.problem.code)
        assertEquals("El elemento ya esta hecho", e.problem.detail)
        assertEquals("ref-1", e.problem.reference)
    }

    @Test
    fun aProblemJsonOfConfigurationIsReadByItsOwnKeysWithItsFieldErrors() {
        server.enqueue(
            json(400, """{"code":"VAL-000","detail":"Datos no validos","traceId":"t-1","errors":[{"field":"kp","code":"X","message":"No valido"}]}"""),
        )
        val e = assertThrows(ApiException.Validation::class.java) { client(token("a", 300)).newCall(get()).execute() }
        assertEquals("VAL-000", e.problem.code)
        assertEquals("t-1", e.problem.reference)
        assertEquals(listOf(FieldError("kp", "No valido")), e.problem.fieldErrors)
    }

    @Test
    fun anHtmlBodyIsNeverShownAndTheReferenceIsTheIdThatWasSent() {
        server.enqueue(MockResponse.Builder().code(403).addHeader("Content-Type", "text/html").body("<html>Forbidden</html>").build())
        val e = assertThrows(ApiException.Forbidden::class.java) { client(token("a", 300)).newCall(get()).execute() }
        assertNull(e.problem.detail)
        assertEquals(server.takeRequest().headers[CORRELATION_HEADER], e.problem.reference)
    }

    @Test
    fun a503InvitesToRetryAndA504DoesNotSayWhetherItWasDone() {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "5").body("""{"service":"mto-production"}""").build())
        server.enqueue(json(504, """{"service":"mto-production","correlationId":"ref-504"}"""))
        val client = client(token("a", 300))

        val unavailable = assertThrows(ApiException.Unavailable::class.java) { client.newCall(get()).execute() }
        assertEquals(5L, unavailable.problem.retryAfterSeconds)
        val unanswered = assertThrows(ApiException.Unanswered::class.java) { client.newCall(get()).execute() }
        assertEquals("ref-504", unanswered.reference)
    }

    @Test
    fun aGatewayThatDoesNotListenIsUnreachableAndOneThatHangsUpIsUnanswered() {
        val client = client(token("a", 300))
        server.enqueue(MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build())
        assertThrows(ApiException.Unanswered::class.java) { client.newCall(get()).execute() }

        val url = server.url("/api/production/progress")
        server.close()
        assertThrows(ApiException.Unreachable::class.java) { client.newCall(Request.Builder().url(url).build()).execute() }
    }

    // ---- apoyo

    private fun get() = Request.Builder().url(server.url("/api/production/progress")).build()

    private fun client(stored: TokenSet?): OkHttpClient {
        val sessions = SessionManager(oidc, FakeStore(stored), Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC), scope)
        return NetworkModule.apiHttpClient(ApiErrorInterceptor(), CorrelationIdInterceptor(), BearerInterceptor(sessions))
    }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun token(marker: String, expiresIn: Long): TokenSet {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val payload = """{"sub":"u-1","exp":${now + expiresIn},"jti":"$marker"}"""
        return TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r-1", null, now + expiresIn)
    }

    private class FakeOidc : OidcClient {
        var refreshes = 0
        var onRefresh: suspend () -> TokenResult = { error("no se esperaba una renovación") }
        override fun authorizationUrl(pending: PendingAuthorization) = "auth"
        override suspend fun exchangeCode(code: String, codeVerifier: String): TokenResult = error("no se canjea aquí")
        override suspend fun refresh(refreshToken: String): TokenResult {
            refreshes++
            return onRefresh()
        }

        override fun endSessionUrl(idToken: String?): String? = null
    }

    private class FakeStore(private var tokens: TokenSet?) : TokenStore {
        override suspend fun readTokens() = tokens
        override suspend fun writeTokens(tokens: TokenSet) { this.tokens = tokens }
        override suspend fun readPending(): PendingAuthorization? = null
        override suspend fun writePending(pending: PendingAuthorization) = Unit
        override suspend fun clearPending() = Unit
        override suspend fun clear() { tokens = null }
    }
}
