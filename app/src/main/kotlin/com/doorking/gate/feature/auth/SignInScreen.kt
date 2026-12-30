package com.doorking.gate.feature.auth

import android.content.Context
import android.content.Intent
import androidx.activity.compose.ReportDrawn
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fence
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.doorking.gate.BuildConfig
import com.doorking.gate.core.auth.normalizeServerUrl
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthLookupResponse
import com.doorking.gate.core.network.PublicSocialProviderInfo
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.network.SsoProviderInfo
import com.doorking.gate.core.ui.components.BrandSurface
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.GateBrandTitle
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.navigation.GoogleSsoOutcome
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Validates external URLs opened in Custom Tabs (SSO redirects and Privacy Policy).
 * Requires `https://`, a non-blank host, and no embedded credentials (`userInfo`); permits
 * `http://` only for loopback/emulator hosts when [allowLocalHttp] is enabled (debug builds).
 */
fun isValidExternalBrowserUrl(rawUrl: String, allowLocalHttp: Boolean = BuildConfig.DEBUG): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return false
    val parsed = runCatchingNonFatal { URI(trimmed) }.getOrNull() ?: return false
    val scheme = parsed.scheme?.lowercase() ?: return false
    val host = parsed.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
    if (!parsed.userInfo.isNullOrBlank()) return false
    val isLocal = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
    return scheme == "https" || (allowLocalHttp && scheme == "http" && isLocal)
}

/**
 * Resolves the Privacy Policy URL from the active server URL, falling back to an explicitly
 * provided [defaultServerUrl] (if valid) and finally to [BuildConfig.PRIVACY_POLICY_URL]
 * whenever [rawServerUrl] is blank or invalid.
 */
internal fun resolvePrivacyPolicyUrl(
    rawServerUrl: String,
    defaultServerUrl: String = "",
    allowLocalHttp: Boolean = BuildConfig.DEBUG,
    fallbackPrivacyPolicyUrl: String = BuildConfig.PRIVACY_POLICY_URL
): String {
    val trimmed = rawServerUrl.trim()
    if (trimmed.isNotEmpty()) {
        val normalized = normalizeServerUrl(trimmed, fallback = "")
        if (normalized.isNotEmpty()) {
            val candidate = "${normalized.trimEnd('/')}/privacy"
            if (isValidExternalBrowserUrl(candidate, allowLocalHttp = allowLocalHttp)) {
                return candidate
            }
        }
    }
    val trimmedDefault = defaultServerUrl.trim()
    if (trimmedDefault.isNotEmpty()) {
        val normalizedDefault = normalizeServerUrl(trimmedDefault, fallback = "")
        if (normalizedDefault.isNotEmpty()) {
            val candidate = "${normalizedDefault.trimEnd('/')}/privacy"
            if (isValidExternalBrowserUrl(candidate, allowLocalHttp = allowLocalHttp)) {
                return candidate
            }
        }
    }
    return fallbackPrivacyPolicyUrl
}

private val PREFERRED_CUSTOM_TABS_PACKAGES = listOf(
    "com.android.chrome",
    "com.chrome.beta",
    "com.chrome.dev",
    "com.sec.android.app.sbrowser",
    "org.mozilla.firefox",
    "com.microsoft.emmx",
    "com.brave.browser"
)

suspend fun launchPinnedCustomTab(context: Context, url: String) {
    val trimmed = url.trim()
    val customTabsPkg = withContext(Dispatchers.IO) {
        CustomTabsClient.getPackageName(context, PREFERRED_CUSTOM_TABS_PACKAGES)
    }
    val tabsIntent = CustomTabsIntent.Builder().build().apply {
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        if (!customTabsPkg.isNullOrBlank()) {
            intent.setPackage(customTabsPkg)
        }
    }
    withContext(Dispatchers.Main.immediate) {
        tabsIntent.launchUrl(context, trimmed.toUri())
    }
}

internal fun mergeSsoProviders(
    serverProviders: List<SsoProviderInfo>,
    discoveredProviders: List<SsoProviderInfo>
): List<SsoProviderInfo> {
    if (discoveredProviders.isEmpty()) return serverProviders
    if (serverProviders.isEmpty()) return discoveredProviders
    val merged = LinkedHashMap<String, SsoProviderInfo>(serverProviders.size + discoveredProviders.size)
    for (provider in serverProviders) {
        merged.putIfAbsent(provider.id, provider)
    }
    for (provider in discoveredProviders) {
        merged.putIfAbsent(provider.id, provider)
    }
    return merged.values.toList()
}

