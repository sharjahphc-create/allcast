package com.example.upnp.ssdp

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Plain Java socket implementation of SSDP (Simple Service Discovery Protocol) on
 * multicast group 239.255.255.250:1900.
 *
 * Responsibilities:
 * 1. Acquire a [WifiManager.MulticastLock] while active so Android delivers multicast UDP packets.
 * 2. Join 239.255.255.250:1900 and listen for M-SEARCH discovery requests from casting apps.
 * 3. Send unicast HTTP/1.1 200 OK responses pointing controllers to `http://<ip>:<port>/description.xml`.
 * 4. Broadcast `NOTIFY ssdp:alive` on start (and periodically) and `NOTIFY ssdp:byebye` on stop.
 */
class SsdpServer(
    private val context: Context,
    private val udn: String,
    private val locationUrlProvider: () -> String,
    private val networkInterfaceProvider: () -> NetworkInterface?,
    private val manageMulticastLock: Boolean = true
) {
    companion object {
        private const val TAG = "SsdpServer"
        private const val ALIVE_REFRESH_INTERVAL_SECONDS = 60L
    }

    private val running = AtomicBoolean(false)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var multicastSocket: MulticastSocket? = null
    private var unicastSocket: DatagramSocket? = null
    private var listenerThread: Thread? = null
    private var scheduler: ScheduledExecutorService? = null

    private val bootId = (System.currentTimeMillis() / 1000L).toInt()
    private val configId = 1

    /** Starts listening on 239.255.255.250:1900 and broadcasts `ssdp:alive`. */
    fun start() {
        if (!running.compareAndSet(false, true)) return

        try {
            acquireMulticastLock()

            val groupAddress = InetAddress.getByName(SsdpConstants.MULTICAST_ADDRESS)
            val netIf = networkInterfaceProvider()

            // Bind MulticastSocket with reuseAddress so other apps/services on the device can coexist
            val mSocket = MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(SsdpConstants.MULTICAST_PORT))
                timeToLive = 4
                if (netIf != null) {
                    try {
                        networkInterface = netIf
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not bind outgoing networkInterface: ${e.message}")
                    }
                }
            }

            if (netIf != null) {
                try {
                    mSocket.joinGroup(InetSocketAddress(groupAddress, SsdpConstants.MULTICAST_PORT), netIf)
                } catch (e: Exception) {
                    Log.w(TAG, "joinGroup with interface failed, trying default join: ${e.message}")
                    @Suppress("DEPRECATION")
                    mSocket.joinGroup(groupAddress)
                }
            } else {
                @Suppress("DEPRECATION")
                mSocket.joinGroup(groupAddress)
            }
            multicastSocket = mSocket

            // Separate socket on an ephemeral port for sending NOTIFY and M-SEARCH replies
            unicastSocket = DatagramSocket().apply {
                reuseAddress = true
            }

            scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "ssdp-scheduler").apply { isDaemon = true }
            }

            // Start the background UDP receive loop
            listenerThread = Thread({ listenLoop(mSocket) }, "ssdp-listener").apply {
                isDaemon = true
                start()
            }

            // Send ssdp:alive twice right away (UDP packets can be dropped on Wi-Fi)
            scheduler?.execute {
                sendNotifyAll("ssdp:alive")
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                }
                if (running.get()) {
                    sendNotifyAll("ssdp:alive")
                }
            }

            // Periodically refresh ssdp:alive so newly opened casting apps discover us rapidly
            scheduler?.scheduleWithFixedDelay(
                { if (running.get()) sendNotifyAll("ssdp:alive") },
                ALIVE_REFRESH_INTERVAL_SECONDS,
                ALIVE_REFRESH_INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )

            Log.i(TAG, "SSDP server started. Location=${locationUrlProvider()}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SSDP server", e)
            stop()
        }
    }

    /**
     * Broadcasts `ssdp:byebye` followed by `ssdp:alive`.
     * Call this whenever the user changes the friendly device name so casting apps refresh XML.
     */
    fun reannounce() {
        if (!running.get()) return
        scheduler?.execute {
            sendNotifyAll("ssdp:byebye")
            try {
                Thread.sleep(250L)
            } catch (_: InterruptedException) {
            }
            if (running.get()) {
                sendNotifyAll("ssdp:alive")
            }
        }
    }

    /** Broadcasts `ssdp:byebye`, closes sockets, and releases the Wi-Fi multicast lock. */
    fun stop() {
        if (!running.compareAndSet(true, false)) {
            releaseMulticastLock()
            return
        }

        // Send ssdp:byebye on a short worker thread so stop() never runs network I/O on main thread
        val socketForByeBye = unicastSocket
        val byeThread = Thread({
            if (socketForByeBye != null && !socketForByeBye.isClosed) {
                sendNotifyAll("ssdp:byebye", socketForByeBye)
            }
        }, "ssdp-byebye")
        byeThread.start()
        try {
            byeThread.join(400L)
        } catch (_: InterruptedException) {
        }

        scheduler?.shutdownNow()
        scheduler = null

        try {
            val groupAddress = InetAddress.getByName(SsdpConstants.MULTICAST_ADDRESS)
            val netIf = networkInterfaceProvider()
            multicastSocket?.let { mSocket ->
                try {
                    if (netIf != null) {
                        mSocket.leaveGroup(
                            InetSocketAddress(groupAddress, SsdpConstants.MULTICAST_PORT),
                            netIf
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        mSocket.leaveGroup(groupAddress)
                    }
                } catch (_: Exception) {
                }
                mSocket.close()
            }
        } catch (_: Exception) {
        }
        multicastSocket = null

        try {
            unicastSocket?.close()
        } catch (_: Exception) {
        }
        unicastSocket = null

        listenerThread?.interrupt()
        listenerThread = null

        releaseMulticastLock()
        Log.i(TAG, "SSDP server stopped.")
    }

    private fun listenLoop(socket: MulticastSocket) {
        val buffer = ByteArray(4096)
        while (running.get() && !socket.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val message = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
                handleIncomingPacket(message, packet.address, packet.port)
            } catch (e: SocketException) {
                if (running.get()) {
                    Log.w(TAG, "SSDP socket closed unexpectedly: ${e.message}")
                }
                break
            } catch (e: Exception) {
                if (running.get()) {
                    Log.w(TAG, "Error receiving SSDP packet: ${e.message}")
                }
            }
        }
    }

    private fun handleIncomingPacket(rawMessage: String, senderAddress: InetAddress, senderPort: Int) {
        val lines = rawMessage.split("\r\n", "\n")
        if (lines.isEmpty()) return

        val requestLine = lines[0].trim()
        if (!requestLine.startsWith("M-SEARCH", ignoreCase = true)) return

        // Parse HTTP-style headers into a case-insensitive map
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colonIndex = line.indexOf(':')
            if (colonIndex > 0) {
                val name = line.substring(0, colonIndex).trim().lowercase()
                val value = line.substring(colonIndex + 1).trim()
                headers[name] = value
            }
        }

        // UPnP requires MAN header to be "ssdp:discover"
        val man = headers["man"]?.trim('"') ?: ""
        if (!man.equals("ssdp:discover", ignoreCase = true)) return

        val st = headers["st"] ?: return
        val mxSeconds = headers["mx"]?.toIntOrNull()?.coerceIn(1, 5) ?: 1

        val matchedTargets = matchSearchTarget(st)
        if (matchedTargets.isEmpty()) return

        // UPnP recommends replying after a random delay between 0 and MX seconds to avoid network storms
        val delayMs = Random.nextLong(20L, (mxSeconds * 500L).coerceAtLeast(100L))
        scheduler?.schedule({
            if (!running.get()) return@schedule
            for (target in matchedTargets) {
                sendMSearchResponse(target, senderAddress, senderPort)
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun matchSearchTarget(searchTarget: String): List<String> {
        val allTargets = SsdpConstants.allNotificationTargets(udn)
        return when {
            searchTarget.equals("ssdp:all", ignoreCase = true) -> allTargets
            allTargets.any { it.equals(searchTarget, ignoreCase = true) } -> {
                listOf(allTargets.first { it.equals(searchTarget, ignoreCase = true) })
            }
            else -> emptyList()
        }
    }

    private fun sendMSearchResponse(target: String, address: InetAddress, port: Int) {
        val location = locationUrlProvider()
        if (location.isBlank()) return

        val usn = SsdpConstants.buildUsn(udn, target)
        val response = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("CACHE-CONTROL: max-age=${SsdpConstants.CACHE_MAX_AGE_SECONDS}\r\n")
            append("DATE: ${SsdpConstants.currentHttpDate()}\r\n")
            append("EXT:\r\n")
            append("LOCATION: $location\r\n")
            append("SERVER: ${SsdpConstants.SERVER_HEADER}\r\n")
            append("ST: $target\r\n")
            append("USN: $usn\r\n")
            append("BOOTID.UPNP.ORG: $bootId\r\n")
            append("CONFIGID.UPNP.ORG: $configId\r\n")
            append("\r\n")
        }

        sendUdpPacket(response, address, port, unicastSocket)
    }

    private fun sendNotifyAll(nts: String, overrideSocket: DatagramSocket? = null) {
        val location = locationUrlProvider()
        if (nts == "ssdp:alive" && location.isBlank()) return

        val groupAddress = try {
            InetAddress.getByName(SsdpConstants.MULTICAST_ADDRESS)
        } catch (_: Exception) {
            return
        }

        val socket = overrideSocket ?: unicastSocket ?: return
        for (nt in SsdpConstants.allNotificationTargets(udn)) {
            val usn = SsdpConstants.buildUsn(udn, nt)
            val message = buildString {
                append("NOTIFY * HTTP/1.1\r\n")
                append("HOST: ${SsdpConstants.MULTICAST_ADDRESS}:${SsdpConstants.MULTICAST_PORT}\r\n")
                if (nts == "ssdp:alive") {
                    append("CACHE-CONTROL: max-age=${SsdpConstants.CACHE_MAX_AGE_SECONDS}\r\n")
                    append("LOCATION: $location\r\n")
                }
                append("NT: $nt\r\n")
                append("NTS: $nts\r\n")
                if (nts == "ssdp:alive") {
                    append("SERVER: ${SsdpConstants.SERVER_HEADER}\r\n")
                }
                append("USN: $usn\r\n")
                append("BOOTID.UPNP.ORG: $bootId\r\n")
                append("CONFIGID.UPNP.ORG: $configId\r\n")
                append("\r\n")
            }
            sendUdpPacket(message, groupAddress, SsdpConstants.MULTICAST_PORT, socket)
        }
    }

    private fun sendUdpPacket(
        payload: String,
        address: InetAddress,
        port: Int,
        socket: DatagramSocket?
    ) {
        if (socket == null || socket.isClosed) return
        try {
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            val packet = DatagramPacket(bytes, bytes.size, address, port)
            socket.send(packet)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send SSDP packet to $address:$port: ${e.message}")
        }
    }

    private fun acquireMulticastLock() {
        if (!manageMulticastLock) return
        try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifiManager != null && multicastLock == null) {
                multicastLock = wifiManager.createMulticastLock("CastReceiverSsdpLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire WifiManager.MulticastLock: ${e.message}")
        }
    }

    private fun releaseMulticastLock() {
        if (!manageMulticastLock) return
        try {
            multicastLock?.let { lock ->
                if (lock.isHeld) {
                    lock.release()
                }
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }
}
