package com.doorking.gate.core.network

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ResponseBody
import retrofit2.HttpException
import retrofit2.Response

/** Detected USB LoRa DTU transceiver attached to the Serial Bridge's USB-A port. */
enum class UsbRadioKind(val wireValue: String) {
    /** Silicon Labs CP210x (`10c4:ea60`) — DSD TECH SH-L1A E220 USB. */
    SH_L1A("sh-l1a"),

    /** WCH CH343 (`1a86:55d3`) — Waveshare USB-TO-LoRa-LF / HF. */
    WAVESHARE("waveshare")
}

private val PLAIN_DEC_RE = Regex("^\\d+$")

// Identifies a known transceiver only when the USB serial link is ready.
fun detectUsbRadioKind(serial: BridgeAdminSerial?): UsbRadioKind? {
    if (serial == null || !serial.ready) return null
    return when {
        serial.usbVid == "10c4" && serial.usbPid == "ea60" -> UsbRadioKind.SH_L1A
        serial.usbVid == "1a86" && serial.usbPid == "55d3" -> UsbRadioKind.WAVESHARE
        else -> null
    }
}

// --- Network & Server Config Validation & Diff (`PC-7`, `AC-21`, `dks_admin_req.h`) ---

private val BRIDGE_HOSTNAME_RE = Regex("^[a-z0-9-]{1,32}$")
private val HOST_OR_IP_STR_RE = Regex("^[a-zA-Z0-9.-]{1,64}$")

/** Strict dotted-quad IPv4 check rejecting leading zeros such as `"01"`. */
fun isValidStrictIpv4(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return false
    val parts = trimmed.split('.')
    if (parts.size != 4) return false
    for (part in parts) {
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return false
        if (part.length > 1 && part[0] == '0') return false
        val num = part.toIntOrNull() ?: return false
        if (num !in 0..255) return false
    }
    return true
}

private fun isValidBridgeLabel(value: String): Boolean =
    BRIDGE_HOSTNAME_RE.matches(value) && !value.startsWith('-') && !value.endsWith('-')

private fun isValidHostString(value: String): Boolean = HOST_OR_IP_STR_RE.matches(value) &&
    !value.startsWith('.') &&
    !value.endsWith('.') &&
    !value.startsWith('-') &&
    !value.endsWith('-')

/**
 * Validates Network & Server configuration draft fields against firmware `dks_admin_req.h` / `admin_req.c` bounds.
 * Returns a map from field key to human-readable error message.
 */
