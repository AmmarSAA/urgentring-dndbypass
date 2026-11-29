@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.debuglog

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.BuildConfig
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.DebugLogEntry
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.BottomActionBar
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.EmptyState
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.theme.UrMono
import kotlinx.coroutines.launch

@Composable
fun DebugLogScreen(onBack: () -> Unit, viewModel: DebugLogViewModel = viewModel()) {
    val context = LocalContext.current
    val entries by viewModel.entries.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showDeveloperSettings by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    if (showDeveloperSettings) DeveloperSettingsDialog(onDismiss = { showDeveloperSettings = false })

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            UrTopAppBar(
                title = stringResource(R.string.g3_debug_title),
                onBack = onBack,
                scrollBehavior = scrollBehavior,
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.g3_debug_more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (BuildConfig.DEBUG) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.dev_settings_button)) },
                                    onClick = {
                                        menuOpen = false
                                        showDeveloperSettings = true
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.g3_debug_clear)) },
                                onClick = {
                                    menuOpen = false
                                    viewModel.clear()
                                }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            BottomActionBar {
                BlockButton(
                    text = stringResource(R.string.g3_debug_copy),
                    icon = Icons.Filled.ContentCopy,
                    onClick = {
                        copyLogsToClipboard(context, entries)
                        val message = context.getString(R.string.g3_debug_copied, entries.size)
                        scope.launch { snackbarHostState.showSnackbar(message) }
                    }
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            item(key = "intro") {
                CalloutCard(
                    tone = CardTone.Low,
                    icon = Icons.Outlined.Info,
                    title = null,
                    body = stringResource(R.string.g3_debug_intro),
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            if (entries.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = Icons.Outlined.Description,
                        title = stringResource(R.string.g3_debug_empty_title),
                        body = stringResource(R.string.g3_debug_empty_body)
                    )
                }
            }
            items(entries, key = { it.id }) { entry -> LogLine(DebugLogger.format(entry)) }
        }
    }
}

/** Monospace log line; lines reporting a failure get the error container (visual only). */
@Composable
private fun LogLine(text: String) {
    val failed = text.contains("FAILED")
    val colors = MaterialTheme.colorScheme
    val rowModifier = if (failed) {
        Modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(colors.errorContainer)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(rowModifier)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (failed) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = stringResource(R.string.g3_debug_failed_line),
                tint = colors.onErrorContainer,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(14.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = UrMono,
            color = if (failed) colors.onErrorContainer else colors.onSurface
        )
    }
}

private fun copyLogsToClipboard(context: Context, entries: List<DebugLogEntry>) {
    val text = entries.reversed().joinToString("\n") { DebugLogger.format(it) }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.g3_debug_clip_label), text))
}
