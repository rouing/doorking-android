package com.doorking.gate.core.auth

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTerminatorTest {

    private class InMemorySessionStorage(token: String?) : SessionStorage {
        private val _state = MutableStateFlow(
            StoredAuthState(
                serverUrl = "https://gate.example.com",
                sessionToken = token,
                loaded = true,
                tokenServerOrigin = "https://gate.example.com:443"
            )
        )
        override val state: StateFlow<StoredAuthState> = _state
        val clearCalls = AtomicInteger(0)

        override fun currentServerUrl(): String = _state.value.serverUrl
        override fun currentSessionToken(): String? = _state.value.sessionToken
        override suspend fun awaitLoaded(): StoredAuthState = _state.value
        override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean {
            _state.value = _state.value.copy(sessionToken = token, tokenServerOrigin = expectedServerOrigin)
            return true
        }
        override suspend fun clearSessionToken() {
            clearCalls.incrementAndGet()
            _state.value = _state.value.copy(sessionToken = null, tokenServerOrigin = null)
        }
        override suspend fun setServerUrl(url: String) {
            _state.value = _state.value.copy(serverUrl = url)
        }
        override suspend fun setLastGatePhone(phone: String?) {}
        override suspend fun setThemeMode(mode: ThemeMode) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setBiometricKeyId(keyId: String?) {}
        override suspend fun setHardwareVideoDecoding(enabled: Boolean) {}
    }

    @Test
    fun concurrentEndSessionCallsShareSingleInFlightJobAndRunOnce() = runTest {
        val storage = InMemorySessionStorage("dks_tok_1")
        val remoteCalls = AtomicInteger(0)
        val releaseRemote = CompletableDeferred<Unit>()
        val terminator = SessionTerminator(
            scope = this,
            sessionStorage = storage,
            remoteSignOut = {
                remoteCalls.incrementAndGet()
                releaseRemote.await()
            }
        )

        val job1 = terminator.endSession(notifyServer = true)
        val job2 = terminator.endSession(notifyServer = true)
        assertSame(job1, job2)

        runCurrent()
        assertEquals(1, remoteCalls.get())
        assertEquals(0, storage.clearCalls.get())

        releaseRemote.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, remoteCalls.get())
        assertEquals(1, storage.clearCalls.get())
        assertNull(storage.currentSessionToken())
    }

    @Test
    fun signOutSurvivesCallerCancellation() = runTest {
        val storage = InMemorySessionStorage("dks_tok_2")
        val releaseRemote = CompletableDeferred<Unit>()
        val terminator = SessionTerminator(
            scope = this,
            sessionStorage = storage,
            remoteSignOut = { releaseRemote.await() }
        )

        val caller = launch {
            terminator.endSession(notifyServer = true).join()
        }
        runCurrent()
        caller.cancel()
        runCurrent()

        releaseRemote.complete(Unit)
        advanceUntilIdle()
        assertTrue(caller.isCancelled)
        assertEquals(1, storage.clearCalls.get())
        assertNull(storage.currentSessionToken())
    }

    @Test
    fun hungRemoteSignOutTimesOutAndStillClearsToken() = runTest {
        val storage = InMemorySessionStorage("dks_tok_3")
        val terminator = SessionTerminator(
            scope = this,
            sessionStorage = storage,
            remoteSignOut = { awaitCancellation() },
            networkTimeoutMs = 500L
        )

        val job = terminator.endSession(notifyServer = true)
        advanceTimeBy(499L)
        assertEquals(0, storage.clearCalls.get())

        advanceTimeBy(2L)
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertEquals(1, storage.clearCalls.get())
        assertNull(storage.currentSessionToken())
    }
}
