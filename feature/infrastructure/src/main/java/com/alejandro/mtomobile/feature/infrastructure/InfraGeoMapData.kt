package com.alejandro.mtomobile.feature.infrastructure

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.common.coroutines.Dispatcher
import com.alejandro.mtomobile.core.common.coroutines.MtoDispatcher
import com.alejandro.mtomobile.core.database.GeoMapDao
import com.alejandro.mtomobile.core.database.GeoMapEntity
import com.alejandro.mtomobile.core.database.GeoMapProgressEntity
import com.alejandro.mtomobile.core.database.InfraSummary
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.core.network.ApiException
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.File
import java.io.IOException
import java.time.Clock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/* El mapa cartográfico: de dónde viene (los dos servicios, por el gateway), dónde se guarda y el estado de su pantalla. */

interface GeoMapApi {
    /** Los postes con coordenadas de la selección, vía a vía. Sin paquete ni vías, toda la obra. */
    @GET("api/configuration/tracks/map")
    suspend fun map(@Query("executionPackageId") packageId: Long?, @Query("trackId") trackIds: List<Long>): JsonObject

    /** El mapa de producción de una vía: cómo está cada poste y cada vano. */
    @GET("api/production/tracks/{trackId}/map")
    suspend fun progress(@Path("trackId") trackId: Long): JsonObject

    /** El mapa de mantenimiento de la selección: cómo va la revisión de cada poste y sus defectos. Sin fechas, este año. */
    @GET("api/maintenance/reports/map")
    suspend fun maintenance(@Query("executionPackageId") packageId: Long?, @Query("trackId") trackIds: List<Long>): JsonObject
}

/** Las teselas del fondo, del entorno (`mto.mapTilesUrl` y `mto.mapTilesAttribution`). Sin URL, fondo liso. */
data class GeoMapConfig(val tilesUrl: String = "", val tilesAttribution: String = "") {
    /** La plantilla, si vale. */
    val template: String? get() = tileTemplate(tilesUrl)
}

/** Qué se mira: un paquete (o toda la obra) y unas vías (o todas). */
data class GeoSelection(val packageId: Long? = null, val trackIds: Set<Long> = emptySet()) {
    val key: String get() = "p:${packageId ?: ""}|t:${trackIds.sorted().joinToString(",")}"
}

/** Por qué no ha llegado el mapa. Lo dice la pantalla, en su sitio. */
data class GeoMapFailure(val kind: Kind, val detail: String? = null, val reference: String? = null) {
    enum class Kind { UNREACHABLE, UNANSWERED, UNAVAILABLE, FORBIDDEN, SIGNED_OUT, OTHER }
}

/** El mapa guardado de una selección y de cuándo es. */
data class GeoMapStored(val map: GeoMapDto, val fetchedAt: Long)

