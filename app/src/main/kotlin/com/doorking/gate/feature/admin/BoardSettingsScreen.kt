package com.doorking.gate.feature.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.DeviceRangeDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.GateTrackerDto
import com.doorking.gate.core.network.SERIES1812_RELAY_COUNT
import com.doorking.gate.core.network.boardFirmwareNotices
import com.doorking.gate.core.network.openableRelaysFor
import com.doorking.gate.core.network.relayNameMaxLength
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.HelpIconButton
import com.doorking.gate.core.ui.components.MonthDayPickerField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.TimePickerField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.temporal.TemporalAdjusters

/** Draft callbacks surfaced into the bottom-bar Gate sheet (Green Save / Red Discard). */
data class SettingsDraftActions(
    val unsavedCount: Int,
    val save: () -> Unit,
    val discard: () -> Unit,
)

enum class BoardSection(
    val title: String,
    val group: String,
    val helpText: String,
    val tabTitle: String = title,
) {
    Relays(
        "Relays",
        "Relays",
        "Relay names (kept on this server, never sent to the gate) plus strike times, tone-open digits, entry code ranges, postal switch, and rotary dial 9 settings for Relays 0–2.",
    ),
    Facility(
        "Facility Codes",
        "Facility Codes",
        "A facility code is a number shared by a batch of cards (000–255). When enabled, the gate accepts only cards whose facility code is in this list.",
    ),
    Holidays(
        "Holidays",
        "Holidays",
        "Dates the gate treats as holidays (month and day only). On these dates the HOL row of Hold Open applies, and TZ4 of each security level applies when Holidays for Security Levels is enabled.",
    ),
    Security(
        "Security Levels",
        "Security",
        "A security level controls when a code or card works. Each of its 4 time zones sets a time window (start, end, days) and which relays it may open.",
    ),
    HoldOpen(
        "Hold Open",
        "Hold Open",
        "Times when the gate stays open automatically, such as during business hours. Each row defines a start and end time, weekdays, and the relays held open. The HOL row applies on holidays.",
    ),
    Display(
        "Display",
        "Display",
        "LCD greeting and instruction messages shown on the entry panel screen. Choose 2-Line (Single Line) or 8-Line to match your entry panel's display.",
    ),
    Apb(
        "Anti-Pass Back",
        "Anti-Pass Back",
        "Anti-pass back prevents one card from letting multiple people in: a card used on an In relay must be used on an Out relay before it works on In again (applies to security levels 2–27).",
    ),
    ElevatorRef(
        "Elevator Reference",
        "Elevator",
        "For each Elevator Reference (ER1–ER8), select which elevators (1–8) a visitor may use and how many seconds the resident's floor button stays active.",
        tabTitle = "Elevators",
    ),
    RelayElevator(
        "Relay / Elevator",
        "Relay Elevator",
        "Check which elevators (1–8) each relay controls. Tracker relays 3–18 appear when enabled.",
        tabTitle = "Relay / Elev.",
    ),
    System(
        "Gate Settings",
        "System",
        "Hardware and dialing settings stored on the gate board, including call talk time, outside line digit, and read-only memory/firmware diagnostics.",
    ),
    DeviceAssociation(
        "Device Association",
        "Device Association",
        "Friendly names for ranges of card or clicker numbers (for example 00001–00500 = Residents). Shown as the Event Type on the Activity feed.",
        tabTitle = "Device Assoc.",
    ),
}

private val BOARD_FIELD_HELP = mapOf(
    "holidaysForSecurity" to "Makes Time Zone 4 of every security level act as the holiday schedule: on holiday dates it applies instead of the level's other time zones.",
    "apbMode" to "Off disables anti-pass back. Passive, Active, and Trap are the gate's three modes for handling cards used out of turn.",
    "apbRelaysIn" to "Relays that count as entering the property (up to 10).",
    "apbRelaysOut" to "Relays that count as exiting the property (up to 10).",
    "apbCounterEvery" to "Records how many cards are currently inside to the transaction log at the chosen interval.",
    "apbCounterReset" to "Resets the gate's inside-facility card counter to a specific number (0–65535).",
    "apbResyncAll" to "Clears the in/out state of cards so they can be used on any relay again.",
    "talkTime" to "Maximum duration of a call from the entry panel to a resident, as minutes:seconds (up to 4:14).",
    "outsideLineDigit" to "Optional digit dialed before every phone number to reach an outside line (often 9). Leave blank if not needed.",
)

enum class DisplayLayoutMode(val label: String, val groupName: String) {
    TwoLine("2-Line", "Display (single line)"),
    EightLine("8-Line", "Display (8 line)"),
}

private val FACTORY_DISPLAY_DEFAULTS = mapOf(
    "displayLine1" to "this space is",
    "displayLine2" to "for your user",
    "displayLine3" to "programmable",
    "displayLine4" to "message",
    "displayLine5" to "use a-z to find name",
    "displayLine6" to "or number-enter code",
    "displayLine7" to "or push call-if busy",
    "displayLine8" to "press # - try again.",
    "systemInstruction" to "push a-z to find name or no. enter code or push call",
)

private val WHITESPACE_REGEX = Regex("\\s+")
private val SECURITY_TIME_ZONES = listOf(1, 2, 3, 4)
private val HOLD_OPEN_LABELS = listOf("1", "2", "3", "4", "5", "6", "7", "Hol")
private val BOARD_RELAYS_BASE = listOf(0, 1, 2)
private val ELEVATOR_REFS = listOf(1, 2, 3, 4, 5, 6, 7, 8)
private val ELEVATOR_NUMBERS = listOf(1, 2, 3, 4, 5, 6, 7, 8)
private val CLEARABLE_BOARD_SECTIONS = setOf(
    BoardSection.Facility,
    BoardSection.Holidays,
    BoardSection.HoldOpen,
    BoardSection.ElevatorRef,
    BoardSection.RelayElevator,
)
private val NO_BOARD_SEGMENT_BORDER = BorderStroke(0.dp, Color.Transparent)
private val APB_MODE_OPTIONS = listOf("Off", "Passive", "Active", "Trap")
private val APB_COUNTER_OPTIONS = listOf("Off", "15 Mins", "30 Mins", "Hour")
private val TONE_OPEN_DIGIT_OPTIONS = listOf("" to "Off") + (1..9).map { it.toString() to it.toString() }
private const val MAX_DEVICE_ASSOCIATIONS = 10

internal data class DeviceRangeFormState(
    val name: String = "",
    val from: String = "",
    val to: String = "",
)

internal fun nonEmptyDeviceRanges(ranges: List<DeviceRangeDto>): List<DeviceRangeFormState> =
    ranges
        .filter { it.name.isNotBlank() || it.from.isNotBlank() || it.to.isNotBlank() }
        .take(MAX_DEVICE_ASSOCIATIONS)
        .map { DeviceRangeFormState(name = it.name, from = it.from, to = it.to) }

