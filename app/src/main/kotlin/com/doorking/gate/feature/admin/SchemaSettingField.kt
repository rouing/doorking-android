package com.doorking.gate.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.GateSettingOptionDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.SERIES1812_RELAY_COUNT
import com.doorking.gate.core.network.SettingDormancyDto
import com.doorking.gate.core.network.settingFirmwareNotice
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.DormantValuesNote
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.components.TimePickerField
import com.doorking.gate.core.ui.isAsciiDigit

internal data class SchemaFieldSupportNotes(
    val help: String? = null,
    val note: String? = null,
    val dormantReason: String? = null
)

internal fun schemaFieldSupportNotes(
    help: String?,
    note: String?,
    dormant: SettingDormancyDto?
): SchemaFieldSupportNotes {
    val cleanHelp = help?.trim()?.takeIf { it.isNotEmpty() }
    val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() && it != cleanHelp }
    val cleanDormant = dormant?.reason?.trim()?.takeIf { it.isNotEmpty() }
    return SchemaFieldSupportNotes(help = cleanHelp, note = cleanNote, dormantReason = cleanDormant)
}

// Render a single schema-driven 1812 setting row keyed on GateSettingRowDto.kind.
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SchemaSettingFieldCard(
    setting: GateSettingRowDto,
    value: String,
    dirty: Boolean,
    readOnly: Boolean,
    boardInfo: BoardInfoDto? = null,
    maxRelays: Int = SERIES1812_RELAY_COUNT,
    relayLabels: Map<String, String> = emptyMap(),
    dormant: SettingDormancyDto?,
    onValueChange: (String) -> Unit,
    onTransformValue: (((String) -> String) -> Unit)? = null
) {
    fun applyTransform(transform: (String) -> String) {
        if (onTransformValue != null) {
            onTransformValue(transform)
        } else {
            onValueChange(transform(value))
        }
    }
    val disabled = readOnly || !setting.editable
    val fwNotice = settingFirmwareNotice(setting.minFwRev, setting.maxFwRev, boardInfo)
    val supportNotes = remember(setting.help, setting.note, dormant) {
        schemaFieldSupportNotes(setting.help, setting.note, dormant)
    }
    val validationError = remember(setting, value, maxRelays) {
        if (disabled) null else validateSettingValue1812(setting, value, maxRelays)
    }

    BubbleCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(setting.name, style = MaterialTheme.typography.titleSmall)
                if (supportNotes.help != null) {
                    Text(
                        text = supportNotes.help,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (supportNotes.note != null) {
                    Text(
                        text = supportNotes.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            when {
                !setting.editable -> StatusPill("Read-only", tone = PillTone.NEUTRAL)
                dirty -> StatusPill("Unsaved", tone = PillTone.PRIMARY)
                setting.value != setting.gate -> StatusPill("Not sent", tone = PillTone.SUCCESS)
            }
        }

        if (fwNotice != null) {
            Text(
                text = fwNotice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        }

        if (supportNotes.dormantReason != null) {
            DormantValuesNote(message = supportNotes.dormantReason, label = "Stored, not in use")
        }

        when (setting.kind) {
            "bool" -> {
                SwitchRow(
                    title = if (parseBool1812(value)) "Yes" else "No",
                    checked = parseBool1812(value),
                    enabled = !disabled,
                    onCheckedChange = { onValueChange(formatBool1812(it)) }
                )
            }

            "number" -> {
                val rawBoardValue = value.startsWith("? (")
                val rangeHint = buildString {
                    val min = setting.min
                    val max = setting.max
                    if (min != null && max != null) {
                        append("Range: $min–$max")
                    } else if (min != null) {
                        append("Min: $min")
                    } else if (max != null) {
                        append("Max: $max")
                    }
                }
                TextField(
                    value = value,
                    onValueChange = { raw ->
                        val next = if (rawBoardValue) raw else raw.filter { it in '0'..'9' || it == '-' }
                        onValueChange(next)
                    },
                    enabled = !disabled,
                    singleLine = true,
                    isError = validationError != null,
                    supportingText = {
                        val msg = validationError ?: rangeHint.ifBlank { null }
                        if (msg != null) Text(msg)
                    },
                    keyboardOptions = if (rawBoardValue) {
                        KeyboardOptions.Default
                    } else {
                        KeyboardOptions(keyboardType = KeyboardType.Number)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            "enum" -> {
                SchemaOptionDropdown(
                    options = setting.options.orEmpty(),
                    value = value,
                    enabled = !disabled,
                    isError = validationError != null,
                    supportingText = validationError,
                    onSelect = onValueChange
                )
            }

            "timeRange" -> {
                val parsed = parseTimeRange1812(value)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TimePickerField(
                        label = "Start",
                        value = parsed.start,
                        onValueChange = { nextStart ->
                            applyTransform { cur ->
                                formatTimeRange1812(nextStart, parseTimeRange1812(cur).end)
                            }
                        },
                        enabled = !disabled,
                        allowClear = true,
                        modifier = Modifier.weight(1f)
                    )
                    TimePickerField(
                        label = "End",
                        value = parsed.end,
                        onValueChange = { nextEnd ->
                            applyTransform { cur ->
                                formatTimeRange1812(parseTimeRange1812(cur).start, nextEnd)
                            }
                        },
                        enabled = !disabled,
                        allowClear = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (validationError != null) {
                    Text(
                        text = validationError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            "dayMask" -> {
                val days = parseDayMask1812(value)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DAY_MASK_NAMES_1812.forEachIndexed { index, name ->
                        FilterChip(
                            selected = days[index],
                            enabled = !disabled,
                            onClick = {
                                val turnOn = !days[index]
                                applyTransform { cur -> setDayMask1812(cur, index, turnOn) }
                            },
                            label = { Text(name.take(3)) }
                        )
                    }
                }
                if (validationError != null) {
                    Text(
                        text = validationError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            "relayMask" -> {
                val activeRelays = parseRelayMask1812(value, maxRelays)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (relay in 0 until maxRelays) {
                        FilterChip(
                            selected = relay in activeRelays,
                            enabled = !disabled,
                            onClick = {
                                val turnOn = relay !in activeRelays
                                applyTransform { cur -> setRelayMask1812(cur, relay, maxRelays, turnOn) }
                            },
                            label = { Text(relayDisplayName(relayLabels, relay)) }
                        )
                    }
                }
                if (validationError != null) {
                    Text(
                        text = validationError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            "date" -> {
                TextField(
                    value = value,
                    onValueChange = { onValueChange(it.take(5)) },
                    placeholder = { Text("MM-DD") },
                    enabled = !disabled,
                    singleLine = true,
                    isError = validationError != null,
                    supportingText = { if (validationError != null) Text(validationError) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            "time" -> {
                TimePickerField(
                    label = setting.name,
                    value = value,
                    onValueChange = onValueChange,
                    enabled = !disabled,
                    allowClear = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (validationError != null) {
                    Text(
                        text = validationError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            "monthDay" -> {
                TextField(
                    value = value,
                    onValueChange = { onValueChange(it.take(5)) },
                    placeholder = { Text("M/D") },
                    enabled = !disabled,
                    singleLine = true,
                    isError = validationError != null,
                    supportingText = { if (validationError != null) Text(validationError) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            "bitMask" -> {
                TextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = !disabled,
                    singleLine = true,
                    isError = validationError != null,
                    supportingText = { if (validationError != null) Text(validationError) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            "floorMask" -> {
                TextField(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = { Text("1,2,3") },
                    enabled = !disabled,
                    singleLine = true,
                    isError = validationError != null,
                    supportingText = { if (validationError != null) Text(validationError) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            "device" -> {
                val parsed = parseDevice1812(value)
                var stashedDeviceNumber by rememberSaveable(setting.key) { mutableStateOf(parsed.deviceNumber) }
                LaunchedEffect(parsed.devType, parsed.deviceNumber, dirty) {
                    if (parsed.devType.isNotBlank()) {
                        stashedDeviceNumber = parsed.deviceNumber
                    } else if (!dirty) {
                        stashedDeviceNumber = ""
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SchemaOptionDropdown(
                        options = DEV_TYPE_OPTIONS_WITH_NONE_1812,
                        value = parsed.devType,
                        enabled = !disabled,
                        isError = false,
                        supportingText = null,
                        placeholder = "Device type",
                        onSelect = { nextType ->
                            applyTransform { cur ->
                                val currentParsed = parseDevice1812(cur)
                                if (currentParsed.devType.isNotBlank()) {
                                    stashedDeviceNumber = currentParsed.deviceNumber
                                }
                                val deviceNum = if (currentParsed.devType.isBlank() && nextType.isNotBlank()) {
                                    stashedDeviceNumber
                                } else {
                                    currentParsed.deviceNumber
                                }
                                applyDeviceTypeSelection1812(nextType, deviceNum)
                            }
                        }
                    )
                    TextField(
                        value = parsed.deviceNumber,
                        onValueChange = { raw ->
                            val digits = raw.filter(Char::isAsciiDigit)
                            stashedDeviceNumber = digits
                            applyTransform { cur ->
                                formatDevice1812(parseDevice1812(cur).devType, digits)
                            }
                        },
                        label = { Text("Device number") },
                        enabled = !disabled && parsed.devType.isNotBlank(),
                        singleLine = true,
                        isError = validationError != null,
                        supportingText = { if (validationError != null) Text(validationError) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            else -> {
                val limit = setting.maxLength
                val masked = setting.secret && isMaskedSecret(value)
                val displayValue = if (masked) "" else value
                if (setting.secret) {
                    PasswordOutlinedField(
                        value = displayValue,
                        onValueChange = { raw ->
                            val next = if (limit != null) raw.take(limit) else raw
                            onValueChange(next)
                        },
                        label = "Unchanged (hidden)",
                        enabled = !disabled,
                        maxLength = limit,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = validationError ?: "Leave blank to keep the current value.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (validationError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                } else {
                    TextField(
                        value = displayValue,
                        onValueChange = { raw ->
                            val next = if (limit != null) raw.take(limit) else raw
                            onValueChange(next)
                        },
                        enabled = !disabled,
                        singleLine = true,
                        isError = validationError != null,
                        supportingText = {
                            val hint = when {
                                validationError != null -> validationError
                                limit != null -> "${displayValue.length} / $limit"
                                else -> null
                            }
                            if (hint != null) Text(hint)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SchemaOptionDropdown(
    options: List<GateSettingOptionDto>,
    value: String,
    enabled: Boolean,
    isError: Boolean,
    supportingText: String?,
    placeholder: String? = null,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.value == value }?.label ?: value
    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = !expanded },
        modifier = Modifier.fillMaxWidth()
    ) {
        TextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            isError = isError,
            placeholder = if (placeholder != null) ({ Text(placeholder) }) else null,
            supportingText = if (supportingText != null) ({ Text(supportingText) }) else null,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && enabled) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        onSelect(option.value)
                        expanded = false
                    }
                )
            }
        }
    }
}
