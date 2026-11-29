package com.dndbypass.urgentring.locationshare.family

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.family.v2.FamilyIdentity
import com.dndbypass.urgentring.locationshare.family.v2.FamilyRequests
import com.dndbypass.urgentring.locationshare.family.v2.FamilyVerification
import com.dndbypass.urgentring.screening.WhatsAppCallListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Fallback for when the listener service isn't running or connected: every 15 minutes (with
 * network), fetches messages cached on the relay since the last one seen (`?poll=1&since=`).
 * Messages the service already handled are recognized and skipped.
 */
class FamilyPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Runs even while the service is up: its connection may be in backoff. Duplicates are skipped.
        val repository = FamilyPairingRepository.get(applicationContext)
        val pairings = repository.current()
        val identity = FamilyIdentity.get(applicationContext)
        val inbox = FamilyListener.inboxOf(applicationContext)
        val subscriptions = FamilyListener.subscriptions(pairings, inbox)
        if (subscriptions.isEmpty()) return Result.success()
        // Family v2: refresh the add-request lists at most once an hour (hints on the inbox can be missed).
        if (identity.isVerified && System.currentTimeMillis() - identity.lastRequestSyncMillis > REQUEST_SYNC_INTERVAL_MS) {
            runCatching { FamilyVerification.refresh(applicationContext) }
            runCatching { FamilyRequests.sync(applicationContext) }
        }
        var failed = false
        subscriptions.forEach { (server, topics) ->
            val inboxSince = if (inbox != null && inbox.second in topics) {
                identity.lastInboxSeconds.takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000 - INBOX_FIRST_POLL_SECONDS)
            } else {
                null
            }
            val since = (pairings.filter { it.topic in topics }.map { it.lastReceivedSeconds } + listOfNotNull(inboxSince)).minOrNull()
                ?: (System.currentTimeMillis() / 1000)
            try {
                NtfyClient.poll(server, topics, since).forEach { FamilyMessageHandler.handle(applicationContext, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                DebugLogger.log(applicationContext, "Family: poll failed (${e.javaClass.simpleName})")
            }
        }
        return if (failed) Result.retry() else Result.success()
    }

    private companion object {
        const val REQUEST_SYNC_INTERVAL_MS = 60 * 60_000L
        const val INBOX_FIRST_POLL_SECONDS = 12 * 60 * 60L
    }
}

/**
 * Restarts background parts after a reboot or an app update (both are allowed to start a
 * foreground service from the background): the family-push listener, and a rebind of the
 * WhatsApp call listener when WhatsApp ring-through is on (an update or an OEM skin can leave
 * it unbound). The class name stays for the manifest.
 */
class FamilyBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        AppCoroutineScope.io.launch {
            try {
                DebugLogger.log(context.applicationContext, "Boot/update receiver: ${intent.action?.substringAfterLast('.')}")
                WhatsAppCallListener.rebindIfNeeded(
                    context.applicationContext,
                    SettingsRepository(context.applicationContext).whatsAppCallsEnabled.first()
                )
                FamilyListener.sync(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
