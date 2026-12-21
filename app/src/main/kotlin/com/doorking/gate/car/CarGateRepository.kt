package com.doorking.gate.car

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.BuzzRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.PortalStatusReply
import com.doorking.gate.core.network.ServerNotConfiguredException
import com.doorking.gate.core.network.isManualRelayRefreshOnly
import com.doorking.gate.core.network.relayCountFor
import com.doorking.gate.widget.isValidRelayForFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class CarRelayTile(
    val key: String,
    val gatePhone: String,
    val gateName: String,
    val unitCode: String?,
    val relay: Int,
    val relayName: String,
    val statusText: String,
    val canBuzz: Boolean,
    val requirePasskey: Boolean,
    val isBusy: Boolean = false,
    val cooldownSeconds: Int = 0,
    val liveRelaysUnavailable: Boolean = false,
    val systemFamily: String = GateSystemFamilies.SERIES30,
    val connType: String = GateConnTypes.DEFAULT,
    val boardInfo: BoardInfoDto? = null,
    val tapToActOnly: Boolean = false,
    val capabilities: GateCapabilities? = null,
)

sealed interface CarGateUiState {
    data object Loading : CarGateUiState
    data object SignedOut : CarGateUiState
    data class NoBuzzableGates(val reason: String) : CarGateUiState
    data class Error(val message: String) : CarGateUiState
    data class Ready(
        val title: String,
        val relays: List<CarRelayTile>,
        val multipleGates: Boolean,
        val buzzingKey: String? = null,
    ) : CarGateUiState
}

sealed interface CarBuzzResult {
    data class Opened(
        val message: String,
        val cooldownSeconds: Int? = null,
        val alreadyOpen: Boolean = false,
    ) : CarBuzzResult
    data object RequiresPhonePasskey : CarBuzzResult
    data class Failed(
        val message: String,
        val isBusy: Boolean = false,
    ) : CarBuzzResult
}

/**
 * Pure suspend loader/executor for Android Auto (`androidx.car.app.category.IOT`).
 * Resolves all resident-buzzable gate relays accessible to the signed-in account and pulses relays
 * via `/api/portal/gates/{phone}/buzz` with `X-Doorking-No-Interactive-StepUp: 1`.
 */
object CarGateRepository {

    const val MAX_CAR_GRID_TILES = 6

