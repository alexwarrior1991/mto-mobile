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
    /** Cambios hechos aquí que el servicio aún no tiene. */
    val pending: Int = 0,
    /** Cambios que el servicio rechazó y esperan a que la persona decida. */
    val rejected: Int = 0,
)

data class ReportPerson(val name: String, val role: PersonRole, val hours: BigDecimal?, val id: String = "")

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
    /** La línea solo existe en el dispositivo todavía. */
    val pending: Boolean = false,
)

sealed interface EntryTarget {
    data class Element(val type: String?, val code: String, val kp: BigDecimal?) : EntryTarget
    data class WireRun(val code: String, val fromKp: BigDecimal?, val toKp: BigDecimal?) : EntryTarget
    data object None : EntryTarget
}

data class ReportMaterial(
    val id: String,
    val label: String,
    val quantity: BigDecimal?,
    val unit: String?,
    val status: MaterialStatus,
    val error: String?,
    /** La línea solo existe en el dispositivo todavía. */
    val pending: Boolean = false,
    /** Seguro que no ha salido del almacén (pendiente o rechazada): se puede quitar de un borrador. */
    val removable: Boolean = false,
)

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
    val executionPackageId: Long? = null,
    val vehicleIds: List<String> = emptyList(),
    /** Un borrador que aún no se ha mandado enviar: se puede escribir en él. */
    val editable: Boolean = false,
    /** Se ha pedido enviarlo y el envío aún no ha llegado al servicio. */
    val submitting: Boolean = false,
    /** Lo que el servicio rechazó, con su motivo. */
    val problems: List<SyncProblem> = emptyList(),
)

/** Qué se intentó: lo que la pantalla sabe decir de una operación de la cola. */
enum class ChangeKind { CREATE_REPORT, ADD_ENTRIES, SAVE_NOTES, DELETE_ENTRY, SUBMIT, REPLACE_PEOPLE, REPLACE_VEHICLES, ADD_MATERIAL, DELETE_MATERIAL, UNKNOWN }

/** Un cambio que el servicio rechazó: su código (`PRG-001`, `RPT-001`, `SCP-403`…) y lo que dijo. */
data class SyncProblem(val operationId: Long, val kind: ChangeKind, val code: String?, val message: String?)

data class PackageOption(val id: Long, val label: String)

data class TeamOption(val id: String, val label: String, val packages: List<PackageOption>)

data class ActivityOption(val code: String, val name: String, val onWireRuns: Boolean)

data class TrackOption(val id: Long, val label: String)

data class ElementOption(val id: String, val code: String, val kp: BigDecimal?)

data class WireRunOption(val id: String, val code: String, val startKp: BigDecimal?, val endKp: BigDecimal?, val lengthM: BigDecimal?)

/** Qué hay en el dispositivo y de cuándo es. */
data class SyncStatus(
    val running: Boolean = false,
    val lastSyncedAt: Instant? = null,
    val lastError: String? = null,
    val reports: Int = 0,
    val elements: Int = 0,
)

/** Una opción de un desplegable cualquiera: su id y cómo se dice. */
data class Option(val id: String, val label: String)

data class MaterialOption(val id: String, val label: String, val unit: String?)
