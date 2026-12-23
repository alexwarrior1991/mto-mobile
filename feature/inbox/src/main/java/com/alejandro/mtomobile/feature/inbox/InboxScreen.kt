package com.alejandro.mtomobile.feature.inbox

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.designsystem.MtoTopBar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@Serializable
data object InboxRoute

data class InboxUiState(val loading: Boolean = true, val allowed: Boolean = false, val items: List<InboxItem> = emptyList()) {
    val unread: Int get() = items.count { !it.read }
}

@HiltViewModel
class InboxViewModel @Inject constructor(private val repository: InboxRepository) : ViewModel() {

    val uiState: StateFlow<InboxUiState> = combine(repository.allowed, repository.items) { allowed, items -> InboxUiState(false, allowed, items) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxUiState())

    init {
        repository.refresh()
    }

    fun onRefresh() = repository.refresh()

    fun onRead(id: String) {
        viewModelScope.launch { repository.markRead(id) }
    }

    fun onReadAll() {
        viewModelScope.launch { repository.markAllRead() }
    }
}

@Composable
fun InboxScreen(onBack: () -> Unit, viewModel: InboxViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Sin el permiso de avisos (Android 13) lo nuevo no sale fuera de la aplicación: se pide al entrar aquí.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    Scaffold(
        topBar = {
            MtoTopBar(stringResource(R.string.inbox_title), stringResource(R.string.inbox_back), onBack) {
                TextButton(onClick = viewModel::onRefresh) { Text(stringResource(R.string.inbox_refresh), color = MaterialTheme.colorScheme.onPrimary) }
            }
        },
    ) { padding ->
        InboxContent(state, viewModel::onRead, viewModel::onReadAll, Modifier.padding(padding))
    }
}

@Composable
internal fun InboxContent(state: InboxUiState, onRead: (String) -> Unit = {}, onReadAll: () -> Unit = {}, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        when {
            state.loading -> Unit
            !state.allowed -> Text(stringResource(R.string.inbox_not_allowed), Modifier.padding(24.dp))
            state.items.isEmpty() -> Text(stringResource(R.string.inbox_empty), Modifier.padding(24.dp))
        }
        if (state.unread > 0) TextButton(onClick = onReadAll, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.inbox_read_all)) }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.items, key = { it.id }) { item ->
                val critical = item.severity == "CRITICAL"
                Card(
                    // Tocar un aviso sin leer lo marca como leído.
                    modifier = Modifier.fillMaxWidth().clickable(enabled = !item.read) { onRead(item.id) },
                    colors = CardDefaults.cardColors(
                        containerColor = when {
                            item.read -> MaterialTheme.colorScheme.surfaceVariant
                            critical -> MaterialTheme.colorScheme.errorContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer
                        },
                    ),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = if (item.read) FontWeight.Normal else FontWeight.Bold)
                        item.body?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        Text(
                            item.at.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
