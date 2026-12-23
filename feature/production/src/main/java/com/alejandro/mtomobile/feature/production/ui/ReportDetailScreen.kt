package com.alejandro.mtomobile.feature.production.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import com.alejandro.mtomobile.feature.production.data.LocalRuleException
import com.alejandro.mtomobile.feature.production.data.ProductionOutbox
import com.alejandro.mtomobile.feature.production.model.ChangeKind
import com.alejandro.mtomobile.feature.production.model.SyncProblem
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.feature.production.R
import com.alejandro.mtomobile.feature.production.model.EntryTarget
import com.alejandro.mtomobile.feature.production.model.MaterialStatus
import com.alejandro.mtomobile.feature.production.model.PersonRole
import com.alejandro.mtomobile.feature.production.model.ReportDetail
import com.alejandro.mtomobile.feature.production.model.ReportEntry
import com.alejandro.mtomobile.feature.production.model.formatKp
import com.alejandro.mtomobile.feature.production.model.formatQuantity

@Composable
fun ReportDetailScreen(
    onBack: () -> Unit,
    onAddEntries: (String) -> Unit,
    onEditPeople: (String) -> Unit = {},
    onEditVehicles: (String) -> Unit = {},
    onAddMaterial: (String) -> Unit = {},
    viewModel: ReportDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val loaded = state as? ReportDetailUiState.Loaded
    val title = loaded?.report?.summary?.code?.ifEmpty { stringResource(R.string.production_report_unsent) } ?: stringResource(R.string.production_reports_title)
    val snackbar = remember { SnackbarHostState() }
    val refusal = rememberRefusalText()
    LaunchedEffect(viewModel) { viewModel.refusals.collect { snackbar.showSnackbar(refusal(it)) } }

    Scaffold(topBar = { ProductionTopBar(title, onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                ReportDetailUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                ReportDetailUiState.NotFound -> Text(stringResource(R.string.production_report_not_found), Modifier.align(Alignment.Center).padding(24.dp))
                is ReportDetailUiState.Loaded -> ReportDetailContent(
                    report = current.report,
                    actions = ReportActions(
                        canEdit = current.canWrite && current.report.editable,
                        canAddMaterial = current.canAddMaterial && current.report.editable,
                        canReview = current.canSupervise && current.report.reviewable,
                        onApprove = viewModel::onApprove,
                        onReject = viewModel::onReject,
                        onAddEntries = { onAddEntries(viewModel.reportId) },
                        onEditPeople = { onEditPeople(viewModel.reportId) },
                        onEditVehicles = { onEditVehicles(viewModel.reportId) },
                        onAddMaterial = { onAddMaterial(viewModel.reportId) },
                        onRemoveMaterial = viewModel::onRemoveMaterial,
                        onRemoveEntry = viewModel::onRemoveEntry,
                        onSaveNotes = viewModel::onSaveNotes,
                        onSubmit = viewModel::onSubmit,
                        onDiscard = viewModel::onDiscard,
                        onRetry = viewModel::onRetry,
                    ),
                )
            }
        }
    }
}

/** Lo que la ficha deja hacer. Sin permiso, o fuera de borrador, [canEdit] es falso y nada de escribir se ofrece. */
internal data class ReportActions(
    val canEdit: Boolean = false,
    /** Además de poder editar, hace falta el catálogo del almacén en el dispositivo (`stock-read`). */
    val canAddMaterial: Boolean = false,
    /** Quien supervisa, sobre un parte enviado que el servicio ya tiene. */
    val canReview: Boolean = false,
    val onApprove: () -> Unit = {},
    val onReject: (String) -> Unit = {},
    val onEditPeople: () -> Unit = {},
    val onEditVehicles: () -> Unit = {},
    val onAddMaterial: () -> Unit = {},
    val onRemoveMaterial: (String) -> Unit = {},
    val onAddEntries: () -> Unit = {},
    val onRemoveEntry: (String) -> Unit = {},
    val onSaveNotes: (String, String) -> Unit = { _, _ -> },
    val onSubmit: () -> Unit = {},
    val onDiscard: (Long) -> Unit = {},
    val onRetry: (Long) -> Unit = {},
)

