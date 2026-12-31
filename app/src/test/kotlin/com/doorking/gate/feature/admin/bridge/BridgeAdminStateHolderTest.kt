package com.doorking.gate.feature.admin.bridge

import app.cash.turbine.test
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.BridgeAdminLockRegistry
import com.doorking.gate.core.network.BridgeConfigTrialStatus
import com.doorking.gate.core.network.BridgeConsoleAuthApproveRequest
import com.doorking.gate.core.network.BridgeDeviceInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GithubBridgeOtaLatest
import com.doorking.gate.core.network.GithubBridgeOtaVariant
import com.doorking.gate.core.network.normalizeConsoleAuthCode
import com.doorking.gate.fakes.FakeSessionStorage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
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

class BridgeAdminStateHolderTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        com.doorking.gate.feature.admin.GateResourcesRegistry.resetAll()
        server.shutdown()
    }

    private fun createApi(): DoorkingApi {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        return ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
    }

    private fun jsonResponse(code: Int, body: String): MockResponse = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    private fun sampleBridge(id: String = "0011223344556677", firmware: String = "1.20.0", online: Boolean = true) =
        BridgeDeviceInfo(
            id = id,
            name = "North Gate Bridge",
            state = "assigned",
            online = online,
            serialReady = false,
            boardVariant = "p4-wifi6",
            chipRev = "1.0",
            keySource = "nvs_sw",
            firmware = firmware,
            features = listOf(
                "admin",
                "device_admin",
                "e220_config",
                "ota",
                "local_auth",
                "console_auth",
                "wifi",
                "ble"
            ),
            active = true,
            displayId = "0011-2233-4455-6677"
        )

    @Test
    fun oneClickSaveAndClaimConfiguresPollsPendingAndRegistersBridge() = runBlocking {
        val pendingCalls = AtomicInteger(0)
        val registerBody = AtomicReference<String?>(null)
        val progressUpdates = CopyOnWriteArrayList<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/pending/0011223344556677" -> {
                        val call = pendingCalls.incrementAndGet()
                        val ready = call >= 3
                        jsonResponse(
                            200,
                            """{"deviceId":"0011223344556677","ready":$ready,"alreadyRegistered":false,"boardVariant":"p4-wifi6","firmware":"1.20.1"}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges" && request.method == "POST" -> {
                        registerBody.set(request.body.readUtf8())
                        jsonResponse(
                            200,
                            """{"bridge":{"id":"0011223344556677","name":"Main Bridge","state":"assigned","online":true,"boardVariant":"p4-wifi6","firmware":"1.20.1","active":true,"displayId":"0011-2233-4455-6677"}}"""
                        )
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val api = createApi()
        val baselineLogin = com.doorking.gate.core.network.GateLoginDto(
            connType = com.doorking.gate.core.network.GateConnTypes.NETWORK_TCP,
            systemFamily = com.doorking.gate.core.network.GateSystemFamilies.SERIES30,
            revision = "login-r1"
        )
        com.doorking.gate.feature.admin.GateResourcesRegistry.forGate("2145550100").login
            .adoptSaveAnswer(baselineLogin, "login-r1")
        val controller = BridgeSaveAndClaimController(
            api = api,
            pollIntervalMs = 10L,
            postConfigureMaxWaitMs = 500L,
            alreadyConfiguredMaxWaitMs = 200L
        )
        var configured = false
        val result = controller.saveAndClaim(
            gatePhone = "2145550100",
            deviceId = "0011223344556677",
            name = "Main Bridge",
            claimCode = "ab12cd34",
            assign = true,
            needsConfigure = true,
            expectedRevision = "login-r1",
            onConfigure = { configured = true },
            onProgressText = { progressUpdates.add(it) }
        )

        assertTrue(configured)
        assertTrue(result is SaveAndClaimResult.Claimed)
        val claimed = result as SaveAndClaimResult.Claimed
        assertEquals("0011223344556677", claimed.bridge.id)
        assertTrue(claimed.assigned)
        assertEquals(3, pendingCalls.get())
        assertTrue(progressUpdates.any { it.contains("Waiting for bridge to connect to server") })

        val reqJson = ApiClientFactory.json.parseToJsonElement(
            checkNotNull(registerBody.get()) { "Expected captured register body" }
        ).jsonObject
        assertEquals("0011223344556677", reqJson["deviceId"]?.jsonPrimitive?.content)
        assertEquals("Main Bridge", reqJson["name"]?.jsonPrimitive?.content)
        assertEquals("AB12-CD34", reqJson["claimCode"]?.jsonPrimitive?.content)
        assertEquals(true, reqJson["assign"]?.jsonPrimitive?.boolean)
        assertEquals("login-r1", reqJson["expectedRevision"]?.jsonPrimitive?.content)
    }

    @Test
    fun oneClickSaveAndClaimStopsOnAlreadyRegistered() = runBlocking {
        val registerCalled = AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/pending/0011223344556677" ->
                        jsonResponse(200, """{"deviceId":"0011223344556677","ready":false,"alreadyRegistered":true}""")

                    path == "/api/gates/2145550100/bridges" && request.method == "POST" -> {
                        registerCalled.set(true)
                        jsonResponse(200, """{"bridge":null}""")
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val controller = BridgeSaveAndClaimController(createApi(), pollIntervalMs = 10L)
        val result = controller.saveAndClaim(
            gatePhone = "2145550100",
            deviceId = "0011223344556677",
            name = "Main Bridge",
            claimCode = "AB12-CD34",
            assign = false,
            needsConfigure = false,
            onConfigure = {}
        )

        assertEquals(SaveAndClaimResult.AlreadyRegistered, result)
        assertFalse(registerCalled.get())
    }

    @Test
    fun oneClickGithubOtaImportsStartsAndPollsReconnectUntilNewVersionOnline() = runBlocking {
        val otaStatusCalls = AtomicInteger(0)
        val listBridgeCalls = AtomicInteger(0)
        val importCalls = AtomicInteger(0)
        val startBody = AtomicReference<String?>(null)
        val statusSynced = AtomicReference<Pair<Boolean, String>?>(null)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/me" ->
                        jsonResponse(200, """{"username":"srvadmin","isServerAdmin":true}""")

                    path == "/api/bridge/ota-releases/github-import" && request.method == "POST" -> {
                        importCalls.incrementAndGet()
                        jsonResponse(
                            200,
                            """{"repo":"rouing/DKS-RS232-USB-BRIDGE","tag":"v1.20.1","version":"1.20.1","imported":[{"id":"rel-1201","version":"1.20.1","boardVariant":"p4-wifi6","sha256":"abc","sizeBytes":1024000}],"skipped":[]}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/ota/start" && request.method == "POST" -> {
                        startBody.set(request.body.readUtf8())
                        jsonResponse(
                            200,
                            """{"releaseId":"rel-1201","version":"1.20.1","boardVariant":"p4-wifi6","status":"starting"}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/ota/status" -> {
                        val n = otaStatusCalls.incrementAndGet()
                        val state = if (n < 2) "downloading" else "succeeded"
                        val pct = if (n < 2) 50 else 100
                        jsonResponse(
                            200,
                            """{"ota":{"deviceId":"0011223344556677","state":"$state","releaseId":"rel-1201","version":"1.20.1","boardVariant":"p4-wifi6","bytes":512000,"total":1024000,"percent":$pct,"restarting":true}}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges" && request.method == "GET" -> {
                        val n = listBridgeCalls.incrementAndGet()
                        val online = n >= 2
                        val fw = if (n >= 2) "1.20.1" else "1.20.0"
                        jsonResponse(
                            200,
                            """{"bridges":[{"id":"0011223344556677","name":"North Gate Bridge","state":"assigned","online":$online,"serialReady":true,"boardVariant":"p4-wifi6","firmware":"$fw","active":true,"displayId":"0011-2233-4455-6677"}]}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/status" -> {
                        jsonResponse(
                            200,
                            """{"firmware":"1.20.1","idf":"v6.1.1","boardVariant":"p4-wifi6","chipRev":"1.0","keySource":"nvs_sw","features":["admin","ota"],"uptimeS":12,"resetReason":"SW_RESET","serial":{"ready":true,"baud":19200,"rxBytes":10,"txBytes":20,"dropped":0,"usbVid":"10c4","usbPid":"ea60"},"radio":{"state":"ok","profileVerified":true},"config":{"configured":true,"linked":true,"lastChange":"none"}}"""
                        )
                    }

                    else -> jsonResponse(404, """{"error":"not found: $path"}""")
                }
            }
        }

        val api = createApi()
        val locks = BridgeAdminLockRegistry()
        val bridge = sampleBridge(firmware = "1.20.0")
        val latest = GithubBridgeOtaLatest(
            repo = "rouing/DKS-RS232-USB-BRIDGE",
            tag = "v1.20.1",
            version = "1.20.1",
            variants = listOf(
                GithubBridgeOtaVariant(
                    boardVariant = "p4-wifi6",
                    version = "1.20.1",
                    filename = "bridge-p4-wifi6.bin",
                    size = 1024000L,
                    sha256 = "abc",
                    alreadyImported = false
                )
            )
        )

        val started = startOneClickGithubOta(
            gatePhone = "2145550100",
            bridge = bridge,
            variant = latest.variants.first(),
            latest = latest,
            api = api,
            lockRegistry = locks
        )
        assertEquals("rel-1201", started.releaseId)
        assertEquals("1.20.1", started.targetVersion)
        assertEquals(1, importCalls.get())
        assertTrue(checkNotNull(startBody.get()) { "Expected captured start body" }.contains("rel-1201"))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = bridge,
            api = api,
            lockRegistry = locks,
            scope = scope,
            initialTab = BridgeAdminTab.OTA,
            initialOtaTargetVersion = started.targetVersion,
            onStatusSynced = { ready, fw -> statusSynced.set(ready to fw) },
            pollOtaDelayMs = 15L,
            pollReconnectDelayMs = 15L
        )

        try {
            holder.startOtaPolling()
            withTimeout(2_000L) {
                while (holder.state.value.waitingForOtaVersion != null || statusSynced.get() == null) {
                    delay(15L)
                }
            }
            assertEquals("1.20.1", holder.state.value.bridge.firmware)
            assertEquals(true to "1.20.1", statusSynced.get())
            assertTrue(holder.state.value.feedback?.text?.contains("1.20.1") == true)
            assertTrue(listBridgeCalls.get() in 2..BridgeAdminStateHolder.MAX_RECONNECT_POLLS)
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun boundedTrialPollingStopsImmediatelyOnDispose() = runBlocking {
        val trialPollCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/config" && request.method == "GET" ->
                        jsonResponse(
                            200,
                            """{"hostname":"bridge-old","netMode":"dhcp","ip":"","mask":"","gw":"","dns":"","serverHost":"gate.example.test","configured":true}"""
                        )

                    path == "/api/gates/2145550100/bridges/0011223344556677/config" && request.method == "PUT" ->
                        jsonResponse(200, """{"ok":true,"trialId":"trial-1","trialSeconds":300,"restarting":true}""")

                    path == "/api/gates/2145550100/bridges/0011223344556677/config/trial" -> {
                        trialPollCount.incrementAndGet()
                        jsonResponse(
                            200,
                            """{"status":"pending","trialId":"trial-1","trialSeconds":300,"remainingS":280}"""
                        )
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope,
            pollTrialDelayMs = 20L
        )

        try {
            holder.loadConfig()
            holder.updateConfigDraft { it.copy(hostname = "bridge-new") }
            val saved = holder.saveConfig()
            assertTrue(saved)
            assertEquals("pending", holder.state.value.trial?.status)

            withTimeout(1_000L) {
                while (trialPollCount.get() < 2) {
                    delay(10L)
                }
            }
            holder.dispose()
            val countAtDispose = trialPollCount.get()
            delay(100L)
            assertEquals(countAtDispose, trialPollCount.get())
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun consoleApproveNormalizesCodeLooksUpAndSubmitsUnlinkedClaimApproval() = runBlocking {
        val approveBody = AtomicReference<String?>(null)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/bridge/console-auth/ABCD-EFGH" && request.method == "GET" ->
                        jsonResponse(
                            200,
                            """{"code":"ABCD-EFGH","deviceId":"0011223344556677","deviceName":null,"boardVariant":"p4-eth","linked":false,"gatePhone":null,"status":"pending","expiresAt":"2026-12-16T12:00:00Z"}"""
                        )

                    path == "/api/bridge/console-auth/ABCD-EFGH/approve" && request.method == "POST" -> {
                        approveBody.set(request.body.readUtf8())
                        jsonResponse(200, """{"status":"approved","claimed":true,"gatesSent":2}""")
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val normalized = normalizeConsoleAuthCode("abcdefgh")
        assertEquals("ABCD-EFGH", normalized)
        assertNull(normalizeConsoleAuthCode("bad!"))

        val api = createApi()
        val info = api.getBridgeConsoleAuth(checkNotNull(normalized) { "Expected normalized console auth code" })
        assertEquals("0011223344556677", info.deviceId)
        assertFalse(info.linked)

        val reply = api.approveBridgeConsoleAuth(
            normalized,
            BridgeConsoleAuthApproveRequest(approve = true, gatePhone = "2145550100", name = "Main Gate Bridge")
        )
        assertEquals("approved", reply.status)
        assertEquals(true, reply.claimed)
        assertEquals(2, reply.gatesSent)

        val sent = ApiClientFactory.json.parseToJsonElement(
            checkNotNull(approveBody.get()) { "Expected captured approve body" }
        ).jsonObject
        assertEquals(true, sent["approve"]?.jsonPrimitive?.boolean)
        assertEquals("2145550100", sent["gatePhone"]?.jsonPrimitive?.content)
        assertEquals("Main Gate Bridge", sent["name"]?.jsonPrimitive?.content)
    }

    @Test
    fun serverOnlyOtaStatusPollingDoesNotStarveWhileBridgeWsLockIsHeld() = runBlocking {
        val otaPolled = CompletableDeferred<Unit>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/ota/status" -> {
                        otaPolled.complete(Unit)
                        jsonResponse(
                            200,
                            """{"ota":{"deviceId":"0011223344556677","state":"downloading","releaseId":"rel-1","version":"1.20.1","boardVariant":"p4-wifi6","bytes":100,"total":200,"percent":50,"restarting":false}}"""
                        )
                    }

                    path == "/api/admin/bridge-ota/releases?boardVariant=p4-wifi6&gatePhone=2145550100" ->
                        jsonResponse(200, """{"releases":[]}""")

                    path == "/api/bridge/ota-releases/github-latest" ->
                        jsonResponse(
                            200,
                            """{"repo":"rouing/DKS-RS232-USB-BRIDGE","tag":"v1.20.1","version":"1.20.1","variants":[]}"""
                        )

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val locks = BridgeAdminLockRegistry()
        val bridge = sampleBridge()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = bridge,
            api = createApi(),
            lockRegistry = locks,
            scope = scope,
            pollOtaDelayMs = 15L
        )

        val holdGate = CompletableDeferred<Unit>()
        val lockAcquired = CompletableDeferred<Unit>()
        val wsJob = scope.launch {
            locks.withLock(bridge.id) {
                lockAcquired.complete(Unit)
                holdGate.await()
            }
        }

        try {
            lockAcquired.await()
            assertTrue(locks.mutexFor(bridge.id).isLocked)

            // Server-only OTA load & polling must complete immediately even though bridge-WS mutex is held.
            withTimeout(1_000L) {
                holder.loadOtaData()
                otaPolled.await()
            }
            assertNotNull(holder.state.value.otaStatus)
            assertEquals("downloading", holder.state.value.otaStatus?.state)
            assertEquals(50, holder.state.value.otaStatus?.percent)
            assertTrue("WS lock should still be held", locks.mutexFor(bridge.id).isLocked)
        } finally {
            holdGate.complete(Unit)
            wsJob.join()
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun saveRadioSettingsDiffsAgainstLiveThenCachedBaseline() = runBlocking {
        val putBodies = CopyOnWriteArrayList<String>()
        var returnLive = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/radio" && request.method == "GET" -> {
                        val livePart = if (returnLive) {
                            ""","live":{"sf":8,"bw":125,"cr":1,"pwr":22,"netId":18,"txCh":0,"rxCh":0,"addr":1,"lbt":0,"key":0}"""
                        } else {
                            ""
                        }
                        jsonResponse(
                            200,
                            """{"readSupported":true,"radio":"rc9","cached":{"sf":7,"bw":125,"cr":1,"pwr":22,"netId":18,"txCh":0,"rxCh":0,"addr":1,"lbt":0,"key":0}$livePart}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/radio" && request.method == "PUT" -> {
                        putBodies.add(request.body.readUtf8())
                        jsonResponse(200, """{"ok":true,"results":[{"command":"AT+SF=9","ok":true,"reply":"OK"}]}""")
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/status" ->
                        jsonResponse(
                            200,
                            """{"firmware":"1.20.1","idf":"v6.1.1","boardVariant":"p4-wifi6","chipRev":"1.0","keySource":"nvs_sw","features":["admin","ota"],"uptimeS":12,"resetReason":"SW_RESET","serial":{"ready":true,"baud":19200,"rxBytes":10,"txBytes":20,"dropped":0,"usbVid":"10c4","usbPid":"ea60"},"radio":{"state":"ok","profileVerified":true},"config":{"configured":true,"linked":true,"lastChange":"none"}}"""
                        )

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope
        )
        try {
            holder.loadRadio()
            holder.setRadioAck(true)
            // Live sf is 8 while cached sf is 7: setting sf=7 must diff against live (8 -> 7) and emit sf=7 only.
            holder.updateRadioDraft { it.copy(sf = 7) }
            holder.saveRadioSettings()
            assertEquals(1, putBodies.size)
            val firstSent = ApiClientFactory.json.parseToJsonElement(putBodies[0]).jsonObject
            assertEquals(7, firstSent["sf"]?.jsonPrimitive?.int)
            assertNull(firstSent["bw"])

            // With live == null, diffing falls back to cached (sf=7): setting sf=7 is a no-op, sf=9 sends only sf=9.
            returnLive = false
            holder.loadRadio()
            holder.updateRadioDraft { it.copy(sf = 9) }
            holder.saveRadioSettings()
            assertEquals(2, putBodies.size)
            val secondSent = ApiClientFactory.json.parseToJsonElement(putBodies[1]).jsonObject
            assertEquals(9, secondSent["sf"]?.jsonPrimitive?.int)
            assertNull(secondSent["bw"])
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun saveRadioSettingsRefusesMoreThanEightChangesAndReportsNoChange() = runBlocking {
        val putCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/radio" && request.method == "GET" ->
                        jsonResponse(
                            200,
                            """{"readSupported":true,"radio":"rc9","cached":{"sf":7,"bw":125,"cr":1,"pwr":22,"netId":18,"txCh":0,"rxCh":0,"addr":1,"lbt":0,"key":0}}"""
                        )

                    path == "/api/gates/2145550100/bridges/0011223344556677/radio" && request.method == "PUT" -> {
                        putCount.incrementAndGet()
                        jsonResponse(200, """{"ok":true,"results":[]}""")
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope
        )
        try {
            holder.loadRadio()
            holder.setRadioAck(true)

            holder.saveRadioSettings()
            assertEquals(0, putCount.get())
            assertEquals(BridgeFeedbackSeverity.INFO, holder.state.value.feedback?.severity)
            assertEquals("No radio changes to save.", holder.state.value.feedback?.text)

            holder.updateRadioDraft {
                it.copy(sf = 8, bw = 250, cr = 2, pwr = 10, netId = 19, txCh = 1, rxCh = 1, addr = 2, lbt = 1)
            }
            holder.saveRadioSettings()
            assertEquals(0, putCount.get())
            assertEquals(BridgeFeedbackSeverity.ERROR, holder.state.value.feedback?.severity)
            assertTrue(holder.state.value.feedback?.text.orEmpty().contains("at most 8"))
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun runRadioAtCommandsValidatesBatchLimitsAndSubmitsNormalizedCommands() = runBlocking {
        val postedBodies = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/radio/at" && request.method == "POST" -> {
                        postedBodies.add(request.body.readUtf8())
                        jsonResponse(200, """{"ok":true,"results":[{"command":"AT+VER","ok":true,"reply":"1.0"}]}""")
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope
        )
        try {
            holder.updateAtText((1..9).joinToString("\n") { "AT+SF?" })
            holder.runRadioAtCommands()
            assertEquals(0, postedBodies.size)
            assertEquals(BridgeFeedbackSeverity.ERROR, holder.state.value.feedback?.severity)

            holder.updateAtText((1..6).joinToString("\n") { "AT+VER" })
            holder.runRadioAtCommands()
            assertEquals(0, postedBodies.size)
            assertEquals(BridgeFeedbackSeverity.ERROR, holder.state.value.feedback?.severity)

            holder.updateAtText((List(5) { "AT+VER" } + "AT+SF?").joinToString("\n"))
            holder.runRadioAtCommands()
            assertEquals(0, postedBodies.size)
            assertEquals(BridgeFeedbackSeverity.ERROR, holder.state.value.feedback?.severity)

            holder.updateAtText("at+ver\nAT+SF?")
            holder.runRadioAtCommands()
            assertEquals(1, postedBodies.size)
            val sent = ApiClientFactory.json.parseToJsonElement(postedBodies[0]).jsonObject
            val cmds = sent.getValue("commands").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(listOf("AT+VER", "AT+SF?"), cmds)
            assertEquals(BridgeFeedbackSeverity.SUCCESS, holder.state.value.feedback?.severity)
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun saveConfigPlainRestartWithoutTrialUpdatesConfigWithoutTrialOrStatusPolling() = runBlocking {
        val trialPollCount = AtomicInteger(0)
        val statusCount = AtomicInteger(0)
        val configGetCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/config" && request.method == "GET" -> {
                        configGetCount.incrementAndGet()
                        jsonResponse(
                            200,
                            """{"hostname":"bridge-old","netMode":"dhcp","ip":"","mask":"","gw":"","dns":"","serverHost":"gate.example.test","configured":true}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/config" && request.method == "PUT" ->
                        jsonResponse(200, """{"ok":true,"trialId":null,"trialSeconds":0,"restarting":true}""")

                    path == "/api/gates/2145550100/bridges/0011223344556677/config/trial" -> {
                        trialPollCount.incrementAndGet()
                        jsonResponse(200, """{"status":"none"}""")
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/status" -> {
                        statusCount.incrementAndGet()
                        jsonResponse(
                            200,
                            """{"firmware":"1.20.1","idf":"v6.1.1","boardVariant":"p4-wifi6","chipRev":"1.0","keySource":"nvs_sw","features":["admin","ota"],"uptimeS":12,"resetReason":"SW_RESET","serial":{"ready":true,"baud":19200,"rxBytes":10,"txBytes":20,"dropped":0,"usbVid":"10c4","usbPid":"ea60"},"radio":{"state":"ok","profileVerified":true},"config":{"configured":true,"linked":true,"lastChange":"none"}}"""
                        )
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope,
            pollTrialDelayMs = 20L
        )
        try {
            holder.loadConfig()
            holder.updateConfigDraft { it.copy(hostname = "bridge-new") }
            assertTrue(holder.saveConfig())
            delay(80L)
            assertEquals(0, trialPollCount.get())
            assertNull(holder.state.value.trial)
            assertEquals("bridge-new", holder.state.value.config?.hostname)
            assertEquals(holder.state.value.config, holder.state.value.configDraft)
            assertEquals(BridgeFeedbackSeverity.SUCCESS, holder.state.value.feedback?.severity)
            assertEquals("Settings saved. The bridge is restarting.", holder.state.value.feedback?.text)
            assertEquals(1, configGetCount.get())
            assertEquals(0, statusCount.get())
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun trialOutcomeMapsNoneRevertedAndTimedOut() {
        val (noneSev, noneMsg) = BridgeAdminStateHolder.trialOutcome(BridgeConfigTrialStatus(status = "none"))
        assertEquals(BridgeFeedbackSeverity.WARNING, noneSev)
        assertTrue(noneMsg.contains("No settings trial"))

        val (revSev, revMsg) = BridgeAdminStateHolder.trialOutcome(BridgeConfigTrialStatus(status = "reverted"))
        assertEquals(BridgeFeedbackSeverity.WARNING, revSev)
        assertTrue(revMsg.contains("reverted"))

        val (toSev, toMsg) = BridgeAdminStateHolder.trialOutcome(BridgeConfigTrialStatus(status = "timed_out"))
        assertEquals(BridgeFeedbackSeverity.WARNING, toSev)
        assertTrue(toMsg.contains("timed out"))
    }

    @Test
    fun otaPollingStopsAfterMaxOtaPollsAndSetsTimeoutWarning() = runBlocking {
        val pollCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/ota/status" -> {
                        pollCount.incrementAndGet()
                        jsonResponse(
                            200,
                            """{"ota":{"deviceId":"0011223344556677","state":"downloading","bytes":100,"total":1000,"percent":10}}"""
                        )
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope,
            initialOtaTargetVersion = "1.21.0",
            pollOtaDelayMs = 1L,
            pollOtaMaxBackoffMs = 1L,
            pollOtaMaxPolls = 5
        )
        try {
            holder.startOtaPolling()
            withTimeout(10_000L) {
                while (holder.state.value.waitingForOtaVersion != null) {
                    delay(10L)
                }
            }
            assertEquals(5, pollCount.get())
            assertEquals(BridgeFeedbackSeverity.WARNING, holder.state.value.feedback?.severity)
            assertTrue(holder.state.value.feedback?.text.orEmpty().contains("Stopped waiting"))
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun abortOtaCancelsActiveOtaAndReconnectPollJobs() = runBlocking {
        val otaPollCount = AtomicInteger(0)
        val reconnectPollCount = AtomicInteger(0)
        val abortCalled = AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/ota/status" -> {
                        otaPollCount.incrementAndGet()
                        jsonResponse(
                            200,
                            """{"ota":{"deviceId":"0011223344556677","state":"downloading","bytes":100,"total":1000,"percent":10}}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges" -> {
                        reconnectPollCount.incrementAndGet()
                        jsonResponse(200, """{"bridges":[]}""")
                    }

                    path == "/api/gates/2145550100/bridges/0011223344556677/ota/abort" && request.method == "POST" -> {
                        abortCalled.set(true)
                        jsonResponse(200, """{"ok":true}""")
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope,
            initialOtaTargetVersion = "1.21.0",
            pollOtaDelayMs = 20L,
            pollReconnectDelayMs = 20L
        )
        try {
            holder.startOtaPolling()
            holder.startReconnectPolling("1.21.0")
            withTimeout(10_000L) {
                while (otaPollCount.get() < 1 || reconnectPollCount.get() < 1) {
                    delay(10L)
                }
            }
            holder.abortOta()
            assertTrue(abortCalled.get())
            val otaCountAfterAbort = otaPollCount.get()
            val reconnectCountAfterAbort = reconnectPollCount.get()
            delay(80L)
            assertEquals(otaCountAfterAbort, otaPollCount.get())
            assertEquals(reconnectCountAfterAbort, reconnectPollCount.get())
            assertNull(holder.state.value.waitingForOtaVersion)
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun grantAndBreakGlassDoNotPublishIfUserSwitchesTabsWhileInFlight() = runBlocking {
        // The server delays each reply so the tab switch lands while the request is in flight.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/local-auth-grant" &&
                        request.method == "POST" ->
                        jsonResponse(
                            200,
                            """{"grantId":"g1","username":"grant_u","password":"grant_p","ttlS":300,"expiresAt":"2026-12-18T00:00:00Z"}"""
                        )
                            .setBodyDelay(400L, TimeUnit.MILLISECONDS)

                    path == "/api/gates/2145550100/bridges/0011223344556677/local-user/reveal" &&
                        request.method == "POST" ->
                        jsonResponse(
                            200,
                            """{"username":"admin","password":"bg_p","generation":1,"revealedAt":"2026-12-18T00:00:00Z"}"""
                        )
                            .setBodyDelay(400L, TimeUnit.MILLISECONDS)

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(online = false),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = scope,
            initialTab = BridgeAdminTab.DEVICE
        )
        try {
            val bgJob = launch { holder.revealBreakGlass() }
            withTimeout(10_000L) { while (!holder.state.value.breakGlassBusy) delay(5L) }
            holder.selectTab(BridgeAdminTab.STATUS)
            withTimeout(10_000L) { bgJob.join() }
            assertFalse(holder.state.value.breakGlassBusy)
            assertNull(holder.state.value.breakGlassResult)

            val onlineHolder = BridgeAdminStateHolder(
                gatePhone = "2145550100",
                initialBridge = sampleBridge(online = true),
                api = createApi(),
                lockRegistry = BridgeAdminLockRegistry(),
                scope = scope,
                initialTab = BridgeAdminTab.DEVICE
            )
            try {
                val grantJob = launch { onlineHolder.issueLocalAuthGrant() }
                withTimeout(10_000L) { while (!onlineHolder.state.value.grantBusy) delay(5L) }
                onlineHolder.selectTab(BridgeAdminTab.STATUS)
                withTimeout(10_000L) { grantJob.join() }
                assertFalse(onlineHolder.state.value.grantBusy)
                assertNull(onlineHolder.state.value.grantResult)

                // Control: with no tab switch the same request does publish, so the checks above are not vacuous.
                onlineHolder.selectTab(BridgeAdminTab.DEVICE)
                withTimeout(10_000L) { onlineHolder.issueLocalAuthGrant() }
                assertEquals("grant_u", onlineHolder.state.value.grantResult?.username)
            } finally {
                onlineHolder.dispose()
            }
        } finally {
            holder.dispose()
            scope.cancel()
        }
    }

    @Test
    fun otaDataPassesGatePhoneAndAllowsGateAdminGithubImport() = runTest {
        val requestedPaths = CopyOnWriteArrayList<String>()
        val githubImportCalls = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                requestedPaths.add("${request.method} $path")
                return when {
                    path == "/api/gates/2145550100/bridges/0011223344556677/ota/status" ->
                        jsonResponse(200, """{"ota":{"deviceId":"0011223344556677","state":"idle"}}""")

                    path == "/api/admin/bridge-ota/releases?boardVariant=p4-wifi6&gatePhone=2145550100" ->
                        jsonResponse(
                            200,
                            """{"releases":[{"id":"rel-g1","version":"1.20.1","boardVariant":"p4-wifi6","sha256":"abc","sizeBytes":1024,"createdAt":"2026-12-29T00:00:00Z","gatePhone":"2145550100","source":"custom"}]}"""
                        )

                    path == "/api/bridge/ota-releases/github-latest" ->
                        jsonResponse(
                            200,
                            """{"repo":"rouing/DKS-RS232-USB-BRIDGE","tag":"v1.21.0","version":"1.21.0","variants":[{"boardVariant":"p4-wifi6","version":"1.21.0","alreadyImported":false}]}"""
                        )

                    path == "/api/me" ->
                        jsonResponse(200, """{"username":"gateadmin","isServerAdmin":false}""")

                    path == "/api/bridge/ota-releases/github-import" -> {
                        githubImportCalls.incrementAndGet()
                        jsonResponse(
                            200,
                            """{"imported":[{"id":"rel-gh","version":"1.21.0","boardVariant":"p4-wifi6","sha256":"abc","sizeBytes":1024,"createdAt":"2026-12-29T00:00:00Z","source":"github"}],"skipped":[]}"""
                        )
                    }

                    path == "/api/gates/2145550100/bridges/ota/releases" && request.method == "POST" ->
                        jsonResponse(
                            201,
                            """{"release":{"id":"rel-custom","version":"1.21.1","boardVariant":"p4-wifi6","sha256":"def","sizeBytes":2048,"createdAt":"2026-12-29T00:00:00Z","gatePhone":"2145550100","source":"custom"}}"""
                        )

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = backgroundScope,
            initialTab = BridgeAdminTab.OTA
        )
        try {
            holder.loadOtaData()
            assertFalse(holder.state.value.isServerAdmin)
            assertTrue(
                requestedPaths.contains("GET /api/admin/bridge-ota/releases?boardVariant=p4-wifi6&gatePhone=2145550100")
            )

            holder.importGithubLatest()
            assertEquals(1, githubImportCalls.get())
            assertEquals(BridgeFeedbackSeverity.SUCCESS, holder.state.value.feedback?.severity)

            holder.uploadGateCustomOta(version = "1.21.1", binaryBase64 = "AQID", notes = "Custom gate build")
            assertTrue(requestedPaths.contains("POST /api/gates/2145550100/bridges/ota/releases"))
            assertFalse(holder.state.value.customOtaBusy)
            assertEquals(BridgeFeedbackSeverity.SUCCESS, holder.state.value.feedback?.severity)
        } finally {
            holder.dispose()
        }
    }

    @Test
    fun startOneClickGithubOtaImportsUnimportedForGateAdminAndSkipsWhenAlreadyImported() = runTest {
        val importCalls = AtomicInteger(0)
        val startCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/me" -> jsonResponse(200, """{"username":"gateadmin","isServerAdmin":false}""")

                "/api/bridge/ota-releases/github-import" -> {
                    importCalls.incrementAndGet()
                    jsonResponse(
                        200,
                        """{"imported":[{"id":"rel-gh","version":"1.20.1","boardVariant":"p4-wifi6","sha256":"abc","sizeBytes":1024,"createdAt":"2026-12-29T00:00:00Z","source":"github"}],"skipped":[]}"""
                    )
                }

                "/api/gates/2145550100/bridges/0011223344556677/ota/start" -> {
                    startCalls.incrementAndGet()
                    jsonResponse(
                        200,
                        """{"releaseId":"rel-existing","version":"1.20.1","boardVariant":"p4-wifi6","status":"starting"}"""
                    )
                }

                else -> jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val api = createApi()
        val locks = BridgeAdminLockRegistry()
        val latest = GithubBridgeOtaLatest(
            repo = "rouing/DKS-RS232-USB-BRIDGE",
            tag = "v1.20.1",
            version = "1.20.1"
        )
        val missingVariant = GithubBridgeOtaVariant(
            boardVariant = "p4-wifi6",
            version = "1.20.1",
            alreadyImported = false,
            releaseId = null
        )
        val importedResult = startOneClickGithubOta("2145550100", sampleBridge(), missingVariant, latest, api, locks)
        assertEquals("rel-gh", importedResult.releaseId)
        assertEquals(1, importCalls.get())
        assertEquals(1, startCalls.get())

        val importedVariant = GithubBridgeOtaVariant(
            boardVariant = "p4-wifi6",
            version = "1.20.1",
            alreadyImported = true,
            releaseId = "rel-existing"
        )
        val result = startOneClickGithubOta("2145550100", sampleBridge(), importedVariant, latest, api, locks)
        assertEquals("rel-existing", result.releaseId)
        assertEquals(1, importCalls.get())
        assertEquals(2, startCalls.get())
    }

    @Test
    fun coredumpBusyResetsOnCancellation() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/gates/2145550100/bridges/0011223344556677/admin/coredump") {
                    started.complete(Unit)
                    release.await(5, TimeUnit.SECONDS)
                    return jsonResponse(200, """{"ok":true}""")
                }
                return jsonResponse(404, """{"error":"not found"}""")
            }
        }

        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = backgroundScope
        )
        try {
            holder.state.test {
                assertFalse(awaitItem().coredumpBusy)
                val job = launch(Dispatchers.IO) { holder.downloadCoredumpBytes() }
                assertTrue(awaitItem().coredumpBusy)
                started.await()
                job.cancel()
                job.join()
                assertFalse(awaitItem().coredumpBusy)
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            release.countDown()
            holder.dispose()
        }
    }

    @Test
    fun failedCustomOtaUploadPreservesDraftAndNonServerAdminCannotUploadGlobal() = runTest {
        val uploadCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path == "/api/gates/2145550100/bridges/ota/releases" && request.method == "POST" -> {
                        uploadCalls.incrementAndGet()
                        jsonResponse(500, """{"error":"upload rejected"}""")
                    }

                    path == "/api/admin/bridge-ota/releases" && request.method == "POST" -> {
                        uploadCalls.incrementAndGet()
                        jsonResponse(201, """{"release":{"id":"rel-global","version":"1.22.0"}}""")
                    }

                    else -> jsonResponse(404, """{"error":"not found"}""")
                }
            }
        }

        val holder = BridgeAdminStateHolder(
            gatePhone = "2145550100",
            initialBridge = sampleBridge(),
            api = createApi(),
            lockRegistry = BridgeAdminLockRegistry(),
            scope = backgroundScope,
            initialTab = BridgeAdminTab.OTA,
            initialIsServerAdmin = false
        )
        try {
            holder.updateCustomOtaVersion("1.22.0")
            holder.updateCustomOtaNotes("Test notes")
            holder.updateCustomOtaFile("content://fw/build.bin", "build.bin")
            holder.updateCustomOtaGlobal(true)
            assertFalse(holder.state.value.customOtaGlobal)

            // Non-server-admin global upload is refused without hitting the server.
            holder.uploadGateCustomOta(version = "1.22.0", binaryBase64 = "AQID", global = true)
            assertEquals(0, uploadCalls.get())
            assertNotNull(holder.state.value.customOtaError)
            assertEquals("1.22.0", holder.state.value.customOtaVersion)
            assertEquals("Test notes", holder.state.value.customOtaNotes)
            assertEquals("content://fw/build.bin", holder.state.value.customOtaUri)
            assertEquals("build.bin", holder.state.value.customOtaFileName)

            // Failed gate-scoped upload preserves the draft fields.
            holder.uploadGateCustomOta(version = "1.22.0", binaryBase64 = "AQID", global = false)
            assertEquals(1, uploadCalls.get())
            assertFalse(holder.state.value.customOtaBusy)
            assertNotNull(holder.state.value.customOtaError)
            assertEquals("1.22.0", holder.state.value.customOtaVersion)
            assertEquals("Test notes", holder.state.value.customOtaNotes)
            assertEquals("content://fw/build.bin", holder.state.value.customOtaUri)
            assertEquals("build.bin", holder.state.value.customOtaFileName)
        } finally {
            holder.dispose()
        }
    }
}
