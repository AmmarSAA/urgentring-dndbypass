package com.dndbypass.urgentring.locationshare.channel

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.dndbypass.urgentring.BuildConfig
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.locationshare.SmsStatusReceiver

/**
 * Sends the location message as a normal text message from the user's own SIM (SEND_SMS).
 * Uses the SIM the call came in on when known, otherwise the default SMS SIM. Whether it was
 * sent and delivered is reported to [SmsStatusReceiver], which updates the Activity log and
 * falls back to the tap-to-send prompt if sending fails.
 */
class SmsLocationChannel : LocationChannel {
    override val type = LocationChannelType.AUTO_SMS

    override fun availability(context: Context): ChannelAvailability = when {
        // Not in release builds until Play approves SEND_SMS (see app/build.gradle.kts).
        !BuildConfig.AUTO_SMS_AVAILABLE -> ChannelAvailability.ComingSoon
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) ->
            ChannelAvailability.NeedsSetup(SetupReason.NO_TELEPHONY)
        !hasSendSmsPermission(context) -> ChannelAvailability.NeedsSetup(SetupReason.SMS_PERMISSION)
        else -> ChannelAvailability.Available
    }

    // SEND_SMS is checked at run time just below (and is only declared in debug builds for now).
    @SuppressLint("MissingPermission")
    override suspend fun send(context: Context, request: LocationSendRequest): SendOutcome {
        if (!BuildConfig.AUTO_SMS_AVAILABLE) return SendOutcome.Failed("automatic SMS not in this build")
        if (!hasSendSmsPermission(context)) return SendOutcome.Failed("SEND_SMS not granted")
        return try {
            val manager = smsManager(context, request.subscriptionId)
            val parts = manager.divideMessage(request.messageText)
            val sentIntents = ArrayList<PendingIntent>(parts.size)
            val deliveryIntents = ArrayList<PendingIntent?>(parts.size)
            parts.indices.forEach { index ->
                sentIntents += statusIntent(context, request, SmsStatusReceiver.KIND_SENT, index, parts.size)
                // One delivery report (for the last part) is enough to know the message arrived.
                deliveryIntents += if (index == parts.lastIndex) {
                    statusIntent(context, request, SmsStatusReceiver.KIND_DELIVERED, index, parts.size)
                } else {
                    null
                }
            }
            if (parts.size == 1) {
                manager.sendTextMessage(request.replyNumber, null, parts[0], sentIntents[0], deliveryIntents[0])
            } else {
                manager.sendMultipartTextMessage(request.replyNumber, null, parts, sentIntents, deliveryIntents)
            }
            DebugLogger.log(context, "AutoSms: queued ${parts.size} part(s) to ${request.normalizedNumber}")
            SendOutcome.Accepted
        } catch (e: Exception) {
            // SecurityException, IllegalArgumentException (bad number), or a telephony failure.
            DebugLogger.log(context, "AutoSms: send FAILED ${e.javaClass.simpleName}: ${e.message}")
            SendOutcome.Failed(e.javaClass.simpleName)
        }
    }

    private fun statusIntent(
        context: Context,
        request: LocationSendRequest,
        kind: String,
        part: Int,
        partCount: Int
    ): PendingIntent {
        val intent = Intent(context, SmsStatusReceiver::class.java).apply {
            action = SmsStatusReceiver.ACTION_SMS_STATUS
            putExtra(SmsStatusReceiver.EXTRA_KIND, kind)
            putExtra(SmsStatusReceiver.EXTRA_LOG_ID, request.logId)
            putExtra(SmsStatusReceiver.EXTRA_PART, part)
            putExtra(SmsStatusReceiver.EXTRA_PART_COUNT, partCount)
            putExtra(SmsStatusReceiver.EXTRA_NUMBER, request.normalizedNumber)
            putExtra(SmsStatusReceiver.EXTRA_REPLY_NUMBER, request.replyNumber)
        }
        val kindBit = if (kind == SmsStatusReceiver.KIND_SENT) 0 else 1
        val requestCode = ((request.logId and 0xFFFFF) * 64 + part.coerceAtMost(31) * 2 + kindBit).toInt()
        // Mutable so the telephony stack can attach the delivery-report PDU; the intent is
        // explicit (our own non-exported receiver), so nothing else can redirect it.
        val mutability = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutability)
    }

    companion object {
        /** Whether automatic texts exist in this build at all (see app/build.gradle.kts). */
        val availableInBuild: Boolean get() = BuildConfig.AUTO_SMS_AVAILABLE

        fun hasSendSmsPermission(context: Context): Boolean =
            BuildConfig.AUTO_SMS_AVAILABLE && ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

        private fun smsManager(context: Context, subscriptionId: Int?): SmsManager {
            val id = subscriptionId?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                ?: SubscriptionManager.getDefaultSmsSubscriptionId()
            val valid = id != SubscriptionManager.INVALID_SUBSCRIPTION_ID
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val base = context.getSystemService(SmsManager::class.java)
                if (valid) base.createForSubscriptionId(id) else base
            } else {
                @Suppress("DEPRECATION")
                if (valid) SmsManager.getSmsManagerForSubscriptionId(id) else SmsManager.getDefault()
            }
        }
    }
}
