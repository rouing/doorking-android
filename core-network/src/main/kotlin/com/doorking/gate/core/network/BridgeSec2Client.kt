package com.doorking.gate.core.network

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Failure during the Security 2 handshake or while sealing/opening a payload. */
class Sec2Exception(message: String) : Exception(message)

/** Decoded Protocomm `SessionData` carrying a Security 2 payload. */
sealed interface Sec2Message {
    data class Cmd0(val username: ByteArray, val clientPubkey: ByteArray) : Sec2Message
    data class Resp0(val status: Int, val devicePubkey: ByteArray, val deviceSalt: ByteArray) : Sec2Message
    data class Cmd1(val clientProof: ByteArray) : Sec2Message
    data class Resp1(val status: Int, val deviceProof: ByteArray, val deviceNonce: ByteArray) : Sec2Message
}

/**
 * AES-256-GCM channel with the ESP-IDF `patch_ver = 1` nonce: a single 12-byte IV shared by both
 * directions whose big-endian counter in bytes 8..11 advances by one after every operation.
 */
class Sec2Cipher(sessionKey: ByteArray, initialNonce: ByteArray) {
    private val key = sessionKey.copyOf()
    private val iv = initialNonce.copyOf()
    private var closed = false

    init {
        require(key.size == BridgeSec2Client.KEY_BYTES) {
            "Sec2 session key must be ${BridgeSec2Client.KEY_BYTES} bytes"
        }
        require(iv.size == BridgeSec2Client.NONCE_BYTES) { "Sec2 nonce must be ${BridgeSec2Client.NONCE_BYTES} bytes" }
        require(BridgeSec2Client.nonceCounter(iv) != 0L) { "Sec2 initial nonce counter must not be 0" }
    }

    @Synchronized
    fun encrypt(plaintext: ByteArray): ByteArray = run(Cipher.ENCRYPT_MODE, plaintext)

    @Synchronized
    fun decrypt(ciphertextWithTag: ByteArray): ByteArray {
        if (ciphertextWithTag.size < GCM_TAG_BYTES + 1) throw Sec2Exception("sec2_invalid_payload")
        return run(Cipher.DECRYPT_MODE, ciphertextWithTag)
    }

    @Synchronized
    fun close() {
        closed = true
        key.fill(0)
        iv.fill(0)
    }

