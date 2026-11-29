package com.dndbypass.urgentring.locationshare.family.v2

import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.locationshare.channel.LocationFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxPolicyTest {
    private val now = 1_800_000_000_000L
    private val me = "+447700900123"

    private fun payload(at: Long = now - 60_000, id: String = "abcdefghijklmnop", to: String = me) = FamilyPayload(
        kind = FamilyPayload.Kind.LOCATION,
        id = id,
        atMillis = at,
        from = "+15551234567",
        to = to,
        location = LocationFix(1.0, 2.0, null, at)
    )

    @Test
    fun freshness_acceptsANewMessageForMe() {
        assertEquals(InboxPolicy.Freshness.ACCEPT, InboxPolicy.freshness(payload(), me, emptySet(), now))
    }

    @Test
    fun freshness_rejectsOtherRecipients_andUnverifiedMe() {
        assertEquals(InboxPolicy.Freshness.NOT_FOR_ME, InboxPolicy.freshness(payload(to = "+15550000000"), me, emptySet(), now))
        assertEquals(InboxPolicy.Freshness.NOT_FOR_ME, InboxPolicy.freshness(payload(), null, emptySet(), now))
    }

    @Test
    fun freshness_rejectsReplays_andOldOrFutureMessages() {
        assertEquals(InboxPolicy.Freshness.REPLAY, InboxPolicy.freshness(payload(), me, setOf("abcdefghijklmnop"), now))
        assertEquals(InboxPolicy.Freshness.STALE, InboxPolicy.freshness(payload(at = now - InboxPolicy.MAX_AGE_MILLIS - 1), me, emptySet(), now))
        assertEquals(InboxPolicy.Freshness.ACCEPT, InboxPolicy.freshness(payload(at = now - InboxPolicy.MAX_AGE_MILLIS), me, emptySet(), now))
        assertEquals(InboxPolicy.Freshness.STALE, InboxPolicy.freshness(payload(at = now + 11 * 60_000), me, emptySet(), now))
    }

    @Test
    fun freshness_rejectsAnOldMessageReplayedAfterNewerOnesFromTheSamePeer() {
        val newest = now - 60_000
        // Within the reorder window: fine.
        assertEquals(InboxPolicy.Freshness.ACCEPT, InboxPolicy.freshness(payload(at = newest - 5 * 60_000), me, emptySet(), now, newest))
        // Much older than the newest accepted one (its id may have dropped out): a replay.
        assertEquals(
            InboxPolicy.Freshness.REPLAY,
            InboxPolicy.freshness(payload(at = newest - InboxPolicy.REORDER_WINDOW_MILLIS - 1), me, emptySet(), now, newest)
        )
    }

    @Test
    fun recentIds_keep24HoursAndAtMost100() {
        var stored = ""
        val n = InboxPolicy.RECENT_IDS_MAX + 8
        for (i in 0 until n) stored = InboxPolicy.withRecent(stored, "id$i", now - (n - i) * 1000L)
        val recent = InboxPolicy.decodeRecent(stored, now)
        assertEquals(InboxPolicy.RECENT_IDS_MAX, recent.size)
        assertTrue("id${n - 1}" in recent && "id8" in recent && "id7" !in recent)
        // Enough for every message one peer can get accepted within the 12 h age window (6/h).
        assertTrue(InboxPolicy.RECENT_IDS_MAX >= 6 * 12 + 20)
        // Entries older than 24 h are forgotten.
        val old = InboxPolicy.withRecent("", "old", now - InboxPolicy.RECENT_IDS_TTL_MILLIS - 1)
        assertTrue(InboxPolicy.decodeRecent(old, now).isEmpty())
        // Garbage in the stored form is ignored.
        assertEquals(setOf("x"), InboxPolicy.decodeRecent("junk,:5,x:$now", now))
    }

    @Test
    fun keyCheck_pinsFirst_acceptsPin_confirmsChanges_rejectsMismatch() {
        assertEquals(InboxPolicy.KeyCheck.MATCHES_PIN, InboxPolicy.keyCheck("k1", "k1", null))
        assertEquals(InboxPolicy.KeyCheck.FIRST_PIN, InboxPolicy.keyCheck(null, "k1", "k1"))
        assertEquals(InboxPolicy.KeyCheck.CHANGED_CONFIRMED, InboxPolicy.keyCheck("k0", "k1", "k1"))
        // The directory doesn't vouch for this key (or the lookup failed): drop.
        assertEquals(InboxPolicy.KeyCheck.MISMATCH, InboxPolicy.keyCheck(null, "k1", null))
        assertEquals(InboxPolicy.KeyCheck.MISMATCH, InboxPolicy.keyCheck(null, "k1", "k2"))
        assertEquals(InboxPolicy.KeyCheck.MISMATCH, InboxPolicy.keyCheck("k0", "k1", "k0"))
    }

    @Test
    fun presentation_alertForKnown_quietForStrangers_dropForBlocked() {
        assertEquals(InboxPolicy.Presentation.ALERT, InboxPolicy.presentation(known = true, trust = FamilyPeer.TRUST_UNKNOWN))
        assertEquals(InboxPolicy.Presentation.QUIET, InboxPolicy.presentation(known = false, trust = FamilyPeer.TRUST_UNKNOWN))
        assertEquals(InboxPolicy.Presentation.ALERT, InboxPolicy.presentation(known = false, trust = FamilyPeer.TRUST_ALLOWED))
        assertEquals(InboxPolicy.Presentation.DROP, InboxPolicy.presentation(known = true, trust = FamilyPeer.TRUST_BLOCKED))
    }
}

