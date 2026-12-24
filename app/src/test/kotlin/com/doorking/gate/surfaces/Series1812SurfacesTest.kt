package com.doorking.gate.surfaces

import com.doorking.gate.ai.GateAppFunctionException
import com.doorking.gate.ai.GateAppFunctionLogic
import com.doorking.gate.car.CarGateRepository
import com.doorking.gate.car.CarGateUiState
import com.doorking.gate.car.CarRelayTile
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.RelayStateCodes
import com.doorking.gate.core.network.isUnknownRelay
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.tile.GateRelayTileConfig
import com.doorking.gate.tile.GateRelayTileManager
import com.doorking.gate.widget.GateWidgetRepository
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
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

class Series1812SurfacesTest {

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

    private val series1812CapsJson = """{
                          "liveRelays": true, "fullImageSync": true, "incrementalTransactions": false,
                          "serverInitiated": true, "systemFamily": "series1812", "maxRelays": 8,
                          "builtInRelays": 2, "maxDirectorySlots": 100, "imageSizeBytes": 0,
                          "writesEnabled": true, "supportsTracker": false, "supportsElevators": false,
                          "supportsApb": false, "supportsAreaCodes": false, "supportsDirDigits": false,
                          "supportsHiddenDirectory": false, "supportsCards": false, "supportsSecurityLevels": false,
                          "supportsFlashCodes": false, "supportsCallForward": false, "supportsDnd": false,
                          "supportsBoardEmail": false, "supportsDeviceTypes": true, "supportsResidentTimeZones": false,
                          "entryCodeDigits": 4, "allowedConnTypes": ["network_tcp"], "areaCodeModes": [],
                          "supportsOutsideLineDigit": false, "supportsDownloadStamps": false, "supportsMemPlus": false,
                          "supportsRelay0": true, "serialBauds": [9600, 19200], "localRelays": false,
                          "manualRelayRefreshOnly": true
                        }"""

    @Test
    fun manualRelayRefreshOnlyDecodesFromServerCapabilities() {
        assertFalse(GateCapabilities.EMPTY_RESTRICTED.manualRelayRefreshOnly)
        val decoded = ApiClientFactory.json.decodeFromString(GateCapabilities.serializer(), series1812CapsJson)
        assertTrue(decoded.manualRelayRefreshOnly)
        val defaulted = ApiClientFactory.json.decodeFromString(
            GateCapabilities.serializer(),
            series1812CapsJson.replace(",\n                          \"manualRelayRefreshOnly\": true", "")
        )
        assertFalse(defaulted.manualRelayRefreshOnly)
    }

    @Test
    fun relayFilterEnforcesCapabilitiesAndOpenableRelays() {
        val caps1812 = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES1812,
            maxRelays = 8,
            supportsRelay0 = true
        )
        assertEquals((0..7).toList(), GateRelayFilter.filter(caps1812, (0..7).toList(), (0..10).toList()))
        assertEquals(listOf(0, 7), GateRelayFilter.filter(caps1812, listOf(0, 7, 8)))

