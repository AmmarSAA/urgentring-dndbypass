package com.dndbypass.urgentring.ui.activitylog

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.CallEvent
import com.dndbypass.urgentring.data.LocationShareLogEntry
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** One row of the Activity log: an incoming call, or an automatic location send for a missed call. */
sealed interface ActivityItem {
    val key: String
    val timeMillis: Long

    data class Call(val event: CallEvent) : ActivityItem {
        override val key get() = "call-${event.id}"
        override val timeMillis get() = event.timestampMillis
    }

    data class LocationSend(val entry: LocationShareLogEntry) : ActivityItem {
        override val key get() = "loc-${entry.id}"
        override val timeMillis get() = entry.createdMillis
    }
}

class ActivityLogViewModel(app: Application) : AndroidViewModel(app) {
    private val database = AppDatabase.get(app)

    val items = combine(database.callEventDao().recentEvents(), database.locationShareLogDao().recent()) { calls, sends ->
        (calls.map { ActivityItem.Call(it) } + sends.map { ActivityItem.LocationSend(it) })
            .sortedByDescending { it.timeMillis }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}
