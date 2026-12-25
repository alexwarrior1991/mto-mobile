package com.alejandro.mtomobile.core.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal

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

    @Query("SELECT * FROM team WHERE id = :id")
    abstract suspend fun team(id: String): TeamEntity?

    @Query("SELECT * FROM activity WHERE code = :code")
    abstract suspend fun activity(code: String): ActivityEntity?

    @Query("SELECT * FROM work_element WHERE id IN (:ids)")
    abstract suspend fun elementsByIds(ids: List<String>): List<WorkElementEntity>

    @Query("SELECT * FROM wire_run WHERE id = :id")
    abstract suspend fun wireRun(id: String): WireRunEntity?

    @Query("SELECT * FROM fleet_vehicle WHERE id IN (:ids)")
    abstract suspend fun vehiclesByIds(ids: List<String>): List<FleetVehicleEntity>

    /** Las vías de un paquete en las que hay algo sobre lo que registrar: elementos o cantones. */
    @Query(
        """SELECT trackId FROM work_element WHERE executionPackageId = :executionPackageId AND trackId IS NOT NULL
           UNION SELECT trackId FROM wire_run WHERE executionPackageId = :executionPackageId ORDER BY 1""",
    )
    abstract fun trackIdsOfPackage(executionPackageId: Long): Flow<List<Long>>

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
data class StoredReportVersion(val id: String, val serverId: String?, val version: Long, val detailVersion: Long?)

@Dao
abstract class ReportDao {

    /** Los más recientes primero, y dentro del día, por su código. */
    @Query("SELECT * FROM daily_report ORDER BY reportDate DESC, code DESC")
    abstract fun reports(): Flow<List<DailyReportEntity>>

    @Transaction
    @Query("SELECT * FROM daily_report WHERE id = :id")
    abstract fun report(id: String): Flow<ReportWithDetail?>

    @Query("SELECT id, serverId, version, detailVersion FROM daily_report")
    abstract suspend fun storedVersions(): List<StoredReportVersion>

    /** Los elementos que, en lo que hay en el dispositivo, ya tienen esa actividad (hecha o en un borrador). */
    @Query("SELECT elementId FROM report_entry WHERE activityCode = :activityCode AND elementId IS NOT NULL")
    abstract fun elementsDone(activityCode: String): Flow<List<String>>

    @Query("SELECT * FROM daily_report WHERE id = :id")
    abstract suspend fun reportOnce(id: String): DailyReportEntity?

    @Query("SELECT * FROM report_entry WHERE reportId = :reportId ORDER BY position")
    abstract suspend fun entriesOnce(reportId: String): List<ReportEntryEntity>

    /** Si el equipo ya tiene en el dispositivo un parte de esa fecha y ese turno: el servicio no admite dos. */
    @Query("SELECT COUNT(*) FROM daily_report WHERE teamId = :teamId AND reportDate = :date AND shift = :shift")
    abstract suspend fun countFor(teamId: String, date: String, shift: String): Int

