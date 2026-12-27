package com.alejandro.mtomobile.feature.infrastructure

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.core.database.InfraSummary
import com.alejandro.mtomobile.core.designsystem.MtoFieldTitle
import com.alejandro.mtomobile.core.designsystem.MtoStatusBar
import com.alejandro.mtomobile.core.designsystem.MtoTopBar

/*
 * Las pantallas de la consulta de infraestructura. Son de solo lectura y pintan lo que hay en el dispositivo.
 * Se adaptan al ancho: las listas son rejillas que ganan columnas en una tableta, y la ficha de un perfil pone
 * el dibujo junto a los datos cuando hay sitio.
 */

/** A dónde lleva abrir un maestro desde cualquier lista. */
typealias OpenInfra = (kind: String, id: Long) -> Unit

private val CARD_MIN_WIDTH = 300.dp
private val WIDE = 840.dp

/* Piezas comunes. */

@Composable
private fun kindLabel(kind: String): String = stringResource(
    when (kind) {
        InfraKind.PACKAGES -> R.string.infra_kind_package
        InfraKind.STATIONS -> R.string.infra_kind_station
        InfraKind.TRACKS -> R.string.infra_kind_track
        InfraKind.PROFILES -> R.string.infra_kind_profile
        InfraKind.DISCONNECTORS -> R.string.infra_kind_disconnector
        InfraKind.INSULATORS -> R.string.infra_kind_insulator
        else -> R.string.infra_kind_access_point
    },
)

/** Un valor de un enumerado del servicio con su nombre; el que no se conoce, tal cual. */
@Composable
private fun enumLabel(value: String?): String = when (value) {
    null, "" -> ""
    "IN_TRACK" -> stringResource(R.string.infra_enum_in_track)
    "TRACK_CONNECTION" -> stringResource(R.string.infra_enum_track_connection)
    "PREPARED_ACCESS" -> stringResource(R.string.infra_enum_prepared_access)
    "LEVEL_CROSSING" -> stringResource(R.string.infra_enum_level_crossing)
    "DEPOT" -> stringResource(R.string.infra_enum_depot)
    "LEFT" -> stringResource(R.string.infra_enum_left)
    "RIGHT" -> stringResource(R.string.infra_enum_right)
    "BOTH" -> stringResource(R.string.infra_enum_both)
    "MOTOR" -> stringResource(R.string.infra_enum_motor)
    "MANUAL" -> stringResource(R.string.infra_enum_manual)
    else -> value
}

@Composable
private fun yesNo(value: Boolean?): String = when (value) {
    null -> ""
    true -> stringResource(R.string.infra_yes)
    false -> stringResource(R.string.infra_no)
}

@Composable
private fun Pill(text: String, container: Color = MaterialTheme.colorScheme.secondaryContainer, content: Color = MaterialTheme.colorScheme.onSecondaryContainer) {
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(50)) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

