package com.trasbd.ringbridge.healthconnect

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Device.Companion.TYPE_RING
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Percentage
import com.trasbd.lib.ILogger
import com.trasbd.lib.LogFile
// CHANGED: moved from this package to the shared library, so now it needs an import.
import com.trasbd.lib.healthconnect.HealthConnectWriteException
import com.trasbd.ringbridge.protocol.HealthSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDateTime

class HealthConnectWriter(
    private val client: HealthConnectClient,
    private val logger: ILogger,
    // NEW: where values that can't be saved are kept for review.
    private val skippedLog: LogFile
) {
    // NEW: a companion object holds constants that belong to the class instead of to each copy of
    // it.
    private companion object {
        // NEW: Google says to write at most 1000 records at a time.
        // https://developer.android.com/health-and-fitness/health-connect/write-data
        // This is lower because a refused batch is retried one record at a time, and Android also
        // limits how often an app can write (1000 times per 15 minutes by default).
        const val INSERT_BATCH_SIZE = 500
    }

    /**
     * True when every record is either in Health Connect or in the skipped log, so the ring's copy
     * can be deleted. False when there was nothing to save. Throws when saving failed.
     */
    suspend fun write(data: Any): Boolean {
        return when (data) {
            is HealthSession.SleepResult -> writeSleep(data)
            is HealthSession.HealthHistoryResult -> writeHealth(data)
            is HealthSession.LiveHRSession -> writeLiveHR(data)
            else -> {

                logger.e("RingBridge", "No HealthConnect writer for ${data::class.simpleName}")
                throw HealthConnectWriteException("Insert failed")
            }
        }
    }

    // CHANGED: records used to have no ID, so if saving worked but the delete didn't, the next sync
    // saved them again.
    // The same reading always gets the same ID, so saving it twice does not create a duplicate.
    // A higher version replaces the saved record.
    private fun metadata(kind: String, startMillis: Long, version: Long = 0) =
        Metadata.autoRecorded(Device(TYPE_RING), "ringbridge-$kind-$startMillis", version)

    // CHANGED: here and below, metadata(...) replaces "val meta", because each record needs its own
    // ID.
    private suspend fun writeLiveHR(data: HealthSession.LiveHRSession): Boolean {
        val record = data.toHeartRateRecord(metadata("live-hr", data.startTime.toEpochMilli()))
        return postToHealthConnect(listOf(record))
    }

    private suspend fun writeHealth(data: HealthSession.HealthHistoryResult): Boolean {
        val records = mutableListOf<Record>()
        val skipped = mutableListOf<String>()
        val now = Instant.now()

        data.data.forEach { session ->
            val start = Instant.ofEpochMilli(session.startTime)
            val end = Instant.ofEpochMilli(session.startTime + 1)
            // NEW: why values in this record were skipped. Empty means it was all fine.
            val problems = mutableListOf<String>()

            // CHANGED: each value is tried on its own. Building a record with a bad value throws an
            // error, which used to stop the whole save, so one bad record blocked every later sync.
            // Health Connect decides what is valid, so its limits don't have to be copied here.
            fun add(name: String, value: Int, record: () -> Record) {
                // The ring sends 0 for "not measured", but Health Connect accepts 0 for some types
                if (value == 0) {
                    problems.add("$name not measured")
                    return
                }
                try {
                    records.add(record())
                } catch (e: IllegalArgumentException) {
                    problems.add("$name $value refused: ${e.message}")
                }
            }

            if (end < now) {
                // CHANGED: the { } block builds the record, but it only runs when add() calls
                // record(). That puts it inside the try, so add() can catch the error.
                // CHANGED: blood oxygen (SpO2) is saved again after being commented out for a short time.
                // The ring firmware contains an SpO2 calculation that uses the optical sensor, see
                // firmware_analysis.md. One question is still open: in the stored 10-minute readings, the
                // same heart rate always comes with the same SpO2. Only readings with a heart rate of 0
                // do not follow that pattern.
                add("blood oxygen", session.ooValue) {
                    OxygenSaturationRecord(
                        start, null, Percentage(session.ooValue.toDouble()), metadata("spo2", session.startTime)
                    )
                }
                add("heart rate", session.heartValue) {
                    val samples = listOf(HeartRateRecord.Sample(start, session.heartValue.toLong()))
                    HeartRateRecord(start, null, end, null, samples, metadata("hr", session.startTime))
                }
                // CHANGED: HRV (heart rate variability) was saved here and is now commented out. In 215
                // records it always stayed between 37 and 46 with no link to heart rate, so it does not
                // look like a real measurement, although this is not proven. The value is still decoded in
                // HealthSession, so removing the // below is enough to save it again. The
                // HeartRateVariabilityRmssdRecord import is kept for the same reason.
                // add("HRV", session.hrvValue) {
                //     HeartRateVariabilityRmssdRecord(
                //         start, null, session.hrvValue.toDouble(), metadata("hrv", session.startTime)
                //     )
                // }
                // CHANGED: respiratory rate was saved here and is now commented out. In 215 records, every
                // repeated heart rate always came with the same respiratory rate (about a fifth of it), so
                // the ring appears to calculate the value instead of measuring it. The value is still
                // decoded in HealthSession, so removing the // below is enough to save it again. The
                // RespiratoryRateRecord import is kept for the same reason.
                // add("respiratory rate", session.respiratoryRateValue) {
                //     RespiratoryRateRecord(
                //         start, null, session.respiratoryRateValue.toDouble(), metadata("resp", session.startTime)
                //     )
                // }
            // CHANGED: records dated in the future used to be dropped silently, then deleted from
            // the ring.
            } else problems.add("time is in the future")

            if (problems.isNotEmpty()) {
                skipped.add("HEALTH ${session.startDateTime}: ${problems.joinToString()} | raw ${session.rawHex}")
            }
        }

        logSkipped(skipped)
        // CHANGED: also true if everything was skipped. It's all in the log by then, so it can be
        // deleted.
        return postToHealthConnect(records) || skipped.isNotEmpty()
    }

    private suspend fun writeSleep(data: HealthSession.SleepResult): Boolean {
        val sessions = mutableListOf<SleepSessionRecord>()
        val skipped = mutableListOf<String>()

        data.data.forEach { session ->
            val sessionStart = Instant.ofEpochMilli(session.startTime)
            val sessionEnd = Instant.ofEpochMilli(session.endTime)
            val problems = mutableListOf<String>()

            if (sessionStart < sessionEnd) {
                val stages = mutableListOf<SleepSessionRecord.Stage>()
                // CHANGED: sorted, so each stage can be compared with the one before it. "it" and
                // "iit" are now "session" and "segment", only to make them easier to tell apart.
                session.sleepData.sortedBy { it.sleepStartTime }.forEach { segment ->
                    val start = Instant.ofEpochMilli(segment.sleepStartTime)
                    // CHANGED: same result as adding sleepLen * 1000, but it can't overflow an Int
                    // if the ring sends a huge length.
                    val end = start.plusSeconds(segment.sleepLen.toLong())
                    // CHANGED: no "!!". That means "crash if this is null". The null is handled
                    // below instead.
                    val type = HealthSession.SLEEP_TYPES[segment.sleepType]
                    val previousEnd = stages.lastOrNull()?.endTime
                    val name =
                        "stage ${segment.sleepType} at ${segment.sleepStartDateTime} for ${segment.sleepLen}s"

                    // CHANGED: an unknown stage type used to crash here (the !!). Health Connect
                    // also refuses a sleep whose stages overlap or fall outside it, so those stages
                    // are skipped and logged.
                    when {
                        start >= end -> Unit // Empty stage, nothing to save
                        type == null -> problems.add("$name has an unknown type")
                        start < sessionStart || end > sessionEnd -> problems.add("$name is outside the sleep")
                        previousEnd != null && start < previousEnd -> problems.add("$name overlaps the one before")
                        else -> stages.add(SleepSessionRecord.Stage(start, end, type))
                    }
                }
                sessions.add(
                    SleepSessionRecord(
                        sessionStart,
                        null,
                        sessionEnd,
                        null,
                        // If the ring later reports the same sleep as longer, the longer one wins
                        metadata("sleep", session.startTime, version = session.endTime),
                        null,
                        null,
                        stages
                    )
                )
            } else problems.add("sleep ends before it starts")

            if (problems.isNotEmpty()) {
                skipped.add(
                    "SLEEP ${session.startDateTime} to ${session.endDateTime}: " +
                            "${problems.joinToString("; ")} | raw ${session.rawHex}"
                )
            }
        }

        logSkipped(skipped)
        return postToHealthConnect(sessions) || skipped.isNotEmpty()
    }

    /** Written before anything is deleted from the ring. If this throws, the ring keeps its copy. */
    private suspend fun logSkipped(entries: List<String>) {
        if (entries.isEmpty()) return
        // NEW: writes the file on a background thread so the screen doesn't stutter, and waits for
        // it.
        withContext(Dispatchers.IO) {
            val time = LocalDateTime.now().withNano(0)
            entries.forEach { skippedLog.append("$time $it") }
        }
        logger.w("RingBridge", "⚠️ ${entries.size} records had values that were skipped, see Skipped records")
    }

    private suspend fun postToHealthConnect(records: List<Record>): Boolean {
        if (records.isEmpty()) {
            logger.w("RingBridge", "⚠️ No records to insert")
            return false
        }

        try {
            // CHANGED: saved in batches, since the ring may hold many records after a long gap.
            // sumOf adds up how many each batch saved, so refused records aren't counted as posted.
            val posted = records.chunked(INSERT_BATCH_SIZE).sumOf { insertBatch(it) }
            logger.i("RingBridge", "✅ Posted $posted of ${records.size} records")


        } catch (e: Exception) {
            logger.e("RingBridge", "❌ Health Connect insert failed", e)
            throw HealthConnectWriteException("Insert failed", e)
        }

        return true

    }

    // NEW: Health Connect saves all of a batch or none of it. If it refuses one, this finds the bad
    // record.
    /** Returns how many records were saved. Refused ones go to the skipped log. */
    private suspend fun insertBatch(batch: List<Record>): Int {
        try {
            client.insertRecords(batch)
            return batch.size
        } catch (e: IllegalArgumentException) {
            // Something in the batch was refused. Save the others and log the refused ones.
            logger.w("RingBridge", "Batch refused, saving one at a time", e)
            var saved = 0
            batch.forEach { record ->
                try {
                    client.insertRecords(listOf(record))
                    saved++
                } catch (e: IllegalArgumentException) {
                    logSkipped(listOf("REFUSED by Health Connect: ${e.message} | $record"))
                }
            }
            return saved
        }
    }

}
