package com.alejandro.mtomobile.feature.production.model

import java.math.BigDecimal
import java.math.RoundingMode

/** Cómo se dice un kp, que viaja en metros: «68+205». La misma cuenta que `formatKp` de mto-frontend, sin coma flotante. */
fun formatKp(kp: BigDecimal?): String {
    kp ?: return ""
    val sign = if (kp.signum() < 0) "-" else ""
    val absolute = kp.abs()
    val thousand = BigDecimal(1000)
    val kilometres = absolute.divideToIntegralValue(thousand)
    val rest = absolute.subtract(kilometres.multiply(thousand)).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros()
    val parts = rest.toPlainString().split('.')
    val decimals = parts.getOrNull(1)?.let { ".$it" }.orEmpty()
    return "$sign${kilometres.toBigInteger()}+${parts[0].padStart(3, '0')}$decimals"
}

/** Una cantidad tal como llegó, sin los ceros de la columna: `12.500000` es «12.5». */
fun formatQuantity(value: BigDecimal?): String =
    value?.stripTrailingZeros()?.let { if (it.scale() < 0) it.setScale(0) else it }?.toPlainString().orEmpty()
