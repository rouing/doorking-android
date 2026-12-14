package com.doorking.gate.core.network

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeLanClientTest {

    private class Captured(val head: String, val body: ByteArray) {
        fun header(name: String): String? =
            head.split("\r\n").drop(1).firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()
    }

    /** One-connection-per-reply loopback HTTP server that records each request. */
    private class FakeBridge(private val replies: List<(Captured) -> ByteArray>) : AutoCloseable {
        val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        val requests = LinkedBlockingQueue<Captured>()

        init {
            thread(isDaemon = true) {
                for (reply in replies) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: return@thread
                    socket.use {
                        val request = readRequest(it.getInputStream())
                        requests += request
                        it.getOutputStream().apply { write(reply(request)); flush() }
                    }
                }
            }
        }

        private fun readRequest(input: InputStream): Captured {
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
            return Captured(text, input.readNBytes(length))
        }

        override fun close() = server.close()
    }

    private val fakes = mutableListOf<FakeBridge>()

    @After
    fun tearDown() = fakes.forEach(FakeBridge::close)

    private fun http(body: ByteArray, status: String = "200 OK", extra: String = ""): ByteArray =
        "HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\n$extra\r\n".toByteArray() + body

    private fun http(body: String, status: String = "200 OK", extra: String = ""): ByteArray =
        http(body.toByteArray(), status, extra)

    private fun client(vararg replies: ByteArray, host: String = "bridge.local"): Pair<BridgeLanClient, FakeBridge> {
        val fake = FakeBridge(replies.map { fixed -> { _: Captured -> fixed } }).also(fakes::add)
        return BridgeLanClient(host, port = fake.server.localPort, connectAddress = "127.0.0.1") to fake
    }

    private val infoJson = """{"ok":true,"deviceId":"0123456789abcdef","firmware":"1.2.3","boardVariant":"p4-eth",
        "chipRev":"v1.0","keySource":"nvs_sw","features":["identify_led"],"configured":true,"linked":false,
        "serialReady":true,"claimCode":"abcd efgh","network":{"link":"ethernet"}}""".replace("\n", "")

    @Test
    fun targetGuardAcceptsOnlyPrivateLanHosts() {
        for (ok in listOf("10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.20", "169.254.10.2", "Bridge.LOCAL", "dks-bridge-ab12.local")) {
            assertEquals(ok.lowercase(), validateLanTarget(ok))
        }
        val bad = listOf(
            "8.8.8.8", "172.15.0.1", "172.32.0.1", "11.0.0.1", "192.169.0.1", "169.253.0.1", "256.1.1.1", "10.0.0",
            "::1", "[fe80::1]", "fe80::1", "example.com", "bridge", "local", ".local", "evil.com.local.example.com",
            "user:pw@192.168.1.2", "192.168.1.2:80", "192.168.1.2/x", "192.168.1.2\r\nX: y", "bad host.local", "", " ",
        )
        for (host in bad) {
            val e = assertThrows(host, BridgeLanException::class.java) { validateLanTarget(host) }
            assertEquals("invalid_target", e.code)
            assertFalse(isValidLanTarget(host))
        }
    }

    @Test
    fun getInfoSendsCp9HeadersAndExtractsClaimCode() = runBlocking {
        val (c, fake) = client(http(infoJson))
        val info = c.getInfo()
        val req = fake.requests.take()
        assertTrue(req.head.startsWith("GET /api/prov/info HTTP/1.1\r\n"))
        assertEquals("bridge.local:${fake.server.localPort}", req.header("Host"))
        assertEquals("1", req.header("X-DKS-Bridge"))
        assertEquals("close", req.header("Connection"))
        assertNull(req.header("Origin"))
        assertNull(req.header("Cookie"))
        assertEquals("ABCD-EFGH", info.claimCode)
        assertEquals("p4-eth", info.boardVariant)
        assertFalse(info.sec2Required)
        assertEquals(listOf("identify_led"), info.features)
    }

    @Test
    fun linkedInfoDropsClaimCode() = runBlocking {
        val (c, _) = client(http(infoJson.replace("\"linked\":false", "\"linked\":true")))
        val info = c.getInfo()
        assertNull(info.claimCode)
        assertTrue(info.sec2Required)
    }

    @Test
    fun unlinkedCommandPostsJsonAndSurfacesBridgeErrors() = runBlocking {
        val (c, fake) = client(
            http("""{"ok":true,"configured":true,"restart":false}"""),
            http("""{"ok":false,"error":"auth_required"}""", "401 Unauthorized"),
        )
        val ok = c.sendCommand("""{"op":"configure","hostname":"gate"}""")
        assertTrue(ok["ok"]!!.jsonPrimitive.boolean)
        val req = fake.requests.take()
        assertTrue(req.head.startsWith("POST /api/prov/cmd HTTP/1.1"))
        assertEquals("application/json", req.header("Content-Type"))
        assertEquals("1", req.header("X-DKS-Bridge"))
        assertEquals("""{"op":"configure","hostname":"gate"}""", req.body.toString(Charsets.UTF_8))

        val e = assertThrows(BridgeLanException::class.java) { runBlocking { c.sendCommand("""{"op":"info"}""") } }
        assertEquals("auth_required", e.code)
    }

    @Test
    fun cp5RefusesWifiFieldsOnPlainLanAndOnP4Eth() {
        val (c, fake) = client()
        for (field in listOf("wifiSsid", "wifiPass", "wifiClear")) {
            val e = assertThrows(BridgeLanException::class.java) {
                runBlocking { c.sendCommand("""{"op":"configure","$field":"x"}""") }
            }
            assertEquals("field_not_allowed", e.code)
            assertEquals(field, e.field)
        }
        assertThrows(BridgeLanException::class.java) { runBlocking { c.sendCommand("""{"op":"configure","baudRate":9600}""") } }
        assertTrue(fake.requests.isEmpty())

        // Over Sec2 the info lookup runs first; p4-eth has no Wi-Fi so the refusal happens before the handshake.
        val (c2, fake2) = client(http(infoJson.replace("\"features\":[\"identify_led\"]", "\"features\":[\"wifi\"]")))
        val e = assertThrows(BridgeLanException::class.java) {
            runBlocking { c2.sendSec2Command("u", "p", """{"op":"configure","wifiSsid":"x"}""") }
        }
        assertEquals("wifiSsid", e.field)
        assertEquals(1, fake2.requests.size)
    }

    @Test
    fun sec2CommandKeepsSessionCookieBetweenRequests() = runBlocking {
        val info = infoJson.replace("p4-eth", "p4-wifi6").replace("[\"identify_led\"]", "[\"wifi\"]")
            .replace("\"linked\":false", "\"linked\":true")
        val device = Sec2TestDevice("alice", "s3cret", ByteArray(16) { (it + 1).toByte() })
        val nonce = ByteArray(12).also { it[11] = 1 }
        var m2 = ByteArray(0)
        var deviceCipher: Sec2Cipher? = null
        val cookie = "Set-Cookie: session=3735928559; Path=/; HttpOnly\r\n"
        val fake = FakeBridge(
            listOf(
                { _ -> http(info) },
                { req ->
                    val cmd0 = BridgeSec2Client.decodeMessage(req.body) as Sec2Message.Cmd0
                    m2 = device.verify(cmd0.username, cmd0.clientPubkey)
                    http(device.resp0(), extra = cookie)
                },
                { _ ->
                    deviceCipher = Sec2Cipher(device.key.copyOf(32), nonce)
                    http(device.resp1(m2, nonce))
                },
                { req ->
                    val plain = deviceCipher!!.decrypt(req.body).toString(Charsets.UTF_8)
                    assertTrue(plain.contains("wifiSsid"))
                    val sealed = deviceCipher!!.encrypt("""{"ok":true,"configured":true,"restart":true}""".toByteArray())
                    http(sealed)
                },
            ),
        ).also(fakes::add)
        val c = BridgeLanClient("bridge.local", port = fake.server.localPort, connectAddress = "127.0.0.1")

        val reply = c.sendSec2Command("alice", "s3cret", """{"op":"configure","wifiSsid":"x"}""")
        assertTrue(reply["restart"]!!.jsonPrimitive.boolean)

        fake.requests.take() // info
        val cmd0 = fake.requests.take()
        val cmd1 = fake.requests.take()
        val cmd = fake.requests.take()
        assertTrue(cmd0.head.startsWith("POST /api/prov/sec2/session HTTP/1.1"))
        assertNull(cmd0.header("Cookie"))
        assertEquals("session=3735928559", cmd1.header("Cookie"))
        assertTrue(cmd.head.startsWith("POST /api/prov/sec2/cmd HTTP/1.1"))
        assertEquals("session=3735928559", cmd.header("Cookie"))
        for (req in listOf(cmd0, cmd1, cmd)) {
            assertEquals("application/octet-stream", req.header("Content-Type"))
            assertEquals("1", req.header("X-DKS-Bridge"))
            assertEquals("close", req.header("Connection"))
            assertNull(req.header("Origin"))
        }
    }

    @Test
    fun p4NanoFormattedAndRecognizedAsWireless() {
        assertEquals("P4 Nano (Wi-Fi 6)", formatBoardVariant(BridgeBoardVariants.P4_NANO))
        assertTrue(BridgeBoardVariants.isWireless(BridgeBoardVariants.P4_NANO))
        assertTrue(BridgeBoardVariants.isWireless(BridgeBoardVariants.P4_WIFI6))
        assertFalse(BridgeBoardVariants.isWireless(BridgeBoardVariants.P4_ETH))

        val (c, fake) = client(http(infoJson.replace("p4-eth", "p4-nano").replace("[\"identify_led\"]", "[\"wifi\"]")))
        val e = assertThrows(BridgeLanException::class.java) {
            runBlocking { c.sendCommand("""{"op":"configure","wifiSsid":"x"}""") }
        }
        assertEquals("field_not_allowed", e.code)
        assertEquals("wifiSsid", e.field)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun rejectsRedirectsOversizedBodiesAndMalformedReplies() {
        val (redirect, _) = client(http("", "302 Found", "Location: http://example.com/\r\n"))
        assertEquals("redirect_refused", assertThrows(BridgeLanException::class.java) { runBlocking { redirect.getInfo() } }.code)

        val (huge, _) = client("HTTP/1.1 200 OK\r\nContent-Length: 70000\r\n\r\n".toByteArray())
        assertEquals("response_too_large", assertThrows(BridgeLanException::class.java) { runBlocking { huge.getInfo() } }.code)

        val (junk, _) = client(http("not json"))
        assertEquals("invalid_json", assertThrows(BridgeLanException::class.java) { runBlocking { junk.getInfo() } }.code)
    }

    @Test
    fun constructorRejectsPublicTargets() {
        assertThrows(BridgeLanException::class.java) { BridgeLanClient("1.1.1.1") }
        assertEquals("192.168.0.9", BridgeLanClient("192.168.0.9").host)
    }
}
