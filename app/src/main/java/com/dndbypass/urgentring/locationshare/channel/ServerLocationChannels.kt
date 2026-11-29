package com.dndbypass.urgentring.locationshare.channel

import android.content.Context
import androidx.annotation.StringRes
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.ApiErrorKind
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.backend.RetryPolicy
import com.dndbypass.urgentring.backend.SendRequest
import com.dndbypass.urgentring.backend.ServerChannel
import com.dndbypass.urgentring.backend.retryWithBackoff
import com.dndbypass.urgentring.billing.FeatureGate
import com.dndbypass.urgentring.billing.TierRepository
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.LocationShareStatus
import com.dndbypass.urgentring.locationshare.LocationShareManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.TimeZone

/**
 * A location channel sent by the Urgent Ring server (POST /v1/send). The server writes the
 * message itself ("<name> missed your call. Their location: ... Reply STOP to stop these
 * messages.") and sends it from Urgent Ring's shared WhatsApp numbers (Basic), or for Pro from
 * the user's own linked WhatsApp number or the official WhatsApp Business route first.
 *
 * What leaves the phone for one send: the missed caller's number (WhatsApp only), the sender
 * name, the location fix (coordinates, accuracy, time) and the time zone. Only for callers the
 * user turned the channel on for, and only within the plan ([ChannelGates]).
 */
abstract class ServerLocationChannel(
    final override val type: LocationChannelType,
    private val serverChannel: String,
    @StringRes private val sentNoticeText: Int
) : LocationChannel {

    override fun availability(context: Context): ChannelAvailability {
        // Release builds before the server is deployed: listed nowhere, like other "coming soon" channels.
        if (!BackendConfig.get(context).isConfigured) return ChannelAvailability.ComingSoon
        return setupNeeded(context)?.let { ChannelAvailability.NeedsSetup(it) } ?: ChannelAvailability.Available
    }

    /** Something this channel needs on top of the plan, or null when ready. */
    protected open fun setupNeeded(context: Context): SetupReason? = null

    override suspend fun send(context: Context, request: LocationSendRequest): SendOutcome {
        if (!BackendConfig.get(context).isConfigured) return SendOutcome.Failed("server not configured")
        val senderName = ServerSendLogic.normalizeSenderName(request.senderName)
        if (!ServerSendLogic.isValidSenderName(senderName)) return SendOutcome.Failed("sender_name")
        val to = if (serverChannel == ServerChannel.WHATSAPP) {
            request.normalizedNumber.takeIf { ServerSendLogic.isE164(it) } ?: return SendOutcome.Failed("number_not_e164")
        } else {
            null // Telegram goes to the user's linked chats; the caller's number isn't needed.
        }
        // One overall deadline per channel, so a slow server can't hold back the next channel or
        // the tap-to-send fallback for minutes. (The transport is cancellable, so this holds.)
        var queued = false
        val outcome = withTimeoutOrNull(SEND_DEADLINE_MS) {
            sendWithRetries(context, request, senderName, to, onQueued = { queued = true })
        }
        if (outcome != null) return outcome
        if (queued) return stillQueued(context)
        DebugLogger.log(context, "Server ${type.storageKey}: no answer within ${SEND_DEADLINE_MS / 1000} s — giving up")
        return SendOutcome.Failed("deadline")
    }

    private suspend fun sendWithRetries(
        context: Context,
        request: LocationSendRequest,
        senderName: String,
        to: String?,
        onQueued: () -> Unit
    ): SendOutcome {
        val client = BackendClient.get(context)
        var attempt = 1
        while (true) {
            val body = SendRequest(
                channels = listOf(serverChannel),
                to = to,
                senderName = senderName,
                lat = request.location.latitude,
                lng = request.location.longitude,
                accuracyM = request.location.accuracyMeters?.toDouble()?.coerceIn(0.0, 100_000.0),
                fixTimeMillis = request.location.timeMillis,
                timeZone = TimeZone.getDefault().id,
                idempotencyKey = ServerSendLogic.idempotencyKey(request.callKey, serverChannel, attempt)
            )
            // Network errors and 5xx: same key, so a request that did arrive isn't sent twice.
            val response = retryWithBackoff(RetryPolicy.SEND) { client.send(body) }
            val results = when (response) {
                is ApiResult.Success -> response.value.results
                is ApiResult.Failure -> {
                    val error = response.error
                    if (error.kind == ApiErrorKind.TIER_REQUIRED) {
                        // The plan ended or changed: learn it now so the next call isn't tried in vain.
                        runCatching { TierRepository.get(context).refresh(client) }
                    }
                    DebugLogger.log(context, "Server ${type.storageKey}: send failed (${error.detail()})")
                    return SendOutcome.Failed(error.detail())
                }
            }
            when (val outcome = ServerSendLogic.interpret(results.firstOrNull { it.channel == serverChannel })) {
                is ServerSendLogic.Outcome.Sent -> return markSent(context, request, outcome.route)
                is ServerSendLogic.Outcome.Queued -> {
                    onQueued()
                    return followQueued(context, client, request, outcome.sendId)
                }
                is ServerSendLogic.Outcome.Rejected -> {
                    DebugLogger.log(context, "Server ${type.storageKey}: ${outcome.error}")
                    if (!outcome.retryable || attempt >= MAX_SEND_ATTEMPTS) return SendOutcome.Failed(outcome.error)
                    delay(RETRY_AFTER_TRANSIENT_MS)
                    attempt++
                }
            }
        }
    }

    /** Shared-number sends can wait in a queue; follow it for a while (GET /v1/sends/:id every 3 s). */
    private suspend fun followQueued(
        context: Context,
        client: BackendClient,
        request: LocationSendRequest,
        sendId: String
    ): SendOutcome {
        DebugLogger.log(context, "Server ${type.storageKey}: queued, following $sendId")
        repeat(QUEUE_POLLS) {
            delay(QUEUE_POLL_INTERVAL_MS)
            when (val status = client.sendStatus(sendId)) {
                is ApiResult.Success -> when (val outcome = ServerSendLogic.interpret(status.value)) {
                    is ServerSendLogic.Outcome.Sent -> return markSent(context, request, outcome.route)
                    is ServerSendLogic.Outcome.Queued -> Unit
                    is ServerSendLogic.Outcome.Rejected -> return SendOutcome.Failed(outcome.error)
                }
                // Any error (404 = result expired, or the network is down): stop asking at once,
                // the server still owns the send. Polling on through network errors only delays things.
                is ApiResult.Failure -> return stillQueued(context)
            }
        }
        return stillQueued(context)
    }

    /**
     * Still queued after about a minute: the server will send it (or drop it) on its own. The
     * log entry stays "pending" and no fallback prompt is posted, so the caller isn't messaged twice.
     */
    private fun stillQueued(context: Context): SendOutcome {
        DebugLogger.log(context, "Server ${type.storageKey}: still queued, leaving it to the server")
        return SendOutcome.Accepted
    }

    private suspend fun markSent(context: Context, request: LocationSendRequest, route: String?): SendOutcome {
        AppDatabase.get(context).locationShareLogDao().transition(
            request.logId,
            listOf(LocationShareStatus.PENDING),
            LocationShareStatus.SENT,
            System.currentTimeMillis(),
            route
        )
        DebugLogger.log(context, "Server ${type.storageKey}: sent to ${request.normalizedNumber} (route=${route ?: "-"})")
        LocationShareManager(context).notifyAutoSent(request.normalizedNumber, request.contactName, textRes = sentNoticeText)
        return SendOutcome.Accepted
    }

    private companion object {
        const val MAX_SEND_ATTEMPTS = 2
        const val RETRY_AFTER_TRANSIENT_MS = 5_000L
        const val QUEUE_POLLS = 10
        const val QUEUE_POLL_INTERVAL_MS = 3_000L

        /** Send + retries + following the queue, per channel. */
        const val SEND_DEADLINE_MS = 40_000L
    }
}

