package com.alejandro.mtomobile.feature.production

import com.alejandro.mtomobile.feature.production.model.CellState
import com.alejandro.mtomobile.feature.production.remote.RejectBody
import com.alejandro.mtomobile.feature.production.ui.percent
import com.alejandro.mtomobile.feature.production.model.MaterialOption
import com.alejandro.mtomobile.feature.production.model.Option
import com.alejandro.mtomobile.feature.production.model.PersonRole
import com.alejandro.mtomobile.feature.production.remote.AddMaterialBody
import com.alejandro.mtomobile.feature.production.remote.ReplacePeopleBody
import com.alejandro.mtomobile.feature.production.remote.ReplaceVehiclesBody
import com.alejandro.mtomobile.core.network.StockApi
import com.alejandro.mtomobile.feature.production.ui.AddMaterialUiState
import com.alejandro.mtomobile.feature.production.ui.AddMaterialViewModel
import com.alejandro.mtomobile.feature.production.ui.MaterialProblem
import com.alejandro.mtomobile.feature.production.ui.PeopleProblem
import com.alejandro.mtomobile.feature.production.ui.PersonRow
import com.alejandro.mtomobile.feature.production.ui.ReportPeopleViewModel
import com.alejandro.mtomobile.feature.production.data.LocalRuleException
import com.alejandro.mtomobile.feature.production.data.ProductionOutbox
import com.alejandro.mtomobile.feature.production.data.PushOutcome
import com.alejandro.mtomobile.feature.production.data.PushRequester
import com.alejandro.mtomobile.feature.production.model.ChangeKind
import com.alejandro.mtomobile.feature.production.model.PackageOption
import com.alejandro.mtomobile.feature.production.model.ProgressRules
import com.alejandro.mtomobile.feature.production.model.TrackOption
import com.alejandro.mtomobile.feature.production.remote.AddEntriesBody
import com.alejandro.mtomobile.feature.production.remote.CreateReportBody
import com.alejandro.mtomobile.feature.production.ui.AddEntriesUiState
import com.alejandro.mtomobile.feature.production.ui.AddEntriesViewModel
import com.alejandro.mtomobile.feature.production.ui.EntryFormProblem
import kotlinx.serialization.json.Json
import java.time.LocalDate
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.TokenSet
import com.alejandro.mtomobile.core.auth.oidc.OidcClient
import com.alejandro.mtomobile.core.auth.oidc.PendingAuthorization
import com.alejandro.mtomobile.core.auth.oidc.TokenResult
import com.alejandro.mtomobile.core.auth.store.TokenStore
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.core.database.MtoDatabase
import com.alejandro.mtomobile.core.network.ApiConfig
import com.alejandro.mtomobile.core.network.ApiErrorInterceptor
import com.alejandro.mtomobile.core.network.BearerInterceptor
import com.alejandro.mtomobile.core.network.CorrelationIdInterceptor
import com.alejandro.mtomobile.core.network.NetworkModule
import com.alejandro.mtomobile.feature.production.data.ProductionRepository
import com.alejandro.mtomobile.feature.production.data.ProductionSynchronizer
import com.alejandro.mtomobile.feature.production.data.SyncOutcome
import com.alejandro.mtomobile.feature.production.model.EntryTarget
import com.alejandro.mtomobile.feature.production.model.MaterialStatus
import com.alejandro.mtomobile.feature.production.model.ReportStatus
import com.alejandro.mtomobile.feature.production.model.WorkShift
import com.alejandro.mtomobile.feature.production.model.formatKp
import com.alejandro.mtomobile.feature.production.model.formatQuantity
import com.alejandro.mtomobile.feature.production.remote.ConfigurationApi
import com.alejandro.mtomobile.feature.production.remote.ProductionApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Producción de punta a punta en JVM: Retrofit y los interceptores reales contra un gateway simulado, y la
 * base de verdad (Robolectric). Lo que se comprueba es lo que queda en el dispositivo y lo que se pidió.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProductionLayerTest {

    private val now = Instant.parse("2026-12-22T20:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = MockWebServer()
    private val gateway = Gateway()
    private lateinit var database: MtoDatabase
    private lateinit var outbox: ProductionOutbox
    private lateinit var repository: ProductionRepository
    private var pushRequests = 0

    @Before
    fun start() {
        server.dispatcher = gateway
        server.start()
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MtoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun stop() {
        server.close()
        database.close()
        scope.cancel()
    }

    // ---- lo que se dice

    @Test
    fun aKpIsSaidInKilometresPlusMetresLikeTheOtherApplications() {
        assertEquals("17+525", formatKp(BigDecimal("17525")))
        assertEquals("68+205.5", formatKp(BigDecimal("68205.500")))
        assertEquals("0+007", formatKp(BigDecimal("7")))
        assertEquals("-0+077.96", formatKp(BigDecimal("-77.96")))
        assertEquals("", formatKp(null))
        assertEquals("12.5", formatQuantity(BigDecimal("12.500000")))
        assertEquals("1200", formatQuantity(BigDecimal("1200.000000")))
    }

    // ---- la sincronización

    @Test
    fun whoIsInATeamBringsWhatIsOfTheirTeamsAndNothingElse() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")

        assertEquals(SyncOutcome.Success, sync.sync())

        val reference = database.referenceDao()
        // Los equipos se guardan todos; lo demás, de los paquetes de los suyos (el 4), no del 11.
        assertEquals(2, reference.teamsOnce().size)
        assertEquals(listOf("el-1", "el-2", "el-3"), reference.elementsOfTrack(7).first().map { it.id })
        assertEquals(listOf("wr-1"), reference.wireRunsOfTrack(7).first().map { it.id })
        assertTrue(reference.wireRunsOfTrack(9).first().isEmpty())
        assertEquals(listOf("POLE", "WIRING"), reference.activities().first().map { it.code })
        assertEquals(listOf("V-01"), reference.activeVehicles().first().map { it.code })
        assertEquals("VIA 1", reference.tracks().first().single { it.id == 7L }.name)

        // Los elementos se piden por paquete y página a página; los partes, por su equipo y desde hace 30 días.
        assertEquals(listOf("4:0", "4:1"), gateway.requested("/api/production/elements") { "${it.queryParameter("executionPackageId")}:${it.queryParameter("page")}" })
        assertEquals(listOf("t-1:2026-11-22"), gateway.requested("/api/production/daily-reports") { "${it.queryParameter("teamId")}:${it.queryParameter("from")}" })
        assertEquals(now.toEpochMilli(), database.syncStateDao().state("production").first()!!.lastSyncedAt)
    }

    @Test
    fun whoIsInNoTeamBringsEveryTeam() = runBlocking {
        assertEquals(SyncOutcome.Success, synchronizer(username = "encargado").sync())

        assertEquals(setOf("4", "11"), gateway.requested("/api/production/elements") { it.queryParameter("executionPackageId")!! }.toSet())
        assertEquals(listOf("null"), gateway.requested("/api/production/daily-reports") { it.queryParameter("teamId").toString() })
        assertEquals(listOf("wr-2"), database.referenceDao().wireRunsOfTrack(9).first().map { it.id })
    }

    @Test
    fun theReportIsReadFromTheDeviceWithItsNamesAndEveryDigit() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")
        sync.sync()

        val summary = repository.reports.first().single()
        assertEquals("PR-000012", summary.code)
        assertEquals(ReportStatus.DRAFT, summary.status)
        assertEquals(WorkShift.NIGHT, summary.shift)
        assertEquals("C1 · Catenaria 1", summary.teamLabel)

        val report = repository.report("r-1").first()!!
        assertTrue(report.detailLoaded)
        assertEquals("EP4", report.packageLabel)
        assertEquals(listOf("Ana Ruiz", "Luis Gil"), report.people.map { it.name })
        assertEquals(listOf("V-01 · Dresina"), report.vehicles)

        val (onPole, onWireRun) = report.entries
        assertEquals(EntryTarget.Element("PROFILE", "P-12", BigDecimal("17525.000")), onPole.target)
        assertEquals("VIA 1", onPole.trackLabel)
        assertFalse(onPole.inMetres)
        assertEquals("Falta la cimentacion", onPole.warning)
        assertEquals(EntryTarget.WireRun("C-01", BigDecimal("17000.000"), BigDecimal("17400.000")), onWireRun.target)
        assertTrue(onWireRun.inMetres)
        // Una cantidad de 19 cifras llega y se guarda exacta.
        assertEquals(BigDecimal("1234567890123.123456"), onWireRun.quantity)

        val material = report.materials.single()
        assertEquals("M-01 · Pendola", material.label)
        assertEquals(MaterialStatus.REJECTED, material.status)
        assertEquals("STK-001: sin existencias", material.error)

        assertEquals(1, repository.syncStatus.first().reports)
    }

    @Test
    fun theDetailIsOnlyAskedAgainWhenTheReportChanged() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")
        sync.sync()
        sync.sync()
        assertEquals(1, gateway.requested("/api/production/daily-reports/r-1") { "x" }.size)

        gateway.reportVersion = 8
        sync.sync()
        assertEquals(2, gateway.requested("/api/production/daily-reports/r-1") { "x" }.size)
        assertEquals(8L, database.reportDao().storedVersions().single().detailVersion)
    }

    @Test
    fun aDraftDeletedInTheServiceGoesFromTheDevice() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")
        sync.sync()

        gateway.reports = false
        assertEquals(SyncOutcome.Success, sync.sync())

        assertTrue(database.reportDao().storedVersions().isEmpty())
    }

    @Test
    fun withoutCoverageWhatIsOnTheDeviceStays() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")
        sync.sync()
        val url = server.url("/")
        server.close()

        assertEquals(SyncOutcome.Offline, sync.sync())

        assertEquals(1, database.reportDao().storedVersions().size)
        assertEquals(3, database.referenceDao().counts().first().elements)
        // No es un error que haya que enseñar: sigue valiendo la fecha de la última vez.
        val state = database.syncStateDao().state("production").first()!!
        assertEquals(now.toEpochMilli(), state.lastSyncedAt)
        assertNull(state.lastError)
        assertTrue(url.port > 0)
    }

    @Test
    fun aServiceThatSaysNoIsNotedAndNothingIsLost() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")
        sync.sync()

        gateway.failElements = true
        assertEquals(SyncOutcome.Failed("APP-500"), sync.sync())

        assertEquals(3, database.referenceDao().counts().first().elements)
        assertEquals("APP-500", database.syncStateDao().state("production").first()!!.lastError)
    }

    @Test
    fun withoutConfigReadTheTrackIsSaidByItsId() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz", configRead = false)
        assertEquals(SyncOutcome.Success, sync.sync())

        assertTrue(gateway.requested("/api/configuration/tracks/filter") { "x" }.isEmpty())
        assertEquals("#7", repository.report("r-1").first()!!.entries.first().trackLabel)
    }

    @Test
    fun withoutProductionReadNothingIsAsked() = runBlocking {
        assertEquals(SyncOutcome.NotAllowed, synchronizer(username = "ana.ruiz", productionRead = false).sync())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun anotherPersonOnTheDeviceDoesNotSeeTheDataOfThePreviousOne() = runBlocking {
        synchronizer(username = "ana.ruiz", userId = "u-1").sync()
        gateway.reports = false

        synchronizer(username = "encargado", userId = "u-2").sync()

        assertTrue(database.reportDao().storedVersions().isEmpty())
        assertEquals("u-2", database.syncStateDao().owner())
    }

    // ---- escribir sin cobertura

    @Test
    fun aReportWrittenWithoutCoverageIsSeenAtOnceAndReachesTheServiceOnce() = runBlocking {
        synchronizer(username = "ana.ruiz").sync()
        gateway.down = true

        val id = repository.createReport("t-1", 4, LocalDate.parse("2026-12-21"), WorkShift.DAY)
        repository.addElementEntries(id, "POLE", listOf("el-1", "el-2"), " Macizos ")
        repository.addWireRunEntry(id, "WIRING", "wr-1", metres = null, fromKp = BigDecimal("17000"), toKp = BigDecimal("17100.5"), notes = null)

        // Sin haber hablado con nadie, la ficha ya lo enseña: la dotación y el vehículo de su equipo, y sus líneas.
        val local = repository.report(id).first()!!
        assertEquals("", local.summary.code)
        assertEquals(ReportStatus.DRAFT, local.summary.status)
        assertTrue(local.editable)
        assertEquals(listOf("Ana Ruiz", "Luis Gil"), local.people.map { it.name })
        assertEquals(listOf("V-01 · Dresina"), local.vehicles)
        assertEquals(3, local.entries.size)
        assertTrue(local.entries.all { it.pending })
        // Con el tramo dicho y sin metros, los metros son su distancia.
        assertEquals(0, BigDecimal("100.5").compareTo(local.entries.last().quantity))
        assertEquals(3, local.summary.pending)
        assertEquals(3, repository.reports.first().single { it.id == id }.pending)
        assertEquals(3, pushRequests)

        // Sin cobertura no sale nada, y nada se pierde.
        assertEquals(PushOutcome.OFFLINE, outbox.push())
        assertEquals(3, database.outboxDao().count().first())

        // Vuelve la cobertura, pero la respuesta de crear el parte se pierde: el servicio lo creó y aquí no se sabe.
        gateway.down = false
        gateway.loseAnswerOf = "/daily-reports"
        assertEquals(PushOutcome.OFFLINE, outbox.push())
        assertEquals(PushOutcome.DONE, outbox.push())

        // La creación viajó dos veces con la misma clave, y cada escritura con la suya.
        val creations = gateway.written("POST", "/daily-reports")
        assertEquals(2, creations.size)
        assertEquals(1, creations.map { it.key }.distinct().size)
        val entryWrites = gateway.written("POST", "/r-new/entries")
        assertEquals(2, entryWrites.size)
        assertEquals(3, (creations + entryWrites).map { it.key }.distinct().size)
        assertTrue(entryWrites.first().body.contains(""""elementIds":["el-1","el-2"]"""))
        assertTrue(entryWrites.first().body.contains(""""notes":"Macizos""""))
        assertTrue(entryWrites.last().body.contains(""""fromKp":17000"""))
        assertEquals(3, gateway.newEntries.size)

        // El parte es el mismo en el dispositivo (su id no cambia), ya con lo del servicio: su código, sus líneas y su aviso.
        val synced = repository.report(id).first()!!
        assertEquals("PR-000099", synced.summary.code)
        assertEquals(0, synced.summary.pending)
        assertEquals(listOf("srv-1", "srv-2", "srv-3"), synced.entries.map { it.id })
        assertTrue(synced.entries.none { it.pending })
        assertEquals("Falta el sustentador", synced.entries.last().warning)

        // Enviar: la respuesta se pierde otra vez. El reintento es un 409 (ya no es un borrador), que aquí es «ya está hecho».
        repository.submit(id)
        assertTrue(repository.report(id).first()!!.submitting)
        gateway.loseAnswerOf = "/submit"
        assertEquals(PushOutcome.OFFLINE, outbox.push())
        assertEquals(PushOutcome.DONE, outbox.push())
        assertEquals(2, gateway.written("POST", "/submit").size)
        val submitted = repository.report(id).first()!!
        assertEquals(ReportStatus.SUBMITTED, submitted.summary.status)
        assertFalse(submitted.editable)
        assertEquals(0, database.outboxDao().count().first())

        // Y una sincronización entera no lo duplica ni lo pierde.
        assertEquals(SyncOutcome.Success, synchronizer(username = "ana.ruiz").sync())
        assertEquals(setOf(id, "r-1"), repository.reports.first().map { it.id }.toSet())
    }

    @Test
    fun whatTheServiceRefusesStaysWithItsReasonAndTheRestGoesOn() = runBlocking {
        synchronizer(username = "ana.ruiz").sync()
        gateway.refuseActivity = "POLE"

        val id = repository.createReport("t-1", 4, LocalDate.parse("2026-12-21"), WorkShift.DAY)
        repository.addElementEntries(id, "POLE", listOf("el-1"), null)
        repository.addWireRunEntry(id, "WIRING", "wr-1", metres = BigDecimal("50"), fromKp = null, toKp = null, notes = null)
        repository.submit(id)
        assertEquals(PushOutcome.DONE, outbox.push())

        // El poste quedó rechazado con su motivo; el tendido salió; y el parte no se ha enviado sin lo que la persona cree que lleva.
        val report = repository.report(id).first()!!
        val problem = report.problems.single()
        assertEquals(ChangeKind.ADD_ENTRIES, problem.kind)
        assertEquals("PRG-001", problem.code)
        assertEquals("El elemento ya tiene hecha esa actividad", problem.message)
        assertEquals(1, report.summary.rejected)
        assertEquals(1, gateway.newEntries.size)
        assertTrue(gateway.written("POST", "/submit").isEmpty())
        assertEquals(listOf(true, false), report.entries.map { it.pending })

        // No se reintenta solo: otra pasada no lo vuelve a mandar.
        outbox.push()
        assertEquals(2, gateway.written("POST", "/r-new/entries").size)

        // Reintentarlo a mano lo manda otra vez, con la misma clave.
        repository.retry(problem.operationId)
        outbox.push()
        val poleWrites = gateway.written("POST", "/r-new/entries").filter { it.body.contains("POLE") }
        assertEquals(2, poleWrites.size)
        assertEquals(1, poleWrites.map { it.key }.distinct().size)

        // Descartado, su línea desaparece y el envío sigue su camino.
        repository.discard(repository.report(id).first()!!.problems.single().operationId)
        outbox.push()
        val after = repository.report(id).first()!!
        assertTrue(after.problems.isEmpty())
        assertEquals(1, after.entries.size)
        assertEquals(ReportStatus.SUBMITTED, after.summary.status)
    }

    @Test
    fun whatNeverLeftTheDeviceIsUndoneWithoutTravelling() = runBlocking {
        synchronizer(username = "ana.ruiz").sync()
        gateway.down = true

        val id = repository.createReport("t-1", 4, LocalDate.parse("2026-12-21"), WorkShift.NIGHT)
        // Las notas de un parte que aún no existe en el servicio nacen con él: no son otra operación.
        repository.saveNotes(id, " Lluvia ", "")
        repository.addElementEntries(id, "POLE", listOf("el-1", "el-2"), null)
        repository.addWireRunEntry(id, "WIRING", "wr-1", metres = BigDecimal("10"), fromKp = null, toKp = null, notes = null)
        val entries = repository.report(id).first()!!.entries
        repository.removeEntry(id, entries[0].id)
        repository.removeEntry(id, entries[2].id)
        assertEquals(2, database.outboxDao().count().first())

        gateway.down = false
        assertEquals(PushOutcome.DONE, outbox.push())
        assertTrue(gateway.written("POST", "/daily-reports").single().body.contains(""""notes":"Lluvia""""))
        assertEquals("NIGHT", gateway.created!!.shift)
        val only = gateway.written("POST", "/r-new/entries").single()
        assertTrue(only.body.contains(""""elementIds":["el-2"]"""))
        assertTrue(gateway.written("DELETE", "").isEmpty())
        assertTrue(gateway.written("PATCH", "").isEmpty())

        // Lo que ya está en el servicio sí viaja: quitar una línea es un borrado, y unas notas, un parche con la versión leída.
        repository.removeEntry(id, "srv-1")
        repository.saveNotes(id, "Sin lluvia", "")
        repository.saveNotes(id, "Despejado", "")
        assertEquals(PushOutcome.DONE, outbox.push())
        assertEquals("/api/production/daily-reports/r-new/entries/srv-1", gateway.written("DELETE", "srv-1").single().path)
        val patch = gateway.written("PATCH", "/r-new").single()
        assertTrue(patch.body.contains(""""notes":"Despejado""""))
        assertTrue(patch.body.contains(""""incidents":null"""))
        assertTrue(patch.body.contains(""""version":"""))
        val synced = repository.report(id).first()!!
        assertEquals("Despejado", synced.notes)
        assertTrue(synced.entries.isEmpty())

        // Descartar la creación de un parte que el servicio no tiene se lo lleva entero.
        gateway.down = true
        val other = repository.createReport("t-1", 4, LocalDate.parse("2026-12-20"), WorkShift.DAY)
        repository.discard(database.outboxDao().operationsOfOnce(other).single().id)
        assertNull(repository.report(other).first())
    }

    @Test
    fun aSyncDoesNotStepOnAReportWithSomethingUnsynced() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")
        sync.sync()

        // Sin cobertura la sincronización no baja nada: primero tiene que subir.
        gateway.down = true
        repository.saveNotes("r-1", "Mías", "")
        assertEquals(SyncOutcome.Offline, sync.sync())
        assertEquals("Mías", repository.report("r-1").first()!!.notes)

        // El servicio rechaza las notas (otra persona guardó antes). Lo escrito sigue a la vista aunque el parte haya cambiado allí.
        gateway.down = false
        gateway.refuseNotes = true
        gateway.reportVersion = 8
        assertEquals(SyncOutcome.Success, sync.sync())
        val kept = repository.report("r-1").first()!!
        assertEquals("Mías", kept.notes)
        assertEquals("CON-001", kept.problems.single().code)

        // Descartado el cambio, la siguiente sincronización trae lo del servicio.
        outbox.discard(kept.problems.single().operationId)
        assertEquals(SyncOutcome.Success, sync.sync())
        assertEquals("Sin novedad", repository.report("r-1").first()!!.notes)
    }

    @Test
    fun onlyWhatTheServiceWillAcceptIsOffered() = runBlocking {
        synchronizer(username = "ana.ruiz").sync()

        // Sus equipos, con sus paquetes; con cobertura o sin ella.
        val team = repository.teamOptions.first().single()
        assertEquals("C1 · Catenaria 1", team.label)
        assertEquals(listOf(PackageOption(4, "EP4")), team.packages)
        assertTrue(repository.canWrite.first())
        assertEquals(listOf(TrackOption(7, "VIA 1")), repository.trackOptions(4).first())

        // El P-12 ya tiene el poste en un parte del dispositivo: no se ofrece otra vez.
        assertEquals(listOf("P-10", "P-11"), repository.elementOptions(7, "POLE").first().map { it.code })
        assertEquals(listOf("C-01"), repository.wireRunOptions(7, "WIRING").first().map { it.code })
        assertEquals(listOf(false, true), repository.activityOptions.first().map { it.onWireRuns })

        // Un equipo, una fecha y un turno: un solo parte. Se dice antes de guardar nada.
        val refused = runCatching { repository.createReport("t-1", 4, LocalDate.parse("2026-12-22"), WorkShift.NIGHT) }.exceptionOrNull()
        assertEquals(LocalRuleException.Rule.DUPLICATE_REPORT, (refused as LocalRuleException).rule)
        assertEquals(0, database.outboxDao().count().first())

        // Las reglas copiadas del servicio.
        assertTrue(ProgressRules.admits("WITH_FOUNDATION", hasFoundation = true, hasAnchorage = false, hasPortal = false, anchorageCodes = null, rigid = false))
        assertFalse(ProgressRules.admits("WITH_PORTAL", hasFoundation = true, hasAnchorage = true, hasPortal = false, anchorageCodes = null, rigid = false))
        assertFalse(ProgressRules.admits("CONVENTIONAL", hasFoundation = false, hasAnchorage = false, hasPortal = false, anchorageCodes = null, rigid = true))
        assertTrue(ProgressRules.admits("ALGO_NUEVO", hasFoundation = false, hasAnchorage = false, hasPortal = false, anchorageCodes = null, rigid = false))
        assertTrue(ProgressRules.isCatenaryTermination("TX | AN2CW"))
        assertTrue(ProgressRules.isCatenaryTermination("cp1"))
        assertFalse(ProgressRules.isCatenaryTermination("AN-FEEDER, X"))
        assertFalse(ProgressRules.isCatenaryTermination(null))
        assertTrue(ProgressRules.appliesToWireRun(listOf("FLEXIBLE"), null))
        assertFalse(ProgressRules.appliesToWireRun(listOf("RIGID"), "FLEXIBLE"))
        assertTrue(ProgressRules.appliesToWireRun(emptyList(), "FEEDER"))
    }

    @Test
    fun theProgressFormSaysWhatIsMissingBeforeSavingAnything() {
        fun form(metres: String = "", from: String = "", to: String = "", run: String? = "wr-1") =
            AddEntriesViewModel.wireRunProblem(AddEntriesUiState(wireRunId = run, metres = metres, fromKp = from, toKp = to))

        assertEquals(EntryFormProblem.NO_WIRE_RUN, form(run = null))
        assertEquals(EntryFormProblem.NO_METRES, form())
        assertNull(form(metres = "12,5"))
        assertNull(form(metres = "400.125"))
        assertEquals(EntryFormProblem.BAD_METRES, form(metres = "0"))
        assertEquals(EntryFormProblem.BAD_METRES, form(metres = "-3"))
        assertEquals(EntryFormProblem.BAD_METRES, form(metres = "1.2345"))
        assertEquals(EntryFormProblem.BAD_METRES, form(metres = "doce"))
        assertEquals(EntryFormProblem.BAD_METRES, form(metres = "1234567890"))
        assertEquals(EntryFormProblem.HALF_STRETCH, form(metres = "10", from = "100"))
        assertEquals(EntryFormProblem.SAME_KP, form(from = "100", to = "100.0"))
        assertEquals(EntryFormProblem.BAD_KP, form(from = "1e3", to = "200"))
        // Con el tramo dicho los metros pueden ir vacíos, y un KP puede ser negativo.
        assertNull(form(from = "-77.96", to = "120"))
        assertEquals(BigDecimal("12.5"), ProgressRules.parseDecimal(" 12,5 "))
        assertNull(ProgressRules.parseDecimal("1e3"))
    }

    @Test
    fun whoWorkedTheVehiclesAndTheMaterialAreWrittenWithoutCoverageToo() = runBlocking {
        synchronizer(username = "ana.ruiz").sync()

        // El catálogo del almacén se trajo entero, página a página y con su orden, para elegir sin cobertura.
        assertEquals(listOf("0", "1"), gateway.requested("/api/stock/materials") { it.queryParameter("page")!! })
        assertEquals(listOf("code,asc", "id,asc"), gateway.requests.first { it.encodedPath == "/api/stock/materials" }.queryParameterValues("sort"))
        assertEquals(listOf("HC-107 · Hilo de contacto"), repository.materialOptions("hilo").first().map { it.label })
        assertEquals(3, repository.materialOptions("").first().size)
        assertEquals(listOf(Option("w-1", "ALM-1 · Almacen de obra")), repository.warehouseOptions.first())
        assertTrue(repository.canAddMaterial.first())
        // Quien puede entrar en un parte: todo el que figura en un equipo activo, también de otro equipo.
        assertEquals(listOf("Ana Ruiz", "Luis Gil", "Otro"), repository.personOptions.first().map { it.label })
        assertEquals(listOf(Option("v-1", "V-01 · Dresina")), repository.vehicleOptions.first())

        gateway.down = true
        val id = repository.createReport("t-1", 4, LocalDate.parse("2026-12-21"), WorkShift.DAY)
        // Dos ediciones seguidas de la lista son una sola operación: viaja la última.
        repository.replacePeople(id, listOf("p-1" to BigDecimal("8"), "p-2" to BigDecimal("4.5")))
        repository.replacePeople(id, listOf("p-1" to BigDecimal("9.25"), "p-9" to BigDecimal("3")))
        repository.replaceVehicles(id, emptyList())
        repository.addMaterial(id, "mat-3", "w-1", BigDecimal("1234567890123.123456"), " Tendido ")
        repository.addMaterial(id, "mat-1", "w-1", BigDecimal("2"), null)

        val local = repository.report(id).first()!!
        assertEquals(listOf("Ana Ruiz" to PersonRole.LEADER, "Otro" to PersonRole.REINFORCEMENT), local.people.map { it.name to it.role })
        assertEquals(2, local.summary.peopleCount)
        assertEquals(0, BigDecimal("12.25").compareTo(local.summary.personHours))
        assertTrue(local.vehicles.isEmpty())
        assertEquals(listOf("HC-107 · Hilo de contacto", "M-01 · Pendola"), local.materials.map { it.label })
        assertTrue(local.materials.all { it.pending && it.removable && it.status == MaterialStatus.PENDING })
        // Una línea de material que no ha salido del dispositivo se quita sin que viaje nada.
        repository.removeMaterial(id, local.materials.last().id)
        assertEquals(4, database.outboxDao().count().first())

        gateway.down = false
        gateway.loseAnswerOf = "/materials"
        assertEquals(PushOutcome.OFFLINE, outbox.push())
        assertEquals(PushOutcome.DONE, outbox.push())

        val people = gateway.written("PUT", "/r-new/people").single()
        assertTrue(people.body.contains("""{"personId":"p-1","hours":9.25},{"personId":"p-9","hours":3}"""))
        assertNull(people.key)
        assertEquals("""{"vehicleIds":[]}""", gateway.written("PUT", "/r-new/vehicles").single().body)
        // El material viajó dos veces con la misma clave (su respuesta se perdió) y el servicio lo apuntó una; con todas sus cifras.
        val materials = gateway.written("POST", "/r-new/materials")
        assertEquals(2, materials.size)
        assertEquals(1, materials.map { it.key }.distinct().size)
        assertTrue(materials.first().body.contains(""""quantity":1234567890123.123456"""))
        assertTrue(materials.first().body.contains(""""notes":"Tendido""""))
        assertEquals(1, gateway.newMaterials.size)

        // Ya con lo del servicio: la línea tiene su id, y quitarla ahora sí es un borrado allí.
        val synced = repository.report(id).first()!!
        assertEquals(listOf("mat-line-1"), synced.materials.map { it.id })
        assertFalse(synced.materials.single().pending)
        assertEquals(0, BigDecimal("1234567890123.123456").compareTo(synced.materials.single().quantity))
        repository.removeMaterial(id, "mat-line-1")
        assertEquals(PushOutcome.DONE, outbox.push())
        assertEquals("/api/production/daily-reports/r-new/materials/mat-line-1", gateway.written("DELETE", "mat-line-1").single().path)
        assertTrue(repository.report(id).first()!!.materials.isEmpty())

        // Lo que el dispositivo sabe que no vale se dice antes de guardar; lo que rechaza el servicio queda con su motivo.
        fun rule(block: suspend () -> Unit) = (runCatching { runBlocking { block() } }.exceptionOrNull() as LocalRuleException).rule
        assertEquals(LocalRuleException.Rule.NO_PEOPLE, rule { repository.replacePeople(id, emptyList()) })
        assertEquals(LocalRuleException.Rule.UNKNOWN_PERSON, rule { repository.replacePeople(id, listOf("nadie" to BigDecimal.ONE)) })
        assertEquals(LocalRuleException.Rule.TOO_MANY_VEHICLES, rule { repository.replaceVehicles(id, (1..21).map { "v-$it" }) })
        assertEquals(LocalRuleException.Rule.UNKNOWN_MATERIAL, rule { repository.addMaterial(id, "no-existe", "w-1", BigDecimal.ONE, null) })
        // El material del parte r-1 fue rechazado por el almacén: se puede quitar. Uno que salió, no.
        assertTrue(repository.report("r-1").first()!!.materials.single().removable)

        gateway.refusePeople = true
        repository.replacePeople(id, listOf("p-1" to BigDecimal("8")))
        assertEquals(PushOutcome.DONE, outbox.push())
        val problem = repository.report(id).first()!!.problems.single()
        assertEquals(ChangeKind.REPLACE_PEOPLE, problem.kind)
        assertEquals("VAL-001", problem.code)
    }

    @Test
    fun withoutStockReadTheCatalogueIsNotAskedAndMaterialIsNotOffered() = runBlocking {
        synchronizer(username = "ana.ruiz", stockRead = false).sync()

        assertTrue(gateway.requested("/api/stock/materials") { "x" }.isEmpty())
        assertFalse(repository.canAddMaterial.first())
        assertTrue(repository.canWrite.first())
    }

    @Test
    fun theFormsOfAReportSayWhatIsWrongBeforeSaving() {
        fun people(vararg hours: String) = ReportPeopleViewModel.problemOf(hours.mapIndexed { i, h -> PersonRow("p-$i", "P$i", h) })
        assertEquals(PeopleProblem.EMPTY, people())
        assertNull(people("8", "0", "24", "7,5", "0.25"))
        assertEquals(PeopleProblem.BAD_HOURS, people("8", "24.5"))
        assertEquals(PeopleProblem.BAD_HOURS, people("-1"))
        assertEquals(PeopleProblem.BAD_HOURS, people("1.234"))
        assertEquals(PeopleProblem.BAD_HOURS, people(""))

        val material = MaterialOption("mat-1", "M-01 · Pendola", "ud")
        fun form(quantity: String, chosen: MaterialOption? = material, warehouse: String? = "w-1") =
            AddMaterialViewModel.problemOf(AddMaterialUiState(material = chosen, warehouseId = warehouse, quantity = quantity))
        assertEquals(MaterialProblem.NO_MATERIAL, form("1", chosen = null))
        assertEquals(MaterialProblem.NO_WAREHOUSE, form("1", warehouse = null))
        assertNull(form("1234567890123,123456"))
        assertEquals(MaterialProblem.BAD_QUANTITY, form("0"))
        assertEquals(MaterialProblem.BAD_QUANTITY, form("1.1234567"))
        assertEquals(MaterialProblem.BAD_QUANTITY, form("12345678901234"))
        assertEquals(MaterialProblem.BAD_QUANTITY, form(""))
    }

    // ---- el avance y la revisión

    @Test
    fun theProgressOfATrackIsSeenWithoutCoverageAsTheServiceGaveIt() = runBlocking {
        val sync = synchronizer(username = "ana.ruiz")
        sync.sync()

        // El resumen de sus vías, con las actividades en su orden y por su nombre; una que no se conoce, por su código y al final.
        val track = repository.trackProgress.first().single()
        assertEquals("VIA 1", track.label)
        assertEquals("EP4", track.packageLabel)
        assertEquals("45 %", percent(track.ratio))
        assertEquals(listOf("Poste", "Tendido", "NUEVA"), track.activities.map { it.name })
        assertEquals(listOf(false, true, false), track.activities.map { it.inMetres })

        // Quien figura en un equipo se lleva también la tira de sus vías, elemento a elemento.
        val strip = repository.trackStrip(7).first()!!
        assertEquals(now, strip.fetchedAt)
        val profiles = strip.groups.single { it.type == "PROFILE" }
        // Solo los activos, en el orden del servicio; sin celda, la actividad no le aplica; un estado nuevo se pinta como pendiente.
        assertEquals(3, profiles.count)
        assertEquals("P-10" to "P-12", profiles.first to profiles.last)
        assertEquals(listOf("Poste", "Macizo"), profiles.rows.map { it.activity.name })
        assertEquals(listOf(CellState.DONE, CellState.DRAFT, CellState.PENDING), profiles.rows[0].cells)
        // Una hecha con su `markingId` se puso a mano, sin parte: cuenta como hecha, y se dice.
        assertEquals(listOf(null, CellState.PENDING, CellState.MANUAL), profiles.rows[1].cells)
        assertTrue(CellState.MANUAL.counts)
        // Un tipo sin ninguna actividad que le aplique no tiene filas.
        assertTrue(strip.groups.single { it.type == "CANTILEVER" }.rows.isEmpty())
        val run = strip.wireRuns.single()
        assertEquals("C-01", run.code)
        assertEquals(0, BigDecimal("100.5").compareTo(run.metres.single().done))
        assertEquals(0, BigDecimal("50").compareTo(run.metres.single().draft))
        assertEquals(0, BigDecimal("40.5").compareTo(run.metres.single().manual))

        // Sin cobertura, pedirla otra vez no llega y se sigue viendo la guardada; con ella, llega la de ahora.
        gateway.down = true
        gateway.stripRatio = "0.9000"
        assertFalse(repository.refreshTrackStrip(7))
        assertEquals("45 %", percent(repository.trackStrip(7).first()!!.ratio))
        gateway.down = false
        assertTrue(repository.refreshTrackStrip(7))
        assertEquals("90 %", percent(repository.trackStrip(7).first()!!.ratio))
        assertEquals("66.7 %", percent(BigDecimal("0.6667")))
        assertEquals("0 %", percent(null))
    }

    @Test
    fun whoSeesEverythingBringsTheSummaryOfEveryTrackAndTheStripOnDemand() = runBlocking {
        synchronizer(username = "encargado").sync()

        assertEquals(setOf(7L, 9L), repository.trackProgress.first().map { it.trackId }.toSet())
        // La tira pesa: quien lo ve todo no se la lleva de todas las vías, la pide al abrir una.
        assertTrue(gateway.requested("/api/production/tracks/7/progress") { "x" }.isEmpty())
        assertNull(repository.trackStrip(7).first())
        assertTrue(repository.refreshTrackStrip(7))
        assertEquals(3, repository.trackStrip(7).first()!!.activities.size)
    }

    @Test
    fun aSubmittedReportIsApprovedOrRejectedWithoutCoverageByWhoSupervises() = runBlocking {
        gateway.r1Status = "SUBMITTED"
        val sync = synchronizer(username = "encargado", supervise = true)
        sync.sync()
        assertTrue(repository.canSupervise.first())
        assertTrue(repository.report("r-1").first()!!.reviewable)

        // Rechazado sin cobertura: en el dispositivo ya es un borrador con su motivo, y está pendiente de salir.
        gateway.down = true
        repository.reject("r-1", "  Faltan los metros del cantón  ")
        val rejected = repository.report("r-1").first()!!
        assertEquals(ReportStatus.DRAFT, rejected.summary.status)
        assertEquals("Faltan los metros del cantón", rejected.rejectionReason)
        assertEquals(1, rejected.summary.pending)
        assertFalse(rejected.reviewable)
        // No se revisa dos veces: con algo a medias, ni aprobar ni rechazar.
        assertEquals(LocalRuleException.Rule.NOT_REVIEWABLE, (runCatching { repository.approve("r-1") }.exceptionOrNull() as LocalRuleException).rule)

        // La respuesta del rechazo se pierde. El reintento es un 409 (ya no está enviado), y como quedó rechazado con este motivo, es «ya está hecho».
        gateway.down = false
        gateway.loseAnswerOf = "/reject"
        assertEquals(PushOutcome.OFFLINE, outbox.push())
        assertEquals(PushOutcome.DONE, outbox.push())
        assertEquals(2, gateway.written("POST", "/r-1/reject").size)
        assertEquals("""{"reason":"Faltan los metros del cantón"}""", gateway.written("POST", "/r-1/reject").first().body)
        assertEquals("Faltan los metros del cantón", gateway.r1Reason)
        assertEquals(0, database.outboxDao().count().first())

        // Vuelve a enviarse, y ahora se aprueba.
        gateway.r1Status = "SUBMITTED"
        gateway.reportVersion++
        sync.sync()
        repository.approve("r-1")
        assertEquals(ReportStatus.APPROVED, repository.report("r-1").first()!!.summary.status)
        assertEquals(PushOutcome.DONE, outbox.push())
        assertEquals("APPROVED", gateway.r1Status)
        assertEquals(ReportStatus.APPROVED, repository.report("r-1").first()!!.summary.status)

        // Si otra persona lo revisó antes, el servicio dice que no; descartado, el parte vuelve a lo que diga el servicio.
        gateway.r1Status = "SUBMITTED"
        gateway.reportVersion++
        sync.sync()
        repository.approve("r-1")
        gateway.r1Status = "DRAFT"
        gateway.r1Reason = "Lo rechazó otra persona"
        gateway.reportVersion++
        assertEquals(PushOutcome.DONE, outbox.push())
        val problem = repository.report("r-1").first()!!.problems.single()
        assertEquals(ChangeKind.APPROVE, problem.kind)
        assertEquals("RPT-001", problem.code)
        outbox.discard(problem.operationId)
        assertEquals(ReportStatus.SUBMITTED, repository.report("r-1").first()!!.summary.status)
        sync.sync()
        val current = repository.report("r-1").first()!!
        assertEquals(ReportStatus.DRAFT, current.summary.status)
        assertEquals("Lo rechazó otra persona", current.rejectionReason)
    }

    @Test
    fun supervisingAsksForBothPermissionsAndOnlyASubmittedReportIsReviewed() = runBlocking {
        synchronizer(username = "ana.ruiz").sync()

        assertFalse(repository.canSupervise.first())
        // Un borrador no se revisa.
        assertFalse(repository.report("r-1").first()!!.reviewable)
        assertEquals(LocalRuleException.Rule.NOT_REVIEWABLE, (runCatching { repository.reject("r-1", "x") }.exceptionOrNull() as LocalRuleException).rule)
        assertEquals(0, database.outboxDao().count().first())
    }

    // ---- apoyo

    private fun synchronizer(
        username: String, userId: String = "u-1", productionRead: Boolean = true, configRead: Boolean = true, stockRead: Boolean = true,
        supervise: Boolean = false,
    ): ProductionSynchronizer {
        val roles = buildList {
            if (productionRead) add(""""mto-production-api":{"roles":["production-read","production-write"${if (supervise) ""","production-supervise"""" else ""}]}""")
            if (configRead) add(""""mto-configuration-api":{"roles":["config-read"]}""")
            if (stockRead) add(""""mto-stock-api":{"roles":["stock-read"]}""")
        }.joinToString(",")
        val payload = """{"sub":"$userId","preferred_username":"$username","exp":${now.epochSecond + 3600},"resource_access":{$roles}}"""
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val token = TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r", null, now.epochSecond + 3600)
        val sessions = SessionManager(NoOidc, FixedStore(token), clock, scope)
        runBlocking { sessions.accessToken() }

        val client = NetworkModule.apiHttpClient(ApiErrorInterceptor(), CorrelationIdInterceptor(), BearerInterceptor(sessions))
        val retrofit = NetworkModule.retrofit(ApiConfig(server.url("/").toString()), client, NetworkModule.json())
        val api = retrofit.create(ProductionApi::class.java)
        outbox = ProductionOutbox(database, api, clock)
        val synchronizer = ProductionSynchronizer(
            api = api,
            configurationApi = retrofit.create(ConfigurationApi::class.java),
            referenceDao = database.referenceDao(),
            reportDao = database.reportDao(),
            syncStateDao = database.syncStateDao(),
            owner = LocalDataOwner(database, Dispatchers.Unconfined),
            sessions = sessions,
            clock = clock,
            outbox = outbox,
            outboxDao = database.outboxDao(),
            stockApi = retrofit.create(StockApi::class.java),
            stockDao = database.stockDao(),
            progressDao = database.progressDao(),
        )
        repository = repository(synchronizer, sessions)
        return synchronizer
    }

    private fun repository(synchronizer: ProductionSynchronizer, sessions: SessionManager) = ProductionRepository(
        database.referenceDao(), database.reportDao(), database.syncStateDao(), synchronizer, scope,
        database.outboxDao(), outbox, sessions, PushRequester { pushRequests++ }, database.stockDao(), database.progressDao(),
    )

    /** El gateway simulado: las respuestas de mto-production y de mto-configuration, con claves de más para probar que se ignoran. */
    private class Gateway : Dispatcher() {
        val requests = CopyOnWriteArrayList<okhttp3.HttpUrl>()
        @Volatile var reportVersion = 7
        @Volatile var reports = true
        @Volatile var failElements = false

        /** Sin cobertura (para lo que importa aquí): el gateway no llega al servicio. */
        @Volatile var down = false
        /** La escritura cuya ruta acaba así se aplica, pero su respuesta se pierde (504), una vez. */
        @Volatile var loseAnswerOf: String? = null
        /** El servicio rechaza el avance de esta actividad con un 409 `PRG-001`. */
        @Volatile var refuseActivity: String? = null
        @Volatile var refuseNotes = false

        data class Write(val method: String, val path: String, val key: String?, val body: String)
        val writes = CopyOnWriteArrayList<Write>()
        /** Lo que el servicio ha hecho de verdad, por clave: un reintento recibe lo mismo y no se aplica otra vez. */
        private val answered = java.util.concurrent.ConcurrentHashMap<String, String>()
        @Volatile var created: CreateReportBody? = null
        @Volatile var newStatus = "DRAFT"
        @Volatile var newNotes: String? = null
        @Volatile var newVersion = 0
        val newEntries = CopyOnWriteArrayList<String>()
        val newMaterials = CopyOnWriteArrayList<String>()
        @Volatile var newPeople = """[{"personId":"p-1","fullName":"Ana Ruiz","role":"LEADER","hours":8},{"personId":"p-2","fullName":"Luis Gil","role":"LINEMAN","hours":8}]"""
        @Volatile var newVehicles = """[{"vehicleId":"v-1","code":"V-01","name":"Dresina"}]"""
        @Volatile var stripRatio = "0.4500"
        @Volatile var r1Status = "DRAFT"
        @Volatile var r1Reason: String? = null
        /** El servicio rechaza la lista de personas con un 400. */
        @Volatile var refusePeople = false
        private val wire = Json { ignoreUnknownKeys = true }

        fun written(method: String, suffix: String) = writes.filter { it.method == method && it.path.endsWith(suffix) }

        private fun firstReport() =
            """{"id":"r-1","code":"PR-000012","reportDate":"2026-12-22","shift":"NIGHT","status":"$r1Status","rejectionReason":${r1Reason?.let { "\"$it\"" }},"teamId":"t-1","teamCode":"C1",
                        "teamName":"Catenaria 1","executionPackageId":4,"notes":"Sin novedad","incidents":null,"personHours":16.5,"version":$reportVersion,
                        "people":[{"personId":"p-2","fullName":"Luis Gil","role":"LINEMAN","hours":8},{"personId":"p-1","fullName":"Ana Ruiz","username":"ana.ruiz","role":"LEADER","hours":8.5}],
                        "vehicles":[{"vehicleId":"v-1","code":"V-01","name":"Dresina"}],
                        "entries":[
                          {"id":"e-1","activityCode":"POLE","activityName":"Poste","unit":"UNIT","quantity":1,"warning":"Falta la cimentacion",
                           "element":{"id":"el-3","type":"PROFILE","code":"P-12","trackId":7,"kp":17525.000,"enabled":true},"wireRun":null},
                          {"id":"e-2","activityCode":"WIRING","activityName":"Tendido","unit":"METRE","quantity":1234567890123.123456,"fromKp":17000.000,"toKp":17400.000,
                           "element":null,"wireRun":{"id":"wr-1","code":"C-01","trackId":7,"lengthM":400}}],
                        "materials":[{"id":"m-1","materialId":"mat-1","materialCode":"M-01","materialName":"Pendola","unitOfMeasure":"ud","warehouseId":"w-1",
                           "quantity":12.500000,"stockStatus":"REJECTED","stockErrorCode":"STK-001","stockError":"STK-001: sin existencias","version":0}],
                        "audit":{"createdBy":"ana.ruiz"}}"""

        private fun newReport() = created?.let {
            """{"id":"r-new","code":"PR-000099","reportDate":"${it.reportDate}","shift":"${it.shift}","status":"$newStatus","teamId":"${it.teamId}","teamCode":"C1",
                "teamName":"Catenaria 1","executionPackageId":${it.executionPackageId},"notes":${newNotes?.let { n -> "\"$n\"" }},"personHours":16,"version":$newVersion,
                "entries":$newEntries,"people":$newPeople,"vehicles":$newVehicles,"materials":$newMaterials}"""
        }

        private fun problem(status: Int, code: String, message: String) =
            MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body("""{"status":$status,"errorCode":"$code","message":"$message"}""").build()

        private fun write(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            val key = request.headers["Idempotency-Key"]
            val body = request.body?.utf8().orEmpty()
            writes += Write(request.method, path, key, body)
            val lost = loseAnswerOf?.takeIf { path.endsWith(it) }?.also { loseAnswerOf = null } != null
            val answer: String = key?.let { answered[it] } ?: when {
                request.method == "POST" && path == "/api/production/daily-reports" -> {
                    val wanted = wire.decodeFromString<CreateReportBody>(body)
                    created = wanted
                    newNotes = wanted.notes
                    newReport()!!
                }
                request.method == "POST" && path.endsWith("/entries") -> {
                    val wanted = wire.decodeFromString<AddEntriesBody>(body)
                    if (wanted.activityCode == refuseActivity) return problem(409, "PRG-001", "El elemento ya tiene hecha esa actividad")
                    if (newStatus != "DRAFT") return problem(409, "RPT-001", "El parte no es un borrador")
                    val made = if (wanted.wireRunId != null) {
                        listOf("""{"id":"srv-${newEntries.size + 1}","activityCode":"${wanted.activityCode}","activityName":"Tendido","unit":"METRE","quantity":${wanted.quantity},
                                   "warning":"Falta el sustentador","wireRun":{"id":"${wanted.wireRunId}","code":"C-01","trackId":7}}""")
                    } else {
                        wanted.elementIds.orEmpty().mapIndexed { index, id ->
                            """{"id":"srv-${newEntries.size + index + 1}","activityCode":"${wanted.activityCode}","activityName":"Poste","unit":"UNIT","quantity":1,
                                "element":{"id":"$id","type":"PROFILE","code":"P-$id","trackId":7,"kp":17000}}"""
                        }
                    }
                    newEntries += made
                    newVersion++
                    made.toString()
                }
                request.method == "PUT" && path.endsWith("/people") -> {
                    if (refusePeople) return problem(400, "VAL-001", "Person is of no active construction team")
                    val wanted = wire.decodeFromString<ReplacePeopleBody>(body)
                    newPeople = wanted.people.joinToString(",", "[", "]") { """{"personId":"${it.personId}","fullName":"Del servicio ${it.personId}","role":"LINEMAN","hours":${it.hours}}""" }
                    newVersion++
                    newReport()!!
                }
                request.method == "PUT" && path.endsWith("/vehicles") -> {
                    val wanted = wire.decodeFromString<ReplaceVehiclesBody>(body)
                    newVehicles = wanted.vehicleIds.joinToString(",", "[", "]") { """{"vehicleId":"$it","code":"V-01","name":"Dresina"}""" }
                    newVersion++
                    newReport()!!
                }
                request.method == "POST" && path.endsWith("/materials") -> {
                    val wanted = wire.decodeFromString<AddMaterialBody>(body)
                    val line = """{"id":"mat-line-${newMaterials.size + 1}","materialId":"${wanted.materialId}","materialCode":"M-01","materialName":"Pendola","unitOfMeasure":"ud",
                        "warehouseId":"${wanted.warehouseId}","quantity":${wanted.quantity},"stockStatus":"PENDING","version":0}"""
                    newMaterials += line
                    newVersion++
                    line
                }
                request.method == "DELETE" && path.contains("/materials/") -> {
                    val id = path.substringAfterLast('/')
                    if (!newMaterials.removeIf { it.contains("\"id\":\"$id\"") }) return problem(404, "MAT-404", "No existe la linea")
                    newVersion++
                    ""
                }
                request.method == "PATCH" -> {
                    if (refuseNotes) return problem(409, "CON-001", "Otra persona guardo antes")
                    newNotes = Regex("\"notes\":\"([^\"]*)\"").find(body)?.groupValues?.get(1)
                    newVersion++
                    newReport() ?: "{}"
                }
                request.method == "DELETE" -> {
                    val id = path.substringAfterLast('/')
                    if (!newEntries.removeIf { it.contains("\"id\":\"$id\"") }) return problem(404, "PRG-404", "No existe la linea")
                    newVersion++
                    ""
                }
                path.endsWith("/r-1/approve") -> {
                    if (r1Status != "SUBMITTED") return problem(409, "RPT-001", "El parte no esta enviado")
                    r1Status = "APPROVED"
                    reportVersion++
                    firstReport()
                }
                path.endsWith("/r-1/reject") -> {
                    if (r1Status != "SUBMITTED") return problem(409, "RPT-001", "El parte no esta enviado")
                    r1Status = "DRAFT"
                    r1Reason = wire.decodeFromString<RejectBody>(body).reason
                    reportVersion++
                    firstReport()
                }
                path.endsWith("/submit") -> {
                    if (newStatus != "DRAFT") return problem(409, "RPT-001", "El parte no es un borrador")
                    newStatus = "SUBMITTED"
                    newVersion++
                    newReport()!!
                }
                else -> return MockResponse.Builder().code(404).build()
            }
            if (key != null) answered[key] = answer
            if (lost) return problem(504, "GW-504", "Sin respuesta")
            return if (answer.isEmpty()) MockResponse.Builder().code(204).build() else json(answer)
        }

        fun <T> requested(path: String, read: (okhttp3.HttpUrl) -> T): List<T> = requests.filter { it.encodedPath == path }.map(read).sortedBy { it.toString() }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.url
            if (down) return problem(503, "GW-503", "Servicio no disponible")
            // Las listas de mto-configuration se piden con POST (/filter): no son escrituras.
            if (request.method != "GET" && url.encodedPath.startsWith("/api/production/")) return write(request)
            requests += url
            val page = url.queryParameter("page")?.toInt() ?: 0
            return when (url.encodedPath) {
                "/api/production/daily-reports/r-new" -> newReport()?.let(::json) ?: MockResponse.Builder().code(404).build()
                "/api/production/teams" -> json(
                    """[{"id":"t-1","code":"C1","name":"Catenaria 1","active":true,"executionPackageIds":[4],"nuevo":1,
                         "leader":{"personId":"p-1","code":"E-001","fullName":"Ana Ruiz","username":"Ana.Ruiz","category":"TEAM_LEADER"},
                         "crew":[{"personId":"p-2","fullName":"Luis Gil","username":null}],"vehicles":[{"id":"v-1","code":"V-01","main":true}]},
                        {"id":"t-2","code":"C2","name":"Catenaria 2","active":true,"executionPackageIds":[11],
                         "leader":{"personId":"p-9","fullName":"Otro","username":"otro.jefe"}}]""",
                )
                "/api/production/activities" -> json(
                    """[{"code":"WIRING","name":"Tendido","sortOrder":2,"scope":"WIRE_RUN","unit":"METRE","active":true,"stage":"WIRING","wireSystems":["FLEXIBLE"]},
                        {"code":"POLE","name":"Poste","sortOrder":1,"scope":"PROFILE","applicability":"ALL","unit":"UNIT","active":true,"stage":"POLE","audit":{}}]""",
                )
                "/api/production/vehicles" -> json("""[{"id":"v-1","code":"V-01","name":"Dresina","typeName":"Dresina","active":true,"available":true}]""")
                "/api/production/elements" -> when {
                    failElements -> MockResponse.Builder().code(500).addHeader("Content-Type", "application/json").body("""{"errorCode":"APP-500","message":"x"}""").build()
                    url.queryParameter("executionPackageId") == "4" && page == 0 -> page(
                        """{"id":"el-1","type":"PROFILE","code":"P-10","trackId":7,"executionPackageId":4,"kp":17000.000,"orderInTrack":1,"enabled":true},
                           {"id":"el-2","type":"PROFILE","code":"P-11","trackId":7,"executionPackageId":4,"kp":17050.5,"orderInTrack":2,"hasFoundation":true,"enabled":true}""",
                        totalPages = 2,
                    )
                    url.queryParameter("executionPackageId") == "4" -> page(
                        """{"id":"el-3","type":"PROFILE","code":"P-12","trackId":7,"executionPackageId":4,"kp":17525,"orderInTrack":3,"rigid":true,"enabled":true}""",
                        totalPages = 2,
                    )
                    else -> page("""{"id":"el-9","type":"PROFILE","code":"X-1","trackId":9,"executionPackageId":11,"kp":1,"orderInTrack":1}""")
                }
                "/api/production/wire-runs" -> page(
                    """{"id":"wr-1","code":"C-01","trackId":7,"executionPackageId":4,"startKp":17000,"endKp":17400,"lengthM":400.000,"enabled":true,"system":"FLEXIBLE"},
                       {"id":"wr-2","code":"C-90","trackId":9,"executionPackageId":11,"startKp":0,"endKp":100,"enabled":true}""",
                )
                "/api/production/daily-reports" -> page(
                    if (reports && url.queryParameter("teamId") != "t-2") {
                        listOfNotNull(
                            """{"id":"r-1","code":"PR-000012","reportDate":"2026-12-22","shift":"NIGHT","status":"$r1Status","rejectionReason":${r1Reason?.let { "\"$it\"" }},"teamId":"t-1","teamCode":"C1",
                                "teamName":"Catenaria 1","executionPackageId":4,"entries":2,"people":2,"personHours":16.5,"version":$reportVersion}""",
                            created?.let {
                                """{"id":"r-new","code":"PR-000099","reportDate":"${it.reportDate}","shift":"${it.shift}","status":"$newStatus","teamId":"t-1","teamCode":"C1",
                                    "teamName":"Catenaria 1","executionPackageId":4,"entries":${newEntries.size},"people":2,"personHours":16,"version":$newVersion}"""
                            },
                        ).joinToString(",")
                    } else {
                        ""
                    },
                )
                "/api/production/daily-reports/r-1" -> json(firstReport())
                "/api/production/progress/tracks" -> json(
                    if (url.queryParameter("executionPackageId") == "4") {
                        """[{"trackId":7,"executionPackageId":4,"ratio":0.4500,"activities":[{"activityCode":"WIRING","total":400.000,"done":100.5,"ratio":0.2513},
                             {"activityCode":"POLE","total":3,"done":2,"ratio":0.6667},{"activityCode":"NUEVA","total":1,"done":0,"ratio":0}]}]"""
                    } else {
                        """[{"trackId":9,"executionPackageId":11,"ratio":0,"activities":[]}]"""
                    },
                )
                "/api/production/tracks/7/progress" -> json(
                    """{"trackId":7,"executionPackageId":4,"ratio":$stripRatio,"nuevo":true,
                        "activities":[{"code":"POLE","name":"Poste","scope":"PROFILE","unit":"UNIT","total":3,"done":2,"ratio":0.6667},
                                      {"code":"FOUNDATION","name":"Macizo","scope":"PROFILE","unit":"UNIT","total":1,"done":0,"ratio":0},
                                      {"code":"WIRING","name":"Tendido","scope":"WIRE_RUN","unit":"METRE","total":400.000,"done":100.5,"ratio":0.2513}],
                        "elements":[{"id":"el-1","type":"PROFILE","code":"P-10","kp":17000,"orderInTrack":1,"enabled":true,"cells":{"POLE":{"state":"DONE","reportId":"r-0","reportCode":"PR-000001"}}},
                                    {"id":"el-2","type":"PROFILE","code":"P-11","kp":17050.5,"orderInTrack":2,"enabled":true,
                                     "cells":{"POLE":{"state":"DRAFT","reportId":"r-1"},"FOUNDATION":{"state":"PENDING"}}},
                                    {"id":"el-3","type":"PROFILE","code":"P-12","kp":17525,"orderInTrack":3,"enabled":true,"cells":{"POLE":{"state":"ALGO_NUEVO"},"FOUNDATION":{"state":"DONE","markingId":"mk-1"}}},
                                    {"id":"el-4","type":"PROFILE","code":"P-13","enabled":false,"cells":{"POLE":{"state":"DONE"}}},
                                    {"id":"c-1","type":"CANTILEVER","code":"M-1","enabled":true,"cells":{}}],
                        "wireRuns":[{"id":"wr-1","code":"C-01","startKp":17000,"endKp":17400,"lengthM":400.000,"enabled":true,"system":"FLEXIBLE",
                                     "metres":{"WIRING":{"done":100.5,"draft":50,"manual":40.5}}}]}""",
                )
                "/api/stock/materials" -> page(
                    if (page == 0) {
                        """{"id":"mat-1","code":"M-01","name":"Pendola","unitOfMeasure":"ud","active":true,"audit":{}},
                           {"id":"mat-2","code":"M-02","name":"Grifa de anclaje","unitOfMeasure":"ud","active":true}"""
                    } else {
                        """{"id":"mat-3","code":"HC-107","name":"Hilo de contacto","unitOfMeasure":"m","active":true}"""
                    },
                    totalPages = 2,
                )
                "/api/stock/warehouses" -> page("""{"id":"w-1","code":"ALM-1","name":"Almacen de obra","active":true}""")
                "/api/configuration/tracks/filter" -> page("""{"id":7,"name":"VIA 1","executionPackageId":4,"enabled":true,"stationIds":[1]}""")
                "/api/configuration/execution-packages/filter" -> page("""{"id":4,"name":"EP4","enabled":true}""")
                else -> MockResponse.Builder().code(404).build()
            }
        }

        private fun json(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()

        private fun page(content: String, totalPages: Int = 1) =
            json("""{"content":[$content],"page":{"number":0,"size":500,"totalElements":3,"totalPages":$totalPages,"first":true,"last":true}}""")
    }

    private object NoOidc : OidcClient {
        override fun authorizationUrl(pending: PendingAuthorization) = "auth"
        override suspend fun exchangeCode(code: String, codeVerifier: String): TokenResult = error("no se canjea aquí")
        override suspend fun refresh(refreshToken: String): TokenResult = error("no se renueva aquí")
        override fun endSessionUrl(idToken: String?): String? = null
    }

    private class FixedStore(private val tokens: TokenSet) : TokenStore {
        override suspend fun readTokens() = tokens
        override suspend fun writeTokens(tokens: TokenSet) = Unit
        override suspend fun readPending(): PendingAuthorization? = null
        override suspend fun writePending(pending: PendingAuthorization) = Unit
        override suspend fun clearPending() = Unit
        override suspend fun clear() = Unit
    }
}
