package com.doorking.gate.feature.staff

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Upload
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.JobErrorCode
import com.doorking.gate.core.network.RelayStateCodes
import com.doorking.gate.core.network.SendPreviewDto
import com.doorking.gate.core.network.isUnknownRelay
import com.doorking.gate.core.network.normalize1812RelayName
import com.doorking.gate.core.network.relayNameMaxLength
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import com.doorking.gate.feature.admin.SERIES1812_TCP_EMAIL_PAUSE_NOTE
import com.doorking.gate.feature.admin.SettingsDraftActions

@Composable
fun GateControlSheetContent(
    state: StaffGateUiState,
    isAdmin: Boolean,
    readOnly: Boolean,
    draftActions: SettingsDraftActions? = null,
    onPreviewSend: () -> Unit,
    onResetWorkingCopy: () -> Unit,
    onPull: (String) -> Unit,
    onOpenLiveRelays: () -> Unit,
    onShowProgress: () -> Unit,
    onClose: () -> Unit
) {
    val cache = state.residentsReply?.cache
    val running = state.job?.state == "running"
    val serverInitiated = state.supportsServerInitiated
    val liveRelays = state.supportsLiveRelays
    val hasConflicts = cache?.conflicts?.isNotEmpty() == true
    val hasEdits = cache?.edited == true
    val semantic = LocalDoorkingColors.current
    var confirmReset by remember { mutableStateOf(false) }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset working copy to gate?") },
            text = { Text("Discards all unsent edits and restores the working copy from the last gate pull.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmReset = false
                        onResetWorkingCopy()
                        onClose()
                    }
                ) { Text("Reset to Gate") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
            }
        )
    }

    val (wcLabel, wcTone) = when {
        cache == null || !cache.exists -> "Not pulled yet" to PillTone.NEUTRAL
        hasConflicts -> "${cache.conflicts.size} conflict(s)" to PillTone.ERROR
        hasEdits -> "Changes not sent" to PillTone.WARNING
        else -> "Matches gate" to PillTone.SUCCESS
    }

    val jobPill: Pair<String, PillTone>? = state.job?.takeIf {
        it.state != "idle" && !it.what.isNullOrBlank()
    }?.let { j ->
        val whatName = j.what.orEmpty().replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase() else ch.toString()
        }
        when (j.state) {
            "running" -> "Running" to PillTone.PRIMARY
            "done" -> "$whatName done" to PillTone.SUCCESS
            "failed" -> "$whatName failed" to PillTone.ERROR
            else -> "$whatName ${j.state}" to PillTone.NEUTRAL
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Gate connection", style = MaterialTheme.typography.titleLarge)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (jobPill != null) {
                    StatusPill(text = jobPill.first, tone = jobPill.second)
                }
                StatusPill(text = wcLabel, tone = wcTone)
            }
        }

        if (!serverInitiated) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = GateConnTypes.LOCAL_SERIAL_SYNC_BANNER,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }

        if (running) {
            Text(
                text = "Connection running (${state.job.what.orEmpty()}). Data reloads automatically when finished.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!running && state.job?.linkOffline == true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusPill(text = "Gate offline", tone = PillTone.WARNING)
                Text(
                    text = "The gate's link is offline. Actions resume when it reconnects.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (!readOnly && draftActions != null && draftActions.unsavedCount > 0) {
            Button(
                onClick = {
                    if (draftActions.saveEnabled) {
                        draftActions.save()
                        onClose()
                    }
                },
                enabled = draftActions.unsavedCount > 0 && draftActions.saveEnabled,
                colors = ButtonDefaults.buttonColors(
                    containerColor = semantic.success,
                    contentColor = semantic.onSuccess
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (draftActions.unsavedCount > 0) {
                        "Save to working copy (${draftActions.unsavedCount})"
                    } else {
                        "Save to working copy"
                    }
                )
            }
            Button(
                onClick = {
                    draftActions.discard()
                    onClose()
                },
                enabled = draftActions.unsavedCount > 0,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Discard unsaved")
            }
            HorizontalDivider()
        }

        if (!readOnly) {
            val writesEnabled = state.capabilities.writesEnabled
            Button(
                onClick = { onPreviewSend() },
                enabled =
                    serverInitiated && writesEnabled && isAdmin && !running && hasEdits && !hasConflicts &&
                        !state.sendPreviewBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state.sendPreviewBusy) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                } else {
                    Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Send to gate")
                }
            }
            if (!writesEnabled) {
                Text(
                    text = WRITES_DISABLED_1812_NOTICE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (!isAdmin) {
                Text(
                    text = "Ask a gate admin to review and Send to gate.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (hasEdits || hasConflicts) {
                Button(
                    onClick = { confirmReset = true },
                    enabled = !running,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Reset to Gate")
                }
            }
            HorizontalDivider()
        }

        FilledTonalButton(
            onClick = {
                onPull("residents")
                onClose()
            },
            enabled = serverInitiated && !running,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.People, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Pull residents")
        }

        FilledTonalButton(
            onClick = {
                onPull("transactions")
                onClose()
            },
            enabled = serverInitiated && !running,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.AutoMirrored.Rounded.ListAlt, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Pull transactions")
        }

        FilledTonalButton(
            onClick = {
                onClose()
                onOpenLiveRelays()
            },
            enabled = serverInitiated && liveRelays,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Live relays")
        }
        if (serverInitiated && !liveRelays) {
            Text(
                text = GateConnTypes.liveRelaysUnavailableMessage(
                    state.connType,
                    state.capabilities,
                    state.boardRevision
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (state.job != null && state.job.log.isNotEmpty()) {
            FilledTonalButton(
                onClick = {
                    onClose()
                    onShowProgress()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Show progress (${state.job.state})")
            }
        }

        TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
fun SendPreviewDialog(
    preview: SendPreviewDto,
    onConfirmSend: () -> Unit,
    onDismiss: () -> Unit,
    fullImageSync: Boolean = false,
    writesEnabled: Boolean = true,
    systemFamily: String = GateSystemFamilies.SERIES30
) {
    val bridgeUnsafe = preview.bridgeUnsafeSection?.takeIf { it.isNotBlank() }
    val hasProfileBlockers = preview.profileBlockers.isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Review changes before sending") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!writesEnabled) {
                    ErrorBanner(WRITES_DISABLED_1812_NOTICE)
                }
                if (bridgeUnsafe != null) {
                    ErrorBanner(
                        "This change touches the $bridgeUnsafe section, which cannot be sent safely through the serial bridge. Send is disabled."
                    )
                }
                if (hasProfileBlockers) {
                    ErrorBanner(
                        "This change uses settings this gate does not support. Remove or adjust these items before sending."
                    )
                    preview.profileBlockers.forEach { blocker ->
                        BubbleCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = blocker.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                if (blocker.change.isNotBlank()) {
                                    StatusPill(
                                        text = blocker.change,
                                        tone = PillTone.ERROR
                                    )
                                }
                            }
                            blocker.fields.forEach { f ->
                                Text(
                                    text = "${f.field}: ${f.from.ifBlank { "—" }} → ${f.to.ifBlank { "—" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                if (fullImageSync) {
                    Text(
                        text = GateConnTypes.fullImageSyncNoteFor(systemFamily),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (preview.changes.isEmpty()) {
                    Text("Changed blocks: ${preview.changedBlocks.keys.joinToString(", ")}")
                } else {
                    preview.changes.forEach { change ->
                        BubbleCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = change.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                StatusPill(
                                    text = change.change,
                                    tone = when (change.change) {
                                        "added" -> PillTone.SUCCESS
                                        "removed" -> PillTone.ERROR
                                        else -> PillTone.PRIMARY
                                    }
                                )
                            }
                            change.fields.forEach { f ->
                                Text(
                                    text = "${f.field}: ${f.from.ifBlank { "—" }} → ${f.to.ifBlank { "—" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirmSend,
                enabled = writesEnabled && bridgeUnsafe == null && !hasProfileBlockers
            ) { Text("Send to gate") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

data class JobProgressInfo(
    val percent: Int?,
    val statusLabel: String,
    val isComplete: Boolean = false,
    val isOutOfBandConflict: Boolean = false
)

private val LOG_PERCENT_REGEX = Regex("""(\d{1,3})\s*%""")
private val LOG_TIMESTAMP_PREFIX = Regex("""^\s*\d{1,2}:\d{2}:\d{2}\s*(?:AM|PM)?\s+""", RegexOption.IGNORE_CASE)

/**
 * Analyzes DKS Cloud job log lines to extract progress percentage and current phase.
 * "Session Complete: Success" (or state == "done") resolves to 100%.
 */
fun parseJobProgress(job: JobDto): JobProgressInfo {
    val lines = job.log
    val hasSessionSuccess = lines.any { it.contains("Session Complete: Success", ignoreCase = true) }
    if (job.state == "done" || hasSessionSuccess) {
        return JobProgressInfo(percent = 100, statusLabel = "Session Complete: Success", isComplete = true)
    }

    var latestPercent: Int? = null
    var latestStage: String? = null
    for (line in lines.asReversed()) {
        val m = LOG_PERCENT_REGEX.find(line)
        if (m != null) {
            latestPercent = m.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
            val cleaned = line.replace(LOG_TIMESTAMP_PREFIX, "").trim()
            latestStage = cleaned.substringBefore(':').trim().ifBlank { cleaned }
            break
        }
    }

    if (job.state == "failed") {
        val outOfBand = job.errorCode == JobErrorCode.BOARD_CHANGED_OUT_OF_BAND
        return JobProgressInfo(
            percent = latestPercent,
            statusLabel = job.error?.takeIf { it.isNotBlank() } ?: if (outOfBand) {
                "The gate was changed outside this app since your last pull."
            } else {
                "Job failed"
            },
            isComplete = false,
            isOutOfBandConflict = outOfBand
        )
    }

    val fallbackStage = latestStage ?: lines.lastOrNull { it.isNotBlank() }
        ?.replace(LOG_TIMESTAMP_PREFIX, "")
        ?.lineSequence()
        ?.firstOrNull()
        ?.trim()
        ?.take(60)
        ?.ifBlank { null }
        ?: "Connecting to gate…"

    return JobProgressInfo(
        percent = latestPercent,
        statusLabel = fallbackStage,
        isComplete = false
    )
}

private fun formatJobTitle(what: String?): String = when (what?.lowercase()) {
    "transactions" -> "Pulling transactions"
    "residents" -> "Pulling residents"
    "send" -> "Sending to gate"
    null, "" -> "Gate job"
    else -> "Gate job ($what)"
}

@Composable
fun JobProgressDialog(
    job: JobDto,
    conflictGeneration: Long?,
    isAdmin: Boolean = false,
    actionBusy: Boolean = false,
    awaitingReplacement: Boolean = false,
    actionError: String? = null,
    onRefresh: () -> Unit = {},
    onPullResidents: (() -> Unit)? = null,
    onForceOverwriteSend: ((Long) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val progressInfo = remember(job.state, job.errorCode, job.log, job.error) { parseJobProgress(job) }
    var showRawLog by remember { mutableStateOf(false) }
    var confirmOverwriteForGen by remember { mutableStateOf<Long?>(null) }
    val activeConflictGen = if (progressInfo.isOutOfBandConflict) conflictGeneration else null
    val actionsDisabled = actionBusy || awaitingReplacement
    LaunchedEffect(activeConflictGen, isAdmin, onForceOverwriteSend, actionsDisabled) {
        val pending = confirmOverwriteForGen
        if (pending != null && (
                !isAdmin ||
                    onForceOverwriteSend == null ||
                    actionsDisabled ||
                    activeConflictGen == null ||
                    activeConflictGen != pending
                )
        ) {
            confirmOverwriteForGen = null
        }
    }
    val logScroll = rememberScrollState()
    if (showRawLog) {
        LaunchedEffect(job.log.size) {
            logScroll.animateScrollTo(logScroll.maxValue)
        }
    }
    val confirmedGen = confirmOverwriteForGen
    if (
        confirmedGen != null &&
        isAdmin &&
        onForceOverwriteSend != null &&
        !actionsDisabled &&
        activeConflictGen != null &&
        activeConflictGen == confirmedGen
    ) {
        AlertDialog(
            onDismissRequest = { confirmOverwriteForGen = null },
            title = { Text("Overwrite changes on gate?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This system was programmed from another PC since the last pull.")
                    Text("Overwriting sends this app's copy over what is currently on the board.")
                    Text("This override is recorded in History.")
                    Text("Pull is the way to keep those changes from the board.")
                }
            },
            confirmButton = {
                Button(
                    enabled = !actionsDisabled,
                    onClick = {
                        confirmOverwriteForGen = null
                        onForceOverwriteSend(confirmedGen)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Overwrite") }
            },
            dismissButton = {
                TextButton(onClick = { confirmOverwriteForGen = null }) { Text("Cancel") }
            }
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (progressInfo.isComplete) {
                    when (job.what?.lowercase()) {
                        "transactions" -> "Transactions pulled"
                        "residents" -> "Residents pulled"
                        "send" -> "Sent to gate"
                        else -> "Gate job complete"
                    }
                } else {
                    formatJobTitle(job.what)
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val jobError = job.error?.takeIf { it.isNotBlank() }
                if (jobError != null) {
                    ErrorBanner(jobError)
                } else if (progressInfo.isOutOfBandConflict) {
                    ErrorBanner(progressInfo.statusLabel)
                }
                if (!actionError.isNullOrBlank()) {
                    ErrorBanner(actionError)
                }
                if (actionBusy || awaitingReplacement) {
                    StatusPill(
                        if (actionBusy) "Starting job…" else "Waiting for new job status…",
                        tone = PillTone.PRIMARY
                    )
                }
                if (progressInfo.isOutOfBandConflict) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onPullResidents != null) {
                            FilledTonalButton(
                                enabled = !actionsDisabled,
                                onClick = onPullResidents,
                                modifier = Modifier.weight(1f)
                            ) { Text("Pull") }
                        }
                        if (isAdmin && onForceOverwriteSend != null) {
                            Button(
                                enabled = !actionsDisabled && activeConflictGen != null,
                                onClick = { confirmOverwriteForGen = activeConflictGen },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier.weight(1f)
                            ) { Text("Overwrite") }
                        }
                    }
                }
                if (job.linkOffline) {
                    StatusPill("Gate offline", tone = PillTone.WARNING)
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = progressInfo.statusLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (progressInfo.percent != null) {
                            Text(
                                text = "${progressInfo.percent}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (progressInfo.isComplete) {
                                    LocalDoorkingColors.current.success
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                    }
                    if (progressInfo.percent != null) {
                        LinearProgressIndicator(
                            progress = { (progressInfo.percent / 100f).coerceIn(0f, 1f) },
                            color = if (progressInfo.isComplete) {
                                LocalDoorkingColors.current.success
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (job.state == "running") {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                FilledTonalButton(
                    onClick = { showRawLog = !showRawLog },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = if (showRawLog) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (showRawLog) "Hide raw log" else "Show raw log")
                }

                if (showRawLog) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = job.log.takeLast(50).joinToString("\n").ifBlank { "Waiting for log output…" },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier
                                .verticalScroll(logScroll)
                                .padding(12.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Close") }
        },
        dismissButton = {
            TextButton(onClick = onRefresh) { Text("Refresh") }
        }
    )
}

private val HOLD_DURATION_OPTIONS = listOf(
    15 to "Auto-release after 15 min",
    30 to "Auto-release after 30 min",
    60 to "Auto-release after 1 hour",
    120 to "Auto-release after 2 hours",
    240 to "Auto-release after 4 hours",
    0 to "Hold until manually released"
)

@Composable
private fun LiveRelaysUnavailableContent(
    connType: String,
    capabilities: GateCapabilities,
    boardRevision: String?,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Live Relays", style = MaterialTheme.typography.titleLarge)
        Text(
            text = GateConnTypes.liveRelaysUnavailableMessage(connType, capabilities, boardRevision),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveRelaysSheetContent(
    state: StaffGateUiState,
    isAdmin: Boolean,
    onRefresh: () -> Unit,
    onToggleRelay: (relay: Int, holdOpen: Boolean, holdMinutes: Int) -> Unit,
    onCancelTimer: (relay: Int) -> Unit,
    onRenameRelay: ((relay: Int, newName: String) -> Unit)? = null,
    onClose: () -> Unit
) {
    if (!state.supportsLiveRelays) {
        LiveRelaysUnavailableContent(
            connType = state.connType,
            capabilities = state.capabilities,
            boardRevision = state.boardRevision,
            onClose = onClose
        )
        return
    }
    var holdMinutes by remember { mutableIntStateOf(30) }
    var holdMenuOpen by remember { mutableStateOf(false) }
    var editingRelay by remember { mutableStateOf<Int?>(null) }
    var editingName by remember { mutableStateOf("") }
    val semantic = LocalDoorkingColors.current
    val haptic = LocalHapticFeedback.current
    val is1812 = state.isSeries1812
    val maxRelayNameLen = remember(state.capabilities.systemFamily) {
        relayNameMaxLength(state.capabilities.systemFamily)
    }
    val canRenameRelays = isAdmin && onRenameRelay != null
    val shownRelays = remember(state.capabilities, state.openableRelays) {
        GateRelayFilter.filter(state.capabilities, state.openableRelays.orEmpty())
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Live Relays", style = MaterialTheme.typography.titleLarge)
            FilledTonalButton(onClick = onRefresh, enabled = !state.relaysBusy) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(if (state.relaysBusy) "Checking…" else "Refresh")
            }
        }

        if (state.isManualRelayRefreshOnly) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = SERIES1812_TCP_EMAIL_PAUSE_NOTE,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }

        if (is1812 && !state.capabilities.writesEnabled) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = WRITES_DISABLED_1812_NOTICE,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }

        if (isAdmin) {
            ExposedDropdownMenuBox(
                expanded = holdMenuOpen,
                onExpandedChange = { holdMenuOpen = !holdMenuOpen }
            ) {
                TextField(
                    value = HOLD_DURATION_OPTIONS.firstOrNull { it.first == holdMinutes }?.second ?: "30 min",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Hold duration") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = holdMenuOpen) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                )
                ExposedDropdownMenu(expanded = holdMenuOpen, onDismissRequest = { holdMenuOpen = false }) {
                    HOLD_DURATION_OPTIONS.forEach { (mins, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                holdMinutes = mins
                                holdMenuOpen = false
                            }
                        )
                    }
                }
            }
        }

        if (shownRelays.isEmpty()) {
            Text(
                text = "No openable relays configured for this gate.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        shownRelays.forEach { relayNum ->
            val relay = state.relays.firstOrNull { it.relay == relayNum }
            val isOpen = relay?.code == "1"
            val timer = state.relayTimers.firstOrNull { it.relay == relayNum }
            val label = state.prefs.relayLabels[relayNum.toString()]?.takeIf { it.isNotBlank() } ?: "Relay $relayNum"
            val isEditingThis = editingRelay == relayNum

            BubbleCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(text = label, style = MaterialTheme.typography.titleMedium)
                            if (canRenameRelays && !isEditingThis) {
                                IconButton(
                                    onClick = {
                                        editingRelay = relayNum
                                        editingName = state.prefs.relayLabels[relayNum.toString()].orEmpty()
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "Rename $label",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusPill(
                                text = relayStateLabel(relay?.code),
                                tone = when (relay?.code) {
                                    RelayStateCodes.HELD_OPEN -> PillTone.WARNING
                                    RelayStateCodes.RELEASED -> PillTone.SUCCESS
                                    RelayStateCodes.UNKNOWN -> PillTone.ERROR
                                    else -> PillTone.NEUTRAL
                                }
                            )
                            if (timer != null) {
                                StatusPill(text = "Auto-release set", tone = PillTone.PRIMARY)
                            }
                        }
                    }
                    if (isAdmin) {
                        var confirmIndefiniteHold by remember(relayNum) { mutableStateOf(false) }
                        if (confirmIndefiniteHold) {
                            AlertDialog(
                                onDismissRequest = { confirmIndefiniteHold = false },
                                title = { Text("Hold $label open indefinitely?") },
                                text = {
                                    Text(
                                        "This gate relay will remain unlocked until someone manually releases it."
                                    )
                                },
                                confirmButton = {
                                    Button(
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = semantic.warning,
                                            contentColor = semantic.onWarning
                                        ),
                                        onClick = {
                                            confirmIndefiniteHold = false
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onToggleRelay(relayNum, true, 0)
                                        }
                                    ) { Text("Hold open") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { confirmIndefiniteHold = false }) { Text("Cancel") }
                                }
                            )
                        }
                        Button(
                            enabled = !state.relaysBusy && relay != null && !(is1812 && isUnknownRelay(relay.code)),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isOpen) MaterialTheme.colorScheme.primary else semantic.warning,
                                contentColor = if (isOpen) MaterialTheme.colorScheme.onPrimary else semantic.onWarning
                            ),
                            onClick = {
                                if (!isOpen && holdMinutes == 0) {
                                    confirmIndefiniteHold = true
                                } else {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleRelay(relayNum, !isOpen, holdMinutes)
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (isOpen) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.padding(horizontal = 2.dp))
                            Text(if (isOpen) "Release" else "Hold Open")
                        }
                    }
                }
                if (isEditingThis && canRenameRelays) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextField(
                            value = editingName,
                            onValueChange = { editingName = it.take(maxRelayNameLen) },
                            label = { Text("Relay name") },
                            placeholder = { Text("Relay $relayNum") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { editingRelay = null }) { Text("Cancel") }
                        Button(
                            onClick = {
                                val next = if (is1812) {
                                    normalize1812RelayName(editingName)
                                } else {
                                    editingName.trim().ifBlank { "Relay $relayNum" }
                                }
                                editingRelay = null
                                onRenameRelay(relayNum, next)
                            }
                        ) { Text("Save") }
                    }
                }
                if (isAdmin && timer != null) {
                    TextButton(
                        onClick = { onCancelTimer(relayNum) },
                        enabled = !state.relaysBusy
                    ) {
                        Text("Cancel auto-release timer")
                    }
                }
            }
        }

        TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
        Spacer(Modifier.height(12.dp))
    }
}
