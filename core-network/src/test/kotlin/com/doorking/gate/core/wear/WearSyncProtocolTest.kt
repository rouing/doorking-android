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
            syncedAtMs = 1_764_500_000_000L
        )

        val encoded = WearSyncProtocol.encodeSyncPayload(payload)
        val decoded = WearSyncProtocol.decodeSyncPayload(encoded)

        val actualDecoded = checkNotNull(decoded) { "Expected decoded wear sync payload" }
        assertEquals(payload, actualDecoded)
        assertFalse(actualDecoded.diagnosticsOptIn)
    }

    @Test
    fun roundTripsDiagnosticsOptInTrueAndDefaultsToFalse() {
        val enabledPayload = WearSessionSyncPayload(
            serverUrl = "https://gate.example.com",
            sessionToken = "dks_${"b".repeat(64)}",
            lastGatePhone = "2145550100",
            gateName = "Main Entrance",
            syncedAtMs = 1_764_500_000_000L,
            diagnosticsOptIn = true
        )

        val decodedEnabled = WearSyncProtocol.decodeSyncPayload(
            WearSyncProtocol.encodeSyncPayload(enabledPayload)
        )
        val actualEnabled = checkNotNull(decodedEnabled) { "Expected decoded enabled wear sync payload" }
        assertEquals(enabledPayload, actualEnabled)
        assertTrue(actualEnabled.diagnosticsOptIn)

        val legacyWithoutDiagnostics = """
            {
              "serverUrl": "https://gate.example.com",
              "sessionToken": "dks_legacy_token"
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val decodedLegacy = checkNotNull(WearSyncProtocol.decodeSyncPayload(legacyWithoutDiagnostics)) {
            "Expected decoded legacy wear sync payload"
        }
        assertFalse(decodedLegacy.diagnosticsOptIn)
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
                syncedAtMs = 0L
            ),
            decoded
        )
    }

    @Test
    fun returnsNullOnMalformedOrIncompletePayloads() {
        assertNull(WearSyncProtocol.decodeSyncPayload(ByteArray(0)))
        assertNull(WearSyncProtocol.decodeSyncPayload("not-json".toByteArray(Charsets.UTF_8)))
        assertNull(
            WearSyncProtocol.decodeSyncPayload(
                """{"serverUrl":"","sessionToken":"dks_abc"}""".toByteArray(Charsets.UTF_8)
            )
        )
        assertNull(
            WearSyncProtocol.decodeSyncPayload(
                """{"serverUrl":"https://gate.example.com","sessionToken":""}""".toByteArray(Charsets.UTF_8)
            )
        )
    }

    @Test
    fun encodesAndDecodesSyncErrorWithTrimAndLengthCap() {
        val encoded = WearSyncProtocol.encodeSyncError("  Could not reach server  ")
        assertEquals("Could not reach server", WearSyncProtocol.decodeSyncError(encoded))

        assertNull(WearSyncProtocol.decodeSyncError(ByteArray(0)))
        assertNull(WearSyncProtocol.decodeSyncError("   \n\t  ".toByteArray(Charsets.UTF_8)))

        val longMessage = "x".repeat(250)
        assertEquals(200, WearSyncProtocol.decodeSyncError(WearSyncProtocol.encodeSyncError(longMessage))?.length)
        assertEquals(200, WearSyncProtocol.decodeSyncError(longMessage.toByteArray(Charsets.UTF_8))?.length)
    }

    @Test
    fun roundTripsBiometricLockEnabledAndSignOutTimestamp() {
        val payload = WearSessionSyncPayload(
            serverUrl = "https://gate.example.com",
            sessionToken = "dks_${"c".repeat(64)}",
            biometricLockEnabled = true
        )
        val decoded = checkNotNull(WearSyncProtocol.decodeSyncPayload(WearSyncProtocol.encodeSyncPayload(payload)))
        assertTrue(decoded.biometricLockEnabled)
        assertEquals("biometricLockEnabled", WearSyncProtocol.KEY_BIOMETRIC_LOCK)

        val encodedTs = WearSyncProtocol.encodeSignOutTimestamp(1_764_500_000_123L)
        assertEquals(1_764_500_000_123L, WearSyncProtocol.decodeSignOutTimestamp(encodedTs))
        assertNull(WearSyncProtocol.decodeSignOutTimestamp(ByteArray(0)))
        assertNull(WearSyncProtocol.decodeSignOutTimestamp("bad".toByteArray(Charsets.UTF_8)))
        assertNull(WearSyncProtocol.decodeSignOutTimestamp("-5".toByteArray(Charsets.UTF_8)))
    }
}
