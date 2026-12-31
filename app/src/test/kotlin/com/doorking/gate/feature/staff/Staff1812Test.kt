package com.doorking.gate.feature.staff

import androidx.lifecycle.viewModelScope
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.GateTrackerDto
import com.doorking.gate.core.network.RelayStateCodes
import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.fakes.runOnMain
import java.util.Collections
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Staff1812Test {

    private lateinit var server: MockWebServer
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val activeViewModels = mutableListOf<StaffGateViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainThread)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runBlocking {
            activeViewModels.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        }
        activeViewModels.clear()
        com.doorking.gate.feature.admin.GateResourcesRegistry.resetAll()
        server.shutdown()
        Dispatchers.resetMain()
        mainThread.close()
    }

    private fun json(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    private fun caps1812(writesEnabled: Boolean = true) = GateCapabilities.EMPTY_RESTRICTED.copy(
        systemFamily = GateSystemFamilies.SERIES1812,
        maxRelays = 8,
        builtInRelays = 2,
        maxDirectorySlots = 100,
        imageSizeBytes = 6144,
        writesEnabled = writesEnabled,
        supportsDeviceTypes = true,
        supportsResidentTimeZones = true,
        entryCodeDigits = 5,
        allowedConnTypes = listOf(
            GateConnTypes.DKS_CELLULAR,
            GateConnTypes.IM_SERVER_MODEM,
            GateConnTypes.NETWORK_TCP,
            GateConnTypes.RS232,
            GateConnTypes.LOCAL_SERIAL
        )
    )

    private fun createVm(gatePhone: String = "5550101812"): StaffGateViewModel {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        return StaffGateViewModel(gatePhone, api, storage, pollIntervalMs = 20L).also {
            activeViewModels += it
        }
    }

    @Test
    fun rename1812RelayUsesPutSettingsWith15CharCapClearsToEmptyAndSkipsUnchanged() = runOnMain(mainThread) {
        val settingsBodies = Collections.synchronizedList(mutableListOf<String>())
        val prefsUpdates = Collections.synchronizedList(mutableListOf<String>())
        var prefsGetCount = 0

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/5550101812/residents" -> json(
                    200,
                    """{"rows":[],"systemFamily":"series1812","cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/5550101812/data") == true -> json(
                    200,
                    """{"transactions":{"updated":"2026-12-19T00:00:00Z","rows":[],"next":null}}"""
                )

                request.path == "/api/gates/5550101812/prefs" && request.method == "GET" -> {
                    prefsGetCount += 1
                    val label = if (prefsGetCount == 1) "Main Gate" else "North Entry Gat"
                    json(200, """{"relayLabels":{"0":"$label","1":"Service"}}""")
                }

                request.path == "/api/gates/5550101812/prefs" && request.method == "PUT" -> {
                    prefsUpdates += request.body.readUtf8()
                    json(200, """{"relayLabels":{}}""")
                }

                request.path == "/api/gates/5550101812/settings" && request.method == "GET" -> json(
                    200,
                    """{"revision":"set-r1","fields":[{"key":"relay0Name","group":"Relays","name":"Relay 0 Name","offset":0,"size":15,"value":"Main Gate","gate":"Main Gate","editable":true},{"key":"relay1Name","group":"Relays","name":"Relay 1 Name","offset":15,"size":15,"value":"Service","gate":"Service","editable":true}]}"""
                )

                request.path == "/api/gates/5550101812/settings" && request.method == "PUT" -> {
                    settingsBodies += request.body.readUtf8()
                    json(200, """{"changedBlocks":[1],"revision":"set-r2"}""")
                }

                request.path == "/api/gates/5550101812/cameras" -> json(200, """{}""")

                request.path == "/api/gates/5550101812/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/5550101812/job" -> json(200, """{"state":"idle","log":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val vm = createVm()
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setGateCapabilities(GateConnTypes.NETWORK_TCP, caps1812(writesEnabled = true))

        // Unchanged name must not hit the server.
        vm.updateRelayLabel(0, "  Main Gate  ")
        delay(80)
        assertTrue(settingsBodies.isEmpty())
        assertTrue(prefsUpdates.isEmpty())

        // Long name is clamped to 15 chars and sent via PUT /settings with expectedRevision from GET /settings.
        vm.updateRelayLabel(0, "North Entry Gate Extra")
        withTimeout(5_000) {
            while (settingsBodies.size < 1 || vm.uiState.value.bannerMessage == null) delay(15)
        }
        assertEquals("""{"relay0Name":"North Entry Gat","expectedRevision":"set-r1"}""", settingsBodies[0])
        assertEquals("North Entry Gat", vm.uiState.value.prefs.relayLabels["0"])
        assertTrue(prefsUpdates.isEmpty())

        // Clearing sends "" (never literal "Relay 1") with expectedRevision.
        vm.clearBanner()
        vm.updateRelayLabel(1, "   ")
        withTimeout(5_000) {
            while (settingsBodies.size < 2 || vm.uiState.value.bannerMessage == null) delay(15)
        }
        assertEquals("""{"relay1Name":"","expectedRevision":"set-r1"}""", settingsBodies[1])
        assertTrue(prefsUpdates.isEmpty())
    }

    @Test
    fun rename1812RelaySucceedsWhenWritesDisabled() = runOnMain(mainThread) {
        val settingsBodies = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/5550101812/residents" -> json(200, """{"rows":[]}""")

                request.path?.startsWith(
                    "/api/gates/5550101812/data"
                ) == true -> json(200, """{"transactions":{"rows":[]}}""")

                request.path == "/api/gates/5550101812/prefs" -> json(200, """{"relayLabels":{"0":"Main"}}""")

                request.path == "/api/gates/5550101812/settings" && request.method == "GET" -> json(
                    200,
                    """{"revision":"set-r1","fields":[{"key":"relay0Name","group":"Relays","name":"Relay 0 Name","offset":0,"size":15,"value":"Main","gate":"Main","editable":true}]}"""
                )

                request.path == "/api/gates/5550101812/settings" && request.method == "PUT" -> {
                    settingsBodies += request.body.readUtf8()
                    json(200, """{"changedBlocks":[1],"revision":"set-r2"}""")
                }

                request.path == "/api/gates/5550101812/cameras" -> json(200, """{}""")

                request.path == "/api/gates/5550101812/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/5550101812/job" -> json(200, """{"state":"idle","log":[]}""")

                else -> json(404, """{}""")
            }
        }

        val vm = createVm()
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setGateCapabilities(GateConnTypes.NETWORK_TCP, caps1812(writesEnabled = false))

        vm.updateRelayLabel(0, "New Name")
        withTimeout(5_000) {
            while (settingsBodies.isEmpty() || vm.uiState.value.bannerMessage == null) delay(15)
        }
        assertEquals("""{"relay0Name":"New Name","expectedRevision":"set-r1"}""", settingsBodies[0])
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun openableRelaysAndUnknownMappingFor1812() {
        val caps = caps1812().copy(supportsRelay0 = true)
        assertEquals((0..7).toList(), GateRelayFilter.filter(caps, (0..7).toList()))
        assertEquals("Held Open", relayStateLabel(RelayStateCodes.HELD_OPEN))
        assertEquals("Closed", relayStateLabel(RelayStateCodes.RELEASED))
        assertEquals(RelayStateCodes.UNKNOWN_LABEL, relayStateLabel(RelayStateCodes.UNKNOWN))
        assertEquals("Unknown", relayStateLabel(null))
    }

    @Test
    fun manualRelayRefreshOnlyReadsServerCapabilityFlag() {
        val defaultCaps = GateCapabilities.EMPTY_RESTRICTED
        assertFalse(defaultCaps.manualRelayRefreshOnly)
        assertTrue(defaultCaps.copy(manualRelayRefreshOnly = true).manualRelayRefreshOnly)
    }

    @Test
    fun directory1812SlotPhoneAndDeviceValidation() {
        assertEquals("01", slotKey1812(0))
        assertEquals("50", slotKey1812(49))
        assertEquals("dev-51", slotKey1812(50))
        assertEquals("dev-100", slotKey1812(99))

        assertEquals(0, parseSlotKey1812("01"))
        assertEquals(23, parseSlotKey1812("24"))
        assertEquals(50, parseSlotKey1812("dev-51"))
        assertEquals(99, parseSlotKey1812("DEV-100"))
        assertNull(parseSlotKey1812("51"))
        assertNull(parseSlotKey1812("dev-50"))
        assertNull(parseSlotKey1812("dev-101"))

        assertFalse(isDeviceOnlySlot1812("50"))
        assertTrue(isDeviceOnlySlot1812("dev-51"))

        // Phone allowed only on DirCode 24..50.
        assertFalse(phoneAllowedForSlot1812("01"))
        assertFalse(phoneAllowedForSlot1812("23"))
        assertTrue(phoneAllowedForSlot1812("24"))
        assertTrue(phoneAllowedForSlot1812("50"))
        assertFalse(phoneAllowedForSlot1812("dev-51"))
        assertNotNull(validatePhone1812("555-0100", "23"))
        assertNull(validatePhone1812("555-0100", "24"))
        assertNull(validatePhone1812("555-0100", "50"))
        assertNotNull(validatePhone1812("555-0100", "dev-51"))
        assertNotNull(validatePhone1812("555-ABCD", "25"))
        assertNotNull(validatePhone1812("1".repeat(21), "25"))

        // Device number ranges and padding.
        assertNull(validateDeviceNumber1812("card", "65535"))
        assertNotNull(validateDeviceNumber1812("card", "65536"))
        assertNull(validateDeviceNumber1812("transmitter", "0"))
        assertNotNull(validateDeviceNumber1812("transmitter", "65536"))
        assertNull(validateDeviceNumber1812("access_code", "16777214"))
        assertNotNull(validateDeviceNumber1812("access_code", "16777215"))
        assertNotNull(validateDeviceNumber1812("other", "12a"))
        assertEquals("00427", formatDeviceNumber1812("access_code", "427", 5))
        assertEquals("00427", formatDeviceNumber1812("other", "427", 5))
        assertEquals("427", formatDeviceNumber1812("card", "427", 5))

        // Time zone mutual exclusion.
        assertEquals(listOf(0), toggleTimeZone1812(listOf(1, 2), 0))
        assertEquals(listOf(1, 2), toggleTimeZone1812(listOf(0), 1).let { toggleTimeZone1812(it, 2) })
        assertEquals(listOf(3), toggleTimeZone1812(listOf(1, 2), 3))
        assertNotNull(validateTimeZones1812(listOf(0, 1)))
        assertNotNull(validateTimeZones1812(listOf(2, 3)))
        assertNull(validateTimeZones1812(listOf(3, 6)))

        // DirCode anomaly and empty slot detection.
        assertTrue(hasDirCodeAnomaly1812(ResidentRowDto(directoryCode = "02", slotIndex = 1, dirCodeByte = 3)))
        assertFalse(hasDirCodeAnomaly1812(ResidentRowDto(directoryCode = "02", slotIndex = 1, dirCodeByte = 2)))
        assertFalse(
            hasDirCodeAnomaly1812(
                ResidentRowDto(directoryCode = "dev-51", slotIndex = 50, dirCodeByte = 1, deviceOnly = true)
            )
        )
        assertFalse(
            isEmptySlot1812Row(ResidentRowDto(directoryCode = "dev-51", devType = "transmitter", deviceNumber = "12"))
        )
        assertTrue(isEmptySlot1812Row(ResidentRowDto(directoryCode = "dev-52")))
    }
}
