package com.amurcanov.tgwsproxy

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Следит за сетью телефона. При переходе Wi-Fi ↔ мобильная ядро сразу берёт
 * способ обхода, запомненный для новой сети, и переподключается.
 */
class NetworkWatch(context: Context, private val scope: CoroutineScope) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var network: Network? = null
    private var name: String? = null
    private var pending: Job? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) = update(n, nameOf(caps))
    }

    fun start() {
        // До Android 7 такого слежения нет: сеть определяется при запуске прокси.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching { cm.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w("TgWsProxy", "Network watch failed", it) }
    }

    fun stop() {
        runCatching { cm.unregisterNetworkCallback(callback) }
        pending?.cancel()
    }

    @Synchronized
    private fun update(n: Network, newName: String) {
        if (n == network && newName == name) return
        val first = network == null
        network = n
        name = newName
        pending?.cancel()
        pending = scope.launch {
            // При переходе система шлёт несколько событий подряд.
            if (!first) delay(700)
            runCatching { NativeProxy.setNetwork(newName, reconnected = !first) }
                .onFailure { Log.w("TgWsProxy", "Network switch failed", it) }
        }
    }

    companion object {
        fun nameOf(caps: NetworkCapabilities): String = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
            else -> "other"
        }

        /** Передаёт ядру текущую сеть — перед запуском прокси и проверками. */
        fun apply(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return
            NativeProxy.setNetwork(nameOf(caps), reconnected = false)
        }
    }
}
