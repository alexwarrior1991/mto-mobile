package com.alejandro.mtomobile.core.network

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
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
            .connectTimeout(Duration.ofSeconds(10))
            .callTimeout(Duration.ofSeconds(20))
            .addInterceptor(errors)
            .addInterceptor(correlation)
            .addInterceptor(bearer)
            .build()

    /**
     * Cómo se lee una respuesta: los DTO son un subconjunto (lo desconocido se ignora, así un campo nuevo
     * en el servicio no rompe nada), lo que falta toma su valor por defecto y un `null` no viaja.
     */
    @Provides
    @Singleton
    fun json(): Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    /** Retrofit sobre el cliente de la API: cada llamada es una función `suspend`. */
    @Provides
    @Singleton
    fun stockApi(retrofit: Retrofit): StockApi = retrofit.create(StockApi::class.java)

    @Provides
    @Singleton
    fun retrofit(config: ApiConfig, @ApiHttpClient client: OkHttpClient, json: Json): Retrofit = Retrofit.Builder()
        .baseUrl(config.baseUrl.trimEnd('/') + "/")
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
}
