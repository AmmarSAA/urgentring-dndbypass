package com.dndbypass.urgentring.screening

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.data.VoipCallerResolver
import com.dndbypass.urgentring.locationshare.AutoLocationWorker
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Turns a WhatsApp call that stopped ringing into a missed-call location share, for family
 * numbers only: Location sharing contacts with at least one automatic channel. It feeds the same
 * AutoLocationWorker pipeline as a missed SIM call, so the same consent, rate limits (shared with
 * SIM misses: same contact and channel), minimum ring time, notice-off and too-late rules apply.
 *
 * Called by WhatsAppCallListener when a tracked ringing call's notification goes away. Waits
 * [WhatsAppMissedCallLogic.GRACE_MS] for signs the call was answered, then decides with
 * [WhatsAppMissedCallLogic.verdict]. Only a removal confirmed by WhatsApp's own missed-call
 * notice counts as a sure miss; otherwise the call may have been answered on a linked device, so
 * it is "uncertain" and only the tap-to-send prompt is used. Logs never contain the caller's
 * name (DebugLogger masks digits).
 */
object WhatsAppMissedCallHandler {

    fun onEnded(context: Context, call: TrackedCall, cause: EndCause) {
        val app = context.applicationContext
        val endedElapsed = SystemClock.elapsedRealtime()
        AppCoroutineScope.io.launch {
            runCatching {
                // Cheap check first: nothing to wait for if missed WhatsApp calls can't share.
                if (!sharingWanted(app)) return@launch
                delay(WhatsAppMissedCallLogic.GRACE_MS)
                val graceEnd = SystemClock.elapsedRealtime()
                val inProgress = WhatsAppMissedCallLogic.inProgressSeenAround(
                    VoipCallTracker.lastInProgressElapsed(), endedElapsed, graceEnd
                )
                val inCommunication = runCatching {
                    (app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.mode == AudioManager.MODE_IN_COMMUNICATION
                }.getOrDefault(false)
                // WhatsApp's missed-call notice may come a moment after the removal.
                fun noticeSeen() = WhatsAppMissedCallLogic.missedNoticeFor(
                    call, VoipCallTracker.missedNotices(), endedElapsed, SystemClock.elapsedRealtime()
                )
                var missedNotice = noticeSeen()
                if (!missedNotice && !inProgress && !inCommunication) {
                    delay((WhatsAppMissedCallLogic.MISS_NOTICE_WAIT_MS - WhatsAppMissedCallLogic.GRACE_MS).coerceAtLeast(0L))
                    missedNotice = noticeSeen()
                }
                when (val verdict = WhatsAppMissedCallLogic.verdict(call, cause, endedElapsed, inProgress, inCommunication, missedNotice)) {
                    is MissVerdict.NotMissed -> DebugLogger.log(app, "WhatsApp miss check: not missed (${verdict.reason})")
                    is MissVerdict.Missed -> onMissed(app, call, verdict)
                }
            }.onFailure {
                DebugLogger.log(app, "WhatsApp miss check ERROR ${it.javaClass.simpleName}: ${it.message}")
            }
        }
    }

    private suspend fun sharingWanted(context: Context): Boolean {
        val settings = SettingsRepository(context)
        return settings.locationShareEnabledNow() && settings.locationShareWhatsAppCalls.first()
    }

    private suspend fun onMissed(context: Context, call: TrackedCall, verdict: MissVerdict.Missed) {
        // Re-checked after the grace period: the user may have switched it off meanwhile.
        if (!sharingWanted(context)) return
        val db = AppDatabase.get(context)
        val family = db.locationShareContactDao().all()
            .filter { ChannelSelector.hasAutomatic(ChannelSetCodec.decode(it.channels)) }
            .map { it.normalizedNumber }
            .toSet()
        if (family.isEmpty()) {
            DebugLogger.log(context, "WhatsApp miss: no Location sharing contact with an automatic option — nothing to do")
            return
        }
        val candidates = VoipCallerResolver(context, db.callerRuleDao()).resolveCandidates(call.hints)
        val pick = WhatsAppMissedCallLogic.pickFamilyNumber(candidates, family)
        val number = pick.number
        if (number == null) {
            DebugLogger.log(context, "WhatsApp miss: not a family caller (${pick.reason})")
            return
        }
        DebugLogger.log(
            context,
            "WhatsApp miss from family $number after ${verdict.ringMillis / 1000}s kind=${verdict.kind} via=${pick.reason}"
        )
        AutoLocationWorker.enqueue(
            context,
            AutoLocationWorker.Input(
                callKey = WhatsAppMissedCallLogic.callKey(number, call.startedWallMillis),
                normalizedNumber = number,
                replyNumber = number,
                subscriptionId = null,
                kind = verdict.kind,
                ringMillis = verdict.ringMillis,
                missedAtMillis = System.currentTimeMillis(),
                source = CallSource.WHATSAPP
            )
        )
    }
}
