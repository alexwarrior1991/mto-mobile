package com.alejandro.mtomobile.feature.maintenance.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.core.designsystem.MtoChoice
import com.alejandro.mtomobile.core.designsystem.MtoFieldTitle
import com.alejandro.mtomobile.core.designsystem.MtoStatusBar
import com.alejandro.mtomobile.core.designsystem.MtoTopBar
import com.alejandro.mtomobile.feature.maintenance.R
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceOperationKind
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceRuleException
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
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// ---- los turnos

@Composable
fun ShiftsScreen(onBack: () -> Unit, onOpenShift: (String) -> Unit, viewModel: ShiftsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            MtoTopBar(stringResource(R.string.maintenance_shifts_title), stringResource(R.string.maintenance_back), onBack) {
                TextButton(onClick = viewModel::onRefresh, enabled = !state.sync.running) {
                    Text(stringResource(R.string.maintenance_refresh), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SyncLine(state.sync, state.online)
            if (state.shifts.isEmpty() && !state.loading) {
                Text(
                    stringResource(if (state.sync.lastSyncedAt == null) R.string.maintenance_never_synced else R.string.maintenance_shifts_empty),
                    Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge,
                )
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.shifts, key = { it.id }) { shift -> ShiftRow(shift) { onOpenShift(shift.id) } }
            }
        }
    }
}

/** De cuándo es lo que se ve: es lo primero que alguien sin cobertura necesita saber. */
@Composable
private fun SyncLine(sync: MaintenanceSyncStatus, online: Boolean) {
    val last = sync.lastSyncedAt?.let(::formatInstant)
    val text = when {
        sync.running -> stringResource(R.string.maintenance_sync_running)
        last == null -> stringResource(R.string.maintenance_sync_never)
        !online -> stringResource(R.string.maintenance_sync_offline, last)
        sync.lastError != null -> stringResource(R.string.maintenance_sync_failed, sync.lastError, last)
        else -> stringResource(R.string.maintenance_sync_last, last)
    }
    MtoStatusBar(text, warn = !sync.running && (!online || sync.lastError != null || last == null))
}

@Composable
private fun ShiftRow(shift: ShiftSummary, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(shift.code, style = MaterialTheme.typography.titleMedium)
                Text(shiftStatusLabel(shift.status), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(listOfNotNull(formatDate(shift.date), shift.teamLabel, possessionLabel(shift.fullPossession)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.maintenance_tasks_done, shift.completed, shift.tasks), style = MaterialTheme.typography.bodySmall)
            UnsyncedLines(shift.pending, shift.rejected)
        }
    }
}

