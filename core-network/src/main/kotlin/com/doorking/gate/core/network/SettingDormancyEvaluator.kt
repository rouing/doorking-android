package com.doorking.gate.core.network

import java.util.Locale

/** Pure input context for evaluating board setting dormancy ("stored, not in use"). */
data class SettingDormancyContext(
    val systemFamily: String,
    val settings: Map<String, String>,
    val capabilities: GateCapabilities,
    val tracker: GateTrackerDto? = null,
    val portalAntiPassBackEnabled: Boolean? = null
)

private val SECRET_KEYS = setOf("masterCode", "password", "dslPassword")

private val RELAY0_ONLY_KEYS = setOf(
    "relay0Time",
    "relay0ToneMomentary",
    "relay0ToneHold",
    "relay0ToneRelease",
    "relay0ToneHold1Hr",
    "relay0EntryCodeRangeFrom",
    "relay0EntryCodeRangeTo"
)

private val APB_KEYS = setOf(
    "apbMode",
    "apbRelaysIn",
    "apbRelaysOut",
    "apbCounterEvery",
    "apbCounterReset",
    "apbResyncAll",
    "apbResyncList",
    "apbScheduleEnabled",
    "apbScheduleDays",
    "apbScheduleTime"
)

private val EMAIL_1812_KEYS = setOf(
    "emailName",
    "emailOtherInfo",
    "emailAddress",
    "emailSmtp",
    "emailDns1",
    "emailSmtpPort",
    "emailGmtOffset",
    "emailAuthEnabled",
    "dslUserId"
)

private val CALL_FORWARD_ALL_KEYS = setOf(
    "callForwardName",
    "callForwardNumber",
    "callForwardTime",
    "callForwardDays",
    "callForwardHoliday"
)

private val CALL_FORWARD_SCHEDULE_KEYS = setOf("callForwardTime", "callForwardDays", "callForwardHoliday")
private val DND_CHILD_KEYS = setOf("dndTime", "dndDays", "dndHoliday")

private val FACILITY_CODE_RE = Regex("^facilityCode([1-9]|10)$")
private val HOLIDAY_S30_RE = Regex("^holiday([1-9]|[12]\\d|3[0-2])$")
private val HOLD_OPEN_ROW_RE = Regex("^holdOpen([1-7]|Hol)(Begin|End|Days)$")
private val HOLD_OPEN_RELAY_RE = Regex("^holdOpenRelay([0-9]|1[0-8])$")
private val ELEVATOR_REF_RE = Regex("^elevator([1-8])(Time|Elevators)$")
private val RELAY_ELEVATORS_RE = Regex("^relay([0-9]|1[0-8])Elevators$")
private val SECURITY_ROW_RE = Regex("^sec([2-9]|[12]\\d|30)tz([1-4])(Begin|End|Days|Relays|Floors)$")
private val TZ_1812_CHILD_RE = Regex("^timeZone([1-4])(Time|Days|Holiday|Relays)$")
private val HOLD_OPEN_1812_CHILD_RE = Regex("^holdOpen([1-4])(Time|Days|Holiday|Relays)$")
private val NOTIFY_TX_1812_RE = Regex("^notifyTx([0-2][0-9a-f]|3[0-4])$", RegexOption.IGNORE_CASE)
private val DEV_NOTIFY_1812_RE = Regex("^devNotify([1-9]|1\\d|20)$")
private val ALL_ZEROS_RE = Regex("^0+$")
private val BINARY_MASK_RE = Regex("^[01]+$")
private val BINARY_MASK_8_RE = Regex("^[01]{8}$")
private val ONE_OR_TWO_DIGITS_RE = Regex("^\\d{1,2}$")

private const val RAW_ZERO_APB = "? (0x0)"
private const val RAW_ZERO_HOLIDAY = "? (0000)"

private fun isAllZeros(value: String): Boolean = ALL_ZEROS_RE.matches(value)
private fun isEmptyMask(value: String): Boolean = value.isEmpty() || isAllZeros(value)
private fun isEmptyBool(value: String): Boolean = value.isEmpty() || value == "No"

private fun isTracker1Active(capabilities: GateCapabilities, tracker: GateTrackerDto?): Boolean =
    capabilities.supportsTracker && tracker?.enabled == true && tracker.tracker1

