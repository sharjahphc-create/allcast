package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Airplay
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.player.ActiveProtocol
import com.example.player.MediaKind
import com.example.player.RendererState
import com.example.player.TransportState
import com.example.ui.components.LiveSignalBadge
import com.example.ui.components.TvActionButton
import com.example.ui.components.TvFocusableCard
import com.example.ui.theme.JetBrainsMonoFamily

/**
 * Unified Home screen for BOTH Android Tablets (touch) and Android TV (D-pad remote).
 *
 * Includes:
 * - One Master ON/OFF switch controlling the single foreground service
 * - Separate focusable toggles for "AirPlay" (port 7000/7100) and "DLNA" (port 8192)
 * - Shared friendly device name (used by both protocols)
 * - Local Wi-Fi/Ethernet IP address & ports
 * - Live status line clearly showing which protocol is currently active
 * - Settings button & quick Open Player / Open Mirroring / Stop actions
 */
@Composable
fun HomeScreen(
    state: RendererState,
    onToggleReceiver: (Boolean) -> Unit,
    onToggleAirPlay: (Boolean) -> Unit,
    onToggleDlna: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenMirroring: () -> Unit,
    onStopPlayback: () -> Unit,
    onRefreshIp: () -> Unit
) {
    val context = LocalContext.current
    val initialFocusRequester = remember { FocusRequester() }

    var hasNotificationPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted
    }

    LaunchedEffect(Unit) {
        onRefreshIp()
        try {
            initialFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    val handleMasterToggle: (Boolean) -> Unit = { turnOn ->
        if (turnOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        onToggleReceiver(turnOn)
    }

    val activeStatusLine = when {
        !state.isReceiverRunning -> stringResource(R.string.receiver_status_stopped)
        state.isMirroringActive -> stringResource(R.string.status_active_airplay_mirror)
        state.activeProtocol == ActiveProtocol.AIRPLAY && state.transportState == TransportState.PAUSED_PLAYBACK ->
            stringResource(R.string.status_active_airplay_paused, state.displayTitle)
        state.activeProtocol == ActiveProtocol.AIRPLAY && state.hasActiveMedia ->
            stringResource(R.string.status_active_airplay, state.displayTitle)
        state.activeProtocol == ActiveProtocol.DLNA && state.transportState == TransportState.PAUSED_PLAYBACK ->
            stringResource(R.string.status_active_dlna_paused, state.displayTitle)
        state.activeProtocol == ActiveProtocol.DLNA && state.hasActiveMedia ->
            stringResource(R.string.status_active_dlna, state.displayTitle)
        state.transportState == TransportState.TRANSITIONING && state.displayTitle.isNotBlank() ->
            stringResource(R.string.receiver_status_loading, state.displayTitle)
        else -> stringResource(R.string.receiver_status_waiting)
    }

    val badgeLabel = when {
        !state.isReceiverRunning -> "OFFLINE"
        state.activeProtocol == ActiveProtocol.AIRPLAY_MIRROR -> "AIRPLAY MIRRORING"
        state.activeProtocol == ActiveProtocol.AIRPLAY && state.hasActiveMedia -> "ACTIVE · AIRPLAY"
        state.activeProtocol == ActiveProtocol.DLNA && state.hasActiveMedia -> "ACTIVE · DLNA"
        state.airPlayRunning && state.dlnaRunning -> "READY · AIRPLAY + DLNA"
        state.airPlayRunning -> "READY · AIRPLAY ONLY"
        state.dlnaRunning -> "READY · DLNA ONLY"
        else -> "STANDBY · NO PROTOCOL"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.surface
                    )
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWideLayout = maxWidth >= 720.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = if (isWideLayout) 40.dp else 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier.widthIn(max = 1140.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    // Top Studio Header Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                            ) {
                                Box(
                                    modifier = Modifier.size(48.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (state.hasActiveMedia || state.isMirroringActive) {
                                            Icons.Filled.CastConnected
                                        } else {
                                            Icons.Filled.Cast
                                        },
                                        contentDescription = stringResource(R.string.app_name),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                            }
                            Column {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = stringResource(R.string.home_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        TvActionButton(
                            text = stringResource(R.string.action_settings),
                            icon = Icons.Filled.Settings,
                            onClick = onOpenSettings,
                            testTag = "settings_button"
                        )
                    }

                    // Optional Notification Permission Banner (Android 13+ only)
                    AnimatedVisibility(
                        visible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.NotificationsActive,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                    Text(
                                        text = stringResource(R.string.permission_notifications_rationale),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                TvActionButton(
                                    text = stringResource(R.string.action_allow_notifications),
                                    icon = Icons.Filled.NotificationsActive,
                                    onClick = {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    },
                                    emphasized = true,
                                    testTag = "allow_notifications_button"
                                )
                            }
                        }
                    }

                    // Adaptive Two-Column (TV / Landscape Tablet) vs Single-Column (Portrait Tablet)
                    if (isWideLayout) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(
                                modifier = Modifier.weight(1.1f),
                                verticalArrangement = Arrangement.spacedBy(18.dp)
                            ) {
                                AmbientHeroStatusCard(
                                    state = state,
                                    statusText = activeStatusLine,
                                    badgeLabel = badgeLabel
                                )
                                MasterPowerSwitchCard(
                                    isRunning = state.isReceiverRunning,
                                    onToggle = handleMasterToggle,
                                    focusRequester = initialFocusRequester
                                )
                                ProtocolTogglesRow(
                                    state = state,
                                    onToggleAirPlay = onToggleAirPlay,
                                    onToggleDlna = onToggleDlna
                                )
                            }

                            Column(
                                modifier = Modifier.weight(0.9f),
                                verticalArrangement = Arrangement.spacedBy(18.dp)
                            ) {
                                DeviceTelemetryCard(state = state)
                                ActiveSessionCard(
                                    state = state,
                                    onOpenPlayer = onOpenPlayer,
                                    onOpenMirroring = onOpenMirroring,
                                    onStopPlayback = onStopPlayback
                                )
                            }
                        }
                    } else {
                        AmbientHeroStatusCard(
                            state = state,
                            statusText = activeStatusLine,
                            badgeLabel = badgeLabel
                        )
                        MasterPowerSwitchCard(
                            isRunning = state.isReceiverRunning,
                            onToggle = handleMasterToggle,
                            focusRequester = initialFocusRequester
                        )
                        ProtocolTogglesRow(
                            state = state,
                            onToggleAirPlay = onToggleAirPlay,
                            onToggleDlna = onToggleDlna
                        )
                        ActiveSessionCard(
                            state = state,
                            onOpenPlayer = onOpenPlayer,
                            onOpenMirroring = onOpenMirroring,
                            onStopPlayback = onStopPlayback
                        )
                        DeviceTelemetryCard(state = state)
                    }
                }
            }
        }
    }
}

