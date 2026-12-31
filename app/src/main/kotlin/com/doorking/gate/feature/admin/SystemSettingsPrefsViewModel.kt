package com.doorking.gate.feature.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateAlertSettingsPatchDto
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.GatePrefsPatchDto
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Alert field keys owned by [SystemSettingsPrefsViewModel.state]'s [alertsLifecycle]. */
internal object AlertRuleField {
    const val ENABLED = "enabled"
    const val THRESHOLD = "threshold"
    const val WINDOW_MINUTES = "windowMinutes"
}

internal data class SystemSettingsPrefsState(
    val prefs: GatePrefsDto? = null,
    val revision: String? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val loadError: String? = null,
    val saveError: String? = null,
    val saveMessage: String? = null,
    val alertsLifecycle: EditLifecycleState<String, String> = EditLifecycleState(),
    val reloadGateSeq: Long = 0L
) {
    /** Preferences writes require a loaded baseline and revision from the same server answer. */
    val hasBaseline: Boolean get() = prefs != null && revision != null
}

/**
 * Single ViewModel for `/prefs` and Repeated Denied alert edits in System Settings.
 *
 * Subscribes directly to [GateResources.prefs]'s `StateFlow` so every load or save performed by
 * any screen (System Settings, Board Settings, or Staff Live Relays) atomically updates [prefs],
 * [revision], and [alertsLifecycle]. All saves launch in [viewModelScope] so rotation never hangs
 * [SystemSettingsPrefsState.saving], and every write passes the caller's displayed `basedOn` revision.
 */
internal class SystemSettingsPrefsViewModel : ViewModel() {
    private val _state = MutableStateFlow(SystemSettingsPrefsState())
    val state: StateFlow<SystemSettingsPrefsState> = _state.asStateFlow()

    private var observedGatePhone: String? = null
    private var observedResource: VersionedResource<GatePrefsDto>? = null
    private var observeJob: Job? = null
    private var lastObservedSeq: Long = -1L
    private var nextSubmissionId: Long = 0L
    private var pendingSubmissionId: Long? = null

    fun clearSaveError() {
        _state.value = _state.value.copy(saveError = null)
    }

    fun consumeSaveMessage() {
        _state.value = _state.value.copy(saveMessage = null)
    }

    fun editAlertField(key: String, value: String) {
        _state.value = _state.value.copy(alertsLifecycle = _state.value.alertsLifecycle.edit(key, value))
    }

    /** Clears only this screen's local edits/messages; never resets shared [GateResources]. */
    fun reset() {
        observeJob?.cancel()
        observeJob = null
        observedGatePhone = null
        observedResource = null
        lastObservedSeq = -1L
        pendingSubmissionId = null
        _state.value = SystemSettingsPrefsState()
    }

    /** Subscribes to the shared `/prefs` owner for [gatePhone] (rebinds after session reset). */
    fun bindGate(gatePhone: String) {
        val resource = GateResourcesRegistry.forGate(gatePhone).prefs
        if (observedGatePhone == gatePhone && observedResource === resource && observeJob?.isActive == true) return
        observeJob?.cancel()
        observedGatePhone = gatePhone
        observedResource = resource
        lastObservedSeq = -1L
        pendingSubmissionId = null
        observeJob = viewModelScope.launch {
            resource.state.collect { snap ->
                if (snap.data != null && snap.seq != lastObservedSeq) {
                    lastObservedSeq = snap.seq
                    val origin = snap.origin
                    val isOwnSave = origin is SnapshotOrigin.Save &&
                        origin.submissionId != null &&
                        origin.submissionId == pendingSubmissionId
                    if (isOwnSave) pendingSubmissionId = null
                    adoptPrefs(snap.data, snap.revision, fromSave = isOwnSave)
                } else if (snap.data == null && snap.loadError != null) {
                    _state.value = _state.value.copy(loading = snap.loading, loadError = snap.loadError)
                } else {
                    _state.value = _state.value.copy(loading = snap.loading)
                }
            }
        }
    }

    private fun savedAlertsMap(prefs: GatePrefsDto): Map<String, String> {
        val rule = prefs.alerts?.repeatedDenied
        return mapOf(
            AlertRuleField.ENABLED to (rule?.enabled == true).toString(),
            AlertRuleField.THRESHOLD to (rule?.threshold ?: 5).toString(),
            AlertRuleField.WINDOW_MINUTES to (rule?.windowMinutes ?: 10).toString()
        )
    }