private fun isTracker2Active(capabilities: GateCapabilities, tracker: GateTrackerDto?): Boolean =
    capabilities.supportsTracker && tracker?.enabled == true && tracker.tracker2

private fun isRelayAvailable(relay: Int, capabilities: GateCapabilities, tracker: GateTrackerDto?): Boolean =
    when (relay) {
        0 -> capabilities.supportsRelay0
        1, 2 -> true
        in 3..10 -> isTracker2Active(capabilities, tracker)
        in 11..18 -> isTracker1Active(capabilities, tracker)
        else -> false
    }

/** Relays board schedules can use. Unlike openable relays, this includes Tracker command relays. */
fun boardAvailableRelays(capabilities: GateCapabilities, tracker: GateTrackerDto?): List<Int> =
    capabilities.filterRelays((0..18).filter { isRelayAvailable(it, capabilities, tracker) })

private fun formatRelayList(relays: List<Int>): String =
    if (relays.size == 1) "Relay ${relays[0]}" else "Relays ${relays.joinToString(", ")}"

private fun describeUnavailableTrackerRelays(
    trackerRelays: List<Int>,
    ctx: SettingDormancyContext
): Pair<String, String> {
    val relayText = formatRelayList(trackerRelays)
    val single = trackerRelays.size == 1
    val hasT2 = trackerRelays.any { it in 3..10 }
    val hasT1 = trackerRelays.any { it in 11..18 }

    if (!ctx.capabilities.supportsTracker) {
        val verb = if (single) "requires" else "require"
        return "supportsTracker" to "$relayText $verb Tracker expansion, which is not supported on this gate."
    }
    if (ctx.tracker?.enabled != true) {
        val verb = if (single) "is" else "are"
        return "tracker.enabled" to "$relayText $verb inactive while Tracker expansion is off."
    }
    if (hasT1 && hasT2) {
        return "tracker" to "$relayText are inactive while Tracker 1 and Tracker 2 are off."
    }
    if (hasT2) {
        val verb = if (single) "is" else "are"
        return "tracker.tracker2" to "$relayText $verb inactive while Tracker 2 (relays 3–10) is off."
    }
    val verb = if (single) "is" else "are"
    return "tracker.tracker1" to "$relayText $verb inactive while Tracker 1 (relays 11–18) is off."
}

private fun decodeCsvRelays(value: String): List<Int> {
    if (value.isEmpty() || value.startsWith("? (")) return emptyList()
    val seen = sortedSetOf<Int>()
    for (part in value.split(',')) {
        val trimmed = part.trim()
        if (!ONE_OR_TWO_DIGITS_RE.matches(trimmed)) continue
        val relay = trimmed.toInt()
        if (relay in 0..18) seen.add(relay)
    }
    return seen.toList()
}

private fun decodePositionMaskRelays(value: String, maxLen: Int): List<Int> {
    if (value.isEmpty() || value.length > maxLen || !BINARY_MASK_RE.matches(value)) return emptyList()
    return buildList {
        for (i in value.indices) {
            if (value[i] == '1') add(i)
        }
    }
}

private fun evaluateSelectedRelays(selectedRelays: List<Int>, ctx: SettingDormancyContext): SettingDormancyDto? {
    if (selectedRelays.isEmpty()) return null
    val unavailable = selectedRelays.filter { !isRelayAvailable(it, ctx.capabilities, ctx.tracker) }
    if (unavailable.isEmpty()) return null

    val extent = if (unavailable.size == selectedRelays.size) "whole" else "partial"
    if (0 in unavailable) {
        val trackerRelays = unavailable.filter { it >= 3 }
        val reason = if (trackerRelays.isNotEmpty()) {
            "Relay 0 is not supported on this gate; ${describeUnavailableTrackerRelays(trackerRelays, ctx).second}"
        } else {
            "Relay 0 is not supported on this gate."
        }
        return SettingDormancyDto(
            code = "CAPABILITY_UNSUPPORTED",
            extent = extent,
            controlledBy = "supportsRelay0",
            dormantRelays = unavailable,
            reason = reason
        )
    }

    val (controlledBy, reason) = describeUnavailableTrackerRelays(unavailable, ctx)
    return SettingDormancyDto(
        code = "TRACKER_OFF",
        extent = extent,
        controlledBy = controlledBy,
        dormantRelays = unavailable,
        reason = reason
    )
}

