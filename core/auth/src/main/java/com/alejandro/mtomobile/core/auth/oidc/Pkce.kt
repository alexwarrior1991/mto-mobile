package com.alejandro.mtomobile.core.auth.oidc

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Lo que hay que recordar entre abrir el navegador y volver de él. Se guarda cifrado: el proceso puede morir entre medias. */
@Serializable
data class PendingAuthorization(val state: String, val nonce: String, val codeVerifier: String)

/** PKCE (RFC 7636) con S256: sin él, otra aplicación que registrara el mismo esquema podría canjear el código. */
object Pkce {
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    fun newPending(): PendingAuthorization =
        PendingAuthorization(state = randomToken(16), nonce = randomToken(16), codeVerifier = randomToken(32))

    fun challengeOf(codeVerifier: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII)))

    private fun randomToken(bytes: Int): String = encoder.encodeToString(ByteArray(bytes).also(random::nextBytes))
}
