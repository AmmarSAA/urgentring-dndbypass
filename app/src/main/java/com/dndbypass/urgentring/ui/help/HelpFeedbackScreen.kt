@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.help

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.common.PRIVACY_POLICY_URL

private const val SUPPORT_EMAIL = "contact@ammarsaa.com"

@Composable
fun HelpFeedbackScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Help & feedback") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                "Have an idea for the app, or run into a problem? We'd like to hear from you.",
                style = MaterialTheme.typography.bodyMedium
            )
            Button(
                onClick = { sendEmail(context, subject = "Urgent Ring — Feature request") },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Request a feature")
            }
            Button(
                onClick = { sendEmail(context, subject = "Urgent Ring — Feedback") },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Send feedback")
            }
            Text(
                "How Urgent Ring handles your data (call numbers, contacts and location stay on your phone " +
                    "unless you choose to send your location to someone) is explained in the privacy policy.",
                style = MaterialTheme.typography.bodyMedium
            )
            OutlinedButton(
                onClick = { openPrivacyPolicy(context) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Privacy policy")
            }
            // Descriptive use of the WhatsApp name only (WhatsApp calls ringing through); no endorsement implied.
            Text(
                stringResource(R.string.whatsapp_trademark_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun sendEmail(context: Context, subject: String) {
    val intent = Intent(Intent.ACTION_SENDTO).apply {
        data = Uri.parse("mailto:")
        putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, "\n\n---\n${deviceInfo(context)}")
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No email app found. Contact us at $SUPPORT_EMAIL", Toast.LENGTH_LONG).show()
    }
}

private fun openPrivacyPolicy(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No browser app found. The policy is at $PRIVACY_POLICY_URL", Toast.LENGTH_LONG).show()
    }
}

// Helps triage reports; contains no personal data (no numbers, contacts or location).
@Suppress("DEPRECATION")
private fun deviceInfo(context: Context): String {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrNull()
        .orEmpty()
    return "App version: $version\nAndroid: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
        "Device: ${Build.MANUFACTURER} ${Build.MODEL}"
}
