package com.alejandro.mtomobile.feature.maintenance.data

import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.database.MaintenanceTemplateItemEntity
import com.alejandro.mtomobile.core.database.StockDao
import com.alejandro.mtomobile.core.database.StockMaterialEntity
import com.alejandro.mtomobile.core.database.StockWarehouseEntity
import com.alejandro.mtomobile.core.network.StockApi
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.core.database.MaintenanceDao
import com.alejandro.mtomobile.core.database.MaintenanceOutboxDao
import com.alejandro.mtomobile.core.database.MaintenanceTaskTypeEntity
import com.alejandro.mtomobile.core.database.SyncStateDao
import com.alejandro.mtomobile.core.database.SyncStateEntity
import com.alejandro.mtomobile.core.network.ApiException
import com.alejandro.mtomobile.core.network.PageDto
import com.alejandro.mtomobile.feature.maintenance.remote.MaintenanceApi
import com.alejandro.mtomobile.feature.maintenance.remote.MaintenanceTeamDto
import com.alejandro.mtomobile.feature.maintenance.remote.ShiftDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerializationException
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

sealed interface MaintenanceSyncOutcome {
    data object Success : MaintenanceSyncOutcome
    data object Offline : MaintenanceSyncOutcome
    data object SignedOut : MaintenanceSyncOutcome
    data object NotAllowed : MaintenanceSyncOutcome
    data class Failed(val reason: String) : MaintenanceSyncOutcome
}

/**
 * Trae de mto-maintenance los turnos de estos días con sus tareas y su checklist, y los deja en el
 * dispositivo. Las mismas reglas que la de producción: una pasada a la vez, primero sube y después baja, lo
 * independiente a la vez, las tareas de los turnos de cuatro en cuatro, y un turno con algo por subir no se pisa.
 *
 * El ámbito: quien figura en algún equipo (jefe, supervisor o lineman) trae los turnos de sus equipos; quien
 * no figura en ninguno, los de todos.
 */
