package com.alejandro.mtomobile.feature.infrastructure

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.core.database.InfraSummary
import com.alejandro.mtomobile.core.designsystem.MtoStatusBar
import com.alejandro.mtomobile.core.designsystem.MtoTopBar
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.log2
import kotlin.math.roundToInt

/* El mapa cartográfico de la catenaria: lo que da mto-configuration, pintado. Aquí no se calcula nada. */

/** De dónde salen las teselas del fondo, si el entorno las dice. Sin ellas, fondo liso y nada se pide fuera. */
class GeoTiles(val attribution: String, val cached: (GeoTile) -> ImageBitmap?, val load: suspend (GeoTile) -> ImageBitmap?)

private val MAP_BACKGROUND = Color(0xFFF4F7F5)
private val MAP_DOTS = Color(0xFFDBE5DF)
private val MAP_INK = Color(0xFF14261C)
private val MAP_MUTED = Color(0xFF5C6B63)
private val MY_POSITION = Color(0xFF1C7ED6)
private val LOCATION_PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

@Composable
fun InfraMapScreen(onBack: () -> Unit, onOpen: OpenInfra, viewModel: GeoMapViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val tiles = remember(viewModel) { viewModel.tiles.takeIf { it.enabled }?.let { GeoTiles(it.attribution, it::cached, it::load) } }
    // «Mi posición» pide el permiso la primera vez que se toca, no al entrar.
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) viewModel.onLocate() else viewModel.onLocationDenied()
    }
    val locate = {
        if (LOCATION_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) viewModel.onLocate()
        else permission.launch(LOCATION_PERMISSIONS)
    }
    Scaffold(
        topBar = {
            MtoTopBar(stringResource(R.string.infra_map_title), stringResource(R.string.infra_back), onBack) {
                TextButton(onClick = viewModel::onRefresh, enabled = !state.refreshing) {
                    Text(stringResource(R.string.infra_refresh), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        },
    ) { padding ->
        GeoMapContent(
            state, tiles, viewModel::onPackage, viewModel::onTracks, viewModel::onColorBy, viewModel::onAccessPoints, viewModel::onRefresh, onOpen, Modifier.padding(padding),
            onLocate = locate, onDownload = viewModel::onDownload, onSaveArea = viewModel::onSaveArea,
        )
    }
}

/** Qué encuadrar: cada petición lleva su número, para que pedir lo mismo otra vez vuelva a encuadrar. */
private data class Frame(val id: Int, val bounds: GeoBounds?, val focus: GeoPoint? = null, val raised: Boolean = true)

@Composable
internal fun GeoMapContent(
    state: GeoMapUiState,
    tiles: GeoTiles? = null,
    onPackage: (Long?) -> Unit = {},
    onTracks: (Set<Long>) -> Unit = {},
    onColorBy: (GeoColorBy) -> Unit = {},
    onAccessPoints: (Boolean) -> Unit = {},
    onRefresh: () -> Unit = {},
    onOpen: OpenInfra = { _, _ -> },
    modifier: Modifier = Modifier,
    onLocate: () -> Unit = {},
    onDownload: (Long) -> Unit = {},
    onSaveArea: (List<GeoTile>) -> Unit = {},
) {
    Column(modifier.fillMaxSize()) {
        if (state.loading) return@Column
        if (!state.allowed) {
            Text(stringResource(R.string.infra_not_allowed), Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
            return@Column
        }
        if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
        Controls(state, onPackage, onTracks, onColorBy, onAccessPoints)
        state.failure?.let { Failure(it, stale = state.model != null, onRetry = onRefresh) }

        val model = state.model
        if (model == null) {
            if (state.failure == null) Text(stringResource(R.string.infra_map_loading), Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
            return@Column
        }
        Summary(model, state.fetchedAt)
        if (model.empty) {
            // Sin ningún poste situado no hay mapa: se dice, con dónde se ponen las coordenadas.
            Text(stringResource(R.string.infra_map_no_coordinates), Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
            TrackList(model, onFrame = {}, modifier = Modifier.weight(1f))
            return@Column
        }

        var frame by remember { mutableStateOf(Frame(0, model.bounds)) }
        // Otra selección, u otros límites, encuadran de nuevo; lo mismo vuelto a pedir deja el mapa donde estaba.
        LaunchedEffect(state.selection, model.bounds) { frame = Frame(frame.id + 1, model.bounds) }
        var selected by remember(state.selection) { mutableStateOf<Long?>(null) }
        val pole = selected?.let { id -> model.tracks.firstNotNullOfOrNull { track -> track.poles.firstOrNull { it.id == id } } }
        var markId by remember(state.selection, model.colorBy) { mutableStateOf<String?>(null) }
        val mark = markId?.let { id -> model.marks.firstOrNull { it.id == id } }
        var accessPoint by remember(state.selection) { mutableStateOf<Long?>(null) }
        val access = accessPoint?.takeIf { state.showAccessPoints }?.let { id -> model.accessPoints.firstOrNull { it.id == id } }

        // Buscar un poste lo enseña: el mapa va a él y dice sus datos, como al tocarlo.
        PoleSearch(model, key = state.selection) { found ->
            selected = found.id
            accessPoint = null
            markId = null
            frame = Frame(frame.id + 1, null, found.point)
        }

        // «Mi posición»: el mapa va a ella cada vez que se pide, en cuanto se sabe dónde está el teléfono.
        var locateRequests by remember { mutableIntStateOf(0) }
        val position = state.position
        LaunchedEffect(locateRequests, position != null) {
            if (locateRequests > 0 && position != null) frame = Frame(frame.id + 1, null, position, raised = false)
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= WIDE
            val map: @Composable (Modifier) -> Unit = { place ->
                Box(place.clipToBounds()) {
                    GeoMapView(
                        model, state.showAccessPoints, tiles, frame, selected,
                        onPole = { selected = it?.id; accessPoint = null; markId = null },
                        onAccessPoint = { accessPoint = it.id; selected = null; markId = null },
                        onMark = { markId = it.id; selected = null; accessPoint = null },
                        onFit = { frame = Frame(frame.id + 1, model.bounds) },
                        device = MapDevice(state.locating, position, state.locationDenied, state.tileSave),
                        onLocate = { locateRequests++; onLocate() },
                        onSaveArea = onSaveArea,
                    )
                    when {
                        mark != null -> MarkCard(mark, onClose = { markId = null }, modifier = Modifier.align(Alignment.BottomCenter))
                        pole != null -> PoleCard(
                            pole, model.colorBy, download = pole.packageId?.let { state.downloads[it] ?: PackageDownload() },
                            onOpen = { onOpen(InfraKind.PROFILES, pole.id) }, onDownload = { pole.packageId?.let(onDownload) },
                            onClose = { selected = null }, modifier = Modifier.align(Alignment.BottomCenter),
                        )
                        access != null -> AccessPointCard(access, onOpen = { onOpen(InfraKind.ACCESS_POINTS, access.id) }, onClose = { accessPoint = null }, modifier = Modifier.align(Alignment.BottomCenter))
                        // La de mantenimiento es larga: en un teléfono empieza plegada, para no tapar el mapa.
                        else -> Legend(model.colorBy, state.showAccessPoints && model.accessPoints.isNotEmpty(), startOpen = wide || model.colorBy != GeoColorBy.MAINTENANCE, Modifier.align(Alignment.BottomStart))
                    }
                }
            }
            val list: @Composable (Modifier) -> Unit = { place -> TrackList(model, onFrame = { frame = Frame(frame.id + 1, it) }, modifier = place) }
            if (wide) {
                // En una tableta, la lista al lado del mapa.
                Row(Modifier.fillMaxSize()) {
                    map(Modifier.weight(1f).fillMaxHeight())
                    list(Modifier.width(LIST_WIDTH).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    map(Modifier.weight(MAP_SHARE).fillMaxWidth())
                    HorizontalDivider()
                    list(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(state: GeoMapUiState, onPackage: (Long?) -> Unit, onTracks: (Set<Long>) -> Unit, onColorBy: (GeoColorBy) -> Unit, onAccessPoints: (Boolean) -> Unit) {
    var choosingTracks by remember { mutableStateOf(false) }
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PackagePicker(state.packages, state.selection.packageId, onPackage)
        val chosen = state.selection.trackIds.size
        OutlinedButton(onClick = { choosingTracks = true }) {
            Text(if (chosen == 0) stringResource(R.string.infra_map_tracks_all) else pluralStringResource(R.plurals.infra_map_tracks_chosen, chosen, chosen))
        }
        if (state.progressAllowed || state.maintenanceAllowed) {
            FilterChip(state.colorBy == GeoColorBy.TRACK, onClick = { onColorBy(GeoColorBy.TRACK) }, label = { Text(stringResource(R.string.infra_map_by_track)) })
            if (state.progressAllowed) {
                FilterChip(state.colorBy == GeoColorBy.PROGRESS, onClick = { onColorBy(GeoColorBy.PROGRESS) }, label = { Text(stringResource(R.string.infra_map_by_progress)) })
            }
            if (state.maintenanceAllowed) {
                FilterChip(state.colorBy == GeoColorBy.MAINTENANCE, onClick = { onColorBy(GeoColorBy.MAINTENANCE) }, label = { Text(stringResource(R.string.infra_map_by_maintenance)) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val label = stringResource(R.string.infra_map_access_points)
            Switch(state.showAccessPoints, onAccessPoints, Modifier.semantics { contentDescription = label })
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (choosingTracks) {
        TracksDialog(state.trackOptions, state.selection.trackIds, onDone = { choosingTracks = false; onTracks(it) }, onCancel = { choosingTracks = false })
    }
}

@Composable
private fun PackagePicker(packages: List<InfraSummary>, selected: Long?, onPackage: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val whole = stringResource(R.string.infra_map_whole_works)
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text(stringResource(R.string.infra_map_package, packages.firstOrNull { it.id == selected }?.name ?: selected?.let { "#$it" } ?: whole))
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(whole) }, onClick = { open = false; onPackage(null) })
            packages.forEach { item -> DropdownMenuItem(text = { Text(item.name) }, onClick = { open = false; onPackage(item.id) }) }
        }
    }
}

/** Las vías que se quieren ver: varias; ninguna marcada son todas. */
@Composable
private fun TracksDialog(options: List<InfraSummary>, selected: Set<Long>, onDone: (Set<Long>) -> Unit, onCancel: () -> Unit) {
    var chosen by remember { mutableStateOf(selected) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.infra_map_tracks_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.infra_map_tracks_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                options.forEach { track ->
                    val on = track.id in chosen
                    Row(
                        Modifier.fillMaxWidth().clickable { chosen = if (on) chosen - track.id else chosen + track.id },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(on, onCheckedChange = null, Modifier.padding(10.dp))
                        Text(track.name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(chosen) }) { Text(stringResource(R.string.infra_map_apply)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { chosen = emptySet() }) { Text(stringResource(R.string.infra_map_tracks_none)) }
                TextButton(onClick = onCancel) { Text(stringResource(R.string.infra_map_cancel)) }
            }
        },
    )
}

/** «Buscar un poste»: por su código, entre los que están en el mapa. Elegir uno lo enseña. */
@Composable
private fun PoleSearch(model: GeoMapModel, key: Any, onFound: (GeoPole) -> Unit) {
    var query by remember(key) { mutableStateOf("") }
    val results = remember(model, query) { findPoles(model, query) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.infra_map_search)) },
            trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text(stringResource(R.string.infra_clear)) } },
        )
        if (query.isNotBlank() && results.isEmpty()) {
            Text(stringResource(R.string.infra_map_search_none), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        results.forEach { pole ->
            val label = stringResource(R.string.infra_map_search_show, pole.code)
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = label) { query = ""; onFound(pole) }.padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(pole.code, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    listOf(formatKp(pole.kp), pole.trackName).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Por qué no ha llegado el mapa, en su sitio y con «Reintentar». Un 403 se dice como cualquier otro error. */
@Composable
private fun Failure(failure: GeoMapFailure, stale: Boolean, onRetry: () -> Unit) {
    val what = when (failure.kind) {
        GeoMapFailure.Kind.UNREACHABLE -> stringResource(R.string.infra_map_error_unreachable)
        GeoMapFailure.Kind.UNANSWERED -> stringResource(R.string.infra_map_error_unanswered)
        GeoMapFailure.Kind.UNAVAILABLE -> stringResource(R.string.infra_map_error_unavailable)
        GeoMapFailure.Kind.SIGNED_OUT -> stringResource(R.string.infra_map_error_signed_out)
        GeoMapFailure.Kind.FORBIDDEN -> failure.detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.infra_map_error_forbidden)
        GeoMapFailure.Kind.OTHER -> failure.detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.infra_map_error_other)
    }
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (stale) R.string.infra_map_error_stale else R.string.infra_map_error, what), style = MaterialTheme.typography.bodyMedium)
                failure.reference?.takeIf { it.isNotBlank() }?.let {
                    Text(stringResource(R.string.infra_map_error_reference, it), style = MaterialTheme.typography.bodySmall)
                }
            }
            Button(onClick = onRetry) { Text(stringResource(R.string.infra_map_retry)) }
        }
    }
}

/** «12 vías · 873 de 2.400 postes situados», con los recuentos del servicio, y de cuándo es lo que se ve. */
@Composable
private fun Summary(model: GeoMapModel, fetchedAt: Long?) {
    val separator = stringResource(R.string.infra_map_thousands)
    val tracks = pluralStringResource(R.plurals.infra_map_summary_tracks, model.trackCount, groupThousands(model.trackCount, separator))
    val poles = stringResource(R.string.infra_map_summary_poles, groupThousands(model.located, separator), groupThousands(model.profiles, separator))
    val age = fetchedAt?.let { DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString() }
    MtoStatusBar(listOfNotNull("$tracks · $poles", age?.let { stringResource(R.string.infra_map_fetched, it) }).joinToString(" · "), warn = false)
}

/** Los miles con su separador, también en cuatro cifras («2.400»), como en las dos webs. */
internal fun groupThousands(value: Int, separator: String): String = value.toString().reversed().chunked(3).joinToString(separator.reversed()).reversed()

// ---- el dibujo

@Composable
private fun GeoMapView(
    model: GeoMapModel,
    showAccessPoints: Boolean,
    tiles: GeoTiles?,
    frame: Frame,
    selected: Long?,
    onPole: (GeoPole?) -> Unit,
    onAccessPoint: (GeoAccessPoint) -> Unit,
    onMark: (GeoMark) -> Unit,
    onFit: () -> Unit,
    device: MapDevice = MapDevice(),
    onLocate: () -> Unit = {},
    onSaveArea: (List<GeoTile>) -> Unit = {},
) {
    val density = LocalDensity.current
    val tileSize = with(density) { 256.dp.toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var camera by remember { mutableStateOf(GeoCamera()) }
    val viewport = GeoViewport(camera, size.width.toFloat(), size.height.toFloat(), tileSize)
    val current by rememberUpdatedState(viewport)
    val currentModel by rememberUpdatedState(model)
    val accessShown by rememberUpdatedState(showAccessPoints)
    val measurer = rememberTextMeasurer()
    val description = stringResource(R.string.infra_map_description)

    LaunchedEffect(frame.id, size) {
        val bounds = frame.bounds
        val focus = frame.focus
        if (size.width <= 0 || size.height <= 0) return@LaunchedEffect
        if (focus != null) {
            // Un poste buscado: al centro, y tan cerca como para verlo con su código.
            // Y en el tercio de arriba: abajo va la tarjeta con sus datos, que lo taparía. La posición propia, al centro.
            val centred = GeoCamera(focus.x, focus.y, maxOf(camera.zoom, if (frame.raised) GeoZoom.POLE_FOCUS else GeoZoom.LARGE_POLES))
            camera = if (frame.raised) GeoViewport(centred, size.width.toFloat(), size.height.toFloat(), tileSize).panned(0f, -size.height * FOCUS_RAISE) else centred
        } else if (bounds != null) {
            camera = fitCamera(bounds, size.width.toFloat(), size.height.toFloat(), tileSize, with(density) { FIT_PADDING.toPx() })
        }
    }

    // Las teselas a la vista: se piden las que faltan y se sueltan las que ya no se ven.
    val bitmaps = remember(tiles) { mutableStateMapOf<GeoTile, ImageBitmap>() }
    val places = if (tiles != null && size.width > 0) visibleTiles(viewport) else emptyList()
    val wanted = places.map { it.tile }.toSet()
    LaunchedEffect(tiles, wanted) {
        if (tiles == null) return@LaunchedEffect
        if (bitmaps.size > KEPT_TILES) bitmaps.keys.filter { it !in wanted }.forEach(bitmaps::remove)
        wanted.forEach { tile ->
            if (tile in bitmaps) return@forEach
            tiles.cached(tile)?.let { bitmaps[tile] = it } ?: launch { tiles.load(tile)?.let { bitmaps[tile] = it } }
        }
    }

    Box(Modifier.fillMaxSize().background(MAP_BACKGROUND)) {
        Canvas(
            Modifier.fillMaxSize().onSizeChanged { size = it }.semantics { contentDescription = description }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        camera = current.zoomed(current.camera.zoom + log2(zoom.toDouble()), centroid.x, centroid.y)
                        camera = current.copy(camera = camera).panned(pan.x, pan.y)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { at -> camera = current.zoomed(current.camera.zoom + 1.0, at.x, at.y) },
                        onTap = { at ->
                            val reach = TAP_REACH.toPx()
                            // Lo de mantenimiento va encima de los postes: se toca antes.
                            markAt(currentModel, current, at.x, at.y, reach, density.density)?.let { onMark(it); return@detectTapGestures }
                            val pole = poleAt(currentModel, current, at.x, at.y, reach)
                            val access = if (pole == null && accessShown) accessPointAt(currentModel, current, at.x, at.y, reach) else null
                            if (access != null) onAccessPoint(access) else onPole(pole)
                        },
                    )
                },
        ) {
            if (tiles == null) drawPlainBackground() else places.forEach { place -> bitmaps[place.tile]?.let { drawTile(it, place) } }
            drawCatenary(model, viewport)
            if (showAccessPoints) drawAccessPoints(model, viewport)
            drawPoles(model, viewport, selected, measurer)
            drawMarks(model, viewport, measurer)
            device.position?.let { drawPosition(it, viewport) }
        }

        // Lo del teléfono: dónde estoy y guardar el fondo de lo que se ve, para verlo sin cobertura.
        Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp), shape = RoundedCornerShape(10.dp), shadowElevation = 3.dp) {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onLocate) { Text(stringResource(R.string.infra_map_my_position)) }
                val status = when {
                    device.denied -> stringResource(R.string.infra_map_position_denied)
                    device.locating && device.position == null -> stringResource(R.string.infra_map_position_searching)
                    else -> null
                }
                status?.let { Text(it, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp).widthIn(max = 170.dp), style = MaterialTheme.typography.labelSmall, color = if (device.denied) MaterialTheme.colorScheme.error else MAP_MUTED) }
                if (tiles != null) {
                    val save = device.tileSave
                    TextButton(onClick = { onSaveArea(tilesToSave(viewport)) }, enabled = save?.running != true && size.width > 0) { Text(stringResource(R.string.infra_map_save_area)) }
                    save?.let {
                        val kept = it.kept
                        val text = when {
                            kept == null -> stringResource(R.string.infra_map_save_progress, it.done, it.total)
                            kept >= it.total -> stringResource(R.string.infra_map_save_done, kept)
                            else -> stringResource(R.string.infra_map_save_partial, kept, it.total)
                        }
                        Text(text, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp).widthIn(max = 170.dp), style = MaterialTheme.typography.labelSmall, color = if (kept != null && kept < it.total) MaterialTheme.colorScheme.error else MAP_MUTED)
                    }
                }
            }
        }

        Surface(Modifier.align(Alignment.TopEnd).padding(8.dp), shape = RoundedCornerShape(10.dp), shadowElevation = 3.dp) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = onFit) { Text(stringResource(R.string.infra_map_fit)) }
                val zoomIn = stringResource(R.string.infra_map_zoom_in)
                val zoomOut = stringResource(R.string.infra_map_zoom_out)
                TextButton(onClick = { camera = viewport.zoomed(camera.zoom + 1.0) }, Modifier.semantics { contentDescription = zoomIn }) { Text("+", fontWeight = FontWeight.Bold) }
                TextButton(onClick = { camera = viewport.zoomed(camera.zoom - 1.0) }, Modifier.semantics { contentDescription = zoomOut }) { Text("−", fontWeight = FontWeight.Bold) }
            }
        }

        Column(Modifier.align(Alignment.TopStart).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (size.width > 0) ScaleBar(viewport)
            // La atribución de las teselas, siempre a la vista. Es texto, tal cual.
            tiles?.attribution?.takeIf { it.isNotBlank() }?.let {
                Text(it, Modifier.background(Color.White.copy(alpha = 0.8f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall, color = MAP_MUTED)
            }
        }
    }
}

