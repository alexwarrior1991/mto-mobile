package com.alejandro.mtomobile.feature.production.data

import com.alejandro.mtomobile.core.auth.Session
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.database.OutboxDao
import com.alejandro.mtomobile.core.database.ProgressDao
import com.alejandro.mtomobile.feature.production.model.ActivityProgress
import com.alejandro.mtomobile.feature.production.model.CellState
import com.alejandro.mtomobile.feature.production.model.StripGroup
import com.alejandro.mtomobile.feature.production.model.StripRow
import com.alejandro.mtomobile.feature.production.model.TrackProgress
import com.alejandro.mtomobile.feature.production.model.TrackStrip
import com.alejandro.mtomobile.feature.production.model.WireRunMetres
import com.alejandro.mtomobile.feature.production.model.WireRunProgress
import com.alejandro.mtomobile.feature.production.remote.ActivityCountDto
import com.alejandro.mtomobile.feature.production.remote.TrackStripDto
import kotlinx.serialization.json.Json
import com.alejandro.mtomobile.core.database.StockDao
import com.alejandro.mtomobile.feature.production.model.MaterialOption
import com.alejandro.mtomobile.feature.production.model.Option
import com.alejandro.mtomobile.feature.production.remote.AddMaterialBody
import com.alejandro.mtomobile.feature.production.remote.PersonHoursBody
import com.alejandro.mtomobile.core.database.PendingOperationEntity
import com.alejandro.mtomobile.core.database.ReportOutboxCount
import com.alejandro.mtomobile.feature.production.model.ActivityOption
import com.alejandro.mtomobile.feature.production.model.ChangeKind
import com.alejandro.mtomobile.feature.production.model.ElementOption
import com.alejandro.mtomobile.feature.production.model.PackageOption
import com.alejandro.mtomobile.feature.production.model.ProgressRules
import com.alejandro.mtomobile.feature.production.model.SyncProblem
import com.alejandro.mtomobile.feature.production.model.TeamOption
import com.alejandro.mtomobile.feature.production.model.TrackOption
import com.alejandro.mtomobile.feature.production.model.WireRunOption
import com.alejandro.mtomobile.feature.production.remote.AddEntriesBody
import com.alejandro.mtomobile.feature.production.remote.CreateReportBody
import java.math.BigDecimal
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

/** Pide que lo escrito salga hacia el servicio en cuanto haya red. */
fun interface PushRequester {
    fun requestPush()
}

private const val SCOPE_WIRE_RUN = "WIRE_RUN"
private const val MATERIAL_LIMIT = 30
private const val UNIT_METRE = "METRE"
private const val SCOPE_WIRE = "WIRE_RUN"

