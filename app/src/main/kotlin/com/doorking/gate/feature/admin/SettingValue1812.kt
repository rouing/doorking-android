package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.GateSettingOptionDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.SERIES1812_RELAY_COUNT

const val SETTING_MASK_CHAR = '•'
private val ALL_BULLETS_REGEX = Regex("^•+$")
private val INT_REGEX = Regex("^-?\\d+$")
private val DIGITS_ONLY_REGEX = Regex("^\\d+$")
private val TIME_RANGE_REGEX = Regex("^(\\d{2}):(\\d{2})-(\\d{2}):(\\d{2})$")
private val TIME_REGEX = Regex("^(\\d{1,2}):(\\d{2})$")
private val DATE_REGEX = Regex("^(\\d{2})-(\\d{2})$")
private val MONTH_DAY_REGEX = Regex("^(\\d{1,2})/(\\d{1,2})$")
private val BIT_MASK_REGEX = Regex("^[01]+$")

val DAY_MASK_LETTERS_1812 = listOf('S', 'M', 'T', 'W', 'T', 'F', 'S')
val DAY_MASK_NAMES_1812 = listOf(
    "Sunday",
    "Monday",
    "Tuesday",
    "Wednesday",
    "Thursday",
    "Friday",
    "Saturday"
)

val SERIES1812_SETTING_GROUPS = listOf(
    "General",
    "Relays",
    "Time Zones",
    "Hold Open",
    "Call Forward",
    "Do Not Disturb",
    "Holidays",
    "Facility Codes",
    "Flash Codes",
    "Board Email",
    "Email Notifications",
    "Troubleshooting"
)

val DEV_TYPE_OPTIONS_1812 = listOf(
    GateSettingOptionDto(value = "card", label = "Card"),
    GateSettingOptionDto(value = "transmitter", label = "Transmitter"),
    GateSettingOptionDto(value = "access_code", label = "Access Code"),
    GateSettingOptionDto(value = "other", label = "Other")
)

val DEV_TYPE_OPTIONS_WITH_NONE_1812 = listOf(
    GateSettingOptionDto(value = "", label = "None")
) + DEV_TYPE_OPTIONS_1812

// Apply a selected device type option; selecting "None" ("") clears the whole setting value.
fun applyDeviceTypeSelection1812(nextType: String, currentDeviceNumber: String): String =
    if (nextType.isBlank()) "" else formatDevice1812(nextType, currentDeviceNumber)

private val DEV_TYPES_1812 = DEV_TYPE_OPTIONS_1812.map { it.value }.toSet()
private val DAYS_IN_MONTH = listOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)

const val SERIES1812_TCP_EMAIL_PAUSE_NOTE =
    "Direct TCP connections briefly pause board email notifications while connected. Status is refreshed manually only (no background polling)."
const val SERIES1812_SCHEDULE_TCP_NOTE =
    "Scheduled pulls on this 1812 Network (TCP) connection open one short connection ending with a disconnect (0x0C), which briefly pauses board transaction emails during the pull."
const val SERIES1812_WRITES_DISABLED_SCHEDULES_NOTE =
    "Sending to this 1812 gate is currently disabled, so scheduled \"Send to gate\" actions are unavailable."
const val SERIES1812_WRITES_DISABLED_SETTINGS_NOTE =
    "Sending changes to this 1812 board is currently disabled on the server. You can still edit and save the working copy."

data class TimeRange1812(val start: String, val end: String)

data class DeviceValue1812(val devType: String, val deviceNumber: String)

// True when a string contains only bullet mask characters (U+2022).
fun isMaskedSecret(value: String): Boolean = value.isNotEmpty() && ALL_BULLETS_REGEX.matches(value)

// True when an edit should be kept in the unsaved map; blocks blank and masked secret values.
fun shouldSubmitSecretEdit(setting: GateSettingRowDto, nextValue: String): Boolean {
    if (setting.secret && (nextValue.isBlank() || isMaskedSecret(nextValue))) return false
    return nextValue != setting.value
}

