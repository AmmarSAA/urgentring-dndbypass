package com.dndbypass.urgentring.ui.plans

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.tooling.preview.Preview
import com.dndbypass.urgentring.ui.theme.PillShape
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.billing.BillingPeriod
import com.dndbypass.urgentring.billing.MembershipNotice
import com.dndbypass.urgentring.billing.PlanFeature

@StringRes
fun planNameRes(tier: Tier): Int = when (tier) {
    Tier.FREE -> R.string.plan_name_free
    Tier.BASIC -> R.string.plan_name_basic
    Tier.PRO -> R.string.plan_name_pro
}

@StringRes
fun planFeatureRes(feature: PlanFeature): Int = when (feature) {
    PlanFeature.RING_THROUGH -> R.string.plans_feature_ring_through
    PlanFeature.WHATSAPP_CALLS -> R.string.plans_feature_whatsapp_calls
    PlanFeature.QUICK_TILE -> R.string.plans_feature_quick_tile
    PlanFeature.FAMILY_PUSH -> R.string.plans_feature_family_push
    PlanFeature.TAP_TO_SEND -> R.string.plans_feature_tap_to_send
    PlanFeature.WHATSAPP_SHARED -> R.string.plans_feature_whatsapp_shared
    PlanFeature.TELEGRAM -> R.string.plans_feature_telegram
    PlanFeature.AUTO_SMS -> R.string.plans_feature_auto_sms
    PlanFeature.WHATSAPP_OFFICIAL -> R.string.plans_feature_whatsapp_official
    PlanFeature.WHATSAPP_OWN_NUMBER -> R.string.plans_feature_whatsapp_own
    PlanFeature.PRIORITY -> R.string.plans_feature_priority
}

/** "month", "3 months", ... for an ISO period from Google Play; null if it can't be read. */
@Composable
fun billingPeriodText(iso: String): String? {
    val period = BillingPeriod.parse(iso) ?: return null
    val res = when (period.unit) {
        BillingPeriod.PeriodUnit.DAY -> R.plurals.plans_period_day
        BillingPeriod.PeriodUnit.WEEK -> R.plurals.plans_period_week
        BillingPeriod.PeriodUnit.MONTH -> R.plurals.plans_period_month
        BillingPeriod.PeriodUnit.YEAR -> R.plurals.plans_period_year
    }
    return pluralStringResource(res, period.count, period.count)
}

@Composable
fun noticeText(notice: MembershipNotice): String = when (notice.kind) {
    MembershipNotice.Kind.PLAN_ACTIVE -> stringResource(R.string.notice_plan_active)
    MembershipNotice.Kind.RESTORED -> stringResource(R.string.notice_restored)
    MembershipNotice.Kind.NOTHING_TO_RESTORE -> stringResource(R.string.notice_nothing_to_restore)
    MembershipNotice.Kind.PENDING -> stringResource(R.string.notice_pending)
    MembershipNotice.Kind.NOT_CONFIGURED -> stringResource(R.string.notice_not_configured)
    MembershipNotice.Kind.NETWORK -> stringResource(R.string.notice_network)
    MembershipNotice.Kind.PURCHASE_IN_USE -> {
        val minutes = ((notice.retryAfterSec ?: 900) + 59) / 60
        pluralStringResource(R.plurals.notice_purchase_in_use, minutes, minutes)
    }
    MembershipNotice.Kind.RESTORE_LIMITED -> stringResource(R.string.notice_restore_limited)
    MembershipNotice.Kind.PURCHASE_INVALID -> stringResource(R.string.notice_purchase_invalid)
    MembershipNotice.Kind.PURCHASE_ELSEWHERE -> stringResource(R.string.notice_purchase_elsewhere)
    MembershipNotice.Kind.RATE_LIMITED -> stringResource(R.string.notice_rate_limited)
    MembershipNotice.Kind.TIER_REQUIRED ->
        stringResource(R.string.notice_tier_required, stringResource(planNameRes(notice.requiredTier ?: Tier.BASIC)))
    MembershipNotice.Kind.FEATURE_DISABLED -> stringResource(R.string.feature_unavailable_now)
    MembershipNotice.Kind.CONFLICT -> stringResource(R.string.notice_conflict)
    MembershipNotice.Kind.UNAVAILABLE -> stringResource(R.string.notice_unavailable)
    MembershipNotice.Kind.BILLING_UNAVAILABLE -> stringResource(R.string.notice_billing_unavailable)
    MembershipNotice.Kind.PRODUCT_UNAVAILABLE -> stringResource(R.string.notice_product_unavailable)
    MembershipNotice.Kind.ALREADY_OWNED -> stringResource(R.string.notice_already_owned)
    MembershipNotice.Kind.FREE_DURING_TESTING -> stringResource(R.string.notice_free_during_testing)
    MembershipNotice.Kind.SERVER_ERROR -> stringResource(R.string.notice_server_error)
    MembershipNotice.Kind.GENERIC -> stringResource(R.string.notice_generic)
}

/** A small pill with the plan name ("Pro plan"). Signature is shared with the Dashboard: keep it. */
@Composable
fun PlanBadge(tier: Tier, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val (container, content) = when (tier) {
        Tier.FREE -> c.surfaceContainerHighest to c.onSurfaceVariant
        Tier.BASIC -> c.secondaryContainer to c.onSecondaryContainer
        Tier.PRO -> c.tertiaryContainer to c.onTertiaryContainer
    }
    Surface(color = container, contentColor = content, shape = PillShape, modifier = modifier.heightIn(min = 24.dp)) {
        Text(
            stringResource(R.string.plan_badge, stringResource(planNameRes(tier))),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Preview(name = "Plan badges light")
@Preview(name = "Plan badges dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PlanBadgePreview() {
    UrgentRingTheme {
        Surface {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tier.entries.forEach { PlanBadge(it) }
            }
        }
    }
}

/** Opens [url] in a browser / the matching app; false if nothing can open it. */
fun openUrl(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: ActivityNotFoundException) {
    false
} catch (e: SecurityException) {
    false
}
