package com.dndbypass.urgentring.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationShareLogDao {

    /** Returns -1 if this missed call already has an entry for this channel (never send twice). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entry: LocationShareLogEntry): Long

    @Query("SELECT * FROM location_share_log WHERE id = :id LIMIT 1")
    suspend fun find(id: Long): LocationShareLogEntry?

    /** Times of real attempts (not skips) for rate limiting. */
    @Query(
        "SELECT createdMillis FROM location_share_log WHERE normalizedNumber = :number AND channel = :channel " +
            "AND createdMillis > :sinceMillis AND status IN (:statuses)"
    )
    suspend fun attemptTimesSince(
        number: String,
        channel: String,
        sinceMillis: Long,
        statuses: List<String>
    ): List<Long>

    /**
     * Moves an entry to [newStatus] only from one of [fromStatuses], so late or repeated reports
     * (multipart SMS, delivery after failure) can't move it backwards. Returns rows changed.
     */
    @Query(
        "UPDATE location_share_log SET status = :newStatus, updatedMillis = :nowMillis, " +
            "detail = COALESCE(:detail, detail) WHERE id = :id AND status IN (:fromStatuses)"
    )
    suspend fun transition(id: Long, fromStatuses: List<String>, newStatus: String, nowMillis: Long, detail: String?): Int

    @Query("SELECT * FROM location_share_log ORDER BY createdMillis DESC LIMIT 200")
    fun recent(): Flow<List<LocationShareLogEntry>>

    @Query("DELETE FROM location_share_log WHERE createdMillis < :beforeMillis")
    suspend fun pruneOlderThan(beforeMillis: Long)
}
