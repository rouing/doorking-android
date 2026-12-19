package com.doorking.gate.wear.widget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.doorking.gate.wear.WearBuzzResult
import com.doorking.gate.wear.WearDoorkingApp
import com.doorking.gate.wear.WearFirebaseHelper
import com.doorking.gate.core.network.isManualRelayRefreshOnly
import com.doorking.gate.wear.WearLoadResult
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WorkManager scheduling entry point for Wear OS Glance widget buzz actions and delayed cooldown
 * refreshes so [WearWidgetBuzzReceiver] never performs network I/O inside `goAsync()`.
 */
object WearWidgetUpdater {
    internal const val WORK_BUZZ = "doorking_wear_widget_buzz"
    internal const val WORK_COOLDOWN_RESET = "doorking_wear_widget_cooldown_reset"

    internal const val DATA_GATE_PHONE = "gate_phone"
    internal const val DATA_RELAY = "relay"
    internal const val DATA_UNIT_CODE = "unit_code"
    internal const val DATA_IS_PORTAL = "is_portal"
    internal const val DATA_RELAY_NAME = "relay_name"

    fun enqueueBuzz(
        context: Context,
        gatePhone: String,
        relay: Int,
        unitCode: String?,
        isPortal: Boolean,
        relayName: String?,
    ) {
        val request = OneTimeWorkRequestBuilder<WearWidgetBuzzWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(
                workDataOf(
                    DATA_GATE_PHONE to gatePhone,
                    DATA_RELAY to relay,
                    DATA_UNIT_CODE to unitCode,
                    DATA_IS_PORTAL to isPortal,
                    DATA_RELAY_NAME to relayName,
                ),
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            WORK_BUZZ,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    fun enqueueCooldownReset(
        context: Context,
        gatePhone: String,
        delaySeconds: Long,
    ) {
        val request = OneTimeWorkRequestBuilder<WearWidgetCooldownResetWorker>()
            .setInitialDelay(delaySeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
            .setInputData(workDataOf(DATA_GATE_PHONE to gatePhone))
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            WORK_COOLDOWN_RESET,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun cancelCooldownReset(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_COOLDOWN_RESET)
    }
}

class WearWidgetBuzzWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? WearDoorkingApp ?: return Result.failure()
        val gatePhone = inputData.getString(WearWidgetUpdater.DATA_GATE_PHONE).orEmpty()
        val relay = inputData.getInt(WearWidgetUpdater.DATA_RELAY, -1)
        if (gatePhone.isBlank() || relay < 0) return Result.failure()

        val unitCode = inputData.getString(WearWidgetUpdater.DATA_UNIT_CODE)?.takeIf { it.isNotBlank() }
        val isPortal = inputData.getBoolean(WearWidgetUpdater.DATA_IS_PORTAL, true)
        val relayName = inputData.getString(WearWidgetUpdater.DATA_RELAY_NAME)?.takeIf { it.isNotBlank() }

        return try {
            val buzzResult = withContext(Dispatchers.IO) {
                app.repository.buzzRelay(
                    gatePhone = gatePhone,
                    relay = relay,
                    unitCode = unitCode,
                    isPortal = isPortal,
                    relayLabel = relayName,
                    surface = "wear_widget",
                )
            }
            runCatching {
                DoorkingWearWidget().triggerUpdateAll(applicationContext)
            }
            if (buzzResult is WearBuzzResult.Opened) {
                val cooldown = buzzResult.cooldownSeconds ?: 0
                if (cooldown > 0) {
                    WearWidgetUpdater.enqueueCooldownReset(
                        context = applicationContext,
                        gatePhone = gatePhone,
                        delaySeconds = cooldown + 1L,
                    )
                } else {
                    WearWidgetUpdater.cancelCooldownReset(applicationContext)
                }
            }
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            WearFirebaseHelper.recordNonFatal(applicationContext, err)
            Result.failure()
        }
    }
}

class WearWidgetCooldownResetWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? WearDoorkingApp ?: return Result.failure()
        val gatePhone = inputData.getString(WearWidgetUpdater.DATA_GATE_PHONE).orEmpty()

        val cached = app.repository.readCachedSnapshot()
        if (cached.tapToActOnly || isManualRelayRefreshOnly(cached.systemFamily, cached.connType)) {
            withContext(Dispatchers.IO) {
                app.repository.clearCooldownIfMatching(gatePhone)
            }
            runCatching {
                DoorkingWearWidget().triggerUpdateAll(applicationContext)
            }
            return Result.success()
        }
        return try {
            val loaded = withContext(Dispatchers.IO) {
                val res = runCatching { app.repository.loadGateData() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                if (res !is WearLoadResult.Loaded) {
                    app.repository.clearCooldownIfMatching(gatePhone)
                }
                res
            }
            runCatching {
                DoorkingWearWidget().triggerUpdateAll(applicationContext)
            }
            if (loaded is WearLoadResult.Loaded &&
                !loaded.snapshot.tapToActOnly &&
                loaded.snapshot.cooldownSeconds > 0
            ) {
                WearWidgetUpdater.enqueueCooldownReset(
                    context = applicationContext,
                    gatePhone = loaded.snapshot.gatePhone,
                    delaySeconds = loaded.snapshot.cooldownSeconds + 1L,
                )
            }
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            WearFirebaseHelper.recordNonFatal(applicationContext, err)
            Result.failure()
        }
    }
}
