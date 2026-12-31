package com.doorking.gate.feature.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DeviceRangeDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateSettingRowDto
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Draft callbacks surfaced into the bottom-bar Gate sheet (Green Save / Red Discard). */
data class SettingsDraftActions(
    val unsavedCount: Int,
    val save: () -> Unit,
    val discard: () -> Unit,
    val saveEnabled: Boolean = true
)

enum class BoardSection(val title: String, val group: String, val helpText: String, val tabTitle: String = title) {
    RELAYS(
        "Relays",
        "Relays",
        "Relay names (kept on this server, never sent to the gate) plus strike times, tone-open digits, entry code ranges, postal switch, and rotary dial 9 settings for Relays 0–2."
    ),
    FACILITY(
        "Facility Codes",
        "Facility Codes",
        "A facility code is a number shared by a batch of cards (000–255). When enabled, the gate accepts only cards whose facility code is in this list."
    ),
    HOLIDAYS(
        "Holidays",
        "Holidays",
        "Dates the gate treats as holidays (month and day only). On these dates the HOL row of Hold Open applies, and TZ4 of each security level applies when Holidays for Security Levels is enabled."
    ),
    SECURITY(
        "Security Levels",
        "Security",
        "A security level controls when a code or card works. Each of its 4 time zones sets a time window (start, end, days) and which relays it may open."
    ),
    HOLD_OPEN(
        "Hold Open",
        "Hold Open",
        "Times when the gate stays open automatically, such as during business hours. Each row defines a start and end time, weekdays, and the relays held open. The HOL row applies on holidays."
    ),
    DISPLAY(
        "Display",
        "Display",
        "LCD greeting and instruction messages shown on the entry panel screen. Choose 2-Line (Single Line) or 8-Line to match your entry panel's display."
    ),
    APB(
        "Anti-Pass Back",
        "Anti-Pass Back",
        "Anti-pass back prevents one card from letting multiple people in: a card used on an In relay must be used on an Out relay before it works on In again (applies to security levels 2–27)."
    ),
    ELEVATOR_REF(
        "Elevator Reference",
        "Elevator",
        "For each Elevator Reference (ER1–ER8), select which elevators (1–8) a visitor may use and how many seconds the resident's floor button stays active.",
        tabTitle = "Elevators"
    ),
    RELAY_ELEVATOR(
        "Relay / Elevator",
        "Relay Elevator",
        "Check which elevators (1–8) each relay controls. Tracker relays 3–18 appear when enabled.",
        tabTitle = "Relay / Elev."
    ),
    SYSTEM(
        "Gate Settings",
        "System",
        "Hardware and dialing settings stored on the gate board, including call talk time, outside line digit, and read-only memory/firmware diagnostics."
    ),
    DEVICE_ASSOCIATION(
        "Device Association",
        "Device Association",
        "Friendly names for ranges of card or clicker numbers (for example 00001–00500 = Residents). Shown as the Event Type on the Activity feed.",
        tabTitle = "Device Assoc."
    )
}

internal val BOARD_FIELD_HELP = mapOf(
    "holidaysForSecurity" to
        "Makes Time Zone 4 of every security level act as the holiday schedule: on holiday dates it applies instead of the level's other time zones.",
    "apbMode" to
        "Off disables anti-pass back. Passive, Active, and Trap are the gate's three modes for handling cards used out of turn.",
    "apbRelaysIn" to "Relays that count as entering the property (up to 10).",
    "apbRelaysOut" to "Relays that count as exiting the property (up to 10).",
    "apbCounterEvery" to "Records how many cards are currently inside to the transaction log at the chosen interval.",
    "apbCounterReset" to "Resets the gate's inside-facility card counter to a specific number (0–65535).",
    "apbResyncAll" to "Clears the in/out state of cards so they can be used on any relay again.",
    "talkTime" to "Maximum duration of a call from the entry panel to a resident, as minutes:seconds (up to 4:14).",
    "outsideLineDigit" to
        "Optional digit dialed before every phone number to reach an outside line (often 9). Leave blank if not needed."
)

