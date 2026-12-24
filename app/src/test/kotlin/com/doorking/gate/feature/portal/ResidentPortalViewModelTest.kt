package com.doorking.gate.feature.portal

import androidx.lifecycle.viewModelScope
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateEventStream
import com.doorking.gate.core.network.GateStreamEvent
import com.doorking.gate.core.network.PortalStatusReply
import com.doorking.gate.core.network.SseHttpException
import com.doorking.gate.fakes.FakeSessionStorage
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ResidentPortalViewModelTest {

    private lateinit var server: MockWebServer
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val activeViewModels = mutableListOf<ResidentPortalViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainThread)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        activeViewModels.forEach { it.viewModelScope.cancel() }
        activeViewModels.clear()
        server.shutdown()
        Dispatchers.resetMain()
        mainThread.close()
    }

    private val portalGateWireFields = """"connType":"network_tcp","systemFamily":"series30","capabilities":${
        ApiClientFactory.json.encodeToString(
            GateCapabilities.serializer(),
            GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = "series30", liveRelays = true)
        )
    }"""

    private fun json(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    @Test
    fun loadsPortalBuzzesGateAndRerollsCode() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                      "units":[{"directoryCode":"101","name":"Smith"}],
                      "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[{"number":"1234","device":"Fob"}],"email":"smith@unit.test"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                    }
                    """.trimIndent()
                )

                request.path == "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                }

                request.path?.startsWith(
                    "/api/portal/gates/2145550100/activity"
                ) == true && request.method == "GET" -> json(
                    200,
                    """{"rows":[{"ts":1700000000000,"date":"11/22","time":"12:00","eventType":"Portal Open","access":"Admit","source":"portal","txKey":"portal:1"}],"showSnapshots":false}"""
                )

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                request.path == "/api/portal/gates/2145550100/buzz" -> json(
                    200,
                    """{"ok":true,"alreadyOpen":false,"cooldownSeconds":0}"""
                )

                request.path == "/api/portal/gates/2145550100/reroll-code" -> json(
                    200,
                    """{"entryCode":"7391","remainingToday":0,"nextScheduledSend":"2026-11-23T08:00:00Z"}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"3".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = ResidentPortalViewModel("2145550100", api, pollIntervalMs = 60_000L).also { activeViewModels += it }
        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals("4821", loaded.me?.unit?.entryCode)
        assertEquals(1, loaded.activity.size)
        assertEquals(1, statusCalls.get())

        vm.buzz(0, "Main Gate")
        val buzzed = withTimeout(5_000) { vm.uiState.first { it.bannerMessage?.contains("Main Gate opened") == true } }
        assertTrue(buzzed.error == null)
        // Wait for post-buzz loadAll(initial = false) to complete and verify buzz() did not issue a duplicate /status call.
        withTimeout(5_000) {
            while (statusCalls.get() < 2) delay(10L)
            vm.uiState.first { !it.refreshing }
        }
        assertEquals(2, statusCalls.get())

        vm.rerollCode()
        val rerolled = withTimeout(5_000) { vm.uiState.first { it.me?.unit?.entryCode == "7391" } }
        assertEquals(0, rerolled.me?.reroll?.remainingToday)
        assertTrue(rerolled.me?.reroll?.pendingSend == true)
    }

    @Test
    fun ticksCooldownLocallyAndResyncsOnceAtZeroWithoutFastPolling() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                      "units":[{"directoryCode":"101","name":"Smith"}],
                      "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[],"email":"smith@unit.test"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                    }
                    """.trimIndent()
                )

                request.path == "/api/portal/gates/2145550100/status" -> {
                    val call = statusCalls.incrementAndGet()
                    if (call <= 2) {
                        json(200, """{"available":true,"cooldownSeconds":4,"liveRelaysSupported":true}""")
                    } else {
                        json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                    }
                }

                request.path?.startsWith(
                    "/api/portal/gates/2145550100/activity"
                ) == true -> json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"6".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            pollIntervalMs = 20L,
            cooldownTickMs = 30L,
            cooldownResyncIntervalMs = 10_000L
        ).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(4, vm.status.value.cooldownSeconds)
        assertEquals(4, vm.uiState.value.status.cooldownSeconds)
        assertEquals(1, statusCalls.get())

        // Enabling polling refreshes once, then ticks 4 -> 0 locally on vm.status without 20ms fast polling
        // or uiState churn, and performs a single resync when cooldown reaches 0 before stopping.
        vm.setStatusPollingEnabled(true)
        val ready = withTimeout(5_000) { vm.status.first { it.available && it.cooldownSeconds == 0 } }
        assertEquals(0, ready.cooldownSeconds)
        // uiState.status is not mutated by 1 Hz cooldown ticks so top-level Scaffold/LazyColumn do not recompose.
        assertEquals(4, vm.uiState.value.status.cooldownSeconds)
        withTimeout(5_000) {
            while (statusCalls.get() < 3) delay(10L)
        }
        assertEquals(3, statusCalls.get())

        delay(150L)
        assertEquals(3, statusCalls.get())

        vm.setStatusPollingEnabled(false)
    }

    @Test
    fun resyncsPeriodicallyDuringLongCooldownAndPollsFastWhenBusy() = runBlocking {
        val statusCalls = AtomicInteger(0)
        val statusBody = AtomicReference("""{"available":true,"cooldownSeconds":40,"liveRelaysSupported":true}""")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                      "units":[{"directoryCode":"101","name":"Smith"}],
                      "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[],"email":"smith@unit.test"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                    }
                    """.trimIndent()
                )

                request.path == "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json(200, statusBody.get())
                }

                request.path?.startsWith(
                    "/api/portal/gates/2145550100/activity"
                ) == true -> json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            pollIntervalMs = 20L,
            cooldownTickMs = 500L,
            cooldownResyncIntervalMs = 150L
        ).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(1, statusCalls.get())

        vm.setStatusPollingEnabled(true)
        withTimeout(5_000) {
            while (statusCalls.get() < 2) delay(10L)
        }
        // Within cooldownResyncIntervalMs (150ms), fast 20ms polling must NOT run.
        delay(70L)
        assertEquals(2, statusCalls.get())

        // Periodic cooldown resync eventually runs and picks up busy state.
        statusBody.set("""{"available":false,"percent":50,"cooldownSeconds":0,"liveRelaysSupported":true}""")
        withTimeout(5_000) { vm.status.first { !it.available } }

        // Once busy, fast pollIntervalMs (20ms) polling runs until gate becomes available again.
        val busyCallsBefore = statusCalls.get()
        delay(100L)
        assertTrue(statusCalls.get() >= busyCallsBefore + 2)

        statusBody.set("""{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
        withTimeout(5_000) { vm.status.first { it.available && it.cooldownSeconds == 0 } }
        val idleCalls = statusCalls.get()
        delay(100L)
        assertEquals(idleCalls, statusCalls.get())

        vm.setStatusPollingEnabled(false)
    }

    @Test
    fun sseStreamsPortalStatusLiveWithoutPollingAndCancelsOnDisable() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                      "units":[{"directoryCode":"101","name":"Smith"}],
                      "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[],"email":"smith@unit.test"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                    }
                    """.trimIndent()
                )

                request.path == "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                }

                request.path?.startsWith(
                    "/api/portal/gates/2145550100/activity"
                ) == true -> json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sseFlow = MutableSharedFlow<PortalStatusReply>(extraBufferCapacity = 8)
        val sseSubscribed = AtomicBoolean(false)
        val sseCancelled = AtomicBoolean(false)
        val fakeSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = sseFlow
                .onStart { sseSubscribed.set(true) }
                .onCompletion { sseCancelled.set(true) }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = fakeSse,
            pollIntervalMs = 20L,
            cooldownTickMs = 30L,
            cooldownResyncIntervalMs = 50L,
            sseReconnectBaseMs = 50L
        ).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(1, statusCalls.get())

        vm.setStatusPollingEnabled(true)
        withTimeout(5_000) {
            while (!sseSubscribed.get()) delay(10L)
        }

        sseFlow.tryEmit(
            PortalStatusReply(
                available = false,
                busyReason = "pulling",
                percent = 65,
                phase = "Receive",
                cooldownSeconds = 0,
                liveRelaysSupported = true
            )
        )
        val busy = withTimeout(5_000) { vm.status.first { !it.available && it.percent == 65 } }
        assertFalse(busy.available)

        sseFlow.tryEmit(PortalStatusReply(available = true, cooldownSeconds = 3, liveRelaysSupported = true))
        val ready = withTimeout(5_000) { vm.status.first { it.available && it.cooldownSeconds == 0 } }
        assertEquals(0, ready.cooldownSeconds)

        // Zero fallback /status polling calls happened while SSE was live.
        delay(80L)
        assertEquals(1, statusCalls.get())

        vm.setStatusPollingEnabled(false)
        withTimeout(5_000) {
            while (!sseCancelled.get()) delay(10L)
        }
        assertTrue(sseCancelled.get())
    }

    @Test
    fun sseDisconnectFallsBackToStatusPollingWhenBusy() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                      "units":[{"directoryCode":"101","name":"Smith"}],
                      "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[],"email":"smith@unit.test"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                    }
                    """.trimIndent()
                )

                request.path == "/api/portal/gates/2145550100/status" -> {
                    val n = statusCalls.incrementAndGet()
                    if (n == 1) {
                        json(
                            200,
                            """{"available":false,"busyReason":"pulling","percent":30,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                        )
                    } else {
                        json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                    }
                }

                request.path?.startsWith(
                    "/api/portal/gates/2145550100/activity"
                ) == true -> json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val failingSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                throw IOException("SSE down")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = failingSse,
            pollIntervalMs = 20L,
            sseReconnectBaseMs = 5_000L
        ).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertFalse(vm.status.value.available)

        vm.setStatusPollingEnabled(true)
        val recovered = withTimeout(5_000) { vm.status.first { it.available } }
        assertTrue(recovered.available)
        assertTrue(statusCalls.get() >= 2)
        vm.setStatusPollingEnabled(false)
    }

    @Test
    fun sseStopsImmediatelyOn404AndCapsFastDisconnects() = runBlocking {
        val statusCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                      "units":[{"directoryCode":"101","name":"Smith"}],
                      "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[],"email":"smith@unit.test"},
                      "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                      "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                    }
                    """.trimIndent()
                )

                request.path == "/api/portal/gates/2145550100/status" -> {
                    val n = statusCalls.incrementAndGet()
                    if (n == 1) {
                        json(
                            200,
                            """{"available":false,"busyReason":"pulling","percent":40,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                        )
                    } else {
                        json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                    }
                }

                request.path?.startsWith(
                    "/api/portal/gates/2145550100/activity"
                ) == true -> json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sse404Attempts = AtomicInteger(0)
        val sse404 = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                sse404Attempts.incrementAndGet()
                throw SseHttpException(404, "SSE failed (HTTP 404)")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"b".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm404 = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = sse404,
            pollIntervalMs = 15L,
            sseReconnectBaseMs = 10L
        ).also { activeViewModels += it }
        withTimeout(5_000) { vm404.uiState.first { !it.loading } }
        vm404.setStatusPollingEnabled(true)

        val recovered = withTimeout(5_000) { vm404.status.first { it.available } }
        assertTrue(recovered.available)
        delay(80L)
        assertEquals(1, sse404Attempts.get())
        vm404.setStatusPollingEnabled(false)

        // Fast disconnects (< 3s lifetime) cap at MAX_SSE_ERRORS = 5.
        val fastAttempts = AtomicInteger(0)
        val fastClosingSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                fastAttempts.incrementAndGet()
            }
        }
        val vmFast = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = fastClosingSse,
            pollIntervalMs = 20L,
            sseReconnectBaseMs = 5L,
            clockMs = { 1_000L }
        ).also { activeViewModels += it }
        withTimeout(5_000) { vmFast.uiState.first { !it.loading } }
        vmFast.setStatusPollingEnabled(true)
        withTimeout(5_000) {
            while (fastAttempts.get() < 5) delay(10L)
        }
        delay(120L)
        assertEquals(5, fastAttempts.get())
        vmFast.setStatusPollingEnabled(false)
    }

    @Test
    fun togglesDirectoryVisibilityAndRefreshesPortalState() = runBlocking {
        val meCalls = AtomicInteger(0)
        val hiddenFlag = AtomicBoolean(false)
        val lastVisibilityBody = AtomicReference("")
        val syncResponseMode = AtomicReference("sending")

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> {
                    meCalls.incrementAndGet()
                    json(
                        200,
                        """
                        {
                          "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                          "units":[{"directoryCode":"101","name":"Smith"}],
                          "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":${hiddenFlag.get()},"cards":[],"email":"smith@unit.test"},
                          "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                          "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                        }
                        """.trimIndent()
                    )
                }

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    200,
                    """{"available":true,"cooldownSeconds":0}"""
                )

                request.path?.startsWith(
                    "/api/portal/gates/2145550100/activity"
                ) == true -> json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                request.path == "/api/portal/gates/2145550100/visibility" && request.method == "POST" -> {
                    val body = request.body.readUtf8()
                    lastVisibilityBody.set(body)
                    val nextHidden = body.contains(""""hidden":true""")
                    hiddenFlag.set(nextHidden)
                    if (syncResponseMode.get() == "sending") {
                        json(
                            200,
                            """{"ok":true,"hidden":$nextHidden,"syncedToGate":"sending","nextScheduledSend":null}"""
                        )
                    } else {
                        json(
                            200,
                            """{"ok":true,"hidden":$nextHidden,"syncedToGate":false,"nextScheduledSend":"2026-12-01T08:00:00Z"}"""
                        )
                    }
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"c".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = ResidentPortalViewModel("2145550100", api, pollIntervalMs = 60_000L).also { activeViewModels += it }
        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertFalse(loaded.me?.unit?.hidden ?: true)
        assertEquals(1, meCalls.get())

        vm.setDirectoryHidden(true)
        val hiddenState = withTimeout(5_000) {
            vm.uiState.first {
                !it.visibilityBusy &&
                    it.me?.unit?.hidden == true &&
                    it.bannerMessage?.contains("sending to gate now") == true
            }
        }
        assertTrue(hiddenState.error == null)
        assertTrue(lastVisibilityBody.get().contains(""""hidden":true"""))
        assertTrue(lastVisibilityBody.get().contains(""""code":"101""""))
        withTimeout(5_000) {
            while (meCalls.get() < 2) delay(10L)
            vm.uiState.first { !it.refreshing }
        }
        assertEquals(2, meCalls.get())

        syncResponseMode.set("queued")
        vm.setDirectoryHidden(false)
        val visibleState = withTimeout(5_000) {
            vm.uiState.first {
                !it.visibilityBusy &&
                    it.me?.unit?.hidden == false &&
                    it.bannerMessage?.contains("Visible in directory") == true &&
                    it.bannerMessage?.contains("Next scheduled sync:") == true
            }
        }
        assertTrue(visibleState.error == null)
        assertTrue(lastVisibilityBody.get().contains(""""hidden":false"""))
        withTimeout(5_000) {
            while (meCalls.get() < 3) delay(10L)
            vm.uiState.first { !it.refreshing }
        }
        assertEquals(3, meCalls.get())
    }
}
