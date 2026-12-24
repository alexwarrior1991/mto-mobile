package com.alejandro.mtomobile.feature.infrastructure

import com.alejandro.mtomobile.core.database.InfraItemEntity
import com.alejandro.mtomobile.core.database.InfraTrackStationEntity
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.math.BigDecimal
import java.text.Normalizer

/* Los maestros de mto-configuration tal como los lee la aplicación: un subconjunto, con todo opcional. */

/** Los maestros que se consultan, por el nombre de su recurso en el servicio. */
object InfraKind {
    const val PACKAGES = "execution-packages"
    const val STATIONS = "stations"
    const val TRACKS = "tracks"
    const val PROFILES = "profiles"
    const val DISCONNECTORS = "disconnectors"
    const val INSULATORS = "section-insulators"
    const val ACCESS_POINTS = "track-access-points"

    /** En el orden en que se traen: lo que nombra a lo demás, primero. */
    val ALL = listOf(PACKAGES, STATIONS, TRACKS, PROFILES, DISCONNECTORS, INSULATORS, ACCESS_POINTS)
}

/**
 * Un número del servicio como texto, cifra a cifra: llega como número JSON (un vano, una altura) o como texto
 * (el KP de un perfil), y aquí solo se pinta. Nunca pasa por coma flotante.
 */
