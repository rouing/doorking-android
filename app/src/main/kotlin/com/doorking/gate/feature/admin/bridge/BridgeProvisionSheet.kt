package com.doorking.gate.feature.admin.bridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BridgeBoardVariants
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.BridgeLanClient
import com.doorking.gate.core.network.BridgeLanOtaProgress
import com.doorking.gate.core.network.BridgeOtaRelease
import com.doorking.gate.core.network.BridgeProvisionInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.formatBoardVariant
import com.doorking.gate.core.network.formatClaimCode
import com.doorking.gate.core.network.formatKeySource
import com.doorking.gate.core.network.isValidBridgeServerUrl
import com.doorking.gate.core.network.isValidLanTarget
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import java.net.Inet4Address
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val BRIDGE_SERVICE_TYPE = "_dks-bridge._tcp."
private const val ACCESS_LOCAL_NETWORK_MIN_SDK = 37
private const val RESOLVE_TIMEOUT_MS = 4_000L

private enum class ProvisionCarrier(val label: String) {
    LAN("LAN"),
    BLUETOOTH("Bluetooth"),
}

private enum class LocalOtaSource(val label: String) {
    GITHUB("GitHub"),
    SERVER("Server"),
    LOCAL_FILE("Local .bin"),
}

private data class DiscoveredLanBridge(
    val name: String,
    val host: String,
)

private data class ProvisionConfigDraft(
    val serverUrl: String = "",
    val hostname: String = "",
    val ethUseStatic: Boolean = false,
    val ethIp: String = "",
    val ethNetmask: String = "",
    val ethGateway: String = "",
    val ethDns: String = "",
    val wifiSsid: String = "",
    val wifiPass: String = "",
    val wifiClear: Boolean = false,
) {
    fun toConfigureJson(wifiAllowed: Boolean): String = buildJsonObject {
        put("op", "configure")
        if (serverUrl.trim().isNotEmpty()) put("serverUrl", serverUrl.trim())
        if (hostname.trim().isNotEmpty()) put("hostname", hostname.trim())
        put("ethUseStatic", ethUseStatic)
        if (ethUseStatic) {
            if (ethIp.trim().isNotEmpty()) put("ethIp", ethIp.trim())
            if (ethNetmask.trim().isNotEmpty()) put("ethNetmask", ethNetmask.trim())
            if (ethGateway.trim().isNotEmpty()) put("ethGateway", ethGateway.trim())
            if (ethDns.trim().isNotEmpty()) put("ethDns", ethDns.trim())
        }
        if (wifiAllowed) {
            if (wifiClear) {
                put("wifiClear", true)
            } else if (wifiSsid.trim().isNotEmpty()) {
                put("wifiSsid", wifiSsid.trim())
                if (wifiPass.isNotEmpty()) put("wifiPass", wifiPass)
            }
        }
    }.toString()

    fun hasChangesComparedTo(info: BridgeProvisionInfo, wifiAllowed: Boolean): Boolean {
        val curServer = info.server?.url?.trim().orEmpty()
        if (curServer.isEmpty() || serverUrl.trim() != curServer) return true
        val curHost = info.network?.hostname?.trim().orEmpty()
        if (hostname.trim() != curHost) return true
        val curStatic = info.network?.ipv4Mode == "static"
        if (ethUseStatic != curStatic) return true
        if (ethUseStatic && (ethIp.isNotBlank() || ethNetmask.isNotBlank() || ethGateway.isNotBlank() || ethDns.isNotBlank())) {
            return true
        }
        if (wifiAllowed && (wifiClear || wifiSsid.isNotBlank() || wifiPass.isNotEmpty())) {
            return true
        }
        return false
    }
}

private fun makeProvisionDraft(info: BridgeProvisionInfo, defaultServerUrl: String): ProvisionConfigDraft =
    ProvisionConfigDraft(
        serverUrl = defaultServerUrl.trim().ifBlank { info.server?.url.orEmpty() },
        hostname = info.network?.hostname.orEmpty(),
        ethUseStatic = info.network?.ipv4Mode == "static",
    )

