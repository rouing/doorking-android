package com.doorking.gate.wear

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.auth.KeystoreTokenCipher
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.core.auth.TokenCipher
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.auth.stripDefaultPort
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateActionDecision
import com.doorking.gate.core.network.GateActionUseCase
import com.doorking.gate.core.network.errorBodyText
import com.doorking.gate.core.wear.WearSessionSyncPayload
import com.doorking.gate.core.wear.WearSyncProtocol
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.google.android.gms.wearable.WearableStatusCodes
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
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
import retrofit2.HttpException

internal fun formatWearableError(err: Throwable, fallback: String): String = when (err) {
    is ApiException -> when (err.statusCode) {
        WearableStatusCodes.TARGET_NODE_NOT_CONNECTED -> "Watch is not connected."
        CommonStatusCodes.TIMEOUT -> "Timed out reaching watch."
        ConnectionResult.API_UNAVAILABLE -> "Google Play Services Wear OS sync is unavailable on this phone."
        else -> fallback
    }

    else -> fallback
}

internal sealed interface WatchDiscoveryResult {
    data class Ready(val nodeIds: List<String>) : WatchDiscoveryResult
    data object NoConnectedWatch : WatchDiscoveryResult
    data object WatchAppNotInstalled : WatchDiscoveryResult
    data object WearableUnavailable : WatchDiscoveryResult
    data class Error(val reason: String) : WatchDiscoveryResult
}

sealed interface WatchSyncResult {
    data class Synced(val count: Int) : WatchSyncResult
    data class PartialSync(val syncedCount: Int, val failedCount: Int, val reason: String) : WatchSyncResult
    data object NotSignedIn : WatchSyncResult
    data object PhoneLocked : WatchSyncResult
    data object WearableUnavailable : WatchSyncResult
    data object NoPairedWatch : WatchSyncResult
    data object WatchAppNotInstalled : WatchSyncResult
    data class DiscoveryFailed(val reason: String) : WatchSyncResult
    data class TokenMintFailed(val reason: String) : WatchSyncResult
    data class DeliveryFailed(val reason: String) : WatchSyncResult

    fun userMessage(): String = when (this) {
        is Synced -> "Synced session to $count watch${if (count == 1) "" else "es"}."

        is PartialSync ->
            "Synced $syncedCount watch${if (syncedCount == 1) "" else "es"}; $failedCount failed: $reason"

        NotSignedIn -> "Sign in on your phone before syncing to a watch."

        PhoneLocked -> "Unlock DoorKing Gate on your phone, then sync again."

        WearableUnavailable -> "Wear OS services aren't available on this phone."

        NoPairedWatch -> "No paired Wear OS watch connected. Check Bluetooth or Wi-Fi."

        WatchAppNotInstalled ->
            "DoorKing Gate watch app not detected. Make sure both phone and watch apps are from the same source."

        is DiscoveryFailed -> "Could not check connected watches: $reason"

        is TokenMintFailed -> "Could not create a watch session: $reason"

        is DeliveryFailed -> "Could not deliver session to watch: $reason"
    }

    fun analyticsResult(): String = when (this) {
        is Synced -> "ok"
        is PartialSync -> "partial"
        NotSignedIn -> "not_signed_in"
        PhoneLocked -> "phone_locked"
        WearableUnavailable -> "wearable_unavailable"
        NoPairedWatch -> "no_watch"
        WatchAppNotInstalled -> "app_not_installed"
        is DiscoveryFailed -> "discovery_failed"
        is TokenMintFailed -> "token_mint_failed"
        is DeliveryFailed -> "delivery_failed"
    }
}

