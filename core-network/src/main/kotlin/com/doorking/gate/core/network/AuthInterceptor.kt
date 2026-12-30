package com.doorking.gate.core.network

import android.net.TrafficStats
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.originOf
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ServerNotConfiguredException : IOException("DoorKing server URL is not configured")

sealed interface AuthEvent {
    data object SessionExpired : AuthEvent
    data object MustChangePassword : AuthEvent
}

/**
 * Coordinates interactive passkey/biometric/password step-up confirmation when a protected endpoint
 * returns `403 { stepUp: true }`.
 */
fun interface StepUpCoordinator {
    suspend fun confirmStepUp(error: ApiErrorResponse): Boolean
}

class AuthEventBus {
    private val _events = MutableSharedFlow<AuthEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<AuthEvent> = _events.asSharedFlow()

    fun emit(event: AuthEvent) {
        _events.tryEmit(event)
    }
}

/**
 * Rewrites relative API requests to the user's configured server URL, attaches `Authorization: Bearer`
 * strictly when the target origin matches the session token's origin and the endpoint is not on the
 * unauthenticated allowlist, sends `X-Client-Auth: bearer` on sign-in endpoints, and handles `401` /
 * `403 mustChangePassword` / `403 stepUp` responses consistently across Retrofit, Coil, and Media3.
 */
