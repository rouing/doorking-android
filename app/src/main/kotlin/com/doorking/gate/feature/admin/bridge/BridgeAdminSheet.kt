package com.doorking.gate.feature.admin.bridge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.doorking.gate.core.network.BridgeAdminLockRegistry
import com.doorking.gate.core.network.BridgeBoardVariants
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.formatBoardVariant
import com.doorking.gate.core.network.formatKeySource
import com.doorking.gate.core.network.isValidLanTarget
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import com.doorking.gate.core.ui.copySensitiveText
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import kotlinx.coroutines.launch

/**
 * 7-tab Material 3 Remote Bridge Admin sheet backed by [BridgeAdminStateHolder].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BridgeAdminSheet(
    gatePhone: String,
    bridge: BridgeDeviceInfo,
    api: DoorkingApi,
    serverHost: String,
    lockRegistry: BridgeAdminLockRegistry,
    isServerAdmin: Boolean = false,
    initialTab: BridgeAdminTab = BridgeAdminTab.STATUS,
    initialOtaTargetVersion: String? = null,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
    onStatusSynced: (serialReady: Boolean, firmware: String) -> Unit,
    onGateBridgesRefresh: suspend () -> Unit,
    onRevoke: () -> Unit,
    onForget: () -> Unit
) {
    val scope = rememberCoroutineScope()
    // The holder outlives recompositions, so route callbacks through the latest lambdas.
    val currentOnMessage by rememberUpdatedState(onMessage)
    val currentOnStatusSynced by rememberUpdatedState(onStatusSynced)
    val currentOnGateBridgesRefresh by rememberUpdatedState(onGateBridgesRefresh)
    val holder = remember(gatePhone, bridge.id, isServerAdmin, initialTab, initialOtaTargetVersion) {
        BridgeAdminStateHolder(
            gatePhone = gatePhone,
            initialBridge = bridge,
            api = api,
            lockRegistry = lockRegistry,
            scope = scope,
            initialTab = initialTab,
            initialOtaTargetVersion = initialOtaTargetVersion,
            onMessage = { currentOnMessage(it) },
            onStatusSynced = { serialReady, firmware -> currentOnStatusSynced(serialReady, firmware) },
            onGateBridgesRefreshRequested = { currentOnGateBridgesRefresh() },
            initialIsServerAdmin = isServerAdmin
        )
    }

    LaunchedEffect(bridge) {
        holder.updateBridgeFromParent(bridge)
    }
    LaunchedEffect(holder) {
        holder.startInitialLoads()
    }
    DisposableEffect(holder) {
        onDispose { holder.dispose() }
    }

    val state by holder.state.collectAsStateWithLifecycle()
    var showProvision by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf(false) }
    var confirmReveal by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberExpandedModalSheetState()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.bridge.name.ifBlank { state.bridge.id },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatBoardVariant(state.bridge.boardVariant)} · ${state.bridge.displayId.ifBlank {
                            state.bridge.id
                        }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    enabled = state.adminOk && !state.statusLoading,
                    onClick = { scope.launch { holder.loadStatus() } }
                ) {
                    if (state.statusLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh status")
                    }
                }
                TextButton(onClick = onDismiss) { Text("Close") }
            }

            val tabs = BridgeAdminTab.entries
            PrimaryScrollableTabRow(
                selectedTabIndex = tabs.indexOf(state.selectedTab).coerceAtLeast(0),
                edgePadding = 16.dp
            ) {
                tabs.forEach { tab ->
                    val isRadio = tab == BridgeAdminTab.RADIO
                    val enabled = !isRadio || state.detectedRadio != null
                    Tab(
                        selected = state.selectedTab == tab,
                        enabled = enabled,
                        onClick = {
                            if (enabled) {
                                holder.selectTab(tab)
                            } else {
                                onMessage("No detected USB DTU Transceiver")
                            }
                        },
                        text = {
                            Text(
                                text = tab.label,
                                maxLines = 1,
                                color = if (isRadio && !enabled) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                state.readsDisabledReason?.let { reason ->
                    BridgeBanner(
                        severity = BridgeFeedbackSeverity.WARNING,
                        text = reason
                    )
                }

                state.feedback?.let { fb ->
                    BridgeFeedbackBanner(
                        feedback = fb,
                        onOpenStatus = if (fb.offerStatus) {
                            {
                                holder.selectTab(BridgeAdminTab.STATUS)
                                scope.launch { holder.loadStatus() }
                            }
                        } else {
                            null
                        }
                    )
                }

                when (state.selectedTab) {
                    BridgeAdminTab.STATUS -> BridgeStatusTabContent(
                        state = state,
                        onRefresh = { scope.launch { holder.loadStatus() } },
                        onRestart = { confirmRestart = true },
                        onProvision = { showProvision = true },
                        onChangeGrantTtl = holder::setGrantTtlS,
                        onIssueGrant = { scope.launch { holder.issueLocalAuthGrant() } },
                        onRequestReveal = { confirmReveal = true },
                        onHideCredentials = holder::hideCredentials
                    )

                    BridgeAdminTab.LOGS -> BridgeLogsTabContent(
                        state = state,
                        onSinceChange = holder::updateLogsSince,
                        onMaxChange = holder::updateLogsMax,
                        onRefresh = { scope.launch { holder.loadLogs(sinceOverride = 0L) } },
                        onLoadNewer = {
                            val next = state.logs?.next ?: return@BridgeLogsTabContent
                            scope.launch { holder.loadLogs(sinceOverride = next) }
                        }
                    )

                    BridgeAdminTab.NETWORK -> BridgeNetworkTabContent(
                        state = state,
                        onUpdateDraft = holder::updateConfigDraft,
                        onMdnsOverrideChange = holder::setMdnsOverrideEnabled,
                        onToggleBle = { enabled -> scope.launch { holder.toggleBle(enabled) } },
                        onSaveConfig = { scope.launch { holder.saveConfig() } },
                        onReloadConfig = { scope.launch { holder.loadConfig() } }
                    )

                    BridgeAdminTab.DEVICE -> BridgeDeviceTabContent(
                        state = state,
                        onRefreshRtc = { scope.launch { holder.loadRtc() } },
                        onSyncDeviceClock = { scope.launch { holder.syncDeviceClock() } },
                        onRtcInputChange = holder::updateRtcInput,
                        onSetManualRtc = { scope.launch { holder.setManualRtc() } },
                        onUpdateDraft = holder::updateConfigDraft,
                        syslogDiff = holder.computeSyslogDiff(),
                        onSaveSyslog = { scope.launch { holder.saveSyslog() } },
                        onLogTagChange = holder::updateLogLevelTag,
                        onLogLevelChange = holder::updateLogLevelValue,
                        onApplyLogLevel = { scope.launch { holder.applyLogLevel() } },
                        onCheckCoredump = { scope.launch { holder.loadCoredump() } },
                        onDownloadCoredumpBytes = { holder.downloadCoredumpBytes() },
                        onEraseCoredump = { scope.launch { holder.eraseCoredump() } },
                        onRevoke = onRevoke,
                        onForget = onForget
                    )

                    BridgeAdminTab.RADIO -> BridgeRadioTabContent(
                        state = state,
                        onReadE220 = { scope.launch { holder.readE220() } },
                        onApplyE220Preset = holder::applyDoorkingE220Preset,
                        onUpdateE220Draft = holder::updateE220Draft,
                        onE220KeyChange = holder::updateE220KeyText,
                        onSaveE220 = { scope.launch { holder.saveE220() } },
                        onReloadWaveshareRadio = { scope.launch { holder.loadRadio() } },
                        onUpdateWaveshareDraft = holder::updateRadioDraft,
                        onRadioAckChange = holder::setRadioAck,
                        onSaveWaveshareRadio = { scope.launch { holder.saveRadioSettings() } },
                        onAtTextChange = holder::updateAtText,
                        onAtAckChange = holder::setAtAck,
                        onRunAt = { scope.launch { holder.runRadioAtCommands() } },
                        onRecoverRadio = { scope.launch { holder.recoverRadio() } }
                    )

                    BridgeAdminTab.OTA -> BridgeOtaTabContent(
                        state = state,
                        onRefresh = { scope.launch { holder.loadOtaData() } },
                        onPullGithub = { scope.launch { holder.importGithubLatest() } },
                        onSelectRelease = holder::selectReleaseId,
                        onStartOta = { rel -> scope.launch { holder.startOta(rel) } },
                        onAbortOta = { scope.launch { holder.abortOta() } },
                        onCustomVersionChange = holder::updateCustomOtaVersion,
                        onCustomNotesChange = holder::updateCustomOtaNotes,
                        onCustomFileChange = holder::updateCustomOtaFile,
                        onCustomGlobalChange = holder::updateCustomOtaGlobal,
                        onCustomError = holder::setCustomOtaError,
                        onUploadCustomOta = { ver, b64, notes, global ->
                            scope.launch { holder.uploadGateCustomOta(ver, b64, notes, global) }
                        }
                    )

                    BridgeAdminTab.AUDIT -> BridgeAuditTabContent(
                        state = state,
                        onRefresh = { scope.launch { holder.loadAudit(before = null) } },
                        onLoadOlder = {
                            val next = state.auditNextBefore ?: return@BridgeAuditTabContent
                            scope.launch { holder.loadAudit(before = next) }
                        }
                    )
                }

                Box(Modifier.size(20.dp))
            }
        }
    }

    if (confirmRestart) {
        BridgeConfirmDialog(
            title = "Restart ${state.bridge.name.ifBlank { state.bridge.id }}?",
            body = "The bridge reboots and is offline for about a minute. You will be asked to confirm your identity.",
            action = "Restart",
            destructive = true,
            onDismiss = { confirmRestart = false },
            onConfirm = {
                confirmRestart = false
                scope.launch { holder.restartBridge() }
            }
        )
    }
    if (confirmReveal) {
        BridgeConfirmDialog(
            title = "Reveal offline local password?",
            body = "Shows the offline break-glass login in plain text and records it in the bridge audit log. " +
                "The password re-rolls automatically the next time the bridge reconnects.",
            action = "Reveal",
            onDismiss = { confirmReveal = false },
            onConfirm = {
                confirmReveal = false
                scope.launch { holder.revealBreakGlass() }
            }
        )
    }
    if (showProvision) {
        val st = state.status
        val initialHost = st?.network?.ipv4.orEmpty().takeIf(::isValidLanTarget).orEmpty()
        val prefillUser = state.grantResult?.username ?: state.breakGlassResult?.username.orEmpty()
        val prefillPass = state.grantResult?.password ?: state.breakGlassResult?.password.orEmpty()
        BridgeProvisionSheet(
            api = api,
            gatePhone = gatePhone,
            defaultServerHost = serverHost,
            initialHost = initialHost,
            prefillUsername = prefillUser,
            prefillPassword = prefillPass,
            onDismiss = { showProvision = false },
            onClaimed = { _, _ ->
                showProvision = false
                scope.launch { onGateBridgesRefresh() }
            },
            onMessage = onMessage
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BridgeStatusTabContent(
    state: BridgeAdminUiState,
    onRefresh: () -> Unit,
    onRestart: () -> Unit,
    onProvision: () -> Unit,
    onChangeGrantTtl: (Int) -> Unit,
    onIssueGrant: () -> Unit,
    onRequestReveal: () -> Unit,
    onHideCredentials: () -> Unit
) {
    val context = LocalContext.current
    val st = state.status

    if (state.statusLoading && st == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }

    if (st != null) {
        st.crash?.let { crash ->
            BridgeBanner(
                severity = BridgeFeedbackSeverity.WARNING,
                text = "The bridge restarted after a crash in ${crash.task} (${crash.pc})."
            )
        }

        BubbleCard {
            Text("Diagnostics", style = MaterialTheme.typography.titleSmall)
            StatusInfoRow("Firmware / IDF", "${st.firmware} · ${st.idf.ifBlank { "—" }}")
            StatusInfoRow(
                "Hardware & Key",
                "${formatBoardVariant(st.boardVariant)} · Chip rev ${st.chipRev.ifBlank {
                    "—"
                }} · ${formatKeySource(st.keySource)}"
            )
            StatusInfoRow(
                "Uptime / Reset",
                "${formatUptime(st.uptimeS)} · ${st.resetReason.ifBlank { "unknown" }}"
            )
            StatusInfoRow(
                "Security",
                "Flash encryption: ${if (st.flashEncryptionEnabled) "Enabled" else "Off"} · NVS encryption: ${if (st.nvsEncrypted) "Enabled" else "Off"}"
            )
            StatusInfoRow(
                "Network",
                "Link: ${st.network.link.ifBlank { "unknown" }} · " +
                    "Ethernet: ${if (st.network.ethLinkUp) "up" else "down"} · " +
                    "IPv4 (${st.network.ipv4Mode}): ${st.network.ipv4.ifBlank { "—" }} · " +
                    "GW: ${st.network.gateway.ifBlank { "—" }} · " +
                    "DNS: ${st.network.dns.ifBlank { "—" }}"
            )
            if (st.boardVariant != BridgeBoardVariants.P4_ETH && !st.network.wifiSsid.isNullOrBlank()) {
                StatusInfoRow(
                    "Wi-Fi",
                    "SSID: ${st.network.wifiSsid} · RSSI: ${st.network.wifiRssi?.let { "$it dBm" } ?: "—"}"
                )
            }
            StatusInfoRow(
                "Server",
                "${st.server.host?.trim().orEmpty().ifBlank {
                    "—"
                }} (${st.server.state.ifBlank { "—" }})"
            )
            StatusInfoRow(
                "USB Serial",
                "${if (st.serial.ready) "Ready" else "Not ready"} · ${st.serial.baud} baud · " +
                    "USB ${st.serial.usbVid ?: "—"}:${st.serial.usbPid ?: "—"} · " +
                    "RX ${formatByteSize(st.serial.rxBytes)} / " +
                    "TX ${formatByteSize(st.serial.txBytes)} / Dropped ${st.serial.dropped}"
            )
            StatusInfoRow(
                "Radio",
                "State: ${st.radio.state} · " +
                    "Profile verified: ${if (st.radio.profileVerified) "Yes" else "No"} · " +
                    "Last result: ${st.radio.lastResult?.ifBlank { "—" } ?: "—"}"
            )
            if (state.bleFeatureSupported || st.bleActive != null) {
                StatusInfoRow(
                    "Bluetooth (BLE)",
                    if (st.bleActive == true) "Active (advertising)" else "Off"
                )
            }
            StatusInfoRow(
                "Heap",
                "Internal free: ${formatByteSize(
                    st.heap.internalFree
                )} (min ${formatByteSize(st.heap.internalMinFree)}) · PSRAM free: ${formatByteSize(st.heap.psramFree)}"
            )
            if (st.stacks.isNotEmpty()) {
                StatusInfoRow(
                    "Task stacks",
                    st.stacks.entries.joinToString(" · ") { "${it.key}: ${it.value} B" }
                )
            }
            StatusInfoRow(
                "Config",
                "Configured: ${if (st.config.configured) "Yes" else "No"} · Linked: ${if (st.config.linked) "Yes" else "No"} · Last change: ${st.config.lastChange}"
            )
            StatusInfoRow(
                "Clock",
                "Floor: ${if (st.clock?.floorSet == true) "Set" else "Unset"}${st.clock?.lastServerTimeAt?.takeIf {
                    it.isNotBlank()
                }?.let { " · Server time: $it" }.orEmpty()}"
            )
            if (st.features.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    st.features.forEach { feat ->
                        StatusPill(feat, tone = PillTone.NEUTRAL)
                    }
                }
            }
        }
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            enabled = state.adminOk && !state.statusLoading,
            onClick = onRefresh
        ) { Text("Refresh") }
        OutlinedButton(
            enabled = !state.writesDisabled && !state.restartBusy,
            onClick = onRestart
        ) { Text(if (state.restartBusy) "Restarting…" else "Restart") }
        OutlinedButton(onClick = onProvision) { Text("Provision (LAN / BLE)") }
    }

    HorizontalDivider()
    Text("Local sign-in & break-glass (Security 2)", style = MaterialTheme.typography.titleSmall)
    Text(
        "Use a one-time grant while online or the break-glass password while offline to unlock LAN or Bluetooth local settings.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    val ttlOptions = listOf(60 to "1 min", 300 to "5 min", 600 to "10 min")
    BridgeDropdownField(
        label = "Grant TTL",
        selectedLabel = ttlOptions.firstOrNull { it.first == state.grantTtlS }?.second ?: "${state.grantTtlS}s",
        options = ttlOptions,
        optionLabel = { it.second },
        enabled = !state.writesDisabled && state.localAuthSupported && !state.grantBusy,
        onSelect = { onChangeGrantTtl(it.first) }
    )

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            enabled = !state.writesDisabled && state.localAuthSupported && !state.grantBusy,
            onClick = onIssueGrant
        ) { Text(if (state.grantBusy) "Issuing…" else "Local sign-in grant") }
        OutlinedButton(
            enabled = !state.bridge.online && !state.breakGlassBusy,
            onClick = onRequestReveal
        ) { Text(if (state.breakGlassBusy) "Revealing…" else "Reveal break-glass") }
    }
    if (state.bridge.online) {
        Text(
            "Offline break-glass reveal is disabled while the bridge is online. Use a one-time local sign-in grant instead.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    state.grantResult?.let { g ->
        BubbleCard {
            Text(
                "One-time grant (${g.ttlS}s, expires ${g.expiresAt}) — shown once:",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Username: ${g.username}",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            )
            Text(
                "Password: ${g.password}",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    copySensitiveText(context, "Bridge username", g.username)
                }) { Text("Copy user") }
                TextButton(onClick = {
                    copySensitiveText(context, "Bridge password", g.password)
                }) { Text("Copy password") }
                TextButton(onClick = onHideCredentials) { Text("Hide") }
            }
        }
    }

    state.breakGlassResult?.let { r ->
        BubbleCard {
            Text(
                "Offline break-glass login (generation ${r.generation}, revealed ${r.revealedAt}) — re-rolls on next reconnect:",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Username: ${r.username}",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            )
            Text(
                "Password: ${r.password}",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    copySensitiveText(context, "Break-glass username", r.username)
                }) { Text("Copy user") }
                TextButton(onClick = {
                    copySensitiveText(context, "Break-glass password", r.password)
                }) { Text("Copy password") }
                TextButton(onClick = onHideCredentials) { Text("Hide") }
            }
        }
    }
}

@Composable
internal fun StatusInfoRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
internal fun BridgeFeedbackBanner(feedback: BridgeFeedback, onOpenStatus: (() -> Unit)? = null) {
    if (feedback.severity == BridgeFeedbackSeverity.ERROR) {
        ErrorBanner(
            message = feedback.text,
            onRetry = onOpenStatus
        )
    } else {
        BridgeBanner(
            severity = feedback.severity,
            text = feedback.text
        )
    }
}

@Composable
internal fun BridgeBanner(severity: BridgeFeedbackSeverity, text: String) {
    val semantic = LocalDoorkingColors.current
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (severity) {
        BridgeFeedbackSeverity.INFO -> scheme.secondaryContainer to scheme.onSecondaryContainer
        BridgeFeedbackSeverity.SUCCESS -> semantic.successContainer to semantic.onSuccessContainer
        BridgeFeedbackSeverity.WARNING -> semantic.warningContainer to semantic.onWarningContainer
        BridgeFeedbackSeverity.ERROR -> scheme.errorContainer to scheme.onErrorContainer
    }
    Surface(
        color = bg,
        contentColor = fg,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
internal fun BridgeConfirmDialog(
    title: String,
    body: String,
    action: String,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            Button(
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                onClick = onConfirm
            ) {
                Text(action)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> BridgeDropdownField(
    label: String,
    selectedLabel: String,
    options: List<T>,
    optionLabel: (T) -> String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    isError: Boolean = false,
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = !expanded },
        modifier = modifier
    ) {
        TextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            isError = isError,
            supportingText = supportingText?.let { msg -> { Text(msg) } },
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    }
                )
            }
        }
    }
}

internal fun formatUptime(seconds: Long): String {
    val s = seconds.coerceAtLeast(0L)
    val d = s / 86400L
    val h = (s % 86400L) / 3600L
    val m = (s % 3600L) / 60L
    val rem = s % 60L
    return when {
        d > 0L -> "${d}d ${h}h ${m}m"
        h > 0L -> "${h}h ${m}m"
        m > 0L -> "${m}m ${rem}s"
        else -> "${rem}s"
    }
}

internal fun formatByteSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${"%.1f".format(bytes / 1024.0)} KiB"
    else -> "${"%.2f".format(bytes / (1024.0 * 1024.0))} MiB"
}

