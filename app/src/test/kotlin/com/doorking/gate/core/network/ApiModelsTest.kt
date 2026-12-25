package com.doorking.gate.core.network

import com.doorking.gate.core.wear.WearSessionSyncPayload
import com.doorking.gate.core.wear.WearSyncProtocol
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
              "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Estates", "addedAt": "2026-01-01T00:00:00Z", "role": "resident", ${capsWireFields()}, "openableRelays": [0, 1, 2] },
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
              "gate": { "phoneNumber": "2145550100", "siteName": "Oakridge Estates", "adminPhone": "2145550199", "grantAccessDigit": "9", ${capsWireFields()} },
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
            """{"ok":true,"hidden":true,"syncedToGate":"sending","nextScheduledSend":null}"""
        )
        assertTrue(sending.ok)
        assertTrue(sending.hidden)
        assertEquals(JsonPrimitive("sending"), sending.syncedToGate)
        assertNull(sending.nextScheduledSend)

        val queued = json.decodeFromString<PortalVisibilityReply>(
            """{"ok":true,"hidden":false,"syncedToGate":false,"nextScheduledSend":"2026-11-30T08:00:00Z"}"""
        )
        assertFalse(queued.hidden)
        assertEquals(JsonPrimitive(false), queued.syncedToGate)
        assertEquals("2026-11-30T08:00:00Z", queued.nextScheduledSend)

        val prefs = json.decodeFromString<ResidentPortalPrefsDto>(
            """{"enabled":true,"autoSendReroll":true,"autoSendVisibility":true}"""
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
            """{"users":[$userRaw],"warning":"Email verification sent"}"""
        )
        assertEquals(1, updateReply.users.size)
        assertEquals("Email verification sent", updateReply.warning)

        val resetReply = json.decodeFromString<ForcePasswordResetReply>(
            """{"users":[$userRaw],"resetEmailSent":true,"sessionsRevoked":3,"warning":null}"""
        )
        assertEquals(1, resetReply.users.size)
        assertTrue(resetReply.resetEmailSent)
        assertEquals(3, resetReply.sessionsRevoked)
        assertNull(resetReply.warning)

        val mfaReply = json.decodeFromString<ClearUserMfaReply>(
            """{"users":[$userRaw],"passkeysRemoved":2,"biometricKeysRemoved":1}"""
        )
        assertEquals(1, mfaReply.users.size)
        assertEquals(2, mfaReply.passkeysRemoved)
        assertEquals(1, mfaReply.biometricKeysRemoved)

        val removeReply = json.decodeFromString<RemoveGateUserReply>(
            """{"users":[],"portalDeactivated":true,"userDeleted":true}"""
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
                    sessionToken = "dks_${"a".repeat(64)}"
                )
            )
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
            "   "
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
                "repeatedDenied" to AlertChannelPref(email = false, push = true)
            )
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
                    categories = listOf("gateFailures", "repeatedDenied")
                )
            ),
            repeatedDenied = RepeatedDeniedRule(
                enabled = true,
                threshold = 5,
                windowMinutes = 15
            )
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
                    sentAt = "2026-12-02T12:00:02Z"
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
                    sentAt = null
                )
            )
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

    @Test
    fun decodesBrandingFieldsAcrossSessionGatePortalAndLogoResponses() {
        val logoPath = "/api/branding/0123456789abcdef0123456789abcdef"
        val session = json.decodeFromString<SessionResponse>(
            """
            {
              "loggedIn": true,
              "user": "alice",
              "gate": {
                "phoneNumber": "2145550100",
                "siteName": "Oak Ridge",
                "role": "admin",
                "logoUrl": "$logoPath",
                "logoMode": "replace_name",
                "logoSlug": "oak-ridge",
                ${capsWireFields()},
                "openableRelays": [0, 1, 2]
              },
              "branding": {
                "siteName": "Oak Ridge",
                "logoUrl": "$logoPath",
                "logoMode": "replace_name",
                "slug": "oak-ridge"
              }
            }
            """.trimIndent()
        )
        assertEquals(logoPath, session.gate?.logoUrl)
        assertEquals("replace_name", session.gate?.logoMode)
        assertEquals("oak-ridge", session.gate?.logoSlug)
        assertEquals("Oak Ridge", session.branding?.siteName)
        assertEquals("oak-ridge", session.branding?.slug)

        val portal = json.decodeFromString<PortalMeReply>(
            """
            {
              "gate": {
                "phoneNumber": "2145550100",
                "siteName": "Oak Ridge",
                "logoUrl": "$logoPath",
                "logoMode": "with_name",
                ${capsWireFields()}
              },
              "logoUrl": "$logoPath",
              "logoMode": "replace_name",
              "units": [],
              "unit": { "directoryCode": "101", "name": "Smith" },
              "portal": {},
              "reroll": {}
            }
            """.trimIndent()
        )
        assertEquals(logoPath, portal.logoUrl)
        assertEquals("replace_name", portal.logoMode)
        assertEquals(logoPath, portal.gate.logoUrl)

        val lookup = json.decodeFromString<AuthLookupResponse>(
            """{"branding":{"siteName":"Oak Ridge","logoUrl":"$logoPath","logoMode":"with_name","slug":"oak-ridge"},"providers":[{"id":"okta","name":"Okta"}]}"""
        )
        assertEquals("Oak Ridge", lookup.branding?.siteName)
        assertEquals(1, lookup.providers.size)

        val uploadReq =
            LogoUploadRequest(data = "AAAA", contentType = "image/png", logoMode = "replace_name", slug = "oak-ridge")
        val encodedUpload = json.encodeToString(LogoUploadRequest.serializer(), uploadReq)
        assertEquals(uploadReq, json.decodeFromString(LogoUploadRequest.serializer(), encodedUpload))

        val settingsReq = LogoSettingsRequest(logoMode = "with_name", slug = "")
        val encodedSettings = json.encodeToString(LogoSettingsRequest.serializer(), settingsReq)
        assertTrue(encodedSettings.contains("\"slug\":\"\""))
        assertEquals(settingsReq, json.decodeFromString(LogoSettingsRequest.serializer(), encodedSettings))

        val logoReply = json.decodeFromString<LogoActionResponse>(
            """{"ok":true,"logoUrl":"$logoPath","logoMode":"replace_name","logoSlug":"oak-ridge"}"""
        )
        assertTrue(logoReply.ok)
        assertEquals(logoPath, logoReply.logoUrl)
        assertEquals("replace_name", logoReply.logoMode)
        assertEquals("oak-ridge", logoReply.logoSlug)
    }

    @Test
    fun roundTripsPerGateSsoModelsAuthLookupAndGateUserSsoFields() {
        val listRaw = """
            {
              "providers": [
                {
                  "id": "p_okta_1",
                  "name": "Corp Okta",
                  "issuer": "https://corp.okta.com/oauth2/default",
                  "clientId": "0oa12345",
                  "hasClientSecret": true,
                  "redirectUri": "https://gate.example.com/api/sso/p_okta_1/callback",
                  "redirectUris": [
                    "https://gate.example.com/api/sso/p_okta_1/callback",
                    "https://portal.oakridge.example/api/sso/p_okta_1/callback"
                  ],
                  "allowedDomains": ["corp.example"],
                  "autoCreate": true,
                  "roleMap": { "claim": "groups", "map": { "GateAdmins": "admin", "GateStaff": "editor" } },
                  "strongAcrs": ["urn:okta:loa:2fa:any"],
                  "maxAgeHours": 12,
                  "passwords": false,
                  "defaultForNew": true,
                  "showOnLogin": false,
                  "nativeGoogle": false,
                  "enabled": true,
                  "testedAt": "2026-12-03T10:15:00Z",
                  "createdAt": "2026-12-01T08:00:00Z",
                  "updatedAt": "2026-12-03T10:15:00Z",
                  "unknownFutureField": "ignored"
                }
              ],
              "callbackBaseUrl": "https://gate.example.com"
            }
        """.trimIndent()
        val listReply = json.decodeFromString<GateSsoListReply>(listRaw)
        assertEquals(1, listReply.providers.size)
        assertEquals("https://gate.example.com", listReply.callbackBaseUrl)
        val provider = listReply.providers[0]
        assertEquals("p_okta_1", provider.id)
        assertTrue(provider.hasClientSecret)
        assertEquals(
            listOf(
                "https://gate.example.com/api/sso/p_okta_1/callback",
                "https://portal.oakridge.example/api/sso/p_okta_1/callback"
            ),
            provider.redirectUris
        )
        assertEquals(listOf("corp.example"), provider.allowedDomains)
        assertEquals("groups", provider.roleMap?.claim)
        assertEquals("admin", provider.roleMap?.map?.get("GateAdmins"))
        assertEquals(12, provider.maxAgeHours)
        assertFalse(provider.passwords)
        assertTrue(provider.defaultForNew)
        assertFalse(provider.showOnLogin)
        assertFalse(provider.nativeGoogle)
        assertTrue(provider.enabled)
        assertEquals("2026-12-03T10:15:00Z", provider.testedAt)

        // Round-trip encoded GateSsoListReply with explicitNulls = false
        val encodedList = json.encodeToString(GateSsoListReply.serializer(), listReply)
        assertEquals(listReply, json.decodeFromString(GateSsoListReply.serializer(), encodedList))

        val testReply = json.decodeFromString<GateSsoTestReply>(
            """
            {
              "ok": true,
              "issuerMatch": true,
              "issuer": "https://corp.okta.com/oauth2/default",
              "authorizationEndpoint": "https://corp.okta.com/oauth2/default/v1/authorize",
              "tokenEndpoint": "https://corp.okta.com/oauth2/default/v1/token",
              "jwksCount": 2,
              "testedAt": "2026-12-03T10:20:00Z",
              "extraField": 42
            }
            """.trimIndent()
        )
        assertTrue(testReply.ok)
        assertTrue(testReply.issuerMatch)
        assertEquals(2, testReply.jwksCount)
        assertNull(testReply.error)
        val encodedTest = json.encodeToString(GateSsoTestReply.serializer(), testReply)
        assertFalse(encodedTest.contains("\"error\""))
        assertEquals(testReply, json.decodeFromString(GateSsoTestReply.serializer(), encodedTest))

        val lookup = json.decodeFromString<AuthLookupResponse>(
            """
            {
              "branding": { "siteName": "Oak Ridge" },
              "providers": [
                { "id": "p_okta_1", "name": "Corp Okta" },
                { "id": "p_google_1", "name": "Workspace", "googleClientId": "123.apps.googleusercontent.com", "hostedDomain": "corp.example" }
              ],
              "ssoRequired": true
            }
            """.trimIndent()
        )
        assertTrue(lookup.ssoRequired)
        assertEquals(2, lookup.providers.size)
        assertNull(lookup.providers[0].googleClientId)
        assertEquals("123.apps.googleusercontent.com", lookup.providers[1].googleClientId)
        assertEquals("corp.example", lookup.providers[1].hostedDomain)
        val encodedLookup = json.encodeToString(AuthLookupResponse.serializer(), lookup)
        assertEquals(lookup, json.decodeFromString(AuthLookupResponse.serializer(), encodedLookup))

        // Default AuthLookupResponse without ssoRequired defaults to false
        val defaultLookup = json.decodeFromString<AuthLookupResponse>("""{"providers":[]}""")
        assertFalse(defaultLookup.ssoRequired)

        // GateUserDto ssoMode and ssoProviderId defaults & round-trip
        val staffUser = json.decodeFromString<GateUserDto>(
            """{"username":"jane","role":"editor","ssoMode":"required","ssoProviderId":"p_okta_1"}"""
        )
        assertEquals("required", staffUser.ssoMode)
        assertEquals("p_okta_1", staffUser.ssoProviderId)
        val encodedUser = json.encodeToString(GateUserDto.serializer(), staffUser)
        assertEquals(staffUser, json.decodeFromString(GateUserDto.serializer(), encodedUser))

        val defaultUser = json.decodeFromString<GateUserDto>("""{"username":"bob"}""")
        assertEquals("off", defaultUser.ssoMode)
        assertNull(defaultUser.ssoProviderId)

        // GateSsoWriteRequest omits null clientSecret with explicitNulls = false
        val writeReq = GateSsoWriteRequest(
            name = "Corp Okta",
            issuer = "https://corp.okta.com/oauth2/default",
            clientId = "0oa12345",
            clientSecret = null,
            allowedDomains = listOf("corp.example"),
            showOnLogin = false,
            nativeGoogle = false
        )
        val encodedWrite = json.encodeToString(GateSsoWriteRequest.serializer(), writeReq)
        assertFalse(encodedWrite.contains("\"clientSecret\""))
        assertEquals(writeReq, json.decodeFromString(GateSsoWriteRequest.serializer(), encodedWrite))

        // UpdateGateUserRequest omits null ssoProviderId when turning SSO off
        val updateOff = UpdateGateUserRequest(ssoMode = "off", ssoProviderId = null)
        val encodedUpdateOff = json.encodeToString(UpdateGateUserRequest.serializer(), updateOff)
        assertTrue(encodedUpdateOff.contains("\"ssoMode\":\"off\""))
        assertFalse(encodedUpdateOff.contains("\"ssoProviderId\""))
    }

    @Test
    fun roundTripsGateDomainModels() {
        val rawReply = """
            {
              "enabled": true,
              "domain": {
                "domain": "gate.oakridge.example",
                "status": "verified",
                "recordType": "cname",
                "verifiedAt": "2026-12-03T12:00:00Z",
                "lastCheckedAt": "2026-12-03T12:00:00Z",
                "lastError": null
              },
              "expected": {
                "cnameTarget": "app.example.net",
                "aTargets": ["203.0.113.10", "2001:db8::10"],
                "txtName": "_doorking-verify.gate.oakridge.example",
                "txtValue": "doorking-verify=abc123",
                "requireTxt": true
              },
              "futureField": "ignored"
            }
        """.trimIndent()
        val decoded = json.decodeFromString<GateDomainReply>(rawReply)
        assertTrue(decoded.enabled)
        assertEquals("gate.oakridge.example", decoded.domain?.domain)
        assertEquals("verified", decoded.domain?.status)
        assertEquals("cname", decoded.domain?.recordType)
        assertEquals("2026-12-03T12:00:00Z", decoded.domain?.verifiedAt)
        assertNull(decoded.domain?.lastError)
        assertEquals("app.example.net", decoded.expected.cnameTarget)
        assertEquals(listOf("203.0.113.10", "2001:db8::10"), decoded.expected.aTargets)
        assertEquals("_doorking-verify.gate.oakridge.example", decoded.expected.txtName)
        assertEquals("doorking-verify=abc123", decoded.expected.txtValue)
        assertTrue(decoded.expected.requireTxt)

        val encodedReply = json.encodeToString(GateDomainReply.serializer(), decoded)
        assertFalse(encodedReply.contains("\"lastError\""))
        assertEquals(decoded, json.decodeFromString(GateDomainReply.serializer(), encodedReply))

        val disabledDefaults = json.decodeFromString<GateDomainReply>("""{"enabled":false}""")
        assertFalse(disabledDefaults.enabled)
        assertNull(disabledDefaults.domain)
        assertTrue(disabledDefaults.expected.requireTxt)
        assertTrue(disabledDefaults.expected.aTargets.isEmpty())

        val writeReq = GateDomainWriteRequest(domain = "gate.oakridge.example")
        val encodedWrite = json.encodeToString(GateDomainWriteRequest.serializer(), writeReq)
        assertEquals("""{"domain":"gate.oakridge.example"}""", encodedWrite)

        val verifyFailRaw = """
            {
              "ok": false,
              "error": "No matching CNAME or A/AAAA record found",
              "enabled": true,
              "domain": {
                "domain": "gate.oakridge.example",
                "status": "pending",
                "lastCheckedAt": "2026-12-03T12:05:00Z",
                "lastError": "No matching CNAME or A/AAAA record found"
              },
              "expected": {
                "cnameTarget": "app.example.net",
                "aTargets": [],
                "txtName": "_doorking-verify.gate.oakridge.example",
                "txtValue": "doorking-verify=abc123",
                "requireTxt": false
              }
            }
        """.trimIndent()
        val verifyFail = json.decodeFromString<GateDomainVerifyReply>(verifyFailRaw)
        assertFalse(verifyFail.ok)
        assertEquals("No matching CNAME or A/AAAA record found", verifyFail.error)
        assertEquals("pending", verifyFail.domain?.status)
        assertFalse(verifyFail.expected.requireTxt)
        val encodedVerify = json.encodeToString(GateDomainVerifyReply.serializer(), verifyFail)
        assertEquals(verifyFail, json.decodeFromString(GateDomainVerifyReply.serializer(), encodedVerify))
    }

    @Test
    fun decodesGateBrandingV2ModelsAndBackwardsCompatibleDefaults() {
        val icon = "/api/branding/11111111111111111111111111111111"
        val iconDark = "/api/branding/22222222222222222222222222222222"
        val banner = "/api/branding/33333333333333333333333333333333"
        val bannerDark = "/api/branding/44444444444444444444444444444444"

        val sessionRaw = """
            {
              "loggedIn": true,
              "user": "admin",
              "hubOrigin": "https://hub.example.com",
              "verifiedGateCount": 2,
              "branding": {
                "siteName": "Oak Ridge",
                "logoUrl": "$icon",
                "logoDarkUrl": "$iconDark",
                "bannerUrl": "$banner",
                "bannerDarkUrl": "$bannerDark",
                "logoMode": "replace_name",
                "slug": "oak-ridge"
              },
              "gate": {
                "phoneNumber": "2145550100",
                "siteName": "Oak Ridge",
                "role": "admin",
                "logoUrl": "$icon",
                "logoDarkUrl": "$iconDark",
                "bannerUrl": "$banner",
                "bannerDarkUrl": "$bannerDark",
                "logoMode": "replace_name",
                "logoSlug": "oak-ridge",
                "customDomain": "gate.oakridge.example",
                ${capsWireFields()},
                "openableRelays": [0, 1, 2]
              }
            }
        """.trimIndent()
        val session = json.decodeFromString<SessionResponse>(sessionRaw)
        assertEquals("https://hub.example.com", session.hubOrigin)
        assertEquals(2, session.verifiedGateCount)
        assertEquals(iconDark, session.branding?.logoDarkUrl)
        assertEquals(banner, session.branding?.bannerUrl)
        assertEquals(bannerDark, session.branding?.bannerDarkUrl)
        assertEquals(iconDark, session.gate?.logoDarkUrl)
        assertEquals(banner, session.gate?.bannerUrl)
        assertEquals(bannerDark, session.gate?.bannerDarkUrl)
        assertEquals("gate.oakridge.example", session.gate?.customDomain)

        val domainReply = json.decodeFromString<GateDomainReply>(
            """{"enabled":true,"hubOrigin":"https://hub.example.com","verifiedGateCount":3}"""
        )
        assertEquals("https://hub.example.com", domainReply.hubOrigin)
        assertEquals(3, domainReply.verifiedGateCount)

        // Banner-only GateBrandingDto (null logoUrl) deserializes cleanly
        val bannerOnly = json.decodeFromString<GateBrandingDto>(
            """{"siteName":"Oak Ridge","logoUrl":null,"bannerUrl":"$banner","logoMode":"with_name"}"""
        )
        assertNull(bannerOnly.logoUrl)
        assertEquals(banner, bannerOnly.bannerUrl)
        assertNull(bannerOnly.bannerDarkUrl)

        val logoReply = json.decodeFromString<LogoActionResponse>(
            """{"ok":true,"logoUrl":"$icon","logoDarkUrl":"$iconDark","bannerUrl":"$banner","bannerDarkUrl":null,"logoMode":"with_name","logoSlug":"oak-ridge"}"""
        )
        assertTrue(logoReply.ok)
        assertEquals(icon, logoReply.logoUrl)
        assertEquals(iconDark, logoReply.logoDarkUrl)
        assertEquals(banner, logoReply.bannerUrl)
        assertNull(logoReply.bannerDarkUrl)

        val uploadDefaultSlot = json.encodeToString(
            LogoUploadRequest.serializer(),
            LogoUploadRequest(data = "abc", contentType = "image/png")
        )
        assertTrue(uploadDefaultSlot.contains("\"data\":\"abc\""))
        val uploadBannerDark = json.encodeToString(
            LogoUploadRequest.serializer(),
            LogoUploadRequest(data = "abc", contentType = "image/png", slot = "banner_dark")
        )
        assertTrue(uploadBannerDark.contains("\"slot\":\"banner_dark\""))

        // PortalMeReply effective helpers work for banner-only and dark variants
        val portal = json.decodeFromString<PortalMeReply>(
            """
            {
              "gate": {
                "phoneNumber": "2145550100",
                "siteName": "Oak Ridge",
                "bannerUrl": "$banner",
                "bannerDarkUrl": "$bannerDark",
                "logoMode": "replace_name",
                ${capsWireFields()}
              },
              "unit": { "directoryCode": "101", "name": "Smith" },
              "portal": { "enabled": true },
              "reroll": { "usedToday": 0, "maxPerDay": 1, "remainingToday": 1 }
            }
            """.trimIndent()
        )
        assertNull(portal.effectiveLogoUrl)
        assertEquals(banner, portal.effectiveBannerUrl)
        assertEquals(bannerDark, portal.effectiveBannerDarkUrl)
        assertEquals("replace_name", portal.effectiveLogoMode)
    }

    @Test
    fun decodesSocialSessionInvitePrefsAndAccountsPayloads() {
        val sessionRaw = """
            {
              "loggedIn": true,
              "user": "res_204",
              "isResidentOnly": true,
              "authClass": "social_resident",
              "accountSecurityLocked": true,
              "hasHiddenStaffGates": true,
              "social": [
                { "id": "google", "kind": "google", "name": "Google", "googleClientId": "123.apps.googleusercontent.com" },
                { "id": "microsoft", "kind": "microsoft", "name": "Microsoft" },
                { "id": "apple", "kind": "apple", "name": "Apple" },
                { "id": "facebook", "kind": "facebook", "name": "Facebook" },
                { "id": "linkedin", "kind": "linkedin", "name": "LinkedIn" }
              ]
            }
        """.trimIndent()
        val session = json.decodeFromString<SessionResponse>(sessionRaw)
        assertEquals("social_resident", session.authClass)
        assertTrue(session.accountSecurityLocked)
        assertTrue(session.hasHiddenStaffGates)
        assertEquals(5, session.social.size)
        assertEquals("google", session.social[0].kind)
        assertEquals("123.apps.googleusercontent.com", session.social[0].googleClientId)
        assertNull(session.social[1].googleClientId)

        val defaultSession = json.decodeFromString<SessionResponse>("""{"loggedIn":false}""")
        assertEquals("full", defaultSession.authClass)
        assertFalse(defaultSession.accountSecurityLocked)
        assertFalse(defaultSession.hasHiddenStaffGates)
        assertTrue(defaultSession.social.isEmpty())

        val inviteWithSocial = json.decodeFromString<InviteCheckResponse>(
            """{"username":"res_204","isResident":true,"allowSocialLogin":true}"""
        )
        assertTrue(inviteWithSocial.allowSocialLogin)
        val inviteDefault = json.decodeFromString<InviteCheckResponse>(
            """{"username":"staff_1","isResident":false}"""
        )
        assertFalse(inviteDefault.allowSocialLogin)

        val prefsDisabled = json.decodeFromString<ResidentPortalPrefs>(
            """{"enabled":true,"allowSocialLogin":false}"""
        )
        assertFalse(prefsDisabled.allowSocialLogin)
        val prefsDefault = json.decodeFromString<ResidentPortalPrefs>("""{"enabled":true}""")
        assertTrue(prefsDefault.allowSocialLogin)

        val accountsRaw = """
            {
              "enabled": true,
              "providers": [{ "id": "google", "kind": "google", "name": "Google" }],
              "identities": [
                {
                  "provider": "google",
                  "providerKind": "google",
                  "providerName": "Google",
                  "subject": "sub-123",
                  "email": "resident@gmail.com",
                  "linkedAt": "2026-12-01T10:00:00Z",
                  "lastUsedAt": "2026-12-04T09:00:00Z"
                }
              ],
              "canLink": false,
              "lockReason": "Sign in with your password or passkey to link social accounts."
            }
        """.trimIndent()
        val accounts = json.decodeFromString<SocialAccountsResponse>(accountsRaw)
        assertTrue(accounts.enabled)
        assertEquals(1, accounts.providers.size)
        assertEquals(1, accounts.identities.size)
        assertEquals("sub-123", accounts.identities[0].subject)
        assertEquals("resident@gmail.com", accounts.identities[0].email)
        assertFalse(accounts.canLink)
        assertNotNull(accounts.lockReason)

        val startJson = json.encodeToString(
            SocialStartRequest.serializer(),
            SocialStartRequest(provider = "apple", invite = "inv_123", native = true, gateSlug = "oakridge")
        )
        assertTrue(startJson.contains("\"provider\":\"apple\""))
        assertTrue(startJson.contains("\"invite\":\"inv_123\""))
        assertTrue(startJson.contains("\"gateSlug\":\"oakridge\""))

        val linkStartDefault = SocialLinkStartRequest(provider = "google")
        assertTrue(linkStartDefault.native)
        val linkStartJson = json.encodeToString(
            SocialLinkStartRequest.serializer(),
            SocialLinkStartRequest(provider = "google", password = "my-password", native = true)
        )
        assertTrue(linkStartJson.contains("\"provider\":\"google\""))
        assertTrue(linkStartJson.contains("\"password\":\"my-password\""))
        assertTrue(linkStartJson.contains("\"native\":true"))

        val exchangeReply = json.decodeFromString<SocialNativeExchangeResponse>(
            """{"ok":true,"sessionToken":"dks_tok","authClass":"social_resident"}"""
        )
        assertTrue(exchangeReply.ok)
        assertEquals("dks_tok", exchangeReply.sessionToken)
        assertEquals("social_resident", exchangeReply.authClass)
    }

    private fun capsJson(
        liveRelays: Boolean = true,
        fullImageSync: Boolean = true,
        incrementalTransactions: Boolean = false,
        systemFamily: String = "series30",
        serverInitiated: Boolean = true
    ): String =
        """{"liveRelays":$liveRelays,"fullImageSync":$fullImageSync,"incrementalTransactions":$incrementalTransactions,"serverInitiated":$serverInitiated,"systemFamily":"$systemFamily","maxRelays":19,"builtInRelays":2,"maxDirectorySlots":3000,"imageSizeBytes":0,"writesEnabled":true,"supportsTracker":true,"supportsElevators":true,"supportsApb":true,"supportsAreaCodes":true,"supportsDirDigits":true,"supportsHiddenDirectory":true,"supportsCards":true,"supportsSecurityLevels":true,"supportsFlashCodes":true,"supportsCallForward":true,"supportsDnd":true,"supportsBoardEmail":true,"supportsDeviceTypes":false,"supportsResidentTimeZones":false,"entryCodeDigits":4,"allowedConnTypes":["dks_cellular","dks_data_ip","dks_voip","im_server_modem","network_tcp","rs232","serial_bridge"],"areaCodeModes":[10,255],"supportsOutsideLineDigit":true,"supportsDownloadStamps":true,"supportsMemPlus":false,"supportsRelay0":true,"serialBauds":[9600,19200],"localRelays":false}"""

    private fun capsWireFields(
        connType: String = "network_tcp",
        systemFamily: String = "series30",
        liveRelays: Boolean = true,
        fullImageSync: Boolean = true,
        incrementalTransactions: Boolean = false,
        serverInitiated: Boolean = true
    ): String = """"connType":"$connType","systemFamily":"$systemFamily","capabilities":${
        capsJson(
            liveRelays = liveRelays,
            fullImageSync = fullImageSync,
            incrementalTransactions = incrementalTransactions,
            systemFamily = systemFamily,
            serverInitiated = serverInitiated
        )
    }"""

    @Test
    fun decodesImServerModemConnTypeAndCapabilities() {
        val gate = json.decodeFromString<GateInfoDto>(
            """{"phoneNumber":"2145550100","connType":"im_server_modem","systemFamily":"series30","openableRelays":[0,1,2],"capabilities":${capsJson(
                liveRelays = false,
                fullImageSync = false,
                incrementalTransactions = true
            )}}"""
        )
        assertEquals(GateConnTypes.IM_SERVER_MODEM, gate.connType)
        assertFalse(gate.capabilities.liveRelays)
        assertTrue(gate.capabilities.incrementalTransactions)
        assertEquals("IM Server Modem", GateConnTypes.labelFor(gate.connType))

        val me = json.decodeFromString<PortalMeReply>(
            """{"gate":{"phoneNumber":"2145550100","connType":"dks_data_ip","systemFamily":"series30","openableRelays":[0,1,2],"capabilities":${capsJson(
                liveRelays = true,
                fullImageSync = true,
                incrementalTransactions = false
            )}},"unit":{"directoryCode":"101"},"portal":{},"reroll":{}}"""
        )
        assertEquals(GateConnTypes.DKS_DATA_IP, me.gate.connType)
        assertTrue(me.gate.capabilities.fullImageSync)

        val status = json.decodeFromString<PortalStatusReply>(
            """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}"""
        )
        assertFalse(GateConnTypes.liveRelaysAvailable(me.gate.capabilities, status))
        assertFalse(GateConnTypes.liveRelaysAvailable(gate.capabilities, null))
        assertFalse(GateConnTypes.liveRelaysAvailable(null, null))
    }

    @Test
    fun serialBridgeIsDirectAndGatedOnBridgeEnabled() {
        val option = GateConnTypes.optionFor(GateConnTypes.SERIAL_BRIDGE)
        assertEquals("serial_bridge", option.id)
        assertTrue(GateConnTypes.isDirect("serial_bridge"))
        val allTypes = GateConnTypes.options.map { it.id }
        assertTrue(GateConnTypes.selectableOptions(TransportsInfo(bridgeEnabled = true)).isEmpty())
        assertFalse(
            GateConnTypes.selectableOptions(TransportsInfo(serialEnabled = true), allowedConnTypes = allTypes).any {
                it.id ==
                    "serial_bridge"
            }
        )
        assertTrue(
            GateConnTypes.selectableOptions(TransportsInfo(bridgeEnabled = true), allowedConnTypes = allTypes).any {
                it.id ==
                    "serial_bridge"
            }
        )
        assertEquals(
            listOf("serial_bridge"),
            GateConnTypes.selectableOptions(null, current = "serial_bridge").map {
                it.id
            }
        )
        val transports = json.decodeFromString<TransportsInfo>(
            """{"bridgeEnabled":true,"bridgeHost":"x.test","radioUpdateEnabled":true}"""
        )
        assertTrue(transports.bridgeEnabled && transports.radioUpdateEnabled)
        assertEquals("x.test", transports.bridgeHost)
    }

    @Test
    fun unknownConnTypeIsPreservedAndFlaggedReadOnly() {
        assertTrue(GateConnTypes.isKnown(null))
        assertTrue(GateConnTypes.isKnown("serial_bridge"))
        assertFalse(GateConnTypes.isKnown("quantum_link"))
        assertEquals("quantum_link", GateConnTypes.optionFor("quantum_link").id)
        assertEquals("quantum_link", GateConnTypes.labelFor("quantum_link"))
        assertFalse(GateConnTypes.isDirect("quantum_link"))
        assertEquals("Manage this gate's connection from the web app.", GateConnTypes.UNKNOWN_TYPE_MANAGE_MESSAGE)
        assertFalse(
            GateConnTypes.liveRelaysAvailable(
                "quantum_link",
                GateCapabilities.EMPTY_RESTRICTED.copy(liveRelays = true),
                null
            )
        )
        assertTrue(
            GateConnTypes.liveRelaysAvailable("rs232", GateCapabilities.EMPTY_RESTRICTED.copy(liveRelays = true), null)
        )
    }

    @Test
    fun decodesBridgeFieldsAndFormatsHelpers() {
        val login = json.decodeFromString<GateLoginDto>(
            """{${capsWireFields(
                connType = "serial_bridge"
            )},"bridge":{"id":"0123456789abcdef","name":"Bridge","state":"assigned","online":true,"boardVariant":"p4-eth","features":["ota"],"future":1}}"""
        )
        val bridge = checkNotNull(login.bridge) { "Expected bridge info in login reply" }
        assertEquals("0123456789abcdef", bridge.id)
        assertTrue(bridge.online)
        assertTrue(json.decodeFromString<JobDto>("""{"state":"failed","linkOffline":true}""").linkOffline)
        assertEquals(
            "header",
            json.decodeFromString<SendPreviewDto>("""{"bridgeUnsafeSection":"header"}""").bridgeUnsafeSection
        )
        assertTrue(
            json.encodeToString(
                GateLoginUpdateRequest(connType = "serial_bridge", bridgeDevice = "abc")
            ).contains("\"bridgeDevice\":\"abc\"")
        )

        assertEquals("ABCD-EFGH", formatClaimCode(" abcd efgh "))
        assertEquals(null, formatClaimCode("ABCD-EFGI"))
        assertEquals("ESP32-P4-ETH", formatBoardVariant("p4-eth"))
        assertEquals("ESP32-P4-NANO-WIFI6-DB", formatBoardVariant("p4-wifi6"))
        assertEquals("ESP32-P4-NANO", formatBoardVariant("p4-nano"))
        assertEquals("Hardware key (eFuse)", formatKeySource("ecdsa_efuse"))
        assertTrue(isNewerSemver("v1.10.0", "1.9.9"))
        assertFalse(isNewerSemver("1.2.3", "1.2.3"))
        assertFalse(isNewerSemver("garbage", "1.0.0"))
    }

    @Test
    fun connTypeLabelsAndRequestEncoding() {
        assertEquals(
            listOf(
                "dks_cellular",
                "dks_data_ip",
                "dks_voip",
                "im_server_modem",
                "network_tcp",
                "rs232",
                "serial_bridge",
                "local_serial"
            ),
            GateConnTypes.options.map { it.id }
        )
        assertEquals("DKS Cellular", GateConnTypes.labelFor(null))
        assertEquals("unknown_future_type", GateConnTypes.labelFor("unknown_future_type"))
        assertEquals("DKS VoIP Voice + Data", GateConnTypes.labelFor("dks_voip"))
        assertEquals("Local RS-232 (Web Serial)", GateConnTypes.labelFor("local_serial"))

        val add = json.encodeToString(
            AddGateRequest.serializer(),
            AddGateRequest("2145550100", "1234", "op", "pw", connType = "dks_voip")
        )
        assertTrue(add.contains("\"connType\":\"dks_voip\""))
        val loginNoChange = json.encodeToString(
            GateLoginUpdateRequest.serializer(),
            GateLoginUpdateRequest(dksUser = "op")
        )
        assertFalse(loginNoChange.contains("connType"))
        val loginChange = json.encodeToString(
            GateLoginUpdateRequest.serializer(),
            GateLoginUpdateRequest(dksUser = "op", connType = "im_server_modem")
        )
        assertTrue(loginChange.contains("\"connType\":\"im_server_modem\""))
    }

    @Test
    fun sessionTransportsParseAndDefaultToNull() {
        val bare = json.decodeFromString<SessionResponse>("""{"loggedIn":true}""")
        assertNull(bare.transports)

        val session = json.decodeFromString<SessionResponse>(
            """{"loggedIn":true,"transports":{"networkEnabled":true,"allowedPorts":[1040,1041],"serialEnabled":false}}"""
        )
        val transports = session.transports
        val actualTransports = checkNotNull(transports) { "Expected transports info" }
        assertTrue(actualTransports.networkEnabled)
        assertEquals(listOf(1040, 1041), transports.allowedPorts)
        assertFalse(transports.serialEnabled)

        val partial = json.decodeFromString<TransportsInfo>("""{"serialEnabled":true}""")
        assertEquals(TransportsInfo(networkEnabled = false, allowedPorts = emptyList(), serialEnabled = true), partial)
    }

    @Test
    fun directConnTypesExposeMetadataAndSelectableFiltering() {
        for (id in listOf(GateConnTypes.NETWORK_TCP, GateConnTypes.RS232)) {
            val option = GateConnTypes.optionFor(id)
            assertEquals(id, option.id)
            assertTrue(GateConnTypes.isDirect(id))
        }
        assertEquals("Network (TCP)", GateConnTypes.labelFor("network_tcp"))
        assertEquals("RS-232 Direct", GateConnTypes.labelFor("rs232"))
        assertFalse(GateConnTypes.isDirect(GateConnTypes.DKS_VOIP))
        assertFalse(GateConnTypes.isDirect(null))
        assertEquals(1040, GateConnTypes.DEFAULT_NET_PORT)
        assertEquals(19200, GateConnTypes.DEFAULT_SERIAL_BAUD)
        assertEquals(listOf(9600, 19200), GateConnTypes.SERIAL_BAUDS)

        val soapOnly = listOf("dks_cellular", "dks_data_ip", "dks_voip", "im_server_modem")
        val allTypes = GateConnTypes.options.map { it.id }
        assertTrue(GateConnTypes.selectableOptions(null).isEmpty())
        assertEquals(
            listOf(GateConnTypes.RS232),
            GateConnTypes.selectableOptions(null, current = GateConnTypes.RS232).map {
                it.id
            }
        )
        assertEquals(soapOnly, GateConnTypes.selectableOptions(null, allowedConnTypes = allTypes).map { it.id })
        assertEquals(
            soapOnly,
            GateConnTypes.selectableOptions(TransportsInfo(), allowedConnTypes = allTypes).map {
                it.id
            }
        )
        assertEquals(
            soapOnly + "network_tcp",
            GateConnTypes.selectableOptions(TransportsInfo(networkEnabled = true), allowedConnTypes = allTypes).map {
                it.id
            }
        )
        assertEquals(
            soapOnly + "rs232",
            GateConnTypes.selectableOptions(TransportsInfo(serialEnabled = true), allowedConnTypes = allTypes).map {
                it.id
            }
        )
        assertEquals(
            soapOnly + "rs232",
            GateConnTypes.selectableOptions(null, current = GateConnTypes.RS232, allowedConnTypes = allTypes).map {
                it.id
            }
        )

        val gate = json.decodeFromString<GateInfoDto>(
            """{"phoneNumber":"9001234567",${capsWireFields(connType = "rs232")},"openableRelays":[0,1,2]}"""
        )
        assertTrue(GateConnTypes.liveRelaysAvailable(gate.capabilities, null))
    }

    @Test
    fun directLinkRequestsAndLoginEncodeOnlyRelevantFields() {
        val tcp = json.parseToJsonElement(
            json.encodeToString(
                AddGateRequest.serializer(),
                AddGateRequest(masterCode = "1234", connType = "network_tcp", netHost = "10.0.0.5", netPort = 1040)
            )
        ).jsonObject
        assertEquals("10.0.0.5", tcp["netHost"]?.jsonPrimitive?.content)
        assertEquals(1040, tcp["netPort"]?.jsonPrimitive?.int)
        assertFalse(tcp.containsKey("phoneNumber"))
        assertFalse(tcp.containsKey("dksUser"))
        assertFalse(tcp.containsKey("dksPassword"))

        val dual = json.parseToJsonElement(
            json.encodeToString(
                AddGateRequest.serializer(),
                AddGateRequest(masterCode = "1234", dksUser = "op", dksPassword = "pw", dksPhone = "2145550199")
            )
        ).jsonObject
        assertEquals("2145550199", dual["dksPhone"]?.jsonPrimitive?.content)
        assertFalse(dual.containsKey("phoneNumber"))

        val update = json.parseToJsonElement(
            json.encodeToString(
                GateLoginUpdateRequest.serializer(),
                GateLoginUpdateRequest(connType = "rs232", serialDevice = "/dev/ttyUSB0", serialBaud = 19200)
            )
        ).jsonObject
        assertEquals(setOf("connType", "serialDevice", "serialBaud"), update.keys)
        assertEquals(19200, update["serialBaud"]?.jsonPrimitive?.int)

        val login = json.decodeFromString<GateLoginDto>(
            """
            {"dksUser":"","dksPasswordSet":false,${capsWireFields(connType = "network_tcp")},
             "netHost":"gate.example.test","netPort":1041}
            """.trimIndent()
        )
        assertEquals(GateConnTypes.NETWORK_TCP, login.connType)
        assertEquals("gate.example.test", login.netHost)
        assertEquals(1041, login.netPort)
        assertNull(login.serialDevice)
        assertNull(login.dksPhone)
    }

    @Test
    fun localSerialConnTypeDecodesCleanlyAndMarksServerInitiatedFalse() {
        val gate = json.decodeFromString<GateInfoDto>(
            """
            {"phoneNumber":"9000001","siteName":"Shop Gate",${capsWireFields(
                connType = "local_serial",
                liveRelays = false,
                serverInitiated = false
            )},"openableRelays":[0,1,2]}
            """.trimIndent()
        )
        assertEquals(GateConnTypes.LOCAL_SERIAL, gate.connType)
        assertEquals("Local RS-232 (Web Serial)", GateConnTypes.labelFor(gate.connType))
        assertEquals(GateConnTypes.LOCAL_SERIAL, GateConnTypes.optionFor(gate.connType).id)
        assertTrue(GateConnTypes.isClient(gate.connType))
        assertFalse(GateConnTypes.isDirect(gate.connType))
        assertFalse(gate.capabilities.liveRelays)
        assertTrue(gate.capabilities.fullImageSync)
        assertFalse(gate.capabilities.incrementalTransactions)
        assertFalse(gate.capabilities.serverInitiated)
        assertFalse(gate.supportsServerInitiated)
        assertFalse(GateConnTypes.liveRelaysAvailable(gate.capabilities, null))

        // Even if serverInitiated is true for a local_serial gate, supportsServerInitiated must be false.
        val localWithFlag = json.decodeFromString<GateInfoDto>(
            """{"phoneNumber":"9000002",${capsWireFields(
                connType = "local_serial",
                liveRelays = false,
                serverInitiated = true
            )},"openableRelays":[]}"""
        )
        assertEquals(GateConnTypes.LOCAL_SERIAL, localWithFlag.connType)
        assertFalse(localWithFlag.supportsServerInitiated)

        // Partial capabilities normalize omitted fields to restricted defaults; explicit serverInitiated=true decodes cleanly.
        val partialGate = json.decodeFromString<GateInfoDto>(
            """{"phoneNumber":"2145550100","connType":"dks_cellular","systemFamily":"series30","openableRelays":[],"capabilities":{"liveRelays":true,"fullImageSync":false,"incrementalTransactions":false}}"""
        )
        assertTrue(partialGate.capabilities.liveRelays)
        assertFalse(partialGate.capabilities.serverInitiated)
        assertFalse(partialGate.supportsServerInitiated)
        assertFalse(partialGate.capabilities.writesEnabled)
        assertTrue(partialGate.capabilities.serialBauds.isEmpty())
        val cellular = json.decodeFromString<GateInfoDto>(
            """{"phoneNumber":"2145550100",${capsWireFields(
                connType = "dks_cellular",
                fullImageSync = false
            )},"openableRelays":[0,1,2]}"""
        )
        assertTrue(cellular.capabilities.serverInitiated)
        assertTrue(cellular.supportsServerInitiated)

        // Add Gate never offers local_serial on mobile; Gate Login includes it only when already current.
        val allTransports = TransportsInfo(networkEnabled = true, serialEnabled = true)
        assertFalse(
            GateConnTypes.selectableOptions(allTransports, allowedConnTypes = GateConnTypes.options.map { it.id })
                .any { it.id == GateConnTypes.LOCAL_SERIAL }
        )
        assertTrue(
            GateConnTypes.selectableOptions(null, current = GateConnTypes.LOCAL_SERIAL)
                .any { it.id == GateConnTypes.LOCAL_SERIAL }
        )
    }

    @Test
    fun decodesBridgeAdminStatusWithNullLastResultAndCrash() {
        val status = json.decodeFromString<BridgeAdminStatus>(
            """{"firmware":"1.0.0","crash":null,"radio":{"state":"ok","profileVerified":true,"lastResult":null}}"""
        )
        assertNull(status.radio.lastResult)
        assertNull(status.crash)
        assertEquals("ok", status.radio.state)
    }

    @Test
    fun decodesGithubBridgeOtaLatestWithNullReleaseUrl() {
        val latest = json.decodeFromString<GithubBridgeOtaLatest>(
            """{"repo":"o/r","tag":"v1","version":"1","releaseUrl":null}"""
        )
        assertNull(latest.releaseUrl)
        assertEquals("v1", latest.tag)
    }
}
