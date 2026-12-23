package com.alejandro.mtomobile.core.auth

import kotlinx.serialization.Serializable

/** Lo que Keycloak entrega. `accessTokenExpiresAt` en segundos desde la época, el `exp` del access token. */
@Serializable
data class TokenSet(
    val accessToken: String,
    val refreshToken: String?,
    val idToken: String?,
    val accessTokenExpiresAt: Long,
) {
    /** Nunca un token en un log. */
    override fun toString(): String = "TokenSet(accessTokenExpiresAt=$accessTokenExpiresAt)"
}

/**
 * Quién ha entrado y qué puede hacer. Sale del access token, como en mto-frontend: los permisos son los
 * roles de cliente de cada API (`resource_access`), nunca los de realm. Es lo que la pantalla ofrece;
 * quien manda es el 403 de cada servicio.
 */
data class Session(
    /** El `sub`: el id del usuario en Keycloak. */
    val userId: String,
    val username: String,
    val displayName: String,
    /** Roles de cliente por cliente de API: `mto-production-api` → `production-read`, `production-write`… */
    val clientRoles: Map<String, Set<String>>,
) {
    fun has(client: String, role: String): Boolean = clientRoles[client]?.contains(role) == true

    fun hasAll(client: String, vararg roles: String): Boolean = roles.all { has(client, it) }
}

sealed interface SessionState {
    /** Aún no se ha leído lo guardado en el dispositivo. */
    data object Loading : SessionState

    /** Nadie dentro. `expired`: había alguien y Keycloak ha dicho que su sesión ya no vale. */
    data class SignedOut(val expired: Boolean = false) : SessionState

    /** Alguien dentro, con cobertura o sin ella: la persona sigue siendo quien era aunque el token no se pueda renovar ahora. */
    data class SignedIn(val session: Session) : SessionState
}

/** Lo que recibe quien pide un token para llamar a la API. */
sealed interface AccessToken {
    data class Available(val value: String) : AccessToken

    /** Hay sesión, pero el token caducó y Keycloak no contesta: sin cobertura. No es una sesión caducada. */
    data class Unreachable(val cause: Throwable?) : AccessToken

    /** No hay sesión, o Keycloak ha dicho que ya no vale. */
    data object SignedOut : AccessToken
}

sealed interface SignInResult {
    data object Success : SignInResult

    /** La persona cerró el navegador o Keycloak devolvió un error en la redirección. */
    data class Failed(val reason: String) : SignInResult

    /** Keycloak no contestó al canjear el código: se puede volver a intentar. */
    data object Unreachable : SignInResult
}
