package com.alejandro.mtomobile.ui.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.alejandro.mtomobile.R
import com.alejandro.mtomobile.SignInProblem
import com.alejandro.mtomobile.SignInUiState
import com.alejandro.mtomobile.core.designsystem.MtoTheme

/** La entrada. Sin estado propio: pinta lo que recibe y avisa de lo que se pulsa. */
@Composable
fun LoginScreen(state: SignInUiState, sessionExpired: Boolean, onSignIn: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.login_title), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
        Text(stringResource(R.string.login_subtitle), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)

        val problem = when (val p = state.problem) {
            SignInProblem.Unreachable -> stringResource(R.string.login_unreachable)
            SignInProblem.NoBrowser -> stringResource(R.string.login_no_browser)
            is SignInProblem.Failed -> stringResource(R.string.login_failed, p.reason)
            null -> if (sessionExpired) stringResource(R.string.login_session_expired) else null
        }
        if (problem != null) {
            Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }

        // Un botón alto: se pulsa con guantes y de noche.
        Button(onClick = onSignIn, enabled = !state.busy, modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 56.dp)) {
            if (state.busy) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Text(stringResource(R.string.login_sign_in))
            }
        }
        Text(stringResource(R.string.login_needs_coverage), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
}

@Preview(showBackground = true)
@Composable
private fun LoginScreenPreview() {
    MtoTheme { LoginScreen(SignInUiState(problem = SignInProblem.Unreachable), sessionExpired = false, onSignIn = {}) }
}
