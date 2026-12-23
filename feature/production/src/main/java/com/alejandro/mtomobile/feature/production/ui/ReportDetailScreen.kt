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
fun ReportDetailScreen(onBack: () -> Unit, viewModel: ReportDetailViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val title = (state as? ReportDetailUiState.Loaded)?.report?.summary?.code ?: stringResource(R.string.production_reports_title)
    Scaffold(topBar = { ProductionTopBar(title, onBack) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                ReportDetailUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                ReportDetailUiState.NotFound -> Text(stringResource(R.string.production_report_not_found), Modifier.align(Alignment.Center).padding(24.dp))
                is ReportDetailUiState.Loaded -> ReportDetailContent(current.report)
            }
        }
    }
}

@Composable
private fun ReportDetailContent(report: ReportDetail) {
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

        report.rejectionReason?.takeIf(String::isNotBlank)?.let {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.production_rejected_because, it), Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!report.detailLoaded) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.production_report_detail_pending), Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
            }
            return@Column
        }

        Section(stringResource(R.string.production_section_people), empty = report.people.isEmpty()) {
            report.people.forEach { person ->
                Line(left = "${person.name} · ${roleLabel(person.role)}", right = stringResource(R.string.production_hours, formatQuantity(person.hours).ifEmpty { "0" }))
            }
        }
        Section(stringResource(R.string.production_section_vehicles), empty = report.vehicles.isEmpty()) {
            report.vehicles.forEach { Line(left = it, right = null) }
        }
        Section(stringResource(R.string.production_section_entries), empty = report.entries.isEmpty()) {
            report.entries.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider()
                EntryLine(entry)
            }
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
            }
        }
        report.notes?.takeIf(String::isNotBlank)?.let { Section(stringResource(R.string.production_section_notes), empty = false) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        report.incidents?.takeIf(String::isNotBlank)?.let { Section(stringResource(R.string.production_section_incidents), empty = false) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
    }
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
private fun EntryLine(entry: ReportEntry) {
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
