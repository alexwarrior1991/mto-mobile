package com.alejandro.mtomobile.feature.production.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.feature.production.R
import com.alejandro.mtomobile.feature.production.model.formatKp
import com.alejandro.mtomobile.feature.production.model.formatQuantity

/**
 * Registrar avance: una actividad, una vía del paquete del parte y, según sobre qué se mide, varios
 * elementos de una vez o unos metros de un cantón. Todo sale de lo que hay en el dispositivo.
 */
@Composable
fun AddEntriesScreen(onBack: () -> Unit, viewModel: AddEntriesViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val refusal = rememberRefusalText()
    LaunchedEffect(viewModel) { viewModel.done.collect { onBack() } }
    LaunchedEffect(viewModel) { viewModel.refusals.collect { snackbar.showSnackbar(refusal(it)) } }
    AddEntriesContent(
        state, snackbar, onBack,
        EntryFormActions(
            viewModel::onActivity, viewModel::onTrack, viewModel::onElementToggled, viewModel::onAllElements, viewModel::onWireRun,
            viewModel::onMetres, viewModel::onFromKp, viewModel::onToKp, viewModel::onNotes, viewModel::onSave,
        ),
    )
}

internal data class EntryFormActions(
    val onActivity: (String) -> Unit = {},
    val onTrack: (Long) -> Unit = {},
    val onElementToggled: (String) -> Unit = {},
    val onAllElements: (Boolean) -> Unit = {},
    val onWireRun: (String) -> Unit = {},
    val onMetres: (String) -> Unit = {},
    val onFromKp: (String) -> Unit = {},
    val onToKp: (String) -> Unit = {},
    val onNotes: (String) -> Unit = {},
    val onSave: () -> Unit = {},
)

@Composable
internal fun AddEntriesContent(
    state: AddEntriesUiState,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onBack: () -> Unit = {},
    actions: EntryFormActions = EntryFormActions(),
) {
    val activity = state.activity
    Scaffold(topBar = { ProductionTopBar(stringResource(R.string.production_add_entries), onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FieldTitle(stringResource(R.string.production_field_activity))
            if (activity == null) {
                state.activities.forEach { option -> Choice(option.name, selected = false) { actions.onActivity(option.code) } }
                if (state.activities.isEmpty() && !state.loading) Text(stringResource(R.string.production_none))
                return@Column
            }
            // Elegida la actividad, la lista se recoge: lo que sigue cabe en la pantalla.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(activity.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { actions.onActivity("") }) { Text(stringResource(R.string.production_change)) }
            }

            FieldTitle(stringResource(R.string.production_field_track))
            if (state.tracks.isEmpty()) Text(stringResource(R.string.production_no_tracks), style = MaterialTheme.typography.bodyMedium)
            state.tracks.forEach { track -> Choice(track.label, selected = track.id == state.trackId) { actions.onTrack(track.id) } }

            if (state.trackId != null) {
                if (activity.onWireRuns) WireRunFields(state, actions) else ElementFields(state, actions)
                OutlinedTextField(state.notes, actions.onNotes, label = { Text(stringResource(R.string.production_section_notes)) }, modifier = Modifier.fillMaxWidth())
                state.problem?.let { Text(problemText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Button(onClick = actions.onSave, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_save)) }
            }
        }
    }
}

@Composable
private fun ElementFields(state: AddEntriesUiState, actions: EntryFormActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.production_elements_selected, state.selectedElements.size, state.elements.size),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f),
        )
        if (state.elements.isNotEmpty()) {
            val all = state.selectedElements.size == state.elements.size
            TextButton(onClick = { actions.onAllElements(!all) }) { Text(stringResource(if (all) R.string.production_select_none else R.string.production_select_all)) }
        }
    }
    if (state.elements.isEmpty()) Text(stringResource(R.string.production_no_elements), style = MaterialTheme.typography.bodyMedium)
    // En el orden físico de la vía, que es como se recorre.
    state.elements.forEach { element ->
        val checked = element.id in state.selectedElements
        Row(
            modifier = Modifier.fillMaxWidth().toggleable(value = checked, onValueChange = { actions.onElementToggled(element.id) }, role = Role.Checkbox).padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(checked = checked, onCheckedChange = null)
            Text(stringResource(R.string.production_element, element.code, formatKp(element.kp)), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun WireRunFields(state: AddEntriesUiState, actions: EntryFormActions) {
    FieldTitle(stringResource(R.string.production_field_wire_run))
    if (state.wireRuns.isEmpty()) Text(stringResource(R.string.production_no_wire_runs), style = MaterialTheme.typography.bodyMedium)
    state.wireRuns.forEach { run ->
        val label = stringResource(R.string.production_wire_run_option, run.code, formatKp(run.startKp), formatKp(run.endKp), formatQuantity(run.lengthM).ifEmpty { "?" })
        Choice(label, selected = run.id == state.wireRunId) { actions.onWireRun(run.id) }
    }
    val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    OutlinedTextField(
        state.metres, actions.onMetres, label = { Text(stringResource(R.string.production_field_metres)) },
        supportingText = { Text(stringResource(R.string.production_field_metres_hint)) }, keyboardOptions = decimal, singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Un KP puede ser negativo (antes del origen de la kilometración): el teclado de texto deja el signo.
        OutlinedTextField(state.fromKp, actions.onFromKp, label = { Text(stringResource(R.string.production_field_from_kp)) }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(state.toKp, actions.onToKp, label = { Text(stringResource(R.string.production_field_to_kp)) }, singleLine = true, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun problemText(problem: EntryFormProblem): String = stringResource(
    when (problem) {
        EntryFormProblem.NO_ELEMENTS -> R.string.production_form_no_elements
        EntryFormProblem.NO_WIRE_RUN -> R.string.production_form_no_wire_run
        EntryFormProblem.BAD_METRES -> R.string.production_form_bad_metres
        EntryFormProblem.NO_METRES -> R.string.production_form_no_metres
        EntryFormProblem.BAD_KP -> R.string.production_form_bad_kp
        EntryFormProblem.HALF_STRETCH -> R.string.production_form_half_stretch
        EntryFormProblem.SAME_KP -> R.string.production_form_same_kp
    },
)
