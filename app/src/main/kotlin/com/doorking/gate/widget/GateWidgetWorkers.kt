package com.doorking.gate.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.state.PreferencesGlanceStateDefinition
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
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.GateActionDecision
import com.doorking.gate.core.network.GateActionUseCase
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.tile.GateRelayTileConfig
import com.doorking.gate.tile.GateRelayTileManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Receiver registered in `AndroidManifest.xml`; triggers an immediate WorkManager sync when the widget is updated or placed.
 */
class GateQuickWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GateQuickWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        val ownIds = runCatchingNonFatal {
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
    internal val buzzInFlight = AtomicInteger(0)
    internal val lastQuickBuzzTapMs = AtomicLong(0L)
    private val syncDeferredDuringBuzz = AtomicBoolean(false)

    internal fun buzzWorkName(gatePhone: String): String = "${WORK_BUZZ}_$gatePhone"

    internal fun cooldownSyncWorkName(gatePhone: String): String =
        if (gatePhone.isNotBlank()) "${WORK_COOLDOWN_SYNC}_$gatePhone" else WORK_COOLDOWN_SYNC

    internal fun resolveSyncQueue(
        delaySeconds: Long,
        policy: ExistingWorkPolicy,
        gatePhone: String = ""
    ): Pair<String, ExistingWorkPolicy> = if (delaySeconds > 0L) {
        val effectivePolicy = if (policy == ExistingWorkPolicy.APPEND_OR_REPLACE) {
            ExistingWorkPolicy.APPEND_OR_REPLACE
        } else {
            ExistingWorkPolicy.REPLACE
        }
        cooldownSyncWorkName(gatePhone) to effectivePolicy
    } else {
        WORK_SYNC to policy
    }

    internal fun shouldDeferSyncForBuzz(): Boolean {
        if (buzzInFlight.get() <= 0) return false
        syncDeferredDuringBuzz.set(true)
        return true
    }

    internal fun consumeDeferredSync(): Boolean = syncDeferredDuringBuzz.getAndSet(false)

    fun cancelCooldownSync(context: Context, gatePhone: String = "") {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(cooldownSyncWorkName(gatePhone))
    }

    private const val COOLDOWN_DEADLINES_PREFS = "doorking_widget_cooldown_deadlines"

    // Remembers the latest cooldown deadline mirrored onto a gate's widgets, so a late local reset or sync never clears a newer buzz's cooldown.
    fun recordCooldownDeadline(context: Context, gatePhone: String, cooldownUntilMs: Long) {
        if (gatePhone.isBlank()) return
        context.applicationContext.getSharedPreferences(COOLDOWN_DEADLINES_PREFS, Context.MODE_PRIVATE)
            .edit { putLong(gatePhone, cooldownUntilMs.coerceAtLeast(0L)) }
    }

    internal fun recordedCooldownDeadline(context: Context, gatePhone: String): Long =
        context.applicationContext.getSharedPreferences(COOLDOWN_DEADLINES_PREFS, Context.MODE_PRIVATE)
            .getLong(gatePhone, 0L)

    // Seconds a local reset must still wait because a newer buzz extended the cooldown; null when the recorded deadline has passed.
    internal fun localResetWaitSeconds(recordedDeadlineMs: Long, nowMs: Long): Long? {
        val remainingMs = recordedDeadlineMs - nowMs
        return if (remainingMs > 0L) remainingMs / 1_000L + 1L else null
    }

    internal enum class CooldownFollowupAction { RESCHEDULE, CLEAR_AND_SYNC }

    internal suspend fun handleCooldownFollowupGate(
        recordedDeadlineMs: Long,
        nowMs: Long,
        onReschedule: (waitSeconds: Long) -> Unit,
        onClearCooldown: suspend () -> Unit
    ): CooldownFollowupAction {
        val waitSeconds = localResetWaitSeconds(recordedDeadlineMs, nowMs)
        if (waitSeconds != null) {
            onReschedule(waitSeconds)
            return CooldownFollowupAction.RESCHEDULE
        }
        onClearCooldown()
        return CooldownFollowupAction.CLEAR_AND_SYNC
    }

    internal sealed interface CooldownFollowupSchedule {
        data object Cancel : CooldownFollowupSchedule
        data class Enqueue(val delaySeconds: Long, val policy: ExistingWorkPolicy) : CooldownFollowupSchedule
        data object None : CooldownFollowupSchedule
    }

