package com.doorking.gate.core.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeBleProtocolTest {

    @Test
    fun uuidsAndAttPayloadSizingMatchFirmware() {
        assertEquals("d9a40000-7b3c-4f2e-9a1d-6c8e5f102b00", BridgeBleProtocol.SERVICE_UUID.toString())
        assertEquals("d9a40001-7b3c-4f2e-9a1d-6c8e5f102b00", BridgeBleProtocol.INFO_CHAR_UUID.toString())
        assertEquals("d9a40002-7b3c-4f2e-9a1d-6c8e5f102b00", BridgeBleProtocol.CONTROL_CHAR_UUID.toString())
        assertEquals("d9a40003-7b3c-4f2e-9a1d-6c8e5f102b00", BridgeBleProtocol.OTA_CHAR_UUID.toString())
        assertEquals("00002902-0000-1000-8000-00805f9b34fb", BridgeBleProtocol.CCCD_UUID.toString())

        assertEquals(20, bleAttPayloadSize(23))
        assertEquals(20, bleAttPayloadSize(18))
        assertEquals(244, bleAttPayloadSize(247))
        assertEquals(512, bleAttPayloadSize(517))
        assertEquals(512, bleAttPayloadSize(1024))
    }

    @Test
    fun ndjsonChunkingAndReassemblyHandlesSplitsAndOverflow() {
        val chunks = chunkBlePlainWrite("""{"op":"info"}""", maxChunkBytes = 5)
        assertTrue(chunks.all { it.size <= 5 })
        assertEquals(0x0A.toByte(), chunks.last().last())

        val reassembler = BleNdjsonReassembler(maxBytes = 64)
        val out = mutableListOf<String>()
        for (c in chunks) {
            out += reassembler.push(c)
        }
        assertEquals(listOf("""{"op":"info"}"""), out)
        assertTrue(reassembler.isEmpty)

        // CRLF + multi-line in single push
        val two = reassembler.push("{\"a\":1}\r\n{\"b\":2}\n".toByteArray())
        assertEquals(listOf("{\"a\":1}", "{\"b\":2}"), two)

        val err = assertThrows(BridgeBleException::class.java) {
            reassembler.push(ByteArray(65) { 'a'.code.toByte() })
        }
        assertEquals("request_too_large", err.code)
        assertTrue(reassembler.isEmpty)
    }

    @Test
    fun sec2FrameEncodeDecodeAndReassembly() {
        val payload = ByteArray(300) { (it and 0xFF).toByte() }
        val frame = encodeBleSec2Frame(BridgeBleProtocol.CHAN_SEC2_CMD, payload)
        assertEquals(303, frame.size)
        assertEquals(0x02.toByte(), frame[0])
        assertEquals(0x01.toByte(), frame[1])
        assertEquals(0x2C.toByte(), frame[2])

        val decoded = decodeBleSec2Frame(frame)
        assertEquals(BridgeBleProtocol.CHAN_SEC2_CMD, decoded.channel)
        assertArrayEquals(payload, decoded.payload)

        // Chunked + two back-to-back frames
        val frame1 = encodeBleSec2Frame(BridgeBleProtocol.CHAN_SEC2_SESSION, byteArrayOf(1, 2, 3))
        val frame2 = encodeBleSec2Frame(BridgeBleProtocol.CHAN_SEC2_CMD, byteArrayOf(4, 5, 6, 7))
        val combined = frame1 + frame2
        val reassembler = BleSec2FrameReassembler()
        val collected = mutableListOf<BleSec2Frame>()
        for (chunk in chunkBleBytes(combined, 2)) {
            collected += reassembler.push(chunk)
        }
        assertEquals(2, collected.size)
        assertArrayEquals(byteArrayOf(1, 2, 3), collected[0].payload)
        assertArrayEquals(byteArrayOf(4, 5, 6, 7), collected[1].payload)
        assertTrue(reassembler.isEmpty)

        // Reject bad channel & oversized frame
        assertThrows(IllegalArgumentException::class.java) { encodeBleSec2Frame(0x03, byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { encodeBleSec2Frame(0x01, ByteArray(2046)) }
        val badErr = assertThrows(BridgeBleException::class.java) { reassembler.push(byteArrayOf(0x09, 0x00, 0x01, 0x42)) }
        assertEquals("sec2_invalid_payload", badErr.code)
    }

    @Test
    fun bleOtaMtuGuardChunkClampingPacketEncodingAndWindowAckTracker() {
        assertFalse(isBleOtaMtuSupported(23))
        assertFalse(isBleOtaMtuSupported(39))
        assertTrue(isBleOtaMtuSupported(40))

        val mtuErr = assertThrows(BridgeBleException::class.java) { bleOtaChunkSize(23) }
        assertEquals("mtu_too_small", mtuErr.code)
        assertThrows(BridgeBleException::class.java) { bleOtaChunkSize(39) }

        assertEquals(33, bleOtaChunkSize(40))
        assertEquals(240, bleOtaChunkSize(247))
        assertEquals(496, bleOtaChunkSize(517))
        assertEquals(256, bleOtaChunkSize(517, maxChunk = 256))
        assertEquals(16, bleOtaChunkSize(40, maxChunk = 10))

        val pkt = encodeBleOtaPacket(0x12345678L, byteArrayOf(0xAA.toByte(), 0xBB.toByte()))
        assertArrayEquals(
            byteArrayOf(0x78, 0x56, 0x34, 0x12, 0xAA.toByte(), 0xBB.toByte()),
            pkt,
        )

        // 16 KiB window ACK tracker: total 40,000 bytes
        val tracker = BleOtaWindowTracker(totalBytes = 40_000L)
        assertFalse(tracker.shouldAwaitAck(496L))
        assertFalse(tracker.shouldAwaitAck(16_383L))
        assertTrue(tracker.shouldAwaitAck(16_384L))
        tracker.onAckReceived(16_384L)
        assertEquals(1L, tracker.lastAckedWindow)

        assertFalse(tracker.shouldAwaitAck(20_000L))
        assertFalse(tracker.shouldAwaitAck(32_767L))
        assertTrue(tracker.shouldAwaitAck(32_768L))
        tracker.onAckReceived(32_768L)
        assertEquals(2L, tracker.lastAckedWindow)

        // Final EOF chunk (< next 16 KiB boundary) still requires ACK
        assertFalse(tracker.shouldAwaitAck(39_999L))
        assertTrue(tracker.shouldAwaitAck(40_000L))

        val okAck = parseBleOtaAck("""{"ok":true,"offset":16384}""")
        assertTrue(okAck.ok)
        assertEquals(16_384L, okAck.offset)

        val errAck = parseBleOtaAck("""{"ok":false,"error":"offset_mismatch","expectedOffset":16384}""")
        assertFalse(errAck.ok)
        assertEquals("offset_mismatch", errAck.error)
        assertEquals(16_384L, errAck.expectedOffset)
    }
}
