package com.trasbd.ringbridge

import android.app.Application
import androidx.health.connect.client.HealthConnectClient
import com.trasbd.lib.log.CompositeLogger
import com.trasbd.lib.log.fileLogger.FileLogger
import com.trasbd.lib.log.fileLogger.LogFile
import com.trasbd.lib.log.uiLogger.UiLogger
import com.trasbd.lib.utilities.loggingCoroutineExceptionHandler
import com.trasbd.ringbridge.ble.RingClient
import com.trasbd.ringbridge.healthconnect.HealthConnectService
import com.trasbd.ringbridge.sync.SyncManager
import com.trasbd.ringbridge.sync.SyncScheduler
import com.trasbd.ringbridge.sync.SyncSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** Holds what the screen and background sync share, so there is only ever one ring connection. */
class RingBridgeApplication : Application() {

    companion object {
        const val RING_MAC = "07:35:00:01:8A:EC"
    }

    // Named in file_paths.xml so other apps can open them, and in data_extraction_rules.xml to keep
    // them out of cloud backups
    // "by lazy" creates each of these on first use. filesDir and other Android features aren't
    // ready yet while the Application object is being built.
    private val logFolder by lazy { File(filesDir, "logs").apply { mkdirs() } }
    val syncLog by lazy { LogFile(File(logFolder, "sync_log.txt")) }
    val skippedLog by lazy { LogFile(File(logFolder, "skipped_records.txt")) }

    val uiLogger = UiLogger()
    // Everything goes to the on-screen console and to a file, because the console is empty after a
    // background sync or a restart.
    val logger by lazy { CompositeLogger(uiLogger, FileLogger(syncLog)) }

    // Main thread, because RingClient relies on it. SupervisorJob keeps one failure from stopping
    // everything after it.
    private val scope by lazy {
        CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate +
                    loggingCoroutineExceptionHandler(logger, "RingBridge")
        )
    }

    val healthConnectClient by lazy { HealthConnectClient.getOrCreate(this) }

    val syncSettings by lazy { SyncSettings(this) }

    val ring by lazy {
        RingClient(
            this,
            RING_MAC,
            // CHANGED: pass syncSettings so HealthConnectService can persist the last step checkpoint.
            HealthConnectService(healthConnectClient, logger, skippedLog, syncSettings),
            logger,
            scope
        )
    }

    val syncManager by lazy { SyncManager(this) }

    /** Number of app screens that exist. While there is one, a sync leaves the ring connected. */
    var openScreens = 0

    override fun onCreate() {
        super.onCreate()
        // Runs whenever Android starts the app, with or without a screen.
        SyncScheduler.ensureScheduled(this, syncSettings.intervalMinutes.value)
    }
}
