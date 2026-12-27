package com.trasbd.ringbridge.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.trasbd.ringbridge.RingBridgeApplication
import kotlinx.coroutines.CancellationException

// What Android starts when a sync is due, even if the app was swiped away or the phone restarted.
// The sync itself is in SyncManager.
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as RingBridgeApplication
        try {
            app.syncManager.sync("Background")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            app.logger.e("Sync", "Background sync crashed", e)
        }
        // Outside the try, so one failed sync doesn't end the chain.
        SyncScheduler.scheduleNextShort(app, app.syncSettings.intervalMinutes.value)
        // Always success: the ring keeps unsaved data, so the next run picks it up
        return Result.success()
    }
}
