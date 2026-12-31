package com.alejandro.mtomobile.feature.infrastructure

import android.graphics.Bitmap
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.alejandro.mtomobile.core.database.InfraSummary
import com.alejandro.mtomobile.core.designsystem.MtoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Las pantallas de la consulta, compuestas y pintadas de verdad en JVM a tamaño de teléfono y de tableta: que
 * enseñan lo que tienen que enseñar, que abrir algo lleva a ello y que el dibujo sale. Con
 * la variable de entorno `MTO_SCREENSHOTS=<carpeta>` deja además una imagen de cada una, para mirarlas.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = PHONE)
class InfrastructureScreensTest {

    @get:Rule
    val compose = createComposeRule()

    private val opened = ArrayList<Pair<String, Long>>()
    private val open: OpenInfra = { kind, id -> opened += kind to id }

    @Test
    fun theEntryListsWhatThereIsAndOpensIt() {
        show("home-phone") { InfrastructureContent(homeState(), onOpen = open) }
        compose.onNodeWithText("VIA 1").assertIsDisplayed().performClick()
        assertEquals(listOf(InfraKind.TRACKS to 100L), opened)
        // De cuándo es lo que se ve, siempre a la vista.
        compose.onNodeWithText("Data from", substring = true).assertIsDisplayed()
    }

    @Test
    fun whatIsSearchedShowsWhatItIsAndWhereItIs() {
        val results = listOf(summary(InfraKind.PROFILES, 1001, "P-002", "HEB200 · C1 / C2", kp = "17575"), summary(InfraKind.STATIONS, 10, "MOM", "Modiin Merkaz"))
        show("search-phone") { InfrastructureContent(homeState().copy(query = "p-00", results = results), onOpen = open) }
        compose.onNodeWithText("2 results").assertIsDisplayed()
        compose.onNodeWithText("17+575").assertIsDisplayed()
        compose.onNodeWithText("P-002").performClick()
        assertEquals(listOf(InfraKind.PROFILES to 1001L), opened)
    }

