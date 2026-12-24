package com.alejandro.mtomobile.feature.infrastructure

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.common.coroutines.Dispatcher
import com.alejandro.mtomobile.core.common.coroutines.MtoDispatcher
import com.alejandro.mtomobile.core.database.InfraDao
import com.alejandro.mtomobile.core.database.InfraItemEntity
import com.alejandro.mtomobile.core.database.InfraSummary
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.core.database.SyncStateDao
import com.alejandro.mtomobile.core.database.SyncStateEntity
import com.alejandro.mtomobile.core.network.ApiException
import com.alejandro.mtomobile.core.network.PageDto
import dagger.Module
import dagger.Provides
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/* La infraestructura para consultar: los maestros de mto-configuration, traídos enteros y guardados en el dispositivo. */

interface InfrastructureApi {
    /** Una página de un maestro. Sin orden pedido ordena el servicio: los perfiles, en el orden físico de su vía. */
    @POST("api/configuration/{resource}/filter")
    suspend fun filter(
        @Path("resource") resource: String,
        @Query("page") page: Int,
        @Query("size") size: Int,
        @Body filter: JsonObject = JsonObject(emptyMap()),
    ): PageDto<JsonObject>
}

enum class InfraSync { DONE, OFFLINE, SIGNED_OUT, NOT_ALLOWED, FAILED }

/** Por dónde va la descarga de un paquete: filas traídas de las que el servicio dice que hay (cuando ya lo ha dicho). */
data class InfraProgress(val packageId: Long, val loaded: Int, val total: Int)

/**
 * Trae la infraestructura y la guarda. Solo con `config-read`. Va en dos partes, porque la obra entera no cabe
 * en una espera:
 *
 * - **Lo de siempre** ([sync]): paquetes, estaciones y vías. Son pocos, se piden a la vez y se guardan en cuanto
 *   llegan: con ellos ya se puede navegar.
 * - **Lo de cada paquete** ([download]): sus perfiles, seccionadores, aisladores y accesos, filtrados en el
 *   servicio por `executionPackageId`. Solo los paquetes que la persona pide; [sync] vuelve a traer los que ya
 *   tiene. Cada página se guarda según llega; un paquete solo cuenta como descargado cuando ha llegado entero.
 *
 * Una pasada a la vez ([Mutex]); lo que espera su turno está en [waiting].
 */
