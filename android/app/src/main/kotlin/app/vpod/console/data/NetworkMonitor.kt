package app.vpod.console.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Наблюдение за наличием сети для офлайн-режима (Е.8): экран показывает
 * данные из Room, а при отсутствии сети — плашку «данные из кеша».
 * Проверяется только наличие активной сети (без NET_CAPABILITY_VALIDATED):
 * ESXi обычно живёт в локальной сети без выхода в интернет.
 */
class NetworkMonitor(context: Context) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(currentlyOnline())
    val online: StateFlow<Boolean> = _online.asStateFlow()
    private var registered = false
    private val handler = Handler(Looper.getMainLooper())
    private val recheck = Runnable { _online.value = currentlyOnline() }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handler.removeCallbacks(recheck)
            _online.value = true
        }

        override fun onLost(network: Network) {
            // В момент onLost activeNetwork ещё может указывать на потерянную сеть,
            // поэтому состояние уточняется чуть позже; если уже есть другая сеть —
            // остаёмся онлайн.
            val active = runCatching { cm.activeNetwork }.getOrNull()
            if (active != null && active != network) return
            handler.removeCallbacks(recheck)
            handler.postDelayed(recheck, 400L)
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (cm.activeNetwork != null) {
                handler.removeCallbacks(recheck)
                _online.value = true
            }
        }
    }

    fun start() {
        if (registered) return
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            registered = true
        }
        _online.value = currentlyOnline()
    }

    fun stop() {
        handler.removeCallbacks(recheck)
        if (!registered) return
        runCatching { cm.unregisterNetworkCallback(callback) }
        registered = false
    }

    private fun currentlyOnline(): Boolean = runCatching { cm.activeNetwork != null }.getOrDefault(true)
}
