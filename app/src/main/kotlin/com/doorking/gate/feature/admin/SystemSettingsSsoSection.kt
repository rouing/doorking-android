package com.doorking.gate.feature.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateSsoApplyAllRequest
import com.doorking.gate.core.network.GateSsoListReply
import com.doorking.gate.core.network.GateSsoProviderDto
import com.doorking.gate.core.network.GateSsoRoleMapDto
import com.doorking.gate.core.network.GateSsoTestReply
import com.doorking.gate.core.network.GateSsoWriteRequest
import com.doorking.gate.core.network.GateUserDto
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import kotlinx.coroutines.launch
import java.net.URI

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

internal fun effectiveSsoRedirectUris(
    provider: GateSsoProviderDto,
    callbackBaseUrl: String,
): List<String> {
    val fromList = provider.redirectUris
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    if (fromList.isNotEmpty()) return fromList
    val single = provider.redirectUri.trim()
    if (single.isNotEmpty()) return listOf(single)
    val base = callbackBaseUrl.trimEnd('/')
    if (base.isEmpty() || provider.id.isBlank()) return emptyList()
    val prefix = if (base.endsWith("/api/sso")) base else "$base/api/sso"
    return listOf("$prefix/${provider.id}/callback")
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

@Composable
private fun SsoRedirectUrisBlock(
    uris: List<String>,
    onCopy: (String) -> Unit,
) {
    if (uris.isEmpty()) return
    if (uris.size == 1) {
        val uri = uris.first()
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCopy(uri) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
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
                        text = uri,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                IconButton(onClick = { onCopy(uri) }) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy Redirect URI",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    } else {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Redirect URIs (add all in your IdP)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                uris.forEachIndexed { index, uri ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onCopy(uri) },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = uri,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onCopy(uri) }) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy Redirect URI ${index + 1}",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GateSsoSectionContent(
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
        if (ssoList.providers.isEmpty()) {
            Text(
                text = "No per-gate SSO providers configured yet. Add Google Workspace, Microsoft Entra ID, Okta, or a custom OIDC provider for staff and admin accounts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ssoList.providers.forEach { provider ->
                val issuerHost = remember(provider.issuer) { extractIssuerHost(provider.issuer) }
                val redirectUris = remember(provider.redirectUris, provider.redirectUri, ssoList.callbackBaseUrl, provider.id) {
                    effectiveSsoRedirectUris(provider, ssoList.callbackBaseUrl)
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

                    SsoRedirectUrisBlock(
                        uris = redirectUris,
                        onCopy = ::copyRedirectUri,
                    )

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

    val existingRedirectUris = remember(existing?.redirectUris, existing?.redirectUri, callbackBaseUrl, existing?.id) {
        existing?.let { p -> effectiveSsoRedirectUris(p, callbackBaseUrl) }.orEmpty()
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

                if (existingRedirectUris.isNotEmpty()) {
                    SsoRedirectUrisBlock(
                        uris = existingRedirectUris,
                        onCopy = onCopyRedirectUri,
                    )
                } else if (callbackBaseUrl.isNotBlank()) {
                    val base = callbackBaseUrl.trimEnd('/')
                    val prefix = if (base.endsWith("/api/sso")) base else "$base/api/sso"
                    Text(
                        text = "Redirect URI will be created under $prefix/<id>/callback after saving.",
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
                    title = "Show on branded ?gate= link",
                    subtitle = "Shows button on this gate's branded ?gate= URL. Verified custom domains always show this gate's SSO; the generic hub always uses email-first discovery.",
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
