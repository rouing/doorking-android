package com.doorking.gate.feature.admin.bridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Network
import android.net.Uri
import android.net.nsd.DiscoveryRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresExtension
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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BridgeBoardVariants
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.BridgeLanOtaProgress
import com.doorking.gate.core.network.BridgeOtaRelease
import com.doorking.gate.core.network.BridgeProvisionInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.MAX_BRIDGE_FIRMWARE_BYTES
import com.doorking.gate.core.network.formatBoardVariant
import com.doorking.gate.core.network.formatClaimCode
import com.doorking.gate.core.network.formatKeySource
import com.doorking.gate.core.network.isValidBridgeHost
import com.doorking.gate.core.network.isValidLanTarget
import com.doorking.gate.core.network.normalizeBridgeHost
import com.doorking.gate.core.network.requireFirmwareSize
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.PartialLoadBanner
import com.doorking.gate.core.ui.components.PartialLoadState
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import java.net.Inet4Address
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val BRIDGE_SERVICE_TYPE = "_dks-bridge._tcp."
private const val BRIDGE_DISCOVERY_SERVICE_TYPE = "_dks-bridge._tcp"
private const val ACCESS_LOCAL_NETWORK_MIN_SDK = 37
private const val NSD_PICKER_T_EXTENSION = 22
private const val RESOLVE_TIMEOUT_MS = 4_000L
private const val LAN_DISCOVERY_WORKERS = 4
private const val LAN_DISCOVERY_TAG = "BridgeDiscovery"

private enum class ProvisionCarrier(val label: String) {
    LAN("LAN"),
    BLUETOOTH("Bluetooth")
}

private enum class LocalOtaSource(val label: String) {
    GITHUB("GitHub"),
    SERVER("Server"),
    LOCAL_FILE("Local .bin")
}

private data class DiscoveredLanBridge(val name: String, val host: String, val network: Network? = null) {
    fun toLanTarget(): BridgeLanTarget = BridgeLanTarget(
        host = host,
        socketFactory = network?.socketFactory,
        addressResolver = network?.let { net -> { name -> net.getAllByName(name) } }
    )
}

internal data class ProvisionConfigDraft(
    val serverHost: String = "",
    val hostname: String = "",
    val ethUseStatic: Boolean = false,
    val ethIp: String = "",
    val ethNetmask: String = "",
    val ethGateway: String = "",
    val ethDns: String = "",
    val wifiSsid: String = "",
    val wifiPass: String = "",
    val wifiClear: Boolean = false
) {
    fun toConfigureJson(wifiAllowed: Boolean): String = buildJsonObject {
        put("op", "configure")
        val normalizedHost = normalizeBridgeHost(serverHost.trim())
        if (normalizedHost != null) {
            put("serverHost", normalizedHost)
        }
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
        val rawCurServer = info.server?.host?.trim().orEmpty()
        val curServer = normalizeBridgeHost(rawCurServer) ?: rawCurServer
        val rawNextServer = serverHost.trim()
        val nextServer = normalizeBridgeHost(rawNextServer) ?: rawNextServer
        if (curServer.isEmpty() || nextServer != curServer) return true
        val curHost = info.network?.hostname?.trim().orEmpty()
        if (hostname.trim() != curHost) return true
        val curStatic = info.network?.ipv4Mode == "static"
        if (ethUseStatic != curStatic) return true
        if (ethUseStatic &&
            (ethIp.isNotBlank() || ethNetmask.isNotBlank() || ethGateway.isNotBlank() || ethDns.isNotBlank())
        ) {
            return true
        }
        if (wifiAllowed && (wifiClear || wifiSsid.isNotBlank() || wifiPass.isNotEmpty())) {
            return true
        }
        return false
    }
}

