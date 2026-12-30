package com.doorking.gate.core.network

import java.io.IOException
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GateSseClientTest {

    @Test
    fun parseSseStreamHandlesEventsCommentsCrlfAndCr() = runTest {
        val raw = buildString {
            append(": keepalive\r\n")
            append("\r\n")
            append("event: job\r")
            append("data: {\"ok\":true}\r")
            append("\r")
            append("data: line1\n")
            append("data: line2\n")
            append("\n")
            append("data: unterminated")
        }
        val events = mutableListOf<SseEvent>()
        parseSseStream(Buffer().writeUtf8(raw)) { events += it }

        assertEquals(
            listOf(
                SseEvent("job", """{"ok":true}"""),
                SseEvent("message", "line1\nline2")
            ),
            events
        )
    }

    @Test
    fun parseSseStreamRejectsSingleLineExceeding64KiB() = runTest {
        val oversized = "data: " + "a".repeat(MAX_SSE_LINE_BYTES) + "\n\n"
        val err = runCatching {
            parseSseStream(Buffer().writeUtf8(oversized)) {}
        }.exceptionOrNull()
        assertTrue("Expected IOException, got $err", err is IOException)
        assertTrue(err?.message.orEmpty().contains("line exceeded"))
    }

    @Test
    fun parseSseStreamRejectsCommentLineExceeding64KiB() = runTest {
        val oversized = ":" + "c".repeat(MAX_SSE_LINE_BYTES) + "\n\n"
        val err = runCatching {
            parseSseStream(Buffer().writeUtf8(oversized)) {}
        }.exceptionOrNull()
        assertTrue("Expected IOException, got $err", err is IOException)
        assertTrue(err?.message.orEmpty().contains("line exceeded"))
    }

    @Test
    fun parseSseStreamRejectsUnterminatedEofLineExceeding64KiB() = runTest {
        val oversized = "a".repeat(MAX_SSE_LINE_BYTES + 1)
        val err = runCatching {
            parseSseStream(Buffer().writeUtf8(oversized)) {}
        }.exceptionOrNull()
        assertTrue("Expected IOException, got $err", err is IOException)
        assertTrue(err?.message.orEmpty().contains("line exceeded"))
    }

    @Test
    fun parseSseStreamRejectsMultiLineEventExceeding256KiB() = runTest {
        val chunk = "x".repeat(32 * 1024)
        val body = buildString {
            repeat(9) {
                append("data: ")
                append(chunk)
                append('\n')
            }
            append('\n')
        }
        val err = runCatching {
            parseSseStream(Buffer().writeUtf8(body)) {}
        }.exceptionOrNull()
        assertTrue("Expected IOException, got $err", err is IOException)
        assertTrue(err?.message.orEmpty().contains("event exceeded"))
    }
}
