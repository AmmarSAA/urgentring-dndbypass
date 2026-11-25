package com.dndbypass.urgentring.locationshare.family

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import kotlinx.coroutines.CancellationException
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
        val subscriptions = FamilyListener.subscriptions(pairings)
        if (subscriptions.isEmpty()) return Result.success()
        var failed = false
        subscriptions.forEach { (server, topics) ->
            val since = pairings.filter { it.topic in topics }.minOfOrNull { it.lastReceivedSeconds }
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
}

/**
 * Restarts the listener after a reboot or an app update (both are allowed to start a
 * foreground service from the background).
 */
class FamilyBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        AppCoroutineScope.io.launch {
            try {
                FamilyListener.sync(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
