package com.dndbypass.urgentring.locationshare.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LocationMessageFormatterTest {
    // Same shape as R.string.auto_sms_message / auto_sms_message_no_accuracy.
    private val formatter = LocationMessageFormatter(
        withAccuracyTemplate = "%1\$s missed your call. Location: %2\$s (accuracy %3\$d m, %4\$s). Sent automatically by Urgent Ring.",
        withoutAccuracyTemplate = "%1\$s missed your call. Location: %2\$s (%3\$s). Sent automatically by Urgent Ring.",
        defaultSenderName = "I"
    )

    private val fix = LocationFix(latitude = 24.860734, longitude = 67.001136, accuracyMeters = 12.6f, timeMillis = 0L)

    @Test
    fun fullMessage_withAccuracy() {
        assertEquals(
            "Sam missed your call. Location: https://maps.google.com/?q=24.860734,67.001136 (accuracy 13 m, 14:05). " +
                "Sent automatically by Urgent Ring.",
            formatter.format("Sam", fix, "14:05")
        )
    }

    @Test
    fun withoutAccuracy_usesOtherTemplate() {
        assertEquals(
            "Sam missed your call. Location: https://maps.google.com/?q=24.860734,67.001136 (14:05). " +
                "Sent automatically by Urgent Ring.",
            formatter.format("Sam", fix.copy(accuracyMeters = null), "14:05")
        )
    }

    @Test
    fun invalidAccuracy_isTreatedAsUnknown() {
        assertTrue(formatter.format("Sam", fix.copy(accuracyMeters = Float.NaN), "t").contains("(t)"))
        assertTrue(formatter.format("Sam", fix.copy(accuracyMeters = -1f), "t").contains("(t)"))
    }

    @Test
    fun tinyAccuracy_isAtLeastOneMeter() {
        assertTrue(formatter.format("Sam", fix.copy(accuracyMeters = 0.2f), "t").contains("(accuracy 1 m, t)"))
    }

    @Test
    fun blankOrMissingName_usesDefaultSender() {
        assertTrue(formatter.format(null, fix, "t").startsWith("I missed your call."))
        assertTrue(formatter.format("   ", fix, "t").startsWith("I missed your call."))
    }

    @Test
    fun longName_isTrimmedAndCapped() {
        val name = "  " + "x".repeat(100) + "  "
        val message = formatter.format(name, fix, "t")
        assertTrue(message.startsWith("x".repeat(LocationMessageFormatter.MAX_NAME_LENGTH) + " missed"))
    }

    @Test
    fun mapsLink_alwaysUsesDotDecimals_andSixDigits() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals(
                "https://maps.google.com/?q=-33.856800,151.215300",
                LocationMessageFormatter.mapsLink(LocationFix(-33.8568, 151.2153, null, 0L))
            )
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun message_endsWithAutomaticNotice() {
        assertTrue(formatter.format("Sam", fix, "t").endsWith("Sent automatically by Urgent Ring."))
    }

    @Test
    fun narrowNoBreakSpaceInTime_becomesPlainSpace() {
        val message = formatter.format("Sam", fix, "10:45${NNBSP}PM")
        assertTrue(message.contains("10:45 PM"))
        assertTrue(message.none { it == NNBSP || it == Char(0x00A0) })
    }

    @Test
    fun typicalMessage_isGsm7_andFitsTwoParts() {
        val message = formatter.format("Samantha Rodriguez", fix.copy(accuracyMeters = 1234f), "10:45${NNBSP}PM")
        val bad = message.filterNot { it in GSM7_BASIC }
        assertEquals("non-GSM characters: $bad", "", bad)
        // One part holds 160 GSM characters, each part of a split message 153.
        assertTrue("length ${message.length}", message.length <= 2 * 153)
    }

    @Test
    fun shortNameMessage_fitsOneSmsPart() {
        assertTrue(formatter.format("Sam", fix, "10:45 PM").length <= 160)
    }

    private companion object {
        val NNBSP = Char(0x202F)

        // GSM 03.38 default alphabet (basic table, without the escape-table characters).
        // Newline and carriage return omitted: the message never contains them.
        const val GSM7_BASIC = "@£\$¥èéùìòÇØøÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?" +
            "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà"
    }
}
