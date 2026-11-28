package com.dndbypass.urgentring.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Family v2: what this phone knows about another number in the server directory (only numbers
 * the user chose: Location sharing contacts, a number being added, a sender being checked).
 * [publicKeyB64] is the pinned public key once a lookup or a message confirmed it; a different
 * key later is a "security key changed" event ([keyChangedMillis]).
 */
@Entity(tableName = "family_peers", indices = [Index(value = ["keyId"])])
data class FamilyPeer(
    @PrimaryKey val normalizedNumber: String,
    /** [STATUS_APP_USER] or [STATUS_NOT_USER]. */
    val status: String,
    val keyId: String?,
    val publicKeyB64: String?,
    val pinnedMillis: Long,
    val keyChangedMillis: Long,
    val lastLookupMillis: Long,
    /** [TRUST_UNKNOWN], [TRUST_ALLOWED] or [TRUST_BLOCKED]. */
    val trust: String,
    val lastPeerSentAtMillis: Long,
    /** "id:millis,id:millis…" (see InboxPolicy): message ids seen in the last 24 h. */
    val recentIds: String
) {
    val isAppUser: Boolean get() = status == STATUS_APP_USER && publicKeyB64 != null

    // Never print keys.
    override fun toString(): String = "FamilyPeer(status=$status, trust=$trust, keyChanged=${keyChangedMillis > 0})"

    companion object {
        const val STATUS_APP_USER = "app_user"
        const val STATUS_NOT_USER = "not_user"
        const val TRUST_UNKNOWN = "unknown"
        const val TRUST_ALLOWED = "allowed"
        const val TRUST_BLOCKED = "blocked"

        /** A row for a number never looked up ([lastLookupMillis] 0 = not cached yet). */
        fun unknown(number: String) = FamilyPeer(
            normalizedNumber = number,
            status = STATUS_NOT_USER,
            keyId = null,
            publicKeyB64 = null,
            pinnedMillis = 0,
            keyChangedMillis = 0,
            lastLookupMillis = 0,
            trust = TRUST_UNKNOWN,
            lastPeerSentAtMillis = 0,
            recentIds = ""
        )
    }
}

@Dao
interface FamilyPeerDao {
    @Query("SELECT * FROM family_peers")
    fun observeAll(): Flow<List<FamilyPeer>>

    @Query("SELECT * FROM family_peers WHERE normalizedNumber = :number")
    suspend fun find(number: String): FamilyPeer?

    @Upsert
    suspend fun upsert(peer: FamilyPeer)

    /** Atomic replay claim: only succeeds if [expectedRecent] is still what is stored. */
    @Query(
        "UPDATE family_peers SET recentIds = :newRecent, " +
            "lastPeerSentAtMillis = MAX(lastPeerSentAtMillis, :sentAt) " +
            "WHERE normalizedNumber = :number AND recentIds = :expectedRecent"
    )
    suspend fun claim(number: String, expectedRecent: String, newRecent: String, sentAt: Long): Int

    @Query("UPDATE family_peers SET trust = :trust WHERE normalizedNumber = :number")
    suspend fun setTrust(number: String, trust: String): Int

    @Query("UPDATE family_peers SET keyChangedMillis = 0 WHERE normalizedNumber = :number")
    suspend fun clearKeyChanged(number: String)

    @Query("DELETE FROM family_peers")
    suspend fun deleteAll()
}

/** Family v2 add-request ("please add me to your family list"), either direction. */
@Entity(tableName = "family_requests", indices = [Index(value = ["peerNormalizedNumber", "direction"])])
data class FamilyRequest(
    @PrimaryKey val requestId: String,
    /** [DIR_IN] or [DIR_OUT]. */
    val direction: String,
    val peerNormalizedNumber: String,
    val peerName: String?,
    val message: String?,
    /** pending / accepted / declined / blocked / expired / cancelled (FamilyRequestState). */
    val state: String,
    val createdMillis: Long,
    val expiresMillis: Long,
    val updatedMillis: Long
) {
    override fun toString(): String = "FamilyRequest(dir=$direction, state=$state)"

    companion object {
        const val DIR_IN = "in"
        const val DIR_OUT = "out"
    }
}

@Dao
interface FamilyRequestDao {
    @Query("SELECT * FROM family_requests ORDER BY createdMillis DESC")
    fun observeAll(): Flow<List<FamilyRequest>>

    @Query("SELECT * FROM family_requests WHERE direction = :direction")
    suspend fun byDirection(direction: String): List<FamilyRequest>

    @Query("SELECT * FROM family_requests WHERE requestId = :id")
    suspend fun find(id: String): FamilyRequest?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(request: FamilyRequest)

    @Query("UPDATE family_requests SET state = :state, updatedMillis = :now WHERE requestId = :id")
    suspend fun setState(id: String, state: String, now: Long): Int

    @Query("DELETE FROM family_requests WHERE updatedMillis < :before AND state != 'pending'")
    suspend fun pruneResolved(before: Long)

    @Query("DELETE FROM family_requests")
    suspend fun deleteAll()
}
