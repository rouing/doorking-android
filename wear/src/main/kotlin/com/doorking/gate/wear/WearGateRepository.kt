package com.doorking.gate.wear

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.PortalBuzzClient
import com.doorking.gate.core.network.PortalBuzzResult
import com.doorking.gate.core.network.PortalStatusReply
import com.doorking.gate.core.network.ServerNotConfiguredException
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.network.isUnknownRelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import retrofit2.HttpException

@Serializable
data class WearRelayItem(
    val gatePhone: String,
    val relay: Int,
    val name: String,
    val unitCode: String? = null,
    val isPortal: Boolean = true,
    val stateLabel: String = "",
)

@Serializable
data class WearGateSnapshot(
    val linked: Boolean = false,
    val gatePhone: String = "",
    val gateName: String = "",
    val statusText: String = "",
    val isBusy: Boolean = false,
    val cooldownSeconds: Int = 0,
    val requirePasskeyForBuzz: Boolean = false,
    val unitLabel: String = "",
    val entryCode: String = "",
    val relays: List<WearRelayItem> = emptyList(),
    val updatedAtMs: Long = 0L,
    val relaysUnavailableReason: String = "",
    val systemFamily: String = GateSystemFamilies.SERIES30,
    val connType: String = GateConnTypes.DEFAULT,
    val tapToActOnly: Boolean = false,
)

// Maps relay status code "2" (1812 expansion comm error) or state "2"/"Unknown" to "Unknown" for Wear display.
fun mapWearRelayStateLabel(state: String?, code: String? = null): String {
    val rawCode = code?.trim().orEmpty()
    val rawState = state?.trim().orEmpty()
    if (isUnknownRelay(rawCode) || isUnknownRelay(rawState)) return "Unknown"
    if (rawState.equals("Unknown", ignoreCase = true)) return "Unknown"
    return rawState
}

// Filters Wear relay entries to those permitted by the gate's server-published capabilities and openable relays.
fun filterWearRelays(
    relays: List<WearRelayItem>,
    capabilities: GateCapabilities,
    openableRelays: List<Int> = relays.map { it.relay },
): List<WearRelayItem> {
    val allowed = GateRelayFilter.filter(capabilities, openableRelays, relays.map { it.relay }).toHashSet()
    return relays.filter { it.relay in allowed }
}

data class WearActivityItem(
    val eventType: String,
    val access: String,
    val date: String,
    val time: String,
    val relay: String,
    val name: String = "",
)

sealed interface WearLoadResult {
    data object Unlinked : WearLoadResult
    data class Loaded(
        val snapshot: WearGateSnapshot,
        val activity: List<WearActivityItem>,
    ) : WearLoadResult
    data class Error(
        val message: String,
        val cached: WearGateSnapshot? = null,
    ) : WearLoadResult
}

sealed interface WearBuzzResult {
    data class Opened(
        val message: String,
        val alreadyOpen: Boolean = false,
        val cooldownSeconds: Int = 0,
    ) : WearBuzzResult
    data object RequiresPhonePasskey : WearBuzzResult
    data class Failed(val message: String) : WearBuzzResult
}

interface WearSnapshotCache {
    fun read(): WearGateSnapshot
    fun write(snapshot: WearGateSnapshot)
    fun clear()
}

class SharedPreferencesWearSnapshotCache(context: Context) : WearSnapshotCache {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun read(): WearGateSnapshot {
        val raw = prefs.getString(KEY_SNAPSHOT, null) ?: return WearGateSnapshot()
        return runCatching {
            ApiClientFactory.json.decodeFromString<WearGateSnapshot>(raw)
        }.getOrDefault(WearGateSnapshot())
    }

    override fun write(snapshot: WearGateSnapshot) {
        val encoded = ApiClientFactory.json.encodeToString(snapshot)
        prefs.edit { putString(KEY_SNAPSHOT, encoded) }
    }

    override fun clear() {
        prefs.edit { remove(KEY_SNAPSHOT) }
    }

    private companion object {
        const val PREFS_NAME = "doorking_wear_cache"
        const val KEY_SNAPSHOT = "gate_snapshot_v1"
    }
}

