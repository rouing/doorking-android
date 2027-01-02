package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.GateTrackerDto
import com.doorking.gate.core.network.SERIES1812_RELAY_COUNT
import com.doorking.gate.core.network.SettingDormancyContext
import com.doorking.gate.core.network.SettingsReply
import com.doorking.gate.core.network.SettingsSaveReply
import com.doorking.gate.core.network.collectSettingDormancyNotes
import com.doorking.gate.core.network.relayNameMaxLength
import com.doorking.gate.core.network.settingDormancy
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.DormantValuesNote
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.HelpIconButton
import com.doorking.gate.core.ui.components.MonthDayPickerField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.TimePickerField
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val DEVICE_ASSOC_KEY = "devices"

internal fun scheduleRowStatusPill(
    dirty: Boolean,
    pending: Boolean,
    active: Boolean,
    hasAnyData: Boolean
): Pair<String, PillTone> = when {
    dirty -> "Unsaved" to PillTone.PRIMARY
    pending -> "Not sent" to PillTone.SUCCESS
    active -> "Active" to PillTone.SUCCESS
    hasAnyData -> "Stored, not in use" to PillTone.NEUTRAL
    else -> "Unused" to PillTone.NEUTRAL
}

/** Command-relay settings locked while a Tracker drives relay 1 or 2; relay elevators stay editable (web/API parity). */
private fun trackerLockedRelayKeys(tracker: GateTrackerDto?): Set<String> = trackerCommandRelays(tracker)
    .flatMap { relay ->
        listOf(
            "relay${relay}Time",
            "relay${relay}ToneMomentary",
            "relay${relay}ToneHold",
            "relay${relay}ToneRelease",
            "relay${relay}ToneHold1Hr",
            "relay${relay}EntryCodeRangeFrom",
            "relay${relay}EntryCodeRangeTo"
        )
    }.toSet()

private const val EDITS_CLEARED_NOTICE = "Some edits can no longer be edited and were cleared."

/**
 * Single lock function for board settings.
 * Locks schema-noneditable fields and fields hidden by capabilities or preferences.
 * Setting-to-setting dependencies (facility codes, APB fields) are NOT locked: instead,
 * the UI keeps any dependent field with an unsaved edit visible.
 */
internal fun lockedKeysForBoardSettings(
    fields: List<GateSettingRowDto>,
    capabilities: GateCapabilities?,
    elevatorsEnabled: Boolean?,
    tracker: GateTrackerDto? = null,
    availableRelays: Set<Int>? = null,
    elevatorRelays: Set<Int>? = availableRelays
): Set<String> {
    val trackerLocked = trackerLockedRelayKeys(tracker)
    return fields.filter { field ->
        if (!field.editable) return@filter true
        if (field.key in trackerLocked) return@filter true
        val holdOpenRelay = HOLD_OPEN_RELAY_KEY_REGEX.matchEntire(field.key)?.groupValues?.get(1)?.toIntOrNull()
        if (availableRelays != null && holdOpenRelay != null && holdOpenRelay !in availableRelays) {
            return@filter true
        }
        val elevatorRelay = RELAY_ELEVATOR_KEY_REGEX.matchEntire(field.key)?.groupValues?.get(1)?.toIntOrNull()
        if (elevatorRelays != null && elevatorRelay != null && elevatorRelay !in elevatorRelays) {
            return@filter true
        }
        if (capabilities == null) return@filter false
        if (!capabilities.supportsRequirement(field.requires)) return@filter true
        when (field.group) {
            BoardSection.SECURITY.group -> !capabilities.supportsSecurityLevels

            BoardSection.APB.group -> !capabilities.supportsApb

            BoardSection.ELEVATOR_REF.group, BoardSection.RELAY_ELEVATOR.group ->
                elevatorsEnabled == false || !capabilities.supportsElevators

            else -> false
        }
    }.map { it.key }.toSet()
}

/** Holds [EditLifecycleState] and authoritative server state for board settings, relay names, and devices. */
internal data class BoardSettingsDraftState(
    val settings: EditLifecycleState<String, String> = EditLifecycleState(),
    val relayNames: EditLifecycleState<Int, String> = EditLifecycleState(),
    val devices: EditLifecycleState<String, List<DeviceRangeFormState>> = EditLifecycleState(),
    val deviceListVersion: Long = 0L,
    val deviceListVersionIsExternal: Boolean = false,
    val fields: List<GateSettingRowDto> = emptyList(),
    val boardInfo: BoardInfoDto? = null,
    val replySystemFamily: String? = null,
    val loadedRelayLabels: Map<String, String> = emptyMap(),
    val prefsRevision: String? = null,
    val elevatorsEnabled: Boolean? = null,
    val tracker: GateTrackerDto? = null,
    val replyOpenableRelays: List<Int>? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadError: String? = null,
    val saveError: String? = null,
    val saveMessage: String? = null,
    val savedToWorkingCopySeq: Long = 0L,
    val reloadGateSeq: Long = 0L,
    val hasLoadedOnce: Boolean = false
) {
    /** Relay names and device associations share `PUT /prefs` and its revision. */
    val prefsSaving: Boolean get() = relayNames.saving || devices.saving

    /** Writes require a real loaded baseline and revision from the same server answer. */
    val hasSettingsBaseline: Boolean get() = settings.revision != null && fields.isNotEmpty()
    val hasPrefsBaseline: Boolean get() = prefsRevision != null
}

internal class BoardSettingsDraftViewModel : ViewModel() {
    private val _state = MutableStateFlow(BoardSettingsDraftState())
    val state: StateFlow<BoardSettingsDraftState> = _state.asStateFlow()

    private var draftGeneration = 0L
    private var boundGatePhone: String? = null
    private var boundResources: GateResources? = null
    private var boundNamedRelays: List<Int> = emptyList()
    private var boundCapabilities: GateCapabilities? = null
    private var settingsCollectorJob: kotlinx.coroutines.Job? = null
    private var prefsCollectorJob: kotlinx.coroutines.Job? = null
    private var lastSettingsSeq = -1L
    private var lastPrefsSeq = -1L
    private var nextSubmissionId = 0L
    private var pendingSettingsSubmissionId: Long? = null
    private var pendingPrefsSubmissionId: Long? = null

    private fun lockedKeysFor(
        fields: List<GateSettingRowDto>,
        elevatorsEnabled: Boolean?,
        replyOpenableRelays: List<Int>?,
        tracker: GateTrackerDto?
    ): Set<String> {
        val relays = boundCapabilities?.let { boardRelaysFor(replyOpenableRelays, tracker, it) }
        return lockedKeysForBoardSettings(
            fields = fields,
            capabilities = boundCapabilities,
            elevatorsEnabled = elevatorsEnabled,
            tracker = if (relays != null) relays.tracker else tracker,
            availableRelays = relays?.openable?.toSet(),
            elevatorRelays = relays?.elevator?.toSet()
        )
    }

    /** Consumes the lock notice and restores hidden relays; true when any edit was cleared or changed. */
    private fun settleLocksAndHiddenRelays(
        settings: EditLifecycleState<String, String>,
        replyOpenableRelays: List<Int>?,
        tracker: GateTrackerDto?
    ): Pair<EditLifecycleState<String, String>, Boolean> {
        val (unlocked, droppedLock) = settings.consumeDroppedLockNotice()
        val relays = boundCapabilities?.let { boardRelaysFor(replyOpenableRelays, tracker, it).openable.toSet() }
            ?: return unlocked to droppedLock.isNotEmpty()
        val (reconciled, restored) = reconcileHiddenRelayEdits(unlocked, relays)
        return reconciled to (droppedLock.isNotEmpty() || restored)
    }

    /** Continuously observes owner `/settings` and `/prefs` snapshots. */
    fun bindGate(gatePhone: String, allNamedRelays: List<Int>, capabilities: GateCapabilities? = null) {
        boundNamedRelays = allNamedRelays
        val lockInputsChanged = capabilities != boundCapabilities
        boundCapabilities = capabilities
        if (lockInputsChanged && _state.value.fields.isNotEmpty()) {
            val cur = _state.value
            val locked = lockedKeysFor(
                fields = cur.fields,
                elevatorsEnabled = cur.elevatorsEnabled,
                replyOpenableRelays = cur.replyOpenableRelays,
                tracker = cur.tracker
            )
            val (reconciled, cleared) = settleLocksAndHiddenRelays(
                cur.settings.lockFields(locked),
                cur.replyOpenableRelays,
                cur.tracker
            )
            _state.value = cur.copy(
                settings = reconciled,
                saveMessage = if (cleared) EDITS_CLEARED_NOTICE else cur.saveMessage
            )
        }
        val resources = GateResourcesRegistry.forGate(gatePhone)
        if (boundGatePhone == gatePhone && boundResources === resources &&
            settingsCollectorJob?.isActive == true && prefsCollectorJob?.isActive == true
        ) {
            return
        }
        settingsCollectorJob?.cancel()
        prefsCollectorJob?.cancel()
        boundGatePhone = gatePhone
        boundResources = resources
        lastSettingsSeq = -1L
        lastPrefsSeq = -1L
        pendingSettingsSubmissionId = null
        pendingPrefsSubmissionId = null
        settingsCollectorJob = viewModelScope.launch {
            resources.settings.state.collect { snap ->
                val data = snap.data ?: return@collect
                if (snap.seq == lastSettingsSeq) return@collect
                lastSettingsSeq = snap.seq
                val origin = snap.origin
                if (origin is SnapshotOrigin.Save && origin.submissionId != null &&
                    origin.submissionId == pendingSettingsSubmissionId
                ) {
                    pendingSettingsSubmissionId = null
                    // Keep schema/values in sync with the owner's merged snapshot after our own save.
                    _state.value = _state.value.copy(
                        fields = data.fields,
                        boardInfo = data.boardInfo,
                        replySystemFamily = data.systemFamily,
                        replyOpenableRelays = data.openableRelays
                    )
                    return@collect
                }
                applyExternalSettingsSnapshot(data)
            }
        }
        prefsCollectorJob = viewModelScope.launch {
            resources.prefs.state.collect { snap ->
                if (snap.data == null || snap.seq == lastPrefsSeq) return@collect
                lastPrefsSeq = snap.seq
                val origin = snap.origin
                if (origin is SnapshotOrigin.Save && origin.submissionId != null &&
                    origin.submissionId == pendingPrefsSubmissionId
                ) {
                    pendingPrefsSubmissionId = null
                    return@collect
                }
                applyExternalPrefsSnapshot(snap.data, boundNamedRelays)
            }
        }
    }

    private fun adoptCurrentOwnerSnapshots(resources: GateResources, allNamedRelays: List<Int>) {
        val prefsSnap = resources.prefs.state.value
        val prefsData = prefsSnap.data
        if (prefsData != null && prefsSnap.seq != lastPrefsSeq) {
            lastPrefsSeq = prefsSnap.seq
            val origin = prefsSnap.origin
            if (origin is SnapshotOrigin.Save && origin.submissionId != null &&
                origin.submissionId == pendingPrefsSubmissionId
            ) {
                pendingPrefsSubmissionId = null
            } else {
                applyExternalPrefsSnapshot(prefsData, allNamedRelays)
            }
        }
        val settingsSnap = resources.settings.state.value
        val settingsData = settingsSnap.data
        if (settingsData != null && settingsSnap.seq != lastSettingsSeq) {
            lastSettingsSeq = settingsSnap.seq
            val origin = settingsSnap.origin
            if (origin is SnapshotOrigin.Save && origin.submissionId != null &&
                origin.submissionId == pendingSettingsSubmissionId
            ) {
                pendingSettingsSubmissionId = null
                _state.value = _state.value.copy(
                    fields = settingsData.fields,
                    boardInfo = settingsData.boardInfo,
                    replySystemFamily = settingsData.systemFamily,
                    replyOpenableRelays = settingsData.openableRelays
                )
            } else {
                applyExternalSettingsSnapshot(settingsData)
            }
        }
    }

    private fun applyExternalSettingsSnapshot(loadedSettings: SettingsReply) {
        val cur = _state.value
        val secretKeys = loadedSettings.fields.filter { it.secret }.map { it.key }.toSet()
        val savedSettings = loadedSettings.fields
            .filterNot { it.secret }
            .associate { it.key to it.value }
        val latestPrefs = boundResources?.prefs?.state?.value?.data
        val nextTracker = latestPrefs?.tracker ?: cur.tracker
        val openableRelays = loadedSettings.openableRelays
        val lockedKeys = lockedKeysFor(
            fields = loadedSettings.fields,
            elevatorsEnabled = latestPrefs?.let { it.features?.elevators != false } ?: cur.elevatorsEnabled,
            replyOpenableRelays = openableRelays,
            tracker = nextTracker
        )
        val (afterExternal, dropped) = cur.settings.reloaded(
            newSaved = savedSettings,
            newLockedKeys = lockedKeys,
            newRevision = loadedSettings.revision,
            newSecretKeys = secretKeys
        ).consumeDroppedNotice()
        val (reconciled, cleared) = settleLocksAndHiddenRelays(afterExternal, openableRelays, nextTracker)
        val notice = listOfNotNull(
            formatDroppedEditsNotice(
                droppedKeys = dropped,
                secretKeys = secretKeys,
                nonSecretMessage = "Another admin changed some settings; those edits were cleared."
            ),
            if (cleared) EDITS_CLEARED_NOTICE else null
        ).joinToString(" ").ifBlank { null }
        _state.value = cur.copy(
            fields = loadedSettings.fields,
            boardInfo = loadedSettings.boardInfo,
            replySystemFamily = loadedSettings.systemFamily,
            replyOpenableRelays = openableRelays,
            settings = reconciled,
            hasLoadedOnce = true,
            saveMessage = notice ?: cur.saveMessage
        )
    }

