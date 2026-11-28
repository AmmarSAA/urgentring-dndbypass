@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.activitylog

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.CallEvent
import com.dndbypass.urgentring.data.LocationShareLogEntry
import com.dndbypass.urgentring.data.LocationShareStatus
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.LocationDispatcher
import com.dndbypass.urgentring.locationshare.channel.SkipReason
import com.dndbypass.urgentring.locationshare.family.FamilyPushChannel
import com.dndbypass.urgentring.screening.WhatsAppCallLogic
import com.dndbypass.urgentring.screening.WhatsAppMissedCallLogic
import com.dndbypass.urgentring.ui.common.EmptyState
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

// Key the call counter uses for pooled withheld callers (screening/CallCounter).
private const val UNKNOWN_CALLER_KEY = "__unknown__"

@Composable
fun ActivityLogScreen(onBack: () -> Unit, viewModel: ActivityLogViewModel = viewModel()) {
    val logItems by viewModel.items.collectAsState()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    // Display-only grouping by calendar day; the list is already newest first.
    // One Calendar per day boundary, not per item, and only when the list changes.
    val groups = remember(logItems) { groupByDay(logItems) }
    val corner = 16.dp

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            UrTopAppBar(
                title = stringResource(R.string.g3_activity_title),
                onBack = onBack,
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
        ) {
            if (logItems.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = Icons.Outlined.History,
                        title = stringResource(R.string.g3_activity_empty_title),
                        body = stringResource(R.string.activity_empty)
                    )
                }
            }
            groups.forEachIndexed { groupIndex, (day, dayItems) ->
                item(key = "day-$day") {
                    SectionLabel(dayLabel(day), modifier = Modifier.padding(top = if (groupIndex > 0) 8.dp else 0.dp))
                }
                // One lazy item per row (stays virtualised); the grouped card is drawn per row.
                itemsIndexed(dayItems, key = { _, item -> item.key }) { index, item ->
                    val first = index == 0
                    val last = index == dayItems.lastIndex
                    val shape = RoundedCornerShape(
                        topStart = if (first) corner else 0.dp,
                        topEnd = if (first) corner else 0.dp,
                        bottomStart = if (last) corner else 0.dp,
                        bottomEnd = if (last) corner else 0.dp
                    )
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        if (!first) ListDivider()
                        when (item) {
                            is ActivityItem.Call -> EventRow(item.event)
                            is ActivityItem.LocationSend -> LocationSendRow(item.entry)
                        }
                    }
                }
            }
            if (logItems.isNotEmpty()) {
                item(key = "footer") {
                    Text(
                        stringResource(R.string.g3_activity_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

/**
 * Groups a newest-first list by calendar day, keeping order. A Calendar is built only when an
 * item falls outside the current day's [start, end) window, so one per day, not one per item.
 */
private fun groupByDay(items: List<ActivityItem>): List<Pair<Long, List<ActivityItem>>> {
    val out = ArrayList<Pair<Long, MutableList<ActivityItem>>>()
    var dayStart = Long.MAX_VALUE
    var dayEnd = Long.MIN_VALUE
    for (item in items) {
        val t = item.timeMillis
        if (out.isEmpty() || t < dayStart || t >= dayEnd) {
            dayStart = startOfDay(t)
            dayEnd = Calendar.getInstance().apply {
                timeInMillis = dayStart
                add(Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis
            val existing = out.lastOrNull()
            if (existing != null && existing.first == dayStart) existing.second.add(item)
            else out.add(dayStart to mutableListOf(item))
        } else {
            out.last().second.add(item)
        }
    }
    return out
}

private fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

@Composable
private fun dayLabel(dayStart: Long): String = when {
    DateUtils.isToday(dayStart) -> stringResource(R.string.g3_activity_today)
    DateUtils.isToday(dayStart + DateUtils.DAY_IN_MILLIS) -> stringResource(R.string.g3_activity_yesterday)
    else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(dayStart))
}

private fun timeLabel(millis: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))

/** Two-line row: who + time, then a status line with an icon (never colour alone). */
@Composable
private fun ActivityRow(
    leadingIcon: ImageVector,
    leadingTone: TileTone,
    headline: String,
    time: String,
    statusIcon: ImageVector,
    status: String,
    statusColor: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        IconTile(icon = leadingIcon, tone = leadingTone)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    headline,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    time,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 2.dp)) {
                Icon(
                    statusIcon,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = statusColor
                )
            }
        }
    }
}

@Composable
private fun EventRow(event: CallEvent) {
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
    val rang = event.ringOverridden
    ActivityRow(
        leadingIcon = if (rang) Icons.Filled.NotificationsActive else Icons.Filled.NotificationsOff,
        leadingTone = if (rang) TileTone.Primary else TileTone.Neutral,
        headline = who,
        time = timeLabel(event.timestampMillis),
        statusIcon = if (rang) Icons.Filled.NotificationsActive else Icons.Filled.NotificationsOff,
        status = stringResource(if (rang) R.string.g3_activity_rang_through else R.string.g3_activity_stayed_silent),
        statusColor = if (rang) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun LocationSendRow(entry: LocationShareLogEntry) {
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
                FamilyPushChannel.DETAIL_NOT_APP_USER -> R.string.activity_location_failed_not_app_user
                FamilyPushChannel.DETAIL_KEY_CHANGED -> R.string.activity_location_skipped_key_changed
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
                SkipReason.KEY_CHANGED.name -> R.string.activity_location_skipped_key_changed
                LocationDispatcher.DETAIL_NO_LOCATION -> R.string.activity_location_skipped_no_fix
                else -> R.string.activity_location_skipped
            }
        }
    )
    val failed = entry.status == LocationShareStatus.FAILED
    ActivityRow(
        leadingIcon = Icons.Filled.LocationOn,
        leadingTone = if (failed) TileTone.Error else TileTone.Secondary,
        headline = (entry.displayName ?: entry.normalizedNumber).let { who ->
            // After a missed WhatsApp call (call key "wa:..."), tagged like WhatsApp call rows.
            if (WhatsAppMissedCallLogic.isWhatsAppCallKey(entry.callKey)) stringResource(R.string.activity_whatsapp_caller, who) else who
        },
        time = timeLabel(entry.createdMillis),
        statusIcon = Icons.Filled.LocationOn,
        status = stringResource(R.string.g3_activity_location_line, channel, status),
        statusColor = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )
}
