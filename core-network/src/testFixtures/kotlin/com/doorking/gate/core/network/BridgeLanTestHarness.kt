package com.doorking.gate.core.network

import com.doorking.gate.core.network.BridgeSec2Client.Companion.G
import com.doorking.gate.core.network.BridgeSec2Client.Companion.N
import com.doorking.gate.core.network.BridgeSec2Client.Companion.fromBytes
import com.doorking.gate.core.network.BridgeSec2Client.Companion.sha512
import com.doorking.gate.core.network.BridgeSec2Client.Companion.toBytes
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** Creates a loopback-capable [BridgeLanClient] for unit tests without exposing a public bypass in main. */
fun createTestBridgeLanClient(host: String, port: Int, connectAddress: String? = "127.0.0.1"): BridgeLanClient =
    BridgeLanClient(host, port, connectAddress)

/** HTTP request captured by [FakeBridge]. */
class CapturedBridgeRequest(val head: String, val body: ByteArray) {
    val path: String get() = head.substringAfter(' ').substringBefore(' ')

    fun header(name: String): String? = head.split("\r\n").drop(1).firstOrNull {
        it.startsWith("$name:", ignoreCase = true)
    }?.substringAfter(':')?.trim()
}

/** Loopback HTTP server with a fresh connection per request. */
class FakeBridge(reply: (CapturedBridgeRequest) -> ByteArray) : AutoCloseable {
    constructor(replies: List<(CapturedBridgeRequest) -> ByteArray>) : this(inOrder(replies))

    private companion object {
        fun inOrder(replies: List<(CapturedBridgeRequest) -> ByteArray>): (CapturedBridgeRequest) -> ByteArray {
            val pending = replies.iterator()
            return { req -> pending.next()(req) }
        }
    }

    val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    val requests = LinkedBlockingQueue<CapturedBridgeRequest>()

    private val worker = thread(isDaemon = true) {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: return@thread
            runCatching {
                socket.use {
                    val request = readRequest(it.getInputStream())
                    requests += request
                    val resp = reply(request)
                    it.getOutputStream().apply {
                        write(resp)
                        flush()
                    }
                }
            }
        }
    }

    private fun readRequest(input: InputStream): CapturedBridgeRequest {
        val head = ByteArrayOutputStream()
        var tail = 0
        while (tail != 0x0D0A0D0A) {
            val b = input.read()
            if (b < 0) break
            head.write(b)
            tail = (tail shl 8) or b
        }
        val text = head.toString(Charsets.ISO_8859_1)
        val length = Regex("(?i)content-length:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toInt() ?: 0
        return CapturedBridgeRequest(text, input.readNBytes(length))
    }

    override fun close() {
        server.close()
        worker.join()
    }
}

/** Builds a raw HTTP/1.1 response byte array for [FakeBridge]. */
fun httpResponse(body: ByteArray, status: String = "200 OK", extra: String = ""): ByteArray =
    "HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\n$extra\r\n".toByteArray() + body

/** Builds a raw HTTP/1.1 response byte array from a UTF-8 string for [FakeBridge]. */
fun httpResponse(body: String, status: String = "200 OK", extra: String = ""): ByteArray =
    httpResponse(body.toByteArray(), status, extra)

/** Device-side SRP6a + protobuf framing (what ESP-IDF `security2.c` does), shared by the Sec2 and LAN tests. */
class Sec2TestDevice(user: String, password: String, val salt: ByteArray) {
    private val k = fromBytes(sha512(toBytes(N), toBytes(G)))
    private val x = fromBytes(sha512(salt, sha512("$user:$password".toByteArray())))
    private val v: BigInteger = G.modPow(x, N)
    private val b = BigInteger("1234567890abcdef1234567890abcdef", 16)
    val bigB: BigInteger = k.multiply(v).add(G.modPow(b, N)).mod(N)
    var m1: ByteArray = ByteArray(0)
    var key: ByteArray = ByteArray(0)

    /** Consumes Cmd0 and returns the expected device proof M2. */
    fun verify(userBytes: ByteArray, aBytes: ByteArray): ByteArray {
        val a = fromBytes(aBytes)
        val u = fromBytes(sha512(toBytes(a), toBytes(bigB)))
        val s = a.multiply(v.modPow(u, N)).mod(N).modPow(b, N)
        key = sha512(toBytes(s, 0))
        val hn = sha512(toBytes(N))
        val hg = sha512(toBytes(G))
        val hng = ByteArray(64) { (hn[it].toInt() xor hg[it].toInt()).toByte() }
        m1 = sha512(hng, sha512(userBytes), salt, aBytes, toBytes(bigB), key)
        return sha512(aBytes, m1, key)
    }

    fun resp0(pubkey: ByteArray = toBytes(bigB)): ByteArray = message(1, 21, lenField(2, pubkey) + lenField(3, salt))

    fun resp1(proof: ByteArray, nonce: ByteArray): ByteArray = message(3, 23, lenField(2, proof) + lenField(3, nonce))

    private fun varint(n: Int): ByteArray = ByteArrayOutputStream().apply {
        var v = n
        while (v >= 0x80) {
            write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        write(v)
    }.toByteArray()

    private fun lenField(num: Int, data: ByteArray) = varint((num shl 3) or 2) + varint(data.size) + data

    private fun message(msgType: Int, innerField: Int, inner: ByteArray): ByteArray {
        val sec2 = (if (msgType == 0) ByteArray(0) else varint(1 shl 3) + varint(msgType)) + lenField(innerField, inner)
        return varint(2 shl 3) + varint(2) + lenField(12, sec2)
    }
}