    private fun applyExternalPrefsSnapshot(loadedPrefs: GatePrefsDto, allNamedRelays: List<Int>) {
        val cur = _state.value
        adoptPrefs(
            loadedPrefs = loadedPrefs,
            allNamedRelays = allNamedRelays,
            currentRelays = cur.relayNames,
            currentDevices = cur.devices
        ).let { (relays, devices, labels, elevators, tracker) ->
            val (rConsumed, rDropped) = relays.consumeDroppedNotice()
            val (dConsumed, dDropped) = devices.consumeDroppedNotice()
            val notice = if (rDropped.isNotEmpty() || dDropped.isNotEmpty()) {
                "Another admin changed some preferences; those edits were cleared."
            } else {
                cur.saveMessage
            }
            val locked = if (cur.fields.isNotEmpty()) {
                lockedKeysFor(cur.fields, elevators, cur.replyOpenableRelays, tracker)
            } else {
                cur.settings.lockedKeys
            }
            val (sAfterExt, sDropped) = cur.settings.lockFields(locked).consumeDroppedNotice()
            val (sConsumed, cleared) = settleLocksAndHiddenRelays(sAfterExt, cur.replyOpenableRelays, tracker)
            val settingsNotice = listOfNotNull(
                formatDroppedEditsNotice(
                    droppedKeys = sDropped,
                    secretKeys = sConsumed.secretKeys,
                    nonSecretMessage = "Another admin changed some settings; those edits were cleared."
                ),
                if (cleared) EDITS_CLEARED_NOTICE else null
            ).joinToString(" ").ifBlank { null }
            _state.value = cur
                .copy(
                    settings = sConsumed,
                    relayNames = rConsumed,
                    loadedRelayLabels = labels,
                    prefsRevision = loadedPrefs.revision,
                    elevatorsEnabled = elevators,
                    tracker = tracker,
                    hasLoadedOnce = true,
                    saveMessage = settingsNotice ?: notice
                )
                .withDevices(dConsumed, external = true, forceBump = dDropped.isNotEmpty())
        }
    }

    override fun onCleared() {
        settingsCollectorJob?.cancel()
        prefsCollectorJob?.cancel()
        super.onCleared()
    }

    fun updateSettings(transform: (EditLifecycleState<String, String>) -> EditLifecycleState<String, String>) {
        _state.value = _state.value.copy(settings = transform(_state.value.settings))
    }

    fun updateRelayNames(transform: (EditLifecycleState<Int, String>) -> EditLifecycleState<Int, String>) {
        _state.value = _state.value.copy(relayNames = transform(_state.value.relayNames))
    }

    /** Applies a transform directly against the CURRENT effective value of [key] in one step. */
    fun editField(key: String, defaultValue: String, transform: (current: String) -> String) {
        val cur = _state.value
        if (key in cur.settings.lockedKeys) return
        val currentVal = cur.settings.effectiveValue(key) ?: defaultValue
        val nextVal = transform(currentVal)
        _state.value = cur.copy(settings = cur.settings.edit(key, nextVal))
    }

    /** Sets bit [index] to [on] on the CURRENT effective bitstring of [key]. */
    fun setFieldBit(key: String, defaultValue: String, index: Int, length: Int, on: Boolean) {
        editField(key, defaultValue) { current ->
            if (SECURITY_RELAYS_KEY_REGEX.matches(key) && !isBinaryMask(current)) {
                current
            } else {
                setBitString(current, index, length, on)
            }
        }
    }

    /** Starts an unrecognized stored value over; does nothing once the CURRENT value is readable. */
    fun replaceRawField(key: String, defaultValue: String, replacement: String) {
        editField(key, defaultValue) { current -> if (current.startsWith("? (")) replacement else current }
    }

    /** Adds or removes [relay] on the CURRENT effective CSV relay list of [key]. */
    fun setRelayInCsv(key: String, defaultValue: String, relay: Int, on: Boolean, maxCount: Int = MAX_APB_RELAYS) {
        editField(key, defaultValue) { current ->
            if (current.startsWith("? (")) return@editField current
            val relays = parseApbRelays(current).toMutableSet()
            if (on) {
                if (relays.size < maxCount) relays.add(relay)
            } else {
                relays.remove(relay)
            }
            relays.sorted().joinToString(",")
        }
    }

    /** Sets one Re-Sync slot on the CURRENT effective list of [key]; an unrecognized list is left as stored. */
    fun setResyncSlot(key: String, defaultValue: String, index: Int, device: String) {
        editField(key, defaultValue) { current ->
            val slots = parseResyncSlots(current) ?: return@editField current
            formatResyncSlots(slots.toMutableList().apply { set(index, device) })
        }
    }

    fun updateDevices(next: List<DeviceRangeFormState>) {
        val cur = _state.value
        _state.value = cur.copy(
            devices = cur.devices.edit(DEVICE_ASSOC_KEY, next),
            deviceListVersion = cur.deviceListVersion + 1L,
            deviceListVersionIsExternal = false
        )
    }

    fun addDevice(range: DeviceRangeFormState = DeviceRangeFormState()) {
        val cur = _state.value
        val list = cur.devices.effectiveValue(DEVICE_ASSOC_KEY).orEmpty()
        if (list.size >= MAX_DEVICE_ASSOCIATIONS) return
        _state.value = cur.copy(devices = cur.devices.edit(DEVICE_ASSOC_KEY, list + range))
    }

    /**
     * Replaces row [index] only when [listVersion] matches the current effective list version.
     * Typing never bumps [BoardSettingsDraftState.deviceListVersion], so rapid events on the
     * same frame all apply cleanly to the intended row.
     */
    fun replaceDevice(listVersion: Long, index: Int, updated: DeviceRangeFormState) {
        val cur = _state.value
        val list = cur.devices.effectiveValue(DEVICE_ASSOC_KEY).orEmpty()
        if (listVersion != cur.deviceListVersion || index !in list.indices) {
            if (listVersion != cur.deviceListVersion && cur.deviceListVersionIsExternal) {
                _state.value = cur.copy(saveMessage = "Changed by another administrator.")
            }
            return
        }
        val next = list.toMutableList().apply { set(index, updated) }
        _state.value = cur.copy(devices = cur.devices.edit(DEVICE_ASSOC_KEY, next))
    }

    /**
     * Removes row [index] only when [listVersion] matches the current effective list version.
     * Bumps the version afterward (not external) so a double-tap removes only one row silently.
     */
    fun removeDevice(listVersion: Long, index: Int) {
        val cur = _state.value
        val list = cur.devices.effectiveValue(DEVICE_ASSOC_KEY).orEmpty()
        if (listVersion != cur.deviceListVersion || index !in list.indices) {
            if (listVersion != cur.deviceListVersion && cur.deviceListVersionIsExternal) {
                _state.value = cur.copy(saveMessage = "Changed by another administrator.")
            }
            return
        }
        val next = list.toMutableList().apply { removeAt(index) }
        _state.value = cur.copy(
            devices = cur.devices.edit(DEVICE_ASSOC_KEY, next),
            deviceListVersion = cur.deviceListVersion + 1L,
            deviceListVersionIsExternal = false
        )
    }

    fun consumeSaveMessage() {
        _state.value = _state.value.copy(saveMessage = null)
    }

    fun clearSaveError() {
        _state.value = _state.value.copy(saveError = null)
    }

    private fun BoardSettingsDraftState.withDevices(
        nextDevices: EditLifecycleState<String, List<DeviceRangeFormState>>,
        external: Boolean = false,
        forceBump: Boolean = false
    ): BoardSettingsDraftState {
        val changed = forceBump ||
            nextDevices.effectiveValue(DEVICE_ASSOC_KEY) != devices.effectiveValue(DEVICE_ASSOC_KEY)
        return copy(
            devices = nextDevices,
            deviceListVersion = if (changed) deviceListVersion + 1L else deviceListVersion,
            deviceListVersionIsExternal = if (changed) external else deviceListVersionIsExternal
        )
    }

    fun discardDraft() {
        val cur = _state.value
        _state.value = cur
            .copy(
                settings = cur.settings.dropKeys(cur.settings.edits.keys),
                relayNames = cur.relayNames.dropKeys(cur.relayNames.edits.keys),
                saveError = null
            )
            .withDevices(cur.devices.dropKeys(setOf(DEVICE_ASSOC_KEY)), external = false)
    }

    fun clearDraft() {
        draftGeneration += 1L
        settingsCollectorJob?.cancel()
        prefsCollectorJob?.cancel()
        settingsCollectorJob = null
        prefsCollectorJob = null
        boundGatePhone = null
        boundResources = null
        pendingSettingsSubmissionId = null
        pendingPrefsSubmissionId = null
        _state.value = BoardSettingsDraftState()
    }

    /** Single ordered reload path for both `/settings` and `/prefs`. */
    suspend fun load(api: DoorkingApi, gatePhone: String, allNamedRelays: List<Int>, initial: Boolean = false) {
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val gen = draftGeneration
        _state.value = _state.value.copy(
            loading = initial && !_state.value.hasLoadedOnce,
            refreshing = !(initial && !_state.value.hasLoadedOnce),
            settings = _state.value.settings.startReload(),
            relayNames = _state.value.relayNames.startReload(),
            devices = _state.value.devices.startReload(),
            loadError = null
        )
        val prefsLoad = resources.loadPrefs(api)
        if (gen != draftGeneration) return
        val errors = mutableListOf<String>()
        var nextRelays = _state.value.relayNames
        var nextDevices = _state.value.devices
        var nextSettings = _state.value.settings

        when (prefsLoad) {
            is ResourceLoadResult.Loaded -> {
                val settingsLoad = resources.loadSettings(api)
                if (gen != draftGeneration) return
                // Always adopt from the owner's current snapshots, never a captured local copy.
                adoptCurrentOwnerSnapshots(resources, allNamedRelays)
                nextRelays = _state.value.relayNames
                nextDevices = _state.value.devices
                nextSettings = _state.value.settings
                if (settingsLoad is ResourceLoadResult.Failed) {
                    nextSettings = nextSettings.reloadFailed(settingsLoad.message)
                    errors += settingsLoad.message
                }
            }

            is ResourceLoadResult.Failed -> {
                val prefsMsg = "Preferences failed: ${prefsLoad.message}"
                nextRelays = nextRelays.reloadFailed(prefsLoad.message)
                nextDevices = nextDevices.reloadFailed(prefsLoad.message)
                nextSettings = nextSettings.reloadFailed(prefsMsg)
                errors += prefsMsg
            }
        }

        _state.value = _state.value.copy(
            settings = nextSettings,
            relayNames = nextRelays,
            devices = nextDevices,
            loadError = errors.joinToString(" ").ifBlank { null },
            loading = false,
            refreshing = false,
            hasLoadedOnce = _state.value.hasLoadedOnce || prefsLoad is ResourceLoadResult.Loaded
        )
    }

    internal data class AdoptedPrefs(
        val relays: EditLifecycleState<Int, String>,
        val devices: EditLifecycleState<String, List<DeviceRangeFormState>>,
        val labels: Map<String, String>,
        val elevators: Boolean,
        val tracker: GateTrackerDto?
    )

    internal fun adoptPrefs(
        loadedPrefs: GatePrefsDto,
        allNamedRelays: List<Int>,
        currentRelays: EditLifecycleState<Int, String>,
        currentDevices: EditLifecycleState<String, List<DeviceRangeFormState>>
    ): AdoptedPrefs {
        val relayKeys = (allNamedRelays + loadedPrefs.relayLabels.keys.mapNotNull { it.toIntOrNull() }).distinct()
        val savedRelays = relayKeys.associateWith { r -> loadedPrefs.relayLabels[r.toString()].orEmpty() }
        val incomingDevices = nonEmptyDeviceRanges(loadedPrefs.deviceAssociation)
        val nextRelays = currentRelays.reloaded(
            newSaved = savedRelays,
            newRevision = loadedPrefs.revision
        )
        val nextDevices = currentDevices.reloaded(
            newSaved = mapOf(DEVICE_ASSOC_KEY to incomingDevices),
            newRevision = loadedPrefs.revision
        )
        return AdoptedPrefs(
            relays = nextRelays,
            devices = nextDevices,
            labels = loadedPrefs.relayLabels,
            elevators = loadedPrefs.features?.elevators != false,
            tracker = loadedPrefs.tracker
        )
    }

