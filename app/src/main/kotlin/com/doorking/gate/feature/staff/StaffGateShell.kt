package com.doorking.gate.feature.staff

import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.outlined.Fence
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fence
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.media.LiveCameraDialog
import com.doorking.gate.core.media.PdfShareHelper
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.ui.components.BrandSurface
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.GateBrandTitle
import com.doorking.gate.core.ui.components.GateBrandingState
import com.doorking.gate.core.ui.components.PartialLoadBanner
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import com.doorking.gate.feature.admin.AccountSettingsScreen
import com.doorking.gate.feature.admin.BoardSection
import com.doorking.gate.feature.admin.BoardSettingsScreen
import com.doorking.gate.feature.admin.HistoryScreen
import com.doorking.gate.feature.admin.InsightsScreen
import com.doorking.gate.feature.admin.SchedulesScreen
import com.doorking.gate.feature.admin.SettingsDraftActions
import com.doorking.gate.feature.admin.SystemSettingsScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private enum class StaffTab(val label: String) {
    RESIDENTS("Residents"),
    VENDORS("Vendors"),
    TRANSACTIONS("Activity"),
    MORE("More")
}

private sealed interface MoreSubScreen {
    data object Insights : MoreSubScreen
    data object History : MoreSubScreen
    data object Schedules : MoreSubScreen
    data class Board(val section: BoardSection) : MoreSubScreen
    data object SystemSettings : MoreSubScreen
    data object Account : MoreSubScreen
}

private data class NavHistoryEntry(val tab: StaffTab, val subScreen: MoreSubScreen?)

private fun MoreSubScreen.encodeKey(): String = when (this) {
    MoreSubScreen.Insights -> "insights"
    MoreSubScreen.History -> "history"
    MoreSubScreen.Schedules -> "schedules"
    is MoreSubScreen.Board -> "board:${section.name}"
    MoreSubScreen.SystemSettings -> "system"
    MoreSubScreen.Account -> "account"
}

private fun decodeMoreSubScreen(key: String?): MoreSubScreen? = when {
    key.isNullOrBlank() -> null

    key == "insights" -> MoreSubScreen.Insights

    key == "history" -> MoreSubScreen.History

    key == "schedules" -> MoreSubScreen.Schedules

    key.startsWith("board:") -> {
        val sectionName = key.removePrefix("board:")
        BoardSection.entries.firstOrNull { it.name == sectionName }?.let(MoreSubScreen::Board)
    }

    key == "system" -> MoreSubScreen.SystemSettings

    key == "account" -> MoreSubScreen.Account

    else -> null
}

private val MoreSubScreenSaver: Saver<MoreSubScreen?, String> = Saver(
    save = { it?.encodeKey().orEmpty() },
    restore = { decodeMoreSubScreen(it) }
)

