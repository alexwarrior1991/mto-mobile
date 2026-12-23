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
import com.alejandro.mtomobile.core.network.ApiConfig
import com.alejandro.mtomobile.core.network.ApiErrorInterceptor
import com.alejandro.mtomobile.core.network.BearerInterceptor
import com.alejandro.mtomobile.core.network.CorrelationIdInterceptor
import com.alejandro.mtomobile.core.network.NetworkModule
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

    private fun synchronizer(username: String, read: Boolean = true, write: Boolean = true): MaintenanceSynchronizer {
        val roles = listOfNotNull("maintenance-read".takeIf { read }, "maintenance-write".takeIf { write }).joinToString(",") { "\"$it\"" }
        val payload = """{"sub":"u-1","preferred_username":"$username","exp":${now.epochSecond + 3600},"resource_access":{"mto-maintenance-api":{"roles":[$roles]}}}"""
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val token = TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r", null, now.epochSecond + 3600)
        val sessions = SessionManager(NoOidc, FixedStore(token), clock, scope)
        runBlocking { sessions.accessToken() }

        val client = NetworkModule.apiHttpClient(ApiErrorInterceptor(), CorrelationIdInterceptor(), BearerInterceptor(sessions))
        val api = NetworkModule.retrofit(ApiConfig(server.url("/").toString()), client, NetworkModule.json()).create(MaintenanceApi::class.java)
        outbox = MaintenanceOutbox(database, api, clock)
        val synchronizer = MaintenanceSynchronizer(
            api, database.maintenanceDao(), database.maintenanceOutboxDao(), outbox, database.syncStateDao(),
            LocalDataOwner(database, Dispatchers.Unconfined), sessions, clock,
        )
        repository = MaintenanceRepository(
            database.maintenanceDao(), database.maintenanceOutboxDao(), database.referenceDao(), database.syncStateDao(), synchronizer, outbox,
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
                val id = Regex("/tasks/([^/]+)").find(path)!!.groupValues[1]
                val lost = loseAnswerOf?.takeIf { path.endsWith(it) }?.also { loseAnswerOf = null } != null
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
                        val body = request.body?.utf8().orEmpty()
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
                        """{"id":"s-1","code":"SH-000001","shiftDate":"2026-12-22","team":{"id":"t-a","code":"A","name":"Equipo A"},"possessionType":"FULL",
                            "plannedStart":"2026-12-22T22:00:00Z","plannedEnd":"2026-12-23T03:30:00Z","executionPackageId":4,"trackIds":[7],"startKp":17000,"endKp":17400.5,
                            "teamLeader":{"id":"p-1","fullName":"Ana Ruiz","username":"ana.ruiz"},"supervisor":null,
                            "linemen":[{"id":"p-2","fullName":"Luis Gil"},{"id":"p-3","code":"E-003"}],
                            "vehicles":[{"vehicleId":"v-1","code":"V-01","name":"Dresina","parking":null}],
                            "instruments":[{"id":"i-1","code":"TEL-01","name":"Telurometro","calibrationExpiresOn":"2027-01-01"}],
                            "status":"$shiftStatus","version":2,"audit":{}}""",
                        """{"id":"s-2","code":"SH-000002","shiftDate":"2026-12-23","team":{"id":"t-a","code":"A","name":"Equipo A"},"possessionType":"PARTIAL","trackIds":[7],"status":"PLANNED"}""",
                        """{"id":"s-3","code":"SH-000003","shiftDate":"2026-12-24","team":{"id":"t-a","code":"A"},"trackIds":[],"status":"CANCELLED"}""",
                        """{"id":"s-4","code":"SH-000004","shiftDate":"2026-12-22","team":{"id":"t-b","code":"B"},"trackIds":[],"status":"PLANNED"}""".takeIf { url.queryParameter("teamId") == null },
                    ).joinToString(","),
                )
                "/api/maintenance/shifts/s-1/tasks" -> json(
                    """[${task("tk-2")},${task("tk-1")},{"id":"tk-3","orderId":"o-1","status":"CANCELLED","asset":{"name":"cancelada"},"checkItems":[]}]""",
                )
                "/api/maintenance/shifts/s-2/tasks" -> json("""[{"id":"tk-9","orderId":"o-2","status":"PENDING","asset":{"code":"PRF-0002","trackId":7,"startKp":18000},"checkItems":[]}]""")
                "/api/maintenance/shifts/s-4/tasks" -> json("[]")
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
