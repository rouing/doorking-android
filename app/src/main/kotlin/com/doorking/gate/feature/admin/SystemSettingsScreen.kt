package com.doorking.gate.feature.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.Image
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
import com.doorking.gate.core.network.GateSsoApplyAllRequest
import com.doorking.gate.core.network.GateSsoListReply
import com.doorking.gate.core.network.GateSsoProviderDto
import com.doorking.gate.core.network.GateSsoRoleMapDto
import com.doorking.gate.core.network.GateSsoTestReply
import com.doorking.gate.core.network.GateSsoWriteRequest
import com.doorking.gate.core.network.GateUserDto
import com.doorking.gate.core.network.LogoSettingsRequest
import com.doorking.gate.core.network.LogoUploadRequest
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
import com.doorking.gate.core.ui.components.GateBrandTitle
import com.doorking.gate.core.ui.components.HelpIconButton
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.ByteArrayOutputStream
import java.net.URI
import kotlin.math.roundToInt

private val NO_SEGMENT_BORDER = BorderStroke(0.dp, Color.Transparent)
private val GATE_ROLE_OPTIONS = listOf("readonly", "editor", "admin")
private val USER_SSO_MODE_OPTIONS = listOf("off" to "Off", "optional" to "Optional", "required" to "Required")
private val SSO_ROLE_OPTIONS = listOf("readonly" to "Read only", "editor" to "Editor", "admin" to "Admin")

internal enum class GateSsoPreset(
    val label: String,
    val defaultName: String,
    val defaultIssuer: String,
    val defaultGroupClaim: String,
) {
    GOOGLE(
        label = "Google Workspace",
        defaultName = "Google Workspace",
        defaultIssuer = "https://accounts.google.com",
        defaultGroupClaim = "",
    ),
    ENTRA(
        label = "Microsoft Entra ID",
        defaultName = "Microsoft Entra ID",
        defaultIssuer = "https://login.microsoftonline.com/<tenant-id>/v2.0",
        defaultGroupClaim = "groups",
    ),
    OKTA(
        label = "Okta",
        defaultName = "Okta",
        defaultIssuer = "https://<your-domain>.okta.com/oauth2/default",
        defaultGroupClaim = "groups",
    ),
    CUSTOM(
        label = "Custom OIDC",
        defaultName = "",
        defaultIssuer = "",
        defaultGroupClaim = "groups",
    ),
}

internal data class SsoRoleMapRow(
    val group: String = "",
    val role: String = "readonly",
)

internal fun inferGateSsoPreset(issuer: String): GateSsoPreset {
    val host = extractIssuerHost(issuer).lowercase()
    return when {
        host == "accounts.google.com" -> GateSsoPreset.GOOGLE
        host == "login.microsoftonline.com" -> GateSsoPreset.ENTRA
        host.endsWith(".okta.com") || host.endsWith(".oktapreview.com") || host.endsWith(".okta-emea.com") -> GateSsoPreset.OKTA
        else -> GateSsoPreset.CUSTOM
    }
}

