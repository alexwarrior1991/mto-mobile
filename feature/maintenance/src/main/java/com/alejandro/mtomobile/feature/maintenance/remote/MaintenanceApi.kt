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
    val materials: List<TaskMaterialBody>? = null,
)

/** El material gastado en una tarea: sale del almacén con la orden. */
@Serializable
data class TaskMaterialBody(val materialId: String, val warehouseId: String, val quantity: Decimal, val unit: String? = null)

@Serializable
data class StartShiftBody(val actualStart: String)

/** Dónde queda un vehículo al cerrar el turno, dicho con palabras. */
@Serializable
data class ParkingBody(val vehicleId: String, val description: String)

@Serializable
data class CloseShiftBody(val actualEnd: String, val observations: String? = null, val parkings: List<ParkingBody>? = null)

/** Un defecto visto sobre un activo. `detectedAt` es la hora del dispositivo: con ella se reconoce si el servicio ya lo creó. */
@Serializable
data class DefectBody(val assetId: String, val severity: String, val description: String, val detectedAt: String)

@Serializable
data class DefectDto(val id: String, val code: String? = null, val description: String? = null, val detectedAt: String? = null)

@Serializable
data class InspectionBody(
    val assetId: String,
    val inspectionDate: String,
    val result: String,
    val description: String? = null,
    val detectedDefects: String? = null,
    val recommendedActions: String? = null,
    val shiftId: String? = null,
)

@Serializable
data class InspectionDto(
    val id: String,
    val code: String? = null,
    val result: String? = null,
    val description: String? = null,
    val shiftId: String? = null,
    val items: List<CheckItemDto> = emptyList(),
)

@Serializable
data class TemplateItemDto(
    val code: String = "",
    val label: String = "",
    val unit: String? = null,
    val minValue: Decimal? = null,
    val maxValue: Decimal? = null,
    val requiresMeasure: Boolean = false,
    val orderIndex: Int = 0,
)

@Serializable
data class TemplateDto(val assetType: String? = null, val active: Boolean = false, val items: List<TemplateItemDto> = emptyList())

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

    @GET("api/maintenance/shifts/{id}")
    suspend fun shift(@Path("id") shiftId: String): ShiftDto

    /** Tampoco iniciar ni cerrar un turno son idempotentes: el 409 de un reintento se reconcilia leyendo el turno. */
    @POST("api/maintenance/shifts/{id}/start")
    suspend fun startShift(@Path("id") shiftId: String, @Body body: StartShiftBody): ShiftDto

    @POST("api/maintenance/shifts/{id}/close")
    suspend fun closeShift(@Path("id") shiftId: String, @Body body: CloseShiftBody): ShiftDto

    @GET("api/maintenance/inspection-templates")
    suspend fun inspectionTemplates(): List<TemplateDto>

    /** Un alta no lleva clave: la que se quedó sin respuesta se busca antes de repetirla. */
    @POST("api/maintenance/defects")
    suspend fun createDefect(@Body body: DefectBody): DefectDto

    @GET("api/maintenance/defects?sort=detectedAt,desc&sort=id,asc&size=50")
    suspend fun defects(@Query("assetId") assetId: String, @Query("detectedFrom") from: String, @Query("detectedTo") to: String): PageDto<DefectDto>

    @POST("api/maintenance/inspections")
    suspend fun createInspection(@Body body: InspectionBody): InspectionDto

    @GET("api/maintenance/inspections?sort=inspectionDate,desc&sort=id,asc&size=50")
    suspend fun inspections(@Query("assetId") assetId: String, @Query("inspectionFrom") from: String, @Query("inspectionTo") to: String): PageDto<InspectionDto>

    @PATCH("api/maintenance/inspections/{id}/items/{itemId}")
    suspend fun patchInspectionItem(@Path("id") inspectionId: String, @Path("itemId") itemId: String, @Body body: RequestBody): InspectionDto
}
