package com.example.airplay

import android.content.Context
import android.util.Log
import com.example.player.RendererState
import fi.iki.elonen.NanoHTTPD

/**
 * Default self-contained Kotlin implementation of [AirPlayBackend].
 *
 * Coordinates:
 * 1. [AirPlayNsdAdvertiser] for mDNS `_airplay._tcp` and `_raop._tcp` discovery
 * 2. [AirPlayHttpServer] on port 7000 (auto-falls back to 7001..7005 if busy) for video/HLS/photos
 * 3. [AirPlayMirrorDecoder] on port 7100 for screen mirroring onto its dedicated surface
 *
 * Notice how AirPlay uses ports 7000/7100 while DLNA uses port 8192 — zero port clashes!
 */
class BuiltInAirPlayEngine(
    private val context: Context,
    private val stateProvider: () -> RendererState
) : AirPlayBackend {

    companion object {
        private const val TAG = "BuiltInAirPlayEngine"
        const val BASE_AIRPLAY_HTTP_PORT = 7000
        const val BASE_AIRPLAY_MIRROR_PORT = 7100
        private const val MAX_PORT_ATTEMPTS = 6
    }

    private val nsdAdvertiser = AirPlayNsdAdvertiser(context)
    private var httpServer: AirPlayHttpServer? = null
    private var mirrorDecoder: AirPlayMirrorDecoder? = null
    private var currentDeviceIdMac: String = "AA:BB:CC:DD:EE:FF"

    @Volatile
    override var isRunning: Boolean = false
        private set

    override var httpPort: Int = BASE_AIRPLAY_HTTP_PORT
        private set

    override var mirrorPort: Int = BASE_AIRPLAY_MIRROR_PORT
        private set

    override fun start(
        friendlyName: String,
        deviceIdMac: String,
        listener: AirPlaySessionListener
    ): Boolean {
        if (isRunning) return true
        currentDeviceIdMac = deviceIdMac

        // 1. Start AirPlay HTTP server on an available port starting at 7000
        var boundPort: Int? = null
        for (offset in 0 until MAX_PORT_ATTEMPTS) {
            val candidate = BASE_AIRPLAY_HTTP_PORT + offset
            try {
                val server = AirPlayHttpServer(
                    context = context,
                    port = candidate,
                    deviceIdMac = deviceIdMac,
                    stateProvider = stateProvider,
                    listener = listener
                )
                server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                httpServer = server
                boundPort = candidate
                break
            } catch (e: Exception) {
                Log.w(TAG, "AirPlay HTTP port $candidate busy, trying next: ${e.message}")
            }
        }

        if (boundPort == null) {
            listener.onAirPlayError("Could not bind AirPlay HTTP port ($BASE_AIRPLAY_HTTP_PORT)")
            return false
        }
        httpPort = boundPort

        // 2. Start dedicated mirroring surface listener on port 7100
        val mirror = AirPlayMirrorDecoder(BASE_AIRPLAY_MIRROR_PORT, listener)
        if (mirror.start()) {
            mirrorDecoder = mirror
            mirrorPort = BASE_AIRPLAY_MIRROR_PORT
        }

        // 3. Advertise both _airplay._tcp and _raop._tcp via NsdManager
        nsdAdvertiser.register(friendlyName, deviceIdMac, httpPort)
        isRunning = true
        Log.i(TAG, "AirPlay engine started as '$friendlyName' (HTTP=$httpPort, Mirror=$mirrorPort)")
        return true
    }

    override fun stop() {
        isRunning = false
        nsdAdvertiser.unregister()

        try {
            httpServer?.stop()
        } catch (_: Exception) {
        }
        httpServer = null

        try {
            mirrorDecoder?.stop()
        } catch (_: Exception) {
        }
        mirrorDecoder = null
        Log.i(TAG, "AirPlay engine stopped")
    }

    override fun updateDeviceName(newFriendlyName: String) {
        if (!isRunning) return
        nsdAdvertiser.register(newFriendlyName, currentDeviceIdMac, httpPort)
    }

    override fun stopActiveSession() {
        mirrorDecoder?.stopActiveMirrorSession()
    }

    override fun attachMirrorSurface(surface: android.view.Surface) {
        mirrorDecoder?.attachSurface(surface)
    }

    override fun detachMirrorSurface() {
        mirrorDecoder?.detachSurface()
    }
}
