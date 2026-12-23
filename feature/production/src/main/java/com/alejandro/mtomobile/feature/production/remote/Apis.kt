package com.alejandro.mtomobile.feature.production.remote

import kotlinx.serialization.json.JsonObject
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * La API de mto-production detrás del gateway (`/api/production`). Cada llamada es `suspend`: Retrofit la
 * hace en los hilos de OkHttp y no ocupa el de quien llama.
 *
 * Toda lista paginada lleva su orden con el id para desempatar: sin él, dos filas iguales en la columna
 * podrían salir en dos páginas o en ninguna.
 */
interface ProductionApi {

    @GET("api/production/teams")
    suspend fun teams(@Query("active") active: Boolean? = true): List<TeamDto>

    @GET("api/production/activities")
    suspend fun activities(): List<ActivityDto>

    @GET("api/production/vehicles")
    suspend fun vehicles(@Query("active") active: Boolean? = true): List<FleetVehicleDto>

    @GET("api/production/elements?sort=trackId,asc&sort=orderInTrack,asc&sort=id,asc")
    suspend fun elements(
        @Query("executionPackageId") executionPackageId: Long,
        @Query("page") page: Int,
        @Query("size") size: Int,
    ): PageDto<ElementDto>

    @GET("api/production/wire-runs?sort=trackId,asc&sort=startKp,asc&sort=id,asc")
    suspend fun wireRuns(@Query("page") page: Int, @Query("size") size: Int): PageDto<WireRunDto>

    /** Las cabeceras de los partes desde una fecha (`YYYY-MM-DD`), de un equipo o de todos. */
    @GET("api/production/daily-reports?sort=reportDate,desc&sort=id,desc")
    suspend fun reports(
        @Query("teamId") teamId: String?,
        @Query("from") from: String,
        @Query("page") page: Int,
        @Query("size") size: Int,
    ): PageDto<ReportSummaryDto>

    @GET("api/production/daily-reports/{id}")
    suspend fun report(@Path("id") id: String): ReportDto
}

/** Los nombres de las vías y de los paquetes, que son de mto-configuration (`config-read`). */
interface ConfigurationApi {

    @POST("api/configuration/tracks/filter")
    suspend fun tracks(@Query("page") page: Int, @Query("size") size: Int, @Body filter: JsonObject = JsonObject(emptyMap())): PageDto<NamedDto>

    @POST("api/configuration/execution-packages/filter")
    suspend fun executionPackages(@Query("page") page: Int, @Query("size") size: Int, @Body filter: JsonObject = JsonObject(emptyMap())): PageDto<NamedDto>
}
