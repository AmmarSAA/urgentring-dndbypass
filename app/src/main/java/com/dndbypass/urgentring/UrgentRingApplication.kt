package com.dndbypass.urgentring

import android.app.Application
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.CALL_EVENT_MAX_ROWS
import com.dndbypass.urgentring.data.CALL_EVENT_RETENTION_MILLIS
import com.dndbypass.urgentring.data.CallerRule
import com.dndbypass.urgentring.data.DEFAULT_RULE_KEY
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.screening.AlertController
import kotlinx.coroutines.launch

class UrgentRingApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Must run before anything normalizes a number or opens the database (the 3->4
        // migration re-normalizes stored keys against the device's country).
        PhoneNumberNormalizer.init(this)

        // If the process died mid-alert, put the alarm volume back and clear the notification
        // now, rather than waiting for the next incoming call to bind the screening service.
        AppCoroutineScope.io.launch { AlertController.restoreIfProcessDied(this@UrgentRingApplication) }

        // A fresh "process started" log line lets us tell, from the log export alone,
        // whether the OS killed and respawned the app between test calls (a common
        // MIUI/aggressive-battery-manager failure mode) rather than the app just
        // silently failing to act while already running.
        DebugLogger.log(this, "Application process started")

        // Seeded here (not in a screen's ViewModel) so the default rule exists for the
        // CallScreeningService even if the user never opens the Rules screen. Uses the
        // crash-safe app scope so a DB error (disk full, corrupt file) can't kill the process.
        AppCoroutineScope.io.launch {
            val db = AppDatabase.get(this@UrgentRingApplication)
            val ruleDao = db.callerRuleDao()
            // Insert-if-absent so a user-edited default rule is never overwritten.
            val inserted = ruleDao.insertIfAbsent(
                CallerRule(
                    numberOrDefault = DEFAULT_RULE_KEY,
                    displayName = "All callers",
                    thresholdCalls = 3,
                    windowMinutes = 10,
                    enabled = true
                )
            )
            if (inserted != -1L) {
                DebugLogger.log(this@UrgentRingApplication, "Seeded default rule (none existed)")
            } else {
                // Only non-identifying fields: names aren't masked by DebugLogger.
                val existing = ruleDao.findByKey(DEFAULT_RULE_KEY)
                DebugLogger.log(
                    this@UrgentRingApplication,
                    "Default rule already present: threshold=${existing?.thresholdCalls} " +
                        "window=${existing?.windowMinutes} enabled=${existing?.enabled}"
                )
            }

            // Fixed-retention housekeeping for the call history (independent of rule windows).
            val eventDao = db.callEventDao()
            eventDao.pruneOlderThan(System.currentTimeMillis() - CALL_EVENT_RETENTION_MILLIS)
            eventDao.trimToNewest(CALL_EVENT_MAX_ROWS)
        }
    }
}
