package com.doorking.gate.wear

import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Receives Option A Wearable Data Layer sync, sign-out, and diagnostics opt-in updates pushed from
 * the paired phone. Uses [WearDoorkingApp.appScope] with [NonCancellable] so
 * [WearableListenerService.onDestroy] never aborts an in-flight sync or sign-out.
 */
class WearSyncListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        val app = application as? WearDoorkingApp ?: return
        when (messageEvent.path) {
            WearSyncProtocol.PATH_SESSION_SYNC -> {
                val payload = WearSyncProtocol.decodeSyncPayload(messageEvent.data) ?: return
                app.appScope.launch(Dispatchers.IO) {
                    withContext(NonCancellable) {
                        app.sessionStorage.setServerUrl(payload.serverUrl)
                        app.sessionStorage.saveSessionToken(payload.sessionToken)
                        app.sessionStorage.setCrashlyticsEnabled(payload.diagnosticsOptIn)
                        WearFirebaseHelper.setDiagnosticsOptIn(
                            applicationContext,
                            payload.diagnosticsOptIn,
                        )
                        if (payload.lastGatePhone.isNotBlank()) {
                            app.sessionStorage.setLastGatePhone(payload.lastGatePhone)
                        }
                        app.repository.seedLinkedGate(payload.lastGatePhone, payload.gateName)
                        runCatching { app.repository.loadGateData() }
                        app.notifySessionUpdated()
                    }
                }
            }
            WearSyncProtocol.PATH_SIGN_OUT -> {
                app.appScope.launch(Dispatchers.IO) {
                    withContext(NonCancellable) {
                        app.sessionStorage.setCrashlyticsEnabled(false)
                        WearFirebaseHelper.setDiagnosticsOptIn(applicationContext, false)
                        app.repository.handleSignOut()
                        app.notifySessionUpdated()
                    }
                }
            }
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        super.onDataChanged(dataEvents)
        val app = application as? WearDoorkingApp ?: return
        // Extract values synchronously before DataEventBuffer is released upon method return.
        var diagnosticsOptInUpdate: Boolean? = null
        for (event in dataEvents) {
            if (event.dataItem.uri.path != WearSyncProtocol.PATH_DIAGNOSTICS_OPT_IN) continue
            diagnosticsOptInUpdate = when (event.type) {
                DataEvent.TYPE_CHANGED -> {
                    val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                    dataMap.getBoolean(WearSyncProtocol.KEY_DIAGNOSTICS_OPT_IN, false)
                }
                DataEvent.TYPE_DELETED -> false
                else -> diagnosticsOptInUpdate
            }
        }
        val optIn = diagnosticsOptInUpdate ?: return
        app.appScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                app.sessionStorage.setCrashlyticsEnabled(optIn)
                WearFirebaseHelper.setDiagnosticsOptIn(applicationContext, optIn)
            }
        }
    }
}
