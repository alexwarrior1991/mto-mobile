package com.alejandro.mtomobile.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.alejandro.mtomobile.MainViewModel
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.feature.field.ui.FieldRoute
import com.alejandro.mtomobile.feature.inbox.InboxRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraElementRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraElementScreen
import com.alejandro.mtomobile.feature.infrastructure.InfraKind
import com.alejandro.mtomobile.feature.infrastructure.InfraPackageRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraPackageScreen
import com.alejandro.mtomobile.feature.infrastructure.InfraProfileRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraProfileScreen
import com.alejandro.mtomobile.feature.infrastructure.InfraMapRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraMapScreen
import com.alejandro.mtomobile.feature.infrastructure.InfraRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraStationRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraStationScreen
import com.alejandro.mtomobile.feature.infrastructure.InfraTrackRoute
import com.alejandro.mtomobile.feature.infrastructure.InfraTrackScreen
import com.alejandro.mtomobile.feature.infrastructure.InfrastructureScreen
import com.alejandro.mtomobile.feature.inbox.InboxScreen
import com.alejandro.mtomobile.feature.field.ui.FieldScreen
import com.alejandro.mtomobile.feature.maintenance.ui.ShiftRoute
import com.alejandro.mtomobile.feature.maintenance.ui.ShiftScreen
import com.alejandro.mtomobile.feature.maintenance.ui.ShiftsRoute
import com.alejandro.mtomobile.feature.maintenance.ui.ShiftsScreen
import com.alejandro.mtomobile.feature.maintenance.ui.TaskRoute
import com.alejandro.mtomobile.feature.maintenance.ui.TaskScreen
import com.alejandro.mtomobile.feature.production.ui.AddEntriesRoute
import com.alejandro.mtomobile.feature.production.ui.AddMaterialRoute
import com.alejandro.mtomobile.feature.production.ui.AddMaterialScreen
import com.alejandro.mtomobile.feature.production.ui.ReportPeopleRoute
import com.alejandro.mtomobile.feature.production.ui.ReportPeopleScreen
import com.alejandro.mtomobile.feature.production.ui.ReportVehiclesRoute
import com.alejandro.mtomobile.feature.production.ui.ReportVehiclesScreen
import com.alejandro.mtomobile.feature.production.ui.AddEntriesScreen
import com.alejandro.mtomobile.feature.production.ui.NewReportRoute
import com.alejandro.mtomobile.feature.production.ui.NewReportScreen
import com.alejandro.mtomobile.feature.production.ui.ProgressRoute
import com.alejandro.mtomobile.feature.production.ui.ProgressScreen
import com.alejandro.mtomobile.feature.production.ui.ReportDetailRoute
import com.alejandro.mtomobile.feature.production.ui.TrackProgressRoute
import com.alejandro.mtomobile.feature.production.ui.TrackProgressScreen
import com.alejandro.mtomobile.feature.production.ui.ReportDetailScreen
import com.alejandro.mtomobile.feature.production.ui.ReportsRoute
import com.alejandro.mtomobile.feature.production.ui.ReportsScreen
import com.alejandro.mtomobile.ui.home.HomeScreen
import com.alejandro.mtomobile.ui.login.LoginScreen
import kotlinx.serialization.Serializable

/** Las rutas, tipadas: un destino es un objeto serializable, no una cadena. Cada fase añade las suyas. */
@Serializable
data object HomeRoute

/**
 * La raíz. Nada se pinta sin persona dentro: la sesión decide entre la entrada y la aplicación, así que
 * al caducar no queda ninguna pantalla detrás a la que volver.
 */
