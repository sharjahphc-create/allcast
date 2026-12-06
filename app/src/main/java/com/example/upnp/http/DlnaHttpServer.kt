package com.example.upnp.http

import android.util.Log
import com.example.upnp.services.AVTransportService
import com.example.upnp.services.ConnectionManagerService
import com.example.upnp.services.RenderingControlService
import com.example.upnp.soap.SoapParser
import com.example.upnp.ssdp.SsdpConstants
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream
import java.net.Socket

/**
 * Embedded NanoHTTPD server that exposes all UPnP / DLNA HTTP endpoints:
 *
 * - `GET /description.xml` -> MediaRenderer:1 Device Description XML
 * - `GET /scpd/{avtransport,renderingcontrol,connectionmanager}.xml` -> Service SCPD XML
 * - `POST /control/{avtransport,renderingcontrol,connectionmanager}` -> SOAP action endpoints
 * - `SUBSCRIBE` / `UNSUBSCRIBE /event/{avtransport,renderingcontrol,connectionmanager}` -> GENA
 */
class DlnaHttpServer(
    port: Int,
    private val udn: String,
    private val friendlyNameProvider: () -> String,
    private val avTransportService: AVTransportService,
    private val renderingControlService: RenderingControlService,
    private val connectionManagerService: ConnectionManagerService,
    private val genaEventManager: GenaEventManager
) : NanoHTTPD(port) {

    companion object {
        private const val TAG = "DlnaHttpServer"
        private const val MIME_XML = "text/xml; charset=\"utf-8\""
    }

    /**
     * Wraps every accepted socket's [InputStream] with [GenaCompatibleInputStream] so
     * UPnP `SUBSCRIBE` and `UNSUBSCRIBE` verbs are supported seamlessly by NanoHTTPD.
     */
    override fun createClientHandler(finalAccept: Socket, inputStream: InputStream): ClientHandler {
        return super.createClientHandler(finalAccept, GenaCompatibleInputStream(inputStream))
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri.orEmpty()
        val headers = session.headers
        val genaMethod = headers[GenaCompatibleInputStream.HEADER_ORIGINAL_METHOD]

        return try {
            when {
                // 1. GENA Eventing: SUBSCRIBE / UNSUBSCRIBE
                genaMethod.equals("SUBSCRIBE", ignoreCase = true) -> {
                    handleGenaSubscribe(uri, headers)
                }
                genaMethod.equals("UNSUBSCRIBE", ignoreCase = true) -> {
                    handleGenaUnsubscribe(headers)
                }

                // 2. Device & Service XML descriptions
                session.method == Method.GET && uri == "/description.xml" -> {
                    val xml = UpnpXmlTemplates.buildDeviceDescriptionXml(
                        friendlyName = friendlyNameProvider(),
                        udn = udn
                    )
                    xmlResponse(Response.Status.OK, xml)
                }
                session.method == Method.GET && uri == "/scpd/avtransport.xml" -> {
                    xmlResponse(Response.Status.OK, UpnpXmlTemplates.AV_TRANSPORT_SCPD_XML)
                }
                session.method == Method.GET && uri == "/scpd/renderingcontrol.xml" -> {
                    xmlResponse(Response.Status.OK, UpnpXmlTemplates.RENDERING_CONTROL_SCPD_XML)
                }
                session.method == Method.GET && uri == "/scpd/connectionmanager.xml" -> {
                    xmlResponse(Response.Status.OK, UpnpXmlTemplates.CONNECTION_MANAGER_SCPD_XML)
                }

                // 3. SOAP Control Endpoints
                session.method == Method.POST && uri.startsWith("/control/") -> {
                    handleSoapControl(uri, session)
                }

                // 4. Friendly status page when visited directly in a browser
                session.method == Method.GET && (uri == "/" || uri == "/index.html") -> {
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "text/plain; charset=utf-8",
                        "Cast Receiver (${friendlyNameProvider()}) is running.\n" +
                            "Device Description: /description.xml\n"
                    )
                }

                else -> {
                    newFixedLengthResponse(
                        Response.Status.NOT_FOUND,
                        MIME_PLAINTEXT,
                        "Not Found: $uri"
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling HTTP ${session.method} $uri", e)
            xmlResponse(
                Response.Status.INTERNAL_ERROR,
                SoapParser.buildFault(501, "Internal Error: ${e.message}")
            )
        }
    }

    private fun handleSoapControl(uri: String, session: IHTTPSession): Response {
        val bodyMap = HashMap<String, String>()
        session.parseBody(bodyMap)
        val xmlBody = bodyMap["postData"].orEmpty()
        val soapAction = session.headers["soapaction"]

        val soapRequest = SoapParser.parseRequest(soapAction, xmlBody)
        Log.d(TAG, "SOAP $uri -> action=${soapRequest.actionName} args=${soapRequest.arguments.keys}")

        val (success, responseXml) = when (uri) {
            "/control/avtransport" -> avTransportService.handleAction(soapRequest)
            "/control/renderingcontrol" -> renderingControlService.handleAction(soapRequest)
            "/control/connectionmanager" -> connectionManagerService.handleAction(soapRequest)
            else -> false to SoapParser.buildFault(401, "Unknown control endpoint: $uri")
        }

        val status = if (success) Response.Status.OK else Response.Status.INTERNAL_ERROR
        return xmlResponse(status, responseXml)
    }

    private fun handleGenaSubscribe(uri: String, headers: Map<String, String>): Response {
        val serviceKey = when (uri) {
            "/event/avtransport" -> GenaEventManager.SERVICE_AV_TRANSPORT
            "/event/renderingcontrol" -> GenaEventManager.SERVICE_RENDERING_CONTROL
            "/event/connectionmanager" -> GenaEventManager.SERVICE_CONNECTION_MANAGER
            else -> return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Unknown event URI")
        }

        val result = genaEventManager.handleSubscribe(
            serviceKey = serviceKey,
            callbackHeader = headers["callback"],
            ntHeader = headers["nt"],
            sidHeader = headers["sid"],
            timeoutHeader = headers["timeout"]
        )

        if (!result.success) {
            val status = if (result.httpStatus == 412) {
                Response.Status.PRECONDITION_FAILED
            } else {
                Response.Status.BAD_REQUEST
            }
            return newFixedLengthResponse(status, MIME_PLAINTEXT, "").apply {
                addHeader("Connection", "close")
            }
        }

        return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "").apply {
            addHeader("DATE", SsdpConstants.currentHttpDate())
            addHeader("SERVER", SsdpConstants.SERVER_HEADER)
            addHeader("SID", result.sid)
            addHeader("TIMEOUT", "Second-${result.timeoutSeconds}")
            addHeader("Connection", "close")
        }
    }

    private fun handleGenaUnsubscribe(headers: Map<String, String>): Response {
        val removed = genaEventManager.handleUnsubscribe(headers["sid"])
        val status = if (removed) Response.Status.OK else Response.Status.PRECONDITION_FAILED
        return newFixedLengthResponse(status, MIME_PLAINTEXT, "").apply {
            addHeader("Connection", "close")
        }
    }

    private fun xmlResponse(status: Response.Status, xml: String): Response {
        return newFixedLengthResponse(status, MIME_XML, xml).apply {
            addHeader("EXT", "")
            addHeader("SERVER", SsdpConstants.SERVER_HEADER)
            addHeader("DATE", SsdpConstants.currentHttpDate())
        }
    }
}
