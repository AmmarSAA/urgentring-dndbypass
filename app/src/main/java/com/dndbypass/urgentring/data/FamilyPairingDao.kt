package com.dndbypass.urgentring.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FamilyPairingDao {

    @Query("SELECT * FROM family_pairings ORDER BY peerName, peerNormalizedNumber")
    fun observeAll(): Flow<List<FamilyPairing>>

    @Query("SELECT * FROM family_pairings ORDER BY peerName, peerNormalizedNumber")
    suspend fun all(): List<FamilyPairing>

    @Query("SELECT * FROM family_pairings WHERE topic = :topic LIMIT 1")
    suspend fun findByTopic(topic: String): FamilyPairing?

    @Query("SELECT * FROM family_pairings WHERE peerNormalizedNumber = :number LIMIT 1")
    suspend fun findByNumber(number: String): FamilyPairing?

    /** REPLACE also removes an older pairing with the same number (unique index). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pairing: FamilyPairing)

    @Query("UPDATE family_pairings SET receiveEnabled = :enabled WHERE topic = :topic")
    suspend fun setReceiveEnabled(topic: String, enabled: Boolean)

    @Query("UPDATE family_pairings SET confirmed = 1 WHERE topic = :topic")
    suspend fun markConfirmed(topic: String)

    /** Only moves forward, so a late/older batch can't rewind the resume point. */
    @Query("UPDATE family_pairings SET lastReceivedSeconds = :seconds WHERE topic = :topic AND lastReceivedSeconds < :seconds")
    suspend fun advanceReceived(topic: String, seconds: Long)

    /**
     * Claims a peer message: succeeds (returns 1) only if it is newer than every message accepted
     * before, so the same message delivered twice (stream + poll) is handled once.
     */
    @Query(
        "UPDATE family_pairings SET lastPeerSentAtMillis = :sentAtMillis " +
            "WHERE topic = :topic AND lastPeerSentAtMillis < :sentAtMillis"
    )
    suspend fun claimPeerMessage(topic: String, sentAtMillis: Long): Int

    @Query("DELETE FROM family_pairings WHERE topic = :topic")
    suspend fun delete(topic: String)
}
