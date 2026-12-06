package com.example.airplay

import android.view.Surface

/**
 * Callbacks emitted by an [AirPlayBackend] into the unified foreground service so that:
 * - Video/HLS/photo casts play on the ONE shared Media3 ExoPlayer & PlayerScreen
 * - Screen mirroring renders on its own dedicated hardware [Surface]
 * - Starting any AirPlay session automatically arbitrates ("newest session wins") against DLNA
 */
interface AirPlaySessionListener {
    fun onPlayVideoUrl(url: String, startPositionFraction: Float, title: String = "")
    fun onShowPhoto(localPhotoPath: String)
    fun onScrub(positionSeconds: Double)
    fun onRateChanged(rate: Float)
    fun onStopSession()
    fun onMirroringStarted(width: Int, height: Int)
    fun onMirroringStopped()
    fun onVolumeChanged(volumePercent: Int)
    fun onAirPlayError(message: String)
}

/**
 * Clean abstraction for the AirPlay receiver implementation.
 *
 * By default, [BuiltInAirPlayEngine] runs a self-contained Kotlin AirPlay server (mDNS via
 * NsdManager, AirPlay HTTP video/HLS/photo server on port 7000, and H.264/HEVC mirroring
 * decoder on port 7100).
 *
 * If you merge this into a local fork of `android-airplay-server` (UxPlay/JNI), you can keep
 * all native AirPlay/FairPlay code untouched and simply implement this interface as a thin wrapper.
 */
interface AirPlayBackend {
    val isRunning: Boolean
    val httpPort: Int
    val mirrorPort: Int

    fun start(friendlyName: String, deviceIdMac: String, listener: AirPlaySessionListener): Boolean
    fun stop()
    fun updateDeviceName(newFriendlyName: String)
    fun stopActiveSession()
    fun attachMirrorSurface(surface: Surface)
    fun detachMirrorSurface()
}
