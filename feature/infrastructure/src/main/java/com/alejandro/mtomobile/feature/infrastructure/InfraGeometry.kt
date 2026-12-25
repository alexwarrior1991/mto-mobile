package com.alejandro.mtomobile.feature.infrastructure

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * Las cuentas de los dos dibujos, sin Compose: se prueban en JVM y la pantalla solo las pinta.
 *
 * La sección de un perfil es el port de `profileDrawing.js` de mto-frontend (y de `ProfileDrawing` de
 * mto-backoffice): un cambio en aquellas cuentas se trae aquí.
 */

/** Una medida para dibujar: su valor en mm (o `null` si el perfil no la trae) y lo que se dibuja. */
data class Measure(val value: Double?, val drawn: Double) {
    /** No viene: se dibuja con un valor típico, a trazos y sin cota. */
    val assumed: Boolean get() = value == null
}

/** Un punto en mm: x hacia la derecha desde el eje de la vía, y hacia arriba desde la cabeza del carril. */
data class Point(val x: Double, val y: Double)

/**
 * Qué sujeta la catenaria en un perfil: un poste con su macizo, un pendolón colgado del dintel de un pórtico (o
 * de una viga), un pendolón colgado de la bóveda de un túnel, un soporte atornillado a un muro, o el soporte de
 * la catenaria rígida, que no lleva ni poste ni ménsula.
 */
enum class SupportStructure { MAST, PORTAL, TUNNEL, WALL, RIGID }

/** Una varilla del soporte de catenaria rígida: su x, y de dónde (el travesaño) a dónde (la bóveda) sube, en mm. */
data class SectionRod(val x: Double, val from: Double, val to: Double)

/**
 * El soporte de catenaria rígida de un hilo, en mm: dónde acaba por arriba el carril conductor, el travesaño
 * (de [barX1] a [barX2], a [barY]) y las dos varillas que lo cuelgan de la bóveda.
 */
data class RigidSupport(val railTop: Double, val barX1: Double, val barX2: Double, val barY: Double, val rods: List<SectionRod>)

/** El tubo de un pendolón en mm: de [x1] a [x2], de su base ([from]) al dintel o a la bóveda ([to]). */
data class SectionTube(val x1: Double, val x2: Double, val from: Double, val to: Double)

/**
 * Una ménsula en la sección: sus puntos, y el texto de cada una de sus cotas tal como lo dio el servicio. En
 * catenaria rígida no hay ménsula: [rigid] trae su soporte, y de lo demás solo valen el hilo de contacto
 * ([contact], [cwHeight], [stagger] y sus textos).
 */
data class SectionArm(
    val index: Int,
    val contact: Point,
    val messenger: Point,
    val root: Point,
    val hinge: Point,
    val upperHinge: Point,
    val bracketEnd: Point,
    val stayEnd: Point,
    val registrationFrom: Point,
    val registrationTo: Point,
    /** La péndola del tubo de atirantado: su x, y de dónde a dónde baja. */
    val dropper: Triple<Double, Double, Double>?,
    val withSteadyArm: Boolean,
    val cwHeight: Measure,
    val systemHeight: Measure,
    val stagger: Measure,
    val cwText: String,
    val systemText: String,
    val staggerText: String,
    val rigid: RigidSupport? = null,
)

/** La sección de un perfil por su poste, en mm, con lo que hace falta para pintarla a cualquier tamaño. */
data class ProfileSection(
    val tunnel: Boolean,
    val gauge: Measure,
    val railToBase: Measure,
    val supportHeight: Measure,
    val baseY: Double,
    val hingeY: Double,
    val topY: Double,
    val groundY: Double,
    val foundationBottom: Double,
    val arms: List<SectionArm>,
    val left: Double,
    val right: Double,
    val bottom: Double,
    val top: Double,
    val gaugeText: String,
    val railToBaseText: String,
    val supportHeightText: String,
    val structure: SupportStructure = SupportStructure.MAST,
    /** De dónde cuelga lo que cuelga: el dintel de un pórtico o la clave de la bóveda, en mm. */
    val structureY: Double = topY,
    val tube: SectionTube? = null,
) {
    /** El intradós de la bóveda en mm: la clave sobre el centro del dibujo y los bordes algo más bajos. */
    fun vaultY(x: Double): Double = vaultY(x, structureY, left, right)
}

