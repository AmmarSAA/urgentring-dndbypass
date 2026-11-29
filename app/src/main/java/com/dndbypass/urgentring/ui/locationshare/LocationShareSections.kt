package com.dndbypass.urgentring.ui.locationshare

import android.content.res.Configuration
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PhoneMissed
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.billing.PlanCatalog
import com.dndbypass.urgentring.locationshare.channel.ChannelAvailability
import com.dndbypass.urgentring.locationshare.channel.ChannelGates
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.SetupReason
import com.dndbypass.urgentring.locationshare.channel.SmsLocationChannel
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.ChecklistProgress
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.Importance
import com.dndbypass.urgentring.ui.common.ImportanceBadge
import com.dndbypass.urgentring.ui.common.InitialsAvatar
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.PermissionRow
import com.dndbypass.urgentring.ui.common.PermissionState
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.plans.planNameRes
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/** Current state of everything the feature depends on, re-read after each permission/settings result. */
internal data class LocationShareChecks(
    val location: Boolean,
    val preciseLocation: Boolean,
    val backgroundLocation: Boolean,
    val phoneState: Boolean,
    val notifications: Boolean,
    val callScreeningRole: Boolean,
    val contacts: Boolean,
    val sendSms: Boolean
)

/** One missing setup step. An empty [actionLabel] means the step is done elsewhere on the screen. */
internal class Requirement(
    val icon: ImageVector,
    val text: String,
    val actionLabel: String,
    val action: () -> Unit
)

internal object RequirementIcons {
    val disclosure = Icons.Filled.PrivacyTip
    val location = Icons.Filled.LocationOn
    val phone = Icons.Filled.PhoneMissed
    val notifications = Icons.Filled.Notifications
    val contacts = Icons.Filled.Contacts
    val role = Icons.Filled.Security
    val composer = Icons.Filled.Sms
}

/** Number of setup steps that can ever be listed (see `missing` in LocationShareScreen). */
internal const val LOCATION_SETUP_STEPS = 7

/**
 * The setup checklist on a neutral surface (it used to be a red card). The first missing step
 * gets the filled button; the rest are tonal.
 */
@Composable
internal fun SetupChecklistCard(title: String, missing: List<Requirement>, needsCaller: Boolean) {
    UrCard(tone = CardTone.Low, contentPadding = PaddingValues(vertical = 16.dp)) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (missing.isNotEmpty()) {
                ChecklistProgress(
                    done = LOCATION_SETUP_STEPS - missing.size,
                    total = LOCATION_SETUP_STEPS,
                    label = stringResource(R.string.g2_loc_setup_progress)
                )
            }
        }
        var firstAction = true
        missing.forEach { requirement ->
            val filled = firstAction && requirement.actionLabel.isNotEmpty()
            if (requirement.actionLabel.isNotEmpty()) firstAction = false
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                IconTile(icon = requirement.icon, tone = TileTone.Tertiary)
                Text(requirement.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (requirement.actionLabel.isNotEmpty()) {
                    if (filled) {
                        Button(onClick = requirement.action) { Text(requirement.actionLabel) }
                    } else {
                        FilledTonalButton(onClick = requirement.action) { Text(requirement.actionLabel) }
                    }
                }
            }
        }
        if (needsCaller) {
            Text(
                stringResource(R.string.g2_loc_req_add_caller),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)
            )
        }
    }
}

