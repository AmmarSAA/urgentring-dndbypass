package com.dndbypass.urgentring.locationshare.family

import com.dndbypass.urgentring.data.FamilyPairing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyListenerTest {
    private fun pairing(topic: String, server: String = "https://ntfy.sh", receive: Boolean = true) =
        FamilyPairing(
            topic = topic,
            server = server,
            keyBase64 = "k",
            peerName = "p",
            peerNormalizedNumber = "+1$topic",
            createdMillis = 0L,
            receiveEnabled = receive
        )

    @Test
    fun mutedPairings_areStillSubscribed_forUnpairNotices() {
        val subs = FamilyListener.subscriptions(listOf(pairing("b", receive = false), pairing("a")))
        assertEquals(mapOf("https://ntfy.sh" to listOf("a", "b")), subs)
    }

    @Test
    fun topicsAreGroupedPerServer() {
        val subs = FamilyListener.subscriptions(
            listOf(pairing("a"), pairing("c", server = "https://x.example"), pairing("b"))
        )
        assertEquals(listOf("a", "b"), subs["https://ntfy.sh"])
        assertEquals(listOf("c"), subs["https://x.example"])
    }

    @Test
    fun verifiedInbox_isMergedIntoItsServersGroup() {
        val subs = FamilyListener.subscriptions(
            listOf(pairing("b"), pairing("c", server = "https://x.example")),
            inbox = "https://ntfy.sh" to "fam_inbox"
        )
        assertEquals(listOf("b", "fam_inbox"), subs["https://ntfy.sh"])
        assertEquals(listOf("c"), subs["https://x.example"])
        // Inbox only (verified, no QR pairings), on its own server.
        assertEquals(
            mapOf("https://ntfy.urgentring.example" to listOf("fam_x")),
            FamilyListener.subscriptions(emptyList(), "https://ntfy.urgentring.example" to "fam_x")
        )
    }

    @Test
    fun serviceRunsForTheInboxAlone() {
        assertTrue(FamilyListener.wantsService(emptyList(), inboxAlertsOn = true))
        assertFalse(FamilyListener.wantsService(emptyList(), inboxAlertsOn = false))
        assertTrue(FamilyListener.wantsService(listOf(pairing("a", receive = false)), inboxAlertsOn = true))
    }

    @Test
    fun serviceOnlyWhenSomeAlertsAreOn() {
        assertFalse(FamilyListener.wantsService(emptyList()))
        assertFalse(FamilyListener.wantsService(listOf(pairing("a", receive = false))))
        assertTrue(FamilyListener.wantsService(listOf(pairing("a", receive = false), pairing("b"))))
    }
}
