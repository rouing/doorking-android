package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BoardModelOptionDto
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GateLoginUpdateRequest
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.ProfileCheckDto
import com.doorking.gate.core.network.RelayHoldDto
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.network.defaultNetPortFor
import com.doorking.gate.core.network.errorBodyText
import com.doorking.gate.core.network.normalizeBoardProfile
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.ui.components.BoardProfileFields
import com.doorking.gate.core.ui.components.ConnTypeDropdown
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.formatLocalDateTime
import com.doorking.gate.core.ui.isAsciiDigit
import com.doorking.gate.feature.gates.CompactDropdown
import com.doorking.gate.feature.gates.DksSystemPhoneField
import com.doorking.gate.feature.gates.NetworkTargetFields
import com.doorking.gate.feature.gates.SerialTargetFields
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException

/** Non-blocking advisory notice for a `profileCheck` mismatch without decoding `chip`. */
internal fun formatProfileMismatchNotice(systemFamily: String, profileCheck: ProfileCheckDto?): String? {
    if (profileCheck?.state != "mismatch") return null
    return when (GateSystemFamilies.normalize(systemFamily)) {
        GateSystemFamilies.SERIES4E ->
            "The last pull reports a different MemPLUS setting than the profile saved here. This notice is advisory only and does not block pulls or sends."

        GateSystemFamilies.SERIES30 ->
            "The last pull reports a different board model than the profile saved here. This notice is advisory only and does not block pulls or sends."

        else ->
            "The last pull reports a different board profile than the one saved here. This notice is advisory only and does not block pulls or sends."
    }
}

