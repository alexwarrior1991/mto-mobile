package com.alejandro.mtomobile.feature.maintenance.remote

import com.alejandro.mtomobile.core.network.Decimal
import com.alejandro.mtomobile.core.network.PageDto
import kotlinx.serialization.Serializable
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/*
 * Lo que se lee y se escribe de mto-maintenance (detrás del gateway, `/api/maintenance`). Los DTO son un
 * subconjunto de sus respuestas, con valores por defecto, y los enumerados se leen como texto.
 */

@Serializable
data class CrewPersonDto(val id: String? = null, val code: String? = null, val fullName: String? = null, val username: String? = null)

@Serializable
data class MaintenanceTeamDto(
    val id: String,
    val code: String = "",
    val name: String? = null,
    val active: Boolean = true,
    val leader: CrewPersonDto? = null,
    val supervisor: CrewPersonDto? = null,
    val members: List<CrewPersonDto> = emptyList(),
)

@Serializable
data class TeamSummaryDto(val id: String? = null, val code: String? = null, val name: String? = null)

@Serializable
data class ShiftVehicleDto(val vehicleId: String? = null, val code: String? = null, val name: String? = null)

@Serializable
data class ShiftInstrumentDto(val id: String? = null, val code: String? = null, val name: String? = null)

@Serializable
data class ShiftDto(
    val id: String,
    val code: String = "",
    val shiftDate: String = "",
    val team: TeamSummaryDto? = null,
    val possessionType: String? = null,
    val plannedStart: String? = null,
    val plannedEnd: String? = null,
    val actualStart: String? = null,
    val actualEnd: String? = null,
    val earthingPoints: String? = null,
    val executionPackageId: Long? = null,
    val trackIds: List<Long> = emptyList(),
    val startKp: Decimal? = null,
    val endKp: Decimal? = null,
    val teamLeader: CrewPersonDto? = null,
    val supervisor: CrewPersonDto? = null,
    val linemen: List<CrewPersonDto> = emptyList(),
    val vehicles: List<ShiftVehicleDto> = emptyList(),
    val instruments: List<ShiftInstrumentDto> = emptyList(),
    val status: String = "",
    val observations: String? = null,
)

@Serializable
data class AssetSummaryDto(
    val id: String? = null,
    val code: String? = null,
    val name: String? = null,
    val type: String? = null,
    val trackId: Long? = null,
    val startKp: Decimal? = null,
    val endKp: Decimal? = null,
)

@Serializable
data class CheckItemDto(
    val id: String,
    val code: String = "",
    val label: String = "",
    val unit: String? = null,
    val minValue: Decimal? = null,
    val maxValue: Decimal? = null,
    val requiresMeasure: Boolean = false,
    val measuredValue: Decimal? = null,
    val itemResult: String? = null,
    val notes: String? = null,
    val orderIndex: Int = 0,
    val outOfRange: Boolean? = null,
)

@Serializable
data class TaskDto(
    val id: String,
    val orderId: String = "",
    val sequence: Int? = null,
    val description: String? = null,
    val status: String = "",
    val asset: AssetSummaryDto? = null,
    val shiftId: String? = null,
    val startedAt: String? = null,
    val completedAt: String? = null,
    val defectsFound: String? = null,
    val notes: String? = null,
    val taskTypeCodes: List<String> = emptyList(),
    val checkItems: List<CheckItemDto> = emptyList(),
)

@Serializable
data class TaskTypeDto(val code: String, val description: String = "")

/* Lo que se manda. Son también lo que guarda la cola de salida. */

@Serializable
data class StartTaskBody(val shiftId: String)

@Serializable
data class InlineDefectBody(val severity: String, val description: String)

/** Completar una tarea: en qué turno, lo que se anota y los defectos encontrados. Sin `workComplete`, el trabajo se terminó. */
@Serializable
data class CompleteTaskBody(
    val shiftId: String,
    val notes: String? = null,
    val defectsFound: String? = null,
    val workComplete: Boolean? = null,
    val inlineDefects: List<InlineDefectBody>? = null,
)

interface MaintenanceApi {

    @GET("api/maintenance/teams")
    suspend fun teams(): List<MaintenanceTeamDto>

    @GET("api/maintenance/task-types")
    suspend fun taskTypes(): List<TaskTypeDto>

    /** Su lista lleva siempre su orden y el id para desempatar: sin él, dos turnos del mismo día podrían salir en dos páginas. */
    @GET("api/maintenance/shifts?sort=shiftDate,desc&sort=id,asc")
    suspend fun shifts(
        @Query("teamId") teamId: String?,
        @Query("dateFrom") dateFrom: String,
        @Query("dateTo") dateTo: String,
        @Query("page") page: Int,
        @Query("size") size: Int,
    ): PageDto<ShiftDto>

    @GET("api/maintenance/shifts/{id}/tasks")
    suspend fun shiftTasks(@Path("id") shiftId: String): List<TaskDto>

    @GET("api/maintenance/orders/{orderId}/tasks/{taskId}")
    suspend fun task(@Path("orderId") orderId: String, @Path("taskId") taskId: String): TaskDto

    /** Ni iniciar ni completar son idempotentes en el servicio: un reintento es un 409, y se reconcilia leyendo la tarea. */
    @POST("api/maintenance/orders/{orderId}/tasks/{taskId}/start")
    suspend fun startTask(@Path("orderId") orderId: String, @Path("taskId") taskId: String, @Body body: StartTaskBody): TaskDto

    @POST("api/maintenance/orders/{orderId}/tasks/{taskId}/complete")
    suspend fun completeTask(@Path("orderId") orderId: String, @Path("taskId") taskId: String, @Body body: CompleteTaskBody): TaskDto

    /** `application/merge-patch+json`: el cuerpo lo arma quien llama, porque un `null` aquí vacía la medida. */
    @PATCH("api/maintenance/orders/{orderId}/tasks/{taskId}/check-items/{itemId}")
    suspend fun patchCheckItem(@Path("orderId") orderId: String, @Path("taskId") taskId: String, @Path("itemId") itemId: String, @Body body: RequestBody): TaskDto
}
