package com.alejandro.mtomobile.feature.production.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.feature.production.R
import com.alejandro.mtomobile.feature.production.model.ActivityProgress
import com.alejandro.mtomobile.feature.production.model.CellState
import com.alejandro.mtomobile.feature.production.model.StripGroup
import com.alejandro.mtomobile.feature.production.model.StripRow
import com.alejandro.mtomobile.feature.production.model.TrackProgress
import com.alejandro.mtomobile.feature.production.model.TrackStrip
import com.alejandro.mtomobile.feature.production.model.WireRunProgress
import com.alejandro.mtomobile.feature.production.model.formatKp
import com.alejandro.mtomobile.feature.production.model.formatQuantity
import java.math.BigDecimal
import java.math.RoundingMode

/** El avance de cada vía. Las cifras son las del servicio: aquí solo se pintan. */
@Composable
fun ProgressScreen(onBack: () -> Unit, onOpenTrack: (Long) -> Unit, viewModel: ProgressViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            ProductionTopBar(stringResource(R.string.production_progress_title), onBack) {
                TextButton(onClick = viewModel::onRefresh, enabled = !state.sync.running) {
                    Text(stringResource(R.string.production_refresh), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SyncBar(state.sync, state.online)
            if (state.tracks.isEmpty() && !state.loading) {
                Text(stringResource(R.string.production_progress_empty), Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.tracks, key = { it.trackId }) { track -> TrackCard(track) { onOpenTrack(track.trackId) } }
            }
        }
    }
}

@Composable
private fun TrackCard(track: TrackProgress, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(track.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(percent(track.ratio), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            track.packageLabel?.let { Text(stringResource(R.string.production_package, it), style = MaterialTheme.typography.bodySmall) }
            RatioBar(track.ratio)
        }
    }
}

/** La tira de una vía: lo hecho de cada actividad, elemento a elemento en su orden físico, y los metros de cada cantón. */
@Composable
fun TrackProgressScreen(onBack: () -> Unit, viewModel: TrackProgressViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            ProductionTopBar(state.track?.label?.let { stringResource(R.string.production_track, it) } ?: stringResource(R.string.production_progress_title), onBack) {
                TextButton(onClick = viewModel::onRefresh, enabled = !state.refreshing) {
                    Text(stringResource(R.string.production_refresh), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) { TrackProgressContent(state) }
    }
}

@Composable
internal fun TrackProgressContent(state: TrackProgressUiState) {
    val strip = state.strip
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            strip != null -> {
                // De cuándo es lo que se ve: sin cobertura es lo primero que hay que saber.
                val at = formatInstant(strip.fetchedAt)
                Text(
                    stringResource(if (state.stale) R.string.production_sync_offline else R.string.production_sync_last, at),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StripContent(strip)
            }
            state.refreshing || state.loading -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            else -> {
                Text(stringResource(R.string.production_strip_unavailable), style = MaterialTheme.typography.bodyLarge)
                // Sin la tira, al menos el resumen de la vía, que sí está en el dispositivo.
                state.track?.activities?.forEach { ActivityLine(it) }
            }
        }
    }
}

@Composable
private fun StripContent(strip: TrackStrip) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.production_progress_total), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(percent(strip.ratio), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
    RatioBar(strip.ratio)
    strip.activities.forEach { ActivityLine(it) }

    if (strip.groups.any { it.rows.isNotEmpty() }) Legend()
    strip.groups.filter { it.rows.isNotEmpty() }.forEach { group -> StripGroupCard(group) }

    if (strip.wireRuns.isNotEmpty()) {
        FieldTitle(stringResource(R.string.production_wire_runs))
        strip.wireRuns.forEach { WireRunCard(it) }
    }
}

@Composable
private fun ActivityLine(activity: ActivityProgress) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row {
            Text(activity.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            val unit = if (activity.inMetres) R.string.production_metres else R.string.production_units
            Text(
                stringResource(R.string.production_done_of, formatQuantity(activity.done).ifEmpty { "0" }, stringResource(unit, formatQuantity(activity.total).ifEmpty { "0" })),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        RatioBar(activity.ratio)
    }
}

@Composable
private fun StripGroupCard(group: StripGroup) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${elementTypeLabel(group.type)} · ${group.count}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.production_strip_range, group.first, group.last), style = MaterialTheme.typography.bodySmall)
            // Todas las filas del tipo se desplazan juntas: la misma columna es el mismo elemento.
            Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                group.rows.forEach { row ->
                    Text(row.activity.name, style = MaterialTheme.typography.bodySmall)
                    StripCanvas(row)
                }
            }
        }
    }
}

