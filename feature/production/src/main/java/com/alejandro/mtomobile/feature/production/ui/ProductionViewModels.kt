package com.alejandro.mtomobile.feature.production.ui

import com.alejandro.mtomobile.feature.production.data.LocalRuleException
import com.alejandro.mtomobile.feature.production.model.ActivityOption
import com.alejandro.mtomobile.feature.production.model.ElementOption
import com.alejandro.mtomobile.feature.production.model.ProgressRules
import com.alejandro.mtomobile.feature.production.model.ReportStatus
import com.alejandro.mtomobile.feature.production.model.TeamOption
import com.alejandro.mtomobile.feature.production.model.TrackOption
import com.alejandro.mtomobile.feature.production.model.TrackProgress
import com.alejandro.mtomobile.feature.production.model.TrackStrip
import com.alejandro.mtomobile.feature.production.model.WireRunOption
import com.alejandro.mtomobile.feature.production.model.WorkShift
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.common.network.ConnectivityMonitor
import com.alejandro.mtomobile.feature.production.data.ProductionRepository
import com.alejandro.mtomobile.feature.production.model.ReportDetail
import com.alejandro.mtomobile.feature.production.model.ReportSummary
import com.alejandro.mtomobile.feature.production.model.SyncStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class ReportsUiState(
    val loading: Boolean = true,
    val reports: List<ReportSummary> = emptyList(),
    val sync: SyncStatus = SyncStatus(),
    val online: Boolean = true,
    val canWrite: Boolean = false,
    /** Quien supervisa puede quedarse solo con los partes que esperan su revisión. */
    val canSupervise: Boolean = false,
    val onlySubmitted: Boolean = false,
)

@HiltViewModel
class ReportsViewModel @Inject constructor(
    private val repository: ProductionRepository,
    connectivity: ConnectivityMonitor,
) : ViewModel() {

    /** La lista sale de la base del dispositivo; la red solo decide lo que dice la barra de estado. */
    private val onlySubmitted = MutableStateFlow(false)

    private val access = combine(repository.canWrite, repository.canSupervise, onlySubmitted) { write, supervise, only -> Triple(write, supervise, only && supervise) }

    val uiState: StateFlow<ReportsUiState> =
        combine(repository.reports, repository.syncStatus, connectivity.isOnline, access) { reports, sync, online, (canWrite, canSupervise, only) ->
            ReportsUiState(
                loading = false,
                reports = if (only) reports.filter { it.status == ReportStatus.SUBMITTED } else reports,
                sync = sync, online = online, canWrite = canWrite, canSupervise = canSupervise, onlySubmitted = only,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReportsUiState())

    fun onOnlySubmitted(only: Boolean) = onlySubmitted.update { only }

    fun onRefresh() = repository.refresh()
}

sealed interface ReportDetailUiState {
    data object Loading : ReportDetailUiState
    data object NotFound : ReportDetailUiState
    data class Loaded(val report: ReportDetail, val canWrite: Boolean, val canAddMaterial: Boolean = false, val canSupervise: Boolean = false) : ReportDetailUiState
}

@HiltViewModel
class ReportDetailViewModel @Inject constructor(private val repository: ProductionRepository, savedStateHandle: SavedStateHandle) : ViewModel() {

    /** El id llega con la ruta y sobrevive a que el sistema mate el proceso. */
    val reportId: String = checkNotNull(savedStateHandle[REPORT_ID])

    val uiState: StateFlow<ReportDetailUiState> =
        combine(repository.report(reportId), repository.canWrite, repository.canAddMaterial, repository.canSupervise) { report, canWrite, material, supervise ->
            if (report == null) ReportDetailUiState.NotFound else ReportDetailUiState.Loaded(report, canWrite, material, supervise)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReportDetailUiState.Loading)

    /** Lo que el dispositivo no deja hacer, dicho una vez. */
    private val _refusals = Channel<LocalRuleException.Rule>(Channel.BUFFERED)
    val refusals: Flow<LocalRuleException.Rule> = _refusals.receiveAsFlow()

    fun onSaveNotes(notes: String, incidents: String) = write { repository.saveNotes(reportId, notes, incidents) }

    fun onRemoveEntry(entryId: String) = write { repository.removeEntry(reportId, entryId) }

    fun onRemoveMaterial(lineId: String) = write { repository.removeMaterial(reportId, lineId) }

    fun onSubmit() = write { repository.submit(reportId) }

    fun onApprove() = write { repository.approve(reportId) }

    fun onReject(reason: String) = write { repository.reject(reportId, reason) }

    fun onDiscard(operationId: Long) = write { repository.discard(operationId) }

    fun onRetry(operationId: Long) = write { repository.retry(operationId) }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: LocalRuleException) {
                _refusals.send(e.rule)
            }
        }
    }

    companion object {
        const val REPORT_ID = "reportId"
    }
}

