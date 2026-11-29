@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.dashboard

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.ChevronTrailing
import com.dndbypass.urgentring.ui.common.HeroStatusCard
import com.dndbypass.urgentring.ui.common.HeroSwitchBar
import com.dndbypass.urgentring.ui.common.HeroTone
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.SwitchListItem
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.foundation.layout.PaddingValues

/** What Home shows about ring-through, derived only from the booleans the screen already reads. */
internal fun homeHeroTone(
    featureEnabled: Boolean,
    roleHeld: Boolean,
    whatsAppWorking: Boolean,
    contactsGranted: Boolean,
    notificationsEnabled: Boolean,
    whatsAppNeedsAccess: Boolean,
    whatsAppListenerStopped: Boolean = false,
    overlayMissing: Boolean = false
): HeroTone = when {
    !featureEnabled -> HeroTone.Off
    !roleHeld && !whatsAppWorking -> HeroTone.Blocked
    // WhatsApp-only (no call-screening role) still works, but phone calls can't ring: attention.
    !roleHeld || !contactsGranted || !notificationsEnabled || whatsAppNeedsAccess -> HeroTone.Attention
    // The listener was stopped by the phone, or the full-screen alert can't open over other apps.
    whatsAppListenerStopped || overlayMissing -> HeroTone.Attention
    else -> HeroTone.Ready
}

/** `.hero` on Home: status, one-sentence explanation and the Ring-through switch bar. */
@Composable
internal fun HomeHero(
    tone: HeroTone,
    body: String,
    featureEnabled: Boolean,
    onFeatureToggle: (Boolean) -> Unit
) {
    val (icon, status, title) = when (tone) {
        HeroTone.Ready -> Triple(Icons.Filled.NotificationsActive, R.string.g1_home_status_ready, R.string.g1_home_title_ready)
        HeroTone.Attention -> Triple(Icons.Filled.Warning, R.string.g1_home_status_attention, R.string.g1_home_title_attention)
        HeroTone.Blocked -> Triple(Icons.Filled.ErrorOutline, R.string.g1_home_status_blocked, R.string.g1_home_title_blocked)
        HeroTone.Off -> Triple(Icons.Filled.NotificationsOff, R.string.g1_home_status_off, R.string.g1_home_title_off)
    }
    HeroStatusCard(
        tone = tone,
        icon = icon,
        status = stringResource(status),
        title = stringResource(title),
        body = body
    ) {
        // The whole bar is the toggle (one TalkBack node: "Ring-through, switch, on").
        HeroSwitchBar(
            label = stringResource(R.string.g1_home_switch_label),
            checked = featureEnabled,
            onCheckedChange = onFeatureToggle,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

/** "Finish setup": one row per missing item the Dashboard already checks, and one button. */
@Composable
internal fun FinishSetupCard(
    roleHeld: Boolean,
    contactsGranted: Boolean,
    notificationsEnabled: Boolean,
    whatsAppNeedsAccess: Boolean,
    onFix: () -> Unit,
    whatsAppListenerStopped: Boolean = false,
    overlayMissing: Boolean = false
) {
    data class Missing(val icon: ImageVector, val title: Int, val why: Int, val required: Boolean)
    val missing = buildList {
        if (!roleHeld) add(Missing(Icons.Filled.Shield, R.string.g1_home_setup_role, R.string.g1_home_setup_role_why, true))
        if (!contactsGranted) add(Missing(Icons.Filled.Contacts, R.string.g1_home_setup_contacts, R.string.g1_home_setup_contacts_why, true))
        if (!notificationsEnabled) {
            add(Missing(Icons.Filled.NotificationsActive, R.string.g1_home_setup_notifications, R.string.g1_home_setup_notifications_why, false))
        }
        if (whatsAppNeedsAccess) {
            add(Missing(Icons.AutoMirrored.Filled.Chat, R.string.g1_home_setup_whatsapp, R.string.g1_home_setup_whatsapp_why, false))
        }
        if (whatsAppListenerStopped) {
            add(Missing(Icons.AutoMirrored.Filled.Chat, R.string.g1_home_setup_listener, R.string.g1_home_setup_listener_why, false))
        }
        if (overlayMissing) {
            add(Missing(Icons.Filled.Layers, R.string.g1_home_setup_overlay, R.string.g1_home_setup_overlay_why, true))
        }
    }
    UrCard(tone = CardTone.Low, contentPadding = PaddingValues(vertical = 16.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.g1_home_setup_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                pluralStringResource(R.plurals.g1_home_setup_left, missing.size, missing.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(4.dp))
        missing.forEach { item ->
            UrListItem(
                headline = stringResource(item.title),
                supporting = stringResource(item.why),
                leading = {
                    // Neutral tiles: the amber hero above and the "N left" count carry the urgency (red discipline).
                    IconTile(icon = item.icon, tone = TileTone.Neutral)
                }
            )
        }
        BlockButton(
            text = stringResource(R.string.g1_home_setup_fix),
            onClick = onFix,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)
        )
    }
}

/** Automatic location sharing banner. Policy: always visible while any caller gets it automatically. */
@Composable
internal fun AutoSharingCard(text: String, onClick: () -> Unit) {
    UrCard(tone = CardTone.Secondary, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            ChevronTrailing()
        }
    }
}

/** One of the two quick-action tiles under the hero. */
@Composable
internal fun QuickActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    UrCard(modifier = modifier, tone = CardTone.Low, onClick = onClick) {
        IconTile(icon = icon, tone = TileTone.Secondary, shape = CircleShape)
        Spacer(Modifier.size(10.dp))
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun AddTileRow(onAdd: () -> Unit, onDismiss: () -> Unit) {
    UrListItem(
        headline = stringResource(R.string.add_qs_tile_title),
        supporting = stringResource(R.string.add_qs_tile_desc),
        leading = { IconTile(Icons.Filled.ToggleOn) },
        trailing = {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.add_qs_tile_dismiss))
            }
        },
        onClick = onAdd
    )
}

