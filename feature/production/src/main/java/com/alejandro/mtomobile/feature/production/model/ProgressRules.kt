package com.alejandro.mtomobile.feature.production.model

import java.math.BigDecimal
import java.util.Locale

/**
 * Las reglas de `mto-production` copiadas aquí **solo para no ofrecer lo que va a rechazar** (sin cobertura
 * no se le puede preguntar). Quien decide sigue siendo el servicio: lo que aun así no valga vuelve
 * rechazado, con su motivo.
 */
object ProgressRules {

    private val CONTACT_WIRE_ANCHOR = Regex("an\\d*cw")
    private const val DEFAULT_SYSTEM = "FLEXIBLE"

    /** `WorkElement.admits` del servicio. Una aplicabilidad que esta versión no conoce no descarta nada. */
    fun admits(applicability: String?, hasFoundation: Boolean, hasAnchorage: Boolean, hasPortal: Boolean, anchorageCodes: String?, rigid: Boolean): Boolean =
        when (applicability) {
            "WITH_FOUNDATION" -> hasFoundation
            "WITH_ANCHORAGE" -> hasAnchorage
            "WITH_PORTAL" -> hasPortal
            "WITH_TENSIONING" -> isCatenaryTermination(anchorageCodes)
            "CONVENTIONAL" -> !rigid
            "RIGID" -> rigid
            else -> true
        }

    /** `WireRunPlanner.isCatenaryTermination`: donde se ancla la catenaria, lo dicen los códigos de anclaje. */
    fun isCatenaryTermination(anchorageCodes: String?): Boolean = anchorageCodes.orEmpty().split(',', '|').any { raw ->
        val code = raw.trim().lowercase(Locale.ROOT)
        code.startsWith("cp") || code.startsWith("fp") || CONTACT_WIRE_ANCHOR.matchesAt(code, 0)
    }

    /** `WorkActivity.appliesTo`: una actividad que no dice sistemas (un servicio anterior) vale para todos. */
    fun appliesToWireRun(activitySystems: List<String>, runSystem: String?): Boolean =
        activitySystems.isEmpty() || (runSystem ?: DEFAULT_SYSTEM) in activitySystems

    /** Un decimal escrito a mano: admite la coma. `null` si no es un número. */
    fun parseDecimal(text: String): BigDecimal? = text.trim().replace(',', '.').takeIf { it.matches(Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)")) }?.toBigDecimalOrNull()

    /** La columna del servicio, `numeric(12,3)`: 9 enteros y 3 decimales. */
    fun fitsColumn(value: BigDecimal): Boolean {
        val plain = value.stripTrailingZeros()
        return maxOf(plain.scale(), 0) <= 3 && plain.precision() - plain.scale() <= 9
    }

    /** Las horas de una persona en un parte: de 0 a 24, con dos decimales como mucho. */
    fun validHours(value: BigDecimal): Boolean =
        value.signum() >= 0 && value <= BigDecimal(24) && maxOf(value.stripTrailingZeros().scale(), 0) <= 2

    /** Una cantidad de almacén, `numeric(19,6)`: mayor que cero, 13 enteros y 6 decimales. */
    fun validQuantity(value: BigDecimal): Boolean {
        val plain = value.stripTrailingZeros()
        return value.signum() > 0 && maxOf(plain.scale(), 0) <= 6 && plain.precision() - plain.scale() <= 13
    }
}
