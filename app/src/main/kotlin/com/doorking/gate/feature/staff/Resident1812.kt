package com.doorking.gate.feature.staff

import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.RelayStateCodes
import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.feature.admin.deviceNumberMax1812
import java.security.SecureRandom

const val RESIDENT_DIR_SLOTS_1812 = 50
const val RESIDENT_SLOT_COUNT_1812 = 100
const val PHONE_MIN_DIR_CODE_1812 = 24
const val PHONE_MIN_SLOT_1812 = PHONE_MIN_DIR_CODE_1812 - 1
const val PHONE_MAX_LENGTH_1812 = 20
const val NAME_MAX_LENGTH_1812 = 15
const val DEFAULT_ENTRY_CODE_DIGITS_1812 = 5

const val WRITES_DISABLED_1812_NOTICE =
    "Sending changes to this gate is currently disabled on this server."

val DEV_TYPES_1812: List<String> = listOf("card", "transmitter", "access_code", "other")

val DEV_TYPE_LABELS_1812: Map<String, String> = mapOf(
    "card" to "Card",
    "transmitter" to "Transmitter",
    "access_code" to "Access code",
    "other" to "Other",
)

val RELAY_MODES_1812: List<String> = listOf("momentary", "hold")

val TIME_ZONES_1812: List<Int> = listOf(0, 1, 2, 3, 4, 5, 6)

private val PHONE_PATTERN_1812 = Regex("^[0-9*#,\\-()]*$")
private val DIGITS_ONLY_REGEX = Regex("^\\d+$")
private val DEV_SLOT_REGEX = Regex("^dev-(\\d{1,3})$")
private val DIR_SLOT_REGEX = Regex("^(\\d{1,2})$")
private val WEAK_ENTRY_CODES_1812: Set<String> = setOf(
    "00001",
    "10000",
    "20000",
    "12340",
    "54321",
    "13579",
    "24680",
    "02468",
    "97531",
    "12121",
    "01010",
)
private val RNG_1812 = SecureRandom()

// Formats a canonical 1812 slot key ("01".."50" for 0..49, "dev-51".."dev-100" for 50..99).
fun slotKey1812(slot: Int): String {
    require(slot in 0 until RESIDENT_SLOT_COUNT_1812) {
        "1812 slot index must be 0..${RESIDENT_SLOT_COUNT_1812 - 1} (got $slot)."
    }
    if (slot < RESIDENT_DIR_SLOTS_1812) return (slot + 1).toString().padStart(2, '0')
    return "dev-${slot + 1}"
}

// Parses a 1812 slot key ("01".."50", "1".."50", "dev-51".."dev-100") to 0..99, or null if invalid.
fun parseSlotKey1812(raw: String): Int? {
    val text = raw.trim().lowercase()
    val devMatch = DEV_SLOT_REGEX.matchEntire(text)
    if (devMatch != null) {
        val number = devMatch.groupValues[1].toIntOrNull() ?: return null
        if (number in (RESIDENT_DIR_SLOTS_1812 + 1)..RESIDENT_SLOT_COUNT_1812) return number - 1
        return null
    }
    val dirMatch = DIR_SLOT_REGEX.matchEntire(text) ?: return null
    val number = dirMatch.groupValues[1].toIntOrNull() ?: return null
    if (number in 1..RESIDENT_DIR_SLOTS_1812) return number - 1
    return null
}

// True when a slot key refers to a device-only slot (dev-51..dev-100).
fun isDeviceOnlySlot1812(slotOrKey: String): Boolean {
    val slot = parseSlotKey1812(slotOrKey) ?: return false
    return slot >= RESIDENT_DIR_SLOTS_1812
}

// True when a slot key supports a phone number (DirCode 24..50).
fun phoneAllowedForSlot1812(slotOrKey: String): Boolean {
    val slot = parseSlotKey1812(slotOrKey) ?: return false
    return slot in PHONE_MIN_SLOT_1812 until RESIDENT_DIR_SLOTS_1812
}

// Validates a 1812 resident/device name.
fun validateName1812(name: String, deviceOnly: Boolean): String? {
    if (name.length > NAME_MAX_LENGTH_1812) {
        return "Name must be at most $NAME_MAX_LENGTH_1812 characters."
    }
    if (!deviceOnly && name.isBlank()) return "A name is required."
    return null
}

// Validates a 1812 phone number against the DirCode 24..50 rule, length, and allowed characters.
fun validatePhone1812(phone: String, slotOrKey: String): String? {
    val trimmed = phone.trim()
    if (trimmed.isEmpty()) return null
    val slot = parseSlotKey1812(slotOrKey)
        ?: return "Invalid 1812 directory code \"$slotOrKey\". Use 01..50 or dev-51..dev-100."
    if (slot >= RESIDENT_DIR_SLOTS_1812) {
        return "Device-only slot ${slotKey1812(slot)} cannot store a phone number."
    }
    if (slot < PHONE_MIN_SLOT_1812) {
        return "Phone numbers are only supported on directory codes $PHONE_MIN_DIR_CODE_1812..$RESIDENT_DIR_SLOTS_1812 (slot ${slotKey1812(slot)} cannot have a phone number)."
    }
    if (trimmed.length > PHONE_MAX_LENGTH_1812) {
        return "Phone number must be at most $PHONE_MAX_LENGTH_1812 characters."
    }
    if (!PHONE_PATTERN_1812.matches(trimmed)) {
        return "Phone number may only contain digits and * # , - ( )."
    }
    return null
}

