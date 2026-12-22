package com.aashrith.phoneradar

import android.content.Context
import android.net.wifi.p2p.WifiP2pManager

/**
 * Wi-Fi Direct discovery foundation.
 * Peer approval and TCP location transport are deliberately separate stages.
 */
class WifiDirectManager(private val context: Context) {
    private val manager =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    fun isAvailable(): Boolean = manager != null

    fun discover(onStarted: () -> Unit, onError: (String) -> Unit) {
        val wifiManager = manager ?: run {
            onError("Wi-Fi Direct is not available on this device")
            return
        }
        val channel = wifiManager.initialize(context, context.mainLooper, null)
        wifiManager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = onStarted()
            override fun onFailure(reason: Int) {
                onError("Wi-Fi Direct discovery failed: $reason")
            }
        })
    }
}
