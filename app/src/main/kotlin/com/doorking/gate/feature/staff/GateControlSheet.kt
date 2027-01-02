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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.CloudConflictItemDto
import com.doorking.gate.core.network.CloudRecoveryAction
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateRelayFilter
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.JobErrorCode
import com.doorking.gate.core.network.JobSendResult
import com.doorking.gate.core.network.RelayStateCodes
import com.doorking.gate.core.network.SendBlockerDto
import com.doorking.gate.core.network.SendPreviewDto
import com.doorking.gate.core.network.WorkingCopyCacheDto
import com.doorking.gate.core.network.isUnknownRelay
import com.doorking.gate.core.network.normalize1812RelayName
import com.doorking.gate.core.network.relayNameMaxLength
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.DormantValuesNote
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalTime
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import com.doorking.gate.feature.admin.SERIES1812_TCP_EMAIL_PAUSE_NOTE
import com.doorking.gate.feature.admin.SettingsDraftActions
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.delay

internal fun hasPendingSend(cache: WorkingCopyCacheDto?): Boolean =
    cache?.edited == true || cache?.portalReconcilePending == true || cache?.nonBinaryPending == true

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
    val hasPendingSend = hasPendingSend(cache)
    val semantic = LocalDoorkingColors.current
    var confirmReset by remember { mutableStateOf(false) }
    val activePullFenceUntil = fencedCheckPullUntil(state.job)
    val fenceClockMs = rememberFenceClockMs(activePullFenceUntil)
    val pullResidentsFenceMs = remember(activePullFenceUntil, fenceClockMs) {
        parseFenceEpochMs(activePullFenceUntil)?.takeIf { it > fenceClockMs }
    }

    if (confirmReset) {
        val resetNote = if (cache?.portalReconcilePending == true || cache?.nonBinaryPending == true) {
            "Discards all unsent edits and restores the working copy from the last gate pull. " +
                "Pending DK Cloud sync or settings changes will remain and still need to be sent."
        } else {
            "Discards all unsent edits and restores the working copy from the last gate pull."
        }
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset working copy to gate?") },
            text = { Text(resetNote) },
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
        hasPendingSend -> "Sync pending" to PillTone.WARNING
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
                    serverInitiated && writesEnabled && isAdmin && !running && hasPendingSend && !hasConflicts &&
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
            enabled = serverInitiated && !running && pullResidentsFenceMs == null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.People, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Pull residents")
        }
        if (pullResidentsFenceMs != null) {
            Text(
                text = accountFenceMessage(formatLocalTime(Instant.ofEpochMilli(pullResidentsFenceMs))),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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

internal const val CLOUD_OPERATION_FENCED = "CLOUD_OPERATION_FENCED"
internal const val CHECK_GATE_FIRST_INFO =
    "The last send was not completed. The gate is read first; your changes are sent only if they are still missing."

internal data class SendSummaryCopy(
    val clockWarning: String,
    val physicalGate: String,
    val postSendCheck: String,
    val overrideHistory: String,
    val cloudOverwrite: String
)

internal data class SendDialogFenceState(
    val fenceLabel: String?,
    val sendBlockers: List<SendBlockerDto>,
    val actionDisabled: Boolean
)

internal data class JobRecoveryView(
    val showOverwrite: Boolean = false,
    val showRetry: Boolean = false,
    val retryDisabled: Boolean = false,
    val showPortalLink: Boolean = false,
    val showPull: Boolean = false,
    val pullDisabled: Boolean = false,
    val instruction: String = ""
)

private val STRICT_RFC3339_REGEX = Regex(
    """^\d{4}-\d{2}-\d{2}[Tt]\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:[Zz]|[+-]\d{2}:\d{2})$"""
)

internal fun parseFenceEpochMs(raw: String?): Long? {
    val trimmed = raw?.trim().orEmpty()
    if (!STRICT_RFC3339_REGEX.matches(trimmed)) return null
    return runCatchingNonFatal {
        OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
    }.getOrNull()
}

internal fun fencedCheckPullUntil(job: JobDto?): String? {
    if (job == null || job.state != "failed") return null
    if (job.sendResult == JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT) return null
    if (job.recovery != CloudRecoveryAction.CHECK_PULL) return null
    if (job.errorCode == JobErrorCode.CLOUD_PARTIAL_APPLY) return null
    return job.accountFenceUntil
}

internal suspend fun awaitFenceExpiry(
    targetMs: Long,
    clockMs: () -> Long = System::currentTimeMillis,
    wait: suspend (Long) -> Unit = { delay(it) }
): Long {
    var now = clockMs()
    while (now < targetMs) {
        wait((targetMs - now + 50L).coerceAtLeast(50L))
        now = clockMs()
    }
    return now
}

@Composable
private fun rememberFenceClockMs(accountFenceUntil: String?): Long {
    val fenceMs = remember(accountFenceUntil) { parseFenceEpochMs(accountFenceUntil) }
    var nowMs by remember(fenceMs) { mutableLongStateOf(System.currentTimeMillis()) }
    var resumeTick by remember(fenceMs) { mutableIntStateOf(0) }
    LaunchedEffect(fenceMs, resumeTick) {
        val targetMs = fenceMs ?: return@LaunchedEffect
        nowMs = awaitFenceExpiry(targetMs)
    }
    LifecycleResumeEffect(fenceMs) {
        if (fenceMs != null) {
            nowMs = System.currentTimeMillis()
            resumeTick += 1
        }
        onPauseOrDispose {}
    }
    return nowMs
}

internal fun accountFenceMessage(localTime: String): String =
    "The last send may still be running. You can send again or pull residents at $localTime."

internal fun sendSummaryCopy(checkGateFirst: Boolean = false): SendSummaryCopy = if (checkGateFirst) {
    SendSummaryCopy(
        clockWarning = "If the changes are sent, this is a full transfer and will also set the gate's clock.",
        physicalGate = "If the changes are sent, this changes the physical gate.",
        postSendCheck = "If the changes are sent, a residents pull runs afterwards to verify the gate holds " +
            "these changes.",
        overrideHistory = "If the changes are sent, this override is recorded in History.",
        cloudOverwrite = "If the changes are sent, overwriting replaces those changes with this app's copy."
    )
} else {
    SendSummaryCopy(
        clockWarning = "This send is a full transfer and will also set the gate's clock.",
        physicalGate = "This changes the physical gate.",
        postSendCheck = "A residents pull runs afterwards to verify the gate holds these changes.",
        overrideHistory = "This override is recorded in History.",
        cloudOverwrite = "Overwriting replaces those changes with this app's copy."
    )
}

/**
 * Evaluates a `SendPreviewDto`'s timed DK Cloud account fence.
 * Strips `CLOUD_OPERATION_FENCED` only when `accountFenceUntil` is a valid ISO timestamp so the
 * timed notice drives disabling and auto-unlocks at expiry; fails closed otherwise.
 */
internal fun resolveSendDialogFence(
    preview: SendPreviewDto,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault()
): SendDialogFenceState {
    val fenceMs = parseFenceEpochMs(preview.accountFenceUntil)
    val fenceLabel = if (fenceMs != null && fenceMs > nowMs) {
        formatLocalTime(Instant.ofEpochMilli(fenceMs), zone, locale)
    } else {
        null
    }
    val sendBlockers = if (fenceMs != null) {
        preview.sendBlockers.filterNot { it.code == CLOUD_OPERATION_FENCED }
    } else {
        preview.sendBlockers
    }
    val bridgeUnsafe = !preview.bridgeUnsafeSection.isNullOrBlank()
    return SendDialogFenceState(
        fenceLabel = fenceLabel,
        sendBlockers = sendBlockers,
        actionDisabled = bridgeUnsafe || sendBlockers.isNotEmpty() || fenceLabel != null
    )
}

internal fun resolveJobRecovery(
    job: JobDto,
    isAdmin: Boolean,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault()
): JobRecoveryView? {
    if (job.state != "failed") return null
    if (job.sendResult == JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT) {
        return JobRecoveryView(
            showRetry = isAdmin,
            instruction = if (isAdmin) "" else "Ask a gate admin to check the remaining changes and send again."
        )
    }
    val recovery = job.recovery?.takeIf { it != CloudRecoveryAction.UNKNOWN } ?: return null
    return when (recovery) {
        CloudRecoveryAction.OVERWRITE -> JobRecoveryView(
            showOverwrite = isAdmin,
            instruction = if (isAdmin) {
                "Changes were made in DK Cloud. Overwriting replaces them and sets the gate clock."
            } else {
                "Changes were made in DK Cloud. Ask a gate admin to review and overwrite if needed."
            }
        )

        CloudRecoveryAction.RETRY -> JobRecoveryView(
            showRetry = isAdmin,
            instruction = if (isAdmin) {
                "Send again to finish applying the changes."
            } else {
                "Ask a gate admin to send again."
            }
        )

        CloudRecoveryAction.REPAIR_IN_PORTAL -> JobRecoveryView(
            showPortalLink = true,
            instruction = "Fix this item in DK Cloud, then send again. There is no overwrite option."
        )

        CloudRecoveryAction.CHECK_PULL -> {
            if (job.errorCode == JobErrorCode.CLOUD_PARTIAL_APPLY) {
                return JobRecoveryView(
                    showPull = true,
                    instruction = "Pull residents to check what the gate holds before sending."
                )
            }
            val fenceMs = parseFenceEpochMs(job.accountFenceUntil)
            if (fenceMs != null && fenceMs > nowMs) {
                return JobRecoveryView(
                    showRetry = isAdmin,
                    retryDisabled = true,
                    showPull = true,
                    pullDisabled = true,
                    instruction = accountFenceMessage(formatLocalTime(Instant.ofEpochMilli(fenceMs), zone, locale))
                )
            }
            val fenceOver = fenceMs != null && fenceMs <= nowMs
            JobRecoveryView(
                showRetry = isAdmin && fenceOver,
                showPull = true,
                instruction = if (isAdmin && fenceOver) {
                    "It is not known whether the gate received the change. Send again reads the gate first, or pull residents to check what the gate holds."
                } else {
                    "It is not known whether the gate received the change. Pull residents to check what the gate holds."
                }
            )
        }

        CloudRecoveryAction.UNKNOWN -> null
    }
}

@Composable
private fun NoticeBanner(message: String, isWarning: Boolean) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = if (isWarning) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (isWarning) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
fun SendPreviewDialog(
    preview: SendPreviewDto,
    onConfirmSend: () -> Unit,
    onDismiss: () -> Unit,
    fullImageSync: Boolean = false,
    writesEnabled: Boolean = true,
    systemFamily: String = GateSystemFamilies.SERIES30,
    forceOverwrite: Boolean = false,
    isCloudOverwrite: Boolean = false,
    notice: String? = null
) {
    val nowMs = rememberFenceClockMs(preview.accountFenceUntil)
    val bridgeUnsafe = preview.bridgeUnsafeSection?.takeIf { it.isNotBlank() }
    val fenceState = remember(preview, nowMs) { resolveSendDialogFence(preview, nowMs) }
    val copy = remember(preview.checkGateFirst) { sendSummaryCopy(preview.checkGateFirst) }
    val hasDiffHash = !preview.diffHash.isNullOrBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when {
                    forceOverwrite && isCloudOverwrite -> "Overwrite changes in DK Cloud?"
                    forceOverwrite -> "Overwrite changes on gate?"
                    else -> "Review changes before sending"
                }
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!notice.isNullOrBlank()) {
                    ErrorBanner(notice)
                }
                if (preview.checkGateFirst) {
                    NoticeBanner(CHECK_GATE_FIRST_INFO, isWarning = false)
                }
                if (fenceState.fenceLabel != null) {
                    NoticeBanner(accountFenceMessage(fenceState.fenceLabel), isWarning = true)
                }
                if (forceOverwrite) {
                    ErrorBanner(
                        if (isCloudOverwrite) {
                            "Values were changed in DK Cloud since your last sync. " +
                                "${copy.cloudOverwrite} ${copy.overrideHistory}"
                        } else {
                            "This system was programmed from another PC since the last pull. " +
                                "Overwriting sends this app's copy over what is currently on the board. " +
                                copy.overrideHistory
                        }
                    )
                }
                if (!writesEnabled) {
                    ErrorBanner(WRITES_DISABLED_1812_NOTICE)
                }
                if (bridgeUnsafe != null) {
                    ErrorBanner(
                        "This change touches the $bridgeUnsafe section, which cannot be sent safely through the serial bridge. Send is disabled."
                    )
                }
                if (fenceState.sendBlockers.isNotEmpty()) {
                    ErrorBanner("Resolve these issues before sending.")
                    fenceState.sendBlockers.forEach { blocker ->
                        BubbleCard {
                            val change = blocker.change
                            Text(
                                text = blocker.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            if (change != null) {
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
                                    if (change.change.isNotBlank()) {
                                        StatusPill(
                                            text = change.change,
                                            tone = PillTone.ERROR
                                        )
                                    }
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
                if (preview.notes.isNotEmpty()) {
                    DormantValuesNote(notes = preview.notes)
                }
                if (preview.clockWarning) {
                    Text(
                        text = copy.clockWarning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                if (fullImageSync) {
                    Text(
                        text = GateConnTypes.fullImageSyncNoteFor(systemFamily),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "${copy.physicalGate} ${copy.postSendCheck}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (preview.changes.isEmpty()) {
                    val blocks = preview.changedBlocks.keys.joinToString(", ")
                    Text(
                        when {
                            blocks.isNotBlank() -> "Changed blocks: $blocks"
                            preview.portalReconcilePending -> "A previous DK Cloud send still needs to finish syncing."
                            preview.nonBinaryPending -> "Saved settings still need to be sent to DK Cloud."
                            else -> "No changes to send."
                        }
                    )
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
                enabled = writesEnabled && !fenceState.actionDisabled && hasDiffHash,
                colors = if (forceOverwrite) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                } else {
                    ButtonDefaults.buttonColors()
                }
            ) { Text(if (forceOverwrite) "Overwrite" else "Send to gate") }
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
 * Only `state == "done"` resolves to 100% completion.
 */
fun parseJobProgress(job: JobDto): JobProgressInfo {
    val lines = job.log
    if (job.state == "done") {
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
        val outOfBand = job.sendResult != JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT &&
            job.recovery == null &&
            job.errorCode == JobErrorCode.BOARD_CHANGED_OUT_OF_BAND
        val recovery = job.recovery?.takeIf { it != CloudRecoveryAction.UNKNOWN }
        val fallbackLabel = when {
            job.sendResult == JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT ->
                "The last send had arrived. Changes are still waiting."

            outOfBand -> "The gate was changed outside this app since your last pull."

            recovery == CloudRecoveryAction.OVERWRITE -> "Values changed in DK Cloud since your last sync."

            recovery == CloudRecoveryAction.RETRY -> "The send did not complete. Try sending again."

            recovery == CloudRecoveryAction.REPAIR_IN_PORTAL -> "Fix this in DK Cloud before sending again."

            recovery == CloudRecoveryAction.CHECK_PULL ->
                "Unable to confirm whether the gate received the change. Pull to check."

            job.sendResult == JobSendResult.STOPPED_BEFORE_SEND ->
                "Nothing was sent"

            else -> "Job failed"
        }
        return JobProgressInfo(
            percent = latestPercent,
            statusLabel = job.error?.takeIf { it.isNotBlank() } ?: fallbackLabel,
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

@Composable
private fun CloudConflictsSummary(conflicts: List<CloudConflictItemDto>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        conflicts.forEach { item ->
            val label = buildString {
                append(item.kind.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() })
                if (!item.directoryCode.isNullOrBlank()) {
                    append(" ")
                    append(item.directoryCode)
                }
            }
            val fields = item.fields.joinToString(", ")
            BubbleCard {
                Text(label, style = MaterialTheme.typography.titleSmall)
                if (fields.isNotBlank()) {
                    Text(
                        fields,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

internal fun formatJobTitle(what: String?, state: String, sendResult: JobSendResult? = null): String {
    val w = what?.lowercase().orEmpty()
    if (state == "done") {
        return when (w) {
            "transactions" -> "Transactions pulled"

            "residents" -> "Residents pulled"

            "send" -> if (sendResult == JobSendResult.EARLIER_SEND_ARRIVED) {
                "The last send had arrived. Nothing more to send."
            } else {
                "Sent to gate"
            }

            else -> "Gate job complete"
        }
    }
    if (state == "failed") {
        when (sendResult) {
            JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT ->
                return "The last send had arrived. Changes are still waiting."

            JobSendResult.STOPPED_BEFORE_SEND ->
                return "Nothing was sent"

            else -> Unit
        }
    }
    return when (w) {
        "transactions" -> "Pulling transactions"
        "residents" -> "Pulling residents"
        "send" -> "Sending to gate"
        "" -> "Gate job"
        else -> "Gate job ($what)"
    }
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
    onRequestOverwrite: ((Long, Boolean) -> Unit)? = null,
    onRetrySend: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val nowMs = rememberFenceClockMs(fencedCheckPullUntil(job))
    val progressInfo = remember(job.state, job.errorCode, job.recovery, job.sendResult, job.log, job.error) {
        parseJobProgress(job)
    }
    val recoveryView = remember(job, isAdmin, nowMs) { resolveJobRecovery(job, isAdmin, nowMs) }
    var showRawLog by remember { mutableStateOf(false) }
    var openLinkError by remember(job.recovery, job.sendResult) { mutableStateOf<String?>(null) }
    val canOverwrite = progressInfo.isOutOfBandConflict || recoveryView?.showOverwrite == true
    val activeConflictGen = if (canOverwrite) conflictGeneration else null
    val actionsDisabled = actionBusy || awaitingReplacement
    val logScroll = rememberScrollState()
    if (showRawLog) {
        LaunchedEffect(job.log.size) {
            logScroll.animateScrollTo(logScroll.maxValue)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = formatJobTitle(
                    what = job.what,
                    state = job.state,
                    sendResult = job.sendResult
                )
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val jobError = job.error?.takeIf { it.isNotBlank() }
                if (jobError != null) {
                    ErrorBanner(jobError)
                } else if (progressInfo.isOutOfBandConflict) {
                    ErrorBanner(progressInfo.statusLabel)
                }
                if (recoveryView != null &&
                    recoveryView.instruction.isNotBlank() &&
                    recoveryView.instruction != jobError
                ) {
                    NoticeBanner(
                        message = recoveryView.instruction,
                        isWarning = recoveryView.pullDisabled || recoveryView.retryDisabled
                    )
                }
                if (!actionError.isNullOrBlank()) {
                    ErrorBanner(actionError)
                }
                if (!openLinkError.isNullOrBlank()) {
                    ErrorBanner(openLinkError.orEmpty())
                }
                if (job.conflicts.isNotEmpty() && job.sendResult != JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT) {
                    CloudConflictsSummary(job.conflicts)
                }
                if (actionBusy || awaitingReplacement) {
                    StatusPill(
                        if (actionBusy) "Starting job…" else "Waiting for new job status…",
                        tone = PillTone.PRIMARY
                    )
                }
                when {
                    progressInfo.isOutOfBandConflict -> {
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
                            if (isAdmin && onRequestOverwrite != null) {
                                Button(
                                    enabled = !actionsDisabled && activeConflictGen != null,
                                    onClick = {
                                        activeConflictGen?.let { gen ->
                                            onDismiss()
                                            onRequestOverwrite(gen, false)
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) { Text("Overwrite") }
                            }
                        }
                    }

                    recoveryView != null -> {
                        if (recoveryView.showOverwrite && onRequestOverwrite != null) {
                            Button(
                                enabled = !actionsDisabled && activeConflictGen != null,
                                onClick = {
                                    activeConflictGen?.let { gen ->
                                        onDismiss()
                                        onRequestOverwrite(gen, true)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Overwrite") }
                        }
                        val pullAction = onPullResidents.takeIf { recoveryView.showPull }
                        val retryAction = onRetrySend.takeIf { recoveryView.showRetry }
                        val pullButton: @Composable (Modifier) -> Unit = { mod ->
                            FilledTonalButton(
                                enabled = !actionsDisabled && !recoveryView.pullDisabled,
                                onClick = { pullAction?.invoke() },
                                modifier = mod
                            ) { Text("Pull residents") }
                        }
                        val retryButton: @Composable (Modifier) -> Unit = { mod ->
                            FilledTonalButton(
                                enabled = !actionsDisabled && !recoveryView.retryDisabled,
                                onClick = {
                                    onDismiss()
                                    retryAction?.invoke()
                                },
                                modifier = mod
                            ) { Text("Send again") }
                        }
                        if (pullAction != null && retryAction != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                pullButton(Modifier.weight(1f))
                                retryButton(Modifier.weight(1f))
                            }
                        } else {
                            if (pullAction != null) pullButton(Modifier.fillMaxWidth())
                            if (retryAction != null) retryButton(Modifier.fillMaxWidth())
                        }
                        if (recoveryView.showPortalLink) {
                            FilledTonalButton(
                                onClick = {
                                    runCatchingNonFatal { uriHandler.openUri(GateConnTypes.DK_CLOUD_PORTAL_URL) }
                                        .onFailure {
                                            openLinkError =
                                                "No browser found. Open ${GateConnTypes.DK_CLOUD_PORTAL_URL} directly."
                                        }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Open DK Cloud") }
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
    onPrepareRelayRename: ((relay: Int) -> Unit)? = null,
    onClearRelayRename: (() -> Unit)? = null,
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
                                        editingName = ""
                                        onPrepareRelayRename?.invoke(relayNum)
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
                    val renameBase = state.relayRenameBase?.takeIf { it.relay == relayNum }
                    val renameReady = renameBase != null && !state.relayRenameSaving
                    var seededRenameFor by remember(relayNum) { mutableStateOf<Int?>(null) }
                    LaunchedEffect(state.relayRenameEditing, state.relayRenameSaving) {
                        if (editingRelay == relayNum && state.relayRenameEditing == null && !state.relayRenameSaving) {
                            editingRelay = null
                            seededRenameFor = null
                        }
                    }
                    LaunchedEffect(renameBase?.relay) {
                        if (renameBase != null && seededRenameFor != renameBase.relay) {
                            editingName = renameBase.label
                            seededRenameFor = renameBase.relay
                        }
                    }
                    state.relayRenameError?.let { renameErr ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = renameErr,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f)
                            )
                            if (renameBase == null && !state.relayRenameLoading) {
                                TextButton(onClick = { onPrepareRelayRename?.invoke(relayNum) }) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextField(
                            value = editingName,
                            onValueChange = { editingName = it.take(maxRelayNameLen) },
                            label = { Text("Relay name") },
                            placeholder = {
                                Text(
                                    when {
                                        renameBase != null -> "Relay $relayNum"
                                        state.relayRenameLoading -> "Loading…"
                                        else -> "Retry to load"
                                    }
                                )
                            },
                            singleLine = true,
                            enabled = renameReady,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            enabled = !state.relayRenameSaving,
                            onClick = {
                                editingRelay = null
                                onClearRelayRename?.invoke()
                            }
                        ) { Text("Cancel") }
                        Button(
                            enabled = renameReady,
                            onClick = {
                                val next = if (is1812) {
                                    normalize1812RelayName(editingName)
                                } else {
                                    editingName.trim().ifBlank { "Relay $relayNum" }
                                }
                                onRenameRelay(relayNum, next)
                            }
                        ) { Text(if (state.relayRenameSaving) "Saving…" else "Save") }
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
