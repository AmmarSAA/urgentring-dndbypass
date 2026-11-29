package com.dndbypass.urgentring.data

import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-wide scope for fire-and-forget background work (DB writes, seeding, logging).
 * The SupervisorJob keeps one failure from cancelling siblings, and the handler swallows
 * uncaught errors (SQLiteFullException, a corrupt DB, ...) so they can't crash the
 * process in the middle of screening a call.
 */
object AppCoroutineScope {
    private const val TAG = "UrgentRing"

    private val handler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Background task failed: ${throwable.javaClass.simpleName}", throwable)
    }

    val io: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
}
