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
)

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
) {
    /** Solo se inicia una pendiente, y solo con su turno en curso. */
    val canStart: Boolean get() = summary.status == TaskStatus.PENDING && shiftInProgress

    /** Se completa una abierta (el servicio también completa una que nadie inició), con su turno en curso. */
    val canComplete: Boolean get() = summary.status.open && shiftInProgress

    /** Lo que exige medida y aún no tiene resultado: sin ello el servicio no completa la tarea. */
    val unanswered: Int get() = items.count { it.requiresMeasure && it.result == null }
}

data class MaintenanceSyncStatus(val running: Boolean = false, val lastSyncedAt: Instant? = null, val lastError: String? = null)
