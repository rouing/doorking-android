package com.doorking.gate.feature.gates

import androidx.lifecycle.viewModelScope
import com.doorking.gate.core.network.AddGateRequest
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DkCloudDiscoverSystemDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConfigDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.fakes.awaitOnIo
import com.doorking.gate.fakes.runOnMain
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
class GatePickerViewModelTest {

    private lateinit var server: MockWebServer
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val createdViewModels = mutableListOf<GatePickerViewModel>()

    // Every view model polls on Dispatchers.Main; tearDown cancels them so no loop outlives its test.
    private fun newViewModel(api: DoorkingApi, storage: FakeSessionStorage, pollIntervalMs: Long) =
        GatePickerViewModel(api, storage, pollIntervalMs = pollIntervalMs).also { createdViewModels += it }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainThread)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runBlocking { createdViewModels.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
        createdViewModels.clear()
        com.doorking.gate.feature.admin.GateResourcesRegistry.resetAll()
        server.shutdown()
        Dispatchers.resetMain()
        mainThread.close()
    }

    private fun capsJson(
        systemFamily: String = GateSystemFamilies.SERIES30,
        allowedConnTypes: List<String> = emptyList(),
        liveRelays: Boolean = false,
        fullImageSync: Boolean = false,
        incrementalTransactions: Boolean = false,
        supportsApb: Boolean = false,
        supportsMemPlus: Boolean = false,
        supportsRelay0: Boolean = false,
        serialBauds: List<Int> = emptyList()
    ): String = ApiClientFactory.json.encodeToString(
        GateCapabilities.serializer(),
        GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = systemFamily,
            allowedConnTypes = allowedConnTypes,
            liveRelays = liveRelays,
            fullImageSync = fullImageSync,
            incrementalTransactions = incrementalTransactions,
            supportsApb = supportsApb,
            supportsMemPlus = supportsMemPlus,
            supportsRelay0 = supportsRelay0,
            serialBauds = serialBauds
        )
    )

    private fun gateWireFields(
        connType: String = GateConnTypes.DKS_CELLULAR,
        systemFamily: String = GateSystemFamilies.SERIES30,
        liveRelays: Boolean = false,
        fullImageSync: Boolean = false,
        incrementalTransactions: Boolean = false
    ): String = """"connType":"$connType","systemFamily":"$systemFamily","openableRelays":[0,1,2],"capabilities":${
        capsJson(
            systemFamily = systemFamily,
            liveRelays = liveRelays,
            fullImageSync = fullImageSync,
            incrementalTransactions = incrementalTransactions
        )
    }"""

    private fun jsonResponse(code: Int, body: String): MockResponse = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    @Test
    fun loadsGatesAndOpensSelectedGate() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    200,
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge Estates","role":"admin",${gateWireFields()}}]}"""
                )

                "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                "/api/session/gate" -> jsonResponse(200, """{"ok":true}""")

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"1".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = newViewModel(api, storage, 20L)
        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }

        assertEquals(1, loaded.gates.size)
        assertEquals("Oakridge Estates", loaded.gates.first().siteName)
        assertNull(loaded.error)

        var opened: GateInfoDto? = null
        vm.openGate(loaded.gates.first()) { opened = it }
        withTimeout(5_000) {
            while (opened == null) delay(10)
        }

        assertEquals("2145550100", opened?.phoneNumber)
        assertEquals("2145550100", storage.state.value.lastGatePhone)
    }

    @Test
    fun addGatePollsUntilDoneAndRefreshesList() = runOnMain(mainThread) {
        val addPolls = AtomicInteger(0)
        val added = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> {
                    val body = if (added.get() > 0) {
                        """{"gates":[{"phoneNumber":"2145550200","siteName":"North Gate","role":"admin",${gateWireFields()}}]}"""
                    } else {
                        """{"gates":[]}"""
                    }
                    jsonResponse(200, body)
                }

                request.path == "/api/gates" && request.method == "POST" -> {
                    jsonResponse(202, """{"ok":true}""")
                }

                request.path == "/api/gate-add" -> {
                    when (addPolls.getAndIncrement()) {
                        0 -> jsonResponse(200, """{"job":null}""")

                        1 -> jsonResponse(
                            200,
                            """{"job":{"state":"running","phoneNumber":"2145550200","log":["Connecting to DKS Cloud…"]}}"""
                        )

                        else -> {
                            added.set(1)
                            jsonResponse(
                                200,
                                """{"job":{"state":"done","phoneNumber":"2145550200","log":["Connecting to DKS Cloud…","Done"]}}"""
                            )
                        }
                    }
                }

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"2".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.startAddGate(
            AddGateForm(
                phoneNumber = "2145550200",
                masterCode = "1234",
                dksUser = "dksuser",
                dksPassword = "dkspass",
                gateConfig = GateConfigDto(siteName = "North Gate")
            )
        )
        val finished = withTimeout(5_000) {
            vm.uiState.first { it.addJob?.state == "done" && it.gates.size == 1 }
        }

        assertEquals("done", finished.addJob?.state)
        assertEquals("North Gate", finished.gates.first().siteName)
    }

    @Test
    fun addGateSendsSelectedConnTypeAndDecodesGateConnType() = runOnMain(mainThread) {
        val postedBody = AtomicReference<String?>(null)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> jsonResponse(
                    200,
                    """{"gates":[{"phoneNumber":"2145550300","siteName":"Modem Gate","role":"admin",${gateWireFields(
                        connType = GateConnTypes.IM_SERVER_MODEM,
                        incrementalTransactions = true
                    )}}]}"""
                )

                request.path == "/api/gates" && request.method == "POST" -> {
                    postedBody.set(request.body.readUtf8())
                    jsonResponse(202, """{"ok":true}""")
                }

                request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"3".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = newViewModel(api, storage, 20L)
        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(GateConnTypes.IM_SERVER_MODEM, loaded.gates.first().connType)
        assertFalse(loaded.gates.first().capabilities.liveRelays)

        var started = false
        vm.startAddGate(
            AddGateForm(
                connType = GateConnTypes.DKS_VOIP,
                phoneNumber = "2145550400",
                masterCode = "1234",
                dksUser = "dksuser",
                dksPassword = "dkspass",
                gateConfig = GateConfigDto(siteName = "VoIP Gate")
            )
        ) { started = true }
        withTimeout(5_000) {
            while (!started) delay(10)
        }

        assertTrue(postedBody.get().orEmpty().contains("\"connType\":\"dks_voip\""))
    }

    @Test
    fun addGatePostsDirectLinkTargetsWithoutDksLoginOrPhone() = runOnMain(mainThread) {
        val postedBodies = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> jsonResponse(
                    200,
                    """{"gates":[{"phoneNumber":"9001234567","siteName":"Lobby","role":"admin",${gateWireFields(
                        connType = GateConnTypes.NETWORK_TCP,
                        liveRelays = true,
                        fullImageSync = true
                    )}}]}"""
                )

                request.path == "/api/gates" && request.method == "POST" -> {
                    postedBodies.add(request.body.readUtf8())
                    jsonResponse(202, """{"ok":true}""")
                }

                request.path?.startsWith("/api/gate-capabilities") == true -> jsonResponse(
                    200,
                    """{"capabilities":${capsJson(
                        allowedConnTypes = listOf(GateConnTypes.RS232),
                        serialBauds = GateConnTypes.SERIAL_BAUDS
                    )}}"""
                )

                request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = newViewModel(api, storage, 20L)
        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(GateConnTypes.NETWORK_TCP, loaded.gates.first().connType)
        assertTrue(loaded.gates.first().capabilities.liveRelays)

        val started = AtomicInteger(0)
        vm.startAddGate(
            AddGateForm(
                connType = GateConnTypes.NETWORK_TCP,
                masterCode = "1234",
                dksUser = "ignored",
                dksPassword = "ignored",
                netHost = " 192.0.2.5 ",
                netPort = "1041"
            )
        ) { started.incrementAndGet() }
        withTimeout(5_000) { while (started.get() < 1) delay(10) }

        vm.fetchCapabilities(GateSystemFamilies.SERIES30, GateConnTypes.RS232)
        withTimeout(5_000) { vm.uiState.first { it.capabilities.serialBauds.isNotEmpty() } }

        vm.startAddGate(
            AddGateForm(
                connType = GateConnTypes.RS232,
                masterCode = "1234",
                serialDevice = "/dev/ttyUSB0"
            )
        ) { started.incrementAndGet() }
        withTimeout(5_000) { while (started.get() < 2) delay(10) }

        val tcp = ApiClientFactory.json.parseToJsonElement(postedBodies[0]).jsonObject
        assertEquals("network_tcp", tcp["connType"]?.jsonPrimitive?.content)
        assertEquals("192.0.2.5", tcp["netHost"]?.jsonPrimitive?.content)
        assertEquals(1041, tcp["netPort"]?.jsonPrimitive?.int)
        assertFalse(tcp.containsKey("phoneNumber"))
        assertFalse(tcp.containsKey("dksUser"))
        assertFalse(tcp.containsKey("dksPassword"))
        assertFalse(tcp.containsKey("serialDevice"))

        val serial = ApiClientFactory.json.parseToJsonElement(postedBodies[1]).jsonObject
        assertEquals("rs232", serial["connType"]?.jsonPrimitive?.content)
        assertEquals("/dev/ttyUSB0", serial["serialDevice"]?.jsonPrimitive?.content)
        assertEquals(19200, serial["serialBaud"]?.jsonPrimitive?.int)
        assertFalse(serial.containsKey("phoneNumber"))
        assertFalse(serial.containsKey("netHost"))
    }

    @Test
    fun addGateRejectsInvalidFormWithoutPosting() = runOnMain(mainThread) {
        val posts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> jsonResponse(200, """{"gates":[]}""")

                request.path == "/api/gates" && request.method == "POST" -> {
                    posts.incrementAndGet()
                    jsonResponse(202, """{"ok":true}""")
                }

                request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.startAddGate(AddGateForm(connType = GateConnTypes.NETWORK_TCP, masterCode = "1234"))
        assertEquals("Enter the gate's network host or IP address.", vm.uiState.value.addError)
        assertFalse(vm.uiState.value.addBusy)
        assertEquals(0, posts.get())
    }

    @Test
    fun addGateFormValidatesPerConnType() {
        val soap = AddGateForm(phoneNumber = "2145550100", masterCode = "1234", dksUser = "op", dksPassword = "pw")
        assertNull(soap.validationError())
        assertTrue(soap.phoneRequired)
        assertEquals("Enter the gate phone number.", soap.copy(phoneNumber = "").validationError())
        assertEquals("Enter the DKS Cloud user and password.", soap.copy(dksPassword = "").validationError())
        assertEquals("Enter the 4-digit master code.", soap.copy(masterCode = "12a4").validationError())

        val dualPanel = soap.copy(phoneNumber = "", dksPhone = " 2145550199 ")
        assertFalse(dualPanel.phoneRequired)
        assertNull(dualPanel.validationError())
        val dualRequest = dualPanel.toRequest()
        assertNull(dualRequest.phoneNumber)
        assertEquals("2145550199", dualRequest.dksPhone)
        assertEquals("op", dualRequest.dksUser)
        assertNull(soap.toRequest().dksPhone)

        val tcp = AddGateForm(connType = GateConnTypes.NETWORK_TCP, masterCode = "1234", netHost = "gate.example.test")
        assertFalse(tcp.phoneRequired)
        assertNull(tcp.validationError())
        assertEquals(GateConnTypes.DEFAULT_NET_PORT, tcp.toRequest().netPort)
        assertEquals("Enter a port from 1 to 65535.", tcp.copy(netPort = "70000").validationError())
        assertEquals("Enter a port from 1 to 65535.", tcp.copy(netPort = "").validationError())
        assertNull(tcp.toRequest().dksUser)
        assertNull(tcp.toRequest().dksPassword)

        val serialCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            allowedConnTypes = listOf(GateConnTypes.RS232),
            serialBauds = GateConnTypes.SERIAL_BAUDS
        )
        val serial = AddGateForm(connType = GateConnTypes.RS232, masterCode = "1234", serialDevice = "COM3")
        assertNull(serial.validationError(serialCaps))
        assertEquals(19200, serial.toRequest(serialCaps).serialBaud)
        assertEquals(9600, serial.copy(serialBaud = 9600).toRequest(serialCaps).serialBaud)
        assertEquals(
            "Choose a baud rate of 9600 or 19200.",
            serial.copy(serialBaud = 4800).validationError(serialCaps)
        )
        assertEquals("No serial baud rate is available for this gate.", serial.validationError())
        assertEquals(
            "RS-232 Direct is not supported for Series 30 gates.",
            serial.validationError(GateCapabilities.EMPTY_RESTRICTED)
        )
        assertNull(serial.copy(memPlus = "Y").toRequest(capabilities = null).memPlus)
        assertEquals("Enter the serial device.", serial.copy(serialDevice = " ").validationError(serialCaps))
    }

    @Test
    fun formatsTenDigitUsPhoneNumbers() {
        assertEquals("(214) 555-0100", formatUsPhone("2145550100"))
        assertEquals("555-0100", formatUsPhone("555-0100"))
    }

    @Test
    fun addGatePollingBacksOffAndStopsAfterRepeatedErrors() = runOnMain(mainThread) {
        val addPolls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> jsonResponse(200, """{"gates":[]}""")

                request.path == "/api/gates" && request.method == "POST" -> jsonResponse(202, """{"ok":true}""")

                request.path == "/api/gate-add" -> {
                    if (addPolls.getAndIncrement() == 0) {
                        jsonResponse(200, """{"job":null}""")
                    } else {
                        jsonResponse(500, """{"error":"temporary outage"}""")
                    }
                }

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = newViewModel(api, storage, 15L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.startAddGate(
            AddGateForm(
                phoneNumber = "2145550200",
                masterCode = "1234",
                dksUser = "dksuser",
                dksPassword = "dkspass",
                gateConfig = GateConfigDto(siteName = "North Gate")
            )
        )
        val errored = withTimeout(5_000) { vm.uiState.first { it.addError != null } }
        assertNotNull(errored.addError)
        val countAtStop = addPolls.get()
        delay(80L)
        assertTrue(addPolls.get() <= countAtStop + 1)
    }

    @Test
    fun addGateFormCarriesSeries4eTopLevelProfileAndHonorsCapabilities() {
        val caps4e = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES4E,
            allowedConnTypes = listOf(GateConnTypes.IM_SERVER_MODEM, GateConnTypes.RS232),
            supportsApb = false,
            supportsMemPlus = true,
            supportsRelay0 = false,
            serialBauds = listOf(9600),
            areaCodeModes = listOf(10)
        )
        val form = AddGateForm(
            systemFamily = GateSystemFamilies.SERIES4E,
            connType = GateConnTypes.RS232,
            masterCode = "1234",
            serialDevice = "/dev/ttyUSB0",
            serialBaud = 9600,
            boardModel = "1803PC",
            boardRevision = "B",
            memPlus = "Y",
            gateConfig = GateConfigDto(siteName = "Synthetic Gate", antiPassBack = "Y")
        )
        assertNull(form.validationError(caps4e))
        val req = form.toRequest(caps4e)
        assertEquals(GateSystemFamilies.SERIES4E, req.systemFamily)
        assertEquals("1803PC", req.boardModel)
        assertEquals("B", req.boardRevision)
        assertEquals("Y", req.memPlus)
        assertEquals("Y", req.gateConfig.antiPassBack)

        val json = ApiClientFactory.json.encodeToString(AddGateRequest.serializer(), req)
        assertTrue(json.contains(""""systemFamily":"series4e""""))
        assertTrue(json.contains(""""boardModel":"1803PC""""))
        assertTrue(json.contains(""""boardRevision":"B""""))
        assertTrue(json.contains(""""memPlus":"Y""""))
        val gateConfigJson = ApiClientFactory.json.parseToJsonElement(json).jsonObject["gateConfig"]?.jsonObject
        val actualGateConfig = checkNotNull(gateConfigJson) { "Expected captured gate config JSON" }
        assertFalse(actualGateConfig.containsKey("boardModel"))
        assertFalse(actualGateConfig.containsKey("boardRevision"))
        assertFalse(actualGateConfig.containsKey("memPlus"))
        assertFalse(gateConfigJson.containsKey("modelNumber"))
        assertFalse(json.contains("\"modelNumber\""))

        // Omitting Not set fields and clearing revision when model is null
        val unset = form.copy(boardModel = null, boardRevision = "B", memPlus = null)
        val unsetReq = unset.toRequest(caps4e)
        assertNull(unsetReq.boardModel)
        assertNull(unsetReq.boardRevision)
        assertNull(unsetReq.memPlus)

        // Baud validation uses capabilities.serialBauds
        assertNotNull(form.copy(serialBaud = 19200).validationError(caps4e))
        assertEquals("Choose a baud rate of 9600.", form.copy(serialBaud = 19200).validationError(caps4e))
        assertNotNull(form.copy(connType = GateConnTypes.DKS_CELLULAR).validationError(caps4e))
    }

    @Test
    fun fetchCapabilitiesForFamilyChangeUsesFallbackConnTypeInOneRequestAndPreservesStep1OnStep2Error() =
        runOnMain(mainThread) {
            val seenQueries = CopyOnWriteArrayList<String>()
            val omitStep1ConnType = AtomicInteger(0)
            val failStep2 = AtomicInteger(0)
            val caps4e = capsJson(
                systemFamily = GateSystemFamilies.SERIES4E,
                allowedConnTypes = listOf(GateConnTypes.IM_SERVER_MODEM, GateConnTypes.RS232),
                supportsMemPlus = true,
                serialBauds = listOf(9600),
                liveRelays = false
            )
            val caps4eRs232 = capsJson(
                systemFamily = GateSystemFamilies.SERIES4E,
                allowedConnTypes = listOf(GateConnTypes.IM_SERVER_MODEM, GateConnTypes.RS232),
                supportsMemPlus = true,
                serialBauds = listOf(9600),
                liveRelays = true
            )
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                    request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                    request.path.orEmpty().startsWith("/api/gate-capabilities") -> {
                        val path = request.path.orEmpty()
                        seenQueries.add(path)
                        when {
                            failStep2.get() == 1 && !path.contains("fallbackConnType=true") &&
                                path.contains("connType=im_server_modem") ->
                                jsonResponse(500, """{"error":"conn lookup failed"}""")

                            omitStep1ConnType.get() == 1 && path.contains("fallbackConnType=true") ->
                                jsonResponse(200, """{"capabilities":$caps4e}""")

                            path.contains("fallbackConnType=true") && path.contains("connType=rs232") ->
                                jsonResponse(200, """{"connType":"rs232","capabilities":$caps4eRs232}""")

                            path.contains("fallbackConnType=true") ->
                                jsonResponse(200, """{"connType":"im_server_modem","capabilities":$caps4e}""")

                            path.contains("connType=rs232") ->
                                jsonResponse(200, """{"capabilities":$caps4eRs232}""")

                            else ->
                                jsonResponse(200, """{"capabilities":$caps4e}""")
                        }
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
            val api = ApiClientFactory.createApi(
                ApiClientFactory.createOkHttp(storage, AuthEventBus()),
                baseUrl = "$baseUrl/"
            )
            val vm = newViewModel(api, storage, 20L)
            withTimeout(5_000) { vm.uiState.first { !it.loading } }

            // Disallowed current connType resolves via 1-RTT fallbackConnType=true.
            val resolvedFirst = AtomicReference<String?>(null)
            vm.fetchCapabilitiesForFamilyChange(
                nextFamily = GateSystemFamilies.SERIES4E,
                currentConnType = GateConnTypes.DKS_CELLULAR,
                transports = null
            ) { resolvedFirst.set(it) }
            withTimeout(5_000) {
                vm.uiState.first { it.capabilities.systemFamily == GateSystemFamilies.SERIES4E && !it.resolvingFamily }
            }
            delay(60L)
            assertEquals(GateConnTypes.IM_SERVER_MODEM, resolvedFirst.get())
            assertEquals(1, seenQueries.size)
            assertTrue(seenQueries[0].contains("connType=dks_cellular"))
            assertTrue(seenQueries[0].contains("fallbackConnType=true"))

            // Keeping an allowed non-first connType (rs232) also resolves in 1 RTT.
            seenQueries.clear()
            val resolvedRs232 = AtomicReference<String?>(null)
            vm.fetchCapabilitiesForFamilyChange(
                nextFamily = GateSystemFamilies.SERIES4E,
                currentConnType = GateConnTypes.RS232,
                transports = null
            ) { resolvedRs232.set(it) }
            withTimeout(5_000) {
                vm.uiState.first { it.capabilities.liveRelays && !it.resolvingFamily }
            }
            delay(60L)
            assertEquals(GateConnTypes.RS232, resolvedRs232.get())
            assertEquals(1, seenQueries.size)
            assertTrue(seenQueries[0].contains("connType=rs232"))
            assertTrue(seenQueries[0].contains("fallbackConnType=true"))

            // If step 1 omits connType and step 2 fails, step-1 family capabilities remain applied
            // and error is surfaced.
            seenQueries.clear()
            omitStep1ConnType.set(1)
            failStep2.set(1)
            vm.fetchCapabilitiesForFamilyChange(
                nextFamily = GateSystemFamilies.SERIES4E,
                currentConnType = GateConnTypes.DKS_CELLULAR,
                transports = null
            ) {}
            val afterFail = withTimeout(5_000) {
                vm.uiState.first { it.capabilitiesError == "conn lookup failed" }
            }
            assertEquals(GateSystemFamilies.SERIES4E, afterFail.capabilities.systemFamily)
            assertFalse(afterFail.capabilities.liveRelays)
            assertEquals(
                listOf(GateConnTypes.IM_SERVER_MODEM, GateConnTypes.RS232),
                afterFail.capabilities.allowedConnTypes
            )
            assertEquals(2, seenQueries.size)
        }

    @Test
    fun resetCapabilitiesClearsStateAndInvalidatesInFlightFetch() = runOnMain(mainThread) {
        val gate = AtomicInteger(0)
        val inFlightStarted = CountDownLatch(1)
        val releaseInFlight = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                request.path.orEmpty().startsWith("/api/gate-capabilities") -> {
                    val attempt = gate.incrementAndGet()
                    if (attempt == 1) {
                        jsonResponse(500, """{"error":"boom"}""")
                    } else {
                        inFlightStarted.countDown()
                        releaseInFlight.await(5, TimeUnit.SECONDS)
                        jsonResponse(
                            200,
                            """{"capabilities":${capsJson(
                                systemFamily = GateSystemFamilies.SERIES4E,
                                allowedConnTypes = listOf(GateConnTypes.IM_SERVER_MODEM),
                                supportsMemPlus = true
                            )}}"""
                        )
                    }
                }

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.fetchCapabilities(GateSystemFamilies.SERIES4E, GateConnTypes.IM_SERVER_MODEM)
        withTimeout(5_000) { vm.uiState.first { it.capabilitiesError == "boom" } }

        vm.resetCapabilities()
        assertEquals(GateCapabilities.EMPTY_RESTRICTED, vm.uiState.value.capabilities)
        assertNull(vm.uiState.value.capabilitiesError)

        // Start a slow fetch, wait until it is in flight, then reset; the stale response must be ignored.
        vm.fetchCapabilities(GateSystemFamilies.SERIES4E, GateConnTypes.IM_SERVER_MODEM)
        assertTrue(awaitOnIo { inFlightStarted.await(5, TimeUnit.SECONDS) })
        vm.resetCapabilities()
        releaseInFlight.countDown()
        delay(100L)
        assertEquals(GateCapabilities.EMPTY_RESTRICTED, vm.uiState.value.capabilities)
        assertNull(vm.uiState.value.capabilitiesError)
    }

    @Test
    fun failedCapabilitiesFetchFailsClosedForConnTypeSelectionAndAllowsSubmit() = runOnMain(mainThread) {
        val addHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "POST" -> {
                    addHits.incrementAndGet()
                    jsonResponse(202, """{"ok":true}""")
                }

                request.path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                request.path.orEmpty().startsWith("/api/gate-capabilities") ->
                    jsonResponse(500, """{"error":"caps unavailable"}""")

                request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.fetchCapabilities(GateSystemFamilies.SERIES30, GateConnTypes.DKS_CELLULAR)
        val afterFail = withTimeout(5_000) { vm.uiState.first { it.capabilitiesError == "caps unavailable" } }
        assertTrue(afterFail.capabilities.allowedConnTypes.isEmpty())

        val selectable = GateConnTypes.selectableOptions(
            transports = TransportsInfo(networkEnabled = true, serialEnabled = true, bridgeEnabled = true),
            current = GateConnTypes.DKS_CELLULAR,
            allowedConnTypes = afterFail.capabilities.allowedConnTypes
        ).map { it.id }
        assertEquals(listOf(GateConnTypes.DKS_CELLULAR), selectable)

        val started = CountDownLatch(1)
        vm.startAddGate(
            AddGateForm(
                systemFamily = GateSystemFamilies.SERIES30,
                connType = GateConnTypes.DKS_DATA_IP,
                phoneNumber = "5550199",
                masterCode = "1234",
                dksUser = "operator",
                dksPassword = "secret"
            )
        ) { started.countDown() }
        assertTrue(awaitOnIo { started.await(5, TimeUnit.SECONDS) })
        assertEquals(1, addHits.get())
        assertNull(vm.uiState.value.addError)
    }

    @Test
    fun loadedEmptyAllowedConnTypesBlocksAddGatePost() = runOnMain(mainThread) {
        val addHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "POST" -> {
                    addHits.incrementAndGet()
                    jsonResponse(202, """{"ok":true}""")
                }

                request.path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                request.path.orEmpty().startsWith("/api/gate-capabilities") ->
                    jsonResponse(200, """{"capabilities":${capsJson(allowedConnTypes = emptyList())}}""")

                request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.fetchCapabilities(GateSystemFamilies.SERIES30, GateConnTypes.DKS_CELLULAR)
        val afterLoad = withTimeout(5_000) { vm.uiState.first { it.capabilitiesLoaded } }
        assertTrue(afterLoad.capabilities.allowedConnTypes.isEmpty())

        vm.startAddGate(
            AddGateForm(
                systemFamily = GateSystemFamilies.SERIES30,
                connType = GateConnTypes.DKS_CELLULAR,
                phoneNumber = "5550199",
                masterCode = "1234",
                dksUser = "operator",
                dksPassword = "secret"
            )
        )
        assertEquals("DKS Cellular is not supported for Series 30 gates.", vm.uiState.value.addError)
        assertEquals(0, addHits.get())
    }

    @Test
    fun familyChangeBlocksStaleConnTypeProfileFetchAndAppliesQueuedProfileWithResolvedTransport() =
        runOnMain(mainThread) {
            val seenQueries = CopyOnWriteArrayList<String>()
            val addPosts = AtomicInteger(0)
            val step1Started = CountDownLatch(1)
            val releaseStep1 = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        request.method == "POST" && path == "/api/gates" -> {
                            addPosts.incrementAndGet()
                            jsonResponse(202, """{"ok":true}""")
                        }

                        path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                        path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                        path.startsWith("/api/gate-capabilities") -> {
                            seenQueries.add(path)
                            when {
                                path.contains("systemFamily=series4e") &&
                                    path.contains("connType=dks_cellular") &&
                                    path.contains("fallbackConnType=true") -> {
                                    step1Started.countDown()
                                    releaseStep1.await(5, TimeUnit.SECONDS)
                                    jsonResponse(
                                        200,
                                        """{"connType":"im_server_modem","capabilities":${capsJson(
                                            systemFamily = GateSystemFamilies.SERIES4E,
                                            allowedConnTypes = listOf(
                                                GateConnTypes.IM_SERVER_MODEM,
                                                GateConnTypes.RS232
                                            ),
                                            supportsMemPlus = true,
                                            supportsRelay0 = true,
                                            liveRelays = false
                                        )}}"""
                                    )
                                }

                                path.contains("systemFamily=series4e") && path.contains("connType=dks_cellular") ->
                                    jsonResponse(400, """{"error":"cellular not supported on 4E"}""")

                                path.contains("systemFamily=series4e") &&
                                    path.contains("connType=im_server_modem") &&
                                    path.contains("boardModel=1803PC") ->
                                    jsonResponse(
                                        200,
                                        """{"capabilities":${capsJson(
                                            systemFamily = GateSystemFamilies.SERIES4E,
                                            allowedConnTypes = listOf(
                                                GateConnTypes.IM_SERVER_MODEM,
                                                GateConnTypes.RS232
                                            ),
                                            supportsMemPlus = true,
                                            supportsRelay0 = false,
                                            liveRelays = true
                                        )}}"""
                                    )

                                else -> jsonResponse(404, """{"error":"unexpected query: $path"}""")
                            }
                        }

                        else -> jsonResponse(404, """{"error":"not found"}""")
                    }
                }
            }
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"6".repeat(64)}")
            val api = ApiClientFactory.createApi(
                ApiClientFactory.createOkHttp(storage, AuthEventBus()),
                baseUrl = "$baseUrl/"
            )
            val vm = newViewModel(api, storage, 20L)
            withTimeout(5_000) { vm.uiState.first { !it.loading } }

            val resolvedConn = AtomicReference<String?>(null)
            vm.fetchCapabilitiesForFamilyChange(
                nextFamily = GateSystemFamilies.SERIES4E,
                currentConnType = GateConnTypes.DKS_CELLULAR,
                transports = null
            ) { resolvedConn.set(it) }
            assertTrue(awaitOnIo { step1Started.await(5, TimeUnit.SECONDS) })
            assertTrue(vm.uiState.value.resolvingFamily)

            // Immediate profile selection carrying the stale cellular connType must not cancel step 1
            // or send 4E+cellular.
            vm.fetchCapabilities(
                systemFamily = GateSystemFamilies.SERIES4E,
                connType = GateConnTypes.DKS_CELLULAR,
                boardModel = "1803PC",
                boardRevision = "B",
                memPlus = "Y"
            )
            // A call targeting the previous family while resolving must be ignored completely.
            vm.fetchCapabilities(
                systemFamily = GateSystemFamilies.SERIES30,
                connType = GateConnTypes.DKS_CELLULAR,
                boardModel = "1835"
            )
            // Submitting while the family transition is unresolved must be rejected.
            vm.startAddGate(
                AddGateForm(
                    systemFamily = GateSystemFamilies.SERIES4E,
                    connType = GateConnTypes.DKS_CELLULAR,
                    phoneNumber = "5550199",
                    masterCode = "1234",
                    dksUser = "operator",
                    dksPassword = "secret"
                )
            )
            assertNotNull(vm.uiState.value.addError)
            assertEquals(0, addPosts.get())

            releaseStep1.countDown()
            val finalState = withTimeout(5_000) {
                vm.uiState.first { !it.resolvingFamily && it.capabilities.liveRelays }
            }

            assertEquals(GateConnTypes.IM_SERVER_MODEM, resolvedConn.get())
            assertEquals(GateSystemFamilies.SERIES4E, finalState.capabilities.systemFamily)
            assertFalse(finalState.capabilities.supportsRelay0)
            assertNull(finalState.capabilitiesError)
            assertEquals(2, seenQueries.size)
            assertTrue(seenQueries[0].contains("systemFamily=series4e"))
            assertTrue(seenQueries[0].contains("connType=dks_cellular"))
            assertTrue(seenQueries[0].contains("fallbackConnType=true"))
            assertTrue(seenQueries[1].contains("systemFamily=series4e"))
            assertTrue(seenQueries[1].contains("connType=im_server_modem"))
            assertTrue(seenQueries[1].contains("boardModel=1803PC"))
            assertTrue(seenQueries[1].contains("boardRevision=B"))
            assertTrue(seenQueries[1].contains("memPlus=Y"))
            assertTrue(
                seenQueries.none {
                    it.contains("connType=dks_cellular") && !it.contains("fallbackConnType=true")
                }
            )
            assertTrue(seenQueries.none { it.contains("systemFamily=series30") })
        }

    @Test
    fun rapidFamilyChangesOnlyApplyLatestFamily() = runOnMain(mainThread) {
        val first4eStarted = CountDownLatch(1)
        val releaseFirst4e = CountDownLatch(1)
        val s1812Started = CountDownLatch(1)
        val releaseS1812 = CountDownLatch(1)
        val series4eCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                    path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                    path.startsWith("/api/gate-capabilities") && path.contains("systemFamily=series4e") -> {
                        if (series4eCount.incrementAndGet() == 1) {
                            first4eStarted.countDown()
                            releaseFirst4e.await(5, TimeUnit.SECONDS)
                            jsonResponse(
                                200,
                                """{"connType":"rs232","capabilities":${capsJson(
                                    systemFamily = GateSystemFamilies.SERIES4E,
                                    allowedConnTypes = listOf(GateConnTypes.RS232),
                                    liveRelays = true
                                )}}"""
                            )
                        } else {
                            jsonResponse(
                                200,
                                """{"connType":"im_server_modem","capabilities":${capsJson(
                                    systemFamily = GateSystemFamilies.SERIES4E,
                                    allowedConnTypes = listOf(GateConnTypes.IM_SERVER_MODEM),
                                    liveRelays = false
                                )}}"""
                            )
                        }
                    }

                    path.startsWith("/api/gate-capabilities") && path.contains("systemFamily=series1812") -> {
                        s1812Started.countDown()
                        releaseS1812.await(5, TimeUnit.SECONDS)
                        jsonResponse(
                            200,
                            """{"connType":"dks_voip","capabilities":${capsJson(
                                systemFamily = GateSystemFamilies.SERIES1812,
                                allowedConnTypes = listOf(GateConnTypes.DKS_VOIP),
                                liveRelays = true
                            )}}"""
                        )
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        val callbacks = CopyOnWriteArrayList<String>()
        vm.fetchCapabilitiesForFamilyChange(GateSystemFamilies.SERIES4E, GateConnTypes.DKS_CELLULAR, null) {
            callbacks.add("first4e:$it")
        }
        assertTrue(awaitOnIo { first4eStarted.await(5, TimeUnit.SECONDS) })

        vm.fetchCapabilitiesForFamilyChange(GateSystemFamilies.SERIES1812, GateConnTypes.DKS_CELLULAR, null) {
            callbacks.add("1812:$it")
        }
        assertTrue(awaitOnIo { s1812Started.await(5, TimeUnit.SECONDS) })

        vm.fetchCapabilitiesForFamilyChange(GateSystemFamilies.SERIES4E, GateConnTypes.DKS_CELLULAR, null) {
            callbacks.add("latest4e:$it")
        }

        val resolved = withTimeout(5_000) {
            vm.uiState.first { !it.resolvingFamily && it.capabilities.systemFamily == GateSystemFamilies.SERIES4E }
        }
        assertEquals(listOf(GateConnTypes.IM_SERVER_MODEM), resolved.capabilities.allowedConnTypes)
        assertFalse(resolved.capabilities.liveRelays)

        // Release both superseded calls afterward; neither may overwrite state or fire its callback.
        releaseFirst4e.countDown()
        releaseS1812.countDown()
        delay(100L)

        assertEquals(GateSystemFamilies.SERIES4E, vm.uiState.value.capabilities.systemFamily)
        assertEquals(listOf(GateConnTypes.IM_SERVER_MODEM), vm.uiState.value.capabilities.allowedConnTypes)
        assertFalse(vm.uiState.value.capabilities.liveRelays)
        assertFalse(vm.uiState.value.resolvingFamily)
        assertEquals(listOf("latest4e:${GateConnTypes.IM_SERVER_MODEM}"), callbacks)
    }

    @Test
    fun resetCapabilitiesDuringFamilyChangeClearsPendingStateAndAllowsReopen() = runOnMain(mainThread) {
        val step1Started = CountDownLatch(1)
        val releaseStep1 = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                    path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                    path.startsWith("/api/gate-capabilities") && path.contains("systemFamily=series4e") -> {
                        step1Started.countDown()
                        releaseStep1.await(5, TimeUnit.SECONDS)
                        jsonResponse(
                            200,
                            """{"connType":"im_server_modem","capabilities":${capsJson(
                                systemFamily = GateSystemFamilies.SERIES4E,
                                allowedConnTypes = listOf(GateConnTypes.IM_SERVER_MODEM)
                            )}}"""
                        )
                    }

                    path.startsWith("/api/gate-capabilities") && path.contains("systemFamily=series30") ->
                        jsonResponse(
                            200,
                            """{"capabilities":${capsJson(
                                systemFamily = GateSystemFamilies.SERIES30,
                                allowedConnTypes = listOf(GateConnTypes.DKS_CELLULAR),
                                supportsApb = true
                            )}}"""
                        )

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        val callbackFired = AtomicInteger(0)
        vm.fetchCapabilitiesForFamilyChange(GateSystemFamilies.SERIES4E, GateConnTypes.DKS_CELLULAR, null) {
            callbackFired.incrementAndGet()
        }
        assertTrue(awaitOnIo { step1Started.await(5, TimeUnit.SECONDS) })
        vm.fetchCapabilities(GateSystemFamilies.SERIES4E, GateConnTypes.DKS_CELLULAR, boardModel = "1803PC")
        assertTrue(vm.uiState.value.resolvingFamily)

        vm.resetCapabilities()
        assertFalse(vm.uiState.value.resolvingFamily)
        assertEquals(GateCapabilities.EMPTY_RESTRICTED, vm.uiState.value.capabilities)
        assertNull(vm.uiState.value.capabilitiesError)

        releaseStep1.countDown()
        delay(100L)
        assertEquals(0, callbackFired.get())
        assertFalse(vm.uiState.value.resolvingFamily)
        assertEquals(GateCapabilities.EMPTY_RESTRICTED, vm.uiState.value.capabilities)

        // Reopening the sheet runs a normal fetch and must succeed cleanly.
        vm.fetchCapabilities(GateSystemFamilies.SERIES30, GateConnTypes.DKS_CELLULAR)
        val reopened = withTimeout(5_000) {
            vm.uiState.first {
                it.capabilities.systemFamily == GateSystemFamilies.SERIES30 &&
                    it.capabilities.allowedConnTypes.isNotEmpty()
            }
        }
        assertFalse(reopened.resolvingFamily)
        assertEquals(listOf(GateConnTypes.DKS_CELLULAR), reopened.capabilities.allowedConnTypes)
        assertNull(reopened.capabilitiesError)
    }

    @Test
    fun failedFamilyChangeStep1ResetsResolvingStateAndClearsStaleRestrictions() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                    path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                    path.startsWith("/api/gate-capabilities") && path.contains("systemFamily=series30") ->
                        jsonResponse(
                            200,
                            """{"capabilities":${capsJson(
                                systemFamily = GateSystemFamilies.SERIES30,
                                allowedConnTypes = listOf(GateConnTypes.DKS_CELLULAR)
                            )}}"""
                        )

                    path.startsWith("/api/gate-capabilities") && path.contains("systemFamily=series4e") ->
                        jsonResponse(500, """{"error":"family lookup failed"}""")

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"3".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.fetchCapabilities(GateSystemFamilies.SERIES30, GateConnTypes.DKS_CELLULAR)
        withTimeout(5_000) {
            vm.uiState.first { it.capabilities.allowedConnTypes == listOf(GateConnTypes.DKS_CELLULAR) }
        }

        vm.fetchCapabilitiesForFamilyChange(GateSystemFamilies.SERIES4E, GateConnTypes.DKS_CELLULAR, null) {}
        val afterFail = withTimeout(5_000) {
            vm.uiState.first { it.capabilitiesError == "family lookup failed" }
        }
        assertFalse(afterFail.resolvingFamily)
        assertTrue(afterFail.capabilities.allowedConnTypes.isEmpty())
    }

    @Test
    fun masterCodeRejectsArabicIndicDigits() {
        val form = AddGateForm(
            systemFamily = GateSystemFamilies.SERIES30,
            connType = GateConnTypes.DKS_CELLULAR,
            phoneNumber = "2145550100",
            masterCode = "\u0661\u0662\u0663\u0664",
            dksUser = "admin",
            dksPassword = "secret"
        )
        assertEquals("Enter the 4-digit master code.", form.validationError())
    }

    @Test
    fun preselectMatchedDkCloudSystemSelectsOnlySingleMatch() {
        val sysA = DkCloudDiscoverSystemDto("1", "North", "2145550101", "admin", "active", matched = true)
        val sysB = DkCloudDiscoverSystemDto("2", "South", "2145550102", "admin", "active", matched = true)
        val sysC = DkCloudDiscoverSystemDto("3", "West", "2145550103", "admin", "active", matched = false)
        assertNull(preselectMatchedDkCloudSystem(emptyList()))
        assertNull(preselectMatchedDkCloudSystem(listOf(sysC)))
        assertEquals("1", preselectMatchedDkCloudSystem(listOf(sysA, sysC)))
        assertNull(preselectMatchedDkCloudSystem(listOf(sysA, sysB)))
    }

    @Test
    fun discoverDkCloudSystemsIgnoresStaleResponseAfterClear() = runOnMain(mainThread) {
        val firstEntered = CompletableDeferred<Unit>()
        val firstResponse = CompletableDeferred<com.doorking.gate.core.network.DkCloudDiscoverReply>()
        val firstConsumed = CompletableDeferred<Unit>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")
                    path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")
                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val delegateApi = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val proxyScope = CoroutineScope(SupervisorJob() + mainThread)
        val api = java.lang.reflect.Proxy.newProxyInstance(
            DoorkingApi::class.java.classLoader,
            arrayOf(DoorkingApi::class.java)
        ) { _, method, args ->
            if (method.name == "discoverAddGateDkCloudSystems") {
                @Suppress("UNCHECKED_CAST")
                val cont = args.last() as kotlin.coroutines.Continuation<Any?>
                firstEntered.complete(Unit)
                proxyScope.launch {
                    val result = runCatching { firstResponse.await() }
                    try {
                        cont.resumeWith(result)
                    } finally {
                        firstConsumed.complete(Unit)
                    }
                }
                kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
            } else {
                try {
                    method.invoke(delegateApi, *(args ?: emptyArray()))
                } catch (ite: java.lang.reflect.InvocationTargetException) {
                    throw ite.targetException
                }
            }
        } as DoorkingApi
        try {
            val vm = newViewModel(api, storage, 20L)
            withTimeout(5_000) { vm.uiState.first { !it.loading } }

            val fp1 = dkCloudDiscoveryFingerprint(GateConnTypes.DKS_CELLULAR, "user", "pass", "2145550100", "1234")
            val fp2 = dkCloudDiscoveryFingerprint(GateConnTypes.DKS_CELLULAR, "user", "otherpass", "2145550100", "1234")
            vm.setDkCloudEnabled(true)
            vm.discoverDkCloudSystems("user", "pass", "2145550100", "1234", fp1)
            withTimeout(5_000) { firstEntered.await() }
            vm.syncDkCloudInputs(fp2)
            firstResponse.complete(
                com.doorking.gate.core.network.DkCloudDiscoverReply(
                    systems = listOf(
                        com.doorking.gate.core.network.DkCloudDiscoverSystemDto(
                            id = "99",
                            name = "Stale",
                            systemPhone = "2145550199",
                            permission = "admin",
                            status = "active",
                            matched = true
                        )
                    )
                )
            )
            withTimeout(5_000) { firstConsumed.await() }

            val state = vm.uiState.value.dkCloudDiscovery
            assertTrue(state.systems.isEmpty())
            assertNull(state.selectedSystemId)
            assertFalse(state.searched)
            assertFalse(state.busy)
        } finally {
            proxyScope.cancel()
        }
    }

    @Test
    fun syncDkCloudInputsPreservesDiscoveryOnMatchingFingerprintAndClearsOnChange() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates" -> jsonResponse(200, """{"gates":[]}""")

                    path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")

                    path == "/api/gates/dk-cloud/discover" -> jsonResponse(
                        200,
                        """{"systems":[{"id":"42","name":"Main","systemPhone":"2145550142","permission":"admin","status":"active","matched":true}]}"""
                    )

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        val fp1 = dkCloudDiscoveryFingerprint(GateConnTypes.DKS_CELLULAR, "user", "pass", "2145550100", "1234")
        val fp2 = dkCloudDiscoveryFingerprint(GateConnTypes.DKS_CELLULAR, "user", "pass2", "2145550100", "1234")
        vm.setDkCloudEnabled(true)
        vm.discoverDkCloudSystems("user", "pass", "2145550100", "1234", fp1)
        val found = withTimeout(5_000) { vm.uiState.first { it.dkCloudDiscovery.searched } }
        assertEquals("42", found.dkCloudDiscovery.selectedSystemId)

        // Same fingerprint (e.g., after rotation) keeps discovery intact.
        vm.syncDkCloudInputs(fp1)
        assertEquals("42", vm.uiState.value.dkCloudDiscovery.selectedSystemId)

        // Changed fingerprint clears discovery and selection.
        vm.syncDkCloudInputs(fp2)
        assertTrue(vm.uiState.value.dkCloudDiscovery.systems.isEmpty())
        assertNull(vm.uiState.value.dkCloudDiscovery.selectedSystemId)
    }

    @Test
    fun editGateDkCloudFormPreservesOnImServerModemAndDisablesWhenUnsupported() {
        val baseForm = com.doorking.gate.feature.admin.GateConnectionForm(
            connType = GateConnTypes.IM_SERVER_MODEM,
            dksUser = "user",
            dksPasswordSaved = true,
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "42",
            storedDkCloudEnabled = true,
            storedDkCloudEntrySystemId = "42"
        )
        val modemReq = baseForm.toRequest(
            previousConnType = GateConnTypes.DKS_CELLULAR,
            supportsMemPlus = false,
            supportsDkCloud = true
        )
        assertNull(modemReq.dkCloudEnabled)
        assertNull(modemReq.dkCloudEntrySystemId)

        val tcpReq = baseForm.copy(connType = GateConnTypes.NETWORK_TCP, netHost = "192.0.2.2").toRequest(
            previousConnType = GateConnTypes.DKS_CELLULAR,
            supportsMemPlus = false,
            supportsDkCloud = false
        )
        assertEquals(false, tcpReq.dkCloudEnabled)
        assertNull(tcpReq.dkCloudEntrySystemId)
    }

    @Test
    fun editGateDkCloudViewModelResetsOnNewLoginAfterClearDraft() {
        val vm = com.doorking.gate.feature.admin.EditGateDkCloudViewModel()
        val loginA = com.doorking.gate.core.network.GateLoginDto(
            dksUser = "userA",
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            dkCloudEnabled = false
        )
        val loginB = com.doorking.gate.core.network.GateLoginDto(
            dksUser = "userB",
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "777"
        )
        vm.applyLoadedLogin(loginA)
        vm.editField(com.doorking.gate.feature.admin.GateLoginField.DKS_PASSWORD, "secret")
        vm.editField(com.doorking.gate.feature.admin.GateLoginField.MASTER_CODE, "1234")
        vm.clearDraft()
        assertEquals("", vm.state.value.effectiveForm.dksPassword)
        assertEquals("", vm.state.value.effectiveForm.masterCode)

        vm.applyLoadedLogin(loginB)
        assertEquals("userB", vm.state.value.effectiveForm.dksUser)
        assertEquals(GateConnTypes.NETWORK_TCP, vm.state.value.effectiveForm.connType)
        assertTrue(vm.state.value.enabled)
        assertEquals("777", vm.state.value.savedEntrySystemId)
    }

    @Test
    fun editGateDkCloudViewModelApplyBaselinePreservesEditsAndUpdatesUntouchedFields() {
        val vm = com.doorking.gate.feature.admin.EditGateDkCloudViewModel()
        val initial = com.doorking.gate.core.network.GateLoginDto(
            dksUser = "origUser",
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.1",
            dkCloudEnabled = false
        )
        vm.applyLoadedLogin(initial)
        vm.editField(com.doorking.gate.feature.admin.GateLoginField.DKS_USER, "editedUser")
        vm.editField(com.doorking.gate.feature.admin.GateLoginField.DKS_PASSWORD, "typedPassword")
        vm.selectSystem("999")

        val updated = initial.copy(
            dksUser = "serverUser",
            connType = GateConnTypes.NETWORK_TCP,
            netHost = "192.0.2.99",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "555"
        )
        // Same-connection reload keeps edits and lets untouched fields follow the latest saved login.
        val sameTypeUpdated = initial.copy(dksPhone = "2145550177")
        vm.applyLoadedLogin(sameTypeUpdated)
        assertEquals("editedUser", vm.state.value.effectiveForm.dksUser)
        assertEquals("typedPassword", vm.state.value.effectiveForm.dksPassword)
        assertEquals("2145550177", vm.state.value.effectiveForm.dksPhone)

        // External reload switching connType to NETWORK_TCP hides SOAP credentials and drops their edits.
        // The external change of dkCloudEntrySystemId from null to "555" also ends the stale "999" edit.
        vm.applyLoadedLogin(updated)
        assertEquals("", vm.state.value.effectiveForm.dksPassword)
        assertEquals("555", vm.state.value.visibleEntrySystemId)
        assertEquals(GateConnTypes.NETWORK_TCP, vm.state.value.effectiveForm.connType)
        assertEquals("192.0.2.99", vm.state.value.effectiveForm.netHost)
        assertTrue(vm.state.value.savedEnabled)
        assertTrue(vm.state.value.enabled)
        assertEquals("555", vm.state.value.savedEntrySystemId)
    }
}
