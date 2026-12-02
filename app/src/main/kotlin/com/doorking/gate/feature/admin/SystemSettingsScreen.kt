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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import com.doorking.gate.core.ui.components.CollapsibleSectionCard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.network.ALERT_CATEGORY_META
import com.doorking.gate.core.network.AlertExtraRecipient
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.ApiKeyInfoDto
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.CameraTestChannelDto
import com.doorking.gate.core.network.CreateApiKeyRequest
import com.doorking.gate.core.network.CreateGateUserRequest
import com.doorking.gate.core.network.CreateWebhookRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.ForcePasswordResetRequest
import com.doorking.gate.core.network.GateAlertSettings
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GateLoginUpdateRequest
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GateUserDto
import com.doorking.gate.core.network.RepeatedDeniedRule
import com.doorking.gate.core.network.ResidentRequestDto
import com.doorking.gate.core.network.ResolveReportRequest
import com.doorking.gate.core.network.ReviewResidentRequestBody
import com.doorking.gate.core.network.ShareGateRequest
import com.doorking.gate.core.network.SuspiciousReportDto
import com.doorking.gate.core.network.TestAlertRequest
import com.doorking.gate.core.network.UpdateGateUserRequest
import com.doorking.gate.core.network.WebhookInfoDto
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.HelpIconButton
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val NO_SEGMENT_BORDER = BorderStroke(0.dp, Color.Transparent)
private val GATE_ROLE_OPTIONS = listOf("readonly", "editor", "admin")
private val API_KEY_SCOPE_PRESETS = listOf(
    "full" to "Full role",
    "mcpRead" to "MCP Read-Only",
    "mcpStaging" to "MCP Staging",
)
private val MCP_READ_SCOPES = listOf(
    "gate:read", "directory:read", "transactions:read", "insights:read",
    "history:read", "settings:read", "relays:read", "schedules:read", "cameras:read",
)
private val MCP_STAGING_SCOPES = listOf(
    "gate:read", "directory:read", "directory:write", "transactions:read",
    "insights:read", "history:read", "settings:read", "settings:write",
    "relays:read", "schedules:read", "cameras:read", "gate:pull",
)
private val DEFAULT_WEBHOOK_EVENTS = listOf("send.completed", "relay.changed")
private val DEFAULT_BUZZ_RELAYS = listOf(0)
private val CAMERA_MODE_OPTIONS = listOf("snapshots" to "Snapshots", "video" to "Video")
private val CAMERA_FRAME_OPTIONS = listOf(1, 2, 3, 4, 6)
private val CAMERA_FRAMES_AFTER_OPTIONS = listOf(0, 1, 2, 3, 4, 6)
private val CAMERA_CLIP_TRIES_OPTIONS = listOf(1, 2, 3, 4, 5)
private val CAMERA_EVENT_OPTIONS = listOf("access" to "Access events", "all" to "All events")
private val CAMERA_KEEP_DAYS_OPTIONS = listOf(0 to "Forever", 15 to "15d", 30 to "30d", 60 to "60d", 90 to "90d")
private const val MAX_CAMERA_CHANNELS = 8
private const val DEFAULT_CAMERA_CHANNEL_ROWS = 4
private const val MAX_ALERT_RECIPIENTS = 10
private val ALERT_EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
private val ALERT_CATEGORY_LABEL_MAP = ALERT_CATEGORY_META.associate { it.key to it.label }

internal data class CameraChannelFormRow(
    val channel: String = "",
    val name: String = "",
    val relays: List<Int> = emptyList(),
)

internal data class CameraFormState(
    val enabled: Boolean = true,
    val serial: String = "",
    val username: String = "",
    val password: String = "",
    val clockOffset: String = "0",
    val mode: String = "snapshots",
    val frames: Int = 3,
    val framesAfter: Int = 0,
    val clipTries: Int = 2,
    val events: String = "access",
    val keepDays: Int = 0,
    val backfillHours: String = "24",
    val channels: List<CameraChannelFormRow> = defaultCameraChannelRows(null),
)

internal fun defaultCameraChannelRows(saved: CameraSettingsDto?): List<CameraChannelFormRow> {
    val existing = saved?.channels.orEmpty()
    if (existing.isNotEmpty()) {
        return existing.take(MAX_CAMERA_CHANNELS).map { ch ->
            CameraChannelFormRow(
                channel = ch.channel.toString(),
                name = ch.name,
                relays = ch.relays.distinct().sorted(),
            )
        }
    }
    return List(DEFAULT_CAMERA_CHANNEL_ROWS) { CameraChannelFormRow() }
}

internal fun cameraFormStateFrom(saved: CameraSettingsDto?): CameraFormState =
    if (saved == null) {
        CameraFormState()
    } else {
        CameraFormState(
            enabled = saved.enabled,
            serial = saved.serial,
            username = saved.username,
            password = "",
            clockOffset = saved.clockOffset.toString(),
            mode = if (saved.mode == "video") "video" else "snapshots",
            frames = saved.frames,
            framesAfter = saved.framesAfter,
            clipTries = saved.clipTries,
            events = if (saved.events == "all") "all" else "access",
            keepDays = saved.keepDays,
            backfillHours = saved.backfillHours.toString(),
            channels = defaultCameraChannelRows(saved),
        )
    }

internal fun shouldConfirmCameraRetention(previousKeepDays: Int, nextKeepDays: Int): Boolean =
    nextKeepDays > 0 && (previousKeepDays == 0 || nextKeepDays < previousKeepDays)

internal fun buildCameraSettingsPayload(form: CameraFormState): JsonObject {
    val channelsJson = JsonArray(
        form.channels.mapNotNull { row ->
            val trimmedChannel = row.channel.trim()
            if (trimmedChannel.isEmpty()) return@mapNotNull null
            buildJsonObject {
                val parsed = trimmedChannel.toIntOrNull()
                if (parsed != null) {
                    put("channel", JsonPrimitive(parsed))
                } else {
                    put("channel", JsonPrimitive(trimmedChannel))
                }
                put("name", JsonPrimitive(row.name.trim().take(40)))
                put("relays", JsonArray(row.relays.distinct().sorted().map { JsonPrimitive(it) }))
            }
        },
    )
    val clockTrimmed = form.clockOffset.trim()
    val backfillTrimmed = form.backfillHours.trim()
    return buildJsonObject {
        put("enabled", JsonPrimitive(form.enabled))
        put("serial", JsonPrimitive(form.serial.trim()))
        put("username", JsonPrimitive(form.username.trim()))
        if (form.password.isNotEmpty()) {
            put("password", JsonPrimitive(form.password))
        }
        val clockInt = if (clockTrimmed.isEmpty()) 0 else clockTrimmed.toIntOrNull()
        if (clockInt != null) put("clockOffset", JsonPrimitive(clockInt)) else put("clockOffset", JsonPrimitive(clockTrimmed))
        put("mode", JsonPrimitive(form.mode))
        put("frames", JsonPrimitive(form.frames))
        put("framesAfter", JsonPrimitive(form.framesAfter))
        put("clipTries", JsonPrimitive(form.clipTries))
        put("events", JsonPrimitive(form.events))
        val backfillInt = if (backfillTrimmed.isEmpty()) 24 else backfillTrimmed.toIntOrNull()
        if (backfillInt != null) put("backfillHours", JsonPrimitive(backfillInt)) else put("backfillHours", JsonPrimitive(backfillTrimmed))
        put("keepDays", JsonPrimitive(form.keepDays))
        put("channels", channelsJson)
    }
}

