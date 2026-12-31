package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.AlertExtraRecipient
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateAlertSettings
import com.doorking.gate.core.network.GateAlertSettingsPatchDto
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GatePrefsPatchDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.fakes.awaitOnIo
import com.doorking.gate.fakes.runOnMain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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

/**
 * Contract tests across every editable form:
 * 1. Connection form (`EditGateDkCloudViewModel`)
 * 2. Bridge activation (`EditGateDkCloudViewModel.activateBridge`)
 * 3. System Settings prefs/alerts (`SystemSettingsPrefsViewModel`)
 * 4. Board Settings (`BoardSettingsDraftViewModel`)
 * 5. Staff Relay Rename (`StaffGateViewModel` via `GateResources.prefs`)
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FormRevisionContractsTest {
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var server: MockWebServer
    private lateinit var api: DoorkingApi

    private enum class FormKind {
        CONNECTION,
        BRIDGE_ACTIVATION,
        SYSTEM_PREFS_ALERTS,
        BOARD_SETTINGS,
        STAFF_RELAY_RENAME
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainThread)
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
    }

    @After
    fun tearDown() {
        GateResourcesRegistry.resetAll()
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun allFormsEnforceBasedOnRevisionGuardWithoutSendingStalePut() = runOnMain(mainThread) {
        val phone = "2145550100"
        val putCount = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT" || request.method == "POST") {
                    putCount += "${request.method} ${request.path}"
                }
                return MockResponse().setResponseCode(500)
            }
        }

        // Table covering all 5 forms explicitly so a missing form is immediately visible.
        FormKind.entries.forEach { form ->
            GateResourcesRegistry.resetAll()
            when (form) {
                FormKind.CONNECTION -> {
                    val vm = EditGateDkCloudViewModel()
                    val login = GateLoginDto(
                        connType = GateConnTypes.NETWORK_TCP,
                        systemFamily = GateSystemFamilies.SERIES30,
                        netHost = "192.0.2.1",
                        revision = "r1",
                        capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                            systemFamily = GateSystemFamilies.SERIES30
                        )
                    )
                    vm.applyLoadedLogin(login)
                    vm.editField(GateLoginField.NET_HOST, "192.0.2.9")
                    // Owner advances to r2 behind the form's back.
                    GateResourcesRegistry.forGate(phone).login.adoptSaveAnswer(
                        login.copy(netHost = "192.0.2.2", revision = "r2"),
                        "r2"
                    )
                    vm.saveConnection(api, phone, "Saved")
                    assertNotNull("Expected conflict error for $form", vm.state.value.saveError)
                }

                FormKind.BRIDGE_ACTIVATION -> {
                    val vm = EditGateDkCloudViewModel()
                    val login = GateLoginDto(
                        connType = GateConnTypes.NETWORK_TCP,
                        systemFamily = GateSystemFamilies.SERIES30,
                        revision = "r1",
                        capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                            systemFamily = GateSystemFamilies.SERIES30
                        )
                    )
                    vm.applyLoadedLogin(login)
                    GateResourcesRegistry.forGate(phone).login.adoptSaveAnswer(
                        login.copy(revision = "r2"),
                        "r2"
                    )
                    vm.activateBridge(api, phone, "br-2", "South", basedOn = "r1")
                    assertNotNull("Expected conflict error for $form", vm.state.value.saveError)
                }

                FormKind.SYSTEM_PREFS_ALERTS -> {
                    val owner = GateResourcesRegistry.forGate(phone).prefs
                    owner.adoptSaveAnswer(GatePrefsDto(revision = "p2"), "p2")
                    val vm = SystemSettingsPrefsViewModel()
                    vm.bindGate(phone)
                    var waited = 0
                    while (!vm.state.value.hasBaseline && waited < 100) {
                        delay(5L)
                        waited += 1
                    }
                    assertTrue("Expected baseline loaded for $form", vm.state.value.hasBaseline)
                    val res = vm.saveAlerts(
                        api = api,
                        gatePhone = phone,
                        patch = GateAlertSettingsPatchDto(
                            extraRecipients = listOf(AlertExtraRecipient(email = "c@example.com"))
                        ),
                        basedOn = "p1",
                        successMessage = "Added"
                    )
                    assertTrue("Expected Conflict for $form", res is ResourceSaveResult.Conflict)
                }

                FormKind.BOARD_SETTINGS -> {
                    val owner = GateResourcesRegistry.forGate(phone).prefs
                    owner.adoptSaveAnswer(GatePrefsDto(revision = "p2"), "p2")
                    val res = GateResourcesRegistry.forGate(phone).savePrefs(
                        api = api,
                        basedOn = "p1",
                        buildPatch = {
                            ApiClientFactory.patchJson.encodeToJsonElement(
                                GatePrefsPatchDto.serializer(),
                                GatePrefsPatchDto(expectedRevision = "p1")
                            ).jsonObject
                        }
                    )
                    assertTrue("Expected Conflict for $form", res is ResourceSaveResult.Conflict)
                }

                FormKind.STAFF_RELAY_RENAME -> {
                    val owner = GateResourcesRegistry.forGate(phone).prefs
                    owner.adoptSaveAnswer(GatePrefsDto(relayLabels = mapOf("0" to "East"), revision = "p2"), "p2")
                    val res = GateResourcesRegistry.forGate(phone).savePrefs(
                        api = api,
                        basedOn = "p1",
                        buildPatch = {
                            ApiClientFactory.patchJson.encodeToJsonElement(
                                GatePrefsPatchDto.serializer(),
                                GatePrefsPatchDto(relayLabels = mapOf("0" to "North"), expectedRevision = "p1")
                            ).jsonObject
                        }
                    )
                    assertTrue("Expected Conflict for $form", res is ResourceSaveResult.Conflict)
                }
            }
        }
        assertTrue("Expected zero writes sent when basedOn < owner revision: $putCount", putCount.isEmpty())
    }

    @Test
    fun activateBridgeFromTcpSendsOnlyConnTypeAndSelectedBridgeAndReloadsList() = runOnMain(mainThread) {
        val phone = "2145550100"
        val putBodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/login") && request.method == "PUT" -> {
                        putBodies += request.body.readUtf8()
                        MockResponse().setBody(
                            """{"connType":"serial_bridge","systemFamily":"series30","boardModel":"1835","bridge":{"id":"br-2","name":"South"},"revision":"r2","capabilities":{"systemFamily":"series30"}}"""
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
            boardModel = "1835",
            revision = "r1",
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
        )
        GateResourcesRegistry.forGate(phone).login.adoptSaveAnswer(initial, initial.revision)
        vm.applyLoadedLogin(initial)
        // Unrelated non-secret edit visible on both network_tcp and serial_bridge MUST NOT be sent.
        vm.editField(GateLoginField.BOARD_REVISION, "90")

        vm.activateBridge(api, phone, bridgeId = "br-2", bridgeLabel = "South", basedOn = "r1")
        var tries = 0
        while (vm.state.value.bridgeListReloadSeq == 0L && tries < 200) {
            delay(15L)
            tries += 1
        }

        assertEquals(1, putBodies.size)
        val json = ApiClientFactory.json.parseToJsonElement(putBodies.single()).jsonObject
        assertEquals("serial_bridge", json["connType"]?.jsonPrimitive?.content)
        assertEquals("br-2", json["bridgeDevice"]?.jsonPrimitive?.content)
        assertEquals("r1", json["expectedRevision"]?.jsonPrimitive?.content)
        assertNull("Unrelated boardRevision edit must NOT be sent", json["boardRevision"])
        assertEquals(1L, vm.state.value.bridgeListReloadSeq)
        assertEquals("90", vm.state.value.edits[GateLoginField.BOARD_REVISION])
        assertEquals("Gate now uses South.", vm.state.value.saveMessage)
    }

    @Test
    fun partial202ProfileCommitThenFailedCheckKeepsTypedSecretEdit() {
        val initial = EditLifecycleState(
            saved = mapOf(
                GateLoginField.BOARD_MODEL to "1835",
                GateLoginField.BOARD_REVISION to "90"
            ),
            revision = "r1",
            secretKeys = setOf(GateLoginField.MASTER_CODE, GateLoginField.DKS_PASSWORD)
        )
        val (submitted, _) = initial
            .edit(GateLoginField.BOARD_MODEL, "1837")
            .edit(GateLoginField.MASTER_CODE, "9988")
            .submit()

        // Server commits board model at 202 and advances revision to r2; MASTER_CODE stays in submitted.
        val after202 = submitted.saveOk(
            answer = mapOf(GateLoginField.BOARD_MODEL to "1837", GateLoginField.BOARD_REVISION to "90"),
            confirmedKeys = setOf(GateLoginField.BOARD_MODEL),
            newRevision = "r2"
        )
        // Check pull fails -> MASTER_CODE MUST be restored (NOT falsely blamed on another admin!).
        val afterFail = after202.saveFailed(setOf(GateLoginField.MASTER_CODE))
        assertEquals("9988", afterFail.edits[GateLoginField.MASTER_CODE])
        assertTrue(afterFail.droppedByExternalChange.isEmpty())
    }

    @Test
    fun clearingBoardModelToNotSetAlsoSendsEmptyBoardRevision() {
        val form = GateConnectionForm(
            connType = GateConnTypes.NETWORK_TCP,
            storedBoardModel = "1835",
            storedBoardRevision = "90",
            boardModel = null,
            boardRevision = null
        )
        val req = form.toRequest(
            previousConnType = GateConnTypes.NETWORK_TCP,
            supportsMemPlus = false,
            snapshot = mapOf(GateLoginField.BOARD_MODEL to null),
            expectedRevision = "r1"
        )
        assertEquals("", req.boardModel)
        assertEquals("", req.boardRevision)
    }

    @Test
    fun prefsViewModelObservesExternalReloadSoRecipientsAreNotDeleted() = runOnMain(mainThread) {
        val phone = "2145550100"
        val owner = GateResourcesRegistry.forGate(phone).prefs
        val vm = SystemSettingsPrefsViewModel()
        vm.bindGate(phone)

        owner.adoptSaveAnswer(
            GatePrefsDto(
                alerts = GateAlertSettings(extraRecipients = listOf(AlertExtraRecipient(email = "a@example.com"))),
                revision = "p1"
            ),
            "p1"
        )
        delay(20L)
        assertEquals(listOf("a@example.com"), vm.state.value.prefs?.alerts?.extraRecipients?.map { it.email })

        // Sibling screen (e.g. Staff loadAll) loads p2 with recipient B added by another admin.
        owner.adoptSaveAnswer(
            GatePrefsDto(
                alerts = GateAlertSettings(
                    extraRecipients = listOf(
                        AlertExtraRecipient(email = "a@example.com"),
                        AlertExtraRecipient(email = "b@example.com")
                    )
                ),
                revision = "p2"
            ),
            "p2"
        )
        delay(20L)
        assertEquals(
            listOf("a@example.com", "b@example.com"),
            vm.state.value.prefs?.alerts?.extraRecipients?.map { it.email }
        )
        assertEquals("p2", vm.state.value.revision)
    }

    @Test
    fun replacedReadReturnsNewestAdoptedAnswerNotFailure() = runOnMain(mainThread) {
        val resource = VersionedResource<String>(revisionOf = { it })
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        val oldRead = async {
            resource.load(
                fetch = {
                    started.countDown()
                    awaitOnIo { release.await(5, TimeUnit.SECONDS) }
                    "old"
                }
            )
        }
        assertTrue(awaitOnIo { started.await(5, TimeUnit.SECONDS) })
        resource.adoptSaveAnswer("new", "new")
        release.countDown()

        val result = oldRead.await()
        assertTrue("Expected Loaded(new), got $result", result is ResourceLoadResult.Loaded && result.data == "new")
        assertNull(resource.state.value.loadError)
        assertEquals("new", resource.state.value.data)
        assertFalse(resource.state.value.loading)
    }
}
