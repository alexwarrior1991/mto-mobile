package com.alejandro.mtomobile.feature.production.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.feature.production.data.LocalRuleException
import com.alejandro.mtomobile.feature.production.data.ProductionOutbox
import com.alejandro.mtomobile.feature.production.data.ProductionRepository
import com.alejandro.mtomobile.feature.production.model.MaterialOption
import com.alejandro.mtomobile.feature.production.model.Option
import com.alejandro.mtomobile.feature.production.model.ProgressRules
import com.alejandro.mtomobile.feature.production.model.formatQuantity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Lo que comparten los tres formularios de un parte: guardar en el dispositivo, volver, y decir lo que no se deja. */
abstract class ReportFormViewModel(savedStateHandle: SavedStateHandle) : ViewModel() {

    protected val reportId: String = checkNotNull(savedStateHandle[ReportDetailViewModel.REPORT_ID])

    private val _done = Channel<Unit>(Channel.BUFFERED)
    val done: Flow<Unit> = _done.receiveAsFlow()

    private val _refusals = Channel<LocalRuleException.Rule>(Channel.BUFFERED)
    val refusals: Flow<LocalRuleException.Rule> = _refusals.receiveAsFlow()

    protected fun save(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                _done.send(Unit)
            } catch (e: LocalRuleException) {
                _refusals.send(e.rule)
            }
        }
    }
}

data class PersonRow(val id: String, val name: String, val hours: String)

enum class PeopleProblem { EMPTY, BAD_HOURS }

data class PeopleUiState(val loading: Boolean = true, val rows: List<PersonRow> = emptyList(), val candidates: List<Option> = emptyList(), val problem: PeopleProblem? = null)

/** Quién trabajó: la lista entera con sus horas. Se edita sobre lo que tiene el parte y se guarda de una vez. */
@HiltViewModel
class ReportPeopleViewModel @Inject constructor(private val repository: ProductionRepository, savedStateHandle: SavedStateHandle) : ReportFormViewModel(savedStateHandle) {

    private val rows = MutableStateFlow<List<PersonRow>?>(null)
    private val problem = MutableStateFlow<PeopleProblem?>(null)

    init {
        // La lista de partida es la del parte cuando se abre la pantalla; lo que llegue después no pisa lo que se está escribiendo.
        viewModelScope.launch {
            val report = repository.report(reportId).filterNotNull().first()
            rows.value = report.people.map { PersonRow(it.id, it.name, formatQuantity(it.hours).ifEmpty { "0" }) }
        }
    }

    val uiState: StateFlow<PeopleUiState> = combine(rows, repository.personOptions, problem) { current, options, issue ->
        if (current == null) PeopleUiState() else PeopleUiState(false, current, options.filter { option -> current.none { it.id == option.id } }, issue)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PeopleUiState())

    fun onHours(id: String, text: String) = edit { list -> list.map { if (it.id == id) it.copy(hours = text) else it } }

    fun onRemove(id: String) = edit { list -> list.filterNot { it.id == id } }

    /** Quien se añade entra con una jornada, como la dotación al crear el parte. */
    fun onAdd(option: Option) = edit { list -> list + PersonRow(option.id, option.label, DEFAULT_HOURS) }

    fun onSave() {
        val current = rows.value ?: return
        val issue = problemOf(current)
        if (issue != null) {
            problem.value = issue
            return
        }
        save { repository.replacePeople(reportId, current.map { it.id to ProgressRules.parseDecimal(it.hours)!! }) }
    }

    private fun edit(change: (List<PersonRow>) -> List<PersonRow>) {
        rows.update { it?.let(change) }
        problem.value = null
    }

    companion object {
        private const val DEFAULT_HOURS = "8"

        /** Nunca vacía, y cada quien con sus horas de 0 a 24: lo que el servicio rechazaría con un 400. */
        internal fun problemOf(rows: List<PersonRow>): PeopleProblem? = when {
            rows.isEmpty() -> PeopleProblem.EMPTY
            rows.any { row -> ProgressRules.parseDecimal(row.hours)?.let(ProgressRules::validHours) != true } -> PeopleProblem.BAD_HOURS
            else -> null
        }
    }
}

