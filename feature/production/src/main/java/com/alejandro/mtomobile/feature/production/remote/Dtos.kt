package com.alejandro.mtomobile.feature.production.remote

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal

/*
 * Lo que se lee de mto-production. Son un subconjunto de sus respuestas (solo las claves que la aplicación
 * usa), todo lo que puede faltar tiene valor por defecto, y los enumerados se leen como texto: uno nuevo
 * en el servicio se guarda tal cual en vez de romper la página entera.
 */

/**
 * Un decimal del servicio, cifra a cifra. Un kp es `numeric(12,3)` y una cantidad `numeric(19,6)`: pasados
 * por `Double` pierden cifras, así que se lee el literal del JSON y se escribe como literal.
 */
object DecimalSerializer : KSerializer<BigDecimal> {
    override val descriptor = PrimitiveSerialDescriptor("Decimal", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): BigDecimal =
        if (decoder is JsonDecoder) BigDecimal(decoder.decodeJsonElement().jsonPrimitive.content) else BigDecimal(decoder.decodeString())

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: BigDecimal) {
        if (encoder is JsonEncoder) encoder.encodeJsonElement(JsonUnquotedLiteral(value.toPlainString())) else encoder.encodeString(value.toPlainString())
    }
}

typealias Decimal = @Serializable(DecimalSerializer::class) BigDecimal

/** La página de un servicio: `{content, page{number, size, totalElements, totalPages}}`. */
@Serializable
data class PageDto<T>(val content: List<T> = emptyList(), val page: PageMetaDto = PageMetaDto())

@Serializable
data class PageMetaDto(val number: Int = 0, val size: Int = 0, val totalElements: Long = 0, val totalPages: Int = 0)

@Serializable
data class TeamPersonDto(val personId: String, val code: String? = null, val fullName: String? = null, val username: String? = null)

@Serializable
data class TeamVehicleDto(val id: String, val code: String? = null, val main: Boolean = false)

@Serializable
data class TeamDto(
    val id: String,
    val code: String,
    val name: String? = null,
    val active: Boolean = true,
    val executionPackageIds: List<Long> = emptyList(),
    val leader: TeamPersonDto? = null,
    val supervisor: TeamPersonDto? = null,
    val chiefSupervisor: TeamPersonDto? = null,
    val members: List<TeamPersonDto> = emptyList(),
    val crew: List<TeamPersonDto> = emptyList(),
    val vehicles: List<TeamVehicleDto> = emptyList(),
)

@Serializable
data class ActivityDto(
    val code: String,
    val name: String = code,
    val sortOrder: Int = 0,
    val scope: String = "",
    val applicability: String? = null,
    val unit: String = "",
    val active: Boolean = true,
    val stage: String? = null,
    val wireSystems: List<String> = emptyList(),
)

@Serializable
data class ElementDto(
    val id: String,
    val type: String = "",
    val code: String = "",
    val trackId: Long? = null,
    val executionPackageId: Long? = null,
    val kp: Decimal? = null,
    val orderInTrack: Int? = null,
    val hasFoundation: Boolean = false,
    val hasAnchorage: Boolean = false,
    val hasPortal: Boolean = false,
    val anchorageCodes: String? = null,
    val rigid: Boolean = false,
    val enabled: Boolean = true,
)

@Serializable
data class WireRunDto(
    val id: String,
    val code: String = "",
    val trackId: Long,
    val executionPackageId: Long? = null,
    val startKp: Decimal? = null,
    val endKp: Decimal? = null,
    val lengthM: Decimal? = null,
    val enabled: Boolean = true,
    val system: String? = null,
)

@Serializable
data class FleetVehicleDto(val id: String, val code: String = "", val name: String? = null, val typeName: String? = null, val active: Boolean = true)

@Serializable
data class ReportSummaryDto(
    val id: String,
    val code: String = "",
    val reportDate: String,
    val shift: String = "",
    val status: String = "",
    val teamId: String,
    val teamCode: String? = null,
    val teamName: String? = null,
    val executionPackageId: Long? = null,
    val entries: Int = 0,
    val people: Int = 0,
    val personHours: Decimal? = null,
    val version: Long = 0,
)

@Serializable
data class ReportPersonDto(
    val personId: String,
    val code: String? = null,
    val fullName: String? = null,
    val username: String? = null,
    val role: String = "",
    val hours: Decimal? = null,
)

@Serializable
data class ReportVehicleDto(val vehicleId: String, val code: String? = null, val name: String? = null)

@Serializable
data class EntryElementDto(val id: String, val type: String? = null, val code: String? = null, val trackId: Long? = null, val kp: Decimal? = null)

@Serializable
data class EntryWireRunDto(val id: String, val code: String? = null, val trackId: Long? = null)

@Serializable
data class ReportEntryDto(
    val id: String,
    val activityCode: String = "",
    val activityName: String? = null,
    val unit: String? = null,
    val element: EntryElementDto? = null,
    val wireRun: EntryWireRunDto? = null,
    val quantity: Decimal? = null,
    val notes: String? = null,
    val warning: String? = null,
    val fromKp: Decimal? = null,
    val toKp: Decimal? = null,
)

