package com.doorking.gate.wear

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.wear.WearSessionSyncPayload
import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Ordering timestamps shared across [WearSyncListenerService] callbacks; always accessed under
 * [WearGateRepository.sessionMutex] so sync, policy, sign-out, 401 clears, and cache writes
 * serialize on a single lock.
 */
internal data class WearPolicy(val updatedAtMs: Long, val diagnosticsOptIn: Boolean, val biometricLockEnabled: Boolean?)

internal data class StampedFlag(val updatedAtMs: Long, val enabled: Boolean)

internal class WearSyncWatermark {
    var lastSyncedAtMs: Long = 0L
    var lastSignedOutAtMs: Long = 0L
    var diagnostics: StampedFlag? = null
    var biometricLock: StampedFlag? = null
}

private sealed interface PendingPolicyEvent {
    data class Changed(val policy: WearPolicy) : PendingPolicyEvent
    data object Deleted : PendingPolicyEvent
}

internal suspend fun handleWearSessionSync(
    watermark: WearSyncWatermark,
    payload: WearSessionSyncPayload,
    sessionStorage: SessionStorage,
    repository: WearGateRepository,
    notifier: WearSessionNotifier
): Boolean = withContext(NonCancellable) {
    val applied = repository.sessionMutex.withLock {
        if (payload.syncedAtMs < watermark.lastSignedOutAtMs) {
            return@withLock false
        }
        if (payload.syncedAtMs > 0L && payload.syncedAtMs < watermark.lastSyncedAtMs) {
            return@withLock false
        }
        val expectedOrigin = serverOriginOf(payload.serverUrl) ?: return@withLock false
        val diagnostics = watermark.diagnostics?.takeIf { it.updatedAtMs >= payload.syncedAtMs }
            ?: StampedFlag(payload.syncedAtMs, payload.diagnosticsOptIn)
        val lock = watermark.biometricLock?.takeIf { it.updatedAtMs >= payload.syncedAtMs }
            ?: StampedFlag(payload.syncedAtMs, payload.biometricLockEnabled)
        val previousLock = sessionStorage.currentState().biometricLockEnabled
        sessionStorage.setServerUrl(payload.serverUrl)
        // Write biometric lock before saving the token so observers never see a newly linked token unlocked.
        sessionStorage.setBiometricLockEnabled(lock.enabled)
        val saved = sessionStorage.saveSessionToken(payload.sessionToken, expectedOrigin)
        if (!saved) {
            sessionStorage.setBiometricLockEnabled(previousLock)
            return@withLock false
        }
        // A 401 clear for the old token can land between the two writes and remove the lock.
        if (sessionStorage.currentState().biometricLockEnabled != lock.enabled) {
            sessionStorage.setBiometricLockEnabled(lock.enabled)
        }
        if (payload.syncedAtMs > watermark.lastSyncedAtMs) {
            watermark.lastSyncedAtMs = payload.syncedAtMs
        }
        watermark.diagnostics = diagnostics
        watermark.biometricLock = lock
        sessionStorage.setCrashlyticsEnabled(diagnostics.enabled)
        if (payload.lastGatePhone.isNotBlank()) {
            sessionStorage.setLastGatePhone(payload.lastGatePhone)
        }
        repository.seedLinkedGateLocked(payload.lastGatePhone, payload.gateName, expectedToken = payload.sessionToken)
        true
    }
    if (!applied) return@withContext false
    runCatchingNonFatal { repository.loadGateData() }
    repository.sessionMutex.withLock {
        notifier.notifySessionUpdated()
    }
    true
}

internal suspend fun handleWearSignOut(
    watermark: WearSyncWatermark,
    sessionStorage: SessionStorage,
    repository: WearGateRepository,
    signedOutAtMs: Long = 0L
): Boolean = withContext(NonCancellable) {
    repository.sessionMutex.withLock {
        if (signedOutAtMs > 0L && signedOutAtMs < watermark.lastSyncedAtMs) {
            return@withLock false
        }
        if (signedOutAtMs > watermark.lastSignedOutAtMs) {
            watermark.lastSignedOutAtMs = signedOutAtMs
        } else if (signedOutAtMs <= 0L && watermark.lastSyncedAtMs > watermark.lastSignedOutAtMs) {
            watermark.lastSignedOutAtMs = watermark.lastSyncedAtMs
        }
        sessionStorage.setBiometricLockEnabled(false)
        sessionStorage.setCrashlyticsEnabled(false)
        repository.handleSignOutLocked()
        true
    }
}