    private fun run(mode: Int, input: ByteArray): ByteArray {
        if (closed) throw Sec2Exception("Security 2 session is closed.")
        val nonce = BridgeSec2Client.takeAndIncrementNonce(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BYTES * 8, nonce))
        return try {
            cipher.doFinal(input)
        } catch (e: java.security.GeneralSecurityException) {
            close()
            throw Sec2Exception("sec2_crypto_failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val GCM_TAG_BYTES = 16
    }
}

/**
 * Pure Kotlin Protocomm Security 2 client: SRP6a `ESP_NG_3072` (`g = 5`, SHA-512) + AES-256-GCM
 * (`patch_ver = 1`) with minimal `SessionData` / `Sec2Payload` protobuf framing. Mirrors
 * `web-ui/src/bridge/sec2.ts` and ESP-IDF `protocomm_security2`.
 *
 * Usage: send [buildCmd0], pass the reply to [processResp0], send the returned bytes, then pass the
 * reply to [processResp1] to obtain the [Sec2Cipher]. Instances are single-use and not thread-safe.
 *
 * @param clientPrivateA fixed SRP private value; production callers leave it null for a random one.
 */
// Callers must run construction and the SRP handshake on Dispatchers.Default.
class BridgeSec2Client(
    private val username: String,
    private val password: String,
    clientPrivateA: BigInteger? = null,
    random: SecureRandom = SecureRandom()
) {
    private val userBytes = username.toByteArray(Charsets.UTF_8)
    private val a: BigInteger = (clientPrivateA ?: BigInteger(1, ByteArray(32).also(random::nextBytes)))
        .mod(N)
        .let { if (it.signum() == 0) BigInteger.ONE else it }
    private val aBytes: ByteArray = toBytes(G.modPow(a, N), SRP_BYTE_LEN)

    private var sessionKey: ByteArray? = null
    private var expectedM2: ByteArray? = null

    fun buildCmd0(): ByteArray = encodeCmd0(userBytes, aBytes)

    fun processResp0(resp0: ByteArray): ByteArray {
        val msg = decodeMessage(resp0) as? Sec2Message.Resp0
        if (msg == null || msg.status != 0 || msg.devicePubkey.isEmpty()) throw Sec2Exception("sec2_resp0_failed")
        val b = fromBytes(msg.devicePubkey)
        if (b.mod(N).signum() == 0) throw Sec2Exception("sec2_invalid_B")
        val bPad = toBytes(b, SRP_BYTE_LEN)
        val u = fromBytes(sha512(aBytes, bPad))
        if (u.signum() == 0) throw Sec2Exception("sec2_invalid_u")
        val k = fromBytes(sha512(N_BYTES, G_BYTES))
        val inner = sha512("$username:$password".toByteArray(Charsets.UTF_8))
        val kHash: ByteArray
        try {
            val x = fromBytes(sha512(msg.deviceSalt, inner))
            val gx = G.modPow(x, N)
            val base = b.subtract(k.multiply(gx).mod(N)).mod(N)
            val s = base.modPow(a.add(u.multiply(x)), N)
            kHash = sha512(toBytes(s, 0))
        } finally {
            inner.fill(0)
        }
        try {
            val hn = sha512(N_BYTES)
            val hg = sha512(G_BYTES)
            val hng = ByteArray(hn.size) { (hn[it].toInt() xor hg[it].toInt()).toByte() }
            val m1 = sha512(hng, sha512(userBytes), msg.deviceSalt, aBytes, msg.devicePubkey, kHash)
            expectedM2 = sha512(aBytes, m1, kHash)
            sessionKey = kHash.copyOfRange(0, KEY_BYTES)
            return encodeCmd1(m1).also { m1.fill(0) }
        } finally {
            kHash.fill(0)
        }
    }

    fun processResp1(resp1: ByteArray): Sec2Cipher {
        val key = sessionKey
        val m2 = expectedM2
        if (key == null || m2 == null) throw Sec2Exception("sec2_handshake_out_of_order")
        // Single-use: wipe the handshake secrets whatever the outcome so a repeat call is rejected.
        sessionKey = null
        expectedM2 = null
        try {
            val msg = decodeMessage(resp1) as? Sec2Message.Resp1
            if (msg == null || msg.status != 0 ||
                !MessageDigest.isEqual(msg.deviceProof, m2) || msg.deviceNonce.size != NONCE_BYTES
            ) {
                throw Sec2Exception("sec2_auth_failed")
            }
            return Sec2Cipher(key, msg.deviceNonce)
        } finally {
            key.fill(0)
            m2.fill(0)
        }
    }

    companion object {
        private const val N_HEX =
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74" +
                "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437" +
                "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
                "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05" +
                "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
                "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
                "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
                "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33" +
                "A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7" +
                "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864" +
                "D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E2" +
                "08E24FA074E5AB3143DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF"

        val N: BigInteger = BigInteger(N_HEX, 16)
        val G: BigInteger = BigInteger.valueOf(5)
        const val SRP_BYTE_LEN = 384
        const val NONCE_BYTES = 12
        const val KEY_BYTES = 32

        private val N_BYTES = toBytes(N, SRP_BYTE_LEN)
        private val G_BYTES = toBytes(G, SRP_BYTE_LEN)

        /** Unsigned big-endian bytes left-padded (or left-truncated) to [length]; 0 means minimal length. */
        fun toBytes(value: BigInteger, length: Int = SRP_BYTE_LEN): ByteArray {
            require(value.signum() >= 0) { "value must be non-negative" }
            val raw = value.toByteArray().let {
                if (it.size > 1 &&
                    it[0].toInt() == 0
                ) {
                    it.copyOfRange(1, it.size)
                } else {
                    it
                }
            }
            return when {
                length == 0 || raw.size == length -> raw
                raw.size > length -> raw.copyOfRange(raw.size - length, raw.size)
                else -> ByteArray(length).also { raw.copyInto(it, length - raw.size) }
            }
        }

        fun fromBytes(bytes: ByteArray): BigInteger = if (bytes.isEmpty()) BigInteger.ZERO else BigInteger(1, bytes)

        fun sha512(vararg parts: ByteArray): ByteArray {
            val md = MessageDigest.getInstance("SHA-512")
            parts.forEach(md::update)
            return md.digest()
        }

        internal fun nonceCounter(iv: ByteArray): Long =
            ((iv[8].toLong() and 0xFF) shl 24) or ((iv[9].toLong() and 0xFF) shl 16) or
                ((iv[10].toLong() and 0xFF) shl 8) or (iv[11].toLong() and 0xFF)

        /** Returns a copy of [iv] and advances its big-endian 32-bit counter (bytes 8..11) by one. */
        fun takeAndIncrementNonce(iv: ByteArray): ByteArray {
            require(iv.size == NONCE_BYTES) { "Sec2 nonce must be $NONCE_BYTES bytes" }
            val counter = nonceCounter(iv)
            if (counter == 0L) throw Sec2Exception("Sec2 nonce counter must not be 0")
            val current = iv.copyOf()
            val next = (counter + 1) and 0xFFFFFFFFL
            iv[8] = (next shr 24).toByte()
            iv[9] = (next shr 16).toByte()
            iv[10] = (next shr 8).toByte()
            iv[11] = next.toByte()
            return current
        }

        // --- Minimal protobuf for SessionData / Sec2Payload ---

        private fun ByteArrayOutputStream.varint(n: Long) {
            var v = n
            while (v >= 0x80) {
                write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            write(v.toInt())
        }

        private fun bytesField(num: Int, data: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            varint(((num shl 3) or 2).toLong())
            varint(data.size.toLong())
            write(data)
        }.toByteArray()

        private fun enumField(num: Int, value: Int): ByteArray = if (value == 0) {
            ByteArray(0)
        } else {
            ByteArrayOutputStream().apply {
                varint((num shl 3).toLong())
                varint(value.toLong())
            }.toByteArray()
        }

        fun encodeCmd0(username: ByteArray, clientPubkey: ByteArray): ByteArray {
            val sc0 = bytesField(1, username) + bytesField(2, clientPubkey)
            val sec2 = bytesField(20, sc0)
            return enumField(2, 2) + bytesField(12, sec2)
        }

        fun encodeCmd1(clientProof: ByteArray): ByteArray {
            val sec2 = enumField(1, 2) + bytesField(22, bytesField(1, clientProof))
            return enumField(2, 2) + bytesField(12, sec2)
        }

        private fun decodeFields(buf: ByteArray): Map<Int, Any> {
            val fields = HashMap<Int, Any>()
            var pos = 0

            fun readVarint(): Long {
                var value = 0L
                var shift = 0
                while (pos < buf.size) {
                    val b = buf[pos++].toInt() and 0xFF
                    value = value or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return value
                    shift += 7
                    if (shift > 56) throw Sec2Exception("Protobuf varint overflow")
                }
                throw Sec2Exception("Truncated protobuf varint")
            }

            while (pos < buf.size) {
                val tag = readVarint()
                val field = (tag ushr 3).toInt()
                if (field == 0) throw Sec2Exception("Invalid protobuf field 0")
                when (val wire = (tag and 7).toInt()) {
                    0 -> fields[field] = readVarint()

                    1 -> {
                        if (pos + 8 > buf.size) throw Sec2Exception("Truncated fixed64 field")
                        pos += 8
                    }

                    2 -> {
                        val len = readVarint()
                        if (len > buf.size - pos) throw Sec2Exception("Truncated length-delimited field")
                        fields[field] = buf.copyOfRange(pos, pos + len.toInt())
                        pos += len.toInt()
                    }

                    5 -> {
                        if (pos + 4 > buf.size) throw Sec2Exception("Truncated fixed32 field")
                        pos += 4
                    }

                    else -> throw Sec2Exception("Unsupported protobuf wire type $wire")
                }
            }
            return fields
        }

        private fun Map<Int, Any>.bytes(key: Int): ByteArray = this[key] as? ByteArray ?: ByteArray(0)

        private fun Map<Int, Any>.int(key: Int): Int = (this[key] as? Long)?.toInt() ?: 0

        fun decodeMessage(buf: ByteArray): Sec2Message {
            val session = decodeFields(buf)
            val secVer = session.int(2)
            if (secVer != 2) throw Sec2Exception("Unexpected SessionData sec_ver: $secVer")
            val sec2 =
                decodeFields(session[12] as? ByteArray ?: throw Sec2Exception("Missing Sec2Payload in SessionData"))
            val msg = sec2.int(1)
            val inner = sec2[20 + msg] as? ByteArray
            if (inner == null || msg !in 0..3) throw Sec2Exception("Unsupported or malformed Sec2Payload msg=$msg")
            val f = decodeFields(inner)
            return when (msg) {
                0 -> Sec2Message.Cmd0(f.bytes(1), f.bytes(2))
                1 -> Sec2Message.Resp0(f.int(1), f.bytes(2), f.bytes(3))
                2 -> Sec2Message.Cmd1(f.bytes(1))
                else -> Sec2Message.Resp1(f.int(1), f.bytes(2), f.bytes(3))
            }
        }
    }
}
