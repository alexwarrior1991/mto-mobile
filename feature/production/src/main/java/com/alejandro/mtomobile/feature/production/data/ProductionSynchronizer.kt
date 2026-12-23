package com.alejandro.mtomobile.feature.production.data

import com.alejandro.mtomobile.core.auth.Session
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.database.ExecutionPackageEntity
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.core.database.OutboxDao
import com.alejandro.mtomobile.core.database.ProgressDao
import com.alejandro.mtomobile.core.database.TrackProgressEntity
import com.alejandro.mtomobile.core.database.TrackStripEntity
import kotlinx.serialization.json.Json
import com.alejandro.mtomobile.core.database.StockDao
import com.alejandro.mtomobile.core.database.StockMaterialEntity
import com.alejandro.mtomobile.core.database.StockWarehouseEntity
import com.alejandro.mtomobile.feature.production.remote.StockApi
import com.alejandro.mtomobile.core.database.ReferenceDao
import com.alejandro.mtomobile.core.database.ReportDao
import com.alejandro.mtomobile.core.database.SyncStateDao
import com.alejandro.mtomobile.core.database.SyncStateEntity
import com.alejandro.mtomobile.core.database.TeamEntity
import com.alejandro.mtomobile.core.database.TrackEntity
import com.alejandro.mtomobile.core.network.ApiException
import com.alejandro.mtomobile.feature.production.remote.ConfigurationApi
import com.alejandro.mtomobile.feature.production.remote.PageDto
import com.alejandro.mtomobile.feature.production.remote.ProductionApi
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
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Cómo acabó una pasada de sincronización. */
sealed interface SyncOutcome {
    data object Success : SyncOutcome

    /** Sin cobertura, o el servicio no contestó: lo guardado sigue valiendo y se volverá a intentar. */
    data object Offline : SyncOutcome

    /** No hay nadie dentro, o su sesión ya no vale. */
    data object SignedOut : SyncOutcome

    /** La persona no tiene `production-read`: no hay nada que traer. */
    data object NotAllowed : SyncOutcome

    /** El servicio dijo que no, o contestó algo que no se sabe leer. */
    data class Failed(val reason: String) : SyncOutcome
}

/** De qué equipos se trae: los de la persona (`limited`) o todos. */
internal data class Scope(val teams: List<TeamEntity>, val limited: Boolean)

/**
 * Trae de mto-production lo que la persona necesita para trabajar sin cobertura y lo deja en el
 * dispositivo: sus equipos, las actividades, la flota, los elementos y los cantones de sus paquetes, los
 * nombres de las vías y sus partes recientes, cada uno con su detalle.
 *
 * - **Una pasada a la vez** (`Mutex`): quien pide otra mientras corre una espera a esa.
 * - **El ámbito es el del servicio** (`ProductionScope`): quien figura en algún equipo trae lo de sus
 *   equipos; quien no figura en ninguno (un encargado), lo de todos.
 * - **Lo independiente va a la vez** (`async`), y el detalle de los partes, de cuatro en cuatro
 *   (`Semaphore`): más sería ocupar el pool del servicio desde un móvil.
 * - **Solo se pide el detalle de lo que cambió**: la lista trae la `version` de cada parte.
 * - **Primero sube, después baja**: la cola de salida ([ProductionOutbox]) se vacía antes de traer nada, y
 *   un parte con algo sin sincronizar no se pisa.
 * - **Cada cosa se guarda en su transacción, entera o nada**; una pasada cortada a medias deja lo de antes.
 */
