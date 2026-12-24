package com.alejandro.mtomobile.feature.infrastructure

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/* Los dos dibujos, pintados en un `Canvas`: las cuentas son de `InfraGeometry.kt`. */

/** El color de cada ménsula, el mismo que en las otras dos aplicaciones; de noche, más claro para que se lea. */
@Composable
internal fun armColors(): List<Color> =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) listOf(Color(0xFF64B5F6), Color(0xFF81C784), Color(0xFFFFB74D))
    else listOf(Color(0xFF1565C0), Color(0xFF2E7D32), Color(0xFFEF6C00))

private val DASH = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))

/**
 * La sección de un perfil por su poste, a escala y al ancho que haya: la vía con sus dos carriles y su eje, el
 * poste a la izquierda con su macizo, y cada ménsula en su color, con el sustentador arriba y el hilo de
 * contacto abajo. Las cotas del poste van a su izquierda, las de cada ménsula en una columna a la derecha, y
 * debajo, una fila por cota horizontal. Lo que el perfil no trae se dibuja a trazos y sin cota.
 */
@Composable
fun ProfileSectionDrawing(section: ProfileSection, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val ink = MaterialTheme.colorScheme.onSurface
    val soft = MaterialTheme.colorScheme.outline
    val fill = MaterialTheme.colorScheme.surfaceVariant
    val colors = armColors()
    val style = TextStyle(fontSize = 11.sp, fontFamily = MaterialTheme.typography.bodySmall.fontFamily, color = ink)
    val description = stringResource(R.string.infra_section_description)

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val column = 54.dp
        val lane = 20.dp
        // Las dos cotas del poste van una encima de otra: comparten columna.
        val leftColumns = if ((!section.railToBase.assumed && section.railToBase.value != 0.0) || !section.supportHeight.assumed) 1 else 0
        val rightColumns = section.arms.count { !it.cwHeight.assumed || !it.systemHeight.assumed }
        val lanes = (if (section.gauge.assumed) 0 else 1) + section.arms.count { !it.stagger.assumed }
        val geoWidth = section.right - section.left
        val geoHeight = section.top - section.bottom
        val drawingWidth = maxWidth - column * leftColumns - column * rightColumns
        // A escala: lo que quepa a lo ancho, sin pasar de un alto razonable en un teléfono tumbado.
        val height = min((drawingWidth.value * geoHeight / geoWidth), MAX_SECTION_HEIGHT).dp
        Canvas(Modifier.fillMaxWidth().height(height + lane * lanes + 8.dp).semantics { contentDescription = description }) {
            val k = (height.toPx() / geoHeight).toFloat()
            val used = (geoWidth * k).toFloat()
            val originX = column.toPx() * leftColumns + max(0f, (drawingWidth.toPx() - used) / 2)
            fun x(mm: Double) = originX + ((mm - section.left) * k).toFloat()
            fun y(mm: Double) = ((section.top - mm) * k).toFloat()
            fun at(point: Point) = Offset(x(point.x), y(point.y))
            val thin = 1.dp.toPx()
            val c = SectionConstants
            val g = section.gauge.drawn

            // La vía: el balasto, la traviesa, los dos carriles y su eje.
            drawRect(fill, Offset(x(-1900.0), y(-390.0)), Size((3800 * k), (410 * k)))
            drawRect(soft, Offset(x(-1300.0), y(-170.0)), Size((2600 * k), (220 * k)))
            for (side in listOf(-1, 1)) drawRect(ink, Offset(x(side * c.RAIL_HALF - 35), y(0.0)), Size(70 * k, 170 * k))
            drawLine(soft, Offset(x(0.0), y(section.topY)), Offset(x(0.0), y(section.groundY)), thin, pathEffect = DASH)

            // El poste (o el soporte de túnel), a trazos si no se sabe a qué distancia está.
            val poleTop = (section.arms.map { it.upperHinge.y } + section.hingeY).max() + 250
            val poleEffect = if (section.gauge.assumed) DASH else null
            drawRect(
                ink, Offset(x(-g - c.POLE_WIDTH), y(poleTop)), Size(c.POLE_WIDTH.toFloat() * k, ((poleTop - section.baseY) * k).toFloat()),
                style = Stroke(1.5.dp.toPx(), pathEffect = poleEffect),
            )
            if (!section.tunnel) {
                val center = -g - c.POLE_WIDTH / 2
                drawRect(soft, Offset(x(center - c.FOUNDATION_HALF), y(section.baseY)), Size((c.FOUNDATION_HALF * 2 * k).toFloat(), (c.FOUNDATION_DEPTH * k).toFloat()))
                drawLine(ink, Offset(x(section.left), y(section.baseY)), Offset(x(-c.RAIL_HALF - 1200), y(section.baseY)), thin)
            } else {
                // Sin macizo: cuelga de la bóveda o del muro, que se dibuja como una raya gruesa por encima.
                drawLine(ink, Offset(x(-g - c.POLE_WIDTH - 250), y(poleTop)), Offset(x(-g + 250), y(poleTop)), 3.dp.toPx())
            }

            // Cada ménsula: el tubo, el tirante, el tubo de atirantado, su péndola, el brazo y los dos hilos.
            section.arms.forEach { arm ->
                val color = colors[arm.index % colors.size]
                val effect = if (arm.cwHeight.assumed) DASH else null
                drawLine(color, at(arm.hinge), at(arm.bracketEnd), 3.dp.toPx(), StrokeCap.Round, effect)
                drawLine(color, at(arm.upperHinge), at(arm.stayEnd), 1.5.dp.toPx(), StrokeCap.Round, effect)
                drawLine(color, at(arm.registrationFrom), at(arm.registrationTo), 2.dp.toPx(), StrokeCap.Round, effect)
                arm.dropper?.let { (dx, from, to) -> drawLine(color, Offset(x(dx), y(from)), Offset(x(dx), y(to)), thin) }
                if (arm.withSteadyArm) drawLine(color, at(arm.root), at(arm.contact), 2.dp.toPx(), StrokeCap.Round, effect)
                drawLine(color, at(arm.messenger), at(arm.contact), thin, pathEffect = DASH)
                drawCircle(color, 4.dp.toPx(), at(arm.messenger))
                drawCircle(color, 4.dp.toPx(), at(arm.contact))
                if (section.arms.size > 1) {
                    val badge = at(arm.contact) + Offset((arm.index - (section.arms.size - 1) / 2f) * 20.dp.toPx(), 16.dp.toPx())
                    drawCircle(color, 8.dp.toPx(), badge)
                    label(measurer, "${arm.index + 1}", badge, style.copy(color = Color.White, fontWeight = FontWeight.Bold), Anchor.CENTER)
                }
            }

            // Las cotas del poste, a su izquierda, una encima de otra.
            val edge = x(-g - c.POLE_WIDTH) - 8.dp.toPx()
            val poleX = -g - c.POLE_WIDTH
            if (!section.railToBase.assumed && section.railToBase.value != 0.0) {
                vertical(measurer, style, ink, edge, y(0.0), y(section.baseY), section.railToBaseText, x(-c.RAIL_HALF), x(poleX), left = true)
            }
            if (!section.supportHeight.assumed) {
                vertical(measurer, style, ink, edge, y(section.baseY), y(section.hingeY), section.supportHeightText, x(poleX), x(poleX), left = true)
            }

            // Las de cada ménsula, en su columna a la derecha y de su color.
            var right = originX + used + 6.dp.toPx()
            section.arms.forEach { arm ->
                if (arm.cwHeight.assumed && arm.systemHeight.assumed) return@forEach
                val color = colors[arm.index % colors.size]
                val colored = style.copy(color = color)
                if (!arm.cwHeight.assumed) vertical(measurer, colored, color, right, y(0.0), y(arm.contact.y), arm.cwText, x(c.RAIL_HALF), x(arm.contact.x), left = false)
                if (!arm.systemHeight.assumed) {
                    vertical(measurer, colored, color, right, y(arm.contact.y), y(arm.messenger.y), arm.systemText, x(arm.contact.x), x(arm.messenger.x), left = false)
                }
                right += column.toPx()
            }

            // Debajo, cada cota horizontal en su fila: la distancia del eje al poste y cada descentramiento.
            var row = height.toPx() + lane.toPx() / 2
            val foot = y(section.bottom + 150)
            if (!section.gauge.assumed) {
                horizontal(measurer, style, ink, row, x(-g), x(0.0), section.gaugeText, foot)
                row += lane.toPx()
            }
            section.arms.forEach { arm ->
                if (arm.stagger.assumed) return@forEach
                val color = colors[arm.index % colors.size]
                horizontal(measurer, style.copy(color = color), color, row, x(0.0), x(arm.contact.x), arm.staggerText, foot)
                row += lane.toPx()
            }
        }
    }
}

