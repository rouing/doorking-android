package com.doorking.gate.feature.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ALERT_CATEGORY_META
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.HistoryEventDto
import com.doorking.gate.core.network.HistoryReply
import com.doorking.gate.core.network.LoginAuditEntryDto
import com.doorking.gate.core.network.OutboxEmailInfo
import com.doorking.gate.core.network.PullArchiveDiffReply
import com.doorking.gate.core.network.PullArchiveEntryDto
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.DormantValuesNote
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.PartialLoadBanner
import com.doorking.gate.core.ui.components.PartialLoadState
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDateTime
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private val ACTION_LABELS = mapOf(
    "change" to "Change",
    "revert" to "Revert",
    "pull" to "Pull",
    "send" to "Send",
    "relay" to "Relay",
    "camera" to "Camera",
    "access" to "Users",
    "login" to "Gate login",
    "apikey" to "API key",
    "webhook" to "Webhook",
    "note" to "Note",
    "bridge" to "Bridge device"
)

private val EMAIL_CATEGORY_LABELS = ALERT_CATEGORY_META.associate { it.key to it.label }

private fun emailStatusDisplay(status: String): Pair<String, PillTone> = when (status.lowercase()) {
    "sent" -> "Sent" to PillTone.SUCCESS
    "queued", "pending" -> "Queued" to PillTone.NEUTRAL
    "retrying", "retry" -> "Retrying" to PillTone.WARNING
    "failed", "error" -> "Failed" to PillTone.ERROR
    else -> status.replaceFirstChar(Char::uppercase) to PillTone.NEUTRAL
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    gatePhone: String,
    api: DoorkingApi,
    readOnly: Boolean,
    isAdmin: Boolean = false,
    onMessage: (String) -> Unit = {},
    onMutated: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<HistoryReply?>(null) }
    var pulls by remember { mutableStateOf<List<PullArchiveEntryDto>>(emptyList()) }
    var loginAudit by remember { mutableStateOf<List<LoginAuditEntryDto>>(emptyList()) }
    var shown by remember { mutableIntStateOf(20) }
    var expandedEventId by remember { mutableStateOf<String?>(null) }
    var pullsExpanded by remember { mutableStateOf(false) }
    var loginAuditExpanded by remember { mutableStateOf(false) }
    var emailsExpanded by remember(gatePhone) { mutableStateOf(false) }
    var emailsLoading by remember(gatePhone) { mutableStateOf(false) }
    var emailsLoaded by remember(gatePhone) { mutableStateOf(false) }
    var emailsError by remember(gatePhone) { mutableStateOf<String?>(null) }
    var emailEnabled by remember(gatePhone) { mutableStateOf(true) }
    var gateEmails by remember(gatePhone) { mutableStateOf<List<OutboxEmailInfo>>(emptyList()) }
    var revertTarget by remember { mutableStateOf<HistoryEventDto?>(null) }
    var diffView by remember { mutableStateOf<PullArchiveDiffReply?>(null) }
    var restoreTarget by remember { mutableStateOf<PullArchiveEntryDto?>(null) }
    var partialLoad by remember { mutableStateOf(PartialLoadState()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun loadEmails() {
        emailsLoading = true
        emailsError = null
        runCatchingNonFatal { api.getGateEmails(gatePhone) }
            .onSuccess { reply ->
                emailEnabled = reply.emailEnabled
                gateEmails = reply.emails
                emailsLoaded = true
                emailsLoading = false
            }
            .onFailure { err ->
                emailsError = ApiClientFactory.parseErrorMessage(err)
                emailsLoading = false
            }
    }

    suspend fun load(initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        error = null
        runCatchingNonFatal {
            coroutineScope {
                val hDef = async { api.getHistory(gatePhone) }
                val pDef = async { runCatchingNonFatal { api.getPullArchive(gatePhone).pulls } }
                val aDef = async {
                    if (!isAdmin) {
                        Result.success(emptyList())
                    } else {
                        runCatchingNonFatal { api.getLoginAudit(gatePhone).entries }
                    }
                }
                Triple(hDef.await(), pDef.await(), aDef.await())
            }
        }
            .onSuccess { (h, pRes, aRes) ->
                val failed = buildList {
                    if (pRes.isFailure) add("pull archive")
                    if (isAdmin && aRes.isFailure) add("login audit")
                }
                history = h
                pRes.getOrNull()?.let { pulls = it }
                if (!isAdmin) {
                    loginAudit = emptyList()
                } else {
                    aRes.getOrNull()?.let { loginAudit = it }
                }
                partialLoad = PartialLoadState(failed)
                loading = false
                refreshing = false
            }
            .onFailure {
                error = ApiClientFactory.parseErrorMessage(it)
                loading = false
                refreshing = false
            }
    }

    LaunchedEffect(gatePhone, isAdmin) { load(initial = true) }

    revertTarget?.let { ev ->
        AlertDialog(
            onDismissRequest = { revertTarget = null },
            title = { Text("Revert change?") },
            text = {
                Text("Undoes \"${ev.summary}\" in the working copy only. Nothing touches the gate until Send to gate.")
            },
            confirmButton = {
                Button(onClick = {
                    revertTarget = null
                    scope.launch {
                        runCatchingNonFatal {
                            api.revertHistory(gatePhone, ev.id)
                        }
                            .onSuccess {
                                onMessage("Reverted in working copy.")
                                onMutated()
                                load()
                            }
                            .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                    }
                }) { Text("Revert") }
            },
            dismissButton = { TextButton(onClick = { revertTarget = null }) { Text("Cancel") } }
        )
    }

    restoreTarget?.let { pull ->
        AlertDialog(
            onDismissRequest = { restoreTarget = null },
            title = { Text("Restore archived pull #${pull.id}?") },
            text = {
                Text(
                    "Replaces the working copy with this archived pull (${formatLocalDateTime(
                        pull.pulledAt
                    )}). The gate is unchanged until Send to gate."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        restoreTarget = null
                        diffView = null
                        scope.launch {
                            runCatchingNonFatal {
                                api.restorePullArchive(gatePhone, pull.id)
                            }
                                .onSuccess {
                                    onMessage("Restored pull #${pull.id} into working copy.")
                                    onMutated()
                                    load()
                                }
                                .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                        }
                    }
                ) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { restoreTarget = null }) { Text("Cancel") } }
        )
    }

    diffView?.let { diff ->
        AlertDialog(
            onDismissRequest = { diffView = null },
            title = { Text("Pull #${diff.pull.id} diff") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (diff.changes.isEmpty()) {
                        Text("Working copy already matches this pull.")
                    } else {
                        diff.changes.forEach { item ->
                            BubbleCard {
                                Text(item.label, style = MaterialTheme.typography.titleSmall)
                                item.fields.forEach { f ->
                                    Text(
                                        "${f.field}: ${f.from.ifBlank { "—" }} → ${f.to.ifBlank { "—" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (!readOnly && diff.changes.isNotEmpty()) {
                    Button(onClick = { restoreTarget = diff.pull }) { Text("Restore") }
                }
            },
            dismissButton = { TextButton(onClick = { diffView = null }) { Text("Close") } }
        )
    }

    if (loading && history == null) {
        FullScreenLoading(label = "Loading history…")
        return
    }

    val events = history?.events.orEmpty()
    val visibleEvents = remember(events, shown) { events.take(shown) }
    val recentAudit = remember(loginAudit) { loginAudit.take(25) }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                load(initial = false)
                if (isAdmin && (emailsExpanded || emailsLoaded)) {
                    loadEmails()
                }
            }
        },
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
            if (partialLoad.isPartial) {
                item(key = "partial-load", contentType = "banner") {
                    PartialLoadBanner(partialLoad, onRetry = { scope.launch { load(initial = false) } })
                }
            }

            if (pulls.isNotEmpty()) {
                item(key = "pulls-header", contentType = "section_header") {
                    HistorySectionHeader(
                        title = "Past pulls (${pulls.size})",
                        expanded = pullsExpanded,
                        onToggle = { pullsExpanded = !pullsExpanded }
                    )
                }
                if (pullsExpanded) {
                    items(
                        items = pulls,
                        key = { "pull-${it.id}" },
                        contentType = { "past_pull_row" }
                    ) { pull ->
                        val pulledAtText = remember(pull.pulledAt) { formatLocalDateTime(pull.pulledAt) }
                        BubbleCard(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StatusPill(pulledAtText, tone = PillTone.NEUTRAL)
                                StatusPill(pull.actor, tone = PillTone.NEUTRAL)
                                StatusPill("${pull.residentsCount} entries", tone = PillTone.PRIMARY)
                                StatusPill("${pull.cardsCount} cards", tone = PillTone.NEUTRAL)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            runCatchingNonFatal { api.diffPullArchive(gatePhone, pull.id) }
                                                .onSuccess { diffView = it }
                                                .onFailure { error = ApiClientFactory.parseErrorMessage(it) }
                                        }
                                    }
                                ) { Text("Compare") }
                                if (!readOnly) {
                                    Button(
                                        modifier = Modifier.weight(1f),
                                        onClick = { restoreTarget = pull }
                                    ) { Text("Restore") }
                                }
                            }
                        }
                    }
                }
            }

            if (isAdmin) {
                item(key = "login-audit-header", contentType = "section_header") {
                    HistorySectionHeader(
                        title = "Login audit (${loginAudit.size})",
                        expanded = loginAuditExpanded,
                        onToggle = { loginAuditExpanded = !loginAuditExpanded }
                    )
                }
                if (loginAuditExpanded) {
                    if (recentAudit.isEmpty()) {
                        item(key = "login-audit-empty", contentType = "empty") {
                            BubbleCard(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.padding(start = 8.dp)
                            ) {
                                Text(
                                    text = "No sign-in activity recorded yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        items(
                            items = recentAudit,
                            key = { "audit-${it.id}" },
                            contentType = { "login_audit_row" }
                        ) { e ->
                            val tone = when (e.outcome) {
                                "success" -> PillTone.SUCCESS
                                "failed", "rate_limited" -> PillTone.ERROR
                                else -> PillTone.NEUTRAL
                            }
                            val createdAtText = remember(e.createdAt) { formatLocalDateTime(e.createdAt) }
                            BubbleCard(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.padding(start = 8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = e.username ?: e.identifier,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    StatusPill(e.outcome, tone = tone)
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    StatusPill(e.method, tone = PillTone.PRIMARY)
                                    if (e.ip.isNotBlank()) StatusPill(e.ip, tone = PillTone.NEUTRAL)
                                    StatusPill(createdAtText, tone = PillTone.NEUTRAL)
                                }
                            }
                        }
                    }
                }

                item(key = "email-log-header", contentType = "section_header") {
                    val title = if (emailsLoaded) {
                        "Email delivery log (${gateEmails.size})"
                    } else {
                        "Email delivery log"
                    }
                    HistorySectionHeader(
                        title = title,
                        expanded = emailsExpanded,
                        onToggle = {
                            val next = !emailsExpanded
                            emailsExpanded = next
                            if (next && !emailsLoaded && !emailsLoading) {
                                scope.launch { loadEmails() }
                            }
                        },
                        trailingAction = if (emailsExpanded) {
                            {
                                IconButton(
                                    enabled = !emailsLoading,
                                    onClick = { scope.launch { loadEmails() } },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Refresh email delivery log",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        } else {
                            null
                        }
                    )
                }
                if (emailsExpanded) {
                    when {
                        emailsLoading && !emailsLoaded -> {
                            item(key = "email-log-loading", contentType = "loading") {
                                BubbleCard(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.padding(start = 8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                    }
                                }
                            }
                        }

                        emailsError != null -> {
                            item(key = "email-log-error", contentType = "error") {
                                ErrorBanner(
                                    message = emailsError.orEmpty(),
                                    onRetry = { scope.launch { loadEmails() } },
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                        }

                        gateEmails.isEmpty() -> {
                            item(key = "email-log-empty", contentType = "empty") {
                                BubbleCard(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.padding(start = 8.dp)
                                ) {
                                    Text(
                                        text = if (!emailEnabled) {
                                            "Email delivery is not enabled on this server."
                                        } else {
                                            "No gate emails logged yet."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        else -> {
                            items(
                                items = gateEmails,
                                key = { "email-${it.id}" },
                                contentType = { "email_delivery_row" }
                            ) { email ->
                                val (statusLabel, statusTone) = remember(email.status) {
                                    emailStatusDisplay(email.status)
                                }
                                val timestampText = remember(email.sentAt, email.createdAt) {
                                    formatLocalDateTime(email.sentAt ?: email.createdAt)
                                }
                                val categoryLabel = remember(email.category, email.kind) {
                                    email.category
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let { EMAIL_CATEGORY_LABELS[it] ?: it }
                                        ?: email.kind.replaceFirstChar(Char::uppercase)
                                }
                                BubbleCard(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.padding(start = 8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = email.subject.ifBlank { categoryLabel },
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        StatusPill(statusLabel, tone = statusTone)
                                    }
                                    Text(
                                        text = "To: ${email.to}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StatusPill(categoryLabel, tone = PillTone.PRIMARY)
                                        if (timestampText.isNotBlank()) {
                                            StatusPill(timestampText, tone = PillTone.NEUTRAL)
                                        }
                                        if (email.attempts > 1) {
                                            StatusPill("${email.attempts} attempts", tone = PillTone.NEUTRAL)
                                        }
                                    }
                                    val emailErr = email.error
                                    if (!emailErr.isNullOrBlank()) {
                                        Text(
                                            text = emailErr,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (visibleEvents.isEmpty()) {
                item(key = "events-empty", contentType = "empty") {
                    BubbleCard {
                        Text("No history events yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Pulls, sends, relay toggles, and working-copy changes appear here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Events bubble cards with right-aligned Revert button
            items(visibleEvents, key = { it.id }, contentType = { "history_event" }) { entry ->
                val failed = entry.result == "failed"
                val hasDetails = entry.details.isNotEmpty()
                val expanded by remember(entry.id, hasDetails) {
                    computedStateOf { hasDetails && expandedEventId == entry.id }
                }
                val eventTime = remember(entry.time) { formatLocalDateTime(entry.time) }
                BubbleCard(
                    containerColor = if (failed) {
                        MaterialTheme.colorScheme.errorContainer.copy(
                            alpha = 0.45f
                        )
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    onClick = if (hasDetails) {
                        { expandedEventId = if (expanded) null else entry.id }
                    } else {
                        null
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = entry.summary.ifBlank { ACTION_LABELS[entry.action] ?: entry.action },
                                style = MaterialTheme.typography.titleSmall
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StatusPill(ACTION_LABELS[entry.action] ?: entry.action, tone = PillTone.PRIMARY)
                                if (entry.user.isNotBlank()) StatusPill(entry.user, tone = PillTone.NEUTRAL)
                                StatusPill(eventTime, tone = PillTone.NEUTRAL)
                                if (entry.result == "done") StatusPill("OK", tone = PillTone.SUCCESS)
                                if (failed) StatusPill("Failed", tone = PillTone.ERROR)
                                val revertedBy = entry.revertedBy
                                if (revertedBy != null) {
                                    StatusPill("Reverted by ${revertedBy.user}", tone = PillTone.WARNING)
                                }
                                if (entry.details.isNotEmpty()) {
                                    StatusPill(
                                        if (expanded) "Hide details" else "${entry.details.size} detail(s)",
                                        tone = PillTone.NEUTRAL
                                    )
                                }
                            }
                            val entryError = entry.error
                            if (failed && !entryError.isNullOrBlank()) {
                                Text(
                                    entryError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        if (entry.revertedBy == null && entry.revertible && !readOnly) {
                            OutlinedButton(onClick = { revertTarget = entry }) {
                                Text("Revert")
                            }
                        }
                    }
                    if (entry.notes.isNotEmpty()) {
                        DormantValuesNote(notes = entry.notes)
                    }
                    if (expanded) {
                        HorizontalDivider()
                        entry.details.forEach { d ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(d.label, style = MaterialTheme.typography.labelLarge)
                                d.fields.forEach { f ->
                                    Text(
                                        "${f.field}: ${f.from.ifBlank { "—" }} → ${f.to.ifBlank { "—" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (events.size > shown) {
                item(key = "more", contentType = "show_more") {
                    OutlinedButton(
                        onClick = { shown += 20 },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Show more ($shown of ${events.size})") }
                }
            }
        }
    }
}

@Composable
private fun HistorySectionHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse $title" else "Expand $title",
                    onClick = onToggle
                )
                .semantics(mergeDescendants = true) {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            if (trailingAction != null) {
                trailingAction()
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
