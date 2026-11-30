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

data class WearConfirmationState(
    val success: Boolean,
    val message: String,
)

/**
 * Isolated 1 Hz cooldown/status ticker state collected only inside leaf header and relay-button
 * composables so the Wear root and `NavDisplay` do not recompose every second during cooldowns.
 */
data class WearCooldownState(
    val cooldownSeconds: Int = 0,
    val statusText: String = "",
)

data class WearUiState(
    val loading: Boolean = true,
    val linked: Boolean = false,
    val snapshot: WearGateSnapshot = WearGateSnapshot(),
    val activity: List<WearActivityItem> = emptyList(),
    val buzzingRelay: Int? = null,
    val syncBusy: Boolean = false,
    val syncStatus: String? = null,
    val error: String? = null,
    val confirmation: WearConfirmationState? = null,
)

class WearGateViewModel(
    private val repository: WearGateRepository,
    private val notifier: WearSessionNotifier,
    private val requestPhoneSync: suspend () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(WearUiState(loading = true))
    val uiState: StateFlow<WearUiState> = _uiState.asStateFlow()

    private val _cooldownState = MutableStateFlow(WearCooldownState())
    val cooldownState: StateFlow<WearCooldownState> = _cooldownState.asStateFlow()

    private var refreshJob: Job? = null
    private var cooldownJob: Job? = null

    init {
        viewModelScope.launch {
            val cached = withContext(ioDispatcher) { repository.readCachedSnapshot() }
            if (cached.linked && _uiState.value.loading && !_uiState.value.linked) {
                _cooldownState.value = WearCooldownState(
                    cooldownSeconds = cached.cooldownSeconds,
                    statusText = cached.statusText,
                )
                _uiState.value = _uiState.value.copy(
                    linked = true,
                    snapshot = cached,
                )
            }
            refresh()
        }
        viewModelScope.launch {
            notifier.syncEvents.collect {
                refresh()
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
                        syncStatus = _uiState.value.syncStatus,
                    )
                }
                is WearLoadResult.Loaded -> {
                    _cooldownState.value = WearCooldownState(
                        cooldownSeconds = result.snapshot.cooldownSeconds,
                        statusText = result.snapshot.statusText,
                    )
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        linked = true,
                        snapshot = result.snapshot,
                        activity = result.activity,
                        error = null,
                        syncStatus = null,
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
                        error = result.message,
                    )
                    if (cached != null && _cooldownState.value.statusText.isBlank()) {
                        _cooldownState.value = WearCooldownState(
                            cooldownSeconds = cached.cooldownSeconds,
                            statusText = cached.statusText,
                        )
                    }
                }
            }
        }
    }

    fun requestSyncFromPhone() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(syncBusy = true, syncStatus = null, error = null)
            val sent = requestPhoneSync()
            _uiState.value = _uiState.value.copy(
                syncBusy = false,
                syncStatus = if (sent) {
                    "Sync requested. Waiting for phone…"
                } else {
                    "Phone not connected. Open DoorKing Gate on your phone."
                },
            )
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
                        relayLabel = relayItem.name,
                    )
                }
            ) {
                is WearBuzzResult.Opened -> {
                    val cooldown = res.cooldownSeconds ?: 0
                    if (cooldown > 0) {
                        _cooldownState.value = WearCooldownState(
                            cooldownSeconds = cooldown,
                            statusText = "Wait ${cooldown}s",
                        )
                    }
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        confirmation = WearConfirmationState(success = true, message = res.message),
                    )
                    notifier.refreshWearWidget()
                    if (cooldown > 0) {
                        scheduleCooldownCountdown(cooldown, relayItem.gatePhone)
                    }
                }
                WearBuzzResult.RequiresPhonePasskey -> {
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        confirmation = WearConfirmationState(
                            success = false,
                            message = "Confirm on phone",
                        ),
                    )
                }
                is WearBuzzResult.Failed -> {
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        confirmation = WearConfirmationState(
                            success = false,
                            message = res.message,
                        ),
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
                    statusText = if (remaining > 0) "Wait ${remaining}s" else "Ready",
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
        fun factory(app: WearDoorkingApp): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    WearGateViewModel(
                        repository = app.repository,
                        notifier = app,
                        requestPhoneSync = { WearSyncClient.requestSyncFromPhone(app.applicationContext) },
                    ) as T
            }
    }
}