class DoorkingAuthInterceptor(
    private val sessionStorage: SessionStorage,
    private val authEvents: AuthEventBus,
    private val json: Json,
    @Volatile var stepUpCoordinator: StepUpCoordinator? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : Interceptor {

    constructor(
        sessionStorage: SessionStorage,
        authEvents: AuthEventBus,
        json: Json,
        stepUpCoordinator: StepUpCoordinator
    ) : this(
        sessionStorage = sessionStorage,
        authEvents = authEvents,
        json = json,
        stepUpCoordinator = stepUpCoordinator,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private val clearingSession = AtomicBoolean(false)

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val explicitUrl = original.header(HEADER_EXPLICIT_URL) == "1"
        val noInteractiveStepUp = original.header(HEADER_NO_INTERACTIVE_STEP_UP) == "1"

        val targetsPlaceholder = original.url.host.equals(UNCONFIGURED_HOST, ignoreCase = true)
        val rewritten = if (explicitUrl) {
            if (targetsPlaceholder) {
                throw ServerNotConfiguredException()
            }
            original
        } else if (targetsPlaceholder) {
            val configuredRaw = sessionStorage.currentServerUrl().trim()
            val configured = configuredRaw.takeIf { it.isNotEmpty() }?.toHttpUrlOrNull()
                ?: throw ServerNotConfiguredException()
            if (configured.host.equals(UNCONFIGURED_HOST, ignoreCase = true)) {
                throw ServerNotConfiguredException()
            }
            rewriteUrl(original, configured)
        } else {
            original
        }
        val path = rewritten.url.encodedPath
        val method = rewritten.method
        val unauthenticated = isUnauthenticatedRequest(method, path)

        val stored = sessionStorage.state.value
        val token = stored.sessionToken
        val targetOrigin = originOf(rewritten.url)
        val allowedOrigin = stored.tokenServerOrigin ?: serverOriginOf(stored.serverUrl)
        val originMatches = allowedOrigin != null && targetOrigin.equals(allowedOrigin, ignoreCase = true)

        val builder = rewritten.newBuilder()
            .removeHeader(HEADER_EXPLICIT_URL)
            .removeHeader(HEADER_NO_INTERACTIVE_STEP_UP)
        if (original.header("Accept") == null) {
            builder.header("Accept", "application/json")
        }

        val shouldAttachBearer = original.header("Authorization") == null &&
            !token.isNullOrBlank() &&
            !unauthenticated &&
            originMatches

        if (unauthenticated) {
            builder.removeHeader("Authorization")
        } else if (shouldAttachBearer) {
            builder.header("Authorization", "Bearer $token")
        }
        if (path in BEARER_ISSUE_PATHS && method.equals("POST", ignoreCase = true)) {
            builder.header("X-Client-Auth", "bearer")
        }

        val request = builder.build()
        val trafficTag = tagForPath(path)
        val response = proceedTagged(chain, request, trafficTag)

        if (response.code == 401 && !unauthenticated && originMatches && !token.isNullOrBlank()) {
            if (clearingSession.compareAndSet(false, true)) {
                scope.launch {
                    try {
                        // Only clear if the failing token is still the active session token (protects against late 401s after rotation).
                        if (sessionStorage.currentSessionToken() == token) {
                            sessionStorage.clearSessionToken()
                            authEvents.emit(AuthEvent.SessionExpired)
                        }
                    } finally {
                        clearingSession.set(false)
                    }
                }
            }
            return response
        }

        if (response.code == 403 && !unauthenticated && originMatches) {
            val errorBody = peekApiError(response)
            if (errorBody?.mustChangePassword == true) {
                authEvents.emit(AuthEvent.MustChangePassword)
                return response
            }
            val coordinator = stepUpCoordinator
            val skipInteractive = noInteractiveStepUp || path in STEP_UP_PATHS
            if (errorBody?.stepUp == true && !skipInteractive && coordinator != null) {
                if (chain.call().isCanceled()) {
                    return response
                }
                val rawErrorBytes = runCatchingNonFatal {
                    response.peekBody(MAX_ERROR_PEEK_BYTES).bytes()
                }.getOrDefault(ByteArray(0))
                val errorMediaType = response.body?.contentType()
                response.close()
                val confirmed = awaitStepUp(chain.call(), coordinator, errorBody)
                if (confirmed && !chain.call().isCanceled()) {
                    return proceedTagged(chain, request, trafficTag)
                }
                if (chain.call().isCanceled()) {
                    throw IOException("Canceled")
                }
                return response.newBuilder()
                    .body(rawErrorBytes.toResponseBody(errorMediaType))
                    .build()
            }
        }

        return response
    }

    private fun awaitStepUp(call: Call, coordinator: StepUpCoordinator, errorBody: ApiErrorResponse): Boolean {
        if (call.isCanceled()) return false
        return try {
            runBlocking {
                val stepUpDeferred = async { coordinator.confirmStepUp(errorBody) }
                val cancelWatcher = launch(Dispatchers.Default) {
                    while (isActive && !call.isCanceled()) {
                        delay(STEP_UP_CANCEL_POLL_MS)
                    }
                    if (call.isCanceled()) {
                        stepUpDeferred.cancel()
                    }
                }
                try {
                    stepUpDeferred.await()
                } finally {
                    cancelWatcher.cancel()
                }
            }
        } catch (_: CancellationException) {
            false
        }
    }

    private fun proceedTagged(chain: Interceptor.Chain, request: okhttp3.Request, tag: Int): Response {
        runCatchingNonFatal { TrafficStats.setThreadStatsTag(tag) }
        return try {
            chain.proceed(request)
        } finally {
            runCatchingNonFatal { TrafficStats.clearThreadStatsTag() }
        }
    }

    private fun rewriteUrl(request: okhttp3.Request, configured: HttpUrl): okhttp3.Request {
        val old = request.url
        if (!old.host.equals(UNCONFIGURED_HOST, ignoreCase = true)) {
            return request
        }
        if (old.scheme == configured.scheme && old.host == configured.host && old.port == configured.port) {
            return request
        }
        val nextUrl = old.newBuilder()
            .scheme(configured.scheme)
            .host(configured.host)
            .port(configured.port)
            .build()
        return request.newBuilder().url(nextUrl).build()
    }

    private fun peekApiError(response: Response): ApiErrorResponse? {
        val contentType = response.header("Content-Type").orEmpty()
        if (!contentType.contains("json", ignoreCase = true)) return null
        return runCatchingNonFatal {
            val raw = response.peekBody(MAX_ERROR_PEEK_BYTES).string()
            json.decodeFromString<ApiErrorResponse>(raw)
        }.getOrNull()
    }

    companion object {
        const val HEADER_NO_INTERACTIVE_STEP_UP = "X-Doorking-No-Interactive-StepUp"
        const val HEADER_EXPLICIT_URL = "X-Doorking-Explicit-Url"
        private const val UNCONFIGURED_HOST = "unconfigured.invalid"
        private const val MAX_ERROR_PEEK_BYTES = 16_384L
        private const val STEP_UP_CANCEL_POLL_MS = 50L

        private val UNAUTHENTICATED_PATHS = setOf(
            "/api/auth/lookup",
            "/api/invite/check",
            "/api/invite",
            "/api/password-reset/request",
            "/api/server-info",
            "/api/sso/discover",
            "/api/sso/start",
            "/api/sso/native-exchange",
            "/api/sso/google-nonce",
            "/api/sso/google-id-token",
            "/api/social/start",
            "/api/social/native-exchange",
            "/api/social/google-nonce",
            "/api/social/google-id-token",
            "/api/passkey/options",
            "/api/passkey/session"
        )

        private val STEP_UP_PATHS = setOf(
            "/api/me/step-up/options",
            "/api/me/step-up",
            "/api/me/step-up/biometric/options"
        )

        private val BEARER_ISSUE_PATHS = setOf(
            "/api/session",
            "/api/passkey/session",
            "/api/sso/native-exchange",
            "/api/sso/google-id-token",
            "/api/social/native-exchange",
            "/api/social/google-id-token",
            "/api/setup",
            "/api/invite"
        )

        const val TAG_OTHER = 0x444B00
        const val TAG_AUTH = 0x444B01
        const val TAG_PORTAL = 0x444B02
        const val TAG_STAFF = 0x444B03
        const val TAG_MEDIA = 0x444B04
        const val TAG_ADMIN = 0x444B05
        const val TAG_SSE = 0x444B07
        const val TAG_LIVE_CAMERA = 0x444B08

        fun tagForPath(path: String): Int {
            val p = path.lowercase()
            return when {
                p.endsWith("/events") && (p.startsWith("/api/gates/") || p.startsWith("/api/portal/gates/")) -> TAG_SSE

                p.contains("/cameras/live") -> TAG_LIVE_CAMERA

                p.startsWith("/api/session") ||
                    p.startsWith("/api/auth/") ||
                    p.startsWith("/api/me") ||
                    p.startsWith("/api/passkey") ||
                    p.startsWith("/api/sso") ||
                    p.startsWith("/api/social") ||
                    p.startsWith("/api/invite") ||
                    p.startsWith("/api/password-reset") ||
                    p.startsWith("/api/setup") ||
                    p.startsWith("/api/server-info") -> TAG_AUTH

                p.startsWith("/api/portal/") -> TAG_PORTAL

                p.startsWith("/api/branding/") ||
                    p.contains("/cameras") ||
                    p.contains("/snapshots") ||
                    p.contains("/media/") ||
                    p.endsWith(".jpg") ||
                    p.endsWith(".jpeg") ||
                    p.endsWith(".mp4") -> TAG_MEDIA

                p.contains("/settings") ||
                    p.endsWith("/logo") ||
                    p.endsWith("/logo/settings") ||
                    p.contains("/sso") ||
                    p.contains("/prefs") ||
                    p.contains("/users") ||
                    p.contains("/share") ||
                    p.contains("/login") ||
                    p.contains("/api-keys") ||
                    p.contains("/webhooks") ||
                    p.contains("/schedules") ||
                    p.contains("/audit") ||
                    p.contains("/history") ||
                    p.contains("/pull-archive") ||
                    p.contains("/delete-data") -> TAG_ADMIN

                p.startsWith("/api/gates") || p.startsWith("/api/gate-add") -> TAG_STAFF

                else -> TAG_OTHER
            }
        }

        fun isUnauthenticatedRequest(method: String, path: String): Boolean {
            if (path == "/api/session" && method.equals("POST", ignoreCase = true)) return true
            if (path.startsWith("/api/branding/") &&
                (method.equals("GET", ignoreCase = true) || method.equals("HEAD", ignoreCase = true))
            ) {
                return true
            }
            return path in UNAUTHENTICATED_PATHS
        }
    }
}
