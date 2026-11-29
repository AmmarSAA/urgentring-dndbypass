package com.dndbypass.urgentring.screening

// Pure decision logic for WhatsApp (VoIP) calls, kept free of Android calls (Bundle,
// ContentResolver, PhoneNumberUtils) so it can be unit-tested on the JVM. WhatsAppCallListener
// reads the notification into a [CallNotificationFacts] and VoipCallerResolver feeds contact
// lookups into [WhatsAppCallLogic.chooseRuleKey]; everything that decides lives here.

/** Packages whose call notifications are watched: WhatsApp and WhatsApp Business. */
val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

/**
 * The structural (never textual — the text is localized) fields of a posted notification that
 * tell an incoming call apart from an ongoing/outgoing call, a missed-call notice or a summary.
 *
 * [callType] is the "android.callType" extra written by Notification.CallStyle (API 31+) and by
 * androidx NotificationCompat.CallStyle on every API level, or null when it is absent.
 */
data class CallNotificationFacts(
    val packageName: String,
    val category: String?,
    val template: String?,
    val callType: Int?,
    val hasFullScreenIntent: Boolean,
    val actionCount: Int,
    val showsChronometer: Boolean,
    val isGroupSummary: Boolean
)

enum class WhatsAppCallKind {
    /** Not a call notification at all (a message, a missed-call notice, a summary, another app). */
    NOT_A_CALL,

    /** A call is ringing on this phone — the only kind that may ever trigger an alert. */
    INCOMING,

    /** An answered, outgoing ("Calling… / Ringing…") or screening call: never counted, and it means
     *  any WhatsApp alert still sounding should stop (the user answered or is placing a call). */
    ONGOING_OR_OUTGOING
}

/** What WhatsAppCallListener does with a posted WhatsApp notification. */
enum class PostedAction {
    /** A call started ringing: count it (once) and maybe alert. */
    NEW_INCOMING_CALL,

    /** The same ringing call's notification was refreshed: keep its newest intents, count nothing. */
    UPDATE_RINGING,

    /** This ringing call's notification turned into something else: stop its alert. */
    STOP_THIS_CALL,

    /** A call is clearly in progress (answered, or the user is placing one): stop any WhatsApp alert. */
    STOP_ALL_WHATSAPP_ALERTS,

    IGNORE
}

/** A rule as far as WhatsApp caller matching cares (see CallCounter's resolveRule). */
data class RuleFlags(val enabled: Boolean, val neverOverride: Boolean)

/** What an Activity log row shows for a stored count key. */
data class LoggedCaller(val isWhatsApp: Boolean, val label: String?, val isUnknown: Boolean)

object WhatsAppCallLogic {

    // Values of Notification.CATEGORY_CALL and the CallStyle constants, spelled out so this file
    // compiles and tests without the Android stubs (and the same on every API level).
    const val CATEGORY_CALL = "call"
    const val CALL_TYPE_UNKNOWN = 0
    const val CALL_TYPE_INCOMING = 1
    const val CALL_TYPE_ONGOING = 2
    const val CALL_TYPE_SCREENING = 3
    private const val CALL_STYLE_TEMPLATE_SUFFIX = "\$CallStyle"

    /** Every WhatsApp call event key starts with this, so it can never collide with a SIM number key. */
    const val COUNT_KEY_PREFIX = "wa:"

    // Name keys (caller not resolvable to a number) get a second marker so an Activity log row can
    // tell "wa:+923001234567" (a number) from "wa:n:Ali" (a name).
    private const val NAME_KEY_PREFIX = "${COUNT_KEY_PREFIX}n:"

    // A "~" push name is chosen by the caller, not taken from the user's phone book, so it gets its
    // own marker and can never share a count with a saved contact's name key ("wa:p:Mom" vs "wa:n:Mom").
    private const val PUSH_NAME_KEY_PREFIX = "${COUNT_KEY_PREFIX}p:"

    /** Pooled key for WhatsApp callers with no name or number at all (only counted when withheld callers count). */
    const val UNKNOWN_COUNT_KEY = "${COUNT_KEY_PREFIX}__unknown__"

    private const val MIN_PHONE_DIGITS = 7
    private val whitespace = Regex("""\s+""")
    private val phoneChars = Regex("""^\+?[\d\s\-().]+$""")
    // Personal WhatsApp ids: "<country code + number>@s.whatsapp.net" (older builds: "@c.us").
    // Group ids ("<creator>-<timestamp>@g.us") and anything else are not a person's number.
    private val personalJid = Regex("""^\+?(\d{$MIN_PHONE_DIGITS,15})(?::\d+)?@(s\.whatsapp\.net|c\.us)$""")