class FamilyRequestStateTest {
    private val now = 1_800_000_000_000L
    private val later = now + 1_000

    @Test
    fun serverStateIsUsed_whileLocalIsPending() {
        assertEquals(FamilyRequestState.ACCEPTED, FamilyRequestState.merged(FamilyRequestState.PENDING, "accepted", later, now))
        assertEquals(FamilyRequestState.CANCELLED, FamilyRequestState.merged(FamilyRequestState.PENDING, "cancelled", later, now))
        assertEquals(FamilyRequestState.PENDING, FamilyRequestState.merged(null, "pending", later, now))
    }

    @Test
    fun aDeclineIsSeenAsPendingByTheRequester_thenExpires() {
        // The server reports a declined (or suppressed) outgoing request as pending until it expires.
        assertEquals(FamilyRequestState.PENDING, FamilyRequestState.merged(FamilyRequestState.PENDING, "pending", later, now))
        assertEquals(FamilyRequestState.EXPIRED, FamilyRequestState.merged(FamilyRequestState.PENDING, "pending", now - 1, now))
        assertEquals(FamilyRequestState.EXPIRED, FamilyRequestState.merged(FamilyRequestState.PENDING, "expired", later, now))
    }

    @Test
    fun rowsTheServerNoLongerLists_expire_unlessAlreadyResolvedHere() {
        assertEquals(FamilyRequestState.EXPIRED, FamilyRequestState.merged(FamilyRequestState.PENDING, null, later, now))
        assertEquals(FamilyRequestState.BLOCKED, FamilyRequestState.merged(FamilyRequestState.BLOCKED, null, later, now))
        assertEquals(FamilyRequestState.ACCEPTED, FamilyRequestState.merged(FamilyRequestState.ACCEPTED, null, later, now))
    }

    @Test
    fun aLocalAnswerWinsOverAStalePending() {
        assertEquals(FamilyRequestState.DECLINED, FamilyRequestState.merged(FamilyRequestState.DECLINED, "pending", later, now))
        assertEquals(FamilyRequestState.ACCEPTED, FamilyRequestState.merged(FamilyRequestState.ACCEPTED, "pending", later, now))
    }

    @Test
    fun unknownServerStates_areTreatedAsGone() {
        assertEquals(FamilyRequestState.EXPIRED, FamilyRequestState.merged(FamilyRequestState.PENDING, "suppressed", later, now))
    }

    private data class Row(val id: String, val number: String, val state: String)

    @Test
    fun anAcceptAnswersThePendingRequestToThatNumber_preferringTheHintedId_andIgnoringDuplicates() {
        val rows = listOf(
            Row("req_a", "+111", FamilyRequestState.EXPIRED),
            Row("req_b", "+111", FamilyRequestState.PENDING),
            Row("req_c", "+111", FamilyRequestState.PENDING),
            Row("req_d", "+222", FamilyRequestState.PENDING)
        )
        fun answered(from: String, hint: String?) =
            FamilyRequestState.answeredBy(rows, from, hint, number = { it.number }, id = { it.id }, state = { it.state })?.id
        assertEquals("req_c", answered("+111", "req_c"))
        assertEquals("req_b", answered("+111", null))
        assertEquals("req_b", answered("+111", "req_a")) // the hinted one is no longer open
        assertEquals(null, answered("+333", null))
        // A duplicate accept after the row was marked accepted finds nothing to change.
        val afterAccept = rows.map { if (it.number == "+222") it.copy(state = FamilyRequestState.ACCEPTED) else it }
        assertEquals(null, FamilyRequestState.answeredBy(afterAccept, "+222", "req_d", { it.number }, { it.id }, { it.state }))
    }
}
