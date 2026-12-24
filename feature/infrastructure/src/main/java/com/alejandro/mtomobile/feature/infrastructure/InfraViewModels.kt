package com.alejandro.mtomobile.feature.infrastructure

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.common.coroutines.Dispatcher
import com.alejandro.mtomobile.core.common.coroutines.MtoDispatcher
import com.alejandro.mtomobile.core.database.InfraSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import javax.inject.Inject

/* Las rutas y el estado de cada pantalla de la consulta de infraestructura. Todo sale de la base del dispositivo. */

@Serializable data object InfraRoute
@Serializable data class InfraPackageRoute(val id: Long)
@Serializable data class InfraStationRoute(val id: Long)
@Serializable data class InfraTrackRoute(val id: Long)
@Serializable data class InfraProfileRoute(val id: Long)
/** Un seccionador, un aislador o un acceso a vía: [kind] es el de [InfraKind]. */
@Serializable data class InfraElementRoute(val kind: String, val id: Long)

private const val ID = "id"
private const val KIND = "kind"

/** Cómo se llama cada vía, estación y paquete: lo que los demás maestros solo guardan como id. */
data class InfraNames(val tracks: Map<Long, String> = emptyMap(), val stations: Map<Long, String> = emptyMap(), val packages: Map<Long, String> = emptyMap()) {
    fun track(id: Long?): String? = id?.let { tracks[it] ?: "#$it" }
    fun station(id: Long?): String? = id?.let { stations[it] ?: "#$it" }
    fun packageOf(id: Long?): String? = id?.let { packages[it] ?: "#$it" }
}

private fun InfrastructureRepository.names(): Flow<InfraNames> =
    combine(byKind(InfraKind.TRACKS), byKind(InfraKind.STATIONS), byKind(InfraKind.PACKAGES)) { tracks, stations, packages ->
        InfraNames(tracks.associate { it.id to it.name }, stations.associate { it.id to it.name }, packages.associate { it.id to it.name })
    }

private fun InfrastructureRepository.freshness(): Flow<InfraFreshness> =
    combine(syncState, running) { state, running -> InfraFreshness(state?.lastSyncedAt, state?.lastError, running) }

enum class InfraTab { PACKAGES, STATIONS, TRACKS }

