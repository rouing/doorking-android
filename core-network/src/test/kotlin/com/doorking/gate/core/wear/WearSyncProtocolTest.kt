package com.doorking.gate.core.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
