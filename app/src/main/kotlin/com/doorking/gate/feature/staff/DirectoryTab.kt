package com.doorking.gate.feature.staff

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.doorking.gate.core.media.MediaItemEntry
import com.doorking.gate.core.media.MediaViewerDialog
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DeviceRangeDto
import com.doorking.gate.core.network.DormantNoteDto
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateFeaturesDto
import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.ui.StringListSaver
import com.doorking.gate.core.ui.components.AccessCredentialsSection
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.DormantValuesNote
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SearchPillBar
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import com.doorking.gate.core.ui.copySensitiveText
import com.doorking.gate.core.ui.isAsciiDigit
import com.doorking.gate.feature.gates.formatUsPhone
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient

private val DIR_MP4_EXT_REGEX = Regex("\\.mp4$", RegexOption.IGNORE_CASE)

private val residentRowSaver = Saver<ResidentRowDto?, String>(
    save = { row ->
        row?.let { ApiClientFactory.json.encodeToString(ResidentRowDto.serializer(), it) }.orEmpty()
    },
    restore = { encoded ->
        encoded.takeIf { it.isNotEmpty() }?.let {
            ApiClientFactory.json.decodeFromString(ResidentRowDto.serializer(), it)
        }
    }
)

private fun normalizeDirCode(code: String): String = code.trim().trimStart('0').ifEmpty { code.trim() }

/**
 * Hides reserved directory code 000 and completely empty placeholder slots (matching Web UI's `!isEmptySlot`).
 */
fun isVisibleDirectoryRow(row: ResidentRowDto): Boolean {
    val trimmed = row.directoryCode.trim()
    if (trimmed.isNotEmpty() && trimmed.all { it == '0' }) return false
    return row.name.isNotBlank() ||
        row.phone.isNotBlank() ||
        row.entryCode.isNotBlank() ||
        row.cards.isNotEmpty() ||
        !row.devType.isNullOrBlank() ||
        !row.deviceNumber.isNullOrBlank() ||
        !row.note.isNullOrBlank()
}

private enum class DirectorySort(val label: String) {
    NAME("Name"),
    UNIT("Unit"),
    ENTRY_CODE("Code")
}

private data class IndexedDirectoryRow(
    val row: ResidentRowDto,
    val nameLower: String,
    val dirCodeLower: String,
    val noteLower: String,
    val sortEntryCode: String
)

private fun deviceLabelForCard(devices: List<DeviceRangeDto>, card: String): String {
    val num = card.filter(Char::isAsciiDigit).toIntOrNull() ?: return "Access Card"
    val match = devices.firstOrNull { range ->
        val from = range.from.filter(Char::isAsciiDigit).toIntOrNull()
        val to = range.to.filter(Char::isAsciiDigit).toIntOrNull()
        from != null && to != null && num in from..to && range.name.isNotBlank()
    }
    return match?.name ?: "Access Card"
}

private const val MAX_CARDS_PER_ENTRY = 25
private val CARD_SPLIT_REGEX = Regex("[,\\s]+")

private fun securityLevelLabel(level: Int): String = when (level) {
    0 -> "00 · Disabled"
    1 -> "01 · Enabled (Always)"
    else -> "${level.toString().padStart(2, '0')} · Level ${level.toString().padStart(2, '0')}"
}

internal fun normalizeCardCode(raw: String): String {
    val digits = raw.filter(Char::isAsciiDigit)
    val n = digits.toIntOrNull()
    return if (n != null && n in 0..65405) n.toString().padStart(5, '0') else raw.trim()
}

internal fun parseCardInputTokens(raw: String): List<String> = raw.split(CARD_SPLIT_REGEX)
    .map { it.filter(Char::isAsciiDigit) }
    .filter { it.isNotEmpty() }
    .mapNotNull { digits ->
        val n = digits.toIntOrNull()
        if (n != null && n in 0..65405) n.toString().padStart(5, '0') else null
    }

/**
 * Identifies stored values on [row] that are currently hidden or unsupported under [capabilities],
 * [features], and [isSeries1812], so operators know they remain stored and intact when saving.
 */
internal fun residentDormantMessages(
    row: ResidentRowDto,
    capabilities: GateCapabilities,
    features: GateFeaturesDto?,
    isSeries1812: Boolean
): List<String> = buildList {
    if (isSeries1812) {
        val deviceOnly = row.deviceOnly == true || isDeviceOnlySlot1812(row.directoryCode)
        val phone = row.phone.trim()
        if (phone.isNotEmpty() && (deviceOnly || !phoneAllowedForSlot1812(row.directoryCode))) {
            add("Stored phone $phone is not used on this slot and is kept intact when saving.")
        }
        val email = row.email.orEmpty().trim()
        if (deviceOnly && email.isNotEmpty()) {
            add("Stored email $email is hidden on this device-only slot and kept intact when saving.")
        }
        return@buildList
    }
    val vendor = row.type.equals("Vendor", ignoreCase = true)
    val floorText = row.floor?.contentOrNull?.trim().orEmpty()
    if (floorText.isNotEmpty() && (vendor || !capabilities.supportsElevators || features?.floors == false)) {
        add("Floor $floorText is hidden here and kept intact when saving.")
    }
    val elevText = row.elevatorRef?.contentOrNull?.trim().orEmpty()
    if (
        elevText.isNotEmpty() &&
        elevText != "0" &&
        elevText != "1" &&
        (vendor || !capabilities.supportsElevators || features?.elevators == false)
    ) {
        add("Elevator reference $elevText is hidden here and kept intact when saving.")
    }
    val secText = row.securityLevel?.contentOrNull?.trim().orEmpty()
    if (secText.isNotEmpty() && secText != "0" && secText != "1" && !capabilities.supportsSecurityLevels) {
        add("Security level $secText is not supported by this board profile and is kept intact when saving.")
    }
    if (row.cards.isNotEmpty() && !capabilities.supportsCards) {
        val label = if (row.cards.size == 1) "1 assigned card" else "${row.cards.size} assigned cards"
        add("$label not supported by this board profile and kept intact when saving.")
    }
    val areaText = row.areaCode.trim()
    if (areaText.isNotEmpty()) {
        if (vendor) {
            add("Area code $areaText is hidden here and kept intact when saving.")
        } else if (!capabilities.supportsAreaCodes) {
            add("Area code $areaText is not supported by this board profile and is kept intact when saving.")
        }
    }
    val phoneText = row.phone.trim()
    if (vendor && phoneText.isNotEmpty()) {
        add("Phone $phoneText is hidden here and kept intact when saving.")
    }
    if (!vendor && row.hidden && !capabilities.supportsHiddenDirectory) {
        add("Hidden directory flag is not supported by this board profile and is kept intact when saving.")
    }
}