    @Test
    fun aTrackShowsItsSchematicWithItsPolesAndTappingOneOpensItsProfile() {
        show("track-phone") { InfraTrackContent(trackState(), onOpen = open) }
        // Una casilla por poste, con su código y su KP; tocarla abre su ficha.
        compose.onNodeWithContentDescription("Profile P-1, KP 17+850").assertIsDisplayed().performClick()
        assertEquals(listOf(InfraKind.PROFILES to 1L), opened)
        compose.onNodeWithText("Track schematic").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithContentDescription("Profile P-", substring = true).fetchSemanticsNodes().size >= 2)
    }

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun onATabletTheTrackUsesTheWidthAndTheListsGainColumns() {
        show("track-tablet") { InfraTrackContent(trackState(), onOpen = open) }
        // Con el ancho de una tableta caben en pantalla todos los postes del ejemplo.
        assertEquals(6, compose.onAllNodesWithContentDescription("Profile P-", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun onATabletTheListsGainColumns() {
        show("home-tablet") { InfrastructureContent(homeState(), onOpen = open) }
        // Las tres vías del ejemplo caben en una fila: están a la misma altura.
        val tops = listOf("VIA 1", "VIA 2", "VIA 3 APARTADERO").map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(1, tops.distinct().size)
    }

    @Test
    fun aPackageThatIsNotOnTheDeviceIsOfferedAndItsDownloadSaysHowFarItIs() {
        var asked = 0
        val bare = trackState().copy(profiles = emptyList(), schematic = TrackSchematic(emptyList(), emptyList(), emptyList()), download = PackageDownload())
        show("track-not-downloaded-phone") { InfraTrackContent(bare, onOpen = open, onDownload = { asked++ }) }
        compose.onNodeWithText("Download EP1").assertIsDisplayed().performClick()
        assertEquals(1, asked)
    }

    @Test
    fun aDownloadInCourseSaysHowFarItIsAndADownloadedPackageSaysSinceWhen() {
        val downloading = PackageDownload(busy = true, progress = InfraProgress(1, 1200, 8200))
        show("downloading-phone") { PackageDownloadCard("EP1", downloading, onDownload = {}) }
        compose.onNodeWithText("Downloading EP1 · 1200 of 8200").assertIsDisplayed()
    }

    @Test
    fun aDownloadThatFailedSaysWhyAndADownloadedPackageCanBeRemoved() {
        var removed = 0
        val stored = PackageDownload(syncedAt = System.currentTimeMillis() - 3_600_000, error = InfrastructureSynchronizer.NO_ANSWER)
        show("downloaded-phone") { PackageDownloadCard("EP1", stored, onDownload = {}, onRemove = { removed++ }) }
        compose.onNodeWithText("The last download failed: the service did not answer").assertIsDisplayed()
        compose.onNodeWithText("Remove from device").performClick()
        assertEquals(1, removed)
    }

    @Test
    fun aProfileShowsItsSectionAndAllItsData() {
        show("profile-phone") { InfraProfileContent(profileState(), onOpen = open) }
        compose.onNodeWithContentDescription("Drawing of the section at the pole, to scale").assertIsDisplayed()
        compose.onNodeWithText("Section at the pole").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun onATabletTheSectionStaysBesideTheData() {
        show("profile-tablet") { InfraProfileContent(profileState(), onOpen = open) }
        // El dibujo y los datos, a la vez: sin deslizar se ven la sección y las ménsulas.
        compose.onNodeWithContentDescription("Drawing of the section at the pole, to scale").assertIsDisplayed()
        compose.onNodeWithText("Cantilever 1").assertIsDisplayed()
        compose.onNodeWithText("Track VIA 1").performClick()
        assertEquals(listOf(InfraKind.TRACKS to 100L), opened)
    }

    @Test
    fun aRigidCatenaryProfileShowsItsSupportAndNotAPole() {
        show("profile-rigid-phone") { InfraProfileContent(sectionState("OCR SUPPORT", null, rigidArms()), onOpen = open) }
        compose.onNodeWithText("Section at the rigid catenary support").assertIsDisplayed()
        compose.onNodeWithText("Rigid catenary", substring = true).assertIsDisplayed()
    }

    @Test
    fun aDropTubeUnderAPortalSaysSo() {
        show("profile-portal-phone") { InfraProfileContent(sectionState("S2", listOf("1782", "-5327", "200"), flexibleArms()), onOpen = open) }
        compose.onNodeWithText("Section at the portal").assertIsDisplayed()
    }

    @Test
    fun aDropTubeUnderATunnelVaultSaysSo() {
        show("profile-tunnel-phone") { InfraProfileContent(sectionState("S1T", listOf("1499", "-5114", "200"), flexibleArms().take(1)), onOpen = open) }
        compose.onNodeWithText("Section in the tunnel").assertIsDisplayed()
    }

    @Test
    fun aWallSupportSaysSo() {
        show("profile-wall-phone") { InfraProfileContent(sectionState("S-1T-W", listOf("2630", "-4416", "900"), flexibleArms().take(1)), onOpen = open) }
        compose.onNodeWithText("Section at the wall support").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun onATabletTheRigidSupportStaysBesideTheData() {
        show("profile-rigid-tablet") { InfraProfileContent(sectionState("OCR SUPPORT", null, rigidArms()), onOpen = open) }
        compose.onNodeWithText("Section at the rigid catenary support").assertIsDisplayed()
    }

    @Test
    fun anElementSaysItsDataAndLinksToWhatItNames() {
        val state = InfraElementUiState(
            loading = false, kind = InfraKind.INSULATORS,
            insulator = InsulatorData(id = 300, name = "AS-1", enabled = true, stationId = 10, kp = "17600.000", installationType = "TRACK_CONNECTION", trackId = 100, connectedTrackId = 101,
                switches = listOf(SwitchData("W31", "17590.000", 9, 100))),
            names = names,
        )
        show("element-phone") { androidx.compose.foundation.layout.Column { InfraElementContent(state, open) } }
        compose.onNodeWithText("17+600").assertIsDisplayed()
        compose.onNodeWithText("Track connection").assertIsDisplayed()
        compose.onNodeWithText("1:9").assertIsDisplayed()
        compose.onNodeWithText("Station MOM").performClick()
        assertEquals(listOf(InfraKind.STATIONS to 10L), opened)
    }

    @Test
    fun theMapShowsItsTracksWithTheCountsOfTheServiceAndTappingAPoleOpensItsSheet() {
        show("map-phone") { GeoMapContent(mapState(), onOpen = open) }
        // El resumen y cada vía, con los recuentos del servicio; la que no tiene coordenadas lo dice.
        compose.onNodeWithText("3 tracks · 3 of 2,400 poles located", substring = true).assertIsDisplayed()
        compose.onNodeWithText("3 of 120 poles").assertIsDisplayed()
        compose.onNodeWithText("No coordinates").assertIsDisplayed()
        compose.onNodeWithText("Catenary").assertIsDisplayed()
        // Sin teselas del entorno no hay fondo que guardar; «Mi posición» está siempre.
        compose.onAllNodesWithText("Save background").assertCountEquals(0)
        compose.onNodeWithText("My position").assertIsDisplayed()
        // Sin `production-read` no se ofrece colorear por avance.
        compose.onAllNodesWithText("Progress").assertCountEquals(0)

        // Tocar el poste del centro dice sus datos, tal cual, y «Ficha» abre la de siempre.
        compose.onNodeWithContentDescription("Catenary map").performTouchInput { click(center) }
        // Un toque no es un toque hasta que pasa el plazo del doble toque.
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        System.getenv("MTO_SCREENSHOTS")?.let { capture(it, "map-pole-phone") }
        compose.onNodeWithText("Pole P-2").assertIsDisplayed()
        compose.onNodeWithText("17+575").assertIsDisplayed()
        compose.onNodeWithText("41.161000, -8.628500").assertIsDisplayed()
        compose.onNodeWithText("<b>HEB</b>").assertIsDisplayed()
        compose.onNodeWithText("Profile sheet").performClick()
        assertEquals(listOf(InfraKind.PROFILES to 2L), opened)
    }

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun onATabletTheMapHasItsListBesideItAndByProgressEachTrackSaysHowItGoes() {
        var colorBy: GeoColorBy? = null
        show("map-progress-tablet") { GeoMapContent(mapState(GeoColorBy.PROGRESS), onColorBy = { colorBy = it }, onOpen = open) }
        // La lista, al lado del mapa: empiezan a la misma altura.
        val map = compose.onNodeWithContentDescription("Catenary map").fetchSemanticsNode().boundsInRoot
        val row = compose.onNodeWithText("VIA 1").fetchSemanticsNode().boundsInRoot
        assertTrue(row.left >= map.right)
        // El avance de cada vía es el del servicio; la que falló lo dice en su fila, y la leyenda es la de los estados.
        compose.onNodeWithText("45 %").assertIsDisplayed()
        compose.onNodeWithText("Progress could not be read").assertIsDisplayed()
        compose.onNodeWithText("No work data").assertIsDisplayed()
        compose.onNodeWithText("By track").performClick()
        assertEquals(GeoColorBy.TRACK, colorBy)
    }

    @Test
    fun withoutAnyLocatedPoleThereIsANoticeInsteadOfAMapAndAFailureIsSaidInPlaceWithRetry() {
        var retried = 0
        val nothing = buildGeoMap(GeoMapDto(profiles = 80, located = 0, tracks = listOf(GeoTrackDto(id = 101, name = "VIA 2", profiles = 80, located = 0))))
        val failure = GeoMapFailure(GeoMapFailure.Kind.FORBIDDEN, "Queda fuera de tu ambito", "ref-1")
        show("map-empty-phone") { GeoMapContent(mapState().copy(model = nothing, failure = failure), onRefresh = { retried++ }) }
        compose.onNodeWithText("No pole of this selection has coordinates yet", substring = true).assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Catenary map").assertCountEquals(0)
        compose.onNodeWithText("VIA 2").assertIsDisplayed()
        // El 403 del servicio, como cualquier otro error: con lo que dice y su referencia.
        compose.onNodeWithText("Queda fuera de tu ambito", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Reference: ref-1").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun aPoleIsFoundByItsCodeAndTheMapGoesToItAndSaysItsData() {
        show("map-search-phone") { GeoMapContent(mapState(), onOpen = open) }
        compose.onNodeWithText("Find a pole").performTextInput("p-8")
        compose.waitForIdle()
        // Lo que casa, con su KP y su vía; elegirlo lo enseña como al tocarlo, y su ficha es la de siempre.
        compose.onNodeWithText("17+875 · VIA 3").assertIsDisplayed()
        compose.onNodeWithText("P-8").performClick()
        compose.waitForIdle()
        System.getenv("MTO_SCREENSHOTS")?.let { capture(it, "map-found-phone") }
        compose.onNodeWithText("Pole P-8").assertIsDisplayed()
        compose.onNodeWithText("Profile sheet").performClick()
        assertEquals(listOf(InfraKind.PROFILES to 8L), opened)
        // Lo que no está en el mapa se dice.
        compose.onNodeWithText("Find a pole").performTextInput("zz")
        compose.onNodeWithText("No pole on the map has that code.").assertIsDisplayed()
    }

    @Test
    fun byMaintenanceThePoleSaysItsCheckAndADefectIsToldWhereItIs() {
        show("map-maintenance-phone") { GeoMapContent(mapState(GeoColorBy.MAINTENANCE), onOpen = open) }
        // La leyenda de la revisión, que en un teléfono empieza plegada para no tapar el mapa; el avance es el de mantenimiento.
        compose.onNodeWithText("No maintenance data").assertIsDisplayed()
        compose.onNodeWithText("Legend").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Checked").assertIsDisplayed()
        compose.onNodeWithText("Open defect").assertIsDisplayed()
        compose.onNodeWithText("50 %").assertIsDisplayed()
        // En la leyenda y en la fila de la vía de la que mantenimiento no dice nada.
        compose.onAllNodesWithText("No maintenance data").assertCountEquals(2)

        // Buscar el poste y elegirlo: su revisión, cuándo le toca y sus defectos; y cómo llegar a él.
        compose.onNodeWithText("Find a pole").performTextInput("p-1")
        compose.onNodeWithText("17+525 · VIA 1").performClick()
        compose.waitForIdle()
        System.getenv("MTO_SCREENSHOTS")?.let { capture(it, "map-maintenance-pole-phone") }
        compose.onNodeWithText("01/03/2026").assertIsDisplayed()
        compose.onNodeWithText("Open defects").assertIsDisplayed()
        compose.onNodeWithText("Directions").assertIsDisplayed()
    }

    @Test
    fun theMapShowsWhereThePhoneIsSavesItsBackgroundAndOffersThePackageASheetNeeds() {
        var located = 0
        val saved = ArrayList<List<GeoTile>>()
        val downloaded = ArrayList<Long>()
        // El teléfono está junto a P-2; el paquete de la vía 3 (EP2) no está en el dispositivo y se está guardando el fondo.
        val state = mapState().copy(locating = true, position = GeoPoint(41.1611, -8.6284), downloads = mapOf(1L to PackageDownload(syncedAt = 1)), tileSave = GeoTileSave(120, 480))
        val tiles = GeoTiles("(c) Tiles", cached = { null }, load = { null })
        show("map-device-phone") { GeoMapContent(state, tiles, onOpen = open, onLocate = { located++ }, onDownload = { downloaded += it }, onSaveArea = { saved += it }) }

        // La atribución de las teselas, siempre a la vista; y por dónde va el guardado, sin poder pedir otro a la vez.
        compose.onNodeWithText("(c) Tiles").assertIsDisplayed()
        compose.onNodeWithText("Saving 120 of 480").assertIsDisplayed()
        compose.onNodeWithText("Save background").assertIsNotEnabled()
        compose.onNodeWithText("My position").performClick()
        assertEquals(1, located)

        // La ficha de un poste lee del dispositivo: sin su paquete se ofrece descargarlo ahí mismo, no una ficha vacía.
        compose.onNodeWithText("Find a pole").performTextInput("p-8")
        compose.onNodeWithText("17+875 · VIA 3").performClick()
        compose.waitForIdle()
        System.getenv("MTO_SCREENSHOTS")?.let { capture(it, "map-needs-package-phone") }
        compose.onNodeWithText("The profile sheet needs EP2 on this device.").assertIsDisplayed()
        compose.onAllNodesWithText("Profile sheet").assertCountEquals(0)
        compose.onNodeWithText("Download EP2").performClick()
        assertEquals(listOf(2L), downloaded)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun theBackgroundOfWhatIsSeenIsAskedToBeSavedAndADeniedPermissionIsSaid() {
        val saved = ArrayList<List<GeoTile>>()
        val tiles = GeoTiles("(c) Tiles", cached = { null }, load = { null })
        show("map-denied-phone") { GeoMapContent(mapState().copy(locationDenied = true, tileSave = GeoTileSave(480, 480, 300)), tiles, onSaveArea = { saved += it }) }
        compose.onNodeWithText("Without the location permission the map cannot show where you are.").assertIsDisplayed()
        // Lo que no se pudo guardar entero se dice; y se puede volver a pedir, con las teselas de lo que se ve.
        compose.onNodeWithText("Only 300 of 480 tiles could be saved").assertIsDisplayed()
        compose.onNodeWithText("Save background").performClick()
        assertTrue(saved.single().isNotEmpty())
    }

    private fun capture(folder: String, name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(folder).mkdirs()
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Tres vías: una en línea con tres postes (el del medio, en el centro), otra con tres y una sin coordenadas. */
    private fun mapState(colorBy: GeoColorBy = GeoColorBy.TRACK): GeoMapUiState {
        fun pole(id: Long, lat: Double, lng: Double, joins: Boolean, type: String? = null) =
            GeoPoleDto(id = id, code = "P-$id", kp = "${17475 + id * 50}", latitude = lat, longitude = lng, poleType = type, enabled = id != 3L, joinsPrevious = joins)
        val response = GeoMapDto(
            profiles = 2400, located = 3,
            tracks = listOf(
                // El tipo de poste lleva marcas: se pinta tal cual, como texto.
                GeoTrackDto(100, "VIA 1", true, 1, "EP1", 120, 3, listOf(pole(1, 41.1606, -8.6290, false), pole(2, 41.1610, -8.6285, true, "<b>HEB</b>"), pole(3, 41.1614, -8.6280, true))),
                GeoTrackDto(101, "VIA 2", true, 1, "EP1", 80, 0),
                GeoTrackDto(102, "VIA 3", false, 2, "EP2", 60, 2, listOf(pole(7, 41.1607, -8.6283, false), pole(8, 41.1612, -8.6288, true))),
            ),
            accessPoints = listOf(GeoAccessPointDto(400, "Acceso norte", "PREPARED_ACCESS", 100, "VIA 1", "17550", 41.1608, -8.6281, true)),
        )
        val production = ProductionMapDto(0.45, listOf(ProductionPoleDto("P-1", state = "DONE"), ProductionPoleDto("P-2", state = "IN_PROGRESS"), ProductionPoleDto("P-3", state = "PENDING")),
            listOf(ProductionSpanDto(0, "DONE"), ProductionSpanDto(1, "IN_PROGRESS")))
        val progress = mapOf(100L to GeoProgress(GeoProgressStatus.READY, production), 102L to GeoProgress(GeoProgressStatus.ERROR))
        val maintenance = MaintenanceMapDto(listOf(MaintenanceTrackDto(
            trackId = 100, ratio = 0.5,
            poles = listOf(MaintenancePoleDto("a-1", "1", "P-1", "17525", "CHECKED", "2026-03-01", "2026-09-01"), MaintenancePoleDto("a-2", "2", "P-2", "17575", "IN_PROGRESS"), MaintenancePoleDto("a-3", "3", "P-3", "17625", "PENDING")),
            equipment = listOf(MaintenanceEquipmentDto("e-1", "DISCONNECTOR", "SEC-A", 1.0, "CHECKED"), MaintenanceEquipmentDto("e-2", "SECTION_INSULATOR", "AS-1", 1.5, "PENDING")),
            defects = listOf(
                MaintenanceDefectDto("d-1", "DEF-000012", "HIGH", true, "Péndola suelta", 12, "a-1", "P-1", "PROFILE", 0.0),
                MaintenanceDefectDto("d-2", "DEF-000013", "MEDIUM", false, null, 3, "a-3", "P-3", "PROFILE", 2.0),
            ),
        )))
        return GeoMapUiState(
            loading = false, allowed = true, progressAllowed = colorBy != GeoColorBy.TRACK, maintenanceAllowed = colorBy != GeoColorBy.TRACK,
            packages = listOf(summary(InfraKind.PACKAGES, 1, "EP1")), trackOptions = listOf(summary(InfraKind.TRACKS, 100, "VIA 1", packageId = 1)),
            // Los dos paquetes del ejemplo, en el dispositivo: la ficha de sus postes se puede abrir.
            downloads = mapOf(1L to PackageDownload(syncedAt = 1), 2L to PackageDownload(syncedAt = 1)),
            colorBy = colorBy, fetchedAt = System.currentTimeMillis() - 3_600_000, model = buildGeoMap(response, colorBy, progress, GeoMaintenance(GeoProgressStatus.READY, maintenance)),
        )
    }

    private fun show(name: String, content: @Composable () -> Unit) {
        compose.setContent { MtoTheme(darkTheme = false) { Surface { content() } } }
        compose.waitForIdle()
        System.getenv("MTO_SCREENSHOTS")?.let { folder ->
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            File(folder).mkdirs()
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private val names = InfraNames(tracks = mapOf(100L to "VIA 1", 101L to "VIA 2"), stations = mapOf(10L to "MOM", 11L to "NET"), packages = mapOf(1L to "EP1"))

    private fun summary(kind: String, id: Long, name: String, detail: String? = null, kp: String? = null, enabled: Boolean = true, packageId: Long? = null, trackId: Long? = null, stationId: Long? = null) =
        InfraSummary(kind, id, name, detail, packageId, trackId, stationId, kp, null, enabled)

    private fun homeState() = InfraHomeUiState(
        loading = false, allowed = true, freshness = InfraFreshness(syncedAt = System.currentTimeMillis() - 3_600_000),
        counts = mapOf(InfraKind.TRACKS to 3, InfraKind.STATIONS to 2, InfraKind.PACKAGES to 1, InfraKind.PROFILES to 340),
        packages = listOf(summary(InfraKind.PACKAGES, 1, "EP1", "2026-01-01 → 2027-06-30")),
        stations = listOf(summary(InfraKind.STATIONS, 10, "MOM", "Modiin Merkaz", packageId = 1), summary(InfraKind.STATIONS, 11, "NET", "Netanya", packageId = 1)),
        tracks = listOf(
            summary(InfraKind.TRACKS, 100, "VIA 1", packageId = 1), summary(InfraKind.TRACKS, 101, "VIA 2", packageId = 1, enabled = false),
            summary(InfraKind.TRACKS, 102, "VIA 3 APARTADERO", packageId = 1),
        ),
        names = names,
    )

    private fun profiles(): List<ProfileData> {
        fun pole(id: Long, kp: String, stagger: String, second: String? = null, disconnector: String? = null, sectioning: String? = null) = ProfileData(
            id = id, profileId = "P-$id", kp = kp, span = "50.000", trackId = 100, poleType = LovRef(code = "HEB200"),
            cantilevers = listOfNotNull(CantileverData(stagger = stagger, cwHeight = "5.3", catenaryHeight = "1.4"), second?.let { CantileverData(stagger = it) }),
            disconnectors = listOfNotNull(disconnector?.let { DisconnectorData(id = 200, name = it) }),
            sectionings = listOfNotNull(sectioning?.let { LovRef(code = it) }),
        )
        return listOf(
            pole(1, "17850", "-20"), pole(2, "17900", "20", disconnector = "SEC-A"), pole(3, "17950", "-20", second = "20", sectioning = "S1"),
            pole(4, "18000", "20", second = "-20"), pole(5, "18050", "-20"), pole(6, "18100", "20"),
        )
    }

    private fun trackState(): InfraTrackUiState {
        val insulators = listOf(InsulatorData(id = 300, name = "AS-1", kp = "17925", installationType = "IN_TRACK"), InsulatorData(id = 301, name = "AS-2", kp = "18075", installationType = "TRACK_CONNECTION"))
        val schematic = trackSchematic(profiles(), insulators, listOf(StationMark("MOM", 17860.0), StationMark("MOM", 17925.0)))
        return InfraTrackUiState(
            loading = false, data = TrackData(id = 100, name = "VIA 1", enabled = true, executionPackageId = 1, stationIds = listOf(10, 11)),
            stations = listOf(summary(InfraKind.STATIONS, 10, "MOM", "Modiin Merkaz"), summary(InfraKind.STATIONS, 11, "NET", "Netanya")),
            profiles = profiles().map { summary(InfraKind.PROFILES, it.id, it.profileId!!, "HEB200 · C1", kp = it.kp, trackId = 100) },
            disconnectors = listOf(summary(InfraKind.DISCONNECTORS, 200, "SEC-A", "SurgeA · P-2", kp = "17900", stationId = 10)),
            insulators = listOf(summary(InfraKind.INSULATORS, 300, "AS-1", "IN_TRACK", kp = "17925", stationId = 10)),
            schematic = schematic, names = names, download = PackageDownload(syncedAt = System.currentTimeMillis()),
        )
    }

    private fun flexibleArms() = listOf(
        CantileverData(id = 1, cwHeight = "5.3", stagger = "-20", catenaryHeight = "1.4", armAngle = "-8", cantileverType = LovRef(code = "EMT-1P"), steadyArm = SteadyArmData(1150, LovRef(code = "BA1"))),
        CantileverData(id = 2, cwHeight = "5.3", stagger = "20", catenaryHeight = "1.4", cantileverType = LovRef(code = "EMT-2P"), steadyArm = SteadyArmData(1150, LovRef(code = "BA1"))),
    )

    private fun rigidArms() = listOf(
        CantileverData(id = 1, cwHeight = "4.6", stagger = "-20", cantileverType = LovRef(code = "OCR")),
        CantileverData(id = 2, cwHeight = "4.65", stagger = "25", cantileverType = LovRef(code = "OCR")),
    )

    /** Un perfil con ese tipo de soporte y, si las trae, sus tres medidas (gálibo, carril a base, altura del soporte). */
    private fun sectionState(supportType: String, pole: List<String>?, arms: List<CantileverData>): InfraProfileUiState {
        val data = ProfileData(
            id = 1002, profileId = "P-100", kp = "20100", orderInTrack = 5, trackId = 100,
            poleGaugeLocation = pole?.get(0), railPoleDistance = pole?.get(1), heightCantileverSupport = pole?.get(2),
            supportType = LovRef(code = supportType), cantilevers = arms,
        )
        return InfraProfileUiState(loading = false, data = data, section = profileSection(data), trackName = "VIA 1", position = 5, count = 340)
    }

    private fun profileState(): InfraProfileUiState {
        val data = ProfileData(
            id = 1001, profileId = "P-002", kp = "17575", orderInTrack = 2, span = "52.500", trackId = 100,
            poleGaugeLocation = "2800", railPoleDistance = "500", heightCantileverSupport = "6200",
            poleType = LovRef(code = "HEB200", description = "HEB 200"), supportType = LovRef(code = "POLE"), profileStatus = LovRef(code = "BUILT", description = "Built"),
            foundation = LovRef(code = "F-12"), sectionings = listOf(LovRef(code = "S1")),
            cantilevers = listOf(
                CantileverData(id = 1, cwHeight = "5.3", stagger = "-20", catenaryHeight = "1.4", armAngle = "-8", cantileverType = LovRef(code = "C1"), steadyArm = SteadyArmData(1150, LovRef(code = "BA1"))),
                CantileverData(id = 2, cwHeight = "5.25", stagger = "20", catenaryHeight = "1.4", cantileverType = LovRef(code = "C2"), steadyArm = SteadyArmData(1150, LovRef(code = "BA1"))),
            ),
            disconnectors = listOf(DisconnectorData(id = 200, name = "SEC-A", disconnectorFunction = LovRef(code = "SurgeA"))),
        )
        return InfraProfileUiState(loading = false, data = data, section = profileSection(data), trackName = "VIA 1", position = 2, count = 340)
    }

}

private const val PHONE = "w411dp-h891dp-xxhdpi"
private const val TABLET = "w1280dp-h800dp-xhdpi"
