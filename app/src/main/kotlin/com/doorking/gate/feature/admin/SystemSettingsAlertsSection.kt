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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NotificationsActive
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ALERT_CATEGORY_META
import com.doorking.gate.core.network.AlertExtraRecipient
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateAlertSettings
import com.doorking.gate.core.network.GateAlertSettingsPatchDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GatePrefsPatchDto
import com.doorking.gate.core.network.RepeatedDeniedRulePatchDto
import com.doorking.gate.core.network.TestAlertRequest
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.isAsciiDigit
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject

private const val MAX_ALERT_RECIPIENTS = 10
internal val ALERT_EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
private val ALERT_CATEGORY_LABEL_MAP = ALERT_CATEGORY_META.associate { it.key to it.label }

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun GateAlertsSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    alerts: GateAlertSettings?,
    syncVersion: Int,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onPrefsUpdated: (GatePrefsDto) -> Unit,
    onSaved: suspend () -> Unit
) {
    val current = alerts ?: GateAlertSettings()
    var repeatedEnabled by remember(gatePhone, syncVersion) { mutableStateOf(current.repeatedDenied.enabled) }
    var thresholdText by remember(gatePhone, syncVersion) {
        mutableStateOf(current.repeatedDenied.threshold.toString())
    }
    var windowText by remember(gatePhone, syncVersion) {
        mutableStateOf(current.repeatedDenied.windowMinutes.toString())
    }
    var saving by remember { mutableStateOf(false) }

    // null = closed, -1 = add new, >= 0 = edit existing index
    var recipientDialogIndex by remember(gatePhone) { mutableStateOf<Int?>(null) }
    var deleteRecipientIndex by remember(gatePhone) { mutableStateOf<Int?>(null) }

    var testCategory by remember(gatePhone) { mutableStateOf(ALERT_CATEGORY_META.first().key) }
    var testCategoryExpanded by remember { mutableStateOf(false) }
    var sendingTest by remember { mutableStateOf(false) }
    var testFeedback by remember(gatePhone) { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    val recipients = current.extraRecipients

    val parsedThreshold = thresholdText.trim().toIntOrNull()
    val parsedWindow = windowText.trim().toIntOrNull()
    val thresholdValid = parsedThreshold != null && parsedThreshold in 2..20
    val windowValid = parsedWindow != null && parsedWindow in 1..120

    fun saveAlerts(
        patch: GateAlertSettingsPatchDto,
        successMessage: String,
        onSavedSuccess: () -> Unit = {},
        onSavedFailure: (String) -> Unit = {}
    ) {
        if (saving) return
        saving = true
        onError(null)
        scope.launch {
            runCatchingNonFatal {
                val body = ApiClientFactory.patchJson.encodeToJsonElement(
                    GatePrefsPatchDto.serializer(),
                    GatePrefsPatchDto(alerts = patch)
                ).jsonObject
                api.updatePrefs(gatePhone, body)
            }
                .onSuccess { updated ->
                    saving = false
                    onPrefsUpdated(updated)
                    onSavedSuccess()
                    onMessage(successMessage)
                }
                .onFailure { err ->
                    saving = false
                    val msg = ApiClientFactory.parseErrorMessage(err)
                    onError(msg)
                    onSavedFailure(msg)
                }
        }
    }

    recipientDialogIndex?.let { editingIdx ->
        val existing = recipients.getOrNull(editingIdx)
        var dialogError by remember(editingIdx) { mutableStateOf<String?>(null) }
        AlertRecipientDialog(
            initial = existing,
            existingEmails = recipients
                .filterIndexed { idx, _ -> idx != editingIdx }
                .map { it.email.lowercase() }
                .toSet(),
            saving = saving,
            dialogError = dialogError,
            onDismiss = { if (!saving) recipientDialogIndex = null },
            onSave = { savedRecipient ->
                dialogError = null
                val nextRecipients = recipients.toMutableList().apply {
                    if (editingIdx in indices) {
                        set(editingIdx, savedRecipient)
                    } else {
                        add(savedRecipient)
                    }
                }
                saveAlerts(
                    patch = GateAlertSettingsPatchDto(extraRecipients = nextRecipients),
                    successMessage = if (existing == null) "Recipient added." else "Recipient updated.",
                    onSavedSuccess = { recipientDialogIndex = null },
                    onSavedFailure = { dialogError = it }
                )
            }
        )
    }

    deleteRecipientIndex?.let { idx ->
        val target = recipients.getOrNull(idx)
        if (target == null) {
            deleteRecipientIndex = null
        } else {
            AlertDialog(
                onDismissRequest = { deleteRecipientIndex = null },
                title = { Text("Remove recipient?") },
                text = { Text("Stop sending gate alert emails to ${target.email}?") },
                confirmButton = {
                    Button(
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        onClick = {
                            deleteRecipientIndex = null
                            val nextRecipients = recipients.filterIndexed { i, _ -> i != idx }
                            saveAlerts(
                                patch = GateAlertSettingsPatchDto(extraRecipients = nextRecipients),
                                successMessage = "Removed ${target.email}."
                            )
                        }
                    ) { Text("Remove") }
                },
                dismissButton = {
                    TextButton(onClick = { deleteRecipientIndex = null }) { Text("Cancel") }
                }
            )
        }
    }

    // Repeated Denied Entry Codes
    Text("Repeated Denied Entry Codes", style = MaterialTheme.typography.titleSmall)
    SwitchRow(
        title = "Enable alert rule",
        subtitle = "Alert when denied keypad entry codes reach the threshold within the time window.",
        checked = repeatedEnabled,
        enabled = !saving,
        onCheckedChange = { repeatedEnabled = it }
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TextField(
            value = thresholdText,
            onValueChange = { raw -> thresholdText = raw.filter(Char::isAsciiDigit).take(2) },
            label = { Text("Threshold (2–20)") },
            singleLine = true,
            enabled = !saving,
            isError = !thresholdValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
        TextField(
            value = windowText,
            onValueChange = { raw -> windowText = raw.filter(Char::isAsciiDigit).take(3) },
            label = { Text("Window min (1–120)") },
            singleLine = true,
            enabled = !saving,
            isError = !windowValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
    }
    Button(
        enabled = !saving && thresholdValid && windowValid,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val threshold = parsedThreshold ?: return@Button
            val window = parsedWindow ?: return@Button
            saveAlerts(
                patch = GateAlertSettingsPatchDto(
                    repeatedDenied = RepeatedDeniedRulePatchDto(
                        enabled = repeatedEnabled,
                        threshold = threshold,
                        windowMinutes = window
                    )
                ),
                successMessage = "Repeated denied alert rule saved."
            )
        }
    ) { Text(if (saving) "Saving…" else "Save rule") }

    // Extra Email Recipients
    HorizontalDivider()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Extra Email Recipients (${recipients.size}/$MAX_ALERT_RECIPIENTS)",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f)
        )
        FilledTonalButton(
            enabled = !saving && recipients.size < MAX_ALERT_RECIPIENTS,
            onClick = { recipientDialogIndex = -1 }
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Add recipient")
        }
    }
    if (recipients.isEmpty()) {
        Text(
            text = "No extra email recipients configured. Add up to $MAX_ALERT_RECIPIENTS addresses " +
                "(such as property managers or board members).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            recipients.forEachIndexed { index, rec ->
                val categorySummary = remember(rec.categories) {
                    when {
                        rec.categories.isEmpty() || rec.categories.size >= ALERT_CATEGORY_META.size ->
                            "All alert categories"

                        else -> rec.categories.joinToString(" · ") { key ->
                            ALERT_CATEGORY_LABEL_MAP[key] ?: key
                        }
                    }
                }
                BubbleCard(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = rec.label?.takeIf { it.isNotBlank() } ?: rec.email,
                                style = MaterialTheme.typography.titleSmall
                            )
                            if (!rec.label.isNullOrBlank()) {
                                Text(
                                    text = rec.email,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = categorySummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            enabled = !saving,
                            onClick = { recipientDialogIndex = index }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "Edit ${rec.email}",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            enabled = !saving,
                            onClick = { deleteRecipientIndex = index }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "Remove ${rec.email}",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }

    // Send Test Alert
    HorizontalDivider()
    Text("Test Gate Alert", style = MaterialTheme.typography.titleSmall)
    ExposedDropdownMenuBox(
        expanded = testCategoryExpanded,
        onExpandedChange = { if (!sendingTest) testCategoryExpanded = !testCategoryExpanded }
    ) {
        TextField(
            value = ALERT_CATEGORY_LABEL_MAP[testCategory] ?: testCategory,
            onValueChange = {},
            readOnly = true,
            enabled = !sendingTest,
            singleLine = true,
            label = { Text("Alert category") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = testCategoryExpanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !sendingTest)
        )
        ExposedDropdownMenu(
            expanded = testCategoryExpanded,
            onDismissRequest = { testCategoryExpanded = false }
        ) {
            ALERT_CATEGORY_META.forEach { meta ->
                DropdownMenuItem(
                    text = { Text(meta.label) },
                    onClick = {
                        testCategory = meta.key
                        testCategoryExpanded = false
                    }
                )
            }
        }
    }
    OutlinedButton(
        enabled = !sendingTest && !saving,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            sendingTest = true
            testFeedback = null
            onError(null)
            scope.launch {
                runCatchingNonFatal {
                    api.sendTestGateAlert(gatePhone, TestAlertRequest(category = testCategory))
                }
                    .onSuccess { reply ->
                        sendingTest = false
                        val summary = "Test alert sent (${reply.emailed} emailed, ${reply.pushed} pushed)"
                        testFeedback = summary
                        onMessage(summary)
                    }
                    .onFailure { err ->
                        sendingTest = false
                        onError(ApiClientFactory.parseErrorMessage(err))
                    }
            }
        }
    ) {
        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(if (sendingTest) "Sending test alert…" else "Send test alert")
    }
    testFeedback?.takeIf { it.isNotBlank() }?.let { feedback ->
        StatusPill(text = feedback, tone = PillTone.SUCCESS)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlertRecipientDialog(
    initial: AlertExtraRecipient?,
    existingEmails: Set<String>,
    saving: Boolean,
    dialogError: String? = null,
    onDismiss: () -> Unit,
    onSave: (AlertExtraRecipient) -> Unit
) {
    val allCategoryKeys = remember { ALERT_CATEGORY_META.map { it.key } }
    var email by remember(initial) { mutableStateOf(initial?.email.orEmpty()) }
    var label by remember(initial) { mutableStateOf(initial?.label.orEmpty()) }
    var selectedCategories by remember(initial) {
        mutableStateOf(
            if (initial == null || initial.categories.isEmpty()) {
                allCategoryKeys.toSet()
            } else {
                initial.categories.toSet()
            }
        )
    }

    val trimmedEmail = email.trim()
    val emailValid = ALERT_EMAIL_REGEX.matches(trimmedEmail)
    val isDuplicate = trimmedEmail.lowercase() in existingEmails
    val canSave = !saving && emailValid && !isDuplicate && selectedCategories.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add email recipient" else "Edit email recipient") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email address") },
                    placeholder = { Text("manager@example.com") },
                    singleLine = true,
                    isError = trimmedEmail.isNotEmpty() && (!emailValid || isDuplicate),
                    supportingText = when {
                        isDuplicate -> ({ Text("This email is already in the list.") })
                        trimmedEmail.isNotEmpty() && !emailValid -> ({ Text("Enter a valid email address.") })
                        else -> null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                TextField(
                    value = label,
                    onValueChange = { label = it.take(60) },
                    label = { Text("Label (optional)") },
                    placeholder = { Text("Property manager") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Alert categories", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ALERT_CATEGORY_META.forEach { meta ->
                        val selected = meta.key in selectedCategories
                        FilterChip(
                            selected = selected,
                            onClick = {
                                selectedCategories = if (selected) {
                                    selectedCategories - meta.key
                                } else {
                                    selectedCategories + meta.key
                                }
                            },
                            label = { Text(meta.label) }
                        )
                    }
                }
                if (selectedCategories.isEmpty()) {
                    Text(
                        text = "Select at least one alert category.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                dialogError?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    val orderedCategories = allCategoryKeys.filter { it in selectedCategories }
                    onSave(
                        AlertExtraRecipient(
                            email = trimmedEmail,
                            label = label.trim().ifBlank { null },
                            categories = orderedCategories
                        )
                    )
                }
            ) { Text(if (saving) "Saving…" else "Save") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
        }
    )
}
