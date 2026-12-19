package com.doorking.gate.feature.gates

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.network.AddGateRequest
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateConfigDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.OpenGateRequest
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.network.defaultNetPortFor
import com.doorking.gate.core.network.formatClaimCode
import com.doorking.gate.core.network.normalizeBridgeDeviceId
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.push.PerfTraceHandle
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
)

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
    val gateConfig: GateConfigDto = GateConfigDto(),
) {
    val isSeries1812: Boolean get() = GateSystemFamilies.isSeries1812(systemFamily)

    val isDirect: Boolean get() = GateConnTypes.isDirect(connType)

    val phoneRequired: Boolean get() = !isDirect && dksPhone.isBlank()

    // Switch system family, keeping netPort defaulted and resetting disallowed connection types.
    fun withSystemFamily(nextFamily: String, transports: TransportsInfo? = null): AddGateForm {
        val normalized = GateSystemFamilies.normalize(nextFamily)
        val prevDefaultPort = defaultNetPortFor(systemFamily).toString()
        val nextDefaultPort = defaultNetPortFor(normalized).toString()
        val nextPort = if (netPort.isBlank() || netPort.trim() == prevDefaultPort) nextDefaultPort else netPort
        val allowed = GateSystemFamilies.allowedConnTypesFor(normalized)
        val nextConn = if (connType in allowed) {
            connType
        } else {
            GateConnTypes.selectableOptions(transports, systemFamily = normalized)
                .firstOrNull()
                ?.id
                ?: allowed.firstOrNull()
                ?: GateConnTypes.DEFAULT
        }
        return copy(
            systemFamily = normalized,
            connType = nextConn,
            netPort = nextPort,
        )
    }

    fun validationError(): String? {
        val code = masterCode.trim()
        val allowedConnTypes = GateSystemFamilies.allowedConnTypesFor(systemFamily)
        return when {
            connType !in allowedConnTypes ->
                "${GateConnTypes.labelFor(connType)} is not supported for DoorKing 1812 gates."
            code.length != 4 || !code.all(Char::isDigit) -> "Enter the 4-digit master code."
            phoneRequired && phoneNumber.isBlank() -> "Enter the gate phone number."
            connType == GateConnTypes.NETWORK_TCP && netHost.isBlank() -> "Enter the gate's network host or IP address."
            connType == GateConnTypes.NETWORK_TCP && parsedNetPort() == null -> "Enter a port from 1 to 65535."
            connType == GateConnTypes.RS232 && serialDevice.isBlank() -> "Enter the serial device."
            connType == GateConnTypes.RS232 && serialBaud !in GateConnTypes.SERIAL_BAUDS -> "Choose a baud rate of 9600 or 19200."
            connType == GateConnTypes.SERIAL_BRIDGE && normalizeBridgeDeviceId(bridgeDevice) == null ->
                "Enter the bridge's 16-character device ID."
            connType == GateConnTypes.SERIAL_BRIDGE && formatClaimCode(bridgeClaimCode) == null ->
                "Enter the bridge's claim code (XXXX-XXXX)."
            connType == GateConnTypes.SERIAL_BRIDGE && bridgeName.isNotBlank() && bridgeName.trim().length > MAX_BRIDGE_NAME ->
                "Bridge name must be 64 characters or fewer."
            !isDirect && (dksUser.isBlank() || dksPassword.isEmpty()) -> "Enter the DKS Cloud user and password."
            else -> null
        }
    }

    fun toRequest(): AddGateRequest {
        val base = AddGateRequest(
            phoneNumber = phoneNumber.trim().ifBlank { null },
            masterCode = masterCode.trim(),
            gateConfig = gateConfig,
            connType = connType,
            systemFamily = if (isSeries1812) GateSystemFamilies.SERIES1812 else null,
        )
        return when (connType) {
            GateConnTypes.NETWORK_TCP -> base.copy(netHost = netHost.trim(), netPort = parsedNetPort())
            GateConnTypes.RS232 -> base.copy(serialDevice = serialDevice.trim(), serialBaud = serialBaud)
            GateConnTypes.SERIAL_BRIDGE -> base.copy(
                bridgeDevice = normalizeBridgeDeviceId(bridgeDevice),
                bridgeClaimCode = formatClaimCode(bridgeClaimCode),
                bridgeName = bridgeName.trim().ifBlank { null },
            )
            else -> base.copy(
                dksUser = dksUser.trim(),
                dksPassword = dksPassword,
                dksPhone = dksPhone.trim().ifBlank { null },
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
    private val traceStarter: (String) -> PerfTraceHandle? = { null },
) : ViewModel() {

    private val _uiState = MutableStateFlow(GatePickerUiState())
    val uiState: StateFlow<GatePickerUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null
    private var active: Boolean = true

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
                    error = null,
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
                            error = null,
                        )
                    }
                    .onFailure { err ->
                        outcome = "error"
                        _uiState.value = _uiState.value.copy(
                            loading = false,
                            refreshing = false,
                            error = ApiClientFactory.parseErrorMessage(err),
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
                    error = ApiClientFactory.parseErrorMessage(err),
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
                    error = ApiClientFactory.parseErrorMessage(err),
                )
            }
        }
    }

    fun startAddGate(form: AddGateForm, onStarted: () -> Unit = {}) {
        val invalid = form.validationError()
        if (invalid != null) {
            _uiState.value = _uiState.value.copy(addError = invalid)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(addBusy = true, addError = null)
            try {
                val res = api.addGate(form.toRequest())
                if (!res.isSuccessful) {
                    val raw = res.errorBody()?.string().orEmpty()
                    val msg = try {
                        ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw).error
                    } catch (_: Exception) {
                        null
                    } ?: "Add gate failed (HTTP ${res.code()})"
                    error(msg)
                }
                _uiState.value = _uiState.value.copy(addBusy = false, addError = null)
                onStarted()
                startPollingAddJob()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.value = _uiState.value.copy(
                    addBusy = false,
                    addError = err.message ?: "Could not start gate pull",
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
                            addError = "Lost connection while checking add-gate progress. Pull to refresh.",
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
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                GatePickerViewModel(
                    api = container.api,
                    sessionStorage = container.sessionStorage,
                    traceStarter = { name -> FirebaseHelper.startTrace(container.appContext, name) },
                ) as T
        }
    }
}
