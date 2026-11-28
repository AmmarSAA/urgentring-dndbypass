package com.dndbypass.urgentring.locationshare.family.v2

/**
 * Pure decisions for a decrypted Family v2 inbox message (app plan section 4.5): replay and
 * age checks, sender-key binding / pinning, and whether to alert, show quietly or drop.
 */
object InboxPolicy {
    /** ntfy keeps messages 12 h; older ones are stale news. */
    const val MAX_AGE_MILLIS = 12 * 60 * 60_000L
    private const val MAX_CLOCK_SKEW_MILLIS = 10 * 60_000L
    /**
     * Ids remembered per peer. Must cover everything one peer can get accepted within
     * [MAX_AGE_MILLIS]: the relay allows 6 locations per pair per hour (72 in 12 h), plus a few
     * requests and answers. With fewer, a cached envelope whose id had dropped out could be
     * replayed and pass as fresh.
     */
    const val RECENT_IDS_MAX = 100
    const val RECENT_IDS_TTL_MILLIS = 24 * 60 * 60_000L

    /**
     * Messages from one peer arrive in order (one ntfy topic); one sent this much earlier than
     * the newest already accepted from them is treated as a replay.
     */
    const val REORDER_WINDOW_MILLIS = 10 * 60_000L

    enum class Freshness { ACCEPT, NOT_FOR_ME, REPLAY, STALE }

    fun freshness(
        payload: FamilyPayload,
        myNumber: String?,
        recentIds: Set<String>,
        nowMillis: Long,
        lastPeerSentAtMillis: Long = 0L
    ): Freshness = when {
        myNumber == null || payload.to != myNumber -> Freshness.NOT_FOR_ME
        payload.atMillis < nowMillis - MAX_AGE_MILLIS -> Freshness.STALE
        payload.atMillis > nowMillis + MAX_CLOCK_SKEW_MILLIS -> Freshness.STALE
        payload.id in recentIds -> Freshness.REPLAY
        lastPeerSentAtMillis > 0 && payload.atMillis < lastPeerSentAtMillis - REORDER_WINDOW_MILLIS -> Freshness.REPLAY
        else -> Freshness.ACCEPT
    }

    /** Ids still inside the 24 h window, from the stored "id:millis,…" form. */
    fun decodeRecent(encoded: String, nowMillis: Long): Set<String> =
        entries(encoded).filter { it.second >= nowMillis - RECENT_IDS_TTL_MILLIS }.map { it.first }.toSet()

    /** The stored form after accepting [id]: expired entries dropped, newest [RECENT_IDS_MAX] kept. */
    fun withRecent(encoded: String, id: String, nowMillis: Long): String {
        val kept = entries(encoded).filter { it.second >= nowMillis - RECENT_IDS_TTL_MILLIS && it.first != id }
        return (kept + (id to nowMillis)).takeLast(RECENT_IDS_MAX).joinToString(",") { "${it.first}:${it.second}" }
    }

    private fun entries(encoded: String): List<Pair<String, Long>> =
        encoded.split(',').mapNotNull { part ->
            val colon = part.lastIndexOf(':')
            if (colon <= 0) return@mapNotNull null
            val millis = part.substring(colon + 1).toLongOrNull() ?: return@mapNotNull null
            part.substring(0, colon) to millis
        }

    enum class KeyCheck {
        /** First message from this number and the directory agrees: pin the key. */
        FIRST_PIN,
        MATCHES_PIN,

        /** Pinned to another key, but the directory now has this one: re-pin and warn the user. */
        CHANGED_CONFIRMED,

        /** The key doesn't belong to the claimed number (or the directory couldn't confirm it): drop. */
        MISMATCH
    }

    /** [directoryKeyId] = the key id a fresh lookup of the claimed number returned (null = not found / failed). */
    fun keyCheck(pinnedKeyId: String?, messageKeyId: String, directoryKeyId: String?): KeyCheck = when {
        pinnedKeyId == messageKeyId -> KeyCheck.MATCHES_PIN
        directoryKeyId != messageKeyId -> KeyCheck.MISMATCH
        pinnedKeyId == null -> KeyCheck.FIRST_PIN
        else -> KeyCheck.CHANGED_CONFIRMED
    }

    enum class Presentation { ALERT, QUIET, DROP }

    /**
     * A location from someone I know (contact, Location sharing list, accepted request, QR
     * pairing or explicitly allowed) is an alert; from a verified stranger a quiet notification
     * with Block; from a blocked number nothing.
     */
    fun presentation(known: Boolean, trust: String): Presentation = when (trust) {
        com.dndbypass.urgentring.data.FamilyPeer.TRUST_BLOCKED -> Presentation.DROP
        com.dndbypass.urgentring.data.FamilyPeer.TRUST_ALLOWED -> Presentation.ALERT
        else -> if (known) Presentation.ALERT else Presentation.QUIET
    }
}

/** Pure reducer for add-request rows: local rows plus the server's list (app plan 5.1). */
object FamilyRequestState {
    const val PENDING = "pending"
    const val ACCEPTED = "accepted"
    const val DECLINED = "declined"
    const val BLOCKED = "blocked"
    const val EXPIRED = "expired"
    const val CANCELLED = "cancelled"

    private val TERMINAL = setOf(ACCEPTED, DECLINED, BLOCKED, EXPIRED, CANCELLED)
    private val SERVER_STATES = setOf(PENDING, ACCEPTED, DECLINED, EXPIRED, CANCELLED)

    fun isTerminal(state: String): Boolean = state in TERMINAL

    /**
     * The state to store. [serverState] null = the server no longer lists it. A terminal local
     * state the user or a signed answer set (accepted, declined, blocked, cancelled) wins over a
     * stale server "pending"; a pending past its expiry is expired.
     */
    fun merged(localState: String?, serverState: String?, expiresMillis: Long, nowMillis: Long): String {
        val server = serverState?.takeIf { it in SERVER_STATES }
        val result = when {
            server == null -> if (localState != null && isTerminal(localState)) localState else EXPIRED
            localState != null && isTerminal(localState) && server == PENDING -> localState
            else -> server
        }
        return if (result == PENDING && expiresMillis in 1..nowMillis) EXPIRED else result
    }

    /** The outgoing request an incoming "accept" answers: the pending one to that number, if any. */
    fun <T> answeredBy(outgoing: List<T>, fromNumber: String, requestIdHint: String?, number: (T) -> String, id: (T) -> String, state: (T) -> String): T? {
        val candidates = outgoing.filter { number(it) == fromNumber && !isTerminal(state(it)) }
        return candidates.firstOrNull { id(it) == requestIdHint } ?: candidates.firstOrNull()
    }
}
