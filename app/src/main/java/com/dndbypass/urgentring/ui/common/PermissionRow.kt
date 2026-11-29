package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.theme.PillShape
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/** [Unverified]: Android can't read it (OEM switches); the user confirms it themselves. */
enum class PermissionState { Granted, Missing, Blocked, NotNeeded, Unverified }

/**
 * One permission / setup item: icon tile, title, reason, state words and an optional action.
 * Error colour is used ONLY for a Required item that isn't granted; everything else is tonal.
 */
@Composable
fun PermissionRow(
    icon: ImageVector,
    title: String,
    reason: String,
    state: PermissionState,
    modifier: Modifier = Modifier,
    importance: Importance? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    highlighted: Boolean = false,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val c = MaterialTheme.colorScheme
    val done = state == PermissionState.Granted || state == PermissionState.NotNeeded
    val requiredMissing = importance == Importance.Required && !done
    val stateText = when (state) {
        PermissionState.Granted -> stringResource(R.string.common_perm_allowed)
        PermissionState.Missing -> stringResource(R.string.common_perm_not_allowed)
        PermissionState.Blocked -> stringResource(R.string.common_perm_blocked)
        PermissionState.NotNeeded -> stringResource(R.string.common_perm_not_needed)
        PermissionState.Unverified -> stringResource(R.string.common_perm_unverified)
    }
    val tileTone = when {
        done -> TileTone.Success
        requiredMissing -> TileTone.Error
        else -> TileTone.Tertiary
    }
    val rowModifier = modifier
        .fillMaxWidth()
        .then(if (highlighted) Modifier.background(c.secondaryContainer) else Modifier)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .semantics { stateDescription = stateText }
        .heightIn(min = 72.dp)
        .padding(horizontal = 16.dp, vertical = 12.dp)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconTile(icon = icon, tone = tileTone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = c.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (importance != null && !done) ImportanceBadge(importance)
            }
            Text(reason, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            if (done) {
                StatusLine(
                    text = stateText,
                    icon = Icons.Filled.CheckCircle,
                    color = UrgentRingTheme.extendedColors.success,
                )
            } else {
                Text(
                    stateText,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (requiredMissing) c.error else c.onSurfaceVariant,
                )
                if (actionLabel != null && onAction != null) {
                    Spacer(Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(onClick = onAction) { Text(actionLabel) }
                        if (secondaryActionLabel != null && onSecondaryAction != null) {
                            TextButton(onClick = onSecondaryAction) { Text(secondaryActionLabel) }
                        }
                    }
                }
            }
        }
    }
}

/** `.progress`: "5 of 7" plus a rounded linear bar. */
@Composable
fun ChecklistProgress(done: Int, total: Int, label: String, modifier: Modifier = Modifier) {
    val fraction = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(
                stringResource(R.string.common_steps_progress, done, total),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(PillShape),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round,
        )
    }
}

@Preview(name = "Permission rows light")
@Preview(name = "Permission rows dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PermissionRowPreview() {
    UrgentRingTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ChecklistProgress(done = 5, total = 7, label = "Setup check")
            SectionList {
                PermissionRow(
                    icon = Icons.Outlined.Contacts,
                    title = "Contacts",
                    reason = "To recognise the people you choose.",
                    state = PermissionState.Missing,
                    importance = Importance.Required,
                    actionLabel = "Allow",
                    onAction = {},
                )
                ListDivider()
                PermissionRow(
                    icon = Icons.Outlined.Notifications,
                    title = "Notifications",
                    reason = "To show the urgent alert.",
                    state = PermissionState.Granted,
                    importance = Importance.Required,
                )
            }
        }
    }
}
