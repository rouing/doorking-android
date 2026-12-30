package com.doorking.gate.feature.admin

import android.Manifest
import android.app.StatusBarManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.doorking.gate.BuildConfig
import com.doorking.gate.SocialLinkEvent
import com.doorking.gate.core.auth.BiometricKeyManager
import com.doorking.gate.core.auth.BiometricUnlockManager
import com.doorking.gate.core.auth.PasskeyAuthenticator
import com.doorking.gate.core.auth.PasskeyResult
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.AiClientSessionDto
import com.doorking.gate.core.network.AlertChannelPref
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BiometricKeyInfoDto
import com.doorking.gate.core.network.DeleteAccountRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.FcmTokenInfoDto
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.GateShareInvite
import com.doorking.gate.core.network.MeProfileDto
import com.doorking.gate.core.network.PasskeyApprovalCodeReply
import com.doorking.gate.core.network.PasskeyInfoDto
import com.doorking.gate.core.network.PasskeyRegistrationRequest
import com.doorking.gate.core.network.PublicSocialProviderInfo
import com.doorking.gate.core.network.RegisterFcmRequest
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.network.SocialAccountsResponse
import com.doorking.gate.core.network.SocialIdentityInfo
import com.doorking.gate.core.network.SocialLinkStartRequest
import com.doorking.gate.core.network.SsoIdentityDto
import com.doorking.gate.core.network.UpdateMeRequest
import com.doorking.gate.core.network.WebPushSubDto
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.network.resolveAlertPrefs
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.HiddenStaffGatesBanner
import com.doorking.gate.core.ui.components.PartialLoadBanner
import com.doorking.gate.core.ui.components.PartialLoadState
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.ThemeModeSelector
import com.doorking.gate.core.ui.copySensitiveText
import com.doorking.gate.core.ui.formatLocalDate
import com.doorking.gate.core.ui.formatLocalDateTime
import com.doorking.gate.feature.auth.isValidExternalBrowserUrl
import com.doorking.gate.feature.auth.launchPinnedCustomTab
import com.doorking.gate.feature.auth.resolvePrivacyPolicyUrl
import com.doorking.gate.tile.GateRelayTileConfig
import com.doorking.gate.tile.GateRelayTileManager
import com.doorking.gate.wear.WatchSyncResult
import com.doorking.gate.wear.WearPhoneSyncHelper
import com.doorking.gate.widget.GateWidgetUpdater
import com.doorking.gate.widget.RelayWidgetPinHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalCoroutinesApi::class)
@Composable
fun AccountSettingsScreen(
    api: DoorkingApi,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    residentMode: Boolean = false,
    session: SessionResponse? = null,
    passkeyAuthenticator: PasskeyAuthenticator? = null,
    sessionStorage: SessionStorage? = null,
    socialLinkEvents: SharedFlow<SocialLinkEvent>? = null,
    onSwitchToStaff: (() -> Unit)? = null,
    onProfileUpdated: (() -> Unit)? = null,
    onMessage: (String) -> Unit = {},
    onSignOut: () -> Unit,
    onAccountDeleted: () -> Unit = onSignOut
) {
    val accountSecurityLocked = session?.accountSecurityLocked == true
    val hasHiddenStaffGates = session?.hasHiddenStaffGates == true
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf<MeProfileDto?>(null) }
    var gatesByPhone by remember { mutableStateOf<Map<String, GateInfoDto>>(emptyMap()) }
    var shareInvites by remember { mutableStateOf<List<GateShareInvite>>(emptyList()) }
    var shareInviteBusyId by remember { mutableStateOf<String?>(null) }
    var shareInviteError by remember { mutableStateOf<String?>(null) }
    var showDeleteAccountConfirm by remember { mutableStateOf(false) }
    var deletingAccount by remember { mutableStateOf(false) }
    var deleteAccountError by remember { mutableStateOf<String?>(null) }
    var passkeys by remember { mutableStateOf<List<PasskeyInfoDto>>(emptyList()) }
    var biometricKeys by remember { mutableStateOf<List<BiometricKeyInfoDto>>(emptyList()) }
    var biometricKeyBusyId by remember { mutableStateOf<String?>(null) }
    var fcmServerEnabled by remember { mutableStateOf(false) }
    var fcmTokens by remember { mutableStateOf<List<FcmTokenInfoDto>>(emptyList()) }
    var webPushSubs by remember { mutableStateOf<List<WebPushSubDto>>(emptyList()) }
    var aiClients by remember { mutableStateOf<List<AiClientSessionDto>>(emptyList()) }
    var aiBusyId by remember { mutableStateOf<String?>(null) }
    var ssoIdentities by remember { mutableStateOf<List<SsoIdentityDto>>(emptyList()) }
    var unlinkSsoTarget by remember { mutableStateOf<SsoIdentityDto?>(null) }
    var ssoBusy by remember { mutableStateOf(false) }
    var socialAccounts by remember { mutableStateOf<SocialAccountsResponse?>(null) }
    var unlinkSocialTarget by remember { mutableStateOf<SocialIdentityInfo?>(null) }
    var linkSocialPasswordTarget by remember { mutableStateOf<PublicSocialProviderInfo?>(null) }
    var linkSocialPassword by remember { mutableStateOf("") }
    var linkSocialPasswordError by remember { mutableStateOf<String?>(null) }
    var socialBusy by remember { mutableStateOf(false) }
    var socialLinkLaunched by remember { mutableStateOf(false) }
    var passkeyApproval by remember { mutableStateOf<PasskeyApprovalCodeReply?>(null) }
    var approvalBusy by remember { mutableStateOf(false) }
    var fcmBusy by remember { mutableStateOf(false) }
    var watchSyncBusy by remember { mutableStateOf(false) }
    var watchSyncStatus by remember { mutableStateOf<String?>(null) }
    var watchSyncIsError by remember { mutableStateOf(false) }
    var notificationPermGranted by remember { mutableStateOf(false) }
    var deletePasskeyTarget by remember { mutableStateOf<PasskeyInfoDto?>(null) }
    var revokeFcmTarget by remember { mutableStateOf<FcmTokenInfoDto?>(null) }
    var revokeWebPushTarget by remember { mutableStateOf<WebPushSubDto?>(null) }
    var revokeBiometricTarget by remember { mutableStateOf<BiometricKeyInfoDto?>(null) }
    var revokeAiTarget by remember { mutableStateOf<AiClientSessionDto?>(null) }
    var partialLoad by remember { mutableStateOf(PartialLoadState()) }
    var showAddPasskeyDialog by remember { mutableStateOf(false) }
    var addPasskeyName by remember {
        mutableStateOf("${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android device" })
    }
    var addPasskeyPassword by remember { mutableStateOf("") }
    var addingPasskey by remember { mutableStateOf(false) }

    var notifyAccess by remember { mutableStateOf(true) }
    var alertPrefs by remember { mutableStateOf(resolveAlertPrefs(null, true)) }
    var profileSyncVersion by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val sessionState = if (sessionStorage != null) {
        sessionStorage.state.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val firebaseReady = remember(context) { FirebaseHelper.isAvailable(context) }
    val deviceCaps by produceState(initialValue = DeviceCapabilities(), context) {
        value = withContext(Dispatchers.IO) {
            DeviceCapabilities(
                canPinWidget = RelayWidgetPinHelper.canPin(context),
                biometricAvailable = BiometricUnlockManager.isAvailable(context)
            )
        }
    }
    val serverUrl = sessionState?.serverUrl?.takeIf { it.isNotBlank() } ?: BuildConfig.DEFAULT_SERVER_URL
    val privacyUrl = remember(sessionState?.serverUrl) {
        resolvePrivacyPolicyUrl(sessionState?.serverUrl.orEmpty()).takeIf { isValidExternalBrowserUrl(it) }
    }

    suspend fun syncTilesFromProfile(me: MeProfileDto, knownGates: Map<String, GateInfoDto> = gatesByPhone) {
        val existingTapToAct = GateRelayTileManager.loadSlots(context)
            .associate { (it.gatePhone to it.relay) to it.tapToActOnly }
        val visibleTiles = buildList {
            me.portalRelays.forEach { group ->
                val unitCode = me.linkedUnits.firstOrNull { it.gatePhone == group.phone }?.directoryCode
                val serverManualOnly = knownGates[group.phone]?.capabilities?.manualRelayRefreshOnly
                group.relays.filter { !it.hidden }.forEach { opt ->
                    add(
                        GateRelayTileConfig(
                            gatePhone = group.phone,
                            gateName = group.siteName.ifBlank { group.phone },
                            relay = opt.relay,
                            relayName = opt.name.ifBlank { "Relay ${opt.relay}" },
                            unitCode = unitCode,
                            systemFamily = group.systemFamily,
                            connType = group.connType,
                            tapToActOnly = serverManualOnly ?: existingTapToAct[group.phone to opt.relay] ?: false
                        )
                    )
                }
            }
        }
        GateRelayTileManager.syncVisibleRelays(context, visibleTiles)
    }

    suspend fun refreshSocialAccounts(): SocialAccountsResponse? {
        val fetched = safeAccountCall { api.getSocialAccounts() }
        if (fetched != null) {
            socialAccounts = fetched
        }
        return fetched
    }

    fun launchSocialLink(provider: PublicSocialProviderInfo, password: String? = null) {
        socialBusy = true
        error = null
        linkSocialPasswordError = null
        scope.launch {
            runCatchingNonFatal {
                val res = api.startSocialLink(
                    SocialLinkStartRequest(
                        provider = provider.id,
                        password = password?.takeIf { it.isNotBlank() },
                        native = true
                    )
                )
                if (!res.isSuccessful) {
                    val rawErr = res.errorBody()?.string()
                    val parsedErr = ApiClientFactory.parseApiErrorResponse(rawErr)
                    val msg = ApiClientFactory.formatApiError(
                        parsedErr,
                        res.code(),
                        "Could not start linking ${provider.name}"
                    )
                    if (password == null && res.code() == 403 && parsedErr?.stepUp != true &&
                        msg.contains("password", ignoreCase = true)
                    ) {
                        socialBusy = false
                        linkSocialPassword = ""
                        linkSocialPasswordError = null
                        linkSocialPasswordTarget = provider
                        return@launch
                    }
                    error(msg)
                }
                res.body()?.url?.takeIf { it.isNotBlank() }
                    ?: error("Server did not return a link URL.")
            }
                .onSuccess { authUrl ->
                    socialBusy = false
                    if (!isValidExternalBrowserUrl(authUrl)) {
                        if (linkSocialPasswordTarget != null) {
                            linkSocialPasswordError = "Server returned an invalid link URL."
                        } else {
                            error = "Server returned an invalid link URL."
                        }
                    } else {
                        linkSocialPassword = ""
                        linkSocialPasswordError = null
                        linkSocialPasswordTarget = null
                        socialLinkLaunched = true
                        runCatchingNonFatal { launchPinnedCustomTab(context, authUrl) }
                            .onFailure { err ->
                                socialLinkLaunched = false
                                error = err.message ?: "Could not open browser for ${provider.name}"
                            }
                    }
                }
                .onFailure { err ->
                    socialBusy = false
                    val msg = err.message ?: "Could not link ${provider.name}"
                    if (linkSocialPasswordTarget != null) {
                        linkSocialPasswordError = msg
                    } else {
                        error = msg
                    }
                }
        }
    }

    suspend fun load(initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        notificationPermGranted = FirebaseHelper.hasNotificationPermission(context)
        runCatchingNonFatal {
            coroutineScope {
                val meDef = async { api.getMe() }
                val pksDef = async {
                    if (accountSecurityLocked) {
                        Result.success(emptyList())
                    } else {
                        runCatchingNonFatal { api.listPasskeys().passkeys }
                    }
                }
                val bioKeysDef = async {
                    if (accountSecurityLocked) {
                        Result.success(emptyList())
                    } else {
                        runCatchingNonFatal { api.listBiometricKeys().keys }
                    }
                }
                val fcmDef = async {
                    if (hasHiddenStaffGates) {
                        Result.success(null)
                    } else {
                        runCatchingNonFatal { api.getFcmTokens() }
                    }
                }
                val webPushDef = async {
                    if (hasHiddenStaffGates) {
                        Result.success(emptyList())
                    } else {
                        runCatchingNonFatal { api.getWebPushSubscriptions().subscriptions }
                    }
                }
                val aiDef = async {
                    if (hasHiddenStaffGates) {
                        Result.success(emptyList())
                    } else {
                        runCatchingNonFatal { api.listAiClients().clients }
                    }
                }
                val ssoDef = async {
                    if (residentMode || accountSecurityLocked) {
                        Result.success(emptyList())
                    } else {
                        runCatchingNonFatal { api.getSsoIdentities().identities }
                    }
                }
                val socialDef = async { runCatchingNonFatal { api.getSocialAccounts() } }
                val gatesDef = async {
                    runCatchingNonFatal { api.listGates().gates.associateBy { it.phoneNumber } }
                }
                val invitesDef = async { runCatchingNonFatal { api.listMyShareInvites().invites } }

                val me = meDef.await()
                val failed = mutableListOf<String>()
                val pks = pksDef.await().onFailure { if (!accountSecurityLocked) failed += "passkeys" }.getOrNull()
                val bio = bioKeysDef.await().onFailure {
                    if (!accountSecurityLocked) failed += "biometric keys"
                }.getOrNull()
                val fcm = fcmDef.await().onFailure { if (!hasHiddenStaffGates) failed += "push devices" }.getOrNull()
                val wp = webPushDef.await().onFailure {
                    if (!hasHiddenStaffGates) failed += "browser push"
                }.getOrNull()
                val ai = aiDef.await().onFailure {
                    if (!hasHiddenStaffGates) failed += "connected clients"
                }.getOrNull()
                val sso = ssoDef.await().onFailure {
                    if (!residentMode && !accountSecurityLocked) failed += "SSO identities"
                }.getOrNull()
                val social = socialDef.await().onFailure { failed += "social accounts" }.getOrNull()
                val gates = gatesDef.await().onFailure { failed += "gates" }.getOrNull()
                val invites = invitesDef.await().onFailure { failed += "share invites" }.getOrNull()

                Pair(
                    AccountLoadBundle(
                        me = me,
                        passkeys = pks ?: passkeys,
                        biometricKeys = bio ?: biometricKeys,
                        fcm = fcm,
                        webPush = wp ?: webPushSubs,
                        aiClients = ai ?: aiClients,
                        ssoIdentities = sso ?: ssoIdentities,
                        socialAccounts = social ?: socialAccounts,
                        gatesByPhone = gates ?: gatesByPhone,
                        failedSections = failed
                    ),
                    invites
                )
            }
        }
            .onSuccess { (bundle, loadedInvites) ->
                profile = bundle.me
                if (loadedInvites != null) shareInvites = loadedInvites
                if (bundle.gatesByPhone.isNotEmpty()) {
                    gatesByPhone = bundle.gatesByPhone
                }
                syncTilesFromProfile(bundle.me, gatesByPhone)
                passkeys = bundle.passkeys
                biometricKeys = bundle.biometricKeys
                if (bundle.fcm != null) {
                    fcmServerEnabled = bundle.fcm.enabled
                    fcmTokens = bundle.fcm.tokens
                }
                webPushSubs = bundle.webPush
                aiClients = bundle.aiClients
                ssoIdentities = bundle.ssoIdentities
                socialAccounts = bundle.socialAccounts
                notifyAccess = bundle.me.notifyAccess
                alertPrefs = resolveAlertPrefs(bundle.me.alertPrefs, bundle.me.notifyAlerts)
                partialLoad = PartialLoadState(bundle.failedSections)
                profileSyncVersion++
                loading = false
                refreshing = false
            }
            .onFailure {
                error = ApiClientFactory.parseErrorMessage(it)
                loading = false
                refreshing = false
            }
    }

    fun registerThisDeviceFcm() {
        fcmBusy = true
        error = null
        scope.launch {
            val previousIds = fcmTokens.map { it.id }.toSet()
            val deviceLabel = FirebaseHelper.defaultDeviceLabel()
            runCatchingNonFatal {
                sessionStorage?.setPushOptIn(true)
                FirebaseHelper.enablePushAutoInit(context)
                val token = FirebaseHelper.fetchFcmToken(context)
                    ?: error("Firebase push token is unavailable on this build/device.")
                api.registerFcmToken(
                    RegisterFcmRequest(token = token, label = deviceLabel)
                )
            }
                .onSuccess { reply ->
                    if (reply != null) {
                        fcmServerEnabled = reply.enabled
                        fcmTokens = reply.tokens
                        val matchedId = reply.tokens.firstOrNull {
                            it.id !in previousIds && it.label.equals(deviceLabel, ignoreCase = true)
                        }?.id
                            ?: reply.tokens.firstOrNull { it.id !in previousIds }?.id
                            ?: sessionStorage?.state?.value?.fcmTokenId?.takeIf { id ->
                                reply.tokens.any { it.id == id }
                            }
                            ?: reply.tokens
                                .filter { it.label.equals(deviceLabel, ignoreCase = true) }
                                .maxByOrNull { it.createdAt }
                                ?.id
                        if (matchedId != null) {
                            sessionStorage?.setFcmTokenId(matchedId)
                        }
                    }
                    fcmBusy = false
                    onMessage("Push notifications enabled on this device.")
                }
                .onFailure { err ->
                    try {
                        if (sessionStorage != null) {
                            FirebaseHelper.disablePushOptIn(context, sessionStorage)
                            sessionStorage.setFcmTokenId(null)
                        }
                    } finally {
                        fcmBusy = false
                    }
                    error = ApiClientFactory.parseErrorMessage(err, "Could not enable push")
                }
        }
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationPermGranted = granted || FirebaseHelper.hasNotificationPermission(context)
        if (notificationPermGranted) {
            registerThisDeviceFcm()
        } else {
            onMessage("Notification permission denied. Enable it in Android App Settings.")
        }
    }

    fun persistToggle(key: String, next: Boolean, rollback: () -> Unit) {
        scope.launch {
            val body = buildJsonObject { put(key, JsonPrimitive(next)) }
            runCatchingNonFatal {
                api.updateMe(body)
            }
                .onSuccess { onMessage("Notification preference saved.") }
                .onFailure { err ->
                    rollback()
                    error = ApiClientFactory.parseErrorMessage(err, "Could not save preference")
                }
        }
    }

    fun persistAlertPrefs(next: Map<String, AlertChannelPref>, prev: Map<String, AlertChannelPref>) {
        scope.launch {
            runCatchingNonFatal {
                api.updateMe(UpdateMeRequest(alertPrefs = next))
            }
                .onSuccess { updated ->
                    alertPrefs = resolveAlertPrefs(updated.alertPrefs, updated.notifyAlerts)
                    onMessage("Alert preferences saved.")
                }
                .onFailure { err ->
                    alertPrefs = prev
                    error = ApiClientFactory.parseErrorMessage(err, "Could not save alert preferences")
                }
        }
    }

    LaunchedEffect(Unit) { load(initial = true) }

    LaunchedEffect(socialLinkEvents) {
        socialLinkEvents?.collect { event ->
            (socialLinkEvents as? MutableSharedFlow<SocialLinkEvent>)?.resetReplayCache()
            socialLinkLaunched = false
            when (event) {
                is SocialLinkEvent.Linked -> {
                    error = null
                    val updated = refreshSocialAccounts() ?: socialAccounts
                    val providerName = updated?.providers
                        ?.firstOrNull { it.id.equals(event.providerId, ignoreCase = true) }
                        ?.name
                        ?.takeIf { it.isNotBlank() }
                    val msg = if (providerName != null) {
                        "Linked $providerName sign-in."
                    } else {
                        event.message
                    }
                    onMessage(msg)
                }

                is SocialLinkEvent.Error -> {
                    error = event.message
                    refreshSocialAccounts()
                }
            }
        }
    }

    LifecycleResumeEffect(socialLinkLaunched) {
        if (socialLinkLaunched) {
            socialLinkLaunched = false
            scope.launch { refreshSocialAccounts() }
        }
        onPauseOrDispose { }
    }

    linkSocialPasswordTarget?.let { provider ->
        AlertDialog(
            onDismissRequest = {
                if (!socialBusy) {
                    linkSocialPasswordTarget = null
                    linkSocialPassword = ""
                    linkSocialPasswordError = null
                }
            },
            title = { Text("Link ${provider.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter your current password to confirm linking ${provider.name} sign-in " +
                            "to your account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    PasswordOutlinedField(
                        value = linkSocialPassword,
                        onValueChange = {
                            linkSocialPassword = it
                            linkSocialPasswordError = null
                        },
                        label = "Current password",
                        enabled = !socialBusy,
                        onDone = {
                            if (linkSocialPassword.isNotBlank() && !socialBusy) {
                                launchSocialLink(provider, linkSocialPassword)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    linkSocialPasswordError?.let { ErrorBanner(it) }
                }
            },
            confirmButton = {
                Button(
                    enabled = !socialBusy && linkSocialPassword.isNotBlank(),
                    onClick = { launchSocialLink(provider, linkSocialPassword) }
                ) {
                    Text(if (socialBusy) "Continuing…" else "Continue")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !socialBusy,
                    onClick = {
                        linkSocialPasswordTarget = null
                        linkSocialPassword = ""
                        linkSocialPasswordError = null
                    }
                ) { Text("Cancel") }
            }
        )
    }

    if (showAddPasskeyDialog && passkeyAuthenticator != null) {
        AlertDialog(
            onDismissRequest = { if (!addingPasskey) showAddPasskeyDialog = false },
            title = { Text("Add passkey on this device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Save a biometric passkey in Android Credential Manager to sign in and confirm sensitive actions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextField(
                        value = addPasskeyName,
                        onValueChange = { addPasskeyName = it.take(40) },
                        label = { Text("Passkey label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    PasswordOutlinedField(
                        value = addPasskeyPassword,
                        onValueChange = { addPasskeyPassword = it },
                        label = "Current password (if required)",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !addingPasskey && addPasskeyName.isNotBlank(),
                    onClick = {
                        addingPasskey = true
                        error = null
                        scope.launch {
                            runCatchingNonFatal {
                                val optBody = buildJsonObject {
                                    if (addPasskeyPassword.isNotBlank()) {
                                        put(
                                            "password",
                                            JsonPrimitive(addPasskeyPassword)
                                        )
                                    }
                                }
                                val optionsJson = api.getPasskeyRegistrationOptions(optBody).toString()
                                when (val created = passkeyAuthenticator.register(context, optionsJson)) {
                                    is PasskeyResult.Cancelled -> return@runCatchingNonFatal false

                                    is PasskeyResult.Error -> error(created.message)

                                    is PasskeyResult.Success -> {
                                        val payload = ApiClientFactory.json.parseToJsonElement(created.assertionJson)
                                        api.addPasskey(
                                            PasskeyRegistrationRequest(
                                                name = addPasskeyName.trim(),
                                                response = payload
                                            )
                                        )
                                        true
                                    }
                                }
                            }
                                .onSuccess { saved ->
                                    addingPasskey = false
                                    if (saved) {
                                        addPasskeyPassword = ""
                                        showAddPasskeyDialog = false
                                        onMessage("Passkey added.")
                                        load()
                                    }
                                }
                                .onFailure { err ->
                                    addingPasskey = false
                                    error = ApiClientFactory.parseErrorMessage(err, "Could not add passkey")
                                }
                        }
                    }
                ) { Text(if (addingPasskey) "Creating…" else "Continue") }
            },
            dismissButton = {
                TextButton(enabled = !addingPasskey, onClick = { showAddPasskeyDialog = false }) { Text("Cancel") }
            }
        )
    }

    deletePasskeyTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deletePasskeyTarget = null },
            title = { Text("Remove passkey \"${target.name}\"?") },
            text = {
                Text(
                    if (passkeys.size <= 1) {
                        "This is your only passkey. Removing it will prevent passkey step-up confirmations until you register another."
                    } else {
                        "You will no longer be able to sign in or confirm actions with this passkey."
                    }
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        deletePasskeyTarget = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.deletePasskey(target.id)
                            }
                                .onSuccess {
                                    onMessage("Passkey removed.")
                                    load()
                                }
                                .onFailure {
                                    error = ApiClientFactory.parseErrorMessage(it, "Could not remove passkey")
                                }
                        }
                    }
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { deletePasskeyTarget = null }) { Text("Cancel") } }
        )
    }

    unlinkSsoTarget?.let { target ->
        val providerLabel = target.providerName.ifBlank { target.provider }
        AlertDialog(
            onDismissRequest = { if (!ssoBusy) unlinkSsoTarget = null },
            title = { Text("Unlink $providerLabel?") },
            text = {
                Text(
                    if (target.email.isNotBlank()) {
                        "${target.email} will no longer sign you in to this account."
                    } else {
                        "This sign-in provider will no longer sign you in to this account."
                    }
                )
            },
            confirmButton = {
                Button(
                    enabled = !ssoBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        unlinkSsoTarget = null
                        ssoBusy = true
                        error = null
                        scope.launch {
                            try {
                                val reply = api.unlinkSsoIdentity(target.provider, target.subject)
                                ssoIdentities = reply.identities
                                onMessage("Unlinked $providerLabel.")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Throwable) {
                                error = ApiClientFactory.parseErrorMessage(err)
                            } finally {
                                ssoBusy = false
                            }
                        }
                    }
                ) { Text("Unlink") }
            },
            dismissButton = {
                TextButton(enabled = !ssoBusy, onClick = { unlinkSsoTarget = null }) { Text("Cancel") }
            }
        )
    }

    revokeFcmTarget?.let { dev ->
        AlertDialog(
            onDismissRequest = { if (!fcmBusy) revokeFcmTarget = null },
            title = { Text("Remove push device \"${dev.label}\"?") },
            text = { Text("Stops push notifications to this Android device until re-enabled.") },
            confirmButton = {
                Button(
                    enabled = !fcmBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        revokeFcmTarget = null
                        fcmBusy = true
                        scope.launch {
                            runCatchingNonFatal {
                                api.deleteFcmToken(dev.id)
                            }
                                .onSuccess { reply ->
                                    val remaining = reply.tokens
                                    fcmTokens = remaining
                                    val storedTokenId = sessionStorage?.state?.value?.fcmTokenId
                                    val thisDeviceLabel = FirebaseHelper.defaultDeviceLabel()
                                    val removedThisDevice = when {
                                        remaining.isEmpty() -> true

                                        storedTokenId != null -> dev.id == storedTokenId

                                        else -> dev.label.equals(thisDeviceLabel, ignoreCase = true) &&
                                            remaining.none { it.label.equals(thisDeviceLabel, ignoreCase = true) }
                                    }
                                    try {
                                        if (sessionStorage != null && removedThisDevice) {
                                            FirebaseHelper.disablePushOptIn(context, sessionStorage)
                                            sessionStorage.setFcmTokenId(null)
                                        }
                                    } finally {
                                        fcmBusy = false
                                    }
                                    onMessage("Removed ${dev.label} from push notifications.")
                                }
                                .onFailure { err ->
                                    fcmBusy = false
                                    error = ApiClientFactory.parseErrorMessage(err)
                                }
                        }
                    }
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(enabled = !fcmBusy, onClick = { revokeFcmTarget = null }) { Text("Cancel") }
            }
        )
    }

    revokeWebPushTarget?.let { sub ->
        AlertDialog(
            onDismissRequest = { if (!fcmBusy) revokeWebPushTarget = null },
            title = { Text("Remove browser \"${sub.label}\"?") },
            text = { Text("Stops web push notifications to this browser.") },
            confirmButton = {
                Button(
                    enabled = !fcmBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        revokeWebPushTarget = null
                        fcmBusy = true
                        scope.launch {
                            runCatchingNonFatal {
                                api.deleteWebPushSubscription(sub.id)
                            }
                                .onSuccess { reply ->
                                    fcmBusy = false
                                    webPushSubs = reply.subscriptions
                                    onMessage("Removed ${sub.label} from push notifications.")
                                }
                                .onFailure { err ->
                                    fcmBusy = false
                                    error = ApiClientFactory.parseErrorMessage(err)
                                }
                        }
                    }
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(enabled = !fcmBusy, onClick = { revokeWebPushTarget = null }) { Text("Cancel") }
            }
        )
    }

    revokeBiometricTarget?.let { key ->
        val label = key.label.ifBlank { "fingerprint key" }
        AlertDialog(
            onDismissRequest = { if (biometricKeyBusyId == null) revokeBiometricTarget = null },
            title = { Text("Revoke $label?") },
            text = { Text("This device will no longer be able to confirm sensitive actions with this biometric key.") },
            confirmButton = {
                Button(
                    enabled = biometricKeyBusyId == null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        revokeBiometricTarget = null
                        biometricKeyBusyId = key.id
                        error = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.deleteBiometricKey(key.id)
                            }
                                .onSuccess {
                                    biometricKeys = biometricKeys.filterNot { it.id == key.id }
                                    if (sessionStorage != null &&
                                        key.id == sessionStorage.state.value.biometricKeyId
                                    ) {
                                        BiometricKeyManager.deleteLocalKey()
                                        sessionStorage.setBiometricKeyId(null)
                                    }
                                    biometricKeyBusyId = null
                                    onMessage("Revoked $label.")
                                }
                                .onFailure { err ->
                                    biometricKeyBusyId = null
                                    error = ApiClientFactory.parseErrorMessage(err)
                                }
                        }
                    }
                ) { Text("Revoke") }
            },
            dismissButton = {
                TextButton(enabled = biometricKeyBusyId == null, onClick = { revokeBiometricTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    revokeAiTarget?.let { client ->
        val displayName = client.clientName.ifBlank {
            if (client.clientType.equals("alexa", ignoreCase = true)) "Amazon Alexa" else "AI Client"
        }
        AlertDialog(
            onDismissRequest = { if (aiBusyId == null) revokeAiTarget = null },
            title = { Text("Revoke $displayName?") },
            text = { Text("Immediately disconnects this AI client from your account.") },
            confirmButton = {
                Button(
                    enabled = aiBusyId == null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        revokeAiTarget = null
                        aiBusyId = client.id
                        error = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.revokeAiClient(client.id)
                            }
                                .onSuccess { reply ->
                                    aiBusyId = null
                                    aiClients = reply.clients
                                    onMessage("Revoked $displayName.")
                                }
                                .onFailure { err ->
                                    aiBusyId = null
                                    error = ApiClientFactory.parseErrorMessage(err)
                                }
                        }
                    }
                ) { Text("Revoke") }
            },
            dismissButton = {
                TextButton(enabled = aiBusyId == null, onClick = { revokeAiTarget = null }) { Text("Cancel") }
            }
        )
    }

    unlinkSocialTarget?.let { target ->
        val providerLabel = target.providerName.ifBlank { target.provider }
        AlertDialog(
            onDismissRequest = { if (!socialBusy) unlinkSocialTarget = null },
            title = { Text("Unlink $providerLabel?") },
            text = {
                Text(
                    if (target.email.isNotBlank()) {
                        "${target.email} will no longer sign you in to the Resident Portal."
                    } else {
                        "This social provider will no longer sign you in to the Resident Portal."
                    }
                )
            },
            confirmButton = {
                Button(
                    enabled = !socialBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        unlinkSocialTarget = null
                        socialBusy = true
                        error = null
                        scope.launch {
                            try {
                                val reply = api.unlinkSocialIdentity(target.provider, target.subject)
                                socialAccounts = socialAccounts?.copy(identities = reply.identities)
                                onMessage("Unlinked $providerLabel.")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Throwable) {
                                error = ApiClientFactory.parseErrorMessage(err)
                            } finally {
                                socialBusy = false
                            }
                        }
                    }
                ) { Text("Unlink") }
            },
            dismissButton = {
                TextButton(enabled = !socialBusy, onClick = { unlinkSocialTarget = null }) { Text("Cancel") }
            }
        )
    }

    if (loading && profile == null) {
        FullScreenLoading(label = "Loading User Settings…")
        return
    }

    val hasLinkedUnits = residentMode || profile?.linkedUnits?.isNotEmpty() == true

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { scope.launch { load(initial = false) } },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (hasHiddenStaffGates) {
                item(key = "hidden_staff_gates", contentType = "banner") {
                    HiddenStaffGatesBanner(onSignOut = onSignOut)
                }
            }
            if (accountSecurityLocked) {
                item(key = "security_locked", contentType = "notice") {
                    SectionCard(title = "Account security locked", tonal = true) {
                        Text(
                            text = if (hasHiddenStaffGates) {
                                "You signed in with a Resident Portal social account. Email, password, passkeys, fingerprint step-up keys, staff SSO, push devices, alert preferences, and connected AI and voice clients require a full sign-in with your password, passkey, or staff SSO."
                            } else {
                                "You signed in with a Resident Portal social account. Changing your email, password, passkeys, or fingerprint step-up keys requires signing in with your password or passkey."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onSignOut,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Sign out to use full sign-in")
                        }
                    }
                }
            }
            error?.let { err ->
                item(key = "err", contentType = "error") {
                    ErrorBanner(err, onRetry = { scope.launch { load(initial = false) } })
                }
            }
            if (partialLoad.isPartial) {
                item(key = "partial-load", contentType = "banner") {
                    PartialLoadBanner(partialLoad, onRetry = { scope.launch { load(initial = false) } })
                }
            }

            item(key = "appearance", contentType = "appearance") {
                SectionCard(title = "Appearance", tonal = true) {
                    Text(
                        text = "Signed in as ${profile?.username.orEmpty()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ThemeModeSelector(mode = themeMode, onSelect = onSelectTheme)
                }
            }

            if (shareInvites.isNotEmpty()) {
                item(key = "share_invites", contentType = "share_invites") {
                    SectionCard(
                        title = "Pending gate invitations (${shareInvites.size})",
                        tonal = true
                    ) {
                        shareInviteError?.let { ErrorBanner(it) }
                        shareInvites.forEach { invite ->
                            val isBusy = shareInviteBusyId == invite.id
                            val expiresLabel = remember(invite.expiresAt) {
                                formatLocalDate(invite.expiresAt).ifBlank { invite.expiresAt }
                            }
                            BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "Gate ${invite.phone}",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StatusPill(gateRoleLabel(invite.role), tone = gateRoleTone(invite.role))
                                        invite.portalCode?.takeIf { it.isNotBlank() }?.let { unit ->
                                            StatusPill("Unit $unit", tone = PillTone.NEUTRAL)
                                        }
                                    }
                                    Text(
                                        text = "Invited by ${invite.invitedBy} · Expires $expiresLabel",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        enabled = shareInviteBusyId == null,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        onClick = {
                                            shareInviteBusyId = invite.id
                                            shareInviteError = null
                                            scope.launch {
                                                try {
                                                    runCatchingNonFatal {
                                                        api.acceptShareInvite(invite.id)
                                                    }
                                                        .onSuccess {
                                                            shareInvites = shareInvites.filterNot { it.id == invite.id }
                                                            onMessage("Invitation accepted.")
                                                            onProfileUpdated?.invoke()
                                                        }
                                                        .onFailure { err ->
                                                            shareInviteError = ApiClientFactory.parseErrorMessage(err)
                                                        }
                                                } finally {
                                                    shareInviteBusyId = null
                                                }
                                            }
                                        }
                                    ) { Text(if (isBusy) "Accepting…" else "Accept") }
                                    OutlinedButton(
                                        enabled = shareInviteBusyId == null,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        onClick = {
                                            shareInviteBusyId = invite.id
                                            shareInviteError = null
                                            scope.launch {
                                                try {
                                                    runCatchingNonFatal {
                                                        api.declineShareInvite(invite.id)
                                                    }
                                                        .onSuccess {
                                                            shareInvites = shareInvites.filterNot { it.id == invite.id }
                                                            onMessage("Invitation declined.")
                                                        }
                                                        .onFailure { err ->
                                                            shareInviteError = ApiClientFactory.parseErrorMessage(err)
                                                        }
                                                } finally {
                                                    shareInviteBusyId = null
                                                }
                                            }
                                        }
                                    ) { Text("Decline") }
                                }
                            }
                        }
                    }
                }
            }

            if (sessionStorage != null && sessionState != null) {
                item(key = "video_playback", contentType = "video_playback") {
                    SectionCard(title = "Video playback", tonal = true) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = sessionState.hardwareVideoDecoding,
                                    role = Role.Switch,
                                    onValueChange = { enabled ->
                                        scope.launch {
                                            sessionStorage.setHardwareVideoDecoding(enabled)
                                        }
                                    }
                                )
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Hardware video decoding",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "Use hardware H.265/H.264 decoding for camera clips (with automatic " +
                                        "software fallback). Turn off if video playback looks corrupted on " +
                                        "this device.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = sessionState.hardwareVideoDecoding,
                                onCheckedChange = null
                            )
                        }
                    }
                }
            }

            if (sessionStorage != null) {
                item(key = "wear_sync", contentType = "wear_sync") {
                    SectionCard(title = "Wear OS Watch", tonal = true) {
                        Text(
                            text =
                                watchSyncStatus
                                    ?: "Send your signed-in session to a paired Wear OS watch for 1-tap gate access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (watchSyncIsError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        FilledTonalButton(
                            enabled = !watchSyncBusy,
                            onClick = {
                                watchSyncBusy = true
                                scope.launch {
                                    try {
                                        val activeGateName = profile?.portalRelays
                                            ?.firstOrNull { it.phone == sessionState?.lastGatePhone }
                                            ?.siteName
                                            ?: profile?.portalRelays?.firstOrNull()?.siteName.orEmpty()
                                        val result = WearPhoneSyncHelper.pushSessionToWatches(
                                            context = context,
                                            sessionStore = sessionStorage,
                                            api = api,
                                            gateName = activeGateName,
                                            forceRefresh = true
                                        )
                                        FirebaseHelper.logProductEvent(
                                            context = context,
                                            eventName = "watch_sync",
                                            params = mapOf(
                                                "trigger" to "manual",
                                                "result" to result.analyticsResult()
                                            )
                                        )
                                        val msg = result.userMessage()
                                        watchSyncStatus = msg
                                        watchSyncIsError = result !is WatchSyncResult.Synced
                                        onMessage(msg)
                                    } finally {
                                        watchSyncBusy = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Watch, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(if (watchSyncBusy) "Syncing…" else "Sync to Watch")
                        }
                    }
                }
            }

            val portalRelayGroups = profile?.portalRelays.orEmpty()
            if (portalRelayGroups.isNotEmpty()) {
                item(key = "portal_relays", contentType = "portal_relays") {
                    val visibleTileSlotByKey = remember(portalRelayGroups) {
                        val map = linkedMapOf<Pair<String, Int>, Int>()
                        var nextSlot = 0
                        portalRelayGroups.forEach { g ->
                            g.relays.filter { !it.hidden }.forEach { r ->
                                if (nextSlot < GateRelayTileManager.MAX_SLOTS) {
                                    map[g.phone to r.relay] = nextSlot++
                                }
                            }
                        }
                        map
                    }
                    SectionCard(title = "Visible gate relays", tonal = true) {
                        Text(
                            text = "Choose which gate open buttons appear in the app and Android Auto. " +
                                "Pin any relay as a 1×1 home-screen shortcut or add it to Quick Settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        portalRelayGroups.forEach { group ->
                            if (portalRelayGroups.size > 1) {
                                Text(
                                    text = group.siteName.ifBlank { group.phone },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            group.relays.forEach { opt ->
                                val visible = !opt.hidden
                                val relayLabel = opt.name.ifBlank { "Relay ${opt.relay}" }
                                val tileSlot = if (visible) visibleTileSlotByKey[group.phone to opt.relay] else null
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = relayLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (tileSlot != null) {
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    profile?.let { syncTilesFromProfile(it) }
                                                    val started = GateRelayTileManager.requestAddTile(
                                                        context = context,
                                                        slotIndex = tileSlot
                                                    ) { resultCode ->
                                                        when (resultCode) {
                                                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                                                                onMessage("Added $relayLabel to Quick Settings.")

                                                            StatusBarManager
                                                                .TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                                                                onMessage("$relayLabel is already in Quick Settings.")
                                                        }
                                                    }
                                                    if (!started) {
                                                        onMessage(
                                                            "Add the $relayLabel tile from Android Quick Settings edit mode."
                                                        )
                                                    }
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DashboardCustomize,
                                                contentDescription = "Add $relayLabel to Quick Settings",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    if (deviceCaps.canPinWidget) {
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    val unitCode = profile?.linkedUnits
                                                        ?.firstOrNull { it.gatePhone == group.phone }
                                                        ?.directoryCode
                                                    val ok = RelayWidgetPinHelper.requestPin(
                                                        context = context,
                                                        gatePhone = group.phone,
                                                        gateName = group.siteName.ifBlank { group.phone },
                                                        relay = opt.relay,
                                                        relayName = relayLabel,
                                                        unitCode = unitCode,
                                                        systemFamily = group.systemFamily,
                                                        connType = group.connType,
                                                        tapToActOnly = gatesByPhone[group.phone]
                                                            ?.capabilities
                                                            ?.manualRelayRefreshOnly == true
                                                    )
                                                    if (!ok) {
                                                        onMessage(
                                                            "Add the 1×1 Relay widget from your home screen widget picker."
                                                        )
                                                    }
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PushPin,
                                                contentDescription = "Pin $relayLabel 1×1 widget",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Switch(
                                        checked = visible,
                                        modifier = Modifier.semantics {
                                            contentDescription = "Show $relayLabel in quick controls"
                                        },
                                        onCheckedChange = { wantVisible ->
                                            val currentHidden = profile?.hiddenRelays.orEmpty().toMutableMap()
                                            val gateHidden = currentHidden[group.phone].orEmpty().toMutableSet()
                                            if (wantVisible) gateHidden.remove(opt.relay) else gateHidden.add(opt.relay)
                                            if (gateHidden.isEmpty()) {
                                                currentHidden.remove(group.phone)
                                            } else {
                                                currentHidden[group.phone] = gateHidden.sorted()
                                            }
                                            val nextGroups = portalRelayGroups.map { g ->
                                                if (g.phone != group.phone) {
                                                    g
                                                } else {
                                                    g.copy(
                                                        relays = g.relays.map { r ->
                                                            if (r.relay ==
                                                                opt.relay
                                                            ) {
                                                                r.copy(hidden = !wantVisible)
                                                            } else {
                                                                r
                                                            }
                                                        }
                                                    )
                                                }
                                            }
                                            val updatedProfile = profile?.copy(
                                                hiddenRelays = currentHidden,
                                                portalRelays = nextGroups
                                            )
                                            profile = updatedProfile
                                            scope.launch {
                                                updatedProfile?.let { syncTilesFromProfile(it) }
                                                val body = buildJsonObject {
                                                    put(
                                                        "hiddenRelays",
                                                        buildJsonObject {
                                                            currentHidden.forEach { (phoneKey, list) ->
                                                                put(
                                                                    phoneKey,
                                                                    kotlinx.serialization.json.JsonArray(
                                                                        list.map {
                                                                            JsonPrimitive(it)
                                                                        }
                                                                    )
                                                                )
                                                            }
                                                        }
                                                    )
                                                }
                                                runCatchingNonFatal {
                                                    api.updateMe(body)
                                                }
                                                    .onSuccess {
                                                        onProfileUpdated?.invoke()
                                                        GateWidgetUpdater.enqueueSync(context)
                                                    }
                                                    .onFailure { err ->
                                                        error = ApiClientFactory.parseErrorMessage(
                                                            err,
                                                            "Could not save relay visibility"
                                                        )
                                                        load(initial = false)
                                                    }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!accountSecurityLocked) {
                item(key = "email", contentType = "email") {
                    AccountEmailSection(
                        confirmedEmail = profile?.email.orEmpty(),
                        pendingEmail = profile?.pendingEmail.orEmpty(),
                        syncVersion = profileSyncVersion,
                        api = api,
                        onError = { error = it },
                        onMessage = onMessage,
                        onSaved = {
                            load()
                            onProfileUpdated?.invoke()
                        }
                    )
                }
            }

            item(key = "phone", contentType = "phone") {
                AccountPhoneSection(
                    savedPhone = profile?.phone.orEmpty(),
                    syncVersion = profileSyncVersion,
                    hasLinkedUnits = hasLinkedUnits,
                    api = api,
                    onError = { error = it },
                    onMessage = onMessage,
                    onSaved = {
                        load()
                        onProfileUpdated?.invoke()
                    }
                )
            }

            item(key = "notifications", contentType = "notifications") {
                SectionCard(
                    title = if (residentMode) "Email notifications" else "Notifications",
                    tonal = true
                ) {
                    Text(
                        text = "Emails go to your confirmed address; push goes to your registered devices. " +
                            "Security emails (password or passkey changes) are always sent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = notifyAccess,
                                role = Role.Switch,
                                onValueChange = { next ->
                                    val prev = notifyAccess
                                    notifyAccess = next
                                    persistToggle("notifyAccess", next) { notifyAccess = prev }
                                }
                            )
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Gate access & role changes",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(checked = notifyAccess, onCheckedChange = null)
                    }
                    if (!residentMode && !hasHiddenStaffGates) {
                        GateAlertPrefsSection(
                            alertPrefs = alertPrefs,
                            onChange = { categoryKey, nextPref ->
                                val prev = alertPrefs
                                val next = prev.toMutableMap().apply { put(categoryKey, nextPref) }
                                alertPrefs = next
                                persistAlertPrefs(next, prev)
                            }
                        )
                    }
                }
            }

            if (!hasHiddenStaffGates) {
                item(key = "push_fcm", contentType = "push_fcm") {
                    val totalDevices = fcmTokens.size + webPushSubs.size
                    SectionCard(
                        title = "Push notifications",
                        tonal = true,
                        trailing = {
                            when {
                                totalDevices > 0 ->
                                    StatusPill(
                                        "$totalDevices device${if (totalDevices == 1) "" else "s"}",
                                        tone = PillTone.SUCCESS
                                    )

                                !firebaseReady && !fcmServerEnabled -> StatusPill("Off", tone = PillTone.NEUTRAL)

                                !fcmServerEnabled -> StatusPill("Server off", tone = PillTone.WARNING)

                                else -> StatusPill("Off", tone = PillTone.NEUTRAL)
                            }
                        }
                    ) {
                        Text(
                            text = when {
                                !firebaseReady && totalDevices == 0 ->
                                    "This build does not include Firebase Messaging configuration."

                                !fcmServerEnabled && totalDevices == 0 ->
                                    "Your server does not have Android push configured yet."

                                else -> "Receive instant alerts across your Android app, browsers, and desktop PWAs."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (firebaseReady && fcmServerEnabled) {
                                FilledTonalButton(
                                    enabled = !fcmBusy,
                                    onClick = {
                                        if (FirebaseHelper.hasNotificationPermission(context)) {
                                            registerThisDeviceFcm()
                                        } else {
                                            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.NotificationsActive, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (notificationPermGranted &&
                                            fcmTokens.isNotEmpty()
                                        ) {
                                            "Re-sync device"
                                        } else {
                                            "Enable on device"
                                        }
                                    )
                                }
                            }
                            if (totalDevices > 0) {
                                Button(
                                    enabled = !fcmBusy,
                                    onClick = {
                                        fcmBusy = true
                                        error = null
                                        scope.launch {
                                            runCatchingNonFatal {
                                                api.sendTestAllPush()
                                            }
                                                .onSuccess { reply ->
                                                    fcmBusy = false
                                                    val sent = reply.sent
                                                    val failed = reply.failed
                                                    onMessage(
                                                        if (sent >
                                                            0
                                                        ) {
                                                            "Test notification sent to $sent device${if (sent == 1) "" else "s"}."
                                                        } else {
                                                            "Test push did not deliver ($failed failed)."
                                                        }
                                                    )
                                                }
                                                .onFailure { err ->
                                                    fcmBusy = false
                                                    error = ApiClientFactory.parseErrorMessage(err, "Test push failed")
                                                }
                                        }
                                    }
                                ) { Text("Test") }
                            }
                        }
                        fcmTokens.forEach { dev ->
                            BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(dev.label, style = MaterialTheme.typography.titleSmall)
                                            StatusPill("Android", tone = PillTone.PRIMARY)
                                        }
                                        Text(
                                            formatLocalDateTime(dev.lastUsedAt).takeIf {
                                                it.isNotBlank()
                                            }?.let { "Last delivered $it" }
                                                ?: "Registered",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        enabled = !fcmBusy,
                                        onClick = { revokeFcmTarget = dev }
                                    ) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Remove ${dev.label}",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                        webPushSubs.forEach { sub ->
                            BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(sub.label, style = MaterialTheme.typography.titleSmall)
                                            StatusPill("Browser", tone = PillTone.NEUTRAL)
                                        }
                                        Text(
                                            formatLocalDateTime(sub.lastUsedAt).takeIf {
                                                it.isNotBlank()
                                            }?.let { "Last delivered $it" }
                                                ?: "Registered",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        enabled = !fcmBusy,
                                        onClick = { revokeWebPushTarget = sub }
                                    ) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Remove ${sub.label}",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (sessionStorage != null && sessionState != null) {
                item(key = "biometric_lock", contentType = "biometric_lock") {
                    SectionCard(
                        title = "Fingerprint unlock",
                        tonal = true,
                        trailing = {
                            StatusPill(
                                text = if (sessionState.biometricLockEnabled) "On" else "Off",
                                tone = if (sessionState.biometricLockEnabled) PillTone.SUCCESS else PillTone.NEUTRAL
                            )
                        }
                    ) {
                        Text(
                            text = if (deviceCaps.biometricAvailable) {
                                "Prompt immediately for your fingerprint or device screen lock when opening the app. Works with any sign-in method (Google SSO, password, or passkey)."
                            } else {
                                "Set up a fingerprint or screen lock in Android Settings to enable biometric unlock."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = sessionState.biometricLockEnabled,
                                    enabled = deviceCaps.biometricAvailable,
                                    role = Role.Switch,
                                    onValueChange = { wantEnable ->
                                        if (!wantEnable) {
                                            scope.launch {
                                                sessionStorage.setBiometricLockEnabled(false)
                                                onMessage("Fingerprint unlock disabled.")
                                            }
                                        } else {
                                            val activity = BiometricUnlockManager.findFragmentActivity(context)
                                            if (activity == null) {
                                                error = "Could not start biometric prompt"
                                            } else {
                                                BiometricUnlockManager.authenticate(
                                                    activity = activity,
                                                    title = "Enable fingerprint unlock",
                                                    subtitle = "Confirm your fingerprint to lock Doorking Gate",
                                                    onSuccess = {
                                                        scope.launch {
                                                            sessionStorage.setBiometricLockEnabled(true)
                                                            onMessage("Fingerprint unlock enabled.")
                                                        }
                                                    },
                                                    onError = { msg -> error = msg }
                                                )
                                            }
                                        }
                                    }
                                )
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Require fingerprint to open app",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = sessionState.biometricLockEnabled,
                                enabled = deviceCaps.biometricAvailable,
                                onCheckedChange = null
                            )
                        }
                    }
                }
            }

            if (!accountSecurityLocked) {
                item(key = "biometric_keys", contentType = "biometric_keys") {
                    SectionCard(
                        title = "Fingerprint step-up keys",
                        tonal = true,
                        trailing = if (biometricKeys.isNotEmpty()) {
                            { StatusPill("${biometricKeys.size}", tone = PillTone.PRIMARY) }
                        } else {
                            null
                        }
                    ) {
                        Text(
                            text = "Hardware-backed Android signing keys used for fingerprint step-up " +
                                "confirmations and passkey approvals. Revoking a key removes it from your account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (biometricKeys.isEmpty()) {
                            Text(
                                text = "No fingerprint step-up keys registered.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            biometricKeys.forEach { key ->
                                val isThisDevice = !sessionState?.biometricKeyId.isNullOrBlank() &&
                                    key.id == sessionState?.biometricKeyId
                                val created = formatLocalDate(key.createdAt).takeIf { it.isNotBlank() }
                                val lastUsed = formatLocalDateTime(key.lastUsedAt).takeIf { it.isNotBlank() }
                                val keyMeta = buildList {
                                    if (created != null) add("Added $created")
                                    if (lastUsed != null) add("Last used $lastUsed")
                                }.joinToString(" · ").ifBlank { "Registered" }
                                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = key.label.ifBlank { "Android device" },
                                                    style = MaterialTheme.typography.titleSmall
                                                )
                                                if (isThisDevice) {
                                                    StatusPill("This device", tone = PillTone.PRIMARY)
                                                }
                                            }
                                            Text(
                                                text = keyMeta,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        OutlinedButton(
                                            enabled = biometricKeyBusyId == null,
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = MaterialTheme.colorScheme.error
                                            ),
                                            onClick = { revokeBiometricTarget = key }
                                        ) { Text("Revoke") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!hasHiddenStaffGates) {
                item(key = "ai_clients", contentType = "ai_clients") {
                    SectionCard(
                        title = "Connected AI & Voice Clients",
                        tonal = true,
                        trailing = if (aiClients.isNotEmpty()) {
                            { StatusPill("${aiClients.size}", tone = PillTone.PRIMARY) }
                        } else {
                            null
                        }
                    ) {
                        Text(
                            text = "AI assistants (such as Gemini or Claude) authorized via MCP OAuth, " +
                                "and voice assistants (such as Amazon Alexa). " +
                                "Revoking immediately ends that client's access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (aiClients.isEmpty()) {
                            Text(
                                text = "No connected AI or voice clients.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            aiClients.forEach { client ->
                                val isAlexa = client.clientType.equals("alexa", ignoreCase = true)
                                val displayName = client.clientName.ifBlank {
                                    if (isAlexa) "Amazon Alexa" else "AI Client"
                                }
                                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                displayName,
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                if (isAlexa) {
                                                    StatusPill("Voice · Alexa", tone = PillTone.PRIMARY)
                                                }
                                                client.relaySummary.forEach { g ->
                                                    g.relays.forEach { r ->
                                                        val lbl = if (client.relaySummary.size >
                                                            1
                                                        ) {
                                                            "${g.siteName}: ${r.name}"
                                                        } else {
                                                            r.name
                                                        }
                                                        StatusPill(lbl, tone = PillTone.PRIMARY)
                                                    }
                                                }
                                                if (client.allowActivity) {
                                                    StatusPill(
                                                        "Recent activity",
                                                        tone = PillTone.NEUTRAL
                                                    )
                                                }
                                                if ("doorking:stage" in
                                                    client.scopes
                                                ) {
                                                    StatusPill("Staging & relays", tone = PillTone.WARNING)
                                                }
                                                if (client.relaySummary.isEmpty() &&
                                                    "doorking:stage" !in client.scopes
                                                ) {
                                                    StatusPill("Read-only", tone = PillTone.NEUTRAL)
                                                }
                                            }
                                            Text(
                                                text =
                                                    formatLocalDateTime(client.createdAt).takeIf {
                                                        it.isNotBlank()
                                                    }?.let { "Connected $it" }
                                                        ?: "Connected",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(
                                            enabled = aiBusyId == null,
                                            onClick = { revokeAiTarget = client }
                                        ) {
                                            Icon(
                                                Icons.Rounded.Delete,
                                                contentDescription = "Revoke $displayName",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val socialState = socialAccounts
            if (
                socialState != null &&
                (socialState.enabled || socialState.identities.isNotEmpty() || !socialState.lockReason.isNullOrBlank())
            ) {
                item(key = "social_accounts", contentType = "social_accounts") {
                    SectionCard(
                        title = "Social Sign-In (Resident Portal)",
                        tonal = true,
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (socialState.identities.isNotEmpty()) {
                                    StatusPill("${socialState.identities.size}", tone = PillTone.PRIMARY)
                                }
                                IconButton(
                                    enabled = !socialBusy,
                                    onClick = { scope.launch { refreshSocialAccounts() } }
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh social accounts")
                                }
                            }
                        }
                    ) {
                        Text(
                            text = "Linked social providers for signing in to the Resident Portal.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (socialState.identities.isEmpty()) {
                            Text(
                                text = "No social sign-in providers are linked to this account.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            socialState.identities.forEach { identity ->
                                val providerLabel = identity.providerName.ifBlank { identity.provider }
                                val linkedText = formatLocalDate(identity.linkedAt).takeIf { it.isNotBlank() }
                                val lastUsedText = formatLocalDateTime(identity.lastUsedAt).takeIf { it.isNotBlank() }
                                val meta = buildList {
                                    if (linkedText != null) add("Linked $linkedText")
                                    if (lastUsedText != null) add("Last used $lastUsedText")
                                }.joinToString(" · ")
                                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = providerLabel,
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            if (identity.email.isNotBlank()) {
                                                Text(
                                                    text = identity.email,
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                            if (meta.isNotBlank()) {
                                                Text(
                                                    text = meta,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        OutlinedButton(
                                            enabled = !socialBusy,
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = MaterialTheme.colorScheme.error
                                            ),
                                            onClick = { unlinkSocialTarget = identity }
                                        ) {
                                            Text("Unlink")
                                        }
                                    }
                                }
                            }
                        }

                        val lockReason = socialState.lockReason
                        if (socialState.canLink && socialState.providers.isNotEmpty()) {
                            HorizontalDivider()
                            socialState.providers.forEach { provider ->
                                FilledTonalButton(
                                    enabled = !socialBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        if (requiresPasswordForSocialLink(session)) {
                                            linkSocialPassword = ""
                                            linkSocialPasswordError = null
                                            linkSocialPasswordTarget = provider
                                        } else {
                                            launchSocialLink(provider)
                                        }
                                    }
                                ) {
                                    Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                    Text("Link ${provider.name}")
                                }
                            }
                        } else if (!socialState.canLink && !lockReason.isNullOrBlank()) {
                            Text(
                                text = lockReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (!residentMode && !accountSecurityLocked) {
                item(key = "sso_identities", contentType = "sso_identities") {
                    SectionCard(
                        title = "Single Sign-On (SSO)",
                        tonal = true,
                        trailing = if (ssoIdentities.isNotEmpty()) {
                            { StatusPill("${ssoIdentities.size}", tone = PillTone.PRIMARY) }
                        } else {
                            null
                        }
                    ) {
                        Text(
                            text = "Linked single sign-on providers that can sign in to this account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (ssoIdentities.isEmpty()) {
                            Text(
                                text = "No single sign-on providers are linked to this account.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            ssoIdentities.forEach { identity ->
                                val providerLabel = identity.providerName.ifBlank { identity.provider }
                                val linkedText = formatLocalDate(identity.linkedAt).takeIf { it.isNotBlank() }
                                val lastUsedText = formatLocalDateTime(identity.lastUsedAt).takeIf { it.isNotBlank() }
                                val meta = buildList {
                                    if (linkedText != null) add("Linked $linkedText")
                                    if (lastUsedText != null) add("Last used $lastUsedText")
                                }.joinToString(" · ")
                                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = providerLabel,
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            if (identity.email.isNotBlank()) {
                                                Text(
                                                    text = identity.email,
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                            if (meta.isNotBlank()) {
                                                Text(
                                                    text = meta,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        OutlinedButton(
                                            enabled = !ssoBusy,
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = MaterialTheme.colorScheme.error
                                            ),
                                            onClick = { unlinkSsoTarget = identity }
                                        ) {
                                            Text("Unlink")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!accountSecurityLocked) {
                item(key = "passkeys", contentType = "passkeys") {
                    SectionCard(
                        title = "Passkeys",
                        tonal = true,
                        trailing = { StatusPill("${passkeys.size}", tone = PillTone.PRIMARY) }
                    ) {
                        if (passkeys.isEmpty()) {
                            Text(
                                "No passkeys registered on this account yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            passkeys.forEach { pk ->
                                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Rounded.Fingerprint,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Column {
                                                Text(pk.name, style = MaterialTheme.typography.titleSmall)
                                                Text(
                                                    "${pk.site}${if (pk.synced) " · Synced" else ""}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        IconButton(onClick = { deletePasskeyTarget = pk }) {
                                            Icon(
                                                Icons.Rounded.Delete,
                                                contentDescription = "Remove passkey ${pk.name}",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (passkeyAuthenticator != null) {
                            FilledTonalButton(
                                onClick = { showAddPasskeyDialog = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text("Add passkey on this device")
                            }
                        }
                        if (passkeys.isNotEmpty()) {
                            OutlinedButton(
                                enabled = !approvalBusy,
                                onClick = {
                                    approvalBusy = true
                                    error = null
                                    scope.launch {
                                        try {
                                            passkeyApproval = api.createPasskeyApprovalCode()
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (err: Throwable) {
                                            error = ApiClientFactory.parseErrorMessage(err)
                                        } finally {
                                            approvalBusy = false
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Devices, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(
                                    when {
                                        approvalBusy -> "Generating code…"
                                        passkeyApproval != null -> "New approval code"
                                        else -> "Approve another device"
                                    }
                                )
                            }
                            passkeyApproval?.let { approval ->
                                PasskeyApprovalCodeCard(
                                    approval = approval,
                                    serverUrl = serverUrl,
                                    onCopy = { label, value, feedback ->
                                        copySensitiveText(context, label, value)
                                        onMessage(feedback)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (!accountSecurityLocked) {
                item(key = "password", contentType = "password") {
                    AccountPasswordSection(
                        api = api,
                        onError = { error = it },
                        onMessage = onMessage
                    )
                }
            }

            item(key = "privacy", contentType = "privacy") {
                val showCrashDiagnostics =
                    !BuildConfig.DEBUG && firebaseReady && sessionStorage != null && sessionState != null
                val crashlyticsEnabled = showCrashDiagnostics && sessionState.crashlyticsEnabled

                SectionCard(
                    title = if (showCrashDiagnostics) "Privacy & diagnostics" else "Privacy",
                    tonal = true
                ) {
                    if (showCrashDiagnostics) {
                        Text(
                            text = "Optional. Send anonymous crash reports (Firebase Crashlytics), performance " +
                                "traces (startup, frame rate, and scrubbed API latency), and ad-free usage " +
                                "analytics to help improve the app. No personal data, advertising IDs, gate " +
                                "codes, phone numbers, or passwords are ever collected. This preference also " +
                                "syncs to paired Wear OS watches. Off by default.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = crashlyticsEnabled,
                                    role = Role.Switch,
                                    onValueChange = { enabled ->
                                        scope.launch {
                                            sessionStorage.setCrashlyticsEnabled(enabled)
                                            onMessage(
                                                if (enabled) {
                                                    "Diagnostics & usage analytics enabled."
                                                } else {
                                                    "Diagnostics & usage analytics disabled."
                                                }
                                            )
                                        }
                                    }
                                )
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Share diagnostics & usage analytics",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = crashlyticsEnabled,
                                onCheckedChange = null
                            )
                        }
                        if (crashlyticsEnabled) {
                            OutlinedButton(
                                onClick = {
                                    val sent = FirebaseHelper.sendTestDiagnostic(context)
                                    onMessage(
                                        if (sent) {
                                            "Test diagnostic sent to Firebase Crashlytics & Performance."
                                        } else {
                                            "Diagnostics are unavailable in this build."
                                        }
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    Icons.Rounded.BugReport,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text("Send test diagnostic")
                            }
                        }
                    }
                    FilledTonalButton(
                        enabled = privacyUrl != null,
                        onClick = {
                            privacyUrl?.let { url ->
                                scope.launch {
                                    runCatchingNonFatal {
                                        launchPinnedCustomTab(context, url)
                                    }.onFailure { err ->
                                        error = err.message ?: "Could not open privacy policy"
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Privacy Policy")
                    }
                }
            }

            if (onSwitchToStaff != null) {
                item(key = "switch-staff", contentType = "switch_staff") {
                    FilledTonalButton(
                        onClick = onSwitchToStaff,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null)
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Staff Console")
                    }
                }
            }

            item(key = "delete_account", contentType = "delete_account") {
                SectionCard(title = "Delete account", tonal = true) {
                    Text(
                        text = "Permanently delete your DoorKing account and deactivate any linked Resident Portal " +
                            "access. This cannot be undone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    deleteAccountError?.let { ErrorBanner(it) }
                    OutlinedButton(
                        enabled = !deletingAccount,
                        onClick = {
                            deleteAccountError = null
                            showDeleteAccountConfirm = true
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(if (deletingAccount) "Deleting account…" else "Delete account")
                    }
                }
            }

            item(key = "signout", contentType = "signout") {
                Button(
                    onClick = onSignOut,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null)
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Sign out")
                }
            }
        }
    }

    if (showDeleteAccountConfirm) {
        AlertDialog(
            onDismissRequest = { if (!deletingAccount) showDeleteAccountConfirm = false },
            title = { Text("Delete your account?") },
            text = {
                Text(
                    "Your DoorKing account, passkeys, saved sessions, and linked Resident Portal access will be permanently deleted. You may be asked to verify your identity first."
                )
            },
            dismissButton = {
                TextButton(enabled = !deletingAccount, onClick = { showDeleteAccountConfirm = false }) {
                    Text("Cancel")
                }
            },
            confirmButton = {
                Button(
                    enabled = !deletingAccount,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        deletingAccount = true
                        deleteAccountError = null
                        scope.launch {
                            try {
                                val res = api.deleteMe(DeleteAccountRequest(confirm = true))
                                if (res.isSuccessful && res.body()?.deleted == true) {
                                    showDeleteAccountConfirm = false
                                    onMessage("Your account has been deleted.")
                                    onAccountDeleted()
                                } else {
                                    val parsed = ApiClientFactory.parseApiErrorResponse(res.errorBody()?.string())
                                    deleteAccountError = when {
                                        parsed?.code == "REAUTH_REQUIRED" && parsed.reauthProvider ->
                                            "Please sign out and sign back in with your SSO or social provider, then try deleting your account again."

                                        parsed?.code == "LAST_GATE_ADMIN" ->
                                            parsed.error.ifBlank {
                                                "You are the last admin on a gate. Assign another admin before deleting your account."
                                            }

                                        parsed?.code == "LAST_SERVER_ADMIN" ->
                                            parsed.error.ifBlank {
                                                "You are the last server administrator. Assign another server administrator before deleting your account."
                                            }

                                        parsed?.code == "ACCOUNT_ACCESS_CHANGED" ->
                                            parsed.error.ifBlank {
                                                "Your account permissions changed. Refresh and try again."
                                            }

                                        else -> ApiClientFactory.formatApiError(
                                            parsed,
                                            res.code(),
                                            "Could not delete account"
                                        )
                                    }
                                    showDeleteAccountConfirm = false
                                }
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                deleteAccountError = ApiClientFactory.parseErrorMessage(t)
                                showDeleteAccountConfirm = false
                            } finally {
                                deletingAccount = false
                            }
                        }
                    }
                ) {
                    Text(if (deletingAccount) "Deleting…" else "Delete account")
                }
            }
        )
    }
}