data class NewReportUiState(
    val teams: List<TeamOption> = emptyList(),
    val teamId: String? = null,
    val packageId: Long? = null,
    val date: LocalDate = LocalDate.now(),
    val shift: WorkShift = WorkShift.DAY,
    val today: LocalDate = LocalDate.now(),
    val problem: LocalRuleException.Rule? = null,
) {
    val team: TeamOption? get() = teams.firstOrNull { it.id == teamId }
    val canCreate: Boolean get() = team != null && packageId != null
}

@HiltViewModel
class NewReportViewModel @Inject constructor(private val repository: ProductionRepository, clock: Clock) : ViewModel() {

    private val today = LocalDate.now(clock.withZone(java.time.ZoneId.systemDefault()))
    private val form = MutableStateFlow(NewReportUiState(date = today, today = today))

    /** Con un solo equipo, o un solo paquete, no hay nada que elegir: va puesto. */
    val uiState: StateFlow<NewReportUiState> = combine(form, repository.teamOptions) { current, teams ->
        val teamId = current.teamId?.takeIf { id -> teams.any { it.id == id } } ?: teams.singleOrNull()?.id
        val packages = teams.firstOrNull { it.id == teamId }?.packages.orEmpty()
        val packageId = current.packageId?.takeIf { id -> packages.any { it.id == id } } ?: packages.singleOrNull()?.id
        current.copy(teams = teams, teamId = teamId, packageId = packageId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), form.value)

    private val _created = Channel<String>(Channel.BUFFERED)
    val created: Flow<String> = _created.receiveAsFlow()

    fun onTeam(id: String) = form.update { it.copy(teamId = id, packageId = null, problem = null) }

    fun onPackage(id: Long) = form.update { it.copy(packageId = id, problem = null) }

    fun onShift(shift: WorkShift) = form.update { it.copy(shift = shift, problem = null) }

    /** Un parte cuenta lo que ya se hizo: no hay partes de mañana. */
    fun onDateMoved(days: Long) = form.update { state ->
        val moved = state.date.plusDays(days)
        if (moved.isAfter(state.today)) state else state.copy(date = moved, problem = null)
    }

    fun onCreate() {
        val state = uiState.value
        val teamId = state.teamId ?: return
        val packageId = state.packageId ?: return
        viewModelScope.launch {
            try {
                _created.send(repository.createReport(teamId, packageId, state.date, state.shift))
            } catch (e: LocalRuleException) {
                form.update { it.copy(problem = e.rule) }
            }
        }
    }
}

/** Lo que el formulario de avance dice que falta, antes de guardar nada. */
enum class EntryFormProblem { NO_ELEMENTS, NO_WIRE_RUN, BAD_METRES, NO_METRES, BAD_KP, HALF_STRETCH, SAME_KP }

data class AddEntriesUiState(
    val loading: Boolean = true,
    val activities: List<ActivityOption> = emptyList(),
    val activityCode: String? = null,
    val tracks: List<TrackOption> = emptyList(),
    val trackId: Long? = null,
    val elements: List<ElementOption> = emptyList(),
    val selectedElements: Set<String> = emptySet(),
    val wireRuns: List<WireRunOption> = emptyList(),
    val wireRunId: String? = null,
    val metres: String = "",
    val fromKp: String = "",
    val toKp: String = "",
    val notes: String = "",
    val problem: EntryFormProblem? = null,
) {
    val activity: ActivityOption? get() = activities.firstOrNull { it.code == activityCode }
}

