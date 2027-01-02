package com.doorking.gate.core.network

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

// Accepts strings and numbers, but not booleans, arrays, or objects.
private object ClockTimestampSerializer : KSerializer<String?> {
    private val string = String.serializer().nullable
    override val descriptor = string.descriptor

    override fun deserialize(decoder: Decoder): String? {
        if (decoder !is JsonDecoder) return string.deserialize(decoder)
        val element = decoder.decodeJsonElement()
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive
        if (primitive == null || (!primitive.isString && primitive.booleanOrNull != null)) {
            throw SerializationException("Expected a string or number.")
        }
        return primitive.content
    }

    override fun serialize(encoder: Encoder, value: String?) = string.serialize(encoder, value)
}

@Serializable
data class ApiErrorResponse(
    val error: String = "Request failed",
    val code: String? = null,
    val stepUp: Boolean = false,
    val hasPasskey: Boolean = false,
    val canUsePassword: Boolean = false,
    val mustChangePassword: Boolean = false,
    val unknownCredential: Boolean = false,
    val reauthProvider: Boolean = false,
    val strongRequired: Boolean = false
)

@Serializable
data class OkResponse(val ok: Boolean = true)

@Serializable
data class LogoutRequest(val biometricKeyId: String? = null)

@Serializable
data class WatchTokenReply(val token: String, val sessionId: String, val expiresAt: String)

@Serializable
data class VersionReply(
    val service: String,
    val version: String,
    val apiVersion: String,
    val passwordMinLength: Int,
    val noteMaxLength: Int,
    val maxCardsPerEntry: Int,
    val apiKeyScopes: List<String>
)

@Serializable
data class LoginRequest(val user: String, val password: String)

@Serializable
data class FirstSetupRequest(
    val setupCode: String,
    val username: String,
    val password: String,
    val email: String? = null
)

@Serializable
data class LoginResponse(val ok: Boolean = true, val sessionToken: String? = null, val gates: Int? = null)

@Serializable
data class SsoProviderInfo(
    val id: String,
    val name: String,
    val googleClientId: String? = null,
    val hostedDomain: String? = null
)

typealias SsoProviderDto = SsoProviderInfo

@Serializable
data class PublicSocialProviderInfo(
    val id: String,
    val kind: String,
    val name: String,
    val googleClientId: String? = null
)

@Serializable
data class SocialIdentityInfo(
    val provider: String,
    val providerKind: String? = null,
    val providerName: String = "",
    val subject: String,
    val email: String = "",
    val linkedAt: String = "",
    val lastUsedAt: String? = null
)

@Serializable
data class GateBrandingDto(
    val siteName: String = "",
    val logoUrl: String? = null,
    val logoDarkUrl: String? = null,
    val bannerUrl: String? = null,
    val bannerDarkUrl: String? = null,
    val logoMode: String = "with_name",
    val slug: String? = null
)

@Serializable
data class AuthLookupRequest(val identifier: String)

@Serializable
data class AuthLookupResponse(
    val branding: GateBrandingDto? = null,
    val providers: List<SsoProviderInfo> = emptyList(),
    val ssoRequired: Boolean = false
)

@Serializable
data class LogoUploadRequest(
    val data: String,
    val contentType: String,
    val slot: String = "icon",
    val logoMode: String? = null,
    val slug: String? = null
)

@Serializable
data class LogoSettingsRequest(val logoMode: String? = null, val slug: String? = null)

@Serializable
data class LogoActionResponse(
    val ok: Boolean = true,
    val logoUrl: String? = null,
    val logoDarkUrl: String? = null,
    val bannerUrl: String? = null,
    val bannerDarkUrl: String? = null,
    val logoMode: String = "with_name",
    val logoSlug: String? = null
)

@Serializable
data class GateConfigDto(
    val siteName: String = "",
    val memorySize: String = "",
    val areaCodes: String = "",
    val antiPassBack: String = "N",
    val interface1816: String = "N"
)

object GateSystemFamilies {
    const val SERIES30 = "series30"
    const val SERIES4E = "series4e"
    const val SERIES1812 = "series1812"

    // True when a family string represents a DoorKing Series 4E system.
    fun isSeries4e(family: String?): Boolean = normalize(family) == SERIES4E

    // True when a family string represents a DoorKing 1812 system.
    fun isSeries1812(family: String?): Boolean = normalize(family) == SERIES1812

    // Only canonicalize known families; keep unknown wire values as-is.
    fun normalize(family: String?): String? = when (family?.trim()?.lowercase()) {
        SERIES30 -> SERIES30
        SERIES4E -> SERIES4E
        SERIES1812 -> SERIES1812
        else -> family
    }

    // Locked CS-1 full label for the given system family.
    fun labelFor(family: String?): String = when (normalize(family)) {
        SERIES4E -> "Series 4E (1803PC/1815/1817/1818)"
        else -> shortLabelFor(family)
    }

    // Locked CS-1 short badge label for the given system family.
    fun shortLabelFor(family: String?): String = when (normalize(family)) {
        SERIES30 -> "Series 30"
        SERIES4E -> "Series 4E"
        SERIES1812 -> "Series 1812"
        else -> family?.takeUnless(String::isBlank) ?: "Unknown system family"
    }
}

object RelayStateCodes {
    const val RELEASED = "0"
    const val HELD_OPEN = "1"

    // Expansion relay communication error reported on 1812 relays 2..7.
    const val UNKNOWN = "2"
    const val UNKNOWN_LABEL = "Unknown (comm error)"
}

// True when a relay status code indicates an expansion communication error ("2").
fun isUnknownRelay(code: String?): Boolean = code == RelayStateCodes.UNKNOWN

@Serializable
data class BoardNoticeDto(val severity: String, val code: String, val message: String)

@Serializable
data class BoardInfoDto(
    val boardId: Int,
    val fwRev: Int,
    val compatSuffix: String = "",
    val notices: List<BoardNoticeDto> = emptyList()
)

@Serializable
data class BoardModelOptionDto(val model: String, val systemFamily: String)

@Serializable
data class ProfileCheckDto(val state: String = "unknown", val chip: Int? = null)

@Serializable
data class GateInfoDto(
    val phoneNumber: String,
    val siteName: String = "",
    val addedAt: String = "",
    val role: String = "readonly",
    val logoUrl: String? = null,
    val logoDarkUrl: String? = null,
    val bannerUrl: String? = null,
    val bannerDarkUrl: String? = null,
    val logoMode: String = "with_name",
    val logoSlug: String? = null,
    val customDomain: String? = null,
    val connType: String,
    val systemFamily: String,
    val boardInfo: BoardInfoDto? = null,
    val boardModel: String? = null,
    val boardRevision: String? = null,
    val memPlus: String? = null,
    val openableRelays: List<Int>,
    val dkCloudEnabled: Boolean = false,
    val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED
) {
    /** True when the server can initiate pulls, sends, and scheduled gate transfers. */
    val supportsServerInitiated: Boolean
        get() = GateConnTypes.supportsServerInitiated(connType, capabilities)
}

@OptIn(ExperimentalSerializationApi::class)
@KeepGeneratedSerializer
@Serializable(with = GateCapabilitiesSerializer::class)
data class GateCapabilities(
    val liveRelays: Boolean,
    val fullImageSync: Boolean,
    val incrementalTransactions: Boolean,
    val serverInitiated: Boolean,
    val systemFamily: String,
    val maxRelays: Int,
    val builtInRelays: Int,
    val maxDirectorySlots: Int,
    val imageSizeBytes: Int,
    val writesEnabled: Boolean,
    val supportsTracker: Boolean,
    val supportsElevators: Boolean,
    val supportsApb: Boolean,
    val supportsAreaCodes: Boolean,
    val supportsDirDigits: Boolean,
    val supportsHiddenDirectory: Boolean,
    val supportsCards: Boolean,
    val supportsSecurityLevels: Boolean,
    val supportsFlashCodes: Boolean,
    val supportsCallForward: Boolean,
    val supportsDnd: Boolean,
    val supportsBoardEmail: Boolean,
    val supportsDeviceTypes: Boolean,
    val supportsResidentTimeZones: Boolean,
    val entryCodeDigits: Int,
    val allowedConnTypes: List<String>,
    val areaCodeModes: List<Int>,
    val supportsOutsideLineDigit: Boolean,
    val supportsDownloadStamps: Boolean,
    val supportsMemPlus: Boolean,
    val supportsRelay0: Boolean,
    val serialBauds: List<Int>,
    val localRelays: Boolean,
    val liveRelaysReason: String? = null,
    val liveRelaysMessage: String? = null,
    val manualRelayRefreshOnly: Boolean = false,
    val supportsDkCloud: Boolean = false,
    val supportsLocalSerialSend: Boolean = false
) {
    companion object {
        val EMPTY_RESTRICTED = GateCapabilities(
            liveRelays = false,
            fullImageSync = false,
            incrementalTransactions = false,
            serverInitiated = false,
            systemFamily = "",
            maxRelays = 0,
            builtInRelays = 0,
            maxDirectorySlots = 0,
            imageSizeBytes = 0,
            writesEnabled = false,
            supportsTracker = false,
            supportsElevators = false,
            supportsApb = false,
            supportsAreaCodes = false,
            supportsDirDigits = false,
            supportsHiddenDirectory = false,
            supportsCards = false,
            supportsSecurityLevels = false,
            supportsFlashCodes = false,
            supportsCallForward = false,
            supportsDnd = false,
            supportsBoardEmail = false,
            supportsDeviceTypes = false,
            supportsResidentTimeZones = false,
            entryCodeDigits = 0,
            allowedConnTypes = emptyList(),
            areaCodeModes = emptyList(),
            supportsOutsideLineDigit = false,
            supportsDownloadStamps = false,
            supportsMemPlus = false,
            supportsRelay0 = false,
            serialBauds = emptyList(),
            localRelays = false,
            liveRelaysMessage = null,
            manualRelayRefreshOnly = false,
            supportsDkCloud = false,
            supportsLocalSerialSend = false
        )
    }

    /** True unless [requires] names a boolean capability on this gate whose value is false. */
    fun supportsRequirement(requires: String?): Boolean = when (requires?.trim()) {
        "liveRelays" -> liveRelays
        "fullImageSync" -> fullImageSync
        "incrementalTransactions" -> incrementalTransactions
        "serverInitiated" -> serverInitiated
        "writesEnabled" -> writesEnabled
        "supportsAreaCodes" -> supportsAreaCodes
        "supportsDirDigits" -> supportsDirDigits
        "supportsTracker" -> supportsTracker
        "supportsElevators" -> supportsElevators
        "supportsApb" -> supportsApb
        "supportsCards" -> supportsCards
        "supportsSecurityLevels" -> supportsSecurityLevels
        "supportsHiddenDirectory" -> supportsHiddenDirectory
        "supportsFlashCodes" -> supportsFlashCodes
        "supportsCallForward" -> supportsCallForward
        "supportsDnd" -> supportsDnd
        "supportsBoardEmail" -> supportsBoardEmail
        "supportsDeviceTypes" -> supportsDeviceTypes
        "supportsResidentTimeZones" -> supportsResidentTimeZones
        "supportsOutsideLineDigit" -> supportsOutsideLineDigit
        "supportsDownloadStamps" -> supportsDownloadStamps
        "supportsMemPlus" -> supportsMemPlus
        "supportsRelay0" -> supportsRelay0
        "localRelays" -> localRelays
        "supportsDkCloud" -> supportsDkCloud
        "supportsLocalSerialSend" -> supportsLocalSerialSend
        else -> true
    }

    /** Filter relay indices to those offered by this gate's capabilities. */
    fun filterRelays(relays: Iterable<Int>): List<Int> =
        relays.filter { (supportsRelay0 || it != 0) && it in 0 until maxRelays }
}

@Serializable
data class GateCapabilitiesReply(
    val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    val connType: String? = null
)

/**
 * Normalizes absent, explicit `null`, partial, or wrong-typed JSON capability fields to
 * [GateCapabilities.EMPTY_RESTRICTED] defaults while keeping round-trip JSON encoding intact.
 */
