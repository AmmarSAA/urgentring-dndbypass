package com.dndbypass.urgentring.ui.locationshare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * Prominent disclosure required by Google Play before requesting any location permission or
 * turning on location sharing. It must be accepted explicitly ("Continue"); back or "No thanks"
 * leaves everything off and requests nothing.
 */
@Composable
fun LocationDisclosureDialog(onContinue: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Filled.LocationOn, contentDescription = null) },
        title = { Text("Location sharing uses your location") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Urgent Ring collects location data to let you share your location with the contacts " +
                        "you pick after you miss a call from them, even when the app is closed or not in use.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Your location is only put into a message (SMS or WhatsApp) that you review and send " +
                        "yourself, to the people you choose. It is not sent to us or to anyone else, and it " +
                        "is not stored by Urgent Ring.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "You can turn this off or withdraw consent at any time on this screen.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = { Button(onClick = onContinue) { Text("Continue") } },
        dismissButton = { TextButton(onClick = onDecline) { Text("No thanks") } }
    )
}
