package com.trasbd.ringbridge.permission

import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import com.trasbd.lib.permission.HealthConnectPermissionModel
import com.trasbd.lib.log.ILogger

class HealthConnectPermission(
    context: Context,
    client: HealthConnectClient,
    permissionLauncher: ActivityResultLauncher<Set<String>>,
    // CHANGED: was UiLogger. Any logger works now, so these lines reach the log file too.
    logger: ILogger
) : HealthConnectPermissionModel(
    context, setOf(
        // Steps
        HealthPermission.getReadPermission<StepsRecord>(),
        HealthPermission.getWritePermission< StepsRecord>(),

        // Heart rate
//        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class),

        // Sleep
//        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getWritePermission(SleepSessionRecord::class),

        // Blood oxygen / SpO₂
//        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getWritePermission(OxygenSaturationRecord::class),

//        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getWritePermission(HeartRateVariabilityRmssdRecord::class),

//        HealthPermission.getReadPermission(RespiratoryRateRecord::class),
        HealthPermission.getWritePermission(RespiratoryRateRecord::class),

        ), permissionLauncher, client, logger
)