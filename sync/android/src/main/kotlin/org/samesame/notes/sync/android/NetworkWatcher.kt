package org.samesame.notes.sync.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * SYNC-LIVE: tells sync when the device has a usable network again (Wi-Fi back, airplane mode off, switch between
 * networks), so the live socket reconnects at once instead of after its back-off and the outbox goes out.
 */
object NetworkWatcher {
    fun register(context: Context, onAvailable: () -> Unit) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var lastValidated: Network? = null

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val usable = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (!usable || network == lastValidated) return
                lastValidated = network
                onAvailable()
            }

            override fun onLost(network: Network) {
                if (network == lastValidated) lastValidated = null
            }
        }
        // Lives as long as the process; registration can fail on some OEM builds (too many callbacks), sync then
        // still catches up on foreground, by its fallback poll and by WorkManager.
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }
}
