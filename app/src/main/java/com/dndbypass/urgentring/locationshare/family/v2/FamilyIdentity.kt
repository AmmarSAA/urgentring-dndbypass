package com.dndbypass.urgentring.locationshare.family.v2

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.dndbypass.urgentring.backend.FamilyInbox
import com.dndbypass.urgentring.backend.FamilyMe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where this install is with its verified number (Family v2). */
sealed interface IdentityState {
    /** [moved]: this install's number was verified on another phone since. */
    data class NotVerified(val moved: Boolean = false) : IdentityState

    /** A code was sent to [number]; [verificationId] confirms it until [expiresAtMillis]. */
    data class Pending(
        val number: String,
        val verificationId: String,
        val expiresAtMillis: Long,
        val resendAtMillis: Long,
        val deliveredVia: String?
    ) : IdentityState {
        override fun toString(): String = "Pending(expiresAt=$expiresAtMillis)"
    }

    data class Verified(
        val number: String,
        val numberMasked: String?,
        val keyId: String,
        val inbox: FamilyInbox
    ) : IdentityState {
        override fun toString(): String = "Verified(keyId=$keyId)"
    }
}

/**
 * This install's Family v2 identity: the verified number, the X25519 key pair and the private
 * ntfy inbox topic. The private key is wrapped with an Android Keystore AES-256-GCM key and kept
 * in its own SharedPreferences file (app backup is off), never in DataStore and never logged.
 */
