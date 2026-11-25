package com.dndbypass.urgentring.locationshare

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.screening.MissKind
import kotlinx.coroutines.launch

/**
 * Handles one missed call from a location-sharing contact: the location fix (up to 20 s), the
 * automatic sends (SMS, family push, and WhatsApp / Telegram through the Urgent Ring server, each
 * with its own retries) and the tap-to-send prompt. Runs as expedited
 * work so Android keeps the process alive after the call ended (a plain coroutine in a cached
 * process can be frozen within seconds and finish hours later, or never).
 *
 * One unique work per missed call (KEEP), and each channel sends at most once per call (the
 * log's unique (callKey, channel) index), so a retried or duplicated run can't send twice. A run
 * that only starts long after the miss doesn't send automatically ([ChannelSelector.MAX_DELAY_MILLIS]).
 */
class AutoLocationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    data class Input(
        val callKey: String,
        val normalizedNumber: String,
        val replyNumber: String,
        val subscriptionId: Int?,
        val kind: MissKind,
        val ringMillis: Long,
        val missedAtMillis: Long
    ) {
        fun toData(): Data = workDataOf(
            KEY_CALL to callKey,
            KEY_NUMBER to normalizedNumber,
            KEY_REPLY to replyNumber,
            KEY_SUB to (subscriptionId ?: NO_SUBSCRIPTION),
            KEY_KIND to kind.name,
            KEY_RING to ringMillis,
            KEY_MISSED_AT to missedAtMillis
        )

        companion object {
            fun from(data: Data): Input? {
                val callKey = data.getString(KEY_CALL) ?: return null
                val number = data.getString(KEY_NUMBER) ?: return null
                val kind = runCatching { MissKind.valueOf(data.getString(KEY_KIND).orEmpty()) }.getOrNull() ?: return null
                return Input(
                    callKey = callKey,
                    normalizedNumber = number,
                    replyNumber = data.getString(KEY_REPLY) ?: number,
                    subscriptionId = data.getInt(KEY_SUB, NO_SUBSCRIPTION).takeIf { it != NO_SUBSCRIPTION },
                    kind = kind,
                    ringMillis = data.getLong(KEY_RING, 0L),
                    missedAtMillis = data.getLong(KEY_MISSED_AT, 0L)
                )
            }
        }
    }

    override suspend fun doWork(): Result {
        val input = Input.from(inputData) ?: return Result.failure()
        LocationShareManager(applicationContext).onMissedCall(
            input.normalizedNumber,
            input.replyNumber,
            input.callKey,
            input.subscriptionId,
            input.kind,
            input.ringMillis,
            input.missedAtMillis
        )
        return Result.success()
    }

    /** Only used on Android 11 and lower, where expedited work runs as a foreground service. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = LocationShareManager.workingNotification(applicationContext)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(WORKING_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE)
        } else {
            ForegroundInfo(WORKING_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val KEY_CALL = "call_key"
        private const val KEY_NUMBER = "number"
        private const val KEY_REPLY = "reply_number"
        private const val KEY_SUB = "subscription_id"
        private const val KEY_KIND = "kind"
        private const val KEY_RING = "ring_millis"
        private const val KEY_MISSED_AT = "missed_at"
        private const val NO_SUBSCRIPTION = Int.MIN_VALUE
        private const val WORKING_NOTIFICATION_ID = 4998

        fun enqueue(context: Context, input: Input) {
            val app = context.applicationContext
            try {
                val request = OneTimeWorkRequestBuilder<AutoLocationWorker>()
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setInputData(input.toData())
                    .build()
                WorkManager.getInstance(app)
                    .enqueueUniqueWork("auto_location:" + input.callKey, ExistingWorkPolicy.KEEP, request)
            } catch (e: Exception) {
                // WorkManager unavailable (should not happen): do it here, best effort.
                DebugLogger.log(app, "LocationShare: work not queued (${e.javaClass.simpleName}); running inline")
                AppCoroutineScope.io.launch {
                    LocationShareManager(app).onMissedCall(
                        input.normalizedNumber,
                        input.replyNumber,
                        input.callKey,
                        input.subscriptionId,
                        input.kind,
                        input.ringMillis,
                        input.missedAtMillis
                    )
                }
            }
        }
    }
}
