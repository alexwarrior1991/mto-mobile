package com.alejandro.mtomobile.feature.maintenance.data

import androidx.room.withTransaction
import com.alejandro.mtomobile.core.database.MaintenanceOperationEntity
import com.alejandro.mtomobile.core.database.MaintenanceRecordEntity
import com.alejandro.mtomobile.core.database.MaintenanceTaskEntity
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.alejandro.mtomobile.core.database.PendingOperationEntity
import com.alejandro.mtomobile.core.database.TaskCompletion
import com.alejandro.mtomobile.core.database.TaskDefect
import com.alejandro.mtomobile.core.database.TaskEventChannel
import com.alejandro.mtomobile.core.database.TaskEventDraft
import com.alejandro.mtomobile.core.database.TaskEventOutcomes
import com.alejandro.mtomobile.core.network.ApiException
import com.alejandro.mtomobile.core.network.Decimal
import com.alejandro.mtomobile.feature.maintenance.remote.CloseShiftBody
import com.alejandro.mtomobile.feature.maintenance.remote.CompleteTaskBody
import com.alejandro.mtomobile.feature.maintenance.remote.DefectBody
import com.alejandro.mtomobile.feature.maintenance.remote.InspectionBody
import com.alejandro.mtomobile.feature.maintenance.remote.ParkingBody
import com.alejandro.mtomobile.feature.maintenance.remote.StartShiftBody
import com.alejandro.mtomobile.feature.maintenance.remote.TaskMaterialBody
import com.alejandro.mtomobile.feature.maintenance.remote.InlineDefectBody
import com.alejandro.mtomobile.feature.maintenance.remote.MaintenanceApi
import com.alejandro.mtomobile.feature.maintenance.remote.StartTaskBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

object MaintenanceOperationKind {
    const val START_TASK = "START_TASK"
    const val COMPLETE_TASK = "COMPLETE_TASK"
    const val CHECK_ITEM = "CHECK_ITEM"
    const val START_SHIFT = "START_SHIFT"
    const val CLOSE_SHIFT = "CLOSE_SHIFT"
    const val CREATE_DEFECT = "CREATE_DEFECT"
    const val CREATE_INSPECTION = "CREATE_INSPECTION"
}

object MaintenanceRecordKind {
    const val DEFECT = "DEFECT"
    const val INSPECTION = "INSPECTION"
}

/**
 * Una inspección hecha en el dispositivo, entera: su cabecera y lo contestado de su checklist, por el código de
 * cada punto. Sale en una operación: el alta y, detrás, cada punto. [serverId] se apunta en cuanto el servicio la
 * crea, para que un reintento a medias siga por los puntos y no la cree otra vez.
 */
@Serializable
data class InspectionDraft(val body: InspectionBody, val answers: Map<String, CheckItemAnswer> = emptyMap(), val serverId: String? = null, val serverCode: String? = null)

/** Lo que se contesta a un punto del checklist: su medida, su resultado y sus notas. Lo vacío, se vacía. */
@Serializable
data class CheckItemAnswer(val measuredValue: Decimal? = null, val itemResult: String? = null, val notes: String? = null)

/** Lo que el dispositivo sabe que el servicio va a rechazar, dicho antes de guardar nada. */
class MaintenanceRuleException(val rule: Rule) : Exception(rule.name) {
    enum class Rule {
        SHIFT_NOT_IN_PROGRESS, TASK_NOT_OPEN, TASK_NOT_PENDING, CHECKLIST_INCOMPLETE, SYNCING,
        SHIFT_NOT_PLANNED, SHIFT_WITHOUT_CREW, NO_ASSET, SHIFT_NOT_WORKED, INSPECTION_OK_WITH_DEFECTS,
    }
}

enum class MaintenancePush { DONE, OFFLINE, SIGNED_OUT }

