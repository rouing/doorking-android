package com.doorking.gate.car

import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingAuthInterceptor
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.fakes.FakeSessionStorage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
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

class CarGateRepositoryTest {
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

    private fun gateWire(
        family: String = "series30",
        connType: String = "dks_cellular",
        liveRelays: Boolean = true,
        liveRelaysReason: String? = null,
        fullImageSync: Boolean = true,
        incrementalTransactions: Boolean = true,
        maxRelays: Int = 19,
        supportsRelay0: Boolean = true,
        includeOpenable: Boolean = true
    ): String {
        val caps = ApiClientFactory.json.encodeToString(
            GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = family,
                liveRelays = liveRelays,
                liveRelaysReason = liveRelaysReason,
                fullImageSync = fullImageSync,
                incrementalTransactions = incrementalTransactions,
                maxRelays = maxRelays,
                supportsRelay0 = supportsRelay0
            )
        )
        val openable = if (includeOpenable) """"openableRelays":[0,1,2],""" else ""
        return """"connType":"$connType","systemFamily":"$family",$openable"capabilities":$caps"""
    }

    private fun createClient(
        token: String? = "dks_testtoken"
    ): Pair<FakeSessionStorage, com.doorking.gate.core.network.DoorkingApi> {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(
            initialServerUrl = baseUrl,
            initialToken = token
        )
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            "$baseUrl/"
        )
        return storage to api
    }

    @Test
    fun signedOutReturnsSignedOutState() = runTest {
        val (storage, api) = createClient(token = null)
        assertEquals(CarGateUiState.SignedOut, CarGateRepository.fetchState(storage, api))
    }

    @Test
    fun blankServerUrlReturnsSignedOutWithoutNetwork() = runTest {
        val storage = FakeSessionStorage(initialServerUrl = "", initialToken = "dks_testtoken")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "")
        assertEquals(CarGateUiState.SignedOut, CarGateRepository.fetchState(storage, api))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun residentWithMultipleRelaysSkipsListGatesAndReturnsReadyTilesAndBuzzCooldown() = runTest {
        val listGatesCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(
                    """
                    {
                      "loggedIn": true,
                      "user": "jordan@example.com",
                      "isResidentOnly": true,
                      "hasPortalUnit": true,
                      "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Condos", "role": "resident", ${gateWire()} }
                    }
                    """.trimIndent()
                )

                "/api/gates" -> {
                    listGatesCalls.incrementAndGet()
                    json(
                        """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge Condos","role":"resident",${gateWire()}}]}"""
                    )
                }

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Condos", ${gateWire(
                        includeOpenable = false
                    )} },
                      "unit": { "directoryCode": "101", "name": "Jordan Rivera" },
                      "portal": {
                        "enabled": true,
                        "buzzEnabled": true,
                        "buzzRelays": [0, 2],
                        "buzzRelayLabels": [
                          { "relay": 0, "name": "Main Gate" },
                          { "relay": 2, "name": "Walk Gate" }
                        ]
                      },
                      "reroll": { "usedToday": 0, "maxPerDay": 1, "remainingToday": 1 }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> json(
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                "/api/portal/gates/2145550100/buzz" -> json("""{"ok":true,"alreadyOpen":false,"cooldownSeconds":25}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (storage, api) = createClient()
        val state = CarGateRepository.fetchState(storage, api) as CarGateUiState.Ready
        assertEquals(0, listGatesCalls.get())
        assertEquals("Oakridge Condos", state.title)
        assertFalse(state.multipleGates)
        assertEquals(2, state.relays.size)
        assertEquals("Main Gate", state.relays[0].relayName)
        assertTrue(state.relays[0].canBuzz)
        assertEquals("Walk Gate", state.relays[1].relayName)

        val buzz = CarGateRepository.buzz(api, state.relays[0])
        assertEquals(CarBuzzResult.Opened("Main Gate opened", cooldownSeconds = 25), buzz)
    }

    @Test
    fun applyBuzzCooldownUpdatesGateTilesLocallyAndClearsBuzzingKey() {
        val current = CarGateUiState.Ready(
            title = "Doorking Gate",
            multipleGates = true,
            buzzingKey = "2145550100:0",
            relays = listOf(
                CarRelayTile(
                    key = "2145550100:0",
                    gatePhone = "2145550100",
                    gateName = "Oakridge Condos",
                    unitCode = "101",
                    relay = 0,
                    relayName = "Main Gate",
                    statusText = "Tap to open",
                    canBuzz = true,
                    requirePasskey = false
                ),
                CarRelayTile(
                    key = "2145550100:2",
                    gatePhone = "2145550100",
                    gateName = "Oakridge Condos",
                    unitCode = "101",
                    relay = 2,
                    relayName = "Walk Gate",
                    statusText = "Tap to open",
                    canBuzz = true,
                    requirePasskey = false
                ),
                CarRelayTile(
                    key = "2145550200:0",
                    gatePhone = "2145550200",
                    gateName = "West Annex",
                    unitCode = "202",
                    relay = 0,
                    relayName = "North Entry",
                    statusText = "Tap to open",
                    canBuzz = true,
                    requirePasskey = false
                )
            )
        )

        val updated = CarGateRepository.applyBuzzCooldown(current, "2145550100", 22)
        assertEquals(null, updated.buzzingKey)
        assertEquals("Wait 22s", updated.relays[0].statusText)
        assertFalse(updated.relays[0].canBuzz)
        assertEquals(22, updated.relays[0].cooldownSeconds)
        assertEquals("Wait 22s", updated.relays[1].statusText)
        assertEquals(22, updated.relays[1].cooldownSeconds)
        assertEquals("Tap to open", updated.relays[2].statusText)
        assertTrue(updated.relays[2].canBuzz)
    }

    @Test
    fun passkeyRequiredGateReportsRequiresPhonePasskey() = runTest {
        val (_, api) = createClient()
        val tile = CarRelayTile(
            key = "2145550100:0",
            gatePhone = "2145550100",
            gateName = "Oakridge Condos",
            unitCode = "101",
            relay = 0,
            relayName = "Main Gate",
            statusText = "Passkey on phone",
            canBuzz = false,
            requirePasskey = true
        )
        assertEquals(CarBuzzResult.RequiresPhonePasskey, CarGateRepository.buzz(api, tile))
    }

    @Test
    fun cooldownStateMarksTileNonBuzzable() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(
                    """
                    {
                      "loggedIn": true,
                      "user": "jordan@example.com",
                      "isResidentOnly": true,
                      "hasPortalUnit": true,
                      "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Condos", "role": "resident", ${gateWire()} }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Condos", ${gateWire(
                        includeOpenable = false
                    )} },
                      "unit": { "directoryCode": "101", "name": "Jordan Rivera" },
                      "portal": {
                        "enabled": true,
                        "buzzEnabled": true,
                        "buzzRelays": [0],
                        "buzzRelayLabels": [{ "relay": 0, "name": "Main Gate" }]
                      },
                      "reroll": { "usedToday": 0, "maxPerDay": 1, "remainingToday": 1 }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> json(
                    """{"available":true,"cooldownSeconds":18,"liveRelaysSupported":true}"""
                )

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (storage, api) = createClient()
        val state = CarGateRepository.fetchState(storage, api) as CarGateUiState.Ready
        assertEquals("Wait 18s", state.relays.single().statusText)
        assertFalse(state.relays.single().canBuzz)
    }

    @Test
    fun refreshStatusesOnlyCallsPortalStatusOncePerDistinctGateAndUpdatesTiles() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/portal/gates/2145550100/status" -> json(
                    """{"available":true,"cooldownSeconds":24,"liveRelaysSupported":true}"""
                )

                "/api/portal/gates/2145550200/status" -> json(
                    """{"available":false,"busyReason":"pulling","percent":60,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (_, api) = createClient()
        val initial = CarGateUiState.Ready(
            title = "Doorking Gate",
            multipleGates = true,
            relays = listOf(
                CarRelayTile(
                    key = "2145550100:0",
                    gatePhone = "2145550100",
                    gateName = "Oakridge Condos",
                    unitCode = "101",
                    relay = 0,
                    relayName = "Main Gate",
                    statusText = "Tap to open",
                    canBuzz = true,
                    requirePasskey = false
                ),
                CarRelayTile(
                    key = "2145550100:2",
                    gatePhone = "2145550100",
                    gateName = "Oakridge Condos",
                    unitCode = "101",
                    relay = 2,
                    relayName = "Walk Gate",
                    statusText = "Tap to open",
                    canBuzz = true,
                    requirePasskey = false
                ),
                CarRelayTile(
                    key = "2145550200:0",
                    gatePhone = "2145550200",
                    gateName = "West Annex",
                    unitCode = "202",
                    relay = 0,
                    relayName = "North Entry",
                    statusText = "Tap to open",
                    canBuzz = true,
                    requirePasskey = false
                )
            )
        )

        val refreshed = CarGateRepository.refreshStatusesOnly(api, initial)

        // Only 2 HTTP calls total (one /status per distinct gatePhone — fetched in parallel).
        assertEquals(2, server.requestCount)
        val paths = setOf(server.takeRequest().path, server.takeRequest().path)
        assertEquals(
            setOf("/api/portal/gates/2145550100/status", "/api/portal/gates/2145550200/status"),
            paths
        )

        // Both relays on gate 2145550100 updated to cooldown state.
        assertEquals("Wait 24s", refreshed.relays[0].statusText)
        assertFalse(refreshed.relays[0].canBuzz)
        assertFalse(refreshed.relays[0].isBusy)
        assertEquals(24, refreshed.relays[0].cooldownSeconds)

        assertEquals("Wait 24s", refreshed.relays[1].statusText)
        assertFalse(refreshed.relays[1].canBuzz)
        assertEquals(24, refreshed.relays[1].cooldownSeconds)

        // Relay on gate 2145550200 updated to busy 60%.
        assertEquals("Busy 60%", refreshed.relays[2].statusText)
        assertFalse(refreshed.relays[2].canBuzz)
        assertTrue(refreshed.relays[2].isBusy)
        assertEquals(0, refreshed.relays[2].cooldownSeconds)
    }

    @Test
    fun tickLocalCooldownCountsDownAndReenablesBuzzAtZero() {
        val state = CarGateUiState.Ready(
            title = "Oakridge Condos",
            multipleGates = false,
            relays = listOf(
                CarRelayTile(
                    key = "2145550100:0",
                    gatePhone = "2145550100",
                    gateName = "Oakridge Condos",
                    unitCode = "101",
                    relay = 0,
                    relayName = "Main Gate",
                    statusText = "Wait 2s",
                    canBuzz = false,
                    requirePasskey = false,
                    cooldownSeconds = 2
                )
            )
        )

        val afterOne = CarGateRepository.tickLocalCooldown(state, 1)
        assertEquals("Wait 1s", afterOne.relays.single().statusText)
        assertEquals(1, afterOne.relays.single().cooldownSeconds)
        assertFalse(afterOne.relays.single().canBuzz)

        val afterTwo = CarGateRepository.tickLocalCooldown(afterOne, 1)
        assertEquals("Tap to open", afterTwo.relays.single().statusText)
        assertEquals(0, afterTwo.relays.single().cooldownSeconds)
        assertTrue(afterTwo.relays.single().canBuzz)
    }

    @Test
    fun buzzOn403StepUpFailsFastWithoutInvokingInteractiveCoordinator() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_testtoken")
        val events = AuthEventBus()
        var prompted = 0
        val interceptor = DoorkingAuthInterceptor(storage, events, ApiClientFactory.json) {
            prompted++
            true
        }
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, events, authInterceptor = interceptor),
            "$baseUrl/"
        )
        server.enqueue(json("""{"stepUp":true,"hasPasskey":true,"error":"Confirm on phone"}""", code = 403))

        val tile = CarRelayTile(
            key = "2145550100:0",
            gatePhone = "2145550100",
            gateName = "Oakridge Condos",
            unitCode = "101",
            relay = 0,
            relayName = "Main Gate",
            statusText = "Tap to open",
            canBuzz = true,
            requirePasskey = false
        )
        assertEquals(CarBuzzResult.RequiresPhonePasskey, CarGateRepository.buzz(api, tile))
        assertEquals(0, prompted)
    }

    @Test
    fun refreshStatusesOnlyPreservesPasskeyRequirement() = runTest {
        server.enqueue(json("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""))

        val (_, api) = createClient()
        val initial = CarGateUiState.Ready(
            title = "Oakridge Condos",
            multipleGates = false,
            relays = listOf(
                CarRelayTile(
                    key = "2145550100:0",
                    gatePhone = "2145550100",
                    gateName = "Oakridge Condos",
                    unitCode = "101",
                    relay = 0,
                    relayName = "Main Gate",
                    statusText = "Passkey on phone",
                    canBuzz = false,
                    requirePasskey = true
                )
            )
        )

        val refreshed = CarGateRepository.refreshStatusesOnly(api, initial)
        assertEquals(1, server.requestCount)
        assertEquals("Passkey on phone", refreshed.relays.single().statusText)
        assertFalse(refreshed.relays.single().canBuzz)
    }

    @Test
    fun carScreenUsesReducedIdlePollingAndCapsErrorRetries() {
        assertEquals(45_000L, ResidentGateCarScreen.IDLE_POLL_MS)
        assertEquals(120_000L, ResidentGateCarScreen.IDLE_POLL_WITH_PUSH_MS)
        assertEquals(45_000L, ResidentGateCarScreen.idlePollIntervalMs(pushOptIn = false))
        assertEquals(120_000L, ResidentGateCarScreen.idlePollIntervalMs(pushOptIn = true))
        assertEquals(5, ResidentGateCarScreen.MAX_POLL_ERRORS)
        assertFalse(ResidentGateCarScreen.shouldStopErrorPolling(0))
        assertFalse(ResidentGateCarScreen.shouldStopErrorPolling(4))
        assertTrue(ResidentGateCarScreen.shouldStopErrorPolling(5))

        // Cooldown UI invalidation fires on first tick, 5-second boundaries, and 0s completion only.
        assertTrue(
            ResidentGateCarScreen.shouldInvalidateCooldownTick(isFirstTick = true, remainingSeconds = listOf(19))
        )
        assertFalse(
            ResidentGateCarScreen.shouldInvalidateCooldownTick(isFirstTick = false, remainingSeconds = listOf(19))
        )
        assertFalse(
            ResidentGateCarScreen.shouldInvalidateCooldownTick(isFirstTick = false, remainingSeconds = listOf(16))
        )
        assertTrue(
            ResidentGateCarScreen.shouldInvalidateCooldownTick(isFirstTick = false, remainingSeconds = listOf(15))
        )
        assertTrue(
            ResidentGateCarScreen.shouldInvalidateCooldownTick(isFirstTick = false, remainingSeconds = listOf(0))
        )
    }

    @Test
    fun imServerModemGateHasNoBuzzableTilesAndNeverBuzzes() = runTest {
        val buzzCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(
                    """
                    {
                      "loggedIn": true,
                      "user": "jordan@example.com",
                      "isResidentOnly": true,
                      "hasPortalUnit": true,
                      "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Condos", "role": "resident", ${gateWire(
                        connType = "im_server_modem",
                        liveRelays = false,
                        fullImageSync = false
                    )} }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Oakridge Condos",
                        ${gateWire(
                        connType = "im_server_modem",
                        liveRelays = false,
                        fullImageSync = false,
                        includeOpenable = false
                    )}
                      },
                      "unit": { "directoryCode": "101", "name": "Jordan Rivera" },
                      "portal": {
                        "enabled": true,
                        "buzzEnabled": false,
                        "buzzRelays": [],
                        "buzzRelayLabels": []
                      },
                      "reroll": { "usedToday": 0, "maxPerDay": 1, "remainingToday": 1 }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" ->
                    json("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}""")

                "/api/portal/gates/2145550100/buzz" -> {
                    buzzCalls.incrementAndGet()
                    json("""{"error":"Live relays are not available"}""", code = 409)
                }

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (storage, api) = createClient()
        val state = CarGateRepository.fetchState(storage, api)
        assertEquals(CarGateUiState.NoBuzzableGates(GateConnTypes.residentBuzzUnavailableMessage()), state)

        val staleTile = CarRelayTile(
            key = "2145550100:0",
            gatePhone = "2145550100",
            gateName = "Oakridge Condos",
            relay = 0,
            relayName = "Main Gate",
            unitCode = "101",
            statusText = "Unavailable",
            canBuzz = false,
            requirePasskey = false,
            liveRelaysUnavailable = true
        )
        assertEquals(
            CarBuzzResult.Failed(GateConnTypes.residentBuzzUnavailableMessage()),
            CarGateRepository.buzz(api, staleTile)
        )
        assertEquals(0, buzzCalls.get())
    }

    @Test
    fun series4eGateHasNoBuzzableTilesAndUsesFamilyCopy() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(
                    """
                    {
                      "loggedIn": true,
                      "user": "jordan@example.com",
                      "isResidentOnly": true,
                      "hasPortalUnit": true,
                      "gate": { "phoneNumber": "2145550100", "siteName": "Cedar Entry", "role": "resident", ${gateWire(
                        family = "series4e",
                        liveRelays = false,
                        liveRelaysReason = "family"
                    )} }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Cedar Entry",
                        ${gateWire(
                        family = "series4e",
                        liveRelays = false,
                        liveRelaysReason = "family",
                        includeOpenable = false
                    )}
                      },
                      "unit": { "directoryCode": "101", "name": "Jordan Rivera" },
                      "portal": {
                        "enabled": true,
                        "buzzEnabled": true,
                        "buzzRelays": [0],
                        "buzzRelayLabels": [{ "relay": 0, "name": "Main Gate" }]
                      },
                      "reroll": { "usedToday": 0, "maxPerDay": 1, "remainingToday": 1 }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" ->
                    json("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (storage, api) = createClient()
        val state = CarGateRepository.fetchState(storage, api)
        assertTrue(state is CarGateUiState.NoBuzzableGates)
        val reason = (state as CarGateUiState.NoBuzzableGates).reason
        assertEquals("Live relay control is not supported on Series 4E gates.", reason)
        assertFalse(reason.contains("System Settings", ignoreCase = true))
        assertFalse(reason.contains("revision", ignoreCase = true))
    }

    @Test
    fun boardRevisionBlockedGateHasNoBuzzableTilesAndHidesRevisionDetails() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(
                    """
                    {
                      "loggedIn": true,
                      "user": "jordan@example.com",
                      "isResidentOnly": true,
                      "hasPortalUnit": true,
                      "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Condos", "role": "resident", "boardRevision": "C", ${gateWire(
                        family = "series30",
                        liveRelays = false,
                        liveRelaysReason = "boardRevision"
                    )} }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Oakridge Condos",
                        ${gateWire(
                        family = "series30",
                        liveRelays = false,
                        liveRelaysReason = "boardRevision",
                        includeOpenable = false
                    )}
                      },
                      "unit": { "directoryCode": "101", "name": "Jordan Rivera" },
                      "portal": {
                        "enabled": true,
                        "buzzEnabled": true,
                        "buzzRelays": [0],
                        "buzzRelayLabels": [{ "relay": 0, "name": "Main Gate" }]
                      },
                      "reroll": { "usedToday": 0, "maxPerDay": 1, "remainingToday": 1 }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" ->
                    json("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val (storage, api) = createClient()
        val state = CarGateRepository.fetchState(storage, api)
        assertTrue(state is CarGateUiState.NoBuzzableGates)
        val reason = (state as CarGateUiState.NoBuzzableGates).reason
        assertEquals("Live relay control is not available on this gate.", reason)
        assertFalse(reason.contains("System Settings", ignoreCase = true))
        assertFalse(reason.contains("revision", ignoreCase = true))
        assertFalse(reason.contains(" C"))
    }
}
