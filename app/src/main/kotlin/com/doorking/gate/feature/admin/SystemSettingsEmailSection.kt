package com.doorking.gate.feature.admin

import android.net.Uri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.network.DormantNoteDto
import com.doorking.gate.core.network.GateEmailSettingsReply
import com.doorking.gate.core.network.GateEmailTestReply
import com.doorking.gate.core.network.GateSmtpWriteRequest
import com.doorking.gate.core.network.UpdateGateEmailRequest
import com.doorking.gate.core.ui.components.DormantValuesNote
import com.doorking.gate.core.ui.components.NO_BORDER
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import kotlinx.coroutines.launch

private val GATE_EMAIL_MODE_OPTIONS = listOf("default" to "Platform default", "smtp" to "Custom SMTP")
private val GATE_EMAIL_PORT_OPTIONS = listOf(
    587 to "587 — STARTTLS (recommended)",
    465 to "465 — SSL/TLS (SMTPS)",
    2525 to "2525 — Alternate STARTTLS",
    25 to "25 — Standard SMTP"
)
private val GATE_EMAIL_SECURITY_OPTIONS = listOf(
    "starttls" to "STARTTLS",
    "smtps" to "SSL/TLS (SMTPS)",
    "auto" to "Auto"
)
private val SMTP_HOST_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$")
private val IPV6_HEXTET_REGEX = Regex("^[0-9A-Fa-f]{1,4}$")

internal data class GateEmailFormState(
    val mode: String = "default",
    val fromName: String = "",
    val replyTo: String = "",
    val host: String = "",
    val port: Int = 587,
    val security: String = "starttls",
    val fromAddress: String = "",
    val username: String = "",
    val password: String = ""
)

internal fun normalizeGateEmailSecurity(raw: String?): String = when (raw?.trim()?.lowercase()) {
    "smtps" -> "smtps"
    "auto" -> "auto"
    else -> "starttls"
}

internal fun defaultEmailSecurityForPort(port: Int, currentSecurity: String): String = when (port) {
    465 -> "smtps"
    587, 2525 -> "starttls"
    else -> normalizeGateEmailSecurity(currentSecurity)
}

private fun isValidIpv4Literal(value: String): Boolean {
    val parts = value.split('.')
    if (parts.size != 4) return false
    return parts.all { part ->
        if (part.isEmpty() || part.length > 3) return false
        if (part.length > 1 && part.startsWith('0')) return false
        val num = part.toIntOrNull() ?: return false
        num in 0..255
    }
}

private fun isValidIpv6Literal(value: String): Boolean {
    if (value.isEmpty() || value.length > 45) return false
    if (value.count { it == ':' } < 2) return false
    if (":::" in value) return false
    val doubleColonParts = value.split("::")
    if (doubleColonParts.size > 2) return false

    val hasCompression = doubleColonParts.size == 2
    val leftTokens = if (doubleColonParts[0].isEmpty()) emptyList() else doubleColonParts[0].split(':')
    val rightTokens = if (!hasCompression || doubleColonParts[1].isEmpty()) {
        emptyList()
    } else {
        doubleColonParts[1].split(':')
    }

    if (leftTokens.any { it.isEmpty() } || rightTokens.any { it.isEmpty() }) return false

    val allTokens = leftTokens + rightTokens
    var groupCount = 0
    allTokens.forEachIndexed { idx, token ->
        val isLast = idx == allTokens.lastIndex
        if (isLast && '.' in token) {
            if (hasCompression && rightTokens.isEmpty()) return false
            if (!isValidIpv4Literal(token)) return false
            groupCount += 2
        } else {
            if (!IPV6_HEXTET_REGEX.matches(token)) return false
            groupCount += 1
        }
    }
    return if (hasCompression) groupCount < 8 else groupCount == 8
}

internal fun isValidSmtpHost(raw: String): Boolean {
    val host = raw.trim()
    if (host.isEmpty() || host.length > 253) return false
    if (host.any { it.isWhitespace() } || '/' in host || '@' in host || '?' in host || '#' in host || '\\' in host) {
        return false
    }
    if (host.startsWith('[') || host.endsWith(']')) {
        if (!host.startsWith('[') || !host.endsWith(']')) return false
        return isValidIpv6Literal(host.substring(1, host.length - 1))
    }
    if (':' in host) {
        return isValidIpv6Literal(host)
    }
    if (".." in host) return false
    return SMTP_HOST_REGEX.matches(host)
}

