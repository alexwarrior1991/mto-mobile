package com.alejandro.mtomobile.feature.infrastructure

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/*
 * Las cuentas puras del mapa cartográfico de la catenaria, sin Android: de lo que responde mto-configuration
 * (`GET /tracks/map`) y, por avance, de los mapas de producción de cada vía (`GET /tracks/{id}/map` de
 * mto-production), a un modelo de dibujo; y de una latitud y una longitud a un píxel (Web Mercator).
 *
 * Es `geoMapModel.js` de mto-frontend: un cambio allí se trae aquí. Aquí no se decide nada del dominio: qué postes
 * tienen coordenadas, en qué orden van y dónde se corta la línea (`joinsPrevious`) lo dice mto-configuration, y
 * cómo está cada poste y cada vano, mto-production.
 */

// ---- lo que responden los servicios, leído con tolerancia

@Serializable
data class GeoMapDto(
    val profiles: Int? = null,
    val located: Int? = null,
    val tracks: List<GeoTrackDto> = emptyList(),
    val accessPoints: List<GeoAccessPointDto> = emptyList(),
)

@Serializable
data class GeoTrackDto(
    val id: Long = 0,
    val name: String? = null,
    val enabled: Boolean? = null,
    val executionPackageId: Long? = null,
    val executionPackageName: String? = null,
    val profiles: Int? = null,
    val located: Int? = null,
    val poles: List<GeoPoleDto> = emptyList(),
)

@Serializable
data class GeoPoleDto(
    val id: Long = 0,
    val code: String? = null,
    val kp: NumberText? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val poleType: String? = null,
    val enabled: Boolean? = null,
    val joinsPrevious: Boolean? = null,
)

@Serializable
data class GeoAccessPointDto(
    val id: Long = 0,
    val name: String? = null,
    val kind: String? = null,
    val trackId: Long? = null,
    val trackName: String? = null,
    val kp: NumberText? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val enabled: Boolean? = null,
)

/** Del mapa de producción de una vía, lo que aquí se lee: el estado de cada poste y de cada vano, y su avance. */
@Serializable
data class ProductionMapDto(val ratio: Double? = null, val poles: List<ProductionPoleDto> = emptyList(), val spans: List<ProductionSpanDto> = emptyList())

@Serializable
data class ProductionPoleDto(val code: String? = null, val kp: NumberText? = null, val state: String? = null)

@Serializable
data class ProductionSpanDto(val index: Int? = null, val state: String? = null)

// ---- el modelo de dibujo

enum class GeoColorBy { TRACK, PROGRESS }

/** Cómo va el mapa de producción de una vía. */
enum class GeoProgressStatus { LOADING, READY, ERROR }

data class GeoProgress(val status: GeoProgressStatus, val map: ProductionMapDto? = null)

/**
 * El estado de obra de un poste o de la muestra de una vía. `NONE`: sin datos de obra (no casa, o no los hay);
 * `LOADING`: aún no han llegado.
 */
enum class GeoWorkState { DONE, IN_PROGRESS, PENDING, NONE, LOADING }

/** Un punto del mapa: su latitud y su longitud, y dónde cae en el mundo de Mercator (de 0 a 1 en cada eje). */
data class GeoPoint(val lat: Double, val lng: Double) {
    val x: Double = mercatorX(lng)
    val y: Double = mercatorY(lat)
}

/** `[[sur, oeste], [norte, este]]`. */
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double)

/** Un tramo de catenaria: puntos seguidos con el mismo trazo. */
data class GeoSegment(val color: Long, val dashed: Boolean, val points: List<GeoPoint>)

data class GeoPole(
    val id: Long,
    val trackId: Long,
    val trackName: String,
    val packageId: Long?,
    val packageName: String?,
    val code: String,
    /** Tal como lo dio el servicio; se dice en km+m. */
    val kp: String?,
    val poleType: String?,
    val point: GeoPoint,
    val fill: Long,
    val border: Long,
    val enabled: Boolean,
    /** Solo por avance. */
    val state: GeoWorkState?,
)

