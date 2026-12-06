package com.example.upnp.soap

import android.util.Xml
import com.example.player.CastMetadata
import com.example.player.MediaKind
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.Locale

/**
 * Parses DIDL-Lite XML metadata sent inside `AVTransport.SetAVTransportURI`'s
 * `CurrentURIMetaData` argument.
 *
 * Extracts the title, artist, album, album art URL, duration, UPnP class, and MIME type,
 * and determines whether the item is a VIDEO, AUDIO track, or IMAGE (photo).
 */
object DidlLiteParser {

    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val audioExtensions = setOf("mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma")

    fun parse(rawMetadata: String?, mediaUri: String): CastMetadata {
        val raw = rawMetadata?.trim().orEmpty()
        var title = ""
        var artist = ""
        var album = ""
        var albumArtUri = ""
        var upnpClass = ""
        var protocolInfo = ""
        var durationStr = ""

        // Some controllers double-escape DIDL-Lite XML (e.g. &lt;DIDL-Lite...&gt;)
        val xmlToParse = if (raw.contains("&lt;DIDL-Lite", ignoreCase = true)) {
            unescapeBasicEntities(raw)
        } else {
            raw
        }

        if (xmlToParse.isNotBlank() && xmlToParse.contains("<")) {
            try {
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setInput(StringReader(xmlToParse))

                var currentTag: String? = null
                val textBuffer = StringBuilder()

                var eventType = parser.eventType
                while (eventType != XmlPullParser.END_DOCUMENT) {
                    when (eventType) {
                        XmlPullParser.START_TAG -> {
                            val name = parser.name
                            currentTag = name
                            textBuffer.clear()

                            // Extract attributes on <res protocolInfo="..." duration="...">
                            if (name.equals("res", ignoreCase = true)) {
                                val pInfo = parser.getAttributeValue(null, "protocolInfo")
                                if (!pInfo.isNullOrBlank() && protocolInfo.isBlank()) {
                                    protocolInfo = pInfo
                                }
                                val dur = parser.getAttributeValue(null, "duration")
                                if (!dur.isNullOrBlank() && durationStr.isBlank()) {
                                    durationStr = dur
                                }
                            }
                        }
                        XmlPullParser.TEXT -> {
                            if (currentTag != null) {
                                textBuffer.append(parser.text)
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val value = textBuffer.toString().trim()
                            if (value.isNotEmpty()) {
                                when (parser.name.lowercase(Locale.US)) {
                                    "title" -> if (title.isBlank()) title = value
                                    "artist", "creator" -> if (artist.isBlank()) artist = value
                                    "album" -> if (album.isBlank()) album = value
                                    "albumarturi" -> if (albumArtUri.isBlank()) albumArtUri = value
                                    "class" -> if (upnpClass.isBlank()) upnpClass = value
                                }
                            }
                            currentTag = null
                        }
                    }
                    eventType = parser.next()
                }
            } catch (_: Exception) {
                // Fallback gracefully if a casting app sends partial or non-standard metadata
            }
        }

        val mimeType = extractMimeType(protocolInfo)
        val kind = detectMediaKind(upnpClass, mimeType, mediaUri)
        val durationMs = TimeFormatter.parseUpnpTimeToMillis(durationStr)

        return CastMetadata(
            title = title,
            artist = artist,
            album = album,
            albumArtUri = albumArtUri,
            upnpClass = upnpClass,
            mimeType = mimeType,
            durationMs = durationMs,
            rawDidlLite = raw,
            mediaKind = kind
        )
    }

    /**
     * Extracts the MIME type from a DLNA protocolInfo string like
     * `http-get:*:video/mp4:DLNA.ORG_OP=01`.
     */
    private fun extractMimeType(protocolInfo: String): String {
        if (protocolInfo.isBlank()) return ""
        val parts = protocolInfo.split(":")
        return if (parts.size >= 3) parts[2].trim().lowercase(Locale.US) else ""
    }

    /**
     * Determines whether the cast item is an IMAGE, AUDIO track, or VIDEO stream.
     */
    private fun detectMediaKind(upnpClass: String, mimeType: String, mediaUri: String): MediaKind {
        val lowerClass = upnpClass.lowercase(Locale.US)
        val lowerMime = mimeType.lowercase(Locale.US)

        // 1. Check UPnP class first (most reliable when provided by BubbleUPnP / Windows / etc.)
        if (lowerClass.contains("imageitem") || lowerClass.contains("photo")) return MediaKind.IMAGE
        if (lowerClass.contains("audioitem") || lowerClass.contains("musictrack")) return MediaKind.AUDIO
        if (lowerClass.contains("videoitem") || lowerClass.contains("movie")) return MediaKind.VIDEO

        // 2. Check MIME type from <res protocolInfo="...">
        if (lowerMime.startsWith("image/")) return MediaKind.IMAGE
        if (lowerMime.startsWith("audio/")) return MediaKind.AUDIO
        if (lowerMime.startsWith("video/") ||
            lowerMime.contains("mpegurl") ||
            lowerMime.contains("dash+xml")
        ) {
            return MediaKind.VIDEO
        }

        // 3. Fallback to file extension in the URL path
        val pathWithoutQuery = mediaUri.substringBefore('?').substringBefore('#')
        val ext = pathWithoutQuery.substringAfterLast('.', "").lowercase(Locale.US)
        return when {
            ext in imageExtensions -> MediaKind.IMAGE
            ext in audioExtensions -> MediaKind.AUDIO
            else -> MediaKind.VIDEO
        }
    }

    private fun unescapeBasicEntities(input: String): String {
        return input
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }
}
