package com.doorking.gate.core.telemetry

import app.cash.turbine.test
import com.doorking.gate.core.auth.StoredAuthState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsConsentTest {

    @Test
    fun firstEmissionNeverClearsDataWhenSignedInOptedOut() = runTest {
        val state = MutableStateFlow(
            StoredAuthState(loaded = false, sessionToken = "dks_tok", crashlyticsEnabled = false)
        )
        state.diagnosticsConsentChanges().test {
            expectNoEvents()
            state.value = state.value.copy(loaded = true)
            assertEquals(DiagnosticsConsentChange(enabled = false, clearData = false), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun firstEmissionNeverClearsDataWhenSignedOut() = runTest {
        val state = MutableStateFlow(StoredAuthState(loaded = true, sessionToken = null, crashlyticsEnabled = true))
        state.diagnosticsConsentChanges().test {
            assertEquals(DiagnosticsConsentChange(enabled = false, clearData = false), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun optOutClearsOnceAndDuplicateDisabledEmissionsDoNotReEmit() = runTest {
        val state = MutableStateFlow(
            StoredAuthState(loaded = true, sessionToken = "dks_tok", crashlyticsEnabled = true)
        )
        state.diagnosticsConsentChanges().test {
            assertEquals(DiagnosticsConsentChange(enabled = true, clearData = false), awaitItem())

            state.value = state.value.copy(crashlyticsEnabled = false)
            assertEquals(DiagnosticsConsentChange(enabled = false, clearData = true), awaitItem())

            // Duplicate disabled states (sign-out after opt-out, toggling while signed out) must not re-emit.
            state.value = state.value.copy(sessionToken = null)
            state.value = state.value.copy(crashlyticsEnabled = true)
            expectNoEvents()

            // Re-enabling while signed in emits enabled=true, clearData=false.
            state.value = state.value.copy(sessionToken = "dks_tok2", crashlyticsEnabled = true)
            assertEquals(DiagnosticsConsentChange(enabled = true, clearData = false), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun signOutWhileOptedInClearsOnce() = runTest {
        val state = MutableStateFlow(
            StoredAuthState(loaded = true, sessionToken = "dks_tok", crashlyticsEnabled = true)
        )
        state.diagnosticsConsentChanges().test {
            assertEquals(DiagnosticsConsentChange(enabled = true, clearData = false), awaitItem())

            state.value = state.value.copy(sessionToken = null)
            assertEquals(DiagnosticsConsentChange(enabled = false, clearData = true), awaitItem())

            state.value = state.value.copy(crashlyticsEnabled = false)
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }
}