fun validateBridgeConfigDraft(draft: BridgeAdminConfig): Map<String, String> {
    val errors = LinkedHashMap<String, String>()
    val hostname = draft.hostname.trim()
    if (!isValidBridgeLabel(hostname)) {
        errors["hostname"] = "Use 1 to 32 lowercase letters, digits, or hyphens (no leading/trailing hyphen)."
    }

    val draftServerHost = draft.serverHost?.trim().orEmpty()
    if (!isValidBridgeHost(draftServerHost)) {
        errors["serverHost"] = "Enter a valid server hostname (letters, digits, dots, or hyphens; optional :443)."
    }

    if (draft.netMode != "dhcp" && draft.netMode != "static") {
        errors["netMode"] = "Network mode must be dhcp or static."
    }

    if (draft.netMode == "static") {
        val ip = draft.ip.trim()
        val mask = draft.mask.trim()
        val gw = draft.gw.trim()
        val dns = draft.dns.trim()
        if (ip.isEmpty()) {
            errors["ip"] = "A static address needs an IP address."
        } else if (!isValidStrictIpv4(ip)) {
            errors["ip"] = "Enter an IPv4 address such as 192.0.2.10."
        }
        if (mask.isEmpty()) {
            errors["mask"] = "A static address needs a netmask."
        } else if (!isValidStrictIpv4(mask)) {
            errors["mask"] = "Enter a netmask such as 255.255.255.0."
        }
        if (gw.isNotEmpty() && !isValidStrictIpv4(gw)) {
            errors["gw"] = "Enter a valid IPv4 gateway address."
        }
        if (dns.isNotEmpty() && !isValidStrictIpv4(dns)) {
            errors["dns"] = "Enter a valid IPv4 DNS address."
        }
    }

    val mdnsHostname = draft.mdnsHostname?.trim()
    if (!mdnsHostname.isNullOrEmpty() && !isValidBridgeLabel(mdnsHostname)) {
        errors["mdnsHostname"] = "Use 1 to 32 lowercase letters, digits, or hyphens (no leading/trailing hyphen)."
    }

    val dnsPrimary = draft.dnsPrimary?.trim().orEmpty()
    val dnsBackup = draft.dnsBackup?.trim().orEmpty()
    if (dnsPrimary.isNotEmpty() && !isValidStrictIpv4(dnsPrimary)) {
        errors["dnsPrimary"] = "Enter an IPv4 address such as 1.1.1.1."
    }
    if (dnsBackup.isNotEmpty()) {
        if (!isValidStrictIpv4(dnsBackup)) {
            errors["dnsBackup"] = "Enter an IPv4 address such as 8.8.8.8."
        } else if (dnsPrimary.isEmpty()) {
            errors["dnsBackup"] = "Backup DNS requires a primary DNS address."
        }
    }

    draft.ethPhyMode?.let { mode ->
        if (mode !in 0..4) {
            errors["ethPhyMode"] = "Select a valid Ethernet PHY mode."
        }
    }

    draft.watchdogTimeoutS?.let { timeout ->
        if (timeout !in 120..3600) {
            errors["watchdogTimeoutS"] = "Watchdog timeout must be from 120 to 3600 seconds."
        }
    }

    val ntpServer = draft.ntpServer?.trim()
    if (!ntpServer.isNullOrEmpty() && !isValidHostString(ntpServer)) {
        errors["ntpServer"] = "Enter a valid NTP server hostname or IP (1 to 64 characters)."
    }

    draft.timezone?.let { rawTz ->
        val tz = rawTz.trim()
        if (tz.isEmpty() || tz.length > 63 || tz.any { it.code <= 0x20 || it.code >= 0x7F }) {
            errors["timezone"] = "Timezone must be 1 to 63 non-whitespace printable ASCII characters."
        }
    }

    val syslogHost = draft.syslogHost?.trim().orEmpty()
    if (draft.syslogEnabled == true && syslogHost.isEmpty()) {
        errors["syslogHost"] = "Syslog host is required when Syslog is enabled."
    } else if (syslogHost.isNotEmpty() && !isValidHostString(syslogHost)) {
        errors["syslogHost"] = "Enter a valid Syslog host or IP (1 to 64 characters)."
    }

    draft.syslogPort?.let { port ->
        if (port !in 1..65535) {
            errors["syslogPort"] = "Syslog port must be from 1 to 65535."
        }
    }

    return errors
}

/**
 * Computes changed-only fields for `PUT /api/gates/:phone/bridges/:id/config`.
 * Always canonicalizes to `netMode`/`ip`/`mask`/`gw`/`dns`, never emits `wifi*` or `ipv4Mode`,
 * and always includes `ip` and `mask` when switching `netMode` to `"static"`.
 */
