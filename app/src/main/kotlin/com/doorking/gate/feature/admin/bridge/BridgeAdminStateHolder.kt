package com.doorking.gate.feature.admin.bridge

import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BridgeAdminConfig
import com.doorking.gate.core.network.BridgeAdminConfigUpdate
import com.doorking.gate.core.network.BridgeAdminLockRegistry
import com.doorking.gate.core.network.BridgeAdminStatus
import com.doorking.gate.core.network.BridgeAtCommandResult
import com.doorking.gate.core.network.BridgeAuditEvent
import com.doorking.gate.core.network.BridgeBleSetRequest
import com.doorking.gate.core.network.BridgeBoardVariants
import com.doorking.gate.core.network.BridgeConfigTrialStatus
import com.doorking.gate.core.network.BridgeCoredumpSummary
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.BridgeE220Config
import com.doorking.gate.core.network.BridgeE220WriteRequest
import com.doorking.gate.core.network.BridgeLanException
import com.doorking.gate.core.network.BridgeLocalAuthGrant
import com.doorking.gate.core.network.BridgeLocalAuthGrantRequest
import com.doorking.gate.core.network.BridgeLocalUserReveal
import com.doorking.gate.core.network.BridgeLogLevelRequest
import com.doorking.gate.core.network.BridgeLogsPage
import com.doorking.gate.core.network.BridgeOtaRelease
import com.doorking.gate.core.network.BridgeOtaStartRequest
import com.doorking.gate.core.network.BridgeOtaStatus
import com.doorking.gate.core.network.BridgeRadioAtRequest
import com.doorking.gate.core.network.BridgeRadioInfo
import com.doorking.gate.core.network.BridgeRadioSettings
import com.doorking.gate.core.network.BridgeRadioUpdateRequest
import com.doorking.gate.core.network.BridgeRegisterRequest
import com.doorking.gate.core.network.BridgeRtcInfo
import com.doorking.gate.core.network.BridgeRtcSetRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GithubBridgeOtaImportRequest
import com.doorking.gate.core.network.GithubBridgeOtaLatest
import com.doorking.gate.core.network.GithubBridgeOtaVariant
import com.doorking.gate.core.network.UploadGateBridgeOtaRequest
import com.doorking.gate.core.network.UsbRadioKind
import com.doorking.gate.core.network.buildBridgeConfigDiff
import com.doorking.gate.core.network.buildE220WriteRequest
import com.doorking.gate.core.network.buildRadioSettingsDiff
import com.doorking.gate.core.network.configDiffNeedsRestart
import com.doorking.gate.core.network.detectUsbRadioKind
import com.doorking.gate.core.network.errorBodyText
import com.doorking.gate.core.network.formatClaimCode
import com.doorking.gate.core.network.getE220BandInfo
import com.doorking.gate.core.network.isE220NoReplyError
import com.doorking.gate.core.network.isEmpty
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.network.toBridgeAppBinaryDownload
import com.doorking.gate.core.network.toWriteRequest
import com.doorking.gate.core.network.validateBridgeConfigDraft
import com.doorking.gate.core.network.validateE220Draft
import com.doorking.gate.core.network.validateLogLevelTag
import com.doorking.gate.core.network.validateRc9AtCommands
import com.doorking.gate.core.network.validateRtcEpoch
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.HttpException

enum class BridgeAdminTab(val label: String) {
    STATUS("Status"),
    LOGS("Logs"),
    NETWORK("Network & server"),
    DEVICE("Device Settings"),
    RADIO("Radio & AT"),
    OTA("Firmware OTA"),
    AUDIT("Audit")
}

