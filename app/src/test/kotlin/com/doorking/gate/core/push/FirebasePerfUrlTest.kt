package com.doorking.gate.core.push

import com.doorking.gate.core.telemetry.TelemetrySanitizer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebasePerfUrlTest {

    @Test
    fun sanitizeApiUrl_scrubsGatePhoneResidentCodeSnapshotAndQuery() {
        assertEquals(
            "https://api.doorking.example/api/gates/:phone/residents/:code",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://gate.example.com/api/gates/5551234567/residents/101?foo=bar"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/portal/gates/:phone/snapshots/:minute/:file",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://gate.example.com/api/portal/gates/5551234567/snapshots/20261129-2210/ch1.mp4?code=101"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/me/biometric-keys/:id",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://gate.example.com/api/me/biometric-keys/key-abc-123#frag"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/portal/gates/:phone/buzz",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://gate.example.com/api/portal/gates/5551234567/buzz"
            )
        )
        assertNull(TelemetrySanitizer.sanitizeApiUrl("https://cdn.example.com/logo.png"))
        assertNull(
            TelemetrySanitizer.sanitizeApiUrl(
                "https://other.example.com/api/gates/5551234567/buzz",
                allowedApiOrigin = "https://gate.example.com"
            )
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
                "entryCode" to "4821"
            )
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
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/5551234567/cameras/live"))
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/5551234567/cameras/live/3"))
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/portal/gates/5551234567/cameras/live"))
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/5551234567/cameras/live/"))
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/5551234567/events"))
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/portal/gates/5551234567/events"))

        assertFalse(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/5551234567/cameras"))
        assertFalse(TelemetrySanitizer.shouldSkipPerfPath("/api/portal/gates/5551234567/buzz"))
        assertFalse(TelemetrySanitizer.shouldSkipPerfPath("/api/portal/gates/5551234567/status"))
    }

    @Test
    fun interceptor_skipsForeignOriginAndLiveCameraChannelUrlsAndSanitizesAllowedOnce() {
        val allowedServer = MockWebServer()
        val foreignServer = MockWebServer()
        allowedServer.start()
        foreignServer.start()
        try {
            val recorded = mutableListOf<Pair<String, String>>()
            val interceptor = FirebasePerfInterceptor(
                appContext = null,
                allowedApiOriginProvider = { allowedServer.url("/").toString().trimEnd('/') },
                isOptedIn = { true },
                metricFactory = { sanitizedUrl, method ->
                    recorded += sanitizedUrl to method
                    null
                }
            )
            val client = OkHttpClient.Builder().addInterceptor(interceptor).build()

            foreignServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
            client.newCall(
                Request.Builder().url(foreignServer.url("/api/gates/5551234567/relays")).build()
            ).execute().close()

            allowedServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
            client.newCall(
                Request.Builder().url(allowedServer.url("/api/gates/5551234567/cameras/live/3")).build()
            ).execute().close()

            allowedServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
            client.newCall(
                Request.Builder().url(allowedServer.url("/api/gates/5551234567/relays?token=secret")).build()
            ).execute().close()

            assertEquals(
                listOf("https://api.doorking.example/api/gates/:phone/relays" to "GET"),
                recorded
            )
        } finally {
            allowedServer.shutdown()
            foreignServer.shutdown()
        }
    }

    @Test
    fun scrubThrowable_redactsSensitiveTokensUrlsAndEmailsWhilePreservingCleanExceptions() {
        val clean = IllegalArgumentException("Invalid relay index")
        assertSame(clean, FirebaseHelper.scrubThrowable(clean))

        val cause = IllegalStateException(
            "Request to https://gate.example.com/api/gates/5551234567/buzz failed for alice@example.com with Bearer secret_token_123"
        )
        val outer = RuntimeException("Auth failed with dks_abcdefgh12345678", cause)
        val scrubbed = FirebaseHelper.scrubThrowable(outer)

        val outerMsg = scrubbed.message.orEmpty()
        assertFalse(outerMsg.contains("dks_abcdefgh12345678"))
        assertTrue(outerMsg.contains("[REDACTED_TOKEN]"))
        assertEquals(outer.stackTrace.toList(), scrubbed.stackTrace.toList())

        val causeMsg = scrubbed.cause?.message.orEmpty()
        assertFalse(causeMsg.contains("gate.example.com"))
        assertFalse(causeMsg.contains("5551234567"))
        assertFalse(causeMsg.contains("alice@example.com"))
        assertFalse(causeMsg.contains("secret_token_123"))
        assertTrue(causeMsg.contains("https://api.doorking.example/api/gates/:phone/buzz"))
        assertTrue(causeMsg.contains("[REDACTED_EMAIL]"))
        assertTrue(causeMsg.contains("Bearer [REDACTED]"))
    }

    @Test
    fun sanitizeAnalyticsParams_collapsesPunctuationConsistentlyWithTelemetrySanitizer() {
        val cleaned = FirebaseHelper.sanitizeAnalyticsParams(
            "gate_buzz",
            mapOf("surface" to "  Quick--Tile! ", "result" to "__Already__Open__")
        )
        assertEquals(mapOf("surface" to "quick_tile", "result" to "already_open"), cleaned)
    }
}
