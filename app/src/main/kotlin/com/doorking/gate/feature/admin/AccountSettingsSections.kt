package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ALERT_CATEGORY_META
import com.doorking.gate.core.network.AlertChannelPref
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ChangePasswordRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.PasskeyApprovalCodeReply
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.feature.auth.validateNewPassword
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Composable
internal fun PasskeyApprovalCodeCard(
    approval: PasskeyApprovalCodeReply,
    serverUrl: String,
    onCopy: (label: String, value: String, feedback: String) -> Unit
) {
    val formattedCode = remember(approval.code) {
        val clean = approval.code.trim()
        if (clean.length == 8) "${clean.substring(0, 4)}-${clean.substring(4)}" else clean
    }
    val approvalUrl = remember(serverUrl, approval.code) {
        "${serverUrl.trimEnd('/')}/#approve=${approval.code.trim()}"
    }
    val initialSeconds = remember(approval.code, approval.expiresAt, approval.expiresIn) {
        val fromExpiresAt = approval.expiresAt?.let { raw ->
            runCatchingNonFatal {
                Duration.between(Instant.now(), Instant.parse(raw)).seconds.toInt().coerceAtLeast(0)
            }.getOrNull()
        }
        fromExpiresAt ?: approval.expiresIn.coerceAtLeast(0)
    }
    var secondsLeft by remember(approval.code, approval.expiresAt, approval.expiresIn) {
        mutableIntStateOf(initialSeconds)
    }

    LaunchedEffect(approval.code, approval.expiresAt, approval.expiresIn) {
        secondsLeft = initialSeconds
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft -= 1
        }
    }

    val expiryLabel = if (secondsLeft > 0) {
        val mins = secondsLeft / 60
        val secs = secondsLeft % 60
        "Expires in %d:%02d".format(mins, secs)
    } else {
        "Code expired"
    }

    BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "One-time approval code",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formattedCode,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
            StatusPill(
                text = expiryLabel,
                tone = if (secondsLeft > 0) PillTone.PRIMARY else PillTone.WARNING
            )
        }
        Text(
            text = "Sign in on your other device and enter this code under User Settings → Passkeys, " +
                "or open the approval link below.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = { onCopy("Passkey Approval Code", formattedCode, "Approval code copied.") },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Copy code")
            }
            OutlinedButton(
                onClick = { onCopy("Passkey Approval Link", approvalUrl, "Approval link copied.") },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Copy link")
            }
        }
    }
}

