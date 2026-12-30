package com.doorking.gate.wear.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.doorking.gate.wear.WearActivityItem
import com.doorking.gate.wear.WearBuzzResult
import com.doorking.gate.wear.WearDoorkingApp
import com.doorking.gate.wear.WearGateRepository
import com.doorking.gate.wear.WearGateSnapshot
import com.doorking.gate.wear.WearLoadResult
import com.doorking.gate.wear.WearPhoneSyncRequestResult
import com.doorking.gate.wear.WearRelayItem
import com.doorking.gate.wear.WearSessionNotifier
import com.doorking.gate.wear.WearSyncClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class WearConfirmationState(val success: Boolean, val message: String)

/**
 * Isolated 1 Hz cooldown/status ticker state collected only inside leaf header and relay-button
 * composables so the Wear root and `NavDisplay` do not recompose every second during cooldowns.
 */
data class WearCooldownState(val cooldownSeconds: Int = 0, val statusText: String = "")

data class WearUiState(
    val loading: Boolean = true,
    val linked: Boolean = false,
    val phoneLocked: Boolean = false,
    val snapshot: WearGateSnapshot = WearGateSnapshot(),
    val activity: List<WearActivityItem> = emptyList(),
    val buzzingRelay: Int? = null,
    val syncBusy: Boolean = false,
    val syncStatus: String? = null,
    val error: String? = null,
    val confirmation: WearConfirmationState? = null
)