data class GeoTrack(
    val id: Long,
    val name: String,
    val packageId: Long?,
    val packageName: String?,
    val enabled: Boolean,
    /** Su muestra en la lista. */
    val color: Long,
    val profiles: Int,
    val located: Int,
    /** Solo por avance, y solo con algún poste situado. */
    val progressStatus: GeoProgressStatus?,
    /** El avance de la vía tal como lo da mto-production. */
    val ratio: Double?,
    val segments: List<GeoSegment>,
    val poles: List<GeoPole>,
    val bounds: GeoBounds?,
) {
    val hasCoordinates: Boolean get() = located > 0
}

data class GeoAccessPoint(val id: Long, val name: String, val kind: String?, val trackName: String?, val kp: String?, val point: GeoPoint, val enabled: Boolean)

data class GeoMapModel(
    val colorBy: GeoColorBy,
    /** Las vías, las que no tienen ningún poste situado al final. */
    val tracks: List<GeoTrack>,
    val accessPoints: List<GeoAccessPoint>,
    /** Los recuentos, los del servicio. */
    val trackCount: Int,
    val located: Int,
    val profiles: Int,
    val bounds: GeoBounds?,
) {
    /** Ningún poste de la selección tiene coordenadas: no hay nada que dibujar. */
    val empty: Boolean get() = tracks.none { it.poles.isNotEmpty() }
}

object GeoColors {
    /** Los diez colores de «Por vía», por el orden de la vía en la respuesta y en ciclo. */
    val TRACKS = listOf(0xFF1B7F5C, 0xFF1C7ED6, 0xFFE8590C, 0xFF9C36B5, 0xFFE03131, 0xFF0C8599, 0xFFF08C00, 0xFF5F3DC4, 0xFF2B8A3E, 0xFFC2255C)

    /** El verde oscuro de la marca: los accesos a vía. */
    const val ACCESS_POINT = 0xFF0A5531
    const val WHITE = 0xFFFFFFFF

    /** Los del mapa de producción (su trazo): hecho, en curso y pendiente. */
    const val DONE = 0xFF2B8A3E
    const val IN_PROGRESS = 0xFFE67700
    const val PENDING = 0xFFADB5BD

    /** Sin datos de obra: el relleno y el borde. */
    const val NONE = 0xFFCED4DA
    const val NONE_BORDER = 0xFFADB5BD

    fun track(index: Int): Long = TRACKS[((index % TRACKS.size) + TRACKS.size) % TRACKS.size]

    fun state(state: GeoWorkState): Long = when (state) {
        GeoWorkState.DONE -> DONE
        GeoWorkState.IN_PROGRESS -> IN_PROGRESS
        GeoWorkState.PENDING -> PENDING
        GeoWorkState.NONE, GeoWorkState.LOADING -> NONE
    }
}

/** El relleno de un poste desactivado en el maestro. */
const val GEO_DISABLED_ALPHA = 0.35f

/**
 * El modelo de dibujo del mapa.
 *
 * @param progress por id de vía, su mapa de producción (solo por avance); la que falta se da por «cargando»
 */
fun buildGeoMap(response: GeoMapDto?, colorBy: GeoColorBy = GeoColorBy.TRACK, progress: Map<Long, GeoProgress> = emptyMap()): GeoMapModel {
    val tracks = response?.tracks.orEmpty().mapIndexed { index, track -> geoTrack(track, index, colorBy == GeoColorBy.PROGRESS, progress) }
    val accessPoints = response?.accessPoints.orEmpty().mapNotNull { point ->
        val at = geoPoint(point.latitude, point.longitude) ?: return@mapNotNull null
        GeoAccessPoint(point.id, point.name ?: "#${point.id}", point.kind, point.trackName, point.kp, at, point.enabled != false)
    }
    val located = tracks.sumOf { it.poles.size }
    return GeoMapModel(
        colorBy = colorBy,
        // En la lista, las que no tienen ningún poste situado van al final, en su orden.
        tracks = tracks.filter { it.hasCoordinates } + tracks.filter { !it.hasCoordinates },
        accessPoints = accessPoints,
        trackCount = tracks.size,
        located = response?.located ?: located,
        profiles = response?.profiles ?: tracks.sumOf { it.profiles },
        bounds = boundsOf(tracks.flatMap { track -> track.poles.map { it.point } }),
    )
}

