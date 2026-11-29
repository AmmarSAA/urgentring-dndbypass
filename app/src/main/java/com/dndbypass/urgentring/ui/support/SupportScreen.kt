@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.support

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.common.ChevronTrailing
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.theme.EmptyArtShape
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/**
 * "Support Urgent Ring": rate the app on Google Play or share it. No external payment links
 * (Google Play payments policy); paid plans go through Google Play Billing.
 */
@Composable
fun SupportScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    Scaffold(
        topBar = { UrTopAppBar(title = stringResource(R.string.support_title), onBack = onBack) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                IconTile(icon = Icons.Filled.Favorite, tone = TileTone.Primary, size = 80.dp, shape = EmptyArtShape)
                Text(
                    stringResource(R.string.g3_support_header),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    stringResource(R.string.support_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            SectionLabel(stringResource(R.string.g3_support_ways_label))
            SectionList {
                UrListItem(
                    headline = stringResource(R.string.support_rate),
                    supporting = stringResource(R.string.g3_support_rate_sub),
                    leading = { IconTile(Icons.Outlined.StarOutline) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.g3_opens_externally),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onClick = { openPlayListing(context) }
                )
                ListDivider()
                UrListItem(
                    headline = stringResource(R.string.support_share),
                    supporting = stringResource(R.string.g3_support_share_sub),
                    leading = { IconTile(Icons.Outlined.Share) },
                    trailing = { ChevronTrailing() },
                    onClick = { shareApp(context) }
                )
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

@Preview(name = "Support light")
@Preview(name = "Support dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SupportScreenPreview() {
    UrgentRingTheme { SupportScreen(onBack = {}) }
}
