@file:Suppress("SpellCheckingInspection")

package com.trasbd.ringbridge.protocol

import androidx.health.connect.client.records.SleepSessionRecord
import com.trasbd.lib.log.ILogger
import com.trasbd.ringbridge.ble.RingClient
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale

class HealthSession(logger: ILogger) {
    companion object {

        const val HEALTH_GROUP = 5
        const val SLEEP_HEALTH_TYPE = 4
        const val ALL_HEALTH_TYPE = 9


        const val HR_LIVE_CMD_GROUP = 3
        const val HR_LIVE_CMD_TYPE = 47
        val HR_LIVE_START_PAYLOAD = byteArrayOf(0x01, 0x00)
        val HR_LIVE_STOP_PAYLOAD = byteArrayOf(0x00, 0x00)
        const val HR_LIVE_GROUP = 6
        const val HR_LIVE_TYPE = 1

        // NEW: the message the ring sends by itself when a live measurement is over. The payload is
        // two bytes: which measurement (0 = heart rate, the same number as the second byte of the
        // start command) and the result (1 = finished, 2 = failed, anything else = cancelled).
        const val LIVE_RESULT_GROUP = 4
        const val LIVE_RESULT_TYPE = 14

        const val HR_INTERVAL_GROUP = 1
        const val HR_INTERVAL_TYPE = 12

        const val END_SUBTYPE = 128
        const val END_COMMAND = 1408
        val END_PAYLOAD = byteArrayOf()

        val DELETE_PAYLOAD = byteArrayOf(0x02)
        val DELETE_HEALTH_CMD = listOf(1344, 1346, 1347, 1348)
        const val DELETE_SLEEP_CMD = 1345

        val SLEEP_TYPES = mapOf<Int, Int>(
            241 to SleepSessionRecord.STAGE_TYPE_DEEP,
            242 to SleepSessionRecord.STAGE_TYPE_LIGHT,
            243 to SleepSessionRecord.STAGE_TYPE_REM,
            244 to SleepSessionRecord.STAGE_TYPE_AWAKE
        )

        const val OFFSET_2000 = RingClient.OFFSET_2000 // seconds
    }

    var healthType: Int? = null
    var blocks = mutableListOf<ByteArray>()
    var complete: Boolean = false

    // NEW: when each entry in blocks arrived, in the same order. Only filled for live data.
    private val arrivals = mutableListOf<Instant>()

    // NEW: the second byte of the start command, which says what is being measured live.
    private var liveKind: Byte? = null

    var start: Instant? = null
    var end: Instant? = null

    // NEW: RingClient collects and checks a history transfer, and only calls this if all of it
    // arrived. So this class never sees a partial transfer, and only has to decode it.
    /** Takes a complete, checked history transfer. [request] is the command that asked for it. */
    fun load(request: Int, data: ByteArray) {
        healthType = request
        blocks = mutableListOf(data)
        complete = true
    }

    // CHANGED: two parameters were added. The ring answers start and stop with the same bytes, so
    // "sent" is needed to tell them apart. receivedAt has a default value, so callers can leave it
    // out.
    /**
     * Takes one live packet.
     * @param sent the payload of the command this packet answers, or null if it answers none
     */
    fun ingest(
        group: Int,
        subtype: Int,
        payload: ByteArray,
        sent: ByteArray? = null,
        receivedAt: Instant = Instant.now()
    ) {
        // CHANGED: only live data comes in packet by packet now. History arrives through load().
        if (group == HR_LIVE_CMD_GROUP && subtype == HR_LIVE_CMD_TYPE) {
            // CHANGED: was "the first answer starts, the next one stops". The ring can now end a
            // session first, and the answer to a later stop would then have started a new one.
            if (sent == null) return
            if (sent[0] == HR_LIVE_STOP_PAYLOAD[0]) {
                finishLive(receivedAt)
            } else if (healthType == null) {
                // A second start during a session is ignored, so the readings so far are kept
                start = receivedAt
                healthType = RingClient.cmd(group, subtype)
                liveKind = sent[1]
                blocks = mutableListOf()
                arrivals.clear()
                complete = false
            }
            return
        }

        if (healthType == null) {
            return
        }

        // NEW: the ring ended the measurement by itself. A result for another kind of measurement
        // is ignored.
        if (group == LIVE_RESULT_GROUP && subtype == LIVE_RESULT_TYPE) {
            if (payload.firstOrNull() == liveKind) finishLive(receivedAt)
            return
        }

        blocks.add(payload)
        // NEW: the arrival time is kept, because the ring does not send a time with live readings.
        arrivals.add(receivedAt)
    }

