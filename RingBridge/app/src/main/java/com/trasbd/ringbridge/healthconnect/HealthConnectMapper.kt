package com.trasbd.ringbridge.healthconnect

import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.metadata.Metadata
import com.trasbd.ringbridge.protocol.HealthSession
import java.time.ZoneId

fun HealthSession.LiveHRSession.toHeartRateRecord(
    metadata: Metadata
): HeartRateRecord {

    require(heartValues.isNotEmpty()) {
        "LiveHRSession contains no heart rate samples"
    }

    val zoneId = ZoneId.systemDefault()
    val startOffset = zoneId.rules.getOffset(startTime)
    val endOffset = zoneId.rules.getOffset(endTime)

    // CHANGED: was mapIndexedNotNull, which spread the values evenly between start and end. Each
    // reading now has its own time, so the index and the interval calculation are gone. The NotNull
    // version leaves out any sample where the block gives null.
    val samples = heartValues.mapNotNull { reading ->
        // NEW: Health Connect throws an error for a heart rate it doesn't accept. Catching it for
        // each sample means one bad sample is left out, instead of losing the whole session.
        try {
            HeartRateRecord.Sample(
                beatsPerMinute = reading.value.toLong(),
                time = reading.time
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // NEW: every sample may have been left out above.
    require(samples.isNotEmpty()) {
        "LiveHRSession contains no usable heart rate samples"
    }

    return HeartRateRecord(
        startTime = startTime,
        startZoneOffset = startOffset,
        endTime = endTime,
        endZoneOffset = endOffset,
        samples = samples,
        metadata = metadata
    )
}
