package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/**
 * Card tones. Warnings use [Tertiary] (calm amber); [Error] is for genuine errors only.
 */
enum class CardTone { Filled, Tonal, Low, Outlined, Primary, Secondary, Tertiary, Error }

internal data class ToneColors(val container: Color, val content: Color)

@Composable
internal fun CardTone.colors(): ToneColors {
    val c = MaterialTheme.colorScheme
    return when (this) {
        CardTone.Filled -> ToneColors(c.surfaceContainerHighest, c.onSurface)
        CardTone.Tonal -> ToneColors(c.surfaceContainer, c.onSurface)
        CardTone.Low -> ToneColors(c.surfaceContainerLow, c.onSurface)
        CardTone.Outlined -> ToneColors(c.surface, c.onSurface)
        CardTone.Primary -> ToneColors(c.primaryContainer, c.onPrimaryContainer)
        CardTone.Secondary -> ToneColors(c.secondaryContainer, c.onSecondaryContainer)
        CardTone.Tertiary -> ToneColors(c.tertiaryContainer, c.onTertiaryContainer)
        CardTone.Error -> ToneColors(c.errorContainer, c.onErrorContainer)
    }
}

/** M3 card in one of the app's tones (16dp corners from `shapes.medium`). */
@Composable
fun UrCard(
    modifier: Modifier = Modifier,
    tone: CardTone = CardTone.Low,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val tc = tone.colors()
    val colors = CardDefaults.cardColors(containerColor = tc.container, contentColor = tc.content)
    val border = if (tone == CardTone.Outlined) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    } else {
        null
    }
    val inner: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content,
        )
    }
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            border = border,
            content = inner,
        )
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            border = border,
            content = inner,
        )
    }
}

/**
 * Icon + optional title + body, with optional actions underneath. Replaces the old
 * errorContainer "warning" cards: use [CardTone.Tertiary] for warnings, [CardTone.Low] for
 * quiet notes and [CardTone.Error] only for real errors.
 */
@Composable
fun CalloutCard(
    tone: CardTone,
    icon: ImageVector,
    title: String?,
    body: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    UrCard(modifier = modifier, tone = tone) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (title != null) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                }
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

@Preview(name = "Cards light")
@Preview(name = "Cards dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun CardsPreview() {
    UrgentRingTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            UrCard(tone = CardTone.Low) { Text("Low card") }
            UrCard(tone = CardTone.Outlined) { Text("Outlined card") }
            CalloutCard(
                tone = CardTone.Tertiary,
                icon = Icons.Outlined.WarningAmber,
                title = "Contacts access is off",
                body = "Rules that use contacts can't match callers.",
            ) { TextButton(onClick = {}) { Text("Fix") } }
            CalloutCard(
                tone = CardTone.Low,
                icon = Icons.Outlined.Info,
                title = null,
                body = "A quiet note.",
            )
        }
    }
}
