package com.doorking.gate.feature.admin

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BridgeAdminStatus
import com.doorking.gate.core.network.BridgeBoardVariants
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.BridgeLanClient
import com.doorking.gate.core.network.BridgeLanException
import com.doorking.gate.core.network.BridgeLocalAuthGrant
import com.doorking.gate.core.network.BridgeLocalUserReveal
import com.doorking.gate.core.network.BridgeOtaRelease
import com.doorking.gate.core.network.BridgeOtaStartRequest
import com.doorking.gate.core.network.BridgeOtaStatus
import com.doorking.gate.core.network.BridgeProvisionInfo
import com.doorking.gate.core.network.BridgeRegisterRequest
import com.doorking.gate.core.network.BridgeRenameRequest
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateLoginUpdateRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GithubBridgeOtaImportRequest
import com.doorking.gate.core.network.GithubBridgeOtaLatest
import com.doorking.gate.core.network.formatBoardVariant
import com.doorking.gate.core.network.formatClaimCode
import com.doorking.gate.core.network.formatKeySource
import com.doorking.gate.core.network.isNewerSemver
import com.doorking.gate.core.network.isValidLanTarget
import com.doorking.gate.core.network.normalizeBridgeDeviceId
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import retrofit2.Response

private const val BRIDGE_SERVICE_TYPE = "_dks-bridge._tcp."
private const val ACCESS_LOCAL_NETWORK_MIN_SDK = 37
private const val OTA_POLL_MS = 4_000L
private const val OTA_POLL_MAX_MS = 30_000L
private const val RESOLVE_TIMEOUT_MS = 4_000L
private const val BRIDGE_NAME_MAX = 64
private val OTA_ACTIVE_STATES = setOf("starting", "downloading", "verifying", "rebooting")

/**
 * True for a `wss://host[:port][/path]` bridge server URL: a host is required and whitespace, userinfo,
 * query and fragment are refused (the bridge stores this value and dials it).
 */
internal fun isValidBridgeServerUrl(url: String): Boolean {
    if (!url.startsWith("wss://") || url.any { it.isWhitespace() || it.isISOControl() } || '?' in url || '#' in url) return false
    val authority = url.removePrefix("wss://").substringBefore('/')
    if (authority.isEmpty() || '@' in authority || '[' in authority) return false
    val host = authority.substringBefore(':')
    val port = authority.substringAfter(':', "")
    return host.isNotEmpty() && (':' !in authority || port.toIntOrNull()?.let { it in 1..65535 } == true)
}

/** The server's advertised bridge URL, else `wss://<host>/api/bridge/v1` derived from the app's server URL. */
internal fun defaultBridgeServerUrl(bridgeUrl: String?, serverUrl: String): String {
    bridgeUrl?.trim()?.takeIf(::isValidBridgeServerUrl)?.let { return it }
    val uri = runCatchingNonFatal { java.net.URI(serverUrl.trim()) }.getOrNull() ?: return ""
    val host = uri.host?.takeIf { it.isNotEmpty() } ?: return ""
    val port = if (uri.port in 1..65535) ":${uri.port}" else ""
    return "wss://$host$port/api/bridge/v1"
}

/** True when the server reports the bridge firmware should be upgraded to the latest GitHub release. */
internal fun bridgeUpdateVersion(bridge: BridgeDeviceInfo, latest: GithubBridgeOtaLatest?): String? {
    val variant = latest?.variants?.firstOrNull { it.boardVariant == bridge.boardVariant } ?: return null
    return variant.version.takeIf { isNewerSemver(it, bridge.firmware) }
}

/** Auto-formats typed input into the `XXXX-XXXX` claim code shape (8 Crockford characters, dash after 4). */
internal fun formatClaimCodeInput(raw: String): String {
    val clean = raw.uppercase().filter { it.isLetterOrDigit() }.take(8)
    return if (clean.length > 4) "${clean.substring(0, 4)}-${clean.substring(4)}" else clean
}

private fun bridgeErrorText(t: Throwable): String =
    if (t is BridgeLanException) t.message ?: "Bridge error" else ApiClientFactory.parseErrorMessage(t)

