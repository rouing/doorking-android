package com.doorking.gate.navigation

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Trace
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.doorking.gate.AppContainer
import com.doorking.gate.SocialLinkEvent
import com.doorking.gate.core.ui.components.GateBrandingState
import com.doorking.gate.core.auth.BiometricKeyManager
import com.doorking.gate.core.auth.BiometricUnlockManager
import com.doorking.gate.core.auth.GoogleSignInResult
import com.doorking.gate.core.auth.PasskeyAuthenticator
import com.doorking.gate.core.auth.PasskeyResult
import com.doorking.gate.core.auth.PendingStepUp
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.normalizeServerUrl
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.auth.stripDefaultPort
import com.doorking.gate.core.network.AcceptInviteRequest
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.AuthEvent
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.AuthLookupRequest
import com.doorking.gate.core.network.AuthLookupResponse
import com.doorking.gate.core.network.BiometricChallengeRequest
import com.doorking.gate.core.network.ChangePasswordRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.FirstSetupRequest
import com.doorking.gate.core.network.GateBrandingDto
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.GoogleIdTokenRequest
import com.doorking.gate.core.network.GoogleNonceRequest
import com.doorking.gate.core.network.InviteCheckRequest
import com.doorking.gate.core.network.InviteCheckResponse
import com.doorking.gate.core.network.LoginRequest
import com.doorking.gate.core.network.NativeSsoExchangeRequest
import com.doorking.gate.core.network.PasskeyAssertionRequest
import com.doorking.gate.core.network.PasskeyRegistrationRequest
import com.doorking.gate.core.network.PasswordResetRequest
import com.doorking.gate.core.network.PublicSocialProviderInfo
import com.doorking.gate.core.network.RegisterBiometricKeyRequest
import com.doorking.gate.core.network.ServerNotConfiguredException
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.network.SocialGoogleIdTokenRequest
import com.doorking.gate.core.network.SocialGoogleNonceRequest
import com.doorking.gate.core.network.SocialNativeExchangeRequest
import com.doorking.gate.core.network.SocialStartRequest
import com.doorking.gate.core.network.SsoStartRequest
import com.doorking.gate.core.network.StepUpBiometricSignedRequest
import com.doorking.gate.core.network.StepUpPasswordRequest
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.feature.admin.AccountSettingsScreen
import com.doorking.gate.feature.auth.AcceptInviteScreen
import com.doorking.gate.feature.auth.ForcedPasswordChangeScreen
import com.doorking.gate.feature.auth.ParsedConfigureLink
import com.doorking.gate.feature.auth.ParsedInviteLink
import com.doorking.gate.feature.auth.SignInScreen
import com.doorking.gate.feature.auth.parseConfigureDeepLink
import com.doorking.gate.feature.auth.parseInviteDeepLink
import com.doorking.gate.feature.auth.parseSocialCallbackDeepLink
import com.doorking.gate.feature.gates.GatePickerScreen
import com.doorking.gate.feature.portal.ResidentPortalScreen
import com.doorking.gate.feature.staff.StaffGateShell
import com.doorking.gate.wear.WearPhoneSyncHelper
import com.doorking.gate.widget.GateWidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.Signature
import java.util.concurrent.atomic.AtomicInteger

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

data class PendingServerSwitch(
    val currentServerUrl: String,
    val targetLink: ParsedConfigureLink,
)

internal data class PendingSsoState(
    val verifier: String,
    val serverOrigin: String,
    val createdAtMs: Long,
)

