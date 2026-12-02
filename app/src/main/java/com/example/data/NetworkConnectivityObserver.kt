package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class NetworkConnectivityObserver(context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _isOnline = MutableStateFlow(checkCurrentOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _reconnectedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val reconnectedEvents: SharedFlow<Unit> = _reconnectedEvents.asSharedFlow()

    private var wasDisconnected = !_isOnline.value
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        val cm = connectivityManager ?: return
        if (callback != null) return

        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val nowOnline = checkCurrentOnline()
                _isOnline.value = nowOnline
                if (nowOnline && wasDisconnected) {
                    wasDisconnected = false
                    _reconnectedEvents.tryEmit(Unit)
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                _isOnline.value = hasInternet
                if (hasInternet && wasDisconnected) {
                    wasDisconnected = false
                    _reconnectedEvents.tryEmit(Unit)
                } else if (!hasInternet) {
                    wasDisconnected = true
                }
            }

            override fun onLost(network: Network) {
                val stillOnline = checkCurrentOnline()
                _isOnline.value = stillOnline
                if (!stillOnline) {
                    wasDisconnected = true
                }
            }
        }

        runCatching {
            cm.registerDefaultNetworkCallback(networkCallback)
            callback = networkCallback
        }
    }

    fun stop() {
        val cm = connectivityManager ?: return
        val cb = callback ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
        callback = null
    }

    private fun checkCurrentOnline(): Boolean {
        val cm = connectivityManager ?: return false
        return runCatching {
            val active = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }
}
