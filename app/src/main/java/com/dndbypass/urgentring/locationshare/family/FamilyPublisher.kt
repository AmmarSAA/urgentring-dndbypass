package com.dndbypass.urgentring.locationshare.family

import android.content.Context
import com.dndbypass.urgentring.data.FamilyPairing
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.channel.LocationFix
import java.io.IOException

/** Seals a [FamilyMessage] with the pairing's key and posts it to the pairing's ntfy topic. */
object FamilyPublisher {

    /** Throws IOException if the relay can't be reached or refuses the message. */
    suspend fun publish(
        context: Context,
        pairing: FamilyPairing,
        kind: FamilyMessage.Kind,
        location: LocationFix? = null,
        senderName: String? = null
    ) {
        val key = FamilyPairingRepository.keyOf(pairing) ?: throw IOException("pairing key unreadable")
        publish(context, pairing.server, pairing.topic, key, kind, location, senderName)
    }

    suspend fun publish(
        context: Context,
        server: String,
        topic: String,
        key: ByteArray,
        kind: FamilyMessage.Kind,
        location: LocationFix? = null,
        senderName: String? = null
    ) {
        post(server, topic, seal(context, topic, key, kind, location, senderName))
    }

    /**
     * Builds and encrypts the message once. A retry re-posts the same sealed text, so if the
     * first post did reach the relay the receiver sees the same sentAt twice and drops the copy.
     */
    suspend fun seal(
        context: Context,
        topic: String,
        key: ByteArray,
        kind: FamilyMessage.Kind,
        location: LocationFix? = null,
        senderName: String? = null
    ): String {
        val settings = SettingsRepository(context.applicationContext)
        val message = FamilyMessage(
            kind = kind,
            from = settings.familyDeviceId(),
            sentAtMillis = System.currentTimeMillis(),
            senderName = senderName ?: settings.locationSenderNameNow(),
            location = location
        )
        return FamilyCrypto.seal(key, message.encode().toByteArray(Charsets.UTF_8), topic)
    }

    /** Throws IOException if the relay can't be reached or refuses the message. */
    suspend fun post(server: String, topic: String, sealed: String) {
        val code = NtfyClient.publish(server, topic, sealed)
        if (code !in 200..299) throw IOException("HTTP $code")
    }
}