    /**
     * Incoming vs. ongoing/outgoing vs. not a call. An outgoing WhatsApp call must never be
     * classified [WhatsAppCallKind.INCOMING] — that exact bug once happened for SIM calls.
     */
    fun classify(facts: CallNotificationFacts): WhatsAppCallKind {
        if (facts.packageName !in WHATSAPP_PACKAGES) return WhatsAppCallKind.NOT_A_CALL
        // Missed-call notices use CATEGORY_MISSED_CALL / a message category, never "call".
        val isCall = facts.category == CATEGORY_CALL ||
            facts.template?.endsWith(CALL_STYLE_TEMPLATE_SUFFIX) == true
        if (!isCall) return WhatsAppCallKind.NOT_A_CALL

        // CallStyle says it outright; trust it when present. This comes before the group-summary
        // check on purpose: current WhatsApp builds post the ringing call itself as the summary of
        // its own "call_notification_group" (flags include FLAG_GROUP_SUMMARY), seen on a Redmi
        // 9T / Android 12 in Nov 2026. Treating that as a bare bundle header ignored every call.
        when (facts.callType) {
            CALL_TYPE_INCOMING -> return WhatsAppCallKind.INCOMING
            CALL_TYPE_ONGOING, CALL_TYPE_SCREENING -> return WhatsAppCallKind.ONGOING_OR_OUTGOING
        }
        // Without a CallStyle type, a bundle header for grouped notifications carries no call of its own.
        if (facts.isGroupSummary) return WhatsAppCallKind.NOT_A_CALL

        // No (or an unknown) call type: older WhatsApp builds. A ringing call is the only call
        // notification that launches a full-screen screen and offers two buttons (decline +
        // answer); an outgoing or answered call has just "Hang up", no full-screen intent, and
        // usually a running timer. Anything that isn't clearly ringing is treated as not ringing.
        val looksIncoming = facts.hasFullScreenIntent && facts.actionCount >= 2 && !facts.showsChronometer
        return if (looksIncoming) WhatsAppCallKind.INCOMING else WhatsAppCallKind.ONGOING_OR_OUTGOING
    }

    /**
     * Whether a call notification clearly shows a call in progress (answered, or being placed)
     * rather than ringing: CallStyle says ongoing/screening, or a running call timer is shown.
     * A call notification that is merely "not clearly incoming" (older builds re-posting the
     * ringing notification without its full-screen intent) is NOT proof the ringing stopped.
     */
    fun showsCallInProgress(facts: CallNotificationFacts): Boolean {
        if (classify(facts) != WhatsAppCallKind.ONGOING_OR_OUTGOING) return false
        return facts.callType == CALL_TYPE_ONGOING || facts.callType == CALL_TYPE_SCREENING || facts.showsChronometer
    }

    /**
     * What a newly posted (or updated) WhatsApp notification means for a call alert.
     * [wasRinging] is whether this same notification key is a call we are tracking as ringing.
     */
    fun postedAction(facts: CallNotificationFacts, wasRinging: Boolean): PostedAction {
        val kind = classify(facts)
        return when {
            kind == WhatsAppCallKind.INCOMING -> if (wasRinging) PostedAction.UPDATE_RINGING else PostedAction.NEW_INCOMING_CALL
            showsCallInProgress(facts) -> PostedAction.STOP_ALL_WHATSAPP_ALERTS
            // The ringing notification was replaced in place by something that isn't a call
            // (e.g. a missed-call notice under the same key).
            wasRinging && kind == WhatsAppCallKind.NOT_A_CALL -> PostedAction.STOP_THIS_CALL
            else -> PostedAction.IGNORE
        }
    }

    /**
     * The phone number in a personal WhatsApp id ("923001234567@s.whatsapp.net"), as
     * "+923001234567" ready for PhoneNumberNormalizer, or null for groups and anything else.
     */
    fun numberFromJid(jid: String?): String? {
        val match = personalJid.matchEntire(jid?.trim() ?: return null) ?: return null
        return "+" + match.groupValues[1]
    }

    /**
     * Whether a notification title is a bare phone number (an unsaved caller, e.g.
     * "+92 300 1234567") rather than a name. Only then may it be normalized as a number.
     */
    fun looksLikePhoneNumber(title: String?): Boolean {
        val trimmed = title?.trim() ?: return false
        if (!phoneChars.matches(trimmed)) return false
        return trimmed.count { it.isDigit() } >= MIN_PHONE_DIGITS
    }

