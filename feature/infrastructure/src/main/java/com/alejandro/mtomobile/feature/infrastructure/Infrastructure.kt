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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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

/**
 * Trae los siete maestros y los guarda. Solo con `config-read`. Los maestros se piden a la vez y cada uno
 * página a página; se guarda cuando han llegado todos, cada uno en su transacción, así que una pasada que se
 * queda sin respuesta a medias deja lo de antes como estaba.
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

    /** Si hay una pasada en marcha: lo que la pantalla enseña como «actualizando». */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    suspend fun sync(): InfraSync = mutex.withLock {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return InfraSync.SIGNED_OUT
        if (!session.has(CONFIGURATION_API, "config-read")) return InfraSync.NOT_ALLOWED
        _running.value = true
        try {
            owner.claim(session.userId)
            val fetched = coroutineScope {
                InfraKind.ALL.map { kind -> async { kind to allPages(kind) } }.awaitAll().toMap()
            }
            store(fetched)
            syncStateDao.save(SyncStateEntity(RESOURCE, lastSyncedAt = clock.millis(), lastError = null))
            InfraSync.DONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when (e) {
                is ApiException.Unreachable, is ApiException.Unanswered, is ApiException.Unavailable -> InfraSync.OFFLINE
                is ApiException.SessionExpired -> InfraSync.SIGNED_OUT
                is ApiException.Forbidden -> InfraSync.NOT_ALLOWED
                else -> failed(e.message)
            }
        } catch (e: SerializationException) {
            failed(e.message)
        } finally {
            _running.value = false
        }
    }

    private suspend fun failed(reason: String?): InfraSync {
        // Solo el motivo: de cuándo es lo guardado no cambia.
        syncStateDao.saveError(RESOURCE, reason ?: "error")
        return InfraSync.FAILED
    }

    private suspend fun allPages(kind: String): List<JsonObject> {
        val rows = ArrayList<JsonObject>()
        var page = 0
        while (true) {
            val response = api.filter(kind, page, PAGE_SIZE)
            rows += response.content
            page++
            // Una página vacía también para: un total que cambió a media lectura no deja el bucle pidiendo sin fin.
            if (response.content.isEmpty() || page >= response.page.totalPages || page >= MAX_PAGES) break
        }
        return rows
    }

    private suspend fun store(fetched: Map<String, List<JsonObject>>) {
        val profiles = fetched[InfraKind.PROFILES].orEmpty().mapNotNull { infraRow(InfraKind.PROFILES, it) }
        val trackOfProfile = profiles.mapNotNull { row -> row.trackId?.let { row.id to it } }.toMap()
        val profileOfDisconnector = fetched[InfraKind.DISCONNECTORS].orEmpty()
            .mapNotNull { row -> val id = (row["id"] as? JsonPrimitive)?.longOrNull; val profile = (row["profileId"] as? JsonPrimitive)?.longOrNull; if (id != null && profile != null) id to profile else null }
            .toMap()
        for (kind in InfraKind.ALL) {
            val rows = when (kind) {
                InfraKind.PROFILES -> profiles
                InfraKind.DISCONNECTORS -> withTrackOfPole(
                    fetched[kind].orEmpty().mapNotNull { infraRow(kind, it) }, { profileOfDisconnector[it.id] }, trackOfProfile,
                )
                else -> fetched[kind].orEmpty().mapNotNull { infraRow(kind, it) }
            }
            dao.replace(kind, rows)
        }
        dao.replaceTrackStations(trackStations(fetched[InfraKind.TRACKS].orEmpty()))
    }

    companion object {
        const val RESOURCE = "infrastructure"
        const val CONFIGURATION_API = "mto-configuration-api"
        const val PAGE_SIZE = 500
        /** Un tope a lo que se pide de un maestro: 100.000 filas. Por encima, la consulta sin cobertura no es para un móvil. */
        const val MAX_PAGES = 200
    }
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