/** La tira tal como la da el servicio, repartida para pintarla: aquí no se cuenta nada, solo se agrupa por tipo. */
internal fun TrackStripDto.toStrip(fetchedAt: Instant): TrackStrip {
    val progress = activities.map { ActivityProgress(it.code, it.name.ifEmpty { it.code }, it.total, it.done, it.ratio, it.unit == UNIT_METRE) }
    val byCode = progress.associateBy { it.code }
    val groups = elements.filter { it.enabled }.groupBy { it.type }.map { (type, members) ->
        StripGroup(
            type = type,
            count = members.size,
            first = members.first().code,
            last = members.last().code,
            // Una fila por actividad de ese tipo que le aplique a alguno, en el orden de las actividades.
            rows = activities.filter { it.scope == type }.map { activity -> StripRow(byCode.getValue(activity.code), members.map { m -> m.cells[activity.code]?.let { CellState.of(it.state, it.markingId) } }) }
                .filter { row -> row.cells.any { it != null } },
        )
    }
    val wire = activities.filter { it.scope == SCOPE_WIRE }
    return TrackStrip(
        ratio = ratio,
        activities = progress,
        groups = groups,
        wireRuns = wireRuns.filter { it.enabled }.map { run ->
            WireRunProgress(
                run.code, run.startKp, run.endKp, run.lengthM,
                wire.mapNotNull { activity -> run.metres[activity.code]?.let { WireRunMetres(activity.name.ifEmpty { activity.code }, it.done ?: BigDecimal.ZERO, it.draft ?: BigDecimal.ZERO, it.manual ?: BigDecimal.ZERO) } },
            )
        },
        fetchedAt = fetchedAt,
    )
}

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
    private val outboxDao: OutboxDao,
    private val outbox: ProductionOutbox,
    private val sessions: SessionManager,
    private val pushRequester: PushRequester,
    private val stockDao: StockDao,
    private val progressDao: ProgressDao,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    val reports: Flow<List<ReportSummary>> = combine(reportDao.reports(), outboxDao.countsByReport()) { rows, counts ->
        val byReport = counts.associateBy { it.reportId }
        rows.map { it.toSummary(byReport[it.id]) }
    }

    fun report(id: String): Flow<ReportDetail?> = combine(
        reportDao.report(id),
        referenceDao.tracks(),
        referenceDao.executionPackages(),
        outboxDao.operationsOf(id),
    ) { stored, tracks, packages, operations ->
        stored?.toDetail(
            trackNames = tracks.associate { it.id to it.name },
            packageNames = packages.associate { it.id to it.name },
            operations = operations,
        )
    }

    private val session: Flow<Session?> = sessions.state.map { (it as? SessionState.SignedIn)?.session }

    /** Si la persona puede escribir partes: sin `production-write` no se le ofrece nada que el servicio vaya a negar. */
    val canWrite: Flow<Boolean> = session.map { it?.has(ProductionSynchronizer.PRODUCTION_API, "production-write") == true }

    /** Los equipos para los que la persona puede abrir un parte (su ámbito, el del servicio), con sus paquetes. */
    val teamOptions: Flow<List<TeamOption>> = combine(referenceDao.teams(), referenceDao.executionPackages(), session) { teams, packages, current ->
        val names = packages.associate { it.id to it.name }
        ProductionSynchronizer.scopeOf(teams.filter { it.active }, current?.username.orEmpty()).teams.map { team ->
            TeamOption(
                id = team.id,
                label = listOfNotNull(team.code, team.name?.takeIf { it != team.code }).joinToString(" · "),
                packages = team.executionPackageIds.map { PackageOption(it, names[it] ?: "#$it") },
            )
        }
    }

    val activityOptions: Flow<List<ActivityOption>> = referenceDao.activities().map { rows ->
        rows.filter { it.active }.map { ActivityOption(it.code, it.name, it.scope == SCOPE_WIRE_RUN) }
    }

    /** Las vías del paquete en las que hay algo sobre lo que registrar. */
    fun trackOptions(executionPackageId: Long): Flow<List<TrackOption>> =
        combine(referenceDao.trackIdsOfPackage(executionPackageId), referenceDao.tracks()) { ids, tracks ->
            val names = tracks.associate { it.id to it.name }
            ids.map { TrackOption(it, names[it] ?: "#$it") }.sortedBy { it.label }
        }

    /**
     * Los elementos de la vía sobre los que cabe esa actividad: de su tipo, activos, que la admiten
     * ([ProgressRules.admits]) y que, hasta donde sabe el dispositivo, aún no la tienen hecha.
     */
    fun elementOptions(trackId: Long, activityCode: String): Flow<List<ElementOption>> = combine(
        referenceDao.elementsOfTrack(trackId),
        referenceDao.activities(),
        reportDao.elementsDone(activityCode),
    ) { elements, activities, done ->
        val activity = activities.firstOrNull { it.code == activityCode } ?: return@combine emptyList()
        val taken = done.toSet()
        elements.filter {
            it.enabled && it.type == activity.scope && it.id !in taken &&
                ProgressRules.admits(activity.applicability, it.hasFoundation, it.hasAnchorage, it.hasPortal, it.anchorageCodes, it.rigid)
        }.map { ElementOption(it.id, it.code, it.kp) }
    }

    /** Los cantones de la vía del sistema de esa actividad. */
    fun wireRunOptions(trackId: Long, activityCode: String): Flow<List<WireRunOption>> =
        combine(referenceDao.wireRunsOfTrack(trackId), referenceDao.activities()) { runs, activities ->
            val activity = activities.firstOrNull { it.code == activityCode } ?: return@combine emptyList()
            runs.filter { it.enabled && ProgressRules.appliesToWireRun(activity.wireSystems, it.system) }
                .map { WireRunOption(it.id, it.code, it.startKp, it.endKp, it.lengthM) }
        }

    /** Aprobar y rechazar es de quien supervisa, que además escribe: los dos permisos, como en el servicio. */
    val canSupervise: Flow<Boolean> = session.map { it?.hasAll(ProductionSynchronizer.PRODUCTION_API, "production-supervise", "production-write") == true }

    suspend fun approve(reportId: String) = outbox.approve(reportId).also { pushRequester.requestPush() }

    suspend fun reject(reportId: String, reason: String) = outbox.reject(reportId, reason).also { pushRequester.requestPush() }

    /** El avance de cada vía, como lo da el servicio, con sus nombres. */
    val trackProgress: Flow<List<TrackProgress>> = combine(
        progressDao.tracks(), referenceDao.tracks(), referenceDao.executionPackages(), referenceDao.activities(),
    ) { rows, tracks, packages, activities ->
        val trackNames = tracks.associate { it.id to it.name }
        val packageNames = packages.associate { it.id to it.name }
        val byCode = activities.associateBy { it.code }
        rows.map { row ->
            TrackProgress(
                trackId = row.trackId,
                label = trackNames[row.trackId] ?: "#${row.trackId}",
                packageLabel = row.executionPackageId?.let { packageNames[it] ?: "#$it" },
                ratio = row.ratio,
                activities = runCatching { json.decodeFromString<List<ActivityCountDto>>(row.activities) }.getOrDefault(emptyList())
                    .sortedBy { byCode[it.activityCode]?.sortOrder ?: Int.MAX_VALUE }
                    .map { ActivityProgress(it.activityCode, byCode[it.activityCode]?.name ?: it.activityCode, it.total, it.done, it.ratio, byCode[it.activityCode]?.unit == UNIT_METRE) },
            )
        }.sortedWith(compareBy({ it.packageLabel.orEmpty() }, { it.label }))
    }

    /** La tira de una vía guardada en el dispositivo, o `null` si aún no se ha traído. */
    fun trackStrip(trackId: Long): Flow<TrackStrip?> = progressDao.strip(trackId).map { stored ->
        stored?.let { runCatching { json.decodeFromString<TrackStripDto>(it.json) }.getOrNull()?.toStrip(Instant.ofEpochMilli(it.fetchedAt)) }
    }

    /** Vuelve a pedir la tira de una vía. Devuelve si llegó; si no, se sigue viendo la que hubiera. */
    suspend fun refreshTrackStrip(trackId: Long): Boolean = synchronizer.refreshStrip(trackId) is SyncOutcome.Success

    /** Quien puede estar en un parte: todo el que figura en algún equipo de construcción activo. */
    val personOptions: Flow<List<Option>> = referenceDao.teams().map { teams ->
        teams.filter { it.active }.flatMap { listOfNotNull(it.leader) + it.crew }.distinctBy { it.personId }
            .map { Option(it.personId, it.fullName ?: it.code ?: "#${it.personId.take(8)}") }.sortedBy { it.label }
    }

    /** La flota activa. */
    val vehicleOptions: Flow<List<Option>> = referenceDao.activeVehicles().map { rows ->
        rows.map { v -> Option(v.id, listOfNotNull(v.code, v.name?.takeIf { it != v.code }).joinToString(" · ")) }
    }

    /** Apuntar material pide poder escribir partes y tener el catálogo del almacén en el dispositivo (`stock-read`). */
    val canAddMaterial: Flow<Boolean> = combine(canWrite, stockDao.materialCount()) { write, materials -> write && materials > 0 }

    /** Los materiales cuyo código o nombre contiene el texto: pocos, se elige escribiendo. */
    fun materialOptions(text: String): Flow<List<MaterialOption>> = stockDao.materials(text.trim(), MATERIAL_LIMIT).map { rows ->
        rows.map { MaterialOption(it.id, "${it.code} · ${it.name}", it.unitOfMeasure) }
    }

    val warehouseOptions: Flow<List<Option>> = stockDao.warehouses().map { rows -> rows.map { Option(it.id, "${it.code} · ${it.name}") } }

    suspend fun replacePeople(reportId: String, people: List<Pair<String, BigDecimal>>) =
        outbox.replacePeople(reportId, people.map { PersonHoursBody(it.first, it.second) }).also { pushRequester.requestPush() }

    suspend fun replaceVehicles(reportId: String, vehicleIds: List<String>) = outbox.replaceVehicles(reportId, vehicleIds).also { pushRequester.requestPush() }

    suspend fun addMaterial(reportId: String, materialId: String, warehouseId: String, quantity: BigDecimal, notes: String?) =
        outbox.addMaterial(reportId, AddMaterialBody(materialId, warehouseId, quantity, notes.clean())).also { pushRequester.requestPush() }

    suspend fun removeMaterial(reportId: String, lineId: String) = outbox.removeMaterial(reportId, lineId).also { pushRequester.requestPush() }

    /*
     * Las escrituras: se guardan en el dispositivo (ProductionOutbox) y se pide que salgan. Devuelven en
     * cuanto están guardadas; con cobertura o sin ella, la pantalla ya las enseña.
     */

    suspend fun createReport(teamId: String, executionPackageId: Long, date: LocalDate, shift: WorkShift): String =
        outbox.createReport(CreateReportBody(teamId, date.toString(), shift.name, executionPackageId)).also { pushRequester.requestPush() }

    suspend fun addElementEntries(reportId: String, activityCode: String, elementIds: List<String>, notes: String?) =
        outbox.addEntries(reportId, AddEntriesBody(activityCode, elementIds = elementIds, notes = notes.clean())).also { pushRequester.requestPush() }

    suspend fun addWireRunEntry(reportId: String, activityCode: String, wireRunId: String, metres: BigDecimal?, fromKp: BigDecimal?, toKp: BigDecimal?, notes: String?) =
        outbox.addEntries(reportId, AddEntriesBody(activityCode, wireRunId = wireRunId, quantity = metres, notes = notes.clean(), fromKp = fromKp, toKp = toKp))
            .also { pushRequester.requestPush() }

    suspend fun saveNotes(reportId: String, notes: String?, incidents: String?) = outbox.saveNotes(reportId, notes, incidents).also { pushRequester.requestPush() }

    suspend fun removeEntry(reportId: String, entryId: String) = outbox.removeEntry(reportId, entryId).also { pushRequester.requestPush() }

    suspend fun submit(reportId: String) = outbox.submit(reportId).also { pushRequester.requestPush() }

    /** Descartar deja lo local distinto de lo del servicio: además de subir lo que quede, se vuelve a traer. */
    suspend fun discard(operationId: Long) = outbox.discard(operationId).also { refresh() }

    suspend fun retry(operationId: Long) = outbox.retry(operationId).also { pushRequester.requestPush() }

    private fun String?.clean() = this?.trim()?.takeIf(String::isNotEmpty)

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

