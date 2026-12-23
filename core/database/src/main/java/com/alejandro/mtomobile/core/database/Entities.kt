package com.alejandro.mtomobile.core.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import java.math.BigDecimal

/*
 * Lo que el dispositivo guarda de mto-production para trabajar sin cobertura. Son fotos de lo que dio el
 * servicio, no un modelo propio: los enumerados se guardan como la cadena leída (uno nuevo en el servicio
 * no rompe nada) y los decimales, como texto exacto.
 */

/** Una persona de un equipo o de un parte, tal como la nombra el servicio. */
@Serializable
data class PersonRef(val personId: String, val code: String? = null, val fullName: String? = null, val username: String? = null)

@Serializable
data class TeamVehicleRef(val id: String, val code: String? = null, val main: Boolean = false)

@Entity(tableName = "team")
data class TeamEntity(
    @PrimaryKey val id: String,
    val code: String,
    val name: String?,
    val active: Boolean,
    val executionPackageIds: List<Long>,
    val leader: PersonRef?,
    val crew: List<PersonRef>,
    val vehicles: List<TeamVehicleRef>,
    /** Los usuarios de quienes figuran en el equipo, en minúsculas: de aquí sale si un equipo es «mío». */
    val usernames: List<String>,
)

@Entity(tableName = "activity")
data class ActivityEntity(
    @PrimaryKey val code: String,
    val name: String,
    val sortOrder: Int,
    val scope: String,
    val applicability: String?,
    val unit: String,
    val stage: String?,
    val wireSystems: List<String>,
    val active: Boolean,
)

@Entity(tableName = "work_element", indices = [Index("trackId", "orderInTrack"), Index("executionPackageId")])
data class WorkElementEntity(
    @PrimaryKey val id: String,
    val type: String,
    val code: String,
    val trackId: Long?,
    val executionPackageId: Long?,
    val kp: BigDecimal?,
    val orderInTrack: Int?,
    val hasFoundation: Boolean,
    val hasAnchorage: Boolean,
    val hasPortal: Boolean,
    /** Los códigos de anclaje del perfil, tal como llegan: dicen si ahí se ancla la catenaria. */
    val anchorageCodes: String? = null,
    val rigid: Boolean,
    val enabled: Boolean,
)

@Entity(tableName = "wire_run", indices = [Index("trackId"), Index("executionPackageId")])
data class WireRunEntity(
    @PrimaryKey val id: String,
    val code: String,
    val trackId: Long,
    val executionPackageId: Long?,
    val startKp: BigDecimal?,
    val endKp: BigDecimal?,
    val lengthM: BigDecimal?,
    val system: String?,
    val enabled: Boolean,
)

@Entity(tableName = "fleet_vehicle")
data class FleetVehicleEntity(
    @PrimaryKey val id: String,
    val code: String,
    val name: String?,
    val typeName: String?,
    val active: Boolean,
)

/** El nombre de una vía y de un paquete, que son de mto-configuration: mto-production solo guarda su id. */
@Entity(tableName = "track")
data class TrackEntity(@PrimaryKey val id: Long, val name: String, val executionPackageId: Long?)

@Entity(tableName = "execution_package")
data class ExecutionPackageEntity(@PrimaryKey val id: Long, val name: String)

@Entity(tableName = "daily_report", indices = [Index("reportDate"), Index("teamId"), Index("serverId", unique = true)])
data class DailyReportEntity(
    /**
     * El id del parte **en el dispositivo**, que no cambia nunca: el del servicio si el parte vino de él, y
     * uno propio si se creó aquí sin cobertura. Las pantallas y las demás tablas usan este.
     */
    @PrimaryKey val id: String,
    /** El id del parte en mto-production; `null` mientras el parte solo exista en el dispositivo. */
    val serverId: String?,
    val code: String,
    /** ISO `YYYY-MM-DD`: se ordena como texto. */
    val reportDate: String,
    val shift: String,
    val status: String,
    val teamId: String,
    val teamCode: String?,
    val teamName: String?,
    val executionPackageId: Long?,
    val notes: String?,
    val incidents: String?,
    val personHours: BigDecimal?,
    val entryCount: Int,
    val peopleCount: Int,
    val rejectionReason: String?,
    val submittedBy: String?,
    val approvedBy: String?,
    /** El bloqueo optimista del servicio: con él se sabe si lo guardado sigue al día. */
    val version: Long,
    /** La versión con la que se guardaron sus personas, vehículos, líneas y material; `null` si solo se tiene la cabecera. */
    val detailVersion: Long?,
)

private const val REPORT = "reportId"

@Entity(
    tableName = "report_person",
    primaryKeys = [REPORT, "personId"],
    foreignKeys = [ForeignKey(DailyReportEntity::class, ["id"], [REPORT], onDelete = ForeignKey.CASCADE)],
)
data class ReportPersonEntity(
    val reportId: String,
    val personId: String,
    val code: String?,
    val fullName: String?,
    val username: String?,
    val role: String,
    val hours: BigDecimal?,
)