private fun isCustomizedDisplayField(field: GateSettingRowDto): Boolean {
    val norm = field.value.trim().lowercase().replace(WHITESPACE_REGEX, " ")
    if (norm.isEmpty()) return false
    val factoryDefault = FACTORY_DISPLAY_DEFAULTS[field.key]
    return factoryDefault == null || norm != factoryDefault
}

/**
 * Infers which LCD layout (2-line vs 8-line) the gate actually uses.
 * DoorKing boards store both blocks in names.bin and pre-fill the 8-line slots with factory
 * placeholder text ("This Space is / For Your User / Programmable / Message"), so we prioritize
 * slots that have been customized away from factory defaults before falling back to non-blank counts.
 */
fun detectInitialDisplayLayout(fields: List<GateSettingRowDto>): DisplayLayoutMode {
    val twoLineFields = fields.filter { it.group == DisplayLayoutMode.TwoLine.groupName }
    val eightLineFields = fields.filter { it.group == DisplayLayoutMode.EightLine.groupName }

    val twoLineCustom = twoLineFields.count(::isCustomizedDisplayField)
    val eightLineCustom = eightLineFields.count(::isCustomizedDisplayField)

    return when {
        twoLineCustom > 0 && eightLineCustom == 0 -> DisplayLayoutMode.TwoLine
        eightLineCustom > 0 && twoLineCustom == 0 -> DisplayLayoutMode.EightLine
        eightLineCustom > twoLineCustom -> DisplayLayoutMode.EightLine
        twoLineCustom > 0 -> DisplayLayoutMode.TwoLine
        else -> {
            // Neither block customized yet: default to 2-Line unless 2-Line is completely blank and 8-Line is populated.
            val twoLineNonBlank = twoLineFields.count { it.value.isNotBlank() }
            val eightLineNonBlank = eightLineFields.count { it.value.isNotBlank() }
            if (twoLineNonBlank == 0 && eightLineNonBlank > 0) DisplayLayoutMode.EightLine else DisplayLayoutMode.TwoLine
        }
    }
}

private val DAY_LETTERS = listOf("S", "M", "T", "W", "T", "F", "S")
private val DAY_FULL_NAMES = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

fun toggleBitString(current: String, index: Int, length: Int): String {
    val chars = current.padEnd(length, '0').toCharArray()
    if (index in chars.indices) {
        chars[index] = if (chars[index] == '1') '0' else '1'
    }
    return String(chars)
}

fun usHolidaysForYear(year: Int): List<Pair<String, String>> {
    fun nthWeekday(month: Month, dow: DayOfWeek, n: Int): LocalDate =
        LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, dow))
    fun lastWeekday(month: Month, dow: DayOfWeek): LocalDate =
        LocalDate.of(year, month, 1).with(TemporalAdjusters.lastInMonth(dow))
    fun md(d: LocalDate) = "${d.monthValue}/${d.dayOfMonth}"
    return listOf(
        "New Year's Day" to "1/1",
        "MLK Jr. Day" to md(nthWeekday(Month.JANUARY, DayOfWeek.MONDAY, 3)),
        "Presidents' Day" to md(nthWeekday(Month.FEBRUARY, DayOfWeek.MONDAY, 3)),
        "Memorial Day" to md(lastWeekday(Month.MAY, DayOfWeek.MONDAY)),
        "Juneteenth" to "6/19",
        "Independence Day" to "7/4",
        "Labor Day" to md(nthWeekday(Month.SEPTEMBER, DayOfWeek.MONDAY, 1)),
        "Columbus Day" to md(nthWeekday(Month.OCTOBER, DayOfWeek.MONDAY, 2)),
        "Veterans Day" to "11/11",
        "Thanksgiving" to md(nthWeekday(Month.NOVEMBER, DayOfWeek.THURSDAY, 4)),
        "Christmas Day" to "12/25",
    )
}

/**
 * Compact 7-day toggle row fitting Sunday–Saturday on a single line without wrapping.
 */
