package com.doorking.gate.core.auth

import androidx.datastore.core.DataStore
import androidx.datastore.core.IOException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.cash.turbine.test
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EncryptedSessionStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTokenCipher : TokenCipher {
        override fun encrypt(plaintext: String): String =
            "enc:" + Base64.getEncoder().encodeToString(plaintext.toByteArray(Charsets.UTF_8))

        override fun decrypt(ciphertext: String): String? {
            if (!ciphertext.startsWith("enc:")) return null
            return String(Base64.getDecoder().decode(ciphertext.removePrefix("enc:")), Charsets.UTF_8)
        }
    }

    private fun newDataStore() = PreferenceDataStoreFactory.create(
        produceFile = { File(tmp.newFolder(), "auth.preferences_pb") }
    )

    @Test
    fun mutatorsAwaitCollectorRevisionVisibilityAndBindOriginAtomically() = runTest {
        val store = EncryptedSessionStore(
            dataStore = newDataStore(),
            cipher = FakeTokenCipher(),
            scope = backgroundScope
        )

        store.state.test {
            val initial = awaitItem()
            assertFalse(initial.loaded)

            val loaded = store.awaitLoaded()
            assertTrue(loaded.loaded)
            val afterLoad = awaitItem()
            assertTrue(afterLoad.loaded)

            store.setServerUrl("https://hoa.example.com:8443/")
            assertEquals("https://hoa.example.com:8443", store.currentServerUrl())
            assertEquals("https://hoa.example.com:8443", awaitItem().serverUrl)

            assertTrue(store.saveSessionToken("dks_token_one", "https://hoa.example.com:8443"))
            assertEquals("dks_token_one", store.currentSessionToken())
            val saved = awaitItem()
            assertEquals("dks_token_one", saved.sessionToken)
            assertEquals("https://hoa.example.com:8443", saved.tokenServerOrigin)

            store.setBiometricLockEnabled(true)
            assertTrue(store.currentState().biometricLockEnabled)
            assertTrue(awaitItem().biometricLockEnabled)

            store.setLastGatePhone("2145550100")
            assertEquals("2145550100", store.currentState().lastGatePhone)
            assertEquals("2145550100", awaitItem().lastGatePhone)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun saveSessionTokenRejectsSupersededOriginWithoutOverwritingActiveState() = runTest {
        val store = EncryptedSessionStore(
            dataStore = newDataStore(),
            cipher = FakeTokenCipher(),
            scope = backgroundScope
        )
        store.awaitLoaded()

        store.setServerUrl("https://server-a.example.com")
        assertTrue(store.saveSessionToken("dks_token_a", "https://server-a.example.com:443"))
        assertEquals("dks_token_a", store.currentSessionToken())
        assertEquals("https://server-a.example.com:443", store.currentState().tokenServerOrigin)

        // Switch server URL to server-b; a stale write targeting server-a must be rejected.
        store.setServerUrl("https://server-b.example.com")
        assertFalse(store.saveSessionToken("dks_stale_token", "https://server-a.example.com"))

        // Existing token stays tied to server-a (not overwritten with server-b stale write).
        assertEquals("dks_token_a", store.currentSessionToken())
        assertEquals("https://server-a.example.com:443", store.currentState().tokenServerOrigin)
        assertEquals("https://server-b.example.com", store.currentServerUrl())

        // Write targeting server-b succeeds and binds atomically to server-b's origin.
        assertTrue(store.saveSessionToken("dks_token_b", "https://server-b.example.com"))
        assertEquals("dks_token_b", store.currentSessionToken())
        assertEquals("https://server-b.example.com:443", store.currentState().tokenServerOrigin)
    }

    @Test
    fun clearSessionTokenClearsSessionFieldsAndPropagatesCancellationFromCallback() = runTest {
        var clearedCalls = 0
        val store = EncryptedSessionStore(
            dataStore = newDataStore(),
            cipher = FakeTokenCipher(),
            scope = backgroundScope,
            onSessionCleared = {
                clearedCalls += 1
                throw CancellationException("cancel propagation check")
            }
        )
        store.awaitLoaded()
        store.setServerUrl("https://hoa.example.com")
        assertTrue(store.saveSessionToken("dks_to_clear", "https://hoa.example.com"))
        store.setBiometricLockEnabled(true)
        store.setPushOptIn(true)
        store.setCrashlyticsEnabled(true)

        var propagated = false
        try {
            store.clearSessionToken()
        } catch (_: CancellationException) {
            propagated = true
        }

        assertTrue(propagated)
        assertEquals(1, clearedCalls)
        assertNull(store.currentSessionToken())
        assertFalse(store.currentState().biometricLockEnabled)
        assertFalse(store.currentState().pushOptIn)
        assertFalse(store.currentState().crashlyticsEnabled)
    }

    @Test
    fun saveSessionTokenRejectsBlankOrUnparseableExpectedOrigin() = runTest {
        val store = EncryptedSessionStore(
            dataStore = newDataStore(),
            cipher = FakeTokenCipher(),
            scope = backgroundScope
        )
        store.awaitLoaded()
        store.setServerUrl("https://server-a.example.com")

        assertFalse(store.saveSessionToken("dks_token", ""))
        assertFalse(store.saveSessionToken("dks_token", "   "))
        assertNull(store.currentSessionToken())
    }

    @Test
    fun collectorRetriesAfterTransientIoExceptionSoSubsequentMutatorsComplete() = runBlocking {
        val delegate = newDataStore()
        val failOnce = AtomicBoolean(true)
        val flakyStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                if (failOnce.compareAndSet(true, false)) {
                    throw IOException("transient read failure")
                }
                delegate.data.collect { emit(it) }
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                delegate.updateData(transform)
        }
        val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = EncryptedSessionStore(
                dataStore = flakyStore,
                cipher = FakeTokenCipher(),
                scope = storeScope
            )

            withTimeout(5_000L) {
                store.awaitLoaded()
                store.setServerUrl("https://recovered.example.com")
                assertTrue(store.saveSessionToken("dks_after_io", "https://recovered.example.com"))
            }

            assertEquals("https://recovered.example.com", store.currentServerUrl())
            assertEquals("dks_after_io", store.currentSessionToken())
        } finally {
            storeScope.cancel()
        }
    }

    @Test
    fun originOfAndServerOriginOfNormalizeIpv6BracketsConsistently() {
        assertEquals("https://[::1]:8443", serverOriginOf("https://[::1]:8443/"))
        assertEquals("https://[::1]:443", serverOriginOf("[::1]"))
        assertEquals("https://[::1]", stripDefaultPort("https://[::1]:443/"))
        assertEquals("https://[::1]:8443", stripDefaultPort("https://[::1]:8443/"))
    }
}