// Return edits with any blank or all-bullet secret values stripped out.
fun stripMaskedSecretEdits(fields: List<GateSettingRowDto>, edits: Map<String, String>): Map<String, String> {
    val secretKeys = fields.filter { it.secret }.map { it.key }.toSet()
    return edits.filterNot { (key, value) -> key in secretKeys && (value.isBlank() || isMaskedSecret(value)) }
}

// Parse a board boolean string ("Yes"/"No") into a boolean.
fun parseBool1812(value: String): Boolean = value.trim().equals("yes", ignoreCase = true)

// Format a boolean into the locked wire encoding ("Yes"/"No").
fun formatBool1812(checked: Boolean): String = if (checked) "Yes" else "No"

private val SINGLE_TIME_REGEX = Regex("""^(\d{2}):(\d{2})$""")

// Parse "HH:MM-HH:MM" (or partial "HH:MM-" / "-HH:MM") into start and end time strings.
fun parseTimeRange1812(value: String): TimeRange1812 {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return TimeRange1812("", "")
    val parts = trimmed.split('-', limit = 2)
    if (parts.size != 2) return TimeRange1812("", "")
    val startPart = parts[0].trim().takeIf { SINGLE_TIME_REGEX.matches(it) }.orEmpty()
    val endPart = parts[1].trim().takeIf { SINGLE_TIME_REGEX.matches(it) }.orEmpty()
    return TimeRange1812(start = startPart, end = endPart)
}

// Format start and end time strings into "HH:MM-HH:MM" (or "" when both blank).
fun formatTimeRange1812(start: String, end: String): String {
    val s = start.trim()
    val e = end.trim()
    if (s.isEmpty() && e.isEmpty()) return ""
    return "$s-$e"
}

// Validate a "HH:MM-HH:MM" 24-hour time range string.
fun validateTimeRange1812(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val match = TIME_RANGE_REGEX.matchEntire(trimmed)
        ?: return "Enter both start and end times (HH:MM-HH:MM)."
    val sh = match.groupValues[1].toInt()
    val sm = match.groupValues[2].toInt()
    val eh = match.groupValues[3].toInt()
    val em = match.groupValues[4].toInt()
    if (sh > 23 || sm > 59 || eh > 23 || em > 59) return "Times must be between 00:00 and 23:59."
    return null
}

// Parse a 7-char "SMTWTFS" mask (with "-" for clear) into 7 booleans.
fun parseDayMask1812(value: String): List<Boolean> =
    DAY_MASK_LETTERS_1812.mapIndexed { i, letter -> value.getOrNull(i) == letter }

// Format 7 booleans into the locked 7-char "SMTWTFS" mask (using "-" for clear).
fun formatDayMask1812(days: List<Boolean>): String = DAY_MASK_LETTERS_1812.mapIndexed { i, letter ->
    if (days.getOrElse(i) { false }) letter else '-'
}.joinToString("")

// Toggle a single day (0=Sunday..6=Saturday) in a "SMTWTFS" mask.
fun toggleDayMask1812(value: String, dayIndex: Int): String {
    val days = parseDayMask1812(value).toMutableList()
    if (dayIndex !in days.indices) return formatDayMask1812(days)
    days[dayIndex] = !days[dayIndex]
    return formatDayMask1812(days)
}

// Set a single day (0=Sunday..6=Saturday) explicitly on or off in a "SMTWTFS" mask.
fun setDayMask1812(value: String, dayIndex: Int, on: Boolean): String {
    val days = parseDayMask1812(value).toMutableList()
    if (dayIndex !in days.indices) return formatDayMask1812(days)
    days[dayIndex] = on
    return formatDayMask1812(days)
}

// Validate a "SMTWTFS" 7-char day mask string.
fun validateDayMask1812(value: String): String? {
    if (value.isEmpty()) return null
    if (value.length != 7) return "Day mask must have 7 characters (SMTWTFS)."
    for (i in 0 until 7) {
        val ch = value[i]
        val expected = DAY_MASK_LETTERS_1812[i]
        if (ch != '-' && ch != expected) {
            return "Invalid day flag at position ${i + 1}; expected \"$expected\" or \"-\"."
        }
    }
    return null
}

