package com.doorking.gate.core.network

import com.doorking.gate.fakes.FakeSessionStorage
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GateSseClientTest {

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
    fun parseSseStreamHandlesEventsCommentsMultiLineDataAndDefaults() = runBlocking {
        val raw = buildString {
            append(": keepalive\n")
            append("\n")
            append("event: job\n")
            append("data: {\"job\":{\"state\":\"running\"}}\n")
            append("\n")
            append("event: status\n")
            append("data: {\"available\":false,\n")
            append("data: \"percent\":42}\n")
            append("\n")
            append("event: orphan-without-data\n")
            append("\n")
            append("data: plain message\n")
            append("data:  indented line\n")
            append("\n")
            append(": trailing comment\n")
            append("data: incomplete frame without blank line")
        }

        val events = mutableListOf<SseEvent>()
        parseSseStream(Buffer().writeUtf8(raw)) { ev ->
            events += ev
        }

        assertEquals(3, events.size)
        assertEquals(SseEvent("job", """{"job":{"state":"running"}}"""), events[0])
        assertEquals(SseEvent("status", "{\"available\":false,\n\"percent\":42}"), events[1])
        assertEquals(SseEvent("message", "plain message\n indented line"), events[2])
    }

    @Test
    fun streamGateEventsDecodesJobAndStatusFramesWithAuthAndBoundedTimeouts() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val token = "dks_${"a".repeat(64)}"
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = token)
        val events = AuthEventBus()
        val baseClient = ApiClientFactory.createOkHttp(storage, events)
        val mediaClient = ApiClientFactory.createMediaOkHttp(baseClient, storage, events)
        val sseClient = GateSseClient(baseClient = mediaClient, baseUrl = "$baseUrl/")

        assertEquals(55_000, sseClient.streamingClient.readTimeoutMillis)
        assertEquals(30_000, sseClient.streamingClient.pingIntervalMillis)

        val sseBody = buildString {
            append(": connected\n\n")
            append("event: job\n")
            append(
                "data: {\"job\":{\"state\":\"running\",\"what\":\"residents\",\"log\":[\"Receive: 50% complete\"]}}\n\n"
            )
            append("event: status\n")
            append(
                "data: {\"available\":false,\"busyReason\":\"pulling\",\"percent\":50,\"phase\":\"Receive\",\"cooldownSeconds\":0}\n\n"
            )
            append("event: gate\n")
            append(
                "data: {\"connType\":\"dks_cellular\",\"dkCloudEnabled\":true,\"capabilities\":{\"supportsDkCloud\":true}}\n\n"
            )
            append("event: unknown_future_event\n")
            append("data: {\"ignored\":true}\n\n")
            append("event: job\n")
            append(
                "data: {\"job\":{\"state\":\"done\",\"what\":\"residents\",\"log\":[\"Session Complete: Success\"]}}\n\n"
            )
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val received = withTimeout(5_000L) {
            sseClient.streamGateEvents("2145550100").toList()
        }

        assertEquals(4, received.size)
        val first = received[0] as GateStreamEvent.JobUpdate
        assertEquals("running", first.job.state)
        assertEquals("residents", first.job.what)

        val second = received[1] as GateStreamEvent.StatusUpdate
        assertFalse(second.status.available)
        assertEquals(50, second.status.percent)
        assertEquals("Receive", second.status.phase)

        val gateEvent = received[2] as GateStreamEvent.GateUpdate
        assertEquals("dks_cellular", gateEvent.gate.connType)
        assertTrue(gateEvent.gate.dkCloudEnabled)
        assertTrue(gateEvent.gate.capabilities.supportsDkCloud)

        val fourth = received[3] as GateStreamEvent.JobUpdate
        assertEquals("done", fourth.job.state)

        val req = server.takeRequest()
        assertEquals("/api/gates/2145550100/events", req.path)
        assertEquals("Bearer $token", req.getHeader("Authorization"))
        assertEquals("text/event-stream", req.getHeader("Accept"))
    }

    @Test
    fun streamPortalEventsDecodesStatusUpdates() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val token = "dks_${"b".repeat(64)}"
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = token)
        val events = AuthEventBus()
        val mediaClient = ApiClientFactory.createMediaOkHttp(
            ApiClientFactory.createOkHttp(storage, events),
            storage,
            events
        )
        val sseClient = GateSseClient(baseClient = mediaClient, baseUrl = "$baseUrl/")

        val sseBody = buildString {
            append(": keepalive\n\n")
            append("event: status\n")
            append(
                "data: {\"available\":false,\"busyReason\":\"sending\",\"percent\":75,\"phase\":\"Send\",\"cooldownSeconds\":0}\n\n"
            )
            append("event: status\n")
            append("data: {\"available\":true,\"cooldownSeconds\":15}\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val received = withTimeout(5_000L) {
            sseClient.streamPortalEvents("2145550100").toList()
        }

        assertEquals(2, received.size)
        assertFalse(received[0].available)
        assertEquals(75, received[0].percent)
        assertTrue(received[1].available)
        assertEquals(15, received[1].cooldownSeconds)

        val req = server.takeRequest()
        assertEquals("/api/portal/gates/2145550100/events", req.path)
        assertEquals("text/event-stream", req.getHeader("Accept"))
    }

    @Test
    fun cancellingCollectorImmediatelyCancelsUnderlyingSseCall() = runBlocking {
        val requestReceived = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestReceived.countDown()
                // Hold the stream open until the test releases it so we verify coroutine cancellation unblocks promptly.
                releaseServer.await(10, TimeUnit.SECONDS)
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(Buffer().writeUtf8(": keepalive\n\n"))
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"c".repeat(64)}")
        val events = AuthEventBus()
        val mediaClient = ApiClientFactory.createMediaOkHttp(
            ApiClientFactory.createOkHttp(storage, events),
            storage,
            events
        )
        val sseClient = GateSseClient(baseClient = mediaClient, baseUrl = "$baseUrl/")

        val startedAtMs = System.currentTimeMillis()
        val job = launch(Dispatchers.Default) {
            sseClient.streamPortalEvents("2145550100").collect { }
        }

        try {
            assertTrue(requestReceived.await(5, TimeUnit.SECONDS))
            withTimeout(3_000L) {
                job.cancelAndJoin()
            }
            val elapsedMs = System.currentTimeMillis() - startedAtMs
            assertTrue(
                "SSE collector must cancel promptly (took ${elapsedMs}ms)",
                job.isCancelled && elapsedMs < 3_000L
            )
        } finally {
            releaseServer.countDown()
        }
    }

    @Test
    fun non2xxSseResponseThrowsSseHttpExceptionWithStatusCode() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"d".repeat(64)}")
        val events = AuthEventBus()
        val mediaClient = ApiClientFactory.createMediaOkHttp(
            ApiClientFactory.createOkHttp(storage, events),
            storage,
            events
        )
        val sseClient = GateSseClient(baseClient = mediaClient, baseUrl = "$baseUrl/")

        server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))

        val failure = runCatching {
            sseClient.streamPortalEvents("2145550100").toList()
        }.exceptionOrNull()

        assertTrue("Expected SseHttpException, got $failure", failure is SseHttpException)
        assertEquals(404, (failure as SseHttpException).code)
    }

    @Test
    fun parseSseStreamRejectsPayloadsExceeding256KiB() = runBlocking {
        val oversized = "x".repeat(MAX_SSE_EVENT_BYTES + 1)
        val raw = "event: status\ndata: $oversized\n\n"

        val failure = runCatching {
            parseSseStream(Buffer().writeUtf8(raw)) { }
        }.exceptionOrNull()

        assertTrue("Expected IOException for oversized SSE event, got $failure", failure is IOException)
    }
}