/**
 * Multi-carrier Serial Bridge provisioning sheet (`LAN` mDNS/IPv4 + `Bluetooth` BLE GATT +
 * Security 2 + 1-click Save & Claim + Local BLE/LAN OTA).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BridgeProvisionSheet(
    api: DoorkingApi,
    gatePhone: String?,
    defaultServerUrl: String,
    initialHost: String = "",
    prefillUsername: String = "",
    prefillPassword: String = "",
    defaultAssign: Boolean = false,
    onDismiss: () -> Unit,
    onClaimed: (bridge: BridgeDeviceInfo, assigned: Boolean) -> Unit,
    onUseForClaim: ((deviceId: String, claimCode: String) -> Unit)? = null,
    onMessage: (String) -> Unit,
) {
    var carrier by remember { mutableStateOf(ProvisionCarrier.LAN) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberExpandedModalSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Provision Bridge", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss) { Text("Close") }
            }

            PrimaryTabRow(
                selectedTabIndex = ProvisionCarrier.entries.indexOf(carrier),
            ) {
                ProvisionCarrier.entries.forEach { tab ->
                    Tab(
                        selected = carrier == tab,
                        onClick = { carrier = tab },
                        text = { Text(tab.label, maxLines = 1) },
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (carrier) {
                    ProvisionCarrier.LAN -> LanProvisionTab(
                        api = api,
                        gatePhone = gatePhone,
                        defaultServerUrl = defaultServerUrl,
                        initialHost = initialHost,
                        prefillUsername = prefillUsername,
                        prefillPassword = prefillPassword,
                        defaultAssign = defaultAssign,
                        onClaimed = onClaimed,
                        onUseForClaim = onUseForClaim,
                        onMessage = onMessage,
                    )
                    ProvisionCarrier.BLUETOOTH -> BleProvisionTab(
                        api = api,
                        gatePhone = gatePhone,
                        defaultServerUrl = defaultServerUrl,
                        prefillUsername = prefillUsername,
                        prefillPassword = prefillPassword,
                        defaultAssign = defaultAssign,
                        onClaimed = onClaimed,
                        onUseForClaim = onUseForClaim,
                        onMessage = onMessage,
                    )
                }
                Box(Modifier.size(20.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanProvisionTab(
    api: DoorkingApi,
    gatePhone: String?,
    defaultServerUrl: String,
    initialHost: String,
    prefillUsername: String,
    prefillPassword: String,
    defaultAssign: Boolean,
    onClaimed: (BridgeDeviceInfo, Boolean) -> Unit,
    onUseForClaim: ((String, String) -> Unit)?,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember { mutableStateListOf<DiscoveredLanBridge>() }
    var host by remember(initialHost) { mutableStateOf(initialHost) }
    var scanning by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }

    var info by remember { mutableStateOf<BridgeProvisionInfo?>(null) }
    var sec2Unlocked by remember { mutableStateOf(false) }
    var sec2User by remember(prefillUsername) { mutableStateOf(prefillUsername) }
    var sec2Pass by remember(prefillPassword) { mutableStateOf(prefillPassword) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<BridgeFeedback?>(null) }
    var otaJob by remember { mutableStateOf<Job?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else permissionDenied = true
    }

    LaunchedEffect(Unit) {
        val needsPerm = Build.VERSION.SDK_INT >= ACCESS_LOCAL_NETWORK_MIN_SDK &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        if (needsPerm) {
            permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            scanning = true
        }
    }

    LaunchedEffect(scanning) {
        if (!scanning) return@LaunchedEffect
        runCatchingNonFatal {
            discoverLanBridges(context) { b ->
                if (found.none { it.host == b.host }) found.add(b)
            }
        }.onFailure {
            scanning = false
        }
    }

    DisposableEffect(Unit) {
        onDispose { otaJob?.cancel() }
    }

    Text(
        text = "Connect to a bridge on your local network. Unlinked bridges never receive Wi-Fi credentials over plain LAN HTTP.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (permissionDenied) {
        BridgeBanner(
            severity = BridgeFeedbackSeverity.WARNING,
            text = "Local network access was denied, so bridges cannot be discovered automatically. Enter the bridge's IPv4 or .local address below.",
        )
    } else if (found.isEmpty()) {
        Text(
            text = if (scanning) "Scanning local network for bridges…" else "Scan not started.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            found.forEach { b ->
                OutlinedButton(onClick = { host = b.host }) {
                    Text("${b.name} · ${b.host}")
                }
            }
        }
    }

    OutlinedTextField(
        value = host,
        onValueChange = { host = it.trim() },
        label = { Text("IPv4 or .local address") },
        singleLine = true,
        enabled = !busy,
        isError = host.isNotEmpty() && !isValidLanTarget(host),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            enabled = !busy && isValidLanTarget(host),
            onClick = {
                scope.launch {
                    busy = true
                    feedback = null
                    sec2Unlocked = false
                    runCatchingNonFatal {
                        BridgeLanClient(host).getInfo()
                    }.onSuccess { loaded ->
                        info = loaded
                    }.onFailure { err ->
                        feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(err))
                    }
                    busy = false
                }
            },
        ) {
            Text(if (busy) "Connecting…" else if (info == null) "Connect" else "Reconnect")
        }

        if (info != null) {
            OutlinedButton(
                enabled = !busy && isValidLanTarget(host),
                onClick = {
                    scope.launch {
                        busy = true
                        feedback = null
                        runCatchingNonFatal { BridgeLanClient(host).getInfo() }
                            .onSuccess { info = it }
                            .onFailure { err ->
                                feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(err))
                            }
                        busy = false
                    }
                },
            ) { Text("Refresh info") }

            if (info?.features.orEmpty().contains("identify_led")) {
                val canBlink = info?.sec2Required != true || sec2Unlocked
                OutlinedButton(
                    enabled = !busy && canBlink,
                    onClick = {
                        scope.launch {
                            busy = true
                            feedback = null
                            val cmd = """{"op":"identify"}"""
                            runCatchingNonFatal {
                                if (info?.sec2Required == true) {
                                    BridgeLanClient(host).sendSec2Command(sec2User.trim(), sec2Pass, cmd)
                                } else {
                                    BridgeLanClient(host).sendCommand(cmd)
                                }
                            }.onSuccess {
                                feedback = BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Identify LED blink sent over LAN.")
                            }.onFailure { err ->
                                feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(err))
                            }
                            busy = false
                        }
                    },
                ) { Text("Blink") }
            }

            TextButton(
                enabled = !busy,
                onClick = {
                    info = null
                    sec2Unlocked = false
                    feedback = null
                },
            ) { Text("Disconnect") }
        }
    }

    feedback?.let { BridgeFeedbackBanner(it) }

    val activeInfo = info
    if (activeInfo != null) {
        val lanWifiAllowed = activeInfo.boardVariant != BridgeBoardVariants.P4_ETH &&
            "wifi" in activeInfo.features &&
            activeInfo.sec2Required

        ProvisionInfoAndControls(
            info = activeInfo,
            api = api,
            gatePhone = gatePhone,
            defaultServerUrl = defaultServerUrl,
            defaultAssign = defaultAssign,
            wifiAllowed = lanWifiAllowed,
            wifiUnavailableNote = if (activeInfo.boardVariant != BridgeBoardVariants.P4_ETH &&
                "wifi" in activeInfo.features &&
                !activeInfo.sec2Required
            ) {
                "Wi-Fi credentials are never sent over plain LAN HTTP. Use the Bluetooth tab to configure Wi-Fi on an unlinked bridge."
            } else {
                null
            },
            otaSupported = true,
            sec2Unlocked = sec2Unlocked,
            sec2Username = sec2User,
            sec2Password = sec2Pass,
            onSec2UsernameChange = { sec2User = it },
            onSec2PasswordChange = { sec2Pass = it },
            onUnlockSec2 = {
                if (sec2User.isBlank() || sec2Pass.isEmpty()) return@ProvisionInfoAndControls
                scope.launch {
                    busy = true
                    feedback = null
                    // Verify credentials against `info` over Sec2 so invalid secrets fail immediately.
                    runCatchingNonFatal {
                        BridgeLanClient(host).sendSec2Command(sec2User.trim(), sec2Pass, """{"op":"info"}""")
                    }.onSuccess { reply ->
                        info = BridgeLanClient.parseInfo(reply)
                        sec2Unlocked = true
                        feedback = BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Security 2 unlocked over LAN.")
                    }.onFailure { err ->
                        feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(err))
                    }
                    busy = false
                }
            },
            busy = busy,
            setBusy = { busy = it },
            setFeedback = { feedback = it },
            onConfigure = { payloadJson ->
                val reply: JsonObject = if (activeInfo.sec2Required) {
                    BridgeLanClient(host).sendSec2Command(sec2User.trim(), sec2Pass, payloadJson)
                } else {
                    BridgeLanClient(host).sendCommand(payloadJson)
                }
                (reply["restart"] as? JsonPrimitive)?.booleanOrNull == true
            },
            onFlashLocalOta = { bytes, variant, onProgress ->
                BridgeLanClient(host).flashLanOta(
                    bytes = bytes,
                    boardVariant = variant,
                    info = activeInfo,
                    username = sec2User.trim().takeIf { activeInfo.sec2Required },
                    password = sec2Pass.takeIf { activeInfo.sec2Required },
                    onProgress = onProgress,
                )
            },
            onStartOtaJob = { block ->
                otaJob?.cancel()
                val job = scope.launch { block() }
                otaJob = job
                job
            },
            onAbortLocalOta = {
                otaJob?.cancel()
            },
            onClaimed = onClaimed,
            onUseForClaim = onUseForClaim,
            onMessage = onMessage,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BleProvisionTab(
    api: DoorkingApi,
    gatePhone: String?,
    defaultServerUrl: String,
    prefillUsername: String,
    prefillPassword: String,
    defaultAssign: Boolean,
    onClaimed: (BridgeDeviceInfo, Boolean) -> Unit,
    onUseForClaim: ((String, String) -> Unit)?,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasPermissions by remember { mutableStateOf(hasBridgeBlePermissions(context)) }
    var permissionDenied by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var discovered by remember { mutableStateOf<List<DiscoveredBleBridge>>(emptyList()) }
    var session by remember { mutableStateOf<AndroidBridgeBleSession?>(null) }
    var info by remember { mutableStateOf<BridgeProvisionInfo?>(null) }
    var sec2Unlocked by remember { mutableStateOf(false) }
    var sec2User by remember(prefillUsername) { mutableStateOf(prefillUsername) }
    var sec2Pass by remember(prefillPassword) { mutableStateOf(prefillPassword) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<BridgeFeedback?>(null) }
    var otaJob by remember { mutableStateOf<Job?>(null) }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val allGranted = requiredBridgeBlePermissions().all { perm -> grants[perm] == true }
        hasPermissions = allGranted
        permissionDenied = !allGranted
        if (allGranted) scanning = true
    }

    LaunchedEffect(scanning, hasPermissions) {
        if (!scanning || !hasPermissions) return@LaunchedEffect
        runCatchingNonFatal {
            scanForBridgeDevices(context).collect { list ->
                discovered = list
            }
        }.onFailure { err ->
            scanning = false
            feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, err.message ?: "Bluetooth scan failed.")
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            otaJob?.cancel()
            val active = session
            session = null
            if (active != null) {
                scope.launch { active.close() }
            }
        }
    }

    Text(
        text = "Connect directly to an ESP32-P4 Wi-Fi 6 / Nano bridge over Bluetooth LE to set Wi-Fi, Ethernet, Server URL, or flash local OTA.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (!isBleHardwareSupported(context)) {
        BridgeBanner(BridgeFeedbackSeverity.WARNING, "This device does not support Bluetooth Low Energy.")
        return
    }

    if (permissionDenied) {
        BridgeBanner(BridgeFeedbackSeverity.ERROR, blePermissionDeniedGuidance())
    } else if (!hasPermissions) {
        Button(
            onClick = {
                blePermissionLauncher.launch(requiredBridgeBlePermissions().toTypedArray())
            },
        ) { Text("Allow Nearby devices (Bluetooth)") }
    } else if (!isBluetoothEnabled(context)) {
        BridgeBanner(BridgeFeedbackSeverity.WARNING, "Turn on Bluetooth to scan for nearby Serial Bridges.")
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (session == null) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        feedback = null
                        scanning = !scanning
                    },
                ) { Text(if (scanning) "Stop scan" else "Scan Bluetooth") }
            } else {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            runCatchingNonFatal {
                                val next = session?.readInfo()
                                if (next != null) info = next
                            }.onFailure { err ->
                                feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, err.message ?: "Refresh failed.")
                            }
                            busy = false
                        }
                    },
                ) { Text("Refresh info") }

                if (info?.features.orEmpty().contains("identify_led")) {
                    val canBlink = info?.sec2Required != true || sec2Unlocked
                    OutlinedButton(
                        enabled = !busy && canBlink,
                        onClick = {
                            scope.launch {
                                busy = true
                                runCatchingNonFatal { session?.identify() }
                                    .onSuccess {
                                        feedback = BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Identify LED blink sent over Bluetooth.")
                                    }
                                    .onFailure { err ->
                                        feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, err.message ?: "Identify failed.")
                                    }
                                busy = false
                            }
                        },
                    ) { Text("Blink") }
                }

                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            otaJob?.cancel()
                            session?.close()
                            session = null
                            info = null
                            sec2Unlocked = false
                            feedback = null
                        }
                    },
                ) { Text("Disconnect") }
            }
        }

        if (session == null && scanning) {
            Text(
                text = if (discovered.isEmpty()) "Scanning for DKS-Bridge-* devices…" else "Select a bridge to connect:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (session == null) {
            discovered.forEach { dev ->
                BubbleCard(
                    onClick = {
                        if (busy) return@BubbleCard
                        scope.launch {
                            scanning = false
                            busy = true
                            feedback = null
                            sec2Unlocked = false
                            runCatchingNonFatal {
                                AndroidBridgeBleSession.connect(context, dev.device)
                            }.onSuccess { connected ->
                                session = connected
                                info = connected.info
                            }.onFailure { err ->
                                feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, err.message ?: "Bluetooth connection failed.")
                            }
                            busy = false
                        }
                    },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${dev.address} · ${dev.rssi} dBm",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StatusPill("Connect", tone = PillTone.Primary)
                    }
                }
            }
        }
    }

    feedback?.let { BridgeFeedbackBanner(it) }

    val activeSession = session
    val activeInfo = info
    if (activeSession != null && activeInfo != null) {
        val bleWifiAllowed = activeInfo.boardVariant != BridgeBoardVariants.P4_ETH && "wifi" in activeInfo.features
        ProvisionInfoAndControls(
            info = activeInfo,
            api = api,
            gatePhone = gatePhone,
            defaultServerUrl = defaultServerUrl,
            defaultAssign = defaultAssign,
            wifiAllowed = bleWifiAllowed,
            wifiUnavailableNote = null,
            otaSupported = activeSession.hasOtaCharacteristic,
            otaUnsupportedReason = if (!activeSession.hasOtaCharacteristic) {
                "This bridge firmware does not advertise the BLE OTA characteristic (d9a40003)."
            } else {
                null
            },
            sec2Unlocked = sec2Unlocked,
            sec2Username = sec2User,
            sec2Password = sec2Pass,
            onSec2UsernameChange = { sec2User = it },
            onSec2PasswordChange = { sec2Pass = it },
            onUnlockSec2 = {
                if (sec2User.isBlank() || sec2Pass.isEmpty()) return@ProvisionInfoAndControls
                scope.launch {
                    busy = true
                    feedback = null
                    runCatchingNonFatal {
                        activeSession.authenticateSec2(sec2User.trim(), sec2Pass)
                        activeSession.readInfo()
                    }.onSuccess { refreshed ->
                        info = refreshed
                        sec2Unlocked = true
                        feedback = BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Security 2 session unlocked over Bluetooth.")
                    }.onFailure { err ->
                        feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, err.message ?: "Security 2 sign-in failed.")
                    }
                    busy = false
                }
            },
            busy = busy,
            setBusy = { busy = it },
            setFeedback = { feedback = it },
            onConfigure = { payloadJson ->
                val reply = activeSession.configure(payloadJson)
                (reply["restart"] as? JsonPrimitive)?.booleanOrNull == true
            },
            onFlashLocalOta = { bytes, variant, onProgress ->
                activeSession.flashOta(bytes, variant, onProgress)
            },
            onStartOtaJob = { block ->
                otaJob?.cancel()
                val job = scope.launch { block() }
                otaJob = job
                job
            },
            onAbortLocalOta = {
                otaJob?.cancel()
                scope.launch { activeSession.abortOta() }
            },
            onClaimed = onClaimed,
            onUseForClaim = onUseForClaim,
            onMessage = onMessage,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProvisionInfoAndControls(
    info: BridgeProvisionInfo,
    api: DoorkingApi,
    gatePhone: String?,
    defaultServerUrl: String,
    defaultAssign: Boolean,
    wifiAllowed: Boolean,
    wifiUnavailableNote: String?,
    otaSupported: Boolean,
    otaUnsupportedReason: String? = null,
    sec2Unlocked: Boolean,
    sec2Username: String,
    sec2Password: String,
    onSec2UsernameChange: (String) -> Unit,
    onSec2PasswordChange: (String) -> Unit,
    onUnlockSec2: () -> Unit,
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    setFeedback: (BridgeFeedback?) -> Unit,
    onConfigure: suspend (String) -> Boolean,
    onFlashLocalOta: suspend (ByteArray, String, (BridgeLanOtaProgress) -> Unit) -> Unit,
    onStartOtaJob: (suspend () -> Unit) -> Job,
    onAbortLocalOta: () -> Unit,
    onClaimed: (BridgeDeviceInfo, Boolean) -> Unit,
    onUseForClaim: ((String, String) -> Unit)?,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    BubbleCard {
        Text(
            text = info.deviceId,
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
            ),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusPill(formatBoardVariant(info.boardVariant), tone = PillTone.Neutral)
            StatusPill(formatKeySource(info.keySource), tone = PillTone.Neutral)
            StatusPill(if (info.linked) "Linked" else "Unlinked", tone = if (info.linked) PillTone.Success else PillTone.Neutral)
            StatusPill(
                if (info.serialReady) "Serial ready" else "Serial not ready",
                tone = if (info.serialReady) PillTone.Success else PillTone.Warning,
            )
        }
        val netLine = info.network?.let { "Network: ${it.link} (${it.ipv4Mode})${if (it.hostname.isNotBlank()) " · ${it.hostname}" else ""}" }
        val srvLine = info.server?.let { "Server: ${it.stage} (${it.state})" }
        Text(
            text = listOfNotNull(
                "Firmware ${info.firmware.ifBlank { "unknown" }}",
                info.chipRev.takeIf { it.isNotBlank() }?.let { "Chip rev $it" },
                netLine,
                srvLine,
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!info.linked && !info.claimCode.isNullOrBlank()) {
            Text(
                text = "Claim code: ${info.claimCode}",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
            )
        }
    }

    if (info.sec2Required && !sec2Unlocked) {
        BubbleCard {
            Text("Local Security 2 Sign-In", style = MaterialTheme.typography.titleSmall)
            Text(
                "This bridge is linked. Enter a one-time local sign-in grant or offline break-glass credential to unlock settings and local OTA.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = sec2Username,
                onValueChange = { onSec2UsernameChange(it.trim()) },
                label = { Text("Local username") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            PasswordOutlinedField(
                value = sec2Password,
                onValueChange = onSec2PasswordChange,
                label = "Local password",
                enabled = !busy,
            )
            Button(
                enabled = !busy && sec2Username.isNotBlank() && sec2Password.isNotEmpty(),
                onClick = onUnlockSec2,
            ) {
                Text("Unlock with Security 2")
            }
        }
        return
    }

    var draft by remember(info.deviceId, info.firmware, info.server?.url, info.network?.hostname, info.network?.ipv4Mode) {
        mutableStateOf(makeProvisionDraft(info, defaultServerUrl))
    }
    var lastSavedPayload by remember(info.deviceId) { mutableStateOf<String?>(null) }
    var claimName by remember(info.deviceId, gatePhone) {
        mutableStateOf(if (!gatePhone.isNullOrBlank()) "Bridge $gatePhone" else "Main Gate Bridge")
    }
    var claimCode by remember(info.deviceId, info.claimCode) {
        mutableStateOf(info.claimCode?.let(::formatClaimCodeInput).orEmpty())
    }
    var assign by remember(info.deviceId, defaultAssign) { mutableStateOf(defaultAssign) }

    val serverUrlValid = isValidBridgeServerUrl(draft.serverUrl)
    val currentPayload = draft.toConfigureJson(wifiAllowed)
    val needsConfigure = (lastSavedPayload == null || lastSavedPayload != currentPayload) &&
        draft.hasChangesComparedTo(info, wifiAllowed)

    BubbleCard {
        Text("Bridge Settings", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = draft.serverUrl,
            onValueChange = { draft = draft.copy(serverUrl = it.trim()) },
            label = { Text("Server WebSocket URL (wss://)") },
            enabled = !busy,
            isError = draft.serverUrl.isNotEmpty() && !serverUrlValid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.hostname,
            onValueChange = { draft = draft.copy(hostname = it.trim()) },
            label = { Text("Hostname") },
            placeholder = { Text("dks-bridge-01") },
            enabled = !busy,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = draft.ethUseStatic,
                enabled = !busy,
                onCheckedChange = { draft = draft.copy(ethUseStatic = it) },
            )
            Text("Use static IPv4 on Ethernet", style = MaterialTheme.typography.bodyMedium)
        }

        if (draft.ethUseStatic) {
            OutlinedTextField(
                value = draft.ethIp,
                onValueChange = { draft = draft.copy(ethIp = it.trim()) },
                label = { Text("Static IP") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.ethNetmask,
                onValueChange = { draft = draft.copy(ethNetmask = it.trim()) },
                label = { Text("Netmask") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.ethGateway,
                onValueChange = { draft = draft.copy(ethGateway = it.trim()) },
                label = { Text("Gateway") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.ethDns,
                onValueChange = { draft = draft.copy(ethDns = it.trim()) },
                label = { Text("DNS") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (wifiAllowed) {
            HorizontalDivider()
            Text("Wi-Fi", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = draft.wifiSsid,
                onValueChange = { draft = draft.copy(wifiSsid = it) },
                label = { Text("Wi-Fi SSID") },
                enabled = !busy && !draft.wifiClear,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            PasswordOutlinedField(
                value = draft.wifiPass,
                onValueChange = { draft = draft.copy(wifiPass = it) },
                label = "Wi-Fi password",
                enabled = !busy && !draft.wifiClear,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = draft.wifiClear,
                    enabled = !busy,
                    onCheckedChange = { draft = draft.copy(wifiClear = it) },
                )
                Text("Clear saved Wi-Fi credentials", style = MaterialTheme.typography.bodyMedium)
            }
        } else if (wifiUnavailableNote != null) {
            Text(
                text = wifiUnavailableNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Button(
            enabled = !busy && serverUrlValid,
            onClick = {
                scope.launch {
                    setBusy(true)
                    setFeedback(null)
                    runCatchingNonFatal {
                        onConfigure(currentPayload)
                    }.onSuccess { restarted ->
                        lastSavedPayload = currentPayload
                        val msg = if (restarted) {
                            "Saved bridge settings. The bridge is restarting to apply changes."
                        } else {
                            "Saved bridge settings."
                        }
                        setFeedback(BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, msg))
                        onMessage(msg)
                    }.onFailure { err ->
                        setFeedback(BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(err)))
                    }
                    setBusy(false)
                }
            },
        ) { Text("Save bridge settings") }
    }

    if (!info.linked) {
        HorizontalDivider()
        BubbleCard {
            Text("One-click claim to this gate", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = claimName,
                onValueChange = { claimName = it.take(BRIDGE_NAME_MAX) },
                label = { Text("Bridge name") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = claimCode,
                onValueChange = { claimCode = formatClaimCodeInput(it) },
                label = { Text("Claim code (XXXX-XXXX)") },
                enabled = !busy,
                isError = claimCode.isNotEmpty() && formatClaimCode(claimCode) == null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (gatePhone != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Assign to this gate", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = assign, enabled = !busy, onCheckedChange = { assign = it })
                }
                Button(
                    enabled = !busy && claimName.isNotBlank() && formatClaimCode(claimCode) != null && (!needsConfigure || serverUrlValid),
                    onClick = {
                        scope.launch {
                            setBusy(true)
                            setFeedback(null)
                            val controller = BridgeSaveAndClaimController(api)
                            runCatchingNonFatal {
                                controller.saveAndClaim(
                                    gatePhone = gatePhone,
                                    deviceId = info.deviceId,
                                    name = claimName,
                                    claimCode = claimCode,
                                    assign = assign,
                                    needsConfigure = needsConfigure,
                                    onConfigure = {
                                        onConfigure(currentPayload)
                                        lastSavedPayload = currentPayload
                                    },
                                    onProgressText = { text ->
                                        setFeedback(BridgeFeedback(BridgeFeedbackSeverity.INFO, text))
                                    },
                                )
                            }.onSuccess { res ->
                                when (res) {
                                    is SaveAndClaimResult.Claimed -> {
                                        val msg = if (res.assigned) {
                                            "Registered bridge \"${res.bridge.name}\" and switched gate to Serial Bridge."
                                        } else {
                                            "Registered bridge \"${res.bridge.name}\"."
                                        }
                                        setFeedback(BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, msg))
                                        onMessage(msg)
                                        onClaimed(res.bridge, res.assigned)
                                    }
                                    SaveAndClaimResult.AlreadyRegistered -> {
                                        setFeedback(
                                            BridgeFeedback(BridgeFeedbackSeverity.WARNING, "This bridge is already registered to a gate."),
                                        )
                                    }
                                    is SaveAndClaimResult.Timeout -> {
                                        setFeedback(
                                            BridgeFeedback(
                                                BridgeFeedbackSeverity.WARNING,
                                                "Bridge did not connect to the server within ${res.maxWaitSec}s — check Wi-Fi/Ethernet and tap Save & Claim again once it's online.",
                                            ),
                                        )
                                    }
                                }
                            }.onFailure { err ->
                                setFeedback(BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(err)))
                            }
                            setBusy(false)
                        }
                    },
                ) {
                    Text(if (needsConfigure) "Save & Claim" else "Claim bridge")
                }
            } else if (onUseForClaim != null) {
                Button(
                    enabled = formatClaimCode(claimCode) != null,
                    onClick = { onUseForClaim(info.deviceId, formatClaimCode(claimCode)!!) },
                ) { Text("Use for claim") }
            }
        }
    }

    // Local OTA section (BLE GATT or LAN HTTP)
    HorizontalDivider()
    LocalOtaSection(
        info = info,
        api = api,
        gatePhone = gatePhone,
        otaSupported = otaSupported,
        otaUnsupportedReason = otaUnsupportedReason,
        busy = busy,
        setBusy = setBusy,
        setFeedback = setFeedback,
        onFlashLocalOta = onFlashLocalOta,
        onStartOtaJob = onStartOtaJob,
        onAbortLocalOta = onAbortLocalOta,
        context = context,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalOtaSection(
    info: BridgeProvisionInfo,
    api: DoorkingApi,
    gatePhone: String?,
    otaSupported: Boolean,
    otaUnsupportedReason: String?,
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    setFeedback: (BridgeFeedback?) -> Unit,
    onFlashLocalOta: suspend (ByteArray, String, (BridgeLanOtaProgress) -> Unit) -> Unit,
    onStartOtaJob: (suspend () -> Unit) -> Job,
    onAbortLocalOta: () -> Unit,
    context: Context,
) {
    var source by remember { mutableStateOf(if (gatePhone != null) LocalOtaSource.GITHUB else LocalOtaSource.LOCAL_FILE) }
    var serverReleases by remember(info.boardVariant) { mutableStateOf<List<BridgeOtaRelease>>(emptyList()) }
    var selectedReleaseId by remember(info.boardVariant) { mutableStateOf("") }
    var localUri by remember { mutableStateOf<Uri?>(null) }
    var localName by remember { mutableStateOf("") }
    var otaBusy by remember { mutableStateOf(false) }
    var otaStage by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<BridgeLanOtaProgress?>(null) }

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            localUri = uri
            localName = uri.lastPathSegment?.substringAfterLast('/') ?: "firmware.bin"
        }
    }

    LaunchedEffect(source, info.boardVariant) {
        if (source == LocalOtaSource.SERVER && serverReleases.isEmpty()) {
            val loaded = runCatchingNonFatal {
                api.listBridgeOtaReleases(info.boardVariant).releases
            }.getOrNull().orEmpty()
            serverReleases = loaded
            if (selectedReleaseId.isEmpty() && loaded.isNotEmpty()) {
                selectedReleaseId = loaded.first().id
            }
        }
    }

    BubbleCard {
        Text("Local Firmware Update (OTA)", style = MaterialTheme.typography.titleSmall)
        if (!otaSupported) {
            BridgeBanner(
                severity = BridgeFeedbackSeverity.INFO,
                text = otaUnsupportedReason ?: "Local OTA is unavailable on this bridge.",
            )
            return@BubbleCard
        }

        val availableSources = remember(gatePhone) {
            if (gatePhone != null) LocalOtaSource.entries else listOf(LocalOtaSource.LOCAL_FILE)
        }
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            availableSources.forEachIndexed { idx, opt ->
                SegmentedButton(
                    selected = source == opt,
                    enabled = !otaBusy && !busy,
                    onClick = { source = opt },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = availableSources.size),
                    label = { Text(opt.label, maxLines = 1) },
                )
            }
        }

        when (source) {
            LocalOtaSource.GITHUB -> {
                Text(
                    "Downloads the latest GitHub firmware for ${formatBoardVariant(info.boardVariant)} and flashes it directly to the bridge.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LocalOtaSource.SERVER -> {
                if (serverReleases.isEmpty()) {
                    Text(
                        "No server firmware releases found for ${formatBoardVariant(info.boardVariant)}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val selected = serverReleases.firstOrNull { it.id == selectedReleaseId } ?: serverReleases.first()
                    BridgeDropdownField(
                        label = "Server release",
                        selectedLabel = "v${normalizeFirmwareVersion(selected.version)} (${formatByteSize(selected.sizeBytes)})",
                        options = serverReleases,
                        optionLabel = { "v${normalizeFirmwareVersion(it.version)} · ${formatByteSize(it.sizeBytes)}" },
                        enabled = !otaBusy && !busy,
                        onSelect = { selectedReleaseId = it.id },
                    )
                }
            }
            LocalOtaSource.LOCAL_FILE -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !otaBusy && !busy,
                        onClick = { filePickerLauncher.launch(arrayOf("application/octet-stream", "*/*")) },
                    ) { Text(if (localUri == null) "Choose .bin file" else "Change .bin file") }
                    if (localName.isNotEmpty()) {
                        StatusPill(localName, tone = PillTone.Neutral)
                    }
                }
            }
        }

        if (otaStage.isNotEmpty()) {
            Text(otaStage, style = MaterialTheme.typography.bodySmall)
        }
        progress?.let { p ->
            LinearProgressIndicator(
                progress = { (p.percent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "${p.percent}% · ${formatByteSize(p.bytes)} / ${formatByteSize(p.total)} · ${"%.1f".format(p.kbps)} KB/s",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        val canStart = !otaBusy && !busy && when (source) {
            LocalOtaSource.GITHUB -> gatePhone != null
            LocalOtaSource.SERVER -> gatePhone != null && selectedReleaseId.isNotBlank()
            LocalOtaSource.LOCAL_FILE -> localUri != null
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                enabled = canStart,
                onClick = {
                    onStartOtaJob {
                        otaBusy = true
                        setBusy(true)
                        progress = null
                        setFeedback(null)
                        try {
                            val (bytes, label) = when (source) {
                                LocalOtaSource.GITHUB -> {
                                    otaStage = "Downloading firmware from GitHub…"
                                    val dl = withContext(Dispatchers.IO) {
                                        downloadBridgeAppBinary(api, gatePhone!!, info.boardVariant)
                                    }
                                    dl.bytes to (if (dl.version.isNotBlank()) "${dl.filename} (${dl.version})" else dl.filename)
                                }
                                LocalOtaSource.SERVER -> {
                                    otaStage = "Downloading server firmware…"
                                    val dl = withContext(Dispatchers.IO) {
                                        downloadBridgeAppBinary(
                                            api = api,
                                            gatePhone = gatePhone!!,
                                            boardVariant = info.boardVariant,
                                            releaseId = selectedReleaseId,
                                        )
                                    }
                                    dl.bytes to (if (dl.version.isNotBlank()) "${dl.filename} (${dl.version})" else dl.filename)
                                }
                                LocalOtaSource.LOCAL_FILE -> {
                                    otaStage = "Reading local firmware file…"
                                    val loaded = withContext(Dispatchers.IO) {
                                        context.contentResolver.openInputStream(localUri!!)?.use { it.readBytes() }
                                            ?: ByteArray(0)
                                    }
                                    if (loaded.isEmpty()) error("Could not read firmware file.")
                                    loaded to localName
                                }
                            }
                            otaStage = "Flashing $label…"
                            onFlashLocalOta(bytes, info.boardVariant) { p ->
                                progress = p
                            }
                            otaStage = "Complete — bridge is restarting with new firmware."
                            setFeedback(
                                BridgeFeedback(
                                    BridgeFeedbackSeverity.SUCCESS,
                                    "Local firmware update ($label) installed. The bridge is restarting.",
                                ),
                            )
                        } catch (ce: CancellationException) {
                            otaStage = "Aborted."
                            setFeedback(BridgeFeedback(BridgeFeedbackSeverity.INFO, "Local firmware update aborted."))
                            throw ce
                        } catch (t: Throwable) {
                            otaStage = ""
                            setFeedback(BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(t)))
                        } finally {
                            otaBusy = false
                            setBusy(false)
                        }
                    }
                },
            ) {
                Text(if (otaBusy) "Flashing…" else "Flash OTA")
            }

            if (otaBusy) {
                OutlinedButton(
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = onAbortLocalOta,
                ) { Text("Abort") }
            }
        }
    }
}

private suspend fun resolveLanBridge(context: Context, nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
    val resolved = CompletableDeferred<NsdServiceInfo?>()
    val callback = object : NsdManager.ServiceInfoCallback {
        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
            resolved.complete(null)
        }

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

private suspend fun discoverLanBridges(context: Context, onFound: (DiscoveredLanBridge) -> Unit) {
    val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    val pending = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            pending.trySend(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            pending.close()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
    }
    nsd.discoverServices(BRIDGE_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    try {
        for (info in pending) {
            val resolved = runCatchingNonFatal { resolveLanBridge(context, nsd, info) }.getOrNull() ?: continue
            val host = resolved.hostAddresses
                .filterIsInstance<Inet4Address>()
                .firstNotNullOfOrNull { it.hostAddress?.takeIf(::isValidLanTarget) }
            if (host != null) onFound(DiscoveredLanBridge(resolved.serviceName, host))
        }
    } finally {
        runCatchingNonFatal { nsd.stopServiceDiscovery(listener) }
        pending.close()
    }
}
