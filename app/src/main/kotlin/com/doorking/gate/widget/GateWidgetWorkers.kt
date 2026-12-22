package com.doorking.gate.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.doorking.gate.BuildConfig
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.tile.GateRelayTileConfig
import com.doorking.gate.tile.GateRelayTileManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Receiver registered in `AndroidManifest.xml`; triggers an immediate WorkManager sync when the widget is updated or placed.
 */
class GateQuickWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GateQuickWidget()

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        val ownIds = runCatching {
            appWidgetManager.getAppWidgetIds(ComponentName(context, javaClass)).toSet()
        }.getOrDefault(emptySet())
        if (appWidgetIds.none { it in ownIds }) return
        GateWidgetUpdater.enqueueSync(context, ExistingWorkPolicy.KEEP)
    }
}

object GateWidgetUpdater {
    private const val WORK_SYNC = "doorking_widget_sync"
    internal const val WORK_COOLDOWN_SYNC = "doorking_widget_cooldown_sync"
    private const val WORK_BUZZ = "doorking_widget_buzz"
    private const val PREFS_WIDGET_META = "doorking_widget_meta"
    private const val KEY_PREVIEWS_VERSION_CODE = "previews_version_code"
    private val previewsPublished = AtomicBoolean(false)
    private val processStartMs = System.currentTimeMillis()
    internal val buzzInFlight = AtomicBoolean(false)
    internal val lastQuickBuzzTapMs = AtomicLong(0L)
    private val syncDeferredDuringBuzz = AtomicBoolean(false)

    internal fun resolveSyncQueue(
        delaySeconds: Long,
        policy: ExistingWorkPolicy,
    ): Pair<String, ExistingWorkPolicy> = if (delaySeconds > 0L) {
        val effectivePolicy = if (policy == ExistingWorkPolicy.APPEND_OR_REPLACE) {
            ExistingWorkPolicy.APPEND_OR_REPLACE
        } else {
            ExistingWorkPolicy.REPLACE
        }
        WORK_COOLDOWN_SYNC to effectivePolicy
    } else {
        WORK_SYNC to policy
    }

    internal fun shouldDeferSyncForBuzz(): Boolean {
        if (!buzzInFlight.get()) return false
        syncDeferredDuringBuzz.set(true)
        return true
    }

    internal fun consumeDeferredSync(): Boolean = syncDeferredDuringBuzz.getAndSet(false)

