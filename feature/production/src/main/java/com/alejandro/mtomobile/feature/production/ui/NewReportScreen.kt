package com.alejandro.mtomobile.feature.production.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.feature.production.R
import com.alejandro.mtomobile.feature.production.model.WorkShift

/** Un parte nuevo: equipo, paquete, fecha y turno. Se crea en el dispositivo y sale cuando haya cobertura. */
@Composable
fun NewReportScreen(onBack: () -> Unit, onCreated: (String) -> Unit, viewModel: NewReportViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.created.collect(onCreated) }
    NewReportContent(state, onBack, viewModel::onTeam, viewModel::onPackage, viewModel::onShift, viewModel::onDateMoved, viewModel::onCreate)
}

@Composable
internal fun NewReportContent(
    state: NewReportUiState,
    onBack: () -> Unit = {},
    onTeam: (String) -> Unit = {},
    onPackage: (Long) -> Unit = {},
    onShift: (WorkShift) -> Unit = {},
    onDateMoved: (Long) -> Unit = {},
    onCreate: () -> Unit = {},
) {
    val refusal = rememberRefusalText()
    Scaffold(topBar = { ProductionTopBar(stringResource(R.string.production_new_report), onBack) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.teams.isEmpty()) {
                Text(stringResource(R.string.production_no_teams), style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            FieldTitle(stringResource(R.string.production_field_team))
            state.teams.forEach { team -> Choice(team.label, selected = team.id == state.teamId) { onTeam(team.id) } }

            state.team?.let { team ->
                FieldTitle(stringResource(R.string.production_field_package))
                if (team.packages.isEmpty()) Text(stringResource(R.string.production_team_without_package), style = MaterialTheme.typography.bodyMedium)
                team.packages.forEach { pkg -> Choice(pkg.label, selected = pkg.id == state.packageId) { onPackage(pkg.id) } }
            }

            FieldTitle(stringResource(R.string.production_field_date))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { onDateMoved(-1) }) { Text(stringResource(R.string.production_day_before)) }
                Text(formatDate(state.date), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { onDateMoved(1) }, enabled = state.date.isBefore(state.today)) { Text(stringResource(R.string.production_day_after)) }
            }

            FieldTitle(stringResource(R.string.production_field_shift))
            listOf(WorkShift.DAY, WorkShift.NIGHT).forEach { shift -> Choice(shiftLabel(shift), selected = shift == state.shift) { onShift(shift) } }

            state.problem?.let { Text(refusal(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Button(onClick = onCreate, enabled = state.canCreate, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_create_report)) }
        }
    }
}

@Composable
internal fun FieldTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

/** Una opción de entre varias: la fila entera se pulsa, que con guantes es más fácil que acertar al círculo. */
@Composable
internal fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