class WearGateViewModel(
    private val repository: WearGateRepository,
    private val notifier: WearSessionNotifier,
    private val requestPhoneSync: suspend () -> WearPhoneSyncRequestResult,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val syncReplyTimeoutMs: Long = DEFAULT_SYNC_REPLY_TIMEOUT_MS
) : ViewModel() {

    private val _uiState = MutableStateFlow(WearUiState(loading = true))
    val uiState: StateFlow<WearUiState> = _uiState.asStateFlow()

    private val _cooldownState = MutableStateFlow(WearCooldownState())
    val cooldownState: StateFlow<WearCooldownState> = _cooldownState.asStateFlow()

    private var refreshJob: Job? = null
    private var cooldownJob: Job? = null
    private var syncTimeoutJob: Job? = null
    private var syncAttemptId = 0L
    private var activeSyncAttemptId = 0L

    init {
        viewModelScope.launch {
            val cached = withContext(ioDispatcher) { repository.readCachedSnapshot() }
            if (cached.linked && _uiState.value.loading && !_uiState.value.linked) {
                _cooldownState.value = WearCooldownState(
                    cooldownSeconds = cached.cooldownSeconds,
                    statusText = cached.statusText
                )
                _uiState.value = _uiState.value.copy(
                    linked = true,
                    snapshot = cached
                )
            }
            refresh()
        }
        viewModelScope.launch {
            notifier.syncEvents.collect {
                activeSyncAttemptId = 0L
                syncTimeoutJob?.cancel()
                _uiState.value = _uiState.value.copy(syncStatus = null)
                refresh()
            }
        }
        viewModelScope.launch {
            notifier.syncErrors.collect { message ->
                activeSyncAttemptId = 0L
                syncTimeoutJob?.cancel()
                _uiState.value = _uiState.value.copy(
                    syncBusy = false,
                    syncStatus = message
                )
            }
        }
        viewModelScope.launch {
            repository.observeBiometricLockEnabled().collect { locked ->
                val current = _uiState.value
                _uiState.value = current.copy(
                    phoneLocked = locked,
                    snapshot = if (locked) current.snapshot.copy(entryCode = "") else current.snapshot
                )
            }
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, error = null)
            when (val result = withContext(ioDispatcher) { repository.loadGateData() }) {
                WearLoadResult.Unlinked -> {
                    cooldownJob?.cancel()
                    _cooldownState.value = WearCooldownState()
                    _uiState.value = WearUiState(
                        loading = false,
                        linked = false,
                        snapshot = WearGateSnapshot(),
                        activity = emptyList(),
                        syncStatus = _uiState.value.syncStatus
                    )
                }

                is WearLoadResult.Loaded -> {
                    syncTimeoutJob?.cancel()
                    _cooldownState.value = WearCooldownState(
                        cooldownSeconds = result.snapshot.cooldownSeconds,
                        statusText = result.snapshot.statusText
                    )
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        linked = true,
                        snapshot = result.snapshot,
                        activity = result.activity,
                        error = null,
                        syncStatus = null
                    )
                    notifier.refreshWearWidget()
                    scheduleCooldownCountdown(result.snapshot.cooldownSeconds, result.snapshot.gatePhone)
                }

                is WearLoadResult.Error -> {
                    val cached = result.cached
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        linked = cached?.linked == true,
                        snapshot = cached ?: _uiState.value.snapshot,
                        error = result.message
                    )
                    if (cached != null && _cooldownState.value.statusText.isBlank()) {
                        _cooldownState.value = WearCooldownState(
                            cooldownSeconds = cached.cooldownSeconds,
                            statusText = cached.statusText
                        )
                    }
                }
            }
        }
    }

    fun requestSyncFromPhone() {
        if (_uiState.value.syncBusy) return
        val attemptId = ++syncAttemptId
        activeSyncAttemptId = attemptId
        syncTimeoutJob?.cancel()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(syncBusy = true, syncStatus = null, error = null)
            val result = requestPhoneSync()
            if (activeSyncAttemptId != attemptId) {
                _uiState.value = _uiState.value.copy(syncBusy = false)
                return@launch
            }
            if (result == WearPhoneSyncRequestResult.Sent) {
                _uiState.value = _uiState.value.copy(
                    syncBusy = false,
                    syncStatus = "Sync requested. Waiting for phone…"
                )
                syncTimeoutJob?.cancel()
                syncTimeoutJob = viewModelScope.launch {
                    delay(syncReplyTimeoutMs)
                    if (!_uiState.value.linked) {
                        _uiState.value = _uiState.value.copy(
                            syncStatus = "No reply from phone. Open DoorKing Gate on your phone and tap Sync to Watch."
                        )
                    }
                }
            } else {
                val message = when (result) {
                    WearPhoneSyncRequestResult.PhoneNotConnected ->
                        "Phone not connected. Check Bluetooth or Wi-Fi and open DoorKing Gate on your phone."

                    WearPhoneSyncRequestResult.PhoneAppNotInstalled ->
                        "DoorKing Gate phone app not detected. Make sure both phone and watch apps are from the " +
                            "same source."

                    WearPhoneSyncRequestResult.SendFailed ->
                        "Could not reach phone. Try again or tap Sync to Watch on your phone."

                    WearPhoneSyncRequestResult.Sent -> ""
                }
                _uiState.value = _uiState.value.copy(
                    syncBusy = false,
                    syncStatus = message
                )
            }
        }
    }

    fun buzz(relayItem: WearRelayItem) {
        if (_uiState.value.buzzingRelay != null) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(buzzingRelay = relayItem.relay, error = null)
            when (
                val res = withContext(ioDispatcher) {
                    repository.buzzRelay(
                        gatePhone = relayItem.gatePhone,
                        relay = relayItem.relay,
                        unitCode = relayItem.unitCode,
                        isPortal = relayItem.isPortal,
                        relayLabel = relayItem.name
                    )
                }
            ) {
                is WearBuzzResult.Opened -> {
                    val cooldown = res.cooldownSeconds
                    if (cooldown > 0) {
                        _cooldownState.value = WearCooldownState(
                            cooldownSeconds = cooldown,
                            statusText = "Wait ${cooldown}s"
                        )
                        scheduleCooldownCountdown(cooldown, relayItem.gatePhone)
                    }
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        confirmation = WearConfirmationState(success = true, message = res.message)
                    )
                    notifier.refreshWearWidget()
                }

                WearBuzzResult.RequiresPhonePasskey -> {
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        confirmation = WearConfirmationState(
                            success = false,
                            message = "Confirm on phone"
                        )
                    )
                }

                WearBuzzResult.RequiresPhoneUnlock -> {
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        phoneLocked = true,
                        snapshot = _uiState.value.snapshot.copy(entryCode = ""),
                        confirmation = WearConfirmationState(
                            success = false,
                            message = "Unlock on phone"
                        )
                    )
                }

                is WearBuzzResult.Failed -> {
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        confirmation = WearConfirmationState(
                            success = false,
                            message = res.message
                        )
                    )
                }
            }
        }
    }

    fun dismissConfirmation() {
        _uiState.value = _uiState.value.copy(confirmation = null)
    }

    private fun scheduleCooldownCountdown(initialSeconds: Int, gatePhone: String) {
        cooldownJob?.cancel()
        if (initialSeconds <= 0) return
        cooldownJob = viewModelScope.launch {
            var remaining = initialSeconds
            while (isActive && remaining > 0) {
                delay(1000L)
                remaining -= 1
                val snap = _uiState.value.snapshot
                if (snap.isBusy || snap.requirePasskeyForBuzz) break
                _cooldownState.value = WearCooldownState(
                    cooldownSeconds = remaining,
                    statusText = when {
                        remaining > 0 -> "Wait ${remaining}s"
                        snap.tapToActOnly -> "Unknown"
                        else -> "Ready"
                    }
                )
            }
            if (isActive && remaining == 0) {
                val cleared = withContext(ioDispatcher) {
                    repository.clearCooldownIfMatching(gatePhone)
                }
                if (cleared) {
                    notifier.refreshWearWidget()
                }
            }
        }
    }

    companion object {
        private const val DEFAULT_SYNC_REPLY_TIMEOUT_MS = 15_000L

        fun factory(app: WearDoorkingApp): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = WearGateViewModel(
                repository = app.repository,
                notifier = app,
                requestPhoneSync = { WearSyncClient.requestSyncFromPhone(app.applicationContext) }
            ) as T
        }
    }
}
