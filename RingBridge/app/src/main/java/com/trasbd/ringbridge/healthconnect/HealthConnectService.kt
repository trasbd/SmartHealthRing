package com.trasbd.ringbridge.healthconnect

// CHANGED: moved from this package to the shared library, so now it needs an import.
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Device.Companion.TYPE_RING
import androidx.health.connect.client.units.Percentage
import com.trasbd.lib.healthconnect.HealthConnectServiceBase
import com.trasbd.lib.healthconnect.HealthConnectWriteException
import com.trasbd.lib.log.ILogger
import com.trasbd.lib.log.fileLogger.LogFile
import com.trasbd.ringbridge.BuildConfig
import com.trasbd.ringbridge.protocol.HealthSession
import com.trasbd.ringbridge.sync.SyncSettings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class HealthConnectService(
    client: HealthConnectClient,
    logger: ILogger,
    // NEW: where values that can't be saved are kept for review.
    skippedLog: LogFile,
    // NEW: persists the last processed health record timestamp and raw cumulative stepValue across syncs.
    private val syncSettings: SyncSettings
) : HealthConnectServiceBase(client, "ringbridge", skippedLog, logger) {

    override val packageName: String = BuildConfig.APPLICATION_ID
    private val ring: Device = Device(TYPE_RING, model = "R99")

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

    // CHANGED: here and below, metadata(...) replaces "val meta", because each record needs its own
    // ID.
    private suspend fun writeLiveHR(data: HealthSession.LiveHRSession): Boolean {
        val record =
            data.toHeartRateRecord(metadata(ring, "live-hr", data.startTime.toEpochMilli()))
        return saveEach { listOf(record) }
    }

    private suspend fun writeHealth(data: HealthSession.HealthHistoryResult): Boolean {
        val records = mutableListOf<Record>()
        val skipped = mutableListOf<String>()
        val now = Instant.now()
        val cachedStoredSteps = mutableMapOf<LocalDate, List<StepsRecord>>()
        // CHANGED: seed step tracking from persisted SyncSettings state instead of an in-memory-only
        // map so both zero-step gaps and midday ring resets are handled accurately across syncs.
        var lastStepState = syncSettings.getLastStepState()
        var latestCheckpoint: SyncSettings.StepCheckpoint? = null

        // Sort needed for steps logic
        data.data.sortedBy { it.startTime }.forEach { session ->
            val sessionTime = Instant.ofEpochMilli(session.startTime)
            //val end = Instant.ofEpochMilli(session.startTime + 1)
            val sessionOffset = ZoneId.systemDefault().rules.getOffset(sessionTime)
            // NEW: why values in this record were skipped. Empty means it was all fine.
            val problems = mutableListOf<String>()

            // CHANGED: each value is tried on its own. Building a record with a bad value throws an
            // error, which used to stop the whole save, so one bad record blocked every later sync.
            // Health Connect decides what is valid, so its limits don't have to be copied here.
            fun <T : Number> add(name: String, value: T, record: () -> Record) {
                // The ring sends 0 for "not measured", but Health Connect accepts 0 for some types
                if (value.toLong() == 0L) {
                    problems.add("$name not measured")
                    return
                }
                try {
                    records.add(record())
                } catch (e: IllegalArgumentException) {
                    problems.add("$name $value refused: ${e.message}")
                }
            }

            if (sessionTime < now) {
                // CHANGED: the { } block builds the record, but it only runs when add() calls
                // record(). That puts it inside the try, so add() can catch the error.
                // CHANGED: blood oxygen (SpO2) is saved again after being commented out for a short time.
                // The ring firmware contains an SpO2 calculation that uses the optical sensor, see
                // firmware_analysis.md. One question is still open: in the stored 10-minute readings, the
                // same heart rate always comes with the same SpO2. Only readings with a heart rate of 0
                // do not follow that pattern.
                add("blood oxygen", session.ooValue) {
                    OxygenSaturationRecord(
                        sessionTime,
                        sessionOffset,
                        Percentage(session.ooValue.toDouble()),
                        metadata(ring, "spo2", session.startTime)
                    )
                }
                add("heart rate", session.heartValue) {
                    val samples =
                        listOf(HeartRateRecord.Sample(sessionTime, session.heartValue.toLong()))
                    HeartRateRecord(
                        sessionTime,
                        sessionOffset,
                        sessionTime,
                        sessionOffset,
                        samples,
                        metadata(ring, "hr", session.startTime)
                    )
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

                val sessionStepsTotal: Long = session.stepValue.toLong()
                val sessionDate: LocalDate = sessionTime.atZone(sessionOffset).toLocalDate()
                val dayStart: Instant = sessionDate.atStartOfDay(sessionOffset).toInstant()

                // CHANGED: reuse the persisted checkpoint when on the same calendar day so zero-step
                // records advance the interval start time and post-reset readings compare against the
                // previous raw ring value. Fall back to Health Connect when no checkpoint exists for
                // this date (for example on a new day or first run after upgrading).
                val previousSteps: Long
                val stepsStart: Instant
                val stepsStartOffset: ZoneOffset

                val sameDayCheckpoint = lastStepState?.takeIf { it.date.isEqual(sessionDate) }
                if (sameDayCheckpoint != null) {
                    previousSteps = sameDayCheckpoint.stepValue
                    stepsStart = Instant.ofEpochMilli(sameDayCheckpoint.timeMillis)
                    stepsStartOffset = ZoneId.systemDefault().rules.getOffset(stepsStart)
                } else {
                    val storedStepsDay = cachedStoredSteps.getOrPut(sessionDate) {
                        readDayRecords<StepsRecord>(sessionDate)
                    }
                    val todayRecords: List<StepsRecord> = (
                            storedStepsDay + records.filterIsInstance<StepsRecord>()
                            ).filter { record ->
                            val offset = record.endZoneOffset ?: sessionOffset
                            record.endTime.atZone(offset).toLocalDate().isEqual(sessionDate)
                        }
                    previousSteps = todayRecords.sumOf { it.count }
                    val latestRecordToday: StepsRecord? = todayRecords.maxByOrNull { it.endTime }
                    stepsStart = latestRecordToday?.endTime ?: dayStart
                    stepsStartOffset = latestRecordToday?.endZoneOffset ?: sessionOffset
                }

                // Calculate the net new steps (guarding against ring counter resets)
                val netSteps: Long = if (sessionStepsTotal >= previousSteps) {
                    sessionStepsTotal - previousSteps
                } else {
                    sessionStepsTotal // Ring reset midday, treat current reading as new steps
                }

                // Add the delta record if valid
                if (netSteps > 0L && stepsStart.isBefore(sessionTime)) {
                    add("Steps", netSteps) {
                        StepsRecord(
                            startTime = stepsStart,
                            startZoneOffset = stepsStartOffset,
                            endTime = sessionTime,
                            endZoneOffset = sessionOffset,
                            count = netSteps,
                            metadata = metadata(ring, "steps", sessionTime)
                        )
                    }
                }

                // NEW: advance the checkpoint for every processed record, including 0-step records,
                // so the next interval starts at this record instead of spanning a gap.
                val nextCheckpoint = SyncSettings.StepCheckpoint(
                    date = sessionDate,
                    timeMillis = session.startTime,
                    stepValue = sessionStepsTotal
                )
                if (lastStepState == null || session.startTime >= lastStepState.timeMillis) {
                    lastStepState = nextCheckpoint
                    latestCheckpoint = nextCheckpoint
                }

                // CHANGED: records dated in the future used to be dropped silently, then deleted from
                // the ring.
            } else problems.add("time is in the future")

            if (problems.isNotEmpty()) {
                skipped.add("HEALTH ${session.startDateTime}: ${problems.joinToString()} | raw ${session.rawHex}")
            }
        }

        logSkipped(skipped)
        // CHANGED: also true if everything was skipped. It's all in the log by then, so it can be
        // deleted. Persist the step checkpoint only after saving succeeds so a failed insert does
        // not advance past unsaved records.
        val saved = saveEach { records } || skipped.isNotEmpty()
        if (saved && latestCheckpoint != null) {
            syncSettings.recordLastStepState(latestCheckpoint)
        }
        return saved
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
                        metadata(ring, "sleep", session.startTime, version = session.endTime),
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
        return saveEach { sessions } || skipped.isNotEmpty()
    }

}
