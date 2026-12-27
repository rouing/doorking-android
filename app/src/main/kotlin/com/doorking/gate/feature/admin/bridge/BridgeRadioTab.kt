package com.doorking.gate.feature.admin.bridge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.network.BridgeE220WriteRequest
import com.doorking.gate.core.network.BridgeRadioSettings
import com.doorking.gate.core.network.E220_AIR_RATE_OPTIONS
import com.doorking.gate.core.network.E220_BAUD_OPTIONS
import com.doorking.gate.core.network.E220_PACKET_SIZE_OPTIONS
import com.doorking.gate.core.network.E220_PARITY_OPTIONS
import com.doorking.gate.core.network.E220_WOR_CYCLE_OPTIONS
import com.doorking.gate.core.network.RADIO_FIELD_SPECS
import com.doorking.gate.core.network.UsbRadioKind
import com.doorking.gate.core.network.computeE220FreqKhz
import com.doorking.gate.core.network.getE220BandInfo
import com.doorking.gate.core.network.getE220PowerOptions
import com.doorking.gate.core.network.matchesDoorKingE220Preset
import com.doorking.gate.core.network.validateE220Draft
import com.doorking.gate.core.network.validateRc9AtCommands
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.theme.LocalDoorkingColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BridgeRadioTabContent(
    state: BridgeAdminUiState,
    onReadE220: () -> Unit,
    onApplyE220Preset: () -> Unit,
    onUpdateE220Draft: ((BridgeE220WriteRequest) -> BridgeE220WriteRequest) -> Unit,
    onE220KeyChange: (String) -> Unit,
    onSaveE220: () -> Unit,
    onReloadWaveshareRadio: () -> Unit,
    onUpdateWaveshareDraft: ((BridgeRadioSettings) -> BridgeRadioSettings) -> Unit,
    onRadioAckChange: (Boolean) -> Unit,
    onSaveWaveshareRadio: () -> Unit,
    onAtTextChange: (String) -> Unit,
    onAtAckChange: (Boolean) -> Unit,
    onRunAt: () -> Unit,
    onRecoverRadio: () -> Unit
) {
    val detected = state.detectedRadio
    if (detected == null) {
        BridgeBanner(
            severity = BridgeFeedbackSeverity.WARNING,
            text = "No detected USB DTU Transceiver"
        )
        return
    }

    if (detected == UsbRadioKind.SH_L1A) {
        if (!state.e220Supported) {
            BridgeBanner(
                severity = BridgeFeedbackSeverity.INFO,
                text = "This bridge firmware does not support SH-L1A E220 configuration."
            )
            return
        }
        ShL1aE220Section(
            state = state,
            onReadE220 = onReadE220,
            onApplyPreset = onApplyE220Preset,
            onUpdateDraft = onUpdateE220Draft,
            onKeyChange = onE220KeyChange,
            onSave = onSaveE220
        )
    } else if (detected == UsbRadioKind.WAVESHARE) {
        WaveshareRadioSection(
            state = state,
            onReload = onReloadWaveshareRadio,
            onUpdateDraft = onUpdateWaveshareDraft,
            onRadioAckChange = onRadioAckChange,
            onSaveRadio = onSaveWaveshareRadio,
            onAtTextChange = onAtTextChange,
            onAtAckChange = onAtAckChange,
            onRunAt = onRunAt,
            onRecoverRadio = onRecoverRadio
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShL1aE220Section(
    state: BridgeAdminUiState,
    onReadE220: () -> Unit,
    onApplyPreset: () -> Unit,
    onUpdateDraft: ((BridgeE220WriteRequest) -> BridgeE220WriteRequest) -> Unit,
    onKeyChange: (String) -> Unit,
    onSave: () -> Unit
) {
    val semantic = LocalDoorkingColors.current
    val cfg = state.e220Config
    val draft = state.e220Draft
    val band = remember(cfg) { cfg?.let { getE220BandInfo(it.bandCode, it.freqKhz) } }
    val matchesPreset = remember(draft) { draft != null && matchesDoorKingE220Preset(draft) }
    val liveFreqKhz = remember(cfg, draft?.channel) {
        if (cfg != null && draft != null) computeE220FreqKhz(cfg, draft.channel) else null
    }
    val errors = remember(draft, band, state.e220KeyText) {
        if (draft != null && band != null) {
            validateE220Draft(draft, band.maxChannel, state.e220KeyText)
        } else {
            emptyMap()
        }
    }

    BubbleCard {
        Text("SH-L1A (USB) Radio Config", style = MaterialTheme.typography.titleSmall)
        BridgeBanner(
            severity = BridgeFeedbackSeverity.INFO,
            text = "Flip the SH-L1A slide switch to Config, tap Read Radio, adjust settings, " +
                "tap Save to Radio, then flip the switch back to Data."
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = state.adminOk && !state.e220Loading && !state.e220Saving,
                onClick = onReadE220
            ) { Text(if (state.e220Loading) "Reading…" else "Read Radio") }
            OutlinedButton(
                enabled = !state.writesDisabled && draft != null && !state.e220Loading && !state.e220Saving,
                onClick = onApplyPreset
            ) { Text("Apply DoorKing 19200 Preset") }
            if (matchesPreset) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "DoorKing 19200 preset active",
                        tint = semantic.success,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "DoorKing 19200",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantic.success
                    )
                }
            }
        }

        state.e220Error?.let { ErrorBanner(it) }

        if (cfg != null && draft != null && band != null) {
            val editable = !state.writesDisabled && !state.e220Loading && !state.e220Saving
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusPill("Model: ${cfg.devType}", tone = PillTone.NEUTRAL)
                StatusPill("FW: v${cfg.verMajor}.${cfg.verMinor} (${cfg.fwCode})", tone = PillTone.NEUTRAL)
                StatusPill("Band: ${band.label}", tone = PillTone.NEUTRAL)
                StatusPill(
                    "Freq: ${liveFreqKhz?.let { "${"%.3f".format(it / 1000.0)} MHz" } ?: "—"}",
                    tone = PillTone.PRIMARY
                )
                StatusPill(
                    "Key: ${if (cfg.keySet) "Set" else "Default (0)"}",
                    tone = PillTone.NEUTRAL
                )
            }

            val baudOptions = E220_BAUD_OPTIONS.mapIndexed { idx, baud ->
                idx to if (baud == 19200) "19200 bps (DoorKing)" else "$baud bps"
            }
            BridgeDropdownField(
                label = "UART Baud",
                selectedLabel = baudOptions.getOrNull(draft.baudIdx)?.second ?: draft.baudIdx.toString(),
                options = baudOptions,
                optionLabel = { it.second },
                enabled = editable,
                supportingText = if (draft.baudIdx != 4) "DoorKing requires 19200 bps." else "Matches DoorKing 19200",
                onSelect = { opt -> onUpdateDraft { it.copy(baudIdx = opt.first) } }
            )

            val parityOptions = E220_PARITY_OPTIONS.mapIndexed { idx, label -> idx to label }
            BridgeDropdownField(
                label = "Parity",
                selectedLabel = parityOptions.getOrNull(draft.parityIdx)?.second ?: draft.parityIdx.toString(),
                options = parityOptions,
                optionLabel = { it.second },
                enabled = editable,
                onSelect = { opt -> onUpdateDraft { it.copy(parityIdx = opt.first) } }
            )

            val airOptions = E220_AIR_RATE_OPTIONS.mapIndexed { idx, label -> idx to label }
            BridgeDropdownField(
                label = "Air Rate",
                selectedLabel = airOptions.getOrNull(draft.airRateIdx)?.second ?: draft.airRateIdx.toString(),
                options = airOptions,
                optionLabel = { it.second },
                enabled = editable,
                isError = draft.airRateIdx < 5,
                supportingText = if (draft.airRateIdx < 5) {
                    "Air rate below 19.2 Kbps may throttle DoorKing 19200 traffic."
                } else {
                    null
                },
                onSelect = { opt -> onUpdateDraft { it.copy(airRateIdx = opt.first) } }
            )

            val packetOptions = E220_PACKET_SIZE_OPTIONS.mapIndexed { idx, bytes -> idx to "$bytes B" }
            BridgeDropdownField(
                label = "Packet Size",
                selectedLabel = packetOptions.getOrNull(draft.packetSizeIdx)?.second ?: draft.packetSizeIdx.toString(),
                options = packetOptions,
                optionLabel = { it.second },
                enabled = editable,
                onSelect = { opt -> onUpdateDraft { it.copy(packetSizeIdx = opt.first) } }
            )

            val powerOptions = getE220PowerOptions(cfg.capDbm).mapIndexed { idx, dbm ->
                idx to if (idx == 0) "$dbm dBm (Max)" else "$dbm dBm"
            }
            BridgeDropdownField(
                label = "TX Power",
                selectedLabel = powerOptions.getOrNull(draft.powerIdx)?.second ?: draft.powerIdx.toString(),
                options = powerOptions,
                optionLabel = { it.second },
                enabled = editable,
                onSelect = { opt -> onUpdateDraft { it.copy(powerIdx = opt.first) } }
            )

            val worOptions = E220_WOR_CYCLE_OPTIONS.mapIndexed { idx, ms -> idx to "$ms ms" }
            BridgeDropdownField(
                label = "WOR Cycle",
                selectedLabel = worOptions.getOrNull(draft.worCycleIdx)?.second ?: draft.worCycleIdx.toString(),
                options = worOptions,
                optionLabel = { it.second },
                enabled = editable,
                onSelect = { opt -> onUpdateDraft { it.copy(worCycleIdx = opt.first) } }
            )

            var addressText by remember(cfg.address, draft.address) { mutableStateOf(draft.address.toString()) }
            TextField(
                value = addressText,
                onValueChange = { raw ->
                    addressText = raw
                    raw.trim().toIntOrNull()?.let { n -> onUpdateDraft { it.copy(address = n) } }
                },
                label = { Text("Address (0–65535)") },
                enabled = editable,
                isError = "address" in errors || addressText.trim().toIntOrNull() == null,
                supportingText = errors["address"]?.let { msg -> { Text(msg) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            var channelText by remember(cfg.channel, draft.channel) { mutableStateOf(draft.channel.toString()) }
            TextField(
                value = channelText,
                onValueChange = { raw ->
                    channelText = raw
                    raw.trim().toIntOrNull()?.let { n -> onUpdateDraft { it.copy(channel = n) } }
                },
                label = { Text("Channel (0–${band.maxChannel})") },
                enabled = editable,
                isError = "channel" in errors || channelText.trim().toIntOrNull() == null,
                supportingText = {
                    Text(
                        errors["channel"]
                            ?: liveFreqKhz?.let { "${"%.3f".format(it / 1000.0)} MHz" }
                            ?: ""
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            TextField(
                value = state.e220KeyText,
                onValueChange = onKeyChange,
                label = { Text("Encryption Key (0–65535)") },
                placeholder = { Text("Blank keeps existing key") },
                enabled = editable,
                isError = "key" in errors,
                supportingText = {
                    Text(errors["key"] ?: "Leave blank to keep existing key, or enter 0 to clear")
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            SwitchRow(
                title = "Fixed Transmit Mode (off = Transparent)",
                checked = draft.fixedMode,
                enabled = editable,
                onCheckedChange = { v -> onUpdateDraft { it.copy(fixedMode = v) } }
            )
            SwitchRow(
                title = "Append RSSI Byte",
                checked = draft.rssiByte,
                enabled = editable,
                onCheckedChange = { v -> onUpdateDraft { it.copy(rssiByte = v) } }
            )
            if (draft.rssiByte) {
                ErrorBanner("Must be OFF for DoorKing — breaks RS-232 checksums")
            }
            SwitchRow(
                title = "Channel RSSI",
                checked = draft.channelRssi,
                enabled = editable,
                onCheckedChange = { v -> onUpdateDraft { it.copy(channelRssi = v) } }
            )
            SwitchRow(
                title = "LBT",
                checked = draft.lbt,
                enabled = editable,
                onCheckedChange = { v -> onUpdateDraft { it.copy(lbt = v) } }
            )
            SwitchRow(
                title = "WOR TX Mode",
                checked = draft.worTx,
                enabled = editable,
                onCheckedChange = { v -> onUpdateDraft { it.copy(worTx = v) } }
            )

            Button(
                enabled = editable && errors.isEmpty(),
                onClick = onSave
            ) {
                Text(if (state.e220Saving) "Saving…" else "Save to Radio")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WaveshareRadioSection(
    state: BridgeAdminUiState,
    onReload: () -> Unit,
    onUpdateDraft: ((BridgeRadioSettings) -> BridgeRadioSettings) -> Unit,
    onRadioAckChange: (Boolean) -> Unit,
    onSaveRadio: () -> Unit,
    onAtTextChange: (String) -> Unit,
    onAtAckChange: (Boolean) -> Unit,
    onRunAt: () -> Unit,
    onRecoverRadio: () -> Unit
) {
    var confirmRecover by remember { mutableStateOf(false) }

    BubbleCard {
        Text("Waveshare (USB) Radio & AT", style = MaterialTheme.typography.titleSmall)
        if (state.radioLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        val radioState = state.status?.radio?.state ?: state.bridge.radio
        if (!radioState.isNullOrBlank() && radioState != "ok") {
            BridgeBanner(
                severity = BridgeFeedbackSeverity.WARNING,
                text = "Radio state is $radioState. Use Recover Radio to return the stick to normal stream mode."
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                enabled = state.adminOk && !state.radioLoading && !state.radioBusy,
                onClick = onReload
            ) { Text("Reload") }
            OutlinedButton(
                enabled = !state.writesDisabled && state.radioAtSupported && !state.recoverBusy && !state.radioBusy,
                onClick = { confirmRecover = true }
            ) { Text(if (state.recoverBusy) "Recovering…" else "Recover radio") }
        }

        val info = state.radioInfo
        if (info != null && !info.readSupported) {
            BridgeBanner(
                severity = BridgeFeedbackSeverity.INFO,
                text = "Live radio read is unavailable on this bridge firmware; showing cached settings."
            )
        }

        if (state.radioAtSupported) {
            HorizontalDivider()
            Text("Modem settings", style = MaterialTheme.typography.titleSmall)
            val editable = !state.writesDisabled && !state.radioBusy
            var anyModemInvalid = false
            RADIO_FIELD_SPECS.forEach { spec ->
                val currentValue = when (spec.key) {
                    "sf" -> state.radioDraft.sf
                    "bw" -> state.radioDraft.bw
                    "cr" -> state.radioDraft.cr
                    "pwr" -> state.radioDraft.pwr
                    "netId" -> state.radioDraft.netId
                    "txCh" -> state.radioDraft.txCh
                    "rxCh" -> state.radioDraft.rxCh
                    "addr" -> state.radioDraft.addr
                    "lbt" -> state.radioDraft.lbt
                    "key" -> state.radioDraft.key
                    else -> null
                }
                var text by remember(info, spec.key) {
                    mutableStateOf(currentValue?.toString().orEmpty())
                }
                val parsed = text.trim().toIntOrNull()
                val invalid = text.isNotBlank() && (parsed == null || parsed !in spec.min..spec.max)
                val rangeText = if (spec.min == spec.max) "${spec.min}" else "${spec.min}–${spec.max}"
                if (invalid) anyModemInvalid = true
                TextField(
                    value = text,
                    onValueChange = { raw ->
                        text = raw
                        val num = raw.trim().toIntOrNull()
                        onUpdateDraft { d ->
                            when (spec.key) {
                                "sf" -> d.copy(sf = num)
                                "bw" -> d.copy(bw = num)
                                "cr" -> d.copy(cr = num)
                                "pwr" -> d.copy(pwr = num)
                                "netId" -> d.copy(netId = num)
                                "txCh" -> d.copy(txCh = num)
                                "rxCh" -> d.copy(rxCh = num)
                                "addr" -> d.copy(addr = num)
                                "lbt" -> d.copy(lbt = num)
                                "key" -> d.copy(key = num)
                                else -> d
                            }
                        }
                    },
                    label = {
                        Text("${spec.label} ($rangeText)")
                    },
                    enabled = editable,
                    isError = invalid,
                    supportingText = when {
                        invalid -> {
                            { Text("Must be $rangeText") }
                        }

                        spec.key == "key" -> {
                            { Text("Keep 0 — non-zero enables AES-128-CBC padding") }
                        }

                        else -> null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Checkbox(
                    checked = state.radioAck,
                    enabled = editable,
                    onCheckedChange = onRadioAckChange
                )
                Text(
                    "I confirm the far-end gate radio matches these parameters.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Button(
                enabled = editable && state.radioAck && !anyModemInvalid,
                onClick = onSaveRadio
            ) { Text(if (state.radioBusy) "Saving…" else "Save radio settings") }

            HorizontalDivider()
            Text("Raw AT Console", style = MaterialTheme.typography.titleSmall)
            val atLines = state.atText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val atError = remember(state.atText) {
                if (atLines.isEmpty()) {
                    null
                } else {
                    val batch = validateRc9AtCommands(atLines)
                    if (batch.valid) {
                        null
                    } else {
                        batch.listError ?: batch.errors.entries.firstOrNull()?.let { (index, reason) ->
                            "${batch.commands.getOrElse(index) { atLines.getOrElse(index) { "" } }}: $reason"
                        }
                    }
                }
            }
            val hasSetCmd = atLines.any { '=' in it }
            TextField(
                value = state.atText,
                onValueChange = onAtTextChange,
                label = { Text("AT commands (one per line)") },
                placeholder = { Text("AT+VER\nAT+SF?") },
                enabled = editable,
                isError = atError != null,
                supportingText = atError?.let { msg -> { Text(msg) } },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth()
            )
            if (hasSetCmd) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(
                        checked = state.atAck,
                        enabled = editable,
                        onCheckedChange = onAtAckChange
                    )
                    Text(
                        "Confirm far-unit compatibility for AT write (=) commands.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    enabled = editable && atLines.isNotEmpty() && atError == null && (!hasSetCmd || state.atAck),
                    onClick = onRunAt
                ) { Text("Run AT") }
                if (state.radioBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }

            state.atResults?.takeIf { it.isNotEmpty() }?.let { results ->
                BubbleCard {
                    results.forEach { r ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatusPill(
                                if (r.ok) "OK" else "ERR",
                                tone = if (r.ok) PillTone.SUCCESS else PillTone.ERROR
                            )
                            Text(
                                text = "${r.command}: ${r.reply}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmRecover) {
        BridgeConfirmDialog(
            title = "Recover radio?",
            body = "Resets the bridge's modem radio. Gate traffic pauses briefly.",
            action = "Recover",
            onDismiss = { confirmRecover = false },
            onConfirm = {
                confirmRecover = false
                onRecoverRadio()
            }
        )
    }
}
