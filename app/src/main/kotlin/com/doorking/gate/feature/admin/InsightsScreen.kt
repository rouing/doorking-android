package com.doorking.gate.feature.admin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.media.MediaItemEntry
import com.doorking.gate.core.media.MediaViewerDialog
import com.doorking.gate.core.network.AccessAuditReply
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuditTrafficDto
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.formatLocalDate
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

private val LOOKBACK_DAY_OPTIONS = listOf(30, 90, 180, 365)
private val HOURLY_AXIS_LABELS = listOf("12 AM", "6 AM", "12 PM", "6 PM", "11 PM")

private data class InsightsMediaViewerState(val title: String, val subtitle: String, val items: List<MediaItemEntry>)

private fun <T> List<T>.withUniqueKeys(baseKey: (T) -> String): List<Pair<String, T>> {
    val seen = HashMap<String, Int>(size)
    return map { item ->
        val base = baseKey(item)
        val count = (seen[base] ?: 0) + 1
        seen[base] = count
        val key = if (count == 1) base else "$base#$count"
        key to item
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen(
    gatePhone: String,
    api: DoorkingApi,
    serverUrl: String = "",
    okHttpClient: OkHttpClient? = null,
    mediaOkHttpClient: OkHttpClient? = null,
    hardwareVideoDecoding: Boolean = true
) {
    var days by remember { mutableIntStateOf(90) }
    var tabIndex by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var audit by remember { mutableStateOf<AccessAuditReply?>(null) }
    var viewingMedia by remember { mutableStateOf<InsightsMediaViewerState?>(null) }
    var loadingSnapshotMinute by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val viewerClient = mediaOkHttpClient ?: okHttpClient
    val base = serverUrl.trimEnd('/')

    val currentViewer = viewingMedia
    if (currentViewer != null && viewerClient != null) {
        MediaViewerDialog(
            title = currentViewer.title,
            subtitle = currentViewer.subtitle,
            items = currentViewer.items,
            okHttpClient = viewerClient,
            hardwareVideoDecoding = hardwareVideoDecoding,
            onDismiss = { viewingMedia = null }
        )
    }

    suspend fun load(targetDays: Int, initial: Boolean = false) {
        if (initial) loading = true else refreshing = true
        error = null
        runCatchingNonFatal { api.getAudit(gatePhone, targetDays) }
            .onSuccess { payload ->
                audit = payload
                loading = false
                refreshing = false
            }
            .onFailure {
                error = ApiClientFactory.parseErrorMessage(it)
                loading = false
                refreshing = false
            }
    }

    LaunchedEffect(gatePhone, days) { load(days, initial = audit == null) }

    if (loading && audit == null) {
        FullScreenLoading(label = "Analyzing gate activity…")
        return
    }

    val data = audit
    val dormantItems = remember(data?.dormant) {
        data?.dormant.orEmpty().withUniqueKeys { "d-${it.directoryCode}" }
    }
    val dormantCardItems = remember(data?.dormantCards) {
        data?.dormantCards.orEmpty().withUniqueKeys { "dc-${it.directoryCode}-${it.cardNumber}" }
    }
    val dormantCodeItems = remember(data?.dormantCodes) {
        data?.dormantCodes.orEmpty().withUniqueKeys { "dk-${it.directoryCode}-${it.entryCode}" }
    }
    val unknownCardItems = remember(data?.unknownCards) {
        data?.unknownCards.orEmpty().withUniqueKeys { "u-${it.cardNumber}" }
    }
    val entryCodeItems = remember(data?.entryCodes) {
        data?.entryCodes.orEmpty().withUniqueKeys { "c-${it.directoryCode}-${it.entryCode}" }
    }
    val dormantCount = data?.dormant?.size ?: 0
    val dormantCardsCount = data?.dormantCards?.size ?: 0
    val dormantCodesCount = data?.dormantCodes?.size ?: 0
    val unknownCount = data?.unknownCards?.size ?: 0
    val entryCodeCount = data?.entryCodes?.size ?: 0
    val tabs = remember(dormantCount, dormantCardsCount, dormantCodesCount, unknownCount, entryCodeCount) {
        listOf(
            "Dormant Residents ($dormantCount)",
            "Dormant Cards ($dormantCardsCount)",
            "Dormant Codes ($dormantCodesCount)",
            "Unknown ($unknownCount)",
            "Codes ($entryCodeCount)",
            "Daily Volume"
        )
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { scope.launch { load(days, initial = false) } },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Borderless tonal lookback selector
            item(key = "period", contentType = "period_selector") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LOOKBACK_DAY_OPTIONS.forEach { opt ->
                        val selected = days == opt
                        Surface(
                            onClick = { days = opt },
                            shape = CircleShape,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "${opt}d",
                                style = MaterialTheme.typography.labelLarge,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    }
                }
            }

            error?.let { err ->
                item(key = "err", contentType = "error") {
                    ErrorBanner(err, onRetry = { scope.launch { load(days, initial = false) } })
                }
            }

            if (data != null) {
                val traffic = data.traffic ?: AuditTrafficDto()
                item(key = "kpis", contentType = "kpis") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KpiTile("Total Events", "${traffic.totalEvents}", Modifier.weight(1f))
                            KpiTile("Admits", "${traffic.admits}", Modifier.weight(1f))
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KpiTile("Denies", "${traffic.denies}", Modifier.weight(1f))
                            KpiTile("Open Cycles", "${traffic.openCycles}", Modifier.weight(1f))
                        }
                    }
                }

                if (traffic.byHour.size == 24) {
                    item(key = "hourly", contentType = "hourly_chart") {
                        val byHour = traffic.byHour
                        val peakCount = byHour.maxOrNull() ?: 0
                        val peakHour = byHour.indexOf(peakCount).coerceAtLeast(0)
                        val peak = peakCount.coerceAtLeast(1)
                        val emptyBarColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        val activeBarColor = MaterialTheme.colorScheme.primary
                        SectionCard(title = "Activity by Hour (0–23)", tonal = true) {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(88.dp)
                                    .semantics {
                                        contentDescription =
                                            "Hourly gate activity chart. Peak activity is $peakCount events around hour $peakHour."
                                    }
                                    .drawWithCache {
                                        val gapPx = 3.dp.toPx()
                                        val maxBarHeight = 80.dp.toPx().coerceAtMost(size.height)
                                        val totalGap = gapPx * (byHour.size - 1)
                                        val barWidth = ((size.width - totalGap) / byHour.size).coerceAtLeast(1f)
                                        val radiusPx = minOf(4.dp.toPx(), barWidth / 2f)
                                        val emptyPath = Path()
                                        val activePath = Path()
                                        byHour.forEachIndexed { index, count ->
                                            val fraction = (count.toFloat() / peak.toFloat()).coerceIn(0.06f, 1f)
                                            val barHeight = maxBarHeight * fraction
                                            val left = index * (barWidth + gapPx)
                                            val bottom = size.height
                                            val top = bottom - barHeight
                                            val corner = CornerRadius(radiusPx, minOf(radiusPx, barHeight))
                                            val target = if (count == 0) emptyPath else activePath
                                            target.addRoundRect(
                                                RoundRect(
                                                    left = left,
                                                    top = top,
                                                    right = left + barWidth,
                                                    bottom = bottom,
                                                    topLeftCornerRadius = corner,
                                                    topRightCornerRadius = corner,
                                                    bottomRightCornerRadius = CornerRadius.Zero,
                                                    bottomLeftCornerRadius = CornerRadius.Zero
                                                )
                                            )
                                        }
                                        onDrawBehind {
                                            if (!emptyPath.isEmpty) drawPath(emptyPath, color = emptyBarColor)
                                            if (!activePath.isEmpty) drawPath(activePath, color = activeBarColor)
                                        }
                                    }
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                HOURLY_AXIS_LABELS.forEach { axisLabel ->
                                    Text(
                                        text = axisLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Horizontally scrollable Material 3 FilterChip tab bar for all 5 audit categories
                item(key = "seg", contentType = "segment_tabs") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        tabs.forEachIndexed { idx, label ->
                            FilterChip(
                                selected = tabIndex == idx,
                                onClick = { tabIndex = idx },
                                label = { Text(label, maxLines = 1) }
                            )
                        }
                    }
                }

                when (tabIndex) {
                    0 -> {
                        if (dormantItems.isEmpty()) {
                            item(key = "dormant-empty", contentType = "empty") {
                                BubbleCard { Text("No dormant residents in the last $days days.") }
                            }
                        } else {
                            items(dormantItems, key = { it.first }, contentType = { "dormant_entry" }) { (_, item) ->
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            item.name.ifBlank {
                                                "Unit ${item.directoryCode}"
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        StatusPill("Unit ${item.directoryCode}", tone = PillTone.PRIMARY)
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StatusPill(item.type, tone = PillTone.NEUTRAL)
                                        if (item.entryCode.isNotBlank()) {
                                            StatusPill(
                                                "#${item.entryCode}",
                                                tone = PillTone.SUCCESS
                                            )
                                        }
                                        StatusPill(
                                            formatLocalDate(item.lastSeen).takeIf {
                                                it.isNotBlank()
                                            }?.let { "Last seen $it" }
                                                ?: "Never seen",
                                            tone = PillTone.WARNING
                                        )
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        if (dormantCardItems.isEmpty()) {
                            item(key = "dormant-cards-empty", contentType = "empty") {
                                BubbleCard { Text("No dormant cards in the last $days days.") }
                            }
                        } else {
                            items(dormantCardItems, key = { it.first }, contentType = { "dormant_card" }) { (_, item) ->
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                "Card #${item.cardNumber}",
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            if (item.name.isNotBlank()) {
                                                Text(
                                                    text = item.name,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        if (item.directoryCode.isNotBlank()) {
                                            StatusPill("Unit ${item.directoryCode}", tone = PillTone.PRIMARY)
                                        }
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (item.type.isNotBlank()) StatusPill(item.type, tone = PillTone.NEUTRAL)
                                        StatusPill(
                                            formatLocalDate(item.lastSeen).takeIf {
                                                it.isNotBlank()
                                            }?.let { "Last seen $it" }
                                                ?: "Never seen",
                                            tone = PillTone.WARNING
                                        )
                                    }
                                }
                            }
                        }
                    }

                    2 -> {
                        if (dormantCodeItems.isEmpty()) {
                            item(key = "dormant-codes-empty", contentType = "empty") {
                                BubbleCard { Text("No dormant entry codes in the last $days days.") }
                            }
                        } else {
                            items(dormantCodeItems, key = { it.first }, contentType = { "dormant_code" }) { (_, item) ->
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text("#${item.entryCode}", style = MaterialTheme.typography.titleSmall)
                                            if (item.name.isNotBlank()) {
                                                Text(
                                                    text = item.name,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        if (item.directoryCode.isNotBlank()) {
                                            StatusPill("Unit ${item.directoryCode}", tone = PillTone.PRIMARY)
                                        }
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (item.type.isNotBlank()) StatusPill(item.type, tone = PillTone.NEUTRAL)
                                        StatusPill(
                                            formatLocalDate(item.lastSeen).takeIf {
                                                it.isNotBlank()
                                            }?.let { "Last seen $it" }
                                                ?: "Never seen",
                                            tone = PillTone.WARNING
                                        )
                                    }
                                }
                            }
                        }
                    }

                    3 -> {
                        if (unknownCardItems.isEmpty()) {
                            item(key = "unk-empty", contentType = "empty") {
                                BubbleCard { Text("No unknown card activity in the last $days days.") }
                            }
                        } else {
                            items(unknownCardItems, key = { it.first }, contentType = { "unknown_card" }) { (_, item) ->
                                val minute = item.lastMinute.orEmpty()
                                val canViewSnapshot = item.hasSnapshot &&
                                    minute.isNotBlank() &&
                                    base.isNotBlank() &&
                                    viewerClient != null
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Card #${item.cardNumber}", style = MaterialTheme.typography.titleSmall)
                                        StatusPill("${item.uses} uses", tone = PillTone.WARNING)
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (item.admits > 0) StatusPill("${item.admits} admit", tone = PillTone.SUCCESS)
                                        if (item.denies > 0) StatusPill("${item.denies} deny", tone = PillTone.ERROR)
                                        val formattedLastSeen = formatLocalDate(item.lastSeen)
                                        if (formattedLastSeen.isNotBlank()) {
                                            StatusPill(
                                                "Last $formattedLastSeen",
                                                tone = PillTone.NEUTRAL
                                            )
                                        }
                                    }
                                    if (canViewSnapshot) {
                                        val isLoadingThis = loadingSnapshotMinute == minute
                                        FilledTonalButton(
                                            enabled = loadingSnapshotMinute == null,
                                            onClick = {
                                                loadingSnapshotMinute = minute
                                                error = null
                                                scope.launch {
                                                    runCatchingNonFatal { api.getSnapshots(gatePhone) }
                                                        .onSuccess { reply ->
                                                            val files = reply.snapshots[minute]
                                                                ?.takeIf { it.status != "removed" }
                                                                ?.files
                                                                .orEmpty()
                                                            if (files.isEmpty()) {
                                                                error = "No saved camera files found for $minute."
                                                            } else {
                                                                val hasVideo = files.any {
                                                                    it.endsWith(".mp4", ignoreCase = true)
                                                                }
                                                                val displayFiles = if (hasVideo) {
                                                                    files.filter {
                                                                        it.endsWith(".mp4", ignoreCase = true)
                                                                    }
                                                                } else {
                                                                    files
                                                                }
                                                                val mediaEntries = displayFiles.map { file ->
                                                                    MediaItemEntry(
                                                                        label = file.substringBefore('.').uppercase(),
                                                                        url = "$base/api/gates/$gatePhone/" +
                                                                            "snapshots/$minute/$file",
                                                                        isVideo = file.endsWith(
                                                                            ".mp4",
                                                                            ignoreCase = true
                                                                        )
                                                                    )
                                                                }
                                                                viewingMedia = InsightsMediaViewerState(
                                                                    title = "Card #${item.cardNumber}",
                                                                    subtitle = formatLocalDate(item.lastSeen).ifBlank {
                                                                        minute
                                                                    },
                                                                    items = mediaEntries
                                                                )
                                                            }
                                                        }
                                                        .onFailure {
                                                            error = ApiClientFactory.parseErrorMessage(it)
                                                        }
                                                    loadingSnapshotMinute = null
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.Videocam,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                            Text(if (isLoadingThis) "Loading…" else "View snapshot")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    4 -> {
                        if (entryCodeItems.isEmpty()) {
                            item(key = "codes-empty", contentType = "empty") {
                                BubbleCard { Text("No entry code usage recorded in the last $days days.") }
                            }
                        } else {
                            items(entryCodeItems, key = { it.first }, contentType = { "entry_code" }) { (_, item) ->
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            item.name.ifBlank {
                                                "Unit ${item.directoryCode}"
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        StatusPill(
                                            "#${item.entryCode}",
                                            tone = if (item.flagged) PillTone.ERROR else PillTone.PRIMARY
                                        )
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StatusPill("${item.uses} uses", tone = PillTone.NEUTRAL)
                                        StatusPill("${item.distinctDays} days", tone = PillTone.NEUTRAL)
                                        if (item.offHoursUses >
                                            0
                                        ) {
                                            StatusPill("${item.offHoursUses} off-hours", tone = PillTone.WARNING)
                                        }
                                        if (item.flagged) StatusPill("Flagged", tone = PillTone.ERROR)
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        val dailyTraffic = data?.traffic?.byDay?.reversed()?.take(30).orEmpty()
                        if (dailyTraffic.isEmpty()) {
                            item(key = "daily-empty", contentType = "empty") {
                                BubbleCard { Text("No daily volume recorded in the last 30 days.") }
                            }
                        } else {
                            items(dailyTraffic, key = { "day-${it.date}" }, contentType = { "daily_volume" }) { day ->
                                BubbleCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            day.date,
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        StatusPill("${day.admits + day.denies} total", tone = PillTone.NEUTRAL)
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StatusPill("${day.admits} admits", tone = PillTone.SUCCESS)
                                        StatusPill(
                                            "${day.denies} denies",
                                            tone = if (day.denies > 0) PillTone.ERROR else PillTone.NEUTRAL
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

@Composable
private fun KpiTile(label: String, value: String, modifier: Modifier = Modifier) {
    BubbleCard(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(text = value, style = MaterialTheme.typography.headlineSmall)
    }
}
