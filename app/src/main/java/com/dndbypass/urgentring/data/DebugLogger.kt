package com.dndbypass.urgentring.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists a rolling trace of screening decisions so they can be inspected from the
 * Debug logs screen. This exists because the phones this app runs on often can't be
 * reached with adb (no USB debugging, MIUI, etc.), so logcat isn't an option for the
 * person testing it — an in-app, copy-to-clipboard log is.
 *
 * Phone numbers are masked (only the last 3 digits kept) before anything is stored, since
 * users paste this log into support emails. The raw message only goes to logcat, and only
 * in debuggable builds. The table is capped at [DEBUG_LOG_MAX_ROWS] rows.
 */
object DebugLogger {
    private const val TAG = "UrgentRingDebug"
    private const val MAX_MESSAGE_LENGTH = 2000
    private const val KEEP_DIGITS = 3
    private const val MIN_PHONE_DIGITS = 7

    // A run of digits possibly broken up by phone-number punctuation, optionally led by "+".
    private val phoneLike = Regex("""\+?\d[\d \-().]*\d""")
    private val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(context: Context, message: String) {
        val masked = maskPhoneNumbers(message).take(MAX_MESSAGE_LENGTH)
        val appContext = context.applicationContext
        if ((appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            Log.i(TAG, message)
        }
        AppCoroutineScope.io.launch {
            runCatching {
                val dao = AppDatabase.get(appContext).debugLogDao()
                dao.insert(DebugLogEntry(timestampMillis = System.currentTimeMillis(), message = masked))
                dao.trimToRecent()
            }.onFailure { Log.w(TAG, "Debug log write failed: ${it.javaClass.simpleName}") }
        }
    }

    /** Replaces every digit run of 7+ digits with "***" plus its last 3 digits. */
    fun maskPhoneNumbers(text: String): String = phoneLike.replace(text) { match ->
        val digits = match.value.filter { it.isDigit() }
        if (digits.length < MIN_PHONE_DIGITS) match.value else "***" + digits.takeLast(KEEP_DIGITS)
    }

    fun format(entry: DebugLogEntry): String = "${formatter.format(Date(entry.timestampMillis))}  ${entry.message}"
}
