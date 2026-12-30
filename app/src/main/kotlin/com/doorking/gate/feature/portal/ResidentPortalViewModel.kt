package com.doorking.gate.feature.portal

import android.os.SystemClock
import android.os.Trace
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.doorking.gate.AppContainer
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.CreateResidentRequestBody
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateEventStream
import com.doorking.gate.core.network.PortalBuzzClient
import com.doorking.gate.core.network.PortalBuzzResult
import com.doorking.gate.core.network.PortalCodeRequest
import com.doorking.gate.core.network.PortalMeReply
import com.doorking.gate.core.network.PortalReportRequest
import com.doorking.gate.core.network.PortalStatusReply
import com.doorking.gate.core.network.PortalVisibilityRequest
import com.doorking.gate.core.network.ResidentRequestDto
import com.doorking.gate.core.network.ServerNotConfiguredException
import com.doorking.gate.core.network.SseHttpException
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.push.PerfTraceHandle
import com.doorking.gate.core.ui.components.PartialLoadState
import com.doorking.gate.core.ui.formatLocalDateTime
import java.util.concurrent.atomic.AtomicInteger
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
import kotlinx.serialization.json.JsonPrimitive

data class ResidentPortalUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val selectedUnitCode: String? = null,
    val me: PortalMeReply? = null,
    val status: PortalStatusReply = PortalStatusReply(),
    val activity: List<TransactionRowDto> = emptyList(),
    val showSnapshots: Boolean = false,
    val requests: List<ResidentRequestDto> = emptyList(),
    val buzzingRelay: Int? = null,
    val rerollBusy: Boolean = false,
    val visibilityBusy: Boolean = false,
    val pdfBusy: Boolean = false,
    val requestBusy: Boolean = false,
    val reportBusy: Boolean = false,
    val partialLoad: PartialLoadState = PartialLoadState(),
    val bannerMessage: String? = null,
    val error: String? = null
)

