@file:Suppress("DEPRECATION") // PhoneStateListener is the only call-state API on API 29-30 (minSdk)

package com.dndbypass.urgentring.screening

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.dndbypass.urgentring.data.DebugLogger

/**
 * Watches for the device's call state to return to idle (no active or ringing call)
 * so the ringer override can stop as soon as the call is answered or ends, instead of
 * always waiting out AlertController's fixed timeout. If READ_PHONE_STATE isn't granted,
 * waitForIdle() simply does nothing and that fixed timeout remains the only way the alert
 * stops — a safety net, not a hard dependency on this class.
 *
 * Registering a call-state listener fires it immediately with whatever the CURRENT
 * state already is, not just on future changes. Screening runs before the call is
 * actually presented as ringing, so at registration time the state may still be IDLE —
 * without guarding for this, the very first (stale, not-a-real-change) callback would
 * be misread as "the call just ended" and kill the alert within milliseconds of it
 * starting. We only act once we've first observed the call actually ringing. If it never
 * rings within [RINGING_TIMEOUT_MS] (the caller hung up during screening), that also
 * counts as "stop".
 *
 * The alert should stop the instant the user answers (state goes OFFHOOK), not only
 * when the call fully ends (state goes IDLE) — otherwise it keeps blaring through the
 * whole conversation. So both transitions count as "stop", as long as they follow a
 * genuine RINGING state we saw ourselves (not the stale state at registration). For a
 * waiting call during another call, RINGING -> OFFHOOK means it was answered or ignored;
 * either way the alert should stop.
 *
 * All registration state lives on the main thread: callbacks are delivered on the main
 * executor (the no-arg PhoneStateListener constructor needs a Looper on the calling
 * thread, which background threads don't have), and waitForIdle()/stop() post their work
 * there so calls from any thread are applied in order.
 */
class CallStateWatcher(context: Context) {
    private val context = context.applicationContext
    private val telephonyManager = this.context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val mainHandler = Handler(Looper.getMainLooper())

    // Main-thread only.
    private var modernCallback: TelephonyCallback? = null
    private var legacyListener: PhoneStateListener? = null
    private var onIdleCallback: (() -> Unit)? = null
    private var sawRingingState = false
    private var offhookOnly = false
    private var generation = 0

    private val ringingTimeout = Runnable {
        if (!sawRingingState) {
            DebugLogger.log(this.context, "CallStateWatcher: call never seen ringing — treating as ended")
            val callback = onIdleCallback
            stopNow()
            callback?.invoke()
        }
    }

    /** Replaces any previous watch; [onIdle] runs on the main thread, at most once. */
    fun waitForIdle(onIdle: () -> Unit) {
        mainHandler.post { startWatching(onIdle, offhookOnlyMode = false) }
    }

    /**
     * For an alert whose call telephony can't see (a WhatsApp call): replaces any previous watch
     * and runs [onOffhook] (main thread, at most once) as soon as a SIM call goes OFFHOOK — the
     * user answered or placed a phone call, so an alarm-stream alert must not play over it. No
     * "never rang" timeout and IDLE is ignored: the WhatsApp call never makes telephony ring.
     * The stale state reported at registration counts too: already OFFHOOK means already on a call.
     */
    fun waitForOffhook(onOffhook: () -> Unit) {
        mainHandler.post { startWatching(onOffhook, offhookOnlyMode = true) }
    }

    fun stop() {
        mainHandler.post { stopNow() }
    }

    private fun startWatching(onIdle: () -> Unit, offhookOnlyMode: Boolean) {
        // Never leave an earlier registration (from an overlapping call) behind.
        stopNow()
        if (!hasPhoneStatePermission(context)) {
            DebugLogger.log(context, "READ_PHONE_STATE not granted — relying on fixed timeout only")
            return
        }

        sawRingingState = false
        offhookOnly = offhookOnlyMode
        onIdleCallback = onIdle
        val token = generation
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerModern(token)
            } else {
                registerLegacy(token)
            }
        }.onSuccess {
            if (!offhookOnlyMode) mainHandler.postDelayed(ringingTimeout, RINGING_TIMEOUT_MS)
        }.onFailure {
            DebugLogger.log(context, "CallStateWatcher registration FAILED: ${it.message}")
            stopNow()
        }
    }

    private fun handleStateChange(token: Int, state: Int) {
        // A callback already queued for a listener we have since unregistered.
        if (token != generation || onIdleCallback == null) return
        DebugLogger.log(context, "CallStateWatcher state=$state sawRingingState=$sawRingingState offhookOnly=$offhookOnly")
        if (offhookOnly) {
            if (state != TelephonyManager.CALL_STATE_OFFHOOK) return
            val callback = onIdleCallback
            stopNow()
            callback?.invoke()
            return
        }
        if (state == TelephonyManager.CALL_STATE_RINGING) {
            sawRingingState = true
            mainHandler.removeCallbacks(ringingTimeout)
            return
        }
        if (!sawRingingState) {
            // Stale state reported at registration time, before the call actually
            // started ringing — not a real answer/end-of-call event. Ignore it.
            return
        }
        // Either OFFHOOK (answered) or IDLE (ended/declined/missed) — both mean the
        // alert should stop now.
        val callback = onIdleCallback
        stopNow()
        callback?.invoke()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModern(token: Int) {
        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) = handleStateChange(token, state)
        }
        modernCallback = callback
        telephonyManager.registerTelephonyCallback(context.mainExecutor, callback)
    }

    private fun registerLegacy(token: Int) {
        // The Executor constructor (API 29+) delivers callbacks on the main thread without
        // needing a Looper on the registering thread.
        val listener = object : PhoneStateListener(context.mainExecutor) {
            override fun onCallStateChanged(state: Int, phoneNumber: String?) = handleStateChange(token, state)
        }
        legacyListener = listener
        telephonyManager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
    }

    private fun stopNow() {
        mainHandler.removeCallbacks(ringingTimeout)
        runCatching {
            modernCallback?.let {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) telephonyManager.unregisterTelephonyCallback(it)
            }
        }
        runCatching {
            legacyListener?.let { telephonyManager.listen(it, PhoneStateListener.LISTEN_NONE) }
        }
        modernCallback = null
        legacyListener = null
        onIdleCallback = null
        offhookOnly = false
        generation++
    }

    companion object {
        // How long after the screening response we wait to see the call actually ring.
        private const val RINGING_TIMEOUT_MS = 5_000L

        fun hasPhoneStatePermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED

        /** The device's current call state, or null if it can't be read (no READ_PHONE_STATE). */
        @SuppressLint("MissingPermission") // checked by hasPhoneStatePermission
        fun currentCallState(context: Context): Int? {
            if (!hasPhoneStatePermission(context)) return null
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                ?: return null
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    telephonyManager.callStateForSubscription
                } else {
                    telephonyManager.callState
                }
            }.getOrNull()
        }
    }
}
