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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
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
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.telegram_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.plans_back))
                    }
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
            Text(stringResource(R.string.telegram_intro), style = MaterialTheme.typography.bodyMedium)

            if (!viewModel.tierAllows) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.telegram_needs_plan), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = onOpenPlans) { Text(stringResource(R.string.telegram_open_plans)) }
                    }
                }
            }

            state.notice?.let {
                Text(noticeText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (state.chats.isEmpty()) {
                                stringResource(R.string.telegram_none_linked)
                            } else {
                                pluralStringResource(R.plurals.telegram_linked_title, state.chats.size, state.chats.size)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        if (state.loading || state.busy) CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                    }
                    if (state.justLinked) {
                        Text(stringResource(R.string.telegram_linked_now), color = MaterialTheme.colorScheme.primary)
                    }
                    state.chats.forEach { chat ->
                        val label = stringResource(
                            when (chat.type) {
                                "private" -> R.string.telegram_chat_private
                                "group", "supergroup" -> R.string.telegram_chat_group
                                else -> R.string.telegram_chat_other
                            }
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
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
            }

            if (viewModel.tierAllows) {
                Button(
                    onClick = {
                        viewModel.createCode { link ->
                            if (!openUrl(context, link)) Toast.makeText(context, noApp, Toast.LENGTH_LONG).show()
                        }
                    },
                    enabled = !state.busy && state.chats.size < MAX_CHATS,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.telegram_get_code)) }
            }

            state.code?.let { code ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.telegram_code_label), style = MaterialTheme.typography.labelLarge)
                        SelectionContainer {
                            Text(code.code, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
                        }
                        Text(stringResource(R.string.telegram_private_steps), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = {
                            if (!openUrl(context, code.deepLink)) Toast.makeText(context, noApp, Toast.LENGTH_LONG).show()
                        }) { Text(stringResource(R.string.telegram_open_app)) }
                        Text(stringResource(R.string.telegram_group_steps, code.code), style = MaterialTheme.typography.bodyMedium)
                        code.expiresAtMillis?.let {
                            Text(
                                stringResource(R.string.telegram_code_expires, DateFormat.getTimeFormat(context).format(Date(it))),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (state.waiting) {
                            Text(stringResource(R.string.telegram_waiting), style = MaterialTheme.typography.bodyMedium)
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