data class InfraHomeUiState(
    val loading: Boolean = true,
    val allowed: Boolean = false,
    val freshness: InfraFreshness = InfraFreshness(),
    val query: String = "",
    val tab: InfraTab = InfraTab.TRACKS,
    val counts: Map<String, Int> = emptyMap(),
    val packages: List<InfraSummary> = emptyList(),
    val stations: List<InfraSummary> = emptyList(),
    val tracks: List<InfraSummary> = emptyList(),
    /** Lo que casa con lo buscado; `null` sin búsqueda. */
    val results: List<InfraSummary>? = null,
    val names: InfraNames = InfraNames(),
    /** Cómo está cada paquete en el dispositivo. */
    val downloads: Map<Long, PackageDownload> = emptyMap(),
) {
    val empty: Boolean get() = packages.isEmpty() && stations.isEmpty() && tracks.isEmpty()
    /** Ningún paquete descargado ni bajando: hay vías y estaciones, pero aún no sus perfiles. */
    val nothingDownloaded: Boolean get() = downloads.values.none { it.downloaded || it.busy }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class InfraHomeViewModel @Inject constructor(private val repository: InfrastructureRepository) : ViewModel() {

    private val query = MutableStateFlow("")
    private val tab = MutableStateFlow(InfraTab.TRACKS)

    /** La búsqueda espera a que se deje de escribir: no una consulta por tecla. */
    private val results: Flow<List<InfraSummary>?> = query.map(String::trim).debounce(SEARCH_PAUSE_MS).distinctUntilChanged()
        .flatMapLatest { text -> if (text.length < MIN_QUERY) flowOf(null) else repository.search(text) }

    private val lists = combine(repository.byKind(InfraKind.PACKAGES), repository.byKind(InfraKind.STATIONS), repository.byKind(InfraKind.TRACKS), ::Triple)

    val uiState: StateFlow<InfraHomeUiState> = combine(
        combine(repository.allowed, repository.freshness(), repository.counts(), ::Triple),
        combine(query, tab, ::Pair),
        lists,
        results,
        combine(repository.names(), repository.downloads, ::Pair),
    ) { (allowed, freshness, counts), (query, tab), (packages, stations, tracks), results, (names, downloads) ->
        InfraHomeUiState(false, allowed, freshness, query, tab, counts, packages, stations, tracks, results, names, downloads)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InfraHomeUiState())

    fun onQuery(text: String) {
        query.value = text
    }

    fun onTab(selected: InfraTab) {
        tab.value = selected
    }

    fun onRefresh() = repository.refresh()

    fun onDownload(packageId: Long) = repository.download(packageId)

    private companion object {
        const val SEARCH_PAUSE_MS = 250L
        const val MIN_QUERY = 2
    }
}

data class InfraPackageUiState(
    val loading: Boolean = true,
    val data: PackageData? = null,
    val stations: List<InfraSummary> = emptyList(),
    val tracks: List<InfraSummary> = emptyList(),
    val download: PackageDownload = PackageDownload(),
    /** Cuántos perfiles suyos hay en el dispositivo. */
    val profiles: Int = 0,
)

@HiltViewModel
class InfraPackageViewModel @Inject constructor(private val repository: InfrastructureRepository, savedStateHandle: SavedStateHandle) : ViewModel() {
    private val id: Long = checkNotNull(savedStateHandle[ID])
    val uiState: StateFlow<InfraPackageUiState> = combine(
        repository.packageOf(id), repository.ofPackage(InfraKind.STATIONS, id), repository.ofPackage(InfraKind.TRACKS, id),
        repository.downloadOf(id), repository.ofPackage(InfraKind.PROFILES, id),
    ) { data, stations, tracks, download, profiles -> InfraPackageUiState(false, data, stations, tracks, download, profiles.size) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InfraPackageUiState())

    fun onDownload() = repository.download(id)

    fun onRemove() = repository.remove(id)
}

data class InfraStationUiState(
    val loading: Boolean = true,
    val data: StationData? = null,
    val tracks: List<InfraSummary> = emptyList(),
    val disconnectors: List<InfraSummary> = emptyList(),
    val insulators: List<InfraSummary> = emptyList(),
    val accessPoints: List<InfraSummary> = emptyList(),
    val names: InfraNames = InfraNames(),
    val download: PackageDownload = PackageDownload(),
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class InfraStationViewModel @Inject constructor(private val repository: InfrastructureRepository, savedStateHandle: SavedStateHandle) : ViewModel() {
    private val id: Long = checkNotNull(savedStateHandle[ID])
    val uiState: StateFlow<InfraStationUiState> = combine(
        repository.station(id),
        repository.tracksOfStation(id),
        combine(
            repository.ofStation(InfraKind.DISCONNECTORS, id), repository.ofStation(InfraKind.INSULATORS, id), repository.ofStation(InfraKind.ACCESS_POINTS, id), ::Triple,
        ),
        repository.names(),
        repository.station(id).flatMapLatest { repository.downloadOf(it?.executionPackageId) },
    ) { data, tracks, (disconnectors, insulators, accessPoints), names, download ->
        InfraStationUiState(false, data, tracks, disconnectors, insulators, accessPoints, names, download)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InfraStationUiState())

    fun onDownload() {
        uiState.value.data?.executionPackageId?.let(repository::download)
    }
}

enum class TrackTab { PROFILES, DISCONNECTORS, INSULATORS, ACCESS_POINTS }

data class InfraTrackUiState(
    val loading: Boolean = true,
    val data: TrackData? = null,
    val stations: List<InfraSummary> = emptyList(),
    val profiles: List<InfraSummary> = emptyList(),
    val disconnectors: List<InfraSummary> = emptyList(),
    val insulators: List<InfraSummary> = emptyList(),
    val accessPoints: List<InfraSummary> = emptyList(),
    val schematic: TrackSchematic = TrackSchematic(emptyList(), emptyList(), emptyList()),
    val tab: TrackTab = TrackTab.PROFILES,
    val names: InfraNames = InfraNames(),
    val download: PackageDownload = PackageDownload(),
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class InfraTrackViewModel @Inject constructor(
    private val repository: InfrastructureRepository,
    savedStateHandle: SavedStateHandle,
    @param:Dispatcher(MtoDispatcher.DEFAULT) defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val id: Long = checkNotNull(savedStateHandle[ID])
    private val tab = MutableStateFlow(TrackTab.PROFILES)

    /** Las cuentas del esquema, fuera del hilo principal: una vía puede tener miles de postes. */
    private val elements = combine(
        repository.ofTrack(InfraKind.DISCONNECTORS, id), repository.ofTrack(InfraKind.INSULATORS, id), repository.ofTrack(InfraKind.ACCESS_POINTS, id),
    ) { disconnectors, insulators, accessPoints -> disconnectors + insulators + accessPoints }

    private val schematic = combine(repository.profilesOfTrack(id), repository.insulatorsOfTrack(id), elements, repository.names()) { profiles, insulators, elements, names ->
        // Por dónde cae cada estación: por lo suyo que está situado en esta vía.
        val marks = elements.mapNotNull { row ->
            val station = names.station(row.stationId) ?: return@mapNotNull null
            row.kp?.toDoubleOrNull()?.let { StationMark(station, it) }
        }
        trackSchematic(profiles, insulators, marks)
    }.flowOn(defaultDispatcher)

    val uiState: StateFlow<InfraTrackUiState> = combine(
        combine(repository.track(id), repository.stationsOfTrack(id), repository.names(), ::Triple),
        combine(
            repository.ofTrack(InfraKind.PROFILES, id), repository.ofTrack(InfraKind.DISCONNECTORS, id),
            repository.ofTrack(InfraKind.INSULATORS, id), repository.ofTrack(InfraKind.ACCESS_POINTS, id),
        ) { profiles, disconnectors, insulators, accessPoints -> listOf(profiles, disconnectors, insulators, accessPoints) },
        schematic,
        tab,
        repository.track(id).flatMapLatest { repository.downloadOf(it?.executionPackageId) },
    ) { (data, stations, names), lists, schematic, tab, download ->
        InfraTrackUiState(false, data, stations, lists[0], lists[1], lists[2], lists[3], schematic, tab, names, download)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InfraTrackUiState())

    fun onDownload() {
        uiState.value.data?.executionPackageId?.let(repository::download)
    }

    fun onTab(selected: TrackTab) {
        tab.value = selected
    }
}

data class InfraProfileUiState(
    val loading: Boolean = true,
    val data: ProfileData? = null,
    val section: ProfileSection? = null,
    val trackName: String? = null,
    /** Su puesto en el orden físico de su vía (desde 1) y cuántos tiene la vía. */
    val position: Int = 0,
    val count: Int = 0,
    val previous: InfraSummary? = null,
    val next: InfraSummary? = null,
)

/** La ficha de un perfil. Pasar al vecino cambia de perfil sin apilar pantallas: «atrás» vuelve a la vía. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class InfraProfileViewModel @Inject constructor(private val repository: InfrastructureRepository, savedStateHandle: SavedStateHandle) : ViewModel() {
    private val current = MutableStateFlow<Long>(checkNotNull(savedStateHandle[ID]))

    val uiState: StateFlow<InfraProfileUiState> = current.flatMapLatest { id ->
        repository.profile(id).flatMapLatest { data ->
            val trackId = data?.trackId
            if (data == null || trackId == null) {
                flowOf(InfraProfileUiState(false, data, data?.let(::profileSection)))
            } else {
                combine(repository.ofTrack(InfraKind.PROFILES, trackId), repository.track(trackId)) { siblings, track ->
                    val index = siblings.indexOfFirst { it.id == id }
                    InfraProfileUiState(
                        loading = false, data = data, section = profileSection(data), trackName = track?.name ?: "#$trackId",
                        position = index + 1, count = siblings.size,
                        previous = siblings.getOrNull(index - 1).takeIf { index > 0 }, next = siblings.getOrNull(index + 1).takeIf { index >= 0 },
                    )
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InfraProfileUiState())

    fun onShow(id: Long) {
        current.value = id
    }
}

data class InfraElementUiState(
    val loading: Boolean = true,
    val kind: String = "",
    val disconnector: DisconnectorData? = null,
    val insulator: InsulatorData? = null,
    val accessPoint: AccessPointData? = null,
    val names: InfraNames = InfraNames(),
) {
    val missing: Boolean get() = !loading && disconnector == null && insulator == null && accessPoint == null
}

@HiltViewModel
class InfraElementViewModel @Inject constructor(repository: InfrastructureRepository, savedStateHandle: SavedStateHandle) : ViewModel() {
    private val kind: String = checkNotNull(savedStateHandle[KIND])
    private val id: Long = checkNotNull(savedStateHandle[ID])

    val uiState: StateFlow<InfraElementUiState> = when (kind) {
        InfraKind.DISCONNECTORS -> combine(repository.disconnector(id), repository.names()) { data, names -> InfraElementUiState(false, kind, disconnector = data, names = names) }
        InfraKind.INSULATORS -> combine(repository.insulator(id), repository.names()) { data, names -> InfraElementUiState(false, kind, insulator = data, names = names) }
        else -> combine(repository.accessPoint(id), repository.names()) { data, names -> InfraElementUiState(false, kind, accessPoint = data, names = names) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InfraElementUiState(kind = kind))
}