private fun hasAvailableHoldOpenRelay(rowIndex: Int, ctx: SettingDormancyContext): Boolean {
    for (relay in 0..18) {
        if (!isRelayAvailable(relay, ctx.capabilities, ctx.tracker)) continue
        val mask = ctx.settings["holdOpenRelay$relay"] ?: continue
        if (mask.length == 8 && BINARY_MASK_8_RE.matches(mask) && mask[rowIndex] == '1') return true
    }
    return false
}

// Blank holdOpenHolDays does not make holidays dormant.
private fun isHoldOpenHolidayInUse(ctx: SettingDormancyContext): Boolean {
    val hasTime = !ctx.settings["holdOpenHolBegin"].isNullOrEmpty() ||
        !ctx.settings["holdOpenHolEnd"].isNullOrEmpty()
    return hasTime && hasAvailableHoldOpenRelay(7, ctx)
}

private fun isNonEmptyApbValue(key: String, value: String): Boolean {
    if (value.isEmpty()) return false
    if (key == "apbMode" || key == "apbCounterEvery") return value != "Off"
    if (key == "apbResyncAll" || key == "apbScheduleEnabled") return value != "No"
    if (key == "apbScheduleDays") return !isAllZeros(value)
    return true
}

private fun evaluateApbSetting(key: String, value: String, ctx: SettingDormancyContext): SettingDormancyDto? {
    if (!isNonEmptyApbValue(key, value)) return null

    if (!ctx.capabilities.supportsApb) {
        return SettingDormancyDto(
            code = "CAPABILITY_UNSUPPORTED",
            extent = "whole",
            controlledBy = "supportsApb",
            reason = "Anti-Pass Back is not supported on this gate."
        )
    }
    if (ctx.portalAntiPassBackEnabled == false) {
        return SettingDormancyDto(
            code = "PORTAL_CAPABILITY_OFF",
            extent = "whole",
            controlledBy = "portalAntiPassBackEnabled",
            reason = "Anti-Pass Back is disabled for this system in DK Cloud."
        )
    }
    if (key == "apbMode") {
        return if (value == RAW_ZERO_APB) {
            SettingDormancyDto(
                code = "RAW_UNRECOGNIZED",
                extent = "whole",
                controlledBy = "apbMode",
                reason = "Anti-Pass Back mode holds raw zero byte (? (0x0)) and is treated as Off."
            )
        } else {
            null
        }
    }

    val apbMode = ctx.settings["apbMode"]
    if (apbMode == "Off" || apbMode == RAW_ZERO_APB) {
        return SettingDormancyDto(
            code = "PARENT_DISABLED",
            extent = "whole",
            controlledBy = "apbMode",
            reason = "Anti-Pass Back is off."
        )
    }

    if (key == "apbCounterReset") {
        return if (ctx.settings["apbCounterEvery"] == "Off") {
            SettingDormancyDto(
                code = "PARENT_DISABLED",
                extent = "whole",
                controlledBy = "apbCounterEvery",
                reason = "Record Facility Counter Every is off."
            )
        } else {
            null
        }
    }

    if (key == "apbScheduleDays" || key == "apbScheduleTime") {
        return if (ctx.settings["apbScheduleEnabled"] != "Yes") {
            SettingDormancyDto(
                code = "PARENT_DISABLED",
                extent = "whole",
                controlledBy = "apbScheduleEnabled",
                reason = "Scheduled Re-Sync All is off."
            )
        } else {
            null
        }
    }

    if (key == "apbRelaysIn" || key == "apbRelaysOut") {
        return evaluateSelectedRelays(decodeCsvRelays(value), ctx)
    }

    return null
}

private fun missingScheduleParts(hasBegin: Boolean, hasEnd: Boolean, hasDays: Boolean): MutableList<String> {
    val missing = mutableListOf<String>()
    if (!hasBegin && !hasEnd) {
        missing.add("begin and end times")
    } else if (!hasBegin) {
        missing.add("begin time")
    } else if (!hasEnd) {
        missing.add("end time")
    }
    if (!hasDays) missing.add("days")
    return missing
}

