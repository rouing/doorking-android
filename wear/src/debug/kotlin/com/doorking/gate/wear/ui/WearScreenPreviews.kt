package com.doorking.gate.wear.ui

import androidx.compose.runtime.Composable
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import androidx.wear.compose.ui.tooling.preview.WearPreviewFontScales
import com.doorking.gate.wear.WearActivityItem
import com.doorking.gate.wear.WearGateSnapshot
import com.doorking.gate.wear.WearRelayItem
import kotlinx.coroutines.flow.MutableStateFlow

@WearPreviewDevices
@WearPreviewFontScales
@Composable
private fun WearHomeScreenPreview() {
    WearDoorkingTheme {
        AppScaffold {
            WearHomeScreen(
                state = WearUiState(
                    loading = false,
                    linked = true,
                    snapshot = WearGateSnapshot(
                        linked = true,
                        gatePhone = "2145550100",
                        gateName = "Main Entrance",
                        statusText = "Ready",
                        entryCode = "4829",
                        relays = listOf(
                            WearRelayItem("2145550100", 0, "Vehicle Gate", "101"),
                            WearRelayItem("2145550100", 1, "Pedestrian Door", "101"),
                        ),
                    ),
                ),
                cooldownStateFlow = MutableStateFlow(WearCooldownState(statusText = "Ready")),
                onRequestSync = {},
                onBuzzRelay = {},
                onRefresh = {},
                onOpenEntryCode = {},
                onOpenActivity = {},
                onDismissConfirmation = {},
            )
        }
    }
}

@WearPreviewDevices
@Composable
private fun WearActivityScreenPreview() {
    WearDoorkingTheme {
        AppScaffold {
            WearActivityScreen(
                activity = listOf(
                    WearActivityItem("Entry Code", "Admit", "11/30", "08:42", "1"),
                    WearActivityItem("Portal Buzz", "Admit", "11/29", "19:15", "0"),
                ),
                onBack = {},
            )
        }
    }
}

@WearPreviewDevices
@Composable
private fun WearEntryCodeScreenPreview() {
    WearDoorkingTheme {
        AppScaffold {
            WearEntryCodeScreen(
                entryCode = "4829",
                unitLabel = "Unit #101 · Resident",
                onBack = {},
            )
        }
    }
}
