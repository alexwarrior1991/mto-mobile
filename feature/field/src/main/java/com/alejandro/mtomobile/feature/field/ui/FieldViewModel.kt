package com.alejandro.mtomobile.feature.field.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.database.FieldDao
import com.alejandro.mtomobile.core.database.MaintenanceDao
import com.alejandro.mtomobile.core.database.ReferenceDao
import com.alejandro.mtomobile.feature.field.data.FieldAnswer
import com.alejandro.mtomobile.feature.field.data.FieldBoardState
import com.alejandro.mtomobile.feature.field.data.FieldSupervisor
import com.alejandro.mtomobile.feature.field.data.FieldKinds
import com.alejandro.mtomobile.feature.field.data.FieldLink
import com.alejandro.mtomobile.feature.field.data.FieldLinkState
import com.alejandro.mtomobile.feature.field.data.FieldNotifier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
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

/** Una orden dada desde este dispositivo. [state]: `PENDING`, `APPLIED` o `REJECTED`, con su motivo. */
data class FieldSentOrder(val key: String, val kind: FieldOrderKind, val text: String?, val deadline: Instant?, val createdAt: Instant, val state: String, val reason: String?)

/** Algo que elegir: su id y cómo se llama. */
data class FieldOption(val id: String, val label: String)

/** Lo que contestó el servicio a lo último que pidió el responsable, cuando no fue un sí. */
enum class FieldNoticeKind { NO_ANSWER, ALREADY_OPEN, NOT_ALL_CLEAR, REFUSED }

data class FieldNotice(val kind: FieldNoticeKind, val detail: String? = null)

/** Lo del responsable del corte. */
data class FieldConsole(
    /** `field-supervise`: abre, cierra y ordena. */
    val supervise: Boolean = false,
    /** Ve el tablero: `field-supervise` o `field-watch`. */
    val watch: Boolean = false,
    /** Este dispositivo sabe qué corte es el del turno: lo abrió él, o entró en su canal. */
    val open: Boolean = false,
    val busy: Boolean = false,
    val notice: FieldNotice? = null,
    val board: FieldBoardState = FieldBoardState(),
    val sent: List<FieldSentOrder> = emptyList(),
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
    /** Los vehículos del turno: en cuál va este dispositivo, para que su kp sea la posición del vehículo. */
    val vehicles: List<FieldOption> = emptyList(),
    val vehicleId: String? = null,
    /** El servicio dijo que el vehículo elegido no es de este turno. */
    val vehicleRefused: Boolean = false,
    /** Las vías del turno. Con una sola no hay nada que elegir. */
    val tracks: List<FieldOption> = emptyList(),
    val trackId: String? = null,
    val console: FieldConsole = FieldConsole(),
) {
    /** El desalojo que falta por acusar: es lo primero que se ve. */
    val evacuation: FieldOrder? get() = orders.firstOrNull { it.kind == FieldOrderKind.EVACUATE && it.accepted == null }
}

