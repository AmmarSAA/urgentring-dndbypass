package com.dndbypass.urgentring.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** A caller who gets the user's location after a missed call (see LocationShareManager). */
@Entity(tableName = "location_share_contacts")
data class LocationShareContact(
    @PrimaryKey val normalizedNumber: String,
    val displayName: String?,
    /** Last tap-to-send prompt (its 15-minute cooldown). Automatic sends are rate-limited separately. */
    val lastSentMillis: Long = 0,
    /** Selected channels, encoded by locationshare.channel.ChannelSetCodec ("tap", "sms,tap", ...). */
    @ColumnInfo(defaultValue = "tap") val channels: String = "tap"
)
