package com.doorking.gate.feature.admin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiKeyInfoDto
import com.doorking.gate.core.network.BoardModelOptionDto
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.DormantNoteDto
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConfigDto
import com.doorking.gate.core.network.GateConfigPatchDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateDomainReply
import com.doorking.gate.core.network.GateEmailSettingsReply
import com.doorking.gate.core.network.GateEmailTestReply
import com.doorking.gate.core.network.GateFeaturesPatchDto
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GatePrefsPatchDto
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateShareInvite
import com.doorking.gate.core.network.GateSsoListReply
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.GateTrackerPatchDto
import com.doorking.gate.core.network.GateUserDto
import com.doorking.gate.core.network.ResidentPortalPrefsDto
import com.doorking.gate.core.network.ResidentPortalPrefsPatchDto
import com.doorking.gate.core.network.ResidentRequestDto
import com.doorking.gate.core.network.ResolveReportRequest
import com.doorking.gate.core.network.ReviewResidentRequestBody
import com.doorking.gate.core.network.SuspiciousReportDto
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.network.UpdateGateEmailRequest
import com.doorking.gate.core.network.WebhookInfoDto
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.CollapsibleSectionCard
import com.doorking.gate.core.ui.components.DormantValuesNote
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.GateBrandingState
import com.doorking.gate.core.ui.components.PartialLoadBanner
import com.doorking.gate.core.ui.components.PartialLoadState
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.copySensitiveText
import com.doorking.gate.core.ui.formatLocalDate
import com.doorking.gate.feature.admin.bridge.GateBridgesSectionContent
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject

