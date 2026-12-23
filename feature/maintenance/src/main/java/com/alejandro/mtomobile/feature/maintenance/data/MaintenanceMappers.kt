package com.alejandro.mtomobile.feature.maintenance.data

import com.alejandro.mtomobile.core.database.MaintenanceCheckItemEntity
import com.alejandro.mtomobile.core.database.MaintenanceShiftEntity
import com.alejandro.mtomobile.core.database.MaintenanceTaskEntity
import com.alejandro.mtomobile.core.database.TaskWithItems
import com.alejandro.mtomobile.feature.maintenance.remote.CrewPersonDto
import com.alejandro.mtomobile.feature.maintenance.remote.ShiftDto
import com.alejandro.mtomobile.feature.maintenance.remote.TaskDto
import java.time.Instant

/** Un `Instant` del servicio en milisegundos; lo que no se sabe leer, nada. */
internal fun String?.toMillis(): Long? = this?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

private fun CrewPersonDto.label(): String? = fullName ?: code ?: username

private fun codeAndName(code: String?, name: String?): String? = listOfNotNull(code, name?.takeIf { it != code }).joinToString(" · ").ifEmpty { null }

internal fun ShiftDto.toEntity() = MaintenanceShiftEntity(
    id = id, code = code, shiftDate = shiftDate, status = status, teamId = team?.id, teamCode = team?.code, teamName = team?.name,
    possessionType = possessionType, plannedStart = plannedStart.toMillis(), plannedEnd = plannedEnd.toMillis(),
    actualStart = actualStart.toMillis(), actualEnd = actualEnd.toMillis(), executionPackageId = executionPackageId, trackIds = trackIds,
    startKp = startKp, endKp = endKp, leader = teamLeader?.label(), supervisor = supervisor?.label(),
    linemen = linemen.mapNotNull { it.label() }, vehicles = vehicles.map { codeAndName(it.code, it.name) ?: "#${it.vehicleId.orEmpty().take(8)}" }, vehicleIds = vehicles.map { it.vehicleId.orEmpty() },
    instruments = instruments.mapNotNull { codeAndName(it.code, it.name) }, earthingPoints = earthingPoints, observations = observations,
)

/** Una tarea con su checklist, colgada del turno en el que se ve (el que la trajo). */
internal fun TaskDto.toEntities(shiftId: String) = TaskWithItems(
    task = MaintenanceTaskEntity(
        id = id, shiftId = shiftId, orderId = orderId, sequence = sequence, description = description, status = status,
        assetId = asset?.id, assetCode = asset?.code, assetName = asset?.name, assetType = asset?.type, trackId = asset?.trackId, startKp = asset?.startKp,
        endKp = asset?.endKp, startedAt = startedAt.toMillis(), completedAt = completedAt.toMillis(), notes = notes,
        defectsFound = defectsFound, taskTypeCodes = taskTypeCodes,
    ),
    items = checkItems.map {
        MaintenanceCheckItemEntity(
            id = it.id, taskId = id, orderIndex = it.orderIndex, code = it.code, label = it.label, unit = it.unit, minValue = it.minValue,
            maxValue = it.maxValue, requiresMeasure = it.requiresMeasure, measuredValue = it.measuredValue, itemResult = it.itemResult,
            notes = it.notes, outOfRange = it.outOfRange == true,
        )
    },
)
