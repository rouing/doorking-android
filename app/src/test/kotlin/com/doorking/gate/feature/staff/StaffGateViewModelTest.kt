package com.doorking.gate.feature.staff

import androidx.lifecycle.viewModelScope
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.CloudRecoveryAction
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateEventStream
import com.doorking.gate.core.network.GateFeaturesDto
import com.doorking.gate.core.network.GateStreamEvent
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.JobErrorCode
import com.doorking.gate.core.network.JobSendResult
import com.doorking.gate.core.network.PortalStatusReply
import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.core.network.SendBlockerDto
import com.doorking.gate.core.network.SendBlockerSource
import com.doorking.gate.core.network.SendPreviewDto
import com.doorking.gate.core.network.SseHttpException
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.network.WorkingCopyCacheDto
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.fakes.awaitOnIo
import com.doorking.gate.fakes.runOnMain
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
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
class StaffGateViewModelTest {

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

    private suspend fun StaffGateViewModel.previewAndConfirm(
        forceOverwrite: Boolean = false,
        expectedConflictGeneration: Long? = null
    ) {
        loadSendPreview(
            forceOverwrite = forceOverwrite,
            expectedConflictGeneration = expectedConflictGeneration
        )
        val confirmation = withTimeout(5_000) {
            uiState.first { it.sendConfirmation != null }.sendConfirmation
        }
        confirmSend(requireNotNull(confirmation))
    }

    private fun json(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    private val enabledSeries30Caps = GateCapabilities.EMPTY_RESTRICTED.copy(
        systemFamily = GateSystemFamilies.SERIES30,
        liveRelays = true,
        fullImageSync = true,
        incrementalTransactions = true,
        serverInitiated = true,
        maxRelays = 19,
        writesEnabled = true,
        supportsRelay0 = true
    )

    @Test
    fun loadsStaffGatePreviewsSendAndControlsRelay() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[{"directoryCode":"101","name":"Alice","type":"Resident","entryCode":"4821"}],"cache":{"exists":true,"edited":true,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/2145550100/data") == true -> json(
                    200,
                    """{"transactions":{"updated":"2026-11-22T00:00:00Z","rows":[{"ts":1700000000000,"minute":"20261122-1200","date":"11/22","time":"12:00","eventType":"Entry Code","access":"Admit","name":"Alice","directoryCode":"101","camera":true}],"next":null}}"""
                )

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{"relayLabels":{"0":"Main Gate"}}""")

                request.path == "/api/gates/2145550100/cameras" -> json(
                    200,
                    """{"settings":{"enabled":true,"mode":"video","channels":[{"channel":1,"name":"Entry"}]}}"""
                )

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                request.path == "/api/gates/2145550100/send" && request.method == "GET" -> json(
                    200,
                    """{"changedBlocks":{"names.bin":[1]},"changes":[{"key":"101","label":"101 Alice","change":"changed","fields":[{"field":"Entry code","from":"1234","to":"4821"}]}]}"""
                )

                request.path == "/api/gates/2145550100/relays" && request.method == "PUT" -> json(
                    200,
                    """{"checkedAt":"2026-11-22T12:00:00Z","relays":[{"relay":0,"code":"1","state":"Active"}],"timers":[{"phone":"2145550100","relay":0,"releaseAt":"2026-11-22T12:30:00Z"}]}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = StaffGateViewModel("2145550100", api, storage, pollIntervalMs = 20L).also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(1, loaded.residentsReply?.rows?.size)
        assertEquals(1, loaded.transactions.size)
        assertEquals(1, loaded.visibleTransactions.size)
        assertEquals("Main Gate", loaded.prefs.relayLabels["0"])

        vm.loadSendPreview()
        val previewed = withTimeout(5_000) { vm.uiState.first { it.sendConfirmation != null } }
        assertEquals(1, previewed.sendConfirmation?.preview?.changes?.size)

        vm.toggleRelay(relay = 0, holdOpen = true, holdMinutes = 30)
        val held = withTimeout(5_000) { vm.liveState.first { it.relays.any { r -> r.relay == 0 && r.code == "1" } } }
        assertEquals(1, held.relayTimers.size)
        assertTrue(vm.uiState.value.relays.isEmpty())
    }

    @Test
    fun parsesJobProgressPercentAndSessionCompleteSuccess() {
        val connecting = parseJobProgress(
            JobDto(
                state = "running",
                what = "transactions",
                log = listOf("5:24:07 PM  Request reply: OK", "5:24:07 PM  Processing")
            )
        )
        assertEquals(null, connecting.percent)
        assertFalse(connecting.isComplete)

        val mid = parseJobProgress(
            JobDto(
                state = "running",
                what = "transactions",
                log = listOf("5:24:17 PM  Receive Tran: 10% complete", "5:24:59 PM  Receive Tran: 76% complete")
            )
        )
        assertEquals(76, mid.percent)
        assertEquals("Receive Tran", mid.statusLabel)
        assertFalse(mid.isComplete)

        val runningWithSuccessLog = parseJobProgress(
            JobDto(
                state = "running",
                what = "transactions",
                log = listOf("5:25:10 PM  Receive Tran: 94% complete", "5:25:15 PM  Session Complete: Success")
            )
        )
        assertEquals(94, runningWithSuccessLog.percent)
        assertEquals("Receive Tran", runningWithSuccessLog.statusLabel)
        assertFalse(runningWithSuccessLog.isComplete)

        val runningSendWithPriorSuccess = JobDto(
            state = "running",
            what = "send",
            log = listOf("5:25:10 PM  Read residents: 94% complete", "5:25:15 PM  Session Complete: Success")
        )
        val runningSendInfo = parseJobProgress(runningSendWithPriorSuccess)
        assertEquals(94, runningSendInfo.percent)
        assertFalse(runningSendInfo.isComplete)
        assertEquals(
            "Sending to gate",
            formatJobTitle(
                what = runningSendWithPriorSuccess.what,
                state = runningSendWithPriorSuccess.state,
                sendResult = runningSendWithPriorSuccess.sendResult
            )
        )

        val done = parseJobProgress(
            JobDto(
                state = "done",
                what = "send",
                log = listOf("5:25:10 PM  Write residents: 94% complete")
            )
        )
        assertEquals(100, done.percent)
        assertTrue(done.isComplete)
    }

    @Test
    fun formatsFailedEntryCodeHeadlineWithAttemptedCode() {
        val failedCode = TransactionRowDto(
            ts = 1795542936000L,
            eventType = "Entry Code",
            access = "Deny",
            name = "",
            directoryCode = "",
            number = "9876"
        )
        assertEquals("Entry Code · #9876", formatTransactionHeadline(failedCode))

        val residentEntry = TransactionRowDto(
            ts = 1795542936000L,
            eventType = "Entry Code",
            access = "Admit",
            name = "Alice",
            directoryCode = "101",
            number = "4821"
        )
        assertEquals("Alice · #101", formatTransactionHeadline(residentEntry))
    }

    @Test
    fun hidesMatchingHoldBeginAndHoldEndForPortalOpenOnly() {
        val baseTs = 1795542936000L
        val rows = listOf(
            // Portal Open with matching Hold End + Hold Begin at same time -> hides both Hold rows
            TransactionRowDto(
                ts = baseTs,
                minute = "20261124-1155",
                eventType = "Portal Open",
                access = "Admit",
                name = "Cody",
                directoryCode = "701",
                relay = "Entry",
                source = "portal"
            ),
            TransactionRowDto(
                ts = baseTs - 36_000L,
                minute = "20261124-1155",
                eventType = "Hold End",
                access = "Rels",
                relay = "Entry"
            ),
            TransactionRowDto(
                ts = baseTs - 36_000L,
                minute = "20261124-1155",
                eventType = "Hold Begin",
                access = "Hold",
                relay = "Entry"
            ),
            // Standalone manual 30-min Hold Open -> stays visible
            TransactionRowDto(
                ts = baseTs - 3_600_000L,
                minute = "20261124-1055",
                eventType = "Hold End",
                access = "Rels",
                relay = "Entry"
            ),
            TransactionRowDto(
                ts = baseTs - 5_400_000L,
                minute = "20261124-1025",
                eventType = "Hold Begin",
                access = "Hold",
                relay = "Entry"
            )
        )
        val filtered = hidePortalHoldNoise(rows)
        assertEquals(3, filtered.size)
        assertEquals("Portal Open", filtered[0].eventType)
        assertEquals("Hold End", filtered[1].eventType)
        assertEquals("Hold Begin", filtered[2].eventType)
    }

    @Test
    fun hidesReservedUnit000AndEmptyDirectorySlots() {
        assertFalse(
            isVisibleDirectoryRow(ResidentRowDto(directoryCode = "000", name = "", type = "Resident", hidden = true))
        )
        assertFalse(isVisibleDirectoryRow(ResidentRowDto(directoryCode = "000", name = "System", type = "Resident")))
        assertFalse(
            isVisibleDirectoryRow(
                ResidentRowDto(directoryCode = "102", name = "", phone = "", entryCode = "", cards = emptyList())
            )
        )
        assertTrue(isVisibleDirectoryRow(ResidentRowDto(directoryCode = "101", name = "Alice", type = "Resident")))
        assertTrue(isVisibleDirectoryRow(ResidentRowDto(directoryCode = "020", name = "", cards = listOf("19917"))))
    }