@Singleton
class InfrastructureSynchronizer @Inject constructor(
    private val api: InfrastructureApi,
    private val dao: InfraDao,
    private val syncStateDao: SyncStateDao,
    private val owner: LocalDataOwner,
    private val sessions: SessionManager,
    private val clock: Clock,
) {
    private val mutex = Mutex()
    private val _running = MutableStateFlow(false)
    private val _progress = MutableStateFlow<InfraProgress?>(null)
    private val _waiting = MutableStateFlow<Set<Long>>(emptySet())

    /** Si se está trayendo lo de siempre: lo que la pantalla enseña como «actualizando». */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** El paquete que se está descargando ahora y por dónde va. */
    val progress: StateFlow<InfraProgress?> = _progress.asStateFlow()

    /** Los paquetes pedidos que aún esperan o se están descargando. */
    val waiting: StateFlow<Set<Long>> = _waiting.asStateFlow()

    /** Lo de siempre y, detrás, los paquetes que ya estaban descargados. */
    suspend fun sync(): InfraSync = mutex.withLock {
        val base = guarded(RESOURCE) {
            _running.value = true
            try {
                val fetched = coroutineScope { BASE_KINDS.map { kind -> async { kind to allPages(kind, null) { } } }.awaitAll().toMap() }
                BASE_KINDS.forEach { kind -> dao.replace(kind, fetched[kind].orEmpty().mapNotNull { infraRow(kind, it) }) }
                dao.replaceTrackStations(trackStations(fetched[InfraKind.TRACKS].orEmpty()))
            } finally {
                _running.value = false
            }
        }
        if (base != InfraSync.DONE) return base
        val downloaded = downloadedPackages()
        // Lo de un paquete que ya no está descargado, o lo de cuando se bajaba todo, no se queda a medias de fecha.
        dao.deleteOutside(PACKAGE_KINDS, downloaded)
        for (packageId in downloaded) {
            val result = fetchPackage(packageId)
            // Sin respuesta, los demás tampoco van a llegar: lo guardado sigue valiendo.
            if (result == InfraSync.OFFLINE || result == InfraSync.SIGNED_OUT) return result
        }
        InfraSync.DONE
    }

    /** Descarga (o vuelve a traer) lo de un paquete. */
    suspend fun download(packageId: Long): InfraSync {
        _waiting.value += packageId
        try {
            return mutex.withLock { fetchPackage(packageId) }
        } finally {
            _waiting.value -= packageId
        }
    }

    /** Quita del dispositivo lo de un paquete. Sus vías y estaciones se siguen viendo. */
    suspend fun remove(packageId: Long) = mutex.withLock {
        dao.removePackage(packageId, PACKAGE_KINDS)
        syncStateDao.delete(packageResource(packageId))
    }

    /**
     * Lo de un paquete, página a página y **guardando cada página según llega**: se ve crecer, y en memoria no hay
     * más que las páginas en vuelo (un paquete son miles de perfiles con sus ménsulas). Primero los perfiles, que
     * dicen la vía de cada poste; después lo demás, a la vez. Al terminar bien, lo que el servicio ya no dio se va.
     */
    private suspend fun fetchPackage(packageId: Long): InfraSync = guarded(packageResource(packageId)) {
        val filter = JsonObject(mapOf("executionPackageId" to JsonPrimitive(packageId)))
        val loaded = AtomicInteger()
        val totals = ConcurrentHashMap<String, Int>()
        val seen = PACKAGE_KINDS.associateWith { ConcurrentHashMap.newKeySet<Long>() }
        val trackOfProfile = ConcurrentHashMap<Long, Long>()
        _progress.value = InfraProgress(packageId, 0, 0)

        suspend fun bring(kind: String) = pages(kind, filter) { content, total ->
            var rows = content.mapNotNull { infraRow(kind, it) }
            if (kind == InfraKind.PROFILES) rows.forEach { row -> row.trackId?.let { trackOfProfile[row.id] = it } }
            if (kind == InfraKind.DISCONNECTORS) {
                // Un seccionador en un poste es de la vía de su poste.
                val poleOf = content.mapNotNull { row ->
                    val id = (row["id"] as? JsonPrimitive)?.longOrNull
                    val pole = (row["profileId"] as? JsonPrimitive)?.longOrNull
                    if (id != null && pole != null) id to pole else null
                }.toMap()
                rows = withTrackOfPole(rows, { poleOf[it.id] }, trackOfProfile)
            }
            // Todas a nombre del paquete: un perfil no dice el suyo, y es por el que se guarda y se quita.
            dao.upsert(rows.map { it.copy(packageId = packageId) })
            seen.getValue(kind) += rows.map { it.id }
            totals[kind] = total
            _progress.value = InfraProgress(packageId, loaded.addAndGet(content.size), totals.values.sum())
        }

        try {
            bring(InfraKind.PROFILES)
            coroutineScope { PACKAGE_KINDS.filter { it != InfraKind.PROFILES }.map { kind -> async { bring(kind) } }.awaitAll() }
            PACKAGE_KINDS.forEach { kind -> dao.dropUnseen(packageId, kind, seen.getValue(kind)) }
        } finally {
            _progress.value = null
        }
    }

    /**
     * Todas las páginas de un maestro. La primera dice cuántas hay; las demás se piden de [PARALLEL_PAGES] en
     * [PARALLEL_PAGES], que una detrás de otra son segundos por página.
     */
    private suspend fun pages(kind: String, filter: JsonObject, onPage: suspend (List<JsonObject>, Int) -> Unit) {
        val size = if (kind == InfraKind.PROFILES) PROFILE_PAGE_SIZE else PAGE_SIZE
        val first = api.filter(kind, 0, size, filter)
        val total = first.page.totalElements.toInt()
        onPage(first.content, total)
        val last = first.page.totalPages.coerceAtMost(MAX_PAGES)
        if (last <= 1) return
        val gate = Semaphore(PARALLEL_PAGES)
        coroutineScope {
            (1 until last).map { page -> async { gate.withPermit { onPage(api.filter(kind, page, size, filter).content, total) } } }.awaitAll()
        }
    }

    /** Lo común de una pasada: quién puede, de quién son los datos, y qué se apunta cuando sale bien o mal. */
    private suspend fun guarded(resource: String, work: suspend () -> Unit): InfraSync {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return InfraSync.SIGNED_OUT
        if (!session.has(CONFIGURATION_API, "config-read")) return InfraSync.NOT_ALLOWED
        return try {
            owner.claim(session.userId)
            work()
            syncStateDao.save(SyncStateEntity(resource, lastSyncedAt = clock.millis(), lastError = null))
            InfraSync.DONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when (e) {
                is ApiException.Unreachable, is ApiException.Unanswered, is ApiException.Unavailable -> {
                    // Que no ha llegado se dice (la pantalla no se queda esperando en silencio); de cuándo es lo guardado no cambia.
                    syncStateDao.saveError(resource, NO_ANSWER)
                    InfraSync.OFFLINE
                }
                is ApiException.SessionExpired -> InfraSync.SIGNED_OUT
                is ApiException.Forbidden -> InfraSync.NOT_ALLOWED
                else -> failed(resource, e.message)
            }
        } catch (e: SerializationException) {
            failed(resource, e.message)
        }
    }

    private suspend fun failed(resource: String, reason: String?): InfraSync {
        syncStateDao.saveError(resource, reason ?: "error")
        return InfraSync.FAILED
    }

    private suspend fun downloadedPackages(): List<Long> = syncStateDao.statesStartingWithOnce(PACKAGE_PREFIX)
        .filter { it.lastSyncedAt != null }.mapNotNull { it.resource.removePrefix(PACKAGE_PREFIX).toLongOrNull() }.sorted()

    private suspend fun allPages(kind: String, filter: JsonObject?, onPage: (PageDto<JsonObject>) -> Unit): List<JsonObject> {
        val rows = ArrayList<JsonObject>()
        var page = 0
        // Los perfiles pesan (cada uno con sus ménsulas): páginas más cortas, que el servicio contesta a tiempo.
        val size = if (kind == InfraKind.PROFILES) PROFILE_PAGE_SIZE else PAGE_SIZE
        while (true) {
            val response = api.filter(kind, page, size, filter ?: JsonObject(emptyMap()))
            rows += response.content
            onPage(response)
            page++
            // Una página vacía también para: un total que cambió a media lectura no deja el bucle pidiendo sin fin.
            if (response.content.isEmpty() || page >= response.page.totalPages || page >= MAX_PAGES) break
        }
        return rows
    }

    companion object {
        const val RESOURCE = "infrastructure"
        const val PACKAGE_PREFIX = "infrastructure:package:"
        const val CONFIGURATION_API = "mto-configuration-api"
        /** Lo que dice el estado cuando el servicio no contestó: la pantalla lo traduce. */
        const val NO_ANSWER = "NO_ANSWER"
        const val PAGE_SIZE = 500
        const val PROFILE_PAGE_SIZE = 100
        const val PARALLEL_PAGES = 4
        /** Un tope a lo que se pide de un maestro. */
        const val MAX_PAGES = 1000
        /** Lo de siempre, y lo que se trae paquete a paquete. */
        val BASE_KINDS = listOf(InfraKind.PACKAGES, InfraKind.STATIONS, InfraKind.TRACKS)
        val PACKAGE_KINDS = listOf(InfraKind.PROFILES, InfraKind.DISCONNECTORS, InfraKind.INSULATORS, InfraKind.ACCESS_POINTS)

        fun packageResource(packageId: Long) = PACKAGE_PREFIX + packageId
    }
}

