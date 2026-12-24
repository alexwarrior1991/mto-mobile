package com.alejandro.mtomobile.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/** La base del dispositivo con SQLite de verdad (Robolectric): lo que decide una sentencia se prueba con la sentencia. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseLayerTest {

    private lateinit var database: MtoDatabase

    @Before
    fun open() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MtoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun close() = database.close()

    @Test
    fun aTeamComesBackWithItsListsAndADecimalWithEveryDigit() = runTest {
        val team = TeamEntity(
            id = "t-1", code = "C1", name = "Catenaria 1", active = true, executionPackageIds = listOf(4, 11),
            leader = PersonRef("p-1", "E-001", "Ana Ruiz", "ana.ruiz"), crew = listOf(PersonRef("p-2", fullName = "Luis")),
            vehicles = listOf(TeamVehicleRef("v-1", "V-01", main = true)), usernames = listOf("ana.ruiz"),
        )
        database.referenceDao().replaceTeams(listOf(team))
        assertEquals(listOf(team), database.referenceDao().teamsOnce())

        // numeric(19,6): 19 cifras, que un Double no guarda.
        val exact = BigDecimal("1234567890123.123456")
        database.reportDao().replaceDetail(detail("r-1", version = 1, quantity = exact))
        assertEquals(exact, database.reportDao().report("r-1").first()!!.entries.single().quantity)
    }

    @Test
    fun theElementsOfATrackComeInTheirPhysicalOrder() = runTest {
        fun element(id: String, order: Int?, kp: String, track: Long = 7) =
            WorkElementEntity(id, "PROFILE", id, track, 4, BigDecimal(kp), order, false, false, false, rigid = false, enabled = true)
        database.referenceDao().replaceElements(
            listOf(element("c", 3, "17525.5"), element("a", 1, "900"), element("b", 2, "10000"), element("otra", 1, "1", track = 8)),
        )
        assertEquals(listOf("a", "b", "c"), database.referenceDao().elementsOfTrack(7).first().map { it.id })

        // Lo que llega sustituye a lo que había: un elemento que ya no viene, se va.
        database.referenceDao().replaceElements(listOf(element("a", 1, "900")))
        assertEquals(1, database.referenceDao().counts().first().elements)
    }

    @Test
    fun theReportsComeNewestFirstAndTheScreenSeesEveryWrite() = runTest {
        database.reportDao().reports().test {
            assertEquals(emptyList<DailyReportEntity>(), awaitItem())
            database.reportDao().replaceSummaries(listOf(summary("r-1", "2026-12-20", 1), summary("r-2", "2026-12-22", 1)))
            assertEquals(listOf("r-2", "r-1"), awaitItem().map { it.id })
        }
    }

    @Test
    fun aNewHeaderKeepsTheStoredDetailAndSaysItIsStale() = runTest {
        val reports = database.reportDao()
        reports.replaceDetail(detail("r-1", version = 3))

        reports.replaceSummaries(listOf(summary("r-1", "2026-12-22", version = 4)))

        val stored = reports.storedVersions().single()
        assertEquals(4L, stored.version)
        assertEquals(3L, stored.detailVersion)
        // Sus líneas siguen ahí hasta que llegue el detalle nuevo: sin cobertura se ve lo último que se tuvo.
        assertEquals(1, reports.report("r-1").first()!!.entries.size)
    }

    @Test
    fun aReportWithSomethingUnsyncedIsNeitherReplacedNorRemovedAndALocalOneKeepsItsId() = runTest {
        val reports = database.reportDao()
        reports.replaceDetail(detail("r-1", version = 1))
        reports.replaceDetail(detail("r-2", version = 1))
        // Un parte creado aquí: su id es del dispositivo, y el del servicio llega después.
        reports.upsertReports(listOf(summary("local-1", "2026-12-21", version = 0).copy(serverId = null, code = "")))
        database.outboxDao().insert(PendingOperationEntity(reportId = "r-1", kind = "SAVE_NOTES", payload = "{}", idempotencyKey = "k-1", createdAt = 1))
        database.outboxDao().insert(PendingOperationEntity(reportId = "local-1", kind = "CREATE_REPORT", payload = "{}", idempotencyKey = "k-2", createdAt = 2))
        val unsynced = database.outboxDao().reportsWithOperations().toSet()
        assertEquals(setOf("r-1", "local-1"), unsynced)

        // El servicio ya no lista ninguno de los dos primeros, y trae el r-1 cambiado... que aquí tiene algo sin subir.
        reports.replaceSummaries(listOf(summary("r-1", "2026-12-22", version = 9).copy(notes = "del servicio")), keep = unsynced)

        val stored = reports.storedVersions().associateBy { it.id }
        assertEquals(setOf("r-1", "local-1"), stored.keys)
        assertEquals(1L, stored.getValue("r-1").version)
        assertNull(stored.getValue("local-1").serverId)

        // Creado en el servicio, el parte local se liga a su id de allí; desde entonces la lista lo reconoce por él.
        reports.bindToServer("local-1", serverId = "srv-7", code = "PR-000007", version = 1)
        database.outboxDao().delete(database.outboxDao().operationsOfOnce("local-1").single().id)
        reports.replaceSummaries(listOf(summary("srv-7", "2026-12-21", version = 2)), keep = setOf("r-1"))
        val bound = reports.storedVersions().single { it.serverId == "srv-7" }
        assertEquals("local-1", bound.id)
        assertEquals(2L, bound.version)

        // La cola cuenta por parte, y se va con su parte.
        database.outboxDao().markRejected(database.outboxDao().operationsOfOnce("r-1").single().id, "CON-001", "Otra persona guardó antes")
        assertEquals(listOf(ReportOutboxCount("r-1", pending = 0, rejected = 1)), database.outboxDao().countsByReport().first())
        assertTrue(database.outboxDao().reportsWithPending().isEmpty())
        reports.deleteReport("r-1")
        assertEquals(0, database.outboxDao().count().first())
    }

    /**
     * Desde la versión 2 hay trabajo sin sincronizar en el dispositivo: actualizar la aplicación no puede
     * perderlo. Una base de la versión 2, con un parte creado aquí y su cola, se abre con la de ahora.
     */
    @Test
    fun updatingTheApplicationKeepsWhatWasNotSyncedYet() = runTest {
        val name = "migration-test.db"
        val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MtoDatabase::class.java)
        helper.createDatabase(name, 2).use { old ->
            old.execSQL(
                """INSERT INTO daily_report (id, serverId, code, reportDate, shift, status, teamId, entryCount, peopleCount, version)
                   VALUES ('local-1', NULL, '', '2026-12-21', 'DAY', 'DRAFT', 't-1', 0, 0, 0)""",
            )
            old.execSQL(
                """INSERT INTO report_material (id, reportId, position, materialId, quantity, stockStatus)
                   VALUES ('m-1', 'local-1', 0, 'mat-1', '12.500000', 'PENDING')""",
            )
            old.execSQL(
                """INSERT INTO pending_operation (reportId, kind, payload, idempotencyKey, state, createdAt)
                   VALUES ('local-1', 'CREATE_REPORT', '{}', 'k-1', 'PENDING', 1)""",
            )
        }

        val current = Room.databaseBuilder(ApplicationProvider.getApplicationContext<android.content.Context>(), MtoDatabase::class.java, name)
            .allowMainThreadQueries().build()
        try {
            val report = current.reportDao().report("local-1").first()!!
            assertNull(report.report.serverId)
            assertEquals(BigDecimal("12.500000"), report.materials.single().quantity)
            assertNull(report.materials.single().pendingOperationId)
            assertEquals("k-1", current.outboxDao().operationsOfOnce("local-1").single().idempotencyKey)
            // Lo nuevo de la versión 3 está: el catálogo del almacén, vacío hasta la siguiente sincronización.
            assertEquals(0, current.stockDao().materialCount().first())
            // Y lo de la 9: la infraestructura de consulta, vacía hasta que se traiga.
            assertTrue(current.infraDao().counts().first().isEmpty())
        } finally {
            current.close()
        }
    }

    @Test
    fun aReportThatNoLongerComesGoesWithEverythingOfIts() = runTest {
        val reports = database.reportDao()
        reports.replaceDetail(detail("r-1", version = 1))
        reports.replaceDetail(detail("r-2", version = 1))

        reports.replaceSummaries(listOf(summary("r-2", "2026-12-22", 1)))

        assertNull(reports.report("r-1").first())
        assertEquals(1, database.query("SELECT * FROM report_entry", null).use { it.count })
        assertEquals(1, database.query("SELECT * FROM report_person", null).use { it.count })
    }

    @Test
    fun aDetailReplacesTheListsOfItsReportAndOnlyThose() = runTest {
        val reports = database.reportDao()
        reports.replaceDetail(detail("r-1", version = 1))
        reports.replaceDetail(detail("r-2", version = 1))

        reports.replaceDetail(detail("r-1", version = 2).copy(entries = emptyList(), people = emptyList()))

        assertTrue(reports.report("r-1").first()!!.entries.isEmpty())
        assertEquals(1, reports.report("r-2").first()!!.entries.size)
    }

    @Test
    fun aFailureIsNotedWithoutLosingWhenItLastWentWell() = runTest {
        val dao = database.syncStateDao()
        dao.saveError("production", "http-500")
        assertEquals(SyncStateEntity("production", null, "http-500"), dao.state("production").first())

        dao.save(SyncStateEntity("production", 1_000, null))
        dao.saveError("production", "PRG-001")
        assertEquals(SyncStateEntity("production", 1_000, "PRG-001"), dao.state("production").first())
    }

    @Test
    fun theDataOfOnePersonIsWipedWhenAnotherComesIn() = runTest {
        val owner = LocalDataOwner(database, Dispatchers.Unconfined)
        assertFalse(owner.claim("u-1"))
        database.reportDao().replaceSummaries(listOf(summary("r-1", "2026-12-22", 1)))

        // La misma persona: nada se toca.
        assertFalse(owner.claim("u-1"))
        assertEquals(1, database.referenceDao().counts().first().reports)

        assertTrue(owner.claim("u-2"))
        assertEquals(0, database.referenceDao().counts().first().reports)
        assertEquals("u-2", database.syncStateDao().owner())

        owner.clear()
        assertNull(database.syncStateDao().owner())
    }

    private fun summary(id: String, date: String, version: Long) = DailyReportEntity(
        id = id, serverId = id, code = "PR-$id", reportDate = date, shift = "DAY", status = "DRAFT", teamId = "t-1", teamCode = "C1", teamName = null,
        executionPackageId = 4, notes = null, incidents = null, personHours = null, entryCount = 1, peopleCount = 1,
        rejectionReason = null, submittedBy = null, approvedBy = null, version = version, detailVersion = null,
    )

    private fun detail(id: String, version: Long, quantity: BigDecimal = BigDecimal.ONE) = ReportWithDetail(
        report = summary(id, "2026-12-22", version).copy(detailVersion = version),
        people = listOf(ReportPersonEntity(id, "p-1", "E-001", "Ana Ruiz", "ana.ruiz", "LEADER", BigDecimal("8"))),
        vehicles = listOf(ReportVehicleEntity(id, "v-1", "V-01", "Dresina")),
        entries = listOf(
            ReportEntryEntity("e-$id", id, 0, "POLE", "Poste", "UNIT", "el-1", "PROFILE", "P-12", BigDecimal("17525"), null, null, 7, quantity, null, null, null, null),
        ),
        materials = emptyList(),
    )
}