class WearGateRepository(
    private val sessionStorage: SessionStorage,
    private val api: DoorkingApi,
    private val cache: WearSnapshotCache,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val traceStarter: (String) -> WearPerfTraceHandle? = { null },
    private val buzzLogger: (surface: String, result: String) -> Unit = { _, _ -> },
) {
    fun readCachedSnapshot(): WearGateSnapshot = cache.read()

    fun seedLinkedGate(gatePhone: String, gateName: String) {
        val existing = cache.read()
        cache.write(
            existing.copy(
                linked = true,
                gatePhone = gatePhone.ifBlank { existing.gatePhone },
                gateName = gateName.ifBlank { existing.gateName.ifBlank { gatePhone } },
                updatedAtMs = clockMs(),
            ),
        )
    }

    // Clears a stale cooldown in the cached snapshot once the timer expires ("Unknown" for tap-to-act gates).
    fun clearCooldownIfMatching(gatePhone: String): Boolean {
        val existing = cache.read()
        if (!existing.linked) return false
        if (gatePhone.isNotBlank() && existing.gatePhone != gatePhone) return false
        if (existing.cooldownSeconds <= 0 || existing.isBusy || existing.requirePasskeyForBuzz) {
            return false
        }
        cache.write(
            existing.copy(
                statusText = if (existing.tapToActOnly) "Unknown" else "Ready",
                cooldownSeconds = 0,
                updatedAtMs = clockMs(),
            ),
        )
        return true
    }

    suspend fun loadGateData(): WearLoadResult {
        val stored = sessionStorage.awaitLoaded()
        if (stored.sessionToken.isNullOrBlank() || stored.serverUrl.isBlank()) {
            cache.clear()
            return WearLoadResult.Unlinked
        }

        val perfTrace = traceStarter("screen_refresh")?.apply {
            putAttribute("screen", "wear_home")
        }
        var outcome = "error"
        try {
            val gates = try {
                api.listGates().gates
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: ServerNotConfiguredException) {
                cache.clear()
                return WearLoadResult.Unlinked
            } catch (http: HttpException) {
                if (http.code() == 401) {
                    val currentToken = sessionStorage.currentSessionToken()
                    if (currentToken.isNullOrBlank() || currentToken == stored.sessionToken) {
                        handleSignOut()
                        return WearLoadResult.Unlinked
                    }
                    return WearLoadResult.Error(
                        message = ApiClientFactory.parseErrorMessage(http),
                        cached = cache.read().takeIf { it.linked },
                    )
                }
                return WearLoadResult.Error(
                    message = ApiClientFactory.parseErrorMessage(http),
                    cached = cache.read().takeIf { it.linked },
                )
            } catch (err: Throwable) {
                return WearLoadResult.Error(
                    message = ApiClientFactory.parseErrorMessage(err),
                    cached = cache.read().takeIf { it.linked },
                )
            }

            val preferredPhone = stored.lastGatePhone?.takeIf { it.isNotBlank() }
            val selectedGate = gates.firstOrNull { it.phoneNumber == preferredPhone } ?: gates.firstOrNull()
            val gatePhone = selectedGate?.phoneNumber ?: preferredPhone
            if (gatePhone.isNullOrBlank()) {
                val emptySnapshot = WearGateSnapshot(
                    linked = true,
                    gateName = "DoorKing Gate",
                    statusText = "No gates assigned",
                    updatedAtMs = clockMs(),
                )
                cache.write(emptySnapshot)
                outcome = "ok"
                perfTrace?.putMetric("items", 0L)
                return WearLoadResult.Loaded(snapshot = emptySnapshot, activity = emptyList())
            }

            val fallbackGateName = selectedGate?.siteName?.ifBlank { gatePhone } ?: gatePhone

            val (portalMe, portalActivity) = coroutineScope {
                val meDef = async {
                    runCatching { api.getPortalMe(gatePhone) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
                val activityDef = async {
                    runCatching { api.getPortalActivity(gatePhone) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
                meDef.await() to activityDef.await()
            }

            if (portalMe != null) {
                val systemFamily = portalMe.gate.systemFamily
                val connType = portalMe.gate.connType
                val tapToActOnly = portalMe.gate.capabilities.manualRelayRefreshOnly
                val portalStatus = if (tapToActOnly) {
                    null
                } else {
                    runCatching { api.getPortalStatus(gatePhone) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
                val gateName = portalMe.gate.siteName.ifBlank { fallbackGateName }
                val unitCode = portalMe.unit.directoryCode.ifBlank { null }
                val unitLabel = formatUnitLabel(portalMe.unit.directoryCode, portalMe.unit.name)
                val buzzUnavailable = !GateConnTypes.liveRelaysAvailable(portalMe.gate.capabilities, portalStatus)
                val relays = if (portalMe.portal.buzzEnabled && !buzzUnavailable) {
                    filterWearRelays(
                        portalMe.portal.buzzRelayLabels.map { label ->
                            WearRelayItem(
                                gatePhone = gatePhone,
                                relay = label.relay,
                                name = label.name.ifBlank { "Gate ${label.relay + 1}" },
                                unitCode = unitCode,
                                isPortal = true,
                                stateLabel = if (tapToActOnly) "Unknown" else "",
                            )
                        },
                        portalMe.gate.capabilities,
                    )
                } else {
                    emptyList()
                }

                val resolvedStatus = if (tapToActOnly) {
                    ResolvedStatus(
                        statusText = if (portalMe.portal.requirePasskeyForBuzz) "Passkey on phone" else "Unknown",
                        isBusy = false,
                        cooldownSeconds = 0,
                    )
                } else {
                    resolvePortalStatus(
                        requirePasskey = portalMe.portal.requirePasskeyForBuzz,
                        status = portalStatus,
                    )
                }

                val snapshot = WearGateSnapshot(
                    linked = true,
                    gatePhone = gatePhone,
                    gateName = gateName,
                    statusText = if (buzzUnavailable) UNAVAILABLE_STATUS else resolvedStatus.statusText,
                    isBusy = resolvedStatus.isBusy,
                    cooldownSeconds = if (buzzUnavailable) 0 else resolvedStatus.cooldownSeconds,
                    requirePasskeyForBuzz = portalMe.portal.requirePasskeyForBuzz,
                    unitLabel = unitLabel,
                    entryCode = portalMe.unit.entryCode.trim(),
                    relays = relays,
                    updatedAtMs = clockMs(),
                    relaysUnavailableReason = if (buzzUnavailable) {
                        GateConnTypes.residentBuzzUnavailableMessage(portalMe.gate.capabilities)
                    } else {
                        ""
                    },
                    systemFamily = systemFamily,
                    connType = connType,
                    tapToActOnly = tapToActOnly,
                )
                cache.write(snapshot)
                val activity = portalActivity?.rows.orEmpty().take(MAX_ACTIVITY_ITEMS).map { it.toWearActivity() }
                outcome = "ok"
                perfTrace?.putMetric("items", activity.size.toLong())
                return WearLoadResult.Loaded(snapshot = snapshot, activity = activity)
            }

            // Staff-only fallback when the account has gate access without a resident portal unit.
            val staffFamily = selectedGate?.systemFamily ?: GateSystemFamilies.SERIES30
            val staffConnType = selectedGate?.connType ?: GateConnTypes.DEFAULT
            val staffTapToActOnly = selectedGate?.capabilities?.manualRelayRefreshOnly == true
            val liveRelays = selectedGate?.capabilities?.liveRelays != false
            val (relaysReply, dataReply) = coroutineScope {
                val relaysDef = async {
                    if (!liveRelays || staffTapToActOnly) return@async null
                    runCatching { api.getRelays(gatePhone) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
                val dataDef = async {
                    runCatching { api.getData(gatePhone) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
                relaysDef.await() to dataDef.await()
            }

            if (!liveRelays) {
                val snapshot = WearGateSnapshot(
                    linked = true,
                    gatePhone = gatePhone,
                    gateName = fallbackGateName,
                    statusText = UNAVAILABLE_STATUS,
                    updatedAtMs = clockMs(),
                    relaysUnavailableReason = if (selectedGate.role == "resident") {
                        GateConnTypes.residentBuzzUnavailableMessage(selectedGate.capabilities)
                    } else {
                        GateConnTypes.liveRelaysUnavailableMessage(
                            connType = staffConnType,
                            capabilities = selectedGate.capabilities,
                            boardRevision = selectedGate.boardRevision,
                        )
                    },
                    systemFamily = staffFamily,
                    connType = staffConnType,
                    tapToActOnly = staffTapToActOnly,
                )
                cache.write(snapshot)
                val activity = dataReply?.transactions?.rows.orEmpty()
                    .take(MAX_ACTIVITY_ITEMS)
                    .map { it.toWearActivity() }
                outcome = "ok"
                perfTrace?.putMetric("items", activity.size.toLong())
                return WearLoadResult.Loaded(snapshot = snapshot, activity = activity)
            }

            if (staffTapToActOnly) {
                val prefs = runCatching { api.getPrefs(gatePhone) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                val relayLabels = prefs?.relayLabels.orEmpty()
                val relayIndices = GateRelayFilter.filter(
                    selectedGate.capabilities,
                    selectedGate.openableRelays,
                )
                val relays = relayIndices.map { idx ->
                    val label = relayLabels[idx.toString()]?.takeIf { it.isNotBlank() } ?: "Relay $idx"
                    WearRelayItem(
                        gatePhone = gatePhone,
                        relay = idx,
                        name = label,
                        unitCode = null,
                        isPortal = false,
                        stateLabel = "Unknown",
                    )
                }
                val snapshot = WearGateSnapshot(
                    linked = true,
                    gatePhone = gatePhone,
                    gateName = fallbackGateName,
                    statusText = "Unknown",
                    isBusy = false,
                    cooldownSeconds = 0,
                    requirePasskeyForBuzz = false,
                    unitLabel = "",
                    entryCode = "",
                    relays = relays,
                    updatedAtMs = clockMs(),
                    systemFamily = staffFamily,
                    connType = staffConnType,
                    tapToActOnly = true,
                )
                cache.write(snapshot)
                val activity = dataReply?.transactions?.rows.orEmpty()
                    .take(MAX_ACTIVITY_ITEMS)
                    .map { it.toWearActivity() }
                outcome = "ok"
                perfTrace?.putMetric("items", activity.size.toLong())
                return WearLoadResult.Loaded(snapshot = snapshot, activity = activity)
            }

            if (relaysReply != null) {
                val relays = if (selectedGate != null) {
                    filterWearRelays(
                        relaysReply.relays.map { r ->
                            WearRelayItem(
                                gatePhone = gatePhone,
                                relay = r.relay,
                                name = r.name.ifBlank { "Relay ${r.relay}" },
                                unitCode = null,
                                isPortal = false,
                                stateLabel = mapWearRelayStateLabel(state = r.state, code = r.code),
                            )
                        },
                        selectedGate.capabilities,
                        selectedGate.openableRelays,
                    )
                } else {
                    emptyList()
                }
                val snapshot = WearGateSnapshot(
                    linked = true,
                    gatePhone = gatePhone,
                    gateName = fallbackGateName,
                    statusText = if (relays.isEmpty()) "No relays" else "Ready",
                    isBusy = false,
                    cooldownSeconds = 0,
                    requirePasskeyForBuzz = false,
                    unitLabel = "",
                    entryCode = "",
                    relays = relays,
                    updatedAtMs = clockMs(),
                    systemFamily = staffFamily,
                    connType = staffConnType,
                    tapToActOnly = false,
                )
                cache.write(snapshot)
                val activity = dataReply?.transactions?.rows.orEmpty()
                    .take(MAX_ACTIVITY_ITEMS)
                    .map { it.toWearActivity() }
                outcome = "ok"
                perfTrace?.putMetric("items", activity.size.toLong())
                return WearLoadResult.Loaded(snapshot = snapshot, activity = activity)
            }

            return WearLoadResult.Error(
                message = "Unable to load gate details",
                cached = cache.read().takeIf { it.linked },
            )
        } finally {
            perfTrace?.putAttribute("outcome", outcome)
            perfTrace?.stop()
        }
    }

    suspend fun buzzRelay(
        gatePhone: String,
        relay: Int,
        unitCode: String? = null,
        isPortal: Boolean = true,
        relayLabel: String? = null,
        surface: String = "wear_app",
    ): WearBuzzResult {
        val label = relayLabel?.takeIf { it.isNotBlank() } ?: "Gate ${relay + 1}"
        val cached = cache.read()
        if (cached.gatePhone == gatePhone && cached.relaysUnavailableReason.isNotBlank()) {
            return WearBuzzResult.Failed(cached.relaysUnavailableReason)
        }
        val perfTrace = traceStarter("gate_buzz_e2e")?.apply {
            putAttribute("surface", surface)
        }
        var outcome = "error"
        val result: WearBuzzResult = try {
            if (isPortal) {
                when (val buzz = PortalBuzzClient(api).buzz(gatePhone, relay, unitCode)) {
                    is PortalBuzzResult.Opened -> {
                        val cooldown = buzz.cooldownSeconds.coerceAtLeast(0)
                        if (cooldown > 0) {
                            val existing = cache.read()
                            if (existing.gatePhone == gatePhone) {
                                cache.write(
                                    existing.copy(
                                        statusText = "Wait ${cooldown}s",
                                        cooldownSeconds = cooldown,
                                        updatedAtMs = clockMs(),
                                    ),
                                )
                            }
                        }
                        outcome = if (buzz.alreadyOpen) "already_open" else "opened"
                        WearBuzzResult.Opened(
                            message = if (buzz.alreadyOpen) "$label already open" else "$label opened",
                            alreadyOpen = buzz.alreadyOpen,
                            cooldownSeconds = cooldown,
                        )
                    }
                    PortalBuzzResult.RequiresStepUp -> {
                        outcome = "step_up"
                        WearBuzzResult.RequiresPhonePasskey
                    }
                    is PortalBuzzResult.Busy -> {
                        outcome = "busy"
                        WearBuzzResult.Failed(buzz.message)
                    }
                    is PortalBuzzResult.Failed -> {
                        outcome = "error"
                        WearBuzzResult.Failed(buzz.message)
                    }
                }
            } else {
                runCatching {
                    val res = api.pulseRelay(phone = gatePhone, relay = relay)
                    if (!res.isSuccessful) {
                        val raw = res.errorBody()?.use { it.string() }.orEmpty()
                        val parsed = ApiClientFactory.parseApiErrorResponse(raw)
                        if (res.code() == 403 && parsed?.stepUp == true) {
                            outcome = "step_up"
                            WearBuzzResult.RequiresPhonePasskey
                        } else {
                            outcome = when (res.code()) {
                                409, 429, 503 -> "busy"
                                else -> "error"
                            }
                            WearBuzzResult.Failed(ApiClientFactory.formatApiError(parsed, res.code(), "Failed"))
                        }
                    } else {
                        val body = res.body()
                        if (body?.ok != true) {
                            outcome = "error"
                            WearBuzzResult.Failed("The server did not confirm the gate opened.")
                        } else {
                            outcome = if (body.alreadyOpen) "already_open" else "opened"
                            WearBuzzResult.Opened(
                                message = if (body.alreadyOpen) "$label already open" else "$label opened",
                                alreadyOpen = body.alreadyOpen,
                            )
                        }
                    }
                }.getOrElse { err ->
                    if (err is CancellationException) throw err
                    outcome = "error"
                    WearBuzzResult.Failed(ApiClientFactory.parseErrorMessage(err))
                }
            }
        } finally {
            perfTrace?.putAttribute("outcome", outcome)
            perfTrace?.stop()
        }
        buzzLogger(surface, outcome)
        return result
    }

    suspend fun handleSignOut() {
        sessionStorage.clearSessionToken()
        cache.clear()
    }

    private data class ResolvedStatus(
        val statusText: String,
        val isBusy: Boolean,
        val cooldownSeconds: Int,
    )

    private fun resolvePortalStatus(
        requirePasskey: Boolean,
        status: PortalStatusReply?,
    ): ResolvedStatus {
        val isBusy = status != null && !status.available
        val cooldown = status?.cooldownSeconds?.coerceAtLeast(0) ?: 0
        val text = when {
            requirePasskey -> "Passkey on phone"
            isBusy -> {
                val pct = status.percent?.let { " $it%" } ?: ""
                "Busy$pct"
            }
            cooldown > 0 -> "Wait ${cooldown}s"
            else -> "Ready"
        }
        return ResolvedStatus(
            statusText = text,
            isBusy = isBusy,
            cooldownSeconds = cooldown,
        )
    }

    private fun formatUnitLabel(directoryCode: String, name: String): String {
        val codePart = directoryCode.trim().takeIf { it.isNotEmpty() }?.let { "Unit #$it" }
        val namePart = name.trim().takeIf { it.isNotEmpty() }
        return listOfNotNull(codePart, namePart).joinToString(" · ")
    }

    private fun TransactionRowDto.toWearActivity(): WearActivityItem =
        WearActivityItem(
            eventType = eventType.ifBlank { "Access" },
            access = access,
            date = date,
            time = time,
            relay = relay,
            name = name,
        )

    private companion object {
        const val MAX_ACTIVITY_ITEMS = 10
        const val UNAVAILABLE_STATUS = "Unavailable"
    }
}
