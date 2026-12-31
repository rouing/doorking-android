package com.doorking.gate.feature.admin.bridge

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BridgeAdminLockRegistry
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.BridgeRegisterRequest
import com.doorking.gate.core.network.BridgeRenameRequest
import com.doorking.gate.core.network.BridgeReply
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateLoginUpdateRequest
import com.doorking.gate.core.network.GithubBridgeOtaLatest
import com.doorking.gate.core.network.GithubBridgeOtaVariant
import com.doorking.gate.core.network.formatBoardVariant
import com.doorking.gate.core.network.formatClaimCode
import com.doorking.gate.core.network.formatKeySource
import com.doorking.gate.core.network.isNewerSemver
import com.doorking.gate.core.network.isValidBridgeHost
import com.doorking.gate.core.network.normalizeBridgeDeviceId
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import kotlinx.coroutines.launch

internal const val BRIDGE_NAME_MAX = 64

// Only use a server-published DC-1 host; never guess wss://<host>/api/bridge/v1.
internal fun defaultBridgeServerHost(bridgeHost: String?): String =
    bridgeHost?.trim()?.takeIf(::isValidBridgeHost).orEmpty()

/** Returns matching GitHub variant info when a newer firmware version is available for [bridge]. */
internal fun bridgeUpdateVariant(bridge: BridgeDeviceInfo, latest: GithubBridgeOtaLatest?): GithubBridgeOtaVariant? {
    val variant = latest?.variants?.firstOrNull { it.boardVariant == bridge.boardVariant } ?: return null
    return variant.takeIf { isNewerSemver(it.version, bridge.firmware) }
}

/** True when the server reports the bridge firmware should be upgraded to the latest GitHub release. */
internal fun bridgeUpdateVersion(bridge: BridgeDeviceInfo, latest: GithubBridgeOtaLatest?): String? =
    bridgeUpdateVariant(bridge, latest)?.version

/** Auto-formats typed input into the `XXXX-XXXX` claim code shape (8 characters, dash after 4). */
internal fun formatClaimCodeInput(raw: String): String {
    val clean = raw.uppercase().filter { it.isLetterOrDigit() }.take(8)
    return if (clean.length > 4) "${clean.substring(0, 4)}-${clean.substring(4)}" else clean
}

private suspend inline fun <T> bridgeCall(onError: (String) -> Unit, block: () -> T): T? =
    runCatchingNonFatal { block() }.fold(onSuccess = { it }, onFailure = {
        onError(formatBridgeAdminError(it))
        null
    })

private data class ClaimPrefill(val deviceId: String, val claimCode: String)

private data class AdminSheetTarget(
    val bridge: BridgeDeviceInfo,
    val initialTab: BridgeAdminTab = BridgeAdminTab.STATUS,
    val otaTargetVersion: String? = null
)