@Serializable
internal data class WatchSessionRecord(
    val nodeId: String,
    val token: String,
    val sessionId: String = "",
    val expiresAt: String = "",
    val serverOrigin: String,
    val account: String
) {
    fun isReusable(
        expectedOrigin: String,
        expectedAccount: String,
        nowMs: Long,
        expirySafetyMarginMs: Long = WearPhoneSyncHelper.EXPIRY_SAFETY_MARGIN_MS
    ): Boolean {
        if (token.isBlank() || serverOrigin != expectedOrigin || account != expectedAccount) {
            return false
        }
        val expiresAtMs = runCatchingNonFatal { Instant.parse(expiresAt).toEpochMilli() }.getOrNull()
            ?: return false
        return expiresAtMs - nowMs > expirySafetyMarginMs
    }
}

@Serializable
internal data class PendingWatchRevocation(
    val serverOrigin: String,
    val token: String,
    val sessionId: String = "",
    val expiresAt: String = ""
) {
    fun isExpired(nowMs: Long): Boolean {
        if (expiresAt.isBlank()) return false
        val expiresAtMs = runCatchingNonFatal { Instant.parse(expiresAt).toEpochMilli() }.getOrNull() ?: return false
        return expiresAtMs <= nowMs
    }
}

@Serializable
internal data class PersistedWatchState(
    val sessions: Map<String, WatchSessionRecord> = emptyMap(),
    val pendingRevocations: List<PendingWatchRevocation> = emptyList()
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

internal class EncryptedWatchStateStore(private val backing: WatchStateBacking, private val cipher: TokenCipher) {
    fun load(): PersistedWatchState {
        val encrypted = backing.read()?.takeIf { it.isNotBlank() } ?: return PersistedWatchState()
        val plaintext = cipher.decrypt(encrypted) ?: return PersistedWatchState()
        return runCatchingNonFatal {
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
    private val discoverTargetNodes: suspend () -> WatchDiscoveryResult,
    private val listConnectedNodes: suspend () -> List<String>,
    private val sendSessionMessage: suspend (nodeId: String, payload: ByteArray) -> String?,
    private val sendSignOutMessage: suspend (nodeId: String, signedOutAtMs: Long) -> Boolean,
    private val revokeToken: suspend (serverOrigin: String, token: String) -> Boolean,
    private val isPhoneUnlocked: () -> Boolean = { true },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val nextSyncStampMs: () -> Long,
    private val onWarn: (String, Throwable) -> Unit = { msg, err -> Log.w(TAG, msg, err) }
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
        explicitNodeIds: List<String>? = null
    ): Int = when (
        val result = pushToWatchesResult(
            sessionStore = sessionStore,
            api = api,
            gateName = gateName,
            forceRefresh = forceRefresh,
            explicitNodeIds = explicitNodeIds
        )
    ) {
        is WatchSyncResult.Synced -> result.count
        is WatchSyncResult.PartialSync -> result.syncedCount
        else -> 0
    }

    suspend fun pushToWatchesResult(
        sessionStore: SessionStorage,
        api: DoorkingApi,
        gateName: String = "",
        forceRefresh: Boolean = false,
        explicitNodeIds: List<String>? = null
    ): WatchSyncResult = pushMutex.withLock {
        drainPendingRevocations()

        val targetNodes = if (explicitNodeIds != null) {
            explicitNodeIds.filter { it.isNotBlank() }.distinct()
        } else {
            when (val discovery = discoverTargetNodes()) {
                is WatchDiscoveryResult.Ready -> discovery.nodeIds.filter { it.isNotBlank() }.distinct()
                WatchDiscoveryResult.NoConnectedWatch -> return@withLock WatchSyncResult.NoPairedWatch
                WatchDiscoveryResult.WatchAppNotInstalled -> return@withLock WatchSyncResult.WatchAppNotInstalled
                WatchDiscoveryResult.WearableUnavailable -> return@withLock WatchSyncResult.WearableUnavailable
                is WatchDiscoveryResult.Error -> return@withLock WatchSyncResult.DiscoveryFailed(discovery.reason)
            }
        }
        if (targetNodes.isEmpty()) return@withLock WatchSyncResult.NoPairedWatch

        val current = sessionStore.currentState().let { st ->
            if (st.loaded) st else sessionStore.awaitLoaded()
        }
        val serverUrl = current.serverUrl.trim()
        val phoneToken = current.sessionToken?.takeIf { it.isNotBlank() }
        if (serverUrl.isBlank() || phoneToken == null) {
            return@withLock WatchSyncResult.NotSignedIn
        }
        if (GateActionUseCase.evaluate(
                biometricLockEnabled = current.biometricLockEnabled,
                isUnlocked = isPhoneUnlocked()
            ) == GateActionDecision.REQUIRES_UNLOCK
        ) {
            return@withLock WatchSyncResult.PhoneLocked
        }
        val serverOrigin = WearPhoneSyncHelper.canonicalOrigin(serverUrl)
        val accountKey = WearPhoneSyncHelper.sha256Hex(phoneToken)

        fun readVerifiedCurrentState(): Pair<StoredAuthState?, WatchSyncResult?> {
            val fresh = sessionStore.currentState()
            val freshToken = fresh.sessionToken?.takeIf { it.isNotBlank() }
            val freshOrigin = fresh.serverUrl.trim()
                .takeIf { it.isNotBlank() }
                ?.let(WearPhoneSyncHelper::canonicalOrigin)
            if (freshToken == null || freshToken != phoneToken || freshOrigin != serverOrigin) {
                return null to WatchSyncResult.NotSignedIn
            }
            if (GateActionUseCase.evaluate(
                    biometricLockEnabled = fresh.biometricLockEnabled,
                    isUnlocked = isPhoneUnlocked()
                ) == GateActionDecision.REQUIRES_UNLOCK
            ) {
                return null to WatchSyncResult.PhoneLocked
            }
            return fresh to null
        }

        var syncedCount = 0
        var failedCount = 0
        var lastMintError: String? = null
        var lastDeliveryError: String? = null
        var lastError: String? = null
        for (nodeId in targetNodes) {
            val existing = mutex.withLock { store.load().sessions[nodeId] }
            val canReuse = !forceRefresh && existing != null &&
                existing.isReusable(serverOrigin, accountKey, clockMs())

            if (canReuse) {
                // Take stamp before reading state so ordering vs policy DataItems stays conservative.
                val stampMs = nextSyncStampMs()
                val (fresh, abort) = readVerifiedCurrentState()
                if (abort != null || fresh == null) {
                    return@withLock abort ?: WatchSyncResult.NotSignedIn
                }
                val payload = encodePayload(
                    serverUrl = fresh.serverUrl.trim(),
                    watchToken = existing.token,
                    lastGatePhone = fresh.lastGatePhone.orEmpty(),
                    gateName = gateName,
                    diagnosticsOptIn = fresh.crashlyticsEnabled,
                    biometricLockEnabled = fresh.biometricLockEnabled,
                    syncedAtMs = stampMs
                )
                val sendError = sendSessionMessage(nodeId, payload)
                if (sendError == null) {
                    syncedCount++
                } else {
                    failedCount++
                    lastDeliveryError = sendError
                    lastError = sendError
                }
                continue
            }

            val minted = try {
                api.mintWatchToken()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                onWarn("mintWatchToken failed", err)
                val reason = formatMintError(err)
                failedCount++
                lastMintError = reason
                lastError = reason
                continue
            }
            val watchToken = minted.token.trim()
            if (watchToken.isBlank()) {
                val reason = "Server returned an empty watch token."
                failedCount++
                lastMintError = reason
                lastError = reason
                continue
            }

            val newRecord = WatchSessionRecord(
                nodeId = nodeId,
                token = watchToken,
                sessionId = minted.sessionId,
                expiresAt = minted.expiresAt,
                serverOrigin = serverOrigin,
                account = accountKey
            )
            // Take stamp before reading state so ordering vs policy DataItems stays conservative.
            val stampMs = nextSyncStampMs()
            val (fresh, abort) = readVerifiedCurrentState()
            if (abort != null || fresh == null) {
                revokeOrEnqueue(newRecord.serverOrigin, newRecord.token, newRecord.sessionId, newRecord.expiresAt)
                return@withLock abort ?: WatchSyncResult.NotSignedIn
            }
            val payload = encodePayload(
                serverUrl = fresh.serverUrl.trim(),
                watchToken = watchToken,
                lastGatePhone = fresh.lastGatePhone.orEmpty(),
                gateName = gateName,
                diagnosticsOptIn = fresh.crashlyticsEnabled,
                biometricLockEnabled = fresh.biometricLockEnabled,
                syncedAtMs = stampMs
            )

            // Deliver first so a failed transfer never revokes the watch's active session.
            val sendError = sendSessionMessage(nodeId, payload)
            if (sendError != null) {
                failedCount++
                lastDeliveryError = sendError
                lastError = sendError
                revokeOrEnqueue(newRecord.serverOrigin, newRecord.token, newRecord.sessionId, newRecord.expiresAt)
                continue
            }

            // Re-check exact phone session token and origin inside the state lock so sign-out or
            // account switch during delivery never persists a watch token minted for a different session.
            var signedOutDuringDelivery = false
            val replaced = mutex.withLock {
                val latest = sessionStore.currentState()
                val currentToken = latest.sessionToken
                val currentOrigin = latest.serverUrl.trim()
                    .takeIf { it.isNotBlank() }
                    ?.let(WearPhoneSyncHelper::canonicalOrigin)
                if (currentToken.isNullOrBlank() || currentToken != phoneToken || currentOrigin != serverOrigin) {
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
                sendSignOutMessage(nodeId, nextSyncStampMs())
                revokeOrEnqueue(newRecord.serverOrigin, newRecord.token, newRecord.sessionId, newRecord.expiresAt)
                return@withLock WatchSyncResult.NotSignedIn
            }
            if (replaced != null && replaced.token != newRecord.token) {
                revokeOrEnqueue(replaced.serverOrigin, replaced.token, replaced.sessionId, replaced.expiresAt)
            }
            syncedCount++
        }
        when {
            syncedCount > 0 && failedCount == 0 -> WatchSyncResult.Synced(syncedCount)

            syncedCount > 0 && failedCount > 0 ->
                WatchSyncResult.PartialSync(syncedCount, failedCount, lastError ?: "Unknown error")

            lastMintError != null -> WatchSyncResult.TokenMintFailed(lastMintError)

            else -> WatchSyncResult.DeliveryFailed(lastDeliveryError ?: "Watch is unreachable.")
        }
    }

    suspend fun clearAll() {
        val nowMs = nextSyncStampMs()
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
        val nodes = listConnectedNodes()
        for (nodeId in nodes) {
            sendSignOutMessage(nodeId, nowMs)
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
        expiresAt: String = ""
    ) {
        if (token.isBlank() || serverOrigin.isBlank()) return
        if (safeRevoke(serverOrigin, token)) return
        mutex.withLock {
            val state = store.load()
            if (state.pendingRevocations.none { it.serverOrigin == serverOrigin && it.token == token }) {
                store.save(
                    state.copy(
                        pendingRevocations = state.pendingRevocations +
                            PendingWatchRevocation(serverOrigin, token, sessionId, expiresAt)
                    )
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
        biometricLockEnabled: Boolean,
        syncedAtMs: Long
    ): ByteArray = WearSyncProtocol.encodeSyncPayload(
        WearSessionSyncPayload(
            serverUrl = serverUrl,
            sessionToken = watchToken,
            lastGatePhone = lastGatePhone,
            gateName = gateName.trim(),
            syncedAtMs = syncedAtMs,
            diagnosticsOptIn = diagnosticsOptIn,
            biometricLockEnabled = biometricLockEnabled
        )
    )

    private fun formatMintError(err: Throwable): String = when (err) {
        is HttpException -> ApiClientFactory.parseApiError(
            raw = err.errorBodyText(),
            code = err.code(),
            fallback = "Server error"
        )

        is IOException -> err.message?.takeIf { it.isNotBlank() }?.let { "Network error: $it" } ?: "Network error"

        else -> err.message?.takeIf { it.isNotBlank() } ?: "Unknown error"
    }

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
    internal const val EXPIRY_SAFETY_MARGIN_MS = 5L * 60L * 1_000L
    private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    private val syncStampSeq = AtomicLong(0L)

    internal fun nextSyncStampMs(nowMs: Long = System.currentTimeMillis()): Long =
        syncStampSeq.updateAndGet { last -> maxOf(last + 1L, nowMs) }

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

    private fun isWearableUnavailable(err: Throwable): Boolean =
        err is ApiException && err.statusCode == ConnectionResult.API_UNAVAILABLE

    private fun logIfUnexpected(action: String, err: Throwable) {
        if (!isWearableUnavailable(err)) {
            Log.w(TAG, "$action failed", err)
        }
    }

    private suspend fun discoverTargetNodes(appContext: Context): WatchDiscoveryResult {
        val capabilityNodes = try {
            Wearable.getCapabilityClient(appContext)
                .getCapability(WearSyncProtocol.CAPABILITY_WEAR_APP, CapabilityClient.FILTER_REACHABLE)
                .await()
                .nodes
                .map { it.id }
                .filter { it.isNotBlank() }
                .distinct()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            if (isWearableUnavailable(err)) return WatchDiscoveryResult.WearableUnavailable
            logIfUnexpected("getCapability(${WearSyncProtocol.CAPABILITY_WEAR_APP})", err)
            null
        }
        if (!capabilityNodes.isNullOrEmpty()) return WatchDiscoveryResult.Ready(capabilityNodes)

        val connectedNodes = try {
            Wearable.getNodeClient(appContext)
                .connectedNodes
                .await()
                .map { it.id }
                .filter { it.isNotBlank() }
                .distinct()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            if (isWearableUnavailable(err)) return WatchDiscoveryResult.WearableUnavailable
            logIfUnexpected("connectedNodes", err)
            return WatchDiscoveryResult.Error(formatWearableError(err, "Wearable sync error"))
        }

        if (connectedNodes.isEmpty()) return WatchDiscoveryResult.NoConnectedWatch
        return if (capabilityNodes == null) {
            WatchDiscoveryResult.Ready(connectedNodes)
        } else {
            WatchDiscoveryResult.WatchAppNotInstalled
        }
    }

    internal fun canonicalOrigin(serverUrl: String): String {
        val origin = serverOriginOf(serverUrl) ?: return serverUrl.trim().trimEnd('/')
        return stripDefaultPort(origin)
    }

    internal fun sha256Hex(value: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))

    internal fun revokeWatchTokenHttp(client: OkHttpClient, serverOrigin: String, token: String): Boolean {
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
                cipher = sharedCipher
            )
            WatchSessionCoordinator(
                store = store,
                discoverTargetNodes = { discoverTargetNodes(appContext) },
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
                            payload
                        ).await()
                        null
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        logIfUnexpected("sendMessage($nodeId)", err)
                        formatWearableError(err, "Watch is unreachable.")
                    }
                },
                sendSignOutMessage = { nodeId, signedOutAtMs ->
                    try {
                        Wearable.getMessageClient(appContext).sendMessage(
                            nodeId,
                            WearSyncProtocol.PATH_SIGN_OUT,
                            WearSyncProtocol.encodeSignOutTimestamp(signedOutAtMs)
                        ).await()
                        true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        logIfUnexpected("clearWatchSessions($nodeId)", err)
                        false
                    }
                },
                revokeToken = { origin, token -> revokeWatchTokenHttp(plainRevokeClient, origin, token) },
                isPhoneUnlocked = { (appContext as? DoorkingApp)?.biometricUnlocked?.value == true },
                nextSyncStampMs = { nextSyncStampMs() }
            ).also { cachedCoordinator = it }
        }
    }

    suspend fun syncWatchPolicy(context: Context, diagnosticsOptIn: Boolean, biometricLockEnabled: Boolean?): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val putRequest = PutDataMapRequest.create(WearSyncProtocol.PATH_DIAGNOSTICS_OPT_IN).apply {
                    dataMap.putBoolean(WearSyncProtocol.KEY_DIAGNOSTICS_OPT_IN, diagnosticsOptIn)
                    if (biometricLockEnabled != null) {
                        dataMap.putBoolean(WearSyncProtocol.KEY_BIOMETRIC_LOCK, biometricLockEnabled)
                    }
                    dataMap.putLong(WearSyncProtocol.KEY_UPDATED_AT_MS, nextSyncStampMs())
                }.asPutDataRequest().setUrgent()
                Wearable.getDataClient(context.applicationContext).putDataItem(putRequest).await()
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                logIfUnexpected("syncWatchPolicy", err)
                false
            }
        }

    suspend fun drainPendingRevocations(context: Context): Int = withContext(Dispatchers.IO) {
        coordinatorFor(context).drainPendingRevocations()
    }

    suspend fun pushSessionToNodeResult(
        context: Context,
        sessionStore: SessionStorage,
        api: DoorkingApi,
        nodeId: String,
        gateName: String = "",
        forceRefresh: Boolean = true
    ): WatchSyncResult = withContext(Dispatchers.IO) {
        if (nodeId.isBlank()) return@withContext WatchSyncResult.NoPairedWatch
        coordinatorFor(context).pushToWatchesResult(
            sessionStore = sessionStore,
            api = api,
            gateName = gateName,
            forceRefresh = forceRefresh,
            explicitNodeIds = listOf(nodeId)
        )
    }

    suspend fun pushSessionToWatches(
        context: Context,
        sessionStore: SessionStorage,
        api: DoorkingApi,
        gateName: String = "",
        forceRefresh: Boolean = false
    ): WatchSyncResult = withContext(Dispatchers.IO) {
        coordinatorFor(context).pushToWatchesResult(
            sessionStore = sessionStore,
            api = api,
            gateName = gateName,
            forceRefresh = forceRefresh
        )
    }

    internal suspend fun sendSyncError(context: Context, nodeId: String, message: String) {
        if (nodeId.isBlank()) return
        runCatchingNonFatal {
            Wearable.getMessageClient(context.applicationContext).sendMessage(
                nodeId,
                WearSyncProtocol.PATH_SYNC_ERROR,
                WearSyncProtocol.encodeSyncError(message)
            ).await()
        }.onFailure { err ->
            logIfUnexpected("sendSyncError($nodeId)", err)
        }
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
        app.appScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                if (app.startupCrash != null) {
                    WearPhoneSyncHelper.sendSyncError(
                        applicationContext,
                        sourceNodeId,
                        "Open DoorKing Gate on your phone to finish setup."
                    )
                    return@withContext
                }
                val sessionStorage = runCatchingNonFatal { app.container.sessionStorage }.getOrNull()
                val api = runCatchingNonFatal { app.container.api }.getOrNull()
                if (sessionStorage == null || api == null) {
                    WearPhoneSyncHelper.sendSyncError(
                        applicationContext,
                        sourceNodeId,
                        "Open DoorKing Gate on your phone and try again."
                    )
                    return@withContext
                }
                val result = WearPhoneSyncHelper.pushSessionToNodeResult(
                    context = applicationContext,
                    sessionStore = sessionStorage,
                    api = api,
                    nodeId = sourceNodeId,
                    forceRefresh = true
                )
                val delivered = result is WatchSyncResult.Synced ||
                    (result is WatchSyncResult.PartialSync && result.syncedCount > 0)
                if (!delivered) {
                    WearPhoneSyncHelper.sendSyncError(applicationContext, sourceNodeId, result.userMessage())
                }
            }
        }
    }
}
