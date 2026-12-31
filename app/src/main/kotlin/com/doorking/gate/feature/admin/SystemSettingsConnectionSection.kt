package com.doorking.gate.feature.admin

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BoardModelOptionDto
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.BridgeRegisterRequest
import com.doorking.gate.core.network.BridgeReply
import com.doorking.gate.core.network.DkCloudDiscoverEditRequest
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
import com.doorking.gate.feature.gates.DkCloudDiscoveryState
import com.doorking.gate.feature.gates.DkCloudEntrySystemSection
import com.doorking.gate.feature.gates.DksSystemPhoneField
import com.doorking.gate.feature.gates.NetworkTargetFields
import com.doorking.gate.feature.gates.SerialTargetFields
import com.doorking.gate.feature.gates.preselectMatchedDkCloudSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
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
    val storedSerialBaud: Int = 0,
    /** `serial_bridge` only: the bridge the gate routes through (device id). */
    val bridgeDevice: String = "",
    val bridgeDeviceSaved: String = "",
    val boardModel: String? = null,
    val boardRevision: String? = null,
    val memPlus: String? = null,
    val storedBoardModel: String? = null,
    val storedBoardRevision: String? = null,
    val storedMemPlus: String? = null,
    val dkCloudEnabled: Boolean = false,
    val dkCloudEntrySystemId: String? = null,
    val storedDkCloudEnabled: Boolean = false,
    val storedDkCloudEntrySystemId: String? = null
) {
    val isDirect: Boolean get() = GateConnTypes.isDirect(connType)
    val isClient: Boolean get() = GateConnTypes.isClient(connType)

    fun validationError(capabilities: GateCapabilities? = null, supportsDkCloud: Boolean = true): String? {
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

            supportsDkCloud && dkCloudEnabled && dkCloudEntrySystemId.isNullOrBlank() ->
                "Choose a DK Cloud entry system."

            else -> null
        }
    }

    fun toRequest(
        previousConnType: String?,
        supportsMemPlus: Boolean = false,
        supportsDkCloud: Boolean = true,
        snapshot: Map<GateLoginField, Any?>? = null,
        expectedRevision: String? = null
    ): GateLoginUpdateRequest {
        val stored = normalizeBoardProfile(storedBoardModel, storedBoardRevision, storedMemPlus)
        val next = normalizeBoardProfile(boardModel, boardRevision, memPlus)

        val diffModel: String? = if (
            (snapshot == null || GateLoginField.BOARD_MODEL in snapshot) && next.boardModel != stored.boardModel
        ) {
            next.boardModel ?: ""
        } else {
            null
        }
        val clearingBoardModel = next.boardModel == null && stored.boardModel != null &&
            (snapshot == null || GateLoginField.BOARD_MODEL in snapshot)
        val diffRevision: String? = if (
            (snapshot == null || GateLoginField.BOARD_REVISION in snapshot || clearingBoardModel) &&
            next.boardRevision != stored.boardRevision
        ) {
            next.boardRevision ?: ""
        } else {
            null
        }
        val diffMemPlus: String? = if (
            supportsMemPlus &&
            (snapshot == null || GateLoginField.MEM_PLUS in snapshot) &&
            next.memPlus != stored.memPlus
        ) {
            next.memPlus ?: ""
        } else {
            null
        }
        val effectiveDkCloudEnabled = supportsDkCloud && dkCloudEnabled
        val diffDkCloudEnabled: Boolean? = if (
            effectiveDkCloudEnabled != storedDkCloudEnabled &&
            (snapshot == null || !supportsDkCloud || GateLoginField.DK_CLOUD_ENABLED in snapshot)
        ) {
            effectiveDkCloudEnabled
        } else {
            null
        }
        val normalizedEntryId = dkCloudEntrySystemId?.trim()?.ifBlank { null }
        val diffDkCloudEntryId: String? = if (
            effectiveDkCloudEnabled &&
            normalizedEntryId != storedDkCloudEntrySystemId &&
            (snapshot == null || GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID in snapshot)
        ) {
            normalizedEntryId
        } else {
            null
        }

        val switchingConnType = connType != previousConnType
        val base = GateLoginUpdateRequest(
            masterCode = if (snapshot == null || GateLoginField.MASTER_CODE in snapshot) {
                masterCode.trim().ifEmpty { null }
            } else {
                null
            },
            connType = connType.takeIf { switchingConnType },
            boardModel = diffModel,
            boardRevision = diffRevision,
            memPlus = diffMemPlus,
            dkCloudEnabled = diffDkCloudEnabled,
            dkCloudEntrySystemId = diffDkCloudEntryId,
            expectedRevision = expectedRevision
        )
        return when (connType) {
            GateConnTypes.NETWORK_TCP -> base.copy(
                netHost = if (snapshot == null || GateLoginField.NET_HOST in snapshot) {
                    netHost.trim()
                } else {
                    null
                },
                netPort = if (snapshot == null || GateLoginField.NET_PORT in snapshot) {
                    parsedNetPort()
                } else {
                    null
                }
            )

            GateConnTypes.RS232 -> base.copy(
                serialDevice = if (snapshot == null || GateLoginField.SERIAL_DEVICE in snapshot) {
                    serialDevice.trim()
                } else {
                    null
                },
                serialBaud = if (shouldSendSerialBaud(previousConnType, snapshot)) {
                    serialBaud.takeIf { it > 0 }
                } else {
                    null
                }
            )

            GateConnTypes.LOCAL_SERIAL -> base.copy(
                serialBaud = if (shouldSendSerialBaud(previousConnType, snapshot)) {
                    serialBaud.takeIf { it > 0 }
                } else {
                    null
                }
            )

            GateConnTypes.SERIAL_BRIDGE -> base.copy(
                bridgeDevice = bridgeDevice.takeIf {
                    it.isNotBlank() &&
                        (snapshot == null || (GateLoginField.BRIDGE_DEVICE in snapshot && it != bridgeDeviceSaved))
                }
            )

            else -> base.copy(
                dksUser = if (snapshot == null || GateLoginField.DKS_USER in snapshot) {
                    dksUser.trim()
                } else {
                    null
                },
                dksPassword = if (snapshot == null || GateLoginField.DKS_PASSWORD in snapshot) {
                    dksPassword.ifEmpty { null }
                } else {
                    null
                },
                dksPhone = if (snapshot == null || GateLoginField.DKS_PHONE in snapshot) {
                    dksPhone.trim()
                } else {
                    null
                }
            )
        }
    }

    private fun parsedNetPort(): Int? = netPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    internal fun needsSerialBaudCorrection(): Boolean =
        (connType == GateConnTypes.RS232 || connType == GateConnTypes.LOCAL_SERIAL) &&
            serialBaud > 0 &&
            serialBaud != storedSerialBaud

    private fun shouldSendSerialBaud(previousConnType: String?, snapshot: Map<GateLoginField, Any?>?): Boolean {
        val profileOrTypeChanged =
            connType != previousConnType ||
                boardModel != storedBoardModel ||
                boardRevision != storedBoardRevision ||
                memPlus != storedMemPlus
        return snapshot == null ||
            GateLoginField.SERIAL_BAUD in snapshot ||
            profileOrTypeChanged ||
            serialBaud != storedSerialBaud
    }

    companion object {
        fun from(login: GateLoginDto?): GateConnectionForm {
            val allowedBauds = login?.capabilities?.serialBauds.orEmpty()
            val defaultBaud = allowedBauds.maxOrNull() ?: GateConnTypes.DEFAULT_SERIAL_BAUD
            val rawBaud = login?.serialBaud ?: defaultBaud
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
                storedSerialBaud = rawBaud,
                bridgeDevice = login?.bridge?.id.orEmpty(),
                bridgeDeviceSaved = login?.bridge?.id.orEmpty(),
                boardModel = normalized.boardModel,
                boardRevision = normalized.boardRevision,
                memPlus = normalized.memPlus,
                storedBoardModel = normalized.boardModel,
                storedBoardRevision = normalized.boardRevision,
                storedMemPlus = normalized.memPlus,
                dkCloudEnabled = login?.dkCloudEnabled == true,
                dkCloudEntrySystemId = login?.dkCloudEntrySystemId,
                storedDkCloudEnabled = login?.dkCloudEnabled == true,
                storedDkCloudEntrySystemId = login?.dkCloudEntrySystemId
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

private val PROFILE_FIELDS: Set<GateLoginField> = setOf(
    GateLoginField.BOARD_MODEL,
    GateLoginField.BOARD_REVISION,
    GateLoginField.MEM_PLUS
)

private val DISCOVERY_INPUT_FIELDS: Set<GateLoginField> = setOf(
    GateLoginField.CONN_TYPE,
    GateLoginField.DKS_USER,
    GateLoginField.DKS_PASSWORD,
    GateLoginField.DKS_PHONE,
    GateLoginField.MASTER_CODE
)

private fun hiddenFieldsForConnType(connType: String): Set<GateLoginField> = when (connType) {
    GateConnTypes.NETWORK_TCP -> setOf(
        GateLoginField.SERIAL_DEVICE,
        GateLoginField.SERIAL_BAUD,
        GateLoginField.BRIDGE_DEVICE,
        GateLoginField.DKS_USER,
        GateLoginField.DKS_PASSWORD,
        GateLoginField.DKS_PHONE
    )

    GateConnTypes.RS232 -> setOf(
        GateLoginField.NET_HOST,
        GateLoginField.NET_PORT,
        GateLoginField.BRIDGE_DEVICE,
        GateLoginField.DKS_USER,
        GateLoginField.DKS_PASSWORD,
        GateLoginField.DKS_PHONE
    )

    GateConnTypes.LOCAL_SERIAL -> setOf(
        GateLoginField.NET_HOST,
        GateLoginField.NET_PORT,
        GateLoginField.SERIAL_DEVICE,
        GateLoginField.BRIDGE_DEVICE,
        GateLoginField.DKS_USER,
        GateLoginField.DKS_PASSWORD,
        GateLoginField.DKS_PHONE,
        GateLoginField.MASTER_CODE
    )

    GateConnTypes.SERIAL_BRIDGE -> setOf(
        GateLoginField.NET_HOST,
        GateLoginField.NET_PORT,
        GateLoginField.SERIAL_DEVICE,
        GateLoginField.SERIAL_BAUD,
        GateLoginField.DKS_USER,
        GateLoginField.DKS_PASSWORD,
        GateLoginField.DKS_PHONE
    )

    else -> setOf(
        GateLoginField.NET_HOST,
        GateLoginField.NET_PORT,
        GateLoginField.SERIAL_DEVICE,
        GateLoginField.SERIAL_BAUD,
        GateLoginField.BRIDGE_DEVICE
    )
}

private val LOGIN_SECRET_FIELDS: Set<GateLoginField> = setOf(
    GateLoginField.MASTER_CODE,
    GateLoginField.DKS_PASSWORD
)

private fun savedMapFromLogin(login: GateLoginDto): Map<GateLoginField, Any?> {
    val f = GateConnectionForm.from(login)
    return mapOf(
        GateLoginField.CONN_TYPE to f.connType,
        GateLoginField.DKS_USER to f.dksUser,
        GateLoginField.DKS_PHONE to f.dksPhone,
        GateLoginField.NET_HOST to f.netHost,
        GateLoginField.NET_PORT to f.netPort,
        GateLoginField.SERIAL_DEVICE to f.serialDevice,
        GateLoginField.SERIAL_BAUD to (
            login.serialBaud
                ?: login.capabilities.serialBauds.maxOrNull()
                ?: GateConnTypes.DEFAULT_SERIAL_BAUD
            ),
        GateLoginField.BRIDGE_DEVICE to f.bridgeDevice,
        GateLoginField.BOARD_MODEL to f.boardModel,
        GateLoginField.BOARD_REVISION to f.boardRevision,
        GateLoginField.MEM_PLUS to f.memPlus,
        GateLoginField.DK_CLOUD_ENABLED to login.dkCloudEnabled,
        GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID to login.dkCloudEntrySystemId
    )
}

private fun lockedFieldsForLogin(
    login: GateLoginDto,
    effectiveCaps: GateCapabilities,
    effectiveConnType: String,
    effectiveBoardModel: String? = login.boardModel,
    targetCapsResolved: Boolean = true
): Set<GateLoginField> = buildSet {
    if (!effectiveCaps.supportsMemPlus) add(GateLoginField.MEM_PLUS)
    if (targetCapsResolved && !effectiveCaps.supportsDkCloud && !login.dkCloudEnabled) {
        add(GateLoginField.DK_CLOUD_ENABLED)
        add(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID)
    }
    if (GateConnTypes.isClient(effectiveConnType)) add(GateLoginField.MASTER_CODE)
    if (effectiveBoardModel == null) add(GateLoginField.BOARD_REVISION)
    addAll(hiddenFieldsForConnType(effectiveConnType))
}

/**
 * Projects a confirmed 202 check-pull [request] onto the last displayed [saved] login while
 * keeping [GateLoginDto.revision] unchanged until a fresh GET succeeds.
 */
private fun confirmedLogin(
    saved: GateLoginDto,
    request: GateLoginUpdateRequest,
    targetCaps: GateCapabilities
): GateLoginDto {
    val nextDkCloudEnabled = request.dkCloudEnabled ?: saved.dkCloudEnabled
    val nextDkCloudEntrySystemId = when {
        !nextDkCloudEnabled -> null
        request.dkCloudEntrySystemId != null -> request.dkCloudEntrySystemId
        else -> saved.dkCloudEntrySystemId
    }
    val nextBridge = request.bridgeDevice?.takeIf { it.isNotBlank() }?.let { bridgeId ->
        val existing = saved.bridge
        if (existing?.id == bridgeId) {
            existing
        } else {
            BridgeDeviceInfo(id = bridgeId, name = bridgeId)
        }
    } ?: saved.bridge
    return saved.copy(
        connType = request.connType ?: saved.connType,
        dksUser = request.dksUser ?: saved.dksUser,
        dksPasswordSet = saved.dksPasswordSet || !request.dksPassword.isNullOrEmpty(),
        dksPhone = request.dksPhone ?: saved.dksPhone,
        netHost = request.netHost ?: saved.netHost,
        netPort = request.netPort ?: saved.netPort,
        serialDevice = request.serialDevice ?: saved.serialDevice,
        serialBaud = request.serialBaud ?: saved.serialBaud,
        bridge = nextBridge,
        boardModel = request.boardModel ?: saved.boardModel,
        boardRevision = request.boardRevision ?: saved.boardRevision,
        memPlus = request.memPlus ?: saved.memPlus,
        dkCloudEnabled = nextDkCloudEnabled,
        dkCloudEntrySystemId = nextDkCloudEntrySystemId,
        capabilities = targetCaps
    )
}

internal data class DkCloudChoiceBase(val bindingId: String?)

internal data class GateConnTypeChangeEvent(
    val connType: String,
    val capabilities: GateCapabilities,
    val boardRevision: String?
)

/** Complete key identifying a target connection/profile capability lookup. */
internal data class TargetCapabilitiesKey(
    val systemFamily: String,
    val connType: String,
    val boardModel: String?,
    val boardRevision: String?,
    val memPlus: String?
)

/** Outcome of looking up capabilities for a specific [key]. */
internal sealed interface TargetCapabilitiesState {
    val key: TargetCapabilitiesKey

    data class Loading(override val key: TargetCapabilitiesKey) : TargetCapabilitiesState
    data class Ready(override val key: TargetCapabilitiesKey, val capabilities: GateCapabilities) :
        TargetCapabilitiesState

    data class Failed(override val key: TargetCapabilitiesKey, val message: String) : TargetCapabilitiesState
}

internal fun GateLoginDto.capabilitiesKey(): TargetCapabilitiesKey = TargetCapabilitiesKey(
    systemFamily = systemFamily,
    connType = connType,
    boardModel = boardModel,
    boardRevision = boardRevision,
    memPlus = memPlus
)

internal data class EditGateDkCloudState(
    val savedLogin: GateLoginDto? = null,
    val lifecycle: EditLifecycleState<GateLoginField, Any?> = EditLifecycleState(secretKeys = LOGIN_SECRET_FIELDS),
    val dkCloudChoiceBase: DkCloudChoiceBase? = null,
    val targetCapabilitiesState: TargetCapabilitiesState? = null,
    val discovery: DkCloudDiscoveryState = DkCloudDiscoveryState(),
    val saving: Boolean = false,
    val checking: Boolean = false,
    val saveError: String? = null,
    val saveMessage: String? = null,
    val connTypeChangedEvent: GateConnTypeChangeEvent? = null,
    val checkStarted: Boolean = false,
    val bridgeListReloadSeq: Long = 0L
) {
    val savedEnabled: Boolean get() = savedLogin?.dkCloudEnabled == true
    val savedEntrySystemId: String? get() = savedLogin?.dkCloudEntrySystemId
    val enabled: Boolean get() = (lifecycle.effectiveValue(GateLoginField.DK_CLOUD_ENABLED) as? Boolean) ?: savedEnabled
    val loginReloadError: String? get() = lifecycle.reloadError
    val edits: Map<GateLoginField, Any?> get() = lifecycle.edits

    /** True when the effective serial baud differs from the raw stored rate and must be saved. */
    val hasSerialBaudCorrection: Boolean
        get() = effectiveForm.needsSerialBaudCorrection()

    /** Complete key for the current effective connection/profile target. */
    val targetCapabilitiesKey: TargetCapabilitiesKey?
        get() {
            val saved = savedLogin ?: return null
            val l = lifecycle
            val form = rawEffectiveForm(saved, l)
            return TargetCapabilitiesKey(
                systemFamily = saved.systemFamily,
                connType = form.connType,
                boardModel = form.boardModel,
                boardRevision = form.boardRevision,
                memPlus = form.memPlus
            )
        }

    /** Non-null only when capabilities match the CURRENT effective target key (never stale). */
    val resolvedTargetCapabilities: GateCapabilities?
        get() {
            val key = targetCapabilitiesKey ?: return null
            val saved = savedLogin
            if (saved != null && key == saved.capabilitiesKey()) return saved.capabilities
            val ready = targetCapabilitiesState as? TargetCapabilitiesState.Ready ?: return null
            return ready.capabilities.takeIf { ready.key == key }
        }

    val targetCapabilities: GateCapabilities?
        get() = resolvedTargetCapabilities

    val targetCapabilitiesLoading: Boolean
        get() = targetCapabilitiesKey?.let { key ->
            (targetCapabilitiesState as? TargetCapabilitiesState.Loading)?.key == key
        } == true

    val targetCapabilitiesError: String?
        get() = targetCapabilitiesKey?.let { key ->
            (targetCapabilitiesState as? TargetCapabilitiesState.Failed)?.takeIf { it.key == key }?.message
        }

    /** True when there is at least one edit, implicit DK Cloud disable, or serial baud correction to save. */
    val hasPendingConnectionSave: Boolean
        get() = lifecycle.edits.isNotEmpty() ||
            (savedEnabled && resolvedTargetCapabilities?.supportsDkCloud == false) ||
            hasSerialBaudCorrection

    private fun rawEffectiveForm(
        savedLogin: GateLoginDto?,
        l: EditLifecycleState<GateLoginField, Any?>
    ): GateConnectionForm {
        val saved = GateConnectionForm.from(savedLogin)
        return saved.copy(
            connType = (l.effectiveValue(GateLoginField.CONN_TYPE) as? String) ?: saved.connType,
            masterCode = (l.effectiveValue(GateLoginField.MASTER_CODE) as? String) ?: "",
            dksUser = (l.effectiveValue(GateLoginField.DKS_USER) as? String) ?: saved.dksUser,
            dksPassword = (l.effectiveValue(GateLoginField.DKS_PASSWORD) as? String) ?: "",
            dksPhone = (l.effectiveValue(GateLoginField.DKS_PHONE) as? String) ?: saved.dksPhone,
            netHost = (l.effectiveValue(GateLoginField.NET_HOST) as? String) ?: saved.netHost,
            netPort = (l.effectiveValue(GateLoginField.NET_PORT) as? String) ?: saved.netPort,
            serialDevice = (l.effectiveValue(GateLoginField.SERIAL_DEVICE) as? String) ?: saved.serialDevice,
            bridgeDevice = (l.effectiveValue(GateLoginField.BRIDGE_DEVICE) as? String) ?: saved.bridgeDevice,
            boardModel = if (
                GateLoginField.BOARD_MODEL in l.edits ||
                GateLoginField.BOARD_MODEL in l.submitted
            ) {
                l.effectiveValue(GateLoginField.BOARD_MODEL) as? String
            } else {
                saved.boardModel
            },
            boardRevision = run {
                val model = if (
                    GateLoginField.BOARD_MODEL in l.edits ||
                    GateLoginField.BOARD_MODEL in l.submitted
                ) {
                    l.effectiveValue(GateLoginField.BOARD_MODEL) as? String
                } else {
                    saved.boardModel
                }
                when {
                    model.isNullOrBlank() -> null

                    GateLoginField.BOARD_REVISION in l.edits ||
                        GateLoginField.BOARD_REVISION in l.submitted ->
                        l.effectiveValue(GateLoginField.BOARD_REVISION) as? String

                    else -> saved.boardRevision
                }
            },
            memPlus = if (
                GateLoginField.MEM_PLUS in l.edits ||
                GateLoginField.MEM_PLUS in l.submitted
            ) {
                l.effectiveValue(GateLoginField.MEM_PLUS) as? String
            } else {
                saved.memPlus
            }
        )
    }

    /** Effective form derived directly from the single [lifecycle] state. */
    val effectiveForm: GateConnectionForm
        get() {
            val saved = GateConnectionForm.from(savedLogin)
            val l = lifecycle
            val allowedTargetBauds = (resolvedTargetCapabilities ?: savedLogin?.capabilities)?.serialBauds.orEmpty()
            val defaultTargetBaud = allowedTargetBauds.maxOrNull() ?: GateConnTypes.DEFAULT_SERIAL_BAUD
            val storedBaud = savedLogin?.serialBaud ?: defaultTargetBaud
            val rawOrEditedBaud = (l.effectiveValue(GateLoginField.SERIAL_BAUD) as? Int) ?: storedBaud
            val effectiveBaud = if (allowedTargetBauds.isEmpty() || rawOrEditedBaud in allowedTargetBauds) {
                rawOrEditedBaud
            } else {
                allowedTargetBauds.maxOrNull() ?: 0
            }
            return saved.copy(
                connType = (l.effectiveValue(GateLoginField.CONN_TYPE) as? String) ?: saved.connType,
                masterCode = (l.effectiveValue(GateLoginField.MASTER_CODE) as? String) ?: "",
                dksUser = (l.effectiveValue(GateLoginField.DKS_USER) as? String) ?: saved.dksUser,
                dksPassword = (l.effectiveValue(GateLoginField.DKS_PASSWORD) as? String) ?: "",
                dksPhone = (l.effectiveValue(GateLoginField.DKS_PHONE) as? String) ?: saved.dksPhone,
                netHost = (l.effectiveValue(GateLoginField.NET_HOST) as? String) ?: saved.netHost,
                netPort = (l.effectiveValue(GateLoginField.NET_PORT) as? String) ?: saved.netPort,
                serialDevice = (l.effectiveValue(GateLoginField.SERIAL_DEVICE) as? String) ?: saved.serialDevice,
                serialBaud = effectiveBaud,
                storedSerialBaud = storedBaud,
                bridgeDevice = (l.effectiveValue(GateLoginField.BRIDGE_DEVICE) as? String) ?: saved.bridgeDevice,
                boardModel = if (
                    GateLoginField.BOARD_MODEL in l.edits ||
                    GateLoginField.BOARD_MODEL in l.submitted
                ) {
                    l.effectiveValue(GateLoginField.BOARD_MODEL) as? String
                } else {
                    saved.boardModel
                },
                boardRevision = run {
                    val model = if (
                        GateLoginField.BOARD_MODEL in l.edits ||
                        GateLoginField.BOARD_MODEL in l.submitted
                    ) {
                        l.effectiveValue(GateLoginField.BOARD_MODEL) as? String
                    } else {
                        saved.boardModel
                    }
                    when {
                        model.isNullOrBlank() -> null

                        GateLoginField.BOARD_REVISION in l.edits ||
                            GateLoginField.BOARD_REVISION in l.submitted ->
                            l.effectiveValue(GateLoginField.BOARD_REVISION) as? String

                        else -> saved.boardRevision
                    }
                },
                memPlus = if (
                    GateLoginField.MEM_PLUS in l.edits ||
                    GateLoginField.MEM_PLUS in l.submitted
                ) {
                    l.effectiveValue(GateLoginField.MEM_PLUS) as? String
                } else {
                    saved.memPlus
                },
                dkCloudEnabled = enabled,
                dkCloudEntrySystemId = visibleEntrySystemId
            )
        }

    /** Entry system ID currently visible to the user (lifecycle edit/submitted, else saved binding when on). */
    val visibleEntrySystemId: String?
        get() = when {
            GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID in lifecycle.edits ||
                GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID in lifecycle.submitted ->
                lifecycle.effectiveValue(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID) as? String

            enabled -> savedEntrySystemId

            else -> null
        }
}

internal class EditGateDkCloudViewModel : ViewModel() {
    private val _state = MutableStateFlow(EditGateDkCloudState())
    val state: StateFlow<EditGateDkCloudState> = _state.asStateFlow()

    private var discoverSeq = 0L
    private var discoverJob: Job? = null
    private var capsSeq = 0L
    private var capsJob: Job? = null
    private fun loginResource(gatePhone: String): VersionedResource<GateLoginDto> =
        GateResourcesRegistry.forGate(gatePhone).login
    private var saveJob: Job? = null
    private var draftGeneration = 0L
    private var lastHandledGateEventRevision = 0L
    private var initializedRevision = false
    private var boundGatePhone: String? = null
    private var boundOwner: VersionedResource<GateLoginDto>? = null
    private var loginCollectorJob: Job? = null
    private var lastLoginSeq = -1L
    private var nextSubmissionId = 0L
    private var pendingSubmissionId: Long? = null

    /** Continuously observes owner `/login` snapshots, reconciling even when revision is unchanged. */
    fun bindGate(gatePhone: String) {
        val owner = loginResource(gatePhone)
        if (boundGatePhone == gatePhone && boundOwner === owner && loginCollectorJob?.isActive == true) return
        loginCollectorJob?.cancel()
        boundGatePhone = gatePhone
        boundOwner = owner
        lastLoginSeq = -1L
        pendingSubmissionId = null
        loginCollectorJob = viewModelScope.launch {
            owner.state.collect { snap ->
                val data = snap.data ?: return@collect
                if (snap.seq == lastLoginSeq) return@collect
                lastLoginSeq = snap.seq
                val origin = snap.origin
                if (origin is SnapshotOrigin.Save && origin.submissionId != null &&
                    origin.submissionId == pendingSubmissionId
                ) {
                    pendingSubmissionId = null
                    return@collect
                }
                val fromOwnAction = (origin as? SnapshotOrigin.Read)?.fromOwnAction == true ||
                    (origin as? SnapshotOrigin.Save)?.fromOwnAction == true
                applyLoadedLogin(data, fromOwnAction = fromOwnAction)
            }
        }
    }

    override fun onCleared() {
        loginCollectorJob?.cancel()
        super.onCleared()
    }

    fun clearSaveError() {
        _state.value = _state.value.copy(saveError = null)
    }

    fun consumeSaveMessage() {
        _state.value = _state.value.copy(saveMessage = null)
    }

    fun consumeConnTypeChanged() {
        _state.value = _state.value.copy(connTypeChangedEvent = null)
    }

    fun consumeCheckStarted() {
        _state.value = _state.value.copy(checkStarted = false)
    }

    /**
     * Scoped bridge activation ("Use for gate").
     * Sends ONLY `connType = serial_bridge`, `bridgeDevice = bridgeId`, and the captured [basedOn]
     * revision from when the user made the choice — never mutates unrelated form edits and never
     * trips `lockedKeys`. Refuses to send if the owner already holds a newer revision.
     */
    fun activateBridge(api: DoorkingApi, gatePhone: String, bridgeId: String, bridgeLabel: String, basedOn: String?) {
        val cur = _state.value
        val savedLogin = cur.savedLogin
        val loginOwner = loginResource(gatePhone)
        if (savedLogin == null) {
            _state.value = cur.copy(saveError = "Gate connection settings are not loaded yet. Reload and try again.")
            return
        }
        loginOwner.checkBasedOn(basedOn)?.let { msg ->
            _state.value = cur.copy(saveError = msg)
            return
        }
        if (cur.saving) return
        val gen = draftGeneration
        val loginGen = loginOwner.currentGeneration
        val subId = ++nextSubmissionId
        pendingSubmissionId = subId
        val request = GateLoginUpdateRequest(
            connType = GateConnTypes.SERIAL_BRIDGE,
            bridgeDevice = bridgeId,
            expectedRevision = basedOn
        )
        _state.value = cur.copy(saving = true, saveError = null, saveMessage = null)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            try {
                val res = GateResourcesRegistry.forGate(gatePhone).saveLogin(api, request)
                if (draftGeneration != gen || !loginOwner.isCurrentGeneration(loginGen)) return@launch
                if (!res.isSuccessful) {
                    val errMsg = res.parseApiError("Could not activate bridge.")
                    if (res.code() == 409) {
                        loadLogin(api, gatePhone)
                    }
                    _state.value = _state.value.copy(saveError = errMsg)
                    return@launch
                }
                val body = res.body()
                val decoded = decodeLoginBody(body)
                val startedCheck = res.code() == 202 ||
                    body?.get("checking")?.jsonPrimitive?.booleanOrNull == true
                if (startedCheck) {
                    val expectedJobId = body?.get("jobId")?.jsonPrimitive?.contentOrNull
                    if (decoded != null) {
                        loginOwner.adoptSaveAnswer(decoded, decoded.revision, subId)
                        applyLoadedLogin(decoded, fromOwnAction = true)
                    }
                    _state.value = _state.value.copy(
                        checking = true,
                        checkStarted = true,
                        saveMessage = "Checking the new gate settings with a residents pull…"
                    )
                    val outcome = awaitGateLoginCheck(api, gatePhone, expectedJobId)
                    if (draftGeneration != gen || !loginOwner.isCurrentGeneration(loginGen)) return@launch
                    _state.value = _state.value.copy(checking = false)
                    when (outcome) {
                        is LoginCheckOutcome.Done -> {
                            val curDone = _state.value
                            val baseDone = curDone.savedLogin
                            if (baseDone != null) {
                                val bridgeCaps = baseDone.capabilities.copy(
                                    supportsDkCloud = false,
                                    serverInitiated = true
                                )
                                val confirmed = confirmedLogin(
                                    saved = baseDone,
                                    request = request.copy(dkCloudEnabled = false),
                                    targetCaps = bridgeCaps
                                )
                                _state.value = settleLoginDraft(
                                    cur = curDone.copy(
                                        saveMessage = "Gate now uses $bridgeLabel.",
                                        bridgeListReloadSeq = curDone.bridgeListReloadSeq + 1L
                                    ),
                                    newLogin = confirmed,
                                    fromOwnAction = true
                                )
                            } else {
                                _state.value = curDone.copy(
                                    saveMessage = "Gate now uses $bridgeLabel.",
                                    bridgeListReloadSeq = curDone.bridgeListReloadSeq + 1L
                                )
                            }
                            val reloaded = loadLogin(api, gatePhone, fromOwnAction = true)
                            if (reloaded != null) {
                                _state.value = _state.value.copy(
                                    connTypeChangedEvent = GateConnTypeChangeEvent(
                                        connType = reloaded.connType,
                                        capabilities = reloaded.capabilities,
                                        boardRevision = reloaded.boardRevision
                                    )
                                )
                            }
                        }

                        is LoginCheckOutcome.Failed -> {
                            val detail = outcome.error?.takeIf { it.isNotBlank() }
                            _state.value = _state.value.copy(
                                saveError = detail?.let { "Not saved: $it" } ?: "Not saved: the check pull failed."
                            )
                        }

                        is LoginCheckOutcome.Unknown -> {
                            _state.value = _state.value.copy(
                                saveMessage = "Lost track of the check pull. Reloading current gate settings…",
                                bridgeListReloadSeq = _state.value.bridgeListReloadSeq + 1L
                            )
                            loadLogin(api, gatePhone)
                        }
                    }
                } else {
                    if (decoded != null) {
                        loginOwner.adoptSaveAnswer(decoded, decoded.revision, subId)
                        applyLoadedLogin(decoded, fromOwnAction = true)
                    } else {
                        loginOwner.voidPendingReads()
                        loadLogin(api, gatePhone, fromOwnAction = true)
                    }
                    val currentLogin = _state.value.savedLogin
                    _state.value = _state.value.copy(
                        saveMessage = "Gate now uses $bridgeLabel.",
                        bridgeListReloadSeq = _state.value.bridgeListReloadSeq + 1L,
                        connTypeChangedEvent = currentLogin?.let {
                            GateConnTypeChangeEvent(
                                connType = it.connType,
                                capabilities = it.capabilities,
                                boardRevision = it.boardRevision
                            )
                        }
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (draftGeneration != gen || !loginOwner.isCurrentGeneration(loginGen)) return@launch
                _state.value = _state.value.copy(
                    saveError = ApiClientFactory.parseErrorMessage(t, "Could not activate bridge.")
                )
            } finally {
                if (draftGeneration == gen && loginOwner.isCurrentGeneration(loginGen)) {
                    _state.value = _state.value.copy(checking = false, saving = false)
                }
            }
        }
    }

    /**
     * Registers and assigns a bridge through the single `/login` owner using the displayed
     * login revision, serialized with [saveConnection] and [activateBridge].
     */
    fun registerBridgeAndAssign(
        api: DoorkingApi,
        gatePhone: String,
        deviceId: String?,
        name: String?,
        claimCode: String?,
        basedOn: String?,
        savedLabel: String = "Bridge claimed and assigned to this gate.",
        onConflict: (String) -> Unit = {},
        onResult: (BridgeReply?) -> Unit = {}
    ) {
        val cur = _state.value
        val savedLogin = cur.savedLogin
        if (savedLogin == null) {
            _state.value = cur.copy(saveError = "Gate connection settings are not loaded yet. Reload and try again.")
            onResult(null)
            return
        }
        loginResource(gatePhone).checkBasedOn(basedOn)?.let { msg ->
            _state.value = cur.copy(saveError = msg)
            onConflict(msg)
            onResult(null)
            return
        }
        if (cur.saving) {
            onResult(null)
            return
        }
        val revision = basedOn
        val gen = draftGeneration
        val loginOwner = loginResource(gatePhone)
        val loginGen = loginOwner.currentGeneration
        val prevConnType = savedLogin.connType
        val prevCaps = savedLogin.capabilities
        val prevBoardRevision = savedLogin.boardRevision
        val assignSubId = ++nextSubmissionId
        pendingSubmissionId = assignSubId
        _state.value = cur.copy(saving = true, saveError = null)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            try {
                val assignedRes = GateResourcesRegistry.forGate(gatePhone).registerBridgeAssigned(
                    api = api,
                    deviceId = deviceId,
                    name = name,
                    claimCode = claimCode,
                    basedOn = revision,
                    submissionId = assignSubId
                )
                if (draftGeneration != gen || !loginOwner.isCurrentGeneration(loginGen)) return@launch
                val reply = when (assignedRes) {
                    is ResourceSaveResult.Ok -> assignedRes.data

                    is ResourceSaveResult.Conflict -> {
                        _state.value = _state.value.copy(saveError = assignedRes.message)
                        onConflict(assignedRes.message)
                        onResult(null)
                        return@launch
                    }

                    is ResourceSaveResult.Failed -> {
                        _state.value = _state.value.copy(saveError = assignedRes.message)
                        onResult(null)
                        return@launch
                    }
                }
                val replyLogin = reply.login
                if (replyLogin != null) {
                    applyLoadedLogin(replyLogin, fromOwnAction = true)
                }
                _state.value = _state.value.copy(saveMessage = savedLabel)
                val reloaded = if (replyLogin != null) {
                    replyLogin
                } else {
                    loadLogin(api, gatePhone, fromOwnAction = true)
                }
                if (reloaded != null && (
                        reloaded.connType != prevConnType ||
                            reloaded.capabilities != prevCaps ||
                            reloaded.boardRevision != prevBoardRevision
                        )
                ) {
                    _state.value = _state.value.copy(
                        connTypeChangedEvent = GateConnTypeChangeEvent(
                            connType = reloaded.connType,
                            capabilities = reloaded.capabilities,
                            boardRevision = reloaded.boardRevision
                        )
                    )
                }
                onResult(reply)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (draftGeneration != gen) return@launch
                val errMsg = ApiClientFactory.parseErrorMessage(t, "Could not claim and assign bridge.")
                _state.value = _state.value.copy(saveError = errMsg)
                onResult(null)
            } finally {
                if (pendingSubmissionId == assignSubId) pendingSubmissionId = null
                if (draftGeneration == gen) {
                    _state.value = _state.value.copy(checking = false, saving = false)
                }
            }
        }
    }

    /** Seeds the starting gate-event revision on screen entry so initial load does not double-fetch `/login`. */
    fun initGateEventRevision(revision: Long) {
        if (!initializedRevision && _state.value.savedLogin == null) {
            lastHandledGateEventRevision = revision
        }
        initializedRevision = true
    }

    /** Single ordered reload path for `/login`; records failures even when an older baseline is visible. */
    suspend fun loadLogin(api: DoorkingApi, gatePhone: String, fromOwnAction: Boolean = false): GateLoginDto? {
        val resource = loginResource(gatePhone)
        _state.value = _state.value.copy(lifecycle = _state.value.lifecycle.startReload())
        return when (
            val res = resource.load(
                fetch = { api.getGateLogin(gatePhone) },
                defaultError = "Could not reload gate connection settings.",
                fromOwnAction = fromOwnAction
            )
        ) {
            is ResourceLoadResult.Loaded -> {
                applyLoadedLogin(res.data, fromOwnAction = fromOwnAction)
                res.data
            }

            is ResourceLoadResult.Failed -> {
                _state.value = _state.value.copy(lifecycle = _state.value.lifecycle.reloadFailed(res.message))
                null
            }
        }
    }

    /** Reloads saved login once per new gate-event revision through the single ordered [loadLogin] path. */
    suspend fun onGateEventRevision(api: DoorkingApi, gatePhone: String, revision: Long): GateLoginDto? {
        if (!initializedRevision) initGateEventRevision(revision)
        if (revision <= 0L || revision == lastHandledGateEventRevision) return null
        lastHandledGateEventRevision = revision
        return loadLogin(api, gatePhone)
    }

    /**
     * Single settle step for the login draft (runs on every edit, capability change, reload,
     * save acknowledgement, and save/check failure).
     *
     * Reconciles:
     * 1. Saved baseline (when [newLogin] is provided)
     * 2. Pending DK Cloud choices against their captured binding (silent when the server already
     *    holds the exact choice, notice otherwise)
     * 3. Locked/hidden fields from the resulting values AND effective capabilities
     * 4. Dropped-edit notices (suppressed for [fromOwnAction])
     */
    private fun settleLoginDraft(
        cur: EditGateDkCloudState,
        lifecycleInput: EditLifecycleState<GateLoginField, Any?> = cur.lifecycle,
        newLogin: GateLoginDto? = null,
        fromOwnAction: Boolean = false,
        nextChoiceBase: DkCloudChoiceBase? = cur.dkCloudChoiceBase
    ): EditGateDkCloudState {
        val saved = newLogin ?: cur.savedLogin
        val reloadedLc = if (newLogin != null) {
            lifecycleInput.reloaded(
                newSaved = savedMapFromLogin(newLogin),
                newLockedKeys = emptySet(),
                newRevision = newLogin.revision
            )
        } else {
            lifecycleInput
        }

        // Reconcile pending DK Cloud choice against its captured binding.
        var dkCloudLc = reloadedLc
        var droppedDkCloudForBinding = false
        val hasPendingEnabled = GateLoginField.DK_CLOUD_ENABLED in dkCloudLc.edits
        val pendingEnabled = dkCloudLc.edits[GateLoginField.DK_CLOUD_ENABLED] as? Boolean
        val hasPendingEntry = GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID in dkCloudLc.edits
        val pendingEntry = dkCloudLc.edits[GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID] as? String
        if (saved != null && nextChoiceBase != null &&
            saved.dkCloudEntrySystemId != nextChoiceBase.bindingId &&
            (hasPendingEnabled || hasPendingEntry)
        ) {
            val matchesSavedChoice = when {
                hasPendingEntry -> saved.dkCloudEnabled && saved.dkCloudEntrySystemId == pendingEntry
                pendingEnabled == false -> !saved.dkCloudEnabled
                pendingEnabled == true -> saved.dkCloudEnabled
                else -> false
            }
            dkCloudLc = dkCloudLc.dropKeys(
                setOf(GateLoginField.DK_CLOUD_ENABLED, GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID)
            )
            if (!matchesSavedChoice && !fromOwnAction) {
                droppedDkCloudForBinding = true
            }
        }

        val hasConnEdit =
            GateLoginField.CONN_TYPE in dkCloudLc.edits ||
                GateLoginField.CONN_TYPE in dkCloudLc.submitted
        val resultingConnType = if (saved != null) {
            if (hasConnEdit) {
                (dkCloudLc.effectiveValue(GateLoginField.CONN_TYPE) as? String) ?: saved.connType
            } else {
                saved.connType
            }
        } else {
            (dkCloudLc.effectiveValue(GateLoginField.CONN_TYPE) as? String).orEmpty()
        }
        val hasModelEdit =
            GateLoginField.BOARD_MODEL in dkCloudLc.edits ||
                GateLoginField.BOARD_MODEL in dkCloudLc.submitted
        val resultingBoardModel = if (hasModelEdit) {
            dkCloudLc.effectiveValue(GateLoginField.BOARD_MODEL) as? String
        } else {
            saved?.boardModel
        }
        val provisionalState = cur.copy(savedLogin = saved, lifecycle = dkCloudLc)
        val resolvedTargetCaps = provisionalState.resolvedTargetCapabilities
        val effectiveCaps = resolvedTargetCaps ?: saved?.capabilities
        val targetCapsResolved = resolvedTargetCaps != null
        val locked = if (saved != null && effectiveCaps != null) {
            lockedFieldsForLogin(
                login = saved,
                effectiveCaps = effectiveCaps,
                effectiveConnType = resultingConnType,
                effectiveBoardModel = resultingBoardModel,
                targetCapsResolved = targetCapsResolved
            )
        } else {
            buildSet {
                if (resultingBoardModel == null) add(GateLoginField.BOARD_REVISION)
                addAll(hiddenFieldsForConnType(resultingConnType))
            }
        }
        val (afterExternal, droppedKeys) = dkCloudLc.lockFields(locked).consumeDroppedNotice()
        val (consumedLifecycle, droppedLockKeys) = afterExternal.consumeDroppedLockNotice()
        val hasAnyDkCloudEditOrSubmitted =
            GateLoginField.DK_CLOUD_ENABLED in consumedLifecycle.edits ||
                GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID in consumedLifecycle.edits ||
                GateLoginField.DK_CLOUD_ENABLED in consumedLifecycle.submitted ||
                GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID in consumedLifecycle.submitted
        val finalChoiceBase = if (hasAnyDkCloudEditOrSubmitted) {
            nextChoiceBase ?: saved?.let { DkCloudChoiceBase(it.dkCloudEntrySystemId) }
        } else {
            null
        }
        val noticeText = if (fromOwnAction) {
            val droppedSecrets = droppedKeys.intersect(LOGIN_SECRET_FIELDS)
            formatDroppedEditsNotice(
                droppedKeys = droppedSecrets,
                secretKeys = LOGIN_SECRET_FIELDS,
                nonSecretMessage = ""
            )
        } else {
            listOfNotNull(
                formatDroppedEditsNotice(
                    droppedKeys = droppedKeys,
                    secretKeys = LOGIN_SECRET_FIELDS,
                    nonSecretMessage = "Another admin changed some fields; those edits were cleared."
                ),
                if (droppedLockKeys.isNotEmpty()) {
                    "Some edits can no longer be edited and were cleared."
                } else {
                    null
                },
                if (droppedDkCloudForBinding) {
                    "DK Cloud binding changed elsewhere. Review your DK Cloud setting."
                } else {
                    null
                }
            ).joinToString(" ").ifBlank { null }
        }
        val droppedNotice = if (noticeText != null) {
            listOfNotNull(cur.saveMessage?.takeIf { it.isNotBlank() }, noticeText).joinToString(" ")
        } else {
            cur.saveMessage
        }
        val settledKey = cur.copy(savedLogin = saved, lifecycle = consumedLifecycle).targetCapabilitiesKey
        val settledCapsState = cur.targetCapabilitiesState?.takeIf { it.key == settledKey }
        return cur.copy(
            savedLogin = saved,
            lifecycle = consumedLifecycle,
            dkCloudChoiceBase = finalChoiceBase,
            targetCapabilitiesState = settledCapsState,
            saveMessage = droppedNotice
        )
    }

    /** Replaces the saved login baseline through the single [settleLoginDraft] step. */
    fun applyLoadedLogin(login: GateLoginDto, fromOwnAction: Boolean = false) {
        _state.value = settleLoginDraft(
            cur = _state.value,
            newLogin = login,
            fromOwnAction = fromOwnAction
        )
    }

    fun updateRelayHolds(relayHolds: List<RelayHoldDto>) {
        val current = _state.value
        val saved = current.savedLogin ?: return
        _state.value = current.copy(savedLogin = saved.copy(relayHolds = relayHolds))
    }

    /** Records a user edit in the single [EditLifecycleState], dropping hidden/discovery state as needed. */
    fun editField(field: GateLoginField, value: Any?) {
        val cur = _state.value
        if (field == GateLoginField.CONN_TYPE && value is String) {
            if (value == cur.effectiveForm.connType) return
            cancelDiscovery()
            val nextLifecycle = cur.lifecycle
                .edit(field, value)
                .dropKeys(setOf(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID))
            _state.value = settleLoginDraft(
                cur = cur.copy(discovery = DkCloudDiscoveryState()),
                lifecycleInput = nextLifecycle,
                fromOwnAction = true
            )
            return
        }
        if (field in DISCOVERY_INPUT_FIELDS) {
            if (cur.effectiveForm.let { f ->
                    when (field) {
                        GateLoginField.DKS_USER -> value == f.dksUser
                        GateLoginField.DKS_PASSWORD -> value == f.dksPassword
                        GateLoginField.DKS_PHONE -> value == f.dksPhone
                        GateLoginField.MASTER_CODE -> value == f.masterCode
                        else -> false
                    }
                }
            ) {
                return
            }
            cancelDiscovery()
            val nextLifecycle = cur.lifecycle
                .edit(field, value)
                .dropKeys(setOf(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID))
            _state.value = settleLoginDraft(
                cur = cur.copy(discovery = DkCloudDiscoveryState()),
                lifecycleInput = nextLifecycle,
                fromOwnAction = true
            )
            return
        }
        // Choosing the shown value again must not clear capabilities that nothing would request again.
        val profile = cur.effectiveForm
        val unchangedProfileField = when (field) {
            GateLoginField.BOARD_MODEL -> value == profile.boardModel
            GateLoginField.BOARD_REVISION -> value == profile.boardRevision
            GateLoginField.MEM_PLUS -> value == profile.memPlus
            else -> false
        }
        if (unchangedProfileField) return
        if (field == GateLoginField.BOARD_MODEL) {
            var nextLifecycle = cur.lifecycle.edit(field, value)
            if (value == null) {
                nextLifecycle = nextLifecycle.dropKeys(setOf(GateLoginField.BOARD_REVISION))
            }
            _state.value = settleLoginDraft(
                cur = cur,
                lifecycleInput = nextLifecycle,
                fromOwnAction = true
            )
            return
        }
        val nextChoiceBase = if (field == GateLoginField.DK_CLOUD_ENABLED ||
            field == GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID
        ) {
            cur.dkCloudChoiceBase ?: cur.savedLogin?.let { DkCloudChoiceBase(it.dkCloudEntrySystemId) }
        } else {
            cur.dkCloudChoiceBase
        }
        _state.value = settleLoginDraft(
            cur = cur,
            lifecycleInput = cur.lifecycle.edit(field, value),
            fromOwnAction = true,
            nextChoiceBase = nextChoiceBase
        )
    }

    /** Clears all unsaved edits (including plaintext passwords) and cancels in-flight requests on screen exit. */
    fun clearDraft() {
        draftGeneration += 1L
        lastHandledGateEventRevision = 0L
        initializedRevision = false
        loginCollectorJob?.cancel()
        loginCollectorJob = null
        boundGatePhone = null
        boundOwner = null
        pendingSubmissionId = null
        saveJob?.cancel()
        saveJob = null
        cancelDiscovery()
        cancelCaps()
        _state.value = EditGateDkCloudState()
    }

    /**
     * Runs the connection Save (and optional 202 check pull) inside [viewModelScope] so rotation
     * cannot cancel post-save edit acknowledgement. Builds the request strictly from the submitted snapshot.
     */
    fun saveConnection(
        api: DoorkingApi,
        gatePhone: String,
        savedLabel: String,
        onError: ((String?) -> Unit)? = null,
        onMessage: ((String) -> Unit)? = null,
        onCheckStarted: (() -> Unit)? = null,
        onConnTypeChanged: ((connType: String, capabilities: GateCapabilities, boardRevision: String?) -> Unit)? = null
    ) {
        val cur = _state.value
        val savedLogin = cur.savedLogin ?: return
        val targetCaps = cur.resolvedTargetCapabilities ?: return
        if (cur.saving || !cur.lifecycle.canSave) return
        // Only the target connection decides whether a save turns DK Cloud off. The server transports
        // do not: while they load, or without a DK Cloud server, a save must not unbind the gate.
        val supportsDkCloud = targetCaps.supportsDkCloud
        val previousConnType = savedLogin.connType
        loginResource(gatePhone).checkBasedOn(savedLogin.revision)?.let { msg ->
            _state.value = cur.copy(saveError = msg)
            return
        }
        val formForRequest = cur.effectiveForm
        val (submittedState, snapshot) = cur.lifecycle.submit()
        if (
            snapshot.isEmpty() &&
            !(cur.savedEnabled && !supportsDkCloud) &&
            !formForRequest.needsSerialBaudCorrection()
        ) {
            return
        }
        val request = formForRequest.toRequest(
            previousConnType = previousConnType,
            supportsMemPlus = targetCaps.supportsMemPlus,
            supportsDkCloud = supportsDkCloud,
            snapshot = snapshot,
            expectedRevision = savedLogin.revision
        )
        val hadProfileChange =
            request.boardModel != null || request.boardRevision != null || request.memPlus != null
        val hadDkCloudChange =
            request.dkCloudEnabled != null || request.dkCloudEntrySystemId != null
        val profileKeys = snapshot.keys.intersect(PROFILE_FIELDS)
        val remainingKeys = snapshot.keys - profileKeys
        val gen = draftGeneration
        val loginOwner = loginResource(gatePhone)
        val loginGen = loginOwner.currentGeneration
        val saveSubId = ++nextSubmissionId
        pendingSubmissionId = saveSubId
        var lastConnType: String? = previousConnType
        var lastCaps: GateCapabilities? = savedLogin.capabilities
        var lastBoardRevision = savedLogin.boardRevision
        var lastBoardModel = savedLogin.boardModel
        var lastMemPlus = savedLogin.memPlus

        fun emitError(msg: String?) {
            if (draftGeneration != gen) return
            _state.value = _state.value.copy(saveError = msg)
            onError?.invoke(msg)
        }

        fun emitMessage(msg: String) {
            if (draftGeneration != gen) return
            _state.value = _state.value.copy(saveMessage = msg)
            onMessage?.invoke(msg)
        }

        fun propagateIfChanged(reloaded: GateLoginDto, force: Boolean = false) {
            if (draftGeneration != gen) return
            val changed = reloaded.connType != lastConnType ||
                reloaded.capabilities != lastCaps ||
                reloaded.boardRevision != lastBoardRevision ||
                reloaded.boardModel != lastBoardModel ||
                reloaded.memPlus != lastMemPlus
            if (force || changed) {
                lastConnType = reloaded.connType
                lastCaps = reloaded.capabilities
                lastBoardRevision = reloaded.boardRevision
                lastBoardModel = reloaded.boardModel
                lastMemPlus = reloaded.memPlus
                _state.value = _state.value.copy(
                    connTypeChangedEvent = GateConnTypeChangeEvent(
                        connType = reloaded.connType,
                        capabilities = reloaded.capabilities,
                        boardRevision = reloaded.boardRevision
                    )
                )
                onConnTypeChanged?.invoke(reloaded.connType, reloaded.capabilities, reloaded.boardRevision)
            }
        }

        fun adoptAnswer(answer: GateLoginDto?, confirmedKeys: Set<GateLoginField>) {
            val stateNow = _state.value
            if (answer == null) {
                val baseSaved = stateNow.savedLogin
                val confirmedSaved = baseSaved?.let { confirmedLogin(it, request, targetCaps) }
                val adoptedConfirmed = stateNow.lifecycle.saveOk(
                    answer = confirmedSaved?.let(::savedMapFromLogin).orEmpty(),
                    confirmedKeys = confirmedKeys,
                    newRevision = null
                )
                _state.value = settleLoginDraft(
                    cur = stateNow.copy(savedLogin = confirmedSaved),
                    lifecycleInput = adoptedConfirmed,
                    fromOwnAction = true
                )
                return
            }
            val answerMap = savedMapFromLogin(answer)
            val adopted = stateNow.lifecycle.saveOk(
                answer = answerMap,
                confirmedKeys = confirmedKeys,
                newRevision = answer.revision
            )
            if (!loginOwner.isCurrentGeneration(loginGen)) return
            // Reuse pre-request submissionId so a delayed collector still recognises its own echo.
            loginOwner.adoptSaveAnswer(answer, answer.revision, saveSubId, fromOwnAction = true)
            _state.value = settleLoginDraft(
                cur = stateNow.copy(savedLogin = answer),
                lifecycleInput = adopted,
                newLogin = answer.takeIf { !stateNow.lifecycle.saving || confirmedKeys.isEmpty() },
                fromOwnAction = true
            )
        }

        _state.value = cur.copy(lifecycle = submittedState, saving = true, saveError = null)
        onError?.invoke(null)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            try {
                val res = GateResourcesRegistry.forGate(gatePhone).saveLogin(api, request)
                if (draftGeneration != gen || !loginOwner.isCurrentGeneration(loginGen)) return@launch
                if (!res.isSuccessful) {
                    val errMsg = res.parseApiError("Save failed")
                    val curAfterFail = _state.value
                    _state.value = settleLoginDraft(
                        cur = curAfterFail,
                        lifecycleInput = curAfterFail.lifecycle.saveFailed(snapshot.keys)
                    )
                    if (res.code() == 409) {
                        val reloaded = loadLogin(api, gatePhone)
                        if (reloaded != null) propagateIfChanged(reloaded)
                    }
                    emitError(errMsg)
                    return@launch
                }
                val body = res.body()
                val decoded = decodeLoginBody(body)
                val startedCheck = res.code() == 202 ||
                    body?.get("checking")?.jsonPrimitive?.booleanOrNull == true
                if (startedCheck) {
                    val expectedJobId = body?.get("jobId")?.jsonPrimitive?.contentOrNull
                    // adopt 202 answer immediately (ends profile edits), keep unconfirmed edits in submitted.
                    adoptAnswer(decoded, profileKeys)
                    _state.value = _state.value.copy(
                        checking = true,
                        checkStarted = true
                    )
                    emitMessage("Checking the new gate settings with a residents pull…")
                    onCheckStarted?.invoke()
                    val outcome = awaitGateLoginCheck(api, gatePhone, expectedJobId)
                    if (draftGeneration != gen || !loginOwner.isCurrentGeneration(loginGen)) return@launch
                    _state.value = _state.value.copy(checking = false)
                    when (outcome) {
                        is LoginCheckOutcome.Done -> {
                            adoptAnswer(null, remainingKeys)
                            if (hadDkCloudChange) {
                                _state.value = _state.value.copy(discovery = DkCloudDiscoveryState())
                            }
                            emitMessage(savedLabel)
                            val reloaded = loadLogin(api, gatePhone, fromOwnAction = true)
                            if (reloaded != null) propagateIfChanged(reloaded, force = hadDkCloudChange)
                        }

                        is LoginCheckOutcome.Failed -> {
                            val curAfterFail = _state.value
                            _state.value = settleLoginDraft(
                                cur = curAfterFail,
                                lifecycleInput = curAfterFail.lifecycle.saveFailed(remainingKeys)
                            )
                            val detail = outcome.error?.takeIf { it.isNotBlank() }
                            emitError(
                                if (hadProfileChange) {
                                    detail ?: "The check pull failed."
                                } else {
                                    detail?.let { "Not saved: $it" } ?: "Not saved: the check pull failed."
                                }
                            )
                            if (hadProfileChange) {
                                val reloaded = loadLogin(api, gatePhone)
                                if (reloaded != null) propagateIfChanged(reloaded)
                            }
                        }

                        is LoginCheckOutcome.Unknown -> {
                            val curAfterFail = _state.value
                            _state.value = settleLoginDraft(
                                cur = curAfterFail,
                                lifecycleInput = curAfterFail.lifecycle.saveFailed(remainingKeys)
                            )
                            emitMessage("Lost track of the check pull. Reloading current gate settings…")
                            val reloaded = loadLogin(api, gatePhone)
                            if (reloaded != null) propagateIfChanged(reloaded)
                        }
                    }
                } else {
                    // adopt 200 answer immediately as baseline and revision; secrets never enter saved.
                    adoptAnswer(decoded, snapshot.keys)
                    if (hadDkCloudChange) {
                        _state.value = _state.value.copy(discovery = DkCloudDiscoveryState())
                    }
                    emitMessage(savedLabel)
                    if (decoded != null) {
                        propagateIfChanged(decoded, force = hadDkCloudChange)
                    } else {
                        val reloaded = loadLogin(api, gatePhone, fromOwnAction = true)
                        if (reloaded != null) propagateIfChanged(reloaded, force = hadDkCloudChange)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (draftGeneration != gen) return@launch
                val curAfterFail = _state.value
                _state.value = settleLoginDraft(
                    cur = curAfterFail,
                    lifecycleInput = curAfterFail.lifecycle.saveFailed(snapshot.keys)
                )
                emitError(ApiClientFactory.parseErrorMessage(t, "Save failed"))
            } finally {
                if (draftGeneration == gen) {
                    _state.value = _state.value.copy(checking = false, saving = false)
                }
            }
        }
    }

    fun syncTargetCapabilities(api: DoorkingApi, systemFamily: String) {
        val cur = _state.value
        val saved = cur.savedLogin ?: return
        val key = cur.targetCapabilitiesKey ?: return
        if (key == saved.capabilitiesKey()) {
            capsSeq += 1L
            capsJob?.cancel()
            capsJob = null
            if (cur.targetCapabilitiesState != null) {
                _state.value = settleLoginDraft(cur.copy(targetCapabilitiesState = null))
            }
            return
        }
        val currentSeq = ++capsSeq
        capsJob?.cancel()
        _state.value = cur.copy(targetCapabilitiesState = TargetCapabilitiesState.Loading(key))
        capsJob = viewModelScope.launch {
            runCatchingNonFatal {
                api.getGateCapabilities(
                    systemFamily = systemFamily,
                    connType = key.connType,
                    boardModel = key.boardModel,
                    boardRevision = key.boardRevision,
                    memPlus = key.memPlus
                )
            }
                .onSuccess { reply ->
                    if (currentSeq != capsSeq || _state.value.targetCapabilitiesKey != key) return@launch
                    _state.value = settleLoginDraft(
                        cur = _state.value.copy(
                            targetCapabilitiesState = TargetCapabilitiesState.Ready(key, reply.capabilities)
                        )
                    )
                }
                .onFailure { err ->
                    if (currentSeq != capsSeq || _state.value.targetCapabilitiesKey != key) return@launch
                    _state.value = _state.value.copy(
                        targetCapabilitiesState = TargetCapabilitiesState.Failed(
                            key,
                            ApiClientFactory.parseErrorMessage(
                                err,
                                "Could not load capabilities for this connection type."
                            )
                        )
                    )
                }
        }
    }

    fun setEnabled(enabled: Boolean) {
        val current = _state.value
        if (current.enabled == enabled) return
        val nextChoiceBase = current.dkCloudChoiceBase
            ?: current.savedLogin?.let { DkCloudChoiceBase(it.dkCloudEntrySystemId) }
        if (!enabled) {
            cancelDiscovery()
            _state.value = settleLoginDraft(
                cur = current.copy(discovery = DkCloudDiscoveryState()),
                lifecycleInput = current.lifecycle
                    .edit(GateLoginField.DK_CLOUD_ENABLED, false)
                    .dropKeys(setOf(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID)),
                fromOwnAction = true,
                nextChoiceBase = nextChoiceBase
            )
        } else {
            _state.value = settleLoginDraft(
                cur = current,
                lifecycleInput = current.lifecycle.edit(GateLoginField.DK_CLOUD_ENABLED, true),
                fromOwnAction = true,
                nextChoiceBase = nextChoiceBase
            )
        }
    }

    fun selectSystem(id: String?) {
        val current = _state.value
        val nextChoiceBase = current.dkCloudChoiceBase
            ?: current.savedLogin?.let { DkCloudChoiceBase(it.dkCloudEntrySystemId) }
        _state.value = settleLoginDraft(
            cur = current.copy(discovery = current.discovery.copy(selectedSystemId = id)),
            lifecycleInput = current.lifecycle.edit(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID, id),
            fromOwnAction = true,
            nextChoiceBase = nextChoiceBase
        )
    }

    fun discover(api: DoorkingApi, gatePhone: String, dksUserOverride: String?, dksPasswordOverride: String?) {
        val currentSeq = ++discoverSeq
        discoverJob?.cancel()
        _state.value = _state.value.copy(discovery = DkCloudDiscoveryState(busy = true))
        discoverJob = viewModelScope.launch {
            runCatchingNonFatal {
                api.discoverEditGateDkCloudSystems(
                    gatePhone,
                    DkCloudDiscoverEditRequest(dksUser = dksUserOverride, dksPassword = dksPasswordOverride)
                )
            }
                .onSuccess { reply ->
                    if (currentSeq != discoverSeq) return@launch
                    val preselected = preselectMatchedDkCloudSystem(reply.systems)
                    val cur = _state.value
                    val nextChoiceBase = if (preselected != null) {
                        cur.dkCloudChoiceBase ?: cur.savedLogin?.let { DkCloudChoiceBase(it.dkCloudEntrySystemId) }
                    } else {
                        cur.dkCloudChoiceBase
                    }
                    _state.value = settleLoginDraft(
                        cur = cur.copy(
                            discovery = DkCloudDiscoveryState(
                                searched = true,
                                systems = reply.systems,
                                selectedSystemId = preselected
                            )
                        ),
                        lifecycleInput = if (preselected != null) {
                            cur.lifecycle.edit(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID, preselected)
                        } else {
                            cur.lifecycle
                        },
                        fromOwnAction = true,
                        nextChoiceBase = nextChoiceBase
                    )
                }
                .onFailure { err ->
                    if (currentSeq != discoverSeq) return@launch
                    _state.value = _state.value.copy(
                        discovery = DkCloudDiscoveryState(
                            error = ApiClientFactory.parseErrorMessage(err, "Could not find DK Cloud systems.")
                        )
                    )
                }
        }
    }

    private fun cancelDiscovery() {
        discoverSeq += 1L
        discoverJob?.cancel()
        discoverJob = null
    }

    private fun cancelCaps() {
        capsSeq += 1L
        capsJob?.cancel()
        capsJob = null
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onRefreshAfterConflict: suspend () -> GateLoginDto?,
    onRetryLoginReload: suspend () -> Unit,
    onRelayHoldsChanged: (List<RelayHoldDto>) -> Unit,
    dkCloudVm: EditGateDkCloudViewModel = viewModel(key = "dk_cloud_edit_$gatePhone")
) {
    val dkCloudState by dkCloudVm.state.collectAsStateWithLifecycle()
    val form = dkCloudState.effectiveForm
    val busy = dkCloudState.saving
    val checking = dkCloudState.checking
    val relayHolds = login?.relayHolds.orEmpty()
    var confirmRemoveHold by remember(gatePhone) { mutableStateOf<RelayHoldDto?>(null) }
    var removingHoldRelay by remember(gatePhone) { mutableStateOf<Int?>(null) }
    val effectiveFamily = login?.systemFamily ?: GateSystemFamilies.SERIES30
    val loginCaps = login?.capabilities ?: GateCapabilities.EMPTY_RESTRICTED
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
    val activeCapsKey = dkCloudState.targetCapabilitiesKey
    val hasCapsResultForKey = activeCapsKey != null && (
        activeCapsKey == login?.capabilitiesKey() ||
            dkCloudState.targetCapabilitiesState?.key == activeCapsKey
        )
    LaunchedEffect(activeCapsKey, hasCapsResultForKey, dkCloudState.savedLogin) {
        if (dkCloudState.savedLogin != null && activeCapsKey != null && !hasCapsResultForKey) {
            dkCloudVm.syncTargetCapabilities(
                api = api,
                systemFamily = activeCapsKey.systemFamily
            )
        }
    }
    val resolvedTargetCaps = dkCloudState.resolvedTargetCapabilities
    val targetCapsResolved = resolvedTargetCaps != null
    val targetCaps = resolvedTargetCaps ?: loginCaps
    val allowedBauds = remember(targetCaps.serialBauds) { targetCaps.serialBauds }
    val targetSupportsDkCloud = targetCapsResolved && targetCaps.supportsDkCloud
    val dkCloudAvailable = transports?.cloudWebEnabled == true && targetSupportsDkCloud
    // A saved binding or a pending choice stays visible even when the server offers no DK Cloud.
    val showDkCloud = (transports?.cloudWebEnabled == true && (loginCaps.supportsDkCloud || targetSupportsDkCloud)) ||
        dkCloudState.savedEnabled || dkCloudState.enabled
    val canEnableDkCloud = dkCloudAvailable || (dkCloudState.savedEnabled && targetSupportsDkCloud)
    val hasUnsavedDksPhone = form.dksPhone.trim() != login?.dksPhone.orEmpty().trim()
    val hasUnsavedMasterCode = form.masterCode.trim().isNotEmpty()
    val hasUnsavedSearchInputs = hasUnsavedDksPhone || hasUnsavedMasterCode
    val canFindDkCloud = dkCloudAvailable && !hasUnsavedSearchInputs
    val leavingDkCloudConn = targetCapsResolved &&
        (dkCloudState.savedEnabled || dkCloudState.enabled) &&
        !targetSupportsDkCloud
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

    // An unknown connection type is shown read-only so it is never overwritten.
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
        onSelect = { next -> dkCloudVm.editField(GateLoginField.CONN_TYPE, next) },
        enabled = !busy && login != null,
        options = connOptions,
        modifier = Modifier.fillMaxWidth()
    )
    when (form.connType) {
        GateConnTypes.NETWORK_TCP -> NetworkTargetFields(
            host = form.netHost,
            onHostChange = { next -> dkCloudVm.editField(GateLoginField.NET_HOST, next) },
            port = form.netPort,
            onPortChange = { next -> dkCloudVm.editField(GateLoginField.NET_PORT, next) },
            allowedPorts = transports?.allowedPorts.orEmpty(),
            enabled = !busy
        )

        GateConnTypes.RS232 -> SerialTargetFields(
            device = form.serialDevice,
            onDeviceChange = { next -> dkCloudVm.editField(GateLoginField.SERIAL_DEVICE, next) },
            baud = form.serialBaud,
            onBaudChange = { next -> dkCloudVm.editField(GateLoginField.SERIAL_BAUD, next) },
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
                onSelect = { next -> dkCloudVm.editField(GateLoginField.BRIDGE_DEVICE, next) },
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
                        dkCloudVm.editField(GateLoginField.SERIAL_BAUD, nextBaud)
                    }
                },
                enabled = !busy && login != null && allowedBauds.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            )
        }

        else -> {
            TextField(
                value = form.dksUser,
                onValueChange = { next -> dkCloudVm.editField(GateLoginField.DKS_USER, next) },
                label = { Text("DKS user") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            PasswordOutlinedField(
                value = form.dksPassword,
                onValueChange = { next -> dkCloudVm.editField(GateLoginField.DKS_PASSWORD, next) },
                label = if (form.dksPasswordSaved) "DKS password (blank keeps saved)" else "DKS password",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            )
            DksSystemPhoneField(
                value = form.dksPhone,
                onValueChange = { next -> dkCloudVm.editField(GateLoginField.DKS_PHONE, next) },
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
        supportsMemPlus = targetCaps.supportsMemPlus,
        enabled = !busy && login != null,
        onBoardModelChange = { nextModel -> dkCloudVm.editField(GateLoginField.BOARD_MODEL, nextModel) },
        onBoardRevisionChange = { nextRev -> dkCloudVm.editField(GateLoginField.BOARD_REVISION, nextRev) },
        onMemPlusChange = { nextMem -> dkCloudVm.editField(GateLoginField.MEM_PLUS, nextMem) },
        modifier = Modifier.fillMaxWidth()
    )

    if (showDkCloud) {
        DkCloudEntrySystemSection(
            enabled = dkCloudState.enabled,
            canEnable = canEnableDkCloud,
            canFind = canFindDkCloud,
            busy = busy,
            discovery = dkCloudState.discovery,
            selectedSystemId = dkCloudState.visibleEntrySystemId,
            leavingSupportedNote = when {
                leavingDkCloudConn -> "Switching to this connection type turns DK Cloud off when you save."

                dkCloudState.enabled && hasUnsavedSearchInputs ->
                    "Save the DKS System Phone or master code before finding DK Cloud systems."

                else -> null
            },
            onEnabledChange = dkCloudVm::setEnabled,
            onFind = {
                val userOverride = form.dksUser.trim().takeIf { it.isNotEmpty() && it != login?.dksUser }
                val passOverride = form.dksPassword.takeIf { it.isNotEmpty() }
                dkCloudVm.discover(
                    api = api,
                    gatePhone = gatePhone,
                    dksUserOverride = userOverride,
                    dksPasswordOverride = passOverride
                )
            },
            onSelectSystem = dkCloudVm::selectSystem
        )
    }

    if (!form.isClient) {
        PasswordOutlinedField(
            value = form.masterCode,
            onValueChange = { next -> dkCloudVm.editField(GateLoginField.MASTER_CODE, next) },
            label = "Master code (4 digits, blank keeps saved)",
            digitsOnly = true,
            maxLength = 4,
            showVisibilityToggle = false,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (dkCloudState.targetCapabilitiesLoading) {
        Text(
            text = "Checking capabilities for this connection type…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    dkCloudState.targetCapabilitiesError?.let { capsError ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = capsError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                enabled = !busy && login != null,
                onClick = {
                    dkCloudVm.syncTargetCapabilities(
                        api = api,
                        systemFamily = effectiveFamily
                    )
                }
            ) { Text("Retry") }
        }
    }

    if (checking) {
        Text(
            text = "Checking the new settings with a residents pull. They are saved when the pull succeeds.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    dkCloudState.loginReloadError?.let { reloadErr ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = reloadErr,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                enabled = !busy,
                onClick = { mutationScope.launch { onRetryLoginReload() } }
            ) { Text("Retry") }
        }
    }

    if (canSaveConnection) {
        val validationMsg = form.validationError(targetCaps, targetSupportsDkCloud)
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && login != null &&
                targetCapsResolved &&
                dkCloudState.hasPendingConnectionSave &&
                validationMsg == null,
            onClick = {
                dkCloudVm.saveConnection(
                    api = api,
                    gatePhone = gatePhone,
                    savedLabel = savedLabel
                )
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

private sealed interface LoginCheckOutcome {
    data object Done : LoginCheckOutcome
    data class Failed(val error: String?) : LoginCheckOutcome
    data object Unknown : LoginCheckOutcome
}

private fun decodeLoginBody(body: JsonObject?): GateLoginDto? {
    body ?: return null
    return runCatchingNonFatal {
        ApiClientFactory.json.decodeFromJsonElement(GateLoginDto.serializer(), body)
    }.getOrNull()
}

private suspend fun awaitGateLoginCheck(
    api: DoorkingApi,
    gatePhone: String,
    expectedJobId: String?
): LoginCheckOutcome {
    var errors = 0
    repeat(GATE_LOGIN_CHECK_MAX_POLLS) {
        val job = safeSystemCall { api.getJob(gatePhone) }
        if (job == null) {
            if (++errors >= 5) return LoginCheckOutcome.Unknown
        } else {
            errors = 0
            if (job.state == "idle") return LoginCheckOutcome.Unknown
            if (expectedJobId != null && job.id != expectedJobId) return LoginCheckOutcome.Unknown
            if (job.state == "done") return LoginCheckOutcome.Done
            if (job.state == "failed" || job.state == "error") return LoginCheckOutcome.Failed(job.error)
        }
        delay(2_000L)
    }
    return LoginCheckOutcome.Unknown
}

private const val GATE_LOGIN_CHECK_MAX_POLLS = 300
