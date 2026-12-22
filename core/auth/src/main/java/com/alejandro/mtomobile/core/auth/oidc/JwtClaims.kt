package com.alejandro.mtomobile.core.auth.oidc

import com.alejandro.mtomobile.core.auth.Session
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Base64

/**
 * Lee los claims de un JWT **sin verificar su firma**: aquí solo deciden qué se enseña. La firma la
 * verifica cada servicio en cada llamada, y el token llega de Keycloak por TLS con PKCE.
 */
internal object JwtClaims {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(jwt: String): JsonObject? = runCatching {
        val payload = jwt.split('.').getOrNull(1) ?: return null
        json.parseToJsonElement(String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)).jsonObject
    }.getOrNull()

    fun expiresAt(jwt: String): Long? = parse(jwt)?.get("exp")?.jsonPrimitive?.longOrNull

    fun nonce(jwt: String): String? = parse(jwt)?.string("nonce")

    /** La sesión que dice un access token, o `null` si no se puede leer o no trae `sub`. */
    fun sessionOf(accessToken: String): Session? {
        val claims = parse(accessToken) ?: return null
        val userId = claims.string("sub") ?: return null
        val username = claims.string("preferred_username") ?: userId
        val roles = runCatching {
            claims["resource_access"]?.jsonObject.orEmpty().mapValues { (_, access) ->
                access.jsonObject["roles"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet()
            }
        }.getOrDefault(emptyMap())
        return Session(
            userId = userId,
            username = username,
            displayName = claims.string("name")?.takeIf(String::isNotBlank) ?: username,
            clientRoles = roles,
        )
    }

    private fun JsonObject.string(key: String): String? = runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()
}
