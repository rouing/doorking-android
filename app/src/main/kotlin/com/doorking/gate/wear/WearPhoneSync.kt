package com.doorking.gate.wear

import android.content.Context
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.wear.WearSessionSyncPayload
import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Pushes encrypted DoorKing server/session credentials to connected Wear OS watches via the
 * Wearable Data Layer MessageClient (Option A phone-to-watch sync), persists diagnostics opt-in
 * durably via DataClient so offline watches receive opt-out updates on reconnect, and clears watch
 * sessions on phone sign-out. Gracefully returns 0/false when Wear OS Play Services are absent.
 */
object WearPhoneSyncHelper {

    private const val KEY_UPDATED_AT_MS = "updatedAtMs"

    private suspend fun buildSyncPayload(
        sessionStore: SessionStorage,
        gateName: String,
    ): Pair<ByteArray, Boolean>? {
        val current = sessionStore.currentState().let { st ->
            if (st.loaded) st else sessionStore.awaitLoaded()
        }
        val serverUrl = current.serverUrl.trim()
        val sessionToken = current.sessionToken?.trim().orEmpty()
        if (serverUrl.isBlank() || sessionToken.isBlank()) {
            return null
        }

        val payload = WearSyncProtocol.encodeSyncPayload(
            WearSessionSyncPayload(
                serverUrl = serverUrl,
                sessionToken = sessionToken,
                lastGatePhone = current.lastGatePhone.orEmpty(),
                gateName = gateName.trim(),
                syncedAtMs = System.currentTimeMillis(),
                diagnosticsOptIn = current.crashlyticsEnabled,
            ),
        )
        return payload to current.crashlyticsEnabled
    }

    suspend fun syncDiagnosticsOptInToWatch(
        context: Context,
        optIn: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val putRequest = PutDataMapRequest.create(WearSyncProtocol.PATH_DIAGNOSTICS_OPT_IN).apply {
                dataMap.putBoolean(WearSyncProtocol.KEY_DIAGNOSTICS_OPT_IN, optIn)
                dataMap.putLong(KEY_UPDATED_AT_MS, System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(context.applicationContext).putDataItem(putRequest).await()
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun pushSessionToNode(
        context: Context,
        sessionStore: SessionStorage,
        nodeId: String,
        gateName: String = "",
    ): Boolean = withContext(Dispatchers.IO) {
        if (nodeId.isBlank()) return@withContext false
        val (payload, diagnosticsOptIn) = buildSyncPayload(sessionStore, gateName) ?: return@withContext false
        syncDiagnosticsOptInToWatch(context, diagnosticsOptIn)
        try {
            Wearable.getMessageClient(context.applicationContext).sendMessage(
                nodeId,
                WearSyncProtocol.PATH_SESSION_SYNC,
                payload,
            ).await()
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun pushSessionToWatches(
        context: Context,
        sessionStore: SessionStorage,
        gateName: String = "",
    ): Int = withContext(Dispatchers.IO) {
        val (payload, diagnosticsOptIn) = buildSyncPayload(sessionStore, gateName) ?: return@withContext 0
        syncDiagnosticsOptInToWatch(context, diagnosticsOptIn)

        val nodes = try {
            Wearable.getNodeClient(context.applicationContext).connectedNodes.await()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return@withContext 0
        }
        if (nodes.isEmpty()) return@withContext 0

        val messageClient = Wearable.getMessageClient(context.applicationContext)
        var syncedCount = 0
        for (node in nodes) {
            try {
                messageClient.sendMessage(
                    node.id,
                    WearSyncProtocol.PATH_SESSION_SYNC,
                    payload,
                ).await()
                syncedCount++
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Skip unreachable or incompatible node and continue syncing others.
            }
        }
        syncedCount
    }

    suspend fun clearWatchSessions(context: Context) = withContext(Dispatchers.IO) {
        syncDiagnosticsOptInToWatch(context, false)
        val nodes = try {
            Wearable.getNodeClient(context.applicationContext).connectedNodes.await()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return@withContext
        }
        if (nodes.isEmpty()) return@withContext

        val messageClient = Wearable.getMessageClient(context.applicationContext)
        for (node in nodes) {
            try {
                messageClient.sendMessage(
                    node.id,
                    WearSyncProtocol.PATH_SIGN_OUT,
                    ByteArray(0),
                ).await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort sign-out notification.
            }
        }
    }
}

/**
 * Responds to `/doorking/request_sync` messages initiated by the Wear OS companion app when the user
 * taps "Sync from Phone" on their watch, replying strictly to the requesting node on [DoorkingApp.appScope].
 */
class WearSessionSyncService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        if (messageEvent.path != WearSyncProtocol.PATH_REQUEST_SYNC) return
        val sourceNodeId = messageEvent.sourceNodeId
        if (sourceNodeId.isBlank()) return
        val app = application as? DoorkingApp ?: return
        if (app.startupCrash != null) return
        val sessionStorage = runCatching { app.container.sessionStorage }.getOrNull() ?: return
        app.appScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                WearPhoneSyncHelper.pushSessionToNode(
                    context = applicationContext,
                    sessionStore = sessionStorage,
                    nodeId = sourceNodeId,
                )
            }
        }
    }
}