private fun geoTrack(track: GeoTrackDto, index: Int, byProgress: Boolean, progress: Map<Long, GeoProgress>): GeoTrack {
    val color = GeoColors.track(index)
    val located = track.poles.mapNotNull { pole -> geoPoint(pole.latitude, pole.longitude)?.let { pole to it } }
    val state = if (byProgress && located.isNotEmpty()) progressOf(progress[track.id]) else null
    val production = state?.takeIf { it.status == GeoProgressStatus.READY }?.map?.let(::ProductionIndex)
    val name = track.name ?: "#${track.id}"

    val poles = located.map { (pole, point) ->
        val look = if (byProgress) poleLook(production, pole, state?.status) else PoleLook(color, GeoColors.WHITE, null)
        GeoPole(
            id = pole.id, trackId = track.id, trackName = name, packageId = track.executionPackageId, packageName = track.executionPackageName,
            code = pole.code ?: "#${pole.id}", kp = pole.kp, poleType = pole.poleType, point = point,
            fill = look.fill, border = look.border, enabled = pole.enabled != false, state = look.state,
        )
    }
    return GeoTrack(
        id = track.id, name = name, packageId = track.executionPackageId, packageName = track.executionPackageName, enabled = track.enabled != false,
        color = if (byProgress) swatch(state) else color,
        profiles = track.profiles ?: located.size,
        // Los situados son los que se dibujan; de cuántos, lo dice el servicio.
        located = located.size,
        progressStatus = state?.status,
        ratio = state?.takeIf { it.status == GeoProgressStatus.READY }?.map?.ratio,
        segments = segmentsOf(located) { from, to -> if (byProgress) spanLook(production, from, to) else color to false },
        poles = poles,
        bounds = boundsOf(poles.map { it.point }),
    )
}

/**
 * Los tramos de catenaria de una vía: listas de puntos seguidos con el mismo trazo. La línea une cada poste con el
 * anterior solo si el servicio lo dice (`joinsPrevious`): donde no, se corta.
 */
private fun segmentsOf(poles: List<Pair<GeoPoleDto, GeoPoint>>, styleOf: (GeoPoleDto, GeoPoleDto) -> Pair<Long, Boolean>): List<GeoSegment> {
    val segments = ArrayList<GeoSegment>()
    var points: MutableList<GeoPoint>? = null
    for (index in 1 until poles.size) {
        val (from, fromPoint) = poles[index - 1]
        val (to, toPoint) = poles[index]
        if (to.joinsPrevious != true) {
            points = null
            continue
        }
        val (color, dashed) = styleOf(from, to)
        val last = segments.lastOrNull()
        if (points != null && last != null && last.color == color && last.dashed == dashed) {
            points += toPoint
            continue
        }
        points = mutableListOf(fromPoint, toPoint)
        segments += GeoSegment(color, dashed, points)
    }
    return segments
}

/** Sin respuesta todavía, cargando; una respuesta lista sin mapa es un fallo. */
private fun progressOf(own: GeoProgress?): GeoProgress = when {
    own == null -> GeoProgress(GeoProgressStatus.LOADING)
    own.status == GeoProgressStatus.READY && own.map == null -> GeoProgress(GeoProgressStatus.ERROR)
    else -> own
}

/** Los postes de producción por su código (el mismo puede estar dos veces en una vía) y sus vanos por su puesto. */
private class ProductionIndex(map: ProductionMapDto) {
    val poles = map.poles
    private val spans = map.spans
    val byCode: Map<String, List<Int>> = poles.withIndex().groupBy({ it.value.code.orEmpty() }, { it.index })

    fun spanAt(index: Int): ProductionSpanDto? = spans.firstOrNull { it.index == index } ?: spans.getOrNull(index)?.takeIf { it.index == null }

    /** El poste de producción con el mismo código; si hay varios, el de su mismo KP. */
    fun poleOf(pole: GeoPoleDto): ProductionPoleDto? {
        val indexes = byCode[pole.code.orEmpty()].orEmpty()
        if (indexes.isEmpty()) return null
        return poles[indexes.firstOrNull { sameNumber(poles[it].kp, pole.kp) } ?: indexes.first()]
    }
}

private data class PoleLook(val fill: Long, val border: Long, val state: GeoWorkState?)

