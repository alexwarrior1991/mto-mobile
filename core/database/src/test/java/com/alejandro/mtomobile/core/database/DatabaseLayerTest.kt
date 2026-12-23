package com.alejandro.mtomobile.core.database

import androidx.room.Room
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
            WorkElementEntity(id, "PROFILE", id, track, 4, BigDecimal(kp), order, false, false, false, false, true)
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
        id = id, code = "PR-$id", reportDate = date, shift = "DAY", status = "DRAFT", teamId = "t-1", teamCode = "C1", teamName = null,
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
