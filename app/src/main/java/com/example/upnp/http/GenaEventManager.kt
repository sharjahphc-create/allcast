package com.example.upnp.http

import android.util.Log
import com.example.player.RendererState
import com.example.player.TransportState
import com.example.upnp.services.ConnectionManagerService
import com.example.upnp.soap.SoapParser
import com.example.upnp.soap.TimeFormatter
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages UPnP GENA (General Event Notification Architecture) subscriptions and pushes
 * `NOTIFY` XML events to subscribed controllers whenever transport state, volume, or mute changes.
 *
 * Uses a plain TCP [Socket] to deliver `NOTIFY` HTTP requests because Java's `HttpURLConnection`
 * does not allow the custom `NOTIFY` HTTP verb.
 */
class GenaEventManager(
    private val stateProvider: () -> RendererState,
    private val onSubscriberCountChanged: (Int) -> Unit
) {
    companion object {
        private const val TAG = "GenaEventManager"
        private const val DEFAULT_TIMEOUT_SECONDS = 1800
        private const val CONNECT_TIMEOUT_MS = 2500

        const val SERVICE_AV_TRANSPORT = "avtransport"
        const val SERVICE_RENDERING_CONTROL = "renderingcontrol"
        const val SERVICE_CONNECTION_MANAGER = "connectionmanager"
    }

    data class Subscription(
        val sid: String,
        val serviceKey: String,
        val callbackUrls: List<String>,
        @Volatile var expiresAtMs: Long,
        val seq: AtomicInteger = AtomicInteger(0)
    )

    data class SubscribeResult(
        val success: Boolean,
        val sid: String = "",
        val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
        val httpStatus: Int = 200
    )

    private val subscriptions = ConcurrentHashMap<String, Subscription>()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "gena-notifier").apply { isDaemon = true }
    }

    /**
     * Handles both new GENA `SUBSCRIBE` requests (containing `CALLBACK` + `NT`) and
     * subscription renewals (containing `SID`).
     */
    fun handleSubscribe(
        serviceKey: String,
        callbackHeader: String?,
        ntHeader: String?,
        sidHeader: String?,
        timeoutHeader: String?
    ): SubscribeResult {
        pruneExpired()
        val timeoutSec = parseTimeoutSeconds(timeoutHeader)

        // Renewal of an existing subscription
        if (!sidHeader.isNullOrBlank() && callbackHeader.isNullOrBlank()) {
            val existing = subscriptions[sidHeader.trim()]
                ?: return SubscribeResult(success = false, httpStatus = 412)
            existing.expiresAtMs = System.currentTimeMillis() + timeoutSec * 1000L
            return SubscribeResult(success = true, sid = existing.sid, timeoutSeconds = timeoutSec)
        }

        // New subscription requires NT: upnp:event and at least one <http://...> callback URL
        if (ntHeader != null && !ntHeader.equals("upnp:event", ignoreCase = true)) {
            return SubscribeResult(success = false, httpStatus = 412)
        }
        val callbacks = parseCallbackUrls(callbackHeader)
        if (callbacks.isEmpty()) {
            return SubscribeResult(success = false, httpStatus = 412)
        }

        val sid = "uuid:${UUID.randomUUID()}"
        val subscription = Subscription(
            sid = sid,
            serviceKey = serviceKey,
            callbackUrls = callbacks,
            expiresAtMs = System.currentTimeMillis() + timeoutSec * 1000L
        )
        subscriptions[sid] = subscription
        notifySubscriberCount()

        // UPnP spec requires sending an initial event (SEQ: 0) right after SUBSCRIBE succeeds
        executor.execute {
            try {
                // Short delay ensures the SUBSCRIBE 200 OK response arrives before the initial NOTIFY
                Thread.sleep(60L)
                val xmlBody = buildEventXmlForService(serviceKey, stateProvider())
                deliverNotify(subscription, xmlBody)
            } catch (_: Exception) {
            }
        }

        return SubscribeResult(success = true, sid = sid, timeoutSeconds = timeoutSec)
    }

    /** Handles GENA `UNSUBSCRIBE` for a given `SID`. */
    fun handleUnsubscribe(sidHeader: String?): Boolean {
        if (sidHeader.isNullOrBlank()) return false
        val removed = subscriptions.remove(sidHeader.trim()) != null
        notifySubscriberCount()
        return removed
    }

    /**
     * Pushes an AVTransport `LastChange` event to all subscribed controllers.
     * Called whenever transport state changes (PLAYING, PAUSED_PLAYBACK, STOPPED, etc.).
     */
    fun notifyAvTransportChanged(state: RendererState) {
        val xmlBody = buildAvTransportPropertySet(state)
        broadcastToService(SERVICE_AV_TRANSPORT, xmlBody)
    }

    /**
     * Pushes a RenderingControl `LastChange` event whenever volume or mute changes.
     */
    fun notifyRenderingControlChanged(state: RendererState) {
        val xmlBody = buildRenderingControlPropertySet(state)
        broadcastToService(SERVICE_RENDERING_CONTROL, xmlBody)
    }

    /** Clears all subscriptions and shuts down the background delivery thread. */
    fun shutdown() {
        subscriptions.clear()
        notifySubscriberCount()
        executor.shutdownNow()
    }

    private fun broadcastToService(serviceKey: String, propertySetXml: String) {
        pruneExpired()
        val targets = subscriptions.values.filter { it.serviceKey == serviceKey }
        if (targets.isEmpty()) return

        executor.execute {
            for (sub in targets) {
                deliverNotify(sub, propertySetXml)
            }
        }
    }

    private fun buildEventXmlForService(serviceKey: String, state: RendererState): String {
        return when (serviceKey) {
            SERVICE_AV_TRANSPORT -> buildAvTransportPropertySet(state)
            SERVICE_RENDERING_CONTROL -> buildRenderingControlPropertySet(state)
            else -> buildConnectionManagerPropertySet()
        }
    }

    private fun buildAvTransportPropertySet(state: RendererState): String {
        val actions = when (state.transportState) {
            TransportState.PLAYING -> "Stop,Pause,Seek"
            TransportState.PAUSED_PLAYBACK -> "Play,Stop,Seek"
            TransportState.STOPPED -> if (state.mediaUri.isNotBlank()) "Play,Stop" else ""
            TransportState.TRANSITIONING -> "Stop"
            TransportState.NO_MEDIA_PRESENT -> ""
        }
        val duration = TimeFormatter.formatUpnpTime(state.durationMs)
        val escapedUri = SoapParser.xmlEscape(state.mediaUri)
        val escapedMeta = SoapParser.xmlEscape(state.metadata.rawDidlLite)

        val innerEvent = """<Event xmlns="urn:schemas-upnp-org:metadata-1-0/AVT/">
<InstanceID val="0">
<TransportState val="${state.transportState.name}"/>
<TransportStatus val="OK"/>
<TransportPlaySpeed val="1"/>
<CurrentTransportActions val="$actions"/>
<AVTransportURI val="$escapedUri"/>
<CurrentTrackURI val="$escapedUri"/>
<CurrentTrackMetaData val="$escapedMeta"/>
<CurrentMediaDuration val="$duration"/>
<CurrentTrackDuration val="$duration"/>
</InstanceID>
</Event>"""

        return """<?xml version="1.0" encoding="utf-8"?>
<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">
  <e:property>
    <LastChange>${SoapParser.xmlEscape(innerEvent)}</LastChange>
  </e:property>
</e:propertyset>"""
    }

    private fun buildRenderingControlPropertySet(state: RendererState): String {
        val muteVal = if (state.isMuted) "1" else "0"
        val innerEvent = """<Event xmlns="urn:schemas-upnp-org:metadata-1-0/RCS/">
<InstanceID val="0">
<Volume channel="Master" val="${state.volume.coerceIn(0, 100)}"/>
<Mute channel="Master" val="$muteVal"/>
</InstanceID>
</Event>"""

        return """<?xml version="1.0" encoding="utf-8"?>
<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">
  <e:property>
    <LastChange>${SoapParser.xmlEscape(innerEvent)}</LastChange>
  </e:property>
</e:propertyset>"""
    }

    private fun buildConnectionManagerPropertySet(): String {
        val sinkEscaped = SoapParser.xmlEscape(ConnectionManagerService.SINK_PROTOCOL_INFO)
        return """<?xml version="1.0" encoding="utf-8"?>
<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">
  <e:property><SourceProtocolInfo></SourceProtocolInfo></e:property>
  <e:property><SinkProtocolInfo>$sinkEscaped</SinkProtocolInfo></e:property>
  <e:property><CurrentConnectionIDs>0</CurrentConnectionIDs></e:property>
</e:propertyset>"""
    }

    /**
     * Sends a single GENA `NOTIFY` HTTP request over a raw TCP socket to the subscriber's callback URL.
     */
    private fun deliverNotify(subscription: Subscription, xmlBody: String) {
        val seqNumber = subscription.seq.getAndIncrement()
        val bodyBytes = xmlBody.toByteArray(StandardCharsets.UTF_8)

        for (callbackUrl in subscription.callbackUrls) {
            try {
                val uri = URI(callbackUrl)
                val host = uri.host ?: continue
                val port = if (uri.port > 0) uri.port else 80
                val path = buildString {
                    append(if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath)
                    if (!uri.rawQuery.isNullOrEmpty()) {
                        append("?").append(uri.rawQuery)
                    }
                }

                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    socket.soTimeout = CONNECT_TIMEOUT_MS

                    val requestHeader = buildString {
                        append("NOTIFY $path HTTP/1.1\r\n")
                        append("HOST: $host:$port\r\n")
                        append("CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n")
                        append("CONTENT-LENGTH: ${bodyBytes.size}\r\n")
                        append("NT: upnp:event\r\n")
                        append("NTS: upnp:propchange\r\n")
                        append("SID: ${subscription.sid}\r\n")
                        append("SEQ: $seqNumber\r\n")
                        append("CONNECTION: close\r\n")
                        append("\r\n")
                    }

                    val out = socket.getOutputStream()
                    out.write(requestHeader.toByteArray(StandardCharsets.UTF_8))
                    out.write(bodyBytes)
                    out.flush()

                    // Read first line of response just to drain and close cleanly
                    socket.getInputStream().bufferedReader().readLine()
                }
                return // Successfully delivered to one callback URL
            } catch (e: Exception) {
                Log.w(TAG, "GENA NOTIFY failed for $callbackUrl (${subscription.sid}): ${e.message}")
            }
        }
    }

    private fun parseCallbackUrls(callbackHeader: String?): List<String> {
        if (callbackHeader.isNullOrBlank()) return emptyList()
        val regex = Regex("<(https?://[^>]+)>", RegexOption.IGNORE_CASE)
        return regex.findAll(callbackHeader).map { it.groupValues[1].trim() }.toList()
    }

    private fun parseTimeoutSeconds(timeoutHeader: String?): Int {
        if (timeoutHeader.isNullOrBlank()) return DEFAULT_TIMEOUT_SECONDS
        val match = Regex("Second-(\\d+)", RegexOption.IGNORE_CASE).find(timeoutHeader)
        return match?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(60, 7200)
            ?: DEFAULT_TIMEOUT_SECONDS
    }

    private fun pruneExpired() {
        val now = System.currentTimeMillis()
        var removedAny = false
        val iterator = subscriptions.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.expiresAtMs < now) {
                iterator.remove()
                removedAny = true
            }
        }
        if (removedAny) {
            notifySubscriberCount()
        }
    }

    private fun notifySubscriberCount() {
        // Count unique controller callback hosts rather than raw per-service subscriptions
        val uniqueHosts = subscriptions.values
            .mapNotNull { sub ->
                sub.callbackUrls.firstOrNull()?.let { url ->
                    try {
                        URI(url).host
                    } catch (_: Exception) {
                        null
                    }
                }
            }
            .toSet()
            .size
        onSubscriberCountChanged(uniqueHosts)
    }
}
