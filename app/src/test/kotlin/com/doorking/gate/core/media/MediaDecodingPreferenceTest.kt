package com.doorking.gate.core.media

import com.doorking.gate.core.auth.StoredAuthState
import com.doorking.gate.fakes.FakeSessionStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDecodingPreferenceTest {

    @Test
    fun hardwareVideoDecodingDefaultsToTrue() {
        assertTrue(StoredAuthState().hardwareVideoDecoding)
        val storage = FakeSessionStorage()
        assertTrue(storage.state.value.hardwareVideoDecoding)
    }

    @Test
    fun togglingHardwareVideoDecodingUpdatesState() = runTest {
        val storage = FakeSessionStorage()
        storage.setHardwareVideoDecoding(false)
        assertFalse(storage.state.value.hardwareVideoDecoding)

        storage.setHardwareVideoDecoding(true)
        assertTrue(storage.state.value.hardwareVideoDecoding)
    }

    @Test
    fun clearSessionTokenPreservesHardwareVideoDecodingPreference() = runTest {
        val storage = FakeSessionStorage(initialToken = "dks_test")
        storage.setHardwareVideoDecoding(false)
        assertFalse(storage.state.value.hardwareVideoDecoding)

        storage.clearSessionToken()
        assertFalse(storage.state.value.hardwareVideoDecoding)

        storage.setServerUrl("https://gate.example.com")
        storage.saveSessionToken("dks_test_2", "https://gate.example.com")
        storage.setHardwareVideoDecoding(true)
        storage.clearSessionToken()
        assertTrue(storage.state.value.hardwareVideoDecoding)
    }
}
