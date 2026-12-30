package com.doorking.gate.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.tile.GateRelayTileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Rebuilds Jetpack Glance home-screen widget RemoteViews/PendingIntents and reconciles
 * Quick Settings tile components immediately after an app update (`MY_PACKAGE_REPLACED`).
 */
class AppUpdatedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (!isPackageReplacedAction(intent?.action)) return
        val appCtx = context.applicationContext
        runCatchingNonFatal { GateWidgetUpdater.enqueueSync(appCtx) }
        val appScope = (appCtx as? DoorkingApp)?.appScope ?: return
        val pendingResult = goAsync()
        appScope.launch(Dispatchers.IO) {
            try {
                withTimeoutOrNull(RECONCILE_TIMEOUT_MS) {
                    runCatchingNonFatal {
                        GateWidgetUpdater.resetStuckBusyAndRefreshAll(
                            context = appCtx,
                            forceClearBusy = true
                        )
                    }
                    runCatchingNonFatal {
                        GateRelayTileManager.reconcileSavedSlots(appCtx)
                    }
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    internal companion object {
        const val RECONCILE_TIMEOUT_MS = 6_000L

        internal fun isPackageReplacedAction(action: String?): Boolean = action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}
