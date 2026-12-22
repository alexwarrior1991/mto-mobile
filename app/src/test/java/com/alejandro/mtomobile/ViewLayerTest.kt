package com.alejandro.mtomobile

import com.alejandro.mtomobile.core.auth.Session
import com.alejandro.mtomobile.ui.home.ModuleAccess
import com.alejandro.mtomobile.ui.home.homeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Lo que deciden los ViewModel, sin dispositivo. Se añaden casos, no clases. */
class ViewLayerTest {

    @Test
    fun homeOffersEachModuleByTheClientRolesOfTheToken() {
        val state = homeUiState(
            Session(
                userId = "u-1",
                username = "jefe.equipo",
                displayName = "Jefe de Equipo",
                clientRoles = mapOf(
                    "mto-production-api" to setOf("production-read", "production-write"),
                    "mto-maintenance-api" to setOf("maintenance-read", "maintenance-supervise"),
                ),
            ),
            online = false,
        )
        assertEquals(ModuleAccess(read = true, write = true, supervise = false), state.production)
        // Supervisar sin escribir no abre lo de quien supervisa.
        assertEquals(ModuleAccess(read = true, write = false, supervise = false), state.maintenance)
        assertFalse(state.online)
    }

    @Test
    fun withoutASessionHomeOffersNothing() {
        val state = homeUiState(null, online = true)
        assertFalse(state.production.any)
        assertFalse(state.maintenance.any)
    }
}
