package com.doorking.gate.core.network

object GateRelayFilter {
    // Capabilities bound the relay number, but never grant permission to an unpublished relay.
    fun filter(
        capabilities: GateCapabilities,
        openableRelays: List<Int>,
        candidates: Iterable<Int> = openableRelays,
    ): List<Int> {
        if (openableRelays.isEmpty()) return emptyList()
        if (candidates === openableRelays) return capabilities.filterRelays(openableRelays)
        return capabilities.filterRelays(candidates.asSequence().filter { it in openableRelays }.asIterable())
    }
}
