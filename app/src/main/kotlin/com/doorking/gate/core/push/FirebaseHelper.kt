package com.doorking.gate.core.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.doorking.gate.BuildConfig
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.RegisterFcmRequest
import com.doorking.gate.core.network.UnregisterFcmRequest
import com.doorking.gate.core.telemetry.TelemetrySanitizer
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.perf.FirebasePerformance
import com.google.firebase.perf.metrics.HttpMetric
import com.google.firebase.perf.metrics.Trace
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Safe Firebase Cloud Messaging & Crashlytics helper.
 *
 * Guards every Firebase SDK call with `FirebaseApp.getApps(context).isNotEmpty()` so local unit tests
 * and open-source builds without `google-services.json` degrade cleanly without crashing.
 */
object FirebaseHelper {

    const val CHANNEL_ID = "doorking_alerts"
    private const val TAG = "FirebaseHelper"

    @Volatile
    private var crashlyticsOptedIn: Boolean = false

    fun isDiagnosticsOptedIn(): Boolean = crashlyticsOptedIn

    /**
     * Synchronously primes the in-memory opt-in flag during [com.doorking.gate.DoorkingApp.onCreate]
     * from Firebase Performance's persisted SDK state so cold-start and background traces aren't
     * dropped before encrypted DataStore finishes loading.
     *
     * Remains strictly opt-in because `AndroidManifest.xml` defaults
     * `firebase_performance_collection_enabled` to `false`; this only returns `true` if the user
     * previously opted in via [setCrashlyticsOptIn]. Encrypted DataStore still reconciles the
     * authoritative setting immediately afterward.
     */
    fun primeOptInFromSdk(context: Context) {
        if (BuildConfig.DEBUG || !isAvailable(context)) {
            crashlyticsOptedIn = false
            return
        }
        val enabled = runCatchingNonFatal {
            FirebasePerformance.getInstance().isPerformanceCollectionEnabled
        }.getOrDefault(false)
        crashlyticsOptedIn = enabled
    }

    fun isAvailable(context: Context): Boolean = runCatchingNonFatal {
        FirebaseApp.getApps(context.applicationContext).isNotEmpty()
    }.getOrDefault(false)

