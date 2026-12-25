package com.alejandro.mtomobile.feature.infrastructure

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** La consulta de infraestructura en JVM: Retrofit de verdad contra un mto-configuration simulado, y la base de verdad. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InfrastructureLayerTest {

    private val now = Instant.parse("2026-12-24T08:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = MockWebServer()
    private val service = Service()
    private lateinit var database: MtoDatabase
    private lateinit var repository: InfrastructureRepository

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
    fun theBaseComesAtOnceAndAPackageIsDownloadedWhenAsked() = runBlocking {
        val sync = synchronizer()
        assertEquals(InfraSync.DONE, sync.sync())

        // Lo de siempre (paquetes, estaciones, vías) y nada más: los perfiles no se piden hasta que se pide su paquete.
        assertEquals(InfrastructureSynchronizer.BASE_KINDS.toSet(), service.requests.map { it.first }.toSet())
        assertEquals(mapOf(InfraKind.PACKAGES to 1, InfraKind.STATIONS to 2, InfraKind.TRACKS to 2), repository.counts().first())
        assertEquals(listOf("VIA 1", "VIA 2"), repository.tracksOfStation(10).first().map { it.name })
        assertEquals(listOf("VIA 1"), repository.tracksOfStation(11).first().map { it.name })
        assertEquals(listOf("MOM", "NET"), repository.stationsOfTrack(100).first().map { it.name })
        assertEquals(listOf("MOM", "NET"), repository.ofPackage(InfraKind.STATIONS, 1).first().map { it.name })
        assertFalse(repository.downloadOf(1).first().downloaded)

        // Se pide el paquete: lo suyo se filtra en el servicio por su id, y los perfiles, página a página.
        service.requests.clear()
        assertEquals(InfraSync.DONE, sync.download(1))
        assertEquals(InfrastructureSynchronizer.PACKAGE_KINDS.toSet(), service.requests.map { it.first }.toSet())
        assertTrue(service.filters.all { it.contains("\"executionPackageId\":1") })
        assertEquals(listOf(0, 1), service.requests.filter { it.first == InfraKind.PROFILES }.map { it.second }.sorted())
        assertEquals(100, service.sizes.getValue(InfraKind.PROFILES))
        assertEquals(mapOf(InfraKind.PACKAGES to 1, InfraKind.STATIONS to 2, InfraKind.TRACKS to 2, InfraKind.PROFILES to 3,
            InfraKind.DISCONNECTORS to 2, InfraKind.INSULATORS to 1, InfraKind.ACCESS_POINTS to 1), repository.counts().first())
        val download = repository.downloadOf(1).first()
        assertEquals(now.toEpochMilli(), download.syncedAt)
        assertFalse(download.busy)
        assertNull(sync.progress.value)

        // Los perfiles de una vía salen en su orden físico, no en el de llegada, con lo principal para su lista.
        val profiles = repository.ofTrack(InfraKind.PROFILES, 100).first()
        assertEquals(listOf("P-001", "P-002", "P-003"), profiles.map { it.name })
        assertEquals("HEB200 · C1 / C2", profiles[1].detail)
        assertEquals("17+525", formatKp(profiles[0].kp))
        // Todo lo de un paquete queda a su nombre, también lo que no dice el suyo.
        assertEquals(3, repository.ofPackage(InfraKind.PROFILES, 1).first().size)

        // Un seccionador en un poste es de la vía de su poste; el que dice la suya, de esa.
        assertEquals(listOf("SEC-A", "SEC-B"), repository.ofTrack(InfraKind.DISCONNECTORS, 100).first().map { it.name })
        assertEquals("17525", repository.ofTrack(InfraKind.DISCONNECTORS, 100).first().first().kp)

        // La ficha de un perfil sale entera de su foto: sus ménsulas con su brazo, y sus seccionadores.
        val profile = repository.profile(1001).first()!!
        assertEquals("P-002", profile.profileId)
        assertEquals(listOf("C1", "C2"), profile.arms.map { it.cantileverType?.code })
        assertEquals("-20", profile.arms[0].stagger)
        assertEquals(1150L, profile.arms[0].steadyArm?.length)
        assertEquals(listOf("SEC-A"), profile.onThePole.map { it.name })
        assertEquals("1:9", repository.insulator(300).first()!!.switches!!.single().turnoutDenominator.let { "1:$it" })
        assertEquals("110176.000", repository.accessPoint(400).first()!!.kp)

        // Lo que se guarda dice de cuándo es.
        assertEquals(now.toEpochMilli(), repository.syncState.first()!!.lastSyncedAt)

        // Otro paquete, sin nada suyo, no toca lo del primero.
        assertEquals(InfraSync.DONE, sync.download(2))
        assertEquals(3, repository.ofPackage(InfraKind.PROFILES, 1).first().size)
        assertTrue(repository.downloadOf(2).first().downloaded)
    }

    @Test
    fun theSearchIgnoresCaseAndAccentsAndTreatsWildcardsAsText() = runBlocking {
        val sync = synchronizer()
        sync.sync()
        sync.download(1)
        // Por nombre o por lo que lo acompaña (el nombre completo de una estación), sin mayúsculas ni tildes.
        assertEquals(listOf("MOM"), repository.search("modiin mérkaz").first().map { it.name })
        // Lo que empieza por lo escrito, primero; detrás, lo que lo contiene (el seccionador de ese poste).
        assertEquals(listOf("P-001", "P-002", "P-003", "SEC-A"), repository.search("p-00").first().map { it.name })
        assertEquals(listOf("P-002"), repository.search("HEB200").first().map { it.name })
        // Un comodín de SQL que escriba la persona es texto, no «cualquier cosa».
        assertTrue(repository.search("%").first().isEmpty())
        assertTrue(repository.search("P_001").first().isEmpty())
    }

    @Test
    fun whatWasDownloadedStaysWithoutCoverageIsRefreshedWithItAndCanBeRemoved() = runBlocking {
        val sync = synchronizer()
        sync.sync()
        sync.download(1)

        // El servicio deja de contestar a media descarga: lo de antes sigue, sigue siendo de entonces, y se dice que falló.
        service.failing = InfraKind.DISCONNECTORS
        assertEquals(InfraSync.OFFLINE, sync.download(1))
        assertEquals(3, repository.ofTrack(InfraKind.PROFILES, 100).first().size)
        assertEquals(2, repository.ofTrack(InfraKind.DISCONNECTORS, 100).first().size)
        val failed = repository.downloadOf(1).first()
        assertEquals(now.toEpochMilli(), failed.syncedAt)
        assertEquals(InfrastructureSynchronizer.NO_ANSWER, failed.error)

        // Sin cobertura para lo de siempre, tampoco se toca nada.
        service.failing = InfraKind.TRACKS
        assertEquals(InfraSync.OFFLINE, sync.sync())
        assertEquals(2, repository.byKind(InfraKind.TRACKS).first().size)

        // Con cobertura, actualizar vuelve a traer los paquetes descargados: lo que el servicio ya no da deja de verse.
        service.failing = null
        service.rows[InfraKind.PROFILES] = service.rows.getValue(InfraKind.PROFILES).filterNot { it.contains("P-003") }
        service.requests.clear()
        assertEquals(InfraSync.DONE, sync.sync())
        assertEquals(listOf("P-001", "P-002"), repository.ofTrack(InfraKind.PROFILES, 100).first().map { it.name })
        assertNull(repository.downloadOf(1).first().error)
        assertTrue(service.requests.any { it.first == InfraKind.PROFILES })

        // Quitar un paquete se lleva lo suyo; sus vías y estaciones se siguen viendo, y actualizar ya no lo pide.
        sync.remove(1)
        assertTrue(repository.ofTrack(InfraKind.PROFILES, 100).first().isEmpty())
        assertTrue(repository.ofTrack(InfraKind.DISCONNECTORS, 100).first().isEmpty())
        assertEquals(2, repository.byKind(InfraKind.TRACKS).first().size)
        assertFalse(repository.downloadOf(1).first().downloaded)
        service.requests.clear()
        sync.sync()
        assertTrue(service.requests.none { it.first in InfrastructureSynchronizer.PACKAGE_KINDS })

        val before = server.requestCount
        val denied = synchronizer(allowed = false)
        assertEquals(InfraSync.NOT_ALLOWED, denied.sync())
        assertEquals(InfraSync.NOT_ALLOWED, denied.download(1))
        assertEquals(before, server.requestCount)
        assertFalse(repository.allowed.first())
    }

    @Test
    fun aNumberIsSaidAsTheServiceGaveItAndAKpAsKilometrePlusMetres() {
        assertEquals("17+525", formatKp("17525"))
        assertEquals("17+525.5", formatKp("17525.500"))
        assertEquals("0+077.96", formatKp("77.96"))
        // Un poste de antes del origen de la kilometración va en negativo.
        assertEquals("-0+077.96", formatKp("-77.960"))
        assertEquals("110+176", formatKp("110176.000"))
        assertEquals("", formatKp(null))
        assertEquals("K-12", formatKp("K-12"))
        assertEquals("52.5", plainNumber("52.500"))
        assertEquals("0", plainNumber("0.000"))
        assertEquals("1234567890123.123456", plainNumber("1234567890123.123456"))
        assertEquals("modiin merkaz", searchable("  Modi'in Mérkaz ").replace("'", ""))
    }

    @Test
    fun theSectionOfAProfileIsToScaleAndWhatIsMissingIsAssumed() {
        val profile = ProfileData(
            id = 1, profileId = "P-002", poleGaugeLocation = "2800", railPoleDistance = "500", heightCantileverSupport = "6200",
            cantilevers = listOf(
                CantileverData(cwHeight = "5.3", stagger = "-20", catenaryHeight = "1.4", armAngle = "-8", steadyArm = SteadyArmData(length = 1150)),
                CantileverData(cwHeight = "5.25", stagger = "20", catenaryHeight = "1.4"),
            ),
        )
        val section = profileSection(profile)
        // El poste a la izquierda, con la cara a su distancia del eje; la base, bajo el carril, y la ménsula a su altura desde la base.
        assertFalse(section.tunnel)
        assertEquals(2800.0, section.gauge.drawn, 0.0)
        assertEquals(-500.0, section.baseY, 0.0)
        assertEquals(5700.0, section.hingeY, 0.0)
        assertEquals("2800 mm", section.gaugeText)
        // El hilo a su altura (m) y a su descentramiento (cm): negativo hacia el poste, positivo hacia el otro lado.
        assertEquals(Point(-200.0, 5300.0), section.arms[0].contact)
        assertEquals(Point(-200.0, 6700.0), section.arms[0].messenger)
        assertEquals(Point(200.0, 5250.0), section.arms[1].contact)
        assertEquals("-20 cm", section.arms[0].staggerText)
        // Atirantada, el brazo sale del lado del poste; sin brazo, no se dibuja.
        assertTrue(section.arms[0].root.x < section.arms[0].contact.x)
        assertTrue(section.arms[0].withSteadyArm)
        assertFalse(section.arms[1].withSteadyArm)
        // Todo lo dibujado cabe en su marco.
        (section.arms.flatMap { listOf(it.contact, it.messenger, it.bracketEnd, it.registrationTo, it.upperHinge) }).forEach {
            assertTrue(it.x in section.left..section.right && it.y in section.bottom..section.top)
        }

        // Sin medidas se dibuja la sección tipo, y nada lleva cota; lo que se sale, en su tope.
        val bare = profileSection(ProfileData(id = 2, cantilevers = listOf(CantileverData())))
        assertTrue(bare.gauge.assumed && bare.railToBase.assumed && bare.supportHeight.assumed && bare.arms[0].cwHeight.assumed)
        assertEquals(SectionConstants.GAUGE, bare.gauge.drawn, 0.0)
        assertEquals("", bare.gaugeText)
        assertEquals(7000.0, profileSection(ProfileData(id = 3, poleGaugeLocation = "99999")).gauge.drawn, 0.0)

        // Con el desnivel negativo la base queda por encima del carril: un soporte de túnel, sin macizo.
        val tunnel = profileSection(ProfileData(id = 4, railPoleDistance = "-5200"))
        assertTrue(tunnel.tunnel)
        assertEquals(5200.0, tunnel.baseY, 0.0)
        assertEquals(tunnel.groundY, tunnel.foundationBottom, 0.0)
    }

    @Test
    fun whatHoldsTheCatenaryDecidesTheSectionADropTubeAWallSupportOrTheRigidCatenary() {
        // Lo dice el tipo de soporte y, si no, el tipo de poste (donde a veces se apunta el soporte).
        fun structureOf(supportType: String?, poleType: String?) =
            supportStructure(ProfileData(supportType = supportType?.let { LovRef(code = it) }, poleType = poleType?.let { LovRef(code = it) }))
        assertEquals(SupportStructure.MAST, structureOf(null, "HEB-240"))
        assertEquals(SupportStructure.MAST, structureOf("FLEXIBLE", "HEB-240"))
        assertEquals(SupportStructure.MAST, structureOf("S2-PS", "HEB-240"))
        assertEquals(SupportStructure.MAST, structureOf(null, null))
        listOf("S1", "S2", "S3", "S1/B7", "S1(Diag)", "s1-clamp", "C-272", "C-273b", "SF-2PR", "Beam Support", "S-1T-B1").forEach {
            assertEquals(it, SupportStructure.PORTAL, structureOf(it, "HEB-300"))
        }
        listOf("S1T", "S2T", "S3T").forEach { assertEquals(it, SupportStructure.TUNNEL, structureOf(null, it)) }
        listOf("S-1T-W", "S-1T-H", "S-2T-R", "S-1T-L", "SUPL-5 + S-1T-W").forEach { assertEquals(it, SupportStructure.WALL, structureOf(null, it)) }
        assertEquals(SupportStructure.RIGID, structureOf(" ocr  support ", "Parafil"))
        // Sin soporte que lo diga: rígida si todas sus ménsulas lo son; de muro si la base está por encima del carril.
        assertEquals(SupportStructure.RIGID, supportStructure(ProfileData(cantilevers = listOf(CantileverData(cantileverType = LovRef(code = "OCR"))))))
        assertEquals(SupportStructure.WALL, supportStructure(ProfileData(railPoleDistance = "-4960")))

        // Un pendolón de pórtico: el tubo baja del dintel hasta su base, por encima del carril, sin macizo.
        val arm = CantileverData(cwHeight = "5.3", stagger = "-20", catenaryHeight = "1.4", steadyArm = SteadyArmData(length = 1150))
        val portal = profileSection(
            ProfileData(poleGaugeLocation = "1782", railPoleDistance = "-5327", heightCantileverSupport = "200", supportType = LovRef(code = "S2"), cantilevers = listOf(arm)),
        )
        assertEquals(SupportStructure.PORTAL, portal.structure)
        assertTrue(portal.tunnel)
        assertEquals(5327.0, portal.baseY, 0.0)
        assertEquals(5327.0, portal.tube!!.from, 0.0)
        assertEquals(portal.structureY, portal.tube!!.to, 0.0)
        assertTrue(portal.arms.all { it.upperHinge.y < portal.tube!!.to })
        assertEquals(portal.groundY, portal.foundationBottom, 0.0)
        assertTrue(portal.top >= portal.structureY + SectionConstants.BEAM_DEPTH)
        // Uno de túnel cuelga de la bóveda, que en los bordes es más baja que en su clave.
        val drop = profileSection(
            ProfileData(poleGaugeLocation = "1499", railPoleDistance = "-5114", heightCantileverSupport = "200", poleType = LovRef(code = "S1T"), cantilevers = listOf(arm)),
        )
        assertEquals(SupportStructure.TUNNEL, drop.structure)
        assertTrue(drop.tube!!.to < drop.structureY)
        assertEquals(drop.vaultY(-1499.0 - 80), drop.tube!!.to, 0.001)
        // Sin medidas, un pendolón se dibuja con las típicas de un pendolón, no con las de un poste.
        val bareDrop = profileSection(ProfileData(supportType = LovRef(code = "S1"), cantilevers = listOf(arm)))
        assertEquals(listOf(5200.0, 1800.0, 5400.0), listOf(bareDrop.baseY, bareDrop.gauge.drawn, bareDrop.hingeY))
        assertTrue(bareDrop.gauge.assumed && bareDrop.railToBase.assumed)

        // La catenaria rígida: ni poste, ni ménsula, ni sustentador. El hilo en la boca del carril conductor, colgado
        // de la bóveda por su aislador, su travesaño y sus dos varillas.
        val rigid = profileSection(
            ProfileData(
                supportType = LovRef(code = "OCR SUPPORT"), poleType = LovRef(code = "Parafil"),
                cantilevers = listOf(
                    CantileverData(cwHeight = "4.6", stagger = "-20", cantileverType = LovRef(code = "OCR")),
                    CantileverData(cwHeight = "4.65", stagger = "25", cantileverType = LovRef(code = "OCR")),
                ),
            ),
        )
        assertEquals(SupportStructure.RIGID, rigid.structure)
        assertNull(rigid.tube)
        val first = rigid.arms[0]
        val support = first.rigid!!
        assertEquals(Point(-200.0, 4600.0), first.contact)
        assertEquals(4600 + SectionConstants.RIGID_RAIL_HEIGHT, support.railTop, 0.0)
        assertEquals(support.railTop + SectionConstants.RIGID_INSULATOR, support.barY, 0.0)
        support.rods.forEach {
            assertEquals(support.barY, it.from, 0.0)
            assertEquals(rigid.vaultY(it.x), it.to, 0.001)
            assertTrue(it.to > it.from)
        }
        assertEquals(Point(250.0, 4650.0), rigid.arms[1].contact)
        // Sus cotas: la altura de cada hilo y su descentramiento; la del sistema no existe.
        assertEquals(listOf("4.6 m", "", "-20 cm"), listOf(first.cwText, first.systemText, first.staggerText))
        assertTrue(first.systemHeight.assumed)
        // Todo cabe en su marco, con la bóveda encima.
        assertTrue(support.barX1 > rigid.left && rigid.arms[1].rigid!!.barX2 < rigid.right)
        assertTrue(rigid.top >= rigid.structureY + SectionConstants.VAULT_DEPTH)
        // Un poste sigue siendo un poste.
        val mast = profileSection(ProfileData(poleGaugeLocation = "2800", railPoleDistance = "500", poleType = LovRef(code = "HEB-240"), cantilevers = listOf(arm)))
        assertEquals(SupportStructure.MAST, mast.structure)
        assertNull(mast.tube)
        assertNull(mast.arms[0].rigid)
    }

    @Test
    fun theSchematicPutsEachInsulatorBetweenItsPolesAndEachPoleInItsStation() {
        fun pole(id: Long, kp: String, stagger: String? = null) =
            ProfileData(id = id, profileId = "P-$id", kp = kp, span = "50.000", cantilevers = listOfNotNull(stagger?.let { CantileverData(stagger = it) }))
        // Una vía con la kilometración reiniciada: del 17+950 salta al 0+000.
        val profiles = listOf(pole(1, "17850", "-20"), pole(2, "17900", "20"), pole(3, "17950"), pole(4, "0"), pole(5, "50"), pole(6, "100"))
        val insulators = listOf(
            InsulatorData(id = 1, name = "AS-1", kp = "17925", installationType = "IN_TRACK"),
            // En la kilometración nueva: el salto (17950 → 0) también lo contiene, pero no es un vano.
            InsulatorData(id = 2, name = "AS-2", kp = "75", installationType = "TRACK_CONNECTION"),
            InsulatorData(id = 3, name = "AS-3", kp = "17800"),
            InsulatorData(id = 4, name = "AS-4", kp = "9000"),
        )
        val schematic = trackSchematic(profiles, insulators, listOf(StationMark("MOM", 17860.0), StationMark("MOM", 17925.0), StationMark("NET", 60.0)))

        assertEquals(listOf("P-1", "P-2", "P-3", "P-4", "P-5", "P-6"), schematic.poles.map { it.code })
        assertEquals("17+850", schematic.poles[0].kp)
        assertEquals("50", schematic.poles[0].span)
        assertEquals(-20.0, schematic.poles[0].stagger!!, 0.0)
        assertNull(schematic.poles[2].stagger)

        // Cada uno en su vano, a su fracción; el de antes del primer poste, delante; el que no es de la vía, fuera.
        assertEquals(listOf("AS-3" to -0.5, "AS-1" to 1.5, "AS-2" to 4.5), schematic.insulators.map { it.name to it.slot })
        assertEquals(listOf(false, true), schematic.insulators.filter { it.name != "AS-3" }.map { it.branch })
        assertEquals(listOf("AS-4"), schematic.outside.map { it.name })

        // La estación de cada poste: de lo primero a lo último de lo suyo en la vía, y su nombre donde empieza.
        assertEquals(listOf("MOM", "MOM", "MOM", null, "NET", null), schematic.poles.map { it.station })
        assertEquals(listOf(true, false, false, false, true, false), schematic.poles.map { it.stationStart })

        // Sin KP no se sitúa nada, y no rompe.
        assertNull(slotOf(10.0, listOf(null, null)))
        assertNotNull(trackSchematic(emptyList(), insulators))
    }

    private fun synchronizer(allowed: Boolean = true): InfrastructureSynchronizer {
        val roles = if (allowed) "\"config-read\"" else ""
        val payload = """{"sub":"u-1","preferred_username":"luis.gil","exp":${now.epochSecond + 3600},"resource_access":{"mto-configuration-api":{"roles":[$roles]}}}"""
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val token = TokenSet("${encoder.encodeToString("{}".toByteArray())}.${encoder.encodeToString(payload.toByteArray())}.f", "r", null, now.epochSecond + 3600)
        val sessions = SessionManager(NoOidc, FixedStore(token), clock, scope)
        runBlocking { sessions.accessToken() }
        val client = NetworkModule.apiHttpClient(ApiErrorInterceptor(), CorrelationIdInterceptor(), BearerInterceptor(sessions))
        val api = NetworkModule.retrofit(ApiConfig(server.url("/").toString()), client, NetworkModule.json()).create(InfrastructureApi::class.java)
        val synchronizer = InfrastructureSynchronizer(api, database.infraDao(), database.syncStateDao(), LocalDataOwner(database, Dispatchers.Unconfined), sessions, clock)
        repository = InfrastructureRepository(database.infraDao(), database.syncStateDao(), synchronizer, sessions, scope, Dispatchers.Unconfined)
        return synchronizer
    }

    /** mto-configuration simulado: sus siete `/filter`, con claves de más y los perfiles en dos páginas y desordenados. */
    private class Service : Dispatcher() {
        val requests = CopyOnWriteArrayList<Pair<String, Int>>()
        val filters = CopyOnWriteArrayList<String>()
        val sizes = ConcurrentHashMap<String, Int>()
        @Volatile var failing: String? = null
        val rows = ConcurrentHashMap(
            mapOf(
                InfraKind.PACKAGES to listOf("""{"id":1,"name":"EP1","enabled":true,"startDate":"2026-01-01","endDate":"2027-06-30","length":42000,"versionNumber":3}"""),
                InfraKind.STATIONS to listOf(
                    """{"id":10,"name":"MOM","fullName":"Modiin Merkaz","executionPackageId":1,"tracks":[]}""",
                    """{"id":11,"name":"NET","fullName":"Netanya","executionPackageId":1}""",
                ),
                InfraKind.TRACKS to listOf(
                    """{"id":100,"name":"VIA 1","enabled":true,"executionPackageId":1,"stationIds":[10,11],"profiles":[]}""",
                    """{"id":101,"name":"VIA 2","enabled":false,"executionPackageId":1,"stationIds":[10]}""",
                ),
                InfraKind.PROFILES to listOf(
                    """{"id":1002,"profileId":"P-003","kp":"17625","orderInTrack":3,"trackId":100,"span":50.000,"cantilevers":[]}""",
                    """{"id":1001,"profileId":"P-002","kp":"17575","orderInTrack":2,"trackId":100,"span":50.000,"poleGaugeLocation":2800,"railPoleDistance":500,
                        "heightCantileverSupport":6200,"poleType":{"id":5,"code":"HEB200","description":"HEB 200"},
                        "cantilevers":[{"id":1,"cwHeight":5.3,"stagger":-20,"catenaryHeight":1.4,"cantileverType":{"code":"C1"},"steadyArm":{"length":1150,"steadyArmType":{"code":"BA1"}}},
                                       {"id":2,"cwHeight":5.25,"stagger":20,"catenaryHeight":1.4,"cantileverType":{"code":"C2"},"steadyArm":null}],
                        "disconnectors":[{"id":200,"name":"SEC-A","disconnectorFunction":{"code":"SurgeA"}}],"sectionings":null}""",
                    """{"id":1000,"profileId":"P-001","kp":"17525","orderInTrack":1,"trackId":100,"span":50.000,"cantilevers":null,"unknownKey":{"a":1}}""",
                ),
                InfraKind.DISCONNECTORS to listOf(
                    """{"id":200,"name":"SEC-A","profileId":1000,"profileCode":"P-001","profileKp":"17525","stationId":10,"trackId":null,"onLoad":true,"driveType":"MOTOR","disconnectorFunction":{"code":"SurgeA"}}""",
                    """{"id":201,"name":"SEC-B","profileId":null,"kp":"17700","stationId":null,"trackId":100,"connectedTrackId":101}""",
                ),
                InfraKind.INSULATORS to listOf(
                    """{"id":300,"name":"AS-1","enabled":true,"stationId":10,"kp":17600.000,"installationType":"TRACK_CONNECTION","trackId":100,"connectedTrackId":101,
                        "switches":[{"code":"W31","kp":17590.000,"turnoutDenominator":9,"trackId":100}]}""",
                ),
                InfraKind.ACCESS_POINTS to listOf(
                    """{"id":400,"name":"Acceso norte","trackId":100,"stationId":11,"kp":110176.000,"kind":"PREPARED_ACCESS","side":"LEFT","roadRailAccess":true,"enabled":true,"maxAxleLoadT":22.500}""",
                ),
            ),
        )

        private fun json(code: Int, body: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val kind = request.url.encodedPath.removePrefix("/api/configuration/").removeSuffix("/filter")
            if (kind == failing) return json(503, """{"status":503}""")
            val page = request.url.queryParameter("page")!!.toInt()
            requests += kind to page
            sizes[kind] = request.url.queryParameter("size")!!.toInt()
            val body = request.body?.utf8().orEmpty()
            // Lo de un paquete se pide con su id: todo lo del ejemplo es del paquete 1.
            val ofPackage = Regex("\"executionPackageId\":(\\d+)").find(body)?.groupValues?.get(1)?.toLong()
            if (kind in InfrastructureSynchronizer.PACKAGE_KINDS) filters += body
            val all = if (ofPackage != null && ofPackage != 1L) emptyList() else rows[kind].orEmpty()
            // Los perfiles, de dos en dos, para que haya una segunda página que pedir.
            val size = if (kind == InfraKind.PROFILES) 2 else 500
            val content = all.drop(page * size).take(size)
            val pages = if (all.isEmpty()) 0 else (all.size + size - 1) / size
            return json(200, """{"content":[${content.joinToString(",")}],"page":{"number":$page,"size":$size,"totalElements":${all.size},"totalPages":$pages}}""")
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
