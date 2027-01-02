package com.doorking.gate.navigation

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Trace
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.doorking.gate.AppContainer
import com.doorking.gate.SocialLinkEvent
import com.doorking.gate.core.auth.BiometricKeyManager
import com.doorking.gate.core.auth.BiometricUnlockManager
import com.doorking.gate.core.auth.GoogleSignInResult
import com.doorking.gate.core.auth.PasskeyAuthenticator
import com.doorking.gate.core.auth.PasskeyResult
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.SessionTerminator
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.normalizeServerUrl
import com.doorking.gate.core.auth.serverOriginOf
import com.doorking.gate.core.auth.stripDefaultPort
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.AcceptInviteRequest
import com.doorking.gate.core.network.ApiClientFactory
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
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.ui.components.GateBrandingState
import com.doorking.gate.feature.admin.GateResourcesRegistry
import com.doorking.gate.feature.auth.ParsedConfigureLink
import com.doorking.gate.feature.auth.ParsedInviteLink
import com.doorking.gate.feature.auth.parseConfigureDeepLink
import com.doorking.gate.feature.auth.parseInviteDeepLink
import com.doorking.gate.feature.auth.parseSocialCallbackDeepLink
import com.doorking.gate.wear.WearPhoneSyncHelper
import com.doorking.gate.widget.GateWidgetUpdater
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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

