@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.plans

import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.HeroStatusCard
import com.dndbypass.urgentring.ui.common.HeroTone
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.theme.UrMono
import java.util.Date

@Composable
fun TelegramLinkScreen(
    onBack: () -> Unit,
    onOpenPlans: () -> Unit,
    viewModel: TelegramLinkViewModel = viewModel()
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()
    val noApp = stringResource(R.string.telegram_no_app)

    Scaffold(
        topBar = { UrTopAppBar(title = stringResource(R.string.telegram_title), onBack = onBack) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val linked = state.chats.isNotEmpty()
            HeroStatusCard(
                tone = if (linked) HeroTone.Ready else HeroTone.Attention,
                icon = Icons.AutoMirrored.Filled.Send,
                status = stringResource(if (linked) R.string.g2_link_status_connected else R.string.g2_link_status_not_connected),
                title = if (linked) {
                    pluralStringResource(R.plurals.telegram_linked_title, state.chats.size, state.chats.size)
                } else {
                    stringResource(R.string.telegram_none_linked)
                },
                body = stringResource(R.string.telegram_intro)
            ) {
                if (state.loading || state.busy) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp, color = LocalContentColor.current)
                }
                if (state.justLinked) {
                    Text(
                        stringResource(R.string.telegram_linked_now),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                state.chats.forEach { chat ->
                    val isGroup = chat.type == "group" || chat.type == "supergroup"
                    val label = stringResource(
                        when (chat.type) {
                            "private" -> R.string.telegram_chat_private
                            "group", "supergroup" -> R.string.telegram_chat_group
                            else -> R.string.telegram_chat_other
                        }
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        IconTile(icon = if (isGroup) Icons.Filled.Group else Icons.Filled.Person, tone = TileTone.Primary, size = 36.dp)
                        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        TextButton(onClick = { viewModel.remove(chat.chatId) }, enabled = !state.busy) {
                            Text(stringResource(R.string.telegram_remove))
                        }
                    }
                }
                if (state.chats.size > 1) {
                    OutlinedButton(onClick = { viewModel.remove(null) }, enabled = !state.busy) {
                        Text(stringResource(R.string.telegram_remove_all))
                    }
                }
                Text(stringResource(R.string.telegram_max), style = MaterialTheme.typography.bodySmall)
            }

            if (!viewModel.tierAllows) {
                CalloutCard(
                    tone = CardTone.Secondary,
                    icon = Icons.Filled.WorkspacePremium,
                    title = null,
                    body = stringResource(R.string.telegram_needs_plan)
                ) {
                    Button(onClick = onOpenPlans) { Text(stringResource(R.string.telegram_open_plans)) }
                }
            }

            state.notice?.let {
                CalloutCard(tone = CardTone.Error, icon = Icons.Filled.ErrorOutline, title = null, body = noticeText(it))
            }

            if (viewModel.tierAllows) {
                BlockButton(
                    text = stringResource(R.string.telegram_get_code),
                    onClick = {
                        viewModel.createCode { link ->
                            if (!openUrl(context, link)) Toast.makeText(context, noApp, Toast.LENGTH_LONG).show()
                        }
                    },
                    enabled = !state.busy && state.chats.size < MAX_CHATS
                )
            }

            state.code?.let { code ->
                UrCard(tone = CardTone.Tonal) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.telegram_code_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        SelectionContainer {
                            Text(
                                code.code,
                                style = MaterialTheme.typography.displaySmall,
                                fontFamily = UrMono,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(stringResource(R.string.telegram_private_steps), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = {
                            if (!openUrl(context, code.deepLink)) Toast.makeText(context, noApp, Toast.LENGTH_LONG).show()
                        }) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(stringResource(R.string.telegram_open_app), modifier = Modifier.padding(start = 8.dp))
                        }
                        Text(stringResource(R.string.telegram_group_steps, code.code), style = MaterialTheme.typography.bodyMedium)
                        code.expiresAtMillis?.let {
                            Text(
                                stringResource(R.string.telegram_code_expires, DateFormat.getTimeFormat(context).format(Date(it))),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (state.waiting) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(stringResource(R.string.telegram_waiting), style = MaterialTheme.typography.bodyMedium)
                            }
                        } else {
                            TextButton(onClick = viewModel::refresh) { Text(stringResource(R.string.telegram_refresh)) }
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_CHATS = 3
