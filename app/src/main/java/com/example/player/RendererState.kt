package com.example.player

/**
 * Which casting protocol currently owns the active playback / mirroring session.
 * When both AirPlay and DLNA receive cast requests, the newest session wins and
 * updates this value while stopping the older protocol cleanly.
 */
enum class ActiveProtocol {
    NONE,
    DLNA,
    AIRPLAY,
    AIRPLAY_MIRROR
}

/**
 * The kind of media currently being cast to the shared player.
 */
enum class MediaKind {
    NONE,
    VIDEO,
    AUDIO,
    IMAGE
}

/**
 * Standard UPnP AVTransport:1 transport states.
 * Enum names match the exact strings expected by DLNA controllers
 * (BubbleUPnP, VLC, Windows "Cast to device").
 */
enum class TransportState {
    NO_MEDIA_PRESENT,
    STOPPED,
    TRANSITIONING,
    PLAYING,
    PAUSED_PLAYBACK
}

/**
 * Metadata extracted from DLNA DIDL-Lite XML or AirPlay `/play` / `/photo` metadata.
 */
data class CastMetadata(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtUri: String = "",
    val upnpClass: String = "",
    val mimeType: String = "",
    val durationMs: Long = 0L,
    val rawDidlLite: String = "",
    val mediaKind: MediaKind = MediaKind.VIDEO
)

/**
 * Single immutable snapshot of the unified AirPlay + DLNA Receiver state.
 * Observed by Home, Settings, Player, and Mirroring screens as well as the
 * single Foreground Service notification.
 */
data class RendererState(
    // Master power switch & individual protocol toggles
    val isReceiverRunning: Boolean = false,
    val isAirPlayEnabled: Boolean = true,
    val isDlnaEnabled: Boolean = true,
    val airPlayRunning: Boolean = false,
    val dlnaRunning: Boolean = false,

    // Shared device identity (used by BOTH AirPlay and DLNA)
    val deviceName: String = "My Cast Receiver",
    val udn: String = "",
    val airPlayDeviceId: String = "",
    val ipAddress: String = "",
    val httpPort: Int = 8192,        // DLNA HTTP port (UPnP description / SOAP / GENA)
    val airPlayPort: Int = 7000,     // AirPlay HTTP port (completely separate from DLNA)
    val airPlayMirrorPort: Int = 7100,

    // Active playback & arbitration state
    val activeProtocol: ActiveProtocol = ActiveProtocol.NONE,
    val transportState: TransportState = TransportState.NO_MEDIA_PRESENT,
    val mediaUri: String = "",
    val nextMediaUri: String = "",
    val metadata: CastMetadata = CastMetadata(),
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 80, // 0..100 scale
    val isMuted: Boolean = false,
    val activeSubscribers: Int = 0,
    val errorMessage: String? = null,

    // Session counters that tell Compose Navigation when to auto-open Player or Mirroring screen
    val castSessionId: Long = 0L,
    val mirrorSessionId: Long = 0L,
    val mirrorWidth: Int = 1920,
    val mirrorHeight: Int = 1080
) {
    /** Friendly display title, falling back cleanly when metadata had no title. */
    val displayTitle: String
        get() = metadata.title.ifBlank {
            if (activeProtocol == ActiveProtocol.AIRPLAY_MIRROR) {
                "AirPlay Screen Mirroring"
            } else if (mediaUri.isBlank()) {
                ""
            } else {
                mediaUri.substringAfterLast('/').substringBefore('?').ifBlank { "Cast Media" }
            }
        }

    /** True whenever video, audio, or a photo is active on the ONE shared player. */
    val hasActiveMedia: Boolean
        get() = activeProtocol != ActiveProtocol.AIRPLAY_MIRROR &&
            mediaUri.isNotBlank() &&
            (transportState == TransportState.PLAYING ||
                transportState == TransportState.PAUSED_PLAYBACK ||
                transportState == TransportState.TRANSITIONING)

    /** True whenever AirPlay Screen Mirroring is active on its dedicated surface. */
    val isMirroringActive: Boolean
        get() = activeProtocol == ActiveProtocol.AIRPLAY_MIRROR

    /** Full HTTP URL to the DLNA UPnP Device Description XML. */
    val descriptionUrl: String
        get() = if (ipAddress.isNotBlank()) "http://$ipAddress:$httpPort/description.xml" else ""

    /** Full HTTP URL to the AirPlay server-info endpoint. */
    val airPlayServerInfoUrl: String
        get() = if (ipAddress.isNotBlank()) "http://$ipAddress:$airPlayPort/server-info" else ""
}
