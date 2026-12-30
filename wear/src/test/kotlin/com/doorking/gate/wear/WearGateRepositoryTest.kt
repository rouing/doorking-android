package com.doorking.gate.wear

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.normalizeServerUrl
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.wear.ui.WearGateViewModel
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemoryWearSnapshotCache : WearSnapshotCache {
    private var snapshot = WearGateSnapshot()
    val readCount = AtomicInteger(0)
    override fun read(): WearGateSnapshot {
        readCount.incrementAndGet()
        return snapshot
    }
    override fun write(snapshot: WearGateSnapshot) {
        this.snapshot = snapshot
    }
    override fun clear() {
        snapshot = WearGateSnapshot()
    }
}

private class FakeWearSessionNotifier : WearSessionNotifier {
    private val _syncEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val syncEvents: SharedFlow<Unit> = _syncEvents.asSharedFlow()

    private val _syncErrors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val syncErrors: SharedFlow<String> = _syncErrors.asSharedFlow()

    val widgetRefreshCount = AtomicInteger(0)
    val sessionNotifyCount = AtomicInteger(0)

    override fun refreshWearWidget() {
        widgetRefreshCount.incrementAndGet()
    }

    override fun notifySessionUpdated() {
        sessionNotifyCount.incrementAndGet()
        _syncEvents.tryEmit(Unit)
        refreshWearWidget()
    }

    fun emitSyncError(message: String) {
        _syncErrors.tryEmit(message)
    }
}

private class FakeWearSessionStorage(
    initialServerUrl: String,
    initialToken: String? = null,
    initialLastGate: String? = null,
    var onSessionCleared: suspend () -> Unit = {}
) : SessionStorage {
    private val _state = MutableStateFlow(
        StoredAuthState(
            serverUrl = normalizeServerUrl(initialServerUrl, fallback = ""),
            sessionToken = initialToken,
            lastGatePhone = initialLastGate,
            loaded = true,
            tokenServerOrigin = initialToken?.let { serverOriginOf(initialServerUrl) }
        )
    )
    override val state: StateFlow<StoredAuthState> = _state.asStateFlow()

    override fun currentServerUrl(): String = _state.value.serverUrl
    override fun currentSessionToken(): String? = _state.value.sessionToken
    override suspend fun awaitLoaded(): StoredAuthState = _state.value

    override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean {
        val origin = serverOriginOf(_state.value.serverUrl)
        if (origin == null || origin != expectedServerOrigin) return false
        _state.value = _state.value.copy(
            sessionToken = token,
            tokenServerOrigin = origin,
            loaded = true
        )
        return true
    }

    override suspend fun clearSessionToken() {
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
        _state.value = _state.value.copy(biometricLockEnabled = enabled)
    }

    override suspend fun setBiometricKeyId(keyId: String?) {
        _state.value = _state.value.copy(biometricKeyId = keyId)
    }

    override suspend fun setHardwareVideoDecoding(enabled: Boolean) {
        _state.value = _state.value.copy(hardwareVideoDecoding = enabled)
    }
}

class WearGateRepositoryTest {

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

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun newRepo(
        token: String?,
        lastGatePhone: String? = null,
        cache: InMemoryWearSnapshotCache = InMemoryWearSnapshotCache()
    ): Triple<WearGateRepository, FakeWearSessionStorage, InMemoryWearSnapshotCache> {
        val url = baseUrl()
        val storage = FakeWearSessionStorage(
            initialServerUrl = url,
            initialToken = token,
            initialLastGate = lastGatePhone
        )
        val okHttp = ApiClientFactory.createOkHttp(storage, AuthEventBus())
        val api = ApiClientFactory.createApi(okHttp, "$url/")
        val repo = WearGateRepository(
            sessionStorage = storage,
            api = api,
            cache = cache,
            clockMs = { 1_764_500_000_000L }
        )
        return Triple(repo, storage, cache)
    }

    @Test
    fun returnsUnlinkedAndClearsCacheWhenSignedOut() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(WearGateSnapshot(linked = true, gateName = "Old Gate"))
        val (repo, _, _) = newRepo(token = null, cache = cache)

        val result = repo.loadGateData()

