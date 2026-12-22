package com.alejandro.mtomobile.core.network

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.time.Duration
import javax.inject.Qualifier
import javax.inject.Singleton

/** El cliente HTTP hacia `mto-gateway`, con el Bearer de la persona. */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class ApiHttpClient

/** La base de la API: la dirección de `mto-gateway`. Detrás van `/api/production`, `/api/maintenance`… */
data class ApiConfig(val baseUrl: String)

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    /**
     * El orden importa: el de errores por fuera (tipa lo que lancen los demás), después la correlación,
     * y el Bearer el más cercano a la red. El plazo de una llamada entera es 20 s, por encima de los 15 s
     * del gateway hacia los servicios, para que su 503 o su 504 lleguen antes: como en las otras dos aplicaciones.
     */
    @Provides
    @Singleton
    @ApiHttpClient
    fun apiHttpClient(errors: ApiErrorInterceptor, correlation: CorrelationIdInterceptor, bearer: BearerInterceptor): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(5))
            .callTimeout(Duration.ofSeconds(20))
            .addInterceptor(errors)
            .addInterceptor(correlation)
            .addInterceptor(bearer)
            .build()
}
