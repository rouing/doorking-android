package com.doorking.gate.navigation

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.BiometricKeyManager
import com.doorking.gate.core.auth.BiometricUnlockManager
import com.doorking.gate.core.auth.PendingStepUp
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.feature.admin.AccountSettingsScreen
import java.security.Signature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StandaloneUserSettingsScreen(
    container: AppContainer,
    session: SessionResponse?,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onBack: () -> Unit,
    onSignOut: () -> Unit,
    onAccountDeleted: () -> Unit = onSignOut,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    val snackbar = snackbarHostState
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text("User Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(padding)
                .padding(padding)
        ) {
            AccountSettingsScreen(
                api = container.api,
                themeMode = themeMode,
                onSelectTheme = onSelectTheme,
                residentMode = session?.isResidentOnly == true,
                session = session,
                passkeyAuthenticator = container.passkeyAuthenticator,
                sessionStorage = container.sessionStorage,
                socialLinkEvents = container.socialLinkEvents,
                onSwitchToStaff = null,
                onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                onSignOut = onSignOut,
                onAccountDeleted = onAccountDeleted
            )
        }
    }
}

@Composable
internal fun StepUpConfirmationDialog(
    pending: PendingStepUp,
    biometricKeyId: String?,
    onRequestBiometricChallenge: suspend () -> Result<Pair<String, String>>,
    onSubmitBiometricSignature: suspend (keyId: String, challenge: String, signatureBase64: String) -> Result<Boolean>,
    onConfirmPasskey: suspend (Context) -> Result<Boolean>,
    onConfirmPassword: suspend (String) -> Result<Boolean>,
    onResolve: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preparedSignature by remember(pending, biometricKeyId) { mutableStateOf<Signature?>(null) }
    var biometricAvailable by remember(pending, biometricKeyId) { mutableStateOf(false) }

    LaunchedEffect(pending, context, biometricKeyId) {
        val sig = if (biometricKeyId.isNullOrBlank() || BiometricUnlockManager.findFragmentActivity(context) == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                if (BiometricUnlockManager.isStrongBiometricAvailable(context)) {
                    BiometricKeyManager.initSigningCrypto(biometricKeyId)
                } else {
                    null
                }
            }
        }
        preparedSignature = sig
        biometricAvailable = sig != null
    }

    val hasPasskey = pending.error.hasPasskey
    val canUsePassword = pending.error.canUsePassword
    var usePasswordMode by remember(pending, biometricAvailable) {
        mutableStateOf(!biometricAvailable && !hasPasskey && canUsePassword)
    }
    var password by remember(pending) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submitPassword() {
        if (password.isBlank() || busy) return
        busy = true
        error = null
        scope.launch {
            onConfirmPassword(password)
                .onSuccess { ok ->
                    if (ok) onResolve(true) else busy = false
                }
                .onFailure { err ->
                    error = err.message ?: "Password confirmation failed"
                    busy = false
                }
        }
    }

    fun triggerBiometric() {
        val activity = BiometricUnlockManager.findFragmentActivity(context) ?: return
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val cryptoSig = preparedSignature.also { preparedSignature = null }
                ?: BiometricKeyManager.initSigningCrypto(biometricKeyId)
            if (cryptoSig == null) {
                error = "Hardware fingerprint key was reset. Confirm with passkey or password once to re-enable."
                busy = false
                return@launch
            }
            onRequestBiometricChallenge()
                .onFailure { err ->
                    error = err.message ?: "Could not start fingerprint confirmation"
                    busy = false
                }
                .onSuccess { (keyId, challenge) ->
                    BiometricUnlockManager.authenticateWithCrypto(
                        activity = activity,
                        signature = cryptoSig,
                        title = "Confirm it's you",
                        subtitle = "Scan your fingerprint to sign this verification",
                        onSuccess = { unlockedSig ->
                            scope.launch {
                                runCatchingNonFatal { BiometricKeyManager.signChallenge(unlockedSig, challenge) }
                                    .onFailure { err ->
                                        error = err.message ?: "Hardware signing failed"
                                        busy = false
                                    }
                                    .onSuccess { sigB64 ->
                                        onSubmitBiometricSignature(keyId, challenge, sigB64)
                                            .onSuccess { ok -> if (ok) onResolve(true) else busy = false }
                                            .onFailure { err ->
                                                error = err.message ?: "Fingerprint confirmation failed"
                                                busy = false
                                            }
                                    }
                            }
                        },
                        onError = { msg ->
                            error = msg
                            busy = false
                        },
                        onCancelled = {
                            busy = false
                        }
                    )
                }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onResolve(false) },
        icon = { Icon(Icons.Rounded.Fingerprint, contentDescription = null) },
        title = { Text(if (usePasswordMode) "Confirm with password" else "Confirm it's you") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = pending.error.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (usePasswordMode && canUsePassword) {
                    PasswordOutlinedField(
                        value = password,
                        onValueChange = { password = it },
                        label = "Current password",
                        enabled = !busy,
                        onDone = { submitPassword() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (biometricAvailable && hasPasskey && !usePasswordMode) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                onConfirmPasskey(context)
                                    .onSuccess { ok ->
                                        if (ok) onResolve(true) else busy = false
                                    }
                                    .onFailure { err ->
                                        error = err.message ?: "Passkey confirmation failed"
                                        busy = false
                                    }
                            }
                        }
                    ) {
                        Text("Use passkey instead")
                    }
                }
                if ((biometricAvailable || hasPasskey) && canUsePassword) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            error = null
                            usePasswordMode = !usePasswordMode
                        }
                    ) {
                        Text(
                            if (usePasswordMode) {
                                if (biometricAvailable) "Use fingerprint instead" else "Use passkey instead"
                            } else {
                                "Use password instead"
                            }
                        )
                    }
                }
                error?.let { ErrorBanner(it) }
            }
        },
        confirmButton = {
            if (usePasswordMode && canUsePassword) {
                Button(
                    enabled = !busy && password.isNotBlank(),
                    onClick = { submitPassword() }
                ) {
                    if (busy) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Text("Confirm")
                    }
                }
            } else if (biometricAvailable) {
                Button(
                    enabled = !busy,
                    onClick = { triggerBiometric() }
                ) {
                    if (busy) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Text("Confirm with fingerprint")
                    }
                }
            } else if (hasPasskey) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            onConfirmPasskey(context)
                                .onSuccess { ok ->
                                    if (ok) onResolve(true) else busy = false
                                }
                                .onFailure { err ->
                                    error = err.message ?: "Passkey confirmation failed"
                                    busy = false
                                }
                        }
                    }
                ) {
                    if (busy) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Text("Confirm with passkey")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { onResolve(false) }) {
                Text(if (hasPasskey || canUsePassword) "Cancel" else "Close")
            }
        }
    )
}
