package com.doorking.gate.wear

import android.content.Context
import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

sealed interface WearPhoneSyncRequestResult {
    data object Sent : WearPhoneSyncRequestResult
    data object PhoneNotConnected : WearPhoneSyncRequestResult
    data object PhoneAppNotInstalled : WearPhoneSyncRequestResult
    data object SendFailed : WearPhoneSyncRequestResult
}

/**
 * Initiates an on-demand session sync request from the Wear OS watch to any connected phone node.
 */
object WearSyncClient {

    suspend fun requestSyncFromPhone(context: Context): WearPhoneSyncRequestResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val capabilityNodes = try {
            Wearable.getCapabilityClient(appContext)
                .getCapability(WearSyncProtocol.CAPABILITY_PHONE_APP, CapabilityClient.FILTER_REACHABLE)
                .await()
                .nodes
                .map { it.id }
                .filter { it.isNotBlank() }
                .distinct()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        val targetNodes = if (!capabilityNodes.isNullOrEmpty()) {
            capabilityNodes
        } else {
            val connectedNodes = try {
                Wearable.getNodeClient(appContext).connectedNodes.await()
                    .map { it.id }
                    .filter { it.isNotBlank() }
                    .distinct()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return@withContext WearPhoneSyncRequestResult.SendFailed
            }
            if (connectedNodes.isEmpty()) {
                return@withContext WearPhoneSyncRequestResult.PhoneNotConnected
            }
            if (capabilityNodes != null) {
                return@withContext WearPhoneSyncRequestResult.PhoneAppNotInstalled
            }
            connectedNodes
        }

        val messageClient = Wearable.getMessageClient(appContext)
        var sent = false
        for (nodeId in targetNodes) {
            try {
                messageClient.sendMessage(
                    nodeId,
                    WearSyncProtocol.PATH_REQUEST_SYNC,
                    ByteArray(0)
                ).await()
                sent = true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Try remaining target nodes.
            }
        }
        if (sent) WearPhoneSyncRequestResult.Sent else WearPhoneSyncRequestResult.SendFailed
    }
}
