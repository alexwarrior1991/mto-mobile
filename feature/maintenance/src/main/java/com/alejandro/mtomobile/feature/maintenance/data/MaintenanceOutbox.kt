package com.alejandro.mtomobile.feature.maintenance.data

import androidx.room.withTransaction
import com.alejandro.mtomobile.core.database.MaintenanceOperationEntity
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.alejandro.mtomobile.core.database.PendingOperationEntity
import com.alejandro.mtomobile.core.network.ApiException
import com.alejandro.mtomobile.core.network.Decimal
import com.alejandro.mtomobile.feature.maintenance.remote.CompleteTaskBody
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
import javax.inject.Inject
import javax.inject.Singleton

object MaintenanceOperationKind {
    const val START_TASK = "START_TASK"
    const val COMPLETE_TASK = "COMPLETE_TASK"
    const val CHECK_ITEM = "CHECK_ITEM"
}

/** Lo que se contesta a un punto del checklist: su medida, su resultado y sus notas. Lo vacío, se vacía. */
@Serializable
data class CheckItemAnswer(val measuredValue: Decimal? = null, val itemResult: String? = null, val notes: String? = null)

/** Lo que el dispositivo sabe que el servicio va a rechazar, dicho antes de guardar nada. */
class MaintenanceRuleException(val rule: Rule) : Exception(rule.name) {
    enum class Rule { SHIFT_NOT_IN_PROGRESS, TASK_NOT_OPEN, TASK_NOT_PENDING, CHECKLIST_INCOMPLETE, SYNCING }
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
) {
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
    suspend fun completeTask(taskId: String, notes: String?, defectsFound: String?, workComplete: Boolean, defects: List<InlineDefectBody>) = database.withTransaction {
        val stored = dao.taskOnce(taskId) ?: throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_OPEN)
        val task = stored.task
        if (task.status != PENDING && task.status != IN_PROGRESS) throw MaintenanceRuleException(MaintenanceRuleException.Rule.TASK_NOT_OPEN)
        requireShiftInProgress(task.shiftId)
        // Lo que exige medida lleva su resultado: sin él, el servicio responde 400.
        if (stored.items.any { it.requiresMeasure && it.itemResult == null }) throw MaintenanceRuleException(MaintenanceRuleException.Rule.CHECKLIST_INCOMPLETE)
        val body = CompleteTaskBody(
            shiftId = task.shiftId, notes = notes.clean(), defectsFound = defectsFound.clean(),
            workComplete = workComplete.takeIf { !it }, inlineDefects = defects.takeIf { it.isNotEmpty() },
        )
        dao.markCompleted(taskId, clock.millis(), body.notes, body.defectsFound)
        enqueue(task.shiftId, task.orderId, taskId, MaintenanceOperationKind.COMPLETE_TASK, json.encodeToString(body))
    }

    /** Descarta una operación rechazada: la tarea se vuelve a leer del servicio en cuanto se pueda. */
    suspend fun discard(operationId: Long) = database.withTransaction {
        if (operationId == inFlight) throw MaintenanceRuleException(MaintenanceRuleException.Rule.SYNCING)
        outbox.delete(operationId)
    }

    suspend fun retry(operationId: Long) = outbox.markPending(operationId)

    // ---- mandarlo al servicio

    suspend fun push(): MaintenancePush = pushing.withLock {
        val touched = linkedSetOf<Triple<String, String, String>>()
        for (candidate in outbox.pending()) {
            val operation = database.withTransaction { outbox.operation(candidate.id)?.takeIf { it.state == PendingOperationEntity.STATE_PENDING }?.also { inFlight = it.id } } ?: continue
            try {
                send(operation)
                outbox.delete(operation.id)
                touched += Triple(operation.shiftId, operation.orderId, operation.taskId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                when {
                    e is ApiException.SessionExpired -> return@withLock MaintenancePush.SIGNED_OUT
                    e is ApiException.Unreachable || e is ApiException.Unanswered || e is ApiException.Unavailable || e is ApiException.TooManyRequests ->
                        return@withLock MaintenancePush.OFFLINE
                    alreadyDone(operation, e) -> {
                        outbox.delete(operation.id)
                        touched += Triple(operation.shiftId, operation.orderId, operation.taskId)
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
        touched.forEach { (shiftId, orderId, taskId) -> refreshTask(shiftId, orderId, taskId) }
        MaintenancePush.DONE
    }

    private suspend fun send(operation: MaintenanceOperationEntity) {
        when (operation.kind) {
            MaintenanceOperationKind.START_TASK -> api.startTask(operation.orderId, operation.taskId, json.decodeFromString(operation.payload))
            MaintenanceOperationKind.COMPLETE_TASK -> api.completeTask(operation.orderId, operation.taskId, json.decodeFromString(operation.payload))
            MaintenanceOperationKind.CHECK_ITEM -> {
                val answer = json.decodeFromString<CheckItemAnswer>(operation.payload)
                // Merge-patch: lo que se vació viaja a `null`, que es como se vacía. El número, como literal, cifra a cifra.
                val patch = buildJsonObject {
                    put("measuredValue", answer.measuredValue?.let { literal(it) } ?: JsonNull)
                    put("itemResult", answer.itemResult?.let(::JsonPrimitive) ?: JsonNull)
                    put("notes", answer.notes?.let(::JsonPrimitive) ?: JsonNull)
                }
                api.patchCheckItem(operation.orderId, operation.taskId, operation.itemId.orEmpty(), patch.toString().toRequestBody(MERGE_PATCH))
            }
            // Una operación de una versión posterior de la aplicación: no se sabe mandar, y no se inventa.
            else -> throw ApiException.Unanswered(null, null)
        }
    }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private fun literal(value: BigDecimal) = JsonUnquotedLiteral(value.toPlainString())

    /** El 409 de un reintento cuya primera respuesta se perdió: la tarea ya está como se pidió. */
    private suspend fun alreadyDone(operation: MaintenanceOperationEntity, e: ApiException): Boolean {
        if (e !is ApiException.Conflict || operation.kind == MaintenanceOperationKind.CHECK_ITEM) return false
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

    private fun String?.clean() = this?.trim()?.takeIf(String::isNotEmpty)

    companion object {
        const val PENDING = "PENDING"
        const val IN_PROGRESS = "IN_PROGRESS"
        const val COMPLETED = "COMPLETED"
        private val MERGE_PATCH = "application/merge-patch+json".toMediaType()
    }
}