private fun evaluateHoldOpenRow(
    label: String,
    field: String,
    value: String,
    ctx: SettingDormancyContext
): SettingDormancyDto? {
    val empty = if (field == "Days") isEmptyMask(value) else value.isEmpty()
    if (empty) return null

    val rowIndex = if (label == "Hol") 7 else label.toInt() - 1
    val hasBegin = !ctx.settings["holdOpen${label}Begin"].isNullOrEmpty()
    val hasEnd = !ctx.settings["holdOpen${label}End"].isNullOrEmpty()
    val hasDays = !isEmptyMask(ctx.settings["holdOpen${label}Days"].orEmpty())
    val hasRelay = hasAvailableHoldOpenRelay(rowIndex, ctx)
    val missing = missingScheduleParts(hasBegin, hasEnd, hasDays)
    if (!hasRelay) missing.add("an active relay")
    if (missing.isEmpty()) return null

    return SettingDormancyDto(
        code = "SLOT_INAPPLICABLE",
        extent = "whole",
        controlledBy = "holdOpen$label",
        reason = "Hold Open row $label is incomplete (missing ${missing.joinToString(", ")})."
    )
}

private fun evaluateSecurityRow(
    level: String,
    tz: String,
    field: String,
    value: String,
    ctx: SettingDormancyContext
): SettingDormancyDto? {
    val empty = if (field == "Days" || field == "Relays") isEmptyMask(value) else value.isEmpty()
    if (empty) return null

    if (!ctx.capabilities.supportsSecurityLevels) {
        return SettingDormancyDto(
            code = "CAPABILITY_UNSUPPORTED",
            extent = "whole",
            controlledBy = "supportsSecurityLevels",
            reason = "Security levels are not supported on this gate."
        )
    }

    val prefix = "sec${level}tz$tz"
    val hasBegin = !ctx.settings["${prefix}Begin"].isNullOrEmpty()
    val hasEnd = !ctx.settings["${prefix}End"].isNullOrEmpty()
    val hasDays = !isEmptyMask(ctx.settings["${prefix}Days"].orEmpty())
    val missing = missingScheduleParts(hasBegin, hasEnd, hasDays)
    if (missing.isNotEmpty()) {
        return SettingDormancyDto(
            code = "SLOT_INAPPLICABLE",
            extent = "whole",
            controlledBy = prefix,
            reason = "Security level $level TZ$tz is incomplete (missing ${missing.joinToString(", ")})."
        )
    }

    val selectedRelays = decodePositionMaskRelays(ctx.settings["${prefix}Relays"].orEmpty(), 19)
    if (field == "Relays") {
        return evaluateSelectedRelays(selectedRelays, ctx)
    }

    val hasAvailableRelays = selectedRelays.any { isRelayAvailable(it, ctx.capabilities, ctx.tracker) }
    val hasFloors = ctx.settings["${prefix}Floors"].orEmpty().trim().isNotEmpty()
    if (!hasAvailableRelays && !hasFloors) {
        return SettingDormancyDto(
            code = "SLOT_INAPPLICABLE",
            extent = "whole",
            controlledBy = prefix,
            reason = "Security level $level TZ$tz has no active relays or floors selected."
        )
    }
    return null
}

private fun evaluateTrackerLockedStrikeTime(
    relay: Int,
    value: String,
    ctx: SettingDormancyContext
): SettingDormancyDto? {
    val locked = if (relay == 1) {
        isTracker1Active(ctx.capabilities, ctx.tracker)
    } else {
        isTracker2Active(ctx.capabilities, ctx.tracker)
    }
    if (!locked) return null
    val hasStored = value.isNotEmpty() && value != "0"
    return SettingDormancyDto(
        code = "TRACKER_LOCKED",
        extent = "whole",
        controlledBy = if (relay == 1) "tracker.tracker1" else "tracker.tracker2",
        reason = if (hasStored) {
            "Tracker $relay locks Relay $relay strike time to 0s; " +
                "the saved value is restored when Tracker $relay is turned off."
        } else {
            "Tracker $relay locks Relay $relay strike time to 0s."
        },
        storedValue = if (hasStored) value else null
    )
}