internal fun isSsoRequiredSignIn(lookup: AuthLookupResponse?, mergedProviders: List<SsoProviderInfo>): Boolean =
    lookup?.ssoRequired == true && mergedProviders.isNotEmpty()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignInScreen(
    initialServerUrl: String,
    initialSessionInfo: SessionResponse?,
    externalError: String? = null,
    onClearExternalError: () -> Unit = {},
    onServerUrlChanged: () -> Unit = {},
    onProbeServer: suspend (serverUrl: String) -> Result<SessionResponse>,
    onSignInPassword: suspend (serverUrl: String, user: String, password: String) -> Result<SessionResponse>,
    onSignInPasskey: suspend (serverUrl: String, activityContext: Context) -> Result<SessionResponse?>,
    onRequestPasswordReset: suspend (serverUrl: String, identifier: String) -> Result<String>,
    onStartSso: suspend (serverUrl: String, providerId: String) -> Result<String>,
    onSignInGoogleNative: suspend (
        serverUrl: String,
        providerId: String,
        activityContext: Context
    ) -> Result<GoogleSsoOutcome> = { _, _, _ ->
        Result.success(GoogleSsoOutcome.FallbackToBrowser)
    },
    onStartSocial: suspend (serverUrl: String, providerId: String) -> Result<String> = { _, _ ->
        Result.failure(UnsupportedOperationException("Social sign-in is unavailable"))
    },
    onSignInSocialGoogleNative: suspend (
        serverUrl: String,
        providerId: String,
        activityContext: Context
    ) -> Result<GoogleSsoOutcome> = { _, _, _ ->
        Result.success(GoogleSsoOutcome.FallbackToBrowser)
    },
    onFirstSetup: suspend (
        serverUrl: String,
        setupCode: String,
        username: String,
        password: String,
        email: String?
    ) -> Result<SessionResponse> = { _, _, _, _, _ ->
        Result.failure(UnsupportedOperationException("First-account setup is unavailable"))
    },
    onLookupAuth: suspend (serverUrl: String, identifier: String) -> AuthLookupResponse? = { _, _ -> null }
) {
    ReportDrawn()
    var serverUrl by rememberSaveable(initialServerUrl) { mutableStateOf(initialServerUrl) }
    var serverInfo by remember(initialSessionInfo) { mutableStateOf(initialSessionInfo) }
    var lookedUpAuth by remember(initialServerUrl, initialSessionInfo) { mutableStateOf<AuthLookupResponse?>(null) }
    var showServerEditor by rememberSaveable(initialServerUrl) { mutableStateOf(initialServerUrl.isBlank()) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var setupCode by remember { mutableStateOf("") }
    var setupUsername by rememberSaveable { mutableStateOf("") }
    var setupEmail by rememberSaveable { mutableStateOf("") }
    var setupPassword by remember { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showForgotDialog by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(serverUrl) {
        if (serverUrl.isBlank()) {
            showServerEditor = true
        }
    }

    // Fetch server capabilities (emailEnabled, SSO providers) on first render.
    if (serverInfo == null) {
        LaunchedEffect(initialServerUrl) {
            if (serverUrl.isNotBlank()) {
                onProbeServer(serverUrl).onSuccess { serverInfo = it }
            }
        }
    }

    // Pre-login dynamic branding and email-first SSO discovery.
    LaunchedEffect(serverUrl, username) {
        val trimmed = username.trim()
        if (trimmed.length < 3 || serverUrl.isBlank()) {
            lookedUpAuth = null
            return@LaunchedEffect
        }
        delay(450L)
        lookedUpAuth = onLookupAuth(serverUrl, trimmed)
    }

    val mergedSsoProviders = remember(serverInfo?.sso, lookedUpAuth?.providers) {
        mergeSsoProviders(
            serverProviders = serverInfo?.sso.orEmpty(),
            discoveredProviders = lookedUpAuth?.providers.orEmpty()
        )
    }
    val socialProviders = serverInfo?.social.orEmpty()
    val ssoRequiredMode = isSsoRequiredSignIn(lookedUpAuth, mergedSsoProviders)

    val submitFirstSetup: () -> Unit = {
        if (!busy && setupCode.isNotBlank() && setupUsername.isNotBlank() && setupPassword.isNotBlank()) {
            if (setupPassword.length < MIN_PASSWORD_LENGTH) {
                error = "Password must be at least $MIN_PASSWORD_LENGTH characters."
            } else {
                busy = true
                error = null
                onClearExternalError()
                scope.launch {
                    onFirstSetup(
                        serverUrl,
                        setupCode,
                        setupUsername,
                        setupPassword,
                        setupEmail.trim().takeIf { it.isNotBlank() }
                    ).onFailure { err ->
                        error = err.message ?: "Setup failed"
                    }
                    busy = false
                }
            }
        }
    }

    val submitPassword: () -> Unit = {
        if (!busy && username.isNotBlank() && password.isNotBlank()) {
            busy = true
            error = null
            onClearExternalError()
            scope.launch {
                onSignInPassword(serverUrl, username, password)
                    .onFailure { err -> error = err.message ?: "Sign-in failed" }
                busy = false
            }
        }
    }

    val submitPasskey: () -> Unit = {
        if (!busy) {
            busy = true
            error = null
            onClearExternalError()
            scope.launch {
                onSignInPasskey(serverUrl, context)
                    .onFailure { err -> error = err.message ?: "Passkey sign-in failed" }
                busy = false
            }
        }
    }

    suspend fun launchBrowserSso(provider: SsoProviderInfo) {
        onStartSso(serverUrl, provider.id)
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
                error = err.message ?: "SSO failed"
            }
    }

    val triggerSso: (SsoProviderInfo) -> Unit = { provider ->
        if (!busy && serverUrl.isNotBlank()) {
            busy = true
            error = null
            onClearExternalError()
            scope.launch {
                try {
                    if (!provider.googleClientId.isNullOrBlank()) {
                        onSignInGoogleNative(serverUrl, provider.id, context)
                            .onSuccess { outcome ->
                                when (outcome) {
                                    is GoogleSsoOutcome.SignedIn -> Unit
                                    GoogleSsoOutcome.Cancelled -> Unit
                                    GoogleSsoOutcome.FallbackToBrowser -> launchBrowserSso(provider)
                                }
                            }
                            .onFailure { err ->
                                error = err.message ?: "Google sign-in failed"
                            }
                    } else {
                        launchBrowserSso(provider)
                    }
                } finally {
                    busy = false
                }
            }
        }
    }

    suspend fun launchBrowserSocial(provider: PublicSocialProviderInfo) {
        onStartSocial(serverUrl, provider.id)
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

    val triggerSocial: (PublicSocialProviderInfo) -> Unit = { provider ->
        if (!busy && serverUrl.isNotBlank()) {
            busy = true
            error = null
            onClearExternalError()
            scope.launch {
                try {
                    if (provider.kind.equals("google", ignoreCase = true) && !provider.googleClientId.isNullOrBlank()) {
                        onSignInSocialGoogleNative(serverUrl, provider.id, context)
                            .onSuccess { outcome ->
                                when (outcome) {
                                    is GoogleSsoOutcome.SignedIn -> Unit
                                    GoogleSsoOutcome.Cancelled -> Unit
                                    GoogleSsoOutcome.FallbackToBrowser -> launchBrowserSocial(provider)
                                }
                            }
                            .onFailure { err ->
                                error = err.message ?: "Google sign-in failed"
                            }
                    } else {
                        launchBrowserSocial(provider)
                    }
                } finally {
                    busy = false
                }
            }
        }
    }

    if (showForgotDialog) {
        ForgotPasswordDialog(
            initialIdentifier = username,
            onDismiss = { showForgotDialog = false },
            onSubmit = { id -> onRequestPasswordReset(serverUrl, id) }
        )
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fence,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("Doorking Gate")
                    }
                },
                actions = {
                    TextButton(onClick = { showServerEditor = !showServerEditor }) {
                        Text(if (showServerEditor) "Hide server" else "Server")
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
                if (showServerEditor) {
                    SectionCard(title = "DoorKing server", tonal = true) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextField(
                                value = serverUrl,
                                onValueChange = {
                                    if (it != serverUrl) {
                                        serverUrl = it
                                        lookedUpAuth = null
                                        onServerUrlChanged()
                                    }
                                },
                                label = { Text("Server URL") },
                                singleLine = true,
                                enabled = !busy,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Done
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                enabled = !busy && serverUrl.isNotBlank(),
                                onClick = {
                                    busy = true
                                    error = null
                                    scope.launch {
                                        onProbeServer(serverUrl)
                                            .onSuccess {
                                                serverInfo = it
                                                lookedUpAuth = null
                                                showServerEditor = false
                                            }
                                            .onFailure { err ->
                                                error = ApiClientFactory.parseErrorMessage(
                                                    err,
                                                    "Could not reach server"
                                                )
                                            }
                                        busy = false
                                    }
                                }
                            ) {
                                Text("Check")
                            }
                        }
                    }
                }

                val activeBranding = serverInfo?.branding ?: lookedUpAuth?.branding
                AnimatedVisibility(visible = activeBranding != null && serverInfo?.setup != true) {
                    val brand = activeBranding
                    if (brand != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            GateBrandTitle(
                                siteName = brand.siteName,
                                serverUrl = serverUrl,
                                logoUrl = brand.logoUrl,
                                logoDarkUrl = brand.logoDarkUrl,
                                bannerUrl = brand.bannerUrl,
                                bannerDarkUrl = brand.bannerDarkUrl,
                                logoMode = brand.logoMode,
                                surface = BrandSurface.HERO,
                                maxHeight = 44.dp,
                                maxWidth = 200.dp,
                                textStyle = MaterialTheme.typography.headlineSmall
                            )
                        }
                    }
                }

                if (serverInfo?.setup == true) {
                    SectionCard(
                        title = "First-account setup",
                        tonal = true,
                        trailing = {
                            StatusPill(
                                text = serverUrl.trim().removePrefix("https://").removePrefix("http://").ifBlank {
                                    "No server"
                                },
                                tone = PillTone.NEUTRAL
                            )
                        }
                    ) {
                        Text(
                            text = "No account exists on this server yet. Enter the setup code printed in the " +
                                "server log to create the first admin account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        TextField(
                            value = setupCode,
                            onValueChange = { setupCode = it },
                            label = { Text("Setup code") },
                            singleLine = true,
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Next
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextField(
                            value = setupUsername,
                            onValueChange = { setupUsername = it },
                            label = { Text("Username") },
                            singleLine = true,
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Next
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentType = ContentType.NewUsername }
                        )
                        TextField(
                            value = setupEmail,
                            onValueChange = { setupEmail = it },
                            label = { Text("Email (optional)") },
                            singleLine = true,
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Next
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentType = ContentType.EmailAddress }
                        )
                        PasswordOutlinedField(
                            value = setupPassword,
                            onValueChange = { setupPassword = it },
                            label = "Password ($MIN_PASSWORD_LENGTH+ chars)",
                            enabled = !busy,
                            visible = showPassword,
                            onToggleVisibility = { showPassword = !showPassword },
                            imeAction = ImeAction.Done,
                            onDone = submitFirstSetup,
                            autofillContentType = ContentType.NewPassword,
                            modifier = Modifier.fillMaxWidth()
                        )

                        val shownError = error ?: externalError
                        if (shownError != null) {
                            ErrorBanner(message = shownError)
                        }

                        Button(
                            onClick = submitFirstSetup,
                            enabled = !busy && serverUrl.isNotBlank() && setupCode.isNotBlank() &&
                                setupUsername.isNotBlank() && setupPassword.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (busy) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                Icon(Icons.Rounded.Lock, contentDescription = null)
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text("Create admin account")
                            }
                        }
                    }
                } else {
                    SectionCard(
                        title = "Sign in",
                        tonal = true,
                        trailing = {
                            StatusPill(
                                text = serverUrl.trim().removePrefix("https://").removePrefix("http://").ifBlank {
                                    "No server"
                                },
                                tone = PillTone.NEUTRAL
                            )
                        }
                    ) {
                        TextField(
                            value = username,
                            onValueChange = { username = it },
                            label = { Text("Username or email") },
                            singleLine = true,
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                                autoCorrectEnabled = false,
                                imeAction = if (ssoRequiredMode) ImeAction.Done else ImeAction.Next
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentType = ContentType.Username + ContentType.EmailAddress }
                        )
                        AnimatedVisibility(visible = !ssoRequiredMode) {
                            PasswordOutlinedField(
                                value = password,
                                onValueChange = { password = it },
                                label = "Password",
                                enabled = !busy,
                                visible = showPassword,
                                onToggleVisibility = { showPassword = !showPassword },
                                imeAction = ImeAction.Done,
                                onDone = submitPassword,
                                autofillContentType = ContentType.Password,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        val shownError = error ?: externalError
                        if (shownError != null) {
                            ErrorBanner(message = shownError)
                        }

                        if (ssoRequiredMode) {
                            Text(
                                text = "Your organization requires single sign-on for this account.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            mergedSsoProviders.forEach { provider ->
                                Button(
                                    enabled = !busy && serverUrl.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { triggerSso(provider) }
                                ) {
                                    if (busy) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                    } else {
                                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null)
                                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                        Text("Sign in with ${provider.name}")
                                    }
                                }
                            }

                            FilledTonalButton(
                                onClick = submitPasskey,
                                enabled = !busy && serverUrl.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Fingerprint, contentDescription = null)
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text("Sign in with passkey")
                            }
                        } else {
                            Button(
                                onClick = submitPassword,
                                enabled =
                                    !busy && serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (busy) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                } else {
                                    Icon(Icons.Rounded.Lock, contentDescription = null)
                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                    Text("Sign in")
                                }
                            }

                            FilledTonalButton(
                                onClick = submitPasskey,
                                enabled = !busy && serverUrl.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Fingerprint, contentDescription = null)
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text("Sign in with passkey")
                            }

                            if (serverInfo?.emailEnabled == true) {
                                TextButton(
                                    onClick = { showForgotDialog = true },
                                    enabled = !busy,
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text("Forgot password?")
                                }
                            }

                            AnimatedVisibility(visible = mergedSsoProviders.isNotEmpty()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    HorizontalDivider()
                                    Text(
                                        text = "Single sign-on",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    mergedSsoProviders.forEach { provider ->
                                        FilledTonalButton(
                                            enabled = !busy && serverUrl.isNotBlank(),
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = { triggerSso(provider) }
                                        ) {
                                            Icon(Icons.Rounded.OpenInBrowser, contentDescription = null)
                                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                            Text("Sign in with ${provider.name}")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = !ssoRequiredMode && socialProviders.isNotEmpty()) {
                        SectionCard(
                            title = "Resident Portal Sign-In",
                            tonal = true
                        ) {
                            Text(
                                text = "For residents only — staff & admins should sign in above",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            socialProviders.forEach { provider ->
                                OutlinedButton(
                                    enabled = !busy && serverUrl.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { triggerSocial(provider) }
                                ) {
                                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null)
                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                    Text("Continue with ${provider.name}")
                                }
                            }
                        }
                    }
                }

                TextButton(
                    onClick = {
                        val privacyUrl = resolvePrivacyPolicyUrl(serverUrl)
                        if (!isValidExternalBrowserUrl(privacyUrl)) {
                            error = "Privacy Policy requires an HTTPS server URL."
                        } else {
                            scope.launch {
                                runCatchingNonFatal { launchPinnedCustomTab(context, privacyUrl) }
                                    .onFailure { err -> error = err.message ?: "Could not open Privacy Policy" }
                            }
                        }
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text("Privacy Policy")
                }
            }
        }
    }
}

