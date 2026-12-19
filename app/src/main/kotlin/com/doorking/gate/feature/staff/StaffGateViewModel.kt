package com.doorking.gate.feature.staff

import android.os.Trace
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.BulkResidentsRequest
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.ConflictDecisionRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateEventStream
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateStreamEvent
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.InstructionsPdfRequest
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.PullRequest
import com.doorking.gate.core.network.RelayDto
import com.doorking.gate.core.network.RelayTimerDto
import com.doorking.gate.core.network.ResidentNoteRequest
import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.core.network.ResidentsReply
import com.doorking.gate.core.network.SendPreviewDto
import com.doorking.gate.core.network.ServerNotConfiguredException
import com.doorking.gate.core.network.SnapshotMinuteDto
import com.doorking.gate.core.network.SnapshotRunDto
import com.doorking.gate.core.network.SnapshotRunRequest
import com.doorking.gate.core.network.SseHttpException
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.network.changedRelayNameSettings
import com.doorking.gate.core.network.normalize1812RelayName
import com.doorking.gate.core.network.isManualRelayRefreshOnly
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.push.PerfTraceHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

data class StaffLiveState(
    val job: JobDto? = null,
    val relays: List<RelayDto> = emptyList(),
    val relayTimers: List<RelayTimerDto> = emptyList(),
    val relaysCheckedAt: String = "",
    val relaysBusy: Boolean = false,
)

data class StaffGateUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val residentsReply: ResidentsReply? = null,
    val transactions: List<TransactionRowDto> = emptyList(),
    val visibleTransactions: List<TransactionRowDto> = emptyList(),
    val txNextBefore: Long? = null,
    val loadingOlderTx: Boolean = false,
    val prefs: GatePrefsDto = GatePrefsDto(),
    val cameras: CameraSettingsDto? = null,
    val snapshots: Map<String, SnapshotMinuteDto> = emptyMap(),
    val snapRun: SnapshotRunDto? = null,
    val job: JobDto? = null,
    val relays: List<RelayDto> = emptyList(),
    val relayTimers: List<RelayTimerDto> = emptyList(),
    val relaysCheckedAt: String = "",
    val relaysBusy: Boolean = false,
    val sendPreview: SendPreviewDto? = null,
    val sendPreviewBusy: Boolean = false,
    val connType: String = GateConnTypes.DEFAULT,
    val capabilities: GateCapabilities = GateCapabilities(),
    val editBusy: Boolean = false,
    val bannerMessage: String? = null,
    val error: String? = null,
) {
    val supportsServerInitiated: Boolean
        get() = GateConnTypes.supportsServerInitiated(connType, capabilities)

    val supportsLiveRelays: Boolean
        get() = capabilities.liveRelays && connType != GateConnTypes.LOCAL_SERIAL

    val isSeries1812: Boolean
        get() = GateSystemFamilies.isSeries1812(capabilities.systemFamily)

    val isManualRelayRefreshOnly: Boolean
        get() = isManualRelayRefreshOnly(capabilities.systemFamily, connType)
}