/**
 * Coordinates app startup session bootstrap, password / passkey / SSO sign-in, forced password changes,
 * passkey step-up verification, and global `401` / `403` auth events.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionBootstrapViewModel(
    private val sessionStorage: SessionStorage,
    private val api: DoorkingApi,
    private val authEvents: AuthEventBus,
    private val passkeyAuthenticator: PasskeyAuthenticator,
    private val ssoCallbacks: SharedFlow<Uri>? = null,
    private val socialCallbacks: SharedFlow<Uri>? = null,
    private val socialLinkEvents: MutableSharedFlow<SocialLinkEvent>? = null,
    private val inviteLinks: SharedFlow<Uri>? = null,
    private val configureLinks: SharedFlow<Uri>? = null,
    private val onWidgetSync: () -> Unit = {},
    private val onWatchSync: suspend (gateName: String) -> Unit = {},
    private val onWatchSignOut: suspend () -> Unit = {},
    private val onBeforeSignOut: suspend () -> Unit = {},
    private val stepUpApi: DoorkingApi = api,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _bootstrap = MutableStateFlow<BootstrapState>(BootstrapState.Loading)
    val bootstrap: StateFlow<BootstrapState> = _bootstrap.asStateFlow()

    private val _ssoError = MutableStateFlow<String?>(null)
    val ssoError: StateFlow<String?> = _ssoError.asStateFlow()

    private val _pendingServerSwitch = MutableStateFlow<PendingServerSwitch?>(null)
    val pendingServerSwitch: StateFlow<PendingServerSwitch?> = _pendingServerSwitch.asStateFlow()

    private val _configureNotice = MutableStateFlow<String?>(null)
    val configureNotice: StateFlow<String?> = _configureNotice.asStateFlow()

    private val _pendingGateSlug = MutableStateFlow<String?>(null)
    val pendingGateSlug: StateFlow<String?> = _pendingGateSlug.asStateFlow()

    @Volatile
    private var pendingSsoState: PendingSsoState? = null

    @Volatile
    private var pendingSocialState: PendingSsoState? = null

    init {
        refreshSession()
        viewModelScope.launch {
            authEvents.events.collect { event ->
                when (event) {
                    AuthEvent.SessionExpired -> {
                        pendingSsoState = null
                        pendingSocialState = null
                        socialLinkEvents?.resetReplayCache()
                        _pendingGateSlug.value = null
                        _pendingServerSwitch.value = null
                        _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, null)
                        onWidgetSync()
                    }
                    AuthEvent.MustChangePassword -> {
                        val current = (_bootstrap.value as? BootstrapState.Ready)?.session
                        _bootstrap.value = BootstrapState.Ready(AppRoute.ForcedPasswordChange, current)
                    }
                }
            }
        }
        if (ssoCallbacks != null) {
            viewModelScope.launch {
                ssoCallbacks.collect { uri ->
                    (ssoCallbacks as? MutableSharedFlow<Uri>)?.resetReplayCache()
                    handleSsoCallback(uri)
                }
            }
        }
        if (socialCallbacks != null) {
            viewModelScope.launch {
                socialCallbacks.collect { uri ->
                    (socialCallbacks as? MutableSharedFlow<Uri>)?.resetReplayCache()
                    handleSocialCallback(uri)
                }
            }
        }
        if (inviteLinks != null) {
            viewModelScope.launch {
                bootstrap.first { it !is BootstrapState.Loading }
                inviteLinks.collect { uri ->
                    (inviteLinks as? MutableSharedFlow<Uri>)?.resetReplayCache()
                    val parsed = parseInviteDeepLink(uri) ?: return@collect
                    handleParsedInvite(parsed)
                }
            }
        }
        if (configureLinks != null) {
            viewModelScope.launch {
                bootstrap.first { it !is BootstrapState.Loading }
                configureLinks.collect { uri ->
                    (configureLinks as? MutableSharedFlow<Uri>)?.resetReplayCache()
                    val parsed = parseConfigureDeepLink(uri) ?: return@collect
                    handleParsedConfigureLink(parsed)
                }
            }
        }
    }

    internal suspend fun handleParsedInvite(parsed: ParsedInviteLink) {
        pendingSsoState = null
        pendingSocialState = null
        _pendingServerSwitch.value = null
        val readyState = bootstrap.first { it !is BootstrapState.Loading }
        val currentSession = (readyState as? BootstrapState.Ready)?.session
        _bootstrap.value = BootstrapState.Ready(
            AppRoute.AcceptInvite(parsed.serverUrl, parsed.token),
            currentSession,
        )
    }

    internal suspend fun handleParsedConfigureLink(link: ParsedConfigureLink) {
        val activeSso = pendingSsoState
        if (activeSso != null) {
            val ageMs = clockMs() - activeSso.createdAtMs
            if (ageMs in 0L..SSO_VERIFIER_TTL_MS) {
                return
            }
            pendingSsoState = null
        }
        val activeSocial = pendingSocialState
        if (activeSocial != null) {
            val ageMs = clockMs() - activeSocial.createdAtMs
            if (ageMs in 0L..SSO_VERIFIER_TTL_MS) {
                return
            }
            pendingSocialState = null
        }
        val readyState = bootstrap.first { it !is BootstrapState.Loading }
        val stored = sessionStorage.awaitLoaded()
        val signedIn = !stored.sessionToken.isNullOrBlank() ||
            (readyState as? BootstrapState.Ready)?.session?.loggedIn == true
        if (!signedIn) {
            _ssoError.value = null
            _pendingServerSwitch.value = null
            _pendingGateSlug.value = link.gateSlug
            sessionStorage.setServerUrl(link.serverUrl)
            val info = runCatching { api.getSession(gate = link.gateSlug) }.getOrNull()
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
            val host = link.serverUrl.removePrefix("https://").removePrefix("http://")
            _configureNotice.value = "Server set to $host."
            return
        }
        val currentServer = stored.serverUrl.ifBlank {
            stored.tokenServerOrigin?.let(::stripDefaultPort).orEmpty()
        }
        val currentOrigin = serverOriginOf(currentServer) ?: stored.tokenServerOrigin
        val newOrigin = serverOriginOf(link.serverUrl)
        if (currentOrigin != null && newOrigin != null && currentOrigin.equals(newOrigin, ignoreCase = true)) {
            _pendingServerSwitch.value = null
            val host = link.serverUrl.removePrefix("https://").removePrefix("http://")
            _configureNotice.value = "Already connected to $host."
            return
        }
        _pendingServerSwitch.value = PendingServerSwitch(
            currentServerUrl = currentServer,
            targetLink = link,
        )
    }

    fun clearConfigureNotice() {
        _configureNotice.value = null
    }

    fun dismissPendingServerSwitch() {
        _pendingServerSwitch.value = null
    }

    fun confirmPendingServerSwitch() {
        val pending = _pendingServerSwitch.value ?: return
        _pendingServerSwitch.value = null
        viewModelScope.launch {
            executeConfirmedServerSwitch(pending.targetLink)
        }
    }

    internal suspend fun executeConfirmedServerSwitch(targetLink: ParsedConfigureLink) {
        pendingSsoState = null
        pendingSocialState = null
        socialLinkEvents?.resetReplayCache()
        _pendingServerSwitch.value = null
        _ssoError.value = null
        val bioKeyId = sessionStorage.state.value.biometricKeyId?.takeIf { it.isNotBlank() }
        runCatching { onBeforeSignOut() }
        runCatching { api.signOut(bioKeyId) }
        sessionStorage.clearSessionToken()
        withContext(Dispatchers.IO) { runCatching { onWatchSignOut() } }
        _pendingGateSlug.value = targetLink.gateSlug
        sessionStorage.setServerUrl(targetLink.serverUrl)
        val info = runCatching { api.getSession(gate = targetLink.gateSlug) }.getOrNull()
        _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
        onWidgetSync()
        val host = targetLink.serverUrl.removePrefix("https://").removePrefix("http://")
        _configureNotice.value = "Switched server to $host."
    }

    internal suspend fun handleSsoCallbackParams(code: String?, errParam: String?) {
        val loaded = sessionStorage.awaitLoaded()
        if (!loaded.sessionToken.isNullOrBlank()) {
            pendingSsoState = null
            return
        }
        val pending = pendingSsoState
        if (pending == null || pending.verifier.isBlank()) {
            // Ignore unsolicited external sso/callback intents when no SSO sign-in is in flight.
            return
        }
        val ageMs = clockMs() - pending.createdAtMs
        if (ageMs < 0L || ageMs > SSO_VERIFIER_TTL_MS) {
            pendingSsoState = null
            if (!code.isNullOrBlank()) {
                _ssoError.value = "Single sign-in session expired. Try again."
            }
            return
        }
        val currentOrigin = serverOriginOf(loaded.serverUrl)
        if (currentOrigin == null || currentOrigin != pending.serverOrigin) {
            pendingSsoState = null
            return
        }
        if (!errParam.isNullOrBlank()) {
            // Do not clear pendingSsoState on an unverified error callback so a rogue app
            // cannot abort an in-flight SSO login before the real code callback arrives.
            _ssoError.value = mapSsoErrorMessage(errParam)
            return
        }
        val cleanCode = code?.trim().orEmpty()
        if (!SSO_CODE_RE.matches(cleanCode)) {
            _ssoError.value = "Single sign-in session could not be verified. Try again."
            return
        }
        _ssoError.value = null
        _bootstrap.value = BootstrapState.Loading
        runCatching {
            val res = api.exchangeNativeSso(NativeSsoExchangeRequest(code = cleanCode, verifier = pending.verifier))
            if (!res.isSuccessful) error(parseErrorBody(res.errorBody()?.string(), res.code(), "SSO sign-in failed"))
            val token = res.body()?.sessionToken ?: error("Server did not return a native session token.")
            pendingSsoState = null
            _pendingGateSlug.value = null
            sessionStorage.saveSessionToken(token)
            val session = api.getSession()
            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
            onWidgetSync()
            syncWatches(session.gate?.siteName.orEmpty())
        }.onFailure { err ->
            val info = runCatching { api.getSession(gate = _pendingGateSlug.value) }.getOrNull()
            _ssoError.value = err.message ?: "SSO sign-in failed"
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
        }
    }

    private suspend fun handleSsoCallback(uri: Uri) {
        handleSsoCallbackParams(
            code = uri.getQueryParameter("code"),
            errParam = uri.getQueryParameter("error"),
        )
    }

    internal suspend fun handleSocialCallbackParams(
        code: String?,
        errParam: String?,
        linked: String? = null,
    ) {
        val loaded = sessionStorage.awaitLoaded()
        if (!loaded.sessionToken.isNullOrBlank()) {
            val hadPendingSignIn = pendingSocialState != null
            pendingSocialState = null
            val cleanLinked = linked?.trim()?.lowercase()?.takeIf { SOCIAL_LINKED_PROVIDER_RE.matches(it) }
            if (cleanLinked != null) {
                socialLinkEvents?.tryEmit(
                    SocialLinkEvent.Linked(
                        providerId = cleanLinked,
                        message = formatSocialLinkedMessage(cleanLinked),
                    ),
                )
            } else if (!errParam.isNullOrBlank() && !hadPendingSignIn) {
                socialLinkEvents?.tryEmit(
                    SocialLinkEvent.Error(message = mapSocialErrorMessage(errParam)),
                )
            }
            return
        }
        val pending = pendingSocialState
        if (pending == null || pending.verifier.isBlank()) {
            // Ignore unsolicited external social/callback intents when no social sign-in is in flight.
            return
        }
        val ageMs = clockMs() - pending.createdAtMs
        if (ageMs < 0L || ageMs > SSO_VERIFIER_TTL_MS) {
            pendingSocialState = null
            if (!code.isNullOrBlank()) {
                _ssoError.value = "Social sign-in session expired. Try again."
            }
            return
        }
        val currentOrigin = serverOriginOf(loaded.serverUrl)
        if (currentOrigin == null || currentOrigin != pending.serverOrigin) {
            pendingSocialState = null
            return
        }
        if (!errParam.isNullOrBlank()) {
            // Do not clear pendingSocialState on an unverified error callback so a rogue app
            // cannot abort an in-flight social login before the real code callback arrives.
            _ssoError.value = mapSocialErrorMessage(errParam)
            return
        }
        val cleanCode = code?.trim().orEmpty()
        if (!SSO_CODE_RE.matches(cleanCode)) {
            _ssoError.value = "Social sign-in session could not be verified. Try again."
            return
        }
        _ssoError.value = null
        _bootstrap.value = BootstrapState.Loading
        runCatching {
            val res = api.exchangeSocialNative(
                SocialNativeExchangeRequest(code = cleanCode, verifier = pending.verifier),
            )
            if (!res.isSuccessful) {
                error(parseErrorBody(res.errorBody()?.string(), res.code(), "Social sign-in failed"))
            }
            val body = res.body()
            if (body != null && !body.ok) {
                error(body.error?.takeIf { it.isNotBlank() } ?: "Social sign-in failed")
            }
            val token = body?.sessionToken
                ?: error("Server did not return a native session token.")
            pendingSocialState = null
            _pendingGateSlug.value = null
            sessionStorage.saveSessionToken(token)
            val session = api.getSession()
            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
            onWidgetSync()
            syncWatches(session.gate?.siteName.orEmpty())
        }.onFailure { err ->
            val info = runCatching { api.getSession(gate = _pendingGateSlug.value) }.getOrNull()
            _ssoError.value = err.message ?: "Social sign-in failed"
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
        }
    }

    private suspend fun handleSocialCallback(uri: Uri) {
        val parsed = parseSocialCallbackDeepLink(uri) ?: return
        handleSocialCallbackParams(
            code = parsed.code,
            errParam = parsed.error,
            linked = parsed.linked,
        )
    }

    fun clearSsoError() {
        _ssoError.value = null
    }

    fun clearPendingSso() {
        pendingSsoState = null
        pendingSocialState = null
    }

    fun onServerUrlEdited() {
        pendingSsoState = null
        pendingSocialState = null
        _pendingGateSlug.value = null
    }

    private fun syncWatches(gateName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { onWatchSync(gateName) }
        }
    }

    fun refreshSession() {
        refreshSessionInternal(syncWidgetsOnLogin = false)
    }

    private fun refreshSessionInternal(syncWidgetsOnLogin: Boolean) {
        viewModelScope.launch {
            val traceCookie = refreshTraceCookie.getAndIncrement()
            runCatching { Trace.beginAsyncSection("Doorking:refreshSession", traceCookie) }
            try {
                _bootstrap.value = BootstrapState.Loading
                val stored = sessionStorage.awaitLoaded()
                if (stored.serverUrl.isBlank()) {
                    _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, null)
                    return@launch
                }
                if (stored.sessionToken.isNullOrBlank()) {
                    val info = runCatching { api.getSession(gate = _pendingGateSlug.value) }.getOrNull()
                    _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
                    return@launch
                }
                runCatching { api.getSession() }
                    .onSuccess { session ->
                        if (!session.loggedIn) {
                            sessionStorage.clearSessionToken()
                            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, session)
                        } else {
                            _pendingGateSlug.value = null
                            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, stored.lastGatePhone), session)
                            if (syncWidgetsOnLogin) {
                                onWidgetSync()
                                syncWatches(session.gate?.siteName.orEmpty())
                            }
                        }
                    }
                    .onFailure { err ->
                        _bootstrap.value = BootstrapState.OfflineError(ApiClientFactory.parseErrorMessage(err))
                    }
            } finally {
                runCatching { Trace.endAsyncSection("Doorking:refreshSession", traceCookie) }
            }
        }
    }

    suspend fun probeServer(serverUrl: String): Result<SessionResponse> {
        val prevOrigin = serverOriginOf(sessionStorage.currentServerUrl())
        sessionStorage.setServerUrl(serverUrl)
        if (serverOriginOf(sessionStorage.currentServerUrl()) != prevOrigin) {
            pendingSsoState = null
            pendingSocialState = null
            _pendingGateSlug.value = null
        }
        if (sessionStorage.currentServerUrl().isBlank()) {
            return Result.failure(ServerNotConfiguredException())
        }
        return runCatching { api.getSession(gate = _pendingGateSlug.value) }
    }

    suspend fun lookupAuth(serverUrl: String, identifier: String): AuthLookupResponse? {
        val trimmed = identifier.trim()
        if (trimmed.length < 3) return null
        val normalized = normalizeServerUrl(serverUrl, fallback = "")
        if (normalized.isBlank()) return null
        val prevOrigin = serverOriginOf(sessionStorage.currentServerUrl())
        if (!normalized.equals(sessionStorage.currentServerUrl(), ignoreCase = true)) {
            sessionStorage.setServerUrl(normalized)
        }
        if (serverOriginOf(sessionStorage.currentServerUrl()) != prevOrigin) {
            pendingSsoState = null
            pendingSocialState = null
            _pendingGateSlug.value = null
        }
        return try {
            val res = api.lookupAuth(AuthLookupRequest(identifier = trimmed))
            if (res.isSuccessful) res.body() else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun lookupBranding(serverUrl: String, identifier: String): GateBrandingDto? =
        lookupAuth(serverUrl, identifier)?.branding

    suspend fun signInPassword(serverUrl: String, identifier: String, password: String): Result<SessionResponse> {
        sessionStorage.setServerUrl(serverUrl)
        pendingSsoState = null
        pendingSocialState = null
        return runCatching {
            val response = api.signIn(LoginRequest(user = identifier.trim(), password = password))
            if (!response.isSuccessful) error(parseErrorBody(response.errorBody()?.string(), response.code(), "Sign-in failed"))
            val token = response.body()?.sessionToken
                ?: error("Server did not return a native session token. Update the server to the latest build.")
            _pendingGateSlug.value = null
            sessionStorage.saveSessionToken(token)
            val session = api.getSession()
            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
            onWidgetSync()
            syncWatches(session.gate?.siteName.orEmpty())
            session
        }
    }

    suspend fun completeFirstSetup(
        serverUrl: String,
        setupCode: String,
        username: String,
        password: String,
        email: String?,
    ): Result<SessionResponse> {
        sessionStorage.setServerUrl(serverUrl)
        pendingSsoState = null
        pendingSocialState = null
        return try {
            val response = api.firstSetup(
                FirstSetupRequest(
                    setupCode = setupCode.trim(),
                    username = username.trim(),
                    password = password,
                    email = email?.trim()?.takeIf { it.isNotBlank() },
                ),
            )
            val token = response.sessionToken
                ?: error("Server did not return a native session token. Update the server to the latest build.")
            _pendingGateSlug.value = null
            sessionStorage.saveSessionToken(token)
            val session = api.getSession()
            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
            onWidgetSync()
            syncWatches(session.gate?.siteName.orEmpty())
            Result.success(session)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(IllegalStateException(ApiClientFactory.parseErrorMessage(err), err))
        }
    }

    suspend fun signInPasskey(serverUrl: String, activityContext: Context): Result<SessionResponse?> {
        sessionStorage.setServerUrl(serverUrl)
        pendingSsoState = null
        pendingSocialState = null
        return runCatching {
            val optRes = api.getPasskeySignInOptions()
            if (!optRes.isSuccessful) error(parseErrorBody(optRes.errorBody()?.string(), optRes.code(), "Passkey sign-in unavailable"))
            val optionsJson = optRes.body()?.toString() ?: error("Empty passkey options from server")
            when (val auth = passkeyAuthenticator.authenticate(activityContext, optionsJson)) {
                PasskeyResult.Cancelled -> null
                is PasskeyResult.Error -> error(auth.message)
                is PasskeyResult.Success -> {
                    val assertionElement = ApiClientFactory.json.parseToJsonElement(auth.assertionJson)
                    val loginRes = api.signInWithPasskey(PasskeyAssertionRequest(response = assertionElement))
                    if (!loginRes.isSuccessful) error(parseErrorBody(loginRes.errorBody()?.string(), loginRes.code(), "Passkey sign-in refused"))
                    val token = loginRes.body()?.sessionToken
                        ?: error("Server did not return a native session token.")
                    _pendingGateSlug.value = null
                    sessionStorage.saveSessionToken(token)
                    val session = api.getSession()
                    _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
                    onWidgetSync()
                    syncWatches(session.gate?.siteName.orEmpty())
                    session
                }
            }
        }
    }

    suspend fun requestPasswordReset(serverUrl: String, identifier: String): Result<String> {
        val prevOrigin = serverOriginOf(sessionStorage.currentServerUrl())
        sessionStorage.setServerUrl(serverUrl)
        if (serverOriginOf(sessionStorage.currentServerUrl()) != prevOrigin) {
            pendingSsoState = null
        }
        return runCatching {
            val res = api.requestPasswordReset(PasswordResetRequest(identifier = identifier))
            if (!res.isSuccessful) error(parseErrorBody(res.errorBody()?.string(), res.code(), "Could not send reset link"))
            res.body()?.message?.ifBlank { "If that account exists, a reset link is on its way." }
                ?: "If that account exists, a reset link is on its way."
        }
    }

    suspend fun startSso(serverUrl: String, providerId: String): Result<String> {
        sessionStorage.setServerUrl(serverUrl)
        val origin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        _ssoError.value = null
        pendingSsoState = null
        pendingSocialState = null
        return runCatching {
            val res = api.startSso(SsoStartRequest(provider = providerId, native = true))
            if (!res.isSuccessful) error(parseErrorBody(res.errorBody()?.string(), res.code(), "Could not start SSO"))
            val body = res.body() ?: error("Server did not return an SSO redirect URL")
            val verifier = body.nativeVerifier
                ?: error("Server did not return native SSO verifier. Update the server to the latest build.")
            pendingSsoState = PendingSsoState(
                verifier = verifier,
                serverOrigin = origin,
                createdAtMs = clockMs(),
            )
            body.url
        }
    }

    suspend fun startSocial(
        serverUrl: String,
        providerId: String,
        invite: String? = null,
    ): Result<String> {
        if (!invite.isNullOrBlank() && !sessionStorage.currentSessionToken().isNullOrBlank()) {
            val bioKeyId = sessionStorage.state.value.biometricKeyId?.takeIf { it.isNotBlank() }
            runCatching { onBeforeSignOut() }
            runCatching { api.signOut(bioKeyId) }
            sessionStorage.clearSessionToken()
        }
        sessionStorage.setServerUrl(serverUrl)
        val origin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        _ssoError.value = null
        pendingSsoState = null
        pendingSocialState = null
        return runCatching {
            val res = api.startSocial(
                SocialStartRequest(
                    provider = providerId,
                    invite = invite,
                    native = true,
                    gateSlug = _pendingGateSlug.value,
                ),
            )
            if (!res.isSuccessful) {
                error(parseErrorBody(res.errorBody()?.string(), res.code(), "Could not start social sign-in"))
            }
            val body = res.body() ?: error("Server did not return a social sign-in redirect URL")
            val verifier = body.nativeVerifier
                ?: error("Server did not return native social verifier. Update the server to the latest build.")
            pendingSocialState = PendingSsoState(
                verifier = verifier,
                serverOrigin = origin,
                createdAtMs = clockMs(),
            )
            body.url
        }
    }

    suspend fun signInWithSocialGoogleNative(
        serverUrl: String,
        providerId: String,
        activityContext: Context,
        invite: String? = null,
    ): Result<GoogleSsoOutcome> {
        if (!invite.isNullOrBlank() && !sessionStorage.currentSessionToken().isNullOrBlank()) {
            val bioKeyId = sessionStorage.state.value.biometricKeyId?.takeIf { it.isNotBlank() }
            runCatching { onBeforeSignOut() }
            runCatching { api.signOut(bioKeyId) }
            sessionStorage.clearSessionToken()
        }
        sessionStorage.setServerUrl(serverUrl)
        _ssoError.value = null
        pendingSsoState = null
        pendingSocialState = null
        return runCatching {
            val nonceHttp = api.getSocialGoogleNonce(SocialGoogleNonceRequest(provider = providerId))
            if (!nonceHttp.isSuccessful) {
                if (nonceHttp.code() == 404 || nonceHttp.code() == 400) {
                    return@runCatching GoogleSsoOutcome.FallbackToBrowser
                }
                error(parseErrorBody(nonceHttp.errorBody()?.string(), nonceHttp.code(), "Could not start Google Sign-In"))
            }
            val nonceRes = nonceHttp.body() ?: return@runCatching GoogleSsoOutcome.FallbackToBrowser
            if (nonceRes.clientId.isBlank() || nonceRes.nonce.isBlank()) {
                return@runCatching GoogleSsoOutcome.FallbackToBrowser
            }
            when (
                val signIn = passkeyAuthenticator.signInWithGoogle(
                    activityContext = activityContext,
                    serverClientId = nonceRes.clientId,
                    nonce = nonceRes.nonce,
                    hostedDomain = null,
                )
            ) {
                GoogleSignInResult.Cancelled -> GoogleSsoOutcome.Cancelled
                is GoogleSignInResult.FallbackToBrowser,
                is GoogleSignInResult.Error,
                -> GoogleSsoOutcome.FallbackToBrowser
                is GoogleSignInResult.Success -> {
                    val loginRes = api.verifySocialGoogleIdToken(
                        SocialGoogleIdTokenRequest(
                            provider = providerId,
                            idToken = signIn.idToken,
                            nonce = nonceRes.nonce,
                            invite = invite,
                        ),
                    )
                    if (!loginRes.isSuccessful) {
                        error(parseErrorBody(loginRes.errorBody()?.string(), loginRes.code(), "Google sign-in failed"))
                    }
                    val body = loginRes.body()
                    if (body != null && !body.ok) {
                        error(body.error?.takeIf { it.isNotBlank() } ?: "Google sign-in failed")
                    }
                    val token = body?.sessionToken
                        ?: error("Server did not return a native session token.")
                    _pendingGateSlug.value = null
                    sessionStorage.saveSessionToken(token)
                    val session = api.getSession()
                    _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
                    onWidgetSync()
                    syncWatches(session.gate?.siteName.orEmpty())
                    GoogleSsoOutcome.SignedIn(session)
                }
            }
        }
    }

    suspend fun fetchSocialProvidersForInvite(serverUrl: String): List<PublicSocialProviderInfo> {
        val targetUrl = "${serverUrl.trimEnd('/')}/api/session"
        return runCatching { api.getSessionAtUrl(targetUrl).social }.getOrDefault(emptyList())
    }

    suspend fun signInWithGoogleNative(
        serverUrl: String,
        providerId: String,
        activityContext: Context,
    ): Result<GoogleSsoOutcome> {
        sessionStorage.setServerUrl(serverUrl)
        _ssoError.value = null
        pendingSsoState = null
        return runCatching {
            val nonceHttp = api.getGoogleSsoNonce(GoogleNonceRequest(provider = providerId))
            if (!nonceHttp.isSuccessful) {
                if (nonceHttp.code() == 404 || nonceHttp.code() == 400) {
                    return@runCatching GoogleSsoOutcome.FallbackToBrowser
                }
                error(parseErrorBody(nonceHttp.errorBody()?.string(), nonceHttp.code(), "Could not start Google Sign-In"))
            }
            val nonceRes = nonceHttp.body() ?: return@runCatching GoogleSsoOutcome.FallbackToBrowser
            if (nonceRes.clientId.isBlank() || nonceRes.nonce.isBlank()) {
                return@runCatching GoogleSsoOutcome.FallbackToBrowser
            }
            when (
                val signIn = passkeyAuthenticator.signInWithGoogle(
                    activityContext = activityContext,
                    serverClientId = nonceRes.clientId,
                    nonce = nonceRes.nonce,
                    hostedDomain = nonceRes.hostedDomain,
                )
            ) {
                GoogleSignInResult.Cancelled -> GoogleSsoOutcome.Cancelled
                is GoogleSignInResult.FallbackToBrowser -> GoogleSsoOutcome.FallbackToBrowser
                is GoogleSignInResult.Error -> error(signIn.message)
                is GoogleSignInResult.Success -> {
                    val loginRes = api.signInWithGoogleIdToken(
                        GoogleIdTokenRequest(
                            provider = providerId,
                            idToken = signIn.idToken,
                            nonce = nonceRes.nonce,
                        ),
                    )
                    if (!loginRes.isSuccessful) {
                        error(parseErrorBody(loginRes.errorBody()?.string(), loginRes.code(), "Google sign-in failed"))
                    }
                    val token = loginRes.body()?.sessionToken
                        ?: error("Server did not return a native session token.")
                    _pendingGateSlug.value = null
                    sessionStorage.saveSessionToken(token)
                    val session = api.getSession()
                    _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
                    onWidgetSync()
                    syncWatches(session.gate?.siteName.orEmpty())
                    GoogleSsoOutcome.SignedIn(session)
                }
            }
        }
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): Result<Unit> = runCatching {
        val res = api.changePassword(ChangePasswordRequest(currentPassword = currentPassword, newPassword = newPassword))
        if (!res.isSuccessful) error(parseErrorBody(res.errorBody()?.string(), res.code(), "Password change failed"))
        val session = api.getSession()
        _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
    }

    /**
     * Previews an invitation against [serverUrl] without mutating `sessionStorage.serverUrl` or
     * attaching the user's existing Bearer session token.
     */
    suspend fun checkInvite(serverUrl: String, token: String): Result<InviteCheckResponse> = runCatching {
        val targetUrl = "${serverUrl.trimEnd('/')}/api/invite/check"
        val res = api.checkInviteAtUrl(targetUrl, InviteCheckRequest(token = token))
        if (!res.isSuccessful) error(parseErrorBody(res.errorBody()?.string(), res.code(), "Invalid invitation link"))
        res.body() ?: error("Empty invitation response")
    }

    /**
     * Clears any prior session, switches `serverUrl` to the invite host, and activates the invited account.
     * Leaves the active route on [AppRoute.AcceptInvite] so post-invite security onboarding (passkey and
     * fingerprint lock) can complete before [completeInviteOnboarding] enters the app.
     */
    suspend fun acceptInvite(serverUrl: String, token: String, password: String): Result<SessionResponse> = runCatching {
        pendingSsoState = null
        pendingSocialState = null
        if (!sessionStorage.currentSessionToken().isNullOrBlank()) {
            val bioKeyId = sessionStorage.state.value.biometricKeyId?.takeIf { it.isNotBlank() }
            runCatching { onBeforeSignOut() }
            runCatching { api.signOut(bioKeyId) }
            sessionStorage.clearSessionToken()
        }
        sessionStorage.setServerUrl(serverUrl)
        val res = api.acceptInvite(AcceptInviteRequest(token = token, password = password))
        if (!res.isSuccessful) error(parseErrorBody(res.errorBody()?.string(), res.code(), "Could not accept invitation"))
        val sessionToken = res.body()?.sessionToken
            ?: error("Server did not return a native session token.")
        _pendingGateSlug.value = null
        sessionStorage.saveSessionToken(sessionToken)
        api.getSession()
    }

    /**
     * Registers a passkey right after invite acceptance while the fresh session does not require step-up.
     * Returns `Result.success(true)` when saved, `Result.success(false)` if the user cancelled Credential Manager,
     * or `Result.failure` on network/authenticator errors.
     */
    suspend fun registerPasskeyAfterInvite(
        activityContext: Context,
        label: String = defaultPasskeyLabel(),
    ): Result<Boolean> = runCatching {
        val optRes = api.getPasskeyRegistrationOptions()
        if (!optRes.isSuccessful) {
            error(parseErrorBody(optRes.errorBody()?.string(), optRes.code(), "Could not start passkey setup"))
        }
        val optionsJson = optRes.body()?.toString() ?: error("Empty passkey options")
        when (val created = passkeyAuthenticator.register(activityContext, optionsJson)) {
            PasskeyResult.Cancelled -> false
            is PasskeyResult.Error -> error(created.message)
            is PasskeyResult.Success -> {
                val payload = ApiClientFactory.json.parseToJsonElement(created.assertionJson)
                val saveRes = api.addPasskey(
                    PasskeyRegistrationRequest(
                        name = label.trim().take(40).ifBlank { "Android device" },
                        response = payload,
                    ),
                )
                if (!saveRes.isSuccessful) {
                    error(parseErrorBody(saveRes.errorBody()?.string(), saveRes.code(), "Could not save passkey"))
                }
                true
            }
        }
    }

    suspend fun enableBiometricLock() {
        sessionStorage.setBiometricLockEnabled(true)
    }

    fun completeInviteOnboarding() {
        refreshSessionInternal(syncWidgetsOnLogin = true)
    }

    fun cancelInvite() {
        refreshSession()
    }

    suspend fun completePasskeyStepUp(activityContext: Context): Result<Boolean> = runCatching {
        val optRes = stepUpApi.getStepUpOptions()
        if (!optRes.isSuccessful) error(parseErrorBody(optRes.errorBody()?.string(), optRes.code(), "Step-up passkey unavailable"))
        val optionsJson = optRes.body()?.toString() ?: error("Empty step-up options")
        when (val auth = passkeyAuthenticator.authenticate(activityContext, optionsJson)) {
            PasskeyResult.Cancelled -> false
            is PasskeyResult.Error -> error(auth.message)
            is PasskeyResult.Success -> {
                val assertionElement = ApiClientFactory.json.parseToJsonElement(auth.assertionJson)
                val confirmRes = stepUpApi.confirmStepUp(PasskeyAssertionRequest(response = assertionElement))
                if (!confirmRes.isSuccessful) error(parseErrorBody(confirmRes.errorBody()?.string(), confirmRes.code(), "Passkey confirmation refused"))
                true
            }
        }
    }

    suspend fun completePasswordStepUp(password: String): Result<Boolean> = runCatching {
        val confirmRes = stepUpApi.confirmStepUpWithPassword(StepUpPasswordRequest(password = password))
        if (!confirmRes.isSuccessful) error(parseErrorBody(confirmRes.errorBody()?.string(), confirmRes.code(), "Password confirmation refused"))
        true
    }

    private val biometricRegisterMutex = Mutex()

    /**
     * Silently enrolls a hardware-backed ECDSA P-256 keypair in Android Keystore and registers its public key
     * on the server while the session is fresh/strong. Serialized with [biometricRegisterMutex] and uses
     * per-keyId Keystore aliases so a failed or concurrent registration never overwrites a working key.
     */
    suspend fun ensureBiometricKeyRegistered(context: Context) {
        biometricRegisterMutex.withLock {
            val strongAvailable = withContext(Dispatchers.IO) {
                BiometricUnlockManager.isStrongBiometricAvailable(context)
            }
            if (!strongAvailable) return
            val loaded = sessionStorage.awaitLoaded()
            val existingId = loaded.biometricKeyId?.takeIf { it.isNotBlank() }
            if (existingId != null && withContext(Dispatchers.IO) { BiometricKeyManager.initSigningCrypto(existingId) != null }) {
                return
            }
            val mat = runCatching {
                withContext(Dispatchers.IO) { BiometricKeyManager.generateFreshKey() }
            }.getOrNull() ?: return
            val registered = runCatching {
                val res = stepUpApi.registerBiometricKey(
                    RegisterBiometricKeyRequest(
                        keyId = mat.keyId,
                        publicKeySpki = mat.publicKeySpkiBase64,
                        label = mat.label,
                    ),
                )
                res.isSuccessful
            }.getOrDefault(false)
            if (registered) {
                sessionStorage.setBiometricKeyId(mat.keyId)
                if (existingId != null && existingId != mat.keyId) {
                    BiometricKeyManager.deleteLocalKey(existingId)
                }
            } else {
                // Never leave an orphaned/unregistered keypair in Android Keystore.
                BiometricKeyManager.deleteLocalKey(mat.keyId)
            }
        }
    }

    suspend fun requestBiometricStepUpChallenge(): Result<Pair<String, String>> = runCatching {
        val loaded = sessionStorage.awaitLoaded()
        val keyId = loaded.biometricKeyId?.takeIf { it.isNotBlank() }
            ?: error("Fingerprint step-up key not registered on this device")
        val res = stepUpApi.getBiometricStepUpChallenge(BiometricChallengeRequest(keyId = keyId))
        if (!res.isSuccessful) {
            if (res.code() == 404) {
                sessionStorage.setBiometricKeyId(null)
                BiometricKeyManager.deleteLocalKey(keyId)
            }
            error(parseErrorBody(res.errorBody()?.string(), res.code(), "Fingerprint challenge unavailable"))
        }
        val body = res.body() ?: error("Empty biometric challenge")
        if (body.challenge.isBlank()) error("Empty biometric challenge")
        keyId to body.challenge
    }

    suspend fun submitSignedBiometricStepUp(keyId: String, challenge: String, signatureBase64: String): Result<Boolean> = runCatching {
        val confirmRes = stepUpApi.confirmStepUpWithBiometric(
            StepUpBiometricSignedRequest(
                biometricKeyId = keyId,
                challenge = challenge,
                signature = signatureBase64,
            ),
        )
        if (!confirmRes.isSuccessful) {
            val msg = parseErrorBody(confirmRes.errorBody()?.string(), confirmRes.code(), "Fingerprint confirmation refused")
            if (confirmRes.code() == 403 && (msg.contains("signature", ignoreCase = true) || msg.contains("not registered", ignoreCase = true))) {
                // Local keypair no longer matches server public key -> clear stale key so one passkey
                // confirmation re-registers a fresh matching hardware keypair automatically.
                sessionStorage.setBiometricKeyId(null)
                BiometricKeyManager.deleteLocalKey(keyId)
                error("Fingerprint key out of sync. Confirm once with your Passkey to re-sync fingerprint.")
            }
            error(msg)
        }
        true
    }

    fun onGateSelected(gate: GateInfoDto) {
        val current = (_bootstrap.value as? BootstrapState.Ready)?.session
        val updatedSession = current?.copy(gate = gate)
        val dest = if (gate.role.equals("resident", ignoreCase = true)) {
            AppRoute.ResidentPortal(gate.phoneNumber)
        } else {
            AppRoute.StaffGate(gate.phoneNumber)
        }
        _bootstrap.value = BootstrapState.Ready(dest, updatedSession)
        onWidgetSync()
        syncWatches(gate.siteName)
        // Refresh /api/session so gate-scoped fields like `hasPortalUnit` reflect the newly opened gate.
        viewModelScope.launch {
            runCatching { api.getSession() }.onSuccess { fresh ->
                if (fresh.loggedIn) {
                    val active = _bootstrap.value as? BootstrapState.Ready
                    if (active != null && active.startRoute == dest) {
                        _bootstrap.value = BootstrapState.Ready(dest, fresh)
                    }
                }
            }
        }
    }

    fun openResidentPortal(gatePhone: String) {
        val current = (_bootstrap.value as? BootstrapState.Ready)?.session
        _bootstrap.value = BootstrapState.Ready(AppRoute.ResidentPortal(gatePhone), current)
    }

    fun openStaffGate(gatePhone: String) {
        val current = (_bootstrap.value as? BootstrapState.Ready)?.session
        _bootstrap.value = BootstrapState.Ready(AppRoute.StaffGate(gatePhone), current)
    }

    fun returnToGatePicker() {
        viewModelScope.launch {
            runCatching { api.closeGate() }
            sessionStorage.setLastGatePhone(null)
            val current = (_bootstrap.value as? BootstrapState.Ready)?.session
            _bootstrap.value = BootstrapState.Ready(AppRoute.GatePicker, current?.copy(gate = null, hasPortalUnit = false))
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            sessionStorage.setThemeMode(mode)
        }
    }

    fun cycleThemeMode() {
        viewModelScope.launch {
            val next = when (sessionStorage.state.value.themeMode) {
                ThemeMode.SYSTEM -> ThemeMode.LIGHT
                ThemeMode.LIGHT -> ThemeMode.DARK
                ThemeMode.DARK -> ThemeMode.SYSTEM
            }
            sessionStorage.setThemeMode(next)
        }
    }

    fun updateActiveGateBranding(
        gatePhone: String,
        branding: GateBrandingState,
    ) {
        val current = _bootstrap.value as? BootstrapState.Ready ?: return
        val session = current.session ?: return
        val gate = session.gate ?: return
        if (gate.phoneNumber != gatePhone) return
        _bootstrap.value = current.copy(
            session = session.copy(
                gate = gate.copy(
                    logoUrl = branding.logoUrl,
                    logoDarkUrl = branding.logoDarkUrl,
                    bannerUrl = branding.bannerUrl,
                    bannerDarkUrl = branding.bannerDarkUrl,
                    logoMode = branding.logoMode,
                    logoSlug = branding.logoSlug,
                ),
            ),
        )
    }

    fun updateActiveGateConnType(
        gatePhone: String,
        connType: String,
        capabilities: GateCapabilities,
    ) {
        val current = _bootstrap.value as? BootstrapState.Ready ?: return
        val session = current.session ?: return
        val gate = session.gate ?: return
        if (gate.phoneNumber != gatePhone) return
        _bootstrap.value = current.copy(
            session = session.copy(gate = gate.copy(connType = connType, capabilities = capabilities)),
        )
    }

    fun signOut() {
        pendingSsoState = null
        pendingSocialState = null
        socialLinkEvents?.resetReplayCache()
        _pendingGateSlug.value = null
        _pendingServerSwitch.value = null
        viewModelScope.launch {
            val bioKeyId = sessionStorage.state.value.biometricKeyId?.takeIf { it.isNotBlank() }
            runCatching { onBeforeSignOut() }
            runCatching { api.signOut(bioKeyId) }
            sessionStorage.clearSessionToken()
            launch(Dispatchers.IO) { runCatching { onWatchSignOut() } }
            val info = if (sessionStorage.currentServerUrl().isNotBlank()) {
                runCatching { api.getSession() }.getOrNull()
            } else {
                null
            }
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
            onWidgetSync()
        }
    }

    companion object {
        internal const val SSO_VERIFIER_TTL_MS = 600_000L
        private val refreshTraceCookie = AtomicInteger(1)
        private val SSO_CODE_RE = Regex("^[A-Za-z0-9_-]{8,128}$")
        private val SOCIAL_LINKED_PROVIDER_RE = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
        private val CONTROL_AND_WHITESPACE_RE = Regex("[\\r\\n\\u0000-\\u001F\\u007F]+")
        private val SOCIAL_ERROR_ALLOWLIST: List<Pair<Regex, String>> = listOf(
            Regex("already been accepted", RegexOption.IGNORE_CASE) to
                "This invitation has already been accepted. Please sign in instead.",
            Regex("different (?:community )?gate", RegexOption.IGNORE_CASE) to
                "This invitation belongs to a different community gate.",
            Regex("resident portal invitations", RegexOption.IGNORE_CASE) to
                "Social sign-in is only available for Resident Portal invitations.",
            Regex("invitation", RegexOption.IGNORE_CASE) to
                "This invitation link is invalid, used, or expired. Ask your property manager to send a new one.",
            Regex("already linked to another (?:user|account)", RegexOption.IGNORE_CASE) to
                "This social account is already linked to another DoorKing user.",
            Regex("also manages gates as staff|belongs to a staff|staff/admin|staff account|cannot auto-?link", RegexOption.IGNORE_CASE) to
                "This email belongs to an account that manages gates as staff. Sign in with your password, passkey, or staff SSO and link this social login in Account Settings.",
            Regex("not enabled for this gate", RegexOption.IGNORE_CASE) to
                "Social sign-in is not enabled for this gate.",
            Regex("limited to resident portal|only available for resident portal|resident portal only|resident portal access", RegexOption.IGNORE_CASE) to
                "Social sign-in is limited to Resident Portal access. Sign in with your password, passkey, or staff SSO.",
            Regex("no resident portal account linked", RegexOption.IGNORE_CASE) to
                "No Resident Portal account is linked to this social login. Accept your community invitation link or sign in with your password and link it in Account Settings.",
            Regex("sign in first to link", RegexOption.IGNORE_CASE) to
                "Sign in first to link a social account in Account Settings.",
            Regex("provider is not available|not available right now", RegexOption.IGNORE_CASE) to
                "That social sign-in provider is not available right now.",
            Regex("another browser or tab", RegexOption.IGNORE_CASE) to
                "This sign-in was started in another browser or tab. Please try again in the same window.",
            Regex("expired|already used", RegexOption.IGNORE_CASE) to
                "This sign-in link has expired or was already used. Please try signing in again.",
            Regex("didn't sign you in|authorization code|didn't say who you are|could not be verified|could not start|sign-in failed", RegexOption.IGNORE_CASE) to
                "Social sign-in failed. Please try again.",
        )

        internal fun formatSocialProviderName(providerId: String): String = when (providerId.trim().lowercase()) {
            "google" -> "Google"
            "microsoft" -> "Microsoft"
            "apple" -> "Apple"
            "facebook" -> "Facebook"
            "linkedin" -> "LinkedIn"
            else -> providerId.trim().replaceFirstChar { it.uppercase() }.ifBlank { "social" }
        }

        internal fun formatSocialLinkedMessage(providerId: String): String =
            "Linked ${formatSocialProviderName(providerId)} sign-in."

        internal fun defaultPasskeyLabel(): String =
            listOfNotNull(Build.MANUFACTURER?.trim(), Build.MODEL?.trim())
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { "Android device" }

        internal fun mapSsoErrorMessage(rawError: String?): String = when (rawError?.trim()?.lowercase()) {
            "access_denied", "cancelled", "canceled" -> "Single sign-in was cancelled."
            "invalid_request", "invalid_state", "state_mismatch" -> "Single sign-in session expired. Try again."
            "unauthorized", "forbidden", "no_account", "user_not_found" ->
                "Your account is not authorized on this DoorKing server."
            "server_error", "temporarily_unavailable" ->
                "The identity provider is temporarily unavailable. Try again."
            "provider_disabled", "sso_disabled" -> "Single sign-on is disabled on this server."
            else -> "Single sign-in failed. Please try again."
        }

        internal fun mapSocialErrorMessage(rawError: String?): String {
            val sanitized = rawError
                ?.replace(CONTROL_AND_WHITESPACE_RE, " ")
                ?.trim()
                ?.take(240)
                .orEmpty()
            if (sanitized.isEmpty()) return "Social sign-in failed. Please try again."
            when (sanitized.lowercase()) {
                "access_denied", "cancelled", "canceled" -> return "Social sign-in was cancelled."
                "invalid_request", "invalid_state", "state_mismatch" -> return "Social sign-in session expired. Try again."
                "unauthorized", "forbidden", "no_account", "user_not_found" ->
                    return "No Resident Portal account matches this social sign-in."
                "invite_invalid", "invite_expired" -> return "This invitation link is invalid or expired."
                "server_error", "temporarily_unavailable" ->
                    return "The sign-in provider is temporarily unavailable. Try again."
                "provider_disabled", "social_disabled" -> return "Resident social sign-in is disabled on this server."
            }
            if (sanitized.contains('<') || sanitized.contains('>') || sanitized.contains("javascript:", ignoreCase = true)) {
                return "Social sign-in failed. Please try again."
            }
            for ((pattern, safeMessage) in SOCIAL_ERROR_ALLOWLIST) {
                if (pattern.containsMatchIn(sanitized)) return safeMessage.take(240)
            }
            return "Social sign-in failed. Please try again."
        }

        private fun parseErrorBody(raw: String?, code: Int, fallback: String): String {
            if (!raw.isNullOrBlank()) {
                val parsed = runCatching { ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw) }.getOrNull()
                if (parsed != null && parsed.error.isNotBlank()) return parsed.error
            }
            return "$fallback (HTTP $code)"
        }

        fun resolveStartRoute(session: SessionResponse, lastGatePhone: String?): AppRoute {
            if (!session.loggedIn) return AppRoute.SignIn
            if (session.mustChangePassword) return AppRoute.ForcedPasswordChange
            val openPhone = session.gate?.phoneNumber ?: lastGatePhone
            if (session.isResidentOnly && !openPhone.isNullOrBlank()) {
                return AppRoute.ResidentPortal(openPhone)
            }
            if (!session.isResidentOnly && !openPhone.isNullOrBlank() && session.gate != null) {
                return AppRoute.StaffGate(openPhone)
            }
            return AppRoute.GatePicker
        }

        fun factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SessionBootstrapViewModel(
                    sessionStorage = container.sessionStorage,
                    api = container.api,
                    authEvents = container.authEvents,
                    passkeyAuthenticator = container.passkeyAuthenticator,
                    ssoCallbacks = container.ssoCallbacks,
                    socialCallbacks = container.socialCallbacks,
                    socialLinkEvents = container.socialLinkEvents,
                    inviteLinks = container.inviteLinks,
                    configureLinks = container.configureLinks,
                    onWidgetSync = { GateWidgetUpdater.enqueueSync(container.appContext) },
                    onWatchSync = { gateName ->
                        WearPhoneSyncHelper.pushSessionToWatches(
                            context = container.appContext,
                            sessionStore = container.sessionStorage,
                            gateName = gateName,
                        )
                    },
                    onWatchSignOut = {
                        WearPhoneSyncHelper.clearWatchSessions(container.appContext)
                    },
                    onBeforeSignOut = {
                        FirebaseHelper.unregisterCurrentDevice(
                            container.appContext,
                            container.api,
                            container.sessionStorage,
                        )
                    },
                    stepUpApi = container.stepUpApi,
                ) as T
        }
    }
}

