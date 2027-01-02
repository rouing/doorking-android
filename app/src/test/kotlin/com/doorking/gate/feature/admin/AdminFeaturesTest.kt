package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.CameraChannelDto
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.ConflictDecisionRequest
import com.doorking.gate.core.network.DeviceRangeDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.ForcePasswordResetRequest
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateDomainExpectedDto
import com.doorking.gate.core.network.GateDomainRecordDto
import com.doorking.gate.core.network.GateDomainReply
import com.doorking.gate.core.network.GateDomainVerifyReply
import com.doorking.gate.core.network.GateDomainWriteRequest
import com.doorking.gate.core.network.GateEmailSettingsReply
import com.doorking.gate.core.network.GateEmailTestReply
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSmtpPublicInfo
import com.doorking.gate.core.network.GateSsoApplyAllRequest
import com.doorking.gate.core.network.GateSsoProviderDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.GateTrackerDto
import com.doorking.gate.core.network.LogoUploadRequest
import com.doorking.gate.core.network.SettingDormancyContext
import com.doorking.gate.core.network.SettingDormancyDto
import com.doorking.gate.core.network.StartSendRequest
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.network.UpdateGateUserReply
import com.doorking.gate.core.network.UpdateGateUserRequest
import com.doorking.gate.core.network.collectSettingDormancyNotes
import com.doorking.gate.core.network.settingDormancy
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.formatTime12Hour
import com.doorking.gate.fakes.FakeSessionStorage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AdminFeaturesTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        GateResourcesRegistry.resetAll()
        server.shutdown()
    }

    @Test
    fun togglesBitStringsAccurately() {
        assertEquals("1000000", toggleBitString("0000000", 0, 7))
        assertEquals("0000000", toggleBitString("1000000", 0, 7))
        assertEquals("0010000", toggleBitString("", 2, 7))
    }

    @Test
    fun computesFloatingUsHolidaysFor2026() {
        val holidays = usHolidaysForYear(2026).toMap()
        assertEquals("1/1", holidays["New Year's Day"])
        assertEquals("1/19", holidays["MLK Jr. Day"])
        assertEquals("5/25", holidays["Memorial Day"])
        assertEquals("11/26", holidays["Thanksgiving"])
        assertEquals("12/25", holidays["Christmas Day"])
    }

    @Test
    fun sendAndConflictEndpointsSendExactServerBodies() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        server.enqueue(
            MockResponse().setResponseCode(202).addHeader("Content-Type", "application/json").setBody("""{"ok":true}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody("""{"ok":true}""")
        )

        api.startSend("2145550100", StartSendRequest(confirm = true))
        val sendReq = server.takeRequest()
        assertTrue(sendReq.body.readUtf8().contains(""""confirm":true"""))

        api.decideConflict("2145550100", ConflictDecisionRequest(kind = "resident", key = "101", choice = "mine"))
        val conflictReq = server.takeRequest()
        assertTrue(conflictReq.body.readUtf8().contains(""""choice":"mine""""))
    }

    @Test
    fun formats24HourTimesTo12HourDisplay() {
        assertEquals("", formatTime12Hour(""))
        assertEquals("12:00 AM", formatTime12Hour("00:00"))
        assertEquals("7:05 AM", formatTime12Hour("07:05"))
        assertEquals("12:30 PM", formatTime12Hour("12:30"))
        assertEquals("7:00 PM", formatTime12Hour("19:00"))
        assertEquals("11:59 PM", formatTime12Hour("23:59"))
    }

    @Test
    fun detectsInitialDisplayLayoutFromGateValues() {
        val twoLineOnly = listOf(
            GateSettingRowDto(
                "systemMessage",
                "Display (single line)",
                "System message",
                0,
                27,
                "WELCOME",
                "WELCOME",
                true
            ),
            GateSettingRowDto("displayLine1", "Display (8 line)", "Line 1", 0, 20, "", "", true)
        )
        assertEquals(DisplayLayoutMode.TWO_LINE, detectInitialDisplayLayout(twoLineOnly))

        val eightLineOnly = listOf(
            GateSettingRowDto("systemMessage", "Display (single line)", "System message", 0, 27, "", "", true),
            GateSettingRowDto(
                "displayLine1",
                "Display (8 line)",
                "Line 1",
                0,
                20,
                "OAKRIDGE CONDOS",
                "OAKRIDGE CONDOS",
                true
            )
        )
        assertEquals(DisplayLayoutMode.EIGHT_LINE, detectInitialDisplayLayout(eightLineOnly))

        // Real-world 2-line gate where DoorKing pre-filled all 8-line slots with factory defaults
        val twoLineWithFactoryEightLineDefaults = listOf(
            GateSettingRowDto(
                "systemMessage",
                "Display (single line)",
                "System message",
                0,
                27,
                "Welcome to Oakridge",
                "Welcome to Oakridge",
                true
            ),
            GateSettingRowDto(
                "systemInstruction",
                "Display (single line)",
                "System instruction",
                0,
                52,
                "Push A-Z To Find Name Or No. Enter Code Or Push Call",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine1",
                "Display (8 line)",
                "User message line 1",
                0,
                20,
                "   This Space is",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine2",
                "Display (8 line)",
                "User message line 2",
                0,
                20,
                "   For Your User",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine3",
                "Display (8 line)",
                "User message line 3",
                0,
                20,
                "    Programmable",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine4",
                "Display (8 line)",
                "User message line 4",
                0,
                20,
                "      Message",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine5",
                "Display (8 line)",
                "Instructions line 1",
                0,
                20,
                "Use A-Z to Find Name",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine6",
                "Display (8 line)",
                "Instructions line 2",
                0,
                20,
                "Or Number-Enter Code",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine7",
                "Display (8 line)",
                "Instructions line 3",
                0,
                20,
                "Or Push Call-If Busy",
                "",
                true
            ),
            GateSettingRowDto(
                "displayLine8",
                "Display (8 line)",
                "Instructions line 4",
                0,
                20,
                "Press # - Try Again.",
                "",
                true
            )
        )
        assertEquals(DisplayLayoutMode.TWO_LINE, detectInitialDisplayLayout(twoLineWithFactoryEightLineDefaults))
    }

    @Test
    fun buildsCameraSettingsPayloadWithNormalizedFieldsAndOptionalPassword() {
        val formWithoutPassword = CameraFormState(
            enabled = true,
            serial = "  ABC123456  ",
            username = " admin ",
            password = "",
            clockOffset = "-120",
            mode = "video",
            frames = 4,
            framesAfter = 2,
            clipTries = 3,
            events = "all",
            keepDays = 30,
            backfillHours = "48",
            channels = listOf(
                CameraChannelFormRow(channel = "1", name = " Main Entry ", relays = listOf(2, 0, 2)),
                CameraChannelFormRow(channel = "", name = "Unused", relays = listOf(1)),
                CameraChannelFormRow(channel = "4", name = "Exit", relays = emptyList())
            )
        )
        val payload = buildCameraSettingsPayload(formWithoutPassword)
        assertTrue(payload.getValue("enabled").jsonPrimitive.boolean)
        assertEquals("ABC123456", payload.getValue("serial").jsonPrimitive.content)
        assertEquals("admin", payload.getValue("username").jsonPrimitive.content)
        assertFalse(payload.containsKey("password"))
        assertEquals(-120, payload.getValue("clockOffset").jsonPrimitive.int)
        assertEquals("video", payload.getValue("mode").jsonPrimitive.content)
        assertEquals(4, payload.getValue("frames").jsonPrimitive.int)
        assertEquals(2, payload.getValue("framesAfter").jsonPrimitive.int)
        assertEquals(3, payload.getValue("clipTries").jsonPrimitive.int)
        assertEquals("all", payload.getValue("events").jsonPrimitive.content)
        assertEquals(30, payload.getValue("keepDays").jsonPrimitive.int)
        assertEquals(48, payload.getValue("backfillHours").jsonPrimitive.int)

        val channels = payload.getValue("channels").jsonArray
        assertEquals(2, channels.size)
        val ch0 = channels[0].jsonObject
        assertEquals(1, ch0.getValue("channel").jsonPrimitive.int)
        assertEquals("Main Entry", ch0.getValue("name").jsonPrimitive.content)
        assertEquals(listOf(0, 2), ch0.getValue("relays").jsonArray.map { it.jsonPrimitive.int })

        val ch1 = channels[1].jsonObject
        assertEquals(4, ch1.getValue("channel").jsonPrimitive.int)
        assertEquals("Exit", ch1.getValue("name").jsonPrimitive.content)
        assertTrue(ch1.getValue("relays").jsonArray.isEmpty())

        val withPassword = buildCameraSettingsPayload(formWithoutPassword.copy(password = "s3cret"))
        assertEquals("s3cret", withPassword.getValue("password").jsonPrimitive.content)
    }

    @Test
    fun confirmsCameraRetentionOnlyWhenShorteningToNonZero() {
        assertTrue(shouldConfirmCameraRetention(previousKeepDays = 0, nextKeepDays = 30))
        assertTrue(shouldConfirmCameraRetention(previousKeepDays = 90, nextKeepDays = 15))
        assertFalse(shouldConfirmCameraRetention(previousKeepDays = 30, nextKeepDays = 30))
        assertFalse(shouldConfirmCameraRetention(previousKeepDays = 30, nextKeepDays = 60))
        assertFalse(shouldConfirmCameraRetention(previousKeepDays = 30, nextKeepDays = 0))
        assertFalse(shouldConfirmCameraRetention(previousKeepDays = 0, nextKeepDays = 0))
    }

    @Test
    fun scheduleActionsAndRowPillsPreserveExistingAndPartialRows() {
        val existing = com.doorking.gate.core.network.ScheduleDto(
            id = "s1",
            days = listOf(1, 2),
            time = "02:00",
            actions = listOf("send", "transactions"),
            enabled = true
        )
        assertEquals(setOf("send", "transactions"), initialScheduleActions(existing, supportsServerInitiated = false))
        assertEquals(setOf("snapshots"), initialScheduleActions(null, supportsServerInitiated = false))
        assertEquals(setOf("transactions"), initialScheduleActions(null, supportsServerInitiated = true))
        assertFalse(isScheduleActionSupported("send", supportsServerInitiated = true, writesEnabled = false))
        assertFalse(isScheduleActionSupported("transactions", supportsServerInitiated = false, writesEnabled = true))
        assertTrue(isScheduleActionSupported("snapshots", supportsServerInitiated = false, writesEnabled = false))

        assertEquals(
            "Stored, not in use" to com.doorking.gate.core.ui.components.PillTone.NEUTRAL,
            scheduleRowStatusPill(dirty = false, pending = false, active = false, hasAnyData = true)
        )
        assertEquals(
            "Active" to com.doorking.gate.core.ui.components.PillTone.SUCCESS,
            scheduleRowStatusPill(dirty = false, pending = false, active = true, hasAnyData = true)
        )
        assertEquals(
            "Unsaved" to com.doorking.gate.core.ui.components.PillTone.PRIMARY,
            scheduleRowStatusPill(dirty = true, pending = true, active = true, hasAnyData = true)
        )
        assertEquals(
            "Not sent" to com.doorking.gate.core.ui.components.PillTone.SUCCESS,
            scheduleRowStatusPill(dirty = false, pending = true, active = false, hasAnyData = true)
        )
    }

    @Test
    fun addGateFormProjectsApbAndMemPlusByCapabilities() {
        val form = com.doorking.gate.feature.gates.AddGateForm(
            systemFamily = GateSystemFamilies.SERIES30,
            connType = GateConnTypes.NETWORK_TCP,
            netHost = "192.0.2.1",
            memPlus = "Y",
            gateConfig = com.doorking.gate.core.network.GateConfigDto(antiPassBack = "Y")
        )
        val restricted = GateCapabilities.EMPTY_RESTRICTED.copy(supportsApb = false, supportsMemPlus = false)
        val restrictedReq = form.toRequest(restricted)
        assertEquals("N", restrictedReq.gateConfig.antiPassBack)
        assertNull(restrictedReq.memPlus)

        val full = GateCapabilities.EMPTY_RESTRICTED.copy(supportsApb = true, supportsMemPlus = true)
        val fullReq = form.toRequest(full)
        assertEquals("Y", fullReq.gateConfig.antiPassBack)
        assertEquals("Y", fullReq.memPlus)
    }

    @Test
    fun cameraFormStateDefaultsAndRestoresSavedChannels() {
        val emptyState = cameraFormStateFrom(null)
        assertEquals(4, emptyState.channels.size)
        assertTrue(emptyState.channels.all { it.channel.isEmpty() && it.name.isEmpty() })

        val saved = CameraSettingsDto(
            enabled = false,
            serial = "SN987654",
            username = "camadmin",
            mode = "video",
            clockOffset = 15,
            frames = 2,
            framesAfter = 1,
            clipTries = 4,
            events = "all",
            backfillHours = 72,
            keepDays = 60,
            channels = listOf(CameraChannelDto(channel = 2, name = "Rear", relays = listOf(1, 0, 1)))
        )
        val restored = cameraFormStateFrom(saved)
        assertFalse(restored.enabled)
        assertEquals("SN987654", restored.serial)
        assertEquals("", restored.password)
        assertEquals("15", restored.clockOffset)
        assertEquals("72", restored.backfillHours)
        assertEquals(1, restored.channels.size)
        assertEquals("2", restored.channels[0].channel)
        assertEquals(listOf(0, 1), restored.channels[0].relays)

        val unknownModeEvents = cameraFormStateFrom(saved.copy(mode = "timelapse", events = "motion"))
        assertEquals("timelapse", unknownModeEvents.mode)
        assertEquals("motion", unknownModeEvents.events)
        val blankModeEvents = cameraFormStateFrom(saved.copy(mode = "", events = " "))
        assertEquals("snapshots", blankModeEvents.mode)
        assertEquals("access", blankModeEvents.events)
    }

    @Test
    fun cameraTestAndDeleteSnapshotsEndpointsHitExactPaths() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(
                    """{"channels":[{"channel":1,"name":"Gate","file":"ch1.jpg"},{"channel":2,"name":"Side","error":"Offline"}]}"""
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"files":18,"minutes":6}""")
        )

        val testRes = api.testCameras("2145550100")
        assertEquals(2, testRes.channels.size)
        assertEquals("ch1.jpg", testRes.channels[0].file)
        assertEquals("Offline", testRes.channels[1].error)
        val testReq = server.takeRequest()
        assertEquals("POST", testReq.method)
        assertEquals("/api/gates/2145550100/cameras/test", testReq.path)

        val delRes = api.deleteAllSnapshots("2145550100")
        assertEquals(18, delRes.files)
        assertEquals(6, delRes.minutes)
        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/gates/2145550100/snapshots", delReq.path)
    }

    @Test
    fun filtersNonEmptyDeviceRangesAndCapsAtTen() {
        val raw = (1..12).map { i -> DeviceRangeDto(name = "Dev$i", from = "${i * 100}", to = "${i * 100 + 99}") } +
            listOf(DeviceRangeDto("", "", ""), DeviceRangeDto("   ", " ", ""))
        val result = nonEmptyDeviceRanges(raw)
        assertEquals(10, result.size)
        assertEquals("Dev1", result.first().name)
        assertEquals("Dev10", result.last().name)

        val sparse = listOf(
            DeviceRangeDto("", "", ""),
            DeviceRangeDto("Clickers", "00001", "00500"),
            DeviceRangeDto(" ", "", "")
        )
        val filtered = nonEmptyDeviceRanges(sparse)
        assertEquals(1, filtered.size)
        assertEquals("Clickers", filtered[0].name)
        assertEquals("00001", filtered[0].from)
        assertEquals("00500", filtered[0].to)
    }

    @Test
    fun gateUserAdminEndpointsHitExactPathsAndBodies() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"users":[{"username":"alice","role":"editor","email":"a@b.test","phone":"5551234567","passkeyCount":1,"biometricKeyCount":1,"portalUnits":["101"]}],"warning":null}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[],"resetEmailSent":true,"sessionsRevoked":2}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[],"passkeysRemoved":1,"biometricKeysRemoved":1}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[{"username":"alice","invited":true}]}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[],"portalDeactivated":true,"userDeleted":true}""")
        )

        val updated = api.updateGateUser(
            "2145550100",
            "alice",
            UpdateGateUserRequest(role = "editor", email = "a@b.test")
        )
        assertEquals(1, updated.users.size)
        assertEquals(1, updated.users[0].passkeyCount)
        assertEquals(listOf("101"), updated.users[0].portalUnits)
        val updateReq = server.takeRequest()
        assertEquals("PUT", updateReq.method)
        assertEquals("/api/gates/2145550100/users/alice", updateReq.path)
        val updateBody = updateReq.body.readUtf8()
        assertTrue(updateBody.contains(""""role":"editor""""))
        assertTrue(updateBody.contains(""""email":"a@b.test""""))
        assertFalse(updateBody.contains(""""phone""""))

        val reset = api.forceGateUserPasswordReset("2145550100", "alice", ForcePasswordResetRequest())
        assertTrue(reset.resetEmailSent)
        assertEquals(2, reset.sessionsRevoked)
        val resetReq = server.takeRequest()
        assertEquals("POST", resetReq.method)
        assertEquals("/api/gates/2145550100/users/alice/force-password-reset", resetReq.path)

        val mfa = api.clearGateUserMfa("2145550100", "alice")
        assertEquals(1, mfa.passkeysRemoved)
        assertEquals(1, mfa.biometricKeysRemoved)
        val mfaReq = server.takeRequest()
        assertEquals("DELETE", mfaReq.method)
        assertEquals("/api/gates/2145550100/users/alice/mfa", mfaReq.path)

        val resent = api.resendGateUserInvite("2145550100", "alice")
        assertEquals(1, resent.users.size)
        val inviteReq = server.takeRequest()
        assertEquals("POST", inviteReq.method)
        assertEquals("/api/gates/2145550100/users/alice/invite", inviteReq.path)

        val removed = api.removeGateUser("2145550100", "alice")
        assertTrue(removed.portalDeactivated)
        assertTrue(removed.userDeleted)
        val removeReq = server.takeRequest()
        assertEquals("DELETE", removeReq.method)
        assertEquals("/api/gates/2145550100/users/alice", removeReq.path)
    }

    @Test
    fun formatGateUserUpdateMessageHandles200And202InvitedReplies() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[{"username":"alice","role":"editor"}],"invited":false}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(202).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"users":[{"username":"alice","role":"editor"}],"invited":true,"shareInvite":{"id":"inv-1","phone":"2145550100","targetUsername":"alice","role":"admin","invitedBy":"owner","invitedByKind":"user","status":"pending","createdAt":"2026-12-29T00:00:00Z","expiresAt":"2027-01-05T00:00:00Z"}}"""
                )
        )

        val updated200 = api.updateGateUser("2145550100", "alice", UpdateGateUserRequest(role = "editor"))
        assertFalse(updated200.invited)
        assertEquals("Updated alice.", formatGateUserUpdateMessage("alice", updated200))

        val invited202 = api.updateGateUser("2145550100", "alice", UpdateGateUserRequest(role = "admin"))
        assertTrue(invited202.invited)
        assertEquals("inv-1", invited202.shareInvite?.id)
        assertEquals(
            "Invitation sent — waiting for recipient to accept.",
            formatGateUserUpdateMessage("alice", invited202)
        )

        assertEquals(
            "Invitation sent — waiting for recipient to accept. Note",
            formatGateUserUpdateMessage("alice", UpdateGateUserReply(invited = true, warning = "Note"))
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tryLaunchApiKeyCreatePreventsDuplicateInFlightSubmission() = runTest {
        val inFlight = AtomicBoolean(false)
        val calls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val busyHistory = mutableListOf<Boolean>()

        val first = tryLaunchApiKeyCreate(inFlight, this, { busyHistory += it }) {
            calls.incrementAndGet()
            gate.await()
        }
        val second = tryLaunchApiKeyCreate(inFlight, this, { busyHistory += it }) {
            calls.incrementAndGet()
        }
        assertTrue(first)
        assertFalse(second)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, calls.get())
        assertEquals(listOf(true, false), busyHistory)
        assertFalse(inFlight.get())
    }

    @Test
    fun isAllowedSsoIssuerUrlRejectsLocalhostPrefixSpoof() {
        assertFalse(isAllowedSsoIssuerUrl("http://localhost.evil.example"))
        assertFalse(isAllowedSsoIssuerUrl("http://127.0.0.1.evil.example"))
        assertTrue(isAllowedSsoIssuerUrl("http://localhost:8080"))
        assertTrue(isAllowedSsoIssuerUrl("https://issuer.example.com"))
    }

    @Test
    fun perGateSsoAdminEndpointsAndHelpersWorkAsExpected() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        assertEquals("corp.okta.com", extractIssuerHost("https://corp.okta.com/oauth2/default"))
        assertEquals(GateSsoPreset.GOOGLE, inferGateSsoPreset("https://accounts.google.com"))
        assertEquals(GateSsoPreset.ENTRA, inferGateSsoPreset("https://login.microsoftonline.com/1234/v2.0"))
        assertEquals(GateSsoPreset.OKTA, inferGateSsoPreset("https://corp.okta.com/oauth2/default"))
        assertEquals(GateSsoPreset.CUSTOM, inferGateSsoPreset("https://auth.example.com/o/app"))
        assertEquals(
            listOf("corp.example", "sub.example"),
            parseCommaSeparatedList("@Corp.Example, sub.example, corp.example", lowercase = true, stripAt = true)
        )
        assertEquals("off", effectiveUserSsoMode("resident", "required"))
        assertEquals("required", effectiveUserSsoMode("admin", "required"))

        val payload = buildGateSsoWriteRequest(
            name = " Corp Okta ",
            issuer = "https://corp.okta.com/oauth2/default",
            clientId = "0oa123",
            clientSecret = "   ",
            allowedDomainsRaw = "Corp.Example, @ops.example",
            autoCreate = true,
            groupClaim = "groups",
            roleRows = listOf(SsoRoleMapRow("GateAdmins", "admin"), SsoRoleMapRow(" ", "editor")),
            strongAcrsRaw = "urn:okta:loa:2fa:any",
            maxAgeHours = 24,
            passwords = false,
            defaultForNew = true,
            showOnLogin = false,
            nativeGoogle = false,
            enabled = true
        )
        assertEquals("Corp Okta", payload.name)
        assertEquals(null, payload.clientSecret)
        assertEquals(listOf("corp.example", "ops.example"), payload.allowedDomains)
        assertEquals(mapOf("GateAdmins" to "admin"), payload.roleMap?.map)
        assertEquals("groups", payload.roleMap?.claim)

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"providers":[{"id":"p1","name":"Corp Okta","issuer":"https://corp.okta.com/oauth2/default","redirectUri":"https://gate.example.com/api/sso/p1/callback","redirectUris":["https://gate.example.com/api/sso/p1/callback","https://portal.oakridge.example/api/sso/p1/callback"]}],"callbackBaseUrl":"https://gate.example.com"}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(201).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"provider":{"id":"p1","name":"Corp Okta","issuer":"https://corp.okta.com/oauth2/default","clientId":"0oa123"}}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"provider":{"id":"p1","name":"Corp Okta","issuer":"https://corp.okta.com/oauth2/default","clientId":"0oa123"}}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"issuerMatch":true,"issuer":"https://corp.okta.com/oauth2/default","jwksCount":2}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"updatedCount":3,"users":[{"username":"alice","role":"editor","ssoMode":"required","ssoProviderId":"p1"}]}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"ok":true}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"users":[{"username":"alice","role":"editor","ssoMode":"optional","ssoProviderId":"p1"}]}"""
                )
        )

        val list = api.getGateSsoProviders("2145550100")
        assertEquals(1, list.providers.size)
        assertEquals(
            listOf(
                "https://gate.example.com/api/sso/p1/callback",
                "https://portal.oakridge.example/api/sso/p1/callback"
            ),
            list.providers.first().redirectUris
        )
        val listReq = server.takeRequest()
        assertEquals("GET", listReq.method)
        assertEquals("/api/gates/2145550100/sso", listReq.path)

        val created = api.createGateSsoProvider("2145550100", payload)
        assertEquals("p1", created.provider.id)
        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/api/gates/2145550100/sso", createReq.path)

        api.updateGateSsoProvider("2145550100", "p1", payload)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/api/gates/2145550100/sso/p1", putReq.path)

        val tested = api.testGateSsoProvider("2145550100", "p1")
        assertTrue(tested.isSuccessful)
        assertEquals(true, tested.body()?.issuerMatch)
        assertEquals(2, tested.body()?.jwksCount)
        val testReq = server.takeRequest()
        assertEquals("POST", testReq.method)
        assertEquals("/api/gates/2145550100/sso/p1/test", testReq.path)

        val applied = api.applyAllGateSso("2145550100", "p1", GateSsoApplyAllRequest(ssoMode = "required"))
        assertEquals(3, applied.updatedCount)
        assertEquals("required", applied.users.firstOrNull()?.ssoMode)
        val applyReq = server.takeRequest()
        assertEquals("POST", applyReq.method)
        assertEquals("/api/gates/2145550100/sso/p1/apply-all", applyReq.path)
        assertTrue(applyReq.body.readUtf8().contains(""""ssoMode":"required""""))

        api.deleteGateSsoProvider("2145550100", "p1")
        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/gates/2145550100/sso/p1", delReq.path)

        val userUpdate = api.updateGateUser(
            "2145550100",
            "alice",
            UpdateGateUserRequest(ssoMode = "optional", ssoProviderId = "p1")
        )
        assertEquals("optional", userUpdate.users.first().ssoMode)
        assertEquals("p1", userUpdate.users.first().ssoProviderId)
        val userReq = server.takeRequest()
        assertEquals("PUT", userReq.method)
        val userBody = userReq.body.readUtf8()
        assertTrue(userBody.contains(""""ssoMode":"optional""""))
        assertTrue(userBody.contains(""""ssoProviderId":"p1""""))
    }

    @Test
    fun managesGateCustomDomainEndpointsAndHelpers() = runBlocking {
        // Redirect URI fallback helper
        val multiUriProvider = GateSsoProviderDto(
            id = "p1",
            redirectUri = "https://primary.example/api/sso/p1/callback",
            redirectUris = listOf(
                "https://primary.example/api/sso/p1/callback",
                "https://gate.oakridge.example/api/sso/p1/callback",
                "https://primary.example/api/sso/p1/callback"
            )
        )
        assertEquals(
            listOf(
                "https://primary.example/api/sso/p1/callback",
                "https://gate.oakridge.example/api/sso/p1/callback"
            ),
            effectiveSsoRedirectUris(multiUriProvider, "https://primary.example")
        )
        val singleUriProvider = GateSsoProviderDto(
            id = "p2",
            redirectUri = "https://primary.example/api/sso/p2/callback"
        )
        assertEquals(
            listOf("https://primary.example/api/sso/p2/callback"),
            effectiveSsoRedirectUris(singleUriProvider, "https://primary.example")
        )
        val fallbackProvider = GateSsoProviderDto(id = "p3")
        assertEquals(
            listOf("https://primary.example/api/sso/p3/callback"),
            effectiveSsoRedirectUris(fallbackProvider, "https://primary.example/")
        )
        assertEquals(
            listOf("https://primary.example/api/sso/p3/callback"),
            effectiveSsoRedirectUris(fallbackProvider, "https://primary.example/api/sso")
        )
        assertEquals(
            listOf("https://primary.example/api/sso/p3/callback"),
            effectiveSsoRedirectUris(fallbackProvider, "https://primary.example/api/sso/")
        )

        // Custom domain client-side validation
        assertTrue(isValidCustomDomainInput("gate.yourcommunity.org"))
        assertTrue(isValidCustomDomainInput("  Gate.Your-Community.COM  "))
        assertTrue(isValidCustomDomainInput("gate.yourcommunity.org."))
        assertFalse(isValidCustomDomainInput("gate.xn--p1ai"))
        assertFalse(isValidCustomDomainInput("xn--bcher-kva.example"))
        assertFalse(isValidCustomDomainInput("xn--bcher-kva.org"))
        assertFalse(isValidCustomDomainInput("sub.XN--bcher-kva.com"))
        assertFalse(isValidCustomDomainInput(""))
        assertFalse(isValidCustomDomainInput("   "))
        assertFalse(isValidCustomDomainInput("localhost"))
        assertFalse(isValidCustomDomainInput("https://gate.yourcommunity.org"))
        assertFalse(isValidCustomDomainInput("gate.yourcommunity.org/path"))
        assertFalse(isValidCustomDomainInput("gate.yourcommunity.org:443"))
        assertFalse(isValidCustomDomainInput("gate .yourcommunity.org"))
        assertFalse(isValidCustomDomainInput("gäte.yourcommunity.org"))
        assertFalse(isValidCustomDomainInput("203.0.113.10"))
        assertFalse(isValidCustomDomainInput("gate.local"))
        assertFalse(isValidCustomDomainInput("gate.localhost"))
        assertFalse(isValidCustomDomainInput("gate.internal"))
        assertFalse(isValidCustomDomainInput("gate.arpa"))
        assertFalse(isValidCustomDomainInput("gate.example"))
        assertFalse(isValidCustomDomainInput("gate.invalid"))
        assertFalse(isValidCustomDomainInput("gate.test"))
        assertFalse(isValidCustomDomainInput("-bad.yourcommunity.org"))
        assertFalse(isValidCustomDomainInput("bad-.yourcommunity.org"))
        assertFalse(isValidCustomDomainInput("gate.yourcommunity.org.."))
        assertFalse(isValidCustomDomainInput("gate.a"))
        assertFalse(isValidCustomDomainInput("gate.123"))
        assertFalse(isValidCustomDomainInput("gate.xn--a"))
        assertFalse(isValidCustomDomainInput("${"a".repeat(64)}.org"))
        assertFalse(
            isValidCustomDomainInput("${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(63)}.org")
        )

        // Status badges & domain helpers
        assertEquals(GateDomainStatusBadge("Not configured", PillTone.NEUTRAL), gateDomainStatusBadge(null))
        assertEquals(
            GateDomainStatusBadge("Pending DNS", PillTone.WARNING),
            gateDomainStatusBadge(GateDomainRecordDto(domain = "gate.oakridge.example", status = "pending"))
        )
        assertEquals(
            GateDomainStatusBadge("Verified · HTTPS active · CNAME", PillTone.SUCCESS),
            gateDomainStatusBadge(
                GateDomainRecordDto(domain = "gate.oakridge.example", status = "verified", recordType = "cname")
            )
        )
        assertEquals(
            GateDomainStatusBadge("Verified · HTTPS active · A/AAAA", PillTone.SUCCESS),
            gateDomainStatusBadge(
                GateDomainRecordDto(domain = "gate.oakridge.example", status = "verified", recordType = "a")
            )
        )
        assertEquals(
            GateDomainStatusBadge("Verified · HTTPS active", PillTone.SUCCESS),
            gateDomainStatusBadge(GateDomainRecordDto(domain = "gate.oakridge.example", status = "verified"))
        )

        assertEquals(
            "gate.oakridge.example",
            normalizeCustomDomainInput(" HTTPS://Gate.Oakridge.Example:443/login?a=1 ")
        )
        assertTrue(serverHostMatchesDomain("https://GATE.OAKRIDGE.EXAMPLE:8443", "gate.oakridge.example"))
        assertFalse(serverHostMatchesDomain("https://primary.example", "gate.oakridge.example"))

        val verifiedRecord = GateDomainRecordDto(domain = "gate.oakridge.example", status = "verified")
        val pendingRecord = GateDomainRecordDto(domain = "gate.oakridge.example", status = "pending")
        assertTrue(shouldConfirmReplaceVerifiedDomain(verifiedRecord, "portal.oakridge.example"))
        assertFalse(shouldConfirmReplaceVerifiedDomain(verifiedRecord, "gate.oakridge.example"))
        assertFalse(shouldConfirmReplaceVerifiedDomain(pendingRecord, "portal.oakridge.example"))

        val existingState = GateDomainReply(
            enabled = true,
            domain = pendingRecord,
            expected = GateDomainExpectedDto(cnameTarget = "app.example.net", requireTxt = true)
        )
        val merged = mergeGateDomainVerifyReply(
            current = existingState,
            verify = GateDomainVerifyReply(
                ok = true,
                enabled = false,
                domain = verifiedRecord,
                expected = GateDomainExpectedDto()
            )
        )
        assertTrue(merged.enabled)
        assertEquals("verified", merged.domain?.status)
        assertEquals("app.example.net", merged.expected.cnameTarget)

        // End-to-end Retrofit calls against MockWebServer
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"enabled":true,"domain":null,"expected":{"cnameTarget":"app.example.net","aTargets":["203.0.113.10"],"txtName":null,"txtValue":null,"requireTxt":true}}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"enabled":true,"domain":{"domain":"gate.oakridge.example","status":"pending"},"expected":{"cnameTarget":"app.example.net","aTargets":["203.0.113.10"],"txtName":"_doorking-verify.gate.oakridge.example","txtValue":"doorking-verify=tok","requireTxt":true}}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"enabled":true,"domain":{"domain":"gate.oakridge.example","status":"verified","recordType":"cname","verifiedAt":"2026-12-03T12:00:00Z"},"expected":{"cnameTarget":"app.example.net","aTargets":["203.0.113.10"],"txtName":"_doorking-verify.gate.oakridge.example","txtValue":"doorking-verify=tok","requireTxt":true}}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"ok":true}""")
        )

        val fetched = api.getGateDomain("2145550100")
        assertEquals(true, fetched.enabled)
        assertEquals("app.example.net", fetched.expected.cnameTarget)
        val getReq = server.takeRequest()
        assertEquals("GET", getReq.method)
        assertEquals("/api/gates/2145550100/domain", getReq.path)

        val saved = api.setGateDomain("2145550100", GateDomainWriteRequest(domain = "gate.oakridge.example"))
        assertEquals("pending", saved.domain?.status)
        assertEquals("_doorking-verify.gate.oakridge.example", saved.expected.txtName)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/api/gates/2145550100/domain", putReq.path)
        assertTrue(putReq.body.readUtf8().contains(""""domain":"gate.oakridge.example""""))

        val verified = api.verifyGateDomain("2145550100")
        assertTrue(verified.isSuccessful)
        assertEquals(true, verified.body()?.ok)
        assertEquals("verified", verified.body()?.domain?.status)
        assertEquals("cname", verified.body()?.domain?.recordType)
        val verifyReq = server.takeRequest()
        assertEquals("POST", verifyReq.method)
        assertEquals("/api/gates/2145550100/domain/verify", verifyReq.path)
        assertEquals("{}", verifyReq.body.readUtf8())

        val deleted = api.deleteGateDomain("2145550100")
        assertEquals(true, deleted.ok)
        val deleteReq = server.takeRequest()
        assertEquals("DELETE", deleteReq.method)
        assertEquals("/api/gates/2145550100/domain", deleteReq.path)
    }

    @Test
    fun managesGateOutboundEmailEndpointsAndHelpers() = runBlocking {
        // Port -> security auto-selection
        assertEquals("smtps", defaultEmailSecurityForPort(465, "starttls"))
        assertEquals("starttls", defaultEmailSecurityForPort(587, "smtps"))
        assertEquals("starttls", defaultEmailSecurityForPort(2525, "smtps"))
        assertEquals("auto", defaultEmailSecurityForPort(25, "auto"))
        assertEquals("starttls", defaultEmailSecurityForPort(25, "starttls"))

        // SMTP host validation
        assertTrue(isValidSmtpHost("smtp.gmail.com"))
        assertTrue(isValidSmtpHost("  email-smtp.us-east-1.amazonaws.com  "))
        assertTrue(isValidSmtpHost("2001:db8::1"))
        assertTrue(isValidSmtpHost("[2001:db8::1]"))
        assertTrue(isValidSmtpHost("  [2001:db8::1]  "))
        assertTrue(isValidSmtpHost("2001:0db8:85a3:0000:0000:8a2e:0370:7334"))
        assertTrue(isValidSmtpHost("::ffff:203.0.113.10"))
        assertFalse(isValidSmtpHost(""))
        assertFalse(isValidSmtpHost("smtp://host"))
        assertFalse(isValidSmtpHost("https://smtp.gmail.com"))
        assertFalse(isValidSmtpHost("smtp.gmail.com:587"))
        assertFalse(isValidSmtpHost("smtp.gmail.com/path"))
        assertFalse(isValidSmtpHost("[2001:db8::1]:587"))
        assertFalse(isValidSmtpHost("[smtp.gmail.com]"))
        assertFalse(isValidSmtpHost("[2001:db8::1"))
        assertFalse(isValidSmtpHost("2001:db8:::1"))
        assertFalse(isValidSmtpHost("a:b:c"))
        assertFalse(isValidSmtpHost("smtp gmail.com"))
        assertFalse(isValidSmtpHost("smtp..gmail.com"))

        // Platform default state: disabled test when platformEmailEnabled = false
        val disabledPlatform = GateEmailSettingsReply(
            mode = "default",
            fromName = "",
            replyTo = "",
            smtp = null,
            testedAt = null,
            updatedBy = null,
            updatedAt = null,
            platformEmailEnabled = false,
            platformFromAddress = null
        )
        val defaultForm = gateEmailFormStateFrom(disabledPlatform)
        assertFalse(hasCustomGateEmailSettings(disabledPlatform))
        assertFalse(isGateEmailDirty(disabledPlatform, defaultForm))
        assertTrue(isGateEmailFormValid(disabledPlatform, defaultForm))
        assertFalse(canSendTestGateEmail(disabledPlatform, defaultForm))

        // Running "Send Test Email" in platform-default mode stamps testedAt/updatedAt without making settings custom
        val testedDefaultPlatform = disabledPlatform.copy(
            testedAt = "2026-12-03T12:00:00.000Z",
            updatedBy = "admin",
            updatedAt = "2026-12-03T12:00:00.000Z",
            platformEmailEnabled = true
        )
        assertFalse(hasCustomGateEmailSettings(testedDefaultPlatform))
        assertTrue(hasCustomGateEmailSettings(testedDefaultPlatform.copy(fromName = "Oakridge Estates")))
        assertTrue(hasCustomGateEmailSettings(testedDefaultPlatform.copy(replyTo = "board@example.org")))

        // Enabled platform default: test allowed when clean, blocked when dirty
        val enabledPlatform = disabledPlatform.copy(
            platformEmailEnabled = true,
            platformFromAddress = "gate@doorking.example.net"
        )
        assertTrue(canSendTestGateEmail(enabledPlatform, defaultForm))
        val editedDefaultForm = defaultForm.copy(fromName = "Oakridge Estates", replyTo = "board@example.org")
        assertTrue(isGateEmailDirty(enabledPlatform, editedDefaultForm))
        assertTrue(isGateEmailFormValid(enabledPlatform, editedDefaultForm))
        assertFalse(canSendTestGateEmail(enabledPlatform, editedDefaultForm))
        assertFalse(isGateEmailFormValid(enabledPlatform, editedDefaultForm.copy(replyTo = "not-an-email")))

        val defaultReqPayload = buildUpdateGateEmailRequest(editedDefaultForm)
        assertEquals("default", defaultReqPayload.mode)
        assertEquals("Oakridge Estates", defaultReqPayload.fromName)
        assertEquals("board@example.org", defaultReqPayload.replyTo)
        assertEquals(null, defaultReqPayload.smtp)

        // Custom SMTP state: identity-change password guard + helper text + test availability
        val savedSmtp = GateEmailSettingsReply(
            mode = "smtp",
            fromName = "Oakridge Estates",
            replyTo = "board@example.org",
            smtp = GateSmtpPublicInfo(
                host = "smtp.gmail.com",
                port = 587,
                security = "starttls",
                username = "gate@example.org",
                hasPassword = true,
                fromAddress = "gate@example.org"
            ),
            testedAt = "2026-12-03T12:00:00.000Z",
            updatedBy = "admin",
            updatedAt = "2026-12-03T11:55:00.000Z",
            platformEmailEnabled = false,
            platformFromAddress = null
        )
        val smtpForm = gateEmailFormStateFrom(savedSmtp)
        assertTrue(hasCustomGateEmailSettings(savedSmtp))
        assertFalse(isGateEmailDirty(savedSmtp, smtpForm))
        assertFalse(isGateEmailSmtpIdentityChanged(savedSmtp, smtpForm))
        assertTrue(isGateEmailFormValid(savedSmtp, smtpForm))
        // Custom SMTP can still send test emails even when platformEmailEnabled == false
        assertTrue(canSendTestGateEmail(savedSmtp, smtpForm))
        assertTrue(
            gateEmailPasswordHelperText(savedHasPassword = true, identityChanged = false).contains("Leave blank")
        )
        val changedHelperText = gateEmailPasswordHelperText(savedHasPassword = true, identityChanged = true)
        assertTrue(changedHelperText.contains("Host, port, security mode, or username changed"))

        // Changing host with saved password requires re-entering password when username is present
        val changedHostForm = smtpForm.copy(host = "smtp.fastmail.com")
        assertTrue(isGateEmailSmtpIdentityChanged(savedSmtp, changedHostForm))
        assertFalse(isGateEmailFormValid(savedSmtp, changedHostForm))
        assertTrue(isGateEmailFormValid(savedSmtp, changedHostForm.copy(password = "new-app-pass")))
        assertFalse(canSendTestGateEmail(savedSmtp, changedHostForm))

        // Changing port with saved password requires re-entering password when username is present
        val changedPortForm = smtpForm.copy(port = 465)
        assertTrue(isGateEmailSmtpIdentityChanged(savedSmtp, changedPortForm))
        assertFalse(isGateEmailFormValid(savedSmtp, changedPortForm))
        assertTrue(isGateEmailFormValid(savedSmtp, changedPortForm.copy(password = "new-app-pass")))
        assertTrue(isGateEmailFormValid(savedSmtp, changedPortForm.copy(username = "")))

        // Changing security mode with saved password requires re-entering password when username is present
        val changedSecurityForm = smtpForm.copy(security = "auto")
        assertTrue(isGateEmailSmtpIdentityChanged(savedSmtp, changedSecurityForm))
        assertFalse(isGateEmailFormValid(savedSmtp, changedSecurityForm))
        assertTrue(isGateEmailFormValid(savedSmtp, changedSecurityForm.copy(password = "new-app-pass")))

        // Changing username with saved password requires re-entering password
        val changedUserForm = smtpForm.copy(username = "other@example.org")
        assertTrue(isGateEmailSmtpIdentityChanged(savedSmtp, changedUserForm))
        assertFalse(isGateEmailFormValid(savedSmtp, changedUserForm))
        assertTrue(isGateEmailFormValid(savedSmtp, changedUserForm.copy(password = "new-app-pass")))

        // Changing only From Name keeps saved password (omits password from request)
        val keepPassReq = buildUpdateGateEmailRequest(smtpForm.copy(fromName = "Oakridge HOA"))
        assertEquals("smtp", keepPassReq.mode)
        assertEquals(null, keepPassReq.smtp?.password)
        val newPassReq =
            buildUpdateGateEmailRequest(changedHostForm.copy(port = 465, security = "smtps", password = "new-app-pass"))
        assertEquals("smtp.fastmail.com", newPassReq.smtp?.host)
        assertEquals(465, newPassReq.smtp?.port)
        assertEquals("smtps", newPassReq.smtp?.security)
        assertEquals("new-app-pass", newPassReq.smtp?.password)

        // End-to-end Retrofit calls against MockWebServer
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"a".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        // 1. GET /api/gates/{phone}/email
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"mode":"default","fromName":null,"replyTo":null,"smtp":null,"testedAt":null,"updatedBy":null,"updatedAt":null,"platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}"""
                )
        )
        // 2. PUT /api/gates/{phone}/email (default mode with From Name + Reply-To)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"mode":"default","fromName":"Oakridge Estates","replyTo":"board@example.org","smtp":null,"testedAt":null,"updatedBy":"admin","updatedAt":"2026-12-03T12:00:00.000Z","platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}"""
                )
        )
        // 3. PUT /api/gates/{phone}/email (custom SMTP)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"mode":"smtp","fromName":"Oakridge Estates","replyTo":"board@example.org","smtp":{"host":"smtp.fastmail.com","port":465,"security":"smtps","username":"gate@example.org","hasPassword":true,"fromAddress":"gate@example.org"},"testedAt":null,"updatedBy":"admin","updatedAt":"2026-12-03T12:01:00.000Z","platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}"""
                )
        )
        // 4. POST /api/gates/{phone}/email/test (success)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"mode":"smtp","sentTo":"admin@example.org","testedAt":"2026-12-03T12:02:00.000Z","error":null}"""
                )
        )
        // 5. POST /api/gates/{phone}/email/test (failure)
        server.enqueue(
            MockResponse().setResponseCode(502).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":false,"mode":"smtp","sentTo":null,"testedAt":null,"error":"SMTP authentication failed (535)"}"""
                )
        )
        // 6. DELETE /api/gates/{phone}/email (reset to default)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"email":{"mode":"default","fromName":"","replyTo":"","smtp":null,"testedAt":null,"updatedBy":null,"updatedAt":null,"platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}}"""
                )
        )

        val fetched = api.getGateEmail("2145550100")
        assertEquals("default", fetched.mode)
        assertEquals(true, fetched.platformEmailEnabled)
        assertEquals("gate@doorking.example.net", fetched.platformFromAddress)
        assertEquals(null, fetched.smtp)
        val getReq = server.takeRequest()
        assertEquals("GET", getReq.method)
        assertEquals("/api/gates/2145550100/email", getReq.path)

        val savedDefault = api.updateGateEmail("2145550100", defaultReqPayload)
        assertEquals("Oakridge Estates", savedDefault.fromName)
        assertEquals("board@example.org", savedDefault.replyTo)
        val putDefaultReq = server.takeRequest()
        assertEquals("PUT", putDefaultReq.method)
        assertEquals("/api/gates/2145550100/email", putDefaultReq.path)
        val putDefaultBody = putDefaultReq.body.readUtf8()
        assertTrue(putDefaultBody.contains(""""mode":"default""""))
        assertTrue(putDefaultBody.contains(""""fromName":"Oakridge Estates""""))
        assertFalse(putDefaultBody.contains(""""smtp""""))

        val savedCustom = api.updateGateEmail("2145550100", newPassReq)
        assertEquals("smtp", savedCustom.mode)
        assertEquals(true, savedCustom.smtp?.hasPassword)
        assertEquals(465, savedCustom.smtp?.port)
        val putSmtpReq = server.takeRequest()
        assertEquals("PUT", putSmtpReq.method)
        assertEquals("/api/gates/2145550100/email", putSmtpReq.path)
        val putSmtpBody = putSmtpReq.body.readUtf8()
        assertTrue(putSmtpBody.contains(""""mode":"smtp""""))
        assertTrue(putSmtpBody.contains(""""host":"smtp.fastmail.com""""))
        assertTrue(putSmtpBody.contains(""""password":"new-app-pass""""))

        val testOk = api.testGateEmail("2145550100")
        assertTrue(testOk.isSuccessful)
        assertEquals(true, testOk.body()?.ok)
        assertEquals("admin@example.org", testOk.body()?.sentTo)
        assertEquals("2026-12-03T12:02:00.000Z", testOk.body()?.testedAt)
        val testOkReq = server.takeRequest()
        assertEquals("POST", testOkReq.method)
        assertEquals("/api/gates/2145550100/email/test", testOkReq.path)
        assertEquals("{}", testOkReq.body.readUtf8())

        val testFail = api.testGateEmail("2145550100")
        assertFalse(testFail.isSuccessful)
        assertEquals(502, testFail.code())
        val errorBody = checkNotNull(testFail.errorBody()) { "Expected error body for 502 response" }
        val parsedFail = ApiClientFactory.json.decodeFromString<GateEmailTestReply>(errorBody.string())
        assertFalse(parsedFail.ok)
        assertEquals("SMTP authentication failed (535)", parsedFail.error)
        val testFailReq = server.takeRequest()
        assertEquals("POST", testFailReq.method)
        assertEquals("/api/gates/2145550100/email/test", testFailReq.path)

        val resetRes = api.deleteGateEmail("2145550100")
        assertEquals(true, resetRes.ok)
        assertEquals("default", resetRes.email?.mode)
        assertEquals(null, resetRes.email?.smtp)
        val resetReq = server.takeRequest()
        assertEquals("DELETE", resetReq.method)
        assertEquals("/api/gates/2145550100/email", resetReq.path)
    }

    @Test
    fun computeScaledBrandDimensionsRespectsSquareAndRectangularBounds() {
        // Square icon bounds (256x256)
        assertEquals(256 to 256, computeScaledBrandDimensions(512, 512, 256, 256))
        assertEquals(256 to 128, computeScaledBrandDimensions(512, 256, 256, 256))
        assertEquals(128 to 128, computeScaledBrandDimensions(128, 128, 256, 256))

        // Rectangular banner bounds (1024x256)
        assertEquals(1024 to 256, computeScaledBrandDimensions(2048, 512, 1024, 256))
        assertEquals(1024 to 102, computeScaledBrandDimensions(2000, 200, 1024, 256))
        assertEquals(512 to 256, computeScaledBrandDimensions(800, 400, 1024, 256))
        assertEquals(400 to 100, computeScaledBrandDimensions(400, 100, 1024, 256))
    }

    @Test
    fun gateLogoV2UploadAndSlotDeleteEndpointsHitExactPathsAndPayloads() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"b".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val icon = "/api/branding/11111111111111111111111111111111"
        val banner = "/api/branding/33333333333333333333333333333333"
        val bannerDark = "/api/branding/44444444444444444444444444444444"

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"logoUrl":"$icon","logoDarkUrl":null,"bannerUrl":"$banner","bannerDarkUrl":"$bannerDark","logoMode":"with_name","logoSlug":"oak-ridge"}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"logoUrl":"$icon","logoDarkUrl":null,"bannerUrl":"$banner","bannerDarkUrl":null,"logoMode":"with_name","logoSlug":"oak-ridge"}"""
                )
        )

        val uploadRes = api.uploadGateLogo(
            "2145550100",
            LogoUploadRequest(
                data = "iVBORw0KGgo=",
                contentType = "image/png",
                slot = "banner_dark",
                logoMode = "with_name",
                slug = null
            )
        )
        assertEquals(bannerDark, uploadRes.bannerDarkUrl)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/api/gates/2145550100/logo", putReq.path)
        val putBody = putReq.body.readUtf8()
        assertTrue(putBody.contains(""""slot":"banner_dark""""))
        assertFalse(putBody.contains(""""slug""""))

        val deleteRes = api.deleteGateLogo("2145550100", slot = "banner_dark")
        assertEquals(icon, deleteRes.logoUrl)
        assertEquals(banner, deleteRes.bannerUrl)
        assertEquals(null, deleteRes.bannerDarkUrl)
        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/gates/2145550100/logo?slot=banner_dark", delReq.path)
    }

    private fun capsJson(
        systemFamily: String = GateSystemFamilies.SERIES30,
        serverInitiated: Boolean = true,
        supportsMemPlus: Boolean = false,
        serialBauds: List<Int> = GateConnTypes.SERIAL_BAUDS
    ): String = ApiClientFactory.json.encodeToString(
        GateCapabilities.serializer(),
        GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = systemFamily,
            fullImageSync = true,
            serverInitiated = serverInitiated,
            supportsMemPlus = supportsMemPlus,
            serialBauds = serialBauds
        )
    )

    @Test
    fun gateConnectionFormMapsLoginAndBuildsPerTypeUpdates() {
        val soapLogin = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"dksUser":"op","dksPasswordSet":true,"connType":"dks_voip","systemFamily":"series30","capabilities":${capsJson()},"dksPhone":"2145550199"}"""
        )
        val soap = GateConnectionForm.from(soapLogin)
        assertEquals("2145550199", soap.dksPhone)
        assertNull(soap.validationError())
        val soapUpdate = soap.toRequest(previousConnType = GateConnTypes.DKS_VOIP)
        assertNull(soapUpdate.connType)
        assertNull(soapUpdate.dksPassword)
        assertNull(soapUpdate.masterCode)
        assertEquals("op", soapUpdate.dksUser)
        assertEquals("2145550199", soapUpdate.dksPhone)
        assertNull(soapUpdate.netHost)
        assertEquals("Enter the DKS Cloud password.", soap.copy(dksPasswordSaved = false).validationError())
        assertEquals("The master code must be 4 digits.", soap.copy(masterCode = "12").validationError())

        val tcp = soap.copy(
            connType = GateConnTypes.NETWORK_TCP,
            netHost = " 10.0.0.5 ",
            netPort = "1041",
            masterCode = "4321"
        )
        assertNull(tcp.validationError())
        val tcpUpdate = tcp.toRequest(previousConnType = GateConnTypes.DKS_VOIP)
        assertEquals(GateConnTypes.NETWORK_TCP, tcpUpdate.connType)
        assertEquals("10.0.0.5", tcpUpdate.netHost)
        assertEquals(1041, tcpUpdate.netPort)
        assertEquals("4321", tcpUpdate.masterCode)
        assertNull(tcpUpdate.dksUser)
        assertNull(tcpUpdate.dksPhone)
        assertEquals("Enter a port from 1 to 65535.", tcp.copy(netPort = "0").validationError())
        assertEquals("Enter the gate's network host or IP address.", tcp.copy(netHost = "").validationError())

        val serialLogin = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"connType":"rs232","systemFamily":"series30","capabilities":${capsJson()},"serialDevice":"/dev/ttyS0"}"""
        )
        val serial = GateConnectionForm.from(serialLogin)
        assertTrue(serial.isDirect)
        assertEquals(GateConnTypes.DEFAULT_SERIAL_BAUD, serial.serialBaud)
        assertNull(serial.validationError(serialLogin.capabilities))
        assertEquals(
            "No serial baud rate is available for this gate.",
            serial.validationError(GateCapabilities.EMPTY_RESTRICTED)
        )
        val serialUpdate = serial.copy(serialBaud = 9600).toRequest(previousConnType = GateConnTypes.RS232)
        assertNull(serialUpdate.connType)
        assertEquals("/dev/ttyS0", serialUpdate.serialDevice)
        assertEquals(9600, serialUpdate.serialBaud)
        assertEquals(
            "Enter the serial device.",
            serial.copy(serialDevice = "").validationError(serialLogin.capabilities)
        )

        val localSerialLogin = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"connType":"local_serial","systemFamily":"series30","serialBaud":9600,"capabilities":${capsJson(
                serverInitiated = false
            )}}"""
        )
        val localSerial = GateConnectionForm.from(localSerialLogin)
        assertEquals(GateConnTypes.LOCAL_SERIAL, localSerial.connType)
        assertTrue(localSerial.isClient)
        assertFalse(localSerial.isDirect)
        assertEquals(9600, localSerial.serialBaud)
        assertNull(localSerial.validationError(localSerialLogin.capabilities))
        assertNotNull(localSerial.copy(masterCode = "4321").validationError(localSerialLogin.capabilities))
        val localSerialUpdate = localSerial.toRequest(previousConnType = GateConnTypes.LOCAL_SERIAL)
        assertNull(localSerialUpdate.connType)
        assertNull(localSerialUpdate.serialBaud)

        val noBaudLogin = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"connType":"rs232","systemFamily":"series30","serialBaud":9600,"capabilities":${capsJson(
                serialBauds = emptyList()
            )},"serialDevice":"/dev/ttyS0"}"""
        )
        val noBaudForm = GateConnectionForm.from(noBaudLogin)
        assertEquals(9600, noBaudForm.serialBaud)
        assertEquals(
            "No serial baud rate is available for this gate.",
            noBaudForm.validationError(noBaudLogin.capabilities)
        )
        assertNull(localSerialUpdate.dksUser)
        assertNull(localSerialUpdate.dksPassword)
        assertNull(localSerialUpdate.dksPhone)

        val defaults = GateConnectionForm.from(null)
        assertEquals(GateConnTypes.DEFAULT, defaults.connType)
        assertEquals("1040", defaults.netPort)
        assertEquals(GateConnTypes.DEFAULT_SERIAL_BAUD, defaults.serialBaud)
        assertEquals(0, defaults.storedSerialBaud)
    }

    @Test
    fun gateConnectionFormPreservesLocalSerialBaudAndDiffsProfileInputs() {
        val login = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"connType":"local_serial","systemFamily":"series4e","serialBaud":19200,"boardModel":"1803PC","boardRevision":"A","memPlus":"Y","capabilities":${capsJson(
                systemFamily = GateSystemFamilies.SERIES4E,
                serverInitiated = false,
                supportsMemPlus = true,
                serialBauds = listOf(9600)
            )}}"""
        )
        val form = GateConnectionForm.from(login)
        assertEquals(19200, form.serialBaud)
        assertEquals("Choose a baud rate of 9600.", form.validationError(login.capabilities))
        assertNotNull(form.copy(serialBaud = 38400).validationError(login.capabilities))

        // Unchanged profile inputs and untouched raw serialBaud serialize as null (omitted)
        val unchanged = form.toRequest(previousConnType = GateConnTypes.LOCAL_SERIAL, supportsMemPlus = true)
        assertNull(unchanged.boardModel)
        assertNull(unchanged.boardRevision)
        assertNull(unchanged.memPlus)
        assertNull(unchanged.serialBaud)

        // Dormant memPlus is preserved in GateConnectionForm.from even when supportsMemPlus is false.
        val dormantMemLogin = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"connType":"rs232","systemFamily":"series30","memPlus":"Y","capabilities":${capsJson(
                supportsMemPlus = false
            )},"serialDevice":"/dev/ttyS0"}"""
        )
        assertEquals("Y", GateConnectionForm.from(dormantMemLogin).memPlus)
        assertNull(
            GateConnectionForm.from(dormantMemLogin)
                .toRequest(previousConnType = GateConnTypes.RS232, supportsMemPlus = false)
                .memPlus
        )

        // Clearing model also clears stored revision to ""
        val clearedModel = form.copy(boardModel = null, boardRevision = "A").toRequest(
            previousConnType = GateConnTypes.LOCAL_SERIAL,
            supportsMemPlus = true
        )
        assertEquals("", clearedModel.boardModel)
        assertEquals("", clearedModel.boardRevision)
        assertNull(clearedModel.memPlus)

        // Changing memPlus sends new value; unsupported memPlus omits it
        val changedMem = form.copy(memPlus = "N").toRequest(
            previousConnType = GateConnTypes.LOCAL_SERIAL,
            supportsMemPlus = true
        )
        assertNull(changedMem.boardModel)
        assertNull(changedMem.boardRevision)
        assertEquals("N", changedMem.memPlus)

        val unsupportedMem = form.copy(memPlus = "N").toRequest(
            previousConnType = GateConnTypes.LOCAL_SERIAL,
            supportsMemPlus = false
        )
        assertNull(unsupportedMem.memPlus)

        // Clearing memPlus sends ""
        val clearedMem = form.copy(memPlus = null).toRequest(
            previousConnType = GateConnTypes.LOCAL_SERIAL,
            supportsMemPlus = true
        )
        assertEquals("", clearedMem.memPlus)
    }

    @Test
    fun editGateDkCloudViewModelSendsOnlyEditsAndDropsLockedMemPlusOnReload() {
        val login = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"connType":"network_tcp","systemFamily":"series4e","netHost":"192.0.2.1","netPort":5000,"boardModel":"1803PC","boardRevision":"A","memPlus":"Y","capabilities":${capsJson(
                systemFamily = GateSystemFamilies.SERIES4E,
                serverInitiated = true,
                supportsMemPlus = true,
                serialBauds = listOf(9600)
            )}}"""
        )
        val vm = EditGateDkCloudViewModel()
        vm.applyLoadedLogin(login)
        vm.editField(GateLoginField.NET_HOST, "192.0.2.10")
        vm.editField(GateLoginField.MEM_PLUS, "N")

        // Reload updates untouched netPort and drops memPlus edit because server no longer supports MemPLUS.
        val reloaded = login.copy(
            netPort = 6000,
            boardModel = "1803PT",
            memPlus = null,
            capabilities = login.capabilities.copy(supportsMemPlus = false)
        )
        vm.applyLoadedLogin(reloaded)

        val form = vm.state.value.effectiveForm
        assertEquals("192.0.2.10", form.netHost)
        assertEquals("6000", form.netPort)
        assertEquals("1803PT", form.boardModel)
        assertFalse(GateLoginField.MEM_PLUS in vm.state.value.edits)

        val req = form.toRequest(
            previousConnType = reloaded.connType,
            supportsMemPlus = reloaded.capabilities.supportsMemPlus,
            snapshot = vm.state.value.edits
        )
        assertEquals("192.0.2.10", req.netHost)
        assertNull(req.netPort)
        assertNull(req.boardModel)
        assertNull(req.boardRevision)
        assertNull(req.memPlus)
    }

    @Test
    fun editGateDkCloudViewModelDropsOutOfOrderLoginResponse() = runBlocking {
        val callCount = java.util.concurrent.atomic.AtomicInteger(0)
        val firstEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val secondEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstResponse = kotlinx.coroutines.CompletableDeferred<GateLoginDto>()
        val secondResponse = kotlinx.coroutines.CompletableDeferred<GateLoginDto>()
        val firstConsumed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val secondConsumed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val api = java.lang.reflect.Proxy.newProxyInstance(
            DoorkingApi::class.java.classLoader,
            arrayOf(DoorkingApi::class.java)
        ) { _, method, args ->
            if (method.name == "getGateLogin") {
                val idx = callCount.incrementAndGet()

                @Suppress("UNCHECKED_CAST")
                val cont = args.last() as kotlin.coroutines.Continuation<Any?>
                val entered = if (idx == 1) firstEntered else secondEntered
                val resp = if (idx == 1) firstResponse else secondResponse
                val consumed = if (idx == 1) firstConsumed else secondConsumed
                entered.complete(Unit)
                this@runBlocking.launch {
                    val result = runCatching { resp.await() }
                    try {
                        cont.resumeWith(result)
                    } finally {
                        consumed.complete(Unit)
                    }
                }
                kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
            } else {
                error("Unexpected call: ${method.name}")
            }
        } as DoorkingApi

        val vm = EditGateDkCloudViewModel()
        val oldLogin = GateLoginDto(
            dksUser = "oldUser",
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30
        )
        val newLogin = GateLoginDto(
            dksUser = "newUser",
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.99"
        )

        val olderJob = async { vm.loadLogin(api, "2145550100") }
        firstEntered.await()
        val newerJob = async { vm.loadLogin(api, "2145550100") }
        secondEntered.await()

        secondResponse.complete(newLogin)
        secondConsumed.await()
        assertEquals(newLogin, newerJob.await())
        assertEquals("newUser", vm.state.value.savedLogin?.dksUser)

        firstResponse.complete(oldLogin)
        firstConsumed.await()
        assertEquals(newLogin, olderJob.await())
        assertEquals("newUser", vm.state.value.savedLogin?.dksUser)
        assertEquals(GateConnTypes.NETWORK_TCP, vm.state.value.effectiveForm.connType)
        assertEquals("192.0.2.99", vm.state.value.effectiveForm.netHost)
    }

    @Test
    fun editGateDkCloudViewModelBlocksSaveOnFailedGateEventReloadAndRecoversOnRetry() = runBlocking {
        val initial = GateLoginDto(
            connType = GateConnTypes.NETWORK_TCP,
            systemFamily = GateSystemFamilies.SERIES30,
            netHost = "192.0.2.1",
            netPort = 5000
        )
        val updated = initial.copy(netPort = 6000)
        var shouldFail = true
        val api = java.lang.reflect.Proxy.newProxyInstance(
            DoorkingApi::class.java.classLoader,
            arrayOf(DoorkingApi::class.java)
        ) { _, method, args ->
            if (method.name == "getGateLogin") {
                @Suppress("UNCHECKED_CAST")
                val cont = args.last() as kotlin.coroutines.Continuation<Any?>
                val result = if (shouldFail) {
                    Result.failure<GateLoginDto>(IllegalStateException("Network down"))
                } else {
                    Result.success(updated)
                }
                cont.resumeWith(result)
                kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
            } else {
                error("Unexpected call: ${method.name}")
            }
        } as DoorkingApi

        val vm = EditGateDkCloudViewModel()
        vm.applyLoadedLogin(initial)
        vm.editField(GateLoginField.NET_HOST, "192.0.2.42")

        val failedReload = vm.onGateEventRevision(api, "2145550100", revision = 1L)
        assertNull(failedReload)
        assertTrue(vm.state.value.lifecycle.reloadStatus != ReloadStatus.IDLE)
        assertNotNull(vm.state.value.loginReloadError)
        assertEquals("192.0.2.42", vm.state.value.effectiveForm.netHost)

        shouldFail = false
        val retried = vm.loadLogin(api, "2145550100")
        assertEquals(updated, retried)
        assertFalse(vm.state.value.lifecycle.reloadStatus != ReloadStatus.IDLE)
        assertNull(vm.state.value.loginReloadError)
        assertEquals("192.0.2.42", vm.state.value.effectiveForm.netHost)
        assertEquals("6000", vm.state.value.effectiveForm.netPort)

        val req = vm.state.value.effectiveForm.toRequest(
            previousConnType = updated.connType,
            supportsMemPlus = updated.capabilities.supportsMemPlus,
            snapshot = vm.state.value.edits
        )
        assertEquals("192.0.2.42", req.netHost)
        assertNull(req.netPort)
    }

    @Test
    fun validatesRelayEntryCodeRangesPerDecision3B() {
        // Pair cleared is OK
        assertTrue(
            validateRelayEntryCodeRanges(
                effectiveValues = mapOf("relay1EntryCodeRangeFrom" to "", "relay1EntryCodeRangeTo" to ""),
                touchedRelays = setOf(1)
            ).isEmpty()
        )

        // Half-set rejected
        val halfSet = validateRelayEntryCodeRanges(
            effectiveValues = mapOf("relay1EntryCodeRangeFrom" to "1000", "relay1EntryCodeRangeTo" to ""),
            touchedRelays = setOf(1)
        )
        assertEquals(setOf(1), halfSet.keys)
        assertTrue(halfSet[1].orEmpty().contains("set both from and to"))

        // Non-4-digit rejected
        val nonFour = validateRelayEntryCodeRanges(
            effectiveValues = mapOf("relay1EntryCodeRangeFrom" to "123", "relay1EntryCodeRangeTo" to "1250"),
            touchedRelays = setOf(1)
        )
        assertEquals(setOf(1), nonFour.keys)

        // from > to rejected
        val reversed = validateRelayEntryCodeRanges(
            effectiveValues = mapOf("relay2EntryCodeRangeFrom" to "2000", "relay2EntryCodeRangeTo" to "1500"),
            touchedRelays = setOf(2)
        )
        assertEquals(setOf(2), reversed.keys)
        assertTrue(reversed[2].orEmpty().contains("after to"))

        // Inclusive overlap caught (endpoint touching)
        val overlap = validateRelayEntryCodeRanges(
            effectiveValues = mapOf(
                "relay1EntryCodeRangeFrom" to "1000",
                "relay1EntryCodeRangeTo" to "2000",
                "relay2EntryCodeRangeFrom" to "2000",
                "relay2EntryCodeRangeTo" to "3000"
            ),
            touchedRelays = setOf(2)
        )
        assertEquals(setOf(2), overlap.keys)
        assertTrue(overlap[2].orEmpty().contains("overlaps relay 1"))

        // Untouched invalid peer is tolerated
        assertTrue(
            validateRelayEntryCodeRanges(
                effectiveValues = mapOf(
                    "relay0EntryCodeRangeFrom" to "999",
                    "relay0EntryCodeRangeTo" to "",
                    "relay1EntryCodeRangeFrom" to "1000",
                    "relay1EntryCodeRangeTo" to "1999"
                ),
                touchedRelays = setOf(1)
            ).isEmpty()
        )

        // Hidden relay 0 skipped for error emission, but valid hidden relay 0 still catches overlap on visible relay 1
        val hiddenPeerOverlap = validateRelayEntryCodeRanges(
            effectiveValues = mapOf(
                "relay0EntryCodeRangeFrom" to "1000",
                "relay0EntryCodeRangeTo" to "1500",
                "relay1EntryCodeRangeFrom" to "1400",
                "relay1EntryCodeRangeTo" to "1800"
            ),
            touchedRelays = setOf(0, 1),
            visibleRelays = setOf(1, 2)
        )
        assertEquals(setOf(1), hiddenPeerOverlap.keys)
        assertTrue(hiddenPeerOverlap[1].orEmpty().contains("overlaps relay 0"))
    }

    @Test
    fun filtersRelayListsAndCapsSystemMessageByServerMaxLength() {
        val caps4e = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES4E,
            supportsRelay0 = false,
            maxRelays = 3
        )
        assertEquals(listOf(1, 2), caps4e.filterRelays(listOf(0, 1, 2, 3, 4)))

        val capsLimited = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES4E,
            supportsRelay0 = true,
            maxRelays = 2
        )
        assertEquals(listOf(0, 1), capsLimited.filterRelays(BOARD_RELAYS_BASE))

        val shortMsgRow = GateSettingRowDto(
            key = "systemMessage",
            group = "Display (single line)",
            name = "System message",
            offset = 0,
            size = 48,
            value = "",
            gate = "",
            editable = true,
            kind = "text",
            maxLength = 27
        )
        assertEquals(
            "Must be at most 27 characters.",
            validateSettingValue1812(shortMsgRow, "A".repeat(28), maxRelays = 3)
        )
        assertNull(validateSettingValue1812(shortMsgRow, "A".repeat(27), maxRelays = 3))
        assertEquals("A".repeat(27), sanitizeSettingTextInput("A".repeat(30), maxLength = 27))
        assertEquals("Hi!", sanitizeSettingTextInput("Hi\n!\u007f", maxLength = 27))
        assertEquals("HelloWorld", sanitizeSettingTextInput("Hello\tWorld", maxLength = null))
    }

    @Test
    fun connOptionsUsePersistedLoginConnTypeSoDraftSwitchesCanSwitchBack() {
        val transports = TransportsInfo(
            networkEnabled = false,
            serialEnabled = false,
            bridgeEnabled = true
        )
        val allowed = listOf(
            GateConnTypes.DKS_CELLULAR,
            GateConnTypes.NETWORK_TCP,
            GateConnTypes.RS232,
            GateConnTypes.SERIAL_BRIDGE
        )
        val localSerialLogin = GateLoginDto(
            connType = GateConnTypes.LOCAL_SERIAL,
            systemFamily = GateSystemFamilies.SERIES30,
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(allowedConnTypes = allowed)
        )
        // Draft switched to another type, but persisted login.connType keeps local_serial selectable
        val localSerialDraft = GateConnectionForm.from(localSerialLogin).copy(connType = GateConnTypes.DKS_CELLULAR)
        assertEquals(GateConnTypes.DKS_CELLULAR, localSerialDraft.connType)
        val localSerialOptions = GateConnTypes.selectableOptions(
            transports = transports,
            current = localSerialLogin.connType,
            allowedConnTypes = localSerialLogin.capabilities.allowedConnTypes
        ).map { it.id }
        assertTrue(GateConnTypes.LOCAL_SERIAL in localSerialOptions)
        assertTrue(GateConnTypes.DKS_CELLULAR in localSerialOptions)

        // Disabled direct transports stay selectable when persisted on the gate
        for (disabledDirect in listOf(GateConnTypes.RS232, GateConnTypes.NETWORK_TCP)) {
            val directLogin = GateLoginDto(
                connType = disabledDirect,
                systemFamily = GateSystemFamilies.SERIES30,
                capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(allowedConnTypes = allowed)
            )
            val directOptions = GateConnTypes.selectableOptions(
                transports = transports,
                current = directLogin.connType,
                allowedConnTypes = directLogin.capabilities.allowedConnTypes
            ).map { it.id }
            assertTrue(disabledDirect in directOptions)
        }

        // Unrelated gate without persisted local_serial must not offer it
        val otherLogin = GateLoginDto(
            connType = GateConnTypes.DKS_CELLULAR,
            systemFamily = GateSystemFamilies.SERIES30,
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(allowedConnTypes = allowed)
        )
        val otherOptions = GateConnTypes.selectableOptions(
            transports = transports,
            current = otherLogin.connType,
            allowedConnTypes = otherLogin.capabilities.allowedConnTypes
        ).map { it.id }
        assertFalse(GateConnTypes.LOCAL_SERIAL in otherOptions)
    }

    @Test
    fun buildBoardPrefsPatchCombinesRelayLabelsAndDevicesAndOmitsRelayLabelsFor1812() {
        assertNull(buildBoardPrefsPatch(emptyMap(), null))
        assertNull(buildBoardPrefsPatch(mapOf(0 to "Main"), null, isSeries1812 = true))

        val relayOnly = requireNotNull(buildBoardPrefsPatch(mapOf(0 to "  North  ", 1 to "   "), null))
        val labelsObj = requireNotNull(relayOnly["relayLabels"]?.jsonObject)
        assertEquals("North", labelsObj["0"]?.jsonPrimitive?.content)
        assertEquals("Relay 1", labelsObj["1"]?.jsonPrimitive?.content)
        assertNull(relayOnly["deviceAssociation"])

        val devices = listOf(
            DeviceRangeFormState(name = " Fobs ", from = " 100 ", to = " 200 "),
            DeviceRangeFormState()
        )
        val deviceOnly = requireNotNull(buildBoardPrefsPatch(emptyMap(), devices))
        assertNull(deviceOnly["relayLabels"])
        val arr = requireNotNull(deviceOnly["deviceAssociation"]?.jsonArray)
        assertEquals(1, arr.size)
        assertEquals("Fobs", arr[0].jsonObject["name"]?.jsonPrimitive?.content)

        val mixed = requireNotNull(buildBoardPrefsPatch(mapOf(0 to "Gate"), devices))
        assertNotNull(mixed["relayLabels"])
        assertNotNull(mixed["deviceAssociation"])

        val mixed1812 = requireNotNull(buildBoardPrefsPatch(mapOf(0 to "Gate"), devices, isSeries1812 = true))
        assertNull(mixed1812["relayLabels"])
        assertNotNull(mixed1812["deviceAssociation"])
    }

    @Test
    fun saveBoardDraftReportsPartialFailuresAndPrunesOnlySucceededCategories() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
        GateResourcesRegistry.forGate("2145550100").prefs.adoptSaveAnswer(GatePrefsDto(revision = "r1"), "r1")
        GateResourcesRegistry.forGate("2145550100").settings.adoptSaveAnswer(
            com.doorking.gate.core.network.SettingsReply(revision = "s1"),
            "s1"
        )

        // 1. Settings succeeds, prefs fails -> edits pruned, relay/device drafts remain, error names prefs.
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"changedBlocks":[1]}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(409).addHeader("Content-Type", "application/json")
                .setBody("""{"error":"prefs locked"}""")
        )
        val edits1 = mutableMapOf("displayLine1" to "Welcome")
        val relayDrafts1 = mutableMapOf(0 to "North")
        val patch1 = requireNotNull(buildBoardPrefsPatch(relayDrafts1, listOf(DeviceRangeFormState("Fobs", "1", "9"))))
        val res1 = saveBoardDraft(
            api = api,
            gatePhone = "2145550100",
            settingsPayload = edits1.toMap(),
            prefsPatch = patch1,
            expectedSettingsRevision = "s1",
            expectedPrefsRevision = "r1"
        )
        assertTrue(res1.settingsSaved)
        assertFalse(res1.prefsSaved)
        assertTrue(res1.errorMessage.orEmpty().contains("Relay labels/devices failed: prefs locked"))
        val settingsAfter1 = EditLifecycleState(saved = mapOf("displayLine1" to "Old"))
            .edit("displayLine1", "Welcome")
            .submit().first
            .saveOk(confirmedKeys = setOf("displayLine1"))
        assertTrue(settingsAfter1.edits.isEmpty())
        val relaysAfter1 = EditLifecycleState(saved = mapOf(0 to "Old"))
            .edit(0, "North")
            .submit().first
            .saveFailed(setOf(0))
        assertEquals("North", relaysAfter1.edits[0])

        // 2. Settings fails, prefs succeeds -> settings edits kept, unchanged relay draft normalized, in-flight kept.
        server.enqueue(
            MockResponse().setResponseCode(400).addHeader("Content-Type", "application/json")
                .setBody("""{"error":"bad strike time"}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"relayLabels":{"0":"North","1":"South"}}""")
        )
        val edits2 = mutableMapOf("relay0Time" to "999")
        val submittedRelays = mapOf(0 to "North", 1 to "South")
        val patch2 = requireNotNull(buildBoardPrefsPatch(submittedRelays, null))
        val res2 = saveBoardDraft(
            api = api,
            gatePhone = "2145550100",
            settingsPayload = edits2.toMap(),
            prefsPatch = patch2,
            expectedSettingsRevision = "s1",
            expectedPrefsRevision = "r1"
        )
        assertFalse(res2.settingsSaved)
        assertTrue(res2.prefsSaved)
        assertTrue(res2.errorMessage.orEmpty().contains("Settings failed: bad strike time"))
        val settingsAfter2 = EditLifecycleState(saved = mapOf("relay0Time" to "100"))
            .edit("relay0Time", "999")
            .submit().first
            .saveFailed(setOf("relay0Time"))
        assertEquals("999", settingsAfter2.edits["relay0Time"])
        val relaysAfter2 = EditLifecycleState(saved = mapOf(0 to "", 1 to ""))
            .edit(0, "North")
            .edit(1, "South")
            .submit().first
            .edit(1, "West")
            .saveOk(answer = mapOf(0 to "North", 1 to "South"), confirmedKeys = setOf(0, 1))
        assertEquals("North", relaysAfter2.saved[0])
        assertEquals("South", relaysAfter2.saved[1])
        assertFalse(0 in relaysAfter2.edits)
        assertEquals("West", relaysAfter2.edits[1])
    }

    @Test
    fun saveableListSaversPreserveEmptyAndNonEmptyLists() {
        val stringSaver = com.doorking.gate.core.ui.StringListSaver
        val intSaver = com.doorking.gate.core.ui.IntListSaver
        val scope = androidx.compose.runtime.saveable.SaverScope { true }

        val savedEmptyStrings = with(stringSaver) { scope.save(emptyList()) }
        assertNotNull(savedEmptyStrings)
        assertEquals(emptyList<String>(), stringSaver.restore(requireNotNull(savedEmptyStrings)))

        val savedStrings = with(stringSaver) { scope.save(listOf("1234", "5678")) }
        assertNotNull(savedStrings)
        assertEquals(listOf("1234", "5678"), stringSaver.restore(requireNotNull(savedStrings)))

        val savedEmptyInts = with(intSaver) { scope.save(emptyList()) }
        assertNotNull(savedEmptyInts)
        assertEquals(emptyList<Int>(), intSaver.restore(requireNotNull(savedEmptyInts)))

        val savedInts = with(intSaver) { scope.save(listOf(0, 3, 6)) }
        assertNotNull(savedInts)
        assertEquals(listOf(0, 3, 6), intSaver.restore(requireNotNull(savedInts)))
    }

    @Test
    fun scheduleActionDraftStateFlagsRemovedUnsupportedDraftActionsAndAllowsCleanup() {
        // Fresh server row only has "snapshots", but restored draft still selects "send" (unsupported) and "custom_old".
        val mismatch = scheduleActionDraftState(
            existingActions = listOf("snapshots"),
            selectedActions = listOf("snapshots", "send", "custom_old"),
            supportsServerInitiated = false,
            writesEnabled = false
        )
        val displayedIds = mismatch.displayedOptions.map { it.first }
        assertTrue("snapshots" in displayedIds)
        assertTrue("send" in displayedIds)
        assertTrue("custom_old" in displayedIds)
        assertEquals(setOf("custom_old", "send"), mismatch.staleUnsupportedActions)

        // Pre-existing unsupported action still on server row is allowed (not flagged stale).
        val preExisting = scheduleActionDraftState(
            existingActions = listOf("snapshots", "send"),
            selectedActions = listOf("snapshots", "send"),
            supportsServerInitiated = false,
            writesEnabled = false
        )
        assertTrue(preExisting.staleUnsupportedActions.isEmpty())

        // After unchecking the removed unsupported actions, save is unblocked and they disappear from options.
        val cleaned = scheduleActionDraftState(
            existingActions = listOf("snapshots"),
            selectedActions = listOf("snapshots"),
            supportsServerInitiated = false,
            writesEnabled = false
        )
        assertTrue(cleaned.staleUnsupportedActions.isEmpty())
        assertEquals(listOf("snapshots"), cleaned.displayedOptions.map { it.first })
    }

    @Test
    fun activeSecurityRowCountUsesEvaluatorForCommandRelaysTrackerAndFloors() {
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsSecurityLevels = true,
            supportsTracker = true
        )
        val values = mapOf(
            // TZ1: floor-only row (Begin + End + Days + Floors, no relays) -> ACTIVE
            "sec2tz1Begin" to "08:00",
            "sec2tz1End" to "17:00",
            "sec2tz1Days" to "0111110",
            "sec2tz1Relays" to "0000000000000000000",
            "sec2tz1Floors" to "1,2",
            // TZ2: Relay 1 selected with Tracker 1 ON -> still ACTIVE (command relay)
            "sec2tz2Begin" to "08:00",
            "sec2tz2End" to "17:00",
            "sec2tz2Days" to "1111111",
            "sec2tz2Relays" to "0100000000000000000",
            // TZ3: Relay 3 only (Tracker 2 relay) -> INACTIVE when Tracker 2 is off
            "sec2tz3Begin" to "08:00",
            "sec2tz3End" to "17:00",
            "sec2tz3Days" to "1111111",
            "sec2tz3Relays" to "0001000000000000000",
            // TZ4: mixed Relay 1 + Relay 3 -> ACTIVE even when Tracker 2 is off
            "sec2tz4Begin" to "08:00",
            "sec2tz4End" to "17:00",
            "sec2tz4Days" to "1111111",
            "sec2tz4Relays" to "0101000000000000000"
        )
        val tracker1OnlyCtx = SettingDormancyContext(
            systemFamily = GateSystemFamilies.SERIES30,
            settings = values,
            capabilities = caps,
            tracker = GateTrackerDto(enabled = true, tracker1 = true, tracker2 = false)
        )
        assertTrue(isScheduleRowActive("sec2tz1", tracker1OnlyCtx))
        assertTrue(isScheduleRowActive("sec2tz2", tracker1OnlyCtx))
        assertFalse(isScheduleRowActive("sec2tz3", tracker1OnlyCtx))
        assertTrue(isScheduleRowActive("sec2tz4", tracker1OnlyCtx))
        assertEquals(3, activeSecurityRowCount(2, tracker1OnlyCtx))

        val bothTrackersCtx = tracker1OnlyCtx.copy(
            tracker = GateTrackerDto(enabled = true, tracker1 = true, tracker2 = true)
        )
        assertTrue(isScheduleRowActive("sec2tz3", bothTrackersCtx))
        assertEquals(4, activeSecurityRowCount(2, bothTrackersCtx))
    }

    @Test
    fun elevatorRefStatusDistinguishesActiveHalfSetAndEmpty() {
        assertEquals("Active", elevatorRefStatus("10000000", "15"))
        assertEquals("Stored, not in use", elevatorRefStatus("10000000", ""))
        assertEquals("Stored, not in use", elevatorRefStatus("00000000", "15"))
        assertEquals("Not set", elevatorRefStatus("00000000", ""))
    }

    @Test
    fun apbRawZeroIsTreatedAsOffAndResyncListIsVisibleWhenApbOn() {
        assertFalse(isApbModeOn("Off"))
        assertFalse(isApbModeOn("? (0x0)"))
        assertFalse(isApbModeOn(""))
        assertTrue(isApbModeOn("Passive"))
        assertTrue(isApbModeOn("Active"))
        assertTrue(isApbModeOn("Trap"))

        // apbResyncList is visible whenever APB is on (independent of apbResyncAll).
        assertTrue(isApbFieldVisible("apbResyncList", apbOn = true, edits = emptySet()))
        assertFalse(isApbFieldVisible("apbResyncList", apbOn = false, edits = emptySet()))
        assertTrue(isApbFieldVisible("apbResyncList", apbOn = false, edits = setOf("apbResyncList")))
        assertTrue(isApbFieldVisible("apbMode", apbOn = false, edits = emptySet()))
        assertFalse(isApbFieldVisible("apbScheduleDays", apbOn = true, edits = emptySet()))
    }

    @Test
    fun unselectedDisplayTabDormantNoteFlagsOnlyCustomizedTextOnHiddenTab() {
        val fields = listOf(
            GateSettingRowDto(
                key = "systemMessage",
                group = DisplayLayoutMode.TWO_LINE.groupName,
                name = "System Message",
                offset = 0,
                size = 20,
                value = "Welcome",
                gate = "Welcome",
                editable = true
            ),
            GateSettingRowDto(
                key = "displayLine1",
                group = DisplayLayoutMode.EIGHT_LINE.groupName,
                name = "Line 1",
                offset = 20,
                size = 20,
                value = "This Space is",
                gate = "This Space is",
                editable = true
            ),
            GateSettingRowDto(
                key = "displayLine2",
                group = DisplayLayoutMode.EIGHT_LINE.groupName,
                name = "Line 2",
                offset = 40,
                size = 20,
                value = "",
                gate = "",
                editable = true
            )
        )
        // Factory default placeholder text on 8-line tab does not trigger a dormant note.
        assertNull(unselectedDisplayTabDormantNote(DisplayLayoutMode.TWO_LINE, fields))

        // Customized text on the unselected 8-line tab triggers a note referencing that line.
        val draftNote = unselectedDisplayTabDormantNote(DisplayLayoutMode.TWO_LINE, fields) { key ->
            if (key == "displayLine2") "Custom Lobby" else fields.firstOrNull { it.key == key }?.value.orEmpty()
        }
        assertNotNull(draftNote)
        assertEquals("8-Line Display", draftNote?.label)
        assertEquals(listOf("displayLine2"), draftNote?.keys)

        // Switching to 8-line exposes the custom 2-line message as dormant.
        val twoLineNote = unselectedDisplayTabDormantNote(DisplayLayoutMode.EIGHT_LINE, fields)
        assertNotNull(twoLineNote)
        assertEquals("2-Line Display", twoLineNote?.label)
        assertEquals(listOf("systemMessage"), twoLineNote?.keys)
    }

    @Test
    fun schemaFieldSupportNotesKeepsHelpNoteAndDormantReasonSeparate() {
        val dormant = SettingDormancyDto(
            code = "PARENT_DISABLED",
            controlledBy = "callForwardMode",
            reason = "Call forward is off."
        )
        val combined = schemaFieldSupportNotes(
            help = "Phone number to forward calls to.",
            note = "Stored in panel memory.",
            dormant = dormant
        )
        assertEquals("Phone number to forward calls to.", combined.help)
        assertEquals("Stored in panel memory.", combined.note)
        assertEquals("Call forward is off.", combined.dormantReason)

        // Identical note matching help is deduplicated; blank strings collapse to null.
        val deduped = schemaFieldSupportNotes(help = "Same text", note = "Same text", dormant = null)
        assertEquals("Same text", deduped.help)
        assertNull(deduped.note)
        assertNull(deduped.dormantReason)
    }

    @Test
    fun adoptPrefsDefaultsAbsentAndEmptyFeaturesElevatorsToTrueAndHonorsFalse() {
        val vm = BoardSettingsDraftViewModel()
        val absent = ApiClientFactory.json.decodeFromString<GatePrefsDto>("""{"revision":"r1"}""")
        val empty = ApiClientFactory.json.decodeFromString<GatePrefsDto>("""{"features":{},"revision":"r2"}""")
        val disabled = ApiClientFactory.json.decodeFromString<GatePrefsDto>(
            """{"features":{"elevators":false},"revision":"r3"}"""
        )

        assertTrue(vm.adoptPrefs(absent, listOf(1, 2), EditLifecycleState(), EditLifecycleState()).elevators)
        assertTrue(vm.adoptPrefs(empty, listOf(1, 2), EditLifecycleState(), EditLifecycleState()).elevators)
        assertFalse(vm.adoptPrefs(disabled, listOf(1, 2), EditLifecycleState(), EditLifecycleState()).elevators)
    }

    @Test
    fun liveDormancyKeysIncludeInactiveTrackerElevatorAndHiddenSecuritySection() {
        val relay18Row = GateSettingRowDto(
            key = "relay18Elevators",
            group = BoardSection.RELAY_ELEVATOR.group,
            name = "Relay 18 Elevators",
            offset = 0,
            size = 1,
            value = "10000000",
            gate = "10000000",
            editable = true
        )
        val secRow = GateSettingRowDto(
            key = "sec2tz1Begin",
            group = BoardSection.SECURITY.group,
            name = "Sec 2 TZ1 Begin",
            offset = 1,
            size = 2,
            value = "08:00",
            gate = "08:00",
            editable = true
        )
        val elevKeys = liveDormancyKeysForSection(
            activeSection = BoardSection.RELAY_ELEVATOR,
            allFields = listOf(relay18Row, secRow),
            allSectionGroupKeys = listOf("relay18Elevators"),
            renderedKeys = setOf("relay18Elevators"),
            availableRelays = setOf(1, 2),
            visibleSections = setOf(BoardSection.RELAYS, BoardSection.RELAY_ELEVATOR),
            visibleApbKeySet = emptySet(),
            securityLevel = 2
        )
        assertEquals(listOf("relay18Elevators"), elevKeys)

        val relayKeys = liveDormancyKeysForSection(
            activeSection = BoardSection.RELAYS,
            allFields = listOf(relay18Row, secRow),
            allSectionGroupKeys = listOf("relay1Time"),
            renderedKeys = setOf("relay1Time"),
            availableRelays = setOf(1, 2),
            visibleSections = setOf(BoardSection.RELAYS),
            visibleApbKeySet = emptySet(),
            securityLevel = 2
        )
        assertTrue("sec2tz1Begin" in relayKeys)
        val notes = collectSettingDormancyNotes(
            SettingDormancyContext(
                systemFamily = GateSystemFamilies.SERIES30,
                settings = mapOf("sec2tz1Begin" to "08:00"),
                capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                    systemFamily = GateSystemFamilies.SERIES30,
                    supportsSecurityLevels = false
                )
            ),
            relayKeys
        )
        assertEquals(listOf("security"), notes.map { it.key })
    }

    @Test
    fun buildDormancyDraftValuesHandlesParentToggleErasedEmailAndStoredStrikeTime() {
        val callFwdMode = GateSettingRowDto(
            key = "callForwardMode",
            group = "Call Forwarding",
            name = "Call Forward Mode",
            offset = 0,
            size = 1,
            value = "0",
            gate = "0",
            editable = true
        )
        val callFwdNumber = GateSettingRowDto(
            key = "callForwardNumber",
            group = "Call Forwarding",
            name = "Call Forward Number",
            offset = 1,
            size = 10,
            value = "5550100",
            gate = "5550100",
            editable = true
        )
        val emailDisabled = GateSettingRowDto(
            key = "emailDisabled",
            group = "Email",
            name = "Email Disabled",
            offset = 11,
            size = 1,
            value = "? (0xff)",
            gate = "? (0xff)",
            editable = true
        )
        val emailAddress = GateSettingRowDto(
            key = "emailAddress",
            group = "Email",
            name = "Email Address",
            offset = 12,
            size = 32,
            value = "ops@example.com",
            gate = "ops@example.com",
            editable = true
        )
        val relay1Time = GateSettingRowDto(
            key = "relay1Time",
            group = "Relays",
            name = "Relay 1 Strike Time",
            offset = 44,
            size = 1,
            value = "0",
            gate = "0",
            editable = true,
            dormant = SettingDormancyDto(
                code = "TRACKER_LOCKED",
                controlledBy = "tracker.tracker1",
                reason = "locked",
                storedValue = "5"
            )
        )
        val fields = listOf(callFwdMode, callFwdNumber, emailDisabled, emailAddress, relay1Time)
        val caps1812 = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES1812,
            supportsCallForward = true,
            supportsBoardEmail = true
        )

        // Parent off -> child dormant; erased emailDisabled (? (0xff)) -> "1" -> emailAddress dormant;
        // unedited relay1Time uses server storedValue "5".
        val offValues = buildDormancyDraftValues(fields, isSeries1812 = true, editedKeys = emptySet()) { it.value }
        assertEquals("1", offValues["emailDisabled"])
        assertEquals("5", offValues["relay1Time"])
        val offCtx = SettingDormancyContext(GateSystemFamilies.SERIES1812, offValues, caps1812)
        assertNotNull(settingDormancy("callForwardNumber", offCtx))
        assertNotNull(settingDormancy("emailAddress", offCtx))

        // Parent off -> on makes child active; local edit on relay1Time wins over storedValue.
        val edits = mapOf("callForwardMode" to "1", "relay1Time" to "9")
        val onValues = buildDormancyDraftValues(fields, isSeries1812 = true, editedKeys = edits.keys) {
            edits[it.key] ?: it.value
        }
        assertEquals("9", onValues["relay1Time"])
        val onCtx = SettingDormancyContext(GateSystemFamilies.SERIES1812, onValues, caps1812)
        assertNull(settingDormancy("callForwardNumber", onCtx))

        // Parent on -> off makes child dormant again.
        val backOffEdits = mapOf("callForwardMode" to "0")
        val backOffValues = buildDormancyDraftValues(fields, isSeries1812 = true, editedKeys = backOffEdits.keys) {
            backOffEdits[it.key] ?: it.value
        }
        val backOffCtx = SettingDormancyContext(GateSystemFamilies.SERIES1812, backOffValues, caps1812)
        assertNotNull(settingDormancy("callForwardNumber", backOffCtx))

        // Series 30 live evaluation sees projected storedValue "5" on Tracker-locked relay1Time.
        val s30Values = buildDormancyDraftValues(listOf(relay1Time), isSeries1812 = false, editedKeys = emptySet()) {
            it.value
        }
        val s30Ctx = SettingDormancyContext(
            systemFamily = GateSystemFamilies.SERIES30,
            settings = s30Values,
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES30,
                supportsTracker = true
            ),
            tracker = GateTrackerDto(enabled = true, tracker1 = true, tracker2 = false)
        )
        val strikeDormancy = settingDormancy("relay1Time", s30Ctx)
        assertEquals("TRACKER_LOCKED", strikeDormancy?.code)
        assertEquals("5", strikeDormancy?.storedValue)
    }

    @Test
    fun resyncSlotHelpersRoundTripSparseListsClearAllBlankAndRejectInvalidNumbers() {
        assertEquals(listOf("10", "", "300", "", ""), parseResyncSlots("10,,300,,"))
        assertEquals("10,,300,,", formatResyncSlots(listOf("10", "", "300", "", "")))
        assertEquals(listOf("1", "65534", "", "", ""), parseResyncSlots("001,65534,,,"))
        assertEquals("", formatResyncSlots(listOf("", "", "", "", "")))
        assertEquals(listOf("", "", "", "", ""), parseResyncSlots(""))
        assertNull(parseResyncSlots("1,65535,,,"))
        assertNull(parseResyncSlots("10, 20,,,"))
        assertNull(parseResyncSlots("10,20"))
        assertNull(parseResyncSlots("? (00000affff000000000000)"))

        assertEquals("", normalizeResyncSlotInput(""))
        assertEquals("42", normalizeResyncSlotInput("0042"))
        assertEquals("65534", normalizeResyncSlotInput("65534"))
        assertNull(normalizeResyncSlotInput("0"))
        assertNull(normalizeResyncSlotInput("65535"))
        assertNull(normalizeResyncSlotInput("65536"))
        assertNull(normalizeResyncSlotInput("12a"))
    }

    @Test
    fun boardClearTargetPreservesHiddenTrackerRelaysAndLockedFields() {
        fun row(key: String, editable: Boolean = true) = GateSettingRowDto(
            key = key,
            name = key,
            value = "10000000",
            gate = "10000000",
            group = BoardSection.HOLD_OPEN.group,
            kind = "mask",
            offset = 0,
            size = 8,
            editable = editable
        )
        val trackerOffRelays = setOf(0, 1, 2)

        assertEquals("00000000", boardClearTarget(BoardSection.HOLD_OPEN, row("holdOpenRelay1"), trackerOffRelays))
        assertNull(boardClearTarget(BoardSection.HOLD_OPEN, row("holdOpenRelay3"), trackerOffRelays))
        assertNull(boardClearTarget(BoardSection.HOLD_OPEN, row("holdOpenRelay18"), trackerOffRelays))
        assertEquals("", boardClearTarget(BoardSection.HOLD_OPEN, row("holdOpen1Begin"), trackerOffRelays))
        assertEquals("", boardClearTarget(BoardSection.HOLD_OPEN, row("holdOpen1Days"), trackerOffRelays))

        assertEquals(
            "00000000",
            boardClearTarget(BoardSection.RELAY_ELEVATOR, row("relay2Elevators"), trackerOffRelays)
        )
        assertNull(boardClearTarget(BoardSection.RELAY_ELEVATOR, row("relay3Elevators"), trackerOffRelays))
        assertNull(boardClearTarget(BoardSection.RELAY_ELEVATOR, row("relay18Elevators"), trackerOffRelays))
        assertNull(
            boardClearTarget(
                BoardSection.RELAY_ELEVATOR,
                row("relay1Elevators"),
                trackerOffRelays,
                lockedKeys = setOf("relay1Elevators")
            )
        )
        assertNull(boardClearTarget(BoardSection.RELAY_ELEVATOR, row("relay2Elevators", editable = false), setOf(2)))

        // Facility Codes: when facilityEnabled is off, stored facilityCode* values must survive Clear.
        assertEquals(
            "No",
            boardClearTarget(BoardSection.FACILITY, row("facilityEnabled"), trackerOffRelays, facilityEnabled = false)
        )
        assertNull(
            boardClearTarget(BoardSection.FACILITY, row("facilityCode1"), trackerOffRelays, facilityEnabled = false)
        )
        assertNull(
            boardClearTarget(BoardSection.FACILITY, row("facilityCode10"), trackerOffRelays, facilityEnabled = false)
        )
        // When facilityEnabled is on, Clear turns off the toggle and clears editable facility codes.
        assertEquals(
            "No",
            boardClearTarget(BoardSection.FACILITY, row("facilityEnabled"), trackerOffRelays, facilityEnabled = true)
        )
        assertEquals(
            "",
            boardClearTarget(BoardSection.FACILITY, row("facilityCode1"), trackerOffRelays, facilityEnabled = true)
        )
        assertNull(
            boardClearTarget(
                BoardSection.FACILITY,
                row("facilityCode1", editable = false),
                trackerOffRelays,
                facilityEnabled = true
            )
        )
    }

    @Test
    fun relayMaskAndApbHelpersHandleRawValuesAndHiddenRelayRestoration() {
        assertTrue(isBinaryMask(""))
        assertTrue(isBinaryMask("0101"))
        assertFalse(isBinaryMask("? (000021)"))

        assertEquals(listOf(0, 2, 18), parseApbRelays("18, 2, bad, 19, -1, 00, 2, 001"))
        assertEquals(emptyList<Int>(), parseApbRelays("? (ff)"))
        assertEquals(emptyList<Int>(), parseApbRelays("? (1,2,3)"))

        val trackerOff = setOf(0, 1, 2)

        // Security relay masks restore hidden bits from saved and keep visible edits.
        val zeroMask = "0".repeat(19)
        val savedSec = "0001" + "0".repeat(15)
        val mixedSecDraft = "0100" + "0".repeat(15)
        assertEquals("0101" + "0".repeat(15), restoreHiddenRelays("sec1tz1Relays", mixedSecDraft, savedSec, trackerOff))
        val rawSec = "? (000021)"
        val hiddenOnlyDraft = "0001" + "0".repeat(15)
        assertEquals(rawSec, restoreHiddenRelays("sec1tz1Relays", rawSec, rawSec, trackerOff))
        assertEquals(rawSec, restoreHiddenRelays("sec1tz1Relays", hiddenOnlyDraft, rawSec, trackerOff))
        assertEquals(
            "01" + "0".repeat(17),
            restoreHiddenRelays("sec1tz1Relays", "0101" + "0".repeat(15), rawSec, trackerOff)
        )
        assertEquals(zeroMask, restoreHiddenRelays("sec1tz1Relays", hiddenOnlyDraft, zeroMask, trackerOff))

        // APB relay lists restore hidden relays, enforce MAX_APB_RELAYS, and preserve raw values when empty.
        assertEquals("1,2,3", restoreHiddenRelays("apbRelaysIn", "1,2", "1,3", trackerOff))
        assertEquals("1,2", restoreHiddenRelays("apbRelaysOut", "1,2,3", "1", trackerOff))
        val tenHidden = (3..12).joinToString(",")
        assertEquals(tenHidden, restoreHiddenRelays("apbRelaysIn", "1,3", tenHidden, trackerOff))
        assertEquals(tenHidden, restoreHiddenRelays("apbRelaysOut", "1", tenHidden, trackerOff))
        assertEquals("? (ff)", restoreHiddenRelays("apbRelaysIn", "3", "? (ff)", trackerOff))
        assertEquals("1,2", restoreHiddenRelays("apbRelaysIn", "1,2", "? (ff)", trackerOff))
    }

    @Test
    fun boardRelaysForDerivesTrackerAndRelaysFromSingleSource() {
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true
        )
        val trackerOff = GateTrackerDto(enabled = false, tracker1 = false, tracker2 = false)
        val tracker2On = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)

        val fromReplyTracker2On = boardRelaysFor(listOf(0, 1) + (3..10).toList(), trackerOff, caps)
        assertEquals(tracker2On, fromReplyTracker2On.tracker)
        assertFalse(2 in fromReplyTracker2On.openable)
        assertTrue(2 in fromReplyTracker2On.elevator)

        val fromReplyTrackerOff = boardRelaysFor(listOf(0, 1, 2), tracker2On, caps)
        assertEquals(trackerOff, fromReplyTrackerOff.tracker)

        val fromPrefs = boardRelaysFor(null, tracker2On, caps)
        assertEquals(tracker2On, fromPrefs.tracker)
        assertFalse(2 in fromPrefs.openable)
        assertTrue(2 in fromPrefs.elevator)

        val noRelay0 = boardRelaysFor(listOf(0, 1, 2), trackerOff, caps.copy(supportsRelay0 = false))
        assertFalse(0 in noRelay0.openable)
        assertFalse(0 in noRelay0.elevator)

        val empty = boardRelaysFor(emptyList(), tracker2On, caps)
        assertNull(empty.tracker)
        assertEquals(emptyList<Int>(), empty.openable)
        assertEquals(emptyList<Int>(), empty.elevator)
    }
}
