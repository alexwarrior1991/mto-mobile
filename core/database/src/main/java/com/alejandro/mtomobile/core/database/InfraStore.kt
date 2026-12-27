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

/**
 * Un maestro de `mto-configuration` (paquete, estación, vía, perfil, seccionador, aislador o acceso a vía) tal
 * como lo dio el servicio. Es una foto para consultar: lo que hace falta para listar, ordenar y buscar va en
 * columnas; todo lo demás, en [json], que es la fila del servicio tal cual. Un campo nuevo allí no pide una
 * migración aquí.
 */
@Entity(
    tableName = "infra_item",
    primaryKeys = ["kind", "id"],
    indices = [Index("kind", "trackId"), Index("kind", "stationId"), Index("kind", "packageId")],
)
data class InfraItemEntity(
    /** Qué es: el nombre del recurso en el servicio (`tracks`, `profiles`…). */
    val kind: String,
    val id: Long,
    /** Como se le llama: el nombre de una vía, el identificador de un perfil. */
    val name: String,
    /** Lo que acompaña al nombre en una lista: el tipo de poste y sus ménsulas, el nombre completo de una estación… */
    val detail: String?,
    val packageId: Long?,
    val trackId: Long?,
    val stationId: Long?,
    /** El KP en metros, como texto y cifra a cifra; [kpSort] es solo para ordenar. */
    val kp: String?,
    val kpSort: Double?,
    /** El orden físico de un perfil en su vía. */
    val position: Int?,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    /** En minúsculas y sin tildes: por lo que se busca. */
    val search: String,
    val json: String,
)

/** Una vía es de varias estaciones (`stationIds`). */
@Entity(tableName = "infra_track_station", primaryKeys = ["trackId", "stationId"], indices = [Index("stationId")])
data class InfraTrackStationEntity(val trackId: Long, val stationId: Long)

/** Un maestro en una lista: sin su JSON, que pesa y la lista no lo pinta. */
data class InfraSummary(
    val kind: String,
    val id: Long,
    val name: String,
    val detail: String?,
    val packageId: Long?,
    val trackId: Long?,
    val stationId: Long?,
    val kp: String?,
    val position: Int?,
    val enabled: Boolean,
)

data class InfraCount(val kind: String, val total: Int)

@Dao
abstract class InfraDao {

    @Query("$SUMMARY WHERE kind = :kind ORDER BY name COLLATE NOCASE, id")
    abstract fun byKind(kind: String): Flow<List<InfraSummary>>

    @Query("$SUMMARY WHERE kind = :kind AND packageId = :packageId ORDER BY name COLLATE NOCASE, id")
    abstract fun ofPackage(kind: String, packageId: Long): Flow<List<InfraSummary>>

    /** Lo de una vía en su orden físico: el de los perfiles, y por KP lo demás. */
    @Query("$SUMMARY WHERE kind = :kind AND trackId = :trackId ORDER BY position IS NULL, position, kpSort IS NULL, kpSort, id")
    abstract fun ofTrack(kind: String, trackId: Long): Flow<List<InfraSummary>>

    @Query("$SUMMARY WHERE kind = :kind AND stationId = :stationId ORDER BY name COLLATE NOCASE, id")
    abstract fun ofStation(kind: String, stationId: Long): Flow<List<InfraSummary>>

    @Query(
        "SELECT i.kind, i.id, i.name, i.detail, i.packageId, i.trackId, i.stationId, i.kp, i.position, i.enabled FROM infra_item i " +
            "JOIN infra_track_station ts ON ts.trackId = i.id WHERE i.kind = 'tracks' AND ts.stationId = :stationId ORDER BY i.name COLLATE NOCASE, i.id",
    )
    abstract fun tracksOfStation(stationId: Long): Flow<List<InfraSummary>>

    @Query(
        "SELECT i.kind, i.id, i.name, i.detail, i.packageId, i.trackId, i.stationId, i.kp, i.position, i.enabled FROM infra_item i " +
            "JOIN infra_track_station ts ON ts.stationId = i.id WHERE i.kind = 'stations' AND ts.trackId = :trackId ORDER BY i.name COLLATE NOCASE, i.id",
    )
    abstract fun stationsOfTrack(trackId: Long): Flow<List<InfraSummary>>

    /** Lo que casa con lo escrito, lo que empieza por ello primero. Acotado: es una lista de móvil. */
    @Query(
        "$SUMMARY WHERE search LIKE '%' || :text || '%' ESCAPE '\\' " +
            "ORDER BY CASE WHEN search LIKE :text || '%' ESCAPE '\\' THEN 0 ELSE 1 END, kind, name COLLATE NOCASE LIMIT :limit",
    )
    abstract fun search(text: String, limit: Int): Flow<List<InfraSummary>>

