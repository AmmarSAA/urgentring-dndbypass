@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.rules

import android.Manifest
import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.CallerRule
import com.dndbypass.urgentring.data.DEFAULT_RULE_KEY
import com.dndbypass.urgentring.ui.common.BadgeTone
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.ChevronTrailing
import com.dndbypass.urgentring.ui.common.EmptyState
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.InitialsAvatar
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.StatusBadge
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrLargeTopAppBar
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

@Composable
fun RulesListScreen(
    onAddRule: () -> Unit,
    onEditRule: (String) -> Unit,
    onOpenPermissions: () -> Unit,
    onBack: () -> Unit,
    viewModel: RulesViewModel = viewModel()
) {
    val context = LocalContext.current
    val rules by viewModel.rules.collectAsState()
    var refreshTick by remember { mutableIntStateOf(0) }
    OnResumeEffect { refreshTick++ }
    val contactsGranted = remember(refreshTick) { isPermissionGranted(context, Manifest.permission.READ_CONTACTS) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val defaultRule = rules.firstOrNull { it.numberOrDefault == DEFAULT_RULE_KEY }
    val specific = rules.filter { it.numberOrDefault != DEFAULT_RULE_KEY }
    // Only the seeded default exists: explain what rules are for, with one primary action.
    // (An empty list is the first frame before Room answers, so it isn't treated as "empty".)
    val onlyDefault = rules.isNotEmpty() && specific.isEmpty()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            UrLargeTopAppBar(
                title = stringResource(R.string.g2_rules_title),
                subtitle = stringResource(R.string.g2_rules_subtitle),
                onBack = onBack,
                scrollBehavior = scrollBehavior
            )
        },
        floatingActionButton = {
            if (!onlyDefault) {
                ExtendedFloatingActionButton(
                    onClick = onAddRule,
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.g2_rules_add)) }
                )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            // Extra bottom space so the FAB never covers the last rule.
            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!contactsGranted) {
                item(key = "contacts_warning") {
                    ContactsWarningCard(onOpenPermissions = onOpenPermissions)
                }
            }
            if (defaultRule != null) {
                item(key = "everyone_label") { SectionLabel(stringResource(R.string.g2_rules_everyone)) }
                item(key = defaultRule.numberOrDefault) {
                    SectionList {
                        RuleRow(rule = defaultRule, onClick = { onEditRule(defaultRule.numberOrDefault) })
                    }
                }
            }
            if (rules.isNotEmpty()) {
                item(key = "specific_label") {
                    SectionLabel(
                        stringResource(R.string.g2_rules_specific),
                        count = specific.size.takeIf { it > 0 }
                    )
                }
            }
            if (onlyDefault) {
                item(key = "empty") {
                    UrCard(tone = CardTone.Low, contentPadding = PaddingValues(0.dp)) {
                        EmptyState(
                            icon = Icons.Filled.PersonAdd,
                            title = stringResource(R.string.g2_rules_empty_title),
                            body = stringResource(R.string.g2_rules_empty_body),
                            primaryAction = stringResource(R.string.g2_rules_add) to onAddRule
                        )
                    }
                }
            } else if (specific.isNotEmpty()) {
                item(key = "specific_list") {
                    SectionList {
                        specific.forEachIndexed { index, rule ->
                            if (index > 0) ListDivider()
                            RuleRow(rule = rule, onClick = { onEditRule(rule.numberOrDefault) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactsWarningCard(onOpenPermissions: () -> Unit) {
    CalloutCard(
        tone = CardTone.Tertiary,
        icon = Icons.Filled.Contacts,
        title = stringResource(R.string.g2_rules_contacts_off_title),
        body = stringResource(R.string.g2_rules_contacts_off_body)
    ) {
        TextButton(onClick = onOpenPermissions) { Text(stringResource(R.string.g2_rules_open_permissions)) }
    }
}

/** What a rule does, in words plus a matching icon (never colour alone). */
@Composable
private fun ruleSummary(rule: CallerRule): Pair<String, ImageVector> {
    val isDefault = rule.numberOrDefault == DEFAULT_RULE_KEY
    return when {
        // A switched-off caller rule is skipped, so that number follows All callers (CallCounter).
        !rule.enabled && isDefault -> stringResource(R.string.g2_rule_default_off) to Icons.Filled.PauseCircle
        !rule.enabled -> stringResource(R.string.g2_rule_off) to Icons.Filled.PauseCircle
        rule.neverOverride -> stringResource(R.string.g2_rule_never) to Icons.Filled.Block
        else -> ringSentence(rule.thresholdCalls, rule.windowMinutes) to Icons.Filled.NotificationsActive
    }
}

/** "Rings through on the first call" / "Rings on the 3rd call within 10 min". */
@Composable
internal fun ringSentence(thresholdCalls: Int, windowMinutes: Int): String {
    if (thresholdCalls <= 1) return stringResource(R.string.g2_rule_rings_first)
    val ordinals = stringArrayResource(R.array.g2_ordinals)
    val ordinal = ordinals.getOrNull(thresholdCalls - 1) ?: thresholdCalls.toString()
    return stringResource(R.string.g2_rule_rings_nth, ordinal, windowMinutes)
}

@Composable
private fun RuleRow(rule: CallerRule, onClick: () -> Unit) {
    val isDefault = rule.numberOrDefault == DEFAULT_RULE_KEY
    val title = rule.displayName
        ?: if (isDefault) stringResource(R.string.g2_rules_all_callers) else rule.numberOrDefault
    val (summary, statusIcon) = ruleSummary(rule)
    UrListItem(
        headline = title,
        supporting = summary,
        onClick = onClick,
        leading = {
            if (isDefault) {
                IconTile(icon = Icons.Filled.Groups, tone = TileTone.Secondary)
            } else {
                InitialsAvatar(
                    label = rule.displayName,
                    tone = if (rule.enabled && !rule.neverOverride) TileTone.Primary else TileTone.Neutral
                )
            }
        },
        trailing = {
            if (isDefault) {
                StatusBadge(text = stringResource(R.string.g2_rules_default_badge), tone = BadgeTone.Neutral)
            } else {
                Icon(
                    statusIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ChevronTrailing()
        }
    )
}

@Preview(name = "Rule rows light")
@Preview(name = "Rule rows dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun RuleRowsPreview() {
    UrgentRingTheme {
        SectionList {
            RuleRow(CallerRule(DEFAULT_RULE_KEY, null, 3, 10, enabled = true), onClick = {})
            ListDivider()
            RuleRow(CallerRule("+923001234567", "Ammi", 1, 10, enabled = true), onClick = {})
            ListDivider()
            RuleRow(CallerRule("+922111000123", "Bank helpline", 3, 10, enabled = true, neverOverride = true), onClick = {})
        }
    }
}
