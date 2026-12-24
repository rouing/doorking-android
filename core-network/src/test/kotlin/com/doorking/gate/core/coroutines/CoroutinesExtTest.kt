package com.doorking.gate.core.coroutines

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CoroutinesExtTest {

    @Test
    fun returnsSuccessOnNormalCompletion() {
        val result = runCatchingNonFatal { "gate-ok" }

        assertTrue(result.isSuccess)
        assertEquals("gate-ok", result.getOrNull())
    }

    @Test
    fun returnsFailureOnNonCancellationExceptions() {
        val illegalState = IllegalStateException("bad state")
        val illegalStateResult = runCatchingNonFatal<Unit> { throw illegalState }

        assertTrue(illegalStateResult.isFailure)
        assertSame(illegalState, illegalStateResult.exceptionOrNull())

        val ioError = IOException("network timeout")
        val ioResult = runCatchingNonFatal<Unit> { throw ioError }

        assertTrue(ioResult.isFailure)
        assertSame(ioError, ioResult.exceptionOrNull())
    }

    @Test
    fun rethrowsCancellationExceptionWithoutCatching() {
        val expected = CancellationException("cancelled")

        try {
            runCatchingNonFatal<Unit> { throw expected }
            fail("Expected CancellationException to be rethrown")
        } catch (actual: CancellationException) {
            assertSame(expected, actual)
        }
    }

    @Test
    fun preservesStructuredConcurrencyWhenSuspendingJobIsCancelled() = runTest {
        var failureHandlerRan = false
        val job = launch {
            runCatchingNonFatal {
                delay(10_000L)
            }.onFailure {
                failureHandlerRan = true
            }
        }

        testScheduler.runCurrent()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(failureHandlerRan)
    }
}