private const val MAX_SECTION_HEIGHT = 460.0

private enum class Anchor { START, CENTER, END }

/** Un texto con su ancla en [at]: no se parte ni se sale por la izquierda del lienzo. */
private fun DrawScope.label(measurer: TextMeasurer, text: String, at: Offset, style: TextStyle, anchor: Anchor) {
    if (text.isEmpty()) return
    val layout = measurer.measure(text, style, overflow = TextOverflow.Clip, softWrap = false, maxLines = 1, constraints = Constraints())
    val left = when (anchor) {
        Anchor.START -> at.x
        Anchor.CENTER -> at.x - layout.size.width / 2f
        Anchor.END -> at.x - layout.size.width
    }.coerceIn(0f, max(0f, size.width - layout.size.width))
    drawText(layout, topLeft = Offset(left, at.y - layout.size.height / 2f))
}

/** Una cota vertical en [lineX], de [y1] a [y2], con sus dos líneas de referencia hasta lo que mide. */
private fun DrawScope.vertical(
    measurer: TextMeasurer, style: TextStyle, color: Color, lineX: Float, y1: Float, y2: Float, text: String, fromX: Float, toX: Float, left: Boolean,
) {
    val thin = 1.dp.toPx()
    val faint = color.copy(alpha = 0.45f)
    drawLine(faint, Offset(fromX, y1), Offset(lineX, y1), thin)
    drawLine(faint, Offset(toX, y2), Offset(lineX, y2), thin)
    drawLine(color, Offset(lineX, y1), Offset(lineX, y2), thin)
    for (end in listOf(y1, y2)) drawLine(color, Offset(lineX - 3.dp.toPx(), end), Offset(lineX + 3.dp.toPx(), end), thin)
    val gap = 4.dp.toPx()
    label(measurer, text, Offset(if (left) lineX - gap else lineX + gap, (y1 + y2) / 2), style, if (left) Anchor.END else Anchor.START)
}

