package com.doorking.gate.feature.auth

import android.content.Context
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fence
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.doorking.gate.BuildConfig
import com.doorking.gate.core.auth.BiometricUnlockManager
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.InviteCheckResponse
import com.doorking.gate.core.network.PublicSocialProviderInfo
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.navigation.GoogleSsoOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class ParsedInviteLink(val serverUrl: String, val token: String)

data class ParsedConfigureLink(val serverUrl: String, val gateSlug: String?)

data class ParsedSocialCallback(val code: String? = null, val error: String? = null, val linked: String? = null)

private val INVITE_TOKEN_RE = Regex("^[A-Za-z0-9_-]{16,128}$")
private val GATE_SLUG_RE = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
private val SOCIAL_CALLBACK_CODE_RE = Regex("^[A-Za-z0-9_-]{8,128}$")
private val SOCIAL_LINKED_PROVIDER_RE = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")

private fun validateDeepLinkServerOrigin(
    rawServer: String?,
    allowLocalHttp: Boolean,
    rejectQueryOrFragment: Boolean
): String? {
    val serverStr = rawServer?.trim().orEmpty()
    if (
        serverStr.isBlank() ||
        serverStr.startsWith("https:///", ignoreCase = true) ||
        serverStr.startsWith("http:///", ignoreCase = true)
    ) {
        return null
    }
    val authorityPart = serverStr
        .substringAfter("://", "")
        .substringBefore("/")
        .substringBefore("?")
        .substringBefore("#")
    if (authorityPart.contains('@')) return null
    if (rejectQueryOrFragment && (serverStr.contains('?') || serverStr.contains('#'))) return null
    val parsed = serverStr.toHttpUrlOrNull() ?: return null
    if (rejectQueryOrFragment && (parsed.encodedQuery != null || parsed.encodedFragment != null)) return null
    val host = parsed.host.lowercase()
    if (host.isBlank()) return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    val isLocal = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
    if (!parsed.isHttps && !(allowLocalHttp && parsed.scheme == "http" && isLocal)) return null
    val isDefaultPort = (parsed.isHttps && parsed.port == 443) || (!parsed.isHttps && parsed.port == 80)
    val hostPart = if (host.contains(':')) "[$host]" else host
    val portPart = if (isDefaultPort) "" else ":${parsed.port}"
    return "${parsed.scheme}://$hostPart$portPart"
}

/**
 * Validates and parses a `doorking://invite?server=<https://...>&token=<token>` deep link.
 * Rejects non-HTTPS servers (except localhost/10.0.2.2 in debug builds), embedded credentials,
 * and malformed tokens.
 */
fun parseInviteDeepLink(
    rawServer: String?,
    rawToken: String?,
    allowLocalHttp: Boolean = BuildConfig.DEBUG
): ParsedInviteLink? {
    val token = rawToken?.trim().orEmpty()
    if (!INVITE_TOKEN_RE.matches(token)) return null
    val normalizedServer = validateDeepLinkServerOrigin(
        rawServer = rawServer,
        allowLocalHttp = allowLocalHttp,
        rejectQueryOrFragment = false
    ) ?: return null
    return ParsedInviteLink(serverUrl = normalizedServer, token = token)
}

fun parseInviteDeepLink(uri: Uri, allowLocalHttp: Boolean = BuildConfig.DEBUG): ParsedInviteLink? {
    if (uri.scheme != "doorking" || uri.host != "invite") return null
    val path = uri.path.orEmpty()
    if (path.isNotEmpty() && path != "/") return null
    return parseInviteDeepLink(
        rawServer = uri.getQueryParameter("server"),
        rawToken = uri.getQueryParameter("token"),
        allowLocalHttp = allowLocalHttp
    )
}

/**
 * Validates and parses a `doorking://configure?server=<https://...>[&gate=<slug>]` or
 * `doorking://signin?server=<https://...>[&gate=<slug>]` deep link.
 * Requires an HTTPS origin (or localhost/10.0.2.2 when [allowLocalHttp] is enabled) with no
 * embedded credentials, query, or fragment; normalizes to origin without trailing slash and
 * validates optional `gate` against `^[a-z0-9][a-z0-9-]{0,63}$` (lowercased).
 */