    private fun adoptPrefs(loaded: GatePrefsDto, rev: String?, fromSave: Boolean) {
        val cur = _state.value
        val nextAlerts = if (fromSave && cur.alertsLifecycle.saving) {
            cur.alertsLifecycle.saveOk(
                answer = savedAlertsMap(loaded),
                confirmedKeys = cur.alertsLifecycle.submitted.keys,
                newRevision = rev
            )
        } else {
            cur.alertsLifecycle.reloaded(
                newSaved = savedAlertsMap(loaded),
                newRevision = rev
            )
        }
        val (consumedAlerts, droppedKeys) = nextAlerts.consumeDroppedNotice()
        val notice = if (!fromSave && droppedKeys.isNotEmpty()) {
            "Another admin changed alert settings; those edits were cleared."
        } else {
            cur.saveMessage
        }
        _state.value = cur.copy(
            prefs = loaded,
            revision = rev,
            loading = false,
            loadError = null,
            alertsLifecycle = consumedAlerts,
            saveMessage = notice
        )
    }

    /** Loads `/prefs` through the shared owner. */
    suspend fun load(api: DoorkingApi, gatePhone: String): GatePrefsDto? {
        bindGate(gatePhone)
        val resource = GateResourcesRegistry.forGate(gatePhone).prefs
        _state.value = _state.value.copy(loading = true, loadError = null)
        return when (val result = resource.load({ api.getPrefs(gatePhone) }, "Could not load gate preferences.")) {
            is ResourceLoadResult.Loaded -> {
                val snap = resource.state.value
                if (snap.seq != lastObservedSeq) {
                    lastObservedSeq = snap.seq
                    adoptPrefs(result.data, result.revision, fromSave = false)
                }
                result.data
            }

            is ResourceLoadResult.Failed -> {
                _state.value = _state.value.copy(loading = false, loadError = result.message)
                null
            }
        }
    }

    private fun encodePatch(patch: GatePrefsPatchDto, expectedRevision: String): JsonObject =
        ApiClientFactory.patchJson.encodeToJsonElement(
            GatePrefsPatchDto.serializer(),
            patch.copy(expectedRevision = expectedRevision)
        ).jsonObject

    /**
     * Launches a serialized, revision-checked `/prefs` patch save inside [viewModelScope]
     * using [basedOn] (the revision of the snapshot the UI displayed — never read from the owner).
     */
    fun launchSavePatch(
        api: DoorkingApi,
        gatePhone: String,
        patch: GatePrefsPatchDto,
        basedOn: String?,
        successMessage: String? = null,
        notifyGateReload: Boolean = true,
        onDone: (ResourceSaveResult<GatePrefsDto>) -> Unit = {}
    ) {
        if (_state.value.saving) return
        viewModelScope.launch {
            val res = savePatch(api, gatePhone, patch, basedOn, successMessage, notifyGateReload)
            onDone(res)
        }
    }

    /** Serialized, revision-checked `/prefs` patch save requiring [basedOn]. */
    suspend fun savePatch(
        api: DoorkingApi,
        gatePhone: String,
        patch: GatePrefsPatchDto,
        basedOn: String?,
        successMessage: String? = null,
        notifyGateReload: Boolean = true
    ): ResourceSaveResult<GatePrefsDto> {
        bindGate(gatePhone)
        val cur = _state.value
        if (cur.saving) return ResourceSaveResult.Failed("A save is already in progress.")
        if (!cur.hasBaseline) {
            val msg = "Gate preferences have not finished loading. Tap Retry first."
            _state.value = cur.copy(saveError = msg)
            return ResourceSaveResult.Failed(msg, missingBaseline = true)
        }
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val subId = ++nextSubmissionId
        pendingSubmissionId = subId
        _state.value = cur.copy(saving = true, saveError = null)
        return try {
            val result = resources.savePrefs(
                api = api,
                basedOn = basedOn,
                buildPatch = { expectedRev -> encodePatch(patch, expectedRev) },
                submissionId = subId,
                defaultError = "Could not save preferences."
            )
            when (result) {
                is ResourceSaveResult.Ok -> {
                    val snap = resources.prefs.state.value
                    if (snap.seq != lastObservedSeq) {
                        lastObservedSeq = snap.seq
                        adoptPrefs(result.data, result.revision, fromSave = true)
                    }
                    _state.value = _state.value.copy(
                        saveMessage = successMessage ?: _state.value.saveMessage,
                        reloadGateSeq = if (notifyGateReload) {
                            _state.value.reloadGateSeq + 1L
                        } else {
                            _state.value.reloadGateSeq
                        }
                    )
                }

                is ResourceSaveResult.Conflict -> {
                    val snap = resources.prefs.state.value
                    if (result.reloaded != null && snap.seq != lastObservedSeq) {
                        lastObservedSeq = snap.seq
                        adoptPrefs(result.reloaded, snap.revision, fromSave = false)
                    }
                    _state.value = _state.value.copy(saveError = result.message)
                }

                is ResourceSaveResult.Failed -> {
                    _state.value = _state.value.copy(saveError = result.message)
                }
            }
            result
        } finally {
            if (pendingSubmissionId == subId) pendingSubmissionId = null
            _state.value = _state.value.copy(saving = false)
        }
    }

