package com.example.service

import android.content.Context
import java.util.Locale
import java.util.UUID

/**
 * Persists unified receiver settings in SharedPreferences:
 * - Shared friendly device name (used by BOTH AirPlay and DLNA, default "My Cast Receiver")
 * - Persistent DLNA UDN (`uuid:...`), generated once and saved
 * - Deterministic AirPlay MAC-style device ID derived from the UDN
 * - Separate AirPlay and DLNA enabled preferences
 */
class ReceiverPreferences(context: Context) {

    companion object {
        private const val PREFS_NAME = "cast_receiver_prefs"
        private const val KEY_UDN = "persistent_udn"
        private const val KEY_FRIENDLY_NAME = "friendly_device_name"
        private const val KEY_AIRPLAY_ENABLED = "airplay_enabled"
        private const val KEY_DLNA_ENABLED = "dlna_enabled"
        const val DEFAULT_DEVICE_NAME = "My Cast Receiver"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Returns the saved DLNA UDN, creating it once on first launch. */
    fun getOrCreateUdn(): String {
        val existing = prefs.getString(KEY_UDN, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "uuid:${UUID.randomUUID()}"
        prefs.edit().putString(KEY_UDN, created).apply()
        return created
    }

    /**
     * Derives a stable 6-byte locally-administered MAC-style ID (e.g. `02:A4:3F:19:8C:22`)
     * from the saved UDN so AirPlay clients recognize this receiver consistently across restarts.
     */
    fun getAirPlayDeviceId(): String {
        val hex = getOrCreateUdn().removePrefix("uuid:").replace("-", "").uppercase(Locale.US)
        val padded = hex.padEnd(12, 'A')
        // Set first octet to 0x02 (locally administered unicast MAC) for spec compliance
        return listOf(
            "02",
            padded.substring(2, 4),
            padded.substring(4, 6),
            padded.substring(6, 8),
            padded.substring(8, 10),
            padded.substring(10, 12)
        ).joinToString(":")
    }

    /** Returns the shared friendly name used by BOTH AirPlay and DLNA. */
    fun getFriendlyName(): String {
        val saved = prefs.getString(KEY_FRIENDLY_NAME, null)?.trim()
        return if (saved.isNullOrEmpty()) DEFAULT_DEVICE_NAME else saved
    }

    /** Saves a new shared friendly name (falling back to default if blank). */
    fun setFriendlyName(name: String): String {
        val cleaned = name.trim().ifEmpty { DEFAULT_DEVICE_NAME }
        prefs.edit().putString(KEY_FRIENDLY_NAME, cleaned).apply()
        return cleaned
    }

    fun isAirPlayEnabled(): Boolean = prefs.getBoolean(KEY_AIRPLAY_ENABLED, true)

    fun setAirPlayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AIRPLAY_ENABLED, enabled).apply()
    }

    fun isDlnaEnabled(): Boolean = prefs.getBoolean(KEY_DLNA_ENABLED, true)

    fun setDlnaEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DLNA_ENABLED, enabled).apply()
    }
}
