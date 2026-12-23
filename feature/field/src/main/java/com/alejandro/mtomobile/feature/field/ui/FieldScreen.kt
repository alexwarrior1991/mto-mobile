package com.alejandro.mtomobile.feature.field.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alejandro.mtomobile.core.designsystem.MtoFieldTitle
import com.alejandro.mtomobile.core.designsystem.MtoStatusBar
import com.alejandro.mtomobile.core.designsystem.MtoTopBar
import com.alejandro.mtomobile.feature.field.R
import com.alejandro.mtomobile.feature.field.data.FieldLinkState
import com.alejandro.mtomobile.feature.field.data.FieldStop
import com.alejandro.mtomobile.feature.field.data.FieldWait
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun FieldScreen(onBack: () -> Unit, viewModel: FieldViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Sin el permiso de avisos (Android 13) un desalojo no sonaría con la aplicación cerrada: se pide al entrar.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    Scaffold(topBar = { MtoTopBar(stringResource(R.string.field_title, state.shiftCode), stringResource(R.string.field_back), onBack) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (state.loading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                FieldContent(state, FieldActions(viewModel::onJoin, viewModel::onLeave, viewModel::onAcknowledge, viewModel::onClearOfTrack, viewModel::onKp))
            }
        }
    }
}

internal data class FieldActions(
    val onJoin: () -> Unit = {},
    val onLeave: () -> Unit = {},
    val onAcknowledge: (String, Boolean, String) -> Unit = { _, _, _ -> },
    val onClearOfTrack: (Boolean) -> Unit = {},
    val onKp: (String) -> Unit = {},
)

