package com.doorking.gate.wear.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.doorking.gate.wear.WearDoorkingApp
import com.doorking.gate.wear.WearRelayItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class WearWidgetBuzzReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_BUZZ_RELAY) return
        val gatePhone = intent.getStringExtra(EXTRA_GATE_PHONE).orEmpty()
        val relay = intent.getIntExtra(EXTRA_RELAY, -1)
        if (gatePhone.isBlank() || relay < 0) return

        val unitCode = intent.getStringExtra(EXTRA_UNIT_CODE)
        val isPortal = intent.getBooleanExtra(EXTRA_IS_PORTAL, true)
        val relayName = intent.getStringExtra(EXTRA_RELAY_NAME)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? WearDoorkingApp
                if (app != null) {
                    runCatching {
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
                        DoorkingWearWidget().triggerUpdateAll(context.applicationContext)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_BUZZ_RELAY = "com.doorking.gate.wear.ACTION_BUZZ_RELAY"
        private const val EXTRA_GATE_PHONE = "gate_phone"
        private const val EXTRA_RELAY = "relay"
        private const val EXTRA_UNIT_CODE = "unit_code"
        private const val EXTRA_IS_PORTAL = "is_portal"
        private const val EXTRA_RELAY_NAME = "relay_name"

        fun createIntent(context: Context, relay: WearRelayItem): Intent =
            Intent(context, WearWidgetBuzzReceiver::class.java).apply {
                action = ACTION_BUZZ_RELAY
                putExtra(EXTRA_GATE_PHONE, relay.gatePhone)
                putExtra(EXTRA_RELAY, relay.relay)
                putExtra(EXTRA_UNIT_CODE, relay.unitCode)
                putExtra(EXTRA_IS_PORTAL, relay.isPortal)
                putExtra(EXTRA_RELAY_NAME, relay.name)
            }
    }
}
