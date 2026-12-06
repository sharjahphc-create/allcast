package com.example.upnp.soap

import java.util.Locale

/**
 * Utility for converting between ExoPlayer milliseconds and UPnP "HH:MM:SS" duration strings.
 *
 * UPnP AVTransport uses strings like "00:04:32" (or "0:04:32.500" for Seek targets).
 */
object TimeFormatter {

    /** Formats a millisecond value as "HH:MM:SS" (e.g. 95_000L -> "00:01:35"). */
    fun formatUpnpTime(millis: Long): String {
        val safeMillis = millis.coerceAtLeast(0L)
        val totalSeconds = safeMillis / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    /** Formats a millisecond value concisely for the player UI ("MM:SS" or "H:MM:SS"). */
    fun formatUiTime(millis: Long): String {
        val safeMillis = millis.coerceAtLeast(0L)
        val totalSeconds = safeMillis / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    /**
     * Parses a UPnP time string like "00:01:35", "1:02:03.500", or "01:35" into milliseconds.
     * Returns 0L if the string cannot be parsed.
     */
    fun parseUpnpTimeToMillis(rawTime: String?): Long {
        if (rawTime.isNullOrBlank()) return 0L
        val cleaned = rawTime.trim()
        if (cleaned.equals("NOT_IMPLEMENTED", ignoreCase = true) ||
            cleaned.equals("UNKNOWN", ignoreCase = true)
        ) {
            return 0L
        }

        return try {
            val parts = cleaned.split(":")
            when (parts.size) {
                3 -> {
                    val hours = parts[0].toLong()
                    val minutes = parts[1].toLong()
                    val secMillis = parseSecondsFraction(parts[2])
                    ((hours * 3600L) + (minutes * 60L)) * 1000L + secMillis
                }
                2 -> {
                    val minutes = parts[0].toLong()
                    val secMillis = parseSecondsFraction(parts[1])
                    (minutes * 60L) * 1000L + secMillis
                }
                1 -> parseSecondsFraction(parts[0])
                else -> 0L
            }
        } catch (_: Exception) {
            0L
        }
    }

    private fun parseSecondsFraction(secondsPart: String): Long {
        val dotParts = secondsPart.split(".")
        val wholeSeconds = dotParts[0].toLong()
        val fractionMs = if (dotParts.size > 1 && dotParts[1].isNotEmpty()) {
            val frac = dotParts[1].take(3).padEnd(3, '0')
            frac.toLong()
        } else {
            0L
        }
        return wholeSeconds * 1000L + fractionMs
    }
}