    /** Saves board settings, relay names, and device associations from atomic submit snapshots. */
    fun saveDraft(
        api: DoorkingApi,
        gatePhone: String,
        allNamedRelays: List<Int>,
        isSeries1812: Boolean,
        effectiveMaxRelays: Int,
        relayRangeErrors: Map<Int, String>
    ) {
        val start = _state.value
        val (settled, cleared) = settleLocksAndHiddenRelays(start.settings, start.replyOpenableRelays, start.tracker)
        val cur = if (cleared) start.copy(settings = settled, saveMessage = EDITS_CLEARED_NOTICE) else start
        _state.value = cur
        val canSubmitSettings = cur.hasSettingsBaseline
        val canSubmitPrefs = cur.hasPrefsBaseline && !cur.prefsSaving
        val rawSettings = stripMaskedSecretEdits(cur.fields, cur.settings.edits)
        val filteredSettings = if (canSubmitSettings) rawSettings else emptyMap()
        val dirtyRelayKeys = if (isSeries1812 || !canSubmitPrefs) {
            emptySet()
        } else {
            cur.relayNames.edits.keys.intersect(allNamedRelays.toSet())
        }
        val hasDeviceEdit = canSubmitPrefs && DEVICE_ASSOC_KEY in cur.devices.edits
        if (filteredSettings.isEmpty() && dirtyRelayKeys.isEmpty() && !hasDeviceEdit) return

        val fieldByKey = cur.fields.associateBy { it.key }
        val rangeError = if (filteredSettings.isNotEmpty()) relayRangeErrors.values.firstOrNull() else null
        val firstError = rangeError ?: filteredSettings.entries.firstNotNullOfOrNull { (key, value) ->
            val row = fieldByKey[key] ?: return@firstNotNullOfOrNull null
            val msg = validateSettingValue1812(row, value, effectiveMaxRelays)
            if (msg != null) "${row.name}: $msg" else null
        }
        if (firstError != null) {
            _state.value = cur.copy(saveError = firstError)
            return
        }

        val (nextSettings, submittedSettingsSnap) = if (filteredSettings.isNotEmpty()) {
            cur.settings.submit(filteredSettings.keys)
        } else {
            cur.settings to emptyMap()
        }
        val (nextRelays, submittedRelaysSnap) = if (dirtyRelayKeys.isNotEmpty()) {
            cur.relayNames.submit(dirtyRelayKeys)
        } else {
            cur.relayNames to emptyMap()
        }
        val (nextDevices, submittedDevicesSnap) = if (hasDeviceEdit) {
            cur.devices.submit(setOf(DEVICE_ASSOC_KEY))
        } else {
            cur.devices to emptyMap()
        }
        val submittedDevicesList = submittedDevicesSnap[DEVICE_ASSOC_KEY]
        if (submittedSettingsSnap.isEmpty() && submittedRelaysSnap.isEmpty() && submittedDevicesList == null) return

        val prefsPatch = buildBoardPrefsPatch(
            dirtyRelayNames = submittedRelaysSnap,
            devices = submittedDevicesList,
            isSeries1812 = isSeries1812,
            expectedRevision = cur.prefsRevision
        )
        val gen = draftGeneration
        _state.value = cur.copy(
            settings = nextSettings,
            relayNames = nextRelays,
            devices = nextDevices,
            saveError = null
        )
        val settingsSubId = if (submittedSettingsSnap.isNotEmpty()) ++nextSubmissionId else null
        val prefsSubId = if (prefsPatch != null) ++nextSubmissionId else null
        pendingSettingsSubmissionId = settingsSubId
        pendingPrefsSubmissionId = prefsSubId
        viewModelScope.launch {
            val result = saveBoardDraft(
                api = api,
                gatePhone = gatePhone,
                settingsPayload = submittedSettingsSnap,
                prefsPatch = prefsPatch,
                expectedSettingsRevision = nextSettings.submittedRevision,
                expectedPrefsRevision = cur.prefsRevision,
                settingsSubmissionId = settingsSubId,
                prefsSubmissionId = prefsSubId
            )
            if (gen != draftGeneration) return@launch
            if (pendingSettingsSubmissionId == settingsSubId) pendingSettingsSubmissionId = null
            if (pendingPrefsSubmissionId == prefsSubId) pendingPrefsSubmissionId = null
            var updated = _state.value
            if (submittedSettingsSnap.isNotEmpty()) {
                val ended = if (result.settingsSaved) {
                    updated.settings.saveOk(
                        confirmedKeys = submittedSettingsSnap.keys,
                        newRevision = result.settingsRevision
                    )
                } else {
                    updated.settings.saveFailed(submittedSettingsSnap.keys)
                }
                val (afterExternal, dropped) = ended.consumeDroppedNotice()
                val (settled, cleared) = settleLocksAndHiddenRelays(
                    afterExternal,
                    updated.replyOpenableRelays,
                    updated.tracker
                )
                val notice = listOfNotNull(
                    formatDroppedEditsNotice(
                        droppedKeys = dropped,
                        secretKeys = settled.secretKeys,
                        nonSecretMessage = "Another admin changed some settings; those edits were cleared."
                    ),
                    if (cleared) EDITS_CLEARED_NOTICE else null
                ).joinToString(" ").ifBlank { null }
                updated = updated.copy(
                    settings = settled,
                    saveMessage = notice ?: updated.saveMessage
                )
            }
            if (submittedRelaysSnap.isNotEmpty() || submittedDevicesList != null) {
                if (result.prefsSaved) {
                    val reply = result.prefsReply
                    val nextPrefsRev = reply?.revision ?: updated.prefsRevision
                    val normalizedRelayAnswer = submittedRelaysSnap.mapValues { (relay, raw) ->
                        raw.trim().ifBlank { "Relay $relay" }
                    }
                    val cleanedDevices = submittedDevicesList?.let(::cleanDeviceRanges)
                    val relayAnswer = if (reply != null) {
                        val keys = (allNamedRelays + reply.relayLabels.keys.mapNotNull { it.toIntOrNull() }).distinct()
                        keys.associateWith { r -> reply.relayLabels[r.toString()].orEmpty() }
                    } else {
                        normalizedRelayAnswer
                    }
                    val nextLabels = reply?.relayLabels ?: updated.loadedRelayLabels.toMutableMap().apply {
                        normalizedRelayAnswer.forEach { (r, v) -> put(r.toString(), v) }
                    }
                    val nextDeviceAnswer = when {
                        reply != null -> mapOf(DEVICE_ASSOC_KEY to nonEmptyDeviceRanges(reply.deviceAssociation))
                        cleanedDevices != null -> mapOf(DEVICE_ASSOC_KEY to cleanedDevices)
                        else -> emptyMap()
                    }
                    // Sync shared prefsRevision onto BOTH relayNames and devices.
                    updated = updated.copy(
                        relayNames = if (submittedRelaysSnap.isNotEmpty()) {
                            updated.relayNames.saveOk(
                                answer = relayAnswer,
                                confirmedKeys = submittedRelaysSnap.keys,
                                newRevision = nextPrefsRev
                            )
                        } else {
                            updated.relayNames.copy(revision = nextPrefsRev)
                        },
                        devices = if (submittedDevicesList != null) {
                            updated.devices.saveOk(
                                answer = nextDeviceAnswer,
                                confirmedKeys = setOf(DEVICE_ASSOC_KEY),
                                newRevision = nextPrefsRev
                            )
                        } else {
                            updated.devices.copy(revision = nextPrefsRev)
                        },
                        prefsRevision = nextPrefsRev,
                        loadedRelayLabels = nextLabels
                    )
                } else {
                    // End submitted state BEFORE reconciling any reloaded snapshot on 409 conflict.
                    val endedRelays = if (submittedRelaysSnap.isNotEmpty()) {
                        updated.relayNames.saveFailed(submittedRelaysSnap.keys)
                    } else {
                        updated.relayNames
                    }
                    val endedDevices = if (submittedDevicesList != null) {
                        updated.devices.saveFailed(setOf(DEVICE_ASSOC_KEY))
                    } else {
                        updated.devices
                    }
                    updated = updated.copy(
                        relayNames = endedRelays,
                        devices = endedDevices
                    )
                    if (result.prefsConflict) {
                        GateResourcesRegistry.forGate(gatePhone).prefs.state.value.data?.let { reloaded ->
                            adoptPrefs(
                                loadedPrefs = reloaded,
                                allNamedRelays = allNamedRelays,
                                currentRelays = updated.relayNames,
                                currentDevices = updated.devices
                            ).let { (relays, devices, labels, elevators, tracker) ->
                                val (rConsumed, rDropped) = relays.consumeDroppedNotice()
                                val (dConsumed, dDropped) = devices.consumeDroppedNotice()
                                val locked = if (updated.fields.isNotEmpty()) {
                                    lockedKeysFor(updated.fields, elevators, updated.replyOpenableRelays, tracker)
                                } else {
                                    updated.settings.lockedKeys
                                }
                                val (sAfterExt, sDropped) = updated.settings.lockFields(locked).consumeDroppedNotice()
                                val (sConsumed, cleared) = settleLocksAndHiddenRelays(
                                    sAfterExt,
                                    updated.replyOpenableRelays,
                                    tracker
                                )
                                val notices = buildList {
                                    updated.loadError?.takeIf { it.isNotBlank() }?.let(::add)
                                    if (sDropped.isNotEmpty()) {
                                        add("Some edits were cleared because another admin changed those settings.")
                                    }
                                    if (cleared) add(EDITS_CLEARED_NOTICE)
                                    if (rDropped.isNotEmpty()) {
                                        add("Some relay name edits were cleared because another admin changed them.")
                                    }
                                    if (dDropped.isNotEmpty()) {
                                        add("Device association edits were cleared because another admin changed them.")
                                    }
                                }
                                updated = updated.copy(
                                    settings = sConsumed,
                                    relayNames = rConsumed,
                                    devices = dConsumed,
                                    loadedRelayLabels = labels,
                                    prefsRevision = reloaded.revision,
                                    elevatorsEnabled = elevators,
                                    tracker = tracker,
                                    loadError = notices.joinToString("\n").ifBlank { null }
                                )
                            }
                        }
                    }
                }
            }
            val msg = if (result.anySaved) {
                when {
                    result.settingsSaved && result.prefsSaved -> "Saved settings and gate preferences."

                    result.settingsSaved ->
                        "Saved to working copy (blocks: ${result.changedBlocks.joinToString(", ").ifBlank { "none" }})."

                    submittedRelaysSnap.isNotEmpty() && submittedDevicesList != null ->
                        "Relay labels and device associations saved."

                    submittedDevicesList != null -> "Device association saved."

                    else -> "Relay name(s) saved."
                }
            } else {
                null
            }
            _state.value = updated.copy(
                saveError = result.errorMessage,
                saveMessage = listOfNotNull(msg, updated.saveMessage).joinToString(" ").ifBlank { null },
                reloadGateSeq = if (result.prefsSaved && submittedDevicesList != null) {
                    updated.reloadGateSeq + 1L
                } else {
                    updated.reloadGateSeq
                },
                savedToWorkingCopySeq = if (result.anySaved && !(result.prefsSaved && submittedDevicesList != null)) {
                    updated.savedToWorkingCopySeq + 1L
                } else {
                    updated.savedToWorkingCopySeq
                }
            )
            val preReloadNotice = _state.value.loadError?.takeIf { it.isNotBlank() }
            if (result.settingsSaved || result.settingsConflict || result.prefsConflict) {
                load(api, gatePhone, allNamedRelays, initial = false)
                if (preReloadNotice != null) {
                    val curAfterLoad = _state.value
                    val merged = listOfNotNull(
                        preReloadNotice,
                        curAfterLoad.loadError?.takeIf { it.isNotBlank() && it != preReloadNotice }
                    ).joinToString("\n")
                    _state.value = curAfterLoad.copy(loadError = merged)
                }
            }
        }
    }