fun buildBridgeConfigDiff(current: BridgeAdminConfig, draft: BridgeAdminConfig): BridgeAdminConfigUpdate {
    val nextHost = draft.hostname.trim()
    val hostname = nextHost.takeIf { it != current.hostname }
    val netMode = draft.netMode.takeIf { it != current.netMode }

    var ip: String? = null
    var mask: String? = null
    var gw: String? = null
    var dns: String? = null
    if (draft.netMode == "static") {
        val switchingToStatic = netMode == "static"
        val nextIp = draft.ip.trim()
        val nextMask = draft.mask.trim()
        val nextGw = draft.gw.trim()
        val nextDns = draft.dns.trim()
        if (switchingToStatic || nextIp != current.ip) ip = nextIp
        if (switchingToStatic || nextMask != current.mask) mask = nextMask
        if (nextGw != current.gw.trim() || (switchingToStatic && nextGw.isNotEmpty())) gw = nextGw
        if (nextDns != current.dns.trim() || (switchingToStatic && nextDns.isNotEmpty())) dns = nextDns
    }

    val currentServerHost = current.serverHost?.trim()?.let(::normalizeBridgeHost).orEmpty()
    val rawNextServerHost = draft.serverHost?.trim()
    val nextServerHost = if (rawNextServerHost !=
        null
    ) {
        normalizeBridgeHost(rawNextServerHost) ?: rawNextServerHost
    } else {
        currentServerHost
    }
    val serverHost = nextServerHost.takeIf { it.isNotEmpty() && it != currentServerHost }

    val mdnsEnabled = draft.mdnsEnabled?.takeIf { it != current.mdnsEnabled }
    val mdnsHostname = draft.mdnsHostname?.trim()?.takeIf { it != (current.mdnsHostname ?: "").trim() }
    val dnsPrimary = draft.dnsPrimary?.trim()?.takeIf { it != (current.dnsPrimary ?: "").trim() }
    val dnsBackup = draft.dnsBackup?.trim()?.takeIf { it != (current.dnsBackup ?: "").trim() }
    val ethPhyMode = draft.ethPhyMode?.takeIf { it != current.ethPhyMode }
    val watchdogEnabled = draft.watchdogEnabled?.takeIf { it != current.watchdogEnabled }
    val watchdogTimeoutS = draft.watchdogTimeoutS?.takeIf { it != current.watchdogTimeoutS }
    val ntpEnabled = draft.ntpEnabled?.takeIf { it != current.ntpEnabled }
    val ntpServer = draft.ntpServer?.trim()?.takeIf { it != (current.ntpServer ?: "").trim() }
    val timezone = draft.timezone?.trim()?.takeIf { it != (current.timezone ?: "").trim() }
    val syslogEnabled = draft.syslogEnabled?.takeIf { it != current.syslogEnabled }
    val syslogHost = draft.syslogHost?.trim()?.takeIf { it != (current.syslogHost ?: "").trim() }
    val syslogPort = draft.syslogPort?.takeIf { it != current.syslogPort }

    return BridgeAdminConfigUpdate(
        hostname = hostname,
        netMode = netMode,
        ip = ip,
        mask = mask,
        gw = gw,
        dns = dns,
        serverHost = serverHost,
        mdnsEnabled = mdnsEnabled,
        mdnsHostname = mdnsHostname,
        dnsPrimary = dnsPrimary,
        dnsBackup = dnsBackup,
        ethPhyMode = ethPhyMode,
        watchdogEnabled = watchdogEnabled,
        watchdogTimeoutS = watchdogTimeoutS,
        ntpEnabled = ntpEnabled,
        ntpServer = ntpServer,
        timezone = timezone,
        syslogEnabled = syslogEnabled,
        syslogHost = syslogHost,
        syslogPort = syslogPort
    )
}

/** True when [BridgeAdminConfigUpdate] contains no changed fields. */
fun BridgeAdminConfigUpdate.isEmpty(): Boolean = hostname == null &&
    netMode == null &&
    ip == null &&
    mask == null &&
    gw == null &&
    dns == null &&
    serverHost == null &&
    mdnsEnabled == null &&
    mdnsHostname == null &&
    dnsPrimary == null &&
    dnsBackup == null &&
    ethPhyMode == null &&
    watchdogEnabled == null &&
    watchdogTimeoutS == null &&
    ntpEnabled == null &&
    ntpServer == null &&
    timezone == null &&
    syslogEnabled == null &&
    syslogHost == null &&
    syslogPort == null

/** True when [diff] includes any field that triggers a bridge restart + 300 s auto-revert trial. */
fun configDiffNeedsRestart(diff: BridgeAdminConfigUpdate): Boolean = diff.hostname != null ||
    diff.mdnsEnabled != null ||
    diff.mdnsHostname != null ||
    diff.netMode != null ||
    diff.ip != null ||
    diff.mask != null ||
    diff.gw != null ||
    diff.serverHost != null

// --- Standalone Device Admin Validators (`dks_admin_req.h`) ---

const val BRIDGE_RTC_EPOCH_MIN = 1700000000L
const val BRIDGE_RTC_EPOCH_MAX = 4102444800L
const val BRIDGE_LOG_TAG_MAX_LEN = 31

val BRIDGE_LOG_LEVELS: List<String> = listOf("none", "error", "warn", "info", "debug", "verbose")
val BRIDGE_LOG_TAG_PRESETS: List<String> = listOf("*", "ws_link", "ota_mgr", "wifi_mgr", "eh_host_feat_rpc")

/** Validates an RTC epoch in seconds against firmware bounds (`1700000000L..4102444800L`). Returns null if valid. */
fun validateRtcEpoch(epoch: Long): String? = if (epoch in BRIDGE_RTC_EPOCH_MIN..BRIDGE_RTC_EPOCH_MAX) {
    null
} else {
    "RTC epoch must be between $BRIDGE_RTC_EPOCH_MIN and $BRIDGE_RTC_EPOCH_MAX."
}

