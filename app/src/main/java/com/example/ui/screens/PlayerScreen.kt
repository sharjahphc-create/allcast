package com.example.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.SubcomposeAsyncImage
import com.example.R
import com.example.player.MediaKind
import com.example.player.RendererState
import com.example.player.TransportState
import com.example.service.DlnaServiceBridge
import com.example.ui.components.TvIconCircleButton
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.upnp.soap.TimeFormatter
import kotlinx.coroutines.delay

/**
 * Full-screen landscape Player screen supporting:
 * - Video playback via Media3 [PlayerView] (MP4, MKV, HLS, DASH, WebM, etc.)
 * - Audio playback with atmospheric Now Playing artwork stage
 * - Full-screen Photo (image) display via Coil
 * - Keep-screen-on & immersive system bars
 * - Tablet Touch: tap anywhere to show/hide simple overlay with play/pause/seek
 * - Android TV Remote: OK toggles play/pause, Left/Right seeks ±10s, Back exits cleanly
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    state: RendererState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onStopAndExit: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = context as? Activity

    val rootFocusRequester = remember { FocusRequester() }
    var overlayVisible by remember { mutableStateOf(true) }
    var lastInteractionAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableFloatStateOf(0f) }

    val exoPlayer = remember { DlnaServiceBridge.getExoPlayer() }
    val isPlaying = state.transportState == TransportState.PLAYING
    val isBuffering = state.transportState == TransportState.TRANSITIONING
    val isImage = state.metadata.mediaKind == MediaKind.IMAGE
    val isAudio = state.metadata.mediaKind == MediaKind.AUDIO

    // Back button behavior: stops video/photo playback cleanly and returns to Home;
    // for audio, lets the user return to Home while audio can continue in background.
    BackHandler {
        if (!isAudio) {
            onStopAndExit()
        } else {
            onNavigateBack()
        }
    }

    // Lock full-screen landscape, keep screen on, and hide system bars while PlayerScreen is open
    DisposableEffect(activity, view) {
        val window = activity?.window
        val previousOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view.keepScreenOn = true

        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }

        onDispose {
            view.keepScreenOn = false
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.requestedOrientation = previousOrientation
            if (window != null) {
                WindowCompat.getInsetsController(window, view)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Request focus on the player surface so TV D-pad keys are captured immediately
    LaunchedEffect(Unit) {
        try {
            rootFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    // Auto-hide the overlay after 4.5 seconds of inactivity during video or photo playback
    LaunchedEffect(overlayVisible, lastInteractionAt, isPlaying, isAudio, isScrubbing) {
        if (overlayVisible && isPlaying && !isAudio && !isScrubbing) {
            delay(4500L)
            overlayVisible = false
        }
    }

    val bumpOverlay = {
        overlayVisible = true
        lastInteractionAt = System.currentTimeMillis()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocusRequester)
            .focusable()
            .testTag("player_root")
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

                when (keyEvent.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_SPACE,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (!isImage) {
                            onTogglePlayPause()
                        }
                        bumpOverlay()
                        true
                    }

                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (!isImage) {
                            onSeekBy(-10_000L)
                            bumpOverlay()
                            true
                        } else {
                            false
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (!isImage) {
                            onSeekBy(10_000L)
                            bumpOverlay()
                            true
                        } else {
                            false
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        bumpOverlay()
                        false
                    }

                    KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        if (!isPlaying && !isImage) onTogglePlayPause()
                        bumpOverlay()
                        true
                    }

                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        if (isPlaying && !isImage) onTogglePlayPause()
                        bumpOverlay()
                        true
                    }

                    KeyEvent.KEYCODE_MEDIA_STOP -> {
                        onStopAndExit()
                        true
                    }

                    else -> false
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (overlayVisible) {
                    overlayVisible = false
                } else {
                    bumpOverlay()
                }
            }
    ) {
        // 1. Media Surface Layer (Video / Photo / Audio)
        when {
            isImage -> {
                PhotoStage(imageUri = state.mediaUri, title = state.displayTitle)
            }
            isAudio -> {
                AudioNowPlayingStage(state = state)
            }
            else -> {
                // Full-screen Media3 ExoPlayer surface (custom Compose overlay handles all controls)
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            keepScreenOn = true
                            player = exoPlayer
                        }
                    },
                    update = { playerView ->
                        if (playerView.player !== exoPlayer) {
                            playerView.player = exoPlayer
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("exo_player_view")
                )
            }
        }

        // Buffering spinner
        if (isBuffering && !isImage) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 4.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(56.dp)
            )
        }

        // Error message overlay if ExoPlayer reported an error
        if (!state.errorMessage.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
            ) {
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)
                )
            }
        }

        // 2. Interactive Controls HUD Overlay (Touch + D-pad)
        AnimatedVisibility(
            visible = overlayVisible || isAudio,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xCC000000),
                                Color.Transparent,
                                Color.Transparent,
                                Color(0xDD000000)
                            )
                        )
                    )
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 28.dp, vertical = 20.dp)
            ) {
                // Top Overlay Bar: Back button, Media Badge & Title, Volume Pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        TvIconCircleButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                            onClick = {
                                if (!isAudio) onStopAndExit() else onNavigateBack()
                            },
                            testTag = "player_back_button"
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val isAirPlay = state.activeProtocol == com.example.player.ActiveProtocol.AIRPLAY
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isAirPlay) {
                                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.28f)
                                    } else {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (isAirPlay) {
                                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f)
                                        } else {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                        }
                                    )
                                ) {
                                    Text(
                                        text = if (isAirPlay) {
                                            stringResource(R.string.badge_protocol_airplay)
                                        } else {
                                            stringResource(R.string.badge_protocol_dlna)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isAirPlay) {
                                            MaterialTheme.colorScheme.secondary
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color.White.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.3f))
                                ) {
                                    Text(
                                        text = when (state.metadata.mediaKind) {
                                            MediaKind.IMAGE -> stringResource(R.string.player_photo_badge)
                                            MediaKind.AUDIO -> stringResource(R.string.player_audio_badge)
                                            else -> stringResource(R.string.player_video_badge)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                Text(
                                    text = state.displayTitle.ifBlank { stringResource(R.string.player_untitled_media) },
                                    style = MaterialTheme.typography.titleLarge,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("player_title")
                                )
                            }

                            if (state.metadata.artist.isNotBlank()) {
                                Text(
                                    text = state.metadata.artist,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.75f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Volume / Mute status chip
                    Surface(
                        shape = CircleShape,
                        color = Color(0x99121824),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (state.isMuted) {
                                    Icons.AutoMirrored.Filled.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Filled.VolumeUp
                                },
                                contentDescription = null,
                                tint = if (state.isMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (state.isMuted) {
                                    stringResource(R.string.player_muted)
                                } else {
                                    stringResource(R.string.player_volume_percent, state.volume)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                        }
                    }
                }

                // Bottom Overlay Bar: Timeline Slider & Transport Controls
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!isImage) {
                        val durationMs = state.durationMs.coerceAtLeast(0L)
                        val displayedPosMs = if (isScrubbing) scrubPositionMs.toLong() else state.positionMs

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = TimeFormatter.formatUiTime(displayedPosMs),
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFamily),
                                color = Color.White
                            )

                            Slider(
                                value = if (durationMs > 0L) {
                                    displayedPosMs.coerceIn(0L, durationMs).toFloat()
                                } else {
                                    0f
                                },
                                onValueChange = { newValue ->
                                    isScrubbing = true
                                    scrubPositionMs = newValue
                                    lastInteractionAt = System.currentTimeMillis()
                                },
                                onValueChangeFinished = {
                                    onSeekTo(scrubPositionMs.toLong())
                                    isScrubbing = false
                                    lastInteractionAt = System.currentTimeMillis()
                                },
                                valueRange = 0f..(durationMs.coerceAtLeast(1L).toFloat()),
                                enabled = durationMs > 0L,
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("player_seek_slider")
                            )

                            Text(
                                text = TimeFormatter.formatUiTime(durationMs),
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFamily),
                                color = Color.White.copy(alpha = 0.8f)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.player_tv_hint),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.65f)
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            if (!isImage) {
                                TvIconCircleButton(
                                    icon = Icons.Filled.Replay10,
                                    contentDescription = stringResource(R.string.player_seek_back),
                                    onClick = {
                                        onSeekBy(-10_000L)
                                        bumpOverlay()
                                    },
                                    testTag = "player_seek_back_button"
                                )
                                TvIconCircleButton(
                                    icon = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = if (isPlaying) {
                                        stringResource(R.string.player_pause)
                                    } else {
                                        stringResource(R.string.player_play)
                                    },
                                    onClick = {
                                        onTogglePlayPause()
                                        bumpOverlay()
                                    },
                                    sizeDp = 64,
                                    highlighted = true,
                                    testTag = "player_play_pause_button"
                                )
                                TvIconCircleButton(
                                    icon = Icons.Filled.Forward10,
                                    contentDescription = stringResource(R.string.player_seek_forward),
                                    onClick = {
                                        onSeekBy(10_000L)
                                        bumpOverlay()
                                    },
                                    testTag = "player_seek_forward_button"
                                )
                            }

                            TvIconCircleButton(
                                icon = Icons.Filled.Stop,
                                contentDescription = stringResource(R.string.player_stop),
                                onClick = onStopAndExit,
                                testTag = "player_stop_button"
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoStage(imageUri: String, title: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        SubcomposeAsyncImage(
            model = imageUri,
            contentDescription = title.ifBlank { stringResource(R.string.player_untitled_media) },
            contentScale = ContentScale.Fit,
            loading = {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("player_photo_image")
        )
    }
}

@Composable
private fun AudioNowPlayingStage(state: RendererState) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_receiver_ambient_1796568348412),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.4f,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x990B0F17))
        )

        Row(
            modifier = Modifier
                .padding(horizontal = 48.dp, vertical = 80.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(36.dp)
        ) {
            Surface(
                modifier = Modifier.size(196.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                tonalElevation = 12.dp
            ) {
                if (state.metadata.albumArtUri.isNotBlank()) {
                    SubcomposeAsyncImage(
                        model = state.metadata.albumArtUri,
                        contentDescription = state.displayTitle,
                        contentScale = ContentScale.Crop,
                        error = { AudioArtworkPlaceholder() },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    AudioArtworkPlaceholder()
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Text(
                    text = state.displayTitle.ifBlank { stringResource(R.string.player_untitled_media) },
                    style = MaterialTheme.typography.displaySmall,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.metadata.artist.isNotBlank()) {
                    Text(
                        text = state.metadata.artist,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (state.metadata.album.isNotBlank()) {
                    Text(
                        text = state.metadata.album,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioArtworkPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.secondaryContainer
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Filled.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(72.dp)
        )
    }
}