object GateCapabilitiesSerializer : KSerializer<GateCapabilities> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun deserialize(decoder: Decoder): GateCapabilities {
        val jsonDecoder = decoder as? JsonDecoder
            ?: error("GateCapabilitiesSerializer only supports JSON decoding")
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject ?: return GateCapabilities.EMPTY_RESTRICTED
        fun bool(key: String): Boolean = (obj[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: false
        fun int(key: String): Int =
            (obj[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.coerceAtLeast(0) ?: 0
        fun str(key: String): String = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
        fun optStr(key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun strList(key: String): List<String> = (obj[key] as? JsonArray)
            ?.mapNotNull { item ->
                (item as? JsonPrimitive)?.takeIf { it.isString }?.content
            }
            .orEmpty()
        fun intList(key: String): List<Int> = (obj[key] as? JsonArray)
            ?.mapNotNull { item ->
                (item as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            }
            .orEmpty()
        return GateCapabilities(
            liveRelays = bool("liveRelays"),
            fullImageSync = bool("fullImageSync"),
            incrementalTransactions = bool("incrementalTransactions"),
            serverInitiated = bool("serverInitiated"),
            systemFamily = str("systemFamily"),
            maxRelays = int("maxRelays"),
            builtInRelays = int("builtInRelays"),
            maxDirectorySlots = int("maxDirectorySlots"),
            imageSizeBytes = int("imageSizeBytes"),
            writesEnabled = bool("writesEnabled"),
            supportsTracker = bool("supportsTracker"),
            supportsElevators = bool("supportsElevators"),
            supportsApb = bool("supportsApb"),
            supportsAreaCodes = bool("supportsAreaCodes"),
            supportsDirDigits = bool("supportsDirDigits"),
            supportsHiddenDirectory = bool("supportsHiddenDirectory"),
            supportsCards = bool("supportsCards"),
            supportsSecurityLevels = bool("supportsSecurityLevels"),
            supportsFlashCodes = bool("supportsFlashCodes"),
            supportsCallForward = bool("supportsCallForward"),
            supportsDnd = bool("supportsDnd"),
            supportsBoardEmail = bool("supportsBoardEmail"),
            supportsDeviceTypes = bool("supportsDeviceTypes"),
            supportsResidentTimeZones = bool("supportsResidentTimeZones"),
            entryCodeDigits = int("entryCodeDigits"),
            allowedConnTypes = strList("allowedConnTypes"),
            areaCodeModes = intList("areaCodeModes"),
            supportsOutsideLineDigit = bool("supportsOutsideLineDigit"),
            supportsDownloadStamps = bool("supportsDownloadStamps"),
            supportsMemPlus = bool("supportsMemPlus"),
            supportsRelay0 = bool("supportsRelay0"),
            serialBauds = intList("serialBauds").filter { it > 0 },
            localRelays = bool("localRelays"),
            liveRelaysReason = optStr("liveRelaysReason"),
            liveRelaysMessage = optStr("liveRelaysMessage"),
            manualRelayRefreshOnly = bool("manualRelayRefreshOnly"),
            supportsDkCloud = bool("supportsDkCloud"),
            supportsLocalSerialSend = bool("supportsLocalSerialSend")
        )
    }

    override fun serialize(encoder: Encoder, value: GateCapabilities) {
        GateCapabilities.generatedSerializer().serialize(encoder, value)
    }
}

data class ConnTypeOption(val id: String, val label: String, val description: String)

@Serializable
data class TransportsInfo(
    val networkEnabled: Boolean = false,
    val allowedPorts: List<Int> = emptyList(),
    val serialEnabled: Boolean = false,
    val bridgeEnabled: Boolean = false,
    val bridgeHost: String? = null,
    val radioUpdateEnabled: Boolean = false,
    val cloudWebEnabled: Boolean = false
)

object GateConnTypes {
    const val DKS_CELLULAR = "dks_cellular"
    const val DKS_DATA_IP = "dks_data_ip"
    const val DKS_VOIP = "dks_voip"
    const val IM_SERVER_MODEM = "im_server_modem"
    const val NETWORK_TCP = "network_tcp"
    const val RS232 = "rs232"
    const val SERIAL_BRIDGE = "serial_bridge"
    const val LOCAL_SERIAL = "local_serial"
    const val DEFAULT = DKS_CELLULAR

    const val DEFAULT_NET_PORT = 1040
    const val DEFAULT_NET_PORT_1812 = 1500
    val SERIAL_BAUDS: List<Int> = listOf(9600, 19200)
    const val DEFAULT_SERIAL_BAUD = 19200
    const val DK_CLOUD_PORTAL_URL = "https://access.doorking.com"

    const val LIVE_RELAYS_UNAVAILABLE_MESSAGE =
        "Live relay control is not available for IM Server Modem connections."
    const val RS232_LIVE_RELAYS_UNAVAILABLE_MESSAGE =
        "Live relay control is not available for RS-232 Direct connections."
    const val LOCAL_SERIAL_LIVE_RELAYS_UNAVAILABLE_MESSAGE =
        "Server-side live relays are not available for Local RS-232 gates. Plug in via Web Serial from a desktop browser to test relays on-site."
    const val LOCAL_SERIAL_SYNC_BANNER =
        "Synced via desktop browser Web Serial"
    const val LOCAL_SERIAL_SCHEDULES_NOTE =
        "Gate transfers require desktop browser Web Serial. Only camera snapshot schedules run from the server."
    const val UNKNOWN_TYPE_MANAGE_MESSAGE =
        "Manage this gate's connection from the web app."
    const val FULL_IMAGE_SYNC_NOTE =
        "Full board image sync (131 KB) will be sent to this gate."
    const val FULL_IMAGE_SYNC_NOTE_1812 =
        "Full board image sync (6 KB) will be sent to this gate."

    val options: List<ConnTypeOption> = listOf(
        ConnTypeOption(DKS_CELLULAR, "DKS Cellular", "Standard DKS Cloud cellular modem connection."),
        ConnTypeOption(DKS_DATA_IP, "DKS Data over IP", "Board on the internet via the DKS Data over IP module."),
        ConnTypeOption(DKS_VOIP, "DKS VoIP Voice + Data", "Board with the DKS VoIP voice + data module."),
        ConnTypeOption(
            IM_SERVER_MODEM,
            "IM Server Modem",
            "Dial-up IM Server modem. No live relay control."
        ),
        ConnTypeOption(
            NETWORK_TCP,
            "Network (TCP)",
            "Direct TCP link from this server to the board's network module."
        ),
        ConnTypeOption(
            RS232,
            "RS-232 Direct",
            "Direct serial link from this server to the board's RS-232 port."
        ),
        ConnTypeOption(
            SERIAL_BRIDGE,
            "Serial Bridge",
            "Gate-owned ESP32-P4 Serial Bridge that links this server to the board's RS-232 port."
        ),
        ConnTypeOption(
            LOCAL_SERIAL,
            "Local RS-232 (Web Serial)",
            "Synced via desktop Chromium browser over a local USB-to-RS-232 cable."
        )
    )

    fun isDirect(connType: String?): Boolean = connType == NETWORK_TCP || connType == RS232 || connType == SERIAL_BRIDGE

    /** True for a null/blank type (server default) or any type this app knows how to render and edit. */
    fun isKnown(connType: String?): Boolean = connType.isNullOrBlank() || options.any { it.id == connType }

    fun isClient(connType: String?): Boolean = connType == LOCAL_SERIAL

    fun supportsServerInitiated(connType: String?, capabilities: GateCapabilities? = null): Boolean =
        capabilities?.serverInitiated == true && connType != LOCAL_SERIAL

    fun liveRelaysUnavailableMessage(
        connType: String?,
        capabilities: GateCapabilities? = null,
        boardRevision: String? = null
    ): String {
        capabilities?.liveRelaysMessage?.takeIf { it.isNotBlank() }?.let { return it }
        when (capabilities?.liveRelaysReason) {
            "boardRevision" -> {
                val rev = boardRevision?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
                return if (rev != null) {
                    "Live relay control is not supported on board revision $rev. Check Gate Connection in System Settings if the board revision is wrong."
                } else {
                    "Live relay control is not supported on this board revision. Check Gate Connection in System Settings if the board revision is wrong."
                }
            }

            "family" -> return "Live relay control is not supported on ${GateSystemFamilies.shortLabelFor(
                capabilities.systemFamily
            )} gates."
        }
        return when (connType) {
            LOCAL_SERIAL -> LOCAL_SERIAL_LIVE_RELAYS_UNAVAILABLE_MESSAGE
            RS232 -> RS232_LIVE_RELAYS_UNAVAILABLE_MESSAGE
            else -> LIVE_RELAYS_UNAVAILABLE_MESSAGE
        }
    }

    /** Resident-safe unavailable message: never exposes board revision, System Settings, Web Serial, or modem details. */
    fun residentBuzzUnavailableMessage(capabilities: GateCapabilities? = null): String =
        when (capabilities?.liveRelaysReason) {
            "boardRevision" -> "Live relay control is not available on this gate."

            "family" -> "Live relay control is not supported on ${GateSystemFamilies.shortLabelFor(
                capabilities.systemFamily
            )} gates."

            else -> "Remote Buzz Me In is not available for this gate's connection type."
        }

    /** Confirmation copy for removing a stale relay hold record without contacting the gate (CS-14 item 6). */
    fun removeHoldRecordConfirmMessage(relayLabel: String): String =
        "This does not release the relay and sends nothing to the gate. It only removes the app's record that $relayLabel is held open. Use it after checking at the gate that the relay is not held."

    // Full board image sync banner text for the given system family (6 KB for 1812, 131 KB for Series-30).
    fun fullImageSyncNoteFor(systemFamily: String?): String =
        if (GateSystemFamilies.isSeries1812(systemFamily)) FULL_IMAGE_SYNC_NOTE_1812 else FULL_IMAGE_SYNC_NOTE

    /**
     * Keep the gate's current type visible. Offer other server-allowed types only when their
     * transport is enabled and the app can set them up.
     */
    fun selectableOptions(
        transports: TransportsInfo?,
        current: String? = null,
        allowedConnTypes: List<String> = emptyList()
    ): List<ConnTypeOption> {
        return options.filter { option ->
            if (option.id == current) return@filter true
            if (option.id !in allowedConnTypes) return@filter false
            when (option.id) {
                NETWORK_TCP -> transports?.networkEnabled == true
                RS232 -> transports?.serialEnabled == true
                SERIAL_BRIDGE -> transports?.bridgeEnabled == true
                LOCAL_SERIAL -> false
                else -> true
            }
        }
    }

    /**
     * Option for [connType]. A null/blank type falls back to the default; an unknown type keeps its raw
     * name (`UD-B10`) so callers never show or overwrite it as DKS Cellular.
     */
    fun optionFor(connType: String?): ConnTypeOption {
        if (connType.isNullOrBlank()) return options.first()
        return options.firstOrNull { it.id == connType }
            ?: ConnTypeOption(connType, connType, UNKNOWN_TYPE_MANAGE_MESSAGE)
    }

    fun labelFor(connType: String?): String = optionFor(connType).label

    /**
     * Live relays/Buzz Me In are usable only when the gate's server capability allows it, and if a
     * live portal status payload has been fetched, that status also confirms support. A null status
     * (before initial fetch or when tap-to-act skips status polling) defers to the capability flag.
     */
    fun liveRelaysAvailable(capabilities: GateCapabilities?, status: PortalStatusReply?): Boolean =
        capabilities?.liveRelays == true && (status == null || status.liveRelaysSupported)

    /** Same as above, but an unknown connection type never claims live relay support. */
    fun liveRelaysAvailable(connType: String?, capabilities: GateCapabilities?, status: PortalStatusReply?): Boolean =
        isKnown(connType) && liveRelaysAvailable(capabilities, status)
}

const val SERIES1812_RELAY_COUNT = 8
const val SERIES1812_RELAY_NAME_MAX_LENGTH = 15
const val SERIES30_RELAY_NAME_MAX_LENGTH = 24

// Default direct TCP network port for a gate family (1500 for 1812, 1040 for Series-30).
fun defaultNetPortFor(systemFamily: String?): Int = if (GateSystemFamilies.isSeries1812(
        systemFamily
    )
) {
    GateConnTypes.DEFAULT_NET_PORT_1812
} else {
    GateConnTypes.DEFAULT_NET_PORT
}

// Maximum editable relay name length for the given system family (15 for 1812, 24 for Series-30).
fun relayNameMaxLength(systemFamily: String?): Int = if (GateSystemFamilies.isSeries1812(
        systemFamily
    )
) {
    SERIES1812_RELAY_NAME_MAX_LENGTH
} else {
    SERIES30_RELAY_NAME_MAX_LENGTH
}

// Board setting key for an 1812 relay name (relay0Name..relay7Name).
fun relayNameSettingKey(relay: Int): String = "relay${relay}Name"

// Per-setting firmware compatibility notice for an 1812 board, or null when compatible.
fun settingFirmwareNotice(minFwRev: Int?, maxFwRev: Int?, boardInfo: BoardInfoDto?): String? {
    if (boardInfo == null) return null
    if (minFwRev != null && boardInfo.fwRev < minFwRev) {
        return "Requires firmware $minFwRev or newer (board is on ${boardInfo.fwRev})."
    }
    if (maxFwRev != null && boardInfo.fwRev > maxFwRev) {
        return "For firmware $maxFwRev or older (board is on ${boardInfo.fwRev})."
    }
    return null
}

// Trim and clamp an 1812 relay name to the board's 15-character limit; returns "" when cleared.
fun normalize1812RelayName(raw: String?): String = (raw ?: "").trim().take(SERIES1812_RELAY_NAME_MAX_LENGTH).trimEnd()

// Build a PUT /settings patch containing only changed relay0Name..relay7Name keys ("" for cleared values or default "Relay N").
fun changedRelayNameSettings(oldNames: Map<String, String>, newNames: Map<String, String>): Map<String, String> {
    val patch = linkedMapOf<String, String>()
    for (relay in 0 until SERIES1812_RELAY_COUNT) {
        val key = relay.toString()
        if (!newNames.containsKey(key)) continue
        val defaultLabel = "Relay $relay"
        val prevRaw = normalize1812RelayName(oldNames[key])
        val nextRaw = normalize1812RelayName(newNames[key])
        val prev = if (prevRaw.equals(defaultLabel, ignoreCase = true)) "" else prevRaw
        val next = if (nextRaw.equals(defaultLabel, ignoreCase = true)) "" else nextRaw
        if (prev != next) {
            patch[relayNameSettingKey(relay)] = next
        }
    }
    return patch
}

@Serializable
data class HolidayItemDto(val name: String, val month: Int, val day: Int)

@Serializable
data class SessionResponse(
    val loggedIn: Boolean = false,
    val setup: Boolean = false,
    val user: String = "",
    val email: String = "",
    val pendingEmail: String = "",
    val phone: String = "",
    val dark: Boolean = false,
    val notifyAccess: Boolean = true,
    val notifyAlerts: Boolean = true,
    val alertPrefs: Map<String, AlertChannelPref>? = null,
    val emailEnabled: Boolean = false,
    val mustChangePassword: Boolean = false,
    val sso: List<SsoProviderInfo> = emptyList(),
    val social: List<PublicSocialProviderInfo> = emptyList(),
    val authClass: String = "full",
    val accountSecurityLocked: Boolean = false,
    val hasHiddenStaffGates: Boolean = false,
    val hasPassword: Boolean = true,
    val passwordAllowed: Boolean = true,
    val hasPasskey: Boolean = false,
    val stepUpMinutes: Int = 180,
    val strongUntil: String? = null,
    val isResidentOnly: Boolean = false,
    val hasPortalUnit: Boolean = false,
    val gate: GateInfoDto? = null,
    val defaults: GateConfigDto? = null,
    val boardModels: List<BoardModelOptionDto> = emptyList(),
    val boardRevisions: List<String> = emptyList(),
    val holidayList: List<HolidayItemDto> = emptyList(),
    val branding: GateBrandingDto? = null,
    val hubOrigin: String? = null,
    val verifiedGateCount: Int = 0,
    val transports: TransportsInfo? = null,
    val isServerAdmin: Boolean = false,
    val pendingShareInviteCount: Int = 0
)

@Serializable
data class GatesReply(val gates: List<GateInfoDto> = emptyList())

@Serializable
data class OpenGateRequest(val phoneNumber: String)

@Serializable
data class ChangePasswordRequest(
    @SerialName("current") val currentPassword: String? = null,
    @SerialName("password") val newPassword: String
)

@Serializable
data class PasskeyRegistrationRequest(val name: String, val response: JsonElement)

@Serializable
data class PasswordResetRequest(val identifier: String)

@Serializable
data class InviteCheckRequest(val token: String)

@Serializable
data class InviteCheckResponse(
    val username: String,
    val email: String = "",
    val isResident: Boolean = false,
    val allowSocialLogin: Boolean = false
)

@Serializable
data class AcceptInviteRequest(val token: String, val password: String)

@Serializable
data class MessageResponse(val ok: Boolean = true, val message: String = "")

@Serializable
data class PasskeyAssertionRequest(val response: JsonElement)

@Serializable
data class StepUpResponse(val strongUntil: String = "")

@Serializable
data class SsoStartRequest(val provider: String, val native: Boolean = true)

@Serializable
data class SsoStartResponse(val url: String, val nativeVerifier: String? = null)

@Serializable
data class NativeSsoExchangeRequest(val code: String, val verifier: String)

@Serializable
data class SocialStartRequest(
    val provider: String,
    val invite: String? = null,
    val native: Boolean = true,
    val gateSlug: String? = null
)

@Serializable
data class SocialStartResponse(val url: String, val nativeVerifier: String? = null)

@Serializable
data class SocialNativeExchangeRequest(val code: String, val verifier: String)

@Serializable
data class SocialNativeExchangeResponse(
    val ok: Boolean = false,
    val sessionToken: String? = null,
    val authClass: String? = null,
    val error: String? = null
)

@Serializable
data class SocialGoogleNonceRequest(val provider: String)

@Serializable
data class SocialGoogleNonceResponse(val nonce: String, val provider: String = "", val clientId: String = "")

@Serializable
data class SocialGoogleIdTokenRequest(
    val provider: String,
    val idToken: String,
    val nonce: String,
    val invite: String? = null
)

@Serializable
data class SocialAccountsResponse(
    val enabled: Boolean = false,
    val providers: List<PublicSocialProviderInfo> = emptyList(),
    val identities: List<SocialIdentityInfo> = emptyList(),
    val canLink: Boolean = false,
    val lockReason: String? = null
)

@Serializable
data class SocialLinkStartRequest(val provider: String, val password: String? = null, val native: Boolean = true)

@Serializable
data class SocialUnlinkResponse(val identities: List<SocialIdentityInfo> = emptyList())

@Serializable
data class GoogleNonceRequest(val provider: String)

@Serializable
data class GoogleNonceResponse(val nonce: String, val clientId: String, val hostedDomain: String? = null)

@Serializable
data class GoogleIdTokenRequest(val provider: String, val idToken: String, val nonce: String)

@Serializable
data class AddGateRequest(
    val phoneNumber: String? = null,
    val masterCode: String,
    val dksUser: String? = null,
    val dksPassword: String? = null,
    val gateConfig: GateConfigDto = GateConfigDto(),
    val connType: String? = null,
    val systemFamily: String? = null,
    val boardModel: String? = null,
    val boardRevision: String? = null,
    val memPlus: String? = null,
    val dksPhone: String? = null,
    val dkCloudEnabled: Boolean? = null,
    val dkCloudEntrySystemId: String? = null,
    val netHost: String? = null,
    val netPort: Int? = null,
    val serialDevice: String? = null,
    val serialBaud: Int? = null,
    val bridgeDevice: String? = null,
    val bridgeClaimCode: String? = null,
    val bridgeName: String? = null
)

@Serializable
data class GateAddStatusReply(val job: JobDto? = null)

@Serializable
data class ResidentRowDto(
    val directoryCode: String,
    val name: String = "",
    val type: String = "Resident",
    val hidden: Boolean = false,
    val areaCode: String = "",
    val areaCodeIndex: Int? = null,
    val phone: String = "",
    val entryCode: String = "",
    val securityLevel: JsonPrimitive? = null,
    val elevatorRef: JsonPrimitive? = null,
    val floor: JsonPrimitive? = null,
    val cards: List<String> = emptyList(),
    val note: String? = null,
    val email: String? = null,
    val portalEnabled: Boolean? = null,
    val portalInvited: Boolean? = null,
    val portalUsername: String? = null,
    val slotIndex: Int? = null,
    val dirCodeByte: Int? = null,
    val deviceOnly: Boolean? = null,
    val devType: String? = null,
    val deviceNumber: String? = null,
    val timeZones: List<Int>? = null,
    val relayMode: String? = null
)

@Serializable
data class ConflictViewDto(val kind: String, val key: String, val label: String, val gate: String, val mine: String)

@Serializable
data class WorkingCopyCacheDto(
    val exists: Boolean = false,
    val edited: Boolean = false,
    val conflicts: List<ConflictViewDto> = emptyList(),
    val portalReconcilePending: Boolean = false,
    val nonBinaryPending: Boolean = false
)

@Serializable
data class ResidentsReply(
    val rows: List<ResidentRowDto> = emptyList(),
    val unassignedCards: List<String> = emptyList(),
    val dirDigits: Int = 3,
    val cache: WorkingCopyCacheDto = WorkingCopyCacheDto(),
    val pulled: String = "",
    val saved: String = "",
    val grantAccessDigit: String? = null,
    val systemFamily: String = GateSystemFamilies.SERIES30
)

@Serializable
data class TransactionRowDto(
    val ts: Long,
    val minute: String = "",
    val date: String = "",
    val time: String = "",
    val eventType: String = "",
    val number: String? = null,
    val lookup: String? = null,
    val name: String = "",
    val access: String = "",
    val relay: String = "",
    val apb: String = "",
    val directoryCode: String = "",
    val camera: Boolean = false,
    val raw: String = "",
    val source: String? = null,
    val txKey: String? = null,
    val reported: Boolean? = null,
    val emailSent: Boolean? = null
)

@Serializable
data class TransactionsPageDto(
    val updated: String = "",
    val rows: List<TransactionRowDto> = emptyList(),
    val next: Long? = null
)

@Serializable
data class DataReply(val transactions: TransactionsPageDto? = null)

@Serializable(with = JobErrorCodeSerializer::class)
enum class JobErrorCode {
    BOARD_CHANGED_OUT_OF_BAND,
    CLOUD_STATE_CONFLICT,
    CLOUD_PARTIAL_APPLY,
    CLOUD_TRANSMIT_UNKNOWN,
    UNKNOWN
}

object JobErrorCodeSerializer : KSerializer<JobErrorCode> {
    override val descriptor = PrimitiveSerialDescriptor("JobErrorCode", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): JobErrorCode = when (decoder.decodeString()) {
        "BOARD_CHANGED_OUT_OF_BAND" -> JobErrorCode.BOARD_CHANGED_OUT_OF_BAND
        "CLOUD_STATE_CONFLICT" -> JobErrorCode.CLOUD_STATE_CONFLICT
        "CLOUD_PARTIAL_APPLY" -> JobErrorCode.CLOUD_PARTIAL_APPLY
        "CLOUD_TRANSMIT_UNKNOWN" -> JobErrorCode.CLOUD_TRANSMIT_UNKNOWN
        else -> JobErrorCode.UNKNOWN
    }