private fun vaultY(x: Double, structureY: Double, left: Double, right: Double): Double {
    val t = 2 * ((x - left) / (right - left)) - 1
    return structureY - SectionConstants.VAULT_SAG * t * t
}

object SectionConstants {
    /** La mitad del ancho de vía, en mm (1.435 entre caras activas). */
    const val RAIL_HALF = 717.5
    const val POLE_WIDTH = 300.0
    const val FOUNDATION_HALF = 450.0
    const val FOUNDATION_DEPTH = 900.0

    /** Los valores típicos con los que se dibuja lo que falta (la sección tipo del OCS), en mm y grados. */
    const val GAUGE = 2500.0
    const val RAIL_TO_BASE = 550.0
    const val SUPPORT_HEIGHT = 6000.0
    const val TUNNEL_SUPPORT_HEIGHT = 200.0
    const val CW_HEIGHT = 5500.0
    const val SYSTEM_HEIGHT = 1400.0
    const val ARM_LENGTH = 1150.0
    const val ARM_ANGLE = 8.0

    /** El tubo de un pendolón, más fino que un poste; el canto del dintel y el grosor de la bóveda, como se dibujan. */
    const val DROP_TUBE_WIDTH = 160.0
    const val BEAM_DEPTH = 450.0
    const val VAULT_DEPTH = 420.0
    const val VAULT_SAG = 700.0

    /** El soporte de catenaria rígida: el carril conductor, su aislador, el travesaño y sus varillas. */
    const val RIGID_RAIL_HEIGHT = 130.0
    const val RIGID_RAIL_WIDTH = 70.0
    const val RIGID_INSULATOR = 320.0
    const val RIGID_BAR_HALF = 550.0
    const val RIGID_BAR_DEPTH = 70.0
    const val RIGID_ROD_OFFSET = 420.0
    const val RIGID_ROD = 600.0

    /** Lo típico de lo que no es un poste: un pendolón (gálibo, base sobre el carril, soporte corto) y un soporte de muro. */
    const val HANGING_GAUGE = 1800.0
    const val HANGING_RAIL_TO_BASE = -5200.0
    const val HANGING_SUPPORT_HEIGHT = 200.0
    const val WALL_RAIL_TO_BASE = -4500.0
    const val WALL_SUPPORT_HEIGHT = 900.0
}

private fun codeOf(reference: LovRef?): String = reference?.code.orEmpty().trim().uppercase().replace(Regex("\\s+"), " ")

private val TUNNEL_CODE = Regex("S-?[123]T")
private val WALL_CODE = Regex("(.*\\s)?S-?[123]T-?[WHRL]")
private val PORTAL_CODES = listOf(Regex("S[123](/B7|\\(DIAG\\)|-CLAMP|-R)?"), Regex("C-27[2-5]B?"), Regex("S-?[123]T-?B\\d"))

/** Qué estructura nombra un código del catálogo de soportes (o de postes, donde a veces se apunta el soporte). */
private fun structureOfCode(code: String): SupportStructure? = when {
    code == "OCR SUPPORT" -> SupportStructure.RIGID
    // Soporte en túnel para una, dos o tres ménsulas: cuelga de la bóveda.
    TUNNEL_CODE.matches(code) -> SupportStructure.TUNNEL
    // Soporte en muro (tipos W, H, R y L), también con su suplemento («SUPL-5 + S-1T-W»).
    WALL_CODE.matches(code) -> SupportStructure.WALL
    // Soporte en el dintel de un pórtico o de un semipórtico, silleta en una viga de estación, o en la marquesina.
    PORTAL_CODES.any { it.matches(code) } || code in setOf("SF-2PR", "BEAM SUPPORT", "CANOPY") -> SupportStructure.PORTAL
    else -> null
}

/**
 * Qué sujeta la catenaria en [profile]: lo dice su tipo de soporte y, si no, su tipo de poste. Sin ninguno que lo
 * diga, catenaria rígida si todas sus ménsulas lo son (tipo OCR), un soporte de muro si la base está por encima
 * del carril, y un poste en otro caso. Las mismas reglas que `supportStructure` de mto-frontend.
 */
