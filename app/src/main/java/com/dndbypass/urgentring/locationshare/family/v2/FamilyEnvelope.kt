package com.dndbypass.urgentring.locationshare.family.v2

import com.google.crypto.tink.subtle.X25519
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The Family v2 end-to-end envelope (backend/FAMILY_V2.md section 6): version 2, suite 1 =
 * X25519 + HKDF-SHA256 + AES-256-GCM, authenticated by a static-static DH with the sender's
 * identity key. The Urgent Ring server only reads the 78-byte header and never sees the key.
 *
 * Layout (base64url, no padding): version(1) suite(1) senderKeyId(16) recipientKeyId(16)
 * ephemeralPub(32) nonce(12) | ciphertext+tag. The header is the AES-GCM associated data.
 *
 * Pure JVM, never throws for bad input: [open] and [parseHeader] return null instead.
 */
object FamilyEnvelope {
    const val VERSION: Int = 2
    const val SUITE: Int = 1
    const val KEY_BYTES = 32
    const val KEY_ID_BYTES = 16
    const val NONCE_BYTES = 12
    const val HEADER_BYTES = 2 + KEY_ID_BYTES * 2 + KEY_BYTES + NONCE_BYTES // 78
    private const val SALT_INPUT_BYTES = 2 + KEY_ID_BYTES * 2 + KEY_BYTES // 66
    private const val TAG_BYTES = 16
    private const val TAG_BITS = 128

    /** The server rejects longer envelopes (FAMILY_V2.md 1.8). */
    const val MAX_ENVELOPE_CHARS = 2048

    private val KEY_ID_LABEL = "urgentring/family/keyid/v2".toByteArray(Charsets.UTF_8)
    private val INFO_LABEL = "UrgentRing family v2".toByteArray(Charsets.UTF_8)

    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    class KeyPair(val privateKey: ByteArray, val publicKey: ByteArray) {
        // Never print key material.
        override fun toString(): String = "FamilyKeyPair(keyId=${keyIdString(publicKey)})"
    }

    data class Header(
        val version: Int,
        val suite: Int,
        val senderKeyId: String,
        val recipientKeyId: String
    )

