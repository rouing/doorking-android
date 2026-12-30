package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.CreateGateUserRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.ForcePasswordResetRequest
import com.doorking.gate.core.network.GateShareInvite
import com.doorking.gate.core.network.GateSsoProviderDto
import com.doorking.gate.core.network.GateUserDto
import com.doorking.gate.core.network.ShareGateRequest
import com.doorking.gate.core.network.UpdateGateUserReply
import com.doorking.gate.core.network.UpdateGateUserRequest
import com.doorking.gate.core.network.errorBodyText
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.NO_BORDER
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import kotlinx.coroutines.launch
import retrofit2.HttpException

internal val GATE_ROLE_OPTIONS = listOf("readonly", "editor", "admin")
private val USER_SSO_MODE_OPTIONS = listOf("off" to "Off", "optional" to "Optional", "required" to "Required")

internal fun gateRoleLabel(role: String): String = when (role) {
    "admin" -> "Admin"
    "editor" -> "Editor"
    "readonly" -> "Read only"
    "resident" -> "Resident"
    else -> role.replaceFirstChar(Char::uppercase)
}

internal fun gateRoleTone(role: String): PillTone = when (role) {
    "admin" -> PillTone.PRIMARY
    "editor" -> PillTone.WARNING
    "resident" -> PillTone.SUCCESS
    else -> PillTone.NEUTRAL
}

internal fun formatGateUserError(raw: String?, code: Int, fallback: String): String {
    val parsed = ApiClientFactory.parseApiErrorResponse(raw)
    return when (parsed?.code) {
        "USER_SHARED_ACROSS_GATES" -> parsed.error.ifBlank {
            "This user belongs to other gates. Only a server administrator can modify their account."
        }

        "SERVER_ADMIN_REQUIRED" -> parsed.error.ifBlank {
            "Only a server administrator can perform this action."
        }

        else -> ApiClientFactory.formatApiError(parsed, code, fallback)
    }
}

internal fun formatGateUserThrowable(error: Throwable, fallback: String = "Request failed"): String {
    if (error is HttpException) {
        return formatGateUserError(error.errorBodyText(), error.code(), fallback)
    }
    return error.message?.takeIf { it.isNotBlank() } ?: ApiClientFactory.parseErrorMessage(error)
}

@Composable
internal fun PendingGateShareInvitesCard(
    gatePhone: String,
    api: DoorkingApi,
    invites: List<GateShareInvite>,
    onInvitesUpdated: (List<GateShareInvite>) -> Unit,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (invites.isEmpty()) return
    var busyId by remember(gatePhone) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
    ) {
        Text("Pending invitations (${invites.size})", style = MaterialTheme.typography.titleSmall)
        invites.forEach { invite ->
            val expiresLabel = remember(invite.expiresAt) {
                formatLocalDate(invite.expiresAt).ifBlank { invite.expiresAt }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(invite.targetUsername, style = MaterialTheme.typography.bodyMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        StatusPill(gateRoleLabel(invite.role), tone = gateRoleTone(invite.role))
                        StatusPill("Expires $expiresLabel", tone = PillTone.WARNING)
                    }
                }
                OutlinedButton(
                    enabled = busyId == null,
                    onClick = {
                        busyId = invite.id
                        onError(null)
                        scope.launch {
                            try {
                                runCatchingNonFatal {
                                    api.revokeGateShareInvite(gatePhone, invite.id)
                                }
                                    .onSuccess { reply ->
                                        onInvitesUpdated(reply.invites)
                                        onMessage("Revoked invitation for ${invite.targetUsername}.")
                                    }
                                    .onFailure { onError(formatGateUserThrowable(it, "Could not revoke invitation")) }
                            } finally {
                                busyId = null
                            }
                        }
                    }
                ) { Text(if (busyId == invite.id) "Revoking…" else "Revoke") }
            }
        }
    }
}

