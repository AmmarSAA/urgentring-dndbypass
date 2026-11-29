package com.dndbypass.urgentring.locationshare.family

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import com.dndbypass.urgentring.locationshare.family.v2.FamilyIdentity
import com.dndbypass.urgentring.locationshare.family.v2.IdentityState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Foreground service that keeps ntfy's JSON stream open for the paired topics, so a family
 * member's "couldn't answer your call" location arrives within seconds. It only runs while at
 * least one pairing has alerts on (see [FamilyListener]); it then reads every paired topic,
 * muted ones included (for unpair notices), and shows a silent ongoing notification. Reconnects with exponential backoff (5 s .. 5 min).
 *
 * Android 14+: foregroundServiceType="specialUse" (there is no standard type for "receive
 * messages from a self-hosted push relay"); declared in the manifest with an explanation.
 */
class FamilyListenerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must be called promptly after startForegroundService(), before any slow work.
        if (!goForeground(1)) {
            stopSelf()
            return START_NOT_STICKY
        }
        FamilyListener.setServiceRunning(true)
        if (watchJob?.isActive != true) watchJob = scope.launch { watch() }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        FamilyListener.setServiceRunning(false)
        super.onDestroy()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun watch() {
        val repository = FamilyPairingRepository.get(this)
        val identity = FamilyIdentity.get(this)
        // Pairing rows change on every message (resume point); only reconnect when the set of
        // servers / topics actually changes.
        combine(repository.pairings.filterNotNull(), identity.state, identity.inboxAlerts) { pairings, state, alerts ->
            val inbox = (state as? IdentityState.Verified)?.inbox?.let { it.server to it.topic }
            val inboxOn = inbox != null && alerts
            ListenState(
                FamilyListener.subscriptions(pairings, inbox),
                pairings.count { p -> p.receiveEnabled } + if (inboxOn) 1 else 0
            )
        }
            .distinctUntilChanged()
            .collectLatest { state ->
                val subscriptions = state.subscriptions
                if (subscriptions.isEmpty() || state.alertsOn == 0) {
                    // Muted pairings are still read by the poll worker (unpair notices).
                    DebugLogger.log(this, "Family: no pairing with alerts on — listener stopping")
                    stopSelf()
                    return@collectLatest
                }
                updateNotification(state.alertsOn)
                coroutineScope {
                    subscriptions.forEach { (server, topics) -> launch { connectLoop(server, topics) } }
                }
            }
    }

    private suspend fun connectLoop(server: String, topics: List<String>) {
        val dao = AppDatabase.get(this).familyPairingDao()
        val identity = FamilyIdentity.get(this)
        var backoffMs = MIN_BACKOFF_MS
        while (true) {
            val since = topics.mapNotNull {
                if (it == identity.inboxTopic) identity.lastInboxSeconds.takeIf { s -> s > 0 } else dao.findByTopic(it)?.lastReceivedSeconds
            }.minOrNull()
                ?: (System.currentTimeMillis() / 1000)
            try {
                NtfyClient.stream(
                    server,
                    topics,
                    since,
                    onConnected = {
                        backoffMs = MIN_BACKOFF_MS
                        DebugLogger.log(this, "Family: listening (${topics.size} pairing(s))")
                    }
                ) { event -> FamilyMessageHandler.handle(this, event) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLogger.log(this, "Family: connection lost (${e.javaClass.simpleName}); retry in ${backoffMs / 1000}s")
            }
            delay(backoffMs + Random.nextLong(backoffMs / 4 + 1))
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun goForeground(count: Int): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            FamilyAlertNotifier.LISTENER_NOTIFICATION_ID,
            FamilyAlertNotifier.listenerNotification(this, count),
            type
        )
        true
    } catch (e: Exception) {
        DebugLogger.log(this, "Family: listener could not go foreground (${e.javaClass.simpleName})")
        false
    }

    private fun updateNotification(count: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching {
            manager.notify(FamilyAlertNotifier.LISTENER_NOTIFICATION_ID, FamilyAlertNotifier.listenerNotification(this, count))
        }
    }

    private data class ListenState(val subscriptions: Map<String, List<String>>, val alertsOn: Int)

    companion object {
        private const val MIN_BACKOFF_MS = 5_000L
        private const val MAX_BACKOFF_MS = 5 * 60_000L
    }
}