fun supportStructure(profile: ProfileData): SupportStructure {
    structureOfCode(codeOf(profile.supportType))?.let { return it }
    structureOfCode(codeOf(profile.poleType))?.let { return it }
    val arms = profile.arms.take(3)
    if (arms.isNotEmpty() && arms.all { codeOf(it.cantileverType) == "OCR" }) return SupportStructure.RIGID
    val railToBase = number(profile.railPoleDistance)
    return if (railToBase != null && railToBase < 0) SupportStructure.WALL else SupportStructure.MAST
}

private fun number(raw: String?): Double? = raw?.trim()?.takeIf(String::isNotEmpty)?.toDoubleOrNull()?.takeIf { it.isFinite() }

/** El valor en mm dentro de sus topes; sin valor, el típico. Lo que se sale se dibuja en el tope. */
private fun measure(raw: Double?, factor: Double, typical: Double, lowest: Double, highest: Double): Measure {
    val value = raw?.times(factor)
    return Measure(value, value?.coerceIn(lowest, highest) ?: typical)
}

private fun withUnit(raw: String?, unit: String): String = plainNumber(raw).let { if (it.isEmpty()) "" else "$it $unit" }

/**
 * La sección de [profile]. Las unidades son las del maestro: la distancia del eje al poste, el desnivel
 * carril-base y la altura del soporte, en mm; la altura del hilo y la del sistema, en m; el descentramiento,
 * en cm (negativo hacia el poste). El maestro no dice a qué lado está el poste: se dibuja a la izquierda.
 */
fun profileSection(profile: ProfileData): ProfileSection {
    val c = SectionConstants
    val structure = supportStructure(profile)
    val rigid = structure == SupportStructure.RIGID
    val hanging = structure == SupportStructure.PORTAL || structure == SupportStructure.TUNNEL
    val mast = structure == SupportStructure.MAST
    val wall = structure == SupportStructure.WALL
    val gauge = measure(number(profile.poleGaugeLocation), 1.0, if (hanging) c.HANGING_GAUGE else c.GAUGE, 800.0, 7000.0)
    val typicalRailToBase = if (hanging) c.HANGING_RAIL_TO_BASE else if (wall) c.WALL_RAIL_TO_BASE else c.RAIL_TO_BASE
    var railToBase = measure(number(profile.railPoleDistance), 1.0, typicalRailToBase, -8000.0, 3000.0)
    // Lo que no es un poste tiene la base por encima del carril: un dato que diga lo contrario se dibuja con lo típico.
    if (!mast && railToBase.drawn >= 0) railToBase = railToBase.copy(drawn = typicalRailToBase)
    // Con el desnivel negativo la base queda por encima del carril: cuelga, o va en un muro.
    val tunnel = railToBase.drawn < 0
    var supportHeight = measure(number(profile.heightCantileverSupport), 1.0, c.SUPPORT_HEIGHT, 100.0, 12000.0)
    if (supportHeight.assumed && tunnel) {
        supportHeight = supportHeight.copy(drawn = if (hanging) c.HANGING_SUPPORT_HEIGHT else if (wall) c.WALL_SUPPORT_HEIGHT else c.TUNNEL_SUPPORT_HEIGHT)
    }

    val g = gauge.drawn
    val baseY = -railToBase.drawn
    val hingeY = baseY + supportHeight.drawn
    var arms = profile.arms.take(3).mapIndexed { index, cantilever ->
        if (rigid) rigidArm(cantilever, index) else sectionArm(cantilever, index, g, hingeY)
    }

    val supportWidth = if (hanging) c.DROP_TUBE_WIDTH else c.POLE_WIDTH
    val highest = if (rigid) (arms.mapNotNull { it.rigid?.barY } + (c.CW_HEIGHT + c.RIGID_RAIL_HEIGHT + c.RIGID_INSULATOR)).max()
    else (arms.map { it.upperHinge.y } + hingeY + (c.CW_HEIGHT + c.SYSTEM_HEIGHT)).max()
    // De dónde cuelga: el dintel o la clave de la bóveda, por encima de todo lo demás.
    val structureY = highest + (if (rigid) c.RIGID_ROD else if (hanging) 500.0 else 400.0)
    val overhead = when (structure) {
        SupportStructure.PORTAL -> c.BEAM_DEPTH
        SupportStructure.TUNNEL, SupportStructure.RIGID -> c.VAULT_DEPTH
        else -> 0.0
    }
    val topY = structureY
    val groundY = -800.0
    val foundationBottom = if (mast && !tunnel) min(groundY, baseY - c.FOUNDATION_DEPTH) else groundY
    // Hasta un poco más allá del carril de fuera: en un teléfono cada milímetro de ancho que no se dibuja es escala que se gana.
    val xs = listOf(c.RAIL_HALF + 600) + if (rigid) {
        listOf(-c.RAIL_HALF - 600) + arms.flatMap { listOf(it.rigid!!.barX1 - 300, it.rigid.barX2 + 300) }
    } else {
        listOf(-g - supportWidth - (if (mast && !tunnel) c.FOUNDATION_HALF else 200.0)) +
            arms.flatMap { listOf(it.registrationTo.x, it.bracketEnd.x, it.messenger.x + 200) }
    }
    val left = xs.min() - 200
    val right = xs.max() + 200
    // Las varillas de la rígida suben hasta la bóveda, que depende de lo ancho que sea el dibujo.
    if (rigid) {
        arms = arms.map { arm ->
            val support = arm.rigid!!
            arm.copy(rigid = support.copy(rods = support.rods.map { it.copy(to = vaultY(it.x, structureY, left, right)) }))
        }
    }
    // El tubo de un pendolón, de su base al dintel o a la bóveda.
    val tube = if (!hanging) null else SectionTube(
        -g - c.DROP_TUBE_WIDTH, -g, baseY,
        if (structure == SupportStructure.TUNNEL) vaultY(-g - c.DROP_TUBE_WIDTH / 2, structureY, left, right) else structureY,
    )
    return ProfileSection(
        tunnel = tunnel, gauge = gauge, railToBase = railToBase, supportHeight = supportHeight,
        baseY = baseY, hingeY = hingeY, topY = topY, groundY = groundY, foundationBottom = foundationBottom, arms = arms,
        left = left, right = right, bottom = foundationBottom - 150, top = topY + overhead + 150,
        gaugeText = withUnit(profile.poleGaugeLocation, "mm"),
        railToBaseText = withUnit(profile.railPoleDistance, "mm"),
        supportHeightText = withUnit(profile.heightCantileverSupport, "mm"),
        structure = structure, structureY = structureY, tube = tube,
    )
}