enum class DisplayLayoutMode(val label: String, val groupName: String) {
    TWO_LINE("2-Line", "Display (single line)"),
    EIGHT_LINE("8-Line", "Display (8 line)")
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
    "systemInstruction" to "push a-z to find name or no. enter code or push call"
)

private val WHITESPACE_REGEX = Regex("\\s+")
internal val SECURITY_TIME_ZONES = listOf(1, 2, 3, 4)
internal val HOLD_OPEN_LABELS = listOf("1", "2", "3", "4", "5", "6", "7", "Hol")
internal val BOARD_RELAYS_BASE = listOf(0, 1, 2)
internal val ELEVATOR_REFS = listOf(1, 2, 3, 4, 5, 6, 7, 8)
internal val ELEVATOR_NUMBERS = listOf(1, 2, 3, 4, 5, 6, 7, 8)
internal val CLEARABLE_BOARD_SECTIONS = setOf(
    BoardSection.FACILITY,
    BoardSection.HOLIDAYS,
    BoardSection.HOLD_OPEN,
    BoardSection.ELEVATOR_REF,
    BoardSection.RELAY_ELEVATOR
)
internal val NO_BOARD_SEGMENT_BORDER = BorderStroke(0.dp, Color.Transparent)
internal val APB_MODE_OPTIONS = listOf("Off", "Passive", "Active", "Trap")
internal val APB_COUNTER_OPTIONS = listOf("Off", "15 Mins", "30 Mins", "Hour")
internal val TONE_OPEN_DIGIT_OPTIONS = listOf("" to "Off") + (1..9).map { it.toString() to it.toString() }
internal const val MAX_DEVICE_ASSOCIATIONS = 10

internal data class DeviceRangeFormState(val name: String = "", val from: String = "", val to: String = "")

internal fun nonEmptyDeviceRanges(ranges: List<DeviceRangeDto>): List<DeviceRangeFormState> = ranges
    .filter { it.name.isNotBlank() || it.from.isNotBlank() || it.to.isNotBlank() }
    .take(MAX_DEVICE_ASSOCIATIONS)
    .map { DeviceRangeFormState(name = it.name, from = it.from, to = it.to) }

internal fun cleanDeviceRanges(ranges: List<DeviceRangeFormState>): List<DeviceRangeFormState> = ranges
    .map { d -> DeviceRangeFormState(name = d.name.trim(), from = d.from.trim(), to = d.to.trim()) }
    .filter { it.name.isNotEmpty() || it.from.isNotEmpty() || it.to.isNotEmpty() }
    .take(MAX_DEVICE_ASSOCIATIONS)

/**
 * Builds a single `/prefs` PATCH body combining dirty relay labels and optional device associations.
 * Omits `relayLabels` for Series 1812 (server returns 409; 1812 relay names travel in settings `edits`).
 */
internal fun buildBoardPrefsPatch(
    dirtyRelayNames: Map<Int, String>,
    devices: List<DeviceRangeFormState>?,
    isSeries1812: Boolean = false,
    expectedRevision: String? = null
): JsonObject? {
    val includeRelays = !isSeries1812 && dirtyRelayNames.isNotEmpty()
    val includeDevices = devices != null
    if (!includeRelays && !includeDevices) return null
    return buildJsonObject {
        if (includeRelays) {
            put(
                "relayLabels",
                buildJsonObject {
                    dirtyRelayNames.forEach { (relay, rawName) ->
                        val normalized = rawName.trim().ifBlank { "Relay $relay" }
                        put(relay.toString(), JsonPrimitive(normalized))
                    }
                }
            )
        }
        if (includeDevices) {
            put(
                "deviceAssociation",
                JsonArray(
                    cleanDeviceRanges(devices).map { d ->
                        buildJsonObject {
                            put("name", JsonPrimitive(d.name))
                            put("from", JsonPrimitive(d.from))
                            put("to", JsonPrimitive(d.to))
                        }
                    }
                )
            )
        }
        expectedRevision?.let { put("expectedRevision", JsonPrimitive(it)) }
    }
}

