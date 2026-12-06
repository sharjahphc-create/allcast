package com.example.upnp.ssdp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Standard SSDP and UPnP 1.0/1.1 constants for a DLNA MediaRenderer:1 device.
 */
object SsdpConstants {
    const val MULTICAST_ADDRESS = "239.255.255.250"
    const val MULTICAST_PORT = 1900

    const val ROOT_DEVICE = "upnp:rootdevice"
    const val MEDIA_RENDERER_DEVICE = "urn:schemas-upnp-org:device:MediaRenderer:1"
    const val AV_TRANSPORT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    const val RENDERING_CONTROL_SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"
    const val CONNECTION_MANAGER_SERVICE = "urn:schemas-upnp-org:service:ConnectionManager:1"

    const val SERVER_HEADER = "Android/14 UPnP/1.0 CastReceiver/1.0"
    const val CACHE_MAX_AGE_SECONDS = 1800

    /** Returns the 6 standard SSDP notification types (NT) a MediaRenderer must advertise. */
    fun allNotificationTargets(udn: String): List<String> = listOf(
        ROOT_DEVICE,
        udn,
        MEDIA_RENDERER_DEVICE,
        AV_TRANSPORT_SERVICE,
        RENDERING_CONTROL_SERVICE,
        CONNECTION_MANAGER_SERVICE
    )

    /** Builds the matching USN (Unique Service Name) header for a given NT/ST target. */
    fun buildUsn(udn: String, target: String): String {
        return if (target == udn) udn else "$udn::$target"
    }

    /** Formats the current time in RFC-1123 GMT format required by SSDP HTTP headers. */
    fun currentHttpDate(): String {
        val formatter = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        formatter.timeZone = TimeZone.getTimeZone("GMT")
        return formatter.format(Date())
    }
}