// Parse comma-separated relay indices (e.g. "0,2,5") into sorted unique integers.
fun parseRelayMask1812(value: String, maxRelays: Int = SERIES1812_RELAY_COUNT): List<Int> {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return emptyList()
    val seen = linkedSetOf<Int>()
    for (part in trimmed.split(',')) {
        val token = part.trim()
        if (!INT_REGEX.matches(token)) continue
        val index = token.toIntOrNull() ?: continue
        if (index in 0 until maxRelays) seen.add(index)
    }
    return seen.sorted()
}

// Format relay indices into an ascending comma-separated string ("" for none).
fun formatRelayMask1812(relays: List<Int>, maxRelays: Int = SERIES1812_RELAY_COUNT): String =
    relays.filter { it in 0 until maxRelays }.distinct().sorted().joinToString(",")

// Toggle a relay index in a relayMask string.
fun toggleRelayMask1812(value: String, relay: Int, maxRelays: Int = SERIES1812_RELAY_COUNT): String {
    val list = parseRelayMask1812(value, maxRelays)
    val next = if (relay in list) list.filterNot { it == relay } else list + relay
    return formatRelayMask1812(next, maxRelays)
}

// Set a relay index explicitly on or off in a relayMask string.
fun setRelayMask1812(value: String, relay: Int, maxRelays: Int = SERIES1812_RELAY_COUNT, on: Boolean): String {
    val set = parseRelayMask1812(value, maxRelays).toMutableSet()
    if (on) set.add(relay) else set.remove(relay)
    return formatRelayMask1812(set.sorted(), maxRelays)
}

// Validate a relayMask string against maxRelays.
fun validateRelayMask1812(value: String, maxRelays: Int = SERIES1812_RELAY_COUNT): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    for (part in trimmed.split(',')) {
        val token = part.trim()
        if (!INT_REGEX.matches(token)) return "Relays must be numbers from 0 to ${maxRelays - 1}."
        val index = token.toIntOrNull() ?: return "Relays must be numbers from 0 to ${maxRelays - 1}."
        if (index !in 0 until maxRelays) return "Relay $index is out of range (0–${maxRelays - 1})."
    }
    return null
}

// Validate a recurring holiday/flash date string ("MM-DD" or blank).
fun validateDate1812(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val match = DATE_REGEX.matchEntire(trimmed)
        ?: return "Use MM-DD format (for example, 07-04)."
    val month = match.groupValues[1].toInt()
    val day = match.groupValues[2].toInt()
    if (month !in 1..12) return "Month must be between 01 and 12."
    val maxDay = DAYS_IN_MONTH[month - 1]
    if (day !in 1..maxDay) return "Day must be between 01 and $maxDay for month ${match.groupValues[1]}."
    return null
}

// Validate a 24-hour "HH:MM" time string (or blank).
fun validateTime1812(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val match = TIME_REGEX.matchEntire(trimmed) ?: return "Use HH:MM format (00:00–23:59)."
    val hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].toInt()
    if (hour !in 0..23 || minute !in 0..59) return "Time must be between 00:00 and 23:59."
    return null
}

// Validate a "M/D" month/day string (or blank).
fun validateMonthDay1812(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val match = MONTH_DAY_REGEX.matchEntire(trimmed) ?: return "Use M/D format (for example, 7/4)."
    val month = match.groupValues[1].toInt()
    val day = match.groupValues[2].toInt()
    if (month !in 1..12 || day !in 1..31) return "Month must be 1–12 and day must be 1–31."
    return null
}

// Validate a binary bitMask string of '0'/'1' characters (or blank).
fun validateBitMask1812(value: String): String? {
    if (value.isEmpty()) return null
    if (!BIT_MASK_REGEX.matches(value)) return "Use only 0 and 1 characters."
    return null
}

// Validate a comma-separated list of floor numbers in 1..64 (or blank).
fun validateFloorMask1812(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    for (part in trimmed.split(',')) {
        val token = part.trim()
        if (token.isEmpty()) continue
        if (!INT_REGEX.matches(token)) return "Floors must be numbers from 1 to 64."
        val floor = token.toIntOrNull() ?: return "Floors must be numbers from 1 to 64."
        if (floor !in 1..64) return "Floor $floor is out of range (1–64)."
    }
    return null
}

