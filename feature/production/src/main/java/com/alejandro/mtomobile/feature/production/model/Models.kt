package com.alejandro.mtomobile.feature.production.model

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/* Lo que pintan las pantallas. Los enumerados toleran lo desconocido: `UNKNOWN` se enseña y no abre nada. */

enum class ReportStatus {
    DRAFT, SUBMITTED, APPROVED, UNKNOWN;

    companion object {
        fun of(value: String?): ReportStatus = entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

enum class WorkShift {
    DAY, NIGHT, UNKNOWN;

    companion object {
        fun of(value: String?): WorkShift = entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

enum class PersonRole {
    LEADER, LINEMAN, REINFORCEMENT, UNKNOWN;

    companion object {
        fun of(value: String?): PersonRole = entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

enum class MaterialStatus {
    PENDING, SYNCED, FAILED, REJECTED, UNKNOWN;

    companion object {
        fun of(value: String?): MaterialStatus = entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

data class ReportSummary(
    val id: String,
    val code: String,
    val date: LocalDate?,
    val shift: WorkShift,
    val status: ReportStatus,
    val teamLabel: String,
    val entryCount: Int,
    val peopleCount: Int,
    val personHours: BigDecimal?,
)

data class ReportPerson(val name: String, val role: PersonRole, val hours: BigDecimal?)

data class ReportEntry(
    val id: String,
    val activity: String,
    /** Sobre qué se hizo: «Poste P-12 · KP 17+525» o «Cantón C-01 · KP 17+000 a 17+400». */
    val target: EntryTarget,
    val trackLabel: String?,
    val quantity: BigDecimal?,
    val inMetres: Boolean,
    val warning: String?,
    val notes: String?,
)

sealed interface EntryTarget {
    data class Element(val type: String?, val code: String, val kp: BigDecimal?) : EntryTarget
    data class WireRun(val code: String, val fromKp: BigDecimal?, val toKp: BigDecimal?) : EntryTarget
    data object None : EntryTarget
}

data class ReportMaterial(val id: String, val label: String, val quantity: BigDecimal?, val unit: String?, val status: MaterialStatus, val error: String?)

data class ReportDetail(
    val summary: ReportSummary,
    val packageLabel: String?,
    val notes: String?,
    val incidents: String?,
    val rejectionReason: String?,
    /** `false` si solo se tiene la cabecera: su detalle aún no se ha podido traer. */
    val detailLoaded: Boolean,
    val people: List<ReportPerson>,
    val vehicles: List<String>,
    val entries: List<ReportEntry>,
    val materials: List<ReportMaterial>,
)

/** Qué hay en el dispositivo y de cuándo es. */
data class SyncStatus(
    val running: Boolean = false,
    val lastSyncedAt: Instant? = null,
    val lastError: String? = null,
    val reports: Int = 0,
    val elements: Int = 0,
)
