package com.doorking.gate.feature.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import com.doorking.gate.core.ui.components.CollapsibleSectionCard
import com.doorking.gate.feature.admin.bridge.GateBridgesSectionContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.ApiKeyInfoDto
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateDomainReply
import com.doorking.gate.core.network.GateEmailSettingsReply
import com.doorking.gate.core.network.GateEmailTestReply
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.openableRelaysFor
import com.doorking.gate.core.network.GateSsoListReply
import com.doorking.gate.core.network.GateUserDto
import com.doorking.gate.core.network.ResidentRequestDto
import com.doorking.gate.core.network.ResolveReportRequest
import com.doorking.gate.core.network.ReviewResidentRequestBody
import com.doorking.gate.core.network.SuspiciousReportDto
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.network.UpdateGateEmailRequest
import com.doorking.gate.core.network.WebhookInfoDto
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.GateBrandingState
import com.doorking.gate.core.ui.components.HelpIconButton
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

internal val NO_SEGMENT_BORDER = BorderStroke(0.dp, Color.Transparent)

internal suspend inline fun <T> safeSystemCall(block: () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }


internal fun parseSystemApiError(raw: String?, code: Int, fallback: String): String {
    if (!raw.isNullOrBlank()) {
        val parsed = runCatching { ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw) }.getOrNull()
        if (parsed != null && parsed.error.isNotBlank()) return parsed.error
    }
    return "$fallback (HTTP $code)"
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SystemSettingsScreen(
    gatePhone: String,
    api: DoorkingApi,
    isAdmin: Boolean,
    meUsername: String,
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
    onGateConnTypeChanged: (connType: String, capabilities: GateCapabilities) -> Unit = { _, _ -> },
    transports: TransportsInfo? = null,
    openableRelays: List<Int>? = null,
    onDeletedGate: () -> Unit,
    onReloadGate: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf<GateLoginDto?>(null) }
    var loginSyncVersion by remember { mutableIntStateOf(0) }
    var users by remember { mutableStateOf<List<GateUserDto>>(emptyList()) }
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
    var webhooks by remember { mutableStateOf<List<WebhookInfoDto>>(emptyList()) }
    var reports by remember { mutableStateOf<List<SuspiciousReportDto>>(emptyList()) }
    var requests by remember { mutableStateOf<List<ResidentRequestDto>>(emptyList()) }
    var prefs by remember { mutableStateOf(GatePrefsDto()) }
    var prefsSyncVersion by remember { mutableIntStateOf(0) }
    var cameras by remember { mutableStateOf<CameraSettingsDto?>(null) }
    var camerasSyncVersion by remember { mutableIntStateOf(0) }
    var createdKey by remember(gatePhone) { mutableStateOf<Pair<String, String>?>(null) }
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
                logoMode = initialBranding.logoMode.ifBlank { "with_name" },
            ),
        )
    }
    var sessionCustomDomain by remember(gatePhone, initialCustomDomain) { mutableStateOf(initialCustomDomain) }
    var sessionHubOrigin by remember(gatePhone, initialHubOrigin) { mutableStateOf(initialHubOrigin) }
    var sessionVerifiedGateCount by remember(gatePhone, initialVerifiedGateCount) {
        mutableIntStateOf(initialVerifiedGateCount)
    }

    var hasLoadedOnce by remember(gatePhone) { mutableStateOf(false) }

    val effectiveFamily = login?.systemFamily ?: GateSystemFamilies.SERIES30
    val effectiveCaps = login?.capabilities ?: GateCapabilities()
    val pendingRequests = remember(requests) { requests.filter { it.status == "pending" } }
    val openReports = remember(reports) { reports.filter { it.status == "open" } }
    val gateRelays = remember(prefs, effectiveFamily, effectiveCaps.maxRelays, openableRelays) {
        openableRelaysFor(prefs, effectiveFamily, openableRelays).filter { it < effectiveCaps.maxRelays }
    }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    suspend fun refreshPrefs() {
        safeSystemCall { api.getPrefs(gatePhone) }?.let { loaded ->
            prefs = loaded
            prefsSyncVersion++
        }
    }

    suspend fun refreshLogin(): GateLoginDto? =
        safeSystemCall { api.getGateLogin(gatePhone) }?.also { loaded ->
            login = loaded
            loginSyncVersion++
        }

    suspend fun refreshUsers() {
        safeSystemCall { api.getGateUsers(gatePhone).users }?.let { users = it }
    }

    suspend fun refreshSso() {
        safeSystemCall { api.getGateSsoProviders(gatePhone) }?.let { ssoList = it }
    }

    suspend fun refreshDomain() {
        safeSystemCall {
            val res = api.getGateDomain(gatePhone)
            if (res.isSuccessful) res.body() else null
        }?.let { loaded ->
            gateDomain = loaded
            domainSyncVersion++
        }
    }

    suspend fun refreshEmail() {
        emailLoading = true
        try {
            safeSystemCall {
                val res = api.getGateEmail(gatePhone)
                if (res.isSuccessful) res.body() else null
            }?.let { loaded ->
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
                val res = api.updateGateEmail(gatePhone, request)
                if (!res.isSuccessful) {
                    error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Failed to save email settings"))
                }
                res.body() ?: error("Empty response saving email settings")
            }
                .onSuccess { updated ->
                    gateEmail = updated
                    emailSyncVersion++
                    onMessage("Outbound email settings saved.")
                }
                .onFailure { err ->
                    error = err.message ?: ApiClientFactory.parseErrorMessage(err)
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
                val res = api.deleteGateEmail(gatePhone)
                if (!res.isSuccessful) {
                    error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Failed to reset email settings"))
                }
                res.body()
            }
                .onSuccess { reply ->
                    if (reply?.email != null) {
                        gateEmail = reply.email
                        emailSyncVersion++
                    } else {
                        refreshEmail()
                    }
                    onMessage("Outbound email reset to platform default.")
                }
                .onFailure { err ->
                    error = err.message ?: ApiClientFactory.parseErrorMessage(err)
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
                        runCatching {
                            ApiClientFactory.json.decodeFromString<GateEmailTestReply>(raw)
                        }.getOrNull()
                    }
                    if (parsed != null && !parsed.error.isNullOrBlank()) {
                        parsed
                    } else {
                        error(parseSystemApiError(rawErr, res.code(), "Test email failed"))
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
                    val msg = err.message ?: ApiClientFactory.parseErrorMessage(err)
                    emailTestResult = GateEmailTestReply(
                        ok = false,
                        mode = gateEmail?.mode ?: "default",
                        error = msg,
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
        safeSystemCall { api.getWebhooks(gatePhone).webhooks }?.let { webhooks = it }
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
            val p = api.getPrefs(gatePhone)
            prefs = p
            prefsSyncVersion++
            if (isAdmin) {
                emailLoading = true
                try {
                    coroutineScope {
                        val loginDef = async { safeSystemCall { api.getGateLogin(gatePhone) } }
                        val usersDef = async { safeSystemCall { api.getGateUsers(gatePhone).users } ?: emptyList() }
                        val ssoDef = async { safeSystemCall { api.getGateSsoProviders(gatePhone) } ?: GateSsoListReply() }
                        val domainDef = async {
                            safeSystemCall {
                                val res = api.getGateDomain(gatePhone)
                                if (res.isSuccessful) res.body() else null
                            }
                        }
                        val emailDef = async {
                            safeSystemCall {
                                val res = api.getGateEmail(gatePhone)
                                if (res.isSuccessful) res.body() else null
                            }
                        }
                        val keysDef = async { safeSystemCall { api.getApiKeys(gatePhone).apiKeys } ?: emptyList() }
                        val webhooksDef = async { safeSystemCall { api.getWebhooks(gatePhone).webhooks } ?: emptyList() }
                        val reportsDef = async { safeSystemCall { api.getSuspiciousReports(gatePhone).reports } ?: emptyList() }
                        val requestsDef = async { safeSystemCall { api.getAdminResidentRequests(gatePhone).requests } ?: emptyList() }
                        val camsDef = async { safeSystemCall { api.getCameras(gatePhone).settings } }
                        val sessionDef = async { safeSystemCall { api.getSession() } }

                        login = loginDef.await()
                        loginSyncVersion++
                        users = usersDef.await()
                        ssoList = ssoDef.await()
                        gateDomain = domainDef.await()
                        domainSyncVersion++
                        gateEmail = emailDef.await()
                        emailSyncVersion++
                        apiKeys = keysDef.await()
                        webhooks = webhooksDef.await()
                        reports = reportsDef.await()
                        requests = requestsDef.await()
                        cameras = camsDef.await()
                        camerasSyncVersion++
                        sessionDef.await()?.let { refreshedSession ->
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
                                    logoSlug = refreshedGate.logoSlug,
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
            .onSuccess { hasLoadedOnce = true; loading = false; refreshing = false }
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
            onReloadGate = onReloadGate,
            onMessage = onMessage,
            onDismiss = { editUserUsername = null },
        )
    }

    if (revokeKeyTarget != null) {
        val target = revokeKeyTarget!!
        AlertDialog(
            onDismissRequest = { revokeKeyTarget = null },
            title = { Text("Revoke API key \"${target.name}\"?") },
            text = { Text("Anything using this key stops working immediately. This cannot be undone.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    onClick = {
                        revokeKeyTarget = null
                        scope.launch {
                            runCatchingNonFatal {
                                val res = api.revokeApiKey(gatePhone, target.id)
                                if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Revoke failed"))
                            }
                                .onSuccess { onMessage("Revoked \"${target.name}\"."); refreshApiKeys() }
                                .onFailure { error = it.message ?: "Revoke failed" }
                        }
                    },
                ) { Text("Revoke") }
            },
            dismissButton = { TextButton(onClick = { revokeKeyTarget = null }) { Text("Cancel") } },
        )
    }

    if (deleteWebhookTarget != null) {
        val target = deleteWebhookTarget!!
        AlertDialog(
            onDismissRequest = { deleteWebhookTarget = null },
            title = { Text("Delete webhook \"${target.name}\"?") },
            text = { Text("Stops event deliveries to ${target.url}.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    onClick = {
                        deleteWebhookTarget = null
                        scope.launch {
                            runCatchingNonFatal {
                                val res = api.deleteWebhook(gatePhone, target.id)
                                if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Delete failed"))
                            }
                                .onSuccess { onMessage("Deleted webhook \"${target.name}\"."); refreshWebhooks() }
                                .onFailure { error = it.message ?: "Delete failed" }
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteWebhookTarget = null }) { Text("Cancel") } },
        )
    }

    if (confirmDeleteGate) {
        AlertDialog(
            onDismissRequest = { confirmDeleteGate = false },
            title = { Text("Delete all stored gate data?") },
            text = { Text("Permanently removes this gate, history, snapshots, and all user access from this server. Nothing on the physical gate changes.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmDeleteGate = false
                        scope.launch {
                            runCatchingNonFatal {
                                val res = api.deleteGateData(gatePhone)
                                if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Delete failed"))
                            }
                                .onSuccess { onDeletedGate() }
                                .onFailure { error = it.message ?: "Delete failed" }
                        }
                    },
                ) { Text("Delete all gate data") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteGate = false }) { Text("Cancel") } },
        )
    }

    if (loading && !hasLoadedOnce) {
        FullScreenLoading("Loading system settings…")
        return
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { scope.launch { load(initial = false) } },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (error != null) {
                item(key = "err", contentType = "error") {
                    ErrorBanner(error!!, onRetry = { scope.launch { load(initial = false) } })
                }
            }

            if (isAdmin) {
                // 1. Gate Connection
                item(key = "login", contentType = "section_login") {
                    CollapsibleSection(
                        title = "Gate Connection",
                        expanded = openLogin,
                        onToggle = { openLogin = !openLogin },
                        helpText = "The connection type, 4-digit gate master code, and DKS Cloud login or direct-link target (network host or serial device) used for every pull, send, live relay action, and scheduled transfer. Stored encrypted on your server.",
                    ) {
                        GateLoginSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            login = login,
                            transports = transports,
                            syncVersion = loginSyncVersion,
                            onError = { error = it },
                            onMessage = onMessage,
                            onSaved = { refreshLogin() },
                            onCheckStarted = onGateLoginCheckStarted,
                            onConnTypeChanged = onGateConnTypeChanged,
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
                            helpText = "Serial bridges owned by this gate. Claim a bridge, check its status, update its firmware, or provision it on your local network.",
                        ) {
                            GateBridgesSectionContent(
                                gatePhone = gatePhone,
                                api = api,
                                serverUrl = serverUrl,
                                bridgeUrl = transports?.bridgeUrl,
                                gateConnType = login?.connType,
                                onMessage = onMessage,
                                onGateChanged = { refreshLogin() },
                            )
                        }
                    }
                }

                // 1b. Branding & Custom Logo
                item(key = "branding", contentType = "section_branding") {
                    val verifiedCustomDomain = when {
                        gateDomain != null -> gateDomain?.domain
                            ?.takeIf { it.status.equals("verified", ignoreCase = true) }
                            ?.domain
                            ?.takeIf { it.isNotBlank() }
                        else -> sessionCustomDomain?.takeIf { it.isNotBlank() }
                    }
                    val effectiveHubOrigin = gateDomain?.hubOrigin?.takeIf { it.isNotBlank() }
                        ?: sessionHubOrigin?.takeIf { it.isNotBlank() }
                    val effectiveVerifiedGateCount = when {
                        gateDomain != null && (
                            gateDomain!!.verifiedGateCount > 0 ||
                                !gateDomain!!.hubOrigin.isNullOrBlank()
                            ) -> gateDomain!!.verifiedGateCount
                        else -> sessionVerifiedGateCount
                    }
                    CollapsibleSection(
                        title = "Branding & Custom Logo",
                        expanded = openBranding,
                        onToggle = { openBranding = !openBranding },
                        helpText = "Upload an icon and/or wide banner with optional separate dark-mode variants for headers, the gate picker, resident portal, and sign-in screen.",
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
                            onMessage = onMessage,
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
                        helpText = "Connect your own hostname (for example gate.yourcommunity.org) with automatic HTTPS, branded sign-in, Resident Portal links, and custom-domain SSO callback URLs.",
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
                            onMessage = onMessage,
                        )
                    }
                }

                // 2. Gate Users & Share (lazy user rows in parent LazyColumn)
                item(key = "users-header", contentType = "section_header") {
                    SystemSectionHeader(
                        title = "Gate Users (${users.size})",
                        expanded = openUsers,
                        onToggle = { openUsers = !openUsers },
                    )
                }
                if (openUsers) {
                    items(
                        items = users,
                        key = { "gate-user-${it.username}" },
                        contentType = { "gate_user_row" },
                    ) { u ->
                        val lastSignIn = remember(u.lastSignIn) {
                            formatLocalDate(u.lastSignIn).ifBlank { "Never" }
                        }
                        val mfaCount = u.passkeyCount + u.biometricKeyCount
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.padding(start = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(u.username, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "Last sign-in: $lastSignIn",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (u.email.isNotBlank()) {
                                        Text(
                                            text = u.email,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (u.phone.isNotBlank()) {
                                        Text(
                                            text = u.phone,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        StatusPill(gateRoleLabel(u.role), tone = gateRoleTone(u.role))
                                        if (u.invited) StatusPill("Invited", tone = PillTone.Warning)
                                        when (effectiveUserSsoMode(u.role, u.ssoMode)) {
                                            "required" -> StatusPill("SSO Required", tone = PillTone.Warning)
                                            "optional" -> StatusPill("SSO Optional", tone = PillTone.Primary)
                                            else -> if (u.ssoProviders.isNotEmpty()) StatusPill("SSO", tone = PillTone.Primary)
                                        }
                                        if (mfaCount > 0) StatusPill("$mfaCount MFA", tone = PillTone.Success)
                                        u.portalUnits.forEach { code ->
                                            StatusPill("Unit $code", tone = PillTone.Neutral)
                                        }
                                    }
                                }
                                if (!u.username.equals(meUsername, ignoreCase = true)) {
                                    IconButton(onClick = { editUserUsername = u.username }) {
                                        Icon(
                                            imageVector = Icons.Outlined.Edit,
                                            contentDescription = "Edit ${u.username}",
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item(key = "users-share-form", contentType = "share_form") {
                        GateUserShareForm(
                            gatePhone = gatePhone,
                            api = api,
                            onError = { error = it },
                            onMessage = onMessage,
                            onUsersUpdated = { updated -> users = updated },
                            onShared = { refreshUsers() },
                            modifier = Modifier.padding(start = 8.dp),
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
                        helpText = "Configure per-gate OAuth / OpenID Connect Single Sign-On providers (Google Workspace, Microsoft Entra ID, Okta, or custom OIDC) for staff and admin accounts. Resident Portal accounts always use password or passkey sign-in.",
                    ) {
                        GateSsoSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            ssoList = ssoList,
                            onError = { error = it },
                            onMessage = onMessage,
                            onRefreshSso = { refreshSso() },
                            onUsersUpdated = { updated -> users = updated },
                            onRefreshUsers = { refreshUsers() },
                        )
                    }
                }

                // 3. Security, Portal & Review Queues
                item(key = "portal", contentType = "section_portal") {
                    val pendingCount = pendingRequests.size + openReports.size
                    CollapsibleSection(
                        title = "Security & Resident Portal" + if (pendingCount > 0) " ($pendingCount)" else "",
                        expanded = openPortal,
                        onToggle = { openPortal = !openPortal },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Require strong sign-in for admin actions", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Switch(
                                checked = prefs.requireStrongAdmin,
                                onCheckedChange = { next ->
                                    scope.launch {
                                        val body = buildJsonObject { put("requireStrongAdmin", JsonPrimitive(next)) }
                                        runCatchingNonFatal {
                                            val res = api.updatePrefs(gatePhone, body)
                                            if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save failed"))
                                        }
                                            .onSuccess { refreshPrefs(); onReloadGate() }
                                            .onFailure { error = it.message ?: ApiClientFactory.parseErrorMessage(it) }
                                    }
                                },
                            )
                        }

                        val portalCfg = prefs.residentPortal
                        val portalEnabled = portalCfg?.enabled == true
                        val buzzEnabled = portalCfg?.buzzEnabled == true
                        val activeBuzzRelays = (portalCfg?.buzzRelays ?: DEFAULT_BUZZ_RELAYS).ifEmpty { DEFAULT_BUZZ_RELAYS }
                        val autoSendReroll = portalCfg?.autoSendReroll == true
                        val autoSendVisibility = portalCfg?.autoSendVisibility == true
                        val allowSocialLogin = portalCfg?.allowSocialLogin != false

                        fun savePortalPatch(
                            nextEnabled: Boolean = portalEnabled,
                            nextBuzzEnabled: Boolean = buzzEnabled,
                            nextBuzzRelays: List<Int> = activeBuzzRelays,
                            nextAutoSendReroll: Boolean = autoSendReroll,
                            nextAutoSendVisibility: Boolean = autoSendVisibility,
                            nextAllowSocialLogin: Boolean = allowSocialLogin,
                        ) {
                            scope.launch {
                                val body = buildJsonObject {
                                    put(
                                        "residentPortal",
                                        buildJsonObject {
                                            put("enabled", JsonPrimitive(nextEnabled))
                                            put("buzzEnabled", JsonPrimitive(nextBuzzEnabled))
                                            put(
                                                "buzzRelays",
                                                JsonArray(nextBuzzRelays.distinct().sorted().map { JsonPrimitive(it) }),
                                            )
                                            put("pulseSeconds", JsonPrimitive(portalCfg?.pulseSeconds ?: 4))
                                            put("maxRerollsPerDay", JsonPrimitive(portalCfg?.maxRerollsPerDay ?: 2))
                                            put("autoSendReroll", JsonPrimitive(nextAutoSendReroll))
                                            put("autoSendVisibility", JsonPrimitive(nextAutoSendVisibility))
                                            put("showSnapshots", JsonPrimitive(portalCfg?.showSnapshots == true))
                                            put("allowRequests", JsonPrimitive(portalCfg?.allowRequests != false))
                                            put("requirePasskeyForBuzz", JsonPrimitive(portalCfg?.requirePasskeyForBuzz == true))
                                            put("allowSocialLogin", JsonPrimitive(nextAllowSocialLogin))
                                        },
                                    )
                                }
                                runCatchingNonFatal {
                                    val res = api.updatePrefs(gatePhone, body)
                                    if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save failed"))
                                }
                                    .onSuccess { refreshPrefs(); onReloadGate() }
                                    .onFailure { error = it.message ?: ApiClientFactory.parseErrorMessage(it) }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Enable Resident Portal", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Switch(checked = portalEnabled, onCheckedChange = { savePortalPatch(nextEnabled = it) })
                        }
                        if (portalEnabled) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Allow residents to Buzz Me In", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Switch(checked = buzzEnabled, onCheckedChange = { savePortalPatch(nextBuzzEnabled = it) })
                            }
                            if (buzzEnabled) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "Relays residents can open (admins always see all relays)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        gateRelays.forEach { relay ->
                                            val selected = relay in activeBuzzRelays
                                            val label = relayDisplayName(prefs.relayLabels, relay)
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    val next = if (selected) activeBuzzRelays.filterNot { it == relay } else activeBuzzRelays + relay
                                                    savePortalPatch(nextBuzzRelays = next.ifEmpty { listOf(gateRelays.first()) })
                                                },
                                                label = { Text(label) },
                                            )
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Auto-send on code regeneration",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = autoSendReroll,
                                    onCheckedChange = { savePortalPatch(nextAutoSendReroll = it) },
                                )
                            }
                            if (effectiveCaps.supportsHiddenDirectory) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Auto-send on directory visibility change",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = autoSendVisibility,
                                        onCheckedChange = { savePortalPatch(nextAutoSendVisibility = it) },
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Allow resident social sign-in",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = allowSocialLogin,
                                    onCheckedChange = { savePortalPatch(nextAllowSocialLogin = it) },
                                )
                            }
                        }
                    }
                }
                if (openPortal) {
                    items(
                        items = pendingRequests,
                        key = { "req-${it.id}" },
                        contentType = { "resident_request_row" },
                    ) { req ->
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.padding(start = 8.dp),
                        ) {
                            Text("Unit ${req.directoryCode} · ${req.kind}", style = MaterialTheme.typography.titleSmall)
                            if (req.note.isNotBlank()) Text(req.note, style = MaterialTheme.typography.bodySmall)
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            runCatchingNonFatal { api.reviewResidentRequest(gatePhone, req.id, ReviewResidentRequestBody("rejected")) }
                                                .onSuccess { onMessage("Request rejected."); refreshRequests() }
                                                .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                        }
                                    },
                                ) { Text("Reject") }
                                Button(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            runCatchingNonFatal { api.reviewResidentRequest(gatePhone, req.id, ReviewResidentRequestBody("approved", apply = true)) }
                                                .onSuccess { onMessage("Request approved."); refreshRequests(); onReloadGate() }
                                                .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                        }
                                    },
                                ) { Text("Approve") }
                            }
                        }
                    }
                    items(
                        items = openReports,
                        key = { "rep-${it.id}" },
                        contentType = { "suspicious_report_row" },
                    ) { rep ->
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.padding(start = 8.dp),
                        ) {
                            Text("Suspicious · Unit ${rep.directoryCode}", style = MaterialTheme.typography.titleSmall)
                            Text(rep.txSummary, style = MaterialTheme.typography.bodySmall)
                            if (rep.note.isNotBlank()) Text(rep.note, style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    scope.launch {
                                        runCatchingNonFatal { api.resolveSuspiciousReport(gatePhone, rep.id, ResolveReportRequest("Reviewed in app")) }
                                            .onSuccess { onMessage("Report resolved."); refreshReports() }
                                            .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                    }
                                },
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
                        helpText = "Customize the sender display name, reply-to address, or connect your own SMTP server for invites, alerts, and resident portal emails sent by this gate.",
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
                            onClearTestResult = { emailTestResult = null },
                        )
                    }
                }

                // 3c. Email & Gate Alerts
                item(key = "alerts", contentType = "section_alerts") {
                    val recipientCount = prefs.alerts?.extraRecipients?.size ?: 0
                    CollapsibleSection(
                        title = if (recipientCount > 0) "Email & Gate Alerts ($recipientCount)" else "Email & Gate Alerts",
                        expanded = openAlerts,
                        onToggle = { openAlerts = !openAlerts },
                        helpText = "Configure repeated denied entry-code detection, manage up to 10 extra email recipients per alert category, and send a test alert to verify email and push delivery.",
                    ) {
                        GateAlertsSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            alerts = prefs.alerts,
                            syncVersion = prefsSyncVersion,
                            onError = { error = it },
                            onMessage = onMessage,
                            onPrefsUpdated = { updated ->
                                prefs = updated
                                prefsSyncVersion++
                            },
                            onSaved = { refreshPrefs() },
                        )
                    }
                }

                // 4. API Keys (lazy key rows + create form)
                item(key = "keys-header", contentType = "section_header") {
                    SystemSectionHeader(
                        title = "API Keys (${apiKeys.size})",
                        expanded = openKeys,
                        onToggle = { openKeys = !openKeys },
                        helpText = "Scoped tokens for scripts, home automation, or MCP clients to access this gate without signing in. Each key is restricted to this gate and its assigned role/scopes.",
                    )
                }
                if (openKeys) {
                    val activeCreatedKey = createdKey
                    if (activeCreatedKey != null) {
                        item(key = "keys-created", contentType = "created_key") {
                            BubbleCard(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.padding(start = 8.dp),
                            ) {
                                Text("Key \"${activeCreatedKey.first}\" created — copy now:", style = MaterialTheme.typography.titleSmall)
                                Text(activeCreatedKey.second, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clip.setPrimaryClip(ClipData.newPlainText("DoorKing API Key", activeCreatedKey.second))
                                        onMessage("API key copied.")
                                    }) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                        Text("Copy", modifier = Modifier.padding(start = 4.dp))
                                    }
                                    TextButton(onClick = { createdKey = null }) { Text("Done") }
                                }
                            }
                        }
                    }
                    items(
                        items = apiKeys,
                        key = { "apikey-${it.id}" },
                        contentType = { "api_key_row" },
                    ) { k ->
                        val usedLabel = remember(k.lastUsedAt) {
                            formatLocalDate(k.lastUsedAt).takeIf { it.isNotBlank() }?.let { "Used $it" } ?: "Unused"
                        }
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.padding(start = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(k.name, style = MaterialTheme.typography.titleSmall)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        StatusPill(k.role.replaceFirstChar(Char::uppercase), tone = if (k.role == "admin") PillTone.Primary else PillTone.Neutral)
                                        val keyScopes = k.scopes
                                        if (!keyScopes.isNullOrEmpty()) {
                                            StatusPill("Scoped (${keyScopes.size})", tone = PillTone.Primary)
                                        }
                                        StatusPill(usedLabel, tone = PillTone.Neutral)
                                    }
                                }
                                OutlinedButton(
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                    onClick = { revokeKeyTarget = k },
                                ) { Text("Revoke") }
                            }
                        }
                    }
                    item(key = "keys-create-form", contentType = "api_key_form") {
                        ApiKeyCreateForm(
                            gatePhone = gatePhone,
                            api = api,
                            onCreatedKeyChange = { createdKey = it },
                            onError = { error = it },
                            onCreated = { refreshApiKeys() },
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }

                // 6. Webhooks (lazy webhook rows + add form)
                item(key = "webhooks-header", contentType = "section_header") {
                    SystemSectionHeader(
                        title = "Webhooks (${webhooks.size})",
                        expanded = openWebhooks,
                        onToggle = { openWebhooks = !openWebhooks },
                    )
                }
                if (openWebhooks) {
                    items(
                        items = webhooks,
                        key = { "webhook-${it.id}" },
                        contentType = { "webhook_row" },
                    ) { w ->
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.padding(start = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(w.name, style = MaterialTheme.typography.titleSmall)
                                    Text(w.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            runCatchingNonFatal { api.testWebhook(gatePhone, w.id) }
                                                .onSuccess { onMessage("Test webhook sent.") }
                                                .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                        }
                                    }) { Text("Test") }
                                    IconButton(onClick = { deleteWebhookTarget = w }) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Delete webhook ${w.name}", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                    item(key = "webhooks-add-form", contentType = "webhook_form") {
                        WebhookAddForm(
                            gatePhone = gatePhone,
                            api = api,
                            onError = { error = it },
                            onMessage = onMessage,
                            onAdded = { refreshWebhooks() },
                            modifier = Modifier.padding(start = 8.dp),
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
                        helpText = "A Dahua/Amcrest recorder reached through Dahua's P2P cloud. After each transactions pull, snapshots or 2-minute clips are saved for matching minutes and shown on Activity. Shared by every account managing this gate; the password is encrypted on the server.",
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
                            },
                        )
                    }
                }
            } else {
                item(key = "admin-only", contentType = "info") {
                    BubbleCard {
                        Text(
                            text = "System settings are available to gate admins only.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        helpText = "Removes everything your DoorKing server has stored for this gate (working copy, history, users, API keys). The physical gate hardware itself is untouched.",
                    ) {
                        Text(
                            "Removes all locally stored data, history, snapshots, and user access for this gate. Nothing on the physical gate changes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { confirmDeleteGate = true },
                        ) { Text("Delete all gate data") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemSectionHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    helpText: String? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse $title" else "Expand $title",
                    onClick = onToggle,
                )
                .semantics(mergeDescendants = true) {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!helpText.isNullOrBlank()) {
                    HelpIconButton(title = title, text = helpText)
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CollapsibleSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    helpText: String? = null,
    content: @Composable () -> Unit,
) {
    CollapsibleSectionCard(
        title = title,
        expanded = expanded,
        onToggle = onToggle,
        tonal = true,
        helpText = helpText,
    ) {
        content()
    }
}
