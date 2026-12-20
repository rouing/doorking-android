package com.doorking.gate.feature.staff

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.feature.admin.deviceNumberMax1812

// Editor bottom sheet for DoorKing 1812 directory (01..50) and device-only (dev-51..dev-100) slots.
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun Resident1812EditorSheet(
    existing: ResidentRowDto?,
    emptySlots: List<String>,
    capabilities: GateCapabilities,
    busy: Boolean,
    error: String? = null,
    onSuggestEntryCode: (suspend () -> Result<String>)? = null,
    onSave: (ResidentSaveInput) -> Unit,
    onCancel: () -> Unit,
) {
    val entryCodeDigits = capabilities.entryCodeDigits.coerceAtLeast(1)
    val writesEnabled = capabilities.writesEnabled
    val scope = rememberCoroutineScope()
    var suggestingCode by remember { mutableStateOf(false) }
    var directoryCode by remember(existing) {
        mutableStateOf(existing?.directoryCode ?: emptySlots.firstOrNull().orEmpty())
    }
    var slotMenuOpen by remember { mutableStateOf(false) }
    var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
    var phone by remember(existing) { mutableStateOf(existing?.phone.orEmpty()) }
    var devType by remember(existing) { mutableStateOf(existing?.devType.orEmpty()) }
    var devTypeMenuOpen by remember { mutableStateOf(false) }
    var deviceNumber by remember(existing) { mutableStateOf(existing?.deviceNumber.orEmpty()) }
    var relayMode by remember(existing) {
        mutableStateOf(existing?.relayMode?.takeIf { it in RELAY_MODES_1812 } ?: "momentary")
    }
    var timeZones by remember(existing) { mutableStateOf(existing?.timeZones.orEmpty().sorted()) }
    var portalEnabled by remember(existing?.directoryCode, existing?.email, existing?.portalEnabled) {
        mutableStateOf(existing?.portalEnabled ?: false)
    }
    var portalEmail by remember(existing?.directoryCode, existing?.email, existing?.portalEnabled) {
        mutableStateOf(existing?.email.orEmpty())
    }
    var note by remember(existing) { mutableStateOf(existing?.note.orEmpty()) }
    var validationError by remember { mutableStateOf<String?>(null) }

    val deviceOnly = existing?.deviceOnly == true || isDeviceOnlySlot1812(directoryCode)
    val phoneAllowed = !deviceOnly && phoneAllowedForSlot1812(directoryCode)
    val devMax = if (devType.isNotBlank()) deviceNumberMax1812(devType) else null
    val portalEmailMissing = !deviceOnly && portalEnabled && portalEmail.trim().isEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when {
                    existing == null -> "Add 1812 slot"
                    deviceOnly -> "Edit ${existing.directoryCode}"
                    else -> "Edit unit ${existing.directoryCode}"
                },
                style = MaterialTheme.typography.titleLarge,
            )
            if (deviceOnly) {
                StatusPill(text = "Device-only", tone = PillTone.Neutral)
            }
        }

        if (!writesEnabled) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = WRITES_DISABLED_1812_NOTICE,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        val shownError = error ?: validationError
        if (shownError != null) {
            ErrorBanner(shownError)
        }

        if (existing == null) {
            ExposedDropdownMenuBox(
                expanded = slotMenuOpen,
                onExpandedChange = { slotMenuOpen = it },
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = if (directoryCode.isBlank()) {
                        ""
                    } else if (isDeviceOnlySlot1812(directoryCode)) {
                        "$directoryCode (Device-only)"
                    } else {
                        "$directoryCode (Directory)"
                    },
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Slot (01..50 or dev-51..dev-100)") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = slotMenuOpen) },
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = slotMenuOpen,
                    onDismissRequest = { slotMenuOpen = false },
                ) {
                    emptySlots.forEach { key ->
                        val label = if (isDeviceOnlySlot1812(key)) "$key (Device-only)" else "$key (Directory)"
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                directoryCode = key
                                slotMenuOpen = false
                                validationError = null
                                if (!phoneAllowedForSlot1812(key)) phone = ""
                            },
                        )
                    }
                }
            }
        }

        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it.filter { ch -> ch in ' '..'~' }.take(NAME_MAX_LENGTH_1812)
                validationError = null
            },
            label = { Text(if (deviceOnly) "Name (optional, max 15 chars)" else "Name (max 15 chars)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                keyboardType = KeyboardType.Ascii,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        if (!deviceOnly) {
            OutlinedTextField(
                value = phone,
                onValueChange = {
                    phone = it.take(PHONE_MAX_LENGTH_1812)
                    validationError = null
                },
                enabled = phoneAllowed,
                label = { Text("Phone") },
                supportingText = {
                    Text(
                        if (phoneAllowed) {
                            "Up to $PHONE_MAX_LENGTH_1812 chars: digits and * # , - ( )"
                        } else {
                            "Phone numbers require directory codes $PHONE_MIN_DIR_CODE_1812..$RESIDENT_DIR_SLOTS_1812."
                        },
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ExposedDropdownMenuBox(
            expanded = devTypeMenuOpen,
            onExpandedChange = { devTypeMenuOpen = it },
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = DEV_TYPE_LABELS_1812[devType] ?: "None",
                onValueChange = {},
                readOnly = true,
                label = { Text("Device type") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = devTypeMenuOpen) },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
            )
            ExposedDropdownMenu(
                expanded = devTypeMenuOpen,
                onDismissRequest = { devTypeMenuOpen = false },
            ) {
                DropdownMenuItem(
                    text = { Text("None") },
                    onClick = {
                        devType = ""
                        deviceNumber = ""
                        devTypeMenuOpen = false
                        validationError = null
                    },
                )
                DEV_TYPES_1812.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(DEV_TYPE_LABELS_1812[option] ?: option) },
                        onClick = {
                            devType = option
                            devTypeMenuOpen = false
                            validationError = null
                        },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = deviceNumber,
                onValueChange = {
                    deviceNumber = it.filter(Char::isDigit)
                    validationError = null
                },
                enabled = devType.isNotBlank(),
                label = {
                    val rangeHint = if (devMax != null) " (0..$devMax)" else ""
                    Text("Device number$rangeHint")
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            if (devType == "access_code" && onSuggestEntryCode != null) {
                FilledTonalButton(
                    enabled = !busy && !suggestingCode,
                    onClick = {
                        suggestingCode = true
                        validationError = null
                        scope.launch {
                            onSuggestEntryCode()
                                .onSuccess { code ->
                                    deviceNumber = code
                                    validationError = null
                                }
                                .onFailure { err ->
                                    validationError = err.message ?: "Could not suggest entry code"
                                }
                            suggestingCode = false
                        }
                    },
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (suggestingCode) "Generating…" else "Generate")
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Relay mode", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RELAY_MODES_1812.forEach { mode ->
                    FilterChip(
                        selected = relayMode == mode,
                        onClick = { relayMode = mode },
                        label = { Text(if (mode == "hold") "Hold" else "Momentary") },
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Time zones (T0..T6)", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TIME_ZONES_1812.forEach { tz ->
                    FilterChip(
                        selected = tz in timeZones,
                        onClick = {
                            timeZones = toggleTimeZone1812(timeZones, tz)
                            validationError = null
                        },
                        label = { Text("T$tz") },
                    )
                }
            }
        }

        if (!deviceOnly) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Enable Resident Portal", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Lets this resident view their access details and buzz in",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = portalEnabled, onCheckedChange = { portalEnabled = it })
            }
            OutlinedTextField(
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
                modifier = Modifier.fillMaxWidth(),
            )
        }

        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("Local note (never sent to gate)") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(onClick = onCancel, enabled = !busy, modifier = Modifier.weight(1f)) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    val slotErr = if (parseSlotKey1812(directoryCode) == null) {
                        "Select a valid 1812 slot (01..50 or dev-51..dev-100)."
                    } else {
                        null
                    }
                    val nameErr = validateName1812(name, deviceOnly)
                    val phoneErr = if (deviceOnly) null else validatePhone1812(phone, directoryCode)
                    val devErr = validateDeviceNumber1812(devType, deviceNumber)
                    val blankDevOnlyErr = if (
                        deviceOnly && name.isBlank() && (devType.isBlank() || deviceNumber.isBlank())
                    ) {
                        "Device-only slots need a name or a device type and number."
                    } else {
                        null
                    }
                    val tzErr = validateTimeZones1812(timeZones)
                    val firstErr = slotErr ?: nameErr ?: phoneErr ?: devErr ?: blankDevOnlyErr ?: tzErr
                    if (firstErr != null) {
                        validationError = firstErr
                        return@Button
                    }
                    val formattedDevice = if (devType.isNotBlank() && deviceNumber.isNotBlank()) {
                        formatDeviceNumber1812(devType, deviceNumber, entryCodeDigits)
                    } else {
                        ""
                    }
                    onSave(
                        ResidentSaveInput(
                            existing = existing,
                            directoryCode = directoryCode.trim(),
                            name = name.trim(),
                            areaCode = "",
                            phone = if (phoneAllowed) phone.trim() else "",
                            entryCode = if (devType == "access_code") formattedDevice else "",
                            note = note,
                            hidden = null,
                            cards = if (devType == "card" && formattedDevice.isNotEmpty()) listOf(formattedDevice) else null,
                            portalEnabled = if (deviceOnly) null else portalEnabled,
                            portalEmail = if (deviceOnly) null else portalEmail,
                            deviceOnly = deviceOnly,
                            devType = if (formattedDevice.isNotEmpty()) devType else "",
                            deviceNumber = formattedDevice,
                            timeZones = timeZones,
                            relayMode = relayMode,
                        ),
                    )
                },
                enabled = !busy && !portalEmailMissing,
                modifier = Modifier.weight(1.4f),
            ) {
                Text(if (busy) "Saving…" else "Save to working copy")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
