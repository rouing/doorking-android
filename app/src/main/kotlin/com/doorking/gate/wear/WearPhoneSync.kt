package com.doorking.gate.wear

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.auth.KeystoreTokenCipher
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.TokenCipher
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.auth.stripDefaultPort
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.wear.WearSessionSyncPayload
import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
internal data class WatchSessionRecord(
    val nodeId: String,
    val token: String,
    val sessionId: String = "",
    val expiresAt: String = "",
    val serverOrigin: String,
    val account: String,
) {
    fun isReusable(
        expectedOrigin: String,
        expectedAccount: String,
        nowMs: Long,
        expirySafetyMarginMs: Long = WearPhoneSyncHelper.EXPIRY_SAFETY_MARGIN_MS,
    ): Boolean {
        if (token.isBlank() || serverOrigin != expectedOrigin || account != expectedAccount) {
            return false
        }
        val expiresAtMs = runCatching { Instant.parse(expiresAt).toEpochMilli() }.getOrNull()
            ?: return false
        return expiresAtMs - nowMs > expirySafetyMarginMs
    }
}

@Serializable
internal data class PendingWatchRevocation(
    val serverOrigin: String,
    val token: String,
    val sessionId: String = "",
    val expiresAt: String = "",
) {
    fun isExpired(nowMs: Long): Boolean {
        if (expiresAt.isBlank()) return false
        val expiresAtMs = runCatching { Instant.parse(expiresAt).toEpochMilli() }.getOrNull() ?: return false
        return expiresAtMs <= nowMs
    }
}

@Serializable
internal data class PersistedWatchState(
    val sessions: Map<String, WatchSessionRecord> = emptyMap(),
    val pendingRevocations: List<PendingWatchRevocation> = emptyList(),
)

internal interface WatchStateBacking {
    fun read(): String?
    fun write(ciphertext: String?)
}

internal class SharedPrefsWatchStateBacking(context: Context) : WatchStateBacking {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(KEY_STATE_ENC, null)