/** Una cota horizontal en la fila [rowY], de [x1] a [x2]: el texto dentro si cabe, y si no, por fuera. */
private fun DrawScope.horizontal(measurer: TextMeasurer, style: TextStyle, color: Color, rowY: Float, x1: Float, x2: Float, text: String, foot: Float) {
    val thin = 1.dp.toPx()
    val faint = color.copy(alpha = 0.45f)
    val lineY = rowY + 6.dp.toPx()
    drawLine(faint, Offset(x1, foot), Offset(x1, lineY), thin)
    drawLine(faint, Offset(x2, foot), Offset(x2, lineY), thin)
    drawLine(color, Offset(x1, lineY), Offset(x2, lineY), thin)
    val width = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
    val low = min(x1, x2)
    val high = max(x1, x2)
    if (high - low >= width + 8.dp.toPx()) label(measurer, text, Offset((low + high) / 2, rowY - 3.dp.toPx()), style, Anchor.CENTER)
    else label(measurer, text, Offset(high + 5.dp.toPx(), rowY), style, Anchor.START)
}

/**
 * El esquema de una vía en planta: una casilla por poste, en el orden físico, en una fila que se desliza. Cada
 * casilla dibuja su trozo de vía con el hilo de contacto en zigzag (lo que se aparta sale del descentramiento),
 * su poste debajo con su ménsula, sus seccionadores y los aisladores que caen junto a él. Tocar una casilla abre
 * la ficha de su perfil. Solo se componen las casillas que se ven: una vía de miles de postes se desliza igual.
 */
@Composable
fun TrackSchematicRow(schematic: TrackSchematic, onOpenProfile: (Long) -> Unit, modifier: Modifier = Modifier) {
    val state = rememberLazyListState()
    val poles = schematic.poles
    // Los aisladores de cada casilla: la del poste más cercano a su sitio.
    val marks = remember(schematic) {
        schematic.insulators.groupBy { floor(it.slot + 0.5).toInt().coerceIn(0, max(0, poles.size - 1)) }
    }
    LazyRow(modifier.fillMaxWidth(), state = state) {
        itemsIndexed(poles, key = { _, pole -> pole.id }) { index, pole ->
            SchematicCell(
                pole = pole,
                previous = poles.getOrNull(index - 1),
                next = poles.getOrNull(index + 1),
                index = index,
                insulators = marks[index].orEmpty(),
                onClick = { onOpenProfile(pole.id) },
            )
        }
    }
}