@Composable
fun MtoApp(viewModel: MainViewModel) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val signIn by viewModel.signIn.collectAsStateWithLifecycle()

    Surface(modifier = Modifier.fillMaxSize()) {
        when (val state = session) {
            SessionState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is SessionState.SignedOut -> LoginScreen(
                state = signIn,
                sessionExpired = state.expired,
                onSignIn = viewModel::onSignInClicked,
            )
            is SessionState.SignedIn -> {
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = HomeRoute) {
                    composable<HomeRoute> {
                        HomeScreen(
                            onSignOut = viewModel::onSignOutClicked,
                            onOpenProduction = { navController.navigate(ReportsRoute) },
                            onOpenMaintenance = { navController.navigate(ShiftsRoute) },
                            onOpenInbox = { navController.navigate(InboxRoute) },
                            onOpenInfrastructure = { navController.navigate(InfraRoute) },
                        )
                    }
                    composable<ReportsRoute> {
                        ReportsScreen(
                            onBack = navController::popBackStack,
                            onOpenReport = { id -> navController.navigate(ReportDetailRoute(id)) },
                            onNewReport = { navController.navigate(NewReportRoute) },
                            onOpenProgress = { navController.navigate(ProgressRoute) },
                        )
                    }
                    composable<ReportDetailRoute> {
                        ReportDetailScreen(
                            onBack = navController::popBackStack,
                            onAddEntries = { id -> navController.navigate(AddEntriesRoute(id)) },
                            onEditPeople = { id -> navController.navigate(ReportPeopleRoute(id)) },
                            onEditVehicles = { id -> navController.navigate(ReportVehiclesRoute(id)) },
                            onAddMaterial = { id -> navController.navigate(AddMaterialRoute(id)) },
                        )
                    }
                    composable<ShiftsRoute> { ShiftsScreen(onBack = navController::popBackStack, onOpenShift = { id -> navController.navigate(ShiftRoute(id)) }) }
                    composable<ShiftRoute> {
                        ShiftScreen(
                            onBack = navController::popBackStack, onOpenTask = { id -> navController.navigate(TaskRoute(id)) },
                            onOpenLive = { id, code -> navController.navigate(FieldRoute(id, code)) },
                        )
                    }
                    composable<InboxRoute> { InboxScreen(onBack = navController::popBackStack) }
                    // La consulta de infraestructura: abrir un maestro desde cualquier lista lleva a su pantalla.
                    val openInfra = { kind: String, id: Long ->
                        navController.navigate(
                            when (kind) {
                                InfraKind.PACKAGES -> InfraPackageRoute(id)
                                InfraKind.STATIONS -> InfraStationRoute(id)
                                InfraKind.TRACKS -> InfraTrackRoute(id)
                                InfraKind.PROFILES -> InfraProfileRoute(id)
                                else -> InfraElementRoute(kind, id)
                            },
                        )
                    }
                    composable<InfraRoute> {
                        InfrastructureScreen(onBack = navController::popBackStack, onOpen = openInfra, onOpenMap = { navController.navigate(InfraMapRoute()) })
                    }
                    composable<InfraMapRoute> { InfraMapScreen(onBack = navController::popBackStack, onOpen = openInfra) }
                    composable<InfraPackageRoute> { InfraPackageScreen(onBack = navController::popBackStack, onOpen = openInfra) }
                    composable<InfraStationRoute> { InfraStationScreen(onBack = navController::popBackStack, onOpen = openInfra) }
                    composable<InfraTrackRoute> { InfraTrackScreen(onBack = navController::popBackStack, onOpen = openInfra) }
                    composable<InfraProfileRoute> { InfraProfileScreen(onBack = navController::popBackStack, onOpen = openInfra) }
                    composable<InfraElementRoute> { InfraElementScreen(onBack = navController::popBackStack, onOpen = openInfra) }
                    composable<FieldRoute> { FieldScreen(onBack = navController::popBackStack) }
                    composable<TaskRoute> { TaskScreen(onBack = navController::popBackStack) }
                    composable<ProgressRoute> {
                        ProgressScreen(onBack = navController::popBackStack, onOpenTrack = { id -> navController.navigate(TrackProgressRoute(id)) })
                    }
                    composable<TrackProgressRoute> { TrackProgressScreen(onBack = navController::popBackStack) }
                    composable<ReportPeopleRoute> { ReportPeopleScreen(onBack = navController::popBackStack) }
                    composable<ReportVehiclesRoute> { ReportVehiclesScreen(onBack = navController::popBackStack) }
                    composable<AddMaterialRoute> { AddMaterialScreen(onBack = navController::popBackStack) }
                    composable<NewReportRoute> {
                        NewReportScreen(
                            onBack = navController::popBackStack,
                            // El parte recién creado sustituye al formulario: «atrás» vuelve a la lista.
                            onCreated = { id -> navController.navigate(ReportDetailRoute(id)) { popUpTo<NewReportRoute> { inclusive = true } } },
                        )
                    }
                    composable<AddEntriesRoute> {
                        AddEntriesScreen(onBack = navController::popBackStack)
                    }
                }
            }
        }
    }
}