    internal fun resolveCooldownFollowupSchedule(
        tapToActOnly: Boolean,
        recordedDeadlineMs: Long,
        publishStartedAtMs: Long,
        isCooldownFollowup: Boolean
    ): CooldownFollowupSchedule {
        if (tapToActOnly) return CooldownFollowupSchedule.Cancel
        val waitSeconds = localResetWaitSeconds(recordedDeadlineMs, publishStartedAtMs)
        return when {
            waitSeconds != null -> CooldownFollowupSchedule.Enqueue(
                delaySeconds = waitSeconds,
                policy = if (isCooldownFollowup) {
                    ExistingWorkPolicy.APPEND_OR_REPLACE
                } else {
                    ExistingWorkPolicy.REPLACE
                }
            )

            !isCooldownFollowup -> CooldownFollowupSchedule.Cancel

            else -> CooldownFollowupSchedule.None
        }
    }

    // Schedules from the pre-publish clock: a cooldown rendered as "Wait" always gets a reset,
    // even if it expires mid-publish.
    internal suspend fun publishThenResolveFollowup(
        tapToActOnly: Boolean,
        isCooldownFollowup: Boolean,
        clockMs: () -> Long = { System.currentTimeMillis() },
        publish: suspend () -> Unit,
        recordedDeadlineMs: () -> Long
    ): CooldownFollowupSchedule {
        val publishStartedAtMs = clockMs()
        publish()
        return resolveCooldownFollowupSchedule(
            tapToActOnly = tapToActOnly,
            recordedDeadlineMs = recordedDeadlineMs(),
            publishStartedAtMs = publishStartedAtMs,
            isCooldownFollowup = isCooldownFollowup
        )
    }

    internal fun buildSyncWorkDataPairs(delaySeconds: Long, gatePhone: String): Array<Pair<String, Any>> = buildList {
        add(DATA_COOLDOWN_FOLLOWUP to (delaySeconds > 0L))
        if (gatePhone.isNotBlank()) {
            add(DATA_PHONE to gatePhone)
        }
    }.toTypedArray()

    // Never lets a sync with no or shorter cooldown (for example 1812 snapshots) lower an active cooldown deadline.
    internal fun resolveSyncedCooldownSeconds(
        incomingCooldownSeconds: Int,
        recordedDeadlineMs: Long,
        nowMs: Long
    ): Int {
        val remainingRecorded = if (recordedDeadlineMs > nowMs) {
            ((recordedDeadlineMs - nowMs + 999L) / 1_000L).toInt().coerceAtLeast(1)
        } else {
            0
        }
        return maxOf(incomingCooldownSeconds.coerceAtLeast(0), remainingRecorded)
    }

