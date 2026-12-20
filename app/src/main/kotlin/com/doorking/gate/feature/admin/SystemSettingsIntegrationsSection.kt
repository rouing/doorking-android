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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.CreateApiKeyRequest
import com.doorking.gate.core.network.CreateWebhookRequest
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.ui.components.BubbleCard
import kotlinx.coroutines.launch

private val API_KEY_SCOPE_PRESETS = listOf(
    "full" to "Full role",
    "mcpRead" to "MCP Read-Only",
    "mcpStaging" to "MCP Staging",
)
private val MCP_READ_SCOPES = listOf(
    "gate:read", "directory:read", "transactions:read", "insights:read",
    "history:read", "settings:read", "relays:read", "schedules:read", "cameras:read",
)
private val MCP_STAGING_SCOPES = listOf(
    "gate:read", "directory:read", "directory:write", "transactions:read",
    "insights:read", "history:read", "settings:read", "settings:write",
    "relays:read", "schedules:read", "cameras:read", "gate:pull",
)
private val DEFAULT_WEBHOOK_EVENTS = listOf("send.completed", "relay.changed")
internal val DEFAULT_BUZZ_RELAYS = listOf(0)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApiKeyCreateForm(
    gatePhone: String,
    api: DoorkingApi,
    onCreatedKeyChange: (Pair<String, String>?) -> Unit,
    onError: (String?) -> Unit,
    onCreated: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    var keyName by remember(gatePhone) { mutableStateOf("") }
    var keyRole by remember(gatePhone) { mutableStateOf("readonly") }
    var keyScopePreset by remember(gatePhone) { mutableStateOf("full") }
    val scope = rememberCoroutineScope()

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = keyName,
                onValueChange = { keyName = it.take(40) },
                label = { Text("New key name") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = keyName.isNotBlank(),
                onClick = {
                    scope.launch {
                        runCatchingNonFatal {
                            val selectedScopes = when (keyScopePreset) {
                                "mcpRead" -> MCP_READ_SCOPES
                                "mcpStaging" -> MCP_STAGING_SCOPES
                                else -> null
                            }
                            val res = api.createApiKey(gatePhone, CreateApiKeyRequest(keyName.trim(), keyRole, 0, selectedScopes))
                            if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Create failed"))
                            res.body()!!
                        }
                            .onSuccess { created ->
                                onCreatedKeyChange(created.apiKey.name to created.key)
                                keyName = ""
                                keyScopePreset = "full"
                                onCreated()
                            }
                            .onFailure { onError(it.message ?: "Create failed") }
                    }
                },
            ) { Text("Create") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GATE_ROLE_OPTIONS.forEach { r ->
                FilterChip(selected = keyRole == r, onClick = { keyRole = r }, label = { Text(r.replaceFirstChar(Char::uppercase)) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            API_KEY_SCOPE_PRESETS.forEach { (presetKey, label) ->
                FilterChip(
                    selected = keyScopePreset == presetKey,
                    onClick = {
                        keyScopePreset = presetKey
                        if (presetKey == "mcpStaging" && keyRole == "readonly") keyRole = "editor"
                    },
                    label = { Text(label) },
                )
            }
        }
    }
}

@Composable
internal fun WebhookAddForm(
    gatePhone: String,
    api: DoorkingApi,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
    onAdded: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    var whName by remember(gatePhone) { mutableStateOf("") }
    var whUrl by remember(gatePhone) { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    BubbleCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = whName,
            onValueChange = { whName = it },
            label = { Text("Webhook name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = whUrl,
            onValueChange = { whUrl = it },
            label = { Text("HTTPS URL") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = whName.isNotBlank() && whUrl.startsWith("https://"),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    runCatchingNonFatal {
                        val res = api.createWebhook(gatePhone, CreateWebhookRequest(whName.trim(), whUrl.trim(), DEFAULT_WEBHOOK_EVENTS))
                        if (!res.isSuccessful) error(parseSystemApiError(res.errorBody()?.string(), res.code(), "Add webhook failed"))
                    }
                        .onSuccess {
                            whName = ""
                            whUrl = ""
                            onMessage("Webhook added.")
                            onAdded()
                        }
                        .onFailure { onError(it.message ?: "Add failed") }
                }
            },
        ) { Text("Add webhook") }
    }
}
