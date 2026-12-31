package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateAlertSettingsPatchDto
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.RepeatedDeniedRulePatchDto
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.fakes.awaitOnIo
import com.doorking.gate.fakes.runOnMain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
class ResourceOwnersAndContractsTest {
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var server: MockWebServer
    private lateinit var api: DoorkingApi

    @Before
    fun setUp() {
        Dispatchers.setMain(mainThread)
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(
            initialServerUrl = baseUrl,
            initialToken = "dks_${"c".repeat(64)}"
        )
        api = ApiClientFactory.createApi(
            ApiClientFactory.createOkHttp(storage, AuthEventBus()),
            "$baseUrl/"
        )
    }

    @After
    fun tearDown() {
        GateResourcesRegistry.resetAll()
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun editLifecycleO3SaveFailedUsesOriginalSubmittedBaseAndPrunesRevertedEdit() {
        // Admin A starts with [A], edits to [A'], submits.
        val initial = EditLifecycleState(
            saved = mapOf("list" to "[A]"),
            revision = "r1"
        )
        val (submitted, snap) = initial.edit("list", "[A']").submit()
        assertEquals(mapOf("list" to "[A']"), snap)
        assertEquals(mapOf("list" to "[A]"), submitted.submittedBases)

        // While PUT is in flight, reload brings [A,B] at r2.
        val afterReload = submitted.reloaded(mapOf("list" to "[A,B]"), newRevision = "r2")

        // Delayed 409/failure restores using original base [A] != [A,B] -> dropped with notice.
        val (failed, dropped) = afterReload.saveFailed(snap.keys).consumeDroppedNotice()
        assertTrue("Stale [A'] must be dropped when base changed underneath", failed.edits.isEmpty())
        assertTrue("list" in dropped)
        assertEquals("[A,B]", failed.effectiveValue("list"))

        // Typing old saved value back during a failing save leaves no no-op edit.
        val typedBack = submitted.edit("list", "[A]")
        val afterTypedBackFail = typedBack.saveFailed(snap.keys)
        assertTrue(afterTypedBackFail.edits.isEmpty())
    }

    @Test
    fun prefsVmBlocksWriteWithoutLoadedBaselineAndPreservesEditsAcross409() = runOnMain(mainThread) {
        val prefsVm = SystemSettingsPrefsViewModel()
        val putCount = AtomicInteger(0)
        var serverRev = "p1"
        var serverThreshold = 5
        var serverWindow = 10
        var failFirstGet = true

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().endsWith("/prefs") && request.method == "GET") {
                    if (failFirstGet) {
                        return MockResponse().setResponseCode(503).addHeader("Content-Type", "application/json")
                            .setBody("""{"error":"Temporarily unavailable"}""")
                    }
                    return MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody(
                            """{"revision":"$serverRev","alerts":{"repeatedDenied":{"enabled":true,"threshold":$serverThreshold,"windowMinutes":$serverWindow}}}"""
                        )
                }
                if (request.path.orEmpty().endsWith("/prefs") && request.method == "PUT") {
                    putCount.incrementAndGet()
                    val body = ApiClientFactory.json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val expected = body["expectedRevision"]?.jsonPrimitive?.content
                    if (expected != serverRev) {
                        return MockResponse().setResponseCode(409).addHeader("Content-Type", "application/json")
                            .setBody("""{"error":"Changed elsewhere","code":"SETTINGS_CHANGED"}""")
                    }
                    val rule = body["alerts"]?.jsonObject?.get("repeatedDenied")?.jsonObject
                    rule?.get("threshold")?.jsonPrimitive?.content?.toIntOrNull()?.let { serverThreshold = it }
                    rule?.get("windowMinutes")?.jsonPrimitive?.content?.toIntOrNull()?.let { serverWindow = it }
                    serverRev = "p${serverRev.drop(1).toInt() + 1}"
                    return MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody(
                            """{"revision":"$serverRev","alerts":{"repeatedDenied":{"enabled":true,"threshold":$serverThreshold,"windowMinutes":$serverWindow}}}"""
                        )
                }
                return MockResponse().setResponseCode(404)
            }
        }

        // First /prefs load fails -> NO PUT is possible.
        assertNull(prefsVm.load(api, "2145550100"))
        assertFalse(prefsVm.state.value.hasBaseline)
        val blocked = prefsVm.saveAlerts(
            api = api,
            gatePhone = "2145550100",
            patch = GateAlertSettingsPatchDto(repeatedDenied = RepeatedDeniedRulePatchDto(threshold = 9)),
            basedOn = prefsVm.state.value.revision,
            successMessage = "Saved"
        )
        assertTrue(blocked is ResourceSaveResult.Failed && blocked.missingBaseline)
        assertEquals(0, putCount.get())

        // Retry succeeds -> baseline loaded.
        failFirstGet = false
        assertNotNull(prefsVm.load(api, "2145550100"))
        assertTrue(prefsVm.state.value.hasBaseline)

        // Admin A edits threshold to 9; Admin B changes windowMinutes to 30 on server (p2).
        prefsVm.editAlertField(AlertRuleField.THRESHOLD, "9")
        serverWindow = 30
        serverRev = "p2"

        val conflict = prefsVm.saveAlerts(
            api = api,
            gatePhone = "2145550100",
            patch = GateAlertSettingsPatchDto(repeatedDenied = RepeatedDeniedRulePatchDto(threshold = 9)),
            basedOn = prefsVm.state.value.revision,
            successMessage = "Saved"
        )
        assertTrue(conflict is ResourceSaveResult.Conflict)
        // Reloaded p2: B's windowMinutes=30 adopted; A's threshold=9 survives!
        assertEquals("p2", prefsVm.state.value.revision)
        assertEquals("30", prefsVm.state.value.alertsLifecycle.saved[AlertRuleField.WINDOW_MINUTES])
        assertEquals("9", prefsVm.state.value.alertsLifecycle.edits[AlertRuleField.THRESHOLD])

        // A saves again -> both survive (server has threshold=9, windowMinutes=30).
        val ok = prefsVm.saveAlerts(
            api = api,
            gatePhone = "2145550100",
            patch = GateAlertSettingsPatchDto(repeatedDenied = RepeatedDeniedRulePatchDto(threshold = 9)),
            basedOn = prefsVm.state.value.revision,
            successMessage = "Saved"
        )
        assertTrue(ok is ResourceSaveResult.Ok)
        assertEquals(9, serverThreshold)
        assertEquals(30, serverWindow)
        assertEquals("p3", prefsVm.state.value.revision)
    }

    @Test
    fun versionedResourceIgnoresOlderGetArrivingAfterSave() = runOnMain(mainThread) {
        val getStarted = CountDownLatch(1)
        val releaseOldGet = CountDownLatch(1)
        val resource = VersionedResource<String>(revisionOf = { it.substringBefore(":") })

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"revision":"r1"}""")
        )
        resource.load(fetch = { "r1:initial" })
        assertEquals("r1", resource.state.value.revision)

        val oldGet = async {
            resource.load(
                fetch = {
                    getStarted.countDown()
                    awaitOnIo { releaseOldGet.await(5, TimeUnit.SECONDS) }
                    "r0:stale"
                }
            )
        }
        assertTrue(awaitOnIo { getStarted.await(5, TimeUnit.SECONDS) })

        val saveRes = resource.save(basedOn = "r1", write = { "r2:saved" }, fetch = { "r2:saved" })
        assertTrue(saveRes is ResourceSaveResult.Ok)
        assertEquals("r2:saved", resource.state.value.data)
        assertEquals("r2", resource.state.value.revision)

        releaseOldGet.countDown()
        val oldGetRes = oldGet.await()
        assertTrue(oldGetRes is ResourceLoadResult.Loaded && oldGetRes.revision == "r2")
        // Stale GET did NOT overwrite the adopted save answer.
        assertEquals("r2:saved", resource.state.value.data)
        assertEquals("r2", resource.state.value.revision)
    }

    @Test
    fun boardSettingsPasswordNeverEntersSavedAfterSaveAndFailedRefresh() = runOnMain(mainThread) {
        val vm = BoardSettingsDraftViewModel()
        var failNextGet = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.method == "GET" && request.path.orEmpty().endsWith("/settings") -> {
                    if (failNextGet) {
                        MockResponse().setResponseCode(503).addHeader("Content-Type", "application/json")
                            .setBody("""{"error":"offline"}""")
                    } else {
                        MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"revision":"s1","fields":[{"key":"boardPass","name":"Password","group":"Security","offset":0,"size":8,"value":"****","gate":"****","editable":true,"secret":true}]}"""
                            )
                    }
                }

                request.method == "GET" && request.path.orEmpty().endsWith("/prefs") ->
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody("""{"revision":"p1","relayLabels":{"0":"Main"}}""")

                request.method == "PUT" && request.path.orEmpty().endsWith("/settings") ->
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody("""{"changedBlocks":[1],"revision":"s2"}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        vm.load(api, "2145550100", allNamedRelays = listOf(0), initial = true)
        assertTrue("boardPass" in vm.state.value.settings.secretKeys)
        assertNull(vm.state.value.settings.saved["boardPass"])

        vm.updateSettings { it.edit("boardPass", "s3cr3t!") }
        failNextGet = true
        vm.saveDraft(api, "2145550100", listOf(0), isSeries1812 = false, effectiveMaxRelays = 4, emptyMap())

        // Wait for save + failed refresh to settle.
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline && (vm.state.value.settings.saving || vm.state.value.refreshing)) {
            kotlinx.coroutines.delay(15)
        }
        // Plaintext password must never exist in saved, edits, submitted, or effectiveValue.
        assertNull(vm.state.value.settings.saved["boardPass"])
        assertNull(vm.state.value.settings.edits["boardPass"])
        assertNull(vm.state.value.settings.submitted["boardPass"])
        assertNull(vm.state.value.settings.effectiveValue("boardPass"))
        assertEquals("s2", vm.state.value.settings.revision)
    }

    @Test
    fun loginDroppedNoticeFiresOnceAndConflictingConnTypeUnlocksIncomingFields() = runOnMain(mainThread) {
        val vm = EditGateDkCloudViewModel()
        val initial = GateLoginDto(
            dksUser = "alice",
            dksPasswordSet = true,
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            boardModel = "1835",
            dksPhone = "2145550199",
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES30,
                supportsDkCloud = true
            ),
            revision = "r1"
        )
        vm.applyLoadedLogin(initial)
        // Select RS232 locally (which hides netHost).
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.RS232)
        // Another admin switches saved connection to NETWORK_TCP.
        vm.applyLoadedLogin(initial.copy(connType = GateConnTypes.NETWORK_TCP, netHost = "192.0.2.5", revision = "r2"))

        // Conflicting CONN_TYPE edit ended; notice fired once; NET_HOST is NOT locked.
        assertFalse(GateLoginField.NET_HOST in vm.state.value.lifecycle.lockedKeys)
        assertTrue(vm.state.value.saveMessage.orEmpty().contains("Another admin changed"))

        vm.consumeSaveMessage()
        // Next reload with no new dropped edits must NOT repeat the notice.
        vm.applyLoadedLogin(initial.copy(connType = GateConnTypes.NETWORK_TCP, netHost = "192.0.2.6", revision = "r3"))
        assertNull(vm.state.value.saveMessage)
    }

    @Test
    fun registerBridgeAndAssignSendsExpectedRevisionAndReloadsOn201() = runOnMain(mainThread) {
        val postedBodies = mutableListOf<String>()
        var jobCalls = 0
        var loginRev = "login-r1"

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/bridges") && request.method == "POST" -> {
                        postedBodies += request.body.readUtf8()
                        loginRev = "login-r2"
                        MockResponse()
                            .setResponseCode(201)
                            .setBody("""{"bridge":{"id":"br-1","name":"North"},"revision":"login-r2"}""")
                    }

                    path.endsWith("/job") -> {
                        jobCalls += 1
                        MockResponse().setResponseCode(404)
                    }

                    path.endsWith("/login") -> {
                        MockResponse().setBody(
                            """{"connType":"serial_bridge","systemFamily":"series30","revision":"$loginRev","capabilities":{"systemFamily":"series30"}}"""
                        )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val vm = EditGateDkCloudViewModel()
        // Without a loaded login baseline, assign refuses to POST.
        vm.registerBridgeAndAssign(api, "2145550100", "br-1", "North", "ABCD-1234", basedOn = "r1")
        assertTrue(postedBodies.isEmpty())
        assertNotNull(vm.state.value.saveError)

        // Load baseline login (revision login-r1).
        vm.loadLogin(api, "2145550100")
        assertEquals("login-r1", vm.state.value.savedLogin?.revision)

        var doneCalled = false
        vm.registerBridgeAndAssign(api, "2145550100", "br-1", "North", "ABCD-1234", basedOn = "login-r1") {
            doneCalled = true
        }
        var tries = 0
        while (!doneCalled && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertTrue(doneCalled)
        assertEquals(0, jobCalls)
        assertEquals(1, postedBodies.size)
        val parsed = ApiClientFactory.json.parseToJsonElement(postedBodies.first()).jsonObject
        assertEquals("login-r1", parsed["expectedRevision"]?.jsonPrimitive?.content)
        assertEquals("true", parsed["assign"]?.jsonPrimitive?.content)
        assertEquals("Bridge claimed and assigned to this gate.", vm.state.value.saveMessage)
        assertEquals("login-r2", vm.state.value.savedLogin?.revision)
    }

    @Test
    fun syncSessionClearsResourcesOnSignOutAndAnotherUser() {
        val phone = "2145550100"
        GateResourcesRegistry.syncSession("https://server-a.example", "token-user-1")
        GateResourcesRegistry.forGate(phone).prefs.adoptSaveAnswer(
            com.doorking.gate.core.network.GatePrefsDto(
                relayLabels = mapOf("0" to "User1 Gate"),
                revision = "p1"
            ),
            "p1"
        )
        assertEquals("p1", GateResourcesRegistry.forGate(phone).prefs.state.value.revision)

        // Sign out clears cached resources.
        GateResourcesRegistry.syncSession("https://server-a.example", null)
        assertNull(GateResourcesRegistry.forGate(phone).prefs.state.value.revision)
        assertFalse(GateResourcesRegistry.forGate(phone).prefs.state.value.hasBaseline)

        // Sign in as another user on same server still has empty baseline.
        GateResourcesRegistry.syncSession("https://server-a.example", "token-user-2")
        assertNull(GateResourcesRegistry.forGate(phone).prefs.state.value.data)
    }

    @Test
    fun syncSessionClearsResourcesForSamePhoneOnAnotherServer() {
        val phone = "2145550100"
        GateResourcesRegistry.syncSession("https://server-a.example", "token-1")
        GateResourcesRegistry.forGate(phone).login.adoptSaveAnswer(
            GateLoginDto(
                connType = GateConnTypes.NETWORK_TCP,
                systemFamily = GateSystemFamilies.SERIES30,
                netHost = "192.0.2.1",
                revision = "r1"
            ),
            "r1"
        )
        assertEquals("192.0.2.1", GateResourcesRegistry.forGate(phone).login.state.value.data?.netHost)

        // Same phone on a different server URL clears everything.
        GateResourcesRegistry.syncSession("https://server-b.example", "token-1")
        assertNull(GateResourcesRegistry.forGate(phone).login.state.value.data)
        assertNull(GateResourcesRegistry.forGate(phone).login.state.value.revision)
    }

    @Test
    fun lateInFlightLoadAndSaveAnswersAreDroppedAfterClear() = runOnMain(mainThread) {
        val phone = "2145550100"
        val resource = GateResourcesRegistry.forGate(phone).prefs
        resource.adoptSaveAnswer(
            com.doorking.gate.core.network.GatePrefsDto(
                relayLabels = mapOf("0" to "Old"),
                revision = "p1"
            ),
            "p1"
        )

        val getStarted = CountDownLatch(1)
        val putStarted = CountDownLatch(1)
        val releaseOldGet = CountDownLatch(1)
        val releaseOldPut = CountDownLatch(1)
        val oldGet = async {
            resource.load(
                fetch = {
                    getStarted.countDown()
                    awaitOnIo { releaseOldGet.await(5, TimeUnit.SECONDS) }
                    com.doorking.gate.core.network.GatePrefsDto(
                        relayLabels = mapOf("0" to "StaleGet"),
                        revision = "p-old-get"
                    )
                }
            )
        }
        val oldPut = async {
            resource.save(
                basedOn = resource.state.value.revision,
                write = {
                    putStarted.countDown()
                    awaitOnIo { releaseOldPut.await(5, TimeUnit.SECONDS) }
                    com.doorking.gate.core.network.GatePrefsDto(
                        relayLabels = mapOf("0" to "StalePut"),
                        revision = "p-old-put"
                    )
                },
                fetch = { com.doorking.gate.core.network.GatePrefsDto(revision = "p-old-get") }
            )
        }

        assertTrue(awaitOnIo { getStarted.await(5, TimeUnit.SECONDS) })
        assertTrue(awaitOnIo { putStarted.await(5, TimeUnit.SECONDS) })
        // Session ends / clears while both GET and PUT are in flight.
        GateResourcesRegistry.resetAll()
        releaseOldGet.countDown()
        releaseOldPut.countDown()

        val resetGetRes = oldGet.await()
        assertTrue(resetGetRes is ResourceLoadResult.Failed)
        val putResult = oldPut.await()
        assertTrue(putResult is ResourceSaveResult.Failed)
        // Old cleared resource instance remains completely empty.
        assertNull(resource.state.value.data)
        assertNull(resource.state.value.revision)
        // And the registry serves a clean fresh instance for the new session.
        assertNull(GateResourcesRegistry.forGate(phone).prefs.state.value.data)
    }

    @Test
    fun closingBoardSettingsKeepsSharedPrefsForStaffScreen() = runOnMain(mainThread) {
        val phone = "2145550100"
        val sharedPrefs = GateResourcesRegistry.forGate(phone).prefs
        sharedPrefs.adoptSaveAnswer(
            com.doorking.gate.core.network.GatePrefsDto(
                relayLabels = mapOf("0" to "Main Gate"),
                revision = "p7"
            ),
            "p7"
        )

        val boardVm = BoardSettingsDraftViewModel()
        val prefsVm = SystemSettingsPrefsViewModel()
        val loginVm = EditGateDkCloudViewModel()

        // Closing Board Settings / System Settings screens only clears their own edits.
        boardVm.clearDraft()
        prefsVm.reset()
        loginVm.clearDraft()

        // Shared GateResources.prefs remains intact for the Staff screen.
        assertEquals("p7", GateResourcesRegistry.forGate(phone).prefs.state.value.revision)
        assertEquals(
            "Main Gate",
            GateResourcesRegistry.forGate(phone).prefs.state.value.data?.relayLabels?.get("0")
        )
    }

    @Test
    fun resetDuringLoginPutDropsOldSessionAnswerAndKeepsNewSessionClean() = runOnMain(mainThread) {
        val phone = "2145550100"
        val putStarted = CountDownLatch(1)
        val releasePut = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/login") && request.method == "PUT" -> {
                        putStarted.countDown()
                        releasePut.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody(
                            """{"connType":"network_tcp","systemFamily":"series30","netHost":"192.0.2.99","revision":"old-r2","capabilities":{"systemFamily":"series30"}}"""
                        )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val vm = EditGateDkCloudViewModel()
        val initial = GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.1",
            revision = "old-r1",
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
        )
        GateResourcesRegistry.forGate(phone).login.adoptSaveAnswer(initial, initial.revision)
        vm.applyLoadedLogin(initial)
        vm.editField(GateLoginField.NET_HOST, "192.0.2.99")

        vm.saveConnection(
            api = api,
            gatePhone = phone,
            savedLabel = "Saved"
        )
        assertTrue(awaitOnIo { putStarted.await(5, TimeUnit.SECONDS) })

        // Session ends / switches while PUT /login is in flight.
        GateResourcesRegistry.resetAll()
        releasePut.countDown()
        // Allow coroutine to unwind after PUT returns.
        var tries = 0
        while (vm.state.value.saving && tries < 100) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }

        // Old session's delayed PUT answer MUST NOT populate the new session's GateResources.login.
        assertNull(GateResourcesRegistry.forGate(phone).login.state.value.data)
        assertNull(GateResourcesRegistry.forGate(phone).login.state.value.revision)
    }
}
