package com.doorking.gate.feature.gates

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.AddGateRequest
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DkCloudDiscoverAddRequest
import com.doorking.gate.core.network.DkCloudDiscoverSystemDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConfigDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.OpenGateRequest
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.network.defaultNetPortFor
import com.doorking.gate.core.network.formatClaimCode
import com.doorking.gate.core.network.normalizeBoardProfile
import com.doorking.gate.core.network.normalizeBridgeDeviceId
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.push.PerfTraceHandle
import com.doorking.gate.core.ui.isAsciiDigit
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class GatePickerUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val gates: List<GateInfoDto> = emptyList(),
    val openingPhone: String? = null,
    val leavingPhone: String? = null,
    val error: String? = null,
    val addBusy: Boolean = false,
    val addError: String? = null,
    val addJob: JobDto? = null,
    val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    val capabilitiesLoaded: Boolean = false,
    val capabilitiesError: String? = null,
    val resolvingFamily: Boolean = false,
    val showAddSheet: Boolean = false,
    val dkCloudEnabled: Boolean = false,
    val dkCloudDiscovery: DkCloudDiscoveryState = DkCloudDiscoveryState()
)

data class DkCloudDiscoveryState(
    val busy: Boolean = false,
    val error: String? = null,
    val searched: Boolean = false,
    val systems: List<DkCloudDiscoverSystemDto> = emptyList(),
    val selectedSystemId: String? = null
)

/** In-memory sensitive Add Gate inputs; never placed in saved-instance Bundles and cleared on dismiss. */
data class AddGateSensitiveDraft(
    val masterCode: String = "",
    val dksPassword: String = "",
    val bridgeClaimCode: String = ""
)

/** Preselects the entry system ID only when discovery returned exactly one matched system. */
internal fun preselectMatchedDkCloudSystem(systems: List<DkCloudDiscoverSystemDto>): String? =
    systems.filter { it.matched }.singleOrNull()?.id