    @Test
    fun jobPollingPausesWhenInactiveAndCapsConsecutiveErrors() = runOnMain(mainThread) {
        val jobCalls = AtomicInteger(0)
        val failJobs = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/2145550100/data") == true -> json(
                    200,
                    """{"transactions":{"updated":"2026-11-22T00:00:00Z","rows":[],"next":null}}"""
                )

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                request.path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":null}""")

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> {
                    jobCalls.incrementAndGet()
                    if (failJobs.get() > 0) {
                        json(500, """{"error":"server error"}""")
                    } else {
                        json(200, """{"state":"running","what":"residents","log":["Working…"]}""")
                    }
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = StaffGateViewModel("2145550100", api, storage, pollIntervalMs = 15L, snapPollIntervalMs = 15L).also {
            activeViewModels +=
                it
        }
        vm.setActive(true)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        withTimeout(5_000) { vm.liveState.first { it.job?.state == "running" } }

        vm.setActive(false)
        val countWhenPaused = jobCalls.get()
        delay(80L)
        assertTrue(jobCalls.get() <= countWhenPaused + 1)

        failJobs.set(1)
        vm.setActive(true)
        val errored = withTimeout(5_000) { vm.uiState.first { it.error != null } }
        val errMsg = checkNotNull(errored.error) { "Expected error message" }
        assertTrue(errMsg.contains("Lost connection"))
    }

    @Test
    fun throttlesIdleResumeJobRefreshToMinimumInterval() = runOnMain(mainThread) {
        val jobCalls = AtomicInteger(0)
        val snapCalls = AtomicInteger(0)
        var nowMs = 10_000L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/2145550100/data") == true -> json(
                    200,
                    """{"transactions":{"updated":"2026-11-22T00:00:00Z","rows":[],"next":null}}"""
                )

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                request.path == "/api/gates/2145550100/cameras" -> json(
                    200,
                    """{"settings":{"enabled":true,"mode":"video","channels":[]}}"""
                )

                request.path == "/api/gates/2145550100/snapshots" -> {
                    snapCalls.incrementAndGet()
                    json(200, """{"snapshots":{}}""")
                }

                request.path == "/api/gates/2145550100/job" -> {
                    jobCalls.incrementAndGet()
                    json(200, """{"state":"idle","log":[]}""")
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"6".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            resumeRefreshMinIntervalMs = 15_000L,
            clockMs = { nowMs }
        ).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        val jobsAfterLoad = jobCalls.get()
        val snapsAfterLoad = snapCalls.get()

        // Resuming within 15s while idle must be throttled.
        vm.setActive(false)
        nowMs += 5_000L
        vm.setActive(true)
        delay(80L)
        assertEquals(jobsAfterLoad, jobCalls.get())
        assertEquals(snapsAfterLoad, snapCalls.get())

        // Resuming once >= 15s has elapsed refreshes /job and /snapshots once.
        vm.setActive(false)
        nowMs += 10_000L
        vm.setActive(true)
        withTimeout(5_000) {
            while (jobCalls.get() <= jobsAfterLoad || snapCalls.get() <= snapsAfterLoad) delay(10L)
        }
        assertEquals(jobsAfterLoad + 1, jobCalls.get())
        assertEquals(snapsAfterLoad + 1, snapCalls.get())

        // Another quick pause/resume resets the 15s throttle window.
        vm.setActive(false)
        nowMs += 2_000L
        vm.setActive(true)
        delay(80L)
        assertEquals(jobsAfterLoad + 1, jobCalls.get())
        assertEquals(snapsAfterLoad + 1, snapCalls.get())
    }

    @Test
    fun precomputesVisibleTransactionsOnLoadAndPagination() = runOnMain(mainThread) {
        val baseTs = 1795542936000L
        val olderTs = baseTs - 300_000L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path == "/api/gates/2145550100/data" -> json(
                    200,
                    """
                    {
                      "transactions":{
                        "updated":"2026-11-24T12:00:00Z",
                        "rows":[
                          {"ts":$baseTs,"minute":"20261124-1155","date":"11/24","time":"11:55","eventType":"Portal Open","access":"Admit","name":"Cody","directoryCode":"701","relay":"Entry","source":"portal"},
                          {"ts":${baseTs - 20_000L},"minute":"20261124-1155","date":"11/24","time":"11:55","eventType":"Hold End","access":"Rels","relay":"Entry"},
                          {"ts":${baseTs - 20_000L},"minute":"20261124-1155","date":"11/24","time":"11:55","eventType":"Hold Begin","access":"Hold","relay":"Entry"},
                          {"ts":${baseTs - 60_000L},"minute":"20261124-1154","date":"11/24","time":"11:54","eventType":"Entry Code","access":"Admit","name":"Alice","directoryCode":"101"}
                        ],
                        "next":$olderTs
                      }
                    }
                    """.trimIndent()
                )

                request.path?.startsWith("/api/gates/2145550100/data?before=") == true -> json(
                    200,
                    """
                    {
                      "transactions":{
                        "updated":"2026-11-24T12:00:00Z",
                        "rows":[
                          {"ts":$olderTs,"minute":"20261124-1150","date":"11/24","time":"11:50","eventType":"Portal Open","access":"Admit","name":"Bob","directoryCode":"202","relay":"Entry","source":"portal"},
                          {"ts":${olderTs - 15_000L},"minute":"20261124-1150","date":"11/24","time":"11:50","eventType":"Hold End","access":"Rels","relay":"Entry"},
                          {"ts":${olderTs - 15_000L},"minute":"20261124-1150","date":"11/24","time":"11:50","eventType":"Hold Begin","access":"Hold","relay":"Entry"}
                        ],
                        "next":null
                      }
                    }
                    """.trimIndent()
                )

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                request.path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":null}""")

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = StaffGateViewModel("2145550100", api, storage).also { activeViewModels += it }
        val loaded = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(4, loaded.transactions.size)
        assertEquals(2, loaded.visibleTransactions.size)

        vm.loadOlderTransactions()
        val paginated = withTimeout(5_000) { vm.uiState.first { it.txNextBefore == null && !it.loadingOlderTx } }
        assertEquals(7, paginated.transactions.size)
        assertEquals(3, paginated.visibleTransactions.size)
    }

    @Test
    fun sseStreamsJobProgressTriggersReloadOnDoneAndCancelsWhenInactive() = runOnMain(mainThread) {
        val residentsCalls = AtomicInteger(0)
        val jobCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> {
                    residentsCalls.incrementAndGet()
                    json(
                        200,
                        """{"rows":[{"directoryCode":"101","name":"Alice","type":"Resident"}],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                    )
                }

                request.path?.startsWith("/api/gates/2145550100/data") == true -> json(
                    200,
                    """{"transactions":{"updated":"2026-11-24T12:00:00Z","rows":[],"next":null}}"""
                )

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                request.path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":null}""")

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> {
                    jobCalls.incrementAndGet()
                    json(200, """{"state":"idle","log":[]}""")
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sseFlow = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 8)
        val sseSubscribed = AtomicBoolean(false)
        val sseCancelled = AtomicBoolean(false)
        val fakeSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseFlow
                .onStart { sseSubscribed.set(true) }
                .onCompletion { sseCancelled.set(true) }

            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            sseClient = fakeSse,
            pollIntervalMs = 20L,
            sseReconnectBaseMs = 50L
        ).also { activeViewModels += it }

        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        // SSE must NOT open eagerly in init before setActive(true).
        delay(50L)
        assertFalse(sseSubscribed.get())

        vm.setActive(true)
        withTimeout(5_000) {
            while (!sseSubscribed.get()) delay(10L)
        }
        assertEquals(1, residentsCalls.get())
        assertEquals(1, jobCalls.get())

        // Emit running job update via SSE -> liveState.job updates immediately without polling /job or churning uiState.
        sseFlow.tryEmit(
            GateStreamEvent.JobUpdate(
                JobDto(state = "running", what = "residents", log = listOf("Receive: 55% complete"))
            )
        )
        val running = withTimeout(5_000) { vm.liveState.first { it.job?.state == "running" } }
        assertEquals("Receive: 55% complete", running.job?.log?.lastOrNull())
        assertEquals(null, vm.uiState.value.job)
        delay(80L)
        assertEquals(1, jobCalls.get())

        // Transition running -> done via SSE -> triggers loadAll(initial = false).
        sseFlow.tryEmit(
            GateStreamEvent.JobUpdate(
                JobDto(state = "done", what = "residents", log = listOf("Session Complete: Success"))
            )
        )
        withTimeout(5_000) {
            while (residentsCalls.get() < 2) delay(10L)
        }
        assertEquals(2, residentsCalls.get())

        // setActive(false) cancels SSE immediately.
        vm.setActive(false)
        withTimeout(5_000) {
            while (!sseCancelled.get()) delay(10L)
        }
        assertTrue(sseCancelled.get())
    }

    @Test
    fun sseDisconnectFallsBackToJobPollingDuringRunningJob() = runOnMain(mainThread) {
        val jobCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/2145550100/data") == true -> json(
                    200,
                    """{"transactions":{"updated":"2026-11-24T12:00:00Z","rows":[],"next":null}}"""
                )

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                request.path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":null}""")

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> {
                    val n = jobCalls.incrementAndGet()
                    if (n <= 2) {
                        json(200, """{"state":"running","what":"residents","log":["Working…"]}""")
                    } else {
                        json(200, """{"state":"done","what":"residents","log":["Session Complete: Success"]}""")
                    }
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val failingSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = flow {
                throw IOException("SSE down")
            }

            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            sseClient = failingSse,
            pollIntervalMs = 20L,
            sseReconnectBaseMs = 5_000L
        ).also { activeViewModels += it }
        vm.setActive(true)

        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        val completed = withTimeout(5_000) { vm.liveState.first { it.job?.state == "done" } }
        assertEquals("done", completed.job?.state)
        assertTrue(jobCalls.get() >= 3)
    }

    @Test
    fun sseStopsImmediatelyOn404AndRetriesAfterMoreThanFiveErrors() = runOnMain(mainThread) {
        val jobCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/2145550100/data") == true -> json(
                    200,
                    """{"transactions":{"updated":"2026-11-24T12:00:00Z","rows":[],"next":null}}"""
                )

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                request.path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":null}""")

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> {
                    val n = jobCalls.incrementAndGet()
                    if (n <= 2) {
                        json(200, """{"state":"running","what":"residents","log":["Working…"]}""")
                    } else {
                        json(200, """{"state":"done","what":"residents","log":["Session Complete: Success"]}""")
                    }
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sse404Attempts = AtomicInteger(0)
        val sse404 = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = flow {
                sse404Attempts.incrementAndGet()
                throw SseHttpException(404, "SSE failed (HTTP 404)")
            }

            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"a".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )

        val vm404 = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            sseClient = sse404,
            pollIntervalMs = 15L,
            sseReconnectBaseMs = 10L
        ).also { activeViewModels += it }
        withTimeout(5_000) { vm404.uiState.first { !it.loading } }
        vm404.setActive(true)

        val done = withTimeout(5_000) { vm404.liveState.first { it.job?.state == "done" } }
        assertEquals("done", done.job?.state)
        delay(80L)
        assertEquals(1, sse404Attempts.get())

        // Transient disconnects (> 5) keep retrying at capped backoff while active.
        val fastAttempts = AtomicInteger(0)
        val fastClosingSse = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = flow {
                fastAttempts.incrementAndGet()
                if (fastAttempts.get() <= 6) throw IOException("transient #$fastAttempts")
            }

            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val vmFast = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            sseClient = fastClosingSse,
            pollIntervalMs = 20L,
            sseReconnectBaseMs = 5L,
            clockMs = { 1_000L }
        ).also { activeViewModels += it }
        withTimeout(5_000) { vmFast.uiState.first { !it.loading } }
        vmFast.setActive(true)
        withTimeout(5_000) {
            while (fastAttempts.get() < 7) delay(10L)
        }
        assertTrue(fastAttempts.get() >= 7)
    }

    @Test
    fun hidePortalHoldNoiseIndexesBucketBoundariesMinuteFallbackAndLargeLists() {
        val boundaryTs = 90_000L * 20_000_000L
        val boundaryRows = listOf(
            // Crosses 90s bucket boundary: portal at exact multiple, Hold Begin in bucket-1, Hold End in bucket
            TransactionRowDto(
                ts = boundaryTs,
                minute = "20261124-1200",
                eventType = "Portal Open",
                access = "Admit",
                relay = "Entry",
                source = "portal"
            ),
            TransactionRowDto(
                ts = boundaryTs - 1_000L,
                minute = "20261124-1159",
                eventType = "Hold Begin",
                access = "Hold",
                relay = "Entry"
            ),
            TransactionRowDto(
                ts = boundaryTs + 1_000L,
                minute = "20261124-1200",
                eventType = "Hold End",
                access = "Rels",
                relay = "Entry"
            ),
            // Minute-only fallback (ts == 0)
            TransactionRowDto(
                ts = 0L,
                minute = "20261124-1205",
                eventType = "Portal Open",
                access = "Admit",
                relay = "Exit",
                source = "portal"
            ),
            TransactionRowDto(
                ts = 0L,
                minute = "20261124-1205",
                eventType = "Hold Begin",
                access = "Hold",
                relay = "Exit"
            ),
            TransactionRowDto(
                ts = 0L,
                minute = "20261124-1205",
                eventType = "Hold End",
                access = "Rels",
                relay = "Exit"
            ),
            // Mismatched relay stays visible
            TransactionRowDto(
                ts = boundaryTs,
                minute = "20261124-1200",
                eventType = "Hold Begin",
                access = "Hold",
                relay = "Exit"
            ),
            TransactionRowDto(
                ts = boundaryTs + 1_000L,
                minute = "20261124-1200",
                eventType = "Hold End",
                access = "Rels",
                relay = "Exit"
            )
        )
        val filteredBoundary = hidePortalHoldNoise(boundaryRows)
        assertEquals(4, filteredBoundary.size)
        assertEquals("Portal Open", filteredBoundary[0].eventType)
        assertEquals("Portal Open", filteredBoundary[1].eventType)
        assertEquals("Exit", filteredBoundary[2].relay)
        assertEquals("Exit", filteredBoundary[3].relay)

        // Large list (3,000 rows: 1,000 portal opens + 2,000 matching hold rows)
        val large = ArrayList<TransactionRowDto>(3_000)
        for (i in 0 until 1_000) {
            val t = boundaryTs + i * 300_000L
            large.add(
                TransactionRowDto(
                    ts = t,
                    minute = "m$i",
                    eventType = "Portal Open",
                    access = "Admit",
                    relay = "Entry",
                    source = "portal"
                )
            )
            large.add(
                TransactionRowDto(
                    ts = t - 10_000L,
                    minute = "m$i",
                    eventType = "Hold Begin",
                    access = "Hold",
                    relay = "Entry"
                )
            )
            large.add(
                TransactionRowDto(
                    ts = t - 5_000L,
                    minute = "m$i",
                    eventType = "Hold End",
                    access = "Rels",
                    relay = "Entry"
                )
            )
        }
        val filteredLarge = hidePortalHoldNoise(large)
        assertEquals(1_000, filteredLarge.size)
        assertTrue(filteredLarge.all { it.eventType == "Portal Open" })
    }

    @Test
    fun skipsLiveRelayCallsWhenGateHasNoLiveRelays() = runOnMain(mainThread) {
        val relayHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/gates/2145550100/relays") == true -> {
                    relayHits.incrementAndGet()
                    json(409, """{"error":"Live relays are not available for this connection type."}""")
                }

                request.path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, pollIntervalMs = 20L).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setGateCapabilities(
            GateConnTypes.IM_SERVER_MODEM,
            GateCapabilities.EMPTY_RESTRICTED.copy(liveRelays = false)
        )

        vm.refreshRelays()
        vm.cancelRelayTimer(0)
        vm.toggleRelay(relay = 0, holdOpen = false, holdMinutes = 0)

        assertEquals(GateConnTypes.LIVE_RELAYS_UNAVAILABLE_MESSAGE, vm.uiState.value.error)
        assertEquals(GateConnTypes.IM_SERVER_MODEM, vm.uiState.value.connType)
        assertFalse(vm.uiState.value.capabilities.liveRelays)
        delay(200)
        assertEquals(0, relayHits.get())
        assertTrue(vm.liveState.value.relays.isEmpty())
    }

    @Test
    fun failedOutOfBandJobExposesBlockingConflictState() = runOnMain(mainThread) {
        val errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND.name
        val jobJson = """{"state":"failed","what":"send","error":"Board changed outside app.",""" +
            """"errorCode":"$errorCode","log":["Checking board signature..."]}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/job" -> json(200, jobJson)
                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, pollIntervalMs = 20L).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        val job = vm.liveState.value.job
        val info = parseJobProgress(checkNotNull(job) { "Expected job payload" })
        assertTrue(info.isOutOfBandConflict)
        assertEquals("Board changed outside app.", info.statusLabel)
        assertFalse(info.isComplete)
    }

    @Test
    fun startSendSendsForceOverwriteOnlyWhenRequested(): Unit = runOnMain(mainThread) {
        val sendBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 16)
        val conflictJson = AtomicReference(
            """{"state":"failed","what":"send","errorCode":"BOARD_CHANGED_OUT_OF_BAND","error":"Changed outside app","startedAt":"2026-12-20T00:00:00Z","log":[]}"""
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/send" && request.method == "GET" -> {
                    val hash = if (sendBodies.isEmpty()) "a".repeat(64) else "b".repeat(64)
                    json(200, """{"diffHash":"$hash","changes":[],"sendBlockers":[]}""")
                }

                request.path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                    sendBodies += request.body.readUtf8()
                    json(202, """{"ok":true}""")
                }

                request.path == "/api/gates/2145550100/job" -> json(200, conflictJson.get())

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sseClient = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, sseClient = sseClient, pollIntervalMs = 20L)
            .also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
        vm.setActive(true)
        withTimeout(5_000) { sseEvents.subscriptionCount.first { it > 0 } }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        // Preview-confirmed send enters the dialog awaiting-replacement lifecycle and omits forceOverwrite.
        val testHash = "a".repeat(64)
        vm.previewAndConfirm()
        withTimeout(5_000) { vm.liveState.first { !it.jobActionBusy && it.jobAwaitingReplacement } }
        assertEquals(1, sendBodies.size)
        assertTrue("Default send should confirm", sendBodies[0].contains(""""confirm":true"""))
        assertTrue(
            "Default send must include expectedDiffHash",
            sendBodies[0].contains(""""expectedDiffHash":"$testHash"""")
        )
        assertFalse("Default send must omit forceOverwrite", sendBodies[0].contains("forceOverwrite"))

        // A new out-of-band conflict arrives -> keyed sendForceOverwrite dispatches forceOverwrite:true.
        conflictJson.set(
            """{"state":"failed","what":"send","errorCode":"BOARD_CHANGED_OUT_OF_BAND","error":"Changed outside app","startedAt":"2026-12-20T00:01:00Z","log":[]}"""
        )
        sseEvents.emit(
            GateStreamEvent.JobUpdate(
                JobDto(
                    state = "failed",
                    what = "send",
                    errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND,
                    error = "Changed outside app",
                    startedAt = "2026-12-20T00:01:00Z",
                    log = emptyList()
                )
            )
        )
        withTimeout(5_000) {
            vm.liveState.first { !it.jobAwaitingReplacement && it.job?.startedAt == "2026-12-20T00:01:00Z" }
        }
        withTimeout(5_000) { vm.uiState.first { !it.refreshing } }
        val conflictGen = requireNotNull(vm.liveState.value.jobConflictGeneration)
        val overwriteHash = "b".repeat(64)
        vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = conflictGen)
        withTimeout(5_000) { while (sendBodies.size < 2) delay(15) }
        assertTrue("Overwrite send should confirm", sendBodies[1].contains(""""confirm":true"""))
        assertTrue(
            "Overwrite send must include expectedDiffHash",
            sendBodies[1].contains(""""expectedDiffHash":"$overwriteHash"""")
        )
        assertTrue(
            "Overwrite send must include forceOverwrite:true",
            sendBodies[1].contains(""""forceOverwrite":true""")
        )
    }

    @Test
    fun refreshRelaysSkipsGetWhenDisabledByFamilyOrBoardRevision() = runOnMain(mainThread) {
        val relayHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/api/gates/2145550100/relays") == true -> {
                    relayHits.incrementAndGet()
                    json(200, """{"checkedAt":"2026-12-20T00:00:00Z","relays":[],"timers":[]}""")
                }

                request.path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"4".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, pollIntervalMs = 20L).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        val series4eCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES4E,
            liveRelays = false,
            liveRelaysReason = "family"
        )
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, series4eCaps, boardRevision = "G")
        vm.refreshRelays()
        vm.toggleRelay(relay = 0, holdOpen = true, holdMinutes = 15)
        assertEquals(
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.DKS_CELLULAR, series4eCaps, "G"),
            vm.uiState.value.error
        )

        val revCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            liveRelays = false,
            liveRelaysReason = "boardRevision"
        )
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, revCaps, boardRevision = "A")
        vm.refreshRelays()
        vm.toggleRelay(relay = 0, holdOpen = true, holdMinutes = 15)
        assertEquals("A", vm.uiState.value.boardRevision)
        assertEquals(
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.DKS_CELLULAR, revCaps, "A"),
            vm.uiState.value.error
        )
        val errMsg = checkNotNull(vm.uiState.value.error) { "Expected board revision A error" }
        assertTrue(errMsg.contains("board revision A"))

        delay(200)
        assertEquals(0, relayHits.get())
    }

    @Test
    fun series1812RelayRenameReadsSettingsSendsExpectedRevisionAndReloadsOn409() = runOnMain(mainThread) {
        val saveBodies = mutableListOf<String>()
        var settingsReads = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/settings" && request.method == "GET" -> {
                    settingsReads += 1
                    if (settingsReads == 1) {
                        json(
                            200,
                            """{"revision":"set-r1","fields":[{"key":"relay0Name","group":"Relays","name":"Relay 0 Name","offset":0,"size":15,"value":"Main","gate":"Main","editable":true}]}"""
                        )
                    } else {
                        json(
                            200,
                            """{"revision":"set-r2","fields":[{"key":"relay0Name","group":"Relays","name":"Relay 0 Name","offset":0,"size":15,"value":"East","gate":"East","editable":true}]}"""
                        )
                    }
                }

                request.path == "/api/gates/2145550100/settings" && request.method == "PUT" -> {
                    saveBodies += request.body.readUtf8()
                    json(409, """{"error":"Changed elsewhere","code":"SETTINGS_CHANGED"}""")
                }

                else -> json(200, """{"ok":true}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, pollIntervalMs = 20L).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setGateCapabilities(
            GateConnTypes.DKS_CELLULAR,
            GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES1812)
        )
        vm.prepareRelayRename(0)
        withTimeout(5_000) { vm.uiState.first { it.relayRenameBase?.revision == "set-r1" } }
        assertEquals("Main", vm.uiState.value.relayRenameBase?.label)

        vm.updateRelayLabel(0, "North")
        withTimeout(5_000) { vm.uiState.first { !it.relayRenameSaving && it.error != null } }

        assertEquals(1, saveBodies.size)
        assertTrue(saveBodies[0].contains(""""expectedRevision":"set-r1""""))
        assertTrue(saveBodies[0].contains(""""relay0Name":"North""""))
        assertNull(vm.uiState.value.relayRenameBase)
        assertNull(vm.uiState.value.relayRenameEditing)
        assertEquals("East", vm.uiState.value.prefs.relayLabels["0"])
        assertTrue(vm.uiState.value.error.orEmpty().contains("Another admin changed"))
    }

    @Test
    fun parseCardInputTokensAcceptsZeroThrough65405AndRejects65406() {
        assertEquals(listOf("00000"), parseCardInputTokens("0"))
        assertEquals(listOf("00000"), parseCardInputTokens("0000"))
        assertEquals(listOf("00000"), parseCardInputTokens("00000"))
        assertEquals(listOf("00042"), parseCardInputTokens("42"))
        assertEquals(listOf("65405"), parseCardInputTokens("65405"))
        assertTrue(parseCardInputTokens("65406").isEmpty())
        assertEquals(
            listOf("00000", "00100", "65405"),
            parseCardInputTokens("0, 100 65405 65406 65407")
        )
    }

    @Test
    fun jobDialogActionErrorsStayScopedAndNeverLockButtons() = runOnMain(mainThread) {
        val sendHits = AtomicInteger(0)
        val conflictJson =
            """{"state":"failed","what":"send","errorCode":"BOARD_CHANGED_OUT_OF_BAND","error":"Board changed","startedAt":"2026-12-20T00:00:00Z","log":[]}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/send" && request.method == "GET" ->
                    json(200, """{"diffHash":"${"c".repeat(64)}","changes":[],"sendBlockers":[]}""")

                request.path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                    sendHits.incrementAndGet()
                    json(409, """{"error":"Another job is running"}""")
                }

                request.path == "/api/gates/2145550100/job" -> json(200, conflictJson)

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, pollIntervalMs = 20L).also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        val conflictKey = requireNotNull(vm.liveState.value.jobConflictGeneration)

        // Repeated identical async 409 errors must clear jobActionBusy and never leave dialog buttons stuck.
        vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = conflictKey)
        withTimeout(5_000) { vm.liveState.first { !it.jobActionBusy && it.jobActionError == "Another job is running" } }
        assertFalse(vm.liveState.value.jobAwaitingReplacement)
        assertEquals(1, sendHits.get())
        assertEquals("Another job is running", vm.uiState.value.error)
        assertEquals("Another job is running", vm.uiState.value.bannerMessage)

        vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = conflictKey)
        withTimeout(5_000) { while (sendHits.get() < 2) delay(15) }
        withTimeout(5_000) { vm.liveState.first { !it.jobActionBusy && it.jobActionError == "Another job is running" } }
        assertFalse(vm.liveState.value.jobActionBusy)
        assertFalse(vm.liveState.value.jobAwaitingReplacement)

        vm.clearJobActionError()
        assertNull(vm.liveState.value.jobActionError)

        // Synchronous guard error on repeated taps also stays scoped and leaves jobActionBusy false.
        vm.setGateCapabilities(
            connType = GateConnTypes.DKS_CELLULAR,
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES1812,
                serverInitiated = true,
                writesEnabled = false
            )
        )
        vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = conflictKey)
        assertFalse(vm.liveState.value.jobActionBusy)
        assertFalse(vm.liveState.value.jobAwaitingReplacement)
        assertEquals(WRITES_DISABLED_1812_NOTICE, vm.liveState.value.jobActionError)
        vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = conflictKey)
        assertFalse(vm.liveState.value.jobActionBusy)
        assertEquals(WRITES_DISABLED_1812_NOTICE, vm.liveState.value.jobActionError)
    }

    @Test
    fun sendForceOverwriteDispatchesOnlyWhenConflictKeyMatchesCurrentJob() = runOnMain(mainThread) {
        val sendBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 16)
        val initialConflict =
            """{"state":"failed","what":"send","errorCode":"BOARD_CHANGED_OUT_OF_BAND","error":"Changed outside app","log":["stamp mismatch"]}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/send" && request.method == "GET" ->
                    json(200, """{"diffHash":"${"e".repeat(64)}","changes":[],"sendBlockers":[]}""")

                request.path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                    sendBodies += request.body.readUtf8()
                    json(202, """{"ok":true}""")
                }

                request.path == "/api/gates/2145550100/job" -> json(200, initialConflict)

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sseClient = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"6".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, sseClient = sseClient, pollIntervalMs = 20L)
            .also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
        vm.setActive(true)
        withTimeout(5_000) { sseEvents.subscriptionCount.first { it > 0 } }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        val firstKey = requireNotNull(vm.liveState.value.jobConflictGeneration)

        // Replaced by a running pull -> stale conflict key must NOT dispatch.
        val runningPull = JobDto(state = "running", what = "residents")
        sseEvents.emit(GateStreamEvent.JobUpdate(runningPull))
        withTimeout(5_000) { vm.liveState.first { it.job?.state == "running" } }
        vm.confirmSend(
            SendConfirmation(
                preview = SendPreviewDto(diffHash = "d".repeat(64)),
                forceOverwrite = true,
                expectedConflictGeneration = firstKey
            )
        )
        assertEquals(0, sendBodies.size)
        assertEquals(StaffGateViewModel.STALE_CONFLICT_MESSAGE, vm.liveState.value.jobActionError)

        // Replaced by a completed pull -> stale conflict key must NOT dispatch.
        sseEvents.emit(GateStreamEvent.JobUpdate(JobDto(state = "done", what = "residents")))
        withTimeout(5_000) { vm.liveState.first { it.job?.state == "done" } }
        vm.confirmSend(
            SendConfirmation(
                preview = SendPreviewDto(diffHash = "d".repeat(64)),
                forceOverwrite = true,
                expectedConflictGeneration = firstKey
            )
        )
        assertEquals(0, sendBodies.size)
        assertEquals(StaffGateViewModel.STALE_CONFLICT_MESSAGE, vm.liveState.value.jobActionError)

        // Distinct out-of-band conflict with null timestamps after intermediate snapshots -> new key required.
        val secondConflict = JobDto(
            state = "failed",
            what = "send",
            errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND,
            error = "Changed outside app",
            log = listOf("stamp mismatch")
        )
        sseEvents.emit(GateStreamEvent.JobUpdate(secondConflict))
        withTimeout(5_000) { vm.liveState.first { it.job?.state == "failed" && it.jobConflictGeneration != null } }
        val secondKey = requireNotNull(vm.liveState.value.jobConflictGeneration)
        assertTrue("Distinct conflict must get a new generation even with null timestamps", firstKey != secondKey)

        vm.confirmSend(
            SendConfirmation(
                preview = SendPreviewDto(diffHash = "d".repeat(64)),
                forceOverwrite = true,
                expectedConflictGeneration = firstKey
            )
        )
        assertEquals(0, sendBodies.size)
        assertEquals(StaffGateViewModel.STALE_CONFLICT_MESSAGE, vm.liveState.value.jobActionError)

        // Matching current conflict dispatches forceOverwrite: true.
        vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = secondKey)
        withTimeout(5_000) { while (sendBodies.isEmpty()) delay(15) }
        assertEquals(1, sendBodies.size)
        assertTrue(sendBodies[0].contains(""""forceOverwrite":true"""))
    }

    @Test
    fun jobDialogRecoveryStaysDisabledAfter202UntilReplacementSnapshotArrives(): Unit = runOnMain(mainThread) {
        val pullHits = AtomicInteger(0)
        val sendHits = AtomicInteger(0)
        val conflictJob = JobDto(
            state = "failed",
            what = "send",
            errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND,
            error = "Changed outside app",
            startedAt = "2026-12-20T00:00:00Z",
            log = listOf("mismatch")
        )
        val conflictJson =
            """{"state":"failed","what":"send","errorCode":"BOARD_CHANGED_OUT_OF_BAND","error":"Changed outside app","startedAt":"2026-12-20T00:00:00Z","log":["mismatch"]}"""
        val currentJobJson = AtomicReference(conflictJson)
        val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 16)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/pull" && request.method == "POST" -> {
                    pullHits.incrementAndGet()
                    json(202, """{"ok":true}""")
                }

                request.path == "/api/gates/2145550100/send" && request.method == "GET" ->
                    json(200, """{"diffHash":"${"c".repeat(64)}","changes":[],"sendBlockers":[]}""")

                request.path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                    sendHits.incrementAndGet()
                    json(202, """{"ok":true}""")
                }

                request.path == "/api/gates/2145550100/job" -> json(200, currentJobJson.get())

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sseClient = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, sseClient = sseClient, pollIntervalMs = 20L)
            .also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
        vm.setActive(true)
        withTimeout(5_000) { sseEvents.subscriptionCount.first { it > 0 } }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        val conflictKey = requireNotNull(vm.liveState.value.jobConflictGeneration)

        // Accepted 202 pull awaits a replacement snapshot.
        vm.startPull("residents", fromJobDialog = true)
        withTimeout(5_000) { vm.liveState.first { !it.jobActionBusy && it.jobAwaitingReplacement } }
        assertEquals(1, pullHits.get())

        // Repeated identical stale snapshots via SSE replay and explicit refresh must NOT unlock recovery.
        sseEvents.emit(GateStreamEvent.JobUpdate(conflictJob))
        vm.refreshJob()
        delay(80)
        assertTrue(vm.liveState.value.jobAwaitingReplacement)

        // Duplicate recovery starts while awaiting replacement are ignored.
        vm.startPull("residents", fromJobDialog = true)
        vm.confirmSend(
            SendConfirmation(
                preview = SendPreviewDto(diffHash = "c".repeat(64)),
                forceOverwrite = true,
                expectedConflictGeneration = conflictKey
            )
        )
        delay(50)
        assertEquals(1, pullHits.get())
        assertEquals(0, sendHits.get())

        // Replacement snapshot arrives -> unlocks awaiting state.
        val replacementJson = """{"state":"running","what":"residents",""" +
            """"startedAt":"2026-12-20T00:01:00Z","log":["starting"]}"""
        currentJobJson.set(replacementJson)
        sseEvents.emit(
            GateStreamEvent.JobUpdate(
                JobDto(
                    state = "running",
                    what = "residents",
                    startedAt = "2026-12-20T00:01:00Z",
                    log = listOf("starting")
                )
            )
        )
        withTimeout(5_000) { vm.liveState.first { !it.jobAwaitingReplacement && it.job?.state == "running" } }
    }

    @Test
    fun sseReplacementBeforeHttp202DoesNotReArmAwaitingLock() = runOnMain(mainThread) {
        val sendStarted = CountDownLatch(1)
        val allowSendResponse = CountDownLatch(1)
        val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 16)
        val conflictJson =
            """{"state":"failed","what":"send","errorCode":"BOARD_CHANGED_OUT_OF_BAND","error":"Changed outside app","startedAt":"2026-12-20T00:00:00Z","log":[]}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/send" && request.method == "GET" ->
                    json(200, """{"diffHash":"${"c".repeat(64)}","changes":[],"sendBlockers":[]}""")

                request.path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                    sendStarted.countDown()
                    allowSendResponse.await(5, TimeUnit.SECONDS)
                    json(202, """{"ok":true}""")
                }

                request.path == "/api/gates/2145550100/job" -> json(200, conflictJson)

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val sseClient = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, sseClient = sseClient, pollIntervalMs = 20L)
            .also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
        vm.setActive(true)
        withTimeout(5_000) { sseEvents.subscriptionCount.first { it > 0 } }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        val conflictKey = requireNotNull(vm.liveState.value.jobConflictGeneration)

        try {
            vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = conflictKey)
            assertTrue(awaitOnIo { sendStarted.await(5, TimeUnit.SECONDS) })
            assertTrue(vm.liveState.value.jobActionBusy)

            // SSE delivers replacement job before the POST /send 202 response returns.
            sseEvents.emit(
                GateStreamEvent.JobUpdate(
                    JobDto(state = "running", what = "send", startedAt = "2026-12-20T00:00:05Z")
                )
            )
            withTimeout(5_000) { vm.liveState.first { it.job?.state == "running" } }

            // Now HTTP 202 completes — must clear jobActionBusy WITHOUT re-arming jobAwaitingReplacement.
            allowSendResponse.countDown()
            withTimeout(5_000) { vm.liveState.first { !it.jobActionBusy } }
            assertFalse(vm.liveState.value.jobAwaitingReplacement)
            assertEquals("running", vm.liveState.value.job?.state)
        } finally {
            allowSendResponse.countDown()
        }
    }

    @Test
    fun refreshFailureWhileAwaitingReplacementSurfacesErrorWithoutUnlockingStaleOverwrite(): Unit =
        runOnMain(mainThread) {
            val sendHits = AtomicInteger(0)
            val conflictJson =
                """{"state":"failed","what":"send","errorCode":"BOARD_CHANGED_OUT_OF_BAND","error":"Changed outside app","startedAt":"2026-12-20T00:00:00Z","log":[]}"""
            val jobReply = AtomicReference(200 to conflictJson)
            val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 16)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/gates/2145550100/send" && request.method == "GET" ->
                        json(200, """{"diffHash":"${"c".repeat(64)}","changes":[],"sendBlockers":[]}""")

                    request.path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                        sendHits.incrementAndGet()
                        json(202, """{"ok":true}""")
                    }

                    request.path == "/api/gates/2145550100/job" -> {
                        val (code, body) = jobReply.get()
                        json(code, body)
                    }

                    else -> json(404, """{"error":"not found"}""")
                }
            }

            val sseClient = object : GateEventStream {
                override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
                override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
            }
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
            val api = ApiClientFactory.createApi(
                ApiClientFactory.createOkHttp(storage, AuthEventBus()),
                baseUrl = "$baseUrl/"
            )
            val vm = StaffGateViewModel("2145550100", api, storage, sseClient = sseClient, pollIntervalMs = 20L)
                .also { activeViewModels += it }
            vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
            vm.setActive(true)
            withTimeout(5_000) { vm.uiState.first { !it.loading } }
            val conflictKey = requireNotNull(vm.liveState.value.jobConflictGeneration)

            vm.previewAndConfirm(forceOverwrite = true, expectedConflictGeneration = conflictKey)
            withTimeout(5_000) { vm.liveState.first { !it.jobActionBusy && it.jobAwaitingReplacement } }
            assertEquals(1, sendHits.get())

            // Refresh fails while awaiting replacement -> surfaces error, stays locked.
            jobReply.set(500 to """{"error":"boom"}""")
            vm.refreshJob()
            withTimeout(5_000) {
                vm.liveState.first { it.jobActionError == StaffGateViewModel.REFRESH_WHILE_AWAITING_ERROR }
            }
            assertTrue(vm.liveState.value.jobAwaitingReplacement)
            vm.confirmSend(
                SendConfirmation(
                    preview = SendPreviewDto(diffHash = "c".repeat(64)),
                    forceOverwrite = true,
                    expectedConflictGeneration = conflictKey
                )
            )
            delay(50)
            assertEquals(1, sendHits.get())

            // Refresh returns stale job -> clears refresh error while staying locked.
            jobReply.set(200 to conflictJson)
            vm.refreshJob()
            withTimeout(5_000) { vm.liveState.first { it.jobActionError == null } }
            assertTrue(vm.liveState.value.jobAwaitingReplacement)

            // Refresh returns replacement job -> unlocks recovery state.
            jobReply.set(200 to """{"state":"done","what":"send","startedAt":"2026-12-20T00:00:05Z","log":[]}""")
            vm.refreshJob()
            withTimeout(5_000) { vm.liveState.first { !it.jobAwaitingReplacement && it.job?.state == "done" } }
        }

    @Test
    fun relayActionAndSuggestCodeExposeServerJsonErrorMessage() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/2145550100/data") == true ->
                    json(200, """{"transactions":{"updated":"2026-11-22T00:00:00Z","rows":[],"next":null}}""")

                request.path == "/api/gates/2145550100/prefs" -> json(200, """{"relayLabels":{"0":"Main Gate"}}""")

                request.path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                request.path == "/api/gates/2145550100/relays" && request.method == "PUT" ->
                    json(409, """{"error":"Gate is busy syncing."}""")

                request.path == "/api/gates/2145550100/residents/suggest-code" ->
                    json(422, """{"error":"No free entry codes available."}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"a".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = StaffGateViewModel("2145550100", api, storage).also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.NETWORK_TCP, enabledSeries30Caps)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.toggleRelay(0, holdOpen = true, holdMinutes = 0)
        val relayErr = withTimeout(5_000) { vm.uiState.first { it.error != null } }
        assertEquals("Gate is busy syncing.", relayErr.error)

        val suggestRes = vm.suggestEntryCode()
        assertTrue(suggestRes.isFailure)
        assertEquals("No free entry codes available.", suggestRes.exceptionOrNull()?.message)
    }

    @Test
    fun partialLoadSetsOnFailedSubRequestAndClearsOnRetry() = runOnMain(mainThread) {
        val failPrefs = AtomicBoolean(true)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/gates/2145550100/residents" -> json(
                    200,
                    """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                )

                request.path?.startsWith("/api/gates/2145550100/data") == true ->
                    json(200, """{"transactions":{"updated":"2026-11-22T00:00:00Z","rows":[],"next":null}}""")

                request.path == "/api/gates/2145550100/prefs" -> {
                    if (failPrefs.get()) json(500, """{"error":"prefs down"}""") else json(200, """{}""")
                }

                request.path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                request.path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                request.path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                else -> json(404, """{"error":"not found"}""")
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"b".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = StaffGateViewModel("2145550100", api, storage).also { activeViewModels += it }

        val initial = withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertTrue(initial.partialLoad.isPartial)
        assertEquals(listOf("preferences"), initial.partialLoad.failedSections)

        failPrefs.set(false)
        vm.loadAll(initial = false)
        val retried = withTimeout(5_000) { vm.uiState.first { !it.refreshing && !it.partialLoad.isPartial } }
        assertFalse(retried.partialLoad.isPartial)
        assertTrue(retried.partialLoad.failedSections.isEmpty())
    }

    @Test
    fun hasPendingSendCoversEditedAndCloudPendingFlags() {
        assertFalse(hasPendingSend(null))
        assertFalse(hasPendingSend(WorkingCopyCacheDto(exists = true)))
        assertTrue(hasPendingSend(WorkingCopyCacheDto(exists = true, edited = true)))
        assertTrue(hasPendingSend(WorkingCopyCacheDto(exists = true, portalReconcilePending = true)))
        assertTrue(hasPendingSend(WorkingCopyCacheDto(exists = true, nonBinaryPending = true)))
    }

    @Test
    fun parseJobProgressBranchesOnCloudRecoveryAndPreservesOutOfBand() {
        val outOfBandJob = JobDto(state = "failed", errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND)
        assertTrue(parseJobProgress(outOfBandJob).isOutOfBandConflict)
        assertNull(resolveJobRecovery(outOfBandJob, isAdmin = true))

        val overwriteJob = JobDto(
            state = "failed",
            errorCode = JobErrorCode.CLOUD_STATE_CONFLICT,
            recovery = CloudRecoveryAction.OVERWRITE
        )
        assertFalse(parseJobProgress(overwriteJob).isOutOfBandConflict)
        assertTrue(requireNotNull(resolveJobRecovery(overwriteJob, isAdmin = true)).showOverwrite)

        val retryJob = overwriteJob.copy(recovery = CloudRecoveryAction.RETRY)
        assertFalse(parseJobProgress(retryJob).isOutOfBandConflict)
        assertTrue(requireNotNull(resolveJobRecovery(retryJob, isAdmin = true)).showRetry)

        val portalJob = overwriteJob.copy(recovery = CloudRecoveryAction.REPAIR_IN_PORTAL)
        assertFalse(parseJobProgress(portalJob).isOutOfBandConflict)
        val portalRecovery = requireNotNull(resolveJobRecovery(portalJob, isAdmin = true))
        assertTrue(portalRecovery.showPortalLink)
        assertEquals(
            "Fix the problem above, then send again. There is no overwrite option.",
            portalRecovery.instruction
        )
        assertEquals(
            "Fix the problem before sending again.",
            parseJobProgress(portalJob.copy(error = null)).statusLabel
        )

        val checkPullJob = overwriteJob.copy(recovery = CloudRecoveryAction.CHECK_PULL)
        assertFalse(parseJobProgress(checkPullJob).isOutOfBandConflict)
        assertTrue(requireNotNull(resolveJobRecovery(checkPullJob, isAdmin = true)).showPull)

        val unknownJob = overwriteJob.copy(recovery = CloudRecoveryAction.UNKNOWN)
        assertFalse(parseJobProgress(unknownJob).isOutOfBandConflict)
        assertNull(resolveJobRecovery(unknownJob, isAdmin = true))

        val outOfBandWithUnknownRecoveryJob = JobDto(
            state = "failed",
            errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND,
            recovery = CloudRecoveryAction.UNKNOWN
        )
        assertFalse(parseJobProgress(outOfBandWithUnknownRecoveryJob).isOutOfBandConflict)
        assertNull(resolveJobRecovery(outOfBandWithUnknownRecoveryJob, isAdmin = true))

        val stoppedOverwrite = parseJobProgress(
            JobDto(
                state = "failed",
                sendResult = JobSendResult.STOPPED_BEFORE_SEND,
                recovery = CloudRecoveryAction.OVERWRITE
            )
        )
        assertEquals("Values changed in DK Cloud since your last sync.", stoppedOverwrite.statusLabel)

        val stoppedCheckPull = parseJobProgress(
            JobDto(
                state = "failed",
                sendResult = JobSendResult.STOPPED_BEFORE_SEND,
                recovery = CloudRecoveryAction.CHECK_PULL
            )
        )
        assertEquals(
            "Unable to confirm whether the gate received the change. Pull to check.",
            stoppedCheckPull.statusLabel
        )
    }

    @Test
    fun confirmSendRefusesDispatchWhenDiffHashIsMissing() = runOnMain(mainThread) {
        val sendHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/2145550100/send" -> {
                        sendHits.incrementAndGet()
                        json(202, """{"ok":true}""")
                    }

                    path == "/api/gates/2145550100/residents" ->
                        json(200, """{"rows":[],"cache":{"exists":true,"edited":true,"conflicts":[]}}""")

                    path.startsWith("/api/gates/2145550100/data") ->
                        json(200, """{"transactions":{"updated":"2026-12-30T00:00:00Z","rows":[],"next":null}}""")

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                    path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"f".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.confirmSend(SendConfirmation(preview = SendPreviewDto(diffHash = null)))
        assertEquals(0, sendHits.get())
        assertTrue(vm.uiState.value.error?.contains("hash", ignoreCase = true) == true)
    }

    @Test
    fun confirmSendHashConflictReloadsPreviewAndPreservesError() = runOnMain(mainThread) {
        val previewHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/2145550100/send" && request.method == "POST" ->
                        json(409, """{"error":"Pending changes changed since preview; re-preview before sending."}""")

                    path == "/api/gates/2145550100/send" && request.method == "GET" -> {
                        val hit = previewHits.incrementAndGet()
                        val hash = if (hit == 1) "a".repeat(64) else "b".repeat(64)
                        json(200, """{"diffHash":"$hash","changes":[],"sendBlockers":[]}""")
                    }

                    path == "/api/gates/2145550100/residents" ->
                        json(200, """{"rows":[],"cache":{"exists":true,"edited":true,"conflicts":[]}}""")

                    path.startsWith("/api/gates/2145550100/data") ->
                        json(200, """{"transactions":{"updated":"2026-12-30T00:00:00Z","rows":[],"next":null}}""")

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                    path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"e".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage).also { activeViewModels += it }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setGateCapabilities(
            connType = GateConnTypes.DKS_CELLULAR,
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES30,
                serverInitiated = true,
                writesEnabled = true
            )
        )

        vm.loadSendPreview()
        val first = withTimeout(5_000) { vm.uiState.first { it.sendConfirmation != null } }.sendConfirmation
        vm.confirmSend(requireNotNull(first))

        val reloaded = withTimeout(5_000) {
            vm.uiState.first { it.sendConfirmation?.preview?.diffHash == "b".repeat(64) }
        }
        assertTrue(reloaded.error?.contains("preview", ignoreCase = true) == true)
    }

    @Test
    fun firstObservedTerminalFailedJobReloadsCacheAndGateSession() = runOnMain(mainThread) {
        val residentsHits = AtomicInteger(0)
        val sessionRefreshHits = AtomicInteger(0)
        val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 4)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/2145550100/residents" -> {
                        val hit = residentsHits.incrementAndGet()
                        val pending = hit >= 2
                        val body = """{"rows":[],"cache":{"exists":true,"edited":false,""" +
                            """"conflicts":[],"portalReconcilePending":$pending}}"""
                        json(200, body)
                    }

                    path.startsWith("/api/gates/2145550100/data") ->
                        json(
                            200,
                            """{"transactions":{"updated":"2026-12-30T00:00:00Z","rows":[],"next":null}}"""
                        )

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                    path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val fakeStream = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val vm = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            sseClient = fakeStream
        ).also { activeViewModels += it }
        val refreshEventJob = vm.viewModelScope.launch {
            vm.jobFinishedRefreshEvents.collect { sessionRefreshHits.incrementAndGet() }
        }
        vm.setActive(true)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        assertEquals(false, vm.uiState.value.residentsReply?.cache?.portalReconcilePending)

        // Emit a terminal failed job directly with NO preceding "running" event.
        sseEvents.emit(
            GateStreamEvent.JobUpdate(
                JobDto(
                    state = "failed",
                    what = "send",
                    errorCode = JobErrorCode.CLOUD_PARTIAL_APPLY,
                    startedAt = "2026-12-30T10:00:00Z",
                    finishedAt = "2026-12-30T10:00:05Z"
                )
            )
        )
        val updated = withTimeout(5_000) {
            vm.uiState.first { it.residentsReply?.cache?.portalReconcilePending == true }
        }
        assertTrue(updated.residentsReply?.cache?.portalReconcilePending == true)
        // With SSE active, session refresh is driven by gate events rather than finished jobs.
        assertEquals(0, sessionRefreshHits.get())
        refreshEventJob.cancel()
    }

    @Test
    fun sseGateEventsHandleFirstEqualFirstDifferentAndLaterEvents() = runOnMain(mainThread) {
        val residentsHits = AtomicInteger(0)
        val refreshEvents = AtomicInteger(0)
        val currentJobJson = AtomicReference("""{"state":"idle","log":[]}""")
        val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 8)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/2145550100/residents" -> {
                        residentsHits.incrementAndGet()
                        json(200, """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}""")
                    }

                    path == "/api/gates/2145550100/send" ->
                        json(200, """{"diffHash":"${"a".repeat(64)}","changes":[],"sendBlockers":[]}""")

                    path.startsWith("/api/gates/2145550100/data") ->
                        json(200, """{"transactions":{"updated":"2026-12-30T00:00:00Z","rows":[],"next":null}}""")

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                    path == "/api/gates/2145550100/job" -> json(200, currentJobJson.get())

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"c".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val fakeStream = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serverInitiated = true,
            writesEnabled = true,
            supportsDkCloud = true
        )
        val vm = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            sseClient = fakeStream
        ).also { activeViewModels += it }
        val job = vm.viewModelScope.launch {
            vm.jobFinishedRefreshEvents.collect { refreshEvents.incrementAndGet() }
        }
        vm.setActive(true)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, caps, dkCloudEnabled = false)
        val initialHits = residentsHits.get()

        // First event matching current state -> no session refresh, no extra working-copy load.
        sseEvents.emit(
            GateStreamEvent.GateUpdate(
                com.doorking.gate.core.network.GateEventPayload(
                    connType = GateConnTypes.DKS_CELLULAR,
                    dkCloudEnabled = false,
                    capabilities = caps
                )
            )
        )
        withTimeout(5_000) { vm.uiState.first { it.connType == GateConnTypes.DKS_CELLULAR } }
        assertEquals(0, refreshEvents.get())
        assertEquals(initialHits, residentsHits.get())

        // Open a confirmation, then send a later gate event -> closes confirmation, refreshes session & working copy.
        vm.loadSendPreview()
        withTimeout(5_000) { vm.uiState.first { it.sendConfirmation != null } }
        sseEvents.emit(
            GateStreamEvent.GateUpdate(
                com.doorking.gate.core.network.GateEventPayload(
                    connType = GateConnTypes.DKS_CELLULAR,
                    dkCloudEnabled = true,
                    capabilities = caps
                )
            )
        )
        withTimeout(5_000) { vm.uiState.first { it.sendConfirmation == null } }
        withTimeout(5_000) { while (refreshEvents.get() < 1) delay(10) }
        withTimeout(5_000) { while (residentsHits.get() <= initialHits) delay(10) }
        assertTrue(refreshEvents.get() >= 1)

        // Wait for the reload triggered by the later gate event to settle before testing failed -> idle.
        withTimeout(5_000) { vm.uiState.first { !it.refreshing } }
        currentJobJson.set(
            """{"state":"failed","what":"send","errorCode":"CLOUD_STATE_CONFLICT","recovery":"overwrite","log":[]}"""
        )
        sseEvents.emit(
            GateStreamEvent.JobUpdate(
                JobDto(
                    state = "failed",
                    what = "send",
                    errorCode = JobErrorCode.CLOUD_STATE_CONFLICT,
                    recovery = CloudRecoveryAction.OVERWRITE
                )
            )
        )
        withTimeout(5_000) { vm.liveState.first { it.job?.state == "failed" } }
        vm.loadSendPreview(
            forceOverwrite = true,
            expectedConflictGeneration = vm.liveState.value.jobConflictGeneration,
            isCloudOverwrite = true
        )
        withTimeout(5_000) { vm.uiState.first { it.sendConfirmation != null } }
        currentJobJson.set("""{"state":"idle","log":[]}""")
        sseEvents.emit(GateStreamEvent.JobUpdate(JobDto(state = "idle")))
        withTimeout(5_000) { vm.uiState.first { it.sendConfirmation == null } }

        // Delayed GET /send crossing a later gate event is discarded and busy resets.
        val previewEntered = CompletableDeferred<Unit>()
        val previewResponse = CompletableDeferred<SendPreviewDto>()
        val previewConsumed = CompletableDeferred<Unit>()
        val proxyScope = CoroutineScope(SupervisorJob() + mainThread)
        val previewProxyApi = java.lang.reflect.Proxy.newProxyInstance(
            DoorkingApi::class.java.classLoader,
            arrayOf(DoorkingApi::class.java)
        ) { _, method, args ->
            if (method.name == "previewSend") {
                @Suppress("UNCHECKED_CAST")
                val cont = args.last() as kotlin.coroutines.Continuation<Any?>
                previewEntered.complete(Unit)
                proxyScope.launch {
                    val result = runCatching { previewResponse.await() }
                    try {
                        cont.resumeWith(result)
                    } finally {
                        previewConsumed.complete(Unit)
                    }
                }
                kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
            } else {
                try {
                    method.invoke(api, *(args ?: emptyArray()))
                } catch (ite: java.lang.reflect.InvocationTargetException) {
                    throw ite.targetException
                }
            }
        } as DoorkingApi
        val previewVm = StaffGateViewModel(
            gatePhone = "2145550100",
            api = previewProxyApi,
            sessionStorage = storage,
            sseClient = fakeStream,
            pollIntervalMs = 20L
        ).also { activeViewModels += it }
        try {
            previewVm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, caps, dkCloudEnabled = false)
            previewVm.setActive(true)
            withTimeout(5_000) { previewVm.uiState.first { !it.loading } }
            previewVm.loadSendPreview()
            withTimeout(5_000) { previewEntered.await() }
            sseEvents.emit(
                GateStreamEvent.GateUpdate(
                    com.doorking.gate.core.network.GateEventPayload(
                        connType = GateConnTypes.NETWORK_TCP,
                        dkCloudEnabled = false,
                        capabilities = caps
                    )
                )
            )
            withTimeout(5_000) {
                previewVm.uiState.first { it.connType == GateConnTypes.NETWORK_TCP && !it.sendPreviewBusy }
            }
            previewResponse.complete(SendPreviewDto(diffHash = "f".repeat(64)))
            withTimeout(5_000) { previewConsumed.await() }
            assertNull(previewVm.uiState.value.sendConfirmation)
            assertFalse(previewVm.uiState.value.sendPreviewBusy)
        } finally {
            previewVm.setActive(false)
            proxyScope.cancel()
        }

        // Open a confirmation, reconnect, and emit a differing first gate event -> clears confirmation, no POST.
        val postHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                        postHits.incrementAndGet()
                        json(202, """{"ok":true}""")
                    }

                    path == "/api/gates/2145550100/send" && request.method == "GET" ->
                        json(200, """{"diffHash":"${"a".repeat(64)}","changes":[],"sendBlockers":[]}""")

                    path == "/api/gates/2145550100/residents" ->
                        json(200, """{"rows":[],"cache":{"exists":true,"edited":false,"conflicts":[]}}""")

                    path.startsWith("/api/gates/2145550100/data") ->
                        json(200, """{"transactions":{"updated":"2026-12-30T00:00:00Z","rows":[],"next":null}}""")

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                    path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        vm.loadSendPreview()
        val openConfirmation = withTimeout(5_000) {
            vm.uiState.first { it.sendConfirmation != null }.sendConfirmation
        }
        val beforeReconnectRefresh = refreshEvents.get()
        vm.setActive(false)
        withTimeout(5_000) { sseEvents.subscriptionCount.first { it == 0 } }
        vm.setActive(true)
        withTimeout(5_000) { sseEvents.subscriptionCount.first { it > 0 } }
        val newCaps = caps.copy(supportsDkCloud = false)
        sseEvents.emit(
            GateStreamEvent.GateUpdate(
                com.doorking.gate.core.network.GateEventPayload(
                    connType = GateConnTypes.NETWORK_TCP,
                    dkCloudEnabled = false,
                    capabilities = newCaps
                )
            )
        )
        withTimeout(5_000) { vm.uiState.first { it.connType == GateConnTypes.NETWORK_TCP } }
        withTimeout(5_000) { while (refreshEvents.get() <= beforeReconnectRefresh) delay(10) }
        assertNull(vm.uiState.value.sendConfirmation)
        assertEquals(false, vm.uiState.value.capabilities.supportsDkCloud)

        // Attempting to confirm the stale captured confirmation must NOT POST and must show a visible error.
        vm.confirmSend(requireNotNull(openConfirmation))
        withTimeout(5_000) {
            vm.uiState.first { it.bannerMessage != null && it.error != null }
        }
        assertEquals(0, postHits.get())
        job.cancel()
    }

    @Test
    fun buildSeries30ResidentPatchEmitsOnlyChangedCapableFields() {
        val fullCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            supportsAreaCodes = true,
            supportsHiddenDirectory = true,
            supportsCards = true,
            supportsSecurityLevels = true
        )
        val manyCards = (1..26).map { it.toString().padStart(5, '0') }
        val existing = ResidentRowDto(
            directoryCode = "001",
            name = "Alice",
            areaCode = "",
            areaCodeIndex = 7,
            phone = "555-0100",
            entryCode = "1234",
            securityLevel = kotlinx.serialization.json.JsonPrimitive("31"),
            hidden = false,
            cards = manyCards
        )
        val unchanged = buildSeries30ResidentPatch(
            existing = existing,
            isVendor = false,
            directoryCode = "001",
            name = "Alice",
            areaCode = "",
            phone = "555-0100",
            entryCode = "1234",
            securityLevel = 31,
            hidden = false,
            cards = manyCards,
            portalEnabled = false,
            portalEmail = "",
            capabilities = fullCaps
        )
        assertTrue(unchanged.isEmpty())

        val stripped = buildSeries30ResidentPatch(
            existing = existing,
            isVendor = false,
            directoryCode = "001",
            name = "Alice B",
            areaCode = "214",
            phone = "555-0100",
            entryCode = "1234",
            securityLevel = 5,
            hidden = true,
            cards = listOf("00001"),
            portalEnabled = false,
            portalEmail = "",
            capabilities = GateCapabilities.EMPTY_RESTRICTED
        )
        assertEquals(setOf("name"), stripped.keys)
    }

    @Test
    fun buildSeries30ResidentPatchHandlesFloorAndElevatorRefGatingAndClearing() {
        val elevatorCaps = GateCapabilities.EMPTY_RESTRICTED.copy(supportsElevators = true)
        val existing = ResidentRowDto(
            directoryCode = "002",
            name = "Carol",
            phone = "555-0102",
            entryCode = "2222",
            floor = JsonPrimitive(12),
            elevatorRef = JsonPrimitive(3)
        )

        // Untouched floor/elevatorRef are omitted even when stored values exist.
        val untouched = buildSeries30ResidentPatch(
            existing = existing,
            isVendor = false,
            directoryCode = "002",
            name = "Carol",
            areaCode = "",
            phone = "555-0102",
            entryCode = "2222",
            securityLevel = null,
            hidden = null,
            cards = null,
            portalEnabled = null,
            portalEmail = null,
            capabilities = elevatorCaps,
            floor = "12",
            elevatorRef = "3",
            features = GateFeaturesDto(floors = true, elevators = true)
        )
        assertTrue(untouched.isEmpty())

        // Disabled capability omits both floor and elevatorRef.
        val noCap = buildSeries30ResidentPatch(
            existing = existing,
            isVendor = false,
            directoryCode = "002",
            name = "Carol",
            areaCode = "",
            phone = "555-0102",
            entryCode = "2222",
            securityLevel = null,
            hidden = null,
            cards = null,
            portalEnabled = null,
            portalEmail = null,
            capabilities = GateCapabilities.EMPTY_RESTRICTED,
            floor = "20",
            elevatorRef = "5",
            features = GateFeaturesDto(floors = true, elevators = true)
        )
        assertTrue(noCap.isEmpty())

        // Disabled feature flags omit only the corresponding key.
        val floorsOff = buildSeries30ResidentPatch(
            existing = existing,
            isVendor = false,
            directoryCode = "002",
            name = "Carol",
            areaCode = "",
            phone = "555-0102",
            entryCode = "2222",
            securityLevel = null,
            hidden = null,
            cards = null,
            portalEnabled = null,
            portalEmail = null,
            capabilities = elevatorCaps,
            floor = "20",
            elevatorRef = "5",
            features = GateFeaturesDto(floors = false, elevators = true)
        )
        assertEquals(setOf("elevatorRef"), floorsOff.keys)
        assertEquals(JsonPrimitive(5), floorsOff["elevatorRef"])

        val elevatorsOff = buildSeries30ResidentPatch(
            existing = existing,
            isVendor = false,
            directoryCode = "002",
            name = "Carol",
            areaCode = "",
            phone = "555-0102",
            entryCode = "2222",
            securityLevel = null,
            hidden = null,
            cards = null,
            portalEnabled = null,
            portalEmail = null,
            capabilities = elevatorCaps,
            floor = "20",
            elevatorRef = "5",
            features = GateFeaturesDto(floors = true, elevators = false)
        )
        assertEquals(setOf("floor"), elevatorsOff.keys)
        assertEquals(JsonPrimitive(20), elevatorsOff["floor"])

        // Clearing floor emits ""; blank elevatorRef is never emitted (API only accepts 1..8).
        val cleared = buildSeries30ResidentPatch(
            existing = existing,
            isVendor = false,
            directoryCode = "002",
            name = "Carol",
            areaCode = "",
            phone = "555-0102",
            entryCode = "2222",
            securityLevel = null,
            hidden = null,
            cards = null,
            portalEnabled = null,
            portalEmail = null,
            capabilities = elevatorCaps,
            floor = "",
            elevatorRef = "",
            features = GateFeaturesDto(floors = true, elevators = true)
        )
        assertEquals(setOf("floor"), cleared.keys)
        assertEquals(JsonPrimitive(""), cleared["floor"])

        // Create with blank floor/elevatorRef omits both (never coerces to 1).
        val createdBlank = buildSeries30ResidentPatch(
            existing = null,
            isVendor = false,
            directoryCode = "003",
            name = "Dan",
            areaCode = "",
            phone = "555-0103",
            entryCode = "3333",
            securityLevel = null,
            hidden = null,
            cards = null,
            portalEnabled = null,
            portalEmail = null,
            capabilities = elevatorCaps,
            floor = "",
            elevatorRef = "",
            features = GateFeaturesDto(floors = true, elevators = true)
        )
        assertFalse(createdBlank.containsKey("floor"))
        assertFalse(createdBlank.containsKey("elevatorRef"))

        // Create with valid floor/elevatorRef emits integers.
        val createdSet = buildSeries30ResidentPatch(
            existing = null,
            isVendor = false,
            directoryCode = "003",
            name = "Dan",
            areaCode = "",
            phone = "555-0103",
            entryCode = "3333",
            securityLevel = null,
            hidden = null,
            cards = null,
            portalEnabled = null,
            portalEmail = null,
            capabilities = elevatorCaps,
            floor = "7",
            elevatorRef = "4",
            features = GateFeaturesDto(floors = true, elevators = true)
        )
        assertEquals(JsonPrimitive(7), createdSet["floor"])
        assertEquals(JsonPrimitive(4), createdSet["elevatorRef"])
    }

    @Test
    fun residentDormantMessagesFlagsHiddenStoredValuesOnly() {
        val elevatorCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            supportsElevators = true,
            supportsSecurityLevels = true,
            supportsCards = true,
            supportsAreaCodes = true,
            supportsHiddenDirectory = true
        )
        val row = ResidentRowDto(
            directoryCode = "004",
            name = "Eve",
            areaCode = "214",
            phone = "555-0104",
            hidden = true,
            securityLevel = JsonPrimitive(5),
            elevatorRef = JsonPrimitive(3),
            floor = JsonPrimitive(12),
            cards = listOf("00042")
        )

        // All visible when supported and feature toggles are on.
        assertTrue(
            residentDormantMessages(
                row = row,
                capabilities = elevatorCaps,
                features = GateFeaturesDto(floors = true, elevators = true),
                isSeries1812 = false
            ).isEmpty()
        )

        // Flags floor and elevatorRef when feature toggles turn them off.
        val featuresOff = residentDormantMessages(
            row = row,
            capabilities = elevatorCaps,
            features = GateFeaturesDto(floors = false, elevators = false),
            isSeries1812 = false
        )
        assertEquals(2, featuresOff.size)
        assertTrue(featuresOff.any { it.contains("Floor 12") })
        assertTrue(featuresOff.any { it.contains("Elevator reference 3") })

        // Flags all unsupported stored Series 30 fields.
        val allUnsupported = residentDormantMessages(
            row = row,
            capabilities = GateCapabilities.EMPTY_RESTRICTED,
            features = null,
            isSeries1812 = false
        )
        assertEquals(6, allUnsupported.size)

        // Unset 0xFF decodes (securityLevel=0, elevatorRef=0, floor="") produce no false positives.
        val unsetRow = ResidentRowDto(
            directoryCode = "005",
            name = "Frank",
            securityLevel = JsonPrimitive(0),
            elevatorRef = JsonPrimitive(0),
            floor = JsonPrimitive("")
        )
        assertTrue(
            residentDormantMessages(
                row = unsetRow,
                capabilities = GateCapabilities.EMPTY_RESTRICTED,
                features = null,
                isSeries1812 = false
            ).isEmpty()
        )

        // Default 1/1 values decode as unset and produce no dormancy notes.
        val defaultOneRow = ResidentRowDto(
            directoryCode = "006",
            name = "Grace",
            securityLevel = JsonPrimitive(1),
            elevatorRef = JsonPrimitive(1)
        )
        assertTrue(
            residentDormantMessages(
                row = defaultOneRow,
                capabilities = GateCapabilities.EMPTY_RESTRICTED,
                features = null,
                isSeries1812 = false
            ).isEmpty()
        )

        // Series 30 vendor row flags hidden vendor fields without emitting hidden-directory or duplicates.
        val vendorRow = ResidentRowDto(
            directoryCode = "007",
            type = "Vendor",
            name = "Acme",
            areaCode = "214",
            phone = "555-0104",
            hidden = true,
            securityLevel = JsonPrimitive(5),
            elevatorRef = JsonPrimitive(3),
            floor = JsonPrimitive(12),
            cards = listOf("00042")
        )
        val vendorSupported = residentDormantMessages(
            row = vendorRow,
            capabilities = elevatorCaps,
            features = GateFeaturesDto(floors = true, elevators = true),
            isSeries1812 = false
        )
        assertEquals(4, vendorSupported.size)
        assertTrue(vendorSupported.any { it == "Floor 12 is hidden here and kept intact when saving." })
        assertTrue(vendorSupported.any { it == "Elevator reference 3 is hidden here and kept intact when saving." })
        assertTrue(vendorSupported.any { it == "Area code 214 is hidden here and kept intact when saving." })
        assertTrue(vendorSupported.any { it == "Phone 555-0104 is hidden here and kept intact when saving." })
        assertTrue(vendorSupported.none { it.contains("Hidden directory") })

        val vendorRestricted = residentDormantMessages(
            row = vendorRow,
            capabilities = GateCapabilities.EMPTY_RESTRICTED,
            features = null,
            isSeries1812 = false
        )
        assertEquals(6, vendorRestricted.size)
        assertTrue(vendorRestricted.none { it.contains("Hidden directory") })
        assertEquals(1, vendorRestricted.count { it.startsWith("Floor ") })
        assertEquals(1, vendorRestricted.count { it.startsWith("Elevator reference ") })
        assertEquals(1, vendorRestricted.count { it.startsWith("Area code ") })
        assertEquals(1, vendorRestricted.count { it.startsWith("Phone ") })

        // 1812 device-only slot flags stored phone/email.
        val deviceOnly1812 = ResidentRowDto(
            directoryCode = "dev-51",
            name = "Gate Card",
            deviceOnly = true,
            phone = "555-0199",
            email = "eve@example.com"
        )
        val deviceDormant = residentDormantMessages(
            row = deviceOnly1812,
            capabilities = GateCapabilities.EMPTY_RESTRICTED,
            features = null,
            isSeries1812 = true
        )
        assertEquals(2, deviceDormant.size)
        assertTrue(
            deviceDormant.any {
                it == "Stored phone 555-0199 is not used on this slot and is kept intact when saving."
            }
        )
        assertTrue(deviceDormant.any { it.contains("eve@example.com") })

        // 1812 device-only slot detected from slot key when deviceOnly is null.
        val devSlotDormant = residentDormantMessages(
            row = deviceOnly1812.copy(deviceOnly = null),
            capabilities = GateCapabilities.EMPTY_RESTRICTED,
            features = null,
            isSeries1812 = true
        )
        assertEquals(2, devSlotDormant.size)
        assertTrue(devSlotDormant.any { it.contains("555-0199") })
        assertTrue(devSlotDormant.any { it.contains("eve@example.com") })

        // 1812 directory codes 01..23 flag stored phone as unused on that slot.
        val earlySlot1812 = ResidentRowDto(
            directoryCode = "10",
            name = "Hal",
            phone = "555-0188",
            email = "hal@example.com"
        )
        val earlyDormant = residentDormantMessages(
            row = earlySlot1812,
            capabilities = GateCapabilities.EMPTY_RESTRICTED,
            features = null,
            isSeries1812 = true
        )
        assertEquals(
            listOf("Stored phone 555-0188 is not used on this slot and is kept intact when saving."),
            earlyDormant
        )
    }

    @Test
    fun build1812ResidentPatchOmitsDormantPhoneAndUnchangedFields() {
        val existing = ResidentRowDto(
            directoryCode = "10",
            name = "Bob",
            phone = "555-0199",
            devType = "card",
            deviceNumber = "42",
            timeZones = listOf(1, 2),
            relayMode = "momentary"
        )
        val patch = build1812ResidentPatch(
            existing = existing,
            directoryCode = "10",
            name = "Bob Jr",
            phone = "",
            deviceOnly = false,
            devType = null,
            deviceNumber = null,
            timeZones = listOf(1, 2),
            relayMode = "momentary",
            portalEnabled = false,
            portalEmail = "",
            entryCodeDigits = 5
        )
        assertEquals(setOf("name"), patch.keys)

        val devOnly = ResidentRowDto(directoryCode = "dev-51", name = "Tag", phone = "555-0123", deviceOnly = true)
        val devPatch = build1812ResidentPatch(
            existing = devOnly,
            directoryCode = "dev-51",
            name = "Tag 2",
            phone = "",
            deviceOnly = true,
            devType = null,
            deviceNumber = null,
            timeZones = null,
            relayMode = devOnly.relayMode,
            portalEnabled = null,
            portalEmail = null,
            entryCodeDigits = 5
        )
        assertEquals(setOf("name"), devPatch.keys)

        val unknownMode = ResidentRowDto(
            directoryCode = "dev-52",
            name = "Tag",
            deviceOnly = true,
            relayMode = "latch"
        )
        val unknownModePatch = build1812ResidentPatch(
            existing = unknownMode,
            directoryCode = "dev-52",
            name = "Tag 2",
            phone = "",
            deviceOnly = true,
            devType = null,
            deviceNumber = null,
            timeZones = null,
            relayMode = unknownMode.relayMode,
            portalEnabled = null,
            portalEmail = null,
            entryCodeDigits = 5
        )
        assertEquals(setOf("name"), unknownModePatch.keys)
    }

    @Test
    fun saveResidentSkipsRequestWhenUnchangedAndSavesOnlyNoteWhenNoteChanged() = runOnMain(mainThread) {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val failNote = AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requests += "${request.method} $path"
                return when {
                    path == "/api/gates/2145550100/residents" ->
                        json(
                            200,
                            """{"rows":[{"directoryCode":"001","name":"Alice","phone":"555-0100",""" +
                                """"entryCode":"1234","note":"old note"}],""" +
                                """"cache":{"exists":true,"edited":false,"conflicts":[]}}"""
                        )

                    path.startsWith("/api/gates/2145550100/data") ->
                        json(200, """{"transactions":{"updated":"2026-11-22T00:00:00Z","rows":[],"next":null}}""")

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                    path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                    request.method == "PUT" && path.endsWith("/residents/001/note") -> {
                        if (failNote.get()) {
                            json(
                                500,
                                """{"error":"note save failed"}"""
                            )
                        } else {
                            json(200, """{"ok":true}""")
                        }
                    }

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"c".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        val vm = StaffGateViewModel("2145550100", api, storage).also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.NETWORK_TCP, enabledSeries30Caps)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }
        requests.clear()

        val existing = ResidentRowDto(
            directoryCode = "001",
            name = "Alice",
            phone = "555-0100",
            entryCode = "1234",
            note = "old note"
        )

        // 1. Untouched save sends no request, calls onSaved, and sets no banner.
        val untouchedSaved = CompletableDeferred<Unit>()
        vm.saveResident(
            existing = existing,
            isVendor = false,
            directoryCode = "001",
            name = "Alice",
            areaCode = "",
            phone = "555-0100",
            entryCode = "1234",
            note = "old note",
            onSaved = { untouchedSaved.complete(Unit) }
        )
        withTimeout(5_000) { untouchedSaved.await() }
        withTimeout(5_000) { vm.uiState.first { !it.editBusy } }
        assertTrue(requests.isEmpty())
        assertNull(vm.uiState.value.bannerMessage)
        assertNull(vm.uiState.value.error)

        // 2. Note-only save sends only the note request and calls onSaved.
        val noteSaved = CompletableDeferred<Unit>()
        vm.saveResident(
            existing = existing,
            isVendor = false,
            directoryCode = "001",
            name = "Alice",
            areaCode = "",
            phone = "555-0100",
            entryCode = "1234",
            note = "new note",
            onSaved = { noteSaved.complete(Unit) }
        )
        withTimeout(5_000) { noteSaved.await() }
        withTimeout(5_000) { vm.uiState.first { !it.editBusy } }
        assertEquals(listOf("PUT /api/gates/2145550100/residents/001/note"), requests.toList())
        assertEquals("new note", vm.uiState.value.residentsReply?.rows?.single()?.note)

        // 3. Failed note-only save does not call onSaved, sets error, and does not show "Saved entry".
        vm.clearBanner()
        requests.clear()
        failNote.set(true)
        val failedOnSavedCalled = AtomicBoolean(false)
        vm.saveResident(
            existing = existing,
            isVendor = false,
            directoryCode = "001",
            name = "Alice",
            areaCode = "",
            phone = "555-0100",
            entryCode = "1234",
            note = "broken note",
            onSaved = { failedOnSavedCalled.set(true) }
        )
        val errState = withTimeout(5_000) { vm.uiState.first { !it.editBusy && it.error != null } }
        assertFalse(failedOnSavedCalled.get())
        assertEquals("note save failed", errState.error)
        assertNull(errState.bannerMessage)
        assertEquals("new note", errState.residentsReply?.rows?.single()?.note)
        assertEquals(listOf("PUT /api/gates/2145550100/residents/001/note"), requests.toList())
    }

    @Test
    fun formatsAllFourSendResultTitles() {
        assertEquals("Sent to gate", formatJobTitle("send", "done"))
        assertEquals("Sent to gate", formatJobTitle("send", "done", JobSendResult.SENT))
        assertEquals(
            "The last send had arrived. Nothing more to send.",
            formatJobTitle("send", "done", JobSendResult.EARLIER_SEND_ARRIVED)
        )
        assertEquals(
            "The last send had arrived. Changes are still waiting.",
            formatJobTitle("send", "failed", JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT)
        )
        assertEquals(
            "Nothing was sent",
            formatJobTitle("send", "failed", JobSendResult.STOPPED_BEFORE_SEND)
        )
    }

    @Test
    fun resolvesJobRecoveryForSendResultsAndAccountFenceStates() {
        val chicago = ZoneId.of("America/Chicago")
        val fenceIso = "2027-01-01T23:32:00Z" // 5:32 PM CST
        val beforeFenceMs = Instant.parse("2027-01-01T23:30:00Z").toEpochMilli()
        val afterFenceMs = Instant.parse("2027-01-01T23:32:00Z").toEpochMilli()

        // earlierSendArrivedChangesLeft: admin gets Send again only; non-admin gets instruction.
        val changesLeft = JobDto(
            state = "failed",
            what = "send",
            sendResult = JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT,
            recovery = CloudRecoveryAction.CHECK_PULL
        )
        val changesLeftAdmin = requireNotNull(resolveJobRecovery(changesLeft, isAdmin = true, nowMs = beforeFenceMs))
        assertTrue(changesLeftAdmin.showRetry)
        assertFalse(changesLeftAdmin.showPull)
        assertFalse(changesLeftAdmin.showOverwrite)
        assertFalse(changesLeftAdmin.showPortalLink)
        assertEquals("", changesLeftAdmin.instruction)
        val changesLeftStaff = requireNotNull(resolveJobRecovery(changesLeft, isAdmin = false, nowMs = beforeFenceMs))
        assertFalse(changesLeftStaff.showRetry)
        assertEquals(
            "Ask a gate admin to check the remaining changes and send again.",
            changesLeftStaff.instruction
        )

        // stoppedBeforeSend without recovery: no spurious buttons.
        val stopped = JobDto(
            state = "failed",
            what = "send",
            sendResult = JobSendResult.STOPPED_BEFORE_SEND,
            error = "Preflight rejected"
        )
        assertNull(resolveJobRecovery(stopped, isAdmin = true, nowMs = beforeFenceMs))
        assertFalse(parseJobProgress(stopped).isOutOfBandConflict)

        // Failed read-first sends carrying a prior "Session Complete: Success" read log stay failed.
        val failedWithPriorSuccess = JobDto(
            state = "failed",
            what = "send",
            sendResult = JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT,
            log = listOf("5:30:00 PM  Session Complete: Success", "5:30:05 PM  Changes remain")
        )
        val failedInfo = parseJobProgress(failedWithPriorSuccess)
        assertFalse(failedInfo.isComplete)
        assertEquals(
            "The last send had arrived. Changes are still waiting.",
            formatJobTitle(
                what = failedWithPriorSuccess.what,
                state = if (failedInfo.isComplete) "done" else failedWithPriorSuccess.state,
                sendResult = failedWithPriorSuccess.sendResult
            )
        )
        val stoppedWithPriorSuccess = failedWithPriorSuccess.copy(sendResult = JobSendResult.STOPPED_BEFORE_SEND)
        val stoppedInfo = parseJobProgress(stoppedWithPriorSuccess)
        assertFalse(stoppedInfo.isComplete)
        assertEquals(
            "Nothing was sent",
            formatJobTitle(
                what = stoppedWithPriorSuccess.what,
                state = if (stoppedInfo.isComplete) "done" else stoppedWithPriorSuccess.state,
                sendResult = stoppedWithPriorSuccess.sendResult
            )
        )

        // check_pull with CLOUD_PARTIAL_APPLY: Pull enabled, no Send again.
        val partial = JobDto(
            state = "failed",
            what = "send",
            errorCode = JobErrorCode.CLOUD_PARTIAL_APPLY,
            recovery = CloudRecoveryAction.CHECK_PULL,
            accountFenceUntil = fenceIso
        )
        val partialView = requireNotNull(
            resolveJobRecovery(partial, isAdmin = true, nowMs = beforeFenceMs, zone = chicago, locale = Locale.US)
        )
        assertTrue(partialView.showPull)
        assertFalse(partialView.pullDisabled)
        assertFalse(partialView.showRetry)
        assertEquals("Pull residents to check what the gate holds before sending.", partialView.instruction)

        // check_pull with active fence: both Pull and (admin) Send again disabled.
        val fenced = JobDto(
            state = "failed",
            what = "send",
            errorCode = JobErrorCode.CLOUD_TRANSMIT_UNKNOWN,
            recovery = CloudRecoveryAction.CHECK_PULL,
            accountFenceUntil = fenceIso
        )
        val activeAdmin = requireNotNull(
            resolveJobRecovery(fenced, isAdmin = true, nowMs = beforeFenceMs, zone = chicago, locale = Locale.US)
        )
        assertTrue(activeAdmin.showPull)
        assertTrue(activeAdmin.pullDisabled)
        assertTrue(activeAdmin.showRetry)
        assertTrue(activeAdmin.retryDisabled)
        assertEquals(
            "The last send may still be running. You can send again or pull residents at 5:32 PM.",
            activeAdmin.instruction
        )
        val activeStaff = requireNotNull(
            resolveJobRecovery(fenced, isAdmin = false, nowMs = beforeFenceMs, zone = chicago, locale = Locale.US)
        )
        assertTrue(activeStaff.showPull)
        assertTrue(activeStaff.pullDisabled)
        assertFalse(activeStaff.showRetry)

        // check_pull with expired fence: both enabled with read-first instruction for admin.
        val expiredAdmin = requireNotNull(
            resolveJobRecovery(fenced, isAdmin = true, nowMs = afterFenceMs, zone = chicago, locale = Locale.US)
        )
        assertTrue(expiredAdmin.showPull)
        assertFalse(expiredAdmin.pullDisabled)
        assertTrue(expiredAdmin.showRetry)
        assertFalse(expiredAdmin.retryDisabled)
        assertEquals(
            "It is not known whether the gate received the change. Send again reads the gate first, or pull residents to check what the gate holds.",
            expiredAdmin.instruction
        )
        val expiredStaff = requireNotNull(
            resolveJobRecovery(fenced, isAdmin = false, nowMs = afterFenceMs, zone = chicago, locale = Locale.US)
        )
        assertTrue(expiredStaff.showPull)
        assertFalse(expiredStaff.pullDisabled)
        assertFalse(expiredStaff.showRetry)
        assertEquals(
            "It is not known whether the gate received the change. Pull residents to check what the gate holds.",
            expiredStaff.instruction
        )

        // check_pull with missing or invalid fence: Pull enabled, no Send again.
        val missingFence = fenced.copy(accountFenceUntil = null)
        val missingView = requireNotNull(resolveJobRecovery(missingFence, isAdmin = true, nowMs = afterFenceMs))
        assertTrue(missingView.showPull)
        assertFalse(missingView.pullDisabled)
        assertFalse(missingView.showRetry)
    }

    @Test
    fun resolvesSendDialogFenceStrippingOnlyWithValidTimestampAndFormatsSummaryCopy() {
        val chicago = ZoneId.of("America/Chicago")
        val fenceIso = "2027-01-01T23:32:00Z" // 5:32 PM CST
        val beforeMs = Instant.parse("2027-01-01T23:30:00Z").toEpochMilli()
        val afterMs = Instant.parse("2027-01-01T23:32:00Z").toEpochMilli()
        val fencedBlocker = SendBlockerDto(
            source = SendBlockerSource.DK_CLOUD,
            code = CLOUD_OPERATION_FENCED,
            message = "Fenced"
        )
        val otherBlocker = SendBlockerDto(
            source = SendBlockerSource.DK_CLOUD,
            code = "PORTAL_BLOCKED",
            message = "Portal blocked"
        )

        // Valid active fence strips CLOUD_OPERATION_FENCED, keeps other blockers, disables via fence.
        val activePreview = SendPreviewDto(
            sendBlockers = listOf(fencedBlocker),
            accountFenceUntil = fenceIso
        )
        val activeState = resolveSendDialogFence(activePreview, nowMs = beforeMs, zone = chicago, locale = Locale.US)
        assertEquals("5:32 PM", activeState.fenceLabel)
        assertTrue(activeState.sendBlockers.isEmpty())
        assertTrue(activeState.actionDisabled)

        // Valid expired fence unlocks when no other blockers exist.
        val expiredState = resolveSendDialogFence(activePreview, nowMs = afterMs, zone = chicago, locale = Locale.US)
        assertNull(expiredState.fenceLabel)
        assertTrue(expiredState.sendBlockers.isEmpty())
        assertFalse(expiredState.actionDisabled)

        // Other blockers stay intact even with valid fence.
        val mixedState = resolveSendDialogFence(
            activePreview.copy(sendBlockers = listOf(fencedBlocker, otherBlocker)),
            nowMs = afterMs,
            zone = chicago,
            locale = Locale.US
        )
        assertEquals(listOf(otherBlocker), mixedState.sendBlockers)
        assertTrue(mixedState.actionDisabled)

        // Missing or invalid fence fails closed: CLOUD_OPERATION_FENCED stays and blocks sending.
        val missingState = resolveSendDialogFence(
            SendPreviewDto(sendBlockers = listOf(fencedBlocker), accountFenceUntil = null),
            nowMs = afterMs,
            zone = chicago,
            locale = Locale.US
        )
        assertNull(missingState.fenceLabel)
        assertEquals(listOf(fencedBlocker), missingState.sendBlockers)
        assertTrue(missingState.actionDisabled)

        val invalidState = resolveSendDialogFence(
            SendPreviewDto(sendBlockers = listOf(fencedBlocker), accountFenceUntil = "not-an-iso"),
            nowMs = afterMs,
            zone = chicago,
            locale = Locale.US
        )
        assertNull(invalidState.fenceLabel)
        assertEquals(listOf(fencedBlocker), invalidState.sendBlockers)
        assertTrue(invalidState.actionDisabled)

        val normalCopy = sendSummaryCopy(checkGateFirst = false)
        assertEquals("This send is a full transfer and will also set the gate's clock.", normalCopy.clockWarning)
        assertEquals("This changes the physical gate.", normalCopy.physicalGate)
        assertEquals(
            "A residents pull runs afterwards to verify the gate holds these changes.",
            normalCopy.postSendCheck
        )
        assertEquals("This override is recorded in History.", normalCopy.overrideHistory)
        assertEquals("Overwriting replaces those changes with this app's copy.", normalCopy.cloudOverwrite)

        val conditionalCopy = sendSummaryCopy(checkGateFirst = true)
        assertEquals(
            "If the changes are sent, this is a full transfer and will also set the gate's clock.",
            conditionalCopy.clockWarning
        )
        assertEquals("If the changes are sent, this changes the physical gate.", conditionalCopy.physicalGate)
        assertEquals(
            "If the changes are sent, a residents pull runs afterwards to verify the gate holds these changes.",
            conditionalCopy.postSendCheck
        )
        assertEquals("If the changes are sent, this override is recorded in History.", conditionalCopy.overrideHistory)
        assertEquals(
            "If the changes are sent, overwriting replaces those changes with this app's copy.",
            conditionalCopy.cloudOverwrite
        )
    }

    @Test
    fun parseFenceEpochMsEnforcesStrictRfc3339() {
        val expectedUtc = Instant.parse("2027-01-01T23:32:00Z").toEpochMilli()
        assertEquals(expectedUtc, parseFenceEpochMs("2027-01-01T23:32:00Z"))
        assertEquals(expectedUtc, parseFenceEpochMs("  2027-01-01t23:32:00z  "))
        assertEquals(
            Instant.parse("2027-01-01T18:02:00Z").toEpochMilli(),
            parseFenceEpochMs("2027-01-01T23:32:00+05:30")
        )
        assertEquals(expectedUtc, parseFenceEpochMs("2027-01-01T17:32:00-06:00"))
        assertEquals(
            Instant.parse("2027-01-01T23:32:00.250Z").toEpochMilli(),
            parseFenceEpochMs("2027-01-01T23:32:00.250Z")
        )
        assertEquals(
            Instant.parse("2024-02-29T12:00:00Z").toEpochMilli(),
            parseFenceEpochMs("2024-02-29T12:00:00Z")
        )

        for (invalid in listOf(
            null,
            "",
            "   ",
            "not-an-iso",
            "2027-01-01T23:32:00",
            "2027-01-01 23:32:00Z",
            "2027-01-01T23:32:00+01:00:30",
            "2027-01-01T23:32:00+0100",
            "2027-01-01T23:32:00+19:00",
            "2027-02-30T12:00:00Z",
            "2027-02-29T12:00:00Z",
            "2027-04-31T12:00:00Z",
            "2027-01-01T24:00:00Z",
            "2027-01-01T23:60:00Z",
            "2027-01-01T23:32:60Z",
            "10000-01-01T00:00:00Z",
            "+999999999-12-31T23:59:59Z",
            "2027-01-01T23:32:00Z trailing"
        )) {
            assertNull("Expected null for '$invalid'", parseFenceEpochMs(invalid))
        }
    }

    @Test
    fun startPullBlocksResidentsDuringActiveCheckPullFenceOnly() = runOnMain(mainThread) {
        val futureFence = Instant.now().plusSeconds(180).toString()
        val pastFence = Instant.now().minusSeconds(180).toString()
        val pullBodies = CopyOnWriteArrayList<String>()
        val pullCount = MutableStateFlow(0)
        val jobJson = AtomicReference(
            """{"state":"failed","what":"send","errorCode":"CLOUD_TRANSMIT_UNKNOWN",""" +
                """"recovery":"check_pull","accountFenceUntil":"$futureFence","log":[]}"""
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/2145550100/pull" -> {
                        pullBodies += request.body.readUtf8()
                        pullCount.value = pullBodies.size
                        json(202, """{"ok":true}""")
                    }

                    path == "/api/gates/2145550100/residents" ->
                        json(200, """{"rows":[],"cache":{"exists":true}}""")

                    path == "/api/gates/2145550100/job" -> json(200, jobJson.get())

                    path == "/api/gates/2145550100/transactions?limit=500" ->
                        json(200, """{"rows":[],"hasMore":false}""")

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"cameras":[]}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"minutes":{}}""")

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        val sseEvents = MutableSharedFlow<GateStreamEvent>(extraBufferCapacity = 16)
        val sseClient = object : GateEventStream {
            override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = sseEvents
            override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel("2145550100", api, storage, sseClient = sseClient, pollIntervalMs = 20L)
            .also { activeViewModels += it }
        vm.setGateCapabilities(GateConnTypes.DKS_CELLULAR, enabledSeries30Caps)
        vm.setActive(true)
        withTimeout(5_000) { sseEvents.subscriptionCount.first { it > 0 } }
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        // Active CHECK_PULL fence blocks Pull residents (both sheet and dialog) without calling API.
        vm.startPull("residents", fromJobDialog = false)
        assertTrue(vm.uiState.value.error.orEmpty().contains("The last send may still be running."))
        vm.startPull("residents", fromJobDialog = true)
        assertTrue(vm.liveState.value.jobActionError.orEmpty().contains("The last send may still be running."))
        assertTrue(pullBodies.isEmpty())

        // Pull transactions stays allowed during active fence.
        vm.startPull("transactions")
        withTimeout(5_000) { pullCount.first { it == 1 } }
        assertTrue(pullBodies.last().contains("transactions"))

        // CLOUD_PARTIAL_APPLY is not fenced even with a future accountFenceUntil.
        val partialJob = JobDto(
            state = "failed",
            what = "send",
            errorCode = JobErrorCode.CLOUD_PARTIAL_APPLY,
            recovery = CloudRecoveryAction.CHECK_PULL,
            accountFenceUntil = futureFence
        )
        sseEvents.emit(GateStreamEvent.JobUpdate(partialJob))
        withTimeout(5_000) { vm.liveState.first { it.job?.errorCode == JobErrorCode.CLOUD_PARTIAL_APPLY } }
        vm.startPull("residents")
        withTimeout(5_000) { pullCount.first { it == 2 } }
        assertTrue(pullBodies.last().contains("residents"))

        // EARLIER_SEND_ARRIVED_CHANGES_LEFT is not fenced even with a future accountFenceUntil.
        val changesLeftJob = JobDto(
            state = "failed",
            what = "send",
            sendResult = JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT,
            recovery = CloudRecoveryAction.CHECK_PULL,
            accountFenceUntil = futureFence
        )
        sseEvents.emit(GateStreamEvent.JobUpdate(changesLeftJob))
        withTimeout(5_000) {
            vm.liveState.first { it.job?.sendResult == JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT }
        }
        vm.startPull("residents")
        withTimeout(5_000) { pullCount.first { it == 3 } }
        assertTrue(pullBodies.last().contains("residents"))

        // Expired CHECK_PULL fence allows Pull residents.
        val expiredJob = JobDto(
            state = "failed",
            what = "send",
            errorCode = JobErrorCode.CLOUD_TRANSMIT_UNKNOWN,
            recovery = CloudRecoveryAction.CHECK_PULL,
            accountFenceUntil = pastFence
        )
        sseEvents.emit(GateStreamEvent.JobUpdate(expiredJob))
        withTimeout(5_000) { vm.liveState.first { it.job?.accountFenceUntil == pastFence } }
        vm.startPull("residents")
        withTimeout(5_000) { pullCount.first { it == 4 } }
        assertTrue(pullBodies.last().contains("residents"))
        assertEquals(4, pullBodies.size)
    }

    @Test
    fun confirmSendBlocksFailClosedWhenPreviewFenceIsActiveOrInvalid() = runOnMain(mainThread) {
        val sendHits = AtomicInteger(0)
        val futureFence = Instant.now().plusSeconds(300).toString()
        val hash = "d".repeat(64)
        val previewJson = AtomicReference(
            """{"diffHash":"$hash","changes":[],"checkGateFirst":true,"accountFenceUntil":"$futureFence","sendBlockers":[{"source":"dk_cloud","code":"CLOUD_OPERATION_FENCED","message":"Fenced"}]}"""
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/2145550100/residents" ->
                        json(200, """{"rows":[],"cache":{"exists":true,"edited":true,"conflicts":[]}}""")

                    path == "/api/gates/2145550100/send" && request.method == "GET" ->
                        json(200, previewJson.get())

                    path == "/api/gates/2145550100/send" && request.method == "POST" -> {
                        sendHits.incrementAndGet()
                        json(200, """{"ok":true}""")
                    }

                    path.startsWith("/api/gates/2145550100/data") ->
                        json(200, """{"transactions":{"updated":"2026-12-30T00:00:00Z","rows":[],"next":null}}""")

                    path == "/api/gates/2145550100/prefs" -> json(200, """{}""")

                    path == "/api/gates/2145550100/cameras" -> json(200, """{"settings":{"enabled":false}}""")

                    path == "/api/gates/2145550100/snapshots" -> json(200, """{"snapshots":{}}""")

                    path == "/api/gates/2145550100/job" -> json(200, """{"state":"idle","log":[]}""")

                    else -> json(404, """{"error":"not found"}""")
                }
            }
        }
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"c".repeat(64)}")
        val api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            baseUrl = "$baseUrl/"
        )
        val vm = StaffGateViewModel(
            gatePhone = "2145550100",
            api = api,
            sessionStorage = storage,
            sseClient = object : GateEventStream {
                override fun streamGateEvents(phone: String): Flow<GateStreamEvent> = emptyFlow()
                override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> = emptyFlow()
            }
        ).also { activeViewModels += it }
        vm.setGateCapabilities(
            GateConnTypes.DKS_CELLULAR,
            GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES30,
                serverInitiated = true,
                writesEnabled = true,
                supportsDkCloud = true
            ),
            dkCloudEnabled = true
        )
        vm.setActive(true)
        withTimeout(5_000) { vm.uiState.first { !it.loading } }

        vm.loadSendPreview()
        val activeConf = requireNotNull(
            withTimeout(5_000) { vm.uiState.first { it.sendConfirmation != null } }.sendConfirmation
        )
        vm.confirmSend(activeConf)
        assertEquals(0, sendHits.get())
        assertTrue(vm.uiState.value.error.orEmpty().contains("The last send may still be running."))
        assertNotNull(vm.uiState.value.sendConfirmation)

        // Invalid fence timestamp with CLOUD_OPERATION_FENCED fails closed.
        previewJson.set(
            """{"diffHash":"$hash","changes":[],"accountFenceUntil":"bad-ts","sendBlockers":[{"source":"dk_cloud","code":"CLOUD_OPERATION_FENCED","message":"Fenced"}]}"""
        )
        vm.loadSendPreview()
        val invalidConf = requireNotNull(
            withTimeout(5_000) {
                vm.uiState.first { it.sendConfirmation?.preview?.accountFenceUntil == "bad-ts" }
            }.sendConfirmation
        )
        vm.confirmSend(invalidConf)
        assertEquals(0, sendHits.get())
        assertEquals("Fenced", vm.uiState.value.error)
    }

    @Test
    fun awaitFenceExpiryCancelsStaleSleepDelayAndUnlocksAtWallDeadlineOnResume() = runTest {
        val deadlineMs = 120_000L
        var wallMs = 0L
        val requestedWaits = mutableListOf<Long>()
        val firstWaitStarted = CompletableDeferred<Unit>()
        val firstWaitRelease = CompletableDeferred<Unit>()

        // Initial launch before sleep requests ~120s based on wall time 0.
        val firstJob = launch {
            awaitFenceExpiry(
                targetMs = deadlineMs,
                clockMs = { wallMs },
                wait = { ms ->
                    requestedWaits += ms
                    firstWaitStarted.complete(Unit)
                    firstWaitRelease.await()
                }
            )
        }
        firstWaitStarted.await()
        assertEquals(listOf(120_050L), requestedWaits)

        // Simulate 90s deep sleep (wall clock advances while uptime delay paused), then resume BEFORE expiry.
        wallMs = 90_000L
        firstJob.cancelAndJoin()
        val resumedWaits = mutableListOf<Long>()
        val settledAt = awaitFenceExpiry(
            targetMs = deadlineMs,
            clockMs = { wallMs },
            wait = { ms ->
                resumedWaits += ms
                wallMs += ms
            }
        )
        assertEquals(listOf(30_050L), resumedWaits)
        assertTrue(settledAt >= deadlineMs)

        // Already-expired boundary (composition preceded expiry, effect starts after deadline) returns immediately.
        val immediateWaits = mutableListOf<Long>()
        val boundaryNow = awaitFenceExpiry(
            targetMs = deadlineMs,
            clockMs = { deadlineMs + 10L },
            wait = { ms -> immediateWaits += ms }
        )
        assertTrue(immediateWaits.isEmpty())
        assertEquals(deadlineMs + 10L, boundaryNow)
    }
}
