package com.example.upnp.services

import com.example.upnp.soap.SoapParser
import com.example.upnp.soap.SoapRequest
import com.example.upnp.ssdp.SsdpConstants

/**
 * Handles SOAP control actions for `urn:schemas-upnp-org:service:RenderingControl:1`.
 *
 * Supported actions:
 * - SetVolume, GetVolume (0..100 integer scale)
 * - SetMute, GetMute (0 or 1)
 * - ListPresets, SelectPreset
 */
class RenderingControlService(
    private val playbackGateway: PlaybackGateway
) {
    fun handleAction(request: SoapRequest): Pair<Boolean, String> {
        val serviceType = SsdpConstants.RENDERING_CONTROL_SERVICE

        return when (request.actionName) {
            "GetVolume" -> {
                val volume = playbackGateway.getVolume().coerceIn(0, 100)
                val args = linkedMapOf("CurrentVolume" to volume.toString())
                true to SoapParser.buildResponse(serviceType, "GetVolume", args)
            }

            "SetVolume" -> {
                val desired = request.arguments["DesiredVolume"]?.toIntOrNull()
                if (desired == null || desired !in 0..100) {
                    false to SoapParser.buildFault(402, "Invalid Args: DesiredVolume must be 0..100")
                } else {
                    playbackGateway.setVolume(desired)
                    true to SoapParser.buildResponse(serviceType, "SetVolume")
                }
            }

            "GetMute" -> {
                val muted = if (playbackGateway.getMute()) "1" else "0"
                val args = linkedMapOf("CurrentMute" to muted)
                true to SoapParser.buildResponse(serviceType, "GetMute", args)
            }

            "SetMute" -> {
                val raw = request.arguments["DesiredMute"]?.trim().orEmpty()
                val muted = raw == "1" || raw.equals("true", ignoreCase = true)
                playbackGateway.setMute(muted)
                true to SoapParser.buildResponse(serviceType, "SetMute")
            }

            "ListPresets" -> {
                val args = linkedMapOf("CurrentPresetNameList" to "FactoryDefaults")
                true to SoapParser.buildResponse(serviceType, "ListPresets", args)
            }

            "SelectPreset" -> {
                true to SoapParser.buildResponse(serviceType, "SelectPreset")
            }

            else -> false to SoapParser.buildFault(401, "Invalid Action: ${request.actionName}")
        }
    }
}