    @Query("SELECT * FROM infra_item WHERE kind = :kind AND id = :id")
    abstract fun item(kind: String, id: Long): Flow<InfraItemEntity?>

    /** Los perfiles de una vía enteros, en su orden físico: lo que dibuja su esquema. */
    @Query("SELECT * FROM infra_item WHERE kind = :kind AND trackId = :trackId ORDER BY position IS NULL, position, kpSort IS NULL, kpSort, id")
    abstract fun fullOfTrack(kind: String, trackId: Long): Flow<List<InfraItemEntity>>

    @Query("SELECT kind, COUNT(*) AS total FROM infra_item GROUP BY kind")
    abstract fun counts(): Flow<List<InfraCount>>

    /** Un maestro entero sustituye al anterior: lo que el servicio ya no da, deja de verse. */
    @Transaction
    open suspend fun replace(kind: String, rows: List<InfraItemEntity>) {
        deleteKind(kind)
        rows.chunked(CHUNK).forEach { insert(it) }
    }

    /** Una página recién llegada: lo que ya estaba se sustituye por lo nuevo. */
    @Transaction
    open suspend fun upsert(rows: List<InfraItemEntity>) = rows.chunked(CHUNK).forEach { insert(it) }

    /**
     * Cierra la descarga de un paquete: de lo suyo, lo que el servicio ya no ha dado ([seen] son los ids que sí)
     * deja de estar.
     */
    @Transaction
    open suspend fun dropUnseen(packageId: Long, kind: String, seen: Set<Long>) {
        idsOfPackage(kind, packageId).filterNot(seen::contains).chunked(CHUNK).forEach { deleteIds(kind, it) }
    }

    @Query("SELECT id FROM infra_item WHERE kind = :kind AND packageId = :packageId")
    protected abstract suspend fun idsOfPackage(kind: String, packageId: Long): List<Long>

    @Query("DELETE FROM infra_item WHERE kind = :kind AND id IN (:ids)")
    protected abstract suspend fun deleteIds(kind: String, ids: List<Long>)

    @Transaction
    open suspend fun removePackage(packageId: Long, kinds: List<String>) = deleteOfPackage(kinds, packageId)

    /** Lo que quedó de un paquete que ya no está descargado (o de cuando se bajaba todo) se va. */
    @Query("DELETE FROM infra_item WHERE kind IN (:kinds) AND (packageId IS NULL OR packageId NOT IN (:packageIds))")
    abstract suspend fun deleteOutside(kinds: List<String>, packageIds: List<Long>)

    @Query("DELETE FROM infra_item WHERE kind IN (:kinds) AND packageId = :packageId")
    protected abstract suspend fun deleteOfPackage(kinds: List<String>, packageId: Long)

    @Transaction
    open suspend fun replaceTrackStations(rows: List<InfraTrackStationEntity>) {
        deleteTrackStations()
        rows.chunked(CHUNK).forEach { insertTrackStations(it) }
    }

    @Query("DELETE FROM infra_item WHERE kind = :kind") protected abstract suspend fun deleteKind(kind: String)
    @Query("DELETE FROM infra_track_station") protected abstract suspend fun deleteTrackStations()
    @Insert(onConflict = OnConflictStrategy.REPLACE) protected abstract suspend fun insert(rows: List<InfraItemEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) protected abstract suspend fun insertTrackStations(rows: List<InfraTrackStationEntity>)

    private companion object {
        const val SUMMARY = "SELECT kind, id, name, detail, packageId, trackId, stationId, kp, position, enabled FROM infra_item"
        const val CHUNK = 500
    }
}

/**
 * El mapa cartográfico de una selección (un paquete, unas vías o toda la obra), tal como lo dio mto-configuration,
 * en JSON y con cuándo se trajo: sin cobertura se ve el último.
 */
@Entity(tableName = "geo_map")
data class GeoMapEntity(@PrimaryKey val selection: String, val json: String, val fetchedAt: Long)

/** El mapa de producción de una vía, tal como lo dio mto-production: de él sale el estado de obra de cada poste y cada vano. */
@Entity(tableName = "geo_map_progress")
data class GeoMapProgressEntity(@PrimaryKey val trackId: Long, val json: String, val fetchedAt: Long)

@Dao
interface GeoMapDao {
    @Query("SELECT * FROM geo_map WHERE selection = :selection")
    fun map(selection: String): Flow<GeoMapEntity?>

    @Upsert suspend fun saveMap(map: GeoMapEntity)

    @Query("SELECT * FROM geo_map_progress WHERE trackId IN (:trackIds)")
    fun progress(trackIds: List<Long>): Flow<List<GeoMapProgressEntity>>

    @Upsert suspend fun saveProgress(progress: GeoMapProgressEntity)
}
