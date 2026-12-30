package com.doorking.gate.wear

import com.doorking.gate.core.auth.TokenCipher
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.fakes.FakeSessionStorage
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.android.gms.wearable.WearableStatusCodes
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemoryWatchStateBacking : WatchStateBacking {
    private var stored: String? = null
    override fun read(): String? = stored
    override fun write(ciphertext: String?) {
        stored = ciphertext
    }
    fun raw(): String? = stored
}

private class ReversingTokenCipher : TokenCipher {
    override fun encrypt(plaintext: String): String = "enc:${plaintext.reversed()}"
    override fun decrypt(ciphertext: String): String? =
        if (ciphertext.startsWith("enc:")) ciphertext.removePrefix("enc:").reversed() else null
}

class WearPhoneSyncTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun json(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    private fun makeCoordinator(
        backing: WatchStateBacking,
        nodes: () -> List<String>,
        discoverNodes: (suspend () -> WatchDiscoveryResult)? = null,
        sendSession: suspend (String, ByteArray) -> String? = { _, _ -> null },
        sendSignOut: suspend (String) -> Boolean = { true },
        revokeToken: suspend (String, String) -> Boolean,
        isPhoneUnlocked: () -> Boolean = { true },
        clockMs: () -> Long = { Instant.parse("2026-12-22T12:00:00Z").toEpochMilli() }
    ) = WatchSessionCoordinator(
        store = EncryptedWatchStateStore(backing, ReversingTokenCipher()),
        discoverTargetNodes = discoverNodes ?: {
            val found = nodes()
            if (found.isEmpty()) WatchDiscoveryResult.NoConnectedWatch else WatchDiscoveryResult.Ready(found)
        },
        listConnectedNodes = { nodes() },
        sendSessionMessage = { id, payload -> sendSession(id, payload) },
        sendSignOutMessage = { id, _ -> sendSignOut(id) },
        revokeToken = { origin, token -> revokeToken(origin, token) },
        isPhoneUnlocked = isPhoneUnlocked,
        clockMs = clockMs,
        nextSyncStampMs = { WearPhoneSyncHelper.nextSyncStampMs(clockMs()) },
        onWarn = { _, _ -> }
    )

    private fun fastifyWatchTokenResponse(request: RecordedRequest, body: String): MockResponse {
        val contentType = request.getHeader("Content-Type")
        val rawBody = request.body.readUtf8()
        if (request.method != "POST" || contentType?.startsWith("application/json") != true || rawBody.isBlank()) {
            return json(415, """{"error":"JSON required"}""")
        }
        return json(200, body)
    }

    private fun newApiAndStorage(baseUrl: String, phoneToken: String = "dks_${"p".repeat(64)}") =
        FakeSessionStorage(initialServerUrl = baseUrl, initialToken = phoneToken).let { storage ->
            storage to ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        }

    @Test
    fun noConnectedNodesNeverMintsWatchToken() = runBlocking {
        val mintCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session/watch-token" -> {
                    mintCalls.incrementAndGet()
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_1","sessionId":"s1","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val coordinator = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { emptyList() },
            revokeToken = { _, _ -> true }
        )

        val count = coordinator.pushToWatches(storage, api)
        assertEquals(0, count)
        assertEquals(0, mintCalls.get())
    }

    @Test
    fun repeatAutoSyncReusesPersistedTokenWithoutReMinting() = runBlocking {
        val mintCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session/watch-token" -> {
                    val n = mintCalls.incrementAndGet()
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_$n","sessionId":"s$n","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val backing = InMemoryWatchStateBacking()
        val coordinator = makeCoordinator(
            backing = backing,
            nodes = { listOf("watch-a") },
            revokeToken = { _, _ -> true }
        )

        assertEquals(1, coordinator.pushToWatches(storage, api))
        assertEquals(1, coordinator.pushToWatches(storage, api))
        assertEquals(1, mintCalls.get())
        // Ciphertext stored on disk must never contain the raw token.
        assertFalse(backing.raw().orEmpty().contains("dks_watch_1"))

        // Account change (different phone token) forces a new watch token and revokes the old one.
        val revoked = mutableListOf<String>()
        val (otherStorage, otherApi) = newApiAndStorage(baseUrl, phoneToken = "dks_${"q".repeat(64)}")
        val coordinator2 = makeCoordinator(
            backing = backing,
            nodes = { listOf("watch-a") },
            revokeToken = { _, token ->
                revoked += token
                true
            }
        )
        assertEquals(1, coordinator2.pushToWatches(otherStorage, otherApi))
        assertEquals(2, mintCalls.get())
        assertEquals(listOf("dks_watch_1"), revoked)
    }

    @Test
    fun processRestartRevokesPersistedTokenOnSignOut() = runBlocking {
        val mintCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session/watch-token" -> {
                    val n = mintCalls.incrementAndGet()
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_$n","sessionId":"s$n","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val sharedBacking = InMemoryWatchStateBacking()
        val firstProcess = makeCoordinator(
            backing = sharedBacking,
            nodes = { listOf("watch-a") },
            revokeToken = { _, _ -> true }
        )
        assertEquals(1, firstProcess.pushToWatches(storage, api))

        val revoked = mutableListOf<Pair<String, String>>()
        val signedOutNodes = mutableListOf<String>()
        val restartedProcess = makeCoordinator(
            backing = sharedBacking,
            nodes = { listOf("watch-a") },
            sendSignOut = {
                signedOutNodes += it
                true
            },
            revokeToken = { origin, token ->
                revoked += origin to token
                true
            }
        )
        restartedProcess.clearAll()

        assertEquals(listOf(WearPhoneSyncHelper.canonicalOrigin(baseUrl) to "dks_watch_1"), revoked)
        assertEquals(listOf("watch-a"), signedOutNodes)
        assertEquals(null, sharedBacking.raw())
    }

    @Test
    fun twoWatchesStoreIndependentTokensSoReplacingADoesNotRevokeB() = runBlocking {
        val mintCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session/watch-token" -> {
                    val n = mintCalls.incrementAndGet()
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_$n","sessionId":"s$n","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val backing = InMemoryWatchStateBacking()
        val revoked = mutableListOf<String>()
        val coordinator = makeCoordinator(
            backing = backing,
            nodes = { listOf("watch-a", "watch-b") },
            revokeToken = { _, token ->
                revoked += token
                true
            }
        )

        assertEquals(2, coordinator.pushToWatches(storage, api))
        assertEquals(2, mintCalls.get())
        assertTrue(revoked.isEmpty())

        // Replacing watch-a only revokes watch-a's previous token, leaving watch-b intact.
        assertEquals(
            1,
            coordinator.pushToWatches(storage, api, forceRefresh = true, explicitNodeIds = listOf("watch-a"))
        )
        assertEquals(3, mintCalls.get())
        assertEquals(listOf("dks_watch_1"), revoked)

        // Subsequent auto-sync still reuses watch-b's original token and watch-a's new token.
        assertEquals(2, coordinator.pushToWatches(storage, api))
        assertEquals(3, mintCalls.get())
    }

    @Test
    fun failedDeliveryKeepsOldTokenAndFailedRevocationRetriesOnNextDrain() = runBlocking {
        val mintCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session/watch-token" -> {
                    val n = mintCalls.incrementAndGet()
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_$n","sessionId":"s$n","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val backing = InMemoryWatchStateBacking()
        val allowDelivery = AtomicReference(true)
        val allowRevoke = AtomicReference(false)
        val revokedAttempts = mutableListOf<String>()
        val coordinator = makeCoordinator(
            backing = backing,
            nodes = { listOf("watch-a") },
            sendSession = { _, _ -> if (allowDelivery.get()) null else "Bluetooth disconnected" },
            revokeToken = { _, token ->
                revokedAttempts += token
                allowRevoke.get()
            }
        )

        // Initial delivery succeeds -> dks_watch_1 active.
        assertEquals(1, coordinator.pushToWatches(storage, api))

        // Forced refresh fails to deliver dks_watch_2 -> must keep dks_watch_1 active, try revoking dks_watch_2,
        // and queue dks_watch_2 when revocation fails.
        allowDelivery.set(false)
        assertEquals(0, coordinator.pushToWatches(storage, api, forceRefresh = true))
        assertEquals(listOf("dks_watch_2"), revokedAttempts)
        val persistedAfterFailedDelivery = EncryptedWatchStateStore(backing, ReversingTokenCipher()).load()
        assertEquals("dks_watch_1", persistedAfterFailedDelivery.sessions["watch-a"]?.token)
        assertEquals(listOf("dks_watch_2"), persistedAfterFailedDelivery.pendingRevocations.map { it.token })

        // When revocation succeeds, next drain clears the pending queue.
        allowRevoke.set(true)
        assertEquals(1, coordinator.drainPendingRevocations())
        val persistedAfterDrain = EncryptedWatchStateStore(backing, ReversingTokenCipher()).load()
        assertTrue(persistedAfterDrain.pendingRevocations.isEmpty())
        assertEquals("dks_watch_1", persistedAfterDrain.sessions["watch-a"]?.token)
    }

    @Test
    fun plainHttpRevokeTreats2xx401And404AsRevokedAndRetries5xx() = runBlocking {
        val seenAuth = mutableListOf<String?>()
        val statuses = ArrayDeque(listOf(200, 401, 404, 500))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenAuth += request.getHeader("Authorization")
                assertEquals("DELETE", request.method)
                assertEquals("/api/session", request.path)
                return json(statuses.removeFirst(), "{}")
            }
        }
        val origin = WearPhoneSyncHelper.canonicalOrigin(server.url("/").toString())
        val plainClient = OkHttpClient()

        assertTrue(WearPhoneSyncHelper.revokeWatchTokenHttp(plainClient, origin, "tok-200"))
        assertTrue(WearPhoneSyncHelper.revokeWatchTokenHttp(plainClient, origin, "tok-401"))
        assertTrue(WearPhoneSyncHelper.revokeWatchTokenHttp(plainClient, origin, "tok-404"))
        assertFalse(WearPhoneSyncHelper.revokeWatchTokenHttp(plainClient, origin, "tok-500"))
        assertEquals(
            listOf("Bearer tok-200", "Bearer tok-401", "Bearer tok-404", "Bearer tok-500"),
            seenAuth
        )
    }

    @Test
    fun concurrentForcedPushesKeepLastDeliveredTokenAndRevokeEveryOtherMintedToken() = runBlocking {
        val mintSeq = AtomicInteger(0)
        val firstDeliveryStarted = CompletableDeferred<Unit>()
        val allowFirstDelivery = CompletableDeferred<Unit>()
        val delivered = java.util.Collections.synchronizedList(mutableListOf<String>())
        val revoked = java.util.Collections.synchronizedList(mutableListOf<String>())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session/watch-token" -> {
                    val n = mintSeq.incrementAndGet()
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_$n","sessionId":"ws-$n","expiresAt":"2027-06-01T00:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val backing = InMemoryWatchStateBacking()
        val coordinator = makeCoordinator(
            backing = backing,
            nodes = { listOf("watch-a") },
            sendSession = { _, payload ->
                val token = ApiClientFactory.json.decodeFromString(
                    com.doorking.gate.core.wear.WearSessionSyncPayload.serializer(),
                    payload.toString(Charsets.UTF_8)
                ).sessionToken
                if (token == "dks_watch_1") {
                    firstDeliveryStarted.complete(Unit)
                    allowFirstDelivery.await()
                }
                delivered += token
                null
            },
            revokeToken = { _, token ->
                revoked += token
                true
            }
        )

        val job1 = async(Dispatchers.Default) { coordinator.pushToWatches(storage, api, forceRefresh = true) }
        firstDeliveryStarted.await()
        val job2 = async(Dispatchers.Default) { coordinator.pushToWatches(storage, api, forceRefresh = true) }
        allowFirstDelivery.complete(Unit)
        assertEquals(listOf(1, 1), awaitAll(job1, job2))

        val stored = EncryptedWatchStateStore(backing, ReversingTokenCipher()).load()
        val lastDelivered = delivered.last()
        assertEquals(lastDelivered, stored.sessions["watch-a"]?.token)
        val otherMinted = (1..mintSeq.get()).map { "dks_watch_$it" }.filter { it != lastDelivered }
        assertEquals(otherMinted.toSet(), revoked.toSet())
        assertTrue(stored.pendingRevocations.isEmpty())
    }

    @Test
    fun clearAllDuringInFlightDeliveryPreventsResurrectionAndNotifiesWatchBeforeRevoking() = runBlocking {
        val deliveryStarted = CompletableDeferred<Unit>()
        val finishDelivery = CompletableDeferred<Unit>()
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val revoked = java.util.Collections.synchronizedList(mutableListOf<String>())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session/watch-token" ->
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_new","sessionId":"ws-new","expiresAt":"2027-06-01T00:00:00Z"}"""
                    )

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val backing = InMemoryWatchStateBacking()
        val store = EncryptedWatchStateStore(backing, ReversingTokenCipher())
        store.save(
            PersistedWatchState(
                sessions = mapOf(
                    "watch-a" to WatchSessionRecord(
                        nodeId = "watch-a",
                        token = "dks_watch_old",
                        sessionId = "ws-old",
                        expiresAt = "2027-06-01T00:00:00Z",
                        serverOrigin = WearPhoneSyncHelper.canonicalOrigin(storage.currentServerUrl()),
                        account = WearPhoneSyncHelper.sha256Hex(
                            checkNotNull(storage.currentSessionToken()) { "Expected session token" }
                        )
                    )
                )
            )
        )
        val coordinator = makeCoordinator(
            backing = backing,
            nodes = { listOf("watch-a") },
            sendSession = { _, _ ->
                deliveryStarted.complete(Unit)
                finishDelivery.await()
                null
            },
            sendSignOut = { node ->
                events += "signout:$node"
                true
            },
            revokeToken = { _, token ->
                events += "revoke:$token"
                revoked += token
                true
            }
        )

        val pushJob = async(Dispatchers.Default) { coordinator.pushToWatches(storage, api, forceRefresh = true) }
        deliveryStarted.await()
        storage.clearSessionToken()
        coordinator.clearAll()
        finishDelivery.complete(Unit)
        assertEquals(0, pushJob.await())

        assertTrue(events.indexOf("signout:watch-a") < events.indexOf("revoke:dks_watch_old"))
        assertEquals(2, events.count { it == "signout:watch-a" })
        assertTrue(events.lastIndexOf("signout:watch-a") < events.indexOf("revoke:dks_watch_new"))
        assertEquals(setOf("dks_watch_old", "dks_watch_new"), revoked.toSet())
        val persisted = EncryptedWatchStateStore(backing, ReversingTokenCipher()).load()
        assertTrue(persisted.sessions.isEmpty())
        assertTrue(persisted.pendingRevocations.isEmpty())
    }

    @Test
    fun drainPendingRevocationsDropsExpiredEntriesWithoutNetworkCalls() = runBlocking {
        val backing = InMemoryWatchStateBacking()
        val store = EncryptedWatchStateStore(backing, ReversingTokenCipher())
        store.save(
            PersistedWatchState(
                pendingRevocations = listOf(
                    PendingWatchRevocation("https://expired.test", "tok-expired", "ws-exp", "2020-01-01T00:00:00Z"),
                    PendingWatchRevocation("https://active.test", "tok-active", "ws-act", "2027-06-01T00:00:00Z")
                )
            )
        )
        val revoked = mutableListOf<String>()
        val coordinator = makeCoordinator(
            backing = backing,
            nodes = { emptyList() },
            revokeToken = { _, token ->
                revoked += token
                true
            }
        )

        assertEquals(1, coordinator.drainPendingRevocations())
        assertEquals(listOf("tok-active"), revoked)
        assertTrue(EncryptedWatchStateStore(backing, ReversingTokenCipher()).load().pendingRevocations.isEmpty())
    }

    @Test
    fun pushToWatchesResultMapsDiscoveryAndAuthStates() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val (signedOutStorage, signedOutApi) = newApiAndStorage(baseUrl, phoneToken = "")

        val noWatch = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { emptyList() },
            discoverNodes = { WatchDiscoveryResult.NoConnectedWatch },
            revokeToken = { _, _ -> true }
        )
        assertEquals(WatchSyncResult.NoPairedWatch, noWatch.pushToWatchesResult(storage, api))

        val missingApp = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a") },
            discoverNodes = { WatchDiscoveryResult.WatchAppNotInstalled },
            revokeToken = { _, _ -> true }
        )
        assertEquals(WatchSyncResult.WatchAppNotInstalled, missingApp.pushToWatchesResult(storage, api))

        val unavailable = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { emptyList() },
            discoverNodes = { WatchDiscoveryResult.WearableUnavailable },
            revokeToken = { _, _ -> true }
        )
        assertEquals(WatchSyncResult.WearableUnavailable, unavailable.pushToWatchesResult(storage, api))

        val signedOut = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a") },
            revokeToken = { _, _ -> true }
        )
        assertEquals(WatchSyncResult.NotSignedIn, signedOut.pushToWatchesResult(signedOutStorage, signedOutApi))
    }

    @Test
    fun pushToWatchesResultParsesHttpMintErrorsAndHandlesDeliveryAndPartialFailures() = runBlocking {
        val mintMode = AtomicReference("415")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session/watch-token" -> when (mintMode.get()) {
                    "415" -> json(415, """{"error":"JSON required"}""")

                    "403" -> json(403, """{"error":"Watch tokens disabled"}""")

                    else -> fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_ok","sessionId":"s-ok","expiresAt":"2027-06-01T00:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)

        val mintFailCoordinator = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a") },
            revokeToken = { _, _ -> true }
        )
        assertEquals(
            WatchSyncResult.TokenMintFailed("JSON required"),
            mintFailCoordinator.pushToWatchesResult(storage, api)
        )

        mintMode.set("403")
        assertEquals(
            WatchSyncResult.TokenMintFailed("Watch tokens disabled"),
            mintFailCoordinator.pushToWatchesResult(storage, api)
        )

        mintMode.set("ok")
        val deliveryFailCoordinator = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a") },
            sendSession = { _, _ -> "Watch out of range" },
            revokeToken = { _, _ -> true }
        )
        assertEquals(
            WatchSyncResult.DeliveryFailed("Watch out of range"),
            deliveryFailCoordinator.pushToWatchesResult(storage, api)
        )

        val partialCoordinator = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a", "watch-b") },
            sendSession = { id, _ -> if (id == "watch-a") null else "Timeout" },
            revokeToken = { _, _ -> true }
        )
        assertEquals(
            WatchSyncResult.PartialSync(syncedCount = 1, failedCount = 1, reason = "Timeout"),
            partialCoordinator.pushToWatchesResult(storage, api)
        )
    }

    @Test
    fun formatWearableErrorMapsGmsCodesAndDeliveryFallbackDoesNotRepeatPrefix() {
        assertEquals(
            "Watch is not connected.",
            formatWearableError(
                ApiException(Status(WearableStatusCodes.TARGET_NODE_NOT_CONNECTED)),
                "Watch is unreachable."
            )
        )
        assertEquals(
            "Timed out reaching watch.",
            formatWearableError(
                ApiException(Status(CommonStatusCodes.TIMEOUT)),
                "Watch is unreachable."
            )
        )
        assertEquals(
            "Google Play Services Wear OS sync is unavailable on this phone.",
            formatWearableError(
                ApiException(Status(ConnectionResult.API_UNAVAILABLE)),
                "Watch is unreachable."
            )
        )
        assertEquals(
            "Watch is unreachable.",
            formatWearableError(
                ApiException(Status(CommonStatusCodes.INTERNAL_ERROR)),
                "Watch is unreachable."
            )
        )
        assertEquals(
            "Watch is unreachable.",
            formatWearableError(IllegalStateException("4000: TARGET_NODE_NOT_CONNECTED"), "Watch is unreachable.")
        )
        assertEquals(
            "Could not deliver session to watch: Watch is unreachable.",
            WatchSyncResult.DeliveryFailed("Watch is unreachable.").userMessage()
        )
    }

    @Test
    fun lockedPhoneRefusesToMintOrReuseWatchToken() = runBlocking {
        val mintCalls = AtomicInteger(0)
        val sentMessages = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session/watch-token" -> {
                    mintCalls.incrementAndGet()
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_1","sessionId":"s1","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(
            initialServerUrl = baseUrl,
            initialToken = "dks_${"p".repeat(64)}",
            initialBiometricLockEnabled = true
        )
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val backing = InMemoryWatchStateBacking()
        val unlocked = java.util.concurrent.atomic.AtomicBoolean(false)
        val coordinator = makeCoordinator(
            backing = backing,
            nodes = { listOf("watch-a") },
            sendSession = { _, _ ->
                sentMessages.incrementAndGet()
                null
            },
            revokeToken = { _, _ -> true },
            isPhoneUnlocked = { unlocked.get() }
        )

        // Locked: refuses to mint.
        assertEquals(WatchSyncResult.PhoneLocked, coordinator.pushToWatchesResult(storage, api))
        assertEquals(0, mintCalls.get())
        assertEquals(0, sentMessages.get())

        // Unlocked: mints and stores token.
        unlocked.set(true)
        assertEquals(WatchSyncResult.Synced(1), coordinator.pushToWatchesResult(storage, api))
        assertEquals(1, mintCalls.get())
        assertEquals(1, sentMessages.get())

        // Re-locked: refuses to reuse cached token too.
        unlocked.set(false)
        assertEquals(WatchSyncResult.PhoneLocked, coordinator.pushToWatchesResult(storage, api))
        assertEquals(1, mintCalls.get())
        assertEquals(1, sentMessages.get())
    }

    @Test
    fun accountChangeDuringMintDeliversNothingAndRevokesMintedToken() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl, phoneToken = "dks_${"a".repeat(64)}")
        val delivered = mutableListOf<ByteArray>()
        val revoked = mutableListOf<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session/watch-token" -> {
                    runBlocking {
                        storage.saveSessionToken(
                            "dks_${"b".repeat(64)}",
                            WearPhoneSyncHelper.canonicalOrigin(baseUrl)
                        )
                    }
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_aborted","sessionId":"s1","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val coordinator = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a") },
            sendSession = { _, payload ->
                delivered += payload
                null
            },
            revokeToken = { _, token ->
                revoked += token
                true
            }
        )

        assertEquals(WatchSyncResult.NotSignedIn, coordinator.pushToWatchesResult(storage, api))
        assertTrue(delivered.isEmpty())
        assertEquals(listOf("dks_watch_aborted"), revoked)
    }

    @Test
    fun phoneLockDuringMintDeliversNothingAndRevokesMintedToken() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val unlocked = java.util.concurrent.atomic.AtomicBoolean(true)
        val delivered = mutableListOf<ByteArray>()
        val revoked = mutableListOf<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session/watch-token" -> {
                    runBlocking { storage.setBiometricLockEnabled(true) }
                    unlocked.set(false)
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_locked","sessionId":"s2","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val coordinator = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a") },
            sendSession = { _, payload ->
                delivered += payload
                null
            },
            revokeToken = { _, token ->
                revoked += token
                true
            },
            isPhoneUnlocked = { unlocked.get() }
        )

        assertEquals(WatchSyncResult.PhoneLocked, coordinator.pushToWatchesResult(storage, api))
        assertTrue(delivered.isEmpty())
        assertEquals(listOf("dks_watch_locked"), revoked)
    }

    @Test
    fun syncPayloadUsesFreshPolicyAndStrictlyIncreasingStamps() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val (storage, api) = newApiAndStorage(baseUrl)
        val payloads = mutableListOf<com.doorking.gate.core.wear.WearSessionSyncPayload>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session/watch-token" -> {
                    runBlocking { storage.setCrashlyticsEnabled(true) }
                    fastifyWatchTokenResponse(
                        request,
                        """{"token":"dks_watch_fresh","sessionId":"s3","expiresAt":"2027-03-22T12:00:00Z"}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val coordinator = makeCoordinator(
            backing = InMemoryWatchStateBacking(),
            nodes = { listOf("watch-a") },
            sendSession = { _, bytes ->
                payloads += ApiClientFactory.json.decodeFromString(
                    com.doorking.gate.core.wear.WearSessionSyncPayload.serializer(),
                    bytes.toString(Charsets.UTF_8)
                )
                null
            },
            revokeToken = { _, _ -> true },
            clockMs = { 1_000_000L }
        )

        assertEquals(WatchSyncResult.Synced(1), coordinator.pushToWatchesResult(storage, api))
        assertEquals(WatchSyncResult.Synced(1), coordinator.pushToWatchesResult(storage, api))
        assertEquals(2, payloads.size)
        assertTrue(payloads[0].diagnosticsOptIn)
        assertTrue(payloads[1].syncedAtMs > payloads[0].syncedAtMs)
    }
}
