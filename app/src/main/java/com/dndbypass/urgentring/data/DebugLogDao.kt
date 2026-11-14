package com.dndbypass.urgentring.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Upper bound on stored debug log rows; older rows are trimmed after every insert. */
const val DEBUG_LOG_MAX_ROWS = 500

@Dao
interface DebugLogDao {

    @Insert
    suspend fun insert(entry: DebugLogEntry)

    @Query("SELECT * FROM debug_log ORDER BY timestampMillis DESC LIMIT $DEBUG_LOG_MAX_ROWS")
    fun observeRecent(): Flow<List<DebugLogEntry>>

    @Query("DELETE FROM debug_log")
    suspend fun clear()

    // Keeps the table from growing unbounded across many test calls.
    @Query(
        "DELETE FROM debug_log WHERE id NOT IN " +
            "(SELECT id FROM debug_log ORDER BY timestampMillis DESC, id DESC LIMIT $DEBUG_LOG_MAX_ROWS)"
    )
    suspend fun trimToRecent()
}