@Composable
internal fun WhatsAppCallsRow(
    enabled: Boolean,
    needsAccess: Boolean,
    onToggle: (Boolean) -> Unit,
    onGrantAccess: () -> Unit,
    listenerStopped: Boolean = false,
    onFix: () -> Unit = {}
) {
    // TalkBack: "On, Notification access off" rather than just "On" while access is missing.
    val accessOffState = stringResource(R.string.whatsapp_calls_state_access_off)
    Column {
        SwitchListItem(
            headline = stringResource(R.string.whatsapp_calls_title),
            supporting = stringResource(R.string.whatsapp_calls_desc),
            checked = enabled,
            onCheckedChange = onToggle,
            leading = { IconTile(Icons.Filled.Call) },
            modifier = if (needsAccess) Modifier.semantics { stateDescription = accessOffState } else Modifier
        )
        if (needsAccess) {
            Column(Modifier.padding(start = 72.dp, end = 16.dp, bottom = 8.dp)) {
                // Recoverable setup warning: amber + icon, not red (red discipline).
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.whatsapp_calls_access_missing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                TextButton(onClick = onGrantAccess) {
                    Text(stringResource(R.string.whatsapp_calls_grant_access))
                }
            }
        } else if (listenerStopped) {
            Column(Modifier.padding(start = 72.dp, end = 16.dp, bottom = 8.dp)) {
                // Access is granted but the system isn't delivering calls: amber, recoverable.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.whatsapp_listener_stopped),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                TextButton(onClick = onFix) {
                    Text(stringResource(R.string.whatsapp_listener_fix))
                }
            }
        }
    }
}

/** Hidden-numbers switch row: one short line, with the long explanation behind the info button. */
@Composable
internal fun HiddenNumbersRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, onInfo: () -> Unit) {
    SwitchListItem(
        headline = stringResource(R.string.g1_home_hidden_title),
        supporting = stringResource(if (checked) R.string.g1_home_hidden_on else R.string.g1_home_hidden_off),
        checked = checked,
        onCheckedChange = onCheckedChange,
        leading = { IconTile(Icons.Filled.VisibilityOff) },
        extraTrailing = {
            IconButton(onClick = onInfo) {
                Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.g1_home_hidden_info_cd))
            }
        }
    )
}

@Composable
internal fun HiddenNumbersSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.g1_home_hidden_sheet_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.g1_home_hidden_sheet_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SheetParagraph(R.string.g1_home_hidden_sheet_off_title, R.string.g1_home_hidden_sheet_off_body)
            SheetParagraph(R.string.g1_home_hidden_sheet_on_title, R.string.g1_home_hidden_sheet_on_body)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.g1_home_hidden_sheet_done)) }
            }
        }
    }
}

@Composable
private fun SheetParagraph(title: Int, body: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
    }
}

@Preview(name = "Home pieces light")
@Preview(name = "Home pieces dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HomePiecesPreview() {
    UrgentRingTheme {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            HomeHero(HeroTone.Attention, "Repeat callers can ring through", featureEnabled = true, onFeatureToggle = {})
            FinishSetupCard(
                roleHeld = true,
                contactsGranted = false,
                notificationsEnabled = false,
                whatsAppNeedsAccess = false,
                onFix = {}
            )
            ListDivider()
        }
    }
}
