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
data class ProductionPoleDto(val code: String? = null, val kp: NumberText? = null, val state: String? = null, val profileId: NumberText? = null)

@Serializable
data class ProductionSpanDto(val index: Int? = null, val state: String? = null)

/**
 * Del mapa de mantenimiento (`GET /reports/map` de mto-maintenance), lo que aquí se lee: de cada vía, cómo va la
 * revisión de cada poste, sus seccionadores y aisladores con su sitio sobre el eje de los postes (el poste `i` está en
 * `i`), y sus defectos. `sourceEntityId` es el id del perfil en mto-configuration: con él se casa cada poste.
 */
@Serializable
data class MaintenanceMapDto(val tracks: List<MaintenanceTrackDto> = emptyList())

@Serializable
data class MaintenanceTrackDto(
    val trackId: Long? = null,
    val ratio: Double? = null,
    val poles: List<MaintenancePoleDto> = emptyList(),
    val equipment: List<MaintenanceEquipmentDto> = emptyList(),
    val defects: List<MaintenanceDefectDto> = emptyList(),
)

@Serializable
data class MaintenancePoleDto(
    val id: String? = null,
    val sourceEntityId: NumberText? = null,
    val name: String? = null,
    val kp: NumberText? = null,
    val state: String? = null,
    val lastCheckedOn: String? = null,
    val dueOn: String? = null,
)

@Serializable
data class MaintenanceEquipmentDto(
    val id: String? = null,
    val type: String? = null,
    val name: String? = null,
    val position: Double? = null,
    val state: String? = null,
    val lastCheckedOn: String? = null,
    val dueOn: String? = null,
)

@Serializable
data class MaintenanceDefectDto(
    val id: String? = null,
    val code: String? = null,
    val severity: String? = null,
    val open: Boolean? = null,
    val description: String? = null,
    val days: Long? = null,
    val assetId: String? = null,
    val assetName: String? = null,
    val assetType: String? = null,
    val position: Double? = null,
)

// ---- el modelo de dibujo

/** Por vía, por el avance de la obra (mto-production) o por cómo va la revisión (mto-maintenance). */
enum class GeoColorBy { TRACK, PROGRESS, MAINTENANCE }

/** El mapa de mantenimiento de la selección y cómo va su lectura. */
data class GeoMaintenance(val status: GeoProgressStatus, val map: MaintenanceMapDto? = null)

/** Lo que mantenimiento dice de un poste o de un equipo: cuándo se revisó, cuándo toca y cuántos defectos tiene. */
data class GeoCare(val lastCheckedOn: String?, val dueOn: String?, val openDefects: Int, val resolvedDefects: Int)

data class GeoDefect(val code: String, val severity: String?, val open: Boolean, val days: Long?, val description: String?)

enum class GeoMarkKind { EQUIPMENT, DEFECTS }

/**
 * Una marca de mantenimiento sobre el mapa: un seccionador o un aislador (un cuadrado del color de su revisión, que se
 * ve con los postes) o los defectos de un sitio (un aviso, siempre a la vista, del color del más grave).
 * [dx] y [dy]: lo que se aparta de su punto, en dp, para no tapar el poste.
 */
data class GeoMark(
    val id: String,
    val kind: GeoMarkKind,
    val point: GeoPoint,
    val color: Long,
    val hollow: Boolean,
    val assetType: String?,
    val assetName: String,
    val state: GeoWorkState?,
    val care: GeoCare?,
    val defects: List<GeoDefect>,
    val dx: Float,
    val dy: Float,
)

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
    /** Solo por avance o por mantenimiento. */
    val state: GeoWorkState?,
    /** Solo por mantenimiento, y solo si mantenimiento conoce el poste. */
    val care: GeoCare? = null,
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
    /** Solo por mantenimiento: sus equipos y sus defectos, en su sitio. */
    val marks: List<GeoMark> = emptyList(),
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

    /** Los del panel y del mapa de mantenimiento de las webs: revisado, en curso y pendiente. */
    const val CHECKED = 0xFF17804A
    const val CHECKING = 0xFF80CF9E
    const val UNCHECKED = 0xFFC5CFC9

    /** Lo que mantenimiento no sabe decir: un equipo sin estado, una gravedad que no se conoce. */
    const val UNKNOWN = 0xFF868E96

    /** Las gravedades de un defecto, de la más grave a la más leve, con su color. */
    val SEVERITIES = linkedMapOf("CRITICAL" to 0xFF93164A, "HIGH" to 0xFFE2510F, "MEDIUM" to 0xFFE8A400, "LOW" to 0xFF3B82C4)

    fun track(index: Int): Long = TRACKS[((index % TRACKS.size) + TRACKS.size) % TRACKS.size]

    /** El color de un estado: el de la obra o, por mantenimiento, el de la revisión. */
    fun state(state: GeoWorkState, colorBy: GeoColorBy = GeoColorBy.PROGRESS): Long = when (state) {
        GeoWorkState.DONE -> if (colorBy == GeoColorBy.MAINTENANCE) CHECKED else DONE
        GeoWorkState.IN_PROGRESS -> if (colorBy == GeoColorBy.MAINTENANCE) CHECKING else IN_PROGRESS
        GeoWorkState.PENDING -> if (colorBy == GeoColorBy.MAINTENANCE) UNCHECKED else PENDING
        GeoWorkState.NONE, GeoWorkState.LOADING -> NONE
    }

    fun severity(severity: String?): Long = SEVERITIES[severity] ?: UNKNOWN
}

