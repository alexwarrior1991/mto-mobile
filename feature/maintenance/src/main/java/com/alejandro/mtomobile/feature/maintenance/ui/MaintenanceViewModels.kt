package com.alejandro.mtomobile.feature.maintenance.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.common.network.ConnectivityMonitor
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceRepository
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceRuleException
import com.alejandro.mtomobile.feature.maintenance.model.CheckItem
import com.alejandro.mtomobile.feature.maintenance.model.CheckResult
import com.alejandro.mtomobile.feature.maintenance.model.DefectSeverity
import com.alejandro.mtomobile.feature.maintenance.model.MaintenanceSyncStatus
import com.alejandro.mtomobile.feature.maintenance.model.ShiftDetail
import com.alejandro.mtomobile.feature.maintenance.model.ShiftSummary
import com.alejandro.mtomobile.feature.maintenance.model.TaskDetail
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import com.alejandro.mtomobile.feature.maintenance.model.InspectionResult
import com.alejandro.mtomobile.feature.maintenance.model.MaintenanceOption
import com.alejandro.mtomobile.feature.maintenance.model.TaskMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.math.BigDecimal
import javax.inject.Inject

/** Las rutas de mantenimiento, tipadas. El nombre del argumento es el que lee su ViewModel. */
@Serializable
data object ShiftsRoute

@Serializable
data class ShiftRoute(val shiftId: String)

@Serializable
data class TaskRoute(val taskId: String)

data class ShiftsUiState(val loading: Boolean = true, val shifts: List<ShiftSummary> = emptyList(), val sync: MaintenanceSyncStatus = MaintenanceSyncStatus(), val online: Boolean = true)

@HiltViewModel
class ShiftsViewModel @Inject constructor(private val repository: MaintenanceRepository, connectivity: ConnectivityMonitor) : ViewModel() {

    /** La lista sale de la base del dispositivo; la red solo decide lo que dice la barra de estado. */
    val uiState: StateFlow<ShiftsUiState> = combine(repository.shifts, repository.syncStatus, connectivity.isOnline) { shifts, sync, online ->
        ShiftsUiState(false, shifts, sync, online)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShiftsUiState())

    fun onRefresh() = repository.refresh()
}

sealed interface ShiftUiState {
    data object Loading : ShiftUiState
    data object NotFound : ShiftUiState
    data class Loaded(val shift: ShiftDetail, val canWrite: Boolean = false) : ShiftUiState
}

@HiltViewModel
class ShiftViewModel @Inject constructor(private val repository: MaintenanceRepository, savedStateHandle: SavedStateHandle) : ViewModel() {

    private val shiftId: String = checkNotNull(savedStateHandle["shiftId"])

    val uiState: StateFlow<ShiftUiState> = combine(repository.shift(shiftId), repository.canWrite) { shift, canWrite ->
        if (shift == null) ShiftUiState.NotFound else ShiftUiState.Loaded(shift, canWrite)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShiftUiState.Loading)

    private val _refusals = Channel<MaintenanceRuleException.Rule>(Channel.BUFFERED)
    val refusals: Flow<MaintenanceRuleException.Rule> = _refusals.receiveAsFlow()

    fun onStart() = write { repository.startShift(shiftId) }

    /** [parkings]: dónde queda cada vehículo, por su id; lo que se deja en blanco no viaja. */
    fun onClose(observations: String, parkings: Map<String, String>) = write { repository.closeShift(shiftId, observations, parkings) }

    fun onDiscard(operationId: Long) = write { repository.discard(operationId) }

    fun onRetry(operationId: Long) = write { repository.retry(operationId) }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: MaintenanceRuleException) {
                _refusals.send(e.rule)
            }
        }
    }
}

sealed interface TaskUiState {
    data object Loading : TaskUiState
    data object NotFound : TaskUiState
    data class Loaded(val task: TaskDetail, val canWrite: Boolean, val canAddMaterial: Boolean = false) : TaskUiState
}

/** Una inspección tal como sale de su formulario: su resultado, lo escrito y lo contestado de cada punto, por su código. */
data class InspectionForm(
    val result: InspectionResult,
    val description: String,
    val detectedDefects: String,
    val recommendedActions: String,
    val answers: Map<String, Triple<BigDecimal?, CheckResult?, String?>>,
)

/** Lo que el formulario de un punto del checklist dice antes de guardar. */
enum class CheckItemProblem { BAD_MEASURE, NO_RESULT }

@HiltViewModel
class TaskViewModel @Inject constructor(private val repository: MaintenanceRepository, savedStateHandle: SavedStateHandle) : ViewModel() {

