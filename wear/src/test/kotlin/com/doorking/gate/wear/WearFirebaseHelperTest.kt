package com.doorking.gate.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WearFirebaseHelperTest {

    @Test
    fun sanitizeToken_normalizesCaseCharactersUnderscoresAndMaxLength() {
        assertEquals("wear_widget", WearFirebaseHelper.sanitizeToken("Wear_Widget"))
        assertEquals("already_open", WearFirebaseHelper.sanitizeToken("already_open"))
        assertEquals("gate_buzz_e2e", WearFirebaseHelper.sanitizeToken("  Gate-Buzz / E2E!  "))
        assertEquals("trimmed_token", WearFirebaseHelper.sanitizeToken("__trimmed___token__"))
        assertEquals("", WearFirebaseHelper.sanitizeToken("___"))
        assertEquals("", WearFirebaseHelper.sanitizeToken("   "))
        assertEquals("a".repeat(32), WearFirebaseHelper.sanitizeToken("a".repeat(50)))
        assertEquals("a".repeat(31), WearFirebaseHelper.sanitizeToken("${"a".repeat(31)}-b"))
    }

    @Test
    fun sanitizeUrl_scrubsGatePhoneResidentCodeSnapshotResourceIdAndQuery() {
        assertEquals(
            "https://gate.example.com/api/gates/:phone/residents/:code",
            WearFirebaseHelper.sanitizeUrl(
                "https://gate.example.com/api/gates/5551234567/residents/101?foo=bar",
            ),
        )
        assertEquals(
            "https://gate.example.com/api/portal/gates/:phone/snapshots/:minute/:file",
            WearFirebaseHelper.sanitizeUrl(
                "https://gate.example.com/api/portal/gates/5551234567/snapshots/20261129-2210/ch1.mp4?code=101",
            ),
        )
        assertEquals(
            "https://gate.example.com/api/me/biometric-keys/:id",
            WearFirebaseHelper.sanitizeUrl(
                "https://gate.example.com/api/me/biometric-keys/key-abc-123#frag",
            ),
        )
        assertEquals(
            "https://gate.example.com/api/portal/gates/:phone/buzz",
            WearFirebaseHelper.sanitizeUrl(
                "https://gate.example.com/api/portal/gates/5551234567/buzz",
            ),
        )
        assertEquals(
            "https://gate.example.com/api/gates/:phone/relays",
            WearFirebaseHelper.sanitizeUrl(
                "https://gate.example.com/api/gates/5551234567/relays?refresh=1",
            ),
        )
    }

    @Test
    fun sanitizeAnalyticsParams_keepsAllowlistedGateBuzzParamsAndDropsPii() {
        val allowed = WearFirebaseHelper.sanitizeAnalyticsParams(
            "gate_buzz",
            mapOf(
                "surface" to "Wear-Widget",
                "result" to "Already_Open",
                "phone" to "5551234567",
                "user" to "alice",
                "entryCode" to "4821",
                "unitCode" to "101",
            ),
        )
        assertEquals(
            mapOf("surface" to "wear_widget", "result" to "already_open"),
            allowed,
        )

        val droppedBlank = WearFirebaseHelper.sanitizeAnalyticsParams(
            "gate_buzz",
            mapOf(
                "surface" to "wear_app",
                "result" to "___",
            ),
        )
        assertEquals(mapOf("surface" to "wear_app"), droppedBlank)

        assertNull(
            WearFirebaseHelper.sanitizeAnalyticsParams(
                "unknown_event",
                mapOf("surface" to "wear_app", "result" to "opened"),
            ),
        )
        assertNull(
            WearFirebaseHelper.sanitizeAnalyticsParams(
                "auth_sign_in",
                mapOf("surface" to "wear_app"),
            ),
        )
    }

    @Test
    fun sanitizeErrorText_andScrubThrowable_stripUrlsTokensEmailsAndPhones() {
        val raw = "Failed GET https://gate.example.com/api/gates/2145550100/residents/101?code=4829 " +
            "Bearer abcdef0123456789abcdef0123456789 for alice@example.com phone 214-555-0199 entryCode=9876"
        val cleaned = WearFirebaseHelper.sanitizeErrorText(raw)
        assertFalse(cleaned.contains("2145550100"))
        assertFalse(cleaned.contains("214-555-0199"))
        assertFalse(cleaned.contains("alice@example.com"))
        assertFalse(cleaned.contains("abcdef0123456789"))
        assertFalse(cleaned.contains("4829"))
        assertFalse(cleaned.contains("9876"))
        assertTrue(cleaned.contains("/api/gates/:phone/residents/:code"))

        val rootCause = IllegalArgumentException("token=deadbeef0123456789deadbeef01234567")
        val outer = IllegalStateException("Call to 2145550100 failed for bob@example.com", rootCause)
        val scrubbed = WearFirebaseHelper.scrubThrowable(outer)
        assertTrue(scrubbed.message.orEmpty().startsWith("IllegalStateException:"))
        assertFalse(scrubbed.message.orEmpty().contains("2145550100"))
        assertFalse(scrubbed.message.orEmpty().contains("bob@example.com"))
        assertNotNull(scrubbed.cause)
        assertFalse(scrubbed.cause?.message.orEmpty().contains("deadbeef"))
        assertEquals(outer.stackTrace.size, scrubbed.stackTrace.size)
    }
}
