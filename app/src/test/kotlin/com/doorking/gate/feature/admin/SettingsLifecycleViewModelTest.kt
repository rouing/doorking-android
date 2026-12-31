package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.fakes.FakeSessionStorage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsLifecycleViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var server: MockWebServer
    private lateinit var api: DoorkingApi

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(
            initialServerUrl = baseUrl,
            initialToken = "dks_${"a".repeat(64)}"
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

    private fun awaitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.runCurrent()
            if (predicate()) return
            Thread.sleep(10)
        }
        testDispatcher.scheduler.runCurrent()
    }

    private fun series30Login(
        connType: String = GateConnTypes.DKS_CELLULAR,
        dksUser: String = "alice",
        dksPhone: String = "2145550199",
        revision: String = "rev-1",
        boardModel: String? = "1835",
        dkCloudEnabled: Boolean = false,
        dkCloudEntrySystemId: String? = null
    ) = GateLoginDto(
        dksUser = dksUser,
        dksPasswordSet = true,
        connType = connType,
        systemFamily = GateSystemFamilies.SERIES30,
        boardModel = boardModel,
        dksPhone = dksPhone,
        dkCloudEnabled = dkCloudEnabled,
        dkCloudEntrySystemId = dkCloudEntrySystemId,
        capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true,
            supportsMemPlus = false,
            serialBauds = listOf(9600, 19200)
        ),
        revision = revision
    )

    @Test
    fun loginSave200AdoptsAnswerClearsSecretsAndSendsExpectedRevision() = runTest(testDispatcher) {
        val vm = EditGateDkCloudViewModel()
        val initial = series30Login(revision = "rev-1")
        GateResourcesRegistry.forGate("2145550100").login.adoptSaveAnswer(initial, initial.revision)
        vm.applyLoadedLogin(initial)
        vm.editField(GateLoginField.DKS_PASSWORD, "new-secret")

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"dksUser":"alice","dksPasswordSet":true,"connType":"dks_cellular","systemFamily":"series30","boardModel":"1835","dksPhone":"2145550199","dkCloudEnabled":false,"revision":"rev-2","capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                )
        )

        vm.saveConnection(
            api = api,
            gatePhone = "2145550100",
            savedLabel = "Saved"
        )
        awaitUntil { !vm.state.value.saving }

        val putReq = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val putJson = ApiClientFactory.json.parseToJsonElement(putReq.body.readUtf8()).jsonObject
        assertEquals("rev-1", putJson["expectedRevision"]?.jsonPrimitive?.content)
        assertEquals("new-secret", putJson["dksPassword"]?.jsonPrimitive?.content)

        // Secrets never enter saved or remain in effectiveForm.
        assertNull(vm.state.value.lifecycle.saved[GateLoginField.DKS_PASSWORD])
        assertEquals("", vm.state.value.effectiveForm.dksPassword)
        assertEquals("rev-2", vm.state.value.savedLogin?.revision)
        assertEquals("rev-2", vm.state.value.lifecycle.revision)
        assertEquals("Saved", vm.state.value.saveMessage)
    }

    @Test
    fun soapToSoapSwitchDoesNotSendUntouchedCredentialsOrPhone() = runTest(testDispatcher) {
        val vm = EditGateDkCloudViewModel()
        val initial = series30Login(
            connType = GateConnTypes.DKS_CELLULAR,
            dksUser = "old-user",
            dksPhone = "2145550188",
            revision = "rev-1"
        )
        GateResourcesRegistry.forGate("2145550100").login.adoptSaveAnswer(initial, initial.revision)
        vm.applyLoadedLogin(initial)
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.IM_SERVER_MODEM)

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}""")
        )
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        awaitUntil { !vm.state.value.targetCapabilitiesLoading && vm.state.value.resolvedTargetCapabilities != null }
        server.takeRequest(5, TimeUnit.SECONDS)

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"dksUser":"other-admin-user","dksPasswordSet":true,"connType":"im_server_modem","systemFamily":"series30","boardModel":"1835","dksPhone":"2145550177","dkCloudEnabled":false,"revision":"rev-2","capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                )
        )

        vm.saveConnection(
            api = api,
            gatePhone = "2145550100",
            savedLabel = "Saved"
        )
        awaitUntil { !vm.state.value.saving }

        val putReq = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val putJson = ApiClientFactory.json.parseToJsonElement(putReq.body.readUtf8()).jsonObject
        assertEquals("im_server_modem", putJson["connType"]?.jsonPrimitive?.content)
        assertNull("Untouched dksUser must not be sent", putJson["dksUser"])
        assertNull("Untouched dksPhone must not be sent", putJson["dksPhone"])
        assertEquals("rev-1", putJson["expectedRevision"]?.jsonPrimitive?.content)
    }

    @Test
    fun leavingLocalSerialUnlocksMasterCodeImmediately() = runTest(testDispatcher) {
        val vm = EditGateDkCloudViewModel()
        vm.applyLoadedLogin(series30Login(connType = GateConnTypes.LOCAL_SERIAL))
        assertTrue(GateLoginField.MASTER_CODE in vm.state.value.lifecycle.lockedKeys)

        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.DKS_CELLULAR)
        assertFalse(GateLoginField.MASTER_CODE in vm.state.value.lifecycle.lockedKeys)

        vm.editField(GateLoginField.MASTER_CODE, "4321")
        assertEquals("4321", vm.state.value.lifecycle.edits[GateLoginField.MASTER_CODE])
        assertEquals("4321", vm.state.value.effectiveForm.masterCode)

        // External reload switching back to local_serial locks MASTER_CODE and drops edit.
        vm.applyLoadedLogin(series30Login(connType = GateConnTypes.LOCAL_SERIAL, revision = "rev-2"))
        // Still on DKS_CELLULAR edit, so MASTER_CODE remains unlocked.
        assertFalse(GateLoginField.MASTER_CODE in vm.state.value.lifecycle.lockedKeys)

        // Clearing the conn type edit back to saved local_serial re-locks MASTER_CODE.
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.LOCAL_SERIAL)
        assertTrue(GateLoginField.MASTER_CODE in vm.state.value.lifecycle.lockedKeys)
        assertFalse(GateLoginField.MASTER_CODE in vm.state.value.lifecycle.edits)
    }

    @Test
    fun loginSave202WithMismatchedJobIdTreatsResultAsUnknownAndReloads() = runTest(testDispatcher) {
        val vm = EditGateDkCloudViewModel()
        val initial = series30Login(revision = "rev-1")
        GateResourcesRegistry.forGate("2145550100").login.adoptSaveAnswer(initial, initial.revision)
        vm.applyLoadedLogin(initial)
        vm.editField(GateLoginField.MASTER_CODE, "9999")

        server.enqueue(
            MockResponse().setResponseCode(202).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"checking":true,"jobId":"job-expected","dksUser":"alice","dksPasswordSet":true,"connType":"dks_cellular","systemFamily":"series30","boardModel":"1835","dksPhone":"2145550199","dkCloudEnabled":false,"revision":"rev-2","capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                )
        )
        // Current job belongs to a DIFFERENT jobId, even though state is "done".
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"id":"job-other","state":"done"}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"dksUser":"alice","dksPasswordSet":true,"connType":"dks_cellular","systemFamily":"series30","boardModel":"1835","dksPhone":"2145550199","dkCloudEnabled":false,"revision":"rev-3","capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                )
        )

        vm.saveConnection(
            api = api,
            gatePhone = "2145550100",
            savedLabel = "Saved"
        )
        awaitUntil { !vm.state.value.saving }

        assertTrue(vm.state.value.saveMessage.orEmpty().contains("Lost track"))
        assertTrue(vm.state.value.lifecycle.submitted.isEmpty())
        assertEquals("rev-3", vm.state.value.lifecycle.revision)
    }

    @Test
    fun failedLoginPullToRefreshRecordsReloadError() = runTest(testDispatcher) {
        val vm = EditGateDkCloudViewModel()
        vm.applyLoadedLogin(series30Login(revision = "rev-1"))
        server.enqueue(
            MockResponse().setResponseCode(503).addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Server busy"}""")
        )
        val res = vm.loadLogin(api, "2145550100")
        assertNull(res)
        assertEquals(ReloadStatus.FAILED, vm.state.value.lifecycle.reloadStatus)
        assertTrue(vm.state.value.loginReloadError.orEmpty().contains("Server busy"))
        // failed reload does NOT block Save because server enforces expectedRevision.
        assertTrue(vm.state.value.lifecycle.canSave)
    }

    @Test
    fun boardSettingsPartialSaveReturnsRelayNamesToEditsAndPreventsOverlap() = runTest(testDispatcher) {
        val vm = BoardSettingsDraftViewModel()
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"revision":"p1","relayLabels":{"0":"Main"}}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"revision":"s1","fields":[{"key":"displayLine1","name":"Line 1","group":"Display","offset":0,"size":16,"value":"Old","gate":"Old","editable":true}]}"""
                )
        )
        vm.load(api, "2145550100", allNamedRelays = listOf(0), initial = true)
        assertEquals("s1", vm.state.value.settings.revision)
        assertEquals("p1", vm.state.value.relayNames.revision)

        vm.updateSettings { it.edit("displayLine1", "New Line") }
        vm.updateRelayNames { it.edit(0, "North") }

        val settingsStarted = CountDownLatch(1)
        val releaseSettings = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.method == "PUT" && request.path.orEmpty().endsWith("/settings") -> {
                    settingsStarted.countDown()
                    releaseSettings.await(5, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody("""{"changedBlocks":[1],"revision":"s2"}""")
                }

                request.method == "PUT" && request.path.orEmpty().endsWith("/prefs") ->
                    MockResponse().setResponseCode(409).addHeader("Content-Type", "application/json")
                        .setBody("""{"error":"Changed elsewhere","code":"SETTINGS_CHANGED"}""")

                request.method == "GET" && request.path.orEmpty().endsWith("/settings") ->
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody(
                            """{"revision":"s2","fields":[{"key":"displayLine1","name":"Line 1","group":"Display","offset":0,"size":16,"value":"New Line","gate":"Old","editable":true}]}"""
                        )

                else ->
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody("""{"revision":"p2","relayLabels":{"0":"East"}}""")
            }
        }

        vm.saveDraft(
            api = api,
            gatePhone = "2145550100",
            allNamedRelays = listOf(0),
            isSeries1812 = false,
            effectiveMaxRelays = 4,
            relayRangeErrors = emptyMap()
        )
        advanceUntilIdle()
        assertTrue(settingsStarted.await(5, TimeUnit.SECONDS))

        // Overlapping save attempt while in flight must be ignored.
        vm.saveRelayName(api, "2145550100", 0, listOf(0), isSeries1812 = false)
        assertEquals(mapOf(0 to "North"), vm.state.value.relayNames.submitted)

        releaseSettings.countDown()
        awaitUntil {
            !vm.state.value.settings.saving &&
                !vm.state.value.relayNames.saving &&
                vm.state.value.relayNames.revision == "p2"
        }

        // Settings succeeded; prefs returned 409 and reloaded relay 0 as "East" ( clears stale "North" edit).
        assertEquals("s2", vm.state.value.settings.revision)
        assertEquals("New Line", vm.state.value.settings.saved["displayLine1"])
        assertEquals("p2", vm.state.value.relayNames.revision)
        assertEquals("East", vm.state.value.relayNames.saved[0])
        assertTrue(vm.state.value.relayNames.edits.isEmpty())
        assertTrue(vm.state.value.relayNames.submitted.isEmpty())
    }

    @Test
    fun after409ReloadAndRetryPreservesOtherAdminsChangeAndDropsStaleDeviceList() = runTest(testDispatcher) {
        val vm = BoardSettingsDraftViewModel()
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"revision":"p1","relayLabels":{"0":"Main"},"deviceAssociation":[{"name":"Old","from":"1","to":"5"}]}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"revision":"s1","fields":[{"key":"fieldA","name":"A","group":"Display","offset":0,"size":8,"value":"a0","gate":"a0","editable":true},{"key":"fieldB","name":"B","group":"Display","offset":8,"size":8,"value":"b0","gate":"b0","editable":true}]}"""
                )
        )
        vm.load(api, "2145550100", allNamedRelays = listOf(0), initial = true)

        // Admin A edits fieldA and device association list.
        vm.updateSettings { it.edit("fieldA", "a1") }
        vm.updateDevices(listOf(DeviceRangeFormState("My Edit", "1", "9")))

        // Admin B already saved fieldB = "b_from_B" and a new device list; A's save gets 409.
        val putBodies = mutableListOf<String>()
        val retryPhase = java.util.concurrent.atomic.AtomicBoolean(false)
        val retryPutBodies = java.util.concurrent.ConcurrentLinkedQueue<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") -> {
                        if (!retryPhase.get()) {
                            MockResponse().setResponseCode(409).addHeader("Content-Type", "application/json")
                                .setBody("""{"error":"Changed elsewhere","code":"SETTINGS_CHANGED"}""")
                        } else {
                            retryPutBodies.add(request.body.readUtf8())
                            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                                .setBody("""{"changedBlocks":[1],"revision":"s3"}""")
                        }
                    }

                    request.method == "PUT" && path.endsWith("/prefs") ->
                        MockResponse().setResponseCode(409).addHeader("Content-Type", "application/json")
                            .setBody("""{"error":"Changed elsewhere","code":"SETTINGS_CHANGED"}""")

                    request.method == "GET" && path.endsWith("/settings") -> {
                        if (!retryPhase.get()) {
                            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                                .setBody(
                                    """{"revision":"s2","fields":[{"key":"fieldA","name":"A","group":"Display","offset":0,"size":8,"value":"a0","gate":"a0","editable":true},{"key":"fieldB","name":"B","group":"Display","offset":8,"size":8,"value":"b_from_B","gate":"b_from_B","editable":true}]}"""
                                )
                        } else {
                            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                                .setBody(
                                    """{"revision":"s3","fields":[{"key":"fieldA","name":"A","group":"Display","offset":0,"size":8,"value":"a1","gate":"a0","editable":true},{"key":"fieldB","name":"B","group":"Display","offset":8,"size":8,"value":"b_from_B","gate":"b_from_B","editable":true}]}"""
                                )
                        }
                    }

                    else ->
                        MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"revision":"p2","relayLabels":{"0":"Main"},"deviceAssociation":[{"name":"FromB","from":"10","to":"20"}]}"""
                            )
                }
            }
        }
        vm.saveDraft(api, "2145550100", listOf(0), isSeries1812 = false, effectiveMaxRelays = 4, emptyMap())
        awaitUntil { !vm.state.value.settings.saving && !vm.state.value.devices.saving && !vm.state.value.refreshing }

        // B's fieldB is adopted; A's fieldA survives (its base "a0" did not change); A's device list edit ended with notice.
        assertEquals("b_from_B", vm.state.value.settings.saved["fieldB"])
        assertEquals("a1", vm.state.value.settings.edits["fieldA"])
        assertTrue(vm.state.value.devices.edits.isEmpty())
        assertEquals("FromB", vm.state.value.devices.saved[DEVICE_ASSOC_KEY]?.firstOrNull()?.name)
        assertTrue(vm.state.value.loadError.orEmpty().contains("Device association edits were cleared"))

        // A saves again -> only fieldA with expectedRevision s2 is sent; B's fieldB survives!
        retryPhase.set(true)
        vm.saveDraft(api, "2145550100", listOf(0), isSeries1812 = false, effectiveMaxRelays = 4, emptyMap())
        awaitUntil { !vm.state.value.settings.saving && !vm.state.value.refreshing }

        val retryBody = ApiClientFactory.json.parseToJsonElement(
            requireNotNull(retryPutBodies.poll())
        ).jsonObject
        putBodies += "/settings"
        assertEquals("s2", retryBody["expectedRevision"]?.jsonPrimitive?.content)
        assertEquals("a1", retryBody["fieldA"]?.jsonPrimitive?.content)
        assertNull("Untouched fieldB must not be sent after 409 reload", retryBody["fieldB"])
        assertEquals("b_from_B", vm.state.value.settings.saved["fieldB"])
    }

    @Test
    fun delayedRelaySaveBlocksConcurrentDeviceSaveOnSharedPrefsResource() = runTest(testDispatcher) {
        val vm = BoardSettingsDraftViewModel()
        val prefsPuts = java.util.concurrent.atomic.AtomicInteger(0)
        val firstPutStarted = CountDownLatch(1)
        val releaseFirstPut = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.method == "GET" && request.path.orEmpty().endsWith("/settings") ->
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody("""{"revision":"s1","fields":[]}""")

                request.method == "GET" && request.path.orEmpty().endsWith("/prefs") ->
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody("""{"revision":"p1","relayLabels":{"0":"Main"},"deviceAssociation":[]}""")

                request.method == "PUT" && request.path.orEmpty().endsWith("/prefs") -> {
                    prefsPuts.incrementAndGet()
                    firstPutStarted.countDown()
                    releaseFirstPut.await(5, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                        .setBody("""{"revision":"p2","relayLabels":{"0":"North"},"deviceAssociation":[]}""")
                }

                else -> MockResponse().setResponseCode(404).setBody("""{"error":"not found"}""")
            }
        }

        vm.load(api, "2145550100", allNamedRelays = listOf(0), initial = true)
        vm.updateRelayNames { it.edit(0, "North") }
        vm.updateDevices(listOf(DeviceRangeFormState("Fobs", "1", "9")))

        vm.saveRelayName(api, "2145550100", 0, listOf(0), isSeries1812 = false)
        advanceUntilIdle()
        assertTrue(firstPutStarted.await(5, TimeUnit.SECONDS))
        assertTrue(vm.state.value.prefsSaving)

        // Attempting to save devices while relay PUT /prefs is in flight must be ignored.
        vm.saveDevices(api, "2145550100", listOf(0), isSeries1812 = false)
        assertEquals(1, prefsPuts.get())
        assertTrue(vm.state.value.devices.submitted.isEmpty())
        assertTrue(DEVICE_ASSOC_KEY in vm.state.value.devices.edits)

        releaseFirstPut.countDown()
        awaitUntil { !vm.state.value.prefsSaving }
        assertEquals(1, prefsPuts.get())
        assertEquals("p2", vm.state.value.relayNames.revision)
        assertEquals("p2", vm.state.value.devices.revision)
        assertEquals("North", vm.state.value.relayNames.saved[0])
        assertTrue(DEVICE_ASSOC_KEY in vm.state.value.devices.edits)
    }
}
