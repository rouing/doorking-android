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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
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
import kotlinx.serialization.Serializable

/** Type-safe Navigation 3 top-level destinations. */
@Serializable
sealed interface AppRoute : NavKey {
    @Serializable
    data object Splash : AppRoute

    @Serializable
    data object SignIn : AppRoute

    @Serializable
    data object AcceptInvite : AppRoute

    @Serializable
    data object ForcedPasswordChange : AppRoute

    @Serializable
    data object GatePicker : AppRoute

    @Serializable
    data object AccountSettings : AppRoute

    @Serializable
    data class ResidentPortal(val gatePhone: String) : AppRoute

    @Serializable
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

internal fun syncBackStackRoot(backStack: MutableList<NavKey>, startRoute: AppRoute) {
    if (backStack.firstOrNull() != startRoute) {
        backStack.clear()
        backStack.add(startRoute)
    }
}

// The restored stack is reconciled in an effect, so never hand NavDisplay a stack
// with the wrong root before it runs.
internal fun visibleBackStack(backStack: List<NavKey>, startRoute: AppRoute): List<NavKey> =
    if (backStack.firstOrNull() == startRoute) backStack else listOf(startRoute)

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
    val pendingInvite by vm.pendingInvite.collectAsStateWithLifecycle()
    val configureNotice by vm.configureNotice.collectAsStateWithLifecycle()
    val storedAuth by container.sessionStorage.state.collectAsStateWithLifecycle()
    val pendingStepUp by container.stepUpCoordinator.pending.collectAsStateWithLifecycle()
    val backStack = rememberNavBackStack(AppRoute.Splash)
    val currentSession = (bootstrap as? BootstrapState.Ready)?.session

    ReportDrawnWhen { bootstrap !is BootstrapState.Loading }

    LaunchedEffect(configureNotice) {
        val msg = configureNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearConfigureNotice()
    }

    LaunchedEffect(bootstrap) {
        val state = bootstrap as? BootstrapState.Ready ?: return@LaunchedEffect
        syncBackStackRoot(backStack, state.startRoute)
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
        val isCurrentlySignedIn = !storedAuth.sessionToken.isNullOrBlank() || currentSession?.loggedIn == true
        AlertDialog(
            onDismissRequest = vm::dismissPendingServerSwitch,
            title = { Text("Switch DoorKing server?") },
            text = {
                Text(
                    if (isCurrentlySignedIn) {
                        "You are currently signed in to $oldHost. Switching will sign you out of $oldHost and connect DoorKing Gate to $newHost."
                    } else {
                        "DoorKing Gate is currently configured for $oldHost. Switch to connect to $newHost instead?"
                    }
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
        when (val state = bootstrap) {
            is BootstrapState.OfflineError -> {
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
                        ErrorBanner(message = state.message)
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
            }

            BootstrapState.Loading -> {
                FullScreenLoading(label = "Connecting to DoorKing…")
            }

            is BootstrapState.Ready -> {
                NavDisplay(
                    backStack = visibleBackStack(backStack, state.startRoute),
                    onBack = {
                        if (backStack.size > 1) backStack.removeLastOrNull()
                    },
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator()
                    ),
                    entryProvider = entryProvider {
                        entry<AppRoute.Splash> {
                            FullScreenLoading(label = "Connecting to DoorKing…")
                        }

                        entry<AppRoute.SignIn> {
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

                        entry<AppRoute.AcceptInvite> {
                            val invite = pendingInvite
                            if (invite == null) {
                                LaunchedEffect(Unit) { vm.cancelInvite() }
                                FullScreenLoading(label = "Connecting to DoorKing…")
                            } else {
                                key(invite.serverUrl, invite.token) {
                                    AcceptInviteScreen(
                                        serverUrl = invite.serverUrl,
                                        token = invite.token,
                                        signedInUser = currentSession?.takeIf { it.loggedIn }?.user,
                                        externalError = ssoError,
                                        onClearExternalError = vm::clearSsoError,
                                        onCheckInvite = vm::checkInvite,
                                        onAcceptInvite = vm::acceptInvite,
                                        onLoadSocialProviders = vm::fetchSocialProvidersForInvite,
                                        onStartSocial = { url, providerId, inv ->
                                            vm.startSocial(url, providerId, invite = inv)
                                        },
                                        onSignInSocialGoogleNative = { url, providerId, inv, ctx ->
                                            vm.signInWithSocialGoogleNative(url, providerId, ctx, invite = inv)
                                        },
                                        onRegisterPasskey = { ctx -> vm.registerPasskeyAfterInvite(ctx) },
                                        onEnableBiometricLock = vm::enableBiometricLock,
                                        onComplete = vm::completeInviteOnboarding,
                                        onCancel = vm::cancelInvite
                                    )
                                }
                            }
                        }

                        entry<AppRoute.ForcedPasswordChange> {
                            ForcedPasswordChangeScreen(
                                username = currentSession?.user.orEmpty(),
                                onChangePassword = vm::changePassword,
                                onSignOut = vm::signOut
                            )
                        }

                        entry<AppRoute.GatePicker> {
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

                        entry<AppRoute.AccountSettings> {
                            StandaloneUserSettingsScreen(
                                container = container,
                                session = currentSession,
                                themeMode = storedAuth.themeMode,
                                onSelectTheme = vm::setThemeMode,
                                onBack = {
                                    if (backStack.size > 1) backStack.removeLastOrNull()
                                },
                                onSignOut = vm::signOut,
                                onAccountDeleted = vm::onAccountDeleted,
                                snackbarHostState = snackbarHostState
                            )
                        }

                        entry<AppRoute.ResidentPortal> { key ->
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
                                onAccountDeleted = vm::onAccountDeleted,
                                snackbarHostState = snackbarHostState
                            )
                        }

                        entry<AppRoute.StaffGate> { key ->
                            StaffGateShell(
                                container = container,
                                gatePhone = key.gatePhone,
                                session = currentSession,
                                themeMode = storedAuth.themeMode,
                                onSelectTheme = vm::setThemeMode,
                                onSwitchGate = vm::returnToGatePicker,
                                onOpenResidentPortal = { vm.openResidentPortal(key.gatePhone) },
                                onSignOut = vm::signOut,
                                onAccountDeleted = vm::onAccountDeleted,
                                onGateBrandingChanged = { branding ->
                                    vm.updateActiveGateBranding(key.gatePhone, branding)
                                },
                                onGateConnTypeChanged = { connType, capabilities, boardRevision ->
                                    vm.updateActiveGateConnType(key.gatePhone, connType, capabilities, boardRevision)
                                },
                                onJobFinishedRefreshGate = {
                                    vm.refreshActiveGateSession(key.gatePhone)
                                },
                                snackbarHostState = snackbarHostState
                            )
                        }
                    }
                )
            }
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
