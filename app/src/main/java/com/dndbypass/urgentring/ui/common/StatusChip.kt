package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.theme.PillShape
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

enum class BadgeTone { Ok, Warn, Neutral, Success }

/** 24dp pill with optional icon. Always carries words, never colour alone. */
@Composable
fun StatusBadge(text: String, tone: BadgeTone, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val c = MaterialTheme.colorScheme
    val x = UrgentRingTheme.extendedColors
    val (container, content) = when (tone) {
        BadgeTone.Ok -> c.tertiaryContainer to c.onTertiaryContainer
        BadgeTone.Warn -> c.errorContainer to c.onErrorContainer
        BadgeTone.Neutral -> c.surfaceContainerHighest to c.onSurfaceVariant
        BadgeTone.Success -> x.successContainer to x.onSuccessContainer
    }
    Row(
        modifier = modifier
            .heightIn(min = 24.dp)
            .clip(PillShape)
            .background(container)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1)
    }
}

/** Icon + words status line ("On · All set"). */
@Composable
fun StatusLine(text: String, icon: ImageVector, color: Color = LocalContentColor.current) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

enum class Importance { Required, Recommended, Optional }

/** Tonal importance badge. Never red: "Required" alone is not an error. */
@Composable
fun ImportanceBadge(importance: Importance, modifier: Modifier = Modifier) {
    val text = when (importance) {
        Importance.Required -> stringResource(R.string.common_importance_required)
        Importance.Recommended -> stringResource(R.string.common_importance_recommended)
        Importance.Optional -> stringResource(R.string.common_importance_optional)
    }
    val tone = when (importance) {
        Importance.Required -> BadgeTone.Ok
        Importance.Recommended -> BadgeTone.Neutral
        Importance.Optional -> BadgeTone.Neutral
    }
    StatusBadge(text = text, tone = tone, modifier = modifier)
}

@Preview(name = "Status light")
@Preview(name = "Status dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StatusPreview() {
    UrgentRingTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusBadge("Allowed", BadgeTone.Success, icon = Icons.Filled.CheckCircle)
            StatusBadge("Not allowed", BadgeTone.Warn)
            StatusBadge("Default", BadgeTone.Neutral)
            StatusLine("On · All set", Icons.Filled.CheckCircle)
            ImportanceBadge(Importance.Required)
            ImportanceBadge(Importance.Optional)
        }
    }
}