class ResidentPortalViewModel(
    private val gatePhone: String,
    private val api: DoorkingApi,
    private val sseClient: GateEventStream? = null,
    private val pollIntervalMs: Long = 3_000L,
    private val cooldownTickMs: Long = 1_000L,
    private val cooldownResyncIntervalMs: Long = 15_000L,
    private val sseReconnectBaseMs: Long = 2_000L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val traceStarter: (String) -> PerfTraceHandle? = { null },
    private val eventLogger: (String, Map<String, String>) -> Unit = { _, _ -> }
) : ViewModel() {

    private val _uiState = MutableStateFlow(ResidentPortalUiState())
    val uiState: StateFlow<ResidentPortalUiState> = _uiState.asStateFlow()

    private val _status = MutableStateFlow(PortalStatusReply())
    val status: StateFlow<PortalStatusReply> = _status.asStateFlow()

    private var loadJob: Job? = null
    private var statusSseJob: Job? = null
    private var statusPollJob: Job? = null
    private var cooldownTickJob: Job? = null
    private var statusPollingEnabled: Boolean = false
    private var sseDisabled: Boolean = false
    private var sseFallbackPollingAllowed: Boolean = (sseClient == null)
    private var hasLoadedOnce: Boolean = false
    private var cooldownDeadlineMs: Long? = null

    init {
        loadAll(initial = true)
    }

    private fun isLivePollingAllowed(): Boolean = _uiState.value.me?.gate?.capabilities?.manualRelayRefreshOnly == false

    private fun recordCooldownDeadline(status: PortalStatusReply) {
        cooldownDeadlineMs = if (status.cooldownSeconds > 0) {
            clockMs() + status.cooldownSeconds * 1_000L
        } else {
            null
        }
    }

    private fun syncStatusFromDeadline() {
        val deadline = cooldownDeadlineMs ?: return
        val current = _status.value
        val remainingMs = deadline - clockMs()
        val remaining = if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1_000L).toInt()
        if (remaining <= 0) {
            cooldownDeadlineMs = null
        }
        if (remaining < current.cooldownSeconds) {
            _status.value = current.copy(cooldownSeconds = remaining)
        }
    }

    fun setStatusPollingEnabled(enabled: Boolean) {
        val wasEnabled = statusPollingEnabled
        statusPollingEnabled = enabled
        if (enabled) {
            syncStatusFromDeadline()
            syncCooldownTicker(_status.value)
        }
        if (!enabled || !isLivePollingAllowed()) {
            statusSseJob?.cancel()
            statusSseJob = null
            statusPollJob?.cancel()
            statusPollJob = null
            if (!enabled) {
                cooldownTickJob?.cancel()
                cooldownTickJob = null
            }
            return
        }
        if (sseClient != null && !sseDisabled) {
            startStatusSse()
            syncCooldownTicker(_status.value)
            return
        }
        if (sseDisabled) {
            sseFallbackPollingAllowed = true
        }
        if (!wasEnabled) {
            if (hasLoadedOnce) {
                startStatusPolling(immediateRefresh = true)
            }
        } else {
            val current = _status.value
            syncCooldownTicker(current)
            if (needsStatusPolling(current) && statusPollJob?.isActive != true) {
                startStatusPolling(immediateRefresh = false)
            }
        }
    }

    fun selectUnit(directoryCode: String) {
        if (directoryCode == _uiState.value.selectedUnitCode) return
        _uiState.value = _uiState.value.copy(
            selectedUnitCode = directoryCode,
            activity = emptyList(),
            showSnapshots = false,
            bannerMessage = null
        )
        loadAll(initial = false, codeOverride = directoryCode)
    }

    fun loadAll(initial: Boolean = false, codeOverride: String? = _uiState.value.selectedUnitCode) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val traceCookie = TRACE_COOKIE.incrementAndGet()
            runCatchingNonFatal { Trace.beginAsyncSection("Doorking:PortalLoadAll", traceCookie) }
            val perfTrace = traceStarter("screen_refresh")?.apply {
                putAttribute("screen", "portal")
            }
            var outcome = "error"
            try {
                _uiState.value = _uiState.value.copy(
                    loading = initial,
                    refreshing = !initial,
                    error = null
                )
                runCatchingNonFatal {
                    val me = api.getPortalMe(gatePhone, codeOverride)
                    val manualOnly = me.gate.capabilities.manualRelayRefreshOnly
                    val activeCode = codeOverride ?: me.unit.directoryCode
                    coroutineScope {
                        val statusDeferred = async {
                            if (manualOnly) {
                                null
                            } else {
                                runCatchingNonFatal { api.getPortalStatus(gatePhone) }
                            }
                        }
                        val actDeferred = async {
                            runCatchingNonFatal { api.getPortalActivity(gatePhone, activeCode) }
                        }
                        val reqsDeferred = async {
                            runCatchingNonFatal { api.getPortalRequests(gatePhone).requests }
                        }
                        Triple(me, statusDeferred.await(), Pair(actDeferred.await(), reqsDeferred.await()))
                    }
                }
                    .onSuccess { (me, statusRes, extra) ->
                        val (actRes, reqsRes) = extra
                        val manualOnly = me.gate.capabilities.manualRelayRefreshOnly
                        val prev = _uiState.value
                        val failedSections = buildList {
                            if (!manualOnly && statusRes?.isFailure == true) add("status")
                            if (actRes.isFailure) add("activity")
                            if (reqsRes.isFailure) add("requests")
                        }
                        val freshStatus = if (!manualOnly) statusRes?.getOrNull() else null
                        val nextStatus = if (manualOnly) {
                            _status.value.copy(liveRelaysSupported = me.gate.capabilities.liveRelays)
                        } else {
                            freshStatus ?: _status.value
                        }
                        if (freshStatus != null) {
                            recordCooldownDeadline(freshStatus)
                        }
                        val sameUnit = prev.me?.unit?.directoryCode == me.unit.directoryCode
                        val act = actRes.getOrNull()
                        val activityRows = act?.rows ?: if (sameUnit) prev.activity else emptyList()
                        val showSnapshots = act?.showSnapshots ?: if (sameUnit) prev.showSnapshots else false
                        val reqs = reqsRes.getOrNull() ?: prev.requests
                        outcome = "ok"
                        perfTrace?.putMetric("items", activityRows.size.toLong())
                        hasLoadedOnce = true
                        _status.value = nextStatus
                        _uiState.value = prev.copy(
                            loading = false,
                            refreshing = false,
                            selectedUnitCode = me.unit.directoryCode,
                            me = me,
                            status = nextStatus,
                            activity = activityRows,
                            showSnapshots = showSnapshots,
                            requests = reqs,
                            partialLoad = PartialLoadState(failedSections),
                            error = null
                        )
                        if (manualOnly) {
                            statusSseJob?.cancel()
                            statusSseJob = null
                            statusPollJob?.cancel()
                            statusPollJob = null
                            syncCooldownTicker(nextStatus)
                        } else {
                            syncCooldownTicker(nextStatus)
                            if (statusPollingEnabled && sseClient != null && !sseDisabled) {
                                startStatusSse()
                            }
                            if (statusPollingEnabled && sseFallbackPollingAllowed && needsStatusPolling(nextStatus)) {
                                startStatusPolling(immediateRefresh = false)
                            } else {
                                statusPollJob?.cancel()
                                statusPollJob = null
                            }
                        }
                    }
                    .onFailure { err ->
                        outcome = "error"
                        _uiState.value = _uiState.value.copy(
                            loading = false,
                            refreshing = false,
                            error = ApiClientFactory.parseErrorMessage(err)
                        )
                    }
            } finally {
                perfTrace?.putAttribute("outcome", outcome)
                perfTrace?.stop()
                runCatchingNonFatal { Trace.endAsyncSection("Doorking:PortalLoadAll", traceCookie) }
            }
        }
    }

    fun buzz(relay: Int, relayName: String) {
        if (_uiState.value.buzzingRelay != null) return
        if (!GateConnTypes.liveRelaysAvailable(
                _uiState.value.me?.gate?.connType,
                _uiState.value.me?.gate?.capabilities,
                _status.value
            )
        ) {
            _uiState.value = _uiState.value.copy(
                error = GateConnTypes.residentBuzzUnavailableMessage(_uiState.value.me?.gate?.capabilities),
                bannerMessage = null
            )
            return
        }
        val unitCode = _uiState.value.selectedUnitCode
        viewModelScope.launch {
            val perfTrace = traceStarter("gate_buzz_e2e")?.apply {
                putAttribute("surface", "portal")
            }
            var outcome = "error"
            try {
                _uiState.value = _uiState.value.copy(buzzingRelay = relay, error = null, bannerMessage = null)
                when (val result = PortalBuzzClient(api).buzz(gatePhone, relay, unitCode, interactiveStepUp = true)) {
                    is PortalBuzzResult.Opened -> {
                        outcome = if (result.alreadyOpen) "already_open" else "opened"
                        val msg = if (result.alreadyOpen) "$relayName is already open." else "$relayName opened!"
                        val nextStatus = _status.value.copy(
                            available = true,
                            cooldownSeconds = result.cooldownSeconds.coerceAtLeast(0)
                        )
                        recordCooldownDeadline(nextStatus)
                        _status.value = nextStatus
                        _uiState.value = _uiState.value.copy(
                            buzzingRelay = null,
                            bannerMessage = msg,
                            status = nextStatus
                        )
                        syncCooldownTicker(nextStatus)
                        loadAll(initial = false)
                    }

                    PortalBuzzResult.RequiresStepUp -> {
                        outcome = "step_up"
                        _uiState.value = _uiState.value.copy(
                            buzzingRelay = null,
                            error = "Verify your identity before opening the gate."
                        )
                    }

                    is PortalBuzzResult.Busy -> {
                        outcome = "busy"
                        _uiState.value = _uiState.value.copy(
                            buzzingRelay = null,
                            error = result.message
                        )
                    }

                    is PortalBuzzResult.Failed -> {
                        outcome = "error"
                        _uiState.value = _uiState.value.copy(
                            buzzingRelay = null,
                            error = result.message
                        )
                    }
                }
            } finally {
                eventLogger("gate_buzz", mapOf("surface" to "portal", "result" to outcome))
                perfTrace?.putAttribute("outcome", outcome)
                perfTrace?.stop()
            }
        }
    }

    fun rerollCode() {
        if (_uiState.value.rerollBusy) return
        val unitCode = _uiState.value.selectedUnitCode
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(rerollBusy = true, error = null, bannerMessage = null)
            runCatchingNonFatal {
                api.portalRerollCode(gatePhone, PortalCodeRequest(code = unitCode))
            }
                .onSuccess { reply ->
                    val eta =
                        formatLocalDateTime(reply.nextScheduledSend).takeIf {
                            it.isNotBlank()
                        }?.let { " Next scheduled sync: $it." }
                            ?: ""
                    val msg = "New entry code saved (${reply.remainingToday} change(s) left today).$eta"
                    val currentMe = _uiState.value.me
                    val updatedMe = currentMe?.copy(
                        unit = currentMe.unit.copy(entryCode = reply.entryCode),
                        reroll = currentMe.reroll.copy(
                            usedToday = currentMe.reroll.usedToday + 1,
                            remainingToday = reply.remainingToday,
                            pendingSend = true,
                            nextScheduledSend = reply.nextScheduledSend ?: currentMe.reroll.nextScheduledSend
                        )
                    )
                    _uiState.value = _uiState.value.copy(
                        rerollBusy = false,
                        me = updatedMe,
                        bannerMessage = msg
                    )
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        rerollBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err, "Could not change entry code")
                    )
                }
        }
    }

    fun setDirectoryHidden(hidden: Boolean) {
        if (_uiState.value.visibilityBusy) return
        val unitCode = _uiState.value.selectedUnitCode
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(visibilityBusy = true, error = null, bannerMessage = null)
            runCatchingNonFatal {
                api.setPortalVisibility(
                    gatePhone,
                    PortalVisibilityRequest(hidden = hidden, code = unitCode)
                )
            }
                .onSuccess { reply ->
                    val stateLabel = if (reply.hidden) "Hidden from directory" else "Visible in directory"
                    val synced = reply.syncedToGate as? JsonPrimitive
                    val syncSuffix = when {
                        synced?.isString == true && synced.content == "sending" ->
                            " — sending to gate now."

                        else -> {
                            val eta = formatLocalDateTime(reply.nextScheduledSend).takeIf { it.isNotBlank() }
                            if (eta != null) ". Next scheduled sync: $eta." else ". Saved in working copy."
                        }
                    }
                    val currentMe = _uiState.value.me
                    val updatedMe = currentMe?.copy(
                        unit = currentMe.unit.copy(hidden = reply.hidden)
                    )
                    _uiState.value = _uiState.value.copy(
                        visibilityBusy = false,
                        me = updatedMe,
                        bannerMessage = "$stateLabel$syncSuffix"
                    )
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        visibilityBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err, "Could not update directory visibility")
                    )
                }
        }
    }

    fun reportSuspicious(row: TransactionRowDto, note: String, onDone: () -> Unit = {}) {
        if (_uiState.value.reportBusy) return
        val txKey = row.txKey ?: return
        val unitCode = _uiState.value.selectedUnitCode
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(reportBusy = true, error = null, bannerMessage = null)
            runCatchingNonFatal {
                api.reportSuspiciousActivity(
                    gatePhone,
                    PortalReportRequest(
                        txSource = row.source ?: "gate",
                        txKey = txKey,
                        note = note.trim(),
                        code = unitCode
                    )
                )
            }
                .onSuccess {
                    val updated = _uiState.value.activity.map { item ->
                        if (item.txKey == txKey && (item.source ?: "gate") == (row.source ?: "gate")) {
                            item.copy(reported = true)
                        } else {
                            item
                        }
                    }
                    _uiState.value = _uiState.value.copy(
                        reportBusy = false,
                        activity = updated,
                        bannerMessage = "Reported to management."
                    )
                    onDone()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        reportBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err)
                    )
                }
        }
    }

    fun submitRequest(kind: String, phone: String, note: String, onDone: () -> Unit) {
        if (_uiState.value.requestBusy) return
        val unitCode = _uiState.value.selectedUnitCode
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(requestBusy = true, error = null, bannerMessage = null)
            val payload = if (kind == "phone" && phone.isNotBlank()) {
                mapOf("phone" to JsonPrimitive(phone.trim()))
            } else {
                emptyMap()
            }
            runCatchingNonFatal {
                api.createPortalRequest(
                    gatePhone,
                    CreateResidentRequestBody(kind = kind, payload = payload, note = note.trim(), code = unitCode)
                )
            }
                .onSuccess {
                    _uiState.value =
                        _uiState.value.copy(requestBusy = false, bannerMessage = "Request sent to management.")
                    onDone()
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        requestBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err, "Could not submit request")
                    )
                }
        }
    }

    suspend fun downloadInstructionsPdfBytes(): Result<Pair<String, ByteArray>> {
        _uiState.value = _uiState.value.copy(pdfBusy = true, error = null)
        return try {
            runCatchingNonFatal {
                val code = _uiState.value.selectedUnitCode
                val res = api.downloadPortalInstructionsPdf(gatePhone, PortalCodeRequest(code = code))
                if (!res.isSuccessful) error(res.parseApiError("Could not download PDF"))
                val bytes = withContext(Dispatchers.IO) { res.body()?.bytes() } ?: error("Empty PDF response")
                val filename = "ResidentInstructions-${code ?: gatePhone}.pdf"
                filename to bytes
            }
        } finally {
            _uiState.value = _uiState.value.copy(pdfBusy = false)
        }
    }

    fun clearBanner() {
        _uiState.value = _uiState.value.copy(bannerMessage = null, error = null)
    }

    private fun needsStatusPolling(status: PortalStatusReply): Boolean = !status.available || status.cooldownSeconds > 0

    private fun nextPollDelayMs(status: PortalStatusReply): Long = when {
        !status.available -> pollIntervalMs
        status.cooldownSeconds > 0 -> cooldownResyncIntervalMs
        else -> 0L
    }

    private fun syncCooldownTicker(status: PortalStatusReply) {
        if (!statusPollingEnabled || !status.available || status.cooldownSeconds <= 0) {
            cooldownTickJob?.cancel()
            cooldownTickJob = null
            return
        }
        if (cooldownTickJob?.isActive == true) return
        cooldownTickJob = viewModelScope.launch {
            while (isActive && statusPollingEnabled) {
                delay(cooldownTickMs)
                val current = _status.value
                if (!current.available || current.cooldownSeconds <= 0) break
                val next = (current.cooldownSeconds - 1).coerceAtLeast(0)
                _status.value = current.copy(cooldownSeconds = next)
                if (next == 0) {
                    cooldownDeadlineMs = null
                    cooldownTickJob = null
                    if (statusPollingEnabled && isLivePollingAllowed() && sseFallbackPollingAllowed) {
                        startStatusPolling(immediateRefresh = true)
                    }
                    break
                }
            }
        }
    }

    private fun startStatusSse() {
        val client = sseClient ?: return
        if (!statusPollingEnabled || !isLivePollingAllowed()) return
        if (sseDisabled) {
            sseFallbackPollingAllowed = true
            return
        }
        if (statusSseJob?.isActive == true) return
        sseFallbackPollingAllowed = false
        statusSseJob = viewModelScope.launch {
            var attempt = 0
            var reconnects = 0L
            while (isActive && statusPollingEnabled) {
                val startedAtMs = clockMs()
                var failed = false
                var firstEventTrace: PerfTraceHandle? = traceStarter("sse_first_event")?.apply {
                    putAttribute("surface", "portal")
                    putMetric("reconnects", reconnects)
                }
                try {
                    client.streamPortalEvents(gatePhone).collect { status ->
                        firstEventTrace?.let { trace ->
                            trace.putAttribute("outcome", "connected")
                            trace.stop()
                            firstEventTrace = null
                        }
                        if (clockMs() - startedAtMs >= MIN_SSE_HEALTHY_MS) {
                            attempt = 0
                        }
                        if (sseFallbackPollingAllowed) {
                            sseFallbackPollingAllowed = false
                            statusPollJob?.cancel()
                            statusPollJob = null
                        }
                        recordCooldownDeadline(status)
                        _status.value = status
                        syncCooldownTicker(status)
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
                        if (needsStatusPolling(_status.value) && statusPollJob?.isActive != true) {
                            startStatusPolling(immediateRefresh = false)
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
                if (!isActive || !statusPollingEnabled) break
                val lifetimeMs = clockMs() - startedAtMs
                if (!failed && lifetimeMs >= MIN_SSE_HEALTHY_MS) {
                    attempt = 0
                }
                sseFallbackPollingAllowed = true
                if (needsStatusPolling(_status.value) && statusPollJob?.isActive != true) {
                    startStatusPolling(immediateRefresh = false)
                }
                val backoffMs = (sseReconnectBaseMs * (1L shl attempt.coerceAtMost(4)))
                    .coerceAtMost(MAX_POLL_BACKOFF_MS)
                attempt += 1
                reconnects += 1L
                delay(backoffMs)
            }
        }
    }

    private fun startStatusPolling(immediateRefresh: Boolean = false) {
        if (!statusPollingEnabled || !isLivePollingAllowed()) return
        statusPollJob?.cancel()
        statusPollJob = viewModelScope.launch {
            var consecutiveErrors = 0
            var delayBeforeNext = if (immediateRefresh) 0L else nextPollDelayMs(_status.value)
            while (isActive && statusPollingEnabled) {
                if (delayBeforeNext > 0L) {
                    delay(delayBeforeNext)
                    if (consecutiveErrors == 0 && !needsStatusPolling(_status.value)) break
                }
                if (!statusPollingEnabled) break
                val fetched = runCatchingNonFatal { api.getPortalStatus(gatePhone) }.getOrNull()
                if (fetched != null) {
                    consecutiveErrors = 0
                    recordCooldownDeadline(fetched)
                    _status.value = fetched
                    syncCooldownTicker(fetched)
                    if (!needsStatusPolling(fetched)) break
                    delayBeforeNext = nextPollDelayMs(fetched)
                } else {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= MAX_POLL_ERRORS) break
                    delayBeforeNext = (pollIntervalMs * (1L shl (consecutiveErrors - 1)))
                        .coerceAtMost(MAX_POLL_BACKOFF_MS)
                }
            }
        }
    }

    companion object {
        private const val MAX_POLL_ERRORS = 5
        private const val MIN_SSE_HEALTHY_MS = 3_000L
        private const val MAX_POLL_BACKOFF_MS = 30_000L
        private val SSE_STOP_HTTP_CODES = setOf(404, 405, 401, 403)
        private val TRACE_COOKIE = AtomicInteger(0)

        fun factory(container: AppContainer, gatePhone: String): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = ResidentPortalViewModel(
                    gatePhone = gatePhone,
                    api = container.api,
                    sseClient = container.gateSseClient,
                    clockMs = SystemClock::elapsedRealtime,
                    traceStarter = { name -> FirebaseHelper.startTrace(container.appContext, name) },
                    eventLogger = { name, params -> FirebaseHelper.logProductEvent(container.appContext, name, params) }
                ) as T
            }
    }
}
