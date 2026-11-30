package com.doorking.gate.core.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebasePerfUrlTest {

    @Test
    fun sanitizePerfUrl_scrubsGatePhoneResidentCodeSnapshotAndQuery() {
        assertEquals(
            "https://gate.example.com/api/gates/:phone/residents/:code",
            FirebaseHelper.sanitizePerfUrl(
                "https://gate.example.com/api/gates/5551234567/residents/101?foo=bar",
            ),
        )
        assertEquals(
            "https://gate.example.com/api/portal/gates/:phone/snapshots/:minute/:file",
            FirebaseHelper.sanitizePerfUrl(
                "https://gate.example.com/api/portal/gates/5551234567/snapshots/20261129-2210/ch1.mp4?code=101",
            ),
        )
        assertEquals(
            "https://gate.example.com/api/me/biometric-keys/:id",
            FirebaseHelper.sanitizePerfUrl(
                "https://gate.example.com/api/me/biometric-keys/key-abc-123#frag",
            ),
        )
        assertEquals(
            "https://gate.example.com/api/portal/gates/:phone/buzz",
            FirebaseHelper.sanitizePerfUrl(
                "https://gate.example.com/api/portal/gates/5551234567/buzz",
            ),
        )
    }

    @Test
    fun sanitizeAnalyticsParams_keepsAllowlistedTokensAndDropsPii() {
        val allowed = FirebaseHelper.sanitizeAnalyticsParams(
            "gate_buzz",
            mapOf(
                "surface" to "Widget",
                "result" to "already_open",
                "phone" to "5551234567",
                "user" to "alice",
                "entryCode" to "4821",
            ),
        )
        assertEquals(mapOf("surface" to "widget", "result" to "already_open"), allowed)
        assertEquals(null, FirebaseHelper.sanitizeAnalyticsParams("unknown_event", mapOf("surface" to "app")))
    }

    @Test
    fun sanitizeTraceToken_normalizesCaseCharactersAndMaxLength() {
        assertEquals("widget", FirebaseHelper.sanitizeTraceToken("Widget"))
        assertEquals("already_open", FirebaseHelper.sanitizeTraceToken("already_open"))
        assertEquals("gate_sync_update", FirebaseHelper.sanitizeTraceToken("  Gate-Sync / Update!  "))
        assertEquals("trimmed_token", FirebaseHelper.sanitizeTraceToken("__trimmed_token__"))
        assertEquals("", FirebaseHelper.sanitizeTraceToken("___"))
        assertEquals("", FirebaseHelper.sanitizeTraceToken("   "))
        assertEquals("a".repeat(32), FirebaseHelper.sanitizeTraceToken("a".repeat(50)))
        assertEquals("a".repeat(31), FirebaseHelper.sanitizeTraceToken("${"a".repeat(31)}-b"))
    }

    @Test
    fun computeDeliveryLagMs_handlesValidLagSkewClampAndInvalidInputs() {
        val now = 1_750_000_000_000L

        // Valid lag
        assertEquals(2_500L, FirebaseHelper.computeDeliveryLagMs((now - 2_500L).toString(), now))
        assertEquals(0L, FirebaseHelper.computeDeliveryLagMs(now.toString(), now))

        // Minor future clock skew (<= 60s) clamps to 0
        assertEquals(0L, FirebaseHelper.computeDeliveryLagMs((now + 15_000L).toString(), now))
        assertEquals(0L, FirebaseHelper.computeDeliveryLagMs((now + 60_000L).toString(), now))

        // Future timestamp beyond 60s skew is rejected
        assertNull(FirebaseHelper.computeDeliveryLagMs((now + 60_001L).toString(), now))

        // Excessive lag clamps at 24h (86,400,000 ms)
        assertEquals(86_400_000L, FirebaseHelper.computeDeliveryLagMs((now - 100_000_000L).toString(), now))

        // Missing, blank, non-numeric, or non-positive values return null
        assertNull(FirebaseHelper.computeDeliveryLagMs(null, now))
        assertNull(FirebaseHelper.computeDeliveryLagMs("", now))
        assertNull(FirebaseHelper.computeDeliveryLagMs("   ", now))
        assertNull(FirebaseHelper.computeDeliveryLagMs("not-a-timestamp", now))
        assertNull(FirebaseHelper.computeDeliveryLagMs("0", now))
        assertNull(FirebaseHelper.computeDeliveryLagMs("-500", now))
    }

    @Test
    fun shouldSkipPerfPath_skipsLiveCameraAndSseStreamsOnly() {
        assertTrue(FirebasePerfInterceptor.shouldSkipPerfPath("/api/gates/5551234567/cameras/live"))
        assertTrue(FirebasePerfInterceptor.shouldSkipPerfPath("/api/portal/gates/5551234567/cameras/live"))
        assertTrue(FirebasePerfInterceptor.shouldSkipPerfPath("/api/gates/5551234567/cameras/live/"))
        assertTrue(FirebasePerfInterceptor.shouldSkipPerfPath("/api/gates/5551234567/events"))
        assertTrue(FirebasePerfInterceptor.shouldSkipPerfPath("/api/portal/gates/5551234567/events"))

        assertFalse(FirebasePerfInterceptor.shouldSkipPerfPath("/api/gates/5551234567/cameras"))
        assertFalse(FirebasePerfInterceptor.shouldSkipPerfPath("/api/portal/gates/5551234567/buzz"))
        assertFalse(FirebasePerfInterceptor.shouldSkipPerfPath("/api/portal/gates/5551234567/status"))
    }

    @Test
    fun scrubThrowable_redactsSensitiveTokensUrlsAndEmailsWhilePreservingCleanExceptions() {
        val clean = IllegalArgumentException("Invalid relay index")
        assertSame(clean, FirebaseHelper.scrubThrowable(clean))

        val cause = IllegalStateException(
            "Request to https://gate.example.com/api/gates/5551234567/buzz failed for alice@example.com with Bearer secret_token_123",
        )
        val outer = RuntimeException("Auth failed with dks_abcdefgh12345678", cause)
        val scrubbed = FirebaseHelper.scrubThrowable(outer)

        val outerMsg = scrubbed.message.orEmpty()
        assertFalse(outerMsg.contains("dks_abcdefgh12345678"))
        assertTrue(outerMsg.contains("[REDACTED_TOKEN]"))
        assertEquals(outer.stackTrace.toList(), scrubbed.stackTrace.toList())

        val causeMsg = scrubbed.cause?.message.orEmpty()
        assertFalse(causeMsg.contains("gate.example.com"))
        assertFalse(causeMsg.contains("alice@example.com"))
        assertFalse(causeMsg.contains("secret_token_123"))
        assertTrue(causeMsg.contains("[REDACTED_URL]"))
        assertTrue(causeMsg.contains("[REDACTED_EMAIL]"))
        assertTrue(causeMsg.contains("Bearer [REDACTED]"))
    }
}