private fun evaluateSeries30Or4e(key: String, ctx: SettingDormancyContext): SettingDormancyDto? {
    val value = ctx.settings[key].orEmpty()

    if (key == "relay1Time") return evaluateTrackerLockedStrikeTime(1, value, ctx)
    if (key == "relay2Time") return evaluateTrackerLockedStrikeTime(2, value, ctx)

    if (key == "outsideLineDigit") {
        if (value.isEmpty() || ctx.capabilities.supportsOutsideLineDigit) return null
        return SettingDormancyDto(
            code = "CAPABILITY_UNSUPPORTED",
            extent = "whole",
            controlledBy = "supportsOutsideLineDigit",
            reason = "Outside line digit is not supported on this gate."
        )
    }

    if (key in RELAY0_ONLY_KEYS) {
        val empty = if (key == "relay0Time") value.isEmpty() || value == "0" else value.isEmpty()
        if (empty || ctx.capabilities.supportsRelay0) return null
        return SettingDormancyDto(
            code = "CAPABILITY_UNSUPPORTED",
            extent = "whole",
            controlledBy = "supportsRelay0",
            dormantRelays = listOf(0),
            reason = "Relay 0 is not supported on this gate."
        )
    }

    if (key == "relayPostalSwitch" || key == "relayRotaryDial9") {
        return evaluateSelectedRelays(decodePositionMaskRelays(value, 8), ctx)
    }

    if (key == "holidaysForSecurity") {
        if (isEmptyBool(value) || ctx.capabilities.supportsSecurityLevels) return null
        return SettingDormancyDto(
            code = "CAPABILITY_UNSUPPORTED",
            extent = "whole",
            controlledBy = "supportsSecurityLevels",
            reason = "Security levels are not supported on this gate."
        )
    }

    if (key in APB_KEYS) return evaluateApbSetting(key, value, ctx)

    if (FACILITY_CODE_RE.matches(key)) {
        if (value.isEmpty() || ctx.settings["facilityEnabled"] == "Yes") return null
        return SettingDormancyDto(
            code = "PARENT_DISABLED",
            extent = "whole",
            controlledBy = "facilityEnabled",
            reason = "Facility codes are disabled."
        )
    }

    if (HOLIDAY_S30_RE.matches(key)) {
        if (value.isEmpty()) return null
        if (value == RAW_ZERO_HOLIDAY) {
            return SettingDormancyDto(
                code = "RAW_UNRECOGNIZED",
                extent = "whole",
                controlledBy = key,
                reason = "Holiday slot holds raw zero bytes (? (0000)) and is ignored by the gate."
            )
        }
        val secHolidaysOn = ctx.capabilities.supportsSecurityLevels && ctx.settings["holidaysForSecurity"] == "Yes"
        if (secHolidaysOn || isHoldOpenHolidayInUse(ctx)) return null
        return SettingDormancyDto(
            code = "PARENT_DISABLED",
            extent = "whole",
            controlledBy = "holidaysForSecurity",
            reason = "Neither Holidays for Security Levels nor Hold Open holiday row is active."
        )
    }

    HOLD_OPEN_RELAY_RE.matchEntire(key)?.let { match ->
        if (isEmptyMask(value)) return null
        return evaluateSelectedRelays(listOf(match.groupValues[1].toInt()), ctx)
    }

    HOLD_OPEN_ROW_RE.matchEntire(key)?.let { match ->
        return evaluateHoldOpenRow(match.groupValues[1], match.groupValues[2], value, ctx)
    }

    ELEVATOR_REF_RE.matchEntire(key)?.let { match ->
        val empty = if (match.groupValues[2] == "Elevators") isEmptyMask(value) else value.isEmpty()
        if (empty || ctx.capabilities.supportsElevators) return null
        return SettingDormancyDto(
            code = "CAPABILITY_UNSUPPORTED",
            extent = "whole",
            controlledBy = "supportsElevators",
            reason = "Elevator control is not supported on this gate."
        )
    }

    RELAY_ELEVATORS_RE.matchEntire(key)?.let { match ->
        if (isEmptyMask(value)) return null
        val relay = match.groupValues[1].toInt()
        if (relay == 0 && !ctx.capabilities.supportsRelay0) {
            return evaluateSelectedRelays(listOf(0), ctx)
        }
        if (!ctx.capabilities.supportsElevators) {
            return SettingDormancyDto(
                code = "CAPABILITY_UNSUPPORTED",
                extent = "whole",
                controlledBy = "supportsElevators",
                reason = "Elevator control is not supported on this gate."
            )
        }
        return if (relay >= 3) evaluateSelectedRelays(listOf(relay), ctx) else null
    }

    SECURITY_ROW_RE.matchEntire(key)?.let { match ->
        return evaluateSecurityRow(match.groupValues[1], match.groupValues[2], match.groupValues[3], value, ctx)
    }

    return null
}