@Composable
internal fun rememberRefusalText(): (LocalRuleException.Rule) -> String {
    val texts = mapOf(
        LocalRuleException.Rule.DUPLICATE_REPORT to stringResource(R.string.production_rule_duplicate_report),
        LocalRuleException.Rule.UNKNOWN_TEAM to stringResource(R.string.production_rule_unknown_team),
        LocalRuleException.Rule.NOT_EDITABLE to stringResource(R.string.production_rule_not_editable),
        LocalRuleException.Rule.NOTHING_TO_RECORD to stringResource(R.string.production_form_no_elements),
        LocalRuleException.Rule.SYNCING to stringResource(R.string.production_rule_syncing),
        LocalRuleException.Rule.NO_PEOPLE to stringResource(R.string.production_rule_no_people),
        LocalRuleException.Rule.UNKNOWN_PERSON to stringResource(R.string.production_rule_unknown_person),
        LocalRuleException.Rule.TOO_MANY_VEHICLES to stringResource(R.string.production_rule_too_many_vehicles, ProductionOutbox.MAX_VEHICLES),
        LocalRuleException.Rule.UNKNOWN_MATERIAL to stringResource(R.string.production_rule_unknown_material),
        LocalRuleException.Rule.NOT_REMOVABLE to stringResource(R.string.production_rule_not_removable),
        LocalRuleException.Rule.NOT_REVIEWABLE to stringResource(R.string.production_rule_not_reviewable),
    )
    return { texts.getValue(it) }
}

