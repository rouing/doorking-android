package com.doorking.gate.wear

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.normalizeServerUrl
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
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
    override fun read(): WearGateSnapshot = snapshot
    override fun write(snapshot: WearGateSnapshot) {
        this.snapshot = snapshot
    }
    override fun clear() {
        snapshot = WearGateSnapshot()
    }
}

private class FakeWearSessionStorage(
    initialServerUrl: String,
    initialToken: String? = null,
    initialLastGate: String? = null,
) : SessionStorage {
    private val _state = MutableStateFlow(
        StoredAuthState(
            serverUrl = normalizeServerUrl(initialServerUrl),
            sessionToken = initialToken,
            lastGatePhone = initialLastGate,
            loaded = true,
            tokenServerOrigin = initialToken?.let { serverOriginOf(initialServerUrl) },
        ),
    )
    override val state: StateFlow<StoredAuthState> = _state.asStateFlow()

    override fun currentServerUrl(): String = _state.value.serverUrl
    override fun currentSessionToken(): String? = _state.value.sessionToken
    override suspend fun awaitLoaded(): StoredAuthState = _state.value

    override suspend fun saveSessionToken(token: String) {
        _state.value = _state.value.copy(
            sessionToken = token,
            tokenServerOrigin = serverOriginOf(_state.value.serverUrl),
            loaded = true,
        )
    }

    override suspend fun clearSessionToken() {
        _state.value = _state.value.copy(
            sessionToken = null,
            tokenServerOrigin = null,
            lastGatePhone = null,
            loaded = true,
        )
    }

    override suspend fun setServerUrl(url: String) {
        _state.value = _state.value.copy(serverUrl = normalizeServerUrl(url), loaded = true)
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
        cache: InMemoryWearSnapshotCache = InMemoryWearSnapshotCache(),
    ): Triple<WearGateRepository, FakeWearSessionStorage, InMemoryWearSnapshotCache> {
        val url = baseUrl()
        val storage = FakeWearSessionStorage(
            initialServerUrl = url,
            initialToken = token,
            initialLastGate = lastGatePhone,
        )
        val okHttp = ApiClientFactory.createOkHttp(storage, AuthEventBus())
        val api = ApiClientFactory.createApi(okHttp, "$url/")
        val repo = WearGateRepository(
            sessionStorage = storage,
            api = api,
            cache = cache,
            clockMs = { 1_764_500_000_000L },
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
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Main Gate","role":"resident"}]}""",
                )
                "/api/portal/gates/2145550100/me" -> jsonResponse(
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Main Gate"},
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
                    """.trimIndent(),
                )
                "/api/portal/gates/2145550100/status" -> jsonResponse(
                    """{"available":true,"cooldownSeconds":0}""",
                )
                "/api/portal/gates/2145550100/activity" -> jsonResponse(
                    """
                    {
                      "rows":[
                        {"ts":1764500000,"date":"11/30","time":"08:15","eventType":"Portal Buzz","access":"Admit","relay":"0"}
                      ],
                      "showSnapshots":false
                    }
                    """.trimIndent(),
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
                statusText = "Ready",
            ),
        )
        val (repo, _, _) = newRepo(token = "dks_${"b".repeat(64)}", cache = cache)

        server.enqueue(jsonResponse("""{"ok":true,"alreadyOpen":false,"cooldownSeconds":12}"""))
        val opened = repo.buzzRelay("2145550100", 0, unitCode = "101", isPortal = true, relayLabel = "Vehicle Gate")
        assertEquals(
            WearBuzzResult.Opened(message = "Vehicle Gate opened", alreadyOpen = false, cooldownSeconds = 12),
            opened,
        )
        assertEquals("Wait 12s", cache.read().statusText)
        assertEquals(12, cache.read().cooldownSeconds)

        server.enqueue(jsonResponse("""{"ok":true,"alreadyOpen":true,"cooldownSeconds":5}"""))
        val alreadyOpen = repo.buzzRelay("2145550100", 0, unitCode = "101", isPortal = true, relayLabel = "Vehicle Gate")
        assertEquals(
            WearBuzzResult.Opened(message = "Vehicle Gate already open", alreadyOpen = true, cooldownSeconds = 5),
            alreadyOpen,
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Passkey required","stepUp":true}"""),
        )
        val stepUp = repo.buzzRelay("2145550100", 0, unitCode = "101", isPortal = true, relayLabel = "Vehicle Gate")
        assertEquals(WearBuzzResult.RequiresPhonePasskey, stepUp)
    }

    @Test
    fun fallsBackToStaffRelaysAndDataWhenPortalUnitUnavailable() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    """{"gates":[{"phoneNumber":"2145550101","siteName":"North Gate","role":"admin"}]}""",
                )
                "/api/portal/gates/2145550101/me" -> MockResponse().setResponseCode(404)
                "/api/portal/gates/2145550101/status" -> MockResponse().setResponseCode(404)
                "/api/portal/gates/2145550101/activity" -> MockResponse().setResponseCode(404)
                "/api/gates/2145550101/relays" -> jsonResponse(
                    """{"checkedAt":"2026-11-30T10:00:00Z","relays":[{"relay":1,"code":"0","state":"Normal","name":"Staff Gate"}]}""",
                )
                "/api/gates/2145550101/data" -> jsonResponse(
                    """{"transactions":{"rows":[{"ts":1764500000,"date":"11/30","time":"09:00","eventType":"Card","access":"Admit","relay":"1"}]}}""",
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
    fun handleSignOutClearsTokenAndCachedSnapshot() = runTest {
        val cache = InMemoryWearSnapshotCache()
        cache.write(WearGateSnapshot(linked = true, gatePhone = "2145550100", gateName = "Main Gate"))
        val (repo, storage, _) = newRepo(
            token = "dks_${"d".repeat(64)}",
            lastGatePhone = "2145550100",
            cache = cache,
        )

        repo.handleSignOut()

        assertNull(storage.currentSessionToken())
        assertNull(storage.state.value.lastGatePhone)
        assertFalse(cache.read().linked)
        assertTrue(cache.read().relays.isEmpty())
    }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json")
            .setBody(body)
}
