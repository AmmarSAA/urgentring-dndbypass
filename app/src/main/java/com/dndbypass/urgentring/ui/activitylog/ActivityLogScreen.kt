@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.activitylog

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.CallEvent
import com.dndbypass.urgentring.data.LocationShareLogEntry
import com.dndbypass.urgentring.data.LocationShareStatus
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.LocationDispatcher
import com.dndbypass.urgentring.locationshare.channel.SkipReason
import com.dndbypass.urgentring.screening.WhatsAppCallLogic
import java.text.DateFormat
import java.util.Date

// Key the call counter uses for pooled withheld callers (screening/CallCounter).
private const val UNKNOWN_CALLER_KEY = "__unknown__"

@Composable
fun ActivityLogScreen(onBack: () -> Unit, viewModel: ActivityLogViewModel = viewModel()) {
    val logItems by viewModel.items.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Activity") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            if (logItems.isEmpty()) {
                item(key = "empty") {
                    Text(stringResource(R.string.activity_empty), style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(logItems, key = { it.key }) { item ->
                when (item) {
                    is ActivityItem.Call -> EventRow(item.event)
                    is ActivityItem.LocationSend -> LocationSendRow(item.entry)
                }
            }
        }
    }
}

@Composable
private fun EventRow(event: CallEvent) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        val when_ = DateFormat.getDateTimeInstance().format(Date(event.timestampMillis))
        val suffix = if (event.ringOverridden) " (rang through)" else ""
        // WhatsApp calls are stored under "wa:" keys; show them without the prefix, tagged.
        val caller = WhatsAppCallLogic.describeLoggedKey(event.normalizedNumber, UNKNOWN_CALLER_KEY)
        val who = when {
            caller.isWhatsApp -> stringResource(
                R.string.activity_whatsapp_caller,
                caller.label ?: stringResource(R.string.unknown_caller)
            )
            caller.isUnknown -> stringResource(R.string.activity_hidden_number)
            else -> caller.label.orEmpty()
        }
        Text("$who — $when_$suffix", modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun LocationSendRow(entry: LocationShareLogEntry) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        val time = DateFormat.getDateTimeInstance().format(Date(entry.createdMillis))
        val channel = stringResource(
            when (LocationChannelType.fromStorageKey(entry.channel)) {
                LocationChannelType.FAMILY_PUSH -> R.string.channel_family_push
                LocationChannelType.AUTO_SMS -> R.string.channel_auto_sms
                LocationChannelType.WHATSAPP_SERVER -> R.string.channel_whatsapp_auto
                LocationChannelType.TELEGRAM_SERVER -> R.string.channel_telegram
                LocationChannelType.TAP_TO_SEND, null -> R.string.channel_tap_to_send
            }
        )
        val status = stringResource(
            when (entry.status) {
                LocationShareStatus.PENDING -> R.string.activity_location_pending
                LocationShareStatus.SENT -> R.string.activity_location_sent
                LocationShareStatus.DELIVERED -> R.string.activity_location_delivered
                LocationShareStatus.FAILED -> when (entry.detail) {
                    // Per-channel errors reported by the Urgent Ring server (WhatsApp / Telegram).
                    "recipient_opted_out" -> R.string.activity_location_failed_opted_out
                    "not_on_whatsapp" -> R.string.activity_location_failed_not_on_whatsapp
                    "telegram_not_linked" -> R.string.activity_location_failed_telegram_not_linked
                    "rate_limited" -> R.string.activity_location_failed_server_limit
                    else -> R.string.activity_location_failed
                }
                LocationShareStatus.RATE_LIMITED -> R.string.activity_location_rate_limited
                else -> when (entry.detail) {
                    SkipReason.NO_BACKGROUND_LOCATION.name -> R.string.activity_location_skipped_background
                    SkipReason.UNCERTAIN_MISS.name -> R.string.activity_location_skipped_uncertain
                    SkipReason.NOT_READY.name -> R.string.activity_location_skipped_not_ready
                    SkipReason.NOT_IN_PLAN.name -> R.string.activity_location_skipped_plan
                    SkipReason.CONSENT_OUTDATED.name -> R.string.activity_location_skipped_consent
                    SkipReason.SHORT_RING.name -> R.string.activity_location_skipped_short_ring
                    SkipReason.NOTICE_OFF.name -> R.string.activity_location_skipped_notice_off
                    SkipReason.TOO_LATE.name -> R.string.activity_location_skipped_too_late
                    LocationDispatcher.DETAIL_NO_LOCATION -> R.string.activity_location_skipped_no_fix
                    else -> R.string.activity_location_skipped
                }
            }
        )
        Text(
            stringResource(R.string.activity_location_entry, entry.displayName ?: entry.normalizedNumber, channel, status, time),
            modifier = Modifier.padding(12.dp)
        )
    }
}
