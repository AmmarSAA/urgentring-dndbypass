package com.dndbypass.urgentring.locationshare

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Build
import android.telecom.Call
import android.telecom.Connection
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.screening.MissedCallDetector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Optional feature: when the user misses a call from someone on their location-sharing list,
 * post a "Missed call from X — tap to send your location" notification. Tapping it opens
 * [ShareLocationActivity], which fills in a message with a Google Maps link in the user's SMS or
 * WhatsApp app. Nothing is ever sent automatically: the user always presses Send themselves.
 *
 * If the user granted "Allow all the time" location, the position is looked up right when the
 * call is missed so the message is ready on tap; otherwise it is looked up on tap.
 *
 * Everything is gated on the master switch in the Location sharing screen (off by default,
 * and only possible after the location disclosure was accepted) and on the caller being
 * explicitly selected there. A per-caller cooldown stops repeated missed calls from producing a
 * stream of prompts. Withheld / unknown numbers never trigger it.
 */
class LocationShareManager(context: Context) {
    private val context = context.applicationContext
    private val database = AppDatabase.get(this.context)
    private val settings = SettingsRepository(this.context)
    private val notificationManager = this.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        ensureChannels(this.context)
    }

    /** Preferred entry point from call screening: also checks caller-ID verification (API 30+). */
    suspend fun watchCallIfEligible(callDetails: Call.Details) {
        // A restricted / unknown presentation is withheld even if the handle carries a number.
        val rawNumber = callDetails.handle?.schemeSpecificPart
            ?.takeIf { callDetails.handlePresentation == TelecomManager.PRESENTATION_ALLOWED }
        val verificationFailed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            callDetails.callerNumberVerificationStatus == Connection.VERIFICATION_STATUS_FAILED
        watchIfEligible(PhoneNumberNormalizer.normalize(rawNumber), rawNumber, verificationFailed)
    }

    /** Kept for existing callers; prefer [watchCallIfEligible]. */
    suspend fun watchIfEligible(normalizedNumber: String?) {
        watchIfEligible(normalizedNumber, null, false)
    }

    /**
     * Called for EVERY screened call (eligible or not), when it starts screening. A new call always
     * ends any older watch so a later miss can't be attributed to an earlier caller. Starts
     * watching only if this feature applies to the caller.
     */
    suspend fun watchIfEligible(normalizedNumber: String?, rawNumber: String?, callerVerificationFailed: Boolean) {
        if (MissedCallDetector.cancelActive()) {
            DebugLogger.log(context, "LocationShare: previous watch ended by a new incoming call")
        }
        // Withheld / private / unknown numbers can never be a selected contact.
        if (normalizedNumber == null) return
        if (!settings.locationShareEnabledNow()) return
        if (callerVerificationFailed) {
            DebugLogger.log(context, "LocationShare: caller ID verification FAILED for $normalizedNumber — skipped")
            return
        }

        val contact = database.locationShareContactDao().find(normalizedNumber) ?: return
        // Cheap early exit only; the real, atomic cooldown claim happens when the prompt is posted.
        val sinceLast = System.currentTimeMillis() - contact.lastSentMillis
        if (sinceLast in 0 until COOLDOWN_MS) {
            DebugLogger.log(context, "LocationShare: $normalizedNumber on cooldown (${sinceLast / 1000}s since last prompt)")
            return
        }
        if (!settings.locationShareSms.first() && !settings.locationShareWhatsApp.first()) return

        val replyNumber = rawNumber?.takeIf { it.isNotBlank() } ?: normalizedNumber
        val watching = MissedCallDetector(context).watch(rawNumber ?: normalizedNumber) {
            AppCoroutineScope.io.launch { onMissedCall(normalizedNumber, replyNumber) }
        }
        DebugLogger.log(context, "LocationShare: watching call from $normalizedNumber for a miss, watching=$watching")
    }

    private suspend fun onMissedCall(normalizedNumber: String, replyNumber: String) {
        try {
            // The user may have switched this off, removed the caller or changed channels while
            // the phone was ringing — re-check everything now.
            if (!settings.locationShareEnabledNow()) return
            val dao = database.locationShareContactDao()
            val contact = dao.find(normalizedNumber)
            if (contact == null) {
                DebugLogger.log(context, "LocationShare: $normalizedNumber was removed from the list — no prompt")
                return
            }
            val sms = settings.locationShareSms.first()
            val whatsApp = settings.locationShareWhatsApp.first()
            if (!sms && !whatsApp) return

            if (!promptsAllowed(context)) {
                // Not counted as sent, so the next missed call can try again once fixed.
                DebugLogger.log(context, "LocationShare: notifications are blocked — prompt for $normalizedNumber NOT posted")
                return
            }
            val now = System.currentTimeMillis()
            if (dao.tryClaimSend(normalizedNumber, now, COOLDOWN_MS) != 1) {
                DebugLogger.log(context, "LocationShare: $normalizedNumber on cooldown or removed — no prompt")
                return
            }

            val posted = postPrompt(contact, replyNumber, sms, whatsApp, location = null)
            if (!posted) {
                // Give the cooldown slot back: nothing reached the user.
                dao.markSent(normalizedNumber, contact.lastSentMillis)
                return
            }

            // With "Allow all the time", look the position up now so the message is ready on tap.
            if (LocationFetcher.hasBackgroundLocationPermission(context)) {
                val location = withTimeoutOrNull(PREFETCH_TIMEOUT_MS) { LocationFetcher.currentLocation(context) }
                val id = notificationId(contact.normalizedNumber)
                val stillShowing = runCatching { notificationManager.activeNotifications.any { it.id == id } }
                    .getOrDefault(false)
                if (location != null && stillShowing) {
                    postPrompt(contact, replyNumber, sms, whatsApp, location)
                    DebugLogger.log(context, "LocationShare: location ready in prompt for $normalizedNumber")
                } else if (location == null) {
                    DebugLogger.log(context, "LocationShare: no location fix at miss time — will look it up on tap")
                }
            }
        } catch (e: Exception) {
            DebugLogger.log(context, "LocationShare ERROR ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun postPrompt(
        contact: LocationShareContact,
        replyNumber: String,
        sms: Boolean,
        whatsApp: Boolean,
        location: Location?
    ): Boolean {
        val id = notificationId(contact.normalizedNumber)
        val name = label(contact)
        val primaryChannel = if (sms) ShareLocationActivity.CHANNEL_SMS else ShareLocationActivity.CHANNEL_WHATSAPP
        val primaryIntent = sharePendingIntent(id, primaryChannel, contact, replyNumber, location)

        val builder = NotificationCompat.Builder(context, PROMPT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Missed call from $name")
            .setContentText(
                if (sms && whatsApp) "Tap to send your location by text or WhatsApp" else "Tap to send your location"
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(primaryIntent)
        if (sms) {
            builder.addAction(
                0,
                "Text location",
                if (primaryChannel == ShareLocationActivity.CHANNEL_SMS) primaryIntent
                else sharePendingIntent(id, ShareLocationActivity.CHANNEL_SMS, contact, replyNumber, location)
            )
        }
        if (whatsApp) {
            builder.addAction(
                0,
                "Send on WhatsApp",
                if (primaryChannel == ShareLocationActivity.CHANNEL_WHATSAPP) primaryIntent
                else sharePendingIntent(id, ShareLocationActivity.CHANNEL_WHATSAPP, contact, replyNumber, location)
            )
        }
        return runCatching {
            notificationManager.notify(id, builder.build())
        }.onSuccess {
            DebugLogger.log(context, "LocationShare: prompt posted for ${contact.normalizedNumber}")
        }.onFailure {
            DebugLogger.log(context, "LocationShare: prompt FAILED ${it.javaClass.simpleName}: ${it.message}")
        }.isSuccess
    }

    private fun sharePendingIntent(
        notificationId: Int,
        channel: String,
        contact: LocationShareContact,
        replyNumber: String,
        location: Location?
    ): PendingIntent {
        val intent = Intent(context, ShareLocationActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(ShareLocationActivity.EXTRA_CHANNEL, channel)
            putExtra(ShareLocationActivity.EXTRA_NUMBER, contact.normalizedNumber)
            putExtra(ShareLocationActivity.EXTRA_REPLY_NUMBER, replyNumber)
            putExtra(ShareLocationActivity.EXTRA_NAME, label(contact))
            putExtra(ShareLocationActivity.EXTRA_NOTIFICATION_ID, notificationId)
            if (location != null) {
                putExtra(ShareLocationActivity.EXTRA_LATITUDE, location.latitude)
                putExtra(ShareLocationActivity.EXTRA_LONGITUDE, location.longitude)
                putExtra(ShareLocationActivity.EXTRA_ACCURACY, if (location.hasAccuracy()) location.accuracy else -1f)
                putExtra(ShareLocationActivity.EXTRA_FIX_TIME, location.time)
            }
        }
        // Distinct request codes per channel: PendingIntent identity ignores extras.
        val requestCode = notificationId * 2 + if (channel == ShareLocationActivity.CHANNEL_SMS) 0 else 1
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun label(contact: LocationShareContact) = contact.displayName ?: contact.normalizedNumber

    companion object {
        const val COOLDOWN_MS = 15 * 60_000L
        private const val PREFETCH_TIMEOUT_MS = 12_000L
        private const val PROMPT_CHANNEL = "location_share_prompt"

        // Used by the old automatic-SMS flow; removed so it no longer shows in system settings.
        private const val LEGACY_STATUS_CHANNEL = "location_share_status"

        /** Creates the prompt channel (idempotent). Must run before posting or checking it. */
        fun ensureChannels(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching {
                manager.createNotificationChannel(
                    NotificationChannel(PROMPT_CHANNEL, "Missed-call location prompts", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "After a missed call from a selected caller, tap to send them your location"
                    }
                )
                manager.deleteNotificationChannel(LEGACY_STATUS_CHANNEL)
            }
        }

        /** True if the missed-call prompt can actually be shown (app notifications and its channel are on). */
        fun promptsAllowed(context: Context): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            ensureChannels(context)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = manager.getNotificationChannel(PROMPT_CHANNEL) ?: return true
            return channel.importance != NotificationManager.IMPORTANCE_NONE
        }

        internal fun notificationId(normalizedNumber: String) = 2000 + (normalizedNumber.hashCode() and 0x3FFF) * 2

        /** Removes a prompt already posted for [normalizedNumber] (e.g. the caller was removed). */
        fun cancelPrompt(context: Context, normalizedNumber: String) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { manager.cancel(notificationId(normalizedNumber)) }
        }

        /** Removes every prompt still showing (consent withdrawn or the feature switched off). */
        fun cancelAllPrompts(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching {
                manager.activeNotifications
                    .filter { it.notification.channelId == PROMPT_CHANNEL }
                    .forEach { manager.cancel(it.tag, it.id) }
            }
        }

        /** The pre-filled text. No "sent automatically" footer: the user always sends it themselves. */
        internal fun buildMessage(location: Location?): String {
            if (location == null) return "Sorry I missed your call. I'll get back to you soon."
            val link = String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", location.latitude, location.longitude)
            val accuracy = if (location.hasAccuracy()) " (accuracy about ${location.accuracy.toInt()} m)" else ""
            val ageMinutes = (System.currentTimeMillis() - location.time) / 60_000
            val age = if (ageMinutes >= 2) " as of $ageMinutes min ago" else ""
            return "Sorry I missed your call. My location$age: $link$accuracy"
        }
    }
}