    /** Inline single relay name save serialized through [relayNames]. */
    fun saveRelayName(
        api: DoorkingApi,
        gatePhone: String,
        relay: Int,
        allNamedRelays: List<Int>,
        isSeries1812: Boolean
    ) {
        val cur = _state.value
        if (!cur.hasPrefsBaseline || cur.prefsSaving) return
        val (nextRelays, snap) = cur.relayNames.submit(setOf(relay))
        if (snap.isEmpty()) return
        val raw = snap.getValue(relay)
        val normalized = raw.trim().ifBlank { "Relay $relay" }
        val body = buildBoardPrefsPatch(
            dirtyRelayNames = mapOf(relay to raw),
            devices = null,
            isSeries1812 = isSeries1812,
            expectedRevision = cur.prefsRevision
        ) ?: return
        val gen = draftGeneration
        val resources = GateResourcesRegistry.forGate(gatePhone)
        _state.value = cur.copy(relayNames = nextRelays, saveError = null)
        viewModelScope.launch {
            val subId = ++nextSubmissionId
            pendingPrefsSubmissionId = subId
            when (
                val result = resources.savePrefs(
                    api = api,
                    basedOn = cur.prefsRevision,
                    buildPatch = { body },
                    submissionId = subId,
                    defaultError = "Could not rename relay."
                )
            ) {
                is ResourceSaveResult.Ok -> {
                    if (gen != draftGeneration) return@launch
                    val reply = result.data
                    val nextRev = reply.revision ?: _state.value.prefsRevision
                    val keys = (allNamedRelays + reply.relayLabels.keys.mapNotNull { it.toIntOrNull() }).distinct()
                    val answer = keys.associateWith { r -> reply.relayLabels[r.toString()].orEmpty() }
                    _state.value = _state.value.copy(
                        relayNames = _state.value.relayNames.saveOk(
                            answer = answer,
                            confirmedKeys = setOf(relay),
                            newRevision = nextRev
                        ),
                        devices = _state.value.devices.copy(revision = nextRev),
                        prefsRevision = nextRev,
                        loadedRelayLabels = reply.relayLabels,
                        saveMessage = "Relay $relay renamed to $normalized.",
                        savedToWorkingCopySeq = _state.value.savedToWorkingCopySeq + 1L
                    )
                }

                is ResourceSaveResult.Conflict -> {
                    if (gen != draftGeneration) return@launch
                    _state.value = _state.value.copy(
                        relayNames = _state.value.relayNames.saveFailed(setOf(relay)),
                        saveError = result.message
                    )
                    load(api, gatePhone, allNamedRelays, initial = false)
                }

                is ResourceSaveResult.Failed -> {
                    if (gen != draftGeneration) return@launch
                    _state.value = _state.value.copy(
                        relayNames = _state.value.relayNames.saveFailed(setOf(relay)),
                        saveError = result.message
                    )
                }
            }
        }
    }

    /** Inline device association save serialized through [prefsSaving]. */
    fun saveDevices(api: DoorkingApi, gatePhone: String, allNamedRelays: List<Int>, isSeries1812: Boolean) {
        val cur = _state.value
        if (!cur.hasPrefsBaseline || cur.prefsSaving) return
        val (nextDevices, snap) = cur.devices.submit(setOf(DEVICE_ASSOC_KEY))
        val submittedList = snap[DEVICE_ASSOC_KEY] ?: return
        val body = buildBoardPrefsPatch(
            dirtyRelayNames = emptyMap(),
            devices = submittedList,
            isSeries1812 = isSeries1812,
            expectedRevision = cur.prefsRevision
        ) ?: return
        val gen = draftGeneration
        val resources = GateResourcesRegistry.forGate(gatePhone)
        _state.value = cur.copy(devices = nextDevices, saveError = null)
        viewModelScope.launch {
            val subId = ++nextSubmissionId
            pendingPrefsSubmissionId = subId
            when (
                val result = resources.savePrefs(
                    api = api,
                    basedOn = cur.prefsRevision,
                    buildPatch = { body },
                    submissionId = subId,
                    defaultError = "Could not save device association."
                )
            ) {
                is ResourceSaveResult.Ok -> {
                    if (gen != draftGeneration) return@launch
                    val reply = result.data
                    val nextRev = reply.revision ?: _state.value.prefsRevision
                    val cleaned = nonEmptyDeviceRanges(reply.deviceAssociation)
                    val curOk = _state.value
                    _state.value = curOk
                        .copy(
                            relayNames = curOk.relayNames.copy(revision = nextRev),
                            prefsRevision = nextRev,
                            loadedRelayLabels = reply.relayLabels,
                            saveMessage = "Device association saved.",
                            reloadGateSeq = curOk.reloadGateSeq + 1L
                        )
                        .withDevices(
                            curOk.devices.saveOk(
                                answer = mapOf(DEVICE_ASSOC_KEY to cleaned),
                                confirmedKeys = setOf(DEVICE_ASSOC_KEY),
                                newRevision = nextRev
                            ),
                            external = false
                        )
                }

                is ResourceSaveResult.Conflict -> {
                    if (gen != draftGeneration) return@launch
                    val curConflict = _state.value
                    _state.value = curConflict
                        .copy(saveError = result.message)
                        .withDevices(
                            curConflict.devices.saveFailed(setOf(DEVICE_ASSOC_KEY)),
                            external = true
                        )
                    load(api, gatePhone, allNamedRelays, initial = false)
                }

                is ResourceSaveResult.Failed -> {
                    if (gen != draftGeneration) return@launch
                    val curFail = _state.value
                    _state.value = curFail
                        .copy(saveError = result.message)
                        .withDevices(
                            curFail.devices.saveFailed(setOf(DEVICE_ASSOC_KEY)),
                            external = false
                        )
                }
            }
        }
    }
}

internal suspend fun saveBoardSettingsChecked(
    api: DoorkingApi,
    gatePhone: String,
    payload: Map<String, String>,
    basedOn: String?,
    submissionId: Long? = null
): ResourceSaveResult<SettingsSaveReply> =
    GateResourcesRegistry.forGate(gatePhone).saveSettings(api, basedOn, payload, submissionId)

