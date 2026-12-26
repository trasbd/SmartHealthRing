package com.trasbd.ringbridge.ui.model

import com.trasbd.ringbridge.sync.SyncSettings

data class SyncUiModel(
    val intervalMinutes: Int,
    val lastSync: SyncSettings.LastSync,
    val isSyncing: Boolean,
    val isBatteryUnrestricted: Boolean,
    val onIntervalChange: (Int) -> Unit,
    val onSyncNow: () -> Unit,
    val onOpenBatterySettings: () -> Unit,
    val onOpenSyncLog: () -> Unit,
    val onOpenSkippedLog: () -> Unit
)
