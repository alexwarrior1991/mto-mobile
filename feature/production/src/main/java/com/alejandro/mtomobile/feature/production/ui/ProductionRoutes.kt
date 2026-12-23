package com.alejandro.mtomobile.feature.production.ui

import kotlinx.serialization.Serializable

/** Las rutas de producción, tipadas. El nombre del argumento es el que lee el ViewModel de la ficha. */
@Serializable
data object ReportsRoute

@Serializable
data class ReportDetailRoute(val reportId: String)

@Serializable
data object NewReportRoute

@Serializable
data class AddEntriesRoute(val reportId: String)

@Serializable
data class ReportPeopleRoute(val reportId: String)

@Serializable
data class ReportVehiclesRoute(val reportId: String)

@Serializable
data class AddMaterialRoute(val reportId: String)

@Serializable
data object ProgressRoute

@Serializable
data class TrackProgressRoute(val trackId: Long)
