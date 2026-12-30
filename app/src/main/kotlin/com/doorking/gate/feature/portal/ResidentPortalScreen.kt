package com.doorking.gate.feature.portal

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.automirrored.rounded.Assignment
import androidx.compose.material.icons.outlined.Fence
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Fence
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.media.MediaItemEntry
import com.doorking.gate.core.media.MediaViewerDialog
import com.doorking.gate.core.media.PdfShareHelper
import com.doorking.gate.core.network.BuzzRelayLabelDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.PortalStatusReply
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.network.TransactionRowDto
import com.doorking.gate.core.ui.components.AccessCredentialsSection
import com.doorking.gate.core.ui.components.BrandSurface
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.GateBrandTitle
import com.doorking.gate.core.ui.components.HiddenStaffGatesBanner
import com.doorking.gate.core.ui.components.PartialLoadBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.SwitchRow
import com.doorking.gate.core.ui.copySensitiveText
import com.doorking.gate.core.ui.theme.LocalDoorkingColors
import com.doorking.gate.feature.admin.AccountSettingsScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private enum class PortalTab(val label: String, val selectedIcon: ImageVector, val unselectedIcon: ImageVector) {
    GATE("Gate", Icons.Rounded.Fence, Icons.Outlined.Fence),
    ACTIVITY("Activity", Icons.Rounded.History, Icons.Outlined.History),
    REQUESTS("Requests", Icons.AutoMirrored.Rounded.Assignment, Icons.AutoMirrored.Outlined.Assignment),
    ACCOUNT("Account", Icons.Rounded.Person, Icons.Outlined.Person)
}

private val PortalTabHistorySaver: Saver<ArrayDeque<PortalTab>, Any> = listSaver(
    save = { it.map(PortalTab::name) },
    restore = { saved ->
        ArrayDeque<PortalTab>().apply {
            saved.mapNotNull { name -> PortalTab.entries.firstOrNull { it.name == name } }
                .forEach(::addLast)
        }
    }
)