object NumberTextSerializer : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("NumberText", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String =
        if (decoder is JsonDecoder) decoder.decodeJsonElement().jsonPrimitive.content else decoder.decodeString()
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

typealias NumberText = @Serializable(NumberTextSerializer::class) String

/** Una entrada de catálogo dentro de un maestro. */
@Serializable
data class LovRef(val id: Long? = null, val code: String? = null, val description: String? = null)

@Serializable
data class PackageData(
    val id: Long = 0,
    val name: String? = null,
    val initialPackage: Boolean? = null,
    val length: Long? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val enabled: Boolean = true,
)

@Serializable
data class StationData(val id: Long = 0, val name: String? = null, val fullName: String? = null, val executionPackageId: Long? = null)

@Serializable
data class TrackData(
    val id: Long = 0,
    val name: String? = null,
    val enabled: Boolean? = null,
    val executionPackageId: Long? = null,
    val stationIds: List<Long>? = null,
)

@Serializable
data class SteadyArmData(val length: Long? = null, val steadyArmType: LovRef? = null)

@Serializable
data class CantileverData(
    val id: Long = 0,
    val cwHeight: NumberText? = null,
    val stagger: NumberText? = null,
    val catenaryHeight: NumberText? = null,
    val cwElevation: NumberText? = null,
    val windDeflection: NumberText? = null,
    val armAngle: NumberText? = null,
    val cantileverType: LovRef? = null,
    val steadyArm: SteadyArmData? = null,
)

@Serializable
data class DisconnectorData(
    val id: Long = 0,
    val name: String? = null,
    val onLoad: Boolean? = null,
    val normallyOpen: Boolean? = null,
    val driveType: String? = null,
    val stationId: Long? = null,
    val profileId: Long? = null,
    val kp: NumberText? = null,
    val trackId: Long? = null,
    val connectedTrackId: Long? = null,
    val profileCode: String? = null,
    val profileKp: NumberText? = null,
    val disconnectorFunction: LovRef? = null,
)

@Serializable
data class ProfileData(
    val id: Long = 0,
    val profileId: String? = null,
    val kp: NumberText? = null,
    val orderInTrack: Int? = null,
    val span: NumberText? = null,
    val heightCantileverSupport: NumberText? = null,
    val poleGaugeLocation: NumberText? = null,
    val railPoleDistance: NumberText? = null,
    val trackId: Long? = null,
    val poleType: LovRef? = null,
    val supportType: LovRef? = null,
    val profileStatus: LovRef? = null,
    val foundation: LovRef? = null,
    val anchorageFoundation: LovRef? = null,
    val portal: LovRef? = null,
    val returnSupport: LovRef? = null,
    val assemblyConfiguration: LovRef? = null,
    val anchorages: List<LovRef>? = null,
    val sectionings: List<LovRef>? = null,
    val sectioningFeedings: List<LovRef>? = null,
    val cantilevers: List<CantileverData>? = null,
    val disconnectors: List<DisconnectorData>? = null,
    /** El primero, de un servicio anterior a los varios seccionadores por poste. */
    val disconnector: DisconnectorData? = null,
) {
    /** Los seccionadores del poste: los de `disconnectors`, o el de siempre como lista de uno. */
    val onThePole: List<DisconnectorData> get() = disconnectors ?: listOfNotNull(disconnector)
    val arms: List<CantileverData> get() = cantilevers.orEmpty()
}

@Serializable
data class SwitchData(val code: String? = null, val kp: NumberText? = null, val turnoutDenominator: Int? = null, val trackId: Long? = null)

@Serializable
data class InsulatorData(
    val id: Long = 0,
    val name: String? = null,
    val enabled: Boolean? = null,
    val stationId: Long? = null,
    val kp: NumberText? = null,
    val installationType: String? = null,
    val trackId: Long? = null,
    val connectedTrackId: Long? = null,
    val switches: List<SwitchData>? = null,
)

@Serializable
data class AccessPointData(
    val id: Long = 0,
    val name: String? = null,
    val trackId: Long? = null,
    val stationId: Long? = null,
    val kp: NumberText? = null,
    val kind: String? = null,
    val side: String? = null,
    val maxAxleLoadT: NumberText? = null,
    val maxGrossWeightT: NumberText? = null,
    val latitude: NumberText? = null,
    val longitude: NumberText? = null,
    val roadRailAccess: Boolean? = null,
    val enabled: Boolean? = null,
)

/* Cómo se dice un número. */

/** Un número del servicio sin ceros de más («52.500» es «52.5»); lo que no es un número, tal cual. */
fun plainNumber(value: String?): String {
    val text = value?.trim().orEmpty()
    if (text.isEmpty()) return ""
    val number = text.toBigDecimalOrNull() ?: return text
    return if (number.signum() == 0) "0" else number.stripTrailingZeros().toPlainString()
}

/** Un KP en metros como km+m («17525» es «17+525»), como en las otras dos aplicaciones. Lo que no es un número, tal cual. */
fun formatKp(kp: String?): String {
    val text = kp?.trim().orEmpty()
    if (text.isEmpty()) return ""
    val metres = text.toBigDecimalOrNull() ?: return text
    val absolute = metres.abs()
    val kilometres = absolute.divideToIntegralValue(THOUSAND)
    val rest = absolute.subtract(kilometres.multiply(THOUSAND)).stripTrailingZeros()
    val whole = rest.toBigInteger().toString().padStart(3, '0')
    val decimals = rest.toPlainString().substringAfter('.', "")
    return (if (metres.signum() < 0) "-" else "") + kilometres.toBigInteger() + "+" + whole + (if (decimals.isEmpty()) "" else ".$decimals")
}

private val THOUSAND = BigDecimal(1000)

/** En minúsculas y sin tildes: con lo que se compara lo que se busca. */
fun searchable(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase().trim()

private val MARKS = Regex("\\p{M}+")

/* De la fila del servicio a la fila del dispositivo. */

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank)
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.child(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.children(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
private fun JsonElement?.code(): String? = (this as? JsonObject)?.text("code")

/**
 * La fila del dispositivo de un maestro del servicio, o `null` si no trae id. Lo que se guarda en columnas es
 * lo que hace falta para listar y buscar; el resto queda en su JSON.
 */
fun infraRow(kind: String, row: JsonObject): InfraItemEntity? {
    val id = row.long("id") ?: return null
    var name = row.text("name") ?: "#$id"
    var detail: String? = null
    var packageId: Long? = null
    var trackId: Long? = row.long("trackId")
    var stationId: Long? = row.long("stationId")
    var kp: String? = row.text("kp")
    var position: Int? = null
    var enabled = row.flag("enabled") ?: true
    when (kind) {
        InfraKind.PACKAGES -> detail = listOfNotNull(row.text("startDate"), row.text("endDate")).joinToString(" → ").ifEmpty { null }
        InfraKind.STATIONS -> {
            detail = row.text("fullName")
            packageId = row.long("executionPackageId")
        }
        InfraKind.TRACKS -> packageId = row.long("executionPackageId")
        InfraKind.PROFILES -> {
            name = row.text("profileId") ?: "#$id"
            position = row.int("orderInTrack")
            val arms = row.children("cantilevers").mapNotNull { it["cantileverType"].code() }
            detail = listOfNotNull(row["poleType"].code(), arms.joinToString(" / ").ifEmpty { null }).joinToString(" · ").ifEmpty { null }
            // Un perfil no tiene «activo»: su estado es una entrada de catálogo, y se dice en su ficha.
            enabled = true
        }
        InfraKind.DISCONNECTORS -> {
            kp = kp ?: row.text("profileKp")
            detail = listOfNotNull(row["disconnectorFunction"].code(), row.text("profileCode")).joinToString(" · ").ifEmpty { null }
            enabled = true
        }
        InfraKind.INSULATORS -> detail = row.text("installationType")
        InfraKind.ACCESS_POINTS -> detail = row.text("kind")
    }
    return InfraItemEntity(
        kind = kind, id = id, name = name, detail = detail, packageId = packageId, trackId = trackId, stationId = stationId,
        kp = kp, kpSort = kp?.toDoubleOrNull(), position = position, enabled = enabled,
        search = searchable(listOfNotNull(name, detail).joinToString(" ")), json = row.toString(),
    )
}

/** Las estaciones de cada vía, de su `stationIds`. */
fun trackStations(tracks: List<JsonObject>): List<InfraTrackStationEntity> = tracks.flatMap { track ->
    val id = track.long("id") ?: return@flatMap emptyList()
    (track["stationIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull }.distinct().map { InfraTrackStationEntity(id, it) }
}

/**
 * Un seccionador en un poste es de la vía de su poste salvo que diga la suya, y su paquete es el de esa vía: aquí
 * se le pone, para que la lista de una vía traiga también los de sus postes.
 */
fun withTrackOfPole(disconnectors: List<InfraItemEntity>, profileIdOf: (InfraItemEntity) -> Long?, trackOfProfile: Map<Long, Long>): List<InfraItemEntity> =
    disconnectors.map { row -> if (row.trackId != null) row else row.copy(trackId = profileIdOf(row)?.let(trackOfProfile::get)) }