private suspend inline fun <T> bridgeCall(onError: (String) -> Unit, block: () -> T): T? =
    runCatchingNonFatal { block() }.fold(onSuccess = { it }, onFailure = { onError(bridgeErrorText(it)); null })

private fun responseError(res: Response<*>): String =
    runCatchingNonFatal {
        ApiClientFactory.json.decodeFromString(ApiErrorResponse.serializer(), res.errorBody()?.string().orEmpty()).error
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Request failed (${res.code()})"

/** Prefill handed from the LAN provisioning dialog to the Claim dialog. */
private data class ClaimPrefill(val deviceId: String, val claimCode: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GateBridgesSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    serverUrl: String,
    bridgeUrl: String? = null,
    gateConnType: String? = null,
    onMessage: (String) -> Unit,
    onGateChanged: suspend () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var bridges by remember(gatePhone) { mutableStateOf<List<BridgeDeviceInfo>>(emptyList()) }
    var latest by remember(gatePhone) { mutableStateOf<GithubBridgeOtaLatest?>(null) }
    var loading by remember(gatePhone) { mutableStateOf(true) }
    var error by remember(gatePhone) { mutableStateOf<String?>(null) }
    var claimPrefill by remember { mutableStateOf<ClaimPrefill?>(null) }
    var showClaim by remember { mutableStateOf(false) }
    var showLan by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var revokeTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var forgetTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var adminTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    var useTarget by remember { mutableStateOf<BridgeDeviceInfo?>(null) }
    val lanServerUrl = remember(bridgeUrl, serverUrl) { defaultBridgeServerUrl(bridgeUrl, serverUrl) }

    suspend fun reload() {
        bridgeCall({ error = it }) { api.listBridges(gatePhone) }?.let {
            bridges = it.bridges
            error = null
        }
        loading = false
    }

    suspend fun useForGate(target: BridgeDeviceInfo) {
        val res = bridgeCall({ error = it }) {
            api.updateGateLogin(
                gatePhone,
                GateLoginUpdateRequest(connType = GateConnTypes.SERIAL_BRIDGE, bridgeDevice = target.id),
            )
        } ?: return
        if (!res.isSuccessful) {
            error = responseError(res)
            return
        }
        onMessage("Gate now uses ${target.name.ifBlank { target.id }}.")
        reload()
        onGateChanged()
    }

    LaunchedEffect(gatePhone) {
        reload()
        latest = bridgeCall({}) { api.getGithubBridgeOtaLatest() }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        error?.let { ErrorBanner(it, onRetry = { scope.launch { reload() } }) }
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (!loading && bridges.isEmpty()) {
            Text(
                text = "No bridges yet. Claim a bridge with its device ID and claim code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        bridges.forEach { bridge ->
            BridgeRow(
                bridge = bridge,
                updateVersion = bridgeUpdateVersion(bridge, latest),
                onIdentify = {
                    scope.launch {
                        val res = bridgeCall({ error = it }) { api.identifyBridge(gatePhone, bridge.id) }
                        if (res != null) onMessage(if (res.ledSupported) "Bridge LED is blinking." else "This bridge has no identify LED.")
                    }
                },
                onUse = {
                    if (gateConnType == GateConnTypes.SERIAL_BRIDGE) scope.launch { useForGate(bridge) } else useTarget = bridge
                },
                onRename = { renameTarget = bridge },
                onRevoke = { revokeTarget = bridge },
                onForget = { forgetTarget = bridge },
                onAdmin = { adminTarget = bridge },
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { claimPrefill = null; showClaim = true }) { Text("Claim bridge") }
            OutlinedButton(onClick = { showLan = true }) { Text("Provision Bridge on LAN") }
        }
    }

    if (showClaim) {
        ClaimBridgeDialog(
            prefill = claimPrefill,
            defaultAssign = gateConnType == GateConnTypes.SERIAL_BRIDGE && bridges.none { it.active },
            onDismiss = { showClaim = false },
            onClaim = { deviceId, name, code, assign ->
                scope.launch {
                    val res = bridgeCall({ error = it }) {
                        api.registerBridge(
                            gatePhone,
                            BridgeRegisterRequest(deviceId = deviceId, name = name, claimCode = code, assign = assign),
                        )
                    }
                    if (res != null) {
                        showClaim = false
                        onMessage(if (assign) "Bridge claimed and assigned to this gate." else "Bridge claimed.")
                        reload()
                        if (assign) onGateChanged()
                    }
                }
            },
        )
    }
    if (showLan) {
        LanProvisionDialog(
            defaultServerUrl = lanServerUrl,
            onDismiss = { showLan = false },
            onUseForClaim = { id, code ->
                claimPrefill = ClaimPrefill(id, code)
                showLan = false
                showClaim = true
            },
            onMessage = onMessage,
        )
    }
    useTarget?.let { target ->
        ConfirmDialog(
            "Use ${target.name.ifBlank { target.id }}?",
            "This switches the gate's connection type to Serial Bridge and routes it through this bridge.",
            "Switch & use",
            { useTarget = null },
        ) {
            useTarget = null
            scope.launch { useForGate(target) }
        }
    }
    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename bridge") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it.take(BRIDGE_NAME_MAX) }, label = { Text("Name") }, singleLine = true)
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        renameTarget = null
                        scope.launch {
                            val res = bridgeCall({ error = it }) { api.renameBridge(gatePhone, target.id, BridgeRenameRequest(name.trim())) }
                            if (res != null) reload()
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
        )
    }
    revokeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { revokeTarget = null },
            title = { Text("Revoke ${target.name.ifBlank { target.id }}?") },
            text = { Text("The bridge is disconnected and can no longer reach this gate. You will be asked to confirm your identity.") },
            confirmButton = {
                Button(onClick = {
                    revokeTarget = null
                    scope.launch {
                        if (bridgeCall({ error = it }) { api.revokeBridge(gatePhone, target.id) } != null) {
                            onMessage("Bridge revoked.")
                            reload()
                        }
                    }
                }) { Text("Revoke") }
            },
            dismissButton = { TextButton(onClick = { revokeTarget = null }) { Text("Cancel") } },
        )
    }
    forgetTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { forgetTarget = null },
            title = { Text("Forget ${target.name.ifBlank { target.id }}?") },
            text = { Text("Removes this bridge from the gate. It must be claimed again to be reused. You will be asked to confirm your identity.") },
            confirmButton = {
                Button(onClick = {
                    forgetTarget = null
                    scope.launch {
                        val res = bridgeCall({ error = it }) { api.forgetBridge(gatePhone, target.id) }
                        if (res != null) {
                            bridges = res.bridges
                            onMessage("Bridge forgotten.")
                        }
                    }
                }) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { forgetTarget = null }) { Text("Cancel") } },
        )
    }
    adminTarget?.let { target ->
        BridgeAdminSheet(
            gatePhone = gatePhone,
            bridge = target,
            api = api,
            serverUrl = lanServerUrl,
            onDismiss = { adminTarget = null; scope.launch { reload() } },
            onMessage = onMessage,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BridgeRow(
    bridge: BridgeDeviceInfo,
    updateVersion: String?,
    onIdentify: () -> Unit,
    onUse: () -> Unit,
    onRename: () -> Unit,
    onRevoke: () -> Unit,
    onForget: () -> Unit,
    onAdmin: () -> Unit,
) {
    val semantic = LocalDoorkingColors.current
    val revoked = bridge.state == "revoked"
    BubbleCard {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .size(10.dp)
                    .background(if (bridge.online) semantic.success else MaterialTheme.colorScheme.outline, CircleShape),
            )
            Text(bridge.name.ifBlank { bridge.id }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (bridge.active) StatusPill("Active", tone = PillTone.Primary)
            StatusPill(
                if (bridge.online) "Online" else "Offline",
                tone = if (bridge.online) PillTone.Success else PillTone.Neutral,
            )
        }
        Text(
            "${formatBoardVariant(bridge.boardVariant)} · ${formatKeySource(bridge.keySource)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            bridge.firmware?.takeIf { it.isNotBlank() }?.let { StatusPill("Firmware $it", tone = PillTone.Neutral) }
            if (updateVersion != null) StatusPill("Update ${if (updateVersion.startsWith("v")) updateVersion else "v$updateVersion"}", tone = PillTone.Primary)
            if (revoked) StatusPill("Revoked", tone = PillTone.Error)
        }
        Text(bridge.displayId.ifBlank { bridge.id }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!bridge.active && !revoked) TextButton(onClick = onUse) { Text("Use for gate") }
            if (bridge.features.orEmpty().contains("identify_led") && !revoked) {
                TextButton(onClick = onIdentify) { Text("Identify") }
            }
            TextButton(onClick = onRename) { Text("Rename") }
            if (!revoked) TextButton(onClick = onAdmin) { Text("Admin") }
            if (!revoked) TextButton(onClick = onRevoke) { Text("Revoke") }
            TextButton(onClick = onForget) { Text("Forget") }
        }
    }
}

