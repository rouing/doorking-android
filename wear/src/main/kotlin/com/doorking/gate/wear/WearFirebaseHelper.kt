package com.doorking.gate.wear

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.telemetry.TelemetrySanitizer
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.perf.FirebasePerformance
import com.google.firebase.perf.metrics.HttpMetric
import com.google.firebase.perf.metrics.Trace
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Strictly opt-in Firebase Crashlytics, Performance Monitoring, and ad-free Analytics helper for
 * Wear OS (`:wear`).
 *
 * Defaults to OFF, stays disabled in debug builds, and guards every Firebase SDK call with
 * `FirebaseApp.getApps(context.applicationContext).isNotEmpty()` so unit tests and open-source
 * builds without `google-services.json` degrade cleanly.
 */
object WearFirebaseHelper {

    private const val TAG = "WearFirebaseHelper"

    private val ALLOWED_ANALYTICS_EVENTS = setOf("gate_buzz")
    private val ALLOWED_ANALYTICS_PARAM_KEYS = setOf("surface", "result")

    @Volatile
    private var diagnosticsOptedIn: Boolean = false

    fun isDiagnosticsOptedIn(): Boolean = diagnosticsOptedIn

    fun isAvailable(context: Context): Boolean = runCatchingNonFatal {
        FirebaseApp.getApps(context.applicationContext).isNotEmpty()
    }.getOrDefault(false)

    /**
     * Synchronously primes the in-memory opt-in flag during [WearDoorkingApp.onCreate] from
     * Firebase Performance's persisted SDK state so cold-start traces aren't dropped before
     * encrypted DataStore finishes loading. Manifest defaults are `false`, so this only returns
     * `true` if previously opted in via phone sync.
     */
    fun primeOptInFromSdk(context: Context) {
        if (BuildConfig.DEBUG || !isAvailable(context)) {
            diagnosticsOptedIn = false
            return
        }
        val enabled = runCatchingNonFatal {
            FirebasePerformance.getInstance().isPerformanceCollectionEnabled
        }.getOrDefault(false)
        diagnosticsOptedIn = enabled
    }

    suspend fun setDiagnosticsOptIn(context: Context, enabled: Boolean, clearDataWhenDisabled: Boolean = true) {
        val effective = enabled && !BuildConfig.DEBUG
        diagnosticsOptedIn = effective
        withContext(Dispatchers.IO) {
            if (!isAvailable(context)) return@withContext
            runCatchingNonFatal {
                val crashlytics = FirebaseCrashlytics.getInstance()
                crashlytics.isCrashlyticsCollectionEnabled = effective
                if (effective) {
                    crashlytics.setCustomKey("app_version", BuildConfig.VERSION_NAME)
                    crashlytics.setCustomKey("version_code", BuildConfig.VERSION_CODE)
                    crashlytics.sendUnsentReports()
                } else if (clearDataWhenDisabled) {
                    crashlytics.deleteUnsentReports()
                }
            }.onFailure { err ->
                Log.d(TAG, "Crashlytics opt-in update skipped: ${err.message}")
            }
            runCatchingNonFatal {
                FirebasePerformance.getInstance().isPerformanceCollectionEnabled = effective
            }.onFailure { err ->
                Log.d(TAG, "Performance opt-in update skipped: ${err.message}")
            }
            runCatchingNonFatal {
                val analytics = FirebaseAnalytics.getInstance(context.applicationContext)
                analytics.setConsent(
                    mapOf(
                        FirebaseAnalytics.ConsentType.AD_STORAGE to FirebaseAnalytics.ConsentStatus.DENIED,
                        FirebaseAnalytics.ConsentType.AD_USER_DATA to FirebaseAnalytics.ConsentStatus.DENIED,
                        FirebaseAnalytics.ConsentType.AD_PERSONALIZATION to FirebaseAnalytics.ConsentStatus.DENIED,
                        FirebaseAnalytics.ConsentType.ANALYTICS_STORAGE to if (effective) {
                            FirebaseAnalytics.ConsentStatus.GRANTED
                        } else {
                            FirebaseAnalytics.ConsentStatus.DENIED
                        }
                    )
                )
                analytics.setAnalyticsCollectionEnabled(effective)
                if (!effective && clearDataWhenDisabled) {
                    analytics.resetAnalyticsData()
                }
            }.onFailure { err ->
                Log.d(TAG, "Analytics opt-in update skipped: ${err.message}")
            }
        }
    }

