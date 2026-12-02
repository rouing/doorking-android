package com.doorking.gate.core.network

import com.doorking.gate.core.wear.WearSessionSyncPayload
import com.doorking.gate.core.wear.WearSyncProtocol
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiModelsTest {

    private val json = ApiClientFactory.json

    @Test
    fun decodesLoggedOutSessionPayload() {
        val raw = """{"loggedIn":false,"emailEnabled":true,"sso":[{"id":"okta","name":"Work SSO"}],"setup":false}"""
        val decoded = json.decodeFromString<SessionResponse>(raw)
        assertFalse(decoded.loggedIn)
        assertTrue(decoded.emailEnabled)
        assertEquals(1, decoded.sso.size)
        assertEquals("okta", decoded.sso.first().id)
    }

    @Test
    fun decodesLoggedInResidentSessionPayload() {
        val raw = """
            {
              "loggedIn": true,
              "user": "res_101",
              "email": "smith@unit.test",
              "isResidentOnly": true,
              "hasPortalUnit": true,
              "mustChangePassword": false,
              "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Estates", "addedAt": "2026-01-01T00:00:00Z", "role": "resident" },
              "unknownFutureField": 42
            }
        """.trimIndent()
        val decoded = json.decodeFromString<SessionResponse>(raw)
        assertTrue(decoded.loggedIn)
        assertTrue(decoded.isResidentOnly)
        assertEquals("2145550100", decoded.gate?.phoneNumber)
        assertEquals("resident", decoded.gate?.role)
    }

    @Test
    fun decodesPortalMePayload() {
        val raw = """
            {
              "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Estates", "adminPhone": "2145550199", "grantAccessDigit": "9" },
              "units": [{ "directoryCode": "101", "name": "Smith" }],
              "unit": { "directoryCode": "101", "name": "Smith", "phone": "2145550177", "entryCode": "4821", "hidden": false, "cards": [{ "number": "1234", "device": "Fob" }], "email": "smith@unit.test" },
              "portal": { "enabled": true, "buzzEnabled": true, "buzzRelays": [0], "pulseSeconds": 2, "maxRerollsPerDay": 1, "buzzRelayLabels": [{ "relay": 0, "name": "Main Gate" }] },
              "reroll": { "usedToday": 0, "maxPerDay": 1, "remainingToday": 1, "pendingSend": false, "nextScheduledSend": "2026-11-23T08:00:00.000Z" }
            }
        """.trimIndent()
        val decoded = json.decodeFromString<PortalMeReply>(raw)
        assertEquals("Oakridge Estates", decoded.gate.siteName)
        assertEquals("4821", decoded.unit.entryCode)
        assertEquals("Main Gate", decoded.portal.buzzRelayLabels.first().name)
        assertEquals(1, decoded.reroll.remainingToday)
    }

    @Test
    fun decodesCameraTestAndDeleteSnapshotsReplies() {
        val testRaw = """
            {
              "channels": [
                { "channel": 1, "name": "Entry Gate", "file": "ch1.jpg" },
                { "channel": 2, "name": "Exit Lane", "error": "Recorder timed out" }
              ]
            }
        """.trimIndent()
        val testReply = json.decodeFromString<CameraTestReply>(testRaw)
        assertEquals(2, testReply.channels.size)
        assertEquals(1, testReply.channels[0].channel)
        assertEquals("Entry Gate", testReply.channels[0].name)
        assertEquals("ch1.jpg", testReply.channels[0].file)
        assertEquals(null, testReply.channels[0].error)
        assertEquals(2, testReply.channels[1].channel)
        assertEquals(null, testReply.channels[1].file)
        assertEquals("Recorder timed out", testReply.channels[1].error)

        val deleteReply = json.decodeFromString<DeleteSnapshotsReply>("""{"files":42,"minutes":14}""")
        assertEquals(42, deleteReply.files)
        assertEquals(14, deleteReply.minutes)
    }

    @Test
    fun decodesAccessAuditWithDormantCardsAndCodes() {
        val raw = """
            {
              "days": 90,
              "dormant": [
                { "directoryCode": "101", "name": "Smith", "type": "Resident", "entryCode": "4821", "cards": ["10421"], "lastSeen": null, "totalEvents": 0 }
              ],
              "dormantCards": [
                { "cardNumber": "10421", "directoryCode": "101", "name": "Smith", "type": "Resident", "lastSeen": "2026-07-01T12:00:00Z", "totalEvents": 3 },
                { "cardNumber": "10999", "directoryCode": "202", "name": "Vendor Co", "type": "Vendor", "lastSeen": null, "totalEvents": 0 }
              ],
              "dormantCodes": [
                { "entryCode": "4821", "directoryCode": "101", "name": "Smith", "type": "Resident", "lastSeen": null, "totalEvents": 0 }
              ],
              "unknownCards": [],
              "entryCodes": [],
              "traffic": { "totalEvents": 10, "admits": 8, "denies": 2, "holds": 0, "openCycles": 8, "byHour": [] }
            }
        """.trimIndent()
        val decoded = json.decodeFromString<AccessAuditReply>(raw)
        assertEquals(90, decoded.days)
        assertEquals(1, decoded.dormant.size)
        assertEquals(2, decoded.dormantCards.size)
        assertEquals("10421", decoded.dormantCards[0].cardNumber)
        assertEquals("101", decoded.dormantCards[0].directoryCode)
        assertEquals("Smith", decoded.dormantCards[0].name)
        assertEquals("Resident", decoded.dormantCards[0].type)
        assertEquals("2026-07-01T12:00:00Z", decoded.dormantCards[0].lastSeen)
        assertEquals(3, decoded.dormantCards[0].totalEvents)
        assertNull(decoded.dormantCards[1].lastSeen)
        assertEquals(1, decoded.dormantCodes.size)
        assertEquals("4821", decoded.dormantCodes[0].entryCode)
        assertEquals("101", decoded.dormantCodes[0].directoryCode)
        assertEquals("Smith", decoded.dormantCodes[0].name)
        assertEquals("Resident", decoded.dormantCodes[0].type)
        assertNull(decoded.dormantCodes[0].lastSeen)
        assertEquals(0, decoded.dormantCodes[0].totalEvents)
    }

    @Test
    fun decodesPortalVisibilityReplyAndAutoSendPrefs() {
        val sending = json.decodeFromString<PortalVisibilityReply>(
            """{"ok":true,"hidden":true,"syncedToGate":"sending","nextScheduledSend":null}""",
        )
        assertTrue(sending.ok)
        assertTrue(sending.hidden)
        assertEquals(JsonPrimitive("sending"), sending.syncedToGate)
        assertNull(sending.nextScheduledSend)

        val queued = json.decodeFromString<PortalVisibilityReply>(
            """{"ok":true,"hidden":false,"syncedToGate":false,"nextScheduledSend":"2026-11-30T08:00:00Z"}""",
        )
        assertFalse(queued.hidden)
        assertEquals(JsonPrimitive(false), queued.syncedToGate)
        assertEquals("2026-11-30T08:00:00Z", queued.nextScheduledSend)

        val prefs = json.decodeFromString<ResidentPortalPrefsDto>(
            """{"enabled":true,"autoSendReroll":true,"autoSendVisibility":true}""",
        )
        assertTrue(prefs.enabled)
        assertTrue(prefs.autoSendReroll)
        assertTrue(prefs.autoSendVisibility)
    }

    @Test
    fun decodesEnrichedGateUserDtoAndAdminUserMutationReplies() {
        val userRaw = """
            {
              "username": "res_101",
              "email": "smith@unit.test",
              "pendingEmail": "new@unit.test",
              "phone": "2145550177",
              "invited": true,
              "role": "resident",
              "grantedBy": "admin",
              "grantedAt": "2026-01-01T00:00:00Z",
              "lastSignIn": "2026-11-29T18:30:00Z",
              "ssoProviders": ["google"],
              "passkeyCount": 2,
              "biometricKeyCount": 1,
              "portalUnits": ["101", "102"]
            }
        """.trimIndent()
        val user = json.decodeFromString<GateUserDto>(userRaw)
        assertEquals("res_101", user.username)
        assertEquals("smith@unit.test", user.email)
        assertEquals("new@unit.test", user.pendingEmail)
        assertEquals("2145550177", user.phone)
        assertTrue(user.invited)
        assertEquals("resident", user.role)
        assertEquals(listOf("google"), user.ssoProviders)
        assertEquals(2, user.passkeyCount)
        assertEquals(1, user.biometricKeyCount)
        assertEquals(listOf("101", "102"), user.portalUnits)

        val minimalUser = json.decodeFromString<GateUserDto>("""{"username":"alice"}""")
        assertEquals(0, minimalUser.passkeyCount)
        assertEquals(0, minimalUser.biometricKeyCount)
        assertTrue(minimalUser.portalUnits.isEmpty())

        val updateReply = json.decodeFromString<UpdateGateUserReply>(
            """{"users":[$userRaw],"warning":"Email verification sent"}""",
        )
        assertEquals(1, updateReply.users.size)
        assertEquals("Email verification sent", updateReply.warning)

        val resetReply = json.decodeFromString<ForcePasswordResetReply>(
            """{"users":[$userRaw],"resetEmailSent":true,"sessionsRevoked":3,"warning":null}""",
        )
        assertEquals(1, resetReply.users.size)
        assertTrue(resetReply.resetEmailSent)
        assertEquals(3, resetReply.sessionsRevoked)
        assertNull(resetReply.warning)

        val mfaReply = json.decodeFromString<ClearUserMfaReply>(
            """{"users":[$userRaw],"passkeysRemoved":2,"biometricKeysRemoved":1}""",
        )
        assertEquals(1, mfaReply.users.size)
        assertEquals(2, mfaReply.passkeysRemoved)
        assertEquals(1, mfaReply.biometricKeysRemoved)

        val removeReply = json.decodeFromString<RemoveGateUserReply>(
            """{"users":[],"portalDeactivated":true,"userDeleted":true}""",
        )
        assertTrue(removeReply.users.isEmpty())
        assertTrue(removeReply.portalDeactivated)
        assertTrue(removeReply.userDeleted)
    }

    @Test
    fun wearSyncProtocolValidatesHttpsServerUrlsAndExposesDiagnosticsConstants() {
        assertEquals("/doorking/diagnostics_opt_in", WearSyncProtocol.PATH_DIAGNOSTICS_OPT_IN)
        assertEquals("diagnosticsOptIn", WearSyncProtocol.KEY_DIAGNOSTICS_OPT_IN)

        val valid = WearSyncProtocol.decodeSyncPayload(
            WearSyncProtocol.encodeSyncPayload(
                WearSessionSyncPayload(
                    serverUrl = "  https://gate.example.com:8443  ",
                    sessionToken = "dks_${"a".repeat(64)}",
                ),
            ),
        )
        assertNotNull(valid)
        assertEquals("https://gate.example.com:8443", valid?.serverUrl)

        val invalidUrls = listOf(
            "http://gate.example.com",
            "javascript:alert(1)",
            "https://user:pass@gate.example.com",
            "https://user@gate.example.com",
            "https://:pass@gate.example.com",
            "https://",
            "https:///api/session",
            "",
            "   ",
        )
        for (badUrl in invalidUrls) {
            val encoded = """{"serverUrl":"$badUrl","sessionToken":"dks_${"b".repeat(64)}"}"""
                .toByteArray(Charsets.UTF_8)
            assertNull("Expected WearSyncProtocol to reject URL: $badUrl", WearSyncProtocol.decodeSyncPayload(encoded))
        }

        val blankToken = """{"serverUrl":"https://gate.example.com","sessionToken":"   "}"""
            .toByteArray(Charsets.UTF_8)
        assertNull(WearSyncProtocol.decodeSyncPayload(blankToken))
    }

    @Test
    fun roundTripsAlertChannelPrefAndMeReplyAlertPrefs() {
        val pref = AlertChannelPref(email = true, push = false)
        val encodedPref = json.encodeToString(AlertChannelPref.serializer(), pref)
        val decodedPref = json.decodeFromString(AlertChannelPref.serializer(), encodedPref)
        assertEquals(pref, decodedPref)

        val me = MeReply(
            username = "admin",
            email = "admin@example.com",
            notifyAccess = true,
            notifyAlerts = true,
            alertPrefs = mapOf(
                "gateFailures" to AlertChannelPref(email = true, push = true),
                "repeatedDenied" to AlertChannelPref(email = false, push = true),
            ),
        )
        val encodedMe = json.encodeToString(MeProfileDto.serializer(), me)
        val decodedMe = json.decodeFromString(MeProfileDto.serializer(), encodedMe)
        assertEquals(2, decodedMe.alertPrefs?.size)
        assertEquals(AlertChannelPref(email = true, push = true), decodedMe.alertPrefs?.get("gateFailures"))
        assertEquals(AlertChannelPref(email = false, push = true), decodedMe.alertPrefs?.get("repeatedDenied"))

        val resolved = resolveAlertPrefs(decodedMe.alertPrefs, notifyAlertsFallback = false)
        assertEquals(ALERT_CATEGORY_META.size, resolved.size)
        assertEquals(AlertChannelPref(email = true, push = true), resolved["gateFailures"])
        assertEquals(AlertChannelPref(email = false, push = true), resolved["repeatedDenied"])
        assertEquals(AlertChannelPref(email = false, push = false), resolved["adminAudit"])

        val updateReq = UpdateMeRequest(alertPrefs = resolved)
        val encodedReq = json.encodeToString(UpdateMeRequest.serializer(), updateReq)
        val decodedReq = json.decodeFromString(UpdateMeRequest.serializer(), encodedReq)
        assertEquals(resolved, decodedReq.alertPrefs)
    }

    @Test
    fun roundTripsGateAlertSettingsAndGatePrefs() {
        val alerts = GateAlertSettings(
            extraRecipients = listOf(
                AlertExtraRecipient(
                    email = "manager@example.com",
                    label = "Property Manager",
                    categories = listOf("gateFailures", "repeatedDenied"),
                ),
            ),
            repeatedDenied = RepeatedDeniedRule(
                enabled = true,
                threshold = 5,
                windowMinutes = 15,
            ),
        )
        val encodedAlerts = json.encodeToString(GateAlertSettings.serializer(), alerts)
        val decodedAlerts = json.decodeFromString(GateAlertSettings.serializer(), encodedAlerts)
        assertEquals(alerts, decodedAlerts)

        val prefs = GatePrefsDto(alerts = alerts)
        val encodedPrefs = json.encodeToString(GatePrefsDto.serializer(), prefs)
        val decodedPrefs = json.decodeFromString(GatePrefsDto.serializer(), encodedPrefs)
        assertEquals(alerts, decodedPrefs.alerts)
    }

    @Test
    fun roundTripsGateEmailsReplyAndTestAlertDtos() {
        val reply = GateEmailsReply(
            emailEnabled = true,
            emails = listOf(
                OutboxEmailInfo(
                    id = 42L,
                    to = "manager@example.com",
                    subject = "Gate pull failed",
                    kind = "alert",
                    category = "gateFailures",
                    status = "sent",
                    attempts = 1,
                    error = null,
                    createdAt = "2026-12-02T12:00:00Z",
                    sentAt = "2026-12-02T12:00:02Z",
                ),
                OutboxEmailInfo(
                    id = 43L,
                    to = "board@example.com",
                    subject = "Repeated denied entry codes",
                    kind = "alert",
                    category = "repeatedDenied",
                    status = "failed",
                    attempts = 3,
                    error = "SMTP timeout",
                    createdAt = "2026-12-02T12:05:00Z",
                    sentAt = null,
                ),
            ),
        )
        val encodedReply = json.encodeToString(GateEmailsReply.serializer(), reply)
        val decodedReply = json.decodeFromString(GateEmailsReply.serializer(), encodedReply)
        assertEquals(reply, decodedReply)

        val testReq = TestAlertRequest(category = "repeatedDenied")
        val encodedReq = json.encodeToString(TestAlertRequest.serializer(), testReq)
        assertEquals(testReq, json.decodeFromString(TestAlertRequest.serializer(), encodedReq))

        val testReply = TestAlertReply(ok = true, emailed = 2, pushed = 3)
        val encodedTestReply = json.encodeToString(TestAlertReply.serializer(), testReply)
        assertEquals(testReply, json.decodeFromString(TestAlertReply.serializer(), encodedTestReply))
    }
}
