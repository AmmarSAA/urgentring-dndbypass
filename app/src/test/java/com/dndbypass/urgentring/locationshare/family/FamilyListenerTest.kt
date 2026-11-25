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
    fun serviceOnlyWhenSomeAlertsAreOn() {
        assertFalse(FamilyListener.wantsService(emptyList()))
        assertFalse(FamilyListener.wantsService(listOf(pairing("a", receive = false))))
        assertTrue(FamilyListener.wantsService(listOf(pairing("a", receive = false), pairing("b"))))
    }
}