/** El relleno de un poste desactivado en el maestro. */
const val GEO_DISABLED_ALPHA = 0.35f

/**
 * El modelo de dibujo del mapa.
 *
 * @param progress por id de vía, su mapa de producción (solo por avance); la que falta se da por «cargando»
 * @param maintenance el mapa de mantenimiento de la selección (solo por mantenimiento); sin él, «cargando»
 */
fun buildGeoMap(
    response: GeoMapDto?,
    colorBy: GeoColorBy = GeoColorBy.TRACK,
    progress: Map<Long, GeoProgress> = emptyMap(),
    maintenance: GeoMaintenance? = null,
): GeoMapModel {
    val care = if (colorBy == GeoColorBy.MAINTENANCE) MaintenanceIndex(response, maintenance) else null
    val states = care?.progress ?: progress
    val tracks = response?.tracks.orEmpty().mapIndexed { index, track -> geoTrack(track, index, colorBy, states, care) }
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
        marks = care?.marks.orEmpty(),
    )
}

private fun geoTrack(track: GeoTrackDto, index: Int, colorBy: GeoColorBy, progress: Map<Long, GeoProgress>, care: MaintenanceIndex?): GeoTrack {
    val byProgress = colorBy != GeoColorBy.TRACK
    val color = GeoColors.track(index)
    val located = track.poles.mapNotNull { pole -> geoPoint(pole.latitude, pole.longitude)?.let { pole to it } }
    val state = if (byProgress && located.isNotEmpty()) progressOf(progress[track.id]) else null
    val production = state?.takeIf { it.status == GeoProgressStatus.READY }?.map?.let(::ProductionIndex)
    val name = track.name ?: "#${track.id}"

    val poles = located.map { (pole, point) ->
        val look = if (byProgress) poleLook(production, pole, state?.status, colorBy) else PoleLook(color, GeoColors.WHITE, null)
        GeoPole(
            id = pole.id, trackId = track.id, trackName = name, packageId = track.executionPackageId, packageName = track.executionPackageName,
            code = pole.code ?: "#${pole.id}", kp = pole.kp, poleType = pole.poleType, point = point,
            fill = look.fill, border = look.border, enabled = pole.enabled != false, state = look.state, care = care?.careOf(pole.id),
        )
    }
    return GeoTrack(
        id = track.id, name = name, packageId = track.executionPackageId, packageName = track.executionPackageName, enabled = track.enabled != false,
        color = if (byProgress) swatch(state, colorBy) else color,
        profiles = track.profiles ?: located.size,
        // Los situados son los que se dibujan; de cuántos, lo dice el servicio.
        located = located.size,
        progressStatus = state?.status,
        ratio = state?.takeIf { it.status == GeoProgressStatus.READY }?.map?.ratio,
        segments = segmentsOf(located) { from, to -> if (byProgress) spanLook(production, from, to, colorBy) else color to false },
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

/**
 * Los postes de producción por su código (el mismo puede estar dos veces en una vía), y por el id de su perfil si lo
 * dicen, y sus vanos por su puesto.
 */
private class ProductionIndex(map: ProductionMapDto) {
    val poles = map.poles
    private val spans = map.spans
    private val byCode: Map<String, List<Int>> = poles.withIndex().groupBy({ it.value.code.orEmpty() }, { it.index })
    private val byProfile: Map<String, Int> = poles.withIndex().mapNotNull { (index, pole) -> pole.profileId?.let { it to index } }.toMap()

    /** Dónde está ese poste: por su perfil si quien colorea los dice, y si no, por su código. */
    fun indexesOf(pole: GeoPoleDto): List<Int> =
        if (byProfile.isNotEmpty()) listOfNotNull(byProfile[pole.id.toString()]) else byCode[pole.code.orEmpty()].orEmpty()

    fun spanAt(index: Int): ProductionSpanDto? = spans.firstOrNull { it.index == index } ?: spans.getOrNull(index)?.takeIf { it.index == null }

    /** El poste de producción de ese perfil o con su mismo código; si hay varios, el de su mismo KP. */
    fun poleOf(pole: GeoPoleDto): ProductionPoleDto? {
        val indexes = indexesOf(pole)
        if (indexes.isEmpty()) return null
        return poles[indexes.firstOrNull { sameNumber(poles[it].kp, pole.kp) } ?: indexes.first()]
    }
}

private data class PoleLook(val fill: Long, val border: Long, val state: GeoWorkState?)

private fun poleLook(production: ProductionIndex?, pole: GeoPoleDto, status: GeoProgressStatus?, colorBy: GeoColorBy): PoleLook {
    if (production == null) return PoleLook(GeoColors.NONE, GeoColors.WHITE, if (status == GeoProgressStatus.LOADING) GeoWorkState.LOADING else GeoWorkState.NONE)
    val known = workState(production.poleOf(pole)?.state)
    // Lo que no casa va hueco, con el borde gris: un relleno gris claro se confundiría con «Pendiente».
    return if (known != null) PoleLook(GeoColors.state(known, colorBy), GeoColors.WHITE, known) else PoleLook(GeoColors.WHITE, GeoColors.NONE_BORDER, GeoWorkState.NONE)
}

/** El vano de producción entre esos dos mismos postes, seguidos: su estado; lo demás, gris a trazos. */
private fun spanLook(production: ProductionIndex?, from: GeoPoleDto, to: GeoPoleDto, colorBy: GeoColorBy): Pair<Long, Boolean> {
    if (production == null) return GeoColors.NONE to false
    val next = production.indexesOf(to)
    for (index in production.indexesOf(from)) {
        if (index + 1 !in next) continue
        workState(production.spanAt(index)?.state)?.let { return GeoColors.state(it, colorBy) to false }
    }
    return GeoColors.NONE_BORDER to true
}

/** La muestra de una vía por avance: gris mientras no hay datos, y después el color del estado de la vía entera. */
private fun swatch(state: GeoProgress?, colorBy: GeoColorBy): Long {
    val ratio = state?.takeIf { it.status == GeoProgressStatus.READY }?.map?.ratio?.takeIf { it.isFinite() } ?: return GeoColors.NONE
    return GeoColors.state(if (ratio >= 1) GeoWorkState.DONE else if (ratio > 0) GeoWorkState.IN_PROGRESS else GeoWorkState.PENDING, colorBy)
}

/**
 * El mantenimiento sobre el mapa (`geoMapMaintenance.js` de mto-frontend): de lo que responde mto-maintenance y de los
 * postes con coordenadas, a lo que pinta el mapa. Cada poste y el vano que sale de él van del color de su revisión; los
 * seccionadores y los aisladores, en su sitio, y encima, los defectos. Dónde va cada cosa lo dice el servicio
 * (`position`, sobre los postes de su vía en su orden): aquí solo se pasa a coordenadas, entre los dos postes que la
 * tienen en medio. Lo que no tiene sitio, o cae donde ningún poste está situado, no se pinta.
 */
private class MaintenanceIndex(response: GeoMapDto?, maintenance: GeoMaintenance?) {
    private val status = maintenance?.status ?: GeoProgressStatus.LOADING
    private val tracks = maintenance?.map?.takeIf { status == GeoProgressStatus.READY }?.tracks.orEmpty().filter { it.trackId != null }
    private val byTrack = tracks.associateBy { it.trackId }
    private val poles: Map<String, Pair<MaintenancePoleDto, MaintenanceTrackDto>> =
        tracks.flatMap { track -> track.poles.mapNotNull { pole -> pole.sourceEntityId?.let { it to (pole to track) } } }.toMap()

    /** El avance de cada vía con la forma de un mapa de producción: sus postes por su perfil y, de cada vano, el estado del poste del que sale. */
    val progress: Map<Long, GeoProgress> = response?.tracks.orEmpty().associate { track ->
        val own = byTrack[track.id]
        track.id to when {
            status != GeoProgressStatus.READY || maintenance?.map == null -> GeoProgress(if (status == GeoProgressStatus.READY) GeoProgressStatus.ERROR else status)
            // Una vía de la que mantenimiento no dice nada se queda sin datos: no es un fallo.
            own == null -> GeoProgress(GeoProgressStatus.READY, ProductionMapDto())
            else -> {
                val states = own.poles.map { checkState(it.state) }
                GeoProgress(
                    GeoProgressStatus.READY,
                    ProductionMapDto(
                        own.ratio,
                        own.poles.mapIndexed { index, pole -> ProductionPoleDto(pole.name, pole.kp, states[index], pole.sourceEntityId ?: "") },
                        states.mapIndexed { index, state -> ProductionSpanDto(index, state) },
                    ),
                )
            }
        }
    }

    val marks: List<GeoMark> = tracks.flatMap { track ->
        val coordinates = response?.tracks.orEmpty().firstOrNull { it.id == track.trackId }?.poles.orEmpty()
            .mapNotNull { pole -> geoPoint(pole.latitude, pole.longitude)?.let { pole.id.toString() to it } }.toMap()
        val equipment = track.equipment.mapNotNull { item ->
            val place = between(track, coordinates, item.position) ?: return@mapNotNull null
            val state = workState(checkState(item.state))
            GeoMark(
                id = "equipment-${item.id}", kind = GeoMarkKind.EQUIPMENT, point = place,
                color = state?.let { GeoColors.state(it, GeoColorBy.MAINTENANCE) } ?: GeoColors.UNKNOWN, hollow = false,
                assetType = item.type, assetName = item.name.orEmpty(), state = state ?: GeoWorkState.NONE,
                care = careOf(track, item.id, item.lastCheckedOn, item.dueOn), defects = defectsOf(track, item.id),
                // Un seccionador va en su poste: se aparta para que se vean los dos.
                dx = if (item.type == "DISCONNECTOR") 11f else 0f, dy = 0f,
            )
        }
        // Los defectos de una vía por su activo y su sitio: un tramo puede tenerlos en varios.
        val pins = track.defects.filter { it.position != null }.groupBy { "${it.assetId}@${it.position}" }.values.mapNotNull { members ->
            val place = between(track, coordinates, members.first().position) ?: return@mapNotNull null
            val defects = sorted(members)
            val worst = defects.first()
            GeoMark(
                id = "defect-${worst.id}", kind = GeoMarkKind.DEFECTS, point = place, color = GeoColors.severity(worst.severity), hollow = worst.open != true,
                assetType = worst.assetType, assetName = worst.assetName.orEmpty(), state = null, care = null, defects = defects.map(::geoDefect), dx = 0f, dy = -13f,
            )
        }
        equipment + pins
    }

    /** Lo que mantenimiento dice del poste de ese perfil. */
    fun careOf(profileId: Long): GeoCare? = poles[profileId.toString()]?.let { (pole, track) -> careOf(track, pole.id, pole.lastCheckedOn, pole.dueOn) }

    private fun careOf(track: MaintenanceTrackDto, assetId: String?, lastCheckedOn: String?, dueOn: String?): GeoCare {
        val defects = track.defects.filter { assetId != null && it.assetId == assetId }
        val open = defects.count { it.open == true }
        return GeoCare(lastCheckedOn, dueOn, open, defects.size - open)
    }

    private fun defectsOf(track: MaintenanceTrackDto, assetId: String?): List<GeoDefect> =
        sorted(track.defects.filter { assetId != null && it.assetId == assetId }).map(::geoDefect)

    /** Los abiertos primero; de ellos, los más graves, y de los iguales, los más viejos. */
    private fun sorted(defects: List<MaintenanceDefectDto>): List<MaintenanceDefectDto> {
        val order = GeoColors.SEVERITIES.keys.toList()
        return defects.sortedWith(
            compareByDescending<MaintenanceDefectDto> { it.open == true }
                .thenBy { order.indexOf(it.severity).let { rank -> if (rank < 0) order.size else rank } }
                .thenByDescending { it.days ?: 0 },
        )
    }

    private fun geoDefect(defect: MaintenanceDefectDto) = GeoDefect(defect.code ?: "", defect.severity, defect.open == true, defect.days, defect.description)

    /** Las coordenadas de una posición: las de su poste o, entre dos, la parte que toque; con uno solo situado, las de ese. */
    private fun between(track: MaintenanceTrackDto, coordinates: Map<String, GeoPoint>, position: Double?): GeoPoint? {
        if (position == null || !position.isFinite() || track.poles.isEmpty()) return null
        val at = position.coerceIn(0.0, (track.poles.size - 1).toDouble())
        val from = coordinates[track.poles[floor(at).toInt()].sourceEntityId]
        val to = coordinates[track.poles[kotlin.math.ceil(at).toInt()].sourceEntityId]
        if (from == null || to == null) return from ?: to
        val part = at - floor(at)
        return GeoPoint(from.lat + (to.lat - from.lat) * part, from.lng + (to.lng - from.lng) * part)
    }

    /** Un estado de revisión de mto-maintenance, dicho como uno de obra: revisado es hecho. */
    private fun checkState(state: String?): String? = if (state == "CHECKED") "DONE" else state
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

/**
 * La marca de mantenimiento más cercana a un toque. Los avisos de defectos se ven siempre; los equipos, con los postes.
 * [density]: los píxeles de un dp, para lo que cada marca se aparta de su punto.
 */
fun markAt(model: GeoMapModel, viewport: GeoViewport, x: Float, y: Float, radius: Float, density: Float): GeoMark? =
    model.marks.asSequence()
        .filter { it.kind == GeoMarkKind.DEFECTS || viewport.camera.zoom >= GeoZoom.POLES }
        .map { mark ->
            val dx = viewport.screenX(mark.point.x) + mark.dx * density - x
            val dy = viewport.screenY(mark.point.y) + mark.dy * density - y
            mark to dx * dx + dy * dy
        }
        .filter { it.second <= radius * radius }
        // A igual distancia, el aviso gana al equipo.
        .minWithOrNull(compareBy<Pair<GeoMark, Float>> { it.second }.thenBy { it.first.kind != GeoMarkKind.DEFECTS })?.first

fun accessPointAt(model: GeoMapModel, viewport: GeoViewport, x: Float, y: Float, radius: Float): GeoAccessPoint? =
    model.accessPoints.map { it to (viewport.screenX(it.point.x) - x).let { dx -> dx * dx } + (viewport.screenY(it.point.y) - y).let { dy -> dy * dy } }
        .filter { it.second <= radius * radius }.minByOrNull { it.second }?.first

/**
 * Un punto para la aplicación de mapas del teléfono (`geo:`), con su nombre: «cómo llegar» a un poste. Las coordenadas,
 * con seis decimales y punto; el nombre lo codifica quien abre el enlace.
 */
fun directionsUri(point: GeoPoint, encodedLabel: String): String {
    val at = String.format(java.util.Locale.ROOT, "%.6f,%.6f", point.lat, point.lng)
    return "geo:$at?q=$at($encodedLabel)"
}

/** Un día del servicio, 2026-03-01, como 01/03/2026: sin pasar por ninguna zona. Lo que no lo es, nada. */
fun dayText(day: String?): String? = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$").find(day.orEmpty())?.destructured?.let { (year, month, date) -> "$date/$month/$year" }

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

/**
 * Las teselas de lo que se ve, para guardarlas: las del zoom de la cámara y las de los [extraZooms] siguientes, que es
 * lo que se verá al acercarse. Zoom a zoom, y se para antes del que haría pasar de [limit]: una descarga acotada, que
 * un servidor de teselas no es para bajarse una región entera.
 */
fun tilesToSave(viewport: GeoViewport, extraZooms: Int = 3, limit: Int = 600): List<GeoTile> {
    val base = floor(viewport.camera.zoom).toInt().coerceIn(0, GeoZoom.MAX_NATIVE)
    val tiles = ArrayList<GeoTile>()
    for (z in base..min(base + extraZooms, GeoZoom.MAX_NATIVE)) {
        val count = 1 shl z
        fun index(world: Double) = floor(world * count).toInt().coerceIn(0, count - 1)
        val xs = index(viewport.worldX(0f))..index(viewport.worldX(viewport.width))
        val ys = index(viewport.worldY(0f))..index(viewport.worldY(viewport.height))
        if (tiles.size + xs.count() * ys.count() > limit) break
        for (x in xs) for (y in ys) tiles += GeoTile(z, x, y)
    }
    return tiles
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