    // NEW: shared by the stop answer and the ring's own result. Does nothing without a session.
    private fun finishLive(at: Instant) {
        if (healthType == null) return
        end = at
        complete = true
    }

    // NEW: an extension function. It adds toHex() to ByteArray, so you can write raw.toHex().
    private fun ByteArray.toHex() = joinToString("") { "%02X".format(it) }

    fun parse(): Any {
        val type = healthType ?: throw IllegalStateException("No health session active")

        // Concatenate payload blocks
        val totalLen = blocks.sumOf { it.size }
        val raw = ByteArray(totalLen)

        var offset = 0
        for (b in blocks) {
            System.arraycopy(b, 0, raw, offset, b.size)
            offset += b.size
        }

        return unpackHealthData(raw, type, start, end)
    }

    fun unpackHealthData(raw: ByteArray, healthType: Int, start: Instant?, end: Instant?): Any {
        return when (healthType) {
            RingClient.cmd(HEALTH_GROUP, SLEEP_HEALTH_TYPE) -> unpackSleepData(raw, healthType)
            RingClient.cmd(HEALTH_GROUP, ALL_HEALTH_TYPE) -> unpackHealthHistoryAll(raw, healthType)
            // CHANGED: raw and healthType are no longer passed. raw joins all packets into one, which
            // loses track of which reading arrived when.
            RingClient.cmd(HR_LIVE_CMD_GROUP, HR_LIVE_CMD_TYPE) -> unpackLiveHRData(start, end)

            else -> throw NotImplementedError(
                "Health type $healthType not implemented yet"
            )
        }
    }

    // CHANGED: raw and healthType were removed (see above), and so was @Suppress("unused"), since
    // every parameter is used now.
    private fun unpackLiveHRData(start: Instant?, end: Instant?): LiveHRSession {

        requireNotNull(start)
        requireNotNull(end)
        require(end.isAfter(start)) {
            "Live HR end must be after start (start=$start, end=$end)"
        }

        // CHANGED: was only the list of values. zip pairs each packet with its arrival time, and
        // flatMap joins the readings from all packets into one list.
        val readings = blocks.zip(arrivals).flatMap { (block, time) ->
            block.map { LiveReading(time, it.toInt() and 0xFF) }
        }
        return LiveHRSession(start, end, readings)
    }


    @Suppress("unused", "UnusedVariable")
    fun unpackHealthHistoryAll(
        raw: ByteArray, healthType: Int
    ): HealthHistoryResult {

        val records = mutableListOf<HealthHistoryRecord>()

        val recordLength = 20
        var i = 0

        val dateFormat = SimpleDateFormat("yyyyMMdd HHmmss", Locale.US)

        while (i + recordLength <= raw.size) {

            // ---- timestamp ----
            val tsSec =
                (raw[i].toInt() and 0xFF) or ((raw[i + 1].toInt() and 0xFF) shl 8) or ((raw[i + 2].toInt() and 0xFF) shl 16) or ((raw[i + 3].toInt() and 0xFF) shl 24)

            // CHANGED: was rawOffset, which ignores daylight saving.
            val startTime = BleTime.decodeToEpochMillis(tsSec)

            val startDateTime = dateFormat.format(Date(startTime))

            // ---- fields (EXACT mapping) ----
            val stepValue = (raw[i + 4].toInt() and 0xFF) or ((raw[i + 5].toInt() and 0xFF) shl 8)

            val heartValue = raw[i + 6].toInt() and 0xFF
            val sbpValue = raw[i + 7].toInt() and 0xFF   // unused
            val dbpValue = raw[i + 8].toInt() and 0xFF   // unused
            val ooValue = raw[i + 9].toInt() and 0xFF
            val respiratoryRate = raw[i + 10].toInt() and 0xFF
            val hrvValue = raw[i + 11].toInt() and 0xFF
            val cvrrValue = raw[i + 12].toInt() and 0xFF
            val tempInt = raw[i + 13].toInt() and 0xFF
            val tempFloat = raw[i + 14].toInt() and 0xFF
            val bodyFatInt = raw[i + 15].toInt() and 0xFF // unused
            val bodyFatFloat = raw[i + 16].toInt() and 0xFF // unused
            val bloodSugar = raw[i + 17].toInt() and 0xFF // unused

            records.add(
                HealthHistoryRecord(
                    startTime = startTime,
                    startDateTime = startDateTime,
                    stepValue = stepValue,
                    heartValue = heartValue,
                    ooValue = ooValue,
                    respiratoryRateValue = respiratoryRate,
                    hrvValue = hrvValue,
                    cvrrValue = cvrrValue,
                    tempIntValue = tempInt,
                    tempFloatValue = tempFloat,
                    rawHex = raw.copyOfRange(i, i + recordLength).toHex(),
                )
            )

            i += recordLength
        }

        return HealthHistoryResult(
            dataType = healthType, data = records
        )
    }