@Composable
private fun ClaimBridgeDialog(
    prefill: ClaimPrefill?,
    defaultAssign: Boolean,
    onDismiss: () -> Unit,
    onClaim: (deviceId: String, name: String, claimCode: String, assign: Boolean) -> Unit,
) {
    var deviceId by remember(prefill) { mutableStateOf(prefill?.deviceId.orEmpty()) }
    var name by remember(prefill) { mutableStateOf("") }
    var code by remember(prefill) { mutableStateOf(prefill?.claimCode?.let(::formatClaimCodeInput).orEmpty()) }
    var assign by remember(prefill, defaultAssign) { mutableStateOf(defaultAssign) }
    val cleanId = normalizeBridgeDeviceId(deviceId)
    val formatted = formatClaimCode(code)
    val nameOk = name.trim().length in 1..BRIDGE_NAME_MAX
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Claim bridge") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = deviceId, onValueChange = { deviceId = it.trim() }, label = { Text("Device ID (16 characters)") }, singleLine = true,
                    isError = deviceId.isNotEmpty() && cleanId == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(BRIDGE_NAME_MAX) }, label = { Text("Name") }, singleLine = true,
                )
                OutlinedTextField(
                    value = code, onValueChange = { code = formatClaimCodeInput(it) }, label = { Text("Claim code (XXXX-XXXX)") },
                    singleLine = true,
                    isError = code.isNotEmpty() && formatted == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                )
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Assign to this gate", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = assign, onCheckedChange = { assign = it })
                }
            }
        },
        confirmButton = {
            Button(
                enabled = cleanId != null && formatted != null && nameOk,
                onClick = { onClaim(cleanId!!, name.trim(), formatted!!, assign) },
            ) { Text("Claim") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// --- Bridge Admin sheet ---

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BridgeAdminSheet(
    gatePhone: String,
    bridge: BridgeDeviceInfo,
    api: DoorkingApi,
    serverUrl: String,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var status by remember(bridge.id) { mutableStateOf<BridgeAdminStatus?>(null) }
    var error by remember(bridge.id) { mutableStateOf<String?>(null) }
    var confirmRecover by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf(false) }
    var confirmReveal by remember { mutableStateOf(false) }
    var grant by remember { mutableStateOf<BridgeLocalAuthGrant?>(null) }
    var reveal by remember { mutableStateOf<BridgeLocalUserReveal?>(null) }
    var releases by remember { mutableStateOf<List<BridgeOtaRelease>>(emptyList()) }
    var ota by remember { mutableStateOf<BridgeOtaStatus?>(null) }
    var showLan by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var otaTarget by remember { mutableStateOf<BridgeOtaRelease?>(null) }
    // Admin operations need an online, non-revoked bridge that advertises the `admin` feature (`radio_at` for the modem).
    val features = bridge.features.orEmpty()
    val adminOk = bridge.online && bridge.state != "revoked" && "admin" in features
    val radioOk = adminOk && "radio_at" in features
    val otaBusy = ota?.state in OTA_ACTIVE_STATES

    suspend fun loadStatus() {
        bridgeCall({ error = it }) { api.getBridgeStatus(gatePhone, bridge.id) }?.let { status = it; error = null }
    }
    suspend fun loadOta() {
        ota = bridgeCall({}) { api.getBridgeOtaStatus(gatePhone, bridge.id) }?.ota
        releases = bridgeCall({}) { api.listBridgeOtaReleases(bridge.boardVariant) }?.releases.orEmpty()
    }

    LaunchedEffect(bridge.id) {
        if (adminOk) loadStatus()
        loadOta()
    }
    // Poll every 4 s while an OTA is in flight, backing off (up to 30 s) when the bridge is unreachable
    // mid-reboot, and refresh the status card once the update has succeeded.
    LaunchedEffect(bridge.id, ota?.state) {
        if (ota?.state == "succeeded") {
            loadStatus()
            return@LaunchedEffect
        }
        var wait = OTA_POLL_MS
        while (ota?.state in OTA_ACTIVE_STATES) {
            delay(wait)
            val next = bridgeCall({}) { api.getBridgeOtaStatus(gatePhone, bridge.id) }?.ota
            if (next != null) {
                ota = next
                wait = OTA_POLL_MS
            } else {
                wait = (wait * 2).coerceAtMost(OTA_POLL_MAX_MS)
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberExpandedModalSheetState()) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(bridge.name.ifBlank { bridge.id }, style = MaterialTheme.typography.titleLarge)
            error?.let { ErrorBanner(it) }

            Text("Status", style = MaterialTheme.typography.titleSmall)
            val st = status
            if (!adminOk && st == null) {
                Text(
                    if (!bridge.online) "The bridge is offline." else "This bridge does not support remote administration.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (st == null) {
                Text("Loading…", style = MaterialTheme.typography.bodySmall)
            } else {
                val lines = buildList {
                    add("Firmware ${st.firmware} · ${formatBoardVariant(st.boardVariant)}")
                    add("Uptime ${st.uptimeS / 3600}h ${(st.uptimeS % 3600) / 60}m · last reset ${st.resetReason.ifBlank { "unknown" }}")
                    add("Network ${st.network.link.ifBlank { "unknown" }} · ${st.network.ipv4.ifBlank { "no IP" }}")
                    // RC-26: the Ethernet board has no Wi-Fi radio, so never show Wi-Fi details for it.
                    if (st.boardVariant != BridgeBoardVariants.P4_ETH && !st.network.wifiSsid.isNullOrBlank()) {
                        add("Wi-Fi ${st.network.wifiSsid} (${st.network.wifiRssi ?: "?"} dBm)")
                    }
                    add("Server ${st.server.state.ifBlank { "unknown" }}")
                    add("Serial ${if (st.serial.ready) "ready" else "not ready"} @ ${st.serial.baud} baud")
                    add("Radio ${st.radio.state}")
                }
                lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = adminOk, onClick = { scope.launch { loadStatus() } }) { Text("Refresh") }
                OutlinedButton(enabled = radioOk && !busy, onClick = { confirmRecover = true }) { Text("Recover radio") }
                OutlinedButton(enabled = adminOk && !busy, onClick = { confirmRestart = true }) { Text("Restart") }
            }

            HorizontalDivider()
            Text("Local sign-in", style = MaterialTheme.typography.titleSmall)
            Text(
                "Create a one-time grant to change settings over the LAN, or reveal the offline break-glass login.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = adminOk && !busy, onClick = {
                    scope.launch {
                        busy = true
                        grant = bridgeCall({ error = it }) { api.createBridgeLocalAuthGrant(gatePhone, bridge.id) }
                        busy = false
                    }
                }) { Text("Local sign-in grant") }
                OutlinedButton(enabled = adminOk && !busy, onClick = { confirmReveal = true }) { Text("Reveal break-glass") }
            }
            grant?.let { g ->
                BubbleCard {
                    Text("Username: ${g.username}", style = MaterialTheme.typography.bodyMedium)
                    Text("Password: ${g.password}", style = MaterialTheme.typography.bodyMedium)
                    Text("Valid for ${g.ttlS}s, single use.", style = MaterialTheme.typography.bodySmall)
                }
            }
            reveal?.let { r ->
                BubbleCard {
                    Text("Username: ${r.username}", style = MaterialTheme.typography.bodyMedium)
                    Text("Password: ${r.password}", style = MaterialTheme.typography.bodyMedium)
                    Text("Offline break-glass login. Keep it private.", style = MaterialTheme.typography.bodySmall)
                }
            }

            HorizontalDivider()
            Text("Firmware update", style = MaterialTheme.typography.titleSmall)
            ota?.takeIf { it.state != "idle" }?.let { o ->
                Text(
                    "OTA ${o.state}${o.version?.let { " to $it" }.orEmpty()}${if (o.total > 0) " · ${o.percent}%" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (o.total > 0 && o.state == "downloading") {
                    LinearProgressIndicator(progress = { (o.percent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
                o.error?.let { ErrorBanner(it) }
            }
            if (releases.isEmpty()) {
                Text("No firmware releases imported for this board.", style = MaterialTheme.typography.bodySmall)
            }
            releases.forEach { rel ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("v${rel.version.removePrefix("v")}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(enabled = adminOk && !busy && !otaBusy, onClick = { otaTarget = rel }) { Text("Update Bridge") }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        val res = bridgeCall({ error = it }) {
                            api.importGithubBridgeOta(GithubBridgeOtaImportRequest(boardVariant = bridge.boardVariant))
                        }
                        if (res != null) {
                            onMessage(if (res.imported.isEmpty()) "Already up to date." else "Pulled ${res.imported.size} release(s) from GitHub.")
                            loadOta()
                        }
                        busy = false
                    }
                }) { Text("Pull from GitHub") }
                if (ota?.state in setOf("starting", "downloading", "verifying")) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            if (bridgeCall({ error = it }) { api.abortBridgeOta(gatePhone, bridge.id) } != null) loadOta()
                        }
                    }) {
                        Text("Abort update")
                    }
                }
            }

            HorizontalDivider()
            OutlinedButton(onClick = { showLan = true }, modifier = Modifier.fillMaxWidth()) { Text("Provision Bridge on LAN") }
            Box(Modifier.size(24.dp))
        }
    }

    if (confirmRecover) {
        ConfirmDialog("Recover radio?", "Resets the bridge's modem radio. Gate traffic pauses briefly.", "Recover", { confirmRecover = false }) {
            confirmRecover = false
            scope.launch {
                busy = true
                val r = bridgeCall({ error = it }) { api.recoverBridgeRadio(gatePhone, bridge.id) }
                busy = false
                if (r != null) {
                    onMessage(if (r.ok) "Radio recovered." else "Radio recovery did not complete.")
                    loadStatus()
                }
            }
        }
    }
    if (confirmRestart) {
        ConfirmDialog("Restart bridge?", "The bridge reboots and is offline for about a minute. You will be asked to confirm your identity.", "Restart", { confirmRestart = false }) {
            confirmRestart = false
            scope.launch {
                busy = true
                if (bridgeCall({ error = it }) { api.restartBridge(gatePhone, bridge.id) } != null) onMessage("Bridge is restarting.")
                busy = false
            }
        }
    }
    otaTarget?.let { rel ->
        ConfirmDialog(
            "Update bridge firmware?",
            "Installs v${rel.version.removePrefix("v")} on ${bridge.name.ifBlank { bridge.id }}. The bridge reboots and is offline for a few minutes. Keep it powered during the update.",
            "Update",
            { otaTarget = null },
        ) {
            otaTarget = null
            scope.launch {
                busy = true
                if (bridgeCall({ error = it }) { api.startBridgeOta(gatePhone, bridge.id, BridgeOtaStartRequest(rel.id)) } != null) {
                    onMessage("Bridge update started.")
                    loadOta()
                }
                busy = false
            }
        }
    }
    if (confirmReveal) {
        ConfirmDialog("Reveal break-glass login?", "Shows the offline login in plain text and is recorded in the bridge audit log.", "Reveal", { confirmReveal = false }) {
            confirmReveal = false
            scope.launch {
                busy = true
                reveal = bridgeCall({ error = it }) { api.revealBridgeLocalUser(gatePhone, bridge.id) }
                busy = false
            }
        }
    }
    if (showLan) {
        LanProvisionDialog(
            defaultServerUrl = serverUrl,
            initialHost = status?.network?.ipv4.orEmpty().takeIf(::isValidLanTarget).orEmpty(),
            prefillUsername = grant?.username ?: reveal?.username.orEmpty(),
            prefillPassword = grant?.password ?: reveal?.password.orEmpty(),
            onDismiss = { showLan = false },
            onUseForClaim = { _, _ -> showLan = false },
            onMessage = onMessage,
        )
    }
}

