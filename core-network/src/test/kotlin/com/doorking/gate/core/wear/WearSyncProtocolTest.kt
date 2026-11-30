package com.doorking.gate.core.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WearSyncProtocolTest {

    @Test
    fun roundTripsSessionSyncPayload() {
        val payload = WearSessionSyncPayload(
            serverUrl = "https://gate.example.com",
            sessionToken = "dks_${"a".repeat(64)}",
            lastGatePhone = "2145550100",
            gateName = "Main Entrance",
            syncedAtMs = 1_764_500_000_000L,
        )

        val encoded = WearSyncProtocol.encodeSyncPayload(payload)
        val decoded = WearSyncProtocol.decodeSyncPayload(encoded)

        assertEquals(payload, decoded)
        assertFalse(decoded!!.diagnosticsOptIn)
    }

    @Test
    fun roundTripsDiagnosticsOptInTrueAndDefaultsToFalse() {
        val enabledPayload = WearSessionSyncPayload(
            serverUrl = "https://gate.example.com",
            sessionToken = "dks_${"b".repeat(64)}",
            lastGatePhone = "2145550100",
            gateName = "Main Entrance",
            syncedAtMs = 1_764_500_000_000L,
            diagnosticsOptIn = true,
        )

        val decodedEnabled = WearSyncProtocol.decodeSyncPayload(
            WearSyncProtocol.encodeSyncPayload(enabledPayload),
        )
        assertEquals(enabledPayload, decodedEnabled)
        assertTrue(decodedEnabled!!.diagnosticsOptIn)

        val legacyWithoutDiagnostics = """
            {
              "serverUrl": "https://gate.example.com",
              "sessionToken": "dks_legacy_token"
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val decodedLegacy = WearSyncProtocol.decodeSyncPayload(legacyWithoutDiagnostics)
        assertFalse(decodedLegacy!!.diagnosticsOptIn)
    }

    @Test
    fun decodesPayloadWithUnknownFutureFieldsAndDefaults() {
        val raw = """
            {
              "serverUrl": "https://gate.example.com",
              "sessionToken": "dks_test_token_value",
              "futureField": true
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val decoded = WearSyncProtocol.decodeSyncPayload(raw)

        assertEquals(
            WearSessionSyncPayload(
                serverUrl = "https://gate.example.com",
                sessionToken = "dks_test_token_value",
                lastGatePhone = "",
                gateName = "",
                syncedAtMs = 0L,
            ),
            decoded,
        )
    }

    @Test
    fun returnsNullOnMalformedOrIncompletePayloads() {
        assertNull(WearSyncProtocol.decodeSyncPayload(ByteArray(0)))
        assertNull(WearSyncProtocol.decodeSyncPayload("not-json".toByteArray(Charsets.UTF_8)))
        assertNull(
            WearSyncProtocol.decodeSyncPayload(
                """{"serverUrl":"","sessionToken":"dks_abc"}""".toByteArray(Charsets.UTF_8),
            ),
        )
        assertNull(
            WearSyncProtocol.decodeSyncPayload(
                """{"serverUrl":"https://gate.example.com","sessionToken":""}""".toByteArray(Charsets.UTF_8),
            ),
        )
    }
}