enum class BridgeFeedbackSeverity {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

data class BridgeFeedback(val severity: BridgeFeedbackSeverity, val text: String, val offerStatus: Boolean = false)

data class BridgeAdminUiState(
    val bridge: BridgeDeviceInfo,
    val selectedTab: BridgeAdminTab = BridgeAdminTab.STATUS,
    val feedback: BridgeFeedback? = null,
    val status: BridgeAdminStatus? = null,
    val statusLoading: Boolean = false,
    val logs: BridgeLogsPage? = null,
    val logsSince: String = "0",
    val logsMax: String = "2048",
    val logsLoading: Boolean = false,
    val config: BridgeAdminConfig? = null,
    val configDraft: BridgeAdminConfig? = null,
    val configLoading: Boolean = false,
    val configSaving: Boolean = false,
    val useMdnsOverride: Boolean = false,
    val bleBusy: Boolean = false,
    val trial: BridgeConfigTrialStatus? = null,
    val rtc: BridgeRtcInfo? = null,
    val rtcLoading: Boolean = false,
    val rtcBusy: Boolean = false,
    val rtcInput: String = "",
    val syslogSaving: Boolean = false,
    val logLevelTag: String = "*",
    val logLevelValue: String = "info",
    val logLevelBusy: Boolean = false,
    val coredump: BridgeCoredumpSummary? = null,
    val coredumpLoading: Boolean = false,
    val coredumpBusy: Boolean = false,
    val radioInfo: BridgeRadioInfo? = null,
    val radioDraft: BridgeRadioSettings = BridgeRadioSettings(),
    val radioLoading: Boolean = false,
    val radioBusy: Boolean = false,
    val radioAck: Boolean = false,
    val atText: String = "",
    val atAck: Boolean = false,
    val atResults: List<BridgeAtCommandResult>? = null,
    val e220Config: BridgeE220Config? = null,
    val e220Draft: BridgeE220WriteRequest? = null,
    val e220KeyText: String = "",
    val e220Loading: Boolean = false,
    val e220Saving: Boolean = false,
    val e220Error: String? = null,
    val grantTtlS: Int = 300,
    val grantBusy: Boolean = false,
    val grantResult: BridgeLocalAuthGrant? = null,
    val breakGlassBusy: Boolean = false,
    val breakGlassResult: BridgeLocalUserReveal? = null,
    val isServerAdmin: Boolean = false,
    val otaReleases: List<BridgeOtaRelease>? = null,
    val otaReleasesLoading: Boolean = false,
    val selectedReleaseId: String = "",
    val otaStatus: BridgeOtaStatus? = null,
    val otaBusy: Boolean = false,
    val customOtaBusy: Boolean = false,
    val customOtaVersion: String = "",
    val customOtaNotes: String = "",
    val customOtaUri: String? = null,
    val customOtaFileName: String = "",
    val customOtaGlobal: Boolean = false,
    val customOtaError: String? = null,
    val ghLatest: GithubBridgeOtaLatest? = null,
    val ghLoading: Boolean = false,
    val ghImporting: Boolean = false,
    val waitingForOtaVersion: String? = null,
    val restartBusy: Boolean = false,
    val recoverBusy: Boolean = false,
    val auditEvents: List<BridgeAuditEvent>? = null,
    val auditNextBefore: Long? = null,
    val auditLoading: Boolean = false
) {
    val features: List<String>
        get() = status?.features ?: bridge.features.orEmpty()

    val revoked: Boolean
        get() = bridge.state == "revoked" || bridge.revokedAt != null

    val adminOk: Boolean
        get() = bridge.online && !revoked && "admin" in features

    val effectiveConfigDraft: BridgeAdminConfig?
        get() = configDraft?.let { if (useMdnsOverride) it else it.copy(mdnsHostname = "") }

    val detectedRadio: UsbRadioKind?
        get() = detectUsbRadioKind(status?.serial)

    val e220Supported: Boolean
        get() = "e220_config" in features

    val radioAtSupported: Boolean
        get() = "radio_at" in features

    val deviceAdminSupported: Boolean
        get() = "device_admin" in features

    val bleFeatureSupported: Boolean
        get() = "ble" in features && "device_admin" in features

    val localAuthSupported: Boolean
        get() = "local_auth" in features

    val otaSupported: Boolean
        get() = "ota" in features

    val hasWifi: Boolean
        get() = bridge.boardVariant != BridgeBoardVariants.P4_ETH && "wifi" in features

    val otaActive: Boolean
        get() = otaStatus?.state in ACTIVE_OTA_STATES

    val readsDisabledReason: String?
        get() = when {
            revoked -> "This bridge has been revoked."
            !bridge.online -> "This bridge is offline."
            "admin" !in features -> "This bridge firmware does not support remote administration."
            else -> null
        }

    val writesDisabled: Boolean
        get() = !adminOk || otaActive

    companion object {
        val ACTIVE_OTA_STATES = setOf("starting", "downloading", "verifying", "rebooting")
        val TERMINAL_OTA_STATES =
            setOf("idle", "none", "completed", "succeeded", "failed", "aborted", "cancelled", "error")
    }
}

private const val BRIDGE_BUSY_MESSAGE =
    "The bridge is busy with another operation (BRIDGE_BUSY). Wait a moment and try again."

// Formats HTTP / Bridge / LAN errors cleanly, surfacing `503 BRIDGE_BUSY` with retry guidance.
// The error body is read through errorBodyText so parseErrorMessage still sees it afterwards.
fun formatBridgeAdminError(t: Throwable): String {
    if (t is BridgeLanException) return t.message ?: "Bridge error"
    val body = (t as? HttpException)?.errorBodyText().orEmpty()
    val msg = ApiClientFactory.parseErrorMessage(t)
    val busy = (t as? HttpException)?.code() == 503 ||
        listOf(body, msg).any { it.contains("bridge_busy", ignoreCase = true) }
    return if (busy) BRIDGE_BUSY_MESSAGE else msg
}

internal fun normalizeFirmwareVersion(version: String?): String =
    version.orEmpty().trim().removePrefix("v").removePrefix("V")

internal fun parseManualRtcEpoch(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    trimmed.toLongOrNull()?.let { return it }
    return try {
        Instant.parse(trimmed).epochSecond
    } catch (_: Exception) {
        null
    }
}

/**
 * Result of a 1-click GitHub OTA pull + start action.
 */
data class OneClickOtaResult(val releaseId: String, val targetVersion: String)

/**
 * Pulls a GitHub release (if not already imported) and starts OTA on the bridge, serializing the
 * bridge-WS `ota/start` call through [lockRegistry].
 */
suspend fun startOneClickGithubOta(
    gatePhone: String,
    bridge: BridgeDeviceInfo,
    variant: GithubBridgeOtaVariant,
    latest: GithubBridgeOtaLatest,
    api: DoorkingApi,
    lockRegistry: BridgeAdminLockRegistry
): OneClickOtaResult {
    val boardVariant = bridge.boardVariant?.takeIf { it.isNotBlank() } ?: variant.boardVariant
    var releaseId = variant.releaseId?.takeIf { variant.alreadyImported && it.isNotBlank() }
    if (releaseId == null) {
        val imported = api.importGithubBridgeOta(
            GithubBridgeOtaImportRequest(
                tag = latest.tag,
                boardVariant = boardVariant
            )
        )
        val matched = imported.imported.firstOrNull { it.boardVariant == boardVariant }
            ?: imported.skipped.firstOrNull { it.boardVariant == boardVariant }
            ?: imported.imported.firstOrNull()
            ?: imported.skipped.firstOrNull()
        releaseId = matched?.id
    }
    require(!releaseId.isNullOrBlank()) {
        "Could not resolve release ID for v${normalizeFirmwareVersion(variant.version)} ($boardVariant)."
    }
    val reply = lockRegistry.withLock(bridge.id) {
        api.startBridgeOta(gatePhone, bridge.id, BridgeOtaStartRequest(releaseId))
    }
    val targetVersion = normalizeFirmwareVersion(reply.version.ifBlank { variant.version })
    return OneClickOtaResult(releaseId = releaseId, targetVersion = targetVersion)
}

/**
 * State holder for the 7-tab Bridge Admin sheet (`Status`, `Logs`, `Network & server`,
 * `Device Settings`, `Radio & AT`, `Firmware OTA`, `Audit`), enforcing [BridgeAdminLockRegistry]
 * strictly on bridge-WS calls while keeping server-only polling lock-free.
 */
class BridgeAdminStateHolder(
    val gatePhone: String,
    initialBridge: BridgeDeviceInfo,
    private val api: DoorkingApi,
    private val lockRegistry: BridgeAdminLockRegistry,
    private val scope: CoroutineScope,
    initialTab: BridgeAdminTab = BridgeAdminTab.STATUS,
    initialOtaTargetVersion: String? = null,
    private val onMessage: (String) -> Unit = {},
    private val onStatusSynced: (serialReady: Boolean, firmware: String) -> Unit = { _, _ -> },
    private val onGateBridgesRefreshRequested: suspend () -> Unit = {},
    private val pollTrialDelayMs: Long = 3_000L,
    private val pollOtaDelayMs: Long = 3_000L,
    private val pollOtaMaxBackoffMs: Long = 30_000L,
    private val pollOtaMaxPolls: Int = MAX_OTA_POLLS,
    private val pollReconnectDelayMs: Long = 3_000L,
    private val credentialClearDelayMs: Long = 30_000L,
    private val initialIsServerAdmin: Boolean? = null
) {
    private val _state = MutableStateFlow(
        BridgeAdminUiState(
            bridge = initialBridge,
            selectedTab = initialTab,
            isServerAdmin = initialIsServerAdmin ?: false,
            waitingForOtaVersion = initialOtaTargetVersion?.let(::normalizeFirmwareVersion)?.takeIf { it.isNotEmpty() }
        )
    )
    val state: StateFlow<BridgeAdminUiState> = _state.asStateFlow()

    private val attemptedTabs = HashSet<String>()
    private var trialPollJob: Job? = null
    private var otaPollJob: Job? = null
    private var reconnectPollJob: Job? = null
    private var credentialClearJob: Job? = null
    private var disposed = false

    val bridgeId: String
        get() = _state.value.bridge.id

    fun startInitialLoads() {
        val current = _state.value
        val key = "${current.bridge.id}:${current.selectedTab.name}"
        if (current.selectedTab != BridgeAdminTab.STATUS && current.adminOk) {
            // Load status once in the background so USB VID:PID gating and BLE status are known.
            scope.launch { loadStatus() }
        }
        onTabSelected(current.selectedTab, forceAttempt = key !in attemptedTabs)
        if (!current.waitingForOtaVersion.isNullOrBlank()) {
            startOtaPolling()
        }
    }

    fun updateBridgeFromParent(latestBridge: BridgeDeviceInfo) {
        if (latestBridge.id != bridgeId) return
        _state.update { cur ->
            cur.copy(bridge = cur.bridge.mergedWithListEntry(latestBridge))
        }
    }

    // The /bridges list is a partial view: keep status-derived fields it leaves null.
    private fun BridgeDeviceInfo.mergedWithListEntry(entry: BridgeDeviceInfo): BridgeDeviceInfo = entry.copy(
        boardVariant = entry.boardVariant ?: boardVariant,
        chipRev = entry.chipRev ?: chipRev,
        keySource = entry.keySource ?: keySource,
        features = entry.features ?: features
    )

    fun selectTab(tab: BridgeAdminTab) {
        if (tab == BridgeAdminTab.RADIO && _state.value.detectedRadio == null) return
        if (tab != _state.value.selectedTab) {
            hideCredentials()
        }
        _state.update { it.copy(selectedTab = tab) }
        onTabSelected(tab, forceAttempt = false)
    }

    fun hideCredentials() {
        credentialClearJob?.cancel()
        credentialClearJob = null
        _state.update { it.copy(grantResult = null, breakGlassResult = null) }
    }

    private fun scheduleCredentialClear() {
        credentialClearJob?.cancel()
        credentialClearJob = scope.launch {
            delay(credentialClearDelayMs)
            hideCredentials()
        }
    }

    private fun onTabSelected(tab: BridgeAdminTab, forceAttempt: Boolean) {
        val cur = _state.value
        val key = "${cur.bridge.id}:${tab.name}"
        if (!forceAttempt && key in attemptedTabs) return

        when (tab) {
            BridgeAdminTab.AUDIT -> {
                attemptedTabs.add(key)
                scope.launch { loadAudit(before = null) }
            }

            BridgeAdminTab.OTA -> {
                attemptedTabs.add(key)
                scope.launch { loadOtaData() }
            }

            BridgeAdminTab.STATUS -> {
                if (!cur.adminOk) return
                attemptedTabs.add(key)
                scope.launch { loadStatus() }
            }

            BridgeAdminTab.LOGS -> {
                if (!cur.adminOk) return
                attemptedTabs.add(key)
                scope.launch { loadLogs(sinceOverride = 0L) }
            }

            BridgeAdminTab.NETWORK -> {
                if (!cur.adminOk) return
                attemptedTabs.add(key)
                scope.launch {
                    if (_state.value.config == null && !_state.value.configLoading) {
                        loadConfig()
                    }
                    val updated = _state.value
                    if (updated.bleFeatureSupported && updated.status == null && !updated.statusLoading) {
                        loadStatus()
                    }
                }
            }

            BridgeAdminTab.DEVICE -> {
                if (!cur.adminOk) return
                attemptedTabs.add(key)
                scope.launch {
                    if (_state.value.config == null && !_state.value.configLoading) {
                        loadConfig()
                    }
                    val updated = _state.value
                    if (updated.deviceAdminSupported) {
                        if (updated.rtc == null && !updated.rtcLoading) loadRtc()
                        if (updated.coredump == null && !updated.coredumpLoading) loadCoredump()
                    }
                }
            }

            BridgeAdminTab.RADIO -> {
                if (!cur.adminOk) return
                if (cur.detectedRadio == UsbRadioKind.WAVESHARE && cur.radioInfo == null && !cur.radioLoading) {
                    attemptedTabs.add(key)
                    scope.launch { loadRadio() }
                }
            }
        }
    }

    suspend fun loadStatus(): BridgeAdminStatus? {
        if (!_state.value.adminOk) return null
        _state.update { it.copy(statusLoading = true) }
        return try {
            val st = lockRegistry.withLock(bridgeId) {
                api.getBridgeStatus(gatePhone, bridgeId)
            }
            val nextDetected = detectUsbRadioKind(st.serial)
            _state.update { cur ->
                val patchedBridge = cur.bridge.copy(
                    boardVariant = st.boardVariant.ifBlank { cur.bridge.boardVariant },
                    chipRev = st.chipRev.ifBlank { cur.bridge.chipRev },
                    keySource = st.keySource.ifBlank { cur.bridge.keySource },
                    features = st.features.ifEmpty { cur.bridge.features },
                    firmware = st.firmware.ifBlank { cur.bridge.firmware },
                    serialReady = st.serial.ready,
                    radio = st.radio.state.ifBlank { cur.bridge.radio }
                )
                val nextTab = if (cur.selectedTab == BridgeAdminTab.RADIO && nextDetected == null) {
                    BridgeAdminTab.STATUS
                } else {
                    cur.selectedTab
                }
                cur.copy(
                    bridge = patchedBridge,
                    status = st,
                    statusLoading = false,
                    selectedTab = nextTab
                )
            }
            onStatusSynced(st.serial.ready, st.firmware)
            st
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    statusLoading = false,
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(t))
                )
            }
            null
        }
    }

    fun updateLogsSince(value: String) {
        _state.update { it.copy(logsSince = value) }
    }

    fun updateLogsMax(value: String) {
        _state.update { it.copy(logsMax = value) }
    }

    suspend fun loadLogs(sinceOverride: Long? = null) {
        val cur = _state.value
        if (!cur.adminOk || cur.logsLoading) return
        val since = sinceOverride ?: cur.logsSince.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val max = cur.logsMax.trim().toIntOrNull()?.coerceIn(1, 2048) ?: 2048
        _state.update { it.copy(logsLoading = true, feedback = null) }
        try {
            val page = lockRegistry.withLock(bridgeId) {
                api.getBridgeLogs(gatePhone, bridgeId, since = since, max = max)
            }
            _state.update {
                it.copy(
                    logs = page,
                    logsSince = page.next.toString(),
                    logsLoading = false
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    logsLoading = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    suspend fun loadConfig() {
        if (!_state.value.adminOk) return
        _state.update { it.copy(configLoading = true) }
        try {
            val cfg = lockRegistry.withLock(bridgeId) {
                api.getBridgeConfig(gatePhone, bridgeId)
            }
            _state.update {
                it.copy(
                    config = cfg,
                    configDraft = cfg,
                    useMdnsOverride = !cfg.mdnsHostname.isNullOrBlank(),
                    configLoading = false
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    configLoading = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    fun updateConfigDraft(transform: (BridgeAdminConfig) -> BridgeAdminConfig) {
        _state.update { cur ->
            val draft = cur.configDraft ?: return@update cur
            cur.copy(configDraft = transform(draft))
        }
    }

    fun setMdnsOverrideEnabled(enabled: Boolean) {
        _state.update { cur ->
            cur.copy(useMdnsOverride = enabled)
        }
    }

    suspend fun saveConfig(): Boolean {
        val cur = _state.value
        val baseline = cur.config ?: return false
        val effectiveDraft = cur.effectiveConfigDraft ?: return false
        if (cur.writesDisabled || cur.configSaving) return false
        val errors = validateBridgeConfigDraft(effectiveDraft)
        if (errors.isNotEmpty()) return false
        val diff = buildBridgeConfigDiff(baseline, effectiveDraft)
        if (diff.isEmpty()) return false

        _state.update { it.copy(configSaving = true, feedback = null) }
        return try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.updateBridgeConfig(gatePhone, bridgeId, diff)
            }
            if (reply.restarting && (!reply.trialId.isNullOrBlank() || reply.trialSeconds > 0)) {
                val secs = if (reply.trialSeconds > 0) reply.trialSeconds else 300
                _state.update {
                    it.copy(
                        configSaving = false,
                        trial = BridgeConfigTrialStatus(
                            status = "pending",
                            trialId = reply.trialId,
                            trialSeconds = secs,
                            remainingS = secs
                        ),
                        feedback = BridgeFeedback(
                            BridgeFeedbackSeverity.INFO,
                            "Waiting for the bridge to reconnect within 5 minutes…"
                        )
                    )
                }
                startTrialPolling()
            } else if (reply.restarting) {
                _state.update {
                    it.copy(
                        configSaving = false,
                        config = effectiveDraft,
                        configDraft = effectiveDraft,
                        trial = null,
                        feedback = BridgeFeedback(
                            BridgeFeedbackSeverity.SUCCESS,
                            "Settings saved. The bridge is restarting."
                        )
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        configSaving = false,
                        feedback = BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Live settings saved.")
                    )
                }
                loadConfig()
            }
            onGateBridgesRefreshRequested()
            true
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    configSaving = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not save config: ${formatBridgeAdminError(t)}",
                        offerStatus = true
                    )
                )
            }
            false
        }
    }

    suspend fun toggleBle(enabled: Boolean) {
        val cur = _state.value
        if (cur.writesDisabled || cur.bleBusy) return
        _state.update { it.copy(bleBusy = true, feedback = null) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.setBridgeBle(gatePhone, bridgeId, BridgeBleSetRequest(enabled))
            }
            val nextActive = reply.bleActive ?: reply.ble?.enabled ?: enabled
            _state.update { stateNow ->
                stateNow.copy(
                    bleBusy = false,
                    status = stateNow.status?.copy(bleActive = nextActive),
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "Bluetooth provisioning (BLE) ${if (nextActive) "enabled" else "disabled"}."
                    )
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    bleBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not toggle BLE: ${formatBridgeAdminError(t)}",
                        offerStatus = true
                    )
                )
            }
        }
    }

    fun startTrialPolling() {
        if (disposed) return
        trialPollJob?.cancel()
        trialPollJob = scope.launch {
            var polls = 0
            var waitMs = pollTrialDelayMs
            while (polls < MAX_TRIAL_POLLS) {
                delay(waitMs)
                polls += 1
                // Server-only endpoint: intentionally bypasses BridgeAdminLockRegistry.
                // A failed or throttled read doubles the wait (capped) so polling never eats the admin-read quota.
                val status = runCatchingNonFatal {
                    api.getBridgeConfigTrial(gatePhone, bridgeId)
                }.getOrNull()
                if (status == null) {
                    waitMs = (waitMs * 2).coerceAtMost(pollOtaMaxBackoffMs)
                    continue
                }
                waitMs = pollTrialDelayMs
                _state.update { it.copy(trial = status) }
                if (status.status != "pending") {
                    val (severity, message) = trialOutcome(status)
                    _state.update { it.copy(feedback = BridgeFeedback(severity, message)) }
                    loadConfig()
                    loadStatus()
                    onGateBridgesRefreshRequested()
                    return@launch
                }
            }
            _state.update {
                it.copy(
                    trial = it.trial?.copy(status = "timeout"),
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.WARNING,
                        "Stopped polling settings trial after 360 seconds. Tap Refresh to check bridge status."
                    )
                )
            }
        }
    }

    suspend fun loadRtc() {
        if (!_state.value.adminOk) return
        _state.update { it.copy(rtcLoading = true) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.getBridgeRtc(gatePhone, bridgeId)
            }
            _state.update { it.copy(rtc = reply.rtc, rtcLoading = false) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    rtcLoading = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    fun updateRtcInput(value: String) {
        _state.update { it.copy(rtcInput = value) }
    }

    suspend fun syncDeviceClock(epochSeconds: Long = System.currentTimeMillis() / 1000L) {
        val cur = _state.value
        if (cur.writesDisabled || cur.rtcBusy) return
        validateRtcEpoch(epochSeconds)?.let { err ->
            _state.update { it.copy(feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, err)) }
            return
        }
        _state.update { it.copy(rtcBusy = true, feedback = null) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.setBridgeRtc(gatePhone, bridgeId, BridgeRtcSetRequest(epochSeconds))
            }
            _state.update {
                it.copy(
                    rtc = reply.rtc,
                    rtcBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "Bridge clock synced to ${reply.rtc.iso}."
                    )
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    rtcBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not sync bridge clock: ${formatBridgeAdminError(t)}",
                        offerStatus = true
                    )
                )
            }
        }
    }

    suspend fun setManualRtc() {
        val cur = _state.value
        if (cur.writesDisabled || cur.rtcBusy) return
        val epoch = parseManualRtcEpoch(cur.rtcInput)
        if (epoch == null) {
            _state.update {
                it.copy(
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Enter a valid Unix epoch (seconds) or ISO-8601 date/time."
                    )
                )
            }
            return
        }
        val validationError = validateRtcEpoch(epoch)
        if (validationError != null) {
            _state.update { it.copy(feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, validationError)) }
            return
        }
        _state.update { it.copy(rtcBusy = true, feedback = null) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.setBridgeRtc(gatePhone, bridgeId, BridgeRtcSetRequest(epoch))
            }
            _state.update {
                it.copy(
                    rtc = reply.rtc,
                    rtcInput = "",
                    rtcBusy = false,
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Bridge clock set to ${reply.rtc.iso}.")
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    rtcBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not set bridge clock: ${formatBridgeAdminError(t)}",
                        offerStatus = true
                    )
                )
            }
        }
    }

    fun computeSyslogDiff(stateNow: BridgeAdminUiState = _state.value): BridgeAdminConfigUpdate {
        val cfg = stateNow.config ?: return BridgeAdminConfigUpdate()
        val draft = stateNow.configDraft ?: return BridgeAdminConfigUpdate()
        val enabled = draft.syslogEnabled?.takeIf { it != cfg.syslogEnabled }
        val host = draft.syslogHost?.trim()?.takeIf { it != (cfg.syslogHost ?: "").trim() }
        val port = draft.syslogPort?.takeIf { it != cfg.syslogPort }
        return BridgeAdminConfigUpdate(syslogEnabled = enabled, syslogHost = host, syslogPort = port)
    }

    suspend fun saveSyslog() {
        val cur = _state.value
        val draft = cur.configDraft ?: return
        val diff = computeSyslogDiff(cur)
        val errors = validateBridgeConfigDraft(draft)
        if (cur.writesDisabled || cur.syslogSaving || diff.isEmpty() ||
            errors.containsKey("syslogHost") || errors.containsKey("syslogPort")
        ) {
            return
        }
        _state.update { it.copy(syslogSaving = true, feedback = null) }
        try {
            lockRegistry.withLock(bridgeId) {
                api.updateBridgeConfig(gatePhone, bridgeId, diff)
            }
            _state.update {
                it.copy(
                    syslogSaving = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "Syslog settings applied live (no reboot)."
                    )
                )
            }
            loadConfig()
            onGateBridgesRefreshRequested()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    syslogSaving = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not save Syslog settings: ${formatBridgeAdminError(t)}",
                        offerStatus = true
                    )
                )
            }
        }
    }

    fun updateLogLevelTag(tag: String) {
        _state.update { it.copy(logLevelTag = tag) }
    }

    fun updateLogLevelValue(level: String) {
        _state.update { it.copy(logLevelValue = level) }
    }

    suspend fun applyLogLevel() {
        val cur = _state.value
        if (cur.writesDisabled || cur.logLevelBusy) return
        val tag = cur.logLevelTag.trim().ifEmpty { "*" }
        val tagErr = validateLogLevelTag(tag)
        if (tagErr != null) {
            _state.update { it.copy(feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, tagErr)) }
            return
        }
        _state.update { it.copy(logLevelBusy = true, feedback = null) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.setBridgeLogLevel(gatePhone, bridgeId, BridgeLogLevelRequest(tag, cur.logLevelValue))
            }
            _state.update {
                it.copy(
                    logLevelBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "Log level for ${reply.loglevel.tag} set to ${reply.loglevel.level}."
                    )
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    logLevelBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not set log level: ${formatBridgeAdminError(t)}",
                        offerStatus = true
                    )
                )
            }
        }
    }

    suspend fun loadCoredump() {
        if (!_state.value.adminOk) return
        _state.update { it.copy(coredumpLoading = true) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.getBridgeCoredumpSummary(gatePhone, bridgeId)
            }
            _state.update { it.copy(coredump = reply.coredump, coredumpLoading = false) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    coredumpLoading = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    suspend fun downloadCoredumpBytes(): ByteArray? {
        val cur = _state.value
        if (!cur.adminOk || cur.coredumpBusy) return null
        _state.update { it.copy(coredumpBusy = true, feedback = null) }
        return try {
            val response = lockRegistry.withLock(bridgeId) {
                api.downloadBridgeCoredump(gatePhone, bridgeId)
            }
            if (!response.isSuccessful) {
                error(
                    if (response.code() == 404) {
                        "No core dump stored on bridge."
                    } else {
                        "Core dump download failed (HTTP ${response.code()})."
                    }
                )
            }
            val bytes = response.body()?.use { it.bytes() } ?: ByteArray(0)
            if (bytes.isEmpty()) error("Core dump file was empty.")
            _state.update {
                it.copy(
                    coredumpBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "Core dump downloaded (${bytes.size} bytes)."
                    )
                )
            }
            bytes
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    coredumpBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
            null
        } finally {
            _state.update { it.copy(coredumpBusy = false) }
        }
    }

    suspend fun eraseCoredump() {
        val cur = _state.value
        if (cur.writesDisabled || cur.coredumpBusy) return
        _state.update { it.copy(coredumpBusy = true, feedback = null) }
        try {
            lockRegistry.withLock(bridgeId) {
                api.eraseBridgeCoredump(gatePhone, bridgeId)
            }
            _state.update {
                it.copy(
                    coredump = BridgeCoredumpSummary(present = false, totalBytes = 0L, summary = null),
                    coredumpBusy = false,
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Core dump erased.")
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    coredumpBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        } finally {
            _state.update { it.copy(coredumpBusy = false) }
        }
    }

    // --- E220 (SH-L1A) ---

    suspend fun readE220() {
        val cur = _state.value
        if (!cur.adminOk || cur.e220Loading) return
        _state.update { it.copy(e220Loading = true, e220Error = null) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.getBridgeE220(gatePhone, bridgeId)
            }
            _state.update {
                it.copy(
                    e220Config = reply.e220,
                    e220Draft = reply.e220.toWriteRequest(),
                    e220KeyText = "",
                    e220Loading = false,
                    e220Error = null
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val msg = if (isE220NoReplyError(t)) {
                "SH-L1A did not respond (e220_no_reply). Verify the SH-L1A slide switch is set to Config and the USB cable/power is firmly connected, then try Read Radio again."
            } else {
                formatBridgeAdminError(t)
            }
            _state.update { it.copy(e220Loading = false, e220Error = msg) }
        }
    }

    fun updateE220Draft(transform: (BridgeE220WriteRequest) -> BridgeE220WriteRequest) {
        _state.update { cur ->
            val draft = cur.e220Draft ?: return@update cur
            cur.copy(e220Draft = transform(draft))
        }
    }

    fun updateE220KeyText(value: String) {
        _state.update { it.copy(e220KeyText = value) }
    }

    fun applyDoorkingE220Preset() {
        updateE220Draft { com.doorking.gate.core.network.applyDoorKingE220Preset(it) }
    }

    suspend fun saveE220() {
        val cur = _state.value
        val cfg = cur.e220Config ?: return
        val draft = cur.e220Draft ?: return
        if (cur.writesDisabled || cur.e220Saving) return
        val maxCh = getE220BandInfo(cfg.bandCode, cfg.freqKhz).maxChannel
        val errs = validateE220Draft(draft, maxCh, cur.e220KeyText)
        if (errs.isNotEmpty()) return

        val req = buildE220WriteRequest(draft, cur.e220KeyText)
        _state.update { it.copy(e220Saving = true, e220Error = null) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.updateBridgeE220(gatePhone, bridgeId, req)
            }
            _state.update {
                it.copy(
                    e220Config = reply.e220,
                    e220Draft = reply.e220.toWriteRequest(),
                    e220KeyText = "",
                    e220Saving = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "SH-L1A E220 configuration saved. Flip the slide switch back to Data."
                    )
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val msg = if (isE220NoReplyError(t)) {
                "SH-L1A did not respond (e220_no_reply). Verify the SH-L1A slide switch is set to Config before saving."
            } else {
                formatBridgeAdminError(t)
            }
            _state.update { it.copy(e220Saving = false, e220Error = msg) }
        }
    }

    // --- Waveshare Radio & AT ---

    suspend fun loadRadio() {
        if (!_state.value.adminOk) return
        _state.update { it.copy(radioLoading = true) }
        try {
            // Server-only GET .../radio bypasses BridgeAdminLockRegistry.
            val info = api.getBridgeRadio(gatePhone, bridgeId)
            val initialDraft = info.live ?: info.cached ?: BridgeRadioSettings()
            _state.update {
                it.copy(
                    radioInfo = info,
                    radioDraft = initialDraft,
                    radioLoading = false
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    radioLoading = false,
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(t))
                )
            }
        }
    }

    fun updateRadioDraft(transform: (BridgeRadioSettings) -> BridgeRadioSettings) {
        _state.update { it.copy(radioDraft = transform(it.radioDraft)) }
    }

    fun setRadioAck(ack: Boolean) {
        _state.update { it.copy(radioAck = ack) }
    }

    fun updateAtText(text: String) {
        _state.update { it.copy(atText = text) }
    }

    fun setAtAck(ack: Boolean) {
        _state.update { it.copy(atAck = ack) }
    }

    suspend fun saveRadioSettings() {
        val cur = _state.value
        if (cur.writesDisabled || cur.radioBusy || !cur.radioAck) return
        // Only changed fields are sent: each one costs an AT command and the server accepts at most eight.
        val change = buildRadioSettingsDiff(cur.radioInfo?.let { it.live ?: it.cached }, cur.radioDraft)
        if (change.count == 0) {
            _state.update {
                it.copy(feedback = BridgeFeedback(BridgeFeedbackSeverity.INFO, "No radio changes to save."))
            }
            return
        }
        if (change.tooMany) {
            _state.update {
                it.copy(
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Change at most 8 radio settings at a time, then save again."
                    )
                )
            }
            return
        }
        val req = change.diff.copy(farUnitAcknowledged = true)
        _state.update { it.copy(radioBusy = true, feedback = null) }
        try {
            val res = lockRegistry.withLock(bridgeId) {
                api.updateBridgeRadio(gatePhone, bridgeId, req)
            }
            _state.update {
                it.copy(
                    radioBusy = false,
                    atResults = res.results.ifEmpty { null },
                    feedback = BridgeFeedback(
                        if (res.ok) BridgeFeedbackSeverity.SUCCESS else BridgeFeedbackSeverity.WARNING,
                        if (res.ok) "Radio settings applied." else "Radio update did not complete."
                    )
                )
            }
            loadRadio()
            loadStatus()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    radioBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    suspend fun runRadioAtCommands() {
        val cur = _state.value
        if (cur.writesDisabled || cur.radioBusy) return
        val rawLines = cur.atText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (rawLines.isEmpty()) return
        val batch = validateRc9AtCommands(rawLines)
        if (!batch.valid) {
            val message =
                batch.listError
                    ?: batch.errors.entries.first().let { (index, reason) -> "${batch.commands[index]}: $reason" }
            _state.update { it.copy(feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, message)) }
            return
        }
        val normalized = batch.commands
        val hasSet = normalized.any { '=' in it }
        if (hasSet && !cur.atAck) {
            _state.update {
                it.copy(
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Confirm far-unit compatibility before running AT write commands."
                    )
                )
            }
            return
        }
        _state.update { it.copy(radioBusy = true, feedback = null) }
        try {
            val res = lockRegistry.withLock(bridgeId) {
                api.runBridgeRadioAt(
                    gatePhone,
                    bridgeId,
                    BridgeRadioAtRequest(normalized, farUnitAcknowledged = hasSet)
                )
            }
            _state.update {
                it.copy(
                    radioBusy = false,
                    atResults = res.results,
                    feedback = BridgeFeedback(
                        if (res.ok) BridgeFeedbackSeverity.SUCCESS else BridgeFeedbackSeverity.WARNING,
                        if (res.ok) "AT command(s) executed." else "One or more AT commands returned an error."
                    )
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    radioBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    suspend fun recoverRadio() {
        val cur = _state.value
        if (cur.writesDisabled || cur.recoverBusy) return
        _state.update { it.copy(recoverBusy = true, feedback = null) }
        try {
            val res = lockRegistry.withLock(bridgeId) {
                api.recoverBridgeRadio(gatePhone, bridgeId)
            }
            _state.update {
                it.copy(
                    recoverBusy = false,
                    atResults = res.results.ifEmpty { it.atResults },
                    feedback = BridgeFeedback(
                        if (res.ok) BridgeFeedbackSeverity.SUCCESS else BridgeFeedbackSeverity.WARNING,
                        if (res.ok) "Radio recovered." else "Radio recovery did not complete."
                    )
                )
            }
            loadStatus()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    recoverBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    suspend fun restartBridge() {
        val cur = _state.value
        if (cur.writesDisabled || cur.restartBusy) return
        _state.update { it.copy(restartBusy = true, feedback = null) }
        try {
            lockRegistry.withLock(bridgeId) {
                api.restartBridge(gatePhone, bridgeId)
            }
            _state.update {
                it.copy(
                    restartBusy = false,
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.INFO, "Bridge is restarting…")
                )
            }
            onMessage("Bridge is restarting.")
            onGateBridgesRefreshRequested()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    restartBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        formatBridgeAdminError(t),
                        offerStatus = true
                    )
                )
            }
        }
    }

    // --- Local sign-in & break-glass ---

    fun setGrantTtlS(ttlS: Int) {
        _state.update { it.copy(grantTtlS = ttlS) }
    }

    suspend fun issueLocalAuthGrant() {
        val cur = _state.value
        if (cur.writesDisabled || cur.grantBusy) return
        val requestTab = cur.selectedTab
        _state.update { it.copy(grantBusy = true, feedback = null) }
        try {
            val grant = lockRegistry.withLock(bridgeId) {
                api.createBridgeLocalAuthGrant(gatePhone, bridgeId, BridgeLocalAuthGrantRequest(ttlS = cur.grantTtlS))
            }
            var published = false
            _state.update {
                if (it.selectedTab != requestTab) {
                    published = false
                    it.copy(grantBusy = false)
                } else {
                    published = true
                    it.copy(
                        grantBusy = false,
                        grantResult = grant,
                        feedback = BridgeFeedback(
                            BridgeFeedbackSeverity.SUCCESS,
                            "Issued one-time Security 2 grant (${grant.ttlS}s TTL)."
                        )
                    )
                }
            }
            if (published) scheduleCredentialClear()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    grantBusy = false,
                    feedback = if (it.selectedTab == requestTab) {
                        BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(t))
                    } else {
                        it.feedback
                    }
                )
            }
        }
    }

    suspend fun revealBreakGlass() {
        val cur = _state.value
        if (cur.bridge.online || cur.breakGlassBusy) return
        val requestTab = cur.selectedTab
        _state.update { it.copy(breakGlassBusy = true, feedback = null) }
        try {
            val reveal = api.revealBridgeLocalUser(gatePhone, bridgeId)
            var published = false
            _state.update {
                if (it.selectedTab != requestTab) {
                    published = false
                    it.copy(breakGlassBusy = false)
                } else {
                    published = true
                    it.copy(
                        breakGlassBusy = false,
                        breakGlassResult = reveal,
                        feedback = BridgeFeedback(
                            BridgeFeedbackSeverity.WARNING,
                            "Offline break-glass password revealed and audit-logged."
                        )
                    )
                }
            }
            if (published) scheduleCredentialClear()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    breakGlassBusy = false,
                    feedback = if (it.selectedTab == requestTab) {
                        BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(t))
                    } else {
                        it.feedback
                    }
                )
            }
        }
    }

    // --- Firmware OTA ---

    fun selectReleaseId(id: String) {
        _state.update { it.copy(selectedReleaseId = id) }
    }

    suspend fun loadOtaData(preferredReleaseId: String? = null) {
        _state.update { it.copy(otaReleasesLoading = true, ghLoading = true) }
        val variant = _state.value.bridge.boardVariant
        try {
            coroutineScope {
                val otaJob =
                    async { runCatchingNonFatal { api.getBridgeOtaStatus(gatePhone, bridgeId) }.getOrNull()?.ota }
                val relJob = async {
                    runCatchingNonFatal { api.listBridgeOtaReleases(boardVariant = variant, gatePhone = gatePhone) }
                        .getOrNull()?.releases
                }
                val ghJob = async { runCatchingNonFatal { api.getGithubBridgeOtaLatest() }.getOrNull() }
                val ota = otaJob.await()
                val rels = relJob.await()
                val gh = ghJob.await()
                _state.update { cur ->
                    val nextSelected = preferredReleaseId?.takeIf { id -> rels?.any { it.id == id } == true }
                        ?: cur.selectedReleaseId.takeIf { id -> rels?.any { it.id == id } == true }
                        ?: rels?.firstOrNull()?.id.orEmpty()
                    cur.copy(
                        otaStatus = ota ?: cur.otaStatus,
                        otaReleases = rels ?: cur.otaReleases,
                        selectedReleaseId = nextSelected,
                        ghLatest = gh ?: cur.ghLatest,
                        otaReleasesLoading = false,
                        ghLoading = false
                    )
                }
            }
            if (_state.value.otaActive) {
                startOtaPolling()
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update { it.copy(otaReleasesLoading = false, ghLoading = false) }
        }
    }

    suspend fun importGithubLatest() {
        val cur = _state.value
        val latest = cur.ghLatest ?: return
        val boardVariant = cur.bridge.boardVariant ?: return
        if (cur.ghImporting) return
        _state.update { it.copy(ghImporting = true, feedback = null) }
        try {
            val reply = api.importGithubBridgeOta(
                GithubBridgeOtaImportRequest(tag = latest.tag, boardVariant = boardVariant)
            )
            val targetRelease = reply.imported.firstOrNull { it.boardVariant == boardVariant }
                ?: reply.skipped.firstOrNull { it.boardVariant == boardVariant }
                ?: reply.imported.firstOrNull()
                ?: reply.skipped.firstOrNull()
            val versionLabel = normalizeFirmwareVersion(targetRelease?.version ?: latest.version)
            _state.update {
                it.copy(
                    ghImporting = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "Pulled firmware v$versionLabel from GitHub onto the server."
                    )
                )
            }
            loadOtaData(preferredReleaseId = targetRelease?.id)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    ghImporting = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not pull release from GitHub: ${formatBridgeAdminError(t)}"
                    )
                )
            }
        }
    }

    fun updateCustomOtaVersion(value: String) =
        _state.update { it.copy(customOtaVersion = value, customOtaError = null) }
    fun updateCustomOtaNotes(value: String) = _state.update { it.copy(customOtaNotes = value, customOtaError = null) }
    fun updateCustomOtaFile(uri: String?, fileName: String) =
        _state.update { it.copy(customOtaUri = uri, customOtaFileName = fileName, customOtaError = null) }
    fun updateCustomOtaGlobal(global: Boolean) = _state.update {
        it.copy(customOtaGlobal = global && it.isServerAdmin, customOtaError = null)
    }
    fun setCustomOtaError(message: String?) = _state.update { it.copy(customOtaError = message) }

    suspend fun uploadGateCustomOta(
        version: String,
        binaryBase64: String,
        notes: String? = null,
        global: Boolean = _state.value.customOtaGlobal
    ) {
        val cur = _state.value
        if (global && !cur.isServerAdmin) {
            _state.update {
                it.copy(
                    customOtaError = "Only server administrators can upload global firmware releases.",
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Only server administrators can upload global firmware releases."
                    )
                )
            }
            return
        }
        val boardVariant = cur.bridge.boardVariant?.takeIf { it.isNotBlank() } ?: return
        val cleanVersion = version.trim()
        if (cleanVersion.isEmpty() || binaryBase64.isBlank() || cur.customOtaBusy) return
        _state.update { it.copy(customOtaBusy = true, customOtaError = null, feedback = null) }
        try {
            val body = UploadGateBridgeOtaRequest(
                version = cleanVersion,
                boardVariant = boardVariant,
                binaryBase64 = binaryBase64,
                notes = notes?.trim()?.takeIf { it.isNotEmpty() }
            )
            val reply = if (global) {
                api.uploadGlobalBridgeOtaRelease(body)
            } else {
                api.uploadGateBridgeOtaRelease(phone = gatePhone, body = body)
            }
            val uploaded = reply.release
            val scopeLabel = if (global) "global" else "gate"
            val displayVersion = normalizeFirmwareVersion(uploaded.version.ifBlank { cleanVersion })
            _state.update {
                it.copy(
                    customOtaBusy = false,
                    customOtaVersion = "",
                    customOtaNotes = "",
                    customOtaUri = null,
                    customOtaFileName = "",
                    customOtaGlobal = false,
                    customOtaError = null,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.SUCCESS,
                        "Uploaded $scopeLabel firmware v$displayVersion."
                    )
                )
            }
            loadOtaData(preferredReleaseId = uploaded.id)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val msg = formatBridgeAdminError(t)
            _state.update {
                it.copy(
                    customOtaBusy = false,
                    customOtaError = msg,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not upload firmware release: $msg"
                    )
                )
            }
        } finally {
            _state.update { it.copy(customOtaBusy = false) }
        }
    }

    suspend fun startOta(release: BridgeOtaRelease) {
        val cur = _state.value
        if (cur.writesDisabled || cur.otaBusy) return
        _state.update { it.copy(otaBusy = true, feedback = null) }
        try {
            val reply = lockRegistry.withLock(bridgeId) {
                api.startBridgeOta(gatePhone, bridgeId, BridgeOtaStartRequest(release.id))
            }
            val targetVersion = normalizeFirmwareVersion(reply.version.ifBlank { release.version })
            _state.update {
                it.copy(
                    otaBusy = false,
                    waitingForOtaVersion = targetVersion,
                    otaStatus = BridgeOtaStatus(
                        deviceId = bridgeId,
                        state = reply.status.ifBlank { "starting" },
                        releaseId = reply.releaseId,
                        version = reply.version,
                        boardVariant = reply.boardVariant,
                        bytes = 0L,
                        total = release.sizeBytes,
                        percent = 0
                    ),
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.INFO, "Started OTA update to v$targetVersion…")
                )
            }
            onMessage("Bridge update started.")
            startOtaPolling()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    otaBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not start OTA update: ${formatBridgeAdminError(t)}"
                    )
                )
            }
        }
    }

    suspend fun abortOta() {
        val cur = _state.value
        if (cur.otaBusy) return
        otaPollJob?.cancel()
        otaPollJob = null
        reconnectPollJob?.cancel()
        reconnectPollJob = null
        _state.update { it.copy(otaBusy = true, feedback = null) }
        try {
            lockRegistry.withLock(bridgeId) {
                api.abortBridgeOta(gatePhone, bridgeId)
            }
            val next = runCatchingNonFatal { api.getBridgeOtaStatus(gatePhone, bridgeId).ota }.getOrNull()
            _state.update {
                it.copy(
                    otaBusy = false,
                    otaStatus = next ?: it.otaStatus,
                    waitingForOtaVersion = null,
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.WARNING, "OTA abort requested.")
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    otaBusy = false,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.ERROR,
                        "Could not abort OTA: ${formatBridgeAdminError(t)}"
                    )
                )
            }
        }
    }

    fun startOtaPolling() {
        if (disposed) return
        otaPollJob?.cancel()
        otaPollJob = scope.launch {
            var waitMs = pollOtaDelayMs
            var polls = 0
            while (polls < pollOtaMaxPolls) {
                delay(waitMs)
                polls += 1
                // Server-only GET .../ota/status MUST bypass BridgeAdminLockRegistry so polling never starves.
                val next = runCatchingNonFatal {
                    api.getBridgeOtaStatus(gatePhone, bridgeId).ota
                }.getOrNull()
                if (next != null) {
                    waitMs = pollOtaDelayMs
                    _state.update { it.copy(otaStatus = next) }
                    if (next.state in BridgeAdminUiState.TERMINAL_OTA_STATES) {
                        if (next.state !in OTA_STATES_WITH_OWN_OUTCOME) {
                            // aborted / idle / none / completed / cancelled: stop showing the "waiting for bridge" spinner.
                            _state.update { it.copy(waitingForOtaVersion = null) }
                        }
                        if (next.state == "succeeded") {
                            val targetVer = normalizeFirmwareVersion(next.version ?: _state.value.waitingForOtaVersion)
                            val curVer = normalizeFirmwareVersion(_state.value.bridge.firmware)
                            if (targetVer.isNotEmpty() && (!_state.value.bridge.online || curVer != targetVer)) {
                                _state.update { it.copy(waitingForOtaVersion = targetVer) }
                                startReconnectPolling(targetVer)
                            } else {
                                _state.update {
                                    it.copy(
                                        waitingForOtaVersion = null,
                                        feedback = BridgeFeedback(
                                            BridgeFeedbackSeverity.SUCCESS,
                                            "Firmware update installed and online."
                                        )
                                    )
                                }
                                loadStatus()
                                onGateBridgesRefreshRequested()
                            }
                        } else if (next.state == "failed" || next.state == "error") {
                            _state.update {
                                it.copy(
                                    waitingForOtaVersion = null,
                                    feedback = BridgeFeedback(
                                        BridgeFeedbackSeverity.ERROR,
                                        next.error?.takeIf { e -> e.isNotBlank() } ?: "Bridge OTA update failed."
                                    )
                                )
                            }
                        }
                        return@launch
                    }
                } else {
                    waitMs = (waitMs * 2).coerceAtMost(pollOtaMaxBackoffMs)
                }
            }
            _state.update {
                it.copy(
                    waitingForOtaVersion = null,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.WARNING,
                        "Stopped waiting for the firmware update. Tap Refresh to check the bridge."
                    )
                )
            }
        }
    }

    fun startReconnectPolling(targetVersion: String) {
        if (disposed) return
        val normalizedTarget = normalizeFirmwareVersion(targetVersion)
        if (normalizedTarget.isEmpty()) return
        reconnectPollJob?.cancel()
        reconnectPollJob = scope.launch {
            for (poll in 1..MAX_RECONNECT_POLLS) {
                delay(pollReconnectDelayMs)
                // Server-only GET .../bridges bypasses BridgeAdminLockRegistry.
                val list = runCatchingNonFatal { api.listBridges(gatePhone) }.getOrNull() ?: continue
                val updated = list.bridges.firstOrNull { it.id == bridgeId } ?: continue
                _state.update { it.copy(bridge = it.bridge.mergedWithListEntry(updated)) }
                if (updated.online && normalizeFirmwareVersion(updated.firmware) == normalizedTarget) {
                    _state.update {
                        it.copy(
                            waitingForOtaVersion = null,
                            feedback = BridgeFeedback(
                                BridgeFeedbackSeverity.SUCCESS,
                                "Firmware v$normalizedTarget installed and online."
                            )
                        )
                    }
                    loadStatus()
                    onGateBridgesRefreshRequested()
                    return@launch
                }
            }
            onGateBridgesRefreshRequested()
            _state.update {
                it.copy(
                    waitingForOtaVersion = null,
                    feedback = BridgeFeedback(
                        BridgeFeedbackSeverity.WARNING,
                        "Bridge did not report v$normalizedTarget within ${(MAX_RECONNECT_POLLS * pollReconnectDelayMs) / 1000}s."
                    )
                )
            }
        }
    }

    // --- Audit ---

    suspend fun loadAudit(before: Long? = null) {
        if (_state.value.auditLoading) return
        _state.update { it.copy(auditLoading = true) }
        try {
            val page = api.getBridgeAudit(gatePhone, bridgeId, limit = 50, before = before)
            _state.update { cur ->
                val merged = if (before == null) page.entries else cur.auditEvents.orEmpty() + page.entries
                cur.copy(
                    auditEvents = merged,
                    auditNextBefore = page.nextBefore,
                    auditLoading = false
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update {
                it.copy(
                    auditLoading = false,
                    feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, formatBridgeAdminError(t))
                )
            }
        }
    }

    fun dispose() {
        disposed = true
        trialPollJob?.cancel()
        otaPollJob?.cancel()
        reconnectPollJob?.cancel()
        credentialClearJob?.cancel()
    }

    companion object {
        const val MAX_TRIAL_POLLS = 120
        const val MAX_RECONNECT_POLLS = 20

        // About 30 minutes at the 3 s base cadence; backoff stretches this rather than shortening it.
        const val MAX_OTA_POLLS = 600
        private val OTA_STATES_WITH_OWN_OUTCOME = setOf("succeeded", "failed", "error")

        // Maps a finished settings trial to user-facing severity and text (none = bridge has no trial on record).
        internal fun trialOutcome(status: BridgeConfigTrialStatus): Pair<BridgeFeedbackSeverity, String> =
            when (status.status) {
                "committed" -> BridgeFeedbackSeverity.SUCCESS to "Bridge reconnected and kept the new settings."

                "reverted" ->
                    BridgeFeedbackSeverity.WARNING to
                        "Bridge did not confirm the new settings, so they were reverted."

                "timed_out" ->
                    BridgeFeedbackSeverity.WARNING to
                        "The settings trial timed out. Check the bridge's current settings before trying again."

                "failed" -> BridgeFeedbackSeverity.WARNING to (status.error ?: "Settings trial failed.")

                else ->
                    BridgeFeedbackSeverity.WARNING to
                        "No settings trial is running. Tap Refresh to see the bridge's current settings."
            }
    }
}

