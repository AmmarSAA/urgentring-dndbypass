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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.ServerFeatures
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.billing.MembershipLogic
import com.dndbypass.urgentring.billing.PlanCardMode
import com.dndbypass.urgentring.billing.PlanCatalog
import com.dndbypass.urgentring.billing.FeatureGate
import com.dndbypass.urgentring.billing.PlanFeature
import com.dndbypass.urgentring.locationshare.channel.SmsLocationChannel
import com.dndbypass.urgentring.ui.common.BadgeTone
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.ChevronTrailing
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.StatusBadge
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrAlertDialog
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.common.UrTopAppBar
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
    val now = System.currentTimeMillis()
    val tier = MembershipLogic.effectiveTier(membership, now)
    val paidTier = MembershipLogic.paidTier(membership, now)
    // Launch promotion ("free during testing"): no prices, no buy buttons, nothing is sold.
    val promoActive = MembershipLogic.promoActive(membership, now)
    val currentProduct = PlanCatalog.productFor(paidTier)

    LaunchedEffect(Unit) { viewModel.load() }

    var confirmDelete by remember { mutableStateOf(false) }
    val deletedText = stringResource(R.string.plans_delete_done)

    val manageFailed = stringResource(R.string.notice_generic)
    fun openManage() {
        val url = PlanCatalog.manageSubscriptionsUrl(context.packageName, membership.productId ?: currentProduct)
        if (!openUrl(context, url)) Toast.makeText(context, manageFailed, Toast.LENGTH_LONG).show()
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            UrTopAppBar(
                title = stringResource(R.string.plans_title),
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Current plan summary.
            UrCard(tone = CardTone.Primary) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    IconTile(icon = Icons.Filled.WorkspacePremium, tone = TileTone.Primary, size = 48.dp)
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.plans_current, stringResource(planNameRes(tier))),
                            style = MaterialTheme.typography.titleMedium
                        )
                        val expires = membership.expiresAtMillis
                        if (paidTier != Tier.FREE && expires != null) {
                            Text(
                                stringResource(R.string.plans_paid_until, DateFormat.getMediumDateFormat(context).format(Date(expires))),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else if (promoActive) {
                            Text(stringResource(R.string.plans_promo_summary), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (billing.busy || billing.connecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 3.dp,
                            color = LocalContentColor.current
                        )
                    }
                }
            }

            billing.notice?.let { notice ->
                CalloutCard(tone = CardTone.Secondary, icon = Icons.Filled.Info, title = null, body = noticeText(notice)) {
                    TextButton(onClick = viewModel::clearNotice) { Text(stringResource(R.string.dev_close)) }
                }
            }

            if (!configured) {
                CalloutCard(
                    tone = CardTone.Low,
                    icon = Icons.Filled.Info,
                    title = null,
                    body = stringResource(R.string.plans_not_configured)
                )
            }

            if (promoActive) {
                CalloutCard(
                    tone = CardTone.Secondary,
                    icon = Icons.Filled.Info,
                    title = null,
                    body = stringResource(R.string.plans_promo_callout)
                )
            }

            SectionLabel(stringResource(R.string.g2_plans_section_plans))
            listOf(Tier.FREE, Tier.BASIC, Tier.PRO).forEach { planTier ->
                val mode = MembershipLogic.planCardMode(membership, now, planTier)
                val sold = mode == PlanCardMode.SOLD
                val planOffer = billing.offers[PlanCatalog.productFor(planTier)]?.takeIf { sold }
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
                    serverFeatures = membership.serverFeatures,
                    isCurrent = planTier == tier,
                    currentTier = tier,
                    priceIsAmount = planTier != Tier.FREE && planOffer != null,
                    priceText = when {
                        // The card title already says "Free"; no second "Free" line.
                        planTier == Tier.FREE -> null
                        mode == PlanCardMode.FREE_DURING_TESTING ->
                            stringResource(R.string.plans_promo_included, stringResource(planNameRes(planTier)))
                        mode == PlanCardMode.COMING_LATER -> stringResource(R.string.plans_coming_later)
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
                    purchasable = sold,
                    canBuy = sold && configured && !billing.busy && planTier != Tier.FREE && planOffer != null,
                    onBuy = {
                        val activity = context.findActivity()
                        val product = PlanCatalog.productFor(planTier)
                        if (activity != null && product != null) viewModel.purchase(activity, product)
                    }
                )
            }

            // Subscription terms: shown right with the plans, before anyone subscribes. While the
            // launch promotion runs nothing is sold, so they're left out; Manage / Restore stay
            // only for someone who already has a Play subscription (it keeps billing until cancelled).
            val ownsSubscription = billing.ownedProducts.isNotEmpty() || membership.productId != null
            if (!promoActive || ownsSubscription) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 4.dp)) {
                    if (!promoActive) {
                        listOf(R.string.plans_auto_renew, R.string.plans_cancel_info, R.string.plans_switch_down_info).forEach {
                            Text(
                                stringResource(it),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    // Stacked full-width so the labels never wrap inside the pill.
                    OutlinedButton(onClick = ::openManage, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.plans_manage)) }
                    OutlinedButton(
                        onClick = viewModel::restore,
                        enabled = configured && !billing.busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.plans_restore)) }
                }
            }

            UrCard(tone = CardTone.Low) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    IconTile(icon = Icons.Filled.CloudQueue)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.plans_how_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.plans_how_body), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.plans_how_stop), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            if (configured) {
                SectionLabel(stringResource(R.string.plans_connections_title))
                SectionList {
                    UrListItem(
                        headline = stringResource(R.string.plans_connect_telegram),
                        supporting = when {
                            !tier.includes(Tier.BASIC) -> stringResource(R.string.plans_needs_plan, stringResource(R.string.plan_name_basic))
                            membership.telegramLinked -> pluralStringResource(
                                R.plurals.plans_telegram_linked,
                                membership.telegramChatCount.coerceAtLeast(1),
                                membership.telegramChatCount.coerceAtLeast(1)
                            )
                            else -> stringResource(R.string.plans_telegram_not_linked)
                        },
                        leading = { IconTile(icon = Icons.AutoMirrored.Filled.Send, tone = TileTone.Primary) },
                        trailing = { ChevronTrailing() },
                        onClick = onOpenTelegram
                    )
                    // Switched off on the server: hidden, unless a number is still linked (so it can be unlinked).
                    if (FeatureGate.showOwnLinkEntry(membership.serverFeatures, membership.whatsAppOwnStatus)) {
                        ListDivider()
                        UrListItem(
                            headline = stringResource(R.string.plans_link_whatsapp),
                            supporting = when {
                                !membership.serverFeatures.waOwnLink -> stringResource(R.string.feature_unavailable_now)
                                // Pro isn't sold while the promotion runs: don't say "Needs Pro".
                                !tier.includes(Tier.PRO) && promoActive -> stringResource(R.string.plans_coming_later)
                                !tier.includes(Tier.PRO) -> stringResource(R.string.plans_needs_plan, stringResource(R.string.plan_name_pro))
                                membership.whatsAppOwnStatus == WhatsAppLinkState.OPEN ->
                                    stringResource(R.string.plans_whatsapp_status_open, membership.whatsAppOwnMasked.orEmpty())
                                membership.whatsAppOwnStatus == WhatsAppLinkState.NONE ||
                                    membership.whatsAppOwnStatus == WhatsAppLinkState.UNKNOWN ->
                                    stringResource(R.string.plans_whatsapp_status_none)
                                else -> stringResource(R.string.plans_whatsapp_status_problem)
                            },
                            leading = { IconTile(icon = Icons.Filled.Link, tone = TileTone.Primary) },
                            trailing = { ChevronTrailing() },
                            onClick = onOpenWhatsAppLink
                        )
                    }
                }

                // Server data deletion (User Data policy): uninstalling leaves it on the server.
                UrCard(tone = CardTone.Low) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.plans_delete_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.plans_delete_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
        UrAlertDialog(
            title = stringResource(R.string.plans_delete_confirm_title),
            text = stringResource(R.string.plans_delete_confirm_body),
            confirmLabel = stringResource(R.string.plans_delete_confirm),
            onConfirm = {
                confirmDelete = false
                viewModel.deleteServerData {
                    Toast.makeText(context, deletedText, Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = { confirmDelete = false },
            dismissLabel = stringResource(R.string.plans_delete_cancel),
            icon = Icons.Filled.DeleteForever,
            destructive = true
        )
    }
}

@Composable
private fun PlanCard(
    termsText: String?,
    planTier: Tier,
    serverFeatures: ServerFeatures,
    isCurrent: Boolean,
    currentTier: Tier,
    priceText: String?,
    priceIsAmount: Boolean,
    /** False while the launch promotion runs: no Subscribe / Switch button, no terms. */
    purchasable: Boolean,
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
            (feature != PlanFeature.AUTO_SMS || SmsLocationChannel.availableInBuild) &&
            // Features the server has switched off are not advertised.
            FeatureGate.offered(feature, serverFeatures)
    }
    UrCard(tone = if (isCurrent) CardTone.Primary else CardTone.Outlined) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(planNameRes(planTier)),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                if (isCurrent) {
                    StatusBadge(
                        text = stringResource(R.string.plans_current_label),
                        tone = BadgeTone.Ok,
                        icon = Icons.Filled.Check
                    )
                }
            }
            if (priceText != null) {
                if (priceIsAmount) {
                    Text(priceText, style = MaterialTheme.typography.titleLarge, color = if (isCurrent) LocalContentColor.current else MaterialTheme.colorScheme.primary)
                } else {
                    // "Loading…" / "not available" is a status note, not a price.
                    Text(priceText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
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
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = if (isCurrent) LocalContentColor.current else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(stringResource(planFeatureRes(feature)), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (planTier != Tier.FREE && !isCurrent && purchasable) {
                val name = stringResource(planNameRes(planTier))
                BlockButton(
                    text = if (currentTier == Tier.FREE) {
                        stringResource(R.string.plans_subscribe, name)
                    } else {
                        stringResource(R.string.plans_switch, name)
                    },
                    onClick = onBuy,
                    enabled = canBuy,
                    modifier = Modifier.padding(top = 8.dp)
                )
                if (termsText != null) {
                    Text(termsText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