internal suspend inline fun <T> safeSystemCall(block: () -> T): T? = runCatchingNonFatal { block() }.getOrNull()

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SystemSettingsScreen(
    gatePhone: String,
    api: DoorkingApi,
    isAdmin: Boolean,
    meUsername: String,
    isServerAdmin: Boolean = false,
    cameraTestApi: DoorkingApi = api,
    siteName: String = gatePhone,
    serverUrl: String = "",
    initialBranding: GateBrandingState = GateBrandingState(),
    initialCustomDomain: String? = null,
    initialHubOrigin: String? = null,
    initialVerifiedGateCount: Int = 0,
    onGateBrandingChanged: (GateBrandingState) -> Unit = {},
    onMessage: (String) -> Unit = {},
    onGateLoginCheckStarted: () -> Unit = {},
    onGateConnTypeChanged: (
        connType: String,
        capabilities: GateCapabilities,
        boardRevision: String?
    ) -> Unit = { _, _, _ -> },
    transports: TransportsInfo? = null,
    boardModels: List<BoardModelOptionDto> = emptyList(),
    boardRevisions: List<String> = emptyList(),
    capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    openableRelays: List<Int>? = null,
    initialConnType: String? = null,
    initialBoardRevision: String? = null,
    gateEventRevision: Long = 0L,
    onDeletedGate: () -> Unit,
    onReloadGate: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var users by remember { mutableStateOf<List<GateUserDto>>(emptyList()) }
    var shareInvites by remember { mutableStateOf<List<GateShareInvite>>(emptyList()) }
    var ssoList by remember { mutableStateOf(GateSsoListReply()) }
    var gateDomain by remember(gatePhone) { mutableStateOf<GateDomainReply?>(null) }
    var domainSyncVersion by remember(gatePhone) { mutableIntStateOf(0) }
    var gateEmail by remember(gatePhone) { mutableStateOf<GateEmailSettingsReply?>(null) }
    var emailSyncVersion by remember(gatePhone) { mutableIntStateOf(0) }
    var emailLoading by remember(gatePhone) { mutableStateOf(false) }
    var emailSaving by remember(gatePhone) { mutableStateOf(false) }
    var emailTesting by remember(gatePhone) { mutableStateOf(false) }
    var emailTestResult by remember(gatePhone) { mutableStateOf<GateEmailTestReply?>(null) }
    var apiKeys by remember { mutableStateOf<List<ApiKeyInfoDto>>(emptyList()) }
    var apiKeyScopes by remember { mutableStateOf<List<String>>(emptyList()) }
    var apiKeyScopesError by remember { mutableStateOf<String?>(null) }
    var webhooks by remember { mutableStateOf<List<WebhookInfoDto>>(emptyList()) }
    var availableWebhookEvents by remember { mutableStateOf<List<String>>(emptyList()) }
    var webhookEventsError by remember { mutableStateOf<String?>(null) }
    var reports by remember { mutableStateOf<List<SuspiciousReportDto>>(emptyList()) }
    var requests by remember { mutableStateOf<List<ResidentRequestDto>>(emptyList()) }
    val prefsVm: SystemSettingsPrefsViewModel = viewModel(key = "prefs_edit_$gatePhone")
    val prefsLive by prefsVm.state.collectAsStateWithLifecycle()
    // One image per composition: callbacks send the revision of the values they were drawn with.
    val prefsState = prefsLive
    val prefs = prefsState.prefs ?: GatePrefsDto()
    var cameras by remember { mutableStateOf<CameraSettingsDto?>(null) }
    var camerasSyncVersion by remember { mutableIntStateOf(0) }
    var createdKey by remember(gatePhone) { mutableStateOf<Pair<String, String>?>(null) }
    var partialLoad by remember(gatePhone) { mutableStateOf(PartialLoadState()) }
    var error by remember { mutableStateOf<String?>(null) }

    // Admin Edit User dialog & destructive confirmation dialog targets
    var editUserUsername by remember(gatePhone) { mutableStateOf<String?>(null) }
    var revokeKeyTarget by remember { mutableStateOf<ApiKeyInfoDto?>(null) }
    var deleteWebhookTarget by remember { mutableStateOf<WebhookInfoDto?>(null) }

    // Collapsible sections
    var openLogin by remember { mutableStateOf(true) }
    var openBridges by remember { mutableStateOf(false) }
    var openBranding by remember { mutableStateOf(false) }
    var openDomain by remember { mutableStateOf(false) }
    var openUsers by remember { mutableStateOf(false) }
    var openSso by remember { mutableStateOf(false) }
    var openGateConfig by remember { mutableStateOf(false) }
    var openPortal by remember { mutableStateOf(false) }
    var openEmail by remember { mutableStateOf(false) }
    var openAlerts by remember { mutableStateOf(false) }
    var openKeys by remember { mutableStateOf(false) }
    var openWebhooks by remember { mutableStateOf(false) }
    var openCameras by remember { mutableStateOf(false) }
    var openDanger by remember { mutableStateOf(false) }
    var confirmDeleteGate by remember { mutableStateOf(false) }

    var branding by remember(gatePhone, initialBranding) {
        mutableStateOf(
            initialBranding.copy(
                logoMode = initialBranding.logoMode.ifBlank { "with_name" }
            )
        )
    }
    var sessionCustomDomain by remember(gatePhone, initialCustomDomain) { mutableStateOf(initialCustomDomain) }
    var sessionHubOrigin by remember(gatePhone, initialHubOrigin) { mutableStateOf(initialHubOrigin) }
    var sessionVerifiedGateCount by remember(gatePhone, initialVerifiedGateCount) {
        mutableIntStateOf(initialVerifiedGateCount)
    }

    var hasLoadedOnce by remember(gatePhone) { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val dkCloudVm: EditGateDkCloudViewModel = viewModel(key = "dk_cloud_edit_$gatePhone")
    val dkCloudState by dkCloudVm.state.collectAsStateWithLifecycle()
    val login = dkCloudState.savedLogin
    DisposableEffect(dkCloudVm, prefsVm, context) {
        onDispose {
            if (context.findActivity()?.isChangingConfigurations != true) {
                dkCloudVm.clearDraft()
                prefsVm.reset()
            }
        }
    }
    LaunchedEffect(prefsState.saveError) {
        prefsState.saveError?.let {
            error = it
            prefsVm.clearSaveError()
        }
    }
    LaunchedEffect(prefsState.saveMessage) {
        prefsState.saveMessage?.let {
            onMessage(it)
            prefsVm.consumeSaveMessage()
        }
    }
    LaunchedEffect(gatePhone) {
        prefsVm.bindGate(gatePhone)
        dkCloudVm.bindGate(gatePhone)
    }
    // Collect login/bridge messages at screen level so collapsed sections never hide errors.
    LaunchedEffect(dkCloudState.saveError) {
        dkCloudState.saveError?.let {
            error = it
            dkCloudVm.clearSaveError()
        }
    }
    LaunchedEffect(dkCloudState.saveMessage) {
        dkCloudState.saveMessage?.let {
            onMessage(it)
            dkCloudVm.consumeSaveMessage()
        }
    }
    LaunchedEffect(dkCloudState.connTypeChangedEvent) {
        dkCloudState.connTypeChangedEvent?.let { evt ->
            onGateConnTypeChanged(evt.connType, evt.capabilities, evt.boardRevision)
            dkCloudVm.consumeConnTypeChanged()
        }
    }
    LaunchedEffect(dkCloudState.checkStarted) {
        if (dkCloudState.checkStarted) {
            onGateLoginCheckStarted()
            dkCloudVm.consumeCheckStarted()
        }
    }

    val effectiveFamily = login?.systemFamily ?: capabilities.systemFamily
    val effectiveCaps = login?.capabilities ?: capabilities
    val pendingRequests = remember(requests) { requests.filter { it.status == "pending" } }
    val openReports = remember(reports) { reports.filter { it.status == "open" } }
    val gateRelays = remember(effectiveCaps, openableRelays) {
        GateRelayFilter.filter(effectiveCaps, openableRelays.orEmpty())
    }
    val showExtendedGateConfig = showsExtendedGateConfig(effectiveFamily)
    val showGateConfigBlock = showsSiteNameConfig(effectiveFamily)
    val gateConfigNotes = remember(prefs.notes, prefs.gateConfig, effectiveCaps) {
        gateConfigDormantNotesToDisplay(prefs.notes, prefs.gateConfig, effectiveCaps)
    }
    val trackerNotes = remember(prefs.notes) {
        prefs.notes.filter { it.scope == "tracker" }
    }
    val showGateConfigSection = showGateConfigBlock ||
        gateConfigNotes.isNotEmpty() ||
        effectiveCaps.supportsTracker ||
        trackerNotes.isNotEmpty() ||
        effectiveCaps.supportsElevators

    suspend fun refreshLogin(fromOwnAction: Boolean = false): GateLoginDto? =
        dkCloudVm.loadLogin(api, gatePhone, fromOwnAction = fromOwnAction)

    fun savePrefsPatch(patch: GatePrefsPatchDto, onDone: (ResourceSaveResult<GatePrefsDto>) -> Unit = {}) {
        if (!prefsState.hasBaseline || prefsState.saving) return
        prefsVm.launchSavePatch(
            api = api,
            gatePhone = gatePhone,
            patch = patch,
            basedOn = prefsState.revision,
            onDone = { res ->
                if (res is ResourceSaveResult.Ok) onReloadGate()
                onDone(res)
            }
        )
    }

    LaunchedEffect(gateEventRevision) {
        if (gateEventRevision > 0L) {
            prefsVm.load(api, gatePhone)
        }
        if (isAdmin) {
            dkCloudVm.initGateEventRevision(gateEventRevision)
            dkCloudVm.onGateEventRevision(api, gatePhone, gateEventRevision)
        }
    }

    suspend fun refreshUsers() {
        safeSystemCall { api.getGateUsers(gatePhone).users }?.let { users = it }
        safeSystemCall { api.listGateShareInvites(gatePhone).invites }?.let { shareInvites = it }
    }

    suspend fun refreshSso() {
        safeSystemCall { api.getGateSsoProviders(gatePhone) }?.let { ssoList = it }
    }

    suspend fun refreshDomain() {
        safeSystemCall { api.getGateDomain(gatePhone) }?.let { loaded ->
            gateDomain = loaded
            domainSyncVersion++
        }
    }

    suspend fun refreshEmail() {
        emailLoading = true
        try {
            safeSystemCall { api.getGateEmail(gatePhone) }?.let { loaded ->
                gateEmail = loaded
                emailSyncVersion++
            }
        } finally {
            emailLoading = false
        }
    }

    suspend fun saveGateEmail(request: UpdateGateEmailRequest): Boolean {
        emailSaving = true
        emailTestResult = null
        error = null
        return try {
            runCatchingNonFatal {
                api.updateGateEmail(gatePhone, request)
            }
                .onSuccess { updated ->
                    gateEmail = updated
                    emailSyncVersion++
                    onMessage("Outbound email settings saved.")
                }
                .onFailure { err ->
                    error = ApiClientFactory.parseErrorMessage(err)
                }
                .isSuccess
        } finally {
            emailSaving = false
        }
    }

    suspend fun deleteGateEmail(): Boolean {
        emailSaving = true
        emailTestResult = null
        error = null
        return try {
            runCatchingNonFatal {
                api.deleteGateEmail(gatePhone)
            }
                .onSuccess { reply ->
                    if (reply.email != null) {
                        gateEmail = reply.email
                        emailSyncVersion++
                    } else {
                        refreshEmail()
                    }
                    onMessage("Outbound email reset to platform default.")
                }
                .onFailure { err ->
                    error = ApiClientFactory.parseErrorMessage(err)
                }
                .isSuccess
        } finally {
            emailSaving = false
        }
    }

    suspend fun testGateEmail() {
        emailTesting = true
        emailTestResult = null
        error = null
        try {
            runCatchingNonFatal {
                val res = api.testGateEmail(gatePhone)
                if (res.isSuccessful) {
                    res.body() ?: error("Empty response testing outbound email")
                } else {
                    val rawErr = res.errorBody()?.string()
                    val parsed = rawErr?.takeIf { it.isNotBlank() }?.let { raw ->
                        runCatchingNonFatal {
                            ApiClientFactory.json.decodeFromString<GateEmailTestReply>(raw)
                        }.getOrNull()
                    }
                    if (parsed != null && !parsed.error.isNullOrBlank()) {
                        parsed
                    } else {
                        error(ApiClientFactory.parseApiError(rawErr, res.code(), "Test email failed"))
                    }
                }
            }
                .onSuccess { reply ->
                    emailTestResult = reply
                    if (reply.ok) {
                        val current = gateEmail
                        if (current != null && !reply.testedAt.isNullOrBlank()) {
                            gateEmail = current.copy(testedAt = reply.testedAt)
                        } else {
                            refreshEmail()
                        }
                        val dest = reply.sentTo?.takeIf { it.isNotBlank() }
                        onMessage(if (dest != null) "Test email sent to $dest." else "Test email sent.")
                    }
                }
                .onFailure { err ->
                    val msg = ApiClientFactory.parseErrorMessage(err)
                    emailTestResult = GateEmailTestReply(
                        ok = false,
                        mode = gateEmail?.mode ?: "default",
                        error = msg
                    )
                }
        } finally {
            emailTesting = false
        }
    }

    suspend fun refreshApiKeys() {
        safeSystemCall { api.getApiKeys(gatePhone).apiKeys }?.let { apiKeys = it }
    }

    suspend fun refreshWebhooks() {
        runCatchingNonFatal { api.getWebhooks(gatePhone) }
            .onSuccess { reply ->
                webhooks = reply.webhooks
                availableWebhookEvents = reply.availableEvents
                webhookEventsError = null
            }
            .onFailure { err ->
                webhookEventsError = ApiClientFactory.parseErrorMessage(err)
            }
    }

    suspend fun refreshRequests() {
        safeSystemCall { api.getAdminResidentRequests(gatePhone).requests }?.let { requests = it }
    }

    suspend fun refreshReports() {
        safeSystemCall { api.getSuspiciousReports(gatePhone).reports }?.let { reports = it }
    }

    suspend fun refreshCameras() {
        val loaded = safeSystemCall { api.getCameras(gatePhone) }
        if (loaded != null) {
            cameras = loaded.settings
            camerasSyncVersion++
        }
    }

    suspend fun load(initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        error = null
        runCatchingNonFatal {
            val p = prefsVm.load(api, gatePhone)
            if (p == null) {
                error = prefsVm.state.value.loadError ?: "Could not load gate preferences."
            }
            if (isAdmin) {
                emailLoading = true
                try {
                    coroutineScope {
                        val loginDef = async {
                            runCatchingNonFatal {
                                dkCloudVm.loadLogin(api, gatePhone)
                            }
                        }
                        val usersDef = async { runCatchingNonFatal { api.getGateUsers(gatePhone).users } }
                        val shareInvitesDef = async {
                            runCatchingNonFatal { api.listGateShareInvites(gatePhone).invites }
                        }
                        val ssoDef = async { runCatchingNonFatal { api.getGateSsoProviders(gatePhone) } }
                        val domainDef = async { runCatchingNonFatal { api.getGateDomain(gatePhone) } }
                        val emailDef = async { runCatchingNonFatal { api.getGateEmail(gatePhone) } }
                        val keysDef = async { runCatchingNonFatal { api.getApiKeys(gatePhone).apiKeys } }
                        val versionDef = async { runCatchingNonFatal { api.getVersion() } }
                        val webhooksDef = async { runCatchingNonFatal { api.getWebhooks(gatePhone) } }
                        val reportsDef = async {
                            runCatchingNonFatal { api.getSuspiciousReports(gatePhone).reports }
                        }
                        val requestsDef = async {
                            runCatchingNonFatal { api.getAdminResidentRequests(gatePhone).requests }
                        }
                        val camsDef = async { runCatchingNonFatal { api.getCameras(gatePhone).settings } }
                        val sessionDef = async { runCatchingNonFatal { api.getSession() } }

                        val failed = mutableListOf<String>()
                        loginDef.await()
                            .onSuccess {
                                if (it == null && dkCloudVm.state.value.loginReloadError != null) {
                                    failed += "connection"
                                } else if (it == null && dkCloudVm.state.value.savedLogin == null) {
                                    failed += "connection"
                                }
                            }
                            .onFailure { failed += "connection" }
                        usersDef.await()
                            .onSuccess { users = it }
                            .onFailure { failed += "users" }
                        shareInvitesDef.await()
                            .onSuccess { shareInvites = it }
                            .onFailure { failed += "invites" }
                        ssoDef.await()
                            .onSuccess { ssoList = it }
                            .onFailure { failed += "SSO" }
                        domainDef.await()
                            .onSuccess {
                                gateDomain = it
                                domainSyncVersion++
                            }
                            .onFailure { failed += "domain" }
                        emailDef.await()
                            .onSuccess {
                                gateEmail = it
                                emailSyncVersion++
                            }
                            .onFailure { failed += "email" }
                        keysDef.await()
                            .onSuccess { apiKeys = it }
                            .onFailure { failed += "API keys" }
                        versionDef.await()
                            .onSuccess { reply ->
                                apiKeyScopes = reply.apiKeyScopes
                                apiKeyScopesError = null
                            }
                            .onFailure { err ->
                                apiKeyScopesError = ApiClientFactory.parseErrorMessage(err)
                                failed += "API key scopes"
                            }
                        webhooksDef.await()
                            .onSuccess { reply ->
                                webhooks = reply.webhooks
                                availableWebhookEvents = reply.availableEvents
                                webhookEventsError = null
                            }
                            .onFailure { err ->
                                webhookEventsError = ApiClientFactory.parseErrorMessage(err)
                                failed += "webhooks"
                            }
                        reportsDef.await()
                            .onSuccess { reports = it }
                            .onFailure { failed += "reports" }
                        requestsDef.await()
                            .onSuccess { requests = it }
                            .onFailure { failed += "requests" }
                        camsDef.await()
                            .onSuccess {
                                cameras = it
                                camerasSyncVersion++
                            }
                            .onFailure { failed += "cameras" }
                        partialLoad = PartialLoadState(failed)
                        sessionDef.await().getOrNull()?.let { refreshedSession ->
                            if (!refreshedSession.hubOrigin.isNullOrBlank()) {
                                sessionHubOrigin = refreshedSession.hubOrigin
                            }
                            if (refreshedSession.verifiedGateCount > 0 || sessionVerifiedGateCount == 0) {
                                sessionVerifiedGateCount = refreshedSession.verifiedGateCount
                            }
                            refreshedSession.gate?.takeIf { it.phoneNumber == gatePhone }?.let { refreshedGate ->
                                sessionCustomDomain = refreshedGate.customDomain
                                val nextBranding = GateBrandingState(
                                    logoUrl = refreshedGate.logoUrl,
                                    logoDarkUrl = refreshedGate.logoDarkUrl,
                                    bannerUrl = refreshedGate.bannerUrl,
                                    bannerDarkUrl = refreshedGate.bannerDarkUrl,
                                    logoMode = refreshedGate.logoMode.ifBlank { "with_name" },
                                    logoSlug = refreshedGate.logoSlug
                                )
                                branding = nextBranding
                                onGateBrandingChanged(nextBranding)
                            }
                        }
                    }
                } finally {
                    emailLoading = false
                }
            }
        }
            .onSuccess {
                hasLoadedOnce = true
                loading = false
                refreshing = false
            }
            .onFailure {
                error = ApiClientFactory.parseErrorMessage(it)
                loading = false
                refreshing = false
            }
    }

    LaunchedEffect(gatePhone, isAdmin) { load(initial = true) }

    val editUser = remember(users, editUserUsername, meUsername) {
        editUserUsername
            ?.takeUnless { it.equals(meUsername, ignoreCase = true) }
            ?.let { target -> users.firstOrNull { it.username == target } }
    }

    if (editUser != null && isAdmin) {
        EditGateUserDialog(
            gatePhone = gatePhone,
            api = api,
            user = editUser,
            isSelf = editUser.username.equals(meUsername, ignoreCase = true),
            ssoProviders = ssoList.providers,
            onUsersUpdated = { updated -> users = updated },
            onReloadGate = {
                scope.launch { refreshUsers() }
                onReloadGate()
            },
            onMessage = onMessage,
            onDismiss = { editUserUsername = null }
        )
    }

    revokeKeyTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { revokeKeyTarget = null },
            title = { Text("Revoke API key \"${target.name}\"?") },
            text = { Text("Anything using this key stops working immediately. This cannot be undone.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        revokeKeyTarget = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.revokeApiKey(gatePhone, target.id)
                            }
                                .onSuccess {
                                    onMessage("Revoked \"${target.name}\".")
                                    refreshApiKeys()
                                }
                                .onFailure { error = ApiClientFactory.parseErrorMessage(it, "Revoke failed") }
                        }
                    }
                ) { Text("Revoke") }
            },
            dismissButton = { TextButton(onClick = { revokeKeyTarget = null }) { Text("Cancel") } }
        )
    }

    deleteWebhookTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteWebhookTarget = null },
            title = { Text("Delete webhook \"${target.name}\"?") },
            text = { Text("Stops event deliveries to ${target.url}.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        deleteWebhookTarget = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.deleteWebhook(gatePhone, target.id)
                            }
                                .onSuccess {
                                    onMessage("Deleted webhook \"${target.name}\".")
                                    refreshWebhooks()
                                }
                                .onFailure { error = ApiClientFactory.parseErrorMessage(it, "Delete failed") }
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteWebhookTarget = null }) { Text("Cancel") } }
        )
    }

    if (confirmDeleteGate) {
        AlertDialog(
            onDismissRequest = { confirmDeleteGate = false },
            title = { Text("Delete all stored gate data?") },
            text = {
                Text(
                    "Permanently removes this gate, history, snapshots, and all user access from this server. " +
                        "Nothing on the physical gate changes."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmDeleteGate = false
                        scope.launch {
                            runCatchingNonFatal {
                                api.deleteGateData(gatePhone)
                            }
                                .onSuccess { onDeletedGate() }
                                .onFailure { error = ApiClientFactory.parseErrorMessage(it, "Delete failed") }
                        }
                    }
                ) { Text("Delete all gate data") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteGate = false }) { Text("Cancel") } }
        )
    }

    if (loading && !hasLoadedOnce) {
        FullScreenLoading(label = "Loading system settings…")
        return
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { scope.launch { load(initial = false) } },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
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

            if (isAdmin) {
                // 1. Gate Connection
                item(key = "login", contentType = "section_login") {
                    CollapsibleSection(
                        title = "Gate Connection",
                        expanded = openLogin,
                        onToggle = { openLogin = !openLogin },
                        helpText = "The connection type, 4-digit gate master code, and DKS Cloud login or " +
                            "direct-link target (network host or serial device) used for every pull, send, " +
                            "live relay action, and scheduled transfer. Stored encrypted on your server."
                    ) {
                        GateLoginSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            mutationScope = scope,
                            login = login,
                            transports = transports,
                            boardModels = boardModels,
                            boardRevisions = boardRevisions,
                            relayLabels = prefs.relayLabels,
                            onError = { error = it },
                            onMessage = onMessage,
                            onRefreshAfterConflict = { refreshLogin() },
                            onRetryLoginReload = {
                                dkCloudVm.loadLogin(api, gatePhone)
                            },
                            onRelayHoldsChanged = dkCloudVm::updateRelayHolds,
                            dkCloudVm = dkCloudVm
                        )
                    }
                }

                // 1a. Gate-Owned Bridges
                if (transports?.bridgeEnabled == true || login?.connType == GateConnTypes.SERIAL_BRIDGE) {
                    item(key = "bridges", contentType = "section_bridges") {
                        CollapsibleSection(
                            title = "Bridges",
                            expanded = openBridges,
                            onToggle = { openBridges = !openBridges },
                            helpText = "Serial bridges owned by this gate. Claim a bridge, check its status, " +
                                "update its firmware, or provision it on your local network."
                        ) {
                            GateBridgesSectionContent(
                                gatePhone = gatePhone,
                                api = api,
                                serverUrl = serverUrl,
                                isServerAdmin = isServerAdmin,
                                bridgeHost = transports?.bridgeHost,
                                gateConnType = login?.connType,
                                onMessage = onMessage,
                                onGateChanged = { refreshLogin(fromOwnAction = true) },
                                loginRevision = login?.revision,
                                bridgeListReloadSeq = dkCloudState.bridgeListReloadSeq,
                                onActivateBridge = if (login?.revision != null) {
                                    { id, label, basedOn ->
                                        dkCloudVm.activateBridge(api, gatePhone, id, label, basedOn)
                                    }
                                } else {
                                    null
                                },
                                onRegisterAssignedBridge = if (login?.revision != null) {
                                    { deviceId, name, claimCode, basedOn, onConflict, onDone ->
                                        dkCloudVm.registerBridgeAndAssign(
                                            api = api,
                                            gatePhone = gatePhone,
                                            deviceId = deviceId,
                                            name = name,
                                            claimCode = claimCode,
                                            basedOn = basedOn,
                                            onConflict = onConflict,
                                            onResult = onDone
                                        )
                                    }
                                } else {
                                    null
                                }
                            )
                        }
                    }
                }

                // 1b. Branding & Custom Logo
                item(key = "branding", contentType = "section_branding") {
                    val verifiedCustomDomain = when {
                        gateDomain != null ->
                            gateDomain?.domain
                                ?.takeIf { it.status.equals("verified", ignoreCase = true) }
                                ?.domain
                                ?.takeIf { it.isNotBlank() }

                        else -> sessionCustomDomain?.takeIf { it.isNotBlank() }
                    }
                    val effectiveHubOrigin = gateDomain?.hubOrigin?.takeIf { it.isNotBlank() }
                        ?: sessionHubOrigin?.takeIf { it.isNotBlank() }
                    val domainInfo = gateDomain
                    val effectiveVerifiedGateCount = when {
                        domainInfo != null && (
                            domainInfo.verifiedGateCount > 0 ||
                                !domainInfo.hubOrigin.isNullOrBlank()
                            ) -> domainInfo.verifiedGateCount

                        else -> sessionVerifiedGateCount
                    }
                    CollapsibleSection(
                        title = "Branding & Custom Logo",
                        expanded = openBranding,
                        onToggle = { openBranding = !openBranding },
                        helpText = "Upload an icon and/or wide banner with optional separate dark-mode " +
                            "variants for headers, the gate picker, resident portal, and sign-in screen."
                    ) {
                        GateBrandingSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            siteName = siteName.ifBlank { gatePhone },
                            serverUrl = serverUrl,
                            branding = branding,
                            verifiedCustomDomain = verifiedCustomDomain,
                            hubOrigin = effectiveHubOrigin,
                            verifiedGateCount = effectiveVerifiedGateCount,
                            onBrandingUpdated = { nextBranding ->
                                branding = nextBranding
                                onGateBrandingChanged(nextBranding)
                            },
                            onError = { error = it },
                            onMessage = onMessage
                        )
                    }
                }

                // 1c. Custom Domain
                item(key = "custom-domain", contentType = "section_domain") {
                    val domainSubtitle = gateDomain?.domain?.domain?.takeIf { it.isNotBlank() }
                    CollapsibleSection(
                        title = if (domainSubtitle != null) "Custom Domain ($domainSubtitle)" else "Custom Domain",
                        expanded = openDomain,
                        onToggle = { openDomain = !openDomain },
                        helpText = "Connect your own hostname (for example gate.yourcommunity.org) with " +
                            "automatic HTTPS, branded sign-in, Resident Portal links, and custom-domain " +
                            "SSO callback URLs."
                    ) {
                        GateCustomDomainSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            serverUrl = serverUrl,
                            domainReply = gateDomain,
                            syncVersion = domainSyncVersion,
                            onDomainUpdated = { updated ->
                                gateDomain = updated
                                domainSyncVersion++
                            },
                            onRefreshDomain = { refreshDomain() },
                            onRefreshSso = { refreshSso() },
                            onError = { error = it },
                            onMessage = onMessage
                        )
                    }
                }

                // 2. Gate Users & Share
                item(key = "users", contentType = "section_users") {
                    CollapsibleSection(
                        title = "Gate Users (${users.size})",
                        expanded = openUsers,
                        onToggle = { openUsers = !openUsers }
                    ) {
                        users.forEach { u ->
                            val lastSignIn = remember(u.lastSignIn) {
                                formatLocalDate(u.lastSignIn).ifBlank { "Never" }
                            }
                            val mfaCount = u.passkeyCount + u.biometricKeyCount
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
                                        Text(u.username, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = "Last sign-in: $lastSignIn",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (u.email.isNotBlank()) {
                                            Text(
                                                text = u.email,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (u.phone.isNotBlank()) {
                                            Text(
                                                text = u.phone,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            StatusPill(gateRoleLabel(u.role), tone = gateRoleTone(u.role))
                                            if (u.invited) StatusPill("Invited", tone = PillTone.WARNING)
                                            when (effectiveUserSsoMode(u.role, u.ssoMode)) {
                                                "required" -> StatusPill("SSO Required", tone = PillTone.WARNING)

                                                "optional" -> StatusPill("SSO Optional", tone = PillTone.PRIMARY)

                                                else -> if (u.ssoProviders.isNotEmpty()) {
                                                    StatusPill(
                                                        "SSO",
                                                        tone = PillTone.PRIMARY
                                                    )
                                                }
                                            }
                                            if (mfaCount > 0) StatusPill("$mfaCount MFA", tone = PillTone.SUCCESS)
                                            u.portalUnits.forEach { code ->
                                                StatusPill("Unit $code", tone = PillTone.NEUTRAL)
                                            }
                                        }
                                    }
                                    if (!u.username.equals(meUsername, ignoreCase = true)) {
                                        IconButton(onClick = { editUserUsername = u.username }) {
                                            Icon(
                                                imageVector = Icons.Outlined.Edit,
                                                contentDescription = "Edit ${u.username}",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        PendingGateShareInvitesCard(
                            gatePhone = gatePhone,
                            api = api,
                            invites = shareInvites,
                            onInvitesUpdated = { updated -> shareInvites = updated },
                            onError = { error = it },
                            onMessage = onMessage
                        )
                        GateUserShareForm(
                            gatePhone = gatePhone,
                            api = api,
                            onError = { error = it },
                            onMessage = onMessage,
                            onUsersUpdated = { updated -> users = updated },
                            onShared = { refreshUsers() }
                        )
                    }
                }

                // 2b. Single Sign-On (Per-Gate OAuth / OIDC — Staff/Admin Only)
                item(key = "sso", contentType = "section_sso") {
                    val ssoCount = ssoList.providers.size
                    CollapsibleSection(
                        title = if (ssoCount > 0) "Single Sign-On ($ssoCount)" else "Single Sign-On",
                        expanded = openSso,
                        onToggle = { openSso = !openSso },
                        helpText = "Configure per-gate OAuth / OpenID Connect Single Sign-On providers " +
                            "(Google Workspace, Microsoft Entra ID, Okta, or custom OIDC) for staff and " +
                            "admin accounts. Resident Portal accounts always use password or passkey sign-in."
                    ) {
                        GateSsoSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            ssoList = ssoList,
                            onError = { error = it },
                            onMessage = onMessage,
                            onRefreshSso = { refreshSso() },
                            onUsersUpdated = { updated -> users = updated },
                            onRefreshUsers = { refreshUsers() }
                        )
                    }
                }

                // 2b. Gate Configuration, Tracker & Directory Features
                if (showGateConfigSection) {
                    item(key = "gate-config", contentType = "section_gate_config") {
                        val prefsControlsEnabled = prefsState.hasBaseline && !prefsState.saving
                        CollapsibleSection(
                            title = "Gate Configuration",
                            expanded = openGateConfig,
                            onToggle = { openGateConfig = !openGateConfig },
                            helpText = if (showExtendedGateConfig) {
                                "Site identity, memory size, area codes, Tracker expansion, " +
                                    "and directory feature toggles stored in gate preferences."
                            } else {
                                "Display name shown in the app header and gate picker."
                            }
                        ) {
                            if (!prefsState.hasBaseline && prefsState.loadError != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = prefsState.loadError.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { scope.launch { prefsVm.load(api, gatePhone) } }) {
                                        Text("Retry")
                                    }
                                }
                            }

                            if (showGateConfigBlock) {
                                val cfg = prefs.gateConfig
                                val savedSiteName = cfg?.siteName.orEmpty()
                                var siteNameText by remember(gatePhone, savedSiteName) {
                                    mutableStateOf(savedSiteName)
                                }
                                val normalizedDraft = normalizeSiteNameForSave(siteNameText)
                                val siteNameDirty = normalizedDraft != normalizeSiteNameForSave(savedSiteName)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextField(
                                        value = siteNameText,
                                        onValueChange = { siteNameText = it.take(SITE_NAME_MAX_LENGTH) },
                                        label = { Text("Site Name") },
                                        supportingText = { Text("${siteNameText.length}/$SITE_NAME_MAX_LENGTH") },
                                        singleLine = true,
                                        enabled = prefsControlsEnabled,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(
                                        enabled = prefsControlsEnabled && siteNameDirty,
                                        onClick = {
                                            savePrefsPatch(
                                                patch = buildGateConfigPatch(siteName = normalizedDraft),
                                                onDone = { res ->
                                                    if (res is ResourceSaveResult.Ok) {
                                                        siteNameText = res.data.gateConfig?.siteName.orEmpty()
                                                    }
                                                }
                                            )
                                        }
                                    ) { Text("Save") }
                                }

                                if (showExtendedGateConfig) {
                                    val storedMemory = cfg?.memorySize.orEmpty()
                                    var memoryExpanded by remember(gatePhone) { mutableStateOf(false) }
                                    val memoryLabel = optionLabelWithStoredFallback(
                                        storedMemory,
                                        GATE_MEMORY_SIZE_OPTIONS
                                    ).ifBlank { "Not set" }
                                    ExposedDropdownMenuBox(
                                        expanded = memoryExpanded,
                                        onExpandedChange = {
                                            if (prefsControlsEnabled) memoryExpanded = !memoryExpanded
                                        }
                                    ) {
                                        TextField(
                                            value = memoryLabel,
                                            onValueChange = {},
                                            readOnly = true,
                                            enabled = prefsControlsEnabled,
                                            singleLine = true,
                                            label = { Text("Memory Size") },
                                            trailingIcon = {
                                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = memoryExpanded)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .menuAnchor(
                                                    ExposedDropdownMenuAnchorType.PrimaryNotEditable,
                                                    enabled = prefsControlsEnabled
                                                )
                                        )
                                        ExposedDropdownMenu(
                                            expanded = memoryExpanded,
                                            onDismissRequest = { memoryExpanded = false }
                                        ) {
                                            GATE_MEMORY_SIZE_OPTIONS.forEach { opt ->
                                                DropdownMenuItem(
                                                    text = { Text(opt) },
                                                    onClick = {
                                                        memoryExpanded = false
                                                        if (opt != storedMemory) {
                                                            savePrefsPatch(buildGateConfigPatch(memorySize = opt))
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    if (effectiveCaps.supportsAreaCodes) {
                                        val areaOptions = remember(effectiveCaps.areaCodeModes) {
                                            areaCodeOptionsForModes(effectiveCaps.areaCodeModes)
                                        }
                                        val storedArea = cfg?.areaCodes.orEmpty()
                                        var areaExpanded by remember(gatePhone) { mutableStateOf(false) }
                                        val areaLabel = optionLabelWithStoredFallback(
                                            storedArea,
                                            areaOptions
                                        ).ifBlank { "Not set" }
                                        ExposedDropdownMenuBox(
                                            expanded = areaExpanded,
                                            onExpandedChange = {
                                                if (prefsControlsEnabled && areaOptions.isNotEmpty()) {
                                                    areaExpanded = !areaExpanded
                                                }
                                            }
                                        ) {
                                            TextField(
                                                value = areaLabel,
                                                onValueChange = {},
                                                readOnly = true,
                                                enabled = prefsControlsEnabled && areaOptions.isNotEmpty(),
                                                singleLine = true,
                                                label = { Text("Area Codes") },
                                                trailingIcon = {
                                                    ExposedDropdownMenuDefaults.TrailingIcon(
                                                        expanded = areaExpanded
                                                    )
                                                },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .menuAnchor(
                                                        ExposedDropdownMenuAnchorType.PrimaryNotEditable,
                                                        enabled = prefsControlsEnabled && areaOptions.isNotEmpty()
                                                    )
                                            )
                                            ExposedDropdownMenu(
                                                expanded = areaExpanded,
                                                onDismissRequest = { areaExpanded = false }
                                            ) {
                                                areaOptions.forEach { opt ->
                                                    DropdownMenuItem(
                                                        text = { Text(opt) },
                                                        onClick = {
                                                            areaExpanded = false
                                                            if (opt != storedArea) {
                                                                savePrefsPatch(buildGateConfigPatch(areaCodes = opt))
                                                            }
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (effectiveCaps.supportsApb) {
                                        SwitchRow(
                                            title = "Anti-Pass Back",
                                            checked = cfg?.antiPassBack.equals("Y", ignoreCase = true),
                                            enabled = prefsControlsEnabled,
                                            onCheckedChange = { next ->
                                                savePrefsPatch(
                                                    buildGateConfigPatch(antiPassBack = if (next) "Y" else "N")
                                                )
                                            }
                                        )
                                    }

                                    SwitchRow(
                                        title = "1816 Interface",
                                        checked = cfg?.interface1816.equals("Y", ignoreCase = true),
                                        enabled = prefsControlsEnabled,
                                        onCheckedChange = { next ->
                                            savePrefsPatch(
                                                buildGateConfigPatch(interface1816 = if (next) "Y" else "N")
                                            )
                                        }
                                    )
                                }
                            }

                            DormantValuesNote(notes = gateConfigNotes)

                            if (effectiveCaps.supportsTracker || trackerNotes.isNotEmpty()) {
                                HorizontalDivider()
                                Text("Tracker Expansion", style = MaterialTheme.typography.titleSmall)
                                if (effectiveCaps.supportsTracker) {
                                    val trackerCfg = prefs.tracker
                                    val trackerEnabled = trackerCfg?.enabled == true
                                    SwitchRow(
                                        title = "Enable Tracker expansion",
                                        checked = trackerEnabled,
                                        enabled = prefsControlsEnabled,
                                        onCheckedChange = { next ->
                                            savePrefsPatch(buildTrackerTogglePatch(enabled = next))
                                        }
                                    )
                                    if (trackerEnabled) {
                                        SwitchRow(
                                            title = "Tracker 1 (Relays 11–18; locks Relay 1 strike time to 0s)",
                                            checked = trackerCfg.tracker1,
                                            enabled = prefsControlsEnabled,
                                            onCheckedChange = { next ->
                                                savePrefsPatch(buildTrackerTogglePatch(tracker1 = next))
                                            }
                                        )
                                        SwitchRow(
                                            title = "Tracker 2 (Relays 3–10; locks Relay 2 strike time to 0s)",
                                            checked = trackerCfg.tracker2,
                                            enabled = prefsControlsEnabled,
                                            onCheckedChange = { next ->
                                                savePrefsPatch(buildTrackerTogglePatch(tracker2 = next))
                                            }
                                        )
                                    }
                                }
                                DormantValuesNote(notes = trackerNotes)
                            }

                            if (effectiveCaps.supportsElevators) {
                                HorizontalDivider()
                                Text("Directory Features", style = MaterialTheme.typography.titleSmall)
                                val featuresCfg = prefs.features
                                SwitchRow(
                                    title = "Floors",
                                    checked = featuresCfg?.floors ?: true,
                                    enabled = prefsControlsEnabled,
                                    onCheckedChange = { next ->
                                        savePrefsPatch(buildFeaturesPatch(floors = next))
                                    }
                                )
                                SwitchRow(
                                    title = "Elevators",
                                    checked = featuresCfg?.elevators ?: true,
                                    enabled = prefsControlsEnabled,
                                    onCheckedChange = { next ->
                                        savePrefsPatch(buildFeaturesPatch(elevators = next))
                                    }
                                )
                            }
                        }
                    }
                }

                // 3. Security, Portal & Review Queues
                item(key = "portal", contentType = "section_portal") {
                    val pendingCount = pendingRequests.size + openReports.size
                    CollapsibleSection(
                        title = "Security & Resident Portal" + if (pendingCount > 0) " ($pendingCount)" else "",
                        expanded = openPortal,
                        onToggle = { openPortal = !openPortal }
                    ) {
                        val portalControlsEnabled = prefsState.hasBaseline && !prefsState.saving
                        fun savePortalPatch(patch: ResidentPortalPrefsPatchDto) {
                            savePrefsPatch(GatePrefsPatchDto(residentPortal = patch))
                        }

                        if (!prefsState.hasBaseline && prefsState.loadError != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = prefsState.loadError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { scope.launch { prefsVm.load(api, gatePhone) } }) {
                                    Text("Retry")
                                }
                            }
                        }

                        SwitchRow(
                            title = "Require strong sign-in for admin actions",
                            checked = prefs.requireStrongAdmin,
                            enabled = portalControlsEnabled,
                            onCheckedChange = { next ->
                                savePrefsPatch(GatePrefsPatchDto(requireStrongAdmin = next))
                            }
                        )

                        val portalCfg = prefs.residentPortal
                        val portalEnabled = portalCfg?.enabled == true
                        val buzzEnabled = portalCfg?.buzzEnabled == true
                        val activeBuzzRelays = effectiveBuzzRelays(portalCfg?.buzzRelays, gateRelays)
                        val autoSendReroll = portalCfg?.autoSendReroll == true
                        val autoSendVisibility = portalCfg?.autoSendVisibility == true
                        val showSnapshots = portalCfg?.showSnapshots == true
                        val allowRequests = portalCfg?.allowRequests != false
                        val requirePasskeyForBuzz = portalCfg?.requirePasskeyForBuzz == true
                        val allowSocialLogin = portalCfg?.allowSocialLogin != false
                        val savedPulseSeconds = portalCfg?.pulseSeconds ?: DEFAULT_PORTAL_PULSE_SECONDS
                        val savedMaxRerolls = portalCfg?.maxRerollsPerDay ?: DEFAULT_PORTAL_MAX_REROLLS
                        val portalDormantNotes = remember(prefs.notes) {
                            prefs.notes.filter { it.scope == "portal" }
                        }

                        SwitchRow(
                            title = "Enable Resident Portal",
                            checked = portalEnabled,
                            enabled = portalControlsEnabled,
                            onCheckedChange = {
                                savePortalPatch(
                                    buildResidentPortalPatch(
                                        current = portalCfg,
                                        openableRelays = gateRelays,
                                        enabled = it
                                    )
                                )
                            }
                        )
                        if (portalEnabled) {
                            if (!effectiveCaps.liveRelays) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = GateConnTypes.liveRelaysUnavailableMessage(
                                            login?.connType ?: initialConnType,
                                            effectiveCaps,
                                            login?.boardRevision ?: initialBoardRevision
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                    )
                                }
                            } else {
                                SwitchRow(
                                    title = "Allow residents to Buzz Me In",
                                    checked = buzzEnabled,
                                    enabled = portalControlsEnabled,
                                    onCheckedChange = {
                                        savePortalPatch(
                                            buildResidentPortalPatch(
                                                current = portalCfg,
                                                openableRelays = gateRelays,
                                                buzzEnabled = it
                                            )
                                        )
                                    }
                                )
                                if (buzzEnabled) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Relays residents can open (admins always see all relays)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (portalCfg.buzzRelays == null) {
                                            Text(
                                                text = absentBuzzRelaysLabel(gateRelays),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            val displayRelays = (gateRelays + portalCfg.buzzRelays.orEmpty())
                                                .distinct()
                                                .sorted()
                                            displayRelays.forEach { relay ->
                                                val selected = relay in activeBuzzRelays
                                                val baseLabel = relayDisplayName(prefs.relayLabels, relay)
                                                val label = if (relay !in gateRelays) {
                                                    "$baseLabel (not openable)"
                                                } else {
                                                    baseLabel
                                                }
                                                FilterChip(
                                                    selected = selected,
                                                    enabled = portalControlsEnabled,
                                                    onClick = {
                                                        savePortalPatch(
                                                            buildResidentPortalPatch(
                                                                current = portalCfg,
                                                                openableRelays = gateRelays,
                                                                toggleRelay = relay
                                                            )
                                                        )
                                                    },
                                                    label = { Text(label) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            var pulseText by remember(gatePhone, savedPulseSeconds) {
                                mutableStateOf(savedPulseSeconds.toString())
                            }
                            val parsedPulse = pulseText.toIntOrNull()
                            val pulseValid = parsedPulse != null &&
                                parsedPulse in PORTAL_PULSE_MIN_SECONDS..PORTAL_PULSE_MAX_SECONDS
                            val pulseDirty = parsedPulse != savedPulseSeconds
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextField(
                                    value = pulseText,
                                    onValueChange = { raw ->
                                        pulseText = raw.filter { it in '0'..'9' }.take(2)
                                    },
                                    label = {
                                        Text(
                                            "Pulse seconds ($PORTAL_PULSE_MIN_SECONDS–$PORTAL_PULSE_MAX_SECONDS)"
                                        )
                                    },
                                    singleLine = true,
                                    enabled = portalControlsEnabled,
                                    isError = pulseText.isNotEmpty() && !pulseValid,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    enabled = portalControlsEnabled && pulseValid && pulseDirty,
                                    onClick = {
                                        val value = parsedPulse ?: return@Button
                                        savePortalPatch(ResidentPortalPrefsPatchDto(pulseSeconds = value))
                                    }
                                ) { Text("Save") }
                            }

                            var rerollsText by remember(gatePhone, savedMaxRerolls) {
                                mutableStateOf(savedMaxRerolls.toString())
                            }
                            val parsedRerolls = rerollsText.toIntOrNull()
                            val rerollsValid = parsedRerolls != null &&
                                parsedRerolls in PORTAL_REROLLS_MIN..PORTAL_REROLLS_MAX
                            val rerollsDirty = parsedRerolls != savedMaxRerolls
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextField(
                                    value = rerollsText,
                                    onValueChange = { raw ->
                                        rerollsText = raw.filter { it in '0'..'9' }.take(2)
                                    },
                                    label = {
                                        Text(
                                            "Max rerolls per day ($PORTAL_REROLLS_MIN–$PORTAL_REROLLS_MAX)"
                                        )
                                    },
                                    singleLine = true,
                                    enabled = portalControlsEnabled,
                                    isError = rerollsText.isNotEmpty() && !rerollsValid,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    enabled = portalControlsEnabled && rerollsValid && rerollsDirty,
                                    onClick = {
                                        val value = parsedRerolls ?: return@Button
                                        savePortalPatch(ResidentPortalPrefsPatchDto(maxRerollsPerDay = value))
                                    }
                                ) { Text("Save") }
                            }

                            SwitchRow(
                                title = "Auto-send on code regeneration",
                                checked = autoSendReroll,
                                enabled = portalControlsEnabled,
                                onCheckedChange = {
                                    savePortalPatch(ResidentPortalPrefsPatchDto(autoSendReroll = it))
                                }
                            )
                            if (effectiveCaps.supportsHiddenDirectory) {
                                SwitchRow(
                                    title = "Auto-send on directory visibility change",
                                    checked = autoSendVisibility,
                                    enabled = portalControlsEnabled,
                                    onCheckedChange = {
                                        savePortalPatch(ResidentPortalPrefsPatchDto(autoSendVisibility = it))
                                    }
                                )
                            }
                            SwitchRow(
                                title = "Show gate snapshots",
                                checked = showSnapshots,
                                enabled = portalControlsEnabled,
                                onCheckedChange = {
                                    savePortalPatch(ResidentPortalPrefsPatchDto(showSnapshots = it))
                                }
                            )
                            SwitchRow(
                                title = "Allow resident requests",
                                checked = allowRequests,
                                enabled = portalControlsEnabled,
                                onCheckedChange = {
                                    savePortalPatch(ResidentPortalPrefsPatchDto(allowRequests = it))
                                }
                            )
                            SwitchRow(
                                title = "Require passkey for Buzz Me In",
                                checked = requirePasskeyForBuzz,
                                enabled = portalControlsEnabled,
                                onCheckedChange = {
                                    savePortalPatch(ResidentPortalPrefsPatchDto(requirePasskeyForBuzz = it))
                                }
                            )
                            SwitchRow(
                                title = "Allow resident social sign-in",
                                checked = allowSocialLogin,
                                enabled = portalControlsEnabled,
                                onCheckedChange = {
                                    savePortalPatch(ResidentPortalPrefsPatchDto(allowSocialLogin = it))
                                }
                            )
                        }

                        DormantValuesNote(notes = portalDormantNotes)
                    }
                }
                if (openPortal) {
                    items(
                        items = pendingRequests,
                        key = { "req-${it.id}" },
                        contentType = { "resident_request_row" }
                    ) { req ->
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            Text("Unit ${req.directoryCode} · ${req.kind}", style = MaterialTheme.typography.titleSmall)
                            if (req.note.isNotBlank()) Text(req.note, style = MaterialTheme.typography.bodySmall)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            runCatchingNonFatal {
                                                api.reviewResidentRequest(
                                                    gatePhone,
                                                    req.id,
                                                    ReviewResidentRequestBody("rejected")
                                                )
                                            }
                                                .onSuccess {
                                                    onMessage("Request rejected.")
                                                    refreshRequests()
                                                }
                                                .onFailure {
                                                    error = ApiClientFactory.parseErrorMessage(it)
                                                }
                                        }
                                    }
                                ) { Text("Reject") }
                                Button(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            runCatchingNonFatal {
                                                api.reviewResidentRequest(
                                                    gatePhone,
                                                    req.id,
                                                    ReviewResidentRequestBody("approved", apply = true)
                                                )
                                            }
                                                .onSuccess {
                                                    onMessage("Request approved.")
                                                    refreshRequests()
                                                    onReloadGate()
                                                }
                                                .onFailure {
                                                    error = ApiClientFactory.parseErrorMessage(it)
                                                }
                                        }
                                    }
                                ) { Text("Approve") }
                            }
                        }
                    }
                    items(
                        items = openReports,
                        key = { "rep-${it.id}" },
                        contentType = { "suspicious_report_row" }
                    ) { rep ->
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            Text("Suspicious · Unit ${rep.directoryCode}", style = MaterialTheme.typography.titleSmall)
                            Text(rep.txSummary, style = MaterialTheme.typography.bodySmall)
                            if (rep.note.isNotBlank()) Text(rep.note, style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    scope.launch {
                                        runCatchingNonFatal {
                                            api.resolveSuspiciousReport(
                                                gatePhone,
                                                rep.id,
                                                ResolveReportRequest("Reviewed in app")
                                            )
                                        }
                                            .onSuccess {
                                                onMessage("Report resolved.")
                                                refreshReports()
                                            }
                                            .onFailure {
                                                error = ApiClientFactory.parseErrorMessage(it)
                                            }
                                    }
                                }
                            ) { Text("Mark resolved") }
                        }
                    }
                }

                // 3b. Outbound Email (Per-Gate Email / Custom SMTP)
                item(key = "outbound-email", contentType = "section_email") {
                    val emailTitle = if (gateEmail?.mode.equals("smtp", ignoreCase = true)) {
                        "Outbound Email (Custom SMTP)"
                    } else {
                        "Outbound Email"
                    }
                    CollapsibleSection(
                        title = emailTitle,
                        expanded = openEmail,
                        onToggle = { openEmail = !openEmail },
                        helpText = "Customize the sender display name, reply-to address, or connect your own " +
                            "SMTP server for invites, alerts, and resident portal emails sent by this gate."
                    ) {
                        GateOutboundEmailSectionContent(
                            gatePhone = gatePhone,
                            emailReply = gateEmail,
                            loading = emailLoading,
                            saving = emailSaving,
                            testing = emailTesting,
                            testResult = emailTestResult,
                            syncVersion = emailSyncVersion,
                            onSave = { req -> saveGateEmail(req) },
                            onDelete = { deleteGateEmail() },
                            onTest = { testGateEmail() },
                            onClearTestResult = { emailTestResult = null }
                        )
                    }
                }

                // 3c. Email & Gate Alerts
                item(key = "alerts", contentType = "section_alerts") {
                    val recipientCount = prefs.alerts?.extraRecipients?.size ?: 0
                    CollapsibleSection(
                        title = if (recipientCount >
                            0
                        ) {
                            "Email & Gate Alerts ($recipientCount)"
                        } else {
                            "Email & Gate Alerts"
                        },
                        expanded = openAlerts,
                        onToggle = { openAlerts = !openAlerts },
                        helpText = "Configure repeated denied entry-code detection, manage up to 10 extra " +
                            "email recipients per alert category, and send a test alert to verify email " +
                            "and push delivery."
                    ) {
                        GateAlertsSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            prefsVm = prefsVm,
                            prefsState = prefsState,
                            onError = { error = it },
                            onMessage = onMessage
                        )
                    }
                }

                // 4. API Keys
                item(key = "keys", contentType = "section_keys") {
                    CollapsibleSection(
                        title = "API Keys (${apiKeys.size})",
                        expanded = openKeys,
                        onToggle = { openKeys = !openKeys },
                        helpText = "Scoped tokens for scripts, home automation, or MCP clients to access " +
                            "this gate without signing in. Each key is restricted to this gate and its " +
                            "assigned role/scopes."
                    ) {
                        val activeCreatedKey = createdKey
                        if (activeCreatedKey != null) {
                            BubbleCard(containerColor = MaterialTheme.colorScheme.primaryContainer) {
                                Text(
                                    "Key \"${activeCreatedKey.first}\" created — copy now:",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    activeCreatedKey.second,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        copySensitiveText(context, "DoorKing API Key", activeCreatedKey.second)
                                        onMessage("API key copied.")
                                    }) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                        Text("Copy", modifier = Modifier.padding(start = 4.dp))
                                    }
                                    TextButton(onClick = { createdKey = null }) { Text("Done") }
                                }
                            }
                        }
                        apiKeys.forEach { k ->
                            val usedLabel = remember(k.lastUsedAt) {
                                formatLocalDate(k.lastUsedAt).takeIf { it.isNotBlank() }?.let { "Used $it" } ?: "Unused"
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
                                        Text(k.name, style = MaterialTheme.typography.titleSmall)
                                        Row(
                                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            StatusPill(
                                                k.role.replaceFirstChar(Char::uppercase),
                                                tone = if (k.role ==
                                                    "admin"
                                                ) {
                                                    PillTone.PRIMARY
                                                } else {
                                                    PillTone.NEUTRAL
                                                }
                                            )
                                            val keyScopes = k.scopes
                                            if (!keyScopes.isNullOrEmpty()) {
                                                StatusPill("Scoped (${keyScopes.size})", tone = PillTone.PRIMARY)
                                            }
                                            StatusPill(usedLabel, tone = PillTone.NEUTRAL)
                                        }
                                    }
                                    IconButton(onClick = { revokeKeyTarget = k }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "Revoke API key ${k.name}",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                        ApiKeyCreateForm(
                            gatePhone = gatePhone,
                            api = api,
                            availableScopes = apiKeyScopes,
                            scopesError = apiKeyScopesError,
                            onCreatedKeyChange = { createdKey = it },
                            onError = { error = it },
                            onCreated = { refreshApiKeys() }
                        )
                    }
                }

                // 6. Webhooks
                item(key = "webhooks", contentType = "section_webhooks") {
                    CollapsibleSection(
                        title = "Webhooks (${webhooks.size})",
                        expanded = openWebhooks,
                        onToggle = { openWebhooks = !openWebhooks }
                    ) {
                        webhooks.forEach { w ->
                            BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(w.name, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            w.url,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TextButton(onClick = {
                                            scope.launch {
                                                runCatchingNonFatal {
                                                    api.testWebhook(gatePhone, w.id)
                                                }
                                                    .onSuccess { onMessage("Test webhook sent.") }
                                                    .onFailure {
                                                        error = ApiClientFactory.parseErrorMessage(it)
                                                    }
                                            }
                                        }) { Text("Test") }
                                        IconButton(onClick = { deleteWebhookTarget = w }) {
                                            Icon(
                                                Icons.Rounded.Delete,
                                                contentDescription = "Delete webhook ${w.name}",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        WebhookAddForm(
                            gatePhone = gatePhone,
                            api = api,
                            availableEvents = availableWebhookEvents,
                            eventsError = webhookEventsError,
                            onError = { error = it },
                            onMessage = onMessage,
                            onAdded = { refreshWebhooks() }
                        )
                    }
                }

                // 6b. Cameras (full recorder & channel configuration — always visible to admins)
                item(key = "cameras", contentType = "section_cameras") {
                    val configuredCount = cameras?.channels?.size ?: 0
                    val cameraTitle = if (cameras != null) "Cameras ($configuredCount)" else "Cameras"
                    CollapsibleSection(
                        title = cameraTitle,
                        expanded = openCameras,
                        onToggle = { openCameras = !openCameras },
                        helpText = "A Dahua/Amcrest recorder reached through Dahua's P2P cloud. After each " +
                            "transactions pull, snapshots or 2-minute clips are saved for matching minutes " +
                            "and shown on Activity. Shared by every account managing this gate; the password " +
                            "is encrypted on the server."
                    ) {
                        CameraSettingsSection(
                            gatePhone = gatePhone,
                            api = api,
                            cameraTestApi = cameraTestApi,
                            cameras = cameras,
                            syncVersion = camerasSyncVersion,
                            gateRelays = gateRelays,
                            relayLabels = prefs.relayLabels,
                            onMessage = onMessage,
                            onCamerasChanged = {
                                refreshCameras()
                                onReloadGate()
                            }
                        )
                    }
                }
            } else {
                item(key = "admin-only", contentType = "info") {
                    BubbleCard {
                        Text(
                            text = "System settings are available to gate admins only.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 7. Danger Zone
            if (isAdmin) {
                item(key = "danger", contentType = "section_danger") {
                    CollapsibleSection(
                        title = "Danger Zone",
                        expanded = openDanger,
                        onToggle = { openDanger = !openDanger },
                        helpText = "Removes everything your DoorKing server has stored for this gate " +
                            "(working copy, history, users, API keys). The physical gate hardware itself " +
                            "is untouched."
                    ) {
                        Text(
                            "Removes all locally stored data, history, snapshots, and user access for this gate. " +
                                "Nothing on the physical gate changes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { confirmDeleteGate = true }
                        ) { Text("Delete all gate data") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollapsibleSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    helpText: String? = null,
    content: @Composable () -> Unit
) {
    CollapsibleSectionCard(
        title = title,
        expanded = expanded,
        onToggle = onToggle,
        tonal = true,
        helpText = helpText
    ) {
        content()
    }
}

internal val GATE_MEMORY_SIZE_OPTIONS = listOf("1000", "2000", "3000")
internal const val DEFAULT_PORTAL_PULSE_SECONDS = 4
internal const val DEFAULT_PORTAL_MAX_REROLLS = 2
internal const val PORTAL_PULSE_MIN_SECONDS = 2
internal const val PORTAL_PULSE_MAX_SECONDS = 15
internal const val PORTAL_REROLLS_MIN = 0
internal const val PORTAL_REROLLS_MAX = 10

internal fun areaCodeOptionsForModes(modes: List<Int>): List<String> =
    modes.distinct().sorted().map { "$it Area Codes" }

internal fun optionLabelWithStoredFallback(value: String, knownOptions: List<String>): String =
    if (value.isNotBlank() && value !in knownOptions) "$value (stored)" else value

internal fun buildGateConfigPatch(
    siteName: String? = null,
    memorySize: String? = null,
    areaCodes: String? = null,
    antiPassBack: String? = null,
    interface1816: String? = null
): GatePrefsPatchDto = GatePrefsPatchDto(
    gateConfig = GateConfigPatchDto(
        siteName = siteName,
        memorySize = memorySize,
        areaCodes = areaCodes,
        antiPassBack = antiPassBack,
        interface1816 = interface1816
    )
)

internal fun buildTrackerTogglePatch(
    enabled: Boolean? = null,
    tracker1: Boolean? = null,
    tracker2: Boolean? = null
): GatePrefsPatchDto = GatePrefsPatchDto(
    tracker = GateTrackerPatchDto(
        enabled = enabled,
        tracker1 = tracker1,
        tracker2 = tracker2
    )
)

internal const val SITE_NAME_MAX_LENGTH = 40

internal fun normalizeSiteNameForSave(raw: String): String = raw.trim().take(SITE_NAME_MAX_LENGTH).trim()

internal fun showsExtendedGateConfig(systemFamily: String?): Boolean =
    systemFamily == GateSystemFamilies.SERIES30 || systemFamily == GateSystemFamilies.SERIES4E

internal fun showsSiteNameConfig(systemFamily: String?): Boolean =
    showsExtendedGateConfig(systemFamily) || systemFamily == GateSystemFamilies.SERIES1812

internal fun buildFeaturesPatch(floors: Boolean? = null, elevators: Boolean? = null): GatePrefsPatchDto =
    GatePrefsPatchDto(
        features = GateFeaturesPatchDto(
            floors = floors,
            elevators = elevators
        )
    )

internal fun gateConfigDormantNotesToDisplay(
    notes: List<DormantNoteDto>,
    gateConfig: GateConfigDto?,
    capabilities: GateCapabilities
): List<DormantNoteDto> {
    val remote = notes.filter { it.scope == "gateConfig" }
    val storedArea = gateConfig?.areaCodes.orEmpty().trim()
    val areaNote = if (!capabilities.supportsAreaCodes &&
        storedArea.isNotBlank() &&
        remote.none { it.key == "areaCodes" }
    ) {
        DormantNoteDto(
            scope = "gateConfig",
            code = "CAPABILITY_UNSUPPORTED",
            key = "areaCodes",
            label = "Area Codes",
            message = "Area Codes ($storedArea) is saved, but this gate profile does not support it."
        )
    } else {
        null
    }
    return if (areaNote != null) remote + areaNote else remote
}

/**
 * Returns the resident-portal buzz relay list matching server runtime resolution when none is
 * stored: Relay 0 if openable, otherwise none (never falling back to an arbitrary relay).
 */
internal fun effectiveBuzzRelays(stored: List<Int>?, openableRelays: List<Int>): List<Int> =
    stored ?: if (0 in openableRelays) listOf(0) else emptyList()

internal fun absentBuzzRelaysLabel(openableRelays: List<Int>): String =
    if (0 in openableRelays) "Default: Relay 0" else "None until saved"

/**
 * Builds a sparse [ResidentPortalPrefsPatchDto] keeping absent (`null`) and explicit empty (`[]`)
 * `buzzRelays` distinct. Sends `buzzRelays` only when toggling a relay explicitly so turning Buzz
 * on never invents and persists a default relay list, and preserves non-openable stored relays.
 */
internal fun buildResidentPortalPatch(
    current: ResidentPortalPrefsDto?,
    openableRelays: List<Int>,
    enabled: Boolean? = null,
    buzzEnabled: Boolean? = null,
    toggleRelay: Int? = null
): ResidentPortalPrefsPatchDto {
    val storedRelays = current?.buzzRelays
    val nextRelays = if (toggleRelay != null) {
        val base = effectiveBuzzRelays(storedRelays, openableRelays)
        val updated = if (toggleRelay in base) {
            base.filterNot { it == toggleRelay }
        } else {
            base + toggleRelay
        }
        updated.distinct().sorted()
    } else {
        null
    }
    return ResidentPortalPrefsPatchDto(
        enabled = enabled,
        buzzEnabled = buzzEnabled,
        buzzRelays = nextRelays
    )
}
