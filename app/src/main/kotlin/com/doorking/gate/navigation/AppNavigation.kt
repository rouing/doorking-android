package com.doorking.gate.navigation

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.doorking.gate.AppContainer
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.feature.auth.AcceptInviteScreen
import com.doorking.gate.feature.auth.ForcedPasswordChangeScreen
import com.doorking.gate.feature.auth.ParsedConfigureLink
import com.doorking.gate.feature.auth.SignInScreen
import com.doorking.gate.feature.gates.GatePickerScreen
import com.doorking.gate.feature.portal.ResidentPortalScreen
import com.doorking.gate.feature.staff.StaffGateShell

/** Type-safe Navigation 3 top-level destinations. */
sealed interface AppRoute {
    data object Splash : AppRoute
    data object SignIn : AppRoute
    data class AcceptInvite(val serverUrl: String, val token: String) : AppRoute
    data object ForcedPasswordChange : AppRoute
    data object GatePicker : AppRoute
    data object AccountSettings : AppRoute
    data class ResidentPortal(val gatePhone: String) : AppRoute
    data class StaffGate(val gatePhone: String) : AppRoute
}

sealed interface BootstrapState {
    data object Loading : BootstrapState
    data class Ready(val startRoute: AppRoute, val session: SessionResponse?) : BootstrapState
    data class OfflineError(val message: String) : BootstrapState
}

sealed interface GoogleSsoOutcome {
    data class SignedIn(val session: SessionResponse) : GoogleSsoOutcome
    data object Cancelled : GoogleSsoOutcome
    data object FallbackToBrowser : GoogleSsoOutcome
}

data class PendingServerSwitch(val currentServerUrl: String, val targetLink: ParsedConfigureLink)

internal data class PendingSsoState(val verifier: String, val serverOrigin: String, val createdAtMs: Long)

/**
 * Coordinates app startup session bootstrap, password / passkey / SSO sign-in, forced password changes,
 * passkey step-up verification, and global `401` / `403` auth events.
 */

