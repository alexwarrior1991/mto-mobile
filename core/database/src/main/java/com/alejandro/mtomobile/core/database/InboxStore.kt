package com.alejandro.mtomobile.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Un aviso de la bandeja de la persona (mto-notification), con lo que solo sabe el dispositivo de él. */
@Entity(tableName = "inbox_item")
data class InboxItemEntity(
    @PrimaryKey val id: String,
    val category: String?,
    val severity: String?,
    val title: String,
    val body: String?,
    val link: String?,
    val createdAt: Long,
    val read: Boolean,
    /** Ya salió como aviso del sistema en este dispositivo: no vuelve a sonar. */
    @ColumnInfo(defaultValue = "0") val notified: Boolean = false,
    /** Leído aquí y aún sin decírselo al servicio. */
    @ColumnInfo(defaultValue = "0") val pendingRead: Boolean = false,
)

@Dao
abstract class InboxDao {

    @Query("SELECT * FROM inbox_item ORDER BY createdAt DESC")
    abstract fun items(): Flow<List<InboxItemEntity>>

    @Query("SELECT COUNT(*) FROM inbox_item WHERE read = 0")
    abstract fun unreadCount(): Flow<Int>

    @Query("SELECT * FROM inbox_item")
    protected abstract suspend fun all(): List<InboxItemEntity>

    /**
     * Lo que da el servicio (lo más reciente de la bandeja). Lo que solo sabe el dispositivo se conserva: si un
     * aviso ya sonó, y si está leído aquí sin haberlo dicho. [silent]: la primera vez no suena nada de lo que ya había.
     */
    @Transaction
    open suspend fun merge(incoming: List<InboxItemEntity>, silent: Boolean) {
        val known = all().associateBy { it.id }
        val ids = incoming.map { it.id }.toSet()
        known.values.filter { it.id !in ids && !it.pendingRead }.forEach { delete(it.id) }
        upsert(
            incoming.map {
                val old = known[it.id]
                it.copy(read = it.read || old?.pendingRead == true, notified = old?.notified ?: silent, pendingRead = old?.pendingRead == true && !it.read)
            },
        )
    }

    /** Lo que aún no ha sonado y sigue sin leer. */
    @Query("SELECT * FROM inbox_item WHERE read = 0 AND notified = 0 ORDER BY createdAt")
    abstract suspend fun toNotify(): List<InboxItemEntity>

    @Query("UPDATE inbox_item SET notified = 1 WHERE id IN (:ids)")
    abstract suspend fun markNotified(ids: List<String>)

    @Query("UPDATE inbox_item SET read = 1, pendingRead = 1 WHERE id = :id AND read = 0")
    abstract suspend fun markRead(id: String)

    @Query("UPDATE inbox_item SET read = 1, pendingRead = 1 WHERE read = 0")
    abstract suspend fun markAllRead()

    @Query("SELECT id FROM inbox_item WHERE pendingRead = 1")
    abstract suspend fun pendingReads(): List<String>

    @Query("UPDATE inbox_item SET pendingRead = 0 WHERE id = :id")
    abstract suspend fun readConfirmed(id: String)

    @Query("DELETE FROM inbox_item WHERE id = :id")
    abstract suspend fun delete(id: String)

    @Upsert protected abstract suspend fun upsert(rows: List<InboxItemEntity>)
}
