package com.doorking.gate.core.network

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DoorkingApiEmptyPostTest {

    private lateinit var server: MockWebServer
    private lateinit var api: DoorkingApi
    private val recorded = mutableListOf<Triple<String, String?, String>>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val contentType = request.getHeader("Content-Type")
                val body = request.body.readUtf8()
                recorded += Triple("${request.method} ${request.path}", contentType, body)
                if (request.method == "POST" && contentType?.startsWith("application/json") != true) {
                    return MockResponse()
                        .setResponseCode(415)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"error":"JSON required"}""")
                }
                val reply = when (request.path) {
                    "/api/session/watch-token" ->
                        """{"token":"dks_watch_1","sessionId":"s1","expiresAt":"2027-03-22T12:00:00Z"}"""

                    "/api/gates/2145550100/users/alice/invite" ->
                        """{"users":[]}"""

                    "/api/gates/2145550100/bridges/b1/radio/recover" ->
                        """{"ok":true}"""

                    "/api/gates/2145550100/bridges/b1/local-user/reveal" ->
                        """{"ok":true,"username":"local","password":"secret"}"""

                    else -> "{}"
                }
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(reply)
            }
        }
        server.start()
        api = ApiClientFactory.createApi(OkHttpClient(), server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun allBodyLessPostEndpointsSendJsonContentTypeAndEmptyObjectBody() = runBlocking {
        api.mintWatchToken()
        api.resendGateUserInvite("2145550100", "alice")
        api.recoverBridgeRadio("2145550100", "b1")
        api.restartBridge("2145550100", "b1")
        api.revealBridgeLocalUser("2145550100", "b1")
        api.abortBridgeOta("2145550100", "b1")

        assertEquals(
            listOf(
                "POST /api/session/watch-token",
                "POST /api/gates/2145550100/users/alice/invite",
                "POST /api/gates/2145550100/bridges/b1/radio/recover",
                "POST /api/gates/2145550100/bridges/b1/restart",
                "POST /api/gates/2145550100/bridges/b1/local-user/reveal",
                "POST /api/gates/2145550100/bridges/b1/ota/abort"
            ),
            recorded.map { it.first }
        )
        for ((route, contentType, body) in recorded) {
            assertTrue(
                "Expected application/json on $route, got $contentType",
                contentType?.startsWith("application/json") == true
            )
            assertEquals("Expected {} body on $route", "{}", body)
        }
    }
}