/** Cómo está un paquete en el dispositivo. */
data class PackageDownload(
    /** Cuándo se trajo entero por última vez; `null`, no está descargado. */
    val syncedAt: Long? = null,
    val error: String? = null,
    /** Pedido y aún sin terminar (esperando su turno o bajando). */
    val busy: Boolean = false,
    val progress: InfraProgress? = null,
) {
    val downloaded: Boolean get() = syncedAt != null
}

/** De cuándo es lo que hay en el dispositivo, y si se está trayendo ahora. */
data class InfraFreshness(val syncedAt: Long? = null, val error: String? = null, val running: Boolean = false)

@Singleton
class InfrastructureRepository @Inject constructor(
    private val dao: InfraDao,
    private val syncStateDao: SyncStateDao,
    private val synchronizer: InfrastructureSynchronizer,
    sessions: SessionManager,
    @param:ApplicationScope private val scope: CoroutineScope,
    @param:Dispatcher(MtoDispatcher.DEFAULT) private val defaultDispatcher: CoroutineDispatcher,
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    val allowed: Flow<Boolean> = sessions.state.map {
        (it as? SessionState.SignedIn)?.session?.has(InfrastructureSynchronizer.CONFIGURATION_API, "config-read") == true
    }

    val running: StateFlow<Boolean> = synchronizer.running
    val syncState: Flow<SyncStateEntity?> = syncStateDao.state(InfrastructureSynchronizer.RESOURCE)

    fun refresh() {
        scope.launch { synchronizer.sync() }
    }

    /** Descarga lo de un paquete. En el ámbito de la aplicación: salir de la pantalla no la corta. */
    fun download(packageId: Long) {
        scope.launch { synchronizer.download(packageId) }
    }

    fun remove(packageId: Long) {
        scope.launch { synchronizer.remove(packageId) }
    }

    /** Cómo está cada paquete en el dispositivo: descargado y de cuándo, bajando y por dónde va, o con su fallo. */
    val downloads: Flow<Map<Long, PackageDownload>> = combine(
        syncStateDao.statesStartingWith(InfrastructureSynchronizer.PACKAGE_PREFIX), synchronizer.waiting, synchronizer.progress,
    ) { states, waiting, progress ->
        val stored = states.mapNotNull { state -> state.resource.removePrefix(InfrastructureSynchronizer.PACKAGE_PREFIX).toLongOrNull()?.let { it to state } }.toMap()
        (stored.keys + waiting).associateWith { id ->
            PackageDownload(stored[id]?.lastSyncedAt, stored[id]?.lastError, id in waiting || progress?.packageId == id, progress?.takeIf { it.packageId == id })
        }
    }

    /** Cómo está un paquete; sin paquete (una vía que no dice el suyo), como no descargado. */
    fun downloadOf(packageId: Long?): Flow<PackageDownload> = downloads.map { it[packageId] ?: PackageDownload() }

    fun byKind(kind: String): Flow<List<InfraSummary>> = dao.byKind(kind)
    fun ofPackage(kind: String, packageId: Long): Flow<List<InfraSummary>> = dao.ofPackage(kind, packageId)
    fun ofTrack(kind: String, trackId: Long): Flow<List<InfraSummary>> = dao.ofTrack(kind, trackId)
    fun ofStation(kind: String, stationId: Long): Flow<List<InfraSummary>> = dao.ofStation(kind, stationId)
    fun tracksOfStation(stationId: Long): Flow<List<InfraSummary>> = dao.tracksOfStation(stationId)
    fun stationsOfTrack(trackId: Long): Flow<List<InfraSummary>> = dao.stationsOfTrack(trackId)
    fun counts(): Flow<Map<String, Int>> = dao.counts().map { rows -> rows.associate { it.kind to it.total } }

    /** Lo que casa con lo escrito, sin mayúsculas ni tildes. Los comodines de SQL que escriba la persona son texto. */
    fun search(text: String): Flow<List<InfraSummary>> {
        val needle = searchable(text).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return dao.search(needle, SEARCH_LIMIT)
    }

    fun packageOf(id: Long): Flow<PackageData?> = decoded(InfraKind.PACKAGES, id)
    fun station(id: Long): Flow<StationData?> = decoded(InfraKind.STATIONS, id)
    fun track(id: Long): Flow<TrackData?> = decoded(InfraKind.TRACKS, id)
    fun profile(id: Long): Flow<ProfileData?> = decoded(InfraKind.PROFILES, id)
    fun disconnector(id: Long): Flow<DisconnectorData?> = decoded(InfraKind.DISCONNECTORS, id)
    fun insulator(id: Long): Flow<InsulatorData?> = decoded(InfraKind.INSULATORS, id)
    fun accessPoint(id: Long): Flow<AccessPointData?> = decoded(InfraKind.ACCESS_POINTS, id)

    /** Los perfiles de una vía enteros y en su orden físico, y sus aisladores: lo que dibuja el esquema. */
    fun profilesOfTrack(trackId: Long): Flow<List<ProfileData>> =
        dao.fullOfTrack(InfraKind.PROFILES, trackId).map { rows -> rows.mapNotNull { decode<ProfileData>(it) } }.flowOn(defaultDispatcher)

    fun insulatorsOfTrack(trackId: Long): Flow<List<InsulatorData>> =
        dao.fullOfTrack(InfraKind.INSULATORS, trackId).map { rows -> rows.mapNotNull { decode<InsulatorData>(it) } }.flowOn(defaultDispatcher)

    private inline fun <reified T> decoded(kind: String, id: Long): Flow<T?> = dao.item(kind, id).map { it?.let { row -> decode<T>(row) } }

    /** Una fila que no se sabe leer no rompe la pantalla: no se enseña. */
    private inline fun <reified T> decode(row: InfraItemEntity): T? = runCatching { json.decodeFromString<T>(row.json) }.getOrNull()

    private companion object {
        const val SEARCH_LIMIT = 200
    }
}

@HiltWorker
class InfrastructureSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val synchronizer: InfrastructureSynchronizer,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = if (synchronizer.sync() == InfraSync.OFFLINE) Result.retry() else Result.success()
}

/** Cuándo se trae la infraestructura: al entrar y dos veces al día con red. Cambia poco, y pesa. */
@Singleton
class InfrastructureSyncScheduler @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val onlyWithNetwork = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule() {
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<InfrastructureSyncWorker>().setConstraints(onlyWithNetwork).build())
        workManager.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<InfrastructureSyncWorker>(PERIOD_HOURS, TimeUnit.HOURS).setConstraints(onlyWithNetwork).build(),
        )
    }

    fun cancel() {
        val workManager = WorkManager.getInstance(context)
        listOf(NOW, PERIODIC).forEach(workManager::cancelUniqueWork)
    }

    private companion object {
        const val NOW = "infrastructure-sync"
        const val PERIODIC = "infrastructure-sync-periodic"
        const val PERIOD_HOURS = 12L
    }
}

@Module
@InstallIn(SingletonComponent::class)
object InfrastructureModule {
    @Provides
    @Singleton
    fun infrastructureApi(retrofit: Retrofit): InfrastructureApi = retrofit.create(InfrastructureApi::class.java)
}