/** Permissions list with one vocabulary (Allowed / Not allowed); only missing items get a button. */
@Composable
internal fun LocationPermissionsList(
    checks: LocationShareChecks,
    onLocation: () -> Unit,
    onNotifications: () -> Unit,
    onPhoneState: () -> Unit
) {
    val grant = stringResource(R.string.location_share_action_grant)
    SectionList {
        val locationDesc = stringResource(R.string.location_share_perm_location_desc)
        PermissionRow(
            icon = Icons.Filled.LocationOn,
            title = stringResource(R.string.location_share_perm_location_title),
            reason = when {
                checks.preciseLocation -> locationDesc + "\n" + stringResource(R.string.g2_loc_precise)
                checks.location -> locationDesc + "\n" + stringResource(R.string.g2_loc_approximate)
                else -> locationDesc
            },
            state = if (checks.location) PermissionState.Granted else PermissionState.Missing,
            actionLabel = grant,
            onAction = onLocation
        )
        if (checks.location && !checks.preciseLocation) {
            TextButton(
                onClick = onLocation,
                modifier = Modifier.padding(start = 64.dp, bottom = 8.dp)
            ) { Text(stringResource(R.string.location_share_perm_use_precise)) }
        }
        ListDivider()
        PermissionRow(
            icon = Icons.Filled.Notifications,
            title = stringResource(R.string.location_share_perm_notifications_title),
            reason = stringResource(R.string.location_share_perm_notifications_desc),
            state = if (checks.notifications) PermissionState.Granted else PermissionState.Missing,
            actionLabel = stringResource(R.string.location_share_action_allow),
            onAction = onNotifications
        )
        ListDivider()
        PermissionRow(
            icon = Icons.Filled.Phone,
            title = stringResource(R.string.location_share_perm_phone_title),
            reason = stringResource(R.string.location_share_perm_phone_desc),
            state = if (checks.phoneState) PermissionState.Granted else PermissionState.Missing,
            actionLabel = grant,
            onAction = onPhoneState
        )
        // SEND_SMS is only requested from a caller's "Automatic text message" consent dialog,
        // so it is always tied to a specific person the user chose: no button here.
        if (SmsLocationChannel.availableInBuild) {
            ListDivider()
            PermissionRow(
                icon = Icons.Filled.Sms,
                title = stringResource(R.string.location_share_perm_sms_title),
                reason = stringResource(R.string.location_share_perm_sms_desc),
                state = if (checks.sendSms) PermissionState.Granted else PermissionState.Missing
            )
        }
    }
}

/** "Location all the time": a separate, clearly optional card while it isn't allowed. */
@Composable
internal fun BackgroundLocationCard(granted: Boolean, enabled: Boolean, onAllow: () -> Unit) {
    if (granted) {
        SectionList {
            PermissionRow(
                icon = Icons.Filled.MyLocation,
                title = stringResource(R.string.location_share_perm_background_title),
                reason = stringResource(R.string.location_share_perm_background_desc),
                state = PermissionState.Granted
            )
        }
        return
    }
    UrCard(tone = CardTone.Tertiary) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.MyLocation, contentDescription = null)
                Text(
                    stringResource(R.string.location_share_perm_background_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                ImportanceBadge(Importance.Optional)
            }
            Text(stringResource(R.string.location_share_perm_background_desc), style = MaterialTheme.typography.bodyMedium)
            if (!enabled) {
                Text(stringResource(R.string.g2_loc_background_first), style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = onAllow, enabled = enabled) { Text(stringResource(R.string.location_share_action_grant)) }
            }
        }
    }
}

@StringRes
internal fun channelTitle(type: LocationChannelType): Int = when (type) {
    LocationChannelType.FAMILY_PUSH -> R.string.channel_family_push
    LocationChannelType.AUTO_SMS -> R.string.channel_auto_sms
    LocationChannelType.WHATSAPP_SERVER -> R.string.channel_whatsapp_auto
    LocationChannelType.TELEGRAM_SERVER -> R.string.channel_telegram
    LocationChannelType.TAP_TO_SEND -> R.string.channel_tap_to_send
}

