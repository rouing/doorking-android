package com.doorking.gate.core.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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

class HardeningDtosTest {

    private lateinit var server: MockWebServer
    private lateinit var api: DoorkingApi
    private val json: Json = ApiClientFactory.json

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiClientFactory.createApi(OkHttpClient(), server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun shareGateHandles200UpdateAnd202InviteAndRoundTripsNewFields() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"users":[],"invited":false}""")
        )
        val updated = api.shareGate("2145550100", ShareGateRequest("alice", "editor"))
        assertEquals(200, updated.code())
        assertEquals(false, updated.body()?.invited)
        assertNull(updated.body()?.shareInvite)

        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(
                    """{
                        "users":[],
                        "invited":true,
                        "shareInvite":{
                            "id":"inv-1",
                            "phone":"2145550100",
                            "targetUsername":"bob",
                            "role":"readonly",
                            "portalCode":null,
                            "invitedBy":"alice",
                            "invitedByKind":"user",
                            "status":"pending",
                            "createdAt":"2026-12-29T00:00:00Z",
                            "expiresAt":"2027-01-05T00:00:00Z",
                            "respondedAt":null
                        }
                    }"""
                )
        )
        val invited = api.shareGate("2145550100", ShareGateRequest("bob", "readonly"))
        assertEquals(202, invited.code())
        assertEquals(true, invited.body()?.invited)
        assertEquals("inv-1", invited.body()?.shareInvite?.id)
        assertEquals("pending", invited.body()?.shareInvite?.status)
    }

    @Test
    fun shareInviteManagementAndDeleteMeSendExpectedHttpMethodsAndBodies() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"invites":[]}"""))
        assertTrue(api.listGateShareInvites("2145550100").invites.isEmpty())
        assertEquals("/api/gates/2145550100/share-invites", server.takeRequest().path)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"invites":[]}"""))
        assertTrue(api.revokeGateShareInvite("2145550100", "inv-1").invites.isEmpty())
        val revokeReq = server.takeRequest()
        assertEquals("DELETE", revokeReq.method)
        assertEquals("/api/gates/2145550100/share-invites/inv-1", revokeReq.path)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"invites":[]}"""))
        assertTrue(api.listMyShareInvites().invites.isEmpty())
        assertEquals("/api/me/share-invites", server.takeRequest().path)

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"deleted":true}"""
            )
        )
        val delRes = api.deleteMe()
        assertEquals(200, delRes.code())
        assertEquals(true, delRes.body()?.deleted)
        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/me", delReq.path)
        assertEquals("""{"confirm":true}""", delReq.body.readUtf8())
    }

    @Test
    fun sessionMePrefsOtaAndApiErrorDecodeNewFieldsWithDefaults() {
        val session = json.decodeFromString<SessionResponse>(
            """{"loggedIn":true,"isServerAdmin":true,"pendingShareInviteCount":3}"""
        )
        assertTrue(session.isServerAdmin)
        assertEquals(3, session.pendingShareInviteCount)

        val me = json.decodeFromString<MeProfileDto>(
            """{"username":"alice","isServerAdmin":true,"pendingShareInviteCount":2}"""
        )
        assertTrue(me.isServerAdmin)
        assertEquals(2, me.pendingShareInviteCount)

        val prefs = json.decodeFromString<GatePrefsDto>(
            """{"features":{"floors":true,"elevators":false}}"""
        )
        assertNotNull(prefs.features)
        assertTrue(prefs.features?.floors == true)
        assertFalse(prefs.features?.elevators == true)

        val ota = json.decodeFromString<BridgeOtaRelease>(
            """{"id":"rel-1","gatePhone":"2145550100","source":"github"}"""
        )
        assertEquals("2145550100", ota.gatePhone)
        assertEquals("github", ota.source)

        val otaDefault = json.decodeFromString<BridgeOtaRelease>("""{"id":"rel-2"}""")
        assertNull(otaDefault.gatePhone)
        assertEquals("custom", otaDefault.source)

        val err = ApiClientFactory.parseApiErrorResponse(
            """{"error":"Re-login required","code":"REAUTH_REQUIRED","reauthProvider":true}"""
        )
        assertEquals("REAUTH_REQUIRED", err?.code)
        assertEquals(true, err?.reauthProvider)
        assertEquals(false, err?.strongRequired)
    }

    @Test
    fun updateGateUserDecodes200DirectUpdateAnd202InviteReply() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"users":[],"warning":"Email missing"}""")
        )
        val updated = api.updateGateUser("2145550100", "alice", UpdateGateUserRequest(role = "editor"))
        assertFalse(updated.invited)
        assertNull(updated.shareInvite)
        assertEquals("Email missing", updated.warning)

        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(
                    """{
                        "users":[],
                        "invited":true,
                        "shareInvite":{
                            "id":"inv-2",
                            "phone":"2145550100",
                            "targetUsername":"carol",
                            "role":"readonly",
                            "portalCode":null,
                            "invitedBy":"alice",
                            "invitedByKind":"user",
                            "status":"pending",
                            "createdAt":"2026-12-29T00:00:00Z",
                            "expiresAt":"2027-01-05T00:00:00Z",
                            "respondedAt":null
                        }
                    }"""
                )
        )
        val invited = api.updateGateUser("2145550100", "carol", UpdateGateUserRequest(role = "readonly"))
        assertTrue(invited.invited)
        assertEquals("inv-2", invited.shareInvite?.id)
    }

    @Test
    fun listBridgeOtaReleasesPassesOptionalGatePhoneQuery() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"releases":[]}"""))
        api.listBridgeOtaReleases(boardVariant = "p4-eth", gatePhone = "2145550100")
        assertEquals(
            "/api/admin/bridge-ota/releases?boardVariant=p4-eth&gatePhone=2145550100",
            server.takeRequest().path
        )
    }

    @Test
    fun uploadGlobalBridgeOtaReleasePostsToAdminEndpoint() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody("""{"release":{"id":"rel-global-1","version":"1.2.3","boardVariant":"p4-eth"}}""")
        )
        val reply = api.uploadGlobalBridgeOtaRelease(
            UploadGateBridgeOtaRequest(
                version = "1.2.3",
                boardVariant = "p4-eth",
                binaryBase64 = "AAECAw=="
            )
        )
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/admin/bridge-ota/releases", req.path)
        assertEquals("rel-global-1", reply.release.id)
    }
}