/**
 * El soporte de catenaria rígida de una «ménsula»: el hilo de contacto en la boca del carril conductor, el
 * aislador encima, el travesaño y las dos varillas (hasta dónde suben lo dice la sección entera).
 */
private fun rigidArm(cantilever: CantileverData, index: Int): SectionArm {
    val c = SectionConstants
    val cw = measure(number(cantilever.cwHeight), 1000.0, c.CW_HEIGHT, 3000.0, 8000.0)
    val stagger = measure(number(cantilever.stagger), 10.0, 0.0, -800.0, 800.0)
    val s = stagger.drawn
    val contact = Point(s, cw.drawn)
    val railTop = contact.y + c.RIGID_RAIL_HEIGHT
    val barY = railTop + c.RIGID_INSULATOR
    val rods = listOf(-1, 1).map { SectionRod(s + it * c.RIGID_ROD_OFFSET, barY, barY) }
    // Sin ménsula ni sustentador: los puntos que no existen se quedan en el hilo.
    return SectionArm(
        index = index, contact = contact, messenger = contact, root = contact, hinge = contact, upperHinge = contact,
        bracketEnd = contact, stayEnd = contact, registrationFrom = contact, registrationTo = contact, dropper = null,
        withSteadyArm = false, cwHeight = cw, systemHeight = Measure(null, 0.0), stagger = stagger,
        cwText = withUnit(cantilever.cwHeight, "m"), systemText = "", staggerText = withUnit(cantilever.stagger, "cm"),
        rigid = RigidSupport(railTop, s - c.RIGID_BAR_HALF, s + c.RIGID_BAR_HALF, barY, rods),
    )
}

