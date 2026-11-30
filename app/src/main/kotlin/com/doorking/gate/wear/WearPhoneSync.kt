package com.doorking.gate.wear

import android.content.Context
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.wear.WearSessionSyncPayload
import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Pushes encrypted DoorKing server/session credentials to connected Wear OS watches via the
 * Wearable Data Layer MessageClient (Option A phone-to-watch sync) and clears watch sessions on
 * phone sign-out. Gracefully returns 0 when Wear OS Play Services are absent.
 */
object WearPhoneSyncHelper {

    suspend fun pushSessionToWatches(
        context: Context,
        sessionStore: SessionStorage,
        gateName: String = "",
    ): Int = withContext(Dispatchers.IO) {
        val current = sessionStore.currentState().let { st ->
            if (st.loaded) st else sessionStore.awaitLoaded()
        }
        val serverUrl = current.serverUrl.trim()
        val sessionToken = current.sessionToken?.trim().orEmpty()
        if (serverUrl.isBlank() || sessionToken.isBlank()) {
            return@withContext 0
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
 * taps "Sync from Phone" on their watch.
 */
class WearSessionSyncService : WearableListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        if (messageEvent.path != WearSyncProtocol.PATH_REQUEST_SYNC) return
        val app = application as? DoorkingApp ?: return
        val sessionStorage = runCatching { app.container.sessionStorage }.getOrNull() ?: return
        serviceScope.launch {
            WearPhoneSyncHelper.pushSessionToWatches(applicationContext, sessionStorage)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
