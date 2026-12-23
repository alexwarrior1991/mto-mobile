package com.alejandro.mtomobile.feature.production.data

import androidx.room.withTransaction
import com.alejandro.mtomobile.core.database.DailyReportEntity
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.alejandro.mtomobile.core.database.PendingOperationEntity
import com.alejandro.mtomobile.core.database.ReportEntryEntity
import com.alejandro.mtomobile.core.database.ReportPersonEntity
import com.alejandro.mtomobile.core.database.ReportVehicleEntity
import com.alejandro.mtomobile.core.network.ApiException
import com.alejandro.mtomobile.core.database.ReportMaterialEntity
import com.alejandro.mtomobile.feature.production.remote.AddEntriesBody
import com.alejandro.mtomobile.feature.production.remote.AddMaterialBody
import com.alejandro.mtomobile.feature.production.remote.PersonHoursBody
import com.alejandro.mtomobile.feature.production.remote.RejectBody
import com.alejandro.mtomobile.feature.production.remote.ReplacePeopleBody
import com.alejandro.mtomobile.feature.production.remote.ReplaceVehiclesBody
import com.alejandro.mtomobile.feature.production.remote.CreateReportBody
import com.alejandro.mtomobile.feature.production.remote.ProductionApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigDecimal
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Qué es cada operación de la cola. */
object OperationKind {
    const val CREATE_REPORT = "CREATE_REPORT"
    const val ADD_ENTRIES = "ADD_ENTRIES"
    const val SAVE_NOTES = "SAVE_NOTES"
    const val DELETE_ENTRY = "DELETE_ENTRY"
    const val SUBMIT = "SUBMIT"
    const val REPLACE_PEOPLE = "REPLACE_PEOPLE"
    const val REPLACE_VEHICLES = "REPLACE_VEHICLES"
    const val ADD_MATERIAL = "ADD_MATERIAL"
    const val DELETE_MATERIAL = "DELETE_MATERIAL"
    const val APPROVE = "APPROVE"
    const val REJECT = "REJECT"
}

@Serializable
internal data class NotesPayload(val notes: String? = null, val incidents: String? = null)

@Serializable
internal data class DeleteEntryPayload(val entryId: String)

/** Lo que el dispositivo sabe que el servicio va a rechazar, dicho antes de guardar nada. */
class LocalRuleException(val rule: Rule) : Exception(rule.name) {
    enum class Rule { DUPLICATE_REPORT, UNKNOWN_TEAM, NOT_EDITABLE, NOTHING_TO_RECORD, SYNCING, NO_PEOPLE, UNKNOWN_PERSON, TOO_MANY_VEHICLES, UNKNOWN_MATERIAL, NOT_REMOVABLE, NOT_REVIEWABLE }
}

/** Cómo acabó de mandarse la cola. */
enum class PushOutcome { DONE, OFFLINE, SIGNED_OUT }

/**
 * Lo que se escribe en un parte, **primero en el dispositivo y después en el servicio**.
 *
 * Cada acción de la persona hace dos cosas en una sola transacción local: cambia lo que ve (el parte, sus
 * líneas) y apunta una operación en la cola de salida. Con cobertura o sin ella la pantalla responde en el
 * acto, y nada se pierde si la aplicación se cierra. [push] vacía la cola cuando hay red.
 *
 * Las reglas de la cola:
 *
 * - **En orden dentro de cada parte**, y un parte no estorba a otro.
 * - **Cada escritura que no se puede repetir lleva su `Idempotency-Key`**, la misma en cada intento: una
 *   respuesta perdida no duplica nada.
 * - **Sin respuesta, la operación se queda como estaba** y se para: se volverá a intentar.
 * - **Un no del servicio no se pierde ni se reintenta solo**: la operación queda `REJECTED` con su motivo
 *   y la persona decide (descartarla o reintentarla). Las demás líneas del parte siguen su camino; un parte
 *   con algo rechazado no se envía, y uno que el servicio no dejó crear no manda nada más.
 * - **Al quedar vacía la cola de un parte, se relee del servicio**: lo que se pintó de memoria se sustituye
 *   por lo que el servicio guardó de verdad.
 */