/** Non-reversible SHA-256 fingerprint of discovery inputs so ViewModels never store plaintext passwords. */
internal fun dkCloudDiscoveryFingerprint(
    connType: String,
    dksUser: String,
    dksPassword: String,
    phoneOrDksPhone: String,
    masterCode: String
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val payload = listOf(connType, dksUser.trim(), dksPassword, phoneOrDksPhone.trim(), masterCode.trim())
        .joinToString("\u0000")
    return digest.digest(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/**
 * Add Gate sheet input. DKS Cloud types need the DKS login (the gate phone is optional when a DKS System
 * Phone is set); `network_tcp` needs a host and port, `rs232` a serial device and baud rate, and both make
 * the gate phone optional (the server then assigns a gate key).
 */
data class AddGateForm(
    val systemFamily: String = GateSystemFamilies.SERIES30,
    val connType: String = GateConnTypes.DEFAULT,
    val phoneNumber: String = "",
    val masterCode: String = "",
    val dksUser: String = "",
    val dksPassword: String = "",
    val dksPhone: String = "",
    val netHost: String = "",
    val netPort: String = defaultNetPortFor(systemFamily).toString(),
    val serialDevice: String = "",
    val serialBaud: Int = GateConnTypes.DEFAULT_SERIAL_BAUD,
    /** `serial_bridge` only: the 16-hex-character device ID printed on the bridge (dashes/spaces allowed). */
    val bridgeDevice: String = "",
    /** `serial_bridge` only: the `XXXX-XXXX` claim code shown while the bridge is unlinked. */
    val bridgeClaimCode: String = "",
    /** `serial_bridge` only: optional display name (1..64 characters). */
    val bridgeName: String = "",
    val boardModel: String? = null,
    val boardRevision: String? = null,
    val memPlus: String? = null,
    val dkCloudEnabled: Boolean = false,
    val dkCloudEntrySystemId: String? = null,
    val gateConfig: GateConfigDto = GateConfigDto()
) {
    val isSeries4e: Boolean get() = GateSystemFamilies.isSeries4e(systemFamily)
    val isSeries1812: Boolean get() = GateSystemFamilies.isSeries1812(systemFamily)

    val isDirect: Boolean get() = GateConnTypes.isDirect(connType)

    val phoneRequired: Boolean get() = !isDirect && dksPhone.isBlank()

    fun validationError(capabilities: GateCapabilities? = null): String? {
        val code = masterCode.trim()
        val allowedConnTypes = capabilities?.allowedConnTypes
        val allowedBauds = capabilities?.serialBauds.orEmpty()
        return when {
            allowedConnTypes != null && connType !in allowedConnTypes ->
                "${GateConnTypes.labelFor(
                    connType
                )} is not supported for ${GateSystemFamilies.shortLabelFor(systemFamily)} gates."

            code.length != 4 || !code.all(Char::isAsciiDigit) -> "Enter the 4-digit master code."

            phoneRequired && phoneNumber.isBlank() -> "Enter the gate phone number."

            connType == GateConnTypes.NETWORK_TCP && netHost.isBlank() -> "Enter the gate's network host or IP address."

            connType == GateConnTypes.NETWORK_TCP && parsedNetPort() == null -> "Enter a port from 1 to 65535."

            connType == GateConnTypes.RS232 && serialDevice.isBlank() -> "Enter the serial device."

            connType == GateConnTypes.RS232 && allowedBauds.isEmpty() ->
                "No serial baud rate is available for this gate."

            connType == GateConnTypes.RS232 && serialBaud !in allowedBauds ->
                "Choose a baud rate of ${allowedBauds.joinToString(" or ")}."

            connType == GateConnTypes.SERIAL_BRIDGE && normalizeBridgeDeviceId(bridgeDevice) == null ->
                "Enter the bridge's 16-character device ID."

            connType == GateConnTypes.SERIAL_BRIDGE && formatClaimCode(bridgeClaimCode) == null ->
                "Enter the bridge's claim code (XXXX-XXXX)."

            connType == GateConnTypes.SERIAL_BRIDGE && bridgeName.isNotBlank() &&
                bridgeName.trim().length > MAX_BRIDGE_NAME ->
                "Bridge name must be 64 characters or fewer."

            !isDirect && (dksUser.isBlank() || dksPassword.isEmpty()) -> "Enter the DKS Cloud user and password."

            dkCloudEnabled && capabilities?.supportsDkCloud == true && dkCloudEntrySystemId.isNullOrBlank() ->
                "Choose a DK Cloud entry system."

            else -> null
        }
    }

    fun toRequest(capabilities: GateCapabilities? = null): AddGateRequest {
        val profile = normalizeBoardProfile(
            boardModel = boardModel,
            boardRevision = boardRevision,
            memPlus = if (capabilities?.supportsMemPlus == true) memPlus else null
        )
        val effectiveGateConfig = if (capabilities?.supportsApb == false) {
            gateConfig.copy(antiPassBack = "N")
        } else {
            gateConfig
        }
        val base = AddGateRequest(
            phoneNumber = phoneNumber.trim().ifBlank { null },
            masterCode = masterCode.trim(),
            gateConfig = effectiveGateConfig,
            connType = connType,
            systemFamily = GateSystemFamilies.normalize(systemFamily) ?: GateSystemFamilies.SERIES30,
            boardModel = profile.boardModel,
            boardRevision = profile.boardRevision,
            memPlus = profile.memPlus
        )
        return when (connType) {
            GateConnTypes.NETWORK_TCP -> base.copy(netHost = netHost.trim(), netPort = parsedNetPort())

            GateConnTypes.RS232 -> base.copy(serialDevice = serialDevice.trim(), serialBaud = serialBaud)

            GateConnTypes.SERIAL_BRIDGE -> base.copy(
                bridgeDevice = normalizeBridgeDeviceId(bridgeDevice),
                bridgeClaimCode = formatClaimCode(bridgeClaimCode),
                bridgeName = bridgeName.trim().ifBlank { null }
            )

            else -> base.copy(
                dksUser = dksUser.trim(),
                dksPassword = dksPassword,
                dksPhone = dksPhone.trim().ifBlank { null },
                dkCloudEnabled = if (capabilities?.supportsDkCloud == true && dkCloudEnabled) true else null,
                dkCloudEntrySystemId = if (capabilities?.supportsDkCloud == true && dkCloudEnabled) {
                    dkCloudEntrySystemId?.trim()?.ifBlank { null }
                } else {
                    null
                }
            )
        }
    }

    private fun parsedNetPort(): Int? = netPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    private companion object {
        const val MAX_BRIDGE_NAME = 64
    }
}

