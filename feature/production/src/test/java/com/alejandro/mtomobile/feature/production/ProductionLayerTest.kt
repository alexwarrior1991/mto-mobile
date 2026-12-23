package com.alejandro.mtomobile.feature.production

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
        val repository = ProductionRepository(database.referenceDao(), database.reportDao(), database.syncStateDao(), sync, scope)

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
        val repository = ProductionRepository(database.referenceDao(), database.reportDao(), database.syncStateDao(), sync, scope)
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

    // ---- apoyo

    private fun synchronizer(username: String, userId: String = "u-1", productionRead: Boolean = true, configRead: Boolean = true): ProductionSynchronizer {
        val roles = buildList {
            if (productionRead) add(""""mto-production-api":{"roles":["production-read"]}""")
            if (configRead) add(""""mto-configuration-api":{"roles":["config-read"]}""")
        }.joinToString(",")
        val payload = """{"sub":"$userId","preferred_username":"$username","exp":${now.epochSecond + 3600},"resource_access":{$roles}}"""
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val token = TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r", null, now.epochSecond + 3600)
        val sessions = SessionManager(NoOidc, FixedStore(token), clock, scope)
        runBlocking { sessions.accessToken() }

        val client = NetworkModule.apiHttpClient(ApiErrorInterceptor(), CorrelationIdInterceptor(), BearerInterceptor(sessions))
        val retrofit = NetworkModule.retrofit(ApiConfig(server.url("/").toString()), client, NetworkModule.json())
        return ProductionSynchronizer(
            api = retrofit.create(ProductionApi::class.java),
            configurationApi = retrofit.create(ConfigurationApi::class.java),
            referenceDao = database.referenceDao(),
            reportDao = database.reportDao(),
            syncStateDao = database.syncStateDao(),
            owner = LocalDataOwner(database, Dispatchers.Unconfined),
            sessions = sessions,
            clock = clock,
        )
    }

    /** El gateway simulado: las respuestas de mto-production y de mto-configuration, con claves de más para probar que se ignoran. */
    private class Gateway : Dispatcher() {
        val requests = CopyOnWriteArrayList<okhttp3.HttpUrl>()
        @Volatile var reportVersion = 7
        @Volatile var reports = true
        @Volatile var failElements = false

        fun <T> requested(path: String, read: (okhttp3.HttpUrl) -> T): List<T> = requests.filter { it.encodedPath == path }.map(read).sortedBy { it.toString() }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.url
            requests += url
            val page = url.queryParameter("page")?.toInt() ?: 0
            return when (url.encodedPath) {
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
                        """{"id":"r-1","code":"PR-000012","reportDate":"2026-12-22","shift":"NIGHT","status":"DRAFT","teamId":"t-1","teamCode":"C1",
                            "teamName":"Catenaria 1","executionPackageId":4,"entries":2,"people":2,"personHours":16.5,"version":$reportVersion}"""
                    } else {
                        ""
                    },
                )
                "/api/production/daily-reports/r-1" -> json(
                    """{"id":"r-1","code":"PR-000012","reportDate":"2026-12-22","shift":"NIGHT","status":"DRAFT","teamId":"t-1","teamCode":"C1",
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
                        "audit":{"createdBy":"ana.ruiz"}}""",
                )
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