fun parseConfigureDeepLink(
    rawServer: String?,
    rawGate: String? = null,
    allowLocalHttp: Boolean = BuildConfig.DEBUG
): ParsedConfigureLink? {
    val normalizedServer = validateDeepLinkServerOrigin(
        rawServer = rawServer,
        allowLocalHttp = allowLocalHttp,
        rejectQueryOrFragment = true
    ) ?: return null
    val gateSlug = if (rawGate == null) {
        null
    } else {
        val lowered = rawGate.trim().lowercase()
        if (lowered.isEmpty()) {
            null
        } else if (!GATE_SLUG_RE.matches(lowered)) {
            return null
        } else {
            lowered
        }
    }
    return ParsedConfigureLink(serverUrl = normalizedServer, gateSlug = gateSlug)
}

internal fun parseConfigureDeepLink(
    rawScheme: String?,
    rawHost: String?,
    rawPath: String?,
    rawServer: String?,
    rawGate: String? = null,
    allowLocalHttp: Boolean = BuildConfig.DEBUG
): ParsedConfigureLink? {
    if (rawScheme != "doorking" || (rawHost != "configure" && rawHost != "signin")) return null
    val path = rawPath.orEmpty()
    if (path.isNotEmpty() && path != "/") return null
    return parseConfigureDeepLink(
        rawServer = rawServer,
        rawGate = rawGate,
        allowLocalHttp = allowLocalHttp
    )
}

fun parseConfigureDeepLink(uri: Uri?, allowLocalHttp: Boolean = BuildConfig.DEBUG): ParsedConfigureLink? {
    if (uri == null) return null
    return parseConfigureDeepLink(
        rawScheme = uri.scheme,
        rawHost = uri.host,
        rawPath = uri.path,
        rawServer = uri.getQueryParameter("server"),
        rawGate = uri.getQueryParameter("gate"),
        allowLocalHttp = allowLocalHttp
    )
}

/**
 * Strictly validates and parses a `doorking://social/callback?code=...`, `?linked=...`, or `?error=...` deep link.
 * Ignores unknown query parameters and rejects non-matching schemes, hosts, paths, or malformed values.
 */
fun parseSocialCallbackDeepLink(
    rawScheme: String?,
    rawHost: String?,
    rawPath: String?,
    rawCode: String?,
    rawError: String?,
    rawLinked: String? = null
): ParsedSocialCallback? {
    if (rawScheme != "doorking" || rawHost != "social" || rawPath != "/callback") return null
    val err = rawError?.trim()?.takeIf { it.isNotEmpty() }?.take(320)
    val rawTrimmedLinked = rawLinked?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val validLinked = if (rawTrimmedLinked != null) {
        if (!SOCIAL_LINKED_PROVIDER_RE.matches(rawTrimmedLinked)) {
            if (err == null && rawCode.isNullOrBlank()) return null else null
        } else {
            rawTrimmedLinked
        }
    } else {
        null
    }
    val rawTrimmedCode = rawCode?.trim()?.takeIf { it.isNotEmpty() }
    val validCode = if (rawTrimmedCode != null) {
        if (!SOCIAL_CALLBACK_CODE_RE.matches(rawTrimmedCode)) {
            if (err == null && validLinked == null) return null else null
        } else {
            rawTrimmedCode
        }
    } else {
        null
    }
    if (validCode == null && err == null && validLinked == null) return null
    return ParsedSocialCallback(code = validCode, error = err, linked = validLinked)
}

fun parseSocialCallbackDeepLink(uri: Uri?): ParsedSocialCallback? {
    if (uri == null) return null
    return parseSocialCallbackDeepLink(
        rawScheme = uri.scheme,
        rawHost = uri.host,
        rawPath = uri.path,
        rawCode = uri.getQueryParameter("code"),
        rawError = uri.getQueryParameter("error"),
        rawLinked = uri.getQueryParameter("linked")
    )
}

