package com.dndbypass.urgentring.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        CallEvent::class,
        CallerRule::class,
        DebugLogEntry::class,
        LocationShareContact::class,
        LocationShareLogEntry::class,
        FamilyPairing::class,
        FamilyPeer::class,
        FamilyRequest::class
    ],
    version = 7,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun callEventDao(): CallEventDao
    abstract fun callerRuleDao(): CallerRuleDao
    abstract fun debugLogDao(): DebugLogDao
    abstract fun locationShareContactDao(): LocationShareContactDao
    abstract fun locationShareLogDao(): LocationShareLogDao
    abstract fun familyPairingDao(): FamilyPairingDao
    abstract fun familyPeerDao(): FamilyPeerDao
    abstract fun familyRequestDao(): FamilyRequestDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        // Adds the location-sharing caller list without wiping the user's existing rules.
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `location_share_contacts` (" +
                        "`normalizedNumber` TEXT NOT NULL, `displayName` TEXT, " +
                        "`lastSentMillis` INTEGER NOT NULL, PRIMARY KEY(`normalizedNumber`))"
                )
            }
        }

        // Re-keys every stored number with the international-aware normalizer (old keys put
        // "+" in front of national numbers and "+1" in front of any 10-digit number), adds
        // the call_events indexes, and drops old debug logs that may hold unmasked numbers.
        // Relies on PhoneNumberNormalizer.init() having run (UrgentRingApplication.onCreate).
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                migrateCallerRules(db)
                migrateLocationShareContacts(db)
                migrateCallEvents(db)
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_call_events_normalizedNumber_timestampMillis` " +
                        "ON `call_events` (`normalizedNumber`, `timestampMillis`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_call_events_timestampMillis` " +
                        "ON `call_events` (`timestampMillis`)"
                )
                db.execSQL("DELETE FROM `debug_log`")
            }
        }

        // v0.3.0: per-contact location channels (existing contacts keep tap-to-send only, so
        // nothing starts being sent automatically after an update) and the automatic-send log.
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `location_share_contacts` ADD COLUMN `channels` TEXT NOT NULL DEFAULT 'tap'"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `location_share_log` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `callKey` TEXT NOT NULL, " +
                        "`normalizedNumber` TEXT NOT NULL, `displayName` TEXT, `channel` TEXT NOT NULL, " +
                        "`status` TEXT NOT NULL, `createdMillis` INTEGER NOT NULL, " +
                        "`updatedMillis` INTEGER NOT NULL, `detail` TEXT)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_location_share_log_callKey_channel` " +
                        "ON `location_share_log` (`callKey`, `channel`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_location_share_log_normalizedNumber_channel_createdMillis` " +
                        "ON `location_share_log` (`normalizedNumber`, `channel`, `createdMillis`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_location_share_log_createdMillis` " +
                        "ON `location_share_log` (`createdMillis`)"
                )
            }
        }

        // v0.3.0: family push pairings (QR-paired Urgent Ring phones).
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `family_pairings` (" +
                        "`topic` TEXT NOT NULL, `server` TEXT NOT NULL, `keyBase64` TEXT NOT NULL, " +
                        "`peerName` TEXT NOT NULL, `peerNormalizedNumber` TEXT NOT NULL, " +
                        "`createdMillis` INTEGER NOT NULL, `receiveEnabled` INTEGER NOT NULL, " +
                        "`confirmed` INTEGER NOT NULL, `lastReceivedSeconds` INTEGER NOT NULL, " +
                        "`lastPeerSentAtMillis` INTEGER NOT NULL, PRIMARY KEY(`topic`))"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_family_pairings_peerNormalizedNumber` " +
                        "ON `family_pairings` (`peerNormalizedNumber`)"
                )
            }
        }

        // Family v2 (verified numbers): the directory cache with pinned keys, and add-requests.
        // Pairings and the Location sharing list are unchanged.
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `family_peers` (" +
                        "`normalizedNumber` TEXT NOT NULL, `status` TEXT NOT NULL, `keyId` TEXT, " +
                        "`publicKeyB64` TEXT, `pinnedMillis` INTEGER NOT NULL, " +
                        "`keyChangedMillis` INTEGER NOT NULL, `lastLookupMillis` INTEGER NOT NULL, " +
                        "`trust` TEXT NOT NULL, `lastPeerSentAtMillis` INTEGER NOT NULL, " +
                        "`recentIds` TEXT NOT NULL, PRIMARY KEY(`normalizedNumber`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_family_peers_keyId` ON `family_peers` (`keyId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `family_requests` (" +
                        "`requestId` TEXT NOT NULL, `direction` TEXT NOT NULL, " +
                        "`peerNormalizedNumber` TEXT NOT NULL, `peerName` TEXT, `message` TEXT, " +
                        "`state` TEXT NOT NULL, `createdMillis` INTEGER NOT NULL, " +
                        "`expiresMillis` INTEGER NOT NULL, `updatedMillis` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`requestId`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_family_requests_peerNormalizedNumber_direction` " +
                        "ON `family_requests` (`peerNormalizedNumber`, `direction`)"
                )
            }
        }

        private fun readKeys(db: SupportSQLiteDatabase, sql: String): List<String> =
            db.query(sql).use { cursor ->
                val keys = ArrayList<String>(cursor.count)
                while (cursor.moveToNext()) {
                    if (!cursor.isNull(0)) keys.add(cursor.getString(0))
                }
                keys
            }

        private fun keyExists(db: SupportSQLiteDatabase, table: String, column: String, key: String): Boolean =
            db.query("SELECT 1 FROM `$table` WHERE `$column` = ? LIMIT 1", arrayOf<Any?>(key)).use {
                it.moveToFirst()
            }

        // On a key collision one rule is kept: a "never ring" exclusion wins over a normal
        // rule (losing an exclusion is the worse failure); otherwise the row already at the
        // new key is kept.
        private fun migrateCallerRules(db: SupportSQLiteDatabase) {
            for (oldKey in readKeys(db, "SELECT `numberOrDefault` FROM `caller_rules`")) {
                val newKey = PhoneNumberNormalizer.remapLegacyKey(oldKey) ?: continue
                if (newKey == oldKey) continue
                if (keyExists(db, "caller_rules", "numberOrDefault", newKey)) {
                    val oldIsExclusion = isExclusion(db, oldKey)
                    val existingIsExclusion = isExclusion(db, newKey)
                    if (oldIsExclusion && !existingIsExclusion) {
                        db.execSQL("DELETE FROM `caller_rules` WHERE `numberOrDefault` = ?", arrayOf<Any?>(newKey))
                    } else {
                        db.execSQL("DELETE FROM `caller_rules` WHERE `numberOrDefault` = ?", arrayOf<Any?>(oldKey))
                        continue
                    }
                }
                db.execSQL(
                    "UPDATE `caller_rules` SET `numberOrDefault` = ? WHERE `numberOrDefault` = ?",
                    arrayOf<Any?>(newKey, oldKey)
                )
            }
        }

        private fun isExclusion(db: SupportSQLiteDatabase, key: String): Boolean =
            db.query(
                "SELECT `neverOverride` FROM `caller_rules` WHERE `numberOrDefault` = ? LIMIT 1",
                arrayOf<Any?>(key)
            ).use { it.moveToFirst() && it.getInt(0) != 0 }

        // On a key collision the existing row is kept, merged with the latest cooldown
        // timestamp and a display name if it had none.
        private fun migrateLocationShareContacts(db: SupportSQLiteDatabase) {
            for (oldKey in readKeys(db, "SELECT `normalizedNumber` FROM `location_share_contacts`")) {
                val newKey = PhoneNumberNormalizer.remapLegacyKey(oldKey) ?: continue
                if (newKey == oldKey) continue
                if (keyExists(db, "location_share_contacts", "normalizedNumber", newKey)) {
                    db.execSQL(
                        "UPDATE `location_share_contacts` SET " +
                            "`lastSentMillis` = MAX(`lastSentMillis`, (SELECT `lastSentMillis` FROM " +
                            "`location_share_contacts` WHERE `normalizedNumber` = ?)), " +
                            "`displayName` = COALESCE(`displayName`, (SELECT `displayName` FROM " +
                            "`location_share_contacts` WHERE `normalizedNumber` = ?)) " +
                            "WHERE `normalizedNumber` = ?",
                        arrayOf<Any?>(oldKey, oldKey, newKey)
                    )
                    db.execSQL(
                        "DELETE FROM `location_share_contacts` WHERE `normalizedNumber` = ?",
                        arrayOf<Any?>(oldKey)
                    )
                } else {
                    db.execSQL(
                        "UPDATE `location_share_contacts` SET `normalizedNumber` = ? WHERE `normalizedNumber` = ?",
                        arrayOf<Any?>(newKey, oldKey)
                    )
                }
            }
        }

        // call_events has an autoincrement primary key, so re-keying can't collide.
        private fun migrateCallEvents(db: SupportSQLiteDatabase) {
            for (oldKey in readKeys(db, "SELECT DISTINCT `normalizedNumber` FROM `call_events`")) {
                val newKey = PhoneNumberNormalizer.remapLegacyKey(oldKey) ?: continue
                if (newKey == oldKey) continue
                db.execSQL(
                    "UPDATE `call_events` SET `normalizedNumber` = ? WHERE `normalizedNumber` = ?",
                    arrayOf<Any?>(newKey, oldKey)
                )
            }
        }

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "urgent_ring.db"
                )
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                    // Version 1 never shipped (the first release was already v2), so it is the
                    // only version allowed to be wiped. Any other missing migration fails loudly
                    // instead of silently deleting the user's rules and contacts.
                    .fallbackToDestructiveMigrationFrom(1)
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build()
                    .also { instance = it }
            }
    }
}
