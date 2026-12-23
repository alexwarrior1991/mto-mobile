package com.alejandro.mtomobile.feature.production.remote

import com.alejandro.mtomobile.core.network.PageDto
import kotlinx.serialization.json.JsonObject
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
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

    /*
     * Las escrituras. Las tres que no se pueden repetir sin duplicar llevan su `Idempotency-Key`, la misma
     * en cada reintento: si la respuesta se perdió, el servicio devuelve lo que ya hizo.
     */

    @POST("api/production/daily-reports")
    suspend fun createReport(@Header(IDEMPOTENCY_KEY) key: String, @Body body: CreateReportBody): ReportDto

    @POST("api/production/daily-reports/{id}/entries")
    suspend fun addEntries(@Path("id") id: String, @Header(IDEMPOTENCY_KEY) key: String, @Body body: AddEntriesBody): List<ReportEntryDto>

    /** `application/merge-patch+json` con la versión leída: el cuerpo lo arma quien llama, porque un `null` aquí sí viaja (vacía). */
    @PATCH("api/production/daily-reports/{id}")
    suspend fun patchReport(@Path("id") id: String, @Body body: RequestBody): ReportDto

    @DELETE("api/production/daily-reports/{id}/entries/{entryId}")
    suspend fun deleteEntry(@Path("id") id: String, @Path("entryId") entryId: String)

    /** La lista entera: repetirla deja lo mismo, así que no necesita clave. */
    @PUT("api/production/daily-reports/{id}/people")
    suspend fun replacePeople(@Path("id") id: String, @Body body: ReplacePeopleBody): ReportDto

    @PUT("api/production/daily-reports/{id}/vehicles")
    suspend fun replaceVehicles(@Path("id") id: String, @Body body: ReplaceVehiclesBody): ReportDto

    @POST("api/production/daily-reports/{id}/materials")
    suspend fun addMaterial(@Path("id") id: String, @Header(IDEMPOTENCY_KEY) key: String, @Body body: AddMaterialBody): ReportMaterialDto

    @DELETE("api/production/daily-reports/{id}/materials/{lineId}")
    suspend fun deleteMaterial(@Path("id") id: String, @Path("lineId") lineId: String)

    /** Aprobar y rechazar son de quien supervisa (`production-supervise` y `production-write`). */
    @POST("api/production/daily-reports/{id}/approve")
    suspend fun approve(@Path("id") id: String): ReportDto

    @POST("api/production/daily-reports/{id}/reject")
    suspend fun reject(@Path("id") id: String, @Body body: RejectBody): ReportDto

    @GET("api/production/progress/tracks")
    suspend fun trackProgress(@Query("executionPackageId") executionPackageId: Long): List<TrackProgressSummaryDto>

    @GET("api/production/tracks/{trackId}/progress")
    suspend fun trackStrip(@Path("trackId") trackId: Long): TrackStripDto

    @POST("api/production/daily-reports/{id}/submit")
    suspend fun submit(@Path("id") id: String): ReportDto

    companion object {
        const val IDEMPOTENCY_KEY = "Idempotency-Key"
    }
}

/** Los nombres de las vías y de los paquetes, que son de mto-configuration (`config-read`). */
interface ConfigurationApi {

    @POST("api/configuration/tracks/filter")
    suspend fun tracks(@Query("page") page: Int, @Query("size") size: Int, @Body filter: JsonObject = JsonObject(emptyMap())): PageDto<NamedDto>

    @POST("api/configuration/execution-packages/filter")
    suspend fun executionPackages(@Query("page") page: Int, @Query("size") size: Int, @Body filter: JsonObject = JsonObject(emptyMap())): PageDto<NamedDto>
}

/**
 * Los catálogos de mto-stock, para apuntar material (`stock-read`). Su lista no tiene orden por defecto:
 * viaja siempre, con el id para desempatar, o una fila podría salir en dos páginas o en ninguna.
 */
interface StockApi {

    @GET("api/stock/materials?active=true&sort=code,asc&sort=id,asc")
    suspend fun materials(@Query("page") page: Int, @Query("size") size: Int): PageDto<StockMaterialDto>

    @GET("api/stock/warehouses?active=true&sort=code,asc&sort=id,asc")
    suspend fun warehouses(@Query("page") page: Int, @Query("size") size: Int): PageDto<StockWarehouseDto>
}
