package com.alejandro.mtomobile.feature.production.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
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
import com.alejandro.mtomobile.feature.production.data.ProductionOutbox
import com.alejandro.mtomobile.feature.production.model.Option

/** El marco de un formulario de un parte: su barra, lo que el dispositivo no deja (un aviso) y volver al guardar. */
@Composable
private fun ReportForm(title: String, viewModel: ReportFormViewModel, onBack: () -> Unit, content: @Composable () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val refusal = rememberRefusalText()
    LaunchedEffect(viewModel) { viewModel.done.collect { onBack() } }
    LaunchedEffect(viewModel) { viewModel.refusals.collect { snackbar.showSnackbar(refusal(it)) } }
    Scaffold(topBar = { ProductionTopBar(title, onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
    }
}

@Composable
fun ReportPeopleScreen(onBack: () -> Unit, viewModel: ReportPeopleViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ReportForm(stringResource(R.string.production_section_people), viewModel, onBack) {
        PeopleFields(state, viewModel::onHours, viewModel::onRemove, viewModel::onAdd, viewModel::onSave)
    }
}

@Composable
internal fun PeopleFields(
    state: PeopleUiState,
    onHours: (String, String) -> Unit = { _, _ -> },
    onRemove: (String) -> Unit = {},
    onAdd: (Option) -> Unit = {},
    onSave: () -> Unit = {},
) {
    state.rows.forEach { row ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            OutlinedTextField(
                row.hours, { onHours(row.id, it) }, label = { Text(stringResource(R.string.production_field_hours)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.width(96.dp),
            )
            TextButton(onClick = { onRemove(row.id) }) { Text(stringResource(R.string.production_remove)) }
        }
    }
    state.problem?.let {
        Text(
            stringResource(if (it == PeopleProblem.EMPTY) R.string.production_rule_no_people else R.string.production_form_bad_hours),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
        )
    }
    Button(onClick = onSave, enabled = !state.loading, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_save)) }

    if (state.candidates.isNotEmpty()) {
        HorizontalDivider()
        // Solo quien figura en un equipo de construcción activo: es a quien el servicio admite.
        FieldTitle(stringResource(R.string.production_add_person))
        state.candidates.forEach { option ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(option.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { onAdd(option) }) { Text(stringResource(R.string.production_add)) }
            }
        }
    }
}

@Composable
fun ReportVehiclesScreen(onBack: () -> Unit, viewModel: ReportVehiclesViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ReportForm(stringResource(R.string.production_section_vehicles), viewModel, onBack) {
        if (state.options.isEmpty() && !state.loading) Text(stringResource(R.string.production_no_vehicles), style = MaterialTheme.typography.bodyMedium)
        state.options.forEach { option ->
            val checked = option.id in state.selected
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(value = checked, onValueChange = { viewModel.onToggle(option.id) }, role = Role.Checkbox).padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = checked, onCheckedChange = null)
                Text(option.label, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (state.tooMany) {
            Text(stringResource(R.string.production_rule_too_many_vehicles, ProductionOutbox.MAX_VEHICLES), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        // Sin ninguno también se guarda: un parte puede no llevar vehículos.
        Button(onClick = viewModel::onSave, enabled = !state.loading && !state.tooMany, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_save)) }
    }
}

@Composable
fun AddMaterialScreen(onBack: () -> Unit, viewModel: AddMaterialViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ReportForm(stringResource(R.string.production_add_material), viewModel, onBack) {
        FieldTitle(stringResource(R.string.production_field_material))
        val material = state.material
        if (material == null) {
            OutlinedTextField(state.search, viewModel::onSearch, label = { Text(stringResource(R.string.production_search_material)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (state.materials.isEmpty()) Text(stringResource(R.string.production_no_materials), style = MaterialTheme.typography.bodyMedium)
            state.materials.forEach { option -> Choice(option.label, selected = false) { viewModel.onMaterial(option) } }
            return@ReportForm
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(material.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { viewModel.onMaterial(null) }) { Text(stringResource(R.string.production_change)) }
        }

        FieldTitle(stringResource(R.string.production_field_warehouse))
        state.warehouses.forEach { option -> Choice(option.label, selected = option.id == state.warehouseId) { viewModel.onWarehouse(option.id) } }

        OutlinedTextField(
            state.quantity, viewModel::onQuantity, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(listOfNotNull(stringResource(R.string.production_field_quantity), material.unit).joinToString(" · ")) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        OutlinedTextField(state.notes, viewModel::onNotes, label = { Text(stringResource(R.string.production_section_notes)) }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.production_material_leaves_on_submit), style = MaterialTheme.typography.bodySmall)
        state.problem?.let {
            Text(
                stringResource(
                    when (it) {
                        MaterialProblem.NO_MATERIAL -> R.string.production_form_no_material
                        MaterialProblem.NO_WAREHOUSE -> R.string.production_form_no_warehouse
                        MaterialProblem.BAD_QUANTITY -> R.string.production_form_bad_quantity
                    },
                ),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
            )
        }
        Button(onClick = viewModel::onSave, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_save)) }
    }
}