private fun poleLook(production: ProductionIndex?, pole: GeoPoleDto, status: GeoProgressStatus?): PoleLook {
    if (production == null) return PoleLook(GeoColors.NONE, GeoColors.WHITE, if (status == GeoProgressStatus.LOADING) GeoWorkState.LOADING else GeoWorkState.NONE)
    val known = workState(production.poleOf(pole)?.state)
    // Lo que no casa va hueco, con el borde gris: un relleno gris claro se confundiría con «Pendiente».
    return if (known != null) PoleLook(GeoColors.state(known), GeoColors.WHITE, known) else PoleLook(GeoColors.WHITE, GeoColors.NONE_BORDER, GeoWorkState.NONE)
}

/** El vano de producción entre esos dos mismos códigos, seguidos: su estado; lo demás, gris a trazos. */
private fun spanLook(production: ProductionIndex?, from: GeoPoleDto, to: GeoPoleDto): Pair<Long, Boolean> {
    if (production == null) return GeoColors.NONE to false
    val next = to.code.orEmpty()
    for (index in production.byCode[from.code.orEmpty()].orEmpty()) {
        val following = production.poles.getOrNull(index + 1) ?: continue
        if (following.code.orEmpty() != next) continue
        workState(production.spanAt(index)?.state)?.let { return GeoColors.state(it) to false }
    }
    return GeoColors.NONE_BORDER to true
}

/** La muestra de una vía por avance: gris mientras no hay datos, y después el color del estado de la vía entera. */
private fun swatch(state: GeoProgress?): Long {
    val ratio = state?.takeIf { it.status == GeoProgressStatus.READY }?.map?.ratio?.takeIf { it.isFinite() } ?: return GeoColors.NONE
    return GeoColors.state(if (ratio >= 1) GeoWorkState.DONE else if (ratio > 0) GeoWorkState.IN_PROGRESS else GeoWorkState.PENDING)
}

/** Un estado de mto-production; uno que esta aplicación no conoce no es ninguno. */
private fun workState(state: String?): GeoWorkState? = when (state) {
    "DONE" -> GeoWorkState.DONE
    "IN_PROGRESS" -> GeoWorkState.IN_PROGRESS
    "PENDING" -> GeoWorkState.PENDING
    else -> null
}

private fun geoPoint(latitude: Double?, longitude: Double?): GeoPoint? =
    if (latitude != null && longitude != null && latitude.isFinite() && longitude.isFinite()) GeoPoint(latitude, longitude) else null

private fun sameNumber(one: String?, other: String?): Boolean {
    val a = one?.trim()?.toBigDecimalOrNull() ?: return false
    val b = other?.trim()?.toBigDecimalOrNull() ?: return false
    return a.compareTo(b) == 0
}

fun boundsOf(points: List<GeoPoint>): GeoBounds? {
    if (points.isEmpty()) return null
    return GeoBounds(points.minOf { it.lat }, points.minOf { it.lng }, points.maxOf { it.lat }, points.maxOf { it.lng })
}

// ---- de una latitud y una longitud a un píxel

/** Desde qué zoom se ven los postes, desde cuál son grandes y desde cuál llevan su código: los de las dos webs. */
object GeoZoom {
    const val MIN = 3.0
    const val MAX = 21.0
    const val POLES = 14.0
    const val LARGE_POLES = 17.0
    const val LABELS = 18.0
    /** Al que se acerca el mapa para enseñar un poste buscado. */
    const val POLE_FOCUS = 18.0
    /** Hasta dónde se acerca un encuadre. */
    const val FIT_MAX = 18.0
    /** El último zoom con teselas: más cerca se estiran las de este. */
    const val MAX_NATIVE = 19
}

private const val MAX_MERCATOR_LATITUDE = 85.05112878
private const val EARTH_CIRCUMFERENCE = 40_075_016.686

fun mercatorX(longitude: Double): Double = (longitude + 180.0) / 360.0

fun mercatorY(latitude: Double): Double {
    val radians = latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE) * PI / 180.0
    return (1.0 - ln((1.0 + sin(radians)) / cos(radians)) / PI) / 2.0
}

fun latitudeOf(y: Double): Double = (2.0 * atan(exp(PI * (1.0 - 2.0 * y))) - PI / 2.0) * 180.0 / PI