@Composable
internal fun ReportDetailContent(report: ReportDetail, actions: ReportActions = ReportActions()) {
    var confirmSubmit by remember { mutableStateOf(false) }
    var editNotes by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ReportEntry?>(null) }
    var confirmApprove by remember { mutableStateOf(false) }
    var rejecting by remember { mutableStateOf(false) }

    if (confirmApprove) {
        AlertDialog(
            onDismissRequest = { confirmApprove = false },
            title = { Text(stringResource(R.string.production_approve_title)) },
            text = { Text(stringResource(R.string.production_approve_text)) },
            confirmButton = { TextButton(onClick = { confirmApprove = false; actions.onApprove() }) { Text(stringResource(R.string.production_approve)) } },
            dismissButton = { TextButton(onClick = { confirmApprove = false }) { Text(stringResource(R.string.production_cancel)) } },
        )
    }
    if (rejecting) {
        RejectDialog(onDismiss = { rejecting = false }) { reason ->
            rejecting = false
            actions.onReject(reason)
        }
    }

    if (confirmSubmit) {
        AlertDialog(
            onDismissRequest = { confirmSubmit = false },
            title = { Text(stringResource(R.string.production_submit_title)) },
            text = { Text(stringResource(R.string.production_submit_text)) },
            confirmButton = { TextButton(onClick = { confirmSubmit = false; actions.onSubmit() }) { Text(stringResource(R.string.production_submit)) } },
            dismissButton = { TextButton(onClick = { confirmSubmit = false }) { Text(stringResource(R.string.production_cancel)) } },
        )
    }
    removing?.let { entry ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.production_remove_entry_title)) },
            text = { Text(entry.activity) },
            confirmButton = { TextButton(onClick = { removing = null; actions.onRemoveEntry(entry.id) }) { Text(stringResource(R.string.production_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.production_cancel)) } },
        )
    }
    if (editNotes) {
        NotesDialog(report.notes.orEmpty(), report.incidents.orEmpty(), onDismiss = { editNotes = false }) { notes, incidents ->
            editNotes = false
            actions.onSaveNotes(notes, incidents)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${formatDate(report.summary.date)} · ${shiftLabel(report.summary.shift)}", style = MaterialTheme.typography.titleMedium)
            StatusBadge(report.summary.status)
        }
        Text(report.summary.teamLabel, style = MaterialTheme.typography.bodyLarge)
        report.packageLabel?.let { Text(stringResource(R.string.production_package, it), style = MaterialTheme.typography.bodyMedium) }

        // Lo que el servicio aún no tiene, y lo que dijo que no: arriba, antes que nada.
        if (report.submitting) {
            Notice(stringResource(R.string.production_submitting), MaterialTheme.colorScheme.tertiaryContainer)
        } else if (report.summary.pending > 0) {
            Notice(pluralStringResource(R.plurals.production_changes_pending, report.summary.pending, report.summary.pending), MaterialTheme.colorScheme.tertiaryContainer)
        }
        report.problems.forEach { problem -> ProblemCard(problem, actions) }

        report.rejectionReason?.takeIf(String::isNotBlank)?.let {
            Notice(stringResource(R.string.production_rejected_because, it), MaterialTheme.colorScheme.errorContainer)
        }
        if (!report.detailLoaded) {
            Notice(stringResource(R.string.production_report_detail_pending), MaterialTheme.colorScheme.secondaryContainer)
            return@Column
        }

        Section(stringResource(R.string.production_section_people), empty = report.people.isEmpty()) {
            report.people.forEach { person ->
                Line(left = "${person.name} · ${roleLabel(person.role)}", right = stringResource(R.string.production_hours, formatQuantity(person.hours).ifEmpty { "0" }))
            }
        }
        if (actions.canEdit) OutlinedButton(onClick = actions.onEditPeople, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_edit_people)) }
        Section(stringResource(R.string.production_section_vehicles), empty = report.vehicles.isEmpty()) {
            report.vehicles.forEach { Line(left = it, right = null) }
        }
        if (actions.canEdit) OutlinedButton(onClick = actions.onEditVehicles, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_edit_vehicles)) }
        Section(stringResource(R.string.production_section_entries), empty = report.entries.isEmpty()) {
            report.entries.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider()
                EntryLine(entry, onRemove = if (actions.canEdit) ({ removing = entry }) else null)
            }
        }
        if (actions.canEdit) {
            Button(onClick = actions.onAddEntries, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_add_entries)) }
        }
        Section(stringResource(R.string.production_section_materials), empty = report.materials.isEmpty()) {
            report.materials.forEach { material ->
                Line(left = material.label, right = listOf(formatQuantity(material.quantity), material.unit.orEmpty()).filter(String::isNotEmpty).joinToString(" "))
                val status = materialLabel(material.status) + material.error?.let { " · $it" }.orEmpty()
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (material.status == MaterialStatus.SYNCED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                if (material.pending) Text(stringResource(R.string.production_entry_pending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                // Solo lo que seguro no ha salido del almacén: lo que salió, o pudo salir, se queda.
                if (actions.canEdit && material.removable) TextButton(onClick = { actions.onRemoveMaterial(material.id) }) { Text(stringResource(R.string.production_remove)) }
            }
        }
        if (actions.canAddMaterial) OutlinedButton(onClick = actions.onAddMaterial, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_add_material)) }
        report.notes?.takeIf(String::isNotBlank)?.let { Section(stringResource(R.string.production_section_notes), empty = false) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        report.incidents?.takeIf(String::isNotBlank)?.let { Section(stringResource(R.string.production_section_incidents), empty = false) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        if (actions.canReview) {
            Button(onClick = { confirmApprove = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_approve)) }
            OutlinedButton(onClick = { rejecting = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_reject)) }
        }
        if (actions.canEdit) {
            OutlinedButton(onClick = { editNotes = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.production_edit_notes)) }
            // Con algo rechazado no se envía: iría sin lo que la persona cree que lleva.
            Button(onClick = { confirmSubmit = true }, enabled = report.problems.isEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.production_submit))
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

/** Un cambio que el servicio rechazó: qué era, por qué, y las dos salidas (descartarlo o volver a intentarlo). */
@Composable
private fun ProblemCard(problem: SyncProblem, actions: ReportActions) {
    val what = stringResource(
        when (problem.kind) {
            ChangeKind.CREATE_REPORT -> R.string.production_change_create
            ChangeKind.ADD_ENTRIES -> R.string.production_change_entries
            ChangeKind.SAVE_NOTES -> R.string.production_change_notes
            ChangeKind.DELETE_ENTRY -> R.string.production_change_remove
            ChangeKind.SUBMIT -> R.string.production_change_submit
            ChangeKind.REPLACE_PEOPLE -> R.string.production_change_people
            ChangeKind.REPLACE_VEHICLES -> R.string.production_change_vehicles
            ChangeKind.ADD_MATERIAL -> R.string.production_change_material
            ChangeKind.DELETE_MATERIAL -> R.string.production_change_remove_material
            ChangeKind.APPROVE -> R.string.production_change_approve
            ChangeKind.REJECT -> R.string.production_change_reject
            ChangeKind.UNKNOWN -> R.string.production_unknown
        },
    )
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.production_change_rejected, what), style = MaterialTheme.typography.titleSmall)
            Text(listOfNotNull(problem.message, problem.code).joinToString(" · ").ifEmpty { stringResource(R.string.production_unknown) }, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { actions.onDiscard(problem.operationId) }) { Text(stringResource(R.string.production_discard)) }
                TextButton(onClick = { actions.onRetry(problem.operationId) }) { Text(stringResource(R.string.production_retry)) }
            }
        }
    }
}

