package com.monetization.ikadplugin.internetController

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow

class InternetController private constructor(context: Context) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    companion object {
        @Volatile
        private var INSTANCE: InternetController? = null

        fun getInstance(context: Context): InternetController {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: InternetController(context).also { INSTANCE = it }
            }
        }
    }
    val isInternetConnected: Boolean
        get() {
            try {
                val network = connectivityManager.activeNetwork
                if (network != null) {
                    return connectivityManager.getNetworkCapabilities(network)
                        .isNetworkCapabilitiesValid()
                }
            } catch (e: Exception) {
            android.util.Log.w("IkAdSdk", "Ignored exception", e)
        }
            return false
        }

    private val _online = MutableStateFlow(isInternetConnected)

    /**
     * Live "device has validated internet" state, updated by a default-network callback once
     * [startWatching] ran. Ads use its false -> true change to recover after an offline start.
     */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    @Volatile
    private var watching = false

    /** Registers the default-network callback once; safe to call repeatedly. */
    fun startWatching() {
        if (watching) return
        watching = true
        try {
            connectivityManager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    _online.value = capabilities.isNetworkCapabilitiesValid()
                }

                override fun onLost(network: Network) {
                    _online.value = isInternetConnected
                }

                override fun onUnavailable() {
                    _online.value = false
                }
            })
        } catch (e: Exception) {
            watching = false
            android.util.Log.w("IkAdSdk", "Network callback registration failed", e)
        }
    }

    private fun NetworkCapabilities?.isNetworkCapabilitiesValid(): Boolean = when {
        this == null -> false
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                (hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) -> true

        else -> false
    }

    val isVPNConnected: Boolean
        get() {
            try {
                val networks = connectivityManager.allNetworks
                for (network in networks) {
                    val capabilities = connectivityManager.getNetworkCapabilities(network)
                    if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        return true
                    }
                }
                return false
            } catch (e: Exception) {
            android.util.Log.w("IkAdSdk", "Ignored exception", e)
        }
            return false
        }

    fun observeVPN(): Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
//                Log.d(TAG, "onAvailable: VPN connected")
                trySend(true)
            }

            override fun onLost(network: Network) {
//                Log.d(TAG, "onLost: Disconnected")
                trySend(false)
            }
        }
        connectivityManager.registerNetworkCallback(
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build(),
            callback
        )
        awaitClose {
            connectivityManager.unregisterNetworkCallback(callback)
        }
    }
}