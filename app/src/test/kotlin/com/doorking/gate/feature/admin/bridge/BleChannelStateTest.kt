package com.doorking.gate.feature.admin.bridge

import com.doorking.gate.core.network.BridgeBleException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BleChannelStateTest {

    @Test
    fun plainLineNotificationCompletesPendingWaiter() = runTest {
        val state = BleChannelState()
        val waiter = state.expectPlainLine()
        state.onControlNotification("{\"ok\":true}\n".toByteArray(Charsets.UTF_8))
        assertEquals("""{"ok":true}""", waiter.await())
    }

    @Test
    fun closeWithMarksClosedAndFailsPendingWaiter() = runTest {
        val state = BleChannelState()
        val waiter = state.expectPlainLine()
        state.closeWith(BridgeBleException("closed", "closed"))
        assertTrue(state.isClosed)
        assertTrue(waiter.isCancelled)
    }

    @Test
    fun waiterRegisteredAfterCloseFailsImmediately() = runTest {
        val state = BleChannelState()
        val cause = BridgeBleException("closed", "BLE disconnected")
        state.closeWith(cause)

        val plainWaiter = state.expectPlainLine()
        assertTrue(plainWaiter.isCompleted)
        try {
            plainWaiter.await()
            fail("Expected plainWaiter to fail immediately")
        } catch (err: BridgeBleException) {
            assertEquals("BLE disconnected", err.message)
        }

        val sec2Waiter = state.expectSec2Frame(0x01)
        assertTrue(sec2Waiter.isCompleted)
        try {
            sec2Waiter.await()
            fail("Expected sec2Waiter to fail immediately")
        } catch (err: BridgeBleException) {
            assertEquals("BLE disconnected", err.message)
        }
    }
}