    /**
     * Las cabeceras que dio la lista del servicio (con el id del servicio en `id` y en `serverId`).
     *
     * - Una cabecera nueva no pisa el detalle guardado: conserva su `detailVersion`, que es lo que dice si
     *   ese detalle sigue al día.
     * - Un parte creado en el dispositivo conserva su id de aquí: se reconoce por su `serverId`.
     * - Lo que ya no está en el servicio (un borrador borrado, un parte fuera de la ventana) se va, con lo
     *   suyo. **Salvo lo de [keep]**: los partes con algo sin sincronizar, que no se tocan ni se borran, y
     *   los que aún no existen en el servicio.
     */
    @Transaction
    open suspend fun replaceSummaries(summaries: List<DailyReportEntity>, keep: Set<String> = emptySet()) {
        val stored = storedVersions()
        val byServerId = stored.filter { it.serverId != null }.associateBy { it.serverId }
        val incoming = summaries.mapNotNull { it.serverId }.toSet()
        stored.filter { it.serverId != null && it.serverId !in incoming && it.id !in keep }
            .map { it.id }.chunked(CHUNK).forEach { deleteReports(it) }
        summaries.chunked(CHUNK).forEach { chunk ->
            upsertReports(
                chunk.mapNotNull { summary ->
                    val known = byServerId[summary.serverId]
                    if (known != null && known.id in keep) null else summary.copy(id = known?.id ?: summary.id, detailVersion = known?.detailVersion)
                },
            )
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

    @Upsert abstract suspend fun upsertReports(rows: List<DailyReportEntity>)

    @Upsert abstract suspend fun upsertEntries(rows: List<ReportEntryEntity>)

    @Query("DELETE FROM report_entry WHERE id = :id") abstract suspend fun deleteEntry(id: String)

    @Query("DELETE FROM report_entry WHERE pendingOperationId = :operationId") abstract suspend fun deleteEntriesOf(operationId: Long)

    @Query("DELETE FROM daily_report WHERE id = :id") abstract suspend fun deleteReport(id: String)

    /** Lo guardado del parte ya no es lo del servicio (se descartó un cambio local): la siguiente sincronización lo vuelve a traer. */
    @Query("UPDATE daily_report SET detailVersion = -1 WHERE id = :id AND serverId IS NOT NULL")
    abstract suspend fun markStale(id: String)

    /** Lo que deja una revisión (aprobar, rechazar) hecha en el dispositivo. */
    @Query("UPDATE daily_report SET status = :status, rejectionReason = :rejectionReason WHERE id = :id")
    abstract suspend fun updateStatus(id: String, status: String, rejectionReason: String?)

    @Query("UPDATE daily_report SET notes = :notes, incidents = :incidents WHERE id = :id")
    abstract suspend fun updateNotes(id: String, notes: String?, incidents: String?)

    @Query("UPDATE daily_report SET entryCount = (SELECT COUNT(*) FROM report_entry WHERE reportId = :id) WHERE id = :id")
    abstract suspend fun recountEntries(id: String)

    /** El servicio ha creado el parte que nació aquí: desde ahora tiene su id, su código y su versión. */
    @Query("UPDATE daily_report SET serverId = :serverId, code = :code, version = :version WHERE id = :id")
    abstract suspend fun bindToServer(id: String, serverId: String, code: String, version: Long)

    @Query("SELECT * FROM report_person WHERE reportId = :reportId")
    abstract suspend fun peopleOnce(reportId: String): List<ReportPersonEntity>

    @Query("SELECT * FROM report_material WHERE reportId = :reportId ORDER BY position")
    abstract suspend fun materialsOnce(reportId: String): List<ReportMaterialEntity>

    @Upsert abstract suspend fun upsertMaterials(rows: List<ReportMaterialEntity>)

    @Query("DELETE FROM report_material WHERE id = :id") abstract suspend fun deleteMaterial(id: String)

    @Query("DELETE FROM report_material WHERE pendingOperationId = :operationId") abstract suspend fun deleteMaterialsOf(operationId: Long)

    /** Quién trabajó, la lista entera, con lo que la cabecera cuenta de ella. */
    @Transaction
    open suspend fun replacePeople(reportId: String, people: List<ReportPersonEntity>) {
        deletePeople(reportId)
        insertPeople(people)
        updatePeopleTotals(reportId, people.size, people.mapNotNull { it.hours }.fold(BigDecimal.ZERO, BigDecimal::add))
    }

    @Transaction
    open suspend fun replaceVehicles(reportId: String, vehicles: List<ReportVehicleEntity>) {
        deleteVehicles(reportId)
        insertVehicles(vehicles)
    }

    @Query("UPDATE daily_report SET peopleCount = :count, personHours = :hours WHERE id = :id")
    protected abstract suspend fun updatePeopleTotals(id: String, count: Int, hours: BigDecimal)

    @Upsert abstract suspend fun upsertPeople(rows: List<ReportPersonEntity>)

    @Upsert abstract suspend fun upsertVehicles(rows: List<ReportVehicleEntity>)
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

    /** Los estados cuya clave empieza por [prefix]: lo descargado de cada paquete de infraestructura. */
    @Query("SELECT * FROM sync_state WHERE resource LIKE :prefix || '%'")
    fun statesStartingWith(prefix: String): Flow<List<SyncStateEntity>>

    @Query("SELECT * FROM sync_state WHERE resource LIKE :prefix || '%'")
    suspend fun statesStartingWithOnce(prefix: String): List<SyncStateEntity>

    @Query("DELETE FROM sync_state WHERE resource = :resource")
    suspend fun delete(resource: String)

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


/** Cuánto tiene un parte sin sincronizar. */
data class ReportOutboxCount(val reportId: String, val pending: Int, val rejected: Int)

/** La cola de salida: lo escrito en el dispositivo que el servicio aún no tiene. */
@Dao
interface OutboxDao {

    @androidx.room.Insert
    suspend fun insert(operation: PendingOperationEntity): Long

    @androidx.room.Update
    suspend fun update(operation: PendingOperationEntity)

    @Query("DELETE FROM pending_operation WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM pending_operation WHERE id = :id")
    suspend fun operation(id: Long): PendingOperationEntity?

    @Query("SELECT * FROM pending_operation WHERE reportId = :reportId ORDER BY id")
    fun operationsOf(reportId: String): Flow<List<PendingOperationEntity>>

    @Query("SELECT * FROM pending_operation WHERE reportId = :reportId ORDER BY id")
    suspend fun operationsOfOnce(reportId: String): List<PendingOperationEntity>

    /** Los partes con algo por mandar, en el orden en que se empezó a escribir en ellos. */
    @Query("SELECT reportId FROM pending_operation WHERE state = 'PENDING' GROUP BY reportId ORDER BY MIN(id)")
    suspend fun reportsWithPending(): List<String>

    /** Los partes con algo sin sincronizar, pendiente o rechazado: la sincronización no los pisa. */
    @Query("SELECT DISTINCT reportId FROM pending_operation")
    suspend fun reportsWithOperations(): List<String>

    @Query(
        """SELECT reportId, SUM(CASE WHEN state = 'PENDING' THEN 1 ELSE 0 END) AS pending,
                  SUM(CASE WHEN state = 'REJECTED' THEN 1 ELSE 0 END) AS rejected
             FROM pending_operation GROUP BY reportId""",
    )
    fun countsByReport(): Flow<List<ReportOutboxCount>>

    /** Cuántas escrituras se perderían si se borrara ahora lo del dispositivo. */
    @Query("SELECT COUNT(*) FROM pending_operation")
    fun count(): Flow<Int>

    @Query("UPDATE pending_operation SET state = 'REJECTED', errorCode = :code, errorMessage = :message WHERE id = :id")
    suspend fun markRejected(id: Long, code: String?, message: String?)

    @Query("UPDATE pending_operation SET state = 'PENDING', errorCode = NULL, errorMessage = NULL WHERE id = :id")
    suspend fun markPending(id: Long)
}


/** El catálogo de mto-stock que hace falta para apuntar material sin cobertura. */
@Dao
abstract class StockDao {

    /** Los materiales cuyo código o nombre contiene el texto, pocos: se elige escribiendo. */
    @Query("SELECT * FROM stock_material WHERE code LIKE '%' || :text || '%' OR name LIKE '%' || :text || '%' ORDER BY code LIMIT :limit")
    abstract fun materials(text: String, limit: Int): Flow<List<StockMaterialEntity>>

    @Query("SELECT * FROM stock_material WHERE id = :id")
    abstract suspend fun material(id: String): StockMaterialEntity?

    @Query("SELECT * FROM stock_warehouse ORDER BY code")
    abstract fun warehouses(): Flow<List<StockWarehouseEntity>>

    @Query("SELECT COUNT(*) FROM stock_material")
    abstract fun materialCount(): Flow<Int>

    @Transaction
    open suspend fun replace(materials: List<StockMaterialEntity>, warehouses: List<StockWarehouseEntity>) {
        deleteMaterials()
        deleteWarehouses()
        materials.chunked(500).forEach { upsertMaterials(it) }
        upsertWarehouses(warehouses)
    }

    @Upsert protected abstract suspend fun upsertMaterials(rows: List<StockMaterialEntity>)
    @Upsert protected abstract suspend fun upsertWarehouses(rows: List<StockWarehouseEntity>)
    @Query("DELETE FROM stock_material") protected abstract suspend fun deleteMaterials()
    @Query("DELETE FROM stock_warehouse") protected abstract suspend fun deleteWarehouses()
}


/** El avance de la obra que se ve sin cobertura: el resumen de cada vía y la tira de las que se han traído. */
@Dao
abstract class ProgressDao {

    @Query("SELECT * FROM track_progress")
    abstract fun tracks(): Flow<List<TrackProgressEntity>>

    @Query("SELECT * FROM track_strip WHERE trackId = :trackId")
    abstract fun strip(trackId: Long): Flow<TrackStripEntity?>

    @Upsert abstract suspend fun saveStrip(strip: TrackStripEntity)

    /** Lo que da el servicio sustituye a lo de antes; la tira de una vía que ya no está se va con ella. */
    @Transaction
    open suspend fun replaceTracks(tracks: List<TrackProgressEntity>) {
        deleteTracks()
        tracks.chunked(500).forEach { upsertTracks(it) }
        deleteOrphanStrips()
    }

    @Upsert protected abstract suspend fun upsertTracks(rows: List<TrackProgressEntity>)
    @Query("DELETE FROM track_progress") protected abstract suspend fun deleteTracks()
    @Query("DELETE FROM track_strip WHERE trackId NOT IN (SELECT trackId FROM track_progress)") protected abstract suspend fun deleteOrphanStrips()
}