/** Validates an ESP-IDF runtime log level tag (`1..31` printable ASCII chars). Returns null if valid. */
fun validateLogLevelTag(tag: String): String? {
    val trimmed = tag.trim()
    if (trimmed.isEmpty() || trimmed.length > BRIDGE_LOG_TAG_MAX_LEN) {
        return "Log tag must be 1 to $BRIDGE_LOG_TAG_MAX_LEN characters."
    }
    if (trimmed.any { it.code < 0x20 || it.code > 0x7E }) {
        return "Log tag must contain printable ASCII characters only."
    }
    return null
}

// --- E220 LoRa Radio Helpers (DSD TECH SH-L1A) ---

val E220_BAUD_OPTIONS: List<Int> = listOf(1200, 2400, 4800, 9600, 19200, 38400, 57600, 115200)
val E220_PARITY_OPTIONS: List<String> = listOf("8N1", "8O1", "8E1", "8N1 (alt)")
val E220_AIR_RATE_OPTIONS: List<String> = listOf(
    "2.4 Kbps (0)",
    "2.4 Kbps (1)",
    "2.4 Kbps",
    "4.8 Kbps",
    "9.6 Kbps",
    "19.2 Kbps",
    "38.4 Kbps",
    "62.5 Kbps"
)
val E220_PACKET_SIZE_OPTIONS: List<Int> = listOf(200, 128, 64, 32)
val E220_WOR_CYCLE_OPTIONS: List<Int> = listOf(500, 1000, 1500, 2000, 2500, 3000, 3500, 4000)

data class E220Preset(
    val baudIdx: Int = 4,
    val parityIdx: Int = 0,
    val airRateIdx: Int = 5,
    val packetSizeIdx: Int = 0,
    val powerIdx: Int = 0,
    val rssiByte: Boolean = false,
    val fixedMode: Boolean = false,
    val channelRssi: Boolean = false
)

val E220_DOORKING_PRESET = E220Preset()

data class E220BandInfo(val label: String, val maxChannel: Int, val stepKhz: Int)

fun getE220PowerOptions(capDbm: Int): List<Int> = if (capDbm >= 30) listOf(30, 27, 24, 21) else listOf(22, 17, 13, 10)

fun getE220BandInfo(bandCode: Int, freqKhz: Int? = null): E220BandInfo = when {
    (freqKhz != null && freqKhz >= 800_000) || bandCode in setOf(11, 915, 868, 900, 3) ->
        E220BandInfo("915 MHz", maxChannel = 81, stepKhz = 1000)

    (freqKhz != null && freqKhz in 200_000 until 350_000) || bandCode in setOf(230, 2) ->
        E220BandInfo("230 MHz", maxChannel = 64, stepKhz = 250)

    else ->
        E220BandInfo("433/470 MHz", maxChannel = 83, stepKhz = 1000)
}

fun computeE220FreqKhz(config: BridgeE220Config, channel: Int): Int {
    val stepKhz = getE220BandInfo(config.bandCode, config.freqKhz).stepKhz
    val baseKhz = config.freqKhz - config.channel * stepKhz
    return baseKhz + channel * stepKhz
}

/** Converts a read-only [BridgeE220Config] into an editable [BridgeE220WriteRequest] (preserving blank key). */
fun BridgeE220Config.toWriteRequest(key: Int? = null): BridgeE220WriteRequest = BridgeE220WriteRequest(
    address = address,
    baudIdx = baudIdx,
    parityIdx = parityIdx,
    airRateIdx = airRateIdx,
    packetSizeIdx = packetSizeIdx,
    channelRssi = channelRssi,
    powerIdx = powerIdx,
    channel = channel,
    rssiByte = rssiByte,
    fixedMode = fixedMode,
    lbt = lbt,
    worTx = worTx,
    worCycleIdx = worCycleIdx,
    key = key
)

/** Applies the DoorKing 19200 preset while preserving `address`, `channel`, `lbt`, `worTx`, `worCycleIdx`, and `key`. */
fun applyDoorKingE220Preset(draft: BridgeE220WriteRequest): BridgeE220WriteRequest = draft.copy(
    baudIdx = E220_DOORKING_PRESET.baudIdx,
    parityIdx = E220_DOORKING_PRESET.parityIdx,
    airRateIdx = E220_DOORKING_PRESET.airRateIdx,
    packetSizeIdx = E220_DOORKING_PRESET.packetSizeIdx,
    powerIdx = E220_DOORKING_PRESET.powerIdx,
    rssiByte = E220_DOORKING_PRESET.rssiByte,
    fixedMode = E220_DOORKING_PRESET.fixedMode,
    channelRssi = E220_DOORKING_PRESET.channelRssi
)

