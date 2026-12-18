package com.doorking.gate.core.network

import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Typed BLE provisioning / OTA protocol error. */
class BridgeBleException(val code: String, message: String? = null) :
    Exception(message ?: "Bluetooth bridge error ($code)")

/**
 * Pure-Kotlin BLE GATT protocol constants, framing, MTU clamping, and 16 KiB window ACK tracking
 * matching `DKS-RS232-USB-BRIDGE/main/prov_ble.c` and `web-ui/src/bridge/web-bluetooth.ts`.
 */
object BridgeBleProtocol {
    const val BRIDGE_BLE_NAME_PREFIX = "DKS-Bridge-"

    val SERVICE_UUID: UUID = UUID.fromString("d9a40000-7b3c-4f2e-9a1d-6c8e5f102b00")
    val INFO_CHAR_UUID: UUID = UUID.fromString("d9a40001-7b3c-4f2e-9a1d-6c8e5f102b00")
    val CONTROL_CHAR_UUID: UUID = UUID.fromString("d9a40002-7b3c-4f2e-9a1d-6c8e5f102b00")
    val OTA_CHAR_UUID: UUID = UUID.fromString("d9a40003-7b3c-4f2e-9a1d-6c8e5f102b00")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val DEFAULT_MTU = 23
    const val MIN_OTA_MTU = 40
    const val MIN_ATT_PAYLOAD = 20
    const val MAX_ATT_PAYLOAD = 512

    const val CHAN_SEC2_SESSION: Byte = 0x01
    const val CHAN_SEC2_CMD: Byte = 0x02
    const val SEC2_MAX_FRAME_BYTES = 2048
    const val MAX_NDJSON_LINE_BYTES = 2048

    const val OTA_WINDOW_BYTES = 16_384
    const val OTA_MIN_CHUNK_BYTES = 16
    const val OTA_MAX_CHUNK_BYTES = 496

    const val COMMAND_TIMEOUT_MS = 8_000L
    const val SRP_TIMEOUT_MS = 15_000L
    const val OTA_BEGIN_TIMEOUT_MS = 15_000L
    const val OTA_ACK_TIMEOUT_MS = 10_000L
}

/** Computes the ATT write payload size for a negotiated BLE MTU (`maxOf(20, minOf(mtu - 3, 512))`). */
fun bleAttPayloadSize(mtu: Int): Int =
    maxOf(BridgeBleProtocol.MIN_ATT_PAYLOAD, minOf(mtu - 3, BridgeBleProtocol.MAX_ATT_PAYLOAD))

/** True when [mtu] meets the minimum 40-byte requirement for BLE OTA ACK notifications. */
fun isBleOtaMtuSupported(mtu: Int): Boolean = mtu >= BridgeBleProtocol.MIN_OTA_MTU

/** Guards that negotiated [mtu] is at least 40 bytes so 29-byte OTA ACK notifications are not truncated. */
fun requireBleOtaMtu(mtu: Int) {
    if (mtu < BridgeBleProtocol.MIN_OTA_MTU) {
        throw BridgeBleException(
            "mtu_too_small",
            "Bluetooth MTU ($mtu) is too small for OTA (minimum ${BridgeBleProtocol.MIN_OTA_MTU}).",
        )
    }
}

/**
 * Computes the BLE OTA chunk payload size `(mtu - 7).coerceIn(16, minOf(maxChunk, 496))`,
 * throwing [BridgeBleException] (`mtu_too_small`) if [mtu] is below 40.
 */
fun bleOtaChunkSize(mtu: Int, maxChunk: Int = BridgeBleProtocol.OTA_MAX_CHUNK_BYTES): Int {
    requireBleOtaMtu(mtu)
    val effectiveMax = if (maxChunk <= 0) BridgeBleProtocol.OTA_MAX_CHUNK_BYTES else maxChunk
    val upper = minOf(effectiveMax, BridgeBleProtocol.OTA_MAX_CHUNK_BYTES)
        .coerceAtLeast(BridgeBleProtocol.OTA_MIN_CHUNK_BYTES)
    return (mtu - 7).coerceIn(BridgeBleProtocol.OTA_MIN_CHUNK_BYTES, upper)
}

/** Splits [bytes] into slices of at most [maxChunkBytes]. */
fun chunkBleBytes(bytes: ByteArray, maxChunkBytes: Int = BridgeBleProtocol.MIN_ATT_PAYLOAD): List<ByteArray> {
    require(maxChunkBytes >= 1) { "maxChunkBytes must be at least 1" }
    if (bytes.isEmpty()) return emptyList()
    val out = ArrayList<ByteArray>((bytes.size + maxChunkBytes - 1) / maxChunkBytes)
    var offset = 0
    while (offset < bytes.size) {
        val end = minOf(offset + maxChunkBytes, bytes.size)
        out.add(bytes.copyOfRange(offset, end))
        offset = end
    }
    return out
}

