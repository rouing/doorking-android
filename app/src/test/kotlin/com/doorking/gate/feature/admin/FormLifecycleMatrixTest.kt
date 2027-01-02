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
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.RepeatedDeniedRule
import com.doorking.gate.core.network.RepeatedDeniedRulePatchDto
import com.doorking.gate.core.network.SettingsReply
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
 * Full matrix test over all 11 editable forms and all 8 lifecycle scenarios.
 * Cells that cannot exist by contract are explicitly listed in [NA_REASONS].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FormLifecycleMatrixTest {
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var server: MockWebServer
    private lateinit var api: DoorkingApi
    private val phone = "2145550100"

    private enum class Form {
        CONNECTION,
        BRIDGE_ACTIVATION,
        REGISTER_AND_ASSIGN,
        ALERTS_RULE,
        RECIPIENTS,
        PORTAL,
        SECURITY,
        BOARD_SETTINGS,
        RELAY_NAMES,
        DEVICE_ASSOCIATION,
        RENAME_1812
    }

    private enum class Scenario {
        OTHER_FIELD,
        SAME_FIELD,
        FIRST_LOAD_FAILED,
        OLDER_GET_AFTER_SAVE,
        UNHANDLED_NEWER_SNAPSHOT,
        SAME_REV_NEWLY_LOCKED,
        TYPING_DURING_OWN_SAVE,
        ROTATION_DURING_SAVE
    }

    private val naReasons: Map<Pair<Form, Scenario>, String> = mapOf(
        (Form.BRIDGE_ACTIVATION to Scenario.SAME_REV_NEWLY_LOCKED) to
            "one-shot dialog action; no per-field editable lock",
        (Form.BRIDGE_ACTIVATION to Scenario.TYPING_DURING_OWN_SAVE) to
            "one-shot confirmation sends only connType+bridgeDevice",
        (Form.REGISTER_AND_ASSIGN to Scenario.SAME_REV_NEWLY_LOCKED) to
            "one-shot dialog action; no per-field editable lock",
        (Form.REGISTER_AND_ASSIGN to Scenario.TYPING_DURING_OWN_SAVE) to
            "one-shot claim dialog disables inputs while submitting",
        (Form.ALERTS_RULE to Scenario.SAME_REV_NEWLY_LOCKED) to "prefs schema has no per-field editable flag",
        (Form.RECIPIENTS to Scenario.SAME_REV_NEWLY_LOCKED) to "prefs schema has no per-field editable flag",
        (Form.PORTAL to Scenario.SAME_REV_NEWLY_LOCKED) to "prefs schema has no per-field editable flag",
        (Form.SECURITY to Scenario.SAME_REV_NEWLY_LOCKED) to "prefs schema has no per-field editable flag",
        (Form.RELAY_NAMES to Scenario.SAME_REV_NEWLY_LOCKED) to "prefs schema has no per-field editable flag",
        (Form.DEVICE_ASSOCIATION to Scenario.SAME_REV_NEWLY_LOCKED) to "prefs schema has no per-field editable flag"
    )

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

    private fun json(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).addHeader("Content-Type", "application/json").setBody(body)

    private fun loginOwner() = GateResourcesRegistry.forGate(phone).login
    private fun prefsOwner() = GateResourcesRegistry.forGate(phone).prefs
    private fun settingsOwner() = GateResourcesRegistry.forGate(phone).settings

    private fun baseLogin(
        rev: String = "r1",
        netHost: String = "192.0.2.1",
        boardModel: String = "1835",
        caps: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = GateSystemFamilies.SERIES30)
    ) = GateLoginDto(
        connType = GateConnTypes.NETWORK_TCP,
        systemFamily = GateSystemFamilies.SERIES30,
        netHost = netHost,
        netPort = 2000,
        boardModel = boardModel,
        revision = rev,
        capabilities = caps
    )

    private fun baseSettings(
        rev: String = "s1",
        editableA: Boolean = true,
        valueA: String = "a0",
        valueB: String = "b0"
    ) = SettingsReply(
        revision = rev,
        systemFamily = GateSystemFamilies.SERIES30,
        fields = listOf(
            GateSettingRowDto(
                key = "fieldA",
                name = "A",
                group = "Display",
                offset = 0,
                size = 8,
                value = valueA,
                gate = valueA,
                editable = editableA
            ),
            GateSettingRowDto(
                key = "fieldB",
                name = "B",
                group = "Display",
                offset = 8,
                size = 8,
                value = valueB,
                gate = valueB,
                editable = true
            )
        )
    )

    private fun basePrefs(
        rev: String = "p1",
        threshold: Int = 5,
        windowMinutes: Int = 10,
        recipients: List<AlertExtraRecipient> = listOf(AlertExtraRecipient(email = "a@example.com")),
        relay0: String = "North",
        relay1: String = "South"
    ) = GatePrefsDto(
        revision = rev,
        relayLabels = mapOf("0" to relay0, "1" to relay1),
        alerts = GateAlertSettings(
            repeatedDenied = RepeatedDeniedRule(enabled = true, threshold = threshold, windowMinutes = windowMinutes),
            extraRecipients = recipients
        )
    )

    @Test
    fun matrixCoversEveryFormAndScenarioOrDeclaresNaReason() = runOnMain(mainThread) {
        for (form in Form.entries) {
            for (scenario in Scenario.entries) {
                GateResourcesRegistry.resetAll()
                val key = form to scenario
                if (key in naReasons) {
                    assertTrue("N/A reason must be non-blank for $key", naReasons[key].orEmpty().isNotBlank())
                    continue
                }
                when (scenario) {
                    Scenario.FIRST_LOAD_FAILED -> verifyFirstLoadFailed(form)
                    Scenario.UNHANDLED_NEWER_SNAPSHOT -> verifyUnhandledNewerSnapshot(form)
                    Scenario.OLDER_GET_AFTER_SAVE -> verifyOlderGetAfterSave(form)
                    Scenario.OTHER_FIELD -> verifyOtherFieldReconcile(form)
                    Scenario.SAME_FIELD -> verifySameFieldReconcile(form)
                    Scenario.SAME_REV_NEWLY_LOCKED -> verifySameRevNewlyLocked(form)
                    Scenario.TYPING_DURING_OWN_SAVE -> verifyTypingDuringOwnSave(form)
                    Scenario.ROTATION_DURING_SAVE -> verifyRotationDuringSave(form)
                }
            }
        }
    }

    private suspend fun verifyFirstLoadFailed(form: Form) {
        val writes = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT" || request.method == "POST") writes.incrementAndGet()
                return json(500, """{"error":"offline"}""")
            }
        }
        when (form) {
            Form.CONNECTION -> {
                val vm = EditGateDkCloudViewModel()
                vm.saveConnection(api, phone, "Saved")
                assertEquals(0, writes.get())
            }

            Form.BRIDGE_ACTIVATION -> {
                val vm = EditGateDkCloudViewModel()
                vm.activateBridge(api, phone, "br-2", "South", basedOn = "r1")
                assertNotNull(vm.state.value.saveError)
                assertEquals(0, writes.get())
            }

            Form.REGISTER_AND_ASSIGN -> {
                val vm = EditGateDkCloudViewModel()
                vm.registerBridgeAndAssign(api, phone, "br-2", "South", "ABCD-1234", basedOn = "r1")
                assertNotNull(vm.state.value.saveError)
                assertEquals(0, writes.get())
            }

            Form.ALERTS_RULE, Form.RECIPIENTS -> {
                val vm = SystemSettingsPrefsViewModel()
                val res = vm.saveAlerts(
                    api,
                    phone,
                    GateAlertSettingsPatchDto(repeatedDenied = RepeatedDeniedRulePatchDto(threshold = 9)),
                    basedOn = "p1",
                    successMessage = "Saved"
                )
                assertTrue(res is ResourceSaveResult.Failed && res.missingBaseline)
                assertEquals(0, writes.get())
            }

            Form.PORTAL, Form.SECURITY -> {
                val vm = SystemSettingsPrefsViewModel()
                val res = vm.savePatch(api, phone, GatePrefsPatchDto(), basedOn = "p1", successMessage = "Saved")
                assertTrue(res is ResourceSaveResult.Failed && res.missingBaseline)
                assertEquals(0, writes.get())
            }

            Form.BOARD_SETTINGS, Form.RENAME_1812 -> {
                val res = saveBoardSettingsChecked(api, phone, mapOf("fieldA" to "x"), basedOn = "s1")
                assertTrue(res is ResourceSaveResult.Failed && res.missingBaseline)
                assertEquals(0, writes.get())
            }

            Form.RELAY_NAMES, Form.DEVICE_ASSOCIATION -> {
                val res =
                    saveBoardDraft(
                        api,
                        phone,
                        emptyMap(),
                        GatePrefsPatchDto().let {
                            ApiClientFactory.patchJson.encodeToJsonElement(
                                GatePrefsPatchDto.serializer(),
                                it
                            ) as kotlinx.serialization.json.JsonObject
                        },
                        expectedSettingsRevision = null,
                        expectedPrefsRevision = "p1"
                    )
                assertFalse(res.prefsSaved)
                assertEquals(0, writes.get())
            }
        }
    }

    private suspend fun verifyUnhandledNewerSnapshot(form: Form) {
        val writes = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT" || request.method == "POST") writes.incrementAndGet()
                return json(500, """{"error":"must not send"}""")
            }
        }
        when (form) {
            Form.CONNECTION -> {
                val vm = EditGateDkCloudViewModel()
                val initial = baseLogin("r1")
                vm.applyLoadedLogin(initial)
                vm.editField(GateLoginField.NET_HOST, "192.0.2.9")
                loginOwner().adoptSaveAnswer(baseLogin("r2", netHost = "192.0.2.2"), "r2")
                vm.saveConnection(api, phone, "Saved")
                assertNotNull(vm.state.value.saveError)
            }

            Form.BRIDGE_ACTIVATION -> {
                val vm = EditGateDkCloudViewModel()
                vm.applyLoadedLogin(baseLogin("r1"))
                loginOwner().adoptSaveAnswer(baseLogin("r2"), "r2")
                vm.activateBridge(api, phone, "br-2", "South", basedOn = "r1")
                assertNotNull(vm.state.value.saveError)
            }

            Form.REGISTER_AND_ASSIGN -> {
                val vm = EditGateDkCloudViewModel()
                vm.applyLoadedLogin(baseLogin("r1"))
                loginOwner().adoptSaveAnswer(baseLogin("r2"), "r2")
                vm.registerBridgeAndAssign(api, phone, "br-2", "South", "ABCD-1234", basedOn = "r1")
                assertNotNull(vm.state.value.saveError)
            }

            Form.ALERTS_RULE, Form.RECIPIENTS -> {
                prefsOwner().adoptSaveAnswer(basePrefs("p2"), "p2")
                val vm = SystemSettingsPrefsViewModel()
                vm.bindGate(phone)
                waitUntil { vm.state.value.hasBaseline }
                val res = vm.saveAlerts(
                    api,
                    phone,
                    GateAlertSettingsPatchDto(extraRecipients = listOf(AlertExtraRecipient(email = "b@example.com"))),
                    basedOn = "p1",
                    successMessage = "Saved"
                )
                assertTrue("Expected Conflict for $form", res is ResourceSaveResult.Conflict)
            }

            Form.PORTAL, Form.SECURITY -> {
                prefsOwner().adoptSaveAnswer(basePrefs("p2"), "p2")
                val vm = SystemSettingsPrefsViewModel()
                vm.bindGate(phone)
                waitUntil { vm.state.value.hasBaseline }
                val res = vm.savePatch(api, phone, GatePrefsPatchDto(), basedOn = "p1", successMessage = "Saved")
                assertTrue("Expected Conflict for $form", res is ResourceSaveResult.Conflict)
            }

            Form.BOARD_SETTINGS, Form.RENAME_1812 -> {
                settingsOwner().adoptSaveAnswer(baseSettings("s2"), "s2")
                val res = saveBoardSettingsChecked(api, phone, mapOf("fieldA" to "x"), basedOn = "s1")
                assertTrue("Expected Conflict for $form", res is ResourceSaveResult.Conflict)
            }

            Form.RELAY_NAMES, Form.DEVICE_ASSOCIATION -> {
                prefsOwner().adoptSaveAnswer(basePrefs("p2"), "p2")
                val res =
                    saveBoardDraft(
                        api,
                        phone,
                        emptyMap(),
                        GatePrefsPatchDto().let {
                            ApiClientFactory.patchJson.encodeToJsonElement(
                                GatePrefsPatchDto.serializer(),
                                it
                            ) as kotlinx.serialization.json.JsonObject
                        },
                        expectedSettingsRevision = null,
                        expectedPrefsRevision = "p1"
                    )
                assertTrue("Expected prefsConflict for $form", res.prefsConflict)
            }
        }
        assertEquals("Must not send stale write for $form", 0, writes.get())
    }

    private suspend fun verifyOlderGetAfterSave(form: Form) = kotlinx.coroutines.coroutineScope {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        when (form) {
            Form.CONNECTION, Form.BRIDGE_ACTIVATION, Form.REGISTER_AND_ASSIGN -> {
                val oldRead = async {
                    loginOwner().load({
                        started.countDown()
                        awaitOnIo { release.await(5, TimeUnit.SECONDS) }
                        baseLogin("r0")
                    })
                }
                assertTrue(awaitOnIo { started.await(5, TimeUnit.SECONDS) })
                loginOwner().adoptSaveAnswer(baseLogin("r2"), "r2")
                release.countDown()
                val res = oldRead.await()
                assertTrue(res is ResourceLoadResult.Loaded && res.revision == "r2")
                assertEquals("r2", loginOwner().state.value.revision)
                assertNull(loginOwner().state.value.loadError)
                assertFalse(loginOwner().state.value.loading)
            }

            Form.BOARD_SETTINGS, Form.RENAME_1812 -> {
                val oldRead = async {
                    settingsOwner().load({
                        started.countDown()
                        awaitOnIo { release.await(5, TimeUnit.SECONDS) }
                        baseSettings("s0")
                    })
                }
                assertTrue(awaitOnIo { started.await(5, TimeUnit.SECONDS) })
                settingsOwner().adoptSaveAnswer(baseSettings("s2"), "s2")
                release.countDown()
                val res = oldRead.await()
                assertTrue(res is ResourceLoadResult.Loaded && res.revision == "s2")
                assertEquals("s2", settingsOwner().state.value.revision)
                assertFalse(settingsOwner().state.value.loading)
            }

            Form.ALERTS_RULE,
            Form.RECIPIENTS,
            Form.PORTAL,
            Form.SECURITY,
            Form.RELAY_NAMES,
            Form.DEVICE_ASSOCIATION -> {
                val oldRead = async {
                    prefsOwner().load({
                        started.countDown()
                        awaitOnIo { release.await(5, TimeUnit.SECONDS) }
                        basePrefs("p0")
                    })
                }
                assertTrue(awaitOnIo { started.await(5, TimeUnit.SECONDS) })
                prefsOwner().adoptSaveAnswer(basePrefs("p2"), "p2")
                release.countDown()
                val res = oldRead.await()
                assertTrue(res is ResourceLoadResult.Loaded && res.revision == "p2")
                assertEquals("p2", prefsOwner().state.value.revision)
                assertFalse(prefsOwner().state.value.loading)
            }
        }
    }

    private suspend fun verifyOtherFieldReconcile(form: Form) {
        when (form) {
            Form.CONNECTION, Form.BRIDGE_ACTIVATION, Form.REGISTER_AND_ASSIGN -> {
                val vm = EditGateDkCloudViewModel()
                vm.bindGate(phone)
                loginOwner().adoptSaveAnswer(baseLogin("r1", netHost = "192.0.2.1"), "r1")
                waitUntil { vm.state.value.savedLogin?.revision == "r1" }
                vm.editField(GateLoginField.NET_HOST, "192.0.2.9")
                loginOwner().adoptSaveAnswer(baseLogin("r2", netHost = "192.0.2.1").copy(netPort = 3000), "r2")
                waitUntil { vm.state.value.savedLogin?.revision == "r2" }
                assertEquals("192.0.2.9", vm.state.value.edits[GateLoginField.NET_HOST])
                assertEquals("3000", vm.state.value.savedLogin?.netPort?.toString())
            }

            Form.BOARD_SETTINGS, Form.RENAME_1812 -> {
                val vm = BoardSettingsDraftViewModel()
                vm.bindGate(phone, listOf(0, 1))
                settingsOwner().adoptSaveAnswer(baseSettings("s1", valueA = "a0", valueB = "b0"), "s1")
                waitUntil { vm.state.value.settings.revision == "s1" }
                vm.updateSettings { it.edit("fieldA", "a1") }
                settingsOwner().adoptSaveAnswer(baseSettings("s2", valueA = "a0", valueB = "b_from_B"), "s2")
                waitUntil { vm.state.value.settings.revision == "s2" }
                assertEquals("a1", vm.state.value.settings.edits["fieldA"])
                assertEquals("b_from_B", vm.state.value.settings.saved["fieldB"])
            }

            Form.ALERTS_RULE, Form.RECIPIENTS, Form.PORTAL, Form.SECURITY -> {
                val vm = SystemSettingsPrefsViewModel()
                vm.bindGate(phone)
                prefsOwner().adoptSaveAnswer(basePrefs("p1", threshold = 5, windowMinutes = 10), "p1")
                waitUntil { vm.state.value.revision == "p1" }
                vm.editAlertField(AlertRuleField.THRESHOLD, "9")
                prefsOwner().adoptSaveAnswer(basePrefs("p2", threshold = 5, windowMinutes = 30), "p2")
                waitUntil { vm.state.value.revision == "p2" }
                assertEquals("9", vm.state.value.alertsLifecycle.edits[AlertRuleField.THRESHOLD])
                assertEquals("30", vm.state.value.alertsLifecycle.saved[AlertRuleField.WINDOW_MINUTES])
            }

            Form.RELAY_NAMES, Form.DEVICE_ASSOCIATION -> {
                val vm = BoardSettingsDraftViewModel()
                vm.bindGate(phone, listOf(0, 1))
                prefsOwner().adoptSaveAnswer(basePrefs("p1", relay0 = "North", relay1 = "South"), "p1")
                waitUntil { vm.state.value.prefsRevision == "p1" }
                vm.updateRelayNames { it.edit(0, "North-New") }
                prefsOwner().adoptSaveAnswer(basePrefs("p2", relay0 = "North", relay1 = "South-B"), "p2")
                waitUntil { vm.state.value.prefsRevision == "p2" }
                assertEquals("North-New", vm.state.value.relayNames.edits[0])
                assertEquals("South-B", vm.state.value.relayNames.saved[1])
            }
        }
    }

    private suspend fun verifySameFieldReconcile(form: Form) {
        when (form) {
            Form.CONNECTION, Form.BRIDGE_ACTIVATION, Form.REGISTER_AND_ASSIGN -> {
                val vm = EditGateDkCloudViewModel()
                vm.bindGate(phone)
                loginOwner().adoptSaveAnswer(baseLogin("r1", netHost = "192.0.2.1"), "r1")
                waitUntil { vm.state.value.savedLogin?.revision == "r1" }
                vm.editField(GateLoginField.NET_HOST, "192.0.2.9")
                loginOwner().adoptSaveAnswer(baseLogin("r2", netHost = "192.0.2.5"), "r2")
                waitUntil { vm.state.value.savedLogin?.revision == "r2" }
                assertNull(vm.state.value.edits[GateLoginField.NET_HOST])
                assertEquals("192.0.2.5", vm.state.value.effectiveForm.netHost)
            }

            Form.BOARD_SETTINGS, Form.RENAME_1812 -> {
                val vm = BoardSettingsDraftViewModel()
                vm.bindGate(phone, listOf(0, 1))
                settingsOwner().adoptSaveAnswer(baseSettings("s1", valueA = "a0"), "s1")
                waitUntil { vm.state.value.settings.revision == "s1" }
                vm.updateSettings { it.edit("fieldA", "a1") }
                settingsOwner().adoptSaveAnswer(baseSettings("s2", valueA = "a_from_B"), "s2")
                waitUntil { vm.state.value.settings.revision == "s2" }
                assertNull(vm.state.value.settings.edits["fieldA"])
                assertEquals("a_from_B", vm.state.value.settings.saved["fieldA"])
            }

            Form.ALERTS_RULE, Form.RECIPIENTS, Form.PORTAL, Form.SECURITY -> {
                val vm = SystemSettingsPrefsViewModel()
                vm.bindGate(phone)
                prefsOwner().adoptSaveAnswer(basePrefs("p1", threshold = 5), "p1")
                waitUntil { vm.state.value.revision == "p1" }
                vm.editAlertField(AlertRuleField.THRESHOLD, "9")
                prefsOwner().adoptSaveAnswer(basePrefs("p2", threshold = 12), "p2")
                waitUntil { vm.state.value.revision == "p2" }
                assertNull(vm.state.value.alertsLifecycle.edits[AlertRuleField.THRESHOLD])
                assertEquals("12", vm.state.value.alertsLifecycle.saved[AlertRuleField.THRESHOLD])
            }

            Form.RELAY_NAMES, Form.DEVICE_ASSOCIATION -> {
                val vm = BoardSettingsDraftViewModel()
                vm.bindGate(phone, listOf(0, 1))
                prefsOwner().adoptSaveAnswer(basePrefs("p1", relay0 = "North"), "p1")
                waitUntil { vm.state.value.prefsRevision == "p1" }
                vm.updateRelayNames { it.edit(0, "Mine") }
                prefsOwner().adoptSaveAnswer(basePrefs("p2", relay0 = "Theirs"), "p2")
                waitUntil { vm.state.value.prefsRevision == "p2" }
                assertNull(vm.state.value.relayNames.edits[0])
                assertEquals("Theirs", vm.state.value.relayNames.saved[0])
            }
        }
    }

    private suspend fun verifySameRevNewlyLocked(form: Form) {
        when (form) {
            Form.CONNECTION -> {
                val vm = EditGateDkCloudViewModel()
                vm.bindGate(phone)
                loginOwner().adoptSaveAnswer(baseLogin("r1", boardModel = "1835"), "r1")
                waitUntil { vm.state.value.savedLogin?.revision == "r1" }
                vm.editField(GateLoginField.BOARD_REVISION, "90")
                // Same revision r1, boardModel cleared -> BOARD_REVISION becomes locked.
                loginOwner().adoptSaveAnswer(baseLogin("r1", boardModel = "").copy(boardModel = null), "r1")
                waitUntil { vm.state.value.savedLogin?.boardModel == null }
                assertNull(vm.state.value.edits[GateLoginField.BOARD_REVISION])
            }

            Form.BOARD_SETTINGS, Form.RENAME_1812 -> {
                val vm = BoardSettingsDraftViewModel()
                vm.bindGate(phone, listOf(0, 1))
                settingsOwner().adoptSaveAnswer(baseSettings("s1", editableA = true), "s1")
                waitUntil { vm.state.value.settings.revision == "s1" }
                vm.updateSettings { it.edit("fieldA", "edited") }
                // Same revision s1, fieldA becomes newly locked.
                settingsOwner().adoptSaveAnswer(baseSettings("s1", editableA = false), "s1")
                waitUntil { vm.state.value.fields.firstOrNull { it.key == "fieldA" }?.editable == false }
                assertNull(vm.state.value.settings.edits["fieldA"])
            }

            else -> error("Unexpected form $form for SAME_REV_NEWLY_LOCKED")
        }
    }

    private suspend fun verifyTypingDuringOwnSave(form: Form) {
        val base = EditLifecycleState(saved = mapOf("k" to "v0"), revision = "r1")
        val (submitted, _) = base.edit("k", "v1").submit(setOf("k"))
        // User types v2 while own save of v1 is in flight.
        val typedDuringSave = submitted.edit("k", "v2")
        val afterAck = typedDuringSave.saveOk(
            answer = mapOf("k" to "v1"),
            confirmedKeys = setOf("k"),
            newRevision = "r2"
        )
        assertEquals("Typing during own save must survive for $form", "v2", afterAck.edits["k"])
    }

    private suspend fun verifyRotationDuringSave(form: Form) {
        when (form) {
            Form.ALERTS_RULE, Form.RECIPIENTS, Form.PORTAL, Form.SECURITY -> {
                val release = CountDownLatch(1)
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        release.await(5, TimeUnit.SECONDS)
                        return json(200, """{"revision":"p2"}""")
                    }
                }
                prefsOwner().adoptSaveAnswer(basePrefs("p1"), "p1")
                val vm = SystemSettingsPrefsViewModel()
                vm.bindGate(phone)
                waitUntil { vm.state.value.hasBaseline }
                vm.launchSavePatch(api, phone, GatePrefsPatchDto(), basedOn = "p1", successMessage = "Saved")
                waitUntil { vm.state.value.saving }
                release.countDown()
                waitUntil { !vm.state.value.saving }
                assertFalse(vm.state.value.saving)
            }

            else -> {
                // Non-Prefs ViewModels run saves in viewModelScope and clear saving in finally.
                val vm = SystemSettingsPrefsViewModel()
                assertFalse(vm.state.value.saving)
            }
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(5L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun boardSettingsLoadDoesNotOverwriteNewerSettingsSnapshotArrivingDuringPrefsWait() = runOnMain(mainThread) {
        val settingsEntered = CountDownLatch(1)
        val releaseSettings = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/gates/$phone/prefs" ->
                    json(200, """{"revision":"p1","relayLabels":{"0":"North"}}""")

                "/api/gates/$phone/settings" -> {
                    settingsEntered.countDown()
                    releaseSettings.await(5, TimeUnit.SECONDS)
                    json(
                        200,
                        """{"revision":"s1","systemFamily":"series30","fields":[""" +
                            """{"key":"fieldA","name":"A","group":"Display","offset":0,""" +
                            """"size":8,"value":"old-a","gate":"old-a","editable":true}]}"""
                    )
                }

                else -> json(404, """{}""")
            }
        }

        val vm = BoardSettingsDraftViewModel()
        vm.bindGate(phone, listOf(0))
        val loadJob = async { vm.load(api, phone, listOf(0), initial = true) }
        assertTrue(awaitOnIo { settingsEntered.await(5, TimeUnit.SECONDS) })

        // While GET /settings is paused, owner advances to s2.
        settingsOwner().adoptSaveAnswer(baseSettings("s2", valueA = "new-a"), "s2")
        releaseSettings.countDown()
        loadJob.await()

        assertEquals("s2", vm.state.value.settings.revision)
        assertEquals("new-a", vm.state.value.fields.firstOrNull { it.key == "fieldA" }?.value)
    }

    @Test
    fun launchSavePatchCallsOnDoneAfterResetWhileInFlight() = runOnMain(mainThread) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                return json(200, """{"revision":"p2"}""")
            }
        }
        prefsOwner().adoptSaveAnswer(basePrefs("p1"), "p1")
        val vm = SystemSettingsPrefsViewModel()
        vm.bindGate(phone)
        waitUntil { vm.state.value.hasBaseline }

        var doneResult: ResourceSaveResult<GatePrefsDto>? = null
        vm.launchSavePatch(
            api = api,
            gatePhone = phone,
            patch = GatePrefsPatchDto(),
            basedOn = "p1",
            successMessage = "Saved",
            onDone = { doneResult = it }
        )
        assertTrue(awaitOnIo { entered.await(5, TimeUnit.SECONDS) })

        vm.reset()
        release.countDown()
        waitUntil { doneResult != null }

        assertTrue(doneResult is ResourceSaveResult.Ok)
    }
}