@Composable
private fun ConfirmDialog(title: String, body: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { Button(onClick = onConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// --- LAN provisioning (mDNS discovery + manual IPv4 / .local entry) ---

private data class DiscoveredBridge(val name: String, val host: String)

/**
 * Waits up to [RESOLVE_TIMEOUT_MS] for [info] to resolve through [NsdManager.registerServiceInfoCallback].
 * The callback is always unregistered (success, timeout or cancellation), so nothing leaks.
 */
private suspend fun resolveBridge(context: Context, nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
    val resolved = CompletableDeferred<NsdServiceInfo?>()
    val callback = object : NsdManager.ServiceInfoCallback {
        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) { resolved.complete(null) }
        override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
            if (serviceInfo.hostAddresses.isNotEmpty()) resolved.complete(serviceInfo)
        }
        override fun onServiceLost() = Unit
        override fun onServiceInfoCallbackUnregistered() = Unit
    }
    nsd.registerServiceInfoCallback(info, ContextCompat.getMainExecutor(context), callback)
    return try {
        withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolved.await() }
    } finally {
        runCatchingNonFatal { nsd.unregisterServiceInfoCallback(callback) }
    }
}

/**
 * Discovers `_dks-bridge._tcp` services until the calling coroutine is cancelled, resolving them one at a
 * time. Hosts come from the resolved service's `hostAddresses` (private IPv4 only), never a guessed name.
 */