    // Schedules a local-only cooldown reset for tap-to-act gates (no status network fetch); one slot per gate.
    fun enqueueLocalCooldownReset(context: Context, phone: String, delaySeconds: Long) {
        val req = OneTimeWorkRequestBuilder<ResetQuickWidgetCooldownWorker>()
            .setInitialDelay(delaySeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
            .setInputData(workDataOf(DATA_PHONE to phone))
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "${WORK_COOLDOWN_SYNC}_local_$phone",
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    internal data class CooldownResetState(val canBuzz: Boolean, val statusText: String, val statusTone: String)

    // Computes local cooldown reset state for tap-to-act widgets when waiting or disabled.
    internal fun computeTapToActCooldownReset(
        canBuzz: Boolean,
        statusText: String,
        isBusy: Boolean
    ): CooldownResetState? {
        if (isBusy) return null
        if (canBuzz && !statusText.startsWith("Wait ", ignoreCase = true)) return null
        return CooldownResetState(
            canBuzz = true,
            statusText = "Unknown",
            statusTone = GateWidgetSnapshot.TONE_NEUTRAL
        )
    }

    // Rewrites matching tap-to-act quick widget cooldown state locally back to Unknown.
    internal suspend fun resetTapToActQuickWidgetCooldown(context: Context, gatePhone: String): Boolean {
        if (gatePhone.isBlank()) return false
        val widget = GateQuickWidget()
        val ids = runCatchingNonFatal {
            GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
        }.getOrDefault(emptyList())
        var updatedAny = false
        for (glanceId in ids) {
            runCatchingNonFatal {
                var updated = false
                updateAppWidgetState(context, glanceId) { prefs ->
                    if (prefs[GateQuickWidget.KEY_SIGNED_IN] != true) return@updateAppWidgetState
                    if (prefs[GateQuickWidget.KEY_GATE_PHONE] != gatePhone) return@updateAppWidgetState
                    val reset = computeTapToActCooldownReset(
                        canBuzz = prefs[GateQuickWidget.KEY_CAN_BUZZ] != false,
                        statusText = prefs[GateQuickWidget.KEY_STATUS_TEXT].orEmpty(),
                        isBusy = prefs[GateQuickWidget.KEY_BUSY] == true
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
            }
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
        gatePhone: String = ""
    ) {
        val (resolvedName, effectivePolicy) = resolveSyncQueue(delaySeconds, policy, gatePhone)
        val workName = uniqueName ?: resolvedName
        val builder = OneTimeWorkRequestBuilder<SyncGateWidgetWorker>()
            .setInputData(workDataOf(*buildSyncWorkDataPairs(delaySeconds, gatePhone)))
        if (requireNetwork) {
            builder.setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
        }
        if (delaySeconds > 0L) {
            builder.setInitialDelay(delaySeconds, TimeUnit.SECONDS)
        }
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            workName,
            effectivePolicy,
            builder.build()
        )
    }

    fun enqueueBuzz(context: Context, phone: String, relay: Int, relayName: String, unitCode: String) {
        val req = OneTimeWorkRequestBuilder<BuzzGateWidgetWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(
                workDataOf(
                    DATA_PHONE to phone,
                    DATA_RELAY to relay,
                    DATA_RELAY_NAME to relayName,
                    DATA_UNIT_CODE to unitCode
                )
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            buzzWorkName(phone),
            ExistingWorkPolicy.KEEP,
            req
        )
    }

    fun enqueueSingleRelayBuzz(
        context: Context,
        appWidgetId: Int,
        phone: String,
        relay: Int,
        relayName: String,
        unitCode: String
    ) {
        val req = OneTimeWorkRequestBuilder<BuzzSingleRelayWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(
                workDataOf(
                    BuzzSingleRelayWorker.DATA_WIDGET_ID to appWidgetId,
                    BuzzSingleRelayWorker.DATA_PHONE to phone,
                    BuzzSingleRelayWorker.DATA_RELAY to relay,
                    BuzzSingleRelayWorker.DATA_RELAY_NAME to relayName,
                    BuzzSingleRelayWorker.DATA_UNIT_CODE to unitCode
                )
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "doorking_single_relay_buzz_$appWidgetId",
            ExistingWorkPolicy.KEEP,
            req
        )
    }

    suspend fun syncQuickWidgetCooldown(
        context: Context,
        gatePhone: String,
        cooldownUntilMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (gatePhone.isBlank()) return
        val widget = GateQuickWidget()
        val ids = runCatchingNonFatal {
            GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
        }.getOrDefault(emptyList())
        val effectiveDeadlineMs = maxOf(
            cooldownUntilMs.coerceAtLeast(0L),
            recordedCooldownDeadline(context, gatePhone).takeIf { it > nowMs } ?: 0L
        )
        val remainingSec = if (effectiveDeadlineMs > nowMs) {
            ((effectiveDeadlineMs - nowMs + 999L) / 1_000L).toInt().coerceAtLeast(1)
        } else {
            0
        }
        if (effectiveDeadlineMs > nowMs) recordCooldownDeadline(context, gatePhone, effectiveDeadlineMs)
        for (glanceId in ids) {
            runCatchingNonFatal {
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
                        val isTapToAct = prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true
                        prefs[GateQuickWidget.KEY_CAN_BUZZ] = true
                        prefs[GateQuickWidget.KEY_STATUS_TEXT] = if (isTapToAct) "Unknown" else "Ready"
                        prefs[GateQuickWidget.KEY_STATUS_TONE] = if (isTapToAct) {
                            GateWidgetSnapshot.TONE_NEUTRAL
                        } else {
                            GateWidgetSnapshot.TONE_SUCCESS
                        }
                        updated = true
                    }
                }
                if (updated) {
                    widget.update(context, glanceId)
                }
            }
        }
    }

    suspend fun writeSnapshotToAll(context: Context, snapshot: GateWidgetSnapshot) {
        val nowMs = System.currentTimeMillis()
        val recordedDeadlineMs = if (snapshot.signedIn && snapshot.gatePhone.isNotBlank()) {
            recordedCooldownDeadline(context, snapshot.gatePhone)
        } else {
            0L
        }
        val effectiveCooldownSeconds = if (
            snapshot.signedIn &&
            !snapshot.liveRelaysUnavailable &&
            snapshot.statusText != "Offline"
        ) {
            resolveSyncedCooldownSeconds(snapshot.cooldownSeconds, recordedDeadlineMs, nowMs)
        } else {
            snapshot.cooldownSeconds
        }
        val effectiveSnapshot = if (
            effectiveCooldownSeconds > 0 &&
            effectiveCooldownSeconds > snapshot.cooldownSeconds &&
            !snapshot.busy &&
            !snapshot.liveRelaysUnavailable &&
            snapshot.statusText != "Offline"
        ) {
            snapshot.copy(
                canBuzz = false,
                cooldownSeconds = effectiveCooldownSeconds,
                statusText = "Wait ${effectiveCooldownSeconds}s",
                statusTone = GateWidgetSnapshot.TONE_NEUTRAL
            )
        } else {
            snapshot
        }
        val relaysJson = ApiClientFactory.json.encodeToString(effectiveSnapshot.relays)
        val widget = GateQuickWidget()
        val ids = runCatchingNonFatal {
            GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
        }.getOrDefault(emptyList())
        for (glanceId in ids) {
            runCatchingNonFatal {
                updateAppWidgetState(context, glanceId) { prefs ->
                    prefs[GateQuickWidget.KEY_SIGNED_IN] = effectiveSnapshot.signedIn
                    prefs[GateQuickWidget.KEY_GATE_PHONE] = effectiveSnapshot.gatePhone
                    prefs[GateQuickWidget.KEY_GATE_NAME] = effectiveSnapshot.gateName
                    prefs[GateQuickWidget.KEY_SUBTITLE] = effectiveSnapshot.subtitle
                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = effectiveSnapshot.statusText
                    prefs[GateQuickWidget.KEY_STATUS_TONE] = effectiveSnapshot.statusTone
                    prefs[GateQuickWidget.KEY_CAN_BUZZ] = effectiveSnapshot.canBuzz
                    prefs[GateQuickWidget.KEY_BUZZ_RELAY] = effectiveSnapshot.buzzRelay
                    prefs[GateQuickWidget.KEY_BUZZ_RELAY_NAME] = effectiveSnapshot.buzzRelayName
                    prefs[GateQuickWidget.KEY_RELAYS_JSON] = relaysJson
                    prefs[GateQuickWidget.KEY_UNIT_CODE] = effectiveSnapshot.unitCode.orEmpty()
                    prefs[GateQuickWidget.KEY_BUSY] = effectiveSnapshot.busy
                    prefs[GateQuickWidget.KEY_SYSTEM_FAMILY] = effectiveSnapshot.systemFamily
                    prefs[GateQuickWidget.KEY_CONN_TYPE] = effectiveSnapshot.connType
                    prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] = effectiveSnapshot.tapToActOnly
                }
                // Explicit update required after updateAppWidgetState (per glance-appwidget-updates-and-memory).
                widget.update(context, glanceId)
            }
        }
        if (!effectiveSnapshot.signedIn) {
            RelaySingleWidget.clearAll(context)
            GateRelayTileManager.clearAll(context)
        } else if (effectiveSnapshot.liveRelaysUnavailable) {
            GateRelayTileManager.clearGate(context, effectiveSnapshot.gatePhone)
            RelaySingleWidget.markGateUnavailable(context, effectiveSnapshot.gatePhone)
        } else if (effectiveSnapshot.statusText != "Offline") {
            val tileConfigs = effectiveSnapshot.relays.map { entry ->
                GateRelayTileConfig(
                    gatePhone = effectiveSnapshot.gatePhone,
                    gateName = effectiveSnapshot.gateName,
                    relay = entry.relay,
                    relayName = entry.name,
                    unitCode = effectiveSnapshot.unitCode,
                    systemFamily = effectiveSnapshot.systemFamily,
                    connType = effectiveSnapshot.connType,
                    tapToActOnly = effectiveSnapshot.tapToActOnly
                )
            }
            if (tileConfigs.isNotEmpty()) {
                GateRelayTileManager.syncVisibleRelays(context, tileConfigs)
            }
            val incomingUntilMs = if (!snapshot.canBuzz && snapshot.cooldownSeconds > 0) {
                nowMs + snapshot.cooldownSeconds * 1_000L
            } else {
                0L
            }
            val cooldownUntilMs = maxOf(incomingUntilMs, recordedDeadlineMs.takeIf { it > nowMs } ?: 0L)
            if (cooldownUntilMs > nowMs) {
                recordCooldownDeadline(context, effectiveSnapshot.gatePhone, cooldownUntilMs)
            }
            RelaySingleWidget.syncCooldownForGate(
                context = context,
                gatePhone = effectiveSnapshot.gatePhone,
                cooldownUntilMs = cooldownUntilMs,
                tickNowMs = nowMs
            )
        }
        publishWidgetPreviewsOnce(context)
    }

    /**
     * Clears stuck `KEY_BUSY` flags and forces both Glance widget types to rebuild their
     * RemoteViews and PendingIntents (used after `MY_PACKAGE_REPLACED` and on cold start).
     */
    suspend fun resetStuckBusyAndRefreshAll(context: Context, forceClearBusy: Boolean = false) {
        val appCtx = context.applicationContext
        val manager = GlanceAppWidgetManager(appCtx)
        val nowMs = System.currentTimeMillis()

        runCatchingNonFatal {
            val quickWidget = GateQuickWidget()
            val canClearQuickBusy = forceClearBusy ||
                (buzzInFlight.get() == 0 && (nowMs - lastQuickBuzzTapMs.get()) >= QUICK_BUZZ_GRACE_MS)
            if (canClearQuickBusy) {
                val quickIds = runCatchingNonFatal {
                    manager.getGlanceIds(GateQuickWidget::class.java)
                }.getOrDefault(emptyList())
                for (glanceId in quickIds) {
                    runCatchingNonFatal {
                        updateAppWidgetState(appCtx, glanceId) { prefs ->
                            if (prefs[GateQuickWidget.KEY_BUSY] == true) {
                                prefs[GateQuickWidget.KEY_BUSY] = false
                                if (prefs[GateQuickWidget.KEY_STATUS_TEXT] == "Opening…") {
                                    val signedIn = prefs[GateQuickWidget.KEY_SIGNED_IN] == true
                                    val isTapToAct = prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true
                                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = when {
                                        !signedIn -> "Tap refresh"
                                        isTapToAct -> "Unknown"
                                        else -> "Ready"
                                    }
                                    prefs[GateQuickWidget.KEY_STATUS_TONE] = if (signedIn && !isTapToAct) {
                                        GateWidgetSnapshot.TONE_SUCCESS
                                    } else {
                                        GateWidgetSnapshot.TONE_NEUTRAL
                                    }
                                }
                            }
                        }
                    }
                }
            }
            quickWidget.updateAll(appCtx)
        }

        runCatchingNonFatal {
            val singleWidget = RelaySingleWidget()
            val singleIds = runCatchingNonFatal {
                manager.getGlanceIds(RelaySingleWidget::class.java)
            }.getOrDefault(emptyList())
            for (glanceId in singleIds) {
                runCatchingNonFatal {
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
                }
            }
            singleWidget.updateAll(appCtx)
        }
    }

    internal const val QUICK_BUZZ_GRACE_MS = 15_000L

    private suspend fun publishWidgetPreviewsOnce(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        if (!previewsPublished.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val currentVersion = BuildConfig.VERSION_CODE
        val alreadyPublished = try {
            withContext(Dispatchers.IO) {
                runCatchingNonFatal {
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
        val quickOk = try {
            runCatchingNonFatal { manager.setWidgetPreviews(GateQuickWidgetReceiver::class) }.isSuccess
        } catch (ce: CancellationException) {
            previewsPublished.set(false)
            throw ce
        }
        val singleOk = try {
            runCatchingNonFatal { manager.setWidgetPreviews(RelaySingleWidgetReceiver::class) }.isSuccess
        } catch (ce: CancellationException) {
            previewsPublished.set(false)
            throw ce
        }
        if (quickOk && singleOk) {
            withContext(Dispatchers.IO + NonCancellable) {
                runCatchingNonFatal {
                    appContext.getSharedPreferences(PREFS_WIDGET_META, Context.MODE_PRIVATE)
                        .edit { putInt(KEY_PREVIEWS_VERSION_CODE, currentVersion) }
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

private data class CachedQuickWidgetMeta(val gatePhone: String? = null, val tapToActOnly: Boolean? = null)

private suspend fun readCachedQuickWidgetMeta(context: Context): CachedQuickWidgetMeta {
    val ids = runCatchingNonFatal {
        GlanceAppWidgetManager(context).getGlanceIds(GateQuickWidget::class.java)
    }.getOrDefault(emptyList())
    val firstId = ids.firstOrNull() ?: return CachedQuickWidgetMeta()
    val prefs = runCatchingNonFatal {
        getAppWidgetState(context, PreferencesGlanceStateDefinition, firstId)
    }.getOrNull() ?: return CachedQuickWidgetMeta()
    return CachedQuickWidgetMeta(
        gatePhone = prefs[GateQuickWidget.KEY_GATE_PHONE],
        tapToActOnly = prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY]
    )
}

class SyncGateWidgetWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DoorkingApp ?: return Result.failure()
        if (app.startupCrash != null) return Result.failure()
        val isCooldownFollowup = inputData.getBoolean(GateWidgetUpdater.DATA_COOLDOWN_FOLLOWUP, false)
        val followupPhone = inputData.getString(GateWidgetUpdater.DATA_PHONE).orEmpty()
        if (isCooldownFollowup && followupPhone.isNotBlank()) {
            val action = GateWidgetUpdater.handleCooldownFollowupGate(
                recordedDeadlineMs = GateWidgetUpdater.recordedCooldownDeadline(applicationContext, followupPhone),
                nowMs = System.currentTimeMillis(),
                onReschedule = { waitSeconds ->
                    GateWidgetUpdater.enqueueSync(
                        applicationContext,
                        policy = ExistingWorkPolicy.APPEND_OR_REPLACE,
                        requireNetwork = true,
                        delaySeconds = waitSeconds,
                        gatePhone = followupPhone
                    )
                },
                onClearCooldown = {
                    RelaySingleWidget.syncCooldownForGate(applicationContext, followupPhone, 0L)
                    GateWidgetUpdater.syncQuickWidgetCooldown(applicationContext, followupPhone, 0L)
                }
            )
            if (action == GateWidgetUpdater.CooldownFollowupAction.RESCHEDULE) {
                return Result.success()
            }
        }
        if (GateWidgetUpdater.shouldDeferSyncForBuzz()) return Result.success()
        val cachedMeta = readCachedQuickWidgetMeta(applicationContext)
        val snapshot = GateWidgetRepository.fetchSnapshot(
            sessionStorage = app.container.sessionStorage,
            api = app.container.api,
            knownGatePhone = cachedMeta.gatePhone,
            knownTapToActOnly = cachedMeta.tapToActOnly
        )
        if (GateWidgetUpdater.shouldDeferSyncForBuzz()) return Result.success()
        val schedule = GateWidgetUpdater.publishThenResolveFollowup(
            tapToActOnly = snapshot.tapToActOnly,
            isCooldownFollowup = isCooldownFollowup,
            publish = { GateWidgetUpdater.writeSnapshotToAll(applicationContext, snapshot) },
            recordedDeadlineMs = {
                if (snapshot.signedIn && snapshot.gatePhone.isNotBlank()) {
                    GateWidgetUpdater.recordedCooldownDeadline(applicationContext, snapshot.gatePhone)
                } else {
                    0L
                }
            }
        )
        when (schedule) {
            GateWidgetUpdater.CooldownFollowupSchedule.Cancel ->
                GateWidgetUpdater.cancelCooldownSync(applicationContext, snapshot.gatePhone)

            is GateWidgetUpdater.CooldownFollowupSchedule.Enqueue ->
                GateWidgetUpdater.enqueueSync(
                    applicationContext,
                    policy = schedule.policy,
                    requireNetwork = true,
                    delaySeconds = schedule.delaySeconds,
                    gatePhone = snapshot.gatePhone
                )

            GateWidgetUpdater.CooldownFollowupSchedule.None -> Unit
        }
        return Result.success()
    }
}

class BuzzGateWidgetWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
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
        GateWidgetUpdater.buzzInFlight.incrementAndGet()
        try {
            val stored = app.container.sessionStorage.awaitLoaded()
            if (stored.sessionToken.isNullOrBlank() || stored.serverUrl.isBlank()) {
                GateWidgetUpdater.writeSnapshotToAll(applicationContext, GateWidgetSnapshot())
                refreshed = true
                return Result.failure()
            }
            if (GateActionUseCase(app.container.sessionStorage).evaluate() ==
                GateActionDecision.REQUIRES_UNLOCK
            ) {
                val lockIds = runCatchingNonFatal {
                    manager.getGlanceIds(GateQuickWidget::class.java)
                }.getOrDefault(emptyList())
                for (glanceId in lockIds) {
                    runCatchingNonFatal {
                        updateAppWidgetState(applicationContext, glanceId) { prefs ->
                            prefs[GateQuickWidget.KEY_BUSY] = false
                            prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Unlock in app"
                            prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_WARNING
                        }
                        widget.update(applicationContext, glanceId)
                    }
                }
                refreshed = true
                return Result.success()
            }

            // Update widget to "Opening…" concurrently so the HTTP buzz leaves immediately.
            val perfTrace = FirebaseHelper.startTrace(applicationContext, "gate_buzz_e2e")?.apply {
                putAttribute("surface", "widget")
            }
            var traceOutcome = "error"
            val outcome = try {
                coroutineScope {
                    val uiJob = launch {
                        val initialIds = runCatchingNonFatal {
                            manager.getGlanceIds(GateQuickWidget::class.java)
                        }.getOrDefault(emptyList())
                        for (glanceId in initialIds) {
                            runCatchingNonFatal {
                                updateAppWidgetState(applicationContext, glanceId) { prefs ->
                                    prefs[GateQuickWidget.KEY_BUSY] = true
                                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Opening…"
                                    prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_WARNING
                                }
                                widget.update(applicationContext, glanceId)
                            }
                        }
                    }
                    val buzzResult = GateWidgetRepository.buzz(
                        api = app.container.api,
                        gatePhone = phone,
                        relay = relay,
                        relayName = relayName,
                        unitCode = unitCode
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
                FirebaseHelper.logProductEvent(
                    context = applicationContext,
                    eventName = "gate_buzz",
                    params = mapOf("surface" to "widget", "result" to traceOutcome)
                )
            }
            val (statusText, tone) = when (outcome) {
                is WidgetBuzzOutcome.Opened -> outcome.message to GateWidgetSnapshot.TONE_SUCCESS
                is WidgetBuzzOutcome.Failed -> outcome.message.take(28) to GateWidgetSnapshot.TONE_ERROR
            }

            val postBuzzIds = runCatchingNonFatal {
                manager.getGlanceIds(GateQuickWidget::class.java)
            }.getOrDefault(emptyList())
            for (glanceId in postBuzzIds) {
                runCatchingNonFatal {
                    updateAppWidgetState(applicationContext, glanceId) { prefs ->
                        prefs[GateQuickWidget.KEY_BUSY] = false
                        prefs[GateQuickWidget.KEY_STATUS_TEXT] = statusText
                        prefs[GateQuickWidget.KEY_STATUS_TONE] = tone
                    }
                    widget.update(applicationContext, glanceId)
                }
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
                val finalIds = runCatchingNonFatal {
                    manager.getGlanceIds(GateQuickWidget::class.java)
                }.getOrDefault(emptyList())
                val tapToActOnlyForGate = finalIds.any { glanceId ->
                    val prefs = runCatchingNonFatal {
                        getAppWidgetState(applicationContext, PreferencesGlanceStateDefinition, glanceId)
                    }.getOrNull()
                    prefs?.get(GateQuickWidget.KEY_GATE_PHONE) == phone &&
                        prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true
                }
                for (glanceId in finalIds) {
                    runCatchingNonFatal {
                        updateAppWidgetState(applicationContext, glanceId) { prefs ->
                            prefs[GateQuickWidget.KEY_BUSY] = false
                            prefs[GateQuickWidget.KEY_CAN_BUZZ] = remaining == 0
                            prefs[GateQuickWidget.KEY_STATUS_TEXT] = when {
                                remaining > 0 -> "Wait ${remaining}s"
                                prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true -> "Unknown"
                                else -> "Ready"
                            }
                            prefs[GateQuickWidget.KEY_STATUS_TONE] = when {
                                remaining > 0 -> GateWidgetSnapshot.TONE_NEUTRAL
                                prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true -> GateWidgetSnapshot.TONE_NEUTRAL
                                else -> GateWidgetSnapshot.TONE_SUCCESS
                            }
                        }
                        widget.update(applicationContext, glanceId)
                    }
                }
                val mirroredCooldownUntilMs = if (remaining > 0) initialCooldownUntilMs else 0L
                RelaySingleWidget.syncCooldownForGate(
                    context = applicationContext,
                    gatePhone = phone,
                    cooldownUntilMs = mirroredCooldownUntilMs,
                    forceTick = remaining > 0,
                    tickNowMs = nowAfterConfirm
                )
                refreshed = true
                if (remaining > 0 && tapToActOnlyForGate) {
                    GateWidgetUpdater.enqueueLocalCooldownReset(
                        applicationContext,
                        phone = phone,
                        delaySeconds = remaining + 1L
                    )
                } else if (remaining > 0) {
                    GateWidgetUpdater.enqueueSync(
                        applicationContext,
                        policy = ExistingWorkPolicy.REPLACE,
                        requireNetwork = true,
                        delaySeconds = remaining + 1L,
                        gatePhone = phone
                    )
                } else {
                    GateWidgetUpdater.cancelCooldownSync(applicationContext, phone)
                }
            } else {
                // Keep error visible briefly, then recover so updatePeriodMillis="0" never traps red error text.
                val tapToActOnlyForGate = postBuzzIds.any { glanceId ->
                    val prefs = runCatchingNonFatal {
                        getAppWidgetState(applicationContext, PreferencesGlanceStateDefinition, glanceId)
                    }.getOrNull()
                    prefs?.get(GateQuickWidget.KEY_GATE_PHONE) == phone &&
                        prefs[GateQuickWidget.KEY_TAP_TO_ACT_ONLY] == true
                }
                recoverAfterQuickBuzzFailure(
                    tapToActOnly = tapToActOnlyForGate,
                    delayFn = { delay(it) },
                    onResetLocal = {
                        for (glanceId in postBuzzIds) {
                            runCatchingNonFatal {
                                updateAppWidgetState(applicationContext, glanceId) { prefs ->
                                    prefs[GateQuickWidget.KEY_BUSY] = false
                                    prefs[GateQuickWidget.KEY_CAN_BUZZ] = true
                                    prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Unknown"
                                    prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_NEUTRAL
                                }
                                widget.update(applicationContext, glanceId)
                            }
                        }
                    },
                    onEnqueueSync = {
                        GateWidgetUpdater.enqueueSync(
                            applicationContext,
                            policy = ExistingWorkPolicy.REPLACE,
                            requireNetwork = true
                        )
                    }
                )
                refreshed = true
            }
        } finally {
            withContext(NonCancellable) {
                if (!refreshed) {
                    val cleanupIds = runCatchingNonFatal {
                        manager.getGlanceIds(GateQuickWidget::class.java)
                    }.getOrDefault(emptyList())
                    for (glanceId in cleanupIds) {
                        runCatchingNonFatal {
                            updateAppWidgetState(applicationContext, glanceId) { prefs ->
                                prefs[GateQuickWidget.KEY_BUSY] = false
                                prefs[GateQuickWidget.KEY_STATUS_TEXT] = "Tap refresh"
                                prefs[GateQuickWidget.KEY_STATUS_TONE] = GateWidgetSnapshot.TONE_NEUTRAL
                            }
                            widget.update(applicationContext, glanceId)
                        }
                    }
                }
            }
            val remainingInFlight = GateWidgetUpdater.buzzInFlight.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (remainingInFlight == 0) {
                GateWidgetUpdater.lastQuickBuzzTapMs.set(0L)
                if (GateWidgetUpdater.consumeDeferredSync()) {
                    GateWidgetUpdater.enqueueSync(applicationContext, ExistingWorkPolicy.KEEP)
                }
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
            onEnqueueSync: () -> Unit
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
class ResetQuickWidgetCooldownWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val phone = inputData.getString(GateWidgetUpdater.DATA_PHONE).orEmpty()
        if (phone.isBlank()) return Result.failure()
        // A newer buzz may have extended the cooldown after this reset was scheduled: wait for it instead of clearing.
        val waitSeconds = GateWidgetUpdater.localResetWaitSeconds(
            GateWidgetUpdater.recordedCooldownDeadline(applicationContext, phone),
            System.currentTimeMillis()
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
        runCatchingNonFatal {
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
        }
        if (alreadyBusy) return

        GateWidgetUpdater.lastQuickBuzzTapMs.set(System.currentTimeMillis())
        GateWidgetUpdater.enqueueBuzz(context, phone, relay, relayName, unitCode)
        runCatchingNonFatal {
            GateQuickWidget().update(context, glanceId)
        }
    }

    companion object {
        val KEY_PHONE = ActionParameters.Key<String>("phone")
        val KEY_RELAY = ActionParameters.Key<Int>("relay")
        val KEY_RELAY_NAME = ActionParameters.Key<String>("relay_name")
        val KEY_UNIT_CODE = ActionParameters.Key<String>("unit_code")
    }
}