internal fun extractIssuerHost(issuer: String): String {
    val trimmed = issuer.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching { URI(trimmed).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: trimmed
}

internal fun parseCommaSeparatedList(
    raw: String,
    lowercase: Boolean = false,
    stripAt: Boolean = false,
): List<String> = raw
    .split(',', ';', '\n', ' ', '\t')
    .mapNotNull { token ->
        var value = token.trim()
        if (stripAt) value = value.removePrefix("@").trim()
        if (lowercase) value = value.lowercase()
        value.takeIf { it.isNotEmpty() }
    }
    .distinct()

internal fun effectiveUserSsoMode(role: String, mode: String): String {
    if (role.equals("resident", ignoreCase = true)) return "off"
    return when (mode.lowercase()) {
        "optional", "required" -> mode.lowercase()
        else -> "off"
    }
}

internal fun buildGateSsoWriteRequest(
    name: String,
    issuer: String,
    clientId: String,
    clientSecret: String,
    allowedDomainsRaw: String,
    autoCreate: Boolean,
    groupClaim: String,
    roleRows: List<SsoRoleMapRow>,
    strongAcrsRaw: String,
    maxAgeHours: Int,
    passwords: Boolean,
    defaultForNew: Boolean,
    showOnLogin: Boolean,
    nativeGoogle: Boolean,
    enabled: Boolean,
    isEditing: Boolean = false,
    hadRoleMap: Boolean = false,
): GateSsoWriteRequest {
    val cleanedMap = linkedMapOf<String, String>()
    for (row in roleRows) {
        val group = row.group.trim()
        if (group.isNotEmpty() && row.role in GATE_ROLE_OPTIONS) {
            cleanedMap[group] = row.role
        }
    }
    val trimmedClaim = groupClaim.trim()
    val roleMap = when {
        cleanedMap.isNotEmpty() || trimmedClaim.isNotEmpty() -> GateSsoRoleMapDto(
            claim = trimmedClaim.takeIf { it.isNotEmpty() },
            map = cleanedMap,
        )
        isEditing && hadRoleMap -> GateSsoRoleMapDto(claim = null, map = emptyMap())
        else -> null
    }
    return GateSsoWriteRequest(
        name = name.trim(),
        issuer = issuer.trim(),
        clientId = clientId.trim(),
        clientSecret = clientSecret.trim().takeIf { it.isNotEmpty() },
        allowedDomains = parseCommaSeparatedList(allowedDomainsRaw, lowercase = true, stripAt = true),
        autoCreate = autoCreate,
        roleMap = roleMap,
        strongAcrs = parseCommaSeparatedList(strongAcrsRaw),
        maxAgeHours = maxAgeHours.coerceIn(0, 720),
        passwords = passwords,
        defaultForNew = defaultForNew,
        showOnLogin = showOnLogin,
        nativeGoogle = nativeGoogle,
        enabled = enabled,
    )
}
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
    siteName: String = gatePhone,
    serverUrl: String = "",
    initialLogoUrl: String? = null,
    initialLogoMode: String = "with_name",
    initialLogoSlug: String? = null,
    onGateBrandingChanged: (logoUrl: String?, logoMode: String, logoSlug: String?) -> Unit = { _, _, _ -> },
    onMessage: (String) -> Unit = {},
    onDeletedGate: () -> Unit,
    onReloadGate: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf<GateLoginDto?>(null) }
    var loginSyncVersion by remember { mutableIntStateOf(0) }
    var users by remember { mutableStateOf<List<GateUserDto>>(emptyList()) }
    var ssoList by remember { mutableStateOf(GateSsoListReply()) }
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
    var openBranding by remember { mutableStateOf(false) }
    var openUsers by remember { mutableStateOf(false) }
    var openSso by remember { mutableStateOf(false) }
    var openPortal by remember { mutableStateOf(false) }
    var openAlerts by remember { mutableStateOf(false) }
    var openKeys by remember { mutableStateOf(false) }
    var openWebhooks by remember { mutableStateOf(false) }
    var openCameras by remember { mutableStateOf(false) }
    var openDanger by remember { mutableStateOf(false) }
    var confirmDeleteGate by remember { mutableStateOf(false) }

    var logoUrl by remember(gatePhone, initialLogoUrl) { mutableStateOf(initialLogoUrl) }
    var logoMode by remember(gatePhone, initialLogoMode) { mutableStateOf(initialLogoMode.ifBlank { "with_name" }) }
    var logoSlug by remember(gatePhone, initialLogoSlug) { mutableStateOf(initialLogoSlug) }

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

    suspend fun refreshSso() {
        safeSystemCall { api.getGateSsoProviders(gatePhone) }?.let { ssoList = it }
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
                    val ssoDef = async { safeSystemCall { api.getGateSsoProviders(gatePhone) } ?: GateSsoListReply() }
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
                    apiKeys = keysDef.await()
                    webhooks = webhooksDef.await()
                    reports = reportsDef.await()
                    requests = requestsDef.await()
                    cameras = camsDef.await()
                    camerasSyncVersion++
                    sessionDef.await()?.gate?.takeIf { it.phoneNumber == gatePhone }?.let { refreshedGate ->
                        logoUrl = refreshedGate.logoUrl
                        logoMode = refreshedGate.logoMode.ifBlank { "with_name" }
                        logoSlug = refreshedGate.logoSlug
                        onGateBrandingChanged(logoUrl, logoMode, logoSlug)
                    }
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

                // 1b. Branding & Custom Logo
                item(key = "branding", contentType = "section_branding") {
                    CollapsibleSection(
                        title = "Branding & Custom Logo",
                        expanded = openBranding,
                        onToggle = { openBranding = !openBranding },
                        helpText = "Upload a custom gate logo shown in headers, the gate picker, resident portal, and sign-in screen. Optionally set a URL slug for direct branded sign-in links.",
                    ) {
                        GateBrandingSectionContent(
                            gatePhone = gatePhone,
                            api = api,
                            siteName = siteName.ifBlank { gatePhone },
                            serverUrl = serverUrl,
                            logoUrl = logoUrl,
                            logoMode = logoMode,
                            logoSlug = logoSlug,
                            onBrandingUpdated = { nextUrl, nextMode, nextSlug ->
                                logoUrl = nextUrl
                                logoMode = nextMode
                                logoSlug = nextSlug
                                onGateBrandingChanged(nextUrl, nextMode, nextSlug)
                            },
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun EditGateUserDialog(
    gatePhone: String,
    api: DoorkingApi,
    user: GateUserDto,
    isSelf: Boolean,
    ssoProviders: List<GateSsoProviderDto> = emptyList(),
    onUsersUpdated: (List<GateUserDto>) -> Unit,
    onReloadGate: () -> Unit,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedRole by remember(user.username, user.role) { mutableStateOf(user.role) }
    var email by remember(user.username, user.email) { mutableStateOf(user.email) }
    var phone by remember(user.username, user.phone) { mutableStateOf(user.phone) }
    var selectedSsoMode by remember(user.username, user.ssoMode, user.role) {
        mutableStateOf(effectiveUserSsoMode(user.role, user.ssoMode))
    }
    var selectedSsoProviderId by remember(user.username, user.ssoProviderId) {
        mutableStateOf(user.ssoProviderId)
    }
    var ssoProviderMenuExpanded by remember { mutableStateOf(false) }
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
    val initialSsoMode = effectiveUserSsoMode(user.role, user.ssoMode)
    val effectiveSsoMode = effectiveUserSsoMode(selectedRole, selectedSsoMode)
    val effectiveSsoProviderId = if (effectiveSsoMode == "off") {
        null
    } else {
        selectedSsoProviderId?.takeIf { it.isNotBlank() }
    }
    val ssoChanged = effectiveSsoMode != initialSsoMode ||
        (effectiveSsoMode != "off" && effectiveSsoProviderId != user.ssoProviderId)
    val ssoValid = effectiveSsoMode == "off" || effectiveSsoProviderId != null
    val hasProfileChanges = selectedRole != user.role ||
        trimmedEmail != user.email ||
        trimmedPhone != user.phone ||
        ssoChanged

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
                                onClick = {
                                    selectedRole = role
                                    if (role == "resident") {
                                        selectedSsoMode = "off"
                                        selectedSsoProviderId = null
                                    }
                                },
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

                if (ssoProviders.isNotEmpty() && !selectedRole.equals("resident", ignoreCase = true)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Single Sign-On", style = MaterialTheme.typography.labelLarge)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            USER_SSO_MODE_OPTIONS.forEachIndexed { idx, (modeKey, modeLabel) ->
                                SegmentedButton(
                                    selected = selectedSsoMode == modeKey,
                                    enabled = !busy,
                                    onClick = {
                                        selectedSsoMode = modeKey
                                        if (modeKey == "off") {
                                            selectedSsoProviderId = null
                                        } else if (selectedSsoProviderId.isNullOrBlank() || ssoProviders.none { it.id == selectedSsoProviderId }) {
                                            selectedSsoProviderId =
                                                ssoProviders.firstOrNull { it.defaultForNew && it.enabled }?.id
                                                    ?: ssoProviders.firstOrNull { it.enabled }?.id
                                                    ?: ssoProviders.first().id
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(idx, USER_SSO_MODE_OPTIONS.size),
                                    border = NO_SEGMENT_BORDER,
                                    label = { Text(modeLabel) },
                                )
                            }
                        }
                        if (selectedSsoMode != "off") {
                            val selectedProvider = ssoProviders.firstOrNull { it.id == selectedSsoProviderId }
                            val selectedLabel = selectedProvider?.let { p ->
                                if (p.enabled) p.name.ifBlank { p.id } else "${p.name.ifBlank { p.id }} (disabled)"
                            } ?: "Select provider"
                            ExposedDropdownMenuBox(
                                expanded = ssoProviderMenuExpanded,
                                onExpandedChange = { if (!busy) ssoProviderMenuExpanded = !ssoProviderMenuExpanded },
                            ) {
                                OutlinedTextField(
                                    value = selectedLabel,
                                    onValueChange = {},
                                    readOnly = true,
                                    enabled = !busy,
                                    singleLine = true,
                                    label = { Text("SSO provider") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = ssoProviderMenuExpanded)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !busy),
                                )
                                ExposedDropdownMenu(
                                    expanded = ssoProviderMenuExpanded,
                                    onDismissRequest = { ssoProviderMenuExpanded = false },
                                ) {
                                    ssoProviders.forEach { p ->
                                        val itemLabel = if (p.enabled) {
                                            p.name.ifBlank { p.id }
                                        } else {
                                            "${p.name.ifBlank { p.id }} (disabled)"
                                        }
                                        DropdownMenuItem(
                                            text = { Text(itemLabel) },
                                            onClick = {
                                                selectedSsoProviderId = p.id
                                                ssoProviderMenuExpanded = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Button(
                    enabled = !busy && hasProfileChanges && ssoValid,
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
                                        ssoMode = effectiveSsoMode.takeIf { ssoChanged },
                                        ssoProviderId = effectiveSsoProviderId.takeIf { ssoChanged && effectiveSsoMode != "off" },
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

private const val MAX_GATE_LOGO_DIMENSION_PX = 256
private const val MAX_GATE_LOGO_BYTES = 512 * 1024
private val LOGO_SLUG_RE = Regex("^[a-z0-9][a-z0-9-]{0,63}$")

private data class EncodedGateLogo(
    val base64Data: String,
    val contentType: String,
    val sizeBytes: Int,
)

internal fun computeLogoInSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    targetMaxDim: Int = MAX_GATE_LOGO_DIMENSION_PX * 2,
): Int {
    if (srcWidth <= 0 || srcHeight <= 0) return 1
    var sample = 1
    while ((srcWidth / (sample * 2)) >= targetMaxDim && (srcHeight / (sample * 2)) >= targetMaxDim) {
        sample *= 2
    }
    return sample
}

private fun encodeGateLogoPngBase64(context: Context, uri: Uri): Result<EncodedGateLogo> = runCatchingNonFatal {
    // ImageDecoder applies EXIF orientation automatically and scales directly during decode (minSdk >= 34).
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val scaled = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val srcW = info.size.width
        val srcH = info.size.height
        if (srcW <= 0 || srcH <= 0) {
            error("Selected file is not a supported image.")
        }
        if (srcW > MAX_GATE_LOGO_DIMENSION_PX || srcH > MAX_GATE_LOGO_DIMENSION_PX) {
            val scale = minOf(
                MAX_GATE_LOGO_DIMENSION_PX.toFloat() / srcW.toFloat(),
                MAX_GATE_LOGO_DIMENSION_PX.toFloat() / srcH.toFloat(),
            )
            val dstW = (srcW * scale).roundToInt().coerceIn(1, MAX_GATE_LOGO_DIMENSION_PX)
            val dstH = (srcH * scale).roundToInt().coerceIn(1, MAX_GATE_LOGO_DIMENSION_PX)
            decoder.setTargetSize(dstW, dstH)
        }
    }

    val pngBytes = try {
        ByteArrayOutputStream().use { out ->
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                error("Failed to encode image as PNG.")
            }
            out.toByteArray()
        }
    } finally {
        scaled.recycle()
    }

    if (pngBytes.size > MAX_GATE_LOGO_BYTES) {
        error("Processed PNG logo exceeds 512 KB (${pngBytes.size / 1024} KB). Choose a simpler image.")
    }

    EncodedGateLogo(
        base64Data = Base64.encodeToString(pngBytes, Base64.NO_WRAP),
        contentType = "image/png",
        sizeBytes = pngBytes.size,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GateBrandingSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    siteName: String,
    serverUrl: String,
    logoUrl: String?,
    logoMode: String,
    logoSlug: String?,
    onBrandingUpdated: (logoUrl: String?, logoMode: String, logoSlug: String?) -> Unit,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var draftMode by remember(gatePhone, logoMode) { mutableStateOf(logoMode.ifBlank { "with_name" }) }
    var draftSlug by remember(gatePhone, logoSlug) { mutableStateOf(logoSlug.orEmpty()) }
    var uploading by remember { mutableStateOf(false) }
    var savingSettings by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    val busy = uploading || savingSettings || removing
    val trimmedSlug = draftSlug.trim().lowercase()
    val slugValid = trimmedSlug.isEmpty() || LOGO_SLUG_RE.matches(trimmedSlug)
    val savedMode = logoMode.ifBlank { "with_name" }
    val savedSlug = logoSlug.orEmpty()
    val settingsDirty = draftMode != savedMode || trimmedSlug != savedSlug

    val pickLogoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            uploading = true
            onError(null)
            runCatchingNonFatal {
                val encoded = withContext(Dispatchers.IO) {
                    encodeGateLogoPngBase64(context, uri).getOrThrow()
                }
                val res = api.uploadGateLogo(
                    gatePhone,
                    LogoUploadRequest(
                        data = encoded.base64Data,
                        contentType = encoded.contentType,
                        logoMode = draftMode,
                        slug = if (slugValid) trimmedSlug else null,
                    ),
                )
                if (!res.isSuccessful) {
                    error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Logo upload failed"))
                }
                res.body() ?: error("Empty response from logo upload")
            }
                .onSuccess { body ->
                    onBrandingUpdated(
                        body.logoUrl,
                        body.logoMode.ifBlank { draftMode },
                        body.logoSlug,
                    )
                    onMessage("Gate logo updated.")
                }
                .onFailure { err ->
                    onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                }
            uploading = false
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { if (!removing) confirmRemove = false },
            title = { Text("Remove gate logo?") },
            text = { Text("Headers, the gate picker, resident portal, and sign-in screen will return to showing the gate name only.") },
            confirmButton = {
                Button(
                    enabled = !removing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            removing = true
                            onError(null)
                            runCatchingNonFatal {
                                val res = api.deleteGateLogo(gatePhone)
                                if (!res.isSuccessful) {
                                    error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Failed to remove logo"))
                                }
                                safeSystemCall { api.getSession() }?.gate?.takeIf { it.phoneNumber == gatePhone }
                            }
                                .onSuccess { refreshedGate ->
                                    onBrandingUpdated(
                                        refreshedGate?.logoUrl,
                                        refreshedGate?.logoMode?.ifBlank { "with_name" } ?: "with_name",
                                        refreshedGate?.logoSlug,
                                    )
                                    onMessage("Gate logo removed.")
                                }
                                .onFailure { err ->
                                    onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                                }
                            removing = false
                        }
                    },
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(enabled = !removing, onClick = { confirmRemove = false }) { Text("Cancel") }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Header preview",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                GateBrandTitle(
                    siteName = siteName,
                    serverUrl = serverUrl,
                    logoUrl = logoUrl,
                    logoMode = draftMode,
                    maxHeight = 32.dp,
                    maxWidth = 150.dp,
                    textStyle = MaterialTheme.typography.titleLarge,
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                enabled = !busy,
                onClick = {
                    pickLogoLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
            ) {
                if (uploading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Uploading…")
                } else {
                    Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (logoUrl.isNullOrBlank()) "Upload Logo" else "Replace Logo")
                }
            }

            if (!logoUrl.isNullOrBlank()) {
                OutlinedButton(
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                    onClick = { confirmRemove = true },
                ) {
                    if (removing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Removing…")
                    } else {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Remove Logo")
                    }
                }
            }
        }

        Text(
            text = "Images are resized on-device to fit within 256×256 PNG (max 512 KB).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Replace gate name in header", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = "Show only the logo instead of logo + gate name.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = draftMode == "replace_name",
                enabled = !busy,
                onCheckedChange = { checked ->
                    draftMode = if (checked) "replace_name" else "with_name"
                },
            )
        }

        val shareLink = if (trimmedSlug.isNotEmpty() && slugValid && serverUrl.isNotBlank()) {
            "${serverUrl.trimEnd('/')}/?gate=$trimmedSlug"
        } else {
            null
        }
        OutlinedTextField(
            value = draftSlug,
            onValueChange = { raw ->
                draftSlug = raw.lowercase()
                    .filter { it in 'a'..'z' || it in '0'..'9' || it == '-' }
                    .take(64)
            },
            label = { Text("Direct sign-in URL slug (optional)") },
            placeholder = { Text("e.g. oak-ridge") },
            singleLine = true,
            enabled = !busy,
            isError = !slugValid,
            trailingIcon = if (shareLink != null) {
                {
                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Gate sign-in link", shareLink))
                            onMessage("Copied branded sign-in link.")
                        },
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy branded sign-in link")
                    }
                }
            } else {
                null
            },
            supportingText = {
                Text(
                    when {
                        !slugValid -> "Must start and end with a letter or number (max 64 characters)."
                        shareLink != null -> "Sign-in URL: $shareLink"
                        else -> "Lowercase letters, numbers, and hyphens (max 64 characters)."
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            enabled = !busy && slugValid && settingsDirty,
            onClick = {
                scope.launch {
                    savingSettings = true
                    onError(null)
                    runCatchingNonFatal {
                        val res = api.updateGateLogoSettings(
                            gatePhone,
                            LogoSettingsRequest(
                                logoMode = draftMode,
                                slug = trimmedSlug,
                            ),
                        )
                        if (!res.isSuccessful) {
                            error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save branding settings failed"))
                        }
                        res.body() ?: error("Empty response saving branding settings")
                    }
                        .onSuccess { body ->
                            onBrandingUpdated(
                                body.logoUrl ?: logoUrl,
                                body.logoMode.ifBlank { draftMode },
                                body.logoSlug,
                            )
                            onMessage("Branding settings saved.")
                        }
                        .onFailure { err ->
                            onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                        }
                    savingSettings = false
                }
            },
        ) {
            if (savingSettings) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text("Saving…")
            } else {
                Text("Save Settings")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GateSsoSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    ssoList: GateSsoListReply,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onRefreshSso: suspend () -> Unit,
    onUsersUpdated: (List<GateUserDto>) -> Unit,
    onRefreshUsers: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var editorOpen by remember(gatePhone) { mutableStateOf(false) }
    var editingProvider by remember(gatePhone) { mutableStateOf<GateSsoProviderDto?>(null) }
    var deleteTarget by remember(gatePhone) { mutableStateOf<GateSsoProviderDto?>(null) }
    var applyAllTarget by remember(gatePhone) { mutableStateOf<GateSsoProviderDto?>(null) }
    var testingProviderId by remember(gatePhone) { mutableStateOf<String?>(null) }
    var testResults by remember(gatePhone) { mutableStateOf<Map<String, GateSsoTestReply>>(emptyMap()) }
    var deleting by remember(gatePhone) { mutableStateOf(false) }

    fun copyRedirectUri(uri: String) {
        val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clip?.setPrimaryClip(ClipData.newPlainText("SSO Redirect URI", uri))
        onMessage("Redirect URI copied.")
    }

    if (editorOpen) {
        GateSsoProviderDialog(
            gatePhone = gatePhone,
            api = api,
            existing = editingProvider,
            callbackBaseUrl = ssoList.callbackBaseUrl,
            onCopyRedirectUri = ::copyRedirectUri,
            onSaved = { savedProvider, created ->
                editorOpen = false
                editingProvider = null
                onMessage(
                    if (created) {
                        "Added SSO provider \"${savedProvider.name}\"."
                    } else {
                        "Updated SSO provider \"${savedProvider.name}\"."
                    },
                )
                scope.launch { onRefreshSso() }
            },
            onDismiss = {
                editorOpen = false
                editingProvider = null
            },
        )
    }

    val applyTarget = applyAllTarget
    if (applyTarget != null) {
        ApplyAllGateSsoDialog(
            gatePhone = gatePhone,
            api = api,
            provider = applyTarget,
            onApplied = { reply ->
                applyAllTarget = null
                if (reply.users.isNotEmpty()) {
                    onUsersUpdated(reply.users)
                } else {
                    scope.launch { onRefreshUsers() }
                }
                onMessage("Applied \"${applyTarget.name}\" to ${reply.updatedCount} staff account(s).")
            },
            onDismiss = { applyAllTarget = null },
        )
    }

    val pendingDelete = deleteTarget
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { if (!deleting) deleteTarget = null },
            title = { Text("Delete SSO provider \"${pendingDelete.name}\"?") },
            text = {
                Text(
                    "Removes this provider from the gate and clears its assignment from staff users. Existing password and passkey sign-in continues to work.",
                )
            },
            confirmButton = {
                Button(
                    enabled = !deleting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        deleting = true
                        onError(null)
                        scope.launch {
                            runCatchingNonFatal {
                                val res = api.deleteGateSsoProvider(gatePhone, pendingDelete.id)
                                if (!res.isSuccessful) {
                                    error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Delete failed"))
                                }
                            }
                                .onSuccess {
                                    deleteTarget = null
                                    testResults = testResults - pendingDelete.id
                                    onMessage("Deleted SSO provider \"${pendingDelete.name}\".")
                                    onRefreshSso()
                                    onRefreshUsers()
                                }
                                .onFailure { err ->
                                    onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                                }
                            deleting = false
                        }
                    },
                ) { Text(if (deleting) "Deleting…" else "Delete") }
            },
            dismissButton = {
                TextButton(enabled = !deleting, onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (ssoList.globalProviders.isNotEmpty()) {
            BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Text(
                    text = "Server-wide SSO providers (read-only)",
                    style = MaterialTheme.typography.titleSmall,
                )
                ssoList.globalProviders.forEach { gp ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(gp.name.ifBlank { gp.id }, style = MaterialTheme.typography.bodyMedium)
                        val host = extractIssuerHost(gp.issuer)
                        val domains = gp.allowedDomains.takeIf { it.isNotEmpty() }?.joinToString(", ")
                        Text(
                            text = listOfNotNull(host.takeIf { it.isNotBlank() }, domains?.let { "Domains: $it" })
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (ssoList.providers.isEmpty()) {
            Text(
                text = "No per-gate SSO providers configured yet. Add Google Workspace, Microsoft Entra ID, Okta, or a custom OIDC provider for staff and admin accounts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ssoList.providers.forEach { provider ->
                val issuerHost = remember(provider.issuer) { extractIssuerHost(provider.issuer) }
                val redirectUri = remember(provider.redirectUri, ssoList.callbackBaseUrl, provider.id) {
                    provider.redirectUri.ifBlank {
                        val base = ssoList.callbackBaseUrl.trimEnd('/')
                        if (base.isNotEmpty()) "$base/api/sso/${provider.id}/callback" else ""
                    }
                }
                val isTesting = testingProviderId == provider.id
                val testReply = testResults[provider.id]
                val lastTestedLabel = remember(provider.testedAt) {
                    formatLocalDate(provider.testedAt)
                }

                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = provider.name.ifBlank { provider.id },
                                style = MaterialTheme.typography.titleSmall,
                            )
                            if (issuerHost.isNotBlank()) {
                                Text(
                                    text = issuerHost,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StatusPill(
                                    text = if (provider.enabled) "Enabled" else "Disabled",
                                    tone = if (provider.enabled) PillTone.Success else PillTone.Neutral,
                                )
                                StatusPill(
                                    text = if (provider.showOnLogin) "Show on login" else "Email-first",
                                    tone = if (provider.showOnLogin) PillTone.Primary else PillTone.Neutral,
                                )
                                if (provider.defaultForNew) {
                                    StatusPill("Default for new", tone = PillTone.Neutral)
                                }
                                if (provider.nativeGoogle) {
                                    StatusPill("Native Google", tone = PillTone.Primary)
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    editingProvider = provider
                                    editorOpen = true
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = "Edit ${provider.name}",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            IconButton(
                                onClick = { deleteTarget = provider },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "Delete ${provider.name}",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }

                    if (provider.allowedDomains.isNotEmpty()) {
                        Text(
                            text = "Allowed domains: ${provider.allowedDomains.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (redirectUri.isNotBlank()) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copyRedirectUri(redirectUri) },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "Redirect URI (tap to copy)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = redirectUri,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy Redirect URI",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    if (testReply != null) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (testReply.ok) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (testReply.ok) {
                                    StatusPill(
                                        text = if (testReply.issuerMatch) {
                                            "Discovery OK · Issuer matched"
                                        } else {
                                            "Discovery OK · Issuer mismatch"
                                        },
                                        tone = if (testReply.issuerMatch) PillTone.Success else PillTone.Warning,
                                    )
                                    testReply.issuer?.takeIf { it.isNotBlank() }?.let {
                                        Text("Issuer: $it", style = MaterialTheme.typography.bodySmall)
                                    }
                                    testReply.authorizationEndpoint?.takeIf { it.isNotBlank() }?.let {
                                        Text(
                                            text = "Auth: $it",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    testReply.tokenEndpoint?.takeIf { it.isNotBlank() }?.let {
                                        Text(
                                            text = "Token: $it",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        text = "JWKS keys: ${testReply.jwksCount}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Text(
                                        text = testReply.error?.takeIf { it.isNotBlank() } ?: "Discovery test failed",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    } else if (lastTestedLabel.isNotBlank()) {
                        Text(
                            text = "Last tested: $lastTestedLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            enabled = !isTesting,
                            onClick = {
                                testingProviderId = provider.id
                                onError(null)
                                scope.launch {
                                    val result = runCatchingNonFatal {
                                        val res = api.testGateSsoProvider(gatePhone, provider.id)
                                        if (res.isSuccessful) {
                                            res.body() ?: GateSsoTestReply(ok = false, error = "Empty discovery response")
                                        } else {
                                            val rawErr = res.errorBody()?.string()
                                            val parsedReply = rawErr?.let {
                                                runCatching {
                                                    ApiClientFactory.json.decodeFromString<GateSsoTestReply>(it)
                                                }.getOrNull()
                                            }
                                            if (parsedReply != null && !parsedReply.error.isNullOrBlank()) {
                                                parsedReply
                                            } else {
                                                GateSsoTestReply(
                                                    ok = false,
                                                    error = parseSystemApiError(rawErr, res.code(), "Discovery test failed"),
                                                )
                                            }
                                        }
                                    }.getOrElse { err ->
                                        GateSsoTestReply(
                                            ok = false,
                                            error = err.message ?: ApiClientFactory.parseErrorMessage(err),
                                        )
                                    }
                                    testResults = testResults + (provider.id to result)
                                    testingProviderId = null
                                    if (result.ok) {
                                        onRefreshSso()
                                    }
                                }
                            },
                        ) {
                            if (isTesting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Testing…")
                            } else {
                                Text("Test Discovery")
                            }
                        }

                        FilledTonalButton(
                            onClick = { applyAllTarget = provider },
                        ) {
                            Text("Apply to staff")
                        }
                    }
                }
            }
        }

        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                editingProvider = null
                editorOpen = true
            },
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Add SSO provider")
        }
    }
}

@Composable
private fun ApplyAllGateSsoDialog(
    gatePhone: String,
    api: DoorkingApi,
    provider: GateSsoProviderDto,
    onApplied: (com.doorking.gate.core.network.GateSsoApplyAllReply) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedMode by remember(provider.id) { mutableStateOf("optional") }
    var busy by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Apply \"${provider.name}\" to staff") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Assign this SSO provider to all staff and admin accounts on this gate. Resident Portal accounts are never modified.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val modes = listOf("optional" to "Optional", "required" to "Required")
                    modes.forEachIndexed { idx, (key, label) ->
                        SegmentedButton(
                            selected = selectedMode == key,
                            enabled = !busy,
                            onClick = { selectedMode = key },
                            shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                            border = NO_SEGMENT_BORDER,
                            label = { Text(label) },
                        )
                    }
                }
                Text(
                    text = if (selectedMode == "required") {
                        "Required: staff must sign in via ${provider.name} (or a passkey); password sign-in is hidden on the sign-in screen."
                    } else {
                        "Optional: ${provider.name} appears alongside password and passkey sign-in when staff enter their email."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (dialogError != null) {
                    ErrorBanner(dialogError!!)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    dialogError = null
                    scope.launch {
                        runCatchingNonFatal {
                            val res = api.applyAllGateSso(
                                phone = gatePhone,
                                id = provider.id,
                                body = GateSsoApplyAllRequest(ssoMode = selectedMode),
                            )
                            if (!res.isSuccessful) {
                                error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Apply failed"))
                            }
                            res.body() ?: error("Empty response from server")
                        }
                            .onSuccess { reply ->
                                busy = false
                                onApplied(reply)
                            }
                            .onFailure { err ->
                                busy = false
                                dialogError = err.message ?: ApiClientFactory.parseErrorMessage(err)
                            }
                    }
                },
            ) { Text(if (busy) "Applying…" else "Apply to staff") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GateSsoProviderDialog(
    gatePhone: String,
    api: DoorkingApi,
    existing: GateSsoProviderDto?,
    callbackBaseUrl: String,
    onCopyRedirectUri: (String) -> Unit,
    onSaved: (GateSsoProviderDto, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val isEditing = existing != null
    val initialPreset = remember(existing?.id, existing?.issuer) {
        if (existing != null) inferGateSsoPreset(existing.issuer) else GateSsoPreset.GOOGLE
    }
    var selectedPreset by remember(existing?.id) { mutableStateOf(initialPreset) }
    var name by remember(existing?.id) {
        mutableStateOf(existing?.name ?: initialPreset.defaultName)
    }
    var issuer by remember(existing?.id) {
        mutableStateOf(existing?.issuer ?: initialPreset.defaultIssuer)
    }
    var clientId by remember(existing?.id) { mutableStateOf(existing?.clientId.orEmpty()) }
    var clientSecret by remember(existing?.id) { mutableStateOf("") }
    var allowedDomainsRaw by remember(existing?.id) {
        mutableStateOf(existing?.allowedDomains.orEmpty().joinToString(", "))
    }
    var groupClaim by remember(existing?.id) {
        mutableStateOf(existing?.roleMap?.claim.orEmpty())
    }
    var roleRows by remember(existing?.id) {
        mutableStateOf<List<SsoRoleMapRow>>(
            existing?.roleMap?.map
                ?.entries
                ?.map { (group, role) -> SsoRoleMapRow(group = group, role = role) }
                ?: emptyList(),
        )
    }
    var strongAcrsRaw by remember(existing?.id) {
        mutableStateOf(existing?.strongAcrs.orEmpty().joinToString(", "))
    }
    var maxAgeText by remember(existing?.id) {
        mutableStateOf((existing?.maxAgeHours ?: 0).toString())
    }
    var enabled by remember(existing?.id) { mutableStateOf(existing?.enabled ?: true) }
    var passwords by remember(existing?.id) { mutableStateOf(existing?.passwords ?: true) }
    var autoCreate by remember(existing?.id) { mutableStateOf(existing?.autoCreate ?: false) }
    var defaultForNew by remember(existing?.id) { mutableStateOf(existing?.defaultForNew ?: false) }
    var showOnLogin by remember(existing?.id) { mutableStateOf(existing?.showOnLogin ?: false) }
    var nativeGoogle by remember(existing?.id) { mutableStateOf(existing?.nativeGoogle ?: false) }

    var saving by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val parsedDomains = remember(allowedDomainsRaw) {
        parseCommaSeparatedList(allowedDomainsRaw, lowercase = true, stripAt = true)
    }
    val parsedMaxAge = maxAgeText.trim().ifEmpty { "0" }.toIntOrNull()
    val maxAgeValid = parsedMaxAge != null && parsedMaxAge in 0..720

    val existingRedirectUri = remember(existing?.redirectUri, callbackBaseUrl, existing?.id) {
        existing?.let { p ->
            p.redirectUri.ifBlank {
                val base = callbackBaseUrl.trimEnd('/')
                if (base.isNotEmpty()) "$base/api/sso/${p.id}/callback" else ""
            }
        }.orEmpty()
    }

    fun applyPreset(preset: GateSsoPreset) {
        val prevPreset = selectedPreset
        selectedPreset = preset
        if (preset == GateSsoPreset.CUSTOM) {
            if (issuer == prevPreset.defaultIssuer && issuer.contains("<")) {
                issuer = ""
            }
            return
        }
        if (name.isBlank() || name == prevPreset.defaultName) {
            name = preset.defaultName
        }
        if (issuer.isBlank() || issuer == prevPreset.defaultIssuer) {
            issuer = preset.defaultIssuer
        }
        if (groupClaim.isBlank() || groupClaim == prevPreset.defaultGroupClaim) {
            groupClaim = preset.defaultGroupClaim
        }
        if (preset != GateSsoPreset.GOOGLE) {
            nativeGoogle = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (isEditing) "Edit SSO provider" else "Add SSO provider") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (dialogError != null) {
                    ErrorBanner(dialogError!!)
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Provider preset", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GateSsoPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = selectedPreset == preset,
                                enabled = !saving,
                                onClick = { applyPreset(preset) },
                                label = { Text(preset.label) },
                            )
                        }
                    }
                }

                if (existingRedirectUri.isNotBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onCopyRedirectUri(existingRedirectUri) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Redirect URI (tap to copy)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = existingRedirectUri,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy Redirect URI",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else if (callbackBaseUrl.isNotBlank()) {
                    Text(
                        text = "Redirect URI will be created under ${callbackBaseUrl.trimEnd('/')}/api/sso/<id>/callback after saving.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    enabled = !saving,
                    label = { Text("Display name") },
                    placeholder = { Text("e.g. Company Okta") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = issuer,
                    onValueChange = { issuer = it },
                    enabled = !saving,
                    label = { Text("Issuer URL") },
                    placeholder = { Text("https://...") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                    ),
                    supportingText = {
                        Text("HTTPS OIDC issuer URL (for Entra ID, use your specific tenant ID, not common).")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = clientId,
                    onValueChange = { clientId = it },
                    enabled = !saving,
                    label = { Text("Client ID") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                PasswordOutlinedField(
                    value = clientSecret,
                    onValueChange = { clientSecret = it },
                    label = if (isEditing && existing.hasClientSecret) {
                        "Client secret (blank keeps saved)"
                    } else {
                        "Client secret (optional for PKCE)"
                    },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = allowedDomainsRaw,
                    onValueChange = { allowedDomainsRaw = it },
                    enabled = !saving,
                    label = { Text("Allowed domains (comma-separated)") },
                    placeholder = { Text("example.com, corp.example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        autoCorrectEnabled = false,
                    ),
                    supportingText = {
                        Text("Email domains matched for email-first discovery and optional auto-creation.")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Group Claim & Role Mapping", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = groupClaim,
                        onValueChange = { groupClaim = it },
                        enabled = !saving,
                        label = { Text("Group claim (optional)") },
                        placeholder = { Text("groups") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            autoCorrectEnabled = false,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    roleRows.forEachIndexed { idx, row ->
                        BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = row.group,
                                    onValueChange = { nextGroup ->
                                        roleRows = roleRows.toMutableList().apply {
                                            set(idx, row.copy(group = nextGroup))
                                        }
                                    },
                                    enabled = !saving,
                                    label = { Text("Group / role value") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    enabled = !saving,
                                    onClick = {
                                        roleRows = roleRows.filterIndexed { i, _ -> i != idx }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Remove role mapping",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                SSO_ROLE_OPTIONS.forEach { (roleKey, roleLabel) ->
                                    FilterChip(
                                        selected = row.role == roleKey,
                                        enabled = !saving,
                                        onClick = {
                                            roleRows = roleRows.toMutableList().apply {
                                                set(idx, row.copy(role = roleKey))
                                            }
                                        },
                                        label = { Text(roleLabel) },
                                    )
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        enabled = !saving,
                        onClick = { roleRows = roleRows + SsoRoleMapRow() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Add role mapping")
                    }
                }

                HorizontalDivider()

                OutlinedTextField(
                    value = maxAgeText,
                    onValueChange = { raw -> maxAgeText = raw.filter(Char::isDigit).take(3) },
                    enabled = !saving,
                    label = { Text("Max age hours (0–720)") },
                    isError = !maxAgeValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { Text("0 = no limit on identity provider auth_time age.") },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = strongAcrsRaw,
                    onValueChange = { strongAcrsRaw = it },
                    enabled = !saving,
                    label = { Text("Strong ACR values (optional, comma-separated)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                HorizontalDivider()

                SsoSwitchRow(
                    title = "Enabled",
                    subtitle = "Allow staff accounts to authenticate with this provider.",
                    checked = enabled,
                    enabled = !saving,
                    onCheckedChange = { enabled = it },
                )
                SsoSwitchRow(
                    title = "Allow passwords",
                    subtitle = "Allow accounts linked to this provider to continue signing in with passwords.",
                    checked = passwords,
                    enabled = !saving,
                    onCheckedChange = { passwords = it },
                )
                SsoSwitchRow(
                    title = "Auto-create staff",
                    subtitle = "Automatically provision staff accounts from Allowed Domains on first SSO sign-in.",
                    checked = autoCreate,
                    enabled = !saving,
                    onCheckedChange = { autoCreate = it },
                )
                SsoSwitchRow(
                    title = "Default for new staff",
                    subtitle = "Pre-select this provider for newly created or invited staff accounts.",
                    checked = defaultForNew,
                    enabled = !saving,
                    onCheckedChange = { defaultForNew = it },
                )
                SsoSwitchRow(
                    title = "Show on login screen",
                    subtitle = "Off keeps this provider hidden until a matching email is entered (email-first discovery).",
                    checked = showOnLogin,
                    enabled = !saving,
                    onCheckedChange = { showOnLogin = it },
                )
                SsoSwitchRow(
                    title = "Native Android Google Sign-In",
                    subtitle = "Uses Android Credential Manager instead of browser OIDC. Requires a Google Web Client ID matched with your Android app SHA-256 fingerprint.",
                    checked = nativeGoogle,
                    enabled = !saving,
                    onCheckedChange = { nativeGoogle = it },
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && name.isNotBlank() && issuer.isNotBlank() && clientId.isNotBlank() && maxAgeValid,
                onClick = {
                    val trimmedIssuer = issuer.trim()
                    if (!trimmedIssuer.startsWith("https://", ignoreCase = true) &&
                        !trimmedIssuer.startsWith("http://localhost", ignoreCase = true) &&
                        !trimmedIssuer.startsWith("http://127.0.0.1", ignoreCase = true)
                    ) {
                        dialogError = "Issuer URL must start with https://."
                        return@Button
                    }
                    if (autoCreate && parsedDomains.isEmpty()) {
                        dialogError = "Auto-create staff requires at least one allowed domain."
                        return@Button
                    }
                    val maxAge = parsedMaxAge ?: 0
                    val payload = buildGateSsoWriteRequest(
                        name = name,
                        issuer = trimmedIssuer,
                        clientId = clientId,
                        clientSecret = clientSecret,
                        allowedDomainsRaw = allowedDomainsRaw,
                        autoCreate = autoCreate,
                        groupClaim = groupClaim,
                        roleRows = roleRows,
                        strongAcrsRaw = strongAcrsRaw,
                        maxAgeHours = maxAge,
                        passwords = passwords,
                        defaultForNew = defaultForNew,
                        showOnLogin = showOnLogin,
                        nativeGoogle = nativeGoogle,
                        enabled = enabled,
                        isEditing = isEditing,
                        hadRoleMap = existing?.roleMap != null,
                    )
                    saving = true
                    dialogError = null
                    scope.launch {
                        runCatchingNonFatal {
                            val res = if (existing == null) {
                                api.createGateSsoProvider(gatePhone, payload)
                            } else {
                                api.updateGateSsoProvider(gatePhone, existing.id, payload)
                            }
                            if (!res.isSuccessful) {
                                error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Save failed"))
                            }
                            res.body()?.provider ?: error("Empty provider response from server")
                        }
                            .onSuccess { saved ->
                                saving = false
                                onSaved(saved, existing == null)
                            }
                            .onFailure { err ->
                                saving = false
                                dialogError = err.message ?: ApiClientFactory.parseErrorMessage(err)
                            }
                    }
                },
            ) { Text(if (saving) "Saving…" else if (isEditing) "Save provider" else "Add provider") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun SsoSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}
