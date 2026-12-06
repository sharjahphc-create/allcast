package com.example.airplay

import android.content.Context
import android.util.Log
import com.example.player.ActiveProtocol
import com.example.player.RendererState
import com.example.player.TransportState
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * AirPlay HTTP Receiver Server running on port 7000 (completely separate from DLNA's port 8192).
 *
 * Implements standard AirPlay media casting endpoints:
 * - `GET /server-info` -> Device capability XML plist
 * - `POST /play` -> Cast video or HLS URL (supports both plain-text and XML plist payloads)
 * - `POST /scrub` & `GET /scrub` -> Seek and query current playback position
 * - `POST /rate` -> Play (`value=1`) or Pause (`value=0`)
 * - `POST /stop` -> Stop playback cleanly
 * - `PUT /photo` -> Receive JPEG/PNG photo bytes and display full screen on the shared PlayerScreen
 * - `GET /playback-info` -> Live XML plist playback telemetry read from the shared [RendererState]
 * - `POST /reverse`, `PUT /setProperty`, `POST /getProperty` -> Event channel & property acks
 */
class AirPlayHttpServer(
    private val context: Context,
    port: Int,
    private val deviceIdMac: String,
    private val stateProvider: () -> RendererState,
    private val listener: AirPlaySessionListener
) : NanoHTTPD(port) {

    companion object {
        private const val TAG = "AirPlayHttpServer"
        private const val MIME_PLIST = "text/x-apple-plist+xml"

        /**
         * Parses AirPlay `/play` request payloads in either standard plain-text format:
         * ```
         * Content-Location: http://example.com/video.m3u8
         * Start-Position: 0.15
         * ```
         * or XML plist format (`<key>Content-Location</key><string>...</string>`).
         */
        fun parsePlayPayload(rawBody: String): PlayPayload {
            val trimmed = rawBody.trim()
            if (trimmed.isEmpty()) return PlayPayload("", 0f, "")

            if (trimmed.startsWith("<?xml") || trimmed.contains("<plist")) {
                val url = Regex(
                    "<key>\\s*Content-Location\\s*</key>\\s*<string>([^<]+)</string>",
                    RegexOption.IGNORE_CASE
                ).find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()

                val startPos = Regex(
                    "<key>\\s*Start-Position\\s*</key>\\s*<(?:real|integer)>([^<]+)</(?:real|integer)>",
                    RegexOption.IGNORE_CASE
                ).find(trimmed)?.groupValues?.get(1)?.trim()?.toFloatOrNull() ?: 0f

                val title = Regex(
                    "<key>\\s*title\\s*</key>\\s*<string>([^<]+)</string>",
                    RegexOption.IGNORE_CASE
                ).find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()

                return PlayPayload(url, startPos.coerceIn(0f, 1f), title)
            }

            // Plain-text key: value lines
            var url = ""
            var startPos = 0f
            var title = ""
            for (line in trimmed.split("\r\n", "\n")) {
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                val key = line.substring(0, idx).trim().lowercase(Locale.US)
                val value = line.substring(idx + 1).trim()
                when (key) {
                    "content-location" -> url = value
                    "start-position" -> startPos = value.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f
                    "title" -> title = value
                }
            }
            return PlayPayload(url, startPos, title)
        }
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri.orEmpty()
        val method = session.method
        Log.d(TAG, "AirPlay $method $uri params=${session.parameters}")

        return try {
            when {
                method == Method.GET && uri == "/server-info" -> handleServerInfo()
                method == Method.POST && uri == "/play" -> handlePlay(session)
                method == Method.POST && uri == "/scrub" -> handleScrubSet(session)
                method == Method.GET && uri == "/scrub" -> handleScrubGet()
                method == Method.POST && uri == "/rate" -> handleRate(session)
                method == Method.POST && uri == "/stop" -> {
                    listener.onStopSession()
                    okEmpty()
                }
                method == Method.PUT && uri == "/photo" -> handlePhoto(session)
                method == Method.GET && uri == "/playback-info" -> handlePlaybackInfo()
                method == Method.POST && uri == "/reverse" -> {
                    newFixedLengthResponse(Response.Status.SWITCH_PROTOCOL, MIME_PLAINTEXT, "").apply {
                        addHeader("Upgrade", "PTTH/1.0")
                        addHeader("Connection", "Upgrade")
                    }
                }
                uri == "/setProperty" || uri == "/getProperty" || uri == "/authorize" -> okEmpty()
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not Found")
            }
        } catch (e: Exception) {
            Log.e(TAG, "AirPlay error handling $method $uri", e)
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, e.message ?: "Error")
        }
    }

    private fun handleServerInfo(): Response {
        val plist = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>deviceid</key>
  <string>$deviceIdMac</string>
  <key>features</key>
  <integer>119</integer>
  <key>model</key>
  <string>AppleTV3,2</string>
  <key>protovers</key>
  <string>1.0</string>
  <key>srcvers</key>
  <string>220.68</string>
</dict>
</plist>"""
        return newFixedLengthResponse(Response.Status.OK, MIME_PLIST, plist)
    }

    private fun handlePlay(session: IHTTPSession): Response {
        val bodyMap = HashMap<String, String>()
        session.parseBody(bodyMap)
        val rawBody = bodyMap["postData"].orEmpty()

        val parsed = parsePlayPayload(rawBody)
        if (parsed.url.isBlank()) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing Content-Location")
        }

        listener.onPlayVideoUrl(
            url = parsed.url,
            startPositionFraction = parsed.startPosition,
            title = parsed.title
        )
        return okEmpty()
    }

    private fun handleScrubSet(session: IHTTPSession): Response {
        val positionSeconds = session.parameters["position"]?.firstOrNull()?.toDoubleOrNull()
        if (positionSeconds != null && positionSeconds >= 0.0) {
            listener.onScrub(positionSeconds)
        }
        return okEmpty()
    }

    private fun handleScrubGet(): Response {
        val state = stateProvider()
        val durationSec = if (state.activeProtocol == ActiveProtocol.AIRPLAY) state.durationMs / 1000.0 else 0.0
        val positionSec = if (state.activeProtocol == ActiveProtocol.AIRPLAY) state.positionMs / 1000.0 else 0.0
        val body = String.format(Locale.US, "duration: %.6f\nposition: %.6f\n", durationSec, positionSec)
        return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, body)
    }

    private fun handleRate(session: IHTTPSession): Response {
        val rate = session.parameters["value"]?.firstOrNull()?.toFloatOrNull() ?: 1f
        listener.onRateChanged(rate)
        return okEmpty()
    }

    private fun handlePhoto(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength <= 0 || contentLength > 30 * 1024 * 1024) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Invalid photo size")
        }

        // Write incoming photo bytes into app cache so Coil renders it cleanly on the shared PlayerScreen
        val photoFile = File(context.cacheDir, "airplay_photo_${System.currentTimeMillis()}.jpg")
        // Clean up older cached AirPlay photos
        context.cacheDir.listFiles { f -> f.name.startsWith("airplay_photo_") }
            ?.forEach { old -> if (old != photoFile) old.delete() }

        val input = session.inputStream
        FileOutputStream(photoFile).use { out ->
            val buffer = ByteArray(8192)
            var remaining = contentLength
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }

        listener.onShowPhoto(photoFile.absolutePath)
        return okEmpty()
    }

    private fun handlePlaybackInfo(): Response {
        val state = stateProvider()
        val isAirPlayActive = state.activeProtocol == ActiveProtocol.AIRPLAY && state.hasActiveMedia
        val durationSec = if (isAirPlayActive) state.durationMs / 1000.0 else 0.0
        val positionSec = if (isAirPlayActive) state.positionMs / 1000.0 else 0.0
        val rate = if (isAirPlayActive && state.transportState == TransportState.PLAYING) 1.0 else 0.0
        val ready = if (isAirPlayActive) "<true/>" else "<false/>"

        val plist = String.format(
            Locale.US,
            """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>duration</key>
  <real>%.6f</real>
  <key>position</key>
  <real>%.6f</real>
  <key>rate</key>
  <real>%.1f</real>
  <key>readyToPlay</key>
  $ready
  <key>playbackBufferEmpty</key>
  <false/>
  <key>playbackBufferFull</key>
  <false/>
  <key>playbackLikelyToKeepUp</key>
  <true/>
  <key>loadedTimeRanges</key>
  <array>
    <dict>
      <key>duration</key>
      <real>%.6f</real>
      <key>start</key>
      <real>0.0</real>
    </dict>
  </array>
  <key>seekableTimeRanges</key>
  <array>
    <dict>
      <key>duration</key>
      <real>%.6f</real>
      <key>start</key>
      <real>0.0</real>
    </dict>
  </array>
</dict>
</plist>""",
            durationSec,
            positionSec,
            rate,
            durationSec,
            durationSec
        )
        return newFixedLengthResponse(Response.Status.OK, MIME_PLIST, plist)
    }

    private fun okEmpty(): Response {
        return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "")
    }

    data class PlayPayload(
        val url: String,
        val startPosition: Float,
        val title: String
    )
}
