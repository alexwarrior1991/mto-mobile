package com.alejandro.mtomobile.feature.production.data

import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.database.DailyReportEntity
import com.alejandro.mtomobile.core.database.ReferenceDao
import com.alejandro.mtomobile.core.database.ReportDao
import com.alejandro.mtomobile.core.database.ReportWithDetail
import com.alejandro.mtomobile.core.database.SyncStateDao
import com.alejandro.mtomobile.feature.production.model.EntryTarget
import com.alejandro.mtomobile.feature.production.model.MaterialStatus
import com.alejandro.mtomobile.feature.production.model.PersonRole
import com.alejandro.mtomobile.feature.production.model.ReportDetail
import com.alejandro.mtomobile.feature.production.model.ReportEntry
import com.alejandro.mtomobile.feature.production.model.ReportMaterial
import com.alejandro.mtomobile.feature.production.model.ReportPerson
import com.alejandro.mtomobile.feature.production.model.ReportStatus
import com.alejandro.mtomobile.feature.production.model.ReportSummary
import com.alejandro.mtomobile.feature.production.model.SyncStatus
import com.alejandro.mtomobile.feature.production.model.WorkShift
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lo que las pantallas de producción leen. **Siempre de la base del dispositivo**, nunca de la red: con
 * cobertura o sin ella se ve lo mismo, y cuando la sincronización escribe, los Flow emiten solos.
 */
@Singleton
class ProductionRepository @Inject constructor(
    private val referenceDao: ReferenceDao,
    private val reportDao: ReportDao,
    private val syncStateDao: SyncStateDao,
    private val synchronizer: ProductionSynchronizer,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) {
    val reports: Flow<List<ReportSummary>> = reportDao.reports().map { rows -> rows.map { it.toSummary() } }

    fun report(id: String): Flow<ReportDetail?> = combine(
        reportDao.report(id),
        referenceDao.tracks(),
        referenceDao.executionPackages(),
    ) { stored, tracks, packages ->
        stored?.toDetail(
            trackNames = tracks.associate { it.id to it.name },
            packageNames = packages.associate { it.id to it.name },
        )
    }

    val syncStatus: Flow<SyncStatus> = combine(
        synchronizer.running,
        syncStateDao.state(ProductionSynchronizer.RESOURCE),
        referenceDao.counts(),
    ) { running, state, counts ->
        SyncStatus(
            running = running,
            lastSyncedAt = state?.lastSyncedAt?.let(Instant::ofEpochMilli),
            lastError = state?.lastError,
            reports = counts.reports,
            elements = counts.elements,
        )
    }

    /**
     * Pide una pasada ahora. Corre en el ámbito de la aplicación y no en el de la pantalla: salir de la
     * lista a media sincronización no la corta.
     */
    fun refresh() {
        applicationScope.launch { synchronizer.sync() }
    }
}

internal fun DailyReportEntity.toSummary() = ReportSummary(
    id = id,
    code = code,
    date = runCatching { LocalDate.parse(reportDate) }.getOrNull(),
    shift = WorkShift.of(shift),
    status = ReportStatus.of(status),
    teamLabel = listOfNotNull(teamCode, teamName?.takeIf { it != teamCode }).joinToString(" · ").ifEmpty { "#${teamId.take(8)}" },
    entryCount = entryCount,
    peopleCount = peopleCount,
    personHours = personHours,
)

internal fun ReportWithDetail.toDetail(trackNames: Map<Long, String>, packageNames: Map<Long, String>): ReportDetail {
    // Lo que no se sabe nombrar se dice por su id, como en las otras dos aplicaciones.
    fun track(id: Long?) = id?.let { trackNames[it] ?: "#$it" }
    return ReportDetail(
        summary = report.toSummary(),
        packageLabel = report.executionPackageId?.let { packageNames[it] ?: "#$it" },
        notes = report.notes,
        incidents = report.incidents,
        rejectionReason = report.rejectionReason,
        detailLoaded = report.detailVersion != null,
        people = people.sortedWith(compareBy({ PersonRole.of(it.role).ordinal }, { it.fullName ?: it.code.orEmpty() })).map {
            ReportPerson(name = it.fullName ?: it.code ?: "#${it.personId.take(8)}", role = PersonRole.of(it.role), hours = it.hours)
        },
        vehicles = vehicles.sortedBy { it.code.orEmpty() }.map { v ->
            listOfNotNull(v.code, v.name?.takeIf { it != v.code }).joinToString(" · ").ifEmpty { "#${v.vehicleId.take(8)}" }
        },
        entries = entries.sortedBy { it.position }.map {
            ReportEntry(
                id = it.id,
                activity = it.activityName ?: it.activityCode,
                target = when {
                    it.elementId != null -> EntryTarget.Element(it.elementType, it.elementCode ?: "#${it.elementId!!.take(8)}", it.elementKp)
                    it.wireRunId != null -> EntryTarget.WireRun(it.wireRunCode ?: "#${it.wireRunId!!.take(8)}", it.fromKp, it.toKp)
                    else -> EntryTarget.None
                },
                trackLabel = track(it.trackId),
                quantity = it.quantity,
                inMetres = it.unit == "METRE",
                warning = it.warning,
                notes = it.notes,
            )
        },
        materials = materials.sortedBy { it.position }.map { m ->
            ReportMaterial(
                id = m.id,
                label = listOfNotNull(m.materialCode, m.materialName).joinToString(" · ").ifEmpty { "#${m.materialId.take(8)}" },
                quantity = m.quantity,
                unit = m.unitOfMeasure,
                status = MaterialStatus.of(m.stockStatus),
                error = m.stockError,
            )
        },
    )
}