// Maximum numeric value for a given 1812 device type.
fun deviceNumberMax1812(devType: String): Long = when (devType) {
    "card", "transmitter" -> 65535L
    else -> 16777214L
}

// Parse "<devType>:<deviceNumber>" (or "") into structured fields.
fun parseDevice1812(value: String): DeviceValue1812 {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return DeviceValue1812("", "")
    val colon = trimmed.indexOf(':')
    if (colon <= 0) return DeviceValue1812("", trimmed)
    val rawType = trimmed.substring(0, colon).trim()
    val number = trimmed.substring(colon + 1).trim()
    if (rawType !in DEV_TYPES_1812) return DeviceValue1812("", number)
    return DeviceValue1812(rawType, number)
}

// Format a device type and number into "<devType>:<deviceNumber>" (or "").
fun formatDevice1812(devType: String, deviceNumber: String): String {
    val type = devType.trim()
    val num = deviceNumber.trim()
    if (type.isEmpty() && num.isEmpty()) return ""
    return "$type:$num"
}

// Validate a "<devType>:<deviceNumber>" string (or "").
fun validateDevice1812(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val colon = trimmed.indexOf(':')
    if (colon <= 0) return "Choose a device type and enter a device number."
    val rawType = trimmed.substring(0, colon).trim()
    val number = trimmed.substring(colon + 1).trim()
    if (rawType !in DEV_TYPES_1812) return "Unknown device type \"$rawType\"."
    if (!DIGITS_ONLY_REGEX.matches(number)) return "Device number must be a whole number."
    val num = number.toLongOrNull() ?: return "Device number must be a whole number."
    val max = deviceNumberMax1812(rawType)
    if (num !in 0L..max) {
        return "Device number must be between 0 and $max for ${rawType.replace('_', ' ')}."
    }
    return null
}

// Validate any schema-driven GateSettingRowDto value according to its kind and bounds.
fun validateSettingValue1812(
    setting: GateSettingRowDto,
    value: String,
    maxRelays: Int = SERIES1812_RELAY_COUNT
): String? {
    if (!setting.editable) return null
    if (setting.secret && isMaskedSecret(value)) return null
    // Unedited raw board bytes stay valid so unrelated saves are not blocked.
    if (value == setting.value && value.startsWith("? (")) return null
    val kind = setting.kind ?: return null
    return when (kind) {
        "text" -> {
            val limit = setting.maxLength
            if (limit != null && value.length > limit) "Must be at most $limit characters." else null
        }

        "number" -> {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return null
            if (!INT_REGEX.matches(trimmed)) return "Enter a whole number."
            if (value == setting.value) return null
            val num = trimmed.toIntOrNull() ?: return "Enter a whole number."
            val min = setting.min
            val max = setting.max
            when {
                min != null && num < min -> "Must be at least $min."
                max != null && num > max -> "Must be at most $max."
                else -> null
            }
        }

        "bool" -> {
            val lower = value.trim().lowercase()
            if (lower == "yes" || lower == "no") null else "Must be Yes or No."
        }

        "enum" -> {
            val options = setting.options
            if (options.isNullOrEmpty() || options.any { it.value == value }) {
                null
            } else {
                "Choose one of the listed options."
            }
        }

        "timeRange" -> validateTimeRange1812(value)

        "time" -> validateTime1812(value)

        "dayMask" -> validateDayMask1812(value)

        "relayMask" -> validateRelayMask1812(value, maxRelays)

        "date" -> validateDate1812(value)

        "monthDay" -> validateMonthDay1812(value)

        "bitMask" -> validateBitMask1812(value)

        "floorMask" -> validateFloorMask1812(value)

        "device" -> validateDevice1812(value)

        else -> null
    }
}

// Short plain-English board identity summary (e.g. "Board 1971 · FW 15A"), or null when unavailable.
fun formatBoardSummary(boardInfo: BoardInfoDto?): String? {
    if (boardInfo == null) return null
    return "Board ${boardInfo.boardId} · FW ${boardInfo.fwRev}${boardInfo.compatSuffix}"
}
