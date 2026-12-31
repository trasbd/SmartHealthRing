package com.trasbd.ringbridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresPermission
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import com.trasbd.lib.log.fileLogger.LogFile
import com.trasbd.lib.permission.PermissionModel
// CHANGED: these two moved from ringbridge.ui to the shared library.
import com.trasbd.lib.ui.model.PermissionUiModel
import com.trasbd.lib.ui.theme.TrasbdTheme
import com.trasbd.lib.utilities.loggingCoroutineExceptionHandler
import com.trasbd.ringbridge.permission.BluetoothPermission
import com.trasbd.ringbridge.permission.HealthConnectPermission
import com.trasbd.ringbridge.sync.SyncScheduler
import com.trasbd.ringbridge.ui.MainScreen
import com.trasbd.ringbridge.ui.model.RingUiModel
import com.trasbd.ringbridge.ui.model.SyncUiModel
import kotlinx.coroutines.launch
import java.time.Instant

class MainActivity : ComponentActivity() {
    // CHANGED: the ring, logger and writer moved to RingBridgeApplication. Background sync runs
    // without a screen, so the screen can't own them.
    private val app get() = application as RingBridgeApplication
    private val ring get() = app.ring

    // CHANGED: "by lazy" creates it on first use. It needs app.logger, and "application" isn't
    // available yet while the activity object is being built.
    private val coroutineExceptionHandler by lazy {
        loggingCoroutineExceptionHandler(app.logger, "RingBridge")
    }

    private lateinit var blePermissions: BluetoothPermission
    private lateinit var healthConnectPermissions: HealthConnectPermission

    // Use Compose state for the permission models
    private var bleState = mutableStateOf(PermissionModel.PermissionState.UNKNOWN)
    private var hcState = mutableStateOf(PermissionModel.PermissionState.UNKNOWN)
    // NEW: Compose state, like the two above, so the screen redraws when it changes.
    private var batteryUnrestricted = mutableStateOf(true)

    @SuppressLint("MissingPermission")
    private val bleLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            lifecycleScope.launch(coroutineExceptionHandler) {
                bleState.value = blePermissions.update()
                if (bleState.value == PermissionModel.PermissionState.GRANTED) {
                    ring.connect()
                }
            }
        }

    private val healthConnectLauncher =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
            lifecycleScope.launch(coroutineExceptionHandler) {
                hcState.value = healthConnectPermissions.update()
            }
        }


    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // NEW: tells background sync to stay connected while the app is open.
        app.openScreens++

        blePermissions = BluetoothPermission(this, bleLauncher, app.logger)
        healthConnectPermissions =
            HealthConnectPermission(this, app.healthConnectClient, healthConnectLauncher, app.logger)

        if (blePermissions.permissionState != PermissionModel.PermissionState.GRANTED) {
            lifecycleScope.launch(coroutineExceptionHandler) { blePermissions.request() }
        }



        enableEdgeToEdge()
        setContent {
            // CHANGED: was RingBridgeTheme. Same theme, renamed when it moved to the shared library.
            TrasbdTheme {
                // 2. COLLECT the flows from RingClient here
                val isConnected by ring.isConnected.collectAsState()
                val isReady by ring.isReady.collectAsState()
                val batteryLevel by ring.batteryLevel.collectAsState()
                val chargeDate by ring.chargeDateTime.collectAsState()
                // NEW: works like the ring values above. The screen updates whenever one of these
                // changes.
                val intervalMinutes by app.syncSettings.intervalMinutes.collectAsState()
                val lastSync by app.syncSettings.lastSync.collectAsState()
                val isSyncing by app.syncManager.isSyncing.collectAsState()

                val blePermission = PermissionUiModel(
                    bleState.value
                ) { lifecycleScope.launch(coroutineExceptionHandler) { blePermissions.request() } }
                val hcPermission = PermissionUiModel(
                    hcState.value
                ) { lifecycleScope.launch(coroutineExceptionHandler) { healthConnectPermissions.request() } }
                val ringUi = RingUiModel(
                    isConnected,
                    isReady,
                    batteryLevel,
                    chargeDate,
                    { ring.connect() },
                    { ring.requestBatteryData() },
                    { ring.requestHealthData() },
                    { ring.requestSleepData() },
                    { ring.startLiveHRSession() },
                    { ring.stopLiveHRSession() },
                    onSetTime = { ring.setTime(Instant.now()) },
                    onTest = { ring.setHRInterval(10) }
                )
                val syncUi = SyncUiModel(
                    intervalMinutes = intervalMinutes,
                    lastSync = lastSync,
                    isSyncing = isSyncing,
                    isBatteryUnrestricted = batteryUnrestricted.value,
                    onIntervalChange = { changeInterval(it) },
                    onSyncNow = {
                        lifecycleScope.launch(coroutineExceptionHandler) { app.syncManager.sync("Manual") }
                    },
                    onOpenBatterySettings = { openAppSettings() },
                    onOpenSyncLog = { openLogFile(app.syncLog) },
                    onOpenSkippedLog = { openLogFile(app.skippedLog) }
                )


                @SuppressLint("MissingPermission") MainScreen(
                    blePermission, hcPermission, ringUi, syncUi, logger = app.uiLogger
                )
            }
        }
    }

    // Update permission states when returning to app
    override fun onResume() {
        super.onResume()
        batteryUnrestricted.value =
            // NEW: checked on return from Settings, to hide the battery button once it's done.
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        lifecycleScope.launch(coroutineExceptionHandler) {
            bleState.value = blePermissions.update()
            hcState.value = healthConnectPermissions.update()
        }
    }

    @SuppressLint("MissingPermission") // Does nothing unless already connected
    override fun onDestroy() {
        // NEW: the connection used to belong to this screen. Now it is shared, so it has to be
        // closed when the last screen goes away.
        super.onDestroy()
        app.openScreens--
        // Not finishing means a rotation, where the new screen keeps using the connection
        if (isFinishing && app.openScreens == 0 && !app.syncManager.isSyncing.value) {
            ring.disconnect()
        }
    }

    private fun changeInterval(minutes: Int) {
        if (minutes == app.syncSettings.intervalMinutes.value) return
        app.syncSettings.setInterval(minutes)
        SyncScheduler.reschedule(app, minutes)
        app.logger.i("Sync", if (minutes == 0) "Background sync off" else "Syncing every $minutes min")
    }

    private fun openLogFile(log: LogFile) {
        if (!log.file.exists()) {
            Toast.makeText(this, "Nothing logged yet", Toast.LENGTH_SHORT).show()
            return
        }
        // NEW: other apps can't read this app's files, so the chosen app gets read access to this
        // one file.
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", log.file)
        // "apply" runs the block on the new Intent and then returns it, which saves repeating
        // "intent." on each line.
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "text/plain")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Open Log File"))
    }

    /** Battery use is set on the app's own settings page. */
    private fun openAppSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }
}
