package com.doorking.gate.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GateProfileHelpersTest {
    @Test
    fun relayFilterIntersectsHardwareBoundsServerAllowlistAndCandidates() {
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(maxRelays = 4)
        val openable = listOf(0, 1, 3, 4)
        assertEquals(listOf(3, 1), GateRelayFilter.filter(caps, openable, listOf(-1, 4, 3, 2, 1, 0)))
        assertEquals(listOf(1, 3), GateRelayFilter.filter(caps, openable))
        assertTrue(GateRelayFilter.filter(caps, emptyList(), listOf(1)).isEmpty())
    }

    @Test
    fun boardProfileDropsOrphanRevisionsButKeepsIndependentMemPlus() {
        assertEquals(BoardProfile(null, null, "N"), normalizeBoardProfile(" ", " C ", " n "))
        assertEquals(BoardProfile("1818", "C", null), normalizeBoardProfile(" 1818 ", " C ", "yes"))
    }
}
