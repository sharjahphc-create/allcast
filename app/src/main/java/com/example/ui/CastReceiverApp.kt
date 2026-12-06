package com.example.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.MirroringScreen
import com.example.ui.screens.PlayerScreen
import com.example.ui.screens.SettingsScreen

const val ROUTE_HOME = "home"
const val ROUTE_SETTINGS = "settings"
const val ROUTE_PLAYER = "player"
const val ROUTE_MIRROR = "mirror"

/**
 * Root Compose navigation host for the unified AirPlay + DLNA Cast Receiver.
 *
 * - Auto-opens the ONE shared [PlayerScreen] whenever a new DLNA or AirPlay video/audio/photo
 *   cast begins.
 * - Auto-opens the dedicated [MirroringScreen] whenever an AirPlay Screen Mirroring session starts.
 * - Automatically switches screens if a newer protocol preempts the currently playing one!
 */
@Composable
fun CastReceiverApp(
    openPlayerRequestToken: Long = 0L,
    viewModel: MainViewModel = viewModel()
) {
    val navController = rememberNavController()
    val state by viewModel.rendererState.collectAsStateWithLifecycle()
    val currentEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentEntry?.destination?.route

    var lastAutoOpenedCastId by remember { mutableLongStateOf(0L) }
    var lastAutoOpenedMirrorId by remember { mutableLongStateOf(0L) }

    // Auto-open shared PlayerScreen when a new DLNA or AirPlay video/audio/photo cast starts
    LaunchedEffect(state.castSessionId, state.hasActiveMedia) {
        if (state.hasActiveMedia &&
            state.castSessionId > 0L &&
            state.castSessionId != lastAutoOpenedCastId
        ) {
            lastAutoOpenedCastId = state.castSessionId
            if (currentRoute != ROUTE_PLAYER) {
                navController.navigate(ROUTE_PLAYER) {
                    popUpTo(ROUTE_HOME) { inclusive = false }
                    launchSingleTop = true
                }
            }
        }
    }

    // Auto-open dedicated MirroringScreen when AirPlay Screen Mirroring starts
    LaunchedEffect(state.mirrorSessionId, state.isMirroringActive) {
        if (state.isMirroringActive &&
            state.mirrorSessionId > 0L &&
            state.mirrorSessionId != lastAutoOpenedMirrorId
        ) {
            lastAutoOpenedMirrorId = state.mirrorSessionId
            if (currentRoute != ROUTE_MIRROR) {
                navController.navigate(ROUTE_MIRROR) {
                    popUpTo(ROUTE_HOME) { inclusive = false }
                    launchSingleTop = true
                }
            }
        }
    }

    // Return to Home cleanly if AirPlay mirroring ends from the sender side
    LaunchedEffect(state.isMirroringActive, currentRoute) {
        if (currentRoute == ROUTE_MIRROR && !state.isMirroringActive) {
            navController.popBackStack(ROUTE_HOME, inclusive = false)
        }
    }

    // Handle notification tap requests
    LaunchedEffect(openPlayerRequestToken) {
        if (openPlayerRequestToken > 0L) {
            when {
                state.isMirroringActive && currentRoute != ROUTE_MIRROR -> {
                    navController.navigate(ROUTE_MIRROR) { launchSingleTop = true }
                }
                state.hasActiveMedia && currentRoute != ROUTE_PLAYER -> {
                    navController.navigate(ROUTE_PLAYER) { launchSingleTop = true }
                }
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = ROUTE_HOME
    ) {
        composable(ROUTE_HOME) {
            HomeScreen(
                state = state,
                onToggleReceiver = viewModel::setReceiverEnabled,
                onToggleAirPlay = viewModel::setAirPlayEnabled,
                onToggleDlna = viewModel::setDlnaEnabled,
                onOpenSettings = {
                    navController.navigate(ROUTE_SETTINGS) { launchSingleTop = true }
                },
                onOpenPlayer = {
                    navController.navigate(ROUTE_PLAYER) { launchSingleTop = true }
                },
                onOpenMirroring = {
                    navController.navigate(ROUTE_MIRROR) { launchSingleTop = true }
                },
                onStopPlayback = viewModel::stopPlayback,
                onRefreshIp = viewModel::refreshLocalIp
            )
        }

        composable(ROUTE_SETTINGS) {
            SettingsScreen(
                state = state,
                onSaveDeviceName = viewModel::saveDeviceName,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_PLAYER) {
            PlayerScreen(
                state = state,
                onTogglePlayPause = viewModel::togglePlayPause,
                onSeekTo = viewModel::seekTo,
                onSeekBy = viewModel::seekBy,
                onStopAndExit = {
                    viewModel.stopPlayback()
                    navController.popBackStack()
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_MIRROR) {
            MirroringScreen(
                state = state,
                onStopAndExit = {
                    viewModel.stopPlayback()
                    navController.popBackStack(ROUTE_HOME, inclusive = false)
                }
            )
        }
    }
}
