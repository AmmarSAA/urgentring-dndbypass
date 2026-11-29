package com.dndbypass.urgentring.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CallerRuleDao {

    @Query("SELECT * FROM caller_rules WHERE numberOrDefault = :key LIMIT 1")
    suspend fun findByKey(key: String): CallerRule?

    @Query("SELECT * FROM caller_rules ORDER BY (numberOrDefault = '$DEFAULT_RULE_KEY') DESC, displayName")
    fun observeAll(): Flow<List<CallerRule>>

    /** Insert-or-overwrite. Use only when editing an existing rule; new rules use [insertIfAbsent]. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: CallerRule)

    /** Inserts a new rule; returns -1 (and changes nothing) if a rule for that key already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(rule: CallerRule): Long

    /** Returns the number of rows updated (0 if no rule has that key). */
    @Update
    suspend fun update(rule: CallerRule): Int

    @Delete
    suspend fun delete(rule: CallerRule)

    /** Deletes by key; the default "all callers" rule is never deleted. Returns rows deleted. */
    @Query("DELETE FROM caller_rules WHERE numberOrDefault = :key AND numberOrDefault != '$DEFAULT_RULE_KEY'")
    suspend fun deleteByKey(key: String): Int
}
