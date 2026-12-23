package com.alejandro.mtomobile.core.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class TaskWithItems(
    @Embedded val task: MaintenanceTaskEntity,
    @Relation(parentColumn = "id", entityColumn = "taskId") val items: List<MaintenanceCheckItemEntity>,
)

/** Un turno en la lista, con cuántas tareas tiene y cuántas están hechas. */
data class ShiftWithCounts(@Embedded val shift: MaintenanceShiftEntity, val tasks: Int, val completed: Int)

data class TaskOperationCount(val taskId: String, val shiftId: String, val pending: Int, val rejected: Int)

@Dao
abstract class MaintenanceDao {

    @Query(
        """SELECT s.*, (SELECT COUNT(*) FROM maintenance_task t WHERE t.shiftId = s.id AND t.status != 'CANCELLED') AS tasks,
                  (SELECT COUNT(*) FROM maintenance_task t WHERE t.shiftId = s.id AND t.status = 'COMPLETED') AS completed
             FROM maintenance_shift s ORDER BY s.shiftDate DESC, s.code DESC""",
    )
    abstract fun shifts(): Flow<List<ShiftWithCounts>>

    @Query("SELECT * FROM maintenance_shift WHERE id = :id")
    abstract fun shift(id: String): Flow<MaintenanceShiftEntity?>

    @Query("SELECT * FROM maintenance_shift WHERE id = :id")
    abstract suspend fun shiftOnce(id: String): MaintenanceShiftEntity?

    @Transaction
    @Query("SELECT * FROM maintenance_task WHERE shiftId = :shiftId ORDER BY CAST(startKp AS REAL), sequence, id")
    abstract fun tasksOf(shiftId: String): Flow<List<TaskWithItems>>

    @Transaction
    @Query("SELECT * FROM maintenance_task WHERE id = :id")
    abstract fun task(id: String): Flow<TaskWithItems?>

    @Transaction
    @Query("SELECT * FROM maintenance_task WHERE id = :id")
    abstract suspend fun taskOnce(id: String): TaskWithItems?

    @Query("SELECT * FROM maintenance_task_type")
    abstract fun taskTypes(): Flow<List<MaintenanceTaskTypeEntity>>

    @Query("SELECT id FROM maintenance_shift")
    abstract suspend fun shiftIds(): List<String>

    /**
     * Los turnos que dio el servicio. Lo que ya no viene se va con sus tareas, salvo lo de [keep]: los
     * turnos con algo por subir, que ni se pisan ni se borran.
     */
    @Transaction
    open suspend fun replaceShifts(shifts: List<MaintenanceShiftEntity>, keep: Set<String>) {
        val incoming = shifts.map { it.id }.toSet()
        shiftIds().filter { it !in incoming && it !in keep }.chunked(500).forEach { deleteShifts(it) }
        upsertShifts(shifts.filter { it.id !in keep })
    }

    /** Las tareas de un turno, enteras: las que ya no están en él se van, con su checklist. */
    @Transaction
    open suspend fun replaceTasks(shiftId: String, tasks: List<TaskWithItems>) {
        val incoming = tasks.map { it.task.id }
        deleteTasksNotIn(shiftId, incoming)
        tasks.forEach { replaceTask(it) }
    }

    /** Una tarea con su checklist, tal como la da el servicio. */
    @Transaction
    open suspend fun replaceTask(task: TaskWithItems) {
        upsertTasks(listOf(task.task))
        deleteItems(task.task.id)
        upsertItems(task.items)
    }

    @Transaction
    open suspend fun replaceTaskTypes(types: List<MaintenanceTaskTypeEntity>) {
        deleteTaskTypes()
        upsertTaskTypes(types)
    }

    @Query("UPDATE maintenance_task SET status = :status, startedAt = COALESCE(startedAt, :at) WHERE id = :id")
    abstract suspend fun markStarted(id: String, status: String, at: Long)

    @Query(
        """UPDATE maintenance_task SET status = 'COMPLETED', startedAt = COALESCE(startedAt, :at), completedAt = :at,
                  notes = COALESCE(:notes, notes), defectsFound = COALESCE(:defectsFound, defectsFound) WHERE id = :id""",
    )
    abstract suspend fun markCompleted(id: String, at: Long, notes: String?, defectsFound: String?)

    @Update abstract suspend fun updateItem(item: MaintenanceCheckItemEntity)

    /** Un turno tal como lo da el servicio, sin tocar sus tareas. */
    open suspend fun saveShift(shift: MaintenanceShiftEntity) = upsertShifts(listOf(shift))

    @Query("UPDATE maintenance_shift SET status = 'IN_PROGRESS', actualStart = :at WHERE id = :id")
    abstract suspend fun markShiftStarted(id: String, at: Long)

    @Query("UPDATE maintenance_shift SET status = 'CLOSED', actualEnd = :at, observations = COALESCE(:observations, observations) WHERE id = :id")
    abstract suspend fun markShiftClosed(id: String, at: Long, observations: String?)

