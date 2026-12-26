package com.trasbd.ringbridge.ui.card

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trasbd.ringbridge.sync.SyncSettings
import com.trasbd.ringbridge.ui.model.SyncUiModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val timeFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun formatTime(millis: Long) =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(timeFormat)

@Composable
fun SyncCard(sync: SyncUiModel) {
    val last = sync.lastSync

    Card {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Background Sync", style = MaterialTheme.typography.titleMedium)
            Text("Last synced: ${last.successAt?.let { formatTime(it) } ?: "never"}")
            if (last.attemptAt != null) {
                Text(
                    "Last try ${formatTime(last.attemptAt)}: ${last.result}",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Text("Minutes between syncs", style = MaterialTheme.typography.bodyMedium)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SyncSettings.INTERVAL_CHOICES.forEach { minutes ->
                    FilterChip(
                        selected = minutes == sync.intervalMinutes,
                        onClick = { sync.onIntervalChange(minutes) },
                        label = { Text(if (minutes == SyncSettings.OFF) "Off" else "$minutes") }
                    )
                }
            }

            Button(
                onClick = sync.onSyncNow,
                enabled = !sync.isSyncing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (sync.isSyncing) "Syncing..." else "Sync Now")
            }

            if (!sync.isBatteryUnrestricted) {
                OutlinedButton(
                    onClick = sync.onOpenBatterySettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Set battery to Unrestricted")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = sync.onOpenSyncLog, modifier = Modifier.weight(1f)) {
                    Text("Sync Log")
                }
                OutlinedButton(onClick = sync.onOpenSkippedLog, modifier = Modifier.weight(1f)) {
                    Text("Skipped Records")
                }
            }
        }
    }
}