/**
 * Encodes a UTF-8 NDJSON payload (appending `\n` if missing) and chunks it into `<= maxChunkBytes` pieces.
 */
fun chunkBlePlainWrite(
    payload: String,
    maxChunkBytes: Int = BridgeBleProtocol.MIN_ATT_PAYLOAD,
): List<ByteArray> = chunkBlePlainWrite(payload.toByteArray(Charsets.UTF_8), maxChunkBytes)

/**
 * Ensures [payload] ends with `\n` (`0x0A`) and chunks it into `<= maxChunkBytes` pieces.
 */
fun chunkBlePlainWrite(
    payload: ByteArray,
    maxChunkBytes: Int = BridgeBleProtocol.MIN_ATT_PAYLOAD,
): List<ByteArray> {
    require(maxChunkBytes >= 1) { "maxChunkBytes must be at least 1" }
    val terminated = if (payload.isEmpty() || payload[payload.size - 1] != 0x0A.toByte()) {
        ByteArray(payload.size + 1).also {
            payload.copyInto(it, 0)
            it[payload.size] = 0x0A.toByte()
        }
    } else {
        payload
    }
    return chunkBleBytes(terminated, maxChunkBytes)
}

/** Incrementally reassembles `\n`-delimited NDJSON lines from BLE Control notifications. */
class BleNdjsonReassembler(
    private val maxBytes: Int = BridgeBleProtocol.MAX_NDJSON_LINE_BYTES,
) {
    private val buffer = ByteArrayOutputStream()

    val isEmpty: Boolean
        get() = buffer.size() == 0

    fun reset() {
        buffer.reset()
    }

    fun push(chunk: ByteArray): List<String> {
        if (chunk.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        for (b in chunk) {
            if (b == 0x0A.toByte()) {
                val raw = buffer.toByteArray()
                buffer.reset()
                val trimmedLen = if (raw.isNotEmpty() && raw[raw.size - 1] == 0x0D.toByte()) {
                    raw.size - 1
                } else {
                    raw.size
                }
                lines.add(String(raw, 0, trimmedLen, Charsets.UTF_8))
            } else {
                if (buffer.size() + 1 > maxBytes) {
                    buffer.reset()
                    throw BridgeBleException("request_too_large")
                }
                buffer.write(b.toInt() and 0xFF)
            }
        }
        return lines
    }
}

/** Decoded 3-byte BLE Security 2 frame (`[channel: u8, len_be: u16, payload...]`). */
data class BleSec2Frame(
    val channel: Byte,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BleSec2Frame) return false
        return channel == other.channel && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * channel.toInt() + payload.contentHashCode()
}

/**
 * Encodes a BLE Security 2 frame: `[channel: u8 (0x01/0x02), len_be: u16, payload...]`
 * up to [BridgeBleProtocol.SEC2_MAX_FRAME_BYTES] (2048 B).
 */
fun encodeBleSec2Frame(channel: Byte, payload: ByteArray): ByteArray {
    require(channel == BridgeBleProtocol.CHAN_SEC2_SESSION || channel == BridgeBleProtocol.CHAN_SEC2_CMD) {
        "Invalid BLE Sec2 channel: ${channel.toInt() and 0xFF}"
    }
    require(payload.isNotEmpty()) { "BLE Sec2 frame payload must not be empty" }
    require(3 + payload.size <= BridgeBleProtocol.SEC2_MAX_FRAME_BYTES) {
        "BLE Sec2 frame (${3 + payload.size} B) exceeds ${BridgeBleProtocol.SEC2_MAX_FRAME_BYTES} B"
    }
    val out = ByteArray(3 + payload.size)
    out[0] = channel
    out[1] = ((payload.size ushr 8) and 0xFF).toByte()
    out[2] = (payload.size and 0xFF).toByte()
    payload.copyInto(out, 3)
    return out
}

/** Decodes a single complete 3-byte BLE Security 2 frame. */
fun decodeBleSec2Frame(frameBytes: ByteArray): BleSec2Frame {
    if (frameBytes.size < 4 || frameBytes.size > BridgeBleProtocol.SEC2_MAX_FRAME_BYTES) {
        throw BridgeBleException("sec2_invalid_payload")
    }
    val ch = frameBytes[0]
    if (ch != BridgeBleProtocol.CHAN_SEC2_SESSION && ch != BridgeBleProtocol.CHAN_SEC2_CMD) {
        throw BridgeBleException("sec2_invalid_payload")
    }
    val len = ((frameBytes[1].toInt() and 0xFF) shl 8) or (frameBytes[2].toInt() and 0xFF)
    if (len <= 0 || 3 + len != frameBytes.size) {
        throw BridgeBleException("sec2_invalid_payload")
    }
    return BleSec2Frame(ch, frameBytes.copyOfRange(3, frameBytes.size))
}

