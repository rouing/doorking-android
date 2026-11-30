package com.doorking.gate.wear

import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Receives Option A Wearable Data Layer sync and sign-out messages pushed from the paired phone.
 */
class WearSyncListenerService : WearableListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        val app = application as? WearDoorkingApp ?: return
        when (messageEvent.path) {
            WearSyncProtocol.PATH_SESSION_SYNC -> {
                val payload = WearSyncProtocol.decodeSyncPayload(messageEvent.data) ?: return
                serviceScope.launch {
                    app.sessionStorage.setServerUrl(payload.serverUrl)
                    app.sessionStorage.saveSessionToken(payload.sessionToken)
                    app.sessionStorage.setCrashlyticsEnabled(payload.diagnosticsOptIn)
                    WearFirebaseHelper.setDiagnosticsOptIn(applicationContext, payload.diagnosticsOptIn)
                    if (payload.lastGatePhone.isNotBlank()) {
                        app.sessionStorage.setLastGatePhone(payload.lastGatePhone)
                    }
                    app.repository.seedLinkedGate(payload.lastGatePhone, payload.gateName)
                    runCatching { app.repository.loadGateData() }
                    app.notifySessionUpdated()
                }
            }
            WearSyncProtocol.PATH_SIGN_OUT -> {
                serviceScope.launch {
                    app.sessionStorage.setCrashlyticsEnabled(false)
                    WearFirebaseHelper.setDiagnosticsOptIn(applicationContext, false)
                    app.repository.handleSignOut()
                    app.notifySessionUpdated()
                }
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