@Singleton
class GeoMapRepository @Inject constructor(
    private val api: GeoMapApi,
    private val dao: GeoMapDao,
    private val owner: LocalDataOwner,
    private val sessions: SessionManager,
    private val clock: Clock,
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    /** Quien puede ver el avance: sin `production-read`, colorear por avance no existe. */
    val progressAllowed: Flow<Boolean> = sessions.state.map {
        (it as? SessionState.SignedIn)?.session?.has(PRODUCTION_API, "production-read") == true
    }

    /** Quien puede ver el mantenimiento: sin `maintenance-read`, colorear por mantenimiento no existe. */
    val maintenanceAllowed: Flow<Boolean> = sessions.state.map {
        (it as? SessionState.SignedIn)?.session?.has(MAINTENANCE_API, "maintenance-read") == true
    }

    fun maintenanceAllowedNow(): Boolean = (sessions.state.value as? SessionState.SignedIn)?.session?.has(MAINTENANCE_API, "maintenance-read") == true

    /** El mapa de mantenimiento guardado de una selección: en la misma tabla que el cartográfico, con su propia clave. */
    fun maintenance(selection: GeoSelection): Flow<MaintenanceMapDto?> = dao.map(maintenanceKey(selection)).map { row ->
        row?.let { stored -> runCatching { json.decodeFromString<MaintenanceMapDto>(stored.json) }.getOrNull() }
    }

    /** Pide el mapa de mantenimiento de la selección y lo guarda. `null` si ha ido bien. */
    suspend fun refreshMaintenance(selection: GeoSelection): GeoMapFailure? = guarded {
        val body = api.maintenance(selection.packageId, selection.trackIds.sorted())
        dao.saveMap(GeoMapEntity(maintenanceKey(selection), body.toString(), clock.millis()))
    }

    private fun maintenanceKey(selection: GeoSelection) = "maintenance|${selection.key}"

    fun map(selection: GeoSelection): Flow<GeoMapStored?> = dao.map(selection.key).map { row ->
        row?.let { stored -> runCatching { json.decodeFromString<GeoMapDto>(stored.json) }.getOrNull()?.let { GeoMapStored(it, stored.fetchedAt) } }
    }

    fun progress(trackIds: List<Long>): Flow<Map<Long, ProductionMapDto>> =
        if (trackIds.isEmpty()) flowOf(emptyMap()) else dao.progress(trackIds).map { rows ->
            rows.mapNotNull { row -> runCatching { json.decodeFromString<ProductionMapDto>(row.json) }.getOrNull()?.let { row.trackId to it } }.toMap()
        }

    suspend fun storedOnce(selection: GeoSelection): GeoMapStored? = map(selection).first()

    fun progressAllowedNow(): Boolean = (sessions.state.value as? SessionState.SignedIn)?.session?.has(PRODUCTION_API, "production-read") == true

    /** Pide el mapa de la selección y lo guarda. `null` si ha ido bien. */
    suspend fun refresh(selection: GeoSelection): GeoMapFailure? = guarded {
        val body = api.map(selection.packageId, selection.trackIds.sorted())
        dao.saveMap(GeoMapEntity(selection.key, body.toString(), clock.millis()))
    }

    /**
     * Pide el mapa de producción de cada vía, [PARALLEL] a la vez como mucho, y guarda los que llegan. Devuelve las
     * que han fallado: una que falla no deja sin avance a las demás.
     */
    suspend fun refreshProgress(trackIds: List<Long>): Set<Long> = coroutineScope {
        val turn = Semaphore(PARALLEL)
        val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        trackIds.distinct().forEach { trackId ->
            launch {
                val failure = turn.withPermit {
                    guarded {
                        val body = api.progress(trackId)
                        dao.saveProgress(GeoMapProgressEntity(trackId, body.toString(), clock.millis()))
                    }
                }
                if (failure != null) failed += trackId
            }
        }
        failed
    }

    private suspend fun guarded(work: suspend () -> Unit): GeoMapFailure? {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return GeoMapFailure(GeoMapFailure.Kind.SIGNED_OUT)
        return try {
            owner.claim(session.userId)
            work()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when (e) {
                is ApiException.Unreachable -> GeoMapFailure(GeoMapFailure.Kind.UNREACHABLE, reference = e.reference)
                is ApiException.Unanswered -> GeoMapFailure(GeoMapFailure.Kind.UNANSWERED, reference = e.reference)
                is ApiException.SessionExpired -> GeoMapFailure(GeoMapFailure.Kind.SIGNED_OUT)
                is ApiException.Unavailable -> GeoMapFailure(GeoMapFailure.Kind.UNAVAILABLE, e.problem.detail, e.problem.reference)
                // El 403 del servicio se dice como cualquier otro error: con lo que dice y su referencia.
                is ApiException.Forbidden -> GeoMapFailure(GeoMapFailure.Kind.FORBIDDEN, e.problem.detail, e.problem.reference)
                is ApiException.Http -> GeoMapFailure(GeoMapFailure.Kind.OTHER, e.problem.detail ?: "HTTP ${e.problem.status}", e.problem.reference)
            }
        } catch (e: SerializationException) {
            GeoMapFailure(GeoMapFailure.Kind.OTHER, e.message)
        }
    }

    companion object {
        const val PRODUCTION_API = "mto-production-api"
        const val MAINTENANCE_API = "mto-maintenance-api"
        const val PARALLEL = 4
    }
}

/**
 * Las teselas del fondo, si el entorno las dice. Con su propio cliente HTTP, **nunca el de la API**: a ese host no
 * se le manda el token. Se guardan en la caché del dispositivo, así que lo ya visto se ve sin cobertura.
 */