    override fun serialize(encoder: Encoder, value: JobErrorCode) = encoder.encodeString(value.name)
}

@Serializable(with = CloudRecoveryActionSerializer::class)
enum class CloudRecoveryAction(val wireValue: String) {
    OVERWRITE("overwrite"),
    RETRY("retry"),
    REPAIR_IN_PORTAL("repair_in_portal"),
    CHECK_PULL("check_pull"),
    UNKNOWN("unknown")
}

object CloudRecoveryActionSerializer : KSerializer<CloudRecoveryAction> {
    override val descriptor = PrimitiveSerialDescriptor("CloudRecoveryAction", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): CloudRecoveryAction = when (decoder.decodeString()) {
        "overwrite" -> CloudRecoveryAction.OVERWRITE
        "retry" -> CloudRecoveryAction.RETRY
        "repair_in_portal" -> CloudRecoveryAction.REPAIR_IN_PORTAL
        "check_pull" -> CloudRecoveryAction.CHECK_PULL
        else -> CloudRecoveryAction.UNKNOWN
    }

    override fun serialize(encoder: Encoder, value: CloudRecoveryAction) = encoder.encodeString(value.wireValue)
}

@Serializable(with = JobSendResultSerializer::class)
enum class JobSendResult(val wireValue: String) {
    SENT("sent"),
    EARLIER_SEND_ARRIVED("earlierSendArrived"),
    EARLIER_SEND_ARRIVED_CHANGES_LEFT("earlierSendArrivedChangesLeft"),
    STOPPED_BEFORE_SEND("stoppedBeforeSend"),
    UNKNOWN("unknown")
}

object JobSendResultSerializer : KSerializer<JobSendResult> {
    override val descriptor = PrimitiveSerialDescriptor("JobSendResult", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): JobSendResult = when (decoder.decodeString()) {
        "sent" -> JobSendResult.SENT
        "earlierSendArrived" -> JobSendResult.EARLIER_SEND_ARRIVED
        "earlierSendArrivedChangesLeft" -> JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT
        "stoppedBeforeSend" -> JobSendResult.STOPPED_BEFORE_SEND
        else -> JobSendResult.UNKNOWN
    }

