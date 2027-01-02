package com.doorking.gate.navigation

import android.content.Context
import android.content.ContextWrapper
import com.doorking.gate.SocialLinkEvent
import com.doorking.gate.core.auth.GoogleSignInResult
import com.doorking.gate.core.auth.PasskeyAuthenticator
import com.doorking.gate.core.auth.PasskeyResult
import com.doorking.gate.core.auth.SessionTerminator
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEvent
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.LogoutRequest
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.feature.auth.ParsedConfigureLink
import com.doorking.gate.feature.auth.ParsedInviteLink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionBootstrapViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val noopPasskey = object : PasskeyAuthenticator {
        override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
            PasskeyResult.Cancelled
    }

    private fun testTerminator(
        storage: FakeSessionStorage,
        api: DoorkingApi,
        onBeforeSignOut: suspend () -> Unit = {}
    ): SessionTerminator = SessionTerminator(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        sessionStorage = storage,
        remoteSignOut = { snapshot ->
            runCatchingNonFatal { onBeforeSignOut() }
            val bioKeyId = snapshot.biometricKeyId?.takeIf { it.isNotBlank() }
            runCatchingNonFatal { api.signOut(LogoutRequest(bioKeyId)) }
        }
    )

    private val defaultGateCapsJson = ApiClientFactory.json.encodeToString(
        GateCapabilities.serializer(),
        GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            serverInitiated = true,
            liveRelays = true,
            fullImageSync = true,
            incrementalTransactions = true,
            maxRelays = 19,
            writesEnabled = true,
            supportsRelay0 = true
        )
    )

    private val defaultGateWireFields =
        """"connType":"dks_cellular","systemFamily":"series30","openableRelays":[0,1,2],"capabilities":$defaultGateCapsJson"""

    private val minimalGateCapsFields =
        """"systemFamily":"series30","capabilities":$defaultGateCapsJson"""

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun routesLoggedOutToSignIn() {
        val route = SessionBootstrapViewModel.resolveStartRoute(
            session = SessionResponse(loggedIn = false),
            lastGatePhone = null
        )
        assertEquals(AppRoute.SignIn, route)
    }

    @Test
    fun routesMustChangePasswordFirst() {
        val route = SessionBootstrapViewModel.resolveStartRoute(
            session = SessionResponse(
                loggedIn = true,
                user = "alice",
                mustChangePassword = true,
                gate = GateInfoDto(
                    phoneNumber = "2145550100",
                    role = "admin",
                    connType = GateConnTypes.DKS_CELLULAR,
                    systemFamily = GateSystemFamilies.SERIES30,
                    openableRelays = emptyList(),
                    capabilities = GateCapabilities.EMPTY_RESTRICTED
                )
            ),
            lastGatePhone = "2145550100"
        )
        assertEquals(AppRoute.ForcedPasswordChange, route)
    }

    @Test
    fun routesResidentOnlyUserToResidentPortal() {
        val route = SessionBootstrapViewModel.resolveStartRoute(
            session = SessionResponse(
                loggedIn = true,
                user = "res_101",
                isResidentOnly = true,
                gate = GateInfoDto(
                    phoneNumber = "2145550100",
                    role = "resident",
                    connType = GateConnTypes.DKS_CELLULAR,
                    systemFamily = GateSystemFamilies.SERIES30,
                    openableRelays = emptyList(),
                    capabilities = GateCapabilities.EMPTY_RESTRICTED
                )
            ),
            lastGatePhone = null
        )
        assertEquals(AppRoute.ResidentPortal("2145550100"), route)
    }

    @Test
    fun routesStaffWithOpenGateToStaffGate() {
        val route = SessionBootstrapViewModel.resolveStartRoute(
            session = SessionResponse(
                loggedIn = true,
                user = "alice",
                isResidentOnly = false,
                gate = GateInfoDto(
                    phoneNumber = "2145550100",
                    siteName = "Main",
                    role = "admin",
                    connType = GateConnTypes.DKS_CELLULAR,
                    systemFamily = GateSystemFamilies.SERIES30,
                    openableRelays = emptyList(),
                    capabilities = GateCapabilities.EMPTY_RESTRICTED
                )
            ),
            lastGatePhone = null
        )
        assertEquals(AppRoute.StaffGate("2145550100"), route)
    }

    @Test
    fun routesStaffWithoutOpenGateToGatePicker() {
        val route = SessionBootstrapViewModel.resolveStartRoute(
            session = SessionResponse(loggedIn = true, user = "alice", gate = null),
            lastGatePhone = null
        )
        assertEquals(AppRoute.GatePicker, route)
    }

    @Test
    fun checkInviteDoesNotMutateServerUrlOrLeakBearerToken() = runTest(testDispatcher) {
        val primaryServer = MockWebServer()
        val inviteServer = MockWebServer()
        primaryServer.start()
        inviteServer.start()
        try {
            val primaryUrl = primaryServer.url("/").toString().trimEnd('/')
            val inviteUrl = inviteServer.url("/").toString().trimEnd('/')
            val existingToken = "dks_${"7".repeat(64)}"
            val storage = FakeSessionStorage(initialServerUrl = primaryUrl, initialToken = existingToken)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$primaryUrl/")

            primaryServer.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"alice"}""")
            )
            inviteServer.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"username":"bob","isResident":true,"email":"bob@example.com"}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            advanceUntilIdle()

            val res = vm.checkInvite(inviteUrl, "t".repeat(32))
            assertTrue(res.isSuccess)
            assertEquals("bob", res.getOrNull()?.username)
            // Original serverUrl and token must remain untouched during preview.
            assertEquals(primaryUrl, storage.currentServerUrl())
            assertEquals(existingToken, storage.currentSessionToken())
            val inviteReq = inviteServer.takeRequest()
            assertEquals("/api/invite/check", inviteReq.path)
            assertNull(inviteReq.getHeader("Authorization"))
        } finally {
            primaryServer.shutdown()
            inviteServer.shutdown()
        }
    }

    private fun kotlinx.coroutines.test.TestScope.awaitBootstrap(
        vm: SessionBootstrapViewModel,
        predicate: (BootstrapState) -> Boolean
    ): BootstrapState {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val cur = vm.bootstrap.value
            if (predicate(cur)) return cur
            Thread.sleep(10)
        }
        advanceUntilIdle()
        return vm.bootstrap.value
    }

    @Test
    fun acceptInviteClearsOldSessionSwitchesServerAndDelaysNavigationUntilOnboardingCompletes() =
        runTest(testDispatcher) {
            val primaryServer = MockWebServer()
            val inviteServer = MockWebServer()
            primaryServer.start()
            inviteServer.start()
            try {
                val primaryUrl = primaryServer.url("/").toString().trimEnd('/')
                val inviteUrl = inviteServer.url("/").toString().trimEnd('/')
                val oldToken = "dks_${"8".repeat(64)}"
                val newToken = "dks_${"9".repeat(64)}"
                val storage = FakeSessionStorage(initialServerUrl = primaryUrl, initialToken = oldToken)
                val events = AuthEventBus()
                val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))

                primaryServer.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"loggedIn":true,"user":"alice"}""")
                )
                primaryServer.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ok":true}""")
                )
                inviteServer.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ok":true,"sessionToken":"$newToken"}""")
                )
                inviteServer.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody(
                            """{"loggedIn":true,"user":"bob","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","role":"resident",$defaultGateWireFields}}"""
                        )
                )

                var widgetSynced = 0
                val vm = SessionBootstrapViewModel(
                    sessionStorage = storage,
                    api = api,
                    authEvents = events,
                    passkeyAuthenticator = noopPasskey,
                    sessionTerminator = testTerminator(storage, api),
                    onWidgetSync = { widgetSynced++ }
                )
                val bootstrapBeforeInvite = awaitBootstrap(vm) { it is BootstrapState.Ready }
                assertEquals("alice", (bootstrapBeforeInvite as BootstrapState.Ready).session?.user)

                val result = vm.acceptInvite(inviteUrl, "k".repeat(32), "correct-horse-battery")
                assertTrue(result.isSuccess)
                assertEquals("bob", result.getOrNull()?.user)
                assertTrue(result.getOrNull()?.loggedIn == true)
                assertEquals(inviteUrl, storage.currentServerUrl())
                assertEquals(newToken, storage.currentSessionToken())
                assertEquals(serverOriginOf(inviteUrl), storage.state.value.tokenServerOrigin)
                // Must NOT navigate away or sync widgets until post-invite security onboarding finishes.
                advanceUntilIdle()
                assertEquals(bootstrapBeforeInvite, vm.bootstrap.value)
                assertEquals(0, widgetSynced)
            } finally {
                primaryServer.shutdown()
                inviteServer.shutdown()
            }
        }

    @Test
    fun completeInviteOnboardingRefreshesSessionSyncsWidgetsAndTransitionsToReady() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val newToken = "dks_${"a".repeat(64)}"
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                    when (request.path) {
                        "/api/server-info" -> MockResponse().setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody("""{"emailEnabled":true}""")

                        "/api/invite" -> MockResponse().setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody("""{"ok":true,"sessionToken":"$newToken"}""")

                        "/api/session" -> MockResponse().setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"loggedIn":true,"user":"bob","isResidentOnly":true,"gate":{"phoneNumber":"2145550100","role":"resident",$defaultGateWireFields}}"""
                            )

                        else -> MockResponse().setResponseCode(404)
                    }
            }

            var widgetSynced = 0
            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = noopPasskey,
                sessionTerminator = testTerminator(storage, api),
                onWidgetSync = { widgetSynced++ }
            )
            val initial = awaitBootstrap(vm) { it is BootstrapState.Ready }
            assertEquals(AppRoute.SignIn, (initial as BootstrapState.Ready).startRoute)

            assertTrue(vm.acceptInvite(baseUrl, "k".repeat(32), "correct-horse-battery").isSuccess)
            advanceUntilIdle()
            assertEquals(AppRoute.SignIn, (vm.bootstrap.value as BootstrapState.Ready).startRoute)
            assertEquals(0, widgetSynced)

            vm.completeInviteOnboarding()
            val ready = awaitBootstrap(vm) {
                it is BootstrapState.Ready && it.session?.loggedIn == true
            } as BootstrapState.Ready
            assertEquals(AppRoute.ResidentPortal("2145550100"), ready.startRoute)
            assertEquals(true, ready.session?.loggedIn)
            assertEquals("bob", ready.session?.user)
            assertEquals(1, widgetSynced)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun registerPasskeyAfterInviteCallsOptionsAndAddPasskey() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"b".repeat(64)}")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            var capturedOptionsJson: String? = null
            val fakePasskey = object : PasskeyAuthenticator {
                override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                    PasskeyResult.Cancelled

                override suspend fun register(activityContext: Context, requestJson: String): PasskeyResult {
                    capturedOptionsJson = requestJson
                    return PasskeyResult.Success("""{"id":"cred-1","type":"public-key"}""")
                }
            }

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"bob"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"challenge":"abc123","rp":{"id":"gate.example.com"}}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(201)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"passkeys":[{"id":"pk-1","name":"Google Pixel 9"}]}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, fakePasskey, testTerminator(storage, api))
            advanceUntilIdle()
            server.takeRequest() // consume initial /api/session

            val result = vm.registerPasskeyAfterInvite(ContextWrapper(null), label = "Google Pixel 9")
            assertTrue(result.isSuccess)
            assertEquals(true, result.getOrNull())
            assertTrue(capturedOptionsJson?.contains("abc123") == true)

            val optReq = server.takeRequest()
            assertEquals("POST", optReq.method)
            assertEquals("/api/me/passkeys/options", optReq.path)

            val saveReq = server.takeRequest()
            assertEquals("POST", saveReq.method)
            assertEquals("/api/me/passkeys", saveReq.path)
            val saveBody = saveReq.body.readUtf8()
            assertTrue(saveBody.contains("Google Pixel 9"))
            assertTrue(saveBody.contains("cred-1"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun registerPasskeyAfterInviteHandlesCancellationAndErrors() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"c".repeat(64)}")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            var nextResult: PasskeyResult = PasskeyResult.Cancelled
            val fakePasskey = object : PasskeyAuthenticator {
                override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                    PasskeyResult.Cancelled

                override suspend fun register(activityContext: Context, requestJson: String): PasskeyResult = nextResult
            }

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"bob"}""")
            )
            val vm = SessionBootstrapViewModel(storage, api, events, fakePasskey, testTerminator(storage, api))
            advanceUntilIdle()
            server.takeRequest() // consume initial /api/session

            // 1. User cancels Credential Manager -> Result.success(false), no POST /api/me/passkeys sent.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"challenge":"cancel-test"}""")
            )
            val cancelled = vm.registerPasskeyAfterInvite(ContextWrapper(null))
            assertTrue(cancelled.isSuccess)
            assertFalse(cancelled.getOrThrow())
            assertEquals("/api/me/passkeys/options", server.takeRequest().path)
            assertEquals(1, server.requestCount - 1) // no extra request after options

            // 2. Credential Manager returns an error -> Result.failure with error message.
            nextResult = PasskeyResult.Error("No credential provider available")
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"challenge":"err-test"}""")
            )
            val failed = vm.registerPasskeyAfterInvite(ContextWrapper(null))
            assertTrue(failed.isFailure)
            assertEquals("No credential provider available", failed.exceptionOrNull()?.message)
            assertEquals("/api/me/passkeys/options", server.takeRequest().path)

            // 3. Server rejects /api/me/passkeys/options -> Result.failure with server error body.
            server.enqueue(
                MockResponse().setResponseCode(400)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Passkeys require HTTPS on this server"}""")
            )
            val serverErr = vm.registerPasskeyAfterInvite(ContextWrapper(null))
            assertTrue(serverErr.isFailure)
            assertEquals("Passkeys require HTTPS on this server", serverErr.exceptionOrNull()?.message)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ssoCallbackIgnoredWithoutPendingVerifierAndMapsErrorsAgainstAllowlist() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            advanceUntilIdle()
            server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            advanceUntilIdle()

            // Unsolicited callback without pendingSsoVerifier must be ignored (no spoofed error banner).
            vm.handleSsoCallbackParams(code = null, errParam = "Call fake support 555-0199 now!")
            assertNull(vm.ssoError.value)

            // Start a real SSO flow, then deliver an untrusted error value -> mapped to safe allowlisted message.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-123"}""")
            )
            assertTrue(vm.startSso(baseUrl, "google").isSuccess)
            vm.handleSsoCallbackParams(code = null, errParam = "Visit evil.example.com to reset your password")
            assertEquals("Single sign-in failed. Please try again.", vm.ssoError.value)

            // Known error codes map cleanly.
            assertEquals("Single sign-in was cancelled.", SessionBootstrapViewModel.mapSsoErrorMessage("access_denied"))
            assertEquals(
                "Single sign-in session expired. Try again.",
                SessionBootstrapViewModel.mapSsoErrorMessage("invalid_state")
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ssoErrorCallbackDoesNotClearPendingVerifierSoRealCodeStillSucceeds() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-keep-42"}""")
            )
            assertTrue(vm.startSso(baseUrl, "google").isSuccess)
            server.takeRequest() // /api/sso/start

            // A spoofed error callback must NOT wipe pendingSsoVerifier.
            vm.handleSsoCallbackParams(code = null, errParam = "access_denied")
            assertEquals("Single sign-in was cancelled.", vm.ssoError.value)

            // The real code callback still exchanges successfully using the preserved verifier.
            val issuedToken = "dks_${"e".repeat(64)}"
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true,"sessionToken":"$issuedToken"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"alice"}""")
            )
            vm.handleSsoCallbackParams(code = "real-code-99", errParam = null)
            assertNull(vm.ssoError.value)
            assertEquals(issuedToken, storage.currentSessionToken())
            val ready = vm.bootstrap.value as BootstrapState.Ready
            assertEquals("alice", ready.session?.user)

            val exchangeReq = server.takeRequest()
            assertEquals("/api/sso/native-exchange", exchangeReq.path)
            val body = exchangeReq.body.readUtf8()
            assertTrue(body.contains("real-code-99"))
            assertTrue(body.contains("v-keep-42"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun malformedOrSpoofedSsoCodePreservesPendingVerifierUntilRealCodeSucceeds() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-keep-99"}""")
            )
            assertTrue(vm.startSso(baseUrl, "google").isSuccess)
            server.takeRequest() // /api/sso/start

            // 1. Malformed code rejected locally without hitting the network or wiping pendingSsoVerifier.
            vm.handleSsoCallbackParams(code = "bad/code!", errParam = null)
            assertEquals("Single sign-in session could not be verified. Try again.", vm.ssoError.value)
            assertEquals(2, server.requestCount)

            // 2. Spoofed well-formed code fails on server -> pendingSsoVerifier still preserved.
            server.enqueue(
                MockResponse().setResponseCode(401)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Invalid SSO code"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            vm.handleSsoCallbackParams(code = "spoofed_code_1234", errParam = null)
            assertEquals("Invalid SSO code", vm.ssoError.value)
            assertEquals("/api/sso/native-exchange", server.takeRequest().path)
            assertEquals("/api/session", server.takeRequest().path)

            // 3. Real code still succeeds with the original verifier, and then clears pendingSsoVerifier.
            val issuedToken = "dks_${"a".repeat(64)}"
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true,"sessionToken":"$issuedToken"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"alice"}""")
            )
            vm.handleSsoCallbackParams(code = "genuine_code_5678", errParam = null)
            assertNull(vm.ssoError.value)
            assertEquals(issuedToken, storage.currentSessionToken())
            val exchangeReq = server.takeRequest()
            assertEquals("/api/sso/native-exchange", exchangeReq.path)
            val body = exchangeReq.body.readUtf8()
            assertTrue(body.contains("genuine_code_5678"))
            assertTrue(body.contains("v-keep-99"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun coldStartInviteWaitsForBootstrapAndPreservesSignedInUser() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(
                initialServerUrl = baseUrl,
                initialToken = "dks_${"f".repeat(64)}"
            )
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"alice"}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            // Initial bootstrap is still Loading while /api/session is in flight.
            assertEquals(BootstrapState.Loading, vm.bootstrap.value)

            val inviteToken = "i".repeat(32)
            val inviteJob = launch {
                vm.handleParsedInvite(ParsedInviteLink("https://invite.example.com", inviteToken))
            }

            val settled = awaitBootstrap(vm) {
                it is BootstrapState.Ready && it.startRoute is AppRoute.AcceptInvite
            } as BootstrapState.Ready
            inviteJob.join()

            assertEquals(AppRoute.AcceptInvite, settled.startRoute)
            assertEquals("https://invite.example.com", vm.pendingInvite.value?.serverUrl)
            assertEquals(inviteToken, vm.pendingInvite.value?.token)
            assertEquals(true, settled.session?.loggedIn)
            assertEquals("alice", settled.session?.user)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sessionExpiredEventTriggersWidgetSync() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )

            var widgetSynced = 0
            SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = noopPasskey,
                sessionTerminator = testTerminator(storage, api),
                onWidgetSync = { widgetSynced++ }
            )
            advanceUntilIdle()

            events.emit(AuthEvent.SessionExpired)
            advanceUntilIdle()
            assertEquals(1, widgetSynced)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun signInWithGoogleNativeSucceedsSavesTokenUpdatesBootstrapAndSyncsWidgets() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            var capturedClientId: String? = null
            var capturedNonce: String? = null
            var capturedHostedDomain: String? = null
            val fakeAuth = object : PasskeyAuthenticator {
                override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                    PasskeyResult.Cancelled

                override suspend fun signInWithGoogle(
                    activityContext: Context,
                    serverClientId: String,
                    nonce: String,
                    hostedDomain: String?
                ): GoogleSignInResult {
                    capturedClientId = serverClientId
                    capturedNonce = nonce
                    capturedHostedDomain = hostedDomain
                    return GoogleSignInResult.Success("google-id-token-jwt")
                }
            }

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            var widgetSynced = 0
            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = fakeAuth,
                sessionTerminator = testTerminator(storage, api),
                onWidgetSync = { widgetSynced++ }
            )
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            val issuedToken = "dks_${"d".repeat(64)}"
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"nonce":"nonce-abc","clientId":"web-cid.apps.googleusercontent.com","hostedDomain":"corp.example.com"}"""
                    )
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true,"sessionToken":"$issuedToken"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"alice","gate":{"phoneNumber":"2145550100","siteName":"Main","role":"admin",$defaultGateWireFields}}"""
                    )
            )

            val result = vm.signInWithGoogleNative(baseUrl, "google", ContextWrapper(null))
            assertTrue(result.isSuccess)
            val outcome = result.getOrThrow()
            assertTrue(outcome is GoogleSsoOutcome.SignedIn)
            assertEquals("alice", (outcome as GoogleSsoOutcome.SignedIn).session.user)
            assertEquals("web-cid.apps.googleusercontent.com", capturedClientId)
            assertEquals("nonce-abc", capturedNonce)
            assertEquals("corp.example.com", capturedHostedDomain)
            assertEquals(issuedToken, storage.currentSessionToken())
            assertEquals(1, widgetSynced)

            val ready = vm.bootstrap.value as BootstrapState.Ready
            assertEquals(AppRoute.StaffGate("2145550100"), ready.startRoute)
            assertEquals("alice", ready.session?.user)

            val nonceReq = server.takeRequest()
            assertEquals("/api/sso/google-nonce", nonceReq.path)
            assertNull(nonceReq.getHeader("Authorization"))

            val tokenReq = server.takeRequest()
            assertEquals("/api/sso/google-id-token", tokenReq.path)
            assertEquals("bearer", tokenReq.getHeader("X-Client-Auth"))
            assertNull(tokenReq.getHeader("Authorization"))
            val tokenBody = tokenReq.body.readUtf8()
            assertTrue(tokenBody.contains("google-id-token-jwt"))
            assertTrue(tokenBody.contains("nonce-abc"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun signInWithGoogleNativeReturnsCancelledWithoutCallingIdTokenEndpoint() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            val fakeAuth = object : PasskeyAuthenticator {
                override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                    PasskeyResult.Cancelled

                override suspend fun signInWithGoogle(
                    activityContext: Context,
                    serverClientId: String,
                    nonce: String,
                    hostedDomain: String?
                ): GoogleSignInResult = GoogleSignInResult.Cancelled
            }

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            var widgetSynced = 0
            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = fakeAuth,
                sessionTerminator = testTerminator(storage, api),
                onWidgetSync = { widgetSynced++ }
            )
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"nonce":"nonce-cancel","clientId":"web-cid.apps.googleusercontent.com"}""")
            )

            val result = vm.signInWithGoogleNative(baseUrl, "google", ContextWrapper(null))
            assertTrue(result.isSuccess)
            assertEquals(GoogleSsoOutcome.Cancelled, result.getOrThrow())
            assertNull(storage.currentSessionToken())
            assertEquals(0, widgetSynced)
            assertEquals("/api/sso/google-nonce", server.takeRequest().path)
            assertEquals(2, server.requestCount) // initial session + nonce only
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun signInWithGoogleNativeFallsBackToBrowserOnUnsupportedServerOrCredentialFailure() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            var credentialCalls = 0
            val fakeAuth = object : PasskeyAuthenticator {
                override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                    PasskeyResult.Cancelled

                override suspend fun signInWithGoogle(
                    activityContext: Context,
                    serverClientId: String,
                    nonce: String,
                    hostedDomain: String?
                ): GoogleSignInResult {
                    credentialCalls++
                    return GoogleSignInResult.FallbackToBrowser("No Android OAuth client configured")
                }
            }

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            val vm = SessionBootstrapViewModel(storage, api, events, fakeAuth, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            // 1. Older server returns 404 on /api/sso/google-nonce -> FallbackToBrowser without invoking Credential Manager.
            server.enqueue(
                MockResponse().setResponseCode(404)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Not found"}""")
            )
            val olderServer = vm.signInWithGoogleNative(baseUrl, "google", ContextWrapper(null))
            assertTrue(olderServer.isSuccess)
            assertEquals(GoogleSsoOutcome.FallbackToBrowser, olderServer.getOrThrow())
            assertEquals(0, credentialCalls)
            assertEquals("/api/sso/google-nonce", server.takeRequest().path)

            // 2. Server returns 400 -> FallbackToBrowser.
            server.enqueue(
                MockResponse().setResponseCode(400)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Provider does not support native Google Sign-In"}""")
            )
            val badReq = vm.signInWithGoogleNative(baseUrl, "google", ContextWrapper(null))
            assertTrue(badReq.isSuccess)
            assertEquals(GoogleSsoOutcome.FallbackToBrowser, badReq.getOrThrow())
            assertEquals(0, credentialCalls)
            assertEquals("/api/sso/google-nonce", server.takeRequest().path)

            // 3. Server returns nonce, Credential Manager returns FallbackToBrowser -> FallbackToBrowser.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"nonce":"nonce-fb","clientId":"web-cid.apps.googleusercontent.com"}""")
            )
            val cmFallback = vm.signInWithGoogleNative(baseUrl, "google", ContextWrapper(null))
            assertTrue(cmFallback.isSuccess)
            assertEquals(GoogleSsoOutcome.FallbackToBrowser, cmFallback.getOrThrow())
            assertEquals(1, credentialCalls)
            assertEquals("/api/sso/google-nonce", server.takeRequest().path)
            assertEquals(4, server.requestCount) // no /api/sso/google-id-token request sent
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ssoCallbackRejectedWhenPendingVerifierExpiresAfterTtl() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )

            var nowMs = 1_000_000L
            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = noopPasskey,
                sessionTerminator = testTerminator(storage, api),
                clockMs = { nowMs }
            )
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-expiring-1"}""")
            )
            assertTrue(vm.startSso(baseUrl, "google").isSuccess)
            server.takeRequest() // /api/sso/start

            nowMs += SessionBootstrapViewModel.SSO_VERIFIER_TTL_MS + 1L
            vm.handleSsoCallbackParams(code = "valid_code_1234", errParam = null)

            assertEquals("Single sign-in session expired. Try again.", vm.ssoError.value)
            assertNull(storage.currentSessionToken())
            assertEquals(2, server.requestCount) // no /api/sso/native-exchange sent
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ssoCallbackIgnoredWhenServerOriginChangesAfterStartSso() = runTest(testDispatcher) {
        val serverA = MockWebServer()
        val serverB = MockWebServer()
        serverA.start()
        serverB.start()
        try {
            val urlA = serverA.url("/").toString().trimEnd('/')
            val urlB = serverB.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = urlA)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))

            serverA.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            serverA.takeRequest() // initial /api/session

            // 1. Origin changes directly in storage -> handleSsoCallbackParams rejects on origin mismatch.
            serverA.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-origin-1"}""")
            )
            assertTrue(vm.startSso(urlA, "google").isSuccess)
            serverA.takeRequest()

            storage.setServerUrl(urlB)
            vm.handleSsoCallbackParams(code = "valid_code_1234", errParam = null)
            assertNull(storage.currentSessionToken())
            assertEquals(2, serverA.requestCount)
            assertEquals(0, serverB.requestCount)

            // 2. Origin changes via probeServer -> clears pendingSsoState even if switched back later.
            serverA.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-origin-2"}""")
            )
            assertTrue(vm.startSso(urlA, "google").isSuccess)
            serverA.takeRequest()

            serverB.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            assertTrue(vm.probeServer(urlB).isSuccess)
            serverB.takeRequest()

            storage.setServerUrl(urlA)
            vm.handleSsoCallbackParams(code = "valid_code_5678", errParam = null)
            assertNull(storage.currentSessionToken())
            assertEquals(3, serverA.requestCount) // no exchange
        } finally {
            serverA.shutdown()
            serverB.shutdown()
        }
    }

    @Test
    fun ssoCallbackIgnoredWhenAlreadySignedIn() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val existingToken = "dks_${"1".repeat(64)}"
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = existingToken)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"alice"}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            // Even if startSso were somehow invoked while signed in, callback must be ignored.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-signed-in"}""")
            )
            assertTrue(vm.startSso(baseUrl, "google").isSuccess)
            server.takeRequest()

            vm.handleSsoCallbackParams(code = "hijack_code_1234", errParam = null)
            assertEquals(existingToken, storage.currentSessionToken())
            assertNull(vm.ssoError.value)
            assertEquals(2, server.requestCount) // no /api/sso/native-exchange sent
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun pendingSsoStateClearedByAlternativeSignInFlowsSignOutAndServerEdit() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest() // initial /api/session

            suspend fun armSso(verifier: String) {
                server.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"$verifier"}""")
                )
                assertTrue(vm.startSso(baseUrl, "google").isSuccess)
                server.takeRequest()
            }

            // 1. Cleared by clearPendingSso() (server URL edit).
            armSso("v-clear-edit")
            vm.clearPendingSso()
            val countAfterEdit = server.requestCount
            vm.handleSsoCallbackParams(code = "stale_code_1111", errParam = null)
            assertEquals(countAfterEdit, server.requestCount)

            // 2. Cleared by password sign-in attempt.
            armSso("v-clear-pw")
            server.enqueue(
                MockResponse().setResponseCode(401)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Invalid credentials"}""")
            )
            assertTrue(vm.signInPassword(baseUrl, "alice", "wrong-password").isFailure)
            server.takeRequest()
            val countAfterPw = server.requestCount
            vm.handleSsoCallbackParams(code = "stale_code_2222", errParam = null)
            assertEquals(countAfterPw, server.requestCount)

            // 3. Cleared by passkey sign-in attempt.
            armSso("v-clear-pk")
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"challenge":"pk-challenge"}""")
            )
            assertTrue(vm.signInPasskey(baseUrl, ContextWrapper(null)).isSuccess)
            server.takeRequest()
            val countAfterPk = server.requestCount
            vm.handleSsoCallbackParams(code = "stale_code_3333", errParam = null)
            assertEquals(countAfterPk, server.requestCount)

            // 4. Cleared by Google native sign-in attempt.
            armSso("v-clear-google")
            server.enqueue(
                MockResponse().setResponseCode(404)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Not found"}""")
            )
            assertTrue(vm.signInWithGoogleNative(baseUrl, "google", ContextWrapper(null)).isSuccess)
            server.takeRequest()
            val countAfterGoogle = server.requestCount
            vm.handleSsoCallbackParams(code = "stale_code_4444", errParam = null)
            assertEquals(countAfterGoogle, server.requestCount)

            // 5. Cleared by signOut() (no session token -> skips DELETE, refreshes GET /api/session).
            armSso("v-clear-signout")
            val countBeforeSignOut = server.requestCount
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            vm.signOut()
            val signOutDeadline = System.currentTimeMillis() + 5_000L
            while (server.requestCount < countBeforeSignOut + 1 && System.currentTimeMillis() < signOutDeadline) {
                advanceUntilIdle()
                Thread.sleep(10)
            }
            val sessionAfterSignOutReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("GET", sessionAfterSignOutReq?.method)
            assertEquals("/api/session", sessionAfterSignOutReq?.path)
            advanceUntilIdle()
            val countAfterSignOut = server.requestCount
            vm.handleSsoCallbackParams(code = "stale_code_5555", errParam = null)
            assertEquals(countAfterSignOut, server.requestCount)

            // 6. Cleared by acceptInvite().
            armSso("v-clear-invite")
            server.enqueue(
                MockResponse().setResponseCode(400)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Invalid token"}""")
            )
            assertTrue(vm.acceptInvite(baseUrl, "t".repeat(32), "correct-horse-battery").isFailure)
            server.takeRequest()
            val countAfterInvite = server.requestCount
            vm.handleSsoCallbackParams(code = "stale_code_6666", errParam = null)
            assertEquals(countAfterInvite, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun blankServerUrlSkipsSessionProbeAndRoutesDirectlyToSignIn() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val storage = FakeSessionStorage(initialServerUrl = "")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "")

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            val settled = awaitBootstrap(vm) { it is BootstrapState.Ready } as BootstrapState.Ready
            assertEquals(AppRoute.SignIn, settled.startRoute)
            assertNull(settled.session)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun configureDeepLinkSignedOutUpdatesServerAndProbesSessionAndIgnoresDuringSso() = runTest(testDispatcher) {
        val serverA = MockWebServer()
        val serverB = MockWebServer()
        serverA.start()
        serverB.start()
        try {
            val urlA = serverA.url("/").toString().trimEnd('/')
            val urlB = serverB.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = urlA)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))

            serverA.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            serverA.takeRequest()

            // 1. Arm SSO flow -> configure deep link must be ignored.
            serverA.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://idp.example.com/authorize","nativeVerifier":"v-sso-lock"}""")
            )
            assertTrue(vm.startSso(urlA, "google").isSuccess)
            serverA.takeRequest()

            vm.handleParsedConfigureLink(ParsedConfigureLink(urlB, "main-gate"))
            assertEquals(urlA, storage.currentServerUrl())
            assertEquals(0, serverB.requestCount)

            // 2. Once SSO is cleared, signed-out configure link to a different origin requires confirmation (H-14).
            vm.clearPendingSso()
            vm.handleParsedConfigureLink(ParsedConfigureLink(urlB, "main-gate"))
            assertEquals(urlA, storage.currentServerUrl())
            assertEquals(0, serverB.requestCount)
            val pending = checkNotNull(vm.pendingServerSwitch.value) {
                "Expected pending server switch when signed out"
            }
            assertEquals(urlA, pending.currentServerUrl)
            assertEquals(urlB, pending.targetLink.serverUrl)

            // 3. Confirming the switch signs out of server A, updates serverUrl, and probes /api/session on server B.
            serverA.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true}""")
            )
            serverB.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false,"emailEnabled":true}""")
            )
            vm.executeConfirmedServerSwitch(pending.targetLink)
            assertEquals(urlB, storage.currentServerUrl())
            val probed = serverB.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/api/session?gate=main-gate", probed?.path)
            val ready = vm.bootstrap.value as BootstrapState.Ready
            assertEquals(AppRoute.SignIn, ready.startRoute)
            assertEquals(true, ready.session?.emailEnabled)
            assertNull(vm.pendingServerSwitch.value)
            assertTrue(vm.configureNotice.value.orEmpty().contains("Switched server to"))
        } finally {
            serverA.shutdown()
            serverB.shutdown()
        }
    }

    @Test
    fun configureDeepLinkWhenSignedInNoOpsSameOriginAndRequiresConfirmationForDifferentOrigin() =
        runTest(testDispatcher) {
            val serverA = MockWebServer()
            val serverB = MockWebServer()
            serverA.start()
            serverB.start()
            try {
                val urlA = serverA.url("/").toString().trimEnd('/')
                val urlB = serverB.url("/").toString().trimEnd('/')
                val tokenA = "dks_${"c".repeat(64)}"
                val storage = FakeSessionStorage(initialServerUrl = urlA, initialToken = tokenA)
                val events = AuthEventBus()
                val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))

                serverA.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"loggedIn":true,"user":"alice"}""")
                )

                var beforeSignOutCalls = 0
                var widgetSyncCalls = 0
                val vm = SessionBootstrapViewModel(
                    sessionStorage = storage,
                    api = api,
                    authEvents = events,
                    passkeyAuthenticator = noopPasskey,
                    sessionTerminator = testTerminator(storage, api) { beforeSignOutCalls++ },
                    onWidgetSync = { widgetSyncCalls++ }
                )
                awaitBootstrap(vm) { it is BootstrapState.Ready }
                serverA.takeRequest()

                // 1. Same origin while signed in -> benign no-op.
                vm.handleParsedConfigureLink(ParsedConfigureLink(urlA, null))
                assertNull(vm.pendingServerSwitch.value)
                assertEquals(tokenA, storage.currentSessionToken())
                assertEquals(urlA, storage.currentServerUrl())
                assertTrue(vm.configureNotice.value.orEmpty().contains("Already connected"))

                // 2. Different origin while signed in -> prompts confirmation, does NOT sign out yet.
                vm.handleParsedConfigureLink(ParsedConfigureLink(urlB, "east"))
                val pending = vm.pendingServerSwitch.value
                assertEquals(urlA, pending?.currentServerUrl)
                assertEquals(urlB, pending?.targetLink?.serverUrl)
                assertEquals(tokenA, storage.currentSessionToken())
                assertEquals(urlA, storage.currentServerUrl())
                assertEquals(0, beforeSignOutCalls)

                // 3. Upon confirmation -> revokes old session, clears push/widgets/Wear, switches server, navigates to SignIn.
                serverA.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ok":true}""")
                )
                serverB.enqueue(
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"loggedIn":false,"emailEnabled":true}""")
                )
                vm.executeConfirmedServerSwitch(checkNotNull(pending) { "Expected pending server switch" }.targetLink)

                val revokeReq = serverA.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
                assertEquals("DELETE", revokeReq?.method)
                assertEquals("/api/session", revokeReq?.path)
                assertEquals("Bearer $tokenA", revokeReq?.getHeader("Authorization"))

                val probeReq = serverB.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
                assertEquals("GET", probeReq?.method)
                assertEquals("/api/session?gate=east", probeReq?.path)
                assertNull(probeReq?.getHeader("Authorization"))

                assertNull(storage.currentSessionToken())
                assertEquals(urlB, storage.currentServerUrl())
                assertEquals(1, beforeSignOutCalls)
                assertEquals(1, widgetSyncCalls)
                assertNull(vm.pendingServerSwitch.value)
                val ready = vm.bootstrap.value as BootstrapState.Ready
                assertEquals(AppRoute.SignIn, ready.startRoute)
                assertEquals(true, ready.session?.emailEnabled)
            } finally {
                serverA.shutdown()
                serverB.shutdown()
            }
        }

    @Test
    fun configureDeepLinkWithGateSlugPassesGateQueryAndSurfacesBranding() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = "")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }

            val logoPath = "/api/branding/0123456789abcdef0123456789abcdef"
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":false,"branding":{"siteName":"Oak Ridge HOA","logoUrl":"$logoPath","logoMode":"replace_name","slug":"oak-ridge"}}"""
                    )
            )

            vm.handleParsedConfigureLink(ParsedConfigureLink(baseUrl, "oak-ridge"))
            val req = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("GET", req?.method)
            assertEquals("/api/session?gate=oak-ridge", req?.path)

            val ready = vm.bootstrap.value as BootstrapState.Ready
            assertEquals(AppRoute.SignIn, ready.startRoute)
            assertEquals("Oak Ridge HOA", ready.session?.branding?.siteName)
            assertEquals(logoPath, ready.session?.branding?.logoUrl)
            assertEquals("replace_name", ready.session?.branding?.logoMode)
            assertEquals("oak-ridge", ready.session?.branding?.slug)

            // Subsequent probe keeps passing gate slug until manually cleared.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            vm.probeServer(baseUrl)
            val probeWithSlug = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/api/session?gate=oak-ridge", probeWithSlug?.path)

            vm.onServerUrlEdited()
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            vm.probeServer(baseUrl)
            val probeCleared = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/api/session", probeCleared?.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun lookupBrandingReturnsBrandingOnSingleGateMatchAndNullOnNoMatch() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()

            // Identifier shorter than 3 chars skips network completely.
            assertNull(vm.lookupBranding(baseUrl, "ab"))
            assertEquals(0, server.requestCount - 1)

            // Single-gate match returns branding without sending Authorization.
            val logoPath = "/api/branding/fedcba9876543210fedcba9876543210"
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"branding":{"siteName":"Cedar Creek","logoUrl":"$logoPath","logoMode":"with_name","slug":"cedar"},"providers":[]}"""
                    )
            )
            val matched = vm.lookupBranding(baseUrl, "resident@cedar.example")
            assertEquals("Cedar Creek", matched?.siteName)
            assertEquals(logoPath, matched?.logoUrl)
            assertEquals("with_name", matched?.logoMode)
            val matchReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("POST", matchReq?.method)
            assertEquals("/api/auth/lookup", matchReq?.path)
            assertNull(matchReq?.getHeader("Authorization"))
            assertTrue(matchReq?.body?.readUtf8().orEmpty().contains("resident@cedar.example"))

            // Non-match (null branding) returns null cleanly.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"branding":null,"providers":[]}""")
            )
            assertNull(vm.lookupBranding(baseUrl, "unknown@example.com"))
            val missReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/api/auth/lookup", missReq?.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun lookupAuthSurfacesProvidersAndSsoRequiredAndResetsCleanly() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()

            // Blank / short identifier skips network and returns null cleanly.
            assertNull(vm.lookupAuth(baseUrl, ""))
            assertNull(vm.lookupAuth(baseUrl, "  "))
            assertNull(vm.lookupAuth(baseUrl, "ab"))
            assertEquals(0, server.requestCount - 1)

            // Staff email returns branding + discovered SSO provider + ssoRequired=true.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"branding":{"siteName":"Oak Ridge"},"providers":[{"id":"gate-okta","name":"Corp Okta"}],"ssoRequired":true}"""
                    )
            )
            val requiredLookup = vm.lookupAuth(baseUrl, "staff@corp.example")
            assertEquals("Oak Ridge", requiredLookup?.branding?.siteName)
            assertEquals(true, requiredLookup?.ssoRequired)
            assertEquals(listOf("gate-okta"), requiredLookup?.providers?.map { it.id })
            assertNull(requiredLookup?.providers?.firstOrNull()?.googleClientId)

            val req1 = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("POST", req1?.method)
            assertEquals("/api/auth/lookup", req1?.path)
            assertNull(req1?.getHeader("Authorization"))

            // Subsequent lookup with no SSO match resets cleanly to empty providers & ssoRequired=false.
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"branding":null,"providers":[],"ssoRequired":false}""")
            )
            val emptyLookup = vm.lookupAuth(baseUrl, "resident@home.example")
            assertEquals(false, emptyLookup?.ssoRequired)
            assertTrue(emptyLookup?.providers.orEmpty().isEmpty())
            server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)

            // Server failure resets cleanly to null.
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"boom"}"""))
            assertNull(vm.lookupAuth(baseUrl, "error@corp.example"))
            server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun socialStartAndNativeExchangeSignsInAndStoresToken() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
            val socialToken = "dks_${"c".repeat(64)}"

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":false,"social":[{"id":"microsoft","kind":"microsoft","name":"Microsoft"}]}"""
                    )
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"url":"https://login.microsoftonline.com/authorize?state=1","nativeVerifier":"social-verifier-123"}"""
                    )
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true,"sessionToken":"$socialToken","authClass":"social_resident"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"res_101","isResidentOnly":true,"authClass":"social_resident","accountSecurityLocked":true,"hasHiddenStaffGates":true,"gate":{"phoneNumber":"2145550100","siteName":"Oakridge","role":"resident",$defaultGateWireFields}}"""
                    )
            )

            var widgetSynced = 0
            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = noopPasskey,
                sessionTerminator = testTerminator(storage, api),
                onWidgetSync = { widgetSynced++ }
            )
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()

            val startRes = vm.startSocial(baseUrl, "microsoft")
            assertTrue(startRes.isSuccess)
            assertEquals("https://login.microsoftonline.com/authorize?state=1", startRes.getOrNull())
            val startReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("POST", startReq?.method)
            assertEquals("/api/social/start", startReq?.path)
            val startBody = startReq?.body?.readUtf8().orEmpty()
            assertTrue(startBody.contains("\"provider\":\"microsoft\""))
            assertTrue(startBody.contains("\"native\":true"))

            // Error callback surfaces mapped error without clearing pending social verifier.
            vm.handleSocialCallbackParams(code = null, errParam = "access_denied")
            assertEquals("Social sign-in was cancelled.", vm.ssoError.value)

            // Valid code callback completes native exchange with X-Client-Auth: bearer header.
            vm.handleSocialCallbackParams(code = "socialCode_12345678", errParam = null)
            val exchangeReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("POST", exchangeReq?.method)
            assertEquals("/api/social/native-exchange", exchangeReq?.path)
            assertEquals("bearer", exchangeReq?.getHeader("X-Client-Auth"))
            val exchangeBody = exchangeReq?.body?.readUtf8().orEmpty()
            assertTrue(exchangeBody.contains("\"code\":\"socialCode_12345678\""))
            assertTrue(exchangeBody.contains("\"verifier\":\"social-verifier-123\""))

            val sessionReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/api/session", sessionReq?.path)

            assertEquals(socialToken, storage.currentSessionToken())
            assertNull(vm.ssoError.value)
            val ready = vm.bootstrap.value as BootstrapState.Ready
            assertEquals(AppRoute.ResidentPortal("2145550100"), ready.startRoute)
            assertEquals("social_resident", ready.session?.authClass)
            assertTrue(ready.session?.hasHiddenStaffGates == true)
            assertTrue(ready.session?.accountSecurityLocked == true)
            assertEquals(1, widgetSynced)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun socialGoogleNativeSignInCallsNonceAndIdTokenWithoutHostedDomain() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
            val socialToken = "dks_${"d".repeat(64)}"

            var capturedClientId: String? = null
            var capturedNonce: String? = null
            var capturedHostedDomain: String? = "SENTINEL"
            val fakeGoogleAuth = object : PasskeyAuthenticator {
                override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                    PasskeyResult.Cancelled

                override suspend fun signInWithGoogle(
                    activityContext: Context,
                    serverClientId: String,
                    nonce: String,
                    hostedDomain: String?
                ): GoogleSignInResult {
                    capturedClientId = serverClientId
                    capturedNonce = nonce
                    capturedHostedDomain = hostedDomain
                    return GoogleSignInResult.Success("fake-google-id-token")
                }
            }

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"nonce":"nonce-xyz-999","provider":"google","clientId":"google-web-client-id"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true,"sessionToken":"$socialToken","authClass":"social_resident"}""")
            )
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"res_301","isResidentOnly":true,"authClass":"social_resident","gate":{"phoneNumber":"2145550100","role":"resident",$defaultGateWireFields}}"""
                    )
            )

            val vm = SessionBootstrapViewModel(storage, api, events, fakeGoogleAuth, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()

            val res = vm.signInWithSocialGoogleNative(
                serverUrl = baseUrl,
                providerId = "google",
                activityContext = ContextWrapper(null),
                invite = "invite_tok_12345678"
            )
            assertTrue(res.isSuccess)
            val outcome = res.getOrNull()
            assertTrue(outcome is GoogleSsoOutcome.SignedIn)
            assertEquals("google-web-client-id", capturedClientId)
            assertEquals("nonce-xyz-999", capturedNonce)
            assertNull(capturedHostedDomain)

            val nonceReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/api/social/google-nonce", nonceReq?.path)
            assertTrue(nonceReq?.body?.readUtf8().orEmpty().contains("\"provider\":\"google\""))

            val verifyReq = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/api/social/google-id-token", verifyReq?.path)
            assertEquals("bearer", verifyReq?.getHeader("X-Client-Auth"))
            val verifyBody = verifyReq?.body?.readUtf8().orEmpty()
            assertTrue(verifyBody.contains("\"provider\":\"google\""))
            assertTrue(verifyBody.contains("\"idToken\":\"fake-google-id-token\""))
            assertTrue(verifyBody.contains("\"nonce\":\"nonce-xyz-999\""))
            assertTrue(verifyBody.contains("\"invite\":\"invite_tok_12345678\""))

            assertEquals(socialToken, storage.currentSessionToken())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun socialGoogleNativeFallsBackToBrowserOnCredentialManagerFailureOr404() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            val failingGoogleAuth = object : PasskeyAuthenticator {
                override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                    PasskeyResult.Cancelled

                override suspend fun signInWithGoogle(
                    activityContext: Context,
                    serverClientId: String,
                    nonce: String,
                    hostedDomain: String?
                ): GoogleSignInResult = GoogleSignInResult.FallbackToBrowser("No credential available")
            }

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not found"}"""))
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"nonce":"n1","provider":"google","clientId":"cid-1"}""")
            )

            val vm = SessionBootstrapViewModel(storage, api, events, failingGoogleAuth, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()

            val res404 = vm.signInWithSocialGoogleNative(baseUrl, "google", ContextWrapper(null))
            assertEquals(GoogleSsoOutcome.FallbackToBrowser, res404.getOrNull())

            val resCmFail = vm.signInWithSocialGoogleNative(baseUrl, "google", ContextWrapper(null))
            assertEquals(GoogleSsoOutcome.FallbackToBrowser, resCmFail.getOrNull())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun authenticatedSocialCallbackEmitsSocialLinkEventsForLinkedAndError() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val sessionToken = "dks_${"e".repeat(64)}"
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = sessionToken)
            val events = AuthEventBus()
            val socialLinkEvents = MutableSharedFlow<SocialLinkEvent>(replay = 1, extraBufferCapacity = 4)
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """{"loggedIn":true,"user":"res_204","isResidentOnly":true,"authClass":"full","gate":{"phoneNumber":"2145550100","role":"resident",$defaultGateWireFields}}"""
                    )
            )

            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = noopPasskey,
                sessionTerminator = testTerminator(storage, api),
                socialLinkEvents = socialLinkEvents
            )
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()

            val received = mutableListOf<SocialLinkEvent>()
            val collector = launch { socialLinkEvents.collect { received.add(it) } }
            advanceUntilIdle()

            // Linked callback emits Linked event with formatted provider name.
            vm.handleSocialCallbackParams(code = null, errParam = null, linked = "google")
            advanceUntilIdle()
            assertEquals(
                listOf(SocialLinkEvent.Linked(providerId = "google", message = "Linked Google sign-in.")),
                received
            )

            // Actionable error callback while signed in emits mapped Error event.
            vm.handleSocialCallbackParams(
                code = null,
                errParam = "This Google account is already linked to another user.",
                linked = null
            )
            advanceUntilIdle()
            assertEquals(
                SocialLinkEvent.Error("This social account is already linked to another DoorKing user."),
                received.last()
            )

            // XSS/unknown junk error falls back cleanly.
            vm.handleSocialCallbackParams(
                code = null,
                errParam = "<script>alert(1)</script>",
                linked = null
            )
            advanceUntilIdle()
            assertEquals(
                SocialLinkEvent.Error("Social sign-in failed. Please try again."),
                received.last()
            )

            // Unsolicited sign-in code callback while signed in is ignored without emitting or calling native-exchange.
            val countBeforeCode = received.size
            val reqCountBeforeCode = server.requestCount
            vm.handleSocialCallbackParams(code = "socialCode_12345678", errParam = null, linked = null)
            advanceUntilIdle()
            assertEquals(countBeforeCode, received.size)
            assertEquals(reqCountBeforeCode, server.requestCount)

            collector.cancel()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun updateActiveGateConnTypeRefreshesOpenableRelaysAndPreservesEmptyAndTrackerLists() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"a".repeat(64)}")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
            val sessionReply = java.util.concurrent.atomic.AtomicReference(
                """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550100","siteName":"Main","role":"admin","connType":"dks_cellular","boardModel":"1834","boardRevision":"F","openableRelays":[1,2],$minimalGateCapsFields}}"""
            )
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody(sessionReply.get())
            }

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready && it.session?.gate != null }
            assertEquals(
                listOf(1, 2),
                (vm.bootstrap.value as BootstrapState.Ready).session?.gate?.openableRelays
            )

            // Restricted 1834 [1, 2] -> unrestricted [0, 1, 2] with updated siteName.
            sessionReply.set(
                """
                {
                    "loggedIn": true,
                    "user": "alice",
                    "isResidentOnly": false,
                    "gate": {
                        "phoneNumber": "2145550100",
                        "siteName": "Main North",
                        "role": "admin",
                        "connType": "dks_cellular",
                        "boardModel": "1835",
                        "boardRevision": "F",
                        "openableRelays": [0, 1, 2],
                        $minimalGateCapsFields
                    }
                }
                """.trimIndent()
            )
            val caps = GateCapabilities.EMPTY_RESTRICTED.copy(serverInitiated = true, liveRelays = true)
            vm.updateActiveGateConnType("2145550100", GateConnTypes.DKS_CELLULAR, caps, "F")
            awaitBootstrap(vm) {
                (it as? BootstrapState.Ready)?.session?.gate?.openableRelays == listOf(0, 1, 2)
            }
            val refreshedGate = (vm.bootstrap.value as BootstrapState.Ready).session?.gate
            assertEquals("1835", refreshedGate?.boardModel)
            assertEquals("Main North", refreshedGate?.siteName)

            // Unrestricted -> restricted [1, 2].
            sessionReply.set(
                """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550100","siteName":"Main","role":"admin","connType":"dks_cellular","boardModel":"1834","boardRevision":"F","openableRelays":[1,2],$minimalGateCapsFields}}"""
            )
            vm.updateActiveGateConnType("2145550100", GateConnTypes.DKS_CELLULAR, caps, "F")
            awaitBootstrap(vm) {
                (it as? BootstrapState.Ready)?.session?.gate?.openableRelays == listOf(1, 2)
            }

            // Server-provided emptyList() must be preserved verbatim (not coerced to null).
            sessionReply.set(
                """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550100","siteName":"Main","role":"admin","connType":"dks_cellular","boardModel":"1834","boardRevision":"F","openableRelays":[],$minimalGateCapsFields}}"""
            )
            vm.updateActiveGateConnType("2145550100", GateConnTypes.DKS_CELLULAR, caps, "F")
            awaitBootstrap(vm) {
                (it as? BootstrapState.Ready)?.session?.gate?.openableRelays == emptyList<Int>()
            }
            assertEquals(
                emptyList<Int>(),
                (vm.bootstrap.value as BootstrapState.Ready).session?.gate?.openableRelays
            )

            // Tracker exclusions from server openableRelays preserved verbatim.
            sessionReply.set(
                """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550100","siteName":"Main","role":"admin","connType":"dks_cellular","boardModel":"1835","boardRevision":"F","openableRelays":[0,1,3,4,5],$minimalGateCapsFields}}"""
            )
            vm.updateActiveGateConnType("2145550100", GateConnTypes.DKS_CELLULAR, caps, "F")
            awaitBootstrap(vm) {
                (it as? BootstrapState.Ready)?.session?.gate?.openableRelays == listOf(0, 1, 3, 4, 5)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun updateActiveGateConnTypeIgnoresStaleAsyncReplyAfterSwitchOrNewerUpdate() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        val staleStarted = java.util.concurrent.CountDownLatch(1)
        val releaseStale = java.util.concurrent.CountDownLatch(1)
        val gateBRefreshHandled = java.util.concurrent.CountDownLatch(1)
        val transient500Handled = java.util.concurrent.CountDownLatch(1)
        val returnTransient500 = java.util.concurrent.atomic.AtomicBoolean(false)
        val getSessionCalls = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"b".repeat(64)}")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    if (returnTransient500.get()) {
                        transient500Handled.countDown()
                        return MockResponse().setResponseCode(500)
                            .addHeader("Content-Type", "application/json")
                            .setBody("""{"error":"transient"}""")
                    }
                    return when (val n = getSessionCalls.incrementAndGet()) {
                        1 -> MockResponse().setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550100","siteName":"A","role":"admin","connType":"dks_cellular","boardModel":"1834","openableRelays":[1,2],$minimalGateCapsFields}}"""
                            )

                        2 -> {
                            staleStarted.countDown()
                            releaseStale.await(5, java.util.concurrent.TimeUnit.SECONDS)
                            MockResponse().setResponseCode(200)
                                .addHeader("Content-Type", "application/json")
                                .setBody(
                                    """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550100","siteName":"A","role":"admin","connType":"dks_cellular","boardModel":"1834","openableRelays":[0],$minimalGateCapsFields}}"""
                                )
                        }

                        3 -> MockResponse().setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550100","siteName":"A","role":"admin","connType":"dks_cellular","boardModel":"1835","openableRelays":[0,1,2],$minimalGateCapsFields}}"""
                            )

                        4 -> {
                            gateBRefreshHandled.countDown()
                            MockResponse().setResponseCode(200)
                                .addHeader("Content-Type", "application/json")
                                .setBody(
                                    """{"loggedIn":true,"user":"alice","isResidentOnly":false,"gate":{"phoneNumber":"2145550199","siteName":"B","role":"admin","connType":"network_tcp","openableRelays":[1,2],$minimalGateCapsFields}}"""
                                )
                        }

                        else -> MockResponse().setResponseCode(500)
                            .addHeader("Content-Type", "application/json")
                            .setBody("""{"error":"transient"}""")
                    }
                }
            }

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready && it.session?.gate != null }
            val caps = GateCapabilities.EMPTY_RESTRICTED.copy(serverInitiated = true, liveRelays = true)

            // First update's refresh blocks; second update supersedes it.
            vm.updateActiveGateConnType("2145550100", GateConnTypes.DKS_CELLULAR, caps, "F")
            advanceUntilIdle()
            assertTrue(staleStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

            vm.updateActiveGateConnType("2145550100", GateConnTypes.DKS_CELLULAR, caps, "G")
            awaitBootstrap(vm) {
                (it as? BootstrapState.Ready)?.session?.gate?.openableRelays == listOf(0, 1, 2)
            }
            releaseStale.countDown()
            advanceUntilIdle()
            assertEquals(
                listOf(0, 1, 2),
                (vm.bootstrap.value as BootstrapState.Ready).session?.gate?.openableRelays
            )

            // Switching to gate B cancels any pending refresh and preserves gate B.
            vm.onGateSelected(
                GateInfoDto(
                    phoneNumber = "2145550199",
                    siteName = "B",
                    role = "admin",
                    connType = GateConnTypes.NETWORK_TCP,
                    systemFamily = GateSystemFamilies.SERIES30,
                    openableRelays = listOf(1, 2),
                    capabilities = caps
                )
            )
            advanceUntilIdle()
            assertTrue(gateBRefreshHandled.await(5, java.util.concurrent.TimeUnit.SECONDS))
            awaitBootstrap(vm) {
                (it as? BootstrapState.Ready)?.session?.gate?.phoneNumber == "2145550199"
            }

            // Transient 500 keeps synchronous connType/capabilities/boardRevision update without crashing.
            returnTransient500.set(true)
            val tcpCaps = GateCapabilities.EMPTY_RESTRICTED.copy(serverInitiated = true, liveRelays = false)
            vm.updateActiveGateConnType("2145550199", GateConnTypes.IM_SERVER_MODEM, tcpCaps, "H")
            advanceUntilIdle()
            assertTrue(transient500Handled.await(5, java.util.concurrent.TimeUnit.SECONDS))
            advanceUntilIdle()
            val updatedGate = (vm.bootstrap.value as BootstrapState.Ready).session?.gate
            assertEquals("2145550199", updatedGate?.phoneNumber)
            assertEquals(GateConnTypes.IM_SERVER_MODEM, updatedGate?.connType)
            assertEquals("H", updatedGate?.boardRevision)
            assertEquals(listOf(1, 2), updatedGate?.openableRelays)
        } finally {
            releaseStale.countDown()
            server.shutdown()
        }
    }

    @Test
    fun probeServerRethrowsCancellationInsteadOfReturningFailure() = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseRequest = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                requestStarted.countDown()
                releaseRequest.await(5, TimeUnit.SECONDS)
                return MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = null)
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
            val vm = SessionBootstrapViewModel(storage, api, AuthEventBus(), noopPasskey, testTerminator(storage, api))
            val outcome = AtomicReference<Result<SessionResponse>?>()
            val caught = AtomicReference<Throwable?>()
            val job = launch(Dispatchers.IO) {
                try {
                    outcome.set(vm.probeServer(baseUrl))
                } catch (t: Throwable) {
                    caught.set(t)
                    throw t
                }
            }
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            job.cancel()
            job.join()
            assertNull(outcome.get())
            assertTrue(caught.get() is CancellationException)
        } finally {
            releaseRequest.countDown()
            server.shutdown()
        }
    }

    @Test
    fun delayedSignInRejectsTokenWhenServerSwitchedInFlight() = runTest(testDispatcher) {
        val signInStarted = CountDownLatch(1)
        val releaseSignIn = CountDownLatch(1)
        val serverA = MockWebServer()
        val serverB = MockWebServer()
        serverA.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when {
                request.method == "GET" && request.path == "/api/session" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")

                request.method == "POST" && request.path == "/api/session" -> {
                    signInStarted.countDown()
                    releaseSignIn.await(5, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ok":true,"sessionToken":"dks_stale_a"}""")
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
        serverA.start()
        serverB.start()
        try {
            val urlA = serverA.url("/").toString().trimEnd('/')
            val urlB = serverB.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = urlA, initialToken = null)
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$urlA/")
            var widgetSyncs = 0
            var watchSyncs = 0
            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = AuthEventBus(),
                passkeyAuthenticator = noopPasskey,
                sessionTerminator = testTerminator(storage, api),
                onWidgetSync = { widgetSyncs++ },
                onWatchSync = { watchSyncs++ }
            )
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            serverA.takeRequest()

            val signInJob = launch(Dispatchers.IO) {
                val result = vm.signInPassword(urlA, "alice", "secret")
                assertTrue(result.isFailure)
            }
            assertTrue(signInStarted.await(5, TimeUnit.SECONDS))
            storage.setServerUrl(urlB)
            releaseSignIn.countDown()
            signInJob.join()

            assertNull(storage.currentSessionToken())
            assertEquals(urlB, storage.currentServerUrl())
            assertEquals(0, widgetSyncs)
            assertEquals(0, watchSyncs)
            // Initial bootstrap GET + delayed POST only (no follow-up GET /api/session after rejection).
            assertEquals(2, serverA.requestCount)
        } finally {
            releaseSignIn.countDown()
            serverA.shutdown()
            serverB.shutdown()
        }
    }

    @Test
    fun signedOutSameOriginConfigureLinkLoadsGateBranding() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = null)
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false}""")
            )
            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":false,"siteName":"North Gate"}""")
            )
            vm.handleParsedConfigureLink(ParsedConfigureLink(baseUrl, "north"))

            val req = server.takeRequest(5, TimeUnit.SECONDS)
            assertEquals("/api/session?gate=north", req?.path)
            assertEquals("north", vm.pendingGateSlug.value)
            assertNull(vm.pendingServerSwitch.value)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun onAccountDeletedClearsSessionWithoutCallingServerLogout() = runTest(testDispatcher) {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_del_${"a".repeat(56)}")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"loggedIn":true,"user":"alice"}""")
            )
            val syncDone = CountDownLatch(1)
            val vm = SessionBootstrapViewModel(
                sessionStorage = storage,
                api = api,
                authEvents = events,
                passkeyAuthenticator = noopPasskey,
                sessionTerminator = testTerminator(storage, api),
                onWidgetSync = { syncDone.countDown() }
            )
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            server.takeRequest()
            val countBeforeDelete = server.requestCount

            vm.onAccountDeleted()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (syncDone.count > 0 && System.nanoTime() < deadline) {
                testScheduler.advanceUntilIdle()
                syncDone.await(10, TimeUnit.MILLISECONDS)
            }
            assertEquals(0L, syncDone.count)

            assertNull(storage.currentSessionToken())
            assertEquals(countBeforeDelete, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    private fun jsonOk(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    @Test
    fun signedInInviteFlowsPreservePendingInviteAndRouteWithoutSessionExpired() = runTest(testDispatcher) {
        val oldServer = MockWebServer()
        val inviteServer = MockWebServer()
        oldServer.start()
        inviteServer.start()
        try {
            val oldUrl = oldServer.url("/").toString().trimEnd('/')
            val inviteUrl = inviteServer.url("/").toString().trimEnd('/')
            val oldToken = "dks_${"1".repeat(64)}"
            val newToken = "dks_${"2".repeat(64)}"
            val invite = ParsedInviteLink(inviteUrl, "k".repeat(32))

            // 1. Password invite acceptance
            run {
                val storage = FakeSessionStorage(initialServerUrl = oldUrl, initialToken = oldToken)
                val events = AuthEventBus()
                val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))
                oldServer.enqueue(jsonOk("""{"loggedIn":true,"user":"alice"}"""))
                oldServer.enqueue(jsonOk("""{"ok":true}"""))
                inviteServer.enqueue(jsonOk("""{"ok":true,"sessionToken":"$newToken"}"""))
                inviteServer.enqueue(jsonOk("""{"loggedIn":true,"user":"bob","isResidentOnly":true}"""))

                val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
                awaitBootstrap(vm) { it is BootstrapState.Ready }
                vm.handleParsedInvite(invite)
                advanceUntilIdle()
                assertTrue(vm.acceptInvite(inviteUrl, invite.token, "pw-12345678").isSuccess)
                advanceUntilIdle()
                assertEquals(invite, vm.pendingInvite.value)
                assertEquals(AppRoute.AcceptInvite, (vm.bootstrap.value as BootstrapState.Ready).startRoute)
            }

            // 2. Browser-social invite start
            run {
                val storage = FakeSessionStorage(initialServerUrl = oldUrl, initialToken = oldToken)
                val events = AuthEventBus()
                val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))
                oldServer.enqueue(jsonOk("""{"loggedIn":true,"user":"alice"}"""))
                oldServer.enqueue(jsonOk("""{"ok":true}"""))
                inviteServer.enqueue(
                    jsonOk("""{"url":"https://idp.example.com/auth","nativeVerifier":"v-soc-inv"}""")
                )

                val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
                awaitBootstrap(vm) { it is BootstrapState.Ready }
                vm.handleParsedInvite(invite)
                advanceUntilIdle()
                assertTrue(vm.startSocial(inviteUrl, "google", invite = invite.token).isSuccess)
                advanceUntilIdle()
                assertEquals(invite, vm.pendingInvite.value)
                assertEquals(AppRoute.AcceptInvite, (vm.bootstrap.value as BootstrapState.Ready).startRoute)
            }

            // 3. Native Google invite sign-in
            run {
                val storage = FakeSessionStorage(initialServerUrl = oldUrl, initialToken = oldToken)
                val events = AuthEventBus()
                val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))
                val googleAuth = object : PasskeyAuthenticator {
                    override suspend fun authenticate(activityContext: Context, requestJson: String): PasskeyResult =
                        PasskeyResult.Cancelled

                    override suspend fun signInWithGoogle(
                        activityContext: Context,
                        serverClientId: String,
                        nonce: String,
                        hostedDomain: String?
                    ): GoogleSignInResult = GoogleSignInResult.Success("id-tok-1")
                }
                oldServer.enqueue(jsonOk("""{"loggedIn":true,"user":"alice"}"""))
                oldServer.enqueue(jsonOk("""{"ok":true}"""))
                inviteServer.enqueue(jsonOk("""{"nonce":"n-1","clientId":"cid-1"}"""))
                inviteServer.enqueue(jsonOk("""{"ok":true,"sessionToken":"$newToken"}"""))
                inviteServer.enqueue(jsonOk("""{"loggedIn":true,"user":"bob","isResidentOnly":true}"""))

                val vm = SessionBootstrapViewModel(storage, api, events, googleAuth, testTerminator(storage, api))
                awaitBootstrap(vm) { it is BootstrapState.Ready }
                vm.handleParsedInvite(invite)
                advanceUntilIdle()
                val res = vm.signInWithSocialGoogleNative(
                    serverUrl = inviteUrl,
                    providerId = "google",
                    activityContext = ContextWrapper(null),
                    invite = invite.token
                )
                advanceUntilIdle()
                assertTrue(res.isSuccess)
                assertEquals(invite, vm.pendingInvite.value)
            }
        } finally {
            oldServer.shutdown()
            inviteServer.shutdown()
        }
    }

    @Test
    fun serverSwitchPreservesTargetGateSlugAndBranding() = runTest(testDispatcher) {
        val serverA = MockWebServer()
        val serverB = MockWebServer()
        serverA.start()
        serverB.start()
        try {
            val urlA = serverA.url("/").toString().trimEnd('/')
            val urlB = serverB.url("/").toString().trimEnd('/')
            val storage = FakeSessionStorage(initialServerUrl = urlA, initialToken = "dks_${"3".repeat(64)}")
            val events = AuthEventBus()
            val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events))
            serverA.enqueue(jsonOk("""{"loggedIn":true,"user":"alice"}"""))
            serverA.enqueue(jsonOk("""{"ok":true}"""))
            serverB.enqueue(jsonOk("""{"loggedIn":false,"branding":{"siteName":"West Gate HOA","slug":"west"}}"""))

            val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
            awaitBootstrap(vm) { it is BootstrapState.Ready }
            vm.executeConfirmedServerSwitch(ParsedConfigureLink(urlB, "west"))
            advanceUntilIdle()

            assertEquals("west", vm.pendingGateSlug.value)
            val ready = vm.bootstrap.value as BootstrapState.Ready
            assertEquals(AppRoute.SignIn, ready.startRoute)
            assertEquals("West Gate HOA", ready.session?.branding?.siteName)
        } finally {
            serverA.shutdown()
            serverB.shutdown()
        }
    }

    @Test
    fun sessionExpiredOutsideInviteRoutesToSignInAndInsideInvitePreservesInviteAndSocialState() =
        runTest(testDispatcher) {
            val server = MockWebServer()
            server.start()
            try {
                val baseUrl = server.url("/").toString().trimEnd('/')
                val invite = ParsedInviteLink(baseUrl, "m".repeat(32))

                // 1. Outside invite -> SignIn
                run {
                    val storage = FakeSessionStorage(
                        initialServerUrl = baseUrl,
                        initialToken = "dks_${"4".repeat(64)}"
                    )
                    val events = AuthEventBus()
                    val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
                    server.enqueue(jsonOk("""{"loggedIn":true,"user":"alice"}"""))
                    val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
                    awaitBootstrap(vm) { it is BootstrapState.Ready }

                    events.emit(AuthEvent.SessionExpired)
                    advanceUntilIdle()
                    val ready = vm.bootstrap.value as BootstrapState.Ready
                    assertEquals(AppRoute.SignIn, ready.startRoute)
                    assertNull(ready.session)
                }

                // 2. On AcceptInvite with pending invite and in-flight social state -> preserved, session cleared
                run {
                    val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = null)
                    val events = AuthEventBus()
                    val api = ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, events), "$baseUrl/")
                    server.enqueue(jsonOk("""{"loggedIn":false}"""))
                    server.enqueue(
                        jsonOk("""{"url":"https://idp.example.com/auth","nativeVerifier":"v-keep-social"}""")
                    )
                    server.enqueue(jsonOk("""{"ok":true,"sessionToken":"dks_${"5".repeat(64)}"}"""))
                    server.enqueue(jsonOk("""{"loggedIn":true,"user":"bob","isResidentOnly":true}"""))

                    val vm = SessionBootstrapViewModel(storage, api, events, noopPasskey, testTerminator(storage, api))
                    awaitBootstrap(vm) { it is BootstrapState.Ready }
                    vm.handleParsedInvite(invite)
                    advanceUntilIdle()
                    assertTrue(vm.startSocial(baseUrl, "google", invite = invite.token).isSuccess)

                    events.emit(AuthEvent.SessionExpired)
                    advanceUntilIdle()

                    assertEquals(invite, vm.pendingInvite.value)
                    val afterExpire = vm.bootstrap.value as BootstrapState.Ready
                    assertEquals(AppRoute.AcceptInvite, afterExpire.startRoute)
                    assertNull(afterExpire.session)

                    // Pending social verifier survived 401 and completes exchange.
                    vm.handleSocialCallbackParams(code = "valid_code_1234", errParam = null)
                    advanceUntilIdle()
                    assertEquals("bob", (vm.bootstrap.value as BootstrapState.Ready).session?.user)
                }
            } finally {
                server.shutdown()
            }
        }
}
