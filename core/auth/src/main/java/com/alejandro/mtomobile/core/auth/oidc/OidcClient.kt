package com.alejandro.mtomobile.core.auth.oidc

import com.alejandro.mtomobile.core.auth.AuthConfig
import com.alejandro.mtomobile.core.auth.TokenSet
import com.alejandro.mtomobile.core.common.coroutines.Dispatcher
import com.alejandro.mtomobile.core.common.coroutines.MtoDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Clock
import java.util.logging.Logger
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Lo que contesta el endpoint de token. Son tres casos que no se dicen igual, como en las otras dos aplicaciones. */
sealed interface TokenResult {
    data class Success(val tokens: TokenSet) : TokenResult

    /** Keycloak ha dicho que no. Con `invalid_grant`, el refresh token o el código ya no valen. */
    data class Rejected(val error: String, val description: String?) : TokenResult {
        val isInvalidGrant: Boolean get() = error == "invalid_grant"
    }

    /** Keycloak no ha contestado, o ha contestado algo que no es suyo (un 5xx, la página de un proxy). */
    data class Unreachable(val cause: Throwable?) : TokenResult
}

/** Las llamadas OIDC de la aplicación: Authorization Code con PKCE y la renovación con el refresh token. */
interface OidcClient {
    /** La dirección que se abre en el navegador para entrar. */
    fun authorizationUrl(pending: PendingAuthorization): String

    suspend fun exchangeCode(code: String, codeVerifier: String): TokenResult

    suspend fun refresh(refreshToken: String): TokenResult

    /** La dirección que cierra la sesión SSO en el navegador, o `null` si no hay ID token con el que pedirlo. */
    fun endSessionUrl(idToken: String?): String?
}

class OkHttpOidcClient @Inject constructor(
    private val config: AuthConfig,
    @param:AuthHttpClient private val httpClient: OkHttpClient,
    @param:Dispatcher(MtoDispatcher.IO) private val ioDispatcher: CoroutineDispatcher,
    private val clock: Clock,
) : OidcClient {

    private val json = Json { ignoreUnknownKeys = true }

    override fun authorizationUrl(pending: PendingAuthorization): String =
        config.authorizationEndpoint.toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", config.clientId)
            .addQueryParameter("redirect_uri", config.redirectUri)
            .addQueryParameter("scope", config.scopes.joinToString(" "))
            .addQueryParameter("state", pending.state)
            .addQueryParameter("nonce", pending.nonce)
            .addQueryParameter("code_challenge", Pkce.challengeOf(pending.codeVerifier))
            .addQueryParameter("code_challenge_method", "S256")
            .build().toString()

    override suspend fun exchangeCode(code: String, codeVerifier: String): TokenResult = token(
        FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", config.clientId)
            .add("redirect_uri", config.redirectUri)
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .build(),
        previousRefreshToken = null,
    )

    override suspend fun refresh(refreshToken: String): TokenResult = token(
        FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", config.clientId)
            .add("refresh_token", refreshToken)
            .build(),
        previousRefreshToken = refreshToken,
    )

    override fun endSessionUrl(idToken: String?): String? {
        idToken ?: return null
        return config.endSessionEndpoint.toHttpUrl().newBuilder()
            .addQueryParameter("id_token_hint", idToken)
            .addQueryParameter("post_logout_redirect_uri", config.redirectUri)
            .build().toString()
    }

    private suspend fun token(form: FormBody, previousRefreshToken: String?): TokenResult = try {
        val request = Request.Builder().url(config.tokenEndpoint).post(form).header("Accept", "application/json").build()
        httpClient.newCall(request).await().use { response ->
            // El cuerpo se lee en el dispatcher de E/S: el callback de OkHttp ya entregó las cabeceras.
            val body = withContext(ioDispatcher) { response.body.string() }
            when {
                response.isSuccessful -> success(body, previousRefreshToken)
                    .also { if (it is TokenResult.Unreachable) log.warning("Respuesta de token ilegible (${response.code})") }
                response.code in 400..499 -> rejection(body) ?: unanswered(response.code)
                else -> unanswered(response.code)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        // Sin esto, «no se ha podido contactar» no dice con qué: el motivo solo se ve en Logcat.
        log.warning("Sin respuesta de ${config.tokenEndpoint}: $e")
        TokenResult.Unreachable(e)
    }

    /** Keycloak contestó, pero no un token ni un error de OAuth: se apunta el estado, nunca el cuerpo. */
    private fun unanswered(status: Int): TokenResult {
        log.warning("${config.tokenEndpoint} respondió $status sin un error de OAuth")
        return TokenResult.Unreachable(null)
    }

    private fun success(body: String, previousRefreshToken: String?): TokenResult {
        val parsed = runCatching { json.decodeFromString<TokenResponse>(body) }.getOrNull() ?: return TokenResult.Unreachable(null)
        val expiresAt = JwtClaims.expiresAt(parsed.accessToken) ?: (clock.instant().epochSecond + (parsed.expiresIn ?: 0))
        return TokenResult.Success(
            TokenSet(
                accessToken = parsed.accessToken,
                // Keycloak puede rotar el refresh token; si no manda otro, sigue valiendo el que había.
                refreshToken = parsed.refreshToken ?: previousRefreshToken,
                idToken = parsed.idToken,
                accessTokenExpiresAt = expiresAt,
            ),
        )
    }

    private fun rejection(body: String): TokenResult.Rejected? =
        runCatching { json.decodeFromString<ErrorResponse>(body) }.getOrNull()?.let { TokenResult.Rejected(it.error, it.description) }

    private companion object {
        /** A Logcat con la etiqueta `MtoAuth`; `java.util.logging`, para que los tests de JVM no necesiten Android. */
        val log: Logger = Logger.getLogger("MtoAuth")
    }

    @Serializable
    private data class TokenResponse(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("id_token") val idToken: String? = null,
        @SerialName("expires_in") val expiresIn: Long? = null,
    )

    @Serializable
    private data class ErrorResponse(
        val error: String,
        @SerialName("error_description") val description: String? = null,
    )
}

/** Una llamada de OkHttp como función `suspend`: no ocupa un hilo mientras espera, y cancelar la corrutina cancela la llamada. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, unused, _ -> unused.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isCancelled) continuation.resumeWithException(e)
        }
    })
}
