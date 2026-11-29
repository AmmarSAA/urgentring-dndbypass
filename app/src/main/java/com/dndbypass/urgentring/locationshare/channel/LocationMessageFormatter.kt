package com.dndbypass.urgentring.locationshare.channel

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Builds the automatic location message. The wording comes from string resources (passed in
 * as format templates) so it is translatable; the map link is always built with Locale.US so
 * a decimal comma can never break it. The default (English) wording uses only GSM 7-bit
 * characters, so a typical message fits in one or two SMS parts.
 *
 * Templates:
 * - [withAccuracyTemplate]: %1$s sender name, %2$s map link, %3$d accuracy in meters, %4$s time
 * - [withoutAccuracyTemplate]: %1$s sender name, %2$s map link, %3$s time
 */
class LocationMessageFormatter(
    private val withAccuracyTemplate: String,
    private val withoutAccuracyTemplate: String,
    private val defaultSenderName: String
) {
    fun format(senderName: String?, fix: LocationFix, timeText: String): String {
        val name = senderName?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_LENGTH) ?: defaultSenderName
        val link = mapsLink(fix)
        val accuracy = fix.accuracyMeters?.takeIf { it.isFinite() && it >= 0f }
        val time = plainSpaces(timeText)
        return if (accuracy != null) {
            String.format(withAccuracyTemplate, name, link, accuracy.roundToInt().coerceAtLeast(1), time)
        } else {
            String.format(withoutAccuracyTemplate, name, link, time)
        }
    }

    companion object {
        /** Keeps a long display name from pushing the message into many SMS parts. */
        const val MAX_NAME_LENGTH = 40

        /**
         * Android 14+ 12-hour time formats put a narrow no-break space (U+202F) before AM/PM.
         * Like any character outside the GSM 7-bit alphabet, it would make the whole text go out
         * as UCS-2 (70 characters per part instead of 160), so it is sent as a plain space.
         */
        fun plainSpaces(text: String): String =
            text.map { if (it in ODD_SPACES) ' ' else it }.joinToString("")

        // Narrow no-break, no-break, thin and figure space.
        private val ODD_SPACES = charArrayOf(Char(0x202F), Char(0x00A0), Char(0x2009), Char(0x2007))

        fun mapsLink(fix: LocationFix): String =
            String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", fix.latitude, fix.longitude)
    }
}