@Serializable
data class ReportMaterialDto(
    val id: String,
    val materialId: String,
    val materialCode: String? = null,
    val materialName: String? = null,
    val unitOfMeasure: String? = null,
    val warehouseId: String? = null,
    val quantity: Decimal? = null,
    val notes: String? = null,
    val stockStatus: String? = null,
    val stockError: String? = null,
)

/** El parte entero. Sin `materials` o sin `vehicles` (un servicio anterior), ninguno. */
@Serializable
data class ReportDto(
    val id: String,
    val code: String = "",
    val reportDate: String,
    val shift: String = "",
    val status: String = "",
    val teamId: String,
    val teamCode: String? = null,
    val teamName: String? = null,
    val executionPackageId: Long? = null,
    val notes: String? = null,
    val incidents: String? = null,
    val people: List<ReportPersonDto> = emptyList(),
    val personHours: Decimal? = null,
    val entries: List<ReportEntryDto> = emptyList(),
    val materials: List<ReportMaterialDto> = emptyList(),
    val vehicles: List<ReportVehicleDto> = emptyList(),
    val submittedBy: String? = null,
    val approvedBy: String? = null,
    val rejectionReason: String? = null,
    val version: Long = 0,
)

/** Una vía o un paquete de mto-configuration: aquí solo interesa cómo se llama. */
@Serializable
data class NamedDto(val id: Long, val name: String? = null, val executionPackageId: Long? = null)

/* Lo que se manda. Son también lo que guarda la cola de salida: el cuerpo no cambia entre reintentos. */

@Serializable
data class CreateReportBody(
    val teamId: String,
    val reportDate: String,
    val shift: String,
    val executionPackageId: Long,
    val notes: String? = null,
    val incidents: String? = null,
)

/** Una actividad sobre varios elementos (una unidad cada uno), o unos metros sobre un cantón, con su tramo si se dice. */
@Serializable
data class AddEntriesBody(
    val activityCode: String,
    val elementIds: List<String>? = null,
    val wireRunId: String? = null,
    val quantity: Decimal? = null,
    val notes: String? = null,
    val fromKp: Decimal? = null,
    val toKp: Decimal? = null,
)

@Serializable
data class PersonHoursBody(val personId: String, val hours: Decimal)

/** Quién trabajó: la lista entera, nunca vacía. */
@Serializable
data class ReplacePeopleBody(val people: List<PersonHoursBody>)

/** Los vehículos del parte: la lista entera, que puede ir vacía. */
@Serializable
data class ReplaceVehiclesBody(val vehicleIds: List<String>)

@Serializable
data class AddMaterialBody(val materialId: String, val warehouseId: String, val quantity: Decimal, val notes: String? = null)

/* El catálogo de mto-stock: solo lo que hace falta para elegir. */

@Serializable
data class StockMaterialDto(val id: String, val code: String = "", val name: String = "", val unitOfMeasure: String? = null)

@Serializable
data class StockWarehouseDto(val id: String, val code: String = "", val name: String = "")

@Serializable
data class RejectBody(val reason: String)

/* El avance. Los estados y las unidades, como la cadena leída: uno nuevo en el servicio no rompe la lectura. */

@Serializable
data class ActivityCountDto(val activityCode: String, val total: Decimal? = null, val done: Decimal? = null, val ratio: Decimal? = null)

@Serializable
data class TrackProgressSummaryDto(
    val trackId: Long,
    val executionPackageId: Long? = null,
    val ratio: Decimal? = null,
    val activities: List<ActivityCountDto> = emptyList(),
)

/** La tira de una vía: lo que tiene hecho cada elemento (una celda por actividad que le aplica) y cada cantón. */
@Serializable
data class TrackStripDto(
    val trackId: Long,
    val executionPackageId: Long? = null,
    val ratio: Decimal? = null,
    val activities: List<StripActivityDto> = emptyList(),
    val elements: List<StripElementDto> = emptyList(),
    val wireRuns: List<StripWireRunDto> = emptyList(),
)

@Serializable
data class StripActivityDto(
    val code: String,
    val name: String = "",
    val scope: String = "",
    val unit: String = "",
    val total: Decimal? = null,
    val done: Decimal? = null,
    val ratio: Decimal? = null,
)

@Serializable
data class StripCellDto(val state: String = "", val reportId: String? = null, val reportCode: String? = null)

@Serializable
data class StripElementDto(
    val id: String,
    val type: String = "",
    val code: String = "",
    val kp: Decimal? = null,
    val enabled: Boolean = true,
    val cells: Map<String, StripCellDto> = emptyMap(),
)

@Serializable
data class StripMetresDto(val done: Decimal? = null, val draft: Decimal? = null)

@Serializable
data class StripWireRunDto(
    val id: String,
    val code: String = "",
    val startKp: Decimal? = null,
    val endKp: Decimal? = null,
    val lengthM: Decimal? = null,
    val enabled: Boolean = true,
    val metres: Map<String, StripMetresDto> = emptyMap(),
)
