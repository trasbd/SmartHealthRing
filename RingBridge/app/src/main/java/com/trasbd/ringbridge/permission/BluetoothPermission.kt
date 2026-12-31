package com.trasbd.ringbridge.permission

import android.Manifest
import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import com.trasbd.lib.permission.BluetoothPermissionModel
import com.trasbd.lib.log.ILogger

// CHANGED: takes ILogger instead of UiLogger, so these lines reach the log file too.
class BluetoothPermission(
    context: Context, permissionLauncher: ActivityResultLauncher<Array<String>>, logger: ILogger
) : BluetoothPermissionModel(
    context, arrayOf(
        Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN
    ), permissionLauncher, logger
)