@Composable
internal fun FieldContent(state: FieldUiState, actions: FieldActions = FieldActions(), now: () -> Instant = Instant::now) {
    var refusing by remember { mutableStateOf<FieldOrder?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var kp by rememberSaveable { mutableStateOf("") }

    refusing?.let { order ->
        var reason by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { refusing = null },
            title = { Text(stringResource(R.string.field_cannot)) },
            text = { OutlinedTextField(reason, { reason = it }, label = { Text(stringResource(R.string.field_cannot_reason)) }, minLines = 2, modifier = Modifier.fillMaxWidth()) },
            // Un «no puedo» sin motivo no le sirve al supervisor.
            confirmButton = { TextButton(onClick = { refusing = null; actions.onAcknowledge(order.id, false, reason) }, enabled = reason.isNotBlank()) { Text(stringResource(R.string.field_send)) } },
            dismissButton = { TextButton(onClick = { refusing = null }) { Text(stringResource(R.string.field_cancel)) } },
        )
    }
    if (clearing) {
        var earthing by rememberSaveable { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text(stringResource(R.string.field_clear)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.field_clear_confirm))
                    Row(Modifier.fillMaxWidth().toggleable(value = earthing, onValueChange = { earthing = it }, role = Role.Switch), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.field_earthing_removed), modifier = Modifier.weight(1f))
                        Switch(checked = earthing, onCheckedChange = null)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { clearing = false; actions.onClearOfTrack(earthing) }) { Text(stringResource(R.string.field_clear)) } },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text(stringResource(R.string.field_cancel)) } },
        )
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.field_leave)) },
            text = { Text(stringResource(R.string.field_leave_confirm)) },
            confirmButton = { TextButton(onClick = { leaving = false; actions.onLeave() }) { Text(stringResource(R.string.field_leave)) } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.field_cancel)) } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        MtoStatusBar(linkText(state), warn = state.joined && state.link != FieldLinkState.Live || state.link is FieldLinkState.Stopped)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!state.allowed) {
                Text(stringResource(R.string.field_not_allowed), style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            // El desalojo sin acusar, lo primero y en rojo.
            state.evacuation?.let { order ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.field_evacuate_title), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        order.text?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                        order.deadline?.let { Text(stringResource(R.string.field_clear_by, formatTime(it)), style = MaterialTheme.typography.titleMedium) }
                        Button(
                            onClick = { actions.onAcknowledge(order.id, true, "") }, modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        ) { Text(stringResource(R.string.field_acknowledge)) }
                        TextButton(onClick = { refusing = order }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.field_cannot)) }
                    }
                }
            }

            if (state.joined) {
                state.endsAt?.let { Countdown(it, state.clockOffset, now) }
                if (state.unsent > 0) Text(stringResource(R.string.field_unsent, state.unsent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                state.rejected.forEach { Text(stringResource(R.string.field_rejected, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                if (state.clearOfTrack) {
                    Text(stringResource(R.string.field_cleared), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                } else {
                    Button(onClick = { clearing = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.field_clear)) }
                }
                OutlinedTextField(
                    kp, { kp = it; actions.onKp(it) }, label = { Text(stringResource(R.string.field_kp)) }, supportingText = { Text(stringResource(R.string.field_kp_hint)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { leaving = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.field_leave)) }
            } else {
                Text(stringResource(R.string.field_intro), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = actions.onJoin, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.field_join)) }
            }

            if (state.orders.isNotEmpty()) MtoFieldTitle(stringResource(R.string.field_orders))
            state.orders.forEachIndexed { index, order ->
                if (index > 0) HorizontalDivider()
                OrderRow(order)
            }
        }
    }
}

/** Lo que queda de corte, con la hora del servidor: el reloj del dispositivo puede ir mal. */
@Composable
private fun Countdown(endsAt: Instant, clockOffset: Long, now: () -> Instant) {
    val left by produceState(Duration.between(now().plusMillis(clockOffset), endsAt), endsAt, clockOffset) {
        while (true) {
            value = Duration.between(now().plusMillis(clockOffset), endsAt)
            delay(1_000)
        }
    }
    val text = if (left.isNegative) stringResource(R.string.field_window_over) else stringResource(R.string.field_window_left, formatDuration(left), formatTime(endsAt))
    Text(text, style = MaterialTheme.typography.titleLarge, color = if (left.toMinutes() < 15) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun OrderRow(order: FieldOrder) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val title = when (order.kind) {
            FieldOrderKind.EVACUATE -> stringResource(R.string.field_evacuate_title)
            FieldOrderKind.WINDOW -> order.deadline?.let { stringResource(R.string.field_window_changed, formatTime(it)) } ?: stringResource(R.string.field_window_title)
            FieldOrderKind.MESSAGE -> order.author?.let { stringResource(R.string.field_message_from, it) } ?: stringResource(R.string.field_message_title)
        }
        Text(listOfNotNull(order.issuedAt?.let(::formatTime), title).joinToString(" · "), style = MaterialTheme.typography.titleSmall)
        order.text?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        when (order.accepted) {
            true -> Text(stringResource(R.string.field_acknowledged), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            false -> Text(stringResource(R.string.field_refused), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            null -> Unit
        }
    }
}

@Composable
private fun linkText(state: FieldUiState): String = stringResource(
    when (val link = state.link) {
        FieldLinkState.Idle -> R.string.field_state_idle
        FieldLinkState.Live -> R.string.field_state_live
        is FieldLinkState.Waiting -> when (link.why) {
            FieldWait.CONNECTING -> R.string.field_state_connecting
            FieldWait.NO_NETWORK -> R.string.field_state_reconnecting
            FieldWait.NO_POSSESSION -> R.string.field_state_no_possession
        }
        is FieldLinkState.Stopped -> when (link.why) {
            FieldStop.POSSESSION_CLOSED -> R.string.field_stop_closed
            FieldStop.TEAM_NOT_ALLOWED -> R.string.field_stop_team
            FieldStop.DEVICE_NOT_YOURS -> R.string.field_stop_device
            FieldStop.SUPERSEDED -> R.string.field_stop_superseded
            FieldStop.NOT_ALLOWED -> R.string.field_not_allowed
            FieldStop.SIGNED_OUT -> R.string.field_stop_signed_out
        }
    },
)

internal fun formatTime(instant: Instant): String = instant.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

/** `1:05:09`, o `5:09` por debajo de la hora. */
internal fun formatDuration(duration: Duration): String {
    val seconds = duration.seconds.coerceAtLeast(0)
    val (h, m, s) = Triple(seconds / 3600, seconds % 3600 / 60, seconds % 60)
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
