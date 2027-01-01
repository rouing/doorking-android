package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.CameraSettingsDto
import com.doorking.gate.core.network.CameraTestChannelDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.NO_BORDER
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.isAsciiDigit
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val CAMERA_MODE_OPTIONS = listOf("snapshots" to "Snapshots", "video" to "Video")
private val CAMERA_FRAME_OPTIONS = listOf(1, 2, 3, 4, 6)
private val CAMERA_FRAMES_AFTER_OPTIONS = listOf(0, 1, 2, 3, 4, 6)
private val CAMERA_CLIP_TRIES_OPTIONS = listOf(1, 2, 3, 4, 5)
private val CAMERA_EVENT_OPTIONS = listOf("access" to "Access events", "all" to "All events")
private val CAMERA_KEEP_DAYS_OPTIONS = listOf(0 to "Forever", 15 to "15d", 30 to "30d", 60 to "60d", 90 to "90d")
private const val MAX_CAMERA_CHANNELS = 8
private const val DEFAULT_CAMERA_CHANNEL_ROWS = 4

internal data class CameraChannelFormRow(
    val channel: String = "",
    val name: String = "",
    val relays: List<Int> = emptyList()
)

internal data class CameraFormState(
    val enabled: Boolean = true,
    val serial: String = "",
    val username: String = "",
    val password: String = "",
    val clockOffset: String = "0",
    val mode: String = "snapshots",
    val frames: Int = 3,
    val framesAfter: Int = 0,
    val clipTries: Int = 2,
    val events: String = "access",
    val keepDays: Int = 0,
    val backfillHours: String = "24",
    val channels: List<CameraChannelFormRow> = defaultCameraChannelRows(null)
)

internal fun defaultCameraChannelRows(saved: CameraSettingsDto?): List<CameraChannelFormRow> {
    val existing = saved?.channels.orEmpty()
    if (existing.isNotEmpty()) {
        return existing.take(MAX_CAMERA_CHANNELS).map { ch ->
            CameraChannelFormRow(
                channel = ch.channel.toString(),
                name = ch.name,
                relays = ch.relays.distinct().sorted()
            )
        }
    }
    return List(DEFAULT_CAMERA_CHANNEL_ROWS) { CameraChannelFormRow() }
}

internal fun cameraFormStateFrom(saved: CameraSettingsDto?): CameraFormState = if (saved == null) {
    CameraFormState()
} else {
    CameraFormState(
        enabled = saved.enabled,
        serial = saved.serial,
        username = saved.username,
        password = "",
        clockOffset = saved.clockOffset.toString(),
        mode = saved.mode.ifBlank { "snapshots" },
        frames = saved.frames,
        framesAfter = saved.framesAfter,
        clipTries = saved.clipTries,
        events = saved.events.ifBlank { "access" },
        keepDays = saved.keepDays,
        backfillHours = saved.backfillHours.toString(),
        channels = defaultCameraChannelRows(saved)
    )
}

internal fun shouldConfirmCameraRetention(previousKeepDays: Int, nextKeepDays: Int): Boolean =
    nextKeepDays > 0 && (previousKeepDays == 0 || nextKeepDays < previousKeepDays)