    override fun write(ciphertext: String?) {
        prefs.edit {
            if (ciphertext == null) {
                remove(KEY_STATE_ENC)
            } else {
                putString(KEY_STATE_ENC, ciphertext)
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "doorking_wear_sessions"
        const val KEY_STATE_ENC = "state_enc"
    }
}

internal class EncryptedWatchStateStore(
    private val backing: WatchStateBacking,
    private val cipher: TokenCipher,
) {
    fun load(): PersistedWatchState {
        val encrypted = backing.read()?.takeIf { it.isNotBlank() } ?: return PersistedWatchState()
        val plaintext = cipher.decrypt(encrypted) ?: return PersistedWatchState()
        return runCatching {
            ApiClientFactory.json.decodeFromString<PersistedWatchState>(plaintext)
        }.getOrDefault(PersistedWatchState())
    }

    fun save(state: PersistedWatchState) {
        if (state.sessions.isEmpty() && state.pendingRevocations.isEmpty()) {
            backing.write(null)
            return
        }
        val encoded = ApiClientFactory.json.encodeToString(state)
        backing.write(cipher.encrypt(encoded))
    }
}

internal class WatchSessionCoordinator(
    private val store: EncryptedWatchStateStore,
    private val listConnectedNodes: suspend () -> List<String>,
    private val sendSessionMessage: suspend (nodeId: String, payload: ByteArray) -> Boolean,
    private val sendSignOutMessage: suspend (nodeId: String) -> Boolean,
    private val syncDiagnosticsOptIn: suspend (optIn: Boolean) -> Boolean,
    private val revokeToken: suspend (serverOrigin: String, token: String) -> Boolean,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onWarn: (String, Throwable) -> Unit = { msg, err -> Log.w(TAG, msg, err) },
) {
    private val mutex = Mutex()
    // Serializes mint -> deliver -> commit -> revoke across overlapping pushes without blocking clearAll().
    private val pushMutex = Mutex()

    suspend fun drainPendingRevocations(): Int {
        val nowMs = clockMs()
        val pending = mutex.withLock {
            val current = store.load()
            val active = current.pendingRevocations.filterNot { it.isExpired(nowMs) }
            if (active.size != current.pendingRevocations.size) {
                store.save(current.copy(pendingRevocations = active))
            }
            active
        }
        if (pending.isEmpty()) return 0

        val revoked = mutableSetOf<Pair<String, String>>()
        for (item in pending) {
            if (safeRevoke(item.serverOrigin, item.token)) {
                revoked += item.serverOrigin to item.token
            }
        }
        if (revoked.isEmpty()) return 0

        mutex.withLock {
            val current = store.load()
            val remaining = current.pendingRevocations.filterNot {
                (it.serverOrigin to it.token) in revoked || it.isExpired(clockMs())
            }
            if (remaining.size != current.pendingRevocations.size) {
                store.save(current.copy(pendingRevocations = remaining))
            }
        }
        return revoked.size
    }

    suspend fun pushToWatches(
        sessionStore: SessionStorage,
        api: DoorkingApi,
        gateName: String = "",
        forceRefresh: Boolean = false,
        explicitNodeIds: List<String>? = null,
    ): Int = pushMutex.withLock {
        drainPendingRevocations()

        val targetNodes = explicitNodeIds?.filter { it.isNotBlank() }?.distinct()
            ?: listConnectedNodes()
        if (targetNodes.isEmpty()) return@withLock 0

        val current = sessionStore.currentState().let { st ->
            if (st.loaded) st else sessionStore.awaitLoaded()
        }
        val serverUrl = current.serverUrl.trim()
        val phoneToken = current.sessionToken?.takeIf { it.isNotBlank() }
        if (serverUrl.isBlank() || phoneToken == null) {
            return@withLock 0
        }
        val serverOrigin = WearPhoneSyncHelper.canonicalOrigin(serverUrl)
        val accountKey = WearPhoneSyncHelper.sha256Hex(phoneToken)

        syncDiagnosticsOptIn(current.crashlyticsEnabled)

        var syncedCount = 0
        for (nodeId in targetNodes) {
            val existing = mutex.withLock { store.load().sessions[nodeId] }
            val canReuse = !forceRefresh && existing != null &&
                existing.isReusable(serverOrigin, accountKey, clockMs())

            if (canReuse) {
                val payload = encodePayload(
                    serverUrl = serverUrl,
                    watchToken = existing.token,
                    lastGatePhone = current.lastGatePhone.orEmpty(),
                    gateName = gateName,
                    diagnosticsOptIn = current.crashlyticsEnabled,
                )
                if (sendSessionMessage(nodeId, payload)) {
                    syncedCount++
                }
                continue
            }

            val minted = try {
                api.mintWatchToken()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                onWarn("mintWatchToken failed", err)
                continue
            }
            val watchToken = minted.token.trim()
            if (watchToken.isBlank()) continue

            val newRecord = WatchSessionRecord(
                nodeId = nodeId,
                token = watchToken,
                sessionId = minted.sessionId,
                expiresAt = minted.expiresAt,
                serverOrigin = serverOrigin,
                account = accountKey,
            )
            val payload = encodePayload(
                serverUrl = serverUrl,
                watchToken = watchToken,
                lastGatePhone = current.lastGatePhone.orEmpty(),
                gateName = gateName,
                diagnosticsOptIn = current.crashlyticsEnabled,
            )

            // Deliver first so a failed transfer never revokes the watch's active session.
            val delivered = sendSessionMessage(nodeId, payload)
            if (!delivered) {
                revokeOrEnqueue(newRecord.serverOrigin, newRecord.token, newRecord.sessionId, newRecord.expiresAt)
                continue
            }

            // Re-check phone sign-out inside the state lock so a token minted just before clearAll() is never persisted.
            var signedOutDuringDelivery = false
            val replaced = mutex.withLock {
                if (sessionStore.currentSessionToken().isNullOrBlank()) {
                    signedOutDuringDelivery = true
                    null
                } else {
                    val state = store.load()
                    val prev = state.sessions[nodeId]
                    val nextSessions = state.sessions + (nodeId to newRecord)
                    store.save(state.copy(sessions = nextSessions))
                    prev
                }
            }
            if (signedOutDuringDelivery) {
                sendSignOutMessage(nodeId)
                revokeOrEnqueue(newRecord.serverOrigin, newRecord.token, newRecord.sessionId, newRecord.expiresAt)
                continue
            }
            if (replaced != null && replaced.token != newRecord.token) {
                revokeOrEnqueue(replaced.serverOrigin, replaced.token, replaced.sessionId, replaced.expiresAt)
            }
            syncedCount++
        }
        syncedCount
    }

    suspend fun clearAll() {
        val nowMs = clockMs()
        val toRevoke = mutex.withLock {
            val state = store.load()
            val combined = buildList {
                addAll(state.pendingRevocations)
                state.sessions.values.forEach { rec ->
                    add(PendingWatchRevocation(rec.serverOrigin, rec.token, rec.sessionId, rec.expiresAt))
                }
            }
                .distinctBy { it.serverOrigin to it.token }
                .filterNot { it.isExpired(nowMs) }
            // Persist pending revocations before network I/O so a crash/offline sign-out retries on next start.
            store.save(PersistedWatchState(sessions = emptyMap(), pendingRevocations = combined))
            combined
        }

        // Notify connected watches immediately before potentially slow server revocation calls.
        syncDiagnosticsOptIn(false)
        val nodes = listConnectedNodes()
        for (nodeId in nodes) {
            sendSignOutMessage(nodeId)
        }

        val revoked = mutableSetOf<Pair<String, String>>()
        for (item in toRevoke) {
            if (safeRevoke(item.serverOrigin, item.token)) {
                revoked += item.serverOrigin to item.token
            }
        }
        if (revoked.isNotEmpty()) {
            mutex.withLock {
                val current = store.load()
                val remaining = current.pendingRevocations.filterNot {
                    (it.serverOrigin to it.token) in revoked || it.isExpired(clockMs())
                }
                store.save(current.copy(pendingRevocations = remaining))
            }
        }
    }

    private suspend fun revokeOrEnqueue(
        serverOrigin: String,
        token: String,
        sessionId: String,
        expiresAt: String = "",
    ) {
        if (token.isBlank() || serverOrigin.isBlank()) return
        if (safeRevoke(serverOrigin, token)) return
        mutex.withLock {
            val state = store.load()
            if (state.pendingRevocations.none { it.serverOrigin == serverOrigin && it.token == token }) {
                store.save(
                    state.copy(
                        pendingRevocations = state.pendingRevocations +
                            PendingWatchRevocation(serverOrigin, token, sessionId, expiresAt),
                    ),
                )
            }
        }
    }

    private suspend fun safeRevoke(serverOrigin: String, token: String): Boolean = try {
        revokeToken(serverOrigin, token)
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Throwable) {
        onWarn("Revoke watch session failed", err)
        false
    }

    private fun encodePayload(
        serverUrl: String,
        watchToken: String,
        lastGatePhone: String,
        gateName: String,
        diagnosticsOptIn: Boolean,
    ): ByteArray = WearSyncProtocol.encodeSyncPayload(
        WearSessionSyncPayload(
            serverUrl = serverUrl,
            sessionToken = watchToken,
            lastGatePhone = lastGatePhone,
            gateName = gateName.trim(),
            syncedAtMs = clockMs(),
            diagnosticsOptIn = diagnosticsOptIn,
        ),
    )

    private companion object {
        const val TAG = "WearPhoneSync"
    }
}

/**
 * Pushes a device-scoped watch session minted via `POST /api/session/watch-token` (never the phone's
 * primary bearer token) to connected Wear OS watches via the Wearable Data Layer, persists encrypted
 * per-node session records and pending revocations, and revokes watch sessions via a dedicated plain
 * OkHttpClient (never the phone's AuthInterceptor).
 */
object WearPhoneSyncHelper {

    private const val TAG = "WearPhoneSync"
    private const val KEY_UPDATED_AT_MS = "updatedAtMs"
    internal const val EXPIRY_SAFETY_MARGIN_MS = 5L * 60L * 1_000L
    private val JSON_MEDIA_TYPE = "application/json".toMediaType()

    // Dedicated plain client without AuthInterceptor so a 401 on a watch token never clears the phone session.
    private val plainRevokeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val sharedCipher: TokenCipher by lazy { KeystoreTokenCipher() }

    @Volatile
    private var cachedCoordinator: WatchSessionCoordinator? = null

    private fun logIfUnexpected(action: String, err: Throwable) {
        val unavailable = err is ApiException && err.statusCode == ConnectionResult.API_UNAVAILABLE
        if (!unavailable) {
            Log.w(TAG, "$action failed", err)
        }
    }

    internal fun canonicalOrigin(serverUrl: String): String {
        val origin = serverOriginOf(serverUrl) ?: return serverUrl.trim().trimEnd('/')
        return stripDefaultPort(origin)
    }

    internal fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() ushr 4) and 0x0F).toString(16))
                append((b.toInt() and 0x0F).toString(16))
            }
        }
    }

    internal fun revokeWatchTokenHttp(
        client: OkHttpClient,
        serverOrigin: String,
        token: String,
    ): Boolean {
        val url = "${serverOrigin.trim().trimEnd('/')}/api/session"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .delete("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return client.newCall(request).execute().use { response ->
            response.code in 200..299 || response.code == 401 || response.code == 404
        }
    }

    private fun coordinatorFor(context: Context): WatchSessionCoordinator {
        cachedCoordinator?.let { return it }
        return synchronized(this) {
            cachedCoordinator?.let { return it }
            val appContext = context.applicationContext
            val store = EncryptedWatchStateStore(
                backing = SharedPrefsWatchStateBacking(appContext),
                cipher = sharedCipher,
            )
            WatchSessionCoordinator(
                store = store,
                listConnectedNodes = {
                    try {
                        Wearable.getNodeClient(appContext).connectedNodes.await().map { it.id }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        logIfUnexpected("connectedNodes", err)
                        emptyList()
                    }
                },
                sendSessionMessage = { nodeId, payload ->
                    try {
                        Wearable.getMessageClient(appContext).sendMessage(
                            nodeId,
                            WearSyncProtocol.PATH_SESSION_SYNC,
                            payload,
                        ).await()
                        true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        logIfUnexpected("sendMessage($nodeId)", err)
                        false
                    }
                },
                sendSignOutMessage = { nodeId ->
                    try {
                        Wearable.getMessageClient(appContext).sendMessage(
                            nodeId,
                            WearSyncProtocol.PATH_SIGN_OUT,
                            ByteArray(0),
                        ).await()
                        true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        logIfUnexpected("clearWatchSessions($nodeId)", err)
                        false
                    }
                },
                syncDiagnosticsOptIn = { optIn -> syncDiagnosticsOptInToWatch(appContext, optIn) },
                revokeToken = { origin, token -> revokeWatchTokenHttp(plainRevokeClient, origin, token) },
            ).also { cachedCoordinator = it }
        }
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
        } catch (err: Throwable) {
            logIfUnexpected("syncDiagnosticsOptInToWatch", err)
            false
        }
    }

    suspend fun drainPendingRevocations(context: Context): Int = withContext(Dispatchers.IO) {
        coordinatorFor(context).drainPendingRevocations()
    }

    suspend fun pushSessionToNode(
        context: Context,
        sessionStore: SessionStorage,
        api: DoorkingApi,
        nodeId: String,
        gateName: String = "",
        forceRefresh: Boolean = true,
    ): Boolean = withContext(Dispatchers.IO) {
        if (nodeId.isBlank()) return@withContext false
        coordinatorFor(context).pushToWatches(
            sessionStore = sessionStore,
            api = api,
            gateName = gateName,
            forceRefresh = forceRefresh,
            explicitNodeIds = listOf(nodeId),
        ) > 0
    }

    suspend fun pushSessionToWatches(
        context: Context,
        sessionStore: SessionStorage,
        api: DoorkingApi,
        gateName: String = "",
        forceRefresh: Boolean = false,
    ): Int = withContext(Dispatchers.IO) {
        coordinatorFor(context).pushToWatches(
            sessionStore = sessionStore,
            api = api,
            gateName = gateName,
            forceRefresh = forceRefresh,
        )
    }

    suspend fun clearWatchSessions(context: Context) = withContext(Dispatchers.IO) {
        coordinatorFor(context).clearAll()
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
        val api = runCatching { app.container.api }.getOrNull() ?: return
        app.appScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                WearPhoneSyncHelper.pushSessionToNode(
                    context = applicationContext,
                    sessionStore = sessionStorage,
                    api = api,
                    nodeId = sourceNodeId,
                    forceRefresh = true,
                )
            }
        }
    }
}