internal fun gateEmailFormStateFrom(reply: GateEmailSettingsReply?): GateEmailFormState {
    val smtp = reply?.smtp
    return GateEmailFormState(
        mode = if (reply?.mode.equals("smtp", ignoreCase = true)) "smtp" else "default",
        fromName = reply?.fromName.orEmpty(),
        replyTo = reply?.replyTo.orEmpty(),
        host = smtp?.host.orEmpty(),
        port = smtp?.port?.takeIf { it in 1..65535 } ?: 587,
        security = normalizeGateEmailSecurity(smtp?.security),
        fromAddress = smtp?.fromAddress.orEmpty(),
        username = smtp?.username.orEmpty(),
        password = ""
    )
}

internal fun isGateEmailSmtpIdentityChanged(saved: GateEmailSettingsReply?, form: GateEmailFormState): Boolean {
    val smtp = saved?.smtp ?: return false
    if (!smtp.hasPassword) return false
    val savedPort = smtp.port.takeIf { it in 1..65535 } ?: 587
    return !form.host.trim().equals(smtp.host.trim(), ignoreCase = true) ||
        form.port != savedPort ||
        normalizeGateEmailSecurity(form.security) != normalizeGateEmailSecurity(smtp.security) ||
        form.username.trim() != smtp.username.trim()
}

internal fun gateEmailPasswordHelperText(savedHasPassword: Boolean, identityChanged: Boolean): String = when {
    savedHasPassword && identityChanged ->
        "Host, port, security mode, or username changed — re-enter the SMTP password."

    savedHasPassword ->
        "Password saved. Leave blank to keep the existing password."

    else ->
        "Optional only for unauthenticated relays. Stored encrypted on the server."
}

internal fun isGateEmailDirty(saved: GateEmailSettingsReply?, form: GateEmailFormState): Boolean {
    val base = gateEmailFormStateFrom(saved)
    if (form.mode != base.mode) return true
    if (form.fromName.trim() != base.fromName.trim()) return true
    if (form.replyTo.trim() != base.replyTo.trim()) return true
    if (form.mode == "smtp") {
        if (form.host.trim() != base.host.trim()) return true
        if (form.port != base.port) return true
        if (normalizeGateEmailSecurity(form.security) != base.security) return true
        if (form.fromAddress.trim() != base.fromAddress.trim()) return true
        if (form.username.trim() != base.username.trim()) return true
        if (form.password.isNotEmpty()) return true
    }
    return false
}

internal fun isGateEmailFormValid(saved: GateEmailSettingsReply?, form: GateEmailFormState): Boolean {
    val trimmedReplyTo = form.replyTo.trim()
    if (trimmedReplyTo.isNotEmpty() && !ALERT_EMAIL_REGEX.matches(trimmedReplyTo)) return false
    if (form.mode != "smtp") return true
    if (!isValidSmtpHost(form.host)) return false
    if (form.port !in 1..65535) return false
    val trimmedFrom = form.fromAddress.trim()
    if (trimmedFrom.isEmpty() || !ALERT_EMAIL_REGEX.matches(trimmedFrom)) return false
    if (isGateEmailSmtpIdentityChanged(saved, form) &&
        form.username.trim().isNotEmpty() &&
        form.password.isEmpty()
    ) {
        return false
    }
    return true
}

internal fun hasCustomGateEmailSettings(saved: GateEmailSettingsReply?): Boolean {
    if (saved == null) return false
    return saved.mode.equals("smtp", ignoreCase = true) ||
        !saved.fromName.isNullOrBlank() ||
        !saved.replyTo.isNullOrBlank() ||
        saved.smtp != null
}

internal fun canSendTestGateEmail(saved: GateEmailSettingsReply?, form: GateEmailFormState): Boolean {
    if (saved == null) return false
    if (isGateEmailDirty(saved, form)) return false
    val savedIsSmtp = saved.mode.equals("smtp", ignoreCase = true)
    return if (savedIsSmtp) {
        val smtp = saved.smtp
        smtp != null && smtp.host.isNotBlank() && smtp.fromAddress.isNotBlank()
    } else {
        saved.platformEmailEnabled
    }
}