private enum class InviteOnboardingStep {
    CREATE_PASSWORD,
    PASSKEY_SETUP,
    BIOMETRIC_LOCK
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AcceptInviteScreen(
    serverUrl: String,
    token: String,
    signedInUser: String? = null,
    externalError: String? = null,
    onClearExternalError: () -> Unit = {},
    onCheckInvite: suspend (serverUrl: String, token: String) -> Result<InviteCheckResponse>,
    onAcceptInvite: suspend (serverUrl: String, token: String, password: String) -> Result<SessionResponse>,
    onLoadSocialProviders: suspend (serverUrl: String) -> List<PublicSocialProviderInfo> = { emptyList() },
    onStartSocial: suspend (serverUrl: String, providerId: String, invite: String) -> Result<String> = { _, _, _ ->
        Result.failure(UnsupportedOperationException("Social sign-in is unavailable"))
    },
    onSignInSocialGoogleNative: suspend (
        serverUrl: String,
        providerId: String,
        invite: String,
        activityContext: Context
    ) -> Result<GoogleSsoOutcome> = { _, _, _, _ ->
        Result.success(GoogleSsoOutcome.FallbackToBrowser)
    },
    onRegisterPasskey: suspend (activityContext: Context) -> Result<Boolean>,
    onEnableBiometricLock: suspend () -> Unit,
    onComplete: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val biometricAvailable by produceState(initialValue = false, context) {
        value = withContext(Dispatchers.IO) { BiometricUnlockManager.isAvailable(context) }
    }
    val requiresSignOutConfirm = !signedInUser.isNullOrBlank()
    var confirmedSignOut by remember(serverUrl, token, signedInUser) { mutableStateOf(!requiresSignOutConfirm) }
    var checking by remember(serverUrl, token) { mutableStateOf(true) }
    var inviteInfo by remember(serverUrl, token) { mutableStateOf<InviteCheckResponse?>(null) }
    var socialProviders by remember(serverUrl, token) { mutableStateOf<List<PublicSocialProviderInfo>>(emptyList()) }
    var step by remember(serverUrl, token) { mutableStateOf(InviteOnboardingStep.CREATE_PASSWORD) }
    var passkeySaved by remember(serverUrl, token) { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPasswords by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val inviteHost = serverUrl.removePrefix("https://").removePrefix("http://")

    fun advanceFromPasskeyStep() {
        error = null
        if (biometricAvailable) {
            step = InviteOnboardingStep.BIOMETRIC_LOCK
        } else {
            onComplete()
        }
    }

    if (!confirmedSignOut && step == InviteOnboardingStep.CREATE_PASSWORD) {
        AlertDialog(
            onDismissRequest = onCancel,
            title = { Text("Sign out to accept invitation?") },
            text = {
                Text(
                    "You are currently signed in as $signedInUser. Continuing with this invitation from " +
                        "$inviteHost will sign out your current account when you accept it."
                )
            },
            confirmButton = {
                Button(onClick = { confirmedSignOut = true }) {
                    Text("Sign out & continue")
                }
            },
            dismissButton = {
                TextButton(onClick = onCancel) {
                    Text("Cancel")
                }
            }
        )
    }

    if (confirmedSignOut) {
        LaunchedEffect(serverUrl, token) {
            checking = true
            error = null
            socialProviders = emptyList()
            onCheckInvite(serverUrl, token)
                .onSuccess { info ->
                    inviteInfo = info
                    if (info.isResident && info.allowSocialLogin) {
                        socialProviders = runCatchingNonFatal { onLoadSocialProviders(serverUrl) }
                            .getOrDefault(emptyList())
                    }
                    checking = false
                }
                .onFailure { err ->
                    error = err.message ?: "This invitation link is invalid or expired."
                    checking = false
                }
        }
    }

    suspend fun launchBrowserSocialInvite(provider: PublicSocialProviderInfo) {
        onStartSocial(serverUrl, provider.id, token)
            .onSuccess { authUrl ->
                if (!isValidExternalBrowserUrl(authUrl)) {
                    error = "Server returned an invalid sign-in URL."
                } else {
                    runCatchingNonFatal {
                        launchPinnedCustomTab(context, authUrl)
                    }.onFailure { err ->
                        error = err.message ?: "Could not open browser for ${provider.name}"
                    }
                }
            }
            .onFailure { err ->
                error = err.message ?: "Social sign-in failed"
            }
    }

    val triggerSocialInvite: (PublicSocialProviderInfo) -> Unit = { provider ->
        if (!busy) {
            busy = true
            error = null
            onClearExternalError()
            scope.launch {
                try {
                    if (provider.kind.equals("google", ignoreCase = true) && !provider.googleClientId.isNullOrBlank()) {
                        onSignInSocialGoogleNative(serverUrl, provider.id, token, context)
                            .onSuccess { outcome ->
                                when (outcome) {
                                    is GoogleSsoOutcome.SignedIn -> Unit
                                    GoogleSsoOutcome.Cancelled -> Unit
                                    GoogleSsoOutcome.FallbackToBrowser -> launchBrowserSocialInvite(provider)
                                }
                            }
                            .onFailure { err ->
                                error = err.message ?: "Google sign-in failed"
                            }
                    } else {
                        launchBrowserSocialInvite(provider)
                    }
                } finally {
                    busy = false
                }
            }
        }
    }

    val submit: () -> Unit = {
        val problem = validateNewPassword(password, confirmPassword)
        if (problem != null) {
            error = problem
        } else if (!busy) {
            busy = true
            error = null
            scope.launch {
                onAcceptInvite(serverUrl, token, password)
                    .onSuccess {
                        busy = false
                        error = null
                        step = InviteOnboardingStep.PASSKEY_SETUP
                    }
                    .onFailure { err ->
                        error = err.message ?: "Could not activate account"
                        busy = false
                    }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (step == InviteOnboardingStep.CREATE_PASSWORD) {
                        IconButton(onClick = onCancel, enabled = !busy) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to sign in")
                        }
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Fence, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            if (step == InviteOnboardingStep.CREATE_PASSWORD) {
                                "Accept invitation"
                            } else {
                                "Secure your account"
                            }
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
                .imePadding()
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                AnimatedContent(
                    targetState = step,
                    label = "invite_onboarding_step"
                ) { currentStep ->
                    when (currentStep) {
                        InviteOnboardingStep.CREATE_PASSWORD -> {
                            SectionCard(
                                title = "Finish setting up your account",
                                tonal = true,
                                trailing = {
                                    StatusPill(
                                        text = inviteHost,
                                        tone = PillTone.NEUTRAL
                                    )
                                }
                            ) {
                                if (checking) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                                        Text("Checking invitation link…", style = MaterialTheme.typography.bodyMedium)
                                    }
                                } else {
                                    val info = inviteInfo
                                    if (info != null) {
                                        val identity = if (info.isResident) {
                                            info.email.ifBlank {
                                                info.username
                                            }
                                        } else {
                                            info.username
                                        }
                                        Text(
                                            text = if (info.isResident) {
                                                "Welcome! You will sign in with $identity. Choose a password (at least 12 characters) to activate your Resident Portal."
                                            } else {
                                                "Your username is $identity. Choose a password (at least 12 characters) to finish setting up your account."
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        PasswordOutlinedField(
                                            value = password,
                                            onValueChange = { password = it },
                                            label = "New password (12+ chars)",
                                            enabled = !busy,
                                            visible = showPasswords,
                                            onToggleVisibility = { showPasswords = !showPasswords },
                                            imeAction = ImeAction.Next,
                                            autofillContentType = ContentType.NewPassword,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        PasswordOutlinedField(
                                            value = confirmPassword,
                                            onValueChange = { confirmPassword = it },
                                            label = "Confirm new password",
                                            enabled = !busy,
                                            visible = showPasswords,
                                            showVisibilityToggle = false,
                                            imeAction = ImeAction.Done,
                                            onDone = submit,
                                            autofillContentType = ContentType.NewPassword,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    val shownError = error ?: externalError
                                    if (shownError != null) {
                                        ErrorBanner(shownError)
                                    }

                                    if (info != null) {
                                        Button(
                                            onClick = submit,
                                            enabled = !busy && password.isNotBlank() && confirmPassword.isNotBlank(),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            if (busy) {
                                                CircularProgressIndicator(
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                            }
                                            Text("Save and sign in")
                                        }

                                        if (info.isResident && info.allowSocialLogin && socialProviders.isNotEmpty()) {
                                            HorizontalDivider()
                                            Text(
                                                text = "Or activate with a social account",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            socialProviders.forEach { provider ->
                                                OutlinedButton(
                                                    onClick = { triggerSocialInvite(provider) },
                                                    enabled = !busy,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null)
                                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                                    Text("Continue with ${provider.name}")
                                                }
                                            }
                                        }
                                    } else {
                                        TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End)) {
                                            Text("Go to sign in")
                                        }
                                    }
                                }
                            }
                        }

                        InviteOnboardingStep.PASSKEY_SETUP -> {
                            SectionCard(
                                title = "Set up a passkey?",
                                tonal = true,
                                trailing = {
                                    StatusPill(
                                        text = if (biometricAvailable) "Step 1 of 2" else "Optional",
                                        tone = PillTone.PRIMARY
                                    )
                                }
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Key,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Text(
                                        text = "Sign in with one tap using your fingerprint, face, or screen lock " +
                                            "— no password needed.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                error?.let { ErrorBanner(it) }
                                Button(
                                    onClick = {
                                        if (busy) return@Button
                                        busy = true
                                        error = null
                                        scope.launch {
                                            onRegisterPasskey(context)
                                                .onSuccess { saved ->
                                                    busy = false
                                                    if (saved) {
                                                        passkeySaved = true
                                                        advanceFromPasskeyStep()
                                                    } else {
                                                        error =
                                                            "Passkey setup was cancelled. You can try again or skip for now."
                                                    }
                                                }
                                                .onFailure { err ->
                                                    busy = false
                                                    error = err.message ?: "Could not save passkey on this device."
                                                }
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (busy) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                    } else {
                                        Icon(
                                            Icons.Rounded.Key,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                    Text("Create passkey")
                                }
                                OutlinedButton(
                                    onClick = { advanceFromPasskeyStep() },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Not now")
                                }
                            }
                        }

                        InviteOnboardingStep.BIOMETRIC_LOCK -> {
                            SectionCard(
                                title = "Enable fingerprint lock?",
                                tonal = true,
                                trailing = {
                                    StatusPill(
                                        text = "Step 2 of 2",
                                        tone = PillTone.PRIMARY
                                    )
                                }
                            ) {
                                if (passkeySaved) {
                                    StatusPill(
                                        text = "Passkey saved",
                                        tone = PillTone.SUCCESS
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Fingerprint,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Text(
                                        text = "Require your fingerprint or device screen lock whenever you open " +
                                            "DoorKing Gate.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                error?.let { ErrorBanner(it) }
                                Button(
                                    onClick = {
                                        if (busy) return@Button
                                        val activity = BiometricUnlockManager.findFragmentActivity(context)
                                        if (activity == null) {
                                            error = "Could not start biometric prompt"
                                            return@Button
                                        }
                                        busy = true
                                        error = null
                                        BiometricUnlockManager.authenticate(
                                            activity = activity,
                                            title = "Enable fingerprint unlock",
                                            subtitle = "Confirm your fingerprint to lock Doorking Gate",
                                            onSuccess = {
                                                scope.launch {
                                                    onEnableBiometricLock()
                                                    busy = false
                                                    onComplete()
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
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (busy) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                    } else {
                                        Icon(
                                            Icons.Rounded.Fingerprint,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                    Text("Enable fingerprint lock")
                                }
                                OutlinedButton(
                                    onClick = { onComplete() },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Not now")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
