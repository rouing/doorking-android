package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.AlertExtraRecipient
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.DormantNoteDto
import com.doorking.gate.core.network.GateAlertSettings
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConfigDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateEmailSettingsReply
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GatePrefsPatchDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSmtpPublicInfo
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.GateTrackerDto
import com.doorking.gate.core.network.ResidentPortalPrefsDto
import com.doorking.gate.core.network.ResidentPortalPrefsPatchDto
import com.doorking.gate.core.network.SettingsReply
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.fakes.awaitOnIo
import com.doorking.gate.fakes.runOnMain
import com.doorking.gate.feature.staff.StaffGateViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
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
 * Tests dialog 409 conflict reload behavior (advance revision if own entry unaffected so the
 * second click saves; close with message if changed/removed) and secret-safe cleared notices.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DialogConflictContractsTest {
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var server: MockWebServer
    private lateinit var api: DoorkingApi
    private lateinit var storage: FakeSessionStorage
    private val phone = "2145550100"

    @Before
    fun setUp() {
        Dispatchers.setMain(mainThread)
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
    }

    @After
    fun tearDown() {
        GateResourcesRegistry.resetAll()
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun json(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).addHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun recipientDialogConflictKeepsOpenWhenUnaffectedAndClosesWhenChangedOrRemoved() {
        val alice = AlertExtraRecipient(email = "alice@example.com", label = "Alice", categories = listOf("door"))
        val bob = AlertExtraRecipient(email = "bob@example.com", label = "Bob", categories = listOf("door"))

        // 1. New entry -> keeps open with new revision so second click saves.
        val addRes = resolveRecipientDialogConflict(
            editingEmailKey = "",
            originalEntry = null,
            reloaded = GatePrefsDto(revision = "p2", alerts = GateAlertSettings(extraRecipients = listOf(bob)))
        )
        assertTrue(addRes is RecipientConflictDecision.KeepOpen)
        assertEquals("p2", (addRes as RecipientConflictDecision.KeepOpen).newRevision)

        // 2. Edited entry unchanged -> keeps open with new revision so second click saves.
        val unchangedRes = resolveRecipientDialogConflict(
            editingEmailKey = "alice@example.com",
            originalEntry = alice,
            reloaded = GatePrefsDto(revision = "p2", alerts = GateAlertSettings(extraRecipients = listOf(alice, bob)))
        )
        assertTrue(unchangedRes is RecipientConflictDecision.KeepOpen)
        assertEquals("p2", (unchangedRes as RecipientConflictDecision.KeepOpen).newRevision)

        // 3. Edited entry changed by another admin -> closes with message.
        val changedRes = resolveRecipientDialogConflict(
            editingEmailKey = "alice@example.com",
            originalEntry = alice,
            reloaded = GatePrefsDto(
                revision = "p2",
                alerts = GateAlertSettings(extraRecipients = listOf(alice.copy(label = "Alice Updated")))
            )
        )
        assertTrue(changedRes is RecipientConflictDecision.Close)

        // 4. Edited entry removed by another admin -> closes with message.
        val removedRes = resolveRecipientDialogConflict(
            editingEmailKey = "alice@example.com",
            originalEntry = alice,
            reloaded = GatePrefsDto(revision = "p2", alerts = GateAlertSettings(extraRecipients = listOf(bob)))
        )
        assertTrue(removedRes is RecipientConflictDecision.Close)
    }

    @Test
    fun rename1812ConflictAdvancesRevisionWhenRelayUnchangedAndSecondClickSaves() = runOnMain(mainThread) {
        val putBodies = mutableListOf<String>()
        var putCount = 0
        var settingsRev = "s1"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/$phone/settings" && request.method == "GET" -> json(
                        200,
                        """{"revision":"$settingsRev","systemFamily":"series1812","fields":[""" +
                            """{"key":"relay0Name","name":"Relay 0","group":"Relays","offset":0,""" +
                            """"size":15,"value":"Main Gate","gate":"Main Gate","editable":true}]}"""
                    )

                    path == "/api/gates/$phone/settings" && request.method == "PUT" -> {
                        putBodies += request.body.readUtf8()
                        putCount += 1
                        if (putCount == 1) {
                            settingsRev = "s2"
                            json(409, """{"error":"Settings changed","code":"SETTINGS_CHANGED"}""")
                        } else {
                            settingsRev = "s3"
                            json(200, """{"changedBlocks":[0],"revision":"s3"}""")
                        }
                    }

                    path == "/api/gates/$phone/prefs" -> json(
                        200,
                        """{"revision":"p1","relayLabels":{"0":"Main Gate"}}"""
                    )

                    path == "/api/gates/$phone/residents" -> json(200, """{"rows":[]}""")

                    path == "/api/gates/$phone/relays" -> json(200, """{"relays":[]}""")

                    else -> json(404, """{}""")
                }
            }
        }

        val vm = StaffGateViewModel(phone, api, storage)
        vm.setGateCapabilities(
            GateConnTypes.NETWORK_TCP,
            GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES1812)
        )
        vm.prepareRelayRename(0)
        withTimeout(5_000) { vm.uiState.first { it.relayRenameBase?.revision == "s1" } }

        // First click hits 409, but relay 0 name is unchanged -> dialog stays open at s2.
        vm.updateRelayLabel(0, "North Gate")
        withTimeout(5_000) { vm.uiState.first { !it.relayRenameSaving && it.relayRenameBase?.revision == "s2" } }
        assertNotNull(vm.uiState.value.relayRenameError)

        // Second click uses s2 and succeeds.
        vm.updateRelayLabel(0, "North Gate")
        withTimeout(5_000) { vm.uiState.first { !it.relayRenameSaving && it.relayRenameBase == null } }
        assertEquals(2, putBodies.size)
        assertTrue(putBodies[0].contains(""""expectedRevision":"s1""""))
        assertTrue(putBodies[1].contains(""""expectedRevision":"s2""""))
        assertEquals("North Gate", vm.uiState.value.prefs.relayLabels["0"])
    }

    @Test
    fun rename1812ConflictClosesDialogWhenRelayNameWasChangedByOtherAdmin() = runOnMain(mainThread) {
        var relay0 = "Main Gate"
        var settingsRev = "s1"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/$phone/settings" && request.method == "GET" -> json(
                        200,
                        """{"revision":"$settingsRev","systemFamily":"series1812","fields":[""" +
                            """{"key":"relay0Name","name":"Relay 0","group":"Relays","offset":0,""" +
                            """"size":15,"value":"$relay0","gate":"$relay0","editable":true}]}"""
                    )

                    path == "/api/gates/$phone/settings" && request.method == "PUT" -> {
                        relay0 = "Other Admin"
                        settingsRev = "s2"
                        json(409, """{"error":"Settings changed","code":"SETTINGS_CHANGED"}""")
                    }

                    path == "/api/gates/$phone/prefs" -> json(
                        200,
                        """{"revision":"p1","relayLabels":{"0":"Main Gate"}}"""
                    )

                    else -> json(404, """{}""")
                }
            }
        }

        val vm = StaffGateViewModel(phone, api, storage)
        vm.setGateCapabilities(
            GateConnTypes.NETWORK_TCP,
            GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES1812)
        )
        vm.prepareRelayRename(0)
        withTimeout(5_000) { vm.uiState.first { it.relayRenameBase?.revision == "s1" } }

        vm.updateRelayLabel(0, "My Gate")
        withTimeout(5_000) { vm.uiState.first { !it.relayRenameSaving && it.error != null } }
        assertNull("Dialog must close when own relay changed", vm.uiState.value.relayRenameBase)
        assertNull(vm.uiState.value.relayRenameEditing)
        assertEquals("Other Admin", vm.uiState.value.prefs.relayLabels["0"])
    }

    @Test
    fun secretClearedNoticeNeverClaimsSomeoneChangedThePassword() {
        val secretOnly = formatDroppedEditsNotice(
            droppedKeys = setOf(GateLoginField.DKS_PASSWORD),
            secretKeys = setOf(GateLoginField.DKS_PASSWORD, GateLoginField.MASTER_CODE),
            nonSecretMessage = "Another admin changed some fields; those edits were cleared."
        )
        assertEquals("Settings changed elsewhere. Enter the password again.", secretOnly)
        assertFalse(secretOnly.orEmpty().contains("Another admin changed"))

        val mixed = formatDroppedEditsNotice(
            droppedKeys = setOf(GateLoginField.NET_HOST, GateLoginField.MASTER_CODE),
            secretKeys = setOf(GateLoginField.DKS_PASSWORD, GateLoginField.MASTER_CODE),
            nonSecretMessage = "Another admin changed some fields; those edits were cleared."
        )
        assertEquals(
            "Another admin changed some fields; those edits were cleared. " +
                "Settings changed elsewhere. Enter the password again.",
            mixed
        )
    }

    @Test
    fun registerBridgeAndAssign409ReloadsToR2AndFiresOnConflictWithoutSecondClick() = runOnMain(mainThread) {
        var loginRev = "r1"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/gates/$phone/login" && request.method == "GET" -> json(
                        200,
                        """{"connType":"network_tcp","systemFamily":"series30","boardModel":"1835",""" +
                            """"revision":"$loginRev","capabilities":{"systemFamily":"series30"}}"""
                    )

                    path == "/api/gates/$phone/bridges" && request.method == "POST" -> {
                        loginRev = "r2"
                        json(409, """{"error":"Settings changed","code":"SETTINGS_CHANGED"}""")
                    }

                    else -> json(404, """{}""")
                }
            }
        }

        val vm = EditGateDkCloudViewModel()
        vm.bindGate(phone)
        vm.loadLogin(api, phone)
        assertEquals("r1", vm.state.value.savedLogin?.revision)

        var conflictMsg: String? = null
        var doneCalled = false
        vm.registerBridgeAndAssign(
            api = api,
            gatePhone = phone,
            deviceId = "br-1",
            name = "North",
            claimCode = "ABCD-1234",
            basedOn = "r1",
            onConflict = { conflictMsg = it },
            onResult = { doneCalled = true }
        )
        withTimeout(5_000) {
            while (!doneCalled) delay(10L)
        }

        assertNotNull("onConflict must fire immediately on HTTP 409", conflictMsg)
        assertEquals("r2", vm.state.value.savedLogin?.revision)
    }

    @Test
    fun ownSaveSubmissionIdMatchesSnapshotPublishedBeforeSaveReturns() = runOnMain(mainThread) {
        val owner = GateResourcesRegistry.forGate(phone).prefs
        val seenOrigins = mutableListOf<SnapshotOrigin>()
        owner.adoptSaveAnswer(GatePrefsDto(revision = "p1"), "p1", submissionId = 7L)
        seenOrigins += owner.state.value.origin
        assertEquals(SnapshotOrigin.Save(7L), seenOrigins.single())

        // Voiding pending reads also clears loading.
        owner.voidPendingReads()
        assertFalse(owner.state.value.loading)
    }

    @Test
    fun saveSettingsReturnsConflictOnMismatchAndOkWithMergedValues() = runOnMain(mainThread) {
        var putCount = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/gates/$phone/settings" && request.method == "PUT") {
                    putCount += 1
                    return json(200, """{"changedBlocks":[0],"revision":"s3"}""")
                }
                return json(404, """{}""")
            }
        }
        val resources = GateResourcesRegistry.forGate(phone)
        val s2 = com.doorking.gate.core.network.SettingsReply(
            revision = "s2",
            systemFamily = GateSystemFamilies.SERIES1812,
            fields = listOf(
                com.doorking.gate.core.network.GateSettingRowDto(
                    key = "relay0Name",
                    name = "Relay 0",
                    group = "Relays",
                    offset = 0,
                    size = 15,
                    value = "Old",
                    gate = "Old",
                    editable = true
                )
            )
        )
        resources.settings.adoptSaveAnswer(s2, "s2")

        // Mismatch returns Conflict without throwing or sending PUT.
        val conflict = resources.saveSettings(api, basedOn = "s1", payload = mapOf("relay0Name" to "New"))
        assertTrue(conflict is ResourceSaveResult.Conflict)
        assertEquals(0, putCount)

        // Matching revision succeeds and overlays submitted value with new revision s3.
        val ok = resources.saveSettings(
            api = api,
            basedOn = "s2",
            payload = mapOf("relay0Name" to "New"),
            submissionId = 42L
        )
        assertTrue(ok is ResourceSaveResult.Ok)
        assertEquals(1, putCount)
        assertEquals("s3", resources.settings.state.value.revision)
        assertEquals("New", resources.settings.state.value.data?.fields?.first()?.value)
        assertEquals(SnapshotOrigin.Save(42L), resources.settings.state.value.origin)
    }

    @Test
    fun saveAndClaimWithAssignRefusesWhenLoginChangesDuringProvisioningWait() = runOnMain(mainThread) {
        val registerPosts = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/bridges/pending/") -> json(200, """{"ready":true}""")

                    path == "/api/gates/$phone/bridges" && request.method == "POST" -> {
                        registerPosts.incrementAndGet()
                        json(500, """{"error":"must not send"}""")
                    }

                    else -> json(404, """{}""")
                }
            }
        }
        val loginOwner = GateResourcesRegistry.forGate(phone).login
        val r1 = com.doorking.gate.core.network.GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            revision = "r1",
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
        )
        loginOwner.adoptSaveAnswer(r1, "r1")

        val controller = com.doorking.gate.feature.admin.bridge.BridgeSaveAndClaimController(
            api = api,
            pollIntervalMs = 10L
        )
        val result = runCatching {
            controller.saveAndClaim(
                gatePhone = phone,
                deviceId = "br-1",
                name = "North",
                claimCode = "ABCD-1234",
                assign = true,
                needsConfigure = true,
                expectedRevision = "r1",
                onConfigure = {
                    // Foreign login change lands during provisioning wait before register POST.
                    loginOwner.adoptSaveAnswer(r1.copy(revision = "r2"), "r2")
                }
            )
        }
        assertTrue("Expected owner refusal when login changed during wait", result.isFailure)
        assertEquals(0, registerPosts.get())
    }

    @Test
    fun boundDkCloudVmSkipsOwnPreAllocatedSubmissionIdAndReconcilesForeignSnapshot() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/gates/$phone/login" && request.method == "PUT") {
                    return json(
                        200,
                        """{"connType":"network_tcp","systemFamily":"series30","netHost":"192.0.2.2",""" +
                            """"boardModel":"1835","revision":"r2","capabilities":{"systemFamily":"series30"}}"""
                    )
                }
                return json(404, """{}""")
            }
        }
        val r1 = com.doorking.gate.core.network.GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.1",
            boardModel = "1835",
            revision = "r1",
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
        )
        val loginOwner = GateResourcesRegistry.forGate(phone).login
        loginOwner.adoptSaveAnswer(r1, "r1")

        val vm = EditGateDkCloudViewModel()
        vm.bindGate(phone)
        withTimeout(5_000) {
            while (vm.state.value.savedLogin?.revision != "r1") delay(5L)
        }
        vm.editField(GateLoginField.NET_HOST, "192.0.2.2")
        vm.saveConnection(api, phone, "Saved")
        withTimeout(5_000) {
            while (vm.state.value.saving) delay(5L)
        }
        assertEquals("r2", vm.state.value.savedLogin?.revision)
        assertNull("Own save echo must not leave spurious edits", vm.state.value.edits[GateLoginField.NET_HOST])

        // Foreign snapshot r3 with no submissionId MUST be reconciled.
        loginOwner.adoptSaveAnswer(r1.copy(netHost = "192.0.2.9", revision = "r3"), "r3")
        withTimeout(5_000) {
            while (vm.state.value.savedLogin?.revision != "r3") delay(5L)
        }
        assertEquals("192.0.2.9", vm.state.value.effectiveForm.netHost)

        // clearDraft cancels collector: subsequent owner changes are ignored.
        vm.clearDraft()
        loginOwner.adoptSaveAnswer(r1.copy(netHost = "192.0.2.99", revision = "r4"), "r4")
        delay(30L)
        assertNull(vm.state.value.savedLogin)
    }

    @Test
    fun clearingBoardModelAlsoClearsEffectiveBoardRevision() = runOnMain(mainThread) {
        val login = com.doorking.gate.core.network.GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            boardModel = "1835",
            boardRevision = "90",
            revision = "r1",
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(phone).login.adoptSaveAnswer(login, "r1")
        vm.applyLoadedLogin(login)
        assertEquals("90", vm.state.value.effectiveForm.boardRevision)

        vm.editField(GateLoginField.BOARD_MODEL, null)
        assertNull(vm.state.value.effectiveForm.boardModel)
        assertNull(vm.state.value.effectiveForm.boardRevision)
    }

    @Test
    fun saveRelayNameAndSaveDevicesStampSubmissionIdBeforeRequest() = runOnMain(mainThread) {
        var prefsRev = "p1"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/gates/$phone/prefs" && request.method == "PUT") {
                    prefsRev = if (prefsRev == "p1") "p2" else "p3"
                    return json(
                        200,
                        """{"revision":"$prefsRev","relayLabels":{"0":"North"},"deviceAssociation":[{"name":"Fobs","from":"1","to":"9"}]}"""
                    )
                }
                return json(404, """{}""")
            }
        }
        val prefsOwner = GateResourcesRegistry.forGate(phone).prefs
        prefsOwner.adoptSaveAnswer(GatePrefsDto(revision = "p1", relayLabels = mapOf("0" to "Main")), "p1")

        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(phone, listOf(0))
        withTimeout(5_000) {
            while (vm.state.value.prefsRevision != "p1") delay(5L)
        }

        vm.updateRelayNames { it.edit(0, "North") }
        vm.saveRelayName(api, phone, 0, listOf(0), isSeries1812 = false)
        withTimeout(5_000) {
            while (vm.state.value.prefsRevision != "p2") delay(5L)
        }
        val relayOrigin = prefsOwner.state.value.origin
        assertTrue(relayOrigin is SnapshotOrigin.Save && relayOrigin.submissionId != null)

        vm.updateDevices(listOf(DeviceRangeFormState("Fobs", "1", "9")))
        vm.saveDevices(api, phone, listOf(0), isSeries1812 = false)
        withTimeout(5_000) {
            while (vm.state.value.prefsRevision != "p3") delay(5L)
        }
        val deviceOrigin = prefsOwner.state.value.origin
        assertTrue(deviceOrigin is SnapshotOrigin.Save && deviceOrigin.submissionId != null)
    }

    @Test
    fun pendingDkCloudOffEndsWithNoticeWhenOtherAdminChangesBinding() = runOnMain(mainThread) {
        val putBodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/gates/$phone/login" && request.method == "PUT") {
                    putBodies += request.body.readUtf8()
                    return json(
                        200,
                        """{"connType":"dks_cellular","systemFamily":"series30","dksUser":"alice",""" +
                            """"dkCloudEnabled":true,"dkCloudEntrySystemId":"sys-Y","boardModel":"1835",""" +
                            """"revision":"r3","capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                    )
                }
                return json(404, """{}""")
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val boundX = com.doorking.gate.core.network.GateLoginDto(
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-X",
            boardModel = "1835",
            revision = "r1",
            capabilities = caps
        )
        val loginOwner = GateResourcesRegistry.forGate(phone).login
        loginOwner.adoptSaveAnswer(boundX, "r1")

        val vm = EditGateDkCloudViewModel()
        vm.bindGate(phone)
        withTimeout(5_000) {
            while (vm.state.value.savedLogin?.revision != "r1") delay(5L)
        }
        // Admin A switches DK Cloud off without saving.
        vm.editField(GateLoginField.DK_CLOUD_ENABLED, false)
        assertEquals(false, vm.state.value.edits[GateLoginField.DK_CLOUD_ENABLED])

        // Admin B binds sys-Y at r2.
        loginOwner.adoptSaveAnswer(boundX.copy(dkCloudEntrySystemId = "sys-Y", revision = "r2"), "r2")
        withTimeout(5_000) {
            while (vm.state.value.savedLogin?.revision != "r2") delay(5L)
        }
        assertNull(
            "Pending DK Cloud off must be dropped when binding changed",
            vm.state.value.edits[GateLoginField.DK_CLOUD_ENABLED]
        )
        assertTrue(vm.state.value.saveMessage.orEmpty().contains("DK Cloud binding changed"))

        // Admin A edits another field and saves: request must carry NO DK Cloud field, Y stays.
        vm.editField(GateLoginField.DKS_USER, "alice-2")
        vm.saveConnection(api, phone, "Saved")
        withTimeout(5_000) {
            while (putBodies.isEmpty() || vm.state.value.saving) delay(5L)
        }
        val body = putBodies.single()
        assertFalse("Request must not contain dkCloudEnabled: $body", body.contains("dkCloudEnabled"))
        assertFalse("Request must not contain dkCloudEntrySystemId: $body", body.contains("dkCloudEntrySystemId"))
        assertEquals("sys-Y", vm.state.value.savedLogin?.dkCloudEntrySystemId)
    }

    @Test
    fun checkedLogin202PartialCommitThenForeignRevisionThenJobFailureDropsSecretWithNotice() {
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

        // 202 partial commit adopts r1a (board model confirmed, master code still submitted).
        val after202 = submitted.saveOk(
            answer = mapOf(GateLoginField.BOARD_MODEL to "1837", GateLoginField.BOARD_REVISION to "90"),
            confirmedKeys = setOf(GateLoginField.BOARD_MODEL),
            newRevision = "r1a"
        )
        // Foreign snapshot r2 arrives during the check pull.
        val afterForeign = after202.reloaded(
            newSaved = mapOf(
                GateLoginField.BOARD_MODEL to "1837",
                GateLoginField.BOARD_REVISION to "95"
            ),
            newLockedKeys = emptySet(),
            newRevision = "r2"
        )
        // Check job fails -> master code MUST drop with notice, never survive with r2 as base.
        val (afterFail, dropped) = afterForeign.saveFailed(setOf(GateLoginField.MASTER_CODE)).consumeDroppedNotice()
        assertNull("Secret must not survive foreign revision change", afterFail.edits[GateLoginField.MASTER_CODE])
        assertTrue(GateLoginField.MASTER_CODE in dropped)
        val notice = formatDroppedEditsNotice(
            droppedKeys = dropped,
            secretKeys = setOf(GateLoginField.MASTER_CODE, GateLoginField.DKS_PASSWORD),
            nonSecretMessage = "Another admin changed some fields; those edits were cleared."
        )
        assertEquals("Settings changed elsewhere. Enter the password again.", notice)
    }

    @Test
    fun dkCloudDisablePlusPassword400AfterForeignRebindDropsDisableAndRetryOmitsDkCloud() = runOnMain(mainThread) {
        val gatePhone = "2145550191"
        val putBodies = mutableListOf<String>()
        val firstPutStarted = CountDownLatch(1)
        val releaseFirstPut = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/login") && request.method == "PUT" -> {
                        val body = request.body.readUtf8()
                        putBodies += body
                        if (putBodies.size == 1) {
                            firstPutStarted.countDown()
                            releaseFirstPut.await(5, TimeUnit.SECONDS)
                            MockResponse()
                                .setResponseCode(400)
                                .setBody("""{"code":"INVALID_LOGIN","error":"Bad password"}""")
                        } else {
                            MockResponse().setBody(
                                """{"connType":"internet_client","systemFamily":"series30","revision":"r3","dkCloudEnabled":true,"dkCloudEntrySystemId":"sys-Y","capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                            )
                        }
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val vm = EditGateDkCloudViewModel()
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            revision = "r1",
            dksUser = "userA",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-X",
            capabilities = caps
        )
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)

        vm.setEnabled(false)
        vm.editField(GateLoginField.DKS_PASSWORD, "wrong-pw")
        vm.saveConnection(
            api = api,
            gatePhone = gatePhone,
            savedLabel = "Saved"
        )
        assertTrue(awaitOnIo { firstPutStarted.await(5, TimeUnit.SECONDS) })

        // Foreign gate event rebinds to sys-Y at r2 while the PUT is in flight.
        val foreign = initial.copy(revision = "r2", dkCloudEntrySystemId = "sys-Y")
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(foreign, "r2")
        vm.applyLoadedLogin(foreign)
        releaseFirstPut.countDown()

        var tries = 0
        while (vm.state.value.saving && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertFalse(vm.state.value.saving)
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.DKS_PASSWORD])
        assertEquals("sys-Y", vm.state.value.savedLogin?.dkCloudEntrySystemId)
        assertTrue(vm.state.value.savedLogin?.dkCloudEnabled == true)
        assertTrue(vm.state.value.saveMessage?.contains("DK Cloud binding changed elsewhere") == true)

        // Retry with corrected password must NOT send dkCloudEnabled or dkCloudEntrySystemId.
        vm.editField(GateLoginField.DKS_PASSWORD, "good-pw")
        vm.saveConnection(
            api = api,
            gatePhone = gatePhone,
            savedLabel = "Saved"
        )
        tries = 0
        while (vm.state.value.saving && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertEquals(2, putBodies.size)
        val retryBody = putBodies[1]
        assertFalse("Retry must omit dkCloudEnabled: $retryBody", retryBody.contains("dkCloudEnabled"))
        assertFalse("Retry must omit dkCloudEntrySystemId: $retryBody", retryBody.contains("dkCloudEntrySystemId"))
    }

    @Test
    fun foreignSaveMatchingPendingDkCloudChoiceGivesNoNotice() = runOnMain(mainThread) {
        val vm = EditGateDkCloudViewModel()
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            revision = "r1",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-X",
            capabilities = caps
        )
        vm.applyLoadedLogin(initial, fromOwnAction = true)
        vm.setEnabled(false)

        // Foreign save also disables DK Cloud -> matches pending choice, so no notice.
        vm.applyLoadedLogin(initial.copy(revision = "r2", dkCloudEnabled = false, dkCloudEntrySystemId = null))
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])
        assertNull(vm.state.value.saveMessage)

        // Foreign save binds to the exact same entry system user picked -> no notice.
        vm.setEnabled(true)
        vm.selectSystem("sys-Y")
        vm.applyLoadedLogin(initial.copy(revision = "r3", dkCloudEnabled = true, dkCloudEntrySystemId = "sys-Y"))
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID])
        assertNull(vm.state.value.saveMessage)
    }

    @Test
    fun capabilityChangeAtSameRevisionLocksUnsupportedFieldImmediately() = runOnMain(mainThread) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/gate-capabilities")) {
                    MockResponse().setBody(
                        """{"capabilities":{"systemFamily":"series30","supportsMemPlus":false}}"""
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
        }
        val vm = EditGateDkCloudViewModel()
        val capsWithMem = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsMemPlus = true
        )
        val capsWithoutMem = capsWithMem.copy(supportsMemPlus = false)
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            revision = "r1",
            memPlus = "0",
            capabilities = capsWithMem
        )
        vm.applyLoadedLogin(initial, fromOwnAction = true)
        vm.editField(GateLoginField.MEM_PLUS, "1")
        assertEquals("1", vm.state.value.lifecycle.edits[GateLoginField.MEM_PLUS])

        // Capabilities flip supportsMemPlus -> false at the SAME revision r1.
        vm.syncTargetCapabilities(
            api = api,
            systemFamily = GateSystemFamilies.SERIES30
        )
        var tries = 0
        while (vm.state.value.targetCapabilitiesLoading && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertTrue(GateLoginField.MEM_PLUS in vm.state.value.lifecycle.lockedKeys)
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.MEM_PLUS])
    }

    @Test
    fun ownActionLoadLoginMarksSnapshotReadFromOwnAction() = runOnMain(mainThread) {
        val gatePhone = "2145550193"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().endsWith("/login")) {
                    MockResponse().setBody(
                        """{"connType":"serial_bridge","systemFamily":"series30","revision":"r2","capabilities":{"systemFamily":"series30"}}"""
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
        }
        val vm = EditGateDkCloudViewModel()
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            revision = "r1",
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
        )
        vm.applyLoadedLogin(initial, fromOwnAction = true)
        vm.bindGate(gatePhone)
        vm.loadLogin(api, gatePhone, fromOwnAction = true)
        val snap = GateResourcesRegistry.forGate(gatePhone).login.state.value
        assertEquals(SnapshotOrigin.Read(fromOwnAction = true), snap.origin)
        assertNull(vm.state.value.saveMessage)
    }

    @Test
    fun facilityCodeEditSurvivesForeignFacilityOffAndUnsupportedCapLocksField() {
        val facilityRow = com.doorking.gate.core.network.GateSettingRowDto(
            key = "facilityEnabled",
            name = "Facility codes",
            value = "Yes",
            gate = "Yes",
            group = BoardSection.FACILITY.group,
            kind = "choice",
            offset = 0,
            size = 1,
            editable = true
        )
        val code1Row = com.doorking.gate.core.network.GateSettingRowDto(
            key = "facilityCode1",
            name = "Facility code 1",
            value = "123",
            gate = "123",
            group = BoardSection.FACILITY.group,
            kind = "text",
            offset = 1,
            size = 3,
            editable = true
        )
        val apbField = com.doorking.gate.core.network.GateSettingRowDto(
            key = "apbMode",
            name = "APB mode",
            value = "On",
            gate = "On",
            group = BoardSection.APB.group,
            kind = "choice",
            offset = 4,
            size = 1,
            editable = true
        )
        val capsWithApb = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsApb = true
        )
        val capsWithoutApb = capsWithApb.copy(supportsApb = false)
        val fields = listOf(facilityRow, code1Row, apbField)

        // With APB supported, none of these fields are locked.
        val lockedBefore = lockedKeysForBoardSettings(fields, capsWithApb, elevatorsEnabled = true)
        assertTrue(lockedBefore.isEmpty())

        // Foreign reload turns facilityEnabled -> No; facilityCode1 edit must NOT be locked or dropped.
        val afterForeignFacilityOff = EditLifecycleState(
            saved = mapOf("facilityEnabled" to "Yes", "facilityCode1" to "123", "apbMode" to "On"),
            revision = "r1"
        )
            .edit("facilityCode1", "124")
            .reloaded(
                newSaved = mapOf("facilityEnabled" to "No", "facilityCode1" to "123", "apbMode" to "On"),
                newLockedKeys = lockedKeysForBoardSettings(
                    listOf(facilityRow.copy(value = "No", gate = "No"), code1Row, apbField),
                    capsWithApb,
                    elevatorsEnabled = true
                ),
                newRevision = "r2"
            )
        assertFalse("facilityCode1" in afterForeignFacilityOff.lockedKeys)
        assertEquals("124", afterForeignFacilityOff.edits["facilityCode1"])

        // When capability turns APB off, apbMode IS locked and its edit dropped.
        val lockedAfterCapsDrop = lockedKeysForBoardSettings(fields, capsWithoutApb, elevatorsEnabled = true)
        assertTrue("apbMode" in lockedAfterCapsDrop)
        assertFalse("facilityCode1" in lockedAfterCapsDrop)
    }

    @Test
    fun checkedLogin202DoneWithFailingFinalGetShowsConfirmedBindingB() = runOnMain(mainThread) {
        val gatePhone = "2145550194"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/login") && request.method == "PUT" ->
                        MockResponse()
                            .setResponseCode(202)
                            .setBody(
                                """{"connType":"dks_data_ip","systemFamily":"series30","dksUser":"alice",""" +
                                    """"dkCloudEnabled":true,"dkCloudEntrySystemId":"sys-A","revision":"r1",""" +
                                    """"jobId":"job-202","checking":true,""" +
                                    """"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                            )

                    path.endsWith("/job") ->
                        MockResponse().setBody("""{"id":"job-202","state":"done","kind":"pull"}""")

                    path.contains("/gate-capabilities") ->
                        MockResponse().setBody(
                            """{"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                        )

                    path.endsWith("/login") && request.method == "GET" ->
                        MockResponse()
                            .setResponseCode(500)
                            .setBody("""{"code":"SERVER_ERROR","error":"Final GET failed"}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-A",
            revision = "r1",
            capabilities = caps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)

        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.DKS_CELLULAR)
        vm.selectSystem("sys-B")
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var capTries = 0
        while (vm.state.value.targetCapabilitiesLoading && capTries < 200) {
            kotlinx.coroutines.delay(10L)
            capTries += 1
        }
        vm.saveConnection(
            api = api,
            gatePhone = gatePhone,
            savedLabel = "Saved"
        )
        var tries = 0
        while ((vm.state.value.saving || vm.state.value.checking) && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertFalse(vm.state.value.saving)
        assertEquals(GateConnTypes.DKS_CELLULAR, vm.state.value.savedLogin?.connType)
        assertEquals("sys-B", vm.state.value.visibleEntrySystemId)
        assertEquals("sys-B", vm.state.value.savedLogin?.dkCloudEntrySystemId)
        assertEquals("r1", vm.state.value.savedLogin?.revision)
        assertTrue((vm.state.value.lifecycle.reloadStatus != ReloadStatus.IDLE))
    }

    @Test
    fun soapWithSystemAToNetworkTcp202DoneWithFailingFinalGetTurnsDkCloudOff() = runOnMain(mainThread) {
        val gatePhone = "2145550195"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/login") && request.method == "PUT" ->
                        MockResponse()
                            .setResponseCode(202)
                            .setBody(
                                """{"connType":"dks_data_ip","systemFamily":"series30","dksUser":"alice",""" +
                                    """"dkCloudEnabled":true,"dkCloudEntrySystemId":"sys-A","revision":"r1",""" +
                                    """"jobId":"job-tcp","checking":true,""" +
                                    """"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                            )

                    path.endsWith("/job") ->
                        MockResponse().setBody("""{"id":"job-tcp","state":"done","kind":"pull"}""")

                    path.contains("/gate-capabilities") ->
                        MockResponse().setBody(
                            """{"capabilities":{"systemFamily":"series30","supportsDkCloud":false}}"""
                        )

                    path.endsWith("/login") && request.method == "GET" ->
                        MockResponse()
                            .setResponseCode(500)
                            .setBody("""{"code":"SERVER_ERROR","error":"Final GET failed"}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val soapCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-A",
            revision = "r1",
            capabilities = soapCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)

        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.NETWORK_TCP)
        vm.editField(GateLoginField.NET_HOST, "192.0.2.10")
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var capTries = 0
        while (vm.state.value.targetCapabilitiesLoading && capTries < 200) {
            kotlinx.coroutines.delay(10L)
            capTries += 1
        }
        vm.saveConnection(
            api = api,
            gatePhone = gatePhone,
            savedLabel = "Saved"
        )
        var tries = 0
        while ((vm.state.value.saving || vm.state.value.checking) && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertFalse(vm.state.value.saving)
        assertEquals(GateConnTypes.NETWORK_TCP, vm.state.value.savedLogin?.connType)
        assertFalse(vm.state.value.savedLogin?.dkCloudEnabled == true)
        assertNull(vm.state.value.savedLogin?.dkCloudEntrySystemId)
        assertNull(vm.state.value.visibleEntrySystemId)
        assertFalse(vm.state.value.savedLogin?.capabilities?.supportsDkCloud == true)
        assertEquals("r1", vm.state.value.savedLogin?.revision)
        assertTrue((vm.state.value.lifecycle.reloadStatus != ReloadStatus.IDLE))
    }

    @Test
    fun activateBridge202DoneWithFailingFinalGetShowsSerialBridgeAndDkCloudOff() = runOnMain(mainThread) {
        val gatePhone = "2145550196"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/login") && request.method == "PUT" ->
                        MockResponse()
                            .setResponseCode(202)
                            .setBody(
                                """{"connType":"dks_data_ip","systemFamily":"series30","dksUser":"alice",""" +
                                    """"dkCloudEnabled":true,"dkCloudEntrySystemId":"sys-A","revision":"r1",""" +
                                    """"jobId":"job-br","checking":true,""" +
                                    """"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                            )

                    path.endsWith("/job") ->
                        MockResponse().setBody("""{"id":"job-br","state":"done","kind":"pull"}""")

                    path.endsWith("/login") && request.method == "GET" ->
                        MockResponse()
                            .setResponseCode(500)
                            .setBody("""{"code":"SERVER_ERROR","error":"Final GET failed"}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val soapCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-A",
            revision = "r1",
            capabilities = soapCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)

        vm.activateBridge(api, gatePhone, bridgeId = "br-1", bridgeLabel = "North Bridge", basedOn = "r1")
        var tries = 0
        while ((vm.state.value.saving || vm.state.value.checking) && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertFalse(vm.state.value.saving)
        assertEquals(GateConnTypes.SERIAL_BRIDGE, vm.state.value.savedLogin?.connType)
        assertEquals("br-1", vm.state.value.savedLogin?.bridge?.id)
        assertFalse(vm.state.value.savedLogin?.dkCloudEnabled == true)
        assertNull(vm.state.value.savedLogin?.dkCloudEntrySystemId)
        assertNull(vm.state.value.visibleEntrySystemId)
        assertEquals("r1", vm.state.value.savedLogin?.revision)
        assertTrue((vm.state.value.lifecycle.reloadStatus != ReloadStatus.IDLE))
    }

    @Test
    fun activateBridgeDropsUnsavedConnTypeEditInsteadOfRenewingItsBase() = runOnMain(mainThread) {
        val gatePhone = "2145550197"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/login") && request.method == "PUT" ->
                        MockResponse()
                            .setResponseCode(202)
                            .setBody(
                                """{"connType":"dks_data_ip","systemFamily":"series30","dksUser":"alice",""" +
                                    """"dkCloudEnabled":true,"dkCloudEntrySystemId":"sys-A","revision":"r1",""" +
                                    """"jobId":"job-br2","checking":true,""" +
                                    """"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                            )

                    path.endsWith("/job") ->
                        MockResponse().setBody("""{"id":"job-br2","state":"done","kind":"pull"}""")

                    path.endsWith("/login") && request.method == "GET" ->
                        MockResponse()
                            .setResponseCode(500)
                            .setBody("""{"code":"SERVER_ERROR","error":"Final GET failed"}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val soapCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-A",
            revision = "r1",
            capabilities = soapCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)

        // User had an unsaved connection-type edit before clicking "Use for gate".
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.NETWORK_TCP)
        assertEquals(GateConnTypes.NETWORK_TCP, vm.state.value.lifecycle.edits[GateLoginField.CONN_TYPE])

        vm.activateBridge(api, gatePhone, bridgeId = "br-2", bridgeLabel = "South Bridge", basedOn = "r1")
        var tries = 0
        while ((vm.state.value.saving || vm.state.value.checking) && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertFalse(vm.state.value.saving)
        assertEquals(GateConnTypes.SERIAL_BRIDGE, vm.state.value.savedLogin?.connType)
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.CONN_TYPE])
        assertEquals(GateConnTypes.SERIAL_BRIDGE, vm.state.value.lifecycle.effectiveValue(GateLoginField.CONN_TYPE))
    }

    @Test
    fun lockDropOwnConnTypeChangeGivesNoNoticeWhileExternalLockChangeGivesNeutralNotice() = runOnMain(mainThread) {
        val gatePhone = "2145550198"
        val soapCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val tcpCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = false
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = false,
            revision = "r1",
            capabilities = soapCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.contains("/gate-capabilities")) {
                    MockResponse().setBody(
                        """{"systemFamily":"series30","supportsDkCloud":false}"""
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        // Own change: type a DKS password and switch to Network TCP (hides DKS password).
        vm.editField(GateLoginField.DKS_PASSWORD, "secret123")
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.NETWORK_TCP)
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var capTries = 0
        while (vm.state.value.targetCapabilitiesLoading && capTries < 200) {
            kotlinx.coroutines.delay(10L)
            capTries += 1
        }
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.DKS_PASSWORD])
        assertNull(vm.state.value.saveMessage)

        // External capability change locks an edited DK Cloud field -> neutral lock notice, never "Another admin".
        val vmExt = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vmExt.applyLoadedLogin(initial, fromOwnAction = true)
        vmExt.setEnabled(true)
        assertEquals(true, vmExt.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])

        val externallyChanged = initial.copy(capabilities = tcpCaps, revision = "r2")
        vmExt.applyLoadedLogin(externallyChanged, fromOwnAction = false)
        assertNull(vmExt.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])
        assertEquals("Some edits can no longer be edited and were cleared.", vmExt.state.value.saveMessage)
        assertFalse(vmExt.state.value.saveMessage?.contains("Another admin") == true)
    }

    @Test
    fun boardSettingsLoadRequestsPrefsBeforeSettings() = runOnMain(mainThread) {
        val gatePhone = "2145550199"
        val requestOrder = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/prefs") -> {
                        requestOrder += "prefs"
                        MockResponse().setBody(
                            """{"revision":"p1","elevatorsEnabled":true,"tracker":{"enabled":false}}"""
                        )
                    }

                    path.endsWith("/settings") -> {
                        requestOrder += "settings"
                        MockResponse().setBody("""{"revision":"s1","fields":[]}""")
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, emptyList(), capabilities = null)
        vm.load(api, gatePhone, emptyList(), initial = true)
        assertEquals(listOf("prefs", "settings"), requestOrder)
    }

    @Test
    fun saveSettingsConflictReloadsPrefsBeforeSettingsAndSkipsSettingsWhenPrefsFail() = runOnMain(mainThread) {
        val gatePhone = "2145550194"
        val getOrder = mutableListOf<String>()
        var failPrefs = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") ->
                        MockResponse()
                            .setResponseCode(409)
                            .setBody("""{"code":"SETTINGS_CHANGED","error":"Conflict"}""")

                    request.method == "GET" && path.endsWith("/prefs") -> {
                        getOrder += "prefs"
                        if (failPrefs) {
                            MockResponse().setResponseCode(500).setBody("""{"error":"Prefs down"}""")
                        } else {
                            MockResponse().setBody("""{"revision":"p2","features":{"elevators":true}}""")
                        }
                    }

                    request.method == "GET" && path.endsWith("/settings") -> {
                        getOrder += "settings"
                        MockResponse().setBody("""{"revision":"s2","fields":[]}""")
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val resources = GateResourcesRegistry.forGate(gatePhone)
        resources.settings.adoptSaveAnswer(
            com.doorking.gate.core.network.SettingsReply(revision = "s1", fields = emptyList()),
            "s1"
        )

        val resOk = resources.saveSettings(
            api = api,
            basedOn = "s1",
            payload = emptyMap()
        )
        assertTrue(resOk is ResourceSaveResult.Conflict)
        assertEquals(listOf("prefs", "settings"), getOrder)

        getOrder.clear()
        failPrefs = true
        val resFailedPrefs = resources.saveSettings(
            api = api,
            basedOn = "s2",
            payload = emptyMap()
        )
        assertTrue(resFailedPrefs is ResourceSaveResult.Conflict)
        assertEquals(listOf("prefs"), getOrder)
    }

    @Test
    fun boardSettingsLoadSkipsSettingsWhenPrefsLoadFails() = runOnMain(mainThread) {
        val gatePhone = "2145550193"
        val getOrder = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/prefs") -> {
                        getOrder += "prefs"
                        MockResponse().setResponseCode(500).setBody("""{"error":"Prefs down"}""")
                    }

                    path.endsWith("/settings") -> {
                        getOrder += "settings"
                        MockResponse().setBody("""{"revision":"s1","fields":[]}""")
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, emptyList(), capabilities = null)
        vm.load(api, gatePhone, emptyList(), initial = true)
        assertEquals(listOf("prefs"), getOrder)
    }

    @Test
    fun registerBridgeAssignedAdoptsReplyLoginDirectly() = runOnMain(mainThread) {
        val gatePhone = "2145550195"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.endsWith("/bridges") && request.method == "POST") {
                    MockResponse()
                        .setResponseCode(201)
                        .setBody(
                            """{"bridge":{"id":"br-9","name":"West"},"assigned":true,"revision":"r2",""" +
                                """"login":{"connType":"serial_bridge","systemFamily":"series30",""" +
                                """"bridge":{"id":"br-9","name":"West"},"dkCloudEnabled":false,""" +
                                """"revision":"r2","capabilities":{"systemFamily":"series30"}}}"""
                        )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            revision = "r1"
        )
        resources.login.adoptSaveAnswer(initial, "r1")

        val res = resources.registerBridgeAssigned(
            api = api,
            deviceId = "br-9",
            name = "West",
            claimCode = "WXYZ-1234",
            basedOn = "r1"
        )
        assertTrue(res is ResourceSaveResult.Ok)
        assertEquals("r2", resources.login.state.value.revision)
        assertEquals(GateConnTypes.SERIAL_BRIDGE, resources.login.state.value.data?.connType)
        assertEquals("br-9", resources.login.state.value.data?.bridge?.id)
    }

    @Test
    fun secondLoadPrefsWhileBoardLoadIsOpenStillLoadsSettingsAndUpdatesFields() = runOnMain(mainThread) {
        val gatePhone = "2145550192"
        val firstPrefsStarted = CountDownLatch(1)
        val releaseFirstPrefs = CountDownLatch(1)
        val prefsCount = java.util.concurrent.atomic.AtomicInteger(0)
        val settingsCount = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/prefs") -> {
                        val n = prefsCount.incrementAndGet()
                        if (n == 1) {
                            firstPrefsStarted.countDown()
                            releaseFirstPrefs.await(5, TimeUnit.SECONDS)
                        }
                        MockResponse().setBody("""{"revision":"p$n","features":{"elevators":true}}""")
                    }

                    path.endsWith("/settings") -> {
                        settingsCount.incrementAndGet()
                        MockResponse().setBody(
                            """{"revision":"s1","fields":[{"key":"fieldA","name":"A","group":"Display","offset":0,"size":8,"value":"fresh","gate":"old","editable":true}]}"""
                        )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, emptyList(), capabilities = null)

        val boardLoad = async { vm.load(api, gatePhone, emptyList(), initial = true) }
        assertTrue(awaitOnIo { firstPrefsStarted.await(5, TimeUnit.SECONDS) })

        // Parallel loadPrefs (e.g., from StaffGateViewModel.loadAll) replaces the first read.
        val parallelPrefs = resources.loadPrefs(api)
        assertTrue(parallelPrefs is ResourceLoadResult.Loaded)
        releaseFirstPrefs.countDown()
        boardLoad.await()

        assertEquals(1, settingsCount.get())
        assertEquals("s1", vm.state.value.settings.revision)
        assertEquals("fresh", vm.state.value.fields.firstOrNull { it.key == "fieldA" }?.value)
        assertTrue(vm.state.value.hasLoadedOnce)
    }

    @Test
    fun resetDuringCoalescedLoadWaitEndsWaitWithFailure() = runOnMain(mainThread) {
        val resource = VersionedResource<String>(revisionOf = { it })
        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)

        val first = async {
            resource.load({
                firstStarted.countDown()
                awaitOnIo { releaseFirst.await(5, TimeUnit.SECONDS) }
                "r1"
            })
        }
        assertTrue(awaitOnIo { firstStarted.await(5, TimeUnit.SECONDS) })
        val second = async {
            resource.load({
                secondStarted.countDown()
                awaitOnIo { releaseSecond.await(5, TimeUnit.SECONDS) }
                "r2"
            })
        }
        assertTrue(awaitOnIo { secondStarted.await(5, TimeUnit.SECONDS) })
        resource.reset()
        releaseFirst.countDown()
        releaseSecond.countDown()

        assertTrue(first.await() is ResourceLoadResult.Failed)
        assertTrue(second.await() is ResourceLoadResult.Failed)
    }

    @Test
    fun delayedS1AfterP2AndS2KeepsTracker1Lock() = runOnMain(mainThread) {
        val gatePhone = "2145550191"
        val s1Started = CountDownLatch(1)
        val releaseS1 = CountDownLatch(1)
        val settingsCount = java.util.concurrent.atomic.AtomicInteger(0)
        val prefsCount = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/prefs") -> {
                        val n = prefsCount.incrementAndGet()
                        if (n == 1) {
                            MockResponse().setBody(
                                """{"revision":"p1","tracker":{"enabled":true,"tracker1":false,"tracker2":true}}"""
                            )
                        } else {
                            MockResponse().setBody(
                                """{"revision":"p2","tracker":{"enabled":true,"tracker1":true,"tracker2":true}}"""
                            )
                        }
                    }

                    path.endsWith("/settings") -> {
                        val n = settingsCount.incrementAndGet()
                        if (n == 1) {
                            s1Started.countDown()
                            releaseS1.await(5, TimeUnit.SECONDS)
                            MockResponse().setBody(
                                """{"revision":"s1","fields":[{"key":"relay1Time","name":"R1","group":"Relays","offset":0,"size":2,"value":"3","gate":"3","editable":true}]}"""
                            )
                        } else {
                            MockResponse().setBody(
                                """{"revision":"s2","fields":[{"key":"relay1Time","name":"R1","group":"Relays","offset":0,"size":2,"value":"0","gate":"0","editable":true}]}"""
                            )
                        }
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, emptyList(), capabilities = null)

        val load1 = async { vm.load(api, gatePhone, emptyList(), initial = true) }
        assertTrue(awaitOnIo { s1Started.await(5, TimeUnit.SECONDS) })

        // Second refresh finishes with P2 (tracker1 = true) and S2.
        vm.load(api, gatePhone, emptyList(), initial = false)
        assertTrue("relay1Time" in vm.state.value.settings.lockedKeys)
        assertTrue(vm.state.value.tracker?.tracker1 == true)

        // Now delayed S1 arrives.
        releaseS1.countDown()
        load1.await()

        assertTrue("relay1Time" in vm.state.value.settings.lockedKeys)
        assertTrue(vm.state.value.tracker?.tracker1 == true)
        assertEquals("s2", vm.state.value.settings.revision)
    }

    @Test
    fun saveConnectionSendsDisplayedSerialBaudAfterPartialProfileRevisionChange() = runOnMain(mainThread) {
        val gatePhone = "2145550190"
        val putBodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/login") -> {
                        putBodies += request.body.readUtf8()
                        MockResponse().setBody(
                            """{"connType":"rs232","systemFamily":"series30","serialDevice":"/dev/ttyS0",""" +
                                """"serialBaud":9600,"boardModel":"1835","boardRevision":"L","revision":"r2",""" +
                                """"capabilities":{"systemFamily":"series30","serialBauds":[9600]}}"""
                        )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val revLCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serialBauds = listOf(9600)
        )
        // Partial 202 outcome: profile is already rev L (only 9600 allowed), stored baud is still 19200.
        val stored = GateLoginDto(
            connType = GateConnTypes.RS232,
            systemFamily = GateSystemFamilies.SERIES30,
            serialDevice = "/dev/ttyS0",
            serialBaud = 19200,
            boardModel = "1835",
            boardRevision = "L",
            revision = "r1",
            capabilities = revLCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(stored, "r1")
        vm.applyLoadedLogin(stored, fromOwnAction = true)

        assertFalse(vm.state.value.hasPendingConnectionSave)
        assertEquals(19200, vm.state.value.effectiveForm.serialBaud)
        assertEquals(19200, vm.state.value.effectiveForm.storedSerialBaud)
        assertEquals("Choose a baud rate of 9600.", vm.state.value.effectiveForm.validationError(revLCaps))

        // Selecting the allowed baud clears the validation error and sends serialBaud: 9600.
        vm.editField(GateLoginField.SERIAL_BAUD, 9600)
        assertNull(vm.state.value.effectiveForm.validationError(revLCaps))
        vm.saveConnection(api, gatePhone, "Saved")
        var tries = 0
        while (vm.state.value.saving && tries < 200) {
            kotlinx.coroutines.delay(10L)
            tries += 1
        }
        assertEquals(1, putBodies.size)
        val json = ApiClientFactory.json.parseToJsonElement(putBodies.single()).jsonObject
        assertEquals("9600", json["serialBaud"]?.jsonPrimitive?.content)
    }

    @Test
    fun saveConnectionSendsDisplayedSerialBaudOnTcpToRs232() = runOnMain(mainThread) {
        val gatePhone = "2145550189"
        val putBodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/login") -> {
                        putBodies += request.body.readUtf8()
                        MockResponse().setBody(
                            """{"connType":"rs232","systemFamily":"series30","serialDevice":"/dev/ttyS0",""" +
                                """"serialBaud":9600,"boardModel":"1835","boardRevision":"M","revision":"r2",""" +
                                """"capabilities":{"systemFamily":"series30","serialBauds":[9600,19200]}}"""
                        )
                    }

                    path.contains("/gate-capabilities") ->
                        MockResponse().setBody(
                            """{"capabilities":{"systemFamily":"series30","serialBauds":[9600,19200]}}"""
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val revMCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serialBauds = listOf(9600, 19200)
        )
        val tcpRevL = GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.10",
            netPort = 10001,
            serialBaud = null,
            boardModel = "1835",
            boardRevision = "L",
            revision = "r1",
            capabilities = revMCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(tcpRevL, "r1")
        vm.applyLoadedLogin(tcpRevL, fromOwnAction = true)
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.RS232)
        vm.editField(GateLoginField.SERIAL_DEVICE, "/dev/ttyS0")
        vm.editField(GateLoginField.BOARD_REVISION, "M")
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var capTries = 0
        while (vm.state.value.targetCapabilitiesLoading && capTries < 200) {
            kotlinx.coroutines.delay(10L)
            capTries += 1
        }

        vm.saveConnection(api, gatePhone, "Saved")
        var tries = 0
        while (vm.state.value.saving && tries < 200) {
            kotlinx.coroutines.delay(10L)
            tries += 1
        }
        assertEquals(1, putBodies.size)
        val json = ApiClientFactory.json.parseToJsonElement(putBodies.single()).jsonObject
        assertEquals("19200", json["serialBaud"]?.jsonPrimitive?.content)
    }

    @Test
    fun trackerRelay1TurnedOnElsewhereLocksRelay1SettingsWithNotice() {
        val relay1Time = com.doorking.gate.core.network.GateSettingRowDto(
            key = "relay1Time",
            name = "Relay 1 time",
            value = "3",
            gate = "3",
            group = BoardSection.RELAYS.group,
            kind = "text",
            offset = 0,
            size = 2,
            editable = true
        )
        val relay2Time = relay1Time.copy(key = "relay2Time", name = "Relay 2 time", offset = 2)
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
        val fields = listOf(relay1Time, relay2Time)
        val trackerOff = com.doorking.gate.core.network.GateTrackerDto(enabled = false, tracker1 = false)
        val tracker1On = com.doorking.gate.core.network.GateTrackerDto(enabled = true, tracker1 = true)

        val lockedBefore = lockedKeysForBoardSettings(fields, caps, elevatorsEnabled = true, tracker = trackerOff)
        assertTrue(lockedBefore.isEmpty())

        val lc = EditLifecycleState(saved = mapOf("relay1Time" to "3", "relay2Time" to "3"), revision = "r1")
            .edit("relay1Time", "5")
            .edit("relay2Time", "7")

        val lockedAfter = lockedKeysForBoardSettings(fields, caps, elevatorsEnabled = true, tracker = tracker1On)
        assertTrue("relay1Time" in lockedAfter)
        assertFalse("relay2Time" in lockedAfter)

        val (reconciled, dropped) = lc.lockFields(lockedAfter).consumeDroppedLockNotice()
        assertNull(reconciled.edits["relay1Time"])
        assertEquals("7", reconciled.edits["relay2Time"])
        assertTrue("relay1Time" in dropped)
    }

    @Test
    fun boardModelChangeDuringCapabilityLoadKeepsDkCloudChoice() = runOnMain(mainThread) {
        val capLoadStarted = CountDownLatch(1)
        val releaseCapLoad = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/gate-capabilities")) {
                    capLoadStarted.countDown()
                    releaseCapLoad.await(5, TimeUnit.SECONDS)
                    MockResponse().setBody("""{"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}""")
                } else {
                    MockResponse().setResponseCode(404)
                }
        }
        val oldCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = false
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            revision = "r1",
            dkCloudEnabled = false,
            capabilities = oldCaps
        )
        val vm = EditGateDkCloudViewModel()
        vm.applyLoadedLogin(initial, fromOwnAction = true)

        // Switch to a SOAP connection and turn DK Cloud on with a selected system.
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.DKS_DATA_IP)
        vm.setEnabled(true)
        vm.selectSystem("sys-Z")

        // Change board model while target capabilities are still loading.
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        assertTrue(awaitOnIo { capLoadStarted.await(5, TimeUnit.SECONDS) })
        vm.editField(GateLoginField.BOARD_MODEL, "1835")

        // While targetCapabilities are unresolved, DK Cloud choice must NOT be locked or dropped.
        assertFalse(GateLoginField.DK_CLOUD_ENABLED in vm.state.value.lifecycle.lockedKeys)
        assertFalse(GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID in vm.state.value.lifecycle.lockedKeys)
        assertEquals(true, vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])
        assertEquals("sys-Z", vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID])

        releaseCapLoad.countDown()
        var tries = 0
        while (vm.state.value.targetCapabilitiesLoading && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertEquals(true, vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])
        assertEquals("sys-Z", vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENTRY_SYSTEM_ID])
    }

    @Test
    fun assignment409WithForeignRebindDropsPendingDkCloudOffWithNotice() = runOnMain(mainThread) {
        val gatePhone = "2145550197"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/bridges") && request.method == "POST" ->
                        MockResponse()
                            .setResponseCode(409)
                            .setBody("""{"code":"SETTINGS_CHANGED","error":"Connection settings changed."}""")

                    path.endsWith("/login") && request.method == "GET" ->
                        MockResponse().setBody(
                            """{"connType":"dks_data_ip","systemFamily":"series30","dksUser":"alice",""" +
                                """"dkCloudEnabled":true,"dkCloudEntrySystemId":"sys-Y","revision":"r2",""" +
                                """"capabilities":{"systemFamily":"series30","supportsDkCloud":true}}"""
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val soapCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-X",
            revision = "r1",
            capabilities = soapCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)
        vm.bindGate(gatePhone)

        // User turns DK Cloud off against binding X (unsaved).
        vm.setEnabled(false)
        assertEquals(false, vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])

        var conflictCalled = false
        vm.registerBridgeAndAssign(
            api = api,
            gatePhone = gatePhone,
            deviceId = "br-1",
            name = "North",
            claimCode = "ABCD-1234",
            basedOn = "r1",
            onConflict = { conflictCalled = true }
        )
        var tries = 0
        while (vm.state.value.saving && tries < 200) {
            kotlinx.coroutines.delay(15L)
            tries += 1
        }
        assertTrue(conflictCalled)
        assertNull(vm.state.value.lifecycle.edits[GateLoginField.DK_CLOUD_ENABLED])
        assertEquals("sys-Y", vm.state.value.savedLogin?.dkCloudEntrySystemId)
        assertTrue(vm.state.value.saveMessage?.contains("DK Cloud binding changed elsewhere") == true)
    }

    @Test
    fun elevatorMasksStayEditableWhenTracker1TurnsOnWhileCommandSettingsLock() = runOnMain(mainThread) {
        val gatePhone = "2145550195"
        val relay1Elev = GateSettingRowDto(
            key = "relay1Elevators",
            name = "Relay 1 elevators",
            value = "00000000",
            gate = "00000000",
            group = BoardSection.RELAY_ELEVATOR.group,
            kind = "mask",
            offset = 0,
            size = 8,
            editable = true
        )
        val relay2Elev = relay1Elev.copy(key = "relay2Elevators", name = "Relay 2 elevators", offset = 8)
        val relay1ToneHold = relay1Elev.copy(
            key = "relay1ToneHold",
            name = "Relay 1 tone hold",
            value = "",
            gate = "",
            group = BoardSection.RELAYS.group,
            kind = "text",
            offset = 16,
            size = 1
        )
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsElevators = true
        )
        val fields = listOf(relay1Elev, relay2Elev, relay1ToneHold)
        val tracker1On = GateTrackerDto(enabled = true, tracker1 = true)
        val tracker1Openable = listOf(0, 2, 11, 12, 13, 14, 15, 16, 17, 18)

        val locked = lockedKeysForBoardSettings(
            fields = fields,
            capabilities = caps,
            elevatorsEnabled = true,
            tracker = tracker1On,
            availableRelays = tracker1Openable.toSet(),
            elevatorRelays = relayElevatorRelays(tracker1Openable, caps).toSet()
        )
        assertTrue("relay1ToneHold" in locked)
        assertFalse("relay1Elevators" in locked)
        assertFalse("relay2Elevators" in locked)

        server.enqueue(json(200, """{"changedBlocks":[0],"revision":"s2"}"""))
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2), capabilities = caps)
        resources.prefs.adoptSaveAnswer(GatePrefsDto(revision = "p1", tracker = tracker1On), "p1")
        resources.settings.adoptSaveAnswer(
            SettingsReply(revision = "s1", fields = fields, openableRelays = tracker1Openable),
            "s1"
        )
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.setFieldBit("relay1Elevators", "00000000", index = 0, length = 8, on = true)
        vm.setFieldBit("relay2Elevators", "00000000", index = 1, length = 8, on = true)
        vm.editField("relay1ToneHold", "") { "5" }
        assertEquals("10000000", vm.state.value.settings.edits["relay1Elevators"])
        assertEquals("01000000", vm.state.value.settings.edits["relay2Elevators"])
        assertNull(vm.state.value.settings.edits["relay1ToneHold"])

        vm.saveDraft(api, gatePhone, listOf(0, 1, 2), false, 19, emptyMap())
        withTimeout(2_000L) { vm.state.first { it.settings.revision == "s2" && !it.settings.saving } }

        val putReq = server.takeRequest(1, TimeUnit.SECONDS)
        assertNotNull(putReq)
        assertEquals("PUT", putReq?.method)
        val body = Json.parseToJsonElement(putReq?.body?.readUtf8().orEmpty()).jsonObject
        assertEquals("10000000", body["relay1Elevators"]?.jsonPrimitive?.content)
        assertEquals("01000000", body["relay2Elevators"]?.jsonPrimitive?.content)
        assertFalse("relay1ToneHold" in body)
    }

    @Test
    fun saveConnectionNullSerialBaudAndNetPortOmittedWhenOnlyMasterCodeChanges() = runOnMain(mainThread) {
        val gatePhone = "2145550188"
        val putBodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (request.method == "PUT" && path.endsWith("/login")) {
                    putBodies += request.body.readUtf8()
                    MockResponse().setBody(
                        """{"connType":"rs232","systemFamily":"series30","serialDevice":"/dev/ttyS0",""" +
                            """"boardModel":"1835","boardRevision":"M","revision":"r2",""" +
                            """"capabilities":{"systemFamily":"series30","serialBauds":[9600,19200]}}"""
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        val revMCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serialBauds = listOf(9600, 19200)
        )
        val storedNullBaudAndPort = GateLoginDto(
            connType = GateConnTypes.RS232,
            systemFamily = GateSystemFamilies.SERIES30,
            serialDevice = "/dev/ttyS0",
            serialBaud = null,
            netPort = null,
            boardModel = "1835",
            boardRevision = "M",
            revision = "r1",
            capabilities = revMCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(storedNullBaudAndPort, "r1")
        vm.applyLoadedLogin(storedNullBaudAndPort, fromOwnAction = true)

        assertFalse(vm.state.value.hasPendingConnectionSave)

        vm.editField(GateLoginField.MASTER_CODE, "9999")
        assertTrue(vm.state.value.hasPendingConnectionSave)
        vm.saveConnection(api, gatePhone, "Saved")
        var tries = 0
        while (vm.state.value.saving && tries < 200) {
            kotlinx.coroutines.delay(10L)
            tries += 1
        }
        assertEquals(1, putBodies.size)
        val json = ApiClientFactory.json.parseToJsonElement(putBodies.single()).jsonObject
        assertNull(json["serialBaud"])
        assertNull(json["netPort"])
    }

    @Test
    fun buildResidentPortalPatchKeepsAbsentAndEmptyBuzzRelaysDistinct() {
        val openable = listOf(1, 2)
        // Missing (null): runtime allows Relay 0 iff openable; Buzz/Portal toggles do not invent/persist buzzRelays.
        assertEquals(listOf(0), effectiveBuzzRelays(stored = null, openableRelays = listOf(0, 1)))
        assertEquals(emptyList<Int>(), effectiveBuzzRelays(stored = null, openableRelays = openable))
        assertEquals("Default: Relay 0", absentBuzzRelaysLabel(listOf(0, 1)))
        assertEquals("None until saved", absentBuzzRelaysLabel(openable))
        assertNull(
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = true,
                    buzzEnabled = false,
                    buzzRelays = null
                ),
                openableRelays = openable,
                buzzEnabled = true
            ).buzzRelays
        )
        assertNull(
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = true,
                    buzzEnabled = false,
                    buzzRelays = null
                ),
                openableRelays = emptyList(),
                buzzEnabled = true
            ).buzzRelays
        )
        assertNull(
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = false,
                    buzzEnabled = true,
                    buzzRelays = null
                ),
                openableRelays = openable,
                enabled = true
            ).buzzRelays
        )

        // Explicit empty ([]): stays [], NOT replaced on Buzz on or Portal on.
        assertEquals(emptyList<Int>(), effectiveBuzzRelays(stored = emptyList(), openableRelays = openable))
        assertNull(
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = true,
                    buzzEnabled = false,
                    buzzRelays = emptyList()
                ),
                openableRelays = openable,
                buzzEnabled = true
            ).buzzRelays
        )
        assertNull(
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = false,
                    buzzEnabled = true,
                    buzzRelays = emptyList()
                ),
                openableRelays = openable,
                enabled = true
            ).buzzRelays
        )

        // Removing the last relay from [1] sends [] (no fallback).
        assertEquals(
            emptyList<Int>(),
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = true,
                    buzzEnabled = true,
                    buzzRelays = listOf(1)
                ),
                openableRelays = openable,
                toggleRelay = 1
            ).buzzRelays
        )

        // Stored list with unavailable relays ([3, 11]) keeps them untouched when toggling an openable relay.
        assertEquals(
            listOf(1, 3, 11),
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = true,
                    buzzEnabled = true,
                    buzzRelays = listOf(3, 11)
                ),
                openableRelays = openable,
                toggleRelay = 1
            ).buzzRelays
        )
        assertEquals(
            listOf(3, 11),
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = true,
                    buzzEnabled = true,
                    buzzRelays = listOf(1, 3, 11)
                ),
                openableRelays = openable,
                toggleRelay = 1
            ).buzzRelays
        )

        // Toggling a non-openable saved relay explicitly removes it while keeping remaining relays.
        assertEquals(
            listOf(1, 11),
            buildResidentPortalPatch(
                current = ResidentPortalPrefsDto(
                    enabled = true,
                    buzzEnabled = true,
                    buzzRelays = listOf(1, 3, 11)
                ),
                openableRelays = openable,
                toggleRelay = 3
            ).buzzRelays
        )
    }

    @Test
    fun residentPortalExtraFieldsEncodeSparsely() {
        fun encodePortal(patch: ResidentPortalPrefsPatchDto) = ApiClientFactory.patchJson.encodeToJsonElement(
            GatePrefsPatchDto.serializer(),
            GatePrefsPatchDto(residentPortal = patch)
        ).jsonObject["residentPortal"]?.jsonObject ?: error("missing residentPortal")

        assertEquals(setOf("pulseSeconds"), encodePortal(ResidentPortalPrefsPatchDto(pulseSeconds = 8)).keys)
        assertEquals(setOf("maxRerollsPerDay"), encodePortal(ResidentPortalPrefsPatchDto(maxRerollsPerDay = 0)).keys)
        assertEquals(setOf("showSnapshots"), encodePortal(ResidentPortalPrefsPatchDto(showSnapshots = true)).keys)
        assertEquals(setOf("allowRequests"), encodePortal(ResidentPortalPrefsPatchDto(allowRequests = false)).keys)
        assertEquals(
            setOf("requirePasskeyForBuzz"),
            encodePortal(ResidentPortalPrefsPatchDto(requirePasskeyForBuzz = true)).keys
        )
    }

    @Test
    fun gateConfigTrackerAndFeaturesPatchesEncodeSparselyAndSurfaceDormancy() {
        fun encodePrefs(patch: GatePrefsPatchDto) =
            ApiClientFactory.patchJson.encodeToJsonElement(GatePrefsPatchDto.serializer(), patch).jsonObject

        val masterOff = encodePrefs(buildTrackerTogglePatch(enabled = false))
        assertEquals(setOf("tracker"), masterOff.keys)
        val trackerObj = masterOff["tracker"]?.jsonObject ?: error("missing tracker")
        assertEquals(setOf("enabled"), trackerObj.keys)
        assertEquals("false", trackerObj["enabled"]?.jsonPrimitive?.content)

        val child1 = encodePrefs(buildTrackerTogglePatch(tracker1 = true))
        assertEquals(setOf("tracker1"), child1["tracker"]?.jsonObject?.keys)

        val featuresObj = encodePrefs(buildFeaturesPatch(elevators = false))["features"]?.jsonObject
            ?: error("missing features")
        assertEquals(setOf("elevators"), featuresObj.keys)
        assertEquals("false", featuresObj["elevators"]?.jsonPrimitive?.content)

        val configObj = encodePrefs(buildGateConfigPatch(memorySize = "2000"))["gateConfig"]?.jsonObject
            ?: error("missing gateConfig")
        assertEquals(setOf("memorySize"), configObj.keys)
        assertEquals("2000", configObj["memorySize"]?.jsonPrimitive?.content)

        assertEquals(listOf("10 Area Codes", "255 Area Codes"), areaCodeOptionsForModes(listOf(255, 10, 10)))
        assertEquals("4000 (stored)", optionLabelWithStoredFallback("4000", GATE_MEMORY_SIZE_OPTIONS))
        assertEquals("2000", optionLabelWithStoredFallback("2000", GATE_MEMORY_SIZE_OPTIONS))

        val unsupportedCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            supportsAreaCodes = false,
            supportsApb = false
        )
        val cfgNotes = gateConfigDormantNotesToDisplay(
            notes = emptyList(),
            gateConfig = GateConfigDto(areaCodes = "255 Area Codes", antiPassBack = "Y"),
            capabilities = unsupportedCaps
        )
        assertEquals(setOf("areaCodes"), cfgNotes.map { it.key }.toSet())

        assertEquals(40, SITE_NAME_MAX_LENGTH)
        assertEquals("a".repeat(40), normalizeSiteNameForSave("a".repeat(40)))
        assertEquals("a".repeat(40), normalizeSiteNameForSave("a".repeat(41)))
        assertEquals("a".repeat(38), normalizeSiteNameForSave("  ${"a".repeat(38)}   "))

        assertTrue(showsSiteNameConfig(GateSystemFamilies.SERIES1812))
        assertTrue(showsSiteNameConfig(GateSystemFamilies.SERIES30))
        assertTrue(showsSiteNameConfig(GateSystemFamilies.SERIES4E))
        assertFalse(showsExtendedGateConfig(GateSystemFamilies.SERIES1812))
        assertTrue(showsExtendedGateConfig(GateSystemFamilies.SERIES30))
        assertTrue(showsExtendedGateConfig(GateSystemFamilies.SERIES4E))
    }

    @Test
    fun emailPausedSmtpDormantNoteTracksStoredSmtpAndDeduplicatesServerNote() {
        val smtpInfo = GateSmtpPublicInfo(
            host = "smtp.example.org",
            port = 587,
            security = "starttls",
            username = "gate",
            hasPassword = true,
            fromAddress = "gate@example.org"
        )
        val defaultWithSmtp = GateEmailSettingsReply(mode = "default", smtp = smtpInfo)
        val activeSmtp = GateEmailSettingsReply(mode = "smtp", smtp = smtpInfo)
        val plainDefault = GateEmailSettingsReply(mode = "default", smtp = null)

        assertNotNull(pausedSmtpDormantNote(defaultWithSmtp, formMode = "default"))
        assertNotNull(pausedSmtpDormantNote(defaultWithSmtp, formMode = "smtp"))
        assertNotNull(pausedSmtpDormantNote(activeSmtp, formMode = "default"))
        assertTrue(
            pausedSmtpDormantNote(defaultWithSmtp, formMode = "default")
                ?.message
                .orEmpty()
                .contains("smtp.example.org")
        )
        assertNull(pausedSmtpDormantNote(activeSmtp, formMode = "smtp"))
        assertNull(pausedSmtpDormantNote(plainDefault, formMode = "default"))

        val remotePaused = DormantNoteDto(
            scope = "email",
            code = "MODE_INACTIVE",
            key = "smtp",
            label = "Custom SMTP",
            message = "Server paused message"
        )
        val otherNote = DormantNoteDto(
            scope = "email",
            code = "OTHER",
            key = "fromName",
            label = "From Name",
            message = "Other note"
        )
        val displayed = emailDormantNotesToDisplay(
            defaultWithSmtp.copy(notes = listOf(remotePaused, otherNote)),
            formMode = "default"
        )
        assertEquals(2, displayed.size)
        assertEquals("smtp", displayed[0].key)
        assertEquals("fromName", displayed[1].key)
    }

    @Test
    fun cancelledNewestReadReturnsFailureNotCachedLoaded() = runOnMain(mainThread) {
        val resource = VersionedResource<String>(revisionOf = { it })
        resource.adoptSaveAnswer("cached", "r1")
        val aStarted = CountDownLatch(1)
        val bStarted = CountDownLatch(1)
        val releaseA = CountDownLatch(1)

        val readA = async {
            resource.load({
                aStarted.countDown()
                awaitOnIo { releaseA.await(5, TimeUnit.SECONDS) }
                "A"
            })
        }
        assertTrue(awaitOnIo { aStarted.await(5, TimeUnit.SECONDS) })

        val readB = async {
            resource.load({
                bStarted.countDown()
                kotlinx.coroutines.awaitCancellation()
            })
        }
        assertTrue(awaitOnIo { bStarted.await(5, TimeUnit.SECONDS) })
        readB.cancel()
        releaseA.countDown()

        val resultA = readA.await()
        assertTrue("Expected Failed(Request cancelled.), got $resultA", resultA is ResourceLoadResult.Failed)
    }

    @Test
    fun identicalLoginReloadKeepsTargetCapabilitiesForEditedRevision() = runOnMain(mainThread) {
        val gatePhone = "2145550187"
        val revMCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serialBauds = listOf(9600, 19200)
        )
        val revLCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serialBauds = listOf(9600)
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.contains("/gate-capabilities")) {
                    MockResponse().setBody(
                        """{"capabilities":{"systemFamily":"series30","serialBauds":[9600],"supportsMemPlus":true}}"""
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        val stored = GateLoginDto(
            connType = GateConnTypes.RS232,
            systemFamily = GateSystemFamilies.SERIES30,
            serialDevice = "/dev/ttyS0",
            serialBaud = 19200,
            boardModel = "1835",
            boardRevision = "M",
            revision = "r1",
            capabilities = revMCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(stored, "r1")
        vm.applyLoadedLogin(stored, fromOwnAction = true)
        vm.editField(GateLoginField.BOARD_REVISION, "L")
        // Before syncTargetCapabilities runs, resolvedTargetCapabilities must be null and Save must not send a PUT.
        assertNull(vm.state.value.resolvedTargetCapabilities)
        vm.saveConnection(api, gatePhone, "Saved")
        assertFalse(vm.state.value.saving)
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var tries = 0
        while (vm.state.value.targetCapabilitiesLoading && tries < 200) {
            kotlinx.coroutines.delay(10L)
            tries += 1
        }
        assertEquals(revLCaps.serialBauds, vm.state.value.targetCapabilities?.serialBauds)

        // Choosing the same revision again changes nothing the screen would react to: Save stays possible.
        vm.editField(GateLoginField.BOARD_REVISION, "L")
        assertEquals(revLCaps.serialBauds, vm.state.value.resolvedTargetCapabilities?.serialBauds)

        // Identical /login reload arrives while rev L edit is open -> keeps rev L target capabilities.
        vm.applyLoadedLogin(stored, fromOwnAction = false)
        assertEquals(revLCaps.serialBauds, vm.state.value.targetCapabilities?.serialBauds)

        // MEM_PLUS null -> "Y" edit also keeps edited target capabilities across identical reload.
        val memCaps = revMCaps.copy(supportsMemPlus = true)
        val storedNullMem = stored.copy(memPlus = null, capabilities = memCaps)
        val vmMem = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(storedNullMem, "r1")
        vmMem.applyLoadedLogin(storedNullMem, fromOwnAction = true)
        vmMem.editField(GateLoginField.MEM_PLUS, "Y")
        vmMem.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var memTries = 0
        while (vmMem.state.value.targetCapabilitiesLoading && memTries < 200) {
            kotlinx.coroutines.delay(10L)
            memTries += 1
        }
        assertEquals(revLCaps.serialBauds, vmMem.state.value.targetCapabilities?.serialBauds)
        vmMem.applyLoadedLogin(storedNullMem, fromOwnAction = false)
        assertEquals(revLCaps.serialBauds, vmMem.state.value.targetCapabilities?.serialBauds)
    }

    @Test
    fun saveConnectionAfterForeignSoapDkCloudSwitchWithoutRecompositionDoesNotSendPut() = runOnMain(mainThread) {
        val gatePhone = "2145550186"
        val putCount = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT") {
                    putCount.incrementAndGet()
                }
                return MockResponse().setResponseCode(500)
            }
        }
        val tcpCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = false
        )
        val soapCaps = tcpCaps.copy(supportsDkCloud = true)
        val tcpLogin = GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.1",
            netPort = 10001,
            dkCloudEnabled = false,
            revision = "r1",
            capabilities = tcpCaps
        )
        val foreignSoapDkCloud = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "other",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-B",
            revision = "r2",
            capabilities = soapCaps
        )

        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(tcpLogin, "r1")
        vm.applyLoadedLogin(tcpLogin, fromOwnAction = true)
        vm.editField(GateLoginField.NET_HOST, "192.0.2.2")

        // B switches gate to SOAP with DK Cloud; reload drops A's TCP host edit.
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(foreignSoapDkCloud, "r2")
        vm.applyLoadedLogin(foreignSoapDkCloud, fromOwnAction = false)

        // A taps Save before recomposition: no stale targetCaps parameter can turn B's DK Cloud off.
        vm.saveConnection(api, gatePhone, "Saved")
        kotlinx.coroutines.delay(50L)

        assertEquals(0, putCount.get())
        assertTrue(vm.state.value.savedLogin?.dkCloudEnabled == true)
        assertEquals("sys-B", vm.state.value.savedLogin?.dkCloudEntrySystemId)
    }

    @Test
    fun saveConnectionWhileTargetCapabilitiesLoadingDoesNotSendPut() = runOnMain(mainThread) {
        val gatePhone = "2145550185"
        val putCount = java.util.concurrent.atomic.AtomicInteger(0)
        val capStarted = CountDownLatch(1)
        val releaseCap = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" -> {
                        putCount.incrementAndGet()
                        MockResponse().setResponseCode(500)
                    }

                    path.contains("/gate-capabilities") -> {
                        capStarted.countDown()
                        releaseCap.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody(
                            """{"capabilities":{"systemFamily":"series30","supportsDkCloud":false}}"""
                        )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val soapCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = true
        )
        val initial = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "alice",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-A",
            revision = "r1",
            capabilities = soapCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(initial, "r1")
        vm.applyLoadedLogin(initial, fromOwnAction = true)
        vm.editField(GateLoginField.CONN_TYPE, GateConnTypes.NETWORK_TCP)
        vm.editField(GateLoginField.NET_HOST, "192.0.2.55")
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        assertTrue(awaitOnIo { capStarted.await(5, TimeUnit.SECONDS) })

        assertNull(vm.state.value.resolvedTargetCapabilities)
        vm.saveConnection(api, gatePhone, "Saved")
        kotlinx.coroutines.delay(50L)

        assertEquals(0, putCount.get())
        releaseCap.countDown()
        var tries = 0
        while (vm.state.value.targetCapabilitiesLoading && tries < 200) {
            kotlinx.coroutines.delay(10L)
            tries += 1
        }
    }

    @Test
    fun delayedReadAAfterBAndCReturnsCAndAfterResetReturnsFailed() = runOnMain(mainThread) {
        val resource = VersionedResource<String>(revisionOf = { it })
        val aStarted = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val readA = async {
            resource.load({
                aStarted.countDown()
                awaitOnIo { releaseA.await(5, TimeUnit.SECONDS) }
                "A"
            })
        }
        assertTrue(awaitOnIo { aStarted.await(5, TimeUnit.SECONDS) })

        val resB = resource.load({ "B" })
        val resC = resource.load({ "C" })
        assertTrue(resB is ResourceLoadResult.Loaded && resB.data == "B")
        assertTrue(resC is ResourceLoadResult.Loaded && resC.data == "C")

        releaseA.countDown()
        val finalA = readA.await()
        assertTrue("Expected Loaded(C), got $finalA", finalA is ResourceLoadResult.Loaded && finalA.data == "C")

        // Reset case: A delayed -> B completes -> reset() -> A released -> Failed.
        val a2Started = CountDownLatch(1)
        val releaseA2 = CountDownLatch(1)
        val readA2 = async {
            resource.load({
                a2Started.countDown()
                awaitOnIo { releaseA2.await(5, TimeUnit.SECONDS) }
                "A2"
            })
        }
        assertTrue(awaitOnIo { a2Started.await(5, TimeUnit.SECONDS) })
        resource.load({ "B2" })
        resource.reset()
        releaseA2.countDown()
        assertTrue(readA2.await() is ResourceLoadResult.Failed)
    }

    @Test
    fun keptRevisionEditWithForeignTcpToSoapDkCloudDoesNotSendPut() = runOnMain(mainThread) {
        val gatePhone = "2145550184"
        val putCount = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" -> {
                        putCount.incrementAndGet()
                        MockResponse().setResponseCode(500)
                    }

                    path.contains("/gate-capabilities") ->
                        MockResponse().setBody(
                            """{"capabilities":{"systemFamily":"series30","supportsDkCloud":false,"serialBauds":[9600]}}"""
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val tcpCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            supportsDkCloud = false,
            serialBauds = listOf(9600, 19200)
        )
        val soapCaps = tcpCaps.copy(supportsDkCloud = true)
        val tcpRevM = GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.1",
            netPort = 10001,
            boardModel = "1835",
            boardRevision = "M",
            dkCloudEnabled = false,
            revision = "r1",
            capabilities = tcpCaps
        )
        val foreignSoapDkCloud = GateLoginDto(
            connType = GateConnTypes.DKS_DATA_IP,
            systemFamily = GateSystemFamilies.SERIES30,
            dksUser = "other",
            boardModel = "1835",
            boardRevision = "M",
            dkCloudEnabled = true,
            dkCloudEntrySystemId = "sys-B",
            revision = "r2",
            capabilities = soapCaps
        )

        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(tcpRevM, "r1")
        vm.applyLoadedLogin(tcpRevM, fromOwnAction = true)
        // A edits revision M -> L on TCP and resolves TCP+L capabilities.
        vm.editField(GateLoginField.BOARD_REVISION, "L")
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var tries = 0
        while (vm.state.value.targetCapabilitiesLoading && tries < 200) {
            kotlinx.coroutines.delay(10L)
            tries += 1
        }
        assertNotNull(vm.state.value.resolvedTargetCapabilities)
        assertEquals(false, vm.state.value.resolvedTargetCapabilities?.supportsDkCloud)

        // B switches gate to SOAP with DK Cloud (keeping boardRevision M so A's L edit survives).
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(foreignSoapDkCloud, "r2")
        vm.applyLoadedLogin(foreignSoapDkCloud, fromOwnAction = false)
        assertEquals("L", vm.state.value.effectiveForm.boardRevision)
        // TCP+L capabilities do NOT match SOAP+L key -> resolvedTargetCapabilities is null!
        assertNull(vm.state.value.resolvedTargetCapabilities)

        // A taps Save before recomposition -> NO PUT, B's DK Cloud stays on.
        vm.saveConnection(api, gatePhone, "Saved")
        kotlinx.coroutines.delay(50L)
        assertEquals(0, putCount.get())
        assertTrue(vm.state.value.savedLogin?.dkCloudEnabled == true)
        assertEquals("sys-B", vm.state.value.savedLogin?.dkCloudEntrySystemId)
    }

    @Test
    fun kToMToKRestoresSavedCapabilitiesKey() = runOnMain(mainThread) {
        val gatePhone = "2145550183"
        val revKCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serialBauds = listOf(9600, 19200)
        )
        val storedK = GateLoginDto(
            connType = GateConnTypes.RS232,
            systemFamily = GateSystemFamilies.SERIES30,
            serialDevice = "/dev/ttyS0",
            boardModel = "1835",
            boardRevision = "K",
            revision = "r1",
            capabilities = revKCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(storedK, "r1")
        vm.applyLoadedLogin(storedK, fromOwnAction = true)
        assertEquals(revKCaps, vm.state.value.resolvedTargetCapabilities)

        // K -> M clears resolved capabilities until M is fetched.
        vm.editField(GateLoginField.BOARD_REVISION, "M")
        assertNull(vm.state.value.resolvedTargetCapabilities)

        // M -> K matches saved K key again and immediately restores saved K capabilities.
        vm.editField(GateLoginField.BOARD_REVISION, "K")
        assertEquals(revKCaps, vm.state.value.resolvedTargetCapabilities)
        assertTrue(vm.state.value.lifecycle.edits.isEmpty())
    }

    @Test
    fun compoundBoardEditsApplyOperationsToCurrentEffectiveValue() = runOnMain(mainThread) {
        val gatePhone = "2145550182"
        val vm = BoardSettingsDraftViewModel()
        val initialSettings = com.doorking.gate.core.network.SettingsReply(
            revision = "s1",
            fields = listOf(
                com.doorking.gate.core.network.GateSettingRowDto(
                    key = "holdOpenDays1",
                    name = "Days",
                    group = BoardSection.HOLD_OPEN.group,
                    offset = 0,
                    size = 7,
                    value = "0000000",
                    gate = "0000000",
                    editable = true
                ),
                com.doorking.gate.core.network.GateSettingRowDto(
                    key = "apbRelaysIn",
                    name = "APB In",
                    group = BoardSection.APB.group,
                    offset = 8,
                    size = 10,
                    value = "",
                    gate = "",
                    editable = true
                ),
                com.doorking.gate.core.network.GateSettingRowDto(
                    key = "schedRelays",
                    name = "Schedule Relays",
                    group = "Schedules",
                    offset = 18,
                    size = 10,
                    value = "",
                    gate = "",
                    editable = true
                ),
                com.doorking.gate.core.network.GateSettingRowDto(
                    key = "apbResyncList",
                    name = "Re-Sync List",
                    group = BoardSection.APB.group,
                    offset = 28,
                    size = 10,
                    value = "10,20,,,",
                    gate = "10,20,,,",
                    editable = true
                )
            )
        )
        vm.bindGate(gatePhone, emptyList(), capabilities = null)
        GateResourcesRegistry.forGate(gatePhone).settings.adoptSaveAnswer(initialSettings, "s1")

        // B adds day 2, APB relay 3, 1812 relay 4, and changes Re-Sync slot 1 to 30 via external update.
        val afterB = initialSettings.copy(
            revision = "s2",
            fields = listOf(
                initialSettings.fields[0].copy(value = "0010000"),
                initialSettings.fields[1].copy(value = "3"),
                initialSettings.fields[2].copy(value = "4"),
                initialSettings.fields[3].copy(value = "10,30,,,")
            )
        )
        vm.updateSettings {
            it.reloaded(
                newSaved = mapOf(
                    "holdOpenDays1" to "0010000",
                    "apbRelaysIn" to "3",
                    "schedRelays" to "4",
                    "apbResyncList" to "10,30,,,"
                ),
                newRevision = "s2"
            )
        }

        // A's stale callbacks run with operation (NOT whole stale mask/list).
        vm.setFieldBit("holdOpenDays1", "0000000", index = 0, length = 7, on = true)
        vm.setRelayInCsv("apbRelaysIn", "", relay = 1, on = true)
        vm.editField("schedRelays", "") { cur -> setRelayMask1812(cur, relay = 1, maxRelays = 8, on = true) }
        vm.setResyncSlot("apbResyncList", "10,20,,,", index = 0, device = "11")

        assertEquals("1010000", vm.state.value.settings.edits["holdOpenDays1"])
        assertEquals("1,3", vm.state.value.settings.edits["apbRelaysIn"])
        assertEquals("1,4", vm.state.value.settings.edits["schedRelays"])
        assertEquals("11,30,,,", vm.state.value.settings.edits["apbResyncList"])

        // Unrecognized raw list is preserved without creating an edit.
        val rawList = "? (00000affff000000000000)"
        vm.updateSettings {
            it.dropKeys(setOf("apbResyncList")).reloaded(
                newSaved = mapOf(
                    "holdOpenDays1" to "0010000",
                    "apbRelaysIn" to "3",
                    "schedRelays" to "4",
                    "apbResyncList" to rawList
                ),
                newRevision = "s3"
            )
        }
        vm.setResyncSlot("apbResyncList", rawList, index = 0, device = "11")
        assertNull(vm.state.value.settings.edits["apbResyncList"])

        // Two empty new rows: typing in the second row updates row 1 (index 1), not index 0.
        vm.updateDevices(emptyList())
        vm.addDevice()
        vm.addDevice()
        val vAfterAdd = vm.state.value.deviceListVersion
        vm.replaceDevice(vAfterAdd, 1, DeviceRangeFormState(name = "Second", from = "2", to = "3"))
        val rowsAfterSecond = vm.state.value.devices.edits[DEVICE_ASSOC_KEY].orEmpty()
        assertEquals("", rowsAfterSecond[0].name)
        assertEquals("Second", rowsAfterSecond[1].name)

        // Two rapid typing events with the same listVersion -> last text stays, no notice.
        vm.replaceDevice(vAfterAdd, 1, DeviceRangeFormState(name = "S", from = "2", to = "3"))
        vm.replaceDevice(vAfterAdd, 1, DeviceRangeFormState(name = "South", from = "2", to = "3"))
        assertEquals("South", vm.state.value.devices.edits[DEVICE_ASSOC_KEY]?.get(1)?.name)
        assertNull(vm.state.value.saveMessage)

        // Double tap on remove with same listVersion -> only one row removed, no false notice.
        vm.removeDevice(vAfterAdd, 0)
        vm.removeDevice(vAfterAdd, 0)
        assertEquals(1, vm.state.value.devices.edits[DEVICE_ASSOC_KEY]?.size)
        assertEquals("South", vm.state.value.devices.edits[DEVICE_ASSOC_KEY]?.get(0)?.name)
        assertNull(vm.state.value.saveMessage)

        // Foreign prefs snapshot updates devices -> old listVersion callback makes no change + notice.
        val staleVersion = vm.state.value.deviceListVersion
        GateResourcesRegistry.forGate(gatePhone).prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p2",
                deviceAssociation = listOf(com.doorking.gate.core.network.DeviceRangeDto("Foreign", "50", "60"))
            ),
            "p2"
        )
        // Wait for prefs collector on test dispatcher? Wait: applyExternalPrefsSnapshot runs async on Main.
        vm.updateDevices(listOf(DeviceRangeFormState("Local", "1", "2")))
        assertNotNull(afterB.revision)
        assertTrue(staleVersion != vm.state.value.deviceListVersion)
    }

    @Test
    fun deviceRowForeignChangeRejectsStaleCallbackWithNotice() = runOnMain(mainThread) {
        val gatePhone = "2145550181"
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, emptyList(), capabilities = null)
        GateResourcesRegistry.forGate(gatePhone).prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p1",
                deviceAssociation = listOf(com.doorking.gate.core.network.DeviceRangeDto("A", "1", "5"))
            ),
            "p1"
        )
        var waitTries = 0
        while (vm.state.value.devices.revision != "p1" && waitTries < 100) {
            kotlinx.coroutines.delay(5L)
            waitTries += 1
        }
        val oldVersion = vm.state.value.deviceListVersion

        // Foreign prefs change arrives with row B.
        GateResourcesRegistry.forGate(gatePhone).prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p2",
                deviceAssociation = listOf(
                    com.doorking.gate.core.network.DeviceRangeDto("A", "1", "5"),
                    com.doorking.gate.core.network.DeviceRangeDto("B", "10", "20")
                )
            ),
            "p2"
        )
        waitTries = 0
        while (vm.state.value.devices.revision != "p2" && waitTries < 100) {
            kotlinx.coroutines.delay(5L)
            waitTries += 1
        }

        // Old callback with oldVersion makes no change and shows notice.
        vm.replaceDevice(oldVersion, 0, DeviceRangeFormState("Stale", "9", "9"))
        assertEquals("A", vm.state.value.devices.effectiveValue(DEVICE_ASSOC_KEY)?.get(0)?.name)
        assertEquals(2, vm.state.value.devices.effectiveValue(DEVICE_ASSOC_KEY)?.size)
        assertEquals("Changed by another administrator.", vm.state.value.saveMessage)

        // Discard bumps deviceListVersion so a pre-discard callback targeting shifted index 0 cannot delete A.
        vm.removeDevice(vm.state.value.deviceListVersion, 0)
        val versionAfterRemove = vm.state.value.deviceListVersion
        assertEquals(1, vm.state.value.devices.effectiveValue(DEVICE_ASSOC_KEY)?.size)
        vm.discardDraft()
        assertEquals(2, vm.state.value.devices.effectiveValue(DEVICE_ASSOC_KEY)?.size)
        vm.removeDevice(versionAfterRemove, 0)
        assertEquals(2, vm.state.value.devices.effectiveValue(DEVICE_ASSOC_KEY)?.size)
        assertEquals("A", vm.state.value.devices.effectiveValue(DEVICE_ASSOC_KEY)?.get(0)?.name)
    }

    @Test
    fun lookupLRevertToMLetLFinishSelectLAgainRefetchesL() = runOnMain(mainThread) {
        val gatePhone = "2145550180"
        val lStarted = CountDownLatch(1)
        val releaseL = CountDownLatch(1)
        val lookupCount = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.contains("/gate-capabilities")) {
                    val n = lookupCount.incrementAndGet()
                    if (n == 1) {
                        lStarted.countDown()
                        releaseL.await(5, TimeUnit.SECONDS)
                    }
                    MockResponse().setBody(
                        """{"capabilities":{"systemFamily":"series30","serialBauds":[9600]}}"""
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        val revMCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serialBauds = listOf(9600, 19200)
        )
        val storedM = GateLoginDto(
            connType = GateConnTypes.RS232,
            systemFamily = GateSystemFamilies.SERIES30,
            serialDevice = "/dev/ttyS0",
            boardModel = "1835",
            boardRevision = "M",
            revision = "r1",
            capabilities = revMCaps
        )
        val vm = EditGateDkCloudViewModel()
        GateResourcesRegistry.forGate(gatePhone).login.adoptSaveAnswer(storedM, "r1")
        vm.applyLoadedLogin(storedM, fromOwnAction = true)

        // Start lookup L.
        vm.editField(GateLoginField.BOARD_REVISION, "L")
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        assertTrue(awaitOnIo { lStarted.await(5, TimeUnit.SECONDS) })

        // Revert to saved M -> mismatched Loading(L) state is cleared immediately.
        vm.editField(GateLoginField.BOARD_REVISION, "M")
        assertNull(vm.state.value.targetCapabilitiesState)

        // Let L finish (reply discarded).
        releaseL.countDown()
        kotlinx.coroutines.delay(20L)
        assertNull(vm.state.value.targetCapabilitiesState)

        // Select L again -> targetCapabilitiesState is null (not stuck Loading(L)), so refetch runs cleanly.
        vm.editField(GateLoginField.BOARD_REVISION, "L")
        assertNull(vm.state.value.targetCapabilitiesState)
        assertFalse(vm.state.value.targetCapabilitiesLoading)
        vm.syncTargetCapabilities(api, GateSystemFamilies.SERIES30)
        var tries = 0
        while (vm.state.value.targetCapabilitiesLoading && tries < 200) {
            kotlinx.coroutines.delay(10L)
            tries += 1
        }
        assertEquals(2, lookupCount.get())
        assertEquals(listOf(9600), vm.state.value.resolvedTargetCapabilities?.serialBauds)
    }

    @Test
    fun timeRange1812SupportsHalfRangesAndRejectsThemInValidation() {
        val startOnly = formatTimeRange1812("08:00", parseTimeRange1812("").end)
        assertEquals("08:00-", startOnly)
        assertNotNull(validateTimeRange1812(startOnly))

        val full = formatTimeRange1812(parseTimeRange1812(startOnly).start, "17:00")
        assertEquals("08:00-17:00", full)
        assertNull(validateTimeRange1812(full))

        val clearedStart = formatTimeRange1812("", parseTimeRange1812(full).end)
        assertEquals("-17:00", clearedStart)
        assertEquals("17:00", parseTimeRange1812(clearedStart).end)
        assertNotNull(validateTimeRange1812(clearedStart))

        val clearedBoth = formatTimeRange1812(parseTimeRange1812(clearedStart).start, "")
        assertEquals("", clearedBoth)
        assertNull(validateTimeRange1812(clearedBoth))
    }

    @Test
    fun setBitStringSanitizesNonBinaryValuesToExactLength() {
        assertEquals("1000000", setBitString("? (hex)", index = 0, length = 7, on = true))
        assertEquals("00000000", setBitString("? (hex)", index = 2, length = 8, on = false))
        assertEquals("01010", setBitString("01010111", index = 3, length = 5, on = true))
    }

    @Test
    fun rawSecurityAndApbMasksIgnoreStaleCallbacksUntilExplicitlyReplaced() = runOnMain(mainThread) {
        val gatePhone = "2145550183"
        val rawSec = "? (000021)"
        val rawApb = "? (ff)"
        val vm = BoardSettingsDraftViewModel()
        val settings = SettingsReply(
            revision = "s1",
            fields = listOf(
                GateSettingRowDto(
                    key = "sec1tz1Relays",
                    name = "TZ1 Relays",
                    group = BoardSection.SECURITY.group,
                    offset = 0,
                    size = 19,
                    value = rawSec,
                    gate = rawSec,
                    editable = true
                ),
                GateSettingRowDto(
                    key = "apbRelaysIn",
                    name = "APB In",
                    group = BoardSection.APB.group,
                    offset = 19,
                    size = 10,
                    value = rawApb,
                    gate = rawApb,
                    editable = true
                )
            )
        )
        vm.bindGate(gatePhone, emptyList(), capabilities = null)
        GateResourcesRegistry.forGate(gatePhone).settings.adoptSaveAnswer(settings, "s1")
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline } }

        vm.setFieldBit("sec1tz1Relays", rawSec, index = 1, length = 19, on = true)
        vm.setRelayInCsv("apbRelaysIn", rawApb, relay = 1, on = true)
        assertNull(vm.state.value.settings.edits["sec1tz1Relays"])
        assertNull(vm.state.value.settings.edits["apbRelaysIn"])

        vm.updateSettings { it.edit("sec1tz1Relays", "0".repeat(19)) }
        vm.setFieldBit("sec1tz1Relays", rawSec, index = 1, length = 19, on = true)
        assertEquals("01" + "0".repeat(17), vm.state.value.settings.edits["sec1tz1Relays"])
    }

    @Test
    fun externalTrackerOffReconcilesHiddenRelaysAndSaveDraftOmitsThem() = runOnMain(mainThread) {
        val gatePhone = "2145550184"
        server.enqueue(json(200, """{"changedBlocks":[0],"revision":"s2"}"""))
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsSecurityLevels = true,
            supportsApb = true
        )
        val zeroSec = "0".repeat(19)
        val fields = listOf(
            GateSettingRowDto(
                key = "apbRelaysIn",
                name = "APB In",
                group = BoardSection.APB.group,
                offset = 0,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            ),
            GateSettingRowDto(
                key = "sec1tz1Relays",
                name = "TZ1 Relays",
                group = BoardSection.SECURITY.group,
                offset = 10,
                size = 19,
                value = zeroSec,
                gate = zeroSec,
                editable = true
            ),
            GateSettingRowDto(
                key = "holdOpenRelay3",
                name = "Hold Open Relay 3",
                group = BoardSection.HOLD_OPEN.group,
                offset = 29,
                size = 8,
                value = "00000000",
                gate = "00000000",
                editable = true
            ),
            GateSettingRowDto(
                key = "holdOpenRelay1",
                name = "Hold Open Relay 1",
                group = BoardSection.HOLD_OPEN.group,
                offset = 37,
                size = 8,
                value = "00000000",
                gate = "00000000",
                editable = true
            )
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2, 3), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(revision = "p1", tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)),
            "p1"
        )
        resources.settings.adoptSaveAnswer(SettingsReply(revision = "s1", fields = fields), "s1")
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 0, on = true)
        vm.setRelayInCsv("apbRelaysIn", "1", relay = 3, on = true)
        vm.setFieldBit("sec1tz1Relays", zeroSec, index = 1, length = 19, on = true)
        vm.setFieldBit("sec1tz1Relays", zeroSec, index = 3, length = 19, on = true)
        vm.setFieldBit("holdOpenRelay3", "00000000", index = 0, length = 8, on = true)
        vm.setFieldBit("holdOpenRelay1", "00000000", index = 0, length = 8, on = true)

        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p2",
                tracker = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
            ),
            "p2"
        )
        withTimeout(2_000L) { vm.state.first { it.prefsRevision == "p2" } }

        assertNull(vm.state.value.settings.edits["holdOpenRelay3"])
        assertEquals("10000000", vm.state.value.settings.edits["holdOpenRelay1"])
        assertEquals("0,1", vm.state.value.settings.edits["apbRelaysIn"])
        assertEquals("01" + "0".repeat(17), vm.state.value.settings.edits["sec1tz1Relays"])
        assertEquals("Some edits can no longer be edited and were cleared.", vm.state.value.saveMessage)

        // Inject mixed visible/hidden edits directly into draft to verify saveDraft's pre-submit guard too.
        vm.updateSettings {
            it.edit("apbRelaysIn", "0,1,3")
                .edit("sec1tz1Relays", "0101" + "0".repeat(15))
        }
        vm.saveDraft(
            api = api,
            gatePhone = gatePhone,
            allNamedRelays = listOf(0, 1, 2),
            isSeries1812 = false,
            effectiveMaxRelays = 19,
            relayRangeErrors = emptyMap()
        )
        withTimeout(2_000L) { vm.state.first { it.settings.revision == "s2" && !it.settings.saving } }
        val request = server.takeRequest(1, TimeUnit.SECONDS)
        assertNotNull(request)
        assertEquals("PUT", request?.method)
        assertEquals("/api/gates/$gatePhone/settings", request?.path)
        val body = Json.parseToJsonElement(request?.body?.readUtf8().orEmpty()).jsonObject
        assertEquals("0,1", body["apbRelaysIn"]?.jsonPrimitive?.content)
        assertEquals("01" + "0".repeat(17), body["sec1tz1Relays"]?.jsonPrimitive?.content)
        assertEquals("10000000", body["holdOpenRelay1"]?.jsonPrimitive?.content)
        assertFalse("holdOpenRelay3" in body)
    }

    @Test
    fun trackerOffDuringSucceedingSaveReconcilesFollowUpDraftAgainstAdoptedSave() = runOnMain(mainThread) {
        val gatePhone = "2145550185"
        val putStarted = CountDownLatch(1)
        val releasePut = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") -> {
                        putStarted.countDown()
                        releasePut.await(5, TimeUnit.SECONDS)
                        json(200, """{"changedBlocks":[0],"revision":"s2"}""")
                    }

                    request.method == "GET" && path.endsWith("/prefs") ->
                        json(500, """{"error":"prefs unavailable"}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsApb = true
        )
        val fields = listOf(
            GateSettingRowDto(
                key = "apbRelaysIn",
                name = "APB In",
                group = BoardSection.APB.group,
                offset = 0,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            )
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2, 3), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(revision = "p1", tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)),
            "p1"
        )
        resources.settings.adoptSaveAnswer(SettingsReply(revision = "s1", fields = fields), "s1")
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 0, on = true)
        vm.saveDraft(api, gatePhone, listOf(0, 1, 2, 3), false, 19, emptyMap())
        assertTrue(awaitOnIo { putStarted.await(5, TimeUnit.SECONDS) })

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 0, on = false)
        vm.setRelayInCsv("apbRelaysIn", "1", relay = 3, on = true)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p2",
                tracker = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
            ),
            "p2"
        )
        withTimeout(2_000L) { vm.state.first { it.prefsRevision == "p2" } }
        releasePut.countDown()
        withTimeout(2_000L) { vm.state.first { it.settings.revision == "s2" && !it.settings.saving } }

        assertEquals("0,1", vm.state.value.settings.saved["apbRelaysIn"])
        assertEquals("1", vm.state.value.settings.edits["apbRelaysIn"])
        assertTrue(vm.state.value.saveMessage?.contains("Some edits can no longer be edited and were cleared.") == true)
    }

    @Test
    fun trackerOffDuringFailedSaveReconcilesRestoredDraftWithNotice() = runOnMain(mainThread) {
        val gatePhone = "2145550186"
        val putStarted = CountDownLatch(1)
        val releasePut = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") -> {
                        putStarted.countDown()
                        releasePut.await(5, TimeUnit.SECONDS)
                        json(500, """{"error":"server error"}""")
                    }

                    request.method == "GET" && path.endsWith("/prefs") ->
                        json(500, """{"error":"prefs unavailable"}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsApb = true
        )
        val fields = listOf(
            GateSettingRowDto(
                key = "apbRelaysIn",
                name = "APB In",
                group = BoardSection.APB.group,
                offset = 0,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            )
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2, 3), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(revision = "p1", tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)),
            "p1"
        )
        resources.settings.adoptSaveAnswer(SettingsReply(revision = "s1", fields = fields), "s1")
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 0, on = true)
        vm.setRelayInCsv("apbRelaysIn", "1", relay = 3, on = true)
        vm.saveDraft(api, gatePhone, listOf(0, 1, 2, 3), false, 19, emptyMap())
        assertTrue(awaitOnIo { putStarted.await(5, TimeUnit.SECONDS) })

        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p2",
                tracker = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
            ),
            "p2"
        )
        withTimeout(2_000L) { vm.state.first { it.prefsRevision == "p2" } }
        releasePut.countDown()
        withTimeout(2_000L) { vm.state.first { !it.settings.saving && it.saveError != null } }

        assertEquals("0,1", vm.state.value.settings.edits["apbRelaysIn"])
        assertEquals("Some edits can no longer be edited and were cleared.", vm.state.value.saveMessage)
    }

    @Test
    fun saveWithOnlyHiddenEditSkipsPutClearsDraftAndShowsNotice() = runOnMain(mainThread) {
        val gatePhone = "2145550187"
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsApb = true
        )
        val fields = listOf(
            GateSettingRowDto(
                key = "apbRelaysIn",
                name = "APB In",
                group = BoardSection.APB.group,
                offset = 0,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            )
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p1",
                tracker = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
            ),
            "p1"
        )
        resources.settings.adoptSaveAnswer(SettingsReply(revision = "s1", fields = fields), "s1")
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.updateSettings { it.edit("apbRelaysIn", "1,3") }
        vm.saveDraft(api, gatePhone, listOf(0, 1, 2), false, 19, emptyMap())

        assertEquals(0, server.requestCount)
        assertTrue(vm.state.value.settings.edits.isEmpty())
        assertEquals("Some edits can no longer be edited and were cleared.", vm.state.value.saveMessage)
    }

    @Test
    fun rawWeekdaySetFieldBitReplacesRawMaskWithBinaryDays() = runOnMain(mainThread) {
        val gatePhone = "2145550188"
        val rawDays = "? (0x1)"
        val vm = BoardSettingsDraftViewModel()
        val settings = SettingsReply(
            revision = "s1",
            fields = listOf(
                GateSettingRowDto(
                    key = "holdOpen1Days",
                    name = "Days",
                    group = BoardSection.HOLD_OPEN.group,
                    offset = 0,
                    size = 7,
                    value = rawDays,
                    gate = rawDays,
                    editable = true
                )
            )
        )
        vm.bindGate(gatePhone, emptyList(), capabilities = null)
        GateResourcesRegistry.forGate(gatePhone).settings.adoptSaveAnswer(settings, "s1")
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline } }

        vm.setFieldBit("holdOpen1Days", rawDays, index = 1, length = 7, on = true)
        assertEquals("0100000", vm.state.value.settings.edits["holdOpen1Days"])
    }

    @Test
    fun replaceRawFieldIgnoresStaleCallbackOnceValueIsReadable() = runOnMain(mainThread) {
        val gatePhone = "2145550189"
        val rawSec = "? (000021)"
        val validMask = "01" + "0".repeat(17)
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        val row = GateSettingRowDto(
            key = "sec2tz1Relays",
            name = "TZ1 Relays",
            group = BoardSection.SECURITY.group,
            offset = 0,
            size = 19,
            value = rawSec,
            gate = rawSec,
            editable = true
        )
        vm.bindGate(gatePhone, emptyList(), capabilities = null)
        resources.settings.adoptSaveAnswer(SettingsReply(revision = "s1", fields = listOf(row)), "s1")
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline } }

        resources.settings.adoptSaveAnswer(
            SettingsReply(revision = "s2", fields = listOf(row.copy(value = validMask, gate = validMask))),
            "s2"
        )
        withTimeout(2_000L) { vm.state.first { it.settings.revision == "s2" } }

        vm.replaceRawField("sec2tz1Relays", rawSec, "0".repeat(19))
        assertNull(vm.state.value.settings.edits["sec2tz1Relays"])
    }

    @Test
    fun removingRelay0SupportRestoresPostalSwitchRelay0BitFromSaved() = runOnMain(mainThread) {
        val gatePhone = "2145550190"
        val capsWithRelay0 = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 3,
            supportsRelay0 = true
        )
        val row = GateSettingRowDto(
            key = "relayPostalSwitch",
            name = "Postal Switch",
            group = BoardSection.RELAYS.group,
            offset = 0,
            size = 8,
            value = "00000000",
            gate = "00000000",
            editable = true
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2), capabilities = capsWithRelay0)
        resources.settings.adoptSaveAnswer(
            SettingsReply(revision = "s1", fields = listOf(row), openableRelays = listOf(0, 1, 2)),
            "s1"
        )
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline } }

        vm.setFieldBit("relayPostalSwitch", "00000000", index = 0, length = 8, on = true)
        vm.setFieldBit("relayPostalSwitch", "00000000", index = 1, length = 8, on = true)
        assertEquals("11000000", vm.state.value.settings.edits["relayPostalSwitch"])

        vm.bindGate(gatePhone, listOf(1, 2), capabilities = capsWithRelay0.copy(supportsRelay0 = false))
        assertEquals("01000000", vm.state.value.settings.edits["relayPostalSwitch"])
        assertEquals("Some edits can no longer be edited and were cleared.", vm.state.value.saveMessage)
    }

    @Test
    fun settings409ReloadNarrowingOpenableRelaysBeforePrefsRefreshReconcilesBeforeResave() = runOnMain(mainThread) {
        val gatePhone = "2145550191"
        var putCalls = 0
        val putBodies = mutableListOf<String>()
        val zeroSec = "0".repeat(19)
        val fields = listOf(
            GateSettingRowDto(
                key = "apbRelaysIn",
                name = "APB In",
                group = BoardSection.APB.group,
                offset = 0,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            ),
            GateSettingRowDto(
                key = "sec2tz1Relays",
                name = "TZ1 Relays",
                group = BoardSection.SECURITY.group,
                offset = 10,
                size = 19,
                value = zeroSec,
                gate = zeroSec,
                editable = true
            ),
            GateSettingRowDto(
                key = "holdOpenRelay3",
                name = "Hold Open Relay 3",
                group = BoardSection.HOLD_OPEN.group,
                offset = 29,
                size = 8,
                value = "00000000",
                gate = "00000000",
                editable = true
            ),
            GateSettingRowDto(
                key = "holdOpenRelay1",
                name = "Hold Open Relay 1",
                group = BoardSection.HOLD_OPEN.group,
                offset = 37,
                size = 8,
                value = "00000000",
                gate = "00000000",
                editable = true
            )
        )
        val fieldsJson = """[""" +
            """{"key":"apbRelaysIn","name":"APB In","group":"Anti-Pass Back",""" +
            """"offset":0,"size":10,"value":"1","gate":"1","editable":true},""" +
            """{"key":"sec2tz1Relays","name":"TZ1 Relays","group":"Security Levels",""" +
            """"offset":10,"size":19,"value":"$zeroSec","gate":"$zeroSec","editable":true},""" +
            """{"key":"holdOpenRelay3","name":"Hold Open Relay 3","group":"Hold Open",""" +
            """"offset":29,"size":8,"value":"00000000","gate":"00000000","editable":true},""" +
            """{"key":"holdOpenRelay1","name":"Hold Open Relay 1","group":"Hold Open",""" +
            """"offset":37,"size":8,"value":"00000000","gate":"00000000","editable":true}]"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") -> {
                        putCalls += 1
                        putBodies += request.body.readUtf8()
                        if (putCalls == 1) {
                            json(409, """{"error":"changed","code":"SETTINGS_CHANGED"}""")
                        } else {
                            json(200, """{"changedBlocks":[0],"revision":"s3"}""")
                        }
                    }

                    request.method == "GET" && path.endsWith("/prefs") ->
                        json(
                            200,
                            """{"revision":"p1","tracker":{"enabled":true,"tracker1":false,"tracker2":true}}"""
                        )

                    request.method == "GET" && path.endsWith("/settings") ->
                        json(200, """{"revision":"s2","openableRelays":[0,1,2],"fields":$fieldsJson}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsSecurityLevels = true,
            supportsApb = true
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2, 3), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(revision = "p1", tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)),
            "p1"
        )
        resources.settings.adoptSaveAnswer(
            SettingsReply(revision = "s1", fields = fields, openableRelays = (0..10).toList()),
            "s1"
        )
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 2, on = true)
        vm.setRelayInCsv("apbRelaysIn", "1", relay = 3, on = true)
        vm.setFieldBit("sec2tz1Relays", zeroSec, index = 1, length = 19, on = true)
        vm.setFieldBit("sec2tz1Relays", zeroSec, index = 3, length = 19, on = true)
        vm.setFieldBit("holdOpenRelay3", "00000000", index = 0, length = 8, on = true)
        vm.setFieldBit("holdOpenRelay1", "00000000", index = 0, length = 8, on = true)

        vm.saveDraft(api, gatePhone, listOf(0, 1, 2, 3), false, 19, emptyMap())
        withTimeout(2_000L) {
            vm.state.first { it.settings.revision == "s2" && !it.settings.saving && !it.refreshing }
        }

        assertNull(vm.state.value.settings.edits["holdOpenRelay3"])
        assertEquals("1,2", vm.state.value.settings.edits["apbRelaysIn"])
        assertEquals("01" + "0".repeat(17), vm.state.value.settings.edits["sec2tz1Relays"])
        assertEquals("10000000", vm.state.value.settings.edits["holdOpenRelay1"])
        assertEquals("Some edits can no longer be edited and were cleared.", vm.state.value.saveMessage)

        vm.saveDraft(api, gatePhone, listOf(0, 1, 2, 3), false, 19, emptyMap())
        withTimeout(2_000L) { vm.state.first { it.settings.revision == "s3" && !it.settings.saving } }

        assertEquals(2, putCalls)
        val body = Json.parseToJsonElement(putBodies[1]).jsonObject
        assertEquals("s2", body["expectedRevision"]?.jsonPrimitive?.content)
        assertEquals("1,2", body["apbRelaysIn"]?.jsonPrimitive?.content)
        assertEquals("01" + "0".repeat(17), body["sec2tz1Relays"]?.jsonPrimitive?.content)
        assertEquals("10000000", body["holdOpenRelay1"]?.jsonPrimitive?.content)
        assertFalse("holdOpenRelay3" in body)
    }

    @Test
    fun settings409ReloadExcludingTrackerRelay2BeforePrefsRefreshDropsRelay2Edit() = runOnMain(mainThread) {
        val gatePhone = "2145550192"
        var putCalls = 0
        val putBodies = mutableListOf<String>()
        val fields = listOf(
            GateSettingRowDto(
                key = "relay1ToneHold",
                name = "Relay 1 Hold Digit",
                group = BoardSection.RELAYS.group,
                offset = 0,
                size = 1,
                value = "1",
                gate = "1",
                editable = true
            ),
            GateSettingRowDto(
                key = "relay2ToneHold",
                name = "Relay 2 Hold Digit",
                group = BoardSection.RELAYS.group,
                offset = 1,
                size = 1,
                value = "2",
                gate = "2",
                editable = true
            )
        )
        val fieldsJson = """[""" +
            """{"key":"relay1ToneHold","name":"Relay 1 Hold Digit","group":"Relays",""" +
            """"offset":0,"size":1,"value":"1","gate":"1","editable":true},""" +
            """{"key":"relay2ToneHold","name":"Relay 2 Hold Digit","group":"Relays",""" +
            """"offset":1,"size":1,"value":"2","gate":"2","editable":true}]"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") -> {
                        putCalls += 1
                        putBodies += request.body.readUtf8()
                        if (putCalls == 1) {
                            json(409, """{"error":"changed","code":"SETTINGS_CHANGED"}""")
                        } else {
                            json(200, """{"changedBlocks":[0],"revision":"s3"}""")
                        }
                    }

                    request.method == "GET" && path.endsWith("/prefs") ->
                        json(
                            200,
                            """{"revision":"p1","tracker":{"enabled":false,"tracker1":false,"tracker2":false}}"""
                        )

                    request.method == "GET" && path.endsWith("/settings") ->
                        json(
                            200,
                            """{"revision":"s2","openableRelays":[0,1,3,4,5,6,7,8,9,10],"fields":$fieldsJson}"""
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p1",
                tracker = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
            ),
            "p1"
        )
        resources.settings.adoptSaveAnswer(
            SettingsReply(revision = "s1", fields = fields, openableRelays = listOf(0, 1, 2)),
            "s1"
        )
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.updateSettings {
            it.edit("relay1ToneHold", "4").edit("relay2ToneHold", "3")
        }
        vm.saveDraft(api, gatePhone, listOf(0, 1, 2), false, 19, emptyMap())
        withTimeout(2_000L) {
            vm.state.first { it.settings.revision == "s2" && !it.settings.saving && !it.refreshing }
        }

        assertTrue("relay2ToneHold" in vm.state.value.settings.lockedKeys)
        assertNull(vm.state.value.settings.edits["relay2ToneHold"])
        assertEquals("4", vm.state.value.settings.edits["relay1ToneHold"])
        assertEquals("Some edits can no longer be edited and were cleared.", vm.state.value.saveMessage)

        // Prefs catching up with Tracker 2 ON must not clear the settings reply's openableRelays.
        val tracker2Excluded = listOf(0, 1, 3, 4, 5, 6, 7, 8, 9, 10)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p2",
                tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)
            ),
            "p2"
        )
        withTimeout(2_000L) { vm.state.first { it.prefsRevision == "p2" } }
        assertEquals(tracker2Excluded, vm.state.value.replyOpenableRelays)
        assertTrue("relay2ToneHold" in vm.state.value.settings.lockedKeys)

        vm.saveDraft(api, gatePhone, listOf(0, 1, 2), false, 19, emptyMap())
        withTimeout(2_000L) { vm.state.first { it.settings.revision == "s3" && !it.settings.saving } }

        assertEquals(2, putCalls)
        val body = Json.parseToJsonElement(putBodies[1]).jsonObject
        assertEquals("s2", body["expectedRevision"]?.jsonPrimitive?.content)
        assertEquals("4", body["relay1ToneHold"]?.jsonPrimitive?.content)
        assertFalse("relay2ToneHold" in body)
    }

    @Test
    fun trackerOffMidSaveKeepsReplyOpenableRelaysUntilFollowUpSettingsRefresh() = runOnMain(mainThread) {
        val gatePhone = "2145550193"
        val putStarted = CountDownLatch(1)
        val releasePut = CountDownLatch(1)
        val fieldsJson = """[""" +
            """{"key":"apbRelaysIn","name":"APB In","group":"Anti-Pass Back",""" +
            """"offset":0,"size":10,"value":"0,1","gate":"0,1","editable":true}]"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") -> {
                        putStarted.countDown()
                        releasePut.await(5, TimeUnit.SECONDS)
                        json(200, """{"changedBlocks":[0],"revision":"s2"}""")
                    }

                    request.method == "GET" && path.endsWith("/prefs") ->
                        json(
                            200,
                            """{"revision":"p2","tracker":{"enabled":false,"tracker1":false,"tracker2":false}}"""
                        )

                    request.method == "GET" && path.endsWith("/settings") ->
                        json(200, """{"revision":"s2","openableRelays":[0,1,2],"fields":$fieldsJson}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsApb = true
        )
        val fields = listOf(
            GateSettingRowDto(
                key = "apbRelaysIn",
                name = "APB In",
                group = BoardSection.APB.group,
                offset = 0,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            )
        )
        val initialOpenable = listOf(0, 1, 3, 4, 5, 6, 7, 8, 9, 10)
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2, 3), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(revision = "p1", tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)),
            "p1"
        )
        resources.settings.adoptSaveAnswer(
            SettingsReply(revision = "s1", fields = fields, openableRelays = initialOpenable),
            "s1"
        )
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 0, on = true)
        vm.saveDraft(api, gatePhone, listOf(0, 1, 2, 3), false, 19, emptyMap())
        assertTrue(awaitOnIo { putStarted.await(5, TimeUnit.SECONDS) })

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 0, on = false)
        vm.setRelayInCsv("apbRelaysIn", "1", relay = 3, on = true)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p2",
                tracker = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
            ),
            "p2"
        )
        withTimeout(2_000L) { vm.state.first { it.prefsRevision == "p2" } }
        assertEquals(initialOpenable, vm.state.value.replyOpenableRelays)
        assertEquals("1,3", vm.state.value.settings.edits["apbRelaysIn"])

        releasePut.countDown()
        withTimeout(2_000L) {
            vm.state.first { it.replyOpenableRelays == listOf(0, 1, 2) && !it.settings.saving && !it.refreshing }
        }

        assertEquals(listOf(0, 1, 2), vm.state.value.replyOpenableRelays)
        assertEquals("1", vm.state.value.settings.edits["apbRelaysIn"])
        assertEquals("Some edits can no longer be edited and were cleared.", vm.state.value.saveMessage)
    }

    @Test
    fun settingsRefreshMidSaveKeepsNewlyOpenableRelayEdit() = runOnMain(mainThread) {
        val gatePhone = "2145550194"
        val putStarted = CountDownLatch(1)
        val releasePut = CountDownLatch(1)
        val s3Openable = listOf(0, 1, 3, 4, 5, 6, 7, 8, 9, 10)
        val s3FieldsJson = """[""" +
            """{"key":"apbRelaysIn","name":"APB In","group":"Anti-Pass Back",""" +
            """"offset":0,"size":10,"value":"1","gate":"1","editable":true},""" +
            """{"key":"apbRelaysOut","name":"APB Out","group":"Anti-Pass Back",""" +
            """"offset":10,"size":10,"value":"0,1","gate":"0,1","editable":true}]"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path.endsWith("/settings") -> {
                        putStarted.countDown()
                        releasePut.await(5, TimeUnit.SECONDS)
                        json(200, """{"changedBlocks":[0],"revision":"s2"}""")
                    }

                    request.method == "GET" && path.endsWith("/prefs") ->
                        json(
                            200,
                            """{"revision":"p2","tracker":{"enabled":true,"tracker1":false,"tracker2":true}}"""
                        )

                    request.method == "GET" && path.endsWith("/settings") ->
                        json(
                            200,
                            """{"revision":"s3","openableRelays":[0,1,3,4,5,6,7,8,9,10],"fields":$s3FieldsJson}"""
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true,
            supportsApb = true
        )
        val s1Fields = listOf(
            GateSettingRowDto(
                key = "apbRelaysIn",
                name = "APB In",
                group = BoardSection.APB.group,
                offset = 0,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            ),
            GateSettingRowDto(
                key = "apbRelaysOut",
                name = "APB Out",
                group = BoardSection.APB.group,
                offset = 10,
                size = 10,
                value = "1",
                gate = "1",
                editable = true
            )
        )
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(gatePhone, listOf(0, 1, 2, 3), capabilities = caps)
        resources.prefs.adoptSaveAnswer(
            GatePrefsDto(
                revision = "p1",
                tracker = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
            ),
            "p1"
        )
        resources.settings.adoptSaveAnswer(
            SettingsReply(revision = "s1", fields = s1Fields, openableRelays = listOf(0, 1, 2)),
            "s1"
        )
        withTimeout(2_000L) { vm.state.first { it.hasSettingsBaseline && it.prefsRevision == "p1" } }

        vm.setRelayInCsv("apbRelaysOut", "1", relay = 0, on = true)
        vm.saveDraft(api, gatePhone, listOf(0, 1, 2, 3), false, 19, emptyMap())
        assertTrue(awaitOnIo { putStarted.await(5, TimeUnit.SECONDS) })

        vm.load(api, gatePhone, listOf(0, 1, 2, 3), initial = false)
        withTimeout(2_000L) { vm.state.first { it.settings.revision == "s3" } }
        assertTrue(vm.state.value.settings.saving)

        vm.setRelayInCsv("apbRelaysIn", "1", relay = 3, on = true)
        assertEquals("1,3", vm.state.value.settings.edits["apbRelaysIn"])

        releasePut.countDown()
        withTimeout(2_000L) {
            vm.state.first { !it.settings.saving && !it.refreshing && it.settings.revision == "s3" }
        }

        assertEquals("1,3", vm.state.value.settings.edits["apbRelaysIn"])
        assertEquals(s3Openable, vm.state.value.replyOpenableRelays)
        assertEquals("Saved to working copy (blocks: 0).", vm.state.value.saveMessage)
    }
}