    fun ensureNotificationChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Gate Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "DoorKing gate alerts, security notices, and resident portal updates"
        }
        manager.createNotificationChannel(channel)
    }

    suspend fun enablePushAutoInit(context: Context) {
        withContext(Dispatchers.IO) {
            if (!isAvailable(context)) return@withContext
            runCatchingNonFatal {
                FirebaseMessaging.getInstance().isAutoInitEnabled = true
            }.onFailure { err ->
                Log.d(TAG, "FCM auto-init enable skipped: ${err.message}")
            }
        }
    }

    suspend fun setCrashlyticsOptIn(context: Context, enabled: Boolean, clearDataWhenDisabled: Boolean = true) {
        val effective = enabled && !BuildConfig.DEBUG
        crashlyticsOptedIn = effective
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
     * Filters analytics event names and parameters against a strict non-PII allowlist so usernames,
     * emails, gate phone numbers, unit codes, and tokens can never be logged.
     */
    fun sanitizeAnalyticsParams(eventName: String, params: Map<String, String>): Map<String, String>? {
        if (eventName !in ALLOWED_ANALYTICS_EVENTS) return null
        val safe = LinkedHashMap<String, String>()
        for ((k, v) in params) {
            if (k !in ALLOWED_ANALYTICS_PARAM_KEYS) continue
            val clean = sanitizeTraceToken(v)
            if (clean.isNotEmpty()) safe[k] = clean
        }
        return safe
    }

    fun logProductEvent(context: Context, eventName: String, params: Map<String, String> = emptyMap()) {
        if (!crashlyticsOptedIn || !isAvailable(context)) return
        val safe = sanitizeAnalyticsParams(eventName, params) ?: return
        runCatchingNonFatal {
            val bundle = Bundle().apply {
                safe.forEach { (k, v) -> putString(k, v) }
            }
            FirebaseAnalytics.getInstance(context.applicationContext).logEvent(eventName, bundle)
        }
    }

    private val ALLOWED_ANALYTICS_EVENTS = setOf(
        "auth_sign_in",
        "gate_buzz",
        "watch_sync",
        "onboarding_step",
        "diagnostics_test"
    )
    private val ALLOWED_ANALYTICS_PARAM_KEYS = setOf(
        "method",
        "surface",
        "result",
        "trigger",
        "step",
        "outcome"
    )
    private const val MAX_DELIVERY_LAG_MS = 86_400_000L
    private const val MAX_FUTURE_CLOCK_SKEW_MS = 60_000L

    /**
     * Normalizes custom trace names, attribute keys/values, and metric names via
     * [TelemetrySanitizer.sanitizeTraceToken].
     */
    fun sanitizeTraceToken(raw: String): String = TelemetrySanitizer.sanitizeTraceToken(raw)

    /**
     * Computes FCM delivery lag in milliseconds from an epoch-ms `sentAt` data field.
     * Clamps minor future clock skew (<= 60s) to `0` and upper-bounds at 24h (`86_400_000L`).
     * Returns `null` when missing, non-numeric, non-positive, or more than 60s in the future.
     */
    fun computeDeliveryLagMs(sentAtRaw: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        if (sentAtRaw.isNullOrBlank()) return null
        val sentAt = sentAtRaw.trim().toLongOrNull() ?: return null
        if (sentAt <= 0L) return null
        val delta = nowMs - sentAt
        if (delta < -MAX_FUTURE_CLOCK_SKEW_MS) return null
        return delta.coerceIn(0L, MAX_DELIVERY_LAG_MS)
    }

    /**
     * Starts an opt-in Firebase Performance custom trace when diagnostics are enabled and Firebase
     * is initialized. Returns `null` immediately with zero overhead otherwise.
     */
    fun startTrace(context: Context, name: String): PerfTraceHandle? {
        if (!crashlyticsOptedIn || !isAvailable(context)) return null
        val safeName = sanitizeTraceToken(name)
        if (safeName.isEmpty()) return null
        return runCatchingNonFatal {
            val trace = FirebasePerformance.getInstance().newTrace(safeName)
            trace.start()
            PerfTraceHandle(trace)
        }.getOrNull()
    }

    fun newHttpMetric(context: Context, sanitizedUrl: String, method: String): HttpMetric? {
        if (!crashlyticsOptedIn || !isAvailable(context)) return null
        if (!sanitizedUrl.startsWith("${TelemetrySanitizer.SYNTHETIC_ORIGIN}/")) return null
        return runCatchingNonFatal {
            FirebasePerformance.getInstance().newHttpMetric(sanitizedUrl, method.uppercase(Locale.ROOT))
        }.getOrNull()
    }

    internal fun scrubThrowable(throwable: Throwable): Throwable = TelemetrySanitizer.scrubThrowable(throwable)

    fun recordNonFatal(context: Context, throwable: Throwable) {
        if (!crashlyticsOptedIn || !isAvailable(context)) return
        runCatchingNonFatal {
            FirebaseCrashlytics.getInstance().recordException(scrubThrowable(throwable))
        }
    }

    /**
     * Returns true when Firebase Crashlytics has an unsent crash report held on disk (which occurs
     * when automatic crash collection is disabled). Always returns false if Firebase is unavailable
     * or automatic collection is already enabled.
     */
    suspend fun hasUnsentCrashlyticsReports(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable(context) || BuildConfig.DEBUG) return@withContext false
        runCatchingNonFatal {
            withTimeoutOrNull(3_000L) {
                FirebaseCrashlytics.getInstance().checkForUnsentReports().await()
            } ?: false
        }.getOrDefault(false)
    }

    /**
     * One-time opt-in upload of held Crashlytics crash reports even while automatic data collection
     * remains disabled.
     */
    fun sendUnsentCrashlyticsReports(context: Context): Boolean {
        if (!isAvailable(context) || BuildConfig.DEBUG) return false
        return runCatchingNonFatal {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setCustomKey("app_version", BuildConfig.VERSION_NAME)
            crashlytics.setCustomKey("version_code", BuildConfig.VERSION_CODE)
            crashlytics.sendUnsentReports()
            true
        }.getOrDefault(false)
    }

    /** Deletes any held Crashlytics crash reports without uploading them. */
    fun deleteUnsentCrashlyticsReports(context: Context) {
        if (!isAvailable(context)) return
        runCatchingNonFatal {
            FirebaseCrashlytics.getInstance().deleteUnsentReports()
        }
    }

    /**
     * Records a benign test non-fatal diagnostic in Crashlytics (plus a lightweight Performance trace)
     * when the user has opted into diagnostics, returning true if dispatched.
     */
    fun sendTestDiagnostic(context: Context): Boolean {
        if (!crashlyticsOptedIn || !isAvailable(context)) return false
        return runCatchingNonFatal {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.log("Manual diagnostics test triggered from Account Settings")
            crashlytics.recordException(IllegalStateException("DoorKing diagnostics test (non-fatal)"))
            crashlytics.sendUnsentReports()
            val trace = FirebasePerformance.getInstance().newTrace("doorking_diagnostics_test")
            trace.start()
            trace.stop()
            FirebaseAnalytics.getInstance(context.applicationContext).logEvent("diagnostics_test", null)
            true
        }.getOrDefault(false)
    }

    fun hasNotificationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun defaultDeviceLabel(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" }.take(60)

    suspend fun fetchFcmToken(context: Context): String? {
        if (!isAvailable(context)) return null
        return runCatchingNonFatal {
            suspendCancellableCoroutine<String?> { cont ->
                FirebaseMessaging.getInstance().token
                    .addOnSuccessListener { token ->
                        if (cont.isActive) cont.resume(token?.takeIf { it.isNotBlank() })
                    }
                    .addOnFailureListener { err ->
                        Log.d(TAG, "FCM token fetch failed: ${err.message}")
                        if (cont.isActive) cont.resume(null)
                    }
            }
        }.getOrNull()
    }

    /**
     * Registers this device's FCM token with the server when signed in and opted in to push
     * notifications (no-op if not opted in, signed out, missing permission, or Firebase unavailable).
     */
    suspend fun registerCurrentDevice(
        context: Context,
        api: DoorkingApi,
        sessionStorage: SessionStorage,
        requirePermission: Boolean = true
    ): Boolean {
        if (!isAvailable(context)) return false
        val stored = sessionStorage.awaitLoaded()
        if (!stored.pushOptIn) return false
        if (requirePermission && !hasNotificationPermission(context)) return false
        if (stored.sessionToken.isNullOrBlank()) return false
        enablePushAutoInit(context)
        val fcmToken = fetchFcmToken(context) ?: return false
        val label = defaultDeviceLabel()
        return runCatchingNonFatal {
            val reply = api.registerFcmToken(RegisterFcmRequest(token = fcmToken, label = label))
            val registeredId = reply.tokens.firstOrNull { it.label == label }?.id
                ?: reply.tokens.firstOrNull()?.id
            if (registeredId != null) {
                sessionStorage.setFcmTokenId(registeredId)
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Best-effort unregister on sign-out before the server bearer token is revoked.
     * Avoids calling `fetchFcmToken()` unless the user opted in or FCM auto-init was enabled,
     * then deletes the local token and disables auto-init.
     */
    suspend fun unregisterCurrentDevice(context: Context, api: DoorkingApi, sessionStorage: SessionStorage? = null) {
        if (!isAvailable(context)) return
        val stored = sessionStorage?.awaitLoaded()
        val optedIn = stored?.pushOptIn == true
        val autoInitEnabled = withContext(Dispatchers.IO) {
            runCatchingNonFatal {
                FirebaseMessaging.getInstance().isAutoInitEnabled
            }.getOrDefault(false)
        }
        if (!optedIn && !autoInitEnabled) return

        val fcmToken = fetchFcmToken(context)
        if (!fcmToken.isNullOrBlank()) {
            runCatchingNonFatal {
                api.unregisterFcmToken(UnregisterFcmRequest(token = fcmToken))
            }
        } else {
            val savedId = stored?.fcmTokenId?.takeIf { it.isNotBlank() }
            if (savedId != null) {
                runCatchingNonFatal {
                    api.unregisterFcmToken(UnregisterFcmRequest(id = savedId))
                }
            }
        }
        sessionStorage?.setFcmTokenId(null)
        deleteFcmTokenAndDisableAutoInit(context)
    }

    /**
     * Opts this device out of push notifications, disables FCM auto-init, and deletes the local
     * FCM token on [Dispatchers.IO].
     */
    suspend fun disablePushOptIn(context: Context, sessionStorage: SessionStorage) {
        sessionStorage.setPushOptIn(false)
        sessionStorage.setFcmTokenId(null)
        deleteFcmTokenAndDisableAutoInit(context)
    }

    private suspend fun deleteFcmTokenAndDisableAutoInit(context: Context) {
        if (!isAvailable(context)) return
        withContext(Dispatchers.IO) {
            runCatchingNonFatal {
                val messaging = FirebaseMessaging.getInstance()
                messaging.isAutoInitEnabled = false
                withTimeoutOrNull(5_000L) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        messaging.deleteToken().addOnCompleteListener {
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                }
            }.onFailure { err ->
                Log.d(TAG, "FCM token delete skipped: ${err.message}")
            }
        }
    }
}

/**
 * Thread-safe, zero-PII wrapper around Firebase Performance [Trace] with idempotent [stop].
 */
class PerfTraceHandle internal constructor(private val trace: Trace) {
    private val stopped = AtomicBoolean(false)

    fun putAttribute(key: String, value: String) {
        if (stopped.get()) return
        val safeKey = FirebaseHelper.sanitizeTraceToken(key)
        val safeValue = FirebaseHelper.sanitizeTraceToken(value)
        if (safeKey.isEmpty() || safeValue.isEmpty()) return
        runCatchingNonFatal { trace.putAttribute(safeKey, safeValue) }
    }

    fun putMetric(name: String, value: Long) {
        if (stopped.get()) return
        val safeName = FirebaseHelper.sanitizeTraceToken(name)
        if (safeName.isEmpty()) return
        runCatchingNonFatal { trace.putMetric(safeName, value) }
    }

    fun incrementMetric(name: String, by: Long = 1L) {
        if (stopped.get()) return
        val safeName = FirebaseHelper.sanitizeTraceToken(name)
        if (safeName.isEmpty()) return
        runCatchingNonFatal { trace.incrementMetric(safeName, by) }
    }

    fun stop() {
        if (stopped.compareAndSet(false, true)) {
            runCatchingNonFatal { trace.stop() }
        }
    }
}
