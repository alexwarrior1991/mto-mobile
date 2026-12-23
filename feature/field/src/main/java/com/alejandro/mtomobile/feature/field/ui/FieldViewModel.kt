package com.alejandro.mtomobile.feature.field.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.database.FieldDao
import com.alejandro.mtomobile.feature.field.data.FieldKinds
import com.alejandro.mtomobile.feature.field.data.FieldLink
import com.alejandro.mtomobile.feature.field.data.FieldLinkState
import com.alejandro.mtomobile.feature.field.data.FieldNotifier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.time.Instant
import javax.inject.Inject

/** El corte en vivo de un turno. */
@Serializable
data class FieldRoute(val shiftId: String, val shiftCode: String)

enum class FieldOrderKind { EVACUATE, MESSAGE, WINDOW }

/** Una orden recibida. [accepted]: lo que contestó este dispositivo; sin contestar, nada. */
data class FieldOrder(
    val id: String,
    val kind: FieldOrderKind,
    val text: String?,
    val author: String?,
    val issuedAt: Instant?,
    val deadline: Instant?,
    val requiresAck: Boolean,
    val accepted: Boolean?,
)

data class FieldUiState(
    val loading: Boolean = true,
    /** Sin `field-team` el servicio no deja entrar: no se ofrece. */
    val allowed: Boolean = false,
    val shiftCode: String = "",
    /** Este dispositivo está en el corte de este turno. */
    val joined: Boolean = false,
    val link: FieldLinkState = FieldLinkState.Idle,
    val endsAt: Instant? = null,
    /** Reloj del servidor menos el del dispositivo, en milisegundos. */
    val clockOffset: Long = 0,
    val clearOfTrack: Boolean = false,
    /** Lo dicho que el servicio aún no tiene. */
    val unsent: Int = 0,
    /** Lo dicho que el servicio rechazó, con su motivo. */
    val rejected: List<String> = emptyList(),
    val orders: List<FieldOrder> = emptyList(),
) {
    /** El desalojo que falta por acusar: es lo primero que se ve. */
    val evacuation: FieldOrder? get() = orders.firstOrNull { it.kind == FieldOrderKind.EVACUATE && it.accepted == null }
}

@HiltViewModel
class FieldViewModel @Inject constructor(
    private val link: FieldLink,
    private val notifier: FieldNotifier,
    dao: FieldDao,
    sessions: SessionManager,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val shiftId: String = checkNotNull(savedStateHandle["shiftId"])
    private val shiftCode: String = savedStateHandle["shiftCode"] ?: ""

    val uiState: StateFlow<FieldUiState> = combine(
        sessions.state, link.state, dao.session(shiftId), dao.commands(shiftId), dao.events(shiftId),
    ) { session, state, stored, commands, events ->
        val joined = stored?.active == true
        FieldUiState(
            loading = false,
            allowed = (session as? SessionState.SignedIn)?.session?.has(FIELD_API, "field-team") == true,
            shiftCode = shiftCode, joined = joined,
            // El estado del enlace es de un corte: el de otro turno no se enseña aquí.
            link = if (joined || state is FieldLinkState.Stopped) state else FieldLinkState.Idle,
            endsAt = stored?.endsAt?.let(Instant::ofEpochMilli), clockOffset = stored?.clockOffset ?: 0, clearOfTrack = stored?.clearOfTrack == true,
            unsent = events.count { it.state == FieldKinds.PENDING },
            rejected = events.filter { it.state == FieldKinds.REJECTED }.map { it.resultReason.orEmpty() },
            orders = commands.map {
                FieldOrder(
                    it.commandId, runCatching { FieldOrderKind.valueOf(it.kind) }.getOrDefault(FieldOrderKind.MESSAGE), it.text, it.author,
                    it.issuedAt?.let(Instant::ofEpochMilli), it.deadline?.let(Instant::ofEpochMilli), it.requiresAck, it.accepted,
                )
            },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FieldUiState())

    fun onJoin() {
        viewModelScope.launch { link.join(shiftId, shiftCode) }
    }

    fun onLeave() {
        viewModelScope.launch { link.leave() }
    }

    fun onAcknowledge(commandId: String, accepted: Boolean, reason: String) {
        viewModelScope.launch {
            link.acknowledge(commandId, accepted, reason)
            notifier.dismiss(commandId)
        }
    }

    fun onClearOfTrack(earthingRemoved: Boolean) {
        viewModelScope.launch { link.clearOfTrack(earthingRemoved) }
    }

    fun onKp(value: String) = link.reportKp(value)

    companion object {
        const val FIELD_API = "mto-field-api"
    }
}
