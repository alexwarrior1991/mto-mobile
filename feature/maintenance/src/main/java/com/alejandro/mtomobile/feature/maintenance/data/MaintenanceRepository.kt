package com.alejandro.mtomobile.feature.maintenance.data

import com.alejandro.mtomobile.core.database.MaintenanceOperationEntity
import com.alejandro.mtomobile.core.database.MaintenanceRecordEntity
import com.alejandro.mtomobile.core.database.MaintenanceShiftEntity
import com.alejandro.mtomobile.core.database.StockDao
import com.alejandro.mtomobile.feature.maintenance.model.InspectionResult
import com.alejandro.mtomobile.feature.maintenance.model.MaintenanceOption
import com.alejandro.mtomobile.feature.maintenance.model.RecordSummary
import com.alejandro.mtomobile.feature.maintenance.model.TaskMaterial
import com.alejandro.mtomobile.feature.maintenance.remote.TaskMaterialBody
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.database.MaintenanceDao
import com.alejandro.mtomobile.core.database.MaintenanceOutboxDao
import com.alejandro.mtomobile.core.database.PendingOperationEntity
import com.alejandro.mtomobile.core.database.ReferenceDao
import com.alejandro.mtomobile.core.database.SyncStateDao
import com.alejandro.mtomobile.core.database.TaskWithItems
import com.alejandro.mtomobile.feature.maintenance.model.CheckItem
import com.alejandro.mtomobile.feature.maintenance.model.CheckResult
import com.alejandro.mtomobile.feature.maintenance.model.DefectSeverity
import com.alejandro.mtomobile.feature.maintenance.model.MaintenanceSyncStatus
import com.alejandro.mtomobile.feature.maintenance.model.ShiftDetail
import com.alejandro.mtomobile.feature.maintenance.model.ShiftStatus
import com.alejandro.mtomobile.feature.maintenance.model.ShiftSummary
import com.alejandro.mtomobile.feature.maintenance.model.TaskDetail
import com.alejandro.mtomobile.feature.maintenance.model.TaskProblem
import com.alejandro.mtomobile.feature.maintenance.model.TaskStatus
import com.alejandro.mtomobile.feature.maintenance.model.TaskSummary
import com.alejandro.mtomobile.feature.maintenance.remote.InlineDefectBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Pide que lo hecho en el dispositivo salga hacia mto-maintenance en cuanto haya red. */
fun interface MaintenancePushRequester {
    fun requestPush()
}

