package com.dndbypass.urgentring.locationshare.channel

import android.content.Context
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.LOCATION_SHARE_LOG_RETENTION_MILLIS
import com.dndbypass.urgentring.data.LocationShareLogDao
import com.dndbypass.urgentring.data.LocationShareLogEntry
import com.dndbypass.urgentring.data.LocationShareStatus
import kotlinx.coroutines.CancellationException

/** The missed call a dispatch is for. */
data class MissedCallTarget(
    val callKey: String,
    val normalizedNumber: String,
    val replyNumber: String,
    val contactName: String?,
    val subscriptionId: Int?
)

/**
 * Runs the automatic part of a [DispatchPlan]: for each channel, enforces once-per-missed-call
 * (unique log row) and the per-contact limit (one every 15 minutes), sends, and records the outcome in the
 * Activity log. Returns the channels that accepted the location; the caller decides whether
 * the tap-to-send prompt is still needed ([ChannelSelector.shouldPostPrompt]).
 */
class LocationDispatcher(
    context: Context,
    private val logDao: LocationShareLogDao = AppDatabase.get(context).locationShareLogDao(),
    private val rateLimiter: AutoSendRateLimiter = AutoSendRateLimiter.perCaller(),
    private val channelFor: (LocationChannelType) -> LocationChannel? = LocationChannelRegistry::channel,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val context = context.applicationContext

    suspend fun dispatch(
        plan: DispatchPlan,
        target: MissedCallTarget,
        senderName: String,
        location: LocationFix,
        messageText: String
    ): List<LocationChannelType> {
        prune()
        val accepted = mutableListOf<LocationChannelType>()
        for (type in plan.automatic) {
            val channel = channelFor(type)
            if (channel == null) {
                record(target, type, LocationShareStatus.SKIPPED, "no implementation")
                continue
            }
            val now = clock()
            val previous = logDao.attemptTimesSince(
                target.normalizedNumber,
                type.storageKey,
                rateLimiter.windowStart(now),
                LocationShareStatus.ATTEMPTS
            )
            if (!rateLimiter.allows(previous, now)) {
                record(target, type, LocationShareStatus.RATE_LIMITED, "${previous.size} in the last ${AutoSendRateLimiter.PER_CALLER_WINDOW_MINUTES} min")
                DebugLogger.log(context, "Dispatch: ${type.storageKey} rate-limited for ${target.normalizedNumber}")
                continue
            }
            val logId = record(target, type, LocationShareStatus.PENDING, null)
            if (logId == -1L) {
                DebugLogger.log(context, "Dispatch: ${type.storageKey} already handled for this missed call — not sent again")
                continue
            }
            val request = LocationSendRequest(
                callKey = target.callKey,
                normalizedNumber = target.normalizedNumber,
                replyNumber = target.replyNumber,
                contactName = target.contactName,
                senderName = senderName,
                location = location,
                messageText = messageText,
                subscriptionId = target.subscriptionId,
                logId = logId
            )
            val outcome = try {
                channel.send(context, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SendOutcome.Failed(e.javaClass.simpleName)
            }
            when (outcome) {
                SendOutcome.Accepted -> accepted += type
                is SendOutcome.Failed -> {
                    logDao.transition(
                        logId,
                        listOf(LocationShareStatus.PENDING),
                        LocationShareStatus.FAILED,
                        clock(),
                        outcome.detail
                    )
                    DebugLogger.log(context, "Dispatch: ${type.storageKey} failed (${outcome.detail})")
                }
            }
        }
        return accepted
    }

    /** Records why selected automatic channels were not used, so the Activity log explains it. */
    suspend fun recordSkipped(target: MissedCallTarget, skipped: Map<LocationChannelType, SkipReason>) {
        prune()
        skipped.forEach { (type, reason) ->
            // "Coming soon" channels can't be selected in the UI; nothing useful to show.
            if (reason != SkipReason.COMING_SOON) {
                record(target, type, LocationShareStatus.SKIPPED, reason.name)
            }
        }
    }

    /** Records that no location fix could be taken, so every planned channel was skipped. */
    suspend fun recordNoLocation(target: MissedCallTarget, plan: DispatchPlan) {
        plan.automatic.forEach { record(target, it, LocationShareStatus.SKIPPED, DETAIL_NO_LOCATION) }
    }

    private suspend fun record(target: MissedCallTarget, type: LocationChannelType, status: String, detail: String?): Long {
        val now = clock()
        return logDao.insertIfAbsent(
            LocationShareLogEntry(
                callKey = target.callKey,
                normalizedNumber = target.normalizedNumber,
                displayName = target.contactName,
                channel = type.storageKey,
                status = status,
                createdMillis = now,
                updatedMillis = now,
                detail = detail
            )
        )
    }

    private suspend fun prune() {
        runCatching { logDao.pruneOlderThan(clock() - LOCATION_SHARE_LOG_RETENTION_MILLIS) }
    }

    companion object {
        const val DETAIL_NO_LOCATION = "NO_LOCATION_FIX"
    }
}