/** Una fila de la tira dibujada de una vez (cientos de elementos): una casilla por elemento; sin casilla, la actividad no le aplica. */
@Composable
private fun StripCanvas(row: StripRow) {
    val done = MaterialTheme.colorScheme.primary
    val draft = MaterialTheme.colorScheme.tertiary
    val pending = MaterialTheme.colorScheme.outlineVariant
    val summary = stringResource(
        R.string.production_strip_row_summary, row.activity.name,
        row.cells.count { it?.counts == true }, row.cells.count { it == CellState.DRAFT }, row.cells.count { it == CellState.PENDING },
    ) + row.cells.count { it == CellState.MANUAL }.let { manual -> if (manual > 0) " · " + stringResource(R.string.production_strip_row_manual, manual) else "" }
    val mark = MaterialTheme.colorScheme.onPrimary
    Canvas(Modifier.width(CELL * row.cells.size).height(CELL).semantics { contentDescription = summary }) {
        val side = CELL.toPx()
        val gap = 2.dp.toPx()
        row.cells.forEachIndexed { index, state ->
            val color = when (state) {
                CellState.DONE, CellState.MANUAL -> done
                CellState.DRAFT -> draft
                CellState.PENDING -> pending
                null -> return@forEachIndexed
            }
            drawRect(color, topLeft = Offset(index * side, 0f), size = Size(side - gap, side - gap))
            // Puesta a mano: hecha, con su punto.
            if (state == CellState.MANUAL) drawCircle(mark, (side - gap) / 5f, Offset(index * side + (side - gap) / 2f, (side - gap) / 2f))
        }
    }
}

@Composable
private fun Legend() {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        LegendItem(MaterialTheme.colorScheme.primary, stringResource(R.string.production_cell_done))
        LegendItem(MaterialTheme.colorScheme.primary, stringResource(R.string.production_cell_manual), MaterialTheme.colorScheme.onPrimary)
        LegendItem(MaterialTheme.colorScheme.tertiary, stringResource(R.string.production_cell_draft))
        LegendItem(MaterialTheme.colorScheme.outlineVariant, stringResource(R.string.production_cell_pending))
    }
}

@Composable
private fun LegendItem(color: Color, label: String, mark: Color? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.size(12.dp)) {
            drawRect(color)
            if (mark != null) drawCircle(mark, size.minDimension / 5f)
        }
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun WireRunCard(run: WireRunProgress) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.production_wire_run_option, run.code, formatKp(run.startKp), formatKp(run.endKp), formatQuantity(run.lengthM).ifEmpty { "?" }),
                style = MaterialTheme.typography.titleSmall,
            )
            if (run.metres.isEmpty()) Text(stringResource(R.string.production_none), style = MaterialTheme.typography.bodySmall)
            run.metres.forEach { metres ->
                Row {
                    Text(metres.activity, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.production_metres, formatQuantity(metres.done).ifEmpty { "0" }), style = MaterialTheme.typography.bodyMedium)
                }
                if (metres.manual.signum() > 0) {
                    Text(stringResource(R.string.production_metres_manual, formatQuantity(metres.manual)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (metres.draft.signum() > 0) {
                    Text(
                        stringResource(R.string.production_metres_in_draft, formatQuantity(metres.draft)),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun RatioBar(ratio: BigDecimal?) {
    LinearProgressIndicator(progress = { (ratio ?: BigDecimal.ZERO).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun elementTypeLabel(type: String): String = when (type) {
    "PROFILE" -> stringResource(R.string.production_type_profile)
    "CANTILEVER" -> stringResource(R.string.production_type_cantilever)
    "DISCONNECTOR" -> stringResource(R.string.production_type_disconnector)
    "SECTION_INSULATOR" -> stringResource(R.string.production_type_section_insulator)
    // Un tipo que esta versión no conoce se dice como llega.
    else -> type
}

/** El avance llega como fracción (`0.4500`) y solo se pinta como porcentaje. */
internal fun percent(ratio: BigDecimal?): String = "${(ratio ?: BigDecimal.ZERO).multiply(BigDecimal(100)).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()} %"

private val CELL = 14.dp
