package com.doorking.gate.wear.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.foundation.rememberAmbientModeManager
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation3.rememberSwipeDismissableSceneStrategy
import com.doorking.gate.wear.WearDoorkingApp

class WearMainActivity : ComponentActivity() {

    private var obscuredForPrivacy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as WearDoorkingApp
        setContent {
            CompositionLocalProvider(LocalAmbientModeManager provides rememberAmbientModeManager()) {
                WearDoorkingTheme {
                    WearAppRoot(app = app, obscuredForPrivacy = obscuredForPrivacy)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        obscuredForPrivacy = false
    }

    override fun onPause() {
        obscuredForPrivacy = true
        super.onPause()
    }
}

@Composable
private fun WearAppRoot(app: WearDoorkingApp, obscuredForPrivacy: Boolean) {
    val factory = remember(app) { WearGateViewModel.factory(app) }
    val vm: WearGateViewModel = viewModel(factory = factory)
    val state by vm.uiState.collectAsStateWithLifecycle()
    val isInAmbientMode = LocalAmbientModeManager.current?.currentAmbientMode is AmbientMode.Ambient
    val backStack = rememberNavBackStack(WearHomeRoute)

    AppScaffold {
        NavDisplay(
            backStack = backStack,
            onBack = {
                if (backStack.size > 1) {
                    backStack.removeLastOrNull()
                }
            },
            sceneStrategy = rememberSwipeDismissableSceneStrategy(),
            entryProvider = entryProvider {
                entry<WearHomeRoute> {
                    WearHomeScreen(
                        state = state,
                        cooldownStateFlow = vm.cooldownState,
                        onRequestSync = vm::requestSyncFromPhone,
                        onBuzzRelay = vm::buzz,
                        onRefresh = vm::refresh,
                        onOpenEntryCode = { backStack.add(WearEntryCodeRoute) },
                        onOpenActivity = { backStack.add(WearActivityRoute) },
                        onDismissConfirmation = vm::dismissConfirmation
                    )
                }
                entry<WearEntryCodeRoute> {
                    WearEntryCodeScreen(
                        entryCode = if (obscuredForPrivacy || isInAmbientMode || state.phoneLocked) {
                            ""
                        } else {
                            state.snapshot.entryCode
                        },
                        unitLabel = state.snapshot.unitLabel,
                        onBack = { backStack.removeLastOrNull() }
                    )
                }
                entry<WearActivityRoute> {
                    WearActivityScreen(
                        activity = state.activity,
                        onBack = { backStack.removeLastOrNull() }
                    )
                }
            }
        )
    }
}
