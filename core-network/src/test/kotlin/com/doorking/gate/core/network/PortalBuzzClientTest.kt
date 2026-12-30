package com.doorking.gate.core.network

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.serverOriginOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PortalBuzzClientTest {
    @Test
    fun forwardsStructuredSuccessAndRequestsHeadlessStepUpHandling() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"ok":true,"alreadyOpen":true,"cooldownSeconds":0}"""))
            server.enqueue(MockResponse().setBody("""{"ok":true,"alreadyOpen":false,"cooldownSeconds":5}"""))
            val client = PortalBuzzClient(ApiClientFactory.createApi(OkHttpClient(), server.url("/").toString()))

            assertEquals(PortalBuzzResult.Opened(true, 0), client.buzz("5550100", 1, "001"))
            assertEquals(PortalBuzzResult.Opened(false, 5), client.buzz("5550100", 1))
            val request = server.takeRequest()
            assertEquals("/api/portal/gates/5550100/buzz", request.path)
            assertEquals("1", request.getHeader("X-Doorking-No-Interactive-StepUp"))
            assertEquals("""{"relay":1,"code":"001"}""", request.body.readUtf8())
        }
    }

    @Test
    fun distinguishesStepUpBusyAndOtherFailures() = runBlocking {
        MockWebServer().use { server ->
            val cases = listOf(
                Triple(403, """{"error":"Confirm your identity","stepUp":true}""", PortalBuzzResult.RequiresStepUp),
                Triple(403, """{"error":"Not allowed"}""", PortalBuzzResult.Failed("Not allowed")),
                Triple(409, """{"error":"Syncing"}""", PortalBuzzResult.Busy("Syncing")),
                Triple(429, """{"error":"Wait"}""", PortalBuzzResult.Busy("Wait")),
                Triple(503, "<html>offline</html>", PortalBuzzResult.Busy("Unable to open the gate (HTTP 503)")),
                Triple(204, "", PortalBuzzResult.Failed("The server did not confirm the gate opened."))
            )
            val client = PortalBuzzClient(ApiClientFactory.createApi(OkHttpClient(), server.url("/").toString()))
            for ((status, body, expected) in cases) {
                server.enqueue(MockResponse().setResponseCode(status).setBody(body))
                assertEquals(expected, client.buzz("5550100", 1))
            }
        }
    }

    @Test
    fun cancellationDoesNotBecomeAUserVisibleFailure() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val started = CompletableDeferred<Unit>()
            val transport = OkHttpClient.Builder().addInterceptor { chain ->
                started.complete(Unit)
                chain.proceed(chain.request())
            }.build()
            val client = PortalBuzzClient(ApiClientFactory.createApi(transport, server.url("/").toString()))
            var result: PortalBuzzResult? = null
            val job = launch { result = client.buzz("5550100", 1) }
            withTimeout(3_000) { started.await() }
            job.cancelAndJoin()
            assertNull(result)
        }
    }

    @Test
    fun signOutSendsJsonWithOrWithoutBiometricKeyId() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().setBody("""{"ok":true}""")) }
            val api = ApiClientFactory.createApi(OkHttpClient(), server.url("/").toString())
            api.signOut()
            api.signOut(LogoutRequest("example-key"))
            val anonymous = server.takeRequest()
            val biometric = server.takeRequest()
            assertEquals("DELETE", anonymous.method)
            assertEquals("/api/session", anonymous.path)
            assertEquals("{}", anonymous.body.readUtf8())
            assertEquals("/api/session", biometric.path)
            assertEquals("""{"biometricKeyId":"example-key"}""", biometric.body.readUtf8())
        }
    }

    @Test
    fun interactiveStepUpOmitsHeaderPromptsAndRetriesOn403StepUp() = runBlocking {
        MockWebServer().use { server ->
            val baseUrl = server.url("/").toString().trimEnd('/')
            val storage = object : SessionStorage {
                private val flow = MutableStateFlow(
                    StoredAuthState(
                        serverUrl = baseUrl,
                        sessionToken = "dks_${"a".repeat(64)}",
                        tokenServerOrigin = serverOriginOf(baseUrl),
                        loaded = true
                    )
                )
                override val state: StateFlow<StoredAuthState> = flow.asStateFlow()
                override fun currentServerUrl(): String = flow.value.serverUrl
                override fun currentSessionToken(): String? = flow.value.sessionToken
                override suspend fun awaitLoaded(): StoredAuthState = flow.value
                override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean = true
                override suspend fun clearSessionToken() = Unit
                override suspend fun setServerUrl(url: String) = Unit
                override suspend fun setLastGatePhone(phone: String?) = Unit
                override suspend fun setThemeMode(mode: ThemeMode) = Unit
                override suspend fun setBiometricLockEnabled(enabled: Boolean) = Unit
                override suspend fun setBiometricKeyId(keyId: String?) = Unit
                override suspend fun setHardwareVideoDecoding(enabled: Boolean) = Unit
            }
            var promptCount = 0
            val interceptor = DoorkingAuthInterceptor(
                sessionStorage = storage,
                authEvents = AuthEventBus(),
                json = ApiClientFactory.json,
                stepUpCoordinator = StepUpCoordinator {
                    promptCount++
                    true
                }
            )
            val http = OkHttpClient.Builder().addInterceptor(interceptor).build()
            val client = PortalBuzzClient(ApiClientFactory.createApi(http, "$baseUrl/"))

            server.enqueue(
                MockResponse()
                    .setResponseCode(403)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"error":"Confirm your identity","stepUp":true}""")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"ok":true,"alreadyOpen":false,"cooldownSeconds":5}""")
            )

            val result = client.buzz("5550100", 1, "001", interactiveStepUp = true)
            assertEquals(PortalBuzzResult.Opened(false, 5), result)
            assertEquals(1, promptCount)

            val firstReq = server.takeRequest()
            val retryReq = server.takeRequest()
            assertNull(firstReq.getHeader("X-Doorking-No-Interactive-StepUp"))
            assertNull(retryReq.getHeader("X-Doorking-No-Interactive-StepUp"))
        }
    }
}
