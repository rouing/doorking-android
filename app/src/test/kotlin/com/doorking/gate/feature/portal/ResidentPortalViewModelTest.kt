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
import com.doorking.gate.fakes.runOnMain
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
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
    fun loadsPortalBuzzesGateAndRerollsCode() = runOnMain(mainThread) {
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
    fun ticksCooldownLocallyAndResyncsOnceAtZeroWithoutFastPolling() = runOnMain(mainThread) {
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
    fun resyncsPeriodicallyDuringLongCooldownAndPollsFastWhenBusy() = runOnMain(mainThread) {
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
    fun sseStreamsPortalStatusLiveWithoutPollingAndCancelsOnDisable() = runOnMain(mainThread) {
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
    fun sseDisconnectFallsBackToStatusPollingWhenBusy() = runOnMain(mainThread) {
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
    fun sseStopsImmediatelyOn404AndRetriesAfterMoreThanFiveErrors() = runOnMain(mainThread) {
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

        // Transient errors (> 5) keep retrying at capped backoff and recover once a healthy event arrives.
        val fastAttempts = AtomicInteger(0)
        val recoveredSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                val attempt = fastAttempts.incrementAndGet()
                if (attempt <= 6) throw IOException("transient disconnect #$attempt")
                emit(PortalStatusReply(available = true, cooldownSeconds = 7, liveRelaysSupported = true))
            }
        }
        val vmRetry = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = recoveredSse,
            pollIntervalMs = 20L,
            sseReconnectBaseMs = 5L,
            clockMs = { 1_000L }
        ).also { activeViewModels += it }
        withTimeout(5_000) { vmRetry.uiState.first { !it.loading } }
        vmRetry.setStatusPollingEnabled(true)
        val afterRecovery = withTimeout(5_000) { vmRetry.status.first { it.cooldownSeconds == 7 } }
        assertTrue(afterRecovery.available)
        assertTrue(fastAttempts.get() >= 7)
        vmRetry.setStatusPollingEnabled(false)
    }

    @Test
    fun togglesDirectoryVisibilityAndRefreshesPortalState() = runOnMain(mainThread) {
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

    @Test
    fun manual1812TcpPortalKeepsBuzzAvailableWithoutStatusOrSseAndPreservesCooldown() = runOnMain(mainThread) {
        val statusCalls = AtomicInteger(0)
        val sseCalls = AtomicInteger(0)
        val caps1812Tcp = ApiClientFactory.json.encodeToString(
            GateCapabilities.serializer(),
            GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = "series1812",
                liveRelays = true,
                manualRelayRefreshOnly = true
            )
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"1812 TCP Gate","adminPhone":"2145550199","grantAccessDigit":"9","connType":"network_tcp","systemFamily":"series1812","capabilities":$caps1812Tcp},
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

                request.path == "/api/portal/gates/2145550100/buzz" && request.method == "POST" -> json(
                    200,
                    """{"ok":true,"cooldownSeconds":15}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val sseClient = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                sseCalls.incrementAndGet()
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"d".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = sseClient,
            pollIntervalMs = 20L,
            cooldownTickMs = 60_000L
        ).also { activeViewModels += it }

        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertTrue(loaded.status.liveRelaysSupported)
        vm.setStatusPollingEnabled(true)
        vm.buzz(0, "Main Gate")
        withTimeout(5_000) { vm.status.first { it.cooldownSeconds == 15 } }
        withTimeout(5_000) { vm.uiState.first { it.buzzingRelay == null && !it.refreshing } }

        vm.loadAll(initial = false)
        withTimeout(5_000) { vm.uiState.first { !it.refreshing } }
        vm.setStatusPollingEnabled(true)
        delay(80L)

        assertTrue(vm.status.value.liveRelaysSupported)
        assertEquals(15, vm.status.value.cooldownSeconds)
        assertEquals(0, statusCalls.get())
        assertEquals(0, sseCalls.get())
    }

    @Test
    fun delayedOrFailedFirstLoadStartsZeroSseConnections() = runOnMain(mainThread) {
        val gateRelease = CompletableDeferred<Unit>()
        val failFirst = AtomicBoolean(true)
        val sseCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> {
                    if (failFirst.get()) {
                        runBlocking { gateRelease.await() }
                        json(500, """{"error":"temporary failure"}""")
                    } else {
                        json(404, """{"error":"missing"}""")
                    }
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val sseClient = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                sseCalls.incrementAndGet()
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"e".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = sseClient,
            pollIntervalMs = 20L
        ).also { activeViewModels += it }

        // While initial me load is delayed, enabling polling starts zero SSE streams.
        vm.setStatusPollingEnabled(true)
        delay(60L)
        assertTrue(vm.uiState.value.me == null)
        assertEquals(0, sseCalls.get())

        // After initial me load fails, polling still starts zero SSE streams.
        gateRelease.complete(Unit)
        withTimeout(5_000) { vm.uiState.first { !it.loading && it.error != null } }
        vm.setStatusPollingEnabled(true)
        delay(60L)
        assertTrue(vm.uiState.value.me == null)
        assertEquals(0, sseCalls.get())
    }

    @Test
    fun partialLoadKeepsPreviousDataAndReportsFailedSections() = runOnMain(mainThread) {
        val failSubRequests = AtomicBoolean(false)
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

                request.path == "/api/portal/gates/2145550100/status" ->
                    if (failSubRequests.get()) {
                        json(500, """{"error":"status down"}""")
                    } else {
                        json(200, """{"available":true,"cooldownSeconds":12,"liveRelaysSupported":true}""")
                    }

                request.path?.startsWith("/api/portal/gates/2145550100/activity") == true ->
                    if (failSubRequests.get()) {
                        json(500, """{"error":"activity down"}""")
                    } else {
                        json(
                            200,
                            """{"rows":[{"ts":1700000000000,"date":"11/22","time":"12:00","eventType":"Entry Code","access":"Admit","name":"Smith","directoryCode":"101"}],"showSnapshots":true}"""
                        )
                    }

                request.path == "/api/portal/gates/2145550100/requests" ->
                    json(200, """{"requests":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"f".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            pollIntervalMs = 60_000L
        ).also { activeViewModels += it }

        val initial = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(1, initial.activity.size)
        assertTrue(initial.showSnapshots)
        assertEquals(12, initial.status.cooldownSeconds)
        assertFalse(initial.partialLoad.isPartial)

        failSubRequests.set(true)
        vm.loadAll(initial = false)
        val refreshed = withTimeout(5_000) {
            vm.uiState.first { !it.refreshing && it.partialLoad.isPartial }
        }
        assertEquals(1, refreshed.activity.size)
        assertTrue(refreshed.showSnapshots)
        assertEquals(12, refreshed.status.cooldownSeconds)
        assertEquals(listOf("status", "activity"), refreshed.partialLoad.failedSections)
    }

    private fun manualOnlyCapsJson() = ApiClientFactory.json.encodeToString(
        GateCapabilities.serializer(),
        GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = "series1812",
            liveRelays = true,
            manualRelayRefreshOnly = true
        )
    )

    private fun manualOnlyMeJson() = """
        {
          "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9","connType":"network_tcp","systemFamily":"series1812","capabilities":${manualOnlyCapsJson()}},
          "units":[{"directoryCode":"101","name":"Smith"}],
          "unit":{"directoryCode":"101","name":"Smith","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[],"email":"smith@unit.test"},
          "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
          "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
        }
    """.trimIndent()

    @Test
    fun manualOnlyBuzzTicksDownAfterPauseResumeWithoutStatusOrSseCalls() = runOnMain(mainThread) {
        val statusCalls = AtomicInteger(0)
        val sseCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(200, manualOnlyMeJson())

                request.path == "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json(200, """{"available":true,"cooldownSeconds":99,"liveRelaysSupported":true}""")
                }

                request.path?.startsWith("/api/portal/gates/2145550100/activity") == true ->
                    json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                request.path == "/api/portal/gates/2145550100/buzz" ->
                    json(200, """{"ok":true,"alreadyOpen":false,"cooldownSeconds":3}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val fakeSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                sseCalls.incrementAndGet()
            }
        }
        val clock = AtomicLong(1_000L)
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"1".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = fakeSse,
            cooldownTickMs = 25L,
            clockMs = { clock.get() }
        ).also { activeViewModels += it }

        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setStatusPollingEnabled(true)
        vm.buzz(0, "Main Gate")
        withTimeout(5_000) { vm.status.first { it.cooldownSeconds > 0 } }
        vm.setStatusPollingEnabled(false)
        vm.setStatusPollingEnabled(true)

        val ready = withTimeout(5_000) { vm.status.first { it.cooldownSeconds == 0 } }
        assertEquals(0, ready.cooldownSeconds)
        assertEquals(0, statusCalls.get())
        assertEquals(0, sseCalls.get())
    }

    @Test
    fun manualOnlyCooldownExpiringWhilePausedImmediatelyEnablesBuzz() = runOnMain(mainThread) {
        val statusCalls = AtomicInteger(0)
        val sseCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(200, manualOnlyMeJson())

                request.path == "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json(200, """{"available":true,"cooldownSeconds":99,"liveRelaysSupported":true}""")
                }

                request.path?.startsWith("/api/portal/gates/2145550100/activity") == true ->
                    json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                request.path == "/api/portal/gates/2145550100/buzz" ->
                    json(200, """{"ok":true,"alreadyOpen":false,"cooldownSeconds":5}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val fakeSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                sseCalls.incrementAndGet()
            }
        }
        val clock = AtomicLong(1_000L)
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"2".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = fakeSse,
            cooldownTickMs = 5_000L,
            clockMs = { clock.get() }
        ).also { activeViewModels += it }

        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setStatusPollingEnabled(true)
        vm.buzz(0, "Main Gate")
        withTimeout(5_000) { vm.status.first { it.cooldownSeconds == 5 } }
        vm.setStatusPollingEnabled(false)

        clock.set(7_000L)
        vm.setStatusPollingEnabled(true)
        assertEquals(0, vm.status.value.cooldownSeconds)
        assertEquals(0, statusCalls.get())
        assertEquals(0, sseCalls.get())
    }

    @Test
    fun manualOnlySlowLoadAllDoesNotJumpCooldownBackwards() = runOnMain(mainThread) {
        val statusCalls = AtomicInteger(0)
        val sseCalls = AtomicInteger(0)
        val activityGate = AtomicBoolean(false)
        val actCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(200, manualOnlyMeJson())

                request.path == "/api/portal/gates/2145550100/status" -> {
                    statusCalls.incrementAndGet()
                    json(200, """{"available":true,"cooldownSeconds":99,"liveRelaysSupported":true}""")
                }

                request.path?.startsWith("/api/portal/gates/2145550100/activity") == true -> {
                    if (actCalls.incrementAndGet() >= 2) {
                        val deadline = System.currentTimeMillis() + 3_000L
                        while (!activityGate.get() && System.currentTimeMillis() < deadline) {
                            Thread.sleep(5L)
                        }
                    }
                    json(200, """{"rows":[],"showSnapshots":false}""")
                }

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                request.path == "/api/portal/gates/2145550100/buzz" ->
                    json(200, """{"ok":true,"alreadyOpen":false,"cooldownSeconds":4}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val fakeSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = flow {
                sseCalls.incrementAndGet()
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = ResidentPortalViewModel(
            gatePhone = "2145550100",
            api = api,
            sseClient = fakeSse,
            cooldownTickMs = 20L
        ).also { activeViewModels += it }

        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setStatusPollingEnabled(true)
        vm.buzz(0, "Main Gate")
        withTimeout(5_000) { vm.uiState.first { it.refreshing } }
        val tickedDown = withTimeout(5_000) { vm.status.first { it.cooldownSeconds in 1..2 } }.cooldownSeconds
        activityGate.set(true)
        withTimeout(5_000) { vm.uiState.first { !it.refreshing && it.bannerMessage?.contains("opened") == true } }
        assertTrue(vm.status.value.cooldownSeconds <= tickedDown)
        assertEquals(0, statusCalls.get())
        assertEquals(0, sseCalls.get())
    }

    @Test
    fun rerollCodeHttp429ShowsServerJsonErrorMessage() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(200, manualOnlyMeJson())

                request.path?.startsWith("/api/portal/gates/2145550100/activity") == true ->
                    json(200, """{"rows":[],"showSnapshots":false}""")

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                request.path == "/api/portal/gates/2145550100/reroll-code" ->
                    json(429, """{"error":"Daily code change limit reached."}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = ResidentPortalViewModel(gatePhone = "2145550100", api = api).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.rerollCode()
        val failed = withTimeout(5_000) { vm.uiState.first { !it.rerollBusy && it.error != null } }
        assertEquals("Daily code change limit reached.", failed.error)
    }

    @Test
    fun switchingUnitsClearsStaleActivityRowsWhenNextUnitActivityFails() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> {
                    val code = if (request.path?.contains("code=102") == true) "102" else "101"
                    json(
                        200,
                        """
                        {
                          "gate":{"phoneNumber":"2145550100","siteName":"Oakridge Estates","adminPhone":"2145550199","grantAccessDigit":"9",$portalGateWireFields},
                          "units":[{"directoryCode":"101","name":"Smith"},{"directoryCode":"102","name":"Jones"}],
                          "unit":{"directoryCode":"$code","name":"Unit $code","phone":"2145550177","entryCode":"4821","hidden":false,"cards":[],"email":"u@unit.test"},
                          "portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"pulseSeconds":2,"maxRerollsPerDay":1,"allowRequests":true,"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},
                          "reroll":{"usedToday":0,"maxPerDay":1,"remainingToday":1,"pendingSend":false,"nextScheduledSend":null}
                        }
                        """.trimIndent()
                    )
                }

                request.path == "/api/portal/gates/2145550100/status" ->
                    json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")

                request.path?.startsWith("/api/portal/gates/2145550100/activity") == true -> {
                    if (request.path?.contains("code=102") == true) {
                        json(500, """{"error":"activity down"}""")
                    } else {
                        json(
                            200,
                            """{"rows":[{"ts":1700000000000,"date":"11/22","time":"12:00","eventType":"Portal Open","access":"Admit","source":"portal","txKey":"unitA:1"}],"showSnapshots":true}"""
                        )
                    }
                }

                request.path == "/api/portal/gates/2145550100/requests" -> json(200, """{"requests":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = ResidentPortalViewModel(gatePhone = "2145550100", api = api).also { activeViewModels += it }

        val unitA = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(1, unitA.activity.size)
        assertTrue(unitA.showSnapshots)

        vm.selectUnit("102")
        val unitB = withTimeout(5_000) {
            vm.uiState.first { !it.refreshing && it.selectedUnitCode == "102" && it.me?.unit?.directoryCode == "102" }
        }
        assertTrue(unitB.activity.isEmpty())
        assertFalse(unitB.showSnapshots)
        assertTrue(unitB.partialLoad.isPartial)
    }
}