/** Result of 1-click Save & Claim in [BridgeProvisionSheet] (`pending/:id` polling + `registerBridge`). */
sealed interface SaveAndClaimResult {
    data class Claimed(val bridge: BridgeDeviceInfo, val assigned: Boolean, val revision: String? = null) :
        SaveAndClaimResult

    data object AlreadyRegistered : SaveAndClaimResult
    data class Timeout(val maxWaitSec: Int) : SaveAndClaimResult
}

/**
 * Pure Kotlin controller for 1-click Save & Claim (`configure` -> `GET .../bridges/pending/{id}`
 * every 2 s up to 60 s after configure or 30 s if already configured -> `POST .../bridges`).
 */
class BridgeSaveAndClaimController(
    private val api: DoorkingApi,
    private val pollIntervalMs: Long = 2_000L,
    private val postConfigureMaxWaitMs: Long = 60_000L,
    private val alreadyConfiguredMaxWaitMs: Long = 30_000L
) {
    suspend fun saveAndClaim(
        gatePhone: String,
        deviceId: String,
        name: String,
        claimCode: String,
        assign: Boolean,
        needsConfigure: Boolean,
        expectedRevision: String? = null,
        onConfigure: suspend () -> Unit,
        onProgressText: (String) -> Unit = {}
    ): SaveAndClaimResult {
        val formattedCode = formatClaimCode(claimCode)
            ?: error("Enter a valid 8-character claim code (XXXX-XXXX).")
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Enter a bridge name." }
        if (assign) {
            require(!expectedRevision.isNullOrBlank()) {
                "Gate connection settings are not loaded yet. Reload and try again."
            }
        }

        if (needsConfigure) {
            onConfigure()
            onProgressText("Saved settings — waiting for bridge to restart and connect to server...")
        }

        val maxWaitMs = if (needsConfigure) postConfigureMaxWaitMs else alreadyConfiguredMaxWaitMs
        var elapsedMs = 0L

        if (!needsConfigure) {
            val initial = runCatchingNonFatal { api.getPendingBridgeStatus(gatePhone, deviceId) }.getOrNull()
            if (initial?.alreadyRegistered == true) return SaveAndClaimResult.AlreadyRegistered
            if (initial?.ready == true) {
                return registerAndWrap(gatePhone, deviceId, cleanName, formattedCode, assign, expectedRevision)
            }
            onProgressText("Waiting for bridge to connect to server… (0s)")
        }

        while (elapsedMs < maxWaitMs) {
            delay(pollIntervalMs)
            elapsedMs += pollIntervalMs
            val elapsedSec = maxOf(1, (elapsedMs / 1000L).toInt())
            onProgressText("Waiting for bridge to connect to server… (${elapsedSec}s)")
            val status = runCatchingNonFatal { api.getPendingBridgeStatus(gatePhone, deviceId) }.getOrNull() ?: continue
            if (status.alreadyRegistered == true) return SaveAndClaimResult.AlreadyRegistered
            if (status.ready) {
                return registerAndWrap(gatePhone, deviceId, cleanName, formattedCode, assign, expectedRevision)
            }
        }
        return SaveAndClaimResult.Timeout((maxWaitMs / 1000L).toInt())
    }

    private suspend fun registerAndWrap(
        gatePhone: String,
        deviceId: String,
        cleanName: String,
        formattedCode: String,
        assign: Boolean,
        expectedRevision: String?
    ): SaveAndClaimResult.Claimed {
        val reply = if (assign) {
            when (
                val res = com.doorking.gate.feature.admin.GateResourcesRegistry.forGate(gatePhone)
                    .registerBridgeAssigned(api, deviceId, cleanName, formattedCode, expectedRevision)
            ) {
                is com.doorking.gate.feature.admin.ResourceSaveResult.Ok -> res.data
                is com.doorking.gate.feature.admin.ResourceSaveResult.Conflict -> error(res.message)
                is com.doorking.gate.feature.admin.ResourceSaveResult.Failed -> error(res.message)
            }
        } else {
            api.registerBridge(
                gatePhone,
                BridgeRegisterRequest(
                    deviceId = deviceId,
                    name = cleanName,
                    claimCode = formattedCode,
                    assign = false
                )
            )
        }
        return SaveAndClaimResult.Claimed(
            bridge = reply.bridge ?: BridgeDeviceInfo(id = deviceId, name = cleanName),
            assigned = assign,
            revision = reply.revision
        )
    }
}

/** Downloads a GitHub or server OTA `.bin` image for local BLE/LAN flashing. */
suspend fun downloadBridgeAppBinary(
    api: DoorkingApi,
    gatePhone: String,
    boardVariant: String,
    releaseId: String? = null,
    version: String? = null
) = if (!releaseId.isNullOrBlank()) {
    api.downloadBridgeOtaReleaseBinary(gatePhone, releaseId)
        .toBridgeAppBinaryDownload(fallbackVariant = boardVariant, fallbackVersion = version)
} else {
    api.downloadGithubBridgeAppBinary(gatePhone, variant = boardVariant, version = version)
        .toBridgeAppBinaryDownload(fallbackVariant = boardVariant, fallbackVersion = version)
}
