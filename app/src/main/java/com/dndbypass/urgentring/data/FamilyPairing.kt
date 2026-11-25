package com.dndbypass.urgentring.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A family member's phone paired by QR code for family push (see locationshare.family).
 * Both phones share [topic] and [keyBase64]; the key never leaves the two phones (it was in
 * the QR code) and is kept only in the app's private storage (app backup is off).
 *
 * One pairing per phone number: pairing again with the same number replaces the old one.
 */
@Entity(
    tableName = "family_pairings",
    indices = [Index(value = ["peerNormalizedNumber"], unique = true)]
)
data class FamilyPairing(
    /** Random 128-bit ntfy topic, base64url. */
    @PrimaryKey val topic: String,
    /** ntfy server, https, no trailing slash. */
    val server: String,
    /** AES-256 key, base64url. */
    val keyBase64: String,
    /** The name this phone's user gave the family member. */
    val peerName: String,
    /** Their number: a missed call from it sends them this phone's location (if switched on). */
    val peerNormalizedNumber: String,
    val createdMillis: Long,
    /** Show alerts when they miss this phone's call (the listener runs while any pairing has this on). */
    val receiveEnabled: Boolean = true,
    /** False until the other phone confirmed the pairing (its "hello" arrived). */
    val confirmed: Boolean = false,
    /** Server time (Unix seconds) of the newest relay message seen; where the next subscription resumes. */
    val lastReceivedSeconds: Long = 0,
    /** The peer's clock on its newest accepted message; older ones are replays and dropped. */
    val lastPeerSentAtMillis: Long = 0
) {
    // Never print the key.
    override fun toString(): String =
        "FamilyPairing(peer=$peerName, server=$server, receive=$receiveEnabled, confirmed=$confirmed)"
}
