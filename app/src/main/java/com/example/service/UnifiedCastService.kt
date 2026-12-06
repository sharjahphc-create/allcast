package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.exoplayer.ExoPlayer
import com.example.MainActivity
import com.example.R
import com.example.airplay.AirPlayBackend
import com.example.airplay.AirPlaySessionListener
import com.example.airplay.BuiltInAirPlayEngine
import com.example.player.ActiveProtocol
import com.example.player.MediaPlaybackController
import com.example.player.RendererState
import com.example.player.TransportState
import com.example.upnp.http.DlnaHttpServer
import com.example.upnp.http.GenaEventManager
import com.example.upnp.services.AVTransportService
import com.example.upnp.services.ConnectionManagerService
import com.example.upnp.services.RenderingControlService
import com.example.upnp.ssdp.SsdpServer
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Single unified Foreground Service (`foregroundServiceType="mediaPlayback"`) running BOTH:
 * 1. AirPlay receiver ([AirPlayBackend]: mDNS `_airplay._tcp` + `_raop._tcp`, HTTP port 7000,
 *    Mirroring port 7100)
 * 2. DLNA/UPnP Media Renderer ([SsdpServer] on 239.255.255.250:1900, [DlnaHttpServer] on port 8192,
 *    SOAP services, and GENA eventing)
 *
 * Key conflict-resolution guarantees:
 * - ONE shared [MulticastLockManager] (no duplicate MulticastLocks!)
 * - ONE shared [MediaPlaybackController] / ExoPlayer for DLNA video/audio and AirPlay video/HLS
 * - Separate ports (AirPlay: 7000/7100, DLNA: 8192)
 * - Automatic session arbitration ("newest session wins"): starting AirPlay cleanly stops DLNA,
 *   and starting DLNA cleanly stops AirPlay video or mirroring.
 */
class UnifiedCastService : Service() {

