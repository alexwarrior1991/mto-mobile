package com.alejandro.mtomobile.core.network

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal

/* Lo que comparten los DTO de todos los servicios: cómo viaja un decimal y la forma de una página. */

/**
 * Un decimal del servicio, cifra a cifra. Un kp es `numeric(12,3)` y una cantidad `numeric(19,6)`: pasados
 * por `Double` pierden cifras, así que se lee el literal del JSON y se escribe como literal.
 */
object DecimalSerializer : KSerializer<BigDecimal> {
    override val descriptor = PrimitiveSerialDescriptor("Decimal", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): BigDecimal =
        if (decoder is JsonDecoder) BigDecimal(decoder.decodeJsonElement().jsonPrimitive.content) else BigDecimal(decoder.decodeString())

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: BigDecimal) {
        if (encoder is JsonEncoder) encoder.encodeJsonElement(JsonUnquotedLiteral(value.toPlainString())) else encoder.encodeString(value.toPlainString())
    }
}

typealias Decimal = @Serializable(DecimalSerializer::class) BigDecimal

/** La página de un servicio: `{content, page{number, size, totalElements, totalPages}}`. */
@Serializable
data class PageDto<T>(val content: List<T> = emptyList(), val page: PageMetaDto = PageMetaDto())

@Serializable
data class PageMetaDto(val number: Int = 0, val size: Int = 0, val totalElements: Long = 0, val totalPages: Int = 0)

