package com.trasbd.ringbridge.ble

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.Context.BLUETOOTH_SERVICE
import android.os.SystemClock
import androidx.annotation.RequiresPermission
import com.trasbd.lib.log.ILogger
import com.trasbd.ringbridge.ble.FrameCodec.buildBe94Frame
import com.trasbd.ringbridge.ble.FrameCodec.reassembleFrame
import com.trasbd.ringbridge.healthconnect.HealthConnectService
import com.trasbd.ringbridge.protocol.BleTime
import com.trasbd.ringbridge.protocol.HealthSession
import com.trasbd.ringbridge.protocol.HealthType
import com.trasbd.ringbridge.protocol.PowerStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.UUID


/**
 * The one connection to the ring, shared by the app screen and background sync.
 * All state is touched only on [scope], which must run on the main thread.
 */
class RingClient(
    private val context: Context,
    private val mac: String,
    private val healthService: HealthConnectService,
    private val logger: ILogger,
    private val scope: CoroutineScope
) {

    companion object {
        const val OFFSET_2000 = 946_684_800 // seconds

        fun cmd(group: Int, type: Int): Int {
            require(group in 0..0xFF)
            require(type in 0..0xFF)
            return (group shl 8) or type
        }

        fun decodeCmd(cmd: Int): Pair<Int, Int> {
            val group = (cmd shr 8) and 0xFF
            val type = cmd and 0xFF
            return group to type
        }

        // NEW: "const val" is a fixed value. The _000L is just 000 with a separator for reading,
        // and L makes it a Long, which delay() and the clock functions use.
        //
        // No packet for this long while waiting for an answer means it isn't coming
        private const val COMMAND_TIMEOUT_MS = 20_000L
        private const val CONNECT_TIMEOUT_MS = 40_000L
        private const val TRANSFER_TIMEOUT_MS = 180_000L

        // A record that ended more recently than this may still be growing
        private const val RECENT_RECORD_MS = 60 * 60_000L

        // NEW: "and 0xF0" keeps only the first hex digit, so this matches F0 to FF. toInt() is
        // needed because Kotlin has no "and" for plain bytes without an extra import.
        /** The ring answers a command it rejects with a single 0xFx byte. */
        private fun isError(payload: ByteArray) =
            payload.size == 1 && (payload[0].toInt() and 0xF0) == 0xF0
    }

    // NEW: a true/false result can't tell "nothing new" from "failed", and the sync screen shows
    // which it was.
    enum class TransferResult { SAVED, EMPTY, DEFERRED, FAILED }

    // ----- Connected -----
    private val _isConnected = MutableStateFlow(false)
    val isConnected = _isConnected.asStateFlow()

    // ----- Ready -----
    private val _isReady = MutableStateFlow(false)
    val isReady = _isReady.asStateFlow()


    private var healthSession: HealthSession? = null

    // NEW: "get()" works this out each time it is read, so it can never be out of date.
    val isLiveHrRunning
        get() = healthSession?.healthType ==
                cmd(HealthSession.HR_LIVE_CMD_GROUP, HealthSession.HR_LIVE_CMD_TYPE)

    private var powerStats = PowerStats(context, logger)
    val batteryLevel
        get() = powerStats.batteryLevel

    val chargeDateTime
        get() = powerStats.chargeDateTime

    // CHANGED: these two were "lateinit var". lateinit means "I promise to set this before it's
    // used", and it can never go back to being empty. Now that the app disconnects after each sync,
    // "no connection" is a normal state, so they need to be able to hold null. The ? in the type
    // allows null, and then Kotlin won't compile code that uses them without handling the null
    // case. With lateinit, using one too early crashes the app instead.
    private var bluetoothGatt: BluetoothGatt? = null
    private var be94WriteChar: BluetoothGattCharacteristic? = null

    /** Belongs to the current connection attempt. Callbacks from older ones are ignored. */
    // NEW: null means there is no connection and none being made.
    private var activeCallback: RingGattCallback? = null
    // NEW: when the connection attempt began, to tell "still trying" from "gave up".
    private var connectStartedAt = 0L

    /** Commands waiting their turn, and the one the ring is answering now. */
    // CHANGED: the command being answered used to be sendQueue[0]. It now has its own variable,
    // inFlight, so the queue only holds commands that haven't been sent.
    private val sendQueue = ArrayDeque<PendingCommand>()
    private var inFlight: PendingCommand? = null

    /** The ring has acknowledged [inFlight], but its records are still arriving. */
    // Not new, only moved down here next to inFlight, because the two are used together.
    private var cmdAck: Boolean = false

    // NEW: holds a history transfer until all of it has arrived and been checked. healthSession
    // above is now only used for live heart rate.
    private val historyTransfer = HistoryTransfer()

    // NEW: a Job is a handle to a running coroutine. Keeping it lets the timer be cancelled.
    private var commandTimeout: Job? = null

    /** Syncs waiting for a transfer to be saved, by request command. */
    // NEW: a CompletableDeferred is a result that arrives later. One side calls await() and pauses,
    // the other calls complete(value) and wakes it up.
    private val transfers = mutableMapOf<Int, CompletableDeferred<TransferResult>>()

    // CHANGED: was one shared callback object. Now each connection gets its own, so a late event
    // from an old connection can't disturb the new one.
    private inner class RingGattCallback : BluetoothGattCallback() {
        private val cccdQueue = ArrayDeque<Pair<BluetoothGattDescriptor, ByteArray>>()

        /** Android calls back on its own threads, so everything moves to [scope], in order. */
        private fun onScope(block: () -> Unit) {
            // CHANGED: this replaces rxMutex. Packets are handled one at a time and in order
            // because they all run on the main thread.
            scope.launch { if (activeCallback === this@RingGattCallback) block() }
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onConnectionStateChange(
            gatt: BluetoothGatt, status: Int, newState: Int
        // CHANGED: "= onScope { }" was a plain "{ }" body. Same code inside, but it now runs on the
        // main thread. The three callbacks below do the same.
        ) = onScope {
            logger.d(
                "RingBridge", "onConnectionStateChange status=$status newState=$newState"
            )

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                logger.i("RingBridge", "✅ Connected, discovering services")
                _isConnected.value = true
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                // CHANGED: used to only clear the two flags. The queue has to be cleared too, or a
                // command left over from this connection would block every command after
                // reconnecting.
                closeConnection()
                logger.i("RingBridge", "❌ Disconnected (status $status)")
            }
        }


        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = onScope {
            for (service in gatt.services) {
                if (service.uuid == RingUuids.UUID_BE94_SERVICE) {
                    for (ch in service.characteristics) {
                        if (ch.uuid == RingUuids.UUID_BE94_WRITE) {
                            be94WriteChar = ch
                            logger.i("RingBridge", "✅ BE94 write characteristic ready")

                        }
                    }
                }

                for (ch in service.characteristics) {
                    if (ch.uuid !in RingUuids.NOTIFY_ALLOWLIST) continue

                    val props = ch.properties
                    val canNotify = props and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
                    val canIndicate = props and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0

                    if (canNotify || canIndicate) {
                        // CHANGED: was enableNotifications(). It now only fills the queue, and the
                        // writing starts once everything is in it. That is why cccdWriting is gone.
                        queueNotifications(gatt, ch)
                    }
                }
            }

            // CHANGED: give up if the ring's service is missing, so a background sync fails cleanly
            // instead of waiting on a connection that can't work.
            if (be94WriteChar == null) {
                logger.e("RingBridge", "❌ Ring service not found (status $status)")
                disconnect()
            } else {
                writeNextCccd(gatt)
            }
        }


        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        private fun queueNotifications(
            gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic
        ) {
            gatt.setCharacteristicNotification(characteristic, true)
            val props = characteristic.properties
            val canIndicate = props and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
            val cccd = characteristic.getDescriptor(
                UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
            )

            if (cccd != null) {

                val cccdValue = if (canIndicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE

                cccdQueue.add(cccd to cccdValue)

            } else {
                logger.e("RingBridge", "❌ CCCD not found")
            }
        }


        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        private fun writeNextCccd(gatt: BluetoothGatt) {
            // CHANGED: uses the gatt passed in, because bluetoothGatt can now be null. "first" and
            // "second" are the two halves of the Pair.
            val next = cccdQueue.removeFirstOrNull()
            if (next != null) {
                gatt.writeDescriptor(next.first, next.second)
                return
            }

            logger.i("RingBridge", "✅ All CCCDs written")
            _isReady.value = true
            // CHANGED: the clock is now set on every connect, not only from the button.
            // The ring loses its clock when its battery dies, and doesn't follow daylight saving.
            setTime()
            requestBatteryData()
        }


        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onDescriptorWrite(
            gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int
        ) = onScope {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                writeNextCccd(gatt)
            } else {
                logger.e("RingBridge", "❌ CCCD write failed: $status")
                // CHANGED: disconnect, because without notifications the ring's replies never
                // arrive.
                disconnect()
            }
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray
        ) = onScope {
            logger.d(
                "RingBridge", "NOTIFY ${characteristic.uuid}: ${
                value.joinToString(" ") { "%02X".format(it) }
            }")

            // CHANGED: no scope.launch or lock here, since onScope already does that job. The size
            // check is gone because reassembleFrame returns null for anything under 4 bytes.
            val full = reassembleFrame(value)
            if (full != null) {
                val frame = FrameCodec.decodeFrame(full)
                logger.d(
                    "RingBridge", "Received ${frame.group} ${frame.subtype} ${
                    frame.payload.joinToString(" ") {
                        "%02X".format(it)
                    }
                }")
                handleFrame(frame.group, frame.subtype, frame.payload)
            }
        }


    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun handleFrame(group: Int, subtype: Int, payload: ByteArray) {
        // CHANGED: same idea as before (match the reply, set cmdAck, pop when done), but the
        // command now stays in inFlight until it is finished. It used to leave the queue as soon as
        // the ring acknowledged it, so a new command could be sent while records were still
        // arriving. Replies to group 1 commands and "no records" replies now pop too. Before,
        // neither did, so the next queued command was never sent.
        var popped = false
        val cmd = cmd(group, subtype)
        // CHANGED: was sendQueue[0]. Copying it to a val also lets Kotlin remember the null check
        // below. It can't do that for a var, which could change in between.
        val head = inFlight
        if (head != null) {
            restartCommandTimeout()
            if ((head.group == group && head.subtype == subtype) || (cmd in 1301..<1400 && head.cmd in 1301..<1400)) {
                if (isError(payload)) {
                    failCommand("Ring refused command ${head.cmd}")
                    return
                }
                cmdAck = true
                historyTransfer.start()
                // A health reply this long is followed by records, anything else is the whole answer
                popped = group != HealthSession.HEALTH_GROUP || payload.size < HistoryTransfer.HEADER_SIZE
            } else if (cmd == HealthSession.END_COMMAND && cmdAck) {
                // NEW: check the transfer before using it. Deleting after a partial transfer would
                // lose the missing records for good.
                val problem = historyTransfer.findProblem(payload)
                if (problem != null) {
                    failCommand("Transfer ${head.cmd} failed: $problem. Nothing saved or deleted")
                    return
                }
                popped = true
            } else if (group == HealthSession.HEALTH_GROUP && cmdAck) {
                historyTransfer.add(payload)
            }
        }

        // CHANGED: try/finally, so an unhandled subtype below can't leave the queue stuck.
        try {
            when (group) {
                // CHANGED: the "popped = ..." lines that were in each branch are now worked out
                // once, above.
                1 -> handleGroup1(subtype, payload)
                2 -> handleGroup2(subtype, payload)
                // CHANGED: also passes what was sent, because the ring answers start and stop alike.
                // It is null when this packet does not answer the command in flight.
                3 -> handleGroup3(subtype, payload, if (popped) head?.payload else null)
                // NEW: messages the ring sends by itself. They used to be ignored.
                HealthSession.LIVE_RESULT_GROUP -> handleGroup4(subtype, payload)
                // CHANGED: only called once the whole answer is in and checked. An end packet that
                // nothing was waiting for is ignored, and the ring still has those records.
                HealthSession.HEALTH_GROUP -> if (popped && head != null) handleHistory(head.cmd)
                6 -> handleGroup6(subtype, payload)
            }
        } finally {
            // CHANGED: === asks "is it the very same object?", not "is it equal?". It avoids
            // finishing a different command if this one was already dropped, for example by a
            // disconnect.
            if (popped && inFlight === head) finishCommand(true)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun handleGroup6(subtype: Int, payload: ByteArray) {
        when (subtype) {
            HealthSession.HR_LIVE_TYPE -> {
                handleHealth(HealthSession.HR_LIVE_GROUP, subtype, payload)
            }

            else -> throw NotImplementedError("Group 6 subtype")
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    // CHANGED: sent was added, and is passed on to the session.
    private fun handleGroup3(subtype: Int, payload: ByteArray, sent: ByteArray?) {
        when (subtype) {
            HealthSession.HR_LIVE_CMD_TYPE -> {
                handleHealth(HealthSession.HR_LIVE_CMD_GROUP, subtype, payload, sent)
            }

            else -> throw NotImplementedError("Group 3 subtype")
        }
    }

    // NEW: without this, a session the ring had ended stayed open until Stop HR was pressed, and
    // every sync was skipped until then.
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun handleGroup4(subtype: Int, payload: ByteArray) {
        when (subtype) {
            HealthSession.LIVE_RESULT_TYPE -> {
                handleHealth(HealthSession.LIVE_RESULT_GROUP, subtype, payload)
            }

            // Not an error, because the ring can send these at any time without being asked
            else -> logger.d("RingBridge", "Group 4 subtype $subtype ignored")
        }
    }


    /** Returns false if Bluetooth is unavailable. Does nothing if already connected or connecting. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(): Boolean {
        logger.d("RingBridge", "startBle() called")

        val bluetoothManager = context.getSystemService(BLUETOOTH_SERVICE) as BluetoothManager

        val adapter = bluetoothManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            logger.e("RingBridge", "Bluetooth adapter not available or disabled")
            closeConnection()
            return false
        }

        val device = adapter.getRemoteDevice(mac)

        // CHANGED: safe to call twice. The screen and background sync share this client, so either
        // may already have connected.
        if (activeCallback != null) {
            val linkUp = bluetoothManager.getConnectionState(
                device, BluetoothProfile.GATT
            ) == BluetoothProfile.STATE_CONNECTED
            val stillTrying =
                !isReady.value && SystemClock.elapsedRealtime() - connectStartedAt < CONNECT_TIMEOUT_MS
            if (stillTrying || (linkUp && isReady.value)) return true
            // Android doesn't always report a lost connection, such as when Bluetooth is turned off
            closeConnection()
        }

        logger.i("RingBridge", "Connecting to $mac")
        // NEW: remembered in activeCallback before connecting, so the first event isn't mistaken
        // for an old one.
        val callback = RingGattCallback()
        activeCallback = callback
        // NEW: elapsedRealtime counts from when the phone started, so changing the phone's clock
        // can't confuse it.
        connectStartedAt = SystemClock.elapsedRealtime()
        bluetoothGatt = device.connectGatt(
            context, false,              // do NOT autoConnect
            callback, BluetoothDevice.TRANSPORT_LE
        )
        return true
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        if (activeCallback == null) return
        // NEW: "?." means "only if it isn't null". Without a connection this line does nothing.
        bluetoothGatt?.disconnect()
        closeConnection()
        logger.i("RingBridge", "Disconnected")
    }

    /** Releases the connection and fails everything that was waiting on it. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun closeConnection() {
        // NEW: close() is needed because Android only allows a limited number of open connections,
        // and background sync makes a new one each time.
        activeCallback = null
        bluetoothGatt?.close()
        bluetoothGatt = null
        be94WriteChar = null
        _isConnected.value = false
        _isReady.value = false
        healthSession = null
        FrameCodec.reset()

        commandTimeout?.cancel()
        // NEW: copied to a list before clearing, because waking a waiter can run code that adds new
        // commands. listOfNotNull gives an empty list when inFlight is null.
        val unanswered = listOfNotNull(inFlight) + sendQueue
        inFlight = null
        sendQueue.clear()
        unanswered.forEach { it.answered.complete(false) }

        val waiting = transfers.values.toList()
        transfers.clear()
        waiting.forEach { it.complete(TransferResult.FAILED) }
    }

    /** Connects if needed and waits until the ring can take commands. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun connectAndWait(): Boolean {
        // NEW: background sync needs to know when the ring is ready. The buttons don't, because the
        // screen shows it.
        if (!connect()) return false
        // NEW: "suspend" functions can pause without freezing the app. first { it } waits until
        // isReady is true. withTimeoutOrNull gives null if time runs out, and "?:" turns that null
        // into false.
        return withTimeoutOrNull(CONNECT_TIMEOUT_MS) { isReady.first { it } } ?: false
    }

    /** Requests one kind of history and waits until it is saved and cleared from the ring. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun syncHistory(type: HealthType): TransferResult {
        // NEW: requestHealthData() and requestSleepData() return right away. A sync has to wait for
        // the result, or it would disconnect in the middle of a transfer. Works for any
        // HealthType.
        if (!isReady.value) return TransferResult.FAILED
        val result = CompletableDeferred<TransferResult>()
        transfers[type.request] = result
        try {
            sendCmd(type.request)
            return withTimeoutOrNull(TRANSFER_TIMEOUT_MS) { result.await() }
                ?: TransferResult.FAILED
        } finally {
            if (transfers[type.request] === result) transfers.remove(type.request)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun requestBatteryData() {
        sendCmd(cmd(PowerStats.POWER_GROUP, PowerStats.POWER_TYPE))
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun startLiveHRSession() {
        sendCmd(
            cmd(HealthSession.HR_LIVE_CMD_GROUP, HealthSession.HR_LIVE_CMD_TYPE),
            HealthSession.HR_LIVE_START_PAYLOAD
        )
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun stopLiveHRSession() {
        sendCmd(
            cmd(HealthSession.HR_LIVE_CMD_GROUP, HealthSession.HR_LIVE_CMD_TYPE),
            HealthSession.HR_LIVE_STOP_PAYLOAD
        )
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun setTime(time: Instant = Instant.now())
    {
        sendCmd(BleTime.SET_TIME_CMD, BleTime.encode(time))
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun setHRInterval(interval: Int = 30) {
        sendCmd(cmd(HealthSession.HR_INTERVAL_GROUP, HealthSession.HR_INTERVAL_TYPE), byteArrayOf(1,interval.toByte()))
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun requestHealthData() {
        sendCmd(cmd(HealthSession.HEALTH_GROUP, HealthSession.ALL_HEALTH_TYPE))
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun requestSleepData() {
        sendCmd(cmd(HealthSession.HEALTH_GROUP, HealthSession.SLEEP_HEALTH_TYPE))
    }


    /** The result completes with true once the ring answers, or false if it never will. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun sendCmd(cmd: Int, payload: ByteArray = byteArrayOf()): Deferred<Boolean> {
        // CHANGED: returns a Deferred, so a sync can wait for the ring to confirm its deletes.
        // Callers that don't care can ignore it.
        val pending = PendingCommand(cmd, cmd shr 8 and 0xFF, cmd and 0xFF, payload)
        if (!isReady.value) {
            logger.e("RingBridge", "❌ Not ready yet")
            pending.answered.complete(false)
            return pending.answered
        }
        sendQueue.add(pending)
        sendNext()
        return pending.answered
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun sendNext() {
        // CHANGED: was sendPending(). This is the only place that sends, and it sends one command
        // at a time.
        if (inFlight != null) return
        // CHANGED: was the ::bluetoothGatt.isInitialized check, which only works on lateinit. "?:
        // return" means "if it's null, stop here", and after it gatt can't be null.
        val gatt = bluetoothGatt ?: return
        val writeChar = be94WriteChar ?: return
        val pending = sendQueue.removeFirstOrNull() ?: return

        inFlight = pending
        cmdAck = false
        restartCommandTimeout()

        val frame = buildBe94Frame(pending.cmd, pending.payload)
        val status = gatt.writeCharacteristic(
            writeChar, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        )
        // NEW: Android's answer used to be ignored. If sending fails, this logs it and the timeout
        // moves the queue along.
        if (status != BluetoothStatusCodes.SUCCESS) {
            logger.e("RingBridge", "Could not send ${pending.cmd} (status $status)")
        }
        logger.d(
            "RingBridge", "Sent ${pending.cmd} " + frame.joinToString(" ") { "%02X".format(it) })

    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun finishCommand(answered: Boolean) {
        // NEW: the order matters. inFlight is cleared before sendNext(), which won't send while
        // something is in flight.
        val finished = inFlight ?: return
        commandTimeout?.cancel()
        inFlight = null
        finished.answered.complete(answered)
        sendNext()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun restartCommandTimeout() {
        // NEW: without a timeout, one lost reply would block the queue until the app restarted.
        // Every packet received restarts it, so long transfers are fine.
        commandTimeout?.cancel()
        commandTimeout = scope.launch {
            delay(COMMAND_TIMEOUT_MS)
            failCommand("No answer to command ${inFlight?.cmd}")
        }
    }

    /** Gives up on the current command and moves on to the next. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun failCommand(reason: String) {
        val head = inFlight ?: return
        logger.e("RingBridge", "❌ $reason, moving on")
        finishTransfer(head.cmd, TransferResult.FAILED)
        finishCommand(false)
    }

    private fun handleGroup1(subtype: Int, @Suppress("unused") payload: ByteArray) {
        when (subtype) {
            BleTime.SET_TIME_TYPE -> {
                logger.i("RingBridge", "✅ Time set")
            }
            HealthSession.HR_INTERVAL_TYPE -> {
                logger.i("RingBridge", "✅ HR interval set")
            }

            else -> TODO("Group 1 Type $subtype not handled")
        }

    }

    private fun handleGroup2(subtype: Int, payload: ByteArray) {
        when (subtype) {
            PowerStats.POWER_TYPE -> {
                powerStats.ingest(payload)
            }

            else -> throw NotImplementedError("Group 2 Type $subtype not handled")
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    // CHANGED: sent was added. The default of null means callers without a command can leave it out.
    private fun handleHealth(
        group: Int, subtype: Int, payload: ByteArray, sent: ByteArray? = null
    ) {
        val session = healthSession ?: HealthSession(logger).also {
            healthSession = it
        }

        session.ingest(group, subtype, payload, sent)

        // CHANGED: the parsing and saving that used to be in this block moved to save(), because
        // history data needs it too.
        if (session.complete) {
            healthSession = null
            // NEW: a measurement can end before the first reading, and then there is nothing to save.
            if (session.blocks.isEmpty()) {
                logger.w("RingBridge", "Live session ended without any readings")
                return
            }
            save(session)
        }
    }

    /** [request] is answered in full. Its records, if there were any, are in [historyTransfer]. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun handleHistory(request: Int) {
        if (historyTransfer.isEmpty) {
            // Deletes end up here too, and there is nothing to report for those
            if (HealthType.ALL.any { it.request == request }) {
                logger.i("RingBridge", "Nothing new for $request")
            }
            finishTransfer(request, TransferResult.EMPTY)
            return
        }

        val session = HealthSession(logger)
        session.load(request, historyTransfer.data())
        save(session)
    }

    // CHANGED: this was the second half of handleHealth. Live and history data both use it.
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun save(session: HealthSession) {
        val request = session.healthType ?: return
        scope.launch {
            // CHANGED: errors are caught here so the waiting sync hears about them. Nothing is
            // deleted when saving fails.
            val result = try {
                val data = session.parse()
                logger.d("RingBridge", data.toString())
                saveAndDelete(request, data)
            // NEW: Kotlin stops coroutines by throwing this, so it isn't a real error and has to be
            // passed on.
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e("RingBridge", "❌ Could not save $request, the ring keeps it", e)
                TransferResult.FAILED
            }
            finishTransfer(request, result)
        }
    }

    private fun finishTransfer(request: Int, result: TransferResult) {
        transfers.remove(request)?.complete(result)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun saveAndDelete(request: Int, data: Any): TransferResult {
        // CHANGED: the delete commands come from the HealthType.ALL table instead of a when on the
        // data class, so a new record type needs no change here.
        //
        // Null for live data, which is never stored on the ring
        val type = HealthType.ALL.find { it.request == request }

        // NEW: a sync can run while you are asleep. Saving then would store half a night and delete
        // it from the ring.
        //
        // Only a sync waits. A button press saves right away.
        // "as?" means "treat it as this type if it is one, otherwise null". Live data gives null.
        val newestEnd = (data as? HealthSession.DecodedHistory)?.newestRecordEnd
        if (type?.waitUntilOver == true && request in transfers && newestEnd != null) {
            val now = System.currentTimeMillis()
            if (newestEnd in (now - RECENT_RECORD_MS)..(now + RECENT_RECORD_MS)) {
                logger.i("RingBridge", "${type.name} may not be over, leaving it on the ring for now")
                return TransferResult.DEFERRED
            }
        }

        // CHANGED: same rule as your "if (healthWriter.write(data))", turned around: stop here if
        // nothing was saved, otherwise go on to the deletes.
        if (!healthService.write(data)) return TransferResult.EMPTY

        // NEW: orEmpty() gives an empty list when type is null, so live data deletes nothing. map
        // collects one Deferred for each delete, and awaitAll() below waits for all of them.
        val deletes = type?.deletes.orEmpty().map { sendCmd(it, HealthSession.DELETE_PAYLOAD) }

        // Waiting keeps a background sync from disconnecting before the ring has deleted them
        if (!deletes.awaitAll().all { it }) {
            logger.w("RingBridge", "Saved, but the ring didn't confirm every delete")
        }
        return TransferResult.SAVED
    }

}
