package com.example.upnp.http

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Lightweight [InputStream] adapter that allows NanoHTTPD 2.3.1 to accept UPnP GENA
 * `SUBSCRIBE` and `UNSUBSCRIBE` HTTP methods.
 *
 * Why this is needed:
 * NanoHTTPD 2.3.1 parses the HTTP verb using a fixed Java enum (`Method`) that does not contain
 * `SUBSCRIBE` or `UNSUBSCRIBE`, rejecting them with `400 Bad Request` before `serve()` is called.
 *
 * This stream peeks at only the first HTTP request line:
 * - If it starts with `SUBSCRIBE `, it rewrites the verb to `PROPFIND ` and appends an internal
 *   `X-Gena-Method: SUBSCRIBE` header right after the request line.
 * - If it starts with `UNSUBSCRIBE `, it rewrites the verb to `UNLOCK ` and appends
 *   `X-Gena-Method: UNSUBSCRIBE`.
 * - Every other request (GET, POST, etc.) passes through completely unchanged.
 */
class GenaCompatibleInputStream(input: InputStream) : FilterInputStream(input) {

    companion object {
        const val HEADER_ORIGINAL_METHOD = "x-gena-method"
        private const val MAX_FIRST_LINE_BYTES = 4096
    }

    private var headerInitialized = false
    private var prefixBuffer: ByteArray = ByteArray(0)
    private var prefixPos: Int = 0

    override fun read(): Int {
        ensureFirstLineInspected()
        if (prefixPos < prefixBuffer.size) {
            return prefixBuffer[prefixPos++].toInt() and 0xFF
        }
        return super.read()
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        ensureFirstLineInspected()
        if (prefixPos < prefixBuffer.size) {
            val available = prefixBuffer.size - prefixPos
            val count = minOf(len, available)
            System.arraycopy(prefixBuffer, prefixPos, b, off, count)
            prefixPos += count
            return count
        }
        return super.read(b, off, len)
    }

    private fun ensureFirstLineInspected() {
        if (headerInitialized) return
        headerInitialized = true

        // Read bytes until the end of the first line (\n) or EOF
        val lineOut = ByteArrayOutputStream(128)
        while (lineOut.size() < MAX_FIRST_LINE_BYTES) {
            val nextByte = super.read()
            if (nextByte == -1) break
            lineOut.write(nextByte)
            if (nextByte == '\n'.code) break
        }

        val rawBytes = lineOut.toByteArray()
        if (rawBytes.isEmpty()) {
            prefixBuffer = rawBytes
            return
        }

        val firstLine = String(rawBytes, StandardCharsets.ISO_8859_1)
        val rewritten = when {
            firstLine.startsWith("SUBSCRIBE ", ignoreCase = true) -> {
                "PROPFIND " + firstLine.substring("SUBSCRIBE ".length) +
                    "X-Gena-Method: SUBSCRIBE\r\n"
            }
            firstLine.startsWith("UNSUBSCRIBE ", ignoreCase = true) -> {
                "UNLOCK " + firstLine.substring("UNSUBSCRIBE ".length) +
                    "X-Gena-Method: UNSUBSCRIBE\r\n"
            }
            else -> null
        }

        prefixBuffer = rewritten?.toByteArray(StandardCharsets.ISO_8859_1) ?: rawBytes
        prefixPos = 0
    }
}
