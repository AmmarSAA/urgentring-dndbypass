package com.dndbypass.urgentring.locationshare.family

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingInviteTest {
    private val invite = PairingInvite(
        server = "https://ntfy.sh",
        topic = FamilyCrypto.newTopic(),
        key = FamilyCrypto.newKey(),
        name = "Ammi Jaan & Co. ☺ =?"
    )

    @Test
    fun encodeThenDecodeRoundTrips() {
        val text = invite.encode()
        assertTrue(text.startsWith(PairingInvite.PREFIX))
        assertEquals(invite, PairingInvite.decode(text))
    }

    @Test
    fun selfHostedServerWithPathRoundTrips() {
        val custom = invite.copy(server = "https://push.example.com/ntfy")
        assertEquals(custom, PairingInvite.decode(custom.encode()))
    }

    @Test
    fun blankNameIsAllowed() {
        val unnamed = invite.copy(name = "")
        assertEquals(unnamed, PairingInvite.decode(unnamed.encode()))
    }

    @Test
    fun surroundingWhitespaceFromPastingIsIgnored() {
        assertEquals(invite, PairingInvite.decode("  " + invite.encode() + "\n"))
    }

    @Test
    fun rejectsOtherQrCodes() {
        assertNull(PairingInvite.decode(null))
        assertNull(PairingInvite.decode(""))
        assertNull(PairingInvite.decode("https://example.com"))
        assertNull(PairingInvite.decode("WIFI:S:home;T:WPA;P:secret;;"))
    }

    @Test
    fun rejectsUnsupportedVersion() {
        assertNull(PairingInvite.decode(invite.encode().replace("v=1", "v=2")))
    }

    @Test
    fun rejectsBadTopicOrKey() {
        val text = invite.encode()
        assertNull(PairingInvite.decode(text.replace("t=${invite.topic}", "t=short")))
        assertNull(PairingInvite.decode(text.replace("t=${invite.topic}", "t=has%2Fslash1234567890")))
        assertNull(PairingInvite.decode(text.replace("k=${FamilyCrypto.encodeKey(invite.key)}", "k=AAAA")))
        assertNull(PairingInvite.decode(text.replace("&k=${FamilyCrypto.encodeKey(invite.key)}", "")))
    }

    @Test
    fun rejectsNonHttpsServer() {
        assertNull(PairingInvite.decode(invite.copy(server = "http://ntfy.sh").encode()))
    }

    @Test
    fun longNamesAreCut() {
        val decoded = PairingInvite.decode(invite.copy(name = "x".repeat(100)).encode())
        assertNotNull(decoded)
        assertEquals(PairingInvite.MAX_NAME_LENGTH, decoded!!.name.length)
    }

    @Test
    fun normalizeServer() {
        assertEquals("https://ntfy.sh", PairingInvite.normalizeServer(" https://ntfy.sh/ "))
        assertEquals("https://a.example/ntfy", PairingInvite.normalizeServer("https://a.example/ntfy/"))
        assertNull(PairingInvite.normalizeServer("http://ntfy.sh"))
        assertNull(PairingInvite.normalizeServer("ntfy.sh"))
        assertNull(PairingInvite.normalizeServer("https://"))
        assertNull(PairingInvite.normalizeServer("https://ntfy.sh/?x=1"))
        assertNull(PairingInvite.normalizeServer("https://user:pw@ntfy.sh"))
        assertNull(PairingInvite.normalizeServer(""))
        assertNull(PairingInvite.normalizeServer(null))
    }

    @Test
    fun toStringNeverContainsTheKey() {
        assertFalse(invite.toString().contains(FamilyCrypto.encodeKey(invite.key)))
        assertFalse(invite.toString().contains(invite.topic))
    }
}
