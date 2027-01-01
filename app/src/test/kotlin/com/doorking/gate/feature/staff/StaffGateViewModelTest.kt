package com.doorking.gate.feature.staff

import androidx.lifecycle.viewModelScope
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.CloudRecoveryAction
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateEventStream
import com.doorking.gate.core.network.GateStreamEvent
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.JobErrorCode
import com.doorking.gate.core.network.PortalStatusReply
import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.core.network.SendPreviewDto
import com.doorking.gate.core.network.SseHttpException
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.network.WorkingCopyCacheDto
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.fakes.awaitOnIo
import com.doorking.gate.fakes.runOnMain
import java.io.IOException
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
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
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

        val completeByLog = parseJobProgress(
            JobDto(
                state = "running",
                what = "transactions",
                log = listOf("5:25:10 PM  Receive Tran: 94% complete", "5:25:15 PM  Session Complete: Success")
            )
        )
        assertEquals(100, completeByLog.percent)
        assertTrue(completeByLog.isComplete)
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
        val outOfBand = parseJobProgress(
            JobDto(state = "failed", errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND)
        )
        assertTrue(outOfBand.isOutOfBandConflict)
        assertNull(outOfBand.recoveryAction)

        for (action in listOf(
            CloudRecoveryAction.OVERWRITE,
            CloudRecoveryAction.RETRY,
            CloudRecoveryAction.REPAIR_IN_PORTAL,
            CloudRecoveryAction.CHECK_PULL
        )) {
            val info = parseJobProgress(
                JobDto(state = "failed", errorCode = JobErrorCode.CLOUD_STATE_CONFLICT, recovery = action)
            )
            assertFalse(info.isOutOfBandConflict)
            assertEquals(action, info.recoveryAction)
        }

        val unknown = parseJobProgress(
            JobDto(
                state = "failed",
                errorCode = JobErrorCode.CLOUD_STATE_CONFLICT,
                recovery = CloudRecoveryAction.UNKNOWN
            )
        )
        assertFalse(unknown.isOutOfBandConflict)
        assertNull(unknown.recoveryAction)

        val outOfBandWithUnknownRecovery = parseJobProgress(
            JobDto(
                state = "failed",
                errorCode = JobErrorCode.BOARD_CHANGED_OUT_OF_BAND,
                recovery = CloudRecoveryAction.UNKNOWN
            )
        )
        assertFalse(outOfBandWithUnknownRecovery.isOutOfBandConflict)
        assertNull(outOfBandWithUnknownRecovery.recoveryAction)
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
}
