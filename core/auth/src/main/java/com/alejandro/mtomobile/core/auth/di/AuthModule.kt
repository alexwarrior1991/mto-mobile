package com.alejandro.mtomobile.core.auth.di

import com.alejandro.mtomobile.core.auth.oidc.AuthHttpClient
import com.alejandro.mtomobile.core.auth.oidc.OidcClient
import com.alejandro.mtomobile.core.auth.oidc.OkHttpOidcClient
import com.alejandro.mtomobile.core.auth.store.EncryptedTokenStore
import com.alejandro.mtomobile.core.auth.store.KeystoreCipher
import com.alejandro.mtomobile.core.auth.store.SecretCipher
import com.alejandro.mtomobile.core.auth.store.TokenStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.time.Clock
import java.time.Duration
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
interface AuthModule {

    @Binds
    fun oidcClient(client: OkHttpOidcClient): OidcClient

    @Binds
    fun tokenStore(store: EncryptedTokenStore): TokenStore

    @Binds
    fun secretCipher(cipher: KeystoreCipher): SecretCipher

    companion object {
        /** Nada espera a Keycloak sin plazo: 2 s para conectar y 5 s para la respuesta, como en los servicios. */
        @Provides
        @Singleton
        @AuthHttpClient
        fun authHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(2))
            .readTimeout(Duration.ofSeconds(5))
            .callTimeout(Duration.ofSeconds(8))
            .build()

        @Provides
        fun clock(): Clock = Clock.systemUTC()
    }
}