private fun isEmpty1812ScheduleField(field: String, value: String): Boolean = when (field) {
    "Days" -> value.isEmpty() || value == "-------" || isAllZeros(value)
    "Holiday" -> isEmptyBool(value)
    else -> value.isEmpty()
}

private fun isEmpty1812EmailChild(key: String, value: String): Boolean? {
    if (key in EMAIL_1812_KEYS) {
        if (value.isEmpty()) return true
        if (key == "emailDns1") return value == "0.0.0.0"
        if (key == "emailSmtpPort" || key == "emailGmtOffset") return value == "0"
        if (key == "emailAuthEnabled") return value == "No"
        return false
    }
    if (NOTIFY_TX_1812_RE.matches(key)) return isEmptyBool(value)
    if (DEV_NOTIFY_1812_RE.matches(key)) return value.isEmpty()
    return null
}

private fun evaluateSeries1812(key: String, ctx: SettingDormancyContext): SettingDormancyDto? {
    val value = ctx.settings[key].orEmpty()

    TZ_1812_CHILD_RE.matchEntire(key)?.let { match ->
        val slot = match.groupValues[1]
        if (isEmpty1812ScheduleField(match.groupValues[2], value)) return null
        val parent = "timeZone${slot}Active"
        if (ctx.settings[parent] == "Yes") return null
        return SettingDormancyDto(
            code = "PARENT_DISABLED",
            extent = "whole",
            controlledBy = parent,
            reason = "Time Zone $slot is inactive."
        )
    }

    HOLD_OPEN_1812_CHILD_RE.matchEntire(key)?.let { match ->
        val slot = match.groupValues[1]
        if (isEmpty1812ScheduleField(match.groupValues[2], value)) return null
        val parent = "holdOpen${slot}Active"
        if (ctx.settings[parent] == "Yes") return null
        return SettingDormancyDto(
            code = "PARENT_DISABLED",
            extent = "whole",
            controlledBy = parent,
            reason = "Hold Open $slot is inactive."
        )
    }

    if (key in CALL_FORWARD_ALL_KEYS) {
        val suffix = key.removePrefix("callForward")
        if (isEmpty1812ScheduleField(suffix, value)) return null
        val mode = ctx.settings["callForwardMode"]
        if (mode == "0") {
            return SettingDormancyDto(
                code = "PARENT_DISABLED",
                extent = "whole",
                controlledBy = "callForwardMode",
                reason = "Call forward is off."
            )
        }
        if (mode == "1" && key in CALL_FORWARD_SCHEDULE_KEYS) {
            return SettingDormancyDto(
                code = "PARENT_DISABLED",
                extent = "whole",
                controlledBy = "callForwardMode",
                reason = "Call forward is set to Always, so schedule settings are not used."
            )
        }
        return null
    }

    if (key in DND_CHILD_KEYS) {
        val suffix = key.removePrefix("dnd")
        if (isEmpty1812ScheduleField(suffix, value)) return null
        if (ctx.settings["dndEnabled"] == "Yes") return null
        return SettingDormancyDto(
            code = "PARENT_DISABLED",
            extent = "whole",
            controlledBy = "dndEnabled",
            reason = "Do Not Disturb is off."
        )
    }

    val emailChildEmpty = isEmpty1812EmailChild(key, value)
    if (emailChildEmpty != null) {
        if (emailChildEmpty) return null
        if (ctx.settings["emailDisabled"] == "1") {
            return SettingDormancyDto(
                code = "PARENT_DISABLED",
                extent = "whole",
                controlledBy = "emailDisabled",
                reason = "Board email is disabled."
            )
        }
        if (key == "dslUserId" && ctx.settings["emailAuthEnabled"] != "Yes") {
            return SettingDormancyDto(
                code = "PARENT_DISABLED",
                extent = "whole",
                controlledBy = "emailAuthEnabled",
                reason = "SMTP authentication is disabled."
            )
        }
        return null
    }

    return null
}

