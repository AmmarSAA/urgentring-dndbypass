package com.dndbypass.urgentring.locationshare.family

import com.dndbypass.urgentring.data.FamilyPairing
import com.dndbypass.urgentring.locationshare.channel.LocationFix
import com.dndbypass.urgentring.locationshare.family.FamilyMessagePolicy.Decision
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyMessageTest {
    private val fix = LocationFix(31.520370, 74.358749, 12.5f, 1_700_000_000_000)
    private val location = FamilyMessage(
        kind = FamilyMessage.Kind.LOCATION,
        from = "devA",
        sentAtMillis = 1_700_000_005_000,
        senderName = "Sam = \"Dad\"\nline2",
        location = fix
    )

    @Test
    fun locationRoundTrips() {
        val decoded = FamilyMessage.decode(location.encode())
        assertEquals(location.copy(senderName = "Sam = \"Dad\"\nline2".trim()), decoded)
    }

    @Test
    fun locationWithoutAccuracyRoundTrips() {
        val noAcc = location.copy(location = fix.copy(accuracyMeters = null))
        assertEquals(noAcc, FamilyMessage.decode(noAcc.encode()))
    }

    @Test
    fun helloAndByeCarryNoLocation() {
        listOf(FamilyMessage.Kind.HELLO, FamilyMessage.Kind.BYE).forEach { kind ->
            val message = FamilyMessage(kind, "devB", 42L)
            val decoded = FamilyMessage.decode(message.encode())
            assertEquals(message, decoded)
            assertNull(decoded!!.location)
        }
    }

    @Test
    fun rejectsMalformedContent() {
        assertNull(FamilyMessage.decode(""))
        assertNull(FamilyMessage.decode("garbage"))
        assertNull(FamilyMessage.decode(location.encode().replace("v=1", "v=9")))
        assertNull(FamilyMessage.decode(location.encode().replace("kind=loc", "kind=xyz")))
        assertNull(FamilyMessage.decode(location.encode().replace("from=devA\n", "")))
        assertNull(FamilyMessage.decode(location.encode().replace(Regex("at=\\d+"), "at=soon")))
        // A location message must have valid coordinates.
        assertNull(FamilyMessage.decode(location.encode().replace(Regex("lat=[^\\n]+"), "lat=123.0")))
        assertNull(FamilyMessage.decode(location.encode().replace(Regex("lng=[^\\n]+\\n"), "")))
    }

    @Test
    fun negativeAccuracyIsDropped() {
        val decoded = FamilyMessage.decode(location.encode().replace("acc=12.5", "acc=-3"))
        assertNull(decoded!!.location!!.accuracyMeters)
    }

    @Test
    fun sealedMessageRoundTripsThroughCrypto() {
        val key = FamilyCrypto.newKey()
        val topic = FamilyCrypto.newTopic()
        val sealed = FamilyCrypto.seal(key, location.encode().toByteArray(), topic)
        val opened = FamilyCrypto.open(key, sealed, topic)!!
        assertArrayEquals(location.encode().toByteArray(), opened)
        assertEquals(fix, FamilyMessage.decode(opened.toString(Charsets.UTF_8))!!.location)
    }

    @Test
    fun policy() {
        val now = location.sentAtMillis + 1_000
        assertEquals(Decision.ACCEPT, FamilyMessagePolicy.decide(location, "devB", 0, now))
        assertEquals(Decision.OWN_MESSAGE, FamilyMessagePolicy.decide(location, "devA", 0, now))
        assertEquals(Decision.REPLAY, FamilyMessagePolicy.decide(location, "devB", location.sentAtMillis, now))
        assertEquals(
            Decision.STALE,
            FamilyMessagePolicy.decide(location, "devB", 0, location.sentAtMillis + FamilyMessagePolicy.MAX_AGE_MILLIS + 1)
        )
        assertEquals(Decision.STALE, FamilyMessagePolicy.decide(location, "devB", 0, location.sentAtMillis - 3_600_000))
    }

    @Test
    fun ntfyMessageLineIsParsed() {
        val event = NtfyClient.parseEvent(
            """{"id":"sPs71M8A2T","time":1700000006,"expires":1700043206,"event":"message","topic":"AbCdEfGhIjKlMnOpQrStUv","message":"1.abc"}"""
        )
        assertEquals(NtfyEvent("sPs71M8A2T", 1700000006, "AbCdEfGhIjKlMnOpQrStUv", "1.abc"), event)
    }

    @Test
    fun ntfyNonMessageLinesAreDropped() {
        assertNull(NtfyClient.parseEvent("""{"id":"x","time":1,"event":"keepalive","topic":"t"}"""))
        assertNull(NtfyClient.parseEvent("""{"id":"x","time":1,"event":"open","topic":"t"}"""))
        assertNull(NtfyClient.parseEvent("""{"id":"x","time":1,"event":"message","topic":"t"}"""))
        assertNull(NtfyClient.parseEvent("not json"))
        assertNull(NtfyClient.parseEvent(""))
    }

    @Test
    fun subscribeUrlCombinesTopics() {
        assertEquals(
            "https://ntfy.sh/aaaa,bbbb/json?since=123&poll=1",
            NtfyClient.subscribeUrl("https://ntfy.sh", listOf("aaaa", "bbbb"), 123, poll = true).toString()
        )
        assertEquals(
            "https://ntfy.sh/aaaa/json?since=0",
            NtfyClient.subscribeUrl("https://ntfy.sh", listOf("aaaa"), -5, poll = false).toString()
        )
    }

    @Test
    fun listenerSubscribesToAllPairingsGroupedByServer() {
        fun pairing(topic: String, server: String, receive: Boolean) = FamilyPairing(
            topic = topic, server = server, keyBase64 = "", peerName = topic, peerNormalizedNumber = "+1$topic",
            createdMillis = 0, receiveEnabled = receive
        )
        val subscriptions = FamilyListener.subscriptions(
            listOf(
                pairing("t2", "https://ntfy.sh", true),
                pairing("t1", "https://ntfy.sh", true),
                pairing("t3", "https://self.example", true),
                pairing("t4", "https://ntfy.sh", false)
            )
        )
        // Muted pairings are still subscribed so unpair (BYE) notices arrive; only the service is gated.
        assertEquals(mapOf("https://ntfy.sh" to listOf("t1", "t2", "t4"), "https://self.example" to listOf("t3")), subscriptions)
        assertFalse(FamilyListener.wantsService(listOf(pairing("t4", "https://ntfy.sh", false))))
    }
}
