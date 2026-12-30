package com.doorking.gate.widget

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingAuthInterceptor
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.StepUpCoordinator
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.tile.GateRelayTileConfig
import com.doorking.gate.tile.GateRelayTileManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GateWidgetRepositoryTest {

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

    private fun json(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    private fun gateWire(
        family: String = "series30",
        connType: String = "dks_cellular",
        liveRelays: Boolean = true,
        liveRelaysReason: String? = null,
        maxRelays: Int = 19,
        supportsRelay0: Boolean = true,
        includeOpenable: Boolean = true
    ): String {
        val caps = ApiClientFactory.json.encodeToString(
            GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = family,
                liveRelays = liveRelays,
                liveRelaysReason = liveRelaysReason,
                maxRelays = maxRelays,
                supportsRelay0 = supportsRelay0
            )
        )
        val openable = if (includeOpenable) """"openableRelays":[0,1,2],""" else ""
        return """"connType":"$connType","systemFamily":"$family",$openable"capabilities":$caps"""
    }

    @Test
    fun returnsSignedOutSnapshotWhenNoTokenStored() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = null)
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertFalse(snap.signedIn)
        assertFalse(snap.canBuzz)
        assertEquals("Signed out", snap.statusText)
    }

    @Test
    fun returnsSignedOutSnapshotWithoutNetworkWhenServerUrlBlank() = runBlocking {
        val storage = FakeSessionStorage(initialServerUrl = "", initialToken = "dks_${"1".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertFalse(snap.signedIn)
        assertFalse(snap.canBuzz)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun resolvesResidentReadySnapshotAndBuzzesGate() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        includeOpenable = false
                    )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                )

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    200,
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                request.path == "/api/portal/gates/2145550100/buzz" -> json(
                    200,
                    """{"ok":true,"alreadyOpen":false,"cooldownSeconds":20}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"5".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertTrue(snap.signedIn)
        assertTrue(snap.canBuzz)
        assertEquals("Oakridge", snap.gateName)
        assertEquals("Main Gate", snap.buzzRelayName)
        assertEquals("Ready", snap.statusText)
        assertEquals(0, snap.cooldownSeconds)

        val outcome = GateWidgetRepository.buzz(api, "2145550100", 0, "Main Gate", "101")
        assertTrue(outcome is WidgetBuzzOutcome.Opened)
        val opened = outcome as WidgetBuzzOutcome.Opened
        assertEquals("Main Gate opened!", opened.message)
        assertEquals(20, opened.cooldownSeconds)
    }

    @Test
    fun reportsBusyAndCooldownFailureCleanly() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        includeOpenable = false
                    )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                )

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    200,
                    """{"available":false,"busyReason":"pulling residents","percent":45,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                request.path == "/api/portal/gates/2145550100/buzz" -> json(
                    429,
                    """{"error":"Please wait 18 seconds before opening the gate again."}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"6".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertFalse(snap.canBuzz)
        assertEquals("Busy 45%", snap.statusText)

        val failed = GateWidgetRepository.buzz(api, "2145550100", 0, "Main Gate", "101")
        assertTrue(failed is WidgetBuzzOutcome.Failed)
        assertTrue((failed as WidgetBuzzOutcome.Failed).message.contains("18 seconds"))
    }

    @Test
    fun populatesAllVisibleRelaysInSnapshotWhileKeepingPrimaryRelay() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """
                    {
                      "gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(includeOpenable = false)}},
                      "unit":{"directoryCode":"101","name":"Jordan"},
                      "portal":{
                        "enabled":true,
                        "buzzEnabled":true,
                        "buzzRelays":[0,1,2],
                        "buzzRelayLabels":[
                          {"relay":0,"name":"Main Gate"},
                          {"relay":1,"name":"Exit Gate"},
                          {"relay":2,"name":"Walk Gate"}
                        ]
                      },
                      "reroll":{"remainingToday":1}
                    }
                    """.trimIndent()
                )

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    200,
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertTrue(snap.signedIn)
        assertTrue(snap.canBuzz)
        assertEquals(0, snap.buzzRelay)
        assertEquals("Main Gate", snap.buzzRelayName)
        assertEquals(
            listOf(
                WidgetRelayEntry(0, "Main Gate"),
                WidgetRelayEntry(1, "Exit Gate"),
                WidgetRelayEntry(2, "Walk Gate")
            ),
            snap.relays
        )
    }

    @Test
    fun buzzSkipsInteractiveStepUpPromptAndReturnsFailureMessage() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/portal/gates/2145550100/buzz" -> json(
                    403,
                    """{"error":"Step-up confirmation required","stepUp":true}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"8".repeat(64)}")
        var stepUpPrompted = false
        val interceptor = DoorkingAuthInterceptor(
            sessionStorage = storage,
            authEvents = AuthEventBus(),
            json = ApiClientFactory.json,
            stepUpCoordinator = StepUpCoordinator {
                stepUpPrompted = true
                false
            }
        )
        val okHttp = ApiClientFactory.createOkHttp(storage, AuthEventBus(), authInterceptor = interceptor)
        val api = ApiClientFactory.createApi(okHttp, "$baseUrl/")

        val outcome = GateWidgetRepository.buzz(
            api = api,
            gatePhone = "2145550100",
            relay = 0,
            relayName = "Main Gate",
            unitCode = "101"
        )
        assertFalse("Background widget buzz must not trigger interactive step-up UI", stepUpPrompted)
        assertTrue(outcome is WidgetBuzzOutcome.Failed)
        val failed = outcome as WidgetBuzzOutcome.Failed
        assertEquals("step_up", failed.outcomeCode)
        assertEquals("Confirm in app", failed.message)
    }

    @Test
    fun buzzReportsAlreadyOpenMessageCleanly() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/portal/gates/2145550100/buzz" -> json(
                    200,
                    """{"ok":true,"alreadyOpen":true,"cooldownSeconds":0}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val outcome = GateWidgetRepository.buzz(api, "2145550100", 0, "Main Gate", "101")
        assertTrue(outcome is WidgetBuzzOutcome.Opened)
        val opened = outcome as WidgetBuzzOutcome.Opened
        assertEquals("Main Gate already open", opened.message)
        assertEquals(0, opened.cooldownSeconds)
        assertTrue(opened.alreadyOpen)
    }

    @Test
    fun fetchSnapshotClearsTokenWhenSessionReportsLoggedOut() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(200, """{"loggedIn":false,"user":""}""")
                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"a".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertFalse(snap.signedIn)
        assertNull(storage.awaitLoaded().sessionToken)
    }

    @Test
    fun pendingPinConfigRoundTripsThroughJson() {
        val original = PendingPinConfig(
            gatePhone = "2145550100",
            gateName = "Oakridge",
            relay = 2,
            relayName = "Walk Gate",
            unitCode = "101",
            systemFamily = GateSystemFamilies.SERIES1812,
            connType = GateConnTypes.NETWORK_TCP,
            createdAtMs = 1_700_000_000_000L
        )
        val encoded = ApiClientFactory.json.encodeToString(original)
        val decoded = ApiClientFactory.json.decodeFromString<PendingPinConfig>(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun buzzPropagatesCancellationException() = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestStarted.countDown()
                releaseServer.await(5, TimeUnit.SECONDS)
                return json(200, """{"ok":true}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"b".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        var caughtCancellation = false
        var returnedOutcome: WidgetBuzzOutcome? = null
        val job = launch(Dispatchers.IO) {
            try {
                returnedOutcome = GateWidgetRepository.buzz(api, "2145550100", 0, "Main Gate", "101")
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        try {
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("CancellationException must propagate instead of returning Failed", caughtCancellation)
            assertNull(returnedOutcome)
        } finally {
            releaseServer.countDown()
        }
    }

    @Test
    fun resolveTinyTileStateUsesMutedStylingWhenSignedOutOrUnavailable() {
        val signedOut = resolveTinyTileState(GateWidgetSnapshot(signedIn = false, canBuzz = false))
        assertEquals(TinyTileStyle.MUTED, signedOut.style)
        assertEquals("Sign in", signedOut.label)

        val unavailable = resolveTinyTileState(
            GateWidgetSnapshot(signedIn = true, canBuzz = false, statusText = "Busy 45%", buzzRelayName = "Main Gate")
        )
        assertEquals(TinyTileStyle.MUTED, unavailable.style)
        assertEquals("Busy 45%", unavailable.label)

        val unavailableBlankStatus = resolveTinyTileState(
            GateWidgetSnapshot(signedIn = true, canBuzz = false, statusText = "  ", buzzRelayName = "Main Gate")
        )
        assertEquals(TinyTileStyle.MUTED, unavailableBlankStatus.style)
        assertEquals("Gate", unavailableBlankStatus.label)

        val active = resolveTinyTileState(
            GateWidgetSnapshot(signedIn = true, canBuzz = true, buzzRelayName = "Main Gate")
        )
        assertEquals(TinyTileStyle.ACTIVE, active.style)
        assertEquals("Main Gate", active.label)

        val busy = resolveTinyTileState(
            GateWidgetSnapshot(signedIn = true, canBuzz = true, busy = true, buzzRelayName = "Main Gate")
        )
        assertEquals(TinyTileStyle.BUSY, busy.style)
        assertEquals("Opening…", busy.label)

        val opened = resolveTinyTileState(
            GateWidgetSnapshot(
                signedIn = true,
                canBuzz = true,
                statusText = "Opened!",
                statusTone = GateWidgetSnapshot.TONE_SUCCESS,
                buzzRelayName = "Main Gate"
            )
        )
        assertEquals(TinyTileStyle.OPENED, opened.style)
        assertEquals("Opened!", opened.label)

        val openedByRelayName = resolveTinyTileState(
            GateWidgetSnapshot(
                signedIn = true,
                canBuzz = true,
                statusText = "Main Gate opened!",
                statusTone = GateWidgetSnapshot.TONE_SUCCESS,
                buzzRelayName = "Main Gate"
            )
        )
        assertEquals(TinyTileStyle.OPENED, openedByRelayName.style)
        assertEquals("Opened!", openedByRelayName.label)

        val alreadyOpen = resolveTinyTileState(
            GateWidgetSnapshot(
                signedIn = true,
                canBuzz = true,
                statusText = "Main Gate already open",
                statusTone = GateWidgetSnapshot.TONE_SUCCESS,
                buzzRelayName = "Main Gate"
            )
        )
        assertEquals(TinyTileStyle.OPENED, alreadyOpen.style)
        assertEquals("Already open", alreadyOpen.label)
    }

    @Test
    fun resolveSingleTileStateCoversAllSixStatesAndCooldownRounding() {
        val now = 100_000L

        // 1. UNCONFIGURED takes highest priority
        val unconfigured = resolveSingleTileState(
            isConfigured = false,
            relayName = "Main Gate",
            status = "Opening…",
            busy = true,
            opened = true,
            isError = true,
            cooldownUntilMs = now + 15_000L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.UNCONFIGURED, unconfigured.style)
        assertEquals("Set up", unconfigured.displayText)
        assertTrue(unconfigured.clickable)

        // 2. BUSY overrides opened, error, and cooldown
        val busyDefault = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = true,
            opened = true,
            isError = true,
            cooldownUntilMs = now + 15_000L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.BUSY, busyDefault.style)
        assertEquals("Opening…", busyDefault.displayText)
        assertFalse(busyDefault.clickable)

        val busyCustom = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "Connecting…",
            busy = true,
            opened = false,
            isError = false,
            cooldownUntilMs = 0L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.BUSY, busyCustom.style)
        assertEquals("Connecting…", busyCustom.displayText)
        assertFalse(busyCustom.clickable)

        // 3. OPENED overrides error and active cooldown
        val openedDefault = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = false,
            opened = true,
            isError = true,
            cooldownUntilMs = now + 20_000L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.OPENED, openedDefault.style)
        assertEquals("Opened!", openedDefault.displayText)
        assertFalse(openedDefault.clickable)

        // 4. ERROR overrides active cooldown and remains clickable for retry
        val errorDefault = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "   ",
            busy = false,
            opened = false,
            isError = true,
            cooldownUntilMs = now + 10_000L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.ERROR, errorDefault.style)
        assertEquals("Failed", errorDefault.displayText)
        assertTrue(errorDefault.clickable)

        val errorCustom = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "Gate busy",
            busy = false,
            opened = false,
            isError = true,
            cooldownUntilMs = 0L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.ERROR, errorCustom.style)
        assertEquals("Gate busy", errorCustom.displayText)
        assertTrue(errorCustom.clickable)

        // 5. COOLDOWN rounds remaining seconds up cleanly
        val cooldown1ms = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = false,
            opened = false,
            isError = false,
            cooldownUntilMs = now + 1L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.COOLDOWN, cooldown1ms.style)
        assertEquals("Wait 1s", cooldown1ms.displayText)
        assertFalse(cooldown1ms.clickable)

        val cooldownExact1s = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = false,
            opened = false,
            isError = false,
            cooldownUntilMs = now + 1_000L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.COOLDOWN, cooldownExact1s.style)
        assertEquals("Wait 1s", cooldownExact1s.displayText)
        assertFalse(cooldownExact1s.clickable)

        val cooldownCeil2s = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = false,
            opened = false,
            isError = false,
            cooldownUntilMs = now + 1_001L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.COOLDOWN, cooldownCeil2s.style)
        assertEquals("Wait 2s", cooldownCeil2s.displayText)
        assertFalse(cooldownCeil2s.clickable)

        val cooldown15s = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = false,
            opened = false,
            isError = false,
            cooldownUntilMs = now + 14_500L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.COOLDOWN, cooldown15s.style)
        assertEquals("Wait 15s", cooldown15s.displayText)
        assertFalse(cooldown15s.clickable)

        // 6. Expired cooldown transitions cleanly to READY
        val expiredAtBoundary = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = false,
            opened = false,
            isError = false,
            cooldownUntilMs = now,
            nowMs = now
        )
        assertEquals(SingleTileStyle.READY, expiredAtBoundary.style)
        assertEquals("Main Gate", expiredAtBoundary.displayText)
        assertTrue(expiredAtBoundary.clickable)

        val expiredInPast = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "",
            busy = false,
            opened = false,
            isError = false,
            cooldownUntilMs = now - 5_000L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.READY, expiredInPast.style)
        assertEquals("Main Gate", expiredInPast.displayText)
        assertTrue(expiredInPast.clickable)

        // 7. READY uses status when provided, otherwise relayName
        val ready = resolveSingleTileState(
            isConfigured = true,
            relayName = "Walk Gate",
            status = "",
            busy = false,
            opened = false,
            isError = false,
            cooldownUntilMs = 0L,
            nowMs = now
        )
        assertEquals(SingleTileStyle.READY, ready.style)
        assertEquals("Walk Gate", ready.displayText)
        assertTrue(ready.clickable)
    }

    @Test
    fun localResetWaitsForANewerBuzzAndClearsOnceTheDeadlinePassed() {
        assertEquals(10L, GateWidgetUpdater.localResetWaitSeconds(recordedDeadlineMs = 20_000L, nowMs = 10_500L))
        assertEquals(null, GateWidgetUpdater.localResetWaitSeconds(recordedDeadlineMs = 20_000L, nowMs = 20_000L))
        assertEquals(null, GateWidgetUpdater.localResetWaitSeconds(recordedDeadlineMs = 0L, nowMs = 5L))
    }

    @Test
    fun computeTapToActCooldownResetRestoresUnknownAndCanBuzz() {
        val fromWait = GateWidgetUpdater.computeTapToActCooldownReset(
            canBuzz = false,
            statusText = "Wait 15s",
            isBusy = false
        )
        assertEquals(
            GateWidgetUpdater.CooldownResetState(
                canBuzz = true,
                statusText = "Unknown",
                statusTone = GateWidgetSnapshot.TONE_NEUTRAL
            ),
            fromWait
        )

        val whileBusy = GateWidgetUpdater.computeTapToActCooldownReset(
            canBuzz = false,
            statusText = "Wait 15s",
            isBusy = true
        )
        assertNull(whileBusy)

        val alreadyIdle = GateWidgetUpdater.computeTapToActCooldownReset(
            canBuzz = true,
            statusText = "Unknown",
            isBusy = false
        )
        assertNull(alreadyIdle)
    }

    @Test
    fun decodeRelaysCachesParsedListAcrossRepeatedExactSizePasses() {
        val raw = """[{"relay":0,"name":"Main Gate"},{"relay":1,"name":"Walk Gate"}]"""
        val first = GateQuickWidget.decodeRelays(raw)
        val second = GateQuickWidget.decodeRelays(raw)
        assertEquals(
            listOf(WidgetRelayEntry(0, "Main Gate"), WidgetRelayEntry(1, "Walk Gate")),
            first
        )
        assertSame("Identical raw JSON must reuse cached relay list instance", first, second)

        val changed = GateQuickWidget.decodeRelays("""[{"relay":2,"name":"Side Gate"}]""")
        assertEquals(listOf(WidgetRelayEntry(2, "Side Gate")), changed)

        assertTrue(GateQuickWidget.decodeRelays(null).isEmpty())
        assertTrue(GateQuickWidget.decodeRelays("   ").isEmpty())
        assertTrue(GateQuickWidget.decodeRelays("not-json").isEmpty())
    }

    @Test
    fun populatesCooldownSecondsAndDisablesBuzzDuringCooldown() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        includeOpenable = false
                    )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                )

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    200,
                    """{"available":true,"cooldownSeconds":18,"liveRelaysSupported":true}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"c".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertTrue(snap.signedIn)
        assertFalse(snap.canBuzz)
        assertEquals("Wait 18s", snap.statusText)
        assertEquals(GateWidgetSnapshot.TONE_NEUTRAL, snap.statusTone)
        assertEquals(18, snap.cooldownSeconds)
    }

    @Test
    fun fetchSnapshotPropagatesCancellationExceptionDuringListGates() = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/session" -> json(200, """{"loggedIn":true,"user":"admin"}""")

                "/api/gates" -> {
                    requestStarted.countDown()
                    releaseServer.await(5, TimeUnit.SECONDS)
                    json(200, """{"gates":[{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire()}}]}""")
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"d".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        var caughtCancellation = false
        var returnedSnapshot: GateWidgetSnapshot? = null
        val job = launch(Dispatchers.IO) {
            try {
                returnedSnapshot = GateWidgetRepository.fetchSnapshot(storage, api)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        try {
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("CancellationException during listGates must propagate", caughtCancellation)
            assertNull(returnedSnapshot)
        } finally {
            releaseServer.countDown()
        }
    }

    @Test
    fun fetchSnapshotPropagatesCancellationExceptionDuringGetPortalMe() = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> {
                    requestStarted.countDown()
                    releaseServer.await(5, TimeUnit.SECONDS)
                    json(
                        200,
                        """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                            includeOpenable = false
                        )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                    )
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"e".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        var caughtCancellation = false
        var returnedSnapshot: GateWidgetSnapshot? = null
        val job = launch(Dispatchers.IO) {
            try {
                returnedSnapshot = GateWidgetRepository.fetchSnapshot(storage, api)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        try {
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("CancellationException during getPortalMe must propagate", caughtCancellation)
            assertNull(returnedSnapshot)
        } finally {
            releaseServer.countDown()
        }
    }

    @Test
    fun fetchSnapshotPropagatesCancellationExceptionDuringGetPortalStatus() = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        includeOpenable = false
                    )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                )

                request.path == "/api/portal/gates/2145550100/status" -> {
                    requestStarted.countDown()
                    releaseServer.await(5, TimeUnit.SECONDS)
                    json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"f".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        var caughtCancellation = false
        var returnedSnapshot: GateWidgetSnapshot? = null
        val job = launch(Dispatchers.IO) {
            try {
                returnedSnapshot = GateWidgetRepository.fetchSnapshot(storage, api)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        try {
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("CancellationException during getPortalStatus must propagate", caughtCancellation)
            assertNull(returnedSnapshot)
        } finally {
            releaseServer.countDown()
        }
    }

    @Test
    fun previewSnapshotContainsCleanSampleRelaysWithoutSideEffects() {
        val preview = GateQuickWidget.previewSnapshot()
        assertTrue(preview.signedIn)
        assertTrue(preview.canBuzz)
        assertEquals("", preview.gatePhone)
        assertEquals(
            listOf(WidgetRelayEntry(0, "Main Gate"), WidgetRelayEntry(1, "Walk Gate")),
            preview.relays
        )
    }

    @Test
    fun fetchSnapshotFetchesPortalMeAndStatusInParallel() = runBlocking {
        val bothInFlight = CountDownLatch(2)
        val ranConcurrently = AtomicBoolean(true)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> {
                    bothInFlight.countDown()
                    if (!bothInFlight.await(3, TimeUnit.SECONDS)) {
                        ranConcurrently.set(false)
                        json(504, """{"error":"getPortalStatus did not run in parallel"}""")
                    } else {
                        json(
                            200,
                            """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                                includeOpenable = false
                            )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                        )
                    }
                }

                request.path == "/api/portal/gates/2145550100/status" -> {
                    bothInFlight.countDown()
                    if (!bothInFlight.await(3, TimeUnit.SECONDS)) {
                        ranConcurrently.set(false)
                        json(504, """{"error":"getPortalMe did not run in parallel"}""")
                    } else {
                        json(200, """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":true}""")
                    }
                }

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"1".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(
            storage,
            api,
            knownGatePhone = "2145550100",
            knownTapToActOnly = false
        )
        assertTrue("getPortalMe and getPortalStatus must run concurrently", ranConcurrently.get())
        assertEquals(0L, bothInFlight.count)
        assertTrue(snap.signedIn)
        assertTrue(snap.canBuzz)
        assertEquals("Oakridge", snap.gateName)
        assertEquals("Ready", snap.statusText)
    }

    @Test
    fun fetchSnapshotSurvivesPortalStatusErrorWhenMeSucceedsInParallel() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",${gateWire()}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        includeOpenable = false
                    )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                )

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    500,
                    """{"error":"transient error"}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"2".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertTrue(snap.signedIn)
        assertTrue(snap.canBuzz)
        assertEquals("Ready", snap.statusText)
        assertEquals(0, snap.cooldownSeconds)
    }

    @Test
    fun resolveSyncQueueSeparatesImmediateSyncFromDelayedCooldownSync() {
        val (immediateKeepName, immediateKeepPolicy) = GateWidgetUpdater.resolveSyncQueue(
            delaySeconds = 0L,
            policy = ExistingWorkPolicy.KEEP
        )
        assertEquals("doorking_widget_sync", immediateKeepName)
        assertEquals(ExistingWorkPolicy.KEEP, immediateKeepPolicy)

        val (immediateReplaceName, immediateReplacePolicy) = GateWidgetUpdater.resolveSyncQueue(
            delaySeconds = 0L,
            policy = ExistingWorkPolicy.REPLACE
        )
        assertEquals("doorking_widget_sync", immediateReplaceName)
        assertEquals(ExistingWorkPolicy.REPLACE, immediateReplacePolicy)

        val (cooldownName, cooldownPolicy) = GateWidgetUpdater.resolveSyncQueue(
            delaySeconds = 15L,
            policy = ExistingWorkPolicy.KEEP,
            gatePhone = "2145550100"
        )
        assertEquals("doorking_widget_cooldown_sync_2145550100", cooldownName)
        assertEquals(ExistingWorkPolicy.REPLACE, cooldownPolicy)
        assertNotEquals(immediateKeepName, cooldownName)

        val (followupName, followupPolicy) = GateWidgetUpdater.resolveSyncQueue(
            delaySeconds = 5L,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE,
            gatePhone = "2145550100"
        )
        assertEquals("doorking_widget_cooldown_sync_2145550100", followupName)
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, followupPolicy)

        assertNotEquals(
            GateWidgetUpdater.buzzWorkName("2145550100"),
            GateWidgetUpdater.buzzWorkName("2145550199")
        )
        assertNotEquals(
            GateWidgetUpdater.cooldownSyncWorkName("2145550100"),
            GateWidgetUpdater.cooldownSyncWorkName("2145550199")
        )
    }

    @Test
    fun resolveSyncedCooldownSecondsPreservesActiveDeadline() {
        assertEquals(
            12,
            GateWidgetUpdater.resolveSyncedCooldownSeconds(
                incomingCooldownSeconds = 0,
                recordedDeadlineMs = 111_500L,
                nowMs = 100_000L
            )
        )
        assertEquals(
            20,
            GateWidgetUpdater.resolveSyncedCooldownSeconds(
                incomingCooldownSeconds = 20,
                recordedDeadlineMs = 111_500L,
                nowMs = 100_000L
            )
        )
        assertEquals(
            0,
            GateWidgetUpdater.resolveSyncedCooldownSeconds(
                incomingCooldownSeconds = 0,
                recordedDeadlineMs = 100_000L,
                nowMs = 100_000L
            )
        )
    }

    @Test
    fun buzzInFlightDefersConcurrentSyncUntilAllOverlappingBuzzesFinish() {
        GateWidgetUpdater.buzzInFlight.set(0)
        GateWidgetUpdater.consumeDeferredSync()
        try {
            assertFalse(GateWidgetUpdater.shouldDeferSyncForBuzz())
            assertFalse(GateWidgetUpdater.consumeDeferredSync())

            GateWidgetUpdater.buzzInFlight.incrementAndGet()
            GateWidgetUpdater.buzzInFlight.incrementAndGet()
            assertTrue(GateWidgetUpdater.shouldDeferSyncForBuzz())

            assertEquals(1, GateWidgetUpdater.buzzInFlight.decrementAndGet())
            assertTrue(GateWidgetUpdater.shouldDeferSyncForBuzz())

            assertEquals(0, GateWidgetUpdater.buzzInFlight.decrementAndGet())
            assertFalse(GateWidgetUpdater.shouldDeferSyncForBuzz())
            assertTrue(
                "Deferred sync must be consumed after all buzzes finish",
                GateWidgetUpdater.consumeDeferredSync()
            )
            assertFalse("Deferred sync flag must clear once consumed", GateWidgetUpdater.consumeDeferredSync())
        } finally {
            GateWidgetUpdater.buzzInFlight.set(0)
            GateWidgetUpdater.consumeDeferredSync()
        }
    }

    @Test
    fun resolveSingleTileStateAutoExpiresStaleBusyAfterSixtySeconds() {
        val startedAt = 100_000L

        val stillBusy = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "Opening…",
            busy = true,
            opened = false,
            isError = false,
            cooldownUntilMs = 0L,
            nowMs = startedAt + 59_999L,
            busySinceMs = startedAt
        )
        assertEquals(SingleTileStyle.BUSY, stillBusy.style)
        assertEquals("Opening…", stillBusy.displayText)
        assertFalse(stillBusy.clickable)

        val expiredToReady = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "Opening…",
            busy = true,
            opened = false,
            isError = false,
            cooldownUntilMs = 0L,
            nowMs = startedAt + 60_000L,
            busySinceMs = startedAt
        )
        assertEquals(SingleTileStyle.READY, expiredToReady.style)
        assertEquals("Main Gate", expiredToReady.displayText)
        assertTrue(expiredToReady.clickable)

        val expiredToCooldown = resolveSingleTileState(
            isConfigured = true,
            relayName = "Main Gate",
            status = "Opening…",
            busy = true,
            opened = false,
            isError = false,
            cooldownUntilMs = startedAt + 75_000L,
            nowMs = startedAt + 60_000L,
            busySinceMs = startedAt
        )
        assertEquals(SingleTileStyle.COOLDOWN, expiredToCooldown.style)
        assertEquals("Wait 15s", expiredToCooldown.displayText)
        assertFalse(expiredToCooldown.clickable)
    }

    @Test
    fun isRelayBuzzButtonEnabledDisablesDuringBusyAndOpenedWindow() {
        assertTrue(
            isRelayBuzzButtonEnabled(
                GateWidgetSnapshot(signedIn = true, canBuzz = true, busy = false, statusText = "Ready")
            )
        )
        assertFalse(
            isRelayBuzzButtonEnabled(
                GateWidgetSnapshot(signedIn = true, canBuzz = true, busy = true, statusText = "Opening…")
            )
        )
        assertFalse(
            isRelayBuzzButtonEnabled(
                GateWidgetSnapshot(signedIn = true, canBuzz = true, busy = false, statusText = "Opened!")
            )
        )
        assertFalse(
            isRelayBuzzButtonEnabled(
                GateWidgetSnapshot(signedIn = true, canBuzz = true, busy = false, statusText = "Main Gate opened!")
            )
        )
        assertFalse(
            isRelayBuzzButtonEnabled(
                GateWidgetSnapshot(
                    signedIn = true,
                    canBuzz = true,
                    busy = false,
                    statusText = "Main Gate already open"
                )
            )
        )
    }

    @Test
    fun gateRelayTileSyncPlanGuardsEmptySyncAndKeepsSlotZeroEnabledOnClear() {
        // Transient empty relay list must not wipe saved slots or disable Quick Settings tiles
        assertNull(GateRelayTileManager.computeSyncPlan(emptyList()))
        assertNull(GateRelayTileManager.computeSyncPlan(emptyList(), allowClear = false))

        // Explicit sign-out clearAll wipes saved slots but keeps Slot 0 enabled to prevent SystemUI orphaning
        val clearPlan = GateRelayTileManager.computeSyncPlan(emptyList(), allowClear = true)
        val actualClearPlan = checkNotNull(clearPlan) { "Expected clear plan" }
        assertTrue(actualClearPlan.nextSlots.isEmpty())
        assertEquals(listOf(true, false, false, false), actualClearPlan.enabledBySlot)

        // Two relays enable slots 0..1 and disable slots 2..3
        val twoRelays = listOf(
            GateRelayTileConfig("2145550100", "Oakridge", 0, "Main Gate", "101"),
            GateRelayTileConfig("2145550100", "Oakridge", 1, "Walk Gate", "101")
        )
        val twoPlan = GateRelayTileManager.computeSyncPlan(twoRelays)
        assertEquals(twoRelays, twoPlan?.nextSlots)
        assertEquals(listOf(true, true, false, false), twoPlan?.enabledBySlot)

        // More than MAX_SLOTS relays clamps cleanly to MAX_SLOTS
        val fiveRelays = (0..4).map { idx ->
            GateRelayTileConfig("2145550100", "Oakridge", idx, "Gate $idx", "101")
        }
        val clampedPlan = GateRelayTileManager.computeSyncPlan(fiveRelays)
        assertEquals(GateRelayTileManager.MAX_SLOTS, clampedPlan?.nextSlots?.size)
        assertEquals(listOf(true, true, true, true), clampedPlan?.enabledBySlot)
    }

    @Test
    fun syncVisibleRelaysNoOpsOnEmptyListWhenAllowClearIsFalse() = runBlocking {
        val failingContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context =
                throw AssertionError("Transient empty sync must not touch SharedPreferences or PackageManager")
        }
        GateRelayTileManager.syncVisibleRelays(failingContext, emptyList())
    }

    @Test
    fun appUpdatedReceiverIgnoresNonPackageReplacedIntents() {
        assertTrue(AppUpdatedReceiver.isPackageReplacedAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(AppUpdatedReceiver.isPackageReplacedAction(null))
        assertFalse(AppUpdatedReceiver.isPackageReplacedAction(""))
        assertFalse(AppUpdatedReceiver.isPackageReplacedAction(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(AppUpdatedReceiver.isPackageReplacedAction(Intent.ACTION_PACKAGE_REPLACED))

        val failingContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context =
                throw AssertionError("AppUpdatedReceiver must ignore non-MY_PACKAGE_REPLACED intents")
        }
        val receiver = AppUpdatedReceiver()
        receiver.onReceive(failingContext, null)
        receiver.onReceive(
            failingContext,
            object : Intent() {
                override fun getAction(): String? = null
            }
        )
        receiver.onReceive(
            failingContext,
            object : Intent() {
                override fun getAction(): String = Intent.ACTION_BOOT_COMPLETED
            }
        )
        receiver.onReceive(
            failingContext,
            object : Intent() {
                override fun getAction(): String = Intent.ACTION_PACKAGE_REPLACED
            }
        )
    }

    @Test
    fun series4eGateOffersNoRelayActionsAndShowsFamilyUnavailableCopy() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Cedar Entry","role":"resident",${gateWire(
                        "series4e",
                        liveRelays = false,
                        liveRelaysReason = "family"
                    )}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Cedar Entry",${gateWire(
                        "series4e",
                        liveRelays = false,
                        liveRelaysReason = "family",
                        includeOpenable = false
                    )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                )

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    200,
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"6".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertTrue(snap.signedIn)
        assertFalse(snap.canBuzz)
        assertTrue(snap.liveRelaysUnavailable)
        assertTrue(snap.relays.isEmpty())
        assertEquals("Unavailable", snap.statusText)
        assertEquals("Live relay control is not supported on Series 4E gates.", snap.subtitle)
        assertFalse(snap.subtitle.contains("System Settings", ignoreCase = true))
        assertFalse(snap.subtitle.contains("revision", ignoreCase = true))
    }

    @Test
    fun boardRevisionBlockedGateOffersNoRelayActionsAndHidesRevisionDetails() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/session" -> json(
                    200,
                    """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident","boardRevision":"C",${gateWire(
                        "series30",
                        liveRelays = false,
                        liveRelaysReason = "boardRevision"
                    )}}}"""
                )

                request.path?.startsWith("/api/portal/gates/2145550100/me") == true -> json(
                    200,
                    """{"gate":{"phoneNumber":"2145550100","siteName":"Oakridge",${gateWire(
                        "series30",
                        liveRelays = false,
                        liveRelaysReason = "boardRevision",
                        includeOpenable = false
                    )}},"unit":{"directoryCode":"101","name":"Jordan"},"portal":{"enabled":true,"buzzEnabled":true,"buzzRelays":[0],"buzzRelayLabels":[{"relay":0,"name":"Main Gate"}]},"reroll":{"remainingToday":1}}"""
                )

                request.path == "/api/portal/gates/2145550100/status" -> json(
                    200,
                    """{"available":true,"cooldownSeconds":0,"liveRelaysSupported":false}"""
                )

                else -> json(404, """{"error":"not found"}""")
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"7".repeat(64)}")
        val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")

        val snap = GateWidgetRepository.fetchSnapshot(storage, api)
        assertTrue(snap.signedIn)
        assertFalse(snap.canBuzz)
        assertTrue(snap.liveRelaysUnavailable)
        assertTrue(snap.relays.isEmpty())
        assertEquals("Unavailable", snap.statusText)
        assertEquals("Live relay control is not available on this gate.", snap.subtitle)
        assertFalse(snap.subtitle.contains("System Settings", ignoreCase = true))
        assertFalse(snap.subtitle.contains("revision", ignoreCase = true))
        assertFalse(snap.subtitle.contains(" C"))
    }

    @Test
    fun quickBuzzFailureRecoveryWaitsConfirmDelayThenEnqueuesSyncOrResetsTapToAct() = runBlocking {
        val observedDelays = mutableListOf<Long>()
        var localResets = 0
        var syncEnqueues = 0

        BuzzGateWidgetWorker.recoverAfterQuickBuzzFailure(
            tapToActOnly = false,
            delayFn = { observedDelays += it },
            onResetLocal = { localResets++ },
            onEnqueueSync = { syncEnqueues++ }
        )
        assertEquals(listOf(BuzzGateWidgetWorker.CONFIRM_DELAY_MS), observedDelays)
        assertEquals(0, localResets)
        assertEquals(1, syncEnqueues)

        BuzzGateWidgetWorker.recoverAfterQuickBuzzFailure(
            tapToActOnly = true,
            delayFn = { observedDelays += it },
            onResetLocal = { localResets++ },
            onEnqueueSync = { syncEnqueues++ }
        )
        assertEquals(
            listOf(BuzzGateWidgetWorker.CONFIRM_DELAY_MS, BuzzGateWidgetWorker.CONFIRM_DELAY_MS),
            observedDelays
        )
        assertEquals(1, localResets)
        assertEquals(1, syncEnqueues)
    }

    @Test
    fun buildSyncWorkDataPairsIncludesPhoneOnlyWhenSupplied() {
        val withPhone = GateWidgetUpdater.buildSyncWorkDataPairs(delaySeconds = 12L, gatePhone = "2145550100")
        assertEquals(
            listOf(
                GateWidgetUpdater.DATA_COOLDOWN_FOLLOWUP to true,
                GateWidgetUpdater.DATA_PHONE to "2145550100"
            ),
            withPhone.toList()
        )

        val blankPhone = GateWidgetUpdater.buildSyncWorkDataPairs(delaySeconds = 0L, gatePhone = "")
        assertEquals(listOf(GateWidgetUpdater.DATA_COOLDOWN_FOLLOWUP to false), blankPhone.toList())
    }

    @Test
    fun cooldownFollowupGateHandlesTwoGatesIndependently() = runBlocking {
        val nowMs = 100_000L
        val deadlines = mutableMapOf(
            "2145550100" to 90_000L, // Gate A expired
            "2145550199" to 112_500L // Gate B still cooling down
        )
        val cleared = mutableListOf<String>()
        val rescheduled = mutableListOf<Pair<String, Long>>()

        val gateAAction = GateWidgetUpdater.handleCooldownFollowupGate(
            recordedDeadlineMs = deadlines.getValue("2145550100"),
            nowMs = nowMs,
            onReschedule = { rescheduled += "2145550100" to it },
            onClearCooldown = { cleared += "2145550100" }
        )
        assertEquals(GateWidgetUpdater.CooldownFollowupAction.CLEAR_AND_SYNC, gateAAction)
        assertEquals(listOf("2145550100"), cleared)
        assertTrue(rescheduled.isEmpty())

        val gateBAction = GateWidgetUpdater.handleCooldownFollowupGate(
            recordedDeadlineMs = deadlines.getValue("2145550199"),
            nowMs = nowMs,
            onReschedule = { rescheduled += "2145550199" to it },
            onClearCooldown = { cleared += "2145550199" }
        )
        assertEquals(GateWidgetUpdater.CooldownFollowupAction.RESCHEDULE, gateBAction)
        assertEquals(listOf("2145550100"), cleared)
        assertEquals(listOf("2145550199" to 13L), rescheduled)
    }

    @Test
    fun resolveCooldownFollowupScheduleUsesRecordedDeadlineAndRespectsTapToAct() {
        val nowMs = 100_000L
        val activeDeadlineMs = 108_500L

        // Active recorded deadline still schedules follow-up even when API snapshot had 0 cooldown or was offline.
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.Enqueue(
                delaySeconds = 9L,
                policy = ExistingWorkPolicy.REPLACE
            ),
            GateWidgetUpdater.resolveCooldownFollowupSchedule(
                tapToActOnly = false,
                recordedDeadlineMs = activeDeadlineMs,
                publishStartedAtMs = nowMs,
                isCooldownFollowup = false
            )
        )
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.Enqueue(
                delaySeconds = 9L,
                policy = ExistingWorkPolicy.APPEND_OR_REPLACE
            ),
            GateWidgetUpdater.resolveCooldownFollowupSchedule(
                tapToActOnly = false,
                recordedDeadlineMs = activeDeadlineMs,
                publishStartedAtMs = nowMs,
                isCooldownFollowup = true
            )
        )

        // Expired deadline cancels pending follow-up on regular sync, leaves running follow-up alone.
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.Cancel,
            GateWidgetUpdater.resolveCooldownFollowupSchedule(
                tapToActOnly = false,
                recordedDeadlineMs = 99_000L,
                publishStartedAtMs = nowMs,
                isCooldownFollowup = false
            )
        )
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.None,
            GateWidgetUpdater.resolveCooldownFollowupSchedule(
                tapToActOnly = false,
                recordedDeadlineMs = 99_000L,
                publishStartedAtMs = nowMs,
                isCooldownFollowup = true
            )
        )

        // Tap-to-act always cancels follow-up even if a deadline is recorded.
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.Cancel,
            GateWidgetUpdater.resolveCooldownFollowupSchedule(
                tapToActOnly = true,
                recordedDeadlineMs = activeDeadlineMs,
                publishStartedAtMs = nowMs,
                isCooldownFollowup = false
            )
        )
    }

    @Test
    fun cooldownExpiringDuringPublishStillSchedulesReset() = runBlocking {
        var nowMs = 100_000L
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.Enqueue(
                delaySeconds = 1L,
                policy = ExistingWorkPolicy.REPLACE
            ),
            GateWidgetUpdater.publishThenResolveFollowup(
                tapToActOnly = false,
                isCooldownFollowup = false,
                clockMs = { nowMs },
                publish = { nowMs = 101_000L },
                recordedDeadlineMs = { 100_400L }
            )
        )

        nowMs = 100_000L
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.Enqueue(
                delaySeconds = 1L,
                policy = ExistingWorkPolicy.APPEND_OR_REPLACE
            ),
            GateWidgetUpdater.publishThenResolveFollowup(
                tapToActOnly = false,
                isCooldownFollowup = true,
                clockMs = { nowMs },
                publish = { nowMs = 101_000L },
                recordedDeadlineMs = { 100_400L }
            )
        )

        nowMs = 100_000L
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.Cancel,
            GateWidgetUpdater.publishThenResolveFollowup(
                tapToActOnly = false,
                isCooldownFollowup = false,
                clockMs = { nowMs },
                publish = { nowMs = 101_000L },
                recordedDeadlineMs = { 99_000L }
            )
        )

        nowMs = 100_000L
        assertEquals(
            GateWidgetUpdater.CooldownFollowupSchedule.None,
            GateWidgetUpdater.publishThenResolveFollowup(
                tapToActOnly = false,
                isCooldownFollowup = true,
                clockMs = { nowMs },
                publish = { nowMs = 101_000L },
                recordedDeadlineMs = { 99_000L }
            )
        )
    }
}
