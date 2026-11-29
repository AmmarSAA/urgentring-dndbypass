package com.dndbypass.urgentring.locationshare

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsMessage
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.LocationShareStatus
import kotlinx.coroutines.launch

/**
 * Receives the sent / delivered reports for automatic location texts (see SmsLocationChannel),
 * records them in the Activity log, tells the user once the text was sent, and — if it could
 * not be sent or delivered — posts the tap-to-send prompt so the user can send it themselves.
 * Not exported: only our own PendingIntents (fired by the telephony stack) reach it.
 */
class SmsStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SMS_STATUS) return
        val logId = intent.getLongExtra(EXTRA_LOG_ID, -1L)
        if (logId < 0) return
        val kind = intent.getStringExtra(EXTRA_KIND)
        val part = intent.getIntExtra(EXTRA_PART, 0)
        val partCount = intent.getIntExtra(EXTRA_PART_COUNT, 1)
        val number = intent.getStringExtra(EXTRA_NUMBER)
        val replyNumber = intent.getStringExtra(EXTRA_REPLY_NUMBER)
        val result = resultCode
        val delivery = if (kind == KIND_DELIVERED) {
            if (result == Activity.RESULT_OK) deliveryStatus(intent) else SmsDeliveryStatus.Result.FAILED
        } else {
            null
        }

        val appContext = context.applicationContext
        val pending = goAsync()
        AppCoroutineScope.io.launch {
            try {
                handle(appContext, logId, kind, part, partCount, result, delivery, number, replyNumber)
            } catch (e: Exception) {
                DebugLogger.log(appContext, "AutoSms status ERROR ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(
        context: Context,
        logId: Long,
        kind: String?,
        part: Int,
        partCount: Int,
        result: Int,
        delivery: SmsDeliveryStatus.Result?,
        number: String?,
        replyNumber: String?
    ) {
        val dao = AppDatabase.get(context).locationShareLogDao()
        val now = System.currentTimeMillis()
        val manager = LocationShareManager(context)
        when (kind) {
            KIND_SENT -> if (result == Activity.RESULT_OK) {
                if (part < partCount - 1) return
                val changed = dao.transition(
                    logId, listOf(LocationShareStatus.PENDING), LocationShareStatus.SENT, now, null
                )
                if (changed == 1) {
                    DebugLogger.log(context, "AutoSms: sent (log $logId)")
                    dao.find(logId)?.let { manager.notifyAutoSent(it.normalizedNumber, it.displayName) }
                }
            } else {
                val changed = dao.transition(
                    logId,
                    listOf(LocationShareStatus.PENDING, LocationShareStatus.SENT),
                    LocationShareStatus.FAILED,
                    now,
                    "send error $result"
                )
                if (changed == 1) {
                    DebugLogger.log(context, "AutoSms: send FAILED with code $result (log $logId)")
                    if (number != null && replyNumber != null) manager.postFallbackPrompt(number, replyNumber)
                }
            }
            // "SC still trying" report: not delivered yet, not failed. Keep SENT; a later report decides.
            KIND_DELIVERED -> if (delivery == SmsDeliveryStatus.Result.PENDING) {
                DebugLogger.log(context, "AutoSms: delivery pending, carrier still trying (log $logId)")
            } else if (delivery == SmsDeliveryStatus.Result.DELIVERED) {
                dao.transition(
                    logId,
                    listOf(LocationShareStatus.PENDING, LocationShareStatus.SENT),
                    LocationShareStatus.DELIVERED,
                    now,
                    null
                )
            } else {
                val changed = dao.transition(
                    logId,
                    listOf(LocationShareStatus.PENDING, LocationShareStatus.SENT),
                    LocationShareStatus.FAILED,
                    now,
                    "not delivered"
                )
                if (changed == 1) {
                    DebugLogger.log(context, "AutoSms: NOT delivered (log $logId)")
                    if (number != null && replyNumber != null) manager.postFallbackPrompt(number, replyNumber)
                }
            }
        }
    }

    /** Reads the status report PDU when the platform attaches it; no PDU counts as delivered. */
    private fun deliveryStatus(intent: Intent): SmsDeliveryStatus.Result {
        val pdu = intent.getByteArrayExtra("pdu") ?: return SmsDeliveryStatus.Result.DELIVERED
        val format = intent.getStringExtra("format") ?: return SmsDeliveryStatus.Result.DELIVERED
        val status = runCatching { SmsMessage.createFromPdu(pdu, format)?.status }.getOrNull()
            ?: return SmsDeliveryStatus.Result.DELIVERED
        return SmsDeliveryStatus.classify(format, status)
    }

    companion object {
        const val ACTION_SMS_STATUS = "com.dndbypass.urgentring.action.SMS_STATUS"
        const val EXTRA_KIND = "kind"
        const val EXTRA_LOG_ID = "log_id"
        const val EXTRA_PART = "part"
        const val EXTRA_PART_COUNT = "part_count"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_REPLY_NUMBER = "reply_number"
        const val KIND_SENT = "sent"
        const val KIND_DELIVERED = "delivered"
    }
}

/** Pure reading of an SMS status report's TP-Status (3GPP TS 23.040, 9.2.3.15). */
object SmsDeliveryStatus {
    enum class Result { DELIVERED, PENDING, FAILED }

    /**
     * 3GPP: 0x00-0x1F transaction completed (delivered), 0x20-0x3F temporary error with the
     * service centre still trying, 0x40 and above permanent failure (or temporary error with the
     * service centre no longer trying). Other formats (3GPP2) don't use these values: delivered.
     */
    fun classify(format: String?, status: Int): Result {
        if (format != "3gpp") return Result.DELIVERED
        return when {
            status < 0 -> Result.DELIVERED
            status < 0x20 -> Result.DELIVERED
            status < 0x40 -> Result.PENDING
            else -> Result.FAILED
        }
    }
}
