package com.dndbypass.urgentring.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** How long location-share attempts stay in the Activity log (same as the call history). */
const val LOCATION_SHARE_LOG_RETENTION_MILLIS: Long = CALL_EVENT_RETENTION_MILLIS

/**
 * One automatic location-share attempt (or a reason it was skipped), shown in the Activity log.
 * The location itself is never stored here.
 *
 * The unique (callKey, channel) index guarantees each missed call is sent at most once per
 * channel, even if the missed-call handling were to run twice.
 */
@Entity(
    tableName = "location_share_log",
    indices = [
        Index(value = ["callKey", "channel"], unique = true),
        Index(value = ["normalizedNumber", "channel", "createdMillis"]),
        Index(value = ["createdMillis"])
    ]
)
data class LocationShareLogEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val callKey: String,
    val normalizedNumber: String,
    val displayName: String?,
    /** LocationChannelType.storageKey */
    val channel: String,
    /** One of [LocationShareStatus]. */
    val status: String,
    val createdMillis: Long,
    val updatedMillis: Long,
    /** Short technical detail for failures / skips (no location, no message text). */
    val detail: String? = null
)

object LocationShareStatus {
    const val PENDING = "pending"
    const val SENT = "sent"
    const val DELIVERED = "delivered"
    const val FAILED = "failed"
    const val RATE_LIMITED = "rate_limited"
    const val SKIPPED = "skipped"

    /** Statuses that count as a real send attempt for rate limiting. */
    val ATTEMPTS = listOf(PENDING, SENT, DELIVERED, FAILED)
}
