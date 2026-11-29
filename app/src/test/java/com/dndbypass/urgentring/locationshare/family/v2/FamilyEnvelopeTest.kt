package com.dndbypass.urgentring.locationshare.family.v2

import com.google.crypto.tink.subtle.X25519
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FamilyEnvelopeTest {
    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    private fun toHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    private val sender = FamilyEnvelope.generateKeyPair()
    private val recipient = FamilyEnvelope.generateKeyPair()
    private val plaintext = "{\"v\":2,\"kind\":\"loc\"}".toByteArray()

    private fun sealed(): String = FamilyEnvelope.seal(sender.privateKey, sender.publicKey, recipient.publicKey, plaintext)

    /** Flips one bit of the decoded envelope at [index] and re-encodes it. */
    private fun flipped(envelope: String, index: Int): String {
        val bytes = FamilyEnvelope.unb64(envelope)!!
        bytes[index] = (bytes[index].toInt() xor 0x01).toByte()
        return FamilyEnvelope.b64(bytes)
    }

    @Test
    fun roundTrip() {
        val env = sealed()
        val opened = FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, env, sender.publicKey)
        assertArrayEquals(plaintext, opened)
        val header = FamilyEnvelope.parseHeader(env)!!
        assertEquals(FamilyEnvelope.keyIdString(sender.publicKey), header.senderKeyId)
        assertEquals(FamilyEnvelope.keyIdString(recipient.publicKey), header.recipientKeyId)
        assertEquals(22, header.senderKeyId.length)
    }

    @Test
    fun everyMessageUsesAFreshEphemeralKey() {
        val a = FamilyEnvelope.unb64(sealed())!!
        val b = FamilyEnvelope.unb64(sealed())!!
        // Same sender, recipient and plaintext, but different ephemeral key, nonce and ciphertext.
        assertEquals(false, a.copyOfRange(34, 66).contentEquals(b.copyOfRange(34, 66)))
        assertEquals(false, a.contentEquals(b))
    }

    @Test
    fun rfc7748Vectors_throughTink() {
        val alicePriv = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bobPriv = hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", toHex(X25519.publicFromPrivate(alicePriv)))
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", toHex(X25519.publicFromPrivate(bobPriv)))
        val shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        assertEquals(shared, toHex(X25519.computeSharedSecret(alicePriv, X25519.publicFromPrivate(bobPriv))))
        assertEquals(shared, toHex(X25519.computeSharedSecret(bobPriv, X25519.publicFromPrivate(alicePriv))))
    }

    /**
     * Pinned against an independent implementation (Node's crypto: X25519, hkdfSync, AES-GCM),
     * the same derivation as backend/test/familyHelpers.ts, with fixed keys and nonce.
     */
    @Test
    fun deterministicVector_matchesReferenceImplementation() {
        val s = hex("1011111111111111111111111111111111111111111111111111111111111151")
        val r = hex("2022222222222222222222222222222222222222222222222222222222222262")
        val e = hex("3033333333333333333333333333333333333333333333333333333333333373")
        val sPub = X25519.publicFromPrivate(s)
        val rPub = X25519.publicFromPrivate(r)
        assertEquals("7b4e909bbe7ffe44c465a220037d608ee35897d31ef972f07f74892cb0f73f13", toHex(sPub))
        assertEquals("0faa684ed28867b97f4a6a2dee5df8ce974e76b7018e3f22a1c4cf2678570f20", toHex(rPub))
        assertEquals("JrNbbMtBfUmpLDWHIl6vkg", FamilyEnvelope.keyIdString(sPub))
        val env = FamilyEnvelope.seal(s, sPub, rPub, plaintext, ephemeralPrivate = e, nonce = ByteArray(12) { 0x44 })
        assertEquals(
            "AgEms1tsy0F9SaksNYciXq-SD9R1ZyXRnBOw-g1vdUUMBnsNR9k0J_gxEWB4HHxzP9ifiJcK70kNiqDuGaTLihsUREREREREREREREREs5vR_lhDDulOOWdvPQONR4iSyqTa9CMlkeulxdcktBH9YS8C",
            env
        )
        assertArrayEquals(plaintext, FamilyEnvelope.open(r, rPub, env, sPub))
    }

    @Test
    fun hkdf_rfc5869TestCase1() {
        val okm = FamilyEnvelope.hkdfSha256(
            ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42
        )
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", toHex(okm))
    }

    @Test
    fun wrongKeys_returnNull() {
        val env = sealed()
        val stranger = FamilyEnvelope.generateKeyPair()
        assertNull(FamilyEnvelope.open(stranger.privateKey, stranger.publicKey, env, sender.publicKey))
        // The right recipient, but the wrong claimed sender.
        assertNull(FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, env, stranger.publicKey))
        // Recipient public key that doesn't match the header's recipient key id.
        assertNull(FamilyEnvelope.open(recipient.privateKey, stranger.publicKey, env, sender.publicKey))
    }

    @Test
    fun tampering_returnsNull() {
        val env = sealed()
        val length = FamilyEnvelope.unb64(env)!!.size
        // Header bytes (key ids, ephemeral key, nonce), first ciphertext byte, last tag byte.
        listOf(2, 20, 40, 70, 78, length - 1).forEach { index ->
            assertNull("flipped byte $index", FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, flipped(env, index), sender.publicKey))
        }
    }

    @Test
    fun truncatedOrMalformed_returnNull() {
        val bytes = FamilyEnvelope.unb64(sealed())!!
        val truncated = FamilyEnvelope.b64(bytes.copyOf(FamilyEnvelope.HEADER_BYTES + 15))
        assertNull(FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, truncated, sender.publicKey))
        assertNull(FamilyEnvelope.parseHeader(truncated))
        assertNull(FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, FamilyEnvelope.b64(bytes.copyOf(bytes.size - 1)), sender.publicKey))
        assertNull(FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, "not base64 !!", sender.publicKey))
        assertNull(FamilyEnvelope.parseHeader(""))
        assertNull(FamilyEnvelope.parseHeader("A".repeat(FamilyEnvelope.MAX_ENVELOPE_CHARS + 1)))
    }

    @Test
    fun wrongVersionOrSuite_returnNull() {
        val bytes = FamilyEnvelope.unb64(sealed())!!
        for ((index, value) in listOf(0 to 3, 0 to 1, 1 to 2, 1 to 0)) {
            val copy = bytes.copyOf()
            copy[index] = value.toByte()
            val env = FamilyEnvelope.b64(copy)
            assertNull(FamilyEnvelope.parseHeader(env))
            assertNull(FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, env, sender.publicKey))
        }
    }

    @Test
    fun allZeroDh_isRejected() {
        // A small-order point (all zeros) as the ephemeral key makes DH all zero.
        val bytes = FamilyEnvelope.unb64(sealed())!!
        for (i in 34 until 66) bytes[i] = 0
        assertNull(FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, FamilyEnvelope.b64(bytes), sender.publicKey))
        // A zero "public key" for a sender is refused too.
        val zero = ByteArray(32)
        val forged = FamilyEnvelope.unb64(sealed())!!
        FamilyEnvelope.keyId(zero).copyInto(forged, 2)
        assertNull(FamilyEnvelope.open(recipient.privateKey, recipient.publicKey, FamilyEnvelope.b64(forged), zero))
    }

    @Test
    fun keyIdIsSha256OfLabelAndKey_first16Bytes() {
        val pub = ByteArray(32) { it.toByte() }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("urgentring/family/keyid/v2".toByteArray() + pub)
        assertArrayEquals(digest.copyOf(16), FamilyEnvelope.keyId(pub))
        assertNotNull(FamilyEnvelope.parseHeader(sealed()))
    }
}
