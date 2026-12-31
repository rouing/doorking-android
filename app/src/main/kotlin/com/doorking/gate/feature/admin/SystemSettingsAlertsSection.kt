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
import androidx.compose.runtime.LaunchedEffect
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
    prefsVm: SystemSettingsPrefsViewModel,
    prefsState: SystemSettingsPrefsState,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit
) {
    val current = prefsState.prefs?.alerts ?: GateAlertSettings()
    val alertsLc = prefsState.alertsLifecycle
    val repeatedEnabled = alertsLc.effectiveValue(AlertRuleField.ENABLED) == "true"
    val thresholdText = alertsLc.effectiveValue(AlertRuleField.THRESHOLD)
        ?: current.repeatedDenied.threshold.toString()
    val windowText = alertsLc.effectiveValue(AlertRuleField.WINDOW_MINUTES)
        ?: current.repeatedDenied.windowMinutes.toString()
    val saving = prefsState.saving
    val controlsEnabled = prefsState.hasBaseline && !saving

    // null = closed, "" = add new, non-empty = lowercase email being edited (identified by its content)
    var recipientDialogEmail by remember(gatePhone) { mutableStateOf<String?>(null) }
    var recipientDialogRevision by remember(gatePhone) { mutableStateOf<String?>(null) }
    var recipientDialogOriginal by remember(gatePhone) { mutableStateOf<AlertExtraRecipient?>(null) }
    var deleteRecipientEmail by remember(gatePhone) { mutableStateOf<String?>(null) }
    var deleteRecipientRevision by remember(gatePhone) { mutableStateOf<String?>(null) }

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
        basedOn: String?,
        successMessage: String,
        onSavedSuccess: () -> Unit = {},
        onSavedConflict: (ResourceSaveResult.Conflict<GatePrefsDto>) -> Unit = { onError(it.message) },
        onSavedFailure: (String) -> Unit = {}
    ) {
        if (!controlsEnabled) return
        onError(null)
        prefsVm.launchSaveAlerts(
            api = api,
            gatePhone = gatePhone,
            patch = patch,
            basedOn = basedOn,
            successMessage = successMessage
        ) { res ->
            when (res) {
                is ResourceSaveResult.Ok -> onSavedSuccess()
                is ResourceSaveResult.Conflict -> onSavedConflict(res)
                is ResourceSaveResult.Failed -> onSavedFailure(res.message)
            }
        }
    }

    recipientDialogEmail?.let { editingEmailKey ->
        val existing = editingEmailKey.takeIf { it.isNotEmpty() }?.let { key ->
            recipients.firstOrNull { it.email.equals(key, ignoreCase = true) }
        }
        val originalAtOpen = recipientDialogOriginal
        var dialogError by remember(editingEmailKey) { mutableStateOf<String?>(null) }
        AlertRecipientDialog(
            initial = existing,
            existingEmails = recipients
                .filterNot { it.email.equals(editingEmailKey, ignoreCase = true) }
                .map { it.email.lowercase() }
                .toSet(),
            saving = saving,
            dialogError = dialogError,
            onDismiss = {
                if (!saving) {
                    recipientDialogEmail = null
                    recipientDialogRevision = null
                    recipientDialogOriginal = null
                }
            },
            onSave = { savedRecipient ->
                dialogError = null
                val nextRecipients = if (editingEmailKey.isEmpty()) {
                    recipients + savedRecipient
                } else {
                    recipients.map { item ->
                        if (item.email.equals(editingEmailKey, ignoreCase = true)) savedRecipient else item
                    }
                }
                saveAlerts(
                    patch = GateAlertSettingsPatchDto(extraRecipients = nextRecipients),
                    basedOn = recipientDialogRevision,
                    successMessage = if (existing == null) "Recipient added." else "Recipient updated.",
                    onSavedSuccess = {
                        recipientDialogEmail = null
                        recipientDialogRevision = null
                        recipientDialogOriginal = null
                    },
                    onSavedConflict = { conflict ->
                        when (
                            val decision = resolveRecipientDialogConflict(
                                editingEmailKey = editingEmailKey,
                                originalEntry = originalAtOpen,
                                reloaded = conflict.reloaded
                            )
                        ) {
                            is RecipientConflictDecision.KeepOpen -> {
                                recipientDialogRevision = decision.newRevision
                                dialogError = decision.message
                            }

                            is RecipientConflictDecision.Close -> {
                                recipientDialogEmail = null
                                recipientDialogRevision = null
                                recipientDialogOriginal = null
                                onError(decision.message)
                            }
                        }
                    },
                    onSavedFailure = { dialogError = it }
                )
            }
        )
    }

    deleteRecipientEmail?.let { emailKey ->
        val target = recipients.firstOrNull { it.email.equals(emailKey, ignoreCase = true) }
        if (target == null) {
            deleteRecipientEmail = null
            deleteRecipientRevision = null
        } else {
            AlertDialog(
                onDismissRequest = {
                    deleteRecipientEmail = null
                    deleteRecipientRevision = null
                },
                title = { Text("Remove recipient?") },
                text = { Text("Stop sending gate alert emails to ${target.email}?") },
                confirmButton = {
                    Button(
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        onClick = {
                            val rev = deleteRecipientRevision
                            deleteRecipientEmail = null
                            deleteRecipientRevision = null
                            val nextRecipients = recipients.filterNot { it.email.equals(emailKey, ignoreCase = true) }
                            saveAlerts(
                                patch = GateAlertSettingsPatchDto(extraRecipients = nextRecipients),
                                basedOn = rev,
                                successMessage = "Removed ${target.email}."
                            )
                        }
                    ) { Text("Remove") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            deleteRecipientEmail = null
                            deleteRecipientRevision = null
                        }
                    ) { Text("Cancel") }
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
        enabled = controlsEnabled,
        onCheckedChange = { prefsVm.editAlertField(AlertRuleField.ENABLED, it.toString()) }
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TextField(
            value = thresholdText,
            onValueChange = { raw ->
                prefsVm.editAlertField(AlertRuleField.THRESHOLD, raw.filter(Char::isAsciiDigit).take(2))
            },
            label = { Text("Threshold (2–20)") },
            singleLine = true,
            enabled = controlsEnabled,
            isError = !thresholdValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
        TextField(
            value = windowText,
            onValueChange = { raw ->
                prefsVm.editAlertField(AlertRuleField.WINDOW_MINUTES, raw.filter(Char::isAsciiDigit).take(3))
            },
            label = { Text("Window min (1–120)") },
            singleLine = true,
            enabled = controlsEnabled,
            isError = !windowValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
    }
    val ruleEdits = alertsLc.edits
    val ruleDirty = ruleEdits.isNotEmpty()
    Button(
        enabled = controlsEnabled && ruleDirty && thresholdValid && windowValid,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val threshold = parsedThreshold ?: return@Button
            val window = parsedWindow ?: return@Button
            // Send ONLY the rule fields actually changed by the user.
            val sparsePatch = RepeatedDeniedRulePatchDto(
                enabled = if (AlertRuleField.ENABLED in ruleEdits) repeatedEnabled else null,
                threshold = if (AlertRuleField.THRESHOLD in ruleEdits) threshold else null,
                windowMinutes = if (AlertRuleField.WINDOW_MINUTES in ruleEdits) window else null
            )
            saveAlerts(
                patch = GateAlertSettingsPatchDto(repeatedDenied = sparsePatch),
                basedOn = prefsState.revision,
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
            enabled = controlsEnabled && recipients.size < MAX_ALERT_RECIPIENTS,
            onClick = {
                recipientDialogEmail = ""
                recipientDialogOriginal = null
                recipientDialogRevision = prefsState.revision
            }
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
                            enabled = controlsEnabled,
                            onClick = {
                                recipientDialogEmail = rec.email.lowercase()
                                recipientDialogOriginal = rec
                                recipientDialogRevision = prefsState.revision
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "Edit ${rec.email}",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            enabled = controlsEnabled,
                            onClick = {
                                deleteRecipientEmail = rec.email.lowercase()
                                deleteRecipientRevision = prefsState.revision
                            }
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

/** Decision for an open alert-recipient dialog after a 409 conflict reload. */
internal sealed interface RecipientConflictDecision {
    data class KeepOpen(val newRevision: String?, val message: String) : RecipientConflictDecision
    data class Close(val message: String) : RecipientConflictDecision
}

/**
 * Keeps the recipient dialog open with the reloaded revision when its own entry is unaffected
 * (new entry, or edited entry unchanged); closes it with a message if changed or removed.
 */
internal fun resolveRecipientDialogConflict(
    editingEmailKey: String,
    originalEntry: AlertExtraRecipient?,
    reloaded: GatePrefsDto?
): RecipientConflictDecision {
    if (reloaded == null || reloaded.revision == null) {
        return RecipientConflictDecision.Close("Settings changed elsewhere. Reload and try again.")
    }
    if (editingEmailKey.isEmpty()) {
        return RecipientConflictDecision.KeepOpen(
            newRevision = reloaded.revision,
            message = "Settings changed elsewhere. Save again to add this recipient."
        )
    }
    val reloadedEntry = reloaded.alerts?.extraRecipients.orEmpty()
        .firstOrNull { it.email.equals(editingEmailKey, ignoreCase = true) }
    return when {
        reloadedEntry == null -> RecipientConflictDecision.Close(
            "Another admin removed $editingEmailKey. Showing the latest list."
        )

        originalEntry != null && reloadedEntry == originalEntry -> RecipientConflictDecision.KeepOpen(
            newRevision = reloaded.revision,
            message = "Settings changed elsewhere. Save again to update $editingEmailKey."
        )

        else -> RecipientConflictDecision.Close(
            "Another admin changed $editingEmailKey. Showing the latest entry."
        )
    }
}