private fun sectionArm(cantilever: CantileverData, index: Int, gauge: Double, hingeY: Double): SectionArm {
    val c = SectionConstants
    val cw = measure(number(cantilever.cwHeight), 1000.0, c.CW_HEIGHT, 3000.0, 8000.0)
    val system = measure(number(cantilever.catenaryHeight), 1000.0, c.SYSTEM_HEIGHT, 200.0, 3000.0)
    val stagger = measure(number(cantilever.stagger), 10.0, 0.0, -800.0, 800.0)
    val steadyArm = cantilever.steadyArm
    val length = steadyArm?.let { measure(it.length?.toDouble(), 1.0, c.ARM_LENGTH, 300.0, 2500.0) }
    val angle = measure(number(cantilever.armAngle)?.let(::abs), 1.0, c.ARM_ANGLE, 0.0, 45.0)

    val s = stagger.drawn
    val contact = Point(s, cw.drawn)
    val messenger = Point(s, cw.drawn + system.drawn)
    // Atirantada (hacia el poste) el brazo sale del lado del poste; empujada, del otro.
    val outward = if (s > 0) 1 else -1
    val radians = Math.toRadians(angle.drawn)
    val root = if (length != null) Point(s + outward * length.drawn * cos(radians), cw.drawn + length.drawn * sin(radians)) else Point(s, cw.drawn + 150)
    val hinge = Point(-gauge, hingeY)
    // El tubo de ménsula, del poste al apoyo del sustentador y un poco más allá.
    val support = Point(messenger.x, messenger.y - 60)
    val dx = support.x - hinge.x
    val dy = support.y - hinge.y
    val norm = hypot(dx, dy).takeIf { it > 0 } ?: 1.0
    val bracketEnd = Point(support.x + dx / norm * 250, support.y + dy / norm * 250)
    // El tirante, de la articulación de arriba al tubo, cerca de su punta.
    val upperHinge = Point(-gauge, max(hingeY + 600, messenger.y + 500))
    val stayEnd = Point(hinge.x + dx * 0.82, hinge.y + dy * 0.82)
    // El tubo de atirantado, del poste a la raíz del brazo y un poco más allá.
    val tubeEnd = Point(root.x + 120, root.y)
    // Su péndola, colgada del tubo de ménsula donde este pasa por encima.
    val dropperX = min(tubeEnd.x - 200, bracketEnd.x - 100)
    val t = (dropperX - hinge.x) / ((bracketEnd.x - hinge.x).takeIf { it != 0.0 } ?: 1.0)
    val bracketYAtDropper = hinge.y + t * (bracketEnd.y - hinge.y)
    val dropper = if (dropperX > -gauge + 200 && bracketYAtDropper > root.y + 80) Triple(dropperX, bracketYAtDropper, root.y) else null

    return SectionArm(
        index = index, contact = contact, messenger = messenger, root = root, hinge = hinge, upperHinge = upperHinge,
        bracketEnd = bracketEnd, stayEnd = stayEnd, registrationFrom = Point(-gauge, root.y), registrationTo = tubeEnd,
        dropper = dropper, withSteadyArm = steadyArm != null, cwHeight = cw, systemHeight = system, stagger = stagger,
        cwText = withUnit(cantilever.cwHeight, "m"), systemText = withUnit(cantilever.catenaryHeight, "m"),
        staggerText = withUnit(cantilever.stagger, "cm"),
    )
}

/* El esquema de una vía: sus postes en el orden físico, uno por casilla, y sus aisladores entre ellos. */

/** Un poste en el esquema. [stagger] es el descentramiento de su primera ménsula, en cm, o `null`. */
data class SchematicPole(
    val id: Long,
    val code: String,
    val kp: String,
    /** El vano hasta el siguiente poste, como lo dio el servicio. */
    val span: String,
    val poleType: String,
    val stagger: Double?,
    /** El de su segunda ménsula: otro hilo, como en un solape. */
    val secondStagger: Double?,
    val arms: Int,
    val disconnectors: List<String>,
    val sectionings: List<String>,
    /** La estación en cuyo tramo cae, y si es el primer poste de ese tramo (donde va su nombre). */
    val station: String? = null,
    val stationStart: Boolean = false,
)

/** Algo de una estación situado en la vía (un seccionador, un aislador, un acceso): con ello se sabe por dónde cae. */
data class StationMark(val station: String, val kp: Double)

/**
 * Un aislador en el esquema: entre qué postes cae. [slot] es su sitio a lo largo de la vía contado en postes
 * (2,5 es a mitad de camino entre el tercero y el cuarto; -0,5, antes del primero).
 */
data class SchematicInsulator(val id: Long, val name: String, val kp: String, val slot: Double, val branch: Boolean)

data class TrackSchematic(val poles: List<SchematicPole>, val insulators: List<SchematicInsulator>, /** Los que no caen en la kilometración de la vía. */ val outside: List<SchematicInsulator>)

/** Un tramo de más de esto entre dos postes no es un vano: es un salto de kilometración. Como en el servicio. */
private const val JUMP_SPAN = 1000.0

