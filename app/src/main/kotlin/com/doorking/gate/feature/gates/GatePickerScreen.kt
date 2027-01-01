package com.doorking.gate.feature.gates

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Fence
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.doorking.gate.AppContainer
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BoardModelOptionDto
import com.doorking.gate.core.network.DkCloudDiscoverSystemDto
import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConfigDto
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.JobDto
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.network.TransportsInfo
import com.doorking.gate.core.network.defaultNetPortFor
import com.doorking.gate.core.ui.components.BoardProfileFields
import com.doorking.gate.core.ui.components.BrandSurface
import com.doorking.gate.core.ui.components.BubbleCard
import com.doorking.gate.core.ui.components.ConnTypeDropdown
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.components.FullScreenLoading
import com.doorking.gate.core.ui.components.GateBrandTitle
import com.doorking.gate.core.ui.components.HiddenStaffGatesBanner
import com.doorking.gate.core.ui.components.PasswordOutlinedField
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.SectionCard
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.rememberExpandedModalSheetState
import com.doorking.gate.core.ui.components.resolveBrandAsset
import com.doorking.gate.core.ui.components.resolveBrandingImageUrl
import com.doorking.gate.core.ui.isAsciiDigit
import com.doorking.gate.feature.admin.bridge.formatClaimCodeInput
import com.doorking.gate.feature.admin.formatBoardSummary
import com.doorking.gate.feature.auth.isValidExternalBrowserUrl
import com.doorking.gate.feature.auth.launchPinnedCustomTab
import com.doorking.gate.feature.auth.resolvePrivacyPolicyUrl
import kotlinx.coroutines.launch

private val MEMORY_SIZE_OPTIONS = listOf("1000", "2000", "3000")
private val AREA_CODE_OPTIONS = listOf("10 Area Codes", "255 Area Codes")
private val YES_NO_OPTIONS = listOf("N", "Y")
private val SYSTEM_FAMILY_OPTIONS = listOf(
    GateSystemFamilies.SERIES30,
    GateSystemFamilies.SERIES4E,
    GateSystemFamilies.SERIES1812
)

