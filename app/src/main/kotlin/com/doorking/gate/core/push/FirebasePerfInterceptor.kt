package com.doorking.gate.core.push

import android.content.Context
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Privacy-preserving OkHttp interceptor for opt-in Firebase Performance Monitoring.
 *
 * - Zero overhead when diagnostics opt-in is disabled (default).
 * - Skips long-lived Server-Sent Events (`/events`) and live camera (`/cameras/live`) streams so
 *   idle/streaming durations never distort request latency charts.
 * - Scrubs gate phone numbers, resident codes, snapshot keys, resource IDs, and query strings via
 *   [FirebaseHelper.sanitizePerfUrl] before starting an [com.google.firebase.perf.metrics.HttpMetric].
 */
class FirebasePerfInterceptor(
    private val appContext: Context,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!FirebaseHelper.isDiagnosticsOptedIn() || shouldSkipPerfPath(request.url.encodedPath)) {
            return chain.proceed(request)
        }
        val metric = FirebaseHelper.newHttpMetric(appContext, request.url.toString(), request.method)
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

    companion object {
        internal fun shouldSkipPerfPath(encodedPath: String): Boolean {
            val normalized = encodedPath.trimEnd('/')
            return normalized.endsWith("/events") || normalized.endsWith("/cameras/live")
        }
    }
}
