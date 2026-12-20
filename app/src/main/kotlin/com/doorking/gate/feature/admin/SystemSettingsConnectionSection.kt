package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GateLoginUpdateRequest
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.defaultNetPortFor
import com.doorking.gate.core.network.boardFirmwareNotices
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.ui.components.ConnTypeDropdown
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.feature.gates.DksSystemPhoneField
import com.doorking.gate.feature.gates.NetworkTargetFields
import com.doorking.gate.feature.gates.SerialTargetFields
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Gate Connection editor input. Only the fields of the chosen connection type are sent; a blank master
 * code or DKS password keeps the saved value, and a blank DKS System Phone clears it.
 */
internal data class GateConnectionForm(
    val connType: String = GateConnTypes.DEFAULT,
    val masterCode: String = "",
    val dksUser: String = "",
    val dksPassword: String = "",
    val dksPasswordSaved: Boolean = false,
    val dksPhone: String = "",
    val netHost: String = "",
    val netPort: String = GateConnTypes.DEFAULT_NET_PORT.toString(),
    val serialDevice: String = "",
    val serialBaud: Int = GateConnTypes.DEFAULT_SERIAL_BAUD,
    val serialBaudSaved: Int? = null,
    /** `serial_bridge` only: the bridge the gate routes through (device id). */
    val bridgeDevice: String = "",
    val bridgeDeviceSaved: String = "",
) {
    val isDirect: Boolean get() = GateConnTypes.isDirect(connType)
    val isClient: Boolean get() = GateConnTypes.isClient(connType)

    fun validationError(): String? {
        val code = masterCode.trim()
        return when {
            isClient && code.isNotEmpty() -> "Change the master code from a desktop browser connected via Web Serial."
            isClient && serialBaud !in GateConnTypes.SERIAL_BAUDS -> "Choose a baud rate of 9600 or 19200."
            code.isNotEmpty() && (code.length != 4 || !code.all(Char::isDigit)) -> "The master code must be 4 digits."
            connType == GateConnTypes.NETWORK_TCP && netHost.isBlank() -> "Enter the gate's network host or IP address."
            connType == GateConnTypes.NETWORK_TCP && parsedNetPort() == null -> "Enter a port from 1 to 65535."
            connType == GateConnTypes.RS232 && serialDevice.isBlank() -> "Enter the serial device."
            connType == GateConnTypes.RS232 && serialBaud !in GateConnTypes.SERIAL_BAUDS -> "Choose a baud rate of 9600 or 19200."
            connType == GateConnTypes.SERIAL_BRIDGE && bridgeDevice.isBlank() -> "Choose a bridge. Claim one in the Bridges section first."
            !isDirect && !isClient && dksUser.isBlank() -> "Enter the DKS Cloud user."
            !isDirect && !isClient && dksPassword.isEmpty() && !dksPasswordSaved -> "Enter the DKS Cloud password."
            else -> null
        }
    }

    fun toRequest(previousConnType: String?): GateLoginUpdateRequest {
        val base = GateLoginUpdateRequest(
            masterCode = masterCode.trim().ifEmpty { null },
            connType = connType.takeIf { it != previousConnType },
        )
        return when (connType) {
            GateConnTypes.NETWORK_TCP -> base.copy(netHost = netHost.trim(), netPort = parsedNetPort())
            GateConnTypes.RS232 -> base.copy(serialDevice = serialDevice.trim(), serialBaud = serialBaud)
            GateConnTypes.LOCAL_SERIAL -> base.copy(serialBaud = serialBaud)
            GateConnTypes.SERIAL_BRIDGE -> base.copy(
                bridgeDevice = bridgeDevice.takeIf { it.isNotBlank() && (it != bridgeDeviceSaved || connType != previousConnType) },
            )
            else -> base.copy(
                dksUser = dksUser.trim(),
                dksPassword = dksPassword.ifEmpty { null },
                dksPhone = dksPhone.trim(),
            )
        }
    }

    private fun parsedNetPort(): Int? = netPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    companion object {
        fun from(login: GateLoginDto?): GateConnectionForm = GateConnectionForm(
            connType = login?.connType ?: GateConnTypes.DEFAULT,
            dksUser = login?.dksUser.orEmpty(),
            dksPasswordSaved = login?.dksPasswordSet == true,
            dksPhone = login?.dksPhone.orEmpty(),
            netHost = login?.netHost.orEmpty(),
            netPort = (login?.netPort ?: defaultNetPortFor(login?.systemFamily)).toString(),
            serialDevice = login?.serialDevice.orEmpty(),
            serialBaud = login?.serialBaud ?: GateConnTypes.DEFAULT_SERIAL_BAUD,
            serialBaudSaved = login?.serialBaud,
            bridgeDevice = login?.bridge?.id.orEmpty(),
            bridgeDeviceSaved = login?.bridge?.id.orEmpty(),
        )
    }
}

