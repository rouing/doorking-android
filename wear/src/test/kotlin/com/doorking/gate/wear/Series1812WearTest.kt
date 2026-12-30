package com.doorking.gate.wear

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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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

private class TestWearSnapshotCache : WearSnapshotCache {
    private var snapshot = WearGateSnapshot()
    override fun read(): WearGateSnapshot = snapshot
    override fun write(snapshot: WearGateSnapshot) {
        this.snapshot = snapshot
    }
    override fun clear() {
        snapshot = WearGateSnapshot()
    }
}

private class TestWearSessionStorage(serverUrl: String, token: String, lastGatePhone: String? = null) :
    SessionStorage {
    private val _state = MutableStateFlow(
        StoredAuthState(
            serverUrl = normalizeServerUrl(serverUrl, fallback = ""),
            sessionToken = token,
            lastGatePhone = lastGatePhone,
            loaded = true,
            tokenServerOrigin = serverOriginOf(serverUrl)
        )
    )
    override val state: StateFlow<StoredAuthState> = _state.asStateFlow()
    override fun currentServerUrl(): String = _state.value.serverUrl
    override fun currentSessionToken(): String? = _state.value.sessionToken
    override suspend fun awaitLoaded(): StoredAuthState = _state.value
    override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean = true
    override suspend fun clearSessionToken() = Unit
    override suspend fun setServerUrl(url: String) = Unit
    override suspend fun setLastGatePhone(phone: String?) = Unit
    override suspend fun setThemeMode(mode: ThemeMode) = Unit
    override suspend fun setBiometricLockEnabled(enabled: Boolean) = Unit
    override suspend fun setBiometricKeyId(keyId: String?) = Unit
    override suspend fun setHardwareVideoDecoding(enabled: Boolean) = Unit
}

class Series1812WearTest {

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