@Singleton
class ProductionOutbox @Inject constructor(
    private val database: MtoDatabase,
    private val api: ProductionApi,
    private val clock: Clock,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val reports get() = database.reportDao()
    private val reference get() = database.referenceDao()
    private val outbox get() = database.outboxDao()

    private val pushing = Mutex()

    /**
     * La operación que está viajando ahora mismo. Se fija y se lee **dentro de una transacción de
     * escritura**, que Room corre de una en una: así, quien edita en local o ve que la operación aún no ha
     * salido (y puede cambiarla), o ve que está en el aire (y no la toca). Sin esto, unas notas fundidas en
     * una creación que ya viajaba se perdían al borrarse la operación.
     */
    @Volatile
    private var inFlight: Long? = null

    // ---- lo que hace la persona: local, en una transacción

    /** Un parte nuevo, con la dotación y los vehículos de su equipo como los tiene el dispositivo. Devuelve su id local. */
    suspend fun createReport(body: CreateReportBody): String = database.withTransaction {
        val team = reference.team(body.teamId) ?: throw LocalRuleException(LocalRuleException.Rule.UNKNOWN_TEAM)
        // Un parte por equipo, fecha y turno: el servicio no admite dos, y aquí se dice antes de escribir nada.
        if (reports.countFor(body.teamId, body.reportDate, body.shift) > 0) throw LocalRuleException(LocalRuleException.Rule.DUPLICATE_REPORT)

        val id = UUID.randomUUID().toString()
        val leaderId = team.leader?.personId
        val crew = (listOfNotNull(team.leader) + team.crew).distinctBy { it.personId }
        reports.upsertReports(
            listOf(
                DailyReportEntity(
                    id = id, serverId = null, code = "", reportDate = body.reportDate, shift = body.shift, status = STATUS_DRAFT,
                    teamId = team.id, teamCode = team.code, teamName = team.name, executionPackageId = body.executionPackageId,
                    notes = body.notes, incidents = body.incidents, personHours = DEFAULT_HOURS.multiply(BigDecimal(crew.size)),
                    entryCount = 0, peopleCount = crew.size, rejectionReason = null, submittedBy = null, approvedBy = null,
                    version = 0, detailVersion = 0,
                ),
            ),
        )
        // Lo mismo que hará el servicio al crearlo: la dotación del equipo a una jornada y sus vehículos.
        reports.upsertPeople(
            crew.map { ReportPersonEntity(id, it.personId, it.code, it.fullName, it.username, if (it.personId == leaderId) "LEADER" else "LINEMAN", DEFAULT_HOURS) },
        )
        val fleet = reference.vehiclesByIds(team.vehicles.map { it.id }).associateBy { it.id }
        reports.upsertVehicles(team.vehicles.map { ReportVehicleEntity(id, it.id, fleet[it.id]?.code ?: it.code, fleet[it.id]?.name) })
        enqueue(id, OperationKind.CREATE_REPORT, json.encodeToString(body))
        id
    }

    /** Avance sobre elementos o sobre un cantón: las líneas se ven ya, marcadas como pendientes. */
    suspend fun addEntries(reportId: String, body: AddEntriesBody) = database.withTransaction {
        val report = editable(reportId)
        val activity = reference.activity(body.activityCode)
        val operationId = enqueue(reportId, OperationKind.ADD_ENTRIES, json.encodeToString(body))
        var position = (reports.entriesOnce(reportId).maxOfOrNull { it.position } ?: -1) + 1

        fun row(build: ReportEntryEntity.() -> ReportEntryEntity) = ReportEntryEntity(
            id = UUID.randomUUID().toString(), reportId = report.id, position = position++, activityCode = body.activityCode,
            activityName = activity?.name, unit = activity?.unit, elementId = null, elementType = null, elementCode = null,
            elementKp = null, wireRunId = null, wireRunCode = null, trackId = null, quantity = null, fromKp = body.fromKp,
            toKp = body.toKp, notes = body.notes, warning = null, pendingOperationId = operationId,
        ).build()

        val rows = if (body.wireRunId != null) {
            val run = reference.wireRun(body.wireRunId)
            // Con el tramo dicho y sin metros, los metros son su distancia: es lo que pondrá el servicio.
            val metres = body.quantity ?: if (body.fromKp != null && body.toKp != null) body.toKp.subtract(body.fromKp).abs() else null
            listOf(row { copy(wireRunId = body.wireRunId, wireRunCode = run?.code, trackId = run?.trackId, quantity = metres) })
        } else {
            val ids = body.elementIds.orEmpty()
            if (ids.isEmpty()) throw LocalRuleException(LocalRuleException.Rule.NOTHING_TO_RECORD)
            val elements = reference.elementsByIds(ids).associateBy { it.id }
            ids.map { id ->
                val element = elements[id]
                row {
                    copy(elementId = id, elementType = element?.type, elementCode = element?.code, elementKp = element?.kp, trackId = element?.trackId, quantity = BigDecimal.ONE)
                }
            }
        }
        reports.upsertEntries(rows)
        reports.recountEntries(reportId)
    }

    /** Las notas y las incidencias. Varias ediciones seguidas son una sola operación: viaja lo último. */
    suspend fun saveNotes(reportId: String, notes: String?, incidents: String?) = database.withTransaction {
        editable(reportId)
        val clean = NotesPayload(notes?.trim()?.takeIf(String::isNotEmpty), incidents?.trim()?.takeIf(String::isNotEmpty))
        reports.updateNotes(reportId, clean.notes, clean.incidents)
        val pending = outbox.operationsOfOnce(reportId).filter { it.state == PendingOperationEntity.STATE_PENDING && it.id != inFlight }
        val create = pending.firstOrNull { it.kind == OperationKind.CREATE_REPORT }
        val previous = pending.firstOrNull { it.kind == OperationKind.SAVE_NOTES }
        when {
            // El parte aún no existe en el servicio: nace ya con sus notas.
            create != null -> {
                val body = json.decodeFromString<CreateReportBody>(create.payload).copy(notes = clean.notes, incidents = clean.incidents)
                outbox.update(create.copy(payload = json.encodeToString(body)))
            }
            previous != null -> outbox.update(previous.copy(payload = json.encodeToString(clean)))
            else -> enqueue(reportId, OperationKind.SAVE_NOTES, json.encodeToString(clean))
        }
    }

    /** Quita una línea. Si aún no había salido del dispositivo, no llega a viajar nada. */
    suspend fun removeEntry(reportId: String, entryId: String) = database.withTransaction {
        editable(reportId)
        val entry = reports.entriesOnce(reportId).firstOrNull { it.id == entryId } ?: return@withTransaction
        val operationId = entry.pendingOperationId
        // La línea está viajando ahora mismo: en un momento tendrá su id del servicio y se podrá quitar.
        if (operationId != null && operationId == inFlight) throw LocalRuleException(LocalRuleException.Rule.SYNCING)
        reports.deleteEntry(entryId)
        if (operationId == null) {
            enqueue(reportId, OperationKind.DELETE_ENTRY, json.encodeToString(DeleteEntryPayload(entryId)))
        } else {
            val operation = outbox.operation(operationId)
            val body = operation?.let { json.decodeFromString<AddEntriesBody>(it.payload) }
            val left = body?.elementIds.orEmpty().filter { it != entry.elementId }
            when {
                operation == null -> Unit
                // Era la última línea de su operación (o un cantón): la operación sobra.
                body?.wireRunId != null || left.isEmpty() -> outbox.delete(operationId)
                else -> outbox.update(operation.copy(payload = json.encodeToString(body!!.copy(elementIds = left))))
            }
        }
        reports.recountEntries(reportId)
    }

    /**
     * Quién trabajó, la lista entera con sus horas. Solo entra quien figura en algún equipo activo (o ya
     * estaba en el parte), como en el servicio. Varias ediciones seguidas son una operación: viaja la última.
     */
    suspend fun replacePeople(reportId: String, people: List<PersonHoursBody>) = database.withTransaction {
        val report = editable(reportId)
        if (people.isEmpty()) throw LocalRuleException(LocalRuleException.Rule.NO_PEOPLE)
        val current = reports.peopleOnce(reportId).associateBy { it.personId }
        val teams = reference.teamsOnce().filter { it.active }
        val own = teams.firstOrNull { it.id == report.teamId }
        val known = teams.flatMap { listOfNotNull(it.leader) + it.crew }.associateBy { it.personId }
        val rows = people.distinctBy { it.personId }.map { wanted ->
            current[wanted.personId]?.copy(hours = wanted.hours) ?: run {
                val person = known[wanted.personId] ?: throw LocalRuleException(LocalRuleException.Rule.UNKNOWN_PERSON)
                val role = when {
                    own?.leader?.personId == person.personId -> "LEADER"
                    own?.crew.orEmpty().any { it.personId == person.personId } -> "LINEMAN"
                    else -> "REINFORCEMENT"
                }
                ReportPersonEntity(reportId, person.personId, person.code, person.fullName, person.username, role, wanted.hours)
            }
        }
        reports.replacePeople(reportId, rows)
        coalesce(reportId, OperationKind.REPLACE_PEOPLE, json.encodeToString(ReplacePeopleBody(rows.map { PersonHoursBody(it.personId, it.hours ?: BigDecimal.ZERO) })))
    }

    /** Los vehículos del parte, la lista entera (vacía si se quiere), de la flota activa o de los que ya llevaba. */
    suspend fun replaceVehicles(reportId: String, vehicleIds: List<String>) = database.withTransaction {
        editable(reportId)
        val ids = vehicleIds.distinct()
        if (ids.size > MAX_VEHICLES) throw LocalRuleException(LocalRuleException.Rule.TOO_MANY_VEHICLES)
        val fleet = reference.vehiclesByIds(ids).associateBy { it.id }
        reports.replaceVehicles(reportId, ids.map { ReportVehicleEntity(reportId, it, fleet[it]?.code, fleet[it]?.name) })
        coalesce(reportId, OperationKind.REPLACE_VEHICLES, json.encodeToString(ReplaceVehiclesBody(ids)))
    }

    /** Material gastado: se apunta ya, y sale del almacén cuando el parte se envíe. */
    suspend fun addMaterial(reportId: String, body: AddMaterialBody) = database.withTransaction {
        editable(reportId)
        val material = database.stockDao().material(body.materialId) ?: throw LocalRuleException(LocalRuleException.Rule.UNKNOWN_MATERIAL)
        val operationId = enqueue(reportId, OperationKind.ADD_MATERIAL, json.encodeToString(body))
        val position = (reports.materialsOnce(reportId).maxOfOrNull { it.position } ?: -1) + 1
        reports.upsertMaterials(
            listOf(
                ReportMaterialEntity(
                    id = UUID.randomUUID().toString(), reportId = reportId, position = position, materialId = material.id,
                    materialCode = material.code, materialName = material.name, unitOfMeasure = material.unitOfMeasure,
                    warehouseId = body.warehouseId, quantity = body.quantity, notes = body.notes, stockStatus = "PENDING",
                    stockError = null, pendingOperationId = operationId,
                ),
            ),
        )
    }

    /** Quita una línea de material que seguro no ha salido del almacén. Si aún no había salido del dispositivo, no viaja nada. */
    suspend fun removeMaterial(reportId: String, lineId: String) = database.withTransaction {
        editable(reportId)
        val line = reports.materialsOnce(reportId).firstOrNull { it.id == lineId } ?: return@withTransaction
        val operationId = line.pendingOperationId
        if (operationId != null && operationId == inFlight) throw LocalRuleException(LocalRuleException.Rule.SYNCING)
        // Lo que salió, o pudo salir (sin respuesta del almacén), no se quita: el servicio tampoco deja.
        if (line.stockStatus != "PENDING" && line.stockStatus != "REJECTED") throw LocalRuleException(LocalRuleException.Rule.NOT_REMOVABLE)
        reports.deleteMaterial(lineId)
        if (operationId == null) enqueue(reportId, OperationKind.DELETE_MATERIAL, json.encodeToString(DeleteEntryPayload(lineId))) else outbox.delete(operationId)
    }

    /** Una lista entera sustituye a la anterior: si hay una de la misma clase esperando (y no en el aire), viaja solo la última. */
    private suspend fun coalesce(reportId: String, kind: String, payload: String) {
        val previous = outbox.operationsOfOnce(reportId).firstOrNull { it.kind == kind && it.state == PendingOperationEntity.STATE_PENDING && it.id != inFlight }
        if (previous != null) outbox.update(previous.copy(payload = payload)) else enqueue(reportId, kind, payload)
    }

    /** Aprueba un parte enviado. Lo decide quien supervisa, también sin cobertura: sale cuando la haya. */
    suspend fun approve(reportId: String) = database.withTransaction {
        reviewable(reportId)
        reports.updateStatus(reportId, STATUS_APPROVED, null)
        enqueue(reportId, OperationKind.APPROVE, "{}")
    }

    /** Rechaza un parte enviado con su motivo: vuelve a borrador, para que su equipo lo corrija. */
    suspend fun reject(reportId: String, reason: String) = database.withTransaction {
        reviewable(reportId)
        val clean = reason.trim()
        reports.updateStatus(reportId, STATUS_DRAFT, clean)
        enqueue(reportId, OperationKind.REJECT, json.encodeToString(RejectBody(clean)))
    }

    /** Solo se revisa un parte enviado que el servicio ya tiene y sin nada a medias en este dispositivo. */
    private suspend fun reviewable(reportId: String): DailyReportEntity {
        val report = reports.reportOnce(reportId)
        if (report == null || report.serverId == null || report.status != STATUS_SUBMITTED || outbox.operationsOfOnce(reportId).isNotEmpty()) {
            throw LocalRuleException(LocalRuleException.Rule.NOT_REVIEWABLE)
        }
        return report
    }

    /** Envía el parte: desde aquí no se edita más. Viajará detrás de todo lo que tenga pendiente. */
    suspend fun submit(reportId: String) = database.withTransaction {
        editable(reportId)
        enqueue(reportId, OperationKind.SUBMIT, "{}")
    }

    /** Descarta una operación (normalmente una rechazada) y lo que pintó. Descartar la creación descarta el parte entero. */
    suspend fun discard(operationId: Long) = database.withTransaction {
        val operation = outbox.operation(operationId) ?: return@withTransaction
        if (operationId == inFlight) throw LocalRuleException(LocalRuleException.Rule.SYNCING)
        when (operation.kind) {
            OperationKind.CREATE_REPORT -> reports.deleteReport(operation.reportId)
            // Una revisión que no llegó a aplicarse: el parte sigue enviado, como estaba.
            OperationKind.APPROVE, OperationKind.REJECT -> {
                reports.updateStatus(operation.reportId, STATUS_SUBMITTED, null)
                outbox.delete(operationId)
                reports.markStale(operation.reportId)
            }
            else -> {
                reports.deleteEntriesOf(operationId)
                reports.deleteMaterialsOf(operationId)
                outbox.delete(operationId)
                reports.recountEntries(operation.reportId)
                // Unas notas o una línea quitada que no llegaron a aplicarse: lo que se ve ya no es lo del servicio.
                reports.markStale(operation.reportId)
            }
        }
    }

    /** Vuelve a intentar una operación rechazada tal cual: la persona ha arreglado el motivo en otro sitio. */
    suspend fun retry(operationId: Long) = outbox.markPending(operationId)

    // ---- mandarlo al servicio

    /** Manda lo pendiente, parte a parte. Una pasada a la vez. */
    suspend fun push(): PushOutcome = pushing.withLock {
        for (reportId in outbox.reportsWithPending()) {
            val outcome = pushReport(reportId)
            if (outcome != PushOutcome.DONE) return@withLock outcome
        }
        PushOutcome.DONE
    }

    private suspend fun pushReport(reportId: String): PushOutcome {
        for (candidate in outbox.operationsOfOnce(reportId)) {
            val rejected = outbox.operationsOfOnce(reportId).any { it.state == PendingOperationEntity.STATE_REJECTED }
            if (candidate.state == PendingOperationEntity.STATE_REJECTED) {
                // Un parte que el servicio no dejó crear no manda nada más.
                if (candidate.kind == OperationKind.CREATE_REPORT) return PushOutcome.DONE
                continue
            }
            // Con algo rechazado el parte no se envía: iría sin lo que la persona cree que lleva.
            if (candidate.kind == OperationKind.SUBMIT && rejected) return PushOutcome.DONE
            val report = reports.reportOnce(reportId) ?: return PushOutcome.DONE
            // Desde aquí la operación está en el aire y nadie la cambia (ver [inFlight]); se lee otra vez
            // dentro de la misma transacción, por si alguien la cambió o la descartó justo antes.
            val operation = database.withTransaction {
                outbox.operation(candidate.id)?.also { inFlight = it.id }
            } ?: continue
            try {
                send(operation, report)
                outbox.delete(operation.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                when {
                    e is ApiException.SessionExpired -> return PushOutcome.SIGNED_OUT
                    isTransient(e) -> return PushOutcome.OFFLINE
                    alreadyDone(operation, report, e) -> outbox.delete(operation.id)
                    else -> {
                        val problem = (e as? ApiException.Http)?.problem
                        outbox.markRejected(operation.id, problem?.code, problem?.detail)
                        if (operation.kind == OperationKind.CREATE_REPORT) return PushOutcome.DONE
                    }
                }
            } catch (e: SerializationException) {
                // Una respuesta que no se sabe leer: no se sabe qué pasó. Se queda pendiente; su clave la protege.
                return PushOutcome.OFFLINE
            } finally {
                inFlight = null
            }
        }
        refreshFromService(reportId)
        return PushOutcome.DONE
    }

    private suspend fun send(operation: PendingOperationEntity, report: DailyReportEntity) {
        when (operation.kind) {
            OperationKind.CREATE_REPORT -> {
                val created = api.createReport(operation.idempotencyKey, json.decodeFromString(operation.payload))
                reports.bindToServer(report.id, created.id, created.code, created.version)
            }
            OperationKind.ADD_ENTRIES -> {
                val recorded = api.addEntries(serverId(report), operation.idempotencyKey, json.decodeFromString(operation.payload))
                // Las líneas pintadas de memoria pasan a ser las del servicio, con su id: desde aquí,
                // quitar una es un borrado en el servicio. Y su aviso de orden de montaje, si lo trae.
                database.withTransaction {
                    val first = reports.entriesOnce(report.id).filter { it.pendingOperationId == operation.id }.minOfOrNull { it.position }
                        ?: ((reports.entriesOnce(report.id).maxOfOrNull { it.position } ?: -1) + 1)
                    reports.deleteEntriesOf(operation.id)
                    reports.upsertEntries(recorded.mapIndexed { index, entry -> entry.toEntity(report.id, first + index) })
                    reports.recountEntries(report.id)
                }
            }
            OperationKind.SAVE_NOTES -> {
                val notes = json.decodeFromString<NotesPayload>(operation.payload)
                // La versión se lee justo antes: las operaciones anteriores de esta misma cola ya la subieron.
                val current = api.report(serverId(report))
                val patch = buildJsonObject {
                    put("notes", notes.notes?.let(::JsonPrimitive) ?: JsonNull)
                    put("incidents", notes.incidents?.let(::JsonPrimitive) ?: JsonNull)
                    put("version", JsonPrimitive(current.version))
                }
                api.patchReport(current.id, patch.toString().toRequestBody(MERGE_PATCH))
            }
            OperationKind.DELETE_ENTRY -> api.deleteEntry(serverId(report), json.decodeFromString<DeleteEntryPayload>(operation.payload).entryId)
            OperationKind.REPLACE_PEOPLE -> api.replacePeople(serverId(report), json.decodeFromString(operation.payload))
            OperationKind.REPLACE_VEHICLES -> api.replaceVehicles(serverId(report), json.decodeFromString(operation.payload))
            OperationKind.ADD_MATERIAL -> {
                val line = api.addMaterial(serverId(report), operation.idempotencyKey, json.decodeFromString(operation.payload))
                // La línea pintada de memoria pasa a ser la del servicio, con su id.
                database.withTransaction {
                    val position = reports.materialsOnce(report.id).firstOrNull { it.pendingOperationId == operation.id }?.position
                        ?: ((reports.materialsOnce(report.id).maxOfOrNull { it.position } ?: -1) + 1)
                    reports.deleteMaterialsOf(operation.id)
                    reports.upsertMaterials(listOf(line.toEntity(report.id, position)))
                }
            }
            OperationKind.DELETE_MATERIAL -> api.deleteMaterial(serverId(report), json.decodeFromString<DeleteEntryPayload>(operation.payload).entryId)
            OperationKind.SUBMIT -> api.submit(serverId(report))
            OperationKind.APPROVE -> api.approve(serverId(report))
            OperationKind.REJECT -> api.reject(serverId(report), json.decodeFromString(operation.payload))
            // Una operación de una versión posterior de la aplicación: no se sabe mandar, y no se inventa.
            else -> throw ApiException.Unanswered(null, null)
        }
    }

    /**
     * Lo que el servicio rechaza porque **ya está hecho**: la respuesta de un intento anterior se perdió.
     * Quitar una línea que ya no existe, o enviar un parte que ya no es un borrador.
     */
    private suspend fun alreadyDone(operation: PendingOperationEntity, report: DailyReportEntity, e: ApiException): Boolean = when {
        (operation.kind == OperationKind.DELETE_ENTRY || operation.kind == OperationKind.DELETE_MATERIAL) && e is ApiException.NotFound -> true
        e is ApiException.Conflict && operation.kind in STATE_CHANGES ->
            try {
                val current = api.report(serverId(report))
                when (operation.kind) {
                    OperationKind.SUBMIT -> current.status != STATUS_DRAFT
                    OperationKind.APPROVE -> current.status == STATUS_APPROVED
                    // Rechazado ya, y con este mismo motivo: fue este rechazo, no el de otra persona.
                    else -> current.status == STATUS_DRAFT && current.rejectionReason == json.decodeFromString<RejectBody>(operation.payload).reason
                }
            } catch (_: ApiException) {
                false
            }
        else -> false
    }

    /** Sin respuesta, o un servicio que no está: se reintenta. Lo demás es un no. */
    private fun isTransient(e: ApiException) =
        e is ApiException.Unreachable || e is ApiException.Unanswered || e is ApiException.Unavailable || e is ApiException.TooManyRequests

    /** Con la cola del parte vacía, lo pintado de memoria se sustituye por lo que guardó el servicio. */
    private suspend fun refreshFromService(reportId: String) {
        if (outbox.operationsOfOnce(reportId).isNotEmpty()) return
        val serverId = reports.reportOnce(reportId)?.serverId ?: return
        try {
            reports.replaceDetail(api.report(serverId).toEntities(localId = reportId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: ApiException) {
            // No es grave: la siguiente sincronización lo trae.
        } catch (_: SerializationException) {
        }
    }

    private fun serverId(report: DailyReportEntity): String = report.serverId ?: throw ApiException.Unanswered(null, null)

    private suspend fun editable(reportId: String): DailyReportEntity {
        val report = reports.reportOnce(reportId) ?: throw LocalRuleException(LocalRuleException.Rule.NOT_EDITABLE)
        val submitting = outbox.operationsOfOnce(reportId).any { it.kind == OperationKind.SUBMIT }
        if (report.status != STATUS_DRAFT || submitting) throw LocalRuleException(LocalRuleException.Rule.NOT_EDITABLE)
        return report
    }

    private suspend fun enqueue(reportId: String, kind: String, payload: String): Long = outbox.insert(
        PendingOperationEntity(
            reportId = reportId, kind = kind, payload = payload,
            // La clave nace con la operación y no cambia: es lo que hace seguro repetirla.
            idempotencyKey = "mto-mobile-${UUID.randomUUID()}", createdAt = clock.millis(),
        ),
    )

    companion object {
        const val STATUS_DRAFT = "DRAFT"
        const val STATUS_SUBMITTED = "SUBMITTED"
        const val STATUS_APPROVED = "APPROVED"
        private val STATE_CHANGES = setOf(OperationKind.SUBMIT, OperationKind.APPROVE, OperationKind.REJECT)
        const val MAX_VEHICLES = 20
        private val DEFAULT_HOURS = BigDecimal("8")
        private val MERGE_PATCH = "application/merge-patch+json".toMediaType()
    }
}
