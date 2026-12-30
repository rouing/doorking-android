package com.doorking.gate.core.network

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.UNCONFIGURED_BASE_URL
import java.net.InetAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class AuthInterceptorCoreTest {

    private lateinit var server: MockWebServer

    private class FakeStorage(serverUrl: String, token: String? = null, tokenServerOrigin: String? = null) :
        SessionStorage {
        private val _state = MutableStateFlow(
            StoredAuthState(
                serverUrl = serverUrl,
                sessionToken = token,
                tokenServerOrigin = tokenServerOrigin,
                loaded = true
            )
        )
        override val state: StateFlow<StoredAuthState> = _state
        override fun currentServerUrl(): String = _state.value.serverUrl
        override fun currentSessionToken(): String? = _state.value.sessionToken
        override suspend fun awaitLoaded(): StoredAuthState = _state.value
        override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean {
            _state.value = _state.value.copy(sessionToken = token, tokenServerOrigin = expectedServerOrigin)
            return true
        }
        override suspend fun clearSessionToken() {
            _state.value = _state.value.copy(sessionToken = null, tokenServerOrigin = null)
        }
        override suspend fun setServerUrl(url: String) {
            _state.value = _state.value.copy(serverUrl = url)
        }
        override suspend fun setLastGatePhone(phone: String?) {}
        override suspend fun setThemeMode(mode: ThemeMode) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setBiometricKeyId(keyId: String?) {}
        override suspend fun setHardwareVideoDecoding(enabled: Boolean) {}
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun rewritesOnlyUnconfiguredPlaceholderHostAndNeverExplicitUrls() = runTest {
        val other = MockWebServer()
        other.start()
        try {
            val primaryUrl = server.url("/").toString().trimEnd('/')
            val otherUrl = other.url("/").toString().trimEnd('/')
            val storage = FakeStorage(serverUrl = primaryUrl, token = "dks_primary_tok")
            val client = ApiClientFactory.createOkHttp(storage, AuthEventBus())
            val api = ApiClientFactory.createApi(client, baseUrl = UNCONFIGURED_BASE_URL)

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"gates":[]}"""))
            api.listGates()
            val placeholderReq = server.takeRequest()
            assertEquals("/api/gates", placeholderReq.path)
            assertEquals("Bearer dks_primary_tok", placeholderReq.getHeader("Authorization"))

            // getSessionAtUrl carries X-Doorking-Explicit-Url: 1, must hit other server without Bearer or internal header.
            other.enqueue(MockResponse().setResponseCode(200).setBody("""{"loggedIn":false}"""))
            api.getSessionAtUrl("$otherUrl/api/session")
            val explicitReq = other.takeRequest()
            assertEquals("/api/session", explicitReq.path)
            assertNull(explicitReq.getHeader("Authorization"))
            assertNull(explicitReq.getHeader(DoorkingAuthInterceptor.HEADER_EXPLICIT_URL))

            // Non-placeholder URL even WITHOUT explicit header must NOT be rewritten to primary server.
            val nonPlaceholderApi = ApiClientFactory.createApi(client, baseUrl = "$otherUrl/")
            other.enqueue(MockResponse().setResponseCode(200).setBody("""{"gates":[]}"""))
            nonPlaceholderApi.listGates()
            val directReq = other.takeRequest()
            assertEquals("/api/gates", directReq.path)
            assertNull(directReq.getHeader("Authorization"))
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun ipv6OriginMatchingBracketsHostConsistently() = runTest {
        val ipv6Server = MockWebServer()
        ipv6Server.start(InetAddress.getByName("::1"), 0)
        try {
            val ipv6Base = "http://[::1]:${ipv6Server.port}"
            val storage = FakeStorage(
                serverUrl = ipv6Base,
                token = "dks_ipv6_tok",
                tokenServerOrigin = ipv6Base
            )
            val client = ApiClientFactory.createOkHttp(storage, AuthEventBus())
            val api = ApiClientFactory.createApi(client, baseUrl = UNCONFIGURED_BASE_URL)

            ipv6Server.enqueue(MockResponse().setResponseCode(200).setBody("""{"gates":[]}"""))
            api.listGates()
            val req = ipv6Server.takeRequest()
            assertEquals("Bearer dks_ipv6_tok", req.getHeader("Authorization"))
        } finally {
            ipv6Server.shutdown()
        }
    }
}
