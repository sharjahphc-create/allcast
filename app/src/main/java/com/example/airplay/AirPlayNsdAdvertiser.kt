package com.example.airplay

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/**
 * Advertises this device on the local Wi-Fi network via Android's native [NsdManager] (mDNS / Bonjour)
 * using both standard AirPlay service types:
 * - `_airplay._tcp.` (Video, HLS, Photos, and Screen Mirroring)
 * - `_raop._tcp.` (AirPlay Audio / RAOP, named `<MAC>@<DeviceName>`)
 *
 * Shares the app's single [com.example.service.MulticastLockManager] so no duplicate multicast
 * lock is created alongside DLNA SSDP.
 */
class AirPlayNsdAdvertiser(context: Context) {

    companion object {
        private const val TAG = "AirPlayNsdAdvertiser"
        private const val TYPE_AIRPLAY = "_airplay._tcp."
        private const val TYPE_RAOP = "_raop._tcp."
    }

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var airPlayListener: NsdManager.RegistrationListener? = null
    private var raopListener: NsdManager.RegistrationListener? = null

    /**
     * Registers `_airplay._tcp.` and `_raop._tcp.` using the shared friendly device name
     * and deterministic MAC-style device ID.
     */
    fun register(friendlyName: String, deviceIdMac: String, port: Int) {
        unregister()

        // 1. Register _airplay._tcp.
        val airPlayInfo = NsdServiceInfo().apply {
            serviceName = friendlyName
            serviceType = TYPE_AIRPLAY
            this.port = port
            setAttribute("deviceid", deviceIdMac)
            setAttribute("features", "0x5A7FFFF7,0x1E")
            setAttribute("flags", "0x4")
            setAttribute("model", "AppleTV3,2")
            setAttribute("srcvers", "220.68")
            setAttribute("vv", "2")
            setAttribute("pi", "b08f5a79-db29-4384-b456-a4784d9e6055")
        }

        val apListener = createListener("AirPlay")
        airPlayListener = apListener
        try {
            nsdManager.registerService(airPlayInfo, NsdManager.PROTOCOL_DNS_SD, apListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register _airplay._tcp: ${e.message}")
            airPlayListener = null
        }

        // 2. Register _raop._tcp. (name format required by Apple devices: "<HEXMAC>@<FriendlyName>")
        val compactMac = deviceIdMac.replace(":", "").uppercase()
        val raopInfo = NsdServiceInfo().apply {
            serviceName = "$compactMac@$friendlyName"
            serviceType = TYPE_RAOP
            this.port = port
            setAttribute("ch", "2")
            setAttribute("cn", "0,1,2,3")
            setAttribute("da", "true")
            setAttribute("et", "0,3,5")
            setAttribute("md", "0,1,2")
            setAttribute("pw", "false")
            setAttribute("sf", "0x4")
            setAttribute("sr", "44100")
            setAttribute("ss", "16")
            setAttribute("tp", "UDP")
            setAttribute("vs", "220.68")
            setAttribute("am", "AppleTV3,2")
            setAttribute("vn", "65537")
        }

        val rpListener = createListener("RAOP")
        raopListener = rpListener
        try {
            nsdManager.registerService(raopInfo, NsdManager.PROTOCOL_DNS_SD, rpListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register _raop._tcp: ${e.message}")
            raopListener = null
        }
    }

    /** Unregisters both mDNS services cleanly. */
    fun unregister() {
        airPlayListener?.let { listener ->
            try {
                nsdManager.unregisterService(listener)
            } catch (_: Exception) {
            }
        }
        airPlayListener = null

        raopListener?.let { listener ->
            try {
                nsdManager.unregisterService(listener)
            } catch (_: Exception) {
            }
        }
        raopListener = null
    }

    private fun createListener(label: String): NsdManager.RegistrationListener {
        return object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "$label mDNS registered as '${serviceInfo.serviceName}' on port ${serviceInfo.port}")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "$label mDNS registration failed: code=$errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "$label mDNS unregistered")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "$label mDNS unregistration failed: code=$errorCode")
            }
        }
    }
}