    fun unpackSleepData(raw: ByteArray, healthType: Int): SleepResult {

        val sessions = mutableListOf<SleepSession>()

        val dateFormat = SimpleDateFormat("yyyyMMdd HHmmss", Locale.US)

        var i = 0
        val length = raw.size

        while (i + 20 <= length) {

            val sessionStart = i

            // ---- session header ----
            val sessionLen = (raw[i + 2].toInt() and 0xFF) or ((raw[i + 3].toInt() and 0xFF) shl 8)

            val startSec =
                (raw[i + 4].toInt() and 0xFF) or ((raw[i + 5].toInt() and 0xFF) shl 8) or ((raw[i + 6].toInt() and 0xFF) shl 16) or ((raw[i + 7].toInt() and 0xFF) shl 24)

            val endSec =
                (raw[i + 8].toInt() and 0xFF) or ((raw[i + 9].toInt() and 0xFF) shl 8) or ((raw[i + 10].toInt() and 0xFF) shl 16) or ((raw[i + 11].toInt() and 0xFF) shl 24)

            // CHANGED: was rawOffset, which ignores daylight saving. Same for the end and stage
            // times below.
            val startTime = BleTime.decodeToEpochMillis(startSec)

            val endTime = BleTime.decodeToEpochMillis(endSec)

            val startDateTime = dateFormat.format(Date(startTime))
            val endDateTime = dateFormat.format(Date(endTime))

            val deepSleepCount =
                (raw[i + 12].toInt() and 0xFF) or ((raw[i + 13].toInt() and 0xFF) shl 8)

            // ---- dual interpretation block (EXACT Java behavior) ----
            val remTotal: Int
            val deepTotal: Int
            val lightTotal: Int
            val lightCount: Int

            if (deepSleepCount == 0xFFFF) {
                remTotal = (raw[i + 14].toInt() and 0xFF) or ((raw[i + 15].toInt() and 0xFF) shl 8)

                deepTotal = (raw[i + 16].toInt() and 0xFF) or ((raw[i + 17].toInt() and 0xFF) shl 8)

                lightTotal =
                    (raw[i + 18].toInt() and 0xFF) or ((raw[i + 19].toInt() and 0xFF) shl 8)

                lightCount = 0
            } else {
                lightCount =
                    (raw[i + 14].toInt() and 0xFF) or ((raw[i + 15].toInt() and 0xFF) shl 8)

                remTotal = 0

                deepTotal =
                    ((raw[i + 16].toInt() and 0xFF) or ((raw[i + 17].toInt() and 0xFF) shl 8)) * 60

                lightTotal =
                    ((raw[i + 18].toInt() and 0xFF) or ((raw[i + 19].toInt() and 0xFF) shl 8)) * 60
            }

            // ---- parse sleep segments ----
            val sleepSegments = mutableListOf<SleepSegment>()
            val seen = HashSet<Long>()
            var wakeCount = 0
            var wakeDuration = 0

            var segPtr = sessionStart + 20
            // CHANGED: limited to the data received, so a bad length can't read past the end and
            // crash.
            val sessionEnd = minOf(sessionStart + sessionLen, length)

            while (segPtr + 8 <= sessionEnd) {

                val sleepType = raw[segPtr].toInt() and 0xFF

                val segSec =
                    (raw[segPtr + 1].toInt() and 0xFF) or ((raw[segPtr + 2].toInt() and 0xFF) shl 8) or ((raw[segPtr + 3].toInt() and 0xFF) shl 16) or ((raw[segPtr + 4].toInt() and 0xFF) shl 24)

                val segTime = BleTime.decodeToEpochMillis(segSec)

                val dur =
                    (raw[segPtr + 5].toInt() and 0xFF) or ((raw[segPtr + 6].toInt() and 0xFF) shl 8) or ((raw[segPtr + 7].toInt() and 0xFF) shl 16)

                if (sleepType == 244) { // wake
                    wakeCount++
                    wakeDuration += dur
                }

                if (!seen.contains(segTime)) {
                    sleepSegments.add(
                        SleepSegment(
                            sleepType = sleepType,
                            sleepStartTime = segTime,
                            sleepStartDateTime = dateFormat.format(Date(segTime)),
                            sleepLen = dur
                        )
                    )
                    seen.add(segTime)
                }

                segPtr += 8
            }

            sessions.add(
                SleepSession(
                    startTime = startTime,
                    startDateTime = startDateTime,
                    endTime = endTime,
                    endDateTime = endDateTime,
                    deepSleepCount = deepSleepCount,
                    lightSleepCount = lightCount,
                    deepSleepTotal = deepTotal,
                    lightSleepTotal = lightTotal,
                    rapidEyeMovementTotal = remTotal,
                    sleepData = sleepSegments,
                    wakeCount = wakeCount,
                    wakeDuration = wakeDuration,
                    rawHex = raw.copyOfRange(sessionStart, segPtr).toHex()
                )
            )

            i = segPtr // ⚠️ EXACT Java/Python behavior
        }

        return SleepResult(
            dataType = healthType, data = sessions
        )
    }