@Composable
private fun ForgotPasswordDialog(
    initialIdentifier: String,
    onDismiss: () -> Unit,
    onSubmit: suspend (identifier: String) -> Result<String>
) {
    var identifier by rememberSaveable(initialIdentifier) { mutableStateOf(initialIdentifier) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Reset password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Enter your username or confirmed email address. " +
                        "If an account matches, a reset link will be emailed.",
                    style = MaterialTheme.typography.bodyMedium
                )
                TextField(
                    value = identifier,
                    onValueChange = { identifier = it },
                    label = { Text("Username or email") },
                    singleLine = true,
                    enabled = !busy && message == null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentType = ContentType.Username + ContentType.EmailAddress }
                )
                error?.let { ErrorBanner(it) }
                message?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            if (message != null) {
                Button(onClick = onDismiss) { Text("Done") }
            } else {
                Button(
                    enabled = !busy && identifier.isNotBlank(),
                    onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            onSubmit(identifier.trim())
                                .onSuccess { msg -> message = msg }
                                .onFailure { err -> error = err.message ?: "Could not send reset link" }
                            busy = false
                        }
                    }
                ) {
                    Text(if (busy) "Sending…" else "Send reset link")
                }
            }
        },
        dismissButton = {
            if (message == null) {
                TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}
