package com.dndbypass.urgentring.screening

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme
import kotlinx.coroutines.launch

/**
 * Full-screen, incoming-call-style alert launched via a full-screen notification
 * intent when a call crosses the ring-through threshold. Answer/Decline act on the
 * real underlying cellular call via TelecomManager, not on anything of our own — we
 * never placed or own this call, we're just offering a faster way to act on it.
 *
 * It always shows AlertController.activeAlert (so a second urgent caller replaces the
 * first one's details, also via onNewIntent) and finishes itself as soon as that alert
 * stops — the call was answered, ended, or the safety-net timeout fired. Answer/Decline
 * stop the alert first and only act on a call that is still ringing for this alert, so a
 * stale screen can never hang up an unrelated conversation.
 *
 * A WhatsApp alert ([CallSource.WHATSAPP]) has no Telecom call behind it: Answer brings
 * WhatsApp's own incoming-call screen to the front (from its call notification) so the user
 * answers there, and Decline uses WhatsApp's own Decline action when its notification has one,
 * else also opens WhatsApp's screen. TelecomManager is never used for them, so a WhatsApp alert
 * can never answer or hang up a SIM call.
 *
 * The keyguard is deliberately not dismissed: requestDismissKeyguard would put the PIN
 * bouncer over this screen. setShowWhenLocked/setTurnScreenOn are enough.
 */
class IncomingUrgentCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setShowWhenLocked(true)
        setTurnScreenOn(true)

        if (AlertController.activeAlert.value == null) {
            // Launched from a leftover notification after the alert already ended.
            finish()
            return
        }

        lifecycleScope.launch {
            AlertController.activeAlert.collect { alert ->
                if (alert == null && !isFinishing) finish()
            }
        }

        setContent {
            val alert by AlertController.activeAlert.collectAsState()
            UrgentRingTheme {
                IncomingCallScreen(
                    callerName = alert?.callerName,
                    callerNumber = alert?.callerNumber,
                    isWhatsApp = alert?.source == CallSource.WHATSAPP,
                    onAnswer = { answerCall(alert) },
                    onDecline = { declineCall(alert) }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The displayed caller comes from AlertController.activeAlert, which already holds
        // the newest alert; keep getIntent() current too.
        setIntent(intent)
    }

    /**
     * Whether the call behind alert [alertId] is still ringing. With READ_PHONE_STATE denied
     * the state is unknown; then the alert still being active is the best signal we have
     * (without that permission it can only stop via the buttons or the timeout).
     */
    private fun isRingingFor(alertId: Long?): Boolean {
        val active = AlertController.activeAlert.value
        if (alertId == null || active?.id != alertId) return false
        // A WhatsApp call rings for as long as its call notification is still up.
        if (active.source == CallSource.WHATSAPP) return VoipCallTracker.isRinging(active.voipKey)
        val state = CallStateWatcher.currentCallState(this) ?: return true
        return state == TelephonyManager.CALL_STATE_RINGING
    }

    @SuppressLint("MissingPermission") // ANSWER_PHONE_CALLS may be denied; the SecurityException is handled
    @Suppress("DEPRECATION")
    private fun answerCall(alert: UrgentAlert?) {
        val alertId = alert?.id
        val ringing = isRingingFor(alertId)
        AlertController.stopAlert(this, alertId, "Answer tapped on call screen")
        if (alert?.source == CallSource.WHATSAPP) {
            when {
                !ringing -> showFeedback(getString(R.string.whatsapp_call_not_ringing))
                // Opened while this screen is still visible, so WhatsApp may come to the front.
                !VoipCallTracker.openWhatsAppCallScreen(this, alert.voipKey) ->
                    showFeedback(getString(R.string.whatsapp_answer_failed))
            }
        } else if (ringing) {
            val telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            runCatching { telecomManager.acceptRingingCall() }
                .onFailure {
                    DebugLogger.log(this, "acceptRingingCall FAILED: ${it.message}")
                    showFeedback("Couldn't answer from here — use your phone's call screen")
                }
        } else {
            showFeedback("This call is no longer ringing")
        }
        finish()
    }

    @SuppressLint("MissingPermission") // ANSWER_PHONE_CALLS may be denied; the SecurityException is handled
    @Suppress("DEPRECATION")
    private fun declineCall(alert: UrgentAlert?) {
        val alertId = alert?.id
        val ringing = isRingingFor(alertId)
        AlertController.stopAlert(this, alertId, "Decline tapped on call screen")
        if (alert?.source == CallSource.WHATSAPP) {
            when {
                !ringing -> showFeedback(getString(R.string.whatsapp_call_not_ringing))
                VoipCallTracker.declineWhatsAppCall(this, alert.voipKey) -> Unit
                // No Decline action exposed: let the user decline on WhatsApp's own screen.
                VoipCallTracker.openWhatsAppCallScreen(this, alert.voipKey) ->
                    showFeedback(getString(R.string.whatsapp_decline_in_whatsapp))
                else -> showFeedback(getString(R.string.whatsapp_decline_failed))
            }
        } else if (ringing) {
            // So the location-share watch doesn't treat this deliberate decline as a miss.
            MissedCallDetector.noteDeclinedFromApp()
            val telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            runCatching { telecomManager.endCall() }
                .onFailure {
                    DebugLogger.log(this, "endCall FAILED: ${it.message}")
                    showFeedback("Couldn't decline from here — use your phone's call screen")
                }
        } else {
            showFeedback("This call is no longer ringing")
        }
        finish()
    }

    private fun showFeedback(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_NUMBER = "extra_number"
    }
}

@Composable
private fun IncomingCallScreen(
    callerName: String?,
    callerNumber: String?,
    isWhatsApp: Boolean,
    onAnswer: () -> Unit,
    onDecline: () -> Unit
) {
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF1B1B1B)) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Urgent Ring", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (isWhatsApp) stringResource(R.string.whatsapp_call_subtitle) else stringResource(R.string.repeat_caller_subtitle),
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodyMedium
                )
                Column(
                    modifier = Modifier.padding(top = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        callerName ?: callerNumber ?: stringResource(R.string.unknown_caller),
                        color = Color.White,
                        style = MaterialTheme.typography.headlineMedium
                    )
                    if (callerName != null && callerNumber != null) {
                        Text(callerNumber, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                CallActionButton(Icons.Filled.CallEnd, "Decline", Color(0xFFD32F2F), onDecline)
                CallActionButton(Icons.Filled.Call, "Answer", Color(0xFF2E7D32), onAnswer)
            }
        }
    }
}

@Composable
private fun CallActionButton(icon: ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(72.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color)
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(32.dp))
        }
        Text(label, color = Color.White, modifier = Modifier.padding(top = 8.dp))
    }
}