@Singleton
class ProductionSynchronizer @Inject constructor(
    private val api: ProductionApi,
    private val configurationApi: ConfigurationApi,
    private val referenceDao: ReferenceDao,
    private val reportDao: ReportDao,
    private val syncStateDao: SyncStateDao,
    private val owner: LocalDataOwner,
    private val sessions: SessionManager,
    private val clock: Clock,
    private val outbox: ProductionOutbox,
    private val outboxDao: OutboxDao,
    private val stockApi: StockApi,
    private val stockDao: StockDao,
    private val progressDao: ProgressDao,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private val mutex = Mutex()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    suspend fun sync(): SyncOutcome = mutex.withLock {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return SyncOutcome.SignedOut
        if (!session.has(PRODUCTION_API, "production-read")) return SyncOutcome.NotAllowed

        _running.value = true
        try {
            owner.claim(session.userId)
            // Primero sube lo escrito aquí, después baja: así lo que se trae ya lo incluye.
            when (outbox.push()) {
                PushOutcome.SIGNED_OUT -> return@withLock SyncOutcome.SignedOut
                PushOutcome.OFFLINE -> return@withLock SyncOutcome.Offline
                PushOutcome.DONE -> Unit
            }
            pull(session)
            syncStateDao.save(SyncStateEntity(RESOURCE, lastSyncedAt = clock.millis(), lastError = null))
            SyncOutcome.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            outcomeOf(e).also { if (it is SyncOutcome.Failed) syncStateDao.saveError(RESOURCE, it.reason) }
        } catch (e: SerializationException) {
            SyncOutcome.Failed("unreadable-response").also { syncStateDao.saveError(RESOURCE, it.reason) }
        } finally {
            _running.value = false
        }
    }

    private suspend fun pull(session: Session) = coroutineScope {
        val teams = api.teams(active = true).map { it.toEntity() }
        referenceDao.replaceTeams(teams)
        val scope = scopeOf(teams, session.username)
        val packages = scope.teams.flatMap { it.executionPackageIds }.distinct()

        // Lo que no depende de nada más, a la vez.
        launch { referenceDao.replaceActivities(api.activities().map { it.toEntity() }) }
        launch { referenceDao.replaceVehicles(api.vehicles(active = true).map { it.toEntity() }) }
        if (session.has(CONFIGURATION_API, "config-read")) launch { pullNames() }
        // Sin `stock-read` no se pide (sería un 403), y entonces la app no ofrece apuntar material.
        if (session.has(STOCK_API, "stock-read") && session.has(PRODUCTION_API, "production-write")) launch { pullStock() }

        launch {
            val elements = packages.map { pkg -> async { allPages { page -> api.elements(pkg, page, PAGE_SIZE) } } }.awaitAll().flatten()
            referenceDao.replaceElements(elements.map { it.toEntity() })
        }
        launch {
            // Los cantones no se filtran por paquete en el servicio: se traen todos y se quedan los de los paquetes.
            val wireRuns = allPages { page -> api.wireRuns(page, PAGE_SIZE) }.filter { it.executionPackageId in packages }
            referenceDao.replaceWireRuns(wireRuns.map { it.toEntity() })
        }
        launch { pullReports(scope) }
        launch { pullProgress(scope, packages) }
    }

    /**
     * El avance por vía de los paquetes del ámbito. La tira de cada vía (elemento a elemento) pesa: quien
     * figura en algún equipo se la lleva entera, porque son pocas vías y es donde trabaja sin cobertura; quien
     * lo ve todo (un encargado) trae el resumen de todas y la tira de la vía que abra ([refreshStrip]).
     */
    private suspend fun pullProgress(scope: Scope, packages: List<Long>) = coroutineScope {
        val tracks = packages.map { pkg -> async { api.trackProgress(pkg) } }.awaitAll().flatten().distinctBy { it.trackId }
        progressDao.replaceTracks(tracks.map { TrackProgressEntity(it.trackId, it.executionPackageId, it.ratio, json.encodeToString(it.activities)) })
        if (!scope.limited) return@coroutineScope
        val permits = Semaphore(DETAIL_PARALLELISM)
        tracks.map { track -> async { permits.withPermit { storeStrip(track.trackId) } } }.awaitAll()
    }

    private suspend fun storeStrip(trackId: Long) {
        try {
            progressDao.saveStrip(TrackStripEntity(trackId, json.encodeToString(api.trackStrip(trackId)), clock.millis()))
        } catch (_: ApiException.NotFound) {
            // Una vía que dejó de tener nada que construir entre la lista y su tira.
        }
    }

    /** La tira de una vía, pedida al abrirla. Sin cobertura se queda la que hubiera. */
    suspend fun refreshStrip(trackId: Long): SyncOutcome = try {
        storeStrip(trackId)
        SyncOutcome.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        outcomeOf(e)
    } catch (e: SerializationException) {
        SyncOutcome.Failed("unreadable-response")
    }

    private suspend fun pullReports(scope: Scope) = coroutineScope {
        val from = LocalDate.now(clock).minusDays(REPORT_WINDOW_DAYS).toString()
        val summaries = if (scope.limited) {
            scope.teams.map { team -> async { allPages { page -> api.reports(team.id, from, page, PAGE_SIZE) } } }.awaitAll().flatten()
        } else {
            allPages { page -> api.reports(null, from, page, PAGE_SIZE) }
        }
        // Un parte con algo sin sincronizar (por mandar, o rechazado) no se pisa con lo del servicio: lo
        // que la persona escribió sigue a la vista hasta que salga o lo descarte.
        val unsynced = outboxDao.reportsWithOperations().toSet()
        reportDao.replaceSummaries(summaries.map { it.toEntity() }, keep = unsynced)

        val stale = reportDao.storedVersions().filter { it.serverId != null && it.id !in unsynced && it.detailVersion != it.version }
        val permits = Semaphore(DETAIL_PARALLELISM)
        stale.map { stored ->
            async {
                permits.withPermit {
                    try {
                        reportDao.replaceDetail(api.report(stored.serverId!!).toEntities(localId = stored.id))
                    } catch (_: ApiException.NotFound) {
                        // Un borrador borrado entre la lista y su detalle: la siguiente pasada lo quita.
                    }
                }
            }
        }.awaitAll()
    }

    /** Los nombres son un adorno: si mto-configuration no contesta, las vías se dicen por su id y lo demás sigue. */
    private suspend fun pullNames() {
        try {
            val tracks = allPages { page -> configurationApi.tracks(page, NAMES_PAGE_SIZE) }
            val packages = allPages { page -> configurationApi.executionPackages(page, NAMES_PAGE_SIZE) }
            referenceDao.replaceNames(
                tracks.mapNotNull { dto -> dto.name?.let { TrackEntity(dto.id, it, dto.executionPackageId) } },
                packages.mapNotNull { dto -> dto.name?.let { ExecutionPackageEntity(dto.id, it) } },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: ApiException) {
        } catch (_: SerializationException) {
        }
    }

    /** El catálogo del almacén, para apuntar material. Si mto-stock no contesta, se queda el de la vez anterior y lo demás sigue. */
    private suspend fun pullStock() {
        try {
            val materials = allPages { page -> stockApi.materials(page, STOCK_PAGE_SIZE) }
            val warehouses = allPages { page -> stockApi.warehouses(page, STOCK_PAGE_SIZE) }
            stockDao.replace(
                materials.map { StockMaterialEntity(it.id, it.code, it.name, it.unitOfMeasure) },
                warehouses.map { StockWarehouseEntity(it.id, it.code, it.name) },
            )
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

    private fun outcomeOf(e: ApiException): SyncOutcome = when (e) {
        is ApiException.Unreachable, is ApiException.Unanswered, is ApiException.Unavailable -> SyncOutcome.Offline
        is ApiException.SessionExpired -> SyncOutcome.SignedOut
        is ApiException.Forbidden -> SyncOutcome.NotAllowed
        is ApiException.Http -> SyncOutcome.Failed(e.problem.code ?: "http-${e.problem.status}")
    }

    companion object {
        const val RESOURCE = "production"
        const val PRODUCTION_API = "mto-production-api"
        private const val CONFIGURATION_API = "mto-configuration-api"
        const val STOCK_API = "mto-stock-api"
        private const val STOCK_PAGE_SIZE = 200
        private const val PAGE_SIZE = 500
        private const val NAMES_PAGE_SIZE = 1000
        private const val DETAIL_PARALLELISM = 4

        /** Los partes de las últimas semanas: lo que alguien abre en la obra. Lo anterior está en la web. */
        const val REPORT_WINDOW_DAYS = 30L

        /** Los equipos en los que figura la persona; si no figura en ninguno, todos: el ámbito del servicio. */
        internal fun scopeOf(teams: List<TeamEntity>, username: String): Scope {
            val name = username.lowercase(Locale.ROOT)
            val own = teams.filter { name in it.usernames }
            return if (own.isEmpty()) Scope(teams, limited = false) else Scope(own, limited = true)
        }
    }
}