/** WhatsApp from Urgent Ring's numbers (Basic) or the user's linked number / official route (Pro). */
class WhatsAppServerChannel : ServerLocationChannel(
    LocationChannelType.WHATSAPP_SERVER,
    ServerChannel.WHATSAPP,
    R.string.location_auto_sent_text_whatsapp
) {
    /** The shared numbers (and own-number linking) can be switched off remotely; see [FeatureGate]. */
    override fun setupNeeded(context: Context): SetupReason? {
        val tiers = TierRepository.get(context)
        val state = tiers.state.value
        return if (FeatureGate.whatsAppServerUsable(tiers.effectiveTier(), state.serverFeatures, state.whatsAppOwnStatus)) {
            null
        } else {
            SetupReason.UNAVAILABLE_NOW
        }
    }

    /** The server needs the caller's number in international (E.164) form. */
    override fun availabilityFor(context: Context, normalizedNumber: String): ChannelAvailability {
        val general = availability(context)
        if (general != ChannelAvailability.Available) return general
        return if (ServerSendLogic.isE164(normalizedNumber)) general else ChannelAvailability.NeedsSetup(SetupReason.NUMBER_FORMAT)
    }
}

/** Telegram, through the Urgent Ring bot, to the chats the user connected. */
class TelegramServerChannel : ServerLocationChannel(
    LocationChannelType.TELEGRAM_SERVER,
    ServerChannel.TELEGRAM,
    R.string.location_auto_sent_text_telegram
) {
    override fun setupNeeded(context: Context): SetupReason? =
        if (TierRepository.get(context).state.value.telegramLinked) null else SetupReason.TELEGRAM_NOT_LINKED
}
