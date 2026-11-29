package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import com.dndbypass.urgentring.ui.theme.IconTileShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/**
 * Ready = primaryContainer, Attention = tertiaryContainer (amber), Blocked = neutral card
 * with an error-tinted icon tile and status, Off = neutral card.
 */
enum class HeroTone { Ready, Attention, Blocked, Off }

/** Big status card at the top of Home / Location / link screens (28dp corners). */
@Composable
fun HeroStatusCard(
    tone: HeroTone,
    icon: ImageVector,
    status: String,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val (container, onContainer) = when (tone) {
        HeroTone.Ready -> c.primaryContainer to c.onPrimaryContainer
        HeroTone.Attention -> c.tertiaryContainer to c.onTertiaryContainer
        HeroTone.Blocked -> c.surfaceContainerHigh to c.onSurface
        HeroTone.Off -> c.surfaceContainerHigh to c.onSurface
    }
    val tileTone = when (tone) {
        HeroTone.Ready -> TileTone.Primary
        HeroTone.Attention -> TileTone.Tertiary
        HeroTone.Blocked -> TileTone.Error
        HeroTone.Off -> TileTone.Neutral
    }
    val statusColor = when (tone) {
        HeroTone.Blocked -> c.error
        HeroTone.Off -> c.onSurfaceVariant
        else -> onContainer
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // On the coloured cards the tile sits on the container itself, so use the
                // surface-lowest tile for contrast; neutral cards get the tonal tile.
                if (tone == HeroTone.Ready || tone == HeroTone.Attention) {
                    HeroIconTile(icon, onContainer)
                } else {
                    IconTile(icon = icon, tone = tileTone, size = 48.dp)
                }
                Column(Modifier.weight(1f)) {
                    Text(status, style = MaterialTheme.typography.labelLarge, color = statusColor)
                    Text(title, style = MaterialTheme.typography.titleLarge)
                }
            }
            if (body != null) {
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
            content()
        }
    }
}

@Composable
private fun HeroIconTile(icon: ImageVector, tint: Color) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(IconTileShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.6f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
    }
}

/**
 * `.hm-switchbar`: pill-shaped row with a label and switch, placed inside a hero card. The
 * whole bar is one `toggleable(role = Role.Switch)` node; the Switch takes no clicks.
 */
@Composable
fun HeroSwitchBar(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Preview(name = "Hero light")
@Preview(name = "Hero dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HeroPreview() {
    UrgentRingTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HeroStatusCard(
                tone = HeroTone.Ready,
                icon = Icons.Filled.NotificationsActive,
                status = "On · All set",
                title = "Urgent calls will ring",
                body = "Chosen callers ring through Do Not Disturb.",
            ) { HeroSwitchBar(label = "Urgent Ring", checked = true, onCheckedChange = {}) }
            HeroStatusCard(
                tone = HeroTone.Attention,
                icon = Icons.Filled.CheckCircle,
                status = "On · Needs attention",
                title = "Finish setup",
            )
            HeroStatusCard(
                tone = HeroTone.Blocked,
                icon = Icons.Filled.NotificationsActive,
                status = "Not working",
                title = "Call screening is off",
            )
            HeroStatusCard(
                tone = HeroTone.Off,
                icon = Icons.Filled.NotificationsActive,
                status = "Off",
                title = "Urgent Ring is off",
            ) { HeroSwitchBar(label = "Urgent Ring", checked = false, onCheckedChange = {}) }
        }
    }
}