@Composable
private fun UnsyncedLines(pending: Int, rejected: Int) {
    if (rejected > 0) {
        Text(pluralStringResource(R.plurals.maintenance_changes_rejected, rejected, rejected), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (pending > 0) {
        Text(pluralStringResource(R.plurals.maintenance_changes_pending, pending, pending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
    }
}

// ---- un turno

@Composable
fun ShiftScreen(onBack: () -> Unit, onOpenTask: (String) -> Unit, viewModel: ShiftViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val title = (state as? ShiftUiState.Loaded)?.shift?.summary?.code ?: stringResource(R.string.maintenance_shifts_title)
    Scaffold(topBar = { MtoTopBar(title, stringResource(R.string.maintenance_back), onBack) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                ShiftUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                ShiftUiState.NotFound -> Text(stringResource(R.string.maintenance_shift_not_found), Modifier.align(Alignment.Center).padding(24.dp))
                is ShiftUiState.Loaded -> ShiftContent(current.shift, onOpenTask)
            }
        }
    }
}

@Composable
internal fun ShiftContent(shift: ShiftDetail, onOpenTask: (String) -> Unit = {}) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(listOfNotNull(formatDate(shift.summary.date), possessionLabel(shift.summary.fullPossession)).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
            Text(shiftStatusLabel(shift.summary.status), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        shift.summary.teamLabel?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        if (shift.plannedStart != null && shift.plannedEnd != null) {
            Text(stringResource(R.string.maintenance_window, formatInstant(shift.plannedStart), formatInstant(shift.plannedEnd)), style = MaterialTheme.typography.bodyMedium)
        }
        // Sin su turno en curso no se puede trabajar en sus tareas: se dice arriba, antes que la lista.
        if (shift.summary.status != ShiftStatus.IN_PROGRESS) {
            Notice(stringResource(R.string.maintenance_shift_not_in_progress), MaterialTheme.colorScheme.secondaryContainer)
        }
        Info(stringResource(R.string.maintenance_tracks), shift.tracks.joinToString(", ") + kpRange(shift.startKp, shift.endKp)?.let { " · $it" }.orEmpty())
        Info(stringResource(R.string.maintenance_leader), shift.leader)
        Info(stringResource(R.string.maintenance_supervisor), shift.supervisor)
        Info(stringResource(R.string.maintenance_linemen), shift.linemen.joinToString(", "))
        Info(stringResource(R.string.maintenance_vehicles), shift.vehicles.joinToString(", "))
        Info(stringResource(R.string.maintenance_instruments), shift.instruments.joinToString(", "))
        Info(stringResource(R.string.maintenance_earthing), shift.earthingPoints)
        Info(stringResource(R.string.maintenance_observations), shift.observations)

        MtoFieldTitle(stringResource(R.string.maintenance_tasks_done, shift.summary.completed, shift.summary.tasks))
        if (shift.tasks.isEmpty()) Text(stringResource(R.string.maintenance_no_tasks), style = MaterialTheme.typography.bodyMedium)
        shift.tasks.forEach { task -> TaskRow(task) { onOpenTask(task.id) } }
    }
}

@Composable
private fun Info(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun TaskRow(task: TaskSummary, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(task.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(taskStatusLabel(task.status), style = MaterialTheme.typography.labelLarge, color = taskStatusColor(task.status))
            }
            val where = listOfNotNull(task.trackLabel?.let { stringResource(R.string.maintenance_track, it) }, kpRange(task.startKp, task.endKp)).joinToString(" · ")
            if (where.isNotEmpty()) Text(where, style = MaterialTheme.typography.bodySmall)
            task.description?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            UnsyncedLines(task.pending, task.rejected)
        }
    }
}

// ---- una tarea

@Composable
fun TaskScreen(onBack: () -> Unit, viewModel: TaskViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val texts = mapOf(
        MaintenanceRuleException.Rule.SHIFT_NOT_IN_PROGRESS to stringResource(R.string.maintenance_shift_not_in_progress),
        MaintenanceRuleException.Rule.TASK_NOT_OPEN to stringResource(R.string.maintenance_rule_task_not_open),
        MaintenanceRuleException.Rule.TASK_NOT_PENDING to stringResource(R.string.maintenance_rule_task_not_pending),
        MaintenanceRuleException.Rule.CHECKLIST_INCOMPLETE to stringResource(R.string.maintenance_rule_checklist_incomplete),
        MaintenanceRuleException.Rule.SYNCING to stringResource(R.string.maintenance_rule_syncing),
    )
    LaunchedEffect(viewModel) { viewModel.refusals.collect { snackbar.showSnackbar(texts.getValue(it)) } }
    val title = (state as? TaskUiState.Loaded)?.task?.summary?.title ?: stringResource(R.string.maintenance_task)
    Scaffold(topBar = { MtoTopBar(title, stringResource(R.string.maintenance_back), onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                TaskUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                TaskUiState.NotFound -> Text(stringResource(R.string.maintenance_task_not_found), Modifier.align(Alignment.Center).padding(24.dp))
                is TaskUiState.Loaded -> TaskContent(
                    current.task,
                    TaskActions(current.canWrite, viewModel::onStart, viewModel::onAnswer, viewModel::onComplete, viewModel::onDiscard, viewModel::onRetry),
                )
            }
        }
    }
}

/** Lo que la tarea deja hacer. Sin `maintenance-write`, [canWrite] es falso y nada de escribir se ofrece. */
internal data class TaskActions(
    val canWrite: Boolean = false,
    val onStart: () -> Unit = {},
    val onAnswer: (String, BigDecimal?, CheckResult?, String) -> Unit = { _, _, _, _ -> },
    val onComplete: (String, String, Boolean, List<Pair<DefectSeverity, String>>) -> Unit = { _, _, _, _ -> },
    val onDiscard: (Long) -> Unit = {},
    val onRetry: (Long) -> Unit = {},
)

@Composable
internal fun TaskContent(task: TaskDetail, actions: TaskActions = TaskActions()) {
    var answering by remember { mutableStateOf<CheckItem?>(null) }
    var completing by remember { mutableStateOf(false) }
    val open = task.summary.status.open

    answering?.let { item ->
        CheckItemDialog(item, onDismiss = { answering = null }) { measure, result, notes ->
            answering = null
            actions.onAnswer(item.id, measure, result, notes)
        }
    }
    if (completing) {
        CompleteDialog(task, onDismiss = { completing = false }) { notes, defectsFound, workComplete, defects ->
            completing = false
            actions.onComplete(notes, defectsFound, workComplete, defects)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val where = listOfNotNull(task.summary.trackLabel?.let { stringResource(R.string.maintenance_track, it) }, kpRange(task.summary.startKp, task.summary.endKp))
            Text(where.joinToString(" · "), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(taskStatusLabel(task.summary.status), style = MaterialTheme.typography.labelLarge, color = taskStatusColor(task.summary.status))
        }
        task.summary.description?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

        if (task.summary.pending > 0) {
            Notice(pluralStringResource(R.plurals.maintenance_changes_pending, task.summary.pending, task.summary.pending), MaterialTheme.colorScheme.tertiaryContainer)
        }
        task.problems.forEach { ProblemCard(it, actions) }
        if (open && !task.shiftInProgress) Notice(stringResource(R.string.maintenance_shift_not_in_progress), MaterialTheme.colorScheme.secondaryContainer)

        if (task.taskTypes.isNotEmpty()) {
            MtoFieldTitle(stringResource(R.string.maintenance_task_types))
            task.taskTypes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }

        if (task.items.isNotEmpty()) {
            MtoFieldTitle(stringResource(R.string.maintenance_checklist))
            task.items.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider()
                // Con la tarea terminada su checklist está congelado: se lee.
                CheckItemRow(item, onAnswer = if (actions.canWrite && open) ({ answering = item }) else null)
            }
        }

        Info(stringResource(R.string.maintenance_notes), task.notes)
        Info(stringResource(R.string.maintenance_defects_found), task.defectsFound)
        task.completedAt?.let { Info(stringResource(R.string.maintenance_completed_at), formatInstant(it)) }

        if (actions.canWrite && open) {
            if (task.unanswered > 0) {
                Text(pluralStringResource(R.plurals.maintenance_unanswered, task.unanswered, task.unanswered), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (task.summary.status == TaskStatus.PENDING) {
                OutlinedButton(onClick = actions.onStart, enabled = task.canStart, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.maintenance_start)) }
            }
            Button(onClick = { completing = true }, enabled = task.canComplete && task.unanswered == 0, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.maintenance_complete))
            }
        }
    }
}