    /**
     * The caller's display name cleaned for matching and counting: trimmed, inner whitespace
     * collapsed, and WhatsApp's "~" push-name marker (an unsaved caller's own profile name)
     * dropped. Null when nothing usable is left.
     */
    fun cleanName(title: String?): String? {
        val collapsed = title?.replace(whitespace, " ")?.trim() ?: return null
        val withoutTilde = collapsed.trimStart('~', '∼').trim()
        return withoutTilde.ifEmpty { null }
    }

    /**
     * Whether a notification title is WhatsApp's "~" push name: an unsaved caller's own profile
     * name, picked by the caller. Such a name must never be matched to a saved contact.
     */
    fun isPushName(title: String?): Boolean {
        val trimmed = title?.trim() ?: return false
        return trimmed.startsWith('~') || trimmed.startsWith('∼')
    }

    /**
     * Whether VoipCallerResolver may fall back to looking the title up as a contact name: only
     * when nothing more exact resolved, the title is a real name, and it is not a "~" push name
     * (a stranger calling as "~Mom" must never get the saved contact Mom's rule).
     */
    fun mayMatchContactByName(title: String?, foundExactCandidates: Boolean): Boolean =
        !foundExactCandidates && cleanName(title) != null && !isPushName(title)

    /**
     * Picks which normalized number decides the rule, among every number the caller resolved to
     * (in preference order: WhatsApp's own account number first). Mirrors CallCounter: only
     * enabled rules count (a disabled rule falls back to "All callers"). If any candidate is an
     * enabled exclusion it wins — the user said "never ring for this person" — then any enabled
     * ring-through rule; otherwise the first candidate (which only the default rule can match).
     */
    fun chooseRuleKey(candidates: List<String>, rules: Map<String, RuleFlags>): String? {
        val distinct = candidates.distinct()
        val enabled = distinct.filter { rules[it]?.enabled == true }
        return enabled.firstOrNull { rules[it]?.neverOverride == true }
            ?: enabled.firstOrNull()
            ?: distinct.firstOrNull()
    }

    /**
     * Whether a name lookup is trustworthy: the name must belong to exactly one contact, or the
     * call might be counted against (or excluded by) a different person who shares the name.
     */
    fun isUnambiguous(contactIds: Collection<Long>): Boolean = contactIds.toSet().size == 1

    /**
     * The CallEvent key a WhatsApp call is counted under. Kept separate from SIM keys ("wa:"
     * prefix) so WhatsApp and SIM calls from the same person keep independent counts. A number
     * is preferred, then the cleaned name; null when the caller has neither (then it is pooled
     * under [UNKNOWN_COUNT_KEY], and only when hidden callers count — like a withheld SIM call).
     */
    fun countKey(normalizedNumber: String?, cleanedName: String?, isPushName: Boolean = false): String? = when {
        normalizedNumber != null -> COUNT_KEY_PREFIX + normalizedNumber
        cleanedName != null -> (if (isPushName) PUSH_NAME_KEY_PREFIX else NAME_KEY_PREFIX) + cleanedName
        else -> null
    }

    /**
     * How the Activity log shows a stored count key. SIM keys pass through (label = the key,
     * except the pooled hidden-caller key); WhatsApp keys are tagged and lose their prefix.
     */
    fun describeLoggedKey(key: String, simUnknownKey: String): LoggedCaller = when {
        key == UNKNOWN_COUNT_KEY -> LoggedCaller(isWhatsApp = true, label = null, isUnknown = true)
        key.startsWith(NAME_KEY_PREFIX) -> LoggedCaller(true, key.removePrefix(NAME_KEY_PREFIX), false)
        // Shown with WhatsApp's own "~" so a caller-chosen name doesn't pass for a saved contact.
        key.startsWith(PUSH_NAME_KEY_PREFIX) -> LoggedCaller(true, "~" + key.removePrefix(PUSH_NAME_KEY_PREFIX), false)
        key.startsWith(COUNT_KEY_PREFIX) -> LoggedCaller(true, key.removePrefix(COUNT_KEY_PREFIX), false)
        key == simUnknownKey -> LoggedCaller(isWhatsApp = false, label = null, isUnknown = true)
        else -> LoggedCaller(isWhatsApp = false, label = key, isUnknown = false)
    }
}