@Composable
fun DoorkingNavRoot(container: AppContainer) {
    val factory = remember(container) { SessionBootstrapViewModel.factory(container) }
    val vm: SessionBootstrapViewModel = viewModel(factory = factory)
    val bootstrap by vm.bootstrap.collectAsStateWithLifecycle()
    val ssoError by vm.ssoError.collectAsStateWithLifecycle()
    val pendingServerSwitch by vm.pendingServerSwitch.collectAsStateWithLifecycle()
    val configureNotice by vm.configureNotice.collectAsStateWithLifecycle()
    val storedAuth by container.sessionStorage.state.collectAsStateWithLifecycle()
    val pendingStepUp by container.stepUpCoordinator.pending.collectAsStateWithLifecycle()
    val backStack = remember { mutableStateListOf<AppRoute>(AppRoute.Splash) }
    val rootSnackbar = remember { SnackbarHostState() }
    val currentSession = (bootstrap as? BootstrapState.Ready)?.session

    ReportDrawnWhen { bootstrap !is BootstrapState.Loading }

    LaunchedEffect(configureNotice) {
        val msg = configureNotice ?: return@LaunchedEffect
        rootSnackbar.showSnackbar(msg)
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
                sessionStorage = container.sessionStorage,
            )
            vm.ensureBiometricKeyRegistered(container.appContext)
        }
    }

    if (pendingStepUp != null) {
        StepUpConfirmationDialog(
            pending = pendingStepUp!!,
            biometricKeyId = storedAuth.biometricKeyId,
            onRequestBiometricChallenge = { vm.requestBiometricStepUpChallenge() },
            onSubmitBiometricSignature = { keyId, challenge, sig -> vm.submitSignedBiometricStepUp(keyId, challenge, sig) },
            onConfirmPasskey = { ctx ->
                vm.completePasskeyStepUp(ctx).also { if (it.getOrDefault(false)) vm.ensureBiometricKeyRegistered(container.appContext) }
            },
            onConfirmPassword = { pw ->
                vm.completePasswordStepUp(pw).also { if (it.getOrDefault(false)) vm.ensureBiometricKeyRegistered(container.appContext) }
            },
            onResolve = container.stepUpCoordinator::resolve,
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
                    "You are currently signed in to $oldHost. Switching will sign you out of $oldHost and connect DoorKing Gate to $newHost.",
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
            },
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ErrorBanner(message = msg)
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                            FullScreenLoading("Connecting to DoorKing…")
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
                                onLookupAuth = vm::lookupAuth,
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
                                onCancel = vm::cancelInvite,
                            )
                        }

                        AppRoute.ForcedPasswordChange -> NavEntry(key) {
                            ForcedPasswordChangeScreen(
                                username = currentSession?.user.orEmpty(),
                                onChangePassword = vm::changePassword,
                                onSignOut = vm::signOut,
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
                                onGateConnTypeChanged = { connType, capabilities ->
                                    vm.updateActiveGateConnType(key.gatePhone, connType, capabilities)
                                },
                            )
                        }
                    }
                },
            )
        }
        SnackbarHost(
            hostState = rootSnackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StandaloneUserSettingsScreen(
    container: AppContainer,
    session: SessionResponse?,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onBack: () -> Unit,
    onSignOut: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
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
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(padding)
                .padding(padding),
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
            )
        }
    }
}

