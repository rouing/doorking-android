package com.doorking.gate.wear

import app.cash.turbine.test
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.normalizeServerUrl
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.wear.WearSessionSyncPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class SyncTestSessionStorage(
    initialServerUrl: String = "",
    loaded: Boolean = true,
    var onSessionCleared: suspend () -> Unit = {}
) : SessionStorage {
    private val _state = MutableStateFlow(
        StoredAuthState(
            serverUrl = normalizeServerUrl(initialServerUrl, fallback = ""),
            loaded = loaded
        )
    )
    override val state: StateFlow<StoredAuthState> = _state.asStateFlow()
    val writeOrder = mutableListOf<String>()
    var beforeTokenWrite: (() -> Unit)? = null

    override fun currentServerUrl(): String = _state.value.serverUrl
    override fun currentSessionToken(): String? = _state.value.sessionToken
    override suspend fun awaitLoaded(): StoredAuthState = state.first { it.loaded }

    fun finishLoading(newState: StoredAuthState) {
        _state.value = newState.copy(loaded = true)
    }

    override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean {
        val currentOrigin = serverOriginOf(_state.value.serverUrl)
        if (currentOrigin == null || currentOrigin != expectedServerOrigin) return false
        beforeTokenWrite?.invoke()
        writeOrder += "token"
        _state.value = _state.value.copy(
            sessionToken = token,
            tokenServerOrigin = currentOrigin,
            loaded = true
        )
        return true
    }

    override suspend fun clearSessionToken() {
        writeOrder += "clearToken"
        _state.value = _state.value.copy(
            sessionToken = null,
            tokenServerOrigin = null,
            lastGatePhone = null,
            loaded = true
        )
        onSessionCleared()
    }

    override suspend fun setServerUrl(url: String) {
        _state.value = _state.value.copy(serverUrl = normalizeServerUrl(url, fallback = ""), loaded = true)
    }

    override suspend fun setLastGatePhone(phone: String?) {
        _state.value = _state.value.copy(lastGatePhone = phone)
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        _state.value = _state.value.copy(themeMode = mode)
    }

    override suspend fun setBiometricLockEnabled(enabled: Boolean) {
        writeOrder += "biometricLock=$enabled"
        _state.value = _state.value.copy(biometricLockEnabled = enabled)
    }

    override suspend fun setBiometricKeyId(keyId: String?) {
        _state.value = _state.value.copy(biometricKeyId = keyId)
    }

    override suspend fun setHardwareVideoDecoding(enabled: Boolean) {
        _state.value = _state.value.copy(hardwareVideoDecoding = enabled)
    }

    override suspend fun setCrashlyticsEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(crashlyticsEnabled = enabled)
    }
}

private class SyncTestCache : WearSnapshotCache {
    private var snapshot = WearGateSnapshot()
    override fun read(): WearGateSnapshot = snapshot
    override fun write(snapshot: WearGateSnapshot) {
        this.snapshot = snapshot
    }
    override fun clear() {
        snapshot = WearGateSnapshot()
    }
}

private class SyncTestNotifier : WearSessionNotifier {
    private val _syncEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val syncEvents: SharedFlow<Unit> = _syncEvents.asSharedFlow()

    private val _syncErrors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val syncErrors: SharedFlow<String> = _syncErrors.asSharedFlow()

    var notifyCount = 0

    override fun refreshWearWidget() = Unit

    override fun notifySessionUpdated() {
        notifyCount++
        _syncEvents.tryEmit(Unit)
    }
}

class WearSyncListenerServiceTest {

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

    private fun newFixture(
        loaded: Boolean = true
    ): Triple<SyncTestSessionStorage, WearGateRepository, SyncTestNotifier> {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = SyncTestSessionStorage(baseUrl, loaded = loaded)
        val okHttp = ApiClientFactory.createOkHttp(storage, AuthEventBus())
        val api = ApiClientFactory.createApi(okHttp, "$baseUrl/")
        val repo = WearGateRepository(
            sessionStorage = storage,
            api = api,
            cache = SyncTestCache(),
            clockMs = { 1_764_500_000_000L }
        )
        return Triple(storage, repo, SyncTestNotifier())
    }