/**
 * Gate Connection editor input. Only the fields of the chosen connection type and changed profile
 * inputs are sent; a blank master code or DKS password keeps the saved value, a blank DKS System
 * Phone clears it, and profile fields use `null` for unchanged and `""` for cleared.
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
    /** `serial_bridge` only: the bridge the gate routes through (device id). */
    val bridgeDevice: String = "",
    val bridgeDeviceSaved: String = "",
    val boardModel: String? = null,
    val boardRevision: String? = null,
    val memPlus: String? = null,
    val storedBoardModel: String? = null,
    val storedBoardRevision: String? = null,
    val storedMemPlus: String? = null
) {
    val isDirect: Boolean get() = GateConnTypes.isDirect(connType)
    val isClient: Boolean get() = GateConnTypes.isClient(connType)

    fun validationError(capabilities: GateCapabilities? = null): String? {
        val code = masterCode.trim()
        val allowedBauds = capabilities?.serialBauds.orEmpty()
        val baudError = if (allowedBauds.isEmpty()) {
            "No serial baud rate is available for this gate."
        } else {
            "Choose a baud rate of ${allowedBauds.joinToString(" or ")}."
        }
        return when {
            isClient && code.isNotEmpty() -> "Change the master code from a desktop browser connected via Web Serial."

            isClient && serialBaud !in allowedBauds -> baudError

            code.isNotEmpty() && (code.length != 4 || !code.all(Char::isAsciiDigit)) ->
                "The master code must be 4 digits."

            connType == GateConnTypes.NETWORK_TCP && netHost.isBlank() -> "Enter the gate's network host or IP address."

            connType == GateConnTypes.NETWORK_TCP && parsedNetPort() == null -> "Enter a port from 1 to 65535."

            connType == GateConnTypes.RS232 && serialDevice.isBlank() -> "Enter the serial device."

            connType == GateConnTypes.RS232 && serialBaud !in allowedBauds -> baudError

            connType == GateConnTypes.SERIAL_BRIDGE && bridgeDevice.isBlank() ->
                "Choose a bridge. Claim one in the Bridges section first."

            !isDirect && !isClient && dksUser.isBlank() -> "Enter the DKS Cloud user."

            !isDirect && !isClient && dksPassword.isEmpty() && !dksPasswordSaved -> "Enter the DKS Cloud password."

            else -> null
        }
    }

    fun toRequest(previousConnType: String?, supportsMemPlus: Boolean = false): GateLoginUpdateRequest {
        val stored = normalizeBoardProfile(storedBoardModel, storedBoardRevision, storedMemPlus)
        val next = normalizeBoardProfile(boardModel, boardRevision, memPlus)

        val diffModel: String? = if (next.boardModel != stored.boardModel) next.boardModel ?: "" else null
        val diffRevision: String? = if (next.boardRevision != stored.boardRevision) next.boardRevision ?: "" else null
        val diffMemPlus: String? = if (supportsMemPlus && next.memPlus != stored.memPlus) next.memPlus ?: "" else null

        val base = GateLoginUpdateRequest(
            masterCode = masterCode.trim().ifEmpty { null },
            connType = connType.takeIf { it != previousConnType },
            boardModel = diffModel,
            boardRevision = diffRevision,
            memPlus = diffMemPlus
        )
        return when (connType) {
            GateConnTypes.NETWORK_TCP -> base.copy(netHost = netHost.trim(), netPort = parsedNetPort())

            GateConnTypes.RS232 -> base.copy(serialDevice = serialDevice.trim(), serialBaud = serialBaud)

            GateConnTypes.LOCAL_SERIAL -> base.copy(serialBaud = serialBaud)

            GateConnTypes.SERIAL_BRIDGE -> base.copy(
                bridgeDevice = bridgeDevice.takeIf {
                    it.isNotBlank() &&
                        (it != bridgeDeviceSaved || connType != previousConnType)
                }
            )

            else -> base.copy(
                dksUser = dksUser.trim(),
                dksPassword = dksPassword.ifEmpty { null },
                dksPhone = dksPhone.trim()
            )
        }
    }

    /** Updates only the stored board profile baseline without resetting unsaved connection edits. */
    fun withStoredBoardProfile(boardModel: String?, boardRevision: String?, memPlus: String?): GateConnectionForm {
        val normalized = normalizeBoardProfile(boardModel, boardRevision, memPlus)
        return copy(
            storedBoardModel = normalized.boardModel,
            storedBoardRevision = normalized.boardRevision,
            storedMemPlus = normalized.memPlus
        )
    }

    private fun parsedNetPort(): Int? = netPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    companion object {
        fun from(login: GateLoginDto?): GateConnectionForm {
            val allowedBauds = login?.capabilities?.serialBauds.orEmpty()
            val rawBaud = login?.serialBaud ?: 0
            val effectiveBaud = if (rawBaud in allowedBauds) rawBaud else allowedBauds.maxOrNull() ?: 0
            val normalized = normalizeBoardProfile(
                boardModel = login?.boardModel,
                boardRevision = login?.boardRevision,
                memPlus = if (login?.capabilities?.supportsMemPlus == true) login.memPlus else null
            )
            return GateConnectionForm(
                connType = login?.connType ?: GateConnTypes.DEFAULT,
                dksUser = login?.dksUser.orEmpty(),
                dksPasswordSaved = login?.dksPasswordSet == true,
                dksPhone = login?.dksPhone.orEmpty(),
                netHost = login?.netHost.orEmpty(),
                netPort = (login?.netPort ?: defaultNetPortFor(login?.systemFamily)).toString(),
                serialDevice = login?.serialDevice.orEmpty(),
                serialBaud = effectiveBaud,
                bridgeDevice = login?.bridge?.id.orEmpty(),
                bridgeDeviceSaved = login?.bridge?.id.orEmpty(),
                boardModel = normalized.boardModel,
                boardRevision = normalized.boardRevision,
                memPlus = normalized.memPlus,
                storedBoardModel = normalized.boardModel,
                storedBoardRevision = normalized.boardRevision,
                storedMemPlus = normalized.memPlus
            )
        }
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
    enabled: Boolean
) {
    var bridges by remember(gatePhone) { mutableStateOf<List<BridgeDeviceInfo>?>(null) }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(gatePhone) {
        bridges =
            runCatchingNonFatal { api.listBridges(gatePhone).bridges.filter { it.state != "revoked" } }.getOrNull()
    }
    val options = bridges.orEmpty()
    val selected = options.firstOrNull { it.id == selectedId }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = {
        expanded = it && enabled && options.isNotEmpty()
    }) {
        TextField(
            value = selected?.let { it.name.ifBlank { it.displayId.ifBlank { it.id } } }
                ?: if (bridges ==
                    null
                ) {
                    "Loading bridges…"
                } else if (options.isEmpty()) {
                    "No bridges yet"
                } else {
                    "Select a bridge"
                },
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text("Bridge") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { b ->
                DropdownMenuItem(
                    text = {
                        Text("${b.name.ifBlank { b.displayId.ifBlank { b.id } }}${if (b.online) "" else " (offline)"}")
                    },
                    onClick = {
                        onSelect(b.id)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
internal fun GateLoginSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    mutationScope: CoroutineScope,
    login: GateLoginDto?,
    transports: TransportsInfo?,
    boardModels: List<BoardModelOptionDto> = emptyList(),
    boardRevisions: List<String> = emptyList(),
    relayLabels: Map<String, String> = emptyMap(),
    syncVersion: Int,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onSaved: suspend () -> GateLoginDto?,
    onRefreshAfterConflict: suspend () -> GateLoginDto?,
    onCheckStarted: () -> Unit,
    onConnTypeChanged: (connType: String, capabilities: GateCapabilities, boardRevision: String?) -> Unit,
    onRelayHoldsChanged: (List<RelayHoldDto>) -> Unit
) {
    var form by remember(gatePhone, syncVersion) { mutableStateOf(GateConnectionForm.from(login)) }
    val relayHolds = login?.relayHolds.orEmpty()
    var confirmRemoveHold by remember(gatePhone) { mutableStateOf<RelayHoldDto?>(null) }
    var removingHoldRelay by remember(gatePhone) { mutableStateOf<Int?>(null) }
    var busy by remember(gatePhone) { mutableStateOf(false) }
    var checking by remember(gatePhone) { mutableStateOf(false) }
    val effectiveFamily = login?.systemFamily ?: GateSystemFamilies.SERIES30
    val loginCaps = login?.capabilities ?: GateCapabilities.EMPTY_RESTRICTED
    val allowedBauds = remember(loginCaps.serialBauds) { loginCaps.serialBauds }
    val availableModels = remember(boardModels, effectiveFamily) {
        boardModels
            .filter { GateSystemFamilies.normalize(it.systemFamily) == GateSystemFamilies.normalize(effectiveFamily) }
            .map { it.model }
    }
    val boardSummary = formatBoardSummary(login?.boardInfo)
    val fwNotices = remember(login?.boardInfo) { login?.boardInfo?.notices.orEmpty().map { it.message } }
    val mismatchNotice = remember(effectiveFamily, login?.profileCheck) {
        formatProfileMismatchNotice(effectiveFamily, login?.profileCheck)
    }
    val connOptions = remember(transports, login?.connType, loginCaps.allowedConnTypes) {
        GateConnTypes.selectableOptions(
            transports = transports,
            current = login?.connType,
            allowedConnTypes = loginCaps.allowedConnTypes
        )
    }
    val storedIsClient = GateConnTypes.isClient(login?.connType)
    val canSaveConnection = !form.isClient || storedIsClient
    val savedLabel = if (form.isDirect || form.isClient) "Gate connection updated." else "Gate login updated."

    confirmRemoveHold?.let { target ->
        val label = relayDisplayName(relayLabels, target.relay)
        AlertDialog(
            onDismissRequest = { if (removingHoldRelay == null) confirmRemoveHold = null },
            title = { Text("Remove hold record for $label?") },
            text = { Text(GateConnTypes.removeHoldRecordConfirmMessage(label)) },
            confirmButton = {
                Button(
                    enabled = removingHoldRelay == null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmRemoveHold = null
                        removingHoldRelay = target.relay
                        onError(null)
                        mutationScope.launch {
                            try {
                                val reply = api.removeRelayHoldRecord(gatePhone, target.relay)
                                onRelayHoldsChanged(reply.relayHolds)
                                onMessage("Removed hold record for $label.")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (http: HttpException) {
                                onError(
                                    ApiClientFactory.parseApiError(
                                        http.errorBodyText(),
                                        http.code(),
                                        "Failed to remove hold record"
                                    )
                                )
                                if (http.code() == 404 || http.code() == 409) {
                                    onRefreshAfterConflict()
                                }
                            } catch (t: Throwable) {
                                onError(ApiClientFactory.parseErrorMessage(t))
                            } finally {
                                removingHoldRelay = null
                            }
                        }
                    }
                ) { Text("Remove record") }
            },
            dismissButton = {
                TextButton(
                    enabled = removingHoldRelay == null,
                    onClick = { confirmRemoveHold = null }
                ) { Text("Cancel") }
            }
        )
    }

    if (login != null) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "System family: ${GateSystemFamilies.labelFor(login.systemFamily)}",
                    style = MaterialTheme.typography.titleSmall
                )
                if (boardSummary != null) {
                    Text(
                        text = boardSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                fwNotices.forEach { notice ->
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
        }
    }

    if (mismatchNotice != null) {
        Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = mismatchNotice,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }

    // UD-B10: a connection type this app does not know is shown read-only so it is never overwritten.
    if (login != null && !GateConnTypes.isKnown(login.connType)) {
        Text(
            text = "Connection type: ${login.connType}",
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            text = GateConnTypes.UNKNOWN_TYPE_MANAGE_MESSAGE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    ConnTypeDropdown(
        value = form.connType,
        onSelect = { form = form.copy(connType = it) },
        enabled = !busy && login != null,
        options = connOptions,
        modifier = Modifier.fillMaxWidth()
    )
    when (form.connType) {
        GateConnTypes.NETWORK_TCP -> NetworkTargetFields(
            host = form.netHost,
            onHostChange = { form = form.copy(netHost = it) },
            port = form.netPort,
            onPortChange = { form = form.copy(netPort = it) },
            allowedPorts = transports?.allowedPorts.orEmpty(),
            enabled = !busy
        )

        GateConnTypes.RS232 -> SerialTargetFields(
            device = form.serialDevice,
            onDeviceChange = { form = form.copy(serialDevice = it) },
            baud = form.serialBaud,
            onBaudChange = { form = form.copy(serialBaud = it) },
            bauds = allowedBauds,
            enabled = !busy
        )

        GateConnTypes.SERIAL_BRIDGE -> {
            Text(
                text = "This gate talks to the board through its serial bridge. Choose which bridge it uses; " +
                    "claim or manage bridges in the Bridges section.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            BridgeSelector(
                gatePhone = gatePhone,
                api = api,
                selectedId = form.bridgeDevice,
                onSelect = { form = form.copy(bridgeDevice = it) },
                enabled = !busy
            )
        }

        GateConnTypes.LOCAL_SERIAL -> {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "${GateConnTypes.LOCAL_SERIAL_SYNC_BANNER}. Connect from a desktop Chromium " +
                        "browser to pull, send, or change the master code.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
            CompactDropdown(
                label = "Baud rate",
                value = if (form.serialBaud in allowedBauds) form.serialBaud.toString() else "",
                options = allowedBauds.map(Int::toString),
                onSelect = { selected ->
                    selected.toIntOrNull()?.let { nextBaud ->
                        form = form.copy(serialBaud = nextBaud)
                    }
                },
                enabled = !busy && login != null && allowedBauds.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            )
        }

        else -> {
            TextField(
                value = form.dksUser,
                onValueChange = { form = form.copy(dksUser = it) },
                label = { Text("DKS user") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            PasswordOutlinedField(
                value = form.dksPassword,
                onValueChange = { form = form.copy(dksPassword = it) },
                label = if (form.dksPasswordSaved) "DKS password (blank keeps saved)" else "DKS password",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            )
            DksSystemPhoneField(
                value = form.dksPhone,
                onValueChange = { form = form.copy(dksPhone = it) },
                enabled = !busy
            )
        }
    }

    BoardProfileFields(
        boardModel = form.boardModel,
        boardRevision = form.boardRevision,
        memPlus = form.memPlus,
        availableBoardModels = availableModels,
        boardRevisions = boardRevisions,
        supportsMemPlus = loginCaps.supportsMemPlus,
        enabled = !busy && login != null,
        onBoardModelChange = { nextModel ->
            form = form.copy(
                boardModel = nextModel,
                boardRevision = if (nextModel == null) null else form.boardRevision
            )
        },
        onBoardRevisionChange = { nextRev ->
            form = form.copy(boardRevision = nextRev)
        },
        onMemPlusChange = { nextMem ->
            form = form.copy(memPlus = nextMem)
        },
        modifier = Modifier.fillMaxWidth()
    )

    if (!form.isClient) {
        PasswordOutlinedField(
            value = form.masterCode,
            onValueChange = { form = form.copy(masterCode = it) },
            label = "Master code (4 digits, blank keeps saved)",
            digitsOnly = true,
            maxLength = 4,
            showVisibilityToggle = false,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (checking) {
        Text(
            text = "Checking the new settings with a residents pull. They are saved when the pull succeeds.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (canSaveConnection) {
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && login != null && form.validationError(loginCaps) == null,
            onClick = {
                onError(null)
                val previousConnType = login?.connType
                val previousCaps = login?.capabilities
                val previousBoardRevision = login?.boardRevision
                val request = form.toRequest(
                    previousConnType = previousConnType,
                    supportsMemPlus = loginCaps.supportsMemPlus
                )
                val hadProfileChange =
                    request.boardModel != null || request.boardRevision != null || request.memPlus != null
                var lastConnType = previousConnType
                var lastCaps = previousCaps
                var lastBoardRevision = previousBoardRevision
                var lastBoardModel = login?.boardModel
                var lastMemPlus = login?.memPlus
                fun propagateIfChanged(reloaded: GateLoginDto) {
                    if (reloaded.connType != lastConnType ||
                        reloaded.capabilities != lastCaps ||
                        reloaded.boardRevision != lastBoardRevision ||
                        reloaded.boardModel != lastBoardModel ||
                        reloaded.memPlus != lastMemPlus
                    ) {
                        lastConnType = reloaded.connType
                        lastCaps = reloaded.capabilities
                        lastBoardRevision = reloaded.boardRevision
                        lastBoardModel = reloaded.boardModel
                        lastMemPlus = reloaded.memPlus
                        onConnTypeChanged(reloaded.connType, reloaded.capabilities, reloaded.boardRevision)
                    }
                }
                suspend fun refreshWithoutReset() {
                    val reloaded = onRefreshAfterConflict() ?: return
                    form = form.withStoredBoardProfile(
                        boardModel = reloaded.boardModel,
                        boardRevision = reloaded.boardRevision,
                        memPlus = reloaded.memPlus
                    )
                    propagateIfChanged(reloaded)
                }
                busy = true
                mutationScope.launch {
                    try {
                        val res = api.updateGateLogin(gatePhone, request)
                        if (!res.isSuccessful) {
                            val errMsg = res.parseApiError("Save failed")
                            if (res.code() == 409) {
                                if (hadProfileChange) {
                                    refreshWithoutReset()
                                } else {
                                    onRefreshAfterConflict()
                                }
                            }
                            error(errMsg)
                        }
                        val startedCheck = res.code() == 202 ||
                            res.body()?.get("checking")?.jsonPrimitive?.booleanOrNull == true
                        form = form.copy(dksPassword = "", masterCode = "")
                        var checkPassed = !startedCheck
                        if (startedCheck) {
                            // Profile fields save immediately on 202 even before the connection check pull finishes.
                            if (hadProfileChange) {
                                refreshWithoutReset()
                            }
                            checking = true
                            onMessage("Checking the new gate settings with a residents pull…")
                            onCheckStarted()
                            val job = awaitGateLoginCheck(api, gatePhone)
                            checking = false
                            checkPassed = job?.state == "done"
                            when {
                                checkPassed -> onMessage(savedLabel)

                                job?.state == "failed" -> {
                                    val detail = job.error?.takeIf { it.isNotBlank() }
                                    onError(
                                        if (hadProfileChange) {
                                            detail ?: "The check pull failed."
                                        } else {
                                            detail?.let { "Not saved: $it" } ?: "Not saved: the check pull failed."
                                        }
                                    )
                                }

                                else -> onError("Lost track of the check pull. Refresh to see whether it was saved.")
                            }
                        } else {
                            onMessage(savedLabel)
                        }
                        if (checkPassed) {
                            val reloaded = onSaved()
                            if (reloaded != null) {
                                propagateIfChanged(reloaded)
                            }
                        } else if (hadProfileChange) {
                            refreshWithoutReset()
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        onError(ApiClientFactory.parseErrorMessage(t, "Save failed"))
                    } finally {
                        checking = false
                        busy = false
                    }
                }
            }
        ) { Text(if (busy) "Saving…" else "Save gate connection") }
    }

    if (relayHolds.isNotEmpty()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Recorded relay holds",
                style = MaterialTheme.typography.titleSmall
            )
            relayHolds.forEach { hold ->
                val label = relayDisplayName(relayLabels, hold.relay)
                val actor = if (hold.setBy == "(board)") "seen held at the gate" else hold.setBy
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "$label · $actor",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (hold.createdAt.isNotBlank()) {
                                Text(
                                    text = "Recorded: ${formatLocalDateTime(hold.createdAt)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            val releaseAt = hold.releaseAt
                            if (!releaseAt.isNullOrBlank()) {
                                Text(
                                    text = "Releases: ${formatLocalDateTime(releaseAt)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        OutlinedButton(
                            enabled = removingHoldRelay == null,
                            onClick = { confirmRemoveHold = hold }
                        ) {
                            Text(if (removingHoldRelay == hold.relay) "Removing…" else "Remove record")
                        }
                    }
                }
            }
        }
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
