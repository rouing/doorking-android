package com.doorking.gate.core.network

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.UNCONFIGURED_BASE_URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.asResponseBody
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

object ApiClientFactory {

    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        encodeDefaults = true
    }

    val patchJson: Json = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    val sharedConnectionPool: ConnectionPool = ConnectionPool()

    fun createOkHttp(
        sessionStorage: SessionStorage,
        authEvents: AuthEventBus,
        debugLoggingInterceptor: Interceptor? = null,
        authInterceptor: DoorkingAuthInterceptor? = null,
        extraInterceptors: List<Interceptor> = emptyList(),
        connectionPool: ConnectionPool? = null,
        scope: CoroutineScope? = null,
    ): OkHttpClient {
        val resolvedAuthInterceptor = authInterceptor ?: if (scope != null) {
            DoorkingAuthInterceptor(sessionStorage, authEvents, json, scope = scope)
        } else {
            DoorkingAuthInterceptor(sessionStorage, authEvents, json)
        }
        val builder = OkHttpClient.Builder()
            .connectionPool(connectionPool ?: sharedConnectionPool)
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 8 })
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(resolvedAuthInterceptor)

        for (interceptor in extraInterceptors) {
            builder.addInterceptor(interceptor)
        }
        if (debugLoggingInterceptor != null) {
            builder.addInterceptor(debugLoggingInterceptor)
        }
        return builder.build()
    }

    /**
     * Dedicated OkHttpClient with its own Dispatcher and no interactive step-up coordinator so
     * step-up verification requests (`getStepUpOptions`, `confirmStepUp`, `getBiometricStepUpChallenge`)
     * share the [ConnectionPool] while never deadlocking behind blocked calls on the primary client.
     */
    fun createStepUpOkHttp(
        sessionStorage: SessionStorage,
        authEvents: AuthEventBus,
        debugLoggingInterceptor: Interceptor? = null,
        onSessionCleared: () -> Unit = {},
        extraInterceptors: List<Interceptor> = emptyList(),
        connectionPool: ConnectionPool? = null,
        scope: CoroutineScope? = null,
    ): OkHttpClient = createOkHttp(
        sessionStorage = sessionStorage,
        authEvents = authEvents,
        debugLoggingInterceptor = debugLoggingInterceptor,
        authInterceptor = if (scope != null) {
            DoorkingAuthInterceptor(
                sessionStorage = sessionStorage,
                authEvents = authEvents,
                json = json,
                onSessionCleared = onSessionCleared,
                stepUpCoordinator = null,
                scope = scope,
            )
        } else {
            DoorkingAuthInterceptor(
                sessionStorage = sessionStorage,
                authEvents = authEvents,
                json = json,
                onSessionCleared = onSessionCleared,
                stepUpCoordinator = null,
            )
        },
        extraInterceptors = extraInterceptors,
        connectionPool = connectionPool,
        scope = scope,
    )

    /**
     * Dedicated OkHttpClient derived from [baseClient] with its own [Dispatcher] and no interactive
     * step-up coordinator for Coil image loads and Media3 playback so media fetches share the
     * connection pool without starving or deadlocking interactive API calls.
     */
    fun createMediaOkHttp(
        baseClient: OkHttpClient,
        sessionStorage: SessionStorage,
        authEvents: AuthEventBus,
        onSessionCleared: () -> Unit = {},
        scope: CoroutineScope? = null,
    ): OkHttpClient {
        val mediaInterceptor = if (scope != null) {
            DoorkingAuthInterceptor(
                sessionStorage = sessionStorage,
                authEvents = authEvents,
                json = json,
                onSessionCleared = onSessionCleared,
                stepUpCoordinator = null,
                scope = scope,
            )
        } else {
            DoorkingAuthInterceptor(
                sessionStorage = sessionStorage,
                authEvents = authEvents,
                json = json,
                onSessionCleared = onSessionCleared,
                stepUpCoordinator = null,
            )
        }
        return baseClient.newBuilder()
            .dispatcher(Dispatcher())
            .apply {
                interceptors().removeAll { it is DoorkingAuthInterceptor }
                interceptors().add(0, mediaInterceptor)
            }
            .build()
    }

    /**
     * Dedicated OkHttpClient derived from [baseClient] with a 90-second read timeout for
     * long-running `testCameras` P2P diagnostics.
     */
    fun createCameraTestOkHttp(baseClient: OkHttpClient): OkHttpClient =
        baseClient.newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .build()

    fun createApi(
        okHttpClient: OkHttpClient,
        baseUrl: String = UNCONFIGURED_BASE_URL,
    ): DoorkingApi {
        val trimmed = baseUrl.trim()
        val candidate = when {
            trimmed.isEmpty() -> UNCONFIGURED_BASE_URL
            trimmed.endsWith("/") -> trimmed
            else -> "$trimmed/"
        }
        val parsed = candidate.toHttpUrlOrNull()
        val safeBaseUrl = if (parsed != null && parsed.encodedQuery == null && parsed.fragment == null) {
            candidate
        } else {
            UNCONFIGURED_BASE_URL
        }
        return Retrofit.Builder()
            .baseUrl(safeBaseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(DoorkingApi::class.java)
    }

    fun parseApiErrorResponse(raw: String?): ApiErrorResponse? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<ApiErrorResponse>(raw) }.getOrNull()
    }

    fun parseApiError(raw: String?, code: Int, fallback: String): String =
        formatApiError(parseApiErrorResponse(raw), code, fallback)

    fun formatApiError(parsed: ApiErrorResponse?, code: Int, fallback: String): String {
        if (parsed != null && parsed.error.isNotBlank()) return parsed.error
        return "$fallback (HTTP $code)"
    }

    fun parseErrorMessage(error: Throwable): String {
        if (error is HttpException) {
            val parsed = parseApiErrorResponse(error.errorBodyText())
            if (parsed != null && parsed.error.isNotBlank()) return parsed.error
            return "Server returned HTTP ${error.code()}"
        }
        return error.message?.takeIf { it.isNotBlank() } ?: "Unable to reach server"
    }
}

// Reads a copy of the response so another error handler can still inspect the body.
fun HttpException.errorBodyText(): String? = runCatching {
    response()?.errorBody()?.let { body ->
        body.source().peek().asResponseBody(body.contentType()).string()
    }
}.getOrNull()

fun Response<*>.parseApiError(fallback: String): String =
    ApiClientFactory.parseApiError(errorBody()?.string(), code(), fallback)