/**
 * Pure single source of truth returning dormancy metadata for a board setting key, or `null` when active.
 * Secret keys always return `null`. `storedValue` is populated ONLY for `relay1Time` and `relay2Time`.
 */
fun settingDormancy(key: String, ctx: SettingDormancyContext): SettingDormancyDto? {
    if (key in SECRET_KEYS) return null
    return if (ctx.systemFamily == GateSystemFamilies.SERIES1812) {
        evaluateSeries1812(key, ctx)
    } else {
        evaluateSeries30Or4e(key, ctx)
    }
}

private data class NoteGroupMeta(val groupKey: String, val label: String)

private fun noteGroupFor(key: String, dormant: SettingDormancyDto, ctx: SettingDormancyContext): NoteGroupMeta {
    if (ctx.systemFamily == GateSystemFamilies.SERIES1812) {
        TZ_1812_CHILD_RE.matchEntire(key)?.let { match ->
            val slot = match.groupValues[1]
            return NoteGroupMeta("timeZone$slot", "Time Zone $slot")
        }
        HOLD_OPEN_1812_CHILD_RE.matchEntire(key)?.let { match ->
            val slot = match.groupValues[1]
            return NoteGroupMeta("holdOpen$slot", "Hold Open $slot")
        }
        if (key in CALL_FORWARD_ALL_KEYS) {
            return if (ctx.settings["callForwardMode"] == "1") {
                NoteGroupMeta("callForwardSchedule", "Call Forward Schedule")
            } else {
                NoteGroupMeta("callForward", "Call Forward")
            }
        }
        if (key in DND_CHILD_KEYS) return NoteGroupMeta("dnd", "Do Not Disturb")
        if (dormant.controlledBy == "emailAuthEnabled") {
            return NoteGroupMeta("emailAuth", "SMTP Authentication")
        }
        return NoteGroupMeta("boardEmail", "Board Email")
    }

    if (key == "relay1Time") return NoteGroupMeta("relay1Time", "Relay 1 Strike Time")
    if (key == "relay2Time") return NoteGroupMeta("relay2Time", "Relay 2 Strike Time")
    if (key == "outsideLineDigit") return NoteGroupMeta("outsideLineDigit", "Outside Line Digit")
    if (key == "relayPostalSwitch") return NoteGroupMeta("relayPostalSwitch", "Postal Switch Relays")
    if (key == "relayRotaryDial9") return NoteGroupMeta("relayRotaryDial9", "Rotary Dial 9 Relays")
    if (dormant.controlledBy == "supportsRelay0" &&
        (key in RELAY0_ONLY_KEYS || key == "holdOpenRelay0" || key == "relay0Elevators")
    ) {
        return NoteGroupMeta("relay0", "Relay 0")
    }
    if (FACILITY_CODE_RE.matches(key)) return NoteGroupMeta("facilityCodes", "Facility Codes")
    if (HOLIDAY_S30_RE.matches(key)) {
        return if (dormant.code == "RAW_UNRECOGNIZED") {
            NoteGroupMeta("holidaysRaw", "Holidays")
        } else {
            NoteGroupMeta("holidays", "Holidays")
        }
    }
    if (key in APB_KEYS) {
        if (key == "apbMode" && dormant.code == "RAW_UNRECOGNIZED") {
            return NoteGroupMeta("apbMode", "Anti-Pass Back Mode")
        }
        if (dormant.controlledBy == "apbCounterEvery") {
            return NoteGroupMeta("apbCounterReset", "APB Facility Counter")
        }
        if (dormant.controlledBy == "apbScheduleEnabled") {
            return NoteGroupMeta("apbSchedule", "APB Scheduled Re-Sync")
        }
        if ((key == "apbRelaysIn" || key == "apbRelaysOut") && dormant.dormantRelays.isNotEmpty()) {
            return NoteGroupMeta("apbRelays", "Anti-Pass Back Relays")
        }
        return NoteGroupMeta("apb", "Anti-Pass Back")
    }
    if (key == "holidaysForSecurity" || SECURITY_ROW_RE.matches(key)) {
        if (dormant.code == "CAPABILITY_UNSUPPORTED" && dormant.controlledBy == "supportsSecurityLevels") {
            return NoteGroupMeta("security", "Security Levels")
        }
        if (dormant.code == "SLOT_INAPPLICABLE") {
            return NoteGroupMeta("securitySchedules", "Security Schedules")
        }
        return NoteGroupMeta("securityRelays", "Security Relays")
    }
    HOLD_OPEN_RELAY_RE.matchEntire(key)?.let { match ->
        return if (match.groupValues[1].toInt() <= 10) {
            NoteGroupMeta("holdOpenTracker2", "Hold Open (Tracker 2)")
        } else {
            NoteGroupMeta("holdOpenTracker1", "Hold Open (Tracker 1)")
        }
    }
    if (HOLD_OPEN_ROW_RE.matches(key)) return NoteGroupMeta("holdOpenSchedules", "Hold Open Schedules")
    val relayElevMatch = RELAY_ELEVATORS_RE.matchEntire(key)
    if (ELEVATOR_REF_RE.matches(key) || relayElevMatch != null) {
        if (dormant.code == "CAPABILITY_UNSUPPORTED") return NoteGroupMeta("elevators", "Elevators")
        val relay = relayElevMatch?.groupValues?.get(1)?.toInt() ?: 0
        return if (relay <= 10) {
            NoteGroupMeta("elevatorTracker2", "Relay Elevators (Tracker 2)")
        } else {
            NoteGroupMeta("elevatorTracker1", "Relay Elevators (Tracker 1)")
        }
    }

    return NoteGroupMeta(key, key)
}

