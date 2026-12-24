package com.doorking.gate.feature.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateDomainRecordDto
import com.doorking.gate.core.network.GateDomainReply
import com.doorking.gate.core.network.GateDomainVerifyReply
import com.doorking.gate.core.network.GateDomainWriteRequest
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import kotlinx.coroutines.launch

internal data class GateDomainStatusBadge(val label: String, val tone: PillTone)

internal fun gateDomainStatusBadge(record: GateDomainRecordDto?): GateDomainStatusBadge {
    if (record == null || record.domain.isBlank()) {
        return GateDomainStatusBadge("Not configured", PillTone.NEUTRAL)
    }
    if (record.status.equals("verified", ignoreCase = true)) {
        val recordSuffix = when (record.recordType?.lowercase()) {
            "cname" -> " · CNAME"
            "a" -> " · A/AAAA"
            else -> ""
        }
        return GateDomainStatusBadge("Verified · HTTPS active$recordSuffix", PillTone.SUCCESS)
    }
    return GateDomainStatusBadge("Pending DNS", PillTone.WARNING)
}

private val CUSTOM_DOMAIN_IPV4_REGEX = Regex("""^\d+(\.\d+){3}$""")
private val CUSTOM_DOMAIN_LABEL_REGEX = Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$""")
private val CUSTOM_DOMAIN_TLD_ALPHA_REGEX = Regex("""^[a-z]{2,}$""")
private val RESERVED_CUSTOM_DOMAIN_TLDS = setOf(
    "local",
    "localhost",
    "internal",
    "arpa",
    "example",
    "invalid",
    "test"
)

internal fun isValidCustomDomainInput(raw: String): Boolean {
    val trimmed = raw.trim().lowercase()
    if (trimmed.isEmpty()) return false
    if (trimmed.any { it.isWhitespace() || it.code > 0x7F }) return false
    if ("://" in trimmed || '/' in trimmed || ':' in trimmed) return false
    val candidate = trimmed.removeSuffix(".")
    if (candidate.isEmpty() || candidate.length > 253) return false
    if (CUSTOM_DOMAIN_IPV4_REGEX.matches(candidate)) return false
    val labels = candidate.split('.')
    if (labels.size < 2) return false
    if (labels.any { !CUSTOM_DOMAIN_LABEL_REGEX.matches(it) || it.startsWith("xn--") }) return false
    val tld = labels.last()
    if (tld in RESERVED_CUSTOM_DOMAIN_TLDS) return false
    return CUSTOM_DOMAIN_TLD_ALPHA_REGEX.matches(tld)
}

internal fun normalizeCustomDomainInput(raw: String): String {
    val trimmed = raw.trim().lowercase()
    if (trimmed.isEmpty()) return ""
    val withoutScheme = trimmed
        .removePrefix("https://")
        .removePrefix("http://")
    return withoutScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringBefore(':')
        .trimEnd('.')
}

internal fun serverHostMatchesDomain(serverUrl: String, domain: String?): Boolean {
    val normalizedDomain = normalizeCustomDomainInput(domain.orEmpty())
    if (normalizedDomain.isEmpty()) return false
    val serverHost = extractIssuerHost(serverUrl).lowercase().trimEnd('.')
    return serverHost.isNotEmpty() && serverHost == normalizedDomain
}

internal fun shouldConfirmReplaceVerifiedDomain(current: GateDomainRecordDto?, nextDomain: String): Boolean {
    if (current == null || !current.status.equals("verified", ignoreCase = true)) return false
    val existing = normalizeCustomDomainInput(current.domain)
    val candidate = normalizeCustomDomainInput(nextDomain)
    return existing.isNotEmpty() && candidate.isNotEmpty() && existing != candidate
}

internal fun mergeGateDomainVerifyReply(current: GateDomainReply, verify: GateDomainVerifyReply): GateDomainReply {
    val hasExpected = verify.expected.cnameTarget.isNotBlank() ||
        verify.expected.aTargets.isNotEmpty() ||
        !verify.expected.txtName.isNullOrBlank() ||
        !verify.expected.txtValue.isNullOrBlank()
    return GateDomainReply(
        enabled = verify.enabled || current.enabled,
        domain = verify.domain ?: current.domain,
        expected = if (hasExpected) verify.expected else current.expected,
        hubOrigin = verify.hubOrigin ?: current.hubOrigin,
        verifiedGateCount = verify.verifiedGateCount ?: current.verifiedGateCount
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GateCustomDomainSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    serverUrl: String,
    domainReply: GateDomainReply?,
    syncVersion: Int,
    onDomainUpdated: (GateDomainReply) -> Unit,
    onRefreshDomain: suspend () -> Unit,
    onRefreshSso: suspend () -> Unit,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    if (domainReply == null) {
        Text(
            text = "Custom domain configuration is not available on this server.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    if (!domainReply.enabled) {
        Text(
            text = "Custom domains are not enabled on this server.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val savedRecord = domainReply.domain
    val expected = domainReply.expected
    val badge = remember(savedRecord) { gateDomainStatusBadge(savedRecord) }
    val verifiedAtLabel = remember(savedRecord?.verifiedAt) { formatLocalDate(savedRecord?.verifiedAt) }
    val lastCheckedLabel = remember(savedRecord?.lastCheckedAt) { formatLocalDate(savedRecord?.lastCheckedAt) }

    var draftDomain by remember(gatePhone, savedRecord?.domain, syncVersion) {
        mutableStateOf(savedRecord?.domain.orEmpty())
    }
    var saving by remember(gatePhone) { mutableStateOf(false) }
    var verifying by remember(gatePhone) { mutableStateOf(false) }
    var removing by remember(gatePhone) { mutableStateOf(false) }
    var confirmReplaceDomain by remember(gatePhone) { mutableStateOf<String?>(null) }
    var confirmRemove by remember(gatePhone) { mutableStateOf(false) }
    var verifyError by remember(gatePhone, savedRecord?.domain, syncVersion) {
        mutableStateOf<String?>(null)
    }

    val busy = saving || verifying || removing
    val normalizedDraft = remember(draftDomain) { normalizeCustomDomainInput(draftDomain) }
    val normalizedSaved = remember(savedRecord?.domain) { normalizeCustomDomainInput(savedRecord?.domain.orEmpty()) }
    val draftDirty = normalizedDraft != normalizedSaved
    val draftValid = remember(draftDomain) { isValidCustomDomainInput(draftDomain) }
    val connectedMatchesDomain = remember(serverUrl, savedRecord?.domain) {
        serverHostMatchesDomain(serverUrl, savedRecord?.domain)
    }
    val activeError = verifyError
        ?: savedRecord
            ?.takeUnless { it.status.equals("verified", ignoreCase = true) }
            ?.lastError
            ?.takeIf { it.isNotBlank() }

    fun copyDnsValue(label: String, value: String, toast: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        onMessage(toast)
    }

    fun performSave(targetDomain: String) {
        scope.launch {
            saving = true
            verifyError = null
            onError(null)
            val wasVerified = savedRecord?.status.equals("verified", ignoreCase = true)
            runCatchingNonFatal {
                val res = api.setGateDomain(gatePhone, GateDomainWriteRequest(domain = targetDomain))
                if (!res.isSuccessful) {
                    error(res.parseApiError("Save custom domain failed"))
                }
                res.body() ?: error("Empty response saving custom domain")
            }
                .onSuccess { updated ->
                    onDomainUpdated(updated)
                    draftDomain = updated.domain?.domain.orEmpty()
                    onMessage("Custom domain saved. Configure DNS records and tap Verify DNS.")
                    if (wasVerified) {
                        onRefreshSso()
                    }
                }
                .onFailure { err ->
                    onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                }
            saving = false
        }
    }

    val pendingReplace = confirmReplaceDomain
    if (pendingReplace != null && savedRecord != null) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmReplaceDomain = null },
            title = { Text("Replace verified custom domain?") },
            text = {
                val baseText = "Changing from ${savedRecord.domain} to $pendingReplace resets DNS " +
                    "verification until the new domain is verified. Traffic and custom-domain SSO callbacks " +
                    "on ${savedRecord.domain} will stop working."
                val connectedNote = if (connectedMatchesDomain) {
                    "\n\nWarning: This app is currently connected via ${savedRecord.domain}. You may need to sign in again using the server's primary address."
                } else {
                    ""
                }
                Text(baseText + connectedNote)
            },
            confirmButton = {
                Button(
                    enabled = !saving,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmReplaceDomain = null
                        performSave(pendingReplace)
                    }
                ) { Text("Replace") }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { confirmReplaceDomain = null }) { Text("Cancel") }
            }
        )
    }

    if (confirmRemove && savedRecord != null) {
        AlertDialog(
            onDismissRequest = { if (!removing) confirmRemove = false },
            title = { Text("Remove custom domain \"${savedRecord.domain}\"?") },
            text = {
                val baseText = "Removes this custom domain from the gate. HTTPS access, branded sign-in, " +
                    "and custom-domain SSO callback URLs on ${savedRecord.domain} will stop working."
                val connectedNote = if (connectedMatchesDomain) {
                    "\n\nWarning: This app is currently connected via ${savedRecord.domain}. After removing it, you may need to reconnect using the server's primary address."
                } else {
                    ""
                }
                Text(baseText + connectedNote)
            },
            confirmButton = {
                Button(
                    enabled = !removing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            removing = true
                            verifyError = null
                            onError(null)
                            runCatchingNonFatal {
                                val res = api.deleteGateDomain(gatePhone)
                                if (!res.isSuccessful) {
                                    error(res.parseApiError("Failed to remove custom domain"))
                                }
                            }
                                .onSuccess {
                                    onDomainUpdated(
                                        domainReply.copy(
                                            domain = null,
                                            expected = expected.copy(txtName = null, txtValue = null)
                                        )
                                    )
                                    draftDomain = ""
                                    onMessage("Custom domain removed.")
                                    onRefreshDomain()
                                    onRefreshSso()
                                }
                                .onFailure { err ->
                                    onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                                }
                            removing = false
                        }
                    }
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(enabled = !removing, onClick = { confirmRemove = false }) { Text("Cancel") }
            }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(text = badge.label, tone = badge.tone)
            if (savedRecord?.status.equals("verified", ignoreCase = true) && verifiedAtLabel.isNotBlank()) {
                StatusPill(text = "Verified $verifiedAtLabel", tone = PillTone.NEUTRAL)
            } else if (lastCheckedLabel.isNotBlank()) {
                StatusPill(text = "Checked $lastCheckedLabel", tone = PillTone.NEUTRAL)
            }
        }

        if (!expected.requireTxt) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = LocalDoorkingColors.current.warningContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "TXT ownership verification is disabled on this server. " +
                        "DNS checks verify only CNAME or A/AAAA records.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalDoorkingColors.current.onWarningContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        TextField(
            value = draftDomain,
            onValueChange = { draftDomain = it },
            label = { Text("Custom hostname") },
            placeholder = { Text("e.g. gate.yourcommunity.org") },
            singleLine = true,
            enabled = !busy,
            isError = draftDomain.isNotBlank() && !draftValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            supportingText = {
                Text(
                    when {
                        draftDomain.isNotBlank() && !draftValid ->
                            "Enter a valid public domain name (e.g. gate.yourcommunity.org) without https://, ports, or paths."

                        draftDirty && savedRecord != null -> "Save changes before verifying DNS."

                        else -> "Hostname only (no https:// or path)."
                    }
                )
            },
            modifier = Modifier.fillMaxWidth()
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = !busy && draftValid && draftDirty,
                onClick = {
                    if (shouldConfirmReplaceVerifiedDomain(savedRecord, normalizedDraft)) {
                        confirmReplaceDomain = normalizedDraft
                    } else {
                        performSave(normalizedDraft)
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

            if (savedRecord != null) {
                FilledTonalButton(
                    enabled = !busy && !draftDirty,
                    onClick = {
                        scope.launch {
                            verifying = true
                            verifyError = null
                            onError(null)
                            runCatchingNonFatal {
                                val res = api.verifyGateDomain(gatePhone)
                                if (res.isSuccessful) {
                                    res.body() ?: error("Empty response verifying DNS")
                                } else {
                                    val rawErr = res.errorBody()?.string()
                                    val parsed = rawErr?.takeIf { it.isNotBlank() }?.let { raw ->
                                        runCatching {
                                            ApiClientFactory.json.decodeFromString<GateDomainVerifyReply>(raw)
                                        }.getOrNull()
                                    }
                                    if (parsed != null && (!parsed.error.isNullOrBlank() || parsed.domain != null)) {
                                        parsed
                                    } else {
                                        error(
                                            ApiClientFactory.parseApiError(
                                                rawErr,
                                                res.code(),
                                                "DNS verification failed"
                                            )
                                        )
                                    }
                                }
                            }
                                .onSuccess { reply ->
                                    val merged = mergeGateDomainVerifyReply(domainReply, reply)
                                    onDomainUpdated(merged)
                                    if (reply.ok) {
                                        verifyError = null
                                        onMessage("Custom domain verified. HTTPS is now active.")
                                        onRefreshDomain()
                                        onRefreshSso()
                                    } else {
                                        verifyError = reply.error?.takeIf { it.isNotBlank() }
                                            ?: reply.domain?.lastError?.takeIf { it.isNotBlank() }
                                            ?: "DNS verification failed."
                                    }
                                }
                                .onFailure { err ->
                                    verifyError = err.message ?: ApiClientFactory.parseErrorMessage(err)
                                }
                            verifying = false
                        }
                    }
                ) {
                    if (verifying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Verifying…")
                    } else {
                        Text("Verify DNS")
                    }
                }

                OutlinedButton(
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                    onClick = { confirmRemove = true }
                ) {
                    if (removing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Removing…")
                    } else {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Remove")
                    }
                }
            }
        }

        if (activeError != null) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = activeError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        val cleanedATargets = remember(expected.aTargets) {
            expected.aTargets.map { it.trim() }.filter { it.isNotEmpty() }
        }
        val showDnsSetup = savedRecord != null || expected.cnameTarget.isNotBlank() || cleanedATargets.isNotEmpty()
        if (showDnsSetup) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "DNS setup",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = if (cleanedATargets.isNotEmpty() && expected.cnameTarget.isNotBlank()) {
                            "Point your hostname using either the CNAME target or an A/AAAA record below."
                        } else if (cleanedATargets.isNotEmpty()) {
                            "Point your hostname using the A/AAAA record below."
                        } else {
                            "Add a CNAME record pointing your hostname to the target below."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    val dnsRows = buildList {
                        if (expected.cnameTarget.isNotBlank()) {
                            add(
                                Triple(
                                    if (normalizedSaved.isNotEmpty()) {
                                        "CNAME target (for $normalizedSaved)"
                                    } else {
                                        "CNAME target"
                                    },
                                    expected.cnameTarget,
                                    "CNAME target" to "CNAME target copied."
                                )
                            )
                        }
                        cleanedATargets.forEach { targetIp ->
                            val recordKind = if (':' in targetIp) "AAAA target" else "A target"
                            add(
                                Triple(
                                    if (normalizedSaved.isNotEmpty()) {
                                        "$recordKind (for $normalizedSaved)"
                                    } else {
                                        recordKind
                                    },
                                    targetIp,
                                    recordKind to "$recordKind copied."
                                )
                            )
                        }
                        if (expected.requireTxt) {
                            expected.txtName?.takeIf { it.isNotBlank() }?.let { txtName ->
                                add(
                                    Triple(
                                        "TXT record host (_doorking-verify)",
                                        txtName,
                                        "TXT record host" to "TXT host copied."
                                    )
                                )
                            }
                            expected.txtValue?.takeIf { it.isNotBlank() }?.let { txtValue ->
                                add(
                                    Triple(
                                        "TXT record value",
                                        txtValue,
                                        "TXT record value" to "TXT value copied."
                                    )
                                )
                            }
                        }
                    }

                    if (dnsRows.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            dnsRows.forEachIndexed { index, (label, value, copyMeta) ->
                                if (index > 0) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                                CopyableDnsRow(
                                    label = label,
                                    value = value,
                                    onCopy = { copyDnsValue(copyMeta.first, value, copyMeta.second) }
                                )
                            }
                        }
                    }

                    if (
                        expected.requireTxt &&
                        expected.txtName.isNullOrBlank() &&
                        expected.txtValue.isNullOrBlank()
                    ) {
                        Text(
                            text = "Save a hostname above to generate your _doorking-verify TXT ownership record.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Text(
                        text = "Cloudflare users: set proxy status to DNS only (gray cloud) so automatic " +
                            "HTTPS certificates can be issued.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Text(
            text = "Passkeys are bound to each domain — register a passkey on your custom domain after switching.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CopyableDnsRow(label: String, value: String, onCopy: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onCopy)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            )
        }
        IconButton(onClick = onCopy) {
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = "Copy $label",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
