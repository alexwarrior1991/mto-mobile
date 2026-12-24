package com.alejandro.mtomobile.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.R
import com.alejandro.mtomobile.core.designsystem.MtoTheme

@Composable
fun HomeScreen(
    onSignOut: () -> Unit,
    onOpenProduction: () -> Unit,
    onOpenMaintenance: () -> Unit = {},
    onOpenInbox: () -> Unit = {},
    onOpenInfrastructure: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    HomeContent(state, onSignOut, onOpenProduction, onOpenMaintenance, onOpenInbox, onOpenInfrastructure)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeContent(
    state: HomeUiState,
    onSignOut: () -> Unit,
    onOpenProduction: () -> Unit,
    onOpenMaintenance: () -> Unit = {},
    onOpenInbox: () -> Unit = {},
    onOpenInfrastructure: () -> Unit = {},
) {
    // Cerrar sesión borra lo guardado en el dispositivo: con cambios sin sincronizar se pregunta antes.
    var confirmSignOut by remember { mutableStateOf(false) }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(stringResource(R.string.home_sign_out_unsynced_title)) },
            text = { Text(pluralStringResource(R.plurals.home_sign_out_unsynced_text, state.unsynced, state.unsynced)) },
            confirmButton = { TextButton(onClick = { confirmSignOut = false; onSignOut() }) { Text(stringResource(R.string.home_sign_out_anyway)) } },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(R.string.home_stay)) } },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.home_title)) },
                actions = { TextButton(onClick = { if (state.unsynced > 0) confirmSignOut = true else onSignOut() }) { Text(stringResource(R.string.home_sign_out), color = MaterialTheme.colorScheme.onPrimary) } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.home_signed_in_as, state.displayName), style = MaterialTheme.typography.titleMedium)
            Text(state.username, style = MaterialTheme.typography.bodySmall)

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (state.online) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Text(
                    stringResource(if (state.online) R.string.home_online else R.string.home_offline),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Text(stringResource(R.string.home_modules), style = MaterialTheme.typography.titleSmall)
            if (state.inbox) {
                OutlinedButton(onClick = onOpenInbox, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.unread > 0) stringResource(R.string.home_inbox_unread, state.unread) else stringResource(R.string.home_inbox))
                }
            }
            if (state.production.any) ModuleCard(stringResource(R.string.home_module_production), state.production, onClick = onOpenProduction.takeIf { state.production.read })
            if (state.maintenance.any) ModuleCard(stringResource(R.string.home_module_maintenance), state.maintenance, onClick = onOpenMaintenance.takeIf { state.maintenance.read })
            if (state.infrastructure) {
                // De consulta: sin lo de «puede leer, escribir…» de los otros módulos.
                Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenInfrastructure)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.home_module_infrastructure), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.home_module_infrastructure_text), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (!state.production.any && !state.maintenance.any && !state.infrastructure) {
                Text(stringResource(R.string.home_module_none), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun ModuleCard(title: String, access: ModuleAccess, onClick: (() -> Unit)? = null) {
    val can = listOfNotNull(
        stringResource(R.string.home_can_read).takeIf { access.read },
        stringResource(R.string.home_can_write).takeIf { access.write },
        stringResource(R.string.home_can_supervise).takeIf { access.supervise },
    )
    Card(modifier = Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(can.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            if (onClick == null) Text(stringResource(R.string.home_coming_soon), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HomePreview() {
    MtoTheme {
        HomeContent(
            HomeUiState("Jefe de Equipo", "jefe.equipo", online = false, production = ModuleAccess(true, true, false)),
            onSignOut = {},
            onOpenProduction = {},
        )
    }
}
