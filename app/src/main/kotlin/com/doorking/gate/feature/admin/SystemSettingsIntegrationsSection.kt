package com.doorking.gate.feature.admin

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.CreateApiKeyRequest
import com.doorking.gate.core.network.CreateWebhookRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.ui.components.BubbleCard
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Atomically prevents duplicate API key creation requests before coroutine dispatch. */
internal fun tryLaunchApiKeyCreate(
    inFlight: AtomicBoolean,
    scope: CoroutineScope,
    onBusyChange: (Boolean) -> Unit,
    block: suspend () -> Unit
): Boolean {
    if (!inFlight.compareAndSet(false, true)) return false
    onBusyChange(true)
    scope.launch {
        try {
            block()
        } finally {
            inFlight.set(false)
            onBusyChange(false)
        }
    }
    return true
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApiKeyCreateForm(
    gatePhone: String,
    api: DoorkingApi,
    availableScopes: List<String>,
    scopesError: String?,
    onCreatedKeyChange: (Pair<String, String>?) -> Unit,
    onError: (String?) -> Unit,
    onCreated: suspend () -> Unit,
    modifier: Modifier = Modifier
) {
    var keyName by remember(gatePhone) { mutableStateOf("") }
    var keyRole by remember(gatePhone) { mutableStateOf("readonly") }
    var useCustomScopes by remember(gatePhone) { mutableStateOf(false) }
    var selectedScopes by remember(gatePhone, availableScopes) { mutableStateOf(emptySet<String>()) }
    var creatingKey by remember(gatePhone) { mutableStateOf(false) }
    val createInFlight = remember(gatePhone) { AtomicBoolean(false) }
    val scope = rememberCoroutineScope()
    val validSelection = !useCustomScopes || selectedScopes.isNotEmpty()

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = keyName,
                onValueChange = { keyName = it.take(40) },
                label = { Text("New key name") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                enabled = !creatingKey && keyName.isNotBlank() && validSelection,
                onClick = {
                    tryLaunchApiKeyCreate(
                        inFlight = createInFlight,
                        scope = scope,
                        onBusyChange = { creatingKey = it }
                    ) {
                        runCatchingNonFatal {
                            val scopesToSend = if (useCustomScopes) {
                                selectedScopes.filter { it in availableScopes }
                            } else {
                                null
                            }
                            api.createApiKey(
                                gatePhone,
                                CreateApiKeyRequest(keyName.trim(), keyRole, 0, scopesToSend)
                            )
                        }
                            .onSuccess { created ->
                                onCreatedKeyChange(created.apiKey.name to created.key)
                                keyName = ""
                                useCustomScopes = false
                                selectedScopes = emptySet()
                                onCreated()
                            }
                            .onFailure { onError(ApiClientFactory.parseErrorMessage(it)) }
                    }
                }
            ) { Text(if (creatingKey) "Creating…" else "Create") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GATE_ROLE_OPTIONS.forEach { r ->
                FilterChip(selected = keyRole == r, onClick = {
                    keyRole = r
                }, label = { Text(r.replaceFirstChar(Char::uppercase)) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = !useCustomScopes,
                onClick = { useCustomScopes = false },
                label = { Text("Full role") }
            )
            FilterChip(
                selected = useCustomScopes,
                enabled = availableScopes.isNotEmpty(),
                onClick = { useCustomScopes = true },
                label = { Text("Custom scopes") }
            )
        }
        if (scopesError != null) {
            Text(
                text = "Could not load API key scopes: $scopesError",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        } else if (useCustomScopes) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availableScopes.forEach { scopeName ->
                    val checked = scopeName in selectedScopes
                    FilterChip(
                        selected = checked,
                        onClick = {
                            selectedScopes = if (checked) selectedScopes - scopeName else selectedScopes + scopeName
                        },
                        label = { Text(scopeName) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WebhookAddForm(
    gatePhone: String,
    api: DoorkingApi,
    availableEvents: List<String>,
    eventsError: String?,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onAdded: suspend () -> Unit,
    modifier: Modifier = Modifier
) {
    var whName by remember(gatePhone) { mutableStateOf("") }
    var whUrl by remember(gatePhone) { mutableStateOf("") }
    var selectedEvents by remember(gatePhone, availableEvents) { mutableStateOf(emptySet<String>()) }
    var addingWebhook by remember(gatePhone) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val urlValid = whUrl.trim().toHttpUrlOrNull()?.scheme == "https"

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
    ) {
        TextField(
            value = whName,
            onValueChange = { whName = it },
            label = { Text("Webhook name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        TextField(
            value = whUrl,
            onValueChange = { whUrl = it },
            label = { Text("HTTPS URL") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth()
        )
        when {
            eventsError != null -> Text(
                text = "Could not load webhook events: $eventsError",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )

            availableEvents.isEmpty() -> Text(
                text = "No webhook events are available from the server.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )

            else -> FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availableEvents.forEach { eventName ->
                    val checked = eventName in selectedEvents
                    FilterChip(
                        selected = checked,
                        onClick = {
                            selectedEvents = if (checked) selectedEvents - eventName else selectedEvents + eventName
                        },
                        label = { Text(eventName) }
                    )
                }
            }
        }
        Button(
            enabled = !addingWebhook && whName.isNotBlank() && urlValid && selectedEvents.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (addingWebhook) return@Button
                addingWebhook = true
                scope.launch {
                    runCatchingNonFatal {
                        val eventsToSend = selectedEvents.filter { it in availableEvents }
                        api.createWebhook(
                            gatePhone,
                            CreateWebhookRequest(whName.trim(), whUrl.trim(), eventsToSend)
                        )
                    }
                        .onSuccess {
                            whName = ""
                            whUrl = ""
                            selectedEvents = emptySet()
                            onMessage("Webhook added.")
                            onAdded()
                        }
                        .onFailure { onError(ApiClientFactory.parseErrorMessage(it)) }
                    addingWebhook = false
                }
            }
        ) { Text(if (addingWebhook) "Adding…" else "Add webhook") }
    }
}