    /**
     * Normalizes trace names, attribute keys/values, metric names, and analytics token values via
     * [TelemetrySanitizer.sanitizeTraceToken].
     */
    fun sanitizeToken(raw: String): String = TelemetrySanitizer.sanitizeTraceToken(raw)

    /**
     * Scrubs gate phone numbers, resident directory codes, snapshot minutes/filenames, resource IDs,
     * and query/fragment strings onto [TelemetrySanitizer.SYNTHETIC_ORIGIN]. Returns `null` for
     * non-API or disallowed-origin URLs.
     */
    fun sanitizeUrl(rawUrl: String, allowedApiOrigin: String? = null): String? =
        TelemetrySanitizer.sanitizeApiUrl(rawUrl, allowedApiOrigin)

    /**
     * Filters analytics event names and parameters against a strict non-PII allowlist so usernames,
     * gate phone numbers, unit codes, and tokens can never be logged.
     */
    fun sanitizeAnalyticsParams(eventName: String, params: Map<String, String>): Map<String, String>? {
        if (eventName !in ALLOWED_ANALYTICS_EVENTS) return null
        val safe = LinkedHashMap<String, String>()
        for ((k, v) in params) {
            if (k !in ALLOWED_ANALYTICS_PARAM_KEYS) continue
            val clean = sanitizeToken(v)
            if (clean.isNotEmpty()) safe[k] = clean
        }
        return safe
    }

    fun startTrace(context: Context, name: String): WearPerfTraceHandle? {
        if (!diagnosticsOptedIn || !isAvailable(context)) return null
        val safeName = sanitizeToken(name)
        if (safeName.isEmpty()) return null
        return runCatchingNonFatal {
            val trace = FirebasePerformance.getInstance().newTrace(safeName)
            trace.start()
            WearPerfTraceHandle(trace)
        }.getOrNull()
    }

    fun newHttpMetric(context: Context, rawUrl: String, method: String, allowedApiOrigin: String? = null): HttpMetric? {
        if (!diagnosticsOptedIn || !isAvailable(context)) return null
        val sanitized = sanitizeUrl(rawUrl, allowedApiOrigin) ?: return null
        return runCatchingNonFatal {
            FirebasePerformance.getInstance().newHttpMetric(sanitized, method.uppercase(Locale.ROOT))
        }.getOrNull()
    }

    /**
     * Returns a scrubbed copy of [throwable] via [TelemetrySanitizer.scrubThrowable].
     */
    fun scrubThrowable(throwable: Throwable): Throwable = TelemetrySanitizer.scrubThrowable(throwable)

    fun recordNonFatal(context: Context, throwable: Throwable) {
        if (!diagnosticsOptedIn || !isAvailable(context)) return
        runCatchingNonFatal {
            FirebaseCrashlytics.getInstance().recordException(scrubThrowable(throwable))
        }
    }

    fun logGateBuzz(context: Context, surface: String, result: String) {
        if (!diagnosticsOptedIn || !isAvailable(context)) return
        val safe = sanitizeAnalyticsParams(
            eventName = "gate_buzz",
            params = mapOf("surface" to surface, "result" to result)
        ) ?: return
        runCatchingNonFatal {
            val bundle = Bundle().apply {
                safe.forEach { (k, v) -> putString(k, v) }
            }
            FirebaseAnalytics.getInstance(context.applicationContext).logEvent("gate_buzz", bundle)
        }
    }
}

/**
 * Thread-safe, zero-PII wrapper around Firebase Performance [Trace] with idempotent [stop].
 */
class WearPerfTraceHandle internal constructor(private val trace: Trace) {
    private val stopped = AtomicBoolean(false)

    fun putAttribute(key: String, value: String) {
        if (stopped.get()) return
        val safeKey = WearFirebaseHelper.sanitizeToken(key)
        val safeValue = WearFirebaseHelper.sanitizeToken(value)
        if (safeKey.isEmpty() || safeValue.isEmpty()) return
        runCatchingNonFatal { trace.putAttribute(safeKey, safeValue) }
    }

    fun putMetric(name: String, value: Long) {
        if (stopped.get()) return
        val safeName = WearFirebaseHelper.sanitizeToken(name)
        if (safeName.isEmpty()) return
        runCatchingNonFatal { trace.putMetric(safeName, value) }
    }

    fun stop() {
        if (stopped.compareAndSet(false, true)) {
            runCatchingNonFatal { trace.stop() }
        }
    }
}
