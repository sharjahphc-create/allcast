package com.example.player

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.example.upnp.services.PlaybackGateway
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * ONE shared Media3 [ExoPlayer] controller used by BOTH:
 * - DLNA/UPnP (via [PlaybackGateway] -> video, audio, HLS, DASH, and photos)
 * - AirPlay (via [startAirPlayMedia] / [showAirPlayPhoto] -> video, HLS, and photos)
 *
 * Notice how there is only ONE ExoPlayer instance in the entire app — no duplicate players!
 * Whenever either protocol starts a new session, [onArbitrateNewSession] is called first so
 * the older protocol is stopped cleanly ("newest session wins").
 */
class MediaPlaybackController(
    context: Context,
    private val stateFlow: MutableStateFlow<RendererState>,
    private val onArbitrateNewSession: (ActiveProtocol) -> Unit,
    private val onAvTransportChanged: (RendererState) -> Unit,
    private val onRenderingControlChanged: (RendererState) -> Unit,
    private val onCastStarted: () -> Unit
) : PlaybackGateway {

    companion object {
        private const val TAG = "MediaPlaybackController"
        private const val POSITION_POLL_INTERVAL_MS = 500L
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sessionCounter = AtomicLong(0L)

    private var nextMetadata: CastMetadata? = null
    private var pendingStartFraction: Float = 0f
    private var lastReportedTransportState: TransportState = TransportState.NO_MEDIA_PRESENT
    private var isReleased = false

    val state: StateFlow<RendererState> = stateFlow.asStateFlow()

    @OptIn(UnstableApi::class)
    val exoPlayer: ExoPlayer = run {
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("CastReceiver/1.0 (Android; Media3 ExoPlayer)")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)

        val mediaSourceFactory = DefaultMediaSourceFactory(appContext)
            .setDataSourceFactory(httpDataSourceFactory)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    private val positionPoller = object : Runnable {
        override fun run() {
            if (isReleased) return
            val current = stateFlow.value
            if (current.metadata.mediaKind != MediaKind.IMAGE &&
                current.activeProtocol != ActiveProtocol.AIRPLAY_MIRROR &&
                (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING)
            ) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                    ?: current.metadata.durationMs
                stateFlow.update { it.copy(positionMs = pos, durationMs = dur) }
            }
            mainHandler.postDelayed(this, POSITION_POLL_INTERVAL_MS)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val current = stateFlow.value
            if (current.metadata.mediaKind == MediaKind.IMAGE ||
                current.activeProtocol == ActiveProtocol.AIRPLAY_MIRROR
            ) return

            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    updateTransportState(TransportState.TRANSITIONING, error = null)
                }
                Player.STATE_READY -> {
                    val dur = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                        ?: current.metadata.durationMs

                    // Apply AirPlay Start-Position fraction once the stream's duration is known
                    if (pendingStartFraction > 0.005f && dur > 0L) {
                        val targetMs = (dur * pendingStartFraction).toLong().coerceIn(0L, dur)
                        pendingStartFraction = 0f
                        exoPlayer.seekTo(targetMs)
                    } else {
                        pendingStartFraction = 0f
                    }

                    stateFlow.update { it.copy(durationMs = dur, errorMessage = null) }
                    val newState = if (exoPlayer.isPlaying) {
                        TransportState.PLAYING
                    } else {
                        TransportState.PAUSED_PLAYBACK
                    }
                    updateTransportState(newState, error = null)
                }
                Player.STATE_ENDED -> {
                    val queuedNextUri = stateFlow.value.nextMediaUri
                    if (queuedNextUri.isNotBlank() && stateFlow.value.activeProtocol == ActiveProtocol.DLNA) {
                        val queuedMeta = nextMetadata ?: CastMetadata(mediaKind = MediaKind.VIDEO)
                        stateFlow.update { it.copy(nextMediaUri = "") }
                        nextMetadata = null
                        setAvTransportUri(queuedNextUri, queuedMeta)
                        play()
                    } else {
                        stateFlow.update {
                            it.copy(positionMs = 0L, activeProtocol = ActiveProtocol.NONE)
                        }
                        updateTransportState(TransportState.STOPPED, error = null)
                    }
                }
                Player.STATE_IDLE -> {
                    if (stateFlow.value.mediaUri.isBlank()) {
                        updateTransportState(TransportState.NO_MEDIA_PRESENT, error = null)
                    }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val current = stateFlow.value
            if (current.metadata.mediaKind == MediaKind.IMAGE ||
                current.activeProtocol == ActiveProtocol.AIRPLAY_MIRROR
            ) return
            if (exoPlayer.playbackState == Player.STATE_READY) {
                val newState = if (isPlaying) {
                    TransportState.PLAYING
                } else {
                    TransportState.PAUSED_PLAYBACK
                }
                updateTransportState(newState, error = null)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val current = stateFlow.value
            if (current.metadata.mediaKind == MediaKind.VIDEO &&
                current.metadata.upnpClass.isBlank() &&
                current.metadata.mimeType.isBlank() &&
                tracks.groups.isNotEmpty()
            ) {
                val hasVideo = tracks.containsType(C.TRACK_TYPE_VIDEO)
                val hasAudio = tracks.containsType(C.TRACK_TYPE_AUDIO)
                if (!hasVideo && hasAudio) {
                    stateFlow.update {
                        it.copy(metadata = it.metadata.copy(mediaKind = MediaKind.AUDIO))
                    }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "ExoPlayer error: ${error.errorCodeName} - ${error.message}", error)
            updateTransportState(
                TransportState.STOPPED,
                error = error.localizedMessage ?: "Playback failed (${error.errorCodeName})"
            )
        }
    }

    init {
        runOnMain {
            exoPlayer.addListener(playerListener)
            stateFlow.update {
                it.copy(volume = readSystemVolumePercent(), isMuted = readSystemMute())
            }
            mainHandler.post(positionPoller)
        }
    }

    // -------------------------------------------------------------------------
    // Shared AirPlay video / HLS / photo entry points (reusing ONE ExoPlayer)
    // -------------------------------------------------------------------------

    /** Starts an AirPlay video/HLS stream on the shared ExoPlayer & PlayerScreen. */
    fun startAirPlayMedia(url: String, startPositionFraction: Float, title: String) {
        runOnMain {
            if (isReleased) return@runOnMain
            onArbitrateNewSession(ActiveProtocol.AIRPLAY)

            val newSessionId = sessionCounter.incrementAndGet()
            nextMetadata = null
            pendingStartFraction = startPositionFraction.coerceIn(0f, 0.99f)

            val meta = CastMetadata(
                title = title.ifBlank {
                    url.substringAfterLast('/').substringBefore('?').ifBlank { "AirPlay Video" }
                },
                mediaKind = MediaKind.VIDEO
            )

            stateFlow.update {
                it.copy(
                    activeProtocol = ActiveProtocol.AIRPLAY,
                    mediaUri = url,
                    nextMediaUri = "",
                    metadata = meta,
                    positionMs = 0L,
                    durationMs = 0L,
                    transportState = TransportState.TRANSITIONING,
                    errorMessage = null,
                    castSessionId = newSessionId
                )
            }

            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            exoPlayer.setMediaItem(MediaItem.fromUri(url))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
            exoPlayer.play()
            onCastStarted()
        }
    }

    /** Displays an AirPlay photo full screen on the shared PlayerScreen. */
    fun showAirPlayPhoto(localPhotoPath: String) {
        runOnMain {
            if (isReleased) return@runOnMain
            onArbitrateNewSession(ActiveProtocol.AIRPLAY)

            val newSessionId = sessionCounter.incrementAndGet()
            nextMetadata = null
            pendingStartFraction = 0f

            exoPlayer.stop()
            exoPlayer.clearMediaItems()

            val meta = CastMetadata(
                title = "AirPlay Photo",
                mediaKind = MediaKind.IMAGE
            )

            stateFlow.update {
                it.copy(
                    activeProtocol = ActiveProtocol.AIRPLAY,
                    mediaUri = localPhotoPath,
                    nextMediaUri = "",
                    metadata = meta,
                    positionMs = 0L,
                    durationMs = 0L,
                    transportState = TransportState.PLAYING,
                    errorMessage = null,
                    castSessionId = newSessionId
                )
            }
            onCastStarted()
        }
    }

    /** Stops ExoPlayer cleanly when another session (such as AirPlay Mirroring) takes over. */
    fun stopSharedPlayerForPreemption(notifyDlnaStopped: Boolean) {
        runOnMain {
            if (isReleased) return@runOnMain
            val wasDlna = stateFlow.value.activeProtocol == ActiveProtocol.DLNA
            pendingStartFraction = 0f
            nextMetadata = null
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            stateFlow.update {
                it.copy(
                    transportState = TransportState.STOPPED,
                    positionMs = 0L,
                    nextMediaUri = "",
                    errorMessage = null
                )
            }
            if (notifyDlnaStopped && wasDlna) {
                emitAvTransportState(TransportState.STOPPED)
            }
        }
    }

    // -------------------------------------------------------------------------
    // DLNA UPnP PlaybackGateway implementation
    // -------------------------------------------------------------------------

    override fun getCurrentState(): RendererState = stateFlow.value

    override fun setAvTransportUri(uri: String, metadata: CastMetadata) {
        runOnMain {
            if (isReleased) return@runOnMain
            Log.i(TAG, "DLNA SetAVTransportURI: kind=${metadata.mediaKind} title='${metadata.title}' uri=$uri")

            // Arbitration: DLNA is starting a new session -> cleanly stop any active AirPlay session
            onArbitrateNewSession(ActiveProtocol.DLNA)

            val newSessionId = sessionCounter.incrementAndGet()
            nextMetadata = null
            pendingStartFraction = 0f

            if (metadata.mediaKind == MediaKind.IMAGE) {
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                stateFlow.update {
                    it.copy(
                        activeProtocol = ActiveProtocol.DLNA,
                        mediaUri = uri,
                        nextMediaUri = "",
                        metadata = metadata,
                        positionMs = 0L,
                        durationMs = 0L,
                        transportState = TransportState.PLAYING,
                        errorMessage = null,
                        castSessionId = newSessionId
                    )
                }
                emitAvTransportState(TransportState.PLAYING)
                onCastStarted()
            } else {
                stateFlow.update {
                    it.copy(
                        activeProtocol = ActiveProtocol.DLNA,
                        mediaUri = uri,
                        nextMediaUri = "",
                        metadata = metadata,
                        positionMs = 0L,
                        durationMs = metadata.durationMs,
                        transportState = TransportState.STOPPED,
                        errorMessage = null,
                        castSessionId = newSessionId
                    )
                }
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                exoPlayer.setMediaItem(MediaItem.fromUri(uri))
                exoPlayer.prepare()
                emitAvTransportState(TransportState.STOPPED)
            }
        }
    }

    override fun setNextAvTransportUri(uri: String, metadata: CastMetadata) {
        runOnMain {
            nextMetadata = metadata
            stateFlow.update { it.copy(nextMediaUri = uri) }
        }
    }

    override fun play() {
        runOnMain {
            if (isReleased) return@runOnMain
            val current = stateFlow.value
            if (current.mediaUri.isBlank()) return@runOnMain

            if (current.metadata.mediaKind == MediaKind.IMAGE) {
                updateTransportState(TransportState.PLAYING, error = null)
                onCastStarted()
                return@runOnMain
            }

            if (exoPlayer.playbackState == Player.STATE_IDLE || exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.setMediaItem(MediaItem.fromUri(current.mediaUri))
                exoPlayer.prepare()
            }
            exoPlayer.playWhenReady = true
            exoPlayer.play()
            updateTransportState(TransportState.PLAYING, error = null)
            onCastStarted()
        }
    }

    override fun pause() {
        runOnMain {
            if (isReleased) return@runOnMain
            if (stateFlow.value.metadata.mediaKind == MediaKind.IMAGE) {
                updateTransportState(TransportState.PAUSED_PLAYBACK, error = null)
                return@runOnMain
            }
            exoPlayer.pause()
            updateTransportState(TransportState.PAUSED_PLAYBACK, error = null)
        }
    }

    /** Convenience toggle for TV OK button and Tablet play/pause overlay button. */
    fun togglePlayPause() {
        runOnMain {
            val current = stateFlow.value
            if (current.transportState == TransportState.PLAYING) {
                pause()
            } else {
                play()
            }
        }
    }

    override fun stop() {
        runOnMain {
            if (isReleased) return@runOnMain
            val wasDlna = stateFlow.value.activeProtocol == ActiveProtocol.DLNA
            pendingStartFraction = 0f
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            nextMetadata = null
            stateFlow.update {
                it.copy(
                    activeProtocol = ActiveProtocol.NONE,
                    transportState = TransportState.STOPPED,
                    positionMs = 0L,
                    nextMediaUri = "",
                    errorMessage = null
                )
            }
            if (wasDlna) {
                emitAvTransportState(TransportState.STOPPED)
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        runOnMain {
            if (isReleased) return@runOnMain
            if (stateFlow.value.metadata.mediaKind == MediaKind.IMAGE) return@runOnMain
            val duration = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                ?: stateFlow.value.durationMs
            val target = if (duration > 0L) {
                positionMs.coerceIn(0L, duration)
            } else {
                positionMs.coerceAtLeast(0L)
            }
            exoPlayer.seekTo(target)
            stateFlow.update { it.copy(positionMs = target) }
        }
    }

    fun seekBy(deltaMs: Long) {
        runOnMain {
            if (isReleased) return@runOnMain
            if (stateFlow.value.metadata.mediaKind == MediaKind.IMAGE) return@runOnMain
            val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
            seekTo(currentPos + deltaMs)
        }
    }

    override fun setVolume(volumePercent: Int) {
        runOnMain {
            val clamped = volumePercent.coerceIn(0, 100)
            try {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val targetIndex = ((clamped / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, 0)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to set system volume: ${e.message}")
            }
            if (!stateFlow.value.isMuted) {
                exoPlayer.volume = 1f
            }
            stateFlow.update { it.copy(volume = clamped) }
            onRenderingControlChanged(stateFlow.value)
        }
    }

    override fun getVolume(): Int {
        val systemPercent = readSystemVolumePercent()
        stateFlow.update { it.copy(volume = systemPercent) }
        return systemPercent
    }

    override fun setMute(muted: Boolean) {
        runOnMain {
            try {
                val direction = if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to adjust system mute: ${e.message}")
            }
            exoPlayer.volume = if (muted) 0f else 1f
            stateFlow.update { it.copy(isMuted = muted) }
            onRenderingControlChanged(stateFlow.value)
        }
    }

    override fun getMute(): Boolean = stateFlow.value.isMuted

    fun release() {
        runOnMain {
            if (isReleased) return@runOnMain
            isReleased = true
            mainHandler.removeCallbacks(positionPoller)
            exoPlayer.removeListener(playerListener)
            exoPlayer.release()
        }
    }

    private fun updateTransportState(newState: TransportState, error: String?) {
        stateFlow.update {
            it.copy(transportState = newState, errorMessage = error)
        }
        if (stateFlow.value.activeProtocol == ActiveProtocol.DLNA &&
            newState != lastReportedTransportState
        ) {
            emitAvTransportState(newState)
        }
    }

    private fun emitAvTransportState(newState: TransportState) {
        lastReportedTransportState = newState
        onAvTransportChanged(stateFlow.value)
    }

    private fun readSystemVolumePercent(): Int {
        return try {
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            ((current * 100f) / max).roundToInt().coerceIn(0, 100)
        } catch (_: Exception) {
            80
        }
    }

    private fun readSystemMute(): Boolean {
        return try {
            audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
        } catch (_: Exception) {
            false
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
