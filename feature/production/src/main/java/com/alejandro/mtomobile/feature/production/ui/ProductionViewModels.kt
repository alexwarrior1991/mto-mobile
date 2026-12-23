package com.alejandro.mtomobile.feature.production.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alejandro.mtomobile.core.common.network.ConnectivityMonitor
import com.alejandro.mtomobile.feature.production.data.ProductionRepository
import com.alejandro.mtomobile.feature.production.model.ReportDetail
import com.alejandro.mtomobile.feature.production.model.ReportSummary
import com.alejandro.mtomobile.feature.production.model.SyncStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class ReportsUiState(
    val loading: Boolean = true,
    val reports: List<ReportSummary> = emptyList(),
    val sync: SyncStatus = SyncStatus(),
    val online: Boolean = true,
)

@HiltViewModel
class ReportsViewModel @Inject constructor(
    private val repository: ProductionRepository,
    connectivity: ConnectivityMonitor,
) : ViewModel() {

    /** La lista sale de la base del dispositivo; la red solo decide lo que dice la barra de estado. */
    val uiState: StateFlow<ReportsUiState> = combine(repository.reports, repository.syncStatus, connectivity.isOnline) { reports, sync, online ->
        ReportsUiState(loading = false, reports = reports, sync = sync, online = online)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReportsUiState())

    fun onRefresh() = repository.refresh()
}

sealed interface ReportDetailUiState {
    data object Loading : ReportDetailUiState
    data object NotFound : ReportDetailUiState
    data class Loaded(val report: ReportDetail) : ReportDetailUiState
}

@HiltViewModel
class ReportDetailViewModel @Inject constructor(repository: ProductionRepository, savedStateHandle: SavedStateHandle) : ViewModel() {

    /** El id llega con la ruta y sobrevive a que el sistema mate el proceso. */
    private val reportId: String = checkNotNull(savedStateHandle[REPORT_ID])

    val uiState: StateFlow<ReportDetailUiState> = repository.report(reportId)
        .map { if (it == null) ReportDetailUiState.NotFound else ReportDetailUiState.Loaded(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReportDetailUiState.Loading)

    companion object {
        const val REPORT_ID = "reportId"
    }
}
