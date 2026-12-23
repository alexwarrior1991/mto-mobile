package com.alejandro.mtomobile.core.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * Lecturas como Flow (la pantalla se repinta sola cuando la sincronización escribe) y escrituras `suspend`.
 * Cada «replace» es una transacción: lo que llega sustituye a lo que había, entero o nada.
 */

@Dao
abstract class ReferenceDao {

    @Query("SELECT * FROM team ORDER BY code")
    abstract fun teams(): Flow<List<TeamEntity>>

    @Query("SELECT * FROM team")
    abstract suspend fun teamsOnce(): List<TeamEntity>

    @Query("SELECT * FROM activity ORDER BY sortOrder, code")
    abstract fun activities(): Flow<List<ActivityEntity>>

    @Query("SELECT * FROM track")
    abstract fun tracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM execution_package")
    abstract fun executionPackages(): Flow<List<ExecutionPackageEntity>>

    /** Los elementos de una vía en su orden físico, el del servicio. */
    @Query("SELECT * FROM work_element WHERE trackId = :trackId ORDER BY orderInTrack, CAST(kp AS REAL), id")
    abstract fun elementsOfTrack(trackId: Long): Flow<List<WorkElementEntity>>

    @Query("SELECT * FROM wire_run WHERE trackId = :trackId ORDER BY CAST(startKp AS REAL), id")
    abstract fun wireRunsOfTrack(trackId: Long): Flow<List<WireRunEntity>>

    @Query("SELECT * FROM fleet_vehicle WHERE active ORDER BY code")
    abstract fun activeVehicles(): Flow<List<FleetVehicleEntity>>

    @Query(
        """SELECT (SELECT COUNT(*) FROM team) AS teams, (SELECT COUNT(*) FROM activity) AS activities,
                  (SELECT COUNT(*) FROM work_element) AS elements, (SELECT COUNT(*) FROM wire_run) AS wireRuns,
                  (SELECT COUNT(*) FROM fleet_vehicle) AS vehicles, (SELECT COUNT(*) FROM daily_report) AS reports""",
    )
    abstract fun counts(): Flow<StoredCounts>

    @Transaction
    open suspend fun replaceTeams(teams: List<TeamEntity>) {
        deleteTeams()
        upsertTeams(teams)
    }

    @Transaction
    open suspend fun replaceActivities(activities: List<ActivityEntity>) {
        deleteActivities()
        upsertActivities(activities)
    }

    @Transaction
    open suspend fun replaceVehicles(vehicles: List<FleetVehicleEntity>) {
        deleteVehicles()
        upsertVehicles(vehicles)
    }

    @Transaction
    open suspend fun replaceNames(tracks: List<TrackEntity>, packages: List<ExecutionPackageEntity>) {
        deleteTracks()
        deletePackages()
        upsertTracks(tracks)
        upsertPackages(packages)
    }

    /** Los elementos y los cantones de los paquetes que se han traído: los de un paquete que ya no toca, fuera. */
    @Transaction
    open suspend fun replaceElements(elements: List<WorkElementEntity>) {
        deleteElements()
        elements.chunked(CHUNK).forEach { upsertElements(it) }
    }

    @Transaction
    open suspend fun replaceWireRuns(wireRuns: List<WireRunEntity>) {
        deleteWireRuns()
        upsertWireRuns(wireRuns)
    }

    @Upsert protected abstract suspend fun upsertTeams(rows: List<TeamEntity>)
    @Upsert protected abstract suspend fun upsertActivities(rows: List<ActivityEntity>)
    @Upsert protected abstract suspend fun upsertVehicles(rows: List<FleetVehicleEntity>)
    @Upsert protected abstract suspend fun upsertTracks(rows: List<TrackEntity>)
    @Upsert protected abstract suspend fun upsertPackages(rows: List<ExecutionPackageEntity>)
    @Upsert protected abstract suspend fun upsertElements(rows: List<WorkElementEntity>)
    @Upsert protected abstract suspend fun upsertWireRuns(rows: List<WireRunEntity>)

    @Query("DELETE FROM team") protected abstract suspend fun deleteTeams()
    @Query("DELETE FROM activity") protected abstract suspend fun deleteActivities()
    @Query("DELETE FROM fleet_vehicle") protected abstract suspend fun deleteVehicles()
    @Query("DELETE FROM track") protected abstract suspend fun deleteTracks()
    @Query("DELETE FROM execution_package") protected abstract suspend fun deletePackages()
    @Query("DELETE FROM work_element") protected abstract suspend fun deleteElements()
    @Query("DELETE FROM wire_run") protected abstract suspend fun deleteWireRuns()

    private companion object {
        const val CHUNK = 500
    }
}