@HiltViewModel
class FieldViewModel @Inject constructor(
    private val link: FieldLink,
    private val supervisor: FieldSupervisor,
    private val notifier: FieldNotifier,
    dao: FieldDao,
    maintenanceDao: MaintenanceDao,
    referenceDao: ReferenceDao,
    sessions: SessionManager,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val shiftId: String = checkNotNull(savedStateHandle["shiftId"])
    private val shiftCode: String = savedStateHandle["shiftCode"] ?: ""

    /** Lo último que pidió el responsable: si está en el aire y qué se contestó. */
    private data class Asked(val busy: Boolean = false, val notice: FieldNotice? = null)

    private val asked = MutableStateFlow(Asked())

    init {
        // Una orden que quedó sin emitir (la aplicación se cerró en medio) sigue su curso: sale, o caduca a la vista.
        supervisor.flush()
    }

    private val roles = sessions.state.map { session ->
        val signedIn = (session as? SessionState.SignedIn)?.session
        Triple(signedIn?.has(FIELD_API, TEAM) == true, signedIn?.has(FIELD_API, SUPERVISE) == true, signedIn?.has(FIELD_API, WATCH) == true)
    }.distinctUntilChanged()

    /** El tablero solo se pide mientras la pantalla está a la vista, con el corte conocido y con permiso para verlo. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val board = combine(roles, dao.session(shiftId)) { (_, supervise, watch), stored -> stored?.possessionId?.takeIf { supervise || watch } }
        .distinctUntilChanged()
        .flatMapLatest { possessionId -> if (possessionId == null) flowOf(FieldBoardState()) else supervisor.board(shiftId, possessionId) }

    private val console = combine(roles, dao.session(shiftId), dao.outgoing(shiftId), board, asked) { (_, supervise, watch), stored, outgoing, board, asked ->
        FieldConsole(
            supervise = supervise, watch = supervise || watch, open = stored?.possessionId != null, busy = asked.busy, notice = asked.notice, board = board,
            sent = outgoing.map {
                FieldSentOrder(it.key, orderKind(it.kind), it.text, it.deadline?.let(Instant::ofEpochMilli), Instant.ofEpochMilli(it.createdAt), it.state, it.reason)
            },
        )
    }

    private val shift = combine(maintenanceDao.shift(shiftId), referenceDao.tracks()) { stored, tracks ->
        val names = tracks.associate { it.id to it.name }
        val vehicles = stored?.vehicleIds.orEmpty().zip(stored?.vehicles.orEmpty()).filter { it.first.isNotEmpty() }.map { (id, label) -> FieldOption(id, label) }
        vehicles to stored?.trackIds.orEmpty().map { FieldOption(it.toString(), names[it] ?: "#$it") }
    }

    val uiState: StateFlow<FieldUiState> = combine(
        combine(roles, link.state, dao.session(shiftId)) { roles, state, stored -> Triple(roles, state, stored) },
        dao.commands(shiftId), dao.events(shiftId), shift, console,
    ) { (roles, state, stored), commands, events, (vehicles, tracks), console ->
        val joined = stored?.active == true
        FieldUiState(
            loading = false,
            allowed = roles.first,
            shiftCode = shiftCode, joined = joined,
            // El estado del enlace es de un corte: el de otro turno no se enseña aquí.
            link = if (joined || state is FieldLinkState.Stopped) state else FieldLinkState.Idle,
            endsAt = stored?.endsAt?.let(Instant::ofEpochMilli), clockOffset = stored?.clockOffset ?: 0, clearOfTrack = stored?.clearOfTrack == true,
            unsent = events.count { it.state == FieldKinds.PENDING },
            rejected = events.filter { it.state == FieldKinds.REJECTED }.map { it.resultReason.orEmpty() },
            orders = commands.map {
                FieldOrder(
                    it.commandId, orderKind(it.kind), it.text, it.author,
                    it.issuedAt?.let(Instant::ofEpochMilli), it.deadline?.let(Instant::ofEpochMilli), it.requiresAck, it.accepted,
                )
            },
            vehicles = vehicles, vehicleId = stored?.vehicleId, vehicleRefused = stored?.vehicleRefused == true,
            tracks = tracks, trackId = stored?.trackId?.toString(),
            console = console,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FieldUiState())

    private fun orderKind(kind: String) = runCatching { FieldOrderKind.valueOf(kind) }.getOrDefault(FieldOrderKind.MESSAGE)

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

    /** En qué vehículo va el dispositivo (ninguno: no se publica su posición) y en qué vía está. */
    fun onTravel(vehicleId: String?, trackId: String?) {
        viewModelScope.launch { link.travelIn(shiftId, vehicleId, trackId?.toLongOrNull()) }
    }

    // ---- el responsable del corte

    fun onOpen() = ask {
        when (val answer = supervisor.open(shiftId, shiftCode)) {
            FieldAnswer.Done -> null
            FieldAnswer.NoAnswer -> FieldNotice(FieldNoticeKind.NO_ANSWER)
            // Ya está abierto, desde otro sitio: su corte se conoce al entrar en su canal.
            is FieldAnswer.Refused -> if (answer.reason == FieldLink.SHIFT_ALREADY_IN_OPEN_POSSESSION) FieldNotice(FieldNoticeKind.ALREADY_OPEN) else refused(answer)
        }
    }

    fun onClose(force: Boolean, reason: String) = ask {
        when (val answer = supervisor.close(shiftId, force, reason)) {
            FieldAnswer.Done -> null
            FieldAnswer.NoAnswer -> FieldNotice(FieldNoticeKind.NO_ANSWER)
            is FieldAnswer.Refused -> if (answer.reason == FieldLink.POSSESSION_NOT_ALL_CLEAR) FieldNotice(FieldNoticeKind.NOT_ALL_CLEAR, answer.detail) else refused(answer)
        }
    }

    fun onMessage(text: String) {
        viewModelScope.launch { supervisor.message(shiftId, text) }
    }

    fun onEvacuate(reason: String, clearBy: Instant?) {
        viewModelScope.launch { supervisor.evacuate(shiftId, reason, clearBy?.toEpochMilli()) }
    }

    fun onWindow(endsAt: Instant) {
        viewModelScope.launch { supervisor.changeWindow(shiftId, endsAt.toEpochMilli()) }
    }

    fun onDiscard(key: String) {
        viewModelScope.launch { supervisor.discard(key) }
    }

    fun onNoticeSeen() = asked.update { it.copy(notice = null) }

    private fun refused(answer: FieldAnswer.Refused) = FieldNotice(FieldNoticeKind.REFUSED, answer.detail ?: answer.reason)

    /** Una petición del responsable a la vez: mientras está en el aire no se ofrece otra. */
    private fun ask(block: suspend () -> FieldNotice?) {
        if (asked.value.busy) return
        asked.value = Asked(busy = true)
        viewModelScope.launch {
            asked.value = Asked(notice = block())
        }
    }

    companion object {
        const val FIELD_API = "mto-field-api"
        const val TEAM = "field-team"
        const val SUPERVISE = "field-supervise"
        const val WATCH = "field-watch"
    }
}

/**
 * La hora escrita por el responsable (`23:40`, `2340`, `5:05`) como instante: la siguiente vez que el reloj la
 * marque a partir de [now]. Lo que no es una hora, nada.
 */
internal fun parseClockTime(text: String, now: Instant, zone: java.time.ZoneId): Instant? {
    val match = Regex("""^\s*(\d{1,2})[:.h]?(\d{2})\s*$""").find(text) ?: return null
    val (hour, minute) = match.destructured.let { (h, m) -> h.toInt() to m.toInt() }
    if (hour > 23 || minute > 59) return null
    val today = now.atZone(zone).toLocalDate().atTime(hour, minute).atZone(zone).toInstant()
    return if (today.isAfter(now)) today else now.atZone(zone).toLocalDate().plusDays(1).atTime(hour, minute).atZone(zone).toInstant()
}
