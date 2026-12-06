package com.example.service

import android.view.Surface
import androidx.media3.exoplayer.ExoPlayer
import com.example.player.RendererState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process bridge connecting the single [UnifiedCastService] with all Jetpack Compose screens
 * (Home, Settings, shared PlayerScreen, and AirPlay MirroringScreen).
 */
object DlnaServiceBridge {

    internal val mutableState = MutableStateFlow(RendererState())

    /** Live observable state of both AirPlay and DLNA receivers and active playback. */
    val state: StateFlow<RendererState> = mutableState.asStateFlow()

    @Volatile
    private var activeService: UnifiedCastService? = null

    internal fun attachService(service: UnifiedCastService) {
        activeService = service
    }

    internal fun detachService(service: UnifiedCastService) {
        if (activeService === service) {
            activeService = null
        }
    }

    /** Returns the ONE shared Media3 [ExoPlayer] used for both DLNA and AirPlay video/audio. */
    fun getExoPlayer(): ExoPlayer? = activeService?.getExoPlayer()

    fun setAirPlayEnabled(enabled: Boolean) {
        activeService?.setAirPlayEnabled(enabled)
    }

    fun setDlnaEnabled(enabled: Boolean) {
        activeService?.setDlnaEnabled(enabled)
    }

    fun togglePlayPause() {
        activeService?.togglePlayPause()
    }

    fun seekTo(positionMs: Long) {
        activeService?.seekTo(positionMs)
    }

    fun seekBy(deltaMs: Long) {
        activeService?.seekBy(deltaMs)
    }

    fun stopPlayback() {
        activeService?.stopActiveSession()
    }

    fun attachMirrorSurface(surface: Surface) {
        activeService?.attachMirrorSurface(surface)
    }

    fun detachMirrorSurface() {
        activeService?.detachMirrorSurface()
    }

    fun refreshDeviceName(newName: String) {
        activeService?.onFriendlyNameUpdated(newName)
    }
}
