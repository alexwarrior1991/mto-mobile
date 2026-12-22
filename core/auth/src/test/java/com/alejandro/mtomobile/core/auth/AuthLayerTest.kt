package com.alejandro.mtomobile.core.auth

import app.cash.turbine.test
import com.alejandro.mtomobile.core.auth.oidc.JwtClaims
import com.alejandro.mtomobile.core.auth.oidc.OidcClient
import com.alejandro.mtomobile.core.auth.oidc.OkHttpOidcClient
import com.alejandro.mtomobile.core.auth.oidc.PendingAuthorization
import com.alejandro.mtomobile.core.auth.oidc.Pkce
import com.alejandro.mtomobile.core.auth.oidc.TokenResult
import com.alejandro.mtomobile.core.auth.store.TokenStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

/** La capa de sesión entera, en JVM: PKCE, los claims, el cliente OIDC contra un Keycloak simulado y el gestor de sesión. */
class AuthLayerTest {

    private val now = 1_800_000_000L
    private val clock: Clock = Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC)
    private val config = AuthConfig("http://auth.test/realms/mto", "mto-mobile", "com.alejandro.mtomobile:/oauth2redirect")

    // ---- PKCE y claims

    @Test
    fun theChallengeIsTheS256OfTheVerifierOfRfc7636() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challengeOf("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun everyPendingAuthorizationIsDifferent() {
        val a = Pkce.newPending()
        val b = Pkce.newPending()
        assertFalse(a.state == b.state || a.nonce == b.nonce || a.codeVerifier == b.codeVerifier)
        assertTrue(a.codeVerifier.length >= 43)
    }

    @Test
    fun theSessionComesFromTheClientRolesOfTheAccessTokenAndARealmRoleGrantsNothing() {
        val session = JwtClaims.sessionOf(
            jwt(
                """{"sub":"u-1","preferred_username":"jefe.equipo","name":"Jefe de Equipo","exp":${now + 300},
                   "realm_access":{"roles":["production-write"]},
                   "resource_access":{"mto-production-api":{"roles":["production-read","production-write"]}}}""",
            ),
        )!!
        assertEquals("u-1", session.userId)
        assertEquals("jefe.equipo", session.username)
        assertEquals("Jefe de Equipo", session.displayName)
        assertTrue(session.hasAll("mto-production-api", "production-read", "production-write"))
        assertFalse(session.has("mto-production-api", "production-supervise"))
        assertFalse(session.has("mto-maintenance-api", "production-write"))
    }

    @Test
    fun aTokenThatCannotBeReadGivesNoSession() {
        assertNull(JwtClaims.sessionOf("not-a-jwt"))
        assertNull(JwtClaims.sessionOf(jwt("""{"preferred_username":"sin.sub"}""")))
    }

    @Test
    fun aTokenSetNeverPrintsItsTokens() {
        assertFalse(TokenSet("secret-access", "secret-refresh", "secret-id", now).toString().contains("secret"))
    }

    // ---- el cliente OIDC contra un Keycloak simulado

    @Test
    fun theAuthorizationUrlCarriesPkceTheStateAndOfflineAccess() {
        val pending = PendingAuthorization("st", "no", "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        val url = oidc(config).authorizationUrl(pending).toHttpUrl()
        assertEquals("/realms/mto/protocol/openid-connect/auth", url.encodedPath)
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals("mto-mobile", url.queryParameter("client_id"))
        assertEquals(config.redirectUri, url.queryParameter("redirect_uri"))
        assertEquals("openid profile offline_access", url.queryParameter("scope"))
        assertEquals("st", url.queryParameter("state"))
        assertEquals("no", url.queryParameter("nonce"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", url.queryParameter("code_challenge"))
    }

    @Test
    fun exchangingTheCodeSendsTheVerifierAndReadsTheTokens() = withKeycloak { server, client ->
        val access = jwt("""{"sub":"u-1","exp":${now + 300}}""")
        server.enqueue(json(200, """{"access_token":"$access","refresh_token":"r-1","id_token":"i-1","expires_in":300,"new_key":true}"""))

        val result = client.exchangeCode("the-code", "the-verifier") as TokenResult.Success

        assertEquals(TokenSet(access, "r-1", "i-1", now + 300), result.tokens)
        val form = server.takeRequest().body!!.utf8()
        assertTrue(form.contains("grant_type=authorization_code"))
        assertTrue(form.contains("code=the-code"))
        assertTrue(form.contains("code_verifier=the-verifier"))
        assertTrue(form.contains("client_id=mto-mobile"))
    }

    @Test
    fun aRefreshWithoutANewRefreshTokenKeepsTheOldOne() = withKeycloak { server, client ->
        server.enqueue(json(200, """{"access_token":"${jwt("""{"sub":"u-1","exp":${now + 300}}""")}"}"""))
        val result = client.refresh("r-old") as TokenResult.Success
        assertEquals("r-old", result.tokens.refreshToken)
        assertTrue(server.takeRequest().body!!.utf8().contains("refresh_token=r-old"))
    }

    @Test
    fun invalidGrantIsARejectionAndA5xxOrAProxyPageIsNot() = withKeycloak { server, client ->
        server.enqueue(json(400, """{"error":"invalid_grant","error_description":"Token is not active"}"""))
        server.enqueue(json(503, """{"error":"temporarily_unavailable"}"""))
        server.enqueue(MockResponse.Builder().code(400).body("<html>Bad gateway</html>").build())

        val rejected = client.refresh("r") as TokenResult.Rejected
        assertTrue(rejected.isInvalidGrant)
        assertTrue(client.refresh("r") is TokenResult.Unreachable)
        assertTrue(client.refresh("r") is TokenResult.Unreachable)
    }

    @Test
    fun aKeycloakThatDoesNotListenIsUnreachable() = runTest {
        val server = MockWebServer().apply { start() }
        val issuer = server.url("/realms/mto").toString()
        server.close()
        val result = oidc(config.copy(issuer = issuer), StandardTestDispatcher(testScheduler)).refresh("r")
        assertTrue(result is TokenResult.Unreachable)
    }

    // ---- el gestor de sesión

    @Test
    fun withNothingStoredNobodyIsIn() = runTest {
        val sessions = sessions(FakeOidc(), FakeStore())
        runCurrent()
        assertEquals(SessionState.SignedOut(), sessions.state.value)
        assertEquals(AccessToken.SignedOut, sessions.accessToken())
    }

    @Test
    fun theStoredSessionOpensWithoutAskingKeycloak() = runTest {
        val oidc = FakeOidc()
        val sessions = sessions(oidc, FakeStore(tokens(expiresIn = 300)))
        sessions.state.test {
            assertEquals(SessionState.Loading, awaitItem())
            assertEquals("jefe.equipo", (awaitItem() as SessionState.SignedIn).session.username)
        }
        assertTrue(sessions.accessToken() is AccessToken.Available)
        assertEquals(0, oidc.refreshes)
    }

    @Test
    fun signingInChecksTheStateExchangesTheCodeAndStoresTheSession() = runTest {
        val store = FakeStore()
        val oidc = FakeOidc()
        val sessions = sessions(oidc, store)
        sessions.beginSignIn()
        val pending = store.pending!!
        oidc.onExchange = { TokenResult.Success(tokens(expiresIn = 300, nonce = pending.nonce)) }

        assertEquals(SignInResult.Failed("state-mismatch"), sessions.completeSignIn("${config.redirectUri}?code=c&state=otro"))
        assertEquals(SignInResult.Success, sessions.completeSignIn("${config.redirectUri}?state=${pending.state}&code=c%2F1"))

        assertEquals("c/1" to pending.codeVerifier, oidc.exchanged)
        assertTrue(sessions.state.value is SessionState.SignedIn)
        assertEquals(store.tokens, tokens(expiresIn = 300, nonce = pending.nonce))
        assertNull(store.pending)
    }

    @Test
    fun anIdTokenWithAnotherNonceIsNotASession() = runTest {
        val store = FakeStore()
        val oidc = FakeOidc().apply { onExchange = { TokenResult.Success(tokens(expiresIn = 300, nonce = "de-otro")) } }
        val sessions = sessions(oidc, store)
        sessions.beginSignIn()

        assertEquals(SignInResult.Failed("invalid-token"), sessions.completeSignIn("${config.redirectUri}?code=c&state=${store.pending!!.state}"))
        assertNull(store.tokens)
    }

    @Test
    fun keycloakNotAnsweringAtTheExchangeCanBeTriedAgain() = runTest {
        val store = FakeStore()
        val oidc = FakeOidc().apply { onExchange = { TokenResult.Unreachable(IOException()) } }
        val sessions = sessions(oidc, store)
        sessions.beginSignIn()
        val redirect = "${config.redirectUri}?code=c&state=${store.pending!!.state}"

        assertEquals(SignInResult.Unreachable, sessions.completeSignIn(redirect))
        oidc.onExchange = { TokenResult.Success(tokens(expiresIn = 300, nonce = store.pending!!.nonce)) }
        assertEquals(SignInResult.Success, sessions.completeSignIn(redirect))
    }

    @Test
    fun anExpiringTokenIsRefreshedOnceHoweverManyAskAtOnce() = runTest {
        val gate = CompletableDeferred<Unit>()
        val oidc = FakeOidc().apply {
            onRefresh = {
                gate.await()
                TokenResult.Success(tokens(expiresIn = 300, refreshToken = "r-2", marker = "nuevo"))
            }
        }
        val store = FakeStore(tokens(expiresIn = 5))
        val sessions = sessions(oidc, store)

        val calls = List(8) { async { sessions.accessToken() } }
        runCurrent()
        gate.complete(Unit)
        val results = calls.awaitAll()

        assertEquals(1, oidc.refreshes)
        assertEquals(1, results.toSet().size)
        assertEquals("r-2", store.tokens!!.refreshToken)
    }

    @Test
    fun aTokenAServiceRejectedIsRefreshedEvenIfItHasNotExpired() = runTest {
        val oidc = FakeOidc().apply { onRefresh = { TokenResult.Success(tokens(expiresIn = 300, marker = "nuevo")) } }
        val stored = tokens(expiresIn = 300)
        val sessions = sessions(oidc, FakeStore(stored))

        val renewed = sessions.accessToken(rejected = stored.accessToken) as AccessToken.Available

        assertFalse(renewed.value == stored.accessToken)
        // Quien llega después con el mismo rechazado ya encuentra el nuevo: no se renueva dos veces.
        assertEquals(renewed, sessions.accessToken(rejected = stored.accessToken))
        assertEquals(1, oidc.refreshes)
    }

    @Test
    fun withoutCoverageThePersonStaysInAndTheSessionIsKept() = runTest {
        val oidc = FakeOidc().apply { onRefresh = { TokenResult.Unreachable(IOException("sin red")) } }
        val store = FakeStore(tokens(expiresIn = -3600))
        val sessions = sessions(oidc, store)

        assertTrue(sessions.accessToken() is AccessToken.Unreachable)
        assertTrue(sessions.state.value is SessionState.SignedIn)
        assertEquals("r-1", store.tokens!!.refreshToken)

        // Vuelve la cobertura: el mismo refresh token sirve.
        oidc.onRefresh = { TokenResult.Success(tokens(expiresIn = 300)) }
        assertTrue(sessions.accessToken() is AccessToken.Available)
    }

    @Test
    fun onlyInvalidGrantEndsTheSession() = runTest {
        val oidc = FakeOidc().apply { onRefresh = { TokenResult.Rejected("invalid_client", null) } }
        val store = FakeStore(tokens(expiresIn = -1))
        val sessions = sessions(oidc, store)

        assertTrue(sessions.accessToken() is AccessToken.Unreachable)
        assertTrue(sessions.state.value is SessionState.SignedIn)

        oidc.onRefresh = { TokenResult.Rejected("invalid_grant", "Token is not active") }
        assertEquals(AccessToken.SignedOut, sessions.accessToken())
        assertEquals(SessionState.SignedOut(expired = true), sessions.state.value)
        assertNull(store.tokens)
    }

    @Test
    fun signingOutClearsTheDeviceAndGivesTheEndSessionUrl() = runTest {
        val store = FakeStore(tokens(expiresIn = 300))
        val sessions = sessions(FakeOidc(), store)

        assertEquals("end-session", sessions.signOut())
        assertNull(store.tokens)
        assertEquals(SessionState.SignedOut(), sessions.state.value)
        assertEquals(AccessToken.SignedOut, sessions.accessToken())
    }

    // ---- apoyo

    private fun TestScope.sessions(oidc: OidcClient, store: TokenStore) = SessionManager(oidc, store, clock, backgroundScope)

    private fun oidc(config: AuthConfig, dispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Unconfined) =
        OkHttpOidcClient(config, OkHttpClient(), dispatcher, clock)

    private fun withKeycloak(block: suspend (MockWebServer, OidcClient) -> Unit) = runTest {
        MockWebServer().use { server ->
            server.start()
            block(server, oidc(config.copy(issuer = server.url("/realms/mto").toString()), StandardTestDispatcher(testScheduler)))
        }
    }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun tokens(expiresIn: Long, refreshToken: String = "r-1", nonce: String = "n", marker: String = "a") = TokenSet(
        accessToken = jwt("""{"sub":"u-1","preferred_username":"jefe.equipo","exp":${now + expiresIn},"jti":"$marker"}"""),
        refreshToken = refreshToken,
        idToken = jwt("""{"sub":"u-1","nonce":"$nonce"}"""),
        accessTokenExpiresAt = now + expiresIn,
    )

    private fun jwt(payload: String): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        return "${encoder.encodeToString("""{"alg":"none"}""".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.firma"
    }

    private class FakeOidc : OidcClient {
        var refreshes = 0
        var exchanged: Pair<String, String>? = null
        var onRefresh: suspend () -> TokenResult = { error("no se esperaba una renovación") }
        var onExchange: suspend () -> TokenResult = { error("no se esperaba un canje") }

        override fun authorizationUrl(pending: PendingAuthorization) = "auth?${pending.state}"
        override suspend fun exchangeCode(code: String, codeVerifier: String): TokenResult {
            exchanged = code to codeVerifier
            return onExchange()
        }

        override suspend fun refresh(refreshToken: String): TokenResult {
            refreshes++
            return onRefresh()
        }

        override fun endSessionUrl(idToken: String?) = idToken?.let { "end-session" }
    }

    private class FakeStore(var tokens: TokenSet? = null) : TokenStore {
        var pending: PendingAuthorization? = null
        override suspend fun readTokens() = tokens
        override suspend fun writeTokens(tokens: TokenSet) { this.tokens = tokens }
        override suspend fun readPending() = pending
        override suspend fun writePending(pending: PendingAuthorization) { this.pending = pending }
        override suspend fun clearPending() { pending = null }
        override suspend fun clear() { tokens = null; pending = null }
    }
}
