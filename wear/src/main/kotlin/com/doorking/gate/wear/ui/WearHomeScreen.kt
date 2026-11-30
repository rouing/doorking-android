package com.doorking.gate.wear.ui

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FailureConfirmationDialog
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListHeaderDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.ScrollIndicator
import androidx.wear.compose.material3.SuccessConfirmationDialog
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.confirmationDialogCurvedText
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import androidx.wear.compose.ui.tooling.preview.WearPreviewFontScales
import com.doorking.gate.wear.WearGateSnapshot
import com.doorking.gate.wear.WearRelayItem

@Composable
fun WearHomeScreen(
    state: WearUiState,
    onRequestSync: () -> Unit,
    onBuzzRelay: (WearRelayItem) -> Unit,
    onRefresh: () -> Unit,
    onOpenEntryCode: () -> Unit,
    onOpenActivity: () -> Unit,
    onDismissConfirmation: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val haptic = LocalHapticFeedback.current

    val confirmation = state.confirmation
    val curvedTextStyle = ConfirmationDialogDefaults.curvedTextStyle
    SuccessConfirmationDialog(
        visible = confirmation != null && confirmation.success,
        onDismissRequest = onDismissConfirmation,
        curvedText = {
            confirmationDialogCurvedText(
                confirmation?.message.orEmpty().take(28),
                curvedTextStyle,
            )
        },
    )
    FailureConfirmationDialog(
        visible = confirmation != null && !confirmation.success,
        onDismissRequest = onDismissConfirmation,
        curvedText = {
            confirmationDialogCurvedText(
                confirmation?.message.orEmpty().take(28),
                curvedTextStyle,
            )
        },
    )

    ScreenScaffold(
        scrollState = listState,
        scrollIndicator = {
            if (!LocalScrollCaptureInProgress.current) {
                ScrollIndicator(
                    state = listState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        },
        edgeButton = {
            if (state.linked) {
                EdgeButton(
                    onClick = onRefresh,
                    modifier = Modifier.scrollable(
                        listState,
                        orientation = Orientation.Vertical,
                        reverseDirection = true,
                        overscrollEffect = rememberOverscrollEffect(),
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh",
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                }
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!state.linked) {
                item(key = "unlinked_header") {
                    ListHeader(
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(
                                ListHeaderDefaults.minimumTopListContentPadding,
                                ListHeaderDefaults.minimumBottomListContentPadding,
                            ),
                        transformation = SurfaceTransformation(transformationSpec),
                    ) {
                        Text(
                            text = "DoorKing Gate",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                item(key = "unlinked_info") {
                    Card(
                        onClick = onRequestSync,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(CardDefaults.minimumVerticalListContentPadding),
                        transformation = SurfaceTransformation(transformationSpec),
                    ) {
                        Text(
                            text = state.syncStatus ?: "Open DoorKing Gate on your phone to pair",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                item(key = "sync_btn") {
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onRequestSync()
                        },
                        enabled = !state.syncBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                        },
                        label = {
                            Text(
                                text = if (state.syncBusy) "Syncing…" else "Sync from Phone",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            } else {
                val snap = state.snapshot
                val statusLabel = when {
                    state.loading -> "Updating…"
                    state.error != null -> state.error
                    snap.statusText.isNotBlank() -> snap.statusText
                    else -> "Ready"
                }

                item(key = "gate_header") {
                    ListHeader(
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(
                                ListHeaderDefaults.minimumTopListContentPadding,
                                ListHeaderDefaults.minimumBottomListContentPadding,
                            ),
                        transformation = SurfaceTransformation(transformationSpec),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = snap.gateName.ifBlank { "DoorKing Gate" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.error != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                if (snap.relays.isEmpty() && !state.loading) {
                    item(key = "no_relays") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .transformedHeight(this, transformationSpec)
                                .minimumVerticalContentPadding(CardDefaults.minimumVerticalListContentPadding),
                            transformation = SurfaceTransformation(transformationSpec),
                        ) {
                            Text(
                                text = "No openable gate relays available.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    val canBuzzNow = !snap.isBusy && !snap.requirePasskeyForBuzz && snap.cooldownSeconds <= 0
                    items(
                        items = snap.relays,
                        key = { "${it.gatePhone}:${it.relay}" },
                    ) { relayItem ->
                        val isBuzzing = state.buzzingRelay == relayItem.relay
                        val secondary = when {
                            isBuzzing -> "Opening…"
                            snap.requirePasskeyForBuzz -> "Confirm on phone"
                            snap.isBusy -> snap.statusText
                            snap.cooldownSeconds > 0 -> "Wait ${snap.cooldownSeconds}s"
                            relayItem.stateLabel.isNotBlank() -> relayItem.stateLabel
                            else -> "Tap to open"
                        }
                        Button(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onBuzzRelay(relayItem)
                            },
                            enabled = canBuzzNow && state.buzzingRelay == null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .transformedHeight(this, transformationSpec)
                                .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding),
                            transformation = SurfaceTransformation(transformationSpec),
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.LockOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(ButtonDefaults.IconSize),
                                )
                            },
                            label = {
                                Text(
                                    text = relayItem.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            secondaryLabel = {
                                Text(
                                    text = secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }

                if (snap.entryCode.isNotBlank()) {
                    item(key = "nav_entry_code") {
                        FilledTonalButton(
                            onClick = onOpenEntryCode,
                            modifier = Modifier
                                .fillMaxWidth()
                                .transformedHeight(this, transformationSpec)
                                .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding),
                            transformation = SurfaceTransformation(transformationSpec),
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.Pin,
                                    contentDescription = null,
                                    modifier = Modifier.size(ButtonDefaults.IconSize),
                                )
                            },
                            label = {
                                Text(
                                    text = "Entry Code",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }

                item(key = "nav_activity") {
                    FilledTonalButton(
                        onClick = onOpenActivity,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                        },
                        label = {
                            Text(
                                text = "Recent Activity",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
    }
}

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
