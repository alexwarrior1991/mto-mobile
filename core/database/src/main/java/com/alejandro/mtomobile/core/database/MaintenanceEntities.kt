package com.alejandro.mtomobile.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal

/*
 * Mantenimiento en el dispositivo: fotos de lo que da mto-maintenance (turnos, sus tareas, su checklist),
 * más la cola de lo que se hizo aquí y el servicio aún no tiene. Los enumerados, como la cadena leída.
 */

/** Un turno de trabajo, con lo que hace falta para trabajar en él sin cobertura. Las horas, en milisegundos. */
@Entity(tableName = "maintenance_shift", indices = [Index("shiftDate")])
data class MaintenanceShiftEntity(
    @PrimaryKey val id: String,
    val code: String,
    val shiftDate: String,
    val status: String,
    val teamId: String?,
    val teamCode: String?,
    val teamName: String?,
    val possessionType: String?,
    val plannedStart: Long?,
    val plannedEnd: Long?,
    val actualStart: Long?,
    val actualEnd: Long?,
    val executionPackageId: Long?,
    val trackIds: List<Long>,
    val startKp: BigDecimal?,
    val endKp: BigDecimal?,
    val leader: String?,
    val supervisor: String?,
    val linemen: List<String>,
    val vehicles: List<String>,
    /** Los ids de esos vehículos, en el mismo orden: para decir dónde queda cada uno al cerrar. */
    @ColumnInfo(defaultValue = "[]") val vehicleIds: List<String> = emptyList(),
    val instruments: List<String>,
    val earthingPoints: String?,
    val observations: String?,
)

private const val SHIFT = "shiftId"
private const val TASK = "taskId"

/** Una tarea de un turno: una actuación sobre un activo, de una orden. */
@Entity(
    tableName = "maintenance_task",
    indices = [Index(SHIFT)],
    foreignKeys = [ForeignKey(MaintenanceShiftEntity::class, ["id"], [SHIFT], onDelete = ForeignKey.CASCADE)],
)
data class MaintenanceTaskEntity(
    @PrimaryKey val id: String,
    val shiftId: String,
    val orderId: String,
    val sequence: Int?,
    val description: String?,
    val status: String,
    /** El activo de la tarea: sobre él se registran un defecto o una inspección. */
    val assetId: String? = null,
    val assetCode: String?,
    val assetName: String?,
    val assetType: String?,
    val trackId: Long?,
    val startKp: BigDecimal?,
    val endKp: BigDecimal?,
    val startedAt: Long?,
    val completedAt: Long?,
    val notes: String?,
    val defectsFound: String?,
    val taskTypeCodes: List<String>,
)

/** Un punto del checklist de una tarea. */
@Entity(
    tableName = "maintenance_check_item",
    indices = [Index(TASK)],
    foreignKeys = [ForeignKey(MaintenanceTaskEntity::class, ["id"], [TASK], onDelete = ForeignKey.CASCADE)],
)
data class MaintenanceCheckItemEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val orderIndex: Int,
    val code: String,
    val label: String,
    val unit: String?,
    val minValue: BigDecimal?,
    val maxValue: BigDecimal?,
    val requiresMeasure: Boolean,
    val measuredValue: BigDecimal?,
    val itemResult: String?,
    val notes: String?,
    val outOfRange: Boolean,
)

/** Un tipo de tarea del catálogo (`RG-03`…): para decir qué se hace en cada tarea. */
@Entity(tableName = "maintenance_task_type")
data class MaintenanceTaskTypeEntity(@PrimaryKey val code: String, val description: String)

/**
 * Lo hecho en el dispositivo sobre un turno o una de sus tareas que mto-maintenance aún no tiene. Sin clave ajena a propósito:
 * la sincronización rehace las tareas de un turno, y eso no puede llevarse lo que está por subir.
 */
@Entity(tableName = "maintenance_operation", indices = [Index(TASK), Index(SHIFT)])
data class MaintenanceOperationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val shiftId: String,
    val orderId: String,
    /** La tarea; vacío en lo que es del turno (iniciarlo, cerrarlo). */
    val taskId: String,
    /** `START_TASK`, `COMPLETE_TASK`, `CHECK_ITEM`, `START_SHIFT`, `CLOSE_SHIFT`, `CREATE_DEFECT`, `CREATE_INSPECTION`. */
    val kind: String,
    /** El punto del checklist, en una `CHECK_ITEM`; el registro local, en un alta de defecto o de inspección. */
    val itemId: String? = null,
    val payload: String,
    val state: String = PendingOperationEntity.STATE_PENDING,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long,
    /**
     * Salió y se quedó sin respuesta: el servicio pudo hacerla. Un alta no se puede repetir a ciegas (duplicaría),
     * así que antes de reintentarla se busca lo que ya creó.
     */
    @ColumnInfo(defaultValue = "0") val inDoubt: Boolean = false,
)

/**
 * Un defecto o una inspección registrados desde este dispositivo: lo que se ve en su turno mientras sale y
 * después, con el código que le dio el servicio.
 */
@Entity(
    tableName = "maintenance_record",
    indices = [Index(SHIFT)],
    foreignKeys = [ForeignKey(MaintenanceShiftEntity::class, ["id"], [SHIFT], onDelete = ForeignKey.CASCADE)],
)
data class MaintenanceRecordEntity(
    @PrimaryKey val id: String,
    val shiftId: String,
    /** `DEFECT` o `INSPECTION`. */
    val kind: String,
    val assetLabel: String,
    /** La gravedad de un defecto o el resultado de una inspección, como la cadena del servicio. */
    val summary: String,
    val description: String?,
    val createdAt: Long,
    val serverId: String? = null,
    val serverCode: String? = null,
)

/** Un punto de la plantilla de inspección activa de un tipo de activo: con ella se contesta una inspección sin cobertura. */
@Entity(tableName = "maintenance_template_item", primaryKeys = ["assetType", "code"])
data class MaintenanceTemplateItemEntity(
    val assetType: String,
    val code: String,
    val label: String,
    val unit: String?,
    val minValue: BigDecimal?,
    val maxValue: BigDecimal?,
    val requiresMeasure: Boolean,
    val orderIndex: Int,
)
