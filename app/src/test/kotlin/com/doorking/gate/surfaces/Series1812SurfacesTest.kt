package com.doorking.gate.surfaces

import com.doorking.gate.ai.GateAppFunctionException
import com.doorking.gate.ai.GateAppFunctionLogic
import com.doorking.gate.car.CarGateRepository
import com.doorking.gate.car.CarGateUiState
import com.doorking.gate.car.CarRelayTile
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.RelayStateCodes
import com.doorking.gate.core.network.isUnknownRelay
import com.doorking.gate.core.network.isManualRelayRefreshOnly
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.tile.GateRelayTileConfig
import com.doorking.gate.tile.GateRelayTileManager
import com.doorking.gate.widget.GateWidgetRepository
import com.doorking.gate.widget.WidgetRelayEntry
import com.doorking.gate.widget.filterWidgetRelaysForFamily
import com.doorking.gate.widget.isValidRelayForFamily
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

    @Test
    fun isManualRelayRefreshOnlyFor1812NetworkTcp() {
        assertTrue(isManualRelayRefreshOnly(GateSystemFamilies.SERIES1812, GateConnTypes.NETWORK_TCP))
        assertFalse(isManualRelayRefreshOnly(GateSystemFamilies.SERIES1812, GateConnTypes.DKS_CELLULAR))
        assertFalse(isManualRelayRefreshOnly(GateSystemFamilies.SERIES1812, GateConnTypes.IM_SERVER_MODEM))
        assertFalse(isManualRelayRefreshOnly(GateSystemFamilies.SERIES1812, GateConnTypes.RS232))
        assertFalse(isManualRelayRefreshOnly(GateSystemFamilies.SERIES1812, null))
        assertFalse(isManualRelayRefreshOnly(GateSystemFamilies.SERIES30, GateConnTypes.NETWORK_TCP))
        assertFalse(isManualRelayRefreshOnly(null, GateConnTypes.NETWORK_TCP))
    }

    @Test
    fun widgetRelayMappingEnforcesFamilyBounds() {
        assertTrue(isValidRelayForFamily(0, GateSystemFamilies.SERIES1812))
        assertTrue(isValidRelayForFamily(7, GateSystemFamilies.SERIES1812))
        assertFalse(isValidRelayForFamily(8, GateSystemFamilies.SERIES1812))
        assertFalse(isValidRelayForFamily(-1, GateSystemFamilies.SERIES1812))
        assertTrue(isValidRelayForFamily(18, GateSystemFamilies.SERIES30))
        assertFalse(isValidRelayForFamily(19, GateSystemFamilies.SERIES30))

        val entries = (0..10).map { WidgetRelayEntry(relay = it, name = "Relay $it") }
        val filtered1812 = filterWidgetRelaysForFamily(entries, GateSystemFamilies.SERIES1812)
        assertEquals((0..7).toList(), filtered1812.map { it.relay })

        val filtered30 = filterWidgetRelaysForFamily(entries, GateSystemFamilies.SERIES30)
        assertEquals((0..10).toList(), filtered30.map { it.relay })
    }

    @Test
    fun tileSyncPlanFiltersInvalid1812Relays() {
        val configs = listOf(
            GateRelayTileConfig("2145550100", "West Gate", 8, "Invalid", systemFamily = GateSystemFamilies.SERIES1812),
            GateRelayTileConfig("2145550100", "West Gate", 0, "Main", systemFamily = GateSystemFamilies.SERIES1812),
            GateRelayTileConfig("2145550100", "West Gate", 7, "Aux 7", systemFamily = GateSystemFamilies.SERIES1812),
        )
        val plan = GateRelayTileManager.computeSyncPlan(configs)!!
        assertEquals(listOf(0, 7), plan.nextSlots.map { it.relay })
        assertEquals(listOf(true, true, false, false), plan.enabledBySlot)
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
    fun appFunctionValidationEnforcesFamilyRelayBoundsAndPropagatesBoardInfo() {
        GateAppFunctionLogic.validateRelayIndexForFamily(0, GateSystemFamilies.SERIES1812)
        GateAppFunctionLogic.validateRelayIndexForFamily(7, GateSystemFamilies.SERIES1812)
        GateAppFunctionLogic.validateRelayIndexForFamily(18, GateSystemFamilies.SERIES30)

        var threw1812 = false
        try {
            GateAppFunctionLogic.validateRelayIndexForFamily(8, GateSystemFamilies.SERIES1812)
        } catch (_: GateAppFunctionException.InvalidArgument) {
            threw1812 = true
        }
        assertTrue(threw1812)

        var threwSeries30 = false
        try {
            GateAppFunctionLogic.validateRelayIndexForFamily(19, GateSystemFamilies.SERIES30)
        } catch (_: GateAppFunctionException.InvalidArgument) {
            threwSeries30 = true
        }
        assertTrue(threwSeries30)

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
            tapToActOnly = true,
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
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge 1812","role":"resident"}}""",
                )
                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Oakridge 1812",
                        "connType": "network_tcp",
                        "systemFamily": "series1812",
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
                    """.trimIndent(),
                )
                "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json("""{"available":true,"cooldownSeconds":0}""")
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
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge 1812","role":"resident"}}""",
                )
                "/api/portal/gates/2145550100/me" -> json(
                    """
                    {
                      "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Oakridge 1812",
                        "connType": "network_tcp",
                        "systemFamily": "series1812"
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
                    """.trimIndent(),
                )
                "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json("""{"available":true,"cooldownSeconds":0}""")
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
            knownSystemFamily = GateSystemFamilies.SERIES30,
            knownConnType = GateConnTypes.DKS_CELLULAR,
        )
        assertTrue(snap.tapToActOnly)
        assertEquals(0, statusCalls.get())
    }
}
