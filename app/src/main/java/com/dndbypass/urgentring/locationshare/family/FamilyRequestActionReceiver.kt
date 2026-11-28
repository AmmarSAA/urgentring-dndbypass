package com.dndbypass.urgentring.locationshare.family

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.locationshare.family.v2.FamilyOutcome
import com.dndbypass.urgentring.locationshare.family.v2.FamilyRequests
import kotlinx.coroutines.launch

/**
 * Decline / Block on a Family v2 add-request notification, and Block on a quiet location from a
 * verified stranger. Not exported: only this app's own PendingIntents reach it. (Accept opens
 * the app instead; see FamilyAlertNotifier.showRequest.)
 */
class FamilyRequestActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        AppCoroutineScope.io.launch {
            try {
                when (intent.action) {
                    ACTION_DECLINE, ACTION_BLOCK -> {
                        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID) ?: return@launch
                        val outcome = FamilyRequests.decline(app, requestId, block = intent.action == ACTION_BLOCK)
                        if (outcome is FamilyOutcome.Failed) DebugLogger.log(app, "Family v2: request answer failed (${outcome.error?.detail()})")
                    }
                    ACTION_BLOCK_NUMBER -> {
                        val number = intent.getStringExtra(EXTRA_NUMBER) ?: return@launch
                        FamilyAlertNotifier.cancelId(app, intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0))
                        FamilyRequests.blockNumber(app, number)
                        DebugLogger.log(app, "Family v2: sender blocked")
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_ACCEPT = "com.dndbypass.urgentring.family.ACCEPT"
        const val ACTION_DECLINE = "com.dndbypass.urgentring.family.DECLINE"
        const val ACTION_BLOCK = "com.dndbypass.urgentring.family.BLOCK"
        const val ACTION_BLOCK_NUMBER = "com.dndbypass.urgentring.family.BLOCK_NUMBER"
        private const val EXTRA_REQUEST_ID = "request_id"
        private const val EXTRA_NUMBER = "number"
        private const val EXTRA_NOTIFICATION_ID = "notification_id"

        fun intent(context: Context, action: String, requestId: String): Intent =
            Intent(context, FamilyRequestActionReceiver::class.java).setAction(action).putExtra(EXTRA_REQUEST_ID, requestId)

        fun blockNumberIntent(context: Context, number: String, notificationId: Int): Intent =
            Intent(context, FamilyRequestActionReceiver::class.java)
                .setAction(ACTION_BLOCK_NUMBER)
                .putExtra(EXTRA_NUMBER, number)
                .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
    }
}
