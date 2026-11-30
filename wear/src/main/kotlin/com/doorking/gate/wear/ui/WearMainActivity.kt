package com.doorking.gate.wear.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation3.rememberSwipeDismissableSceneStrategy
import com.doorking.gate.wear.WearDoorkingApp

class WearMainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as WearDoorkingApp
        setContent {
            WearDoorkingTheme {
                WearAppRoot(app = app)
            }
        }
    }
}

@Composable
private fun WearAppRoot(app: WearDoorkingApp) {
    val factory = remember(app) { WearGateViewModel.factory(app) }
    val vm: WearGateViewModel = viewModel(factory = factory)
    val state by vm.uiState.collectAsStateWithLifecycle()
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
                        onDismissConfirmation = vm::dismissConfirmation,
                    )
                }
                entry<WearEntryCodeRoute> {
                    WearEntryCodeScreen(
                        entryCode = state.snapshot.entryCode,
                        unitLabel = state.snapshot.unitLabel,
                        onBack = { backStack.removeLastOrNull() },
                    )
                }
                entry<WearActivityRoute> {
                    WearActivityScreen(
                        activity = state.activity,
                        onBack = { backStack.removeLastOrNull() },
                    )
                }
            },
        )
    }
}