@Entity(
    tableName = "report_vehicle",
    primaryKeys = [REPORT, "vehicleId"],
    foreignKeys = [ForeignKey(DailyReportEntity::class, ["id"], [REPORT], onDelete = ForeignKey.CASCADE)],
)
data class ReportVehicleEntity(val reportId: String, val vehicleId: String, val code: String?, val name: String?)

@Entity(
    tableName = "report_entry",
    indices = [Index(REPORT)],
    foreignKeys = [ForeignKey(DailyReportEntity::class, ["id"], [REPORT], onDelete = ForeignKey.CASCADE)],
)
data class ReportEntryEntity(
    @PrimaryKey val id: String,
    val reportId: String,
    /** El orden en que las dio el servicio. */
    val position: Int,
    val activityCode: String,
    val activityName: String?,
    val unit: String?,
    val elementId: String?,
    val elementType: String?,
    val elementCode: String?,
    val elementKp: BigDecimal?,
    val wireRunId: String?,
    val wireRunCode: String?,
    val trackId: Long?,
    val quantity: BigDecimal?,
    val fromKp: BigDecimal?,
    val toKp: BigDecimal?,
    val notes: String?,
    val warning: String?,
    /** La operación pendiente que creó esta línea en el dispositivo; `null` si la línea viene del servicio. */
    val pendingOperationId: Long? = null,
)

@Entity(
    tableName = "report_material",
    indices = [Index(REPORT)],
    foreignKeys = [ForeignKey(DailyReportEntity::class, ["id"], [REPORT], onDelete = ForeignKey.CASCADE)],
)
data class ReportMaterialEntity(
    @PrimaryKey val id: String,
    val reportId: String,
    val position: Int,
    val materialId: String,
    val materialCode: String?,
    val materialName: String?,
    val unitOfMeasure: String?,
    val warehouseId: String?,
    val quantity: BigDecimal?,
    val notes: String?,
    val stockStatus: String?,
    val stockError: String?,
    /** La operación pendiente que creó esta línea en el dispositivo; `null` si la línea viene del servicio. */
    val pendingOperationId: Long? = null,
)

/** Un material del catálogo de mto-stock: lo justo para elegirlo sin cobertura. */
@Entity(tableName = "stock_material", indices = [Index("code")])
data class StockMaterialEntity(@PrimaryKey val id: String, val code: String, val name: String, val unitOfMeasure: String?)

/** Un almacén de mto-stock. */
@Entity(tableName = "stock_warehouse")
data class StockWarehouseEntity(@PrimaryKey val id: String, val code: String, val name: String)

/**
 * Una escritura hecha en el dispositivo que el servicio aún no tiene: la cola de salida. Se mandan en su
 * orden dentro de cada parte, cada una con su clave de idempotencia, y se borran al confirmarse.
 */
@Entity(
    tableName = "pending_operation",
    indices = [Index(REPORT)],
    foreignKeys = [ForeignKey(DailyReportEntity::class, ["id"], [REPORT], onDelete = ForeignKey.CASCADE)],
)
data class PendingOperationEntity(
    /** Autonumérico: el orden en que se hicieron es el orden en que se mandan. */
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val reportId: String,
    /** Qué es: `CREATE_REPORT`, `ADD_ENTRIES`… Lo interpreta quien la manda. */
    val kind: String,
    /** Lo que se pidió, en JSON: el cuerpo que viajará. */
    val payload: String,
    /** La `Idempotency-Key` de la escritura: la misma en cada reintento. */
    val idempotencyKey: String,
    /** `PENDING` (por mandar o sin respuesta) o `REJECTED` (el servicio dijo que no: la persona decide). */
    val state: String = STATE_PENDING,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long,
) {
    companion object {
        const val STATE_PENDING = "PENDING"
        const val STATE_REJECTED = "REJECTED"
    }
}

/** Cuándo se trajo por última vez cada cosa, y si la última vez falló. */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val resource: String,
    val lastSyncedAt: Long?,
    val lastError: String?,
)

/** De quién son los datos guardados: si entra otra persona, se borran antes de traer los suyos. */
@Entity(tableName = "data_owner")
data class DataOwnerEntity(@PrimaryKey val id: Int = 1, val userId: String)

/** El avance de una vía, como lo resume el servicio: su total y lo de cada actividad (en JSON, tal como llegó). */
@Entity(tableName = "track_progress", indices = [Index("executionPackageId")])
data class TrackProgressEntity(@PrimaryKey val trackId: Long, val executionPackageId: Long?, val ratio: BigDecimal?, val activities: String)

/** La tira de una vía (qué tiene hecho cada elemento y cada cantón), en JSON, con cuándo se trajo. */
@Entity(tableName = "track_strip")
data class TrackStripEntity(@PrimaryKey val trackId: Long, val json: String, val fetchedAt: Long)
