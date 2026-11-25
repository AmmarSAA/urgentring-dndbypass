package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/**
 * M3 alert dialog in the app style: optional icon in secondary (title is then centred),
 * [destructive] colours the confirm button with `error`. [content] is shown under [text].
 */
@Composable
fun UrAlertDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String? = null,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    content: (@Composable () -> Unit)? = null,
) {
    val c = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = icon?.let { { Icon(it, contentDescription = null, tint = c.secondary) } },
        title = {
            Text(
                title,
                textAlign = if (icon != null) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                if (content != null) content()
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(contentColor = c.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) { Text(confirmLabel) }
        },
        dismissButton = dismissLabel?.let { label ->
            { TextButton(onClick = onDismiss) { Text(label) } }
        },
        containerColor = c.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
    )
}

@Preview(name = "Dialog light")
@Preview(name = "Dialog dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DialogPreview() {
    UrgentRingTheme {
        UrAlertDialog(
            title = "Call screening needed",
            text = "Urgent Ring needs to be your call screening app to recognise callers.",
            confirmLabel = "Continue",
            onConfirm = {},
            onDismiss = {},
            dismissLabel = "Not now",
            icon = Icons.Outlined.PhoneInTalk,
        )
    }
}