class GatePickerViewModel(
    private val api: DoorkingApi,
    private val sessionStorage: SessionStorage,
    private val pollIntervalMs: Long = 1500L,
    private val traceStarter: (String) -> PerfTraceHandle? = { null }
) : ViewModel() {

    private val _uiState = MutableStateFlow(GatePickerUiState())
    val uiState: StateFlow<GatePickerUiState> = _uiState.asStateFlow()

    private val _addSecrets = MutableStateFlow(AddGateSensitiveDraft())
    val addSecrets: StateFlow<AddGateSensitiveDraft> = _addSecrets.asStateFlow()

    private var pollJob: Job? = null
    private var active: Boolean = true
    private var capabilitiesSeq: Long = 0L
    private var capabilitiesJob: Job? = null
    private var dkCloudDiscoverSeq: Long = 0L
    private var dkCloudDiscoverJob: Job? = null
    private var lastDkCloudFingerprint: String? = null
    private var pendingFamily: String? = null
    private var pendingProfile: PendingProfile? = null

    private data class PendingProfile(val boardModel: String?, val boardRevision: String?, val memPlus: String?)

    init {
        loadGates(initial = true)
        checkActiveAddJob()
    }

    fun setActive(isActive: Boolean) {
        val wasActive = active
        active = isActive
        if (!isActive) {
            pollJob?.cancel()
            pollJob = null
        } else if (!wasActive) {
            if (_uiState.value.addJob?.state == "running") {
                startPollingAddJob()
            } else {
                checkActiveAddJob()
            }
        }
    }

    fun loadGates(initial: Boolean = false) {
        viewModelScope.launch {
            val perfTrace = traceStarter("screen_refresh")?.apply {
                putAttribute("screen", "gate_picker")
            }
            var outcome = "error"
            try {
                _uiState.value = _uiState.value.copy(
                    loading = initial,
                    refreshing = !initial,
                    error = null
                )
                val result = try {
                    Result.success(api.listGates().gates)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                result
                    .onSuccess { gates ->
                        outcome = "ok"
                        perfTrace?.putMetric("items", gates.size.toLong())
                        _uiState.value = _uiState.value.copy(
                            loading = false,
                            refreshing = false,
                            gates = gates,
                            error = null
                        )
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
            }
        }
    }

    fun openGate(gate: GateInfoDto, onOpened: (GateInfoDto) -> Unit) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(openingPhone = gate.phoneNumber, error = null)
            val opened = try {
                api.openGate(OpenGateRequest(phoneNumber = gate.phoneNumber))
                sessionStorage.setLastGatePhone(gate.phoneNumber)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.value = _uiState.value.copy(
                    openingPhone = null,
                    error = ApiClientFactory.parseErrorMessage(err)
                )
                false
            }
            if (opened) {
                _uiState.value = _uiState.value.copy(openingPhone = null)
                onOpened(gate)
            }
        }
    }

    fun leaveGate(phoneNumber: String, onLeft: () -> Unit = {}) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(leavingPhone = phoneNumber, error = null)
            try {
                api.leaveGate(phoneNumber)
                if (sessionStorage.state.value.lastGatePhone == phoneNumber) {
                    sessionStorage.setLastGatePhone(null)
                }
                _uiState.value = _uiState.value.copy(leavingPhone = null)
                onLeft()
                loadGates(initial = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.value = _uiState.value.copy(
                    leavingPhone = null,
                    error = ApiClientFactory.parseErrorMessage(err)
                )
            }
        }
    }

    fun setDkCloudEnabled(enabled: Boolean) {
        val current = _uiState.value
        if (current.dkCloudEnabled == enabled) return
        if (!enabled) {
            dkCloudDiscoverSeq += 1L
            dkCloudDiscoverJob?.cancel()
            dkCloudDiscoverJob = null
            lastDkCloudFingerprint = null
            _uiState.value = current.copy(
                dkCloudEnabled = false,
                dkCloudDiscovery = DkCloudDiscoveryState()
            )
        } else {
            _uiState.value = current.copy(dkCloudEnabled = true)
        }
    }

    /** Clears discovery only when the input fingerprint actually changes, preserving state across rotation. */
    fun syncDkCloudInputs(fingerprint: String) {
        val previous = lastDkCloudFingerprint
        lastDkCloudFingerprint = fingerprint
        if (previous != null && previous != fingerprint) {
            clearDkCloudDiscovery()
        }
    }

    fun clearDkCloudDiscovery() {
        dkCloudDiscoverSeq += 1L
        dkCloudDiscoverJob?.cancel()
        dkCloudDiscoverJob = null
        if (_uiState.value.dkCloudDiscovery != DkCloudDiscoveryState()) {
            _uiState.value = _uiState.value.copy(dkCloudDiscovery = DkCloudDiscoveryState())
        }
    }

    fun selectDkCloudSystem(id: String?) {
        _uiState.value = _uiState.value.copy(
            dkCloudDiscovery = _uiState.value.dkCloudDiscovery.copy(selectedSystemId = id)
        )
    }

    fun discoverDkCloudSystems(
        dksUser: String,
        dksPassword: String,
        phoneNumber: String?,
        masterCode: String?,
        fingerprint: String? = null
    ) {
        val user = dksUser.trim()
        if (user.isEmpty() || dksPassword.isEmpty()) {
            _uiState.value = _uiState.value.copy(
                dkCloudDiscovery = DkCloudDiscoveryState(error = "Enter the DKS user and password first.")
            )
            return
        }
        if (fingerprint != null) {
            lastDkCloudFingerprint = fingerprint
        }
        val seq = ++dkCloudDiscoverSeq
        dkCloudDiscoverJob?.cancel()
        _uiState.value = _uiState.value.copy(
            dkCloudDiscovery = DkCloudDiscoveryState(busy = true)
        )
        dkCloudDiscoverJob = viewModelScope.launch {
            runCatchingNonFatal {
                api.discoverAddGateDkCloudSystems(
                    DkCloudDiscoverAddRequest(
                        dksUser = user,
                        dksPassword = dksPassword,
                        phoneNumber = phoneNumber?.trim()?.ifBlank { null },
                        masterCode = masterCode?.trim()?.ifBlank { null }
                    )
                )
            }
                .onSuccess { reply ->
                    if (seq != dkCloudDiscoverSeq) return@launch
                    _uiState.value = _uiState.value.copy(
                        dkCloudDiscovery = DkCloudDiscoveryState(
                            searched = true,
                            systems = reply.systems,
                            selectedSystemId = preselectMatchedDkCloudSystem(reply.systems)
                        )
                    )
                }
                .onFailure { err ->
                    if (seq != dkCloudDiscoverSeq) return@launch
                    _uiState.value = _uiState.value.copy(
                        dkCloudDiscovery = DkCloudDiscoveryState(
                            error = ApiClientFactory.parseErrorMessage(err, "Could not find DK Cloud systems.")
                        )
                    )
                }
        }
    }

    fun updateAddMasterCode(value: String) {
        _addSecrets.value = _addSecrets.value.copy(masterCode = value)
    }

    fun updateAddDksPassword(value: String) {
        _addSecrets.value = _addSecrets.value.copy(dksPassword = value)
    }

    fun updateAddBridgeClaimCode(value: String) {
        _addSecrets.value = _addSecrets.value.copy(bridgeClaimCode = value)
    }

    fun openAddSheet() {
        _uiState.value = _uiState.value.copy(showAddSheet = true)
    }

    fun closeAddSheet() {
        resetCapabilities()
        _uiState.value = _uiState.value.copy(showAddSheet = false)
    }

    fun resetCapabilities() {
        capabilitiesSeq += 1
        capabilitiesJob?.cancel()
        capabilitiesJob = null
        pendingFamily = null
        pendingProfile = null
        clearDkCloudDiscovery()
        _addSecrets.value = AddGateSensitiveDraft()
        _uiState.value = _uiState.value.copy(
            capabilities = GateCapabilities.EMPTY_RESTRICTED,
            capabilitiesLoaded = false,
            capabilitiesError = null,
            resolvingFamily = false,
            dkCloudEnabled = false
        )
    }

    fun fetchCapabilities(
        systemFamily: String,
        connType: String?,
        boardModel: String? = null,
        boardRevision: String? = null,
        memPlus: String? = null
    ) {
        val normalizedFamily = GateSystemFamilies.normalize(systemFamily)
        val profile = normalizeBoardProfile(boardModel, boardRevision, memPlus)
        // Do not let a profile lookup cancel an unresolved family lookup or send the prior family's connType.
        if (pendingFamily != null) {
            if (normalizedFamily == pendingFamily) {
                pendingProfile = PendingProfile(
                    boardModel = profile.boardModel,
                    boardRevision = profile.boardRevision,
                    memPlus = profile.memPlus
                )
            }
            return
        }
        val seq = ++capabilitiesSeq
        capabilitiesJob?.cancel()
        capabilitiesJob = viewModelScope.launch {
            try {
                val reply = api.getGateCapabilities(
                    systemFamily = normalizedFamily,
                    connType = connType?.ifBlank { null },
                    boardModel = profile.boardModel,
                    boardRevision = profile.boardRevision,
                    memPlus = profile.memPlus
                )
                if (seq != capabilitiesSeq) return@launch
                _uiState.value = _uiState.value.copy(
                    capabilities = reply.capabilities,
                    capabilitiesLoaded = true,
                    capabilitiesError = null,
                    resolvingFamily = false
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (seq != capabilitiesSeq) return@launch
                _uiState.value = _uiState.value.copy(
                    capabilitiesError = ApiClientFactory.parseErrorMessage(err),
                    resolvingFamily = false
                )
            }
        }
    }

    fun fetchCapabilitiesForFamilyChange(
        nextFamily: String,
        currentConnType: String,
        transports: TransportsInfo?,
        onConnTypeResolved: (String) -> Unit
    ) {
        val seq = ++capabilitiesSeq
        capabilitiesJob?.cancel()
        val normalizedFamily = GateSystemFamilies.normalize(nextFamily)
        pendingFamily = normalizedFamily
        pendingProfile = null
        _uiState.value = _uiState.value.copy(
            capabilitiesError = null,
            resolvingFamily = true
        )
        capabilitiesJob = viewModelScope.launch {
            try {
                val familyReply = api.getGateCapabilities(
                    systemFamily = normalizedFamily,
                    connType = currentConnType.ifBlank { null },
                    boardModel = null,
                    boardRevision = null,
                    memPlus = null,
                    fallbackConnType = true
                )
                if (seq != capabilitiesSeq) return@launch
                val allowed = familyReply.capabilities.allowedConnTypes
                val nextConn = familyReply.connType?.takeIf { it.isNotBlank() }
                    ?: if (allowed.isEmpty() || currentConnType in allowed) {
                        currentConnType
                    } else {
                        GateConnTypes.selectableOptions(transports, allowedConnTypes = allowed)
                            .firstOrNull()
                            ?.id
                            ?: allowed.first()
                    }
                val queuedProfile = pendingProfile
                val needsFollowUp =
                    queuedProfile != null || (familyReply.connType == null && nextConn != currentConnType)
                pendingFamily = null
                pendingProfile = null
                _uiState.value = _uiState.value.copy(
                    capabilities = familyReply.capabilities,
                    capabilitiesLoaded = true,
                    capabilitiesError = null,
                    resolvingFamily = queuedProfile != null
                )
                onConnTypeResolved(nextConn)
                if (!needsFollowUp) return@launch
                val connReply = api.getGateCapabilities(
                    systemFamily = normalizedFamily,
                    connType = nextConn,
                    boardModel = queuedProfile?.boardModel,
                    boardRevision = queuedProfile?.boardRevision,
                    memPlus = queuedProfile?.memPlus
                )
                if (seq != capabilitiesSeq) return@launch
                _uiState.value = _uiState.value.copy(
                    capabilities = connReply.capabilities,
                    capabilitiesLoaded = true,
                    capabilitiesError = null,
                    resolvingFamily = false
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (seq != capabilitiesSeq) return@launch
                val failedBeforeResolve = pendingFamily == normalizedFamily
                if (failedBeforeResolve) {
                    pendingFamily = null
                    pendingProfile = null
                }
                _uiState.value = _uiState.value.copy(
                    capabilities = if (failedBeforeResolve) {
                        GateCapabilities.EMPTY_RESTRICTED
                    } else {
                        _uiState.value.capabilities
                    },
                    capabilitiesLoaded = if (failedBeforeResolve) false else _uiState.value.capabilitiesLoaded,
                    capabilitiesError = ApiClientFactory.parseErrorMessage(err),
                    resolvingFamily = false
                )
            }
        }
    }

    fun startAddGate(form: AddGateForm, onStarted: () -> Unit = {}) {
        if (_uiState.value.resolvingFamily) {
            _uiState.value = _uiState.value.copy(
                addError = "Wait for the selected system family to finish loading."
            )
            return
        }
        val caps = _uiState.value.capabilities.takeIf { _uiState.value.capabilitiesLoaded }
        val invalid = form.validationError(caps)
        if (invalid != null) {
            _uiState.value = _uiState.value.copy(addError = invalid)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(addBusy = true, addError = null)
            try {
                api.addGate(form.toRequest(caps))
                _uiState.value = _uiState.value.copy(addBusy = false, addError = null)
                onStarted()
                startPollingAddJob()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.value = _uiState.value.copy(
                    addBusy = false,
                    addError = ApiClientFactory.parseErrorMessage(err, "Could not start gate pull")
                )
            }
        }
    }

    fun dismissAddJob() {
        pollJob?.cancel()
        pollJob = null
        _uiState.value = _uiState.value.copy(addJob = null, addError = null)
    }

    private fun checkActiveAddJob() {
        viewModelScope.launch {
            val job = try {
                api.getGateAddJob().job
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (job != null && job.state == "running") {
                _uiState.value = _uiState.value.copy(addJob = job)
                startPollingAddJob()
            }
        }
    }

    private fun startPollingAddJob() {
        if (!active) return
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            var consecutiveErrors = 0
            while (isActive && active) {
                val reply = try {
                    Result.success(api.getGateAddJob())
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                if (reply.isSuccess) {
                    consecutiveErrors = 0
                    val job = reply.getOrNull()?.job
                    if (job != null) {
                        _uiState.value = _uiState.value.copy(addJob = job)
                        if (job.state != "running") {
                            if (job.state == "done") loadGates(initial = false)
                            break
                        }
                    }
                    delay(pollIntervalMs)
                } else {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= MAX_POLL_ERRORS) {
                        _uiState.value = _uiState.value.copy(
                            addError = "Lost connection while checking add-gate progress. Pull to refresh."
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

    companion object {
        private const val MAX_POLL_ERRORS = 5
        private const val MAX_POLL_BACKOFF_MS = 30_000L

        fun factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = GatePickerViewModel(
                api = container.api,
                sessionStorage = container.sessionStorage,
                traceStarter = { name -> FirebaseHelper.startTrace(container.appContext, name) }
            ) as T
        }
    }
}
