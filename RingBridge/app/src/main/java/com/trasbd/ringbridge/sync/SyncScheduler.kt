package com.trasbd.ringbridge.sync

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Android's shortest repeating job is 15 minutes. Shorter intervals, meant for testing, are a chain
 * of single jobs that each schedule the next. WorkManager restores both kinds after a restart.
 */
object SyncScheduler {
    private const val PERIODIC_WORK = "ring_sync"
    private const val SHORT_WORK = "ring_sync_short"
    private const val SHORTEST_PERIODIC_MINUTES = 15

    private fun isShort(minutes: Int) = minutes in 1..<SHORTEST_PERIODIC_MINUTES

    /** Leaves a schedule that already exists alone. */
    fun ensureScheduled(context: Context, minutes: Int) {
        val workManager = WorkManager.getInstance(context)
        when {
            // KEEP matters: this runs on every app start, and replacing the job would restart its
            // timer.
            minutes == SyncSettings.OFF -> Unit
            isShort(minutes) -> workManager.enqueueUniqueWork(
                SHORT_WORK, ExistingWorkPolicy.KEEP, shortRequest(minutes)
            )

            else -> workManager.enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(minutes.toLong(), TimeUnit.MINUTES).build()
            )
        }
    }

    fun reschedule(context: Context, minutes: Int) {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(PERIODIC_WORK)
        workManager.cancelUniqueWork(SHORT_WORK)
        ensureScheduled(context, minutes)
    }

    fun scheduleNextShort(context: Context, minutes: Int) {
        if (!isShort(minutes)) return
        // Appended, because the job calling this is still running under the same name
        WorkManager.getInstance(context).enqueueUniqueWork(
            SHORT_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, shortRequest(minutes)
        )
    }

    private fun shortRequest(minutes: Int) = OneTimeWorkRequestBuilder<SyncWorker>()
        .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES)
        .build()
}