private val NavHistorySaver: Saver<ArrayDeque<NavHistoryEntry>, Any> = listSaver(
    save = { queue -> queue.map { "${it.tab.name}|${it.subScreen?.encodeKey().orEmpty()}" } },
    restore = { saved ->
        ArrayDeque<NavHistoryEntry>().apply {
            saved.forEach { encoded ->
                val tabName = encoded.substringBefore('|')
                val subKey = encoded.substringAfter('|', "")
                val tab = StaffTab.entries.firstOrNull { it.name == tabName } ?: return@forEach
                addLast(NavHistoryEntry(tab, decodeMoreSubScreen(subKey)))
            }
        }
    }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaffGateShell(
    container: AppContainer,
    gatePhone: String,
    session: SessionResponse?,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onSwitchGate: () -> Unit,
    onOpenResidentPortal: (() -> Unit)?,
    onSignOut: () -> Unit,
    onAccountDeleted: () -> Unit = onSignOut,
    onGateBrandingChanged: (GateBrandingState) -> Unit = {},
    onGateConnTypeChanged: (
        connType: String,
        capabilities: GateCapabilities,
        boardRevision: String?
    ) -> Unit = { _, _, _ -> },
    onRefreshGateSession: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    val factory = remember(container, gatePhone) { StaffGateViewModel.factory(container, gatePhone) }
    val vm: StaffGateViewModel = viewModel(
        key = "staff-$gatePhone",
        factory = factory
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val sessionState = container.sessionStorage.state.collectAsStateWithLifecycle()
    val hardwareVideoDecoding by remember(sessionState) {
        derivedStateOf { sessionState.value.hardwareVideoDecoding }
    }

    var tab by rememberSaveable { mutableStateOf(StaffTab.RESIDENTS) }
    var subScreen by rememberSaveable(stateSaver = MoreSubScreenSaver) { mutableStateOf<MoreSubScreen?>(null) }
    val navHistory = rememberSaveable(saver = NavHistorySaver) { ArrayDeque<NavHistoryEntry>() }
    var hasHistory by remember { mutableStateOf(navHistory.isNotEmpty()) }
    var draftActions by remember { mutableStateOf<SettingsDraftActions?>(null) }
    var pendingNavigation by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showGateSheet by rememberSaveable { mutableStateOf(false) }
    var showRelaysSheet by rememberSaveable { mutableStateOf(false) }
    var showJobDialog by rememberSaveable { mutableStateOf(false) }
    var showActivityExportDialog by rememberSaveable { mutableStateOf(false) }
    var showLiveCameraDialog by rememberSaveable { mutableStateOf(false) }
    var editingResidentCode by rememberSaveable { mutableStateOf<String?>(null) }
    val editingResident = remember(editingResidentCode, state.residentsReply?.rows) {
        val code = editingResidentCode ?: return@remember null
        state.residentsReply?.rows?.firstOrNull { it.directoryCode == code }
    }
    LaunchedEffect(state.residentsReply, editingResident) {
        if (state.residentsReply != null && editingResident == null) {
            editingResidentCode = null
        }
    }
    var showAddResident by rememberSaveable { mutableStateOf(false) }

    val snackbar = snackbarHostState
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    val role = session?.gate?.role.orEmpty().lowercase()
    val isAdmin = role == "admin"
    val readOnly = role == "readonly"
    val canEdit = !readOnly
    val unsavedDraft = draftActions?.unsavedCount ?: 0

    fun showMessage(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    // Prevent silent loss of unsaved Board Settings edits when leaving the screen.
    fun navigateGuarded(action: () -> Unit) {
        if (unsavedDraft > 0) {
            pendingNavigation = action
        } else {
            action()
        }
    }

    fun navigateTo(nextTab: StaffTab, nextSub: MoreSubScreen? = null) {
        if (nextTab == tab && nextSub == subScreen) return
        navigateGuarded {
            val current = NavHistoryEntry(tab, subScreen)
            if (navHistory.lastOrNull() != current) {
                navHistory.addLast(current)
                if (navHistory.size > 25) {
                    navHistory.removeFirst()
                }
                hasHistory = navHistory.isNotEmpty()
            }
            tab = nextTab
            subScreen = nextSub
        }
    }

    fun goBack() {
        if (navHistory.isNotEmpty()) {
            navigateGuarded {
                if (navHistory.isNotEmpty()) {
                    val prev = navHistory.removeLast()
                    hasHistory = navHistory.isNotEmpty()
                    tab = prev.tab
                    subScreen = prev.subScreen
                }
            }
        } else if (subScreen != null) {
            navigateGuarded {
                subScreen = null
            }
        }
    }

    BackHandler(enabled = hasHistory || subScreen != null) {
        goBack()
    }

    if (pendingNavigation != null) {
        AlertDialog(
            onDismissRequest = { pendingNavigation = null },
            title = { Text("Discard $unsavedDraft unsaved change(s)?") },
            text = {
                Text(
                    "Leaving Board Settings will discard your unsaved edits. Open the Gate tab first if you want to save them to the working copy."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        draftActions?.discard()
                        val go = pendingNavigation
                        pendingNavigation = null
                        go?.invoke()
                    }
                ) { Text("Discard & Leave") }
            },
            dismissButton = {
                TextButton(onClick = { pendingNavigation = null }) { Text("Keep editing") }
            }
        )
    }

    ReportDrawnWhen { !state.loading }

    val bannerMessage = state.bannerMessage
    if (bannerMessage != null) {
        LaunchedEffect(bannerMessage) {
            snackbar.showSnackbar(bannerMessage)
            vm.clearBanner()
        }
    }

    val sessionGate = session?.gate?.takeIf { it.phoneNumber == gatePhone }
    LaunchedEffect(
        vm,
        sessionGate?.connType,
        sessionGate?.capabilities,
        sessionGate?.openableRelays,
        sessionGate?.boardRevision,
        sessionGate?.dkCloudEnabled
    ) {
        if (sessionGate != null) {
            vm.setGateCapabilities(
                sessionGate.connType,
                sessionGate.capabilities,
                sessionGate.openableRelays,
                sessionGate.boardRevision,
                sessionGate.dkCloudEnabled
            )
        }
    }

    // Keep 1812 gates off the hidden Vendors tab.
    LaunchedEffect(state.isSeries1812, tab) {
        if (state.isSeries1812 && tab == StaffTab.VENDORS) {
            tab = StaffTab.RESIDENTS
            subScreen = null
        }
    }

    val openLiveRelays: () -> Unit = {
        showRelaysSheet = true
        if (!state.isManualRelayRefreshOnly) {
            vm.refreshRelays()
        }
    }

    LaunchedEffect(vm) {
        vm.jobFinishedRefreshEvents.collect {
            onRefreshGateSession()
        }
    }

    LifecycleStartEffect(vm) {
        vm.setActive(true)
        onStopOrDispose {
            vm.setActive(false)
        }
    }

    state.sendConfirmation?.let { confirmation ->
        SendPreviewDialog(
            preview = confirmation.preview,
            onConfirmSend = {
                vm.clearJobActionError()
                vm.confirmSend(confirmation) { showJobDialog = true }
            },
            onDismiss = vm::dismissSendPreview,
            fullImageSync = state.capabilities.fullImageSync,
            writesEnabled = state.capabilities.writesEnabled,
            systemFamily = state.capabilities.systemFamily,
            forceOverwrite = confirmation.forceOverwrite,
            isCloudOverwrite = confirmation.isCloudOverwrite,
            notice = confirmation.notice
        )
    }

    if (showJobDialog) {
        StaffJobProgressHost(
            liveStateFlow = vm.liveState,
            isAdmin = isAdmin,
            onRefresh = vm::refreshJob,
            onPullResidents = { vm.startPull("residents", fromJobDialog = true) },
            onRequestOverwrite = if (isAdmin) {
                { conflictKey, isCloud ->
                    vm.loadSendPreview(
                        forceOverwrite = true,
                        expectedConflictGeneration = conflictKey,
                        isCloudOverwrite = isCloud
                    )
                }
            } else {
                null
            },
            onRetrySend = if (isAdmin) ({ vm.loadSendPreview() }) else null,
            onDismiss = {
                vm.clearJobActionError()
                showJobDialog = false
            }
        )
    }

    val cameraChannels = state.cameras?.channels.orEmpty()
    if (showLiveCameraDialog && cameraChannels.isNotEmpty()) {
        LiveCameraDialog(
            serverUrl = vm.serverUrl(),
            gatePhone = gatePhone,
            channels = cameraChannels,
            okHttpClient = container.mediaOkHttpClient,
            onDismiss = { showLiveCameraDialog = false }
        )
    }

    if (showActivityExportDialog) {
        val hasCamera = state.cameras != null
        val isVideoMode = state.cameras?.mode == "video"
        val cameraRunning = state.snapRun?.state == "running"
        AlertDialog(
            onDismissRequest = { showActivityExportDialog = false },
            title = { Text("Export or download") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        enabled = state.transactions.isNotEmpty(),
                        onClick = {
                            showActivityExportDialog = false
                            val transactions = state.transactions
                            scope.launch {
                                PdfShareHelper.shareTransactionsCsv(
                                    context = context,
                                    filename = "transactions-$gatePhone.csv",
                                    rows = transactions,
                                    subject = "Gate Activity Export"
                                ).onFailure { err ->
                                    snackbar.showSnackbar(err.message ?: "CSV export failed")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Export Activity CSV") }
                    if (hasCamera) {
                        Button(
                            enabled = !cameraRunning,
                            onClick = {
                                showActivityExportDialog = false
                                vm.requestAllSnapshots()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                when {
                                    cameraRunning -> "Camera download already running"
                                    isVideoMode -> "Download Camera Videos"
                                    else -> "Download Camera Snapshots"
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showActivityExportDialog = false }) { Text("Close") }
            }
        )
    }

    if (showGateSheet) {
        val sheetState = rememberExpandedModalSheetState()
        ModalBottomSheet(onDismissRequest = { showGateSheet = false }, sheetState = sheetState) {
            StaffGateSheetHost(
                state = state,
                liveStateFlow = vm.liveState,
                isAdmin = isAdmin,
                readOnly = readOnly,
                draftActions = draftActions,
                onPreviewSend = {
                    showGateSheet = false
                    vm.loadSendPreview()
                },
                onResetWorkingCopy = vm::resetWorkingCopy,
                onPull = { what ->
                    vm.clearJobActionError()
                    vm.startPull(what)
                    showJobDialog = true
                },
                onOpenLiveRelays = openLiveRelays,
                onShowProgress = {
                    vm.clearJobActionError()
                    showJobDialog = true
                    vm.refreshJob()
                },
                onClose = { showGateSheet = false }
            )
        }
    }

    if (showRelaysSheet) {
        val sheetState = rememberExpandedModalSheetState()
        ModalBottomSheet(onDismissRequest = { showRelaysSheet = false }, sheetState = sheetState) {
            StaffLiveRelaysSheetHost(
                state = state,
                liveStateFlow = vm.liveState,
                isAdmin = isAdmin,
                onRefresh = vm::refreshRelays,
                onToggleRelay = vm::toggleRelay,
                onCancelTimer = vm::cancelRelayTimer,
                onRenameRelay = vm::updateRelayLabel,
                onPrepareRelayRename = vm::prepareRelayRename,
                onClearRelayRename = vm::clearRelayRenameBase,
                onClose = { showRelaysSheet = false }
            )
        }
    }

    val gateTitle = session?.gate?.siteName?.ifBlank { gatePhone } ?: gatePhone
    val hasEdits = hasPendingSend(state.residentsReply?.cache)
    val hasOwnPortalUnit = remember(
        session?.hasPortalUnit,
        session?.user,
        state.prefs.residentPortal?.enabled,
        state.residentsReply?.rows
    ) {
        session?.hasPortalUnit == true ||
            (
                state.prefs.residentPortal?.enabled == true &&
                    state.residentsReply?.rows?.any { row ->
                        row.portalEnabled == true && row.portalUsername.equals(session?.user, ignoreCase = true)
                    } == true
                )
    }
    val rowsForTab = remember(state.residentsReply?.rows, tab, state.capabilities.systemFamily) {
        if (tab == StaffTab.RESIDENTS || tab == StaffTab.VENDORS) {
            val isVendor = tab == StaffTab.VENDORS
            val is1812 = state.isSeries1812
            state.residentsReply?.rows.orEmpty().filter { row ->
                if (!isVisibleDirectoryRow(row)) return@filter false
                if (is1812 && !isVendor) {
                    !row.type.equals("Vendor", ignoreCase = true)
                } else {
                    row.type.equals("Vendor", ignoreCase = true) == isVendor
                }
            }
        } else {
            emptyList()
        }
    }

    val topTitle = when (subScreen) {
        null -> gateTitle
        MoreSubScreen.Insights -> "Insights"
        MoreSubScreen.History -> "History"
        MoreSubScreen.Schedules -> "Schedules"
        is MoreSubScreen.Board -> "Board Settings"
        MoreSubScreen.SystemSettings -> "System Settings"
        MoreSubScreen.Account -> "User Settings"
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        val staffNavItems = remember(state.isSeries1812) {
            buildList {
                add(Triple(StaffTab.RESIDENTS, "Residents", Icons.Rounded.People to Icons.Outlined.People))
                if (!state.isSeries1812) {
                    add(Triple(StaffTab.VENDORS, "Vendors", Icons.Rounded.Work to Icons.Outlined.WorkOutline))
                }
                add(
                    Triple(
                        StaffTab.TRANSACTIONS,
                        "Activity",
                        Icons.AutoMirrored.Rounded.ListAlt to Icons.AutoMirrored.Outlined.ListAlt
                    )
                )
                add(Triple(null, "Gate", null))
                add(Triple(StaffTab.MORE, "More", Icons.Rounded.MoreHoriz to Icons.Outlined.MoreHoriz))
            }
        }
        Scaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    scrollBehavior = scrollBehavior,
                    title = {
                        Column {
                            if (subScreen == null) {
                                GateBrandTitle(
                                    siteName = gateTitle,
                                    serverUrl = vm.serverUrl(),
                                    logoUrl = session?.gate?.logoUrl,
                                    logoDarkUrl = session?.gate?.logoDarkUrl,
                                    bannerUrl = session?.gate?.bannerUrl,
                                    bannerDarkUrl = session?.gate?.bannerDarkUrl,
                                    logoMode = session?.gate?.logoMode ?: "with_name",
                                    surface = BrandSurface.COMPACT,
                                    maxHeight = 30.dp,
                                    maxWidth = 150.dp,
                                    textStyle = MaterialTheme.typography.titleLarge
                                )
                            } else {
                                Text(topTitle)
                            }
                            StaffTopBarSubtitle(
                                subScreen = subScreen,
                                gateTitle = gateTitle,
                                hasEdits = hasEdits,
                                liveStateFlow = vm.liveState
                            )
                        }
                    },
                    navigationIcon = {
                        if (subScreen != null) {
                            IconButton(onClick = { goBack() }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                            }
                        }
                    },
                    actions = {
                        if (subScreen == null) {
                            when (tab) {
                                StaffTab.RESIDENTS, StaffTab.VENDORS -> {
                                    val isVendor = tab == StaffTab.VENDORS
                                    IconButton(
                                        enabled = rowsForTab.isNotEmpty(),
                                        onClick = {
                                            val kindName = if (isVendor) "vendors" else "residents"
                                            scope.launch {
                                                PdfShareHelper.shareDirectoryCsv(
                                                    context = context,
                                                    filename = "$kindName-$gatePhone.csv",
                                                    rows = rowsForTab,
                                                    isVendor = isVendor,
                                                    isSeries1812 = state.isSeries1812,
                                                    subject = if (isVendor) "Vendors Export" else "Residents Export"
                                                ).onFailure { err ->
                                                    snackbar.showSnackbar(err.message ?: "CSV export failed")
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Rounded.Download,
                                            contentDescription = if (isVendor) {
                                                "Export vendors CSV"
                                            } else {
                                                "Export residents CSV"
                                            }
                                        )
                                    }
                                }

                                StaffTab.TRANSACTIONS -> {
                                    IconButton(onClick = { showActivityExportDialog = true }) {
                                        Icon(
                                            Icons.Rounded.Download,
                                            contentDescription = "Export CSV or download cameras"
                                        )
                                    }
                                }

                                StaffTab.MORE -> {
                                    if (cameraChannels.isNotEmpty()) {
                                        IconButton(onClick = { showLiveCameraDialog = true }) {
                                            Icon(Icons.Rounded.Videocam, contentDescription = "Live camera view")
                                        }
                                    }
                                }
                            }
                            if (hasOwnPortalUnit && onOpenResidentPortal != null) {
                                IconButton(onClick = { navigateGuarded { onOpenResidentPortal() } }) {
                                    Icon(Icons.Rounded.SwapHoriz, contentDescription = "Switch to resident portal")
                                }
                            }
                            IconButton(onClick = { vm.loadAll(initial = false) }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                            }
                        } else if (hasOwnPortalUnit && onOpenResidentPortal != null) {
                            IconButton(onClick = { navigateGuarded { onOpenResidentPortal() } }) {
                                Icon(Icons.Rounded.SwapHoriz, contentDescription = "Switch to resident portal")
                            }
                        }
                    }
                )
            },
            floatingActionButton = {
                if (subScreen == null && canEdit && (tab == StaffTab.RESIDENTS || tab == StaffTab.VENDORS)) {
                    val label = if (tab == StaffTab.VENDORS) "Add vendor" else "Add resident"
                    ExtendedFloatingActionButton(
                        onClick = { showAddResident = true },
                        icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                        text = { Text(label) }
                    )
                }
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        staffNavItems.forEach { (target, label, icons) ->
                            val selected = when (target) {
                                null -> showGateSheet
                                StaffTab.MORE -> subScreen != null || tab == StaffTab.MORE
                                else -> subScreen == null && tab == target
                            }
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    if (target == null) {
                                        showGateSheet = true
                                        vm.refreshJob()
                                    } else {
                                        navigateTo(target)
                                    }
                                },
                                icon = {
                                    if (icons == null) {
                                        StaffGateTabIcon(
                                            selected = showGateSheet,
                                            unsavedDraft = unsavedDraft,
                                            hasEdits = hasEdits,
                                            liveStateFlow = vm.liveState
                                        )
                                    } else {
                                        Icon(if (selected) icons.first else icons.second, contentDescription = null)
                                    }
                                },
                                label = { Text(label) }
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
                        staffNavItems.forEach { (target, label, icons) ->
                            val selected = when (target) {
                                null -> showGateSheet
                                StaffTab.MORE -> subScreen != null || tab == StaffTab.MORE
                                else -> subScreen == null && tab == target
                            }
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    if (target == null) {
                                        showGateSheet = true
                                        vm.refreshJob()
                                    } else {
                                        navigateTo(target)
                                    }
                                },
                                icon = {
                                    if (icons == null) {
                                        StaffGateTabIcon(
                                            selected = showGateSheet,
                                            unsavedDraft = unsavedDraft,
                                            hasEdits = hasEdits,
                                            liveStateFlow = vm.liveState
                                        )
                                    } else {
                                        Icon(if (selected) icons.first else icons.second, contentDescription = null)
                                    }
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                    VerticalDivider()
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    val activeSub = subScreen
                    if (activeSub != null) {
                        val sub: MoreSubScreen = activeSub
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .imePadding(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 600.dp)
                                    .fillMaxSize()
                            ) {
                                when (sub) {
                                    MoreSubScreen.Insights -> InsightsScreen(
                                        gatePhone = gatePhone,
                                        api = container.api,
                                        serverUrl = vm.serverUrl(),
                                        okHttpClient = container.okHttpClient,
                                        mediaOkHttpClient = container.mediaOkHttpClient,
                                        hardwareVideoDecoding = hardwareVideoDecoding
                                    )

                                    MoreSubScreen.History -> HistoryScreen(
                                        gatePhone = gatePhone,
                                        api = container.api,
                                        readOnly = readOnly,
                                        isAdmin = isAdmin,
                                        onMessage = ::showMessage,
                                        onMutated = { vm.loadAll(initial = false) }
                                    )

                                    MoreSubScreen.Schedules -> SchedulesScreen(
                                        gatePhone = gatePhone,
                                        api = container.api,
                                        isAdmin = isAdmin,
                                        supportsServerInitiated = state.supportsServerInitiated,
                                        capabilities = sessionGate?.capabilities ?: state.capabilities,
                                        onMessage = ::showMessage
                                    )

                                    is MoreSubScreen.Board -> BoardSettingsScreen(
                                        gatePhone = gatePhone,
                                        api = container.api,
                                        initialSection = sub.section,
                                        readOnly = readOnly,
                                        relayLabels = state.prefs.relayLabels,
                                        tracker = state.prefs.tracker,
                                        prefs = state.prefs,
                                        systemFamily = sessionGate?.systemFamily ?: state.capabilities.systemFamily,
                                        capabilities = sessionGate?.capabilities ?: state.capabilities,
                                        gateEventRevision = state.gateEventRevision,
                                        onDraftChange = { draftActions = it },
                                        onMessage = ::showMessage,
                                        onSavedToWorkingCopy = { vm.loadAll(initial = false) },
                                        onReloadGate = { vm.loadAll(initial = false) }
                                    )

                                    MoreSubScreen.SystemSettings -> SystemSettingsScreen(
                                        gatePhone = gatePhone,
                                        api = container.api,
                                        cameraTestApi = container.cameraTestApi,
                                        isAdmin = isAdmin,
                                        meUsername = session?.user.orEmpty(),
                                        isServerAdmin = session?.isServerAdmin == true,
                                        siteName = gateTitle,
                                        serverUrl = vm.serverUrl(),
                                        initialBranding = GateBrandingState(
                                            logoUrl = session?.gate?.logoUrl,
                                            logoDarkUrl = session?.gate?.logoDarkUrl,
                                            bannerUrl = session?.gate?.bannerUrl,
                                            bannerDarkUrl = session?.gate?.bannerDarkUrl,
                                            logoMode = session?.gate?.logoMode ?: "with_name",
                                            logoSlug = session?.gate?.logoSlug
                                        ),
                                        initialCustomDomain = session?.gate?.customDomain,
                                        initialHubOrigin = session?.hubOrigin,
                                        initialVerifiedGateCount = session?.verifiedGateCount ?: 0,
                                        onGateBrandingChanged = onGateBrandingChanged,
                                        onMessage = ::showMessage,
                                        onGateLoginCheckStarted = {
                                            vm.clearJobActionError()
                                            vm.refreshJob()
                                            showJobDialog = true
                                        },
                                        onGateConnTypeChanged = { connType, capabilities, boardRevision ->
                                            vm.setGateCapabilities(
                                                connType = connType,
                                                capabilities = capabilities,
                                                boardRevision = boardRevision
                                            )
                                            vm.loadAll(initial = false)
                                            onGateConnTypeChanged(connType, capabilities, boardRevision)
                                        },
                                        transports = session?.transports,
                                        openableRelays = sessionGate?.openableRelays ?: state.openableRelays,
                                        boardModels = session?.boardModels.orEmpty(),
                                        boardRevisions = session?.boardRevisions.orEmpty(),
                                        capabilities = state.capabilities,
                                        initialConnType = state.connType,
                                        initialBoardRevision = state.boardRevision,
                                        gateEventRevision = state.gateEventRevision,
                                        onDeletedGate = onSwitchGate,
                                        onReloadGate = {
                                            vm.loadAll(initial = false)
                                            onRefreshGateSession()
                                        }
                                    )

                                    MoreSubScreen.Account -> AccountSettingsScreen(
                                        api = container.api,
                                        themeMode = themeMode,
                                        onSelectTheme = onSelectTheme,
                                        session = session,
                                        passkeyAuthenticator = container.passkeyAuthenticator,
                                        sessionStorage = container.sessionStorage,
                                        socialLinkEvents = container.socialLinkEvents,
                                        onMessage = ::showMessage,
                                        onSignOut = onSignOut,
                                        onAccountDeleted = onAccountDeleted
                                    )
                                }
                            }
                        }
                    } else if (state.loading && state.residentsReply == null && state.transactions.isEmpty()) {
                        FullScreenLoading(
                            label = "Loading gate data…",
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        PullToRefreshBox(
                            isRefreshing = state.refreshing,
                            onRefresh = { vm.loadAll(initial = false) },
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.TopCenter
                            ) {
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = 600.dp)
                                        .fillMaxSize()
                                ) {
                                    if (state.partialLoad.isPartial) {
                                        PartialLoadBanner(
                                            state = state.partialLoad,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                            onRetry = { vm.loadAll(initial = false) }
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                    ) {
                                        when (tab) {
                                            StaffTab.RESIDENTS, StaffTab.VENDORS -> DirectoryTab(
                                                state = state,
                                                isVendor = tab == StaffTab.VENDORS,
                                                canEdit = canEdit,
                                                editingTarget = editingResident,
                                                showAddSheet = showAddResident,
                                                preFilteredRows = rowsForTab,
                                                serverUrl = vm.serverUrl(),
                                                gatePhone = gatePhone,
                                                okHttpClient = container.mediaOkHttpClient,
                                                hardwareVideoDecoding = hardwareVideoDecoding,
                                                onRequestSnapshot = vm::requestSnapshot,
                                                onSuggestEntryCode = vm::suggestEntryCode,
                                                onRequestEdit = { editingResidentCode = it?.directoryCode },
                                                onDismissAdd = { showAddResident = false },
                                                onSaveDetailed = { input, onDone ->
                                                    vm.saveResident(
                                                        existing = input.existing,
                                                        isVendor = tab == StaffTab.VENDORS,
                                                        directoryCode = input.directoryCode,
                                                        name = input.name,
                                                        areaCode = input.areaCode,
                                                        phone = input.phone,
                                                        entryCode = input.entryCode,
                                                        note = input.note,
                                                        securityLevel = input.securityLevel,
                                                        floor = input.floor,
                                                        elevatorRef = input.elevatorRef,
                                                        hidden = input.hidden,
                                                        cards = input.cards,
                                                        portalEnabled = input.portalEnabled,
                                                        portalEmail = input.portalEmail,
                                                        deviceOnly = input.deviceOnly,
                                                        devType = input.devType,
                                                        deviceNumber = input.deviceNumber,
                                                        timeZones = input.timeZones,
                                                        relayMode = input.relayMode,
                                                        onSaved = onDone
                                                    )
                                                },
                                                onBulkAction = vm::bulkResidents,
                                                onDelete = { code ->
                                                    if (editingResidentCode == code) editingResidentCode = null
                                                    vm.deleteResident(code)
                                                },
                                                onShareWelcomePdf = { row ->
                                                    scope.launch {
                                                        vm.downloadWelcomePdf(row)
                                                            .onSuccess { (filename, bytes) ->
                                                                PdfShareHelper.sharePdfBytes(context, filename, bytes)
                                                                    .onFailure {
                                                                        snackbar.showSnackbar(
                                                                            it.message ?: "Share failed"
                                                                        )
                                                                    }
                                                            }
                                                            .onFailure {
                                                                snackbar.showSnackbar(it.message ?: "PDF failed")
                                                            }
                                                    }
                                                },
                                                onDecideConflict = vm::decideConflict
                                            )

                                            StaffTab.TRANSACTIONS -> TransactionsTab(
                                                state = state,
                                                serverUrl = vm.serverUrl(),
                                                gatePhone = gatePhone,
                                                okHttpClient = container.mediaOkHttpClient,
                                                hardwareVideoDecoding = hardwareVideoDecoding,
                                                onLoadOlder = vm::loadOlderTransactions,
                                                onRequestSnapshot = vm::requestSnapshot,
                                                onStopSnapshots = vm::stopSnapshots
                                            )

                                            StaffTab.MORE -> {
                                                StaffMoreTab(
                                                    session = session,
                                                    liveRelaysAvailable = state.supportsLiveRelays,
                                                    isSeries1812 = state.isSeries1812,
                                                    connType = state.connType,
                                                    capabilities = state.capabilities,
                                                    boardRevision = state.boardRevision,
                                                    onNavigate = { target -> navigateTo(StaffTab.MORE, target) },
                                                    onOpenLiveRelays = openLiveRelays,
                                                    onSwitchGate = onSwitchGate,
                                                    onOpenResidentPortal = if (hasOwnPortalUnit) {
                                                        onOpenResidentPortal
                                                    } else {
                                                        null
                                                    }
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
    }
}

@Composable
private fun StaffMoreTab(
    session: SessionResponse?,
    liveRelaysAvailable: Boolean,
    isSeries1812: Boolean,
    connType: String,
    capabilities: GateCapabilities,
    boardRevision: String?,
    onNavigate: (MoreSubScreen) -> Unit,
    onOpenLiveRelays: () -> Unit,
    onSwitchGate: () -> Unit,
    onOpenResidentPortal: (() -> Unit)?
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        MoreSection(
            title = "Management & Monitoring",
            trailing = {
                val role = session?.gate?.role.orEmpty().replaceFirstChar(Char::uppercase)
                if (role.isNotBlank()) StatusPill(text = role, tone = PillTone.PRIMARY)
            }
        ) {
            MoreListItem("Insights", "Dormant credentials, unknown cards & traffic", Icons.Rounded.Analytics) {
                onNavigate(MoreSubScreen.Insights)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MoreListItem("History", "Events, Revert, pull archive & login audit", Icons.Rounded.History) {
                onNavigate(MoreSubScreen.History)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MoreListItem("Schedules", "Automatic pulls, clips & sends", Icons.Rounded.Schedule) {
                onNavigate(MoreSubScreen.Schedules)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MoreListItem(
                "Board Settings",
                if (isSeries1812) {
                    "Relays, Time zones, Holidays, Dialing, Network & Email"
                } else {
                    "Relays, Facility codes, Holidays, Security Levels, Hold open, Display, Device Assoc."
                },
                Icons.Rounded.Tune
            ) {
                onNavigate(MoreSubScreen.Board(BoardSection.RELAYS))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MoreListItem(
                "System Settings",
                "Branding, DKS login, Users, Portal, API keys, Webhooks",
                Icons.Rounded.Settings
            ) {
                onNavigate(MoreSubScreen.SystemSettings)
            }
        }

        MoreSection(title = "Gate & Account") {
            MoreListItem(
                "Live Relays",
                if (liveRelaysAvailable) {
                    "Hold open, timed release & status"
                } else {
                    GateConnTypes.liveRelaysUnavailableMessage(connType, capabilities, boardRevision)
                },
                Icons.Rounded.LockOpen,
                onOpenLiveRelays
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MoreListItem("Switch Gate", "Return to all gates", Icons.Rounded.SwapHoriz, onSwitchGate)
            if (onOpenResidentPortal != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                MoreListItem(
                    "Resident Portal",
                    "Switch to your unit's resident view",
                    Icons.Rounded.Fence,
                    onOpenResidentPortal
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            MoreListItem("User Settings", session?.user.orEmpty(), Icons.Rounded.Person) {
                onNavigate(MoreSubScreen.Account)
            }
        }
    }
}

@Composable
private fun MoreSection(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (trailing != null) {
                trailing()
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun MoreListItem(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StaffTopBarSubtitle(
    subScreen: MoreSubScreen?,
    gateTitle: String,
    hasEdits: Boolean,
    liveStateFlow: StateFlow<StaffLiveState>
) {
    val live by liveStateFlow.collectAsStateWithLifecycle()
    val running = live.job?.state == "running"
    val sub = when {
        subScreen != null -> gateTitle
        running -> "Connection running…"
        hasEdits -> "Unsent working-copy changes"
        else -> "Matches gate"
    }
    Text(
        text = sub,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun StaffGateTabIcon(
    selected: Boolean,
    unsavedDraft: Int,
    hasEdits: Boolean,
    liveStateFlow: StateFlow<StaffLiveState>
) {
    val live by liveStateFlow.collectAsStateWithLifecycle()
    val running = live.job?.state == "running"
    BadgedBox(
        badge = {
            when {
                unsavedDraft > 0 -> Badge { Text("$unsavedDraft") }
                running || hasEdits -> Badge()
            }
        }
    ) {
        Icon(if (selected) Icons.Rounded.Fence else Icons.Outlined.Fence, contentDescription = null)
    }
}

@Composable
private fun StaffJobProgressHost(
    liveStateFlow: StateFlow<StaffLiveState>,
    isAdmin: Boolean,
    onRefresh: () -> Unit,
    onPullResidents: () -> Unit,
    onRequestOverwrite: ((Long, Boolean) -> Unit)?,
    onRetrySend: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val live by liveStateFlow.collectAsStateWithLifecycle()
    val job = live.job ?: return
    JobProgressDialog(
        job = job,
        conflictGeneration = live.jobConflictGeneration,
        isAdmin = isAdmin,
        actionBusy = live.jobActionBusy,
        awaitingReplacement = live.jobAwaitingReplacement,
        actionError = live.jobActionError,
        onRefresh = onRefresh,
        onPullResidents = onPullResidents,
        onRequestOverwrite = onRequestOverwrite,
        onRetrySend = onRetrySend,
        onDismiss = onDismiss
    )
}

@Composable
private fun StaffGateSheetHost(
    state: StaffGateUiState,
    liveStateFlow: StateFlow<StaffLiveState>,
    isAdmin: Boolean,
    readOnly: Boolean,
    draftActions: SettingsDraftActions?,
    onPreviewSend: () -> Unit,
    onResetWorkingCopy: () -> Unit,
    onPull: (String) -> Unit,
    onOpenLiveRelays: () -> Unit,
    onShowProgress: () -> Unit,
    onClose: () -> Unit
) {
    val live by liveStateFlow.collectAsStateWithLifecycle()
    val mergedState = remember(state, live.job) { state.copy(job = live.job) }
    GateControlSheetContent(
        state = mergedState,
        isAdmin = isAdmin,
        readOnly = readOnly,
        draftActions = draftActions,
        onPreviewSend = onPreviewSend,
        onResetWorkingCopy = onResetWorkingCopy,
        onPull = onPull,
        onOpenLiveRelays = onOpenLiveRelays,
        onShowProgress = onShowProgress,
        onClose = onClose
    )
}

@Composable
private fun StaffLiveRelaysSheetHost(
    state: StaffGateUiState,
    liveStateFlow: StateFlow<StaffLiveState>,
    isAdmin: Boolean,
    onRefresh: () -> Unit,
    onToggleRelay: (relay: Int, holdOpen: Boolean, holdMinutes: Int) -> Unit,
    onCancelTimer: (relay: Int) -> Unit,
    onRenameRelay: (relay: Int, newName: String) -> Unit,
    onPrepareRelayRename: (relay: Int) -> Unit = {},
    onClearRelayRename: () -> Unit = {},
    onClose: () -> Unit
) {
    val live by liveStateFlow.collectAsStateWithLifecycle()
    val mergedState = remember(state, live) {
        state.copy(
            relays = live.relays,
            relayTimers = live.relayTimers,
            relaysCheckedAt = live.relaysCheckedAt,
            relaysBusy = live.relaysBusy
        )
    }
    LiveRelaysSheetContent(
        state = mergedState,
        isAdmin = isAdmin,
        onRefresh = onRefresh,
        onToggleRelay = onToggleRelay,
        onCancelTimer = onCancelTimer,
        onRenameRelay = onRenameRelay,
        onPrepareRelayRename = onPrepareRelayRename,
        onClearRelayRename = onClearRelayRename,
        onClose = onClose
    )
}