/** True when [draft] matches the DoorKing 19200 preset. */
fun matchesDoorKingE220Preset(draft: BridgeE220WriteRequest): Boolean = draft.baudIdx == E220_DOORKING_PRESET.baudIdx &&
    draft.parityIdx == E220_DOORKING_PRESET.parityIdx &&
    draft.airRateIdx == E220_DOORKING_PRESET.airRateIdx &&
    draft.packetSizeIdx == E220_DOORKING_PRESET.packetSizeIdx &&
    draft.powerIdx == E220_DOORKING_PRESET.powerIdx &&
    draft.rssiByte == E220_DOORKING_PRESET.rssiByte &&
    draft.fixedMode == E220_DOORKING_PRESET.fixedMode &&
    draft.channelRssi == E220_DOORKING_PRESET.channelRssi

/** Validates E220 draft fields and optional key text (blank preserves existing key). */
fun validateE220Draft(draft: BridgeE220WriteRequest, maxChannel: Int, keyText: String): Map<String, String> {
    val errors = LinkedHashMap<String, String>()
    if (draft.address !in 0..65535) {
        errors["address"] = "Address must be from 0 to 65535."
    }
    if (draft.channel !in 0..maxChannel) {
        errors["channel"] = "Channel must be from 0 to $maxChannel."
    }
    if (draft.baudIdx !in 0..7) errors["baudIdx"] = "Select a valid UART baud rate."
    if (draft.parityIdx !in 0..3) errors["parityIdx"] = "Select a valid UART parity."
    if (draft.airRateIdx !in 0..7) errors["airRateIdx"] = "Select a valid air data rate."
    if (draft.packetSizeIdx !in 0..3) errors["packetSizeIdx"] = "Select a valid packet size."
    if (draft.powerIdx !in 0..3) errors["powerIdx"] = "Select a valid transmit power."
    if (draft.worCycleIdx !in 0..7) errors["worCycleIdx"] = "Select a valid WOR cycle."

    val trimmedKey = keyText.trim()
    if (trimmedKey.isNotEmpty()) {
        val parsed = trimmedKey.toIntOrNull()
        if (!PLAIN_DEC_RE.matches(trimmedKey) || parsed == null || parsed !in 0..65535) {
            errors["key"] = "Key must be from 0 to 65535."
        }
    }
    return errors
}

/** Builds a [BridgeE220WriteRequest] omitting `key` when [keyText] is blank so the existing key is kept. */
fun buildE220WriteRequest(draft: BridgeE220WriteRequest, keyText: String): BridgeE220WriteRequest {
    val trimmedKey = keyText.trim()
    return draft.copy(key = if (trimmedKey.isEmpty()) null else trimmedKey.toIntOrNull())
}

/** True when [error] represents the bridge firmware's `e220_no_reply` error. */
fun isE220NoReplyError(error: Throwable?): Boolean {
    if (error == null) return false
    if (error is BridgeLanException && error.code == "e220_no_reply") return true
    if (error.message?.contains("e220_no_reply", ignoreCase = true) == true) return true
    return error is HttpException && isE220NoReplyError(error.errorBodyText())
}

fun isE220NoReplyError(codeOrMessage: String?): Boolean =
    codeOrMessage?.contains("e220_no_reply", ignoreCase = true) == true

// --- Waveshare RC-9 Radio & AT Helpers ---

data class RadioFieldSpec(val key: String, val atName: String, val label: String, val min: Int, val max: Int)

val RADIO_FIELD_SPECS: List<RadioFieldSpec> = listOf(
    RadioFieldSpec("sf", "SF", "Spreading factor (SF)", 7, 12),
    RadioFieldSpec("bw", "BW", "Bandwidth (BW)", 0, 2),
    RadioFieldSpec("cr", "CR", "Coding rate (CR)", 1, 4),
    RadioFieldSpec("pwr", "PWR", "Power (PWR)", 10, 22),
    RadioFieldSpec("netId", "NETID", "Network ID (NETID)", 0, 255),
    RadioFieldSpec("txCh", "TXCH", "TX channel (TXCH)", 0, 81),
    RadioFieldSpec("rxCh", "RXCH", "RX channel (RXCH)", 0, 81),
    RadioFieldSpec("addr", "ADDR", "Address (ADDR)", 0, 65535),
    RadioFieldSpec("lbt", "LBT", "Listen before talk (LBT)", 0, 1),
    RadioFieldSpec("key", "KEY", "Key (KEY)", 0, 0)
)

private const val MAX_RADIO_COMMANDS = 8

