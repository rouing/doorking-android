package com.doorking.gate.widget

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.PortalBuzzClient
import com.doorking.gate.core.network.PortalBuzzResult
import com.doorking.gate.core.network.ServerNotConfiguredException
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
        val cooldownSeconds: Int,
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

object GateWidgetRepository {

    suspend fun fetchSnapshot(
        sessionStorage: SessionStorage,
        api: DoorkingApi,
        knownGatePhone: String? = null,
        knownTapToActOnly: Boolean? = null,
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

        val sessionGate = session.gate
        val knownManualOnly: Boolean? = when {
            sessionGate?.phoneNumber == phone -> sessionGate.capabilities.manualRelayRefreshOnly
            listedGate?.phoneNumber == phone -> listedGate.capabilities.manualRelayRefreshOnly
            knownGatePhone == phone -> knownTapToActOnly
            else -> null
        }
        val canFetchPortal = session.isResidentOnly || session.hasPortalUnit
        val canPrefetchStatus = canFetchPortal && knownManualOnly == false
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
        val tapToActOnly = portalMe != null && portalMe.gate.capabilities.manualRelayRefreshOnly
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
                subtitle = GateConnTypes.residentBuzzUnavailableMessage(portalMe.gate.capabilities),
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
            val allowedRelays = GateRelayFilter.filter(
                portalMe.gate.capabilities,
                rawRelayEntries.map { it.relay },
            ).toHashSet()
            val relayEntries = rawRelayEntries.filter { it.relay in allowedRelays }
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
    ): WidgetBuzzOutcome = when (val result = PortalBuzzClient(api).buzz(gatePhone, relay, unitCode)) {
        is PortalBuzzResult.Opened -> WidgetBuzzOutcome.Opened(
            message = if (result.alreadyOpen) "$relayName already open" else "$relayName opened!",
            cooldownSeconds = result.cooldownSeconds.coerceAtLeast(0),
            alreadyOpen = result.alreadyOpen,
        )
        PortalBuzzResult.RequiresStepUp -> WidgetBuzzOutcome.Failed(
            message = "Confirm in app",
            outcomeCode = "step_up",
        )
        is PortalBuzzResult.Busy -> WidgetBuzzOutcome.Failed(result.message, outcomeCode = "busy")
        is PortalBuzzResult.Failed -> WidgetBuzzOutcome.Failed(result.message, outcomeCode = "error")
    }
}
