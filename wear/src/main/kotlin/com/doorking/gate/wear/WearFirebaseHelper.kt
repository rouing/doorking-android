package com.doorking.gate.wear

import android.content.Context
import android.os.Bundle
import android.util.Log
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
    private val NON_TOKEN_CHAR_REGEX = Regex("[^a-z0-9_]")
    private val MULTI_UNDERSCORE_REGEX = Regex("_+")
    private val GATE_PHONE_REGEX = Regex("(/gates/)(\\d+)")
    private val RESIDENT_CODE_REGEX = Regex("(/residents/)(\\d+)")
    private val SNAPSHOT_PATH_REGEX = Regex("(/snapshots/)(\\d{8}-\\d{4})/([^/]+)")
    private val RESOURCE_ID_REGEX = Regex(
        "(/(?:passkeys|biometric-keys|ai-clients|fcm|push|api-keys|webhooks|schedules|history|pull-archive|suspicious-reports|resident-requests|users)/)([^/]+)",
    )
    private val URL_IN_TEXT_REGEX = Regex("https?://[^\\s\"'<>)]+", RegexOption.IGNORE_CASE)
    private val BEARER_TOKEN_REGEX = Regex("(?i)(Bearer\\s+)[^\\s,;\"']+")
    private val SECRET_KV_REGEX = Regex(
        "(?i)\\b(token|session|password|secret|authorization|cookie|entrycode|pin|code)\\s*([=:])\\s*[^\\s,;&\"']+",
    )
    private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val LONG_HEX_TOKEN_REGEX = Regex("\\b[0-9a-fA-F]{24,}\\b")
    private val PHONE_NUMBER_REGEX = Regex("(?<!\\w)\\+?\\d[\\d\\s().-]{7,18}\\d(?!\\w)")

    @Volatile
    private var diagnosticsOptedIn: Boolean = false

    fun isDiagnosticsOptedIn(): Boolean = diagnosticsOptedIn

    fun isAvailable(context: Context): Boolean = runCatching {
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
        val enabled = runCatching {
            FirebasePerformance.getInstance().isPerformanceCollectionEnabled
        }.getOrDefault(false)
        diagnosticsOptedIn = enabled
    }

    suspend fun setDiagnosticsOptIn(context: Context, enabled: Boolean) {
        val effective = enabled && !BuildConfig.DEBUG
        diagnosticsOptedIn = effective
        withContext(Dispatchers.IO) {
            if (!isAvailable(context)) return@withContext
            runCatching {
                val crashlytics = FirebaseCrashlytics.getInstance()
                crashlytics.isCrashlyticsCollectionEnabled = effective
                if (effective) {
                    crashlytics.setCustomKey("app_version", BuildConfig.VERSION_NAME)
                    crashlytics.setCustomKey("version_code", BuildConfig.VERSION_CODE)
                    crashlytics.sendUnsentReports()
                } else {
                    crashlytics.deleteUnsentReports()
                }
            }.onFailure { err ->
                Log.d(TAG, "Crashlytics opt-in update skipped: ${err.message}")
            }
            runCatching {
                FirebasePerformance.getInstance().isPerformanceCollectionEnabled = effective
            }.onFailure { err ->
                Log.d(TAG, "Performance opt-in update skipped: ${err.message}")
            }
            runCatching {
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
                        },
                    ),
                )
                analytics.setAnalyticsCollectionEnabled(effective)
                if (!effective) {
                    analytics.resetAnalyticsData()
                }
            }.onFailure { err ->
                Log.d(TAG, "Analytics opt-in update skipped: ${err.message}")
            }
        }
    }

    /**
     * Normalizes trace names, attribute keys/values, metric names, and analytics token values to
     * lowercase `[a-z0-9_]` tokens (collapsed underscores, trimmed, max 32 chars).
     */
    fun sanitizeToken(raw: String): String =
        raw.trim()
            .lowercase(Locale.US)
            .replace(NON_TOKEN_CHAR_REGEX, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('_')
            .take(32)
            .trimEnd('_')

    /**
     * Scrubs gate phone numbers, resident directory codes, snapshot minutes/filenames, resource IDs,
     * and query/fragment strings from API URLs before reporting to Firebase Performance.
     */
    fun sanitizeUrl(rawUrl: String): String {
        val noQuery = rawUrl.substringBefore('?').substringBefore('#')
        return noQuery
            .replace(GATE_PHONE_REGEX, "$1:phone")
            .replace(RESIDENT_CODE_REGEX, "$1:code")
            .replace(SNAPSHOT_PATH_REGEX, "$1:minute/:file")
            .replace(RESOURCE_ID_REGEX, "$1:id")
    }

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
        return runCatching {
            val trace = FirebasePerformance.getInstance().newTrace(safeName)
            trace.start()
            WearPerfTraceHandle(trace)
        }.getOrNull()
    }

    fun newHttpMetric(context: Context, rawUrl: String, method: String): HttpMetric? {
        if (!diagnosticsOptedIn || !isAvailable(context)) return null
        val sanitized = sanitizeUrl(rawUrl)
        return runCatching {
            FirebasePerformance.getInstance().newHttpMetric(sanitized, method.uppercase(Locale.US))
        }.getOrNull()
    }

    /**
     * Scrubs URLs, bearer/hex tokens, secret key-value fields, emails, and phone numbers from
     * exception messages before reporting non-fatal diagnostics to Crashlytics.
     */
    fun sanitizeErrorText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val urlsScrubbed = URL_IN_TEXT_REGEX.replace(raw) { match ->
            sanitizeUrl(match.value)
        }
        return urlsScrubbed
            .replace(BEARER_TOKEN_REGEX, "$1:redacted")
            .replace(SECRET_KV_REGEX, "$1$2:redacted")
            .replace(EMAIL_REGEX, ":email")
            .replace(LONG_HEX_TOKEN_REGEX, ":token")
            .replace(PHONE_NUMBER_REGEX, ":phone")
            .trim()
            .take(256)
    }

    /**
     * Returns a scrubbed copy of [throwable] preserving stack trace frames while removing any PII,
     * credentials, or phone numbers from exception messages and causes.
     */
    fun scrubThrowable(throwable: Throwable, depth: Int = 0): Throwable {
        val typeName = throwable::class.java.simpleName.ifBlank { "Throwable" }
        val cleanMsg = sanitizeErrorText(throwable.message)
        val summary = if (cleanMsg.isEmpty()) typeName else "$typeName: $cleanMsg"
        val scrubbedCause = throwable.cause
            ?.takeIf { it !== throwable && depth < 3 }
            ?.let { scrubThrowable(it, depth + 1) }
        return RuntimeException(summary, scrubbedCause).apply {
            stackTrace = throwable.stackTrace
        }
    }

    fun recordNonFatal(context: Context, throwable: Throwable) {
        if (!diagnosticsOptedIn || !isAvailable(context)) return
        runCatching {
            FirebaseCrashlytics.getInstance().recordException(scrubThrowable(throwable))
        }
    }

    fun logGateBuzz(context: Context, surface: String, result: String) {
        if (!diagnosticsOptedIn || !isAvailable(context)) return
        val safe = sanitizeAnalyticsParams(
            eventName = "gate_buzz",
            params = mapOf("surface" to surface, "result" to result),
        ) ?: return
        runCatching {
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
class WearPerfTraceHandle internal constructor(
    private val trace: Trace,
) {
    private val stopped = AtomicBoolean(false)

    fun putAttribute(key: String, value: String) {
        if (stopped.get()) return
        val safeKey = WearFirebaseHelper.sanitizeToken(key)
        val safeValue = WearFirebaseHelper.sanitizeToken(value)
        if (safeKey.isEmpty() || safeValue.isEmpty()) return
        runCatching { trace.putAttribute(safeKey, safeValue) }
    }

    fun putMetric(name: String, value: Long) {
        if (stopped.get()) return
        val safeName = WearFirebaseHelper.sanitizeToken(name)
        if (safeName.isEmpty()) return
        runCatching { trace.putMetric(safeName, value) }
    }

    fun stop() {
        if (stopped.compareAndSet(false, true)) {
            runCatching { trace.stop() }
        }
    }
}