    fun cancelCooldownSync(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_COOLDOWN_SYNC)
    }

    private const val COOLDOWN_DEADLINES_PREFS = "doorking_widget_cooldown_deadlines"

    // Remembers the latest cooldown deadline mirrored onto a gate's widgets, so a late local reset never clears a newer buzz's cooldown.
    fun recordCooldownDeadline(context: Context, gatePhone: String, cooldownUntilMs: Long) {
        if (gatePhone.isBlank()) return
        context.applicationContext.getSharedPreferences(COOLDOWN_DEADLINES_PREFS, Context.MODE_PRIVATE)
            .edit().putLong(gatePhone, cooldownUntilMs.coerceAtLeast(0L)).apply()
    }

    internal fun recordedCooldownDeadline(context: Context, gatePhone: String): Long =
        context.applicationContext.getSharedPreferences(COOLDOWN_DEADLINES_PREFS, Context.MODE_PRIVATE)
            .getLong(gatePhone, 0L)

    // Seconds a local reset must still wait because a newer buzz extended the cooldown; null when the recorded deadline has passed.
    internal fun localResetWaitSeconds(recordedDeadlineMs: Long, nowMs: Long): Long? {
        val remainingMs = recordedDeadlineMs - nowMs
        return if (remainingMs > 0L) remainingMs / 1_000L + 1L else null
    }

    // Schedules a local-only cooldown reset for tap-to-act gates (no status network fetch); one slot per gate.
    fun enqueueLocalCooldownReset(
        context: Context,
        phone: String,
        delaySeconds: Long,
    ) {
        val req = OneTimeWorkRequestBuilder<ResetQuickWidgetCooldownWorker>()
            .setInitialDelay(delaySeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
            .setInputData(workDataOf(DATA_PHONE to phone))
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "${WORK_COOLDOWN_SYNC}_local_$phone",
            ExistingWorkPolicy.REPLACE,
            req,
        )
    }

    internal data class CooldownResetState(
        val canBuzz: Boolean,
        val statusText: String,
        val statusTone: String,
    )

    // Computes local cooldown reset state for tap-to-act widgets when waiting or disabled.
    internal fun computeTapToActCooldownReset(
        canBuzz: Boolean,
        statusText: String,
        isBusy: Boolean,
    ): CooldownResetState? {
        if (isBusy) return null
        if (canBuzz && !statusText.startsWith("Wait ", ignoreCase = true)) return null
        return CooldownResetState(
            canBuzz = true,
            statusText = "Unknown",
            statusTone = GateWidgetSnapshot.TONE_NEUTRAL,
        )
    }

    // Rewrites matching tap-to-act quick widget cooldown state locally back to Unknown.
    internal suspend fun resetTapToActQuickWidgetCooldown(
        context: Context,
        gatePhone: String,
    ): Boolean {
        if (gatePhone.isBlank()) return false
        val widget = GateQuickWidget()
        val ids = runCatching {
            GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        var updatedAny = false
        for (glanceId in ids) {
            runCatching {
                var updated = false
                updateAppWidgetState(context, glanceId) { prefs ->
                    if (prefs[GateQuickWidget.KEY_SIGNED_IN] != true) return@updateAppWidgetState
                    if (prefs[GateQuickWidget.KEY_GATE_PHONE] != gatePhone) return@updateAppWidgetState
                    val reset = computeTapToActCooldownReset(
                        canBuzz = prefs[GateQuickWidget.KEY_CAN_BUZZ] != false,
                        statusText = prefs[GateQuickWidget.KEY_STATUS_TEXT].orEmpty(),
                        isBusy = prefs[GateQuickWidget.KEY_BUSY] == true,
                    ) ?: return@updateAppWidgetState
                    prefs[GateQuickWidget.KEY_CAN_BUZZ] = reset.canBuzz
                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = reset.statusText
                    prefs[GateQuickWidget.KEY_STATUS_TONE] = reset.statusTone
                    updated = true
                }
                if (updated) {
                    widget.update(context, glanceId)
                    updatedAny = true
                }
            }.onFailure { if (it is CancellationException) throw it }
        }
        // The 1x1 widgets for this gate mirror the cooldown too; clear them with the quick widget (still no network call).
        RelaySingleWidget.syncCooldownForGate(context, gatePhone, 0L)
        return updatedAny
    }

    fun enqueueSync(
        context: Context,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
        requireNetwork: Boolean = true,
        delaySeconds: Long = 0L,
        uniqueName: String? = null,
    ) {
        val (resolvedName, effectivePolicy) = resolveSyncQueue(delaySeconds, policy)
        val workName = uniqueName ?: resolvedName
        val builder = OneTimeWorkRequestBuilder<SyncGateWidgetWorker>()
            .setInputData(workDataOf(DATA_COOLDOWN_FOLLOWUP to (delaySeconds > 0L)))
        if (requireNetwork) {
            builder.setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
        }
        if (delaySeconds > 0L) {
            builder.setInitialDelay(delaySeconds, TimeUnit.SECONDS)
        }
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            workName,
            effectivePolicy,
            builder.build(),
        )
    }

    internal fun computeCooldownStepDelayMs(
        remainingMs: Long,
        isInteractive: Boolean,
    ): Long {
        if (remainingMs <= 0L) return 0L
        if (!isInteractive) return remainingMs
        val stepMs = if (remainingMs <= 6_000L) 2_000L else 3_000L
        return minOf(stepMs, remainingMs)
    }

    fun enqueueBuzz(context: Context, phone: String, relay: Int, relayName: String, unitCode: String) {
        val req = OneTimeWorkRequestBuilder<BuzzGateWidgetWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(
                workDataOf(
                    DATA_PHONE to phone,
                    DATA_RELAY to relay,
                    DATA_RELAY_NAME to relayName,
                    DATA_UNIT_CODE to unitCode,
                ),
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            WORK_BUZZ,
            ExistingWorkPolicy.KEEP,
            req,
        )
    }

    fun enqueueSingleRelayBuzz(
        context: Context,
        appWidgetId: Int,
        phone: String,
        relay: Int,
        relayName: String,
        unitCode: String,
    ) {
        val req = OneTimeWorkRequestBuilder<BuzzSingleRelayWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(
                workDataOf(
                    BuzzSingleRelayWorker.DATA_WIDGET_ID to appWidgetId,
                    BuzzSingleRelayWorker.DATA_PHONE to phone,
                    BuzzSingleRelayWorker.DATA_RELAY to relay,
                    BuzzSingleRelayWorker.DATA_RELAY_NAME to relayName,
                    BuzzSingleRelayWorker.DATA_UNIT_CODE to unitCode,
                ),
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "doorking_single_relay_buzz_$appWidgetId",
            ExistingWorkPolicy.KEEP,
            req,
        )
    }

    suspend fun syncQuickWidgetCooldown(
        context: Context,
        gatePhone: String,
        cooldownUntilMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (gatePhone.isBlank()) return
        val widget = GateQuickWidget()
        val ids = runCatching {
            GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        val remainingSec = if (cooldownUntilMs > nowMs) {
            ((cooldownUntilMs - nowMs + 999L) / 1_000L).toInt().coerceAtLeast(1)
        } else {
            0
        }
        if (cooldownUntilMs > nowMs) recordCooldownDeadline(context, gatePhone, cooldownUntilMs)
        for (glanceId in ids) {
            runCatching {
                var updated = false
                updateAppWidgetState(context, glanceId) { prefs ->
                    if (prefs[GateQuickWidget.KEY_SIGNED_IN] != true) return@updateAppWidgetState
                    if (prefs[GateQuickWidget.KEY_GATE_PHONE] != gatePhone) return@updateAppWidgetState
                    if (prefs[GateQuickWidget.KEY_BUSY] == true) return@updateAppWidgetState
                    val currentStatus = prefs[GateQuickWidget.KEY_STATUS_TEXT].orEmpty()
                    if (isOpenedStatus(currentStatus)) return@updateAppWidgetState
                    if (remainingSec > 0) {
                        val nextStatus = "Wait ${remainingSec}s"
                        if (prefs[GateQuickWidget.KEY_CAN_BUZZ] != false || currentStatus != nextStatus) {
                            prefs[GateQuickWidget.KEY_CAN_BUZZ] = false
                            prefs[GateQuickWidget.KEY_STATUS_TEXT] = nextStatus
                            prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_NEUTRAL
                            updated = true
                        }
                    } else if (currentStatus.startsWith("Wait ", ignoreCase = true)) {
                        prefs[GateQuickWidget.KEY_CAN_BUZZ] = true
                        prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Ready"
                        prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_SUCCESS
                        updated = true
                    }
                }
                if (updated) {
                    widget.update(context, glanceId)
                }
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    suspend fun writeSnapshotToAll(context: Context, snapshot: GateWidgetSnapshot) {
        val relaysJson = ApiClientFactory.json.encodeToString(snapshot.relays)
        val widget = GateQuickWidget()
        val ids = runCatching {
            GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        for (glanceId in ids) {
            runCatching {
                updateAppWidgetState(context, glanceId) { prefs ->
                    prefs[GateQuickWidget.KEY_SIGNED_IN] = snapshot.signedIn
                    prefs[GateQuickWidget.KEY_GATE_PHONE] = snapshot.gatePhone
                    prefs[GateQuickWidget.KEY_GATE_NAME] = snapshot.gateName
                    prefs[GateQuickWidget.KEY_SUBTITLE] = snapshot.subtitle
                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = snapshot.statusText
                    prefs[GateQuickWidget.KEY_STATUS_TONE] = snapshot.statusTone
                    prefs[GateQuickWidget.KEY_CAN_BUZZ] = snapshot.canBuzz
                    prefs[GateQuickWidget.KEY_BUZZ_RELAY] = snapshot.buzzRelay
                    prefs[GateQuickWidget.KEY_BUZZ_RELAY_NAME] = snapshot.buzzRelayName
                    prefs[GateQuickWidget.KEY_RELAYS_JSON] = relaysJson
                    prefs[GateQuickWidget.KEY_UNIT_CODE] = snapshot.unitCode.orEmpty()
                    prefs[GateQuickWidget.KEY_BUSY] = snapshot.busy
                    prefs[GateQuickWidget.KEY_SYSTEM_FAMILY] = snapshot.systemFamily
                    prefs[GateQuickWidget.KEY_CONN_TYPE] = snapshot.connType
                    prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] = snapshot.tapToActOnly
                }
                // Explicit update required after updateAppWidgetState (per glance-appwidget-updates-and-memory).
                widget.update(context, glanceId)
            }.onFailure { if (it is CancellationException) throw it }
        }
        if (!snapshot.signedIn) {
            RelaySingleWidget.clearAll(context)
            GateRelayTileManager.clearAll(context)
        } else if (snapshot.liveRelaysUnavailable) {
            GateRelayTileManager.clearGate(context, snapshot.gatePhone)
            RelaySingleWidget.markGateUnavailable(context, snapshot.gatePhone)
        } else if (snapshot.statusText != "Offline") {
            val tileConfigs = snapshot.relays.map { entry ->
                GateRelayTileConfig(
                    gatePhone = snapshot.gatePhone,
                    gateName = snapshot.gateName,
                    relay = entry.relay,
                    relayName = entry.name,
                    unitCode = snapshot.unitCode,
                    systemFamily = snapshot.systemFamily,
                    connType = snapshot.connType,
                    tapToActOnly = snapshot.tapToActOnly,
                )
            }
            if (tileConfigs.isNotEmpty()) {
                GateRelayTileManager.syncVisibleRelays(context, tileConfigs)
            }
            val cooldownUntilMs = if (!snapshot.canBuzz && snapshot.cooldownSeconds > 0) {
                System.currentTimeMillis() + snapshot.cooldownSeconds * 1_000L
            } else {
                0L
            }
            RelaySingleWidget.syncCooldownForGate(context, snapshot.gatePhone, cooldownUntilMs)
        }
        publishWidgetPreviewsOnce(context)
    }

    /**
     * Clears stuck `KEY_BUSY` flags and forces both Glance widget types to rebuild their
     * RemoteViews and PendingIntents (used after `MY_PACKAGE_REPLACED` and on cold start).
     */
    suspend fun resetStuckBusyAndRefreshAll(
        context: Context,
        forceClearBusy: Boolean = false,
    ) {
        val appCtx = context.applicationContext
        val manager = GlanceAppWidgetManager(appCtx)
        val nowMs = System.currentTimeMillis()

        runCatching {
            val quickWidget = GateQuickWidget()
            val canClearQuickBusy = forceClearBusy ||
                (!buzzInFlight.get() && (nowMs - lastQuickBuzzTapMs.get()) >= QUICK_BUZZ_GRACE_MS)
            if (canClearQuickBusy) {
                val quickIds = runCatching {
                    manager.getGlanceIds(GateQuickWidget::class.java)
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                for (glanceId in quickIds) {
                    runCatching {
                        updateAppWidgetState(appCtx, glanceId) { prefs ->
                            if (prefs[GateQuickWidget.KEY_BUSY] == true) {
                                prefs[GateQuickWidget.KEY_BUSY] = false
                                if (prefs[GateQuickWidget.KEY_STATUS_TEXT] == "Opening…") {
                                    val signedIn = prefs[GateQuickWidget.KEY_SIGNED_IN] == true
                                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = if (signedIn) "Ready" else "Tap refresh"
                                    prefs[GateQuickWidget.KEY_STATUS_TONE] = if (signedIn) {
                                        GateWidgetSnapshot.TONE_SUCCESS
                                    } else {
                                        GateWidgetSnapshot.TONE_NEUTRAL
                                    }
                                }
                            }
                        }
                    }.onFailure { if (it is CancellationException) throw it }
                }
            }
            quickWidget.updateAll(appCtx)
        }.onFailure { if (it is CancellationException) throw it }

        runCatching {
            val singleWidget = RelaySingleWidget()
            val singleIds = runCatching {
                manager.getGlanceIds(RelaySingleWidget::class.java)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            for (glanceId in singleIds) {
                runCatching {
                    updateAppWidgetState(appCtx, glanceId) { prefs ->
                        val busy = prefs[RelaySingleWidget.KEY_BUSY] == true
                        val busySinceMs = prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] ?: 0L
                        val isStale = forceClearBusy || busySinceMs <= 0L || busySinceMs < processStartMs
                        if (busy && isStale) {
                            prefs[RelaySingleWidget.KEY_BUSY] = false
                            prefs[RelaySingleWidget.KEY_BUSY_SINCE_MS] = 0L
                            if (prefs[RelaySingleWidget.KEY_STATUS] == "Opening…") {
                                prefs[RelaySingleWidget.KEY_STATUS] = ""
                            }
                        }
                    }
                }.onFailure { if (it is CancellationException) throw it }
            }
            singleWidget.updateAll(appCtx)
        }.onFailure { if (it is CancellationException) throw it }
    }

    internal const val QUICK_BUZZ_GRACE_MS = 15_000L

    private suspend fun publishWidgetPreviewsOnce(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        if (!previewsPublished.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val currentVersion = BuildConfig.VERSION_CODE
        val alreadyPublished = try {
            withContext(Dispatchers.IO) {
                runCatching {
                    appContext.getSharedPreferences(PREFS_WIDGET_META, Context.MODE_PRIVATE)
                        .getInt(KEY_PREVIEWS_VERSION_CODE, -1) == currentVersion
                }.getOrDefault(false)
            }
        } catch (ce: CancellationException) {
            previewsPublished.set(false)
            throw ce
        }
        if (alreadyPublished) return

        val manager = GlanceAppWidgetManager(appContext)
        val quickOk = runCatching {
            manager.setWidgetPreviews(GateQuickWidgetReceiver::class)
        }.onFailure { err ->
            if (err is CancellationException) {
                previewsPublished.set(false)
                throw err
            }
        }.isSuccess
        val singleOk = runCatching {
            manager.setWidgetPreviews(RelaySingleWidgetReceiver::class)
        }.onFailure { err ->
            if (err is CancellationException) {
                previewsPublished.set(false)
                throw err
            }
        }.isSuccess
        if (quickOk && singleOk) {
            withContext(Dispatchers.IO + NonCancellable) {
                runCatching {
                    appContext.getSharedPreferences(PREFS_WIDGET_META, Context.MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_PREVIEWS_VERSION_CODE, currentVersion)
                        .apply()
                }
            }
        } else {
            previewsPublished.set(false)
        }
    }

    internal const val DATA_PHONE = "phone"
    internal const val DATA_RELAY = "relay"
    internal const val DATA_RELAY_NAME = "relay_name"
    internal const val DATA_UNIT_CODE = "unit_code"
    internal const val DATA_COOLDOWN_FOLLOWUP = "cooldown_followup"
}

private data class CachedQuickWidgetMeta(
    val gatePhone: String? = null,
    val tapToActOnly: Boolean? = null,
)

private suspend fun readCachedQuickWidgetMeta(context: Context): CachedQuickWidgetMeta {
    val ids = runCatching {
        GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
    }.onFailure { if (it is CancellationException) throw it }
        .getOrDefault(emptyList())
    val firstId = ids.firstOrNull() ?: return CachedQuickWidgetMeta()
    var gatePhone: String? = null
    var tapToActOnly: Boolean? = null
    runCatching {
        updateAppWidgetState(context, firstId) { prefs ->
            gatePhone = prefs[GateQuickWidget.KEY_GATE_PHONE]
            tapToActOnly = prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY]
        }
    }.onFailure { if (it is CancellationException) throw it }
    return CachedQuickWidgetMeta(gatePhone = gatePhone, tapToActOnly = tapToActOnly)
}

class SyncGateWidgetWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DoorkingApp ?: return Result.failure()
        if (app.startupCrash != null) return Result.failure()
        if (GateWidgetUpdater.shouldDeferSyncForBuzz()) return Result.success()
        val cachedMeta = readCachedQuickWidgetMeta(applicationContext)
        val snapshot = GateWidgetRepository.fetchSnapshot(
            sessionStorage = app.container.sessionStorage,
            api = app.container.api,
            knownGatePhone = cachedMeta.gatePhone,
            knownTapToActOnly = cachedMeta.tapToActOnly,
        )
        if (GateWidgetUpdater.shouldDeferSyncForBuzz()) return Result.success()
        GateWidgetUpdater.writeSnapshotToAll(
            applicationContext,
            if (snapshot.busy) snapshot else snapshot.copy(busy = false),
        )
        val isCooldownFollowup = inputData.getBoolean(GateWidgetUpdater.DATA_COOLDOWN_FOLLOWUP, false)
        if (snapshot.tapToActOnly) {
            GateWidgetUpdater.cancelCooldownSync(applicationContext)
        } else if (snapshot.cooldownSeconds > 0) {
            GateWidgetUpdater.enqueueSync(
                applicationContext,
                policy = if (isCooldownFollowup) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
                requireNetwork = true,
                delaySeconds = snapshot.cooldownSeconds + 1L,
            )
        } else if (!isCooldownFollowup) {
            GateWidgetUpdater.cancelCooldownSync(applicationContext)
        }
        return Result.success()
    }
}

class BuzzGateWidgetWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DoorkingApp ?: return Result.failure()
        if (app.startupCrash != null) return Result.failure()
        val phone = inputData.getString(GateWidgetUpdater.DATA_PHONE).orEmpty()
        val relay = inputData.getInt(GateWidgetUpdater.DATA_RELAY, 0)
        val relayName = inputData.getString(GateWidgetUpdater.DATA_RELAY_NAME).orEmpty().ifBlank { "Gate" }
        val unitCode = inputData.getString(GateWidgetUpdater.DATA_UNIT_CODE)?.ifBlank { null }
        if (phone.isBlank()) return Result.failure()

        val widget = GateQuickWidget()
        val manager = GlanceAppWidgetManager(applicationContext)
        var refreshed = false
        GateWidgetUpdater.buzzInFlight.set(true)
        try {
            val stored = app.container.sessionStorage.awaitLoaded()
            if (stored.sessionToken.isNullOrBlank() || stored.serverUrl.isBlank()) {
                GateWidgetUpdater.writeSnapshotToAll(applicationContext, GateWidgetSnapshot())
                refreshed = true
                return Result.failure()
            }

            // Update widget to "Opening…" concurrently so the HTTP buzz leaves immediately.
            val perfTrace = FirebaseHelper.startTrace(applicationContext, "gate_buzz_e2e")?.apply {
                putAttribute("surface", "widget")
            }
            var traceOutcome = "error"
            val outcome = try {
                coroutineScope {
                    val uiJob = launch {
                        val initialIds = runCatching {
                            manager.getGlanceIds(GateQuickWidget::class.java)
                        }.onFailure { if (it is CancellationException) throw it }
                            .getOrDefault(emptyList())
                        for (glanceId in initialIds) {
                            runCatching {
                                updateAppWidgetState(applicationContext, glanceId) { prefs ->
                                    prefs[GateQuickWidget.KEY_BUSY] = true
                                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Opening…"
                                    prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_WARNING
                                }
                                widget.update(applicationContext, glanceId)
                            }.onFailure { if (it is CancellationException) throw it }
                        }
                    }
                    val buzzResult = GateWidgetRepository.buzz(
                        api = app.container.api,
                        gatePhone = phone,
                        relay = relay,
                        relayName = relayName,
                        unitCode = unitCode,
                    )
                    uiJob.join()
                    buzzResult
                }.also { result ->
                    traceOutcome = when (result) {
                        is WidgetBuzzOutcome.Opened -> if (result.alreadyOpen) "already_open" else "opened"
                        is WidgetBuzzOutcome.Failed -> result.outcomeCode
                    }
                }
            } finally {
                perfTrace?.putAttribute("outcome", traceOutcome)
                perfTrace?.stop()
            }
            val (statusText, tone) = when (outcome) {
                is WidgetBuzzOutcome.Opened -> outcome.message to GateWidgetSnapshot.TONE_SUCCESS
                is WidgetBuzzOutcome.Failed -> outcome.message.take(28) to GateWidgetSnapshot.TONE_ERROR
            }
            FirebaseHelper.logProductEvent(
                context = applicationContext,
                eventName = "gate_buzz",
                params = mapOf(
                    "surface" to "widget",
                    "result" to if (outcome is WidgetBuzzOutcome.Opened) "ok" else "error",
                ),
            )

            val postBuzzIds = runCatching {
                manager.getGlanceIds(GateQuickWidget::class.java)
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            for (glanceId in postBuzzIds) {
                runCatching {
                    updateAppWidgetState(applicationContext, glanceId) { prefs ->
                        prefs[GateQuickWidget.KEY_BUSY] = false
                        prefs[GateQuickWidget.KEY_STATUS_TEXT] = statusText
                        prefs[GateQuickWidget.KEY_STATUS_TONE] = tone
                    }
                    widget.update(applicationContext, glanceId)
                }.onFailure { if (it is CancellationException) throw it }
            }

            if (outcome is WidgetBuzzOutcome.Opened) {
                val initialCooldownUntilMs = if (outcome.cooldownSeconds > 0) {
                    System.currentTimeMillis() + outcome.cooldownSeconds * 1_000L
                } else {
                    0L
                }
                if (initialCooldownUntilMs > 0L) {
                    RelaySingleWidget.syncCooldownForGate(applicationContext, phone, initialCooldownUntilMs)
                }
                // Show confirmation briefly, then apply returned cooldown directly without extra HTTP calls.
                delay(CONFIRM_DELAY_MS)
                val nowAfterConfirm = System.currentTimeMillis()
                val remaining = if (initialCooldownUntilMs > nowAfterConfirm) {
                    ((initialCooldownUntilMs - nowAfterConfirm + 999L) / 1_000L).toInt().coerceAtLeast(0)
                } else {
                    0
                }
                val finalIds = runCatching {
                    manager.getGlanceIds(GateQuickWidget::class.java)
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                for (glanceId in finalIds) {
                    runCatching {
                        updateAppWidgetState(applicationContext, glanceId) { prefs ->
                            prefs[GateQuickWidget.KEY_BUSY] = false
                            prefs[GateQuickWidget.KEY_CAN_BUZZ] = remaining == 0
                            prefs[GateQuickWidget.KEY_STATUS_TEXT] = if (remaining > 0) "Wait ${remaining}s" else "Ready"
                            prefs[GateQuickWidget.KEY_STATUS_TONE] = if (remaining > 0) {
                                GateWidgetSnapshot.TONE_NEUTRAL
                            } else {
                                GateWidgetSnapshot.TONE_SUCCESS
                            }
                        }
                        widget.update(applicationContext, glanceId)
                    }.onFailure { if (it is CancellationException) throw it }
                }
                val mirroredCooldownUntilMs = if (remaining > 0) initialCooldownUntilMs else 0L
                RelaySingleWidget.syncCooldownForGate(
                    context = applicationContext,
                    gatePhone = phone,
                    cooldownUntilMs = mirroredCooldownUntilMs,
                    forceTick = remaining > 0,
                    tickNowMs = nowAfterConfirm,
                )
                refreshed = true
                var tapToActOnlyForGate = false
                for (glanceId in finalIds) {
                    runCatching {
                        updateAppWidgetState(applicationContext, glanceId) { prefs ->
                            if (prefs[GateQuickWidget.KEY_GATE_PHONE] == phone &&
                                prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true
                            ) {
                                tapToActOnlyForGate = true
                            }
                        }
                    }.onFailure { if (it is CancellationException) throw it }
                }
                if (remaining > 0 && tapToActOnlyForGate) {
                    GateWidgetUpdater.enqueueLocalCooldownReset(
                        applicationContext,
                        phone = phone,
                        delaySeconds = remaining + 1L,
                    )
                } else if (remaining > 0) {
                    GateWidgetUpdater.enqueueSync(
                        applicationContext,
                        policy = ExistingWorkPolicy.REPLACE,
                        requireNetwork = true,
                        delaySeconds = remaining + 1L,
                    )
                } else {
                    GateWidgetUpdater.cancelCooldownSync(applicationContext)
                }
            } else {
                // Keep error visible briefly, then recover so updatePeriodMillis="0" never traps red error text.
                val tapToActOnlyForGate = postBuzzIds.any { glanceId ->
                    var matched = false
                    runCatching {
                        updateAppWidgetState(applicationContext, glanceId) { prefs ->
                            if (prefs[GateQuickWidget.KEY_GATE_PHONE] == phone &&
                                prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true
                            ) {
                                matched = true
                            }
                        }
                    }.onFailure { if (it is CancellationException) throw it }
                    matched
                }
                recoverAfterQuickBuzzFailure(
                    tapToActOnly = tapToActOnlyForGate,
                    delayFn = { delay(it) },
                    onResetLocal = {
                        for (glanceId in postBuzzIds) {
                            runCatching {
                                updateAppWidgetState(applicationContext, glanceId) { prefs ->
                                    prefs[GateQuickWidget.KEY_BUSY] = false
                                    prefs[GateQuickWidget.KEY_CAN_BUZZ] = true
                                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Unknown"
                                    prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_NEUTRAL
                                }
                                widget.update(applicationContext, glanceId)
                            }.onFailure { if (it is CancellationException) throw it }
                        }
                    },
                    onEnqueueSync = {
                        GateWidgetUpdater.enqueueSync(
                            applicationContext,
                            policy = ExistingWorkPolicy.REPLACE,
                            requireNetwork = true,
                        )
                    },
                )
                refreshed = true
            }
        } finally {
            withContext(NonCancellable) {
                if (!refreshed) {
                    val cleanupIds = runCatching {
                        manager.getGlanceIds(GateQuickWidget::class.java)
                    }.onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                    for (glanceId in cleanupIds) {
                        runCatching {
                            updateAppWidgetState(applicationContext, glanceId) { prefs ->
                                prefs[GateQuickWidget.KEY_BUSY] = false
                                prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Tap refresh"
                                prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_NEUTRAL
                            }
                            widget.update(applicationContext, glanceId)
                        }.onFailure { if (it is CancellationException) throw it }
                    }
                }
            }
            GateWidgetUpdater.buzzInFlight.set(false)
            GateWidgetUpdater.lastQuickBuzzTapMs.set(0L)
            if (GateWidgetUpdater.consumeDeferredSync()) {
                GateWidgetUpdater.enqueueSync(applicationContext, ExistingWorkPolicy.KEEP)
            }
        }
        return Result.success()
    }

    internal companion object {
        const val CONFIRM_DELAY_MS = 2_500L

        internal suspend fun recoverAfterQuickBuzzFailure(
            tapToActOnly: Boolean,
            delayFn: suspend (Long) -> Unit = { delay(it) },
            onResetLocal: suspend () -> Unit,
            onEnqueueSync: () -> Unit,
        ) {
            delayFn(CONFIRM_DELAY_MS)
            if (tapToActOnly) {
                onResetLocal()
            } else {
                onEnqueueSync()
            }
        }
    }
}

// Local-only worker that clears cooldown on tap-to-act (1812 direct-TCP) quick widgets with no HTTP calls.
class ResetQuickWidgetCooldownWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val phone = inputData.getString(GateWidgetUpdater.DATA_PHONE).orEmpty()
        if (phone.isBlank()) return Result.failure()
        // A newer buzz may have extended the cooldown after this reset was scheduled: wait for it instead of clearing.
        val waitSeconds = GateWidgetUpdater.localResetWaitSeconds(
            GateWidgetUpdater.recordedCooldownDeadline(applicationContext, phone),
            System.currentTimeMillis(),
        )
        if (waitSeconds != null) {
            GateWidgetUpdater.enqueueLocalCooldownReset(applicationContext, phone, waitSeconds)
            return Result.success()
        }
        GateWidgetUpdater.resetTapToActQuickWidgetCooldown(applicationContext, phone)
        return Result.success()
    }
}

class RefreshGateWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        GateWidgetUpdater.enqueueSync(context, requireNetwork = false)
    }
}

class BuzzGateWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val phone = parameters[KEY_PHONE].orEmpty()
        if (phone.isBlank()) {
            GateWidgetUpdater.enqueueSync(context)
            return
        }
        val relay = parameters[KEY_RELAY] ?: 0
        val relayName = parameters[KEY_RELAY_NAME].orEmpty().ifBlank { "Gate" }
        val unitCode = parameters[KEY_UNIT_CODE].orEmpty()

        var alreadyBusy = false
        runCatching {
            updateAppWidgetState(context, glanceId) { prefs ->
                val busy = prefs[GateQuickWidget.KEY_BUSY] == true
                val opened = isOpenedStatus(prefs[GateQuickWidget.KEY_STATUS_TEXT].orEmpty())
                if (busy || opened) {
                    alreadyBusy = true
                } else {
                    prefs[GateQuickWidget.KEY_BUSY] = true
                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Opening…"
                    prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_WARNING
                }
            }
        }.onFailure { if (it is CancellationException) throw it }
        if (alreadyBusy) return

        GateWidgetUpdater.lastQuickBuzzTapMs.set(System.currentTimeMillis())
        GateWidgetUpdater.enqueueBuzz(context, phone, relay, relayName, unitCode)
        runCatching {
            GateQuickWidget().update(context, glanceId)
        }.onFailure { if (it is CancellationException) throw it }
    }

    companion object {
        val KEY_PHONE = ActionParameters.Key<String>("phone")
        val KEY_RELAY = ActionParameters.Key<Int>("relay")
        val KEY_RELAY_NAME = ActionParameters.Key<String>("relay_name")
        val KEY_UNIT_CODE = ActionParameters.Key<String>("unit_code")
    }
}
