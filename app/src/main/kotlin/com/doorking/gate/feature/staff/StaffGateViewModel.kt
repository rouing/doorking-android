package com.doorking.gate.feature.staff

import android.os.Trace
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BulkResidentsRequest
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.CloudRecoveryAction
import com.doorking.gate.core.network.ConflictDecisionRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateEventPayload
import com.doorking.gate.core.network.GateEventStream
import com.doorking.gate.core.network.GateFeaturesDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateStreamEvent
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.InstructionsPdfRequest
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.JobErrorCode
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
import com.doorking.gate.core.network.StartSendRequest
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.network.changedRelayNameSettings
import com.doorking.gate.core.network.errorBodyText
import com.doorking.gate.core.network.normalize1812RelayName
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.network.relayNameSettingKey
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.push.PerfTraceHandle
import com.doorking.gate.core.ui.components.PartialLoadState
import com.doorking.gate.core.ui.formatLocalTime
import com.doorking.gate.feature.admin.GateResourcesRegistry
import com.doorking.gate.feature.admin.ResourceLoadResult
import com.doorking.gate.feature.admin.ResourceSaveResult
import com.doorking.gate.feature.admin.isSettingsChangedConflict
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

data class StaffLiveState(
    val job: JobDto? = null,
    val relays: List<RelayDto> = emptyList(),
    val relayTimers: List<RelayTimerDto> = emptyList(),
    val relaysCheckedAt: String = "",
    val relaysBusy: Boolean = false,
    val jobActionBusy: Boolean = false,
    val jobActionError: String? = null,
    val jobConflictGeneration: Long? = null,
    val jobAwaitingReplacement: Boolean = false
)

/** Immutable confirmation object shared by ordinary Send and Overwrite so the exact shown preview hash is sent. */
data class SendConfirmation(
    val preview: SendPreviewDto,
    val forceOverwrite: Boolean = false,
    val expectedConflictGeneration: Long? = null,
    val isCloudOverwrite: Boolean = false,
    val gateEventVersion: Long = 0L,
    val notice: String? = null
)

/** Captures a relay's label and its resource revision from the same server read. */
data class RelayRenameBase(val relay: Int, val label: String, val revision: String?)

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
    val sendConfirmation: SendConfirmation? = null,
    val sendPreviewBusy: Boolean = false,
    val gateEventRevision: Long = 0L,
    val connType: String = GateConnTypes.DEFAULT,
    val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    val openableRelays: List<Int>? = null,
    val boardRevision: String? = null,
    val editBusy: Boolean = false,
    val partialLoad: PartialLoadState = PartialLoadState(),
    val bannerMessage: String? = null,
    val error: String? = null,
    val relayRenameBase: RelayRenameBase? = null,
    val relayRenameEditing: Int? = null,
    val relayRenameLoading: Boolean = false,
    val relayRenameSaving: Boolean = false,
    val relayRenameError: String? = null
) {
    val supportsServerInitiated: Boolean
        get() = GateConnTypes.supportsServerInitiated(connType, capabilities)

    val supportsLiveRelays: Boolean
        get() = capabilities.liveRelays && connType != GateConnTypes.LOCAL_SERIAL

    val isSeries1812: Boolean
        get() = GateSystemFamilies.isSeries1812(capabilities.systemFamily)

    val isManualRelayRefreshOnly: Boolean
        get() = capabilities.manualRelayRefreshOnly
}

/**
 * Builds a `POST /residents` (when [existing] is null) or changed-only `PUT` payload for Series
 * 30/4E residents and vendors, stripping keys whose [GateCapabilities] flag is false.
 */
internal fun buildSeries30ResidentPatch(
    existing: ResidentRowDto?,
    isVendor: Boolean,
    directoryCode: String,
    name: String,
    areaCode: String,
    phone: String,
    entryCode: String,
    securityLevel: Int?,
    hidden: Boolean?,
    cards: List<String>?,
    portalEnabled: Boolean?,
    portalEmail: String?,
    capabilities: GateCapabilities,
    floor: String? = null,
    elevatorRef: String? = null,
    features: GateFeaturesDto? = null
): JsonObject = buildJsonObject {
    val trimmedName = name.trim()
    val trimmedPhone = phone.trim()
    val digitsArea = areaCode.filter { ch -> ch in '0'..'9' }
    val digitsEntry = entryCode.filter { ch -> ch in '0'..'9' }
    val canWriteFloor = !isVendor && capabilities.supportsElevators && features?.floors != false
    val canWriteElevatorRef = !isVendor && capabilities.supportsElevators && features?.elevators != false

    if (existing == null) {
        if (directoryCode.isNotBlank()) put("directoryCode", JsonPrimitive(directoryCode.trim()))
        put("type", JsonPrimitive(if (isVendor) "Vendor" else "Resident"))
        put("name", JsonPrimitive(trimmedName))
        if (!isVendor) {
            if (capabilities.supportsAreaCodes) put("areaCode", JsonPrimitive(digitsArea))
            put("phone", JsonPrimitive(trimmedPhone))
            if (capabilities.supportsHiddenDirectory && hidden != null) put("hidden", JsonPrimitive(hidden))
            if (canWriteFloor && floor != null) {
                val floorInt = floor.trim().toIntOrNull()
                if (floorInt != null && floorInt in 1..64) put("floor", JsonPrimitive(floorInt))
            }
            if (canWriteElevatorRef && elevatorRef != null) {
                val elevInt = elevatorRef.trim().toIntOrNull()
                if (elevInt != null && elevInt in 1..8) put("elevatorRef", JsonPrimitive(elevInt))
            }
            val trimmedEmail = portalEmail?.trim()
            if (!trimmedEmail.isNullOrEmpty()) put("email", JsonPrimitive(trimmedEmail))
            if (portalEnabled == true) {
                put("portalEnabled", JsonPrimitive(!trimmedEmail.isNullOrEmpty()))
            }
        }
        put("entryCode", JsonPrimitive(digitsEntry))
        if (capabilities.supportsSecurityLevels && securityLevel != null) {
            put("securityLevel", JsonPrimitive(securityLevel.coerceIn(0, 30)))
        }
        if (capabilities.supportsCards && cards != null) {
            put("cards", JsonArray(cards.map { JsonPrimitive(it.trim()) }))
        }
        return@buildJsonObject
    }

    if (trimmedName != existing.name.trim()) put("name", JsonPrimitive(trimmedName))
    if (!isVendor) {
        val existingArea = existing.areaCode.filter { ch -> ch in '0'..'9' }
        if (capabilities.supportsAreaCodes && digitsArea != existingArea) {
            put("areaCode", JsonPrimitive(digitsArea))
        }
        if (trimmedPhone != existing.phone.trim()) put("phone", JsonPrimitive(trimmedPhone))
        if (capabilities.supportsHiddenDirectory && hidden != null && hidden != existing.hidden) {
            put("hidden", JsonPrimitive(hidden))
        }
        if (canWriteFloor && floor != null) {
            val trimmedFloor = floor.trim()
            val existingFloor = existing.floor?.contentOrNull?.trim().orEmpty()
            val nextFloorInt = trimmedFloor.toIntOrNull()
            val existingFloorInt = existingFloor.toIntOrNull()
            when {
                trimmedFloor.isEmpty() -> if (existingFloor.isNotEmpty()) put("floor", JsonPrimitive(""))

                nextFloorInt != null && nextFloorInt in 1..64 -> {
                    if (nextFloorInt != existingFloorInt) put("floor", JsonPrimitive(nextFloorInt))
                }
            }
        }
        if (canWriteElevatorRef && elevatorRef != null) {
            val existingElevInt = existing.elevatorRef?.contentOrNull?.trim()?.toIntOrNull()?.takeIf { it in 1..8 }
            val nextElevInt = elevatorRef.trim().toIntOrNull()
            // Series 30 PUT/POST /residents rejects empty/null/0 elevatorRef; only integer 1..8 is valid.
            if (nextElevInt != null && nextElevInt in 1..8 && nextElevInt != existingElevInt) {
                put("elevatorRef", JsonPrimitive(nextElevInt))
            }
        }
        val trimmedEmail = portalEmail?.trim()
        val existingEmail = existing.email.orEmpty().trim()
        if (trimmedEmail != null && trimmedEmail != existingEmail) {
            put("email", JsonPrimitive(trimmedEmail))
        }
        if (portalEnabled != null) {
            val nextEnabled = portalEnabled && !trimmedEmail.isNullOrEmpty()
            if (nextEnabled != (existing.portalEnabled == true)) {
                put("portalEnabled", JsonPrimitive(nextEnabled))
            }
        }
    }
    val existingEntry = existing.entryCode.filter { ch -> ch in '0'..'9' }
    if (digitsEntry != existingEntry) put("entryCode", JsonPrimitive(digitsEntry))
    if (capabilities.supportsSecurityLevels && securityLevel != null) {
        val existingSecLevel = existing.securityLevel?.content?.toIntOrNull()
        if (securityLevel != existingSecLevel) {
            put("securityLevel", JsonPrimitive(securityLevel.coerceIn(0, 30)))
        }
    }
    if (capabilities.supportsCards && cards != null) {
        val nextCards = cards.map(::normalizeCardCode)
        val existingCards = existing.cards.map(::normalizeCardCode)
        if (nextCards != existingCards) {
            put("cards", JsonArray(cards.map { JsonPrimitive(it.trim()) }))
        }
    }
}

