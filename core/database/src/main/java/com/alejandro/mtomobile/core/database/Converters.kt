package com.alejandro.mtomobile.core.database

import androidx.room.TypeConverter
import kotlinx.serialization.json.Json
import java.math.BigDecimal

/** Las listas van como JSON y los decimales como su texto exacto: un `numeric(19,6)` no cabe en un `Double`. */
internal class Converters {
    private val json = Json { ignoreUnknownKeys = true }

    @TypeConverter
    fun decimalToText(value: BigDecimal?): String? = value?.toPlainString()

    @TypeConverter
    fun textToDecimal(value: String?): BigDecimal? = value?.toBigDecimalOrNull()

    @TypeConverter
    fun longsToText(value: List<Long>): String = json.encodeToString(value)

    @TypeConverter
    fun textToLongs(value: String): List<Long> = json.decodeFromString(value)

    @TypeConverter
    fun stringsToText(value: List<String>): String = json.encodeToString(value)

    @TypeConverter
    fun textToStrings(value: String): List<String> = json.decodeFromString(value)

    @TypeConverter
    fun personToText(value: PersonRef?): String? = value?.let { json.encodeToString(it) }

    @TypeConverter
    fun textToPerson(value: String?): PersonRef? = value?.let { json.decodeFromString(it) }

    @TypeConverter
    fun peopleToText(value: List<PersonRef>): String = json.encodeToString(value)

    @TypeConverter
    fun textToPeople(value: String): List<PersonRef> = json.decodeFromString(value)

    @TypeConverter
    fun vehiclesToText(value: List<TeamVehicleRef>): String = json.encodeToString(value)

    @TypeConverter
    fun textToVehicles(value: String): List<TeamVehicleRef> = json.decodeFromString(value)
}
