package com.dhruvaapp.kt.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Kotlin port of useNetworkStatus.ts — online/offline detection for
 * gating online-only features (satellite/terrain imagery, live traffic),
 * separate from GNSS availability which already drives dead reckoning
 * regardless of network state.
 *
 * Starts from the current network's real state, then follows callbacks.
 */
fun observeIsOnline(context: Context): Flow<Boolean> = callbackFlow {
    val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    fun hasInternet(network: Network): Boolean {
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(hasInternet(network))
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(hasInternet(network))
        }

        override fun onLost(network: Network) {
            trySend(false)
        }
    }

    // Initial value from the phone's actual current network (was a blind
    // `true`, so launching offline showed "Online" and let the user into
    // search until the first callback). No active network = offline. Sent
    // before registering so a real callback can't be overwritten by it.
    trySend(connectivityManager.activeNetwork?.let { hasInternet(it) } ?: false)

    val request = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()
    connectivityManager.registerNetworkCallback(request, callback)

    awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()
