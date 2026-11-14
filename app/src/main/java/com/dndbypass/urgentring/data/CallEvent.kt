package com.dndbypass.urgentring.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * How long call events are kept, independent of any rule's window. Callers should prune
 * with this fixed retention (CallEventDao.pruneOlderThan(now - CALL_EVENT_RETENTION_MILLIS))
 * rather than with the current caller's window, which would delete other callers' events.
 * Must stay longer than the longest rule window.
 */
const val CALL_EVENT_RETENTION_MILLIS: Long = 7L * 24 * 60 * 60 * 1000

/** Hard cap on stored call events, applied with CallEventDao.trimToNewest. */
const val CALL_EVENT_MAX_ROWS: Int = 5000

@Entity(
    tableName = "call_events",
    indices = [
        Index(value = ["normalizedNumber", "timestampMillis"]),
        Index(value = ["timestampMillis"])
    ]
)
data class CallEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val normalizedNumber: String,
    val timestampMillis: Long,
    val ringOverridden: Boolean
)