private fun makeProvisionDraft(info: BridgeProvisionInfo, defaultServerHost: String): ProvisionConfigDraft =
    ProvisionConfigDraft(
        serverHost = defaultServerHost.trim().ifEmpty { info.server?.host?.trim().orEmpty() },
        hostname = info.network?.hostname.orEmpty(),
        ethUseStatic = info.network?.ipv4Mode == "static"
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
    defaultServerHost: String,
    initialHost: String = "",
    prefillUsername: String = "",
    prefillPassword: String = "",
    defaultAssign: Boolean = false,
    loginRevision: String? = null,
    onDismiss: () -> Unit,
    onClaimed: (bridge: BridgeDeviceInfo, assigned: Boolean) -> Unit,
    onUseForClaim: ((deviceId: String, claimCode: String) -> Unit)? = null,
    onMessage: (String) -> Unit
) {
    var carrier by remember { mutableStateOf(ProvisionCarrier.LAN) }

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
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Provision Bridge", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss) { Text("Close") }
            }

            PrimaryTabRow(
                selectedTabIndex = ProvisionCarrier.entries.indexOf(carrier)
            ) {
                ProvisionCarrier.entries.forEach { tab ->
                    Tab(
                        selected = carrier == tab,
                        onClick = { carrier = tab },
                        text = { Text(tab.label, maxLines = 1) }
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
                when (carrier) {
                    ProvisionCarrier.LAN -> LanProvisionTab(
                        api = api,
                        gatePhone = gatePhone,
                        defaultServerHost = defaultServerHost,
                        initialHost = initialHost,
                        prefillUsername = prefillUsername,
                        prefillPassword = prefillPassword,
                        defaultAssign = defaultAssign,
                        loginRevision = loginRevision,
                        onClaimed = onClaimed,
                        onUseForClaim = onUseForClaim,
                        onMessage = onMessage
                    )

                    ProvisionCarrier.BLUETOOTH -> BleProvisionTab(
                        api = api,
                        gatePhone = gatePhone,
                        defaultServerHost = defaultServerHost,
                        prefillUsername = prefillUsername,
                        prefillPassword = prefillPassword,
                        defaultAssign = defaultAssign,
                        loginRevision = loginRevision,
                        onClaimed = onClaimed,
                        onUseForClaim = onUseForClaim,
                        onMessage = onMessage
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
    defaultServerHost: String,
    initialHost: String,
    prefillUsername: String,
    prefillPassword: String,
    defaultAssign: Boolean,
    loginRevision: String?,
    onClaimed: (BridgeDeviceInfo, Boolean) -> Unit,
    onUseForClaim: ((String, String) -> Unit)?,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember { mutableStateListOf<DiscoveredLanBridge>() }
    var selectedTarget by remember(initialHost) { mutableStateOf(BridgeLanTarget(initialHost)) }
    val host = selectedTarget.host
    val pickerAvailable = remember { supportsLanBridgePicker() }
    var hasLanPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < ACCESS_LOCAL_NETWORK_MIN_SDK ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var scanning by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    var pickerActive by remember { mutableStateOf(false) }

    val controller = remember { BridgeProvisionSessionController(prefillUsername, prefillPassword) }
    val sessionState by controller.state.collectAsStateWithLifecycle()
    LaunchedEffect(prefillUsername, prefillPassword) {
        controller.applyPrefillCredentials(prefillUsername, prefillPassword)
    }

    fun selectTarget(next: BridgeLanTarget) {
        val prev = selectedTarget
        if (next.host == prev.host && next.socketFactory == prev.socketFactory) return
        selectedTarget = next
        val nextHost = next.host.trim().lowercase()
        if (sessionState.connectedLanHost != null &&
            (sessionState.connectedLanHost != nextHost || (next.socketFactory != null && prev.socketFactory == null))
        ) {
            scope.launch { controller.disconnect() }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasLanPermission = granted
        if (granted) {
            permissionDenied = false
            scanning = true
        } else {
            permissionDenied = true
        }
    }

    LaunchedEffect(Unit) {
        if (hasLanPermission) {
            scanning = true
        } else if (!pickerAvailable && Build.VERSION.SDK_INT >= ACCESS_LOCAL_NETWORK_MIN_SDK) {
            permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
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

    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }

    Text(
        text = "Connect to a bridge on your local network. " +
            "Unlinked bridges never receive Wi-Fi credentials over plain LAN HTTP.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    if (pickerAvailable || !hasLanPermission) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (pickerAvailable) {
                OutlinedButton(
                    enabled = !sessionState.busy && !pickerActive,
                    onClick = {
                        scope.launch {
                            pickerActive = true
                            try {
                                val picked = pickLanBridgeIfSupported(context)
                                if (picked != null) {
                                    val existingIdx = found.indexOfFirst { it.host == picked.host }
                                    if (existingIdx >= 0) {
                                        found[existingIdx] = picked
                                    } else {
                                        found.add(picked)
                                    }
                                    selectTarget(picked.toLanTarget())
                                }
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                controller.setFeedback(
                                    BridgeFeedback(
                                        BridgeFeedbackSeverity.ERROR,
                                        t.message ?: "Could not select a bridge from the local network."
                                    )
                                )
                            } finally {
                                pickerActive = false
                            }
                        }
                    }
                ) {
                    Text(if (pickerActive) "Picking bridge…" else "Pick bridge on LAN")
                }
            }
            if (!hasLanPermission && Build.VERSION.SDK_INT >= ACCESS_LOCAL_NETWORK_MIN_SDK) {
                OutlinedButton(
                    enabled = !sessionState.busy,
                    onClick = { permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }
                ) {
                    Text("Allow LAN scan & manual IP")
                }
            }
        }
    }

    if (permissionDenied) {
        BridgeBanner(
            severity = BridgeFeedbackSeverity.WARNING,
            text = if (pickerAvailable) {
                "Local network access was denied, so automatic scanning and manual IP entry are blocked. " +
                    "Use \"Pick bridge on LAN\" above or allow local network access."
            } else {
                "Local network access was denied, so bridges cannot be discovered automatically. " +
                    "Allow local network access or enter the bridge's IPv4 or .local address below."
            }
        )
    } else if (found.isEmpty()) {
        Text(
            text = when {
                scanning -> "Scanning local network for bridges…"

                pickerAvailable && !hasLanPermission ->
                    "Use \"Pick bridge on LAN\" to select a bridge without granting broad network access, " +
                        "or allow LAN scan for manual IP entry."

                else -> "Scan not started."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            found.forEach { b ->
                OutlinedButton(onClick = { selectTarget(b.toLanTarget()) }) {
                    Text("${b.name} · ${b.host}")
                }
            }
        }
    }

    TextField(
        value = host,
        onValueChange = { selectTarget(BridgeLanTarget(it.trim())) },
        label = { Text("IPv4 or .local address") },
        singleLine = true,
        enabled = !sessionState.busy,
        isError = host.isNotEmpty() && !isValidLanTarget(host),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth()
    )

    val connectedMatchesTarget = sessionState.info != null && sessionState.connectedLanHost == host.trim().lowercase()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            enabled = !sessionState.busy && isValidLanTarget(host),
            onClick = { scope.launch { controller.connectLan(selectedTarget) } }
        ) {
            Text(
                if (sessionState.busy) {
                    "Connecting…"
                } else if (!connectedMatchesTarget) {
                    "Connect"
                } else {
                    "Reconnect"
                }
            )
        }

        if (connectedMatchesTarget) {
            OutlinedButton(
                enabled = !sessionState.busy,
                onClick = { scope.launch { controller.refreshLanInfo() } }
            ) { Text("Refresh info") }

            if (sessionState.info?.features.orEmpty().contains("identify_led")) {
                val canBlink = sessionState.info?.sec2Required != true || sessionState.sec2Unlocked
                OutlinedButton(
                    enabled = !sessionState.busy && canBlink,
                    onClick = { scope.launch { controller.blinkLan() } }
                ) { Text("Blink") }
            }

            TextButton(
                enabled = !sessionState.busy,
                onClick = { scope.launch { controller.disconnect() } }
            ) { Text("Disconnect") }
        }
    }

    sessionState.feedback?.let { BridgeFeedbackBanner(it) }

    val activeInfo = sessionState.info.takeIf { connectedMatchesTarget }
    if (activeInfo != null) {
        val lanWifiAllowed = activeInfo.boardVariant != BridgeBoardVariants.P4_ETH &&
            "wifi" in activeInfo.features &&
            activeInfo.sec2Required

        ProvisionInfoAndControls(
            info = activeInfo,
            api = api,
            gatePhone = gatePhone,
            defaultServerHost = defaultServerHost,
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
            sec2Unlocked = sessionState.sec2Unlocked,
            sec2Username = sessionState.sec2User,
            sec2Password = sessionState.sec2Pass,
            onSec2UsernameChange = controller::setSec2User,
            onSec2PasswordChange = controller::setSec2Pass,
            onUnlockSec2 = { scope.launch { controller.unlockLanSec2() } },
            busy = sessionState.busy,
            runBusy = { block -> controller.runBusy { block() } },
            setFeedback = controller::setFeedback,
            matchesLastSavedPayload = controller::matchesLastSavedPayload,
            onConfigure = { payloadJson -> controller.configureLan(payloadJson) },
            onFlashLocalOta = { bytes, variant, onProgress ->
                controller.flashLanOta(bytes, variant, onProgress)
            },
            onStartOtaJob = { block -> controller.launchOtaJob(scope, block) },
            onAbortLocalOta = controller::abortOta,
            loginRevision = loginRevision,
            onClaimed = onClaimed,
            onUseForClaim = onUseForClaim,
            onMessage = onMessage
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BleProvisionTab(
    api: DoorkingApi,
    gatePhone: String?,
    defaultServerHost: String,
    prefillUsername: String,
    prefillPassword: String,
    defaultAssign: Boolean,
    loginRevision: String?,
    onClaimed: (BridgeDeviceInfo, Boolean) -> Unit,
    onUseForClaim: ((String, String) -> Unit)?,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasPermissions by remember { mutableStateOf(hasBridgeBlePermissions(context)) }
    var permissionDenied by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var discovered by remember { mutableStateOf<List<DiscoveredBleBridge>>(emptyList()) }
    val controller = remember { BridgeProvisionSessionController(prefillUsername, prefillPassword) }
    val sessionState by controller.state.collectAsStateWithLifecycle()
    LaunchedEffect(prefillUsername, prefillPassword) {
        controller.applyPrefillCredentials(prefillUsername, prefillPassword)
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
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
            controller.setFeedback(
                BridgeFeedback(BridgeFeedbackSeverity.ERROR, err.message ?: "Bluetooth scan failed.")
            )
        }
    }

    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }

    Text(
        text = "Connect directly to an ESP32-P4 Wi-Fi 6 / Nano bridge over Bluetooth LE to set Wi-Fi, " +
            "Ethernet, server host, or flash local OTA.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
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
            }
        ) { Text("Allow Nearby devices (Bluetooth)") }
    } else if (!isBluetoothEnabled(context)) {
        BridgeBanner(BridgeFeedbackSeverity.WARNING, "Turn on Bluetooth to scan for nearby Serial Bridges.")
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!sessionState.bleConnected) {
                OutlinedButton(
                    enabled = !sessionState.busy,
                    onClick = {
                        controller.setFeedback(null)
                        scanning = !scanning
                    }
                ) { Text(if (scanning) "Stop scan" else "Scan Bluetooth") }
            } else {
                OutlinedButton(
                    enabled = !sessionState.busy,
                    onClick = { scope.launch { controller.refreshBleInfo() } }
                ) { Text("Refresh info") }

                if (sessionState.info?.features.orEmpty().contains("identify_led")) {
                    val canBlink = sessionState.info?.sec2Required != true || sessionState.sec2Unlocked
                    OutlinedButton(
                        enabled = !sessionState.busy && canBlink,
                        onClick = { scope.launch { controller.blinkBle() } }
                    ) { Text("Blink") }
                }

                TextButton(
                    enabled = !sessionState.busy,
                    onClick = { scope.launch { controller.disconnect() } }
                ) { Text("Disconnect") }
            }
        }

        if (!sessionState.bleConnected && scanning) {
            Text(
                text = if (discovered.isEmpty()) {
                    "Scanning for DKS-Bridge-* devices…"
                } else {
                    "Select a bridge to connect:"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!sessionState.bleConnected) {
            discovered.forEach { dev ->
                BubbleCard(
                    onClick = {
                        if (sessionState.busy) return@BubbleCard
                        scanning = false
                        scope.launch { controller.connectBle(context, dev.device) }
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${dev.address} · ${dev.rssi} dBm",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill("Connect", tone = PillTone.PRIMARY)
                    }
                }
            }
        }
    }

    sessionState.feedback?.let { BridgeFeedbackBanner(it) }

    val activeInfo = sessionState.info
    if (sessionState.bleConnected && activeInfo != null) {
        val bleWifiAllowed = activeInfo.boardVariant != BridgeBoardVariants.P4_ETH && "wifi" in activeInfo.features
        ProvisionInfoAndControls(
            info = activeInfo,
            api = api,
            gatePhone = gatePhone,
            defaultServerHost = defaultServerHost,
            defaultAssign = defaultAssign,
            wifiAllowed = bleWifiAllowed,
            wifiUnavailableNote = null,
            otaSupported = sessionState.bleHasOtaCharacteristic,
            otaUnsupportedReason = if (!sessionState.bleHasOtaCharacteristic) {
                "This bridge firmware does not advertise the BLE OTA characteristic (d9a40003)."
            } else {
                null
            },
            sec2Unlocked = sessionState.sec2Unlocked,
            sec2Username = sessionState.sec2User,
            sec2Password = sessionState.sec2Pass,
            onSec2UsernameChange = controller::setSec2User,
            onSec2PasswordChange = controller::setSec2Pass,
            onUnlockSec2 = { scope.launch { controller.unlockBleSec2() } },
            busy = sessionState.busy,
            runBusy = { block -> controller.runBusy { block() } },
            setFeedback = controller::setFeedback,
            matchesLastSavedPayload = controller::matchesLastSavedPayload,
            onConfigure = controller::configureBle,
            onFlashLocalOta = controller::flashBleOta,
            onStartOtaJob = { block -> controller.launchOtaJob(scope, block) },
            onAbortLocalOta = controller::abortOta,
            loginRevision = loginRevision,
            onClaimed = onClaimed,
            onUseForClaim = onUseForClaim,
            onMessage = onMessage
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProvisionInfoAndControls(
    info: BridgeProvisionInfo,
    api: DoorkingApi,
    gatePhone: String?,
    defaultServerHost: String,
    defaultAssign: Boolean,
    loginRevision: String?,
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
    runBusy: suspend (suspend () -> Unit) -> Unit,
    setFeedback: (BridgeFeedback?) -> Unit,
    matchesLastSavedPayload: (String) -> Boolean,
    onConfigure: suspend (String) -> Boolean,
    onFlashLocalOta: suspend (ByteArray, String, (BridgeLanOtaProgress) -> Unit) -> Unit,
    onStartOtaJob: (suspend () -> Unit) -> Job,
    onAbortLocalOta: () -> Unit,
    onClaimed: (BridgeDeviceInfo, Boolean) -> Unit,
    onUseForClaim: ((String, String) -> Unit)?,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    BubbleCard {
        Text(
            text = info.deviceId,
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(formatBoardVariant(info.boardVariant), tone = PillTone.NEUTRAL)
            StatusPill(formatKeySource(info.keySource), tone = PillTone.NEUTRAL)
            StatusPill(
                if (info.linked) "Linked" else "Unlinked",
                tone = if (info.linked) PillTone.SUCCESS else PillTone.NEUTRAL
            )
            StatusPill(
                if (info.serialReady) "Serial ready" else "Serial not ready",
                tone = if (info.serialReady) PillTone.SUCCESS else PillTone.WARNING
            )
        }
        val netLine = info.network?.let {
            "Network: ${it.link} (${it.ipv4Mode})${if (it.hostname.isNotBlank()) " · ${it.hostname}" else ""}"
        }
        val srvLine = info.server?.let { "Server: ${it.stage} (${it.state})" }
        Text(
            text = listOfNotNull(
                "Firmware ${info.firmware.ifBlank { "unknown" }}",
                info.chipRev.takeIf { it.isNotBlank() }?.let { "Chip rev $it" },
                netLine,
                srvLine
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!info.linked && !info.claimCode.isNullOrBlank()) {
            Text(
                text = "Claim code: ${info.claimCode}",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }
    }

    if (info.sec2Required && !sec2Unlocked) {
        BubbleCard {
            Text("Local Security 2 Sign-In", style = MaterialTheme.typography.titleSmall)
            Text(
                "This bridge is linked. Enter a one-time local sign-in grant or offline break-glass credential to unlock settings and local OTA.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextField(
                value = sec2Username,
                onValueChange = { onSec2UsernameChange(it.trim()) },
                label = { Text("Local username") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            PasswordOutlinedField(
                value = sec2Password,
                onValueChange = onSec2PasswordChange,
                label = "Local password",
                enabled = !busy
            )
            Button(
                enabled = !busy && sec2Username.isNotBlank() && sec2Password.isNotEmpty(),
                onClick = onUnlockSec2
            ) {
                Text("Unlock with Security 2")
            }
        }
        return
    }

    var draft by remember(
        info.deviceId,
        info.firmware,
        info.server?.host,
        info.network?.hostname,
        info.network?.ipv4Mode
    ) {
        mutableStateOf(makeProvisionDraft(info, defaultServerHost))
    }
    var claimName by remember(info.deviceId, gatePhone) {
        mutableStateOf(if (!gatePhone.isNullOrBlank()) "Bridge $gatePhone" else "Main Gate Bridge")
    }
    var claimCode by remember(info.deviceId, info.claimCode) {
        mutableStateOf(info.claimCode?.let(::formatClaimCodeInput).orEmpty())
    }
    var assignBaseRevision by remember(info.deviceId) {
        mutableStateOf(if (defaultAssign) loginRevision else null)
    }

    val serverHostValid = isValidBridgeHost(draft.serverHost.trim())
    val currentPayload = draft.toConfigureJson(wifiAllowed)
    val needsConfigure = !matchesLastSavedPayload(currentPayload) &&
        draft.hasChangesComparedTo(info, wifiAllowed)

    BubbleCard {
        Text("Bridge Settings", style = MaterialTheme.typography.titleSmall)
        TextField(
            value = draft.serverHost,
            onValueChange = { draft = draft.copy(serverHost = it.trim()) },
            label = { Text("Server host") },
            placeholder = { Text("gate.example.com") },
            enabled = !busy,
            isError = !serverHostValid,
            supportingText = if (!serverHostValid) {
                {
                    Text(
                        if (draft.serverHost.isBlank()) {
                            "Bridge server host not configured"
                        } else {
                            "Enter a valid hostname (optional :443)."
                        }
                    )
                }
            } else {
                null
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth()
        )
        TextField(
            value = draft.hostname,
            onValueChange = { draft = draft.copy(hostname = it.trim()) },
            label = { Text("Hostname") },
            placeholder = { Text("dks-bridge-01") },
            enabled = !busy,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = draft.ethUseStatic,
                enabled = !busy,
                onCheckedChange = { draft = draft.copy(ethUseStatic = it) }
            )
            Text("Use static IPv4 on Ethernet", style = MaterialTheme.typography.bodyMedium)
        }

        if (draft.ethUseStatic) {
            TextField(
                value = draft.ethIp,
                onValueChange = { draft = draft.copy(ethIp = it.trim()) },
                label = { Text("Static IP") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            TextField(
                value = draft.ethNetmask,
                onValueChange = { draft = draft.copy(ethNetmask = it.trim()) },
                label = { Text("Netmask") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            TextField(
                value = draft.ethGateway,
                onValueChange = { draft = draft.copy(ethGateway = it.trim()) },
                label = { Text("Gateway") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            TextField(
                value = draft.ethDns,
                onValueChange = { draft = draft.copy(ethDns = it.trim()) },
                label = { Text("DNS") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (wifiAllowed) {
            HorizontalDivider()
            Text("Wi-Fi", style = MaterialTheme.typography.titleSmall)
            TextField(
                value = draft.wifiSsid,
                onValueChange = { draft = draft.copy(wifiSsid = it) },
                label = { Text("Wi-Fi SSID") },
                enabled = !busy && !draft.wifiClear,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            PasswordOutlinedField(
                value = draft.wifiPass,
                onValueChange = { draft = draft.copy(wifiPass = it) },
                label = "Wi-Fi password",
                enabled = !busy && !draft.wifiClear
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = draft.wifiClear,
                    enabled = !busy,
                    onCheckedChange = { draft = draft.copy(wifiClear = it) }
                )
                Text("Clear saved Wi-Fi credentials", style = MaterialTheme.typography.bodyMedium)
            }
        } else if (wifiUnavailableNote != null) {
            Text(
                text = wifiUnavailableNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Button(
            enabled = !busy && serverHostValid,
            onClick = {
                scope.launch {
                    runBusy {
                        runCatchingNonFatal {
                            onConfigure(currentPayload)
                        }.onSuccess { restarted ->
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
                    }
                }
            }
        ) { Text("Save bridge settings") }
    }

    if (!info.linked) {
        HorizontalDivider()
        BubbleCard {
            Text("One-click claim to this gate", style = MaterialTheme.typography.titleSmall)
            TextField(
                value = claimName,
                onValueChange = { claimName = it.take(BRIDGE_NAME_MAX) },
                label = { Text("Bridge name") },
                enabled = !busy,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            TextField(
                value = claimCode,
                onValueChange = { claimCode = formatClaimCodeInput(it) },
                label = { Text("Claim code (XXXX-XXXX)") },
                enabled = !busy,
                isError = claimCode.isNotEmpty() && formatClaimCode(claimCode) == null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (gatePhone != null) {
                SwitchRow(
                    title = "Assign to this gate",
                    checked = assignBaseRevision != null,
                    enabled = !busy && loginRevision != null,
                    onCheckedChange = { checked ->
                        assignBaseRevision = if (checked) loginRevision else null
                        if (!checked) {
                            setFeedback(null)
                        }
                    }
                )
                LaunchedEffect(loginRevision, busy) {
                    val captured = assignBaseRevision
                    if (!busy && captured != null && captured != loginRevision) {
                        assignBaseRevision = null
                        setFeedback(
                            BridgeFeedback(
                                BridgeFeedbackSeverity.WARNING,
                                "Connection settings changed. Assignment was turned off — review and tick again if needed."
                            )
                        )
                    }
                }
                Button(
                    enabled =
                        !busy && claimName.isNotBlank() && formatClaimCode(claimCode) != null &&
                            (!needsConfigure || serverHostValid),
                    onClick = {
                        val capturedAssignRev = assignBaseRevision
                        val willAssign = capturedAssignRev != null
                        scope.launch {
                            runBusy {
                                val controller = BridgeSaveAndClaimController(api)
                                runCatchingNonFatal {
                                    controller.saveAndClaim(
                                        gatePhone = gatePhone,
                                        deviceId = info.deviceId,
                                        name = claimName,
                                        claimCode = claimCode,
                                        assign = willAssign,
                                        needsConfigure = needsConfigure,
                                        expectedRevision = capturedAssignRev,
                                        onConfigure = {
                                            onConfigure(currentPayload)
                                        },
                                        onProgressText = { text ->
                                            setFeedback(BridgeFeedback(BridgeFeedbackSeverity.INFO, text))
                                        }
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
                                                BridgeFeedback(
                                                    BridgeFeedbackSeverity.WARNING,
                                                    "This bridge is already registered to a gate."
                                                )
                                            )
                                        }

                                        is SaveAndClaimResult.Timeout -> {
                                            setFeedback(
                                                BridgeFeedback(
                                                    BridgeFeedbackSeverity.WARNING,
                                                    "Bridge did not connect to the server within ${res.maxWaitSec}s — check Wi-Fi/Ethernet and tap Save & Claim again once it's online."
                                                )
                                            )
                                        }
                                    }
                                }.onFailure { err ->
                                    setFeedback(
                                        BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(err))
                                    )
                                }
                            }
                        }
                    }
                ) {
                    Text(if (needsConfigure) "Save & Claim" else "Claim bridge")
                }
            } else if (onUseForClaim != null) {
                val formattedClaim = formatClaimCode(claimCode)
                Button(
                    enabled = formattedClaim != null,
                    onClick = { formattedClaim?.let { onUseForClaim(info.deviceId, it) } }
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
        setFeedback = setFeedback,
        onFlashLocalOta = onFlashLocalOta,
        onStartOtaJob = onStartOtaJob,
        onAbortLocalOta = onAbortLocalOta,
        context = context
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
    setFeedback: (BridgeFeedback?) -> Unit,
    onFlashLocalOta: suspend (ByteArray, String, (BridgeLanOtaProgress) -> Unit) -> Unit,
    onStartOtaJob: (suspend () -> Unit) -> Job,
    onAbortLocalOta: () -> Unit,
    context: Context
) {
    var source by remember {
        mutableStateOf(
            if (gatePhone !=
                null
            ) {
                LocalOtaSource.GITHUB
            } else {
                LocalOtaSource.LOCAL_FILE
            }
        )
    }
    var serverReleases by remember(info.boardVariant) { mutableStateOf<List<BridgeOtaRelease>>(emptyList()) }
    var releasesPartialLoad by remember(info.boardVariant) { mutableStateOf(PartialLoadState()) }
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

    LaunchedEffect(source, info.boardVariant, gatePhone) {
        if (source == LocalOtaSource.SERVER && serverReleases.isEmpty()) {
            runCatchingNonFatal {
                api.listBridgeOtaReleases(boardVariant = info.boardVariant, gatePhone = gatePhone).releases
            }
                .onSuccess { loaded ->
                    serverReleases = loaded
                    releasesPartialLoad = PartialLoadState()
                    if (selectedReleaseId.isEmpty() && loaded.isNotEmpty()) {
                        selectedReleaseId = loaded.first().id
                    }
                }
                .onFailure {
                    releasesPartialLoad = PartialLoadState(listOf("firmware releases"))
                }
        }
    }

    BubbleCard {
        Text("Local Firmware Update (OTA)", style = MaterialTheme.typography.titleSmall)
        if (!otaSupported) {
            BridgeBanner(
                severity = BridgeFeedbackSeverity.INFO,
                text = otaUnsupportedReason ?: "Local OTA is unavailable on this bridge."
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
                    label = { Text(opt.label, maxLines = 1) }
                )
            }
        }

        when (source) {
            LocalOtaSource.GITHUB -> {
                Text(
                    "Downloads the latest GitHub firmware for ${formatBoardVariant(
                        info.boardVariant
                    )} and flashes it directly to the bridge.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            LocalOtaSource.SERVER -> {
                if (releasesPartialLoad.isPartial) {
                    PartialLoadBanner(releasesPartialLoad)
                }
                if (serverReleases.isEmpty()) {
                    Text(
                        "No server firmware releases found for ${formatBoardVariant(info.boardVariant)}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val selected = serverReleases.firstOrNull { it.id == selectedReleaseId } ?: serverReleases.first()
                    val selectedScope = if (selected.gatePhone.isNullOrBlank()) "Global" else "This gate"
                    BridgeDropdownField(
                        label = "Server release",
                        selectedLabel = "v${normalizeFirmwareVersion(
                            selected.version
                        )} · $selectedScope (${formatByteSize(selected.sizeBytes)})",
                        options = serverReleases,
                        optionLabel = {
                            val relScope = if (it.gatePhone.isNullOrBlank()) "Global" else "This gate"
                            "v${normalizeFirmwareVersion(it.version)} · $relScope · ${formatByteSize(it.sizeBytes)}"
                        },
                        enabled = !otaBusy && !busy,
                        onSelect = { selectedReleaseId = it.id }
                    )
                }
            }

            LocalOtaSource.LOCAL_FILE -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = !otaBusy && !busy,
                        onClick = { filePickerLauncher.launch(arrayOf("application/octet-stream", "*/*")) }
                    ) { Text(if (localUri == null) "Choose .bin file" else "Change .bin file") }
                    if (localName.isNotEmpty()) {
                        StatusPill(localName, tone = PillTone.NEUTRAL)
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
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "${p.percent}% · ${formatByteSize(
                    p.bytes
                )} / ${formatByteSize(p.total)} · ${"%.1f".format(p.kbps)} KB/s",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val canStart = !otaBusy && !busy && when (source) {
            LocalOtaSource.GITHUB -> gatePhone != null
            LocalOtaSource.SERVER -> gatePhone != null && selectedReleaseId.isNotBlank()
            LocalOtaSource.LOCAL_FILE -> localUri != null
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = canStart,
                onClick = {
                    onStartOtaJob {
                        otaBusy = true
                        progress = null
                        try {
                            val (bytes, label) = when (source) {
                                LocalOtaSource.GITHUB -> {
                                    val targetPhone = checkNotNull(gatePhone) { "gatePhone is required for GitHub OTA" }
                                    otaStage = "Downloading firmware from GitHub…"
                                    val dl = withContext(Dispatchers.IO) {
                                        downloadBridgeAppBinary(api, targetPhone, info.boardVariant)
                                    }
                                    dl.bytes to
                                        (if (dl.version.isNotBlank()) "${dl.filename} (${dl.version})" else dl.filename)
                                }

                                LocalOtaSource.SERVER -> {
                                    val targetPhone = checkNotNull(gatePhone) { "gatePhone is required for server OTA" }
                                    otaStage = "Downloading server firmware…"
                                    val dl = withContext(Dispatchers.IO) {
                                        downloadBridgeAppBinary(
                                            api = api,
                                            gatePhone = targetPhone,
                                            boardVariant = info.boardVariant,
                                            releaseId = selectedReleaseId
                                        )
                                    }
                                    dl.bytes to
                                        (if (dl.version.isNotBlank()) "${dl.filename} (${dl.version})" else dl.filename)
                                }

                                LocalOtaSource.LOCAL_FILE -> {
                                    val uri = checkNotNull(localUri) { "localUri is required for local file OTA" }
                                    otaStage = "Reading local firmware file…"
                                    val loaded = withContext(Dispatchers.IO) {
                                        context.contentResolver.openInputStream(uri)?.use { input ->
                                            // Read one byte past the limit so an oversized file is refused before it is buffered whole.
                                            val bytes = input.readNBytes(MAX_BRIDGE_FIRMWARE_BYTES + 1)
                                            requireFirmwareSize(bytes.size.toLong())
                                            bytes
                                        } ?: ByteArray(0)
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
                                    "Local firmware update ($label) installed. The bridge is restarting."
                                )
                            )
                        } catch (ce: CancellationException) {
                            otaStage = "Aborted."
                            throw ce
                        } catch (t: Throwable) {
                            otaStage = ""
                            setFeedback(BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(t)))
                        } finally {
                            otaBusy = false
                        }
                    }
                }
            ) {
                Text(if (otaBusy) "Flashing…" else "Flash OTA")
            }

            if (otaBusy) {
                OutlinedButton(
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = onAbortLocalOta
                ) { Text("Abort") }
            }
        }
    }
}

private fun supportsLanBridgePicker(): Boolean =
    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= NSD_PICKER_T_EXTENSION

private suspend fun pickLanBridgeIfSupported(context: Context): DiscoveredLanBridge? {
    if (SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= NSD_PICKER_T_EXTENSION) {
        return pickLanBridge(context)
    }
    return null
}

@RequiresExtension(extension = Build.VERSION_CODES.TIRAMISU, version = NSD_PICKER_T_EXTENSION)
private suspend fun pickLanBridge(context: Context): DiscoveredLanBridge? = suspendCancellableCoroutine { cont ->
    val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    val request = DiscoveryRequest.Builder(BRIDGE_DISCOVERY_SERVICE_TYPE)
        .setFlags(DiscoveryRequest.FLAG_SHOW_PICKER)
        .build()
    val callback = object : NsdManager.ServiceInfoCallback {
        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
            if (cont.isActive) {
                cont.resumeWithException(IllegalStateException("Bridge picker failed to start (code $errorCode)."))
            }
        }

        override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
            if (!cont.isActive) return
            val host = serviceInfo.hostAddresses
                .filterIsInstance<Inet4Address>()
                .firstNotNullOfOrNull { it.hostAddress?.takeIf(::isValidLanTarget) }
            runCatchingNonFatal { nsd.unregisterServiceInfoCallback(this) }
            if (host != null) {
                cont.resume(DiscoveredLanBridge(serviceInfo.serviceName, host, serviceInfo.network))
            } else {
                cont.resumeWithException(
                    IllegalStateException("Selected bridge did not report a usable local IPv4 address.")
                )
            }
        }

        override fun onServiceLost() = Unit

        override fun onServiceInfoCallbackUnregistered() {
            if (cont.isActive) cont.resume(null)
        }
    }
    cont.invokeOnCancellation {
        runCatchingNonFatal { nsd.unregisterServiceInfoCallback(callback) }
    }
    runCatchingNonFatal {
        nsd.registerServiceInfoCallback(request, ContextCompat.getMainExecutor(context), callback)
    }.onFailure { err ->
        if (cont.isActive) cont.resumeWithException(err)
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
    val pending = Channel<NsdServiceInfo>(Channel.BUFFERED)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            val sent = pending.trySend(serviceInfo)
            if (sent.isFailure && !sent.isClosed) {
                Log.w(LAN_DISCOVERY_TAG, "Dropped LAN bridge service ${serviceInfo.serviceName}: queue full")
            }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            pending.close()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
    }
    try {
        nsd.discoverServices(BRIDGE_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        coroutineScope {
            repeat(LAN_DISCOVERY_WORKERS) {
                launch {
                    for (info in pending) {
                        val resolved = runCatchingNonFatal { resolveLanBridge(context, nsd, info) }.getOrNull()
                            ?: continue
                        val host = resolved.hostAddresses
                            .filterIsInstance<Inet4Address>()
                            .firstNotNullOfOrNull { it.hostAddress?.takeIf(::isValidLanTarget) }
                        if (host != null) {
                            onFound(DiscoveredLanBridge(resolved.serviceName, host, resolved.network))
                        }
                    }
                }
            }
        }
    } finally {
        runCatchingNonFatal { nsd.stopServiceDiscovery(listener) }
        pending.close()
    }
}