/** Dónde mira el mapa: su centro en el mundo de Mercator (de 0 a 1) y su zoom. */
data class GeoCamera(val centerX: Double = 0.487, val centerY: Double = 0.378, val zoom: Double = 5.0)

/** El mapa en una pantalla: de un punto del mundo a un píxel y vuelta. [tileSize]: los píxeles de una tesela de 256. */
data class GeoViewport(val camera: GeoCamera, val width: Float, val height: Float, val tileSize: Float) {
    /** Los píxeles del mundo entero a este zoom. */
    val world: Double get() = tileSize * 2.0.pow(camera.zoom)

    fun screenX(x: Double): Float = ((x - camera.centerX) * world + width / 2.0).toFloat()
    fun screenY(y: Double): Float = ((y - camera.centerY) * world + height / 2.0).toFloat()
    fun worldX(px: Float): Double = camera.centerX + (px - width / 2.0) / world
    fun worldY(py: Float): Double = camera.centerY + (py - height / 2.0) / world

    fun contains(point: GeoPoint, margin: Float = 0f): Boolean {
        val x = screenX(point.x)
        val y = screenY(point.y)
        return x >= -margin && y >= -margin && x <= width + margin && y <= height + margin
    }

    /** Arrastrado esos píxeles. */
    fun panned(dx: Float, dy: Float): GeoCamera = camera.copy(centerX = camera.centerX - dx / world, centerY = camera.centerY - dy / world).clamped()

    /** Con otro zoom, dejando bajo el dedo lo que había. */
    fun zoomed(zoom: Double, focusX: Float = width / 2f, focusY: Float = height / 2f): GeoCamera {
        val target = zoom.coerceIn(GeoZoom.MIN, GeoZoom.MAX)
        val x = worldX(focusX)
        val y = worldY(focusY)
        val world = tileSize * 2.0.pow(target)
        return GeoCamera(x - (focusX - width / 2.0) / world, y - (focusY - height / 2.0) / world, target).clamped()
    }
}

private fun GeoCamera.clamped() = copy(centerX = centerX.coerceIn(0.0, 1.0), centerY = centerY.coerceIn(0.0, 1.0), zoom = zoom.coerceIn(GeoZoom.MIN, GeoZoom.MAX))

/** La cámara que encuadra esos límites con su margen. Un solo punto, o todos en el mismo sitio, a un zoom que lo enseña. */
fun fitCamera(bounds: GeoBounds, width: Float, height: Float, tileSize: Float, padding: Float, maxZoom: Double = GeoZoom.FIT_MAX): GeoCamera {
    val west = mercatorX(bounds.west)
    val east = mercatorX(bounds.east)
    val north = mercatorY(bounds.north)
    val south = mercatorY(bounds.south)
    val spanX = east - west
    val spanY = south - north
    val roomX = max(width - 2 * padding, 1f)
    val roomY = max(height - 2 * padding, 1f)
    val zoom = if (spanX <= 0.0 && spanY <= 0.0) {
        min(maxZoom, GeoZoom.LARGE_POLES)
    } else {
        min(if (spanX > 0) log2(roomX / (spanX * tileSize)) else maxZoom, if (spanY > 0) log2(roomY / (spanY * tileSize)) else maxZoom)
    }
    return GeoCamera((west + east) / 2.0, (north + south) / 2.0, zoom.coerceIn(GeoZoom.MIN, maxZoom))
}

/** La escala métrica: una longitud redonda (1, 2 o 5 por una potencia de diez) que cabe en [maxWidth] píxeles. */
data class GeoScale(val metres: Int, val width: Float)

fun geoScale(viewport: GeoViewport, maxWidth: Float): GeoScale? {
    val metresPerPixel = cos(latitudeOf(viewport.camera.centerY) * PI / 180.0) * EARTH_CIRCUMFERENCE / viewport.world
    if (!metresPerPixel.isFinite() || metresPerPixel <= 0) return null
    val most = metresPerPixel * maxWidth
    if (most < 1) return null
    val magnitude = 10.0.pow(floor(log10(most)))
    val nice = listOf(5, 2, 1).first { it * magnitude <= most } * magnitude
    return GeoScale(nice.toInt(), (nice / metresPerPixel).toFloat())
}