// Validates a 1812 device number string against its devType range.
fun validateDeviceNumber1812(devType: String, raw: String): String? {
    val trimmed = raw.trim()
    if (devType.isBlank() || trimmed.isEmpty()) return null
    if (!DIGITS_ONLY_REGEX.matches(trimmed)) {
        return "Device number \"$trimmed\" must be digits only."
    }
    val value = trimmed.toLongOrNull() ?: return "Device number \"$trimmed\" is out of range."
    val max = deviceNumberMax1812(devType)
    if (value < 0L || value > max) {
        return "Device number for $devType must be 0..$max (got $trimmed)."
    }
    return null
}

// Formats a valid 1812 device number (access_code/other zero-padded to entryCodeDigits).
fun formatDeviceNumber1812(
    devType: String,
    raw: String,
    entryCodeDigits: Int = DEFAULT_ENTRY_CODE_DIGITS_1812,
): String {
    val trimmed = raw.trim()
    if (devType.isBlank() || trimmed.isEmpty() || !DIGITS_ONLY_REGEX.matches(trimmed)) return trimmed
    if (devType == "access_code" || devType == "other") return trimmed.padStart(entryCodeDigits, '0')
    return trimmed.toLongOrNull()?.toString() ?: trimmed
}

// Validates 1812 T0..T6 mutual exclusion (T0 excludes T1..T6; T1/T2 excludes T3..T6).
fun validateTimeZones1812(timeZones: List<Int>): String? {
    val seen = HashSet<Int>()
    for (tz in timeZones) {
        if (tz !in 0..6) return "Time zone index must be 0..6 (got $tz)."
        if (!seen.add(tz)) return "Duplicate time zone index T$tz."
    }
    if (0 in seen && seen.size > 1) return "T0 cannot be combined with T1..T6."
    val hasT12 = 1 in seen || 2 in seen
    val hasT36 = seen.any { it in 3..6 }
    if (hasT12 && hasT36) return "T1/T2 cannot be combined with T3..T6."
    return null
}

// Toggles a T0..T6 chip while automatically clearing mutually exclusive time zones.
fun toggleTimeZone1812(current: List<Int>, tz: Int): List<Int> {
    if (tz in current) return current.filterNot { it == tz }.sorted()
    if (tz == 0) return listOf(0)
    if (tz == 1 || tz == 2) return (current.filter { it == 1 || it == 2 } + tz).distinct().sorted()
    return (current.filter { it in 3..6 } + tz).distinct().sorted()
}

// True when a populated resident slot's raw DirCode byte does not match slotIndex + 1.
fun hasDirCodeAnomaly1812(row: ResidentRowDto): Boolean {
    if (row.deviceOnly == true) return false
    val slot = row.slotIndex ?: return false
    val byte = row.dirCodeByte ?: return false
    return byte != slot + 1
}

// True when an 1812 row has no name, phone, entry code, cards, or device credential.
fun isEmptySlot1812Row(row: ResidentRowDto): Boolean =
    row.name.isBlank() &&
        row.phone.isBlank() &&
        row.entryCode.isBlank() &&
        row.devType.isNullOrBlank() &&
        row.deviceNumber.isNullOrBlank() &&
        row.cards.isEmpty()

// True when an access code of the given length is weak/predictable.
fun isWeakEntryCode1812(code: String, digits: Int = DEFAULT_ENTRY_CODE_DIGITS_1812): Boolean {
    if (code.length != digits || !code.all(Char::isDigit)) return true
    if (digits == 5 && code in WEAK_ENTRY_CODES_1812) return true
    if (code.toSet().size == 1) return true
    if (code == code.reversed()) return true
    if (digits >= 4) {
        for (i in 0..(code.length - 4)) {
            if (code[i] == code[i + 1] && code[i + 1] == code[i + 2] && code[i + 2] == code[i + 3]) {
                return true
            }
        }
    }
    val nums = code.map { it.digitToInt() }
    val ascending = (1 until nums.size).all { i -> nums[i] == nums[i - 1] + 1 }
    val descending = (1 until nums.size).all { i -> nums[i] == nums[i - 1] - 1 }
    return ascending || descending
}

// Generates a non-weak, non-colliding entry code of the requested digit length.
fun generateEntryCode1812(
    usedCodes: Collection<String>,
    digits: Int = DEFAULT_ENTRY_CODE_DIGITS_1812,
): String {
    var space = 1
    repeat(digits) { space *= 10 }
    val taken = usedCodes
        .map { raw -> raw.filter(Char::isDigit) }
        .filter { it.isNotEmpty() }
        .map { it.padStart(digits, '0') }
        .toSet()
    repeat(500) {
        val candidate = RNG_1812.nextInt(space).toString().padStart(digits, '0')
        if (candidate !in taken && !isWeakEntryCode1812(candidate, digits)) return candidate
    }
    for (n in 0 until space) {
        val candidate = n.toString().padStart(digits, '0')
        if (candidate !in taken && !isWeakEntryCode1812(candidate, digits)) return candidate
    }
    for (n in 0 until space) {
        val candidate = n.toString().padStart(digits, '0')
        if (candidate !in taken) return candidate
    }
    throw IllegalStateException("No unused $digits-digit entry codes remain.")
}

// Display label for a relay state code ("0", "1", "2" -> Unknown (comm error)).
fun relayStateLabel(code: String?): String = when (code) {
    RelayStateCodes.HELD_OPEN -> "Held Open"
    RelayStateCodes.RELEASED -> "Closed"
    RelayStateCodes.UNKNOWN -> RelayStateCodes.UNKNOWN_LABEL
    else -> "Unknown"
}