    suspend fun fetchState(
        sessionStorage: SessionStorage,
        api: DoorkingApi,
    ): CarGateUiState {
        val stored = sessionStorage.awaitLoaded()
        if (stored.sessionToken.isNullOrBlank() || stored.serverUrl.isBlank()) {
            return CarGateUiState.SignedOut
        }

        val session = runCatching { api.getSession() }.getOrElse { err ->
            if (err is CancellationException) throw err
            if (err is ServerNotConfiguredException) return CarGateUiState.SignedOut
            return CarGateUiState.Error(ApiClientFactory.parseErrorMessage(err))
        }

        if (!session.loggedIn) {
            sessionStorage.clearSessionToken()
            return CarGateUiState.SignedOut
        }

        val candidatePhones = linkedSetOf<String>()
        val gateMetaByPhone = mutableMapOf<String, Pair<String, String>>()
        val sessionGatePhone = session.gate?.phoneNumber?.takeIf { it.isNotBlank() }
        if (sessionGatePhone != null) {
            candidatePhones.add(sessionGatePhone)
            val sessionFamily = session.gate?.systemFamily
            if (sessionFamily != null) {
                gateMetaByPhone[sessionGatePhone] = sessionFamily to session.gate!!.connType
            }
        }
        stored.lastGatePhone?.takeIf { it.isNotBlank() }?.let(candidatePhones::add)
        if (!(session.isResidentOnly && sessionGatePhone != null)) {
            runCatching { api.listGates().gates }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.forEach { gate ->
                    if (gate.phoneNumber.isNotBlank()) {
                        candidatePhones.add(gate.phoneNumber)
                        val family = gate.systemFamily
                        if (family != null) {
                            gateMetaByPhone.putIfAbsent(gate.phoneNumber, family to gate.connType)
                        }
                    }
                }
        }

        if (candidatePhones.isEmpty()) {
            return CarGateUiState.NoBuzzableGates(
                "No gates are assigned to your account. Open Doorking Gate on your phone to check access.",
            )
        }

        val liveRelaysBlocked = AtomicBoolean(false)
        val blockedCapabilities = AtomicReference<GateCapabilities?>(null)
        val perGateResults = coroutineScope {
            candidatePhones.map { phone ->
                async {
                    val knownMeta = gateMetaByPhone[phone]
                    val canPrefetchStatus = knownMeta != null && !isManualRelayRefreshOnly(knownMeta.first, knownMeta.second)
                    val (portalMe, prefetchedStatus) = if (canPrefetchStatus) {
                        val meDeferred = async {
                            runCatching { api.getPortalMe(phone) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrNull()
                        }
                        val statusDeferred = async {
                            runCatching { api.getPortalStatus(phone) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrNull()
                        }
                        meDeferred.await() to statusDeferred.await()
                    } else {
                        val me = runCatching { api.getPortalMe(phone) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                        me to null
                    }
                    if (portalMe == null) return@async null
                    val systemFamily = portalMe.gate.systemFamily
                    val connType = portalMe.gate.connType
                    val tapToActOnly = isManualRelayRefreshOnly(systemFamily, connType)
                    val status = when {
                        tapToActOnly -> null
                        canPrefetchStatus -> prefetchedStatus
                        else -> runCatching { api.getPortalStatus(phone) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                    }
                    if (!GateConnTypes.liveRelaysAvailable(portalMe.gate.capabilities, status)) {
                        liveRelaysBlocked.set(true)
                        blockedCapabilities.compareAndSet(null, portalMe.gate.capabilities)
                        return@async null
                    }
                    if (!portalMe.portal.buzzEnabled || portalMe.portal.buzzRelayLabels.isEmpty()) {
                        return@async null
                    }
                    val validLabels = portalMe.portal.buzzRelayLabels
                        .filter { isValidRelayForFamily(it.relay, systemFamily) }
                        .take(relayCountFor(systemFamily))
                    if (validLabels.isEmpty()) {
                        return@async null
                    }
                    val gateName = portalMe.gate.siteName.ifBlank { phone }
                    val resolved = if (tapToActOnly) {
                        TileStatus(
                            statusText = if (portalMe.portal.requirePasskeyForBuzz) "Passkey on phone" else "Unknown",
                            canBuzz = !portalMe.portal.requirePasskeyForBuzz,
                            isBusy = false,
                            cooldownSeconds = 0,
                            liveRelaysUnavailable = false,
                        )
                    } else {
                        resolveTileStatus(portalMe.portal.requirePasskeyForBuzz, status)
                    }
                    val gateTiles = validLabels.map { relay ->
                        CarRelayTile(
                            key = "$phone:${relay.relay}",
                            gatePhone = phone,
                            gateName = gateName,
                            unitCode = portalMe.unit.directoryCode.ifBlank { null },
                            relay = relay.relay,
                            relayName = relay.name.ifBlank { "Gate ${relay.relay + 1}" },
                            statusText = resolved.statusText,
                            canBuzz = resolved.canBuzz,
                            requirePasskey = portalMe.portal.requirePasskeyForBuzz,
                            isBusy = resolved.isBusy,
                            cooldownSeconds = resolved.cooldownSeconds,
                            liveRelaysUnavailable = resolved.liveRelaysUnavailable,
                            systemFamily = systemFamily,
                            connType = connType,
                            boardInfo = portalMe.gate.boardInfo,
                            tapToActOnly = tapToActOnly,
                            capabilities = portalMe.gate.capabilities,
                        )
                    }
                    gateName to gateTiles
                }
            }.awaitAll().filterNotNull()
        }

        val tiles = mutableListOf<CarRelayTile>()
        val gateNames = linkedSetOf<String>()
        for ((gateName, gateTiles) in perGateResults) {
            gateNames.add(gateName)
            tiles.addAll(gateTiles)
        }

        if (tiles.isEmpty()) {
            return CarGateUiState.NoBuzzableGates(
                if (liveRelaysBlocked.get()) {
                    GateConnTypes.residentBuzzUnavailableMessage(blockedCapabilities.get())
                } else {
                    "Buzz Me In is not enabled for your account on any gate."
                },
            )
        }

        val title = if (gateNames.size == 1) gateNames.first() else "Doorking Gate"
        return CarGateUiState.Ready(
            title = title,
            relays = tiles.take(MAX_CAR_GRID_TILES),
            multipleGates = gateNames.size > 1,
        )
    }

    /**
     * Lightweight polling path: calls ONLY `GET /api/portal/gates/{phone}/status` in parallel once
     * per distinct gate phone in [current], updating `statusText`, `canBuzz`, `isBusy`, and
     * `cooldownSeconds` in place.
     */
    suspend fun refreshStatusesOnly(
        api: DoorkingApi,
        current: CarGateUiState.Ready,
    ): CarGateUiState.Ready {
        val phones = current.relays
            .filterNot { it.tapToActOnly }
            .map { it.gatePhone }
            .distinct()
            .filter { it.isNotBlank() }
        if (phones.isEmpty()) return current
        val statusByPhone: Map<String, PortalStatusReply?> = coroutineScope {
            phones.map { phone ->
                async { phone to runCatching { api.getPortalStatus(phone) }.getOrNull() }
            }.awaitAll().toMap()
        }
        val updatedRelays = current.relays.map { tile ->
            if (tile.tapToActOnly) return@map tile
            val status = statusByPhone[tile.gatePhone] ?: return@map tile
            val resolved = resolveTileStatus(tile.requirePasskey, status)
            tile.copy(
                statusText = resolved.statusText,
                canBuzz = resolved.canBuzz,
                isBusy = resolved.isBusy,
                cooldownSeconds = resolved.cooldownSeconds,
                liveRelaysUnavailable = resolved.liveRelaysUnavailable,
            )
        }
        return current.copy(relays = updatedRelays)
    }

    /**
     * Decrements any active local cooldown countdown without hitting the network so Android Auto
     * displays smooth per-second updates between server polls.
     */
    fun tickLocalCooldown(
        current: CarGateUiState.Ready,
        elapsedSeconds: Int = 1,
    ): CarGateUiState.Ready {
        if (elapsedSeconds <= 0) return current
        val updated = current.relays.map { tile ->
            if (tile.isBusy || tile.requirePasskey || tile.cooldownSeconds <= 0) return@map tile
            val remaining = (tile.cooldownSeconds - elapsedSeconds).coerceAtLeast(0)
            tile.copy(
                cooldownSeconds = remaining,
                statusText = if (remaining > 0) "Wait ${remaining}s" else "Tap to open",
                canBuzz = remaining == 0,
            )
        }
        return current.copy(relays = updated)
    }

    /**
     * Applies the post-buzz cooldown returned by `POST /api/portal/gates/{phone}/buzz` directly
     * to every relay tile on [gatePhone] and clears `buzzingKey` without waiting on an extra
     * `GET /status` round-trip.
     */
    fun applyBuzzCooldown(
        current: CarGateUiState.Ready,
        gatePhone: String,
        cooldownSeconds: Int,
    ): CarGateUiState.Ready {
        val status = PortalStatusReply(available = true, cooldownSeconds = cooldownSeconds.coerceAtLeast(0))
        val updated = current.relays.map { tile ->
            if (tile.gatePhone != gatePhone) return@map tile
            val resolved = resolveTileStatus(tile.requirePasskey, status)
            tile.copy(
                statusText = resolved.statusText,
                canBuzz = resolved.canBuzz,
                isBusy = resolved.isBusy,
                cooldownSeconds = resolved.cooldownSeconds,
                liveRelaysUnavailable = resolved.liveRelaysUnavailable,
            )
        }
        return current.copy(relays = updated, buzzingKey = null)
    }

    private data class TileStatus(
        val statusText: String,
        val canBuzz: Boolean,
        val isBusy: Boolean,
        val cooldownSeconds: Int,
        val liveRelaysUnavailable: Boolean,
    )

    private fun resolveTileStatus(
        requirePasskey: Boolean,
        status: PortalStatusReply?,
    ): TileStatus {
        val isBusy = status != null && !status.available
        val cooldownSec = status?.cooldownSeconds ?: 0
        val (statusText, canBuzz) = when {
            status?.liveRelaysSupported == false -> "Unavailable" to false
            requirePasskey -> "Passkey on phone" to false
            isBusy -> {
                val pct = status.percent?.let { " $it%" } ?: ""
                "Busy$pct" to false
            }
            cooldownSec > 0 -> "Wait ${cooldownSec}s" to false
            else -> "Tap to open" to true
        }
        return TileStatus(
            statusText = statusText,
            canBuzz = canBuzz,
            isBusy = isBusy,
            cooldownSeconds = cooldownSec,
            liveRelaysUnavailable = status?.liveRelaysSupported == false,
        )
    }

    suspend fun buzz(
        api: DoorkingApi,
        tile: CarRelayTile,
    ): CarBuzzResult {
        if (tile.requirePasskey) {
            return CarBuzzResult.RequiresPhonePasskey
        }
        if (tile.liveRelaysUnavailable) {
            return CarBuzzResult.Failed(GateConnTypes.residentBuzzUnavailableMessage(tile.capabilities))
        }
        return runCatching {
            val res = api.portalBuzz(
                phone = tile.gatePhone,
                body = BuzzRequest(relay = tile.relay, code = tile.unitCode),
                noInteractiveStepUp = "1",
            )
            if (!res.isSuccessful) {
                val raw = res.errorBody()?.string().orEmpty()
                val parsed = ApiClientFactory.parseApiErrorResponse(raw)
                if (res.code() == 403 && parsed?.stepUp == true) {
                    return CarBuzzResult.RequiresPhonePasskey
                }
                val isBusy = res.code() == 409 || res.code() == 429 || res.code() == 503
                return CarBuzzResult.Failed(ApiClientFactory.formatApiError(parsed, res.code(), "Failed"), isBusy = isBusy)
            }
            val body = res.body()
            val alreadyOpen = body?.alreadyOpen == true
            val label = tile.relayName
            CarBuzzResult.Opened(
                message = if (alreadyOpen) "$label is already open" else "$label opened",
                cooldownSeconds = body?.cooldownSeconds?.coerceAtLeast(0),
                alreadyOpen = alreadyOpen,
            )
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            CarBuzzResult.Failed(ApiClientFactory.parseErrorMessage(err))
        }
    }
}