@Singleton
class GeoTileLoader @Inject constructor(
    @param:ApplicationContext context: Context,
    config: GeoMapConfig,
    @param:Dispatcher(MtoDispatcher.IO) private val ioDispatcher: CoroutineDispatcher,
) {
    private val template: String? = config.template
    val attribution: String = config.tilesAttribution.trim()
    val enabled: Boolean get() = template != null

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cache(Cache(File(context.cacheDir, "map-tiles"), DISK_BYTES))
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
    private val memory = LruCache<GeoTile, ImageBitmap>(MEMORY_TILES)

    /** Lo guardado a propósito («Guardar fondo»): ficheros que la caché no desaloja, para verlos sin cobertura. */
    private val saved = File(context.filesDir, "map-tiles")

    fun cached(tile: GeoTile): ImageBitmap? = memory.get(tile)

    internal fun savedFile(tile: GeoTile): File = File(saved, "${tile.z}/${tile.x}/${tile.y}")

    /** La tesela, o nada si no llega: el mapa se dibuja igual sin ella. Primero lo guardado, después la red. */
    suspend fun load(tile: GeoTile): ImageBitmap? {
        if (template == null) return null
        memory.get(tile)?.let { return it }
        return withContext(ioDispatcher) {
            val bytes = savedFile(tile).takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() } ?: fetch(tile)
            try {
                bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()?.also { memory.put(tile, it) }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    /**
     * Guarda esas teselas en el dispositivo, [PARALLEL_SAVES] a la vez, y dice por dónde va. Devuelve cuántas quedan
     * guardadas (las que ya lo estaban cuentan). Lo guardado de más se va por lo más viejo ([MAX_SAVED]).
     */
    suspend fun save(tiles: List<GeoTile>, onProgress: (Int) -> Unit = {}): Int = withContext(ioDispatcher) {
        if (template == null) return@withContext 0
        val turn = Semaphore(PARALLEL_SAVES)
        val done = java.util.concurrent.atomic.AtomicInteger()
        val kept = java.util.concurrent.atomic.AtomicInteger()
        coroutineScope {
            tiles.forEach { tile ->
                launch {
                    turn.withPermit {
                        val file = savedFile(tile)
                        val there = file.isFile || fetch(tile)?.let { bytes ->
                            runCatching {
                                file.parentFile?.mkdirs()
                                // Entera o nada: una tesela a medias no se pintaría nunca.
                                val part = File(file.path + ".part")
                                part.writeBytes(bytes)
                                part.renameTo(file)
                            }.getOrDefault(false)
                        } == true
                        if (there) kept.incrementAndGet()
                        onProgress(done.incrementAndGet())
                    }
                }
            }
        }
        trim()
        kept.get()
    }

    /** Los bytes de una tesela: de la red y, si no llega, lo que quede de ella en la caché aunque haya caducado. */
    private fun fetch(tile: GeoTile): ByteArray? {
        val request = Request.Builder().url(template?.let(tile::url) ?: return null).header("User-Agent", USER_AGENT).build()
        fun bytes(request: Request): ByteArray? = try {
            client.newCall(request).execute().use { response -> if (response.isSuccessful) response.body.bytes() else null }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return bytes(request) ?: bytes(request.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build())
    }

    private fun trim() {
        val files = saved.walkTopDown().filter { it.isFile }.toList()
        if (files.size > MAX_SAVED) files.sortedBy { it.lastModified() }.take(files.size - MAX_SAVED).forEach { it.delete() }
    }

    private companion object {
        const val DISK_BYTES = 64L * 1024 * 1024
        const val MEMORY_TILES = 96
        const val TIMEOUT_SECONDS = 15L
        const val USER_AGENT = "mto-mobile"
        const val PARALLEL_SAVES = 2
        const val MAX_SAVED = 6000
    }
}

/** Dónde está el teléfono. Solo se pregunta mientras alguien mira; no sale del dispositivo. */
interface GeoLocator {
    fun positions(): Flow<GeoPoint>
}

/**
 * La ubicación del sistema (`LocationManager`, sin servicios de terceros): el GPS y la red, lo que esté encendido.
 * Quien lo llama ya tiene el permiso; sin él, o sin ningún proveedor, no da nada.
 */
@Singleton
class AndroidGeoLocator @Inject constructor(@param:ApplicationContext private val context: Context) : GeoLocator {
    @SuppressLint("MissingPermission")
    override fun positions(): Flow<GeoPoint> = callbackFlow {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(GeoPoint(location.latitude, location.longitude))
            }
            @Deprecated("Lo pide el sistema antes de Android 11") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        try {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { provider -> manager?.allProviders?.contains(provider) == true && manager.isProviderEnabled(provider) }
                .forEach { provider ->
                    manager?.getLastKnownLocation(provider)?.let { trySend(GeoPoint(it.latitude, it.longitude)) }
                    manager?.requestLocationUpdates(provider, UPDATE_MS, UPDATE_METRES, listener, Looper.getMainLooper())
                }
        } catch (_: SecurityException) {
            // Sin permiso no hay posición: el flujo se queda sin dar nada.
        }
        awaitClose { manager?.removeUpdates(listener) }
    }

    private companion object {
        const val UPDATE_MS = 2_000L
        const val UPDATE_METRES = 2f
    }
}

@Module
@InstallIn(SingletonComponent::class)
object GeoMapModule {
    @Provides
    @Singleton
    fun geoMapApi(retrofit: Retrofit): GeoMapApi = retrofit.create(GeoMapApi::class.java)

    @Provides
    fun geoLocator(locator: AndroidGeoLocator): GeoLocator = locator
}

// ---- la pantalla

@Serializable data class InfraMapRoute(val packageId: Long? = null)

data class GeoMapUiState(
    val loading: Boolean = true,
    val allowed: Boolean = false,
    /** Con `production-read`: se puede colorear por avance. */
    val progressAllowed: Boolean = false,
    /** Con `maintenance-read`: se puede colorear por cómo va la revisión. */
    val maintenanceAllowed: Boolean = false,
    val packages: List<InfraSummary> = emptyList(),
    /** Las vías que se ofrecen: con un paquete elegido, las suyas. */
    val trackOptions: List<InfraSummary> = emptyList(),
    val selection: GeoSelection = GeoSelection(),
    val colorBy: GeoColorBy = GeoColorBy.TRACK,
    val showAccessPoints: Boolean = true,
    val refreshing: Boolean = false,
    val failure: GeoMapFailure? = null,
    /** De cuándo es lo que se ve. */
    val fetchedAt: Long? = null,
    /** Lo que se dibuja; `null` mientras no ha llegado nunca nada de esta selección. */
    val model: GeoMapModel? = null,
    /** Se ha pedido «Mi posición»; [position], dónde está el teléfono cuando ya se sabe. */
    val locating: Boolean = false,
    val position: GeoPoint? = null,
    /** Se pidió la posición y la persona no dio el permiso. */
    val locationDenied: Boolean = false,
    /** Cómo está cada paquete en el dispositivo: la ficha de un poste necesita el suyo. */
    val downloads: Map<Long, PackageDownload> = emptyMap(),
    /** Por dónde va «Guardar fondo», o cómo acabó. */
    val tileSave: GeoTileSave? = null,
)

/** Guardar el fondo de lo que se ve: cuántas teselas van de cuántas y, al acabar, cuántas han quedado guardadas. */
data class GeoTileSave(val done: Int, val total: Int, val kept: Int? = null) {
    val running: Boolean get() = kept == null
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class GeoMapViewModel @Inject constructor(
    private val repository: GeoMapRepository,
    private val infrastructure: InfrastructureRepository,
    val tiles: GeoTileLoader,
    private val locator: GeoLocator,
    savedStateHandle: SavedStateHandle,
    @param:Dispatcher(MtoDispatcher.DEFAULT) defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private data class Controls(val selection: GeoSelection, val colorBy: GeoColorBy = GeoColorBy.TRACK, val showAccessPoints: Boolean = true)
    private data class Fetch(
        val refreshing: Boolean = false, val failure: GeoMapFailure? = null, val pending: Set<Long> = emptySet(), val failed: Set<Long> = emptySet(),
        val maintenanceFailed: Boolean = false,
    )

    private val controls = MutableStateFlow(Controls(GeoSelection(packageId = savedStateHandle.get<Long>(PACKAGE_ID))))
    private val fetch = MutableStateFlow(Fetch())
    private var mapJob: Job? = null
    private var progressJob: Job? = null

    private val stored: Flow<GeoMapStored?> = controls.map { it.selection }.distinctUntilChanged().flatMapLatest(repository::map)

    /** Lo guardado del avance de las vías que tienen algún poste situado. */
    private val progress: Flow<Map<Long, ProductionMapDto>> = stored.map { it?.map.locatedTrackIds() }.distinctUntilChanged().flatMapLatest(repository::progress)

    private val maintenance: Flow<MaintenanceMapDto?> = controls.map { it.selection }.distinctUntilChanged().flatMapLatest(repository::maintenance)

    private val model: Flow<Pair<GeoMapStored?, GeoMapModel?>> =
        combine(stored, controls.map { it.colorBy }.distinctUntilChanged(), progress, maintenance, fetch) { stored, colorBy, progress, maintenance, fetch ->
            stored to stored?.let {
                buildGeoMap(
                    it.map, colorBy,
                    progress = if (colorBy == GeoColorBy.PROGRESS) progressStates(it.map, progress, fetch) else emptyMap(),
                    // Lo guardado vale; sin nada guardado, cargando mientras se pide y fallo si falló.
                    maintenance = when {
                        colorBy != GeoColorBy.MAINTENANCE -> null
                        maintenance != null -> GeoMaintenance(GeoProgressStatus.READY, maintenance)
                        fetch.maintenanceFailed -> GeoMaintenance(GeoProgressStatus.ERROR)
                        else -> GeoMaintenance(GeoProgressStatus.LOADING)
                    },
                )
            }
        }.flowOn(defaultDispatcher)

    private data class Device(val locating: Boolean = false, val denied: Boolean = false, val tileSave: GeoTileSave? = null)

    private val device = MutableStateFlow(Device())
    private var saveJob: Job? = null

    /** La posición solo se pregunta mientras se ha pedido y alguien mira la pantalla. */
    private val position: Flow<GeoPoint?> = device.map { it.locating }.distinctUntilChanged()
        .flatMapLatest { locating -> if (locating) locator.positions().map<GeoPoint, GeoPoint?> { it }.onStart { emit(null) } else flowOf(null) }

    private val map: Flow<GeoMapUiState> = combine(
        combine(infrastructure.allowed, repository.progressAllowed, repository.maintenanceAllowed, ::Triple),
        combine(infrastructure.byKind(InfraKind.PACKAGES), infrastructure.byKind(InfraKind.TRACKS), ::Pair),
        controls, fetch, model,
    ) { (allowed, progressAllowed, maintenanceAllowed), (packages, tracks), controls, fetch, (stored, model) ->
        GeoMapUiState(
            loading = false, allowed = allowed, progressAllowed = progressAllowed, maintenanceAllowed = maintenanceAllowed, packages = packages,
            trackOptions = tracks.filter { controls.selection.packageId == null || it.packageId == controls.selection.packageId },
            selection = controls.selection,
            // Sin su permiso, «por avance» y «por mantenimiento» no hacen nada.
            colorBy = when (controls.colorBy) {
                GeoColorBy.PROGRESS -> if (progressAllowed) GeoColorBy.PROGRESS else GeoColorBy.TRACK
                GeoColorBy.MAINTENANCE -> if (maintenanceAllowed) GeoColorBy.MAINTENANCE else GeoColorBy.TRACK
                GeoColorBy.TRACK -> GeoColorBy.TRACK
            },
            showAccessPoints = controls.showAccessPoints, refreshing = fetch.refreshing, failure = fetch.failure,
            fetchedAt = stored?.fetchedAt, model = model,
        )
    }

    val uiState: StateFlow<GeoMapUiState> = combine(map, device, position, infrastructure.downloads) { map, device, position, downloads ->
        map.copy(locating = device.locating, position = position, locationDenied = device.denied, downloads = downloads, tileSave = device.tileSave)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GeoMapUiState())

    /** «Mi posición», ya con el permiso dado. */
    fun onLocate() = device.update { it.copy(locating = true, denied = false) }

    fun onLocationDenied() = device.update { it.copy(locating = false, denied = true) }

    /** La ficha de un poste lee del dispositivo: se descarga su paquete, en el ámbito de la aplicación. */
    fun onDownload(packageId: Long) = infrastructure.download(packageId)

    /** Guarda en el dispositivo el fondo de lo que se ve, para verlo sin cobertura. Una a la vez. */
    fun onSaveArea(area: List<GeoTile>) {
        if (area.isEmpty() || saveJob?.isActive == true) return
        device.update { it.copy(tileSave = GeoTileSave(0, area.size)) }
        saveJob = viewModelScope.launch {
            val kept = tiles.save(area) { done -> device.update { it.copy(tileSave = GeoTileSave(done, area.size)) } }
            device.update { it.copy(tileSave = GeoTileSave(area.size, area.size, kept)) }
        }
    }

    init {
        onRefresh()
    }

    /** Otro paquete olvida las vías. */
    fun onPackage(packageId: Long?) {
        if (packageId == controls.value.selection.packageId) return
        controls.update { it.copy(selection = GeoSelection(packageId)) }
        onRefresh()
    }

    fun onTracks(trackIds: Set<Long>) {
        if (trackIds == controls.value.selection.trackIds) return
        controls.update { it.copy(selection = it.selection.copy(trackIds = trackIds)) }
        onRefresh()
    }

    fun onColorBy(colorBy: GeoColorBy) {
        if (colorBy == controls.value.colorBy) return
        controls.update { it.copy(colorBy = colorBy) }
        refreshColouring()
    }

    /** Lo que el color elegido necesita además del mapa: el avance de cada vía, o el mapa de mantenimiento. */
    private fun refreshColouring() = when (controls.value.colorBy) {
        GeoColorBy.PROGRESS -> refreshProgress()
        GeoColorBy.MAINTENANCE -> refreshMaintenance()
        GeoColorBy.TRACK -> Unit
    }

    private fun refreshMaintenance() {
        progressJob?.cancel()
        val selection = controls.value.selection
        progressJob = viewModelScope.launch {
            if (!repository.maintenanceAllowedNow()) return@launch
            fetch.update { it.copy(maintenanceFailed = false) }
            // El que falla lo dice cada vía en su fila, sin aviso aparte; lo guardado se sigue viendo.
            val failure = repository.refreshMaintenance(selection)
            fetch.update { it.copy(maintenanceFailed = failure != null) }
        }
    }

    fun onAccessPoints(shown: Boolean) = controls.update { it.copy(showAccessPoints = shown) }

    /** Vuelve a pedir el mapa de la selección (y, por avance, el de sus vías). Sin sondeo: solo cuando se pide. */
    fun onRefresh() {
        val selection = controls.value.selection
        mapJob?.cancel()
        progressJob?.cancel()
        fetch.value = Fetch(refreshing = true)
        mapJob = viewModelScope.launch {
            val failure = repository.refresh(selection)
            fetch.update { it.copy(refreshing = false, failure = failure) }
            refreshColouring()
        }
    }

    private fun refreshProgress() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            if (!repository.progressAllowedNow()) return@launch
            val trackIds = repository.storedOnce(controls.value.selection)?.map.locatedTrackIds()
            if (trackIds.isEmpty()) return@launch
            fetch.update { it.copy(pending = trackIds.toSet(), failed = emptySet()) }
            val failed = repository.refreshProgress(trackIds)
            fetch.update { it.copy(pending = emptySet(), failed = failed) }
        }
    }

    /** Cómo va el avance de cada vía: lo guardado vale; sin nada guardado, cargando mientras se pide y fallo si falló. */
    private fun progressStates(map: GeoMapDto, stored: Map<Long, ProductionMapDto>, fetch: Fetch): Map<Long, GeoProgress> =
        map.locatedTrackIds().associateWith { trackId ->
            val own = stored[trackId]
            when {
                own != null -> GeoProgress(GeoProgressStatus.READY, own)
                trackId in fetch.failed -> GeoProgress(GeoProgressStatus.ERROR)
                else -> GeoProgress(GeoProgressStatus.LOADING)
            }
        }

    private companion object {
        const val PACKAGE_ID = "packageId"
    }
}

/** Las vías con algún poste situado: las únicas de las que se pide el avance. */
internal fun GeoMapDto?.locatedTrackIds(): List<Long> =
    this?.tracks.orEmpty().filter { track -> track.poles.any { it.latitude != null && it.longitude != null } }.map { it.id }