@Composable
fun DoorkingNavRoot(
    container: AppContainer,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    val factory = remember(container) { SessionBootstrapViewModel.factory(container) }
    val vm: SessionBootstrapViewModel = viewModel(factory = factory)
    val bootstrap by vm.bootstrap.collectAsStateWithLifecycle()
    val ssoError by vm.ssoError.collectAsStateWithLifecycle()
    val pendingServerSwitch by vm.pendingServerSwitch.collectAsStateWithLifecycle()
    val configureNotice by vm.configureNotice.collectAsStateWithLifecycle()
    val storedAuth by container.sessionStorage.state.collectAsStateWithLifecycle()
    val pendingStepUp by container.stepUpCoordinator.pending.collectAsStateWithLifecycle()
    val backStack = remember { mutableStateListOf<AppRoute>(AppRoute.Splash) }
    val currentSession = (bootstrap as? BootstrapState.Ready)?.session

    ReportDrawnWhen { bootstrap !is BootstrapState.Loading }

    LaunchedEffect(configureNotice) {
        val msg = configureNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearConfigureNotice()
    }

    LaunchedEffect(bootstrap) {
        when (val state = bootstrap) {
            BootstrapState.Loading -> {
                if (backStack.lastOrNull() != AppRoute.Splash) {
                    backStack.clear()
                    backStack.add(AppRoute.Splash)
                }
            }

            is BootstrapState.Ready -> {
                if (backStack.lastOrNull() != state.startRoute) {
                    backStack.clear()
                    backStack.add(state.startRoute)
                }
            }

            is BootstrapState.OfflineError -> Unit
        }
    }

    if (currentSession?.loggedIn == true) {
        LaunchedEffect(currentSession.user) {
            FirebaseHelper.registerCurrentDevice(
                context = container.appContext,
                api = container.api,
                sessionStorage = container.sessionStorage
            )
            vm.ensureBiometricKeyRegistered(container.appContext)
        }
    }

    pendingStepUp?.let { pending ->
        StepUpConfirmationDialog(
            pending = pending,
            biometricKeyId = storedAuth.biometricKeyId,
            onRequestBiometricChallenge = { vm.requestBiometricStepUpChallenge() },
            onSubmitBiometricSignature = { keyId, challenge, sig ->
                vm.submitSignedBiometricStepUp(keyId, challenge, sig)
            },
            onConfirmPasskey = { ctx ->
                vm.completePasskeyStepUp(ctx).also {
                    if (it.getOrDefault(false)) vm.ensureBiometricKeyRegistered(container.appContext)
                }
            },
            onConfirmPassword = { pw ->
                vm.completePasswordStepUp(pw).also {
                    if (it.getOrDefault(false)) vm.ensureBiometricKeyRegistered(container.appContext)
                }
            },
            onResolve = container.stepUpCoordinator::resolve
        )
    }

    val switchRequest = pendingServerSwitch
    if (switchRequest != null) {
        val oldHost = switchRequest.currentServerUrl
            .removePrefix("https://")
            .removePrefix("http://")
            .ifBlank { "your current server" }
        val newHost = switchRequest.targetLink.serverUrl
            .removePrefix("https://")
            .removePrefix("http://")
        AlertDialog(
            onDismissRequest = vm::dismissPendingServerSwitch,
            title = { Text("Switch DoorKing server?") },
            text = {
                Text(
                    "You are currently signed in to $oldHost. Switching will sign you out of $oldHost and connect DoorKing Gate to $newHost."
                )
            },
            confirmButton = {
                Button(onClick = vm::confirmPendingServerSwitch) {
                    Text("Switch server")
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissPendingServerSwitch) {
                    Text("Cancel")
                }
            }
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (bootstrap is BootstrapState.OfflineError) {
            val msg = (bootstrap as BootstrapState.OfflineError).message
            Scaffold { padding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .consumeWindowInsets(padding)
                        .padding(padding)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ErrorBanner(message = msg)
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(onClick = vm::refreshSession, modifier = Modifier.weight(1f)) {
                            Text("Retry")
                        }
                        OutlinedButton(onClick = vm::signOut, modifier = Modifier.weight(1f)) {
                            Text("Sign in")
                        }
                    }
                }
            }
        } else {
            NavDisplay(
                backStack = backStack,
                onBack = {
                    if (backStack.size > 1) backStack.removeLastOrNull()
                },
                entryProvider = { key ->
                    when (key) {
                        AppRoute.Splash -> NavEntry(key) {
                            FullScreenLoading(label = "Connecting to DoorKing…")
                        }

                        AppRoute.SignIn -> NavEntry(key) {
                            SignInScreen(
                                initialServerUrl = storedAuth.serverUrl,
                                initialSessionInfo = currentSession,
                                externalError = ssoError,
                                onClearExternalError = vm::clearSsoError,
                                onServerUrlChanged = vm::onServerUrlEdited,
                                onProbeServer = vm::probeServer,
                                onSignInPassword = vm::signInPassword,
                                onSignInPasskey = vm::signInPasskey,
                                onRequestPasswordReset = vm::requestPasswordReset,
                                onStartSso = vm::startSso,
                                onSignInGoogleNative = vm::signInWithGoogleNative,
                                onStartSocial = { url, providerId -> vm.startSocial(url, providerId) },
                                onSignInSocialGoogleNative = { url, providerId, ctx ->
                                    vm.signInWithSocialGoogleNative(url, providerId, ctx)
                                },
                                onFirstSetup = vm::completeFirstSetup,
                                onLookupAuth = vm::lookupAuth
                            )
                        }

                        is AppRoute.AcceptInvite -> NavEntry(key) {
                            AcceptInviteScreen(
                                serverUrl = key.serverUrl,
                                token = key.token,
                                signedInUser = currentSession?.takeIf { it.loggedIn }?.user,
                                externalError = ssoError,
                                onClearExternalError = vm::clearSsoError,
                                onCheckInvite = vm::checkInvite,
                                onAcceptInvite = vm::acceptInvite,
                                onLoadSocialProviders = vm::fetchSocialProvidersForInvite,
                                onStartSocial = { url, providerId, invite ->
                                    vm.startSocial(url, providerId, invite = invite)
                                },
                                onSignInSocialGoogleNative = { url, providerId, invite, ctx ->
                                    vm.signInWithSocialGoogleNative(url, providerId, ctx, invite = invite)
                                },
                                onRegisterPasskey = { ctx -> vm.registerPasskeyAfterInvite(ctx) },
                                onEnableBiometricLock = vm::enableBiometricLock,
                                onComplete = vm::completeInviteOnboarding,
                                onCancel = vm::cancelInvite
                            )
                        }

                        AppRoute.ForcedPasswordChange -> NavEntry(key) {
                            ForcedPasswordChangeScreen(
                                username = currentSession?.user.orEmpty(),
                                onChangePassword = vm::changePassword,
                                onSignOut = vm::signOut
                            )
                        }

                        AppRoute.GatePicker -> NavEntry(key) {
                            GatePickerScreen(
                                container = container,
                                session = currentSession,
                                themeMode = storedAuth.themeMode,
                                onCycleTheme = vm::cycleThemeMode,
                                onOpenAccountSettings = {
                                    if (backStack.lastOrNull() != AppRoute.AccountSettings) {
                                        backStack.add(AppRoute.AccountSettings)
                                    }
                                },
                                onGateOpened = vm::onGateSelected,
                                onSignOut = vm::signOut,
                                snackbarHostState = snackbarHostState
                            )
                        }

                        AppRoute.AccountSettings -> NavEntry(key) {
                            StandaloneUserSettingsScreen(
                                container = container,
                                session = currentSession,
                                themeMode = storedAuth.themeMode,
                                onSelectTheme = vm::setThemeMode,
                                onBack = {
                                    if (backStack.size > 1) backStack.removeLastOrNull()
                                },
                                onSignOut = vm::signOut,
                                snackbarHostState = snackbarHostState
                            )
                        }

                        is AppRoute.ResidentPortal -> NavEntry(key) {
                            ResidentPortalScreen(
                                container = container,
                                gatePhone = key.gatePhone,
                                session = currentSession,
                                themeMode = storedAuth.themeMode,
                                onSelectTheme = vm::setThemeMode,
                                onSwitchToStaff = if (currentSession?.isResidentOnly == false) {
                                    { vm.openStaffGate(key.gatePhone) }
                                } else {
                                    null
                                },
                                onSignOut = vm::signOut,
                                snackbarHostState = snackbarHostState
                            )
                        }

                        is AppRoute.StaffGate -> NavEntry(key) {
                            StaffGateShell(
                                container = container,
                                gatePhone = key.gatePhone,
                                session = currentSession,
                                themeMode = storedAuth.themeMode,
                                onSelectTheme = vm::setThemeMode,
                                onSwitchGate = vm::returnToGatePicker,
                                onOpenResidentPortal = { vm.openResidentPortal(key.gatePhone) },
                                onSignOut = vm::signOut,
                                onGateBrandingChanged = { branding ->
                                    vm.updateActiveGateBranding(key.gatePhone, branding)
                                },
                                onGateConnTypeChanged = { connType, capabilities, boardRevision ->
                                    vm.updateActiveGateConnType(key.gatePhone, connType, capabilities, boardRevision)
                                },
                                snackbarHostState = snackbarHostState
                            )
                        }
                    }
                }
            )
        }
        val activeRoute = backStack.lastOrNull()
        val shellOwnsSnackbar = bootstrap is BootstrapState.Ready && (
            activeRoute is AppRoute.ResidentPortal ||
                activeRoute is AppRoute.StaffGate ||
                activeRoute is AppRoute.AccountSettings ||
                activeRoute is AppRoute.GatePicker
            )
        if (!shellOwnsSnackbar) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        }
    }
}