data class BridgeRadioSettingsDiff(val diff: BridgeRadioUpdateRequest, val count: Int) {
    val tooMany: Boolean get() = count > MAX_RADIO_COMMANDS
}

// Omits unset and unchanged fields; each remaining field consumes one AT command.
fun buildRadioSettingsDiff(current: BridgeRadioSettings?, draft: BridgeRadioSettings): BridgeRadioSettingsDiff {
    var count = 0
    fun changed(previous: Int?, next: Int?): Int? {
        if (next == null || next == previous) return null
        count++
        return next
    }
    val diff = BridgeRadioUpdateRequest(
        sf = changed(current?.sf, draft.sf),
        bw = changed(current?.bw, draft.bw),
        cr = changed(current?.cr, draft.cr),
        pwr = changed(current?.pwr, draft.pwr),
        netId = changed(current?.netId, draft.netId),
        txCh = changed(current?.txCh, draft.txCh),
        rxCh = changed(current?.rxCh, draft.rxCh),
        addr = changed(current?.addr, draft.addr),
        lbt = changed(current?.lbt, draft.lbt),
        key = changed(current?.key, draft.key)
    )
    return BridgeRadioSettingsDiff(diff, count)
}

private val RC9_SET_RANGES: Map<String, IntRange> = mapOf(
    "SF" to 7..12,
    "BW" to 0..2,
    "CR" to 1..4,
    "PWR" to 10..22,
    "NETID" to 0..255,
    "LBT" to 0..1,
    "MODE" to 1..1,
    "TXCH" to 0..81,
    "RXCH" to 0..81,
    "RSSI" to 0..0,
    "ADDR" to 0..65535,
    "KEY" to 0..0
)

private val RC9_QUERY_NAMES = setOf(
    "SF", "BW", "CR", "PWR", "NETID", "LBT", "MODE", "TXCH", "RXCH", "RSSI", "ADDR", "KEY", "COMM", "BAUD"
)

private val RC9_BARE_NAMES = setOf("VER", "HELP")
private val RC9_ALLOWED_CHARS = Regex("^[A-Z0-9+=?\",]+$")
private val STRICT_DEC_RE = Regex("^(0|[1-9]\\d*)$")

// Matches firmware RCT timing budget (7300 ms base + 1800 ms echo confirm).
private const val RC9_RCT_BASE_MS = 9_100
private const val RC9_RCT_LONG_MS = 2_000
private const val RC9_RCT_STD_MS = 1_000
private const val RC9_RCT_MAX_MS = 20_000

sealed interface Rc9CommandValidation {
    val normalized: String

    data class Valid(override val normalized: String) : Rc9CommandValidation
    data class Invalid(override val normalized: String, val reason: String) : Rc9CommandValidation
}