internal fun DailyReportEntity.toSummary(outbox: ReportOutboxCount? = null) = ReportSummary(
    pending = outbox?.pending ?: 0,
    rejected = outbox?.rejected ?: 0,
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

internal fun ReportWithDetail.toDetail(
    trackNames: Map<Long, String>,
    packageNames: Map<Long, String>,
    operations: List<PendingOperationEntity> = emptyList(),
): ReportDetail {
    val submitting = operations.any { it.kind == OperationKind.SUBMIT }
    // Lo que no se sabe nombrar se dice por su id, como en las otras dos aplicaciones.
    fun track(id: Long?) = id?.let { trackNames[it] ?: "#$it" }
    return ReportDetail(
        summary = report.toSummary(
            ReportOutboxCount(
                report.id,
                pending = operations.count { it.state == PendingOperationEntity.STATE_PENDING },
                rejected = operations.count { it.state == PendingOperationEntity.STATE_REJECTED },
            ),
        ),
        executionPackageId = report.executionPackageId,
        vehicleIds = vehicles.map { it.vehicleId },
        editable = report.status == ProductionOutbox.STATUS_DRAFT && !submitting,
        reviewable = report.status == ProductionOutbox.STATUS_SUBMITTED && report.serverId != null && operations.isEmpty(),
        submitting = submitting && report.status == ProductionOutbox.STATUS_DRAFT,
        problems = operations.filter { it.state == PendingOperationEntity.STATE_REJECTED }.map {
            SyncProblem(it.id, ChangeKind.entries.firstOrNull { kind -> kind.name == it.kind } ?: ChangeKind.UNKNOWN, it.errorCode, it.errorMessage)
        },
        packageLabel = report.executionPackageId?.let { packageNames[it] ?: "#$it" },
        notes = report.notes,
        incidents = report.incidents,
        rejectionReason = report.rejectionReason,
        detailLoaded = report.detailVersion != null,
        people = people.sortedWith(compareBy({ PersonRole.of(it.role).ordinal }, { it.fullName ?: it.code.orEmpty() })).map {
            ReportPerson(name = it.fullName ?: it.code ?: "#${it.personId.take(8)}", role = PersonRole.of(it.role), hours = it.hours, id = it.personId)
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
                pending = it.pendingOperationId != null,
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
                pending = m.pendingOperationId != null,
                removable = m.stockStatus == "PENDING" || m.stockStatus == "REJECTED",
            )
        },
    )
}