class FamilyIdentity private constructor(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<IdentityState> = _state

    @Volatile private var cachedKeyPair: FamilyEnvelope.KeyPair? = null

    val verified: IdentityState.Verified? get() = _state.value as? IdentityState.Verified
    val isVerified: Boolean get() = verified != null
    val verifiedNumber: String? get() = verified?.number
    val inboxTopic: String? get() = verified?.inbox?.topic

    /** ntfy resume point (Unix seconds) for the inbox topic. */
    var lastInboxSeconds: Long
        get() = prefs.getLong(K_LAST_INBOX, 0L)
        set(value) {
            if (value > prefs.getLong(K_LAST_INBOX, 0L)) prefs.edit().putLong(K_LAST_INBOX, value).apply()
        }

    /** "Receive family alerts" (like a pairing's receiveEnabled): off keeps state but shows nothing. */
    var inboxAlertsEnabled: Boolean
        get() = prefs.getBoolean(K_ALERTS, true)
        set(value) {
            prefs.edit().putBoolean(K_ALERTS, value).apply()
            _alertsFlow.value = value
        }
    private val _alertsFlow = MutableStateFlow(prefs.getBoolean(K_ALERTS, true))
    val inboxAlerts: StateFlow<Boolean> = _alertsFlow

    /** Last time the request lists were synced (poll worker: at most hourly). */
    var lastRequestSyncMillis: Long
        get() = prefs.getLong(K_REQ_SYNC, 0L)
        set(value) = prefs.edit().putLong(K_REQ_SYNC, value).apply()

    /** The identity key pair, or null when not verified (or the Keystore key was lost). */
    fun keyPair(): FamilyEnvelope.KeyPair? {
        if (!isVerified) return null
        cachedKeyPair?.let { return it }
        val wrapped = prefs.getString(K_PRIVATE, null) ?: return null
        val pub = FamilyEnvelope.unb64(prefs.getString(K_PUBLIC, null)) ?: return null
        val priv = runCatching { unwrap(wrapped) }.getOrNull() ?: return null
        if (!FamilyEnvelope.publicFromPrivate(priv).contentEquals(pub)) return null
        return FamilyEnvelope.KeyPair(priv, pub).also { cachedKeyPair = it }
    }

    fun setPending(pending: IdentityState.Pending) {
        // A pending code doesn't replace a verified identity until it is confirmed.
        prefs.edit()
            .putString(K_PENDING_NUMBER, pending.number)
            .putString(K_PENDING_ID, pending.verificationId)
            .putLong(K_PENDING_EXPIRES, pending.expiresAtMillis)
            .putLong(K_PENDING_RESEND, pending.resendAtMillis)
            .putString(K_PENDING_VIA, pending.deliveredVia)
            .apply()
        _pending.value = pending
    }

    private val _pending = MutableStateFlow(loadPending())

    /** A code in flight (also while already verified, when changing number). */
    val pending: StateFlow<IdentityState.Pending?> = _pending

    fun clearPending() {
        prefs.edit().remove(K_PENDING_NUMBER).remove(K_PENDING_ID).remove(K_PENDING_EXPIRES)
            .remove(K_PENDING_RESEND).remove(K_PENDING_VIA).apply()
        _pending.value = null
    }

    /** Saves a confirmed identity: the new key pair, number and inbox. Throws if the Keystore fails. */
    fun saveVerified(number: String, me: FamilyMe, keyPair: FamilyEnvelope.KeyPair) {
        val inbox = me.inbox ?: throw IllegalStateException("no inbox")
        val keyId = me.keyId ?: throw IllegalStateException("no key id")
        val wrapped = wrap(keyPair.privateKey)
        val previousTopic = inboxTopic
        prefs.edit()
            .putString(K_NUMBER, number)
            .putString(K_MASKED, me.numberMasked)
            .putString(K_KEY_ID, keyId)
            .putString(K_PUBLIC, FamilyEnvelope.b64(keyPair.publicKey))
            .putString(K_PRIVATE, wrapped)
            .putString(K_INBOX_SERVER, inbox.server)
            .putString(K_INBOX_TOPIC, inbox.topic)
            .putBoolean(K_MOVED, false)
            .apply {
                // A new topic starts fresh (slightly in the past: the code step may have taken a while).
                if (previousTopic != inbox.topic) putLong(K_LAST_INBOX, System.currentTimeMillis() / 1000 - 60)
            }
            .commit()
        cachedKeyPair = keyPair
        clearPending()
        _state.value = IdentityState.Verified(number, me.numberMasked, keyId, inbox)
    }

    /** Applies GET /v1/family/me: a new inbox (rotated) or "not verified any more". */
    fun applyServerState(me: FamilyMe) {
        val current = verified
        if (!me.verified) {
            if (current != null || me.moved) wipeLocal(moved = me.moved)
            return
        }
        if (current == null) return // Server says verified but the key is gone locally: the user must verify again.
        if (me.keyId != null && me.keyId != current.keyId) {
            // Another key is registered for this install (e.g. a restore): ours can't open its mail.
            wipeLocal(moved = false)
            return
        }
        val inbox = me.inbox ?: return
        if (inbox != current.inbox || me.numberMasked != current.numberMasked) {
            prefs.edit().putString(K_INBOX_SERVER, inbox.server).putString(K_INBOX_TOPIC, inbox.topic)
                .putString(K_MASKED, me.numberMasked).apply()
            _state.value = current.copy(inbox = inbox, numberMasked = me.numberMasked)
        }
    }

    /** Forgets the identity on this phone (the server side is deleted separately). */
    fun wipeLocal(moved: Boolean = false) {
        prefs.edit().clear().putBoolean(K_MOVED, moved).putBoolean(K_ALERTS, inboxAlertsEnabled).commit()
        cachedKeyPair = null
        _pending.value = null
        _state.value = IdentityState.NotVerified(moved)
        runCatching { keyStore().deleteEntry(KEY_ALIAS) }
    }

    private fun load(): IdentityState {
        val number = prefs.getString(K_NUMBER, null)
        val keyId = prefs.getString(K_KEY_ID, null)
        val server = prefs.getString(K_INBOX_SERVER, null)
        val topic = prefs.getString(K_INBOX_TOPIC, null)
        val private = prefs.getString(K_PRIVATE, null)
        if (number == null || keyId == null || server == null || topic == null || private == null) {
            return IdentityState.NotVerified(prefs.getBoolean(K_MOVED, false))
        }
        return IdentityState.Verified(number, prefs.getString(K_MASKED, null), keyId, FamilyInbox(server, topic))
    }

    private fun loadPending(): IdentityState.Pending? {
        val number = prefs.getString(K_PENDING_NUMBER, null) ?: return null
        val id = prefs.getString(K_PENDING_ID, null) ?: return null
        val expires = prefs.getLong(K_PENDING_EXPIRES, 0L)
        if (expires < System.currentTimeMillis()) return null
        return IdentityState.Pending(number, id, expires, prefs.getLong(K_PENDING_RESEND, 0L), prefs.getString(K_PENDING_VIA, null))
    }

    // ---- Keystore wrapping ----------------------------------------------------------------

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun wrappingKey(): SecretKey {
        (keyStore().getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun wrap(privateKey: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val sealed = cipher.doFinal(privateKey)
        return FamilyEnvelope.b64(cipher.iv) + "." + FamilyEnvelope.b64(sealed)
    }

    private fun unwrap(wrapped: String): ByteArray? {
        val parts = wrapped.split('.')
        if (parts.size != 2) return null
        val iv = FamilyEnvelope.unb64(parts[0]) ?: return null
        val sealed = FamilyEnvelope.unb64(parts[1]) ?: return null
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(sealed)
    }

    companion object {
        private const val PREFS = "family_identity"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "urgentring_family_identity"
        private const val K_NUMBER = "number"
        private const val K_MASKED = "number_masked"
        private const val K_KEY_ID = "key_id"
        private const val K_PUBLIC = "public_key"
        private const val K_PRIVATE = "private_key_wrapped"
        private const val K_INBOX_SERVER = "inbox_server"
        private const val K_INBOX_TOPIC = "inbox_topic"
        private const val K_LAST_INBOX = "last_inbox_seconds"
        private const val K_ALERTS = "inbox_alerts"
        private const val K_MOVED = "moved"
        private const val K_REQ_SYNC = "last_request_sync"
        private const val K_PENDING_NUMBER = "pending_number"
        private const val K_PENDING_ID = "pending_id"
        private const val K_PENDING_EXPIRES = "pending_expires"
        private const val K_PENDING_RESEND = "pending_resend"
        private const val K_PENDING_VIA = "pending_via"

        @Volatile private var instance: FamilyIdentity? = null

        fun get(context: Context): FamilyIdentity =
            instance ?: synchronized(this) {
                instance ?: FamilyIdentity(context).also { instance = it }
            }
    }
}