fun validateRc9AtCommand(raw: String): Rc9CommandValidation {
    val trimmed = raw.trim()
    val normalized = trimmed.uppercase()
    if (normalized.isEmpty()) return Rc9CommandValidation.Invalid(normalized, "Command cannot be empty.")
    if (trimmed.any { it == '\r' || it == '\n' }) {
        return Rc9CommandValidation.Invalid(normalized, "Commands must not contain CR or LF.")
    }
    if (normalized.length > 48) {
        return Rc9CommandValidation.Invalid(normalized, "Command must be at most 48 characters.")
    }
    if (!RC9_ALLOWED_CHARS.matches(normalized)) {
        return Rc9CommandValidation.Invalid(normalized, "Only A-Z, 0-9, +, =, ?, \", and , are allowed.")
    }
    if (normalized == "+++" || "+++" in normalized) {
        return Rc9CommandValidation.Invalid(normalized, "+++ is reserved for firmware-managed AT entry.")
    }
    if (normalized == "EXIT" || normalized == "AT+EXIT") {
        return Rc9CommandValidation.Invalid(normalized, "AT+EXIT is managed automatically by the bridge.")
    }
    if (normalized == "ATE" || normalized == "AT+ATE" || Regex("^ATE[01]?$").matches(normalized)) {
        return Rc9CommandValidation.Invalid(normalized, "ATE toggles echo and is managed by the bridge profile.")
    }
    if (normalized == "ALLP" || normalized == "AT+ALLP" || normalized.startsWith("AT+ALLP=")) {
        return Rc9CommandValidation.Invalid(
            normalized,
            "AT+ALLP changes baud rate and mode at once, which can lose the stick."
        )
    }
    if (normalized == "RESTORE" || normalized == "AT+RESTORE") {
        return Rc9CommandValidation.Invalid(
            normalized,
            "AT+RESTORE resets the stick to 115200 baud, which loses the bridge link."
        )
    }
    if (normalized == "AT+BAUD" || normalized.startsWith("AT+BAUD=")) {
        return Rc9CommandValidation.Invalid(normalized, "AT+BAUD cannot be changed; the bridge requires 19200 baud.")
    }
    if (normalized == "REBOOT" || normalized.startsWith("AT+REBOOT")) {
        return Rc9CommandValidation.Invalid(
            normalized,
            "AT+REBOOT resets the stick and is not allowed; use Recover radio if it stops answering."
        )
    }
    if (normalized == "PORT" || normalized.startsWith("AT+PORT")) {
        return Rc9CommandValidation.Invalid(
            normalized,
            "AT+PORT is not allowed; the bridge manages the stick interface."
        )
    }
    if (!normalized.startsWith("AT+")) {
        return Rc9CommandValidation.Invalid(normalized, "Command must use the AT+<NAME> form.")
    }
    val rest = normalized.substring(3)
    if (rest.endsWith("?")) {
        val name = rest.dropLast(1)
        return if (name in RC9_QUERY_NAMES) {
            Rc9CommandValidation.Valid(normalized)
        } else {
            Rc9CommandValidation.Invalid(normalized, "AT+$name? is not an allowed query command.")
        }
    }
    val eqIdx = rest.indexOf('=')
    if (eqIdx == -1) {
        return if (rest in RC9_BARE_NAMES) {
            Rc9CommandValidation.Valid(normalized)
        } else {
            Rc9CommandValidation.Invalid(normalized, "AT+$rest is not an allowed bare command.")
        }
    }
    val name = rest.substring(0, eqIdx)
    val value = rest.substring(eqIdx + 1)
    if (name == "COMM") {
        return if (value == "\"8N1\"") {
            Rc9CommandValidation.Valid(normalized)
        } else {
            Rc9CommandValidation.Invalid(normalized, "AT+COMM only allows \"8N1\".")
        }
    }
    val range = RC9_SET_RANGES[name]
        ?: return Rc9CommandValidation.Invalid(normalized, "AT+$name= is not in the RC-9 allow-list.")
    val expected = if (range.first == range.last) {
        "${range.first}"
    } else {
        "an integer from ${range.first} to ${range.last}"
    }
    if (!STRICT_DEC_RE.matches(value)) {
        return Rc9CommandValidation.Invalid(normalized, "AT+$name= requires $expected.")
    }
    val num = value.toIntOrNull()
    if (num == null || num !in range) {
        val boundMsg = if (range.first == range.last) {
            "$name must be ${range.first}."
        } else {
            "$name must be from ${range.first} to ${range.last}."
        }
        return Rc9CommandValidation.Invalid(normalized, boundMsg)
    }
    return Rc9CommandValidation.Valid(normalized)
}

data class Rc9BatchValidation(val commands: List<String>, val errors: Map<Int, String>, val listError: String?) {
    val valid: Boolean get() = listError == null && errors.isEmpty()
}

// Checks the command limit and marks invalid commands by index among nonblank lines.
fun validateRc9AtCommands(rawLines: List<String>): Rc9BatchValidation {
    val commands = mutableListOf<String>()
    val errors = linkedMapOf<Int, String>()
    var totalMs = RC9_RCT_BASE_MS
    for (line in rawLines) {
        if (line.isBlank()) continue
        val index = commands.size
        val result = validateRc9AtCommand(line)
        commands += result.normalized
        when (result) {
            is Rc9CommandValidation.Invalid -> errors[index] = result.reason

            is Rc9CommandValidation.Valid -> {
                totalMs += if (result.normalized == "AT+VER" || result.normalized == "AT+HELP") {
                    RC9_RCT_LONG_MS
                } else {
                    RC9_RCT_STD_MS
                }
                if (totalMs > RC9_RCT_MAX_MS) {
                    errors[index] = "Batch exceeds the 20 s RC-9 command time budget."
                }
            }
        }
    }
    val listError = "Send 1 to $MAX_RADIO_COMMANDS commands of at most 48 characters each."
        .takeUnless { commands.size in 1..MAX_RADIO_COMMANDS }
    return Rc9BatchValidation(commands, errors, listError)
}

// --- Console Sign-In Approval Code Normalization (`AC-33`) ---

