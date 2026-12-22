package com.alejandro.mtomobile.core.auth

/**
 * El cliente OIDC de la aplicación en el realm. Los endpoints se derivan del issuer, sin descubrimiento:
 * la aplicación tiene que poder arrancar sin cobertura, y Keycloak los tiene siempre en el mismo sitio.
 */
data class AuthConfig(
    val issuer: String,
    val clientId: String,
    val redirectUri: String,
    /** `offline_access`: un refresh token que no muere con la inactividad de la sesión SSO (30 min en el realm). */
    val scopes: List<String> = listOf("openid", "profile", "offline_access"),
) {
    private val base = issuer.trimEnd('/')
    val authorizationEndpoint = "$base/protocol/openid-connect/auth"
    val tokenEndpoint = "$base/protocol/openid-connect/token"
    val endSessionEndpoint = "$base/protocol/openid-connect/logout"
}
