@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.plans

import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.billing.MembershipLogic
import com.dndbypass.urgentring.billing.PlanCatalog
import com.dndbypass.urgentring.billing.PlanFeature
import com.dndbypass.urgentring.locationshare.channel.SmsLocationChannel
import com.dndbypass.urgentring.ui.common.findActivity
import java.util.Date

/**
 * The paywall: Free / Basic / Pro with the price and billing period exactly as Google Play
 * reports them, auto-renewal and how to cancel, Restore purchases, and what the server does with
 * the user's data for the paid channels. Purchases go through Google Play Billing only.
 */
@Composable
fun PlansScreen(
    onBack: () -> Unit,
    onOpenTelegram: () -> Unit,
    onOpenWhatsAppLink: () -> Unit,
    viewModel: PlansViewModel = viewModel()
) {
    val context = LocalContext.current
    val billing by viewModel.billingState.collectAsState()
    val membership by viewModel.membership.collectAsState()
    val configured = viewModel.configured
    val tier = MembershipLogic.effectiveTier(membership, System.currentTimeMillis())
    val currentProduct = PlanCatalog.productFor(tier)

    LaunchedEffect(Unit) { viewModel.load() }

    var confirmDelete by remember { mutableStateOf(false) }
    val deletedText = stringResource(R.string.plans_delete_done)

    val manageFailed = stringResource(R.string.notice_generic)
    fun openManage() {
        val url = PlanCatalog.manageSubscriptionsUrl(context.packageName, membership.productId ?: currentProduct)
        if (!openUrl(context, url)) Toast.makeText(context, manageFailed, Toast.LENGTH_LONG).show()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.plans_title)) },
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
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.plans_current, stringResource(planNameRes(tier))),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        if (billing.busy || billing.connecting) CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                    }
                    val expires = membership.expiresAtMillis
                    if (tier != Tier.FREE && expires != null) {
                        Text(
                            stringResource(R.string.plans_paid_until, DateFormat.getMediumDateFormat(context).format(Date(expires))),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    billing.notice?.let { notice ->
                        Text(noticeText(notice), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        TextButton(onClick = viewModel::clearNotice) { Text(stringResource(R.string.dev_close)) }
                    }
                }
            }

            if (!configured) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.plans_not_configured), modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }

            listOf(Tier.FREE, Tier.BASIC, Tier.PRO).forEach { planTier ->
                val planOffer = billing.offers[PlanCatalog.productFor(planTier)]
                PlanCard(
                    // Price, billing period and auto-renewal right at the Subscribe button.
                    termsText = planOffer?.let { offer ->
                        val period = billingPeriodText(offer.billingPeriod)
                        if (period != null) {
                            stringResource(R.string.plans_card_terms, offer.formattedPrice, period)
                        } else {
                            stringResource(R.string.plans_card_terms_no_period, offer.formattedPrice)
                        }
                    },
                    planTier = planTier,
                    isCurrent = planTier == tier,
                    currentTier = tier,
                    priceText = when {
                        planTier == Tier.FREE -> stringResource(R.string.plans_free_price)
                        else -> {
                            val offer = billing.offers[PlanCatalog.productFor(planTier)]
                            when {
                                offer != null -> {
                                    val period = billingPeriodText(offer.billingPeriod)
                                    if (period != null) stringResource(R.string.plans_price_per_period, offer.formattedPrice, period) else offer.formattedPrice
                                }
                                billing.loadingOffers || billing.connecting -> stringResource(R.string.plans_price_loading)
                                else -> stringResource(R.string.plans_price_unavailable)
                            }
                        }
                    },
                    canBuy = configured && !billing.busy && planTier != Tier.FREE &&
                        billing.offers[PlanCatalog.productFor(planTier)] != null,
                    onBuy = {
                        val activity = context.findActivity()
                        val product = PlanCatalog.productFor(planTier)
                        if (activity != null && product != null) viewModel.purchase(activity, product)
                    }
                )
            }

            // Subscription terms: shown right with the plans, before anyone subscribes.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.plans_auto_renew), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.plans_cancel_info), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.plans_switch_down_info), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = ::openManage, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.plans_manage)) }
                    OutlinedButton(
                        onClick = viewModel::restore,
                        enabled = configured && !billing.busy,
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.plans_restore)) }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.plans_how_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.plans_how_body), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.plans_how_stop), style = MaterialTheme.typography.bodyMedium)
                }
            }

            if (configured) {
                Text(
                    stringResource(R.string.plans_connections_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        ConnectionRow(
                            icon = Icons.AutoMirrored.Filled.Send,
                            title = stringResource(R.string.plans_connect_telegram),
                            status = when {
                                !tier.includes(Tier.BASIC) -> stringResource(R.string.plans_needs_plan, stringResource(R.string.plan_name_basic))
                                membership.telegramLinked -> pluralStringResource(
                                    R.plurals.plans_telegram_linked,
                                    membership.telegramChatCount.coerceAtLeast(1),
                                    membership.telegramChatCount.coerceAtLeast(1)
                                )
                                else -> stringResource(R.string.plans_telegram_not_linked)
                            },
                            onClick = onOpenTelegram
                        )
                        HorizontalDivider()
                        ConnectionRow(
                            icon = Icons.Filled.Link,
                            title = stringResource(R.string.plans_link_whatsapp),
                            status = when {
                                !tier.includes(Tier.PRO) -> stringResource(R.string.plans_needs_plan, stringResource(R.string.plan_name_pro))
                                membership.whatsAppOwnStatus == WhatsAppLinkState.OPEN ->
                                    stringResource(R.string.plans_whatsapp_status_open, membership.whatsAppOwnMasked.orEmpty())
                                membership.whatsAppOwnStatus == WhatsAppLinkState.NONE ||
                                    membership.whatsAppOwnStatus == WhatsAppLinkState.UNKNOWN ->
                                    stringResource(R.string.plans_whatsapp_status_none)
                                else -> stringResource(R.string.plans_whatsapp_status_problem)
                            },
                            onClick = onOpenWhatsAppLink
                        )
                    }
                }

                // Server data deletion (User Data policy): uninstalling leaves it on the server.
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.plans_delete_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.plans_delete_body), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(
                            onClick = { confirmDelete = true },
                            enabled = !billing.busy && viewModel.hasServerData,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.plans_delete_button)) }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.plans_delete_confirm_title)) },
            text = { Text(stringResource(R.string.plans_delete_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    viewModel.deleteServerData {
                        Toast.makeText(context, deletedText, Toast.LENGTH_LONG).show()
                    }
                }) { Text(stringResource(R.string.plans_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.plans_delete_cancel)) }
            }
        )
    }
}

