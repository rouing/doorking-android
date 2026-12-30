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
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.GateTrackerDto
import com.doorking.gate.core.network.SERIES1812_RELAY_COUNT
import com.doorking.gate.core.network.SettingsSaveReply
import com.doorking.gate.core.network.relayNameMaxLength
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.HelpIconButton
import com.doorking.gate.core.ui.components.MonthDayPickerField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.TimePickerField
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal suspend fun saveBoardSettingsChecked(
    api: DoorkingApi,
    gatePhone: String,
    payload: Map<String, String>
): SettingsSaveReply = api.saveSettings(gatePhone, payload)

/** Strips non-printable ASCII and applies the server-reported max length for text settings. */
internal fun sanitizeSettingTextInput(input: String, maxLength: Int?): String {
    val ascii = input.filter { ch -> ch in ' '..'~' }
    return if (maxLength != null) ascii.take(maxLength) else ascii
}

/** Removes keys whose current draft value still equals the submitted snapshot so in-flight edits survive. */
internal fun pruneSavedEdits(edits: MutableMap<String, String>, submittedEdits: Map<String, String>) {
    submittedEdits.forEach { (key, submittedVal) ->
        if (edits[key] == submittedVal) edits.remove(key)
    }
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
    elevatorsEnabled: Boolean = false,
    systemFamily: String = GateSystemFamilies.SERIES30,
    capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    openableRelays: List<Int>? = null,
    onDraftChange: (SettingsDraftActions?) -> Unit,
    onMessage: (String) -> Unit = {},
    onSavedToWorkingCopy: () -> Unit,
    onReloadGate: () -> Unit = onSavedToWorkingCopy
) {
    var boardInfo by remember(gatePhone) { mutableStateOf<BoardInfoDto?>(null) }
    var replySystemFamily by remember(gatePhone) { mutableStateOf<String?>(null) }
    var fields by remember { mutableStateOf<List<GateSettingRowDto>>(emptyList()) }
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
    val availableRelays = remember(capabilities, openableRelays) {
        GateRelayFilter.filter(capabilities, openableRelays.orEmpty())
    }
    val allNamedRelays = remember(availableRelays, is1812, effectiveMaxRelays, capabilities) {
        val raw = if (is1812) {
            (0 until effectiveMaxRelays).toList()
        } else {
            (BOARD_RELAYS_BASE + availableRelays).distinct().sorted()
        }
        capabilities.filterRelays(raw)
    }
    var showElevators by remember(gatePhone, elevatorsEnabled) { mutableStateOf(elevatorsEnabled) }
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
    var section by remember(initialSection) { mutableStateOf(initialSection) }
    val activeSection = if (section in visibleSections) section else visibleSections.first()
    val groups1812 = remember(visibleFields) {
        val present = visibleFields.map { it.group }.toSet()
        val ordered = SERIES1812_SETTING_GROUPS.filter { it in present }
        ordered + present.filter { it !in ordered }
    }
    var activeGroup1812 by remember(gatePhone) { mutableStateOf(SERIES1812_SETTING_GROUPS.first()) }
    val resolvedGroup1812 = if (activeGroup1812 in groups1812) activeGroup1812 else groups1812.firstOrNull().orEmpty()
    val fwNotices = remember(boardInfo) { boardInfo?.notices.orEmpty().map { it.message } }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    val edits = remember { mutableStateMapOf<String, String>() }
    val relayNameDrafts = remember(gatePhone) { mutableStateMapOf<Int, String>() }
    var loadedRelayLabels by remember(gatePhone) { mutableStateOf(relayLabels) }
    var savingRelayLabel by remember { mutableStateOf<Int?>(null) }
    val initialDeviceRanges = remember(gatePhone) { nonEmptyDeviceRanges(prefs.deviceAssociation) }
    var loadedDeviceBaseline by remember(gatePhone) { mutableStateOf(initialDeviceRanges) }
    val deviceStates = remember(gatePhone) {
        mutableStateListOf<DeviceRangeFormState>().apply { addAll(initialDeviceRanges) }
    }
    var savingDevices by remember(gatePhone) { mutableStateOf(false) }
    var securityLevel by remember { mutableIntStateOf(2) }
    var securityMenuOpen by remember { mutableStateOf(false) }
    var displayMode by remember { mutableStateOf(DisplayLayoutMode.TWO_LINE) }
    var displayModeInitialized by remember(gatePhone) { mutableStateOf(false) }
    var holidayYear by remember { mutableIntStateOf(LocalDate.now().year) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(relayLabels, allNamedRelays) {
        allNamedRelays.forEach { r ->
            val key = r.toString()
            val prevSaved = loadedRelayLabels[key].orEmpty()
            val nextSaved = relayLabels[key].orEmpty()
            val existing = relayNameDrafts[r]
            if (existing == null || existing == prevSaved) {
                relayNameDrafts[r] = nextSaved
            }
        }
        loadedRelayLabels = relayLabels
    }

    LaunchedEffect(gatePhone, prefs.deviceAssociation) {
        val incoming = nonEmptyDeviceRanges(prefs.deviceAssociation)
        if (deviceStates.toList() == loadedDeviceBaseline) {
            deviceStates.clear()
            deviceStates.addAll(incoming)
        }
        loadedDeviceBaseline = incoming
    }

    suspend fun load(initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        loadError = null
        runCatchingNonFatal {
            val reply = api.getSettings(gatePhone)
            val prefsResult = runCatchingNonFatal { api.getPrefs(gatePhone) }
            reply to prefsResult
        }
            .onSuccess { (reply, prefsResult) ->
                fields = reply.fields
                boardInfo = reply.boardInfo
                replySystemFamily = reply.systemFamily
                val loadedPrefs = prefsResult.getOrNull()
                if (loadedPrefs != null) {
                    loadedPrefs.features?.elevators?.let { showElevators = it }
                    val incoming = nonEmptyDeviceRanges(loadedPrefs.deviceAssociation)
                    if (deviceStates.toList() == loadedDeviceBaseline) {
                        deviceStates.clear()
                        deviceStates.addAll(incoming)
                    }
                    loadedDeviceBaseline = incoming
                } else {
                    val prefsErr = prefsResult.exceptionOrNull()
                    if (prefsErr != null) {
                        loadError =
                            "Loaded settings, but preferences failed: ${ApiClientFactory.parseErrorMessage(prefsErr)}"
                    }
                }
                if (!displayModeInitialized) {
                    displayMode = detectInitialDisplayLayout(reply.fields)
                    displayModeInitialized = true
                }
                if (initial) {
                    edits.clear()
                }
                loading = false
                refreshing = false
            }
            .onFailure {
                loadError = ApiClientFactory.parseErrorMessage(it)
                loading = false
                refreshing = false
            }
    }

    LaunchedEffect(gatePhone) { load(initial = true) }

    fun current(f: GateSettingRowDto): String = edits[f.key] ?: f.value
    fun edit(f: GateSettingRowDto, next: String) {
        if (controlsReadOnly || !f.editable) return
        if (shouldSubmitSecretEdit(f, next)) edits[f.key] = next else edits.remove(f.key)
    }

    val visibleEntryCodeRelays = remember(visibleFields) {
        val keys = visibleFields.map { it.key }.toSet()
        BOARD_RELAYS_BASE.filter { r ->
            "relay${r}EntryCodeRangeFrom" in keys || "relay${r}EntryCodeRangeTo" in keys
        }.toSet()
    }
    val touchedEntryCodeRelays by remember {
        computedStateOf {
            BOARD_RELAYS_BASE.filter { r ->
                edits.containsKey("relay${r}EntryCodeRangeFrom") ||
                    edits.containsKey("relay${r}EntryCodeRangeTo")
            }.toSet()
        }
    }
    val relayRangeErrors by remember(fields, visibleEntryCodeRelays) {
        computedStateOf {
            if (touchedEntryCodeRelays.isEmpty()) {
                emptyMap()
            } else {
                val baseByKey = fields.associateBy { it.key }
                val effective = buildMap {
                    BOARD_RELAYS_BASE.forEach { r ->
                        for (suffix in listOf("From", "To")) {
                            val key = "relay${r}EntryCodeRange$suffix"
                            if (edits.containsKey(key)) {
                                put(key, edits[key].orEmpty())
                            } else {
                                baseByKey[key]?.let { put(key, it.value) }
                            }
                        }
                    }
                }
                validateRelayEntryCodeRanges(effective, touchedEntryCodeRelays, visibleEntryCodeRelays)
            }
        }
    }

    val saveDraft: () -> Unit = {
        if (!controlsReadOnly) {
            val submittedEdits = edits.toMap()
            val payload = stripMaskedSecretEdits(fields, submittedEdits)
            val submittedRelayDrafts = if (is1812) {
                emptyMap()
            } else {
                allNamedRelays.mapNotNull { r ->
                    val saved = loadedRelayLabels[r.toString()].orEmpty()
                    val draft = relayNameDrafts[r] ?: saved
                    if (draft.trim() != saved.trim()) r to draft else null
                }.toMap()
            }
            val submittedDevicesSnapshot =
                if (deviceStates.toList() != loadedDeviceBaseline) deviceStates.toList() else null
            val prefsPatch = buildBoardPrefsPatch(
                dirtyRelayNames = submittedRelayDrafts,
                devices = submittedDevicesSnapshot,
                isSeries1812 = is1812
            )
            if (payload.isNotEmpty() || prefsPatch != null) {
                val fieldByKey = fields.associateBy { it.key }
                val rangeError = if (payload.isNotEmpty()) relayRangeErrors.values.firstOrNull() else null
                val firstError = rangeError ?: payload.entries.firstNotNullOfOrNull { (key, value) ->
                    val row = fieldByKey[key] ?: return@firstNotNullOfOrNull null
                    val msg = validateSettingValue1812(row, value, effectiveMaxRelays)
                    if (msg != null) "${row.name}: $msg" else null
                }
                if (firstError != null) {
                    saveError = firstError
                } else {
                    saveError = null
                    scope.launch {
                        val result = saveBoardDraft(api, gatePhone, payload, prefsPatch)
                        if (result.settingsSaved) {
                            pruneSavedEdits(edits, submittedEdits)
                        }
                        if (result.prefsSaved) {
                            if (submittedRelayDrafts.isNotEmpty()) {
                                loadedRelayLabels = pruneSavedRelayDrafts(
                                    relayNameDrafts,
                                    loadedRelayLabels,
                                    submittedRelayDrafts
                                )
                            }
                            if (submittedDevicesSnapshot != null) {
                                val cleaned = cleanDeviceRanges(submittedDevicesSnapshot)
                                loadedDeviceBaseline = cleaned
                                if (shouldApplySavedDevices(deviceStates.toList(), submittedDevicesSnapshot)) {
                                    deviceStates.clear()
                                    deviceStates.addAll(cleaned)
                                }
                            }
                        }
                        saveError = result.errorMessage
                        if (result.anySaved) {
                            val msg = when {
                                result.settingsSaved && result.prefsSaved ->
                                    "Saved settings and gate preferences."

                                result.settingsSaved ->
                                    "Saved to working copy (blocks: ${result.changedBlocks.joinToString(
                                        ", "
                                    ).ifBlank { "none" }})."

                                submittedRelayDrafts.isNotEmpty() && submittedDevicesSnapshot != null ->
                                    "Relay labels and device associations saved."

                                submittedDevicesSnapshot != null ->
                                    "Device association saved."

                                else ->
                                    "Relay name(s) saved."
                            }
                            onMessage(msg)
                            if (result.prefsSaved && submittedDevicesSnapshot != null) {
                                onReloadGate()
                            } else {
                                onSavedToWorkingCopy()
                            }
                            if (result.settingsSaved) {
                                load()
                            }
                        }
                    }
                }
            }
        }
    }

    val discardDraft: () -> Unit = {
        edits.clear()
        allNamedRelays.forEach { r ->
            relayNameDrafts[r] = loadedRelayLabels[r.toString()].orEmpty()
        }
        deviceStates.clear()
        deviceStates.addAll(loadedDeviceBaseline)
        saveError = null
    }

    // Surface Save (green) / Discard (red) to the Gate bottom sheet whenever this screen is open.
    val dirtyRelayCount by remember(allNamedRelays, loadedRelayLabels, is1812) {
        computedStateOf {
            if (is1812) {
                0
            } else {
                allNamedRelays.count { r ->
                    val saved = loadedRelayLabels[r.toString()].orEmpty().trim()
                    val draft = relayNameDrafts[r] ?: saved
                    draft.trim() != saved
                }
            }
        }
    }
    val devicesDirty by remember(loadedDeviceBaseline) {
        computedStateOf { deviceStates.toList() != loadedDeviceBaseline }
    }
    val unsavedCount by remember(allNamedRelays, is1812) {
        computedStateOf { edits.size + dirtyRelayCount + if (devicesDirty) 1 else 0 }
    }
    val canSaveDraft = relayRangeErrors.isEmpty()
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
    val facilityEnabled by remember(facilityToggleField) {
        computedStateOf {
            facilityToggleField?.let { (edits[it.key] ?: it.value) == "Yes" } ?: false
        }
    }
    val holidaysForSecurityField =
        remember(visibleFields) { visibleFields.firstOrNull { it.key == "holidaysForSecurity" } }
    val holOn by remember(holidaysForSecurityField) {
        computedStateOf {
            holidaysForSecurityField?.let { (edits[it.key] ?: it.value) == "Yes" } ?: false
        }
    }
    val apbModeField = remember(byKey) { byKey["apbMode"] }
    val apbOn by remember(activeSection, apbModeField) {
        computedStateOf {
            activeSection == BoardSection.APB && apbModeField != null &&
                (edits[apbModeField.key] ?: apbModeField.value) != "Off"
        }
    }
    val apbResyncAllField = remember(byKey) { byKey["apbResyncAll"] }
    val resyncAllOn by remember(activeSection, apbResyncAllField) {
        computedStateOf {
            activeSection == BoardSection.APB && apbResyncAllField != null &&
                (edits[apbResyncAllField.key] ?: apbResyncAllField.value) == "Yes"
        }
    }
    val visibleApbFields = remember(activeSection, sectionFields, apbOn, resyncAllOn) {
        if (activeSection != BoardSection.APB) {
            emptyList()
        } else {
            sectionFields.filter { setting ->
                when (setting.key) {
                    "apbMode" -> true

                    "apbScheduleDays", "apbScheduleTime" -> false

                    // rendered inside combined apbScheduleEnabled card
                    "apbResyncList" -> apbOn && resyncAllOn

                    else -> apbOn
                }
            }
        }
    }

    fun clearTarget(f: GateSettingRowDto): String? = when (activeSection) {
        BoardSection.FACILITY -> if (f.key == "facilityEnabled") "No" else ""

        BoardSection.HOLIDAYS -> if (f.key == "holidaysForSecurity") null else ""

        BoardSection.HOLD_OPEN -> when {
            f.key.endsWith("Begin") || f.key.endsWith("End") || f.key.endsWith("Days") -> ""
            f.key.startsWith("holdOpenRelay") -> "00000000"
            else -> null
        }

        BoardSection.ELEVATOR_REF -> when {
            f.key.endsWith("Elevators") -> "00000000"
            f.key.endsWith("Time") -> ""
            else -> null
        }

        BoardSection.RELAY_ELEVATOR -> if (f.key.endsWith("Elevators")) "00000000" else null

        else -> null
    }

    val supportsClear = activeSection in CLEARABLE_BOARD_SECTIONS
    val canClear by remember(sectionFields, activeSection, readOnly) {
        computedStateOf {
            if (readOnly || !supportsClear) return@computedStateOf false
            sectionFields.any { f ->
                val cleared = clearTarget(f)
                cleared != null && (edits[f.key] ?: f.value) != cleared
            }
        }
    }

    if (loading && fields.isEmpty()) {
        FullScreenLoading(label = "Loading gate settings…")
        return
    }

    if (is1812) {
        val groupFields = remember(visibleFields, resolvedGroup1812) {
            visibleFields.filter { it.group == resolvedGroup1812 }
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

                    items(groupFields, key = { it.key }, contentType = { "schema_setting" }) { setting ->
                        SchemaSettingFieldCard(
                            setting = setting,
                            value = current(setting),
                            dirty = edits.containsKey(setting.key),
                            readOnly = controlsReadOnly,
                            boardInfo = boardInfo,
                            maxRelays = effectiveMaxRelays,
                            relayLabels = relayLabels,
                            onValueChange = { next -> edit(setting, next) }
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

                when (activeSection) {
                    BoardSection.RELAYS -> {
                        val postalField = byKey["relayPostalSwitch"]
                        val rotaryField = byKey["relayRotaryDial9"]

                        items(allNamedRelays, key = {
                            "relay-card-$it"
                        }, contentType = { "relay_setting_card" }) { relay ->
                            val isLocked = tracker?.enabled == true &&
                                ((relay == 2 && tracker.tracker2) || (relay == 1 && tracker.tracker1))
                            val savedLabel = relayLabels[relay.toString()].orEmpty()
                            val draftLabel = relayNameDrafts[relay] ?: savedLabel
                            val labelChanged = draftLabel.trim() != savedLabel.trim()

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
                            val pending = relayBoardFields.any { it.value != it.gate }

                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            relayDisplayName(relayLabels, relay),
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
                                        onValueChange = { relayNameDrafts[relay] = it.take(relayMaxLen) },
                                        label = { Text("Relay name") },
                                        placeholder = { Text("Relay $relay") },
                                        singleLine = true,
                                        enabled = !controlsReadOnly && savingRelayLabel != relay,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (!readOnly) {
                                        Button(
                                            enabled = labelChanged && savingRelayLabel == null,
                                            onClick = {
                                                val submittedRaw = draftLabel
                                                val body = buildBoardPrefsPatch(
                                                    dirtyRelayNames = mapOf(relay to submittedRaw),
                                                    devices = null,
                                                    isSeries1812 = is1812
                                                ) ?: return@Button
                                                savingRelayLabel = relay
                                                saveError = null
                                                scope.launch {
                                                    runCatchingNonFatal {
                                                        api.updatePrefs(gatePhone, body)
                                                    }
                                                        .onSuccess {
                                                            loadedRelayLabels = pruneSavedRelayDrafts(
                                                                relayNameDrafts,
                                                                loadedRelayLabels,
                                                                mapOf(relay to submittedRaw)
                                                            )
                                                            onMessage("Relay $relay name saved.")
                                                            onSavedToWorkingCopy()
                                                        }
                                                        .onFailure {
                                                            saveError = ApiClientFactory.parseErrorMessage(it)
                                                        }
                                                    savingRelayLabel = null
                                                }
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
                                        val timeVal by remember(timeField.key, timeField.value) {
                                            computedStateOf { edits[timeField.key] ?: timeField.value }
                                        }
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
                                                val v by remember(toneMomField.key, toneMomField.value) {
                                                    computedStateOf { edits[toneMomField.key] ?: toneMomField.value }
                                                }
                                                ToneOpenDigitDropdown(
                                                    label = "Momentary",
                                                    value = v,
                                                    enabled = controlsEnabled,
                                                    onSelect = { edit(toneMomField, it) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            if (toneHoldField != null) {
                                                val v by remember(toneHoldField.key, toneHoldField.value) {
                                                    computedStateOf { edits[toneHoldField.key] ?: toneHoldField.value }
                                                }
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
                                                val v by remember(toneRelField.key, toneRelField.value) {
                                                    computedStateOf { edits[toneRelField.key] ?: toneRelField.value }
                                                }
                                                ToneOpenDigitDropdown(
                                                    label = "Release",
                                                    value = v,
                                                    enabled = controlsEnabled,
                                                    onSelect = { edit(toneRelField, it) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            if (tone1HrField != null) {
                                                val v by remember(tone1HrField.key, tone1HrField.value) {
                                                    computedStateOf { edits[tone1HrField.key] ?: tone1HrField.value }
                                                }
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
                                                val v by remember(rangeFromField.key, rangeFromField.value) {
                                                    computedStateOf {
                                                        edits[rangeFromField.key] ?: rangeFromField.value
                                                    }
                                                }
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
                                                val v by remember(rangeToField.key, rangeToField.value) {
                                                    computedStateOf { edits[rangeToField.key] ?: rangeToField.value }
                                                }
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
                                                val postalOn by remember(postalField.key, postalField.value, relay) {
                                                    computedStateOf {
                                                        (edits[postalField.key] ?: postalField.value).getOrNull(
                                                            relay
                                                        ) ==
                                                            '1'
                                                    }
                                                }
                                                FilterChip(
                                                    selected = postalOn,
                                                    enabled = controlsEnabled,
                                                    onClick = {
                                                        edit(
                                                            postalField,
                                                            toggleBitString(current(postalField), relay, 8)
                                                        )
                                                    },
                                                    label = { Text("Postal switch") }
                                                )
                                            }
                                            if (rotaryField != null) {
                                                val rotaryOn by remember(rotaryField.key, rotaryField.value, relay) {
                                                    computedStateOf {
                                                        (edits[rotaryField.key] ?: rotaryField.value).getOrNull(
                                                            relay
                                                        ) ==
                                                            '1'
                                                    }
                                                }
                                                FilterChip(
                                                    selected = rotaryOn,
                                                    enabled = controlsEnabled,
                                                    onClick = {
                                                        edit(
                                                            rotaryField,
                                                            toggleBitString(current(rotaryField), relay, 8)
                                                        )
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
                        if (facilityEnabled) {
                            items(codeFields, key = { it.key }, contentType = { "facility_code" }) { setting ->
                                val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                                val dirty = edited != null
                                val cur = edited ?: setting.value
                                val pending = setting.value != setting.gate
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
                                val cur by remember(holSwitch.key, holSwitch.value) {
                                    computedStateOf { (edits[holSwitch.key] ?: holSwitch.value) == "Yes" }
                                }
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
                            val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                            val dirty = edited != null
                            val cur = edited ?: setting.value
                            val pending = setting.value != setting.gate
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
                        fun activeCountForLevel(lvl: Int): Int = (1..4).count { tz ->
                            val b = byKey["sec${lvl}tz${tz}Begin"]?.let { edits[it.key] ?: it.value }.orEmpty()
                            val e = byKey["sec${lvl}tz${tz}End"]?.let { edits[it.key] ?: it.value }.orEmpty()
                            b.isNotBlank() || e.isNotBlank()
                        }
                        fun levelDisplay(lvl: Int): String {
                            val active = activeCountForLevel(lvl)
                            val num = lvl.toString().padStart(2, '0')
                            return if (active > 0) "Level $num · $active active" else "Level $num"
                        }

                        item(key = "sec-picker", contentType = "security_picker") {
                            val selectedLevelDisplay by remember(securityLevel, byKey) {
                                computedStateOf { levelDisplay(securityLevel) }
                            }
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
                                        val itemDisplay by remember(lvl, byKey) {
                                            computedStateOf { levelDisplay(lvl) }
                                        }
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
                                val beginEdited by remember(begin.key) { computedStateOf { edits[begin.key] } }
                                val endEdited by remember(end.key) { computedStateOf { edits[end.key] } }
                                val daysEdited by remember(days.key) { computedStateOf { edits[days.key] } }
                                val relaysEdited by remember(relays.key) { computedStateOf { edits[relays.key] } }
                                val beginVal = beginEdited ?: begin.value
                                val endVal = endEdited ?: end.value
                                val daysVal = daysEdited ?: days.value
                                val relaysBits = relaysEdited ?: relays.value
                                val dirty =
                                    beginEdited != null || endEdited != null || daysEdited != null ||
                                        relaysEdited != null
                                val pending =
                                    begin.value != begin.gate || end.value != end.gate || days.value != days.gate ||
                                        relays.value != relays.gate
                                val active = beginVal.isNotBlank() || endVal.isNotBlank()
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
                                        StatusPill(tzLabel, tone = if (active) PillTone.PRIMARY else PillTone.NEUTRAL)
                                        StatusPill(pillText, tone = pillTone)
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
                                        onToggle = { d -> edit(days, toggleBitString(current(days), d, 7)) }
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
                                                val on = relaysBits.getOrNull(r) == '1'
                                                val rName = relayDisplayName(relayLabels, r)
                                                FilterChip(
                                                    selected = on,
                                                    enabled = !readOnly,
                                                    onClick = { edit(relays, toggleBitString(current(relays), r, 19)) },
                                                    label = { Text(rName) },
                                                    modifier = Modifier.semantics {
                                                        contentDescription =
                                                            "$tzLabel $rName"
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.HOLD_OPEN -> {
                        itemsIndexed(HOLD_OPEN_LABELS, key = { _, lbl ->
                            "ho-$lbl"
                        }, contentType = { _, _ -> "hold_open_row" }) { rowIndex, lbl ->
                            val begin = byKey["holdOpen${lbl}Begin"]
                            val end = byKey["holdOpen${lbl}End"]
                            val days = byKey["holdOpen${lbl}Days"]
                            if (begin != null && end != null && days != null) {
                                val beginVal by remember(begin.key, begin.value) {
                                    computedStateOf {
                                        edits[begin.key]
                                            ?: begin.value
                                    }
                                }
                                val endVal by remember(end.key, end.value) {
                                    computedStateOf {
                                        edits[end.key]
                                            ?: end.value
                                    }
                                }
                                val daysVal by remember(days.key, days.value) {
                                    computedStateOf {
                                        edits[days.key]
                                            ?: days.value
                                    }
                                }
                                val active = beginVal.isNotBlank() || endVal.isNotBlank()
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        StatusPill(
                                            if (lbl ==
                                                "Hol"
                                            ) {
                                                "HOL"
                                            } else {
                                                "Row #$lbl"
                                            },
                                            tone = if (active) PillTone.PRIMARY else PillTone.NEUTRAL
                                        )
                                        StatusPill(
                                            if (active) "Active" else "Unused",
                                            tone = if (active) PillTone.SUCCESS else PillTone.NEUTRAL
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
                                        onToggle = { d -> edit(days, toggleBitString(current(days), d, 7)) }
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
                                                    val on by remember(rField.key, rField.value, rowIndex) {
                                                        computedStateOf {
                                                            (edits[rField.key] ?: rField.value).getOrNull(rowIndex) ==
                                                                '1'
                                                        }
                                                    }
                                                    val rName = relayDisplayName(relayLabels, r)
                                                    FilterChip(
                                                        selected = on,
                                                        enabled = !readOnly,
                                                        onClick = {
                                                            edit(rField, toggleBitString(current(rField), rowIndex, 8))
                                                        },
                                                        label = { Text(rName) },
                                                        modifier = Modifier.semantics {
                                                            contentDescription =
                                                                "Row $lbl $rName"
                                                        }
                                                    )
                                                }
                                            }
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
                            val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                            val dirty = edited != null
                            val cur = edited ?: setting.value
                            val pending = setting.value != setting.gate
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
                                        val selectedRelays = cur.split(",").mapNotNull {
                                            it.trim().toIntOrNull()
                                        }.toSet()
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            availableRelays.forEach { relay ->
                                                val on = relay in selectedRelays
                                                val rName = relayDisplayName(relayLabels, relay)
                                                FilterChip(
                                                    selected = on,
                                                    enabled = !readOnly && (on || selectedRelays.size < 10),
                                                    onClick = {
                                                        val next = if (on) {
                                                            selectedRelays - relay
                                                        } else {
                                                            selectedRelays +
                                                                relay
                                                        }
                                                        edit(setting, next.sorted().joinToString(","))
                                                    },
                                                    label = { Text(rName) },
                                                    modifier = Modifier.semantics {
                                                        contentDescription =
                                                            "${setting.name} $rName"
                                                    }
                                                )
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
                                        if (cur == "Yes") {
                                            if (schedTimeField != null) {
                                                val schedTimeVal by remember(schedTimeField.key, schedTimeField.value) {
                                                    computedStateOf {
                                                        edits[schedTimeField.key] ?: schedTimeField.value
                                                    }
                                                }
                                                TimePickerField(
                                                    label = "Re-Sync time",
                                                    value = schedTimeVal,
                                                    onValueChange = { edit(schedTimeField, it) },
                                                    enabled = !readOnly,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                            if (schedDaysField != null) {
                                                val schedDaysVal by remember(schedDaysField.key, schedDaysField.value) {
                                                    computedStateOf {
                                                        edits[schedDaysField.key] ?: schedDaysField.value
                                                    }
                                                }
                                                WeekdayToggleRow(
                                                    bits = schedDaysVal,
                                                    enabled = !readOnly,
                                                    labelPrefix = "Re-Sync",
                                                    onToggle = { d ->
                                                        edit(
                                                            schedDaysField,
                                                            toggleBitString(current(schedDaysField), d, 7)
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    "apbResyncList" -> {
                                        TextField(
                                            value = cur,
                                            onValueChange = {
                                                edit(setting, it.filter { ch -> ch in '0'..'9' || ch == ',' })
                                            },
                                            placeholder = { Text("Up to 5 device IDs, comma-separated") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Ascii,
                                                autoCorrectEnabled = false
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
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
                                val elevsEdited by remember(elevsField.key) {
                                    computedStateOf { edits[elevsField.key] }
                                }
                                val timeEdited by remember(timeField.key) { computedStateOf { edits[timeField.key] } }
                                val elevsBits = elevsEdited ?: elevsField.value
                                val timeVal = timeEdited ?: timeField.value
                                val dirty = elevsEdited != null || timeEdited != null
                                val pending = elevsField.value != elevsField.gate || timeField.value != timeField.gate
                                val active = elevsBits.contains('1') || timeVal.isNotBlank()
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
                                        StatusPill("ER$ref", tone = if (active) PillTone.PRIMARY else PillTone.NEUTRAL)
                                        StatusPill(pillText, tone = pillTone)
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
                                                    onClick = {
                                                        edit(
                                                            elevsField,
                                                            toggleBitString(current(elevsField), bitIdx, 8)
                                                        )
                                                    },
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
                        items(availableRelays, key = {
                            "rel-elev-$it"
                        }, contentType = { "relay_elevator_row" }) { relay ->
                            val elevsField = byKey["relay${relay}Elevators"]
                            if (elevsField != null) {
                                val elevsEdited by remember(elevsField.key) {
                                    computedStateOf { edits[elevsField.key] }
                                }
                                val elevsBits = elevsEdited ?: elevsField.value
                                val dirty = elevsEdited != null
                                val pending = elevsField.value != elevsField.gate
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
                                                    onClick = {
                                                        edit(
                                                            elevsField,
                                                            toggleBitString(current(elevsField), bitIdx, 8)
                                                        )
                                                    },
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
                            itemsIndexed(
                                items = deviceStates,
                                key = { idx, _ -> "device-assoc-$idx" },
                                contentType = { _, _ -> "device_assoc_row" }
                            ) { idx, row ->
                                DeviceAssociationRow(
                                    index = idx,
                                    row = row,
                                    enabled = !readOnly && !savingDevices,
                                    onChange = { updated -> deviceStates[idx] = updated },
                                    onRemove = { deviceStates.removeAt(idx) }
                                )
                            }
                        }
                        if (!readOnly) {
                            item(key = "device-assoc-actions", contentType = "device_assoc_actions") {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (deviceStates.size < MAX_DEVICE_ASSOCIATIONS) {
                                        OutlinedButton(
                                            enabled = !savingDevices,
                                            onClick = { deviceStates.add(DeviceRangeFormState()) },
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
                                        enabled = !savingDevices,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            savingDevices = true
                                            saveError = null
                                            val submittedSnapshot = deviceStates.toList()
                                            val cleaned = cleanDeviceRanges(submittedSnapshot)
                                            val body = buildBoardPrefsPatch(
                                                dirtyRelayNames = emptyMap(),
                                                devices = submittedSnapshot,
                                                isSeries1812 = is1812
                                            ) ?: run {
                                                savingDevices = false
                                                return@Button
                                            }
                                            scope.launch {
                                                runCatchingNonFatal {
                                                    api.updatePrefs(gatePhone, body)
                                                }
                                                    .onSuccess {
                                                        loadedDeviceBaseline = cleaned
                                                        if (shouldApplySavedDevices(
                                                                deviceStates.toList(),
                                                                submittedSnapshot
                                                            )
                                                        ) {
                                                            deviceStates.clear()
                                                            deviceStates.addAll(cleaned)
                                                        }
                                                        onMessage("Device association saved.")
                                                        onReloadGate()
                                                    }
                                                    .onFailure {
                                                        saveError = ApiClientFactory.parseErrorMessage(it)
                                                    }
                                                savingDevices = false
                                            }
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
                                                label = { Text(mode.label, maxLines = 1) }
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
                            val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                            val dirty = edited != null
                            val cur = edited ?: setting.value
                            val pending = setting.value != setting.gate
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
