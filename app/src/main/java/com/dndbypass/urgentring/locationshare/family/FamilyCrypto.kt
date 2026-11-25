package com.dndbypass.urgentring.locationshare.family

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Crypto for family push. Each pairing has one random AES-256 key, created on the phone that
 * shows the QR code and handed to the other phone inside that QR code (never sent over the
 * network). Every message is sealed with AES-256-GCM under a fresh random 12-byte nonce, with
 * the ntfy topic as associated data, so the relay only ever sees random-looking text.
 *
 * Sealed format: "1." + base64url(nonce || ciphertext || 16-byte tag), no padding.
 *
 * Pure JVM (javax.crypto + java.util.Base64), so it is unit-tested directly.
 */
object FamilyCrypto {
    const val KEY_BYTES = 32
    const val TOPIC_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val VERSION_PREFIX = "1."

    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun newKey(): ByteArray = ByteArray(KEY_BYTES).also { random.nextBytes(it) }

    /** Random 128-bit topic name, base64url (22 chars, valid ntfy topic characters). */
    fun newTopic(): String = encoder.encodeToString(ByteArray(TOPIC_BYTES).also { random.nextBytes(it) })

    /** Short random id (this phone's sender id, message ids). */
    fun newId(bytes: Int = 9): String = encoder.encodeToString(ByteArray(bytes).also { random.nextBytes(it) })

    fun encodeKey(key: ByteArray): String = encoder.encodeToString(key)

    /** Returns null unless [encoded] is base64url for exactly [KEY_BYTES] bytes. */
    fun decodeKey(encoded: String): ByteArray? =
        runCatching { decoder.decode(encoded.trim()) }.getOrNull()?.takeIf { it.size == KEY_BYTES }

    fun seal(key: ByteArray, plaintext: ByteArray, associatedData: String): String {
        require(key.size == KEY_BYTES) { "AES-256 key required" }
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(associatedData.toByteArray(Charsets.UTF_8))
        val sealed = cipher.doFinal(plaintext)
        return VERSION_PREFIX + encoder.encodeToString(nonce + sealed)
    }

    /**
     * Returns the plaintext, or null if [sealed] is malformed, was sealed with another key or
     * topic, or was tampered with. Never throws for bad input.
     */
    fun open(key: ByteArray, sealed: String, associatedData: String): ByteArray? {
        if (key.size != KEY_BYTES) return null
        val text = sealed.trim()
        if (!text.startsWith(VERSION_PREFIX)) return null
        val bytes = runCatching { decoder.decode(text.substring(VERSION_PREFIX.length)) }.getOrNull() ?: return null
        if (bytes.size < NONCE_BYTES + TAG_BITS / 8) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES)
            )
            cipher.updateAAD(associatedData.toByteArray(Charsets.UTF_8))
            cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