    private fun json(body: String, code: Int = 200) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    private fun capsJson(
        family: String = GateSystemFamilies.SERIES1812,
        maxRelays: Int = 8,
        supportsRelay0: Boolean = true,
        manualRelayRefreshOnly: Boolean = false
    ): String = ApiClientFactory.json.encodeToString(
        GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = family,
            liveRelays = true,
            maxRelays = maxRelays,
            supportsRelay0 = supportsRelay0,
            manualRelayRefreshOnly = manualRelayRefreshOnly
        )
    )

    @Test
    fun manualRelayRefreshOnlyReadsServerCapabilityFlag() {
        assertFalse(GateCapabilities.EMPTY_RESTRICTED.manualRelayRefreshOnly)
        assertTrue(
            ApiClientFactory.json.decodeFromString(
                GateCapabilities.serializer(),
                capsJson(manualRelayRefreshOnly = true)
            ).manualRelayRefreshOnly
        )
    }

    @Test
    fun mapRelayStateCodeTwoToUnknown() {
        assertEquals("Unknown", mapWearRelayStateLabel("2"))
        assertEquals("Unknown", mapWearRelayStateLabel(" 2 "))
        assertEquals("Unknown", mapWearRelayStateLabel(state = "", code = "2"))
        assertEquals("Unknown", mapWearRelayStateLabel(state = "unknown", code = "0"))
        assertEquals("Released", mapWearRelayStateLabel("Released"))
        assertEquals("0", mapWearRelayStateLabel("0"))
        assertEquals("", mapWearRelayStateLabel(null))
    }

    @Test
    fun filterWearRelaysCapsByCapabilities() {
        val relays = (0..10).map {
            WearRelayItem(gatePhone = "2145550100", relay = it, name = "Relay $it")
        }
        val caps1812 = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES1812,
            maxRelays = 8,
            supportsRelay0 = true
        )
        val caps30 = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true
        )
        assertEquals((0..7).toList(), filterWearRelays(relays, caps1812).map { it.relay })
        assertEquals((0..10).toList(), filterWearRelays(relays, caps30).map { it.relay })
    }

    @Test
    fun staff1812NetworkTcpSkipsRelayStatusFetchAndProducesEightUnknownRelays() = runBlocking {
        val relaysCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> json(
                    """
                    {
                      "gates": [
                        {
                          "phoneNumber": "2145550100",
                          "siteName": "North 1812",
                          "connType": "network_tcp",
                          "systemFamily": "series1812",
                          "openableRelays": [0, 1, 2, 3, 4, 5, 6, 7],
                          "capabilities": ${capsJson(manualRelayRefreshOnly = true)}
                        }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json("""{"error":"not resident"}""", 404)

                "/api/portal/gates/2145550100/activity" -> json("""{"rows":[]}""")

                "/api/gates/2145550100/relays" -> {
                    relaysCalls.incrementAndGet()
                    json("""{"relays":[]}""")
                }

                "/api/gates/2145550100/prefs" -> json(
                    """{"relayLabels":{"0":"Front Gate","3":"Service Door"}}"""
                )

                "/api/gates/2145550100/data" -> json("""{"transactions":{"rows":[]}}""")

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = TestWearSessionStorage(baseUrl, "dks_${"2".repeat(64)}", "2145550100")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, TestWearSnapshotCache())

        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertEquals(0, relaysCalls.get())
        assertTrue(loaded.snapshot.tapToActOnly)
        assertEquals("Unknown", loaded.snapshot.statusText)
        assertEquals(8, loaded.snapshot.relays.size)
        assertEquals("Front Gate", loaded.snapshot.relays[0].name)
        assertEquals("Relay 1", loaded.snapshot.relays[1].name)
        assertEquals("Service Door", loaded.snapshot.relays[3].name)
        assertTrue(loaded.snapshot.relays.all { it.stateLabel == "Unknown" })
    }

    @Test
    fun staff1812CellularMapsRelayCodeTwoToUnknown() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> json(
                    """
                    {
                      "gates": [
                        {
                          "phoneNumber": "2145550100",
                          "siteName": "North 1812",
                          "connType": "dks_cellular",
                          "systemFamily": "series1812",
                          "openableRelays": [0, 1, 2, 3, 4, 5, 6, 7],
                          "capabilities": ${capsJson()}
                        }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json("""{"error":"not resident"}""", 404)

                "/api/portal/gates/2145550100/activity" -> json("""{"rows":[]}""")

                "/api/gates/2145550100/relays" -> json(
                    """
                    {
                      "relays": [
                        { "relay": 0, "name": "Main", "code": "0", "state": "Released" },
                        { "relay": 2, "name": "Aux 2", "code": "2", "state": "" },
                        { "relay": 8, "name": "Out of range", "code": "0", "state": "Released" }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/gates/2145550100/data" -> json("""{"transactions":{"rows":[]}}""")

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = TestWearSessionStorage(baseUrl, "dks_${"3".repeat(64)}", "2145550100")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, TestWearSnapshotCache())

        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertFalse(loaded.snapshot.tapToActOnly)
        assertEquals(listOf(0, 2), loaded.snapshot.relays.map { it.relay })
        assertEquals("Unknown", loaded.snapshot.relays[1].stateLabel)
    }

    @Test
    fun staffBuzzRelayCallsPulseEndpoint() = runBlocking {
        var recordedPath: String? = null
        var recordedMethod: String? = null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.method == "POST" && request.path == "/api/gates/2145550100/relays/3/pulse" -> {
                    recordedPath = request.path
                    recordedMethod = request.method
                    json("""{"ok":true,"relay":3,"pulseSeconds":4,"alreadyOpen":false}""")
                }

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = TestWearSessionStorage(baseUrl, "dks_${"5".repeat(64)}", "2145550100")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, TestWearSnapshotCache())

        val result = repo.buzzRelay(gatePhone = "2145550100", relay = 3, isPortal = false, relayLabel = "Service Door")
        assertEquals(WearBuzzResult.Opened(message = "Service Door opened", alreadyOpen = false), result)
        assertEquals("POST", recordedMethod)
        assertEquals("/api/gates/2145550100/relays/3/pulse", recordedPath)
    }

    @Test
    fun portal1812NetworkTcpSkipsStatusFetchAndFiltersRelays() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> json(
                    """
                    {
                      "gates": [
                        {
                          "phoneNumber": "2145550100",
                          "siteName": "North 1812",
                          "connType": "network_tcp",
                          "systemFamily": "series1812",
                          "openableRelays": [0, 7],
                          "capabilities": ${capsJson(manualRelayRefreshOnly = true)}
                        }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "North 1812",
                        "connType": "network_tcp",
                        "systemFamily": "series1812",
                        "capabilities": ${capsJson(manualRelayRefreshOnly = true)}
                      },
                      "unit": { "directoryCode": "24", "name": "Jordan" },
                      "portal": {
                        "enabled": true,
                        "buzzEnabled": true,
                        "buzzRelays": [0, 7, 8],
                        "buzzRelayLabels": [
                          { "relay": 0, "name": "Main" },
                          { "relay": 7, "name": "Aux 7" },
                          { "relay": 8, "name": "Out of range" }
                        ]
                      },
                      "reroll": { "remainingToday": 1 }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                }

                "/api/portal/gates/2145550100/activity" -> json("""{"rows":[]}""")

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = TestWearSessionStorage(baseUrl, "dks_${"4".repeat(64)}", "2145550100")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, TestWearSnapshotCache())

        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertEquals(0, statusCalls.get())
        assertTrue(loaded.snapshot.tapToActOnly)
        assertEquals("Unknown", loaded.snapshot.statusText)
        assertEquals(listOf(0, 7), loaded.snapshot.relays.map { it.relay })
    }

    @Test
    fun staff1812NetworkTcpRespectsOpenableRelays() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> json(
                    """
                    {
                      "gates": [
                        {
                          "phoneNumber": "2145550100",
                          "siteName": "North 1812",
                          "connType": "network_tcp",
                          "systemFamily": "series1812",
                          "openableRelays": [0, 1],
                          "capabilities": ${capsJson(manualRelayRefreshOnly = true)}
                        }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json("""{"error":"not resident"}""", 404)

                "/api/portal/gates/2145550100/activity" -> json("""{"rows":[]}""")

                "/api/gates/2145550100/prefs" -> json(
                    """{"relayLabels":{"0":"Front Gate","1":"Side Gate","2":"Unused"}}"""
                )

                "/api/gates/2145550100/data" -> json("""{"transactions":{"rows":[]}}""")

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = TestWearSessionStorage(baseUrl, "dks_${"6".repeat(64)}", "2145550100")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, TestWearSnapshotCache())

        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertTrue(loaded.snapshot.tapToActOnly)
        assertEquals(listOf(0, 1), loaded.snapshot.relays.map { it.relay })
        assertEquals(listOf("Front Gate", "Side Gate"), loaded.snapshot.relays.map { it.name })
    }

    @Test
    fun staff1812NetworkTcpRespectsEmptyOpenableRelays() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> json(
                    """
                    {
                      "gates": [
                        {
                          "phoneNumber": "2145550100",
                          "siteName": "North 1812",
                          "connType": "network_tcp",
                          "systemFamily": "series1812",
                          "openableRelays": [],
                          "capabilities": ${capsJson(manualRelayRefreshOnly = true)}
                        }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json("""{"error":"not resident"}""", 404)

                "/api/portal/gates/2145550100/activity" -> json("""{"rows":[]}""")

                "/api/gates/2145550100/prefs" -> json("""{"relayLabels":{"0":"Front Gate"}}""")

                "/api/gates/2145550100/data" -> json("""{"transactions":{"rows":[]}}""")

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = TestWearSessionStorage(baseUrl, "dks_${"7".repeat(64)}", "2145550100")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, TestWearSnapshotCache())

        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertTrue(loaded.snapshot.tapToActOnly)
        assertTrue(loaded.snapshot.relays.isEmpty())
    }

    @Test
    fun missingCapabilitiesFailClosedOnWearWithoutFetchingRelays() = runBlocking {
        val relaysCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> json(
                    """
                    {
                      "gates": [
                        {
                          "phoneNumber": "2145550100",
                          "siteName": "Restricted Gate",
                          "connType": "dks_cellular",
                          "systemFamily": "series1812",
                          "openableRelays": [0, 1]
                        }
                      ]
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json("""{"error":"not resident"}""", 404)

                "/api/portal/gates/2145550100/activity" -> json("""{"rows":[]}""")

                "/api/gates/2145550100/relays" -> {
                    relaysCalls.incrementAndGet()
                    json("""{"relays":[]}""")
                }

                "/api/gates/2145550100/data" -> json("""{"transactions":{"rows":[]}}""")

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = TestWearSessionStorage(baseUrl, "dks_${"8".repeat(64)}", "2145550100")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val repo = WearGateRepository(storage, api, TestWearSnapshotCache())

        val loaded = repo.loadGateData() as WearLoadResult.Loaded
        assertEquals(0, relaysCalls.get())
        assertFalse(loaded.snapshot.tapToActOnly)
        assertTrue(loaded.snapshot.relays.isEmpty())
        assertEquals("Unavailable", loaded.snapshot.statusText)
    }
}
