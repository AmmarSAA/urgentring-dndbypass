package com.dndbypass.urgentring.locationshare.family

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyCryptoTest {
    private val topic = "AbCdEfGhIjKlMnOpQrStUv"
    private val plaintext = "kind=loc\nlat=31.5\n".toByteArray()

    @Test
    fun sealThenOpenRoundTrips() {
        val key = FamilyCrypto.newKey()
        val sealed = FamilyCrypto.seal(key, plaintext, topic)
        assertArrayEquals(plaintext, FamilyCrypto.open(key, sealed, topic))
    }

    @Test
    fun sealedTextIsVersionedBase64UrlWithoutTheMessage() {
        val sealed = FamilyCrypto.seal(FamilyCrypto.newKey(), plaintext, topic)
        assertTrue(sealed.startsWith("1."))
        assertTrue(sealed.substring(2).matches(Regex("^[A-Za-z0-9_-]+$")))
        assertTrue(!sealed.contains("lat"))
    }

    @Test
    fun everySealUsesAFreshNonce() {
        val key = FamilyCrypto.newKey()
        assertNotEquals(FamilyCrypto.seal(key, plaintext, topic), FamilyCrypto.seal(key, plaintext, topic))
    }

    @Test
    fun wrongKeyFailsToOpen() {
        val sealed = FamilyCrypto.seal(FamilyCrypto.newKey(), plaintext, topic)
        assertNull(FamilyCrypto.open(FamilyCrypto.newKey(), sealed, topic))
    }

    @Test
    fun otherTopicFailsToOpen() {
        val key = FamilyCrypto.newKey()
        val sealed = FamilyCrypto.seal(key, plaintext, topic)
        assertNull(FamilyCrypto.open(key, sealed, "SomeOtherTopic12345678"))
    }

    @Test
    fun tamperedCiphertextFailsToOpen() {
        val key = FamilyCrypto.newKey()
        val sealed = FamilyCrypto.seal(key, plaintext, topic)
        val i = sealed.length - 5
        val flipped = sealed.substring(0, i) + (if (sealed[i] == 'A') 'B' else 'A') + sealed.substring(i + 1)
        assertNull(FamilyCrypto.open(key, flipped, topic))
    }

    @Test
    fun garbageNeverThrows() {
        val key = FamilyCrypto.newKey()
        listOf("", "1.", "1.!!!", "2.AAAA", "hello", "1.AAAA").forEach {
            assertNull(it, FamilyCrypto.open(key, it, topic))
        }
        assertNull(FamilyCrypto.open(ByteArray(5), FamilyCrypto.seal(key, plaintext, topic), topic))
    }

    @Test
    fun topicIs128BitBase64Url() {
        val topic = FamilyCrypto.newTopic()
        assertEquals(22, topic.length)
        assertTrue(PairingInvite.isValidTopic(topic))
        assertNotEquals(topic, FamilyCrypto.newTopic())
    }

    @Test
    fun keyEncodingRoundTripsAndChecksLength() {
        val key = FamilyCrypto.newKey()
        assertEquals(32, key.size)
        assertArrayEquals(key, FamilyCrypto.decodeKey(FamilyCrypto.encodeKey(key)))
        assertNull(FamilyCrypto.decodeKey(FamilyCrypto.encodeKey(ByteArray(16))))
        assertNull(FamilyCrypto.decodeKey("not base64 !"))
    }
}
