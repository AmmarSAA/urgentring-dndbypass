package com.dndbypass.urgentring.screening

import android.annotation.SuppressLint
import android.content.Context
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.widget.Toast
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.DebugLogger

/**
 * Answer / Decline for the urgent call screen, shared by IncomingUrgentCallActivity and the
 * full-screen overlay (UrgentCallOverlay). Both act only on a call that is still ringing for
 * that very alert, so a stale screen can never hang up an unrelated conversation.
 *
 * SIM calls use TelecomManager. WhatsApp calls never touch TelecomManager: Answer brings
 * WhatsApp's own incoming-call screen to the front, Decline uses WhatsApp's own Decline action
 * when its notification has one (else opens WhatsApp's screen). Call these while the call screen
 * is still visible, so WhatsApp's screen may come to the front.
 */
object UrgentCallActions {

    /**
     * Whether the call behind alert [alertId] is still ringing. With READ_PHONE_STATE denied
     * the state is unknown; then the alert still being active is the best signal we have.
     */
    fun isRingingFor(context: Context, alertId: Long?): Boolean {
        val active = AlertController.activeAlert.value
        if (alertId == null || active?.id != alertId) return false
        // A WhatsApp call rings for as long as its call notification is still up.
        if (active.source == CallSource.WHATSAPP) return VoipCallTracker.isRinging(active.voipKey)
        val state = CallStateWatcher.currentCallState(context) ?: return true
        return state == TelephonyManager.CALL_STATE_RINGING
    }

    @SuppressLint("MissingPermission") // ANSWER_PHONE_CALLS may be denied; the SecurityException is handled
    @Suppress("DEPRECATION")
    fun answer(context: Context, alert: UrgentAlert?, where: String) {
        val alertId = alert?.id
        val ringing = isRingingFor(context, alertId)
        AlertController.stopAlert(context, alertId, "Answer tapped on $where")
        if (alert?.source == CallSource.WHATSAPP) {
            // Dealt with on our screen: never a missed call for location sharing.
            VoipCallTracker.markInteracted(alert.voipKey)
            when {
                !ringing -> feedback(context, R.string.whatsapp_call_not_ringing)
                !VoipCallTracker.openWhatsAppCallScreen(context, alert.voipKey) ->
                    feedback(context, R.string.whatsapp_answer_failed)
            }
        } else if (ringing) {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            runCatching { telecomManager.acceptRingingCall() }
                .onFailure {
                    DebugLogger.log(context, "acceptRingingCall FAILED: ${it.message}")
                    feedback(context, R.string.g3_alert_answer_failed)
                }
        } else {
            feedback(context, R.string.g3_alert_not_ringing)
        }
    }

    @SuppressLint("MissingPermission") // ANSWER_PHONE_CALLS may be denied; the SecurityException is handled
    @Suppress("DEPRECATION")
    fun decline(context: Context, alert: UrgentAlert?, where: String) {
        val alertId = alert?.id
        val ringing = isRingingFor(context, alertId)
        AlertController.stopAlert(context, alertId, "Decline tapped on $where")
        if (alert?.source == CallSource.WHATSAPP) {
            // Like MissedCallDetector.noteDeclinedFromApp for SIM: a deliberate decline isn't a miss.
            VoipCallTracker.markInteracted(alert.voipKey)
            when {
                !ringing -> feedback(context, R.string.whatsapp_call_not_ringing)
                VoipCallTracker.declineWhatsAppCall(context, alert.voipKey) -> Unit
                // No Decline action exposed: let the user decline on WhatsApp's own screen.
                VoipCallTracker.openWhatsAppCallScreen(context, alert.voipKey) ->
                    feedback(context, R.string.whatsapp_decline_in_whatsapp)
                else -> feedback(context, R.string.whatsapp_decline_failed)
            }
        } else if (ringing) {
            // So the location-share watch doesn't treat this deliberate decline as a miss.
            MissedCallDetector.noteDeclinedFromApp()
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            runCatching { telecomManager.endCall() }
                .onFailure {
                    DebugLogger.log(context, "endCall FAILED: ${it.message}")
                    feedback(context, R.string.g3_alert_decline_failed)
                }
        } else {
            feedback(context, R.string.g3_alert_not_ringing)
        }
    }

    private fun feedback(context: Context, message: Int) {
        Toast.makeText(context.applicationContext, context.getString(message), Toast.LENGTH_LONG).show()
    }
}