private const val CONSOLE_CODE_GROUP = "[0-9A-HJKMNP-TV-Za-hjkmnp-tv-z]{4}"
private val CONSOLE_AUTH_CODE_RE = Regex("($CONSOLE_CODE_GROUP)-?($CONSOLE_CODE_GROUP)")

// Normalizes an eight-character Crockford Base32 code to XXXX-XXXX.
fun normalizeConsoleAuthCode(raw: String?): String? {
    val match = CONSOLE_AUTH_CODE_RE.matchEntire(raw?.trim().orEmpty()) ?: return null
    val (first, second) = match.destructured
    return "${first.uppercase()}-${second.uppercase()}"
}

// --- App-Scoped Single-Slot Bridge WebSocket Lock Registry ---

/**
 * Application-scoped per-bridge [Mutex] serializer for operations that invoke the bridge over
 * its single-slot WebSocket admin channel (`adminCall`). Server-only endpoints (`ota/status`,
 * `config/trial`, `audit`, `radio` GET, `pending/{id}`, `bridges`, `releases`, `github-ota/latest`,
 * `console-auth`) bypass this lock so polling never starves behind long WS calls.
 */
class BridgeAdminLockRegistry {
    private val locks = ConcurrentHashMap<String, Mutex>()

    fun mutexFor(bridgeId: String): Mutex = locks.computeIfAbsent(bridgeId) { Mutex() }

    suspend fun <T> withLock(bridgeId: String, owner: Any? = null, action: suspend () -> T): T =
        mutexFor(bridgeId).withLock(owner) { action() }
}

// --- Binary Download Response Helper ---

private val FILENAME_RE = Regex("filename=\"?([^\";\\r\\n]+)\"?")

// Both OTA application slots in the bridge's partitions.csv are 0x400000 bytes.
const val MAX_BRIDGE_FIRMWARE_BYTES = 0x400000

// Rejects empty images and images that do not fit in a bridge app partition.
fun requireFirmwareSize(length: Long) {
    if (length <= 0) throw BridgeLanException("invalid_size", message = "Firmware image is empty.")
    if (length > MAX_BRIDGE_FIRMWARE_BYTES) {
        throw BridgeLanException(
            "invalid_size",
            message = "The firmware image is larger than the bridge's 4 MiB limit."
        )
    }
}

// Computes the lowercase checksum used by both firmware downloads and uploads.
internal fun sha256Hex(bytes: ByteArray): String = buildString(64) {
    for (byte in MessageDigest.getInstance("SHA-256").digest(bytes)) {
        val value = byte.toInt() and 0xFF
        append("0123456789abcdef"[value ushr 4])
        append("0123456789abcdef"[value and 0x0F])
    }
}

// Reads a streaming firmware image within the partition limit and verifies its advertised checksum.
fun Response<ResponseBody>.toBridgeAppBinaryDownload(
    fallbackVariant: String,
    fallbackVersion: String? = null
): BridgeAppBinaryDownload {
    if (!isSuccessful) {
        error("Firmware download failed with HTTP ${code()}")
    }
    val bytes = body()?.use { response ->
        val declared = response.contentLength()
        if (declared >= 0) requireFirmwareSize(declared)
        val source = response.source()
        source.request(MAX_BRIDGE_FIRMWARE_BYTES.toLong() + 1)
        val length = source.buffer.size
        requireFirmwareSize(length)
        if (declared >= 0 && declared != length) {
            throw BridgeLanException("invalid_size", message = "Firmware download did not match its expected size.")
        }
        source.readByteArray(length)
    } ?: throw BridgeLanException("invalid_size", message = "Firmware image is empty.")
    val hdrs = headers()
    val bridgeSha256 = hdrs["X-Bridge-Sha256"]
    if (bridgeSha256 != null && !bridgeSha256.equals(sha256Hex(bytes), ignoreCase = true)) {
        throw BridgeLanException("sha256_mismatch")
    }
    val version = hdrs["X-Bridge-Version"]
        ?: fallbackVersion?.trim()?.takeIf { it.isNotEmpty() }
        ?: ""
    val boardVariant = hdrs["X-Bridge-Variant"]
        ?: fallbackVariant
    val sha256 = bridgeSha256.orEmpty()
    val disposition = hdrs["Content-Disposition"].orEmpty()
    val filename = FILENAME_RE.find(disposition)?.groupValues?.get(1)?.trim()
        ?: "dks-bridge-$boardVariant.bin"
    return BridgeAppBinaryDownload(
        bytes = bytes,
        version = version,
        boardVariant = boardVariant,
        sha256 = sha256,
        filename = filename
    )
}