    companion object {
        private const val TAG = "UnifiedCastService"
        private const val NOTIFICATION_CHANNEL_ID = "unified_cast_receiver_channel"
        private const val NOTIFICATION_ID = 1001
        private const val BASE_DLNA_HTTP_PORT = 8192
        private const val MAX_PORT_ATTEMPTS = 12

        const val ACTION_START = "com.example.action.START_RECEIVER"
        const val ACTION_STOP = "com.example.action.STOP_RECEIVER"
        const val EXTRA_OPEN_PLAYER = "extra_open_player"

        fun startService(context: Context) {
            val intent = Intent(context, UnifiedCastService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, UnifiedCastService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mirrorSessionCounter = AtomicLong(0L)

    private lateinit var preferences: ReceiverPreferences
    private lateinit var multicastLockManager: MulticastLockManager

    // ONE shared ExoPlayer controller for DLNA & AirPlay video/audio/photos
    private var playbackController: MediaPlaybackController? = null

    // DLNA components (from upnp/ package)
    private var genaEventManager: GenaEventManager? = null
    private var dlnaHttpServer: DlnaHttpServer? = null
    private var ssdpServer: SsdpServer? = null

    // AirPlay component (pluggable backend — swap with native UxPlay JNI if desired)
    private var airPlayBackend: AirPlayBackend? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var isMasterStarted = false

    private val airPlayListener = object : AirPlaySessionListener {
        override fun onPlayVideoUrl(url: String, startPositionFraction: Float, title: String) {
            playbackController?.startAirPlayMedia(url, startPositionFraction, title)
        }

        override fun onShowPhoto(localPhotoPath: String) {
            playbackController?.showAirPlayPhoto(localPhotoPath)
        }

        override fun onScrub(positionSeconds: Double) {
            if (DlnaServiceBridge.state.value.activeProtocol == ActiveProtocol.AIRPLAY) {
                playbackController?.seekTo((positionSeconds * 1000.0).toLong())
            }
        }

        override fun onRateChanged(rate: Float) {
            if (DlnaServiceBridge.state.value.activeProtocol == ActiveProtocol.AIRPLAY) {
                if (rate <= 0.01f) {
                    playbackController?.pause()
                } else {
                    playbackController?.play()
                }
            }
        }

        override fun onStopSession() {
            val current = DlnaServiceBridge.state.value.activeProtocol
            if (current == ActiveProtocol.AIRPLAY) {
                playbackController?.stop()
            } else if (current == ActiveProtocol.AIRPLAY_MIRROR) {
                airPlayBackend?.stopActiveSession()
                clearMirroringState()
            }
        }

        override fun onMirroringStarted(width: Int, height: Int) {
            // Arbitration: AirPlay Mirroring is newest -> cleanly stop any DLNA or ExoPlayer session
            arbitrateNewSession(ActiveProtocol.AIRPLAY_MIRROR)
            val newMirrorId = mirrorSessionCounter.incrementAndGet()
            DlnaServiceBridge.mutableState.update {
                it.copy(
                    activeProtocol = ActiveProtocol.AIRPLAY_MIRROR,
                    transportState = TransportState.PLAYING,
                    mirrorWidth = width,
                    mirrorHeight = height,
                    mirrorSessionId = newMirrorId,
                    errorMessage = null
                )
            }
            updateNotification(DlnaServiceBridge.state.value)
        }

        override fun onMirroringStopped() {
            if (DlnaServiceBridge.state.value.activeProtocol == ActiveProtocol.AIRPLAY_MIRROR) {
                clearMirroringState()
            }
        }

        override fun onVolumeChanged(volumePercent: Int) {
            playbackController?.setVolume(volumePercent)
        }

        override fun onAirPlayError(message: String) {
            DlnaServiceBridge.mutableState.update { it.copy(errorMessage = message) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = ReceiverPreferences(this)
        multicastLockManager = MulticastLockManager(this)
        createNotificationChannel()
        DlnaServiceBridge.attachService(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverythingAndSelf()
            return START_NOT_STICKY
        }

        if (!isMasterStarted) {
            startMasterReceiver()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cleanupAllComponents()
        DlnaServiceBridge.detachService(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    fun getExoPlayer(): ExoPlayer? = playbackController?.exoPlayer

    fun togglePlayPause() {
        playbackController?.togglePlayPause()
    }

    fun seekTo(positionMs: Long) {
        playbackController?.seekTo(positionMs)
    }

    fun seekBy(deltaMs: Long) {
        playbackController?.seekBy(deltaMs)
    }

    fun attachMirrorSurface(surface: Surface) {
        airPlayBackend?.attachMirrorSurface(surface)
    }

    fun detachMirrorSurface() {
        airPlayBackend?.detachMirrorSurface()
    }

    /** Stops whichever protocol (DLNA, AirPlay video/photo, or AirPlay Mirroring) is currently active. */
    fun stopActiveSession() {
        when (DlnaServiceBridge.state.value.activeProtocol) {
            ActiveProtocol.AIRPLAY_MIRROR -> {
                airPlayBackend?.stopActiveSession()
                clearMirroringState()
            }
            ActiveProtocol.AIRPLAY, ActiveProtocol.DLNA -> {
                playbackController?.stop()
            }
            ActiveProtocol.NONE -> Unit
        }
    }

    /** Turns AirPlay on or off independently while the master receiver is running. */
    fun setAirPlayEnabled(enabled: Boolean) {
        preferences.setAirPlayEnabled(enabled)
        DlnaServiceBridge.mutableState.update { it.copy(isAirPlayEnabled = enabled) }
        if (!isMasterStarted) return

        if (enabled) {
            startAirPlayProtocol()
        } else {
            stopAirPlayProtocol()
        }
        updateNotification(DlnaServiceBridge.state.value)
    }

    /** Turns DLNA on or off independently while the master receiver is running. */
    fun setDlnaEnabled(enabled: Boolean) {
        preferences.setDlnaEnabled(enabled)
        DlnaServiceBridge.mutableState.update { it.copy(isDlnaEnabled = enabled) }
        if (!isMasterStarted) return

        if (enabled) {
            startDlnaProtocol()
        } else {
            stopDlnaProtocol()
        }
        updateNotification(DlnaServiceBridge.state.value)
    }

    /** Updates the shared device name on BOTH AirPlay and DLNA immediately. */
    fun onFriendlyNameUpdated(newName: String) {
        DlnaServiceBridge.mutableState.update { it.copy(deviceName = newName) }
        ssdpServer?.reannounce()
        airPlayBackend?.updateDeviceName(newName)
        updateNotification(DlnaServiceBridge.state.value)
    }

    /**
     * Core session arbitration rule ("newest session wins"):
     * Whenever a new session starts on [incomingProtocol], cleanly tear down the older session
     * on the competing protocol so audio/video/surfaces never fight each other.
     */
    private fun arbitrateNewSession(incomingProtocol: ActiveProtocol) {
        val currentProtocol = DlnaServiceBridge.state.value.activeProtocol
        if (currentProtocol == ActiveProtocol.NONE || currentProtocol == incomingProtocol) return

        Log.i(TAG, "Session arbitration: stopping $currentProtocol because $incomingProtocol started")
        when (currentProtocol) {
            ActiveProtocol.AIRPLAY_MIRROR -> {
                airPlayBackend?.stopActiveSession()
            }
            ActiveProtocol.DLNA -> {
                // Stop ExoPlayer and push GENA STOPPED event so DLNA controllers know playback ended
                playbackController?.stopSharedPlayerForPreemption(notifyDlnaStopped = true)
            }
            ActiveProtocol.AIRPLAY -> {
                playbackController?.stopSharedPlayerForPreemption(notifyDlnaStopped = false)
            }
            ActiveProtocol.NONE -> Unit
        }
    }

    private fun startMasterReceiver() {
        isMasterStarted = true
        val udn = preferences.getOrCreateUdn()
        val airPlayId = preferences.getAirPlayDeviceId()
        val friendlyName = preferences.getFriendlyName()
        val airPlayEnabled = preferences.isAirPlayEnabled()
        val dlnaEnabled = preferences.isDlnaEnabled()
        val currentIp = NetworkUtils.getLocalIpAddress()

        DlnaServiceBridge.mutableState.update {
            it.copy(
                isReceiverRunning = true,
                isAirPlayEnabled = airPlayEnabled,
                isDlnaEnabled = dlnaEnabled,
                deviceName = friendlyName,
                udn = udn,
                airPlayDeviceId = airPlayId,
                ipAddress = currentIp,
                errorMessage = null
            )
        }

        // Promote to foreground immediately (mediaPlayback type)
        startForegroundWithType(buildNotification(DlnaServiceBridge.state.value))
        acquireWakeLock()

        // Acquire ONE shared WifiManager.MulticastLock for BOTH AirPlay mDNS and DLNA SSDP
        multicastLockManager.acquire()

        // Create ONE shared Media3 ExoPlayer controller
        playbackController = MediaPlaybackController(
            context = this,
            stateFlow = DlnaServiceBridge.mutableState,
            onArbitrateNewSession = { incoming -> arbitrateNewSession(incoming) },
            onAvTransportChanged = { newState -> genaEventManager?.notifyAvTransportChanged(newState) },
            onRenderingControlChanged = { newState -> genaEventManager?.notifyRenderingControlChanged(newState) },
            onCastStarted = { updateNotification(DlnaServiceBridge.state.value) }
        )

        if (dlnaEnabled) {
            startDlnaProtocol()
        }
        if (airPlayEnabled) {
            startAirPlayProtocol()
        }

        registerNetworkMonitor()

        serviceScope.launch {
            var lastKey = ""
            DlnaServiceBridge.state.collectLatest { state ->
                val key = "${state.deviceName}|${state.ipAddress}|${state.airPlayRunning}|" +
                    "${state.dlnaRunning}|${state.activeProtocol}|${state.transportState}|${state.displayTitle}"
                if (key != lastKey && isMasterStarted) {
                    lastKey = key
                    updateNotification(state)
                }
            }
        }

        Log.i(TAG, "UnifiedCastService started: '$friendlyName' IP=$currentIp (AirPlay=$airPlayEnabled, DLNA=$dlnaEnabled)")
    }

    private fun startDlnaProtocol() {
        if (dlnaHttpServer != null) return
        val controller = playbackController ?: return
        val udn = preferences.getOrCreateUdn()

        val gena = GenaEventManager(
            stateProvider = { DlnaServiceBridge.state.value },
            onSubscriberCountChanged = { count ->
                DlnaServiceBridge.mutableState.update { it.copy(activeSubscribers = count) }
            }
        )
        genaEventManager = gena

        val avTransport = AVTransportService(controller)
        val renderingControl = RenderingControlService(controller)
        val connectionManager = ConnectionManagerService()

        var boundPort: Int? = null
        for (offset in 0 until MAX_PORT_ATTEMPTS) {
            val port = BASE_DLNA_HTTP_PORT + offset
            try {
                val server = DlnaHttpServer(
                    port = port,
                    udn = udn,
                    friendlyNameProvider = { DlnaServiceBridge.state.value.deviceName },
                    avTransportService = avTransport,
                    renderingControlService = renderingControl,
                    connectionManagerService = connectionManager,
                    genaEventManager = gena
                )
                server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                dlnaHttpServer = server
                boundPort = port
                break
            } catch (e: Exception) {
                Log.w(TAG, "DLNA port $port busy, trying next: ${e.message}")
            }
        }

        if (boundPort == null) {
            DlnaServiceBridge.mutableState.update {
                it.copy(dlnaRunning = false, errorMessage = "Could not bind DLNA HTTP port ($BASE_DLNA_HTTP_PORT)")
            }
            return
        }

        // Note: manageMulticastLock = false because UnifiedCastService holds the single shared lock
        val ssdp = SsdpServer(
            context = this,
            udn = udn,
            locationUrlProvider = {
                val ip = DlnaServiceBridge.state.value.ipAddress.ifBlank { NetworkUtils.getLocalIpAddress() }
                if (ip.isBlank()) "" else "http://$ip:$boundPort/description.xml"
            },
            networkInterfaceProvider = { NetworkUtils.findActiveLanInterface()?.networkInterface },
            manageMulticastLock = false
        )
        ssdpServer = ssdp
        ssdp.start()

        DlnaServiceBridge.mutableState.update {
            it.copy(dlnaRunning = true, httpPort = boundPort)
        }
    }

    private fun stopDlnaProtocol() {
        if (DlnaServiceBridge.state.value.activeProtocol == ActiveProtocol.DLNA) {
            playbackController?.stop()
        }
        try {
            ssdpServer?.stop()
        } catch (_: Exception) {
        }
        ssdpServer = null

        try {
            dlnaHttpServer?.stop()
        } catch (_: Exception) {
        }
        dlnaHttpServer = null

        try {
            genaEventManager?.shutdown()
        } catch (_: Exception) {
        }
        genaEventManager = null

        DlnaServiceBridge.mutableState.update {
            it.copy(dlnaRunning = false, activeSubscribers = 0)
        }
    }

    private fun startAirPlayProtocol() {
        if (airPlayBackend?.isRunning == true) return
        val backend = airPlayBackend ?: BuiltInAirPlayEngine(
            context = this,
            stateProvider = { DlnaServiceBridge.state.value }
        ).also { airPlayBackend = it }

        val started = backend.start(
            friendlyName = DlnaServiceBridge.state.value.deviceName,
            deviceIdMac = preferences.getAirPlayDeviceId(),
            listener = airPlayListener
        )

        DlnaServiceBridge.mutableState.update {
            it.copy(
                airPlayRunning = started,
                airPlayPort = backend.httpPort,
                airPlayMirrorPort = backend.mirrorPort
            )
        }
    }

    private fun stopAirPlayProtocol() {
        val current = DlnaServiceBridge.state.value.activeProtocol
        if (current == ActiveProtocol.AIRPLAY) {
            playbackController?.stop()
        } else if (current == ActiveProtocol.AIRPLAY_MIRROR) {
            clearMirroringState()
        }
        try {
            airPlayBackend?.stop()
        } catch (_: Exception) {
        }
        DlnaServiceBridge.mutableState.update { it.copy(airPlayRunning = false) }
    }

    private fun clearMirroringState() {
        DlnaServiceBridge.mutableState.update {
            it.copy(
                activeProtocol = ActiveProtocol.NONE,
                transportState = TransportState.STOPPED
            )
        }
    }

    private fun stopEverythingAndSelf() {
        isMasterStarted = false
        cleanupAllComponents()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupAllComponents() {
        unregisterNetworkMonitor()
        stopAirPlayProtocol()
        stopDlnaProtocol()

        try {
            playbackController?.release()
        } catch (_: Exception) {
        }
        playbackController = null

        multicastLockManager.release()
        releaseWakeLock()

        DlnaServiceBridge.mutableState.update {
            it.copy(
                isReceiverRunning = false,
                airPlayRunning = false,
                dlnaRunning = false,
                activeProtocol = ActiveProtocol.NONE,
                transportState = TransportState.NO_MEDIA_PRESENT,
                mediaUri = "",
                nextMediaUri = "",
                positionMs = 0L,
                durationMs = 0L,
                activeSubscribers = 0
            )
        }
    }

    private fun registerNetworkMonitor() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshNetworkIp()
                override fun onLost(network: Network) = refreshNetworkIp()
            }
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register NetworkCallback: ${e.message}")
        }
    }

    private fun unregisterNetworkMonitor() {
        networkCallback?.let { callback ->
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
        networkCallback = null
    }

    private fun refreshNetworkIp() {
        val newIp = NetworkUtils.getLocalIpAddress()
        val oldIp = DlnaServiceBridge.state.value.ipAddress
        if (newIp != oldIp) {
            DlnaServiceBridge.mutableState.update { it.copy(ipAddress = newIp) }
            if (newIp.isNotBlank()) {
                ssdpServer?.reannounce()
                airPlayBackend?.updateDeviceName(DlnaServiceBridge.state.value.deviceName)
            }
        }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CastReceiver:UnifiedWakeLock")
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire PARTIAL_WAKE_LOCK: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(state: RendererState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun buildNotification(state: RendererState): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PLAYER, state.hasActiveMedia || state.isMirroringActive)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, UnifiedCastService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val ipDisplay = state.ipAddress.ifBlank { getString(R.string.label_no_wifi) }
        val activeReceivers = buildList {
            if (state.airPlayRunning) add("AirPlay")
            if (state.dlnaRunning) add("DLNA")
        }.joinToString(" & ").ifEmpty { "Standby" }

        val (title, text) = when {
            state.isMirroringActive -> {
                getString(R.string.status_active_airplay_mirror) to "${state.deviceName} · $ipDisplay"
            }
            state.transportState == TransportState.PLAYING && state.displayTitle.isNotBlank() -> {
                val proto = if (state.activeProtocol == ActiveProtocol.AIRPLAY) "AirPlay" else "DLNA"
                "$proto · ${state.displayTitle}" to "${state.deviceName} · $ipDisplay"
            }
            state.transportState == TransportState.PAUSED_PLAYBACK && state.displayTitle.isNotBlank() -> {
                "Paused · ${state.displayTitle}" to "${state.deviceName} · $ipDisplay"
            }
            else -> {
                getString(R.string.notification_title_waiting, state.deviceName) to
                    "$activeReceivers ready on $ipDisplay"
            }
        }

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.notification_action_stop),
                stopPendingIntent
            )
            .build()
    }
}