    private val taskId: String = checkNotNull(savedStateHandle["taskId"])

    val uiState: StateFlow<TaskUiState> = combine(repository.task(taskId), repository.canWrite, repository.canAddMaterial) { task, canWrite, material ->
        if (task == null) TaskUiState.NotFound else TaskUiState.Loaded(task, canWrite, canWrite && material)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TaskUiState.Loading)

    /** El material se elige escribiendo: lo que se busca y lo que el catálogo del dispositivo encuentra. */
    private val materialQuery = MutableStateFlow("")

    @OptIn(ExperimentalCoroutinesApi::class)
    val materials: StateFlow<List<MaintenanceOption>> = materialQuery.flatMapLatest { repository.materialOptions(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val warehouses: StateFlow<List<MaintenanceOption>> = repository.warehouseOptions.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun onSearchMaterial(text: String) {
        materialQuery.value = text
    }

    /** Lo que el dispositivo no deja hacer, dicho una vez. */
    private val _refusals = Channel<MaintenanceRuleException.Rule>(Channel.BUFFERED)
    val refusals: Flow<MaintenanceRuleException.Rule> = _refusals.receiveAsFlow()

    fun onStart() = write { repository.startTask(taskId) }

    fun onAnswer(itemId: String, measuredValue: BigDecimal?, result: CheckResult?, notes: String) = write { repository.answerCheckItem(taskId, itemId, measuredValue, result, notes) }

    fun onComplete(notes: String, defectsFound: String, workComplete: Boolean, defects: List<Pair<DefectSeverity, String>>, materials: List<TaskMaterial>) =
        write { repository.completeTask(taskId, notes, defectsFound, workComplete, defects.filter { it.second.isNotBlank() }, materials) }

    fun onDefect(severity: DefectSeverity, description: String) = write { repository.createDefect(taskId, severity, description) }

    fun onInspection(form: InspectionForm) =
        write { repository.createInspection(taskId, form.result, form.description, form.detectedDefects, form.recommendedActions, form.answers) }

    fun onDiscard(operationId: Long) = write { repository.discard(operationId) }

    fun onRetry(operationId: Long) = write { repository.retry(operationId) }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: MaintenanceRuleException) {
                _refusals.send(e.rule)
            }
        }
    }

    companion object {
        /** Una cantidad de material: mayor que cero, 13 enteros y 6 decimales, como la columna del servicio. */
        fun parseQuantity(text: String): BigDecimal? {
            val clean = text.trim().replace(',', '.')
            val value = clean.takeIf { it.matches(Regex("\\d+\\.?\\d*|\\.\\d+")) }?.toBigDecimalOrNull() ?: return null
            val plain = value.stripTrailingZeros()
            return value.takeIf { it.signum() > 0 && maxOf(plain.scale(), 0) <= 6 && plain.precision() - plain.scale() <= 13 }
        }

        /** Una medida de checklist: con signo, 9 enteros y 3 decimales, como en las aplicaciones web. Vacía es sin medida. */
        fun parseMeasure(text: String): Result<BigDecimal?> {
            val clean = text.trim().replace(',', '.')
            if (clean.isEmpty()) return Result.success(null)
            val value = clean.takeIf { it.matches(Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)")) }?.toBigDecimalOrNull() ?: return Result.failure(NumberFormatException())
            val plain = value.stripTrailingZeros()
            return if (maxOf(plain.scale(), 0) <= 3 && plain.precision() - plain.scale() <= 9) Result.success(value) else Result.failure(NumberFormatException())
        }

        /** Lo evidente de un punto: su medida es un número, y si exige medida lleva su resultado. */
        fun problemOf(item: CheckItem, measure: String, result: CheckResult?): CheckItemProblem? = when {
            parseMeasure(measure).isFailure -> CheckItemProblem.BAD_MEASURE
            item.requiresMeasure && result == null -> CheckItemProblem.NO_RESULT
            else -> null
        }

        /**
         * El resultado que se propone al escribir una medida: dentro de su rango, correcto; fuera, defecto.
         * Es una propuesta: la persona lo cambia, y quien decide si está fuera de rango es el servicio.
         */
        fun suggestedResult(item: CheckItem, measure: BigDecimal?): CheckResult? {
            measure ?: return null
            if (item.minValue == null && item.maxValue == null) return null
            val out = (item.minValue != null && measure < item.minValue) || (item.maxValue != null && measure > item.maxValue)
            return if (out) CheckResult.DEFECT else CheckResult.OK
        }
    }
}
