package com.alejandro.mtomobile.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * El corte en vivo (mto-field) en el dispositivo: quién es este dispositivo, en qué corte está, las órdenes que
 * ha recibido y lo que ha contestado. Todo se guarda antes de mandarse, para que un corte de cobertura no pierda
 * un acuse.
 */

/** Este dispositivo ante mto-field: su id (una fila, la 1) y la secuencia de su próximo evento, que nunca retrocede. */
@Entity(tableName = "field_device")
data class FieldDeviceEntity(@PrimaryKey val id: Int = 1, val deviceId: String, val nextSequence: Long)

/** El corte de un turno en el que está el dispositivo. Como mucho uno [active]. */
@Entity(tableName = "field_session")
data class FieldSessionEntity(
    @PrimaryKey val shiftId: String,
    val shiftCode: String,
    val active: Boolean,
    val possessionId: String? = null,
    /** Cuándo acaba el corte, en milisegundos del reloj del servidor. */
    val endsAt: Long? = null,
    /** Reloj del servidor menos el del dispositivo, para la cuenta atrás. */
    val clockOffset: Long = 0,
    /** La última orden aplicada: con ella se reanuda la bajada sin perder ninguna. */
    val lastCommandSequence: Long = 0,
    /** El equipo dijo que está fuera de la vía. */
    val clearOfTrack: Boolean = false,
    /** El vehículo del turno en el que va el dispositivo (id de mto-resources): con él, su kp es la posición del vehículo. */
    val vehicleId: String? = null,
    /** La vía en la que está (id de mto-configuration). Sin ella, la única del turno. */
    val trackId: Long? = null,
    /** El servicio dijo que ese vehículo no es de este turno: se dice una vez, y se elige otro. */
    @ColumnInfo(defaultValue = "0") val vehicleRefused: Boolean = false,
)

/**
 * Una orden que el supervisor da desde este dispositivo: un mensaje, un cambio de ventana o el desalojo. Su
 * clave es su clave de idempotencia: nace con la orden y viaja en cada intento, así que repetirla no la duplica.
 */
@Entity(tableName = "field_outgoing", indices = [Index("shiftId")])
data class FieldOutgoingEntity(
    @PrimaryKey val key: String,
    val shiftId: String,
    val possessionId: String,
    /** `EVACUATE`, `MESSAGE`, `WINDOW`. */
    val kind: String,
    val text: String?,
    /** En un desalojo, para cuándo hay que estar fuera; en un cambio de ventana, el nuevo final. */
    val deadline: Long?,
    val createdAt: Long,
    /** `PENDING` (aún no ha llegado al servicio), `APPLIED` (emitida), `REJECTED`. */
    val state: String = "PENDING",
    val reason: String? = null,
)

/** Una orden recibida: un desalojo, un mensaje del supervisor o un cambio de ventana. */
@Entity(tableName = "field_command", indices = [Index("shiftId")])
data class FieldCommandEntity(
    @PrimaryKey val commandId: String,
    val shiftId: String,
    val sequence: Long,
    /** `EVACUATE`, `MESSAGE`, `WINDOW`. */
    val kind: String,
    val text: String?,
    val author: String?,
    val issuedAt: Long?,
    /** En un desalojo, para cuándo hay que estar fuera; en un cambio de ventana, el nuevo final. */
    val deadline: Long?,
    val requiresAck: Boolean,
    /** Lo que contestó este dispositivo: `true` acusada, `false` «no puedo». Sin contestar, nada. */
    val accepted: Boolean? = null,
)

/** Lo que el dispositivo dice a mto-field: un acuse, un «fuera de vía» o una tarea iniciada o completada. Su clave es su secuencia. */
@Entity(tableName = "field_event", indices = [Index("shiftId"), Index("operationId", unique = true)])
data class FieldEventEntity(
    @PrimaryKey val sequence: Long,
    val shiftId: String,
    /** `ACK`, `CLEAR_OF_TRACK`, `TASK_STARTED`, `TASK_COMPLETED`. */
    val kind: String,
    val commandId: String? = null,
    val accepted: Boolean? = null,
    val reason: String? = null,
    val earthingRemoved: Boolean? = null,
    val occurredAt: Long,
    /** `PENDING` (el servicio aún no lo tiene), `APPLIED`, `REJECTED`, `RETURNED` (una tarea devuelta a la cola de mantenimiento). */
    val state: String = "PENDING",
    val resultReason: String? = null,
    /** De una tarea: su orden, ella, lo que se anotó al completarla (JSON) y la operación de mantenimiento de la que salió. */
    val orderId: String? = null,
    val taskId: String? = null,
    val detail: String? = null,
    val origin: String? = null,
    /** La operación de mantenimiento: una sola vez en el canal, aunque se ofrezca dos. */
    val operationId: Long? = null,
)

@Dao
abstract class FieldDao {

    @Query("SELECT * FROM field_device WHERE id = 1")
    abstract suspend fun device(): FieldDeviceEntity?

    @Upsert abstract suspend fun saveDevice(device: FieldDeviceEntity)

    /** La secuencia del próximo evento: se toma y se avanza en la misma transacción. */
    @Transaction
    open suspend fun takeSequence(newDeviceId: () -> String): Long {
        val device = device() ?: FieldDeviceEntity(deviceId = newDeviceId(), nextSequence = 1)
        saveDevice(device.copy(nextSequence = device.nextSequence + 1))
        return device.nextSequence
    }

