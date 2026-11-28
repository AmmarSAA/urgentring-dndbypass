@file:Suppress("DEPRECATION") // PhoneStateListener is the only call-state API on API 29-30 (minSdk)

package com.dndbypass.urgentring.screening

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.PhoneNumberNormalizer

/** How sure the detector is that the call was really missed. */
enum class MissKind {
    /** Rang and ended without being answered (or was declined from the phone's own screen). */
    MISSED,

    /** A waiting call during another call ended; it may actually have been answered. */
    UNCERTAIN_WAITING_CALL,

    /**
     * WhatsApp: the ringing notification went away but WhatsApp posted no missed-call notice for
     * that caller, so it may have been answered on a linked device. Never sends automatically.
     */
    UNCERTAIN_NO_MISS_NOTICE;

    /** Any kind except [MISSED]: Android can't say for sure the call wasn't answered. */
    val uncertain: Boolean get() = this != MISSED
}

/**
 * Reports a call that rang and then ended without ever being answered.
 *
 * Like CallStateWatcher, it ignores the stale state delivered at registration time (screening
 * runs before the call rings) and only acts after it has seen the call actually ringing.
 *
 * - Normal call: OFFHOOK after RINGING is "answered" (no miss); RINGING then IDLE is a miss.
 * - Call waiting (the user was already OFFHOOK before this call rang): the state goes
 *   OFFHOOK -> RINGING -> OFFHOOK whether the waiting call was ignored, declined or answered,
 *   and Android doesn't tell a screening-role app which. We report it as
 *   [MissKind.UNCERTAIN_WAITING_CALL]: it may only lead to a notification the user can ignore,
 *   never to an automatic send.
 * - Declining from Urgent Ring's own alert screen ([noteDeclinedFromApp]) is not a miss.
 *   Declining from the phone's own call screen can't be told apart from a miss.
 *
 * Attribution: a watch belongs to one screened call. It ends if the call doesn't start ringing
 * within [RING_START_TIMEOUT_MS], and a newer screened call supersedes it ([cancelActive]), so
 * a later, different call can't be reported as a miss of this one. On API 29-30 the legacy
 * listener may also report the ringing number; if it does and it doesn't match, the watch ends.
 */
class MissedCallDetector(private val context: Context) {
    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val handler = Handler(Looper.getMainLooper())
    private var modernCallback: TelephonyCallback? = null
    private var legacyListener: PhoneStateListener? = null
    private var expectedNumber: String? = null
    private var onMissed: ((MissKind, Long) -> Unit)? = null
    private var startedAtElapsed = 0L
    private var ringStartedElapsed = 0L
    private var wasInCallBeforeRinging = false
    private var sawRinging = false
    private var finished = false