/** One person on the list: avatar row with remove, then a switch per way of sending. */
@Composable
internal fun ContactCard(
    contact: LocationShareContact,
    checks: LocationShareChecks,
    /** This phone can use "Urgent Ring app" at all (verified number or a QR pairing): picks the setup hint. */
    familyVerified: Boolean = true,
    availability: (LocationChannelType) -> ChannelAvailability,
    onToggle: (LocationChannelType, Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val label = contact.displayName ?: contact.normalizedNumber
    val selected = ChannelSetCodec.decode(contact.channels)
    val lastOffered = if (contact.lastSentMillis > 0) {
        stringResource(
            R.string.location_share_last_prompted,
            DateUtils.getRelativeTimeSpanString(
                contact.lastSentMillis,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS
            ).toString()
        )
    } else {
        stringResource(R.string.location_share_not_prompted)
    }
    UrCard(tone = CardTone.Low, contentPadding = PaddingValues(0.dp)) {
        UrListItem(
            headline = label,
            supporting = if (contact.displayName != null) contact.normalizedNumber + "\n" + lastOffered else lastOffered,
            leading = { InitialsAvatar(label = contact.displayName) },
            trailing = {
                IconButton(onClick = onRemove) {
                    Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.location_share_remove, label))
                }
            }
        )
        ListDivider()
        Text(
            stringResource(R.string.location_share_send_by),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
        )
        LocationChannelType.entries.forEach { type ->
            val isSelected = type in selected
            val allowed = ChannelGates.current.isAllowed(type)
            val state = availability(type)
            // Channels not in this version aren't listed at all (unless somehow selected).
            if (state == ChannelAvailability.ComingSoon && !isSelected) return@forEach
            // Unavailable channels can still be switched off if they were selected earlier. A channel
            // locked by the plan stays tappable: the tap opens Plans (see onChannelToggle).
            val canTick = !allowed || when (state) {
                ChannelAvailability.ComingSoon -> false
                is ChannelAvailability.NeedsSetup ->
                    type == LocationChannelType.AUTO_SMS && state.reason == SetupReason.SMS_PERMISSION
                ChannelAvailability.Available -> true
            }
            val hint: String? = when {
                !allowed -> stringResource(
                    R.string.channel_needs_plan,
                    stringResource(planNameRes(PlanCatalog.requiredTier(type)))
                )
                state == ChannelAvailability.ComingSoon -> stringResource(R.string.channel_coming_soon)
                state is ChannelAvailability.NeedsSetup -> stringResource(
                    when (state.reason) {
                        SetupReason.NOT_PAIRED ->
                            if (familyVerified) R.string.channel_family_push_needs_pairing else R.string.channel_family_push_verify_first
                        SetupReason.NO_TELEPHONY -> R.string.channel_auto_sms_no_telephony
                        SetupReason.SMS_PERMISSION ->
                            if (isSelected) R.string.channel_auto_sms_needs_permission else R.string.channel_auto_sms_desc
                        SetupReason.TELEGRAM_NOT_LINKED -> R.string.channel_telegram_needs_link
                        SetupReason.SENDER_NAME -> R.string.channel_needs_sender_name
                        SetupReason.NUMBER_FORMAT -> R.string.channel_needs_e164
                        SetupReason.UNAVAILABLE_NOW -> R.string.feature_unavailable_now
                        SetupReason.KEY_CHANGED -> R.string.channel_family_push_key_changed
                    }
                )
                type.automatic && isSelected && !checks.backgroundLocation ->
                    stringResource(R.string.channel_auto_sms_needs_background)
                type == LocationChannelType.AUTO_SMS -> stringResource(R.string.channel_auto_sms_desc)
                type == LocationChannelType.FAMILY_PUSH -> stringResource(R.string.channel_family_push_desc)
                type == LocationChannelType.WHATSAPP_SERVER -> stringResource(R.string.channel_whatsapp_auto_desc)
                type == LocationChannelType.TELEGRAM_SERVER -> stringResource(R.string.channel_telegram_desc)
                type == LocationChannelType.TAP_TO_SEND -> stringResource(R.string.channel_tap_to_send_desc)
                else -> null
            }
            // Selected but won't be used as things stand: highlight why.
            val warn = isSelected &&
                (!allowed || state is ChannelAvailability.NeedsSetup || (type.automatic && !checks.backgroundLocation))
            ChannelRow(
                title = stringResource(channelTitle(type)),
                hint = hint,
                warn = warn,
                checked = isSelected,
                enabled = canTick || isSelected,
                onChange = { onToggle(type, it) }
            )
        }
    }
}

/**
 * A way of sending for one person. The whole row is one toggle; the hint turns error-coloured
 * only when a selected channel can't actually be used (a real problem, not a warning).
 */
@Composable
private fun ChannelRow(
    title: String,
    hint: String?,
    warn: Boolean,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A quiet note (caller ID, limits): never error text. */
@Composable
internal fun QuietNote(icon: ImageVector, text: String) {
    CalloutCard(tone = CardTone.Low, icon = icon, title = null, body = text)
}

@Preview(name = "Location sections light")
@Preview(name = "Location sections dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun LocationSectionsPreview() {
    val checks = LocationShareChecks(
        location = true,
        preciseLocation = false,
        backgroundLocation = false,
        phoneState = false,
        notifications = true,
        callScreeningRole = true,
        contacts = true,
        sendSms = false
    )
    UrgentRingTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SetupChecklistCard(
                title = "Almost ready",
                missing = listOf(Requirement(RequirementIcons.phone, "Allow detecting missed calls", "Allow") {}),
                needsCaller = true
            )
            LocationPermissionsList(checks, onLocation = {}, onNotifications = {}, onPhoneState = {})
            BackgroundLocationCard(granted = false, enabled = true, onAllow = {})
        }
    }
}
