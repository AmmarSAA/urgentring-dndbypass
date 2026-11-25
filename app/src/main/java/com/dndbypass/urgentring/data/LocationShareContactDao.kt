package com.dndbypass.urgentring.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationShareContactDao {

    @Query("SELECT * FROM location_share_contacts ORDER BY displayName, normalizedNumber")
    fun observeAll(): Flow<List<LocationShareContact>>

    @Query("SELECT * FROM location_share_contacts WHERE normalizedNumber = :number LIMIT 1")
    suspend fun find(number: String): LocationShareContact?

    @Query("SELECT COUNT(*) FROM location_share_contacts")
    suspend fun count(): Int

    @Query("SELECT * FROM location_share_contacts")
    suspend fun all(): List<LocationShareContact>

    /**
     * Overwrites the whole row, INCLUDING lastSentMillis (resets the cooldown).
     * Prefer [insertOrKeep] when adding/renaming a contact.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(contact: LocationShareContact)

    /**
     * Adds the contact, or updates just its display name if it already exists — the
     * existing lastSentMillis (cooldown) and selected channels are preserved. Single atomic statement.
     */
    @Query(
        "INSERT OR REPLACE INTO location_share_contacts (normalizedNumber, displayName, lastSentMillis, channels) " +
            "VALUES (:number, :displayName, COALESCE(" +
            "(SELECT lastSentMillis FROM location_share_contacts WHERE normalizedNumber = :number), 0), COALESCE(" +
            "(SELECT channels FROM location_share_contacts WHERE normalizedNumber = :number), 'tap'))"
    )
    suspend fun insertOrKeep(number: String, displayName: String?)

    /**
     * Atomically claims the one-share-per-cooldown slot: sets lastSentMillis to [nowMillis]
     * only if the contact still exists and its last send is at least [cooldownMillis] ago.
     * Returns 1 if the caller may share now, 0 if the contact is gone or on cooldown.
     */
    @Query(
        "UPDATE location_share_contacts SET lastSentMillis = :nowMillis " +
            "WHERE normalizedNumber = :number AND lastSentMillis <= :nowMillis - :cooldownMillis"
    )
    suspend fun tryClaimSend(number: String, nowMillis: Long, cooldownMillis: Long): Int

    @Query("UPDATE location_share_contacts SET lastSentMillis = :millis WHERE normalizedNumber = :number")
    suspend fun markSent(number: String, millis: Long)

    /** Sets the selected channels (encoded by ChannelSetCodec). Returns 0 if the contact is gone. */
    @Query("UPDATE location_share_contacts SET channels = :channels WHERE normalizedNumber = :number")
    suspend fun setChannels(number: String, channels: String): Int

    @Delete
    suspend fun delete(contact: LocationShareContact)
}
