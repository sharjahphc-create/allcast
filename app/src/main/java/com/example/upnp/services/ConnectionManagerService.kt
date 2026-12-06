package com.example.upnp.services

import com.example.upnp.soap.SoapParser
import com.example.upnp.soap.SoapRequest
import com.example.upnp.ssdp.SsdpConstants

/**
 * Handles SOAP control actions for `urn:schemas-upnp-org:service:ConnectionManager:1`.
 *
 * Advertises all video, audio, streaming (HLS/DASH), and photo MIME types that ExoPlayer
 * and Coil can render so casting controllers (BubbleUPnP, Windows Cast, VLC) know what
 * formats they can send directly without unnecessary transcoding.
 */
class ConnectionManagerService {

    companion object {
        val SINK_PROTOCOL_INFO: String = listOf(
            // Video formats
            "http-get:*:video/mp4:*",
            "http-get:*:video/x-matroska:*",
            "http-get:*:video/mkv:*",
            "http-get:*:video/webm:*",
            "http-get:*:video/mpeg:*",
            "http-get:*:video/mp2t:*",
            "http-get:*:video/x-msvideo:*",
            "http-get:*:video/quicktime:*",
            "http-get:*:video/3gpp:*",
            // Adaptive streaming (HLS & DASH)
            "http-get:*:application/x-mpegURL:*",
            "http-get:*:application/vnd.apple.mpegurl:*",
            "http-get:*:application/dash+xml:*",
            // Audio formats
            "http-get:*:audio/mpeg:*",
            "http-get:*:audio/mp4:*",
            "http-get:*:audio/aac:*",
            "http-get:*:audio/flac:*",
            "http-get:*:audio/x-flac:*",
            "http-get:*:audio/ogg:*",
            "http-get:*:audio/wav:*",
            "http-get:*:audio/x-wav:*",
            "http-get:*:audio/L16:*",
            // Photo / image formats
            "http-get:*:image/jpeg:*",
            "http-get:*:image/png:*",
            "http-get:*:image/webp:*",
            "http-get:*:image/gif:*",
            "http-get:*:image/bmp:*",
            // Catch-all fallback for non-standard MIME strings
            "http-get:*:*:*"
        ).joinToString(",")
    }

    fun handleAction(request: SoapRequest): Pair<Boolean, String> {
        val serviceType = SsdpConstants.CONNECTION_MANAGER_SERVICE

        return when (request.actionName) {
            "GetProtocolInfo" -> {
                val args = linkedMapOf(
                    "Source" to "",
                    "Sink" to SINK_PROTOCOL_INFO
                )
                true to SoapParser.buildResponse(serviceType, "GetProtocolInfo", args)
            }

            "GetCurrentConnectionIDs" -> {
                val args = linkedMapOf("ConnectionIDs" to "0")
                true to SoapParser.buildResponse(serviceType, "GetCurrentConnectionIDs", args)
            }

            "GetCurrentConnectionInfo" -> {
                val args = linkedMapOf(
                    "RcsID" to "0",
                    "AVTransportID" to "0",
                    "ProtocolInfo" to "",
                    "PeerConnectionManager" to "",
                    "PeerConnectionID" to "-1",
                    "Direction" to "Input",
                    "Status" to "OK"
                )
                true to SoapParser.buildResponse(serviceType, "GetCurrentConnectionInfo", args)
            }

            else -> false to SoapParser.buildFault(401, "Invalid Action: ${request.actionName}")
        }
    }
}
