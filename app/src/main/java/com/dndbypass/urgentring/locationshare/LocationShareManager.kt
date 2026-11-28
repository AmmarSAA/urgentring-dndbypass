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
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.billing.TierRepository
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.channel.ChannelGates
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelRegistry
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.LocationDispatcher
import com.dndbypass.urgentring.locationshare.channel.LocationFix
import com.dndbypass.urgentring.locationshare.channel.LocationMessageFormatter
import com.dndbypass.urgentring.locationshare.channel.MissedCallTarget
import com.dndbypass.urgentring.locationshare.family.FamilyPairingRepository
import com.dndbypass.urgentring.locationshare.family.v2.FamilyDirectory
import com.dndbypass.urgentring.locationshare.family.v2.FamilyIdentity
import com.dndbypass.urgentring.locationshare.family.v2.FamilyMembers
import com.dndbypass.urgentring.screening.CallSource
import com.dndbypass.urgentring.screening.MissKind
import com.dndbypass.urgentring.screening.MissedCallDetector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date
import java.util.Locale

/**
 * Optional feature: when the user misses a call from someone on their location-sharing list,
 * share the user's location with that caller through the channels chosen for that caller:
 *
 * - Automatic channels (family push, automatic text message; server channels later),
 *   run by [LocationDispatcher]. They need "Allow all the time" location (the fix is taken while
 *   the app is in the background), send at most once per missed call and a few times per hour
 *   per caller, and every attempt is shown in the Activity log.
 * - Tap-to-send (the fallback): a "Missed call from X — tap to send your location" notification.
 *   Tapping it opens [ShareLocationActivity], which fills in a message in the user's SMS or
 *   WhatsApp app; the user presses Send. Posted whenever no automatic channel accepted the
 *   location, and also alongside one if the user selected tap-to-send for that caller.
 *
 * Everything is gated on the master switch in the Location sharing screen (off by default,
 * and only possible after the location disclosure was accepted) and on the caller being
 * explicitly selected there. Withheld / unknown numbers and failed caller-ID verification never
 * trigger it, and a waiting call that may have been answered never triggers an automatic send.
 *
 * Missed WhatsApp calls take the same path ([onMissedCall] via AutoLocationWorker) but are only
 * detected for callers with an automatic channel (WhatsAppMissedCallHandler), and only while
 * WhatsApp ring-through and "Also after missed WhatsApp calls" are on.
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
        watchIfEligible(
            PhoneNumberNormalizer.normalize(rawNumber),
            rawNumber,
            verificationFailed,
            subscriptionIdFor(callDetails.accountHandle)
        )
    }

    /** Kept for existing callers; prefer [watchCallIfEligible]. */
    suspend fun watchIfEligible(normalizedNumber: String?) {
        watchIfEligible(normalizedNumber, null, false, null)
    }

    /**
     * Called for EVERY screened call (eligible or not), when it starts screening. A new call always
     * ends any older watch so a later miss can't be attributed to an earlier caller. Starts
     * watching only if this feature applies to the caller.
     */
    suspend fun watchIfEligible(
        normalizedNumber: String?,
        rawNumber: String?,
        callerVerificationFailed: Boolean,
        subscriptionId: Int?
    ) {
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
        val hasAutomatic = ChannelSelector.hasAutomatic(ChannelSetCodec.decode(contact.channels))
        if (!hasAutomatic) {
            // Cheap early exits for prompt-only callers; the real, atomic cooldown claim happens
            // when the prompt is posted. Automatic channels have their own hourly limit.
            val sinceLast = System.currentTimeMillis() - contact.lastSentMillis
            if (sinceLast in 0 until COOLDOWN_MS) {
                DebugLogger.log(context, "LocationShare: $normalizedNumber on cooldown (${sinceLast / 1000}s since last prompt)")
                return
            }
            if (!settings.locationShareSms.first() && !settings.locationShareWhatsApp.first()) return
        }

        val replyNumber = rawNumber?.takeIf { it.isNotBlank() } ?: normalizedNumber
        // Identifies this one call: each channel sends at most once for it.
        val callKey = normalizedNumber + "@" + System.currentTimeMillis()
        val watching = MissedCallDetector(context).watch(rawNumber ?: normalizedNumber) { kind, ringMillis ->
            // The fix and the send can take up to a minute, after the call (and with it the
            // screening binding) is gone; a plain coroutine could be frozen or killed with the
            // cached process. WorkManager keeps the process running (expedited where possible).
            AutoLocationWorker.enqueue(
                context,
                AutoLocationWorker.Input(
                    callKey = callKey,
                    normalizedNumber = normalizedNumber,
                    replyNumber = replyNumber,
                    subscriptionId = subscriptionId,
                    kind = kind,
                    ringMillis = ringMillis,
                    missedAtMillis = System.currentTimeMillis()
                )
            )
        }
        DebugLogger.log(context, "LocationShare: watching call from $normalizedNumber for a miss, watching=$watching")
    }

    /** Runs in [AutoLocationWorker]. Safe to run twice for one call (see LocationDispatcher). */
    internal suspend fun onMissedCall(
        normalizedNumber: String,
        replyNumber: String,
        callKey: String,
        subscriptionId: Int?,
        kind: MissKind,
        ringMillis: Long,
        missedAtMillis: Long,
        source: CallSource = CallSource.SIM
    ) {
        try {
            // The user may have switched this off, removed the caller or changed channels while
            // the phone was ringing — re-check everything now.
            if (!settings.locationShareEnabledNow()) return
            val contact = database.locationShareContactDao().find(normalizedNumber)
            if (contact == null) {
                DebugLogger.log(context, "LocationShare: $normalizedNumber was removed from the list — nothing shared")
                return
            }
            // Family push availability depends on the pairing list; make sure it is loaded.
            FamilyPairingRepository.get(context).current()
            val selected = ChannelSetCodec.decode(contact.channels)
            if (LocationChannelType.FAMILY_PUSH in selected) refreshFamilyDirectory(normalizedNumber)
            // Server channels depend on the plan: if the cached tier is old (or just expired and
            // may have renewed), ask the server quickly before deciding. Never holds things up long.
            val fallbackSetting = settings.familyWhatsAppFallback.first()
            val mayFallBack = fallbackSetting && LocationChannelType.FAMILY_PUSH in selected
            if (selected.any { it in SERVER_CHANNELS } || mayFallBack) {
                withTimeoutOrNull(TIER_REFRESH_TIMEOUT_MS) { runCatching { TierRepository.get(context).refreshIfStale() } }
            }
            val availability = { type: LocationChannelType -> LocationChannelRegistry.availability(context, type, normalizedNumber) }
            val hasBackgroundLocation = LocationFetcher.hasBackgroundLocationPermission(context)
            val consentCurrent = settings.locationDisclosureAcceptedNow()
            val noticeVisible = autoNoticesAllowed(context)
            val delayMillis = System.currentTimeMillis() - missedAtMillis
            val plan = ChannelSelector.plan(
                selected = selected,
                gate = ChannelGates.current,
                availability = availability,
                hasBackgroundLocation = hasBackgroundLocation,
                uncertainMiss = kind.uncertain,
                consentCurrent = consentCurrent,
                ringMillis = ringMillis,
                autoNoticeVisible = noticeVisible,
                delayMillis = delayMillis
            )
            // "If they don't have Urgent Ring, WhatsApp them instead": only when the directory says
            // so (never after an in-app send failed, or for a former app user / unconfirmed key),
            // and under the same checks as any automatic send.
            val identityVerified = FamilyIdentity.get(context).isVerified
            val peer = if (LocationChannelType.FAMILY_PUSH in selected) FamilyDirectory.get(context).find(normalizedNumber) else null
            val peerKnownNotAppUser = LocationChannelType.FAMILY_PUSH in selected && FamilyMembers.knownNotAppUser(
                qrPaired = FamilyPairingRepository.get(context).isPairedNow(normalizedNumber),
                verified = identityVerified,
                peer = peer
            )
            if (FamilyMembers.keyChangeUnconfirmed(peer) && !FamilyPairingRepository.get(context).isPairedNow(normalizedNumber)) {
                DebugLogger.log(context, "LocationShare: not sent in the app — security key changed and not confirmed yet")
            }
            val earlyFallback = ChannelSelector.fallbackPlan(
                plan = plan,
                selected = selected,
                accepted = emptyList(),
                fallbackSetting = fallbackSetting,
                peerKnownNotAppUser = peerKnownNotAppUser,
                gate = ChannelGates.current,
                availability = availability,
                hasBackgroundLocation = hasBackgroundLocation,
                uncertainMiss = kind.uncertain,
                consentCurrent = consentCurrent,
                ringMillis = ringMillis,
                autoNoticeVisible = noticeVisible,
                delayMillis = System.currentTimeMillis() - missedAtMillis
            )
            val target = MissedCallTarget(callKey, normalizedNumber, replyNumber, contact.displayName, subscriptionId)
            val dispatcher = LocationDispatcher(context)
            if (plan.skipped.isNotEmpty()) {
                DebugLogger.log(context, "LocationShare: automatic channels skipped ${plan.skipped}")
                dispatcher.recordSkipped(target, plan.skipped)
            }
            var location: Location? = null
            var accepted = emptyList<LocationChannelType>()
            var fallbackRan = false
            if (plan.automatic.isNotEmpty() || earlyFallback != null) {
                location = withTimeoutOrNull(AUTO_FIX_TIMEOUT_MS) { LocationFetcher.currentLocation(context) }
                if (location == null) {
                    DebugLogger.log(context, "LocationShare: no location fix — automatic sends skipped, using the prompt")
                    dispatcher.recordNoLocation(target, plan)
                    earlyFallback?.let { dispatcher.recordNoLocation(target, it) }
                } else {
                    val fix = location.toFix()
                    val senderName = settings.locationSenderNameNow()
                    val message = buildAutoMessage(context, senderName, fix)
                    accepted = dispatcher.dispatch(plan, target, senderName, fix, message)
                    DebugLogger.log(context, "LocationShare: automatic channels accepted=${accepted.map { it.storageKey }}")
                    // A failed in-app send (outage, rate limit) never switches to WhatsApp: the
                    // tap-to-send prompt below is used instead.
                    val fallback = earlyFallback
                    if (fallback != null) {
                        fallbackRan = true
                        DebugLogger.log(context, "LocationShare: not reachable in the Urgent Ring app — sending by WhatsApp instead")
                        accepted = accepted + dispatcher.dispatch(fallback, target, senderName, fix, message)
                    }
                }
            }

            if (ChannelSelector.shouldPostPrompt(plan, accepted.isNotEmpty())) {
                val automaticFailed = (plan.automatic.isNotEmpty() || fallbackRan) && accepted.isEmpty()
                postPromptIfAllowed(contact, replyNumber, location, automaticFailed, source)
            }
        } catch (e: Exception) {
            DebugLogger.log(context, "LocationShare ERROR ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * "Urgent Ring app" for a caller who isn't QR-paired: whether they are a verified Urgent Ring
     * user comes from the directory cache (24 h), refreshed here with a short budget so the
     * channel's availability is current. Only this one number is looked up.
     */
    private suspend fun refreshFamilyDirectory(normalizedNumber: String) {
        val identity = FamilyIdentity.get(context)
        if (!identity.isVerified || FamilyPairingRepository.get(context).isPairedNow(normalizedNumber)) return
        val directory = FamilyDirectory.get(context)
        withTimeoutOrNull(FAMILY_LOOKUP_TIMEOUT_MS) {
            runCatching {
                directory.loaded()
                val peer = directory.peerFor(normalizedNumber)
                // The StateFlow behind availabilityFor follows the table; wait until it has this row.
                if (peer != null) directory.peers.first { it?.get(normalizedNumber) == peer }
            }
        }
    }

    /**
     * Posts the tap-to-send prompt after an automatic send failed later on (the SMS was not sent
     * or not delivered). The location is looked up again when the user taps it.
     */
    suspend fun postFallbackPrompt(normalizedNumber: String, replyNumber: String) {
        try {
            if (!settings.locationShareEnabledNow()) return
            val contact = database.locationShareContactDao().find(normalizedNumber) ?: return
            postPromptIfAllowed(contact, replyNumber, location = null, automaticFailed = true)
        } catch (e: Exception) {
            DebugLogger.log(context, "LocationShare fallback ERROR ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * Tells the user their location was sent automatically (once the SMS was sent / the push was
     * accepted / the server sent it). [textRes] overrides the SMS / family wording (server channels).
     */
    fun notifyAutoSent(
        normalizedNumber: String,
        displayName: String?,
        viaFamilyPush: Boolean = false,
        @StringRes textRes: Int? = null
    ) {
        val name = displayName ?: normalizedNumber
        val text = textRes ?: if (viaFamilyPush) R.string.location_auto_sent_text_family else R.string.location_auto_sent_text_sms
        val publicVersion = NotificationCompat.Builder(context, AUTO_SEND_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.location_auto_sent_public_title))
            .build()
        val notification = NotificationCompat.Builder(context, AUTO_SEND_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.location_auto_sent_title, name))
            .setContentText(context.getString(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .build()
        runCatching { notificationManager.notify(autoSentNotificationId(normalizedNumber), notification) }
            .onFailure { DebugLogger.log(context, "LocationShare: sent notice FAILED ${it.javaClass.simpleName}") }
    }

    private suspend fun postPromptIfAllowed(
        contact: LocationShareContact,
        replyNumber: String,
        location: Location?,
        automaticFailed: Boolean,
        source: CallSource = CallSource.SIM
    ) {
        val normalizedNumber = contact.normalizedNumber
        val sms = settings.locationShareSms.first()
        val whatsApp = settings.locationShareWhatsApp.first()
        if (!sms && !whatsApp) {
            DebugLogger.log(context, "LocationShare: no SMS/WhatsApp composer chosen — no prompt for $normalizedNumber")
            return
        }
        if (!promptsAllowed(context)) {
            // Not counted as sent, so the next missed call can try again once fixed.
            DebugLogger.log(context, "LocationShare: notifications are blocked — prompt for $normalizedNumber NOT posted")
            return
        }
        val dao = database.locationShareContactDao()
        if (dao.tryClaimSend(normalizedNumber, System.currentTimeMillis(), COOLDOWN_MS) != 1) {
            DebugLogger.log(context, "LocationShare: $normalizedNumber on cooldown or removed — no prompt")
            return
        }

        val posted = postPrompt(contact, replyNumber, sms, whatsApp, location, automaticFailed, source)
        if (!posted) {
            // Give the cooldown slot back: nothing reached the user.
            dao.markSent(normalizedNumber, contact.lastSentMillis)
            return
        }

        // With "Allow all the time", look the position up now so the message is ready on tap.
        if (location == null && LocationFetcher.hasBackgroundLocationPermission(context)) {
            val fix = withTimeoutOrNull(PREFETCH_TIMEOUT_MS) { LocationFetcher.currentLocation(context) }
            val id = notificationId(normalizedNumber)
            val stillShowing = runCatching { notificationManager.activeNotifications.any { it.id == id } }
                .getOrDefault(false)
            if (fix != null && stillShowing) {
                postPrompt(contact, replyNumber, sms, whatsApp, fix, automaticFailed, source)
                DebugLogger.log(context, "LocationShare: location ready in prompt for $normalizedNumber")
            } else if (fix == null) {
                DebugLogger.log(context, "LocationShare: no location fix at miss time — will look it up on tap")
            }
        }
    }

    private fun postPrompt(
        contact: LocationShareContact,
        replyNumber: String,
        sms: Boolean,
        whatsApp: Boolean,
        location: Location?,
        automaticFailed: Boolean,
        source: CallSource
    ): Boolean {
        val id = notificationId(contact.normalizedNumber)
        val name = label(contact)
        val whatsAppCall = source == CallSource.WHATSAPP
        // After a missed WhatsApp call, answering on WhatsApp comes first when it is offered.
        val primaryChannel = when {
            whatsAppCall && whatsApp -> ShareLocationActivity.CHANNEL_WHATSAPP
            sms -> ShareLocationActivity.CHANNEL_SMS
            else -> ShareLocationActivity.CHANNEL_WHATSAPP
        }
        val primaryIntent = sharePendingIntent(id, primaryChannel, contact, replyNumber, location)

        val text = when {
            automaticFailed -> R.string.location_prompt_text_auto_failed
            sms && whatsApp -> R.string.location_prompt_text_both
            else -> R.string.location_prompt_text
        }
        val builder = NotificationCompat.Builder(context, PROMPT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(
                context.getString(if (whatsAppCall) R.string.location_prompt_title_whatsapp else R.string.location_prompt_title, name)
            )
            .setContentText(context.getString(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(primaryIntent)
        if (sms) {
            builder.addAction(
                0,
                context.getString(R.string.location_prompt_action_sms),
                if (primaryChannel == ShareLocationActivity.CHANNEL_SMS) primaryIntent
                else sharePendingIntent(id, ShareLocationActivity.CHANNEL_SMS, contact, replyNumber, location)
            )
        }
        if (whatsApp) {
            builder.addAction(
                0,
                context.getString(R.string.location_prompt_action_whatsapp),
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

    /** SIM the call arrived on (API 30+), so an automatic text replies from the same SIM. */
    private fun subscriptionIdFor(handle: PhoneAccountHandle?): Int? {
        if (handle == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val telephony = context.getSystemService(TelephonyManager::class.java)
            telephony.getSubscriptionId(handle).takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        }.getOrNull()
    }

    private fun label(contact: LocationShareContact) = contact.displayName ?: contact.normalizedNumber

    companion object {
        const val COOLDOWN_MS = 15 * 60_000L
        private const val PREFETCH_TIMEOUT_MS = 12_000L

        // Automatic sends wait a little longer for a fix: nobody is waiting on a screen.
        private const val AUTO_FIX_TIMEOUT_MS = 20_000L
        private const val TIER_REFRESH_TIMEOUT_MS = 5_000L
        private const val FAMILY_LOOKUP_TIMEOUT_MS = 4_000L
        private val SERVER_CHANNELS = setOf(LocationChannelType.WHATSAPP_SERVER, LocationChannelType.TELEGRAM_SERVER)
        private const val PROMPT_CHANNEL = "location_share_prompt"
        private const val AUTO_SEND_CHANNEL = "location_auto_send"

        // Used by the old automatic-SMS flow; removed so it no longer shows in system settings.
        private const val LEGACY_STATUS_CHANNEL = "location_share_status"

        /** Creates the notification channels (idempotent). Must run before posting or checking them. */
        fun ensureChannels(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching {
                manager.createNotificationChannel(
                    NotificationChannel(
                        PROMPT_CHANNEL,
                        context.getString(R.string.location_prompt_channel_name),
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply { description = context.getString(R.string.location_prompt_channel_desc) }
                )
                manager.createNotificationChannel(
                    NotificationChannel(
                        AUTO_SEND_CHANNEL,
                        context.getString(R.string.location_auto_channel_name),
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply { description = context.getString(R.string.location_auto_channel_desc) }
                )
                manager.deleteNotificationChannel(LEGACY_STATUS_CHANNEL)
            }
        }

        /**
         * True if the "Location sent to X" notice can be shown. Automatic sending is skipped
         * otherwise (the prompt is used instead), so a location is never sent without the user
         * seeing it.
         */
        fun autoNoticesAllowed(context: Context): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            ensureChannels(context)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = manager.getNotificationChannel(AUTO_SEND_CHANNEL) ?: return true
            return channel.importance != NotificationManager.IMPORTANCE_NONE
        }

        /** The ongoing notice shown while a send runs as foreground work (Android 11 and lower). */
        internal fun workingNotification(context: Context): android.app.Notification {
            ensureChannels(context)
            return NotificationCompat.Builder(context, AUTO_SEND_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.location_auto_working_title))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .setSilent(true)
                .build()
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

        // Odd ids, so they never collide with a prompt (even ids above).
        private fun autoSentNotificationId(normalizedNumber: String) = notificationId(normalizedNumber) + 1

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

        /** The automatic message ("<name> missed your call. Location: ... Sent automatically by Urgent Ring."). */
        internal fun buildAutoMessage(context: Context, senderName: String, fix: LocationFix): String {
            val formatter = LocationMessageFormatter(
                withAccuracyTemplate = context.getString(R.string.auto_sms_message),
                withoutAccuracyTemplate = context.getString(R.string.auto_sms_message_no_accuracy),
                defaultSenderName = context.getString(R.string.auto_sms_default_sender)
            )
            val time = DateFormat.getTimeFormat(context).format(Date(fix.timeMillis))
            return formatter.format(senderName, fix, time)
        }

        internal fun Location.toFix() = LocationFix(
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = if (hasAccuracy()) accuracy else null,
            timeMillis = time
        )

        /** The tap-to-send pre-filled text. No "sent automatically" footer: the user sends it themselves. */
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
