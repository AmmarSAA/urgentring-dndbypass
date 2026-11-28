package com.dndbypass.urgentring.locationshare.family

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPairing
import com.dndbypass.urgentring.locationshare.family.v2.FamilyIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.TimeUnit

/**
 * Keeps the receiving side running while pairings exist. Every pairing's topic is read, even
 * with its alerts muted, because the same topic carries the control messages (the other phone's
 * hello and unpair notice); "Show their location alerts" only decides whether a received
 * location is shown (see [FamilyMessageHandler]).
 *
 * - [FamilyListenerService] holds the ntfy stream (instant alerts) while at least one pairing
 *   has alerts on.
 * - [FamilyPollWorker] polls every 15 minutes while any pairing exists: the fallback when the
 *   service isn't running (Android may refuse to start it from the background, or stop it), and
 *   the only reader of muted pairings when no pairing has alerts on.
 * Both stop when the last pairing is removed.
 */
object FamilyListener {
    private const val POLL_WORK = "family_poll"

    private val _serviceRunning = MutableStateFlow(false)

    /** For the Family screen's status line. */
    val serviceRunning: StateFlow<Boolean> = _serviceRunning

    internal fun setServiceRunning(running: Boolean) {
        _serviceRunning.value = running
    }

    /**
     * Every pairing's topic plus the Family v2 inbox ([inbox] = server to topic, when verified),
     * grouped by relay server (one connection per server).
     */
    fun subscriptions(pairings: List<FamilyPairing>, inbox: Pair<String, String>? = null): Map<String, List<String>> {
        val all = pairings.map { it.server to it.topic } + listOfNotNull(inbox)
        return all.groupBy({ it.first }, { it.second })
            .mapValues { (_, topics) -> topics.distinct().sorted() }
            .toSortedMap()
    }

    /**
     * The always-on connection is only worth its ongoing notification if some alerts are on:
     * a pairing's, or the verified number's ([inboxAlertsOn] = verified and "Receive family alerts" on).
     */
    fun wantsService(pairings: List<FamilyPairing>, inboxAlertsOn: Boolean = false): Boolean =
        inboxAlertsOn || pairings.any { it.receiveEnabled }

    /** The verified inbox as (server, topic), or null. */
    fun inboxOf(context: Context): Pair<String, String>? =
        FamilyIdentity.get(context).verified?.inbox?.let { it.server to it.topic }

    fun inboxAlertsOn(context: Context): Boolean {
        val identity = FamilyIdentity.get(context)
        return identity.isVerified && identity.inboxAlertsEnabled
    }

    /**
     * Starts or stops the listener to match the stored pairings and the verified inbox.
     * [startService] should be false when called from the background where Android doesn't
     * allow starting a foreground service (the poll worker still covers it).
     */
    suspend fun sync(context: Context, startService: Boolean = true) {
        val app = context.applicationContext
        val pairings = FamilyPairingRepository.get(app).current()
        val verified = FamilyIdentity.get(app).isVerified
        val wanted = pairings.isNotEmpty() || verified
        val workManager = runCatching { WorkManager.getInstance(app) }.getOrNull()
        if (wanted) {
            workManager?.enqueueUniquePeriodicWork(
                POLL_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<FamilyPollWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
            )
            if (wantsService(pairings, inboxAlertsOn(app))) {
                if (startService) startService(app)
            } else {
                runCatching { app.stopService(Intent(app, FamilyListenerService::class.java)) }
            }
        } else {
            workManager?.cancelUniqueWork(POLL_WORK)
            runCatching { app.stopService(Intent(app, FamilyListenerService::class.java)) }
        }
    }

    private fun startService(context: Context) {
        try {
            ContextCompat.startForegroundService(context, Intent(context, FamilyListenerService::class.java))
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (Android 12+, app in background) and the like.
            DebugLogger.log(context, "Family: listener not started (${e.javaClass.simpleName}); polling instead")
        }
    }
}