/** Rechazar pide su motivo: es lo que lee el equipo para corregir el parte. */
@Composable
private fun RejectDialog(onDismiss: () -> Unit, onReject: (String) -> Unit) {
    var reason by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.production_reject_title)) },
        text = {
            OutlinedTextField(
                reason, { if (it.length <= MAX_REASON) reason = it }, label = { Text(stringResource(R.string.production_reject_reason)) },
                supportingText = { Text(stringResource(R.string.production_reject_text)) }, minLines = 3, modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onReject(reason) }, enabled = reason.isNotBlank()) { Text(stringResource(R.string.production_reject)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.production_cancel)) } },
    )
}

private const val MAX_REASON = 500

@Composable
private fun NotesDialog(notes: String, incidents: String, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var notesText by rememberSaveable { mutableStateOf(notes) }
    var incidentsText by rememberSaveable { mutableStateOf(incidents) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.production_edit_notes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(notesText, { notesText = it }, label = { Text(stringResource(R.string.production_section_notes)) }, minLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(incidentsText, { incidentsText = it }, label = { Text(stringResource(R.string.production_section_incidents)) }, minLines = 3, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onSave(notesText, incidentsText) }) { Text(stringResource(R.string.production_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.production_cancel)) } },
    )
}

@Composable
private fun Section(title: String, empty: Boolean, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            if (empty) Text(stringResource(R.string.production_none), style = MaterialTheme.typography.bodyMedium) else content()
        }
    }
}

@Composable
private fun Line(left: String, right: String?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(left, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (right != null) Text(right, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun EntryLine(entry: ReportEntry, onRemove: (() -> Unit)? = null) {
    val target = when (val t = entry.target) {
        is EntryTarget.Element -> stringResource(R.string.production_element, t.code, formatKp(t.kp))
        is EntryTarget.WireRun ->
            if (t.fromKp != null && t.toKp != null) {
                stringResource(R.string.production_wire_run_stretch, t.code, formatKp(t.fromKp), formatKp(t.toKp))
            } else {
                stringResource(R.string.production_wire_run, t.code)
            }
        EntryTarget.None -> ""
    }
    val quantity = formatQuantity(entry.quantity).ifEmpty { "0" }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Line(left = entry.activity, right = stringResource(if (entry.inMetres) R.string.production_metres else R.string.production_units, quantity))
        val where = listOfNotNull(target.takeIf(String::isNotEmpty), entry.trackLabel?.let { stringResource(R.string.production_track, it) }).joinToString(" · ")
        if (where.isNotEmpty()) Text(where, style = MaterialTheme.typography.bodySmall)
        // El orden de montaje avisa y no bloquea: el aviso del servicio se enseña con la línea.
        entry.warning?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        entry.notes?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (entry.pending) Text(stringResource(R.string.production_entry_pending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        if (onRemove != null) TextButton(onClick = onRemove) { Text(stringResource(R.string.production_remove)) }
    }
}

@Composable
private fun roleLabel(role: PersonRole): String = stringResource(
    when (role) {
        PersonRole.LEADER -> R.string.production_role_leader
        PersonRole.LINEMAN -> R.string.production_role_lineman
        PersonRole.REINFORCEMENT -> R.string.production_role_reinforcement
        PersonRole.UNKNOWN -> R.string.production_unknown
    },
)

@Composable
private fun materialLabel(status: MaterialStatus): String = stringResource(
    when (status) {
        MaterialStatus.PENDING -> R.string.production_material_pending
        MaterialStatus.SYNCED -> R.string.production_material_synced
        MaterialStatus.FAILED -> R.string.production_material_failed
        MaterialStatus.REJECTED -> R.string.production_material_rejected
        MaterialStatus.UNKNOWN -> R.string.production_unknown
    },
)