@Composable
private fun CheckItemRow(item: CheckItem, onAnswer: (() -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.label + if (item.requiresMeasure) " *" else "", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                item.result?.let { resultLabel(it) } ?: stringResource(R.string.maintenance_unanswered_item),
                style = MaterialTheme.typography.labelLarge,
                color = if (item.result == CheckResult.DEFECT || item.outOfRange) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
        rangeText(item)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        item.measuredValue?.let {
            val measured = stringResource(R.string.maintenance_measured, listOfNotNull(it.stripTrailingZeros().toPlainString(), item.unit).joinToString(" "))
            Text(
                if (item.outOfRange) "$measured · ${stringResource(R.string.maintenance_out_of_range)}" else measured,
                style = MaterialTheme.typography.bodySmall, color = if (item.outOfRange) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
        item.notes?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (onAnswer != null) TextButton(onClick = onAnswer) { Text(stringResource(R.string.maintenance_answer)) }
    }
}

@Composable
private fun rangeText(item: CheckItem): String? {
    val unit = item.unit?.let { " $it" }.orEmpty()
    fun text(value: BigDecimal) = value.stripTrailingZeros().toPlainString() + unit
    return when {
        item.minValue != null && item.maxValue != null -> stringResource(R.string.maintenance_range, text(item.minValue), text(item.maxValue))
        item.minValue != null -> stringResource(R.string.maintenance_range_min, text(item.minValue))
        item.maxValue != null -> stringResource(R.string.maintenance_range_max, text(item.maxValue))
        else -> null
    }
}

@Composable
private fun CheckItemDialog(item: CheckItem, onDismiss: () -> Unit, onSave: (BigDecimal?, CheckResult?, String) -> Unit) {
    var measure by rememberSaveable { mutableStateOf(item.measuredValue?.stripTrailingZeros()?.toPlainString().orEmpty()) }
    var result by rememberSaveable { mutableStateOf(item.result) }
    var notes by rememberSaveable { mutableStateOf(item.notes.orEmpty()) }
    var problem by remember { mutableStateOf<CheckItemProblem?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rangeText(item)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(
                    measure,
                    {
                        measure = it
                        problem = null
                        // Al escribir la medida se propone su resultado; la persona lo puede cambiar.
                        TaskViewModel.parseMeasure(it).getOrNull()?.let { value -> TaskViewModel.suggestedResult(item, value)?.let { suggested -> result = suggested } }
                    },
                    label = { Text(listOfNotNull(stringResource(R.string.maintenance_measure), item.unit).joinToString(" · ")) },
                    // El teclado de texto deja escribir el signo: una medida puede ser negativa.
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                CheckResult.entries.forEach { option -> MtoChoice(resultLabel(option), selected = result == option) { result = option; problem = null } }
                OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.maintenance_notes)) }, modifier = Modifier.fillMaxWidth())
                problem?.let {
                    Text(
                        stringResource(if (it == CheckItemProblem.BAD_MEASURE) R.string.maintenance_form_bad_measure else R.string.maintenance_form_no_result),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                problem = TaskViewModel.problemOf(item, measure, result)
                if (problem == null) onSave(TaskViewModel.parseMeasure(measure).getOrNull(), result, notes)
            }) { Text(stringResource(R.string.maintenance_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.maintenance_cancel)) } },
    )
}