/** Lo que las pantallas de mantenimiento leen, **siempre de la base del dispositivo**, y lo que escriben, que pasa por la cola. */
@Singleton
class MaintenanceRepository @Inject constructor(
    private val dao: MaintenanceDao,
    private val outboxDao: MaintenanceOutboxDao,
    private val referenceDao: ReferenceDao,
    private val stockDao: StockDao,
    private val syncStateDao: SyncStateDao,
    private val synchronizer: MaintenanceSynchronizer,
    private val outbox: MaintenanceOutbox,
    sessions: SessionManager,
    private val pushRequester: MaintenancePushRequester,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) {
    val canWrite: Flow<Boolean> = sessions.state.map { state ->
        (state as? SessionState.SignedIn)?.session?.has(MaintenanceSynchronizer.MAINTENANCE_API, "maintenance-write") == true
    }

    val shifts: Flow<List<ShiftSummary>> = combine(dao.shifts(), outboxDao.countsByTask()) { rows, counts ->
        val byShift = counts.groupBy { it.shiftId }
        rows.map { row ->
            val own = byShift[row.shift.id].orEmpty()
            ShiftSummary(
                id = row.shift.id, code = row.shift.code, date = runCatching { LocalDate.parse(row.shift.shiftDate) }.getOrNull(),
                status = ShiftStatus.of(row.shift.status),
                teamLabel = listOfNotNull(row.shift.teamCode, row.shift.teamName?.takeIf { it != row.shift.teamCode }).joinToString(" · ").ifEmpty { null },
                fullPossession = row.shift.possessionType?.let { it == "FULL" }, tasks = row.tasks, completed = row.completed,
                pending = own.sumOf { it.pending }, rejected = own.sumOf { it.rejected },
            )
        }
    }

    /** Con catálogo del almacén en el dispositivo (`stock-read`) se puede apuntar el material gastado. */
    val canAddMaterial: Flow<Boolean> = stockDao.materialCount().map { it > 0 }

    /** Los materiales cuyo código o nombre contiene el texto: pocos, se elige escribiendo. */
    fun materialOptions(text: String): Flow<List<MaintenanceOption>> = stockDao.materials(text.trim(), MATERIAL_LIMIT).map { rows ->
        rows.map { MaintenanceOption(it.id, "${it.code} · ${it.name}", it.unitOfMeasure) }
    }

    val warehouseOptions: Flow<List<MaintenanceOption>> = stockDao.warehouses().map { rows -> rows.map { MaintenanceOption(it.id, "${it.code} · ${it.name}") } }

    fun shift(id: String): Flow<ShiftDetail?> = combine(
        combine(shifts, dao.shift(id), outboxDao.ofShift(id), dao.records(id)) { all, stored, operations, records ->
            ShiftParts(all.firstOrNull { it.id == id }, stored, operations, records)
        },
        dao.tasksOf(id), outboxDao.countsByTask(), referenceDao.tracks(),
    ) { (summary, stored, operations, records), tasks, counts, tracks ->
        if (summary == null || stored == null) return@combine null
        val names = tracks.associate { it.id to it.name }
        val byTask = counts.associateBy { it.taskId }
        ShiftDetail(
            summary = summary, plannedStart = stored.plannedStart?.let(Instant::ofEpochMilli), plannedEnd = stored.plannedEnd?.let(Instant::ofEpochMilli),
            // Lo que no se sabe nombrar se dice por su id, como en las aplicaciones web.
            tracks = stored.trackIds.map { names[it] ?: "#$it" }, startKp = stored.startKp, endKp = stored.endKp, leader = stored.leader,
            supervisor = stored.supervisor, linemen = stored.linemen, vehicles = stored.vehicles, instruments = stored.instruments,
            earthingPoints = stored.earthingPoints, observations = stored.observations,
            tasks = tasks.filter { it.task.status != "CANCELLED" }.map { it.toSummary(names, byTask[it.task.id]?.pending ?: 0, byTask[it.task.id]?.rejected ?: 0) },
            vehicleOptions = stored.vehicleIds.zip(stored.vehicles).filter { it.first.isNotEmpty() }.map { (vehicleId, label) -> MaintenanceOption(vehicleId, label) },
            problems = operations.filter { it.taskId.isEmpty() && it.state == PendingOperationEntity.STATE_REJECTED }.map { TaskProblem(it.id, it.kind, it.errorCode, it.errorMessage) },
            records = records.map {
                RecordSummary(it.id, it.kind == MaintenanceRecordKind.INSPECTION, it.assetLabel, it.summary, it.description, Instant.ofEpochMilli(it.createdAt), it.serverCode)
            },
            openTasks = tasks.count { it.task.status == MaintenanceOutbox.PENDING || it.task.status == MaintenanceOutbox.IN_PROGRESS },
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun task(id: String): Flow<TaskDetail?> = combine(
        dao.task(id), outboxDao.ofTask(id), referenceDao.tracks(), dao.taskTypes(),
        // La plantilla de inspección de su tipo de activo.
        dao.task(id).map { it?.task?.assetType }.distinctUntilChanged().flatMapLatest { type -> if (type == null) flowOf(emptyList()) else dao.templateItems(type) },
    ) { stored, operations, tracks, types, template ->
        stored ?: return@combine null
        val shiftStatus = dao.shiftOnce(stored.task.shiftId)?.status
        val names = tracks.associate { it.id to it.name }
        val descriptions = types.associate { it.code to it.description }
        TaskDetail(
            summary = stored.toSummary(
                names, operations.count { it.state == PendingOperationEntity.STATE_PENDING }, operations.count { it.state == PendingOperationEntity.STATE_REJECTED },
            ),
            shiftInProgress = shiftStatus == MaintenanceOutbox.IN_PROGRESS,
            taskTypes = stored.task.taskTypeCodes.map { code -> descriptions[code]?.takeIf(String::isNotBlank)?.let { "$code · $it" } ?: code },
            notes = stored.task.notes, defectsFound = stored.task.defectsFound,
            startedAt = stored.task.startedAt?.let(Instant::ofEpochMilli), completedAt = stored.task.completedAt?.let(Instant::ofEpochMilli),
            items = stored.items.sortedBy { it.orderIndex }.map {
                CheckItem(
                    it.id, it.label.ifEmpty { it.code }, it.unit, it.minValue, it.maxValue, it.requiresMeasure, it.measuredValue,
                    CheckResult.entries.firstOrNull { r -> r.name == it.itemResult }, it.notes, it.outOfRange,
                )
            },
            problems = operations.filter { it.state == PendingOperationEntity.STATE_REJECTED }.map { TaskProblem(it.id, it.kind, it.errorCode, it.errorMessage) },
            hasAsset = stored.task.assetId != null,
            shiftWorked = shiftStatus == MaintenanceOutbox.IN_PROGRESS || shiftStatus == MaintenanceOutbox.CLOSED,
            // El código del punto hace de id: es por lo que se contesta una inspección.
            inspectionItems = template.map { CheckItem(it.code, it.label.ifEmpty { it.code }, it.unit, it.minValue, it.maxValue, it.requiresMeasure, null, null, null, false) },
        )
    }

    val syncStatus: Flow<MaintenanceSyncStatus> = combine(synchronizer.running, syncStateDao.state(MaintenanceSynchronizer.RESOURCE)) { running, state ->
        MaintenanceSyncStatus(running, state?.lastSyncedAt?.let(Instant::ofEpochMilli), state?.lastError)
    }

    /** En el ámbito de la aplicación: salir de la pantalla a media sincronización no la corta. */
    fun refresh() {
        applicationScope.launch { synchronizer.sync() }
    }

    suspend fun startTask(taskId: String) = outbox.startTask(taskId).also { pushRequester.requestPush() }

    suspend fun answerCheckItem(taskId: String, itemId: String, measuredValue: BigDecimal?, result: CheckResult?, notes: String?) =
        outbox.answerCheckItem(taskId, itemId, CheckItemAnswer(measuredValue, result?.name, notes?.trim()?.takeIf(String::isNotEmpty))).also { pushRequester.requestPush() }

    suspend fun completeTask(
        taskId: String, notes: String?, defectsFound: String?, workComplete: Boolean, defects: List<Pair<DefectSeverity, String>>, materials: List<TaskMaterial> = emptyList(),
    ) = outbox.completeTask(
        taskId, notes, defectsFound, workComplete,
        // Un defecto sin descripción no viaja: el servicio la exige.
        defects.filter { it.second.isNotBlank() }.map { InlineDefectBody(it.first.name, it.second.trim()) },
        materials.map { TaskMaterialBody(it.material.id, it.warehouse.id, it.quantity, it.material.unit) },
    ).also { pushRequester.requestPush() }

    suspend fun startShift(shiftId: String) = outbox.startShift(shiftId).also { pushRequester.requestPush() }

    suspend fun closeShift(shiftId: String, observations: String?, parkings: Map<String, String>) = outbox.closeShift(shiftId, observations, parkings).also { pushRequester.requestPush() }

    suspend fun createDefect(taskId: String, severity: DefectSeverity, description: String) = outbox.createDefect(taskId, severity.name, description).also { pushRequester.requestPush() }

    /** [answers], por el código de cada punto: su medida, su resultado y sus notas. Lo que no se contestó no viaja. */
    suspend fun createInspection(
        taskId: String, result: InspectionResult, description: String?, detectedDefects: String?, recommendedActions: String?,
        answers: Map<String, Triple<BigDecimal?, CheckResult?, String?>>,
    ) = outbox.createInspection(
        taskId, result.name, description, detectedDefects, recommendedActions,
        answers.filterValues { it.first != null || it.second != null || !it.third.isNullOrBlank() }
            .mapValues { (_, a) -> CheckItemAnswer(a.first, a.second?.name, a.third?.trim()?.takeIf(String::isNotEmpty)) },
    ).also { pushRequester.requestPush() }

    /** Descartar deja lo local distinto de lo del servicio: se vuelve a traer. */
    suspend fun discard(operationId: Long) = outbox.discard(operationId).also { refresh() }

    suspend fun retry(operationId: Long) = outbox.retry(operationId).also { pushRequester.requestPush() }

    private data class ShiftParts(val summary: ShiftSummary?, val stored: MaintenanceShiftEntity?, val operations: List<MaintenanceOperationEntity>, val records: List<MaintenanceRecordEntity>)

    private companion object {
        const val MATERIAL_LIMIT = 20
    }
}

private fun TaskWithItems.toSummary(trackNames: Map<Long, String>, pending: Int, rejected: Int) = TaskSummary(
    id = task.id,
    // El activo, por su nombre natural (perfil 12-2.27) y si no por su código.
    title = task.assetName?.takeIf(String::isNotBlank) ?: task.assetCode ?: "#${task.id.take(8)}",
    description = task.description, status = TaskStatus.of(task.status), trackLabel = task.trackId?.let { trackNames[it] ?: "#$it" },
    startKp = task.startKp, endKp = task.endKp, pending = pending, rejected = rejected,
)