@Composable
private fun WeekdayToggleRow(
    bits: String,
    enabled: Boolean,
    labelPrefix: String,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DAY_LETTERS.forEachIndexed { d, letter ->
            val selected = bits.getOrNull(d) == '1'
            Surface(
                onClick = { if (enabled) onToggle(d) },
                enabled = enabled,
                shape = RoundedCornerShape(10.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .semantics { contentDescription = "$labelPrefix ${DAY_FULL_NAMES[d]}" },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = letter,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

fun relayDisplayName(relayLabels: Map<String, String>, relay: Int): String =
    relayLabels[relay.toString()]?.trim()?.takeIf { it.isNotEmpty() } ?: "Relay $relay"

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
    serverUrl: String = "",
    okHttpClient: OkHttpClient? = null,
    systemFamily: String = GateSystemFamilies.SERIES30,
    capabilities: GateCapabilities = GateCapabilities(),
    openableRelays: List<Int>? = null,
    onDraftChange: (SettingsDraftActions?) -> Unit,
    onMessage: (String) -> Unit = {},
    onSavedToWorkingCopy: () -> Unit,
    onReloadGate: () -> Unit = onSavedToWorkingCopy,
) {
    var boardInfo by remember(gatePhone) { mutableStateOf<BoardInfoDto?>(null) }
    var replySystemFamily by remember(gatePhone) { mutableStateOf<String?>(null) }
    var fields by remember { mutableStateOf<List<GateSettingRowDto>>(emptyList()) }
    val is1812 = GateSystemFamilies.isSeries1812(systemFamily) ||
        GateSystemFamilies.isSeries1812(capabilities.systemFamily) ||
        GateSystemFamilies.isSeries1812(replySystemFamily)
    val effectiveFamily = if (is1812) GateSystemFamilies.SERIES1812 else GateSystemFamilies.SERIES30
    val effectiveMaxRelays = if (is1812) {
        capabilities.maxRelays.coerceAtMost(SERIES1812_RELAY_COUNT)
    } else {
        capabilities.maxRelays
    }
    val writesEnabled = !is1812 || capabilities.writesEnabled
    val controlsReadOnly = readOnly
    val relayMaxLen = relayNameMaxLength(effectiveFamily)
    val availableRelays = remember(tracker, effectiveFamily, effectiveMaxRelays, openableRelays) {
        openableRelaysFor(GatePrefsDto(tracker = tracker), effectiveFamily, openableRelays)
            .filter { it < effectiveMaxRelays }
    }
    val allNamedRelays = remember(availableRelays, is1812, effectiveMaxRelays) {
        if (is1812) (0 until effectiveMaxRelays).toList()
        else (BOARD_RELAYS_BASE + availableRelays).distinct().sorted()
    }
    var showElevators by remember(gatePhone, elevatorsEnabled) { mutableStateOf(elevatorsEnabled) }
    val visibleSections = remember(showElevators) {
        BoardSection.entries.filter { showElevators || (it != BoardSection.ElevatorRef && it != BoardSection.RelayElevator) }
    }
    var section by remember(initialSection) { mutableStateOf(initialSection) }
    val activeSection = if (section in visibleSections) section else visibleSections.first()
    val groups1812 = remember(fields) {
        val present = fields.map { it.group }.toSet()
        val ordered = SERIES1812_SETTING_GROUPS.filter { it in present }
        ordered + present.filter { it !in ordered }
    }
    var activeGroup1812 by remember(gatePhone) { mutableStateOf(SERIES1812_SETTING_GROUPS.first()) }
    val resolvedGroup1812 = if (activeGroup1812 in groups1812) activeGroup1812 else groups1812.firstOrNull().orEmpty()
    val fwNotices = remember(boardInfo) { boardFirmwareNotices(boardInfo) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    val edits = remember { mutableStateMapOf<String, String>() }
    val relayNameDrafts = remember(gatePhone) { mutableStateMapOf<Int, String>() }
    var savingRelayLabel by remember { mutableStateOf<Int?>(null) }
    val deviceStates = remember(gatePhone) {
        mutableStateListOf<DeviceRangeFormState>().apply {
            addAll(nonEmptyDeviceRanges(prefs.deviceAssociation))
        }
    }
    var savingDevices by remember(gatePhone) { mutableStateOf(false) }
    var securityLevel by remember { mutableIntStateOf(2) }
    var securityMenuOpen by remember { mutableStateOf(false) }
    var displayMode by remember { mutableStateOf(DisplayLayoutMode.TwoLine) }
    var displayModeInitialized by remember(gatePhone) { mutableStateOf(false) }
    var holidayYear by remember { mutableIntStateOf(LocalDate.now().year) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(relayLabels, allNamedRelays) {
        allNamedRelays.forEach { r ->
            relayNameDrafts[r] = relayLabels[r.toString()].orEmpty()
        }
    }

    LaunchedEffect(gatePhone, prefs.deviceAssociation) {
        deviceStates.clear()
        deviceStates.addAll(nonEmptyDeviceRanges(prefs.deviceAssociation))
    }

    suspend fun checkElevatorsFeature(): Boolean? {
        val base = serverUrl.trimEnd('/')
        if (okHttpClient == null || base.isBlank()) return null
        return withContext(Dispatchers.IO) {
            runCatchingNonFatal {
                val req = Request.Builder().url("$base/api/gates/$gatePhone/prefs").get().build()
                okHttpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use null
                    val raw = res.body?.string().orEmpty()
                    val root = ApiClientFactory.json.parseToJsonElement(raw).jsonObject
                    root["features"]?.jsonObject?.get("elevators")?.jsonPrimitive?.booleanOrNull == true
                }
            }.getOrNull()
        }
    }

    suspend fun load(initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        error = null
        runCatchingNonFatal {
            val reply = api.getSettings(gatePhone)
            val elevFlag = checkElevatorsFeature()
            val loadedPrefs = try {
                api.getPrefs(gatePhone)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            Triple(reply, elevFlag, loadedPrefs)
        }
            .onSuccess { (reply, elevFlag, loadedPrefs) ->
                fields = reply.fields
                boardInfo = reply.boardInfo
                replySystemFamily = reply.systemFamily
                if (elevFlag != null) {
                    showElevators = elevFlag
                }
                if (loadedPrefs != null) {
                    deviceStates.clear()
                    deviceStates.addAll(nonEmptyDeviceRanges(loadedPrefs.deviceAssociation))
                }
                if (!displayModeInitialized) {
                    displayMode = detectInitialDisplayLayout(reply.fields)
                    displayModeInitialized = true
                }
                edits.clear()
                loading = false
                refreshing = false
            }
            .onFailure {
                error = ApiClientFactory.parseErrorMessage(it)
                loading = false
                refreshing = false
            }
    }

    LaunchedEffect(gatePhone) { load(initial = true) }

    fun current(f: GateSettingRowDto): String = edits[f.key] ?: f.value
    fun edit(f: GateSettingRowDto, next: String) {
        if (controlsReadOnly || !f.editable) return
        if (f.secret && (next.isEmpty() || isMaskedSecret(next))) {
            edits.remove(f.key)
            return
        }
        if (shouldSubmitSecretEdit(f, next)) edits[f.key] = next else edits.remove(f.key)
    }

    val saveDraft: () -> Unit = {
        val payload = stripMaskedSecretEdits(fields, edits.toMap())
        if (payload.isNotEmpty() && !controlsReadOnly) {
            val fieldByKey = fields.associateBy { it.key }
            val firstError = payload.entries.firstNotNullOfOrNull { (key, value) ->
                val row = fieldByKey[key] ?: return@firstNotNullOfOrNull null
                val msg = validateSettingValue1812(row, value, effectiveMaxRelays)
                if (msg != null) "${row.name}: $msg" else null
            }
            if (firstError != null) {
                error = firstError
            } else {
                error = null
                scope.launch {
                    runCatchingNonFatal {
                        val res = api.saveSettings(gatePhone, payload)
                        if (!res.isSuccessful) {
                            val raw = res.errorBody()?.string().orEmpty()
                            val msg = runCatching { ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw).error }.getOrNull()
                            error(msg ?: "Save failed (HTTP ${res.code()})")
                        }
                        res.body()
                    }
                        .onSuccess { reply ->
                            onMessage("Saved to working copy (blocks: ${reply?.changedBlocks?.joinToString(", ").orEmpty().ifBlank { "none" }}).")
                            onSavedToWorkingCopy()
                            load()
                        }
                        .onFailure { error = it.message ?: "Save failed" }
                }
            }
        }
    }

    val discardDraft: () -> Unit = {
        edits.clear()
        error = null
    }

    // Surface Save (green) / Discard (red) to the Gate bottom sheet whenever this screen is open.
    val unsavedCount by remember { computedStateOf { edits.size } }
    val latestSaveDraft by rememberUpdatedState(saveDraft)
    val latestDiscardDraft by rememberUpdatedState(discardDraft)
    SideEffect(gatePhone, unsavedCount, controlsReadOnly) {
        if (controlsReadOnly) {
            onDraftChange(null)
        } else {
            onDraftChange(
                SettingsDraftActions(
                    unsavedCount = unsavedCount,
                    save = { latestSaveDraft() },
                    discard = { latestDiscardDraft() },
                ),
            )
        }
    }
    DisposableEffect(Unit) {
        onDispose { onDraftChange(null) }
    }

    val sectionFields = remember(fields, activeSection, displayMode) {
        when (activeSection) {
            BoardSection.Display -> fields.filter { it.group == displayMode.groupName }
            else -> fields.filter { it.group == activeSection.group }
        }
    }
    val byKey = remember(sectionFields) { sectionFields.associateBy { it.key } }
    val codeFields = remember(sectionFields) { sectionFields.filter { it.key != "facilityEnabled" } }
    val holFields = remember(sectionFields) { sectionFields.filter { it.key != "holidaysForSecurity" } }
    val holSwitch = remember(sectionFields) { sectionFields.firstOrNull { it.key == "holidaysForSecurity" } }

    val facilityToggleField = remember(fields) { fields.firstOrNull { it.key == "facilityEnabled" } }
    val facilityEnabled by remember(facilityToggleField) {
        computedStateOf {
            facilityToggleField?.let { (edits[it.key] ?: it.value) == "Yes" } ?: false
        }
    }
    val holidaysForSecurityField = remember(fields) { fields.firstOrNull { it.key == "holidaysForSecurity" } }
    val holOn by remember(holidaysForSecurityField) {
        computedStateOf {
            holidaysForSecurityField?.let { (edits[it.key] ?: it.value) == "Yes" } ?: false
        }
    }
    val apbModeField = remember(byKey) { byKey["apbMode"] }
    val apbOn by remember(activeSection, apbModeField) {
        computedStateOf {
            activeSection == BoardSection.Apb && apbModeField != null && (edits[apbModeField.key] ?: apbModeField.value) != "Off"
        }
    }
    val apbResyncAllField = remember(byKey) { byKey["apbResyncAll"] }
    val resyncAllOn by remember(activeSection, apbResyncAllField) {
        computedStateOf {
            activeSection == BoardSection.Apb && apbResyncAllField != null && (edits[apbResyncAllField.key] ?: apbResyncAllField.value) == "Yes"
        }
    }
    val visibleApbFields = remember(activeSection, sectionFields, apbOn, resyncAllOn) {
        if (activeSection != BoardSection.Apb) {
            emptyList()
        } else {
            sectionFields.filter { setting ->
                when (setting.key) {
                    "apbMode" -> true
                    "apbScheduleDays", "apbScheduleTime" -> false // rendered inside combined apbScheduleEnabled card
                    "apbResyncList" -> apbOn && resyncAllOn
                    else -> apbOn
                }
            }
        }
    }

    fun clearTarget(f: GateSettingRowDto): String? = when (activeSection) {
        BoardSection.Facility -> if (f.key == "facilityEnabled") "No" else ""
        BoardSection.Holidays -> if (f.key == "holidaysForSecurity") null else ""
        BoardSection.HoldOpen -> when {
            f.key.endsWith("Begin") || f.key.endsWith("End") || f.key.endsWith("Days") -> ""
            f.key.startsWith("holdOpenRelay") -> "00000000"
            else -> null
        }
        BoardSection.ElevatorRef -> when {
            f.key.endsWith("Elevators") -> "00000000"
            f.key.endsWith("Time") -> ""
            else -> null
        }
        BoardSection.RelayElevator -> if (f.key.endsWith("Elevators")) "00000000" else null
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
        FullScreenLoading("Loading gate settings…")
        return
    }

    if (is1812) {
        val groupFields = remember(fields, resolvedGroup1812) {
            fields.filter { it.group == resolvedGroup1812 }
        }
        Column(modifier = Modifier.fillMaxSize()) {
            if (groups1812.isNotEmpty()) {
                SecondaryScrollableTabRow(
                    selectedTabIndex = groups1812.indexOf(resolvedGroup1812).coerceAtLeast(0),
                    edgePadding = 16.dp,
                ) {
                    groups1812.forEach { groupName ->
                        Tab(
                            selected = resolvedGroup1812 == groupName,
                            onClick = { activeGroup1812 = groupName },
                            text = { Text(groupName, maxLines = 1) },
                        )
                    }
                }
            }
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { scope.launch { load(initial = false) } },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "header1812", contentType = "header") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = resolvedGroup1812.ifBlank { "Gate Settings" },
                                style = MaterialTheme.typography.titleLarge,
                            )
                            val boardSummary = formatBoardSummary(boardInfo)
                            if (boardSummary != null) {
                                Text(
                                    text = boardSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (unsavedCount > 0) {
                                Text(
                                    "$unsavedCount unsaved change(s) — tap Gate tab to Save or Discard.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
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
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = SERIES1812_WRITES_DISABLED_SETTINGS_NOTE,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }

                    items(fwNotices, key = { "fw-$it" }, contentType = { "warning" }) { notice ->
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }

                    if (error != null) {
                        item(key = "err1812", contentType = "error") {
                            ErrorBanner(error!!, onRetry = { scope.launch { load(initial = false) } })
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
                            onValueChange = { next -> edit(setting, next) },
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
            edgePadding = 16.dp,
        ) {
            visibleSections.forEach { item ->
                Tab(
                    selected = activeSection == item,
                    onClick = { section = item },
                    text = { Text(item.tabTitle, maxLines = 1) },
                )
            }
        }

        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { load(initial = false) } },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header row: title + optional inline Facility Codes toggle + right-aligned Red Clear button
                item(key = "header", contentType = "header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(activeSection.title, style = MaterialTheme.typography.titleLarge)
                                HelpIconButton(title = activeSection.title, text = activeSection.helpText)
                            }
                            if (unsavedCount > 0) {
                                Text(
                                    "$unsavedCount unsaved change(s) — tap Gate tab to Save or Discard.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        if (activeSection == BoardSection.Facility && facilityToggleField != null) {
                            Switch(
                                checked = facilityEnabled,
                                enabled = !readOnly,
                                onCheckedChange = { edit(facilityToggleField, if (it) "Yes" else "No") },
                                modifier = Modifier.semantics { contentDescription = "Enable Facility Codes" },
                            )
                        }
                        if (supportsClear) {
                            Button(
                                enabled = canClear,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                onClick = {
                                    sectionFields.forEach { f ->
                                        clearTarget(f)?.let { edit(f, it) }
                                    }
                                },
                            ) { Text("Clear") }
                        }
                    }
                }

                if (error != null) {
                    item(key = "err", contentType = "error") {
                        ErrorBanner(error!!, onRetry = { scope.launch { load(initial = false) } })
                    }
                }

                when (activeSection) {
                    BoardSection.Relays -> {
                        val postalField = byKey["relayPostalSwitch"]
                        val rotaryField = byKey["relayRotaryDial9"]

                        items(allNamedRelays, key = { "relay-card-$it" }, contentType = { "relay_setting_card" }) { relay ->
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
                                rangeToField,
                            )
                            val dirty = relayBoardFields.any { edits.containsKey(it.key) } ||
                                (relay <= 2 && ((postalField != null && edits.containsKey(postalField.key)) ||
                                    (rotaryField != null && edits.containsKey(rotaryField.key))))
                            val pending = relayBoardFields.any { it.value != it.gate }

                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(relayDisplayName(relayLabels, relay), style = MaterialTheme.typography.titleMedium)
                                        if (savedLabel.isNotBlank() && savedLabel != "Relay $relay") {
                                            Text(
                                                "Relay $relay",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    when {
                                        isLocked -> StatusPill("Tracker command", tone = PillTone.Neutral)
                                        dirty -> StatusPill("Unsaved", tone = PillTone.Primary)
                                        pending -> StatusPill("Not sent", tone = PillTone.Success)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = draftLabel,
                                        onValueChange = { relayNameDrafts[relay] = it.take(relayMaxLen) },
                                        label = { Text("Relay name") },
                                        placeholder = { Text("Relay $relay") },
                                        singleLine = true,
                                        enabled = !controlsReadOnly && savingRelayLabel != relay,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (!readOnly) {
                                        Button(
                                            enabled = labelChanged && savingRelayLabel == null,
                                            onClick = {
                                                val nextName = draftLabel.trim().ifBlank { "Relay $relay" }
                                                savingRelayLabel = relay
                                                error = null
                                                scope.launch {
                                                    val body = buildJsonObject {
                                                        put(
                                                            "relayLabels",
                                                            buildJsonObject {
                                                                put(relay.toString(), JsonPrimitive(nextName))
                                                            },
                                                        )
                                                    }
                                                    runCatchingNonFatal {
                                                        val res = api.updatePrefs(gatePhone, body)
                                                        if (!res.isSuccessful) {
                                                            val raw = res.errorBody()?.string().orEmpty()
                                                            val msg = runCatching {
                                                                ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw).error
                                                            }.getOrNull()
                                                            error(msg ?: "Save failed (HTTP ${res.code()})")
                                                        }
                                                    }
                                                        .onSuccess {
                                                            relayNameDrafts[relay] = nextName
                                                            onMessage("Relay $relay name saved.")
                                                            onSavedToWorkingCopy()
                                                        }
                                                        .onFailure { error = it.message ?: "Save failed" }
                                                    savingRelayLabel = null
                                                }
                                            },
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
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    val controlsEnabled = !readOnly && !isLocked
                                    if (timeField != null) {
                                        val timeVal by remember(timeField.key, timeField.value) {
                                            computedStateOf { edits[timeField.key] ?: timeField.value }
                                        }
                                        OutlinedTextField(
                                            value = timeVal,
                                            onValueChange = { edit(timeField, it.filter(Char::isDigit).take(3)) },
                                            label = { Text("Strike time (seconds)") },
                                            singleLine = true,
                                            enabled = controlsEnabled,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    if (toneMomField != null || toneHoldField != null || toneRelField != null || tone1HrField != null) {
                                        Text(
                                            text = "Tone-open digits",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                                    modifier = Modifier.weight(1f),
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
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                                    modifier = Modifier.weight(1f),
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
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }

                                    if (rangeFromField != null || rangeToField != null) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (rangeFromField != null) {
                                                val v by remember(rangeFromField.key, rangeFromField.value) {
                                                    computedStateOf { edits[rangeFromField.key] ?: rangeFromField.value }
                                                }
                                                OutlinedTextField(
                                                    value = v,
                                                    onValueChange = { edit(rangeFromField, it.filter(Char::isDigit).take(4)) },
                                                    label = { Text("Entry code from") },
                                                    singleLine = true,
                                                    enabled = controlsEnabled,
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            if (rangeToField != null) {
                                                val v by remember(rangeToField.key, rangeToField.value) {
                                                    computedStateOf { edits[rangeToField.key] ?: rangeToField.value }
                                                }
                                                OutlinedTextField(
                                                    value = v,
                                                    onValueChange = { edit(rangeToField, it.filter(Char::isDigit).take(4)) },
                                                    label = { Text("Entry code to") },
                                                    singleLine = true,
                                                    enabled = controlsEnabled,
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }

                                    if (postalField != null || rotaryField != null) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (postalField != null) {
                                                val postalOn by remember(postalField.key, postalField.value, relay) {
                                                    computedStateOf { (edits[postalField.key] ?: postalField.value).getOrNull(relay) == '1' }
                                                }
                                                FilterChip(
                                                    selected = postalOn,
                                                    enabled = controlsEnabled,
                                                    onClick = { edit(postalField, toggleBitString(current(postalField), relay, 8)) },
                                                    label = { Text("Postal switch") },
                                                )
                                            }
                                            if (rotaryField != null) {
                                                val rotaryOn by remember(rotaryField.key, rotaryField.value, relay) {
                                                    computedStateOf { (edits[rotaryField.key] ?: rotaryField.value).getOrNull(relay) == '1' }
                                                }
                                                FilterChip(
                                                    selected = rotaryOn,
                                                    enabled = controlsEnabled,
                                                    onClick = { edit(rotaryField, toggleBitString(current(rotaryField), relay, 8)) },
                                                    label = { Text("Rotary dial 9") },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.Facility -> {
                        if (facilityEnabled) {
                            items(codeFields, key = { it.key }, contentType = { "facility_code" }) { setting ->
                                val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                                val dirty = edited != null
                                val cur = edited ?: setting.value
                                val pending = setting.value != setting.gate
                                val (pillText, pillTone) = when {
                                    dirty -> "Unsaved" to PillTone.Primary
                                    pending -> "Not sent" to PillTone.Success
                                    cur.isNotBlank() -> "Active" to PillTone.Success
                                    else -> "Unused" to PillTone.Neutral
                                }
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(setting.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        OutlinedTextField(
                                            value = cur,
                                            onValueChange = { edit(setting, it.filter(Char::isDigit).take(3)) },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            placeholder = { Text("—") },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.width(84.dp),
                                        )
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.Holidays -> {
                        item(key = "hol-tools", contentType = "holiday_tools") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    enabled = !readOnly && holFields.isNotEmpty(),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        val list = usHolidaysForYear(holidayYear)
                                        holFields.forEachIndexed { idx, setting ->
                                            edit(setting, list.getOrNull(idx)?.second ?: "")
                                        }
                                    },
                                ) { Text("Fill $holidayYear US Holidays") }
                                OutlinedButton(onClick = { holidayYear = if (holidayYear >= LocalDate.now().year + 2) LocalDate.now().year else holidayYear + 1 }) {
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
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                "Holidays for Security Levels (TZ4 → HOL)",
                                                style = MaterialTheme.typography.titleSmall,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            BOARD_FIELD_HELP["holidaysForSecurity"]?.let { help ->
                                                HelpIconButton(title = "Holidays for Security Levels", text = help)
                                            }
                                        }
                                        Switch(checked = cur, enabled = !readOnly, onCheckedChange = { edit(holSwitch, if (it) "Yes" else "No") })
                                    }
                                }
                            }
                        }
                        itemsIndexed(holFields, key = { _, setting -> setting.key }, contentType = { _, _ -> "holiday_row" }) { idx, setting ->
                            val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                            val dirty = edited != null
                            val cur = edited ?: setting.value
                            val pending = setting.value != setting.gate
                            val (pillText, pillTone) = when {
                                dirty -> "Unsaved" to PillTone.Primary
                                pending -> "Not sent" to PillTone.Success
                                cur.isNotBlank() -> "Active" to PillTone.Success
                                else -> "Unused" to PillTone.Neutral
                            }
                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StatusPill("#${idx + 1}", tone = PillTone.Neutral)
                                    MonthDayPickerField(
                                        label = "Holiday #${idx + 1}",
                                        value = cur,
                                        onValueChange = { edit(setting, it) },
                                        enabled = !readOnly,
                                        modifier = Modifier.weight(1f),
                                    )
                                    StatusPill(pillText, tone = pillTone)
                                }
                            }
                        }
                    }

                    BoardSection.Security -> {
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
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedTextField(
                                    value = selectedLevelDisplay,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Security level") },
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = securityMenuOpen) },
                                    modifier = Modifier
                                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                        .fillMaxWidth(),
                                )
                                ExposedDropdownMenu(
                                    expanded = securityMenuOpen,
                                    onDismissRequest = { securityMenuOpen = false },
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
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        items(SECURITY_TIME_ZONES, key = { "tz-$securityLevel-$it" }, contentType = { "security_tz" }) { tz ->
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
                                val dirty = beginEdited != null || endEdited != null || daysEdited != null || relaysEdited != null
                                val pending = begin.value != begin.gate || end.value != end.gate || days.value != days.gate || relays.value != relays.gate
                                val active = beginVal.isNotBlank() || endVal.isNotBlank()
                                val (pillText, pillTone) = when {
                                    dirty -> "Unsaved" to PillTone.Primary
                                    pending -> "Not sent" to PillTone.Success
                                    active -> "Active" to PillTone.Success
                                    else -> "Unused" to PillTone.Neutral
                                }
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        StatusPill(tzLabel, tone = if (active) PillTone.Primary else PillTone.Neutral)
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TimePickerField(
                                            label = "Start",
                                            value = beginVal,
                                            onValueChange = { edit(begin, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TimePickerField(
                                            label = "End",
                                            value = endVal,
                                            onValueChange = { edit(end, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    WeekdayToggleRow(
                                        bits = daysVal,
                                        enabled = !readOnly,
                                        labelPrefix = tzLabel,
                                        onToggle = { d -> edit(days, toggleBitString(current(days), d, 7)) },
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Relays",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            availableRelays.forEach { r ->
                                                val on = relaysBits.getOrNull(r) == '1'
                                                val rName = relayDisplayName(relayLabels, r)
                                                FilterChip(
                                                    selected = on,
                                                    enabled = !readOnly,
                                                    onClick = { edit(relays, toggleBitString(current(relays), r, 19)) },
                                                    label = { Text(rName) },
                                                    modifier = Modifier.semantics { contentDescription = "$tzLabel $rName" },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.HoldOpen -> {
                        itemsIndexed(HOLD_OPEN_LABELS, key = { _, lbl -> "ho-$lbl" }, contentType = { _, _ -> "hold_open_row" }) { rowIndex, lbl ->
                            val begin = byKey["holdOpen${lbl}Begin"]
                            val end = byKey["holdOpen${lbl}End"]
                            val days = byKey["holdOpen${lbl}Days"]
                            if (begin != null && end != null && days != null) {
                                val beginVal by remember(begin.key, begin.value) { computedStateOf { edits[begin.key] ?: begin.value } }
                                val endVal by remember(end.key, end.value) { computedStateOf { edits[end.key] ?: end.value } }
                                val daysVal by remember(days.key, days.value) { computedStateOf { edits[days.key] ?: days.value } }
                                val active = beginVal.isNotBlank() || endVal.isNotBlank()
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        StatusPill(if (lbl == "Hol") "HOL" else "Row #$lbl", tone = if (active) PillTone.Primary else PillTone.Neutral)
                                        StatusPill(if (active) "Active" else "Unused", tone = if (active) PillTone.Success else PillTone.Neutral)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TimePickerField(
                                            label = "Start",
                                            value = beginVal,
                                            onValueChange = { edit(begin, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TimePickerField(
                                            label = "End",
                                            value = endVal,
                                            onValueChange = { edit(end, it) },
                                            enabled = !readOnly,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    WeekdayToggleRow(
                                        bits = daysVal,
                                        enabled = !readOnly,
                                        labelPrefix = "Row $lbl",
                                        onToggle = { d -> edit(days, toggleBitString(current(days), d, 7)) },
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Relays",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            availableRelays.forEach { r ->
                                                val rField = byKey["holdOpenRelay$r"]
                                                if (rField != null) {
                                                    val on by remember(rField.key, rField.value, rowIndex) {
                                                        computedStateOf { (edits[rField.key] ?: rField.value).getOrNull(rowIndex) == '1' }
                                                    }
                                                    val rName = relayDisplayName(relayLabels, r)
                                                    FilterChip(
                                                        selected = on,
                                                        enabled = !readOnly,
                                                        onClick = { edit(rField, toggleBitString(current(rField), rowIndex, 8)) },
                                                        label = { Text(rName) },
                                                        modifier = Modifier.semantics { contentDescription = "Row $lbl $rName" },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.Apb -> {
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
                            },
                        ) { setting ->
                            val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                            val dirty = edited != null
                            val cur = edited ?: setting.value
                            val pending = setting.value != setting.gate
                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(setting.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
                                        BOARD_FIELD_HELP[setting.key]?.let { help ->
                                            HelpIconButton(title = setting.name, text = help)
                                        }
                                    }
                                    if (setting.key == "apbResyncAll" || setting.key == "apbScheduleEnabled") {
                                        Switch(
                                            checked = cur == "Yes",
                                            enabled = !readOnly,
                                            onCheckedChange = { edit(setting, if (it) "Yes" else "No") },
                                        )
                                    } else if (dirty || pending) {
                                        StatusPill(if (dirty) "Unsaved" else "Not sent", tone = if (dirty) PillTone.Primary else PillTone.Success)
                                    }
                                }
                                val apbNote = setting.note
                                if (!apbNote.isNullOrBlank()) {
                                    Text(apbNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                when (setting.key) {
                                    "apbMode" -> {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            APB_MODE_OPTIONS.forEach { mode ->
                                                FilterChip(
                                                    selected = cur == mode,
                                                    enabled = !readOnly,
                                                    onClick = { edit(setting, mode) },
                                                    label = { Text(mode) },
                                                )
                                            }
                                        }
                                    }
                                    "apbRelaysIn", "apbRelaysOut" -> {
                                        val selectedRelays = cur.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            availableRelays.forEach { relay ->
                                                val on = relay in selectedRelays
                                                val rName = relayDisplayName(relayLabels, relay)
                                                FilterChip(
                                                    selected = on,
                                                    enabled = !readOnly && (on || selectedRelays.size < 10),
                                                    onClick = {
                                                        val next = if (on) selectedRelays - relay else selectedRelays + relay
                                                        edit(setting, next.sorted().joinToString(","))
                                                    },
                                                    label = { Text(rName) },
                                                    modifier = Modifier.semantics { contentDescription = "${setting.name} $rName" },
                                                )
                                            }
                                        }
                                    }
                                    "apbCounterEvery" -> {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            APB_COUNTER_OPTIONS.forEach { opt ->
                                                FilterChip(
                                                    selected = cur == opt,
                                                    enabled = !readOnly,
                                                    onClick = { edit(setting, opt) },
                                                    label = { Text(opt) },
                                                )
                                            }
                                        }
                                    }
                                    "apbCounterReset" -> {
                                        OutlinedTextField(
                                            value = cur,
                                            onValueChange = { edit(setting, it.filter(Char::isDigit).take(5)) },
                                            placeholder = { Text("0–65535") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    "apbResyncAll" -> Unit
                                    "apbScheduleEnabled" -> {
                                        if (cur == "Yes") {
                                            if (schedTimeField != null) {
                                                val schedTimeVal by remember(schedTimeField.key, schedTimeField.value) {
                                                    computedStateOf { edits[schedTimeField.key] ?: schedTimeField.value }
                                                }
                                                TimePickerField(
                                                    label = "Re-Sync time",
                                                    value = schedTimeVal,
                                                    onValueChange = { edit(schedTimeField, it) },
                                                    enabled = !readOnly,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                            if (schedDaysField != null) {
                                                val schedDaysVal by remember(schedDaysField.key, schedDaysField.value) {
                                                    computedStateOf { edits[schedDaysField.key] ?: schedDaysField.value }
                                                }
                                                WeekdayToggleRow(
                                                    bits = schedDaysVal,
                                                    enabled = !readOnly,
                                                    labelPrefix = "Re-Sync",
                                                    onToggle = { d -> edit(schedDaysField, toggleBitString(current(schedDaysField), d, 7)) },
                                                )
                                            }
                                        }
                                    }
                                    "apbResyncList" -> {
                                        OutlinedTextField(
                                            value = cur,
                                            onValueChange = { edit(setting, it.filter { ch -> ch.isDigit() || ch == ',' }) },
                                            placeholder = { Text("Up to 5 device IDs, comma-separated") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    else -> if (setting.editable) {
                                        val apbMaxLen = setting.maxLength
                                        OutlinedTextField(
                                            value = cur,
                                            onValueChange = { edit(setting, if (apbMaxLen != null) it.take(apbMaxLen) else it) },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.ElevatorRef -> {
                        items(ELEVATOR_REFS, key = { "er-$it" }, contentType = { "elevator_ref_row" }) { ref ->
                            val elevsField = byKey["elevator${ref}Elevators"]
                            val timeField = byKey["elevator${ref}Time"]
                            if (elevsField != null && timeField != null) {
                                val elevsEdited by remember(elevsField.key) { computedStateOf { edits[elevsField.key] } }
                                val timeEdited by remember(timeField.key) { computedStateOf { edits[timeField.key] } }
                                val elevsBits = elevsEdited ?: elevsField.value
                                val timeVal = timeEdited ?: timeField.value
                                val dirty = elevsEdited != null || timeEdited != null
                                val pending = elevsField.value != elevsField.gate || timeField.value != timeField.gate
                                val active = elevsBits.contains('1') || timeVal.isNotBlank()
                                val (pillText, pillTone) = when {
                                    dirty -> "Unsaved" to PillTone.Primary
                                    pending -> "Not sent" to PillTone.Success
                                    active -> "Active" to PillTone.Success
                                    else -> "Unused" to PillTone.Neutral
                                }
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        StatusPill("ER$ref", tone = if (active) PillTone.Primary else PillTone.Neutral)
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Elevators (1–8)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            ELEVATOR_NUMBERS.forEach { elevNum ->
                                                val bitIdx = elevNum - 1
                                                val on = elevsBits.getOrNull(bitIdx) == '1'
                                                FilterChip(
                                                    selected = on,
                                                    enabled = !readOnly,
                                                    onClick = { edit(elevsField, toggleBitString(current(elevsField), bitIdx, 8)) },
                                                    label = { Text("$elevNum") },
                                                    modifier = Modifier.semantics { contentDescription = "ER$ref elevator $elevNum" },
                                                )
                                            }
                                        }
                                    }
                                    OutlinedTextField(
                                        value = timeVal,
                                        onValueChange = { edit(timeField, it.filter(Char::isDigit).take(3)) },
                                        label = { Text("Floor button duration (seconds)") },
                                        singleLine = true,
                                        enabled = !readOnly,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }

                    BoardSection.RelayElevator -> {
                        items(availableRelays, key = { "rel-elev-$it" }, contentType = { "relay_elevator_row" }) { relay ->
                            val elevsField = byKey["relay${relay}Elevators"]
                            if (elevsField != null) {
                                val elevsEdited by remember(elevsField.key) { computedStateOf { edits[elevsField.key] } }
                                val elevsBits = elevsEdited ?: elevsField.value
                                val dirty = elevsEdited != null
                                val pending = elevsField.value != elevsField.gate
                                val active = elevsBits.contains('1')
                                val rName = relayDisplayName(relayLabels, relay)
                                val (pillText, pillTone) = when {
                                    dirty -> "Unsaved" to PillTone.Primary
                                    pending -> "Not sent" to PillTone.Success
                                    active -> "Active" to PillTone.Success
                                    else -> "Unused" to PillTone.Neutral
                                }
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(rName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        StatusPill(pillText, tone = pillTone)
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Elevators (1–8)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            ELEVATOR_NUMBERS.forEach { elevNum ->
                                                val bitIdx = elevNum - 1
                                                val on = elevsBits.getOrNull(bitIdx) == '1'
                                                FilterChip(
                                                    selected = on,
                                                    enabled = !readOnly,
                                                    onClick = { edit(elevsField, toggleBitString(current(elevsField), bitIdx, 8)) },
                                                    label = { Text("$elevNum") },
                                                    modifier = Modifier.semantics { contentDescription = "$rName elevator $elevNum" },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    BoardSection.DeviceAssociation -> {
                        if (deviceStates.isEmpty()) {
                            item(key = "device-assoc-empty", contentType = "device_assoc_empty") {
                                BubbleCard {
                                    Text(
                                        text = "No device associations configured yet.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = deviceStates,
                                key = { idx, _ -> "device-assoc-$idx" },
                                contentType = { _, _ -> "device_assoc_row" },
                            ) { idx, row ->
                                DeviceAssociationRow(
                                    index = idx,
                                    row = row,
                                    enabled = !readOnly && !savingDevices,
                                    onChange = { updated -> deviceStates[idx] = updated },
                                    onRemove = { deviceStates.removeAt(idx) },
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
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                            Text("Add device association")
                                        }
                                    }
                                    Button(
                                        enabled = !savingDevices,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            savingDevices = true
                                            error = null
                                            scope.launch {
                                                val cleaned = deviceStates
                                                    .map { d ->
                                                        DeviceRangeFormState(
                                                            name = d.name.trim(),
                                                            from = d.from.trim(),
                                                            to = d.to.trim(),
                                                        )
                                                    }
                                                    .filter { it.name.isNotEmpty() || it.from.isNotEmpty() || it.to.isNotEmpty() }
                                                    .take(MAX_DEVICE_ASSOCIATIONS)
                                                val arr = JsonArray(
                                                    cleaned.map { d ->
                                                        buildJsonObject {
                                                            put("name", JsonPrimitive(d.name))
                                                            put("from", JsonPrimitive(d.from))
                                                            put("to", JsonPrimitive(d.to))
                                                        }
                                                    },
                                                )
                                                val body = buildJsonObject { put("deviceAssociation", arr) }
                                                runCatchingNonFatal {
                                                    val res = api.updatePrefs(gatePhone, body)
                                                    if (!res.isSuccessful) {
                                                        val raw = res.errorBody()?.string().orEmpty()
                                                        val msg = runCatching {
                                                            ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw).error
                                                        }.getOrNull()
                                                        error(msg ?: "Save failed (HTTP ${res.code()})")
                                                    }
                                                }
                                                    .onSuccess {
                                                        deviceStates.clear()
                                                        deviceStates.addAll(cleaned)
                                                        onMessage("Device association saved.")
                                                        onReloadGate()
                                                    }
                                                    .onFailure { error = it.message ?: "Save failed" }
                                                savingDevices = false
                                            }
                                        },
                                    ) { Text(if (savingDevices) "Saving…" else "Save device association") }
                                }
                            }
                        }
                    }

                    BoardSection.Display, BoardSection.System -> {
                        if (activeSection == BoardSection.Display) {
                            item(key = "display-mode", contentType = "display_mode") {
                                BubbleCard {
                                    Text("LCD Message Layout", style = MaterialTheme.typography.titleSmall)
                                    SingleChoiceSegmentedButtonRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        space = 2.dp,
                                    ) {
                                        DisplayLayoutMode.entries.forEachIndexed { idx, mode ->
                                            SegmentedButton(
                                                selected = displayMode == mode,
                                                onClick = { displayMode = mode },
                                                shape = SegmentedButtonDefaults.itemShape(
                                                    index = idx,
                                                    count = DisplayLayoutMode.entries.size,
                                                ),
                                                border = NO_BOARD_SEGMENT_BORDER,
                                                colors = SegmentedButtonDefaults.colors(
                                                    inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                    activeBorderColor = Color.Transparent,
                                                    inactiveBorderColor = Color.Transparent,
                                                ),
                                                label = { Text(mode.label, maxLines = 1) },
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Switch between 2-line (Single Line) and 8-line display messages. Defaults to the layout currently populated on the gate.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        items(
                            sectionFields,
                            key = { it.key },
                            contentType = { if (it.editable) "setting_editable" else "setting_readonly" },
                        ) { setting ->
                            val edited by remember(setting.key) { computedStateOf { edits[setting.key] } }
                            val dirty = edited != null
                            val cur = edited ?: setting.value
                            val pending = setting.value != setting.gate
                            BubbleCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(setting.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
                                        BOARD_FIELD_HELP[setting.key]?.let { help ->
                                            HelpIconButton(title = setting.name, text = help)
                                        }
                                    }
                                    if (!setting.editable) {
                                        StatusPill(cur.ifBlank { "—" }, tone = PillTone.Neutral)
                                    } else if (dirty || pending) {
                                        StatusPill(if (dirty) "Unsaved" else "Not sent", tone = if (dirty) PillTone.Primary else PillTone.Success)
                                    }
                                }
                                val sysNote = setting.note
                                if (!sysNote.isNullOrBlank()) {
                                    Text(sysNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (setting.editable) {
                                    when (setting.key) {
                                        "outsideLineDigit" -> OutlinedTextField(
                                            value = cur,
                                            onValueChange = { edit(setting, it.filter(Char::isDigit).take(1)) },
                                            placeholder = { Text("0–9 (or blank)") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        "talkTime" -> OutlinedTextField(
                                            value = cur,
                                            onValueChange = { edit(setting, it.filter { ch -> ch.isDigit() || ch == ':' }.take(5)) },
                                            placeholder = { Text("m:ss (e.g. 1:30)") },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        else -> OutlinedTextField(
                                            value = cur,
                                            onValueChange = { next ->
                                                val ascii = next.filter { ch -> ch in ' '..'~' }
                                                val maxLen = setting.maxLength
                                                edit(setting, if (maxLen != null) ascii.take(maxLen) else ascii)
                                            },
                                            singleLine = true,
                                            enabled = !readOnly,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                            modifier = Modifier.fillMaxWidth(),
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToneOpenDigitDropdown(
    label: String,
    value: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val displayText = if (value.isBlank()) "Off" else value
    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = displayText,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && enabled) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
        ) {
            TONE_OPEN_DIGIT_OPTIONS.forEach { (stored, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        onSelect(stored)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun DeviceAssociationRow(
    index: Int,
    row: DeviceRangeFormState,
    enabled: Boolean,
    onChange: (DeviceRangeFormState) -> Unit,
    onRemove: () -> Unit,
) {
    BubbleCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill("#${index + 1}", tone = if (row.name.isNotBlank()) PillTone.Primary else PillTone.Neutral)
            OutlinedTextField(
                value = row.name,
                onValueChange = { onChange(row.copy(name = it.take(12))) },
                label = { Text("Device name") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
            if (enabled) {
                IconButton(onClick = onRemove) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = "Remove device association #${index + 1}",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = row.from,
                onValueChange = { onChange(row.copy(from = it.filter(Char::isDigit).take(5))) },
                label = { Text("From") },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = row.to,
                onValueChange = { onChange(row.copy(to = it.filter(Char::isDigit).take(5))) },
                label = { Text("To") },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
    }
}