private data class OneClickUpdatePrompt(val bridge: BridgeDeviceInfo, val variant: GithubBridgeOtaVariant)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GateBridgesSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    serverUrl: String,
    isServerAdmin: Boolean = false,
    bridgeHost: String? = null,
    gateConnType: String? = null,
    onMessage: (String) -> Unit,
    onGateChanged: suspend () -> Unit = {},
    loginRevision: String? = null,
    bridgeListReloadSeq: Long = 0L,
    onActivateBridge: ((bridgeId: String, bridgeLabel: String, basedOn: String?) -> Unit)? = null,
    onRegisterAssignedBridge: (
        (
            deviceId: String?,
            name: String?,
            claimCode: String?,
            basedOn: String?,
            onConflict: (String) -> Unit,
            onDone: (BridgeReply?) -> Unit
        ) -> Unit
    )? = null
) {
    // One app-wide registry so every bridge WebSocket call shares the same per-bridge lock.
    val context = LocalContext.current
    val resolvedLocks = remember(context) {
        (context.applicationContext as DoorkingApp).container.bridgeAdminLocks
    }
    val scope = rememberCoroutineScope()
    var bridges by remember(gatePhone) { mutableStateOf<List<BridgeDeviceInfo>>(emptyList()) }
    var latest by remember(gatePhone) { mutableStateOf<GithubBridgeOtaLatest?>(null) }
    var loading by remember(gatePhone) { mutableStateOf(true) }
    var error by remember(gatePhone) { mutableStateOf<String?>(null) }
    var claimPrefill by remember { mutableStateOf<ClaimPrefill?>(null) }
    var showClaim by remember { mutableStateOf(false) }
    var showProvision by remember { mutableStateOf(false) }
    var showConsoleApprove by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var revokeTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var forgetTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var adminTarget by remember { mutableStateOf<AdminSheetTarget?>(null) }
    var useTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var useTargetRevision by remember { mutableStateOf<String?>(null) }
    var oneClickPrompt by remember { mutableStateOf<OneClickUpdatePrompt?>(null) }
    var updatingBridgeId by remember { mutableStateOf<String?>(null) }
    val lanServerHost = remember(bridgeHost) { defaultBridgeServerHost(bridgeHost) }

    suspend fun reload() {
        bridgeCall({ error = it }) { api.listBridges(gatePhone) }?.let { reply ->
            bridges = reply.bridges
            error = null
            adminTarget = adminTarget?.let { target ->
                val fresh = reply.bridges.firstOrNull { it.id == target.bridge.id }
                if (fresh != null) target.copy(bridge = fresh) else target
            }
        }
        loading = false
    }

    fun useForGate(target: BridgeDeviceInfo, basedOn: String?) {
        val label = target.name.ifBlank { target.id }
        val activate = onActivateBridge
        if (activate != null) {
            activate(target.id, label, basedOn)
            return
        }
        error = "Gate connection settings are not loaded yet. Reload and try again."
    }

    LaunchedEffect(gatePhone) {
        reload()
        latest = bridgeCall({}) { api.getGithubBridgeOtaLatest() }
    }

    LaunchedEffect(bridgeListReloadSeq) {
        if (bridgeListReloadSeq > 0L) reload()
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        error?.let { ErrorBanner(it, onRetry = { scope.launch { reload() } }) }
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (!loading && bridges.isEmpty()) {
            Text(
                text = "No bridges yet. Claim a bridge with its device ID and claim code, " +
                    "or provision one over LAN or Bluetooth.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        bridges.forEach { bridge ->
            val updateVariant = bridgeUpdateVariant(bridge, latest)
            BridgeRow(
                bridge = bridge,
                updateVersion = updateVariant?.version,
                updating = updatingBridgeId == bridge.id,
                onClickRow = { adminTarget = AdminSheetTarget(bridge) },
                onUpdateClick = if (updateVariant != null && bridge.online && bridge.state != "revoked") {
                    { oneClickPrompt = OneClickUpdatePrompt(bridge, updateVariant) }
                } else {
                    null
                },
                onIdentify = {
                    scope.launch {
                        val res = bridgeCall({ error = it }) {
                            resolvedLocks.withLock(bridge.id) {
                                api.identifyBridge(gatePhone, bridge.id)
                            }
                        }
                        if (res != null) {
                            onMessage(
                                if (res.ledSupported) "Bridge LED is blinking." else "This bridge has no identify LED."
                            )
                        }
                    }
                },
                onUse = {
                    if (gateConnType == GateConnTypes.SERIAL_BRIDGE) {
                        useForGate(bridge, loginRevision)
                    } else {
                        useTarget = bridge
                        useTargetRevision = loginRevision
                    }
                },
                onRename = { renameTarget = bridge }
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = !loading,
                onClick = {
                    claimPrefill = null
                    showClaim = true
                }
            ) { Text("Claim bridge") }
            OutlinedButton(onClick = {
                showProvision = true
            }) { Text("Provision Bridge") }
            OutlinedButton(onClick = { showConsoleApprove = true }) { Text("Approve console sign-in") }
        }
    }

    LaunchedEffect(useTarget, loginRevision, useTargetRevision) {
        if (useTarget != null && useTargetRevision != null && loginRevision != useTargetRevision) {
            useTarget = null
            useTargetRevision = null
            onMessage("Connection settings changed. Review them and try again.")
        }
    }

    if (showClaim) {
        ClaimBridgeDialog(
            prefill = claimPrefill,
            defaultAssign = gateConnType == GateConnTypes.SERIAL_BRIDGE && bridges.none { it.active },
            loginRevision = loginRevision,
            onDismiss = {
                showClaim = false
            },
            onClaim = { deviceId, name, code, assignBaseRevision ->
                if (assignBaseRevision != null) {
                    val registerAssigned = onRegisterAssignedBridge
                    if (registerAssigned == null) {
                        error = "Gate connection settings are not loaded yet. Reload and try again."
                    } else {
                        registerAssigned(
                            deviceId,
                            name,
                            code,
                            assignBaseRevision,
                            { msg ->
                                showClaim = false
                                onMessage(msg)
                            },
                            { res ->
                                if (res != null) {
                                    showClaim = false
                                    scope.launch { reload() }
                                }
                            }
                        )
                    }
                } else {
                    scope.launch {
                        val res = bridgeCall({ error = it }) {
                            api.registerBridge(
                                gatePhone,
                                BridgeRegisterRequest(
                                    deviceId = deviceId,
                                    name = name,
                                    claimCode = code,
                                    assign = false
                                )
                            )
                        }
                        if (res != null) {
                            showClaim = false
                            onMessage("Bridge claimed.")
                            reload()
                        }
                    }
                }
            }
        )
    }

    if (showProvision) {
        BridgeProvisionSheet(
            api = api,
            gatePhone = gatePhone,
            defaultServerHost = lanServerHost,
            defaultAssign = gateConnType == GateConnTypes.SERIAL_BRIDGE && bridges.none { it.active },
            loginRevision = loginRevision,
            onDismiss = { showProvision = false },
            onClaimed = { _, assigned ->
                showProvision = false
                scope.launch {
                    reload()
                    if (assigned) onGateChanged()
                }
            },
            onUseForClaim = { id, code ->
                claimPrefill = ClaimPrefill(id, code)
                showProvision = false
                showClaim = true
            },
            onMessage = onMessage
        )
    }

    if (showConsoleApprove) {
        BridgeConsoleApproveDialog(
            api = api,
            defaultGatePhone = gatePhone,
            onDismiss = { showConsoleApprove = false },
            onMessage = { msg ->
                onMessage(msg)
                scope.launch { reload() }
            }
        )
    }

    oneClickPrompt?.let { prompt ->
        val ghVer = normalizeFirmwareVersion(prompt.variant.version)
        BridgeConfirmDialog(
            title = "Update \"${prompt.bridge.name.ifBlank { prompt.bridge.id }}\" to v$ghVer?",
            body = "Pulls firmware v$ghVer (${formatBoardVariant(
                prompt.bridge.boardVariant
            )}) from GitHub if needed, flashes the bridge, and reboots automatically.",
            action = "Update now",
            onDismiss = { oneClickPrompt = null },
            onConfirm = {
                val targetBridge = prompt.bridge
                val targetVariant = prompt.variant
                val currentLatest = latest
                oneClickPrompt = null
                if (currentLatest == null) return@BridgeConfirmDialog
                scope.launch {
                    updatingBridgeId = targetBridge.id
                    val started = bridgeCall({ error = it }) {
                        startOneClickGithubOta(
                            gatePhone = gatePhone,
                            bridge = targetBridge,
                            variant = targetVariant,
                            latest = currentLatest,
                            api = api,
                            lockRegistry = resolvedLocks
                        )
                    }
                    updatingBridgeId = null
                    if (started != null) {
                        onMessage("Started firmware update to v${started.targetVersion}.")
                        adminTarget = AdminSheetTarget(
                            bridge = targetBridge,
                            initialTab = BridgeAdminTab.OTA,
                            otaTargetVersion = started.targetVersion
                        )
                        latest = bridgeCall({}) { api.getGithubBridgeOtaLatest(refresh = 1) } ?: latest
                    }
                }
            }
        )
    }

    useTarget?.let { target ->
        BridgeConfirmDialog(
            title = "Use ${target.name.ifBlank { target.id }}?",
            body = "This switches the gate's connection type to Serial Bridge and routes it through this bridge.",
            action = "Switch & use",
            onDismiss = {
                useTarget = null
                useTargetRevision = null
            },
            onConfirm = {
                val capturedRev = useTargetRevision
                useTarget = null
                useTargetRevision = null
                useForGate(target, capturedRev)
            }
        )
    }

    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename bridge") },
            text = {
                TextField(
                    value = name,
                    onValueChange = { name = it.take(BRIDGE_NAME_MAX) },
                    label = { Text("Name") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        renameTarget = null
                        scope.launch {
                            val res = bridgeCall({ error = it }) {
                                api.renameBridge(gatePhone, target.id, BridgeRenameRequest(name.trim()))
                            }
                            if (res != null) reload()
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    revokeTarget?.let { target ->
        BridgeConfirmDialog(
            title = "Revoke ${target.name.ifBlank { target.id }}?",
            body = "The bridge is disconnected and can no longer reach this gate. " +
                "You will be asked to confirm your identity.",
            action = "Revoke",
            destructive = true,
            onDismiss = { revokeTarget = null },
            onConfirm = {
                revokeTarget = null
                scope.launch {
                    if (bridgeCall({ error = it }) { api.revokeBridge(gatePhone, target.id) } != null) {
                        onMessage("Bridge revoked.")
                        reload()
                    }
                }
            }
        )
    }

    forgetTarget?.let { target ->
        BridgeConfirmDialog(
            title = "Forget ${target.name.ifBlank { target.id }}?",
            body = "Removes this bridge from the gate. It must be claimed again to be reused. " +
                "You will be asked to confirm your identity.",
            action = "Forget",
            destructive = true,
            onDismiss = { forgetTarget = null },
            onConfirm = {
                forgetTarget = null
                scope.launch {
                    val res = bridgeCall({ error = it }) { api.forgetBridge(gatePhone, target.id) }
                    if (res != null) {
                        bridges = res.bridges
                        if (adminTarget?.bridge?.id == target.id) adminTarget = null
                        onMessage("Bridge forgotten.")
                    }
                }
            }
        )
    }

    adminTarget?.let { target ->
        BridgeAdminSheet(
            gatePhone = gatePhone,
            bridge = target.bridge,
            api = api,
            serverHost = lanServerHost,
            lockRegistry = resolvedLocks,
            isServerAdmin = isServerAdmin,
            initialTab = target.initialTab,
            initialOtaTargetVersion = target.otaTargetVersion,
            onDismiss = {
                adminTarget = null
                scope.launch { reload() }
            },
            onMessage = onMessage,
            onStatusSynced = { serialReady, firmware ->
                bridges = bridges.map { b ->
                    if (b.id == target.bridge.id) {
                        b.copy(serialReady = serialReady, firmware = firmware.ifBlank { b.firmware })
                    } else {
                        b
                    }
                }
            },
            onGateBridgesRefresh = { reload() },
            onRevoke = { revokeTarget = target.bridge },
            onForget = { forgetTarget = target.bridge }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BridgeRow(
    bridge: BridgeDeviceInfo,
    updateVersion: String?,
    updating: Boolean,
    onClickRow: () -> Unit,
    onUpdateClick: (() -> Unit)?,
    onIdentify: () -> Unit,
    onUse: () -> Unit,
    onRename: () -> Unit
) {
    val semantic = LocalDoorkingColors.current
    val revoked = bridge.state == "revoked"
    val noSerialDetected = bridge.online && bridge.serialReady == false
    val statusDotColor = when {
        !bridge.online -> MaterialTheme.colorScheme.outline
        noSerialDetected -> semantic.warning
        else -> semantic.success
    }
    val statusDotDescription = when {
        !bridge.online -> "Offline"
        noSerialDetected -> "Online, no serial detected"
        else -> "Online"
    }
    BubbleCard(onClick = onClickRow) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .background(statusDotColor, CircleShape)
                    .semantics { contentDescription = statusDotDescription }
            )
            Text(
                bridge.name.ifBlank { bridge.id },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f)
            )
            if (bridge.active) StatusPill("Active", tone = PillTone.PRIMARY)
        }
        Text(
            "${formatBoardVariant(bridge.boardVariant)} · ${formatKeySource(bridge.keySource)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            bridge.firmware?.takeIf { it.isNotBlank() }?.let { StatusPill("Firmware $it", tone = PillTone.NEUTRAL) }
            bridge.serialReady?.let { ready ->
                StatusPill(
                    if (ready) "Serial ready" else "Serial not ready",
                    tone = if (ready) PillTone.SUCCESS else PillTone.WARNING
                )
            }
            if (updateVersion != null) {
                val verLabel = "Update v${normalizeFirmwareVersion(updateVersion)}"
                Box(
                    modifier = if (onUpdateClick != null && !updating) {
                        Modifier.clickable(onClick = onUpdateClick)
                    } else {
                        Modifier
                    }
                ) {
                    StatusPill(
                        text = if (updating) "Starting update…" else verLabel,
                        tone = PillTone.PRIMARY
                    )
                }
            }
            if (revoked) StatusPill("Revoked", tone = PillTone.ERROR)
        }
        Text(
            bridge.displayId.ifBlank { bridge.id },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!bridge.active && !revoked) TextButton(onClick = onUse) { Text("Use for gate") }
            if (onUpdateClick != null) {
                TextButton(enabled = !updating, onClick = onUpdateClick) {
                    Text(if (updating) "Updating…" else "Update")
                }
            }
            if (bridge.features.orEmpty().contains("identify_led") && !revoked) {
                TextButton(onClick = onIdentify) { Text("Identify") }
            }
            TextButton(onClick = onRename) { Text("Rename") }
        }
    }
}

@Composable
private fun ClaimBridgeDialog(
    prefill: ClaimPrefill?,
    defaultAssign: Boolean,
    loginRevision: String?,
    onDismiss: () -> Unit,
    onClaim: (deviceId: String, name: String, claimCode: String, assignBaseRevision: String?) -> Unit
) {
    var deviceId by remember(prefill) { mutableStateOf(prefill?.deviceId.orEmpty()) }
    var name by remember(prefill) { mutableStateOf("") }
    var code by remember(prefill) { mutableStateOf(prefill?.claimCode?.let(::formatClaimCodeInput).orEmpty()) }
    var assignBaseRevision by remember(prefill) {
        mutableStateOf(if (defaultAssign) loginRevision else null)
    }
    var assignNotice by remember(prefill) { mutableStateOf<String?>(null) }
    LaunchedEffect(loginRevision) {
        val captured = assignBaseRevision
        if (captured != null && captured != loginRevision) {
            assignBaseRevision = null
            assignNotice = "Connection settings changed. Assignment was turned off — review and tick again if needed."
        }
    }
    val cleanId = normalizeBridgeDeviceId(deviceId)
    val formatted = formatClaimCode(code)
    val nameOk = name.trim().length in 1..BRIDGE_NAME_MAX
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Claim bridge") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    value = deviceId,
                    onValueChange = { deviceId = it.trim() },
                    label = { Text("Device ID (16 characters)") },
                    singleLine = true,
                    isError = deviceId.isNotEmpty() && cleanId == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false)
                )
                TextField(
                    value = name,
                    onValueChange = { name = it.take(BRIDGE_NAME_MAX) },
                    label = { Text("Name") },
                    singleLine = true
                )
                TextField(
                    value = code,
                    onValueChange = { code = formatClaimCodeInput(it) },
                    label = { Text("Claim code (XXXX-XXXX)") },
                    singleLine = true,
                    isError = code.isNotEmpty() && formatted == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false)
                )
                SwitchRow(
                    title = "Assign to this gate",
                    checked = assignBaseRevision != null,
                    enabled = loginRevision != null,
                    onCheckedChange = { checked ->
                        assignBaseRevision = if (checked) loginRevision else null
                        if (!checked) assignNotice = null
                    }
                )
                assignNotice?.let { notice ->
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = cleanId != null && formatted != null && nameOk,
                onClick = {
                    if (cleanId != null && formatted != null) {
                        onClaim(cleanId, name.trim(), formatted, assignBaseRevision)
                    }
                }
            ) { Text("Claim") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