/** Lo que no cae en un vano es de la vía si está a esto, como mucho, del primer poste o del último. */
private const val NEAR_END = 500.0

/**
 * El esquema de una vía con sus [profiles], que llegan en el orden físico, y sus [insulators]. Un KP va al
 * vano que lo contiene, y de los que lo contienen, al más corto: en una vía con la kilometración reiniciada
 * el salto lo contiene casi todo. Las mismas reglas que `schematicLayout.js` de mto-frontend.
 */
fun trackSchematic(profiles: List<ProfileData>, insulators: List<InsulatorData>, stationMarks: List<StationMark> = emptyList()): TrackSchematic {
    val bare = profiles.map { profile ->
        SchematicPole(
            id = profile.id,
            code = profile.profileId ?: "#${profile.id}",
            kp = formatKp(profile.kp),
            span = plainNumber(profile.span),
            poleType = profile.poleType?.code.orEmpty(),
            stagger = number(profile.arms.getOrNull(0)?.stagger),
            secondStagger = number(profile.arms.getOrNull(1)?.stagger),
            arms = profile.arms.size,
            disconnectors = profile.onThePole.map { it.name ?: "#${it.id}" },
            sectionings = profile.sectionings.orEmpty().mapNotNull { it.code },
        )
    }
    val kps = profiles.map { number(it.kp) }
    val poles = withStations(bare, kps, stationMarks)
    val placed = ArrayList<SchematicInsulator>()
    val outside = ArrayList<SchematicInsulator>()
    for (insulator in insulators) {
        val mark = { slot: Double ->
            SchematicInsulator(insulator.id, insulator.name ?: "#${insulator.id}", formatKp(insulator.kp), slot, insulator.installationType != null && insulator.installationType != "IN_TRACK")
        }
        val slot = number(insulator.kp)?.let { slotOf(it, kps) }
        if (slot == null) outside += mark(poles.size.toDouble()) else placed += mark(slot)
    }
    return TrackSchematic(poles, placed.sortedBy { it.slot }, outside)
}

/**
 * La estación de cada poste. El tramo de una estación va de lo primero a lo último de lo suyo a lo largo de la
 * vía, como lo sitúa el servicio en su esquema, contado en postes: así vale también en una vía con la
 * kilometración reiniciada. Lo que no cae en la kilometración de la vía no cuenta. Si dos tramos se pisan, el
 * poste es del más corto.
 */
internal fun withStations(poles: List<SchematicPole>, kps: List<Double?>, marks: List<StationMark>): List<SchematicPole> {
    if (poles.isEmpty() || marks.isEmpty()) return poles
    val zones = marks.groupBy { it.station }.mapNotNull { (station, own) ->
        val slots = own.mapNotNull { slotOf(it.kp, kps) }
        if (slots.isEmpty()) null else Triple(station, slots.min(), slots.max())
    }.sortedBy { it.third - it.second }
    val stations = poles.indices.map { index -> zones.firstOrNull { (_, from, to) -> index >= from - 0.5 && index <= to + 0.5 }?.first }
    return poles.mapIndexed { index, pole -> pole.copy(station = stations[index], stationStart = stations[index] != null && stations.getOrNull(index - 1) != stations[index]) }
}

/** Dónde cae [kp] entre los postes de KP [kps] (en su orden físico), o `null` si no es de esta vía. */
internal fun slotOf(kp: Double, kps: List<Double?>): Double? {
    var best: Double? = null
    var bestLength = Double.MAX_VALUE
    for (i in 0 until kps.size - 1) {
        val from = kps[i] ?: continue
        val to = kps[i + 1] ?: continue
        val length = abs(to - from)
        if (length == 0.0 || length > JUMP_SPAN) continue
        if (kp < min(from, to) || kp > max(from, to)) continue
        if (length < bestLength) {
            bestLength = length
            best = i + abs(kp - from) / length
        }
    }
    if (best != null) return best
    val first = kps.firstOrNull()
    val last = kps.lastOrNull()
    val toFirst = first?.let { abs(kp - it) }
    val toLast = last?.let { abs(kp - it) }
    return when {
        toFirst != null && toFirst <= NEAR_END && (toLast == null || toFirst <= toLast) -> -0.5
        toLast != null && toLast <= NEAR_END -> kps.size - 0.5
        else -> null
    }
}
