package com.doorking.gate.feature.admin.bridge

import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BridgeOtaRelease
import com.doorking.gate.core.network.MAX_BRIDGE_FIRMWARE_BYTES
import com.doorking.gate.core.network.formatBoardVariant
import com.doorking.gate.core.network.isNewerSemver
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

@OptIn(ExperimentalSerializationApi::class)
private val PRETTY_AUDIT_JSON = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

internal fun formatBridgeAuditDetail(detail: JsonElement?): String {
    if (detail == null || detail is JsonNull) return ""
    if (detail is JsonPrimitive && detail.isString) return detail.content
    return runCatchingNonFatal { PRETTY_AUDIT_JSON.encodeToString(JsonElement.serializer(), detail) }
        .getOrElse { detail.toString() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BridgeLogsTabContent(
    state: BridgeAdminUiState,
    onSinceChange: (String) -> Unit,
    onMaxChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onLoadNewer: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TextField(
            value = state.logsSince,
            onValueChange = onSinceChange,
            label = { Text("Since byte") },
            enabled = state.adminOk && !state.logsLoading,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
        TextField(
            value = state.logsMax,
            onValueChange = onMaxChange,
            label = { Text("Max bytes") },
            enabled = state.adminOk && !state.logsLoading,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            enabled = state.adminOk && !state.logsLoading,
            onClick = onRefresh
        ) { Text("Refresh") }
        Button(
            enabled = state.adminOk && !state.logsLoading && state.logs != null,
            onClick = onLoadNewer
        ) { Text("Load newer") }
        if (state.logsLoading) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }

    val logs = state.logs
    if (logs?.lost == true) {
        BridgeBanner(
            severity = BridgeFeedbackSeverity.WARNING,
            text = "Older log lines were overwritten on the bridge."
        )
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        val text = when {
            logs == null -> "No log output loaded."
            logs.lines.isEmpty() -> "No log output."
            else -> logs.lines.joinToString("\n")
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(12.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BridgeAuditTabContent(state: BridgeAdminUiState, onRefresh: () -> Unit, onLoadOlder: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("Bridge Audit Log", style = MaterialTheme.typography.titleSmall)
        OutlinedButton(
            enabled = !state.auditLoading,
            onClick = onRefresh
        ) { Text(if (state.auditLoading) "Loading…" else "Refresh") }
    }

    if (state.auditLoading && state.auditEvents == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }

    val events = state.auditEvents
    if (events != null && events.isEmpty()) {
        Text(
            text = "No audit events recorded for this bridge.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    events.orEmpty().forEach { ev ->
        BubbleCard {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusPill(ev.action, tone = PillTone.PRIMARY)
                ev.actor?.takeIf { it.isNotBlank() }?.let { actor ->
                    StatusPill("by $actor", tone = PillTone.NEUTRAL)
                }
                ev.gatePhone?.takeIf { it.isNotBlank() }?.let { phone ->
                    StatusPill("gate $phone", tone = PillTone.NEUTRAL)
                }
            }
            Text(
                text = ev.createdAt,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val detailStr = remember(ev.id, ev.detail) { formatBridgeAuditDetail(ev.detail) }
            if (detailStr.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = detailStr,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }
    }

    if (state.auditNextBefore != null) {
        OutlinedButton(
            enabled = !state.auditLoading,
            onClick = onLoadOlder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (state.auditLoading) "Loading…" else "Load older events")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BridgeOtaTabContent(
    state: BridgeAdminUiState,
    onRefresh: () -> Unit,
    onPullGithub: () -> Unit,
    onSelectRelease: (String) -> Unit,
    onStartOta: (BridgeOtaRelease) -> Unit,
    onAbortOta: () -> Unit,
    onCustomVersionChange: (String) -> Unit = {},
    onCustomNotesChange: (String) -> Unit = {},
    onCustomFileChange: (uri: String?, fileName: String) -> Unit = { _, _ -> },
    onCustomGlobalChange: (Boolean) -> Unit = {},
    onCustomError: (String?) -> Unit = {},
    onUploadCustomOta: (version: String, binaryBase64: String, notes: String?, global: Boolean) -> Unit =
        { _, _, _, _ -> }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmRelease by remember { mutableStateOf<BridgeOtaRelease?>(null) }
    var readingCustomFile by remember { mutableStateOf(false) }
    val customVersion = state.customOtaVersion
    val customNotes = state.customOtaNotes
    val customUri = state.customOtaUri?.let(Uri::parse)
    val customFileName = state.customOtaFileName
    val customGlobal = state.isServerAdmin && state.customOtaGlobal
    val customError = state.customOtaError

    val customFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            onCustomFileChange(uri.toString(), uri.lastPathSegment?.substringAfterLast('/') ?: "firmware.bin")
        }
    }

    state.otaStatus?.takeIf { it.state != "idle" && it.state != "none" }?.let { ota ->
        BubbleCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("OTA Status", style = MaterialTheme.typography.titleSmall)
                StatusPill(
                    ota.state,
                    tone = when (ota.state) {
                        "succeeded", "completed" -> PillTone.SUCCESS
                        "failed", "error", "aborted" -> PillTone.ERROR
                        else -> PillTone.PRIMARY
                    }
                )
            }
            Text(
                text = buildString {
                    append("State: ${ota.state}")
                    ota.version?.takeIf { it.isNotBlank() }?.let { append(" · v${normalizeFirmwareVersion(it)}") }
                    if (ota.total >
                        0
                    ) {
                        append(" · ${ota.percent}% (${formatByteSize(ota.bytes)} / ${formatByteSize(ota.total)})")
                    }
                },
                style = MaterialTheme.typography.bodySmall
            )
            if (ota.total > 0 && ota.state in BridgeAdminUiState.ACTIVE_OTA_STATES) {
                LinearProgressIndicator(
                    progress = { (ota.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            ota.error?.takeIf { it.isNotBlank() }?.let { ErrorBanner(it) }
            if (ota.state in setOf("starting", "downloading", "verifying")) {
                OutlinedButton(
                    enabled = !state.otaBusy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = onAbortOta
                ) { Text("Abort update") }
            }
        }
    }

    state.waitingForOtaVersion?.let { ver ->
        BubbleCard {
            Text(
                text = "Waiting for bridge to reconnect on v$ver…",
                style = MaterialTheme.typography.bodySmall
            )
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }

    // GitHub latest card
    BubbleCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("GitHub Releases", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(
                enabled = !state.otaReleasesLoading && !state.ghLoading,
                onClick = onRefresh
            ) { Text("Refresh") }
        }
        val latest = state.ghLatest
        val matchingVariant = latest?.variants?.firstOrNull { it.boardVariant == state.bridge.boardVariant }
        if (state.ghLoading && latest == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else if (latest != null && matchingVariant != null) {
            val ghVer = normalizeFirmwareVersion(matchingVariant.version.ifBlank { latest.version })
            val isNewer = isNewerSemver(ghVer, state.bridge.firmware)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusPill("Latest v$ghVer", tone = if (isNewer) PillTone.PRIMARY else PillTone.NEUTRAL)
                StatusPill(formatBoardVariant(matchingVariant.boardVariant), tone = PillTone.NEUTRAL)
                if (matchingVariant.alreadyImported) {
                    StatusPill("Imported on server", tone = PillTone.SUCCESS)
                }
            }
            OutlinedButton(
                enabled = !state.ghImporting && !state.otaBusy,
                onClick = onPullGithub
            ) {
                Text(if (state.ghImporting) "Pulling…" else "Pull from GitHub")
            }
        } else {
            Text(
                text = "Latest GitHub release metadata is unavailable for ${formatBoardVariant(
                    state.bridge.boardVariant
                )}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // Server releases list
    HorizontalDivider()
    Text("Imported Server Releases", style = MaterialTheme.typography.titleSmall)
    if (state.otaReleasesLoading && state.otaReleases == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    } else if (state.otaReleases.isNullOrEmpty()) {
        Text(
            text = "No firmware releases imported for ${formatBoardVariant(state.bridge.boardVariant)}.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        val releases = state.otaReleases
        val selected = releases.firstOrNull { it.id == state.selectedReleaseId } ?: releases.first()
        val scopeLabel = if (selected.gatePhone.isNullOrBlank()) "Global" else "This gate"
        BridgeDropdownField(
            label = "Firmware release",
            selectedLabel =
                "v${normalizeFirmwareVersion(selected.version)} · $scopeLabel (${formatByteSize(selected.sizeBytes)})",
            options = releases,
            optionLabel = { rel ->
                val relScope = if (rel.gatePhone.isNullOrBlank()) "Global" else "This gate"
                "v${normalizeFirmwareVersion(
                    rel.version
                )} · $relScope · ${formatBoardVariant(rel.boardVariant)} · ${formatByteSize(rel.sizeBytes)}"
            },
            enabled = !state.otaBusy && !state.otaActive,
            onSelect = { rel -> onSelectRelease(rel.id) }
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(
                text = scopeLabel,
                tone = if (selected.gatePhone.isNullOrBlank()) PillTone.PRIMARY else PillTone.WARNING
            )
            StatusPill(text = formatBoardVariant(selected.boardVariant), tone = PillTone.NEUTRAL)
        }
        selected.notes?.takeIf { it.isNotBlank() }?.let { notes ->
            Text(
                text = notes,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(
            enabled = !state.writesDisabled && state.otaSupported && !state.otaBusy && !state.otaActive,
            onClick = { confirmRelease = selected }
        ) {
            Text("Install Update")
        }
        if (!state.otaSupported) {
            Text(
                text = "This bridge firmware does not advertise the ota feature.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // Custom firmware upload (gate-scoped for gate admins; optional global scope for server admins)
    BubbleCard {
        Text(
            text = if (customGlobal) "Upload custom firmware (all gates)" else "Upload custom firmware (this gate)",
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            text = if (customGlobal) {
                "Uploads a global .bin image available to all gates on this server."
            } else {
                "Uploads a custom .bin image scoped strictly to this gate."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (state.isServerAdmin) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                listOf(false to "This gate", true to "All gates").forEachIndexed { idx, (isGlobal, label) ->
                    SegmentedButton(
                        selected = customGlobal == isGlobal,
                        enabled = !state.customOtaBusy && !readingCustomFile,
                        onClick = { onCustomGlobalChange(isGlobal) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = 2),
                        label = { Text(label, maxLines = 1) }
                    )
                }
            }
        }
        customError?.let { ErrorBanner(it) }
        TextField(
            value = customVersion,
            onValueChange = onCustomVersionChange,
            enabled = !state.customOtaBusy && !readingCustomFile,
            label = { Text("Firmware version (e.g. 1.21.0)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        TextField(
            value = customNotes,
            onValueChange = onCustomNotesChange,
            enabled = !state.customOtaBusy && !readingCustomFile,
            label = { Text("Release notes (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                enabled = !state.customOtaBusy && !readingCustomFile,
                onClick = { customFilePicker.launch(arrayOf("application/octet-stream", "*/*")) }
            ) { Text(if (customUri == null) "Choose .bin file" else "Change .bin file") }
            if (customFileName.isNotEmpty()) {
                StatusPill(customFileName, tone = PillTone.NEUTRAL)
            }
        }
        Button(
            enabled = !state.customOtaBusy && !readingCustomFile &&
                customUri != null && customVersion.isNotBlank() && !state.bridge.boardVariant.isNullOrBlank(),
            onClick = {
                val uri = customUri ?: return@Button
                readingCustomFile = true
                onCustomError(null)
                scope.launch {
                    try {
                        val b64 = withContext(Dispatchers.IO) {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                val bytes = input.readNBytes(MAX_BRIDGE_FIRMWARE_BYTES + 1)
                                if (bytes.size > MAX_BRIDGE_FIRMWARE_BYTES) {
                                    error("Firmware file exceeds the 4 MiB limit.")
                                }
                                if (bytes.isEmpty()) error("Firmware file was empty.")
                                Base64.encodeToString(bytes, Base64.NO_WRAP)
                            } ?: error("Could not read firmware file.")
                        }
                        onUploadCustomOta(customVersion, b64, customNotes, customGlobal)
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        onCustomError(t.message ?: "Could not read firmware file.")
                    } finally {
                        readingCustomFile = false
                    }
                }
            }
        ) {
            Text(
                when {
                    state.customOtaBusy || readingCustomFile -> "Uploading…"
                    customGlobal -> "Upload for all gates"
                    else -> "Upload for this gate"
                }
            )
        }
    }

    confirmRelease?.let { rel ->
        BridgeConfirmDialog(
            title = "Install firmware v${normalizeFirmwareVersion(rel.version)}?",
            body = "Board variant: ${formatBoardVariant(
                rel.boardVariant
            )}. The bridge downloads, verifies, and reboots; it rolls back automatically if it fails to reconnect.",
            action = "Install update",
            onDismiss = { confirmRelease = null },
            onConfirm = {
                confirmRelease = null
                onStartOta(rel)
            }
        )
    }
}