/** Un maestro en una lista: su nombre, lo que lo acompaña y, a la derecha, su KP o su clase. La tarjeta entera se pulsa. */
@Composable
private fun ItemCard(row: InfraSummary, onOpen: OpenInfra, meta: String? = null, showKind: Boolean = false) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onOpen(row.kind, row.id) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val detail = listOfNotNull(row.detail?.let { enumLabel(it) }, meta).joinToString(" · ")
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showKind) Pill(kindLabel(row.kind))
                if (!row.kp.isNullOrBlank()) Text(formatKp(row.kp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (!row.enabled) Pill(stringResource(R.string.infra_disabled), MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

/** Un dato con su nombre. Sin valor, una raya: se ve que el campo existe y está vacío. */
@Composable
private fun Fact(label: String, value: String?, modifier: Modifier = Modifier) {
    Column(modifier.widthIn(min = 132.dp).padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        Text(value?.takeIf(String::isNotBlank) ?: "—", style = MaterialTheme.typography.bodyLarge)
    }
}

/** Una tarjeta de datos: los que caben por fila, según el ancho. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FactsCard(title: String, facts: List<Pair<String, String?>>, modifier: Modifier = Modifier, accent: Color? = null, badge: String? = null) {
    OutlinedCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (badge != null && accent != null) {
                    Surface(color = accent, contentColor = Color.White, shape = CircleShape, modifier = Modifier.size(22.dp)) {
                        Box(contentAlignment = Alignment.Center) { Text(badge, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                    }
                }
                Text(title, style = MaterialTheme.typography.titleSmall, color = accent ?: MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                facts.forEach { (label, value) -> Fact(label, value) }
            }
        }
    }
}

private fun LazyGridScope.full(key: Any? = null, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

private fun LazyGridScope.section(title: Int, count: Int) = full { SectionHeader(stringResource(title), count) }

@Composable
private fun SectionHeader(title: String, count: Int) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MtoFieldTitle(title)
        Pill("$count")
    }
}

@Composable
private fun Message(text: String) {
    Text(text, Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
}

/** De cuándo es lo que se ve. */
@Composable
private fun FreshnessBar(freshness: InfraFreshness) {
    if (freshness.running) LinearProgressIndicator(Modifier.fillMaxWidth())
    val text = when {
        freshness.running -> stringResource(R.string.infra_syncing)
        freshness.syncedAt == null -> stringResource(R.string.infra_never_synced)
        else -> stringResource(R.string.infra_synced, DateUtils.getRelativeTimeSpanString(freshness.syncedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString())
    }
    MtoStatusBar(if (freshness.error != null && !freshness.running) stringResource(R.string.infra_sync_failed, text) else text, warn = freshness.error != null && !freshness.running)
}

/**
 * Lo de un paquete (perfiles, seccionadores, aisladores y accesos) se baja cuando la persona lo pide: aquí se ve
 * si está, de cuándo es o por dónde va, y se pide.
 */
@Composable
internal fun PackageDownloadCard(name: String, download: PackageDownload, onDownload: () -> Unit, modifier: Modifier = Modifier, onRemove: (() -> Unit)? = null) {
    OutlinedCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val progress = download.progress
            when {
                download.busy -> {
                    Text(
                        if (progress != null && progress.total > 0) stringResource(R.string.infra_download_progress, name, progress.loaded, progress.total)
                        else stringResource(R.string.infra_download_waiting, name),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (progress != null && progress.total > 0) {
                        LinearProgressIndicator(progress = { (progress.loaded.toFloat() / progress.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                download.syncedAt != null -> {
                    Text(
                        stringResource(R.string.infra_download_done, name, DateUtils.getRelativeTimeSpanString(download.syncedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDownload) { Text(stringResource(R.string.infra_download_again)) }
                        if (onRemove != null) TextButton(onClick = onRemove) { Text(stringResource(R.string.infra_download_remove)) }
                    }
                }
                else -> {
                    Text(stringResource(R.string.infra_download_missing, name), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onDownload) { Text(stringResource(R.string.infra_download, name)) }
                }
            }
            if (!download.busy && download.error != null) {
                Text(
                    stringResource(R.string.infra_download_failed, if (download.error == InfrastructureSynchronizer.NO_ANSWER) stringResource(R.string.infra_no_answer) else download.error),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** Cómo está un paquete, en una línea, para su tarjeta de la lista. */
@Composable
private fun downloadLabel(download: PackageDownload?): String = when {
    download?.busy == true -> download.progress?.takeIf { it.total > 0 }?.let { stringResource(R.string.infra_download_short_progress, it.loaded, it.total) } ?: stringResource(R.string.infra_download_short_busy)
    download?.downloaded == true -> stringResource(R.string.infra_download_short_done)
    else -> stringResource(R.string.infra_download_short_missing)
}

/* La entrada: buscar, o recorrer paquetes, estaciones y vías. */

@Composable
fun InfrastructureScreen(onBack: () -> Unit, onOpen: OpenInfra, onOpenMap: () -> Unit = {}, viewModel: InfraHomeViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            MtoTopBar(stringResource(R.string.infra_title), stringResource(R.string.infra_back), onBack) {
                if (state.allowed) TextButton(onClick = onOpenMap) { Text(stringResource(R.string.infra_map_open), color = MaterialTheme.colorScheme.onPrimary) }
                TextButton(onClick = viewModel::onRefresh, enabled = !state.freshness.running) {
                    Text(stringResource(R.string.infra_refresh), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        },
    ) { padding ->
        InfrastructureContent(state, viewModel::onQuery, viewModel::onTab, viewModel::onRefresh, onOpen, Modifier.padding(padding), viewModel::onDownload)
    }
}

@Composable
internal fun InfrastructureContent(
    state: InfraHomeUiState,
    onQuery: (String) -> Unit = {},
    onTab: (InfraTab) -> Unit = {},
    onRefresh: () -> Unit = {},
    onOpen: OpenInfra = { _, _ -> },
    modifier: Modifier = Modifier,
    onDownload: (Long) -> Unit = {},
) {
    Column(modifier.fillMaxSize()) {
        if (state.loading) return@Column
        if (!state.allowed) {
            Message(stringResource(R.string.infra_not_allowed))
            return@Column
        }
        FreshnessBar(state.freshness)
        if (state.empty) {
            Message(stringResource(if (state.freshness.running) R.string.infra_first_sync else R.string.infra_empty))
            if (!state.freshness.running) Button(onClick = onRefresh, modifier = Modifier.padding(horizontal = 24.dp)) { Text(stringResource(R.string.infra_refresh)) }
            return@Column
        }
        OutlinedTextField(
            value = state.query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            singleLine = true,
            label = { Text(stringResource(R.string.infra_search)) },
            trailingIcon = { if (state.query.isNotEmpty()) TextButton(onClick = { onQuery("") }) { Text(stringResource(R.string.infra_clear)) } },
        )
        val results = state.results
        if (results != null) {
            LazyVerticalGrid(GridCells.Adaptive(CARD_MIN_WIDTH), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                full { Text(pluralStringResource(R.plurals.infra_results, results.size, results.size), style = MaterialTheme.typography.bodySmall) }
                items(results, key = { "${it.kind}:${it.id}" }) { row -> ItemCard(row, onOpen, meta = state.names.track(row.trackId) ?: state.names.station(row.stationId), showKind = true) }
            }
            return@Column
        }
        val tabs = listOf(
            Triple(InfraTab.TRACKS, R.string.infra_tab_tracks, state.tracks),
            Triple(InfraTab.STATIONS, R.string.infra_tab_stations, state.stations),
            Triple(InfraTab.PACKAGES, R.string.infra_tab_packages, state.packages),
        )
        if (state.nothingDownloaded) {
            // Con un solo paquete no hay nada que elegir: se ofrece directamente.
            val only = state.packages.singleOrNull()
            if (only != null) {
                PackageDownloadCard(only.name, PackageDownload(), { onDownload(only.id) }, Modifier.padding(horizontal = 16.dp))
            } else {
                Text(stringResource(R.string.infra_download_hint), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        PrimaryScrollableTabRow(selectedTabIndex = tabs.indexOfFirst { it.first == state.tab }.coerceAtLeast(0), edgePadding = 8.dp) {
            tabs.forEach { (tab, title, rows) ->
                Tab(selected = state.tab == tab, onClick = { onTab(tab) }, text = { Text("${stringResource(title)} (${rows.size})") })
            }
        }
        val rows = tabs.first { it.first == state.tab }.third
        LazyVerticalGrid(GridCells.Adaptive(CARD_MIN_WIDTH), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = { it.id }) { row ->
                ItemCard(row, onOpen, meta = if (row.kind == InfraKind.PACKAGES) downloadLabel(state.downloads[row.id]) else state.names.packageOf(row.packageId))
            }
        }
    }
}

/* Un paquete de ejecución. */

@Composable
fun InfraPackageScreen(onBack: () -> Unit, onOpen: OpenInfra, viewModel: InfraPackageViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(topBar = { MtoTopBar(state.data?.name ?: stringResource(R.string.infra_kind_package), stringResource(R.string.infra_back), onBack) }) { padding ->
        val data = state.data
        if (state.loading) return@Scaffold
        if (data == null) {
            Message(stringResource(R.string.infra_missing))
            return@Scaffold
        }
        LazyVerticalGrid(GridCells.Adaptive(CARD_MIN_WIDTH), Modifier.padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            full {
                FactsCard(
                    stringResource(R.string.infra_kind_package),
                    listOf(
                        stringResource(R.string.infra_field_start) to data.startDate,
                        stringResource(R.string.infra_field_end) to data.endDate,
                        stringResource(R.string.infra_field_length) to data.length?.let { "$it m" },
                        stringResource(R.string.infra_field_enabled) to yesNo(data.enabled),
                        stringResource(R.string.infra_tab_profiles) to if (state.download.downloaded) "${state.profiles}" else null,
                    ),
                )
            }
            full { PackageDownloadCard(data.name.orEmpty(), state.download, viewModel::onDownload, onRemove = viewModel::onRemove) }
            section(R.string.infra_tab_stations, state.stations.size)
            items(state.stations, key = { "s${it.id}" }) { ItemCard(it, onOpen) }
            section(R.string.infra_tab_tracks, state.tracks.size)
            items(state.tracks, key = { "t${it.id}" }) { ItemCard(it, onOpen) }
        }
    }
}

/* Una estación. */

@Composable
fun InfraStationScreen(onBack: () -> Unit, onOpen: OpenInfra, viewModel: InfraStationViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(topBar = { MtoTopBar(state.data?.name ?: stringResource(R.string.infra_kind_station), stringResource(R.string.infra_back), onBack) }) { padding ->
        val data = state.data
        if (state.loading) return@Scaffold
        if (data == null) {
            Message(stringResource(R.string.infra_missing))
            return@Scaffold
        }
        LazyVerticalGrid(GridCells.Adaptive(CARD_MIN_WIDTH), Modifier.padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            full {
                FactsCard(
                    stringResource(R.string.infra_kind_station),
                    listOf(
                        stringResource(R.string.infra_field_code) to data.name,
                        stringResource(R.string.infra_field_full_name) to data.fullName,
                        stringResource(R.string.infra_kind_package) to state.names.packageOf(data.executionPackageId),
                    ),
                )
            }
            if (data.executionPackageId != null && (!state.download.downloaded || state.download.busy)) {
                full { PackageDownloadCard(state.names.packageOf(data.executionPackageId).orEmpty(), state.download, viewModel::onDownload) }
            }
            section(R.string.infra_tab_tracks, state.tracks.size)
            items(state.tracks, key = { "t${it.id}" }) { ItemCard(it, onOpen) }
            section(R.string.infra_tab_disconnectors, state.disconnectors.size)
            items(state.disconnectors, key = { "d${it.id}" }) { ItemCard(it, onOpen, meta = state.names.track(it.trackId)) }
            section(R.string.infra_tab_insulators, state.insulators.size)
            items(state.insulators, key = { "i${it.id}" }) { ItemCard(it, onOpen, meta = state.names.track(it.trackId)) }
            section(R.string.infra_tab_access_points, state.accessPoints.size)
            items(state.accessPoints, key = { "a${it.id}" }) { ItemCard(it, onOpen, meta = state.names.track(it.trackId)) }
        }
    }
}

/* Una vía: sus datos, su esquema y lo que hay en ella. */

@Composable
fun InfraTrackScreen(onBack: () -> Unit, onOpen: OpenInfra, viewModel: InfraTrackViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(topBar = { MtoTopBar(state.data?.name ?: stringResource(R.string.infra_kind_track), stringResource(R.string.infra_back), onBack) }) { padding ->
        if (state.loading) return@Scaffold
        if (state.data == null) {
            Message(stringResource(R.string.infra_missing))
            return@Scaffold
        }
        InfraTrackContent(state, viewModel::onTab, onOpen, Modifier.padding(padding), viewModel::onDownload)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InfraTrackContent(
    state: InfraTrackUiState,
    onTab: (TrackTab) -> Unit = {},
    onOpen: OpenInfra = { _, _ -> },
    modifier: Modifier = Modifier,
    onDownload: () -> Unit = {},
) {
    val data = state.data ?: return
    val tabs = listOf(
        Triple(TrackTab.PROFILES, R.string.infra_tab_profiles, state.profiles),
        Triple(TrackTab.DISCONNECTORS, R.string.infra_tab_disconnectors, state.disconnectors),
        Triple(TrackTab.INSULATORS, R.string.infra_tab_insulators, state.insulators),
        Triple(TrackTab.ACCESS_POINTS, R.string.infra_tab_access_points, state.accessPoints),
    )
    val rows = tabs.first { it.first == state.tab }.third
    LazyVerticalGrid(GridCells.Adaptive(CARD_MIN_WIDTH), modifier, contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        full {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FactsCard(
                    stringResource(R.string.infra_kind_track),
                    listOf(
                        stringResource(R.string.infra_kind_package) to state.names.packageOf(data.executionPackageId),
                        stringResource(R.string.infra_field_enabled) to yesNo(data.enabled),
                        // Sin su paquete descargado no se sabe cuántos tiene: una raya, no un cero.
                        stringResource(R.string.infra_tab_profiles) to if (state.download.downloaded) "${state.profiles.size}" else null,
                    ),
                )
                if (data.executionPackageId != null && (!state.download.downloaded || state.download.busy)) {
                    PackageDownloadCard(state.names.packageOf(data.executionPackageId).orEmpty(), state.download, onDownload)
                }
                if (state.stations.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.stations.forEach { station ->
                            OutlinedButton(onClick = { onOpen(station.kind, station.id) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                                Text(listOfNotNull(station.name, station.detail).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        if (state.schematic.poles.isNotEmpty()) {
            full {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        MtoFieldTitle(stringResource(R.string.infra_schematic))
                        Text(stringResource(R.string.infra_schematic_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)) {
                        TrackSchematicRow(state.schematic, onOpenProfile = { onOpen(InfraKind.PROFILES, it) }, modifier = Modifier.padding(vertical = 4.dp))
                    }
                    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            LegendKind.WIRE to R.string.infra_legend_wire, LegendKind.OVERLAP to R.string.infra_legend_overlap, LegendKind.POLE to R.string.infra_legend_pole,
                            LegendKind.DISCONNECTOR to R.string.infra_legend_disconnector, LegendKind.INSULATOR to R.string.infra_legend_insulator, LegendKind.STATION to R.string.infra_legend_station,
                        ).forEach { (kind, label) ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                LegendMark(kind)
                                Text(stringResource(label), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (state.schematic.outside.isNotEmpty()) {
                        Text(
                            stringResource(R.string.infra_schematic_outside, state.schematic.outside.joinToString(", ") { "${it.name} (${it.kp})" }),
                            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        full {
            PrimaryScrollableTabRow(selectedTabIndex = tabs.indexOfFirst { it.first == state.tab }.coerceAtLeast(0), edgePadding = 8.dp) {
                tabs.forEach { (tab, title, list) -> Tab(selected = state.tab == tab, onClick = { onTab(tab) }, text = { Text("${stringResource(title)} (${list.size})") }) }
            }
        }
        if (rows.isEmpty()) full { Message(stringResource(R.string.infra_none)) }
        items(rows, key = { "${it.kind}:${it.id}" }) { row ->
            Box(Modifier.padding(horizontal = 8.dp)) { ItemCard(row, onOpen, meta = state.names.station(row.stationId)) }
        }
    }
}

/* La ficha de un perfil: su sección dibujada y todos sus datos. */

@Composable
fun InfraProfileScreen(onBack: () -> Unit, onOpen: OpenInfra, viewModel: InfraProfileViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(
        topBar = { MtoTopBar(state.data?.profileId ?: stringResource(R.string.infra_kind_profile), stringResource(R.string.infra_back), onBack) },
        bottomBar = { if (state.count > 0) NeighbourBar(state, viewModel::onShow) },
    ) { padding ->
        if (state.loading) return@Scaffold
        if (state.data == null) {
            Message(stringResource(R.string.infra_missing))
            return@Scaffold
        }
        InfraProfileContent(state, onOpen, Modifier.padding(padding))
    }
}

/** El anterior y el siguiente en el orden físico de la vía: botones anchos, para pulsar con guantes. */
@Composable
private fun NeighbourBar(state: InfraProfileUiState, onShow: (Long) -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { state.previous?.let { onShow(it.id) } }, enabled = state.previous != null, modifier = Modifier.weight(1f)) {
                Text("← " + (state.previous?.name ?: stringResource(R.string.infra_first)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(stringResource(R.string.infra_position, state.position, state.count), style = MaterialTheme.typography.labelMedium)
            OutlinedButton(onClick = { state.next?.let { onShow(it.id) } }, enabled = state.next != null, modifier = Modifier.weight(1f)) {
                Text((state.next?.name ?: stringResource(R.string.infra_last)) + " →", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** El título de la sección, según qué sujete la catenaria. */
private fun sectionTitle(structure: SupportStructure): Int = when (structure) {
    SupportStructure.MAST -> R.string.infra_section
    SupportStructure.PORTAL -> R.string.infra_section_portal
    SupportStructure.TUNNEL -> R.string.infra_section_tunnel
    SupportStructure.WALL -> R.string.infra_section_wall
    SupportStructure.RIGID -> R.string.infra_section_rigid
}

/** Lo que dice la ficha debajo del dibujo, según qué sujete la catenaria. */
private fun sectionHint(structure: SupportStructure): Int = when (structure) {
    SupportStructure.MAST -> R.string.infra_section_hint
    SupportStructure.PORTAL -> R.string.infra_section_hint_portal
    SupportStructure.TUNNEL -> R.string.infra_section_hint_tunnel
    SupportStructure.WALL -> R.string.infra_section_hint_wall
    SupportStructure.RIGID -> R.string.infra_section_hint_rigid
}

@Composable
internal fun InfraProfileContent(state: InfraProfileUiState, onOpen: OpenInfra = { _, _ -> }, modifier: Modifier = Modifier) {
    val data = state.data ?: return
    val section = state.section
    BoxWithConstraints(modifier.fillMaxSize()) {
        val drawing: @Composable () -> Unit = {
            if (section != null) {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MtoFieldTitle(stringResource(sectionTitle(section.structure)))
                        ProfileSectionDrawing(section)
                        Text(stringResource(sectionHint(section.structure)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
        // Con sitio (una tableta, o un teléfono tumbado) el dibujo se queda a la vista y los datos se deslizan a su lado.
        if (maxWidth >= WIDE) {
            Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { drawing() }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) { ProfileFacts(data, state.trackName, onOpen) }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                drawing()
                ProfileFacts(data, state.trackName, onOpen)
            }
        }
    }
}

@Composable
private fun ProfileFacts(data: ProfileData, trackName: String?, onOpen: OpenInfra) {
    fun lov(ref: LovRef?) = ref?.let { listOfNotNull(it.code, it.description?.takeIf { text -> text != it.code }).joinToString(" · ") }
    fun lovs(refs: List<LovRef>?) = refs.orEmpty().mapNotNull { it.code }.joinToString(", ").ifEmpty { null }
    if (data.trackId != null) {
        OutlinedButton(onClick = { onOpen(InfraKind.TRACKS, data.trackId) }) { Text(stringResource(R.string.infra_open_track, trackName ?: "#${data.trackId}")) }
    }
    FactsCard(
        stringResource(R.string.infra_group_pole),
        listOf(
            stringResource(R.string.infra_field_kp) to formatKp(data.kp),
            stringResource(R.string.infra_field_span) to plainNumber(data.span).takeIf(String::isNotEmpty)?.let { "$it m" },
            stringResource(R.string.infra_field_pole_type) to lov(data.poleType),
            stringResource(R.string.infra_field_support_type) to lov(data.supportType),
            stringResource(R.string.infra_field_status) to lov(data.profileStatus),
            stringResource(R.string.infra_field_sectionings) to lovs(data.sectionings),
            stringResource(R.string.infra_field_feedings) to lovs(data.sectioningFeedings),
        ),
    )
    FactsCard(
        stringResource(R.string.infra_group_measures),
        listOf(
            stringResource(R.string.infra_field_gauge) to plainNumber(data.poleGaugeLocation).takeIf(String::isNotEmpty)?.let { "$it mm" },
            stringResource(R.string.infra_field_rail_to_base) to plainNumber(data.railPoleDistance).takeIf(String::isNotEmpty)?.let { "$it mm" },
            stringResource(R.string.infra_field_support_height) to plainNumber(data.heightCantileverSupport).takeIf(String::isNotEmpty)?.let { "$it mm" },
        ),
    )
    FactsCard(
        stringResource(R.string.infra_group_civil),
        listOf(
            stringResource(R.string.infra_field_foundation) to lov(data.foundation),
            stringResource(R.string.infra_field_anchorage_foundation) to lov(data.anchorageFoundation),
            stringResource(R.string.infra_field_anchorages) to lovs(data.anchorages),
            stringResource(R.string.infra_field_portal) to lov(data.portal),
            stringResource(R.string.infra_field_return_support) to lov(data.returnSupport),
            stringResource(R.string.infra_field_assembly) to lov(data.assemblyConfiguration),
        ),
    )
    val colors = armColors()
    data.arms.forEachIndexed { index, arm ->
        fun unit(value: String?, unit: String) = plainNumber(value).takeIf(String::isNotEmpty)?.let { "$it $unit" }
        FactsCard(
            stringResource(R.string.infra_group_cantilever, index + 1),
            listOf(
                stringResource(R.string.infra_field_type) to lov(arm.cantileverType),
                stringResource(R.string.infra_field_cw_height) to unit(arm.cwHeight, "m"),
                stringResource(R.string.infra_field_stagger) to unit(arm.stagger, "cm"),
                stringResource(R.string.infra_field_system_height) to unit(arm.catenaryHeight, "m"),
                stringResource(R.string.infra_field_cw_elevation) to unit(arm.cwElevation, "m"),
                stringResource(R.string.infra_field_wind) to unit(arm.windDeflection, "m"),
                stringResource(R.string.infra_field_arm_angle) to unit(arm.armAngle, "°"),
                stringResource(R.string.infra_field_steady_arm) to arm.steadyArm?.let { steady -> listOfNotNull(steady.steadyArmType?.code, steady.length?.let { "$it mm" }).joinToString(" · ") },
            ),
            accent = colors[index % colors.size],
            badge = "${index + 1}",
        )
    }
    if (data.onThePole.isNotEmpty()) {
        MtoFieldTitle(stringResource(R.string.infra_tab_disconnectors))
        data.onThePole.forEach { disconnector ->
            OutlinedButton(onClick = { onOpen(InfraKind.DISCONNECTORS, disconnector.id) }, modifier = Modifier.fillMaxWidth()) {
                Text(listOfNotNull(disconnector.name ?: "#${disconnector.id}", disconnector.disconnectorFunction?.code).joinToString(" · "))
            }
        }
    }
    Spacer(Modifier.width(1.dp))
}

/* Un seccionador, un aislador de sección o un acceso a vía. */

@Composable
fun InfraElementScreen(onBack: () -> Unit, onOpen: OpenInfra, viewModel: InfraElementViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val title = state.disconnector?.name ?: state.insulator?.name ?: state.accessPoint?.name ?: kindLabel(state.kind)
    Scaffold(topBar = { MtoTopBar(title, stringResource(R.string.infra_back), onBack) }) { padding ->
        if (state.loading) return@Scaffold
        if (state.missing) {
            Message(stringResource(R.string.infra_missing))
            return@Scaffold
        }
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            InfraElementContent(state, onOpen)
        }
    }
}

@Composable
internal fun InfraElementContent(state: InfraElementUiState, onOpen: OpenInfra = { _, _ -> }) {
    val names = state.names
    /** Los enlaces a lo que nombra: su vía, su estación, su poste. */
    @Composable
    fun Links(trackId: Long?, stationId: Long?, profileId: Long? = null, profileCode: String? = null, connectedTrackId: Long? = null) {
        if (trackId != null) OutlinedButton(onClick = { onOpen(InfraKind.TRACKS, trackId) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.infra_open_track, names.track(trackId).orEmpty())) }
        if (connectedTrackId != null) {
            OutlinedButton(onClick = { onOpen(InfraKind.TRACKS, connectedTrackId) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.infra_open_connected_track, names.track(connectedTrackId).orEmpty())) }
        }
        if (stationId != null) OutlinedButton(onClick = { onOpen(InfraKind.STATIONS, stationId) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.infra_open_station, names.station(stationId).orEmpty())) }
        if (profileId != null) OutlinedButton(onClick = { onOpen(InfraKind.PROFILES, profileId) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.infra_open_profile, profileCode ?: "#$profileId")) }
    }
    state.disconnector?.let { data ->
        FactsCard(
            stringResource(R.string.infra_kind_disconnector),
            listOf(
                stringResource(R.string.infra_field_function) to data.disconnectorFunction?.let { listOfNotNull(it.code, it.description?.takeIf { text -> text != it.code }).joinToString(" · ") },
                stringResource(R.string.infra_field_kp) to formatKp(data.kp ?: data.profileKp),
                stringResource(R.string.infra_field_on_load) to yesNo(data.onLoad),
                stringResource(R.string.infra_field_normally_open) to yesNo(data.normallyOpen),
                stringResource(R.string.infra_field_drive) to enumLabel(data.driveType),
                stringResource(R.string.infra_kind_station) to names.station(data.stationId),
                stringResource(R.string.infra_field_own_track) to names.track(data.trackId),
                stringResource(R.string.infra_field_connected_track) to names.track(data.connectedTrackId),
                stringResource(R.string.infra_field_pole) to data.profileCode,
            ),
        )
        Links(data.trackId, data.stationId, data.profileId, data.profileCode, data.connectedTrackId)
    }
    state.insulator?.let { data ->
        FactsCard(
            stringResource(R.string.infra_kind_insulator),
            listOf(
                stringResource(R.string.infra_field_kp) to formatKp(data.kp),
                stringResource(R.string.infra_field_installation) to enumLabel(data.installationType),
                stringResource(R.string.infra_field_enabled) to yesNo(data.enabled),
                stringResource(R.string.infra_kind_station) to names.station(data.stationId),
                stringResource(R.string.infra_kind_track) to names.track(data.trackId),
                stringResource(R.string.infra_field_connected_track) to names.track(data.connectedTrackId),
            ),
        )
        data.switches.orEmpty().forEachIndexed { index, switch ->
            FactsCard(
                stringResource(R.string.infra_group_switch, index + 1),
                listOf(
                    stringResource(R.string.infra_field_code) to switch.code,
                    stringResource(R.string.infra_field_kp) to formatKp(switch.kp),
                    stringResource(R.string.infra_field_turnout) to switch.turnoutDenominator?.let { "1:$it" },
                    stringResource(R.string.infra_kind_track) to names.track(switch.trackId),
                ),
            )
        }
        HorizontalDivider()
        Links(data.trackId, data.stationId, connectedTrackId = data.connectedTrackId)
    }
    state.accessPoint?.let { data ->
        fun tonnes(value: String?) = plainNumber(value).takeIf(String::isNotEmpty)?.let { "$it t" }
        FactsCard(
            stringResource(R.string.infra_kind_access_point),
            listOf(
                stringResource(R.string.infra_field_kp) to formatKp(data.kp),
                stringResource(R.string.infra_field_type) to enumLabel(data.kind),
                stringResource(R.string.infra_field_side) to enumLabel(data.side),
                stringResource(R.string.infra_field_road_rail) to yesNo(data.roadRailAccess),
                stringResource(R.string.infra_field_axle_load) to tonnes(data.maxAxleLoadT),
                stringResource(R.string.infra_field_gross_weight) to tonnes(data.maxGrossWeightT),
                stringResource(R.string.infra_field_coordinates) to listOfNotNull(data.latitude, data.longitude).takeIf { it.size == 2 }?.joinToString(", ") { plainNumber(it) },
                stringResource(R.string.infra_field_enabled) to yesNo(data.enabled),
                stringResource(R.string.infra_kind_station) to names.station(data.stationId),
                stringResource(R.string.infra_kind_track) to names.track(data.trackId),
            ),
        )
        Links(data.trackId, data.stationId)
    }
}