    override fun serialize(encoder: Encoder, value: JobSendResult) = encoder.encodeString(value.wireValue)
}

@Serializable
data class CloudConflictItemDto(
    val kind: String = "",
    val directoryCode: String? = null,
    val fields: List<String> = emptyList()
)

@Serializable
data class JobDto(
    val id: String? = null,
    val state: String = "idle",
    val what: String? = null,
    val phoneNumber: String? = null,
    val user: String? = null,
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val log: List<String> = emptyList(),
    val error: String? = null,
    val errorCode: JobErrorCode? = null,
    val recovery: CloudRecoveryAction? = null,
    val sendResult: JobSendResult? = null,
    val accountFenceUntil: String? = null,
    val conflicts: List<CloudConflictItemDto> = emptyList(),
    val adding: Boolean = false,
    val busyElsewhere: Boolean = false,
    val linkOffline: Boolean = false
)

@Serializable
data class JobEventPayload(val job: JobDto? = null)

@Serializable
data class GateEventPayload(
    val connType: String = "",
    val dkCloudEnabled: Boolean = false,
    val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED
)

@Serializable
data class RelayDto(val relay: Int, val code: String = "0", val state: String = "", val name: String = "")

@Serializable
data class PulseRelayRequest(val pulseSeconds: Int? = null)

@Serializable
data class PulseRelayReply(
    val ok: Boolean,
    val relay: Int,
    val pulseSeconds: Int,
    val alreadyOpen: Boolean = false,
    val releaseAt: String? = null
)

@Serializable
data class RelayTimerDto(
    val phone: String,
    val relay: Int,
    val releaseAt: String,
    val setBy: String = "",
    val createdAt: String = ""
)

@Serializable
data class RelayHoldDto(
    val phone: String,
    val relay: Int,
    val releaseAt: String? = null,
    val setBy: String = "",
    val createdAt: String = "",
    val attempts: Int = 0,
    val lastError: String? = null
)

@Serializable
data class RelayHoldsReply(val relayHolds: List<RelayHoldDto> = emptyList())

@Serializable
data class StartSendRequest(
    val confirm: Boolean = true,
    val forceOverwrite: Boolean? = null,
    val expectedDiffHash: String? = null
)

@Serializable
data class RelaysReply(
    val checkedAt: String = "",
    val relays: List<RelayDto> = emptyList(),
    val timers: List<RelayTimerDto> = emptyList()
)

@Serializable
data class SendFieldChangeDto(val field: String, val from: String = "", val to: String = "")

@Serializable
data class SendChangeDto(
    val key: String,
    val label: String,
    val change: String,
    val fields: List<SendFieldChangeDto> = emptyList()
)

@Serializable(with = SendBlockerSourceSerializer::class)
enum class SendBlockerSource(val wireValue: String) {
    BOARD_PROFILE("board_profile"),
    DK_CLOUD("dk_cloud"),
    UNKNOWN("unknown")
}

object SendBlockerSourceSerializer : KSerializer<SendBlockerSource> {
    override val descriptor = PrimitiveSerialDescriptor("SendBlockerSource", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): SendBlockerSource = when (decoder.decodeString()) {
        "board_profile" -> SendBlockerSource.BOARD_PROFILE
        "dk_cloud" -> SendBlockerSource.DK_CLOUD
        else -> SendBlockerSource.UNKNOWN
    }

