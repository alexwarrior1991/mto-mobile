package com.alejandro.mtomobile.core.auth.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.alejandro.mtomobile.core.auth.TokenSet
import com.alejandro.mtomobile.core.auth.oidc.PendingAuthorization
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** Dónde vive la sesión entre arranques. Todo `suspend`: leer y escribir disco nunca en el hilo principal. */
interface TokenStore {
    suspend fun readTokens(): TokenSet?
    suspend fun writeTokens(tokens: TokenSet)
    suspend fun readPending(): PendingAuthorization?
    suspend fun writePending(pending: PendingAuthorization)
    suspend fun clearPending()

    /** Borra la sesión y cualquier entrada a medias. */
    suspend fun clear()
}

/** Cifra lo que se guarda. Una interfaz para que los tests de JVM no necesiten el Keystore de Android. */
interface SecretCipher {
    fun encrypt(plain: String): String

    /** `null` si no se puede descifrar (la clave ya no existe): se trata como si no hubiera nada guardado. */
    fun decrypt(encrypted: String): String?
}

/** AES-256-GCM con una clave que no sale del Keystore de Android: una copia del fichero no sirve en otro dispositivo. */
@Singleton
class KeystoreCipher @Inject constructor() : SecretCipher {

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(cipher.iv + encrypted)
    }

    override fun decrypt(encrypted: String): String? = runCatching {
        val bytes = Base64.getDecoder().decode(encrypted)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        }
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }.getOrNull()

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "mto-session"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

private val Context.sessionDataStore by preferencesDataStore(name = "session")

@Singleton
class EncryptedTokenStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
) : TokenStore {

    @Inject
    constructor(@ApplicationContext context: Context, cipher: SecretCipher) : this(context.sessionDataStore, cipher)

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun readTokens(): TokenSet? = read(TOKENS)?.let { runCatching { json.decodeFromString<TokenSet>(it) }.getOrNull() }

    override suspend fun writeTokens(tokens: TokenSet) = write(TOKENS, json.encodeToString(tokens))

    override suspend fun readPending(): PendingAuthorization? =
        read(PENDING)?.let { runCatching { json.decodeFromString<PendingAuthorization>(it) }.getOrNull() }

    override suspend fun writePending(pending: PendingAuthorization) = write(PENDING, json.encodeToString(pending))

    override suspend fun clearPending() {
        dataStore.edit { it.remove(PENDING) }
    }

    override suspend fun clear() {
        dataStore.edit { it.clear() }
    }

    private suspend fun read(key: Preferences.Key<String>): String? = dataStore.data.first()[key]?.let(cipher::decrypt)

    private suspend fun write(key: Preferences.Key<String>, value: String) {
        dataStore.edit { it[key] = cipher.encrypt(value) }
    }

    private companion object {
        val TOKENS = stringPreferencesKey("tokens")
        val PENDING = stringPreferencesKey("pending_authorization")
    }
}
