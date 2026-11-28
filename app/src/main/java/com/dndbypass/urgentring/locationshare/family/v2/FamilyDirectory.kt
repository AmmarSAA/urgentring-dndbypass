package com.dndbypass.urgentring.locationshare.family.v2

import android.content.Context
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.locationshare.family.FamilyAlertNotifier
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Contact discovery for Family v2, with a local cache (`family_peers`). Only ever looks up
 * numbers the user chose (their Location sharing list, a number they are adding, the claimed
 * sender of a message): it never uploads the address book. The server answers only "found" plus
 * a public key; a number that isn't verified, blocked the user, or is the user's own looks the same.
 */
class FamilyDirectory private constructor(context: Context) {
    private val app = context.applicationContext
    private val dao = AppDatabase.get(app).familyPeerDao()
    private val backend = BackendClient.get(app)
    private val identity = FamilyIdentity.get(app)

    /** null until loaded. Read synchronously by FamilyPushChannel.availabilityFor. */
    val peers: StateFlow<Map<String, FamilyPeer>?> = dao.observeAll()
        .map<List<FamilyPeer>, Map<String, FamilyPeer>?> { list -> list.associateBy { it.normalizedNumber } }
        .stateIn(AppCoroutineScope.io, SharingStarted.Eagerly, null)

    suspend fun loaded(): Map<String, FamilyPeer> = peers.filterNotNull().first()

    fun cachedNow(number: String): FamilyPeer? = peers.value?.get(number)

    suspend fun find(number: String): FamilyPeer? = dao.find(number)

    /**
     * Looks the numbers up (20 per call), skipping ones cached within [maxAgeMillis] unless
     * [force]. Returns the stored rows for every number asked (cached or fresh). Numbers that
     * aren't E.164 are never sent.
     */
    suspend fun lookup(numbers: Collection<String>, force: Boolean = false, maxAgeMillis: Long = CACHE_MILLIS): Map<String, FamilyPeer> {
        val now = System.currentTimeMillis()
        val wanted = numbers.filter { FamilyPayload.isE164(it) && it != identity.verifiedNumber }.distinct()
        val result = LinkedHashMap<String, FamilyPeer>()
        val toAsk = mutableListOf<String>()
        for (number in wanted) {
            val cached = dao.find(number)
            if (!force && cached != null && cached.lastLookupMillis > 0 && now - cached.lastLookupMillis < maxAgeMillis) {
                result[number] = cached
            } else {
                toAsk += number
            }
        }
        if (toAsk.isEmpty() || !identity.isVerified) {
            toAsk.forEach { n -> dao.find(n)?.let { result[n] = it } }
            return result
        }
        for (chunk in toAsk.chunked(MAX_PER_CALL)) {
            when (val response = backend.familyLookup(chunk)) {
                is ApiResult.Success -> for (r in response.value) {
                    if (r.number !in chunk) continue
                    result[r.number] = store(r.number, r.found, r.keyId, r.publicKey, now)
                }
                is ApiResult.Failure -> {
                    DebugLogger.log(app, "Family v2: lookup failed (${response.error.detail()})")
                    chunk.forEach { n -> dao.find(n)?.let { result[n] = it } }
                }
            }
        }
        return result
    }

    /** The peer for sending: fresh cache, else a lookup that gives up after [timeoutMs] (then the cache). */
    suspend fun peerFor(number: String, maxAgeMillis: Long = CACHE_MILLIS, timeoutMs: Long = SEND_LOOKUP_TIMEOUT_MS): FamilyPeer? {
        val cached = dao.find(number)
        val now = System.currentTimeMillis()
        if (cached != null && cached.lastLookupMillis > 0 && now - cached.lastLookupMillis < maxAgeMillis) return cached
        return withTimeoutOrNull(timeoutMs) { lookup(listOf(number), force = true)[number] } ?: cached
    }

    /**
     * For a received message whose envelope is from [senderKeyId] and claims to be from
     * [number]: the server's sender check, which is free and bound to a message that install
     * really sent us, so a stranger can't use up our lookups by claiming other numbers. Returns
     * [senderKeyId] when [number] is that sender's verified number, else null. Only a positive
     * answer is stored (a "no" means "not this sender", not "not an app user").
     */
    suspend fun verifySender(number: String, senderKeyId: String): String? {
        if (!FamilyPayload.isE164(number) || number == identity.verifiedNumber || !identity.isVerified) return null
        return when (val response = backend.familyLookup(listOf(number), senderKeyId)) {
            is ApiResult.Success -> {
                val r = response.value.firstOrNull { it.number == number } ?: return null
                if (!r.found || r.keyId != senderKeyId) return null
                val stored = store(number, r.found, r.keyId, r.publicKey, System.currentTimeMillis())
                stored.keyId.takeIf { stored.isAppUser }
            }
            is ApiResult.Failure -> {
                DebugLogger.log(app, "Family v2: sender check failed (${response.error.detail()})")
                null
            }
        }
    }

    private suspend fun store(number: String, found: Boolean, keyId: String?, publicKey: String?, now: Long): FamilyPeer {
        val old = dao.find(number) ?: FamilyPeer.unknown(number)
        val validKey = publicKey?.let { FamilyEnvelope.unb64(it) }?.takeIf { it.size == FamilyEnvelope.KEY_BYTES }
        val updated = if (found && validKey != null && keyId == FamilyEnvelope.keyIdString(validKey)) {
            val changed = old.pinnedMillis > 0 && old.keyId != null && old.keyId != keyId
            if (changed) DebugLogger.log(app, "Family v2: a family member's security key changed")
            old.copy(
                status = FamilyPeer.STATUS_APP_USER,
                keyId = keyId,
                publicKeyB64 = publicKey,
                pinnedMillis = if (old.pinnedMillis > 0 && !changed) old.pinnedMillis else now,
                keyChangedMillis = if (changed) now else old.keyChangedMillis,
                lastLookupMillis = now
            )
        } else {
            // Not found (or a malformed answer): keep the old pin for change detection, but don't send to it.
            old.copy(status = FamilyPeer.STATUS_NOT_USER, lastLookupMillis = now)
        }
        dao.upsert(updated)
        // Automatic in-app sends to them are paused until the user confirms (FamilyMembers.keyChangeUnconfirmed).
        if (updated.keyChangedMillis == now) runCatching { FamilyAlertNotifier.showKeyChanged(app, number) }
        return updated
    }

    suspend fun setTrust(number: String, trust: String) {
        if (dao.find(number) == null) dao.upsert(FamilyPeer.unknown(number))
        dao.setTrust(number, trust)
    }

    suspend fun clearKeyChanged(number: String) = dao.clearKeyChanged(number)

    companion object {
        const val CACHE_MILLIS = 24 * 60 * 60_000L
        const val SEND_LOOKUP_TIMEOUT_MS = 3_000L
        const val MAX_PER_CALL = 20

        @Volatile private var instance: FamilyDirectory? = null

        fun get(context: Context): FamilyDirectory =
            instance ?: synchronized(this) {
                instance ?: FamilyDirectory(context).also { instance = it }
            }
    }
}