private fun areaCodeModeForOption(option: String): Int? = when (option) {
    "10 Area Codes" -> 10
    "255 Area Codes" -> 255
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GatePickerScreen(
    container: AppContainer,
    session: SessionResponse?,
    themeMode: ThemeMode,
    onCycleTheme: () -> Unit,
    onOpenAccountSettings: () -> Unit = {},
    onGateOpened: (GateInfoDto) -> Unit,
    onSignOut: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    val factory = remember(container) { GatePickerViewModel.factory(container) }
    val vm: GatePickerViewModel = viewModel(factory = factory)
    val state by vm.uiState.collectAsStateWithLifecycle()
    val addSecrets by vm.addSecrets.collectAsStateWithLifecycle()
    val showAddSheet = state.showAddSheet
    var privacyError by remember { mutableStateOf<String?>(null) }
    var confirmLeaveGate by remember { mutableStateOf<GateInfoDto?>(null) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    ReportDrawnWhen { !state.loading }

    LifecycleStartEffect(vm) {
        vm.setActive(true)
        onStopOrDispose {
            vm.setActive(false)
        }
    }

    val canAddGate = session?.isResidentOnly != true && session?.authClass != "social_resident"

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    confirmLeaveGate?.let { target ->
        AlertDialog(
            onDismissRequest = { if (state.leavingPhone == null) confirmLeaveGate = null },
            title = { Text("Leave ${target.siteName.ifBlank { target.phoneNumber }}?") },
            text = {
                Text(
                    "You will lose access to this gate until an administrator invites or shares it with you again. The last administrator cannot leave a gate."
                )
            },
            confirmButton = {
                Button(
                    enabled = state.leavingPhone == null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        confirmLeaveGate = null
                        vm.leaveGate(target.phoneNumber)
                    }
                ) {
                    Text("Leave gate")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = state.leavingPhone == null,
                    onClick = { confirmLeaveGate = null }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showAddSheet) {
        val sheetState = rememberExpandedModalSheetState()
        ModalBottomSheet(
            onDismissRequest = {
                if (!state.addBusy) {
                    vm.closeAddSheet()
                }
            },
            sheetState = sheetState
        ) {
            AddGateSheetContent(
                defaults = session?.defaults ?: GateConfigDto(
                    siteName = "Site",
                    memorySize = "3000",
                    areaCodes = "255 Area Codes",
                    interface1816 = "N"
                ),
                transports = session?.transports,
                boardModels = session?.boardModels.orEmpty(),
                boardRevisions = session?.boardRevisions.orEmpty(),
                capabilities = state.capabilities,
                capabilitiesLoaded = state.capabilitiesLoaded,
                capabilitiesError = state.capabilitiesError,
                resolvingFamily = state.resolvingFamily,
                dkCloudEnabled = state.dkCloudEnabled,
                dkCloudDiscovery = state.dkCloudDiscovery,
                masterCode = addSecrets.masterCode,
                dksPassword = addSecrets.dksPassword,
                bridgeClaimCode = addSecrets.bridgeClaimCode,
                busy = state.addBusy,
                error = state.addError,
                onMasterCodeChange = vm::updateAddMasterCode,
                onDksPasswordChange = vm::updateAddDksPassword,
                onBridgeClaimCodeChange = vm::updateAddBridgeClaimCode,
                onFetchCapabilities = { family, conn, model, revision, mem ->
                    vm.fetchCapabilities(family, conn, model, revision, mem)
                },
                onFamilyChanged = { nextFamily, currentConn, onResolved ->
                    vm.fetchCapabilitiesForFamilyChange(nextFamily, currentConn, session?.transports, onResolved)
                },
                onDkCloudEnabledChange = vm::setDkCloudEnabled,
                onDiscoverDkCloud = { user, pass, phone, master, fingerprint ->
                    vm.discoverDkCloudSystems(user, pass, phone, master, fingerprint)
                },
                onSelectDkCloudSystem = vm::selectDkCloudSystem,
                onSyncDkCloudInputs = vm::syncDkCloudInputs,
                onSubmit = { form ->
                    vm.startAddGate(form) { vm.closeAddSheet() }
                },
                onCancel = vm::closeAddSheet
            )
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Column {
                        Text("Your Gates")
                        val username = session?.user.orEmpty()
                        if (username.isNotBlank()) {
                            Text(
                                text = username,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenAccountSettings) {
                        Icon(
                            imageVector = Icons.Outlined.ManageAccounts,
                            contentDescription = "User Settings"
                        )
                    }
                    IconButton(onClick = onCycleTheme) {
                        Icon(
                            imageVector = Icons.Rounded.Brightness6,
                            contentDescription = "Theme: ${themeMode.name.lowercase()}"
                        )
                    }
                    IconButton(onClick = onSignOut) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "Sign out")
                    }
                }
            )
        },
        floatingActionButton = {
            if (canAddGate) {
                ExtendedFloatingActionButton(
                    onClick = {
                        vm.resetCapabilities()
                        vm.openAddSheet()
                    },
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text("Add gate") }
                )
            }
        }
    ) { padding ->
        if (state.loading) {
            FullScreenLoading(
                label = "Loading gates…",
                modifier = Modifier
                    .consumeWindowInsets(padding)
                    .padding(padding)
            )
            return@Scaffold
        }

        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = {
                vm.loadGates(initial = false)
            },
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(padding)
                .padding(padding)
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    modifier = Modifier
                        .widthIn(max = 600.dp)
                        .fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (session?.hasHiddenStaffGates == true) {
                        item(key = "hidden_staff_gates", contentType = "banner") {
                            HiddenStaffGatesBanner(onSignOut = onSignOut)
                        }
                    }
                    state.error?.let { err ->
                        item(key = "error", contentType = "error") {
                            ErrorBanner(err, onRetry = { vm.loadGates(initial = false) })
                        }
                    }
                    privacyError?.let { err ->
                        item(key = "privacyError", contentType = "error") { ErrorBanner(err) }
                    }
                    state.addError?.let { err ->
                        item(key = "addError", contentType = "error") { ErrorBanner(err) }
                    }
                    state.addJob?.let { addJob ->
                        item(key = "addJob", contentType = "add_job") {
                            AddGateProgressCard(
                                job = addJob,
                                onDismiss = vm::dismissAddJob
                            )
                        }
                    }
                    if (state.gates.isEmpty() && state.error == null) {
                        item(key = "empty", contentType = "empty") {
                            BubbleCard {
                                Text("No gates yet", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = if (canAddGate) {
                                        "Tap + to add a DoorKing gate using its phone number, master code, and DKS Cloud login."
                                    } else {
                                        "Ask your property manager to enable Resident Portal access for your unit."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        val serverUrl = container.sessionStorage.currentServerUrl()
                        items(items = state.gates, key = { it.phoneNumber }, contentType = { "gate_row" }) { gate ->
                            val canLeave = !gate.role.equals("resident", ignoreCase = true)
                            GateRowCard(
                                gate = gate,
                                serverUrl = serverUrl,
                                opening = state.openingPhone == gate.phoneNumber,
                                leaving = state.leavingPhone == gate.phoneNumber,
                                canLeave = canLeave,
                                enabled = state.openingPhone == null && state.leavingPhone == null,
                                onClick = { vm.openGate(gate, onGateOpened) },
                                onLongClick = if (canLeave) {
                                    {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        confirmLeaveGate = gate
                                    }
                                } else {
                                    null
                                },
                                onLeaveClick = { confirmLeaveGate = gate }
                            )
                        }
                    }
                    item(key = "privacy_footer", contentType = "footer") {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(
                                onClick = {
                                    privacyError = null
                                    val privacyUrl =
                                        resolvePrivacyPolicyUrl(container.sessionStorage.currentServerUrl())
                                    if (!isValidExternalBrowserUrl(privacyUrl)) {
                                        privacyError = "Privacy Policy requires an HTTPS server URL."
                                    } else {
                                        scope.launch {
                                            runCatchingNonFatal { launchPinnedCustomTab(context, privacyUrl) }
                                                .onFailure { err ->
                                                    privacyError =
                                                        err.message ?: "Could not open Privacy Policy"
                                                }
                                        }
                                    }
                                }
                            ) {
                                Text("Privacy Policy")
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
internal fun DkCloudEntrySystemSection(
    enabled: Boolean,
    canEnable: Boolean,
    canFind: Boolean,
    busy: Boolean,
    discovery: DkCloudDiscoveryState,
    selectedSystemId: String?,
    leavingSupportedNote: String?,
    onEnabledChange: (Boolean) -> Unit,
    onFind: () -> Unit,
    onSelectSystem: (String?) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("DK Cloud", style = MaterialTheme.typography.titleSmall)
                androidx.compose.material3.Switch(
                    checked = enabled,
                    onCheckedChange = onEnabledChange,
                    enabled = !busy && (enabled || canEnable)
                )
            }
            if (!leavingSupportedNote.isNullOrBlank()) {
                Text(
                    text = leavingSupportedNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            if (enabled) {
                if (canFind) {
                    OutlinedButton(
                        onClick = onFind,
                        enabled = !busy && !discovery.busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (discovery.busy) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Text("Find DK Cloud systems")
                        }
                    }
                }
                if (!discovery.error.isNullOrBlank()) {
                    ErrorBanner(discovery.error)
                }
                if (discovery.searched && discovery.systems.isEmpty()) {
                    Text(
                        "No matching DK Cloud entry systems found.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (discovery.systems.isNotEmpty()) {
                    var menuOpen by remember { mutableStateOf(false) }
                    val selected = discovery.systems.firstOrNull { it.id == selectedSystemId }
                    val display = selected?.let(::formatDkCloudSystemLabel)
                        ?: if (selectedSystemId.isNullOrBlank()) "Choose entry system" else "System $selectedSystemId"
                    ExposedDropdownMenuBox(
                        expanded = menuOpen,
                        onExpandedChange = { if (!busy) menuOpen = it }
                    ) {
                        TextField(
                            value = display,
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            label = { Text("Entry system") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuOpen) },
                            modifier = Modifier
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false }
                        ) {
                            discovery.systems.forEach { system ->
                                DropdownMenuItem(
                                    text = { Text(formatDkCloudSystemLabel(system)) },
                                    onClick = {
                                        onSelectSystem(system.id)
                                        menuOpen = false
                                    }
                                )
                            }
                        }
                    }
                } else if (!selectedSystemId.isNullOrBlank()) {
                    Text(
                        text = "Selected entry system: $selectedSystemId",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun formatDkCloudSystemLabel(system: DkCloudDiscoverSystemDto): String = buildString {
    append(system.name.ifBlank { system.id })
    if (system.systemPhone.isNotBlank()) {
        append(" · ")
        append(system.systemPhone)
    }
    if (system.matched) append(" (match)")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GateRowCard(
    gate: GateInfoDto,
    serverUrl: String,
    opening: Boolean,
    leaving: Boolean,
    canLeave: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onLeaveClick: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) menuExpanded = false
    }
    val displayName = gate.siteName.ifBlank { gate.phoneNumber }
    val rolePill = when (gate.role.lowercase()) {
        "admin" -> "Admin" to PillTone.PRIMARY
        "editor" -> "Editor" to PillTone.WARNING
        "resident" -> "Resident" to PillTone.SUCCESS
        else -> "Read only" to PillTone.NEUTRAL
    }
    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val resolvedBrand = remember(
        serverUrl,
        isDarkSurface,
        gate.logoUrl,
        gate.logoDarkUrl,
        gate.bannerUrl,
        gate.bannerDarkUrl,
        gate.logoMode
    ) {
        resolveBrandAsset(
            surface = BrandSurface.COMPACT,
            isDark = isDarkSurface,
            logoUrl = resolveBrandingImageUrl(serverUrl, gate.logoUrl),
            logoDarkUrl = resolveBrandingImageUrl(serverUrl, gate.logoDarkUrl),
            bannerUrl = resolveBrandingImageUrl(serverUrl, gate.bannerUrl),
            bannerDarkUrl = resolveBrandingImageUrl(serverUrl, gate.bannerDarkUrl),
            logoMode = gate.logoMode
        )
    }
    val hasBrandLogo = resolvedBrand.url != null
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            modifier = Modifier
                .weight(1f)
                .clip(MaterialTheme.shapes.medium)
                .semantics {
                    if (canLeave && enabled) {
                        customActions = listOf(
                            CustomAccessibilityAction("Leave gate") {
                                onLeaveClick()
                                true
                            }
                        )
                    }
                }
                .combinedClickable(
                    enabled = enabled,
                    onClick = onClick,
                    onLongClick = if (canLeave) onLongClick else null
                ),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!hasBrandLogo) {
                        Icon(
                            imageVector = Icons.Rounded.Fence,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(if (resolvedBrand.isBanner) 8.dp else 6.dp)
                    ) {
                        GateBrandTitle(
                            siteName = gate.siteName.ifBlank { gate.phoneNumber },
                            serverUrl = serverUrl,
                            logoUrl = gate.logoUrl,
                            logoDarkUrl = gate.logoDarkUrl,
                            bannerUrl = gate.bannerUrl,
                            bannerDarkUrl = gate.bannerDarkUrl,
                            logoMode = gate.logoMode,
                            surface = BrandSurface.COMPACT,
                            maxHeight = if (resolvedBrand.isBanner) 44.dp else 32.dp,
                            maxWidth = if (resolvedBrand.isBanner) 240.dp else 160.dp,
                            textStyle = MaterialTheme.typography.titleMedium
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(text = formatUsPhone(gate.phoneNumber), tone = PillTone.NEUTRAL)
                            StatusPill(text = rolePill.first, tone = rolePill.second)
                            if (GateSystemFamilies.isSeries1812(gate.systemFamily)) {
                                StatusPill(text = "1812", tone = PillTone.PRIMARY)
                            } else if (GateSystemFamilies.isSeries4e(gate.systemFamily)) {
                                StatusPill(
                                    text = GateSystemFamilies.shortLabelFor(gate.systemFamily),
                                    tone = PillTone.NEUTRAL
                                )
                            }
                            if (gate.connType != GateConnTypes.DEFAULT) {
                                StatusPill(text = GateConnTypes.labelFor(gate.connType), tone = PillTone.NEUTRAL)
                            }
                            if (gate.dkCloudEnabled) {
                                StatusPill(text = "DK Cloud", tone = PillTone.PRIMARY)
                            }
                        }
                        val boardSummary = formatBoardSummary(gate.boardInfo)
                        if (boardSummary != null) {
                            Text(
                                text = boardSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (opening) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Open gate",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        if (canLeave) {
            if (leaving) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Box {
                    IconButton(
                        enabled = enabled,
                        onClick = { menuExpanded = true }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "More options for $displayName",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            enabled = enabled,
                            text = { Text("Leave gate") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ExitToApp,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onLeaveClick()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddGateProgressCard(job: JobDto, onDismiss: () -> Unit) {
    val tone = when (job.state) {
        "running" -> PillTone.PRIMARY
        "done" -> PillTone.SUCCESS
        "failed" -> PillTone.ERROR
        else -> PillTone.NEUTRAL
    }
    SectionCard(
        title = "Adding gate ${job.phoneNumber.orEmpty()}",
        trailing = { StatusPill(text = job.state.uppercase(), tone = tone) }
    ) {
        val jobError = job.error
        if (!jobError.isNullOrBlank()) {
            ErrorBanner(jobError)
        }
        if (job.log.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small
            ) {
                Text(
                    text = job.log.takeLast(8).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        if (job.state != "running") {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Dismiss")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddGateSheetContent(
    defaults: GateConfigDto,
    transports: TransportsInfo?,
    boardModels: List<BoardModelOptionDto>,
    boardRevisions: List<String>,
    capabilities: GateCapabilities,
    capabilitiesLoaded: Boolean,
    capabilitiesError: String?,
    resolvingFamily: Boolean,
    dkCloudEnabled: Boolean,
    dkCloudDiscovery: DkCloudDiscoveryState,
    masterCode: String,
    dksPassword: String,
    bridgeClaimCode: String,
    busy: Boolean,
    error: String?,
    onMasterCodeChange: (String) -> Unit,
    onDksPasswordChange: (String) -> Unit,
    onBridgeClaimCodeChange: (String) -> Unit,
    onFetchCapabilities: (String, String?, String?, String?, String?) -> Unit,
    onFamilyChanged: (String, String, (String) -> Unit) -> Unit,
    onDkCloudEnabledChange: (Boolean) -> Unit,
    onDiscoverDkCloud: (String, String, String?, String?, String) -> Unit,
    onSelectDkCloudSystem: (String?) -> Unit,
    onSyncDkCloudInputs: (String) -> Unit,
    onSubmit: (AddGateForm) -> Unit,
    onCancel: () -> Unit
) {
    var phone by rememberSaveable { mutableStateOf("") }
    var dksUser by rememberSaveable { mutableStateOf("") }
    var dksPhone by rememberSaveable { mutableStateOf("") }
    var netHost by rememberSaveable { mutableStateOf("") }
    var netPort by rememberSaveable { mutableStateOf(GateConnTypes.DEFAULT_NET_PORT.toString()) }
    var serialDevice by rememberSaveable { mutableStateOf("") }
    var serialBaud by rememberSaveable { mutableIntStateOf(GateConnTypes.DEFAULT_SERIAL_BAUD) }
    var systemFamily by rememberSaveable { mutableStateOf(GateSystemFamilies.SERIES30) }
    var connType by rememberSaveable { mutableStateOf(GateConnTypes.DEFAULT) }
    var bridgeDevice by rememberSaveable { mutableStateOf("") }
    var bridgeName by rememberSaveable { mutableStateOf("") }
    var boardModel by rememberSaveable { mutableStateOf<String?>(null) }
    var boardRevision by rememberSaveable { mutableStateOf<String?>(null) }
    var memPlus by rememberSaveable { mutableStateOf<String?>(null) }
    var siteName by rememberSaveable { mutableStateOf(defaults.siteName) }
    var memorySize by rememberSaveable { mutableStateOf(defaults.memorySize.ifBlank { "3000" }) }
    var areaCodes by rememberSaveable { mutableStateOf(defaults.areaCodes.ifBlank { "255 Area Codes" }) }
    var antiPassBack by rememberSaveable { mutableStateOf(defaults.antiPassBack.ifBlank { "N" }) }
    var interface1816 by rememberSaveable { mutableStateOf(defaults.interface1816.ifBlank { "N" }) }
    val dkCloudAllowed = transports?.cloudWebEnabled == true && capabilities.supportsDkCloud
    val dkCloudFingerprint = remember(connType, dksUser, dksPassword, phone, dksPhone, masterCode) {
        dkCloudDiscoveryFingerprint(connType, dksUser, dksPassword, dksPhone.ifBlank { phone }, masterCode)
    }
    LaunchedEffect(dkCloudFingerprint) {
        onSyncDkCloudInputs(dkCloudFingerprint)
    }
    LaunchedEffect(dkCloudAllowed) {
        if (!dkCloudAllowed && dkCloudEnabled) {
            onDkCloudEnabledChange(false)
        }
    }

    val availableModels = remember(boardModels, systemFamily) {
        boardModels
            .filter { GateSystemFamilies.normalize(it.systemFamily) == systemFamily }
            .map { it.model }
    }
    val areaCodeOptions = remember(capabilities.areaCodeModes) {
        AREA_CODE_OPTIONS.filter { opt -> areaCodeModeForOption(opt) in capabilities.areaCodeModes }
    }
    val allowedBauds = remember(capabilities.serialBauds) { capabilities.serialBauds }
    val connOptions = remember(transports, connType, capabilities.allowedConnTypes) {
        GateConnTypes.selectableOptions(
            transports = transports,
            current = connType,
            allowedConnTypes = capabilities.allowedConnTypes
        )
    }

    LaunchedEffect(Unit) {
        onFetchCapabilities(systemFamily, connType, boardModel, boardRevision, memPlus)
    }

    LaunchedEffect(capabilities) {
        if (areaCodeOptions.isNotEmpty() && areaCodes !in areaCodeOptions) {
            areaCodes = areaCodeOptions.first()
        }
        if (serialBaud !in allowedBauds) {
            serialBaud = allowedBauds.maxOrNull() ?: 0
        }
    }

    val form = AddGateForm(
        systemFamily = systemFamily,
        connType = connType,
        phoneNumber = phone,
        masterCode = masterCode,
        dksUser = dksUser,
        dksPassword = dksPassword,
        dksPhone = dksPhone,
        netHost = netHost,
        netPort = netPort,
        serialDevice = serialDevice,
        serialBaud = serialBaud,
        bridgeDevice = bridgeDevice,
        bridgeClaimCode = bridgeClaimCode,
        bridgeName = bridgeName,
        boardModel = boardModel,
        boardRevision = if (boardModel == null) null else boardRevision,
        memPlus = memPlus,
        dkCloudEnabled = dkCloudAllowed && dkCloudEnabled,
        dkCloudEntrySystemId = if (dkCloudAllowed && dkCloudEnabled) dkCloudDiscovery.selectedSystemId else null,
        gateConfig = GateConfigDto(
            siteName = siteName.trim(),
            memorySize = memorySize,
            areaCodes = areaCodes,
            antiPassBack = antiPassBack,
            interface1816 = interface1816
        )
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Add a gate", style = MaterialTheme.typography.titleLarge)
        Text(
            text = if (form.isDirect) {
                "Connects directly from this server and runs an initial residents pull before saving the gate."
            } else {
                "Connects via DKS Cloud and runs an initial residents pull before saving the gate."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (error != null) ErrorBanner(error)
        if (capabilitiesError != null) ErrorBanner(capabilitiesError)

        val familyLabels = remember { SYSTEM_FAMILY_OPTIONS.map { GateSystemFamilies.labelFor(it) } }
        CompactDropdown(
            label = "System family",
            value = GateSystemFamilies.labelFor(systemFamily),
            options = familyLabels,
            onSelect = { selectedLabel ->
                val nextFamily = SYSTEM_FAMILY_OPTIONS.firstOrNull { GateSystemFamilies.labelFor(it) == selectedLabel }
                    ?: GateSystemFamilies.SERIES30
                if (nextFamily != systemFamily) {
                    val prevDefaultPort = defaultNetPortFor(systemFamily).toString()
                    val nextDefaultPort = defaultNetPortFor(nextFamily).toString()
                    val prevConn = connType
                    systemFamily = nextFamily
                    if (netPort.isBlank() || netPort.trim() == prevDefaultPort) {
                        netPort = nextDefaultPort
                    }
                    boardModel = null
                    boardRevision = null
                    memPlus = null
                    onFamilyChanged(nextFamily, prevConn) { resolvedConn ->
                        connType = resolvedConn
                    }
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )

        ConnTypeDropdown(
            value = connType,
            onSelect = { nextConn ->
                if (nextConn == GateConnTypes.NETWORK_TCP && netPort.isBlank()) {
                    netPort = defaultNetPortFor(systemFamily).toString()
                }
                connType = nextConn
                onFetchCapabilities(systemFamily, nextConn, boardModel, boardRevision, memPlus)
            },
            enabled = !busy && !resolvingFamily,
            options = connOptions,
            modifier = Modifier.fillMaxWidth()
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(
                value = phone,
                onValueChange = { phone = it },
                label = { Text(if (form.phoneRequired) "Gate phone" else "Gate phone (optional)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.weight(1.4f)
            )
            PasswordOutlinedField(
                value = masterCode,
                onValueChange = onMasterCodeChange,
                label = "Master code",
                digitsOnly = true,
                maxLength = 4,
                showVisibilityToggle = false,
                modifier = Modifier.weight(1f)
            )
        }

        when (connType) {
            GateConnTypes.NETWORK_TCP -> NetworkTargetFields(
                host = netHost,
                onHostChange = { netHost = it },
                port = netPort,
                onPortChange = { netPort = it },
                allowedPorts = transports?.allowedPorts.orEmpty(),
                enabled = !busy
            )

            GateConnTypes.RS232 -> SerialTargetFields(
                device = serialDevice,
                onDeviceChange = { serialDevice = it },
                baud = serialBaud,
                onBaudChange = { serialBaud = it },
                bauds = allowedBauds,
                enabled = !busy && !resolvingFamily
            )

            GateConnTypes.SERIAL_BRIDGE -> {
                Text(
                    text = "Enter the device ID and claim code shown on the bridge (its Local Setup page or " +
                        "serial console). The bridge is claimed and assigned to this gate when it is created.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextField(
                    value = bridgeDevice,
                    onValueChange = { bridgeDevice = it },
                    label = { Text("Bridge device ID") },
                    supportingText = { Text("16 characters, e.g. 0123456789abcdef") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                TextField(
                    value = bridgeClaimCode,
                    onValueChange = { onBridgeClaimCodeChange(formatClaimCodeInput(it)) },
                    label = { Text("Claim code") },
                    placeholder = { Text("XXXX-XXXX") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                TextField(
                    value = bridgeName,
                    onValueChange = { bridgeName = it.take(64) },
                    label = { Text("Bridge name (optional)") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            else -> {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextField(
                        value = dksUser,
                        onValueChange = { dksUser = it },
                        label = { Text("DKS user") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            autoCorrectEnabled = false
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    PasswordOutlinedField(
                        value = dksPassword,
                        onValueChange = onDksPasswordChange,
                        label = "DKS password",
                        modifier = Modifier.weight(1f)
                    )
                }
                DksSystemPhoneField(
                    value = dksPhone,
                    onValueChange = { dksPhone = it },
                    enabled = !busy
                )
                if (dkCloudAllowed) {
                    DkCloudEntrySystemSection(
                        enabled = dkCloudEnabled,
                        canEnable = true,
                        canFind = true,
                        busy = busy,
                        discovery = dkCloudDiscovery,
                        selectedSystemId = dkCloudDiscovery.selectedSystemId,
                        leavingSupportedNote = null,
                        onEnabledChange = onDkCloudEnabledChange,
                        onFind = {
                            onDiscoverDkCloud(
                                dksUser,
                                dksPassword,
                                dksPhone.ifBlank { phone },
                                masterCode,
                                dkCloudFingerprint
                            )
                        },
                        onSelectSystem = onSelectDkCloudSystem
                    )
                }
            }
        }

        TextField(
            value = siteName,
            onValueChange = { siteName = it },
            label = { Text("Site name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        BoardProfileFields(
            boardModel = boardModel,
            boardRevision = boardRevision,
            memPlus = memPlus,
            availableBoardModels = availableModels,
            boardRevisions = boardRevisions,
            supportsMemPlus = capabilities.supportsMemPlus,
            enabled = !busy && !resolvingFamily,
            onBoardModelChange = { nextModel ->
                val nextRev = if (nextModel == null) null else boardRevision
                boardModel = nextModel
                boardRevision = nextRev
                onFetchCapabilities(systemFamily, connType, nextModel, nextRev, memPlus)
            },
            onBoardRevisionChange = { nextRev ->
                boardRevision = nextRev
                onFetchCapabilities(systemFamily, connType, boardModel, nextRev, memPlus)
            },
            onMemPlusChange = { nextMem ->
                memPlus = nextMem
                onFetchCapabilities(systemFamily, connType, boardModel, boardRevision, nextMem)
            }
        )

        if (!form.isSeries1812) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactDropdown(
                    label = "Memory",
                    value = memorySize,
                    options = MEMORY_SIZE_OPTIONS,
                    onSelect = { memorySize = it },
                    modifier = Modifier.weight(1f)
                )
                if (areaCodeOptions.isNotEmpty()) {
                    CompactDropdown(
                        label = "Area codes",
                        value = areaCodes,
                        options = areaCodeOptions,
                        onSelect = { areaCodes = it },
                        enabled = !busy && !resolvingFamily && areaCodeOptions.size > 1,
                        modifier = Modifier.weight(1.2f)
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (capabilities.supportsApb) {
                    CompactDropdown(
                        label = "Anti-passback",
                        value = antiPassBack,
                        options = YES_NO_OPTIONS,
                        onSelect = { antiPassBack = it },
                        enabled = !busy && !resolvingFamily,
                        modifier = Modifier.weight(1f)
                    )
                }
                CompactDropdown(
                    label = "Interface 1816/1820",
                    value = interface1816,
                    options = YES_NO_OPTIONS,
                    onSelect = { interface1816 = it },
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                Text("Cancel")
            }
            Button(
                enabled = !busy && !resolvingFamily &&
                    form.validationError(capabilities.takeIf { capabilitiesLoaded }) == null,
                modifier = Modifier.weight(1.4f),
                onClick = { onSubmit(form) }
            ) {
                Text(
                    when {
                        busy -> "Starting…"
                        resolvingFamily -> "Loading…"
                        else -> "Add & Pull"
                    }
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Host/IP and port for a `network_tcp` gate. */
@Composable
internal fun NetworkTargetFields(
    host: String,
    onHostChange: (String) -> Unit,
    port: String,
    onPortChange: (String) -> Unit,
    allowedPorts: List<Int>,
    enabled: Boolean
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TextField(
            value = host,
            onValueChange = onHostChange,
            label = { Text("Host / IP") },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.weight(1.6f)
        )
        TextField(
            value = port,
            onValueChange = { next -> onPortChange(next.filter(Char::isAsciiDigit).take(5)) },
            label = { Text("Port") },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            supportingText = if (allowedPorts.isNotEmpty()) {
                { Text("Allowed: ${allowedPorts.joinToString(", ")}") }
            } else {
                null
            },
            modifier = Modifier.weight(1f)
        )
    }
}

/** Serial baud rate dropdown with an advisory note when a stored baud is outside the active profile. */
@Composable
internal fun SerialBaudDropdown(
    baud: Int,
    bauds: List<Int>,
    onBaudChange: (Int) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CompactDropdown(
            label = "Baud rate",
            value = when {
                baud in bauds -> baud.toString()
                baud > 0 -> "$baud (out of profile)"
                else -> ""
            },
            options = bauds.map(Int::toString),
            onSelect = { selected -> selected.toIntOrNull()?.let(onBaudChange) },
            enabled = enabled && bauds.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        )
        if (baud > 0 && bauds.isNotEmpty() && baud !in bauds) {
            Text(
                text = "Stored baud rate $baud is outside this board profile (${bauds.joinToString(" / ")}). " +
                    "Choose one to save.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Serial device and baud rate for an `rs232` gate. */
@Composable
internal fun SerialTargetFields(
    device: String,
    onDeviceChange: (String) -> Unit,
    baud: Int,
    onBaudChange: (Int) -> Unit,
    enabled: Boolean,
    bauds: List<Int> = emptyList()
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TextField(
            value = device,
            onValueChange = onDeviceChange,
            label = { Text("Serial device") },
            placeholder = { Text("/dev/ttyUSB0") },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.weight(1.6f)
        )
        SerialBaudDropdown(
            baud = baud,
            bauds = bauds,
            onBaudChange = onBaudChange,
            enabled = enabled,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Optional DKS System Phone for two panels sharing one DKS Cloud System ID. */
@Composable
internal fun DksSystemPhoneField(value: String, onValueChange: (String) -> Unit, enabled: Boolean) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text("DKS System Phone (optional)") },
        supportingText = { Text("For two panels sharing one DKS System ID. Leave blank to use the gate phone.") },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth()
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompactDropdown(
    label: String,
    value: String,
    options: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = !expanded },
        modifier = modifier
    ) {
        TextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

fun formatUsPhone(raw: String): String {
    val digits = raw.filter(Char::isAsciiDigit)
    return if (digits.length == 10) {
        "(${digits.substring(0, 3)}) ${digits.substring(3, 6)}-${digits.substring(6)}"
    } else {
        raw
    }
}
