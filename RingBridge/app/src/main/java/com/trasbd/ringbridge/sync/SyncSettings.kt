package com.trasbd.ringbridge.sync

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The chosen interval and how the last sync went. Survives restarts. */
class SyncSettings(context: Context) {

    companion object {
        const val OFF = 0
        // Minutes. To offer another interval, add it here. The buttons and the scheduler follow
        // this list.
        val INTERVAL_CHOICES = listOf(OFF, 1, 5, 15, 30, 60)
        private const val DEFAULT_INTERVAL = 30

        private const val KEY_INTERVAL = "interval_minutes"
        private const val KEY_LAST_SUCCESS = "last_success"
        private const val KEY_LAST_ATTEMPT = "last_attempt"
        private const val KEY_LAST_RESULT = "last_result"
    }

    data class LastSync(val successAt: Long?, val attemptAt: Long?, val result: String?)

    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)

    private val _intervalMinutes = MutableStateFlow(prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL))
    val intervalMinutes = _intervalMinutes.asStateFlow()

    private val _lastSync = MutableStateFlow(
        LastSync(
            prefs.getLong(KEY_LAST_SUCCESS, 0).takeIf { it > 0 },
            prefs.getLong(KEY_LAST_ATTEMPT, 0).takeIf { it > 0 },
            prefs.getString(KEY_LAST_RESULT, null)
        )
    )
    val lastSync = _lastSync.asStateFlow()

    fun setInterval(minutes: Int) {
        prefs.edit { putInt(KEY_INTERVAL, minutes) }
        _intervalMinutes.value = minutes
    }

    fun recordSync(success: Boolean, result: String) {
        val now = System.currentTimeMillis()
        val updated = LastSync(if (success) now else _lastSync.value.successAt, now, result)
        prefs.edit {
            if (success) putLong(KEY_LAST_SUCCESS, now)
            putLong(KEY_LAST_ATTEMPT, now)
            putString(KEY_LAST_RESULT, result)
        }
        _lastSync.value = updated
    }
}
