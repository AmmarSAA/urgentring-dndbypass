package com.dndbypass.urgentring.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkFormatTest {

    @Test
    fun countdown() {
        assertEquals("3:00", LinkFormat.countdown(180))
        assertEquals("2:05", LinkFormat.countdown(125))
        assertEquals("0:09", LinkFormat.countdown(9))
        assertEquals("0:00", LinkFormat.countdown(-4))
    }

    @Test
    fun remainingRoundsUpAndStopsAtZero() {
        assertEquals(180L, LinkFormat.remainingSec(1_000, 180, 1_000))
        assertEquals(180L, LinkFormat.remainingSec(1_000, 180, 1_500))
        assertEquals(1L, LinkFormat.remainingSec(0, 1, 999))
        assertEquals(0L, LinkFormat.remainingSec(0, 1, 1_000))
        assertEquals(0L, LinkFormat.remainingSec(0, 180, 999_999))
    }

    @Test
    fun codeGroups() {
        assertEquals(listOf("ABCD", "EFGH"), LinkFormat.codeGroups("ABCD-EFGH"))
        assertEquals(listOf("ABCD", "EFGH"), LinkFormat.codeGroups("ABCDEFGH"))
        assertEquals(listOf("ABC"), LinkFormat.codeGroups(" ABC "))
        assertEquals(emptyList<String>(), LinkFormat.codeGroups(""))
    }

    @Test
    fun phoneToE164() {
        assertEquals("+447700900321", LinkFormat.toE164("+44 7700 900321"))
        assertEquals("+447700900321", LinkFormat.toE164("0044 (7700) 900-321"))
        assertNull(LinkFormat.toE164("07700 900321"))
        assertNull(LinkFormat.toE164("+12"))
    }
}
