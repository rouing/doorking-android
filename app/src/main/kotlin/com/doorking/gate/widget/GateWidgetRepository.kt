package com.doorking.gate.widget

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.BuzzRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.ServerNotConfiguredException
import com.doorking.gate.core.network.maxRelayIndexFor
import com.doorking.gate.core.network.relayCountFor
import com.doorking.gate.core.network.isManualRelayRefreshOnly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable

@Serializable
data class WidgetRelayEntry(
    val relay: Int,
    val name: String,
)

data class GateWidgetSnapshot(
    val signedIn: Boolean = false,
    val gatePhone: String = "",
    val gateName: String = "Doorking Gate",
    val subtitle: String = "Tap to sign in",
    val statusText: String = "Signed out",
    val statusTone: String = TONE_NEUTRAL,
    val canBuzz: Boolean = false,
    val buzzRelay: Int = 0,
    val buzzRelayName: String = "Gate",
    val relays: List<WidgetRelayEntry> = emptyList(),
    val unitCode: String? = null,
    val busy: Boolean = false,
    val cooldownSeconds: Int = 0,
    val liveRelaysUnavailable: Boolean = false,
    val systemFamily: String = GateSystemFamilies.SERIES30,
    val connType: String = GateConnTypes.DEFAULT,
    val tapToActOnly: Boolean = false,
) {
    companion object {
        const val TONE_NEUTRAL = "neutral"
        const val TONE_SUCCESS = "success"
        const val TONE_WARNING = "warning"
        const val TONE_ERROR = "error"
    }
}

sealed interface WidgetBuzzOutcome {
    data class Opened(
        val message: String,
        val cooldownSeconds: Int? = null,
        val alreadyOpen: Boolean = false,
    ) : WidgetBuzzOutcome
    data class Failed(
        val message: String,
        val outcomeCode: String = "error",
    ) : WidgetBuzzOutcome
}

/**
 * Pure network/state resolver used by Glance `CoroutineWorker`s and tested directly against `MockWebServer`.
 */
// True when a relay index falls within the valid range for the given gate system family.
fun isValidRelayForFamily(relay: Int, systemFamily: String?): Boolean =
    relay in 0..maxRelayIndexFor(systemFamily)

// Filters and caps widget relay entries to the given gate system family's relay bounds (0..7 for 1812).
fun filterWidgetRelaysForFamily(
    relays: List<WidgetRelayEntry>,
    systemFamily: String?,
): List<WidgetRelayEntry> = relays
    .filter { isValidRelayForFamily(it.relay, systemFamily) }
    .take(relayCountFor(systemFamily))

object GateWidgetRepository {

