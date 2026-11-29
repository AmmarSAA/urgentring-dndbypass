package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

private val BlockShape = RoundedCornerShape(24.dp)

/** Full-width 48dp button (filled, or tonal when [tonal]). */
@Composable
fun BlockButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    tonal: Boolean = false,
) {
    val inner: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text)
    }
    val m = modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
    if (tonal) {
        FilledTonalButton(onClick = onClick, modifier = m, enabled = enabled, shape = BlockShape, content = inner)
    } else {
        Button(onClick = onClick, modifier = m, enabled = enabled, shape = BlockShape, content = inner)
    }
}

/**
 * Action bar pinned to the bottom of a screen (pass it as Scaffold `bottomBar`). Sits above
 * the navigation bar and the keyboard, with a top outlineVariant divider.
 */
@Composable
fun BottomActionBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = modifier.fillMaxWidth()) {
        Column(
            Modifier
                .navigationBarsPadding()
                .imePadding(),
        ) {
            ListDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

@Preview(name = "Buttons light")
@Preview(name = "Buttons dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ButtonsPreview() {
    UrgentRingTheme {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BlockButton(text = "Open settings", onClick = {}, icon = Icons.AutoMirrored.Filled.OpenInNew)
                BlockButton(text = "Finish setup", onClick = {}, tonal = true)
            }
            BottomActionBar {
                TextButton(onClick = {}) { Text("Not now") }
                Button(onClick = {}) { Text("Allow") }
            }
        }
    }
}
