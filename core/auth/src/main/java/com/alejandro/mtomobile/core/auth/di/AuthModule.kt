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
        /**
         * Nada espera a Keycloak sin plazo, pero el plazo es el de un móvil y no el de un servicio: 10 s para
         * conectar, 10 s por lectura y 20 s la llamada entera (como una llamada a la API). Con los 2 s de los
         * servicios, que hablan dentro de un centro de datos, la entrada fallaba con mala cobertura y en el
         * emulador, donde solo abrir la conexión con la máquina puede pasar de 2 s.
         */
        @Provides
        @Singleton
        @AuthHttpClient
        fun authHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(10))
            .readTimeout(Duration.ofSeconds(10))
            .callTimeout(Duration.ofSeconds(20))
            .build()

        @Provides
        fun clock(): Clock = Clock.systemUTC()
    }
}