@Singleton
class MaintenanceSynchronizer @Inject constructor(
    private val api: MaintenanceApi,
    private val dao: MaintenanceDao,
    private val outboxDao: MaintenanceOutboxDao,
    private val outbox: MaintenanceOutbox,
    private val syncStateDao: SyncStateDao,
    private val stockApi: StockApi,
    private val stockDao: StockDao,
    private val owner: LocalDataOwner,
    private val sessions: SessionManager,
    private val clock: Clock,
) {
    private val mutex = Mutex()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    suspend fun sync(): MaintenanceSyncOutcome = mutex.withLock {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return MaintenanceSyncOutcome.SignedOut
        if (!session.has(MAINTENANCE_API, "maintenance-read")) return MaintenanceSyncOutcome.NotAllowed

        _running.value = true
        try {
            owner.claim(session.userId)
            when (outbox.push()) {
                MaintenancePush.SIGNED_OUT -> return@withLock MaintenanceSyncOutcome.SignedOut
                MaintenancePush.OFFLINE -> return@withLock MaintenanceSyncOutcome.Offline
                MaintenancePush.DONE -> Unit
            }
            pull(session.username, stock = session.has(STOCK_API, "stock-read") && !session.has(PRODUCTION_API, "production-read"))
            syncStateDao.save(SyncStateEntity(RESOURCE, lastSyncedAt = clock.millis(), lastError = null))
            MaintenanceSyncOutcome.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            outcomeOf(e).also { if (it is MaintenanceSyncOutcome.Failed) syncStateDao.saveError(RESOURCE, it.reason) }
        } catch (e: SerializationException) {
            MaintenanceSyncOutcome.Failed("unreadable-response").also { syncStateDao.saveError(RESOURCE, it.reason) }
        } finally {
            _running.value = false
        }
    }

    private suspend fun pull(username: String, stock: Boolean) = coroutineScope {
        // El catálogo del almacén lo trae producción a quien la lee; a quien solo es de mantenimiento, esta pasada.
        if (stock) launch { pullStock() }
        launch { pullTemplates() }
        launch { dao.replaceTaskTypes(api.taskTypes().map { MaintenanceTaskTypeEntity(it.code, it.description) }) }

        val own = teamsOf(api.teams(), username)
        val today = LocalDate.now(clock.withZone(ZoneId.systemDefault()))
        val from = today.minusDays(DAYS_BACK).toString()
        val to = today.plusDays(DAYS_AHEAD).toString()
        val shifts = if (own.isEmpty()) {
            allPages { page -> api.shifts(null, from, to, page, PAGE_SIZE) }
        } else {
            own.map { team -> async { allPages { page -> api.shifts(team.id, from, to, page, PAGE_SIZE) } } }.awaitAll().flatten()
        }.distinctBy { it.id }.filter { it.status != CANCELLED }

        // Un turno con algo por subir no se pisa: lo que la persona hizo sigue a la vista hasta que salga o lo descarte.
        val unsynced = outboxDao.shiftsWithOperations().toSet()
        dao.replaceShifts(shifts.map(ShiftDto::toEntity), keep = unsynced)

        val permits = Semaphore(TASK_PARALLELISM)
        shifts.filter { it.id !in unsynced }.map { shift ->
            async {
                permits.withPermit {
                    try {
                        dao.replaceTasks(shift.id, api.shiftTasks(shift.id).map { it.toEntities(shift.id) })
                    } catch (_: ApiException.NotFound) {
                        // Un turno borrado entre la lista y sus tareas: la siguiente pasada lo quita.
                    }
                }
            }
        }.awaitAll()
    }

    /** Los puntos de la plantilla activa de cada tipo de activo: con ellos se contesta una inspección sin cobertura. */
    private suspend fun pullTemplates() {
        val items = api.inspectionTemplates().filter { it.active && it.assetType != null }.flatMap { template ->
            template.items.filter { it.code.isNotBlank() }.distinctBy { it.code }.map {
                MaintenanceTemplateItemEntity(template.assetType!!, it.code, it.label, it.unit, it.minValue, it.maxValue, it.requiresMeasure, it.orderIndex)
            }
        }.distinctBy { it.assetType to it.code }
        dao.replaceTemplateItems(items)
    }

    /** Si mto-stock no contesta, se queda el catálogo de la vez anterior y lo demás sigue. */
    private suspend fun pullStock() {
        try {
            val materials = allPages { page -> stockApi.materials(page, STOCK_PAGE_SIZE) }
            val warehouses = allPages { page -> stockApi.warehouses(page, STOCK_PAGE_SIZE) }
            stockDao.replace(materials.map { StockMaterialEntity(it.id, it.code, it.name, it.unitOfMeasure) }, warehouses.map { StockWarehouseEntity(it.id, it.code, it.name) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: ApiException) {
        } catch (_: SerializationException) {
        }
    }

    private suspend fun <T> allPages(fetch: suspend (page: Int) -> PageDto<T>): List<T> {
        val all = mutableListOf<T>()
        var page = 0
        do {
            val result = fetch(page)
            all += result.content
            page++
        } while (page < result.page.totalPages && result.content.isNotEmpty())
        return all
    }

    private fun outcomeOf(e: ApiException): MaintenanceSyncOutcome = when (e) {
        is ApiException.Unreachable, is ApiException.Unanswered, is ApiException.Unavailable -> MaintenanceSyncOutcome.Offline
        is ApiException.SessionExpired -> MaintenanceSyncOutcome.SignedOut
        is ApiException.Forbidden -> MaintenanceSyncOutcome.NotAllowed
        is ApiException.Http -> MaintenanceSyncOutcome.Failed(e.problem.code ?: "http-${e.problem.status}")
    }

    companion object {
        const val RESOURCE = "maintenance"
        const val MAINTENANCE_API = "mto-maintenance-api"
        const val STOCK_API = "mto-stock-api"
        private const val PRODUCTION_API = "mto-production-api"
        private const val STOCK_PAGE_SIZE = 200
        private const val PAGE_SIZE = 100
        private const val TASK_PARALLELISM = 4
        private const val CANCELLED = "CANCELLED"

        /** Los turnos de hace unos días (para ver lo hecho) y de las dos semanas que vienen (para saber qué toca). */
        const val DAYS_BACK = 3L
        const val DAYS_AHEAD = 14L

        /** Los equipos activos en los que figura la persona, sin distinguir mayúsculas. */
        internal fun teamsOf(teams: List<MaintenanceTeamDto>, username: String): List<MaintenanceTeamDto> {
            val name = username.lowercase(Locale.ROOT)
            return teams.filter { team ->
                team.active && (listOfNotNull(team.leader, team.supervisor) + team.members).any { it.username?.lowercase(Locale.ROOT) == name }
            }
        }
    }
}