class StaffGateViewModel(
    val gatePhone: String,
    private val api: DoorkingApi,
    private val sessionStorage: SessionStorage,
    private val sseClient: GateEventStream? = null,
    private val pollIntervalMs: Long = 2_000L,
    private val snapPollIntervalMs: Long = 2_500L,
    private val resumeRefreshMinIntervalMs: Long = 15_000L,
    private val sseReconnectBaseMs: Long = 2_000L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val traceStarter: (String) -> PerfTraceHandle? = { null },
) : ViewModel() {

    private val _uiState = MutableStateFlow(StaffGateUiState())
    val uiState: StateFlow<StaffGateUiState> = _uiState.asStateFlow()

    private val _liveState = MutableStateFlow(StaffLiveState())
    val liveState: StateFlow<StaffLiveState> = _liveState.asStateFlow()

    private var loadJob: Job? = null
    private var sseJob: Job? = null
    private var jobPoll: Job? = null
    private var snapPoll: Job? = null
    private var active: Boolean = false
    private var sseDisabled: Boolean = false
    private var sseFallbackPollingAllowed: Boolean = (sseClient == null)
    private var expectingJobStart: Boolean = false
    private var hasLoadedOnce: Boolean = false
    private var lastJobRefreshMs: Long = Long.MIN_VALUE

    init {
        loadAll(initial = true)
    }

    fun setActive(isActive: Boolean) {
        val wasActive = active
        active = isActive
        if (!isActive) {
            sseJob?.cancel()
            sseJob = null
            jobPoll?.cancel()
            jobPoll = null
            snapPoll?.cancel()
            snapPoll = null
        } else if (!wasActive) {
            if (sseClient != null && !sseDisabled) {
                startGateSse()
            } else if (sseDisabled) {
                sseFallbackPollingAllowed = true
            }
            val resumeJob = _liveState.value.job?.state == "running"
            val resumeSnap = _uiState.value.snapRun?.state == "running"
            if (resumeJob && sseFallbackPollingAllowed) startJobPolling()
            if (resumeSnap) startSnapPolling()
            if (!resumeJob && !resumeSnap && hasLoadedOnce) {
                val elapsed = if (lastJobRefreshMs == Long.MIN_VALUE) {
                    Long.MAX_VALUE
                } else {
                    clockMs() - lastJobRefreshMs
                }
                if (elapsed >= resumeRefreshMinIntervalMs) {
                    refreshJob()
                }
            }
        }
    }

    fun serverUrl(): String = sessionStorage.currentServerUrl()

    fun setGateCapabilities(connType: String, capabilities: GateCapabilities) {
        val current = _uiState.value
        if (current.connType == connType && current.capabilities == capabilities) return
        _uiState.value = current.copy(connType = connType, capabilities = capabilities)
        if (!capabilities.liveRelays || connType == GateConnTypes.LOCAL_SERIAL) {
            _liveState.value = _liveState.value.copy(
                relays = emptyList(),
                relayTimers = emptyList(),
                relaysCheckedAt = "",
                relaysBusy = false,
            )
        }
    }

    fun loadAll(initial: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val traceCookie = TRACE_COOKIE.incrementAndGet()
            runCatching { Trace.beginAsyncSection("Doorking:StaffLoadAll", traceCookie) }
            try {
                _uiState.value = _uiState.value.copy(
                    loading = initial,
                    refreshing = !initial,
                    error = null,
                )
                runCatchingNonFatal {
                    coroutineScope {
                        val resDeferred = async {
                            val dirTrace = traceStarter("screen_refresh")?.apply {
                                putAttribute("screen", "staff_directory")
                            }
                            var dirOutcome = "error"
                            try {
                                val res = runCatchingNonFatal { api.getResidents(gatePhone) }
                                res.onSuccess { reply ->
                                    dirOutcome = "ok"
                                    dirTrace?.putMetric("items", reply.rows.size.toLong())
                                }
                                res.getOrNull()
                            } finally {
                                dirTrace?.putAttribute("outcome", dirOutcome)
                                dirTrace?.stop()
                            }
                        }
                        val dataDeferred = async {
                            val txTrace = traceStarter("screen_refresh")?.apply {
                                putAttribute("screen", "staff_transactions")
                            }
                            var txOutcome = "error"
                            try {
                                val res = runCatchingNonFatal { api.getData(gatePhone) }
                                res.onSuccess { reply ->
                                    txOutcome = "ok"
                                    txTrace?.putMetric("items", reply.transactions?.rows.orEmpty().size.toLong())
                                }
                                res.getOrNull()
                            } finally {
                                txTrace?.putAttribute("outcome", txOutcome)
                                txTrace?.stop()
                            }
                        }
                        val prefsDeferred = async { runCatchingNonFatal { api.getPrefs(gatePhone) }.getOrDefault(GatePrefsDto()) }
                        val camsDeferred = async { runCatchingNonFatal { api.getCameras(gatePhone).settings }.getOrNull() }
                        val snapsDeferred = async { runCatchingNonFatal { api.getSnapshots(gatePhone) }.getOrNull() }
                        val jobDeferred = async { runCatchingNonFatal { api.getJob(gatePhone) }.getOrNull() }
                        val data = dataDeferred.await()
                        val snapsReply = snapsDeferred.await()
                        val rawTransactions = data?.transactions?.rows.orEmpty()
                        val visibleTransactions = withContext(Dispatchers.Default) {
                            hidePortalHoldNoise(rawTransactions)
                        }
                        LoadedGateBundle(
                            resDeferred.await(),
                            rawTransactions,
                            visibleTransactions,
                            data?.transactions?.next,
                            prefsDeferred.await(),
                            camsDeferred.await(),
                            snapsReply?.snapshots.orEmpty(),
                            snapsReply?.run,
                            jobDeferred.await(),
                        )
                    }
                }
                    .onSuccess { b ->
                        hasLoadedOnce = true
                        lastJobRefreshMs = clockMs()
                        expectingJobStart = false
                        _liveState.value = _liveState.value.copy(job = b.job)
                        _uiState.value = _uiState.value.copy(
                            loading = false,
                            refreshing = false,
                            residentsReply = b.residents,
                            transactions = b.transactions,
                            visibleTransactions = b.visibleTransactions,
                            txNextBefore = b.txNextBefore,
                            prefs = b.prefs,
                            cameras = b.cameras,
                            snapshots = b.snapshots,
                            snapRun = b.snapRun,
                        )
                        if (b.job?.state == "running" && sseFallbackPollingAllowed) startJobPolling()
                        if (b.snapRun?.state == "running") startSnapPolling()
                    }
                    .onFailure { err ->
                        _uiState.value = _uiState.value.copy(
                            loading = false,
                            refreshing = false,
                            error = ApiClientFactory.parseErrorMessage(err),
                        )
                    }
            } finally {
                runCatching { Trace.endAsyncSection("Doorking:StaffLoadAll", traceCookie) }
            }
        }
    }

    fun loadOlderTransactions() {
        val before = _uiState.value.txNextBefore ?: return
        if (_uiState.value.loadingOlderTx) return
        viewModelScope.launch {
            val txTrace = traceStarter("screen_refresh")?.apply {
                putAttribute("screen", "staff_transactions")
            }
            var txOutcome = "error"
            try {
                _uiState.value = _uiState.value.copy(loadingOlderTx = true)
                runCatchingNonFatal { api.getData(gatePhone, before = before).transactions }
                    .onSuccess { page ->
                        val pageRows = page?.rows.orEmpty()
                        txOutcome = "ok"
                        txTrace?.putMetric("items", pageRows.size.toLong())
                        val merged = _uiState.value.transactions + pageRows
                        val visible = withContext(Dispatchers.Default) {
                            hidePortalHoldNoise(merged)
                        }
                        _uiState.value = _uiState.value.copy(
                            loadingOlderTx = false,
                            transactions = merged,
                            visibleTransactions = visible,
                            txNextBefore = page?.next,
                        )
                    }
                    .onFailure { err ->
                        _uiState.value = _uiState.value.copy(
                            loadingOlderTx = false,
                            error = ApiClientFactory.parseErrorMessage(err),
                        )
                    }
            } finally {
                txTrace?.putAttribute("outcome", txOutcome)
                txTrace?.stop()
            }
        }
    }

    fun startPull(what: String) {
        if (!_uiState.value.supportsServerInitiated) {
            _uiState.value = _uiState.value.copy(error = GateConnTypes.LOCAL_SERIAL_SYNC_BANNER)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            runCatchingNonFatal {
                val res = api.startPull(gatePhone, PullRequest(what))
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Pull failed"))
            }
                .onSuccess {
                    expectingJobStart = true
                    _uiState.value = _uiState.value.copy(bannerMessage = "Pulling $what from gate…")
                    if (sseFallbackPollingAllowed) startJobPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(error = err.message ?: "Could not start pull")
                }
        }
    }

    fun loadSendPreview() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(sendPreviewBusy = true, error = null)
            runCatchingNonFatal { api.previewSend(gatePhone) }
                .onSuccess { preview ->
                    _uiState.value = _uiState.value.copy(sendPreviewBusy = false, sendPreview = preview)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        sendPreviewBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err),
                    )
                }
        }
    }

    fun dismissSendPreview() {
        _uiState.value = _uiState.value.copy(sendPreview = null)
    }

    fun startSend() {
        if (!_uiState.value.supportsServerInitiated) {
            _uiState.value = _uiState.value.copy(error = GateConnTypes.LOCAL_SERIAL_SYNC_BANNER, sendPreview = null)
            return
        }
        if (!_uiState.value.capabilities.writesEnabled) {
            _uiState.value = _uiState.value.copy(error = WRITES_DISABLED_1812_NOTICE, sendPreview = null)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null, sendPreview = null)
            runCatchingNonFatal { api.startSend(gatePhone) }
                .onSuccess {
                    expectingJobStart = true
                    _uiState.value = _uiState.value.copy(bannerMessage = "Sending changes to gate…")
                    if (sseFallbackPollingAllowed) startJobPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(error = ApiClientFactory.parseErrorMessage(err))
                }
        }
    }

    fun resetWorkingCopy() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            runCatchingNonFatal { api.resetWorkingCopy(gatePhone) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(bannerMessage = "Working copy reset to last pull.")
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(error = ApiClientFactory.parseErrorMessage(err))
                }
        }
    }

    fun decideConflict(kind: String, key: String, take: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            runCatchingNonFatal {
                val res = api.decideConflict(gatePhone, ConflictDecisionRequest(kind = kind, key = key, choice = take))
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not resolve conflict"))
            }
                .onSuccess { loadAll(initial = false) }
                .onFailure { err -> _uiState.value = _uiState.value.copy(error = err.message ?: "Conflict update failed") }
        }
    }

    fun refreshRelays() {
        if (!_uiState.value.supportsLiveRelays) return
        viewModelScope.launch {
            _liveState.value = _liveState.value.copy(relaysBusy = true)
            _uiState.value = _uiState.value.copy(error = null)
            runCatchingNonFatal { api.getRelays(gatePhone) }
                .onSuccess { reply ->
                    _liveState.value = _liveState.value.copy(
                        relaysBusy = false,
                        relays = reply.relays,
                        relayTimers = reply.timers,
                        relaysCheckedAt = reply.checkedAt,
                    )
                }
                .onFailure { err ->
                    _liveState.value = _liveState.value.copy(relaysBusy = false)
                    _uiState.value = _uiState.value.copy(
                        error = ApiClientFactory.parseErrorMessage(err),
                    )
                }
        }
    }

    fun toggleRelay(relay: Int, holdOpen: Boolean, holdMinutes: Int) {
        if (!_uiState.value.supportsLiveRelays) {
            _uiState.value = _uiState.value.copy(
                error = GateConnTypes.liveRelaysUnavailableMessage(_uiState.value.connType),
            )
            return
        }
        viewModelScope.launch {
            _liveState.value = _liveState.value.copy(relaysBusy = true)
            _uiState.value = _uiState.value.copy(error = null)
            val body = buildJsonObject {
                put(relay.toString(), JsonPrimitive(holdOpen))
                if (holdOpen && holdMinutes > 0) {
                    put("holdMinutes", JsonPrimitive(holdMinutes))
                }
            }
            runCatchingNonFatal {
                val res = api.setRelays(gatePhone, body)
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Relay change failed"))
                res.body()
            }
                .onSuccess { reply ->
                    val label = _uiState.value.prefs.relayLabels[relay.toString()] ?: "Relay $relay"
                    val currentLive = _liveState.value
                    _liveState.value = currentLive.copy(
                        relaysBusy = false,
                        relays = reply?.relays ?: currentLive.relays,
                        relayTimers = reply?.timers ?: currentLive.relayTimers,
                        relaysCheckedAt = reply?.checkedAt ?: currentLive.relaysCheckedAt,
                    )
                    _uiState.value = _uiState.value.copy(
                        bannerMessage = if (holdOpen) "$label held open." else "$label released.",
                    )
                }
                .onFailure { err ->
                    _liveState.value = _liveState.value.copy(relaysBusy = false)
                    _uiState.value = _uiState.value.copy(
                        error = err.message ?: "Relay command failed",
                    )
                }
        }
    }

    fun cancelRelayTimer(relay: Int) {
        if (!_uiState.value.supportsLiveRelays) return
        viewModelScope.launch {
            _liveState.value = _liveState.value.copy(relaysBusy = true)
            _uiState.value = _uiState.value.copy(error = null)
            runCatchingNonFatal {
                val res = api.cancelRelayTimer(gatePhone, relay)
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not cancel timer"))
                res.body()
            }
                .onSuccess { reply ->
                    val currentLive = _liveState.value
                    _liveState.value = currentLive.copy(
                        relaysBusy = false,
                        relayTimers = reply?.timers ?: currentLive.relayTimers.filterNot { it.relay == relay },
                    )
                    _uiState.value = _uiState.value.copy(
                        bannerMessage = "Auto-release timer cancelled.",
                    )
                }
                .onFailure { err ->
                    _liveState.value = _liveState.value.copy(relaysBusy = false)
                    _uiState.value = _uiState.value.copy(
                        error = err.message ?: "Timer cancel failed",
                    )
                }
        }
    }

    fun updateRelayLabel(relay: Int, label: String) {
        val snapshot = _uiState.value
        if (snapshot.isSeries1812) {
            val normalized = normalize1812RelayName(label)
            val patch = changedRelayNameSettings(
                oldNames = snapshot.prefs.relayLabels,
                newNames = mapOf(relay.toString() to normalized),
            )
            if (patch.isEmpty()) return
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(error = null)
                runCatchingNonFatal {
                    val res = api.saveSettings(gatePhone, patch)
                    if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not rename relay"))
                    runCatchingNonFatal { api.getPrefs(gatePhone) }.getOrNull()
                }
                    .onSuccess { reloadedPrefs ->
                        val fallbackLabels = if (normalized.isEmpty()) {
                            _uiState.value.prefs.relayLabels - relay.toString()
                        } else {
                            _uiState.value.prefs.relayLabels + (relay.toString() to normalized)
                        }
                        val nextPrefs = reloadedPrefs ?: _uiState.value.prefs.copy(relayLabels = fallbackLabels)
                        val banner = if (normalized.isEmpty()) {
                            "Relay $relay name cleared."
                        } else {
                            "Relay $relay renamed to $normalized."
                        }
                        _uiState.value = _uiState.value.copy(
                            prefs = nextPrefs,
                            bannerMessage = banner,
                        )
                    }
                    .onFailure { err ->
                        _uiState.value = _uiState.value.copy(
                            error = err.message ?: "Could not rename relay",
                        )
                    }
            }
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            val normalized = label.trim().take(24).ifBlank { "Relay $relay" }
            val body = buildJsonObject {
                put(
                    "relayLabels",
                    buildJsonObject {
                        put(relay.toString(), JsonPrimitive(normalized))
                    },
                )
            }
            runCatchingNonFatal {
                val res = api.updatePrefs(gatePhone, body)
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not rename relay"))
                res.body()
            }
                .onSuccess { updated ->
                    val nextPrefs = updated ?: _uiState.value.prefs.copy(
                        relayLabels = _uiState.value.prefs.relayLabels + (relay.toString() to normalized),
                    )
                    _uiState.value = _uiState.value.copy(
                        prefs = nextPrefs,
                        bannerMessage = "Relay $relay renamed to $normalized.",
                    )
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        error = err.message ?: "Could not rename relay",
                    )
                }
        }
    }

    fun requestSnapshot(minute: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            runCatchingNonFatal {
                val res = api.runSnapshots(gatePhone, SnapshotRunRequest(minute = minute))
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not fetch clip"))
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        snapRun = SnapshotRunDto(state = "running", minute = minute),
                        bannerMessage = "Fetching camera footage for $minute…",
                    )
                    startSnapPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(error = err.message ?: "Camera fetch failed")
                }
        }
    }

    fun requestAllSnapshots() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            val isVideo = _uiState.value.cameras?.mode == "video"
            runCatchingNonFatal {
                val res = api.runSnapshots(gatePhone, SnapshotRunRequest(minute = null))
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not start camera download"))
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        snapRun = SnapshotRunDto(state = "running"),
                        bannerMessage = if (isVideo) "Downloading camera videos…" else "Downloading camera snapshots…",
                    )
                    startSnapPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(error = err.message ?: "Camera download failed")
                }
        }
    }

    fun stopSnapshots() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                error = null,
                snapRun = _uiState.value.snapRun?.copy(stopping = true),
            )
            runCatchingNonFatal {
                val res = api.stopSnapshots(gatePhone)
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not stop camera download"))
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(bannerMessage = "Stopping camera download…")
                    startSnapPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(error = err.message ?: "Could not stop camera download")
                }
        }
    }

    private fun startSnapPolling() {
        if (!active) return
        snapPoll?.cancel()
        snapPoll = viewModelScope.launch {
            var consecutiveErrors = 0
            while (isActive && active) {
                val reply = try {
                    api.getSnapshots(gatePhone)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (reply != null) {
                    consecutiveErrors = 0
                    lastJobRefreshMs = clockMs()
                    _uiState.value = _uiState.value.copy(
                        snapshots = reply.snapshots,
                        snapRun = reply.run,
                    )
                    if (reply.run?.state != "running") break
                    delay(snapPollIntervalMs)
                } else {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= MAX_POLL_ERRORS) {
                        _uiState.value = _uiState.value.copy(
                            error = "Lost connection while checking camera download. Tap Refresh to retry.",
                        )
                        break
                    }
                    val backoffMs = (snapPollIntervalMs * (1L shl (consecutiveErrors - 1)))
                        .coerceAtMost(MAX_POLL_BACKOFF_MS)
                    delay(backoffMs)
                }
            }
        }
    }

    fun saveResident(
        existing: ResidentRowDto?,
        isVendor: Boolean,
        directoryCode: String,
        name: String,
        areaCode: String,
        phone: String,
        entryCode: String,
        note: String,
        securityLevel: Int? = null,
        hidden: Boolean? = null,
        cards: List<String>? = null,
        portalEnabled: Boolean? = null,
        portalEmail: String? = null,
        deviceOnly: Boolean? = null,
        devType: String? = null,
        deviceNumber: String? = null,
        timeZones: List<Int>? = null,
        relayMode: String? = null,
        onSaved: () -> Unit,
    ) {
        val currentState = _uiState.value
        val is1812 = currentState.isSeries1812
        val caps = currentState.capabilities
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(editBusy = true, error = null)
            val effectiveDeviceOnly = deviceOnly ?: (existing?.deviceOnly == true)
            val payload = buildJsonObject {
                if (existing == null && directoryCode.isNotBlank()) put("directoryCode", JsonPrimitive(directoryCode.trim()))
                put("name", JsonPrimitive(name.trim()))
                if (is1812) {
                    if (existing == null) {
                        put("type", JsonPrimitive(if (effectiveDeviceOnly) "Device" else "Resident"))
                    }
                    put("deviceOnly", JsonPrimitive(effectiveDeviceOnly))
                    if (!effectiveDeviceOnly) {
                        put("phone", JsonPrimitive(phone.trim()))
                    }
                    val trimmedDevType = devType?.trim().orEmpty()
                    val trimmedDevNum = deviceNumber?.trim().orEmpty()
                    if (trimmedDevType.isNotEmpty() && trimmedDevNum.isNotEmpty()) {
                        val formatted = formatDeviceNumber1812(trimmedDevType, trimmedDevNum, caps.entryCodeDigits)
                        put("devType", JsonPrimitive(trimmedDevType))
                        put("deviceNumber", JsonPrimitive(formatted))
                        if (trimmedDevType == "access_code") put("entryCode", JsonPrimitive(formatted))
                        if (trimmedDevType == "card") put("cards", JsonArray(listOf(JsonPrimitive(formatted))))
                    } else {
                        put("devType", JsonPrimitive(""))
                        put("deviceNumber", JsonPrimitive(""))
                    }
                    if (timeZones != null) {
                        put("timeZones", JsonArray(timeZones.map { JsonPrimitive(it) }))
                    }
                    if (!relayMode.isNullOrBlank()) {
                        put("relayMode", JsonPrimitive(relayMode))
                    }
                    if (!effectiveDeviceOnly) {
                        val trimmedEmail = portalEmail?.trim()
                        if (trimmedEmail != null && (trimmedEmail.isNotEmpty() || !existing?.email.isNullOrBlank())) {
                            put("email", JsonPrimitive(trimmedEmail))
                        }
                        if (portalEnabled != null && (portalEnabled || existing?.portalEnabled == true)) {
                            put("portalEnabled", JsonPrimitive(portalEnabled && !trimmedEmail.isNullOrEmpty()))
                        }
                    }
                } else {
                    if (existing == null) put("type", JsonPrimitive(if (isVendor) "Vendor" else "Resident"))
                    if (!isVendor) {
                        if (caps.supportsAreaCodes) {
                            put("areaCode", JsonPrimitive(areaCode.filter(Char::isDigit)))
                        }
                        put("phone", JsonPrimitive(phone.trim()))
                        if (caps.supportsHiddenDirectory && hidden != null) put("hidden", JsonPrimitive(hidden))
                        val trimmedEmail = portalEmail?.trim()
                        if (trimmedEmail != null && (trimmedEmail.isNotEmpty() || !existing?.email.isNullOrBlank())) {
                            put("email", JsonPrimitive(trimmedEmail))
                        }
                        if (portalEnabled != null && (portalEnabled || existing?.portalEnabled == true)) {
                            put("portalEnabled", JsonPrimitive(portalEnabled && !trimmedEmail.isNullOrEmpty()))
                        }
                    }
                    put("entryCode", JsonPrimitive(entryCode.filter(Char::isDigit)))
                    if (securityLevel != null) {
                        put("securityLevel", JsonPrimitive(securityLevel.coerceIn(0, 30)))
                    }
                    if (cards != null) {
                        put("cards", JsonArray(cards.map { JsonPrimitive(it.trim()) }))
                    }
                }
            }
            runCatchingNonFatal {
                val res = if (existing == null) {
                    api.addResident(gatePhone, payload)
                } else {
                    api.updateResident(gatePhone, existing.directoryCode, payload)
                }
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Save failed"))
                val targetCode = existing?.directoryCode ?: directoryCode.trim()
                if (targetCode.isNotBlank() && note.trim() != existing?.note.orEmpty().trim()) {
                    runCatchingNonFatal { api.saveResidentNote(gatePhone, targetCode, ResidentNoteRequest(note.trim())) }
                }
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(editBusy = false, bannerMessage = "Saved to working copy.")
                    onSaved()
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        editBusy = false,
                        error = err.message ?: "Could not save entry",
                    )
                }
        }
    }

    fun bulkResidents(
        action: String,
        codes: List<String>,
        securityLevel: Int? = null,
        onDone: () -> Unit = {},
    ) {
        if (codes.isEmpty()) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(editBusy = true, error = null)
            runCatchingNonFatal {
                api.bulkResidents(
                    gatePhone,
                    BulkResidentsRequest(
                        action = action,
                        codes = codes,
                        securityLevel = securityLevel,
                    ),
                )
            }
                .onSuccess { reply ->
                    val count = reply.count.takeIf { it > 0 } ?: codes.size
                    val message = when (action) {
                        "setSecurityLevel" -> "Updated security level on $count entr${if (count == 1) "y" else "ies"}."
                        "delete" -> "Deleted $count entr${if (count == 1) "y" else "ies"} in working copy."
                        else -> "Updated $count entr${if (count == 1) "y" else "ies"}."
                    }
                    _uiState.value = _uiState.value.copy(editBusy = false, bannerMessage = message)
                    onDone()
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        editBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err),
                    )
                }
        }
    }

    fun deleteResident(directoryCode: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(editBusy = true, error = null)
            runCatchingNonFatal {
                val res = api.deleteResident(gatePhone, directoryCode)
                if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Delete failed"))
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(editBusy = false, bannerMessage = "Deleted unit $directoryCode in working copy.")
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(editBusy = false, error = err.message ?: "Delete failed")
                }
        }
    }

    suspend fun downloadWelcomePdf(row: ResidentRowDto): Result<Pair<String, ByteArray>> = runCatchingNonFatal {
        val res = api.downloadResidentInstructionsPdf(
            gatePhone,
            InstructionsPdfRequest(
                residentName = row.name.ifBlank { null },
                directoryCode = row.directoryCode,
                entryCode = row.entryCode,
                adminPhone = _uiState.value.prefs.adminPhone.ifBlank { null },
            ),
        )
        if (!res.isSuccessful) error(parseError(res.errorBody()?.string(), res.code(), "Could not generate PDF"))
        val bytes = withContext(Dispatchers.IO) { res.body()?.bytes() } ?: error("Empty PDF response")
        "ResidentInstructions-${row.directoryCode}.pdf" to bytes
    }

    fun clearBanner() {
        _uiState.value = _uiState.value.copy(bannerMessage = null, error = null)
    }

    /**
     * Fetches the latest gate job snapshot immediately and ensures live polling is active whenever
     * a job is running (e.g. after returning from background or opening the Gate/Progress dialog).
     */
    fun refreshJob() {
        lastJobRefreshMs = clockMs()
        viewModelScope.launch {
            val fetchSnaps = _uiState.value.cameras != null
            val (job, snapReply) = coroutineScope {
                val jobDeferred = async { runCatchingNonFatal { api.getJob(gatePhone) }.getOrNull() }
                val snapDeferred = if (fetchSnaps) {
                    async { runCatchingNonFatal { api.getSnapshots(gatePhone) }.getOrNull() }
                } else {
                    null
                }
                jobDeferred.await() to snapDeferred?.await()
            }
            if (job != null) {
                val prevState = _liveState.value.job?.state
                _liveState.value = _liveState.value.copy(job = job)
                if (job.state == "running") {
                    if (active && sseFallbackPollingAllowed && jobPoll?.isActive != true) startJobPolling()
                } else if (prevState == "running" && job.state == "done") {
                    loadAll(initial = false)
                }
            }
            if (snapReply != null) {
                _uiState.value = _uiState.value.copy(
                    snapshots = snapReply.snapshots,
                    snapRun = snapReply.run,
                )
                if (snapReply.run?.state == "running" && active && snapPoll?.isActive != true) {
                    startSnapPolling()
                }
            }
        }
    }

    private fun startGateSse() {
        val client = sseClient ?: return
        if (!active) return
        if (sseDisabled) {
            sseFallbackPollingAllowed = true
            return
        }
        if (sseJob?.isActive == true) return
        sseFallbackPollingAllowed = false
        sseJob = viewModelScope.launch {
            var attempt = 0
            var consecutiveErrors = 0
            var reconnects = 0L
            while (isActive && active) {
                val startedAtMs = clockMs()
                var failed = false
                var firstEventTrace: PerfTraceHandle? = traceStarter("sse_first_event")?.apply {
                    putAttribute("surface", "staff")
                    putMetric("reconnects", reconnects)
                }
                try {
                    client.streamGateEvents(gatePhone).collect { event ->
                        firstEventTrace?.let { trace ->
                            trace.putAttribute("outcome", "connected")
                            trace.stop()
                            firstEventTrace = null
                        }
                        if (clockMs() - startedAtMs >= MIN_SSE_HEALTHY_MS) {
                            attempt = 0
                            consecutiveErrors = 0
                        }
                        if (sseFallbackPollingAllowed) {
                            sseFallbackPollingAllowed = false
                            jobPoll?.cancel()
                            jobPoll = null
                        }
                        when (event) {
                            is GateStreamEvent.JobUpdate -> {
                                expectingJobStart = false
                                lastJobRefreshMs = clockMs()
                                val prevState = _liveState.value.job?.state
                                _liveState.value = _liveState.value.copy(job = event.job)
                                if (prevState == "running" && event.job.state == "done") {
                                    loadAll(initial = false)
                                }
                            }
                            is GateStreamEvent.StatusUpdate -> Unit
                        }
                    }
                    firstEventTrace?.let { trace ->
                        trace.putAttribute("outcome", "stopped")
                        trace.stop()
                        firstEventTrace = null
                    }
                } catch (ce: CancellationException) {
                    firstEventTrace?.let { trace ->
                        trace.putAttribute("outcome", "stopped")
                        trace.stop()
                        firstEventTrace = null
                    }
                    throw ce
                } catch (_: ServerNotConfiguredException) {
                    sseDisabled = true
                    break
                } catch (http: SseHttpException) {
                    firstEventTrace?.let { trace ->
                        trace.putAttribute("outcome", "error")
                        trace.stop()
                        firstEventTrace = null
                    }
                    if (http.code in SSE_STOP_HTTP_CODES) {
                        sseDisabled = true
                        sseFallbackPollingAllowed = true
                        if ((_liveState.value.job?.state == "running" || expectingJobStart) && jobPoll?.isActive != true) {
                            startJobPolling()
                        }
                        break
                    }
                    failed = true
                } catch (_: Throwable) {
                    firstEventTrace?.let { trace ->
                        trace.putAttribute("outcome", "error")
                        trace.stop()
                        firstEventTrace = null
                    }
                    // SSE disconnected or failed; fall back to polling while reconnecting.
                    failed = true
                } finally {
                    firstEventTrace?.let { trace ->
                        trace.putAttribute("outcome", "stopped")
                        trace.stop()
                        firstEventTrace = null
                    }
                }
                if (!isActive || !active) break
                val lifetimeMs = clockMs() - startedAtMs
                if (failed || lifetimeMs < MIN_SSE_HEALTHY_MS) {
                    consecutiveErrors += 1
                } else {
                    consecutiveErrors = 0
                    attempt = 0
                }
                sseFallbackPollingAllowed = true
                if ((_liveState.value.job?.state == "running" || expectingJobStart) && jobPoll?.isActive != true) {
                    startJobPolling()
                }
                if (consecutiveErrors >= MAX_SSE_ERRORS) {
                    break
                }
                val backoffMs = (sseReconnectBaseMs * (1L shl attempt.coerceAtMost(4)))
                    .coerceAtMost(MAX_POLL_BACKOFF_MS)
                attempt += 1
                reconnects += 1L
                delay(backoffMs)
            }
        }
    }

    private fun startJobPolling() {
        if (!active) return
        jobPoll?.cancel()
        jobPoll = viewModelScope.launch {
            var consecutiveErrors = 0
            while (isActive && active) {
                val job = try {
                    api.getJob(gatePhone)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (job != null) {
                    consecutiveErrors = 0
                    lastJobRefreshMs = clockMs()
                    val prevState = _liveState.value.job?.state
                    _liveState.value = _liveState.value.copy(job = job)
                    if (job.state != "running") {
                        if (job.state == "done" && prevState == "running") loadAll(initial = false)
                        break
                    }
                    delay(pollIntervalMs)
                } else {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= MAX_POLL_ERRORS) {
                        _uiState.value = _uiState.value.copy(
                            error = "Lost connection while checking gate progress. Tap Refresh to retry.",
                        )
                        break
                    }
                    val backoffMs = (pollIntervalMs * (1L shl (consecutiveErrors - 1)))
                        .coerceAtMost(MAX_POLL_BACKOFF_MS)
                    delay(backoffMs)
                }
            }
        }
    }

    private fun parseError(raw: String?, code: Int, fallback: String): String {
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching { ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw) }.getOrNull()
            if (parsed != null && parsed.error.isNotBlank()) return parsed.error
        }
        return "$fallback (HTTP $code)"
    }

    private data class LoadedGateBundle(
        val residents: ResidentsReply?,
        val transactions: List<TransactionRowDto>,
        val visibleTransactions: List<TransactionRowDto>,
        val txNextBefore: Long?,
        val prefs: GatePrefsDto,
        val cameras: CameraSettingsDto?,
        val snapshots: Map<String, SnapshotMinuteDto>,
        val snapRun: SnapshotRunDto?,
        val job: JobDto?,
    )

    companion object {
        private const val MAX_POLL_ERRORS = 5
        private const val MAX_SSE_ERRORS = 5
        private const val MIN_SSE_HEALTHY_MS = 3_000L
        private const val MAX_POLL_BACKOFF_MS = 30_000L
        private val SSE_STOP_HTTP_CODES = setOf(404, 405, 401, 403)
        private val TRACE_COOKIE = AtomicInteger(0)
        private val RNG = SecureRandom()

        /** Generates a non-weak, non-colliding entry code (4 digits on Series-30, or `digits` on 1812). */
        fun generateSafeEntryCode(existingCodes: Collection<String>, digits: Int = 4): String {
            if (digits != 4) return generateEntryCode1812(existingCodes, digits)
            val taken = existingCodes.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            repeat(500) {
                val code = RNG.nextInt(10_000).toString().padStart(4, '0')
                if (code !in taken && !isWeakEntryCode(code)) return code
            }
            return (1000..9999).first { it.toString() !in taken }.toString()
        }

        fun isWeakEntryCode(code: String): Boolean {
            if (code.length != 4 || !code.all(Char::isDigit)) return true
            if (code.toSet().size == 1) return true // 0000, 1111, ...
            if (code in setOf("1234", "2345", "3456", "4567", "5678", "6789", "9876", "8765", "7654", "6543", "5432", "4321", "0123", "1999", "2000", "2024", "2025", "2026")) {
                return true
            }
            if (code[0] == code[2] && code[1] == code[3]) return true // 1212, 4545
            return false
        }

        fun factory(container: AppContainer, gatePhone: String): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    StaffGateViewModel(
                        gatePhone = gatePhone,
                        api = container.api,
                        sessionStorage = container.sessionStorage,
                        sseClient = container.gateSseClient,
                        traceStarter = { name -> FirebaseHelper.startTrace(container.appContext, name) },
                    ) as T
            }
    }
}