internal data class BoardDraftSaveResult(
    val settingsSaved: Boolean = false,
    val prefsSaved: Boolean = false,
    val settingsRevision: String? = null,
    val prefsReply: GatePrefsDto? = null,
    val settingsConflict: Boolean = false,
    val prefsConflict: Boolean = false,
    val changedBlocks: List<Int> = emptyList(),
    val settingsError: String? = null,
    val prefsError: String? = null
) {
    val anySaved: Boolean get() = settingsSaved || prefsSaved

    val errorMessage: String?
        get() = when {
            settingsError != null && prefsError != null ->
                "Settings failed: $settingsError. Relay labels/devices failed: $prefsError"

            settingsError != null -> "Settings failed: $settingsError"

            prefsError != null -> "Relay labels/devices failed: $prefsError"

            else -> null
        }
}

internal suspend fun saveBoardDraft(
    api: DoorkingApi,
    gatePhone: String,
    settingsPayload: Map<String, String>,
    prefsPatch: JsonObject?,
    expectedSettingsRevision: String?,
    expectedPrefsRevision: String?,
    settingsSubmissionId: Long? = null,
    prefsSubmissionId: Long? = null
): BoardDraftSaveResult {
    var settingsSaved = false
    var settingsRevision: String? = null
    var settingsConflict = false
    var changedBlocks: List<Int> = emptyList()
    var settingsError: String? = null
    if (settingsPayload.isNotEmpty()) {
        val body = if (expectedSettingsRevision != null) {
            settingsPayload + ("expectedRevision" to expectedSettingsRevision)
        } else {
            settingsPayload
        }
        when (
            val res = saveBoardSettingsChecked(
                api = api,
                gatePhone = gatePhone,
                payload = body,
                basedOn = expectedSettingsRevision,
                submissionId = settingsSubmissionId
            )
        ) {
            is ResourceSaveResult.Ok -> {
                settingsSaved = true
                settingsRevision = res.revision
                changedBlocks = res.data.changedBlocks
            }

            is ResourceSaveResult.Conflict -> {
                settingsConflict = true
                settingsError = res.message
            }

            is ResourceSaveResult.Failed -> {
                settingsError = res.message
            }
        }
    }
    var prefsSaved = false
    var prefsReply: GatePrefsDto? = null
    var prefsConflict = false
    var prefsError: String? = null
    if (prefsPatch != null) {
        val resources = GateResourcesRegistry.forGate(gatePhone)
        when (
            val result = resources.savePrefs(
                api = api,
                basedOn = expectedPrefsRevision,
                buildPatch = { prefsPatch },
                submissionId = prefsSubmissionId,
                defaultError = "Could not save gate preferences."
            )
        ) {
            is ResourceSaveResult.Ok -> {
                prefsSaved = true
                prefsReply = result.data
            }

            is ResourceSaveResult.Conflict -> {
                prefsConflict = true
                prefsError = result.message
            }

            is ResourceSaveResult.Failed -> {
                prefsError = result.message
            }
        }
    }
    return BoardDraftSaveResult(
        settingsSaved = settingsSaved,
        prefsSaved = prefsSaved,
        settingsRevision = settingsRevision,
        prefsReply = prefsReply,
        settingsConflict = settingsConflict,
        prefsConflict = prefsConflict,
        changedBlocks = changedBlocks,
        settingsError = settingsError,
        prefsError = prefsError
    )
}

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
    val twoLineFields = fields.filter { it.group == DisplayLayoutMode.TWO_LINE.groupName }
    val eightLineFields = fields.filter { it.group == DisplayLayoutMode.EIGHT_LINE.groupName }

    val twoLineCustom = twoLineFields.count(::isCustomizedDisplayField)
    val eightLineCustom = eightLineFields.count(::isCustomizedDisplayField)

    return when {
        twoLineCustom > 0 && eightLineCustom == 0 -> DisplayLayoutMode.TWO_LINE

        eightLineCustom > 0 && twoLineCustom == 0 -> DisplayLayoutMode.EIGHT_LINE

        eightLineCustom > twoLineCustom -> DisplayLayoutMode.EIGHT_LINE

        twoLineCustom > 0 -> DisplayLayoutMode.TWO_LINE

        else -> {
            // Neither block customized yet: default to 2-Line unless 2-Line is completely blank and 8-Line is populated.
            val twoLineNonBlank = twoLineFields.count { it.value.isNotBlank() }
            val eightLineNonBlank = eightLineFields.count { it.value.isNotBlank() }
            if (twoLineNonBlank == 0 &&
                eightLineNonBlank > 0
            ) {
                DisplayLayoutMode.EIGHT_LINE
            } else {
                DisplayLayoutMode.TWO_LINE
            }
        }
    }
}