@OptIn(ExperimentalCoroutinesApi::class)
class SessionBootstrapViewModel(
    private val sessionStorage: SessionStorage,
    private val api: DoorkingApi,
    private val authEvents: AuthEventBus,
    private val passkeyAuthenticator: PasskeyAuthenticator,
    private val sessionTerminator: SessionTerminator,
    private val ssoCallbacks: SharedFlow<Uri>? = null,
    private val socialCallbacks: SharedFlow<Uri>? = null,
    private val socialLinkEvents: MutableSharedFlow<SocialLinkEvent>? = null,
    private val inviteLinks: SharedFlow<Uri>? = null,
    private val configureLinks: SharedFlow<Uri>? = null,
    private val onWidgetSync: () -> Unit = {},
    private val onWatchSync: suspend (gateName: String) -> Unit = {},
    private val stepUpApi: DoorkingApi = api,
    private val clockMs: () -> Long = System::currentTimeMillis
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

    private val _pendingInvite = MutableStateFlow<ParsedInviteLink?>(null)
    val pendingInvite: StateFlow<ParsedInviteLink?> = _pendingInvite.asStateFlow()

    @Volatile
    private var pendingSsoState: PendingSsoState? = null

    @Volatile
    private var pendingSocialState: PendingSsoState? = null

    private var activeGateRefreshJob: Job? = null
    private val activeGateRefreshSeq = AtomicInteger(0)

    private fun cancelActiveGateRefresh() {
        activeGateRefreshSeq.incrementAndGet()
        activeGateRefreshJob?.cancel()
        activeGateRefreshJob = null
    }

    init {
        viewModelScope.launch {
            sessionStorage.state.collect { stored ->
                GateResourcesRegistry.syncSession(stored.serverUrl, stored.sessionToken)
            }
        }
        refreshSession()
        viewModelScope.launch {
            authEvents.events.collect { event ->
                when (event) {
                    AuthEvent.SessionExpired -> {
                        GateResourcesRegistry.resetAll()
                        cancelActiveGateRefresh()
                        pendingSsoState = null
                        socialLinkEvents?.resetReplayCache()
                        _pendingGateSlug.value = null
                        _pendingServerSwitch.value = null
                        val onAcceptInvite = (_bootstrap.value as? BootstrapState.Ready)?.startRoute ==
                            AppRoute.AcceptInvite &&
                            _pendingInvite.value != null
                        if (onAcceptInvite) {
                            _bootstrap.value = BootstrapState.Ready(AppRoute.AcceptInvite, null)
                        } else {
                            pendingSocialState = null
                            _pendingInvite.value = null
                            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, null)
                        }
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
        _pendingInvite.value = parsed
        val readyState = bootstrap.first { it !is BootstrapState.Loading }
        val currentSession = (readyState as? BootstrapState.Ready)?.session
        _bootstrap.value = BootstrapState.Ready(AppRoute.AcceptInvite, currentSession)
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
        val currentServer = stored.serverUrl.ifBlank {
            stored.tokenServerOrigin?.let(::stripDefaultPort).orEmpty()
        }
        val currentOrigin = serverOriginOf(currentServer) ?: stored.tokenServerOrigin
        val newOrigin = serverOriginOf(link.serverUrl)
        if (currentOrigin != null && newOrigin != null && currentOrigin.equals(newOrigin, ignoreCase = true)) {
            _pendingServerSwitch.value = null
            if (signedIn) {
                val host = link.serverUrl.removePrefix("https://").removePrefix("http://")
                _configureNotice.value = "Already connected to $host."
                return
            }
            _ssoError.value = null
            _pendingGateSlug.value = link.gateSlug
            val info = runCatchingNonFatal { api.getSession(gate = link.gateSlug) }.getOrNull()
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
            return
        }
        if (currentServer.isNotBlank() || signedIn) {
            _pendingServerSwitch.value = PendingServerSwitch(
                currentServerUrl = currentServer,
                targetLink = link
            )
            return
        }
        _ssoError.value = null
        _pendingServerSwitch.value = null
        _pendingGateSlug.value = link.gateSlug
        sessionStorage.setServerUrl(link.serverUrl)
        val info = runCatchingNonFatal { api.getSession(gate = link.gateSlug) }.getOrNull()
        _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
        val host = link.serverUrl.removePrefix("https://").removePrefix("http://")
        _configureNotice.value = "Server set to $host."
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
        cancelActiveGateRefresh()
        pendingSsoState = null
        pendingSocialState = null
        socialLinkEvents?.resetReplayCache()
        _pendingInvite.value = null
        _pendingServerSwitch.value = null
        _ssoError.value = null
        sessionTerminator.endSession(notifyServer = true).join()
        _pendingGateSlug.value = targetLink.gateSlug
        sessionStorage.setServerUrl(targetLink.serverUrl)
        val info = runCatchingNonFatal { api.getSession(gate = targetLink.gateSlug) }.getOrNull()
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
        val expectedOrigin = pending.serverOrigin
        runCatchingNonFatal {
            val body = api.exchangeNativeSso(NativeSsoExchangeRequest(code = cleanCode, verifier = pending.verifier))
            val token = body.sessionToken ?: error("Server did not return a native session token.")
            pendingSsoState = null
            if (!sessionStorage.saveSessionToken(token, expectedOrigin)) {
                error(SERVER_CHANGED_ERROR)
            }
            _pendingGateSlug.value = null
            val session = api.getSession()
            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
            onWidgetSync()
            syncWatches(session.gate?.siteName.orEmpty())
        }.onFailure { err ->
            val info = runCatchingNonFatal { api.getSession(gate = _pendingGateSlug.value) }.getOrNull()
            _ssoError.value = ApiClientFactory.parseErrorMessage(err, "SSO sign-in failed")
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
        }
    }

    private suspend fun handleSsoCallback(uri: Uri) {
        handleSsoCallbackParams(
            code = uri.getQueryParameter("code"),
            errParam = uri.getQueryParameter("error")
        )
    }

    internal suspend fun handleSocialCallbackParams(code: String?, errParam: String?, linked: String? = null) {
        val loaded = sessionStorage.awaitLoaded()
        if (!loaded.sessionToken.isNullOrBlank()) {
            val hadPendingSignIn = pendingSocialState != null
            pendingSocialState = null
            val cleanLinked = linked?.trim()?.lowercase()?.takeIf { SOCIAL_LINKED_PROVIDER_RE.matches(it) }
            if (cleanLinked != null) {
                socialLinkEvents?.tryEmit(
                    SocialLinkEvent.Linked(
                        providerId = cleanLinked,
                        message = formatSocialLinkedMessage(cleanLinked)
                    )
                )
            } else if (!errParam.isNullOrBlank() && !hadPendingSignIn) {
                socialLinkEvents?.tryEmit(
                    SocialLinkEvent.Error(message = mapSocialErrorMessage(errParam))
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
        val expectedOrigin = pending.serverOrigin
        runCatchingNonFatal {
            val body = api.exchangeSocialNative(
                SocialNativeExchangeRequest(code = cleanCode, verifier = pending.verifier)
            )
            if (!body.ok) {
                error(body.error?.takeIf { it.isNotBlank() } ?: "Social sign-in failed")
            }
            val token = body.sessionToken
                ?: error("Server did not return a native session token.")
            pendingSocialState = null
            if (!sessionStorage.saveSessionToken(token, expectedOrigin)) {
                error(SERVER_CHANGED_ERROR)
            }
            _pendingGateSlug.value = null
            val session = api.getSession()
            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
            onWidgetSync()
            syncWatches(session.gate?.siteName.orEmpty())
        }.onFailure { err ->
            val info = runCatchingNonFatal { api.getSession(gate = _pendingGateSlug.value) }.getOrNull()
            _ssoError.value = ApiClientFactory.parseErrorMessage(err, "Social sign-in failed")
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
        }
    }

    private suspend fun handleSocialCallback(uri: Uri) {
        val parsed = parseSocialCallbackDeepLink(uri) ?: return
        handleSocialCallbackParams(
            code = parsed.code,
            errParam = parsed.error,
            linked = parsed.linked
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
            runCatchingNonFatal { onWatchSync(gateName) }
        }
    }

    fun refreshSession() {
        refreshSessionInternal(syncWidgetsOnLogin = false)
    }

    private fun refreshSessionInternal(syncWidgetsOnLogin: Boolean) {
        viewModelScope.launch {
            val traceCookie = refreshTraceCookie.getAndIncrement()
            runCatchingNonFatal { Trace.beginAsyncSection("Doorking:refreshSession", traceCookie) }
            try {
                _bootstrap.value = BootstrapState.Loading
                val stored = sessionStorage.awaitLoaded()
                if (stored.serverUrl.isBlank()) {
                    _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, null)
                    return@launch
                }
                if (stored.sessionToken.isNullOrBlank()) {
                    val info = runCatchingNonFatal { api.getSession(gate = _pendingGateSlug.value) }.getOrNull()
                    _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
                    return@launch
                }
                runCatchingNonFatal { api.getSession() }
                    .onSuccess { session ->
                        if (!session.loggedIn) {
                            sessionStorage.clearSessionToken()
                            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, session)
                        } else {
                            _pendingGateSlug.value = null
                            _bootstrap.value =
                                BootstrapState.Ready(resolveStartRoute(session, stored.lastGatePhone), session)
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
                runCatchingNonFatal { Trace.endAsyncSection("Doorking:refreshSession", traceCookie) }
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
        return runCatchingNonFatal { api.getSession(gate = _pendingGateSlug.value) }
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
            api.lookupAuth(AuthLookupRequest(identifier = trimmed))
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
        val expectedOrigin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        pendingSsoState = null
        pendingSocialState = null
        return runCatchingNonFatal {
            val response = api.signIn(LoginRequest(user = identifier.trim(), password = password))
            val token = response.sessionToken
                ?: error("Server did not return a native session token. Update the server to the latest build.")
            if (!sessionStorage.saveSessionToken(token, expectedOrigin)) {
                error(SERVER_CHANGED_ERROR)
            }
            _pendingGateSlug.value = null
            val session = api.getSession()
            _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
            onWidgetSync()
            syncWatches(session.gate?.siteName.orEmpty())
            session
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Sign-in failed"), err)
        }
    }

    suspend fun completeFirstSetup(
        serverUrl: String,
        setupCode: String,
        username: String,
        password: String,
        email: String?
    ): Result<SessionResponse> {
        sessionStorage.setServerUrl(serverUrl)
        val expectedOrigin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        pendingSsoState = null
        pendingSocialState = null
        return try {
            val response = api.firstSetup(
                FirstSetupRequest(
                    setupCode = setupCode.trim(),
                    username = username.trim(),
                    password = password,
                    email = email?.trim()?.takeIf { it.isNotBlank() }
                )
            )
            val token = response.sessionToken
                ?: error("Server did not return a native session token. Update the server to the latest build.")
            if (!sessionStorage.saveSessionToken(token, expectedOrigin)) {
                error(SERVER_CHANGED_ERROR)
            }
            _pendingGateSlug.value = null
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
        val expectedOrigin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        pendingSsoState = null
        pendingSocialState = null
        return runCatchingNonFatal {
            val optionsJson = api.getPasskeySignInOptions().toString()
            when (val auth = passkeyAuthenticator.authenticate(activityContext, optionsJson)) {
                PasskeyResult.Cancelled -> null

                is PasskeyResult.Error -> error(auth.message)

                is PasskeyResult.Success -> {
                    val assertionElement = ApiClientFactory.json.parseToJsonElement(auth.assertionJson)
                    val loginBody = api.signInWithPasskey(PasskeyAssertionRequest(response = assertionElement))
                    val token = loginBody.sessionToken
                        ?: error("Server did not return a native session token.")
                    if (!sessionStorage.saveSessionToken(token, expectedOrigin)) {
                        error(SERVER_CHANGED_ERROR)
                    }
                    _pendingGateSlug.value = null
                    val session = api.getSession()
                    _bootstrap.value =
                        BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
                    onWidgetSync()
                    syncWatches(session.gate?.siteName.orEmpty())
                    session
                }
            }
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Passkey sign-in failed"), err)
        }
    }

    suspend fun requestPasswordReset(serverUrl: String, identifier: String): Result<String> {
        val prevOrigin = serverOriginOf(sessionStorage.currentServerUrl())
        sessionStorage.setServerUrl(serverUrl)
        if (serverOriginOf(sessionStorage.currentServerUrl()) != prevOrigin) {
            pendingSsoState = null
        }
        return runCatchingNonFatal {
            val body = api.requestPasswordReset(PasswordResetRequest(identifier = identifier))
            body.message.ifBlank { "If that account exists, a reset link is on its way." }
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Could not send reset link"), err)
        }
    }

    suspend fun startSso(serverUrl: String, providerId: String): Result<String> {
        sessionStorage.setServerUrl(serverUrl)
        val origin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        _ssoError.value = null
        pendingSsoState = null
        pendingSocialState = null
        return runCatchingNonFatal {
            val body = api.startSso(SsoStartRequest(provider = providerId, native = true))
            val verifier = body.nativeVerifier
                ?: error("Server did not return native SSO verifier. Update the server to the latest build.")
            pendingSsoState = PendingSsoState(
                verifier = verifier,
                serverOrigin = origin,
                createdAtMs = clockMs()
            )
            body.url
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Could not start SSO"), err)
        }
    }

    suspend fun startSocial(serverUrl: String, providerId: String, invite: String? = null): Result<String> {
        if (!invite.isNullOrBlank() && !sessionStorage.currentSessionToken().isNullOrBlank()) {
            sessionTerminator.endSession(notifyServer = true).join()
        }
        sessionStorage.setServerUrl(serverUrl)
        val origin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        _ssoError.value = null
        pendingSsoState = null
        pendingSocialState = null
        return runCatchingNonFatal {
            val body = api.startSocial(
                SocialStartRequest(
                    provider = providerId,
                    invite = invite,
                    native = true,
                    gateSlug = _pendingGateSlug.value
                )
            )
            val verifier = body.nativeVerifier
                ?: error("Server did not return native social verifier. Update the server to the latest build.")
            pendingSocialState = PendingSsoState(
                verifier = verifier,
                serverOrigin = origin,
                createdAtMs = clockMs()
            )
            body.url
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Could not start social sign-in"), err)
        }
    }

    suspend fun signInWithSocialGoogleNative(
        serverUrl: String,
        providerId: String,
        activityContext: Context,
        invite: String? = null
    ): Result<GoogleSsoOutcome> {
        if (!invite.isNullOrBlank() && !sessionStorage.currentSessionToken().isNullOrBlank()) {
            sessionTerminator.endSession(notifyServer = true).join()
        }
        sessionStorage.setServerUrl(serverUrl)
        val expectedOrigin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        _ssoError.value = null
        pendingSsoState = null
        pendingSocialState = null
        return runCatchingNonFatal {
            val nonceHttp = api.getSocialGoogleNonce(SocialGoogleNonceRequest(provider = providerId))
            if (!nonceHttp.isSuccessful) {
                if (nonceHttp.code() == 404 || nonceHttp.code() == 400) {
                    return@runCatchingNonFatal GoogleSsoOutcome.FallbackToBrowser
                }
                error(nonceHttp.parseApiError("Could not start Google Sign-In"))
            }
            val nonceRes = nonceHttp.body() ?: return@runCatchingNonFatal GoogleSsoOutcome.FallbackToBrowser
            if (nonceRes.clientId.isBlank() || nonceRes.nonce.isBlank()) {
                return@runCatchingNonFatal GoogleSsoOutcome.FallbackToBrowser
            }
            when (
                val signIn = passkeyAuthenticator.signInWithGoogle(
                    activityContext = activityContext,
                    serverClientId = nonceRes.clientId,
                    nonce = nonceRes.nonce,
                    hostedDomain = null
                )
            ) {
                GoogleSignInResult.Cancelled -> GoogleSsoOutcome.Cancelled

                is GoogleSignInResult.FallbackToBrowser,
                is GoogleSignInResult.Error
                -> GoogleSsoOutcome.FallbackToBrowser

                is GoogleSignInResult.Success -> {
                    val body = api.verifySocialGoogleIdToken(
                        SocialGoogleIdTokenRequest(
                            provider = providerId,
                            idToken = signIn.idToken,
                            nonce = nonceRes.nonce,
                            invite = invite
                        )
                    )
                    if (!body.ok) {
                        error(body.error?.takeIf { it.isNotBlank() } ?: "Google sign-in failed")
                    }
                    val token = body.sessionToken
                        ?: error("Server did not return a native session token.")
                    if (!sessionStorage.saveSessionToken(token, expectedOrigin)) {
                        error(SERVER_CHANGED_ERROR)
                    }
                    _pendingGateSlug.value = null
                    val session = api.getSession()
                    _bootstrap.value =
                        BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
                    onWidgetSync()
                    syncWatches(session.gate?.siteName.orEmpty())
                    GoogleSsoOutcome.SignedIn(session)
                }
            }
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Google sign-in failed"), err)
        }
    }

    suspend fun fetchSocialProvidersForInvite(serverUrl: String): List<PublicSocialProviderInfo> {
        val targetUrl = "${serverUrl.trimEnd('/')}/api/session"
        return runCatchingNonFatal { api.getSessionAtUrl(targetUrl).social }.getOrDefault(emptyList())
    }

    suspend fun signInWithGoogleNative(
        serverUrl: String,
        providerId: String,
        activityContext: Context
    ): Result<GoogleSsoOutcome> {
        sessionStorage.setServerUrl(serverUrl)
        val expectedOrigin = serverOriginOf(sessionStorage.currentServerUrl())
            ?: return Result.failure(IllegalArgumentException("Invalid server URL"))
        _ssoError.value = null
        pendingSsoState = null
        return runCatchingNonFatal {
            val nonceHttp = api.getGoogleSsoNonce(GoogleNonceRequest(provider = providerId))
            if (!nonceHttp.isSuccessful) {
                if (nonceHttp.code() == 404 || nonceHttp.code() == 400) {
                    return@runCatchingNonFatal GoogleSsoOutcome.FallbackToBrowser
                }
                error(nonceHttp.parseApiError("Could not start Google Sign-In"))
            }
            val nonceRes = nonceHttp.body() ?: return@runCatchingNonFatal GoogleSsoOutcome.FallbackToBrowser
            if (nonceRes.clientId.isBlank() || nonceRes.nonce.isBlank()) {
                return@runCatchingNonFatal GoogleSsoOutcome.FallbackToBrowser
            }
            when (
                val signIn = passkeyAuthenticator.signInWithGoogle(
                    activityContext = activityContext,
                    serverClientId = nonceRes.clientId,
                    nonce = nonceRes.nonce,
                    hostedDomain = nonceRes.hostedDomain
                )
            ) {
                GoogleSignInResult.Cancelled -> GoogleSsoOutcome.Cancelled

                is GoogleSignInResult.FallbackToBrowser -> GoogleSsoOutcome.FallbackToBrowser

                is GoogleSignInResult.Error -> error(signIn.message)

                is GoogleSignInResult.Success -> {
                    val body = api.signInWithGoogleIdToken(
                        GoogleIdTokenRequest(
                            provider = providerId,
                            idToken = signIn.idToken,
                            nonce = nonceRes.nonce
                        )
                    )
                    val token = body.sessionToken
                        ?: error("Server did not return a native session token.")
                    if (!sessionStorage.saveSessionToken(token, expectedOrigin)) {
                        error(SERVER_CHANGED_ERROR)
                    }
                    _pendingGateSlug.value = null
                    val session = api.getSession()
                    _bootstrap.value =
                        BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
                    onWidgetSync()
                    syncWatches(session.gate?.siteName.orEmpty())
                    GoogleSsoOutcome.SignedIn(session)
                }
            }
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Google sign-in failed"), err)
        }
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): Result<Unit> = runCatchingNonFatal {
        api.changePassword(ChangePasswordRequest(currentPassword = currentPassword, newPassword = newPassword))
        val session = api.getSession()
        _bootstrap.value = BootstrapState.Ready(resolveStartRoute(session, session.gate?.phoneNumber), session)
    }.recoverCatching { err ->
        throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Password change failed"), err)
    }

    /**
     * Previews an invitation against [serverUrl] without mutating `sessionStorage.serverUrl` or
     * attaching the user's existing Bearer session token.
     */
    suspend fun checkInvite(serverUrl: String, token: String): Result<InviteCheckResponse> = runCatchingNonFatal {
        val targetUrl = "${serverUrl.trimEnd('/')}/api/invite/check"
        api.checkInviteAtUrl(targetUrl, InviteCheckRequest(token = token))
    }.recoverCatching { err ->
        throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Invalid invitation link"), err)
    }

    /**
     * Clears any prior session, switches `serverUrl` to the invite host, and activates the invited account.
     * Leaves the active route on [AppRoute.AcceptInvite] so post-invite security onboarding (passkey and
     * fingerprint lock) can complete before [completeInviteOnboarding] enters the app.
     */
    suspend fun acceptInvite(serverUrl: String, token: String, password: String): Result<SessionResponse> =
        runCatchingNonFatal {
            pendingSsoState = null
            pendingSocialState = null
            if (!sessionStorage.currentSessionToken().isNullOrBlank()) {
                sessionTerminator.endSession(notifyServer = true).join()
            }
            sessionStorage.setServerUrl(serverUrl)
            val expectedOrigin = serverOriginOf(sessionStorage.currentServerUrl())
                ?: error("Invalid server URL")
            val body = api.acceptInvite(AcceptInviteRequest(token = token, password = password))
            val sessionToken = body.sessionToken
                ?: error("Server did not return a native session token.")
            if (!sessionStorage.saveSessionToken(sessionToken, expectedOrigin)) {
                error(SERVER_CHANGED_ERROR)
            }
            _pendingGateSlug.value = null
            api.getSession()
        }.recoverCatching { err ->
            throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Could not accept invitation"), err)
        }

    /**
     * Registers a passkey right after invite acceptance while the fresh session does not require step-up.
     * Returns `Result.success(true)` when saved, `Result.success(false)` if the user cancelled Credential Manager,
     * or `Result.failure` on network/authenticator errors.
     */
    suspend fun registerPasskeyAfterInvite(
        activityContext: Context,
        label: String = defaultPasskeyLabel()
    ): Result<Boolean> = runCatchingNonFatal {
        val optionsJson = api.getPasskeyRegistrationOptions().toString()
        when (val created = passkeyAuthenticator.register(activityContext, optionsJson)) {
            PasskeyResult.Cancelled -> false

            is PasskeyResult.Error -> error(created.message)

            is PasskeyResult.Success -> {
                val payload = ApiClientFactory.json.parseToJsonElement(created.assertionJson)
                api.addPasskey(
                    PasskeyRegistrationRequest(
                        name = label.trim().take(40).ifBlank { "Android device" },
                        response = payload
                    )
                )
                true
            }
        }
    }.recoverCatching { err ->
        throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Could not save passkey"), err)
    }

    suspend fun enableBiometricLock() {
        sessionStorage.setBiometricLockEnabled(true)
    }

    fun completeInviteOnboarding() {
        _pendingInvite.value = null
        refreshSessionInternal(syncWidgetsOnLogin = true)
    }

    fun cancelInvite() {
        _pendingInvite.value = null
        refreshSession()
    }

    suspend fun completePasskeyStepUp(activityContext: Context): Result<Boolean> = runCatchingNonFatal {
        val optionsJson = stepUpApi.getStepUpOptions().toString()
        when (val auth = passkeyAuthenticator.authenticate(activityContext, optionsJson)) {
            PasskeyResult.Cancelled -> false

            is PasskeyResult.Error -> error(auth.message)

            is PasskeyResult.Success -> {
                val assertionElement = ApiClientFactory.json.parseToJsonElement(auth.assertionJson)
                stepUpApi.confirmStepUp(PasskeyAssertionRequest(response = assertionElement))
                true
            }
        }
    }.recoverCatching { err ->
        throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Passkey confirmation refused"), err)
    }

    suspend fun completePasswordStepUp(password: String): Result<Boolean> = runCatchingNonFatal {
        stepUpApi.confirmStepUpWithPassword(StepUpPasswordRequest(password = password))
        true
    }.recoverCatching { err ->
        throw IllegalStateException(ApiClientFactory.parseErrorMessage(err, "Password confirmation refused"), err)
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
            if (existingId != null &&
                withContext(Dispatchers.IO) { BiometricKeyManager.initSigningCrypto(existingId) != null }
            ) {
                return
            }
            val mat = runCatchingNonFatal {
                withContext(Dispatchers.IO) { BiometricKeyManager.generateFreshKey() }
            }.getOrNull() ?: return
            val registered = runCatchingNonFatal {
                stepUpApi.registerBiometricKey(
                    RegisterBiometricKeyRequest(
                        keyId = mat.keyId,
                        publicKeySpki = mat.publicKeySpkiBase64,
                        label = mat.label
                    )
                )
                true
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

    suspend fun requestBiometricStepUpChallenge(): Result<Pair<String, String>> = runCatchingNonFatal {
        val loaded = sessionStorage.awaitLoaded()
        val keyId = loaded.biometricKeyId?.takeIf { it.isNotBlank() }
            ?: error("Fingerprint step-up key not registered on this device")
        val res = stepUpApi.getBiometricStepUpChallenge(BiometricChallengeRequest(keyId = keyId))
        if (!res.isSuccessful) {
            if (res.code() == 404) {
                sessionStorage.setBiometricKeyId(null)
                BiometricKeyManager.deleteLocalKey(keyId)
            }
            error(res.parseApiError("Fingerprint challenge unavailable"))
        }
        val body = res.body() ?: error("Empty biometric challenge")
        if (body.challenge.isBlank()) error("Empty biometric challenge")
        keyId to body.challenge
    }

    suspend fun submitSignedBiometricStepUp(
        keyId: String,
        challenge: String,
        signatureBase64: String
    ): Result<Boolean> = runCatchingNonFatal {
        val confirmRes = stepUpApi.confirmStepUpWithBiometric(
            StepUpBiometricSignedRequest(
                biometricKeyId = keyId,
                challenge = challenge,
                signature = signatureBase64
            )
        )
        if (!confirmRes.isSuccessful) {
            val msg = confirmRes.parseApiError("Fingerprint confirmation refused")
            if (confirmRes.code() == 403 &&
                (msg.contains("signature", ignoreCase = true) || msg.contains("not registered", ignoreCase = true))
            ) {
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
        cancelActiveGateRefresh()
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
        val requestSeq = activeGateRefreshSeq.get()
        activeGateRefreshJob = viewModelScope.launch {
            runCatchingNonFatal { api.getSession() }.onSuccess { fresh ->
                if (fresh.loggedIn && activeGateRefreshSeq.get() == requestSeq) {
                    val active = _bootstrap.value as? BootstrapState.Ready
                    if (active != null && active.startRoute == dest) {
                        _bootstrap.value = BootstrapState.Ready(dest, fresh)
                    }
                }
            }
        }
    }

    fun openResidentPortal(gatePhone: String) {
        cancelActiveGateRefresh()
        val current = (_bootstrap.value as? BootstrapState.Ready)?.session
        _bootstrap.value = BootstrapState.Ready(AppRoute.ResidentPortal(gatePhone), current)
    }

    fun openStaffGate(gatePhone: String) {
        cancelActiveGateRefresh()
        val current = (_bootstrap.value as? BootstrapState.Ready)?.session
        _bootstrap.value = BootstrapState.Ready(AppRoute.StaffGate(gatePhone), current)
    }

    fun returnToGatePicker() {
        cancelActiveGateRefresh()
        viewModelScope.launch {
            runCatchingNonFatal { api.closeGate() }
            sessionStorage.setLastGatePhone(null)
            val current = (_bootstrap.value as? BootstrapState.Ready)?.session
            _bootstrap.value =
                BootstrapState.Ready(AppRoute.GatePicker, current?.copy(gate = null, hasPortalUnit = false))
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

    fun updateActiveGateBranding(gatePhone: String, branding: GateBrandingState) {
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
                    logoSlug = branding.logoSlug
                )
            )
        )
    }

    fun updateActiveGateConnType(
        gatePhone: String,
        connType: String,
        capabilities: GateCapabilities,
        boardRevision: String?
    ) {
        val current = _bootstrap.value as? BootstrapState.Ready ?: return
        val session = current.session ?: return
        val gate = session.gate ?: return
        if (gate.phoneNumber != gatePhone) return
        _bootstrap.value = current.copy(
            session = session.copy(
                gate = gate.copy(
                    connType = connType,
                    capabilities = capabilities,
                    boardRevision = boardRevision
                )
            )
        )
        refreshActiveGateSession(gatePhone)
    }

    /** Refreshes the active gate's metadata, capabilities, and `dkCloudEnabled` from `/api/session`. */
    fun refreshActiveGateSession(gatePhone: String) {
        cancelActiveGateRefresh()
        val requestSeq = activeGateRefreshSeq.get()
        activeGateRefreshJob = viewModelScope.launch {
            val fresh = runCatchingNonFatal { api.getSession() }.getOrNull() ?: return@launch
            if (!fresh.loggedIn) return@launch
            if (activeGateRefreshSeq.get() != requestSeq) return@launch
            val refreshedGate = fresh.gate ?: return@launch
            if (refreshedGate.phoneNumber != gatePhone) return@launch
            val latestState = _bootstrap.value as? BootstrapState.Ready ?: return@launch
            val latestSession = latestState.session ?: return@launch
            val latestGate = latestSession.gate ?: return@launch
            if (latestGate.phoneNumber != gatePhone) return@launch
            _bootstrap.value = latestState.copy(
                session = latestSession.copy(
                    gate = latestGate.copy(
                        siteName = refreshedGate.siteName,
                        connType = refreshedGate.connType,
                        capabilities = refreshedGate.capabilities,
                        openableRelays = refreshedGate.openableRelays,
                        boardModel = refreshedGate.boardModel,
                        boardRevision = refreshedGate.boardRevision,
                        memPlus = refreshedGate.memPlus,
                        boardInfo = refreshedGate.boardInfo,
                        dkCloudEnabled = refreshedGate.dkCloudEnabled
                    )
                )
            )
        }
    }

    fun signOut() {
        GateResourcesRegistry.resetAll()
        cancelActiveGateRefresh()
        pendingSsoState = null
        pendingSocialState = null
        socialLinkEvents?.resetReplayCache()
        _pendingInvite.value = null
        _pendingGateSlug.value = null
        _pendingServerSwitch.value = null
        val endJob = sessionTerminator.endSession(notifyServer = true)
        viewModelScope.launch {
            endJob.join()
            val info = if (sessionStorage.currentServerUrl().isNotBlank()) {
                runCatchingNonFatal { api.getSession() }.getOrNull()
            } else {
                null
            }
            _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, info)
            onWidgetSync()
        }
    }

    fun onAccountDeleted() {
        GateResourcesRegistry.resetAll()
        cancelActiveGateRefresh()
        pendingSsoState = null
        pendingSocialState = null
        socialLinkEvents?.resetReplayCache()
        _pendingInvite.value = null
        _pendingGateSlug.value = null
        _pendingServerSwitch.value = null
        _bootstrap.value = BootstrapState.Ready(AppRoute.SignIn, null)
        val endJob = sessionTerminator.endSession(notifyServer = false)
        viewModelScope.launch {
            endJob.join()
            onWidgetSync()
        }
    }

    companion object {
        internal const val SSO_VERIFIER_TTL_MS = 600_000L
        private const val SERVER_CHANGED_ERROR = "Server changed during sign-in. Please try again."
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
            Regex(
                "also manages gates as staff|belongs to a staff|staff/admin|staff account|cannot auto-?link",
                RegexOption.IGNORE_CASE
            ) to
                "This email belongs to an account that manages gates as staff. Sign in with your password, passkey, or staff SSO and link this social login in Account Settings.",
            Regex("not enabled for this gate", RegexOption.IGNORE_CASE) to
                "Social sign-in is not enabled for this gate.",
            Regex(
                "limited to resident portal|only available for resident portal|resident portal only|resident portal access",
                RegexOption.IGNORE_CASE
            ) to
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
            Regex(
                "didn't sign you in|authorization code|didn't say who you are|could not be verified|could not start|sign-in failed",
                RegexOption.IGNORE_CASE
            ) to
                "Social sign-in failed. Please try again."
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

        internal fun defaultPasskeyLabel(): String = listOfNotNull(Build.MANUFACTURER?.trim(), Build.MODEL?.trim())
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

                "invalid_request", "invalid_state", "state_mismatch" ->
                    return "Social sign-in session expired. Try again."

                "unauthorized", "forbidden", "no_account", "user_not_found" ->
                    return "No Resident Portal account matches this social sign-in."

                "invite_invalid", "invite_expired" -> return "This invitation link is invalid or expired."

                "server_error", "temporarily_unavailable" ->
                    return "The sign-in provider is temporarily unavailable. Try again."

                "provider_disabled", "social_disabled" -> return "Resident social sign-in is disabled on this server."
            }
            if (sanitized.contains('<') || sanitized.contains('>') ||
                sanitized.contains("javascript:", ignoreCase = true)
            ) {
                return "Social sign-in failed. Please try again."
            }
            for ((pattern, safeMessage) in SOCIAL_ERROR_ALLOWLIST) {
                if (pattern.containsMatchIn(sanitized)) return safeMessage.take(240)
            }
            return "Social sign-in failed. Please try again."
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
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SessionBootstrapViewModel(
                sessionStorage = container.sessionStorage,
                api = container.api,
                authEvents = container.authEvents,
                passkeyAuthenticator = container.passkeyAuthenticator,
                sessionTerminator = container.sessionTerminator,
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
                        api = container.api,
                        gateName = gateName
                    )
                },
                stepUpApi = container.stepUpApi
            ) as T
        }
    }
}
