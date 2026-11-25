@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.support

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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

/**
 * "Support Urgent Ring": rate the app on Google Play or share it. No external payment links
 * (Google Play payments policy); paid plans will come later through Google Play Billing.
 */
@Composable
fun SupportScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.support_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.location_share_back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(stringResource(R.string.support_body), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { openPlayListing(context) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.support_rate))
            }
            OutlinedButton(onClick = { shareApp(context) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.support_share))
            }
        }
    }
}

private fun playWebUrl(context: Context) = "https://play.google.com/store/apps/details?id=${context.packageName}"

/** Opens the Play Store app's listing, or the web listing if the Play Store app isn't there. */
private fun openPlayListing(context: Context) {
    val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${context.packageName}"))
        .setPackage("com.android.vending")
    try {
        context.startActivity(market)
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(playWebUrl(context))))
        } catch (e2: ActivityNotFoundException) {
            Toast.makeText(context, context.getString(R.string.support_no_app), Toast.LENGTH_LONG).show()
        }
    }
}

private fun shareApp(context: Context) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.support_share_text, playWebUrl(context)))
    try {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.support_share_chooser)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, context.getString(R.string.support_no_app), Toast.LENGTH_LONG).show()
    }
}
