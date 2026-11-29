package com.dndbypass.urgentring.locationshare

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opened by tapping the missed-call location prompt (see LocationShareManager). Shows a small
 * "Finding your location…" card, gets a fresh fix while visible (a location looked up at
 * miss time is used if it's still fresh), then opens the SMS or WhatsApp composer with the
 * message filled in. The user presses Send themselves; this screen never sends anything.
 */
class ShareLocationActivity : ComponentActivity() {
    private sealed interface UiState {
        object Locating : UiState
        data class Failed(
            val message: String,
            val canSendWithoutLocation: Boolean,
            /** Offer a text message instead (WhatsApp needs an international number). */
            val offerSms: Boolean = false
        ) : UiState
    }

    private var uiState by mutableStateOf<UiState>(UiState.Locating)
    private var job: Job? = null
    // The location found for this tap, kept for the "Send as text instead" fallback.
    private var foundLocation: Location? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            UrgentRingTheme {
                ShareLocationCard(
                    state = uiState,
                    onSendWithoutLocation = { openComposer(null) },
                    onSendSms = { openComposer(foundLocation, forceSms = true) },
                    onClose = { finish() }
                )
            }
        }
        start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        start()
    }

    private fun start() {
        if (intent.getStringExtra(EXTRA_REPLY_NUMBER).isNullOrBlank()) {
            finish()
            return
        }
        // Action buttons don't auto-cancel the notification; the user has acted on it now.
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        if (notificationId != -1) {
            runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(notificationId) }
        }
        job?.cancel()
        foundLocation = null
        uiState = UiState.Locating
        job = lifecycleScope.launch {
            // A prompt posted earlier may be tapped after the user withdrew consent, switched the
            // feature off or removed this caller: never look up location in that case.
            if (!stillAllowed()) {
                DebugLogger.log(this@ShareLocationActivity, "ShareLocation: feature off or caller removed — not sharing")
                finish()
                return@launch
            }
            val prefetched = prefetchedLocation()
            val location = if (prefetched != null && System.currentTimeMillis() - prefetched.time <= FRESH_ENOUGH_MS) {
                prefetched
            } else if (LocationFetcher.hasLocationPermission(this@ShareLocationActivity)) {
                withTimeoutOrNull(TAP_TIMEOUT_MS) {
                    LocationFetcher.currentLocation(this@ShareLocationActivity, PER_PROVIDER_TIMEOUT_MS)
                } ?: prefetched
            } else {
                prefetched
            }
            if (location != null) {
                foundLocation = location
                openComposer(location)
            } else {
                val reason = if (LocationFetcher.hasLocationPermission(this@ShareLocationActivity)) {
                    "Couldn't find your location right now. Check that location is turned on."
                } else {
                    "Location permission is off. Allow it in Urgent Ring > Location sharing."
                }
                DebugLogger.log(this@ShareLocationActivity, "ShareLocation: no location on tap")
                uiState = UiState.Failed(reason, canSendWithoutLocation = true)
            }
        }
    }

    private suspend fun stillAllowed(): Boolean = try {
        val normalized = intent.getStringExtra(EXTRA_NUMBER)
        SettingsRepository(applicationContext).locationShareEnabledNow() &&
            normalized != null &&
            AppDatabase.get(applicationContext).locationShareContactDao().find(normalized) != null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DebugLogger.log(this, "ShareLocation: check failed ${e.javaClass.simpleName}")
        false
    }

    private fun prefetchedLocation(): Location? {
        if (!intent.hasExtra(EXTRA_LATITUDE) || !intent.hasExtra(EXTRA_LONGITUDE)) return null
        return Location("prefetched").apply {
            latitude = intent.getDoubleExtra(EXTRA_LATITUDE, 0.0)
            longitude = intent.getDoubleExtra(EXTRA_LONGITUDE, 0.0)
            time = intent.getLongExtra(EXTRA_FIX_TIME, System.currentTimeMillis())
            val accuracyMeters = intent.getFloatExtra(EXTRA_ACCURACY, -1f)
            if (accuracyMeters >= 0f) accuracy = accuracyMeters
        }
    }

    private fun openComposer(location: Location?, forceSms: Boolean = false) {
        val replyNumber = intent.getStringExtra(EXTRA_REPLY_NUMBER) ?: run { finish(); return }
        val normalized = intent.getStringExtra(EXTRA_NUMBER) ?: replyNumber
        val message = LocationShareManager.buildMessage(location)
        val whatsApp = !forceSms && intent.getStringExtra(EXTRA_CHANNEL) == CHANNEL_WHATSAPP
        if (whatsApp && !normalized.startsWith("+")) {
            // wa.me needs the country code; a national-only key would open the wrong chat.
            DebugLogger.log(this, "ShareLocation: no international number for WhatsApp ($normalized)")
            uiState = UiState.Failed(
                "WhatsApp needs an international number (with country code) for this caller. " +
                    "You can send a text message instead.",
                canSendWithoutLocation = false,
                offerSms = true
            )
            return
        }
        val composer = if (whatsApp) {
            val digits = normalized.filter { it.isDigit() }
            Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits?text=${Uri.encode(message)}"))
        } else {
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", replyNumber, null)).putExtra("sms_body", message)
        }
        // Open the composer in the messaging app's own task, not this excluded-from-Recents one,
        // so a half-written message stays reachable from Recents.
        composer.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(composer)
            DebugLogger.log(this, "ShareLocation: opened ${if (whatsApp) "WhatsApp" else "SMS"} composer for $normalized")
            finish()
        } catch (e: ActivityNotFoundException) {
            DebugLogger.log(this, "ShareLocation: no app to handle the ${if (whatsApp) "WhatsApp" else "SMS"} intent")
            uiState = UiState.Failed(
                if (whatsApp) "WhatsApp (or a browser to open it) isn't available on this phone."
                else "No messaging app was found to send the text.",
                canSendWithoutLocation = false
            )
        }
    }

    @Composable
    private fun ShareLocationCard(
        state: UiState,
        onSendWithoutLocation: () -> Unit,
        onSendSms: () -> Unit,
        onClose: () -> Unit
    ) {
        val name = intent.getStringExtra(EXTRA_NAME) ?: intent.getStringExtra(EXTRA_REPLY_NUMBER).orEmpty()
        val c = MaterialTheme.colorScheme
        // Same look as the app's M3 dialogs: icon, centred title, stacked full-width buttons.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.scrim.copy(alpha = 0.4f))
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = c.surfaceContainerHigh, contentColor = c.onSurface)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        if (state is UiState.Failed) Icons.Filled.LocationOff else Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = c.secondary,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        stringResource(R.string.g2_share_title, name),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    when (state) {
                        UiState.Locating -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                            Text(
                                stringResource(R.string.g2_share_finding),
                                style = MaterialTheme.typography.bodyMedium,
                                color = c.onSurfaceVariant
                            )
                        }
                        is UiState.Failed -> Text(
                            state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (state is UiState.Failed && state.canSendWithoutLocation) {
                            Button(onClick = onSendWithoutLocation, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.g2_share_without_location))
                            }
                        }
                        if (state is UiState.Failed && state.offerSms) {
                            Button(onClick = onSendSms, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.g2_share_send_as_text))
                            }
                        }
                        TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(if (state is UiState.Failed) R.string.g2_share_close else R.string.g2_cancel))
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_CHANNEL = "extra_channel"
        const val EXTRA_NUMBER = "extra_number"
        const val EXTRA_REPLY_NUMBER = "extra_reply_number"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_LATITUDE = "extra_latitude"
        const val EXTRA_LONGITUDE = "extra_longitude"
        const val EXTRA_ACCURACY = "extra_accuracy"
        const val EXTRA_FIX_TIME = "extra_fix_time"

        const val CHANNEL_SMS = "sms"
        const val CHANNEL_WHATSAPP = "whatsapp"

        // A fix looked up at miss time is reused only if it is still this fresh.
        private const val FRESH_ENOUGH_MS = 2 * 60_000L
        private const val TAP_TIMEOUT_MS = 10_000L
        private const val PER_PROVIDER_TIMEOUT_MS = 8_000L
    }
}
