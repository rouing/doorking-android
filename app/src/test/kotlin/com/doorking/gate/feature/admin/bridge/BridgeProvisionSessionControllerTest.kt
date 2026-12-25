package com.doorking.gate.feature.admin.bridge

import com.doorking.gate.core.network.BridgeLanClient
import com.doorking.gate.core.network.BridgeLanException
import com.doorking.gate.core.network.BridgeProvisionInfo
import com.doorking.gate.core.network.BridgeProvisionServer
import com.doorking.gate.core.network.BridgeSec2Client
import com.doorking.gate.core.network.FakeBridge
import com.doorking.gate.core.network.Sec2Cipher
import com.doorking.gate.core.network.Sec2Message
import com.doorking.gate.core.network.Sec2TestDevice
import com.doorking.gate.core.network.createTestBridgeLanClient
import com.doorking.gate.core.network.httpResponse
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeProvisionSessionControllerTest {

    private val fakes = mutableListOf<FakeBridge>()

    @After
    fun tearDown() = fakes.forEach(FakeBridge::close)

    private val linkedInfoJson = """{"ok":true,"deviceId":"0123456789abcdef","firmware":"1.20.0","boardVariant":"p4-eth",
        "chipRev":"v1.0","keySource":"nvs_sw","features":["identify_led"],"configured":true,"linked":true,
        "sec2Required":true,"serialReady":true,"network":{"link":"ethernet"}}""".replace("\n", "")

    private fun sec2Bridge(
        onLogoutStarted: (() -> Unit)? = null,
        logoutGate: CompletableDeferred<Unit>? = null,
        events: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    ): Pair<FakeBridge, (BridgeLanTarget) -> BridgeLanClient> {
        val device = Sec2TestDevice("alice", "s3cret", ByteArray(16) { (it + 1).toByte() })
        var deviceProof = ByteArray(0)
        var deviceCipher: Sec2Cipher? = null
        var cookie = 1

        val fake = FakeBridge { req ->
            val hasCookie = req.header("Cookie") == "session=$cookie"
            when (req.path) {
                "/api/prov/info" -> {
                    events += "info"
                    httpResponse(linkedInfoJson)
                }

                "/api/prov/sec2/session" -> when (val msg = BridgeSec2Client.decodeMessage(req.body)) {
                    is Sec2Message.Cmd0 -> {
                        events += "cmd0"
                        deviceProof = device.verify(msg.username, msg.clientPubkey)
                        cookie++
                        httpResponse(device.resp0(), extra = "Set-Cookie: session=$cookie; Path=/api/prov/sec2\r\n")
                    }

                    is Sec2Message.Cmd1 -> {
                        events += "cmd1"
                        if (!hasCookie || !msg.clientProof.contentEquals(device.m1)) {
                            httpResponse("""{"ok":false,"error":"sec2_auth_failed"}""", "401 Unauthorized")
                        } else {
                            val nonce = ByteArray(12).also { it[11] = 1 }
                            deviceCipher = Sec2Cipher(device.key.copyOfRange(0, 32), nonce)
                            httpResponse(device.resp1(deviceProof, nonce))
                        }
                    }

                    else -> httpResponse("""{"ok":false}""", "400 Bad Request")
                }

                "/api/prov/sec2/cmd" -> {
                    val cipher = deviceCipher
                    if (!hasCookie || cipher == null) {
                        httpResponse("""{"ok":false,"error":"auth_required"}""", "401 Unauthorized")
                    } else {
                        val plain = cipher.decrypt(req.body).decodeToString()
                        when {
                            plain.contains(""""op":"logout"""") -> {
                                events += "logout_start"
                                onLogoutStarted?.invoke()
                                if (logoutGate != null) runBlocking { logoutGate.await() }
                                val resp = cipher.encrypt("""{"ok":true}""".toByteArray())
                                deviceCipher?.close()
                                deviceCipher = null
                                events += "logout_done"
                                httpResponse(resp)
                            }

                            plain.contains(""""op":"info"""") -> {
                                events += "sec2_info"
                                httpResponse(cipher.encrypt(linkedInfoJson.toByteArray()))
                            }

                            else -> httpResponse(cipher.encrypt("""{"ok":true,"restart":false}""".toByteArray()))
                        }
                    }
                }

                else -> httpResponse("""{"ok":false}""", "404 Not Found")
            }
        }.also(fakes::add)

        return fake to { target -> createTestBridgeLanClient(target.host, fake.server.localPort, "127.0.0.1") }
    }

    @Test
    fun prefillIsPreservedAcrossFirstConnectAndClearedOnReconnect() = runBlocking {
        val (_, factory) = sec2Bridge()
        val controller = BridgeProvisionSessionController(
            initialUsername = "grant_user",
            initialPassword = "grant_password",
            lanClientFactory = factory
        )
        try {
            assertEquals("grant_user", controller.state.value.sec2User)
            assertEquals("grant_password", controller.state.value.sec2Pass)

            // First connect must keep prefilled credentials.
            controller.connectLan("bridge.local")
            assertNotNull(controller.state.value.info)
            assertEquals("grant_user", controller.state.value.sec2User)
            assertEquals("grant_password", controller.state.value.sec2Pass)

            // Reconnect tears down the existing loaded info and clears credentials.
            controller.connectLan("bridge.local")
            assertEquals("", controller.state.value.sec2User)
            assertEquals("", controller.state.value.sec2Pass)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun applyPrefillCredentialsIgnoresEmptyPrefillAndDoesNotOverwriteTypedValues() = runBlocking {
        val (_, factory) = sec2Bridge()
        val controller = BridgeProvisionSessionController(lanClientFactory = factory)
        try {
            controller.setSec2User("typed_user")
            controller.setSec2Pass("typed_pass")

            controller.applyPrefillCredentials("", "")
            assertEquals("typed_user", controller.state.value.sec2User)
            assertEquals("typed_pass", controller.state.value.sec2Pass)

            controller.applyPrefillCredentials("grant_user", "grant_pass")
            assertEquals("typed_user", controller.state.value.sec2User)
            assertEquals("typed_pass", controller.state.value.sec2Pass)

            controller.setSec2User("")
            controller.setSec2Pass("")
            controller.applyPrefillCredentials("grant_user", "grant_pass")
            assertEquals("grant_user", controller.state.value.sec2User)
            assertEquals("grant_pass", controller.state.value.sec2Pass)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun unlockAndReconnectAwaitLogoutBeforeOpeningNextSession() = runBlocking {
        val events = CopyOnWriteArrayList<String>()
        val (_, factory) = sec2Bridge(events = events)
        val controller = BridgeProvisionSessionController(
            initialUsername = "alice",
            initialPassword = "s3cret",
            lanClientFactory = factory
        )
        try {
            controller.connectLan("bridge.local")
            controller.unlockLanSec2()
            assertTrue(controller.state.value.sec2Unlocked)

            events.clear()
            controller.setSec2User("alice")
            controller.setSec2Pass("s3cret")
            controller.unlockLanSec2()

            val logoutDoneIdx = events.indexOf("logout_done")
            val cmd0Idx = events.indexOf("cmd0")
            assertTrue("Expected logout_done before next cmd0, events=$events", logoutDoneIdx in 0 until cmd0Idx)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun disconnectManagesBusyStateWhileLogoutIsInFlight() = runBlocking {
        val logoutStarted = CompletableDeferred<Unit>()
        val logoutGate = CompletableDeferred<Unit>()
        val (_, factory) = sec2Bridge(
            onLogoutStarted = { logoutStarted.complete(Unit) },
            logoutGate = logoutGate
        )
        val controller = BridgeProvisionSessionController(
            initialUsername = "alice",
            initialPassword = "s3cret",
            lanClientFactory = factory
        )
        try {
            controller.connectLan("bridge.local")
            controller.unlockLanSec2()
            assertTrue(controller.state.value.sec2Unlocked)

            val disconnectJob = launch { controller.disconnect() }
            withTimeout(10_000L) { logoutStarted.await() }
            assertTrue("busy must be true while disconnect awaits logout", controller.state.value.busy)

            logoutGate.complete(Unit)
            withTimeout(10_000L) { disconnectJob.join() }
            assertFalse("busy must reset to false after disconnect", controller.state.value.busy)
            assertFalse(controller.state.value.sec2Unlocked)
            assertNull(controller.state.value.info)
        } finally {
            logoutGate.complete(Unit)
            controller.dispose()
        }
    }

    @Test
    fun disposeAwaitsLogoutAndClearsCredentials() = runBlocking {
        val events = CopyOnWriteArrayList<String>()
        val (_, factory) = sec2Bridge(events = events)
        val controller = BridgeProvisionSessionController(
            initialUsername = "alice",
            initialPassword = "s3cret",
            lanClientFactory = factory
        )
        controller.connectLan("bridge.local")
        controller.unlockLanSec2()
        controller.setSec2User("leftover")
        controller.setSec2Pass("secret")
        events.clear()

        controller.dispose()
        assertEquals("", controller.state.value.sec2User)
        assertEquals("", controller.state.value.sec2Pass)
        withTimeout(3_000L) { controller.cleanupJob?.join() }
        assertTrue("dispose should send logout, events=$events", events.contains("logout_done"))
        assertEquals("", controller.state.value.sec2User)
        assertEquals("", controller.state.value.sec2Pass)
    }

    @Test
    fun failedReconnectClearsStaleInfoAndDoesNotRetainNewClient() = runBlocking {
        val (_, goodFactory) = sec2Bridge()
        val badFake = FakeBridge {
            httpResponse("""{"ok":false,"error":"busy"}""", "500 Internal Server Error")
        }.also(fakes::add)
        val factoryCalls = AtomicInteger(0)
        val controller = BridgeProvisionSessionController(
            lanClientFactory = { target ->
                when (factoryCalls.incrementAndGet()) {
                    1 -> goodFactory(target)
                    2 -> createTestBridgeLanClient(target.host, badFake.server.localPort, "127.0.0.1")
                    else -> goodFactory(target)
                }
            }
        )
        try {
            controller.connectLan("bridge-a.local")
            assertEquals("bridge-a.local", controller.state.value.connectedLanHost)
            assertNotNull(controller.state.value.info)

            controller.connectLan("bridge-b.local")
            assertNull("Failed reconnect must clear connected host", controller.state.value.connectedLanHost)
            assertNull("Failed reconnect must clear stale info", controller.state.value.info)
            assertEquals(BridgeFeedbackSeverity.ERROR, controller.state.value.feedback?.severity)

            // Subsequent refresh without reconnecting must fail closed rather than reusing the failed client.
            controller.refreshLanInfo()
            assertEquals(2, factoryCalls.get())
            assertEquals(BridgeFeedbackSeverity.ERROR, controller.state.value.feedback?.severity)

            controller.connectLan("bridge-a.local")
            assertEquals(3, factoryCalls.get())
            assertEquals("bridge-a.local", controller.state.value.connectedLanHost)
            assertNotNull(controller.state.value.info)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun lanTargetPropagatesNetworkSocketFactoryAndDisconnectBlocksFurtherOps() = runBlocking {
        val (_, factory) = sec2Bridge()
        val seenTarget = AtomicReference<BridgeLanTarget?>(null)
        val socketFactory = SocketFactory.getDefault()
        val controller = BridgeProvisionSessionController(
            lanClientFactory = { target ->
                seenTarget.set(target)
                factory(target)
            }
        )
        try {
            controller.connectLan(BridgeLanTarget("192.168.1.42", socketFactory = socketFactory))
            assertEquals("192.168.1.42", controller.state.value.connectedLanHost)
            assertEquals(socketFactory, seenTarget.get()?.socketFactory)

            controller.disconnect()
            assertNull(controller.state.value.connectedLanHost)
            assertNull(controller.state.value.info)
            val err = runCatching {
                controller.configureLan("""{"op":"configure","hostname":"dks"}""")
            }.exceptionOrNull()
            assertTrue(err is BridgeLanException && err.code == "not_connected")
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun overlappingOtaCancellationAndDisconnectKeepBusyTrueUntilLastOpFinishes() = runBlocking {
        val logoutStarted = CompletableDeferred<Unit>()
        val logoutGate = CompletableDeferred<Unit>()
        val (_, factory) = sec2Bridge(
            onLogoutStarted = { logoutStarted.complete(Unit) },
            logoutGate = logoutGate
        )
        val controller = BridgeProvisionSessionController(
            initialUsername = "alice",
            initialPassword = "s3cret",
            lanClientFactory = factory
        )
        val otaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            controller.connectLan("bridge.local")
            controller.unlockLanSec2()

            val otaStarted = CompletableDeferred<Unit>()
            controller.launchOtaJob(otaScope) {
                otaStarted.complete(Unit)
                delay(10_000L)
            }
            withTimeout(10_000L) { otaStarted.await() }
            assertTrue(controller.state.value.busy)

            val disconnectJob = launch { controller.disconnect() }
            withTimeout(10_000L) { logoutStarted.await() }
            // otaJob has been cancelled and joined, yet disconnect() is still awaiting logout.
            assertTrue("busy must stay true while disconnect holds the lock", controller.state.value.busy)

            logoutGate.complete(Unit)
            withTimeout(10_000L) { disconnectJob.join() }
            assertFalse(controller.state.value.busy)
        } finally {
            logoutGate.complete(Unit)
            otaScope.cancel()
            controller.dispose()
        }
    }

    @Test
    fun overlappingRunBusyAndOtaJobKeepBusyTrueUntilLastFinishes() = runBlocking {
        val (_, factory) = sec2Bridge()
        val controller = BridgeProvisionSessionController(lanClientFactory = factory)
        val otaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val saveStarted = CompletableDeferred<Unit>()
        val saveGate = CompletableDeferred<Unit>()
        val otaStarted = CompletableDeferred<Unit>()
        val otaGate = CompletableDeferred<Unit>()
        try {
            val saveJob = launch {
                controller.runBusy {
                    saveStarted.complete(Unit)
                    saveGate.await()
                }
            }
            withTimeout(10_000L) { saveStarted.await() }
            assertTrue(controller.state.value.busy)
            assertEquals(1, controller.state.value.activeBusyOps)

            val otaJob = controller.launchOtaJob(otaScope) {
                otaStarted.complete(Unit)
                otaGate.await()
            }
            withTimeout(10_000L) { otaStarted.await() }
            assertTrue(controller.state.value.busy)
            assertEquals(2, controller.state.value.activeBusyOps)

            otaGate.complete(Unit)
            withTimeout(10_000L) { otaJob.join() }
            // The count drops in a completion handler that can run just after join() returns, so await the state.
            withTimeout(3_000L) { controller.state.first { it.activeBusyOps == 1 } }
            assertTrue("busy must stay true while runBusy is still active", controller.state.value.busy)

            saveGate.complete(Unit)
            withTimeout(10_000L) { saveJob.join() }
            assertFalse("busy must reset to false after both finish", controller.state.value.busy)
            assertEquals(0, controller.state.value.activeBusyOps)
        } finally {
            saveGate.complete(Unit)
            otaGate.complete(Unit)
            otaScope.cancel()
            controller.dispose()
        }
    }

    @Test
    fun disposeDuringLaunchOtaJobDoesNotLeakBusyCount() = runBlocking {
        val (_, factory) = sec2Bridge()
        val controller = BridgeProvisionSessionController(lanClientFactory = factory)
        val otaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val otaStarted = CompletableDeferred<Unit>()
        val otaGate = CompletableDeferred<Unit>()
        try {
            val activeOta = controller.launchOtaJob(otaScope) {
                otaStarted.complete(Unit)
                otaGate.await()
            }
            withTimeout(10_000L) { otaStarted.await() }
            assertTrue(controller.state.value.busy)

            controller.dispose()
            withTimeout(3_000L) { controller.cleanupJob?.join() }
            withTimeout(3_000L) { activeOta.join() }
            withTimeout(3_000L) { controller.state.first { it.activeBusyOps == 0 } }
            assertFalse(controller.state.value.busy)

            val postDisposeJob = controller.launchOtaJob(otaScope) { }
            assertTrue(postDisposeJob.isCancelled)
            assertFalse(controller.state.value.busy)
            assertEquals(0, controller.state.value.activeBusyOps)
        } finally {
            otaGate.complete(Unit)
            otaScope.cancel()
            controller.dispose()
        }
    }

    @Test
    fun provisionDraftNormalizesEquivalentServerHosts() {
        val info = BridgeProvisionInfo(
            deviceId = "0123456789abcdef",
            firmware = "1.2.3",
            boardVariant = "p4-eth",
            chipRev = "v1.0",
            keySource = "nvs_sw",
            features = emptyList(),
            configured = true,
            linked = false,
            sec2Required = false,
            serialReady = true,
            claimCode = null,
            server = BridgeProvisionServer(host = "bridge.example.test")
        )
        val equivalentDraft = ProvisionConfigDraft(serverHost = "  Bridge.Example.Test.:443  ")
        assertFalse(equivalentDraft.hasChangesComparedTo(info, wifiAllowed = false))
        assertTrue(
            equivalentDraft.toConfigureJson(wifiAllowed = false).contains("\"serverHost\":\"bridge.example.test\"")
        )

        val changedDraft = ProvisionConfigDraft(serverHost = "  Other.Example.Test.:443  ")
        assertTrue(changedDraft.hasChangesComparedTo(info, wifiAllowed = false))
        assertTrue(changedDraft.toConfigureJson(wifiAllowed = false).contains("\"serverHost\":\"other.example.test\""))
    }
}