internal val DAY_LETTERS = listOf("S", "M", "T", "W", "T", "F", "S")
internal val DAY_FULL_NAMES = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

fun toggleBitString(current: String, index: Int, length: Int): String {
    val chars = current.padEnd(length, '0').toCharArray()
    if (index in chars.indices) {
        chars[index] = if (chars[index] == '1') '0' else '1'
    }
    return String(chars)
}

fun setBitString(current: String, index: Int, length: Int, on: Boolean): String {
    val base = if (current.all { it == '0' || it == '1' }) current else ""
    val chars = base.padEnd(length, '0').take(length).toCharArray()
    if (index in 0 until length) {
        chars[index] = if (on) '1' else '0'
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
        "Christmas Day" to "12/25"
    )
}

fun relayDisplayName(relayLabels: Map<String, String>, relay: Int): String =
    relayLabels[relay.toString()]?.trim()?.takeIf { it.isNotEmpty() } ?: "Relay $relay"

private val FOUR_DIGIT_CODE_REGEX = Regex("^\\d{4}$")

/**
 * Pure Decision 3B validation for Series-30 / 4E Relay 0–2 entry code ranges, matching
 * `api/src/gate-settings.ts#checkEntryCodeRanges` and `web-ui/src/settings/relay-ranges.ts`.
 *
 * - Parses all relays `[0, 1, 2]` as overlap peers even when hidden.
 * - Emits errors only for relays present in both [visibleRelays] and [touchedRelays].
 * - Rejects half-set ranges, non-4-digit values, `from > to`, and inclusive overlaps against any valid peer.
 */
fun validateRelayEntryCodeRanges(
    effectiveValues: Map<String, String>,
    touchedRelays: Set<Int>,
    visibleRelays: Set<Int> = setOf(0, 1, 2)
): Map<Int, String> {
    data class ParsedRange(val relay: Int, val from: String, val to: String, val valid: Boolean)
    val ranges = BOARD_RELAYS_BASE.map { relay ->
        val from = effectiveValues["relay${relay}EntryCodeRangeFrom"].orEmpty().trim()
        val to = effectiveValues["relay${relay}EntryCodeRangeTo"].orEmpty().trim()
        val valid = FOUR_DIGIT_CODE_REGEX.matches(from) &&
            FOUR_DIGIT_CODE_REGEX.matches(to) &&
            from.toInt() <= to.toInt()
        ParsedRange(relay = relay, from = from, to = to, valid = valid)
    }

    val errors = LinkedHashMap<Int, String>()
    for (range in ranges) {
        if (range.relay !in visibleRelays || range.relay !in touchedRelays) continue
        if (range.from.isEmpty() && range.to.isEmpty()) continue

        val name = "Relay ${range.relay} entry code range"
        if (!FOUR_DIGIT_CODE_REGEX.matches(range.from) || !FOUR_DIGIT_CODE_REGEX.matches(range.to)) {
            errors[range.relay] = "$name: set both from and to, or clear both"
            continue
        }
        val fromNum = range.from.toInt()
        val toNum = range.to.toInt()
        if (fromNum > toNum) {
            errors[range.relay] = "$name: from (${range.from}) is after to (${range.to})"
            continue
        }
        val peer = ranges.firstOrNull { other ->
            other.relay != range.relay &&
                other.valid &&
                fromNum <= other.to.toInt() &&
                other.from.toInt() <= toNum
        }
        if (peer != null) {
            errors[range.relay] =
                "$name ${range.from}-${range.to} overlaps relay ${peer.relay}'s range ${peer.from}-${peer.to}"
        }
    }
    return errors
}