    fun b64(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun unb64(text: String?): ByteArray? =
        if (text.isNullOrEmpty()) null else runCatching { decoder.decode(text) }.getOrNull()

    fun generateKeyPair(): KeyPair {
        val priv = X25519.generatePrivateKey()
        return KeyPair(priv, X25519.publicFromPrivate(priv))
    }

    fun publicFromPrivate(privateKey: ByteArray): ByteArray? =
        runCatching { X25519.publicFromPrivate(privateKey) }.getOrNull()

    /** keyId(pub) = SHA-256("urgentring/family/keyid/v2" || pub)[0..16]. */
    fun keyId(publicKey: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(KEY_ID_LABEL)
        digest.update(publicKey)
        return digest.digest().copyOf(KEY_ID_BYTES)
    }

    fun keyIdString(publicKey: ByteArray): String = b64(keyId(publicKey))

    /** The fixed header only (what the server checks); null if malformed or another version / suite. */
    fun parseHeader(envelope: String): Header? {
        if (envelope.length > MAX_ENVELOPE_CHARS) return null
        val bytes = unb64(envelope) ?: return null
        if (bytes.size < HEADER_BYTES + TAG_BYTES) return null
        val version = bytes[0].toInt() and 0xFF
        val suite = bytes[1].toInt() and 0xFF
        if (version != VERSION || suite != SUITE) return null
        return Header(
            version = version,
            suite = suite,
            senderKeyId = b64(bytes.copyOfRange(2, 2 + KEY_ID_BYTES)),
            recipientKeyId = b64(bytes.copyOfRange(2 + KEY_ID_BYTES, 2 + KEY_ID_BYTES * 2))
        )
    }

    /**
     * Seals [plaintext] from the sender's static pair to [recipientPublic]. [ephemeralPrivate]
     * and [nonce] are only injected by tests (deterministic vectors); a fresh ephemeral key per
     * message means the random nonce never repeats under one key.
     */
    fun seal(
        senderPrivate: ByteArray,
        senderPublic: ByteArray,
        recipientPublic: ByteArray,
        plaintext: ByteArray,
        ephemeralPrivate: ByteArray = X25519.generatePrivateKey(),
        nonce: ByteArray = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
    ): String {
        require(nonce.size == NONCE_BYTES) { "nonce" }
        val ephemeralPublic = X25519.publicFromPrivate(ephemeralPrivate)
        val header = ByteArray(HEADER_BYTES)
        header[0] = VERSION.toByte()
        header[1] = SUITE.toByte()
        keyId(senderPublic).copyInto(header, 2)
        keyId(recipientPublic).copyInto(header, 2 + KEY_ID_BYTES)
        ephemeralPublic.copyInto(header, 2 + KEY_ID_BYTES * 2)
        nonce.copyInto(header, SALT_INPUT_BYTES)
        val dh1 = X25519.computeSharedSecret(ephemeralPrivate, recipientPublic)
        val dh2 = X25519.computeSharedSecret(senderPrivate, recipientPublic)
        if (isAllZero(dh1) || isAllZero(dh2)) throw GeneralSecurityException("degenerate key")
        val key = deriveKey(dh1, dh2, header, senderPublic, recipientPublic)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(header)
        return b64(header + cipher.doFinal(plaintext))
    }

    /**
     * Opens an envelope addressed to (recipientPrivate, recipientPublic) from the sender whose
     * static public key is [senderPublic]. Null unless the header names exactly these two keys,
     * neither DH is degenerate and the GCM tag verifies.
     */
    fun open(
        recipientPrivate: ByteArray,
        recipientPublic: ByteArray,
        envelope: String,
        senderPublic: ByteArray
    ): ByteArray? {
        if (envelope.length > MAX_ENVELOPE_CHARS) return null
        if (senderPublic.size != KEY_BYTES || recipientPublic.size != KEY_BYTES) return null
        val bytes = unb64(envelope) ?: return null
        if (bytes.size < HEADER_BYTES + TAG_BYTES) return null
        if ((bytes[0].toInt() and 0xFF) != VERSION || (bytes[1].toInt() and 0xFF) != SUITE) return null
        val header = bytes.copyOfRange(0, HEADER_BYTES)
        if (!MessageDigest.isEqual(header.copyOfRange(2, 2 + KEY_ID_BYTES), keyId(senderPublic))) return null
        if (!MessageDigest.isEqual(header.copyOfRange(2 + KEY_ID_BYTES, 2 + KEY_ID_BYTES * 2), keyId(recipientPublic))) return null
        val ephemeralPublic = header.copyOfRange(2 + KEY_ID_BYTES * 2, SALT_INPUT_BYTES)
        val nonce = header.copyOfRange(SALT_INPUT_BYTES, HEADER_BYTES)
        return try {
            val dh1 = X25519.computeSharedSecret(recipientPrivate, ephemeralPublic)
            val dh2 = X25519.computeSharedSecret(recipientPrivate, senderPublic)
            if (isAllZero(dh1) || isAllZero(dh2)) return null
            val key = deriveKey(dh1, dh2, header, senderPublic, recipientPublic)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(header)
            cipher.doFinal(bytes, HEADER_BYTES, bytes.size - HEADER_BYTES)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: IllegalStateException) {
            null
        }
    }

    private fun deriveKey(dh1: ByteArray, dh2: ByteArray, header: ByteArray, senderPublic: ByteArray, recipientPublic: ByteArray): ByteArray {
        val salt = MessageDigest.getInstance("SHA-256").digest(header.copyOfRange(0, SALT_INPUT_BYTES))
        return hkdfSha256(dh1 + dh2, salt, INFO_LABEL + senderPublic + recipientPublic, KEY_BYTES)
    }

    /** RFC 5869 HKDF with HMAC-SHA256. */
    internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val extract = Mac.getInstance("HmacSHA256")
        extract.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = extract.doFinal(ikm)
        val expand = Mac.getInstance("HmacSHA256")
        expand.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            expand.update(previous)
            expand.update(info)
            expand.update(counter.toByte())
            previous = expand.doFinal()
            val n = minOf(previous.size, length - offset)
            previous.copyInto(out, offset, 0, n)
            offset += n
            counter++
        }
        return out
    }

    private fun isAllZero(bytes: ByteArray): Boolean = bytes.all { it == 0.toByte() }
}