/** Dropdown of this gate's non-revoked bridges (`GET .../bridges`) used by the Serial Bridge connection type. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BridgeSelector(
    gatePhone: String,
    api: DoorkingApi,
    selectedId: String,
    onSelect: (String) -> Unit,
    enabled: Boolean,
) {
    var bridges by remember(gatePhone) { mutableStateOf<List<BridgeDeviceInfo>?>(null) }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(gatePhone) {
        bridges = runCatchingNonFatal { api.listBridges(gatePhone).bridges.filter { it.state != "revoked" } }.getOrNull()
    }
    val options = bridges.orEmpty()
    val selected = options.firstOrNull { it.id == selectedId }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it && enabled && options.isNotEmpty() }) {
        OutlinedTextField(
            value = selected?.let { it.name.ifBlank { it.displayId.ifBlank { it.id } } }
                ?: if (bridges == null) "Loading bridges…" else if (options.isEmpty()) "No bridges yet" else "Select a bridge",
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text("Bridge") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { b ->
                DropdownMenuItem(
                    text = { Text("${b.name.ifBlank { b.displayId.ifBlank { b.id } }}${if (b.online) "" else " (offline)"}") },
                    onClick = { onSelect(b.id); expanded = false },
                )
            }
        }
    }
}

@Composable
internal fun GateLoginSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    login: GateLoginDto?,
    transports: TransportsInfo?,
    syncVersion: Int,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onSaved: suspend () -> GateLoginDto?,
    onCheckStarted: () -> Unit,
    onConnTypeChanged: (connType: String, capabilities: GateCapabilities) -> Unit,
) {
    var form by remember(gatePhone, login, syncVersion) { mutableStateOf(GateConnectionForm.from(login)) }
    var busy by remember(gatePhone) { mutableStateOf(false) }
    var checking by remember(gatePhone) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val effectiveFamily = login?.systemFamily ?: GateSystemFamilies.SERIES30
    val is1812 = GateSystemFamilies.isSeries1812(effectiveFamily)
    val boardSummary = formatBoardSummary(login?.boardInfo)
    val fwNotices = remember(login?.boardInfo) { boardFirmwareNotices(login?.boardInfo) }
    val connOptions = remember(transports, login?.connType, effectiveFamily) {
        GateConnTypes.selectableOptions(transports, current = login?.connType, systemFamily = effectiveFamily)
    }
    val savedLabel = if (form.isDirect || form.isClient) "Gate connection updated." else "Gate login updated."

    if (login != null) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = if (is1812) "System family: DoorKing 1812" else "System family: Series-30",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (boardSummary != null) {
                    Text(
                        text = boardSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                fwNotices.forEach { notice ->
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }

    // UD-B10: a connection type this app does not know is shown read-only so it is never overwritten.
    if (login != null && !GateConnTypes.isKnown(login.connType)) {
        Text(
            text = "Connection type: ${login.connType}",
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = GateConnTypes.UNKNOWN_TYPE_MANAGE_MESSAGE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    ConnTypeDropdown(
        value = form.connType,
        onSelect = { form = form.copy(connType = it) },
        enabled = !busy && login != null,
        options = connOptions,
        modifier = Modifier.fillMaxWidth(),
    )
    when (form.connType) {
        GateConnTypes.NETWORK_TCP -> NetworkTargetFields(
            host = form.netHost,
            onHostChange = { form = form.copy(netHost = it) },
            port = form.netPort,
            onPortChange = { form = form.copy(netPort = it) },
            allowedPorts = transports?.allowedPorts.orEmpty(),
            enabled = !busy,
        )
        GateConnTypes.RS232 -> SerialTargetFields(
            device = form.serialDevice,
            onDeviceChange = { form = form.copy(serialDevice = it) },
            baud = form.serialBaud,
            onBaudChange = { form = form.copy(serialBaud = it) },
            enabled = !busy,
        )
        GateConnTypes.SERIAL_BRIDGE -> {
            Text(
                text = "This gate talks to the board through its serial bridge. Choose which bridge it uses; claim or manage bridges in the Bridges section.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BridgeSelector(
                gatePhone = gatePhone,
                api = api,
                selectedId = form.bridgeDevice,
                onSelect = { form = form.copy(bridgeDevice = it) },
                enabled = !busy,
            )
        }
        GateConnTypes.LOCAL_SERIAL -> {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${GateConnTypes.LOCAL_SERIAL_SYNC_BANNER}. Connect from a desktop Chromium browser to pull, send, or change the master code.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            if (form.serialBaudSaved != null) {
                OutlinedTextField(
                    value = "${form.serialBaudSaved} bps",
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    singleLine = true,
                    label = { Text("Saved baud rate") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        else -> {
            OutlinedTextField(
                value = form.dksUser,
                onValueChange = { form = form.copy(dksUser = it) },
                label = { Text("DKS user") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            PasswordOutlinedField(
                value = form.dksPassword,
                onValueChange = { form = form.copy(dksPassword = it) },
                label = if (form.dksPasswordSaved) "DKS password (blank keeps saved)" else "DKS password",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            DksSystemPhoneField(
                value = form.dksPhone,
                onValueChange = { form = form.copy(dksPhone = it) },
                enabled = !busy,
            )
        }
    }
    if (!form.isClient) {
        PasswordOutlinedField(
            value = form.masterCode,
            onValueChange = { form = form.copy(masterCode = it) },
            label = "Master code (4 digits, blank keeps saved)",
            digitsOnly = true,
            maxLength = 4,
            showVisibilityToggle = false,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (checking) {
        Text(
            text = "Checking the new settings with a residents pull. They are saved when the pull succeeds.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!form.isClient) {
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && login != null && form.validationError() == null,
            onClick = {
                onError(null)
                val previousConnType = login?.connType
                val request = form.toRequest(previousConnType)
                busy = true
                scope.launch {
                    try {
                        val res = api.updateGateLogin(gatePhone, request)
                        if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save failed"))
                        val startedCheck = res.code() == 202 ||
                            res.body()?.get("checking")?.jsonPrimitive?.booleanOrNull == true
                        form = form.copy(dksPassword = "", masterCode = "")
                        var checkPassed = !startedCheck
                        if (startedCheck) {
                            checking = true
                            onMessage("Checking the new gate settings with a residents pull…")
                            onCheckStarted()
                            val job = awaitGateLoginCheck(api, gatePhone)
                            checking = false
                            checkPassed = job?.state == "done"
                            when {
                                checkPassed -> onMessage(savedLabel)
                                job?.state == "failed" -> onError(job.error?.let { "Not saved: $it" } ?: "Not saved: the check pull failed.")
                                else -> onError("Lost track of the check pull. Refresh to see whether it was saved.")
                            }
                        } else {
                            onMessage(savedLabel)
                        }
                        if (checkPassed) {
                            val reloaded = onSaved()
                            if (reloaded != null && reloaded.connType != previousConnType) {
                                onConnTypeChanged(reloaded.connType, reloaded.capabilities)
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        onError(t.message ?: "Save failed")
                    } finally {
                        checking = false
                        busy = false
                    }
                }
            },
        ) { Text(if (busy) "Saving…" else "Save gate connection") }
    }
}

private suspend fun awaitGateLoginCheck(api: DoorkingApi, gatePhone: String): JobDto? {
    var errors = 0
    repeat(GATE_LOGIN_CHECK_MAX_POLLS) {
        val job = safeSystemCall { api.getJob(gatePhone) }
        if (job == null) {
            if (++errors >= 5) return null
        } else {
            errors = 0
            if (job.state != "running") return job
        }
        delay(2_000L)
    }
    return null
}

private const val GATE_LOGIN_CHECK_MAX_POLLS = 300
