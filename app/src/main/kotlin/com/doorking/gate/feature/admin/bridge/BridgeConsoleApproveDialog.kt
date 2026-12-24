package com.doorking.gate.feature.admin.bridge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BridgeConsoleAuthApproveReply
import com.doorking.gate.core.network.BridgeConsoleAuthApproveRequest
import com.doorking.gate.core.network.BridgeConsoleAuthInfo
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.formatBoardVariant
import com.doorking.gate.core.network.normalizeConsoleAuthCode
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import kotlinx.coroutines.launch

/**
 * Staff/admin approval dialog (`AC-33`) for `login` on a Serial Bridge's USB-C UART0 console.
 * Usable both from [GateBridgesSectionContent] and from the root [MainActivity] deep-link host.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BridgeConsoleApproveDialog(
    initialCode: String = "",
    codeFromLink: Boolean = false,
    api: DoorkingApi,
    availableGates: List<GateInfoDto> = emptyList(),
    defaultGatePhone: String? = null,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var codeInput by remember(initialCode) { mutableStateOf(formatClaimCodeInput(initialCode)) }
    var lookupCode by remember(initialCode) { mutableStateOf("") }
    var info by remember(initialCode) { mutableStateOf<BridgeConsoleAuthInfo?>(null) }
    var bridgeName by remember(initialCode) { mutableStateOf("") }
    var gates by remember(availableGates) { mutableStateOf(availableGates) }
    var selectedGatePhone by remember(defaultGatePhone) { mutableStateOf(defaultGatePhone) }
    var gateMenuExpanded by remember { mutableStateOf(false) }
    // A code that arrived in a link must be confirmed against the bridge's own console before approving.
    var codeConfirmed by remember(initialCode) { mutableStateOf(!codeFromLink) }
    // The server only accepts a gate the user administers, so editors are not offered.
    val adminGates = remember(gates) { gates.filter { it.role.equals("admin", ignoreCase = true) } }
    var loading by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<BridgeConsoleAuthApproveReply?>(null) }

    suspend fun lookup(raw: String) {
        val normalized = normalizeConsoleAuthCode(raw) ?: return
        loading = true
        error = null
        result = null
        runCatchingNonFatal {
            api.getBridgeConsoleAuth(normalized)
        }.onSuccess { reply ->
            info = reply
            lookupCode = reply.code.ifBlank { normalized }
            if (bridgeName.isBlank() && !reply.deviceName.isNullOrBlank()) {
                bridgeName = reply.deviceName.orEmpty()
            }
            if (selectedGatePhone.isNullOrBlank() && !reply.gatePhone.isNullOrBlank()) {
                selectedGatePhone = reply.gatePhone
            }
        }.onFailure { err ->
            info = null
            error = formatBridgeAdminError(err)
        }
        loading = false
    }

    LaunchedEffect(Unit) {
        if (gates.isEmpty()) {
            val loaded = runCatchingNonFatal {
                api.listGates().gates.filter { !it.role.equals("resident", ignoreCase = true) }
            }.getOrNull()
            if (!loaded.isNullOrEmpty()) {
                gates = loaded
            }
        }
    }

    LaunchedEffect(initialCode) {
        val normalized = normalizeConsoleAuthCode(initialCode)
        if (normalized != null) {
            codeInput = normalized
            lookup(normalized)
        }
    }

    fun submitDecision(approve: Boolean) {
        val currentInfo = info ?: return
        if (submitting) return
        val targetCode = lookupCode.ifBlank { currentInfo.code }
        if (targetCode.isBlank()) return
        scope.launch {
            submitting = true
            error = null
            val trimmedName = bridgeName.trim().takeIf { approve && !currentInfo.linked && it.isNotEmpty() }
            val chosenGate = selectedGatePhone?.takeIf { approve && it.isNotBlank() }
            runCatchingNonFatal {
                api.approveBridgeConsoleAuth(
                    targetCode,
                    BridgeConsoleAuthApproveRequest(
                        approve = approve,
                        gatePhone = chosenGate,
                        name = trimmedName
                    )
                )
            }.onSuccess { reply ->
                result = reply
                info = currentInfo.copy(status = reply.status)
                val toast = when {
                    reply.status == "approved" && reply.claimed == true ->
                        "Bridge claimed and console login approved (${reply.gatesSent} gate(s) sent)."

                    reply.status == "approved" ->
                        "Console login approved (${reply.gatesSent} gate(s) sent)."

                    else -> "Console login denied."
                }
                onMessage(toast)
            }.onFailure { err ->
                error = formatBridgeAdminError(err)
            }
            submitting = false
        }
    }

    val isPending = info?.status == "pending" && result == null
    val canLookup = normalizeConsoleAuthCode(codeInput) != null && !loading && !submitting

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text("Approve Bridge Console Sign-In") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Enter the 8-character code shown on the bridge's USB-C console to approve gate selection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextField(
                        value = codeInput,
                        onValueChange = { codeInput = formatClaimCodeInput(it) },
                        label = { Text("Console code") },
                        placeholder = { Text("XXXX-XXXX") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        enabled = !submitting,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            autoCorrectEnabled = false
                        )
                    )
                    OutlinedButton(
                        enabled = canLookup,
                        onClick = { scope.launch { lookup(codeInput) } }
                    ) {
                        if (loading) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Look up")
                        }
                    }
                }

                error?.let { ErrorBanner(it) }

                result?.let { reply ->
                    val approved = reply.status == "approved"
                    Surface(
                        color = if (approved) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = when {
                                approved && reply.claimed == true ->
                                    "Bridge claimed and console login approved (${reply.gatesSent} gate(s) sent to the console menu)."

                                approved ->
                                    "Console login approved (${reply.gatesSent} gate(s) sent to the console menu)."

                                else -> "Console login denied."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                info?.let { item ->
                    BubbleCard {
                        Text(
                            text = item.deviceId,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StatusPill(formatBoardVariant(item.boardVariant), tone = PillTone.NEUTRAL)
                            StatusPill(
                                if (item.linked) "Linked" else "Unlinked",
                                tone = if (item.linked) PillTone.SUCCESS else PillTone.WARNING
                            )
                            StatusPill(
                                item.status.replaceFirstChar { it.uppercase() },
                                tone = when (item.status) {
                                    "pending" -> PillTone.PRIMARY
                                    "approved" -> PillTone.SUCCESS
                                    else -> PillTone.NEUTRAL
                                }
                            )
                        }
                        val meta = buildList {
                            item.deviceName?.takeIf { it.isNotBlank() }?.let { add("Name: $it") }
                            item.gatePhone?.takeIf { it.isNotBlank() }?.let { add("Current gate: $it") }
                            if (item.expiresAt.isNotBlank()) add("Expires: ${item.expiresAt}")
                        }.joinToString(" · ")
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (!item.linked && isPending) {
                            Text(
                                "This bridge is not yet linked to an account. Approving will claim it to your account and send your admin gates to the bridge's console menu.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextField(
                                value = bridgeName,
                                onValueChange = { bridgeName = it.take(BRIDGE_NAME_MAX) },
                                label = { Text("Bridge name (optional)") },
                                placeholder = { Text("Main Gate Bridge") },
                                singleLine = true,
                                enabled = !submitting,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (isPending && adminGates.isNotEmpty()) {
                            // An unlinked bridge with no choice is claimed to the first admin gate; a linked one lets the console pick.
                            val unassignedLabel = if (item.linked) {
                                "Console menu (choose on bridge)"
                            } else {
                                "First admin gate (${adminGates.first().let {
                                    it.siteName.ifBlank { it.phoneNumber }
                                }})"
                            }
                            val selectedLabel = adminGates
                                .firstOrNull { it.phoneNumber == selectedGatePhone }
                                ?.let { "${it.siteName.ifBlank { it.phoneNumber }} (${it.phoneNumber})" }
                                ?: unassignedLabel
                            ExposedDropdownMenuBox(
                                expanded = gateMenuExpanded,
                                onExpandedChange = { if (!submitting) gateMenuExpanded = !gateMenuExpanded }
                            ) {
                                TextField(
                                    value = selectedLabel,
                                    onValueChange = {},
                                    readOnly = true,
                                    enabled = !submitting,
                                    label = { Text("Assign to gate (optional)") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = gateMenuExpanded)
                                    },
                                    modifier = Modifier
                                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                        .fillMaxWidth()
                                )
                                ExposedDropdownMenu(
                                    expanded = gateMenuExpanded,
                                    onDismissRequest = { gateMenuExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(unassignedLabel) },
                                        onClick = {
                                            selectedGatePhone = null
                                            gateMenuExpanded = false
                                        }
                                    )
                                    adminGates.forEach { gate ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    "${gate.siteName.ifBlank {
                                                        gate.phoneNumber
                                                    }} (${gate.phoneNumber})"
                                                )
                                            },
                                            onClick = {
                                                selectedGatePhone = gate.phoneNumber
                                                gateMenuExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        if (isPending && codeFromLink) {
                            Text(
                                "You opened this from a link. Only approve a code that is showing on the bridge's own USB-C console right now.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = codeConfirmed,
                                    onCheckedChange = { codeConfirmed = it },
                                    enabled = !submitting
                                )
                                Text(
                                    "The code on the bridge console matches",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        if (isPending) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    enabled = !submitting && codeConfirmed,
                                    onClick = { submitDecision(approve = true) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (submitting) "Sending…" else "Approve")
                                }
                                OutlinedButton(
                                    enabled = !submitting,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    ),
                                    onClick = { submitDecision(approve = false) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Deny")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