internal fun buildUpdateGateEmailRequest(form: GateEmailFormState): UpdateGateEmailRequest {
    val normalizedMode = if (form.mode.equals("smtp", ignoreCase = true)) "smtp" else "default"
    val smtp = if (normalizedMode == "smtp") {
        GateSmtpWriteRequest(
            host = form.host.trim(),
            port = form.port,
            security = normalizeGateEmailSecurity(form.security),
            username = form.username.trim(),
            password = form.password.takeIf { it.isNotEmpty() },
            fromAddress = form.fromAddress.trim()
        )
    } else {
        null
    }
    return UpdateGateEmailRequest(
        mode = normalizedMode,
        fromName = form.fromName.trim(),
        replyTo = form.replyTo.trim(),
        smtp = smtp
    )
}

internal fun pausedSmtpDormantNote(reply: GateEmailSettingsReply?, formMode: String): DormantNoteDto? {
    val smtp = reply?.smtp ?: return null
    val defaultActive = formMode.equals("default", ignoreCase = true) ||
        reply.mode.equals("default", ignoreCase = true)
    if (!defaultActive) return null
    val summary = listOf(smtp.host.trim(), smtp.fromAddress.trim())
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    val message = if (summary.isNotBlank()) {
        "Saved custom SMTP settings ($summary) are paused while Platform default is active. " +
            "Use Reset to remove them."
    } else {
        "Saved custom SMTP settings are paused while Platform default is active. " +
            "Use Reset to remove them."
    }
    return DormantNoteDto(
        scope = "email",
        code = "MODE_INACTIVE",
        key = "smtp",
        label = "Custom SMTP",
        message = message
    )
}