private val BUZZ_BUTTON_SHAPE = RoundedCornerShape(16.dp)
private val PORTAL_REQUEST_KINDS = listOf(
    "phone" to "Update call-box phone number",
    "hidden" to "Change directory visibility",
    "cardIssue" to "Lost / damaged remote or card",
    "other" to "Other request"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResidentPortalScreen(
    container: AppContainer,
    gatePhone: String,
    session: SessionResponse?,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onSwitchToStaff: (() -> Unit)?,
    onSignOut: () -> Unit,
    onAccountDeleted: () -> Unit = onSignOut,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    val factory = remember(container, gatePhone) { ResidentPortalViewModel.factory(container, gatePhone) }
    val vm: ResidentPortalViewModel = viewModel(
        key = "portal-$gatePhone",
        factory = factory
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val sessionState = container.sessionStorage.state.collectAsStateWithLifecycle()
    val hardwareVideoDecoding by remember(sessionState) {
        derivedStateOf { sessionState.value.hardwareVideoDecoding }
    }

    var tab by rememberSaveable { mutableStateOf(PortalTab.GATE) }
    val tabHistory = rememberSaveable(saver = PortalTabHistorySaver) { ArrayDeque<PortalTab>() }
    var hasHistory by remember { mutableStateOf(tabHistory.isNotEmpty()) }
    val snackbar = snackbarHostState
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    ReportDrawnWhen { !state.loading }

    fun selectTab(next: PortalTab) {
        if (next == tab) return
        if (tabHistory.lastOrNull() != tab) {
            tabHistory.addLast(tab)
            if (tabHistory.size > 15) {
                tabHistory.removeFirst()
            }
            hasHistory = tabHistory.isNotEmpty()
        }
        tab = next
    }

    BackHandler(enabled = hasHistory || onSwitchToStaff != null) {
        if (tabHistory.isNotEmpty()) {
            tab = tabHistory.removeLast()
            hasHistory = tabHistory.isNotEmpty()
        } else {
            onSwitchToStaff?.invoke()
        }
    }

    val pollGateStatus = tab == PortalTab.GATE
    LifecycleStartEffect(vm, pollGateStatus) {
        vm.setStatusPollingEnabled(pollGateStatus)
        onStopOrDispose {
            vm.setStatusPollingEnabled(false)
        }
    }

    val bannerMessage = state.bannerMessage
    if (bannerMessage != null) {
        LaunchedEffect(bannerMessage) {
            snackbar.showSnackbar(bannerMessage)
            vm.clearBanner()
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        Scaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    scrollBehavior = scrollBehavior,
                    title = {
                        Column {
                            val portalMe = state.me
                            GateBrandTitle(
                                siteName = portalMe?.gate?.siteName?.ifBlank { "Resident Portal" } ?: "Resident Portal",
                                serverUrl = container.sessionStorage.currentServerUrl(),
                                logoUrl = portalMe?.effectiveLogoUrl,
                                logoDarkUrl = portalMe?.effectiveLogoDarkUrl,
                                bannerUrl = portalMe?.effectiveBannerUrl,
                                bannerDarkUrl = portalMe?.effectiveBannerDarkUrl,
                                logoMode = portalMe?.effectiveLogoMode ?: "with_name",
                                surface = BrandSurface.COMPACT,
                                maxHeight = 30.dp,
                                maxWidth = 150.dp,
                                textStyle = MaterialTheme.typography.titleLarge
                            )
                            portalMe?.unit?.let { unit ->
                                Text(
                                    text = "Unit ${unit.directoryCode} · ${unit.name}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    actions = {
                        if (onSwitchToStaff != null) {
                            IconButton(onClick = onSwitchToStaff) {
                                Icon(Icons.Rounded.SwapHoriz, contentDescription = "Staff Console")
                            }
                        }
                        IconButton(onClick = { vm.loadAll(initial = false) }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        PortalTab.entries.forEach { entry ->
                            val selected = tab == entry
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectTab(entry) },
                                icon = {
                                    Icon(
                                        if (selected) entry.selectedIcon else entry.unselectedIcon,
                                        contentDescription = null
                                    )
                                },
                                label = { Text(entry.label) }
                            )
                        }
                    }
                }
            }
        ) { padding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(padding)
                    .padding(padding)
            ) {
                if (useRail) {
                    NavigationRail(
                        windowInsets = WindowInsets.displayCutout.only(WindowInsetsSides.Start),
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        PortalTab.entries.forEach { entry ->
                            val selected = tab == entry
                            NavigationRailItem(
                                selected = selected,
                                onClick = { selectTab(entry) },
                                icon = {
                                    Icon(
                                        if (selected) entry.selectedIcon else entry.unselectedIcon,
                                        contentDescription = null
                                    )
                                },
                                label = { Text(entry.label) }
                            )
                        }
                    }
                    VerticalDivider()
                }

                if (state.loading && state.me == null) {
                    FullScreenLoading(
                        label = "Loading your gate…",
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    PullToRefreshBox(
                        isRefreshing = state.refreshing,
                        onRefresh = { vm.loadAll(initial = false) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 600.dp)
                                    .fillMaxSize()
                            ) {
                                when (tab) {
                                    PortalTab.GATE -> PortalGateTab(
                                        state = state,
                                        hasHiddenStaffGates = session?.hasHiddenStaffGates == true,
                                        onSignOut = onSignOut,
                                        onSelectUnit = vm::selectUnit,
                                        onBuzz = vm::buzz,
                                        onReroll = vm::rerollCode,
                                        onSetDirectoryHidden = vm::setDirectoryHidden,
                                        onSharePdf = {
                                            scope.launch {
                                                vm.downloadInstructionsPdfBytes()
                                                    .onSuccess { (name, bytes) ->
                                                        PdfShareHelper.sharePdfBytes(context, name, bytes)
                                                            .onFailure {
                                                                snackbar.showSnackbar(it.message ?: "Share failed")
                                                            }
                                                    }
                                                    .onFailure {
                                                        snackbar.showSnackbar(it.message ?: "Download failed")
                                                    }
                                            }
                                        },
                                        onCopyCode = { code ->
                                            copySensitiveText(context, "Gate Entry Code", code)
                                            scope.launch { snackbar.showSnackbar("Entry code copied") }
                                        },
                                        onRetry = { vm.loadAll(initial = false) },
                                        statusFlow = vm.status
                                    )

                                    PortalTab.ACTIVITY -> PortalActivityTab(
                                        state = state,
                                        serverUrl = container.sessionStorage.currentServerUrl(),
                                        gatePhone = gatePhone,
                                        okHttpClient = container.mediaOkHttpClient,
                                        hardwareVideoDecoding = hardwareVideoDecoding,
                                        onReport = vm::reportSuspicious
                                    )

                                    PortalTab.REQUESTS -> PortalRequestsTab(
                                        state = state,
                                        onSubmit = vm::submitRequest
                                    )

                                    PortalTab.ACCOUNT -> AccountSettingsScreen(
                                        api = container.api,
                                        themeMode = themeMode,
                                        onSelectTheme = onSelectTheme,
                                        residentMode = true,
                                        session = session,
                                        passkeyAuthenticator = container.passkeyAuthenticator,
                                        sessionStorage = container.sessionStorage,
                                        socialLinkEvents = container.socialLinkEvents,
                                        onSwitchToStaff = onSwitchToStaff,
                                        onProfileUpdated = { vm.loadAll(initial = false) },
                                        onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                                        onSignOut = onSignOut,
                                        onAccountDeleted = onAccountDeleted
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortalGateTab(
    state: ResidentPortalUiState,
    hasHiddenStaffGates: Boolean = false,
    onSignOut: () -> Unit = {},
    onSelectUnit: (String) -> Unit,
    onBuzz: (Int, String) -> Unit,
    onReroll: () -> Unit,
    onSetDirectoryHidden: (Boolean) -> Unit = {},
    onSharePdf: () -> Unit,
    onCopyCode: (String) -> Unit,
    onRetry: () -> Unit = {},
    statusFlow: StateFlow<PortalStatusReply>? = null
) {
    val me = state.me
    var confirmReroll by rememberSaveable { mutableStateOf(false) }

    val entryCodeDigits = me?.gate?.capabilities?.entryCodeDigits ?: 4
    if (confirmReroll) {
        AlertDialog(
            onDismissRequest = { confirmReroll = false },
            title = { Text("Generate a new gate code?") },
            text = {
                Text(
                    "This replaces your $entryCodeDigits-digit entry code with a new random code. Changes sync to the physical gate on the next scheduled send (or immediately if auto-send is enabled)."
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmReroll = false
                    onReroll()
                }) { Text("Generate new code") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReroll = false }) { Text("Cancel") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (hasHiddenStaffGates) {
            item(key = "hidden_staff_gates", contentType = "banner") {
                HiddenStaffGatesBanner(onSignOut = onSignOut)
            }
        }
        if (state.error != null) {
            item(key = "error", contentType = "error") { ErrorBanner(state.error, onRetry = onRetry) }
        }
        if (state.partialLoad.isPartial) {
            item(key = "partial_load", contentType = "banner") {
                PartialLoadBanner(state.partialLoad, onRetry = onRetry)
            }
        }
        if (me == null) return@LazyColumn

        if (me.units.size > 1) {
            item(key = "units", contentType = "units") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    me.units.forEach { u ->
                        FilterChip(
                            selected = u.directoryCode == me.unit.directoryCode,
                            onClick = { onSelectUnit(u.directoryCode) },
                            label = { Text("Unit ${u.directoryCode} · ${u.name}") }
                        )
                    }
                }
            }
        }

        val liveRelaysAvailable = GateConnTypes.liveRelaysAvailable(
            me.gate.connType,
            me.gate.capabilities,
            state.status
        )
        if (!liveRelaysAvailable) {
            item(key = "buzz_unavailable", contentType = "note") {
                Text(
                    text = GateConnTypes.residentBuzzUnavailableMessage(me.gate.capabilities),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        val maxRelays = me.gate.capabilities.maxRelays
        val visibleBuzzRelays = me.portal.buzzRelayLabels.filter { it.relay in 0 until maxRelays }
        if (me.portal.buzzEnabled && visibleBuzzRelays.isNotEmpty() && liveRelaysAvailable) {
            item(key = "buzz_section", contentType = "buzz_section") {
                PortalBuzzSection(
                    relays = visibleBuzzRelays,
                    buzzingRelay = state.buzzingRelay,
                    statusFlow = statusFlow,
                    fallbackStatus = state.status,
                    onBuzz = onBuzz
                )
            }
        }

        item(key = "access", contentType = "access") {
            SectionCard(
                title = "My Gate Access",
                tonal = true,
                trailing = {
                    if (me.reroll.pendingSend) {
                        StatusPill(text = "Sync pending", tone = PillTone.WARNING)
                    }
                }
            ) {
                EntryCodeRow(
                    unitCode = me.unit.directoryCode,
                    entryCode = me.unit.entryCode,
                    entryCodeDigits = entryCodeDigits,
                    onCopyCode = onCopyCode
                )

                if (me.gate.capabilities.supportsHiddenDirectory) {
                    SwitchRow(
                        title = "Hide from directory",
                        subtitle = if (me.unit.hidden) {
                            "Your name is hidden on the gate call-box."
                        } else {
                            "Visitors can find your name on the gate call-box."
                        },
                        checked = me.unit.hidden,
                        enabled = !state.visibilityBusy,
                        onCheckedChange = onSetDirectoryHidden
                    )
                }

                if (me.portal.maxRerollsPerDay > 0) {
                    FilledTonalButton(
                        onClick = { confirmReroll = true },
                        enabled = !state.rerollBusy && me.reroll.remainingToday > 0,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (state.rerollBusy) {
                                "Generating…"
                            } else {
                                "Get a new gate code (${me.reroll.remainingToday}/${me.reroll.maxPerDay} left today)"
                            }
                        )
                    }
                }

                FilledTonalButton(
                    onClick = onSharePdf,
                    enabled = !state.pdfBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null)
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (state.pdfBusy) "Preparing PDF…" else "Share Instructions PDF")
                }
            }
        }

        if (me.unit.cards.isNotEmpty()) {
            item(key = "cards", contentType = "cards") {
                val credentials = remember(me.unit.cards) {
                    me.unit.cards.map { it.number to it.device }
                }
                AccessCredentialsSection(
                    title = "Assigned remotes & cards",
                    credentials = credentials,
                    onCopyNumber = onCopyCode,
                    topLevel = true
                )
            }
        }
    }
}

/**
 * Isolated leaf composable collecting live portal status (`vm.status`) so 1 Hz cooldown ticks and
 * SSE status updates only recompose the buzz buttons, not the surrounding Scaffold or LazyColumn.
 */
@Composable
private fun PortalBuzzSection(
    relays: List<BuzzRelayLabelDto>,
    buzzingRelay: Int?,
    statusFlow: StateFlow<PortalStatusReply>?,
    fallbackStatus: PortalStatusReply,
    onBuzz: (Int, String) -> Unit
) {
    val status = if (statusFlow != null) {
        statusFlow.collectAsStateWithLifecycle().value
    } else {
        fallbackStatus
    }
    val haptic = LocalHapticFeedback.current
    val semantic = LocalDoorkingColors.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        relays.forEach { entry ->
            val isBuzzing = buzzingRelay == entry.relay
            val isOffline = status.busyReason == "offline"
            val isBusy = !status.available && !isOffline
            val isCooldown = !isBusy && !isOffline && status.cooldownSeconds > 0
            val enabled = !isOffline && !isBusy && !isCooldown && buzzingRelay == null

            val containerColor = when {
                isOffline -> MaterialTheme.colorScheme.surfaceContainerHighest
                isBusy -> semantic.warning
                isCooldown -> MaterialTheme.colorScheme.surfaceContainerHighest
                else -> semantic.success
            }
            val contentColor = when {
                isOffline -> MaterialTheme.colorScheme.onSurfaceVariant
                isBusy -> semantic.onWarning
                isCooldown -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> semantic.onSuccess
            }
            val buttonLabel = when {
                isBuzzing -> "Opening ${entry.name}…"

                isOffline -> "${entry.name} · Gate offline"

                isBusy -> status.percent?.let { "${entry.name} · Busy $it%" }
                    ?: "${entry.name} · Busy"

                isCooldown -> "${entry.name} · Wait ${status.cooldownSeconds}s"

                else -> "Open ${entry.name}"
            }

            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onBuzz(entry.relay, entry.name)
                },
                enabled = enabled,
                shape = BUZZ_BUTTON_SHAPE,
                colors = ButtonDefaults.buttonColors(
                    containerColor = containerColor,
                    contentColor = contentColor,
                    disabledContainerColor = containerColor,
                    disabledContentColor = contentColor
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
            ) {
                if (isBuzzing) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = contentColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(buttonLabel, style = MaterialTheme.typography.titleMedium)
                } else {
                    Icon(
                        imageVector = when {
                            isOffline -> Icons.Rounded.Schedule
                            isBusy -> Icons.Rounded.HourglassTop
                            isCooldown -> Icons.Rounded.Schedule
                            else -> Icons.Rounded.LockOpen
                        },
                        contentDescription = null
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(buttonLabel, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun EntryCodeRow(unitCode: String, entryCode: String, entryCodeDigits: Int = 4, onCopyCode: (String) -> Unit) {
    var revealCode by remember(unitCode) { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Entry code",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val display = when {
                entryCode.isBlank() -> "None assigned"
                revealCode -> "#$entryCode"
                else -> "#${"•".repeat(entryCodeDigits.coerceAtLeast(1))}"
            }
            Text(
                text = display,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            )
            RevealCountdownLabel(
                revealed = revealCode,
                onExpired = { revealCode = false }
            )
        }
        if (entryCode.isNotBlank()) {
            Row {
                IconButton(onClick = { revealCode = !revealCode }) {
                    Icon(
                        imageVector = if (revealCode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (revealCode) "Hide entry code" else "Reveal entry code"
                    )
                }
                IconButton(onClick = { onCopyCode(entryCode) }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy entry code")
                }
            }
        }
    }
}

/**
 * Isolated 1 Hz countdown leaf so ticking 30s -> 0s recomposes only this label instead of the whole tab.
 */
@Composable
private fun RevealCountdownLabel(revealed: Boolean, onExpired: () -> Unit) {
    if (!revealed) return
    var revealSeconds by remember { mutableIntStateOf(30) }
    val latestOnExpired by rememberUpdatedState(onExpired)

    LaunchedEffect(Unit) {
        revealSeconds = 30
        while (revealSeconds > 0) {
            delay(1_000L)
            revealSeconds -= 1
        }
        latestOnExpired()
    }

    if (revealSeconds > 0) {
        Text(
            text = "Hides automatically in ${revealSeconds}s",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PortalActivityTab(
    state: ResidentPortalUiState,
    serverUrl: String,
    gatePhone: String,
    okHttpClient: okhttp3.OkHttpClient,
    hardwareVideoDecoding: Boolean = true,
    onReport: (TransactionRowDto, String, () -> Unit) -> Unit
) {
    val keyedActivity = remember(state.activity) {
        val seen = HashMap<String, Int>(state.activity.size)
        state.activity.map { row ->
            val baseKey = "${row.source ?: "gate"}-${row.txKey ?: "${row.ts}-${row.raw}"}"
            val occurrence = seen[baseKey] ?: 0
            seen[baseKey] = occurrence + 1
            (if (occurrence == 0) baseKey else "$baseKey#$occurrence") to row
        }
    }
    var reportingKey by rememberSaveable { mutableStateOf<String?>(null) }
    val reporting = remember(reportingKey, keyedActivity) {
        reportingKey?.let { key -> keyedActivity.firstOrNull { it.first == key }?.second }
    }
    LaunchedEffect(state.me, state.loading, reporting) {
        if (state.me != null && !state.loading && reporting == null) reportingKey = null
    }
    var reportNote by rememberSaveable(reportingKey) { mutableStateOf("") }
    var viewing by remember { mutableStateOf<Pair<TransactionRowDto, List<MediaItemEntry>>?>(null) }
    val base = serverUrl.trimEnd('/')
    val unitCode = state.me?.unit?.directoryCode.orEmpty()

    viewing?.let { (tx, items) ->
        MediaViewerDialog(
            title = tx.eventType.ifBlank { "Gate Event" },
            subtitle = "${tx.date} ${tx.time} · ${tx.access}".trim(),
            items = items,
            okHttpClient = okHttpClient,
            hardwareVideoDecoding = hardwareVideoDecoding,
            onDismiss = { viewing = null }
        )
    }

    if (reporting != null) {
        AlertDialog(
            onDismissRequest = {
                if (!state.reportBusy) {
                    reportingKey = null
                    reportNote = ""
                }
            },
            title = { Text("Report suspicious activity") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "${reporting.eventType} · ${reporting.date} ${reporting.time}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    TextField(
                        value = reportNote,
                        onValueChange = { reportNote = it },
                        enabled = !state.reportBusy,
                        label = { Text("Optional details for management") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !state.reportBusy,
                    onClick = {
                        onReport(reporting, reportNote) {
                            reportingKey = null
                            reportNote = ""
                        }
                    }
                ) { Text(if (state.reportBusy) "Submitting…" else "Submit report") }
            },
            dismissButton = {
                TextButton(
                    enabled = !state.reportBusy,
                    onClick = {
                        reportingKey = null
                        reportNote = ""
                    }
                ) { Text("Cancel") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (keyedActivity.isEmpty()) {
            item(key = "empty", contentType = "empty") {
                BubbleCard {
                    Text("No recent activity", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Gate entries using your directory code, entry code, remotes, or " +
                            "Buzz Me In appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(
                items = keyedActivity,
                key = { it.first },
                contentType = { "activity_row" }
            ) { (rowKey, row) ->
                val accessTone = when {
                    row.access.contains("Deny", ignoreCase = true) -> PillTone.ERROR
                    row.access.contains("Admit", ignoreCase = true) -> PillTone.SUCCESS
                    else -> PillTone.NEUTRAL
                }
                val timestampLabel = remember(row.date, row.time) { "${row.date} ${row.time}".trim() }
                BubbleCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = row.eventType.ifBlank { "Gate Event" },
                                style = MaterialTheme.typography.titleSmall
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (row.access.isNotBlank()) StatusPill(row.access, tone = accessTone)
                                StatusPill(timestampLabel, tone = PillTone.NEUTRAL)
                                if (!row.number.isNullOrBlank()) StatusPill("#${row.number}", tone = PillTone.PRIMARY)
                                if (row.reported == true) StatusPill("Reported", tone = PillTone.WARNING)
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (state.showSnapshots && row.camera && row.minute.isNotBlank() && unitCode.isNotBlank()) {
                                IconButton(onClick = {
                                    val q = "?code=$unitCode"
                                    val items = listOf(
                                        MediaItemEntry(
                                            "Video",
                                            "$base/api/portal/gates/$gatePhone/snapshots/${row.minute}/ch1.mp4$q",
                                            isVideo = true
                                        ),
                                        MediaItemEntry(
                                            "Photo",
                                            "$base/api/portal/gates/$gatePhone/snapshots/${row.minute}/ch1.jpg$q",
                                            isVideo = false
                                        )
                                    )
                                    viewing = row to items
                                }) {
                                    Icon(Icons.Rounded.PhotoCamera, contentDescription = "View gate photo or video")
                                }
                            }
                            if (row.reported != true && !row.txKey.isNullOrBlank()) {
                                IconButton(onClick = { reportingKey = rowKey }) {
                                    Icon(Icons.Rounded.Flag, contentDescription = "Report suspicious")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PortalRequestsTab(
    state: ResidentPortalUiState,
    onSubmit: (kind: String, phone: String, note: String, onDone: () -> Unit) -> Unit
) {
    var kindExpanded by rememberSaveable { mutableStateOf(false) }
    var selectedKind by rememberSaveable { mutableStateOf(PORTAL_REQUEST_KINDS.first().first) }
    var phone by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (state.me?.portal?.allowRequests == true) {
            item(key = "form", contentType = "request_form") {
                SectionCard(title = "Request a Change", tonal = true) {
                    ExposedDropdownMenuBox(
                        expanded = kindExpanded,
                        onExpandedChange = { kindExpanded = !kindExpanded }
                    ) {
                        TextField(
                            value =
                                PORTAL_REQUEST_KINDS.firstOrNull { it.first == selectedKind }?.second ?: selectedKind,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Request type") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = kindExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        )
                        ExposedDropdownMenu(expanded = kindExpanded, onDismissRequest = { kindExpanded = false }) {
                            PORTAL_REQUEST_KINDS.forEach { (id, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        selectedKind = id
                                        kindExpanded = false
                                    }
                                )
                            }
                        }
                    }
                    if (selectedKind == "phone") {
                        TextField(
                            value = phone,
                            onValueChange = { phone = it },
                            label = { Text("New phone number") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    TextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text("Details") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled =
                            !state.requestBusy && (selectedKind != "phone" || phone.isNotBlank()) &&
                                (selectedKind == "phone" || note.isNotBlank()),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            onSubmit(selectedKind, phone, note) {
                                phone = ""
                                note = ""
                            }
                        }
                    ) {
                        Text(if (state.requestBusy) "Sending…" else "Send request to management")
                    }
                }
            }
        }

        if (state.requests.isEmpty()) {
            item(key = "reqs-empty", contentType = "empty") {
                BubbleCard {
                    Text("No requests yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (state.me?.portal?.allowRequests == true) {
                            "Submitted change requests and management responses appear here."
                        } else {
                            "Self-service requests are currently turned off for this gate."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        items(items = state.requests, key = { it.id }, contentType = { "request_row" }) { req ->
            val tone = when (req.status) {
                "approved" -> PillTone.SUCCESS
                "rejected" -> PillTone.ERROR
                else -> PillTone.WARNING
            }
            BubbleCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = req.kind.replaceFirstChar(Char::uppercase), style = MaterialTheme.typography.titleSmall)
                    StatusPill(text = req.status.replaceFirstChar(Char::uppercase), tone = tone)
                }
                if (req.note.isNotBlank()) {
                    Text(text = req.note, style = MaterialTheme.typography.bodyMedium)
                }
                if (!req.reviewNote.isNullOrBlank()) {
                    Text(
                        text = "Management: ${req.reviewNote}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