data class StoredCounts(val teams: Int, val activities: Int, val elements: Int, val wireRuns: Int, val vehicles: Int, val reports: Int)

/** Un parte con todo lo suyo. */
data class ReportWithDetail(
    @Embedded val report: DailyReportEntity,
    @Relation(parentColumn = "id", entityColumn = "reportId") val people: List<ReportPersonEntity>,
    @Relation(parentColumn = "id", entityColumn = "reportId") val vehicles: List<ReportVehicleEntity>,
    @Relation(parentColumn = "id", entityColumn = "reportId") val entries: List<ReportEntryEntity>,
    @Relation(parentColumn = "id", entityColumn = "reportId") val materials: List<ReportMaterialEntity>,
)

/** La versión guardada de un parte: con ella se decide si hay que volver a pedir su detalle. */
data class StoredReportVersion(val id: String, val version: Long, val detailVersion: Long?)

@Dao
abstract class ReportDao {

    /** Los más recientes primero, y dentro del día, por su código. */
    @Query("SELECT * FROM daily_report ORDER BY reportDate DESC, code DESC")
    abstract fun reports(): Flow<List<DailyReportEntity>>

    @Transaction
    @Query("SELECT * FROM daily_report WHERE id = :id")
    abstract fun report(id: String): Flow<ReportWithDetail?>

    @Query("SELECT id, version, detailVersion FROM daily_report")
    abstract suspend fun storedVersions(): List<StoredReportVersion>

    /**
     * Las cabeceras que dio la lista del servicio. Una cabecera nueva no pisa el detalle guardado: conserva
     * su `detailVersion`, que es lo que dice si ese detalle sigue al día. Lo que ya no está en el servicio
     * (un borrador borrado, un parte fuera de la ventana) se va, con lo suyo.
     */
    @Transaction
    open suspend fun replaceSummaries(summaries: List<DailyReportEntity>) {
        val stored = storedVersions().associateBy { it.id }
        val incoming = summaries.map { it.id }.toSet()
        stored.keys.filterNot(incoming::contains).chunked(CHUNK).forEach { deleteReports(it) }
        summaries.chunked(CHUNK).forEach { chunk ->
            upsertReports(chunk.map { it.copy(detailVersion = stored[it.id]?.detailVersion) })
        }
    }

    /** El detalle de un parte, entero: la cabecera y sus cuatro listas, que sustituyen a las que había. */
    @Transaction
    open suspend fun replaceDetail(detail: ReportWithDetail) {
        upsertReports(listOf(detail.report))
        deletePeople(detail.report.id)
        deleteVehicles(detail.report.id)
        deleteEntries(detail.report.id)
        deleteMaterials(detail.report.id)
        insertPeople(detail.people)
        insertVehicles(detail.vehicles)
        insertEntries(detail.entries)
        insertMaterials(detail.materials)
    }

    @Upsert protected abstract suspend fun upsertReports(rows: List<DailyReportEntity>)
    @Upsert protected abstract suspend fun insertPeople(rows: List<ReportPersonEntity>)
    @Upsert protected abstract suspend fun insertVehicles(rows: List<ReportVehicleEntity>)
    @Upsert protected abstract suspend fun insertEntries(rows: List<ReportEntryEntity>)
    @Upsert protected abstract suspend fun insertMaterials(rows: List<ReportMaterialEntity>)

    @Query("DELETE FROM daily_report WHERE id IN (:ids)") protected abstract suspend fun deleteReports(ids: List<String>)
    @Query("DELETE FROM report_person WHERE reportId = :reportId") protected abstract suspend fun deletePeople(reportId: String)
    @Query("DELETE FROM report_vehicle WHERE reportId = :reportId") protected abstract suspend fun deleteVehicles(reportId: String)
    @Query("DELETE FROM report_entry WHERE reportId = :reportId") protected abstract suspend fun deleteEntries(reportId: String)
    @Query("DELETE FROM report_material WHERE reportId = :reportId") protected abstract suspend fun deleteMaterials(reportId: String)

    private companion object {
        const val CHUNK = 500
    }
}

@Dao
interface SyncStateDao {
    @Query("SELECT * FROM sync_state WHERE resource = :resource")
    fun state(resource: String): Flow<SyncStateEntity?>

    @Upsert
    suspend fun save(state: SyncStateEntity)

    /** Apunta un fallo sin perder cuándo fue la última vez que salió bien. */
    @Query("INSERT INTO sync_state(resource, lastSyncedAt, lastError) VALUES(:resource, NULL, :error) ON CONFLICT(resource) DO UPDATE SET lastError = :error")
    suspend fun saveError(resource: String, error: String)

    @Query("SELECT userId FROM data_owner WHERE id = 1")
    suspend fun owner(): String?

    @Upsert
    suspend fun saveOwner(owner: DataOwnerEntity)
}