/** Lo que el teléfono aporta al mapa: su posición, si se ha pedido, y cómo va el guardado del fondo. */
internal data class MapDevice(val locating: Boolean = false, val position: GeoPoint? = null, val denied: Boolean = false, val tileSave: GeoTileSave? = null)

/** Dónde está el teléfono: un punto azul con su halo, que no se confunde con ningún poste. */
private fun DrawScope.drawPosition(position: GeoPoint, viewport: GeoViewport) {
    val at = Offset(viewport.screenX(position.x), viewport.screenY(position.y))
    drawCircle(MY_POSITION.copy(alpha = 0.18f), 18.dp.toPx(), at)
    drawCircle(Color.White, 8.dp.toPx(), at)
    drawCircle(MY_POSITION, 6.dp.toPx(), at)
}

/** Sin teselas: un fondo liso con su trama de puntos. Nada se pide fuera. */
private fun DrawScope.drawPlainBackground() {
    val step = 22.dp.toPx()
    val dots = ArrayList<Offset>()
    var y = step / 2
    while (y < size.height) {
        var x = step / 2
        while (x < size.width) {
            dots += Offset(x, y)
            x += step
        }
        y += step
    }
    drawPoints(dots, PointMode.Points, MAP_DOTS, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
}

private fun DrawScope.drawTile(bitmap: ImageBitmap, place: GeoTilePlace) {
    // Medio píxel de más: sin él se ven las juntas entre teselas.
    val side = (place.size + 1f).roundToInt()
    drawImage(bitmap, dstOffset = IntOffset(place.left.roundToInt(), place.top.roundToInt()), dstSize = IntSize(side, side))
}

/** Cada tramo, con su borde blanco debajo y su color encima. */
private fun DrawScope.drawCatenary(model: GeoMapModel, viewport: GeoViewport) {
    val line = LINE.toPx()
    val casing = CASING.toPx()
    val dashes = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 9.dp.toPx()))
    val paths = model.tracks.flatMap { track ->
        track.segments.mapNotNull { segment ->
            val path = Path()
            var any = false
            segment.points.forEachIndexed { index, point ->
                val x = viewport.screenX(point.x)
                val y = viewport.screenY(point.y)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                any = any || (x > -size.width && x < 2 * size.width && y > -size.height && y < 2 * size.height)
            }
            if (any) segment to path else null
        }
    }
    paths.forEach { (_, path) -> drawPath(path, Color.White.copy(alpha = 0.9f), style = Stroke(casing, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    paths.forEach { (segment, path) ->
        drawPath(path, Color(segment.color), style = Stroke(line, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = if (segment.dashed) dashes else null))
    }
}

/** Los postes: círculos con su borde, solo desde cerca; más grandes más cerca, y con su código donde no pise a otro. */
private fun DrawScope.drawPoles(model: GeoMapModel, viewport: GeoViewport, selected: Long?, measurer: TextMeasurer) {
    val zoom = viewport.camera.zoom
    if (zoom < GeoZoom.POLES) return
    val radius = (if (zoom >= GeoZoom.LARGE_POLES) LARGE_POLE else SMALL_POLE).toPx()
    val border = POLE_BORDER.toPx()
    val visible = model.tracks.flatMap { track -> track.poles.filter { viewport.contains(it.point, radius * 2) } }
    visible.forEach { pole ->
        val at = Offset(viewport.screenX(pole.point.x), viewport.screenY(pole.point.y))
        if (pole.id == selected) drawCircle(Color.White, radius + 5.dp.toPx(), at)
        if (pole.id == selected) drawCircle(MAP_INK, radius + 5.dp.toPx(), at, style = Stroke(2.dp.toPx()))
        drawCircle(Color.White, radius, at)
        drawCircle(Color(pole.fill).copy(alpha = if (pole.enabled) 1f else GEO_DISABLED_ALPHA), radius, at)
        drawCircle(Color(pole.border), radius, at, style = Stroke(border))
    }
    if (zoom < GeoZoom.LABELS) return
    val style = TextStyle(color = MAP_INK, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
    val taken = visible.mapTo(ArrayList()) { pole ->
        Rect(Offset(viewport.screenX(pole.point.x), viewport.screenY(pole.point.y)), radius + border)
    }
    // Un seccionador va a la derecha de su poste: el código de ese poste se aparta para no quedar debajo.
    val beside = model.marks.filter { it.dx > 0f }.groupBy({ it.point }, { it.dx }).mapValues { (_, shifts) -> shifts.max() }
    visible.take(MAX_LABELS).forEach { pole ->
        val layout = measurer.measure(pole.code, style, maxLines = 1)
        val left = viewport.screenX(pole.point.x) + radius + 4.dp.toPx() + (beside[pole.point]?.let { (it + MARK_SQUARE.value).dp.toPx() - radius } ?: 0f)
        val top = viewport.screenY(pole.point.y) - layout.size.height / 2f
        val box = Rect(left - 2.dp.toPx(), top, left + layout.size.width + 2.dp.toPx(), top + layout.size.height)
        if (taken.any { it.overlaps(box) }) return@forEach
        taken += box
        drawRoundRect(Color.White.copy(alpha = 0.85f), box.topLeft, box.size, androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
        drawText(layout, topLeft = Offset(left, top))
    }
}

/**
 * Lo de mantenimiento: los seccionadores y los aisladores, cuadrados del color de su revisión que se ven con los postes;
 * y los defectos de cada sitio, un aviso siempre a la vista, del color del más grave, con cuántos son (o «!» si es uno
 * abierto y «✓» si está resuelto, que va hueco).
 */
private fun DrawScope.drawMarks(model: GeoMapModel, viewport: GeoViewport, measurer: TextMeasurer) {
    val square = MARK_SQUARE.toPx()
    val pin = MARK_PIN.toPx()
    val border = POLE_BORDER.toPx()
    val close = viewport.camera.zoom >= GeoZoom.POLES
    model.marks.forEach { mark ->
        if (mark.kind == GeoMarkKind.EQUIPMENT && !close) return@forEach
        if (!viewport.contains(mark.point, pin * 3)) return@forEach
        val at = Offset(viewport.screenX(mark.point.x) + mark.dx.dp.toPx(), viewport.screenY(mark.point.y) + mark.dy.dp.toPx())
        val color = Color(mark.color)
        if (mark.kind == GeoMarkKind.EQUIPMENT) {
            drawRect(color, Offset(at.x - square, at.y - square), Size(square * 2, square * 2))
            drawRect(Color.White, Offset(at.x - square, at.y - square), Size(square * 2, square * 2), style = Stroke(border))
            return@forEach
        }
        drawCircle(Color.White, pin + border, at)
        if (mark.hollow) drawCircle(color, pin, at, style = Stroke(2.dp.toPx())) else drawCircle(color, pin, at)
        val text = if (mark.defects.size > 1) mark.defects.size.toString() else if (mark.hollow) "✓" else "!"
        // El ámbar no admite letra blanca.
        val ink = if (mark.hollow) color else if (mark.color == GeoColors.SEVERITIES["MEDIUM"]) Color(0xFF2F2300) else Color.White
        val layout = measurer.measure(text, TextStyle(color = ink, fontSize = 10.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        drawText(layout, topLeft = Offset(at.x - layout.size.width / 2f, at.y - layout.size.height / 2f))
    }
}

/** Los accesos a vía: rombos. */
private fun DrawScope.drawAccessPoints(model: GeoMapModel, viewport: GeoViewport) {
    val half = ACCESS_POINT_HALF.toPx()
    model.accessPoints.forEach { point ->
        if (!viewport.contains(point.point, half * 2)) return@forEach
        val x = viewport.screenX(point.point.x)
        val y = viewport.screenY(point.point.y)
        val diamond = Path().apply {
            moveTo(x, y - half); lineTo(x + half, y); lineTo(x, y + half); lineTo(x - half, y); close()
        }
        drawPath(diamond, Color(GeoColors.ACCESS_POINT).copy(alpha = if (point.enabled) 1f else GEO_DISABLED_ALPHA))
        drawPath(diamond, Color.White, style = Stroke(POLE_BORDER.toPx(), join = StrokeJoin.Round))
    }
}

/** La escala, en metros o en kilómetros. */
@Composable
private fun ScaleBar(viewport: GeoViewport) {
    val density = LocalDensity.current
    val scale = geoScale(viewport, with(density) { SCALE_WIDTH.toPx() }) ?: return
    val label = if (scale.metres >= 1000) stringResource(R.string.infra_map_scale_km, scale.metres / 1000) else stringResource(R.string.infra_map_scale_m, scale.metres)
    Column(Modifier.background(Color.White.copy(alpha = 0.8f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MAP_INK)
        Canvas(Modifier.width(with(density) { scale.width.toDp() }).height(5.dp)) {
            val stroke = 1.5.dp.toPx()
            drawLine(MAP_INK, Offset(0f, size.height - stroke / 2), Offset(size.width, size.height - stroke / 2), stroke)
            drawLine(MAP_INK, Offset(stroke / 2, 0f), Offset(stroke / 2, size.height), stroke)
            drawLine(MAP_INK, Offset(size.width - stroke / 2, 0f), Offset(size.width - stroke / 2, size.height), stroke)
        }
    }
}

@Composable
private fun Legend(colorBy: GeoColorBy, withAccessPoints: Boolean, startOpen: Boolean, modifier: Modifier = Modifier) {
    var open by remember(colorBy, startOpen) { mutableStateOf(startOpen) }
    val toggle = stringResource(if (open) R.string.infra_map_legend_hide else R.string.infra_map_legend_show)
    Surface(modifier.padding(8.dp), shape = RoundedCornerShape(10.dp), shadowElevation = 3.dp, color = Color.White.copy(alpha = 0.94f)) {
        if (!open) {
            Text(stringResource(R.string.infra_map_legend), Modifier.clickable(onClickLabel = toggle) { open = true }.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium, color = MAP_INK)
            return@Surface
        }
        Column(Modifier.clickable(onClickLabel = toggle) { open = false }.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (colorBy == GeoColorBy.MAINTENANCE) {
                LegendLine(listOf(GeoColors.CHECKED), false, stringResource(R.string.infra_map_check_done))
                LegendLine(listOf(GeoColors.CHECKING), false, stringResource(R.string.infra_map_state_in_progress))
                LegendLine(listOf(GeoColors.UNCHECKED), false, stringResource(R.string.infra_map_state_pending))
                LegendLine(listOf(GeoColors.NONE_BORDER), true, stringResource(R.string.infra_map_check_none))
                LegendMark(stringResource(R.string.infra_map_legend_equipment)) { drawRect(Color(GeoColors.UNKNOWN), Offset(center.x - 4.dp.toPx(), center.y - 4.dp.toPx()), Size(8.dp.toPx(), 8.dp.toPx())) }
                LegendMark(stringResource(R.string.infra_map_legend_defect_open)) { drawCircle(Color(GeoColors.severity("HIGH")), 5.dp.toPx()) }
                LegendMark(stringResource(R.string.infra_map_legend_defect_resolved)) { drawCircle(Color(GeoColors.UNKNOWN), 4.5.dp.toPx(), style = Stroke(1.5.dp.toPx())) }
            } else if (colorBy == GeoColorBy.PROGRESS) {
                LegendLine(listOf(GeoColors.DONE), false, stringResource(R.string.infra_map_state_done))
                LegendLine(listOf(GeoColors.IN_PROGRESS), false, stringResource(R.string.infra_map_state_in_progress))
                LegendLine(listOf(GeoColors.PENDING), false, stringResource(R.string.infra_map_state_pending))
                LegendLine(listOf(GeoColors.NONE_BORDER), true, stringResource(R.string.infra_map_state_none))
            } else {
                LegendLine(GeoColors.TRACKS.take(3), false, stringResource(R.string.infra_map_legend_catenary))
                LegendMark(stringResource(R.string.infra_map_legend_pole)) { drawCircle(Color(GeoColors.TRACKS[0]), 4.dp.toPx()); drawCircle(Color.White, 4.dp.toPx(), style = Stroke(1.5.dp.toPx())) }
            }
            if (withAccessPoints) {
                LegendMark(stringResource(R.string.infra_map_legend_access_point)) {
                    val half = 5.dp.toPx()
                    drawPath(Path().apply { moveTo(center.x, center.y - half); lineTo(center.x + half, center.y); lineTo(center.x, center.y + half); lineTo(center.x - half, center.y); close() }, Color(GeoColors.ACCESS_POINT))
                }
            }
        }
    }
}

@Composable
private fun LegendLine(colors: List<Long>, dashed: Boolean, label: String) = LegendMark(label) {
    val part = size.width / colors.size
    colors.forEachIndexed { index, color ->
        drawLine(
            Color(color), Offset(part * index, center.y), Offset(part * (index + 1), center.y), 3.5.dp.toPx(),
            cap = StrokeCap.Butt, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())) else null,
        )
    }
}

@Composable
private fun LegendMark(label: String, draw: DrawScope.() -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.size(width = 22.dp, height = 12.dp)) { draw() }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MAP_INK)
    }
}

// ---- lo que se toca

/** Un poste tocado: sus datos y su ficha, la de siempre. Todo es texto, tal cual llegó. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PoleCard(
    pole: GeoPole, colorBy: GeoColorBy, onOpen: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier,
    download: PackageDownload? = null, onDownload: () -> Unit = {},
) {
    // La ficha lee del dispositivo: si el paquete del poste no está descargado, se ofrece descargarlo aquí mismo.
    val packageName = pole.packageName ?: pole.packageId?.let { "#$it" }.orEmpty()
    val missing = download != null && !download.downloaded
    val progress = download?.progress
    val note = when {
        !missing -> null
        progress != null && progress.total > 0 -> stringResource(R.string.infra_download_progress, packageName, progress.loaded, progress.total)
        download?.busy == true -> stringResource(R.string.infra_download_waiting, packageName)
        else -> stringResource(R.string.infra_map_sheet_needs_package, packageName)
    }
    DetailCard(
        stringResource(R.string.infra_map_pole, pole.code),
        when {
            !missing -> stringResource(R.string.infra_map_open_sheet)
            download?.busy == true -> null
            else -> stringResource(R.string.infra_download, packageName)
        },
        if (missing) onDownload else onOpen, onClose, modifier, directions = pole.point to pole.code, note = note,
    ) {
        Datum(stringResource(R.string.infra_map_field_kp), formatKp(pole.kp).ifEmpty { null })
        Datum(stringResource(R.string.infra_map_field_track), pole.trackName)
        Datum(stringResource(R.string.infra_map_field_package), pole.packageName ?: pole.packageId?.let { "#$it" })
        Datum(stringResource(R.string.infra_map_field_pole_type), pole.poleType)
        Datum(stringResource(R.string.infra_map_field_coordinates), coordinatesText(pole.point))
        if (colorBy == GeoColorBy.PROGRESS) Datum(stringResource(R.string.infra_map_field_state), pole.state?.let { stateText(it, colorBy) })
        if (colorBy == GeoColorBy.MAINTENANCE) {
            Datum(stringResource(R.string.infra_map_field_check), pole.state?.let { stateText(it, colorBy) })
            pole.care?.let { Care(it) }
        }
        if (!pole.enabled) Datum(stringResource(R.string.infra_map_field_status), stringResource(R.string.infra_map_disabled))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccessPointCard(point: GeoAccessPoint, onOpen: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    DetailCard(stringResource(R.string.infra_map_access_point, point.name), stringResource(R.string.infra_map_open_access_point), onOpen, onClose, modifier, directions = point.point to point.name) {
        Datum(stringResource(R.string.infra_map_field_kind), point.kind)
        Datum(stringResource(R.string.infra_map_field_track), point.trackName)
        Datum(stringResource(R.string.infra_map_field_kp), formatKp(point.kp).ifEmpty { null })
        Datum(stringResource(R.string.infra_map_field_coordinates), coordinatesText(point.point))
        if (!point.enabled) Datum(stringResource(R.string.infra_map_field_status), stringResource(R.string.infra_map_disabled))
    }
}

/** Lo que mantenimiento dice de algo: cuándo se revisó, cuándo le toca y cuántos defectos tiene. */
@Composable
private fun Care(care: GeoCare) {
    Datum(stringResource(R.string.infra_map_field_last_checked), dayText(care.lastCheckedOn) ?: stringResource(R.string.infra_map_never))
    care.dueOn?.let { Datum(stringResource(R.string.infra_map_field_due), dayText(it) ?: it) }
    Datum(stringResource(R.string.infra_map_field_open_defects), if (care.openDefects == 0) stringResource(R.string.infra_map_none) else care.openDefects.toString())
    if (care.resolvedDefects > 0) Datum(stringResource(R.string.infra_map_field_resolved_defects), care.resolvedDefects.toString())
}

/** Un equipo o los defectos de un sitio: lo que dice mantenimiento, tal cual. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarkCard(mark: GeoMark, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val kind = when (mark.assetType) {
        "PROFILE" -> stringResource(R.string.infra_map_asset_profile)
        "DISCONNECTOR" -> stringResource(R.string.infra_map_asset_disconnector)
        "SECTION_INSULATOR" -> stringResource(R.string.infra_map_asset_insulator)
        "TRACK_SECTION" -> stringResource(R.string.infra_map_asset_section)
        else -> mark.assetType.orEmpty()
    }
    DetailCard(listOf(kind, mark.assetName).filter { it.isNotBlank() }.joinToString(" "), null, {}, onClose, modifier, directions = mark.point to mark.assetName) {
        if (mark.kind == GeoMarkKind.EQUIPMENT) {
            Datum(stringResource(R.string.infra_map_field_check), mark.state?.let { stateText(it, GeoColorBy.MAINTENANCE) })
            mark.care?.let { Care(it) }
        }
        // Cada defecto: «DEF-000012 · Alta · Abierto · 12 días», y lo que dice.
        mark.defects.take(MAX_DEFECTS).forEach { defect ->
            val severity = when (defect.severity) {
                "CRITICAL" -> stringResource(R.string.infra_map_severity_critical)
                "HIGH" -> stringResource(R.string.infra_map_severity_high)
                "MEDIUM" -> stringResource(R.string.infra_map_severity_medium)
                "LOW" -> stringResource(R.string.infra_map_severity_low)
                else -> defect.severity.orEmpty()
            }
            val summary = listOfNotNull(
                severity.takeIf { it.isNotBlank() },
                stringResource(if (defect.open) R.string.infra_map_defect_open else R.string.infra_map_defect_resolved),
                defect.days?.let { pluralStringResource(R.plurals.infra_map_days, it.toInt(), it.toInt()) },
            ).joinToString(" · ")
            Column(Modifier.fillMaxWidth()) {
                Text(defect.code, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(summary, style = MaterialTheme.typography.bodyMedium)
                defect.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
        if (mark.defects.size > MAX_DEFECTS) Datum(stringResource(R.string.infra_map_more_defects), (mark.defects.size - MAX_DEFECTS).toString())
    }
}

/**
 * La tarjeta de lo tocado. [openLabel] nulo: no tiene ficha en el dispositivo. [directions]: su punto y su nombre, para
 * «Cómo llegar», que lo abre en la aplicación de mapas del teléfono.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailCard(
    title: String, openLabel: String?, onOpen: () -> Unit, onClose: () -> Unit, modifier: Modifier,
    directions: Pair<GeoPoint, String>? = null, note: String? = null, data: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var noMaps by remember(title) { mutableStateOf(false) }
    Surface(modifier.padding(8.dp).widthIn(max = 520.dp).fillMaxWidth(), shape = RoundedCornerShape(14.dp), shadowElevation = 6.dp) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = onClose) { Text(stringResource(R.string.infra_map_close)) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { data() }
            Spacer(Modifier.height(6.dp))
            note?.let { Text(it, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (openLabel != null) Button(onClick = onOpen) { Text(openLabel) }
                if (directions != null) {
                    OutlinedButton(onClick = {
                        val uri = Uri.parse(directionsUri(directions.first, Uri.encode(directions.second)))
                        // Sin aplicación de mapas no hay a dónde ir: se dice, no se calla.
                        noMaps = try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            false
                        } catch (_: ActivityNotFoundException) {
                            true
                        }
                    }) { Text(stringResource(R.string.infra_map_directions)) }
                }
            }
            if (noMaps) Text(stringResource(R.string.infra_map_no_maps_app), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun Datum(label: String, value: String?) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value?.takeIf { it.isNotBlank() } ?: "—", style = MaterialTheme.typography.bodyMedium)
    }
}

/** La latitud y la longitud con seis decimales, como en las dos webs. */
internal fun coordinatesText(point: GeoPoint): String = String.format(Locale.ROOT, "%.6f, %.6f", point.lat, point.lng)

@Composable
private fun stateText(state: GeoWorkState, colorBy: GeoColorBy): String = stringResource(
    when (state) {
        GeoWorkState.DONE -> if (colorBy == GeoColorBy.MAINTENANCE) R.string.infra_map_check_done else R.string.infra_map_state_done
        GeoWorkState.IN_PROGRESS -> R.string.infra_map_state_in_progress
        GeoWorkState.PENDING -> R.string.infra_map_state_pending
        GeoWorkState.NONE -> if (colorBy == GeoColorBy.MAINTENANCE) R.string.infra_map_check_none else R.string.infra_map_state_none
        GeoWorkState.LOADING -> R.string.infra_map_state_loading
    },
)

/** Las vías de la selección: su color, su nombre, su paquete y «118 de 120 postes». Tocar una la encuadra. */
@Composable
private fun TrackList(model: GeoMapModel, onFrame: (GeoBounds) -> Unit, modifier: Modifier = Modifier) {
    val separator = stringResource(R.string.infra_map_thousands)
    LazyColumn(modifier) {
        items(model.tracks, key = { it.id }) { track ->
            val bounds = track.bounds
            val frameLabel = stringResource(R.string.infra_map_frame_track, track.name)
            Row(
                Modifier.fillMaxWidth()
                    .then(if (bounds != null) Modifier.clickable(onClickLabel = frameLabel) { onFrame(bounds) } else Modifier)
                    .alpha(if (track.hasCoordinates) 1f else 0.55f)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(width = 18.dp, height = 6.dp).background(if (track.hasCoordinates) Color(track.color) else Color.Transparent, RoundedCornerShape(3.dp)))
                Column(Modifier.weight(1f)) {
                    Text(track.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(track.packageName ?: track.packageId?.let { "#$it" }, stringResource(R.string.infra_map_disabled).takeIf { !track.enabled }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        if (track.hasCoordinates) stringResource(R.string.infra_map_track_count, groupThousands(track.located, separator), groupThousands(track.profiles, separator))
                        else stringResource(R.string.infra_map_track_no_coordinates),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    // Por avance: el porcentaje es el del servicio; lo que falla lo dice su fila, sin aviso aparte.
                    when (track.progressStatus) {
                        null -> Unit
                        GeoProgressStatus.LOADING -> Text(stringResource(R.string.infra_map_state_loading), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        GeoProgressStatus.ERROR -> Text(stringResource(if (model.colorBy == GeoColorBy.MAINTENANCE) R.string.infra_map_maintenance_failed else R.string.infra_map_progress_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        GeoProgressStatus.READY -> Text(
                            track.ratio?.takeIf { it.isFinite() }?.let { stringResource(R.string.infra_map_progress_ratio, (it * 100).roundToInt()) } ?: stringResource(if (model.colorBy == GeoColorBy.MAINTENANCE) R.string.infra_map_check_none else R.string.infra_map_state_none),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

private val WIDE = 840.dp
private val LIST_WIDTH = 360.dp
private const val MAP_SHARE = 1.5f
private const val FOCUS_RAISE = 0.28f
private val FIT_PADDING = 36.dp
private val TAP_REACH = 22.dp
private val LINE = 4.dp
private val CASING = 7.dp
private val SMALL_POLE = 3.5.dp
private val LARGE_POLE = 5.5.dp
private val POLE_BORDER = 1.5.dp
private val ACCESS_POINT_HALF = 7.dp
private val MARK_SQUARE = 4.5.dp
private val MARK_PIN = 8.5.dp
private const val MAX_DEFECTS = 3
private val SCALE_WIDTH = 110.dp
private const val KEPT_TILES = 120
private const val MAX_LABELS = 400