    /**
     * Returns false if READ_PHONE_STATE is missing or registration failed. [onMissed] fires at
     * most once, with how the call was missed and how long it rang (ms; from the first RINGING
     * this watch saw, so a bit shorter than the caller's side). [expectedNumber] is the screened caller's number (raw or normalized), used only
     * to double-check attribution where the platform reports the ringing number.
     */
    fun watch(expectedNumber: String? = null, onMissed: (MissKind, Long) -> Unit): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            DebugLogger.log(context, "MissedCallDetector: READ_PHONE_STATE not granted — cannot detect missed calls")
            return false
        }
        synchronized(this) {
            this.expectedNumber = expectedNumber
            this.onMissed = onMissed
            startedAtElapsed = SystemClock.elapsedRealtime()
        }
        // Only one call is watched at a time: this newer screened call supersedes any older watch.
        val previous = synchronized(Companion) { active.also { active = this } }
        previous?.finish("superseded by a newer call")

        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) registerModern() else registerLegacy()
        }.onFailure {
            DebugLogger.log(context, "MissedCallDetector registration FAILED: ${it.message}")
        }.isSuccess
        if (!registered) {
            finish(null)
            return false
        }
        handler.postDelayed({
            val neverRang = synchronized(this) { !sawRinging }
            if (neverRang) finish("call never rang")
        }, RING_START_TIMEOUT_MS)
        handler.postDelayed({ finish("watch timed out") }, WATCH_TIMEOUT_MS)
        return true
    }

    private fun handle(state: Int, reportedNumber: String?) {
        var missed: ((MissKind, Long) -> Unit)? = null
        var ringMillis = 0L
        var kind = MissKind.MISSED
        var endReason: String? = null
        synchronized(this) {
            if (finished) return
            when (state) {
                TelephonyManager.CALL_STATE_RINGING -> {
                    val expected = expectedNumber
                    if (!sawRinging && !reportedNumber.isNullOrBlank() && expected != null &&
                        !PhoneNumberNormalizer.matches(reportedNumber, expected)
                    ) {
                        endReason = "a different number is ringing"
                    } else {
                        if (!sawRinging) ringStartedElapsed = SystemClock.elapsedRealtime()
                        sawRinging = true
                    }
                }
                TelephonyManager.CALL_STATE_OFFHOOK -> when {
                    // Already on another call when this one was screened: it will be a waiting call.
                    !sawRinging -> wasInCallBeforeRinging = true
                    wasInCallBeforeRinging -> {
                        // Back to the existing call: the waiting call was ignored/declined (or
                        // possibly answered — indistinguishable). Treated as a miss; see class doc.
                        missed = onMissed
                        ringMillis = SystemClock.elapsedRealtime() - ringStartedElapsed
                        kind = MissKind.UNCERTAIN_WAITING_CALL
                        endReason = "waiting call ended while on another call — treated as missed"
                    }
                    else -> endReason = "call answered — no location prompt"
                }
                TelephonyManager.CALL_STATE_IDLE -> if (sawRinging) {
                    if (lastAppDeclineElapsed >= startedAtElapsed) {
                        endReason = "declined from Urgent Ring's alert — no location prompt"
                    } else {
                        missed = onMissed
                        ringMillis = SystemClock.elapsedRealtime() - ringStartedElapsed
                        endReason = "call missed after ${ringMillis / 1000}s of ringing"
                    }
                }
            }
            Unit // keeps the when above a statement, not the lambda's result
        }
        if (endReason != null) finish(endReason)
        missed?.invoke(kind, ringMillis)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModern() {
        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) = handle(state, null)
        }
        synchronized(this) { modernCallback = callback }
        telephonyManager.registerTelephonyCallback(context.mainExecutor, callback)
    }

    private fun registerLegacy() {
        // The Executor constructor (API 29+) needs no Looper on the calling thread; the no-arg
        // constructor crashes on a background (Dispatchers.IO) thread.
        val listener = object : PhoneStateListener(context.mainExecutor) {
            override fun onCallStateChanged(state: Int, phoneNumber: String?) = handle(state, phoneNumber)
        }
        synchronized(this) { legacyListener = listener }
        telephonyManager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
    }

    private fun finish(reason: String?) {
        var callback: TelephonyCallback? = null
        var listener: PhoneStateListener? = null
        synchronized(this) {
            if (finished) return
            finished = true
            onMissed = null
            callback = modernCallback
            listener = legacyListener
            modernCallback = null
            legacyListener = null
        }
        synchronized(Companion) { if (active === this) active = null }
        handler.removeCallbacksAndMessages(null)
        runCatching {
            callback?.let {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) telephonyManager.unregisterTelephonyCallback(it)
            }
            listener?.let { telephonyManager.listen(it, PhoneStateListener.LISTEN_NONE) }
        }
        if (reason != null) DebugLogger.log(context, "MissedCallDetector: $reason")
    }

    companion object {
        // The screened call must start ringing within this window, or the watch is dropped.
        private const val RING_START_TIMEOUT_MS = 15_000L

        // Safety net so a call that never ends can't leak the listener.
        private const val WATCH_TIMEOUT_MS = 2 * 60_000L

        private var active: MissedCallDetector? = null

        @Volatile
        private var lastAppDeclineElapsed = -1L

        /** Call when the user taps Decline on Urgent Ring's own alert screen. */
        fun noteDeclinedFromApp() {
            lastAppDeclineElapsed = SystemClock.elapsedRealtime()
        }

        /** Ends any watch in progress (a new call is being screened). Returns true if one was active. */
        fun cancelActive(): Boolean {
            val current = synchronized(this) { active } ?: return false
            current.finish("superseded by a newer call")
            return true
        }
    }
}