/**
 * Lo que se hace sobre una tarea, **primero en el dispositivo y después en el servicio**: iniciarla,
 * contestar su checklist y completarla. Como la cola de producción: cada acción cambia lo que se ve y apunta
 * una operación, en una transacción; sale en orden, una pasada a la vez; sin respuesta se queda y se
 * reintenta; y un no del servicio queda a la vista con su motivo.
 *
 * Lo propio de mantenimiento: **ni iniciar ni completar son idempotentes en mto-maintenance**, y no llevan
 * clave. Si la respuesta se pierde, el reintento es un 409 `TRN-001`, y se reconcilia leyendo la tarea: si
 * está como se pidió (iniciada o ya completada; completada), era la respuesta perdida, no un rechazo. Es lo
 * que hace `mto-field` con las mismas dos llamadas.
 */
@Singleton
class MaintenanceOutbox @Inject constructor(
    private val database: MtoDatabase,
    private val api: MaintenanceApi,
    private val clock: Clock,
    /** El canal en vivo del corte: mientras el dispositivo está dentro, las tareas van por él. */
    private val channel: TaskEventChannel,
    private val pushRequester: MaintenancePushRequester,
) : TaskEventOutcomes {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val dao get() = database.maintenanceDao()
    private val outbox get() = database.maintenanceOutboxDao()
    private val pushing = Mutex()

    /** La operación que viaja ahora mismo: se fija y se lee dentro de una transacción de escritura, y nadie la cambia. */
    @Volatile
    private var inFlight: Long? = null

    // ---- lo que hace la persona

    suspend fun startTask(taskId: String) = database.withTransaction {
        val task = dao.taskOnce(taskId)?.task ?: throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_PENDING)
        if (task.status != PENDING) throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_PENDING)
        requireShiftInProgress(task.shiftId)
        dao.markStarted(taskId, IN_PROGRESS, clock.millis())
        enqueue(task.shiftId, task.orderId, taskId, MaintenanceOperationKind.START_TASK, json.encodeToString(StartTaskBody(task.shiftId)))
    }

    /** Contesta un punto del checklist. Varias ediciones del mismo punto antes de salir son una operación: viaja la última. */
    suspend fun answerCheckItem(taskId: String, itemId: String, answer: CheckItemAnswer) = database.withTransaction {
        val stored = dao.taskOnce(taskId) ?: throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_OPEN)
        // Con la tarea terminada su checklist está congelado.
        if (stored.task.status != PENDING && stored.task.status != IN_PROGRESS) throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_OPEN)
        val item = stored.items.firstOrNull { it.id == itemId } ?: return@withTransaction
        val measured = answer.measuredValue
        val outOfRange = measured != null && ((item.minValue != null && measured < item.minValue!!) || (item.maxValue != null && measured > item.maxValue!!))
        dao.updateItem(item.copy(measuredValue = measured, itemResult = answer.itemResult, notes = answer.notes, outOfRange = outOfRange))
        val payload = json.encodeToString(answer)
        val previous = outbox.ofTaskOnce(taskId).firstOrNull {
            it.kind == MaintenanceOperationKind.CHECK_ITEM && it.itemId == itemId && it.state == PendingOperationEntity.STATE_PENDING && it.id != inFlight
        }
        if (previous != null) {
            outbox.update(previous.copy(payload = payload))
        } else {
            enqueue(stored.task.shiftId, stored.task.orderId, taskId, MaintenanceOperationKind.CHECK_ITEM, payload, itemId)
        }
    }

    /** Completa la tarea. El servicio también completa una que nadie inició, así que no hace falta iniciarla antes. */
    suspend fun completeTask(
        taskId: String, notes: String?, defectsFound: String?, workComplete: Boolean, defects: List<InlineDefectBody>, materials: List<TaskMaterialBody> = emptyList(),
    ) = database.withTransaction {
        val stored = dao.taskOnce(taskId) ?: throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_OPEN)
        val task = stored.task
        if (task.status != PENDING && task.status != IN_PROGRESS) throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_OPEN)
        requireShiftInProgress(task.shiftId)
        // Lo que exige medida lleva su resultado: sin él, el servicio responde 400.
        if (stored.items.any { it.requiresMeasure && it.itemResult == null }) throw MaintenanceRuleException(MaintenanceRuleException.Rule.CHECKLIST_INCOMPLETE)
        val body = CompleteTaskBody(
            shiftId = task.shiftId, notes = notes.clean(), defectsFound = defectsFound.clean(),
            workComplete = workComplete.takeIf { !it }, inlineDefects = defects.takeIf { it.isNotEmpty() }, materials = materials.takeIf { it.isNotEmpty() },
        )
        dao.markCompleted(taskId, clock.millis(), body.notes, body.defectsFound)
        enqueue(task.shiftId, task.orderId, taskId, MaintenanceOperationKind.COMPLETE_TASK, json.encodeToString(body))
    }

    /** Inicia el turno, con la hora del dispositivo. Sin su jefe y dos linemen el servicio no lo inicia. */
    suspend fun startShift(shiftId: String) = database.withTransaction {
        val shift = dao.shiftOnce(shiftId)?.takeIf { it.status == PLANNED } ?: throw MaintenanceRuleException(MaintenanceRuleException.Rule.SHIFT_NOT_PLANNED)
        if (shift.leader == null || shift.linemen.size < MIN_LINEMEN) throw MaintenanceRuleException(MaintenanceRuleException.Rule.SHIFT_WITHOUT_CREW)
        val now = clock.instant()
        dao.markShiftStarted(shiftId, now.toEpochMilli())
        enqueue(shiftId, "", "", MaintenanceOperationKind.START_SHIFT, json.encodeToString(StartShiftBody(now.toString())))
    }

    /** Cierra el turno: sus tareas abiertas vuelven a su orden. [parkings], dónde queda cada vehículo (por su id), dicho con palabras. */
    suspend fun closeShift(shiftId: String, observations: String?, parkings: Map<String, String>) = database.withTransaction {
        requireShiftInProgress(shiftId)
        val now = clock.instant()
        val body = CloseShiftBody(
            actualEnd = now.toString(), observations = observations.clean(),
            parkings = parkings.mapNotNull { (vehicleId, text) -> text.clean()?.let { ParkingBody(vehicleId, it) } }.takeIf { it.isNotEmpty() },
        )
        dao.markShiftClosed(shiftId, now.toEpochMilli(), body.observations)
        enqueue(shiftId, "", "", MaintenanceOperationKind.CLOSE_SHIFT, json.encodeToString(body))
    }

    /** Un defecto visto sobre el activo de una tarea, fuera de completarla. */
    suspend fun createDefect(taskId: String, severity: String, description: String) = database.withTransaction {
        val task = dao.taskOnce(taskId)?.task
        val assetId = task?.assetId ?: throw MaintenanceRuleException(MaintenanceRuleException.Rule.NO_ASSET)
        val now = clock.instant()
        val recordId = UUID.randomUUID().toString()
        dao.insertRecord(MaintenanceRecordEntity(recordId, task.shiftId, MaintenanceRecordKind.DEFECT, task.assetLabel(), severity, description.trim(), now.toEpochMilli()))
        enqueue(task.shiftId, task.orderId, taskId, MaintenanceOperationKind.CREATE_DEFECT, json.encodeToString(DefectBody(assetId, severity, description.trim(), now.toString())), recordId)
    }

    /**
     * Una inspección del activo de una tarea, registrada en su turno, con lo contestado de su checklist ([answers],
     * por el código de cada punto de la plantilla). El servicio no admite una correcta con puntos en defecto.
     */
    suspend fun createInspection(
        taskId: String, result: String, description: String?, detectedDefects: String?, recommendedActions: String?, answers: Map<String, CheckItemAnswer>,
    ) = database.withTransaction {
        val task = dao.taskOnce(taskId)?.task
        val assetId = task?.assetId ?: throw MaintenanceRuleException(MaintenanceRuleException.Rule.NO_ASSET)
        // Una inspección se registra en un turno trabajado: en curso o ya cerrado.
        if (dao.shiftOnce(task.shiftId)?.status !in setOf(IN_PROGRESS, CLOSED)) throw MaintenanceRuleException(MaintenanceRuleException.Rule.SHIFT_NOT_WORKED)
        if (result == RESULT_OK && answers.values.any { it.itemResult == RESULT_DEFECT }) throw MaintenanceRuleException(MaintenanceRuleException.Rule.INSPECTION_OK_WITH_DEFECTS)
        val now = clock.instant()
        val recordId = UUID.randomUUID().toString()
        val body = InspectionBody(
            assetId = assetId, inspectionDate = now.atZone(ZoneId.systemDefault()).toLocalDate().toString(), result = result, description = description.clean(),
            detectedDefects = detectedDefects.clean(), recommendedActions = recommendedActions.clean(), shiftId = task.shiftId,
        )
        dao.insertRecord(MaintenanceRecordEntity(recordId, task.shiftId, MaintenanceRecordKind.INSPECTION, task.assetLabel(), result, body.description, now.toEpochMilli()))
        enqueue(task.shiftId, task.orderId, taskId, MaintenanceOperationKind.CREATE_INSPECTION, json.encodeToString(InspectionDraft(body, answers)), recordId)
    }

    /** Descarta una operación rechazada: lo suyo se vuelve a leer del servicio en cuanto se pueda. Un alta descartada se lleva su registro. */
    suspend fun discard(operationId: Long) = database.withTransaction {
        if (operationId == inFlight) throw MaintenanceRuleException(MaintenanceRuleException.Rule.SYNCING)
        val operation = outbox.operation(operationId) ?: return@withTransaction
        if (operation.kind == MaintenanceOperationKind.CREATE_DEFECT || operation.kind == MaintenanceOperationKind.CREATE_INSPECTION) {
            operation.itemId?.let { dao.deleteRecord(it) }
        }
        outbox.delete(operationId)
    }

    suspend fun retry(operationId: Long) = outbox.markPending(operationId)

    // ---- mandarlo al servicio

    suspend fun push(): MaintenancePush = pushing.withLock {
        val touched = linkedSetOf<Triple<String, String, String>>()
        // Las tareas de las que algo se quedó el canal en esta pasada: no se releen hasta que él diga cómo fue.
        val inChannel = hashSetOf<String>()
        for (candidate in outbox.pending()) {
            val operation = database.withTransaction { outbox.operation(candidate.id)?.takeIf { it.state == PendingOperationEntity.STATE_PENDING }?.also { inFlight = it.id } } ?: continue
            try {
                val viaChannel = send(operation)
                outbox.delete(operation.id)
                // Lo que se quedó el canal aún no está en mto-maintenance: lo pintado de memoria sigue hasta que el canal diga cómo fue.
                if (viaChannel) inChannel += operation.taskId
                if (operation.kind in TASK_KINDS && !viaChannel) touched += Triple(operation.shiftId, operation.orderId, operation.taskId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                when {
                    e is ApiException.SessionExpired -> return@withLock MaintenancePush.SIGNED_OUT
                    e is ApiException.Unreachable || e is ApiException.Unanswered || e is ApiException.Unavailable || e is ApiException.TooManyRequests -> {
                        // Salió y no se sabe si se hizo: un alta se busca antes de repetirla.
                        if (e is ApiException.Unanswered || e is ApiException.Unavailable) outbox.markInDoubt(operation.id)
                        return@withLock MaintenancePush.OFFLINE
                    }
                    alreadyDone(operation, e) -> {
                        outbox.delete(operation.id)
                        if (operation.kind in TASK_KINDS) touched += Triple(operation.shiftId, operation.orderId, operation.taskId)
                    }
                    else -> {
                        val problem = (e as? ApiException.Http)?.problem
                        outbox.markRejected(operation.id, problem?.code, problem?.detail)
                    }
                }
            } catch (e: SerializationException) {
                return@withLock MaintenancePush.OFFLINE
            } finally {
                inFlight = null
            }
        }
        touched.filter { it.third !in inChannel }.forEach { (shiftId, orderId, taskId) -> refreshTask(shiftId, orderId, taskId) }
        MaintenancePush.DONE
    }

    /** Manda una operación. Devuelve si se la quedó el canal en vivo del corte en vez de ir a la API. */
    private suspend fun send(operation: MaintenanceOperationEntity): Boolean {
        when (operation.kind) {
            MaintenanceOperationKind.START_TASK -> {
                if (channel.offer(draft(operation, null))) return true
                api.startTask(operation.orderId, operation.taskId, json.decodeFromString(operation.payload))
            }
            MaintenanceOperationKind.COMPLETE_TASK -> {
                val body = json.decodeFromString<CompleteTaskBody>(operation.payload)
                // El canal no lleva ni el material ni el texto de defectos: una tarea que los trae va por la API, entera.
                val fits = body.materials.isNullOrEmpty() && body.defectsFound == null
                val completion = TaskCompletion(body.notes, body.workComplete ?: true, body.inlineDefects.orEmpty().map { TaskDefect(it.severity, it.description) })
                if (fits && channel.offer(draft(operation, completion))) return true
                api.completeTask(operation.orderId, operation.taskId, body)
            }
            MaintenanceOperationKind.CHECK_ITEM -> {
                val answer = json.decodeFromString<CheckItemAnswer>(operation.payload)
                api.patchCheckItem(operation.orderId, operation.taskId, operation.itemId.orEmpty(), patchOf(answer))
            }
            // El turno, tal como lo deja el servicio; sus tareas las trae la siguiente sincronización.
            MaintenanceOperationKind.START_SHIFT -> dao.saveShift(api.startShift(operation.shiftId, json.decodeFromString(operation.payload)).toEntity())
            MaintenanceOperationKind.CLOSE_SHIFT -> dao.saveShift(api.closeShift(operation.shiftId, json.decodeFromString(operation.payload)).toEntity())
            MaintenanceOperationKind.CREATE_DEFECT -> sendDefect(operation)
            MaintenanceOperationKind.CREATE_INSPECTION -> sendInspection(operation)
            // Una operación de una versión posterior de la aplicación: no se sabe mandar, y no se inventa.
            else -> throw ApiException.Unanswered(null, null)
        }
        return false
    }

    private fun draft(operation: MaintenanceOperationEntity, completion: TaskCompletion?) = TaskEventDraft(
        operationId = operation.id, shiftId = operation.shiftId, orderId = operation.orderId, taskId = operation.taskId, occurredAt = operation.createdAt,
        origin = operation.kind + ORIGIN_SEPARATOR + operation.payload, completion = completion,
    )

    // ---- lo que dice el canal en vivo de una tarea que se quedó

    /** `mto-field` la pasó a mantenimiento: con la cola de la tarea vacía, se pinta lo que guardó el servicio. */
    override suspend fun applied(shiftId: String, orderId: String, taskId: String) = refreshTask(shiftId, orderId, taskId)

    /**
     * Una tarea que el canal devuelve. Con motivo, el servicio dijo que no: queda rechazada a la vista, con su código,
     * para descartarla o reintentarla, como cualquier otra. Sin motivo, el canal se acabó sin llevarla: sale por la API.
     */
    override suspend fun returned(shiftId: String, orderId: String, taskId: String, origin: String, reason: String?) {
        val kind = origin.substringBefore(ORIGIN_SEPARATOR)
        if (kind != MaintenanceOperationKind.START_TASK && kind != MaintenanceOperationKind.COMPLETE_TASK) return
        outbox.insert(
            MaintenanceOperationEntity(
                shiftId = shiftId, orderId = orderId, taskId = taskId, kind = kind, payload = origin.substringAfter(ORIGIN_SEPARATOR), createdAt = clock.millis(),
                state = if (reason == null) PendingOperationEntity.STATE_PENDING else PendingOperationEntity.STATE_REJECTED,
                // `TRN-001: Task 3 is CANCELLED`: el código de mantenimiento y lo que dice.
                errorCode = reason?.substringBefore(": ")?.takeIf { it.length <= 40 }, errorMessage = reason?.substringAfter(": "),
            ),
        )
        if (reason == null) pushRequester.requestPush()
    }

    /** El parche de un punto: lo que se vació viaja a `null`, que es como se vacía. El número, como literal, cifra a cifra. */
    private fun patchOf(answer: CheckItemAnswer) = buildJsonObject {
        put("measuredValue", answer.measuredValue?.let { literal(it) } ?: JsonNull)
        put("itemResult", answer.itemResult?.let(::JsonPrimitive) ?: JsonNull)
        put("notes", answer.notes?.let(::JsonPrimitive) ?: JsonNull)
    }.toString().toRequestBody(MERGE_PATCH)

    /**
     * El alta de un defecto no lleva clave. Si un intento anterior se quedó sin respuesta, antes de repetirla se busca
     * el defecto de ese activo detectado en ese instante (la hora la puso el dispositivo) con esa descripción: si
     * está, era la respuesta perdida.
     */
    private suspend fun sendDefect(operation: MaintenanceOperationEntity) {
        val body = json.decodeFromString<DefectBody>(operation.payload)
        val known = dao.recordServerIds().toSet()
        val at = Instant.parse(body.detectedAt)
        val created = operation.takeIf { it.inDoubt }?.let {
            api.defects(body.assetId, at.minusSeconds(1).toString(), at.plusSeconds(1).toString()).content.firstOrNull { found ->
                found.id !in known && found.description == body.description && found.detectedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }?.toEpochMilli() == at.toEpochMilli()
            }
        } ?: api.createDefect(body)
        operation.itemId?.let { dao.bindRecord(it, created.id, created.code) }
    }

    /**
     * El alta de una inspección y, detrás, cada punto contestado, por su código: los puntos son los que el servicio
     * copió de la plantilla activa, y uno que ya no esté en ella se queda sin contestar. Contestar un punto se puede
     * repetir; el alta no, así que su id se apunta en la operación en cuanto se tiene, y una que se quedó sin
     * respuesta se busca antes (ese activo, ese día, ese turno, ese resultado y esa descripción).
     */
    private suspend fun sendInspection(operation: MaintenanceOperationEntity) {
        var draft = json.decodeFromString<InspectionDraft>(operation.payload)
        val body = draft.body
        val inspection = when {
            draft.serverId != null -> null
            operation.inDoubt -> {
                val known = dao.recordServerIds().toSet()
                api.inspections(body.assetId, body.inspectionDate, body.inspectionDate).content.firstOrNull {
                    it.id !in known && it.shiftId == body.shiftId && it.result == body.result && it.description == body.description
                } ?: api.createInspection(body)
            }
            else -> api.createInspection(body)
        }
        if (inspection != null) {
            draft = draft.copy(serverId = inspection.id, serverCode = inspection.code)
            database.withTransaction {
                outbox.update(operation.copy(payload = json.encodeToString(draft)))
                operation.itemId?.let { dao.bindRecord(it, inspection.id, inspection.code) }
            }
        }
        val serverId = draft.serverId ?: return
        if (draft.answers.isEmpty()) return
        // Sus puntos, si no se acaban de recibir (un reintento a medias): se leen por su activo y su día.
        val items = inspection?.items
            ?: api.inspections(body.assetId, body.inspectionDate, body.inspectionDate).content.firstOrNull { it.id == serverId }?.items.orEmpty()
        val byCode = items.associateBy { it.code }
        draft.answers.forEach { (code, answer) -> byCode[code]?.let { api.patchInspectionItem(serverId, it.id, patchOf(answer)) } }
    }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private fun literal(value: BigDecimal) = JsonUnquotedLiteral(value.toPlainString())

    /** El 409 de un reintento cuya primera respuesta se perdió: la tarea ya está como se pidió. */
    private suspend fun alreadyDone(operation: MaintenanceOperationEntity, e: ApiException): Boolean {
        if (e !is ApiException.Conflict) return false
        if (operation.kind == MaintenanceOperationKind.START_SHIFT || operation.kind == MaintenanceOperationKind.CLOSE_SHIFT) {
            val shift = try {
                api.shift(operation.shiftId)
            } catch (_: ApiException) {
                return false
            }
            // Iniciado (o ya cerrado, que es que también se inició); cerrado.
            val done = if (operation.kind == MaintenanceOperationKind.START_SHIFT) shift.status == IN_PROGRESS || shift.status == CLOSED else shift.status == CLOSED
            if (done) dao.saveShift(shift.toEntity())
            return done
        }
        if (operation.kind != MaintenanceOperationKind.START_TASK && operation.kind != MaintenanceOperationKind.COMPLETE_TASK) return false
        val status = try {
            api.task(operation.orderId, operation.taskId).status
        } catch (_: ApiException) {
            return false
        }
        return when (operation.kind) {
            // Iniciada, o ya completada (por este mismo dispositivo un momento después, o por otro del equipo).
            MaintenanceOperationKind.START_TASK -> status == IN_PROGRESS || status == COMPLETED
            else -> status == COMPLETED
        }
    }

    /** Con la cola de una tarea vacía, lo pintado de memoria se sustituye por lo que guardó el servicio. */
    private suspend fun refreshTask(shiftId: String, orderId: String, taskId: String) {
        if (outbox.ofTaskOnce(taskId).isNotEmpty()) return
        try {
            dao.replaceTask(api.task(orderId, taskId).toEntities(shiftId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: ApiException) {
        } catch (_: SerializationException) {
        }
    }

    private suspend fun requireShiftInProgress(shiftId: String) {
        if (dao.shiftOnce(shiftId)?.status != IN_PROGRESS) throw MaintenanceRuleException(MaintenanceRuleException.Rule.SHIFT_NOT_IN_PROGRESS)
    }

    private suspend fun enqueue(shiftId: String, orderId: String, taskId: String, kind: String, payload: String, itemId: String? = null) = outbox.insert(
        MaintenanceOperationEntity(shiftId = shiftId, orderId = orderId, taskId = taskId, kind = kind, itemId = itemId, payload = payload, createdAt = clock.millis()),
    )

    private fun MaintenanceTaskEntity.assetLabel() = assetName?.takeIf(String::isNotBlank) ?: assetCode ?: "#${id.take(8)}"

    private fun String?.clean() = this?.trim()?.takeIf(String::isNotEmpty)

    companion object {
        const val PLANNED = "PLANNED"
        const val PENDING = "PENDING"
        const val IN_PROGRESS = "IN_PROGRESS"
        const val COMPLETED = "COMPLETED"
        const val CLOSED = "CLOSED"
        const val RESULT_OK = "OK"
        const val RESULT_DEFECT = "DEFECT"
        /** La regla de dotación de mto-resources: un turno no se inicia sin su jefe y dos linemen. */
        const val MIN_LINEMEN = 2
        private const val ORIGIN_SEPARATOR = "\n"
        private val TASK_KINDS = setOf(MaintenanceOperationKind.START_TASK, MaintenanceOperationKind.COMPLETE_TASK, MaintenanceOperationKind.CHECK_ITEM)
        private val MERGE_PATCH = "application/merge-patch+json".toMediaType()
    }
}
