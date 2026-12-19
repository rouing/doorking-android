package com.doorking.gate.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import com.doorking.gate.DoorkingApp
import com.doorking.gate.MainActivity
import com.doorking.gate.R
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.isManualRelayRefreshOnly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Dedicated 1×1 single-relay Buzz Me In home-screen widget.
 * Users can place one widget per relay from the Android widget catalog (via `RelayWidgetConfigActivity`)
 * or pin directly from User Settings (`RelayWidgetPinHelper`).
 */
class RelaySingleWidget : GlanceAppWidget() {

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition
    override val sizeMode: SizeMode = SizeMode.Single

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            val gatePhone = prefs[KEY_GATE_PHONE].orEmpty()
            val relay = prefs[KEY_RELAY] ?: 0
            val relayName = prefs[KEY_RELAY_NAME]?.ifBlank { null } ?: "Open Gate"
            val unitCode = prefs[KEY_UNIT_CODE].orEmpty()
            val status = prefs[KEY_STATUS].orEmpty()
            val busy = prefs[KEY_BUSY] ?: false
            val busySinceMs = prefs[KEY_BUSY_SINCE_MS] ?: 0L
            val opened = prefs[KEY_OPENED] ?: false
            val isError = prefs[KEY_IS_ERROR] ?: false
            val cooldownUntilMs = prefs[KEY_COOLDOWN_UNTIL_MS] ?: 0L
            val nowMs = System.currentTimeMillis()
            GlanceTheme {
                SingleRelayTileContent(
                    gatePhone = gatePhone,
                    relay = relay,
                    relayName = relayName,
                    unitCode = unitCode,
                    status = status,
                    busy = busy,
                    busySinceMs = busySinceMs,
                    opened = opened,
                    isError = isError,
                    cooldownUntilMs = cooldownUntilMs,
                    nowMs = nowMs,
                )
            }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        provideContent {
            GlanceTheme {
                SingleRelayTileContent(
                    gatePhone = "",
                    relay = 0,
                    relayName = "Main Gate",
                    unitCode = "",
                    status = "",
                    busy = false,
                    busySinceMs = 0L,
                    opened = false,
                    isError = false,
                    cooldownUntilMs = 0L,
                    nowMs = 0L,
                    isPreview = true,
                )
            }
        }
    }

    override fun onCompositionError(
        context: Context,
        glanceId: GlanceId,
        appWidgetId: Int,
        throwable: Throwable,
    ) {
        val openIntent = PendingIntent.getActivity(
            context,
            appWidgetId,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val fallback = RemoteViews(context.packageName, android.R.layout.simple_list_item_1).apply {
            setTextViewText(android.R.id.text1, "Tap to open Doorking Gate")
            setOnClickPendingIntent(android.R.id.text1, openIntent)
        }
        AppWidgetManager.getInstance(context).updateAppWidget(appWidgetId, fallback)
    }

    companion object {
        val KEY_GATE_PHONE = stringPreferencesKey("single_gate_phone")
        val KEY_GATE_NAME = stringPreferencesKey("single_gate_name")
        val KEY_RELAY = intPreferencesKey("single_relay")
        val KEY_RELAY_NAME = stringPreferencesKey("single_relay_name")
        val KEY_UNIT_CODE = stringPreferencesKey("single_unit_code")
        val KEY_STATUS = stringPreferencesKey("single_status")
        val KEY_BUSY = booleanPreferencesKey("single_busy")
        val KEY_BUSY_SINCE_MS = longPreferencesKey("busy_since_ms")
        val KEY_IS_ERROR = booleanPreferencesKey("single_is_error")
        val KEY_OPENED = booleanPreferencesKey("single_opened")
        val KEY_COOLDOWN_UNTIL_MS = longPreferencesKey("single_cooldown_until_ms")
        val KEY_COOLDOWN_TICK_MS = longPreferencesKey("single_cooldown_tick_ms")
        val KEY_SYSTEM_FAMILY = stringPreferencesKey("single_system_family")
        val KEY_CONN_TYPE = stringPreferencesKey("single_conn_type")
        val KEY_TAP_TO_ACT_ONLY = booleanPreferencesKey("single_tap_to_act_only")
        internal const val STALE_BUSY_MS = 60_000L

        internal fun isEffectivelyBusy(busy: Boolean, busySinceMs: Long, nowMs: Long): Boolean =
            busy && (busySinceMs <= 0L || (nowMs - busySinceMs) < STALE_BUSY_MS)

        suspend fun configureWidget(
            context: Context,
            appWidgetId: Int,
            gatePhone: String,
            gateName: String,
            relay: Int,
            relayName: String,
            unitCode: String?,
            systemFamily: String = GateSystemFamilies.SERIES30,
            connType: String = GateConnTypes.DEFAULT,
        ) {
            val tapToActOnly = isManualRelayRefreshOnly(systemFamily, connType)
            val manager = GlanceAppWidgetManager(context)
            val glanceId = manager.getGlanceIdBy(appWidgetId)
            updateAppWidgetState(context, glanceId) { prefs ->
                prefs[KEY_GATE_PHONE] = gatePhone
                prefs[KEY_GATE_NAME] = gateName
                prefs[KEY_RELAY] = relay
                prefs[KEY_RELAY_NAME] = relayName
                prefs[KEY_UNIT_CODE] = unitCode.orEmpty()
                prefs[KEY_STATUS] = ""
                prefs[KEY_BUSY] = false
                prefs[KEY_BUSY_SINCE_MS] = 0L
                prefs[KEY_OPENED] = false
                prefs[KEY_IS_ERROR] = false
                prefs[KEY_COOLDOWN_UNTIL_MS] = 0L
                prefs[KEY_COOLDOWN_TICK_MS] = 0L
                prefs[KEY_SYSTEM_FAMILY] = systemFamily
                prefs[KEY_CONN_TYPE] = connType
                prefs[KEY_TAP_TO_ACT_ONLY] = tapToActOnly
            }
            RelaySingleWidget().update(context, glanceId)
        }

        suspend fun syncCooldownForGate(
            context: Context,
            gatePhone: String,
            cooldownUntilMs: Long,
            forceTick: Boolean = false,
            tickNowMs: Long = System.currentTimeMillis(),
            excludeAppWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        ) {
            if (gatePhone.isBlank()) return
            if (cooldownUntilMs > tickNowMs) GateWidgetUpdater.recordCooldownDeadline(context, gatePhone, cooldownUntilMs)
            val widget = RelaySingleWidget()
            val manager = GlanceAppWidgetManager(context)
            val ids = runCatching {
                manager.getGlanceIds(RelaySingleWidget::class.java)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            val normalized = cooldownUntilMs.coerceAtLeast(0L)
            for (glanceId in ids) {
                if (excludeAppWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    val candidateId = runCatching { manager.getAppWidgetId(glanceId) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
                    if (candidateId == excludeAppWidgetId) continue
                }
                runCatching {
                    var updated = false
                    updateAppWidgetState(context, glanceId) { prefs ->
                        if (prefs[KEY_GATE_PHONE] != gatePhone) return@updateAppWidgetState
                        val busy = isEffectivelyBusy(
                            busy = prefs[KEY_BUSY] ?: false,
                            busySinceMs = prefs[KEY_BUSY_SINCE_MS] ?: 0L,
                            nowMs = tickNowMs,
                        )
                        val opened = prefs[KEY_OPENED] ?: false
                        if (busy || opened) return@updateAppWidgetState
                        val currentCooldown = prefs[KEY_COOLDOWN_UNTIL_MS] ?: 0L
                        val shouldWrite = currentCooldown != normalized || (forceTick && normalized > tickNowMs)
                        if (shouldWrite) {
                            prefs[KEY_COOLDOWN_UNTIL_MS] = normalized
                            prefs[KEY_COOLDOWN_TICK_MS] = if (normalized > tickNowMs) tickNowMs else 0L
                            updated = true
                        }
                    }
                    if (updated) {
                        widget.update(context, glanceId)
                    }
                }.onFailure { if (it is CancellationException) throw it }
            }
        }

        /** Marks every 1x1 widget pinned to [gatePhone] as unavailable (gate has no live relays). */
        suspend fun markGateUnavailable(context: Context, gatePhone: String) {
            if (gatePhone.isBlank()) return
            val widget = RelaySingleWidget()
            val ids = runCatching {
                GlanceAppWidgetManager(context).getGlanceIds(RelaySingleWidget::class.java)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            for (glanceId in ids) {
                runCatching {
                    var updated = false
                    updateAppWidgetState(context, glanceId) { prefs ->
                        if (prefs[KEY_GATE_PHONE] != gatePhone) return@updateAppWidgetState
                        if (prefs[KEY_STATUS] == UNAVAILABLE_STATUS && prefs[KEY_IS_ERROR] == true) {
                            return@updateAppWidgetState
                        }
                        prefs[KEY_BUSY] = false
                        prefs[KEY_BUSY_SINCE_MS] = 0L
                        prefs[KEY_OPENED] = false
                        prefs[KEY_STATUS] = UNAVAILABLE_STATUS
                        prefs[KEY_IS_ERROR] = true
                        prefs[KEY_COOLDOWN_UNTIL_MS] = 0L
                        prefs[KEY_COOLDOWN_TICK_MS] = 0L
                        updated = true
                    }
                    if (updated) widget.update(context, glanceId)
                }.onFailure { if (it is CancellationException) throw it }
            }
        }

        internal const val UNAVAILABLE_STATUS = "Unavailable"

        suspend fun clearAll(context: Context) {
            withContext(Dispatchers.IO) {
                RelayWidgetPinHelper.clearPendingPins(context)
            }
            val widget = RelaySingleWidget()
            val ids = runCatching {
                GlanceAppWidgetManager(context).getGlanceIds(RelaySingleWidget::class.java)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            for (glanceId in ids) {
                runCatching {
                    updateAppWidgetState(context, glanceId) { prefs ->
                        prefs.remove(KEY_GATE_PHONE)
                        prefs.remove(KEY_GATE_NAME)
                        prefs.remove(KEY_RELAY)
                        prefs.remove(KEY_RELAY_NAME)
                        prefs.remove(KEY_UNIT_CODE)
                        prefs.remove(KEY_SYSTEM_FAMILY)
                        prefs.remove(KEY_CONN_TYPE)
                        prefs.remove(KEY_TAP_TO_ACT_ONLY)
                        prefs[KEY_BUSY] = false
                        prefs[KEY_BUSY_SINCE_MS] = 0L
                        prefs[KEY_OPENED] = false
                        prefs[KEY_STATUS] = ""
                        prefs[KEY_IS_ERROR] = false
                        prefs[KEY_COOLDOWN_UNTIL_MS] = 0L
                        prefs[KEY_COOLDOWN_TICK_MS] = 0L
                    }
                    widget.update(context, glanceId)
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }
}

internal enum class SingleTileStyle {
    UNCONFIGURED,
    BUSY,
    OPENED,
    COOLDOWN,
    ERROR,
    READY,
}

internal data class SingleTileUiState(
    val style: SingleTileStyle,
    val displayText: String,
    val clickable: Boolean,
)

internal fun resolveSingleTileState(
    isConfigured: Boolean,
    relayName: String,
    status: String,
    busy: Boolean,
    opened: Boolean,
    isError: Boolean,
    cooldownUntilMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    busySinceMs: Long = 0L,
): SingleTileUiState {
    val effectiveBusy = RelaySingleWidget.isEffectivelyBusy(busy, busySinceMs, nowMs)
    return when {
        !isConfigured -> SingleTileUiState(
            style = SingleTileStyle.UNCONFIGURED,
            displayText = "Set up",
            clickable = true,
        )
        effectiveBusy -> SingleTileUiState(
            style = SingleTileStyle.BUSY,
            displayText = status.ifBlank { "Opening…" },
            clickable = false,
        )
        opened -> SingleTileUiState(
            style = SingleTileStyle.OPENED,
            displayText = status.ifBlank { "Opened!" },
            clickable = false,
        )
        isError -> SingleTileUiState(
            style = SingleTileStyle.ERROR,
            displayText = status.ifBlank { "Failed" },
            clickable = true,
        )
        cooldownUntilMs > nowMs -> {
            val remainingSec = ((cooldownUntilMs - nowMs + 999L) / 1_000L).coerceAtLeast(1L)
            SingleTileUiState(
                style = SingleTileStyle.COOLDOWN,
                displayText = "Wait ${remainingSec}s",
                clickable = false,
            )
        }
        else -> SingleTileUiState(
            style = SingleTileStyle.READY,
            displayText = if (busy && !effectiveBusy) relayName else status.ifBlank { relayName },
            clickable = true,
        )
    }
}

@Composable
private fun SingleRelayTileContent(
    gatePhone: String,
    relay: Int,
    relayName: String,
    unitCode: String,
    status: String,
    busy: Boolean,
    busySinceMs: Long = 0L,
    opened: Boolean,
    isError: Boolean,
    cooldownUntilMs: Long,
    nowMs: Long,
    isPreview: Boolean = false,
) {
    val isConfigured = isPreview || gatePhone.isNotBlank()
    val tileState = resolveSingleTileState(
        isConfigured = isConfigured,
        relayName = relayName,
        status = status,
        busy = busy,
        opened = opened,
        isError = isError,
        cooldownUntilMs = cooldownUntilMs,
        nowMs = nowMs,
        busySinceMs = busySinceMs,
    )
    val bg = when (tileState.style) {
        SingleTileStyle.BUSY -> GlanceTheme.colors.tertiaryContainer
        SingleTileStyle.OPENED -> GlanceTheme.colors.secondaryContainer
        SingleTileStyle.COOLDOWN -> GlanceTheme.colors.surfaceVariant
        SingleTileStyle.ERROR -> GlanceTheme.colors.errorContainer
        SingleTileStyle.READY -> GlanceTheme.colors.primaryContainer
        SingleTileStyle.UNCONFIGURED -> GlanceTheme.colors.surfaceVariant
    }
    val fg = when (tileState.style) {
        SingleTileStyle.BUSY -> GlanceTheme.colors.onTertiaryContainer
        SingleTileStyle.OPENED -> GlanceTheme.colors.onSecondaryContainer
        SingleTileStyle.COOLDOWN -> GlanceTheme.colors.onSurfaceVariant
        SingleTileStyle.ERROR -> GlanceTheme.colors.onErrorContainer
        SingleTileStyle.READY -> GlanceTheme.colors.onPrimaryContainer
        SingleTileStyle.UNCONFIGURED -> GlanceTheme.colors.onSurfaceVariant
    }
    val contentDescription = when (tileState.style) {
        SingleTileStyle.UNCONFIGURED -> "Set up Doorking Gate"
        SingleTileStyle.BUSY -> "Opening $relayName"
        SingleTileStyle.OPENED -> "$relayName opened"
        SingleTileStyle.COOLDOWN -> tileState.displayText
        SingleTileStyle.ERROR -> tileState.displayText
        SingleTileStyle.READY -> "Open $relayName"
    }
    val clickAction = when {
        !tileState.clickable -> null
        !isPreview && gatePhone.isNotBlank() -> actionRunCallback<BuzzSingleRelayAction>(
            actionParametersOf(
                BuzzSingleRelayAction.KEY_PHONE to gatePhone,
                BuzzSingleRelayAction.KEY_RELAY to relay,
                BuzzSingleRelayAction.KEY_RELAY_NAME to relayName,
                BuzzSingleRelayAction.KEY_UNIT_CODE to unitCode,
            ),
        )
        else -> actionStartActivity<MainActivity>()
    }

    val tileModifier = GlanceModifier
        .fillMaxSize()
        .appWidgetBackground()
        .background(bg)
        .let { if (clickAction != null) it.clickable(clickAction) else it }
        .padding(6.dp)

    Column(
        modifier = tileModifier,
        verticalAlignment = Alignment.Vertical.CenterVertically,
        horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
    ) {
        if (tileState.style == SingleTileStyle.BUSY) {
            CircularProgressIndicator(
                modifier = GlanceModifier.size(22.dp),
                color = fg,
            )
        } else {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_lock),
                contentDescription = contentDescription,
                colorFilter = ColorFilter.tint(fg),
                modifier = GlanceModifier.size(22.dp),
            )
        }
        Spacer(GlanceModifier.height(4.dp))
        Text(
            text = tileState.displayText,
            maxLines = 2,
            style = TextStyle(
                color = fg,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

class RelaySingleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RelaySingleWidget()
}

class BuzzSingleRelayAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appWidgetId = runCatching {
            GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
        val phone = parameters[KEY_PHONE].orEmpty()
        val relay = parameters[KEY_RELAY] ?: 0
        val relayName = parameters[KEY_RELAY_NAME].orEmpty().ifBlank { "Gate" }
        val unitCode = parameters[KEY_UNIT_CODE].orEmpty()
        if (phone.isBlank() || appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return

        var blocked = false
        val now = System.currentTimeMillis()
        runCatching {
            updateAppWidgetState(context, glanceId) { prefs ->
                val alreadyBusy = RelaySingleWidget.isEffectivelyBusy(
                    busy = prefs[RelaySingleWidget.KEY_BUSY] ?: false,
                    busySinceMs = prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] ?: 0L,
                    nowMs = now,
                )
                val alreadyOpened = prefs[RelaySingleWidget.KEY_OPENED] ?: false
                val cooldownUntilMs = prefs[RelaySingleWidget.KEY_COOLDOWN_UNTIL_MS] ?: 0L
                if (alreadyBusy || alreadyOpened || cooldownUntilMs > now) {
                    blocked = true
                } else {
                    prefs[RelaySingleWidget.KEY_BUSY] = true
                    prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] = now
                    prefs[RelaySingleWidget.KEY_OPENED] = false
                    prefs[RelaySingleWidget.KEY_IS_ERROR] = false
                    prefs[RelaySingleWidget.KEY_STATUS] = "Opening…"
                }
            }
        }.onFailure { if (it is CancellationException) throw it }
        if (blocked) return

        // Enqueue WorkManager before rendering "Opening…" so the HTTP buzz starts immediately
        // and the worker's finally block always clears KEY_BUSY even if widget update fails.
        GateWidgetUpdater.enqueueSingleRelayBuzz(
            context = context,
            appWidgetId = appWidgetId,
            phone = phone,
            relay = relay,
            relayName = relayName,
            unitCode = unitCode,
        )
        runCatching {
            RelaySingleWidget().update(context, glanceId)
        }.onFailure { if (it is CancellationException) throw it }
    }

    companion object {
        val KEY_PHONE = ActionParameters.Key<String>("phone")
        val KEY_RELAY = ActionParameters.Key<Int>("relay")
        val KEY_RELAY_NAME = ActionParameters.Key<String>("relay_name")
        val KEY_UNIT_CODE = ActionParameters.Key<String>("unit_code")
    }
}

class BuzzSingleRelayWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DoorkingApp ?: return Result.failure()
        if (app.startupCrash != null) return Result.failure()
        val appWidgetId = inputData.getInt(DATA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val phone = inputData.getString(DATA_PHONE).orEmpty()
        val relay = inputData.getInt(DATA_RELAY, 0)
        val relayName = inputData.getString(DATA_RELAY_NAME).orEmpty().ifBlank { "Gate" }
        val unitCode = inputData.getString(DATA_UNIT_CODE)?.ifBlank { null }
        if (phone.isBlank() || appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return Result.failure()

        val manager = GlanceAppWidgetManager(applicationContext)
        val widget = RelaySingleWidget()
        var clearCooldownInFinally = false
        var activeCooldownUntilMs = 0L
        var signedOut = false

        var tapToActOnly = false
        try {
            if (app.container.sessionStorage.awaitLoaded().sessionToken.isNullOrBlank()) {
                signedOut = true
                RelaySingleWidget.clearAll(applicationContext)
                return Result.failure()
            }

            runCatching {
                val glanceId = manager.getGlanceIdBy(appWidgetId)
                updateAppWidgetState(applicationContext, glanceId) { prefs ->
                    tapToActOnly = prefs[RelaySingleWidget.KEY_TAP_TO_ACT_ONLY] == true ||
                        isManualRelayRefreshOnly(
                            prefs[RelaySingleWidget.KEY_SYSTEM_FAMILY],
                            prefs[RelaySingleWidget.KEY_CONN_TYPE],
                        )
                }
            }.onFailure { if (it is CancellationException) throw it }

            val outcome = GateWidgetRepository.buzz(
                api = app.container.api,
                gatePhone = phone,
                relay = relay,
                relayName = relayName,
                unitCode = unitCode,
                noInteractiveStepUp = "1",
            )
            when (outcome) {
                is WidgetBuzzOutcome.Opened -> {
                    val cooldownSeconds = (outcome.cooldownSeconds ?: 0).coerceAtLeast(0)
                    val cooldownUntilMs = if (cooldownSeconds > 0) {
                        System.currentTimeMillis() + cooldownSeconds * 1_000L
                    } else {
                        0L
                    }
                    activeCooldownUntilMs = cooldownUntilMs
                    runCatching {
                        val postBuzzId = manager.getGlanceIdBy(appWidgetId)
                        updateAppWidgetState(applicationContext, postBuzzId) { prefs ->
                            prefs[RelaySingleWidget.KEY_BUSY] = false
                            prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] = 0L
                            prefs[RelaySingleWidget.KEY_OPENED] = true
                            prefs[RelaySingleWidget.KEY_IS_ERROR] = false
                            prefs[RelaySingleWidget.KEY_STATUS] = "Opened!"
                            prefs[RelaySingleWidget.KEY_COOLDOWN_UNTIL_MS] = cooldownUntilMs
                            prefs[RelaySingleWidget.KEY_COOLDOWN_TICK_MS] = 0L
                        }
                        widget.update(applicationContext, postBuzzId)
                    }.onFailure { if (it is CancellationException) throw it }

                    RelaySingleWidget.syncCooldownForGate(
                        context = applicationContext,
                        gatePhone = phone,
                        cooldownUntilMs = cooldownUntilMs,
                        excludeAppWidgetId = appWidgetId,
                    )
                    GateWidgetUpdater.syncQuickWidgetCooldown(
                        context = applicationContext,
                        gatePhone = phone,
                        cooldownUntilMs = cooldownUntilMs,
                    )

                    if (cooldownSeconds > 0) {
                        val resetDelaySeconds = (cooldownSeconds + 1).coerceAtLeast(2).toLong()
                        if (tapToActOnly) {
                            // Local-only reset: a direct-TCP gate must not be polled for status.
                            GateWidgetUpdater.enqueueLocalCooldownReset(applicationContext, phone = phone, delaySeconds = resetDelaySeconds)
                        } else {
                            GateWidgetUpdater.enqueueSync(
                                applicationContext,
                                policy = ExistingWorkPolicy.REPLACE,
                                delaySeconds = resetDelaySeconds,
                                uniqueName = GateWidgetUpdater.WORK_COOLDOWN_SYNC,
                            )
                        }
                    }

                    delay(OPENED_CONFIRM_MS)

                    val countdownStartMs = System.currentTimeMillis()
                    if (cooldownUntilMs > countdownStartMs) {
                        val powerManager = applicationContext.getSystemService(PowerManager::class.java)
                        val loopDeadlineMs = minOf(cooldownUntilMs, countdownStartMs + MAX_COUNTDOWN_LOOP_MS)
                        var transitionedFromOpened = false
                        while (System.currentTimeMillis() < loopDeadlineMs) {
                            val tickNowMs = System.currentTimeMillis()
                            val remainingMs = (cooldownUntilMs - tickNowMs).coerceAtLeast(0L)
                            if (remainingMs <= 0L) break
                            val isInteractive = runCatching {
                                powerManager?.isInteractive != false
                            }.getOrDefault(true)
                            if (!isInteractive) {
                                if (!transitionedFromOpened) {
                                    transitionedFromOpened = true
                                    publishCooldownTick(
                                        manager = manager,
                                        widget = widget,
                                        appWidgetId = appWidgetId,
                                        phone = phone,
                                        cooldownUntilMs = cooldownUntilMs,
                                        tickNowMs = tickNowMs,
                                    )
                                }
                                val sleepMs = minOf(
                                    GateWidgetUpdater.computeCooldownStepDelayMs(remainingMs, isInteractive = false),
                                    (loopDeadlineMs - tickNowMs).coerceAtLeast(0L),
                                )
                                if (sleepMs > 0L) delay(sleepMs)
                                break
                            }
                            transitionedFromOpened = true
                            publishCooldownTick(
                                manager = manager,
                                widget = widget,
                                appWidgetId = appWidgetId,
                                phone = phone,
                                cooldownUntilMs = cooldownUntilMs,
                                tickNowMs = tickNowMs,
                            )
                            val stepMs = GateWidgetUpdater.computeCooldownStepDelayMs(
                                remainingMs = remainingMs,
                                isInteractive = true,
                            )
                            if (stepMs <= 0L) break
                            delay(stepMs)
                        }
                        if (cooldownUntilMs <= loopDeadlineMs || System.currentTimeMillis() >= cooldownUntilMs) {
                            clearCooldownInFinally = true
                            activeCooldownUntilMs = 0L
                        }
                    } else {
                        clearCooldownInFinally = true
                        activeCooldownUntilMs = 0L
                    }
                }
                is WidgetBuzzOutcome.Failed -> {
                    runCatching {
                        val postBuzzId = manager.getGlanceIdBy(appWidgetId)
                        updateAppWidgetState(applicationContext, postBuzzId) { prefs ->
                            prefs[RelaySingleWidget.KEY_BUSY] = false
                            prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] = 0L
                            prefs[RelaySingleWidget.KEY_OPENED] = false
                            prefs[RelaySingleWidget.KEY_IS_ERROR] = true
                            prefs[RelaySingleWidget.KEY_STATUS] = outcome.message.take(24)
                        }
                        widget.update(applicationContext, postBuzzId)
                    }.onFailure { if (it is CancellationException) throw it }
                    if (outcome.outcomeCode == "busy" && !tapToActOnly) {
                        GateWidgetUpdater.enqueueSync(applicationContext, ExistingWorkPolicy.KEEP)
                    }
                    delay(ERROR_DISPLAY_MS)
                }
            }
        } finally {
            if (!signedOut) {
                withContext(NonCancellable) {
                    val now = System.currentTimeMillis()
                    runCatching {
                        val resetId = manager.getGlanceIdBy(appWidgetId)
                        updateAppWidgetState(applicationContext, resetId) { prefs ->
                            prefs[RelaySingleWidget.KEY_BUSY] = false
                            prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] = 0L
                            prefs[RelaySingleWidget.KEY_OPENED] = false
                            prefs[RelaySingleWidget.KEY_IS_ERROR] = false
                            prefs[RelaySingleWidget.KEY_STATUS] = ""
                            prefs[RelaySingleWidget.KEY_COOLDOWN_TICK_MS] = 0L
                            when {
                                clearCooldownInFinally -> prefs[RelaySingleWidget.KEY_COOLDOWN_UNTIL_MS] = 0L
                                activeCooldownUntilMs > now -> prefs[RelaySingleWidget.KEY_COOLDOWN_UNTIL_MS] = activeCooldownUntilMs
                                (prefs[RelaySingleWidget.KEY_COOLDOWN_UNTIL_MS] ?: 0L) <= now -> {
                                    prefs[RelaySingleWidget.KEY_COOLDOWN_UNTIL_MS] = 0L
                                }
                            }
                        }
                        widget.update(applicationContext, resetId)
                    }.onFailure { if (it is CancellationException) throw it }

                    if (clearCooldownInFinally || (activeCooldownUntilMs > 0L && activeCooldownUntilMs <= now)) {
                        RelaySingleWidget.syncCooldownForGate(
                            context = applicationContext,
                            gatePhone = phone,
                            cooldownUntilMs = 0L,
                            tickNowMs = now,
                            excludeAppWidgetId = appWidgetId,
                        )
                        GateWidgetUpdater.syncQuickWidgetCooldown(
                            context = applicationContext,
                            gatePhone = phone,
                            cooldownUntilMs = 0L,
                            nowMs = now,
                        )
                    }
                }
            }
        }
        return Result.success()
    }

    private suspend fun publishCooldownTick(
        manager: GlanceAppWidgetManager,
        widget: RelaySingleWidget,
        appWidgetId: Int,
        phone: String,
        cooldownUntilMs: Long,
        tickNowMs: Long,
    ) {
        runCatching {
            val tickId = manager.getGlanceIdBy(appWidgetId)
            updateAppWidgetState(applicationContext, tickId) { prefs ->
                prefs[RelaySingleWidget.KEY_BUSY] = false
                prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] = 0L
                prefs[RelaySingleWidget.KEY_OPENED] = false
                prefs[RelaySingleWidget.KEY_IS_ERROR] = false
                prefs[RelaySingleWidget.KEY_STATUS] = ""
                prefs[RelaySingleWidget.KEY_COOLDOWN_UNTIL_MS] = cooldownUntilMs
                prefs[RelaySingleWidget.KEY_COOLDOWN_TICK_MS] = tickNowMs
            }
            widget.update(applicationContext, tickId)
        }.onFailure { if (it is CancellationException) throw it }

        RelaySingleWidget.syncCooldownForGate(
            context = applicationContext,
            gatePhone = phone,
            cooldownUntilMs = cooldownUntilMs,
            forceTick = true,
            tickNowMs = tickNowMs,
            excludeAppWidgetId = appWidgetId,
        )
        GateWidgetUpdater.syncQuickWidgetCooldown(
            context = applicationContext,
            gatePhone = phone,
            cooldownUntilMs = cooldownUntilMs,
            nowMs = tickNowMs,
        )
    }

    companion object {
        const val DATA_WIDGET_ID = "widget_id"
        const val DATA_PHONE = "phone"
        const val DATA_RELAY = "relay"
        const val DATA_RELAY_NAME = "relay_name"
        const val DATA_UNIT_CODE = "unit_code"
        private const val OPENED_CONFIRM_MS = 2_000L
        private const val ERROR_DISPLAY_MS = 4_000L
        private const val MAX_COUNTDOWN_LOOP_MS = 90_000L
    }
}

@Serializable
internal data class PendingPinConfig(
    val gatePhone: String,
    val gateName: String,
    val relay: Int,
    val relayName: String,
    val unitCode: String? = null,
    val systemFamily: String = GateSystemFamilies.SERIES30,
    val connType: String = GateConnTypes.DEFAULT,
    val createdAtMs: Long = System.currentTimeMillis(),
)

object RelayWidgetPinHelper {
    private const val PREFS_PENDING_PINS = "doorking_pending_pins"
    private const val PENDING_PIN_TTL_MS = 15L * 60L * 1000L
    private val pinLock = Any()

    fun canPin(context: Context): Boolean =
        runCatching { AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported }.getOrDefault(false)

    suspend fun requestPin(
        context: Context,
        gatePhone: String,
        gateName: String,
        relay: Int,
        relayName: String,
        unitCode: String?,
        systemFamily: String = GateSystemFamilies.SERIES30,
        connType: String = GateConnTypes.DEFAULT,
    ): Boolean {
        val token = UUID.randomUUID().toString()
        val config = PendingPinConfig(
            gatePhone = gatePhone,
            gateName = gateName,
            relay = relay,
            relayName = relayName,
            unitCode = unitCode?.ifBlank { null },
            systemFamily = systemFamily,
            connType = connType,
        )
        val manager = withContext(Dispatchers.IO) {
            val mgr = runCatching { AppWidgetManager.getInstance(context) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: return@withContext null
            val supported = runCatching { mgr.isRequestPinAppWidgetSupported }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(false)
            if (!supported) return@withContext null
            storePendingPin(context, token, config)
            mgr
        } ?: return false

        val provider = ComponentName(context, RelaySingleWidgetReceiver::class.java)
        val callbackIntent = Intent(context, RelayWidgetPinCallbackReceiver::class.java).apply {
            action = RelayWidgetPinCallbackReceiver.ACTION_PINNED
            putExtra(RelayWidgetPinCallbackReceiver.EXTRA_PIN_TOKEN, token)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            token.hashCode(),
            callbackIntent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE,
        )
        val extras = Bundle().apply {
            putParcelable(
                AppWidgetManager.EXTRA_APPWIDGET_PREVIEW,
                RemoteViews(context.packageName, R.layout.widget_preview_relay_single).apply {
                    setTextViewText(R.id.preview_relay_title, relayName)
                },
            )
        }
        val requested = withContext(Dispatchers.Main.immediate) {
            runCatching {
                manager.requestPinAppWidget(provider, extras, pi)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(false)
        }
        if (!requested) {
            withContext(Dispatchers.IO + NonCancellable) {
                removePendingPin(context, token)
            }
        }
        return requested
    }

    private fun storePendingPin(context: Context, token: String, config: PendingPinConfig) {
        synchronized(pinLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_PENDING_PINS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val editor = prefs.edit()
            for ((key, value) in prefs.all) {
                val raw = value as? String ?: continue
                val parsed = runCatching {
                    ApiClientFactory.json.decodeFromString<PendingPinConfig>(raw)
                }.getOrNull()
                if (parsed == null || now - parsed.createdAtMs > PENDING_PIN_TTL_MS) {
                    editor.remove(key)
                }
            }
            editor.putString(token, ApiClientFactory.json.encodeToString(config))
            editor.apply()
        }
    }

    private fun removePendingPin(context: Context, token: String) {
        synchronized(pinLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_PENDING_PINS, Context.MODE_PRIVATE)
            prefs.edit().remove(token).apply()
        }
    }

    internal fun consumePendingPin(context: Context, token: String): PendingPinConfig? {
        synchronized(pinLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_PENDING_PINS, Context.MODE_PRIVATE)
            val raw = prefs.getString(token, null) ?: return null
            prefs.edit().remove(token).apply()
            val parsed = runCatching {
                ApiClientFactory.json.decodeFromString<PendingPinConfig>(raw)
            }.getOrNull() ?: return null
            if (System.currentTimeMillis() - parsed.createdAtMs > PENDING_PIN_TTL_MS) {
                return null
            }
            return parsed
        }
    }

    internal fun clearPendingPins(context: Context) {
        synchronized(pinLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_PENDING_PINS, Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
        }
    }
}

class RelayWidgetPinCallbackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PINNED) return
        val appWidgetId = runCatching {
            intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return

        val pinToken = runCatching {
            intent.getStringExtra(EXTRA_PIN_TOKEN)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return

        val appContext = context.applicationContext
        val expectedProvider = ComponentName(appContext, RelaySingleWidgetReceiver::class.java)
        val scope = (appContext as? DoorkingApp)?.appScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pending = goAsync()
        scope.launch(Dispatchers.IO) {
            try {
                runCatching {
                    withTimeout(8_000L) {
                        val actualProvider = runCatching {
                            AppWidgetManager.getInstance(appContext).getAppWidgetInfo(appWidgetId)?.provider
                        }.onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                        if (actualProvider != expectedProvider) return@withTimeout

                        val config = RelayWidgetPinHelper.consumePendingPin(appContext, pinToken)
                            ?: return@withTimeout
                        if (config.gatePhone.isBlank()) return@withTimeout

                        RelaySingleWidget.configureWidget(
                            context = appContext,
                            appWidgetId = appWidgetId,
                            gatePhone = config.gatePhone,
                            gateName = config.gateName,
                            relay = config.relay,
                            relayName = config.relayName.ifBlank { "Relay ${config.relay}" },
                            unitCode = config.unitCode?.ifBlank { null },
                            systemFamily = config.systemFamily,
                            connType = config.connType,
                        )
                    }
                }.onFailure { if (it is CancellationException) throw it }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_PINNED = "com.doorking.gate.widget.ACTION_RELAY_WIDGET_PINNED"
        const val EXTRA_PIN_TOKEN = "pin_token"
    }
}
