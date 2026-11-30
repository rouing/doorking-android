package com.doorking.gate.wear

import android.content.Context
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Privacy-preserving OkHttp interceptor for opt-in Firebase Performance Monitoring on Wear OS.
 *
 * - Zero overhead when diagnostics opt-in is disabled (default).
 * - Skips long-lived Server-Sent Events (`/events`) streams so idle stream durations never distort
 *   request latency charts.
 * - Scrubs gate phone numbers, resident codes, snapshot keys, resource IDs, and query strings via
 *   [WearFirebaseHelper.sanitizeUrl] before starting an
 *   [com.google.firebase.perf.metrics.HttpMetric].
 */
class WearPerfInterceptor(
    private val appContext: Context,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!WearFirebaseHelper.isDiagnosticsOptedIn() || request.url.encodedPath.endsWith("/events")) {
            return chain.proceed(request)
        }
        val metric = WearFirebaseHelper.newHttpMetric(appContext, request.url.toString(), request.method)
            ?: return chain.proceed(request)

        runCatching {
            val reqBytes = request.body?.contentLength() ?: -1L
            if (reqBytes >= 0L) metric.setRequestPayloadSize(reqBytes)
            metric.start()
        }

        return try {
            val response = chain.proceed(request)
            runCatching {
                metric.setHttpResponseCode(response.code)
                response.body?.contentType()?.toString()?.let { metric.setResponseContentType(it) }
                val resBytes = response.body?.contentLength() ?: -1L
                if (resBytes >= 0L) metric.setResponsePayloadSize(resBytes)
            }
            response
        } finally {
            runCatching { metric.stop() }
        }
    }
}