    @Test
    fun appliesNewerSyncDropsStaleAndResetsWatermarkOnSignOut() = runTest {
        val (storage, repo, notifier) = newFixture()
        storage.onSessionCleared = {
            backgroundScope.launch {
                handleWearSessionCleared(repo, notifier::notifySessionUpdated)
            }
        }
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"gates":[]}""")
        )

        notifier.syncEvents.test {
            val appliedNew = handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_new_${"a".repeat(56)}",
                    lastGatePhone = "2145550100",
                    gateName = "North Gate",
                    diagnosticsOptIn = true,
                    syncedAtMs = 2_000L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
            assertTrue(appliedNew)
            awaitItem()
            assertEquals("dks_new_${"a".repeat(56)}", storage.currentSessionToken())
            assertEquals("2145550100", storage.awaitLoaded().lastGatePhone)
            assertTrue(storage.awaitLoaded().crashlyticsEnabled)
            assertEquals("DoorKing Gate", repo.readCachedSnapshot().gateName)

            val appliedStale = handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_old_${"b".repeat(56)}",
                    lastGatePhone = "2145550199",
                    gateName = "Old Gate",
                    diagnosticsOptIn = false,
                    syncedAtMs = 1_000L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
            assertFalse(appliedStale)
            expectNoEvents()
            assertEquals("dks_new_${"a".repeat(56)}", storage.currentSessionToken())
            assertEquals("DoorKing Gate", repo.readCachedSnapshot().gateName)

            val countBeforeSignOut = notifier.notifyCount
            val signedOut = handleWearSignOut(
                watermark = watermark,
                sessionStorage = storage,
                repository = repo,
                signedOutAtMs = 3_000L
            )
            assertTrue(signedOut)
            awaitItem()
            expectNoEvents()
            assertEquals(countBeforeSignOut + 1, notifier.notifyCount)
            assertNull(storage.currentSessionToken())
            assertFalse(storage.awaitLoaded().crashlyticsEnabled)
            assertFalse(repo.readCachedSnapshot().linked)

            // Older sync arriving after sign-out is rejected.
            val rejectedStaleAfterSignOut = handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_old2_${"b".repeat(55)}",
                    lastGatePhone = "2145550101",
                    gateName = "Stale Gate",
                    diagnosticsOptIn = true,
                    syncedAtMs = 2_500L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
            assertFalse(rejectedStaleAfterSignOut)
            expectNoEvents()
            assertNull(storage.currentSessionToken())

            // Newer sync after sign-out succeeds and stores biometricLockEnabled.
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"gates":[]}""")
            )
            val appliedAfterSignOut = handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_re_${"c".repeat(57)}",
                    lastGatePhone = "2145550101",
                    gateName = "Re-linked Gate",
                    diagnosticsOptIn = false,
                    biometricLockEnabled = true,
                    syncedAtMs = 4_000L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
            assertTrue(appliedAfterSignOut)
            awaitItem()
            assertEquals("dks_re_${"c".repeat(57)}", storage.currentSessionToken())
            assertTrue(storage.awaitLoaded().biometricLockEnabled)

            // Sign-out older than latest sync is rejected.
            val rejectedOldSignOut = handleWearSignOut(
                watermark = watermark,
                sessionStorage = storage,
                repository = repo,
                signedOutAtMs = 3_500L
            )
            assertFalse(rejectedOldSignOut)
            expectNoEvents()
            assertEquals("dks_re_${"c".repeat(57)}", storage.currentSessionToken())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun diagnosticsOptInUpdatesStorageOnlyWhenSignedIn() = runTest {
        val (storage, repo, notifier) = newFixture()

        // Signed-out diagnostics opt-in is ignored.
        val appliedSignedOut = handleWearDiagnosticsOptIn(
            repository = repo,
            optIn = true,
            sessionStorage = storage,
            biometricLockEnabled = true
        )
        assertFalse(appliedSignedOut)
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
        assertFalse(storage.awaitLoaded().biometricLockEnabled)

        val baseUrl = server.url("/").toString().trimEnd('/')
        storage.saveSessionToken("dks_keep_${"d".repeat(55)}", serverOriginOf(baseUrl).orEmpty())

        notifier.syncEvents.test {
            val appliedSignedIn = handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = true,
                sessionStorage = storage,
                biometricLockEnabled = true
            )
            assertTrue(appliedSignedIn)
            assertTrue(storage.awaitLoaded().crashlyticsEnabled)
            assertTrue(storage.awaitLoaded().biometricLockEnabled)
            assertEquals("dks_keep_${"d".repeat(55)}", storage.currentSessionToken())
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun delayedClearCacheIfSignedOutDoesNotWipeRelinkedSession() = runTest {
        val (storage, repo, _) = newFixture()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val token = "dks_relink_${"e".repeat(53)}"
        storage.saveSessionToken(token, serverOriginOf(baseUrl).orEmpty())
        repo.sessionMutex.withLock {
            repo.seedLinkedGateLocked("2145550100", "Relinked Gate", expectedToken = token)
        }

        repo.clearCacheIfSignedOut()
        assertTrue(repo.readCachedSnapshot().linked)
        assertEquals("Relinked Gate", repo.readCachedSnapshot().gateName)

        storage.clearSessionToken()
        repo.clearCacheIfSignedOut()
        assertFalse(repo.readCachedSnapshot().linked)
    }

    @Test
    fun newerPolicyBeforeSessionWinsAndWritesBiometricLockBeforeToken() = runTest {
        val (storage, repo, notifier) = newFixture()
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')

        // Policy arrives while signed out before first link.
        assertFalse(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                biometricLockEnabled = true,
                watermark = watermark,
                updatedAtMs = 5_000L
            )
        )
        assertFalse(storage.awaitLoaded().biometricLockEnabled)

        // Older session payload arrives afterwards (e.g., suspended mint finished late).
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"gates":[]}""")
        )
        assertTrue(
            handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_late_${"a".repeat(55)}",
                    lastGatePhone = "2145550100",
                    gateName = "North Gate",
                    diagnosticsOptIn = true,
                    biometricLockEnabled = false,
                    syncedAtMs = 4_000L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
        )
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
        assertTrue(storage.writeOrder.indexOf("biometricLock=true") < storage.writeOrder.indexOf("token"))
    }

    @Test
    fun policyAfterSessionOverridesSessionPolicyAndStalePolicyIsIgnored() = runTest {
        val (storage, repo, notifier) = newFixture()
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"gates":[]}""")
        )
        assertTrue(
            handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_early_${"b".repeat(54)}",
                    lastGatePhone = "2145550100",
                    gateName = "North Gate",
                    diagnosticsOptIn = false,
                    biometricLockEnabled = false,
                    syncedAtMs = 1_000L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
        )
        // Newer DataItem arrives after session message.
        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = true,
                sessionStorage = storage,
                biometricLockEnabled = true,
                watermark = watermark,
                updatedAtMs = 2_000L
            )
        )
        assertTrue(storage.awaitLoaded().crashlyticsEnabled)
        assertTrue(storage.awaitLoaded().biometricLockEnabled)

        // Older DataItem is ignored.
        assertFalse(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                biometricLockEnabled = false,
                watermark = watermark,
                updatedAtMs = 1_500L
            )
        )
        assertTrue(storage.awaitLoaded().crashlyticsEnabled)
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
    }

    @Test
    fun missedSignOutPolicyWithNullLockAndDeleteKeepWatchLockOn() = runTest {
        val (storage, repo, _) = newFixture()
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')
        storage.saveSessionToken("dks_lock_${"c".repeat(55)}", serverOriginOf(baseUrl).orEmpty())

        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = true,
                sessionStorage = storage,
                biometricLockEnabled = true,
                watermark = watermark,
                updatedAtMs = 2_000L
            )
        )
        assertTrue(storage.awaitLoaded().crashlyticsEnabled)
        assertTrue(storage.awaitLoaded().biometricLockEnabled)

        // Signed-out DataItem with omitted biometricLockEnabled turns diagnostics off but leaves lock ON.
        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                biometricLockEnabled = null,
                watermark = watermark,
                updatedAtMs = 3_000L
            )
        )
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
        assertTrue(storage.awaitLoaded().biometricLockEnabled)

        // Turn diagnostics back on, then simulate TYPE_DELETED (no timestamp check).
        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = true,
                sessionStorage = storage,
                biometricLockEnabled = null,
                watermark = watermark,
                updatedAtMs = 4_000L
            )
        )
        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                watermark = watermark,
                isDeleted = true
            )
        )
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun coldStartPolicyWaitsForLinkedSession() = runTest {
        val (storage, repo, _) = newFixture(loaded = false)
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val deferred = async {
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                biometricLockEnabled = true,
                watermark = watermark,
                updatedAtMs = 2_000L
            )
        }
        runCurrent()
        assertTrue(deferred.isActive)

        storage.finishLoading(
            StoredAuthState(
                serverUrl = baseUrl,
                sessionToken = "dks_cold_${"a".repeat(55)}",
                tokenServerOrigin = serverOriginOf(baseUrl),
                biometricLockEnabled = false,
                crashlyticsEnabled = true
            )
        )
        assertTrue(deferred.await())
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun coldStartDeleteDisablesDiagnosticsAndKeepsLock() = runTest {
        val (storage, repo, _) = newFixture(loaded = false)
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val deferred = async {
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                watermark = watermark,
                isDeleted = true
            )
        }
        runCurrent()
        assertTrue(deferred.isActive)

        storage.finishLoading(
            StoredAuthState(
                serverUrl = baseUrl,
                sessionToken = "dks_del_${"a".repeat(56)}",
                tokenServerOrigin = serverOriginOf(baseUrl),
                biometricLockEnabled = true,
                crashlyticsEnabled = true
            )
        )
        assertTrue(deferred.await())
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun coldStartPolicyWhenSignedOutOnlyRecordsWatermark() = runTest {
        val (storage, repo, _) = newFixture(loaded = false)
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val deferred = async {
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                biometricLockEnabled = true,
                watermark = watermark,
                updatedAtMs = 2_000L
            )
        }
        runCurrent()
        assertTrue(deferred.isActive)

        storage.finishLoading(
            StoredAuthState(
                serverUrl = baseUrl,
                sessionToken = null,
                biometricLockEnabled = false,
                crashlyticsEnabled = true
            )
        )
        assertFalse(deferred.await())
        assertFalse(storage.awaitLoaded().biometricLockEnabled)
        assertTrue(storage.awaitLoaded().crashlyticsEnabled)
        assertEquals(StampedFlag(2_000L, true), watermark.biometricLock)
    }

    @Test
    fun nullLockDoesNotOutrankNewerLockPolicy() = runTest {
        val (storage, repo, _) = newFixture()
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')
        storage.saveSessionToken("dks_flags_${"a".repeat(54)}", serverOriginOf(baseUrl).orEmpty())

        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = true,
                sessionStorage = storage,
                biometricLockEnabled = false,
                watermark = watermark,
                updatedAtMs = 100L
            )
        )
        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                biometricLockEnabled = null,
                watermark = watermark,
                updatedAtMs = 300L
            )
        )
        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = true,
                sessionStorage = storage,
                biometricLockEnabled = true,
                watermark = watermark,
                updatedAtMs = 200L
            )
        )
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
    }

    @Test
    fun nullLockDoesNotOutrankNewerSessionLock() = runTest {
        val (storage, repo, notifier) = newFixture()
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')
        storage.saveSessionToken("dks_sess_${"a".repeat(55)}", serverOriginOf(baseUrl).orEmpty())

        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = true,
                sessionStorage = storage,
                biometricLockEnabled = false,
                watermark = watermark,
                updatedAtMs = 100L
            )
        )
        assertTrue(
            handleWearDiagnosticsOptIn(
                repository = repo,
                optIn = false,
                sessionStorage = storage,
                biometricLockEnabled = null,
                watermark = watermark,
                updatedAtMs = 300L
            )
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"gates":[]}""")
        )
        assertTrue(
            handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_sess_${"b".repeat(55)}",
                    lastGatePhone = "2145550100",
                    gateName = "North Gate",
                    diagnosticsOptIn = true,
                    biometricLockEnabled = true,
                    syncedAtMs = 200L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
        )
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
        assertFalse(storage.awaitLoaded().crashlyticsEnabled)
    }

    @Test
    fun lockSurvivesSessionClearBetweenLockAndTokenWrites() = runTest {
        val (storage, repo, notifier) = newFixture()
        val watermark = WearSyncWatermark()
        val baseUrl = server.url("/").toString().trimEnd('/')
        storage.beforeTokenWrite = {
            storage.finishLoading(storage.state.value.copy(biometricLockEnabled = false))
        }

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"gates":[]}""")
        )
        assertTrue(
            handleWearSessionSync(
                watermark = watermark,
                payload = WearSessionSyncPayload(
                    serverUrl = baseUrl,
                    sessionToken = "dks_race_${"a".repeat(55)}",
                    lastGatePhone = "2145550100",
                    gateName = "North Gate",
                    diagnosticsOptIn = false,
                    biometricLockEnabled = true,
                    syncedAtMs = 2_000L
                ),
                sessionStorage = storage,
                repository = repo,
                notifier = notifier
            )
        )
        assertTrue(storage.awaitLoaded().biometricLockEnabled)
    }
}