private data class EntryForm(
    val activityCode: String? = null,
    val trackId: Long? = null,
    val selectedElements: Set<String> = emptySet(),
    val wireRunId: String? = null,
    val metres: String = "",
    val fromKp: String = "",
    val toKp: String = "",
    val notes: String = "",
    val problem: EntryFormProblem? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AddEntriesViewModel @Inject constructor(private val repository: ProductionRepository, savedStateHandle: SavedStateHandle) : ViewModel() {

    private val reportId: String = checkNotNull(savedStateHandle[ReportDetailViewModel.REPORT_ID])
    private val form = MutableStateFlow(EntryForm())

    /** Las vías son las del paquete del parte. */
    private val tracks: Flow<List<TrackOption>> = repository.report(reportId).map { it?.executionPackageId }.distinctUntilChanged()
        .flatMapLatest { pkg -> if (pkg == null) flowOf(emptyList()) else repository.trackOptions(pkg) }

    /** Lo que se ofrece depende de la actividad y de la vía elegidas: al cambiar una, se vuelve a preguntar a la base. */
    private val targets: Flow<Pair<List<ElementOption>, List<WireRunOption>>> =
        combine(form.map { it.activityCode to it.trackId }.distinctUntilChanged(), repository.activityOptions) { (code, track), activities ->
            Triple(code, track, activities.firstOrNull { it.code == code })
        }.flatMapLatest { (code, track, activity) ->
            when {
                code == null || track == null || activity == null -> flowOf(emptyList<ElementOption>() to emptyList())
                activity.onWireRuns -> repository.wireRunOptions(track, code).map { emptyList<ElementOption>() to it }
                else -> repository.elementOptions(track, code).map { it to emptyList() }
            }
        }

    val uiState: StateFlow<AddEntriesUiState> = combine(form, repository.activityOptions, tracks, targets) { current, activities, trackOptions, (elements, runs) ->
        AddEntriesUiState(
            loading = false, activities = activities, activityCode = current.activityCode, tracks = trackOptions,
            trackId = current.trackId ?: trackOptions.singleOrNull()?.id, elements = elements,
            // Un elemento que deja de ofrecerse (otra persona lo registró y llegó al sincronizar) deja de estar elegido.
            selectedElements = current.selectedElements intersect elements.map { it.id }.toSet(),
            wireRuns = runs, wireRunId = current.wireRunId?.takeIf { id -> runs.any { it.id == id } } ?: runs.singleOrNull()?.id,
            metres = current.metres, fromKp = current.fromKp, toKp = current.toKp, notes = current.notes, problem = current.problem,
        )
    }.onEach { state ->
        // La vía única se da por elegida también para la consulta de qué se ofrece.
        if (form.value.trackId == null && state.trackId != null) form.update { it.copy(trackId = state.trackId) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AddEntriesUiState())

    private val _done = Channel<Unit>(Channel.BUFFERED)
    val done: Flow<Unit> = _done.receiveAsFlow()

    private val _refusals = Channel<LocalRuleException.Rule>(Channel.BUFFERED)
    val refusals: Flow<LocalRuleException.Rule> = _refusals.receiveAsFlow()

    fun onActivity(code: String) = form.update { it.copy(activityCode = code, selectedElements = emptySet(), wireRunId = null, problem = null) }

    fun onTrack(id: Long) = form.update { it.copy(trackId = id, selectedElements = emptySet(), wireRunId = null, problem = null) }

    fun onElementToggled(id: String) = form.update {
        it.copy(selectedElements = if (id in it.selectedElements) it.selectedElements - id else it.selectedElements + id, problem = null)
    }

    fun onAllElements(select: Boolean) = form.update { it.copy(selectedElements = if (select) uiState.value.elements.map { e -> e.id }.toSet() else emptySet(), problem = null) }

    fun onWireRun(id: String) = form.update { it.copy(wireRunId = id, problem = null) }

    fun onMetres(text: String) = form.update { it.copy(metres = text, problem = null) }

    fun onFromKp(text: String) = form.update { it.copy(fromKp = text, problem = null) }

    fun onToKp(text: String) = form.update { it.copy(toKp = text, problem = null) }

    fun onNotes(text: String) = form.update { it.copy(notes = text) }

    fun onSave() {
        val state = uiState.value
        val activity = state.activity ?: return
        val problem = if (activity.onWireRuns) wireRunProblem(state) else EntryFormProblem.NO_ELEMENTS.takeIf { state.selectedElements.isEmpty() }
        if (problem != null) {
            form.update { it.copy(problem = problem) }
            return
        }
        viewModelScope.launch {
            try {
                if (activity.onWireRuns) {
                    repository.addWireRunEntry(
                        reportId, activity.code, state.wireRunId!!,
                        metres = ProgressRules.parseDecimal(state.metres),
                        fromKp = ProgressRules.parseDecimal(state.fromKp),
                        toKp = ProgressRules.parseDecimal(state.toKp),
                        notes = state.notes,
                    )
                } else {
                    // En el orden de la vía, que es el de la lista, no en el que se fueron marcando.
                    repository.addElementEntries(reportId, activity.code, state.elements.map { it.id }.filter { it in state.selectedElements }, state.notes)
                }
                _done.send(Unit)
            } catch (e: LocalRuleException) {
                _refusals.send(e.rule)
            }
        }
    }

    companion object {
        /**
         * Lo evidente de unos metros sobre un cantón, como en las dos aplicaciones web: los metros, mayores
         * que cero y con su columna; el tramo, los dos KP o ninguno y distintos; y con el tramo dicho los
         * metros pueden ir vacíos, que los pone el servicio. Que quepa en el cantón lo dice el servicio.
         */
        internal fun wireRunProblem(state: AddEntriesUiState): EntryFormProblem? {
            if (state.wireRunId == null) return EntryFormProblem.NO_WIRE_RUN
            val hasFrom = state.fromKp.isNotBlank()
            val hasTo = state.toKp.isNotBlank()
            if (hasFrom != hasTo) return EntryFormProblem.HALF_STRETCH
            if (hasFrom) {
                val from = ProgressRules.parseDecimal(state.fromKp)?.takeIf(ProgressRules::fitsColumn) ?: return EntryFormProblem.BAD_KP
                val to = ProgressRules.parseDecimal(state.toKp)?.takeIf(ProgressRules::fitsColumn) ?: return EntryFormProblem.BAD_KP
                if (from.compareTo(to) == 0) return EntryFormProblem.SAME_KP
            }
            if (state.metres.isBlank()) return EntryFormProblem.NO_METRES.takeIf { !hasFrom }
            val metres = ProgressRules.parseDecimal(state.metres) ?: return EntryFormProblem.BAD_METRES
            return EntryFormProblem.BAD_METRES.takeIf { metres.signum() <= 0 || !ProgressRules.fitsColumn(metres) }
        }
    }
}

data class ProgressUiState(val loading: Boolean = true, val tracks: List<TrackProgress> = emptyList(), val sync: SyncStatus = SyncStatus(), val online: Boolean = true)

/** El avance por vía: lo último que se trajo, con cobertura o sin ella. */
@HiltViewModel
class ProgressViewModel @Inject constructor(private val repository: ProductionRepository, connectivity: ConnectivityMonitor) : ViewModel() {

    val uiState: StateFlow<ProgressUiState> = combine(repository.trackProgress, repository.syncStatus, connectivity.isOnline) { tracks, sync, online ->
        ProgressUiState(false, tracks, sync, online)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProgressUiState())

    fun onRefresh() = repository.refresh()
}

data class TrackProgressUiState(
    val loading: Boolean = true,
    val track: TrackProgress? = null,
    val strip: TrackStrip? = null,
    val refreshing: Boolean = false,
    /** La última petición de la tira no llegó: se ve la guardada, si la hay. */
    val stale: Boolean = false,
)

/** La tira de una vía. Se enseña la guardada en el acto y se pide la de ahora; si no llega, se dice de cuándo es la que se ve. */
@HiltViewModel
class TrackProgressViewModel @Inject constructor(private val repository: ProductionRepository, savedStateHandle: SavedStateHandle) : ViewModel() {

    private val trackId: Long = checkNotNull(savedStateHandle[TRACK_ID])
    private val fetch = MutableStateFlow(false to false)

    val uiState: StateFlow<TrackProgressUiState> = combine(repository.trackProgress, repository.trackStrip(trackId), fetch) { tracks, strip, (refreshing, stale) ->
        TrackProgressUiState(false, tracks.firstOrNull { it.trackId == trackId }, strip, refreshing, stale)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TrackProgressUiState())

    init {
        onRefresh()
    }

    fun onRefresh() {
        if (fetch.value.first) return
        fetch.value = true to false
        viewModelScope.launch { fetch.value = false to !repository.refreshTrackStrip(trackId) }
    }

    companion object {
        const val TRACK_ID = "trackId"
    }
}
