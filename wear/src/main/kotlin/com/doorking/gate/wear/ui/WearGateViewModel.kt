package com.doorking.gate.wear.ui

import android.content.Context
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
import com.doorking.gate.wear.WearSyncClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class WearConfirmationState(
    val success: Boolean,
    val message: String,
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
    private val appContext: Context,
    private val repository: WearGateRepository,
    private val app: WearDoorkingApp,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        repository.readCachedSnapshot().let { cached ->
            WearUiState(
                loading = true,
                linked = cached.linked,
                snapshot = cached,
            )
        },
    )
    val uiState: StateFlow<WearUiState> = _uiState.asStateFlow()

    private var cooldownJob: Job? = null

    init {
        refresh()
        viewModelScope.launch {
            app.syncEvents.collect {
                refresh()
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, error = null)
            when (val result = repository.loadGateData()) {
                WearLoadResult.Unlinked -> {
                    cooldownJob?.cancel()
                    _uiState.value = WearUiState(
                        loading = false,
                        linked = false,
                        snapshot = WearGateSnapshot(),
                        activity = emptyList(),
                        syncStatus = _uiState.value.syncStatus,
                    )
                }
                is WearLoadResult.Loaded -> {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        linked = true,
                        snapshot = result.snapshot,
                        activity = result.activity,
                        error = null,
                        syncStatus = null,
                    )
                    app.notifySessionUpdated()
                    scheduleCooldownCountdown(result.snapshot.cooldownSeconds)
                }
                is WearLoadResult.Error -> {
                    val cached = result.cached
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        linked = cached?.linked == true,
                        snapshot = cached ?: _uiState.value.snapshot,
                        error = result.message,
                    )
                }
            }
        }
    }

    fun requestSyncFromPhone() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(syncBusy = true, syncStatus = null, error = null)
            val sent = WearSyncClient.requestSyncFromPhone(appContext)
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
                val res = repository.buzzRelay(
                    gatePhone = relayItem.gatePhone,
                    relay = relayItem.relay,
                    unitCode = relayItem.unitCode,
                    isPortal = relayItem.isPortal,
                    relayLabel = relayItem.name,
                )
            ) {
                is WearBuzzResult.Opened -> {
                    val cooldown = res.cooldownSeconds ?: 0
                    val updatedSnapshot = if (cooldown > 0) {
                        _uiState.value.snapshot.copy(
                            statusText = "Wait ${cooldown}s",
                            cooldownSeconds = cooldown,
                        )
                    } else {
                        _uiState.value.snapshot
                    }
                    _uiState.value = _uiState.value.copy(
                        buzzingRelay = null,
                        snapshot = updatedSnapshot,
                        confirmation = WearConfirmationState(success = true, message = res.message),
                    )
                    app.notifySessionUpdated()
                    if (cooldown > 0) {
                        scheduleCooldownCountdown(cooldown)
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

    private fun scheduleCooldownCountdown(initialSeconds: Int) {
        cooldownJob?.cancel()
        if (initialSeconds <= 0) return
        cooldownJob = viewModelScope.launch {
            var remaining = initialSeconds
            while (isActive && remaining > 0) {
                delay(1000L)
                remaining -= 1
                val snap = _uiState.value.snapshot
                if (snap.isBusy || snap.requirePasskeyForBuzz) break
                _uiState.value = _uiState.value.copy(
                    snapshot = snap.copy(
                        cooldownSeconds = remaining,
                        statusText = if (remaining > 0) "Wait ${remaining}s" else "Ready",
                    ),
                )
            }
        }
    }

    companion object {
        fun factory(app: WearDoorkingApp): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    WearGateViewModel(
                        appContext = app.applicationContext,
                        repository = app.repository,
                        app = app,
                    ) as T
            }
    }
}