@Composable
private fun PlanCard(
    termsText: String?,
    planTier: Tier,
    isCurrent: Boolean,
    currentTier: Tier,
    priceText: String,
    canBuy: Boolean,
    onBuy: () -> Unit
) {
    val previous = when (planTier) {
        Tier.FREE -> null
        Tier.BASIC -> Tier.FREE
        Tier.PRO -> Tier.BASIC
    }
    val features = PlanFeature.entries.filter { feature ->
        feature.minimumTier == planTier &&
            // Automatic texts are only offered where the build has them.
            (feature != PlanFeature.AUTO_SMS || SmsLocationChannel.availableInBuild)
    }
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        border = if (isCurrent) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else CardDefaults.outlinedCardBorder()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(planNameRes(planTier)), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text(priceText, style = MaterialTheme.typography.titleMedium)
            }
            if (isCurrent) {
                Text(stringResource(R.string.plans_current_label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                if (previous == null) {
                    stringResource(R.string.plans_includes)
                } else {
                    stringResource(R.string.plans_everything_in, stringResource(planNameRes(previous)))
                },
                style = MaterialTheme.typography.labelLarge
            )
            features.forEach { feature ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(planFeatureRes(feature)), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (planTier != Tier.FREE && !isCurrent) {
                Button(onClick = onBuy, enabled = canBuy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    val name = stringResource(planNameRes(planTier))
                    Text(
                        if (currentTier == Tier.FREE) {
                            stringResource(R.string.plans_subscribe, name)
                        } else {
                            stringResource(R.string.plans_switch, name)
                        }
                    )
                }
                if (termsText != null) {
                    Text(termsText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ConnectionRow(icon: ImageVector, title: String, status: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