    override fun serialize(encoder: Encoder, value: SendBlockerSource) = encoder.encodeString(value.wireValue)
}

@Serializable
data class SendBlockerDto(
    val source: SendBlockerSource = SendBlockerSource.UNKNOWN,
    val code: String = "",
    val change: SendChangeDto? = null,
    val message: String = ""
)

@Serializable
data class SendPreviewDto(
    val changedBlocks: Map<String, List<Int>> = emptyMap(),
    val residentCounts: List<Int> = emptyList(),
    val changes: List<SendChangeDto> = emptyList(),
    val sendBlockers: List<SendBlockerDto> = emptyList(),
    val bridgeUnsafeSection: String? = null,
    val diffHash: String? = null,
    val portalReconcilePending: Boolean = false,
    val nonBinaryPending: Boolean = false,
    val clockWarning: Boolean = false,
    val checkGateFirst: Boolean = false,
    val accountFenceUntil: String? = null,
    val notes: List<DormantNoteDto> = emptyList()
)

@Serializable
data class PortalGateDto(
    val phoneNumber: String,
    val siteName: String = "",
    val adminPhone: String = "",
    val grantAccessDigit: String = "9",
    val logoUrl: String? = null,
    val logoDarkUrl: String? = null,
    val bannerUrl: String? = null,
    val bannerDarkUrl: String? = null,
    val logoMode: String = "with_name",
    val connType: String,
    val systemFamily: String,
    val boardInfo: BoardInfoDto? = null,
    val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED
)

@Serializable
data class PortalUnitSummaryDto(val directoryCode: String, val name: String = "")

@Serializable
data class PortalCardDto(val number: String, val device: String = "Card")

@Serializable
data class PortalUnitDto(
    val directoryCode: String,
    val name: String = "",
    val phone: String = "",
    val entryCode: String = "",
    val hidden: Boolean = false,
    val cards: List<PortalCardDto> = emptyList(),
    val email: String = ""
)

@Serializable
data class BuzzRelayLabelDto(val relay: Int, val name: String)

@Serializable
data class PortalCapabilitiesDto(
    val enabled: Boolean = false,
    val buzzEnabled: Boolean = false,
    val buzzRelays: List<Int> = emptyList(),
    val pulseSeconds: Int = 4,
    val maxRerollsPerDay: Int = 2,
    val autoSendReroll: Boolean = false,
    val autoSendVisibility: Boolean = false,
    val showSnapshots: Boolean = false,
    val allowRequests: Boolean = true,
    val requirePasskeyForBuzz: Boolean = false,
    val buzzRelayLabels: List<BuzzRelayLabelDto> = emptyList(),
    val allBuzzRelayLabels: List<BuzzRelayLabelDto> = emptyList(),
    val hiddenRelays: List<Int> = emptyList()
)

@Serializable
data class PortalRerollStatusDto(
    val usedToday: Int = 0,
    val maxPerDay: Int = 1,
    val remainingToday: Int = 0,
    val pendingSend: Boolean = false,
    val nextScheduledSend: String? = null
)

@Serializable
data class PortalMeReply(
    val gate: PortalGateDto,
    val units: List<PortalUnitSummaryDto> = emptyList(),
    val unit: PortalUnitDto,
    val portal: PortalCapabilitiesDto,
    val reroll: PortalRerollStatusDto,
    val logoUrl: String? = null,
    val logoDarkUrl: String? = null,
    val bannerUrl: String? = null,
    val bannerDarkUrl: String? = null,
    val logoMode: String = "with_name"
) {
    val effectiveLogoUrl: String?
        get() = gate.logoUrl ?: logoUrl

    val effectiveLogoDarkUrl: String?
        get() = gate.logoDarkUrl ?: logoDarkUrl

    val effectiveBannerUrl: String?
        get() = gate.bannerUrl ?: bannerUrl

    val effectiveBannerDarkUrl: String?
        get() = gate.bannerDarkUrl ?: bannerDarkUrl

    val effectiveLogoMode: String
        get() = when {
            gate.logoUrl != null ||
                gate.logoDarkUrl != null ||
                gate.bannerUrl != null ||
                gate.bannerDarkUrl != null -> gate.logoMode

            logoUrl != null ||
                logoDarkUrl != null ||
                bannerUrl != null ||
                bannerDarkUrl != null -> logoMode

            gate.logoMode != "with_name" -> gate.logoMode

            else -> logoMode
        }
}

typealias PortalMeResponse = PortalMeReply

@Serializable
data class PortalStatusReply(
    val available: Boolean = true,
    val busyReason: String? = null,
    val percent: Int? = null,
    val phase: String? = null,
    val cooldownSeconds: Int = 0,
    val liveRelaysSupported: Boolean = false
)

@Serializable
data class PortalActivityReply(val rows: List<TransactionRowDto> = emptyList(), val showSnapshots: Boolean = false)

@Serializable
data class BuzzRequest(val relay: Int, val code: String? = null)

@Serializable
data class BuzzResponse(val ok: Boolean = true, val alreadyOpen: Boolean = false, val cooldownSeconds: Int)

@Serializable
data class PortalCodeRequest(val code: String? = null)

@Serializable
data class PortalRerollResponse(
    val entryCode: String,
    val syncedToGate: JsonElement? = null,
    val nextScheduledSend: String? = null,
    val remainingToday: Int = 0
)

@Serializable
data class PortalVisibilityRequest(val hidden: Boolean, val code: String? = null)

@Serializable
data class PortalVisibilityReply(
    val ok: Boolean = true,
    val hidden: Boolean = false,
    val syncedToGate: JsonElement? = null,
    val nextScheduledSend: String? = null
)

@Serializable
data class PortalReportRequest(
    val txSource: String = "gate",
    val txKey: String,
    val note: String = "",
    val code: String? = null
)

@Serializable
data class ResidentRequestDto(
    val id: Long,
    val phone: String = "",
    val directoryCode: String = "",
    val residentName: String? = null,
    val username: String = "",
    val kind: String = "other",
    val note: String = "",
    val status: String = "pending",
    val createdAt: String = "",
    val reviewedBy: String? = null,
    val reviewedAt: String? = null,
    val reviewNote: String? = null
)

@Serializable
data class PortalRequestsReply(val requests: List<ResidentRequestDto> = emptyList())

@Serializable
data class CreateResidentRequestBody(
    val kind: String,
    val payload: Map<String, JsonPrimitive> = emptyMap(),
    val note: String = "",
    val code: String? = null
)

@Serializable
data class ConflictDecisionRequest(val kind: String, val key: String, val choice: String)

@Serializable
data class ConfirmRequest(val confirm: Boolean = true)

@Serializable
data class DeviceRangeDto(val name: String = "", val from: String = "", val to: String = "")

@Serializable
data class ResidentPortalPrefsDto(
    val enabled: Boolean = false,
    val buzzEnabled: Boolean = false,
    val buzzRelays: List<Int>? = null,
    val pulseSeconds: Int = 4,
    val maxRerollsPerDay: Int = 2,
    val autoSendReroll: Boolean = false,
    val autoSendVisibility: Boolean = false,
    val showSnapshots: Boolean = false,
    val allowRequests: Boolean = true,
    val requirePasskeyForBuzz: Boolean = false,
    val allowSocialLogin: Boolean = true
)

typealias ResidentPortalPrefs = ResidentPortalPrefsDto

@Serializable
data class GateTrackerDto(val enabled: Boolean = false, val tracker1: Boolean = false, val tracker2: Boolean = false)

@Serializable
data class GateFeaturesDto(val floors: Boolean = true, val elevators: Boolean = true)

@Serializable
data class GatePrefsDto(
    val relayLabels: Map<String, String> = emptyMap(),
    val deviceAssociation: List<DeviceRangeDto> = emptyList(),
    val gateConfig: GateConfigDto? = null,
    val tracker: GateTrackerDto? = null,
    val adminPhone: String = "",
    val requireStrongAdmin: Boolean = false,
    val residentPortal: ResidentPortalPrefsDto? = null,
    val alerts: GateAlertSettings? = null,
    val features: GateFeaturesDto? = null,
    val revision: String? = null,
    val notes: List<DormantNoteDto> = emptyList()
)

typealias GatePrefs = GatePrefsDto

// All-nullable patch DTOs for ApiClientFactory.patchJson (encodeDefaults = false) so explicit
// false/0/empty mutations are preserved while omitted fields stay null and are skipped on the wire.
@Serializable
data class ResidentPortalPrefsPatchDto(
    val enabled: Boolean? = null,
    val buzzEnabled: Boolean? = null,
    val buzzRelays: List<Int>? = null,
    val pulseSeconds: Int? = null,
    val maxRerollsPerDay: Int? = null,
    val autoSendReroll: Boolean? = null,
    val autoSendVisibility: Boolean? = null,
    val showSnapshots: Boolean? = null,
    val allowRequests: Boolean? = null,
    val requirePasskeyForBuzz: Boolean? = null,
    val allowSocialLogin: Boolean? = null
)

@Serializable
data class GateConfigPatchDto(
    val siteName: String? = null,
    val memorySize: String? = null,
    val areaCodes: String? = null,
    val antiPassBack: String? = null,
    val interface1816: String? = null
)

@Serializable
data class RepeatedDeniedRulePatchDto(
    val enabled: Boolean? = null,
    val threshold: Int? = null,
    val windowMinutes: Int? = null
)

@Serializable
data class GateAlertSettingsPatchDto(
    val extraRecipients: List<AlertExtraRecipient>? = null,
    val repeatedDenied: RepeatedDeniedRulePatchDto? = null
)

@Serializable
data class GateTrackerPatchDto(
    val enabled: Boolean? = null,
    val tracker1: Boolean? = null,
    val tracker2: Boolean? = null
)

@Serializable
data class GateFeaturesPatchDto(val floors: Boolean? = null, val elevators: Boolean? = null)

@Serializable
data class GatePrefsPatchDto(
    val relayLabels: Map<String, String>? = null,
    val gateConfig: GateConfigPatchDto? = null,
    val tracker: GateTrackerPatchDto? = null,
    val features: GateFeaturesPatchDto? = null,
    val adminPhone: String? = null,
    val requireStrongAdmin: Boolean? = null,
    val residentPortal: ResidentPortalPrefsPatchDto? = null,
    val alerts: GateAlertSettingsPatchDto? = null,
    val expectedRevision: String? = null
)

@Serializable
data class CameraChannelDto(val channel: Int, val name: String = "", val relays: List<Int> = emptyList())

@Serializable
data class CameraSettingsDto(
    val enabled: Boolean = true,
    val serial: String = "",
    val username: String = "",
    val mode: String = "snapshots",
    val clockOffset: Int = 0,
    val frames: Int = 3,
    val framesAfter: Int = 0,
    val clipTries: Int = 2,
    val events: String = "access",
    val backfillHours: Int = 24,
    val keepDays: Int = 0,
    val channels: List<CameraChannelDto> = emptyList()
)

@Serializable
data class CameraSettingsReply(val settings: CameraSettingsDto? = null)

@Serializable
data class CameraTestChannelDto(
    val channel: Int,
    val name: String = "",
    val file: String? = null,
    val error: String? = null
)

@Serializable
data class CameraTestReply(val channels: List<CameraTestChannelDto> = emptyList())

@Serializable
data class DeleteSnapshotsReply(val files: Int = 0, val minutes: Int = 0)

@Serializable
data class SnapshotMinuteDto(
    val status: String = "",
    val files: List<String> = emptyList(),
    val error: String? = null,
    val at: String = ""
)

@Serializable
data class SnapshotProgressDto(
    val minutes: Int = 0,
    val minutesDone: Int = 0,
    val frames: Int = 0,
    val framesDone: Int = 0,
    val current: String? = null
)

@Serializable
data class SnapshotRunDto(
    val state: String = "done",
    val minute: String? = null,
    val error: String? = null,
    val stopping: Boolean = false,
    val progress: SnapshotProgressDto? = null
)

@Serializable
data class SnapshotsReply(val snapshots: Map<String, SnapshotMinuteDto> = emptyMap(), val run: SnapshotRunDto? = null)

@Serializable
data class SnapshotRunRequest(val minute: String? = null)

@Serializable
data class ResidentNoteRequest(val note: String)

@Serializable
data class PullArchiveEntryDto(
    val id: Long,
    val pulledAt: String = "",
    val actor: String = "",
    val residentsCount: Int = 0,
    val cardsCount: Int = 0
)

@Serializable
data class PullArchiveReply(val pulls: List<PullArchiveEntryDto> = emptyList())

@Serializable
data class PullArchiveDiffReply(val pull: PullArchiveEntryDto, val changes: List<SendChangeDto> = emptyList())

@Serializable
data class DormantEntryDto(
    val directoryCode: String,
    val name: String = "",
    val type: String = "Resident",
    val entryCode: String = "",
    val cards: List<String> = emptyList(),
    val lastSeen: String? = null,
    val totalEvents: Int = 0
)

@Serializable
data class DormantCardEntryDto(
    val cardNumber: String = "",
    val directoryCode: String = "",
    val name: String = "",
    val type: String = "",
    val lastSeen: String? = null,
    val totalEvents: Int = 0
)

@Serializable
data class DormantCodeEntryDto(
    val entryCode: String = "",
    val directoryCode: String = "",
    val name: String = "",
    val type: String = "",
    val lastSeen: String? = null,
    val totalEvents: Int = 0
)

@Serializable
data class UnknownCardDto(
    val cardNumber: String,
    val uses: Int = 0,
    val admits: Int = 0,
    val denies: Int = 0,
    val lastSeen: String = "",
    val lastMinute: String? = null,
    val hasSnapshot: Boolean = false
)

@Serializable
data class EntryCodeUsageDto(
    val entryCode: String,
    val directoryCode: String = "",
    val name: String = "",
    val uses: Int = 0,
    val distinctDays: Int = 0,
    val offHoursUses: Int = 0,
    val flagged: Boolean = false
)

@Serializable
data class AuditTrafficDayDto(val date: String, val admits: Int, val denies: Int)

@Serializable
data class AuditTrafficDto(
    val totalEvents: Int = 0,
    val admits: Int = 0,
    val denies: Int = 0,
    val holds: Int = 0,
    val openCycles: Int = 0,
    val byHour: List<Int> = emptyList(),
    val byDay: List<AuditTrafficDayDto> = emptyList()
)

@Serializable
data class AccessAuditReply(
    val days: Int = 90,
    val dormant: List<DormantEntryDto> = emptyList(),
    val dormantCards: List<DormantCardEntryDto> = emptyList(),
    val dormantCodes: List<DormantCodeEntryDto> = emptyList(),
    val unknownCards: List<UnknownCardDto> = emptyList(),
    val entryCodes: List<EntryCodeUsageDto> = emptyList(),
    val traffic: AuditTrafficDto? = null
)

@Serializable
data class ScheduleInputDto(
    val days: List<Int>,
    val time: String,
    val actions: List<String>,
    val enabled: Boolean = true
)

@Serializable
data class ScheduleDto(
    val id: String,
    val days: List<Int> = emptyList(),
    val time: String = "",
    val actions: List<String> = emptyList(),
    val enabled: Boolean = true,
    val user: String = "",
    val lastRun: String? = null,
    val lastResult: String? = null,
    val lastError: String? = null,
    val nextRun: String? = null,
    val queued: Boolean = false
)

@Serializable
data class SchedulesReply(val schedules: List<ScheduleDto> = emptyList())

@Serializable
data class GateLoginDto(
    val dksUser: String = "",
    val dksPasswordSet: Boolean = false,
    val connType: String,
    val systemFamily: String,
    val boardInfo: BoardInfoDto? = null,
    val boardModel: String? = null,
    val boardRevision: String? = null,
    val memPlus: String? = null,
    val profileCheck: ProfileCheckDto? = null,
    val relayHolds: List<RelayHoldDto> = emptyList(),
    val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    val dksPhone: String? = null,
    val dkCloudEnabled: Boolean = false,
    val dkCloudEntrySystemId: String? = null,
    val netHost: String? = null,
    val netPort: Int? = null,
    val serialDevice: String? = null,
    val serialBaud: Int? = null,
    val bridge: BridgeDeviceInfo? = null,
    val revision: String? = null
)

@Serializable
data class GateLoginUpdateRequest(
    val dksUser: String? = null,
    val dksPassword: String? = null,
    val masterCode: String? = null,
    val connType: String? = null,
    val boardModel: String? = null,
    val boardRevision: String? = null,
    val memPlus: String? = null,
    val dksPhone: String? = null,
    val dkCloudEnabled: Boolean? = null,
    val dkCloudEntrySystemId: String? = null,
    val netHost: String? = null,
    val netPort: Int? = null,
    val serialDevice: String? = null,
    val serialBaud: Int? = null,
    val bridgeDevice: String? = null,
    val expectedRevision: String? = null
)

@Serializable
data class DkCloudDiscoverAddRequest(
    val dksUser: String,
    val dksPassword: String,
    val phoneNumber: String? = null,
    val masterCode: String? = null
)

@Serializable
data class DkCloudDiscoverEditRequest(val dksUser: String? = null, val dksPassword: String? = null)

@Serializable
data class DkCloudDiscoverSystemDto(
    val id: String,
    val name: String,
    val systemPhone: String,
    val permission: String,
    val status: String,
    val matched: Boolean = false
)

@Serializable
data class DkCloudDiscoverReply(val systems: List<DkCloudDiscoverSystemDto> = emptyList())

@Serializable
data class GateUsersReply(val users: List<GateUserDto> = emptyList())

@Serializable
data class ShareGateRequest(val username: String, val role: String)

@Serializable
data class GateShareInvite(
    val id: String,
    val phone: String,
    val targetUsername: String,
    val role: String,
    val portalCode: String? = null,
    val invitedBy: String,
    val invitedByKind: String,
    val status: String,
    val createdAt: String,
    val expiresAt: String,
    val respondedAt: String? = null
)

@Serializable
data class ShareGateReply(
    val users: List<GateUserDto> = emptyList(),
    val invited: Boolean = false,
    val shareInvite: GateShareInvite? = null
)

@Serializable
data class ShareInvitesReply(val invites: List<GateShareInvite> = emptyList())

@Serializable
data class ShareInviteReply(val shareInvite: GateShareInvite)

@Serializable
data class CreateGateUserRequest(
    val username: String,
    val role: String = "readonly",
    val email: String? = null,
    val password: String? = null
)

@Serializable
data class CreateGateUserReply(val users: List<GateUserDto> = emptyList(), val invited: Boolean = false)

@Serializable
data class BulkResidentsRequest(val action: String, val codes: List<String>, val securityLevel: Int? = null)

@Serializable
data class BulkResidentsReply(val updated: Int = 0, val deleted: Int = 0, val count: Int = 0)

@Serializable
data class UpdateGateUserRequest(
    val role: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val ssoMode: String? = null,
    val ssoProviderId: String? = null
)

@Serializable
data class UpdateGateUserReply(
    val users: List<GateUserDto> = emptyList(),
    val warning: String? = null,
    val invited: Boolean = false,
    val shareInvite: GateShareInvite? = null
)

@Serializable
data class ForcePasswordResetRequest(val password: String? = null)

@Serializable
data class ForcePasswordResetReply(
    val users: List<GateUserDto> = emptyList(),
    val resetEmailSent: Boolean = false,
    val sessionsRevoked: Int = 0,
    val warning: String? = null
)

@Serializable
data class ClearUserMfaReply(
    val users: List<GateUserDto> = emptyList(),
    val passkeysRemoved: Int = 0,
    val biometricKeysRemoved: Int = 0
)

@Serializable
data class RemoveGateUserReply(
    val users: List<GateUserDto> = emptyList(),
    val portalDeactivated: Boolean = false,
    val userDeleted: Boolean = false
)

@Serializable
data class ApiKeyInfoDto(
    val id: String,
    val name: String,
    val role: String = "readonly",
    val scopes: List<String>? = null,
    val createdBy: String = "",
    val createdAt: String = "",
    val expiresAt: String? = null,
    val lastUsedAt: String? = null
)

@Serializable
data class ApiKeysReply(val apiKeys: List<ApiKeyInfoDto> = emptyList())

@Serializable
data class CreateApiKeyRequest(
    val name: String,
    val role: String,
    val expiresDays: Int = 0,
    val scopes: List<String>? = null
)

@Serializable
data class CreateApiKeyResponse(val key: String, val apiKey: ApiKeyInfoDto)

@Serializable
data class WebhookInfoDto(
    val id: String,
    val name: String,
    val url: String,
    val events: List<String> = emptyList(),
    val enabled: Boolean = true,
    val createdBy: String = "",
    val createdAt: String = ""
)

@Serializable
data class WebhooksReply(
    val webhooks: List<WebhookInfoDto> = emptyList(),
    val availableEvents: List<String> = emptyList()
)

@Serializable
data class CreateWebhookRequest(
    val name: String,
    val url: String,
    val events: List<String>,
    val enabled: Boolean = true
)

@Serializable
data class LoginAuditEntryDto(
    val id: Long,
    val username: String? = null,
    val identifier: String = "",
    val role: String? = null,
    val method: String = "",
    val outcome: String = "",
    val reason: String? = null,
    val ip: String = "",
    val createdAt: String = ""
)

@Serializable
data class LoginAuditReply(val entries: List<LoginAuditEntryDto> = emptyList())

@Serializable
data class SuspiciousReportDto(
    val id: Long,
    val directoryCode: String = "",
    val residentName: String? = null,
    val username: String = "",
    val txSummary: String = "",
    val note: String = "",
    val status: String = "open",
    val createdAt: String = "",
    val reviewNote: String? = null
)

@Serializable
data class SuspiciousReportsReply(val reports: List<SuspiciousReportDto> = emptyList())

@Serializable
data class ResolveReportRequest(val reviewNote: String = "")

@Serializable
data class ReviewResidentRequestBody(val decision: String, val apply: Boolean = false, val reviewNote: String = "")

@Serializable
data class LinkedUnitPhoneDto(val gatePhone: String = "", val directoryCode: String = "", val phone: String = "")

@Serializable
data class GatePhoneSyncDto(val updatedUnits: List<String> = emptyList(), val nextScheduledSend: String? = null)

@Serializable
data class PortalRelayOptionDto(val relay: Int, val name: String = "", val hidden: Boolean = false)

@Serializable
data class PortalGateRelaysDto(
    val phone: String = "",
    val siteName: String = "",
    val systemFamily: String = GateSystemFamilies.SERIES30,
    val connType: String = GateConnTypes.DEFAULT,
    val relays: List<PortalRelayOptionDto> = emptyList()
)

@Serializable
data class MeProfileDto(
    val username: String = "",
    val email: String = "",
    val pendingEmail: String = "",
    val phone: String = "",
    val dark: Boolean = false,
    val notifyAccess: Boolean = true,
    val notifyAlerts: Boolean = true,
    val alertPrefs: Map<String, AlertChannelPref>? = null,
    val hiddenRelays: Map<String, List<Int>> = emptyMap(),
    val portalRelays: List<PortalGateRelaysDto> = emptyList(),
    val warning: String? = null,
    val linkedUnits: List<LinkedUnitPhoneDto> = emptyList(),
    val gatePhoneSync: GatePhoneSyncDto? = null,
    val isServerAdmin: Boolean = false,
    val pendingShareInviteCount: Int = 0
)

@Serializable
data class DeleteAccountRequest(val confirm: Boolean = true)

@Serializable
data class DeleteAccountReply(val deleted: Boolean = false)

typealias MeReply = MeProfileDto

@Serializable
data class PasskeyInfoDto(
    val id: String,
    val name: String,
    val site: String = "",
    val synced: Boolean = false,
    val createdAt: String = "",
    val lastUsedAt: String? = null
)

@Serializable
data class PasskeysReply(val passkeys: List<PasskeyInfoDto> = emptyList())

@Serializable
data class SettingsSaveReply(val changedBlocks: List<Int> = emptyList(), val revision: String? = null)

@Serializable
data class InstructionsPdfRequest(
    val residentName: String? = null,
    val directoryCode: String? = null,
    val entryCode: String? = null,
    val code: String? = null,
    val adminPhone: String? = null
)

@Serializable
data class PullRequest(val what: String)

@Serializable
data class HistoryDetailDto(
    val key: String = "",
    val label: String = "",
    val change: String = "",
    val fields: List<SendFieldChangeDto> = emptyList()
)

@Serializable
data class HistoryRevertedByDto(val id: String = "", val user: String = "", val time: String = "")

@Serializable
data class HistoryEventDto(
    val id: String,
    val time: String,
    val user: String = "",
    val action: String = "",
    val summary: String = "",
    val result: String? = null,
    val error: String? = null,
    val details: List<HistoryDetailDto> = emptyList(),
    val revertible: Boolean = false,
    val revertedBy: HistoryRevertedByDto? = null,
    val notes: List<DormantNoteDto> = emptyList()
)

@Serializable
data class GateUserDto(
    val username: String,
    val email: String = "",
    val pendingEmail: String = "",
    val phone: String = "",
    val invited: Boolean = false,
    val role: String = "readonly",
    val grantedBy: String = "",
    val grantedAt: String = "",
    val lastSignIn: String? = null,
    val ssoProviders: List<String> = emptyList(),
    val ssoProviderId: String? = null,
    val ssoMode: String = "off",
    val passkeyCount: Int = 0,
    val biometricKeyCount: Int = 0,
    val portalUnits: List<String> = emptyList()
)

@Serializable
data class HistoryReply(val events: List<HistoryEventDto> = emptyList(), val users: List<GateUserDto> = emptyList())

@Serializable
data class SettingDormancyDto(
    val code: String,
    val extent: String = "whole",
    val controlledBy: String,
    val reason: String,
    val storedValue: String? = null,
    val dormantRelays: List<Int> = emptyList()
)

@Serializable
data class DormantNoteDto(
    val scope: String,
    val code: String,
    val key: String,
    val label: String,
    val message: String,
    val keys: List<String> = emptyList()
)

@Serializable
data class GateSettingOptionDto(val value: String, val label: String)

@Serializable
data class GateSettingRowDto(
    val key: String,
    val group: String,
    val name: String,
    val offset: Int,
    val size: Int,
    val value: String,
    val gate: String,
    val editable: Boolean,
    val secret: Boolean = false,
    val note: String? = null,
    val maxLength: Int? = null,
    val kind: String? = null,
    val min: Int? = null,
    val max: Int? = null,
    val options: List<GateSettingOptionDto>? = null,
    val minFwRev: Int? = null,
    val maxFwRev: Int? = null,
    val help: String? = null,
    val requires: String? = null,
    val dormant: SettingDormancyDto? = null
)

@Serializable
data class SuggestCodeReply(val code: String, val codes: List<String> = emptyList(), val digits: Int = 4)

@Serializable
data class SettingsReply(
    val pulled: String = "",
    val saved: String = "",
    val fields: List<GateSettingRowDto> = emptyList(),
    val boardInfo: BoardInfoDto? = null,
    val systemFamily: String? = null,
    val openableRelays: List<Int>? = null,
    val revision: String? = null,
    val notes: List<DormantNoteDto> = emptyList()
)

@Serializable
data class StepUpPasswordRequest(val password: String)

@Serializable
data class StepUpBiometricSignedRequest(val biometricKeyId: String, val challenge: String, val signature: String)

@Serializable
data class BiometricChallengeRequest(val keyId: String)

@Serializable
data class BiometricChallengeResponse(val challenge: String = "", val keyId: String = "")

@Serializable
data class RegisterBiometricKeyRequest(
    val keyId: String,
    val publicKeySpki: String,
    val label: String,
    val password: String? = null
)

@Serializable
data class BiometricKeyInfoDto(
    val id: String = "",
    val keyId: String = "",
    val label: String = "",
    val createdAt: String = "",
    val lastUsedAt: String? = null
)

@Serializable
data class BiometricKeysReply(val keys: List<BiometricKeyInfoDto> = emptyList())

@Serializable
data class AiClientRelayItemDto(val relay: Int, val name: String = "")

@Serializable
data class AiClientGateRelaysDto(
    val phone: String = "",
    val siteName: String = "",
    val relays: List<AiClientRelayItemDto> = emptyList()
)

@Serializable
data class AiClientSessionDto(
    val id: String,
    val clientName: String = "",
    val clientType: String = "mcp",
    val scopes: List<String> = emptyList(),
    val allowActivity: Boolean = false,
    val createdAt: String = "",
    val lastSeen: String = "",
    val relaySummary: List<AiClientGateRelaysDto> = emptyList()
)

@Serializable
data class AiClientsReply(val clients: List<AiClientSessionDto> = emptyList())

@Serializable
data class FcmTokenInfoDto(
    val id: String,
    val label: String = "Android",
    val createdAt: String = "",
    val lastUsedAt: String? = null
)

@Serializable
data class FcmTokensReply(val enabled: Boolean = false, val tokens: List<FcmTokenInfoDto> = emptyList())

@Serializable
data class RegisterFcmRequest(val token: String, val label: String? = null)

@Serializable
data class UnregisterFcmRequest(val token: String? = null, val id: String? = null)

@Serializable
data class WebPushSubDto(
    val id: String,
    val label: String = "Browser",
    val createdAt: String = "",
    val lastUsedAt: String? = null
)

@Serializable
data class WebPushReply(val publicKey: String = "", val subscriptions: List<WebPushSubDto> = emptyList())

@Serializable
data class TestPushReply(val sent: Int = 0, val failed: Int = 0, val removed: Int = 0)

@Serializable
data class PendingPasskeyApprovalDto(
    val id: String,
    val deviceLabel: String = "",
    val ip: String = "",
    val createdAt: String = "",
    val expiresAt: String = "",
    val choices: List<Int> = emptyList(),
    val challenge: String = ""
)

@Serializable
data class PendingPasskeyApprovalsReply(val requests: List<PendingPasskeyApprovalDto> = emptyList())

@Serializable
data class RespondPasskeyApprovalRequest(
    val decision: String,
    val pickedNumber: Int? = null,
    val biometricKeyId: String? = null,
    val signature: String? = null
)

@Serializable
data class SsoIdentityDto(
    val provider: String,
    val providerName: String = "",
    val subject: String,
    val email: String = "",
    val linkedAt: String = "",
    val lastUsedAt: String? = null
)

@Serializable
data class SsoIdentitiesReply(val identities: List<SsoIdentityDto> = emptyList())

@Serializable
data class PasskeyApprovalCodeReply(val code: String, val expiresIn: Int = 300, val expiresAt: String? = null)

// --- Customizable Email & Push Alerts ---

data class AlertCategoryMeta(val key: String, val label: String, val description: String)

val ALERT_CATEGORY_META: List<AlertCategoryMeta> = listOf(
    AlertCategoryMeta(
        key = "gateFailures",
        label = "Gate & schedule failures",
        description = "Failed pulls, sends, or scheduled transfers"
    ),
    AlertCategoryMeta(
        key = "suspiciousReports",
        label = "Suspicious activity reports",
        description = "Resident-flagged gate activity"
    ),
    AlertCategoryMeta(
        key = "residentRequests",
        label = "Resident requests",
        description = "New self-service requests awaiting review"
    ),
    AlertCategoryMeta(
        key = "residentChanges",
        label = "Resident self-service changes",
        description = "Code rerolls, directory visibility, or phone updates"
    ),
    AlertCategoryMeta(
        key = "repeatedDenied",
        label = "Repeated denied entry codes",
        description = "Multiple denied keypad codes within the rule window"
    ),
    AlertCategoryMeta(
        key = "adminAudit",
        label = "Admin audit changes",
        description = "Gate settings, users, API keys, or webhook edits"
    )
)

@Serializable
data class AlertChannelPref(val email: Boolean = true, val push: Boolean = true)

fun resolveAlertPrefs(
    alertPrefs: Map<String, AlertChannelPref>?,
    notifyAlertsFallback: Boolean = true
): Map<String, AlertChannelPref> = ALERT_CATEGORY_META.associate { meta ->
    meta.key to
        (alertPrefs?.get(meta.key) ?: AlertChannelPref(email = notifyAlertsFallback, push = notifyAlertsFallback))
}

@Serializable
data class UpdateMeRequest(val alertPrefs: Map<String, AlertChannelPref>? = null)

@Serializable
data class AlertExtraRecipient(val email: String, val label: String? = null, val categories: List<String> = emptyList())

@Serializable
data class RepeatedDeniedRule(val enabled: Boolean = true, val threshold: Int = 3, val windowMinutes: Int = 10)

@Serializable
data class GateAlertSettings(
    val extraRecipients: List<AlertExtraRecipient> = emptyList(),
    val repeatedDenied: RepeatedDeniedRule = RepeatedDeniedRule()
)

@Serializable
data class OutboxEmailInfo(
    val id: Long,
    val to: String,
    val subject: String,
    val kind: String,
    val category: String? = null,
    val status: String,
    val attempts: Int = 0,
    val error: String? = null,
    val createdAt: String,
    val sentAt: String? = null
)

@Serializable
data class GateEmailsReply(val emailEnabled: Boolean = true, val emails: List<OutboxEmailInfo> = emptyList())

@Serializable
data class TestAlertRequest(val category: String = "gateFailures")

@Serializable
data class TestAlertReply(val ok: Boolean = true, val emailed: Int = 0, val pushed: Int = 0)

// --- Per-Gate OAuth / OIDC SSO (Staff/Admin Only) ---

@Serializable
data class GateSsoRoleMapDto(val claim: String? = null, val map: Map<String, String> = emptyMap())

@Serializable
data class GateSsoProviderDto(
    val id: String,
    val name: String = "",
    val issuer: String = "",
    val clientId: String = "",
    val hasClientSecret: Boolean = false,
    val redirectUri: String = "",
    val redirectUris: List<String> = emptyList(),
    val allowedDomains: List<String> = emptyList(),
    val autoCreate: Boolean = false,
    val roleMap: GateSsoRoleMapDto? = null,
    val strongAcrs: List<String> = emptyList(),
    val maxAgeHours: Int = 0,
    val passwords: Boolean = true,
    val defaultForNew: Boolean = false,
    val showOnLogin: Boolean = false,
    val nativeGoogle: Boolean = false,
    val enabled: Boolean = true,
    val testedAt: String? = null,
    val createdAt: String = "",
    val updatedAt: String = ""
)

@Serializable
data class GateSsoListReply(val providers: List<GateSsoProviderDto> = emptyList(), val callbackBaseUrl: String = "")

@Serializable
data class GateSsoProviderReply(val provider: GateSsoProviderDto)

@Serializable
data class GateSsoWriteRequest(
    val name: String,
    val issuer: String,
    val clientId: String,
    val clientSecret: String? = null,
    val allowedDomains: List<String> = emptyList(),
    val autoCreate: Boolean = false,
    val roleMap: GateSsoRoleMapDto? = null,
    val strongAcrs: List<String> = emptyList(),
    val maxAgeHours: Int = 0,
    val passwords: Boolean = true,
    val defaultForNew: Boolean = false,
    val showOnLogin: Boolean = false,
    val nativeGoogle: Boolean = false,
    val enabled: Boolean = true
)

typealias GateSsoCreateRequest = GateSsoWriteRequest
typealias GateSsoUpdateRequest = GateSsoWriteRequest

@Serializable
data class GateSsoTestReply(
    val ok: Boolean = false,
    val issuerMatch: Boolean = false,
    val issuer: String? = null,
    val authorizationEndpoint: String? = null,
    val tokenEndpoint: String? = null,
    val jwksCount: Int = 0,
    val testedAt: String? = null,
    val error: String? = null
)

@Serializable
data class GateSsoApplyAllRequest(val ssoMode: String)

@Serializable
data class GateSsoApplyAllReply(
    val ok: Boolean = true,
    val updatedCount: Int = 0,
    val users: List<GateUserDto> = emptyList()
)

// --- Per-Gate Custom Domains (Admin Only) ---

@Serializable
data class GateDomainRecordDto(
    val domain: String = "",
    val status: String = "pending",
    val recordType: String? = null,
    val verifiedAt: String? = null,
    val lastCheckedAt: String? = null,
    val lastError: String? = null
)

@Serializable
data class GateDomainExpectedDto(
    val cnameTarget: String = "",
    val aTargets: List<String> = emptyList(),
    val txtName: String? = null,
    val txtValue: String? = null,
    val requireTxt: Boolean = true
)

@Serializable
data class GateDomainReply(
    val enabled: Boolean = false,
    val domain: GateDomainRecordDto? = null,
    val expected: GateDomainExpectedDto = GateDomainExpectedDto(),
    val hubOrigin: String? = null,
    val verifiedGateCount: Int = 0
)

@Serializable
data class GateDomainWriteRequest(val domain: String)

@Serializable
data class GateDomainVerifyReply(
    val ok: Boolean = false,
    val error: String? = null,
    val enabled: Boolean = false,
    val domain: GateDomainRecordDto? = null,
    val expected: GateDomainExpectedDto = GateDomainExpectedDto(),
    val hubOrigin: String? = null,
    val verifiedGateCount: Int? = null
)

// --- Per-Gate Outbound Email / Custom SMTP (Admin Only) ---

@Serializable
data class GateSmtpPublicInfo(
    val host: String = "",
    val port: Int = 587,
    val security: String = "starttls",
    val username: String = "",
    val hasPassword: Boolean = false,
    val fromAddress: String = ""
)

@Serializable
data class GateEmailSettingsReply(
    val mode: String = "default",
    val fromName: String? = null,
    val replyTo: String? = null,
    val smtp: GateSmtpPublicInfo? = null,
    val testedAt: String? = null,
    val updatedBy: String? = null,
    val updatedAt: String? = null,
    val platformEmailEnabled: Boolean = false,
    val platformFromAddress: String? = null,
    val notes: List<DormantNoteDto> = emptyList()
)

@Serializable
data class GateSmtpWriteRequest(
    val host: String = "",
    val port: Int = 587,
    val security: String = "starttls",
    val username: String = "",
    val password: String? = null,
    val fromAddress: String = ""
)

@Serializable
data class UpdateGateEmailRequest(
    val mode: String = "default",
    val fromName: String = "",
    val replyTo: String = "",
    val smtp: GateSmtpWriteRequest? = null
)

@Serializable
data class DeleteGateEmailReply(val ok: Boolean = true, val email: GateEmailSettingsReply? = null)

@Serializable
data class GateEmailTestReply(
    val ok: Boolean = false,
    val mode: String = "default",
    val sentTo: String? = null,
    val testedAt: String? = null,
    val error: String? = null
)

// --- Gate-Owned Serial Bridges (`api/web/routes/bridges.ts`, `web-ui/src/types.ts`) ---

object BridgeBoardVariants {
    const val P4_ETH = "p4-eth"
    const val P4_WIFI6 = "p4-wifi6"
    const val P4_NANO = "p4-nano"

