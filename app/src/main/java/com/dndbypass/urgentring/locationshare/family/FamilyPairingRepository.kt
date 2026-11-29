package com.dndbypass.urgentring.locationshare.family

import android.content.Context
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPairing
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Pairings plus the bits of app state that go with them: the family member's entry in the
 * Location sharing list (its "Family push" channel is the per-pair send switch), the master
 * location-sharing switch, and the background listener ([FamilyListener]).
 */
class FamilyPairingRepository private constructor(context: Context) {
    private val context = context.applicationContext
    private val database = AppDatabase.get(this.context)
    private val dao = database.familyPairingDao()
    private val contactDao = database.locationShareContactDao()
    private val settings = SettingsRepository(this.context)

    /** null until loaded from the database. Read synchronously by [FamilyPushChannel.availability]. */
    val pairings: StateFlow<List<FamilyPairing>?> = dao.observeAll()
        .map<List<FamilyPairing>, List<FamilyPairing>?> { it }
        .stateIn(AppCoroutineScope.io, SharingStarted.Eagerly, null)

    /** Waits for the first database load (a missed call can arrive right after process start). */
    suspend fun current(): List<FamilyPairing> = pairings.filterNotNull().first()

    suspend fun forNumber(normalizedNumber: String): FamilyPairing? = dao.findByNumber(normalizedNumber)

    suspend fun forTopic(topic: String): FamilyPairing? = dao.findByTopic(topic)

    /** Synchronous, for availability checks from UI code; may be briefly empty right after start. */
    fun isPairedNow(normalizedNumber: String): Boolean =
        pairings.value.orEmpty().any { it.peerNormalizedNumber == normalizedNumber }

    /**
     * Saves a finished pairing. Pairing is the consent step for family push, so this also turns
     * family push on for that person (adding them to the Location sharing list if needed). It
     * switches the master Location sharing switch on only if no other caller is in the list
     * (the location disclosure must already be accepted).
     */
    suspend fun savePairing(
        invite: PairingInvite,
        peerName: String,
        peerNormalizedNumber: String,
        confirmed: Boolean
    ) {
        dao.upsert(
            FamilyPairing(
                topic = invite.topic,
                server = invite.server,
                keyBase64 = FamilyCrypto.encodeKey(invite.key),
                peerName = peerName,
                peerNormalizedNumber = peerNormalizedNumber,
                createdMillis = System.currentTimeMillis(),
                confirmed = confirmed,
                // Resume a little before now: the other phone may already have said hello.
                lastReceivedSeconds = System.currentTimeMillis() / 1000 - RESUME_SLACK_SECONDS
            )
        )
        // Only switch the master Location sharing switch on when nobody else is in the list:
        // otherwise it would also resume sharing with callers the user had paused (pairing is
        // consent for this one person only). The Family screen then says sharing is off.
        val noOtherCallers = contactDao.count() == 0 ||
            (contactDao.count() == 1 && contactDao.find(peerNormalizedNumber) != null)
        setSendEnabled(peerNormalizedNumber, peerName, true)
        if (noOtherCallers && !settings.locationShareEnabledNow()) settings.setLocationShareEnabled(true)
        DebugLogger.log(context, "Family: paired with $peerNormalizedNumber (confirmed=$confirmed)")
        FamilyListener.sync(context)
    }

    suspend fun markConfirmed(topic: String) = dao.markConfirmed(topic)

    /** The per-pair send switch: whether a missed call from them sends them this phone's location. */
    suspend fun setSendEnabled(normalizedNumber: String, displayName: String?, enabled: Boolean) {
        if (enabled) contactDao.insertOrKeep(normalizedNumber, displayName?.takeIf { it.isNotBlank() })
        val contact = contactDao.find(normalizedNumber) ?: return
        val current = ChannelSetCodec.decode(contact.channels)
        val updated = if (enabled) current + LocationChannelType.FAMILY_PUSH else current - LocationChannelType.FAMILY_PUSH
        // An empty set falls back to tap-to-send (the caller stays in the list).
        contactDao.setChannels(normalizedNumber, ChannelSetCodec.encode(updated))
    }

    suspend fun setReceiveEnabled(topic: String, enabled: Boolean) {
        dao.setReceiveEnabled(topic, enabled)
        FamilyListener.sync(context)
    }

    /**
     * Removes the pairing. When [tellPeer] is set, first tells the other phone (best effort) so
     * it removes the pairing too. Their entry in the Location sharing list stays, without
     * family push.
     */
    suspend fun unpair(pairing: FamilyPairing, tellPeer: Boolean) {
        if (tellPeer) {
            try {
                FamilyPublisher.publish(context, pairing, FamilyMessage.Kind.BYE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLogger.log(context, "Family: unpair notice not sent (${e.javaClass.simpleName})")
            }
        }
        // Contact and notification first, the pairing row last: deleting the row re-emits the
        // pairing list, which restarts (cancels) a listener stream that may be running this.
        setSendEnabled(pairing.peerNormalizedNumber, null, false)
        FamilyAlertNotifier.cancel(context, pairing.topic)
        dao.delete(pairing.topic)
        DebugLogger.log(context, "Family: unpaired ${pairing.peerNormalizedNumber} (told peer=$tellPeer)")
        FamilyListener.sync(context)
    }

    companion object {
        private const val RESUME_SLACK_SECONDS = 120L

        @Volatile private var instance: FamilyPairingRepository? = null

        fun get(context: Context): FamilyPairingRepository =
            instance ?: synchronized(this) {
                instance ?: FamilyPairingRepository(context).also { instance = it }
            }

        fun keyOf(pairing: FamilyPairing): ByteArray? = FamilyCrypto.decodeKey(pairing.keyBase64)
    }
}
