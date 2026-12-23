package com.alejandro.mtomobile.core.auth

import com.alejandro.mtomobile.core.auth.oidc.JwtClaims
import com.alejandro.mtomobile.core.auth.oidc.OidcClient
import com.alejandro.mtomobile.core.auth.oidc.Pkce
import com.alejandro.mtomobile.core.auth.oidc.TokenResult
import com.alejandro.mtomobile.core.auth.store.TokenStore
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.URLDecoder
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * La sesión de la persona en el dispositivo. Tres reglas, las de las otras dos aplicaciones más la del
 * trabajo sin cobertura:
 *
 * - **Keycloak que no contesta no es una sesión caducada.** Solo lo es que Keycloak diga `invalid_grant`.
 *   Sin cobertura la persona sigue dentro, con lo que tiene en el dispositivo.
 * - **El token se renueva bajo demanda y en un solo vuelo**: quien pide uno mientras otro lo renueva
 *   espera al mismo resultado (`Mutex`), no lanza una segunda renovación con un refresh token ya gastado.
 * - **Los tokens no viven en memoria solamente**: van cifrados al dispositivo, porque sin cobertura no
 *   hay SSO al que volver.
 */
@Singleton
class SessionManager @Inject constructor(
    private val oidc: OidcClient,
    private val store: TokenStore,
    private val clock: Clock,
    @ApplicationScope scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private var tokens: TokenSet? = null
    private var loaded = false

    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    init {
        // Lo guardado se lee una vez, al arrancar, en el ámbito de la aplicación.
        scope.launch { mutex.withLock { load() } }
    }

    /** Prepara la entrada y devuelve la dirección de Keycloak que hay que abrir en el navegador. */
    suspend fun beginSignIn(): String {
        val pending = Pkce.newPending()
        store.writePending(pending)
        return oidc.authorizationUrl(pending)
    }

    /** La vuelta del navegador: comprueba el `state`, canjea el código y guarda la sesión. */
    suspend fun completeSignIn(redirectUri: String): SignInResult = mutex.withLock {
        val pending = store.readPending() ?: return SignInResult.Failed("no-pending-request")
        val params = queryOf(redirectUri)
        if (params["state"] != pending.state) return SignInResult.Failed("state-mismatch")
        params["error"]?.let {
            store.clearPending()
            return SignInResult.Failed(it)
        }
        val code = params["code"] ?: return SignInResult.Failed("no-code")

        when (val result = oidc.exchangeCode(code, pending.codeVerifier)) {
            is TokenResult.Success -> {
                val idTokenNonce = result.tokens.idToken?.let(JwtClaims::nonce)
                val session = JwtClaims.sessionOf(result.tokens.accessToken)
                store.clearPending()
                if (idTokenNonce != pending.nonce || session == null) return SignInResult.Failed("invalid-token")
                store.writeTokens(result.tokens)
                tokens = result.tokens
                _state.value = SessionState.SignedIn(session)
                SignInResult.Success
            }
            is TokenResult.Rejected -> {
                store.clearPending()
                SignInResult.Failed(result.error)
            }
            // El código es de un solo uso, pero aquí no llegó a gastarse: la petición pendiente se queda.
            is TokenResult.Unreachable -> SignInResult.Unreachable
        }
    }

    /**
     * Un access token para llamar a la API, renovado si le quedan menos de [EXPIRY_MARGIN_SECONDS] o si
     * [rejected] es el que hay (un servicio acaba de responder 401 con él).
     */
    suspend fun accessToken(rejected: String? = null): AccessToken = mutex.withLock {
        load()
        val current = tokens ?: return AccessToken.SignedOut
        val stillValid = current.accessTokenExpiresAt - clock.instant().epochSecond > EXPIRY_MARGIN_SECONDS
        if (stillValid && current.accessToken != rejected) return AccessToken.Available(current.accessToken)

        val refreshToken = current.refreshToken ?: return expire()
        when (val result = oidc.refresh(refreshToken)) {
            is TokenResult.Success -> {
                store.writeTokens(result.tokens)
                tokens = result.tokens
                JwtClaims.sessionOf(result.tokens.accessToken)?.let { _state.value = SessionState.SignedIn(it) }
                AccessToken.Available(result.tokens.accessToken)
            }
            is TokenResult.Rejected -> if (result.isInvalidGrant) expire() else AccessToken.Unreachable(null)
            is TokenResult.Unreachable -> AccessToken.Unreachable(result.cause)
        }
    }

    /**
     * Sale del dispositivo. Devuelve la dirección que cierra la sesión SSO en el navegador, si hay con qué
     * pedirlo; lo local se borra siempre, haya cobertura o no.
     */
    suspend fun signOut(): String? = mutex.withLock {
        load()
        val endSession = oidc.endSessionUrl(tokens?.idToken)
        store.clear()
        tokens = null
        _state.value = SessionState.SignedOut()
        endSession
    }

    private suspend fun load() {
        if (loaded) return
        tokens = store.readTokens()
        val session = tokens?.accessToken?.let(JwtClaims::sessionOf)
        _state.value = if (session != null) SessionState.SignedIn(session) else SessionState.SignedOut()
        loaded = true
    }

    private suspend fun expire(): AccessToken {
        store.clear()
        tokens = null
        _state.value = SessionState.SignedOut(expired = true)
        return AccessToken.SignedOut
    }

    private fun queryOf(uri: String): Map<String, String> = runCatching {
        URI(uri).rawQuery.orEmpty().split('&').filter(String::isNotEmpty).associate { pair ->
            val (key, value) = (pair.split('=', limit = 2) + "").take(2)
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
    }.getOrDefault(emptyMap())

    private companion object {
        /** Como en mto-frontend: se renueva cuando al token le quedan menos de 10 s. */
        const val EXPIRY_MARGIN_SECONDS = 10L
    }
}
