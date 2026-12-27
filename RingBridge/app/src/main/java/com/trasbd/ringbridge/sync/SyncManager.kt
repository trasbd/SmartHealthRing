package com.trasbd.ringbridge.sync

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import com.trasbd.ringbridge.RingBridgeApplication
import com.trasbd.ringbridge.ble.RingClient.TransferResult
import com.trasbd.ringbridge.protocol.HealthType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** One full sync: connect, set the clock, save each kind of history, disconnect. */
class SyncManager(private val app: RingBridgeApplication) {

    // Same pattern as isConnected in RingClient: the private one can be changed, the public one can
    // only be read.
    private val _isSyncing = MutableStateFlow(false)
    val isSyncing = _isSyncing.asStateFlow()

    @SuppressLint("MissingPermission") // Checked first
    suspend fun sync(trigger: String) = withContext(Dispatchers.Main.immediate) {
        val logger = app.logger

        // Sync Now and a background sync can overlap, and they share one connection.
        if (_isSyncing.value) {
            logger.i("Sync", "$trigger sync skipped, one is already running")
            // "return@withContext" leaves just this block. A plain return isn't allowed inside it.
            return@withContext
        }
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            finish(false, "Bluetooth permission is missing")
            return@withContext
        }
        val ring = app.ring
        // The ring is busy measuring, so leave it alone until that is done.
        if (ring.isLiveHrRunning) {
            logger.i("Sync", "$trigger sync skipped, live heart rate is running")
            return@withContext
        }

        _isSyncing.value = true
        try {
            logger.i("Sync", "$trigger sync started")
            // Connecting also sets the ring's clock
            if (!ring.connectAndWait()) {
                finish(false, "Could not reach the ring")
                return@withContext
            }

            val results = HealthType.ALL.map { it.name to ring.syncHistory(it) }
            finish(
                results.none { (_, result) -> result == TransferResult.FAILED },
                results.joinToString { (name, result) -> "$name ${describe(result)}" }
            )
        // finally runs however the sync ends, so it can't get stuck on "Syncing...".
        } finally {
            _isSyncing.value = false
            // Staying connected in the background would drain the ring and the phone.
            if (app.openScreens == 0) ring.disconnect()
        }
    }

    private fun finish(success: Boolean, result: String) {
        app.syncSettings.recordSync(success, result)
        if (success) app.logger.i("Sync", "Sync finished: $result")
        else app.logger.w("Sync", "Sync failed: $result")
    }

    private fun describe(result: TransferResult) = when (result) {
        TransferResult.SAVED -> "saved"
        TransferResult.EMPTY -> "had nothing new"
        TransferResult.DEFERRED -> "waiting until it's over"
        TransferResult.FAILED -> "failed"
    }
}