internal fun List<String>.toDormantNotes(): List<DormantNoteDto> = map { message ->
    DormantNoteDto(
        scope = "resident",
        code = "",
        key = "",
        label = "",
        message = message
    )
}

data class ResidentSaveInput(
    val existing: ResidentRowDto?,
    val directoryCode: String,
    val name: String,
    val areaCode: String,
    val phone: String,
    val entryCode: String,
    val note: String,
    val securityLevel: Int? = null,
    val floor: String? = null,
    val elevatorRef: String? = null,
    val hidden: Boolean? = null,
    val cards: List<String>? = null,
    val portalEnabled: Boolean? = null,
    val portalEmail: String? = null,
    val deviceOnly: Boolean? = null,
    val devType: String? = null,
    val deviceNumber: String? = null,
    val timeZones: List<Int>? = null,
    val relayMode: String? = null
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DirectoryTab(
    state: StaffGateUiState,
    isVendor: Boolean,
    canEdit: Boolean,
    editingTarget: ResidentRowDto?,
    showAddSheet: Boolean,
    preFilteredRows: List<ResidentRowDto>? = null,
    serverUrl: String = "",
    gatePhone: String = "",
    okHttpClient: OkHttpClient? = null,
    hardwareVideoDecoding: Boolean = true,
    onRequestSnapshot: ((minute: String) -> Unit)? = null,
    onSuggestEntryCode: (suspend () -> Result<String>)? = null,
    onRequestEdit: (ResidentRowDto?) -> Unit,
    onDismissAdd: () -> Unit,
    onSave: (
        existing: ResidentRowDto?,
        directoryCode: String,
        name: String,
        areaCode: String,
        phone: String,
        entryCode: String,
        note: String,
        onDone: () -> Unit
    ) -> Unit = { _, _, _, _, _, _, _, _ -> },
    onSaveDetailed: ((input: ResidentSaveInput, onDone: () -> Unit) -> Unit)? = null,
    onBulkAction: ((action: String, codes: List<String>, securityLevel: Int?, onDone: () -> Unit) -> Unit)? = null,
    onDelete: (String) -> Unit,
    onShareWelcomePdf: (ResidentRowDto) -> Unit,
    onDecideConflict: (kind: String, key: String, take: String) -> Unit
) {
    var query by remember(isVendor) { mutableStateOf("") }
    var sort by remember(isVendor) { mutableStateOf(DirectorySort.NAME) }
    var expandedCode by remember(isVendor) { mutableStateOf<String?>(null) }
    var selectedCodes by remember(isVendor) { mutableStateOf<Set<String>>(emptySet()) }
    var showBulkLevelDialog by remember { mutableStateOf(false) }
    var bulkLevel by remember { mutableIntStateOf(1) }
    var bulkLevelMenuOpen by remember { mutableStateOf(false) }
    var confirmBulkDelete by remember { mutableStateOf(false) }
    var deleteConfirm by remember { mutableStateOf<ResidentRowDto?>(null) }
    var viewingMedia by remember { mutableStateOf<Pair<TransactionRowDto, List<MediaItemEntry>>?>(null) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val activeViewing = viewingMedia
    if (activeViewing != null && okHttpClient != null) {
        val (tx, items) = activeViewing
        MediaViewerDialog(
            title = tx.name.ifBlank { tx.eventType.ifBlank { "Gate Event" } },
            subtitle = "${tx.date} ${tx.time} · ${tx.eventType} ${tx.access}".trim(),
            items = items,
            okHttpClient = okHttpClient,
            hardwareVideoDecoding = hardwareVideoDecoding,
            onDismiss = { viewingMedia = null }
        )
    }

    val allRows = state.residentsReply?.rows.orEmpty()
    val kindRows = remember(preFilteredRows, allRows, isVendor) {
        preFilteredRows ?: allRows.filter {
            isVisibleDirectoryRow(it) && (it.type.equals("Vendor", ignoreCase = true)) == isVendor
        }
    }
    LaunchedEffect(kindRows) {
        if (selectedCodes.isNotEmpty()) {
            val valid = kindRows.map { it.directoryCode }.toSet()
            val pruned = selectedCodes.filterTo(mutableSetOf()) { it in valid }
            if (pruned.size != selectedCodes.size) selectedCodes = pruned
        }
    }
    val indexedRows = remember(kindRows) {
        kindRows.map { r ->
            IndexedDirectoryRow(
                row = r,
                nameLower = r.name.lowercase(),
                dirCodeLower = r.directoryCode.lowercase(),
                noteLower = r.note.orEmpty().lowercase(),
                sortEntryCode = r.entryCode.ifBlank { "zzzz" }
            )
        }
    }
    val filtered by remember(indexedRows) {
        computedStateOf {
            val q = query.trim().lowercase()
            val matched = if (q.isEmpty()) {
                indexedRows
            } else {
                indexedRows.filter { item ->
                    val r = item.row
                    item.nameLower.contains(q) ||
                        item.dirCodeLower.contains(q) ||
                        r.entryCode.contains(q) ||
                        r.phone.contains(q) ||
                        r.cards.any { it.contains(q) } ||
                        (r.deviceNumber?.lowercase()?.contains(q) == true) ||
                        (r.devType?.lowercase()?.contains(q) == true) ||
                        (r.deviceOnly == true && "device".contains(q)) ||
                        item.noteLower.contains(q)
                }
            }
            val sorted = when (sort) {
                DirectorySort.NAME -> matched.sortedBy { it.nameLower }
                DirectorySort.UNIT -> matched.sortedBy { it.row.directoryCode }
                DirectorySort.ENTRY_CODE -> matched.sortedBy { it.sortEntryCode }
            }
            sorted.map { it.row }
        }
    }

    if (showBulkLevelDialog && state.capabilities.supportsSecurityLevels && onBulkAction != null &&
        selectedCodes.isNotEmpty()
    ) {
        AlertDialog(
            onDismissRequest = { showBulkLevelDialog = false },
            title = { Text("Set security level (${selectedCodes.size} selected)") },
            text = {
                ExposedDropdownMenuBox(
                    expanded = bulkLevelMenuOpen,
                    onExpandedChange = { bulkLevelMenuOpen = it }
                ) {
                    TextField(
                        value = securityLevelLabel(bulkLevel),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Security level") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = bulkLevelMenuOpen) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = bulkLevelMenuOpen,
                        onDismissRequest = { bulkLevelMenuOpen = false }
                    ) {
                        (0..30).forEach { lvl ->
                            DropdownMenuItem(
                                text = { Text(securityLevelLabel(lvl)) },
                                onClick = {
                                    bulkLevel = lvl
                                    bulkLevelMenuOpen = false
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !state.editBusy,
                    onClick = {
                        val codes = selectedCodes.toList()
                        showBulkLevelDialog = false
                        onBulkAction("setSecurityLevel", codes, bulkLevel) {
                            selectedCodes = emptySet()
                        }
                    }
                ) { Text("Apply") }
            },
            dismissButton = {
                TextButton(onClick = { showBulkLevelDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmBulkDelete && onBulkAction != null && selectedCodes.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { confirmBulkDelete = false },
            title = {
                Text("Delete ${selectedCodes.size} selected entr${if (selectedCodes.size == 1) "y" else "ies"}?")
            },
            text = {
                Text(
                    "Removes these entries in the working copy. Nothing touches the physical gate until you Send to gate."
                )
            },
            confirmButton = {
                Button(
                    enabled = !state.editBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        val codes = selectedCodes.toList()
                        confirmBulkDelete = false
                        onBulkAction("delete", codes, null) {
                            selectedCodes = emptySet()
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmBulkDelete = false }) { Text("Cancel") }
            }
        )
    }

    deleteConfirm?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteConfirm = null },
            title = { Text("Delete ${target.name.ifBlank { target.directoryCode }}?") },
            text = {
                Text(
                    "Removes this entry in the working copy. Nothing touches the physical gate until you Send to gate."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        val code = target.directoryCode
                        deleteConfirm = null
                        onDelete(code)
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirm = null }) { Text("Cancel") }
            }
        )
    }

    val devices = state.prefs.deviceAssociation

    if (showAddSheet || editingTarget != null) {
        val sheetState = rememberExpandedModalSheetState()
        ModalBottomSheet(
            onDismissRequest = {
                onRequestEdit(null)
                onDismissAdd()
            },
            sheetState = sheetState
        ) {
            val empty1812Slots = remember(state.isSeries1812, allRows) {
                if (!state.isSeries1812) {
                    emptyList()
                } else {
                    val used = allRows.filterNot(::isEmptySlot1812Row).map {
                        it.directoryCode.trim().lowercase()
                    }.toSet()
                    (0 until RESIDENT_SLOT_COUNT_1812).map(::slotKey1812).filter { it.lowercase() !in used }
                }
            }
            key(isVendor, editingTarget?.directoryCode ?: "__new__") {
                val base by rememberSaveable(stateSaver = residentRowSaver) { mutableStateOf(editingTarget) }
                if (state.isSeries1812) {
                    Resident1812EditorSheet(
                        existing = base,
                        emptySlots = empty1812Slots,
                        capabilities = state.capabilities,
                        busy = state.editBusy,
                        error = state.error,
                        onSuggestEntryCode = onSuggestEntryCode,
                        onSave = { input ->
                            val onDone = {
                                onRequestEdit(null)
                                onDismissAdd()
                            }
                            if (onSaveDetailed != null) {
                                onSaveDetailed(input, onDone)
                            } else {
                                onSave(
                                    input.existing,
                                    input.directoryCode,
                                    input.name,
                                    input.areaCode,
                                    input.phone,
                                    input.entryCode,
                                    input.note,
                                    onDone
                                )
                            }
                        },
                        onCancel = {
                            onRequestEdit(null)
                            onDismissAdd()
                        }
                    )
                } else {
                    ResidentEditorSheet(
                        existing = base,
                        isVendor = isVendor,
                        devices = devices,
                        busy = state.editBusy,
                        error = state.error,
                        capabilities = state.capabilities,
                        features = state.prefs.features,
                        onSuggestEntryCode = onSuggestEntryCode,
                        onSave = {
                                code,
                                name,
                                area,
                                phone,
                                entryCode,
                                note,
                                secLevel,
                                floor,
                                elevatorRef,
                                hidden,
                                cards,
                                portalEnabled,
                                portalEmail
                            ->
                            val onDone = {
                                onRequestEdit(null)
                                onDismissAdd()
                            }
                            if (onSaveDetailed != null) {
                                onSaveDetailed(
                                    ResidentSaveInput(
                                        existing = base,
                                        directoryCode = code,
                                        name = name,
                                        areaCode = area,
                                        phone = phone,
                                        entryCode = entryCode,
                                        note = note,
                                        securityLevel = secLevel,
                                        floor = floor,
                                        elevatorRef = elevatorRef,
                                        hidden = hidden,
                                        cards = cards,
                                        portalEnabled = portalEnabled,
                                        portalEmail = portalEmail
                                    ),
                                    onDone
                                )
                            } else {
                                onSave(base, code, name, area, phone, entryCode, note, onDone)
                            }
                        },
                        onCancel = {
                            onRequestEdit(null)
                            onDismissAdd()
                        }
                    )
                }
            }
        }
    }

    val conflicts = state.residentsReply?.cache?.conflicts.orEmpty()
    val inSelectionMode = selectedCodes.isNotEmpty()

    Column(modifier = Modifier.fillMaxSize()) {
        if (inSelectionMode && canEdit && onBulkAction != null) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${selectedCodes.size} selected",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )
                    if (state.capabilities.supportsSecurityLevels) {
                        FilledTonalButton(
                            enabled = !state.editBusy,
                            onClick = { showBulkLevelDialog = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) { Text("Set level") }
                    }
                    Button(
                        enabled = !state.editBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        onClick = { confirmBulkDelete = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("Delete") }
                    TextButton(
                        enabled = !state.editBusy,
                        onClick = { selectedCodes = emptySet() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text("Clear") }
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.error != null) {
                item(key = "error", contentType = "error") { ErrorBanner(state.error) }
            }

            if (conflicts.isNotEmpty() && !isVendor) {
                item(key = "conflicts", contentType = "conflicts") {
                    SectionCard(
                        title = "${conflicts.size} Sync Conflict${if (conflicts.size == 1) "" else "s"}",
                        trailing = { StatusPill("Action needed", tone = PillTone.ERROR) }
                    ) {
                        conflicts.forEach { c ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(text = c.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Gate: ${c.gate} · Yours: ${c.mine}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (canEdit) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilledTonalButton(
                                            onClick = { onDecideConflict(c.kind, c.key, "gate") },
                                            modifier = Modifier.weight(1f)
                                        ) { Text("Keep Gate's") }
                                        Button(
                                            onClick = { onDecideConflict(c.kind, c.key, "mine") },
                                            modifier = Modifier.weight(1f)
                                        ) { Text("Keep Mine") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "search", contentType = "search") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchPillBar(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = if (isVendor) "Search vendors" else "Search residents"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DirectorySort.entries.forEach { option ->
                                FilterChip(
                                    selected = sort == option,
                                    onClick = { sort = option },
                                    label = { Text(option.label) }
                                )
                            }
                        }
                        StatusPill(text = "${filtered.size} shown", tone = PillTone.NEUTRAL)
                    }
                }
            }

            if (filtered.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    BubbleCard {
                        Text(
                            text = if (query.isBlank()) {
                                "No ${if (isVendor) "vendors" else "residents"} yet"
                            } else {
                                "No matching entries"
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = if (state.residentsReply == null) {
                                "Open the Gate tab and tap Pull residents to load the directory."
                            } else {
                                "Try clearing the filter or tap + to add a new entry."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(
                    items = filtered,
                    key = { it.directoryCode },
                    contentType = { "directory_row" }
                ) { row ->
                    val expanded by remember(row.directoryCode) {
                        computedStateOf { !inSelectionMode && expandedCode == row.directoryCode }
                    }
                    val isSelected by remember(row.directoryCode) {
                        computedStateOf { row.directoryCode in selectedCodes }
                    }
                    BubbleCard(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .combinedClickable(
                                onClick = {
                                    if (inSelectionMode) {
                                        selectedCodes = if (isSelected) {
                                            selectedCodes - row.directoryCode
                                        } else {
                                            selectedCodes + row.directoryCode
                                        }
                                    } else {
                                        expandedCode = if (expanded) null else row.directoryCode
                                    }
                                },
                                onLongClick = if (canEdit && onBulkAction != null) {
                                    {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        selectedCodes = selectedCodes + row.directoryCode
                                        expandedCode = null
                                    }
                                } else {
                                    null
                                }
                            )
                            .semantics {
                                stateDescription = when {
                                    isSelected -> "Selected"
                                    expanded -> "Expanded"
                                    else -> "Collapsed"
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (inSelectionMode) {
                                Icon(
                                    imageVector = if (isSelected) {
                                        Icons.Rounded.CheckCircle
                                    } else {
                                        Icons.Outlined.RadioButtonUnchecked
                                    },
                                    contentDescription = if (isSelected) "Selected" else "Not selected",
                                    tint = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Text(
                                text = row.name.ifBlank { "(Unnamed)" },
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            StatusPill(text = "Unit ${row.directoryCode}", tone = PillTone.PRIMARY)
                            if (!inSelectionMode) {
                                Icon(
                                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (expanded) "Collapse details" else "Expand details",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!state.isSeries1812 && row.entryCode.isNotBlank()) {
                                StatusPill(text = "#${row.entryCode}", tone = PillTone.SUCCESS)
                            }
                            if (!isVendor) {
                                val formattedPhone = remember(state.isSeries1812, row.areaCode, row.phone) {
                                    if (state.isSeries1812 && row.phone.any { it == '*' || it == '#' || it == ',' }) {
                                        row.phone.trim()
                                    } else {
                                        val fullPhone = (row.areaCode + row.phone).filter(Char::isAsciiDigit)
                                        if (fullPhone.isNotBlank()) formatUsPhone(fullPhone) else ""
                                    }
                                }
                                if (formattedPhone.isNotBlank()) {
                                    StatusPill(text = formattedPhone, tone = PillTone.NEUTRAL)
                                }
                            }
                            if (!state.capabilities.supportsDeviceTypes && row.cards.isNotEmpty()) {
                                StatusPill(
                                    text = "${row.cards.size} card${if (row.cards.size == 1) "" else "s"}",
                                    tone = PillTone.NEUTRAL
                                )
                            }
                            if (state.capabilities.supportsSecurityLevels) {
                                val secLvl = row.securityLevel?.content?.toIntOrNull()
                                if (secLvl != null && secLvl != 1) {
                                    StatusPill(
                                        text = if (secLvl ==
                                            0
                                        ) {
                                            "Disabled"
                                        } else {
                                            "Lvl ${secLvl.toString().padStart(2, '0')}"
                                        },
                                        tone = if (secLvl == 0) PillTone.ERROR else PillTone.NEUTRAL
                                    )
                                }
                            }
                            if (!isVendor && !state.isSeries1812 && state.capabilities.supportsElevators) {
                                if (state.prefs.features?.floors != false) {
                                    val floorVal = row.floor?.contentOrNull?.trim().orEmpty()
                                    if (floorVal.isNotEmpty()) {
                                        StatusPill(text = "Floor $floorVal", tone = PillTone.NEUTRAL)
                                    }
                                }
                                if (state.prefs.features?.elevators != false) {
                                    val elevVal = row.elevatorRef?.contentOrNull?.trim().orEmpty()
                                    if (elevVal.isNotEmpty() && elevVal != "0") {
                                        StatusPill(text = "Elev $elevVal", tone = PillTone.NEUTRAL)
                                    }
                                }
                            }
                            if (state.isSeries1812) {
                                if (row.deviceOnly == true || isDeviceOnlySlot1812(row.directoryCode)) {
                                    StatusPill(text = "Device-only", tone = PillTone.NEUTRAL)
                                }
                                if (!row.devType.isNullOrBlank() && !row.deviceNumber.isNullOrBlank()) {
                                    val devLabel = DEV_TYPE_LABELS_1812[row.devType] ?: row.devType
                                    StatusPill(text = "$devLabel #${row.deviceNumber}", tone = PillTone.PRIMARY)
                                }
                                row.timeZones?.takeIf { it.isNotEmpty() }?.let { tzs ->
                                    StatusPill(
                                        text = tzs.sorted().joinToString(" ") { "T$it" },
                                        tone = PillTone.NEUTRAL
                                    )
                                }
                                if (row.relayMode == "hold") {
                                    StatusPill(text = "Hold", tone = PillTone.WARNING)
                                }
                                if (hasDirCodeAnomaly1812(row)) {
                                    StatusPill(text = "DirCode mismatch", tone = PillTone.ERROR)
                                }
                            }
                            if (row.portalEnabled == true) {
                                StatusPill(
                                    text = if (row.portalInvited ==
                                        true
                                    ) {
                                        "Portal invited"
                                    } else {
                                        "Portal"
                                    },
                                    tone = PillTone.SUCCESS
                                )
                            }
                            if (state.capabilities.supportsHiddenDirectory && row.hidden) {
                                StatusPill(text = "Hidden", tone = PillTone.WARNING)
                            }
                        }

                        if (expanded) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            if (row.cards.isNotEmpty()) {
                                val credentials = remember(row.cards, devices) {
                                    row.cards.map { num -> num to deviceLabelForCard(devices, num) }
                                }
                                AccessCredentialsSection(
                                    credentials = credentials,
                                    onCopyNumber = { cardNum ->
                                        copySensitiveText(context, "Access Card", cardNum)
                                        Toast.makeText(context, "Copied #$cardNum", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                            if (!row.note.isNullOrBlank()) {
                                Text(
                                    text = "Note: ${row.note}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            val dormantNotes = remember(
                                row,
                                state.capabilities,
                                state.prefs.features,
                                state.isSeries1812
                            ) {
                                residentDormantMessages(
                                    row = row,
                                    capabilities = state.capabilities,
                                    features = state.prefs.features,
                                    isSeries1812 = state.isSeries1812
                                ).toDormantNotes()
                            }
                            if (dormantNotes.isNotEmpty()) {
                                DormantValuesNote(notes = dormantNotes)
                            }
                            val recentTransactions = remember(state.transactions, row.directoryCode) {
                                val targetKey = normalizeDirCode(row.directoryCode)
                                state.transactions
                                    .asSequence()
                                    .filter {
                                        it.directoryCode.isNotBlank() &&
                                            normalizeDirCode(it.directoryCode) == targetKey
                                    }
                                    .take(5)
                                    .toList()
                            }
                            ResidentRecentTransactionsSection(
                                hasAnyTransactions = state.transactions.isNotEmpty(),
                                recent = recentTransactions,
                                state = state,
                                serverUrl = serverUrl,
                                gatePhone = gatePhone,
                                canOpenMedia = okHttpClient != null,
                                onOpenMedia = { tx, items -> viewingMedia = tx to items },
                                onRequestSnapshot = onRequestSnapshot,
                                showTopDivider = row.cards.isNotEmpty() ||
                                    !row.note.isNullOrBlank() ||
                                    dormantNotes.isNotEmpty()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val expressiveShape = RoundedCornerShape(14.dp)
                                if (canEdit) {
                                    Button(
                                        onClick = { onRequestEdit(row) },
                                        shape = expressiveShape,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 44.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Edit,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                        Text("Edit")
                                    }
                                }
                                if (!isVendor) {
                                    FilledTonalButton(
                                        onClick = { onShareWelcomePdf(row) },
                                        shape = expressiveShape,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 44.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.PictureAsPdf,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                        Text("PDF")
                                    }
                                }
                                if (canEdit) {
                                    FilledTonalIconButton(
                                        onClick = { deleteConfirm = row },
                                        shape = expressiveShape,
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.errorContainer,
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                                        ),
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "Delete ${row.name.ifBlank { row.directoryCode }}"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResidentRecentTransactionsSection(
    hasAnyTransactions: Boolean,
    recent: List<TransactionRowDto>,
    state: StaffGateUiState,
    serverUrl: String,
    gatePhone: String,
    canOpenMedia: Boolean,
    onOpenMedia: (TransactionRowDto, List<MediaItemEntry>) -> Unit,
    onRequestSnapshot: ((minute: String) -> Unit)?,
    showTopDivider: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val hasCamera = state.cameras != null && serverUrl.isNotBlank() && gatePhone.isNotBlank()
    val isVideoMode = state.cameras?.mode == "video"
    val base = serverUrl.trimEnd('/')

    Column(modifier = Modifier.fillMaxWidth()) {
        if (showTopDivider) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse recent transactions" else "Expand recent transactions",
                    onClick = { expanded = !expanded }
                )
                .semantics(mergeDescendants = true) {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .heightIn(min = 44.dp)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Recent transactions",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusPill(
                    text = "${recent.size}",
                    tone = if (recent.isNotEmpty()) PillTone.PRIMARY else PillTone.NEUTRAL
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!hasAnyTransactions) {
                    Text(
                        text = "No transactions yet. Pull transactions from the Gate tab.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (recent.isEmpty()) {
                    Text(
                        text = "No recent transactions for this entry.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    recent.forEachIndexed { index, tx ->
                        val topCorner = if (index == 0) 12.dp else 4.dp
                        val bottomCorner = if (index == recent.lastIndex) 12.dp else 4.dp
                        val itemShape = RoundedCornerShape(
                            topStart = topCorner,
                            topEnd = topCorner,
                            bottomStart = bottomCorner,
                            bottomEnd = bottomCorner
                        )
                        val accessTone = when {
                            tx.access.contains("Deny", ignoreCase = true) -> PillTone.ERROR
                            tx.access.contains("Admit", ignoreCase = true) -> PillTone.SUCCESS
                            tx.eventType.contains("Hold", ignoreCase = true) -> PillTone.WARNING
                            else -> PillTone.NEUTRAL
                        }
                        val activeSnap = state.snapshots[tx.minute]?.takeIf { it.status != "removed" }
                        val allFiles = activeSnap?.files.orEmpty()
                        val hasVideoFile = allFiles.any { it.endsWith(".mp4", ignoreCase = true) }
                        val hasReadyMedia =
                            canOpenMedia && hasCamera && allFiles.isNotEmpty() && (!isVideoMode || hasVideoFile)
                        val thumbUrl = remember(hasReadyMedia, tx.minute, allFiles, hasVideoFile, base, gatePhone) {
                            if (!hasReadyMedia) {
                                null
                            } else if (hasVideoFile) {
                                allFiles.firstOrNull { it.endsWith(".mp4", ignoreCase = true) }?.let { mp4 ->
                                    "$base/api/gates/$gatePhone/snapshots/${tx.minute}/${mp4.replace(
                                        DIR_MP4_EXT_REGEX,
                                        ".jpg"
                                    )}"
                                }
                            } else {
                                allFiles.firstOrNull { it.endsWith(".jpg", ignoreCase = true) }?.let { jpg ->
                                    "$base/api/gates/$gatePhone/snapshots/${tx.minute}/$jpg"
                                }
                            }
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = itemShape,
                            color = MaterialTheme.colorScheme.surfaceContainer
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FlowRow(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val combined = listOf(tx.eventType, tx.access)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · ")
                                    if (combined.isNotBlank()) {
                                        StatusPill(text = combined, tone = accessTone)
                                    }
                                    if (!tx.number.isNullOrBlank() && tx.lookup != "directory") {
                                        StatusPill(text = "#${tx.number}", tone = PillTone.NEUTRAL)
                                    }
                                    val timestampLabel = remember(tx.date, tx.time) {
                                        "${tx.date} ${tx.time}".trim()
                                    }
                                    StatusPill(text = timestampLabel, tone = PillTone.NEUTRAL)
                                    if (tx.relay.isNotBlank()) {
                                        val resolved = state.prefs.relayLabels[tx.relay]
                                            ?: tx.relay.trim().removePrefix("Relay ").removePrefix("relay ").trim()
                                        val formatted = resolved.replaceFirstChar {
                                            if (it.isLowerCase()) it.titlecase() else it.toString()
                                        }
                                        StatusPill(text = "Relay · $formatted", tone = PillTone.PRIMARY)
                                    }
                                }

                                if (hasReadyMedia) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 64.dp, height = 44.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                            .clickable(
                                                role = Role.Button,
                                                onClickLabel = if (hasVideoFile) {
                                                    "Play gate video"
                                                } else {
                                                    "View gate snapshot"
                                                }
                                            ) {
                                                val displayFiles = if (isVideoMode && hasVideoFile) {
                                                    allFiles.filter { it.endsWith(".mp4", ignoreCase = true) }
                                                } else {
                                                    allFiles
                                                }
                                                val mediaEntries = displayFiles.map { file ->
                                                    MediaItemEntry(
                                                        label = file.substringBefore('.').uppercase(),
                                                        url = "$base/api/gates/$gatePhone/snapshots/${tx.minute}/$file",
                                                        isVideo = file.endsWith(".mp4", ignoreCase = true)
                                                    )
                                                }
                                                onOpenMedia(tx, mediaEntries)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (thumbUrl != null) {
                                            val imageRequest = remember(context, thumbUrl) {
                                                ImageRequest.Builder(context)
                                                    .data(thumbUrl)
                                                    .precision(Precision.INEXACT)
                                                    .build()
                                            }
                                            AsyncImage(
                                                model = imageRequest,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.matchParentSize()
                                            )
                                        }
                                        if (hasVideoFile) {
                                            Box(
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.68f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                } else if (hasCamera && tx.camera && tx.minute.isNotBlank() &&
                                    onRequestSnapshot != null
                                ) {
                                    FilledTonalIconButton(
                                        onClick = { onRequestSnapshot(tx.minute) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Videocam,
                                            contentDescription = if (isVideoMode) "Get video" else "Get snapshot",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ResidentEditorSheet(
    existing: ResidentRowDto?,
    isVendor: Boolean,
    devices: List<DeviceRangeDto>,
    busy: Boolean,
    error: String? = null,
    capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
    features: GateFeaturesDto? = null,
    onSuggestEntryCode: (suspend () -> Result<String>)? = null,
    onSave: (
        directoryCode: String,
        name: String,
        areaCode: String,
        phone: String,
        entryCode: String,
        note: String,
        securityLevel: Int?,
        floor: String,
        elevatorRef: String,
        hidden: Boolean?,
        cards: List<String>?,
        portalEnabled: Boolean?,
        portalEmail: String?
    ) -> Unit,
    onCancel: () -> Unit
) {
    val existingFloor = existing?.floor?.contentOrNull?.trim().orEmpty()
    val showFloor = !isVendor && capabilities.supportsElevators && (features?.floors != false)
    val showElevatorRef = !isVendor && capabilities.supportsElevators && (features?.elevators != false)
    var directoryCode by rememberSaveable { mutableStateOf(existing?.directoryCode.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var areaCode by rememberSaveable { mutableStateOf(existing?.areaCode.orEmpty()) }
    var phone by rememberSaveable { mutableStateOf(existing?.phone.orEmpty()) }
    var entryCode by rememberSaveable { mutableStateOf(existing?.entryCode.orEmpty()) }
    var securityLevel by rememberSaveable {
        mutableStateOf(existing?.securityLevel?.content?.toIntOrNull() ?: if (existing == null) 1 else null)
    }
    var securityMenuOpen by remember { mutableStateOf(false) }
    var floor by rememberSaveable { mutableStateOf(existingFloor) }
    var elevatorRef by rememberSaveable {
        mutableStateOf(
            existing?.elevatorRef?.contentOrNull?.trim().orEmpty().takeUnless { it == "0" }.orEmpty()
        )
    }
    var elevatorMenuOpen by remember { mutableStateOf(false) }
    var hidden by rememberSaveable { mutableStateOf(existing?.hidden ?: false) }
    var cards by rememberSaveable(stateSaver = StringListSaver) {
        mutableStateOf(existing?.cards.orEmpty().map(::normalizeCardCode))
    }
    var cardsDirty by rememberSaveable { mutableStateOf(false) }
    var cardInput by rememberSaveable { mutableStateOf("") }
    var portalEnabled by rememberSaveable {
        mutableStateOf(existing?.portalEnabled ?: false)
    }
    var portalEmail by rememberSaveable {
        mutableStateOf(existing?.email.orEmpty())
    }
    var note by rememberSaveable { mutableStateOf(existing?.note.orEmpty()) }
    val scope = rememberCoroutineScope()
    var suggestingCode by remember { mutableStateOf(false) }
    var suggestError by remember { mutableStateOf<String?>(null) }
    fun addCardsFromInput() {
        val parsed = parseCardInputTokens(cardInput)
        if (parsed.isNotEmpty()) {
            val merged = (cards + parsed).distinct()
            val next = if (cards.size < MAX_CARDS_PER_ENTRY) merged.take(MAX_CARDS_PER_ENTRY) else merged
            if (next != cards) {
                cards = next
                cardsDirty = true
            }
            cardInput = ""
        }
    }

    val portalEmailMissing = !isVendor && portalEnabled && portalEmail.trim().isEmpty()
    val trimmedFloor = floor.trim()
    val floorInvalid = showFloor &&
        trimmedFloor.isNotEmpty() &&
        trimmedFloor != existingFloor &&
        (!trimmedFloor.all(Char::isAsciiDigit) || trimmedFloor.toIntOrNull() !in 1..64)
    val dormantNotes = remember(existing, capabilities, features) {
        existing?.let {
            residentDormantMessages(
                row = it,
                capabilities = capabilities,
                features = features,
                isSeries1812 = false
            ).toDormantNotes()
        }.orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = when {
                existing == null -> "Add ${if (isVendor) "vendor" else "resident"}"
                isVendor -> "Edit vendor ${existing.directoryCode}"
                else -> "Edit unit ${existing.directoryCode}"
            },
            style = MaterialTheme.typography.titleLarge
        )
        if (error != null) ErrorBanner(error)
        if (dormantNotes.isNotEmpty()) {
            DormantValuesNote(notes = dormantNotes)
        }
        if (existing == null) {
            TextField(
                value = directoryCode,
                onValueChange = { directoryCode = it.filter(Char::isAsciiDigit).take(4) },
                label = { Text("Directory code (leave blank for next open)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        }
        TextField(
            value = name,
            onValueChange = { name = it.filter { ch -> ch in ' '..'~' }.take(15) },
            label = { Text("Name") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                keyboardType = KeyboardType.Ascii
            ),
            modifier = Modifier.fillMaxWidth()
        )
        if (!isVendor) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (capabilities.supportsAreaCodes) {
                    TextField(
                        value = areaCode,
                        onValueChange = { areaCode = it.filter(Char::isAsciiDigit).take(4) },
                        label = { Text("Area") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.9f)
                    )
                }
                TextField(
                    value = phone,
                    onValueChange = { phone = it.filter { ch -> ch in '0'..'9' || ch == '-' }.take(8) },
                    label = { Text("Phone (7 digits)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.weight(1.6f)
                )
            }
        }
        val entryDigits = capabilities.entryCodeDigits.coerceAtLeast(1)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = entryCode,
                onValueChange = { entryCode = it.filter(Char::isAsciiDigit).take(entryDigits) },
                label = { Text("Entry code ($entryDigits digits)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            if (onSuggestEntryCode != null) {
                FilledTonalButton(
                    enabled = !busy && !suggestingCode,
                    onClick = {
                        suggestingCode = true
                        suggestError = null
                        scope.launch {
                            onSuggestEntryCode()
                                .onSuccess { code -> entryCode = code }
                                .onFailure { err -> suggestError = err.message ?: "Could not suggest entry code" }
                            suggestingCode = false
                        }
                    }
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (suggestingCode) "Generating…" else "Generate")
                }
            }
        }
        suggestError?.let { err ->
            Text(
                text = err,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        if (capabilities.supportsSecurityLevels) {
            ExposedDropdownMenuBox(
                expanded = securityMenuOpen,
                onExpandedChange = { securityMenuOpen = it },
                modifier = Modifier.fillMaxWidth()
            ) {
                TextField(
                    value = securityLevel?.let(::securityLevelLabel) ?: "Not set",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Security level") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = securityMenuOpen) },
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth()
                )
                ExposedDropdownMenu(
                    expanded = securityMenuOpen,
                    onDismissRequest = { securityMenuOpen = false }
                ) {
                    (0..30).forEach { lvl ->
                        DropdownMenuItem(
                            text = { Text(securityLevelLabel(lvl)) },
                            onClick = {
                                securityLevel = lvl
                                securityMenuOpen = false
                            }
                        )
                    }
                }
            }
        }

        if (showFloor) {
            TextField(
                value = floor,
                onValueChange = { floor = it },
                label = { Text("Floor (1–64, blank = none)") },
                singleLine = true,
                isError = floorInvalid,
                supportingText = if (floorInvalid) {
                    { Text("Enter a floor from 1 to 64, or leave blank") }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (showElevatorRef) {
            ExposedDropdownMenuBox(
                expanded = elevatorMenuOpen,
                onExpandedChange = { elevatorMenuOpen = it },
                modifier = Modifier.fillMaxWidth()
            ) {
                TextField(
                    value = elevatorRef.takeIf { it.isNotEmpty() }?.let { "Elevator $it" } ?: "Not set",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Elevator reference") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = elevatorMenuOpen) },
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth()
                )
                ExposedDropdownMenu(
                    expanded = elevatorMenuOpen,
                    onDismissRequest = { elevatorMenuOpen = false }
                ) {
                    (1..8).forEach { ref ->
                        DropdownMenuItem(
                            text = { Text("Elevator $ref") },
                            onClick = {
                                elevatorRef = ref.toString()
                                elevatorMenuOpen = false
                            }
                        )
                    }
                }
            }
        }

        if (!isVendor && capabilities.supportsHiddenDirectory) {
            SwitchRow(
                title = "Hide from entry-panel directory",
                subtitle = "Keeps this resident out of the gate's A–Z directory listing",
                checked = hidden,
                onCheckedChange = { hidden = it }
            )
        }

        if (capabilities.supportsCards || cards.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Assigned Cards / Remotes (${cards.size}/$MAX_CARDS_PER_ENTRY)",
                    style = MaterialTheme.typography.titleSmall
                )
                if (cards.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        cards.forEach { card ->
                            val devName = deviceLabelForCard(devices, card)
                            InputChip(
                                selected = true,
                                enabled = capabilities.supportsCards,
                                onClick = {
                                    if (capabilities.supportsCards) {
                                        cards = cards.filterNot { it == card }
                                        cardsDirty = true
                                    }
                                },
                                label = { Text("#$card · $devName") },
                                trailingIcon = if (capabilities.supportsCards) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Remove card $card",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else {
                                    null
                                }
                            )
                        }
                    }
                }
                if (!capabilities.supportsCards && cards.isNotEmpty()) {
                    Text(
                        text = "Stored on the gate, not used by this board profile.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (capabilities.supportsCards && cards.size < MAX_CARDS_PER_ENTRY) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextField(
                            value = cardInput,
                            onValueChange = {
                                cardInput = it.filter { ch -> ch in '0'..'9' || ch == ',' || ch == ' ' }
                            },
                            label = { Text("Card / remote # (00000–65405)") },
                            placeholder = { Text("e.g. 00042 or 00100, 00101") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                autoCorrectEnabled = false
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            enabled = parseCardInputTokens(cardInput).isNotEmpty(),
                            onClick = { addCardsFromInput() }
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text("Add")
                        }
                    }
                }
            }
        }

        if (!isVendor) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SwitchRow(
                title = "Enable Resident Portal",
                subtitle = "Lets this resident view their access details and buzz in",
                checked = portalEnabled,
                onCheckedChange = { portalEnabled = it }
            )
            TextField(
                value = portalEmail,
                onValueChange = { portalEmail = it },
                label = { Text("Portal email") },
                singleLine = true,
                isError = portalEmailMissing,
                supportingText = if (portalEmailMissing) {
                    { Text("Enter an email address to enable Resident Portal") }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
        }

        TextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("Local note (never sent to gate)") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(onClick = onCancel, enabled = !busy, modifier = Modifier.weight(1f)) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    val pendingTokens = if (capabilities.supportsCards) parseCardInputTokens(cardInput) else emptyList()
                    val finalCards = if (!capabilities.supportsCards || (!cardsDirty && pendingTokens.isEmpty())) {
                        null
                    } else {
                        val merged = (cards + pendingTokens).distinct()
                        if (cards.size < MAX_CARDS_PER_ENTRY) merged.take(MAX_CARDS_PER_ENTRY) else merged
                    }
                    onSave(
                        directoryCode,
                        name,
                        areaCode,
                        phone,
                        entryCode,
                        note,
                        securityLevel,
                        floor.trim(),
                        elevatorRef.trim(),
                        hidden,
                        finalCards,
                        if (isVendor) null else portalEnabled,
                        if (isVendor) null else portalEmail
                    )
                },
                enabled = !busy && name.isNotBlank() && !portalEmailMissing && !floorInvalid,
                modifier = Modifier.weight(1.4f)
            ) {
                Text(if (busy) "Saving…" else "Save to working copy")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
