package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.player.RendererState
import com.example.service.DlnaServiceBridge
import com.example.service.NetworkUtils
import com.example.service.ReceiverPreferences
import com.example.service.UnifiedCastService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Shared ViewModel for Home, Settings, shared Player, and AirPlay Mirroring screens.
 * Controls the single [UnifiedCastService] that runs both AirPlay and DLNA receivers.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val preferences = ReceiverPreferences(appContext)

    /** Live unified state for both AirPlay and DLNA protocols. */
    val rendererState: StateFlow<RendererState> = DlnaServiceBridge.state

    init {
        val savedUdn = preferences.getOrCreateUdn()
        val savedAirPlayId = preferences.getAirPlayDeviceId()
        val savedName = preferences.getFriendlyName()
        val savedAirPlayEnabled = preferences.isAirPlayEnabled()
        val savedDlnaEnabled = preferences.isDlnaEnabled()

        DlnaServiceBridge.mutableState.update { current ->
            current.copy(
                deviceName = if (current.isReceiverRunning) current.deviceName else savedName,
                udn = current.udn.ifBlank { savedUdn },
                airPlayDeviceId = current.airPlayDeviceId.ifBlank { savedAirPlayId },
                isAirPlayEnabled = if (current.isReceiverRunning) current.isAirPlayEnabled else savedAirPlayEnabled,
                isDlnaEnabled = if (current.isReceiverRunning) current.isDlnaEnabled else savedDlnaEnabled
            )
        }
        refreshLocalIp()
    }

    /** Master ON/OFF switch controlling the single foreground service for both protocols. */
    fun setReceiverEnabled(enabled: Boolean) {
        if (enabled) {
            UnifiedCastService.startService(appContext)
        } else {
            UnifiedCastService.stopService(appContext)
        }
    }

    /** Independent AirPlay protocol toggle (persisted and applied immediately if running). */
    fun setAirPlayEnabled(enabled: Boolean) {
        preferences.setAirPlayEnabled(enabled)
        DlnaServiceBridge.mutableState.update { it.copy(isAirPlayEnabled = enabled) }
        DlnaServiceBridge.setAirPlayEnabled(enabled)
    }

    /** Independent DLNA protocol toggle (persisted and applied immediately if running). */
    fun setDlnaEnabled(enabled: Boolean) {
        preferences.setDlnaEnabled(enabled)
        DlnaServiceBridge.mutableState.update { it.copy(isDlnaEnabled = enabled) }
        DlnaServiceBridge.setDlnaEnabled(enabled)
    }

    /** Saves the shared friendly device name and immediately re-announces BOTH AirPlay and DLNA. */
    fun saveDeviceName(rawName: String): String {
        val cleaned = preferences.setFriendlyName(rawName)
        DlnaServiceBridge.mutableState.update { it.copy(deviceName = cleaned) }
        DlnaServiceBridge.refreshDeviceName(cleaned)
        return cleaned
    }

    /** Refreshes the displayed local Wi-Fi/Ethernet IPv4 address off the main thread. */
    fun refreshLocalIp() {
        viewModelScope.launch(Dispatchers.IO) {
            val ip = NetworkUtils.getLocalIpAddress()
            DlnaServiceBridge.mutableState.update { it.copy(ipAddress = ip) }
        }
    }

    fun togglePlayPause() {
        DlnaServiceBridge.togglePlayPause()
    }

    fun seekTo(positionMs: Long) {
        DlnaServiceBridge.seekTo(positionMs)
    }

    fun seekBy(deltaMs: Long) {
        DlnaServiceBridge.seekBy(deltaMs)
    }

    fun stopPlayback() {
        DlnaServiceBridge.stopPlayback()
    }
}
