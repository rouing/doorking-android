package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.CameraChannelDto
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.ConflictDecisionRequest
import com.doorking.gate.core.network.ConfirmRequest
import com.doorking.gate.core.network.DeviceRangeDto
import com.doorking.gate.core.network.ForcePasswordResetRequest
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateDomainExpectedDto
import com.doorking.gate.core.network.GateDomainRecordDto
import com.doorking.gate.core.network.GateDomainReply
import com.doorking.gate.core.network.GateDomainVerifyReply
import com.doorking.gate.core.network.GateDomainWriteRequest
import com.doorking.gate.core.network.GateEmailSettingsReply
import com.doorking.gate.core.network.GateEmailTestReply
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSmtpPublicInfo
import com.doorking.gate.core.network.GateSsoApplyAllRequest
import com.doorking.gate.core.network.GateSsoProviderDto
import com.doorking.gate.core.network.LogoUploadRequest
import com.doorking.gate.core.network.UpdateGateUserRequest
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.formatTime12Hour
import com.doorking.gate.fakes.FakeSessionStorage
import kotlinx.coroutines.runBlocking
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

        server.enqueue(MockResponse().setResponseCode(202).addHeader("Content-Type", "application/json").setBody("""{"ok":true}"""))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody("""{"ok":true}"""))

        api.startSend("2145550100", ConfirmRequest(true))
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
            GateSettingRowDto("systemMessage", "Display (single line)", "System message", 0, 27, "WELCOME", "WELCOME", true),
            GateSettingRowDto("displayLine1", "Display (8 line)", "Line 1", 0, 20, "", "", true),
        )
        assertEquals(DisplayLayoutMode.TwoLine, detectInitialDisplayLayout(twoLineOnly))

        val eightLineOnly = listOf(
            GateSettingRowDto("systemMessage", "Display (single line)", "System message", 0, 27, "", "", true),
            GateSettingRowDto("displayLine1", "Display (8 line)", "Line 1", 0, 20, "OAKRIDGE CONDOS", "OAKRIDGE CONDOS", true),
        )
        assertEquals(DisplayLayoutMode.EightLine, detectInitialDisplayLayout(eightLineOnly))

        // Real-world 2-line gate where DoorKing pre-filled all 8-line slots with factory defaults
        val twoLineWithFactoryEightLineDefaults = listOf(
            GateSettingRowDto("systemMessage", "Display (single line)", "System message", 0, 27, "Welcome to Oakridge", "Welcome to Oakridge", true),
            GateSettingRowDto("systemInstruction", "Display (single line)", "System instruction", 0, 52, "Push A-Z To Find Name Or No. Enter Code Or Push Call", "", true),
            GateSettingRowDto("displayLine1", "Display (8 line)", "User message line 1", 0, 20, "   This Space is", "", true),
            GateSettingRowDto("displayLine2", "Display (8 line)", "User message line 2", 0, 20, "   For Your User", "", true),
            GateSettingRowDto("displayLine3", "Display (8 line)", "User message line 3", 0, 20, "    Programmable", "", true),
            GateSettingRowDto("displayLine4", "Display (8 line)", "User message line 4", 0, 20, "      Message", "", true),
            GateSettingRowDto("displayLine5", "Display (8 line)", "Instructions line 1", 0, 20, "Use A-Z to Find Name", "", true),
            GateSettingRowDto("displayLine6", "Display (8 line)", "Instructions line 2", 0, 20, "Or Number-Enter Code", "", true),
            GateSettingRowDto("displayLine7", "Display (8 line)", "Instructions line 3", 0, 20, "Or Push Call-If Busy", "", true),
            GateSettingRowDto("displayLine8", "Display (8 line)", "Instructions line 4", 0, 20, "Press # - Try Again.", "", true),
        )
        assertEquals(DisplayLayoutMode.TwoLine, detectInitialDisplayLayout(twoLineWithFactoryEightLineDefaults))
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
                CameraChannelFormRow(channel = "4", name = "Exit", relays = emptyList()),
            ),
        )
        val payload = buildCameraSettingsPayload(formWithoutPassword)
        assertTrue(payload["enabled"]!!.jsonPrimitive.boolean)
        assertEquals("ABC123456", payload["serial"]!!.jsonPrimitive.content)
        assertEquals("admin", payload["username"]!!.jsonPrimitive.content)
        assertFalse(payload.containsKey("password"))
        assertEquals(-120, payload["clockOffset"]!!.jsonPrimitive.int)
        assertEquals("video", payload["mode"]!!.jsonPrimitive.content)
        assertEquals(4, payload["frames"]!!.jsonPrimitive.int)
        assertEquals(2, payload["framesAfter"]!!.jsonPrimitive.int)
        assertEquals(3, payload["clipTries"]!!.jsonPrimitive.int)
        assertEquals("all", payload["events"]!!.jsonPrimitive.content)
        assertEquals(30, payload["keepDays"]!!.jsonPrimitive.int)
        assertEquals(48, payload["backfillHours"]!!.jsonPrimitive.int)

        val channels = payload["channels"]!!.jsonArray
        assertEquals(2, channels.size)
        val ch0 = channels[0].jsonObject
        assertEquals(1, ch0["channel"]!!.jsonPrimitive.int)
        assertEquals("Main Entry", ch0["name"]!!.jsonPrimitive.content)
        assertEquals(listOf(0, 2), ch0["relays"]!!.jsonArray.map { it.jsonPrimitive.int })

        val ch1 = channels[1].jsonObject
        assertEquals(4, ch1["channel"]!!.jsonPrimitive.int)
        assertEquals("Exit", ch1["name"]!!.jsonPrimitive.content)
        assertTrue(ch1["relays"]!!.jsonArray.isEmpty())

        val withPassword = buildCameraSettingsPayload(formWithoutPassword.copy(password = "s3cret"))
        assertEquals("s3cret", withPassword["password"]!!.jsonPrimitive.content)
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
            channels = listOf(CameraChannelDto(channel = 2, name = "Rear", relays = listOf(1, 0, 1))),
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
                .setBody("""{"channels":[{"channel":1,"name":"Gate","file":"ch1.jpg"},{"channel":2,"name":"Side","error":"Offline"}]}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"files":18,"minutes":6}"""),
        )

        val testRes = api.testCameras("2145550100")
        assertTrue(testRes.isSuccessful)
        assertEquals(2, testRes.body()?.channels?.size)
        assertEquals("ch1.jpg", testRes.body()?.channels?.get(0)?.file)
        assertEquals("Offline", testRes.body()?.channels?.get(1)?.error)
        val testReq = server.takeRequest()
        assertEquals("POST", testReq.method)
        assertEquals("/api/gates/2145550100/cameras/test", testReq.path)

        val delRes = api.deleteAllSnapshots("2145550100")
        assertTrue(delRes.isSuccessful)
        assertEquals(18, delRes.body()?.files)
        assertEquals(6, delRes.body()?.minutes)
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
            DeviceRangeDto(" ", "", ""),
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
                .setBody("""{"users":[{"username":"alice","role":"editor","email":"a@b.test","phone":"5551234567","passkeyCount":1,"biometricKeyCount":1,"portalUnits":["101"]}],"warning":null}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[],"resetEmailSent":true,"sessionsRevoked":2}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[],"passkeysRemoved":1,"biometricKeysRemoved":1}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[{"username":"alice","invited":true}]}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[],"portalDeactivated":true,"userDeleted":true}"""),
        )

        val updated = api.updateGateUser("2145550100", "alice", UpdateGateUserRequest(role = "editor", email = "a@b.test"))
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
    fun perGateSsoAdminEndpointsAndHelpersWorkAsExpected() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        assertEquals("corp.okta.com", extractIssuerHost("https://corp.okta.com/oauth2/default"))
        assertEquals(GateSsoPreset.GOOGLE, inferGateSsoPreset("https://accounts.google.com"))
        assertEquals(GateSsoPreset.ENTRA, inferGateSsoPreset("https://login.microsoftonline.com/1234/v2.0"))
        assertEquals(GateSsoPreset.OKTA, inferGateSsoPreset("https://corp.okta.com/oauth2/default"))
        assertEquals(GateSsoPreset.CUSTOM, inferGateSsoPreset("https://auth.example.com/o/app"))
        assertEquals(listOf("corp.example", "sub.example"), parseCommaSeparatedList("@Corp.Example, sub.example, corp.example", lowercase = true, stripAt = true))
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
            enabled = true,
        )
        assertEquals("Corp Okta", payload.name)
        assertEquals(null, payload.clientSecret)
        assertEquals(listOf("corp.example", "ops.example"), payload.allowedDomains)
        assertEquals(mapOf("GateAdmins" to "admin"), payload.roleMap?.map)
        assertEquals("groups", payload.roleMap?.claim)

        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"providers":[{"id":"p1","name":"Corp Okta","issuer":"https://corp.okta.com/oauth2/default","redirectUri":"https://gate.example.com/api/sso/p1/callback","redirectUris":["https://gate.example.com/api/sso/p1/callback","https://portal.oakridge.example/api/sso/p1/callback"]}],"callbackBaseUrl":"https://gate.example.com"}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(201).addHeader("Content-Type", "application/json")
                .setBody("""{"provider":{"id":"p1","name":"Corp Okta","issuer":"https://corp.okta.com/oauth2/default","clientId":"0oa123"}}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"provider":{"id":"p1","name":"Corp Okta","issuer":"https://corp.okta.com/oauth2/default","clientId":"0oa123"}}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"ok":true,"issuerMatch":true,"issuer":"https://corp.okta.com/oauth2/default","jwksCount":2}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"ok":true,"updatedCount":3,"users":[{"username":"alice","role":"editor","ssoMode":"required","ssoProviderId":"p1"}]}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"ok":true}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"users":[{"username":"alice","role":"editor","ssoMode":"optional","ssoProviderId":"p1"}]}"""),
        )

        val list = api.getGateSsoProviders("2145550100")
        assertEquals(1, list.providers.size)
        assertEquals(
            listOf(
                "https://gate.example.com/api/sso/p1/callback",
                "https://portal.oakridge.example/api/sso/p1/callback",
            ),
            list.providers.first().redirectUris,
        )
        val listReq = server.takeRequest()
        assertEquals("GET", listReq.method)
        assertEquals("/api/gates/2145550100/sso", listReq.path)

        val created = api.createGateSsoProvider("2145550100", payload)
        assertTrue(created.isSuccessful)
        assertEquals("p1", created.body()?.provider?.id)
        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/api/gates/2145550100/sso", createReq.path)

        val updated = api.updateGateSsoProvider("2145550100", "p1", payload)
        assertTrue(updated.isSuccessful)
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
        assertTrue(applied.isSuccessful)
        assertEquals(3, applied.body()?.updatedCount)
        assertEquals("required", applied.body()?.users?.firstOrNull()?.ssoMode)
        val applyReq = server.takeRequest()
        assertEquals("POST", applyReq.method)
        assertEquals("/api/gates/2145550100/sso/p1/apply-all", applyReq.path)
        assertTrue(applyReq.body.readUtf8().contains(""""ssoMode":"required""""))

        val deleted = api.deleteGateSsoProvider("2145550100", "p1")
        assertTrue(deleted.isSuccessful)
        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/gates/2145550100/sso/p1", delReq.path)

        val userUpdate = api.updateGateUser(
            "2145550100",
            "alice",
            UpdateGateUserRequest(ssoMode = "optional", ssoProviderId = "p1"),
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
                "https://primary.example/api/sso/p1/callback",
            ),
        )
        assertEquals(
            listOf(
                "https://primary.example/api/sso/p1/callback",
                "https://gate.oakridge.example/api/sso/p1/callback",
            ),
            effectiveSsoRedirectUris(multiUriProvider, "https://primary.example"),
        )
        val singleUriProvider = GateSsoProviderDto(
            id = "p2",
            redirectUri = "https://primary.example/api/sso/p2/callback",
        )
        assertEquals(
            listOf("https://primary.example/api/sso/p2/callback"),
            effectiveSsoRedirectUris(singleUriProvider, "https://primary.example"),
        )
        val fallbackProvider = GateSsoProviderDto(id = "p3")
        assertEquals(
            listOf("https://primary.example/api/sso/p3/callback"),
            effectiveSsoRedirectUris(fallbackProvider, "https://primary.example/"),
        )
        assertEquals(
            listOf("https://primary.example/api/sso/p3/callback"),
            effectiveSsoRedirectUris(fallbackProvider, "https://primary.example/api/sso"),
        )
        assertEquals(
            listOf("https://primary.example/api/sso/p3/callback"),
            effectiveSsoRedirectUris(fallbackProvider, "https://primary.example/api/sso/"),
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
        assertFalse(isValidCustomDomainInput("${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(63)}.org"))

        // Status badges & domain helpers
        assertEquals(GateDomainStatusBadge("Not configured", PillTone.Neutral), gateDomainStatusBadge(null))
        assertEquals(
            GateDomainStatusBadge("Pending DNS", PillTone.Warning),
            gateDomainStatusBadge(GateDomainRecordDto(domain = "gate.oakridge.example", status = "pending")),
        )
        assertEquals(
            GateDomainStatusBadge("Verified · HTTPS active · CNAME", PillTone.Success),
            gateDomainStatusBadge(GateDomainRecordDto(domain = "gate.oakridge.example", status = "verified", recordType = "cname")),
        )
        assertEquals(
            GateDomainStatusBadge("Verified · HTTPS active · A/AAAA", PillTone.Success),
            gateDomainStatusBadge(GateDomainRecordDto(domain = "gate.oakridge.example", status = "verified", recordType = "a")),
        )
        assertEquals(
            GateDomainStatusBadge("Verified · HTTPS active", PillTone.Success),
            gateDomainStatusBadge(GateDomainRecordDto(domain = "gate.oakridge.example", status = "verified")),
        )

        assertEquals("gate.oakridge.example", normalizeCustomDomainInput(" HTTPS://Gate.Oakridge.Example:443/login?a=1 "))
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
            expected = GateDomainExpectedDto(cnameTarget = "app.example.net", requireTxt = true),
        )
        val merged = mergeGateDomainVerifyReply(
            current = existingState,
            verify = GateDomainVerifyReply(
                ok = true,
                enabled = false,
                domain = verifiedRecord,
                expected = GateDomainExpectedDto(),
            ),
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
                .setBody("""{"enabled":true,"domain":null,"expected":{"cnameTarget":"app.example.net","aTargets":["203.0.113.10"],"txtName":null,"txtValue":null,"requireTxt":true}}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"enabled":true,"domain":{"domain":"gate.oakridge.example","status":"pending"},"expected":{"cnameTarget":"app.example.net","aTargets":["203.0.113.10"],"txtName":"_doorking-verify.gate.oakridge.example","txtValue":"doorking-verify=tok","requireTxt":true}}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"ok":true,"enabled":true,"domain":{"domain":"gate.oakridge.example","status":"verified","recordType":"cname","verifiedAt":"2026-12-03T12:00:00Z"},"expected":{"cnameTarget":"app.example.net","aTargets":["203.0.113.10"],"txtName":"_doorking-verify.gate.oakridge.example","txtValue":"doorking-verify=tok","requireTxt":true}}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody("""{"ok":true}"""),
        )

        val fetched = api.getGateDomain("2145550100")
        assertTrue(fetched.isSuccessful)
        assertEquals(true, fetched.body()?.enabled)
        assertEquals("app.example.net", fetched.body()?.expected?.cnameTarget)
        val getReq = server.takeRequest()
        assertEquals("GET", getReq.method)
        assertEquals("/api/gates/2145550100/domain", getReq.path)

        val saved = api.setGateDomain("2145550100", GateDomainWriteRequest(domain = "gate.oakridge.example"))
        assertTrue(saved.isSuccessful)
        assertEquals("pending", saved.body()?.domain?.status)
        assertEquals("_doorking-verify.gate.oakridge.example", saved.body()?.expected?.txtName)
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
        assertTrue(deleted.isSuccessful)
        assertEquals(true, deleted.body()?.ok)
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
            platformFromAddress = null,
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
            platformEmailEnabled = true,
        )
        assertFalse(hasCustomGateEmailSettings(testedDefaultPlatform))
        assertTrue(hasCustomGateEmailSettings(testedDefaultPlatform.copy(fromName = "Oakridge Estates")))
        assertTrue(hasCustomGateEmailSettings(testedDefaultPlatform.copy(replyTo = "board@example.org")))

        // Enabled platform default: test allowed when clean, blocked when dirty
        val enabledPlatform = disabledPlatform.copy(
            platformEmailEnabled = true,
            platformFromAddress = "gate@doorking.example.net",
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
                fromAddress = "gate@example.org",
            ),
            testedAt = "2026-12-03T12:00:00.000Z",
            updatedBy = "admin",
            updatedAt = "2026-12-03T11:55:00.000Z",
            platformEmailEnabled = false,
            platformFromAddress = null,
        )
        val smtpForm = gateEmailFormStateFrom(savedSmtp)
        assertTrue(hasCustomGateEmailSettings(savedSmtp))
        assertFalse(isGateEmailDirty(savedSmtp, smtpForm))
        assertFalse(isGateEmailSmtpIdentityChanged(savedSmtp, smtpForm))
        assertTrue(isGateEmailFormValid(savedSmtp, smtpForm))
        // Custom SMTP can still send test emails even when platformEmailEnabled == false
        assertTrue(canSendTestGateEmail(savedSmtp, smtpForm))
        assertTrue(gateEmailPasswordHelperText(savedHasPassword = true, identityChanged = false).contains("Leave blank"))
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
        val newPassReq = buildUpdateGateEmailRequest(changedHostForm.copy(port = 465, security = "smtps", password = "new-app-pass"))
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
                    """{"mode":"default","fromName":null,"replyTo":null,"smtp":null,"testedAt":null,"updatedBy":null,"updatedAt":null,"platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}""",
                ),
        )
        // 2. PUT /api/gates/{phone}/email (default mode with From Name + Reply-To)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"mode":"default","fromName":"Oakridge Estates","replyTo":"board@example.org","smtp":null,"testedAt":null,"updatedBy":"admin","updatedAt":"2026-12-03T12:00:00.000Z","platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}""",
                ),
        )
        // 3. PUT /api/gates/{phone}/email (custom SMTP)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"mode":"smtp","fromName":"Oakridge Estates","replyTo":"board@example.org","smtp":{"host":"smtp.fastmail.com","port":465,"security":"smtps","username":"gate@example.org","hasPassword":true,"fromAddress":"gate@example.org"},"testedAt":null,"updatedBy":"admin","updatedAt":"2026-12-03T12:01:00.000Z","platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}""",
                ),
        )
        // 4. POST /api/gates/{phone}/email/test (success)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"mode":"smtp","sentTo":"admin@example.org","testedAt":"2026-12-03T12:02:00.000Z","error":null}""",
                ),
        )
        // 5. POST /api/gates/{phone}/email/test (failure)
        server.enqueue(
            MockResponse().setResponseCode(502).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":false,"mode":"smtp","sentTo":null,"testedAt":null,"error":"SMTP authentication failed (535)"}""",
                ),
        )
        // 6. DELETE /api/gates/{phone}/email (reset to default)
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"email":{"mode":"default","fromName":"","replyTo":"","smtp":null,"testedAt":null,"updatedBy":null,"updatedAt":null,"platformEmailEnabled":true,"platformFromAddress":"gate@doorking.example.net"}}""",
                ),
        )

        val fetched = api.getGateEmail("2145550100")
        assertTrue(fetched.isSuccessful)
        assertEquals("default", fetched.body()?.mode)
        assertEquals(true, fetched.body()?.platformEmailEnabled)
        assertEquals("gate@doorking.example.net", fetched.body()?.platformFromAddress)
        assertEquals(null, fetched.body()?.smtp)
        val getReq = server.takeRequest()
        assertEquals("GET", getReq.method)
        assertEquals("/api/gates/2145550100/email", getReq.path)

        val savedDefault = api.updateGateEmail("2145550100", defaultReqPayload)
        assertTrue(savedDefault.isSuccessful)
        assertEquals("Oakridge Estates", savedDefault.body()?.fromName)
        assertEquals("board@example.org", savedDefault.body()?.replyTo)
        val putDefaultReq = server.takeRequest()
        assertEquals("PUT", putDefaultReq.method)
        assertEquals("/api/gates/2145550100/email", putDefaultReq.path)
        val putDefaultBody = putDefaultReq.body.readUtf8()
        assertTrue(putDefaultBody.contains(""""mode":"default""""))
        assertTrue(putDefaultBody.contains(""""fromName":"Oakridge Estates""""))
        assertFalse(putDefaultBody.contains(""""smtp""""))

        val savedCustom = api.updateGateEmail("2145550100", newPassReq)
        assertTrue(savedCustom.isSuccessful)
        assertEquals("smtp", savedCustom.body()?.mode)
        assertEquals(true, savedCustom.body()?.smtp?.hasPassword)
        assertEquals(465, savedCustom.body()?.smtp?.port)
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
        val parsedFail = ApiClientFactory.json.decodeFromString<GateEmailTestReply>(testFail.errorBody()!!.string())
        assertFalse(parsedFail.ok)
        assertEquals("SMTP authentication failed (535)", parsedFail.error)
        val testFailReq = server.takeRequest()
        assertEquals("POST", testFailReq.method)
        assertEquals("/api/gates/2145550100/email/test", testFailReq.path)

        val resetRes = api.deleteGateEmail("2145550100")
        assertTrue(resetRes.isSuccessful)
        assertEquals(true, resetRes.body()?.ok)
        assertEquals("default", resetRes.body()?.email?.mode)
        assertEquals(null, resetRes.body()?.email?.smtp)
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
                    """{"ok":true,"logoUrl":"$icon","logoDarkUrl":null,"bannerUrl":"$banner","bannerDarkUrl":"$bannerDark","logoMode":"with_name","logoSlug":"oak-ridge"}""",
                ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json")
                .setBody(
                    """{"ok":true,"logoUrl":"$icon","logoDarkUrl":null,"bannerUrl":"$banner","bannerDarkUrl":null,"logoMode":"with_name","logoSlug":"oak-ridge"}""",
                ),
        )

        val uploadRes = api.uploadGateLogo(
            "2145550100",
            LogoUploadRequest(
                data = "iVBORw0KGgo=",
                contentType = "image/png",
                slot = "banner_dark",
                logoMode = "with_name",
                slug = null,
            ),
        )
        assertTrue(uploadRes.isSuccessful)
        assertEquals(bannerDark, uploadRes.body()?.bannerDarkUrl)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/api/gates/2145550100/logo", putReq.path)
        val putBody = putReq.body.readUtf8()
        assertTrue(putBody.contains(""""slot":"banner_dark""""))
        assertFalse(putBody.contains(""""slug""""))

        val deleteRes = api.deleteGateLogo("2145550100", slot = "banner_dark")
        assertTrue(deleteRes.isSuccessful)
        assertEquals(icon, deleteRes.body()?.logoUrl)
        assertEquals(banner, deleteRes.body()?.bannerUrl)
        assertEquals(null, deleteRes.body()?.bannerDarkUrl)
        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/gates/2145550100/logo?slot=banner_dark", delReq.path)
    }

    @Test
    fun gateConnectionFormMapsLoginAndBuildsPerTypeUpdates() {
        val soapLogin = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"dksUser":"op","dksPasswordSet":true,"connType":"dks_voip","dksPhone":"2145550199"}""",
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

        val tcp = soap.copy(connType = GateConnTypes.NETWORK_TCP, netHost = " 10.0.0.5 ", netPort = "1041", masterCode = "4321")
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
            """{"connType":"rs232","serialDevice":"/dev/ttyS0"}""",
        )
        val serial = GateConnectionForm.from(serialLogin)
        assertTrue(serial.isDirect)
        assertEquals(GateConnTypes.DEFAULT_SERIAL_BAUD, serial.serialBaud)
        assertNull(serial.validationError())
        val serialUpdate = serial.copy(serialBaud = 9600).toRequest(previousConnType = GateConnTypes.RS232)
        assertNull(serialUpdate.connType)
        assertEquals("/dev/ttyS0", serialUpdate.serialDevice)
        assertEquals(9600, serialUpdate.serialBaud)
        assertEquals("Enter the serial device.", serial.copy(serialDevice = "").validationError())

        val localSerialLogin = ApiClientFactory.json.decodeFromString<GateLoginDto>(
            """{"connType":"local_serial","serialBaud":9600,"capabilities":{"liveRelays":false,"fullImageSync":true,"incrementalTransactions":false,"serverInitiated":false}}""",
        )
        val localSerial = GateConnectionForm.from(localSerialLogin)
        assertEquals(GateConnTypes.LOCAL_SERIAL, localSerial.connType)
        assertTrue(localSerial.isClient)
        assertFalse(localSerial.isDirect)
        assertEquals(9600, localSerial.serialBaud)
        assertEquals(9600, localSerial.serialBaudSaved)
        assertNull(localSerial.validationError())
        assertNotNull(localSerial.copy(masterCode = "4321").validationError())
        val localSerialUpdate = localSerial.toRequest(previousConnType = GateConnTypes.LOCAL_SERIAL)
        assertNull(localSerialUpdate.connType)
        assertEquals(9600, localSerialUpdate.serialBaud)
        assertNull(localSerialUpdate.dksUser)
        assertNull(localSerialUpdate.dksPassword)
        assertNull(localSerialUpdate.dksPhone)

        val defaults = GateConnectionForm.from(null)
        assertEquals(GateConnTypes.DEFAULT, defaults.connType)
        assertEquals("1040", defaults.netPort)
        assertEquals(19200, defaults.serialBaud)
    }
}
