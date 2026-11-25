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
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.History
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.ui.common.BrandMark
import com.dndbypass.urgentring.ui.common.InitialsAvatar
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.theme.PillShape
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
                    showFeedback(getString(R.string.g3_alert_answer_failed))
                }
        } else {
            showFeedback(getString(R.string.g3_alert_not_ringing))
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
                    showFeedback(getString(R.string.g3_alert_decline_failed))
                }
        } else {
            showFeedback(getString(R.string.g3_alert_not_ringing))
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
    val colors = MaterialTheme.colorScheme
    val extended = UrgentRingTheme.extendedColors
    // The one place strong red leads: an errorContainer wash fading into the surface.
    val wash = Brush.verticalGradient(
        0f to extended.alertWashTop,
        0.34f to extended.alertWashMid,
        0.68f to colors.surface,
    )
    val headline = callerName ?: callerNumber ?: stringResource(R.string.unknown_caller)
    val subline = when {
        callerName != null && callerNumber != null -> callerNumber
        callerName == null && callerNumber == null -> stringResource(R.string.g3_alert_no_caller_id)
        callerName == null -> stringResource(R.string.g3_alert_not_in_contacts)
        else -> null
    }
    val reason = if (isWhatsApp) {
        stringResource(R.string.whatsapp_call_subtitle)
    } else {
        stringResource(R.string.repeat_caller_subtitle)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .background(wash)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BrandMark(size = 24.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.g3_alert_brand),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant
                )
            }

            // The caller block takes whatever height is left and scrolls if it must, so the
            // Answer/Decline row below is never pushed off screen (landscape, large font scale).
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val compact = maxHeight < 400.dp
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = maxHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    ReasonPill(reason)
                    Spacer(Modifier.height(if (compact) 16.dp else 32.dp))
                    CallerAvatar(callerName, compact = compact)
                    Spacer(Modifier.height(if (compact) 12.dp else 24.dp))
                    Text(
                        headline,
                        style = MaterialTheme.typography.displaySmall,
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subline != null) {
                        Text(
                            subline,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                CallActionButton(
                    icon = Icons.Filled.CallEnd,
                    label = stringResource(R.string.g3_alert_decline),
                    container = colors.error,
                    content = colors.onError,
                    labelColor = colors.error,
                    onClick = onDecline
                )
                CallActionButton(
                    icon = Icons.Filled.Call,
                    label = stringResource(R.string.g3_alert_answer),
                    container = extended.success,
                    content = extended.onSuccess,
                    labelColor = extended.success,
                    onClick = onAnswer
                )
            }
        }
    }
}

/** Why this call got through: the app's only strong red element. */
@Composable
private fun ReasonPill(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = PillShape,
        color = colors.error,
        contentColor = colors.onError,
        modifier = Modifier.widthIn(max = 320.dp)
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
}

/** Initials (or a person glyph) inside two soft, static rings. */
@Composable
private fun CallerAvatar(callerName: String?, compact: Boolean = false) {
    if (compact) {
        // Short screens: drop the rings so the actions stay on screen.
        InitialsAvatar(label = callerName, tone = TileTone.Primary, size = 96.dp)
        return
    }
    val ring = MaterialTheme.colorScheme.error
    Box(modifier = Modifier.size(168.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(168.dp)
                .clip(CircleShape)
                .background(ring.copy(alpha = 0.12f))
        )
        Box(
            Modifier
                .size(144.dp)
                .clip(CircleShape)
                .background(ring.copy(alpha = 0.18f))
        )
        InitialsAvatar(label = callerName, tone = TileTone.Primary, size = 116.dp)
    }
}

@Composable
private fun CallActionButton(
    icon: ImageVector,
    label: String,
    container: Color,
    content: Color,
    labelColor: Color,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(72.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = container, contentColor = content)
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(32.dp))
        }
        // The button already carries the label for TalkBack; don't read it twice.
        Text(
            label,
            color = labelColor,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .padding(top = 8.dp)
                .clearAndSetSemantics {}
        )
    }
}

@Preview(name = "Urgent alert light")
@Preview(name = "Urgent alert dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun IncomingCallScreenPreview() {
    UrgentRingTheme {
        IncomingCallScreen(
            callerName = "Ammi",
            callerNumber = "+92 300 1234567",
            isWhatsApp = false,
            onAnswer = {},
            onDecline = {}
        )
    }
}

@Preview(name = "Urgent alert landscape", widthDp = 800, heightDp = 360)
@Preview(name = "Urgent alert font 2x", fontScale = 2f, heightDp = 640)
@Composable
private fun IncomingCallScreenCompactPreview() {
    UrgentRingTheme {
        IncomingCallScreen(
            callerName = null,
            callerNumber = "+92 300 1234567",
            isWhatsApp = true,
            onAnswer = {},
            onDecline = {}
        )
    }
}

@Preview(name = "Urgent alert no caller ID", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun IncomingCallScreenUnknownPreview() {
    UrgentRingTheme {
        IncomingCallScreen(callerName = null, callerNumber = null, isWhatsApp = false, onAnswer = {}, onDecline = {})
    }
}
