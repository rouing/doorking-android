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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.doorking.gate.core.ui.IntListSaver
import com.doorking.gate.core.ui.StringListSaver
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
    var editingScheduleId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<ScheduleDto?>(null) }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val editing = editingScheduleId?.let { id -> schedules.find { it.id == id } }

    suspend fun load(initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        error = null
        runCatchingNonFatal { api.getSchedules(gatePhone).schedules }
            .onSuccess {
                schedules = it
                if (editingScheduleId != null && it.none { sch -> sch.id == editingScheduleId }) {
                    editingScheduleId = null
                }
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
        var sheetError by remember(editingScheduleId, showCreate) { mutableStateOf<String?>(null) }
        ModalBottomSheet(
            onDismissRequest = {
                if (!submitting) {
                    showCreate = false
                    editingScheduleId = null
                }
            },
            sheetState = sheetState
        ) {
            key(editingScheduleId ?: "__new__") {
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
                                    editingScheduleId = null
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
                            editingScheduleId = null
                        }
                    }
                )
            }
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
                    Button(
                        onClick = {
                            editingScheduleId = null
                            showCreate = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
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
                            { editingScheduleId = sch.id }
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

internal fun initialScheduleActions(existing: ScheduleDto?, supportsServerInitiated: Boolean): Set<String> = when {
    existing != null -> existing.actions.toSet()
    supportsServerInitiated -> setOf("transactions")
    else -> setOf("snapshots")
}

internal fun isScheduleActionSupported(
    action: String,
    supportsServerInitiated: Boolean,
    writesEnabled: Boolean
): Boolean = when (action) {
    "send" -> supportsServerInitiated && writesEnabled
    "snapshots" -> true
    else -> supportsServerInitiated && ACTION_OPTIONS.any { it.first == action }
}

internal data class ScheduleActionDraftState(
    val displayedOptions: List<Pair<String, String>>,
    val staleUnsupportedActions: Set<String>
)

internal fun scheduleActionDraftState(
    existingActions: Collection<String>,
    selectedActions: Collection<String>,
    supportsServerInitiated: Boolean,
    writesEnabled: Boolean
): ScheduleActionDraftState {
    val existingSet = existingActions.toSet()
    val selectedSet = selectedActions.toSet()
    val allActionIds = existingSet + selectedSet
    val base = ACTION_OPTIONS.filter { (id, _) ->
        supportsServerInitiated || id == "snapshots" || id in allActionIds
    }
    val knownIds = ACTION_OPTIONS.map { it.first }.toSet()
    val extra = allActionIds.filterNot { it in knownIds }.sorted().map { it to it }
    val staleUnsupported = selectedSet.filterTo(sortedSetOf()) { id ->
        !isScheduleActionSupported(id, supportsServerInitiated, writesEnabled) && id !in existingSet
    }
    return ScheduleActionDraftState(
        displayedOptions = base + extra,
        staleUnsupportedActions = staleUnsupported
    )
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
    var time by rememberSaveable { mutableStateOf(existing?.time ?: "02:00") }
    var enabled by rememberSaveable { mutableStateOf(existing?.enabled ?: true) }
    var days by rememberSaveable(stateSaver = IntListSaver) {
        mutableStateOf(existing?.days ?: listOf(0, 1, 2, 3, 4, 5, 6))
    }
    var actions by rememberSaveable(stateSaver = StringListSaver) {
        mutableStateOf(initialScheduleActions(existing, supportsServerInitiated).toList())
    }
    val actionSet = actions.toSet()
    val existingActionSet = remember(existing?.actions) { existing?.actions.orEmpty().toSet() }
    val actionDraftState = remember(existingActionSet, actionSet, supportsServerInitiated, writesEnabled) {
        scheduleActionDraftState(
            existingActions = existingActionSet,
            selectedActions = actionSet,
            supportsServerInitiated = supportsServerInitiated,
            writesEnabled = writesEnabled
        )
    }
    val displayedOptions = actionDraftState.displayedOptions
    val staleUnsupportedActions = actionDraftState.staleUnsupportedActions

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
                    onClick = {
                        days = if (active) days.filterNot { it == idx } else (days + idx).distinct()
                    },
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
            displayedOptions.forEach { (id, label) ->
                val supported = isScheduleActionSupported(id, supportsServerInitiated, writesEnabled)
                val active = id in actionSet
                val isPreExistingUnsupported = !supported && id in existingActionSet
                val isStaleUnsupported = !supported && active && id !in existingActionSet
                val enabledChip = supported || isPreExistingUnsupported || isStaleUnsupported
                FilterChip(
                    selected = active,
                    enabled = enabledChip,
                    onClick = {
                        if (active && (supported || isPreExistingUnsupported || isStaleUnsupported)) {
                            actions = actions.filterNot { it == id }
                        } else if (!active && (supported || isPreExistingUnsupported)) {
                            actions = (actions + id).distinct()
                        }
                    },
                    label = {
                        Text(
                            when {
                                isStaleUnsupported -> "$label (Removed)"
                                isPreExistingUnsupported -> "$label (Inactive)"
                                else -> label
                            }
                        )
                    }
                )
            }
        }
        if (staleUnsupportedActions.isNotEmpty()) {
            val staleList = staleUnsupportedActions.joinToString(", ")
            Text(
                text = "Remove unsupported transfer(s) no longer on the schedule before saving: $staleList.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        saveError?.let { ErrorBanner(it) }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                enabled = !saving,
                onClick = onCancel,
                modifier = Modifier.weight(1f)
            ) { Text("Cancel") }
            Button(
                enabled = !saving &&
                    HHMM_REGEX.matches(time) &&
                    days.isNotEmpty() &&
                    actions.isNotEmpty() &&
                    staleUnsupportedActions.isEmpty(),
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
