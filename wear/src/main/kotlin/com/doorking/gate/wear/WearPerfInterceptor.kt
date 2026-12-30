package com.doorking.gate.wear

import android.content.Context
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.telemetry.TelemetrySanitizer
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Privacy-preserving OkHttp interceptor for opt-in Firebase Performance Monitoring on Wear OS.
 *
 * - Zero overhead when diagnostics opt-in is disabled (default).
 * - Skips long-lived Server-Sent Events (`/events`) and live camera (`/cameras/live`) streams.
 * - Scrubs gate phone numbers, resident codes, snapshot keys, resource IDs, and query strings once
 *   against [allowedApiOriginProvider] before starting an
 *   [com.google.firebase.perf.metrics.HttpMetric].
 */
class WearPerfInterceptor(
    private val appContext: Context,
    private val allowedApiOriginProvider: () -> String? = { null }
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!WearFirebaseHelper.isDiagnosticsOptedIn() ||
            TelemetrySanitizer.shouldSkipPerfPath(request.url.encodedPath)
        ) {
            return chain.proceed(request)
        }
        val metric = WearFirebaseHelper.newHttpMetric(
            context = appContext,
            rawUrl = request.url.toString(),
            method = request.method,
            allowedApiOrigin = allowedApiOriginProvider()
        ) ?: return chain.proceed(request)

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
