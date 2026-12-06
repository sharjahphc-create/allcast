package com.example

import com.example.player.CastMetadata
import com.example.player.MediaKind
import com.example.player.RendererState
import com.example.player.TransportState
import com.example.upnp.http.GenaCompatibleInputStream
import com.example.upnp.http.UpnpXmlTemplates
import com.example.upnp.services.AVTransportService
import com.example.upnp.services.ConnectionManagerService
import com.example.upnp.services.PlaybackGateway
import com.example.upnp.services.RenderingControlService
import com.example.upnp.soap.DidlLiteParser
import com.example.upnp.soap.SoapParser
import com.example.upnp.soap.TimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

/**
 * Verifies core DLNA/UPnP protocol building blocks (SOAP parsing, DIDL-Lite metadata,
 * UPnP time formatting, GENA HTTP verb adapter, and SOAP service responses).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DlnaProtocolTest {

    @Test
    fun `time formatter converts millis and UPnP HH_MM_SS cleanly`() {
        assertEquals("00:01:35", TimeFormatter.formatUpnpTime(95_000L))
        assertEquals("01:02:03", TimeFormatter.formatUpnpTime(3_723_000L))
        assertEquals(95_000L, TimeFormatter.parseUpnpTimeToMillis("00:01:35"))
        assertEquals(3_723_500L, TimeFormatter.parseUpnpTimeToMillis("1:02:03.5"))
    }

    @Test
    fun `didl lite parser extracts title artist and media kind`() {
        val didlPhoto = """
            <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
                       xmlns:dc="http://purl.org/dc/elements/1.1/"
                       xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
              <item id="1" parentID="0" restricted="1">
                <dc:title>Sunset at Beach</dc:title>
                <upnp:class>object.item.imageItem.photo</upnp:class>
                <res protocolInfo="http-get:*:image/jpeg:*">http://192.168.1.50/photo.jpg</res>
              </item>
            </DIDL-Lite>
        """.trimIndent()

        val parsed = DidlLiteParser.parse(didlPhoto, "http://192.168.1.50/photo.jpg")
        assertEquals("Sunset at Beach", parsed.title)
        assertEquals(MediaKind.IMAGE, parsed.mediaKind)
        assertEquals("image/jpeg", parsed.mimeType)
    }

    @Test
    fun `gena compatible input stream rewrites SUBSCRIBE and passes GET through`() {
        val subRequest = "SUBSCRIBE /event/avtransport HTTP/1.1\r\nHOST: 192.168.1.2:8192\r\n\r\n"
        val rewritten = GenaCompatibleInputStream(
            ByteArrayInputStream(subRequest.toByteArray(StandardCharsets.ISO_8859_1))
        ).readBytes().toString(StandardCharsets.ISO_8859_1)

        assertTrue(rewritten.startsWith("PROPFIND /event/avtransport HTTP/1.1\r\n"))
        assertTrue(rewritten.contains("X-Gena-Method: SUBSCRIBE\r\n"))

        val getRequest = "GET /description.xml HTTP/1.1\r\nHOST: 192.168.1.2:8192\r\n\r\n"
        val passthrough = GenaCompatibleInputStream(
            ByteArrayInputStream(getRequest.toByteArray(StandardCharsets.ISO_8859_1))
        ).readBytes().toString(StandardCharsets.ISO_8859_1)

        assertEquals(getRequest, passthrough)
    }

    @Test
    fun `soap parser and services handle SetAVTransportURI Play Volume and ProtocolInfo`() {
        var fakeState = RendererState(volume = 65, isMuted = false)
        val gateway = object : PlaybackGateway {
            override fun getCurrentState(): RendererState = fakeState
            override fun setAvTransportUri(uri: String, metadata: CastMetadata) {
                fakeState = fakeState.copy(mediaUri = uri, metadata = metadata, transportState = TransportState.STOPPED)
            }
            override fun setNextAvTransportUri(uri: String, metadata: CastMetadata) {
                fakeState = fakeState.copy(nextMediaUri = uri)
            }
            override fun play() {
                fakeState = fakeState.copy(transportState = TransportState.PLAYING)
            }
            override fun pause() {
                fakeState = fakeState.copy(transportState = TransportState.PAUSED_PLAYBACK)
            }
            override fun stop() {
                fakeState = fakeState.copy(transportState = TransportState.STOPPED)
            }
            override fun seekTo(positionMs: Long) {
                fakeState = fakeState.copy(positionMs = positionMs)
            }
            override fun setVolume(volumePercent: Int) {
                fakeState = fakeState.copy(volume = volumePercent)
            }
            override fun getVolume(): Int = fakeState.volume
            override fun setMute(muted: Boolean) {
                fakeState = fakeState.copy(isMuted = muted)
            }
            override fun getMute(): Boolean = fakeState.isMuted
        }

        val avService = AVTransportService(gateway)
        val rcService = RenderingControlService(gateway)
        val cmService = ConnectionManagerService()

        val setUriBody = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                  <InstanceID>0</InstanceID>
                  <CurrentURI>http://192.168.1.10/movie.mp4</CurrentURI>
                  <CurrentURIMetaData></CurrentURIMetaData>
                </u:SetAVTransportURI>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val req = SoapParser.parseRequest(
            "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"",
            setUriBody
        )
        val (okSet, _) = avService.handleAction(req)
        assertTrue(okSet)
        assertEquals("http://192.168.1.10/movie.mp4", fakeState.mediaUri)

        val (okPlay, _) = avService.handleAction(
            SoapParser.parseRequest("\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", "")
        )
        assertTrue(okPlay)
        assertEquals(TransportState.PLAYING, fakeState.transportState)

        val (okVol, volXml) = rcService.handleAction(
            SoapParser.parseRequest("\"urn:schemas-upnp-org:service:RenderingControl:1#GetVolume\"", "")
        )
        assertTrue(okVol)
        assertTrue(volXml.contains("<CurrentVolume>65</CurrentVolume>"))

        val (okProto, protoXml) = cmService.handleAction(
            SoapParser.parseRequest("\"urn:schemas-upnp-org:service:ConnectionManager:1#GetProtocolInfo\"", "")
        )
        assertTrue(okProto)
        assertTrue(protoXml.contains("video/mp4"))
        assertTrue(protoXml.contains("image/jpeg"))

        val descXml = UpnpXmlTemplates.buildDeviceDescriptionXml("Living Room TV", "uuid:test-1234")
        assertTrue(descXml.contains("<friendlyName>Living Room TV</friendlyName>"))
        assertTrue(descXml.contains("<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"))
    }

    @Test
    fun `airplay play payload parser supports both plain-text and xml plist`() {
        val plainBody = """
            Content-Location: http://192.168.1.20/stream/master.m3u8
            Start-Position: 0.25
        """.trimIndent()
        val parsedPlain = com.example.airplay.AirPlayHttpServer.parsePlayPayload(plainBody)
        assertEquals("http://192.168.1.20/stream/master.m3u8", parsedPlain.url)
        assertEquals(0.25f, parsedPlain.startPosition, 0.001f)

        val plistBody = """
            <?xml version="1.0" encoding="UTF-8"?>
            <plist version="1.0">
              <dict>
                <key>Content-Location</key>
                <string>http://192.168.1.20/movie.mp4</string>
                <key>Start-Position</key>
                <real>0.5</real>
              </dict>
            </plist>
        """.trimIndent()
        val parsedPlist = com.example.airplay.AirPlayHttpServer.parsePlayPayload(plistBody)
        assertEquals("http://192.168.1.20/movie.mp4", parsedPlist.url)
        assertEquals(0.5f, parsedPlist.startPosition, 0.001f)
    }
}