/** Incrementally reassembles 3-byte BLE Security 2 frames across GATT notifications. */
class BleSec2FrameReassembler {
    private var buf = ByteArray(0)

    val isEmpty: Boolean
        get() = buf.isEmpty()

    fun reset() {
        buf = ByteArray(0)
    }

    fun push(chunk: ByteArray): List<BleSec2Frame> {
        if (chunk.isEmpty()) return emptyList()
        val combined = ByteArray(buf.size + chunk.size)
        buf.copyInto(combined, 0)
        chunk.copyInto(combined, buf.size)
        buf = combined

        val frames = mutableListOf<BleSec2Frame>()
        var pos = 0
        while (buf.size - pos >= 3) {
            val channel = buf[pos]
            if (channel != BridgeBleProtocol.CHAN_SEC2_SESSION && channel != BridgeBleProtocol.CHAN_SEC2_CMD) {
                reset()
                throw BridgeBleException("sec2_invalid_payload")
            }
            val len = ((buf[pos + 1].toInt() and 0xFF) shl 8) or (buf[pos + 2].toInt() and 0xFF)
            if (len <= 0 || 3 + len > BridgeBleProtocol.SEC2_MAX_FRAME_BYTES) {
                reset()
                throw BridgeBleException("sec2_invalid_payload")
            }
            if (buf.size - pos < 3 + len) break
            frames.add(BleSec2Frame(channel, buf.copyOfRange(pos + 3, pos + 3 + len)))
            pos += 3 + len
        }
        if (pos > 0) {
            buf = if (pos >= buf.size) ByteArray(0) else buf.copyOfRange(pos, buf.size)
        }
        return frames
    }
}

/**
 * Encodes a BLE GATT OTA packet: `[offset_le32, payload...]`.
 */
fun encodeBleOtaPacket(offset: Long, payload: ByteArray): ByteArray {
    require(offset in 0L..0xFFFFFFFFL) { "OTA offset out of uint32 range: $offset" }
    require(payload.isNotEmpty()) { "OTA packet payload must not be empty" }
    val out = ByteArray(4 + payload.size)
    out[0] = (offset and 0xFFL).toByte()
    out[1] = ((offset ushr 8) and 0xFFL).toByte()
    out[2] = ((offset ushr 16) and 0xFFL).toByte()
    out[3] = ((offset ushr 24) and 0xFFL).toByte()
    payload.copyInto(out, 4)
    return out
}

/** Convenience overload for [Int] offsets. */
fun encodeBleOtaPacket(offset: Int, payload: ByteArray): ByteArray =
    encodeBleOtaPacket(offset.toLong(), payload)

/** Parsed JSON notification from the BLE OTA characteristic (`d9a40003`). */
data class BleOtaAck(
    val ok: Boolean,
    val offset: Long? = null,
    val error: String? = null,
    val expectedOffset: Long? = null,
)

/** Parses a JSON ACK notification sent by `prov_ble.c` on `d9a40003`. */
fun parseBleOtaAck(json: String): BleOtaAck {
    val obj = try {
        ApiClientFactory.json.parseToJsonElement(json.trim()) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: throw BridgeBleException("invalid_json")
    val ok = (obj["ok"] as? JsonPrimitive)?.booleanOrNull
        ?: throw BridgeBleException("invalid_json")
    return BleOtaAck(
        ok = ok,
        offset = (obj["offset"] as? JsonPrimitive)?.longOrNull,
        error = (obj["error"] as? JsonPrimitive)?.contentOrNull,
        expectedOffset = (obj["expectedOffset"] as? JsonPrimitive)?.longOrNull,
    )
}

/**
 * Tracks 16 KiB BLE OTA ACK windows matching `prov_ble.c` (`BLE_OTA_NOTIFY_STEP = 16384`)
 * and `web-bluetooth.ts` (`BLE_OTA_WINDOW_BYTES = 16384`).
 */
class BleOtaWindowTracker(
    val totalBytes: Long,
    val windowBytes: Int = BridgeBleProtocol.OTA_WINDOW_BYTES,
) {
    init {
        require(totalBytes > 0L) { "totalBytes must be positive" }
        require(windowBytes > 0) { "windowBytes must be positive" }
    }

    var lastAckedWindow: Long = 0L
        private set

    /** True when writing up to [newOffset] crosses a 16 KiB boundary or reaches EOF (`totalBytes`). */
    fun shouldAwaitAck(newOffset: Long): Boolean {
        val nextWindow = newOffset / windowBytes
        return nextWindow != lastAckedWindow || newOffset >= totalBytes
    }

    /** Records an ACK up to [ackedOffset] (advances [lastAckedWindow]). */
    fun onAckReceived(ackedOffset: Long) {
        lastAckedWindow = ackedOffset / windowBytes
    }
}