@Composable
private fun AmbientHeroStatusCard(
    state: RendererState,
    statusText: String,
    badgeLabel: String
) {
    val isLiveSession = state.hasActiveMedia || state.isMirroringActive
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hero_status_card"),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = when {
                state.activeProtocol == ActiveProtocol.AIRPLAY || state.activeProtocol == ActiveProtocol.AIRPLAY_MIRROR ->
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f)
                state.isReceiverRunning ->
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            }
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_receiver_ambient_1796568348412),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = if (state.isReceiverRunning) 0.55f else 0.22f,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xCC0B0F17),
                                Color(0x880B0F17),
                                Color(0xEE0B0F17)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiveSignalBadge(
                        label = badgeLabel,
                        isActive = state.isReceiverRunning && (state.airPlayRunning || state.dlnaRunning),
                        isPlaying = isLiveSession
                    )

                    if (state.dlnaRunning && state.activeSubscribers > 0) {
                        Text(
                            text = stringResource(R.string.label_subscribers_count, state.activeSubscribers),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = state.deviceName,
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("home_device_name")
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.titleMedium,
                        color = when {
                            state.activeProtocol == ActiveProtocol.AIRPLAY ||
                                state.activeProtocol == ActiveProtocol.AIRPLAY_MIRROR ->
                                MaterialTheme.colorScheme.secondary
                            state.activeProtocol == ActiveProtocol.DLNA && state.hasActiveMedia ->
                                MaterialTheme.colorScheme.primary
                            state.isReceiverRunning -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("home_status_text")
                    )
                    if (!state.errorMessage.isNullOrBlank()) {
                        Text(
                            text = state.errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MasterPowerSwitchCard(
    isRunning: Boolean,
    onToggle: (Boolean) -> Unit,
    focusRequester: FocusRequester
) {
    TvFocusableCard(
        onClick = { onToggle(!isRunning) },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester),
        containerColor = if (isRunning) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        focusedContainerColor = if (isRunning) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        testTag = "receiver_power_switch_card",
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(
                            if (isRunning) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.PowerSettingsNew,
                        contentDescription = null,
                        tint = if (isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.receiver_switch_label),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (isRunning) {
                            stringResource(R.string.receiver_master_on_subtitle)
                        } else {
                            stringResource(R.string.receiver_master_off_subtitle)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Switch(
                checked = isRunning,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.testTag("receiver_switch")
            )
        }
    }
}

@Composable
private fun ProtocolTogglesRow(
    state: RendererState,
    onToggleAirPlay: (Boolean) -> Unit,
    onToggleDlna: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ProtocolToggleCard(
            title = stringResource(R.string.toggle_airplay_title),
            subtitle = stringResource(R.string.toggle_airplay_subtitle),
            icon = Icons.Filled.Airplay,
            checked = state.isAirPlayEnabled,
            isLiveRunning = state.airPlayRunning,
            accentColor = MaterialTheme.colorScheme.secondary,
            onToggle = { onToggleAirPlay(!state.isAirPlayEnabled) },
            modifier = Modifier.weight(1f),
            testTag = "toggle_airplay_card"
        )
        ProtocolToggleCard(
            title = stringResource(R.string.toggle_dlna_title),
            subtitle = stringResource(R.string.toggle_dlna_subtitle),
            icon = Icons.Filled.Cast,
            checked = state.isDlnaEnabled,
            isLiveRunning = state.dlnaRunning,
            accentColor = MaterialTheme.colorScheme.primary,
            onToggle = { onToggleDlna(!state.isDlnaEnabled) },
            modifier = Modifier.weight(1f),
            testTag = "toggle_dlna_card"
        )
    }
}

@Composable
private fun ProtocolToggleCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    checked: Boolean,
    isLiveRunning: Boolean,
    accentColor: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String
) {
    TvFocusableCard(
        onClick = onToggle,
        modifier = modifier,
        containerColor = if (checked) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        testTag = testTag,
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (checked) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Switch(
                    checked = checked,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = accentColor,
                        uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                )
            }

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = when {
                    isLiveRunning -> "LISTENING"
                    checked -> "ENABLED"
                    else -> "DISABLED"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (isLiveRunning) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DeviceTelemetryCard(state: RendererState) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val activeProtocolLabel = when (state.activeProtocol) {
                ActiveProtocol.AIRPLAY -> "AirPlay (Media)"
                ActiveProtocol.AIRPLAY_MIRROR -> "AirPlay (Mirroring)"
                ActiveProtocol.DLNA -> "DLNA / UPnP"
                ActiveProtocol.NONE -> if (state.isReceiverRunning) {
                    stringResource(R.string.protocol_none_ready)
                } else {
                    stringResource(R.string.protocol_none_off)
                }
            }

            TelemetryRow(
                icon = Icons.Filled.Tv,
                label = stringResource(R.string.label_device_name),
                value = state.deviceName,
                useMono = false
            )
            TelemetryRow(
                icon = Icons.Filled.Wifi,
                label = stringResource(R.string.label_ip_address),
                value = state.ipAddress.ifBlank { stringResource(R.string.label_no_wifi) },
                useMono = true,
                valueTag = "home_ip_address"
            )
            TelemetryRow(
                icon = Icons.Filled.Router,
                label = stringResource(R.string.label_ports),
                value = "AirPlay :${state.airPlayPort} · DLNA :${state.httpPort}",
                useMono = true
            )
            TelemetryRow(
                icon = Icons.Filled.CastConnected,
                label = stringResource(R.string.protocol_active_label),
                value = activeProtocolLabel,
                useMono = false,
                valueTag = "home_active_protocol"
            )

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            ) {
                Text(
                    text = stringResource(R.string.home_hint_cast_from),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
    }
}

@Composable
private fun TelemetryRow(
    icon: ImageVector,
    label: String,
    value: String,
    useMono: Boolean,
    valueTag: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = if (useMono) {
                    MaterialTheme.typography.labelLarge.copy(fontFamily = JetBrainsMonoFamily)
                } else {
                    MaterialTheme.typography.titleMedium
                },
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (valueTag != null) Modifier.testTag(valueTag) else Modifier
            )
        }
    }
}

