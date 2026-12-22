package com.alejandro.mtomobile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.auth.SessionManager
import com.alejandro.mtomobile.core.auth.SessionState
import com.alejandro.mtomobile.core.auth.SignInResult
import com.alejandro.mtomobile.core.common.network.ConnectivityMonitor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Lo que la entrada tiene que decir: nada, que está en ello, o por qué no se pudo. */
data class SignInUiState(val busy: Boolean = false, val problem: SignInProblem? = null)

sealed interface SignInProblem {
    data object Unreachable : SignInProblem
    data object NoBrowser : SignInProblem
    data class Failed(val reason: String) : SignInProblem
}

/** Lo que solo puede hacer la actividad. Un `Channel` y no un `StateFlow`: cada evento se atiende una vez. */
sealed interface MainEvent {
    data class OpenBrowser(val url: String) : MainEvent
}

@HiltViewModel
class MainViewModel @Inject constructor(
    private val sessions: SessionManager,
    private val connectivity: ConnectivityMonitor,
) : ViewModel() {

    val session: StateFlow<SessionState> = sessions.state

    private val _signIn = MutableStateFlow(SignInUiState())
    val signIn: StateFlow<SignInUiState> = _signIn.asStateFlow()

    private val _events = Channel<MainEvent>(Channel.BUFFERED)
    val events: Flow<MainEvent> = _events.receiveAsFlow()

    fun onSignInClicked() {
        if (_signIn.value.busy) return
        _signIn.value = SignInUiState(busy = true)
        viewModelScope.launch {
            _events.send(MainEvent.OpenBrowser(sessions.beginSignIn()))
            // El navegador queda delante; si la persona vuelve sin entrar, el botón tiene que seguir vivo.
            _signIn.update { it.copy(busy = false) }
        }
    }

    /** La vuelta del navegador. La de cerrar sesión no trae ni código ni error, y no es una entrada. */
    fun onRedirect(uri: String) {
        if ("code=" !in uri && "error=" !in uri) return
        _signIn.value = SignInUiState(busy = true)
        viewModelScope.launch {
            val problem = when (val result = sessions.completeSignIn(uri)) {
                SignInResult.Success -> null
                SignInResult.Unreachable -> SignInProblem.Unreachable
                is SignInResult.Failed -> SignInProblem.Failed(result.reason)
            }
            _signIn.value = SignInUiState(problem = problem)
        }
    }

    fun onBrowserMissing() {
        _signIn.value = SignInUiState(problem = SignInProblem.NoBrowser)
    }

    /** Lo local se borra siempre; la sesión SSO del navegador solo se cierra si hay cobertura con la que pedirlo. */
    fun onSignOutClicked() {
        viewModelScope.launch {
            val online = connectivity.isOnline.first()
            val endSession = sessions.signOut()
            _signIn.value = SignInUiState()
            if (online && endSession != null) _events.send(MainEvent.OpenBrowser(endSession))
        }
    }
}