internal suspend fun handleWearDiagnosticsOptIn(
    repository: WearGateRepository,
    optIn: Boolean,
    sessionStorage: SessionStorage,
    biometricLockEnabled: Boolean? = null,
    watermark: WearSyncWatermark = WearSyncWatermark(),
    updatedAtMs: Long = 0L,
    isDeleted: Boolean = false
): Boolean = withContext(NonCancellable) {
    // Until storage loads, a linked watch looks signed out and the update would be dropped.
    sessionStorage.awaitLoaded()
    repository.sessionMutex.withLock {
        val signedIn = !sessionStorage.currentSessionToken().isNullOrBlank()
        if (isDeleted) {
            watermark.diagnostics = StampedFlag(watermark.diagnostics?.updatedAtMs ?: 0L, enabled = false)
            if (signedIn) sessionStorage.setCrashlyticsEnabled(false)
            return@withLock signedIn
        }
        val newDiagnostics = optIn.takeIf { updatedAtMs >= (watermark.diagnostics?.updatedAtMs ?: 0L) }
        val newLock = biometricLockEnabled?.takeIf { updatedAtMs >= (watermark.biometricLock?.updatedAtMs ?: 0L) }
        if (newDiagnostics == null && newLock == null) return@withLock false
        if (newDiagnostics != null) watermark.diagnostics = StampedFlag(updatedAtMs, newDiagnostics)
        if (newLock != null) watermark.biometricLock = StampedFlag(updatedAtMs, newLock)
        if (!signedIn) return@withLock false
        if (newDiagnostics != null) sessionStorage.setCrashlyticsEnabled(newDiagnostics)
        if (newLock != null) sessionStorage.setBiometricLockEnabled(newLock)
        true
    }
}

/**
 * Receives Option A Wearable Data Layer sync, sign-out, and policy updates pushed from the paired
 * phone. Uses [WearDoorkingApp.appScope] with [NonCancellable] so
 * [WearableListenerService.onDestroy] never aborts an in-flight sync or sign-out.
 *
 * Diagnostics SDK consent writes flow exclusively through [WearDoorkingApp]'s single state
 * collector observing [SessionStorage.state].
 */
class WearSyncListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        val app = application as? WearDoorkingApp ?: return
        when (messageEvent.path) {
            WearSyncProtocol.PATH_SESSION_SYNC -> {
                val payload = WearSyncProtocol.decodeSyncPayload(messageEvent.data) ?: return
                app.appScope.launch(Dispatchers.IO) {
                    handleWearSessionSync(
                        watermark = sharedWatermark,
                        payload = payload,
                        sessionStorage = app.sessionStorage,
                        repository = app.repository,
                        notifier = app
                    )
                }
            }

            WearSyncProtocol.PATH_SIGN_OUT -> {
                val signedOutAtMs = WearSyncProtocol.decodeSignOutTimestamp(messageEvent.data) ?: 0L
                app.appScope.launch(Dispatchers.IO) {
                    handleWearSignOut(
                        watermark = sharedWatermark,
                        sessionStorage = app.sessionStorage,
                        repository = app.repository,
                        signedOutAtMs = signedOutAtMs
                    )
                }
            }

            WearSyncProtocol.PATH_SYNC_ERROR -> {
                val message = WearSyncProtocol.decodeSyncError(messageEvent.data) ?: return
                app.notifySyncError(message)
            }
        }
    }

    private companion object {
        val sharedWatermark = WearSyncWatermark()
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        super.onDataChanged(dataEvents)
        val app = application as? WearDoorkingApp ?: return
        // Extract values synchronously before DataEventBuffer is released upon method return.
        val updates = mutableListOf<PendingPolicyEvent>()
        for (event in dataEvents) {
            if (event.dataItem.uri.path != WearSyncProtocol.PATH_DIAGNOSTICS_OPT_IN) continue
            when (event.type) {
                DataEvent.TYPE_CHANGED -> {
                    val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                    val optIn = dataMap.getBoolean(WearSyncProtocol.KEY_DIAGNOSTICS_OPT_IN, false)
                    val lock = if (dataMap.containsKey(WearSyncProtocol.KEY_BIOMETRIC_LOCK)) {
                        dataMap.getBoolean(WearSyncProtocol.KEY_BIOMETRIC_LOCK, false)
                    } else {
                        null
                    }
                    val updatedAtMs = dataMap.getLong(WearSyncProtocol.KEY_UPDATED_AT_MS, 0L)
                    updates += PendingPolicyEvent.Changed(
                        WearPolicy(
                            updatedAtMs = updatedAtMs,
                            diagnosticsOptIn = optIn,
                            biometricLockEnabled = lock
                        )
                    )
                }

                DataEvent.TYPE_DELETED -> {
                    updates += PendingPolicyEvent.Deleted
                }
            }
        }
        if (updates.isEmpty()) return
        app.appScope.launch(Dispatchers.IO) {
            for (update in updates) {
                when (update) {
                    is PendingPolicyEvent.Changed -> handleWearDiagnosticsOptIn(
                        repository = app.repository,
                        optIn = update.policy.diagnosticsOptIn,
                        sessionStorage = app.sessionStorage,
                        biometricLockEnabled = update.policy.biometricLockEnabled,
                        watermark = sharedWatermark,
                        updatedAtMs = update.policy.updatedAtMs
                    )

                    PendingPolicyEvent.Deleted -> handleWearDiagnosticsOptIn(
                        repository = app.repository,
                        optIn = false,
                        sessionStorage = app.sessionStorage,
                        watermark = sharedWatermark,
                        isDeleted = true
                    )
                }
            }
        }
    }
}
