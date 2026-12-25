package com.doorking.gate.core.network

import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeLanClientTest {

    private val fakes = mutableListOf<FakeBridge>()

    @After
    fun tearDown() = fakes.forEach(FakeBridge::close)

    private fun http(body: ByteArray, status: String = "200 OK", extra: String = ""): ByteArray =
        httpResponse(body, status, extra)

    private fun http(body: String, status: String = "200 OK", extra: String = ""): ByteArray =
        httpResponse(body, status, extra)

    private fun client(vararg replies: ByteArray, host: String = "bridge.local"): Pair<BridgeLanClient, FakeBridge> {
        val fake = FakeBridge(replies.map { fixed -> { _: CapturedBridgeRequest -> fixed } }).also(fakes::add)
        return BridgeLanClient(host, port = fake.server.localPort, connectAddress = "127.0.0.1") to fake
    }

    private val infoJson = """{"ok":true,"deviceId":"0123456789abcdef","firmware":"1.2.3","boardVariant":"p4-eth",
        "chipRev":"v1.0","keySource":"nvs_sw","features":["identify_led"],"configured":true,"linked":false,
        "serialReady":true,"claimCode":"abcd efgh","network":{"link":"ethernet"}}""".replace("\n", "")

    // Models one authenticated slot, a grant consumed by Cmd1, and firmware's 300-second idle expiry.
    private fun statefulSec2Bridge(
        oneTimeGrant: Boolean = false,
        elapsedSeconds: () -> Long = { 0L }
    ): Pair<BridgeLanClient, FakeBridge> {
        val device = Sec2TestDevice("alice", "s3cret", ByteArray(16) { (it + 1).toByte() })
        var deviceProof = ByteArray(0)
        var deviceCipher: Sec2Cipher? = null
        var grantConsumed = false
        var cookie = 10
        var lastActivity = 0L
        var otaBegun = false
        val linkedInfo = infoJson.replace("\"linked\":false", "\"linked\":true")

        fun clearSession() {
            deviceCipher?.close()
            deviceCipher = null
            otaBegun = false
        }

        val fake = FakeBridge { req ->
            val now = elapsedSeconds()
            if (deviceCipher != null && now - lastActivity >= 300) clearSession()
            val hasCookie = req.header("Cookie") == "session=$cookie"
            when (req.head.substringAfter(' ').substringBefore(' ')) {
                "/api/prov/info" -> http(linkedInfo)

                "/api/prov/sec2/session" -> when (val msg = BridgeSec2Client.decodeMessage(req.body)) {
                    is Sec2Message.Cmd0 -> {
                        if (deviceCipher != null && !hasCookie) {
                            http("""{"ok":false,"error":"busy"}""", "409 Conflict")
                        } else {
                            clearSession()
                            deviceProof = device.verify(msg.username, msg.clientPubkey)
                            cookie++
                            http(device.resp0(), extra = "Set-Cookie: session=$cookie; Path=/api/prov/sec2\r\n")
                        }
                    }

                    is Sec2Message.Cmd1 -> {
                        if (!hasCookie || (oneTimeGrant && grantConsumed) ||
                            !msg.clientProof.contentEquals(device.m1)
                        ) {
                            http("""{"ok":false,"error":"sec2_auth_failed"}""", "401 Unauthorized")
                        } else {
                            grantConsumed = true
                            lastActivity = now
                            val nonce = ByteArray(12).also {
                                it[0] = cookie.toByte()
                                it[11] = 1
                            }
                            deviceCipher = Sec2Cipher(device.key.copyOf(32), nonce)
                            http(device.resp1(deviceProof, nonce))
                        }
                    }

                    else -> error("Expected a Security 2 handshake request")
                }

                "/api/prov/sec2/cmd" -> {
                    val cipher = deviceCipher
                    if (!hasCookie || cipher == null) {
                        http("""{"ok":false,"error":"sec2_session_expired"}""", "401 Unauthorized")
                    } else {
                        lastActivity = now
                        val json = cipher.decrypt(req.body).toString(Charsets.UTF_8)
                        val op = ApiClientFactory.json.parseToJsonElement(
                            json
                        ).jsonObject.getValue("op").jsonPrimitive.content
                        val response = when (op) {
                            "info", "identify" -> """{"ok":true,"op":"$op"}"""

                            "configure" -> """{"ok":true,"configured":true,"restart":false}"""

                            "ota_begin" -> {
                                otaBegun = true
                                """{"ok":true,"uploadToken":"session-ota"}"""
                            }

                            "logout" -> """{"ok":true,"op":"logout"}"""

                            else -> error("Unexpected command $op")
                        }
                        val reply = http(cipher.encrypt(response.toByteArray()))
                        if (op == "logout") clearSession()
                        reply
                    }
                }

                "/api/ota" -> {
                    assertTrue(otaBegun)
                    assertEquals("session-ota", req.header("X-DKS-OTA-Token"))
                    clearSession()
                    http("""{"ok":true,"restarting":true}""")
                }

                else -> error("Unexpected request")
            }
        }.also(fakes::add)
        return BridgeLanClient("bridge.local", fake.server.localPort, connectAddress = "127.0.0.1") to fake
    }

    @Test
    fun targetGuardAcceptsOnlyPrivateLanHosts() {
        for (ok in listOf(
            "10.0.0.5",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.20",
            "169.254.10.2",
            "Bridge.LOCAL",
            "dks-bridge-ab12.local"
        )) {
            assertEquals(ok.lowercase(), validateLanTarget(ok))
        }
        val bad = listOf(
            "8.8.8.8", "172.15.0.1", "172.32.0.1", "11.0.0.1", "192.169.0.1", "169.253.0.1", "256.1.1.1", "10.0.0",
            "::1", "[fe80::1]", "fe80::1", "example.com", "bridge", "local", ".local", "evil.com.local.example.com",
            "user:pw@192.168.1.2", "192.168.1.2:80", "192.168.1.2/x", "192.168.1.2\r\nX: y", "bad host.local", "", " "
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
            http("""{"ok":false,"error":"auth_required"}""", "401 Unauthorized")
        )
        val ok = c.sendCommand("""{"op":"configure","hostname":"gate"}""")
        assertTrue(ok.getValue("ok").jsonPrimitive.boolean)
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
        assertThrows(BridgeLanException::class.java) {
            runBlocking { c.sendCommand("""{"op":"configure","baudRate":9600}""") }
        }
        assertTrue(fake.requests.isEmpty())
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
                    val plain = checkNotNull(deviceCipher) {
                        "deviceCipher not initialized"
                    }.decrypt(req.body).toString(Charsets.UTF_8)
                    assertTrue(plain.contains("wifiSsid"))
                    val sealed = checkNotNull(deviceCipher) {
                        "deviceCipher not initialized"
                    }.encrypt("""{"ok":true,"configured":true,"restart":true}""".toByteArray())
                    http(sealed)
                }
            )
        ).also(fakes::add)
        val c = BridgeLanClient("bridge.local", port = fake.server.localPort, connectAddress = "127.0.0.1")

        c.getInfo()
        val session = c.openSec2Session("alice", "s3cret")
        val reply = session.command("""{"op":"configure","wifiSsid":"x"}""")
        assertTrue(reply.getValue("restart").jsonPrimitive.boolean)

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
    fun oneTimeGrantSessionSupportsInfoIdentifyConfigureAndOtaWithoutReauthenticating() = runBlocking {
        val (client, fake) = statefulSec2Bridge(oneTimeGrant = true)
        client.getInfo()
        val session = client.openSec2Session("alice", "s3cret")
        try {
            assertEquals("info", session.command("""{"op":"info"}""").getValue("op").jsonPrimitive.content)
            val busy = assertThrows(BridgeLanException::class.java) {
                runBlocking { client.openSec2Session("alice", "s3cret") }
            }
            assertEquals("busy", busy.code)
            assertEquals("identify", session.command("""{"op":"identify"}""").getValue("op").jsonPrimitive.content)
            val forbidden = assertThrows(BridgeLanException::class.java) {
                runBlocking { session.command("""{"op":"configure","wifiSsid":"not-allowed"}""") }
            }
            assertEquals("wifiSsid", forbidden.field)
            assertTrue(
                session.command(
                    """{"op":"configure","hostname":"bridge"}"""
                ).getValue("configured").jsonPrimitive.boolean
            )
            assertTrue(session.isOpen)
            session.flashOta(byteArrayOf(1, 2, 3), "p4-eth")
            assertFalse(session.isOpen)
            session.logout()
            val commandRequests = fake.requests.filter { it.head.startsWith("POST /api/prov/sec2/cmd ") }
            assertEquals(List(4) { "session=11" }, commandRequests.map { it.header("Cookie") })
            val used = assertThrows(BridgeLanException::class.java) {
                runBlocking { client.openSec2Session("alice", "s3cret") }
            }
            assertEquals("sec2_auth_failed", used.code)
        } finally {
            session.logout()
        }
    }

    @Test
    fun aLocallyClosedSessionRemainsBusyUntilFirmwareIdleExpiry() = runBlocking {
        val now = AtomicLong()
        val (client, fake) = statefulSec2Bridge(elapsedSeconds = now::get)
        val stale = client.openSec2Session("alice", "s3cret")
        stale.close()
        assertFalse(stale.isOpen)
        stale.logout()
        assertFalse(fake.requests.any { it.head.startsWith("POST /api/prov/sec2/cmd ") })

        now.set(299)
        val busy = assertThrows(BridgeLanException::class.java) {
            runBlocking { client.openSec2Session("alice", "s3cret") }
        }
        assertEquals("busy", busy.code)
        now.set(300)
        val replacement = client.openSec2Session("alice", "s3cret")
        try {
            assertTrue(replacement.command("""{"op":"info"}""").getValue("ok").jsonPrimitive.boolean)
        } finally {
            replacement.logout()
        }
        replacement.logout()
        assertEquals(2, fake.requests.count { it.head.startsWith("POST /api/prov/sec2/cmd ") })
    }

    @Test
    fun p4NanoFormattedAndRecognizedAsWireless() {
        assertEquals("ESP32-P4-NANO", formatBoardVariant(BridgeBoardVariants.P4_NANO))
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
        assertEquals(
            "redirect_refused",
            assertThrows(BridgeLanException::class.java) {
                runBlocking { redirect.getInfo() }
            }.code
        )

        val (huge, _) = client("HTTP/1.1 200 OK\r\nContent-Length: 70000\r\n\r\n".toByteArray())
        assertEquals(
            "response_too_large",
            assertThrows(BridgeLanException::class.java) {
                runBlocking { huge.getInfo() }
            }.code
        )

        val (junk, _) = client(http("not json"))
        assertEquals(
            "invalid_json",
            assertThrows(BridgeLanException::class.java) {
                runBlocking { junk.getInfo() }
            }.code
        )
    }

    @Test
    fun constructorRejectsPublicTargets() {
        assertThrows(BridgeLanException::class.java) { BridgeLanClient("1.1.1.1") }
        assertEquals("192.168.0.9", BridgeLanClient("192.168.0.9").host)
    }

    @Test
    fun getInfoParsesIdentifyingBleReasonNetworkAndServer() = runBlocking {
        val richInfo = """
            {
              "ok": true,
              "deviceId": "0123456789abcdef",
              "firmware": "1.20.1",
              "boardVariant": "p4-wifi6",
              "chipRev": "v1.0",
              "keySource": "ecdsa_efuse",
              "features": ["wifi", "ble", "ota", "serverHost"],
              "configured": true,
              "linked": true,
              "identifying": true,
              "bleReason": "manual",
              "serialReady": true,
              "network": { "link": "wifi", "ipv4Mode": "static", "hostname": "gate-bridge" },
              "server": { "host": "gate.example.test", "url": "wss://gate.example.test/api/bridge/v1", "stage": "connected", "state": "assigned" }
            }
        """.trimIndent().replace("\n", "")
        val (c, _) = client(http(richInfo))
        val info = c.getInfo()
        assertEquals(true, info.identifying)
        assertEquals("manual", info.bleReason)
        assertEquals("wifi", info.network?.link)
        assertEquals("static", info.network?.ipv4Mode)
        assertEquals("gate-bridge", info.network?.hostname)
        assertEquals("gate.example.test", info.server?.host)
        assertEquals("connected", info.server?.stage)
        assertEquals("assigned", info.server?.state)
    }

    @Test
    fun lanProvisioningAlwaysSendsServerHostAndRejectsServerUrl() = runBlocking {
        val (bridge, requests) = client(http("""{"ok":true}"""))
        bridge.sendCommand("""{"op":"configure","serverHost":"gate.example.test"}""")
        assertEquals(
            """{"op":"configure","serverHost":"gate.example.test"}""",
            requests.requests.toList()[0].body.toString(Charsets.UTF_8)
        )
        val rejected = assertThrows(BridgeLanException::class.java) {
            runBlocking {
                bridge.sendCommand("""{"op":"configure","serverUrl":"wss://gate.example.test/api/bridge/v1"}""")
            }
        }
        assertEquals("field_not_allowed", rejected.code)
        assertEquals("serverUrl", rejected.field)
    }

    @Test
    fun bridgeHostAcceptsDc1BoundariesAndRejectsNonHostAuthorities() {
        assertTrue(isValidBridgeHost("${"a".repeat(127)}:443"))
        assertFalse(isValidBridgeHost("${"a".repeat(127)}.:443"))
        assertFalse(isValidBridgeHost("gate.example.test:8443"))
        assertFalse(isValidBridgeHost("user@gate.example.test"))
        assertFalse(isValidBridgeHost("gate..example.test"))
    }

    @Test
    fun flashLanOtaUnlinkedSendsTokenWithoutOriginAndReportsProgress() = runBlocking {
        val firmware = ByteArray(10_000) { (it % 251).toByte() }
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(firmware).joinToString("") { "%02x".format(it) }
        val fake = FakeBridge(
            listOf(
                { _ -> http(infoJson) },
                { req ->
                    val obj = ApiClientFactory.json.parseToJsonElement(req.body.toString(Charsets.UTF_8)).jsonObject
                    assertEquals("ota_begin", obj.getValue("op").jsonPrimitive.content)
                    assertEquals("p4-eth", obj.getValue("boardVariant").jsonPrimitive.content)
                    assertEquals(firmware.size.toString(), obj.getValue("size").jsonPrimitive.content)
                    assertEquals(expectedSha, obj.getValue("sha256").jsonPrimitive.content)
                    http("""{"ok":true,"uploadToken":"tok123456","maxChunk":496}""")
                },
                { _ -> http("""{"ok":true,"restarting":true}""") }
            )
        ).also(fakes::add)
        val c = BridgeLanClient("bridge.local", port = fake.server.localPort, connectAddress = "127.0.0.1")
        val progress = mutableListOf<BridgeLanOtaProgress>()

        c.flashLanOta(bytes = firmware, boardVariant = "p4-eth", onProgress = { progress += it })

        fake.requests.take() // info
        fake.requests.take() // ota_begin
        val postOta = fake.requests.take()
        assertTrue(postOta.head.startsWith("POST /api/ota HTTP/1.1\r\n"))
        assertEquals("1", postOta.header("X-DKS-Bridge"))
        assertEquals("tok123456", postOta.header("X-DKS-OTA-Token"))
        assertEquals("application/octet-stream", postOta.header("Content-Type"))
        assertEquals(firmware.size.toString(), postOta.header("Content-Length"))
        assertNull(postOta.header("Origin"))
        assertNull(postOta.header("Cookie"))
        assertEquals(firmware.toList(), postOta.body.toList())
        assertTrue(progress.isNotEmpty())
        assertEquals(100, progress.last().percent)
        assertEquals(firmware.size.toLong(), progress.last().bytes)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun flashLanOtaLinkedSec2ToleratesSlowOtaBeginAndSkipsLogoutWhenRestarting() = runBlocking {
        val linkedInfo = infoJson.replace("\"linked\":false", "\"linked\":true")
        val firmware = ByteArray(4096) { 0x5A }
        val device = Sec2TestDevice("alice", "s3cret", ByteArray(16) { (it + 1).toByte() })
        val nonce = ByteArray(12).also { it[11] = 1 }
        var m2 = ByteArray(0)
        var deviceCipher: Sec2Cipher? = null
        val cookieHdr = "Set-Cookie: session=987654321; Path=/; HttpOnly\r\n"

        val fake = FakeBridge(
            listOf(
                { _ -> http(linkedInfo) },
                { req ->
                    val cmd0 = BridgeSec2Client.decodeMessage(req.body) as Sec2Message.Cmd0
                    m2 = device.verify(cmd0.username, cmd0.clientPubkey)
                    http(device.resp0(), extra = cookieHdr)
                },
                { _ ->
                    deviceCipher = Sec2Cipher(device.key.copyOf(32), nonce)
                    http(device.resp1(m2, nonce))
                },
                { req ->
                    val plain = checkNotNull(deviceCipher) {
                        "deviceCipher not initialized"
                    }.decrypt(req.body).toString(Charsets.UTF_8)
                    assertTrue(plain.contains("\"op\":\"ota_begin\""))
                    // Exceeds the normal 5 s TIMEOUT_MS to prove ota_begin uses >= 20 s timeout.
                    Thread.sleep(5_200)
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true,"uploadToken":"sec2tok","maxChunk":496}""".toByteArray())
                    )
                },
                { _ -> http("""{"ok":true,"restarting":true}""") }
            )
        ).also(fakes::add)

        val c = BridgeLanClient("bridge.local", port = fake.server.localPort, connectAddress = "127.0.0.1")
        c.flashLanOta(bytes = firmware, boardVariant = "p4-eth", username = "alice", password = "s3cret")

        fake.requests.take() // info
        fake.requests.take() // cmd0
        fake.requests.take() // cmd1
        val beginReq = fake.requests.take()
        val postReq = fake.requests.take()
        assertEquals("session=987654321", beginReq.header("Cookie"))
        assertEquals("sec2tok", postReq.header("X-DKS-OTA-Token"))
        assertNull(postReq.header("Origin"))
        // No logout or ota_abort was sent after 200 {"ok":true,"restarting":true}
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun persistentSessionCanSendAnotherCommandAfterAbortingAFailedOta() = runBlocking {
        val firmware = ByteArray(2048) { 0x11 }
        val device = Sec2TestDevice("alice", "s3cret", ByteArray(16) { (it + 1).toByte() })
        val nonce = ByteArray(12).also { it[11] = 1 }
        var m2 = ByteArray(0)
        var deviceCipher: Sec2Cipher? = null
        val cookieHdr = "Set-Cookie: session=11223344; Path=/; HttpOnly\r\n"
        val ops = mutableListOf<String>()

        val fake = FakeBridge(
            listOf(
                { req ->
                    val cmd0 = BridgeSec2Client.decodeMessage(req.body) as Sec2Message.Cmd0
                    m2 = device.verify(cmd0.username, cmd0.clientPubkey)
                    http(device.resp0(), extra = cookieHdr)
                },
                { _ ->
                    deviceCipher = Sec2Cipher(device.key.copyOf(32), nonce)
                    http(device.resp1(m2, nonce))
                },
                { req ->
                    val plain = checkNotNull(deviceCipher) {
                        "deviceCipher not initialized"
                    }.decrypt(req.body).toString(Charsets.UTF_8)
                    ops += plain
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true,"uploadToken":"tok-fail","maxChunk":496}""".toByteArray())
                    )
                },
                { _ -> http("""{"ok":false,"error":"unauthorized"}""", "401 Unauthorized") },
                { req ->
                    val plain = checkNotNull(deviceCipher) {
                        "deviceCipher not initialized"
                    }.decrypt(req.body).toString(Charsets.UTF_8)
                    ops += plain
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true}""".toByteArray())
                    )
                },
                { req ->
                    val plain = checkNotNull(deviceCipher) {
                        "deviceCipher not initialized"
                    }.decrypt(req.body).toString(Charsets.UTF_8)
                    ops += plain
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true,"identifying":true}""".toByteArray())
                    )
                },
                { req ->
                    val plain = checkNotNull(deviceCipher) {
                        "deviceCipher not initialized"
                    }.decrypt(req.body).toString(Charsets.UTF_8)
                    ops += plain
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true,"op":"logout"}""".toByteArray())
                    )
                }
            )
        ).also(fakes::add)

        val c = BridgeLanClient("bridge.local", port = fake.server.localPort, connectAddress = "127.0.0.1")
        val session = c.openSec2Session("alice", "s3cret")
        try {
            val err = assertThrows(BridgeLanException::class.java) {
                runBlocking { session.flashOta(firmware, "p4-eth") }
            }
            assertEquals("unauthorized", err.code)
            assertTrue(session.isOpen)
            val identified = session.command("""{"op":"identify"}""")
            assertTrue(identified.getValue("identifying").jsonPrimitive.boolean)
        } finally {
            session.logout()
        }
        assertEquals(4, ops.size)
        assertTrue(ops[0].contains("\"op\":\"ota_begin\""))
        assertEquals("""{"op":"ota_abort"}""", ops[1])
        assertEquals("""{"op":"identify"}""", ops[2])
        assertEquals("""{"op":"logout"}""", ops[3])

        // Only one handshake, then OTA begin/upload/abort, identify, and explicit logout.
        val cmd0 = fake.requests.take()
        val cmd1 = fake.requests.take()
        val beginReq = fake.requests.take()
        val otaReq = fake.requests.take()
        val abortReq = fake.requests.take()
        val identifyReq = fake.requests.take()
        val logoutReq = fake.requests.take()
        assertTrue(cmd0.head.startsWith("POST /api/prov/sec2/session "))
        assertTrue(cmd1.head.startsWith("POST /api/prov/sec2/session "))
        assertEquals("session=11223344", beginReq.header("Cookie"))
        assertTrue(otaReq.head.startsWith("POST /api/ota "))
        assertEquals("session=11223344", abortReq.header("Cookie"))
        assertEquals("session=11223344", identifyReq.header("Cookie"))
        assertEquals("session=11223344", logoutReq.header("Cookie"))
    }

    @Test
    fun flashLanOtaLinkedSec2SendsAbortAndLogoutOnCancellation() = runBlocking {
        val linkedInfo = infoJson.replace("\"linked\":false", "\"linked\":true")
        val firmware = ByteArray(2048) { 0x22 }
        val device = Sec2TestDevice("alice", "s3cret", ByteArray(16) { (it + 1).toByte() })
        val nonce = ByteArray(12).also { it[11] = 1 }
        var m2 = ByteArray(0)
        var deviceCipher: Sec2Cipher? = null
        val cookieHdr = "Set-Cookie: session=55667788; Path=/; HttpOnly\r\n"
        val otaArrived = CompletableDeferred<Unit>()
        val ops = mutableListOf<String>()

        val fake = FakeBridge(
            listOf(
                { req ->
                    val cmd0 = BridgeSec2Client.decodeMessage(req.body) as Sec2Message.Cmd0
                    m2 = device.verify(cmd0.username, cmd0.clientPubkey)
                    http(device.resp0(), extra = cookieHdr)
                },
                { _ ->
                    deviceCipher = Sec2Cipher(device.key.copyOf(32), nonce)
                    http(device.resp1(m2, nonce))
                },
                { req ->
                    ops +=
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.decrypt(req.body).toString(Charsets.UTF_8)
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true,"uploadToken":"tok-cancel","maxChunk":496}""".toByteArray())
                    )
                },
                { _ ->
                    otaArrived.complete(Unit)
                    Thread.sleep(1_000)
                    http("""{"ok":true,"restarting":true}""")
                },
                { req ->
                    ops +=
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.decrypt(req.body).toString(Charsets.UTF_8)
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true}""".toByteArray())
                    )
                },
                { req ->
                    ops +=
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.decrypt(req.body).toString(Charsets.UTF_8)
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true,"op":"logout"}""".toByteArray())
                    )
                }
            )
        ).also(fakes::add)

        val c = BridgeLanClient("bridge.local", port = fake.server.localPort, connectAddress = "127.0.0.1")
        val parsedInfo = BridgeLanClient.parseInfo(ApiClientFactory.json.parseToJsonElement(linkedInfo).jsonObject)
        var caughtCancel = false

        val job = launch {
            try {
                c.flashLanOta(
                    bytes = firmware,
                    boardVariant = "p4-eth",
                    info = parsedInfo,
                    username = "alice",
                    password = "s3cret"
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }
        otaArrived.await()
        job.cancelAndJoin()

        assertTrue(caughtCancel)
        assertEquals(3, ops.size)
        assertTrue(ops[0].contains("\"op\":\"ota_begin\""))
        assertEquals("""{"op":"ota_abort"}""", ops[1])
        assertEquals("""{"op":"logout"}""", ops[2])
    }

    @Test
    fun flashLanOtaSkipsAbortWhenOtaBeginFailsAndRequiresAuthWhenLinked() = runBlocking {
        val linkedInfo = infoJson.replace("\"linked\":false", "\"linked\":true")
        val parsedInfo = BridgeLanClient.parseInfo(ApiClientFactory.json.parseToJsonElement(linkedInfo).jsonObject)
        val (noAuthClient, noAuthFake) = client()
        val authErr = assertThrows(BridgeLanException::class.java) {
            runBlocking {
                noAuthClient.flashLanOta(bytes = ByteArray(512), boardVariant = "p4-eth", info = parsedInfo)
            }
        }
        assertEquals("auth_required", authErr.code)
        assertTrue(noAuthFake.requests.isEmpty())

        val device = Sec2TestDevice("alice", "s3cret", ByteArray(16) { (it + 1).toByte() })
        val nonce = ByteArray(12).also { it[11] = 1 }
        var m2 = ByteArray(0)
        var deviceCipher: Sec2Cipher? = null
        val ops = mutableListOf<String>()
        val fake = FakeBridge(
            listOf(
                { req ->
                    val cmd0 = BridgeSec2Client.decodeMessage(req.body) as Sec2Message.Cmd0
                    m2 = device.verify(cmd0.username, cmd0.clientPubkey)
                    http(device.resp0(), extra = "Set-Cookie: session=998877; Path=/\r\n")
                },
                { _ ->
                    deviceCipher = Sec2Cipher(device.key.copyOf(32), nonce)
                    http(device.resp1(m2, nonce))
                },
                { req ->
                    ops +=
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.decrypt(req.body).toString(Charsets.UTF_8)
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":false,"error":"variant_mismatch"}""".toByteArray())
                    )
                },
                { req ->
                    ops +=
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.decrypt(req.body).toString(Charsets.UTF_8)
                    http(
                        checkNotNull(deviceCipher) {
                            "deviceCipher not initialized"
                        }.encrypt("""{"ok":true,"op":"logout"}""".toByteArray())
                    )
                }
            )
        ).also(fakes::add)

        val c = BridgeLanClient("bridge.local", port = fake.server.localPort, connectAddress = "127.0.0.1")
        val variantErr = assertThrows(BridgeLanException::class.java) {
            runBlocking {
                c.flashLanOta(
                    bytes = ByteArray(512),
                    boardVariant = "p4-wifi6",
                    info = parsedInfo,
                    username = "alice",
                    password = "s3cret"
                )
            }
        }
        assertEquals("variant_mismatch", variantErr.code)
        assertEquals(2, ops.size)
        assertTrue(ops[0].contains("\"op\":\"ota_begin\""))
        assertEquals("""{"op":"logout"}""", ops[1])
    }

    @Test
    fun invalidServerHostErrorHasClearMessage() {
        val err = BridgeLanException("invalid_server_host")
        assertEquals("invalid_server_host", err.code)
        assertEquals("Invalid server host. Enter a bare hostname like gate.example.com.", err.message)
    }

    @Test
    fun customSocketFactoryIsUsedWhenDialing() = runBlocking {
        val fake = FakeBridge { http(infoJson) }.also(fakes::add)
        val created = AtomicInteger(0)
        val factory = object : SocketFactory() {
            override fun createSocket(): Socket {
                created.incrementAndGet()
                return Socket()
            }

            override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                throw UnsupportedOperationException()

            override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(
                address: InetAddress?,
                port: Int,
                localAddress: InetAddress?,
                localPort: Int
            ): Socket = throw UnsupportedOperationException()
        }

        val c = BridgeLanClient(
            host = "bridge.local",
            port = fake.server.localPort,
            connectAddress = "127.0.0.1",
            socketFactory = factory
        )
        val info = c.getInfo()
        assertEquals("p4-eth", info.boardVariant)
        assertEquals(1, created.get())
    }

    @Test
    fun customAddressResolverEnforcesAllowedLanAddresses() {
        var queried: String? = null
        val c = BridgeLanClient(
            host = "bridge.local",
            addressResolver = { name ->
                queried = name
                arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)))
            }
        )
        val err = assertThrows(BridgeLanException::class.java) {
            runBlocking { c.getInfo() }
        }
        assertEquals("invalid_target", err.code)
        assertEquals("bridge.local", queried)
    }

    @Test
    fun cancellingDuringBlockedDnsLookupReturnsPromptlyWithoutConnecting() = runBlocking {
        val lookupStarted = CountDownLatch(1)
        val releaseLookup = CountDownLatch(1)
        val socketsCreated = AtomicInteger(0)
        val factory = object : SocketFactory() {
            override fun createSocket(): Socket {
                socketsCreated.incrementAndGet()
                return Socket()
            }

            override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                throw UnsupportedOperationException()

            override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(
                address: InetAddress?,
                port: Int,
                localAddress: InetAddress?,
                localPort: Int
            ): Socket = throw UnsupportedOperationException()
        }
        val c = BridgeLanClient(
            host = "bridge.local",
            socketFactory = factory,
            addressResolver = {
                lookupStarted.countDown()
                releaseLookup.await(10, TimeUnit.SECONDS)
                arrayOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 20)))
            }
        )
        try {
            val job = launch(Dispatchers.IO) { c.getInfo() }
            assertTrue(lookupStarted.await(5, TimeUnit.SECONDS))
            withTimeout(1_000) {
                job.cancelAndJoin()
            }
            assertTrue(job.isCancelled)
            assertEquals(0, socketsCreated.get())
        } finally {
            releaseLookup.countDown()
        }
    }
}