private suspend fun discoverBridges(context: Context, onFound: (DiscoveredBridge) -> Unit) {
    val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    val pending = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onServiceFound(serviceInfo: NsdServiceInfo) { pending.trySend(serviceInfo) }
        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { pending.close() }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
    }
    nsd.discoverServices(BRIDGE_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    try {
        for (info in pending) {
            val resolved = runCatchingNonFatal { resolveBridge(context, nsd, info) }.getOrNull() ?: continue
            val host = resolved.hostAddresses
                .filterIsInstance<java.net.Inet4Address>()
                .firstNotNullOfOrNull { it.hostAddress?.takeIf(::isValidLanTarget) }
            if (host != null) onFound(DiscoveredBridge(resolved.serviceName, host))
        }
    } finally {
        runCatchingNonFatal { nsd.stopServiceDiscovery(listener) }
        pending.close()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanProvisionDialog(
    defaultServerUrl: String,
    onDismiss: () -> Unit,
    onUseForClaim: (deviceId: String, claimCode: String) -> Unit,
    onMessage: (String) -> Unit,
    initialHost: String = "",
    prefillUsername: String = "",
    prefillPassword: String = "",
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember { mutableStateListOf<DiscoveredBridge>() }
    var host by remember { mutableStateOf(initialHost) }
    var info by remember { mutableStateOf<BridgeProvisionInfo?>(null) }
    var serverUrl by remember { mutableStateOf(defaultServerUrl) }
    var username by remember(prefillUsername) { mutableStateOf(prefillUsername) }
    var password by remember(prefillPassword) { mutableStateOf(prefillPassword) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else permissionDenied = true
    }
    LaunchedEffect(Unit) {
        val needsPermission = Build.VERSION.SDK_INT >= ACCESS_LOCAL_NETWORK_MIN_SDK &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) else scanning = true
    }
    // Discovery lives exactly as long as `scanning` is true and this dialog is composed.
    LaunchedEffect(scanning) {
        if (!scanning) return@LaunchedEffect
        runCatchingNonFatal {
            discoverBridges(context) { b -> if (found.none { it.host == b.host }) found.add(b) }
        }.onFailure { scanning = false }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Provision Bridge on LAN") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Connect to a bridge on your local network. Wi-Fi credentials are never sent over plain LAN HTTP.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { ErrorBanner(it) }
                if (permissionDenied) {
                    Text(
                        "Local network access was denied, so bridges cannot be discovered automatically. Enter the bridge's IPv4 or .local address below, or allow Local network access in the app's settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (found.isEmpty()) {
                    Text(if (scanning) "Scanning for bridges…" else "Scan not started.", style = MaterialTheme.typography.bodySmall)
                }
                found.forEach { b ->
                    TextButton(onClick = { host = b.host }) { Text("${b.name} · ${b.host}") }
                }
                OutlinedTextField(
                    value = host, onValueChange = { host = it.trim() }, label = { Text("IPv4 or .local address") }, singleLine = true,
                    isError = host.isNotEmpty() && !isValidLanTarget(host),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                )
                Button(enabled = !busy && isValidLanTarget(host), onClick = {
                    scope.launch {
                        busy = true
                        error = null
                        info = bridgeCall({ error = it }) { BridgeLanClient(host).getInfo() }
                        busy = false
                    }
                }) { Text(if (busy) "Connecting…" else "Connect") }

                info?.let { i ->
                    HorizontalDivider()
                    Text("Device ${i.deviceId}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${formatBoardVariant(i.boardVariant)} · firmware ${i.firmware} · ${formatKeySource(i.keySource)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val serverUrlOk = isValidBridgeServerUrl(serverUrl)
                    val serverUrlField: @Composable () -> Unit = {
                        OutlinedTextField(
                            value = serverUrl, onValueChange = { serverUrl = it.trim() }, label = { Text("Server URL (wss://)") }, singleLine = true,
                            isError = serverUrl.isNotEmpty() && !serverUrlOk,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        )
                    }
                    val configureCmd = { buildJsonObject { put("op", "configure"); put("serverUrl", serverUrl) }.toString() }
                    if (!i.linked && i.claimCode != null) {
                        Text("Claim code ${i.claimCode}", style = MaterialTheme.typography.bodyMedium)
                        serverUrlField()
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled = !busy && serverUrlOk, onClick = {
                                scope.launch {
                                    busy = true
                                    if (bridgeCall({ error = it }) { BridgeLanClient(host).sendCommand(configureCmd()) } != null) {
                                        onMessage("Bridge server URL saved.")
                                    }
                                    busy = false
                                }
                            }) { Text("Save server URL") }
                            Button(onClick = { onUseForClaim(i.deviceId, i.claimCode!!) }) { Text("Use for claim") }
                        }
                    } else if (i.linked) {
                        Text(
                            "This bridge is linked, so changes need a Security 2 sign-in. Create a local sign-in grant (or reveal the break-glass login) in Bridge Admin and it is filled in here.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = username, onValueChange = { username = it.trim() }, label = { Text("Local username") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                        )
                        PasswordOutlinedField(value = password, onValueChange = { password = it }, label = "Local password")
                        serverUrlField()
                        OutlinedButton(enabled = !busy && serverUrlOk && username.isNotEmpty() && password.isNotEmpty(), onClick = {
                            scope.launch {
                                busy = true
                                error = null
                                val reply = bridgeCall({ error = it }) {
                                    BridgeLanClient(host).sendSec2Command(username, password, configureCmd())
                                }
                                if (reply != null) onMessage("Bridge server URL saved.")
                                busy = false
                            }
                        }) { Text(if (busy) "Saving…" else "Save server URL") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
