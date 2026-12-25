package com.alejandro.mtomobile.feature.maintenance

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
import com.alejandro.mtomobile.core.database.TaskCompletion
import com.alejandro.mtomobile.core.database.TaskDefect
import com.alejandro.mtomobile.core.database.TaskEventChannel
import com.alejandro.mtomobile.core.database.TaskEventDraft
import com.alejandro.mtomobile.core.network.ApiConfig
import com.alejandro.mtomobile.core.network.ApiErrorInterceptor
import com.alejandro.mtomobile.core.network.BearerInterceptor
import com.alejandro.mtomobile.core.network.CorrelationIdInterceptor
import com.alejandro.mtomobile.core.network.NetworkModule
import com.alejandro.mtomobile.core.network.StockApi
import com.alejandro.mtomobile.feature.maintenance.model.InspectionResult
import com.alejandro.mtomobile.feature.maintenance.model.MaintenanceOption
import com.alejandro.mtomobile.feature.maintenance.model.TaskMaterial
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceOperationKind
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceOutbox
import com.alejandro.mtomobile.feature.maintenance.data.MaintenancePush
import com.alejandro.mtomobile.feature.maintenance.data.MaintenancePushRequester
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceRepository
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceRuleException
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceSyncOutcome
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceSynchronizer
import com.alejandro.mtomobile.feature.maintenance.model.CheckResult
import com.alejandro.mtomobile.feature.maintenance.model.DefectSeverity
import com.alejandro.mtomobile.feature.maintenance.model.ShiftStatus
import com.alejandro.mtomobile.feature.maintenance.model.TaskStatus
import com.alejandro.mtomobile.feature.maintenance.remote.MaintenanceApi
import com.alejandro.mtomobile.feature.maintenance.ui.CheckItemProblem
import com.alejandro.mtomobile.feature.maintenance.ui.TaskViewModel
import com.alejandro.mtomobile.feature.maintenance.ui.formatKp
import com.alejandro.mtomobile.feature.maintenance.ui.kpRange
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Mantenimiento de punta a punta en JVM: Retrofit y los interceptores reales contra un mto-maintenance
 * simulado, y la base de verdad (Robolectric). El simulado se cae, pierde la respuesta de una escritura ya
 * aplicada y rechaza: así se prueba la cola de salida.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MaintenanceLayerTest {

    private val now = Instant.parse("2026-12-22T20:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = MockWebServer()
    private val service = Service()
    private lateinit var database: MtoDatabase
    private lateinit var outbox: MaintenanceOutbox
    private lateinit var repository: MaintenanceRepository
    private var pushRequests = 0
    /** El dispositivo está en el corte en vivo de su turno: el canal se queda las tareas. */
    private var inTheCut = false
    private val offered = mutableListOf<TaskEventDraft>()

    @Before
    fun start() {
        server.dispatcher = service
        server.start()
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MtoDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun stop() {
        server.close()
        database.close()
        scope.cancel()
    }

    @Test
    fun whoIsInATeamBringsTheShiftsOfTheirTeamsWithTheirTasks() = runBlocking {
        assertEquals(MaintenanceSyncOutcome.Success, synchronizer("Luis.Gil").sync())

        // Figura como lineman del equipo A (sin distinguir mayúsculas): sus turnos de estos días, y no los del B ni el cancelado.
        assertEquals(listOf("t-a:2026-12-19:2027-01-05"), service.requested("/api/maintenance/shifts") { "${it.queryParameter("teamId")}:${it.queryParameter("dateFrom")}:${it.queryParameter("dateTo")}" })
        val shifts = repository.shifts.first()
        assertEquals(listOf("SH-000002", "SH-000001"), shifts.map { it.code })
        val today = shifts.last()
        assertEquals(ShiftStatus.IN_PROGRESS, today.status)
        assertEquals("A · Equipo A", today.teamLabel)
        assertEquals(true, today.fullPossession)
        assertEquals(2 to 0, today.tasks to today.completed)

        val shift = repository.shift("s-1").first()!!
        assertEquals("Ana Ruiz", shift.leader)
        assertEquals(listOf("Luis Gil", "E-003"), shift.linemen)
        assertEquals(listOf("V-01 · Dresina"), shift.vehicles)
        assertEquals(listOf("TEL-01 · Telurometro"), shift.instruments)
        // La vía, por su id: los nombres son de mto-configuration, y aquí no se han traído.
        assertEquals(listOf("#7"), shift.tracks)
        // Las tareas, por su kp; la cancelada no sale.
        assertEquals(listOf("12-2.27", "HSA-NS5"), shift.tasks.map { it.title })

        val task = repository.task("tk-1").first()!!
        assertEquals(TaskStatus.PENDING, task.summary.status)
        assertEquals(listOf("RG-01 · Revision general del perfil", "RP-99"), task.taskTypes)
        assertEquals(listOf("Altura del hilo", "Estado de la mensula"), task.items.map { it.label })
        assertEquals(1, task.unanswered)
        assertTrue(task.canStart && task.canComplete)
        assertEquals(now.toEpochMilli(), database.syncStateDao().state("maintenance").first()!!.lastSyncedAt)
    }

    @Test
    fun whoIsInNoTeamBringsTheShiftsOfEveryTeamAndWithoutPermissionNothingIsAsked() = runBlocking {
        assertEquals(MaintenanceSyncOutcome.Success, synchronizer("encargado").sync())
        assertEquals(listOf("null"), service.requested("/api/maintenance/shifts") { it.queryParameter("teamId").toString() })
        assertEquals(3, repository.shifts.first().size)

        val before = server.requestCount
        assertEquals(MaintenanceSyncOutcome.NotAllowed, synchronizer("encargado", read = false).sync())
        assertEquals(before, server.requestCount)
    }

    @Test
    fun aTaskIsWorkedWithoutCoverageAndReachesTheServiceOnce() = runBlocking {
        synchronizer("luis.gil").sync()
        service.down = true

        repository.startTask("tk-1")
        // Se escribe 5,2 y luego se corrige: dos ediciones del mismo punto son una operación, y viaja la última.
        repository.answerCheckItem("tk-1", "ci-1", BigDecimal("5.2"), CheckResult.OK, null)
        repository.answerCheckItem("tk-1", "ci-1", BigDecimal("5.45"), CheckResult.DEFECT, " Alto ")
        repository.answerCheckItem("tk-1", "ci-2", null, CheckResult.NOT_APPLICABLE, null)
        repository.completeTask("tk-1", " Revisado ", "", workComplete = false, defects = listOf(DefectSeverity.HIGH to " Hilo alto ", DefectSeverity.LOW to "  "))

        // Sin haber hablado con nadie, la tarea ya se ve completada, con su checklist y lo que tiene pendiente.
        val local = repository.task("tk-1").first()!!
        assertEquals(TaskStatus.COMPLETED, local.summary.status)
        assertEquals(4, local.summary.pending)
        assertEquals("Revisado", local.notes)
        val height = local.items.first()
        assertEquals(CheckResult.DEFECT, height.result)
        // Fuera de su rango (5 a 5,3): se marca ya, sin esperar al servicio.
        assertTrue(height.outOfRange)
        assertEquals("Alto", height.notes)
        assertEquals(1 to 4, repository.shift("s-1").first()!!.let { it.summary.completed to it.summary.pending })
        assertEquals(5, pushRequests)
        assertEquals(MaintenancePush.OFFLINE, outbox.push())
        assertEquals(4, database.maintenanceOutboxDao().count().first())

        // Vuelve la cobertura; la respuesta de iniciar se pierde. El reintento es un 409 TRN-001, y como la tarea está
        // iniciada, era la respuesta perdida: no es un rechazo.
        service.down = false
        service.loseAnswerOf = "/start"
        assertEquals(MaintenancePush.OFFLINE, outbox.push())
        service.loseAnswerOf = "/complete"
        assertEquals(MaintenancePush.OFFLINE, outbox.push())
        assertEquals(MaintenancePush.DONE, outbox.push())

        assertEquals(2, service.written("POST", "/tk-1/start").size)
        assertEquals("""{"shiftId":"s-1"}""", service.written("POST", "/tk-1/start").first().body)
        // El punto viaja como merge-patch, con su número cifra a cifra y lo vacío a null.
        val patches = service.written("PATCH", "/check-items/ci-1")
        assertEquals(1, patches.size)
        assertEquals("""{"measuredValue":5.45,"itemResult":"DEFECT","notes":"Alto"}""", patches.single().body)
        assertEquals("application/merge-patch+json", patches.single().contentType)
        assertEquals("""{"measuredValue":null,"itemResult":"NOT_APPLICABLE","notes":null}""", service.written("PATCH", "/check-items/ci-2").single().body)
        // Completar: el turno, lo anotado, que el trabajo no se terminó y el defecto con descripción (el vacío no viaja).
        val completions = service.written("POST", "/tk-1/complete")
        assertEquals(2, completions.size)
        assertEquals("""{"shiftId":"s-1","notes":"Revisado","workComplete":false,"inlineDefects":[{"severity":"HIGH","description":"Hilo alto"}]}""", completions.first().body)
        // El servicio la inició una vez y la completó una vez.
        assertEquals(1 to 1, service.starts to service.completions)

        // Ya con lo del servicio.
        val synced = repository.task("tk-1").first()!!
        assertEquals(TaskStatus.COMPLETED, synced.summary.status)
        assertEquals(0, synced.summary.pending)
        assertEquals("Del servicio", synced.defectsFound)
        assertEquals(0, database.maintenanceOutboxDao().count().first())

        // Con la tarea terminada, nada más: ni otra vez, ni su checklist.
        assertEquals(MaintenanceRuleException.Rule.TASK_NOT_OPEN, rule { repository.completeTask("tk-1", null, null, true, emptyList()) })
        assertEquals(MaintenanceRuleException.Rule.TASK_NOT_OPEN, rule { repository.answerCheckItem("tk-1", "ci-1", null, CheckResult.OK, null) })
    }

    @Test
    fun inTheLiveCutATaskGoesThroughItsChannelAndWhatTheChannelDoesNotCarryComesBack() = runBlocking {
        synchronizer("luis.gil", stock = true).sync()
        inTheCut = true

        // Dentro del corte, iniciar y completar van por el canal; el checklist, por la API, como siempre.
        repository.startTask("tk-1")
        repository.answerCheckItem("tk-1", "ci-1", BigDecimal("5.2"), CheckResult.OK, null)
        repository.completeTask("tk-1", " Revisado ", "", workComplete = false, defects = listOf(DefectSeverity.HIGH to " Hilo alto "))
        assertEquals(MaintenancePush.DONE, outbox.push())
        assertEquals(0 to 0, service.written("POST", "/tk-1/start").size to service.written("POST", "/tk-1/complete").size)
        assertEquals(1, service.written("PATCH", "/check-items/ci-1").size)
        assertEquals(listOf(null, TaskCompletion("Revisado", false, listOf(TaskDefect("HIGH", "Hilo alto")))), offered.map { it.completion })
        assertEquals(listOf("s-1", "tk-1"), offered.first().let { listOf(it.shiftId, it.taskId) })
        // La cola queda vacía, y lo pintado de memoria sigue: mto-maintenance aún no lo sabe.
        assertEquals(0, database.maintenanceOutboxDao().count().first())
        assertEquals(TaskStatus.COMPLETED, repository.task("tk-1").first()!!.summary.status)

        // El servicio dice que no por el canal: vuelve a la cola rechazada, con su código, a la vista.
        outbox.returned("s-1", offered.last().orderId, "tk-1", offered.last().origin, "TRN-001: Task 1 is CANCELLED")
        val rejected = database.maintenanceOutboxDao().ofTaskOnce("tk-1").single()
        assertEquals(listOf("COMPLETE_TASK", "REJECTED", "TRN-001", "Task 1 is CANCELLED"), listOf(rejected.kind, rejected.state, rejected.errorCode, rejected.errorMessage))
        assertEquals(MaintenancePush.DONE, outbox.push())
        assertEquals(0, service.written("POST", "/tk-1/complete").size)
        outbox.discard(rejected.id)

        // El corte se acaba sin que el canal la llevara: vuelve pendiente, se pide una subida y sale por la API, tal como se apuntó.
        inTheCut = false
        val pushes = pushRequests
        outbox.returned("s-1", offered.first().orderId, "tk-1", offered.first().origin, null)
        assertEquals(pushes + 1, pushRequests)
        assertEquals(MaintenancePush.DONE, outbox.push())
        assertEquals("""{"shiftId":"s-1"}""", service.written("POST", "/tk-1/start").single().body)

        // Lo que el canal no sabe llevar (el material) va por la API aunque se esté en el corte.
        inTheCut = true
        offered.clear()
        repository.completeTask("tk-1", null, null, true, emptyList(), listOf(TaskMaterial(repository.materialOptions("cable").first().single(), repository.warehouseOptions.first().single(), BigDecimal("2"))))
        assertEquals(MaintenancePush.DONE, outbox.push())
        assertTrue(offered.isEmpty())
        assertEquals(1, service.written("POST", "/tk-1/complete").size)
    }

    @Test
    fun whatTheServiceWillRefuseIsSaidBeforeSavingAnything() = runBlocking {
        synchronizer("luis.gil").sync()

        // Lo que exige medida lleva su resultado antes de completar.
        assertEquals(MaintenanceRuleException.Rule.CHECKLIST_INCOMPLETE, rule { repository.completeTask("tk-1", null, null, true, emptyList()) })
        // Un turno que no está en curso no admite trabajo en sus tareas.
        assertFalse(repository.task("tk-9").first()!!.canStart)
        assertEquals(MaintenanceRuleException.Rule.SHIFT_NOT_IN_PROGRESS, rule { repository.startTask("tk-9") })
        assertEquals(MaintenanceRuleException.Rule.SHIFT_NOT_IN_PROGRESS, rule { repository.completeTask("tk-9", null, null, true, emptyList()) })
        // Solo se inicia una pendiente.
        repository.startTask("tk-2")
        assertEquals(MaintenanceRuleException.Rule.TASK_NOT_PENDING, rule { repository.startTask("tk-2") })
        assertEquals(1, database.maintenanceOutboxDao().count().first())
        // Sin `maintenance-write` no se ofrece escribir.
        assertTrue(repository.canWrite.first())
        synchronizer("luis.gil", write = false)
        assertFalse(repository.canWrite.first())
    }

    @Test
    fun aRefusalOfTheServiceStaysWithItsReasonAndASyncDoesNotStepOnIt() = runBlocking {
        val sync = synchronizer("luis.gil")
        sync.sync()
        // La orden de la tarea no está en curso: eso el dispositivo no lo sabe, y lo dice el servicio.
        service.refuseStart = true

        repository.startTask("tk-2")
        repository.completeTask("tk-2", "Hecho", null, true, emptyList())
        assertEquals(MaintenancePush.DONE, outbox.push())

        // Iniciar quedó rechazado con su motivo; completar siguió su camino (el servicio completa una que nadie inició).
        val task = repository.task("tk-2").first()!!
        val problem = task.problems.single()
        assertEquals(MaintenanceOperationKind.START_TASK, problem.kind)
        assertEquals("TRN-001", problem.code)
        assertEquals("La orden no esta en curso", problem.message)
        assertEquals(1, task.summary.rejected)
        assertEquals(1, service.completions)

        // Mientras tenga algo sin resolver, la sincronización no pisa su turno.
        service.shiftStatus = "CLOSED"
        assertEquals(MaintenanceSyncOutcome.Success, sync.sync())
        assertEquals(ShiftStatus.IN_PROGRESS, repository.shift("s-1").first()!!.summary.status)
        assertEquals(1, repository.task("tk-2").first()!!.problems.size)

        // No se reintenta solo; descartado, la siguiente sincronización trae lo del servicio.
        assertEquals(1, service.written("POST", "/tk-2/start").size)
        outbox.discard(problem.operationId)
        assertEquals(MaintenanceSyncOutcome.Success, sync.sync())
        assertEquals(ShiftStatus.CLOSED, repository.shift("s-1").first()!!.summary.status)
        assertEquals(TaskStatus.COMPLETED, repository.task("tk-2").first()!!.summary.status)
    }

    @Test
    fun aShiftIsStartedAndClosedWithoutCoverageAndTheServiceDoesItOnce() = runBlocking {
        service.shiftStatus = "PLANNED"
        synchronizer("luis.gil").sync()

        // Sin su jefe y dos linemen el servicio no lo inicia; y solo se cierra uno en curso.
        assertFalse(repository.shift("s-2").first()!!.canStart)
        assertEquals(MaintenanceRuleException.Rule.SHIFT_WITHOUT_CREW, rule { repository.startShift("s-2") })
        assertEquals(MaintenanceRuleException.Rule.SHIFT_NOT_IN_PROGRESS, rule { repository.closeShift("s-1", null, emptyMap()) })
        val planned = repository.shift("s-1").first()!!
        assertTrue(planned.canStart && !planned.canClose)
        assertEquals(listOf(MaintenanceOption("v-1", "V-01 · Dresina")), planned.vehicleOptions)

        service.down = true
        repository.startShift("s-1")
        repository.startTask("tk-2")
        repository.closeShift("s-1", " Sin novedad ", mapOf("v-1" to " En la base ", "v-x" to "  "))
        val local = repository.shift("s-1").first()!!
        assertEquals(ShiftStatus.CLOSED, local.summary.status)
        assertEquals(3, local.summary.pending)
        assertEquals("Sin novedad", local.observations)

        // La respuesta de iniciar se pierde: el reintento es un 409, y como el turno está en curso, era ella.
        service.down = false
        service.loseAnswerOf = "/s-1/start"
        assertEquals(MaintenancePush.OFFLINE, outbox.push())
        assertEquals(MaintenancePush.DONE, outbox.push())

        assertEquals(2, service.written("POST", "/s-1/start").size)
        assertEquals("""{"actualStart":"2026-12-22T20:00:00Z"}""", service.written("POST", "/s-1/start").first().body)
        // Dónde queda cada vehículo, solo lo que se dijo.
        assertEquals(
            """{"actualEnd":"2026-12-22T20:00:00Z","observations":"Sin novedad","parkings":[{"vehicleId":"v-1","description":"En la base"}]}""",
            service.written("POST", "/s-1/close").single().body,
        )
        assertEquals(1, service.shiftStarts)
        assertEquals("CLOSED", service.shiftStatus)
        assertEquals(0, database.maintenanceOutboxDao().count().first())
        assertEquals(MaintenanceRuleException.Rule.SHIFT_NOT_PLANNED, rule { repository.startShift("s-1") })
    }

    @Test
    fun aDefectAndAnInspectionAreRecordedWithoutCoverageAndNeverTwice() = runBlocking {
        synchronizer("luis.gil").sync()
        val task = repository.task("tk-1").first()!!
        assertTrue(task.hasAsset && task.shiftWorked)
        // Los puntos de la plantilla activa de su tipo de activo, en su orden; la versión de antes no cuenta.
        assertEquals(listOf("ALT" to "Altura del hilo", "MEN" to "Estado de la mensula"), task.inspectionItems.map { it.id to it.label })
        assertTrue(task.inspectionItems.first().requiresMeasure)
        // Una inspección correcta con un punto en defecto: el servicio no la admite.
        assertEquals(
            MaintenanceRuleException.Rule.INSPECTION_OK_WITH_DEFECTS,
            rule { repository.createInspection("tk-1", InspectionResult.OK, null, null, null, mapOf("ALT" to Triple(null, CheckResult.DEFECT, null))) },
        )
        // Un turno que aún no se ha trabajado no registra inspecciones; un defecto sí se registra.
        assertEquals(MaintenanceRuleException.Rule.SHIFT_NOT_WORKED, rule { repository.createInspection("tk-9", InspectionResult.OK, null, null, null, emptyMap()) })
        assertEquals(MaintenanceRuleException.Rule.NO_ASSET, rule { repository.createDefect("tk-3", DefectSeverity.LOW, "x") })

        service.down = true
        repository.createDefect("tk-1", DefectSeverity.HIGH, " Aislador roto ")
        repository.createInspection(
            "tk-1", InspectionResult.MINOR_DEFECT, " Revision ", "", null,
            mapOf("ALT" to Triple(BigDecimal("5.4"), CheckResult.DEFECT, null), "MEN" to Triple(null, null, " "), "XXX" to Triple(null, CheckResult.OK, null)),
        )
        val unsent = repository.shift("s-1").first()!!.records
        assertEquals(listOf(true to "MINOR_DEFECT", false to "HIGH"), unsent.map { it.inspection to it.summary }.sortedBy { !it.first })
        assertTrue(unsent.all { it.code == null && it.assetLabel == "12-2.27" })

        // El servicio crea el defecto y su respuesta se pierde: antes de repetirlo se busca, y está.
        service.down = false
        service.loseAnswerOf = "/defects"
        assertEquals(MaintenancePush.OFFLINE, outbox.push())
        // Lo mismo la inspección.
        service.loseAnswerOf = "/inspections"
        assertEquals(MaintenancePush.OFFLINE, outbox.push())
        assertEquals(MaintenancePush.DONE, outbox.push())

        assertEquals(1, service.written("POST", "/defects").size)
        assertEquals("""{"assetId":"a-1","severity":"HIGH","description":"Aislador roto","detectedAt":"2026-12-22T20:00:00Z"}""", service.written("POST", "/defects").single().body)
        assertEquals(1, service.written("POST", "/inspections").size)
        assertEquals(
            """{"assetId":"a-1","inspectionDate":"2026-12-22","result":"MINOR_DEFECT","description":"Revision","shiftId":"s-1"}""",
            service.written("POST", "/inspections").single().body,
        )
        assertEquals(1 to 1, service.defects.size to service.inspections.size)
        // Sus puntos, por su código: el contestado viaja, el vacío y el que ya no está en la plantilla no.
        assertEquals("""{"measuredValue":5.4,"itemResult":"DEFECT","notes":null}""", service.written("PATCH", "/inspections/in-1/items/ii-1").single().body)
        assertEquals(1, service.writes.count { it.method == "PATCH" })
        // Ya con el código que les dio el servicio.
        assertEquals(setOf("DEF-000001", "INS-000001"), repository.shift("s-1").first()!!.records.map { it.code }.toSet())
        assertEquals(0, database.maintenanceOutboxDao().count().first())

        // Un alta que el servicio rechaza queda a la vista en su tarea; descartada, se lleva su registro.
        service.refuseDefect = true
        repository.createDefect("tk-1", DefectSeverity.LOW, "Otro")
        assertEquals(MaintenancePush.DONE, outbox.push())
        val problem = repository.task("tk-1").first()!!.problems.single()
        assertEquals(MaintenanceOperationKind.CREATE_DEFECT to "SCP-403", problem.kind to problem.code)
        assertEquals(3, repository.shift("s-1").first()!!.records.size)
        outbox.discard(problem.operationId)
        assertEquals(2, repository.shift("s-1").first()!!.records.size)
    }

    @Test
    fun theMaterialUsedTravelsWithTheCompletionAndItsCatalogueIsOnTheDevice() = runBlocking {
        // Sin `stock-read` no hay catálogo, y no se ofrece apuntar material.
        synchronizer("luis.gil").sync()
        assertFalse(repository.canAddMaterial.first())
        assertEquals(0, service.requested("/api/stock/materials") { it }.size)

        synchronizer("luis.gil", stock = true).sync()
        assertTrue(repository.canAddMaterial.first())
        val cable = repository.materialOptions(" cable ").first().single()
        assertEquals(MaintenanceOption("m-1", "M-001 · Cable de cobre", "m"), cable)
        val warehouse = repository.warehouseOptions.first().single()

        repository.answerCheckItem("tk-1", "ci-1", BigDecimal("5.1"), CheckResult.OK, null)
        repository.completeTask("tk-1", null, null, true, emptyList(), listOf(TaskMaterial(cable, warehouse, BigDecimal("2.50"))))
        assertEquals(MaintenancePush.DONE, outbox.push())
        assertEquals(
            """{"shiftId":"s-1","materials":[{"materialId":"m-1","warehouseId":"w-1","quantity":2.50,"unit":"m"}]}""",
            service.written("POST", "/tk-1/complete").single().body,
        )

        assertEquals(BigDecimal("2.5"), TaskViewModel.parseQuantity(" 2,5 "))
        assertNull(TaskViewModel.parseQuantity("0"))
        assertNull(TaskViewModel.parseQuantity("-1"))
        assertNull(TaskViewModel.parseQuantity("1.1234567"))
        assertNull(TaskViewModel.parseQuantity("dos"))
    }

    @Test
    fun aChecklistItemSaysWhatIsWrongAndProposesItsResult() {
        val item = com.alejandro.mtomobile.feature.maintenance.model.CheckItem(
            "ci-1", "Altura del hilo", "m", BigDecimal("5.000"), BigDecimal("5.300"), requiresMeasure = true, measuredValue = null, result = null, notes = null, outOfRange = false,
        )
        assertEquals(BigDecimal("5.25"), TaskViewModel.parseMeasure(" 5,25 ").getOrThrow())
        assertEquals(BigDecimal("-0.5"), TaskViewModel.parseMeasure("-0.5").getOrThrow())
        assertNull(TaskViewModel.parseMeasure("  ").getOrThrow())
        assertTrue(TaskViewModel.parseMeasure("5.1234").isFailure)
        assertTrue(TaskViewModel.parseMeasure("cinco").isFailure)
        assertTrue(TaskViewModel.parseMeasure("1234567890").isFailure)

        assertEquals(CheckItemProblem.BAD_MEASURE, TaskViewModel.problemOf(item, "5,1,2", CheckResult.OK))
        assertEquals(CheckItemProblem.NO_RESULT, TaskViewModel.problemOf(item, "5.1", null))
        assertNull(TaskViewModel.problemOf(item, "", CheckResult.NOT_APPLICABLE))
        assertNull(TaskViewModel.problemOf(item.copy(requiresMeasure = false), "", null))

        // Dentro de su rango, correcto; fuera, defecto; sin rango o sin medida, nada: lo dice la persona.
        assertEquals(CheckResult.OK, TaskViewModel.suggestedResult(item, BigDecimal("5.3")))
        assertEquals(CheckResult.DEFECT, TaskViewModel.suggestedResult(item, BigDecimal("5.31")))
        assertEquals(CheckResult.DEFECT, TaskViewModel.suggestedResult(item, BigDecimal("4.9")))
        assertNull(TaskViewModel.suggestedResult(item, null))
        assertNull(TaskViewModel.suggestedResult(item.copy(minValue = null, maxValue = null), BigDecimal.ONE))

        assertEquals("17+525", formatKp(BigDecimal("17525")))
        assertEquals("-0+077.96", formatKp(BigDecimal("-77.96")))
        assertEquals("KP 17+000 – 17+400", kpRange(BigDecimal("17000"), BigDecimal("17400.000")))
        assertEquals("KP 17+525", kpRange(BigDecimal("17525"), BigDecimal("17525.000")))
        assertNull(kpRange(null, null))
    }

    // ---- apoyo

    private fun rule(block: suspend () -> Unit) = (runCatching { runBlocking { block() } }.exceptionOrNull() as MaintenanceRuleException).rule

    private fun synchronizer(username: String, read: Boolean = true, write: Boolean = true, stock: Boolean = false): MaintenanceSynchronizer {
        val roles = listOfNotNull("maintenance-read".takeIf { read }, "maintenance-write".takeIf { write }).joinToString(",") { "\"$it\"" }
        val payload = """{"sub":"u-1","preferred_username":"$username","exp":${now.epochSecond + 3600},"resource_access":{"mto-maintenance-api":{"roles":[$roles]}${if (stock) ""","mto-stock-api":{"roles":["stock-read"]}""" else ""}}}"""
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val token = TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r", null, now.epochSecond + 3600)
        val sessions = SessionManager(NoOidc, FixedStore(token), clock, scope)
        runBlocking { sessions.accessToken() }

        val client = NetworkModule.apiHttpClient(ApiErrorInterceptor(), CorrelationIdInterceptor(), BearerInterceptor(sessions))
        val retrofit = NetworkModule.retrofit(ApiConfig(server.url("/").toString()), client, NetworkModule.json())
        val api = retrofit.create(MaintenanceApi::class.java)
        outbox = MaintenanceOutbox(database, api, clock, TaskEventChannel { draft -> inTheCut.also { if (it) offered += draft } }, MaintenancePushRequester { pushRequests++ })
        val synchronizer = MaintenanceSynchronizer(
            api, database.maintenanceDao(), database.maintenanceOutboxDao(), outbox, database.syncStateDao(), retrofit.create(StockApi::class.java), database.stockDao(),
            LocalDataOwner(database, Dispatchers.Unconfined), sessions, clock,
        )
        repository = MaintenanceRepository(
            database.maintenanceDao(), database.maintenanceOutboxDao(), database.referenceDao(), database.stockDao(), database.syncStateDao(), synchronizer, outbox,
            sessions, MaintenancePushRequester { pushRequests++ }, scope,
        )
        return synchronizer
    }

    /** mto-maintenance simulado, con claves de más para probar que se ignoran. Ni iniciar ni completar son idempotentes, como allí. */
    private class Service : Dispatcher() {
        val requests = CopyOnWriteArrayList<okhttp3.HttpUrl>()
        data class Write(val method: String, val path: String, val body: String, val contentType: String?)
        val writes = CopyOnWriteArrayList<Write>()
        @Volatile var down = false
        @Volatile var loseAnswerOf: String? = null
        @Volatile var refuseStart = false
        @Volatile var shiftStatus = "IN_PROGRESS"
        @Volatile var starts = 0
        @Volatile var completions = 0
        private val status = ConcurrentHashMap(mapOf("tk-1" to "PENDING", "tk-2" to "PENDING"))
        private val answers = ConcurrentHashMap<String, String>()
        @Volatile var shiftStarts = 0
        @Volatile var refuseDefect = false
        val defects = CopyOnWriteArrayList<String>()
        val inspections = CopyOnWriteArrayList<String>()
        private val reader = Json { ignoreUnknownKeys = true }

        fun <T> requested(path: String, read: (okhttp3.HttpUrl) -> T): List<T> = requests.filter { it.encodedPath == path }.map(read)

        fun written(method: String, suffix: String) = writes.filter { it.method == method && it.path.endsWith(suffix) }

        private fun task(id: String): String = when (id) {
            "tk-1" -> """{"id":"tk-1","orderId":"o-1","sequence":1,"description":"Revision del perfil","status":"${status["tk-1"]}","shiftId":"s-1",
                "asset":{"id":"a-1","code":"PRF-0001","name":"12-2.27","type":"PROFILE","trackId":7,"startKp":17000.000,"endKp":17000.000},
                "taskTypeCodes":["RG-01","RP-99"],"defectsFound":${if (status["tk-1"] == "COMPLETED") "\"Del servicio\"" else "null"},
                "checkItems":[{"id":"ci-2","code":"MEN","label":"Estado de la mensula","requiresMeasure":false,"orderIndex":2${answers["ci-2"].orEmpty()}},
                              {"id":"ci-1","code":"ALT","label":"Altura del hilo","unit":"m","minValue":5.000,"maxValue":5.300,"requiresMeasure":true,"orderIndex":1${answers["ci-1"].orEmpty()}}],
                "version":3,"audit":{}}"""
            else -> """{"id":"tk-2","orderId":"o-1","sequence":2,"status":"${status["tk-2"]}","shiftId":"s-1",
                "asset":{"id":"a-2","code":"DSC-0009","name":"HSA-NS5","type":"DISCONNECTOR","trackId":7,"startKp":17400.5},"taskTypeCodes":[],"checkItems":[]}"""
        }

        private fun shift() = """{"id":"s-1","code":"SH-000001","shiftDate":"2026-12-22","team":{"id":"t-a","code":"A","name":"Equipo A"},"possessionType":"FULL",
                            "plannedStart":"2026-12-22T22:00:00Z","plannedEnd":"2026-12-23T03:30:00Z","executionPackageId":4,"trackIds":[7],"startKp":17000,"endKp":17400.5,
                            "teamLeader":{"id":"p-1","fullName":"Ana Ruiz","username":"ana.ruiz"},"supervisor":null,
                            "linemen":[{"id":"p-2","fullName":"Luis Gil"},{"id":"p-3","code":"E-003"}],
                            "vehicles":[{"vehicleId":"v-1","code":"V-01","name":"Dresina","parking":null}],
                            "instruments":[{"id":"i-1","code":"TEL-01","name":"Telurometro","calibrationExpiresOn":"2027-01-01"}],
                            "status":"$shiftStatus","version":2,"audit":{}}"""

        private fun problem(code: Int, errorCode: String, message: String) =
            MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body("""{"status":$code,"errorCode":"$errorCode","message":"$message"}""").build()

        private fun json(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()

        private fun page(content: String) = json("""{"content":[$content],"page":{"number":0,"size":100,"totalElements":3,"totalPages":1}}""")

        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.url
            val path = url.encodedPath
            if (down) return problem(503, "GW-503", "Servicio no disponible")
            if (request.method != "GET") {
                writes += Write(request.method, path, request.body?.utf8().orEmpty(), request.headers["Content-Type"]?.substringBefore(';'))
                val lost = loseAnswerOf?.takeIf { path.endsWith(it) }?.also { loseAnswerOf = null } != null
                val body = request.body?.utf8().orEmpty()
                val answer: String? = when {
                    path == "/api/maintenance/shifts/s-1/start" -> {
                        if (shiftStatus != "PLANNED") return problem(409, "TRN-001", "Shift is $shiftStatus and cannot be started")
                        shiftStatus = "IN_PROGRESS"
                        shiftStarts++
                        shift()
                    }
                    path == "/api/maintenance/shifts/s-1/close" -> {
                        if (shiftStatus != "IN_PROGRESS") return problem(409, "TRN-001", "Shift is $shiftStatus and cannot be closed")
                        shiftStatus = "CLOSED"
                        shift()
                    }
                    path == "/api/maintenance/defects" -> {
                        if (refuseDefect) return problem(403, "SCP-403", "Queda fuera de tu ambito")
                        val sent = reader.parseToJsonElement(body).jsonObject
                        val n = defects.size + 1
                        """{"id":"d-$n","code":"DEF-00000$n","asset":{"id":${sent["assetId"]}},"severity":${sent["severity"]},"description":${sent["description"]},"detectedAt":${sent["detectedAt"]}}"""
                            .also { defects += it }
                    }
                    path == "/api/maintenance/inspections" -> {
                        val sent = reader.parseToJsonElement(body).jsonObject
                        val n = inspections.size + 1
                        """{"id":"in-$n","code":"INS-00000$n","result":${sent["result"]},"description":${sent["description"] ?: "null"},"shiftId":${sent["shiftId"]},
                            "items":[{"id":"ii-1","code":"ALT","label":"Altura del hilo","orderIndex":1},{"id":"ii-2","code":"MEN","label":"Estado de la mensula","orderIndex":2}]}"""
                            .also { inspections += it }
                    }
                    path.startsWith("/api/maintenance/inspections/") -> inspections.first()
                    else -> null
                }
                if (answer != null) return if (lost) problem(504, "GW-504", "Sin respuesta") else json(answer)
                val id = Regex("/tasks/([^/]+)").find(path)!!.groupValues[1]
                when {
                    path.endsWith("/start") -> {
                        if (refuseStart) return problem(409, "TRN-001", "La orden no esta en curso")
                        if (status[id] != "PENDING") return problem(409, "TRN-001", "Task is ${status[id]} and cannot be started")
                        status[id] = "IN_PROGRESS"
                        starts++
                    }
                    path.endsWith("/complete") -> {
                        if (status[id] != "PENDING" && status[id] != "IN_PROGRESS") return problem(409, "TRN-001", "Task is ${status[id]} and cannot be completed")
                        status[id] = "COMPLETED"
                        completions++
                    }
                    path.contains("/check-items/") -> {
                        answers[path.substringAfterLast('/')] = "," + body.removePrefix("{").removeSuffix("}")
                    }
                }
                return if (lost) problem(504, "GW-504", "Sin respuesta") else json(task(id))
            }
            requests += url
            return when (path) {
                "/api/maintenance/teams" -> json(
                    """[{"id":"t-a","code":"A","name":"Equipo A","active":true,"synchronizedFromResources":true,
                         "leader":{"id":"p-1","fullName":"Ana Ruiz","username":"ana.ruiz"},"supervisor":null,
                         "members":[{"id":"p-2","fullName":"Luis Gil","username":"luis.gil"},{"id":"p-3","code":"E-003","username":null}]},
                        {"id":"t-b","code":"B","name":"Equipo B","active":true,"leader":{"id":"p-9","username":"otro.jefe"},"members":[]}]""",
                )
                "/api/maintenance/task-types" -> json("""[{"id":"x","code":"RG-01","description":"Revision general del perfil","functionalGroup":"G1","active":true}]""")
                "/api/maintenance/shifts" -> page(
                    listOfNotNull(
                        shift(),
                        """{"id":"s-2","code":"SH-000002","shiftDate":"2026-12-23","team":{"id":"t-a","code":"A","name":"Equipo A"},"possessionType":"PARTIAL","trackIds":[7],"status":"PLANNED"}""",
                        """{"id":"s-3","code":"SH-000003","shiftDate":"2026-12-24","team":{"id":"t-a","code":"A"},"trackIds":[],"status":"CANCELLED"}""",
                        """{"id":"s-4","code":"SH-000004","shiftDate":"2026-12-22","team":{"id":"t-b","code":"B"},"trackIds":[],"status":"PLANNED"}""".takeIf { url.queryParameter("teamId") == null },
                    ).joinToString(","),
                )
                "/api/maintenance/shifts/s-1/tasks" -> json(
                    """[${task("tk-2")},${task("tk-1")},{"id":"tk-3","orderId":"o-1","status":"CANCELLED","asset":{"name":"cancelada"},"checkItems":[]}]""",
                )
                "/api/maintenance/shifts/s-2/tasks" -> json("""[{"id":"tk-9","orderId":"o-2","status":"PENDING","asset":{"id":"a-9","code":"PRF-0002","trackId":7,"startKp":18000},"checkItems":[]}]""")
                "/api/maintenance/shifts/s-4/tasks" -> json("[]")
                "/api/maintenance/shifts/s-1" -> json(shift())
                "/api/maintenance/inspection-templates" -> json(
                    """[{"id":"x","assetType":"PROFILE","version":2,"active":true,"items":[{"code":"MEN","label":"Estado de la mensula","orderIndex":2},
                          {"code":"ALT","label":"Altura del hilo","unit":"m","minValue":5.000,"maxValue":5.300,"requiresMeasure":true,"orderIndex":1}]},
                        {"id":"y","assetType":"PROFILE","version":1,"active":false,"items":[{"code":"OLD","label":"De antes","orderIndex":1}]}]""",
                )
                "/api/maintenance/defects" -> page(defects.joinToString(","))
                "/api/maintenance/inspections" -> page(inspections.joinToString(","))
                "/api/stock/materials" -> page("""{"id":"m-1","code":"M-001","name":"Cable de cobre","unitOfMeasure":"m","active":true},{"id":"m-2","code":"M-002","name":"Grifa"}""")
                "/api/stock/warehouses" -> page("""{"id":"w-1","code":"ALM","name":"Almacen central"}""")
                "/api/maintenance/orders/o-1/tasks/tk-1" -> json(task("tk-1"))
                "/api/maintenance/orders/o-1/tasks/tk-2" -> json(task("tk-2"))
                else -> MockResponse.Builder().code(404).build()
            }
        }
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
