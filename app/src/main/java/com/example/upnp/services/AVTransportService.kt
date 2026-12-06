package com.example.upnp.services

import com.example.player.TransportState
import com.example.upnp.soap.DidlLiteParser
import com.example.upnp.soap.SoapParser
import com.example.upnp.soap.SoapRequest
import com.example.upnp.soap.TimeFormatter
import com.example.upnp.ssdp.SsdpConstants

/**
 * Handles all SOAP control actions for `urn:schemas-upnp-org:service:AVTransport:1`.
 *
 * Supported actions:
 * - SetAVTransportURI, SetNextAVTransportURI
 * - Play, Pause, Stop, Seek, Next, Previous
 * - GetPositionInfo, GetTransportInfo, GetMediaInfo
 * - GetDeviceCapabilities, GetTransportSettings, GetCurrentTransportActions
 */
class AVTransportService(
    private val playbackGateway: PlaybackGateway
) {
    /**
     * Processes a SOAP request and returns a pair of `(isSuccess, xmlResponseBody)`.
     */
    fun handleAction(request: SoapRequest): Pair<Boolean, String> {
        val serviceType = SsdpConstants.AV_TRANSPORT_SERVICE

        return when (request.actionName) {
            "SetAVTransportURI" -> {
                val uri = request.arguments["CurrentURI"].orEmpty().trim()
                val rawMeta = request.arguments["CurrentURIMetaData"].orEmpty()
                if (uri.isEmpty()) {
                    playbackGateway.stop()
                } else {
                    val metadata = DidlLiteParser.parse(rawMeta, uri)
                    playbackGateway.setAvTransportUri(uri, metadata)
                }
                true to SoapParser.buildResponse(serviceType, "SetAVTransportURI")
            }

            "SetNextAVTransportURI" -> {
                val nextUri = request.arguments["NextURI"].orEmpty().trim()
                val rawMeta = request.arguments["NextURIMetaData"].orEmpty()
                val metadata = DidlLiteParser.parse(rawMeta, nextUri)
                playbackGateway.setNextAvTransportUri(nextUri, metadata)
                true to SoapParser.buildResponse(serviceType, "SetNextAVTransportURI")
            }

            "Play" -> {
                playbackGateway.play()
                true to SoapParser.buildResponse(serviceType, "Play")
            }

            "Pause" -> {
                playbackGateway.pause()
                true to SoapParser.buildResponse(serviceType, "Pause")
            }

            "Stop" -> {
                playbackGateway.stop()
                true to SoapParser.buildResponse(serviceType, "Stop")
            }

            "Seek" -> {
                val unit = request.arguments["Unit"].orEmpty()
                val target = request.arguments["Target"].orEmpty()
                if (unit.equals("REL_TIME", ignoreCase = true) ||
                    unit.equals("ABS_TIME", ignoreCase = true) ||
                    unit.isBlank()
                ) {
                    val targetMs = TimeFormatter.parseUpnpTimeToMillis(target)
                    playbackGateway.seekTo(targetMs)
                    true to SoapParser.buildResponse(serviceType, "Seek")
                } else {
                    false to SoapParser.buildFault(710, "Seek mode not supported")
                }
            }

            "Next", "Previous" -> {
                // Single-item renderer: restart track on Previous, acknowledge Next cleanly
                if (request.actionName == "Previous") {
                    playbackGateway.seekTo(0L)
                }
                true to SoapParser.buildResponse(serviceType, request.actionName)
            }

            "GetPositionInfo" -> {
                val state = playbackGateway.getCurrentState()
                val duration = TimeFormatter.formatUpnpTime(state.durationMs)
                val position = TimeFormatter.formatUpnpTime(state.positionMs)
                val track = if (state.mediaUri.isNotBlank()) "1" else "0"
                val args = linkedMapOf(
                    "Track" to track,
                    "TrackDuration" to duration,
                    "TrackMetaData" to state.metadata.rawDidlLite,
                    "TrackURI" to state.mediaUri,
                    "RelTime" to position,
                    "AbsTime" to position,
                    "RelCount" to "2147483647",
                    "AbsCount" to "2147483647"
                )
                true to SoapParser.buildResponse(serviceType, "GetPositionInfo", args)
            }

            "GetTransportInfo" -> {
                val state = playbackGateway.getCurrentState()
                val args = linkedMapOf(
                    "CurrentTransportState" to state.transportState.name,
                    "CurrentTransportStatus" to "OK",
                    "CurrentSpeed" to "1"
                )
                true to SoapParser.buildResponse(serviceType, "GetTransportInfo", args)
            }

            "GetMediaInfo" -> {
                val state = playbackGateway.getCurrentState()
                val duration = TimeFormatter.formatUpnpTime(state.durationMs)
                val nrTracks = if (state.mediaUri.isNotBlank()) "1" else "0"
                val args = linkedMapOf(
                    "NrTracks" to nrTracks,
                    "MediaDuration" to duration,
                    "CurrentURI" to state.mediaUri,
                    "CurrentURIMetaData" to state.metadata.rawDidlLite,
                    "NextURI" to state.nextMediaUri.ifBlank { "NOT_IMPLEMENTED" },
                    "NextURIMetaData" to "",
                    "PlayMedium" to "NETWORK",
                    "RecordMedium" to "NOT_IMPLEMENTED",
                    "WriteStatus" to "NOT_IMPLEMENTED"
                )
                true to SoapParser.buildResponse(serviceType, "GetMediaInfo", args)
            }

            "GetDeviceCapabilities" -> {
                val args = linkedMapOf(
                    "PlayMedia" to "NETWORK",
                    "RecMedia" to "NOT_IMPLEMENTED",
                    "RecQualityModes" to "NOT_IMPLEMENTED"
                )
                true to SoapParser.buildResponse(serviceType, "GetDeviceCapabilities", args)
            }

            "GetTransportSettings" -> {
                val args = linkedMapOf(
                    "PlayMode" to "NORMAL",
                    "RecQualityMode" to "NOT_IMPLEMENTED"
                )
                true to SoapParser.buildResponse(serviceType, "GetTransportSettings", args)
            }

            "GetCurrentTransportActions" -> {
                val state = playbackGateway.getCurrentState()
                val actions = when (state.transportState) {
                    TransportState.PLAYING -> "Stop,Pause,Seek"
                    TransportState.PAUSED_PLAYBACK -> "Play,Stop,Seek"
                    TransportState.STOPPED -> if (state.mediaUri.isNotBlank()) "Play,Stop" else ""
                    TransportState.TRANSITIONING -> "Stop"
                    TransportState.NO_MEDIA_PRESENT -> ""
                }
                val args = linkedMapOf("Actions" to actions)
                true to SoapParser.buildResponse(serviceType, "GetCurrentTransportActions", args)
            }

            else -> false to SoapParser.buildFault(401, "Invalid Action: ${request.actionName}")
        }
    }
}
