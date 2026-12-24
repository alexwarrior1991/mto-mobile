package com.alejandro.mtomobile

import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.common.coroutines.ApplicationScope
import com.alejandro.mtomobile.core.database.LocalDataOwner
import com.alejandro.mtomobile.feature.field.data.FieldLink
import com.alejandro.mtomobile.feature.inbox.InboxSyncScheduler
import com.alejandro.mtomobile.feature.infrastructure.InfrastructureSyncScheduler
import com.alejandro.mtomobile.feature.maintenance.data.MaintenanceSyncScheduler
import com.alejandro.mtomobile.feature.production.data.ProductionSyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ata los datos del dispositivo a la sesión: al entrar alguien, la base queda a su nombre y se programa la
 * sincronización; al salir, se borra todo y se cancela.
 *
 * Una sesión **caducada** no borra nada: la persona no ha salido, y cuando vuelva a entrar seguirá con lo
 * suyo. Si quien entra es otra persona, `LocalDataOwner.claim` borra lo de la anterior.
 */
@Singleton
class SessionDataCoordinator @Inject constructor(
    private val sessions: SessionManager,
    private val owner: LocalDataOwner,
    private val scheduler: ProductionSyncScheduler,
    private val maintenanceScheduler: MaintenanceSyncScheduler,
    private val fieldLink: FieldLink,
    private val inboxScheduler: InboxSyncScheduler,
    private val infrastructureScheduler: InfrastructureSyncScheduler,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    fun start() {
        scope.launch {
            sessions.state
                .map { state ->
                    when (state) {
                        SessionState.Loading -> null
                        is SessionState.SignedIn -> state.session.userId
                        is SessionState.SignedOut -> if (state.expired) EXPIRED else SIGNED_OUT
                    }
                }
                // La sesión emite también con cada token renovado: solo interesa cuando cambia quién hay dentro.
                .distinctUntilChangedBy { it }
                .collect { who ->
                    when (who) {
                        null, EXPIRED -> Unit
                        SIGNED_OUT -> {
                            scheduler.cancel()
                            maintenanceScheduler.cancel()
                            inboxScheduler.cancel()
                            infrastructureScheduler.cancel()
                            // Quien sale deja el corte: el canal es de su sesión.
                            fieldLink.leave()
                            owner.clear()
                        }
                        else -> {
                            owner.claim(who)
                            scheduler.schedule()
                            maintenanceScheduler.schedule()
                            inboxScheduler.schedule()
                            infrastructureScheduler.schedule()
                        }
                    }
                }
        }
    }

    private companion object {
        const val SIGNED_OUT = "\u0000signed-out"
        const val EXPIRED = "\u0000expired"
    }
}