private suspend inline fun <T> safeSystemCall(block: () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

private inline fun <T> runCatchingNonFatal(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

private fun gateRoleLabel(role: String): String = when (role) {
    "admin" -> "Admin"
    "editor" -> "Editor"
    "readonly" -> "Read only"
    "resident" -> "Resident"
    else -> role.replaceFirstChar(Char::uppercase)
}

private fun gateRoleTone(role: String): PillTone = when (role) {
    "admin" -> PillTone.Primary
    "editor" -> PillTone.Warning
    "resident" -> PillTone.Success
    else -> PillTone.Neutral
}

private fun parseSystemApiError(raw: String?, code: Int, fallback: String): String {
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
    onMessage: (String) -> Unit = {},
    onDeletedGate: () -> Unit,
    onReloadGate: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf<GateLoginDto?>(null) }
    var loginSyncVersion by remember { mutableIntStateOf(0) }
    var users by remember { mutableStateOf<List<GateUserDto>>(emptyList()) }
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
    var openUsers by remember { mutableStateOf(false) }
    var openPortal by remember { mutableStateOf(false) }
    var openAlerts by remember { mutableStateOf(false) }
    var openKeys by remember { mutableStateOf(false) }
    var openWebhooks by remember { mutableStateOf(false) }
    var openCameras by remember { mutableStateOf(false) }
    var openDanger by remember { mutableStateOf(false) }
    var confirmDeleteGate by remember { mutableStateOf(false) }

    var hasLoadedOnce by remember(gatePhone) { mutableStateOf(false) }

    val pendingRequests = remember(requests) { requests.filter { it.status == "pending" } }
    val openReports = remember(reports) { reports.filter { it.status == "open" } }
    val gateRelays = remember(prefs.tracker) { openableRelayIndices(prefs.tracker) }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    suspend fun refreshPrefs() {
        safeSystemCall { api.getPrefs(gatePhone) }?.let { loaded ->
            prefs = loaded
            prefsSyncVersion++
        }
    }

    suspend fun refreshLogin() {
        safeSystemCall { api.getGateLogin(gatePhone) }?.let { loaded ->
            login = loaded
            loginSyncVersion++
        }
    }

    suspend fun refreshUsers() {
        safeSystemCall { api.getGateUsers(gatePhone).users }?.let { users = it }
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
        runCatching {
            val p = api.getPrefs(gatePhone)
            prefs = p
            prefsSyncVersion++
            if (isAdmin) {
                coroutineScope {
                    val loginDef = async { safeSystemCall { api.getGateLogin(gatePhone) } }
                    val usersDef = async { safeSystemCall { api.getGateUsers(gatePhone).users } ?: emptyList() }
                    val keysDef = async { safeSystemCall { api.getApiKeys(gatePhone).apiKeys } ?: emptyList() }
                    val webhooksDef = async { safeSystemCall { api.getWebhooks(gatePhone).webhooks } ?: emptyList() }
                    val reportsDef = async { safeSystemCall { api.getSuspiciousReports(gatePhone).reports } ?: emptyList() }
                    val requestsDef = async { safeSystemCall { api.getAdminResidentRequests(gatePhone).requests } ?: emptyList() }
                    val camsDef = async { safeSystemCall { api.getCameras(gatePhone).settings } }

                    login = loginDef.await()
                    loginSyncVersion++
                    users = usersDef.await()
                    apiKeys = keysDef.await()
                    webhooks = webhooksDef.await()
                    reports = reportsDef.await()
                    requests = requestsDef.await()
                    cameras = camsDef.await()
                    camerasSyncVersion++
                }
            }
        }
            .onSuccess { hasLoadedOnce = true; loading = false; refreshing = false }
            .onFailure {
                if (it is CancellationException) throw it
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
                            runCatching {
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
                            runCatching {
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
                            runCatching {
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
                // 1. Gate Login
                item(key = "login", contentType = "section_login") {
                    CollapsibleSection(
                        title = "Gate Login (DKS Cloud)",
                        expanded = openLogin,
                        onToggle = { openLogin = !openLogin },
                        helpText = "The DKS Cloud username, password, and 4-digit gate master code used for every pull, send, live relay action, and scheduled transfer. Stored encrypted on your server.",
                    ) {
                        GateLoginSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            login = login,
                            syncVersion = loginSyncVersion,
                            onError = { error = it },
                            onMessage = onMessage,
                            onSaved = { refreshLogin() },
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
                                        if (u.ssoProviders.isNotEmpty()) StatusPill("SSO", tone = PillTone.Primary)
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
                                        runCatching {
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

                        fun savePortalPatch(
                            nextEnabled: Boolean = portalEnabled,
                            nextBuzzEnabled: Boolean = buzzEnabled,
                            nextBuzzRelays: List<Int> = activeBuzzRelays,
                            nextAutoSendReroll: Boolean = autoSendReroll,
                            nextAutoSendVisibility: Boolean = autoSendVisibility,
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
                                        },
                                    )
                                }
                                runCatching {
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
                                            runCatching { api.reviewResidentRequest(gatePhone, req.id, ReviewResidentRequestBody("rejected")) }
                                                .onSuccess { onMessage("Request rejected."); refreshRequests() }
                                                .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                        }
                                    },
                                ) { Text("Reject") }
                                Button(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            runCatching { api.reviewResidentRequest(gatePhone, req.id, ReviewResidentRequestBody("approved", apply = true)) }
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
                                        runCatching { api.resolveSuspiciousReport(gatePhone, rep.id, ResolveReportRequest("Reviewed in app")) }
                                            .onSuccess { onMessage("Report resolved."); refreshReports() }
                                            .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                    }
                                },
                            ) { Text("Mark resolved") }
                        }
                    }
                }

                // 3b. Email & Gate Alerts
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
                                            runCatching { api.testWebhook(gatePhone, w.id) }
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
private fun GateLoginSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    login: GateLoginDto?,
    syncVersion: Int,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onSaved: suspend () -> Unit,
) {
    var dksUser by remember(gatePhone, login?.dksUser, syncVersion) { mutableStateOf(login?.dksUser.orEmpty()) }
    var dksPassword by remember(gatePhone) { mutableStateOf("") }
    var masterCode by remember(gatePhone) { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    OutlinedTextField(
        value = dksUser,
        onValueChange = { dksUser = it },
        label = { Text("DKS user") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    PasswordOutlinedField(
        value = dksPassword,
        onValueChange = { dksPassword = it },
        label = if (login?.dksPasswordSet == true) "DKS password (blank keeps saved)" else "DKS password",
        modifier = Modifier.fillMaxWidth(),
    )
    PasswordOutlinedField(
        value = masterCode,
        onValueChange = { masterCode = it },
        label = "Master code (4 digits, blank keeps saved)",
        digitsOnly = true,
        maxLength = 4,
        showVisibilityToggle = false,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            onError(null)
            scope.launch {
                runCatching {
                    val res = api.updateGateLogin(gatePhone, GateLoginUpdateRequest(dksUser.trim(), dksPassword, masterCode))
                    if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save failed"))
                }
                    .onSuccess {
                        dksPassword = ""
                        masterCode = ""
                        onMessage("Gate login updated.")
                        onSaved()
                    }
                    .onFailure { onError(it.message ?: "Save failed") }
            }
        },
    ) { Text("Save gate login") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditGateUserDialog(
    gatePhone: String,
    api: DoorkingApi,
    user: GateUserDto,
    isSelf: Boolean,
    onUsersUpdated: (List<GateUserDto>) -> Unit,
    onReloadGate: () -> Unit,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedRole by remember(user.username, user.role) { mutableStateOf(user.role) }
    var email by remember(user.username, user.email) { mutableStateOf(user.email) }
    var phone by remember(user.username, user.phone) { mutableStateOf(user.phone) }
    var tempPassword by remember(user.username) { mutableStateOf("") }
    var busy by remember(user.username) { mutableStateOf(false) }
    var dialogError by remember(user.username) { mutableStateOf<String?>(null) }
    var confirmForceReset by remember(user.username) { mutableStateOf(false) }
    var confirmClearMfa by remember(user.username) { mutableStateOf(false) }
    var confirmRemove by remember(user.username) { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val lastSignIn = remember(user.lastSignIn) { formatLocalDate(user.lastSignIn).ifBlank { "Never" } }
    val totalMfa = user.passkeyCount + user.biometricKeyCount
    val roleOptions = remember(user.role, user.portalUnits) {
        if (user.role == "resident" || user.portalUnits.isNotEmpty()) {
            listOf("resident", "readonly", "editor", "admin")
        } else {
            listOf("admin", "editor", "readonly")
        }
    }
    val trimmedEmail = email.trim()
    val trimmedPhone = phone.trim()
    val hasProfileChanges = selectedRole != user.role || trimmedEmail != user.email || trimmedPhone != user.phone

    if (confirmForceReset) {
        val usingTempPassword = tempPassword.isNotBlank()
        AlertDialog(
            onDismissRequest = { confirmForceReset = false },
            title = { Text("Force password reset for ${user.username}?") },
            text = {
                Text(
                    if (usingTempPassword) {
                        "Sets a temporary password for ${user.username}, requires a password change on next sign-in, and revokes active sessions."
                    } else {
                        "Invalidates ${user.username}'s current password, revokes active sessions, and sends a reset email if email is configured."
                    },
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmForceReset = false
                        busy = true
                        dialogError = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.forceGateUserPasswordReset(
                                    phone = gatePhone,
                                    username = user.username,
                                    body = ForcePasswordResetRequest(password = tempPassword.ifBlank { null }),
                                )
                            }
                                .onSuccess { reply ->
                                    tempPassword = ""
                                    if (reply.users.isNotEmpty()) onUsersUpdated(reply.users)
                                    val parts = buildList {
                                        add("Password reset forced for ${user.username}")
                                        if (reply.resetEmailSent) add("reset email sent")
                                        if (reply.sessionsRevoked > 0) add("${reply.sessionsRevoked} session(s) signed out")
                                        reply.warning?.takeIf { it.isNotBlank() }?.let { add(it) }
                                    }
                                    onMessage(parts.joinToString(" · "))
                                }
                                .onFailure { dialogError = ApiClientFactory.parseErrorMessage(it) }
                            busy = false
                        }
                    },
                ) { Text("Force reset") }
            },
            dismissButton = { TextButton(onClick = { confirmForceReset = false }) { Text("Cancel") } },
        )
    }

    if (confirmClearMfa) {
        AlertDialog(
            onDismissRequest = { confirmClearMfa = false },
            title = { Text("Delete MFA for ${user.username}?") },
            text = {
                Text(
                    "Removes ${user.passkeyCount} passkey(s) and ${user.biometricKeyCount} biometric key(s) from ${user.username}'s account.",
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmClearMfa = false
                        busy = true
                        dialogError = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.clearGateUserMfa(gatePhone, user.username)
                            }
                                .onSuccess { reply ->
                                    if (reply.users.isNotEmpty()) onUsersUpdated(reply.users)
                                    onMessage(
                                        "Removed ${reply.passkeysRemoved} passkey(s) and ${reply.biometricKeysRemoved} biometric key(s) for ${user.username}.",
                                    )
                                }
                                .onFailure { dialogError = ApiClientFactory.parseErrorMessage(it) }
                            busy = false
                        }
                    },
                ) { Text("Delete MFA") }
            },
            dismissButton = { TextButton(onClick = { confirmClearMfa = false }) { Text("Cancel") } },
        )
    }

    if (confirmRemove) {
        val isResidentUser = user.role == "resident" || user.portalUnits.isNotEmpty()
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${user.username}?") },
            text = {
                Text(
                    if (isResidentUser) {
                        "Deactivates portal access for ${user.username} and removes their portal user account. Their resident directory entry and gate access credentials are not deleted."
                    } else {
                        "Revokes ${user.username}'s access to this gate immediately."
                    },
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmRemove = false
                        busy = true
                        dialogError = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.removeGateUser(gatePhone, user.username)
                            }
                                .onSuccess { reply ->
                                    onUsersUpdated(reply.users)
                                    onReloadGate()
                                    val msg = when {
                                        reply.portalDeactivated && reply.userDeleted ->
                                            "Removed ${user.username} and deactivated portal access."
                                        reply.portalDeactivated ->
                                            "Deactivated portal access for ${user.username}."
                                        else ->
                                            "Removed ${user.username}."
                                    }
                                    onMessage(msg)
                                    onDismiss()
                                }
                                .onFailure { dialogError = ApiClientFactory.parseErrorMessage(it) }
                            busy = false
                        }
                    },
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(user.username, style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "Last sign-in: $lastSignIn",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusPill(gateRoleLabel(user.role), tone = gateRoleTone(user.role))
                    if (user.invited) StatusPill("Invited", tone = PillTone.Warning)
                    if (user.ssoProviders.isNotEmpty()) {
                        StatusPill("SSO: ${user.ssoProviders.joinToString(", ")}", tone = PillTone.Primary)
                    }
                    if (totalMfa > 0) StatusPill("$totalMfa MFA", tone = PillTone.Success)
                    user.portalUnits.forEach { code ->
                        StatusPill("Unit $code", tone = PillTone.Neutral)
                    }
                }

                if (dialogError != null) {
                    ErrorBanner(dialogError!!)
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Role", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        roleOptions.forEach { role ->
                            FilterChip(
                                selected = selectedRole == role,
                                enabled = !busy,
                                onClick = { selectedRole = role },
                                label = { Text(gateRoleLabel(role)) },
                            )
                        }
                    }
                    if (user.portalUnits.isNotEmpty()) {
                        Text(
                            text = "Changing this user's role keeps their Resident Portal unit binding intact.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    enabled = !busy,
                    label = { Text("Email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        autoCorrectEnabled = false,
                    ),
                    supportingText = if (user.pendingEmail.isNotBlank() && user.pendingEmail != user.email) {
                        { Text("Pending verification: ${user.pendingEmail}") }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    enabled = !busy,
                    label = { Text("Phone number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    enabled = !busy && hasProfileChanges,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        busy = true
                        dialogError = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.updateGateUser(
                                    phone = gatePhone,
                                    username = user.username,
                                    body = UpdateGateUserRequest(
                                        role = selectedRole.takeIf { it != user.role },
                                        email = trimmedEmail.takeIf { it != user.email },
                                        phone = trimmedPhone.takeIf { it != user.phone },
                                    ),
                                )
                            }
                                .onSuccess { reply ->
                                    if (reply.users.isNotEmpty()) onUsersUpdated(reply.users)
                                    onReloadGate()
                                    val msg = reply.warning?.takeIf { it.isNotBlank() }
                                        ?.let { "Updated ${user.username}. $it" }
                                        ?: "Updated ${user.username}."
                                    onMessage(msg)
                                }
                                .onFailure { dialogError = ApiClientFactory.parseErrorMessage(it) }
                            busy = false
                        }
                    },
                ) { Text("Save changes") }

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Force password reset", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Leave blank to email a reset link and require a new password on next sign-in, or enter a temporary password to set immediately.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PasswordOutlinedField(
                        value = tempPassword,
                        onValueChange = { tempPassword = it },
                        label = "Temporary password (optional)",
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        enabled = !busy,
                        onClick = { confirmForceReset = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Force password reset") }
                }

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Multi-factor authentication", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Passkeys: ${user.passkeyCount} · Biometric keys: ${user.biometricKeyCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        enabled = !busy && totalMfa > 0,
                        onClick = { confirmClearMfa = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (totalMfa > 0) "Delete MFA ($totalMfa)" else "Delete MFA")
                    }
                    if (user.invited) {
                        FilledTonalButton(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                busy = true
                                dialogError = null
                                scope.launch {
                                    runCatchingNonFatal {
                                        api.resendGateUserInvite(gatePhone, user.username)
                                    }
                                        .onSuccess { reply ->
                                            if (reply.users.isNotEmpty()) onUsersUpdated(reply.users)
                                            onMessage("Invite email resent to ${user.username}.")
                                        }
                                        .onFailure { dialogError = ApiClientFactory.parseErrorMessage(it) }
                                    busy = false
                                }
                            },
                        ) { Text("Resend invite email") }
                    }
                }

                if (!isSelf) {
                    HorizontalDivider()
                    Button(
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        onClick = { confirmRemove = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Remove user") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GateUserShareForm(
    gatePhone: String,
    api: DoorkingApi,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onUsersUpdated: (List<GateUserDto>) -> Unit,
    onShared: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    var mode by remember(gatePhone) { mutableIntStateOf(0) } // 0 = Share existing, 1 = Create new user
    var shareUser by remember(gatePhone) { mutableStateOf("") }
    var shareRole by remember(gatePhone) { mutableStateOf("readonly") }

    var newUsername by remember(gatePhone) { mutableStateOf("") }
    var newEmail by remember(gatePhone) { mutableStateOf("") }
    var newTempPassword by remember(gatePhone) { mutableStateOf("") }
    var newRole by remember(gatePhone) { mutableStateOf("readonly") }
    var busy by remember(gatePhone) { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val modeOptions = listOf("Share existing", "Create new user")
    val createRoles = listOf("admin", "editor", "readonly")

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth(),
            space = 2.dp,
        ) {
            modeOptions.forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = mode == idx,
                    onClick = { mode = idx },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = modeOptions.size),
                    border = NO_SEGMENT_BORDER,
                    colors = SegmentedButtonDefaults.colors(
                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        activeBorderColor = Color.Transparent,
                        inactiveBorderColor = Color.Transparent,
                    ),
                    label = { Text(label, maxLines = 1) },
                )
            }
        }

        if (mode == 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = shareUser,
                    onValueChange = { shareUser = it },
                    enabled = !busy,
                    label = { Text("Username or email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = !busy && shareUser.isNotBlank(),
                    onClick = {
                        busy = true
                        onError(null)
                        scope.launch {
                            runCatchingNonFatal {
                                val res = api.shareGate(gatePhone, ShareGateRequest(shareUser.trim(), shareRole))
                                if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Share failed"))
                            }
                                .onSuccess {
                                    shareUser = ""
                                    onMessage("Gate shared.")
                                    onShared()
                                }
                                .onFailure { onError(it.message ?: "Share failed") }
                            busy = false
                        }
                    },
                ) { Text("Share") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                createRoles.forEach { r ->
                    FilterChip(
                        selected = shareRole == r,
                        enabled = !busy,
                        onClick = { shareRole = r },
                        label = { Text(gateRoleLabel(r)) },
                    )
                }
            }
        } else {
            OutlinedTextField(
                value = newUsername,
                onValueChange = { newUsername = it },
                enabled = !busy,
                label = { Text("Username") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = newEmail,
                onValueChange = { newEmail = it },
                enabled = !busy,
                label = { Text("Email") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                supportingText = { Text("With an email and no temporary password, an invitation link is emailed.") },
                modifier = Modifier.fillMaxWidth(),
            )
            PasswordOutlinedField(
                value = newTempPassword,
                onValueChange = { newTempPassword = it },
                enabled = !busy,
                label = "Temporary password (optional)",
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                createRoles.forEach { r ->
                    FilterChip(
                        selected = newRole == r,
                        enabled = !busy,
                        onClick = { newRole = r },
                        label = { Text(gateRoleLabel(r)) },
                    )
                }
            }
            Button(
                enabled = !busy && newUsername.isNotBlank() && (newEmail.isNotBlank() || newTempPassword.isNotBlank()),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val createdUsername = newUsername.trim()
                    busy = true
                    onError(null)
                    scope.launch {
                        runCatchingNonFatal {
                            api.createGateUser(
                                gatePhone,
                                CreateGateUserRequest(
                                    username = createdUsername,
                                    role = newRole,
                                    email = newEmail.trim().ifBlank { null },
                                    password = newTempPassword.ifBlank { null },
                                ),
                            )
                        }
                            .onSuccess { reply ->
                                newUsername = ""
                                newEmail = ""
                                newTempPassword = ""
                                if (reply.users.isNotEmpty()) {
                                    onUsersUpdated(reply.users)
                                } else {
                                    onShared()
                                }
                                onMessage(
                                    if (reply.invited) {
                                        "Invited $createdUsername."
                                    } else {
                                        "Created user $createdUsername."
                                    },
                                )
                            }
                            .onFailure { onError(ApiClientFactory.parseErrorMessage(it)) }
                        busy = false
                    }
                },
            ) {
                Text(if (busy) "Creating…" else "Create user")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApiKeyCreateForm(
    gatePhone: String,
    api: DoorkingApi,
    onCreatedKeyChange: (Pair<String, String>?) -> Unit,
    onError: (String?) -> Unit,
    onCreated: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    var keyName by remember(gatePhone) { mutableStateOf("") }
    var keyRole by remember(gatePhone) { mutableStateOf("readonly") }
    var keyScopePreset by remember(gatePhone) { mutableStateOf("full") }
    val scope = rememberCoroutineScope()

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = keyName,
                onValueChange = { keyName = it.take(40) },
                label = { Text("New key name") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = keyName.isNotBlank(),
                onClick = {
                    scope.launch {
                        runCatching {
                            val selectedScopes = when (keyScopePreset) {
                                "mcpRead" -> MCP_READ_SCOPES
                                "mcpStaging" -> MCP_STAGING_SCOPES
                                else -> null
                            }
                            val res = api.createApiKey(gatePhone, CreateApiKeyRequest(keyName.trim(), keyRole, 0, selectedScopes))
                            if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Create failed"))
                            res.body()!!
                        }
                            .onSuccess { created ->
                                onCreatedKeyChange(created.apiKey.name to created.key)
                                keyName = ""
                                keyScopePreset = "full"
                                onCreated()
                            }
                            .onFailure { onError(it.message ?: "Create failed") }
                    }
                },
            ) { Text("Create") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GATE_ROLE_OPTIONS.forEach { r ->
                FilterChip(selected = keyRole == r, onClick = { keyRole = r }, label = { Text(r.replaceFirstChar(Char::uppercase)) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            API_KEY_SCOPE_PRESETS.forEach { (presetKey, label) ->
                FilterChip(
                    selected = keyScopePreset == presetKey,
                    onClick = {
                        keyScopePreset = presetKey
                        if (presetKey == "mcpStaging" && keyRole == "readonly") keyRole = "editor"
                    },
                    label = { Text(label) },
                )
            }
        }
    }
}

@Composable
private fun WebhookAddForm(
    gatePhone: String,
    api: DoorkingApi,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onAdded: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    var whName by remember(gatePhone) { mutableStateOf("") }
    var whUrl by remember(gatePhone) { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = whName,
            onValueChange = { whName = it },
            label = { Text("Webhook name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = whUrl,
            onValueChange = { whUrl = it },
            label = { Text("HTTPS URL") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = whName.isNotBlank() && whUrl.startsWith("https://"),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    runCatching {
                        val res = api.createWebhook(gatePhone, CreateWebhookRequest(whName.trim(), whUrl.trim(), DEFAULT_WEBHOOK_EVENTS))
                        if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Add webhook failed"))
                    }
                        .onSuccess {
                            whName = ""
                            whUrl = ""
                            onMessage("Webhook added.")
                            onAdded()
                        }
                        .onFailure { onError(it.message ?: "Add failed") }
                }
            },
        ) { Text("Add webhook") }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CameraSettingsSection(
    gatePhone: String,
    api: DoorkingApi,
    cameraTestApi: DoorkingApi,
    cameras: CameraSettingsDto?,
    syncVersion: Int,
    gateRelays: List<Int>,
    relayLabels: Map<String, String>,
    onMessage: (String) -> Unit,
    onCamerasChanged: suspend () -> Unit,
) {
    var form by remember(gatePhone, cameras, syncVersion) { mutableStateOf(cameraFormStateFrom(cameras)) }
    var saving by remember(gatePhone) { mutableStateOf(false) }
    var testing by remember(gatePhone) { mutableStateOf(false) }
    var deleting by remember(gatePhone) { mutableStateOf(false) }
    var statusMessage by remember(gatePhone) { mutableStateOf<String?>(null) }
    var errorMessage by remember(gatePhone) { mutableStateOf<String?>(null) }
    var testResults by remember(gatePhone) { mutableStateOf<List<CameraTestChannelDto>?>(null) }
    var confirmRetention by remember(gatePhone) { mutableStateOf(false) }
    var confirmDeleteCamera by remember(gatePhone) { mutableStateOf(false) }
    var confirmDeleteSnapshots by remember(gatePhone) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val hasSavedSettings = cameras != null
    val busy = saving || testing || deleting
    val isVideo = form.mode == "video"

    fun performSave() {
        errorMessage = null
        statusMessage = null
        saving = true
        val payload = buildCameraSettingsPayload(form)
        scope.launch {
            runCatching {
                val res = api.saveCameras(gatePhone, payload)
                if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save failed"))
            }
                .onSuccess {
                    saving = false
                    form = form.copy(password = "")
                    statusMessage = "Saved. Use Test cameras to verify the login and channels."
                    onMessage("Camera settings saved.")
                    onCamerasChanged()
                }
                .onFailure {
                    saving = false
                    errorMessage = it.message ?: "Save failed"
                }
        }
    }

    if (confirmRetention) {
        val keep = form.keepDays
        AlertDialog(
            onDismissRequest = { confirmRetention = false },
            title = { Text("Keep pictures for $keep days?") },
            text = { Text("Pictures and videos older than $keep days are deleted now, and each day from then on. This cannot be undone.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    onClick = {
                        confirmRetention = false
                        performSave()
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { confirmRetention = false }) { Text("Cancel") } },
        )
    }

    if (confirmDeleteCamera) {
        AlertDialog(
            onDismissRequest = { confirmDeleteCamera = false },
            title = { Text("Remove camera settings?") },
            text = { Text("Removes the recorder credentials and channel settings for this gate. Saved snapshots are kept.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    onClick = {
                        confirmDeleteCamera = false
                        errorMessage = null
                        statusMessage = null
                        deleting = true
                        scope.launch {
                            runCatching {
                                val res = api.deleteCameras(gatePhone)
                                if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Remove failed"))
                            }
                                .onSuccess {
                                    deleting = false
                                    testResults = null
                                    statusMessage = "Camera settings removed."
                                    onMessage("Camera settings removed.")
                                    onCamerasChanged()
                                }
                                .onFailure {
                                    deleting = false
                                    errorMessage = it.message ?: "Remove failed"
                                }
                        }
                    },
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteCamera = false }) { Text("Cancel") } },
        )
    }

    if (confirmDeleteSnapshots) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSnapshots = false },
            title = { Text("Delete all saved snapshots?") },
            text = { Text("Permanently deletes every saved picture and video for this gate. This cannot be undone. Transactions still in the backfill window get new pictures on the next snapshot run.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    onClick = {
                        confirmDeleteSnapshots = false
                        errorMessage = null
                        statusMessage = null
                        deleting = true
                        scope.launch {
                            runCatching {
                                val res = api.deleteAllSnapshots(gatePhone)
                                if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Delete failed"))
                                res.body()
                            }
                                .onSuccess { reply ->
                                    deleting = false
                                    testResults = null
                                    val files = reply?.files ?: 0
                                    val minutes = reply?.minutes ?: 0
                                    val summary = "Deleted $files file(s) across $minutes minute(s)."
                                    statusMessage = summary
                                    onMessage(summary)
                                    onCamerasChanged()
                                }
                                .onFailure {
                                    deleting = false
                                    errorMessage = it.message ?: "Delete failed"
                                }
                        }
                    },
                ) { Text("Delete all") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteSnapshots = false }) { Text("Cancel") } },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Save snapshots after transaction pulls",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = form.enabled,
            onCheckedChange = { form = form.copy(enabled = it) },
        )
    }

    OutlinedTextField(
        value = form.serial,
        onValueChange = { form = form.copy(serial = it.take(32)) },
        label = { Text("Recorder serial") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        value = form.username,
        onValueChange = { form = form.copy(username = it.take(64)) },
        label = { Text("Recorder username") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )

    PasswordOutlinedField(
        value = form.password,
        onValueChange = { form = form.copy(password = it) },
        label = if (hasSavedSettings) "Recorder password (blank keeps saved)" else "Recorder password",
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        value = form.clockOffset,
        onValueChange = { raw ->
            val filtered = raw.filterIndexed { idx, ch -> ch.isDigit() || (ch == '-' && idx == 0) }.take(6)
            form = form.copy(clockOffset = filtered)
        },
        label = { Text("Clock offset (seconds)") },
        supportingText = { Text("Added to the gate's transaction time to match the recorder's clock.") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Capture mode", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth(),
            space = 2.dp,
        ) {
            CAMERA_MODE_OPTIONS.forEachIndexed { idx, (modeValue, label) ->
                SegmentedButton(
                    selected = form.mode == modeValue,
                    onClick = { form = form.copy(mode = modeValue) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = CAMERA_MODE_OPTIONS.size),
                    border = NO_SEGMENT_BORDER,
                    colors = SegmentedButtonDefaults.colors(
                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        activeBorderColor = Color.Transparent,
                        inactiveBorderColor = Color.Transparent,
                    ),
                    label = { Text(label, maxLines = 1) },
                )
            }
        }
    }

    if (!isVideo) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Frames per transaction", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CAMERA_FRAME_OPTIONS.forEach { count ->
                    FilterChip(
                        selected = form.frames == count,
                        onClick = { form = form.copy(frames = count) },
                        label = { Text(count.toString()) },
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Frames after the minute", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CAMERA_FRAMES_AFTER_OPTIONS.forEach { count ->
                    FilterChip(
                        selected = form.framesAfter == count,
                        onClick = { form = form.copy(framesAfter = count) },
                        label = { Text(count.toString()) },
                    )
                }
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Video tries", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CAMERA_CLIP_TRIES_OPTIONS.forEach { tries ->
                    FilterChip(
                        selected = form.clipTries == tries,
                        onClick = { form = form.copy(clipTries = tries) },
                        label = { Text(tries.toString()) },
                    )
                }
            }
            Text(
                text = "Saves 2-minute clips at full recorder quality from the start of each matching minute.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Transactions to capture", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CAMERA_EVENT_OPTIONS.forEach { (eventValue, label) ->
                FilterChip(
                    selected = form.events == eventValue,
                    onClick = { form = form.copy(events = eventValue) },
                    label = { Text(label) },
                )
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Keep snapshots", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CAMERA_KEEP_DAYS_OPTIONS.forEach { (days, label) ->
                FilterChip(
                    selected = form.keepDays == days,
                    onClick = { form = form.copy(keepDays = days) },
                    label = { Text(label) },
                )
            }
        }
    }

    OutlinedTextField(
        value = form.backfillHours,
        onValueChange = { raw ->
            form = form.copy(backfillHours = raw.filter(Char::isDigit).take(3))
        },
        label = { Text("Backfill window (hours)") },
        supportingText = { Text("0–720 hours to look back when pulling transactions.") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Channels (${form.channels.size}/$MAX_CAMERA_CHANNELS)",
            style = MaterialTheme.typography.titleSmall,
        )
        form.channels.forEachIndexed { idx, row ->
            val canRemove = form.channels.size > 1
            BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = row.channel,
                        onValueChange = { raw ->
                            val updated = form.channels.toMutableList()
                            updated[idx] = row.copy(channel = raw.filter(Char::isDigit).take(2))
                            form = form.copy(channels = updated)
                        },
                        label = { Text("Ch #") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(80.dp),
                    )
                    OutlinedTextField(
                        value = row.name,
                        onValueChange = { raw ->
                            val updated = form.channels.toMutableList()
                            updated[idx] = row.copy(name = raw.take(40))
                            form = form.copy(channels = updated)
                        },
                        label = { Text("Camera name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        enabled = canRemove,
                        onClick = {
                            val updated = form.channels.toMutableList()
                            updated.removeAt(idx)
                            form = form.copy(channels = updated)
                        },
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "Remove channel row ${idx + 1}",
                            tint = if (canRemove) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                            },
                        )
                    }
                }
                if (gateRelays.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = row.relays.isEmpty(),
                            onClick = {
                                val updated = form.channels.toMutableList()
                                updated[idx] = row.copy(relays = emptyList())
                                form = form.copy(channels = updated)
                            },
                            label = { Text("All relays") },
                        )
                        gateRelays.forEach { relay ->
                            val selected = relay in row.relays
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val nextRelays = if (selected) {
                                        row.relays.filterNot { it == relay }
                                    } else {
                                        (row.relays + relay).distinct().sorted()
                                    }
                                    val updated = form.channels.toMutableList()
                                    updated[idx] = row.copy(relays = nextRelays)
                                    form = form.copy(channels = updated)
                                },
                                label = { Text(relayDisplayName(relayLabels, relay)) },
                            )
                        }
                    }
                }
            }
        }
        if (form.channels.size < MAX_CAMERA_CHANNELS) {
            OutlinedButton(
                onClick = {
                    form = form.copy(channels = form.channels + CameraChannelFormRow())
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Add channel")
            }
        }
    }

    Button(
        onClick = {
            if (shouldConfirmCameraRetention(cameras?.keepDays ?: 0, form.keepDays)) {
                confirmRetention = true
            } else {
                performSave()
            }
        },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (saving) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Saving…")
        } else {
            Text("Save camera settings")
        }
    }

    FilledTonalButton(
        onClick = {
            errorMessage = null
            testResults = null
            statusMessage = "Connecting to the recorder… (up to a minute)"
            testing = true
            scope.launch {
                runCatching {
                    val res = cameraTestApi.testCameras(gatePhone)
                    if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Test failed"))
                    res.body()?.channels.orEmpty()
                }
                    .onSuccess { results ->
                        testing = false
                        testResults = results
                        val okCount = results.count { !it.file.isNullOrBlank() }
                        statusMessage = "Live pictures from $okCount of ${results.size} channel(s)."
                    }
                    .onFailure {
                        testing = false
                        statusMessage = null
                        errorMessage = "Test failed: ${it.message ?: "Unable to connect"}"
                    }
            }
        },
        enabled = hasSavedSettings && !busy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (testing) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Testing cameras…")
        } else {
            Text("Test cameras")
        }
    }

    OutlinedButton(
        onClick = { confirmDeleteCamera = true },
        enabled = hasSavedSettings && !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Remove camera settings")
    }

    OutlinedButton(
        onClick = { confirmDeleteSnapshots = true },
        enabled = hasSavedSettings && !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Delete all snapshots")
    }

    statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
        Text(
            text = msg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
        ErrorBanner(err)
    }

    testResults?.takeIf { it.isNotEmpty() }?.let { results ->
        BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Text("Test results", style = MaterialTheme.typography.titleSmall)
            results.forEach { ch ->
                val ok = !ch.file.isNullOrBlank()
                val label = ch.name.ifBlank { "Channel ${ch.channel}" }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        text = if (ok) "Ch ${ch.channel} OK" else "Ch ${ch.channel} Error",
                        tone = if (ok) PillTone.Success else PillTone.Error,
                    )
                    Text(
                        text = if (ok) "$label (${ch.file})" else "$label: ${ch.error?.ifBlank { "Failed" } ?: "Failed"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun GateAlertsSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    alerts: GateAlertSettings?,
    syncVersion: Int,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onPrefsUpdated: (GatePrefsDto) -> Unit,
    onSaved: suspend () -> Unit,
) {
    val current = alerts ?: GateAlertSettings()
    var repeatedEnabled by remember(gatePhone, syncVersion) { mutableStateOf(current.repeatedDenied.enabled) }
    var thresholdText by remember(gatePhone, syncVersion) { mutableStateOf(current.repeatedDenied.threshold.toString()) }
    var windowText by remember(gatePhone, syncVersion) { mutableStateOf(current.repeatedDenied.windowMinutes.toString()) }
    var saving by remember { mutableStateOf(false) }

    // null = closed, -1 = add new, >= 0 = edit existing index
    var recipientDialogIndex by remember(gatePhone) { mutableStateOf<Int?>(null) }
    var deleteRecipientIndex by remember(gatePhone) { mutableStateOf<Int?>(null) }

    var testCategory by remember(gatePhone) { mutableStateOf(ALERT_CATEGORY_META.first().key) }
    var testCategoryExpanded by remember { mutableStateOf(false) }
    var sendingTest by remember { mutableStateOf(false) }
    var testFeedback by remember(gatePhone) { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    val recipients = current.extraRecipients

    val parsedThreshold = thresholdText.trim().toIntOrNull()
    val parsedWindow = windowText.trim().toIntOrNull()
    val thresholdValid = parsedThreshold != null && parsedThreshold in 2..20
    val windowValid = parsedWindow != null && parsedWindow in 1..120

    fun saveAlerts(nextAlerts: GateAlertSettings, successMessage: String) {
        saving = true
        onError(null)
        scope.launch {
            runCatchingNonFatal {
                val encoded = ApiClientFactory.json.encodeToJsonElement(GateAlertSettings.serializer(), nextAlerts)
                val body = buildJsonObject { put("alerts", encoded) }
                val res = api.updatePrefs(gatePhone, body)
                if (!res.isSuccessful) {
                    error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save failed"))
                }
                res.body()
            }
                .onSuccess { updated ->
                    saving = false
                    if (updated != null) {
                        onPrefsUpdated(updated)
                    } else {
                        onSaved()
                    }
                    onMessage(successMessage)
                }
                .onFailure { err ->
                    saving = false
                    onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                }
        }
    }

    if (recipientDialogIndex != null) {
        val editingIdx = recipientDialogIndex!!
        val existing = recipients.getOrNull(editingIdx)
        AlertRecipientDialog(
            initial = existing,
            existingEmails = recipients
                .filterIndexed { idx, _ -> idx != editingIdx }
                .map { it.email.lowercase() }
                .toSet(),
            saving = saving,
            onDismiss = { if (!saving) recipientDialogIndex = null },
            onSave = { savedRecipient ->
                val nextRecipients = recipients.toMutableList().apply {
                    if (editingIdx in indices) {
                        set(editingIdx, savedRecipient)
                    } else {
                        add(savedRecipient)
                    }
                }
                recipientDialogIndex = null
                saveAlerts(
                    nextAlerts = current.copy(extraRecipients = nextRecipients),
                    successMessage = if (existing == null) "Recipient added." else "Recipient updated.",
                )
            },
        )
    }

    if (deleteRecipientIndex != null) {
        val idx = deleteRecipientIndex!!
        val target = recipients.getOrNull(idx)
        if (target == null) {
            deleteRecipientIndex = null
        } else {
            AlertDialog(
                onDismissRequest = { deleteRecipientIndex = null },
                title = { Text("Remove recipient?") },
                text = { Text("Stop sending gate alert emails to ${target.email}?") },
                confirmButton = {
                    Button(
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        onClick = {
                            deleteRecipientIndex = null
                            val nextRecipients = recipients.filterIndexed { i, _ -> i != idx }
                            saveAlerts(
                                nextAlerts = current.copy(extraRecipients = nextRecipients),
                                successMessage = "Removed ${target.email}.",
                            )
                        },
                    ) { Text("Remove") }
                },
                dismissButton = {
                    TextButton(onClick = { deleteRecipientIndex = null }) { Text("Cancel") }
                },
            )
        }
    }

    // Repeated Denied Entry Codes
    Text("Repeated Denied Entry Codes", style = MaterialTheme.typography.titleSmall)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Enable alert rule", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "Alert when denied keypad entry codes reach the threshold within the time window.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = repeatedEnabled,
            enabled = !saving,
            onCheckedChange = { repeatedEnabled = it },
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = thresholdText,
            onValueChange = { raw -> thresholdText = raw.filter(Char::isDigit).take(2) },
            label = { Text("Threshold (2–20)") },
            singleLine = true,
            enabled = !saving,
            isError = !thresholdValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = windowText,
            onValueChange = { raw -> windowText = raw.filter(Char::isDigit).take(3) },
            label = { Text("Window min (1–120)") },
            singleLine = true,
            enabled = !saving,
            isError = !windowValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
    }
    Button(
        enabled = !saving && thresholdValid && windowValid,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val threshold = parsedThreshold ?: return@Button
            val window = parsedWindow ?: return@Button
            saveAlerts(
                nextAlerts = current.copy(
                    repeatedDenied = RepeatedDeniedRule(
                        enabled = repeatedEnabled,
                        threshold = threshold,
                        windowMinutes = window,
                    ),
                ),
                successMessage = "Repeated denied alert rule saved.",
            )
        },
    ) { Text(if (saving) "Saving…" else "Save rule") }

    // Extra Email Recipients
    HorizontalDivider()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Extra Email Recipients (${recipients.size}/$MAX_ALERT_RECIPIENTS)",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        FilledTonalButton(
            enabled = !saving && recipients.size < MAX_ALERT_RECIPIENTS,
            onClick = { recipientDialogIndex = -1 },
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Add recipient")
        }
    }
    if (recipients.isEmpty()) {
        Text(
            text = "No extra email recipients configured. Add up to $MAX_ALERT_RECIPIENTS addresses (such as property managers or board members).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            recipients.forEachIndexed { index, rec ->
                val categorySummary = remember(rec.categories) {
                    when {
                        rec.categories.isEmpty() || rec.categories.size >= ALERT_CATEGORY_META.size ->
                            "All alert categories"
                        else -> rec.categories.joinToString(" · ") { key ->
                            ALERT_CATEGORY_LABEL_MAP[key] ?: key
                        }
                    }
                }
                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = rec.label?.takeIf { it.isNotBlank() } ?: rec.email,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            if (!rec.label.isNullOrBlank()) {
                                Text(
                                    text = rec.email,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = categorySummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            enabled = !saving,
                            onClick = { recipientDialogIndex = index },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "Edit ${rec.email}",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(
                            enabled = !saving,
                            onClick = { deleteRecipientIndex = index },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "Remove ${rec.email}",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }

    // Send Test Alert
    HorizontalDivider()
    Text("Test Gate Alert", style = MaterialTheme.typography.titleSmall)
    ExposedDropdownMenuBox(
        expanded = testCategoryExpanded,
        onExpandedChange = { if (!sendingTest) testCategoryExpanded = !testCategoryExpanded },
    ) {
        OutlinedTextField(
            value = ALERT_CATEGORY_LABEL_MAP[testCategory] ?: testCategory,
            onValueChange = {},
            readOnly = true,
            enabled = !sendingTest,
            singleLine = true,
            label = { Text("Alert category") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = testCategoryExpanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !sendingTest),
        )
        ExposedDropdownMenu(
            expanded = testCategoryExpanded,
            onDismissRequest = { testCategoryExpanded = false },
        ) {
            ALERT_CATEGORY_META.forEach { meta ->
                DropdownMenuItem(
                    text = { Text(meta.label) },
                    onClick = {
                        testCategory = meta.key
                        testCategoryExpanded = false
                    },
                )
            }
        }
    }
    OutlinedButton(
        enabled = !sendingTest && !saving,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            sendingTest = true
            testFeedback = null
            onError(null)
            scope.launch {
                runCatchingNonFatal {
                    api.sendTestGateAlert(gatePhone, TestAlertRequest(category = testCategory))
                }
                    .onSuccess { reply ->
                        sendingTest = false
                        val summary = "Test alert sent (${reply.emailed} emailed, ${reply.pushed} pushed)"
                        testFeedback = summary
                        onMessage(summary)
                    }
                    .onFailure { err ->
                        sendingTest = false
                        onError(ApiClientFactory.parseErrorMessage(err))
                    }
            }
        },
    ) {
        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(if (sendingTest) "Sending test alert…" else "Send test alert")
    }
    if (!testFeedback.isNullOrBlank()) {
        StatusPill(text = testFeedback!!, tone = PillTone.Success)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlertRecipientDialog(
    initial: AlertExtraRecipient?,
    existingEmails: Set<String>,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (AlertExtraRecipient) -> Unit,
) {
    val allCategoryKeys = remember { ALERT_CATEGORY_META.map { it.key } }
    var email by remember(initial) { mutableStateOf(initial?.email.orEmpty()) }
    var label by remember(initial) { mutableStateOf(initial?.label.orEmpty()) }
    var selectedCategories by remember(initial) {
        mutableStateOf(
            if (initial == null || initial.categories.isEmpty()) {
                allCategoryKeys.toSet()
            } else {
                initial.categories.toSet()
            },
        )
    }

    val trimmedEmail = email.trim()
    val emailValid = ALERT_EMAIL_REGEX.matches(trimmedEmail)
    val isDuplicate = trimmedEmail.lowercase() in existingEmails
    val canSave = !saving && emailValid && !isDuplicate && selectedCategories.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add email recipient" else "Edit email recipient") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email address") },
                    placeholder = { Text("manager@example.com") },
                    singleLine = true,
                    isError = trimmedEmail.isNotEmpty() && (!emailValid || isDuplicate),
                    supportingText = when {
                        isDuplicate -> ({ Text("This email is already in the list.") })
                        trimmedEmail.isNotEmpty() && !emailValid -> ({ Text("Enter a valid email address.") })
                        else -> null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(60) },
                    label = { Text("Label (optional)") },
                    placeholder = { Text("Property manager") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Alert categories", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ALERT_CATEGORY_META.forEach { meta ->
                        val selected = meta.key in selectedCategories
                        FilterChip(
                            selected = selected,
                            onClick = {
                                selectedCategories = if (selected) {
                                    selectedCategories - meta.key
                                } else {
                                    selectedCategories + meta.key
                                }
                            },
                            label = { Text(meta.label) },
                        )
                    }
                }
                if (selectedCategories.isEmpty()) {
                    Text(
                        text = "Select at least one alert category.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    val orderedCategories = allCategoryKeys.filter { it in selectedCategories }
                    onSave(
                        AlertExtraRecipient(
                            email = trimmedEmail,
                            label = label.trim().ifBlank { null },
                            categories = orderedCategories,
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
        },
    )
}
