package com.example.upnp.services

import com.example.player.CastMetadata
import com.example.player.RendererState

/**
 * Clean boundary between the UPnP SOAP services (which run on NanoHTTPD worker threads)
 * and the [com.example.player.MediaPlaybackController] (which owns ExoPlayer on the main thread).
 */
interface PlaybackGateway {
    fun getCurrentState(): RendererState
    fun setAvTransportUri(uri: String, metadata: CastMetadata)
    fun setNextAvTransportUri(uri: String, metadata: CastMetadata)
    fun play()
    fun pause()
    fun stop()
    fun seekTo(positionMs: Long)
    fun setVolume(volumePercent: Int)
    fun getVolume(): Int
    fun setMute(muted: Boolean)
    fun getMute(): Boolean
}