    /** El servicio dice hasta dónde tiene: la secuencia propia nunca queda por debajo (una reinstalación la habría reiniciado). */
    @Query("UPDATE field_device SET nextSequence = MAX(nextSequence, :applied + 1) WHERE id = 1")
    abstract suspend fun raiseSequence(applied: Long)

    @Query("SELECT * FROM field_session WHERE active = 1 LIMIT 1")
    abstract fun activeSession(): Flow<FieldSessionEntity?>

    @Query("SELECT * FROM field_session WHERE shiftId = :shiftId")
    abstract fun session(shiftId: String): Flow<FieldSessionEntity?>

    @Query("SELECT * FROM field_session WHERE shiftId = :shiftId")
    abstract suspend fun sessionOnce(shiftId: String): FieldSessionEntity?

    @Upsert abstract suspend fun saveSession(session: FieldSessionEntity)

    @Query("UPDATE field_session SET active = 0")
    abstract suspend fun deactivateSessions()

    /** Entra en el corte de un turno: es el único activo, y si ya se estuvo en él conserva por dónde iba. */
    @Transaction
    open suspend fun activate(shiftId: String, shiftCode: String) {
        deactivateSessions()
        saveSession((sessionOnce(shiftId) ?: FieldSessionEntity(shiftId, shiftCode, active = true)).copy(active = true, shiftCode = shiftCode))
    }

    @Query("SELECT * FROM field_command WHERE shiftId = :shiftId ORDER BY sequence DESC")
    abstract fun commands(shiftId: String): Flow<List<FieldCommandEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertCommand(command: FieldCommandEntity)

    @Query("UPDATE field_command SET accepted = :accepted WHERE commandId = :commandId")
    abstract suspend fun answerCommand(commandId: String, accepted: Boolean)

    @Query("SELECT * FROM field_command WHERE commandId = :commandId")
    abstract suspend fun command(commandId: String): FieldCommandEntity?

    @Insert abstract suspend fun insertEvent(event: FieldEventEntity)

    @Query("SELECT * FROM field_event WHERE shiftId = :shiftId AND state = 'PENDING' ORDER BY sequence")
    abstract fun pendingEvents(shiftId: String): Flow<List<FieldEventEntity>>

    @Query("SELECT * FROM field_event WHERE shiftId = :shiftId ORDER BY sequence DESC")
    abstract fun events(shiftId: String): Flow<List<FieldEventEntity>>

    @Query("SELECT * FROM field_event WHERE sequence = :sequence")
    abstract suspend fun event(sequence: Long): FieldEventEntity?

    /** Un evento subido por `SyncBufferedEvents`: el servicio lo tiene, y deja de estar por subir. */
    @Query("UPDATE field_event SET state = 'APPLIED' WHERE sequence = :sequence AND state = 'PENDING'")
    abstract suspend fun markStoredOne(sequence: Long)

    @Query("SELECT COUNT(*) FROM field_event WHERE operationId = :operationId")
    abstract suspend fun eventsOfOperation(operationId: Long): Int

    /** Las tareas que el canal se quedó y aún no ha llevado. */
    @Query("SELECT * FROM field_event WHERE shiftId = :shiftId AND state = 'PENDING' AND taskId IS NOT NULL ORDER BY sequence")
    abstract suspend fun pendingTaskEvents(shiftId: String): List<FieldEventEntity>

    @Query("SELECT * FROM field_event WHERE shiftId = :shiftId AND state = 'PENDING' ORDER BY sequence")
    abstract suspend fun pendingEventsOnce(shiftId: String): List<FieldEventEntity>

    @Query("UPDATE field_event SET state = :state, resultReason = :reason WHERE sequence = :sequence")
    abstract suspend fun resolveEvent(sequence: Long, state: String, reason: String?)

    /** Lo que el servicio dice que ya tiene guardado (hasta su marca) deja de estar por subir. */
    @Query("UPDATE field_event SET state = 'APPLIED' WHERE shiftId = :shiftId AND state = 'PENDING' AND sequence <= :applied")
    abstract suspend fun markStored(shiftId: String, applied: Long)

    @Query("SELECT COUNT(*) FROM field_event WHERE state = 'PENDING'")
    abstract fun pendingEventCount(): Flow<Int>

    /** El corte de un turno se cerró: el siguiente es otro, con su propia numeración de órdenes. */
    @Query("UPDATE field_session SET possessionId = NULL, lastCommandSequence = 0, clearOfTrack = 0, endsAt = NULL WHERE shiftId = :shiftId")
    abstract suspend fun forgetPossession(shiftId: String)

    @Insert abstract suspend fun insertOutgoing(order: FieldOutgoingEntity)

    @Query("SELECT * FROM field_outgoing WHERE shiftId = :shiftId ORDER BY createdAt DESC, rowid DESC")
    abstract fun outgoing(shiftId: String): Flow<List<FieldOutgoingEntity>>

    /** Lo que falta por emitir, en el orden en que se dio. */
    @Query("SELECT * FROM field_outgoing WHERE state = 'PENDING' ORDER BY createdAt, rowid")
    abstract suspend fun pendingOutgoing(): List<FieldOutgoingEntity>

    @Query("UPDATE field_outgoing SET state = :state, reason = :reason WHERE `key` = :key")
    abstract suspend fun resolveOutgoing(key: String, state: String, reason: String?)

    @Query("DELETE FROM field_outgoing WHERE `key` = :key AND state != 'APPLIED'")
    abstract suspend fun discardOutgoing(key: String)
}