    fun isWireless(variant: String?): Boolean = variant == P4_WIFI6 || variant == P4_NANO
}

@Serializable
data class StickUpdateState(
    val state: String = "",
    val image: String? = null,
    val stickPresent: Boolean = false,
    val blocksDone: Int = 0,
    val blocks: Int = 0,
    val result: String? = null,
    val block: Int? = null,
    val finalLine: String? = null,
    val statusSeen: List<Int>? = null,
    val inUpdateMode: Boolean? = null
)

@Serializable
data class BridgeDeviceInfo(
    val id: String,
    val name: String = "",
    /** `unassigned`, `assigned`, or `revoked`. */
    val state: String = "unassigned",
    val online: Boolean = false,
    val serialReady: Boolean? = null,
    val revokedAt: String? = null,
    val boardVariant: String? = null,
    val chipRev: String? = null,
    val keySource: String? = null,
    val firmware: String? = null,
    val lastSeenAt: String? = null,
    val connectedSince: String? = null,
    val serialBaud: Int? = null,
    val serialBaudWarning: String? = null,
    val wifiRssi: Int? = null,
    val radio: String? = null,
    val features: List<String>? = null,
    val adminInFlight: String? = null,
    val stickUpdate: StickUpdateState? = null,
    val gatePhone: String? = null,
    /** True when this is the bridge the gate currently routes through. */
    val active: Boolean = false,
    /** Short human-readable device id (dash-grouped). */
    val displayId: String = ""
)

@Serializable
data class BridgeListReply(val bridges: List<BridgeDeviceInfo> = emptyList())

/** Reply of `GET/PUT/POST .../bridge` and `.../bridges` register/rename calls. */
@Serializable
data class BridgeReply(
    val bridge: BridgeDeviceInfo? = null,
    val serialBaudWarning: String? = null,
    val job: JobDto? = null,
    val revision: String? = null,
    val login: GateLoginDto? = null
)

@Serializable
data class BridgeRegisterRequest(
    val deviceId: String? = null,
    val name: String? = null,
    val claimCode: String? = null,
    val assign: Boolean = false,
    val expectedRevision: String? = null
)

@Serializable
data class BridgeRenameRequest(val name: String)

@Serializable
data class BridgeIdentifyRequest(val seconds: Int? = null)

@Serializable
data class BridgeIdentifyReply(val ok: Boolean = false, val ledSupported: Boolean = false)

@Serializable
data class BridgeRevokeRequest(val confirm: Boolean = true)

@Serializable
data class BridgeHeap(val internalFree: Long = 0, val internalMinFree: Long = 0, val psramFree: Long = 0)

@Serializable
data class BridgeCrashInfo(val task: String = "", val pc: String = "")

@Serializable
data class BridgeAdminNetwork(
    val link: String = "",
    val ethLinkUp: Boolean = false,
    val ipv4Mode: String = "dhcp",
    val ipv4: String = "",
    val gateway: String = "",
    val dns: String = "",
    val wifiSsid: String? = null,
    val wifiRssi: Int? = null
)

@Serializable
data class BridgeAdminServer(val state: String = "", val host: String? = null)

@Serializable
data class BridgeAdminSerial(
    val ready: Boolean = false,
    val baud: Int = 0,
    val rxBytes: Long = 0,
    val txBytes: Long = 0,
    val dropped: Long = 0,
    val usbVid: String? = null,
    val usbPid: String? = null
)

@Serializable
data class BridgeAdminRadio(
    val state: String = "unknown",
    val profileVerified: Boolean = false,
    val lastResult: String? = null
)

@Serializable
data class BridgeAdminConfigState(
    val configured: Boolean = false,
    val linked: Boolean = false,
    val lastChange: String = "none"
)

@Serializable
data class BridgeClockStatus(
    val floorSet: Boolean = false,
    @Serializable(with = ClockTimestampSerializer::class)
    val lastServerTimeAt: String? = null
)

@Serializable
data class BridgeAdminStatus(
    val firmware: String = "",
    val idf: String = "",
    val boardVariant: String = "",
    val chipRev: String = "",
    val keySource: String = "",
    val features: List<String> = emptyList(),
    val flashEncryptionEnabled: Boolean = false,
    val nvsEncrypted: Boolean = false,
    val uptimeS: Long = 0,
    val resetReason: String = "",
    val crash: BridgeCrashInfo? = null,
    val heap: BridgeHeap = BridgeHeap(),
    val stacks: Map<String, Int> = emptyMap(),
    val network: BridgeAdminNetwork = BridgeAdminNetwork(),
    val server: BridgeAdminServer = BridgeAdminServer(),
    val serial: BridgeAdminSerial = BridgeAdminSerial(),
    val radio: BridgeAdminRadio = BridgeAdminRadio(),
    val config: BridgeAdminConfigState = BridgeAdminConfigState(),
    val bleActive: Boolean? = null,
    val clock: BridgeClockStatus? = null
)

@Serializable
data class BridgeAtCommandResult(val command: String = "", val reply: String = "", val ok: Boolean = false)

@Serializable
data class BridgeAtResult(
    val ok: Boolean = false,
    val radio: String? = null,
    val exitConfirmed: Boolean = false,
    val results: List<BridgeAtCommandResult> = emptyList()
)

@Serializable
data class PendingBridgeStatus(
    val deviceId: String = "",
    val ready: Boolean = false,
    val alreadyRegistered: Boolean? = null,
    val boardVariant: String? = null,
    val firmware: String? = null
)

@Serializable
data class BridgeAdminConfig(
    val hostname: String = "",
    val netMode: String = "dhcp",
    val ip: String = "",
    val mask: String = "",
    val gw: String = "",
    val dns: String = "",
    val serverHost: String? = null,
    val configured: Boolean = false,
    val wifiSsid: String? = null,
    val wifiPassSet: Boolean? = null,
    val mdnsEnabled: Boolean? = null,
    val mdnsHostname: String? = null,
    val dnsPrimary: String? = null,
    val dnsBackup: String? = null,
    val ethPhyMode: Int? = null,
    val watchdogEnabled: Boolean? = null,
    val watchdogTimeoutS: Int? = null,
    val ntpEnabled: Boolean? = null,
    val ntpServer: String? = null,
    val timezone: String? = null,
    val syslogEnabled: Boolean? = null,
    val syslogHost: String? = null,
    val syslogPort: Int? = null
)

@Serializable
data class BridgeAdminConfigUpdate(
    val hostname: String? = null,
    val netMode: String? = null,
    val ip: String? = null,
    val mask: String? = null,
    val gw: String? = null,
    val dns: String? = null,
    val serverHost: String? = null,
    val mdnsEnabled: Boolean? = null,
    val mdnsHostname: String? = null,
    val dnsPrimary: String? = null,
    val dnsBackup: String? = null,
    val ethPhyMode: Int? = null,
    val watchdogEnabled: Boolean? = null,
    val watchdogTimeoutS: Int? = null,
    val ntpEnabled: Boolean? = null,
    val ntpServer: String? = null,
    val timezone: String? = null,
    val syslogEnabled: Boolean? = null,
    val syslogHost: String? = null,
    val syslogPort: Int? = null
)

@Serializable
data class BridgeConfigSetReply(
    val ok: Boolean = true,
    val trialId: String? = null,
    val trialSeconds: Int = 0,
    val restarting: Boolean = false
)

@Serializable
data class BridgeConfigTrialStatus(
    val status: String = "none",
    val trialId: String? = null,
    val trialSeconds: Int? = null,
    val remainingS: Int? = null,
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val error: String? = null
)

@Serializable
data class BridgeLogsPage(val lines: List<String> = emptyList(), val next: Long = 0, val lost: Boolean = false)

@Serializable
data class BridgeRadioSettings(
    val sf: Int? = null,
    val bw: Int? = null,
    val cr: Int? = null,
    val pwr: Int? = null,
    val netId: Int? = null,
    val txCh: Int? = null,
    val rxCh: Int? = null,
    val addr: Int? = null,
    val lbt: Int? = null,
    val key: Int? = null
)

@Serializable
data class BridgeRadioInfo(
    val readSupported: Boolean = false,
    val radio: String? = null,
    val cached: BridgeRadioSettings? = null,
    val cachedAt: String? = null,
    val cachedSource: String? = null,
    val live: BridgeRadioSettings? = null
)

@Serializable
data class BridgeRadioUpdateRequest(
    val sf: Int? = null,
    val bw: Int? = null,
    val cr: Int? = null,
    val pwr: Int? = null,
    val netId: Int? = null,
    val txCh: Int? = null,
    val rxCh: Int? = null,
    val addr: Int? = null,
    val lbt: Int? = null,
    val key: Int? = null,
    val farUnitAcknowledged: Boolean = true
)

@Serializable
data class BridgeRadioAtRequest(val commands: List<String>, val farUnitAcknowledged: Boolean = true)

@Serializable
data class BridgeE220Config(
    val address: Int = 0,
    val baudIdx: Int = 0,
    val parityIdx: Int = 0,
    val airRateIdx: Int = 0,
    val packetSizeIdx: Int = 0,
    val channelRssi: Boolean = false,
    val powerIdx: Int = 0,
    val channel: Int = 0,
    val rssiByte: Boolean = false,
    val fixedMode: Boolean = false,
    val lbt: Boolean = false,
    val worTx: Boolean = false,
    val worCycleIdx: Int = 0,
    val keySet: Boolean = false,
    val verMajor: Int = 0,
    val verMinor: Int = 0,
    val bandCode: Int = 0,
    val capDbm: Int = 0,
    val fwCode: String = "",
    val devType: String = "",
    val freqKhz: Int = 0
)

@Serializable
data class BridgeE220Reply(val e220: BridgeE220Config)

@Serializable
data class BridgeE220WriteRequest(
    val address: Int,
    val baudIdx: Int,
    val parityIdx: Int,
    val airRateIdx: Int,
    val packetSizeIdx: Int,
    val channelRssi: Boolean,
    val powerIdx: Int,
    val channel: Int,
    val rssiByte: Boolean,
    val fixedMode: Boolean,
    val lbt: Boolean,
    val worTx: Boolean,
    val worCycleIdx: Int,
    val key: Int? = null
)

@Serializable
data class BridgeBleSetRequest(val enabled: Boolean)

@Serializable
data class BridgeBleState(val enabled: Boolean = false)

@Serializable
data class BridgeBleSetReply(val ble: BridgeBleState? = null, val bleActive: Boolean? = null)

@Serializable
data class BridgeRtcInfo(
    val epoch: Long = 0L,
    val iso: String = "",
    val sntpSynced: Boolean = false,
    val timezone: String = ""
)

@Serializable
data class BridgeRtcReply(val rtc: BridgeRtcInfo)

@Serializable
data class BridgeRtcSetRequest(val epoch: Long)

@Serializable
data class BridgeLogLevelRequest(val tag: String, val level: String)

@Serializable
data class BridgeLogLevelInfo(val tag: String = "", val level: String = "info")

@Serializable
data class BridgeLogLevelReply(val loglevel: BridgeLogLevelInfo)

@Serializable
data class BridgeCoredumpSummary(
    val present: Boolean = false,
    val totalBytes: Long = 0L,
    val summary: BridgeCrashInfo? = null
)

@Serializable
data class BridgeCoredumpReply(val coredump: BridgeCoredumpSummary)

@Serializable
data class BridgeCoredumpEraseReply(val erased: Boolean = false)

@Serializable
data class BridgeAuditEvent(
    val id: Long,
    val deviceId: String,
    val gatePhone: String? = null,
    val actor: String? = null,
    val action: String,
    val detail: JsonElement? = null,
    val createdAt: String
)

@Serializable
data class BridgeAuditPage(val entries: List<BridgeAuditEvent> = emptyList(), val nextBefore: Long? = null)

data class BridgeAppBinaryDownload(
    val bytes: ByteArray,
    val version: String,
    val boardVariant: String,
    val sha256: String,
    val filename: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BridgeAppBinaryDownload) return false
        return bytes.contentEquals(other.bytes) &&
            version == other.version &&
            boardVariant == other.boardVariant &&
            sha256 == other.sha256 &&
            filename == other.filename
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + version.hashCode()
        result = 31 * result + boardVariant.hashCode()
        result = 31 * result + sha256.hashCode()
        result = 31 * result + filename.hashCode()
        return result
    }
}

