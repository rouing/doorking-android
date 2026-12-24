package com.doorking.gate.core.network

import com.doorking.gate.core.network.BridgeSec2Client.Companion.G
import com.doorking.gate.core.network.BridgeSec2Client.Companion.N
import com.doorking.gate.core.network.BridgeSec2Client.Companion.SRP_BYTE_LEN
import com.doorking.gate.core.network.BridgeSec2Client.Companion.fromBytes
import com.doorking.gate.core.network.BridgeSec2Client.Companion.toBytes
import java.math.BigInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeSec2ClientTest {

    private val salt = ByteArray(16) { (it + 1).toByte() }
    private val nonce = ByteArray(12).also { it[11] = 1 }

    @Test
    fun srpGroupIs3072BitSafePrimeAndBytePaddingMatchesWeb() {
        assertEquals(3072, N.bitLength())
        assertEquals(BigInteger.valueOf(5), G)
        assertEquals(SRP_BYTE_LEN, toBytes(BigInteger.ONE).size)
        assertArrayEquals(byteArrayOf(1), toBytes(BigInteger.ONE, 0))
        assertArrayEquals(byteArrayOf(0), toBytes(BigInteger.ZERO, 0))
        assertArrayEquals(byteArrayOf(0, 0, 0x12, 0x34), toBytes(BigInteger.valueOf(0x1234), 4))
        assertArrayEquals(byteArrayOf(0x34, 0x56), toBytes(BigInteger.valueOf(0x123456), 2))
        assertEquals(BigInteger.ZERO, fromBytes(ByteArray(0)))
        assertEquals(BigInteger.valueOf(255), fromBytes(byteArrayOf(-1)))
    }

    @Test
    fun cmd0AndCmd1UseExpectedProtobufFraming() {
        val cmd0 = BridgeSec2Client.encodeCmd0("u".toByteArray(), byteArrayOf(1, 2))
        assertArrayEquals(
            byteArrayOf(0x10, 0x02, 0x62, 0x0A, 0xA2.toByte(), 0x01, 0x07, 0x0A, 0x01, 0x75, 0x12, 0x02, 0x01, 0x02),
            cmd0
        )
        val decoded0 = BridgeSec2Client.decodeMessage(cmd0) as Sec2Message.Cmd0
        assertArrayEquals("u".toByteArray(), decoded0.username)
        assertArrayEquals(byteArrayOf(1, 2), decoded0.clientPubkey)

        val cmd1 = BridgeSec2Client.encodeCmd1(byteArrayOf(9, 8, 7))
        assertArrayEquals(
            byteArrayOf(0x10, 0x02, 0x62, 0x0A, 0x08, 0x02, 0xB2.toByte(), 0x01, 0x05, 0x0A, 0x03, 9, 8, 7),
            cmd1
        )
        assertArrayEquals(byteArrayOf(9, 8, 7), (BridgeSec2Client.decodeMessage(cmd1) as Sec2Message.Cmd1).clientProof)
    }

    @Test
    fun decodeRejectsWrongSecVerTruncationAndUnknownPayload() {
        assertThrows(Sec2Exception::class.java) { BridgeSec2Client.decodeMessage(byteArrayOf(0x10, 0x01)) }
        assertThrows(Sec2Exception::class.java) {
            BridgeSec2Client.decodeMessage(byteArrayOf(0x10, 0x02, 0x62, 0x05, 0x01))
        }
        assertThrows(Sec2Exception::class.java) { BridgeSec2Client.decodeMessage(byteArrayOf(0x10, 0x02)) }
    }

    @Test
    fun nonceCounterIsBigEndianAndAdvancesPerOperation() {
        val iv = ByteArray(12).also {
            it[0] = 7
            it[11] = 0xFF.toByte()
        }
        val first = BridgeSec2Client.takeAndIncrementNonce(iv)
        assertEquals(0xFF.toByte(), first[11])
        assertEquals(0x00.toByte(), iv[11])
        assertEquals(0x01.toByte(), iv[10])
        assertEquals(7.toByte(), iv[0])

        val wrap = ByteArray(12).also {
            it[8] = -1
            it[9] = -1
            it[10] = -1
            it[11] = -1
        }
        BridgeSec2Client.takeAndIncrementNonce(wrap)
        assertEquals(0L, BridgeSec2Client.nonceCounter(wrap))
        assertThrows(Sec2Exception::class.java) { BridgeSec2Client.takeAndIncrementNonce(wrap) }
        assertThrows(IllegalArgumentException::class.java) { Sec2Cipher(ByteArray(32), ByteArray(12)) }
    }

    @Test
    fun handshakeDerivesSameKeyAsDeviceAndCipherRoundTrips() {
        val client =
            BridgeSec2Client("alice", "s3cret", clientPrivateA = BigInteger("abcdef0123456789abcdef0123456789", 16))
        val cmd0 = BridgeSec2Client.decodeMessage(client.buildCmd0()) as Sec2Message.Cmd0
        assertEquals(SRP_BYTE_LEN, cmd0.clientPubkey.size)

        val device = Sec2TestDevice("alice", "s3cret", salt)
        val m2 = device.verify(cmd0.username, cmd0.clientPubkey)

        val cmd1 = BridgeSec2Client.decodeMessage(client.processResp0(device.resp0())) as Sec2Message.Cmd1
        assertArrayEquals(device.m1, cmd1.clientProof)

        val clientCipher = client.processResp1(device.resp1(m2, nonce))
        val deviceCipher = Sec2Cipher(device.key.copyOf(32), nonce)

        val request = """{"op":"info"}""".toByteArray()
        val sealed = clientCipher.encrypt(request)
        assertEquals(request.size + 16, sealed.size)
        assertArrayEquals(request, deviceCipher.decrypt(sealed))

        val reply = """{"ok":true}""".toByteArray()
        assertArrayEquals(reply, clientCipher.decrypt(deviceCipher.encrypt(reply)))
    }

    @Test
    fun wrongPasswordOrForgedProofFailsAuthentication() {
        val a = BigInteger("abcdef0123456789abcdef0123456789", 16)
        val client = BridgeSec2Client("alice", "wrong", clientPrivateA = a)
        val cmd0 = BridgeSec2Client.decodeMessage(client.buildCmd0()) as Sec2Message.Cmd0
        val device = Sec2TestDevice("alice", "s3cret", salt)
        val m2 = device.verify(cmd0.username, cmd0.clientPubkey)
        val cmd1 = BridgeSec2Client.decodeMessage(client.processResp0(device.resp0())) as Sec2Message.Cmd1
        assertTrue(!cmd1.clientProof.contentEquals(device.m1))
        assertThrows(Sec2Exception::class.java) { client.processResp1(device.resp1(m2, nonce)) }

        val fresh = BridgeSec2Client("alice", "s3cret", clientPrivateA = a)
        assertThrows(Sec2Exception::class.java) { fresh.processResp1(device.resp1(m2, nonce)) }
    }

    @Test
    fun tamperedCiphertextAndShortPayloadAreRejected() {
        val cipher = Sec2Cipher(ByteArray(32) { it.toByte() }, nonce)
        val peer = Sec2Cipher(ByteArray(32) { it.toByte() }, nonce)
        val sealed = cipher.encrypt("hello".toByteArray()).also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(Sec2Exception::class.java) { peer.decrypt(sealed) }
        assertThrows(Sec2Exception::class.java) { peer.decrypt(ByteArray(16)) }
        peer.close()
        assertThrows(Sec2Exception::class.java) { peer.encrypt(ByteArray(1)) }
    }

    @Test
    fun fixedVectorWithMinimalLengthSDerivesDeviceKeyAndCipher() {
        // Ported from web-ui/test/bridge-sec2.test.ts: deterministic a/b where S < 2^3064 (383 bytes, unpadded).
        val vecSalt = ByteArray(16) { 0x42 }
        val vecNonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 1)
        val client = BridgeSec2Client(
            "vec_user",
            "vec_password",
            clientPrivateA = BigInteger("123456789abcdef0123456789abcdef0", 16)
        )
        val cmd0 = BridgeSec2Client.decodeMessage(client.buildCmd0()) as Sec2Message.Cmd0
        val device = Sec2TestDevice("vec_user", "vec_password", vecSalt)
        val m2 = device.verify(cmd0.username, cmd0.clientPubkey)
        val cmd1 = BridgeSec2Client.decodeMessage(client.processResp0(device.resp0())) as Sec2Message.Cmd1
        assertArrayEquals(device.m1, cmd1.clientProof)

        val clientCipher = client.processResp1(device.resp1(m2, vecNonce))
        val plain = """{"op":"info"}""".toByteArray()
        val deviceCipher = Sec2Cipher(device.key.copyOf(32), vecNonce)
        assertArrayEquals(plain, deviceCipher.decrypt(clientCipher.encrypt(plain)))
    }

    @Test
    fun minimalLengthServerPublicKeyIsAcceptedAndRepeatResp1IsRejected() {
        val a = BigInteger("abcdef0123456789abcdef0123456789", 16)
        val client = BridgeSec2Client("alice", "s3cret", clientPrivateA = a)
        val cmd0 = BridgeSec2Client.decodeMessage(client.buildCmd0()) as Sec2Message.Cmd0
        val device = Sec2TestDevice("alice", "s3cret", salt)
        val m2 = device.verify(cmd0.username, cmd0.clientPubkey)
        // Minimal-length (unpadded) B on the wire: the client must pad it and still derive the same key.
        val trimmedB = BridgeSec2Client.toBytes(device.bigB, 0)
        assertTrue(trimmedB.size <= SRP_BYTE_LEN)
        client.processResp0(device.resp0(trimmedB))
        client.processResp1(device.resp1(m2, nonce))
        assertThrows(Sec2Exception::class.java) { client.processResp1(device.resp1(m2, nonce)) }
    }
}
