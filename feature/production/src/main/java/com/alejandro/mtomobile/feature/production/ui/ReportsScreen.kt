package com.alejandro.mtomobile.feature.production.ui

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
import androidx.compose.material3.Card
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.core.designsystem.MtoTheme
import com.alejandro.mtomobile.feature.production.R
import com.alejandro.mtomobile.feature.production.model.ReportStatus
import com.alejandro.mtomobile.feature.production.model.ReportSummary
import com.alejandro.mtomobile.feature.production.model.SyncStatus
import com.alejandro.mtomobile.feature.production.model.WorkShift
import com.alejandro.mtomobile.feature.production.model.formatQuantity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun ReportsScreen(
    onBack: () -> Unit,
    onOpenReport: (String) -> Unit,
    onNewReport: () -> Unit,
    onOpenProgress: () -> Unit = {},
    viewModel: ReportsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ReportsContent(state, onBack, viewModel::onRefresh, onOpenReport, onNewReport, onOpenProgress, viewModel::onOnlySubmitted)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReportsContent(
    state: ReportsUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenReport: (String) -> Unit,
    onNewReport: () -> Unit = {},
    onOpenProgress: () -> Unit = {},
    onOnlySubmitted: (Boolean) -> Unit = {},
) {
    Scaffold(
        floatingActionButton = {
            // Un parte nuevo se abre también sin cobertura: se guarda aquí y sale cuando haya red.
            if (state.canWrite) ExtendedFloatingActionButton(onClick = onNewReport) { Text(stringResource(R.string.production_new_report)) }
        },
        topBar = {
            ProductionTopBar(stringResource(R.string.production_reports_title), onBack) {
                TextButton(onClick = onOpenProgress) { Text(stringResource(R.string.production_progress_title), color = MaterialTheme.colorScheme.onPrimary) }
                TextButton(onClick = onRefresh, enabled = !state.sync.running) {
                    Text(stringResource(R.string.production_refresh), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SyncBar(state.sync, state.online)
            if (state.canSupervise) {
                // Quien supervisa: de un toque, solo lo que espera su revisión.
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = state.onlySubmitted, onValueChange = onOnlySubmitted, role = Role.Switch).padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.production_only_submitted), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = state.onlySubmitted, onCheckedChange = null)
                }
            }
            PullToRefreshBox(isRefreshing = state.sync.running, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                if (state.reports.isEmpty() && !state.loading) {
                    // Dentro de una lista para que el gesto de actualizar funcione también con la pantalla vacía.
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp)) {
                        item {
                            Text(
                                stringResource(
                                    if (state.sync.lastSyncedAt == null) R.string.production_reports_empty_never_synced else R.string.production_reports_empty,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.reports, key = { it.id }) { report -> ReportRow(report) { onOpenReport(report.id) } }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductionTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = { TextButton(onClick = onBack) { Text("←", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleLarge) } },
        actions = { actions() },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.primary,
            titleContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    )
}

/** De cuándo es lo que se ve: es lo primero que alguien sin cobertura necesita saber. */
@Composable
internal fun SyncBar(sync: SyncStatus, online: Boolean) {
    val last = sync.lastSyncedAt?.let { formatInstant(it) }
    val text = when {
        sync.running -> stringResource(R.string.production_sync_running)
        last == null -> stringResource(R.string.production_sync_never)
        !online -> stringResource(R.string.production_sync_offline, last)
        sync.lastError != null -> stringResource(R.string.production_sync_failed, sync.lastError) + " · " + stringResource(R.string.production_sync_last, last)
        else -> stringResource(R.string.production_sync_last, last)
    }
    val warn = !sync.running && (!online || sync.lastError != null || last == null)
    Surface(color = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ReportRow(report: ReportSummary, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                // Un parte creado aquí no tiene código hasta que el servicio se lo da.
                Text(report.code.ifEmpty { stringResource(R.string.production_report_unsent) }, style = MaterialTheme.typography.titleMedium)
                StatusBadge(report.status)
            }
            UnsyncedLine(report.pending, report.rejected)
            Text("${formatDate(report.date)} · ${shiftLabel(report.shift)} · ${report.teamLabel}", style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.production_summary_counts, report.entryCount, report.peopleCount, formatQuantity(report.personHours).ifEmpty { "0" }),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Lo que el servicio aún no tiene de un parte: es lo que alguien sin cobertura necesita ver de un vistazo. */
@Composable
internal fun UnsyncedLine(pending: Int, rejected: Int) {
    if (rejected > 0) {
        Text(pluralStringResource(R.plurals.production_changes_rejected, rejected, rejected), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (pending > 0) {
        Text(pluralStringResource(R.plurals.production_changes_pending, pending, pending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
    }
}

@Composable
internal fun StatusBadge(status: ReportStatus) {
    val (label, color) = when (status) {
        ReportStatus.DRAFT -> stringResource(R.string.production_status_draft) to MaterialTheme.colorScheme.outline
        ReportStatus.SUBMITTED -> stringResource(R.string.production_status_submitted) to Color(0xFF1C6FB5)
        ReportStatus.APPROVED -> stringResource(R.string.production_status_approved) to MaterialTheme.colorScheme.primary
        ReportStatus.UNKNOWN -> stringResource(R.string.production_unknown) to MaterialTheme.colorScheme.outline
    }
    Box(Modifier.padding(start = 8.dp)) {
        Surface(color = color.copy(alpha = 0.15f), shape = MaterialTheme.shapes.small) {
            Text(label, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp), color = color, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun shiftLabel(shift: WorkShift): String = stringResource(
    when (shift) {
        WorkShift.DAY -> R.string.production_shift_day
        WorkShift.NIGHT -> R.string.production_shift_night
        WorkShift.UNKNOWN -> R.string.production_unknown
    },
)

/** Fechas en el idioma y la zona del dispositivo. */
internal fun formatDate(date: LocalDate?): String = date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)).orEmpty()

internal fun formatInstant(instant: Instant): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(instant)

@Preview(showBackground = true)
@Composable
private fun ReportsPreview() {
    MtoTheme {
        ReportsContent(
            ReportsUiState(
                loading = false,
                reports = listOf(
                    ReportSummary("1", "PR-000012", LocalDate.of(2026, 12, 22), WorkShift.NIGHT, ReportStatus.DRAFT, "C1 · Catenaria 1", 5, 4, "32.5".toBigDecimal()),
                    ReportSummary("2", "PR-000011", LocalDate.of(2026, 12, 21), WorkShift.DAY, ReportStatus.APPROVED, "C1 · Catenaria 1", 9, 5, "40".toBigDecimal()),
                ),
                sync = SyncStatus(lastSyncedAt = Instant.parse("2026-12-22T18:00:00Z")),
                online = false,
            ),
            onBack = {}, onRefresh = {}, onOpenReport = {},
        )
    }
}
