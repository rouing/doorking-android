package com.doorking.gate.wear.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.remote.creation.compose.action.rememberPendingIntentAction
import androidx.compose.remote.creation.compose.layout.RemoteAlignment
import androidx.compose.remote.creation.compose.layout.RemoteArrangement
import androidx.compose.remote.creation.compose.layout.RemoteColumn
import androidx.compose.remote.creation.compose.layout.RemoteComposable
import androidx.compose.remote.creation.compose.layout.RemoteRow
import androidx.compose.remote.creation.compose.modifier.RemoteModifier
import androidx.compose.remote.creation.compose.modifier.fillMaxSize
import androidx.compose.remote.creation.compose.modifier.padding
import androidx.compose.remote.creation.compose.state.rc
import androidx.compose.remote.creation.compose.state.rdp
import androidx.compose.remote.creation.compose.state.rs
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.glance.wear.GlanceWearWidget
import androidx.glance.wear.WearWidgetBrush
import androidx.glance.wear.WearWidgetData
import androidx.glance.wear.WearWidgetDocument
import androidx.glance.wear.color
import androidx.glance.wear.core.ContainerInfo
import androidx.glance.wear.core.WearWidgetParams
import androidx.wear.compose.remote.material3.RemoteButton
import androidx.wear.compose.remote.material3.RemoteText
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.wear.SharedPreferencesWearSnapshotCache
import com.doorking.gate.wear.WearDoorkingApp
import com.doorking.gate.wear.WearGateSnapshot
import com.doorking.gate.wear.WearRelayItem
import com.doorking.gate.wear.ui.WearMainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val wearWidgetUpdateMutex = Mutex()

suspend fun updateWearWidgetSerialized(context: Context) {
    wearWidgetUpdateMutex.withLock {
        runCatchingNonFatal {
            DoorkingWearWidget().triggerUpdateAll(context.applicationContext)
        }
    }
}

class DoorkingWearWidget : GlanceWearWidget() {

    override suspend fun provideWidgetData(context: Context, params: WearWidgetParams): WearWidgetData {
        val snapshot = withContext(Dispatchers.IO) {
            val app = context.applicationContext as? WearDoorkingApp
            app?.snapshotCache?.read() ?: SharedPreferencesWearSnapshotCache(context).read()
        }
        val isLarge = params.containerType == ContainerInfo.CONTAINER_TYPE_LARGE
        return WearWidgetDocument(
            background = WearWidgetBrush.color(Color(0xFF12161D).rc)
        ) {
            DoorkingWearWidgetContent(
                snapshot = snapshot,
                isLarge = isLarge
            )
        }
    }
}

@RemoteComposable
@Composable
fun DoorkingWearWidgetContent(snapshot: WearGateSnapshot, isLarge: Boolean) {
    val openAppAction = rememberPendingIntentAction { ctx ->
        val intent = Intent(ctx, WearMainActivity::class.java)
        PendingIntent.getActivity(
            ctx,
            REQ_OPEN_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    if (!snapshot.linked || snapshot.relays.isEmpty()) {
        val subtitle = when {
            !snapshot.linked -> "Pair on phone"
            snapshot.relaysUnavailableReason.isNotBlank() -> "Unavailable"
            else -> "No relays"
        }
        RemoteColumn(
            modifier = RemoteModifier
                .fillMaxSize()
                .padding(if (isLarge) 12.rdp else 6.rdp),
            verticalArrangement = RemoteArrangement.Center,
            horizontalAlignment = RemoteAlignment.CenterHorizontally
        ) {
            RemoteText(
                text = "DoorKing Gate".rs,
                color = Color(0xFFE6EBF2).rc
            )
            if (isLarge) {
                RemoteText(
                    text = subtitle.rs,
                    color = Color(0xFFAAB4C2).rc,
                    modifier = RemoteModifier.padding(top = 4.rdp)
                )
            }
            RemoteButton(
                onClick = openAppAction,
                modifier = RemoteModifier.padding(top = 6.rdp)
            ) {
                RemoteText(text = if (isLarge) "Open App".rs else "Pair".rs)
            }
        }
        return
    }

    val gateTitle = snapshot.gateName.ifBlank { "DoorKing Gate" }.take(20)
    val statusLine = snapshot.statusText.ifBlank { "Ready" }.take(20)

    if (!isLarge) {
        val primaryRelay = snapshot.relays.first()
        val buzzPrimary = createBuzzAction(primaryRelay, REQ_BUZZ_BASE)
        RemoteColumn(
            modifier = RemoteModifier
                .fillMaxSize()
                .padding(6.rdp),
            verticalArrangement = RemoteArrangement.Center,
            horizontalAlignment = RemoteAlignment.CenterHorizontally
        ) {
            RemoteText(
                text = gateTitle.rs,
                color = Color(0xFFAAB4C2).rc
            )
            RemoteButton(
                onClick = buzzPrimary,
                modifier = RemoteModifier.padding(top = 4.rdp)
            ) {
                RemoteText(text = primaryRelay.name.take(14).rs)
            }
        }
        return
    }

    val visibleRelays = snapshot.relays.take(2)
    RemoteColumn(
        modifier = RemoteModifier
            .fillMaxSize()
            .padding(10.rdp),
        verticalArrangement = RemoteArrangement.Center,
        horizontalAlignment = RemoteAlignment.CenterHorizontally
    ) {
        RemoteText(
            text = gateTitle.rs,
            color = Color(0xFFE6EBF2).rc
        )
        RemoteText(
            text = statusLine.rs,
            color = Color(0xFF96CCFF).rc,
            modifier = RemoteModifier.padding(top = 2.rdp)
        )
        RemoteRow(
            horizontalArrangement = RemoteArrangement.spacedBy(6.rdp),
            verticalAlignment = RemoteAlignment.CenterVertically,
            modifier = RemoteModifier.padding(top = 6.rdp)
        ) {
            visibleRelays.forEachIndexed { idx, relay ->
                RemoteButton(
                    onClick = createBuzzAction(relay, REQ_BUZZ_BASE + idx)
                ) {
                    RemoteText(text = relay.name.take(12).rs)
                }
            }
        }
        RemoteButton(
            onClick = openAppAction,
            modifier = RemoteModifier.padding(top = 6.rdp)
        ) {
            RemoteText(text = "Open App".rs)
        }
    }
}

@RemoteComposable
@Composable
private fun createBuzzAction(relay: WearRelayItem, requestCode: Int) = rememberPendingIntentAction { ctx ->
    val intent = WearWidgetBuzzReceiver.createIntent(ctx, relay)
    PendingIntent.getBroadcast(
        ctx,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

private const val REQ_OPEN_APP = 200
private const val REQ_BUZZ_BASE = 201