    suspend fun fetchSnapshot(
        sessionStorage: SessionStorage,
        api: DoorkingApi,
        knownGatePhone: String? = null,
        knownSystemFamily: String? = null,
        knownConnType: String? = null,
    ): GateWidgetSnapshot {
        val stored = sessionStorage.awaitLoaded()
        if (stored.sessionToken.isNullOrBlank() || stored.serverUrl.isBlank()) {
            return GateWidgetSnapshot()
        }

        val session = runCatching { api.getSession() }.getOrElse { err ->
            if (err is CancellationException) throw err
            if (err is ServerNotConfiguredException) return GateWidgetSnapshot()
            return GateWidgetSnapshot(
                signedIn = true,
                gatePhone = stored.lastGatePhone.orEmpty(),
                gateName = "Doorking Gate",
                subtitle = ApiClientFactory.parseErrorMessage(err),
                statusText = "Offline",
                statusTone = GateWidgetSnapshot.TONE_WARNING,
            )
        }

        if (!session.loggedIn) {
            sessionStorage.clearSessionToken()
            return GateWidgetSnapshot()
        }

        val listedGate = if (session.gate?.phoneNumber.isNullOrBlank() && stored.lastGatePhone.isNullOrBlank()) {
            runCatching { api.listGates().gates.firstOrNull() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        } else {
            null
        }
        val phone = session.gate?.phoneNumber
            ?: stored.lastGatePhone
            ?: listedGate?.phoneNumber

        if (phone.isNullOrBlank()) {
            return GateWidgetSnapshot(
                signedIn = true,
                gateName = "Doorking Gate",
                subtitle = session.user,
                statusText = "No gate",
                statusTone = GateWidgetSnapshot.TONE_NEUTRAL,
            )
        }

        val sessionFamily = session.gate?.takeIf { it.phoneNumber == phone }?.systemFamily
        val listedFamily = listedGate?.takeIf { it.phoneNumber == phone }?.systemFamily
        val knownMeta: Pair<String, String?>? = when {
            sessionFamily != null -> sessionFamily to session.gate?.connType
            listedFamily != null -> listedFamily to listedGate.connType
            knownGatePhone == phone && knownSystemFamily != null -> knownSystemFamily to knownConnType
            else -> null
        }
        val canFetchPortal = session.isResidentOnly || session.hasPortalUnit
        val canPrefetchStatus = canFetchPortal && knownMeta != null && !isManualRelayRefreshOnly(knownMeta.first, knownMeta.second)
        val (portalMe, prefetchedStatus) = when {
            !canFetchPortal -> null to null
            canPrefetchStatus -> coroutineScope {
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
            }
            else -> {
                val me = runCatching { api.getPortalMe(phone) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                me to null
            }
        }
        val systemFamily = portalMe?.gate?.systemFamily ?: GateSystemFamilies.SERIES30
        val connType = portalMe?.gate?.connType ?: GateConnTypes.DEFAULT
        val tapToActOnly = portalMe != null && isManualRelayRefreshOnly(systemFamily, connType)
        val status = when {
            portalMe == null || tapToActOnly -> null
            canPrefetchStatus -> prefetchedStatus
            else -> runCatching { api.getPortalStatus(phone) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }

        if (
            portalMe != null &&
            !GateConnTypes.liveRelaysAvailable(portalMe.gate.capabilities, status)
        ) {
            return GateWidgetSnapshot(
                signedIn = true,
                gatePhone = phone,
                gateName = portalMe.gate.siteName.ifBlank { phone },
                subtitle = GateConnTypes.BUZZ_UNAVAILABLE_MESSAGE,
                statusText = "Unavailable",
                statusTone = GateWidgetSnapshot.TONE_NEUTRAL,
                canBuzz = false,
                unitCode = portalMe.unit.directoryCode,
                liveRelaysUnavailable = true,
                systemFamily = systemFamily,
                connType = connType,
                tapToActOnly = tapToActOnly,
            )
        }

        if (portalMe != null && portalMe.portal.buzzEnabled && portalMe.portal.buzzRelayLabels.isNotEmpty()) {
            val rawRelayEntries = portalMe.portal.buzzRelayLabels.map {
                WidgetRelayEntry(
                    relay = it.relay,
                    name = it.name.ifBlank { "Relay ${it.relay}" },
                )
            }
            val relayEntries = filterWidgetRelaysForFamily(rawRelayEntries, systemFamily)
            if (relayEntries.isNotEmpty()) {
                val primaryRelay = relayEntries.first()
                val cooldownSeconds = if (tapToActOnly) 0 else (status?.cooldownSeconds ?: 0).coerceAtLeast(0)
                val (statusText, statusTone) = when {
                    tapToActOnly -> "Unknown" to GateWidgetSnapshot.TONE_NEUTRAL
                    status != null && !status.available -> {
                        val pct = status.percent?.let { " $it%" } ?: ""
                        "Busy$pct" to GateWidgetSnapshot.TONE_WARNING
                    }
                    cooldownSeconds > 0 -> {
                        "Wait ${cooldownSeconds}s" to GateWidgetSnapshot.TONE_NEUTRAL
                    }
                    else -> "Ready" to GateWidgetSnapshot.TONE_SUCCESS
                }
                return GateWidgetSnapshot(
                    signedIn = true,
                    gatePhone = phone,
                    gateName = portalMe.gate.siteName.ifBlank { phone },
                    subtitle = "Unit ${portalMe.unit.directoryCode} · ${portalMe.unit.name}",
                    statusText = statusText,
                    statusTone = statusTone,
                    canBuzz = tapToActOnly || (status?.available != false && cooldownSeconds == 0),
                    buzzRelay = primaryRelay.relay,
                    buzzRelayName = primaryRelay.name,
                    relays = relayEntries,
                    unitCode = portalMe.unit.directoryCode,
                    cooldownSeconds = cooldownSeconds,
                    systemFamily = systemFamily,
                    connType = connType,
                    tapToActOnly = tapToActOnly,
                )
            }
        }

        val gateTitle = session.gate?.siteName?.ifBlank { phone } ?: phone
        val roleLabel = session.gate?.role.orEmpty().replaceFirstChar(Char::uppercase).ifBlank { "Staff" }
        return GateWidgetSnapshot(
            signedIn = true,
            gatePhone = phone,
            gateName = gateTitle,
            subtitle = "${session.user} · $roleLabel",
            statusText = "Open app",
            statusTone = GateWidgetSnapshot.TONE_NEUTRAL,
            canBuzz = false,
        )
    }

    suspend fun buzz(
        api: DoorkingApi,
        gatePhone: String,
        relay: Int,
        relayName: String,
        unitCode: String? = null,
        noInteractiveStepUp: String? = "1",
    ): WidgetBuzzOutcome {
        return try {
            val res = api.portalBuzz(
                phone = gatePhone,
                body = BuzzRequest(relay = relay, code = unitCode),
                noInteractiveStepUp = noInteractiveStepUp,
            )
            if (!res.isSuccessful) {
                val raw = res.errorBody()?.string().orEmpty()
                val parsed = runCatching {
                    ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw)
                }.getOrNull()
                val msg = parsed?.error?.takeIf { it.isNotBlank() } ?: "Failed (HTTP ${res.code()})"
                val outcomeCode = when {
                    res.code() == 403 && parsed?.stepUp == true -> "step_up"
                    res.code() == 409 || res.code() == 429 || res.code() == 503 -> "busy"
                    else -> "error"
                }
                WidgetBuzzOutcome.Failed(msg, outcomeCode = outcomeCode)
            } else {
                val body = res.body()
                val alreadyOpen = body?.alreadyOpen == true
                WidgetBuzzOutcome.Opened(
                    message = if (alreadyOpen) "$relayName already open" else "$relayName opened!",
                    cooldownSeconds = body?.cooldownSeconds?.coerceAtLeast(0),
                    alreadyOpen = alreadyOpen,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            WidgetBuzzOutcome.Failed(ApiClientFactory.parseErrorMessage(err))
        }
    }
}
