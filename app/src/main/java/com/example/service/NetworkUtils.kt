package com.example.service

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Helper to discover the active local IPv4 address and matching [NetworkInterface]
 * on the device's Wi-Fi or Ethernet LAN.
 */
object NetworkUtils {

    data class LanInterface(
        val ipAddress: String,
        val networkInterface: NetworkInterface
    )

    /**
     * Finds the best LAN IPv4 address for UPnP/DLNA advertising.
     * Prioritizes Wi-Fi (`wlan`) and Ethernet (`eth`) interfaces over virtual/cellular ones.
     */
    fun findActiveLanInterface(): LanInterface? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            var fallback: LanInterface? = null

            for (netIf in interfaces) {
                if (!netIf.isUp || netIf.isLoopback || netIf.isVirtual) continue
                val name = netIf.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")) {
                    continue
                }

                val ipv4 = netIf.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?: continue

                val candidate = LanInterface(ipv4.hostAddress.orEmpty(), netIf)
                if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en")) {
                    return candidate
                }
                if (fallback == null) {
                    fallback = candidate
                }
            }
            fallback
        } catch (_: Exception) {
            null
        }
    }

    /** Convenience method returning only the local IPv4 string, or empty string if offline. */
    fun getLocalIpAddress(): String = findActiveLanInterface()?.ipAddress.orEmpty()
}
