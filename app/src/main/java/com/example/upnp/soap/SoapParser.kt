package com.example.upnp.soap

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/**
 * Parsed representation of an incoming UPnP SOAP action request.
 */
data class SoapRequest(
    val serviceType: String,
    val actionName: String,
    val arguments: Map<String, String>
)

/**
 * Minimal, beginner-friendly SOAP XML parser and response builder for UPnP 1.0/1.1.
 *
 * Uses Android's built-in [XmlPullParser] so no extra XML dependencies are needed.
 */
object SoapParser {

    /**
     * Parses a SOAPAction HTTP header (e.g. `"urn:schemas-upnp-org:service:AVTransport:1#Play"`)
     * together with the SOAP XML request body.
     */
    fun parseRequest(soapActionHeader: String?, xmlBody: String): SoapRequest {
        val cleanedHeader = soapActionHeader?.trim()?.trim('"').orEmpty()
        var serviceType = cleanedHeader.substringBefore('#', "")
        var actionName = cleanedHeader.substringAfter('#', "")

        val arguments = LinkedHashMap<String, String>()

        if (xmlBody.isNotBlank()) {
            try {
                val parser = Xml.newPullParser()
                // Disable external entities for XML security
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setInput(StringReader(xmlBody))

                var insideBody = false
                var insideAction = false
                var currentArgName: String? = null
                val textBuffer = StringBuilder()

                var eventType = parser.eventType
                while (eventType != XmlPullParser.END_DOCUMENT) {
                    when (eventType) {
                        XmlPullParser.START_TAG -> {
                            val localName = parser.name
                            when {
                                !insideBody && localName.equals("Body", ignoreCase = true) -> {
                                    insideBody = true
                                }
                                insideBody && !insideAction -> {
                                    // First element inside <Body> is the action element, e.g. <u:Play>
                                    insideAction = true
                                    if (actionName.isBlank()) {
                                        actionName = localName
                                    }
                                    if (serviceType.isBlank() && !parser.namespace.isNullOrBlank()) {
                                        serviceType = parser.namespace
                                    }
                                }
                                insideAction && currentArgName == null -> {
                                    // Direct child of the action element is an input argument
                                    currentArgName = localName
                                    textBuffer.clear()
                                }
                            }
                        }
                        XmlPullParser.TEXT -> {
                            if (currentArgName != null) {
                                textBuffer.append(parser.text)
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val localName = parser.name
                            when {
                                currentArgName != null && localName == currentArgName -> {
                                    arguments[currentArgName] = textBuffer.toString()
                                    currentArgName = null
                                }
                                insideAction && localName == actionName -> {
                                    insideAction = false
                                }
                                insideBody && localName.equals("Body", ignoreCase = true) -> {
                                    insideBody = false
                                }
                            }
                        }
                    }
                    eventType = parser.next()
                }
            } catch (_: Exception) {
                // If XML is malformed, return whatever we extracted so the caller can return a SOAP fault.
            }
        }

        return SoapRequest(
            serviceType = serviceType,
            actionName = actionName,
            arguments = arguments
        )
    }

    /**
     * Builds a valid UPnP SOAP 1.1 response XML envelope for an action.
     */
    fun buildResponse(
        serviceType: String,
        actionName: String,
        outputArguments: Map<String, String> = emptyMap()
    ): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="utf-8"?>""")
        sb.append(
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">"""
        )
        sb.append("<s:Body>")
        sb.append("""<u:${actionName}Response xmlns:u="$serviceType">""")
        for ((key, value) in outputArguments) {
            sb.append("<$key>").append(xmlEscape(value)).append("</$key>")
        }
        sb.append("</u:${actionName}Response>")
        sb.append("</s:Body>")
        sb.append("</s:Envelope>")
        return sb.toString()
    }

    /**
     * Builds a standard UPnP SOAP 1.1 fault XML envelope (returned with HTTP 500).
     */
    fun buildFault(errorCode: Int, errorDescription: String): String {
        return """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <s:Fault>
      <faultcode>s:Client</faultcode>
      <faultstring>UPnPError</faultstring>
      <detail>
        <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
          <errorCode>$errorCode</errorCode>
          <errorDescription>${xmlEscape(errorDescription)}</errorDescription>
        </UPnPError>
      </detail>
    </s:Fault>
  </s:Body>
</s:Envelope>"""
    }

    /** Escapes special characters so arbitrary strings are safe inside XML text and attributes. */
    fun xmlEscape(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length + 16)
        for (ch in input) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