data class VehiclesUiState(val loading: Boolean = true, val options: List<Option> = emptyList(), val selected: Set<String> = emptySet(), val tooMany: Boolean = false)

/** Los vehículos del parte: la flota activa, más los que el parte ya llevaba aunque ya no estén en ella. */
@HiltViewModel
class ReportVehiclesViewModel @Inject constructor(private val repository: ProductionRepository, savedStateHandle: SavedStateHandle) : ReportFormViewModel(savedStateHandle) {

    private val selected = MutableStateFlow<Set<String>?>(null)
    private val carried = MutableStateFlow<List<Option>>(emptyList())

    init {
        viewModelScope.launch {
            val report = repository.report(reportId).filterNotNull().first()
            carried.value = report.vehicleIds.zip(report.vehicles) { id, label -> Option(id, label) }
            selected.value = report.vehicleIds.toSet()
        }
    }

    val uiState: StateFlow<VehiclesUiState> = combine(selected, carried, repository.vehicleOptions) { chosen, own, fleet ->
        if (chosen == null) {
            VehiclesUiState()
        } else {
            VehiclesUiState(false, (fleet + own.filter { o -> fleet.none { it.id == o.id } }).sortedBy { it.label }, chosen, chosen.size > ProductionOutbox.MAX_VEHICLES)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VehiclesUiState())

    fun onToggle(id: String) = selected.update { current -> current?.let { if (id in it) it - id else it + id } }

    fun onSave() {
        val state = uiState.value
        if (state.loading || state.tooMany) return
        // En el orden de la lista, no en el que se marcaron.
        save { repository.replaceVehicles(reportId, state.options.map { it.id }.filter { it in state.selected }) }
    }
}

enum class MaterialProblem { NO_MATERIAL, NO_WAREHOUSE, BAD_QUANTITY }

data class AddMaterialUiState(
    val search: String = "",
    val materials: List<MaterialOption> = emptyList(),
    val material: MaterialOption? = null,
    val warehouses: List<Option> = emptyList(),
    val warehouseId: String? = null,
    val quantity: String = "",
    val notes: String = "",
    val problem: MaterialProblem? = null,
)

/** Material gastado: se busca escribiendo en el catálogo que hay en el dispositivo. Sale del almacén al enviar el parte. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AddMaterialViewModel @Inject constructor(private val repository: ProductionRepository, savedStateHandle: SavedStateHandle) : ReportFormViewModel(savedStateHandle) {

    private val form = MutableStateFlow(AddMaterialUiState())

    private val found: Flow<List<MaterialOption>> = form.map { it.search }.distinctUntilChanged().flatMapLatest(repository::materialOptions)

    val uiState: StateFlow<AddMaterialUiState> = combine(form, found, repository.warehouseOptions) { current, materials, warehouses ->
        // Con un solo almacén no hay nada que elegir.
        current.copy(materials = materials, warehouses = warehouses, warehouseId = current.warehouseId ?: warehouses.singleOrNull()?.id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AddMaterialUiState())

    fun onSearch(text: String) = form.update { it.copy(search = text) }

    fun onMaterial(option: MaterialOption?) = form.update { it.copy(material = option, problem = null) }

    fun onWarehouse(id: String) = form.update { it.copy(warehouseId = id, problem = null) }

    fun onQuantity(text: String) = form.update { it.copy(quantity = text, problem = null) }

    fun onNotes(text: String) = form.update { it.copy(notes = text) }

    fun onSave() {
        val state = uiState.value
        val issue = problemOf(state)
        if (issue != null) {
            form.update { it.copy(problem = issue) }
            return
        }
        save { repository.addMaterial(reportId, state.material!!.id, state.warehouseId!!, ProgressRules.parseDecimal(state.quantity)!!, state.notes) }
    }

    companion object {
        internal fun problemOf(state: AddMaterialUiState): MaterialProblem? = when {
            state.material == null -> MaterialProblem.NO_MATERIAL
            state.warehouseId == null -> MaterialProblem.NO_WAREHOUSE
            ProgressRules.parseDecimal(state.quantity)?.let(ProgressRules::validQuantity) != true -> MaterialProblem.BAD_QUANTITY
            else -> null
        }
    }
}
