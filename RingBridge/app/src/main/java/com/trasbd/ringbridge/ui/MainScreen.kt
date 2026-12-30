package com.trasbd.ringbridge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
// CHANGED: these two moved from ringbridge.ui to the shared library.
// CHANGED: switched from PermissionCard to PermissionCards so granted and UNKNOWN permission cards are hidden.
import com.trasbd.lib.ui.card.PermissionCards
import com.trasbd.lib.ui.model.PermissionUiModel
import com.trasbd.lib.log.uiLogger.LogConsole
import com.trasbd.lib.log.uiLogger.UiLogger
import com.trasbd.ringbridge.ui.card.RingStatusCard
import com.trasbd.ringbridge.ui.card.SyncCard
import com.trasbd.ringbridge.ui.model.RingUiModel
import com.trasbd.ringbridge.ui.model.SyncUiModel

@Composable
fun MainScreen(

    blePermission: PermissionUiModel,
    healthConnectPermission: PermissionUiModel,
    ringUiModel: RingUiModel,
    syncUiModel: SyncUiModel,

    logger: UiLogger
) {
    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Ring Bridge", style = MaterialTheme.typography.headlineMedium)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // CHANGED: replaced the manual Row of PermissionCard calls with PermissionCards
                    // so cards are hidden once granted (and while UNKNOWN before onResume calls update()).
                    PermissionCards(
                        "Bluetooth Permission" to blePermission,
                        "HealthConnect Permissions" to healthConnectPermission
                    )
                    Row {
                        RingStatusCard(
                            ringUiModel,
                            blePermission.permissionState
                        )
                    }
                    // NEW: last sync, interval, Sync Now and the logs.
                    SyncCard(syncUiModel)
                }

            }

            Card {
                LogConsole(
                    logs = logger.lines, modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                )
            }
        }
    }

}