package com.doorking.gate.core.push

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.doorking.gate.DoorkingApp
import com.doorking.gate.MainActivity
import com.doorking.gate.R
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.tile.GateRelayTileManager
import com.doorking.gate.widget.GateQuickWidget
import com.doorking.gate.widget.GateWidgetUpdater
import com.doorking.gate.widget.RelaySingleWidget
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Uploads rotated FCM tokens asynchronously with a connected-network constraint so
 * [DoorkingFirebaseMessagingService.onNewToken] never blocks an IPC thread.
 */
class FcmTokenSyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? DoorkingApp ?: return Result.failure()
        if (app.startupCrash != null) return Result.failure()
        val stored = app.container.sessionStorage.awaitLoaded()
        if (!stored.pushOptIn || stored.sessionToken.isNullOrBlank()) {
            return Result.success()
        }
        if (!FirebaseHelper.hasNotificationPermission(applicationContext)) {
            return Result.success()
        }
        val registered = FirebaseHelper.registerCurrentDevice(
            context = applicationContext,
            api = app.container.api,
            sessionStorage = app.container.sessionStorage
        )
        return when {
            registered -> Result.success()
            runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
            else -> Result.failure()
        }
    }

    companion object {
        private const val WORK_NAME = "doorking_fcm_token_sync"
        private const val MAX_RETRY_ATTEMPTS = 3

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<FcmTokenSyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}

/**
 * Receives Firebase Cloud Messaging push alerts and token rotations for `com.doorking.gate`.
 */
class DoorkingFirebaseMessagingService : FirebaseMessagingService() {

    private fun isPushAuthorized(app: DoorkingApp): Boolean = runCatchingNonFatal {
        runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(5_000L) {
                val stored = app.container.sessionStorage.awaitLoaded()
                stored.pushOptIn && !stored.sessionToken.isNullOrBlank()
            } ?: false
        }
    }.getOrDefault(false)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val app = application as? DoorkingApp ?: return
        if (app.startupCrash != null) return
        FcmTokenSyncWorker.enqueue(applicationContext)
    }

    @SuppressLint("MissingPermission")
    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)

        if (message.data["type"] == "gate_sync") {
            val perfTrace = FirebaseHelper.startTrace(applicationContext, "fcm_gate_sync")?.apply {
                val reason = message.data["reason"].orEmpty().ifBlank { "unknown" }
                putAttribute("reason", reason)
                FirebaseHelper.computeDeliveryLagMs(message.data["sentAt"])?.let { lagMs ->
                    putMetric("delivery_lag_ms", lagMs)
                }
            }
            try {
                val gatePhone = message.data["gatePhone"].orEmpty().filter(Char::isDigit)
                val app = application as? DoorkingApp
                if (app != null && app.startupCrash == null) {
                    try {
                        runBlocking(Dispatchers.IO) {
                            withTimeoutOrNull(5_000L) {
                                val stored = app.container.sessionStorage.awaitLoaded()
                                if (!stored.pushOptIn || stored.sessionToken.isNullOrBlank()) return@withTimeoutOrNull
                                app.container.gateSyncEvents.tryEmit(gatePhone)
                                val glanceManager = GlanceAppWidgetManager(this@DoorkingFirebaseMessagingService)
                                val hasQuickWidget = com.doorking.gate.core.coroutines.runCatchingNonFatal {
                                    glanceManager.getGlanceIds(GateQuickWidget::class.java).isNotEmpty()
                                }.onFailure { err ->
                                    android.util.Log.w("DoorkingFcm", "Quick widget lookup failed", err)
                                }.getOrDefault(false)
                                val hasSingleWidget = if (hasQuickWidget) {
                                    false
                                } else {
                                    com.doorking.gate.core.coroutines.runCatchingNonFatal {
                                        glanceManager.getGlanceIds(RelaySingleWidget::class.java).isNotEmpty()
                                    }.onFailure { err ->
                                        android.util.Log.w("DoorkingFcm", "Single widget lookup failed", err)
                                    }.getOrDefault(false)
                                }
                                val hasTileSlots = if (hasQuickWidget || hasSingleWidget) {
                                    true
                                } else {
                                    GateRelayTileManager.loadSlots(this@DoorkingFirebaseMessagingService).isNotEmpty()
                                }
                                if (hasQuickWidget || hasSingleWidget || hasTileSlots) {
                                    GateWidgetUpdater.enqueueSync(
                                        applicationContext,
                                        ExistingWorkPolicy.APPEND_OR_REPLACE
                                    )
                                }
                            }
                        }
                    } catch (err: Throwable) {
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        val apiUnavailable = err is com.google.android.gms.common.api.ApiException &&
                            err.statusCode == com.google.android.gms.common.ConnectionResult.API_UNAVAILABLE
                        if (!apiUnavailable) {
                            android.util.Log.w("DoorkingFcm", "Failed to process gate_sync message", err)
                        }
                    }
                }
            } finally {
                perfTrace?.stop()
            }
            return
        }

        if (message.data["type"] == "passkey_approval") {
            val requestId = message.data["requestId"].orEmpty()
            if (!PASSKEY_APPROVAL_ID_RE.matches(requestId)) return
            val app = application as? DoorkingApp ?: return
            if (app.startupCrash != null) return
            if (!isPushAuthorized(app)) return
            val deviceLabel = message.data["deviceLabel"].orEmpty().ifBlank { "Another device" }
            app.container.passkeyApprovalRequests.tryEmit(requestId)
            if (!FirebaseHelper.hasNotificationPermission(this)) return
            FirebaseHelper.ensureNotificationChannel(this)

            val tag = "passkey-approval-$requestId"
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_PASSKEY_APPROVAL_REQUEST_ID, requestId)
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                tag.hashCode(),
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = "Approve new passkey?"
            val body = "$deviceLabel wants to add a passkey. Tap to verify."
            val notification = NotificationCompat.Builder(this, FirebaseHelper.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_widget_gate)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            NotificationManagerCompat.from(this).notify(tag, tag.hashCode(), notification)
            return
        }

        val app = application as? DoorkingApp ?: return
        if (app.startupCrash != null) return
        if (!isPushAuthorized(app)) return
        if (!FirebaseHelper.hasNotificationPermission(this)) return
        FirebaseHelper.ensureNotificationChannel(this)

        val title = message.notification?.title
            ?: message.data["title"]
            ?: getString(R.string.app_name)
        val body = message.notification?.body
            ?: message.data["body"]
            ?: return
        val tag = message.data["tag"].orEmpty().ifBlank { "doorking-alert" }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            tag.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, FirebaseHelper.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_gate)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(this).notify(tag, tag.hashCode(), notification)
    }

    companion object {
        const val EXTRA_PASSKEY_APPROVAL_REQUEST_ID = "passkey_approval_request_id"
        private val PASSKEY_APPROVAL_ID_RE = Regex("^[A-Za-z0-9_-]{8,128}$")
    }
}
