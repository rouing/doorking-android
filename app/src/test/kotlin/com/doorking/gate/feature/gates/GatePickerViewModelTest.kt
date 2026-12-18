package com.doorking.gate.feature.gates

import com.doorking.gate.core.network.ApiClientFactory
import androidx.lifecycle.viewModelScope
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateConfigDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.fakes.FakeSessionStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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
        server.shutdown()
        Dispatchers.resetMain()
        mainThread.close()
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .addHeader("Content-Type", "application/json")
            .setBody(body)

    @Test
    fun loadsGatesAndOpensSelectedGate() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates" -> jsonResponse(
                    200,
                    """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge Estates","role":"admin"}]}""",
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
            baseUrl = "$baseUrl/",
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
    fun addGatePollsUntilDoneAndRefreshesList() = runBlocking {
        val addPolls = AtomicInteger(0)
        val added = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> {
                    val body = if (added.get() > 0) {
                        """{"gates":[{"phoneNumber":"2145550200","siteName":"North Gate","role":"admin"}]}"""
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
                            """{"job":{"state":"running","phoneNumber":"2145550200","log":["Connecting to DKS Cloud…"]}}""",
                        )
                        else -> {
                            added.set(1)
                            jsonResponse(
                                200,
                                """{"job":{"state":"done","phoneNumber":"2145550200","log":["Connecting to DKS Cloud…","Done"]}}""",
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
            baseUrl = "$baseUrl/",
        )

        val vm = newViewModel(api, storage, 20L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.startAddGate(
            AddGateForm(
                phoneNumber = "2145550200",
                masterCode = "1234",
                dksUser = "dksuser",
                dksPassword = "dkspass",
                gateConfig = GateConfigDto(siteName = "North Gate"),
            ),
        )
        val finished = withTimeout(5_000) {
            vm.uiState.first { it.addJob?.state == "done" && it.gates.size == 1 }
        }

        assertEquals("done", finished.addJob?.state)
        assertEquals("North Gate", finished.gates.first().siteName)
    }

    @Test
    fun addGateSendsSelectedConnTypeAndDecodesGateConnType() = runBlocking {
        val postedBody = AtomicReference<String?>(null)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> jsonResponse(
                    200,
                    """{"gates":[{"phoneNumber":"2145550300","siteName":"Modem Gate","role":"admin","connType":"im_server_modem","capabilities":{"liveRelays":false,"fullImageSync":false,"incrementalTransactions":true}}]}""",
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
            baseUrl = "$baseUrl/",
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
                gateConfig = GateConfigDto(siteName = "VoIP Gate"),
            ),
        ) { started = true }
        withTimeout(5_000) {
            while (!started) delay(10)
        }

        assertTrue(postedBody.get().orEmpty().contains("\"connType\":\"dks_voip\""))
    }

    @Test
    fun addGatePostsDirectLinkTargetsWithoutDksLoginOrPhone() = runBlocking {
        val postedBodies = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates" && request.method == "GET" -> jsonResponse(
                    200,
                    """{"gates":[{"phoneNumber":"9001234567","siteName":"Lobby","role":"admin","connType":"network_tcp","capabilities":{"liveRelays":true,"fullImageSync":true,"incrementalTransactions":false}}]}""",
                )
                request.path == "/api/gates" && request.method == "POST" -> {
                    postedBodies.add(request.body.readUtf8())
                    jsonResponse(202, """{"ok":true}""")
                }
                request.path == "/api/gate-add" -> jsonResponse(200, """{"job":null}""")
                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/",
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
                netHost = " 10.0.0.5 ",
                netPort = "1041",
            ),
        ) { started.incrementAndGet() }
        withTimeout(5_000) { while (started.get() < 1) delay(10) }

        vm.startAddGate(
            AddGateForm(
                connType = GateConnTypes.RS232,
                masterCode = "1234",
                serialDevice = "/dev/ttyUSB0",
            ),
        ) { started.incrementAndGet() }
        withTimeout(5_000) { while (started.get() < 2) delay(10) }

        val tcp = ApiClientFactory.json.parseToJsonElement(postedBodies[0]).jsonObject
        assertEquals("network_tcp", tcp["connType"]?.jsonPrimitive?.content)
        assertEquals("10.0.0.5", tcp["netHost"]?.jsonPrimitive?.content)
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
    fun addGateRejectsInvalidFormWithoutPosting() = runBlocking {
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
            baseUrl = "$baseUrl/",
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

        val serial = AddGateForm(connType = GateConnTypes.RS232, masterCode = "1234", serialDevice = "COM3")
        assertNull(serial.validationError())
        assertEquals(19200, serial.toRequest().serialBaud)
        assertEquals(9600, serial.copy(serialBaud = 9600).toRequest().serialBaud)
        assertEquals("Choose a baud rate of 9600 or 19200.", serial.copy(serialBaud = 4800).validationError())
        assertEquals("Enter the serial device.", serial.copy(serialDevice = " ").validationError())
    }

    @Test
    fun formatsTenDigitUsPhoneNumbers() {
        assertEquals("(214) 555-0100", formatUsPhone("2145550100"))
        assertEquals("555-0100", formatUsPhone("555-0100"))
    }

    @Test
    fun addGatePollingBacksOffAndStopsAfterRepeatedErrors() = runBlocking {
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
            baseUrl = "$baseUrl/",
        )

        val vm = newViewModel(api, storage, 15L)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.startAddGate(
            AddGateForm(
                phoneNumber = "2145550200",
                masterCode = "1234",
                dksUser = "dksuser",
                dksPassword = "dkspass",
                gateConfig = GateConfigDto(siteName = "North Gate"),
            ),
        )
        val errored = withTimeout(5_000) { vm.uiState.first { it.addError != null } }
        assertNotNull(errored.addError)
        val countAtStop = addPolls.get()
        delay(80L)
        assertTrue(addPolls.get() <= countAtStop + 1)
    }
}