/** Completar una tarea: lo que se anota, si el trabajo quedó terminado y los defectos encontrados, cada uno con su gravedad. */
@Composable
private fun CompleteDialog(task: TaskDetail, onDismiss: () -> Unit, onComplete: (String, String, Boolean, List<Pair<DefectSeverity, String>>) -> Unit) {
    var notes by rememberSaveable { mutableStateOf(task.notes.orEmpty()) }
    var defectsFound by rememberSaveable { mutableStateOf(task.defectsFound.orEmpty()) }
    var workComplete by rememberSaveable { mutableStateOf(true) }
    val defects = remember { mutableStateListOf<Pair<DefectSeverity, String>>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.maintenance_complete_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.maintenance_notes)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(defectsFound, { defectsFound = it }, label = { Text(stringResource(R.string.maintenance_defects_found)) }, minLines = 2, modifier = Modifier.fillMaxWidth())

                MtoFieldTitle(stringResource(R.string.maintenance_defects))
                defects.forEachIndexed { index, (severity, description) ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            description, { defects[index] = severity to it }, label = { Text(stringResource(R.string.maintenance_defect_description)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // La gravedad se cambia pulsando: de leve a crítica y vuelta.
                            TextButton(onClick = { defects[index] = DefectSeverity.entries[(severity.ordinal + 1) % DefectSeverity.entries.size] to description }) {
                                Text(stringResource(R.string.maintenance_severity, severityLabel(severity)))
                            }
                            TextButton(onClick = { defects.removeAt(index) }) { Text(stringResource(R.string.maintenance_remove)) }
                        }
                    }
                }
                TextButton(onClick = { defects += DefectSeverity.MEDIUM to "" }) { Text(stringResource(R.string.maintenance_add_defect)) }

                if (defects.isNotEmpty()) {
                    // Con defectos: si el trabajo se terminó quedan resueltos en el turno; si no, abiertos.
                    Row(
                        modifier = Modifier.fillMaxWidth().toggleable(value = workComplete, onValueChange = { workComplete = it }, role = Role.Switch),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.maintenance_work_complete), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = workComplete, onCheckedChange = null)
                    }
                }
            }
        },
        confirmButton = {
            // Un defecto sin descripción no viaja: el servicio la exige.
            TextButton(onClick = { onComplete(notes, defectsFound, workComplete, defects.toList()) }, enabled = defects.none { it.second.isBlank() }) {
                Text(stringResource(R.string.maintenance_complete))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.maintenance_cancel)) } },
    )
}

