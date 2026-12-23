package com.alejandro.mtomobile.feature.production.data

import com.alejandro.mtomobile.core.database.ActivityEntity
import com.alejandro.mtomobile.core.database.DailyReportEntity
import com.alejandro.mtomobile.core.database.FleetVehicleEntity
import com.alejandro.mtomobile.core.database.PersonRef
import com.alejandro.mtomobile.core.database.ReportEntryEntity
import com.alejandro.mtomobile.core.database.ReportMaterialEntity
import com.alejandro.mtomobile.core.database.ReportPersonEntity
import com.alejandro.mtomobile.core.database.ReportVehicleEntity
import com.alejandro.mtomobile.core.database.ReportWithDetail
import com.alejandro.mtomobile.core.database.TeamEntity
import com.alejandro.mtomobile.core.database.TeamVehicleRef
import com.alejandro.mtomobile.core.database.WireRunEntity
import com.alejandro.mtomobile.core.database.WorkElementEntity
import com.alejandro.mtomobile.feature.production.remote.ActivityDto
import com.alejandro.mtomobile.feature.production.remote.ElementDto
import com.alejandro.mtomobile.feature.production.remote.FleetVehicleDto
import com.alejandro.mtomobile.feature.production.remote.ReportDto
import com.alejandro.mtomobile.feature.production.remote.ReportEntryDto
import com.alejandro.mtomobile.feature.production.remote.ReportMaterialDto
import com.alejandro.mtomobile.feature.production.remote.ReportSummaryDto
import com.alejandro.mtomobile.feature.production.remote.TeamDto
import com.alejandro.mtomobile.feature.production.remote.TeamPersonDto
import com.alejandro.mtomobile.feature.production.remote.WireRunDto
import java.util.Locale

/* De lo que da el servicio a lo que se guarda. Sin reglas: una foto. */

private fun TeamPersonDto.toRef() = PersonRef(personId, code, fullName, username)

internal fun TeamDto.toEntity(): TeamEntity {
    // Quien figura en el equipo, como lo cuenta el ámbito del servicio: jefe, supervisor, jefe de supervisores o lineman.
    val everyone = listOfNotNull(leader, supervisor, chiefSupervisor) + members + crew
    return TeamEntity(
        id = id,
        code = code,
        name = name,
        active = active,
        executionPackageIds = executionPackageIds,
        leader = leader?.toRef(),
        crew = crew.ifEmpty { members }.map { it.toRef() },
        vehicles = vehicles.map { TeamVehicleRef(it.id, it.code, it.main) },
        usernames = everyone.mapNotNull { it.username?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) }.distinct(),
    )
}

internal fun ActivityDto.toEntity() = ActivityEntity(code, name, sortOrder, scope, applicability, unit, stage, wireSystems, active)

internal fun ElementDto.toEntity() = WorkElementEntity(
    id, type, code, trackId, executionPackageId, kp, orderInTrack, hasFoundation, hasAnchorage, hasPortal, anchorageCodes, rigid, enabled,
)

internal fun WireRunDto.toEntity() = WireRunEntity(id, code, trackId, executionPackageId, startKp, endKp, lengthM, system, enabled)

internal fun FleetVehicleDto.toEntity() = FleetVehicleEntity(id, code, name, typeName, active)

internal fun ReportSummaryDto.toEntity() = DailyReportEntity(
    id = id, serverId = id, code = code, reportDate = reportDate, shift = shift, status = status, teamId = teamId, teamCode = teamCode,
    teamName = teamName, executionPackageId = executionPackageId, notes = null, incidents = null, personHours = personHours,
    entryCount = entries, peopleCount = people, rejectionReason = null, submittedBy = null, approvedBy = null,
    version = version, detailVersion = null,
)

/** El parte del servicio, guardado con el id que tiene en el dispositivo ([localId]; el del servicio si vino de él). */
internal fun ReportDto.toEntities(localId: String = id) = ReportWithDetail(
    report = DailyReportEntity(
        id = localId, serverId = id, code = code, reportDate = reportDate, shift = shift, status = status, teamId = teamId, teamCode = teamCode,
        teamName = teamName, executionPackageId = executionPackageId, notes = notes, incidents = incidents,
        personHours = personHours, entryCount = entries.size, peopleCount = people.size, rejectionReason = rejectionReason,
        submittedBy = submittedBy, approvedBy = approvedBy, version = version, detailVersion = version,
    ),
    people = people.map { ReportPersonEntity(localId, it.personId, it.code, it.fullName, it.username, it.role, it.hours) },
    vehicles = vehicles.map { ReportVehicleEntity(localId, it.vehicleId, it.code, it.name) },
    entries = entries.mapIndexed { index, it -> it.toEntity(localId, index) },
    materials = materials.mapIndexed { index, it -> it.toEntity(localId, index) },
)

internal fun ReportEntryDto.toEntity(reportId: String, position: Int) = ReportEntryEntity(
    id = id, reportId = reportId, position = position, activityCode = activityCode, activityName = activityName,
    unit = unit, elementId = element?.id, elementType = element?.type, elementCode = element?.code,
    elementKp = element?.kp, wireRunId = wireRun?.id, wireRunCode = wireRun?.code,
    trackId = element?.trackId ?: wireRun?.trackId, quantity = quantity, fromKp = fromKp, toKp = toKp,
    notes = notes, warning = warning,
)

internal fun ReportMaterialDto.toEntity(reportId: String, position: Int) = ReportMaterialEntity(
    id = id, reportId = reportId, position = position, materialId = materialId, materialCode = materialCode,
    materialName = materialName, unitOfMeasure = unitOfMeasure, warehouseId = warehouseId,
    quantity = quantity, notes = notes, stockStatus = stockStatus, stockError = stockError,
)