@Composable
private fun ActiveSessionCard(
    state: RendererState,
    onOpenPlayer: () -> Unit,
    onOpenMirroring: () -> Unit,
    onStopPlayback: () -> Unit
) {
    AnimatedVisibility(visible = state.hasActiveMedia || state.isMirroringActive) {
        val isAirPlay = state.activeProtocol == ActiveProtocol.AIRPLAY ||
            state.activeProtocol == ActiveProtocol.AIRPLAY_MIRROR
        val accent = if (isAirPlay) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = if (isAirPlay) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            },
            border = BorderStroke(1.dp, accent.copy(alpha = 0.65f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = when {
                            state.isMirroringActive -> Icons.AutoMirrored.Filled.ScreenShare
                            state.metadata.mediaKind == MediaKind.AUDIO -> Icons.Filled.GraphicEq
                            state.metadata.mediaKind == MediaKind.IMAGE -> Icons.Filled.Photo
                            else -> Icons.Filled.PlayArrow
                        },
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(28.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isAirPlay) "AIRPLAY SESSION" else "DLNA SESSION",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent
                        )
                        Text(
                            text = state.displayTitle,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TvActionButton(
                        text = if (state.isMirroringActive) {
                            stringResource(R.string.action_open_mirror)
                        } else {
                            stringResource(R.string.action_open_player)
                        },
                        icon = if (state.isMirroringActive) Icons.AutoMirrored.Filled.ScreenShare else Icons.Filled.PlayArrow,
                        onClick = if (state.isMirroringActive) onOpenMirroring else onOpenPlayer,
                        emphasized = true,
                        modifier = Modifier.weight(1f),
                        testTag = "open_player_button"
                    )
                    TvActionButton(
                        text = stringResource(R.string.action_stop_cast),
                        icon = Icons.Filled.Stop,
                        onClick = onStopPlayback,
                        destructive = true,
                        modifier = Modifier.weight(1f),
                        testTag = "stop_cast_button"
                    )
                }
            }
        }
    }
}