/** Un cambio que el servicio rechazó: qué era, por qué, y las dos salidas. */
@Composable
private fun ProblemCard(problem: TaskProblem, actions: TaskActions) {
    val what = stringResource(
        when (problem.kind) {
            MaintenanceOperationKind.START_TASK -> R.string.maintenance_change_start
            MaintenanceOperationKind.COMPLETE_TASK -> R.string.maintenance_change_complete
            MaintenanceOperationKind.CHECK_ITEM -> R.string.maintenance_change_check_item
            else -> R.string.maintenance_unknown
        },
    )
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.maintenance_change_rejected, what), style = MaterialTheme.typography.titleSmall)
            Text(listOfNotNull(problem.message, problem.code).joinToString(" · ").ifEmpty { stringResource(R.string.maintenance_unknown) }, style = MaterialTheme.typography.bodyMedium)
            if (actions.canWrite) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { actions.onDiscard(problem.operationId) }) { Text(stringResource(R.string.maintenance_discard)) }
                    TextButton(onClick = { actions.onRetry(problem.operationId) }) { Text(stringResource(R.string.maintenance_retry)) }
                }
            }
        }
    }
}

@Composable
private fun Notice(text: String, color: androidx.compose.ui.graphics.Color) {
    Card(colors = CardDefaults.cardColors(containerColor = color), modifier = Modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

// ---- cómo se dice cada cosa

@Composable
private fun shiftStatusLabel(status: ShiftStatus): String = stringResource(
    when (status) {
        ShiftStatus.PLANNED -> R.string.maintenance_shift_planned
        ShiftStatus.IN_PROGRESS -> R.string.maintenance_shift_in_progress
        ShiftStatus.CLOSED -> R.string.maintenance_shift_closed
        ShiftStatus.CANCELLED -> R.string.maintenance_shift_cancelled
        ShiftStatus.UNKNOWN -> R.string.maintenance_unknown
    },
)

@Composable
private fun taskStatusLabel(status: TaskStatus): String = stringResource(
    when (status) {
        TaskStatus.PENDING -> R.string.maintenance_task_pending
        TaskStatus.IN_PROGRESS -> R.string.maintenance_task_in_progress
        TaskStatus.COMPLETED -> R.string.maintenance_task_completed
        TaskStatus.CANCELLED -> R.string.maintenance_task_cancelled
        TaskStatus.UNKNOWN -> R.string.maintenance_unknown
    },
)

@Composable
private fun taskStatusColor(status: TaskStatus) = when (status) {
    TaskStatus.COMPLETED -> MaterialTheme.colorScheme.primary
    TaskStatus.IN_PROGRESS -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun resultLabel(result: CheckResult): String = stringResource(
    when (result) {
        CheckResult.OK -> R.string.maintenance_result_ok
        CheckResult.DEFECT -> R.string.maintenance_result_defect
        CheckResult.NOT_APPLICABLE -> R.string.maintenance_result_not_applicable
    },
)

@Composable
private fun severityLabel(severity: DefectSeverity): String = stringResource(
    when (severity) {
        DefectSeverity.LOW -> R.string.maintenance_severity_low
        DefectSeverity.MEDIUM -> R.string.maintenance_severity_medium
        DefectSeverity.HIGH -> R.string.maintenance_severity_high
        DefectSeverity.CRITICAL -> R.string.maintenance_severity_critical
    },
)

@Composable
private fun possessionLabel(full: Boolean?): String? = full?.let { stringResource(if (it) R.string.maintenance_possession_full else R.string.maintenance_possession_partial) }

internal fun formatDate(date: LocalDate?): String? = date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

internal fun formatInstant(instant: Instant): String =
    instant.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))

/** Un kp en km+m (`17+525`), como en las otras aplicaciones. */
internal fun formatKp(kp: BigDecimal?): String {
    kp ?: return ""
    val negative = kp.signum() < 0
    val abs = kp.abs()
    val km = abs.toBigInteger().divide(java.math.BigInteger.valueOf(1000))
    val metres = abs.subtract(BigDecimal(km).multiply(BigDecimal(1000))).stripTrailingZeros()
    val whole = metres.toBigInteger().toString().padStart(3, '0')
    val fraction = metres.remainder(BigDecimal.ONE).stripTrailingZeros().toPlainString().removePrefix("0").takeIf { it.startsWith(".") }.orEmpty()
    return "${if (negative) "-" else ""}$km+$whole$fraction"
}

internal fun kpRange(start: BigDecimal?, end: BigDecimal?): String? = when {
    start == null -> null
    end == null || end.compareTo(start) == 0 -> "KP ${formatKp(start)}"
    else -> "KP ${formatKp(start)} – ${formatKp(end)}"
}