private class NoteBucket(
    val groupKey: String,
    val label: String,
    val code: String,
    val sampleReason: String,
    val storedValue: String? = null
) {
    val keys = mutableListOf<String>()
    val relays = sortedSetOf<Int>()
    val rows = linkedSetOf<String>()
}

private fun buildBucketMessage(bucket: NoteBucket): String {
    if ((bucket.groupKey == "relay1Time" || bucket.groupKey == "relay2Time") && bucket.storedValue != null) {
        val relay = if (bucket.groupKey == "relay1Time") 1 else 2
        return "Relay $relay strike time (${bucket.storedValue}s) is stored, " +
            "not in use while Tracker $relay locks it to 0s."
    }
    val count = bucket.keys.size
    if (bucket.groupKey == "securitySchedules" || bucket.groupKey == "holdOpenSchedules") {
        if (bucket.rows.size > 1) {
            val kind = if (bucket.groupKey == "securitySchedules") "Security" else "Hold Open"
            return "$count $kind schedule settings are in ${bucket.rows.size} incomplete rows (stored, not in use)."
        }
        return bucket.sampleReason
    }
    if (count == 1) return bucket.sampleReason
    if (bucket.relays.isNotEmpty()) {
        val relayText = formatRelayList(bucket.relays.toList()).lowercase(Locale.ROOT)
        return "$count settings reference inactive $relayText (stored, not in use)."
    }
    return "$count ${bucket.label.lowercase(Locale.ROOT)} settings are stored, not in use: ${bucket.sampleReason}"
}

/**
 * Aggregates concise, deduplicated [DormantNoteDto] items for dormant non-empty stored settings in [ctx].
 * Never includes secret values or entry-code range values.
 */
fun collectSettingDormancyNotes(ctx: SettingDormancyContext, keys: Collection<String>? = null): List<DormantNoteDto> {
    val candidateKeys = keys?.distinct() ?: ctx.settings.keys
    val buckets = linkedMapOf<String, NoteBucket>()

    for (key in candidateKeys) {
        val dormant = settingDormancy(key, ctx) ?: continue
        if (dormant.code == "TRACKER_LOCKED" && dormant.storedValue == null) continue

        val meta = noteGroupFor(key, dormant, ctx)
        val bucketId = "${meta.groupKey}:${dormant.code}"
        val bucket = buckets.getOrPut(bucketId) {
            NoteBucket(
                groupKey = meta.groupKey,
                label = meta.label,
                code = dormant.code,
                sampleReason = dormant.reason,
                storedValue = dormant.storedValue
            )
        }
        bucket.keys.add(key)
        bucket.rows.add(dormant.controlledBy)
        bucket.relays.addAll(dormant.dormantRelays)
    }

    return buckets.values.map { bucket ->
        DormantNoteDto(
            scope = "setting",
            code = bucket.code,
            key = bucket.groupKey,
            label = bucket.label,
            message = buildBucketMessage(bucket),
            keys = bucket.keys.toList()
        )
    }
}
