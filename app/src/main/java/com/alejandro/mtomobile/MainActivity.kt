package com.alejandro.mtomobile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.alejandro.mtomobile.core.designsystem.MtoTheme
import com.alejandro.mtomobile.navigation.MtoApp
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Los eventos se atienden solo con la actividad a la vista; al pasar a segundo plano se deja de coleccionar.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.events.collect { event ->
                    when (event) {
                        is MainEvent.OpenBrowser -> openBrowser(event.url)
                    }
                }
            }
        }
        if (savedInstanceState == null) handleRedirect(intent)

        setContent {
            MtoTheme {
                MtoApp(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleRedirect(intent)
    }

    private fun handleRedirect(intent: Intent?) {
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        viewModel.onRedirect(uri.toString())
    }

    /** Una Custom Tab: el navegador del sistema, con su sesión SSO; la aplicación nunca ve la contraseña. */
    private fun openBrowser(url: String) {
        try {
            CustomTabsIntent.Builder().setShowTitle(false).build().launchUrl(this, url.toUri())
        } catch (_: ActivityNotFoundException) {
            viewModel.onBrowserMissing()
        }
    }
}
