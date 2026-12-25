package com.doorking.gate

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawn
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fence
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.os.trace
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.doorking.gate.core.auth.BiometricKeyManager
import com.doorking.gate.core.auth.BiometricUnlockManager
import com.doorking.gate.core.auth.ThemeMode
import com.doorking.gate.core.auth.shouldRequireBiometricUnlock
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.AuthEvent
import com.doorking.gate.core.network.GateInfoDto
import com.doorking.gate.core.network.LogoutRequest
import com.doorking.gate.core.network.PendingPasskeyApprovalDto
import com.doorking.gate.core.network.RespondPasskeyApprovalRequest
import com.doorking.gate.core.network.normalizeConsoleAuthCode
import com.doorking.gate.core.network.parseApiError
import com.doorking.gate.core.push.DoorkingFirebaseMessagingService
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.ui.components.ErrorBanner
import com.doorking.gate.core.ui.theme.DoorkingTheme
import com.doorking.gate.core.update.PlayInAppUpdateController
import com.doorking.gate.feature.admin.bridge.BridgeConsoleApproveDialog
import com.doorking.gate.navigation.DoorkingNavRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    private val inAppUpdateLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { /* Play InstallStateUpdatedListener tracks download & install progress */ }

    private var playUpdateController: PlayInAppUpdateController? = null
    private val resumeTick = MutableStateFlow(0)
    private var checkedUpdateInOnStart: Boolean = false
    private var lastApprovalFetchMs: Long = 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        trace("Doorking:MainActivity.onCreate") {
            val app = application as DoorkingApp
            val startupCrash = app.startupCrash
            if (startupCrash != null) {
                CrashStore.showInlineCrashView(this, startupCrash) { recreate() }
                return@trace
            }

            handleSsoCallbackIntent(app, intent)

            try {
                enableEdgeToEdge()
                val container = app.container
                setContent {
                    val authState by container.sessionStorage.state.collectAsStateWithLifecycle()
                    var updateController by remember { mutableStateOf<PlayInAppUpdateController?>(null) }
                    val emptyUpdateReady = remember { MutableStateFlow(false) }
                    val updateReady by (updateController?.updateReadyToInstall ?: emptyUpdateReady)
                        .collectAsStateWithLifecycle()
                    var updateReadyDismissed by remember { mutableStateOf(false) }
                    val isUnlocked by app.biometricUnlocked.collectAsStateWithLifecycle()
                    val scope = rememberCoroutineScope()
                    val appSnackbarHostState = remember { SnackbarHostState() }
                    var pendingApprovals by remember { mutableStateOf<List<PendingPasskeyApprovalDto>>(emptyList()) }
                    var pendingConsoleApproveCode by remember { mutableStateOf<String?>(null) }
                    var consoleApproveGates by remember { mutableStateOf<List<GateInfoDto>>(emptyList()) }
                    var approvalToast by remember { mutableStateOf<String?>(null) }
                    var showCrashReportDialog by remember { mutableStateOf(false) }

                    // Check for unsent Crashlytics reports off the main thread and defer Play Core
                    // in-app update controller creation & Binder IPC until session state has loaded.
                    LaunchedEffect(Unit) {
                        val loaded = container.sessionStorage.awaitLoaded()
                        launch {
                            val firebaseAvailable = FirebaseHelper.isAvailable(this@MainActivity) && !BuildConfig.DEBUG
                            if (firebaseAvailable && !loaded.crashlyticsEnabled) {
                                val hasUnsent = FirebaseHelper.hasUnsentCrashlyticsReports(this@MainActivity)
                                if (hasUnsent && !isFinishing && !isDestroyed) {
                                    showCrashReportDialog = true
                                } else {
                                    withContext(Dispatchers.IO) { CrashStore.clear(this@MainActivity) }
                                }
                            } else {
                                withContext(Dispatchers.IO) { CrashStore.clear(this@MainActivity) }
                            }
                        }
                        val controller = playUpdateController
                            ?: PlayInAppUpdateController(this@MainActivity, inAppUpdateLauncher).also {
                                playUpdateController = it
                            }
                        updateController = controller
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            controller.onStart()
                            checkedUpdateInOnStart = true
                        }
                    }

                    val darkTheme = when (authState.themeMode) {
                        ThemeMode.SYSTEM -> isSystemInDarkTheme()
                        ThemeMode.LIGHT -> false
                        ThemeMode.DARK -> true
                    }
                    LaunchedEffect(darkTheme) {
                        enableEdgeToEdge(
                            statusBarStyle = SystemBarStyle.auto(
                                lightScrim = Color.TRANSPARENT,
                                darkScrim = Color.TRANSPARENT,
                                detectDarkMode = { darkTheme }
                            ),
                            navigationBarStyle = SystemBarStyle.auto(
                                lightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF),
                                darkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b),
                                detectDarkMode = { darkTheme }
                            )
                        )
                    }

                    // Only mark unlocked once DataStore has loaded; prevents cold-start race where initial
                    // empty StoredAuthState(loaded = false) would prematurely unlock before reading prefs.
                    val hasSession = !authState.sessionToken.isNullOrBlank()
                    LaunchedEffect(authState.loaded, hasSession, authState.biometricLockEnabled) {
                        if (authState.loaded && (!hasSession || !authState.biometricLockEnabled) &&
                            !app.biometricUnlocked.value
                        ) {
                            app.biometricUnlocked.value = true
                        }
                    }

                    val locked = shouldRequireBiometricUnlock(
                        loaded = authState.loaded,
                        hasSession = hasSession,
                        biometricLockEnabled = authState.biometricLockEnabled,
                        alreadyUnlocked = isUnlocked
                    )

                    suspend fun fetchPendingApprovals(prioritizeId: String? = null) {
                        val now = SystemClock.elapsedRealtime()
                        val minIntervalMs = if (prioritizeId.isNullOrBlank()) {
                            APPROVAL_FETCH_MIN_INTERVAL_MS
                        } else {
                            APPROVAL_PRIORITY_FETCH_MIN_INTERVAL_MS
                        }
                        if (lastApprovalFetchMs > 0L && now - lastApprovalFetchMs < minIntervalMs) {
                            return
                        }
                        lastApprovalFetchMs = now
                        val list = runCatchingNonFatal { container.api.getPendingPasskeyApprovals().requests }
                            .getOrNull() ?: return
                        pendingApprovals = if (!prioritizeId.isNullOrBlank()) {
                            val hit = list.firstOrNull { it.id == prioritizeId }
                            if (hit != null) listOf(hit) + list.filterNot { it.id == prioritizeId } else list
                        } else {
                            list
                        }
                    }

                    if (hasSession && !locked) {
                        LaunchedEffect(Unit) {
                            launch {
                                container.passkeyApprovalRequests.collect { reqId ->
                                    fetchPendingApprovals(prioritizeId = reqId)
                                    container.passkeyApprovalRequests.resetReplayCache()
                                }
                            }
                            launch {
                                container.consoleApproveLinks.collect { code ->
                                    container.consoleApproveLinks.resetReplayCache()
                                    val session = runCatchingNonFatal { container.api.getSession() }.getOrNull()
                                    if (session == null || !session.loggedIn || session.mustChangePassword ||
                                        session.isResidentOnly
                                    ) {
                                        if (session?.isResidentOnly == true) {
                                            approvalToast =
                                                "Console sign-in approval requires a staff or admin account."
                                        }
                                        return@collect
                                    }
                                    consoleApproveGates = runCatchingNonFatal {
                                        container.api.listGates().gates.filter {
                                            !it.role.equals("resident", ignoreCase = true)
                                        }
                                    }.getOrDefault(emptyList())
                                    pendingConsoleApproveCode = code
                                }
                            }
                            resumeTick.collect {
                                fetchPendingApprovals()
                            }
                        }
                    } else if (pendingApprovals.isNotEmpty() || pendingConsoleApproveCode != null) {
                        LaunchedEffect(hasSession, locked) {
                            pendingApprovals = emptyList()
                            pendingConsoleApproveCode = null
                        }
                    }

                    val currentApprovalToast = approvalToast
                    val activeUpdateController = updateController
                    if (authState.loaded && !locked) {
                        LaunchedEffect(currentApprovalToast) {
                            if (currentApprovalToast != null) {
                                try {
                                    appSnackbarHostState.showSnackbar(
                                        message = currentApprovalToast,
                                        duration = SnackbarDuration.Short
                                    )
                                } finally {
                                    if (approvalToast == currentApprovalToast) {
                                        approvalToast = null
                                    }
                                }
                            }
                        }
                    }

                    val showUpdateBanner =
                        updateReady && !updateReadyDismissed && authState.loaded && !locked &&
                            activeUpdateController != null

                    DoorkingTheme(darkTheme = darkTheme) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (showUpdateBanner) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .windowInsetsPadding(
                                                WindowInsets.safeDrawing.only(
                                                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                                                )
                                            )
                                            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Update downloaded — restart to install",
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = { activeUpdateController.completeUpdate() }) {
                                            Text("Restart")
                                        }
                                        IconButton(
                                            onClick = {
                                                updateReadyDismissed = true
                                                activeUpdateController.dismissReadyBanner()
                                            },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Dismiss update banner"
                                            )
                                        }
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .then(
                                        if (showUpdateBanner) {
                                            Modifier.consumeWindowInsets(WindowInsets.statusBars)
                                        } else {
                                            Modifier
                                        }
                                    )
                            ) {
                                if (!authState.loaded) {
                                    Surface(
                                        modifier = Modifier.fillMaxSize(),
                                        color = MaterialTheme.colorScheme.surface
                                    ) {}
                                } else if (locked) {
                                    BiometricLockOverlay(
                                        activity = this@MainActivity,
                                        onUnlocked = { app.biometricUnlocked.value = true },
                                        onSignOut = {
                                            scope.launch {
                                                runCatchingNonFatal {
                                                    FirebaseHelper.unregisterCurrentDevice(
                                                        this@MainActivity,
                                                        container.api,
                                                        container.sessionStorage
                                                    )
                                                }
                                                val bioKeyId = container.sessionStorage.state.value
                                                    .biometricKeyId?.takeIf { it.isNotBlank() }
                                                runCatchingNonFatal { container.api.signOut(LogoutRequest(bioKeyId)) }
                                                container.sessionStorage.clearSessionToken()
                                                container.authEvents.emit(AuthEvent.SessionExpired)
                                                app.biometricUnlocked.value = false
                                                app.backgroundedAtMs = 0L
                                            }
                                        }
                                    )
                                } else {
                                    DoorkingNavRoot(
                                        container = container,
                                        snackbarHostState = appSnackbarHostState
                                    )
                                    val activeApproval = pendingApprovals.firstOrNull()
                                    if (activeApproval != null && hasSession) {
                                        PasskeyApprovalDialog(
                                            activity = this@MainActivity,
                                            request = activeApproval,
                                            biometricKeyId = authState.biometricKeyId,
                                            onRespond = { body ->
                                                val res = container.api.respondPasskeyApproval(activeApproval.id, body)
                                                if (!res.isSuccessful) {
                                                    val msg = res.parseApiError("Request failed")
                                                    if (res.code() == 404 || res.code() == 410) {
                                                        pendingApprovals =
                                                            pendingApprovals.filterNot { it.id == activeApproval.id }
                                                    }
                                                    error(msg)
                                                }
                                                val tag = "passkey-approval-${activeApproval.id}"
                                                NotificationManagerCompat.from(
                                                    this@MainActivity
                                                ).cancel(tag, tag.hashCode())
                                                pendingApprovals =
                                                    pendingApprovals.filterNot { it.id == activeApproval.id }
                                                approvalToast = if (body.decision == "approve") {
                                                    "Passkey approval sent."
                                                } else {
                                                    "Passkey request denied."
                                                }
                                            },
                                            onDismissLocal = {
                                                pendingApprovals =
                                                    pendingApprovals.filterNot { it.id == activeApproval.id }
                                            }
                                        )
                                    }
                                    val consoleCode = pendingConsoleApproveCode
                                    if (consoleCode != null && hasSession) {
                                        BridgeConsoleApproveDialog(
                                            initialCode = consoleCode,
                                            codeFromLink = consoleCode.isNotBlank(),
                                            api = container.api,
                                            availableGates = consoleApproveGates,
                                            onDismiss = { pendingConsoleApproveCode = null },
                                            onMessage = { approvalToast = it }
                                        )
                                    }
                                    if (showCrashReportDialog) {
                                        AlertDialog(
                                            onDismissRequest = {
                                                showCrashReportDialog = false
                                                scope.launch(Dispatchers.IO) {
                                                    FirebaseHelper.deleteUnsentCrashlyticsReports(this@MainActivity)
                                                    CrashStore.clear(this@MainActivity)
                                                }
                                            },
                                            title = { Text("Send crash report?") },
                                            text = {
                                                Text(
                                                    "DoorKing Gate closed unexpectedly the last time it ran. Would you like to send a one-time crash report to help fix the issue? Passwords, gate codes, and personal info are not included."
                                                )
                                            },
                                            dismissButton = {
                                                TextButton(
                                                    onClick = {
                                                        showCrashReportDialog = false
                                                        scope.launch(Dispatchers.IO) {
                                                            FirebaseHelper.deleteUnsentCrashlyticsReports(
                                                                this@MainActivity
                                                            )
                                                            CrashStore.clear(this@MainActivity)
                                                        }
                                                    }
                                                ) {
                                                    Text("Don't send")
                                                }
                                            },
                                            confirmButton = {
                                                Button(
                                                    onClick = {
                                                        showCrashReportDialog = false
                                                        scope.launch(Dispatchers.IO) {
                                                            FirebaseHelper.sendUnsentCrashlyticsReports(
                                                                this@MainActivity
                                                            )
                                                            CrashStore.clear(this@MainActivity)
                                                        }
                                                        approvalToast = "Crash report sent. Thank you!"
                                                    }
                                                ) {
                                                    Text("Send report")
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                val trace = CrashStore.record(this, Thread.currentThread().name, t)
                CrashStore.showInlineCrashView(this, trace) { recreate() }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val app = application as? DoorkingApp
        if (app != null && app.startupCrash == null) {
            val st = app.container.sessionStorage.state.value
            val bgAt = app.backgroundedAtMs
            app.backgroundedAtMs = 0L
            val bgMs = if (bgAt > 0L) SystemClock.elapsedRealtime() - bgAt else 0L
            if (
                shouldRequireBiometricUnlock(
                    loaded = st.loaded,
                    hasSession = !st.sessionToken.isNullOrBlank(),
                    biometricLockEnabled = st.biometricLockEnabled,
                    alreadyUnlocked = app.biometricUnlocked.value,
                    backgroundDurationMs = bgMs
                )
            ) {
                app.biometricUnlocked.value = false
            }
        }
        val controller = playUpdateController
        if (controller != null) {
            controller.onStart()
            checkedUpdateInOnStart = true
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.value += 1
        if (checkedUpdateInOnStart) {
            checkedUpdateInOnStart = false
        } else {
            playUpdateController?.onResume()
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            (application as? DoorkingApp)?.backgroundedAtMs = SystemClock.elapsedRealtime()
        }
        checkedUpdateInOnStart = false
        playUpdateController?.onStop()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val app = application as? DoorkingApp ?: return
        handleSsoCallbackIntent(app, intent)
    }

    private fun handleSsoCallbackIntent(app: DoorkingApp, intent: Intent?) {
        if (app.startupCrash != null || intent == null) return
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return

        val approvalReqId = runCatching {
            intent.getStringExtra(DoorkingFirebaseMessagingService.EXTRA_PASSKEY_APPROVAL_REQUEST_ID)
        }.getOrNull()
        if (!approvalReqId.isNullOrBlank()) {
            runCatching {
                intent.removeExtra(DoorkingFirebaseMessagingService.EXTRA_PASSKEY_APPROVAL_REQUEST_ID)
            }
            if (APPROVAL_REQUEST_ID_RE.matches(approvalReqId)) {
                val current = app.container.sessionStorage.currentState()
                if (current.loaded) {
                    if (!current.sessionToken.isNullOrBlank()) {
                        app.container.passkeyApprovalRequests.tryEmit(approvalReqId)
                    }
                } else {
                    lifecycleScope.launch {
                        val loaded = app.container.sessionStorage.awaitLoaded()
                        if (!loaded.sessionToken.isNullOrBlank()) {
                            app.container.passkeyApprovalRequests.tryEmit(approvalReqId)
                        }
                    }
                }
            }
        }
        if (intent.action != Intent.ACTION_VIEW) return
        val uri = runCatching { intent.data }.getOrNull() ?: return
        if (uri.scheme == "doorking" && uri.host == "sso" && uri.path == "/callback") {
            runCatching { intent.data = null }
            val current = app.container.sessionStorage.currentState()
            if (!current.loaded || current.sessionToken.isNullOrBlank()) {
                app.container.ssoCallbacks.tryEmit(uri)
            }
        } else if (uri.scheme == "doorking" && uri.host == "social" && uri.path == "/callback") {
            runCatching { intent.data = null }
            app.container.socialCallbacks.tryEmit(uri)
        } else if (uri.scheme == "doorking" && uri.host == "invite") {
            runCatching { intent.data = null }
            val path = uri.path.orEmpty()
            if (path.isEmpty() || path == "/") {
                app.container.inviteLinks.tryEmit(uri)
            }
        } else if (uri.scheme == "doorking" && (uri.host == "configure" || uri.host == "signin")) {
            runCatching { intent.data = null }
            val path = uri.path.orEmpty()
            if (path.isEmpty() || path == "/") {
                app.container.configureLinks.tryEmit(uri)
            }
        } else if (uri.scheme == "doorking" && uri.host == "approve") {
            val rawCode = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() }
                ?: uri.path?.trimStart('/')?.takeIf { it.isNotBlank() }
            if (rawCode == null) {
                runCatching { intent.data = null }
                app.container.consoleApproveLinks.tryEmit("")
            } else {
                val normalized = normalizeConsoleAuthCode(rawCode)
                if (normalized != null) {
                    runCatching { intent.data = null }
                    app.container.consoleApproveLinks.tryEmit(normalized)
                }
            }
        }
    }

    private companion object {
        const val APPROVAL_FETCH_MIN_INTERVAL_MS = 15_000L
        const val APPROVAL_PRIORITY_FETCH_MIN_INTERVAL_MS = 3_000L
        val APPROVAL_REQUEST_ID_RE = Regex("^[A-Za-z0-9_-]{8,128}$")
    }
}

@Composable
private fun PasskeyApprovalDialog(
    activity: FragmentActivity,
    request: PendingPasskeyApprovalDto,
    biometricKeyId: String?,
    onRespond: suspend (RespondPasskeyApprovalRequest) -> Unit,
    onDismissLocal: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var busy by remember(request.id) { mutableStateOf(false) }
    var error by remember(request.id) { mutableStateOf<String?>(null) }

    fun onPickNumber(pickedNumber: Int) {
        if (busy) return
        val keyId = biometricKeyId?.takeIf { it.isNotBlank() }
        if (keyId == null) {
            error = "Hardware fingerprint signing key is unavailable on this device."
            return
        }
        busy = true
        error = null
        scope.launch {
            val cryptoSig = BiometricKeyManager.initSigningCrypto(keyId)
            if (cryptoSig == null) {
                error = "Hardware fingerprint signing key is unavailable on this device."
                busy = false
                return@launch
            }
            BiometricUnlockManager.authenticateWithCrypto(
                activity = activity,
                signature = cryptoSig,
                title = "Approve new passkey?",
                subtitle = "Confirm $pickedNumber for ${request.deviceLabel.ifBlank { "other device" }}",
                onSuccess = { unlockedSig ->
                    scope.launch {
                        runCatching {
                            val sigB64 = BiometricKeyManager.signChallenge(unlockedSig, request.challenge)
                            onRespond(
                                RespondPasskeyApprovalRequest(
                                    decision = "approve",
                                    pickedNumber = pickedNumber,
                                    biometricKeyId = keyId,
                                    signature = sigB64
                                )
                            )
                        }.onFailure { err ->
                            error = err.message ?: "Approval failed"
                            busy = false
                        }
                    }
                },
                onError = { msg ->
                    error = msg
                    busy = false
                },
                onCancelled = {
                    busy = false
                }
            )
        }
    }

    fun onDeny() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            runCatching {
                onRespond(RespondPasskeyApprovalRequest(decision = "deny"))
            }.onFailure { err ->
                error = err.message ?: "Could not deny request"
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismissLocal() },
        icon = {
            Icon(
                imageVector = Icons.Rounded.Fingerprint,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text("Approve new passkey?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = request.deviceLabel.ifBlank { "Another device" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (request.ip.isNotBlank()) {
                        Text(
                            text = "IP: ${request.ip}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = "Tap the matching 2-digit number shown on your other device",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (request.choices.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        request.choices.take(3).forEach { choice ->
                            FilledTonalButton(
                                enabled = !busy,
                                onClick = { onPickNumber(choice) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                            ) {
                                Text(
                                    text = choice.toString(),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
                error?.let { ErrorBanner(it) }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                onClick = { onDeny() }
            ) {
                Text("Deny")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismissLocal) {
                Text("Later")
            }
        }
    )
}

@Composable
private fun BiometricLockOverlay(activity: FragmentActivity, onUnlocked: () -> Unit, onSignOut: () -> Unit) {
    ReportDrawn()
    var error by remember { mutableStateOf<String?>(null) }
    var promptTrigger by remember { mutableIntStateOf(0) }
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)

    LaunchedEffect(promptTrigger) {
        BiometricUnlockManager.authenticate(
            activity = activity,
            onSuccess = { currentOnUnlocked() },
            onError = { msg -> error = msg },
            onCancelled = { /* User can tap Unlock button */ }
        )
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Fence,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Doorking Gate is locked",
                style = MaterialTheme.typography.headlineSmall
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Confirm your fingerprint or device screen lock to continue.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            error?.let {
                Spacer(Modifier.height(16.dp))
                ErrorBanner(it)
            }
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    error = null
                    promptTrigger++
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null)
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Unlock with fingerprint")
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onSignOut) {
                Text("Sign out instead")
            }
        }
    }
}
