package com.doorking.gate.core.network

import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.core.auth.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class GateActionUseCaseTest {

    private class MemorySessionStorage(biometricLockEnabled: Boolean = false) : SessionStorage {
        private val _state = MutableStateFlow(
            StoredAuthState(
                serverUrl = "https://gate.example.com",
                sessionToken = "dks_test_token",
                biometricLockEnabled = biometricLockEnabled,
                loaded = true
            )
        )
        override val state: StateFlow<StoredAuthState> = _state
        override fun currentServerUrl(): String = _state.value.serverUrl
        override fun currentSessionToken(): String? = _state.value.sessionToken
        override suspend fun awaitLoaded(): StoredAuthState = _state.value
        override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean {
            _state.value = _state.value.copy(sessionToken = token, tokenServerOrigin = expectedServerOrigin)
            return true
        }
        override suspend fun clearSessionToken() {
            _state.value = _state.value.copy(sessionToken = null, biometricLockEnabled = false)
        }
        override suspend fun setServerUrl(url: String) {
            _state.value = _state.value.copy(serverUrl = url)
        }
        override suspend fun setLastGatePhone(phone: String?) {
            _state.value = _state.value.copy(lastGatePhone = phone)
        }
        override suspend fun setThemeMode(mode: ThemeMode) {
            _state.value = _state.value.copy(themeMode = mode)
        }
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {
            _state.value = _state.value.copy(biometricLockEnabled = enabled)
        }
        override suspend fun setBiometricKeyId(keyId: String?) {
            _state.value = _state.value.copy(biometricKeyId = keyId)
        }
        override suspend fun setHardwareVideoDecoding(enabled: Boolean) {
            _state.value = _state.value.copy(hardwareVideoDecoding = enabled)
        }
    }

    @Test
    fun biometricLockBlocksUntilUnlockedAndTakesPrecedenceOverPasskey() {
        val useCase = GateActionUseCase(MemorySessionStorage(biometricLockEnabled = true))

        assertEquals(GateActionDecision.REQUIRES_UNLOCK, useCase.evaluate())
        assertEquals(GateActionDecision.REQUIRES_UNLOCK, useCase.evaluate(requirePasskey = true, isUnlocked = false))
        assertEquals(GateActionDecision.REQUIRES_PASSKEY, useCase.evaluate(requirePasskey = true, isUnlocked = true))
        assertEquals(GateActionDecision.ALLOWED, useCase.evaluate(requirePasskey = false, isUnlocked = true))
    }

    @Test
    fun unlockedPolicyAllowsOrRequiresPasskey() {
        val useCase = GateActionUseCase(MemorySessionStorage(biometricLockEnabled = false))

        assertEquals(GateActionDecision.ALLOWED, useCase.evaluate())
        assertEquals(GateActionDecision.REQUIRES_PASSKEY, useCase.evaluate(requirePasskey = true))
    }
}