    // NEW: an interface is a promise that a class has certain things. It lets RingClient ask when any
    // kind of record ended, without knowing which kind it is.
    /** What every kind of decoded history has in common. */
    interface DecodedHistory {
        /**
         * When the newest record ended, such as when you woke up, or null if there are no records.
         * This is about the person, not the transfer, which is already complete by now.
         */
        val newestRecordEnd: Long?
    }

    // NEW: one live value and when it arrived.
    data class LiveReading(val time: Instant, val value: Int)

    // CHANGED: heartValues was List<Int>, which had no times.
    data class LiveHRSession(
        val startTime: Instant, val endTime: Instant, val heartValues: List<LiveReading>
    )

    data class HealthHistoryRecord(
        val startTime: Long,
        val startDateTime: String,
        val stepValue: Int,
        val heartValue: Int,
        val ooValue: Int,
        val respiratoryRateValue: Int,
        val hrvValue: Int,
        val cvrrValue: Int,
        val tempIntValue: Int,
        val tempFloatValue: Int,
        // NEW: the original bytes, written to the skipped log so a bad record can be decoded later.
        val rawHex: String,
    )

    data class HealthHistoryResult(
        val code: Int = 0, val dataType: Int, val data: List<HealthHistoryRecord>
    ) : DecodedHistory {
        // NEW: "override" fulfils the interface. maxOfOrNull gives null for an empty list instead
        // of crashing.
        override val newestRecordEnd get() = data.maxOfOrNull { it.startTime }
    }

    data class SleepSegment(
        val sleepType: Int,
        val sleepStartTime: Long,
        val sleepStartDateTime: String,
        val sleepLen: Int
    )

    data class SleepSession(
        val startTime: Long,
        val startDateTime: String,
        val endTime: Long,
        val endDateTime: String,
        val deepSleepCount: Int,
        val lightSleepCount: Int,
        val deepSleepTotal: Int,
        val lightSleepTotal: Int,
        val rapidEyeMovementTotal: Int,
        val sleepData: List<SleepSegment>,
        val wakeCount: Int,
        val wakeDuration: Int,
        // NEW: the original bytes, for the skipped log.
        val rawHex: String
    )

    data class SleepResult(
        val code: Int = 0, val dataType: Int, val data: List<SleepSession>
    ) : DecodedHistory {
        // NEW: same as for health, but sleep has a real end time.
        override val newestRecordEnd get() = data.maxOfOrNull { it.endTime }
    }


}
