package com.doorking.gate.core.telemetry

import com.doorking.gate.core.auth.StoredAuthState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

data class DiagnosticsConsentChange(val enabled: Boolean, val clearData: Boolean)

/**
 * Emits effective diagnostics consent transitions from loaded [StoredAuthState] updates.
 * Never requests data deletion on the first emission; only sets [DiagnosticsConsentChange.clearData]
 * when transitioning from enabled to disabled.
 */
fun Flow<StoredAuthState>.diagnosticsConsentChanges(): Flow<DiagnosticsConsentChange> = flow {
    var hasEmitted = false
    var previous = false
    this@diagnosticsConsentChanges
        .filter { it.loaded }
        .map { state -> !state.sessionToken.isNullOrBlank() && state.crashlyticsEnabled }
        .distinctUntilChanged()
        .collect { enabled ->
            val clearData = hasEmitted && previous && !enabled
            hasEmitted = true
            previous = enabled
            emit(DiagnosticsConsentChange(enabled = enabled, clearData = clearData))
        }
}