@Composable
private fun StepUpConfirmationDialog(
    pending: PendingStepUp,
    biometricKeyId: String?,
    onRequestBiometricChallenge: suspend () -> Result<Pair<String, String>>,
    onSubmitBiometricSignature: suspend (keyId: String, challenge: String, signatureBase64: String) -> Result<Boolean>,
    onConfirmPasskey: suspend (Context) -> Result<Boolean>,
    onConfirmPassword: suspend (String) -> Result<Boolean>,
    onResolve: (Boolean) -> Unit,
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
                                runCatching { BiometricKeyManager.signChallenge(unlockedSig, challenge) }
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
                        },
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
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (usePasswordMode && canUsePassword) {
                    PasswordOutlinedField(
                        value = password,
                        onValueChange = { password = it },
                        label = "Current password",
                        enabled = !busy,
                        onDone = { submitPassword() },
                        modifier = Modifier.fillMaxWidth(),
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
                        },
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
                        },
                    ) {
                        Text(
                            if (usePasswordMode) {
                                if (biometricAvailable) "Use fingerprint instead" else "Use passkey instead"
                            } else {
                                "Use password instead"
                            },
                        )
                    }
                }
                if (error != null) ErrorBanner(error!!)
            }
        },
        confirmButton = {
            if (usePasswordMode && canUsePassword) {
                Button(
                    enabled = !busy && password.isNotBlank(),
                    onClick = { submitPassword() },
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
                    onClick = { triggerBiometric() },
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
                    },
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
        },
    )
}
