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
    id, type, code, trackId, executionPackageId, kp, orderInTrack, hasFoundation, hasAnchorage, hasPortal, rigid, enabled,
)

internal fun WireRunDto.toEntity() = WireRunEntity(id, code, trackId, executionPackageId, startKp, endKp, lengthM, system, enabled)

internal fun FleetVehicleDto.toEntity() = FleetVehicleEntity(id, code, name, typeName, active)

internal fun ReportSummaryDto.toEntity() = DailyReportEntity(
    id = id, code = code, reportDate = reportDate, shift = shift, status = status, teamId = teamId, teamCode = teamCode,
    teamName = teamName, executionPackageId = executionPackageId, notes = null, incidents = null, personHours = personHours,
    entryCount = entries, peopleCount = people, rejectionReason = null, submittedBy = null, approvedBy = null,
    version = version, detailVersion = null,
)

internal fun ReportDto.toEntities() = ReportWithDetail(
    report = DailyReportEntity(
        id = id, code = code, reportDate = reportDate, shift = shift, status = status, teamId = teamId, teamCode = teamCode,
        teamName = teamName, executionPackageId = executionPackageId, notes = notes, incidents = incidents,
        personHours = personHours, entryCount = entries.size, peopleCount = people.size, rejectionReason = rejectionReason,
        submittedBy = submittedBy, approvedBy = approvedBy, version = version, detailVersion = version,
    ),
    people = people.map { ReportPersonEntity(id, it.personId, it.code, it.fullName, it.username, it.role, it.hours) },
    vehicles = vehicles.map { ReportVehicleEntity(id, it.vehicleId, it.code, it.name) },
    entries = entries.mapIndexed { index, it ->
        ReportEntryEntity(
            id = it.id, reportId = id, position = index, activityCode = it.activityCode, activityName = it.activityName,
            unit = it.unit, elementId = it.element?.id, elementType = it.element?.type, elementCode = it.element?.code,
            elementKp = it.element?.kp, wireRunId = it.wireRun?.id, wireRunCode = it.wireRun?.code,
            trackId = it.element?.trackId ?: it.wireRun?.trackId, quantity = it.quantity, fromKp = it.fromKp, toKp = it.toKp,
            notes = it.notes, warning = it.warning,
        )
    },
    materials = materials.mapIndexed { index, it ->
        ReportMaterialEntity(
            id = it.id, reportId = id, position = index, materialId = it.materialId, materialCode = it.materialCode,
            materialName = it.materialName, unitOfMeasure = it.unitOfMeasure, warehouseId = it.warehouseId,
            quantity = it.quantity, notes = it.notes, stockStatus = it.stockStatus, stockError = it.stockError,
        )
    },
)