@Serializable
data class BridgeConsoleAuthInfo(
    val code: String = "",
    val deviceId: String = "",
    val deviceName: String? = null,
    val boardVariant: String? = null,
    val linked: Boolean = false,
    val gatePhone: String? = null,
    val status: String = "pending",
    val expiresAt: String = ""
)

@Serializable
data class BridgeConsoleAuthApproveRequest(
    val approve: Boolean,
    val gatePhone: String? = null,
    val name: String? = null
)

@Serializable
data class BridgeConsoleAuthApproveReply(val status: String = "", val claimed: Boolean? = null, val gatesSent: Int = 0)

@Serializable
data class BridgeOtaRelease(
    val id: String,
    val version: String = "",
    val boardVariant: String = "",
    val sha256: String = "",
    val sizeBytes: Long = 0,
    val notes: String? = null,
    val uploadedBy: String? = null,
    val createdAt: String = "",
    val gatePhone: String? = null,
    val source: String = "custom"
)

@Serializable
data class BridgeOtaPqSig(val alg: String, val keyId: String, val sigB64: String)

@Serializable
data class UploadGateBridgeOtaRequest(
    val version: String,
    val boardVariant: String,
    val binaryBase64: String,
    val sha256: String? = null,
    val notes: String? = null,
    val pqSig: BridgeOtaPqSig? = null
)

