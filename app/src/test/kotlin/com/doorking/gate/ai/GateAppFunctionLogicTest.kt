package com.doorking.gate.ai

import com.doorking.gate.car.CarRelayTile
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.fakes.FakeSessionStorage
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

class GateAppFunctionLogicTest {

    private lateinit var server: MockWebServer

    private fun capsJson(
        family: String = "series30",
        liveRelays: Boolean = true,
        liveRelaysReason: String? = null,
        maxRelays: Int = 19,
        supportsRelay0: Boolean = true
    ): String = ApiClientFactory.json.encodeToString(
        GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = family,
            liveRelays = liveRelays,
            liveRelaysReason = liveRelaysReason,
            maxRelays = maxRelays,
            supportsRelay0 = supportsRelay0
        )
    )

    private fun gateWire(
        family: String = "series30",
        connType: String = "dks_cellular",
        liveRelays: Boolean = true,
        liveRelaysReason: String? = null,
        openableRelays: String? = "[0,1]"
    ): String {
        val openablePart = if (openableRelays != null) """"openableRelays":$openableRelays,""" else ""
        return """"connType":"$connType","systemFamily":"$family",$openablePart"capabilities":${capsJson(
            family,
            liveRelays,
            liveRelaysReason
        )}"""
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun tile(
        phone: String,
        gateName: String,
        relay: Int,
        relayName: String,
        canBuzz: Boolean = true,
        requirePasskey: Boolean = false,
        statusText: String = "Tap to open",
        cooldownSeconds: Int = 0
    ) = CarRelayTile(
        key = "$phone:$relay",
        gatePhone = phone,
        gateName = gateName,
        unitCode = "101",
        relay = relay,
        relayName = relayName,
        statusText = statusText,
        canBuzz = canBuzz,
        requirePasskey = requirePasskey,
        cooldownSeconds = cooldownSeconds
    )

    @Test
    fun matchesRelayByExactAndPartialGateAndRelayNames() {
        val tiles = listOf(
            tile("2145550100", "Oakridge Condos", 0, "Entry"),
            tile("2145550100", "Oakridge Condos", 1, "Exit"),
            tile("2145550200", "Cedar Creek", 0, "Entry")
        )
        assertEquals("2145550100:0", GateAppFunctionLogic.matchRelayTile(tiles, "entry", "oakridge").key)
        assertEquals("2145550200:0", GateAppFunctionLogic.matchRelayTile(tiles, "Entry", "Cedar Creek").key)
        assertEquals("2145550100:1", GateAppFunctionLogic.matchRelayTile(tiles, "exit", null).key)
    }

    @Test(expected = GateAppFunctionException.InvalidArgument::class)
    fun throwsAmbiguousErrorWhenMultipleGatesShareRelayName() {
        val tiles = listOf(
            tile("2145550100", "Oakridge Condos", 0, "Entry"),
            tile("2145550200", "Cedar Creek", 0, "Entry")
        )
        GateAppFunctionLogic.matchRelayTile(tiles, "Entry", null)
    }

    @Test(expected = GateAppFunctionException.ElementNotFound::class)
    fun throwsNotFoundForUnknownRelay() {
        val tiles = listOf(tile("2145550100", "Oakridge Condos", 0, "Entry"))
        GateAppFunctionLogic.matchRelayTile(tiles, "Pool Gate", null)
    }

    @Test
    fun openRelayBuzzesMatchedEntranceAndReturnsConfirmation() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"alice","gate":{"phoneNumber":"2145550100","siteName":"Oakridge Condos","role":"resident",${gateWire()}}}"""
                    )

                "/api/gates" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge Condos","role":"resident",${gateWire()}}]}"""
                    )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge Condos",${gateWire(
                            openableRelays = null
                        )}},"unit":{"directoryCode":"101","name":"Alice"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelayLabels":[{"relay":0,"name":"Entry"},{"relay":1,"name":"Exit"}]},"reroll":{"remainingToday":1}}"""
                    )

                "/api/portal/gates/2145550100/status" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")

                "/api/portal/gates/2145550100/buzz" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true,"alreadyOpen":false,"cooldownSeconds":0}""")

                else -> MockResponse().setResponseCode(404)
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val result = GateAppFunctionLogic.openRelay(
            sessionStorage = storage,
            api = api,
            relayName = "Entry",
            gateName = "Oakridge",
            openAppIntentProvider = { null }
        )
        assertTrue(result.opened)
        assertFalse(result.alreadyOpen)
        assertEquals("Entry", result.relayName)
        assertEquals("Oakridge Condos", result.gateName)
    }

    @Test(expected = GateAppFunctionException.PermissionRequired::class)
    fun signedOutUserReceivesPermissionDeniedException() {
        runBlocking {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = null)
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
            GateAppFunctionLogic.loadReadyTiles(storage, api)
        }
    }

    @Test(expected = GateAppFunctionException.PermissionRequired::class)
    fun loadReadyTilesRejectsBiometricLockedAppWithoutNetworkCalls() {
        runBlocking {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(
                initialServerUrl = baseUrl,
                initialToken = "dks_${"9".repeat(64)}",
                initialBiometricLockEnabled = true
            )
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
            try {
                GateAppFunctionLogic.loadReadyTiles(storage, api)
            } finally {
                assertEquals(0, server.requestCount)
            }
        }
    }

    @Test
    fun openRelayRespectsBiometricAppLockWithoutBuzzingOrLeakingNames() = runBlocking {
        var buzzCalled = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/portal/gates/2145550100/buzz" -> {
                    buzzCalled = true
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ok":true,"alreadyOpen":false}""")
                }

                else -> MockResponse().setResponseCode(500)
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(
            initialServerUrl = baseUrl,
            initialToken = "dks_${"9".repeat(64)}",
            initialBiometricLockEnabled = true
        )
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        var intentRequested = false
        val result = GateAppFunctionLogic.openRelay(
            sessionStorage = storage,
            api = api,
            relayName = "Entry",
            gateName = "Oakridge",
            openAppIntentProvider = {
                intentRequested = true
                null
            }
        )
        assertFalse(result.opened)
        assertFalse(buzzCalled)
        assertEquals(0, server.requestCount)
        assertTrue(intentRequested)
        assertEquals("", result.gateName)
        assertEquals("", result.relayName)
    }

    @Test
    fun series4eGateThrowsResidentFamilyReasonWithoutBuzzing() = runBlocking {
        var buzzCalled = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"alice","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Cedar Entry","role":"resident",${gateWire(
                            "series4e",
                            liveRelays = false,
                            liveRelaysReason = "family"
                        )}}}"""
                    )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"gate":{"phoneNumber":"2145550100","siteName":"Cedar Entry",${gateWire(
                            "series4e",
                            liveRelays = false,
                            liveRelaysReason = "family",
                            openableRelays = null
                        )}},"unit":{"directoryCode":"101","name":"Alice"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelayLabels":[{"relay":0,"name":"Entry"}]},"reroll":{"remainingToday":1}}"""
                    )

                "/api/portal/gates/2145550100/status" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}""")

                "/api/portal/gates/2145550100/buzz" -> {
                    buzzCalled = true
                    MockResponse().setResponseCode(409)
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val err = try {
            GateAppFunctionLogic.loadReadyTiles(storage, api)
            throw AssertionError("Expected ElementNotFound for series4e gate")
        } catch (ex: GateAppFunctionException.ElementNotFound) {
            ex
        }
        val msg = checkNotNull(err.message) { "Expected error message" }
        assertEquals("Live relay control is not supported on Series 4E gates.", msg)
        assertFalse(msg.contains("System Settings", ignoreCase = true))
        assertFalse(msg.contains("revision", ignoreCase = true))
        assertFalse(buzzCalled)
    }

    @Test
    fun boardRevisionBlockedGateThrowsGenericResidentReasonWithoutLeakingRevision() = runBlocking {
        var buzzCalled = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"alice","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge Condos","role":"resident","boardRevision":"C",${gateWire(
                            "series30",
                            liveRelays = false,
                            liveRelaysReason = "boardRevision"
                        )}}}"""
                    )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge Condos",${gateWire(
                            "series30",
                            liveRelays = false,
                            liveRelaysReason = "boardRevision",
                            openableRelays = null
                        )}},"unit":{"directoryCode":"101","name":"Alice"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelayLabels":[{"relay":0,"name":"Entry"}]},"reroll":{"remainingToday":1}}"""
                    )

                "/api/portal/gates/2145550100/status" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}""")

                "/api/portal/gates/2145550100/buzz" -> {
                    buzzCalled = true
                    MockResponse().setResponseCode(409)
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val err = try {
            GateAppFunctionLogic.loadReadyTiles(storage, api)
            throw AssertionError("Expected ElementNotFound for boardRevision-blocked gate")
        } catch (ex: GateAppFunctionException.ElementNotFound) {
            ex
        }
        val msg = checkNotNull(err.message) { "Expected error message" }
        assertEquals("Live relay control is not available on this gate.", msg)
        assertFalse(msg.contains("System Settings", ignoreCase = true))
        assertFalse(msg.contains("revision", ignoreCase = true))
        assertFalse(msg.contains(" C"))
        assertFalse(buzzCalled)
    }

    @Test
    fun refusesVoiceCommandsWhenDeviceIsLocked() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val err = try {
            GateAppFunctionLogic.loadReadyTiles(storage, api, isDeviceLocked = { true })
            throw AssertionError("Expected PermissionRequired while device is locked")
        } catch (ex: GateAppFunctionException.PermissionRequired) {
            ex
        }
        assertTrue(err.message.orEmpty().contains("Unlock your device", ignoreCase = true))

        val openRes = GateAppFunctionLogic.openRelay(
            sessionStorage = storage,
            api = api,
            relayName = "Entry",
            gateName = null,
            openAppIntentProvider = { null },
            isDeviceLocked = { true }
        )
        assertFalse(openRes.opened)
        assertTrue(openRes.message.contains("Unlock your device", ignoreCase = true))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun openRelayBlocksBuzzWhenAppLockOrDeviceLockTurnsOnDuringTileLoad() = runBlocking {
        var buzzCalled = false
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        var deviceLocked = false
        var lockAppOnStatus = false
        var lockDeviceOnStatus = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"alice","gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                    )

                "/api/gates" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}]}"""
                    )

                "/api/portal/gates/2145550100/me" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                            openableRelays = null
                        )}},"unit":{"directoryCode":"101","name":"Alice"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelayLabels":[{"relay":0,"name":"Entry"}]},"reroll":{"remainingToday":1}}"""
                    )

                "/api/portal/gates/2145550100/status" -> {
                    if (lockAppOnStatus) runBlocking { storage.setBiometricLockEnabled(true) }
                    if (lockDeviceOnStatus) deviceLocked = true
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                }

                "/api/portal/gates/2145550100/buzz" -> {
                    buzzCalled = true
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ok":true,"alreadyOpen":false}""")
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        lockAppOnStatus = true
        val appLockResult = GateAppFunctionLogic.openRelay(
            sessionStorage = storage,
            api = api,
            relayName = "Entry",
            gateName = "Oakridge",
            openAppIntentProvider = { null },
            isDeviceLocked = { deviceLocked }
        )
        assertFalse(appLockResult.opened)
        assertEquals("", appLockResult.gateName)
        assertFalse(buzzCalled)

        storage.setBiometricLockEnabled(false)
        lockAppOnStatus = false
        lockDeviceOnStatus = true
        val deviceLockResult = GateAppFunctionLogic.openRelay(
            sessionStorage = storage,
            api = api,
            relayName = "Entry",
            gateName = "Oakridge",
            openAppIntentProvider = { null },
            isDeviceLocked = { deviceLocked }
        )
        assertFalse(deviceLockResult.opened)
        assertEquals("", deviceLockResult.gateName)
        assertFalse(buzzCalled)
    }
}