        val caps30 = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true
        )
        assertEquals((0..10).toList(), GateRelayFilter.filter(caps30, (0..18).toList(), (0..10).toList()))
        assertEquals(emptyList<Int>(), GateRelayFilter.filter(caps30, emptyList(), (0..10).toList()))
    }

    @Test
    fun tileSyncPlanFiltersNegativeRelaysAndClampsToMaxSlots() {
        val configs = listOf(
            GateRelayTileConfig("2145550100", "West Gate", -1, "Invalid", systemFamily = GateSystemFamilies.SERIES1812),
            GateRelayTileConfig("2145550100", "West Gate", 0, "Main", systemFamily = GateSystemFamilies.SERIES1812),
            GateRelayTileConfig("2145550100", "West Gate", 7, "Aux 7", systemFamily = GateSystemFamilies.SERIES1812)
        )
        val plan = checkNotNull(GateRelayTileManager.computeSyncPlan(configs)) { "Expected sync plan" }
        assertEquals(listOf(0, 7), plan.nextSlots.map { it.relay })
        assertEquals(listOf(true, true, false, false), plan.enabledBySlot)

        val overflow = (0..GateRelayTileManager.MAX_SLOTS).map { relay ->
            GateRelayTileConfig(
                "2145550100",
                "West Gate",
                relay,
                "Relay $relay",
                systemFamily = GateSystemFamilies.SERIES1812
            )
        }
        val clamped = checkNotNull(GateRelayTileManager.computeSyncPlan(overflow)) { "Expected clamped sync plan" }
        assertEquals((0 until GateRelayTileManager.MAX_SLOTS).toList(), clamped.nextSlots.map { it.relay })
        assertEquals(List(GateRelayTileManager.MAX_SLOTS) { true }, clamped.enabledBySlot)
    }

    @Test
    fun relayCodeTwoIsRecognizedAsUnknownCommError() {
        assertTrue(isUnknownRelay(RelayStateCodes.UNKNOWN))
        assertTrue(isUnknownRelay("2"))
        assertFalse(isUnknownRelay("0"))
        assertFalse(isUnknownRelay("1"))
        assertEquals("Unknown (comm error)", RelayStateCodes.UNKNOWN_LABEL)
    }

    @Test
    fun appFunctionPropagatesBoardInfo() {
        val tile = CarRelayTile(
            key = "2145550100:2",
            gatePhone = "2145550100",
            gateName = "Oakridge 1812",
            unitCode = "101",
            relay = 2,
            relayName = "Side Gate",
            statusText = "Unknown",
            canBuzz = true,
            requirePasskey = false,
            systemFamily = GateSystemFamilies.SERIES1812,
            connType = GateConnTypes.NETWORK_TCP,
            boardInfo = BoardInfoDto(boardId = 1971, fwRev = 14, compatSuffix = "A"),
            tapToActOnly = true
        )
        val openable = GateAppFunctionLogic.toOpenableRelays(listOf(tile)).single()
        assertEquals(GateSystemFamilies.SERIES1812, openable.systemFamily)
        assertEquals(1971, openable.boardId)
        assertEquals(14, openable.boardFwRev)

        val status = GateAppFunctionLogic.resolveGateStatus(listOf(tile), "Oakridge")
        assertEquals(GateSystemFamilies.SERIES1812, status.systemFamily)
        assertEquals(1971, status.boardId)
        assertEquals(14, status.boardFwRev)
    }

    @Test
    fun widgetAndCarSkipStatusFetchFor1812NetworkTcpAndFilterRelays() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge 1812","role":"resident","connType":"network_tcp","systemFamily":"series1812","openableRelays":[0,1,2,3,4,5,6,7],"capabilities":$series1812CapsJson}}"""
                )

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Oakridge 1812",
                        "connType": "network_tcp",
                        "systemFamily": "series1812",
                        "openableRelays": [0, 1, 2, 3, 4, 5, 6, 7],
                        "capabilities": $series1812CapsJson,
                        "boardInfo": { "boardId": 1971, "fwRev": 15 }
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

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"1".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val widgetSnap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertTrue(widgetSnap.tapToActOnly)
        assertEquals("Unknown", widgetSnap.statusText)
        assertEquals(GateSystemFamilies.SERIES1812, widgetSnap.systemFamily)
        assertEquals(GateConnTypes.NETWORK_TCP, widgetSnap.connType)
        assertEquals(listOf(0, 7), widgetSnap.relays.map { it.relay })
        assertEquals(0, statusCalls.get())

        val carState = CarGateRepository.fetchState(storage, api) as CarGateUiState.Ready
        assertEquals(listOf(0, 7), carState.relays.map { it.relay })
        assertTrue(carState.relays.all { it.tapToActOnly && it.statusText == "Unknown" })
        assertEquals(1971, carState.relays.first().boardInfo?.boardId)

        assertEquals(0, statusCalls.get())

        val refreshed = CarGateRepository.refreshStatusesOnly(api, carState)
        assertEquals(carState, refreshed)
        assertEquals(0, statusCalls.get())
    }

    @Test
    fun cachedSeries30WidgetForOtherPhoneDoesNotPrefetchStatusFor1812NetworkTcp() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge 1812","role":"resident","connType":"network_tcp","systemFamily":"series1812","openableRelays":[0],"capabilities":$series1812CapsJson}}"""
                )

                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Oakridge 1812",
                        "connType": "network_tcp",
                        "systemFamily": "series1812",
                        "openableRelays": [0],
                        "capabilities": $series1812CapsJson
                      },
                      "unit": { "directoryCode": "24", "name": "Jordan" },
                      "portal": {
                        "enabled": true,
                        "buzzEnabled": true,
                        "buzzRelays": [0],
                        "buzzRelayLabels": [{ "relay": 0, "name": "Main" }]
                      },
                      "reroll": { "remainingToday": 1 }
                    }
                    """.trimIndent()
                )

                "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                }

                else -> json("""{"error":"not found"}""", 404)
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(
            sessionStorage = storage,
            api = api,
            knownGatePhone = "2145559999",
            knownTapToActOnly = false
        )
        assertTrue(snap.tapToActOnly)
        assertEquals(0, statusCalls.get())
    }
}
