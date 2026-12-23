package com.alejandro.mtomobile.ui.home

import com.alejandro.mtomobile.core.database.FieldDao
import com.alejandro.mtomobile.core.database.MaintenanceOutboxDao
import com.alejandro.mtomobile.core.database.OutboxDao
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.auth.Session
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.common.network.ConnectivityMonitor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Lo que la persona puede hacer en un módulo, según los roles de cliente de su token. */
data class ModuleAccess(val read: Boolean, val write: Boolean, val supervise: Boolean) {
    val any: Boolean get() = read || write || supervise
}

data class HomeUiState(
    val displayName: String = "",
    val username: String = "",
    val online: Boolean = true,
    val production: ModuleAccess = ModuleAccess(false, false, false),
    val maintenance: ModuleAccess = ModuleAccess(false, false, false),
    /** Cambios hechos en el dispositivo que el servicio aún no tiene: cerrar sesión los borraría. */
    val unsynced: Int = 0,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    sessions: SessionManager,
    connectivity: ConnectivityMonitor,
    outbox: OutboxDao,
    maintenanceOutbox: MaintenanceOutboxDao,
    field: FieldDao,
) : ViewModel() {

    /**
     * Un solo estado para la pantalla, combinado de sus dos fuentes. `WhileSubscribed(5000)`: el callback de
     * red se retira cinco segundos después de dejar de verse la pantalla, y un giro no lo reinicia.
     */
    val uiState: StateFlow<HomeUiState> = combine(sessions.state, connectivity.isOnline, outbox.count(), maintenanceOutbox.count(), field.pendingEventCount()) { state, online, production, maintenance, live ->
        homeUiState((state as? SessionState.SignedIn)?.session, online).copy(unsynced = production + maintenance + live)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())
}

internal fun homeUiState(session: Session?, online: Boolean): HomeUiState {
    session ?: return HomeUiState(online = online)
    fun access(client: String, prefix: String) = ModuleAccess(
        read = session.has(client, "$prefix-read"),
        write = session.has(client, "$prefix-write"),
        // Supervisar no sustituye a escribir: lo de quien supervisa pide los dos permisos, como en los servicios.
        supervise = session.hasAll(client, "$prefix-supervise", "$prefix-write"),
    )
    return HomeUiState(
        displayName = session.displayName,
        username = session.username,
        online = online,
        production = access("mto-production-api", "production"),
        maintenance = access("mto-maintenance-api", "maintenance"),
    )
}
