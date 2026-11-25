@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.help

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.common.ChevronTrailing
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.PRIVACY_POLICY_URL
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

private const val SUPPORT_EMAIL = "contact@ammarsaa.com"

private data class Faq(@StringRes val question: Int, @StringRes val answer: Int)

private val FAQS = listOf(
    Faq(R.string.g3_help_faq1_q, R.string.g3_help_faq1_a),
    Faq(R.string.g3_help_faq2_q, R.string.g3_help_faq2_a),
    Faq(R.string.g3_help_faq3_q, R.string.g3_help_faq3_a),
)

@Composable
fun HelpFeedbackScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            UrTopAppBar(
                title = stringResource(R.string.g3_help_title),
                onBack = onBack,
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionLabel(stringResource(R.string.g3_help_faq_label))
            SectionList {
                FAQS.forEachIndexed { index, faq ->
                    if (index > 0) ListDivider()
                    FaqItem(faq)
                }
            }

            SectionLabel(stringResource(R.string.g3_help_contact_label), modifier = Modifier.padding(top = 8.dp))
            Text(
                stringResource(R.string.g3_help_contact_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
            SectionList {
                UrListItem(
                    headline = stringResource(R.string.g3_help_request_feature),
                    supporting = stringResource(R.string.g3_help_request_feature_sub),
                    leading = { IconTile(Icons.Outlined.Lightbulb) },
                    trailing = { ChevronTrailing() },
                    onClick = { sendEmail(context, subject = context.getString(R.string.g3_help_subject_feature)) }
                )
                ListDivider()
                UrListItem(
                    headline = stringResource(R.string.g3_help_send_feedback),
                    supporting = stringResource(R.string.g3_help_send_feedback_sub),
                    leading = { IconTile(Icons.Outlined.Feedback) },
                    trailing = { ChevronTrailing() },
                    onClick = { sendEmail(context, subject = context.getString(R.string.g3_help_subject_feedback)) }
                )
            }
            Text(
                stringResource(R.string.g3_help_email_note, SUPPORT_EMAIL),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            SectionLabel(stringResource(R.string.g3_help_privacy_label), modifier = Modifier.padding(top = 8.dp))
            SectionList {
                UrListItem(
                    headline = stringResource(R.string.g3_help_privacy),
                    supporting = stringResource(R.string.g3_help_privacy_sub),
                    leading = { IconTile(Icons.Outlined.PrivacyTip) },
                    trailing = { OpensExternallyIcon() },
                    onClick = { openPrivacyPolicy(context) }
                )
            }

            // Descriptive use of the WhatsApp name only (WhatsApp calls ringing through); no endorsement implied.
            Text(
                stringResource(R.string.whatsapp_trademark_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun OpensExternallyIcon() {
    Icon(
        Icons.AutoMirrored.Filled.OpenInNew,
        contentDescription = stringResource(R.string.g3_opens_externally),
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** Static, display-only expander. */
@Composable
private fun FaqItem(faq: Faq) {
    var expanded by rememberSaveable(faq.question) { mutableStateOf(false) }
    val stateText = stringResource(if (expanded) R.string.g3_help_faq_collapse else R.string.g3_help_faq_expand)
    Column {
        UrListItem(
            headline = stringResource(faq.question),
            trailing = {
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            onClick = { expanded = !expanded },
            modifier = Modifier.semantics { stateDescription = stateText }
        )
        AnimatedVisibility(visible = expanded) {
            Text(
                stringResource(faq.answer),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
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
        Toast.makeText(context, context.getString(R.string.g3_help_no_email, SUPPORT_EMAIL), Toast.LENGTH_LONG).show()
    }
}

private fun openPrivacyPolicy(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, context.getString(R.string.g3_help_no_browser, PRIVACY_POLICY_URL), Toast.LENGTH_LONG).show()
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

@Preview(name = "Help light")
@Preview(name = "Help dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HelpFeedbackScreenPreview() {
    UrgentRingTheme { HelpFeedbackScreen(onBack = {}) }
}
