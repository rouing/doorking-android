package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.ScheduleDto
import com.doorking.gate.core.network.ScheduleInputDto
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.TimePickerField
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import com.doorking.gate.core.ui.formatLocalDateTime
import kotlinx.coroutines.launch

private val HHMM_REGEX = Regex("^\\d{2}:\\d{2}$")
private val DAY_LABELS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
private val ACTION_OPTIONS = listOf(
    "send" to "Send changes",
    "residents" to "Pull residents",
    "transactions" to "Pull transactions",
    "snapshots" to "Fetch snapshots"
)

internal suspend fun saveScheduleChecked(
    api: DoorkingApi,
    gatePhone: String,
    existingId: String?,
    input: ScheduleInputDto
) {
    if (existingId == null) {
        api.createSchedule(gatePhone, input)
    } else {
        api.updateSchedule(gatePhone, existingId, input)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SchedulesScreen(
    gatePhone: String,
    api: DoorkingApi,
    isAdmin: Boolean,
    supportsServerInitiated: Boolean = true,
    capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    onMessage: (String) -> Unit = {}
) {
    val writesEnabled = capabilities.writesEnabled
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var schedules by remember { mutableStateOf<List<ScheduleDto>>(emptyList()) }
    var editing by remember { mutableStateOf<ScheduleDto?>(null) }
    var deleteTarget by remember { mutableStateOf<ScheduleDto?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load(initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        error = null
        runCatchingNonFatal { api.getSchedules(gatePhone).schedules }
            .onSuccess {
                schedules = it
                loading = false
                refreshing = false
            }
            .onFailure {
                error = ApiClientFactory.parseErrorMessage(it)
                loading = false
                refreshing = false
            }
    }

    LaunchedEffect(gatePhone) { load(initial = true) }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${target.time} schedule?") },
            text = { Text("Stops future automatic runs for this schedule.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    enabled = !submitting,
                    onClick = {
                        if (submitting) return@Button
                        deleteTarget = null
                        submitting = true
                        scope.launch {
                            runCatchingNonFatal {
                                val res = api.deleteSchedule(gatePhone, target.id)
                                if (!res.ok) error("Delete failed.")
                            }
                                .onSuccess {
                                    onMessage("Schedule deleted.")
                                    load()
                                }
                                .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                            submitting = false
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }

    if (showCreate || editing != null) {
        val sheetState = rememberExpandedModalSheetState()
        var sheetError by remember(editing, showCreate) { mutableStateOf<String?>(null) }
        ModalBottomSheet(
            onDismissRequest = {
                if (!submitting) {
                    showCreate = false
                    editing = null
                }
            },
            sheetState = sheetState
        ) {
            ScheduleEditorSheet(
                existing = editing,
                supportsServerInitiated = supportsServerInitiated,
                writesEnabled = writesEnabled,
                saving = submitting,
                saveError = sheetError,
                onSave = { input ->
                    if (submitting) return@ScheduleEditorSheet
                    val target = editing
                    submitting = true
                    sheetError = null
                    scope.launch {
                        runCatchingNonFatal {
                            saveScheduleChecked(api, gatePhone, target?.id, input)
                        }
                            .onSuccess {
                                showCreate = false
                                editing = null
                                onMessage("Schedule saved.")
                                load()
                            }
                            .onFailure {
                                val msg = ApiClientFactory.parseErrorMessage(it)
                                sheetError = msg
                                error = msg
                            }
                        submitting = false
                    }
                },
                onCancel = {
                    if (!submitting) {
                        showCreate = false
                        editing = null
                    }
                }
            )
        }
    }

    if (loading && schedules.isEmpty()) {
        FullScreenLoading(label = "Loading schedules…")
        return
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { scope.launch { load(initial = false) } },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            error?.let { err ->
                item(key = "err", contentType = "error") {
                    ErrorBanner(err, onRetry = { scope.launch { load(initial = false) } })
                }
            }

            if (!supportsServerInitiated) {
                item(key = "local_serial_note", contentType = "info") {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = GateConnTypes.LOCAL_SERIAL_SCHEDULES_NOTE,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            if (capabilities.manualRelayRefreshOnly) {
                item(key = "series1812_tcp_note", contentType = "info") {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = SERIES1812_SCHEDULE_TCP_NOTE,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            if (supportsServerInitiated && !writesEnabled) {
                item(key = "writes_disabled_note", contentType = "info") {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = SERIES1812_WRITES_DISABLED_SCHEDULES_NOTE,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            if (isAdmin) {
                item(key = "add", contentType = "add_button") {
                    Button(onClick = { showCreate = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Text("Add schedule", modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }

            if (schedules.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    BubbleCard {
                        Text("No schedules", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Create a schedule to automatically pull transactions, fetch camera clips, or send working-copy changes.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(schedules, key = { it.id }, contentType = { "schedule_card" }) { sch ->
                    BubbleCard(
                        onClick = if (isAdmin) {
                            { editing = sch }
                        } else {
                            null
                        }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(sch.time, style = MaterialTheme.typography.titleMedium)
                                StatusPill(
                                    text = if (sch.queued) {
                                        "Queued"
                                    } else if (sch.enabled) {
                                        "Enabled"
                                    } else {
                                        "Paused"
                                    },
                                    tone = if (sch.queued) {
                                        PillTone.WARNING
                                    } else if (sch.enabled) {
                                        PillTone.SUCCESS
                                    } else {
                                        PillTone.NEUTRAL
                                    }
                                )
                            }
                            if (isAdmin) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    IconButton(
                                        enabled = !submitting,
                                        onClick = {
                                            if (submitting) return@IconButton
                                            submitting = true
                                            scope.launch {
                                                runCatchingNonFatal {
                                                    val res = api.runScheduleNow(gatePhone, sch.id)
                                                    if (!res.ok) error("Could not queue schedule.")
                                                }
                                                    .onSuccess {
                                                        onMessage("Schedule queued to run now.")
                                                        load()
                                                    }
                                                    .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                                submitting = false
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Rounded.PlayArrow,
                                            contentDescription = "Run ${sch.time} schedule now"
                                        )
                                    }
                                    IconButton(onClick = { deleteTarget = sch }) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Delete ${sch.time} schedule",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            sch.days.sorted().forEach { d ->
                                StatusPill(DAY_LABELS.getOrElse(d) { "$d" }, tone = PillTone.PRIMARY)
                            }
                            sch.actions.forEach { a ->
                                StatusPill(
                                    ACTION_OPTIONS.firstOrNull {
                                        it.first == a
                                    }?.second ?: a,
                                    tone = PillTone.NEUTRAL
                                )
                            }
                        }
                        val formattedNextRun = formatLocalDateTime(sch.nextRun)
                        if (formattedNextRun.isNotBlank()) {
                            Text(
                                "Next run: $formattedNextRun",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
private fun ScheduleEditorSheet(
    existing: ScheduleDto?,
    supportsServerInitiated: Boolean = true,
    writesEnabled: Boolean = true,
    saving: Boolean = false,
    saveError: String? = null,
    onSave: (ScheduleInputDto) -> Unit,
    onCancel: () -> Unit
) {
    val allowedOptions = remember(supportsServerInitiated) {
        if (supportsServerInitiated) ACTION_OPTIONS else ACTION_OPTIONS.filter { it.first == "snapshots" }
    }
    var time by remember(existing) { mutableStateOf(existing?.time ?: "02:00") }
    var enabled by remember(existing) { mutableStateOf(existing?.enabled ?: true) }
    var days by remember(existing) { mutableStateOf((existing?.days ?: listOf(0, 1, 2, 3, 4, 5, 6)).toSet()) }
    var actions by remember(existing, supportsServerInitiated, writesEnabled) {
        val raw = if (supportsServerInitiated) {
            existing?.actions ?: listOf("transactions")
        } else {
            listOf("snapshots")
        }
        val initial = if (writesEnabled) raw else raw.filterNot { it == "send" }
        mutableStateOf(initial.toSet())
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (existing == null) "Add schedule" else "Edit schedule", style = MaterialTheme.typography.titleLarge)
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = enabled,
                        role = Role.Switch,
                        onValueChange = { enabled = it }
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Enabled", style = MaterialTheme.typography.labelLarge)
                Switch(checked = enabled, onCheckedChange = null)
            }
        }

        TimePickerField(
            label = "Time (24h HH:MM)",
            value = time,
            onValueChange = { if (it.isNotBlank()) time = it },
            allowClear = false,
            modifier = Modifier.fillMaxWidth()
        )

        Text("Days", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DAY_LABELS.forEachIndexed { idx, label ->
                val active = idx in days
                FilterChip(
                    selected = active,
                    onClick = { days = if (active) days - idx else days + idx },
                    label = { Text(label) }
                )
            }
        }

        Text("Transfers", style = MaterialTheme.typography.labelLarge)
        if (!supportsServerInitiated) {
            Text(
                text = GateConnTypes.LOCAL_SERIAL_SCHEDULES_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (supportsServerInitiated && !writesEnabled) {
            Text(
                text = SERIES1812_WRITES_DISABLED_SCHEDULES_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            allowedOptions.forEach { (id, label) ->
                val disabled = id == "send" && !writesEnabled
                val active = !disabled && id in actions
                FilterChip(
                    selected = active,
                    enabled = !disabled,
                    onClick = {
                        if (!disabled) {
                            actions = if (active) actions - id else actions + id
                        }
                    },
                    label = { Text(label) }
                )
            }
        }

        saveError?.let { ErrorBanner(it) }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                enabled = !saving,
                onClick = onCancel,
                modifier = Modifier.weight(1f)
            ) { Text("Cancel") }
            Button(
                enabled = !saving && HHMM_REGEX.matches(time) && days.isNotEmpty() && actions.isNotEmpty(),
                modifier = Modifier.weight(1.4f),
                onClick = {
                    onSave(
                        ScheduleInputDto(
                            days = days.sorted(),
                            time = time,
                            actions = actions.toList(),
                            enabled = enabled
                        )
                    )
                }
            ) { Text(if (saving) "Saving…" else "Save schedule") }
        }
        Spacer(Modifier.height(16.dp))
    }
}
