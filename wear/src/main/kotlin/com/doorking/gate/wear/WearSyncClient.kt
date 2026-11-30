package com.doorking.gate.wear

import android.content.Context
import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Initiates an on-demand session sync request from the Wear OS watch to any connected phone node.
 */
object WearSyncClient {

    suspend fun requestSyncFromPhone(context: Context): Boolean = withContext(Dispatchers.IO) {
        val nodes = try {
            Wearable.getNodeClient(context.applicationContext).connectedNodes.await()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return@withContext false
        }
        if (nodes.isEmpty()) return@withContext false

        val messageClient = Wearable.getMessageClient(context.applicationContext)
        var sent = false
        for (node in nodes) {
            try {
                messageClient.sendMessage(
                    node.id,
                    WearSyncProtocol.PATH_REQUEST_SYNC,
                    ByteArray(0),
                ).await()
                sent = true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Try remaining connected nodes.
            }
        }
        sent
    }
}