    /**
     * Launches an alert patch save inside [viewModelScope] so rotation never hangs
     * [SystemSettingsPrefsState.saving] or leaves `alertsLifecycle.submitted` wedged.
     */
    fun launchSaveAlerts(
        api: DoorkingApi,
        gatePhone: String,
        patch: GateAlertSettingsPatchDto,
        basedOn: String?,
        successMessage: String,
        onDone: (ResourceSaveResult<GatePrefsDto>) -> Unit = {}
    ) {
        if (_state.value.saving) return
        viewModelScope.launch {
            val res = saveAlerts(api, gatePhone, patch, basedOn, successMessage)
            onDone(res)
        }
    }

    /** Saves an alert patch (sparse Repeated Denied or recipients) through `/prefs`. */
    suspend fun saveAlerts(
        api: DoorkingApi,
        gatePhone: String,
        patch: GateAlertSettingsPatchDto,
        basedOn: String?,
        successMessage: String
    ): ResourceSaveResult<GatePrefsDto> {
        bindGate(gatePhone)
        val cur = _state.value
        if (cur.saving) return ResourceSaveResult.Failed("A save is already in progress.")
        if (!cur.hasBaseline) {
            val msg = "Gate preferences have not finished loading. Tap Retry first."
            _state.value = cur.copy(saveError = msg)
            return ResourceSaveResult.Failed(msg, missingBaseline = true)
        }
        val repeatedDeniedPatch = patch.repeatedDenied
        val isRepeatedDenied = repeatedDeniedPatch != null
        val (submittedLifecycle, submittedKeys) = if (repeatedDeniedPatch != null) {
            val changed = buildSet {
                if (repeatedDeniedPatch.enabled != null) add(AlertRuleField.ENABLED)
                if (repeatedDeniedPatch.threshold != null) add(AlertRuleField.THRESHOLD)
                if (repeatedDeniedPatch.windowMinutes != null) add(AlertRuleField.WINDOW_MINUTES)
            }
            cur.alertsLifecycle.submit(changed)
        } else {
            cur.alertsLifecycle to emptyMap()
        }
        val resources = GateResourcesRegistry.forGate(gatePhone)
        val subId = ++nextSubmissionId
        pendingSubmissionId = subId
        _state.value = cur.copy(
            alertsLifecycle = submittedLifecycle,
            saving = true,
            saveError = null
        )
        return try {
            val result = resources.savePrefs(
                api = api,
                basedOn = basedOn,
                buildPatch = { expectedRev -> encodePatch(GatePrefsPatchDto(alerts = patch), expectedRev) },
                submissionId = subId,
                defaultError = "Could not save alert settings."
            )
            when (result) {
                is ResourceSaveResult.Ok -> {
                    val snap = resources.prefs.state.value
                    if (snap.seq != lastObservedSeq) {
                        lastObservedSeq = snap.seq
                        adoptPrefs(result.data, result.revision, fromSave = true)
                    }
                    _state.value = _state.value.copy(saveMessage = successMessage)
                }

                is ResourceSaveResult.Conflict -> {
                    val snap = resources.prefs.state.value
                    if (result.reloaded != null && snap.seq != lastObservedSeq) {
                        lastObservedSeq = snap.seq
                        adoptPrefs(result.reloaded, snap.revision, fromSave = false)
                    }
                    if (isRepeatedDenied && submittedKeys.isNotEmpty()) {
                        val (restored, dropped) = _state.value.alertsLifecycle
                            .saveFailed(submittedKeys.keys)
                            .consumeDroppedNotice()
                        _state.value = _state.value.copy(
                            alertsLifecycle = restored,
                            saveMessage = if (dropped.isNotEmpty()) {
                                "Another admin changed alert settings; those edits were cleared."
                            } else {
                                _state.value.saveMessage
                            }
                        )
                    }
                    _state.value = _state.value.copy(saveError = result.message)
                }

                is ResourceSaveResult.Failed -> {
                    if (isRepeatedDenied && submittedKeys.isNotEmpty()) {
                        val (restored, dropped) = _state.value.alertsLifecycle
                            .saveFailed(submittedKeys.keys)
                            .consumeDroppedNotice()
                        _state.value = _state.value.copy(
                            alertsLifecycle = restored,
                            saveMessage = if (dropped.isNotEmpty()) {
                                "Another admin changed alert settings; those edits were cleared."
                            } else {
                                _state.value.saveMessage
                            }
                        )
                    }
                    _state.value = _state.value.copy(saveError = result.message)
                }
            }
            result
        } finally {
            if (pendingSubmissionId == subId) pendingSubmissionId = null
            // Ensure submitted never remains wedged if cancelled mid-flight.
            val now = _state.value
            val finalLifecycle = if (isRepeatedDenied && submittedKeys.isNotEmpty() &&
                now.alertsLifecycle.submitted.isNotEmpty()
            ) {
                now.alertsLifecycle.saveFailed(submittedKeys.keys)
            } else {
                now.alertsLifecycle
            }
            _state.value = now.copy(alertsLifecycle = finalLifecycle, saving = false)
        }
    }
}
