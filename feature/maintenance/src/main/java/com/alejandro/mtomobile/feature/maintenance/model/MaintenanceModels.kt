package com.alejandro.mtomobile.feature.maintenance.model

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/* Los enumerados que se leen del servicio toleran lo desconocido: uno nuevo se lee como UNKNOWN y no abre nada. */

enum class ShiftStatus {
    PLANNED, IN_PROGRESS, CLOSED, CANCELLED, UNKNOWN;

    companion object {
        fun of(value: String?): ShiftStatus = entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

enum class TaskStatus {
    PENDING, IN_PROGRESS, COMPLETED, CANCELLED, UNKNOWN;

    val open: Boolean get() = this == PENDING || this == IN_PROGRESS

    companion object {
        fun of(value: String?): TaskStatus = entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

/** El resultado de un punto del checklist. */
enum class CheckResult { OK, DEFECT, NOT_APPLICABLE }

enum class DefectSeverity { LOW, MEDIUM, HIGH, CRITICAL }

/** El resultado global de una inspección. */
enum class InspectionResult { OK, MINOR_DEFECT, MAJOR_DEFECT, UNSAFE }

/** Un defecto o una inspección registrados desde este dispositivo. Sin [code], aún no ha llegado al servicio. */
data class RecordSummary(val id: String, val inspection: Boolean, val assetLabel: String, val summary: String, val description: String?, val at: Instant, val code: String?)

/** Algo que elegir: un vehículo, un material, un almacén. */
data class MaintenanceOption(val id: String, val label: String, val unit: String? = null)

/** El material gastado en una tarea, tal como se apunta al completarla. */
data class TaskMaterial(val material: MaintenanceOption, val warehouse: MaintenanceOption, val quantity: BigDecimal)

data class ShiftSummary(
    val id: String,
    val code: String,
    val date: LocalDate?,
    val status: ShiftStatus,
    val teamLabel: String?,
    val fullPossession: Boolean?,
    val tasks: Int,
    val completed: Int,
    val pending: Int = 0,
    val rejected: Int = 0,
)

data class TaskSummary(
    val id: String,
    val title: String,
    val description: String?,
    val status: TaskStatus,
    val trackLabel: String?,
    val startKp: BigDecimal?,
    val endKp: BigDecimal?,
    val pending: Int = 0,
    val rejected: Int = 0,
)

data class ShiftDetail(
    val summary: ShiftSummary,
    val plannedStart: Instant?,
    val plannedEnd: Instant?,
    val tracks: List<String>,
    val startKp: BigDecimal?,
    val endKp: BigDecimal?,
    val leader: String?,
    val supervisor: String?,
    val linemen: List<String>,
    val vehicles: List<String>,
    val instruments: List<String>,
    val earthingPoints: String?,
    val observations: String?,
    val tasks: List<TaskSummary>,
    /** Sus vehículos, para decir dónde queda cada uno al cerrar. */
    val vehicleOptions: List<MaintenanceOption> = emptyList(),
    /** Lo del propio turno (iniciarlo, cerrarlo) que el servicio rechazó. */
    val problems: List<TaskProblem> = emptyList(),
    val records: List<RecordSummary> = emptyList(),
    val openTasks: Int = 0,
) {
    /** El servicio no inicia un turno sin su jefe y dos linemen. */
    val hasCrew: Boolean get() = leader != null && linemen.size >= 2
    val canStart: Boolean get() = summary.status == ShiftStatus.PLANNED && hasCrew
    val canClose: Boolean get() = summary.status == ShiftStatus.IN_PROGRESS
}

data class CheckItem(
    val id: String,
    val label: String,
    val unit: String?,
    val minValue: BigDecimal?,
    val maxValue: BigDecimal?,
    val requiresMeasure: Boolean,
    val measuredValue: BigDecimal?,
    val result: CheckResult?,
    val notes: String?,
    val outOfRange: Boolean,
)

/** Un cambio que el servicio rechazó: su código (`TRN-001`, `SHF-001`, `SCP-403`…) y lo que dijo. */
data class TaskProblem(val operationId: Long, val kind: String, val code: String?, val message: String?)

data class TaskDetail(
    val summary: TaskSummary,
    val shiftInProgress: Boolean,
    val taskTypes: List<String>,
    val notes: String?,
    val defectsFound: String?,
    val startedAt: Instant?,
    val completedAt: Instant?,
    val items: List<CheckItem>,
    val problems: List<TaskProblem>,
    /** Sin activo conocido no hay sobre qué registrar un defecto o una inspección. */
    val hasAsset: Boolean = false,
    /** Una inspección se registra en un turno trabajado: en curso o cerrado. */
    val shiftWorked: Boolean = false,
    /** Los puntos de la plantilla de inspección de su tipo de activo, sin contestar. */
    val inspectionItems: List<CheckItem> = emptyList(),
) {
    /** Solo se inicia una pendiente, y solo con su turno en curso. */
    val canStart: Boolean get() = summary.status == TaskStatus.PENDING && shiftInProgress

    /** Se completa una abierta (el servicio también completa una que nadie inició), con su turno en curso. */
    val canComplete: Boolean get() = summary.status.open && shiftInProgress

    /** Lo que exige medida y aún no tiene resultado: sin ello el servicio no completa la tarea. */
    val unanswered: Int get() = items.count { it.requiresMeasure && it.result == null }
}

data class MaintenanceSyncStatus(val running: Boolean = false, val lastSyncedAt: Instant? = null, val lastError: String? = null)