    @Query("SELECT * FROM maintenance_record WHERE shiftId = :shiftId ORDER BY createdAt DESC")
    abstract fun records(shiftId: String): Flow<List<MaintenanceRecordEntity>>

    @Query("SELECT serverId FROM maintenance_record WHERE serverId IS NOT NULL")
    abstract suspend fun recordServerIds(): List<String>

    @Insert abstract suspend fun insertRecord(record: MaintenanceRecordEntity)

    @Query("UPDATE maintenance_record SET serverId = :serverId, serverCode = :serverCode WHERE id = :id")
    abstract suspend fun bindRecord(id: String, serverId: String, serverCode: String?)

    @Query("DELETE FROM maintenance_record WHERE id = :id")
    abstract suspend fun deleteRecord(id: String)

    @Query("SELECT * FROM maintenance_template_item WHERE assetType = :assetType ORDER BY orderIndex, code")
    abstract fun templateItems(assetType: String): Flow<List<MaintenanceTemplateItemEntity>>

    @Query("SELECT * FROM maintenance_template_item WHERE assetType = :assetType ORDER BY orderIndex, code")
    abstract suspend fun templateItemsOnce(assetType: String): List<MaintenanceTemplateItemEntity>

    @Transaction
    open suspend fun replaceTemplateItems(items: List<MaintenanceTemplateItemEntity>) {
        deleteTemplateItems()
        upsertTemplateItems(items)
    }

    @Upsert protected abstract suspend fun upsertTemplateItems(rows: List<MaintenanceTemplateItemEntity>)
    @Query("DELETE FROM maintenance_template_item") protected abstract suspend fun deleteTemplateItems()

    @Upsert protected abstract suspend fun upsertShifts(rows: List<MaintenanceShiftEntity>)
    @Upsert protected abstract suspend fun upsertTasks(rows: List<MaintenanceTaskEntity>)
    @Upsert protected abstract suspend fun upsertItems(rows: List<MaintenanceCheckItemEntity>)
    @Upsert protected abstract suspend fun upsertTaskTypes(rows: List<MaintenanceTaskTypeEntity>)
    @Query("DELETE FROM maintenance_shift WHERE id IN (:ids)") protected abstract suspend fun deleteShifts(ids: List<String>)
    @Query("DELETE FROM maintenance_task WHERE shiftId = :shiftId AND id NOT IN (:keep)") protected abstract suspend fun deleteTasksNotIn(shiftId: String, keep: List<String>)
    @Query("DELETE FROM maintenance_check_item WHERE taskId = :taskId") protected abstract suspend fun deleteItems(taskId: String)
    @Query("DELETE FROM maintenance_task_type") protected abstract suspend fun deleteTaskTypes()
}

/** La cola de salida de mantenimiento. */
@Dao
interface MaintenanceOutboxDao {

    @Insert suspend fun insert(operation: MaintenanceOperationEntity): Long

    @Update suspend fun update(operation: MaintenanceOperationEntity)

    @Query("DELETE FROM maintenance_operation WHERE id = :id") suspend fun delete(id: Long)

    @Query("SELECT * FROM maintenance_operation WHERE id = :id") suspend fun operation(id: Long): MaintenanceOperationEntity?

    /** Lo que queda por mandar, en el orden en que se hizo. */
    @Query("SELECT * FROM maintenance_operation WHERE state = 'PENDING' ORDER BY id") suspend fun pending(): List<MaintenanceOperationEntity>

    @Query("SELECT * FROM maintenance_operation WHERE taskId = :taskId ORDER BY id") suspend fun ofTaskOnce(taskId: String): List<MaintenanceOperationEntity>

    @Query("SELECT * FROM maintenance_operation WHERE taskId = :taskId ORDER BY id") fun ofTask(taskId: String): Flow<List<MaintenanceOperationEntity>>

    @Query("SELECT * FROM maintenance_operation WHERE shiftId = :shiftId ORDER BY id") fun ofShift(shiftId: String): Flow<List<MaintenanceOperationEntity>>
    @Query("SELECT DISTINCT shiftId FROM maintenance_operation") suspend fun shiftsWithOperations(): List<String>
    @Query("UPDATE maintenance_operation SET inDoubt = 1 WHERE id = :id") suspend fun markInDoubt(id: Long)

    @Query(
        """SELECT taskId, shiftId, SUM(CASE WHEN state = 'PENDING' THEN 1 ELSE 0 END) AS pending,
                  SUM(CASE WHEN state = 'REJECTED' THEN 1 ELSE 0 END) AS rejected
             FROM maintenance_operation GROUP BY taskId, shiftId""",
    )
    fun countsByTask(): Flow<List<TaskOperationCount>>

    @Query("SELECT COUNT(*) FROM maintenance_operation") fun count(): Flow<Int>

    @Query("UPDATE maintenance_operation SET state = 'REJECTED', errorCode = :code, errorMessage = :message WHERE id = :id")
    suspend fun markRejected(id: Long, code: String?, message: String?)

    @Query("UPDATE maintenance_operation SET state = 'PENDING', errorCode = NULL, errorMessage = NULL WHERE id = :id")
    suspend fun markPending(id: Long)
}