private val CELL_WIDTH: Dp = 116.dp
private val CELL_HEIGHT: Dp = 126.dp

/** Lo que se aparta el hilo del eje en la casilla, en px: 8 cm por dp, hasta 5 dp. */
private fun DrawScope.wireOffset(stagger: Double?): Float = ((stagger ?: 0.0) / 8).coerceIn(-5.0, 5.0).toFloat().dp.toPx()

@Composable
private fun SchematicCell(pole: SchematicPole, previous: SchematicPole?, next: SchematicPole?, index: Int, insulators: List<SchematicInsulator>, onClick: () -> Unit) {
    val measurer = rememberTextMeasurer()
    val ink = MaterialTheme.colorScheme.onSurface
    val soft = MaterialTheme.colorScheme.outline
    val wire = armColors()[0]
    val second = armColors()[1]
    val danger = MaterialTheme.colorScheme.error
    val stationInk = MaterialTheme.colorScheme.tertiary
    val stationFill = stationInk.copy(alpha = 0.14f)
    val small = TextStyle(fontSize = 10.sp, fontFamily = MaterialTheme.typography.bodySmall.fontFamily, color = soft)
    val description = stringResource(R.string.infra_schematic_pole, pole.code, pole.kp)

    Column(Modifier.width(CELL_WIDTH).clickable(onClickLabel = description, onClick = onClick).padding(bottom = 6.dp)) {
        Canvas(Modifier.width(CELL_WIDTH).height(CELL_HEIGHT).semantics { contentDescription = description }) {
            val w = size.width
            val center = w / 2
            val axis = 62.dp.toPx()
            val half = 6.dp.toPx()
            val thin = 1.dp.toPx()

            // La estación en cuyo tramo cae: una banda sobre la vía, con su nombre donde empieza.
            if (pole.station != null) {
                drawRect(stationFill, Offset(0f, 28.dp.toPx()), Size(w, axis + half + 8.dp.toPx() - 28.dp.toPx()))
                if (pole.stationStart) label(measurer, pole.station, Offset(4.dp.toPx(), 36.dp.toPx()), small.copy(color = stationInk, fontWeight = FontWeight.Bold), Anchor.START)
            }

            // La vía: sus dos carriles, de lado a lado.
            for (rail in listOf(axis - half, axis + half)) drawLine(soft, Offset(0f, rail), Offset(w, rail), 1.5.dp.toPx())

            // El hilo de contacto: de la mitad del vano anterior, por este poste, a la mitad del siguiente.
            fun zigzag(own: Double?, before: Double?, after: Double?, color: Color, effect: PathEffect?) {
                val here = axis - wireOffset(own)
                val from = if (previous == null) here else (here + axis - wireOffset(before)) / 2
                val to = if (next == null) here else (here + axis - wireOffset(after)) / 2
                drawLine(color, Offset(0f, from), Offset(center, here), 2.dp.toPx(), StrokeCap.Round, effect)
                drawLine(color, Offset(center, here), Offset(w, to), 2.dp.toPx(), StrokeCap.Round, effect)
            }
            if (pole.arms > 0) zigzag(pole.stagger, previous?.stagger, next?.stagger, wire, null)
            if (pole.secondStagger != null) zigzag(pole.secondStagger, previous?.secondStagger ?: previous?.stagger, next?.secondStagger ?: next?.stagger, second, DASH)

            // El poste, debajo de la vía, con su ménsula hasta el hilo.
            val poleY = axis + 34.dp.toPx()
            val box = 7.dp.toPx()
            if (pole.arms > 0) drawLine(ink, Offset(center, poleY - box), Offset(center, axis - wireOffset(pole.stagger)), thin)
            drawRect(ink, Offset(center - box, poleY - box), Size(box * 2, box * 2))

            // Sus seccionadores, hacia fuera: el interruptor abierto de la leyenda, uno tras otro.
            pole.disconnectors.take(2).forEachIndexed { i, _ ->
                val left = center + box + 6.dp.toPx() + i * 18.dp.toPx()
                drawCircle(danger, 2.5.dp.toPx(), Offset(left, poleY))
                drawLine(danger, Offset(left, poleY), Offset(left + 11.dp.toPx(), poleY - 7.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
                drawCircle(danger, 2.5.dp.toPx(), Offset(left + 13.dp.toPx(), poleY))
            }

            // El vano hasta el siguiente poste, junto a la vía y hacia su derecha.
            if (next != null && pole.span.isNotEmpty()) label(measurer, "(${pole.span})", Offset(w - 3.dp.toPx(), axis + 18.dp.toPx()), small.copy(color = wire), Anchor.END)

            // Los aisladores que caen junto a este poste: en vía, una doble barra; de conexión de vías, una rama.
            insulators.forEach { mark ->
                val at = ((mark.slot - index + 0.5) * w).toFloat().coerceIn(4.dp.toPx(), w - 4.dp.toPx())
                if (mark.branch) {
                    drawLine(wire, Offset(at - 12.dp.toPx(), axis - half), Offset(at + 12.dp.toPx(), axis - 26.dp.toPx()), 1.5.dp.toPx())
                    drawLine(danger, Offset(at - 3.dp.toPx(), axis - 20.dp.toPx()), Offset(at + 5.dp.toPx(), axis - 12.dp.toPx()), 2.dp.toPx())
                } else {
                    for (bar in listOf(-2, 2)) drawLine(danger, Offset(at + bar.dp.toPx(), axis - half - 5.dp.toPx()), Offset(at + bar.dp.toPx(), axis + half + 5.dp.toPx()), 2.dp.toPx())
                }
                label(measurer, mark.name, Offset(at, 14.dp.toPx()), small.copy(color = danger), Anchor.CENTER)
                drawLine(danger.copy(alpha = 0.4f), Offset(at, 22.dp.toPx()), Offset(at, axis - half - (if (mark.branch) 22 else 6).dp.toPx()), thin)
            }

            // Sus seccionamientos, bajo el poste.
            if (pole.sectionings.isNotEmpty()) label(measurer, pole.sectionings.joinToString(" "), Offset(center, poleY + 22.dp.toPx()), small, Anchor.CENTER)
        }
        Text(pole.code, Modifier.fillMaxWidth().padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(pole.kp, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1)
        Text(pole.poleType.ifEmpty { " " }, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** La leyenda del esquema: un trazo de cada cosa con su nombre. */
@Composable
internal fun LegendMark(kind: LegendKind) {
    val wire = armColors()[0]
    val second = armColors()[1]
    val danger = MaterialTheme.colorScheme.error
    val ink = MaterialTheme.colorScheme.onSurface
    val stationInk = MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.width(22.dp).height(14.dp)) {
        val mid = size.height / 2
        when (kind) {
            LegendKind.WIRE -> drawLine(wire, Offset(0f, mid + 3), Offset(size.width, mid - 3), 2.dp.toPx(), StrokeCap.Round)
            LegendKind.OVERLAP -> drawLine(second, Offset(0f, mid), Offset(size.width, mid), 2.dp.toPx(), pathEffect = DASH)
            LegendKind.POLE -> drawRoundRect(ink, Offset(size.width / 2 - mid, 0f), Size(mid * 2, mid * 2), CornerRadius(1f))
            LegendKind.DISCONNECTOR -> {
                drawCircle(danger, 2.5.dp.toPx(), Offset(3.dp.toPx(), mid + 3))
                drawLine(danger, Offset(3.dp.toPx(), mid + 3), Offset(15.dp.toPx(), mid - 5), 1.5.dp.toPx(), StrokeCap.Round)
                drawCircle(danger, 2.5.dp.toPx(), Offset(18.dp.toPx(), mid + 3))
            }
            LegendKind.STATION -> drawRect(stationInk.copy(alpha = 0.3f))
            LegendKind.INSULATOR -> for (bar in listOf(-2, 2)) drawLine(danger, Offset(size.width / 2 + bar.dp.toPx(), 0f), Offset(size.width / 2 + bar.dp.toPx(), size.height), 2.dp.toPx())
        }
    }
}

internal enum class LegendKind { WIRE, OVERLAP, POLE, DISCONNECTOR, INSULATOR, STATION }