/** Strips non-printable ASCII and applies the server-reported max length for text settings. */
internal fun sanitizeSettingTextInput(input: String, maxLength: Int?): String {
    val ascii = input.filter { ch -> ch in ' '..'~' }
    return if (maxLength != null) ascii.take(maxLength) else ascii
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BoardSettingsScreen(
    gatePhone: String,
    api: DoorkingApi,
    initialSection: BoardSection,
    readOnly: Boolean,
    relayLabels: Map<String, String> = emptyMap(),
    tracker: GateTrackerDto? = null,
    prefs: GatePrefsDto = GatePrefsDto(),
    systemFamily: String = GateSystemFamilies.SERIES30,
    capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    gateEventRevision: Long = 0L,
    onDraftChange: (SettingsDraftActions?) -> Unit,
    onMessage: (String) -> Unit = {},
    onSavedToWorkingCopy: () -> Unit,
    onReloadGate: () -> Unit = onSavedToWorkingCopy
) {
    val context = LocalContext.current
    val draftVm: BoardSettingsDraftViewModel = viewModel(key = "board_settings_draft_$gatePhone")
    val draftStateHolder = draftVm.state.collectAsStateWithLifecycle()
    val draftState = draftStateHolder.value
    DisposableEffect(draftVm, context) {
        onDispose {
            if (context.findActivity()?.isChangingConfigurations != true) {
                draftVm.clearDraft()
            }
        }
    }
    val boardInfo = draftState.boardInfo
    val replySystemFamily = draftState.replySystemFamily
    val fields = draftState.fields
    val effectiveFamily = GateSystemFamilies.normalize(
        capabilities.systemFamily.ifBlank {
            replySystemFamily
                ?: systemFamily
        }
    )
    val is1812 = GateSystemFamilies.isSeries1812(effectiveFamily)
    val effectiveMaxRelays = if (is1812) {
        capabilities.maxRelays.coerceAtMost(SERIES1812_RELAY_COUNT)
    } else {
        capabilities.maxRelays
    }
    val writesEnabled = capabilities.writesEnabled
    val controlsReadOnly = readOnly
    val relayMaxLen = relayNameMaxLength(effectiveFamily)
    val visibleFields = remember(fields, capabilities) {
        fields.filter { capabilities.supportsRequirement(it.requires) }
    }
    val prefsTracker = if (draftState.hasPrefsBaseline) draftState.tracker else tracker ?: prefs.tracker
    val boardRelays = remember(draftState.replyOpenableRelays, prefsTracker, capabilities) {
        boardRelaysFor(draftState.replyOpenableRelays, prefsTracker, capabilities)
    }
    val effectiveTracker = boardRelays.tracker
    val availableRelays = boardRelays.openable
    val elevatorRelays = boardRelays.elevator
    val commandRelays = trackerCommandRelays(effectiveTracker)
    val availableRelaySet = remember(availableRelays) { availableRelays.toSet() }
    val elevatorRelaySet = remember(elevatorRelays) { elevatorRelays.toSet() }
    val allNamedRelays = remember(elevatorRelays, is1812, effectiveMaxRelays, capabilities) {
        val raw = if (is1812) {
            (0 until effectiveMaxRelays).toList()
        } else {
            (BOARD_RELAYS_BASE + elevatorRelays).distinct().sorted()
        }
        capabilities.filterRelays(raw)
    }
    val showElevators = draftState.elevatorsEnabled ?: (prefs.features?.elevators != false)
    val visibleSections = remember(showElevators, capabilities) {
        BoardSection.entries.filter { sec ->
            when (sec) {
                BoardSection.SECURITY -> capabilities.supportsSecurityLevels

                BoardSection.APB -> capabilities.supportsApb

                BoardSection.ELEVATOR_REF, BoardSection.RELAY_ELEVATOR ->
                    showElevators &&
                        capabilities.supportsElevators

                else -> true
            }
        }
    }
    var section by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    val activeSection = if (section in visibleSections) section else visibleSections.first()
    val groups1812 = remember(visibleFields) {
        val present = visibleFields.map { it.group }.toSet()
        val ordered = SERIES1812_SETTING_GROUPS.filter { it in present }
        ordered + present.filter { it !in ordered }
    }
    var activeGroup1812 by rememberSaveable(gatePhone) { mutableStateOf(SERIES1812_SETTING_GROUPS.first()) }
    val resolvedGroup1812 = if (activeGroup1812 in groups1812) activeGroup1812 else groups1812.firstOrNull().orEmpty()
    val fwNotices = remember(boardInfo) { boardInfo?.notices.orEmpty().map { it.message } }
    val loading = draftState.loading
    val refreshing = draftState.refreshing
    val edits = draftState.settings.edits
    val loadedRelayLabels = if (draftState.hasLoadedOnce) draftState.loadedRelayLabels else relayLabels
    val savingRelayLabel = draftState.relayNames.submitted.keys.firstOrNull()
    val loadedDeviceBaseline = draftState.devices.saved[DEVICE_ASSOC_KEY]
        ?: nonEmptyDeviceRanges(prefs.deviceAssociation)
    val deviceStates = draftState.devices.effectiveValue(DEVICE_ASSOC_KEY) ?: loadedDeviceBaseline
    val savingDevices = draftState.devices.saving
    var securityLevel by rememberSaveable { mutableIntStateOf(2) }
    var securityMenuOpen by remember { mutableStateOf(false) }
    var displayMode by rememberSaveable { mutableStateOf(DisplayLayoutMode.TWO_LINE) }
    var displayModeInitialized by rememberSaveable(gatePhone) { mutableStateOf(false) }
    var holidayYear by rememberSaveable { mutableIntStateOf(LocalDate.now().year) }
    val loadError = draftState.loadError
    val saveError = draftState.saveError
    val scope = rememberCoroutineScope()

    LaunchedEffect(draftState.saveMessage) {
        draftState.saveMessage?.let {
            onMessage(it)
            draftVm.consumeSaveMessage()
        }
    }
    LaunchedEffect(draftState.savedToWorkingCopySeq) {
        if (draftState.savedToWorkingCopySeq > 0L) onSavedToWorkingCopy()
    }
    LaunchedEffect(draftState.reloadGateSeq) {
        if (draftState.reloadGateSeq > 0L) onReloadGate()
    }
    LaunchedEffect(fields) {
        if (!displayModeInitialized && fields.isNotEmpty()) {
            displayMode = detectInitialDisplayLayout(fields)
            displayModeInitialized = true
        }
    }

    suspend fun load(initial: Boolean = false) {
        draftVm.load(
            api = api,
            gatePhone = gatePhone,
            allNamedRelays = allNamedRelays,
            initial = initial
        )
    }

    LaunchedEffect(gatePhone, allNamedRelays, capabilities) {
        draftVm.bindGate(gatePhone, allNamedRelays, capabilities)
    }

    LaunchedEffect(gatePhone, gateEventRevision) {
        load(initial = !draftState.hasLoadedOnce)
    }

    fun savedValue(f: GateSettingRowDto): String = draftState.settings.saved[f.key] ?: f.value
    fun current(f: GateSettingRowDto): String = draftState.settings.effectiveValue(f.key) ?: savedValue(f)
    fun edit(f: GateSettingRowDto, next: String) {
        if (controlsReadOnly || !f.editable) return
        if (f.secret && !shouldSubmitSecretEdit(f, next)) {
            draftVm.updateSettings { it.dropKeys(setOf(f.key)) }
        } else {
            draftVm.updateSettings { it.edit(f.key, next) }
        }
    }
    fun editBit(f: GateSettingRowDto, index: Int, length: Int, on: Boolean) {
        if (controlsReadOnly || !f.editable) return
        draftVm.setFieldBit(f.key, savedValue(f), index, length, on)
    }
    fun editRelayCsv(f: GateSettingRowDto, relay: Int, on: Boolean) {
        if (controlsReadOnly || !f.editable) return
        draftVm.setRelayInCsv(f.key, savedValue(f), relay, on)
    }
    fun editResyncSlot(f: GateSettingRowDto, index: Int, device: String) {
        if (controlsReadOnly || !f.editable) return
        draftVm.setResyncSlot(f.key, f.value, index, device)
    }
    fun replaceRaw(f: GateSettingRowDto, replacement: String) {
        if (controlsReadOnly || !f.editable) return
        draftVm.replaceRawField(f.key, savedValue(f), replacement)
    }

    val visibleEntryCodeRelays = remember(visibleFields) {
        val keys = visibleFields.map { it.key }.toSet()
        BOARD_RELAYS_BASE.filter { r ->
            "relay${r}EntryCodeRangeFrom" in keys || "relay${r}EntryCodeRangeTo" in keys
        }.toSet()
    }
    val touchedEntryCodeRelays = BOARD_RELAYS_BASE.filter { r ->
        edits.containsKey("relay${r}EntryCodeRangeFrom") ||
            edits.containsKey("relay${r}EntryCodeRangeTo")
    }.toSet()
    val relayRangeErrors = if (touchedEntryCodeRelays.isEmpty()) {
        emptyMap()
    } else {
        val baseByKey = fields.associateBy { it.key }
        val effective = buildMap {
            BOARD_RELAYS_BASE.forEach { r ->
                for (suffix in listOf("From", "To")) {
                    val key = "relay${r}EntryCodeRange$suffix"
                    val effectiveVal = draftState.settings.effectiveValue(key)
                    if (effectiveVal != null) {
                        put(key, effectiveVal)
                    } else {
                        baseByKey[key]?.let { put(key, it.value) }
                    }
                }
            }
        }
        validateRelayEntryCodeRanges(effective, touchedEntryCodeRelays, visibleEntryCodeRelays)
    }

    val saveDraft: () -> Unit = {
        if (!controlsReadOnly) {
            draftVm.saveDraft(
                api = api,
                gatePhone = gatePhone,
                allNamedRelays = allNamedRelays,
                isSeries1812 = is1812,
                effectiveMaxRelays = effectiveMaxRelays,
                relayRangeErrors = relayRangeErrors
            )
        }
    }

    val discardDraft: () -> Unit = { draftVm.discardDraft() }

    // Surface Save (green) / Discard (red) to the Gate bottom sheet whenever this screen is open.
    val dirtyRelayCount = if (is1812) {
        0
    } else {
        draftState.relayNames.edits.keys.count { it in allNamedRelays }
    }
    val devicesDirty = DEVICE_ASSOC_KEY in draftState.devices.edits
    val unsavedCount = edits.size + dirtyRelayCount + if (devicesDirty) 1 else 0
    val anyResourceSaving =
        draftState.settings.saving || draftState.relayNames.saving || draftState.devices.saving
    val canSaveDraft = relayRangeErrors.isEmpty() && !anyResourceSaving
    val latestSaveDraft by rememberUpdatedState(saveDraft)
    val latestDiscardDraft by rememberUpdatedState(discardDraft)
    SideEffect(gatePhone, unsavedCount, controlsReadOnly, canSaveDraft) {
        if (controlsReadOnly) {
            onDraftChange(null)
        } else {
            onDraftChange(
                SettingsDraftActions(
                    unsavedCount = unsavedCount,
                    save = { latestSaveDraft() },
                    discard = { latestDiscardDraft() },
                    saveEnabled = canSaveDraft
                )
            )
        }
    }
    DisposableEffect(Unit) {
        onDispose { onDraftChange(null) }
    }

    val sectionFields = remember(visibleFields, activeSection, displayMode) {
        when (activeSection) {
            BoardSection.DISPLAY -> visibleFields.filter { it.group == displayMode.groupName }
            else -> visibleFields.filter { it.group == activeSection.group }
        }
    }
    val byKey = remember(sectionFields) { sectionFields.associateBy { it.key } }
    val codeFields = remember(sectionFields) { sectionFields.filter { it.key != "facilityEnabled" } }
    val holFields = remember(sectionFields) { sectionFields.filter { it.key != "holidaysForSecurity" } }
    val holSwitch = remember(sectionFields) { sectionFields.firstOrNull { it.key == "holidaysForSecurity" } }

    val facilityToggleField = remember(visibleFields) { visibleFields.firstOrNull { it.key == "facilityEnabled" } }
    val facilityEnabled = facilityToggleField?.let { current(it) == "Yes" } ?: false
    // Keep dependent facility codes visible while any code has an unsaved edit.
    val showFacilityCodes = facilityEnabled || codeFields.any { it.key in edits }
    val holidaysForSecurityField =
        remember(visibleFields) { visibleFields.firstOrNull { it.key == "holidaysForSecurity" } }
    val holOn = holidaysForSecurityField?.let { current(it) == "Yes" } ?: false
    val draftValues = remember(fields, is1812, draftState.settings) {
        buildDormancyDraftValues(
            fields = fields,
            isSeries1812 = is1812,
            editedKeys = edits.keys,
            valueOf = ::current
        )
    }
    val dormancyCtx = remember(effectiveFamily, draftValues, capabilities, effectiveTracker) {
        SettingDormancyContext(
            systemFamily = effectiveFamily ?: GateSystemFamilies.SERIES30,
            settings = draftValues,
            capabilities = capabilities,
            tracker = effectiveTracker
        )
    }
    val allFieldsByKey = remember(fields) { fields.associateBy { it.key } }
    val allSectionGroupKeys = remember(fields, activeSection, displayMode) {
        val targetGroup = if (activeSection == BoardSection.DISPLAY) displayMode.groupName else activeSection.group
        fields.filter { it.group == targetGroup }.map { it.key }
    }
    val apbModeField = remember(byKey) { byKey["apbMode"] }
    val apbOn = activeSection == BoardSection.APB && apbModeField != null && isApbModeOn(current(apbModeField))
    val visibleApbFields = remember(activeSection, sectionFields, apbOn, edits) {
        if (activeSection != BoardSection.APB) {
            emptyList()
        } else {
            sectionFields.filter { setting -> isApbFieldVisible(setting.key, apbOn, edits.keys) }
        }
    }
    val visibleApbKeySet = remember(visibleApbFields) { visibleApbFields.map { it.key }.toSet() }
    val sectionDormantNotes = remember(
        activeSection,
        displayMode,
        fields,
        byKey,
        draftValues,
        dormancyCtx,
        allSectionGroupKeys,
        visibleApbKeySet,
        securityLevel,
        availableRelaySet,
        elevatorRelaySet,
        visibleSections
    ) {
        val liveKeys = liveDormancyKeysForSection(
            activeSection = activeSection,
            allFields = fields,
            allSectionGroupKeys = allSectionGroupKeys,
            renderedKeys = byKey.keys,
            availableRelays = if (activeSection == BoardSection.RELAY_ELEVATOR) elevatorRelaySet else availableRelaySet,
            visibleSections = visibleSections.toSet(),
            visibleApbKeySet = visibleApbKeySet,
            securityLevel = securityLevel
        )
        buildList {
            if (activeSection == BoardSection.DISPLAY) {
                unselectedDisplayTabDormantNote(displayMode, fields) { key -> draftValues[key].orEmpty() }
                    ?.let(::add)
            }
            addAll(collectSettingDormancyNotes(dormancyCtx, liveKeys))
        }
    }

    fun clearTarget(f: GateSettingRowDto): String? = boardClearTarget(
        section = activeSection,
        field = f,
        availableRelays = if (activeSection == BoardSection.RELAY_ELEVATOR) elevatorRelaySet else availableRelaySet,
        lockedKeys = draftState.settings.lockedKeys,
        facilityEnabled = facilityEnabled
    )

    val supportsClear = activeSection in CLEARABLE_BOARD_SECTIONS
    val canClear = !readOnly && supportsClear && sectionFields.any { f ->
        val cleared = clearTarget(f)
        cleared != null && current(f) != cleared
    }

    if (loading && fields.isEmpty()) {
        FullScreenLoading(label = "Loading gate settings…")
        return
    }

    if (is1812) {
        val groupFields = remember(visibleFields, resolvedGroup1812) {
            visibleFields.filter { it.group == resolvedGroup1812 }
        }
        val groupAllKeys = remember(fields, resolvedGroup1812) {
            fields.filter { it.group == resolvedGroup1812 }.map { it.key }
        }
        val groupDormantNotes = remember(dormancyCtx, groupAllKeys) {
            collectSettingDormancyNotes(dormancyCtx, groupAllKeys)
        }
        Column(modifier = Modifier.fillMaxSize()) {
            if (groups1812.isNotEmpty()) {
                SecondaryScrollableTabRow(
                    selectedTabIndex = groups1812.indexOf(resolvedGroup1812).coerceAtLeast(0),
                    edgePadding = 16.dp
                ) {
                    groups1812.forEach { groupName ->
                        Tab(
                            selected = resolvedGroup1812 == groupName,
                            onClick = { activeGroup1812 = groupName },
                            text = { Text(groupName, maxLines = 1) }
                        )
                    }
                }
            }
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { scope.launch { load(initial = false) } },
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "header1812", contentType = "header") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = resolvedGroup1812.ifBlank { "Gate Settings" },
                                style = MaterialTheme.typography.titleLarge
                            )
                            val boardSummary = formatBoardSummary(boardInfo)
                            if (boardSummary != null) {
                                Text(
                                    text = boardSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (unsavedCount > 0) {
                                Text(
                                    "$unsavedCount unsaved change(s) — tap Gate tab to Save or Discard.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    if (!writesEnabled) {
                        item(key = "writes_disabled_1812", contentType = "info") {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = SERIES1812_WRITES_DISABLED_SETTINGS_NOTE,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }

                    items(fwNotices, key = { "fw-$it" }, contentType = { "warning" }) { notice ->
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }
                    }

                    loadError?.let { err ->
                        item(key = "loadErr1812", contentType = "error") {
                            ErrorBanner(err, onRetry = { scope.launch { load(initial = false) } })
                        }
                    }
                    saveError?.let { err ->
                        item(key = "saveErr1812", contentType = "error") {
                            ErrorBanner(err)
                        }
                    }

                    if (groupDormantNotes.isNotEmpty()) {
                        item(key = "dormant1812-$resolvedGroup1812", contentType = "dormant_notes") {
                            DormantValuesNote(notes = groupDormantNotes)
                        }
                    }

                    items(groupFields, key = { it.key }, contentType = { "schema_setting" }) { setting ->
                        SchemaSettingFieldCard(
                            setting = setting,
                            value = current(setting),
                            dirty = edits.containsKey(setting.key),
                            readOnly = controlsReadOnly,
                            boardInfo = boardInfo,
                            maxRelays = effectiveMaxRelays,
                            relayLabels = relayLabels,
                            dormant = settingDormancy(setting.key, dormancyCtx),
                            onValueChange = { next -> edit(setting, next) },
                            onTransformValue = { transform ->
                                if (!controlsReadOnly && setting.editable) {
                                    draftVm.editField(setting.key, savedValue(setting), transform)
                                }
                            }
                        )
                    }
                }
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SecondaryScrollableTabRow(
            selectedTabIndex = visibleSections.indexOf(activeSection).coerceAtLeast(0),
            edgePadding = 16.dp
        ) {
            visibleSections.forEach { item ->
                Tab(
                    selected = activeSection == item,
                    onClick = { section = item },
                    text = { Text(item.tabTitle, maxLines = 1) }
                )
            }
        }

        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { load(initial = false) } },
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header row: title + optional inline Facility Codes toggle + right-aligned Red Clear button
                item(key = "header", contentType = "header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = activeSection.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                HelpIconButton(title = activeSection.title, text = activeSection.helpText)
                            }
                            if (unsavedCount > 0) {
                                Text(
                                    "$unsavedCount unsaved change(s) — tap Gate tab to Save or Discard.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (activeSection == BoardSection.FACILITY && facilityToggleField != null) {
                            Switch(
                                checked = facilityEnabled,
                                enabled = !readOnly,
                                onCheckedChange = { edit(facilityToggleField, if (it) "Yes" else "No") },
                                modifier = Modifier.semantics { contentDescription = "Enable Facility Codes" }
                            )
                        }
                        if (supportsClear) {
                            Button(
                                enabled = canClear,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                onClick = {
                                    sectionFields.forEach { f ->
                                        clearTarget(f)?.let { edit(f, it) }
                                    }
                                }
                            ) { Text("Clear") }
                        }
                    }
                }

                loadError?.let { err ->
                    item(key = "loadErr", contentType = "error") {
                        ErrorBanner(err, onRetry = { scope.launch { load(initial = false) } })
                    }
                }
                saveError?.let { err ->
                    item(key = "saveErr", contentType = "error") {
                        ErrorBanner(err)
                    }
                }

                if (sectionDormantNotes.isNotEmpty()) {
                    item(key = "dormant-$activeSection-$displayMode", contentType = "dormant_notes") {
                        DormantValuesNote(notes = sectionDormantNotes)
                    }
                }

                when (activeSection) {
                    BoardSection.RELAYS -> {
                        val postalField = byKey["relayPostalSwitch"]
                        val rotaryField = byKey["relayRotaryDial9"]

                        items(allNamedRelays, key = {
                            "relay-card-$it"
                        }, contentType = { "relay_setting_card" }) { relay ->
                            val isLocked = relay in commandRelays
                            val savedLabel = loadedRelayLabels[relay.toString()].orEmpty()
                            val draftLabel = draftState.relayNames.effectiveValue(relay) ?: savedLabel
                            val labelChanged = relay in draftState.relayNames.edits

                            val timeField = byKey["relay${relay}Time"]
                            val toneMomField = byKey["relay${relay}ToneMomentary"]
                            val toneHoldField = byKey["relay${relay}ToneHold"]
                            val toneRelField = byKey["relay${relay}ToneRelease"]
                            val tone1HrField = byKey["relay${relay}ToneHold1Hr"]
                            val rangeFromField = byKey["relay${relay}EntryCodeRangeFrom"]
                            val rangeToField = byKey["relay${relay}EntryCodeRangeTo"]

                            val relayBoardFields = listOfNotNull(
                                timeField,
                                toneMomField,
                                toneHoldField,
                                toneRelField,
                                tone1HrField,
                                rangeFromField,
                                rangeToField
                            )
                            val dirty = relayBoardFields.any { edits.containsKey(it.key) } ||
                                (
                                    relay <= 2 && (
                                        (postalField != null && edits.containsKey(postalField.key)) ||
                                            (rotaryField != null && edits.containsKey(rotaryField.key))
                                        )
                                    )
                            val pending = relayBoardFields.any { savedValue(it) != it.gate }

                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            relayDisplayName(loadedRelayLabels, relay),
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        if (savedLabel.isNotBlank() && savedLabel != "Relay $relay") {
                                            Text(
                                                "Relay $relay",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    when {
                                        isLocked -> StatusPill("Tracker command", tone = PillTone.NEUTRAL)
                                        dirty -> StatusPill("Unsaved", tone = PillTone.PRIMARY)
                                        pending -> StatusPill("Not sent", tone = PillTone.SUCCESS)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextField(
                                        value = draftLabel,
                                        onValueChange = { next ->
                                            val clipped = next.take(relayMaxLen)
                                            draftVm.updateRelayNames { it.edit(relay, clipped) }
                                        },
                                        label = { Text("Relay name") },
                                        placeholder = { Text("Relay $relay") },
                                        singleLine = true,
                                        enabled = !controlsReadOnly && savingRelayLabel != relay,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (!readOnly) {
                                        Button(
                                            enabled = labelChanged &&
                                                draftState.hasPrefsBaseline &&
                                                !draftState.prefsSaving,
                                            onClick = {
                                                draftVm.saveRelayName(
                                                    api = api,
                                                    gatePhone = gatePhone,
                                                    relay = relay,
                                                    allNamedRelays = allNamedRelays,
                                                    isSeries1812 = is1812
                                                )
                                            }
                                        ) {
                                            Text(if (savingRelayLabel == relay) "Saving…" else "Save")
                                        }
                                    }
                                }

                                if (relay > 2) {
                                    Text(
                                        text = if (relay <= 10) {
                                            "Tracker 2 relay (commanded by Relay 2): timing is configured on the Tracker hardware."
                                        } else {
                                            "Tracker 1 relay (commanded by Relay 1): timing is configured on the Tracker hardware."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    val controlsEnabled = !readOnly && !isLocked
                                    if (timeField != null) {
                                        if (isLocked && relay in 1..2) {
                                            val liveStrikeDormancy = settingDormancy(timeField.key, dormancyCtx)
                                            val storedStrike = liveStrikeDormancy?.storedValue
                                            val strikeReason = when {
                                                storedStrike != null ->
                                                    "Relay $relay strike time (${storedStrike}s) is stored, " +
                                                        "not in use while Tracker $relay locks it to 0s."

                                                else -> liveStrikeDormancy?.reason
                                            }
                                            if (strikeReason != null) {
                                                DormantValuesNote(
                                                    message = strikeReason,
                                                    label = "Relay $relay Strike Time"
                                                )
                                            }
                                        }
                                        val timeVal = current(timeField)
                                        TextField(
                                            value = timeVal,
                                            onValueChange = {
                                                edit(timeField, it.filter { ch -> ch in '0'..'9' }.take(3))
                                            },
                                            label = { Text("Strike time (seconds)") },
                                            singleLine = true,
                                            enabled = controlsEnabled,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    if (toneMomField != null || toneHoldField != null || toneRelField != null ||
                                        tone1HrField != null
                                    ) {
                                        Text(
                                            text = "Tone-open digits",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (toneMomField != null) {
                                                val v = current(toneMomField)
                                                ToneOpenDigitDropdown(
                                                    label = "Momentary",
                                                    value = v,
                                                    enabled = controlsEnabled,
                                                    onSelect = { edit(toneMomField, it) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            if (toneHoldField != null) {
                                                val v = current(toneHoldField)
                                                ToneOpenDigitDropdown(
                                                    label = "Hold",
                                                    value = v,
                                                    enabled = controlsEnabled,
                                                    onSelect = { edit(toneHoldField, it) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (toneRelField != null) {
                                                val v = current(toneRelField)
                                                ToneOpenDigitDropdown(
                                                    label = "Release",
                                                    value = v,
                                                    enabled = controlsEnabled,
                                                    onSelect = { edit(toneRelField, it) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            if (tone1HrField != null) {
                                                val v = current(tone1HrField)
                                                ToneOpenDigitDropdown(
                                                    label = "Hold 1 Hr",
                                                    value = v,
                                                    enabled = controlsEnabled,
                                                    onSelect = { edit(tone1HrField, it) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                    }

                                    if (rangeFromField != null || rangeToField != null) {
                                        val rangeError = relayRangeErrors[relay]
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (rangeFromField != null) {
                                                val v = current(rangeFromField)
                                                TextField(
                                                    value = v,
                                                    onValueChange = {
                                                        edit(rangeFromField, it.filter { ch -> ch in '0'..'9' }.take(4))
                                                    },
                                                    label = { Text("Entry code from") },
                                                    singleLine = true,
                                                    enabled = controlsEnabled,
                                                    isError = rangeError != null,
                                                    supportingText = rangeError?.let { msg -> { Text(msg) } },
                                                    keyboardOptions = KeyboardOptions(
                                                        keyboardType = KeyboardType.Number
                                                    ),
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            if (rangeToField != null) {
                                                val v = current(rangeToField)
                                                TextField(
                                                    value = v,
                                                    onValueChange = {
                                                        edit(rangeToField, it.filter { ch -> ch in '0'..'9' }.take(4))
                                                    },
                                                    label = { Text("Entry code to") },
                                                    singleLine = true,
                                                    enabled = controlsEnabled,
                                                    isError = rangeError != null,
                                                    supportingText = rangeError?.let { msg -> { Text(msg) } },
                                                    keyboardOptions = KeyboardOptions(
                                                        keyboardType = KeyboardType.Number
                                                    ),
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                    }

                                    if (postalField != null || rotaryField != null) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (postalField != null) {
                                                val postalOn = current(postalField).getOrNull(relay) == '1'
                                                FilterChip(
                                                    selected = postalOn,
                                                    enabled = controlsEnabled,
                                                    onClick = {
                                                        editBit(postalField, relay, 8, !postalOn)
                                                    },
                                                    label = { Text("Postal switch") }
                                                )
                                            }
                                            if (rotaryField != null) {
                                                val rotaryOn = current(rotaryField).getOrNull(relay) == '1'
                                                FilterChip(
                                                    selected = rotaryOn,
                                                    enabled = controlsEnabled,
                                                    onClick = {
                                                        editBit(rotaryField, relay, 8, !rotaryOn)
                                                    },
                                                    label = { Text("Rotary dial 9") }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.FACILITY -> {
                        if (showFacilityCodes) {
                            items(codeFields, key = { it.key }, contentType = { "facility_code" }) { setting ->
                                val edited = draftState.settings.effectiveValue(setting.key)
                                val dirty = setting.key in edits
                                val cur = current(setting)
                                val pending = savedValue(setting) != setting.gate
                                val (pillText, pillTone) = when {
                                    dirty -> "Unsaved" to PillTone.PRIMARY
                                    pending -> "Not sent" to PillTone.SUCCESS
                                    cur.isNotBlank() -> "Active" to PillTone.SUCCESS
                                    else -> "Unused" to PillTone.NEUTRAL
                                }
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            setting.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextField(
                                            value = cur,
                                            onValueChange = {
                                                edit(setting, it.filter { ch -> ch in '0'..'9' }.take(3))
                                            },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            placeholder = { Text("—") },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.width(84.dp)
                                        )
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.HOLIDAYS -> {
                        item(key = "hol-tools", contentType = "holiday_tools") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    enabled = !readOnly && holFields.isNotEmpty(),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        val list = usHolidaysForYear(holidayYear)
                                        holFields.forEachIndexed { idx, setting ->
                                            edit(setting, list.getOrNull(idx)?.second ?: "")
                                        }
                                    }
                                ) { Text("Fill $holidayYear US Holidays") }
                                OutlinedButton(onClick = {
                                    holidayYear =
                                        if (holidayYear >=
                                            LocalDate.now().year + 2
                                        ) {
                                            LocalDate.now().year
                                        } else {
                                            holidayYear + 1
                                        }
                                }) {
                                    Text("$holidayYear")
                                }
                            }
                        }
                        if (holSwitch != null) {
                            item(key = holSwitch.key, contentType = "holiday_switch") {
                                val cur = current(holSwitch) == "Yes"
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .toggleable(
                                                    value = cur,
                                                    enabled = !readOnly,
                                                    role = Role.Switch,
                                                    onValueChange = { edit(holSwitch, if (it) "Yes" else "No") }
                                                ),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "Holidays for Security Levels (TZ4 → HOL)",
                                                style = MaterialTheme.typography.titleSmall,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Switch(checked = cur, enabled = !readOnly, onCheckedChange = null)
                                        }
                                        BOARD_FIELD_HELP["holidaysForSecurity"]?.let { help ->
                                            HelpIconButton(title = "Holidays for Security Levels", text = help)
                                        }
                                    }
                                }
                            }
                        }
                        itemsIndexed(holFields, key = { _, setting ->
                            setting.key
                        }, contentType = { _, _ -> "holiday_row" }) { idx, setting ->
                            val edited = draftState.settings.effectiveValue(setting.key)
                            val dirty = setting.key in edits
                            val cur = current(setting)
                            val pending = savedValue(setting) != setting.gate
                            val (pillText, pillTone) = when {
                                dirty -> "Unsaved" to PillTone.PRIMARY
                                pending -> "Not sent" to PillTone.SUCCESS
                                cur.isNotBlank() -> "Active" to PillTone.SUCCESS
                                else -> "Unused" to PillTone.NEUTRAL
                            }
                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    StatusPill("#${idx + 1}", tone = PillTone.NEUTRAL)
                                    MonthDayPickerField(
                                        label = "Holiday #${idx + 1}",
                                        value = cur,
                                        onValueChange = { edit(setting, it) },
                                        enabled = !readOnly,
                                        modifier = Modifier.weight(1f)
                                    )
                                    StatusPill(pillText, tone = pillTone)
                                }
                            }
                        }
                    }

                    BoardSection.SECURITY -> {
                        val securityValueOf: (String) -> String = { key ->
                            allFieldsByKey[key]?.let(::current).orEmpty()
                        }
                        fun activeCountForLevel(lvl: Int): Int = activeSecurityRowCount(lvl, dormancyCtx)
                        fun levelDisplay(lvl: Int): String {
                            val active = activeCountForLevel(lvl)
                            val num = lvl.toString().padStart(2, '0')
                            return if (active > 0) "Level $num · $active active" else "Level $num"
                        }

                        item(key = "sec-picker", contentType = "security_picker") {
                            val selectedLevelDisplay = levelDisplay(securityLevel)
                            ExposedDropdownMenuBox(
                                expanded = securityMenuOpen,
                                onExpandedChange = { securityMenuOpen = it },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                TextField(
                                    value = selectedLevelDisplay,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Security level") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = securityMenuOpen)
                                    },
                                    modifier = Modifier
                                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                        .fillMaxWidth()
                                )
                                ExposedDropdownMenu(
                                    expanded = securityMenuOpen,
                                    onDismissRequest = { securityMenuOpen = false }
                                ) {
                                    (2..30).forEach { lvl ->
                                        val itemDisplay = levelDisplay(lvl)
                                        DropdownMenuItem(
                                            text = { Text(itemDisplay) },
                                            onClick = {
                                                securityLevel = lvl
                                                securityMenuOpen = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        items(SECURITY_TIME_ZONES, key = {
                            "tz-$securityLevel-$it"
                        }, contentType = { "security_tz" }) { tz ->
                            val begin = byKey["sec${securityLevel}tz${tz}Begin"]
                            val end = byKey["sec${securityLevel}tz${tz}End"]
                            val days = byKey["sec${securityLevel}tz${tz}Days"]
                            val relays = byKey["sec${securityLevel}tz${tz}Relays"]
                            if (begin != null && end != null && days != null && relays != null) {
                                val tzLabel = if (tz == 4 && holOn) "HOL" else "TZ$tz"
                                val beginEdited = edits[begin.key]
                                val endEdited = edits[end.key]
                                val daysEdited = edits[days.key]
                                val relaysEdited = edits[relays.key]
                                val beginVal = current(begin)
                                val endVal = current(end)
                                val daysVal = current(days)
                                val relaysBits = current(relays)
                                val dirty =
                                    beginEdited != null || endEdited != null || daysEdited != null ||
                                        relaysEdited != null
                                val pending =
                                    savedValue(begin) != begin.gate ||
                                        savedValue(end) != end.gate ||
                                        savedValue(days) != days.gate ||
                                        savedValue(relays) != relays.gate
                                val floorsVal = securityValueOf("sec${securityLevel}tz${tz}Floors")
                                val hasDays = daysVal.contains('1')
                                val hasRelays = relaysBits.contains('1')
                                val hasFloors = floorsVal.isNotBlank()
                                val active = isScheduleRowActive("sec${securityLevel}tz$tz", dormancyCtx)
                                val hasAnyData =
                                    beginVal.isNotBlank() || endVal.isNotBlank() || hasDays || hasRelays || hasFloors
                                val rowDormancy = settingDormancy(begin.key, dormancyCtx)
                                    ?: settingDormancy(end.key, dormancyCtx)
                                    ?: settingDormancy(days.key, dormancyCtx)
                                    ?: settingDormancy(relays.key, dormancyCtx)
                                    ?: allFieldsByKey["sec${securityLevel}tz${tz}Floors"]
                                        ?.let { settingDormancy(it.key, dormancyCtx) }
                                val (pillText, pillTone) = scheduleRowStatusPill(
                                    dirty = dirty,
                                    pending = pending,
                                    active = active,
                                    hasAnyData = hasAnyData
                                )
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        StatusPill(tzLabel, tone = if (active) PillTone.PRIMARY else PillTone.NEUTRAL)
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                    if (rowDormancy != null) {
                                        DormantValuesNote(
                                            message = rowDormancy.reason,
                                            label = "Stored, not in use"
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TimePickerField(
                                            label = "Start",
                                            value = beginVal,
                                            onValueChange = { edit(begin, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TimePickerField(
                                            label = "End",
                                            value = endVal,
                                            onValueChange = { edit(end, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    WeekdayToggleRow(
                                        bits = daysVal,
                                        enabled = !readOnly,
                                        labelPrefix = tzLabel,
                                        onToggle = { d, on -> editBit(days, d, 7, on) }
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Relays",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (!isBinaryMask(relaysBits)) {
                                            DormantValuesNote(
                                                message = "This time zone's relays hold unrecognized raw value " +
                                                    "$relaysBits; it is kept as stored until you replace it.",
                                                label = "Unrecognized relay mask"
                                            )
                                            OutlinedButton(
                                                onClick = { replaceRaw(relays, "0".repeat(19)) },
                                                enabled = !readOnly
                                            ) {
                                                Text("Replace relays")
                                            }
                                        } else {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                availableRelays.forEach { r ->
                                                    val on = relaysBits.getOrNull(r) == '1'
                                                    val rName = relayDisplayName(relayLabels, r)
                                                    FilterChip(
                                                        selected = on,
                                                        enabled = !readOnly,
                                                        onClick = { editBit(relays, r, 19, !on) },
                                                        label = { Text(rName) },
                                                        modifier = Modifier.semantics {
                                                            contentDescription =
                                                                "$tzLabel $rName"
                                                        }
                                                    )
                                                }
                                            }
                                            val extraRelays = relaysBits.indices.filter { r ->
                                                relaysBits[r] == '1' && r !in availableRelays
                                            }
                                            if (extraRelays.isNotEmpty()) {
                                                Text(
                                                    text = "Also stored on relays ${extraRelays.joinToString(", ")}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.HOLD_OPEN -> {
                        val holdOpenRelayFields = byKey.entries
                            .filter { it.key.startsWith("holdOpenRelay") }
                            .map { it.value }
                        itemsIndexed(HOLD_OPEN_LABELS, key = { _, lbl ->
                            "ho-$lbl"
                        }, contentType = { _, _ -> "hold_open_row" }) { rowIndex, lbl ->
                            val begin = byKey["holdOpen${lbl}Begin"]
                            val end = byKey["holdOpen${lbl}End"]
                            val days = byKey["holdOpen${lbl}Days"]
                            if (begin != null && end != null && days != null) {
                                val beginVal = current(begin)
                                val endVal = current(end)
                                val daysVal = current(days)
                                val relayDirty = holdOpenRelayFields.any { f ->
                                    f.key in edits &&
                                        edits[f.key]?.getOrNull(rowIndex) != savedValue(f).getOrNull(rowIndex)
                                }
                                val relayPending = holdOpenRelayFields.any { f ->
                                    savedValue(f).getOrNull(rowIndex) != f.gate.getOrNull(rowIndex)
                                }
                                val dirty =
                                    begin.key in edits || end.key in edits || days.key in edits || relayDirty
                                val pending =
                                    savedValue(begin) != begin.gate ||
                                        savedValue(end) != end.gate ||
                                        savedValue(days) != days.gate ||
                                        relayPending
                                val hasDays = daysVal.contains('1')
                                val hasRelays = holdOpenRelayFields.any { f -> current(f).getOrNull(rowIndex) == '1' }
                                val active = isScheduleRowActive("holdOpen$lbl", dormancyCtx)
                                val hasAnyData =
                                    beginVal.isNotBlank() || endVal.isNotBlank() || hasDays || hasRelays
                                val rowDormancy = settingDormancy(begin.key, dormancyCtx)
                                    ?: settingDormancy(end.key, dormancyCtx)
                                    ?: settingDormancy(days.key, dormancyCtx)
                                val (pillText, pillTone) = scheduleRowStatusPill(
                                    dirty = dirty,
                                    pending = pending,
                                    active = active,
                                    hasAnyData = hasAnyData
                                )
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        StatusPill(
                                            if (lbl == "Hol") "HOL" else "Row #$lbl",
                                            tone = if (active) PillTone.PRIMARY else PillTone.NEUTRAL
                                        )
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                    if (rowDormancy != null) {
                                        DormantValuesNote(
                                            message = rowDormancy.reason,
                                            label = "Stored, not in use"
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TimePickerField(
                                            label = "Start",
                                            value = beginVal,
                                            onValueChange = { edit(begin, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TimePickerField(
                                            label = "End",
                                            value = endVal,
                                            onValueChange = { edit(end, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    WeekdayToggleRow(
                                        bits = daysVal,
                                        enabled = !readOnly,
                                        labelPrefix = "Row $lbl",
                                        onToggle = { d, on -> editBit(days, d, 7, on) }
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Relays",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            availableRelays.forEach { r ->
                                                val rField = byKey["holdOpenRelay$r"]
                                                if (rField != null) {
                                                    val on = current(rField).getOrNull(rowIndex) == '1'
                                                    val rName = relayDisplayName(relayLabels, r)
                                                    FilterChip(
                                                        selected = on,
                                                        enabled = !readOnly,
                                                        onClick = { editBit(rField, rowIndex, 8, !on) },
                                                        label = { Text(rName) },
                                                        modifier = Modifier.semantics {
                                                            contentDescription =
                                                                "Row $lbl $rName"
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                        val extraRelays = holdOpenRelayFields.mapNotNull { f ->
                                            f.key.removePrefix("holdOpenRelay").toIntOrNull()?.takeIf {
                                                it !in availableRelays && current(f).getOrNull(rowIndex) == '1'
                                            }
                                        }.sorted()
                                        if (extraRelays.isNotEmpty()) {
                                            Text(
                                                text = "Also stored on relays ${extraRelays.joinToString(", ")}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.APB -> {
                        val schedDaysField = byKey["apbScheduleDays"]
                        val schedTimeField = byKey["apbScheduleTime"]

                        items(
                            visibleApbFields,
                            key = { it.key },
                            contentType = {
                                when (it.key) {
                                    "apbMode", "apbRelaysIn", "apbRelaysOut", "apbCounterEvery" -> "apb_chips"
                                    "apbResyncAll" -> "apb_switch"
                                    "apbScheduleEnabled" -> "apb_schedule"
                                    else -> "apb_text"
                                }
                            }
                        ) { setting ->
                            val edited = draftState.settings.effectiveValue(setting.key)
                            val dirty = setting.key in edits
                            val cur = current(setting)
                            val pending = savedValue(setting) != setting.gate
                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (setting.key == "apbResyncAll" || setting.key == "apbScheduleEnabled") {
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .toggleable(
                                                    value = cur == "Yes",
                                                    enabled = !readOnly,
                                                    role = Role.Switch,
                                                    onValueChange = { edit(setting, if (it) "Yes" else "No") }
                                                ),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                setting.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Switch(
                                                checked = cur == "Yes",
                                                enabled = !readOnly,
                                                onCheckedChange = null
                                            )
                                        }
                                        BOARD_FIELD_HELP[setting.key]?.let { help ->
                                            HelpIconButton(title = setting.name, text = help)
                                        }
                                    } else {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                setting.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            BOARD_FIELD_HELP[setting.key]?.let { help ->
                                                HelpIconButton(title = setting.name, text = help)
                                            }
                                        }
                                        if (dirty || pending) {
                                            StatusPill(
                                                if (dirty) "Unsaved" else "Not sent",
                                                tone = if (dirty) PillTone.PRIMARY else PillTone.SUCCESS
                                            )
                                        }
                                    }
                                }
                                val apbNote = setting.note
                                if (!apbNote.isNullOrBlank()) {
                                    Text(
                                        apbNote,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                val apbDormancy = settingDormancy(setting.key, dormancyCtx)
                                if (apbDormancy != null) {
                                    DormantValuesNote(
                                        message = apbDormancy.reason,
                                        label = "Stored, not in use"
                                    )
                                } else if (setting.key == "apbMode" && cur.startsWith("? (")) {
                                    DormantValuesNote(
                                        message = "Anti-Pass Back mode holds unrecognized raw value $cur; " +
                                            "it is kept as stored until you choose a standard mode.",
                                        label = "Unrecognized mode"
                                    )
                                }
                                when (setting.key) {
                                    "apbMode" -> {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            APB_MODE_OPTIONS.forEach { mode ->
                                                FilterChip(
                                                    selected = cur == mode,
                                                    enabled = !readOnly,
                                                    onClick = { edit(setting, mode) },
                                                    label = { Text(mode) }
                                                )
                                            }
                                        }
                                    }

                                    "apbRelaysIn", "apbRelaysOut" -> {
                                        if (cur.startsWith("? (")) {
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                DormantValuesNote(
                                                    message = "${setting.name} holds unrecognized raw value $cur; " +
                                                        "it is kept as stored until you replace it.",
                                                    label = "Unrecognized relay list"
                                                )
                                                OutlinedButton(
                                                    onClick = { replaceRaw(setting, "") },
                                                    enabled = !readOnly
                                                ) {
                                                    Text("Replace relays")
                                                }
                                            }
                                        } else {
                                            val selectedRelays = parseApbRelays(cur).toSet()
                                            val extraRelays = selectedRelays.filter { it !in availableRelays }.sorted()
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    availableRelays.forEach { relay ->
                                                        val on = relay in selectedRelays
                                                        val rName = relayDisplayName(relayLabels, relay)
                                                        FilterChip(
                                                            selected = on,
                                                            enabled = !readOnly &&
                                                                (on || selectedRelays.size < MAX_APB_RELAYS),
                                                            onClick = { editRelayCsv(setting, relay, !on) },
                                                            label = { Text(rName) },
                                                            modifier = Modifier.semantics {
                                                                contentDescription =
                                                                    "${setting.name} $rName"
                                                            }
                                                        )
                                                    }
                                                }
                                                if (extraRelays.isNotEmpty()) {
                                                    Text(
                                                        text = "Also stored on relays " +
                                                            extraRelays.joinToString(", "),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    "apbCounterEvery" -> {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            APB_COUNTER_OPTIONS.forEach { opt ->
                                                FilterChip(
                                                    selected = cur == opt,
                                                    enabled = !readOnly,
                                                    onClick = { edit(setting, opt) },
                                                    label = { Text(opt) }
                                                )
                                            }
                                        }
                                    }

                                    "apbCounterReset" -> {
                                        TextField(
                                            value = cur,
                                            onValueChange = {
                                                edit(setting, it.filter { ch -> ch in '0'..'9' }.take(5))
                                            },
                                            placeholder = { Text("0–65535") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    "apbResyncAll" -> Unit

                                    "apbScheduleEnabled" -> {
                                        if (cur == "Yes" || "apbScheduleDays" in edits || "apbScheduleTime" in edits) {
                                            if (schedTimeField != null) {
                                                val schedTimeVal = current(schedTimeField)
                                                TimePickerField(
                                                    label = "Re-Sync time",
                                                    value = schedTimeVal,
                                                    onValueChange = { edit(schedTimeField, it) },
                                                    enabled = !readOnly,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                            if (schedDaysField != null) {
                                                val schedDaysVal = current(schedDaysField)
                                                WeekdayToggleRow(
                                                    bits = schedDaysVal,
                                                    enabled = !readOnly,
                                                    labelPrefix = "Re-Sync",
                                                    onToggle = { d, on -> editBit(schedDaysField, d, 7, on) }
                                                )
                                            }
                                        }
                                    }

                                    "apbResyncList" -> {
                                        val parsedSlots = parseResyncSlots(cur)
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (parsedSlots == null) {
                                                val rawNote =
                                                    "The Re-Sync List holds unrecognized raw value $cur; " +
                                                        "it is kept as stored until you replace it."
                                                DormantValuesNote(
                                                    message = rawNote,
                                                    label = "Unrecognized list"
                                                )
                                                OutlinedButton(
                                                    onClick = { edit(setting, "") },
                                                    enabled = !readOnly
                                                ) {
                                                    Text("Replace list")
                                                }
                                            } else {
                                                parsedSlots.forEachIndexed { idx, slotValue ->
                                                    TextField(
                                                        value = slotValue,
                                                        onValueChange = { raw ->
                                                            val normalized =
                                                                normalizeResyncSlotInput(raw.trim())
                                                                    ?: return@TextField
                                                            editResyncSlot(setting, idx, normalized)
                                                        },
                                                        label = { Text("Device ${idx + 1}") },
                                                        placeholder = { Text("1–$APB_RESYNC_DEVICE_MAX") },
                                                        singleLine = true,
                                                        enabled = !readOnly,
                                                        keyboardOptions = KeyboardOptions(
                                                            keyboardType = KeyboardType.Number
                                                        ),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    else -> if (setting.editable) {
                                        val apbMaxLen = setting.maxLength
                                        TextField(
                                            value = cur,
                                            onValueChange = {
                                                edit(
                                                    setting,
                                                    if (apbMaxLen !=
                                                        null
                                                    ) {
                                                        it.take(apbMaxLen)
                                                    } else {
                                                        it
                                                    }
                                                )
                                            },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.ELEVATOR_REF -> {
                        items(ELEVATOR_REFS, key = { "er-$it" }, contentType = { "elevator_ref_row" }) { ref ->
                            val elevsField = byKey["elevator${ref}Elevators"]
                            val timeField = byKey["elevator${ref}Time"]
                            if (elevsField != null && timeField != null) {
                                val elevsEdited = edits[elevsField.key]
                                val timeEdited = edits[timeField.key]
                                val elevsBits = current(elevsField)
                                val timeVal = current(timeField)
                                val dirty = elevsEdited != null || timeEdited != null
                                val pending = savedValue(elevsField) != elevsField.gate ||
                                    savedValue(timeField) != timeField.gate
                                val status = elevatorRefStatus(elevsBits, timeVal)
                                val active = status == "Active"
                                val halfSet = status == "Stored, not in use"
                                val (pillText, pillTone) = when {
                                    dirty -> "Unsaved" to PillTone.PRIMARY
                                    pending -> "Not sent" to PillTone.SUCCESS
                                    active -> "Active" to PillTone.SUCCESS
                                    else -> status to PillTone.NEUTRAL
                                }
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        StatusPill("ER$ref", tone = if (active) PillTone.PRIMARY else PillTone.NEUTRAL)
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                    if (halfSet) {
                                        val reason = if (!elevsBits.contains('1')) {
                                            "Select at least one elevator for this reference to take effect."
                                        } else {
                                            "Set a floor button duration (seconds) for this reference to take effect."
                                        }
                                        DormantValuesNote(message = reason, label = "Stored, not in use")
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Elevators (1–8)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            ELEVATOR_NUMBERS.forEach { elevNum ->
                                                val bitIdx = elevNum - 1
                                                val on = elevsBits.getOrNull(bitIdx) == '1'
                                                FilterChip(
                                                    selected = on,
                                                    enabled = !readOnly,
                                                    onClick = { editBit(elevsField, bitIdx, 8, !on) },
                                                    label = { Text("$elevNum") },
                                                    modifier = Modifier.semantics {
                                                        contentDescription =
                                                            "ER$ref elevator $elevNum"
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    TextField(
                                        value = timeVal,
                                        onValueChange = { edit(timeField, it.filter { ch -> ch in '0'..'9' }.take(3)) },
                                        label = { Text("Floor button duration (seconds)") },
                                        singleLine = true,
                                        enabled = !readOnly,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    BoardSection.RELAY_ELEVATOR -> {
                        items(elevatorRelays, key = {
                            "rel-elev-$it"
                        }, contentType = { "relay_elevator_row" }) { relay ->
                            val elevsField = byKey["relay${relay}Elevators"]
                            if (elevsField != null) {
                                val elevsEdited = edits[elevsField.key]
                                val elevsBits = current(elevsField)
                                val dirty = elevsEdited != null
                                val pending = savedValue(elevsField) != elevsField.gate
                                val active = elevsBits.contains('1')
                                val rName = relayDisplayName(relayLabels, relay)
                                val (pillText, pillTone) = when {
                                    dirty -> "Unsaved" to PillTone.PRIMARY
                                    pending -> "Not sent" to PillTone.SUCCESS
                                    active -> "Active" to PillTone.SUCCESS
                                    else -> "Unused" to PillTone.NEUTRAL
                                }
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            rName,
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                    settingDormancy(elevsField.key, dormancyCtx)?.let { dormant ->
                                        DormantValuesNote(message = dormant.reason, label = "Stored, not in use")
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Elevators (1–8)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            ELEVATOR_NUMBERS.forEach { elevNum ->
                                                val bitIdx = elevNum - 1
                                                val on = elevsBits.getOrNull(bitIdx) == '1'
                                                FilterChip(
                                                    selected = on,
                                                    enabled =
                                                        !readOnly && elevsField.key !in draftState.settings.lockedKeys,
                                                    onClick = { editBit(elevsField, bitIdx, 8, !on) },
                                                    label = { Text("$elevNum") },
                                                    modifier = Modifier.semantics {
                                                        contentDescription =
                                                            "$rName elevator $elevNum"
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.DEVICE_ASSOCIATION -> {
                        if (deviceStates.isEmpty()) {
                            item(key = "device-assoc-empty", contentType = "device_assoc_empty") {
                                BubbleCard {
                                    Text(
                                        text = "No device associations configured yet.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            val listVersion = draftState.deviceListVersion
                            itemsIndexed(
                                items = deviceStates,
                                key = { idx, _ -> "device-assoc-$idx" },
                                contentType = { _, _ -> "device_assoc_row" }
                            ) { idx, row ->
                                DeviceAssociationRow(
                                    index = idx,
                                    row = row,
                                    enabled = !readOnly && !savingDevices,
                                    onChange = { updated ->
                                        draftVm.replaceDevice(listVersion, idx, updated)
                                    },
                                    onRemove = {
                                        draftVm.removeDevice(listVersion, idx)
                                    }
                                )
                            }
                        }
                        if (!readOnly) {
                            item(key = "device-assoc-actions", contentType = "device_assoc_actions") {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (deviceStates.size < MAX_DEVICE_ASSOCIATIONS) {
                                        OutlinedButton(
                                            enabled = !savingDevices,
                                            onClick = { draftVm.addDevice() },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(
                                                Icons.Rounded.Add,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                            Text("Add device association")
                                        }
                                    }
                                    Button(
                                        enabled = draftState.hasPrefsBaseline &&
                                            !draftState.prefsSaving &&
                                            devicesDirty,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            draftVm.saveDevices(
                                                api = api,
                                                gatePhone = gatePhone,
                                                allNamedRelays = allNamedRelays,
                                                isSeries1812 = is1812
                                            )
                                        }
                                    ) { Text(if (savingDevices) "Saving…" else "Save device association") }
                                }
                            }
                        }
                    }

                    BoardSection.DISPLAY, BoardSection.SYSTEM -> {
                        if (activeSection == BoardSection.DISPLAY) {
                            item(key = "display-mode", contentType = "display_mode") {
                                BubbleCard {
                                    Text("LCD Message Layout", style = MaterialTheme.typography.titleSmall)
                                    SingleChoiceSegmentedButtonRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        space = 2.dp
                                    ) {
                                        DisplayLayoutMode.entries.forEachIndexed { idx, mode ->
                                            val modeFields = visibleFields.filter { it.group == mode.groupName }
                                            val modeDirty = modeFields.any { it.key in edits }
                                            val modePending = modeFields.any { savedValue(it) != it.gate }
                                            val showOtherBadge = mode != displayMode && (modeDirty || modePending)
                                            val badgeDesc = when {
                                                modeDirty -> "unsaved changes"
                                                modePending -> "unsent changes"
                                                else -> null
                                            }
                                            SegmentedButton(
                                                selected = displayMode == mode,
                                                onClick = { displayMode = mode },
                                                shape = SegmentedButtonDefaults.itemShape(
                                                    index = idx,
                                                    count = DisplayLayoutMode.entries.size
                                                ),
                                                border = NO_BOARD_SEGMENT_BORDER,
                                                colors = SegmentedButtonDefaults.colors(
                                                    inactiveContainerColor =
                                                        MaterialTheme.colorScheme.surfaceContainerHighest,
                                                    activeBorderColor = Color.Transparent,
                                                    inactiveBorderColor = Color.Transparent
                                                ),
                                                label = {
                                                    Text(
                                                        text = if (showOtherBadge) "${mode.label} •" else mode.label,
                                                        maxLines = 1,
                                                        modifier = if (showOtherBadge && badgeDesc != null) {
                                                            Modifier.semantics {
                                                                contentDescription = "${mode.label}, $badgeDesc"
                                                            }
                                                        } else {
                                                            Modifier
                                                        }
                                                    )
                                                }
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Switch between 2-line (Single Line) and 8-line display messages. " +
                                            "Defaults to the layout currently populated on the gate.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        items(
                            sectionFields,
                            key = { it.key },
                            contentType = { if (it.editable) "setting_editable" else "setting_readonly" }
                        ) { setting ->
                            val edited = draftState.settings.effectiveValue(setting.key)
                            val dirty = setting.key in edits
                            val cur = current(setting)
                            val pending = savedValue(setting) != setting.gate
                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            setting.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        BOARD_FIELD_HELP[setting.key]?.let { help ->
                                            HelpIconButton(title = setting.name, text = help)
                                        }
                                    }
                                    if (!setting.editable) {
                                        StatusPill(cur.ifBlank { "—" }, tone = PillTone.NEUTRAL)
                                    } else if (dirty || pending) {
                                        StatusPill(
                                            if (dirty) "Unsaved" else "Not sent",
                                            tone = if (dirty) PillTone.PRIMARY else PillTone.SUCCESS
                                        )
                                    }
                                }
                                val sysNote = setting.note
                                if (!sysNote.isNullOrBlank()) {
                                    Text(
                                        sysNote,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                settingDormancy(setting.key, dormancyCtx)?.let { dormant ->
                                    DormantValuesNote(message = dormant.reason, label = "Stored, not in use")
                                }
                                if (setting.editable) {
                                    when (setting.key) {
                                        "outsideLineDigit" -> TextField(
                                            value = cur,
                                            onValueChange = {
                                                edit(setting, it.filter { ch -> ch in '0'..'9' }.take(1))
                                            },
                                            placeholder = { Text("0–9 (or blank)") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        "talkTime" -> TextField(
                                            value = cur,
                                            onValueChange = {
                                                edit(setting, it.filter { ch -> ch in '0'..'9' || ch == ':' }.take(5))
                                            },
                                            placeholder = { Text("m:ss (e.g. 1:30)") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Ascii,
                                                autoCorrectEnabled = false
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        else -> TextField(
                                            value = cur,
                                            onValueChange = { next ->
                                                edit(setting, sanitizeSettingTextInput(next, setting.maxLength))
                                            },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
