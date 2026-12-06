package com.example.service

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log

/**
 * Single, shared manager for Android's [WifiManager.MulticastLock].
 *
 * Both AirPlay mDNS (224.0.0.251:5353) and DLNA SSDP (239.255.255.250:1900) require Wi-Fi
 * multicast packet reception. Keeping ONE shared lock owned by [UnifiedCastService] avoids
 * duplicate MulticastLock conflicts and ensures clean release when the receiver turns off.
 */
class MulticastLockManager(context: Context) {

    companion object {
        private const val TAG = "MulticastLockManager"
    }

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var lock: WifiManager.MulticastLock? = null

    @Synchronized
    fun acquire() {
        if (lock?.isHeld == true) return
        try {
            val manager = wifiManager ?: return
            lock = manager.createMulticastLock("UnifiedCastMulticastLock").apply {
                setReferenceCounted(false)
                acquire()
            }
            Log.i(TAG, "Shared WifiManager.MulticastLock acquired")
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire shared MulticastLock: ${e.message}")
        }
    }

    @Synchronized
    fun release() {
        try {
            lock?.let { existing ->
                if (existing.isHeld) {
                    existing.release()
                    Log.i(TAG, "Shared WifiManager.MulticastLock released")
                }
            }
        } catch (_: Exception) {
        }
        lock = null
    }
}