@Composable
internal fun AccountEmailSection(
    confirmedEmail: String,
    pendingEmail: String,
    syncVersion: Int,
    api: DoorkingApi,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onSaved: suspend () -> Unit
) {
    val initialEmail = pendingEmail.ifBlank { confirmedEmail }
    var email by remember(initialEmail, syncVersion) { mutableStateOf(initialEmail) }
    var emailPassword by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val emailTrimmed = email.trim().lowercase()
    val emailChanged = emailTrimmed != confirmedEmail.lowercase() &&
        emailTrimmed != pendingEmail.lowercase()

    SectionCard(
        title = "Email",
        tonal = true,
        trailing = {
            when {
                pendingEmail.isNotBlank() -> StatusPill("Pending", tone = PillTone.WARNING)
                confirmedEmail.isNotBlank() -> StatusPill("Confirmed", tone = PillTone.SUCCESS)
                else -> Unit
            }
        }
    ) {
        Text(
            text = "Used for password resets, security alerts, and notifications.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (confirmedEmail.isNotBlank()) {
            Text("Confirmed: $confirmedEmail", style = MaterialTheme.typography.bodySmall)
        }
        if (pendingEmail.isNotBlank()) {
            Text(
                "Waiting for confirmation: $pendingEmail",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            var resending by remember { mutableStateOf(false) }
            FilledTonalButton(
                enabled = !resending,
                onClick = {
                    if (resending) return@FilledTonalButton
                    resending = true
                    scope.launch {
                        runCatchingNonFatal {
                            api.resendEmailVerification()
                        }
                            .onSuccess { onMessage("Confirmation link sent again.") }
                            .onFailure { onError(ApiClientFactory.parseErrorMessage(it)) }
                        resending = false
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.MarkEmailRead, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Send confirmation link again")
            }
        }
        TextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email address") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth()
        )
        if (emailChanged) {
            PasswordOutlinedField(
                value = emailPassword,
                onValueChange = { emailPassword = it },
                label = "Current password to confirm email change",
                modifier = Modifier.fillMaxWidth()
            )
        }
        var savingEmail by remember { mutableStateOf(false) }
        Button(
            enabled = !savingEmail && emailChanged,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (savingEmail) return@Button
                savingEmail = true
                onError(null)
                scope.launch {
                    val body = buildJsonObject {
                        put("email", JsonPrimitive(emailTrimmed))
                        if (emailPassword.isNotBlank()) put("password", JsonPrimitive(emailPassword))
                    }
                    runCatchingNonFatal {
                        api.updateMe(body)
                    }
                        .onSuccess { updated ->
                            emailPassword = ""
                            val msg = updated.warning?.takeIf { it.isNotBlank() }
                                ?: if (emailTrimmed.isBlank()) {
                                    "Email removed."
                                } else {
                                    "Saved. Check $emailTrimmed to confirm."
                                }
                            onMessage(msg)
                            onSaved()
                        }
                        .onFailure { onError(ApiClientFactory.parseErrorMessage(it)) }
                    savingEmail = false
                }
            }
        ) { Text(if (savingEmail) "Saving…" else "Save email") }
    }
}

@Composable
internal fun AccountPhoneSection(
    savedPhone: String,
    syncVersion: Int,
    hasLinkedUnits: Boolean,
    api: DoorkingApi,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onSaved: suspend () -> Unit
) {
    var phone by remember(savedPhone, syncVersion) { mutableStateOf(savedPhone) }
    var savingPhone by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    SectionCard(title = if (hasLinkedUnits) "Call-box phone number" else "Phone", tonal = true) {
        Text(
            text = if (hasLinkedUnits) {
                "Linked to your gate directory listing. Updating your 10-digit US/Canada number here updates your unit's call-box number and syncs to the gate on the next send."
            } else {
                "Optional contact number visible to gate administrators."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = phone,
                onValueChange = { phone = it },
                label = { Text("Phone number") },
                placeholder = { Text("(214) 555-0100") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.weight(1f)
            )
            Button(
                enabled = !savingPhone,
                onClick = {
                    if (savingPhone) return@Button
                    savingPhone = true
                    onError(null)
                    scope.launch {
                        val body = buildJsonObject { put("phone", JsonPrimitive(phone.trim())) }
                        runCatchingNonFatal {
                            api.updateMe(body)
                        }
                            .onSuccess { updated ->
                                val units = updated.gatePhoneSync?.updatedUnits.orEmpty()
                                val msg = if (units.isNotEmpty()) {
                                    "Saved & updated call-box unit ${units.joinToString(", ") { "#$it" }}."
                                } else {
                                    "Phone saved."
                                }
                                onMessage(msg)
                                onSaved()
                            }
                            .onFailure { onError(ApiClientFactory.parseErrorMessage(it)) }
                        savingPhone = false
                    }
                }
            ) { Text(if (savingPhone) "Saving…" else "Save") }
        }
    }
}

@Composable
internal fun AccountPasswordSection(api: DoorkingApi, onError: (String?) -> Unit, onMessage: (String) -> Unit) {
    var currentPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }
    var showPasswords by remember { mutableStateOf(false) }
    var savingPassword by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    SectionCard(title = "Change Password", tonal = true) {
        PasswordOutlinedField(
            value = currentPw,
            onValueChange = { currentPw = it },
            label = "Current password",
            visible = showPasswords,
            onToggleVisibility = { showPasswords = !showPasswords },
            modifier = Modifier.fillMaxWidth()
        )
        PasswordOutlinedField(
            value = newPw,
            onValueChange = { newPw = it },
            label = "New password (12+ chars)",
            visible = showPasswords,
            showVisibilityToggle = false,
            modifier = Modifier.fillMaxWidth()
        )
        PasswordOutlinedField(
            value = confirmPw,
            onValueChange = { confirmPw = it },
            label = "Confirm new password",
            visible = showPasswords,
            showVisibilityToggle = false,
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            enabled = !savingPassword && currentPw.isNotBlank() && newPw.isNotBlank() && confirmPw.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (savingPassword) return@Button
                val problem = validateNewPassword(newPw, confirmPw)
                if (problem != null) {
                    onError(problem)
                    return@Button
                }
                savingPassword = true
                onError(null)
                scope.launch {
                    runCatchingNonFatal {
                        api.changePassword(ChangePasswordRequest(currentPw, newPw))
                    }
                        .onSuccess {
                            currentPw = ""
                            newPw = ""
                            confirmPw = ""
                            onMessage("Password updated.")
                        }
                        .onFailure { onError(ApiClientFactory.parseErrorMessage(it)) }
                    savingPassword = false
                }
            }
        ) { Text(if (savingPassword) "Updating…" else "Update password") }
    }
}

@Composable
internal fun GateAlertPrefsSection(
    alertPrefs: Map<String, AlertChannelPref>,
    onChange: (categoryKey: String, next: AlertChannelPref) -> Unit
) {
    HorizontalDivider()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Gate alerts",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "Email",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(56.dp)
        )
        Text(
            text = "Push",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(56.dp)
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ALERT_CATEGORY_META.forEach { meta ->
            val pref = alertPrefs[meta.key] ?: AlertChannelPref()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = meta.label,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = meta.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = pref.email,
                    onCheckedChange = { onChange(meta.key, pref.copy(email = it)) },
                    modifier = Modifier
                        .width(56.dp)
                        .semantics { contentDescription = "${meta.label} email alerts" }
                )
                Switch(
                    checked = pref.push,
                    onCheckedChange = { onChange(meta.key, pref.copy(push = it)) },
                    modifier = Modifier
                        .width(56.dp)
                        .semantics { contentDescription = "${meta.label} push alerts" }
                )
            }
        }
    }
}
