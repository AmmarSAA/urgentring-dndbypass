package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndbypass.urgentring.ui.theme.IconTileShape
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

enum class TileTone { Secondary, Primary, Tertiary, Error, Neutral, Success }

@Composable
internal fun TileTone.colors(): ToneColors {
    val c = MaterialTheme.colorScheme
    val x = UrgentRingTheme.extendedColors
    return when (this) {
        TileTone.Secondary -> ToneColors(c.secondaryContainer, c.onSecondaryContainer)
        TileTone.Primary -> ToneColors(c.primaryContainer, c.onPrimaryContainer)
        TileTone.Tertiary -> ToneColors(c.tertiaryContainer, c.onTertiaryContainer)
        TileTone.Error -> ToneColors(c.errorContainer, c.onErrorContainer)
        TileTone.Neutral -> ToneColors(c.surfaceContainerHighest, c.onSurfaceVariant)
        TileTone.Success -> ToneColors(x.successContainer, x.onSuccessContainer)
    }
}

/** `.li-icon`: decorative icon on a tonal rounded tile. */
@Composable
fun IconTile(
    icon: ImageVector,
    tone: TileTone = TileTone.Secondary,
    size: Dp = 40.dp,
    shape: Shape = IconTileShape,
) {
    val tc = tone.colors()
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(tc.container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tc.content, modifier = Modifier.size(size * 0.55f))
    }
}

/** Circle with up to two initials from [label]; falls back to [fallbackIcon] with no letters. */
@Composable
fun InitialsAvatar(
    label: String?,
    tone: TileTone = TileTone.Primary,
    size: Dp = 40.dp,
    fallbackIcon: ImageVector = Icons.Filled.Person,
) {
    val tc = tone.colors()
    val initials = initialsOf(label)
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(tc.container),
        contentAlignment = Alignment.Center,
    ) {
        if (initials != null) {
            Text(
                initials,
                color = tc.content,
                style = MaterialTheme.typography.titleMedium,
                fontSize = (size.value * 0.4f).sp,
                maxLines = 1,
            )
        } else {
            Icon(fallbackIcon, contentDescription = null, tint = tc.content, modifier = Modifier.size(size * 0.55f))
        }
    }
}

/** Initials from letters only, so phone numbers and "+1 555…" fall back to the icon. */
internal fun initialsOf(label: String?): String? {
    if (label.isNullOrBlank()) return null
    val words = label.trim().split(Regex("\\s+")).filter { it.firstOrNull()?.isLetter() == true }
    if (words.isEmpty()) return null
    val first = words.first().first()
    val second = if (words.size > 1) words.last().first() else null
    return buildString {
        append(first.uppercaseChar())
        if (second != null) append(second.uppercaseChar())
    }
}

/** M3 one/two-line list row: min 56dp, padding 16/12, 16dp gap. */
@Composable
fun UrListItem(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val clickModifier = if (onClick != null) {
        Modifier.clickable(enabled = enabled, onClick = onClick)
    } else {
        Modifier
    }
    ListRowLayout(
        headline = headline,
        supporting = supporting,
        leading = leading,
        trailing = trailing,
        enabled = enabled,
        modifier = modifier.then(clickModifier),
    )
}

@Composable
private fun ListRowLayout(
    headline: String,
    supporting: String?,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    enabled: Boolean,
    modifier: Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .alpha(if (enabled) 1f else 0.38f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (leading != null) leading()
        Column(Modifier.weight(1f)) {
            Text(
                headline,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    // No maxLines: supporting text carries reasons and warnings that must not be cut.
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailing != null) trailing()
    }
}

/** Trailing chevron for rows that navigate. Decorative. */
@Composable
fun ChevronTrailing() {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * Row with a trailing switch. The whole row is one `toggleable(role = Role.Switch)` node and
 * the Switch itself takes no clicks, so TalkBack reads the row as a single switch.
 */
@Composable
fun SwitchListItem(
    headline: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    extraTrailing: (@Composable () -> Unit)? = null,
) {
    ListRowLayout(
        headline = headline,
        supporting = supporting,
        leading = leading,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (extraTrailing != null) extraTrailing()
                // The row's 38% alpha already dims a disabled row; a disabled Switch on top would double-dim it.
                Switch(checked = checked, onCheckedChange = null)
            }
        },
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
    )
}

@Preview(name = "List rows light")
@Preview(name = "List rows dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ListRowsPreview() {
    UrgentRingTheme {
        SectionList(Modifier.padding(16.dp)) {
            UrListItem(
                headline = "Caller rules",
                supporting = "3 people can ring through",
                leading = { IconTile(Icons.Outlined.Notifications) },
                trailing = { ChevronTrailing() },
                onClick = {},
            )
            ListDivider()
            UrListItem(
                headline = "Mum",
                supporting = "Always rings",
                leading = { InitialsAvatar("Jane Doe") },
            )
            ListDivider()
            SwitchListItem(headline = "WhatsApp calls", checked = true, onCheckedChange = {})
            ListDivider()
            UrListItem(headline = "+1 555 0100", leading = { InitialsAvatar("+1 555 0100", tone = TileTone.Neutral) })
        }
    }
}
