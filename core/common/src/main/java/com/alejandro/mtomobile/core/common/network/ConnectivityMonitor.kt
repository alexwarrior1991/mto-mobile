package com.alejandro.mtomobile.core.common.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/** Si el dispositivo tiene una red con salida a internet. Es una pista para la pantalla, no una garantía: manda la respuesta del servicio. */
interface ConnectivityMonitor {
    val isOnline: Flow<Boolean>
}

@Singleton
class AndroidConnectivityMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
) : ConnectivityMonitor {

    /** Flow frío sobre el callback del sistema: se registra al coleccionar y se retira al cancelar. */
    override val isOnline: Flow<Boolean> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            trySend(false)
            close()
            return@callbackFlow
        }
        val usable = mutableSetOf<Network>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) usable += network else usable -= network
                trySend(usable.isNotEmpty())
            }

            override fun onLost(network: Network) {
                usable -= network
                trySend(usable.isNotEmpty())
            }
        }
        val active = manager.getNetworkCapabilities(manager.activeNetwork)
        trySend(active?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        manager.registerNetworkCallback(request, callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged().conflate()
}

@Module
@InstallIn(SingletonComponent::class)
interface ConnectivityModule {
    @Binds
    fun connectivityMonitor(monitor: AndroidConnectivityMonitor): ConnectivityMonitor
}