internal fun buildCameraSettingsPayload(form: CameraFormState): JsonObject {
    val channelsJson = JsonArray(
        form.channels.mapNotNull { row ->
            val trimmedChannel = row.channel.trim()
            if (trimmedChannel.isEmpty()) return@mapNotNull null
            buildJsonObject {
                val parsed = trimmedChannel.toIntOrNull()
                if (parsed != null) {
                    put("channel", JsonPrimitive(parsed))
                } else {
                    put("channel", JsonPrimitive(trimmedChannel))
                }
                put("name", JsonPrimitive(row.name.trim().take(40)))
                put("relays", JsonArray(row.relays.distinct().sorted().map { JsonPrimitive(it) }))
            }
        }
    )
    val clockTrimmed = form.clockOffset.trim()
    val backfillTrimmed = form.backfillHours.trim()
    return buildJsonObject {
        put("enabled", JsonPrimitive(form.enabled))
        put("serial", JsonPrimitive(form.serial.trim()))
        put("username", JsonPrimitive(form.username.trim()))
        if (form.password.isNotEmpty()) {
            put("password", JsonPrimitive(form.password))
        }
        val clockInt = if (clockTrimmed.isEmpty()) 0 else clockTrimmed.toIntOrNull()
        if (clockInt !=
            null
        ) {
            put("clockOffset", JsonPrimitive(clockInt))
        } else {
            put("clockOffset", JsonPrimitive(clockTrimmed))
        }
        put("mode", JsonPrimitive(form.mode))
        put("frames", JsonPrimitive(form.frames))
        put("framesAfter", JsonPrimitive(form.framesAfter))
        put("clipTries", JsonPrimitive(form.clipTries))
        put("events", JsonPrimitive(form.events))
        val backfillInt = if (backfillTrimmed.isEmpty()) 24 else backfillTrimmed.toIntOrNull()
        if (backfillInt !=
            null
        ) {
            put("backfillHours", JsonPrimitive(backfillInt))
        } else {
            put("backfillHours", JsonPrimitive(backfillTrimmed))
        }
        put("keepDays", JsonPrimitive(form.keepDays))
        put("channels", channelsJson)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun CameraSettingsSection(
    gatePhone: String,
    api: DoorkingApi,
    cameraTestApi: DoorkingApi,
    cameras: CameraSettingsDto?,
    syncVersion: Int,
    gateRelays: List<Int>,
    relayLabels: Map<String, String>,
    onMessage: (String) -> Unit,
    onCamerasChanged: suspend () -> Unit
) {
    var form by remember(gatePhone, cameras, syncVersion) { mutableStateOf(cameraFormStateFrom(cameras)) }
    var saving by remember(gatePhone) { mutableStateOf(false) }
    var testing by remember(gatePhone) { mutableStateOf(false) }
    var deleting by remember(gatePhone) { mutableStateOf(false) }
    var statusMessage by remember(gatePhone) { mutableStateOf<String?>(null) }
    var errorMessage by remember(gatePhone) { mutableStateOf<String?>(null) }
    var testResults by remember(gatePhone) { mutableStateOf<List<CameraTestChannelDto>?>(null) }
    var confirmRetention by remember(gatePhone) { mutableStateOf(false) }
    var confirmDeleteCamera by remember(gatePhone) { mutableStateOf(false) }
    var confirmDeleteSnapshots by remember(gatePhone) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val hasSavedSettings = cameras != null
    val busy = saving || testing || deleting
    val isVideo = form.mode == "video"

    fun performSave() {
        errorMessage = null
        statusMessage = null
        saving = true
        val payload = buildCameraSettingsPayload(form)
        scope.launch {
            runCatchingNonFatal {
                api.saveCameras(gatePhone, payload)
            }
                .onSuccess {
                    saving = false
                    form = form.copy(password = "")
                    statusMessage = "Saved. Use Test cameras to verify the login and channels."
                    onMessage("Camera settings saved.")
                    onCamerasChanged()
                }
                .onFailure {
                    saving = false
                    errorMessage = ApiClientFactory.parseErrorMessage(it, "Save failed")
                }
        }
    }

    if (confirmRetention) {
        val keep = form.keepDays
        AlertDialog(
            onDismissRequest = { confirmRetention = false },
            title = { Text("Keep pictures for $keep days?") },
            text = {
                Text(
                    "Pictures and videos older than $keep days are deleted now, and each day from then on. This cannot be undone."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmRetention = false
                        performSave()
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { confirmRetention = false }) { Text("Cancel") } }
        )
    }

    if (confirmDeleteCamera) {
        AlertDialog(
            onDismissRequest = { confirmDeleteCamera = false },
            title = { Text("Remove camera settings?") },
            text = {
                Text("Removes the recorder credentials and channel settings for this gate. Saved snapshots are kept.")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmDeleteCamera = false
                        errorMessage = null
                        statusMessage = null
                        deleting = true
                        scope.launch {
                            runCatchingNonFatal {
                                api.deleteCameras(gatePhone)
                            }
                                .onSuccess {
                                    deleting = false
                                    testResults = null
                                    statusMessage = "Camera settings removed."
                                    onMessage("Camera settings removed.")
                                    onCamerasChanged()
                                }
                                .onFailure {
                                    deleting = false
                                    errorMessage = ApiClientFactory.parseErrorMessage(it, "Remove failed")
                                }
                        }
                    }
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteCamera = false }) { Text("Cancel") } }
        )
    }

    if (confirmDeleteSnapshots) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSnapshots = false },
            title = { Text("Delete all saved snapshots?") },
            text = {
                Text(
                    "Permanently deletes every saved picture and video for this gate. This cannot be undone. Transactions still in the backfill window get new pictures on the next snapshot run."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmDeleteSnapshots = false
                        errorMessage = null
                        statusMessage = null
                        deleting = true
                        scope.launch {
                            runCatchingNonFatal {
                                api.deleteAllSnapshots(gatePhone)
                            }
                                .onSuccess { reply ->
                                    deleting = false
                                    testResults = null
                                    val files = reply?.files ?: 0
                                    val minutes = reply?.minutes ?: 0
                                    val summary = "Deleted $files file(s) across $minutes minute(s)."
                                    statusMessage = summary
                                    onMessage(summary)
                                    onCamerasChanged()
                                }
                                .onFailure {
                                    deleting = false
                                    errorMessage = ApiClientFactory.parseErrorMessage(it, "Delete failed")
                                }
                        }
                    }
                ) { Text("Delete all") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteSnapshots = false }) { Text("Cancel") } }
        )
    }

    SwitchRow(
        title = "Save snapshots after transaction pulls",
        checked = form.enabled,
        onCheckedChange = { form = form.copy(enabled = it) }
    )

    TextField(
        value = form.serial,
        onValueChange = { form = form.copy(serial = it.take(32)) },
        label = { Text("Recorder serial") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth()
    )

    TextField(
        value = form.username,
        onValueChange = { form = form.copy(username = it.take(64)) },
        label = { Text("Recorder username") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth()
    )

    PasswordOutlinedField(
        value = form.password,
        onValueChange = { form = form.copy(password = it) },
        label = if (hasSavedSettings) "Recorder password (blank keeps saved)" else "Recorder password",
        modifier = Modifier.fillMaxWidth()
    )

    TextField(
        value = form.clockOffset,
        onValueChange = { raw ->
            val filtered = raw.filterIndexed { idx, ch -> ch in '0'..'9' || (ch == '-' && idx == 0) }.take(6)
            form = form.copy(clockOffset = filtered)
        },
        label = { Text("Clock offset (seconds)") },
        supportingText = { Text("Added to the gate's transaction time to match the recorder's clock.") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth()
    )

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Capture mode",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth(),
            space = 2.dp
        ) {
            CAMERA_MODE_OPTIONS.forEachIndexed { idx, (modeValue, label) ->
                SegmentedButton(
                    selected = form.mode == modeValue,
                    onClick = { form = form.copy(mode = modeValue) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = CAMERA_MODE_OPTIONS.size),
                    border = NO_BORDER,
                    colors = SegmentedButtonDefaults.colors(
                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        activeBorderColor = Color.Transparent,
                        inactiveBorderColor = Color.Transparent
                    ),
                    label = { Text(label, maxLines = 1) }
                )
            }
        }
        if (CAMERA_MODE_OPTIONS.none { it.first == form.mode }) {
            Text(
                text = "Stored mode: ${form.mode}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (!isVideo) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Frames per transaction",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CAMERA_FRAME_OPTIONS.forEach { count ->
                    FilterChip(
                        selected = form.frames == count,
                        onClick = { form = form.copy(frames = count) },
                        label = { Text(count.toString()) }
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Frames after the minute",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CAMERA_FRAMES_AFTER_OPTIONS.forEach { count ->
                    FilterChip(
                        selected = form.framesAfter == count,
                        onClick = { form = form.copy(framesAfter = count) },
                        label = { Text(count.toString()) }
                    )
                }
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Video tries",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CAMERA_CLIP_TRIES_OPTIONS.forEach { tries ->
                    FilterChip(
                        selected = form.clipTries == tries,
                        onClick = { form = form.copy(clipTries = tries) },
                        label = { Text(tries.toString()) }
                    )
                }
            }
            Text(
                text = "Saves 2-minute clips at full recorder quality from the start of each matching minute.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Transactions to capture",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CAMERA_EVENT_OPTIONS.forEach { (eventValue, label) ->
                FilterChip(
                    selected = form.events == eventValue,
                    onClick = { form = form.copy(events = eventValue) },
                    label = { Text(label) }
                )
            }
        }
        if (CAMERA_EVENT_OPTIONS.none { it.first == form.events }) {
            Text(
                text = "Stored events: ${form.events}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Keep snapshots",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CAMERA_KEEP_DAYS_OPTIONS.forEach { (days, label) ->
                FilterChip(
                    selected = form.keepDays == days,
                    onClick = { form = form.copy(keepDays = days) },
                    label = { Text(label) }
                )
            }
        }
    }

    TextField(
        value = form.backfillHours,
        onValueChange = { raw ->
            form = form.copy(backfillHours = raw.filter(Char::isAsciiDigit).take(3))
        },
        label = { Text("Backfill window (hours)") },
        supportingText = { Text("0–720 hours to look back when pulling transactions.") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth()
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Channels (${form.channels.size}/$MAX_CAMERA_CHANNELS)",
            style = MaterialTheme.typography.titleSmall
        )
        form.channels.forEachIndexed { idx, row ->
            val canRemove = form.channels.size > 1
            BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        value = row.channel,
                        onValueChange = { raw ->
                            val updated = form.channels.toMutableList()
                            updated[idx] = row.copy(channel = raw.filter(Char::isAsciiDigit).take(2))
                            form = form.copy(channels = updated)
                        },
                        label = { Text("Ch #") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(80.dp)
                    )
                    TextField(
                        value = row.name,
                        onValueChange = { raw ->
                            val updated = form.channels.toMutableList()
                            updated[idx] = row.copy(name = raw.take(40))
                            form = form.copy(channels = updated)
                        },
                        label = { Text("Camera name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        enabled = canRemove,
                        onClick = {
                            val updated = form.channels.toMutableList()
                            updated.removeAt(idx)
                            form = form.copy(channels = updated)
                        }
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "Remove channel row ${idx + 1}",
                            tint = if (canRemove) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                            }
                        )
                    }
                }
                if (gateRelays.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = row.relays.isEmpty(),
                            onClick = {
                                val updated = form.channels.toMutableList()
                                updated[idx] = row.copy(relays = emptyList())
                                form = form.copy(channels = updated)
                            },
                            label = { Text("All relays") }
                        )
                        gateRelays.forEach { relay ->
                            val selected = relay in row.relays
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val nextRelays = if (selected) {
                                        row.relays.filterNot { it == relay }
                                    } else {
                                        (row.relays + relay).distinct().sorted()
                                    }
                                    val updated = form.channels.toMutableList()
                                    updated[idx] = row.copy(relays = nextRelays)
                                    form = form.copy(channels = updated)
                                },
                                label = { Text(relayDisplayName(relayLabels, relay)) }
                            )
                        }
                    }
                }
            }
        }
        if (form.channels.size < MAX_CAMERA_CHANNELS) {
            OutlinedButton(
                onClick = {
                    form = form.copy(channels = form.channels + CameraChannelFormRow())
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Add channel")
            }
        }
    }

    Button(
        onClick = {
            if (shouldConfirmCameraRetention(cameras?.keepDays ?: 0, form.keepDays)) {
                confirmRetention = true
            } else {
                performSave()
            }
        },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (saving) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Saving…")
        } else {
            Text("Save camera settings")
        }
    }

    FilledTonalButton(
        onClick = {
            errorMessage = null
            testResults = null
            statusMessage = "Connecting to the recorder… (up to a minute)"
            testing = true
            scope.launch {
                runCatchingNonFatal {
                    cameraTestApi.testCameras(gatePhone).channels
                }
                    .onSuccess { results ->
                        testing = false
                        testResults = results
                        val okCount = results.count { !it.file.isNullOrBlank() }
                        statusMessage = "Live pictures from $okCount of ${results.size} channel(s)."
                    }
                    .onFailure {
                        testing = false
                        statusMessage = null
                        errorMessage = "Test failed: ${ApiClientFactory.parseErrorMessage(it, "Unable to connect")}"
                    }
            }
        },
        enabled = hasSavedSettings && !busy,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (testing) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Testing cameras…")
        } else {
            Text("Test cameras")
        }
    }

    OutlinedButton(
        onClick = { confirmDeleteCamera = true },
        enabled = hasSavedSettings && !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("Remove camera settings")
    }

    OutlinedButton(
        onClick = { confirmDeleteSnapshots = true },
        enabled = hasSavedSettings && !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("Delete all snapshots")
    }

    statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
        Text(
            text = msg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
        ErrorBanner(err)
    }

    testResults?.takeIf { it.isNotEmpty() }?.let { results ->
        BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Text("Test results", style = MaterialTheme.typography.titleSmall)
            results.forEach { ch ->
                val ok = !ch.file.isNullOrBlank()
                val label = ch.name.ifBlank { "Channel ${ch.channel}" }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        text = if (ok) "Ch ${ch.channel} OK" else "Ch ${ch.channel} Error",
                        tone = if (ok) PillTone.SUCCESS else PillTone.ERROR
                    )
                    Text(
                        text = if (ok) {
                            "$label (${ch.file})"
                        } else {
                            "$label: ${ch.error?.ifBlank {
                                "Failed"
                            } ?: "Failed"}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