        assertEquals(WearLoadResult.Unlinked, result)
        assertFalse(cache.read().linked)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun loadsPortalRelaysEntryCodeStatusAndActivity() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Main Gate","role":"resident",${gateWire()}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> jsonResponse(
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Main Gate",${gateWire(openableRelays = null)}},
                      "units":[{"directoryCode":"101","name":"Resident"}],
                      "unit":{"directoryCode":"101","name":"Resident","entryCode":"4829"},
                      "portal":{
                        "enabled":true,
                        "buzzEnabled":true,
                        "buzzRelays":[0,1],
                        "buzzRelayLabels":[{"relay":0,"name":"Vehicle Gate"},{"relay":1,"name":"Walk Gate"}],
                        "requirePasskeyForBuzz":false
                      },
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1}
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> jsonResponse(
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                "/api/portal/gates/2145550100/activity" -> jsonResponse(
                    """
                    {
                      "rows":[
                        {"ts":1764500000,"date":"11/30","time":"08:15","eventType":"Portal Buzz","access":"Admit","relay":"0"}
                      ],
                      "showSnapshots":false
                    }
                    """.trimIndent()
                )

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo, _, cache) = newRepo(token = "dks_${"a".repeat(64)}")
        val result = repo.loadGateData()

        assertTrue(result is WearLoadResult.Loaded)
        val loaded = result as WearLoadResult.Loaded
        assertEquals("Main Gate", loaded.snapshot.gateName)
        assertEquals("Ready", loaded.snapshot.statusText)
        assertEquals("4829", loaded.snapshot.entryCode)
        assertEquals("Unit #101 · Resident", loaded.snapshot.unitLabel)
        assertEquals(2, loaded.snapshot.relays.size)
        assertEquals("Vehicle Gate", loaded.snapshot.relays[0].name)
        assertEquals(1, loaded.activity.size)
        assertEquals("Portal Buzz", loaded.activity[0].eventType)
        assertEquals(loaded.snapshot, cache.read())
    }

    @Test
    fun buzzPortalRelayHandlesSuccessCooldownAlreadyOpenAndStepUp() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(
            WearGateSnapshot(
                linked = true,
                gatePhone = "2145550100",
                gateName = "Main Gate",
                statusText = "Ready"
            )
        )
        val (repo, _, _) = newRepo(token = "dks_${"b".repeat(64)}", cache = cache)

        server.enqueue(jsonResponse("""{"ok":true,"alreadyOpen":false,"cooldownSeconds":12}"""))
        val opened = repo.buzzRelay("2145550100", 0, unitCode = "101", isPortal = true, relayLabel = "Vehicle Gate")
        assertEquals(
            WearBuzzResult.Opened(message = "Vehicle Gate opened", alreadyOpen = false, cooldownSeconds = 12),
            opened
        )
        assertEquals("Wait 12s", cache.read().statusText)
        assertEquals(12, cache.read().cooldownSeconds)

        server.enqueue(jsonResponse("""{"ok":true,"alreadyOpen":true,"cooldownSeconds":5}"""))
        val alreadyOpen = repo.buzzRelay(
            "2145550100",
            0,
            unitCode = "101",
            isPortal = true,
            relayLabel = "Vehicle Gate"
        )
        assertEquals(
            WearBuzzResult.Opened(message = "Vehicle Gate already open", alreadyOpen = true, cooldownSeconds = 5),
            alreadyOpen
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Passkey required","stepUp":true}""")
        )
        val stepUp = repo.buzzRelay("2145550100", 0, unitCode = "101", isPortal = true, relayLabel = "Vehicle Gate")
        assertEquals(WearBuzzResult.RequiresPhonePasskey, stepUp)
    }

    @Test
    fun fallsBackToStaffRelaysAndDataWhenPortalUnitUnavailable() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550101","siteName":"North Gate","role":"admin",${gateWire(
                        openableRelays = "[1]"
                    )}}]}"""
                )

                "/api/portal/gates/2145550101/me" -> MockResponse().setResponseCode(404)

                "/api/portal/gates/2145550101/status" -> MockResponse().setResponseCode(404)

                "/api/portal/gates/2145550101/activity" -> MockResponse().setResponseCode(404)

                "/api/gates/2145550101/relays" -> jsonResponse(
                    """{"checkedAt":"2026-11-30T10:00:00Z","relays":[{"relay":1,"code":"0","state":"Normal","name":"Staff Gate"}]}"""
                )

                "/api/gates/2145550101/data" -> jsonResponse(
                    """{"transactions":{"rows":[{"ts":1764500000,"date":"11/30","time":"09:00","eventType":"Card","access":"Admit","relay":"1"}]}}"""
                )

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo, _, _) = newRepo(token = "dks_${"c".repeat(64)}")
        val result = repo.loadGateData()

        assertTrue(result is WearLoadResult.Loaded)
        val loaded = result as WearLoadResult.Loaded
        assertEquals("North Gate", loaded.snapshot.gateName)
        assertEquals(1, loaded.snapshot.relays.size)
        assertFalse(loaded.snapshot.relays[0].isPortal)
        assertEquals("Staff Gate", loaded.snapshot.relays[0].name)
        assertEquals(1, loaded.activity.size)
        assertEquals("Card", loaded.activity[0].eventType)
    }

    @Test
    fun staffWearTapPulsesRelayViaServerEndpoint() = runTest {
        var capturedPath: String? = null
        var capturedMethod: String? = null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550101/relays/1/pulse" && request.method == "POST" -> {
                    capturedPath = request.path
                    capturedMethod = request.method
                    jsonResponse("""{"ok":true,"relay":1,"pulseSeconds":4,"alreadyOpen":false}""")
                }

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo, _, _) = newRepo(token = "dks_${"e".repeat(64)}")
        val result = repo.buzzRelay(
            gatePhone = "2145550101",
            relay = 1,
            relayLabel = "Staff Gate",
            isPortal = false
        )

        assertEquals(
            WearBuzzResult.Opened(message = "Staff Gate opened", alreadyOpen = false),
            result
        )
        assertEquals("POST", capturedMethod)
        assertEquals("/api/gates/2145550101/relays/1/pulse", capturedPath)
    }

    @Test
    fun loadGateData401DoesNotClearConcurrentlyRotatedToken() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(WearGateSnapshot(linked = true, gatePhone = "2145550100", gateName = "Main Gate"))
        val (repo, storage, _) = newRepo(
            token = "dks_${"a".repeat(64)}",
            lastGatePhone = "2145550100",
            cache = cache
        )
        val rotatedToken = "dks_${"b".repeat(64)}"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/gates") {
                    runBlocking {
                        storage.saveSessionToken(rotatedToken, serverOriginOf(storage.currentServerUrl()).orEmpty())
                    }
                    return MockResponse()
                        .setResponseCode(401)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"error":"Session expired"}""")
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val result = repo.loadGateData()

        assertTrue(result is WearLoadResult.Error)
        assertEquals(rotatedToken, storage.currentSessionToken())
        assertTrue(cache.read().linked)
    }

    @Test
    fun loadGateData401ClearsUnchangedToken() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(WearGateSnapshot(linked = true, gatePhone = "2145550100", gateName = "Main Gate"))
        val (repo, storage, _) = newRepo(
            token = "dks_${"a".repeat(64)}",
            lastGatePhone = "2145550100",
            cache = cache
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse()
                .setResponseCode(401)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Session expired"}""")
        }

        val result = repo.loadGateData()

        assertEquals(WearLoadResult.Unlinked, result)
        assertNull(storage.currentSessionToken())
        assertFalse(cache.read().linked)
    }

    @Test
    fun loadGateData401AfterInterceptorClearDoesNotClearTwice() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(WearGateSnapshot(linked = true, gatePhone = "2145550100", gateName = "Main Gate"))
        val (repo, storage, _) = newRepo(
            token = "dks_${"a".repeat(64)}",
            lastGatePhone = "2145550100",
            cache = cache
        )
        val clearCount = AtomicInteger(0)
        storage.onSessionCleared = { clearCount.incrementAndGet() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                runBlocking { storage.clearSessionToken() }
                return MockResponse()
                    .setResponseCode(401)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Session expired"}""")
            }
        }

        val result = repo.loadGateData()

        assertEquals(WearLoadResult.Unlinked, result)
        assertFalse(cache.read().linked)
        assertEquals(1, clearCount.get())
    }

    @Test
    fun handleSignOutClearsTokenAndCachedSnapshot() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(WearGateSnapshot(linked = true, gatePhone = "2145550100", gateName = "Main Gate"))
        val (repo, storage, _) = newRepo(
            token = "dks_${"d".repeat(64)}",
            lastGatePhone = "2145550100",
            cache = cache
        )

        repo.sessionMutex.withLock { repo.handleSignOutLocked() }

        assertNull(storage.currentSessionToken())
        assertNull(storage.state.value.lastGatePhone)
        assertFalse(cache.read().linked)
        assertTrue(cache.read().relays.isEmpty())
    }

    @Test
    fun staffBuzzRelay401ClearsSessionCacheEntryCodeAndNotifiesUi() = runBlocking {
        val cache = InMemoryWearSnapshotCache()
        cache.write(
            WearGateSnapshot(
                linked = true,
                gatePhone = "2145550100",
                gateName = "Main Gate",
                entryCode = "4829",
                statusText = "Ready"
            )
        )
        val notifier = FakeWearSessionNotifier()
        val (repo, storage, _) = newRepo(
            token = "dks_${"f".repeat(64)}",
            lastGatePhone = "2145550100",
            cache = cache
        )
        val scope = this
        storage.onSessionCleared = {
            scope.launch(Dispatchers.Default) {
                handleWearSessionCleared(repo, notifier::notifySessionUpdated)
            }
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Session expired"}""")
        )

        val result = repo.buzzRelay(
            gatePhone = "2145550100",
            relay = 0,
            isPortal = false,
            relayLabel = "Main Gate"
        )
        assertTrue(result is WearBuzzResult.Failed)
        withTimeout(5_000L) {
            while (storage.currentSessionToken() != null || notifier.sessionNotifyCount.get() < 1) {
                delay(10L)
            }
        }
        assertNull(storage.currentSessionToken())
        assertFalse(cache.read().linked)
        assertEquals("", cache.read().entryCode)
        assertEquals(1, notifier.sessionNotifyCount.get())
        assertEquals(1, notifier.widgetRefreshCount.get())
    }

    @Test
    fun clearCooldownIfMatchingResetsStaleCooldownOnly() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(
            WearGateSnapshot(
                linked = true,
                gatePhone = "2145550100",
                gateName = "Main Gate",
                statusText = "Wait 15s",
                cooldownSeconds = 15
            )
        )
        val (repo, _, _) = newRepo(token = null, cache = cache)

        assertFalse(repo.clearCooldownIfMatching("9995550100"))
        assertEquals(15, cache.read().cooldownSeconds)

        assertTrue(repo.clearCooldownIfMatching("2145550100"))
        assertEquals(0, cache.read().cooldownSeconds)
        assertEquals("Ready", cache.read().statusText)
    }

    @Test
    fun clearCooldownIfMatchingRestoresUnknownForTapToActGate() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(
            WearGateSnapshot(
                linked = true,
                gatePhone = "2145550100",
                gateName = "Oakridge 1812",
                statusText = "Wait 15s",
                cooldownSeconds = 15,
                systemFamily = GateSystemFamilies.SERIES1812,
                connType = GateConnTypes.NETWORK_TCP,
                tapToActOnly = true
            )
        )
        val (repo, _, _) = newRepo(token = null, cache = cache)

        assertTrue(repo.clearCooldownIfMatching("2145550100"))
        assertEquals(0, cache.read().cooldownSeconds)
        assertEquals("Unknown", cache.read().statusText)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelConstructorDoesNotReadCacheSynchronously() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = ViewModelStore()
        try {
            val cache = InMemoryWearSnapshotCache()
            cache.write(WearGateSnapshot(linked = true, gateName = "Cached Gate"))
            val (repo, _, _) = newRepo(token = null, cache = cache)
            val notifier = FakeWearSessionNotifier()

            val vm = createViewModel(store, repo, notifier, dispatcher)
            assertEquals(0, cache.readCount.get())
            assertTrue(vm.uiState.value.loading)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelRefreshUpdatesWidgetWithoutLoopingSyncEvents() = runBlocking {
        val gatesRequests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> {
                    gatesRequests.incrementAndGet()
                    jsonResponse(
                        """{"gates":[{"phoneNumber":"2145550100","siteName":"Main Gate","role":"resident",${gateWire()}}]}"""
                    )
                }

                "/api/portal/gates/2145550100/me" -> jsonResponse(
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Main Gate",${gateWire(openableRelays = null)}},
                      "units":[{"directoryCode":"101","name":"Resident"}],
                      "unit":{"directoryCode":"101","name":"Resident","entryCode":"4829"},
                      "portal":{
                        "enabled":true,
                        "buzzEnabled":true,
                        "buzzRelays":[0],
                        "buzzRelayLabels":[{"relay":0,"name":"Vehicle Gate"}],
                        "requirePasskeyForBuzz":false
                      },
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1}
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> jsonResponse(
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                "/api/portal/gates/2145550100/activity" -> jsonResponse(
                    """{"rows":[],"showSnapshots":false}"""
                )

                else -> MockResponse().setResponseCode(404)
            }
        }

        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = ViewModelStore()
        try {
            val (repo, _, _) = newRepo(token = "wear_test_token_${"e".repeat(48)}")
            val notifier = FakeWearSessionNotifier()

            val vm = createViewModel(store, repo, notifier, Dispatchers.IO)
            withTimeout(5_000L) {
                vm.uiState.first { !it.loading && it.linked }
            }
            delay(150L)

            assertEquals(1, gatesRequests.get())
            assertEquals(1, notifier.widgetRefreshCount.get())
            assertEquals(0, notifier.sessionNotifyCount.get())
            assertEquals("Main Gate", vm.uiState.value.snapshot.gateName)

            // An external session update triggers exactly one refresh and does not loop.
            notifier.notifySessionUpdated()
            withTimeout(5_000L) {
                while (gatesRequests.get() < 2 || vm.uiState.value.loading) {
                    delay(10L)
                }
            }
            delay(150L)

            assertEquals(2, gatesRequests.get())
            assertEquals(1, notifier.sessionNotifyCount.get())
            assertEquals(3, notifier.widgetRefreshCount.get())
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun blankServerUrlReturnsUnlinkedWithoutNetwork() = runTest {
        val storage = FakeWearSessionStorage(initialServerUrl = "", initialToken = "dks_wear_tok")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "")
        val cache = InMemoryWearSnapshotCache()
        val repo = WearGateRepository(storage, api, cache)

        assertEquals(WearLoadResult.Unlinked, repo.loadGateData())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun residentSeries4eGateOffersNoRelaysAndUsesFamilyCopy() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Cedar Entry",${gateWire(
                        "series4e",
                        liveRelays = false,
                        liveRelaysReason = "family"
                    )}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> jsonResponse(
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Cedar Entry",${gateWire(
                        "series4e",
                        liveRelays = false,
                        liveRelaysReason = "family",
                        openableRelays = null
                    )}},
                      "units":[{"directoryCode":"101","name":"Resident"}],
                      "unit":{"directoryCode":"101","name":"Resident","entryCode":"4829"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1}
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> jsonResponse(
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}"""
                )

                "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo, _, _) = newRepo(token = "wear_test_token_${"1".repeat(48)}", lastGatePhone = "2145550100")
        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertTrue(loaded.snapshot.relays.isEmpty())
        assertEquals("Unavailable", loaded.snapshot.statusText)
        assertEquals("Live relay control is not supported on Series 4E gates.", loaded.snapshot.relaysUnavailableReason)
        assertFalse(loaded.snapshot.relaysUnavailableReason.contains("System Settings", ignoreCase = true))
        assertFalse(loaded.snapshot.relaysUnavailableReason.contains("revision", ignoreCase = true))
    }

    @Test
    fun residentBoardRevisionBlockedGateHidesRevisionDetails() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge","boardRevision":"C",${gateWire(
                        "series30",
                        liveRelays = false,
                        liveRelaysReason = "boardRevision"
                    )}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> jsonResponse(
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        "series30",
                        liveRelays = false,
                        liveRelaysReason = "boardRevision",
                        openableRelays = null
                    )}},
                      "units":[{"directoryCode":"101","name":"Resident"}],
                      "unit":{"directoryCode":"101","name":"Resident","entryCode":"4829"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1}
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> jsonResponse(
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}"""
                )

                "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo, _, _) = newRepo(token = "wear_test_token_${"2".repeat(48)}", lastGatePhone = "2145550100")
        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertTrue(loaded.snapshot.relays.isEmpty())
        assertEquals("Unavailable", loaded.snapshot.statusText)
        assertEquals("Live relay control is not available on this gate.", loaded.snapshot.relaysUnavailableReason)
        assertFalse(loaded.snapshot.relaysUnavailableReason.contains("System Settings", ignoreCase = true))
        assertFalse(loaded.snapshot.relaysUnavailableReason.contains("revision", ignoreCase = true))
        assertFalse(loaded.snapshot.relaysUnavailableReason.contains(" C"))
    }

    @Test
    fun staffSeries4eAndBoardRevisionGatesUseReasonBasedStaffCopy() = runBlocking {
        // Series 4E staff fallback
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Cedar Entry",${gateWire(
                        "series4e",
                        liveRelays = false,
                        liveRelaysReason = "family"
                    )}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(404)

                "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                "/api/gates/2145550100/data" -> jsonResponse("""{"transactions":{"rows":[]}}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo4e, _, _) = newRepo(token = "wear_test_token_${"3".repeat(48)}", lastGatePhone = "2145550100")
        val loaded4e = repo4e.loadGateData() as WearLoadResult.Loaded
        assertTrue(loaded4e.snapshot.relays.isEmpty())
        assertEquals(
            "Live relay control is not supported on Series 4E gates.",
            loaded4e.snapshot.relaysUnavailableReason
        )

        // Board revision staff fallback
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge","boardRevision":"C",${gateWire(
                        "series30",
                        liveRelays = false,
                        liveRelaysReason = "boardRevision"
                    )}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(404)

                "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                "/api/gates/2145550100/data" -> jsonResponse("""{"transactions":{"rows":[]}}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repoRev, _, _) = newRepo(token = "wear_test_token_${"4".repeat(48)}", lastGatePhone = "2145550100")
        val loadedRev = repoRev.loadGateData() as WearLoadResult.Loaded
        assertTrue(loadedRev.snapshot.relays.isEmpty())
        assertEquals(
            "Live relay control is not supported on board revision C. Check Gate Connection in System Settings if the board revision is wrong.",
            loadedRev.snapshot.relaysUnavailableReason
        )
    }

    @Test
    fun staffFallbackFiltersRelay0WhenUnsupportedAndDropsOutOfBoundsRelays() = runBlocking {
        // Direct filterWearRelays check
        val items = (0..5).map { WearRelayItem(gatePhone = "2145550100", relay = it, name = "Relay $it") }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsRelay0 = false,
            maxRelays = 3
        )
        assertEquals(listOf(1, 2), filterWearRelays(items, caps).map { it.relay })

        // End-to-end staff fallback check
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        "series30",
                        maxRelays = 3,
                        supportsRelay0 = false,
                        openableRelays = "[0,1,2,3,5]"
                    )}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(404)

                "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                "/api/gates/2145550100/relays" -> jsonResponse(
                    """
                    {
                      "relays": [
                        { "relay": 0, "name": "Relay 0", "code": "0", "state": "Released" },
                        { "relay": 1, "name": "Relay 1", "code": "0", "state": "Released" },
                        { "relay": 2, "name": "Relay 2", "code": "0", "state": "Released" },
                        { "relay": 3, "name": "Relay 3", "code": "0", "state": "Released" },
                        { "relay": 5, "name": "Relay 5", "code": "0", "state": "Released" }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/gates/2145550100/data" -> jsonResponse("""{"transactions":{"rows":[]}}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo, _, _) = newRepo(token = "wear_test_token_${"5".repeat(48)}", lastGatePhone = "2145550100")
        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertEquals(listOf(1, 2), loaded.snapshot.relays.map { it.relay })
    }

    @Test
    fun residentFallbackUsesResidentSafeUnavailableMessage() = runBlocking {
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            liveRelays = false,
            liveRelaysReason = "boardRevision",
            liveRelaysMessage = "Board rev C requires Gate login."
        )
        val capsJson = ApiClientFactory.json.encodeToString(caps)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident","boardRevision":"C","connType":"network_tcp","systemFamily":"series30","openableRelays":[0,1],"capabilities":$capsJson}]}"""
                )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(404)

                "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                "/api/gates/2145550100/data" -> jsonResponse("""{"transactions":{"rows":[]}}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (repo, _, _) = newRepo(token = "wear_test_token_${"6".repeat(48)}", lastGatePhone = "2145550100")
        val result = repo.loadGateData()
        assertTrue("Expected Loaded, got $result", result is WearLoadResult.Loaded)
        val reason = (result as WearLoadResult.Loaded).snapshot.relaysUnavailableReason
        assertEquals(GateConnTypes.residentBuzzUnavailableMessage(caps), reason)
        assertFalse(reason.contains("rev C", ignoreCase = true))
        assertFalse(reason.contains("Gate login", ignoreCase = true))
    }

    @Test
    fun returnsNoGatesWithoutCallingPortalWhenGateListIsEmpty() = runTest {
        val portalCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/api/portal/") == true) {
                    portalCalls.incrementAndGet()
                }
                return when (request.path) {
                    "/api/gates" -> jsonResponse("""{"gates":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val (repo, _, _) = newRepo(token = "wear_test_token_${"7".repeat(48)}", lastGatePhone = "2145550100")
        val result = repo.loadGateData() as WearLoadResult.Loaded
        assertEquals("No gates assigned", result.snapshot.statusText)
        assertEquals(0, portalCalls.get())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelReportsPhoneSyncRequestFailureStates(): Unit = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = ViewModelStore()
        try {
            val (repo, _, _) = newRepo(token = null)
            val notifier = FakeWearSessionNotifier()
            var nextResult: WearPhoneSyncRequestResult = WearPhoneSyncRequestResult.PhoneNotConnected
            val vm = createViewModel(
                store = store,
                repo = repo,
                notifier = notifier,
                ioDispatcher = mainDispatcher,
                requestPhoneSync = { nextResult }
            )
            withTimeout(2_000L) { vm.uiState.first { !it.loading } }

            vm.requestSyncFromPhone()
            withTimeout(2_000L) { vm.uiState.first { it.syncStatus?.contains("Phone not connected") == true } }
            assertFalse(vm.uiState.value.syncBusy)

            nextResult = WearPhoneSyncRequestResult.PhoneAppNotInstalled
            vm.requestSyncFromPhone()
            withTimeout(2_000L) {
                vm.uiState.first { it.syncStatus?.contains("phone app not detected") == true }
            }

            nextResult = WearPhoneSyncRequestResult.SendFailed
            vm.requestSyncFromPhone()
            withTimeout(2_000L) { vm.uiState.first { it.syncStatus?.contains("Could not reach phone") == true } }
            assertFalse(vm.uiState.value.syncBusy)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelHandlesSyncErrorsAndReplyTimeoutAndCancelsTimeoutOnSyncEvent() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Main Gate","role":"resident",${gateWire()}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> jsonResponse(
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Main Gate",${gateWire(openableRelays = null)}},
                      "units":[{"directoryCode":"101","name":"Resident"}],
                      "unit":{"directoryCode":"101","name":"Resident","entryCode":"4829"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"requirePasskeyForBuzz":false},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1}
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> jsonResponse(
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                "/api/portal/gates/2145550100/activity" -> jsonResponse(
                    """{"rows":[],"showSnapshots":false}"""
                )

                else -> MockResponse().setResponseCode(404)
            }
        }

        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = ViewModelStore()
        try {
            val storage = FakeWearSessionStorage(
                initialServerUrl = server.url("/").toString().trimEnd('/'),
                initialToken = null
            )
            val api = ApiClientFactory.createApi(
                ApiClientFactory.createOkHttp(storage, AuthEventBus()),
                server.url("/").toString()
            )
            val repo = WearGateRepository(storage, api, InMemoryWearSnapshotCache())
            val notifier = FakeWearSessionNotifier()
            val vm = createViewModel(
                store = store,
                repo = repo,
                notifier = notifier,
                ioDispatcher = Dispatchers.IO,
                requestPhoneSync = { WearPhoneSyncRequestResult.Sent },
                syncReplyTimeoutMs = 200L
            )
            withTimeout(2_000L) { vm.uiState.first { !it.loading } }

            // Timeout fires when phone never replies.
            vm.requestSyncFromPhone()
            withTimeout(2_000L) { vm.uiState.first { it.syncStatus?.contains("Waiting for phone") == true } }
            mainDispatcher.scheduler.advanceTimeBy(250L)
            mainDispatcher.scheduler.runCurrent()
            assertTrue(vm.uiState.value.syncStatus?.contains("No reply from phone") == true)

            // Sync error cancels waiting state immediately.
            vm.requestSyncFromPhone()
            withTimeout(2_000L) { vm.uiState.first { it.syncStatus?.contains("Waiting for phone") == true } }
            notifier.emitSyncError("Could not create a watch session: JSON required")
            withTimeout(2_000L) {
                vm.uiState.first { it.syncStatus == "Could not create a watch session: JSON required" }
            }
            assertFalse(vm.uiState.value.syncBusy)
            mainDispatcher.scheduler.advanceTimeBy(250L)
            mainDispatcher.scheduler.runCurrent()
            assertEquals("Could not create a watch session: JSON required", vm.uiState.value.syncStatus)

            // Sync event + loaded session clears syncStatus and cancels timeout.
            vm.requestSyncFromPhone()
            withTimeout(2_000L) { vm.uiState.first { it.syncStatus?.contains("Waiting for phone") == true } }
            storage.saveSessionToken(
                "wear_test_token_${"f".repeat(48)}",
                serverOriginOf(storage.currentServerUrl()).orEmpty()
            )
            notifier.notifySessionUpdated()
            withTimeout(2_000L) { vm.uiState.first { it.linked && !it.loading } }
            mainDispatcher.scheduler.advanceTimeBy(250L)
            mainDispatcher.scheduler.runCurrent()
            assertNull(vm.uiState.value.syncStatus)
            assertTrue(vm.uiState.value.linked)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelDoesNotOverwriteFastSyncErrorArrivingDuringRequestPhoneSync(): Unit = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = ViewModelStore()
        try {
            val (repo, _, _) = newRepo(token = null)
            val notifier = FakeWearSessionNotifier()
            val allowSendReturn = CompletableDeferred<Unit>()
            val vm = createViewModel(
                store = store,
                repo = repo,
                notifier = notifier,
                ioDispatcher = mainDispatcher,
                requestPhoneSync = {
                    allowSendReturn.await()
                    WearPhoneSyncRequestResult.Sent
                },
                syncReplyTimeoutMs = 200L
            )
            withTimeout(2_000L) { vm.uiState.first { !it.loading } }

            vm.requestSyncFromPhone()
            assertTrue(vm.uiState.value.syncBusy)
            notifier.emitSyncError("Sign in on your phone before syncing to a watch.")
            withTimeout(2_000L) {
                vm.uiState.first { it.syncStatus == "Sign in on your phone before syncing to a watch." }
            }
            assertFalse(vm.uiState.value.syncBusy)

            allowSendReturn.complete(Unit)
            mainDispatcher.scheduler.advanceTimeBy(250L)
            mainDispatcher.scheduler.runCurrent()
            assertEquals("Sign in on your phone before syncing to a watch.", vm.uiState.value.syncStatus)
            assertFalse(vm.uiState.value.syncBusy)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun biometricLockBlocksPortalAndStaffBuzzAndHidesEntryCode() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeWearSessionStorage(
            initialServerUrl = baseUrl,
            initialToken = "dks_${"a".repeat(64)}",
            initialLastGate = "2145550100"
        )
        storage.setBiometricLockEnabled(true)
        var networkCalls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                networkCalls++
                return when (request.path) {
                    "/api/gates" -> jsonResponse(
                        """{"gates":[{"phoneNumber":"2145550100","siteName":"Main Gate","connType":"dks_cellular","systemFamily":"series30",${gateWire()}}]}"""
                    )

                    "/api/portal/gates/2145550100/me" -> jsonResponse(
                        """{"gate":{"phoneNumber":"2145550100","siteName":"Main Gate",${gateWire(
                            openableRelays = null
                        )}},"unit":{"directoryCode":"101","name":"Resident","entryCode":"4829"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Entry"}]},"reroll":{"remainingToday":1}}"""
                    )

                    "/api/portal/gates/2145550100/status" -> jsonResponse(
                        """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                    )

                    "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val cache = InMemoryWearSnapshotCache()
        val repo = WearGateRepository(storage, api, cache)

        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertEquals("", loaded.snapshot.entryCode)
        assertEquals("", cache.read().entryCode)

        val callsBeforeBuzz = networkCalls
        val portalRes = repo.buzzRelay(gatePhone = "2145550100", relay = 0, unitCode = "101", isPortal = true)
        val staffRes = repo.buzzRelay(gatePhone = "2145550100", relay = 0, isPortal = false)
        assertEquals(WearBuzzResult.RequiresPhoneUnlock, portalRes)
        assertEquals(WearBuzzResult.RequiresPhoneUnlock, staffRes)
        assertEquals(callsBeforeBuzz, networkCalls)
    }

    @Test
    fun signOutDuringLoadGateDataLeavesCacheEmpty() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeWearSessionStorage(
            initialServerUrl = baseUrl,
            initialToken = "dks_${"c".repeat(64)}",
            initialLastGate = "2145550100"
        )
        val cache = InMemoryWearSnapshotCache()
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, cache)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Main Gate","connType":"dks_cellular","systemFamily":"series30",${gateWire()}}]}"""
                )

                "/api/portal/gates/2145550100/me" -> jsonResponse(
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Main Gate",${gateWire(
                        openableRelays = null
                    )}},"unit":{"directoryCode":"101","name":"Resident","entryCode":"4829"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Entry"}]},"reroll":{"remainingToday":1}}"""
                )

                "/api/portal/gates/2145550100/status" -> {
                    runBlocking { repo.sessionMutex.withLock { repo.handleSignOutLocked() } }
                    jsonResponse("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                }

                "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val res = repo.loadGateData()
        assertEquals(WearLoadResult.Unlinked, res)
        assertFalse(cache.read().linked)
        assertNull(storage.currentSessionToken())
    }

    @Test
    fun legacySnapshotWithEntryCodeIsRewrittenOnDiskWhileOffline() {
        val backing = mutableMapOf<String, Any?>(
            "gate_snapshot_v1" to """{"linked":true,"gatePhone":"2145550100","entryCode":"4829"}"""
        )
        val prefs = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences::class.java.classLoader,
            arrayOf(android.content.SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getString" -> backing[args[0] as String] as? String ?: args[1] as? String

                "edit" -> {
                    val staged = mutableMapOf<String, String?>()
                    java.lang.reflect.Proxy.newProxyInstance(
                        android.content.SharedPreferences.Editor::class.java.classLoader,
                        arrayOf(android.content.SharedPreferences.Editor::class.java)
                    ) { editorProxy, eMethod, eArgs ->
                        when (eMethod.name) {
                            "putString" -> {
                                staged[eArgs[0] as String] = eArgs[1] as? String
                                editorProxy
                            }

                            "remove" -> {
                                staged[eArgs[0] as String] = null
                                editorProxy
                            }

                            "apply", "commit" -> {
                                for ((k, v) in staged) {
                                    if (v == null) backing.remove(k) else backing[k] = v
                                }
                                true
                            }

                            else -> editorProxy
                        }
                    }
                }

                else -> null
            }
        } as android.content.SharedPreferences

        val diskCache = SharedPreferencesWearSnapshotCache { prefs }
        val snap = diskCache.read()
        assertTrue(snap.linked)
        assertEquals("", snap.entryCode)
        val rewritten = backing["gate_snapshot_v1"] as String
        assertFalse(rewritten.contains("entryCode"))
        assertFalse(rewritten.contains("4829"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tapToActCooldownExpiryShowsUnknownInViewModel(): Unit = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = ViewModelStore()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeWearSessionStorage(
                initialServerUrl = baseUrl,
                initialToken = "dks_${"e".repeat(64)}",
                initialLastGate = "2145550100"
            )
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/api/gates" -> jsonResponse(
                        """{"gates":[{"phoneNumber":"2145550100","siteName":"North 1812","connType":"network_tcp","systemFamily":"series1812","openableRelays":[0],"capabilities":{"systemFamily":"series1812","liveRelays":true,"maxRelays":8,"supportsRelay0":true,"manualRelayRefreshOnly":true}}]}"""
                    )

                    "/api/portal/gates/2145550100/me" -> jsonResponse(
                        """{"gate":{"phoneNumber":"2145550100","siteName":"North 1812","connType":"network_tcp","systemFamily":"series1812","capabilities":{"systemFamily":"series1812","liveRelays":true,"maxRelays":8,"supportsRelay0":true,"manualRelayRefreshOnly":true}},"unit":{"directoryCode":"101","name":"Resident"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Entry"}]},"reroll":{"remainingToday":1}}"""
                    )

                    "/api/portal/gates/2145550100/activity" -> jsonResponse("""{"rows":[]}""")

                    "/api/portal/gates/2145550100/buzz" -> jsonResponse(
                        """{"ok":true,"alreadyOpen":false,"cooldownSeconds":2}"""
                    )

                    else -> MockResponse().setResponseCode(404)
                }
            }
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
            val cache = InMemoryWearSnapshotCache()
            val repo = WearGateRepository(storage, api, cache)
            val vm = createViewModel(
                store = store,
                repo = repo,
                notifier = FakeWearSessionNotifier(),
                ioDispatcher = Dispatchers.IO
            )
            withTimeout(2_000L) { vm.uiState.first { it.linked && !it.loading } }
            val relay = vm.uiState.value.snapshot.relays.single()
            vm.buzz(relay)
            withTimeout(2_000L) { vm.uiState.first { it.buzzingRelay == null && it.confirmation?.success == true } }
            assertEquals(2, vm.cooldownState.value.cooldownSeconds)
            mainDispatcher.scheduler.advanceTimeBy(3_000L)
            mainDispatcher.scheduler.runCurrent()
            withTimeout(2_000L) {
                while (cache.read().cooldownSeconds > 0) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            assertEquals(0, vm.cooldownState.value.cooldownSeconds)
            assertEquals("Unknown", vm.cooldownState.value.statusText)
            assertEquals("Unknown", cache.read().statusText)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    private fun createViewModel(
        store: ViewModelStore,
        repo: WearGateRepository,
        notifier: WearSessionNotifier,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        requestPhoneSync: suspend () -> WearPhoneSyncRequestResult = { WearPhoneSyncRequestResult.SendFailed },
        syncReplyTimeoutMs: Long = 15_000L
    ): WearGateViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = WearGateViewModel(
                repository = repo,
                notifier = notifier,
                requestPhoneSync = requestPhoneSync,
                ioDispatcher = ioDispatcher,
                syncReplyTimeoutMs = syncReplyTimeoutMs
            ) as T
        }
        return ViewModelProvider(store, factory)[WearGateViewModel::class.java]
    }

    private fun gateWire(
        family: String = "series30",
        connType: String = "dks_cellular",
        liveRelays: Boolean = true,
        liveRelaysReason: String? = null,
        maxRelays: Int = 19,
        supportsRelay0: Boolean = true,
        openableRelays: String? = "[0,1]"
    ): String {
        val caps = ApiClientFactory.json.encodeToString(
            GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = family,
                liveRelays = liveRelays,
                liveRelaysReason = liveRelaysReason,
                maxRelays = maxRelays,
                supportsRelay0 = supportsRelay0
            )
        )
        val openable = if (openableRelays != null) """"openableRelays":$openableRelays,""" else ""
        return """"connType":"$connType","systemFamily":"$family",$openable"capabilities":$caps"""
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/json")
        .setBody(body)
}