internal fun emailDormantNotesToDisplay(reply: GateEmailSettingsReply?, formMode: String): List<DormantNoteDto> {
    val local = pausedSmtpDormantNote(reply, formMode)
    val remote = reply?.notes.orEmpty().filterNot { note ->
        local != null && note.code == "MODE_INACTIVE" && note.key == "smtp"
    }
    return buildList {
        if (local != null) add(local)
        addAll(remote)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun GateOutboundEmailSectionContent(
    gatePhone: String,
    emailReply: GateEmailSettingsReply?,
    loading: Boolean,
    saving: Boolean,
    testing: Boolean,
    testResult: GateEmailTestReply?,
    syncVersion: Int,
    onSave: suspend (UpdateGateEmailRequest) -> Boolean,
    onDelete: suspend () -> Boolean,
    onTest: suspend () -> Unit,
    onClearTestResult: () -> Unit
) {
    val scope = rememberCoroutineScope()

    if (emailReply == null) {
        if (loading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = "Loading outbound email settings…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Text(
                text = "Outbound email configuration is not available on this server.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    var form by remember(gatePhone, syncVersion) { mutableStateOf(gateEmailFormStateFrom(emailReply)) }
    var portExpanded by remember(gatePhone) { mutableStateOf(false) }
    var securityExpanded by remember(gatePhone) { mutableStateOf(false) }
    var confirmReset by remember(gatePhone) { mutableStateOf(false) }

    val busy = loading || saving || testing
    val savedIsSmtp = emailReply.mode.equals("smtp", ignoreCase = true)
    val savedHasPassword = emailReply.smtp?.hasPassword == true
    val isTested = !emailReply.testedAt.isNullOrBlank()
    val testedAtLabel = remember(emailReply.testedAt) { formatLocalDate(emailReply.testedAt) }
    val updatedAtLabel = remember(emailReply.updatedAt) { formatLocalDate(emailReply.updatedAt) }
    val identityChanged = remember(emailReply, form.host, form.port, form.security, form.username) {
        isGateEmailSmtpIdentityChanged(emailReply, form)
    }
    val formDirty = remember(emailReply, form) { isGateEmailDirty(emailReply, form) }
    val formValid = remember(emailReply, form) { isGateEmailFormValid(emailReply, form) }
    val canTest = remember(emailReply, form) { canSendTestGateEmail(emailReply, form) }
    val hasCustom = remember(emailReply) { hasCustomGateEmailSettings(emailReply) }

    val replyToTrimmed = form.replyTo.trim()
    val replyToInvalid = replyToTrimmed.isNotEmpty() && !ALERT_EMAIL_REGEX.matches(replyToTrimmed)
    val hostInvalid = form.mode == "smtp" && form.host.isNotBlank() && !isValidSmtpHost(form.host)
    val fromTrimmed = form.fromAddress.trim()
    val fromInvalid = form.mode == "smtp" && fromTrimmed.isNotEmpty() && !ALERT_EMAIL_REGEX.matches(fromTrimmed)
    val passwordRequiredNow =
        savedHasPassword && identityChanged && form.username.trim().isNotEmpty() && form.password.isEmpty()

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmReset = false },
            title = { Text("Reset outbound email to default?") },
            text = {
                Text(
                    "Removes custom SMTP credentials, From Name, and Reply-To settings for this gate and reverts to the platform default sender."
                )
            },
            confirmButton = {
                Button(
                    enabled = !saving,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmReset = false
                        scope.launch { onDelete() }
                    }
                ) { Text("Reset to Default") }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { confirmReset = false }) { Text("Cancel") }
            }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(
                text = if (savedIsSmtp) "Custom SMTP" else "Platform Default",
                tone = if (savedIsSmtp) PillTone.PRIMARY else PillTone.NEUTRAL
            )
            StatusPill(
                text = if (isTested) "Tested" else "Not tested",
                tone = when {
                    isTested -> PillTone.SUCCESS
                    savedIsSmtp -> PillTone.WARNING
                    else -> PillTone.NEUTRAL
                }
            )
            if (!emailReply.platformEmailEnabled && !savedIsSmtp) {
                StatusPill(text = "Platform email off", tone = PillTone.WARNING)
            }
        }

        if (testedAtLabel.isNotBlank() || updatedAtLabel.isNotBlank()) {
            val metaParts = buildList {
                if (testedAtLabel.isNotBlank()) add("Last tested $testedAtLabel")
                if (updatedAtLabel.isNotBlank()) {
                    val by = emailReply.updatedBy?.takeIf { it.isNotBlank() }
                    add(if (by != null) "Updated $updatedAtLabel by $by" else "Updated $updatedAtLabel")
                }
            }
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth(),
            space = 2.dp
        ) {
            GATE_EMAIL_MODE_OPTIONS.forEachIndexed { idx, (modeKey, modeLabel) ->
                SegmentedButton(
                    selected = form.mode == modeKey,
                    enabled = !busy,
                    onClick = {
                        if (form.mode != modeKey) {
                            form = form.copy(mode = modeKey)
                            onClearTestResult()
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = GATE_EMAIL_MODE_OPTIONS.size),
                    border = NO_BORDER,
                    colors = SegmentedButtonDefaults.colors(
                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        activeBorderColor = Color.Transparent,
                        inactiveBorderColor = Color.Transparent
                    ),
                    label = { Text(modeLabel, maxLines = 1) }
                )
            }
        }

        val emailDormantNotes = remember(emailReply, form.mode) {
            emailDormantNotesToDisplay(emailReply, form.mode)
        }
        DormantValuesNote(notes = emailDormantNotes)

        if (form.mode == "default") {
            if (!emailReply.platformEmailEnabled) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = LocalDoorkingColors.current.warningContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Platform outbound email is not enabled on this server. " +
                            "Switch to Custom SMTP to send invites and alerts from this gate.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalDoorkingColors.current.onWarningContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            } else {
                val platformFrom = emailReply.platformFromAddress?.takeIf { it.isNotBlank() }
                if (platformFrom != null) {
                    Text(
                        text = "Platform sender: $platformFrom",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        TextField(
            value = form.fromName,
            onValueChange = { form = form.copy(fromName = it) },
            label = { Text("From Name") },
            placeholder = { Text("e.g. Community Gate") },
            singleLine = true,
            enabled = !busy,
            supportingText = { Text("Optional display name shown in recipients' inboxes.") },
            modifier = Modifier.fillMaxWidth()
        )

        TextField(
            value = form.replyTo,
            onValueChange = { form = form.copy(replyTo = it) },
            label = { Text("Reply-To Email") },
            placeholder = { Text("e.g. board@example.org") },
            singleLine = true,
            enabled = !busy,
            isError = replyToInvalid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
            supportingText = {
                Text(
                    if (replyToInvalid) {
                        "Enter a valid email address."
                    } else {
                        "Optional address where replies are directed."
                    }
                )
            },
            modifier = Modifier.fillMaxWidth()
        )

        if (form.mode == "smtp") {
            HorizontalDivider()
            Text("SMTP Server", style = MaterialTheme.typography.titleSmall)

            TextField(
                value = form.host,
                onValueChange = { form = form.copy(host = it) },
                label = { Text("SMTP Host") },
                placeholder = { Text("e.g. smtp.gmail.com") },
                singleLine = true,
                enabled = !busy,
                isError = hostInvalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                supportingText = if (hostInvalid) {
                    { Text("Enter a hostname or IP address only (no scheme, port, or spaces).") }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth()
            )

            val portDisplayLabel = GATE_EMAIL_PORT_OPTIONS
                .firstOrNull { it.first == form.port }
                ?.second
                ?: form.port.toString()
            ExposedDropdownMenuBox(
                expanded = portExpanded,
                onExpandedChange = { if (!busy) portExpanded = !portExpanded }
            ) {
                TextField(
                    value = portDisplayLabel,
                    onValueChange = {},
                    readOnly = true,
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("Port") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = portExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !busy)
                )
                ExposedDropdownMenu(
                    expanded = portExpanded,
                    onDismissRequest = { portExpanded = false }
                ) {
                    GATE_EMAIL_PORT_OPTIONS.forEach { (portVal, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                val nextSecurity = defaultEmailSecurityForPort(portVal, form.security)
                                form = form.copy(port = portVal, security = nextSecurity)
                                portExpanded = false
                            }
                        )
                    }
                }
            }

            val securityDisplayLabel = GATE_EMAIL_SECURITY_OPTIONS
                .firstOrNull { it.first == form.security }
                ?.second
                ?: "STARTTLS"
            ExposedDropdownMenuBox(
                expanded = securityExpanded,
                onExpandedChange = { if (!busy) securityExpanded = !securityExpanded }
            ) {
                TextField(
                    value = securityDisplayLabel,
                    onValueChange = {},
                    readOnly = true,
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("Security") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = securityExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !busy)
                )
                ExposedDropdownMenu(
                    expanded = securityExpanded,
                    onDismissRequest = { securityExpanded = false }
                ) {
                    GATE_EMAIL_SECURITY_OPTIONS.forEach { (secKey, secLabel) ->
                        DropdownMenuItem(
                            text = { Text(secLabel) },
                            onClick = {
                                form = form.copy(security = secKey)
                                securityExpanded = false
                            }
                        )
                    }
                }
            }

            TextField(
                value = form.fromAddress,
                onValueChange = { form = form.copy(fromAddress = it) },
                label = { Text("From Email Address") },
                placeholder = { Text("e.g. gate@example.org") },
                singleLine = true,
                enabled = !busy,
                isError = fromInvalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                supportingText = {
                    Text(
                        if (fromInvalid) {
                            "Enter a valid email address."
                        } else {
                            "Required sender address authorized by your SMTP server."
                        }
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )

            TextField(
                value = form.username,
                onValueChange = { form = form.copy(username = it) },
                label = { Text("SMTP Username") },
                placeholder = { Text("e.g. gate@example.org") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PasswordOutlinedField(
                    value = form.password,
                    onValueChange = { form = form.copy(password = it) },
                    label = "SMTP Password",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = gateEmailPasswordHelperText(
                        savedHasPassword = savedHasPassword,
                        identityChanged = identityChanged
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (passwordRequiredNow) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = !busy && formValid && formDirty,
                onClick = {
                    scope.launch {
                        val savedOk = onSave(buildUpdateGateEmailRequest(form))
                        if (savedOk) {
                            form = form.copy(password = "")
                        }
                    }
                }
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Saving…")
                } else {
                    Text("Save")
                }
            }

            FilledTonalButton(
                enabled = !busy && canTest,
                onClick = {
                    scope.launch { onTest() }
                }
            ) {
                if (testing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Testing…")
                } else {
                    Text("Send Test Email")
                }
            }

            if (hasCustom) {
                OutlinedButton(
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                    onClick = { confirmReset = true }
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reset to Default")
                }
            }
        }

        if (formDirty && !busy) {
            Text(
                text = "Save changes before sending a test email.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (testResult != null) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = if (testResult.ok) {
                    LocalDoorkingColors.current.successContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                val resultText = if (testResult.ok) {
                    val modeText = if (testResult.mode.equals("smtp", ignoreCase = true)) {
                        "Custom SMTP"
                    } else {
                        "Platform Default"
                    }
                    val dest = testResult.sentTo?.takeIf { it.isNotBlank() }
                    val testedTime = formatLocalDate(testResult.testedAt)
                    buildString {
                        append(
                            if (dest !=
                                null
                            ) {
                                "Test email sent to $dest via $modeText."
                            } else {
                                "Test email sent via $modeText."
                            }
                        )
                        if (testedTime.isNotBlank()) append(" ($testedTime)")
                    }
                } else {
                    testResult.error?.takeIf { it.isNotBlank() } ?: "Test email failed."
                }
                Text(
                    text = resultText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (testResult.ok) {
                        LocalDoorkingColors.current.onSuccessContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}