@Serializable
data class BridgeOtaReleaseReply(val release: BridgeOtaRelease)

@Serializable
data class BridgeOtaListReply(val releases: List<BridgeOtaRelease> = emptyList())

@Serializable
data class BridgeOtaStatus(
    val deviceId: String = "",
    /** `idle`, `starting`, `downloading`, `verifying`, `rebooting`, `succeeded`, `failed`, or `aborted`. */
    val state: String = "idle",
    val releaseId: String? = null,
    val version: String? = null,
    val boardVariant: String? = null,
    val bytes: Long = 0,
    val total: Long = 0,
    val percent: Int = 0,
    val error: String? = null,
    val restarting: Boolean = false,
    val updatedAt: String = ""
)

@Serializable
data class BridgeOtaStatusReply(val ota: BridgeOtaStatus? = null)

@Serializable
data class BridgeOtaStartRequest(val releaseId: String)

@Serializable
data class BridgeOtaStartReply(
    val releaseId: String = "",
    val version: String = "",
    val boardVariant: String = "",
    val status: String = ""
)

@Serializable
data class GithubBridgeOtaVariant(
    val boardVariant: String = "",
    val version: String = "",
    val filename: String = "",
    val size: Long = 0,
    val sha256: String = "",
    val alreadyImported: Boolean = false,
    val releaseId: String? = null
)

@Serializable
data class GithubBridgeOtaLatest(
    val repo: String = "",
    val tag: String = "",
    val version: String = "",
    val publishedAt: String? = null,
    val releaseUrl: String? = null,
    val notes: String? = null,
    val variants: List<GithubBridgeOtaVariant> = emptyList()
)

@Serializable
data class GithubBridgeOtaImportRequest(val tag: String? = null, val boardVariant: String? = null)

@Serializable
data class GithubBridgeOtaImportResult(
    val repo: String = "",
    val tag: String = "",
    val version: String = "",
    val imported: List<BridgeOtaRelease> = emptyList(),
    val skipped: List<BridgeOtaRelease> = emptyList()
)

@Serializable
data class BridgeLocalAuthGrantRequest(val ttlS: Int? = null)

/** One-time Security 2 sign-in grant. [toString] hides the password so it never reaches logs. */
@Serializable
data class BridgeLocalAuthGrant(
    val grantId: String = "",
    val username: String = "",
    val password: String = "",
    val ttlS: Int = 0,
    val expiresAt: String = ""
) {
    override fun toString(): String = "BridgeLocalAuthGrant(grantId=$grantId, username=$username, ttlS=$ttlS)"
}

/** Offline break-glass credential. [toString] hides the password so it never reaches logs. */
@Serializable
data class BridgeLocalUserReveal(
    val username: String = "",
    val password: String = "",
    val generation: Int = 0,
    val revealedAt: String = ""
) {
    override fun toString(): String = "BridgeLocalUserReveal(username=$username, generation=$generation)"
}

// --- Bridge display helpers (match `web-ui` bridge formatters) ---

fun formatBoardVariant(variant: String?): String = when (variant) {
    BridgeBoardVariants.P4_ETH -> "ESP32-P4-ETH"
    BridgeBoardVariants.P4_WIFI6 -> "ESP32-P4-NANO-WIFI6-DB"
    BridgeBoardVariants.P4_NANO -> "ESP32-P4-NANO"
    null, "" -> "Unknown board"
    else -> variant
}

fun formatKeySource(source: String?): String = when (source) {
    "ecdsa_efuse" -> "Hardware key (eFuse)"
    "nvs_sw" -> "Software key (NVS)"
    null, "" -> "Unknown"
    else -> source
}

private val BRIDGE_DEVICE_ID_CLEAN = Regex("^[0-9a-f]{16}$")

/** Strips dashes/spaces and lower-cases a bridge device ID; null unless it is exactly 16 hex characters. */
fun normalizeBridgeDeviceId(raw: String?): String? =
    raw.orEmpty().replace(Regex("[-\\s]"), "").lowercase().takeIf { BRIDGE_DEVICE_ID_CLEAN.matches(it) }

private val CLAIM_CODE_CLEAN = Regex("^[0-9ABCDEFGHJKMNPQRSTVWXYZ]{8}$")

/** Normalizes an 8-character Crockford Base32 claim code into `XXXX-XXXX`, or null when invalid. */
fun formatClaimCode(raw: String?): String? {
    val clean = raw.orEmpty().trim().replace(Regex("[-\\s]"), "").uppercase()
    if (!CLAIM_CODE_CLEAN.matches(clean)) return null
    return "${clean.substring(0, 4)}-${clean.substring(4)}"
}

private fun parseSemver(version: String): Triple<Int, Int, Int>? {
    val core = version.trim().removePrefix("v").substringBefore('-').substringBefore('+')
    val parts = core.split('.')
    if (parts.size != 3) return null
    val nums = parts.map { it.toIntOrNull() ?: return null }
    return Triple(nums[0], nums[1], nums[2])
}

/** True when [candidate] is a strictly newer `major.minor.patch` than [current]; unparsable input is false. */
fun isNewerSemver(candidate: String?, current: String?): Boolean {
    val a = parseSemver(candidate ?: return false) ?: return false
    val b = parseSemver(current ?: return false) ?: return false
    return compareValuesBy(a, b, { it.first }, { it.second }, { it.third }) > 0
}
