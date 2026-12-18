package com.doorking.gate.feature.admin.bridge

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BRIDGE_LOG_LEVELS
import com.doorking.gate.core.network.BRIDGE_LOG_TAG_PRESETS
import com.doorking.gate.core.network.BridgeAdminConfig
import com.doorking.gate.core.network.BridgeAdminConfigUpdate
import com.doorking.gate.core.network.buildBridgeConfigDiff
import com.doorking.gate.core.network.configDiffNeedsRestart
import com.doorking.gate.core.network.isEmpty
import com.doorking.gate.core.network.validateBridgeConfigDraft
import com.doorking.gate.core.network.validateLogLevelTag
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ETH_PHY_OPTIONS: List<Pair<Int, String>> = listOf(
    0 to "Auto",
    1 to "100M Full",
    2 to "100M Half",
    3 to "10M Full",
    4 to "10M Half",
)

private val NET_MODE_OPTIONS: List<Pair<String, String>> = listOf(
    "dhcp" to "DHCP",
    "static" to "Static IPv4",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BridgeNetworkTabContent(
    state: BridgeAdminUiState,
    onUpdateDraft: ((BridgeAdminConfig) -> BridgeAdminConfig) -> Unit,
    onMdnsOverrideChange: (Boolean) -> Unit,
    onToggleBle: (Boolean) -> Unit,
    onSaveConfig: () -> Unit,
    onReloadConfig: () -> Unit,
) {
    var confirmRestartSave by remember { mutableStateOf(false) }

    state.trial?.takeIf { it.status == "pending" }?.let { trial ->
        BubbleCard {
            Text(
                text = "300 s auto-revert trial in progress${trial.remainingS?.let { " (${it}s remaining)" }.orEmpty()}…",
                style = MaterialTheme.typography.bodySmall,
            )
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }

    if (state.configLoading && state.configDraft == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }

    val baseline = state.config
    val draft = state.configDraft
    if (baseline != null && draft != null) {
        val errors = remember(draft) { validateBridgeConfigDraft(draft) }
        val diff = remember(baseline, draft) { buildBridgeConfigDiff(baseline, draft) }
        val hasChanges = !diff.isEmpty()
        val hasErrors = errors.isNotEmpty()
        val needsRestart = configDiffNeedsRestart(diff)
        val editable = !state.writesDisabled && !state.configSaving

        OutlinedTextField(
            value = draft.hostname,
            onValueChange = { next -> onUpdateDraft { it.copy(hostname = next) } },
            label = { Text("Hostname") },
            enabled = editable,
            isError = "hostname" in errors,
            supportingText = errors["hostname"]?.let { msg -> { Text(msg) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        BridgeDropdownField(
            label = "Network mode",
            selectedLabel = NET_MODE_OPTIONS.firstOrNull { it.first == draft.netMode }?.second ?: draft.netMode,
            options = NET_MODE_OPTIONS,
            optionLabel = { it.second },
            enabled = editable,
            onSelect = { opt -> onUpdateDraft { it.copy(netMode = opt.first) } },
        )

        BridgeDropdownField(
            label = "Ethernet PHY mode",
            selectedLabel = ETH_PHY_OPTIONS.firstOrNull { it.first == (draft.ethPhyMode ?: 0) }?.second ?: "Auto",
            options = ETH_PHY_OPTIONS,
            optionLabel = { it.second },
            enabled = editable,
            isError = "ethPhyMode" in errors,
            supportingText = errors["ethPhyMode"],
            onSelect = { opt -> onUpdateDraft { it.copy(ethPhyMode = opt.first) } },
        )

        OutlinedTextField(
            value = draft.serverUrl,
            onValueChange = { next -> onUpdateDraft { it.copy(serverUrl = next) } },
            label = { Text("Server URL (wss://)") },
            enabled = editable,
            isError = "serverUrl" in errors,
            supportingText = errors["serverUrl"]?.let { msg -> { Text(msg) } },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )

        if (draft.netMode == "static") {
            OutlinedTextField(
                value = draft.ip,
                onValueChange = { next -> onUpdateDraft { it.copy(ip = next) } },
                label = { Text("IP address") },
                enabled = editable,
                isError = "ip" in errors,
                supportingText = errors["ip"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.mask,
                onValueChange = { next -> onUpdateDraft { it.copy(mask = next) } },
                label = { Text("Netmask") },
                enabled = editable,
                isError = "mask" in errors,
                supportingText = errors["mask"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.gw,
                onValueChange = { next -> onUpdateDraft { it.copy(gw = next) } },
                label = { Text("Gateway") },
                enabled = editable,
                isError = "gw" in errors,
                supportingText = errors["gw"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.dns,
                onValueChange = { next -> onUpdateDraft { it.copy(dns = next) } },
                label = { Text("Static DNS") },
                enabled = editable,
                isError = "dns" in errors,
                supportingText = errors["dns"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        HorizontalDivider()
        Text("DNS", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = draft.dnsPrimary.orEmpty(),
            onValueChange = { next -> onUpdateDraft { it.copy(dnsPrimary = next) } },
            label = { Text("Primary DNS") },
            placeholder = { Text("Blank = DHCP") },
            enabled = editable,
            isError = "dnsPrimary" in errors,
            supportingText = errors["dnsPrimary"]?.let { msg -> { Text(msg) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.dnsBackup.orEmpty(),
            onValueChange = { next -> onUpdateDraft { it.copy(dnsBackup = next) } },
            label = { Text("Backup DNS") },
            placeholder = { Text("Blank = DHCP") },
            enabled = editable,
            isError = "dnsBackup" in errors,
            supportingText = errors["dnsBackup"]?.let { msg -> { Text(msg) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()
        Text("mDNS", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Enable mDNS", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = draft.mdnsEnabled ?: true,
                enabled = editable,
                onCheckedChange = { checked -> onUpdateDraft { it.copy(mdnsEnabled = checked) } },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Override mDNS hostname", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = state.useMdnsOverride,
                enabled = editable,
                onCheckedChange = onMdnsOverrideChange,
            )
        }
        if (state.useMdnsOverride) {
            OutlinedTextField(
                value = draft.mdnsHostname.orEmpty(),
                onValueChange = { next -> onUpdateDraft { it.copy(mdnsHostname = next) } },
                label = { Text("mDNS hostname") },
                placeholder = { Text("doorking-bridge") },
                enabled = editable,
                isError = "mdnsHostname" in errors,
                supportingText = errors["mdnsHostname"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        HorizontalDivider()
        Text("NTP & Timezone", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Enable SNTP", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = draft.ntpEnabled ?: true,
                enabled = editable,
                onCheckedChange = { checked -> onUpdateDraft { it.copy(ntpEnabled = checked) } },
            )
        }
        OutlinedTextField(
            value = draft.ntpServer.orEmpty(),
            onValueChange = { next -> onUpdateDraft { it.copy(ntpServer = next) } },
            label = { Text("NTP Server") },
            placeholder = { Text("pool.ntp.org") },
            enabled = editable,
            isError = "ntpServer" in errors,
            supportingText = errors["ntpServer"]?.let { msg -> { Text(msg) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.timezone.orEmpty(),
            onValueChange = { next -> onUpdateDraft { it.copy(timezone = next) } },
            label = { Text("Timezone") },
            placeholder = { Text("America/Chicago") },
            enabled = editable,
            isError = "timezone" in errors,
            supportingText = {
                Text(errors["timezone"] ?: "IANA name (America/Chicago) or POSIX TZ")
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()
        Text("Network Watchdog", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Enable Watchdog", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = draft.watchdogEnabled ?: false,
                enabled = editable,
                onCheckedChange = { checked -> onUpdateDraft { it.copy(watchdogEnabled = checked) } },
            )
        }
        var timeoutText by remember(baseline.watchdogTimeoutS) {
            mutableStateOf((draft.watchdogTimeoutS ?: 300).toString())
        }
        OutlinedTextField(
            value = timeoutText,
            onValueChange = { raw ->
                timeoutText = raw
                val parsed = raw.trim().toIntOrNull()
                onUpdateDraft { it.copy(watchdogTimeoutS = parsed) }
            },
            label = { Text("Timeout (seconds)") },
            enabled = editable,
            isError = "watchdogTimeoutS" in errors || (timeoutText.isNotBlank() && timeoutText.trim().toIntOrNull() == null),
            supportingText = {
                Text(errors["watchdogTimeoutS"] ?: "120–3600 seconds")
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )

        if (state.bleFeatureSupported) {
            HorizontalDivider()
            Text("Bluetooth (BLE)", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Bluetooth provisioning (BLE)", style = MaterialTheme.typography.bodyMedium)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.bleBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                    Switch(
                        checked = state.status?.bleActive == true,
                        enabled = !state.writesDisabled && !state.bleBusy,
                        onCheckedChange = onToggleBle,
                    )
                }
            }
        }

        if (state.hasWifi) {
            BubbleCard {
                Text(
                    text = "Wi-Fi SSID (read-only): ${draft.wifiSsid?.takeIf { it.isNotBlank() } ?: "Not configured"}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "Wi-Fi credentials are never changed over remote admin. Use Bluetooth or USB-C local provisioning to set or clear Wi-Fi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                enabled = editable && hasChanges && !hasErrors,
                onClick = {
                    if (needsRestart) {
                        confirmRestartSave = true
                    } else {
                        onSaveConfig()
                    }
                },
            ) {
                Text(
                    when {
                        state.configSaving -> "Saving…"
                        needsRestart -> "Save & test (300s auto-revert)"
                        else -> "Save live settings"
                    },
                )
            }
            OutlinedButton(
                enabled = state.adminOk && !state.configLoading,
                onClick = onReloadConfig,
            ) {
                Text("Reload")
            }
        }

        if (confirmRestartSave) {
            BridgeConfirmDialog(
                title = "Save network & server settings?",
                body = "The bridge restarts. It keeps the new settings only if it reconnects within 5 minutes; otherwise it automatically reverts to the previous settings.",
                action = "Save & restart",
                onDismiss = { confirmRestartSave = false },
                onConfirm = {
                    confirmRestartSave = false
                    onSaveConfig()
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BridgeDeviceTabContent(
    state: BridgeAdminUiState,
    onRefreshRtc: () -> Unit,
    onSyncDeviceClock: () -> Unit,
    onRtcInputChange: (String) -> Unit,
    onSetManualRtc: () -> Unit,
    onUpdateDraft: ((BridgeAdminConfig) -> BridgeAdminConfig) -> Unit,
    syslogDiff: BridgeAdminConfigUpdate,
    onSaveSyslog: () -> Unit,
    onLogTagChange: (String) -> Unit,
    onLogLevelChange: (String) -> Unit,
    onApplyLogLevel: () -> Unit,
    onCheckCoredump: () -> Unit,
    onDownloadCoredumpBytes: suspend () -> ByteArray?,
    onEraseCoredump: () -> Unit,
    onRevoke: () -> Unit,
    onForget: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmEraseCoredump by remember { mutableStateOf(false) }

    val saveCoredumpLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = onDownloadCoredumpBytes() ?: return@launch
            runCatchingNonFatal {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                }
            }
        }
    }

    // 1. RTC / Hardware Clock
    BubbleCard {
        Text("RTC / Hardware Clock", style = MaterialTheme.typography.titleSmall)
        state.rtc?.let { rtc ->
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill("UTC: ${rtc.iso}", tone = PillTone.Neutral)
                StatusPill("Epoch: ${rtc.epoch}", tone = PillTone.Neutral)
                StatusPill(
                    if (rtc.sntpSynced) "SNTP synced" else "Not SNTP synced",
                    tone = if (rtc.sntpSynced) PillTone.Success else PillTone.Neutral,
                )
                StatusPill("TZ: ${rtc.timezone.ifBlank { "UTC" }}", tone = PillTone.Neutral)
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                enabled = state.adminOk && !state.rtcLoading && !state.rtcBusy,
                onClick = onRefreshRtc,
            ) { Text("Refresh") }
            Button(
                enabled = !state.writesDisabled && !state.rtcLoading && !state.rtcBusy,
                onClick = onSyncDeviceClock,
            ) { Text(if (state.rtcBusy) "Syncing…" else "Sync from Device Clock") }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.rtcInput,
                onValueChange = onRtcInputChange,
                label = { Text("Manual Epoch or ISO-8601") },
                placeholder = { Text("1765756800 or 2026-12-15T12:00:00Z") },
                enabled = !state.writesDisabled && !state.rtcBusy,
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                enabled = !state.writesDisabled && !state.rtcBusy && state.rtcInput.isNotBlank(),
                onClick = onSetManualRtc,
            ) { Text("Set Clock") }
        }
    }

    // 2. Syslog (UDP)
    BubbleCard {
        Text("Syslog (UDP)", style = MaterialTheme.typography.titleSmall)
        val draft = state.configDraft
        if (state.configLoading && draft == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else if (draft != null) {
            val errors = remember(draft) { validateBridgeConfigDraft(draft) }
            val syslogHasChanges = !syslogDiff.isEmpty()
            val syslogHasErrors = "syslogHost" in errors || "syslogPort" in errors
            val editable = !state.writesDisabled && !state.syslogSaving

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Enable Syslog", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = draft.syslogEnabled ?: false,
                    enabled = editable,
                    onCheckedChange = { checked -> onUpdateDraft { it.copy(syslogEnabled = checked) } },
                )
            }
            OutlinedTextField(
                value = draft.syslogHost.orEmpty(),
                onValueChange = { next -> onUpdateDraft { it.copy(syslogHost = next) } },
                label = { Text("Syslog Host") },
                placeholder = { Text("logs.example.test or 192.0.2.50") },
                enabled = editable,
                isError = "syslogHost" in errors,
                supportingText = errors["syslogHost"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            var portText by remember(state.config?.syslogPort) {
                mutableStateOf((draft.syslogPort ?: 514).toString())
            }
            OutlinedTextField(
                value = portText,
                onValueChange = { raw ->
                    portText = raw
                    onUpdateDraft { it.copy(syslogPort = raw.trim().toIntOrNull()) }
                },
                label = { Text("Syslog Port") },
                enabled = editable,
                isError = "syslogPort" in errors || (portText.isNotBlank() && portText.trim().toIntOrNull() == null),
                supportingText = errors["syslogPort"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                enabled = editable && syslogHasChanges && !syslogHasErrors,
                onClick = onSaveSyslog,
            ) {
                Text(if (state.syslogSaving) "Saving…" else "Save Syslog")
            }
        }
    }

    // 3. Runtime Log Level
    BubbleCard {
        Text("Runtime Log Level", style = MaterialTheme.typography.titleSmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BRIDGE_LOG_TAG_PRESETS.forEach { preset ->
                FilterChip(
                    selected = state.logLevelTag.trim() == preset,
                    onClick = { onLogTagChange(preset) },
                    label = { Text(preset) },
                )
            }
        }
        val tagError = remember(state.logLevelTag) {
            validateLogLevelTag(state.logLevelTag.ifBlank { "*" })
        }
        OutlinedTextField(
            value = state.logLevelTag,
            onValueChange = onLogTagChange,
            label = { Text("Tag") },
            placeholder = { Text("*") },
            enabled = !state.writesDisabled && !state.logLevelBusy,
            isError = tagError != null,
            supportingText = tagError?.let { msg -> { Text(msg) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        BridgeDropdownField(
            label = "Level",
            selectedLabel = state.logLevelValue,
            options = BRIDGE_LOG_LEVELS,
            optionLabel = { it },
            enabled = !state.writesDisabled && !state.logLevelBusy,
            onSelect = onLogLevelChange,
        )
        Button(
            enabled = !state.writesDisabled && !state.logLevelBusy && tagError == null,
            onClick = onApplyLogLevel,
        ) {
            Text(if (state.logLevelBusy) "Applying…" else "Apply Log Level")
        }
    }

    // 4. Crash / Core Dump
    BubbleCard {
        Text("Crash / Core Dump", style = MaterialTheme.typography.titleSmall)
        val cd = state.coredump
        Text(
            text = when {
                cd == null -> "Not checked yet."
                !cd.present -> "None stored"
                else -> "Present · ${"%.1f".format(cd.totalBytes / 1024.0)} KB${cd.summary?.let { " · ${it.task} @ ${it.pc}" }.orEmpty()}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                enabled = state.adminOk && !state.coredumpLoading && !state.coredumpBusy,
                onClick = onCheckCoredump,
            ) { Text("Check") }
            Button(
                enabled = state.adminOk && !state.coredumpLoading && !state.coredumpBusy && cd?.present == true,
                onClick = { saveCoredumpLauncher.launch("coredump-${state.bridge.id}.elf") },
            ) { Text("Download Core Dump (.elf)") }
            OutlinedButton(
                enabled = !state.writesDisabled && !state.coredumpLoading && !state.coredumpBusy && cd?.present == true,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = { confirmEraseCoredump = true },
            ) { Text("Erase Core Dump") }
        }
    }

    // 5. Bridge Registration Danger Card
    val forgetBlocked = state.bridge.active && !state.revoked
    BubbleCard(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
    ) {
        Text(
            text = "Bridge Registration",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.error,
        )
        Text(
            text = "Revoking disconnects this bridge and blocks reconnection until it is forgotten and re-claimed. Forgetting removes the bridge from this gate.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                enabled = !state.revoked,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = onRevoke,
            ) { Text("Revoke") }
            OutlinedButton(
                enabled = !forgetBlocked,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = onForget,
            ) { Text("Forget") }
        }
        if (forgetBlocked) {
            Text(
                text = "Active bridges must be revoked or switched to another bridge before forgetting.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmEraseCoredump) {
        BridgeConfirmDialog(
            title = "Erase core dump?",
            body = "Deletes the stored crash core dump from the bridge.",
            action = "Erase",
            destructive = true,
            onDismiss = { confirmEraseCoredump = false },
            onConfirm = {
                confirmEraseCoredump = false
                onEraseCoredump()
            },
        )
    }
}