internal fun formatGateUserUpdateMessage(username: String, reply: UpdateGateUserReply): String {
    val baseMsg = if (reply.invited) {
        "Invitation sent — waiting for recipient to accept."
    } else {
        "Updated $username."
    }
    return reply.warning?.takeIf { it.isNotBlank() }?.let { "$baseMsg $it" } ?: baseMsg
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun EditGateUserDialog(
    gatePhone: String,
    api: DoorkingApi,
    user: GateUserDto,
    isSelf: Boolean,
    ssoProviders: List<GateSsoProviderDto> = emptyList(),
    onUsersUpdated: (List<GateUserDto>) -> Unit,
    onReloadGate: () -> Unit,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit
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
                    }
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
                                    body = ForcePasswordResetRequest(password = tempPassword.ifBlank { null })
                                )
                            }
                                .onSuccess { reply ->
                                    tempPassword = ""
                                    if (reply.users.isNotEmpty()) onUsersUpdated(reply.users)
                                    val parts = buildList {
                                        add("Password reset forced for ${user.username}")
                                        if (reply.resetEmailSent) add("reset email sent")
                                        if (reply.sessionsRevoked >
                                            0
                                        ) {
                                            add("${reply.sessionsRevoked} session(s) signed out")
                                        }
                                        reply.warning?.takeIf { it.isNotBlank() }?.let { add(it) }
                                    }
                                    onMessage(parts.joinToString(" · "))
                                }
                                .onFailure { dialogError = formatGateUserThrowable(it, "Force reset failed") }
                            busy = false
                        }
                    }
                ) { Text("Force reset") }
            },
            dismissButton = { TextButton(onClick = { confirmForceReset = false }) { Text("Cancel") } }
        )
    }

    if (confirmClearMfa) {
        AlertDialog(
            onDismissRequest = { confirmClearMfa = false },
            title = { Text("Delete MFA for ${user.username}?") },
            text = {
                Text(
                    "Removes ${user.passkeyCount} passkey(s) and ${user.biometricKeyCount} biometric key(s) from ${user.username}'s account."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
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
                                        "Removed ${reply.passkeysRemoved} passkey(s) and ${reply.biometricKeysRemoved} biometric key(s) for ${user.username}."
                                    )
                                }
                                .onFailure { dialogError = formatGateUserThrowable(it, "Could not delete MFA") }
                            busy = false
                        }
                    }
                ) { Text("Delete MFA") }
            },
            dismissButton = { TextButton(onClick = { confirmClearMfa = false }) { Text("Cancel") } }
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
                                .onFailure { dialogError = formatGateUserThrowable(it, "Could not remove user") }
                            busy = false
                        }
                    }
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } }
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(gateRoleLabel(user.role), tone = gateRoleTone(user.role))
                    if (user.invited) StatusPill("Invited", tone = PillTone.WARNING)
                    if (user.ssoProviders.isNotEmpty()) {
                        StatusPill("SSO: ${user.ssoProviders.joinToString(", ")}", tone = PillTone.PRIMARY)
                    }
                    if (totalMfa > 0) StatusPill("$totalMfa MFA", tone = PillTone.SUCCESS)
                    user.portalUnits.forEach { code ->
                        StatusPill("Unit $code", tone = PillTone.NEUTRAL)
                    }
                }

                dialogError?.let { ErrorBanner(it) }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Role", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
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
                                label = { Text(gateRoleLabel(role)) }
                            )
                        }
                    }
                    if (user.portalUnits.isNotEmpty()) {
                        Text(
                            text = "Changing this user's role keeps their Resident Portal unit binding intact.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                TextField(
                    value = email,
                    onValueChange = { email = it },
                    enabled = !busy,
                    label = { Text("Email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        autoCorrectEnabled = false
                    ),
                    supportingText = if (user.pendingEmail.isNotBlank() && user.pendingEmail != user.email) {
                        { Text("Pending verification: ${user.pendingEmail}") }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                TextField(
                    value = phone,
                    onValueChange = { phone = it },
                    enabled = !busy,
                    label = { Text("Phone number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth()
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
                                        } else if (selectedSsoProviderId.isNullOrBlank() ||
                                            ssoProviders.none { it.id == selectedSsoProviderId }
                                        ) {
                                            selectedSsoProviderId =
                                                ssoProviders.firstOrNull { it.defaultForNew && it.enabled }?.id
                                                    ?: ssoProviders.firstOrNull { it.enabled }?.id
                                                    ?: ssoProviders.first().id
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(idx, USER_SSO_MODE_OPTIONS.size),
                                    border = NO_BORDER,
                                    label = { Text(modeLabel) }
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
                                onExpandedChange = { if (!busy) ssoProviderMenuExpanded = !ssoProviderMenuExpanded }
                            ) {
                                TextField(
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
                                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !busy)
                                )
                                ExposedDropdownMenu(
                                    expanded = ssoProviderMenuExpanded,
                                    onDismissRequest = { ssoProviderMenuExpanded = false }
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
                                            }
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
                                        ssoProviderId = effectiveSsoProviderId.takeIf {
                                            ssoChanged &&
                                                effectiveSsoMode != "off"
                                        }
                                    )
                                )
                            }
                                .onSuccess { reply ->
                                    if (reply.users.isNotEmpty()) onUsersUpdated(reply.users)
                                    onReloadGate()
                                    onMessage(formatGateUserUpdateMessage(user.username, reply))
                                }
                                .onFailure { dialogError = formatGateUserThrowable(it, "Save failed") }
                            busy = false
                        }
                    }
                ) { Text("Save changes") }

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Force password reset", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Leave blank to email a reset link and require a new password on next sign-in, " +
                            "or enter a temporary password to set immediately.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    PasswordOutlinedField(
                        value = tempPassword,
                        onValueChange = { tempPassword = it },
                        label = "Temporary password (optional)",
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        enabled = !busy,
                        onClick = { confirmForceReset = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Force password reset") }
                }

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Multi-factor authentication", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Passkeys: ${user.passkeyCount} · Biometric keys: ${user.biometricKeyCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        enabled = !busy && totalMfa > 0,
                        onClick = { confirmClearMfa = true },
                        modifier = Modifier.fillMaxWidth()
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
                                        .onFailure { dialogError = formatGateUserThrowable(it, "Resend failed") }
                                    busy = false
                                }
                            }
                        ) { Text("Resend invite email") }
                    }
                }

                if (!isSelf) {
                    HorizontalDivider()
                    Button(
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        onClick = { confirmRemove = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Remove user") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GateUserShareForm(
    gatePhone: String,
    api: DoorkingApi,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onUsersUpdated: (List<GateUserDto>) -> Unit,
    onShared: suspend () -> Unit,
    modifier: Modifier = Modifier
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
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth(),
            space = 2.dp
        ) {
            modeOptions.forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = mode == idx,
                    onClick = { mode = idx },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = modeOptions.size),
                    border = NO_BORDER,
                    colors = SegmentedButtonDefaults.colors(
                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        activeBorderColor = Color.Transparent,
                        inactiveBorderColor = Color.Transparent
                    ),
                    label = { Text(label, maxLines = 1) }
                )
            }
        }

        if (mode == 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextField(
                    value = shareUser,
                    onValueChange = { shareUser = it },
                    enabled = !busy,
                    label = { Text("Username or email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    enabled = !busy && shareUser.isNotBlank(),
                    onClick = {
                        busy = true
                        onError(null)
                        scope.launch {
                            try {
                                runCatchingNonFatal {
                                    val res = api.shareGate(gatePhone, ShareGateRequest(shareUser.trim(), shareRole))
                                    if (!res.isSuccessful) {
                                        error(
                                            formatGateUserError(res.errorBody()?.string(), res.code(), "Share failed")
                                        )
                                    }
                                    val body = res.body()
                                    val invited = res.code() == 202 || body?.invited == true
                                    Pair(invited, body?.users.orEmpty())
                                }
                                    .onSuccess { (invited, updatedUsers) ->
                                        shareUser = ""
                                        if (updatedUsers.isNotEmpty()) onUsersUpdated(updatedUsers)
                                        onMessage(
                                            if (invited) {
                                                "Invitation sent — waiting for recipient to accept."
                                            } else {
                                                "Gate shared."
                                            }
                                        )
                                        onShared()
                                    }
                                    .onFailure { onError(formatGateUserThrowable(it, "Share failed")) }
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text("Share") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                createRoles.forEach { r ->
                    FilterChip(
                        selected = shareRole == r,
                        enabled = !busy,
                        onClick = { shareRole = r },
                        label = { Text(gateRoleLabel(r)) }
                    )
                }
            }
        } else {
            TextField(
                value = newUsername,
                onValueChange = { newUsername = it },
                enabled = !busy,
                label = { Text("Username") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            TextField(
                value = newEmail,
                onValueChange = { newEmail = it },
                enabled = !busy,
                label = { Text("Email") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                supportingText = { Text("With an email and no temporary password, an invitation link is emailed.") },
                modifier = Modifier.fillMaxWidth()
            )
            PasswordOutlinedField(
                value = newTempPassword,
                onValueChange = { newTempPassword = it },
                enabled = !busy,
                label = "Temporary password (optional)",
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                createRoles.forEach { r ->
                    FilterChip(
                        selected = newRole == r,
                        enabled = !busy,
                        onClick = { newRole = r },
                        label = { Text(gateRoleLabel(r)) }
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
                                    password = newTempPassword.ifBlank { null }
                                )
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
                                    }
                                )
                            }
                            .onFailure { onError(formatGateUserThrowable(it, "Could not create user")) }
                        busy = false
                    }
                }
            ) {
                Text(if (busy) "Creating…" else "Create user")
            }
        }
    }
}