/**
 * Builds a `POST /residents` (when [existing] is null) or changed-only `PUT` payload for 1812
 * slots. Never emits `phone` for directory codes 01..23 or device-only slots `dev-51..100`.
 */
internal fun build1812ResidentPatch(
    existing: ResidentRowDto?,
    directoryCode: String,
    name: String,
    phone: String,
    deviceOnly: Boolean?,
    devType: String?,
    deviceNumber: String?,
    timeZones: List<Int>?,
    relayMode: String?,
    portalEnabled: Boolean?,
    portalEmail: String?,
    entryCodeDigits: Int
): JsonObject = buildJsonObject {
    val slotKey = existing?.directoryCode ?: directoryCode.trim()
    val effectiveDeviceOnly = deviceOnly ?: (existing?.deviceOnly == true)
    val phoneAllowed = !effectiveDeviceOnly && phoneAllowedForSlot1812(slotKey)
    val trimmedName = name.trim()
    val trimmedPhone = phone.trim()

    if (existing == null) {
        if (directoryCode.isNotBlank()) put("directoryCode", JsonPrimitive(directoryCode.trim()))
        put("name", JsonPrimitive(trimmedName))
        put("type", JsonPrimitive(if (effectiveDeviceOnly) "Device" else "Resident"))
        put("deviceOnly", JsonPrimitive(effectiveDeviceOnly))
        if (phoneAllowed) put("phone", JsonPrimitive(trimmedPhone))
        val trimmedDevType = devType?.trim().orEmpty()
        val trimmedDevNum = deviceNumber?.trim().orEmpty()
        if (trimmedDevType.isNotEmpty() && trimmedDevNum.isNotEmpty()) {
            val formatted = formatDeviceNumber1812(trimmedDevType, trimmedDevNum, entryCodeDigits)
            put("devType", JsonPrimitive(trimmedDevType))
            put("deviceNumber", JsonPrimitive(formatted))
            if (trimmedDevType == "access_code") put("entryCode", JsonPrimitive(formatted))
            if (trimmedDevType == "card") put("cards", JsonArray(listOf(JsonPrimitive(formatted))))
        } else {
            put("devType", JsonPrimitive(""))
            put("deviceNumber", JsonPrimitive(""))
        }
        if (timeZones != null) put("timeZones", JsonArray(timeZones.map { JsonPrimitive(it) }))
        if (!relayMode.isNullOrBlank()) put("relayMode", JsonPrimitive(relayMode))
        if (!effectiveDeviceOnly) {
            val trimmedEmail = portalEmail?.trim()
            if (!trimmedEmail.isNullOrEmpty()) put("email", JsonPrimitive(trimmedEmail))
            if (portalEnabled == true) {
                put("portalEnabled", JsonPrimitive(!trimmedEmail.isNullOrEmpty()))
            }
        }
        return@buildJsonObject
    }

    if (trimmedName != existing.name.trim()) put("name", JsonPrimitive(trimmedName))
    if (deviceOnly != null && deviceOnly != (existing.deviceOnly == true)) {
        put("deviceOnly", JsonPrimitive(deviceOnly))
    }
    if (phoneAllowed && trimmedPhone != existing.phone.trim()) {
        put("phone", JsonPrimitive(trimmedPhone))
    }
    if (devType != null || deviceNumber != null) {
        val existingDevType = existing.devType?.trim().orEmpty()
        val existingDevNum = existing.deviceNumber?.trim().orEmpty()
        val trimmedDevType = devType?.trim().orEmpty()
        val trimmedDevNum = deviceNumber?.trim().orEmpty()
        if (trimmedDevType.isNotEmpty() && trimmedDevNum.isNotEmpty()) {
            val formatted = formatDeviceNumber1812(trimmedDevType, trimmedDevNum, entryCodeDigits)
            if (trimmedDevType != existingDevType || formatted != existingDevNum) {
                put("devType", JsonPrimitive(trimmedDevType))
                put("deviceNumber", JsonPrimitive(formatted))
                if (trimmedDevType == "access_code") put("entryCode", JsonPrimitive(formatted))
                if (trimmedDevType == "card") put("cards", JsonArray(listOf(JsonPrimitive(formatted))))
            }
        } else if (trimmedDevType != existingDevType || trimmedDevNum != existingDevNum) {
            put("devType", JsonPrimitive(""))
            put("deviceNumber", JsonPrimitive(""))
        }
    }
    if (timeZones != null && timeZones.sorted() != existing.timeZones.orEmpty().sorted()) {
        put("timeZones", JsonArray(timeZones.map { JsonPrimitive(it) }))
    }
    if (!relayMode.isNullOrBlank() && relayMode != existing.relayMode) {
        put("relayMode", JsonPrimitive(relayMode))
    }
    if (!effectiveDeviceOnly) {
        val trimmedEmail = portalEmail?.trim()
        val existingEmail = existing.email.orEmpty().trim()
        if (trimmedEmail != null && trimmedEmail != existingEmail) {
            put("email", JsonPrimitive(trimmedEmail))
        }
        if (portalEnabled != null) {
            val nextEnabled = portalEnabled && !trimmedEmail.isNullOrEmpty()
            if (nextEnabled != (existing.portalEnabled == true)) {
                put("portalEnabled", JsonPrimitive(nextEnabled))
            }
        }
    }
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
    private val traceStarter: (String) -> PerfTraceHandle? = { null }
) : ViewModel() {

    private val _uiState = MutableStateFlow(StaffGateUiState())
    val uiState: StateFlow<StaffGateUiState> = _uiState.asStateFlow()

    private val _liveState = MutableStateFlow(StaffLiveState())
    val liveState: StateFlow<StaffLiveState> = _liveState.asStateFlow()

    private val _jobFinishedRefreshEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val jobFinishedRefreshEvents: SharedFlow<Unit> = _jobFinishedRefreshEvents.asSharedFlow()

    private var loadJob: Job? = null
    private var refreshJobJob: Job? = null
    private var sseJob: Job? = null
    private var jobPoll: Job? = null
    private var snapPoll: Job? = null
    private var relayRenameSeq = 0L
    private val gateResources get() = GateResourcesRegistry.forGate(gatePhone)
    private var active: Boolean = false
    private var sseDisabled: Boolean = false
    private var sseFallbackPollingAllowed: Boolean = (sseClient == null)
    private var expectingJobStart: Boolean = false
    private var hasLoadedOnce: Boolean = false
    private var lastJobRefreshMs: Long = Long.MIN_VALUE
    private var conflictGenerationCounter: Long = 0L
    private var jobReplacementSeq: Long = 0L
    private var lastRefreshedTerminalJobKey: String? = null
    private var lastKnownDkCloudEnabled: Boolean? = null
    private var sendPreviewSeq: Long = 0L
    private var gateEventVersion: Long = 0L
    private var hasSeenInitialGateEvent: Boolean = false
    private var jobSnapshotSeq: Long = 0L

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
            val resumeJob = _liveState.value.job?.state == "running" || expectingJobStart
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

    fun setGateCapabilities(
        connType: String,
        capabilities: GateCapabilities,
        openableRelays: List<Int>? = _uiState.value.openableRelays,
        boardRevision: String? = _uiState.value.boardRevision,
        dkCloudEnabled: Boolean? = lastKnownDkCloudEnabled
    ) {
        if (dkCloudEnabled != null) {
            lastKnownDkCloudEnabled = dkCloudEnabled
        }
        val current = _uiState.value
        if (current.connType == connType &&
            current.capabilities == capabilities &&
            current.openableRelays == openableRelays &&
            current.boardRevision == boardRevision
        ) {
            return
        }
        _uiState.value = current.copy(
            connType = connType,
            capabilities = capabilities,
            openableRelays = openableRelays,
            boardRevision = boardRevision
        )
        if (!capabilities.liveRelays || connType == GateConnTypes.LOCAL_SERIAL) {
            _liveState.value = _liveState.value.copy(
                relays = emptyList(),
                relayTimers = emptyList(),
                relaysCheckedAt = "",
                relaysBusy = false
            )
        }
    }

    fun loadAll(initial: Boolean = false) {
        loadJob?.cancel()
        val jobReadSeq = jobSnapshotSeq
        loadJob = viewModelScope.launch {
            val traceCookie = TRACE_COOKIE.incrementAndGet()
            runCatchingNonFatal { Trace.beginAsyncSection("Doorking:StaffLoadAll", traceCookie) }
            try {
                _uiState.value = _uiState.value.copy(
                    loading = initial || !hasLoadedOnce,
                    refreshing = !initial && hasLoadedOnce,
                    error = null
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
                                res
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
                                res
                            } finally {
                                txTrace?.putAttribute("outcome", txOutcome)
                                txTrace?.stop()
                            }
                        }
                        val prefsDeferred = async {
                            when (val loaded = gateResources.loadPrefs(api)) {
                                is ResourceLoadResult.Loaded -> Result.success(loaded.data)
                                is ResourceLoadResult.Failed -> Result.failure(IllegalStateException(loaded.message))
                            }
                        }
                        val camsDeferred = async { runCatchingNonFatal { api.getCameras(gatePhone).settings } }
                        val snapsDeferred = async { runCatchingNonFatal { api.getSnapshots(gatePhone) } }
                        val jobDeferred = async { runCatchingNonFatal { api.getJob(gatePhone) } }
                        val residentsRes = resDeferred.await()
                        val dataRes = dataDeferred.await()
                        val prefsRes = prefsDeferred.await()
                        val camsRes = camsDeferred.await()
                        val snapsRes = snapsDeferred.await()
                        val jobRes = jobDeferred.await()
                        val prev = _uiState.value
                        val failedSections = buildList {
                            if (residentsRes.isFailure) add("directory")
                            if (dataRes.isFailure) add("activity")
                            if (prefsRes.isFailure) add("preferences")
                            if (camsRes.isFailure) add("cameras")
                            if (snapsRes.isFailure) add("snapshots")
                            if (jobRes.isFailure) add("job status")
                        }
                        val data = dataRes.getOrNull()
                        val rawTransactions = if (data != null) data.transactions?.rows.orEmpty() else prev.transactions
                        val visibleTransactions = if (data != null) {
                            withContext(Dispatchers.Default) { hidePortalHoldNoise(rawTransactions) }
                        } else {
                            prev.visibleTransactions
                        }
                        val snapsReply = snapsRes.getOrNull()
                        LoadedGateBundle(
                            residents = residentsRes.getOrNull() ?: prev.residentsReply,
                            transactions = rawTransactions,
                            visibleTransactions = visibleTransactions,
                            txNextBefore = if (data != null) data.transactions?.next else prev.txNextBefore,
                            prefs = prefsRes.getOrNull() ?: prev.prefs,
                            cameras = if (camsRes.isSuccess) camsRes.getOrNull() else prev.cameras,
                            snapshots = snapsReply?.snapshots ?: prev.snapshots,
                            snapRun = if (snapsRes.isSuccess) snapsReply?.run else prev.snapRun,
                            job = jobRes.getOrNull(),
                            jobLoaded = jobRes.isSuccess,
                            failedSections = failedSections
                        )
                    }
                }
                    .onSuccess { b ->
                        hasLoadedOnce = true
                        lastJobRefreshMs = clockMs()
                        if (jobSnapshotSeq == jobReadSeq) {
                            if (b.job != null) {
                                applyJobSnapshot(b.job)
                            } else if (b.jobLoaded && !_liveState.value.jobAwaitingReplacement) {
                                jobSnapshotSeq += 1L
                                expectingJobStart = false
                                _liveState.value = _liveState.value.copy(job = null, jobConflictGeneration = null)
                            }
                        }
                        _uiState.value = _uiState.value.copy(
                            loading = false,
                            refreshing = false,
                            residentsReply = b.residents,
                            transactions = b.transactions,
                            visibleTransactions = b.visibleTransactions,
                            txNextBefore = b.txNextBefore,
                            prefs = gateResources.prefs.state.value.data ?: b.prefs,
                            cameras = b.cameras,
                            snapshots = b.snapshots,
                            snapRun = b.snapRun,
                            partialLoad = PartialLoadState(b.failedSections)
                        )
                        if (b.job?.state == "running" && sseFallbackPollingAllowed) startJobPolling()
                        if (b.snapRun?.state == "running") startSnapPolling()
                    }
                    .onFailure { err ->
                        _uiState.value = _uiState.value.copy(
                            loading = false,
                            refreshing = false,
                            error = ApiClientFactory.parseErrorMessage(err)
                        )
                    }
            } finally {
                runCatchingNonFatal { Trace.endAsyncSection("Doorking:StaffLoadAll", traceCookie) }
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
                            txNextBefore = page?.next
                        )
                    }
                    .onFailure { err ->
                        _uiState.value = _uiState.value.copy(
                            loadingOlderTx = false,
                            error = ApiClientFactory.parseErrorMessage(err)
                        )
                    }
            } finally {
                txTrace?.putAttribute("outcome", txOutcome)
                txTrace?.stop()
            }
        }
    }

    fun clearJobActionError() {
        if (_liveState.value.jobActionError != null) {
            _liveState.value = _liveState.value.copy(jobActionError = null)
        }
    }

    private fun terminalJobKey(job: JobDto): String? {
        if (job.state != "done" && job.state != "failed") return null
        return "${job.what.orEmpty()}:${job.state}:${job.startedAt.orEmpty()}:${job.finishedAt.orEmpty()}:" +
            "${job.errorCode?.name.orEmpty()}:${job.sendResult?.wireValue.orEmpty()}:" +
            "${job.accountFenceUntil.orEmpty()}:${job.error.orEmpty()}"
    }

    private fun maybeReloadForTerminalJob(incoming: JobDto) {
        val key = terminalJobKey(incoming) ?: return
        if (key == lastRefreshedTerminalJobKey) return
        lastRefreshedTerminalJobKey = key
        loadAll(initial = false)
        // When SSE is unavailable (fallback polling), finished jobs still trigger a session refresh.
        if (sseClient == null || sseDisabled || sseFallbackPollingAllowed) {
            _jobFinishedRefreshEvents.tryEmit(Unit)
        }
    }

    /**
     * Only the very first gate event after opening this screen may be ignored when equal to held state.
     * Every other gate event (including the first after any reconnect) invalidates open/in-flight previews
     * and reloads gate info, working-copy state, and open settings baselines.
     */
    private fun handleGateEvent(gateEvent: GateEventPayload) {
        val current = _uiState.value
        val differs = gateEvent.connType != current.connType ||
            gateEvent.capabilities != current.capabilities ||
            (lastKnownDkCloudEnabled != null && gateEvent.dkCloudEnabled != lastKnownDkCloudEnabled)
        val isInitialForScreen = !hasSeenInitialGateEvent
        hasSeenInitialGateEvent = true
        lastKnownDkCloudEnabled = gateEvent.dkCloudEnabled
        if (isInitialForScreen && !differs) return

        gateEventVersion += 1L
        jobSnapshotSeq += 1L
        invalidateSendPreview()
        setGateCapabilities(
            connType = gateEvent.connType,
            capabilities = gateEvent.capabilities,
            dkCloudEnabled = gateEvent.dkCloudEnabled
        )
        _uiState.value = _uiState.value.copy(gateEventRevision = gateEventVersion)
        _jobFinishedRefreshEvents.tryEmit(Unit)
        loadAll(initial = false)
    }

    private fun applyJobSnapshot(incoming: JobDto, fromExplicitRefresh: Boolean = false) {
        jobSnapshotSeq += 1L
        val currentLive = _liveState.value
        val prevJob = currentLive.job
        val sameSnapshot = prevJob == incoming
        val isOverwriteConflict = incoming.state == "failed" && (
            incoming.errorCode == JobErrorCode.BOARD_CHANGED_OUT_OF_BAND ||
                incoming.recovery == CloudRecoveryAction.OVERWRITE
            )
        val newConflictGeneration = when {
            !isOverwriteConflict -> null
            sameSnapshot && currentLive.jobConflictGeneration != null -> currentLive.jobConflictGeneration
            else -> ++conflictGenerationCounter
        }
        val nextAwaiting: Boolean
        val nextError: String?
        if (!sameSnapshot) {
            jobReplacementSeq += 1L
            expectingJobStart = false
            nextAwaiting = false
            nextError =
                if (currentLive.jobAwaitingReplacement || currentLive.jobActionError in AWAITING_REFRESH_ERRORS) {
                    null
                } else {
                    currentLive.jobActionError
                }
        } else {
            nextAwaiting = currentLive.jobAwaitingReplacement
            nextError = if (fromExplicitRefresh && currentLive.jobActionError in AWAITING_REFRESH_ERRORS) {
                null
            } else {
                currentLive.jobActionError
            }
        }
        val replacedRealJob = prevJob != null && prevJob.state != "idle" && incoming.state == "idle"
        if (!sameSnapshot && (replacedRealJob || newConflictGeneration != currentLive.jobConflictGeneration)) {
            invalidateSendPreview()
        }
        _liveState.value = currentLive.copy(
            job = incoming,
            jobConflictGeneration = newConflictGeneration,
            jobAwaitingReplacement = nextAwaiting,
            jobActionError = nextError
        )
    }

    fun startPull(what: String, fromJobDialog: Boolean = false) {
        if (fromJobDialog && (_liveState.value.jobActionBusy || _liveState.value.jobAwaitingReplacement)) return
        val blockedMsg = when {
            !_uiState.value.supportsServerInitiated -> GateConnTypes.LOCAL_SERIAL_SYNC_BANNER

            what == "residents" -> {
                val fenceMs = fencedCheckPullUntil(_liveState.value.job)?.let(::parseFenceEpochMs)
                if (fenceMs != null && fenceMs > System.currentTimeMillis()) {
                    accountFenceMessage(formatLocalTime(Instant.ofEpochMilli(fenceMs)))
                } else {
                    null
                }
            }

            else -> null
        }
        if (blockedMsg != null) {
            if (fromJobDialog) {
                _liveState.value = _liveState.value.copy(
                    jobActionBusy = false,
                    jobAwaitingReplacement = false,
                    jobActionError = blockedMsg
                )
            } else {
                _uiState.value = _uiState.value.copy(error = blockedMsg)
            }
            return
        }
        val originReplacementSeq = jobReplacementSeq
        if (fromJobDialog) {
            _liveState.value = _liveState.value.copy(
                jobActionBusy = true,
                jobAwaitingReplacement = false,
                jobActionError = null
            )
        }
        viewModelScope.launch {
            if (!fromJobDialog) {
                _uiState.value = _uiState.value.copy(error = null)
            }
            runCatchingNonFatal {
                api.startPull(gatePhone, PullRequest(what))
            }
                .onSuccess {
                    val supersededDuringRequest = jobReplacementSeq != originReplacementSeq
                    if (!supersededDuringRequest) {
                        expectingJobStart = true
                    }
                    if (fromJobDialog) {
                        _liveState.value = _liveState.value.copy(
                            jobActionBusy = false,
                            jobAwaitingReplacement = !supersededDuringRequest,
                            jobActionError = null
                        )
                    }
                    _uiState.value = _uiState.value.copy(bannerMessage = "Pulling $what from gate…")
                    if (!supersededDuringRequest && sseFallbackPollingAllowed) startJobPolling()
                }
                .onFailure { err ->
                    val msg = ApiClientFactory.parseErrorMessage(err, "Could not start pull")
                    if (fromJobDialog) {
                        _liveState.value = _liveState.value.copy(
                            jobActionBusy = false,
                            jobAwaitingReplacement = false,
                            jobActionError = msg
                        )
                    } else {
                        _uiState.value = _uiState.value.copy(error = msg)
                    }
                }
        }
    }

    fun loadSendPreview(
        forceOverwrite: Boolean = false,
        expectedConflictGeneration: Long? = null,
        isCloudOverwrite: Boolean = false,
        preserveError: Boolean = false,
        notice: String? = null
    ) {
        if (forceOverwrite) {
            val currentConflictGeneration = _liveState.value.jobConflictGeneration
            if (expectedConflictGeneration == null || currentConflictGeneration == null ||
                currentConflictGeneration != expectedConflictGeneration
            ) {
                _uiState.value = _uiState.value.copy(
                    sendConfirmation = null,
                    error = STALE_CONFLICT_MESSAGE,
                    bannerMessage = STALE_CONFLICT_MESSAGE
                )
                _liveState.value = _liveState.value.copy(
                    jobActionBusy = false,
                    jobActionError = STALE_CONFLICT_MESSAGE
                )
                return
            }
        }
        val seq = ++sendPreviewSeq
        val capturedGateVersion = gateEventVersion
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                sendPreviewBusy = true,
                error = if (preserveError) _uiState.value.error else null
            )
            runCatchingNonFatal { api.previewSend(gatePhone) }
                .onSuccess { preview ->
                    if (seq != sendPreviewSeq) return@launch
                    _uiState.value = _uiState.value.copy(
                        sendPreviewBusy = false,
                        sendConfirmation = SendConfirmation(
                            preview = preview,
                            forceOverwrite = forceOverwrite,
                            expectedConflictGeneration = expectedConflictGeneration,
                            isCloudOverwrite = isCloudOverwrite,
                            gateEventVersion = capturedGateVersion,
                            notice = notice
                        )
                    )
                }
                .onFailure { err ->
                    if (seq != sendPreviewSeq) return@launch
                    val message = ApiClientFactory.parseErrorMessage(err)
                    _uiState.value = _uiState.value.copy(
                        sendPreviewBusy = false,
                        error = message,
                        bannerMessage = message
                    )
                }
        }
    }

    private fun invalidateSendPreview() {
        sendPreviewSeq += 1L
        val current = _uiState.value
        if (current.sendConfirmation != null || current.sendPreviewBusy) {
            _uiState.value = current.copy(sendConfirmation = null, sendPreviewBusy = false)
        }
    }

    fun dismissSendPreview() {
        invalidateSendPreview()
    }

    fun confirmSend(confirmation: SendConfirmation, onAccepted: () -> Unit = {}) {
        startSendInternal(confirmation, onAccepted)
    }

    private fun startSendInternal(confirmation: SendConfirmation, onAccepted: () -> Unit) {
        if (_liveState.value.jobActionBusy || _liveState.value.jobAwaitingReplacement) return
        val expectedDiffHash = confirmation.preview.diffHash?.takeIf { it.isNotBlank() }
        if (expectedDiffHash == null) {
            val message = "Preview is missing its change hash. Open preview again before sending."
            _uiState.value = _uiState.value.copy(
                sendConfirmation = null,
                error = message,
                bannerMessage = message
            )
            return
        }
        if (confirmation.forceOverwrite) {
            val currentConflictGeneration = _liveState.value.jobConflictGeneration
            if (confirmation.expectedConflictGeneration == null || currentConflictGeneration == null ||
                currentConflictGeneration != confirmation.expectedConflictGeneration
            ) {
                _uiState.value = _uiState.value.copy(
                    sendConfirmation = null,
                    error = STALE_CONFLICT_MESSAGE,
                    bannerMessage = STALE_CONFLICT_MESSAGE
                )
                _liveState.value = _liveState.value.copy(
                    jobActionBusy = false,
                    jobActionError = STALE_CONFLICT_MESSAGE
                )
                return
            }
        }
        if (_uiState.value.sendConfirmation != confirmation || confirmation.gateEventVersion != gateEventVersion) {
            val message = "Preview changed before sending. Open preview again."
            _uiState.value = _uiState.value.copy(
                sendConfirmation = null,
                error = message,
                bannerMessage = message
            )
            return
        }
        if (!_uiState.value.supportsServerInitiated) {
            val message = GateConnTypes.LOCAL_SERIAL_SYNC_BANNER
            _uiState.value = _uiState.value.copy(
                sendConfirmation = null,
                error = message,
                bannerMessage = message
            )
            _liveState.value = _liveState.value.copy(
                jobActionBusy = false,
                jobAwaitingReplacement = false,
                jobActionError = message
            )
            return
        }
        if (!_uiState.value.capabilities.writesEnabled) {
            val message = WRITES_DISABLED_1812_NOTICE
            _uiState.value = _uiState.value.copy(
                sendConfirmation = null,
                error = message,
                bannerMessage = message
            )
            _liveState.value = _liveState.value.copy(
                jobActionBusy = false,
                jobAwaitingReplacement = false,
                jobActionError = message
            )
            return
        }
        val previewFence = resolveSendDialogFence(confirmation.preview)
        if (previewFence.actionDisabled) {
            val message = previewFence.fenceLabel?.let(::accountFenceMessage)
                ?: previewFence.sendBlockers.firstOrNull()?.message?.takeIf { it.isNotBlank() }
                ?: "Send is currently blocked. Review the issues before sending."
            _uiState.value = _uiState.value.copy(error = message, bannerMessage = message)
            _liveState.value = _liveState.value.copy(
                jobActionBusy = false,
                jobAwaitingReplacement = false,
                jobActionError = message
            )
            return
        }
        val originReplacementSeq = jobReplacementSeq
        _liveState.value = _liveState.value.copy(
            jobActionBusy = true,
            jobAwaitingReplacement = false,
            jobActionError = null
        )
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(sendConfirmation = null)
            val request = StartSendRequest(
                confirm = true,
                forceOverwrite = if (confirmation.forceOverwrite) true else null,
                expectedDiffHash = expectedDiffHash
            )
            runCatchingNonFatal { api.startSend(gatePhone, request) }
                .onSuccess {
                    val supersededDuringRequest = jobReplacementSeq != originReplacementSeq
                    if (!supersededDuringRequest) {
                        expectingJobStart = true
                    }
                    _liveState.value = _liveState.value.copy(
                        jobActionBusy = false,
                        jobAwaitingReplacement = !supersededDuringRequest,
                        jobActionError = null
                    )
                    _uiState.value = _uiState.value.copy(bannerMessage = "Sending changes to gate…")
                    onAccepted()
                    if (!supersededDuringRequest && sseFallbackPollingAllowed) startJobPolling()
                }
                .onFailure { err ->
                    val message = ApiClientFactory.parseErrorMessage(err)
                    val errorCode = (err as? retrofit2.HttpException)
                        ?.takeIf { it.code() == 409 }
                        ?.let { ApiClientFactory.parseApiErrorResponse(it.errorBodyText())?.code }
                    val isHashConflict = err is retrofit2.HttpException && err.code() == 409 &&
                        (
                            errorCode == "SEND_PREVIEW_CHANGED" ||
                                (errorCode == null && message.contains("preview", ignoreCase = true))
                            )
                    _liveState.value = _liveState.value.copy(
                        jobActionBusy = false,
                        jobAwaitingReplacement = false,
                        jobActionError = message
                    )
                    if (isHashConflict) {
                        _uiState.value = _uiState.value.copy(error = message, bannerMessage = message)
                        loadSendPreview(
                            forceOverwrite = confirmation.forceOverwrite,
                            expectedConflictGeneration = confirmation.expectedConflictGeneration,
                            isCloudOverwrite = confirmation.isCloudOverwrite,
                            preserveError = true,
                            notice = message
                        )
                    } else {
                        _uiState.value = _uiState.value.copy(error = message, bannerMessage = message)
                    }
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
                api.decideConflict(gatePhone, ConflictDecisionRequest(kind = kind, key = key, choice = take))
            }
                .onSuccess { loadAll(initial = false) }
                .onFailure { err ->
                    _uiState.value =
                        _uiState.value.copy(error = ApiClientFactory.parseErrorMessage(err, "Conflict update failed"))
                }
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
                        relaysCheckedAt = reply.checkedAt
                    )
                }
                .onFailure { err ->
                    _liveState.value = _liveState.value.copy(relaysBusy = false)
                    _uiState.value = _uiState.value.copy(
                        error = ApiClientFactory.parseErrorMessage(err)
                    )
                }
        }
    }

    fun toggleRelay(relay: Int, holdOpen: Boolean, holdMinutes: Int) {
        if (!_uiState.value.supportsLiveRelays) {
            val state = _uiState.value
            _uiState.value = state.copy(
                error = GateConnTypes.liveRelaysUnavailableMessage(
                    state.connType,
                    state.capabilities,
                    state.boardRevision
                )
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
                api.setRelays(gatePhone, body)
            }
                .onSuccess { reply ->
                    val label = _uiState.value.prefs.relayLabels[relay.toString()] ?: "Relay $relay"
                    val currentLive = _liveState.value
                    _liveState.value = currentLive.copy(
                        relaysBusy = false,
                        relays = reply.relays,
                        relayTimers = reply.timers,
                        relaysCheckedAt = reply?.checkedAt ?: currentLive.relaysCheckedAt
                    )
                    _uiState.value = _uiState.value.copy(
                        bannerMessage = if (holdOpen) "$label held open." else "$label released."
                    )
                }
                .onFailure { err ->
                    _liveState.value = _liveState.value.copy(relaysBusy = false)
                    _uiState.value = _uiState.value.copy(
                        error = ApiClientFactory.parseErrorMessage(err, "Relay command failed")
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
                api.cancelRelayTimer(gatePhone, relay)
            }
                .onSuccess { reply ->
                    val currentLive = _liveState.value
                    _liveState.value = currentLive.copy(
                        relaysBusy = false,
                        relayTimers = reply.timers
                    )
                    _uiState.value = _uiState.value.copy(
                        bannerMessage = "Auto-release timer cancelled."
                    )
                }
                .onFailure { err ->
                    _liveState.value = _liveState.value.copy(relaysBusy = false)
                    _uiState.value = _uiState.value.copy(
                        error = ApiClientFactory.parseErrorMessage(err, "Timer cancel failed")
                    )
                }
        }
    }

    fun clearRelayRenameBase() {
        relayRenameSeq += 1L
        _uiState.value = _uiState.value.copy(
            relayRenameBase = null,
            relayRenameEditing = null,
            relayRenameLoading = false,
            relayRenameSaving = false,
            relayRenameError = null
        )
    }

    /** Loads the current relay label and resource revision together so they always match. */
    fun prepareRelayRename(relay: Int) {
        val snapshot = _uiState.value
        val seq = ++relayRenameSeq
        _uiState.value = snapshot.copy(
            relayRenameBase = null,
            relayRenameEditing = relay,
            relayRenameLoading = true,
            relayRenameError = null
        )
        viewModelScope.launch {
            if (snapshot.isSeries1812) {
                when (val load = gateResources.loadSettings(api)) {
                    is ResourceLoadResult.Loaded -> {
                        if (seq != relayRenameSeq) return@launch
                        val reply = load.data
                        val key = relayNameSettingKey(relay)
                        val label = reply.fields.firstOrNull { it.key == key }?.value.orEmpty()
                        val updatedLabels = if (label.isEmpty()) {
                            _uiState.value.prefs.relayLabels - relay.toString()
                        } else {
                            _uiState.value.prefs.relayLabels + (relay.toString() to label)
                        }
                        _uiState.value = _uiState.value.copy(
                            prefs = _uiState.value.prefs.copy(relayLabels = updatedLabels),
                            relayRenameBase = RelayRenameBase(relay, label, reply.revision),
                            relayRenameLoading = false,
                            relayRenameError = null
                        )
                    }

                    is ResourceLoadResult.Failed -> {
                        if (seq != relayRenameSeq) return@launch
                        _uiState.value = _uiState.value.copy(
                            relayRenameLoading = false,
                            relayRenameError = load.message,
                            error = load.message
                        )
                    }
                }
            } else {
                when (val load = gateResources.loadPrefs(api)) {
                    is ResourceLoadResult.Loaded -> {
                        if (seq != relayRenameSeq) return@launch
                        val loaded = load.data
                        val label = loaded.relayLabels[relay.toString()].orEmpty()
                        _uiState.value = _uiState.value.copy(
                            prefs = gateResources.prefs.state.value.data ?: loaded,
                            relayRenameBase = RelayRenameBase(relay, label, loaded.revision),
                            relayRenameLoading = false,
                            relayRenameError = null
                        )
                    }

                    is ResourceLoadResult.Failed -> {
                        if (seq != relayRenameSeq) return@launch
                        _uiState.value = _uiState.value.copy(
                            relayRenameLoading = false,
                            relayRenameError = load.message,
                            error = load.message
                        )
                    }
                }
            }
        }
    }

    fun updateRelayLabel(relay: Int, label: String) {
        val snapshot = _uiState.value
        if (snapshot.relayRenameSaving) return
        if (snapshot.isSeries1812) {
            val normalized = normalize1812RelayName(label)
            _uiState.value = snapshot.copy(relayRenameSaving = true, relayRenameError = null, error = null)
            viewModelScope.launch {
                val cachedBase = _uiState.value.relayRenameBase?.takeIf {
                    it.relay == relay && it.revision != null
                }
                val base = cachedBase ?: when (val load = gateResources.loadSettings(api)) {
                    is ResourceLoadResult.Loaded -> {
                        val reply = load.data
                        val key = relayNameSettingKey(relay)
                        val curLabel = reply.fields.firstOrNull { it.key == key }?.value.orEmpty()
                        RelayRenameBase(relay, curLabel, reply.revision)
                    }

                    is ResourceLoadResult.Failed -> {
                        _uiState.value = _uiState.value.copy(
                            relayRenameSaving = false,
                            relayRenameError = load.message,
                            error = load.message
                        )
                        return@launch
                    }
                }
                val patch = changedRelayNameSettings(
                    oldNames = mapOf(relay.toString() to base.label),
                    newNames = mapOf(relay.toString() to normalized)
                )
                if (patch.isEmpty()) {
                    _uiState.value = _uiState.value.copy(
                        relayRenameBase = null,
                        relayRenameEditing = null,
                        relayRenameSaving = false,
                        relayRenameError = null
                    )
                    return@launch
                }
                val body = base.revision?.let { patch + ("expectedRevision" to it) } ?: patch
                when (val result = gateResources.saveSettings(api, base.revision, body)) {
                    is ResourceSaveResult.Ok -> {
                        val updatedLabels = if (normalized.isEmpty()) {
                            _uiState.value.prefs.relayLabels - relay.toString()
                        } else {
                            _uiState.value.prefs.relayLabels + (relay.toString() to normalized)
                        }
                        val banner = if (normalized.isEmpty()) {
                            "Relay $relay name cleared."
                        } else {
                            "Relay $relay renamed to $normalized."
                        }
                        _uiState.value = _uiState.value.copy(
                            prefs = _uiState.value.prefs.copy(relayLabels = updatedLabels),
                            relayRenameBase = null,
                            relayRenameEditing = null,
                            relayRenameSaving = false,
                            relayRenameError = null,
                            bannerMessage = banner
                        )
                    }

                    is ResourceSaveResult.Conflict -> {
                        val reloadedSnap = gateResources.settings.state.value
                        val reloaded = reloadedSnap.data
                        if (reloaded != null) {
                            val key = relayNameSettingKey(relay)
                            val freshLabel = reloaded.fields.firstOrNull { it.key == key }?.value.orEmpty()
                            val freshLabels = if (freshLabel.isEmpty()) {
                                _uiState.value.prefs.relayLabels - relay.toString()
                            } else {
                                _uiState.value.prefs.relayLabels + (relay.toString() to freshLabel)
                            }
                            if (freshLabel == base.label) {
                                // Own relay unchanged: advance dialog revision so the next click saves.
                                val msg = "Another admin changed other settings. Save again to rename this relay."
                                _uiState.value = _uiState.value.copy(
                                    prefs = _uiState.value.prefs.copy(relayLabels = freshLabels),
                                    relayRenameBase = RelayRenameBase(relay, freshLabel, reloadedSnap.revision),
                                    relayRenameSaving = false,
                                    relayRenameError = msg
                                )
                            } else {
                                val msg = "Another admin changed this relay's name. Showing the latest name."
                                _uiState.value = _uiState.value.copy(
                                    prefs = _uiState.value.prefs.copy(relayLabels = freshLabels),
                                    relayRenameBase = null,
                                    relayRenameEditing = null,
                                    relayRenameSaving = false,
                                    relayRenameError = null,
                                    error = msg
                                )
                            }
                        } else {
                            _uiState.value = _uiState.value.copy(
                                relayRenameSaving = false,
                                relayRenameError = result.message,
                                error = result.message
                            )
                        }
                    }

                    is ResourceSaveResult.Failed -> {
                        _uiState.value = _uiState.value.copy(
                            relayRenameSaving = false,
                            relayRenameError = result.message,
                            error = result.message
                        )
                    }
                }
            }
            return
        }
        val baseRev = snapshot.relayRenameBase?.takeIf { it.relay == relay }?.revision
            ?: snapshot.prefs.revision
        if (baseRev == null) {
            val msg = "Gate preferences have not finished loading. Tap Retry first."
            _uiState.value = snapshot.copy(relayRenameError = msg, error = msg)
            return
        }
        _uiState.value = snapshot.copy(relayRenameSaving = true, relayRenameError = null, error = null)
        viewModelScope.launch {
            val normalized = label.trim().take(24).ifBlank { "Relay $relay" }
            val body = buildJsonObject {
                put(
                    "relayLabels",
                    buildJsonObject {
                        put(relay.toString(), JsonPrimitive(normalized))
                    }
                )
                put("expectedRevision", JsonPrimitive(baseRev))
            }
            val resources = GateResourcesRegistry.forGate(gatePhone)
            when (
                val result = resources.savePrefs(
                    api = api,
                    basedOn = baseRev,
                    buildPatch = { body },
                    defaultError = "Could not rename relay"
                )
            ) {
                is ResourceSaveResult.Ok -> {
                    applyRenamedPrefs(result.data, normalized, relay)
                }

                is ResourceSaveResult.Conflict -> {
                    val reloaded = result.reloaded
                    if (reloaded != null) {
                        val freshLabel = reloaded.relayLabels[relay.toString()].orEmpty()
                        val baseLabel = snapshot.relayRenameBase?.takeIf { it.relay == relay }?.label
                            ?: snapshot.prefs.relayLabels[relay.toString()].orEmpty()
                        if (freshLabel == baseLabel) {
                            val msg = "Another admin changed other preferences. Save again to rename this relay."
                            _uiState.value = _uiState.value.copy(
                                prefs = reloaded,
                                relayRenameBase = RelayRenameBase(relay, freshLabel, reloaded.revision),
                                relayRenameSaving = false,
                                relayRenameError = msg
                            )
                        } else {
                            val msg = "Another admin changed this relay's name. Showing the latest name."
                            _uiState.value = _uiState.value.copy(
                                prefs = reloaded,
                                relayRenameBase = null,
                                relayRenameEditing = null,
                                relayRenameSaving = false,
                                relayRenameError = null,
                                error = msg
                            )
                        }
                    } else {
                        _uiState.value = _uiState.value.copy(
                            relayRenameSaving = false,
                            relayRenameError = result.message,
                            error = result.message
                        )
                    }
                }

                is ResourceSaveResult.Failed -> {
                    _uiState.value = _uiState.value.copy(
                        relayRenameSaving = false,
                        relayRenameError = result.message,
                        error = result.message
                    )
                }
            }
        }
    }

    private fun applyRenamedPrefs(updated: GatePrefsDto, normalized: String, relay: Int) {
        _uiState.value = _uiState.value.copy(
            prefs = updated,
            relayRenameBase = null,
            relayRenameEditing = null,
            relayRenameSaving = false,
            relayRenameError = null,
            bannerMessage = "Relay $relay renamed to $normalized."
        )
    }

    fun requestSnapshot(minute: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            runCatchingNonFatal {
                api.runSnapshots(gatePhone, SnapshotRunRequest(minute = minute))
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        snapRun = SnapshotRunDto(state = "running", minute = minute),
                        bannerMessage = "Fetching camera footage for $minute…"
                    )
                    startSnapPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        error = ApiClientFactory.parseErrorMessage(err, "Camera fetch failed")
                    )
                }
        }
    }

    fun requestAllSnapshots() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(error = null)
            val isVideo = _uiState.value.cameras?.mode == "video"
            runCatchingNonFatal {
                api.runSnapshots(gatePhone, SnapshotRunRequest(minute = null))
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        snapRun = SnapshotRunDto(state = "running"),
                        bannerMessage = if (isVideo) "Downloading camera videos…" else "Downloading camera snapshots…"
                    )
                    startSnapPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        error = ApiClientFactory.parseErrorMessage(err, "Camera download failed")
                    )
                }
        }
    }

    fun stopSnapshots() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                error = null,
                snapRun = _uiState.value.snapRun?.copy(stopping = true)
            )
            runCatchingNonFatal {
                api.stopSnapshots(gatePhone)
            }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(bannerMessage = "Stopping camera download…")
                    startSnapPolling()
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        error = ApiClientFactory.parseErrorMessage(err, "Could not stop camera download")
                    )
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
                        snapRun = reply.run
                    )
                    if (reply.run?.state != "running") break
                    delay(snapPollIntervalMs)
                } else {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= MAX_POLL_ERRORS) {
                        _uiState.value = _uiState.value.copy(
                            error = "Lost connection while checking camera download. Tap Refresh to retry."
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
        floor: String? = null,
        elevatorRef: String? = null,
        hidden: Boolean? = null,
        cards: List<String>? = null,
        portalEnabled: Boolean? = null,
        portalEmail: String? = null,
        deviceOnly: Boolean? = null,
        devType: String? = null,
        deviceNumber: String? = null,
        timeZones: List<Int>? = null,
        relayMode: String? = null,
        onSaved: () -> Unit
    ) {
        val currentState = _uiState.value
        if (currentState.editBusy) return
        val is1812 = currentState.isSeries1812
        val caps = currentState.capabilities
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(editBusy = true, error = null)
            val payload = if (is1812) {
                build1812ResidentPatch(
                    existing = existing,
                    directoryCode = directoryCode,
                    name = name,
                    phone = phone,
                    deviceOnly = deviceOnly,
                    devType = devType,
                    deviceNumber = deviceNumber,
                    timeZones = timeZones,
                    relayMode = relayMode,
                    portalEnabled = portalEnabled,
                    portalEmail = portalEmail,
                    entryCodeDigits = caps.entryCodeDigits
                )
            } else {
                buildSeries30ResidentPatch(
                    existing = existing,
                    isVendor = isVendor,
                    directoryCode = directoryCode,
                    name = name,
                    areaCode = areaCode,
                    phone = phone,
                    entryCode = entryCode,
                    securityLevel = securityLevel,
                    hidden = hidden,
                    cards = cards,
                    portalEnabled = portalEnabled,
                    portalEmail = portalEmail,
                    capabilities = caps,
                    floor = floor,
                    elevatorRef = elevatorRef,
                    features = currentState.prefs.features
                )
            }
            val noteChanged = note.trim() != existing?.note.orEmpty().trim()
            if (existing != null && payload.isEmpty()) {
                val targetCode = existing.directoryCode.trim()
                if (!noteChanged || targetCode.isBlank()) {
                    _uiState.value = _uiState.value.copy(editBusy = false)
                    onSaved()
                    return@launch
                }
                val trimmedNote = note.trim()
                runCatchingNonFatal {
                    api.saveResidentNote(gatePhone, targetCode, ResidentNoteRequest(trimmedNote))
                }
                    .onSuccess {
                        val updatedReply = _uiState.value.residentsReply?.let { reply ->
                            reply.copy(
                                rows = reply.rows.map { row ->
                                    if (row.directoryCode.trim() == targetCode) {
                                        row.copy(note = trimmedNote.ifEmpty { null })
                                    } else {
                                        row
                                    }
                                }
                            )
                        }
                        _uiState.value = _uiState.value.copy(
                            editBusy = false,
                            residentsReply = updatedReply,
                            bannerMessage = "Saved local note."
                        )
                        onSaved()
                    }
                    .onFailure { err ->
                        _uiState.value = _uiState.value.copy(
                            editBusy = false,
                            error = ApiClientFactory.parseErrorMessage(err, "Could not save local note")
                        )
                    }
                return@launch
            }
            runCatchingNonFatal {
                if (existing == null) {
                    api.addResident(gatePhone, payload)
                } else {
                    api.updateResident(gatePhone, existing.directoryCode, payload)
                }
                val targetCode = existing?.directoryCode ?: directoryCode.trim()
                val noteFailure = if (targetCode.isNotBlank() && noteChanged) {
                    runCatchingNonFatal {
                        api.saveResidentNote(gatePhone, targetCode, ResidentNoteRequest(note.trim()))
                    }.exceptionOrNull()
                } else {
                    null
                }
                noteFailure
            }
                .onSuccess { noteFailure ->
                    if (noteFailure == null) {
                        _uiState.value = _uiState.value.copy(editBusy = false, bannerMessage = "Saved to working copy.")
                    } else {
                        _uiState.value = _uiState.value.copy(
                            editBusy = false,
                            bannerMessage = "Saved entry, but the local note could not be saved.",
                            error = ApiClientFactory.parseErrorMessage(noteFailure)
                        )
                    }
                    onSaved()
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        editBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err, "Could not save entry")
                    )
                }
        }
    }

    fun bulkResidents(action: String, codes: List<String>, securityLevel: Int? = null, onDone: () -> Unit = {}) {
        if (codes.isEmpty() || _uiState.value.editBusy) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(editBusy = true, error = null)
            runCatchingNonFatal {
                api.bulkResidents(
                    gatePhone,
                    BulkResidentsRequest(
                        action = action,
                        codes = codes,
                        securityLevel = securityLevel
                    )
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
                        error = ApiClientFactory.parseErrorMessage(err)
                    )
                }
        }
    }

    fun deleteResident(directoryCode: String) {
        if (_uiState.value.editBusy) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(editBusy = true, error = null)
            runCatchingNonFatal {
                api.deleteResident(gatePhone, directoryCode)
            }
                .onSuccess {
                    _uiState.value =
                        _uiState.value.copy(
                            editBusy = false,
                            bannerMessage = "Deleted unit $directoryCode in working copy."
                        )
                    loadAll(initial = false)
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        editBusy = false,
                        error = ApiClientFactory.parseErrorMessage(err, "Delete failed")
                    )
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
                adminPhone = _uiState.value.prefs.adminPhone.ifBlank { null }
            )
        )
        if (!res.isSuccessful) error(res.parseApiError("Could not generate PDF"))
        val bytes = withContext(Dispatchers.IO) { res.body()?.bytes() } ?: error("Empty PDF response")
        "ResidentInstructions-${row.directoryCode}.pdf" to bytes
    }

    suspend fun suggestEntryCode(): Result<String> = runCatchingNonFatal {
        val reply = api.suggestEntryCode(gatePhone)
        reply.code.takeIf { it.isNotBlank() } ?: error("Server returned an empty entry code")
    }.recoverCatching { err ->
        throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Could not suggest entry code"), err)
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
        refreshJobJob?.cancel()
        val jobReadSeq = jobSnapshotSeq
        refreshJobJob = viewModelScope.launch {
            val fetchSnaps = _uiState.value.cameras != null
            val (jobResult, snapReply) = coroutineScope {
                val jobDeferred = async { runCatchingNonFatal { api.getJob(gatePhone) } }
                val snapDeferred = if (fetchSnaps) {
                    async { runCatchingNonFatal { api.getSnapshots(gatePhone) }.getOrNull() }
                } else {
                    null
                }
                jobDeferred.await() to snapDeferred?.await()
            }
            jobResult
                .onSuccess { job ->
                    if (jobSnapshotSeq != jobReadSeq) return@onSuccess
                    applyJobSnapshot(job, fromExplicitRefresh = true)
                    if (job.state == "running") {
                        if (active && sseFallbackPollingAllowed && jobPoll?.isActive != true) startJobPolling()
                    } else {
                        maybeReloadForTerminalJob(job)
                    }
                }
                .onFailure {
                    if (_liveState.value.jobAwaitingReplacement) {
                        _liveState.value = _liveState.value.copy(
                            jobActionError = REFRESH_WHILE_AWAITING_ERROR
                        )
                    }
                }
            if (snapReply != null) {
                _uiState.value = _uiState.value.copy(
                    snapshots = snapReply.snapshots,
                    snapRun = snapReply.run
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
                                lastJobRefreshMs = clockMs()
                                applyJobSnapshot(event.job)
                                maybeReloadForTerminalJob(event.job)
                            }

                            is GateStreamEvent.StatusUpdate -> Unit

                            is GateStreamEvent.GateUpdate -> handleGateEvent(event.gate)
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
                        if ((_liveState.value.job?.state == "running" || expectingJobStart) &&
                            jobPoll?.isActive != true
                        ) {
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
            var staleAwaitingPolls = 0
            while (isActive && active) {
                val jobReadSeq = jobSnapshotSeq
                val job = runCatchingNonFatal { api.getJob(gatePhone) }.getOrNull()
                if (job != null) {
                    if (jobSnapshotSeq != jobReadSeq) {
                        delay(pollIntervalMs)
                        continue
                    }
                    consecutiveErrors = 0
                    lastJobRefreshMs = clockMs()
                    applyJobSnapshot(job)
                    if (_liveState.value.jobAwaitingReplacement) {
                        staleAwaitingPolls += 1
                        if (staleAwaitingPolls >= MAX_STALE_AWAITING_POLLS) {
                            _liveState.value = _liveState.value.copy(
                                jobActionError = POLL_WHILE_AWAITING_ERROR
                            )
                            break
                        }
                        delay(pollIntervalMs)
                        continue
                    }
                    staleAwaitingPolls = 0
                    if (job.state != "running") {
                        maybeReloadForTerminalJob(job)
                        break
                    }
                    delay(pollIntervalMs)
                } else {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= MAX_POLL_ERRORS) {
                        if (_liveState.value.jobAwaitingReplacement) {
                            _liveState.value = _liveState.value.copy(
                                jobActionError = POLL_WHILE_AWAITING_ERROR
                            )
                        } else {
                            _uiState.value = _uiState.value.copy(
                                error = "Lost connection while checking gate progress. Tap Refresh to retry."
                            )
                        }
                        break
                    }
                    val backoffMs = (pollIntervalMs * (1L shl (consecutiveErrors - 1)))
                        .coerceAtMost(MAX_POLL_BACKOFF_MS)
                    delay(backoffMs)
                }
            }
        }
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
        val jobLoaded: Boolean = true,
        val failedSections: List<String> = emptyList()
    )

    companion object {
        private const val MAX_POLL_ERRORS = 5
        private const val MAX_STALE_AWAITING_POLLS = 15
        private const val MIN_SSE_HEALTHY_MS = 3_000L
        private const val MAX_POLL_BACKOFF_MS = 30_000L
        internal const val STALE_CONFLICT_MESSAGE =
            "That conflict is no longer current. Review the latest job status before trying again."
        internal const val REFRESH_WHILE_AWAITING_ERROR =
            "Could not refresh job status. Tap Refresh to retry, or close this dialog."
        internal const val POLL_WHILE_AWAITING_ERROR =
            "Lost connection while checking for the new job. Tap Refresh to retry, or close this dialog."
        private val AWAITING_REFRESH_ERRORS = setOf(
            REFRESH_WHILE_AWAITING_ERROR,
            POLL_WHILE_AWAITING_ERROR
        )
        private val SSE_STOP_HTTP_CODES = setOf(404, 405, 401, 403)
        private val TRACE_COOKIE = AtomicInteger(0)

        fun factory(container: AppContainer, gatePhone: String): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = StaffGateViewModel(
                    gatePhone = gatePhone,
                    api = container.api,
                    sessionStorage = container.sessionStorage,
                    sseClient = container.gateSseClient,
                    traceStarter = { name -> FirebaseHelper.startTrace(container.appContext, name) }
                ) as T
            }
    }
}
