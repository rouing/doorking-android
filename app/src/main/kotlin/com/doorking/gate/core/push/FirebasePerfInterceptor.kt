package com.doorking.gate.core.push

import android.content.Context
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.telemetry.TelemetrySanitizer
import com.google.firebase.perf.metrics.HttpMetric
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Privacy-preserving OkHttp interceptor for opt-in Firebase Performance Monitoring.
 *
 * - Zero overhead when diagnostics opt-in is disabled (default).
 * - Skips long-lived Server-Sent Events (`/events`) and live camera (`/cameras/live/...`) streams.
 * - Sanitizes each allowed-origin API URL once via [TelemetrySanitizer.sanitizeApiUrl] before
 *   creating the [HttpMetric].
 */
class FirebasePerfInterceptor internal constructor(
    private val appContext: Context?,
    private val allowedApiOriginProvider: () -> String? = { null },
    private val isOptedIn: () -> Boolean = FirebaseHelper::isDiagnosticsOptedIn,
    private val metricFactory: (sanitizedUrl: String, method: String) -> HttpMetric? = { url, method ->
        appContext?.let { FirebaseHelper.newHttpMetric(it, url, method) }
    }
) : Interceptor {

    constructor(
        appContext: Context,
        allowedApiOriginProvider: () -> String? = { null }
    ) : this(
        appContext = appContext,
        allowedApiOriginProvider = allowedApiOriginProvider,
        isOptedIn = FirebaseHelper::isDiagnosticsOptedIn,
        metricFactory = { url, method -> FirebaseHelper.newHttpMetric(appContext, url, method) }
    )

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!isOptedIn() || TelemetrySanitizer.shouldSkipPerfPath(request.url.encodedPath)) {
            return chain.proceed(request)
        }
        val sanitized = TelemetrySanitizer.sanitizeApiUrl(request.url.toString(), allowedApiOriginProvider())
            ?: return chain.proceed(request)
        val metric = metricFactory(sanitized, request.method)
            ?: return chain.proceed(request)

        runCatchingNonFatal {
            val reqBytes = request.body?.contentLength() ?: -1L
            if (reqBytes >= 0L) metric.setRequestPayloadSize(reqBytes)
            metric.start()
        }

        return try {
            val response = chain.proceed(request)
            runCatchingNonFatal {
                metric.setHttpResponseCode(response.code)
                response.body?.contentType()?.toString()?.let { metric.setResponseContentType(it) }
                val resBytes = response.body?.contentLength() ?: -1L
                if (resBytes >= 0L) metric.setResponsePayloadSize(resBytes)
            }
            response
        } finally {
            runCatchingNonFatal { metric.stop() }
        }
    }
}
