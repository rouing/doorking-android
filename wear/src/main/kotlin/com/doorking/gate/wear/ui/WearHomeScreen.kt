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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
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
import com.doorking.gate.wear.WearRelayItem
import com.doorking.gate.wear.mapWearRelayStateLabel
import kotlinx.coroutines.flow.StateFlow

@Composable
fun WearHomeScreen(
    state: WearUiState,
    cooldownStateFlow: StateFlow<WearCooldownState>,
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

    val keyedRelays = remember(state.snapshot.relays) {
        val counts = HashMap<String, Int>(state.snapshot.relays.size)
        state.snapshot.relays.map { item ->
            val base = "${item.gatePhone}:${item.relay}"
            val occurrence = counts[base] ?: 0
            counts[base] = occurrence + 1
            "$base#$occurrence" to item
        }
    }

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
                item(key = "unlinked_header", contentType = "header") {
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
                item(key = "unlinked_info", contentType = "info_card") {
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
                item(key = "sync_btn", contentType = "action_button") {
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

                item(key = "gate_header", contentType = "header") {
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
                            WearGateStatusSubtitle(
                                loading = state.loading,
                                error = state.error,
                                fallbackStatus = snap.statusText,
                                cooldownStateFlow = cooldownStateFlow,
                            )
                        }
                    }
                }

                if (keyedRelays.isEmpty() && !state.loading) {
                    item(key = "no_relays", contentType = "info_card") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .transformedHeight(this, transformationSpec)
                                .minimumVerticalContentPadding(CardDefaults.minimumVerticalListContentPadding),
                            transformation = SurfaceTransformation(transformationSpec),
                        ) {
                            Text(
                                text = snap.relaysUnavailableReason.ifBlank { "No openable gate relays available." },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    items(
                        items = keyedRelays,
                        key = { (itemKey, _) -> itemKey },
                        contentType = { "relay_button" },
                    ) { (_, relayItem) ->
                        WearRelayBuzzButton(
                            relayItem = relayItem,
                            isBusy = snap.isBusy,
                            requirePasskeyForBuzz = snap.requirePasskeyForBuzz,
                            fallbackStatusText = snap.statusText,
                            buzzingRelay = state.buzzingRelay,
                            cooldownStateFlow = cooldownStateFlow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .transformedHeight(this, transformationSpec)
                                .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding),
                            transformation = SurfaceTransformation(transformationSpec),
                            onBuzzRelay = onBuzzRelay,
                        )
                    }
                }

                if (snap.entryCode.isNotBlank()) {
                    item(key = "nav_entry_code", contentType = "nav_button") {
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

                item(key = "nav_activity", contentType = "nav_button") {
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

@Composable
private fun WearGateStatusSubtitle(
    loading: Boolean,
    error: String?,
    fallbackStatus: String,
    cooldownStateFlow: StateFlow<WearCooldownState>,
) {
    val cooldownState by cooldownStateFlow.collectAsStateWithLifecycle()
    val statusLabel = when {
        loading -> "Updating…"
        error != null -> error
        cooldownState.statusText.isNotBlank() -> cooldownState.statusText
        fallbackStatus.isNotBlank() -> fallbackStatus
        else -> "Ready"
    }
    Text(
        text = statusLabel,
        style = MaterialTheme.typography.labelSmall,
        color = if (error != null) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.primary
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun WearRelayBuzzButton(
    relayItem: WearRelayItem,
    isBusy: Boolean,
    requirePasskeyForBuzz: Boolean,
    fallbackStatusText: String,
    buzzingRelay: Int?,
    cooldownStateFlow: StateFlow<WearCooldownState>,
    modifier: Modifier,
    transformation: SurfaceTransformation,
    onBuzzRelay: (WearRelayItem) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val cooldownState by cooldownStateFlow.collectAsStateWithLifecycle()
    val isBuzzing = buzzingRelay == relayItem.relay
    val canBuzzNow = !isBusy && !requirePasskeyForBuzz && cooldownState.cooldownSeconds <= 0
    val mappedState = mapWearRelayStateLabel(relayItem.stateLabel)
    val secondary = when {
        isBuzzing -> "Opening…"
        requirePasskeyForBuzz -> "Confirm on phone"
        isBusy -> fallbackStatusText
        cooldownState.cooldownSeconds > 0 -> "Wait ${cooldownState.cooldownSeconds}s"
        mappedState.isNotBlank() -> mappedState
        else -> "Tap to open"
    }
    Button(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onBuzzRelay(relayItem)
        },
        enabled = canBuzzNow && buzzingRelay == null,
        modifier = modifier,
        transformation = transformation,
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
