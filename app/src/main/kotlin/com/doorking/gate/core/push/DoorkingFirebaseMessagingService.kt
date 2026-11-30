package com.doorking.gate.core.push

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.ExistingWorkPolicy
import com.doorking.gate.DoorkingApp
import com.doorking.gate.MainActivity
import com.doorking.gate.R
import com.doorking.gate.core.network.RegisterFcmRequest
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
 * Receives Firebase Cloud Messaging push alerts and token rotations for `com.doorking.gate`.
 */
class DoorkingFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val app = application as? DoorkingApp ?: return
        if (app.startupCrash != null) return
        runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(10_000L) {
                    val stored = app.container.sessionStorage.awaitLoaded()
                    if (!stored.pushOptIn) return@withTimeoutOrNull
                    if (stored.sessionToken.isNullOrBlank()) return@withTimeoutOrNull
                    if (!FirebaseHelper.hasNotificationPermission(this@DoorkingFirebaseMessagingService)) {
                        return@withTimeoutOrNull
                    }
                    val label = FirebaseHelper.defaultDeviceLabel()
                    val res = app.container.api.registerFcmToken(
                        RegisterFcmRequest(token = token, label = label),
                    )
                    if (res.isSuccessful) {
                        val registeredId = res.body()?.tokens?.firstOrNull { it.label == label }?.id
                            ?: res.body()?.tokens?.firstOrNull()?.id
                        if (registeredId != null) {
                            app.container.sessionStorage.setFcmTokenId(registeredId)
                        }
                    }
                }
            }
        }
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
                    runCatching {
                        runBlocking(Dispatchers.IO) {
                            withTimeoutOrNull(5_000L) {
                                val stored = app.container.sessionStorage.awaitLoaded()
                                if (!stored.pushOptIn || stored.sessionToken.isNullOrBlank()) return@withTimeoutOrNull
                                app.container.gateSyncEvents.tryEmit(gatePhone)
                                val glanceManager = GlanceAppWidgetManager(this@DoorkingFirebaseMessagingService)
                                val hasQuickWidget = runCatching {
                                    glanceManager.getGlanceIds(GateQuickWidget::class.java).isNotEmpty()
                                }.getOrDefault(false)
                                val hasSingleWidget = if (hasQuickWidget) {
                                    false
                                } else {
                                    runCatching {
                                        glanceManager.getGlanceIds(RelaySingleWidget::class.java).isNotEmpty()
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
                                        ExistingWorkPolicy.APPEND_OR_REPLACE,
                                    )
                                }
                            }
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
            val authorized = runCatching {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(5_000L) {
                        val stored = app.container.sessionStorage.awaitLoaded()
                        stored.pushOptIn && !stored.sessionToken.isNullOrBlank()
                    } ?: false
                }
            }.getOrDefault(false)
            if (!authorized) return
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
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = "Approve new passkey?"
            val body = "$deviceLabel wants to add a passkey. Tap to verify."
            val notification = NotificationCompat.Builder(this, FirebaseHelper.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_widget_gate)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            NotificationManagerCompat.from(this).notify(tag, tag.hashCode(), notification)
            return
        }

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
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(this, FirebaseHelper.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_gate)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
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