/** El poste más cercano a un toque, a [radius] píxeles como mucho. Solo donde los postes se ven. */
fun poleAt(model: GeoMapModel, viewport: GeoViewport, x: Float, y: Float, radius: Float): GeoPole? {
    if (viewport.camera.zoom < GeoZoom.POLES) return null
    var best: GeoPole? = null
    var bestDistance = radius * radius
    for (track in model.tracks) for (pole in track.poles) {
        val dx = viewport.screenX(pole.point.x) - x
        val dy = viewport.screenY(pole.point.y) - y
        val distance = dx * dx + dy * dy
        if (distance <= bestDistance) {
            best = pole
            bestDistance = distance
        }
    }
    return best
}

/**
 * Los postes cuyo código casa con lo buscado, sin mayúsculas ni tildes: primero los que empiezan por ello, después
 * los que lo contienen, en el orden del mapa. Sin nada escrito, ninguno.
 */
fun findPoles(model: GeoMapModel, query: String, limit: Int = 8): List<GeoPole> {
    val wanted = searchable(query)
    if (wanted.isEmpty()) return emptyList()
    val matches = model.tracks.asSequence().flatMap { it.poles }.map { it to searchable(it.code) }.filter { wanted in it.second }.toList()
    return (matches.filter { it.second.startsWith(wanted) } + matches.filterNot { it.second.startsWith(wanted) }).take(limit).map { it.first }
}

fun accessPointAt(model: GeoMapModel, viewport: GeoViewport, x: Float, y: Float, radius: Float): GeoAccessPoint? =
    model.accessPoints.map { it to (viewport.screenX(it.point.x) - x).let { dx -> dx * dx } + (viewport.screenY(it.point.y) - y).let { dy -> dy * dy } }
        .filter { it.second <= radius * radius }.minByOrNull { it.second }?.first

// ---- las teselas del fondo

/**
 * La plantilla de teselas del entorno, si vale: una URL `http(s)` de un solo host con `{z}`, `{x}` e `{y}` y ningún
 * otro hueco (ni `{s}`), sin espacios. La que no vale no es ninguna: el mapa se dibuja sobre fondo liso.
 */
fun tileTemplate(raw: String?): String? {
    val url = raw?.trim().orEmpty()
    if (url.isEmpty() || url.any { it.isWhitespace() }) return null
    if (!url.startsWith("https://") && !url.startsWith("http://")) return null
    if (listOf("{z}", "{x}", "{y}").any { url.split(it).size != 2 }) return null
    val rest = url.replace("{z}", "").replace("{x}", "").replace("{y}", "")
    if ('{' in rest || '}' in rest) return null
    // El host va antes del primer hueco: una plantilla no elige a quién se le pide.
    val host = url.substringAfter("://").substringBefore('/')
    if (host.isEmpty() || '{' in host) return null
    return url
}

data class GeoTile(val z: Int, val x: Int, val y: Int) {
    fun url(template: String): String = template.replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())
}

/** Una tesela en la pantalla: cuál es, y dónde y con qué lado se pinta. */
data class GeoTilePlace(val tile: GeoTile, val left: Float, val top: Float, val size: Float)

/** Las teselas que cubren la pantalla, al zoom entero de la cámara (y como mucho al último con teselas). */
fun visibleTiles(viewport: GeoViewport): List<GeoTilePlace> {
    val z = floor(viewport.camera.zoom).toInt().coerceIn(0, GeoZoom.MAX_NATIVE)
    val count = 1 shl z
    val size = (viewport.world / count).toFloat()
    val firstX = floor(viewport.worldX(0f) * count).toInt()
    val lastX = floor(viewport.worldX(viewport.width) * count).toInt()
    val firstY = floor(viewport.worldY(0f) * count).toInt().coerceIn(0, count - 1)
    val lastY = floor(viewport.worldY(viewport.height) * count).toInt().coerceIn(0, count - 1)
    val places = ArrayList<GeoTilePlace>()
    for (x in firstX.coerceIn(0, count - 1)..lastX.coerceIn(0, count - 1)) for (y in firstY..lastY) {
        places += GeoTilePlace(GeoTile(z, x, y), viewport.screenX(x.toDouble() / count), viewport.screenY(y.toDouble() / count), size)
    }
    return places
}
