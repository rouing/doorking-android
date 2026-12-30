package com.doorking.gate.core.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySanitizerTest {

    @Test
    fun sanitizeApiUrlRewritesToSyntheticOriginAndScrubsSensitiveSegments() {
        assertEquals(
            "https://api.doorking.example/api/gates/:phone/residents/:code",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com:8443/api/gates/2145550100/residents/101?token=secret#frag"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/portal/gates/:phone/snapshots/:minute/:file",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com/api/portal/gates/2145550100/snapshots/20261229-1430/ch1.mp4?code=999"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/gates/:phone/cameras/live/:ch",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com/api/gates/2145550100/cameras/live/3?quality=hd"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/me/sso/google/:subject",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com/api/me/sso/google/109876543210987654321"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/bridges/console-auth/:code",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com/api/bridges/console-auth/ABCD-1234"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/me/share-invites/:id/accept",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com/api/me/share-invites/550e8400-e29b-41d4-a716-446655440000/accept"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/gates/:phone/bridges/:id/ota/status",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com/api/gates/2145550100/bridges/0123456789abcdef0123/ota/status"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/admin/bridge-ota/releases/:id",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com/api/admin/bridge-ota/releases/rel-2026-custom"
            )
        )
    }

    @Test
    fun sanitizeApiUrlReturnsNullForNonApiPathsOrDisallowedOrigins() {
        assertNull(TelemetrySanitizer.sanitizeApiUrl("https://cdn.example.com/assets/logo.png"))
        assertNull(TelemetrySanitizer.sanitizeApiUrl("not a url"))
        assertNull(
            TelemetrySanitizer.sanitizeApiUrl(
                "https://other.example.com/api/gates/2145550100/relays",
                allowedApiOrigin = "https://hoa.example.com"
            )
        )
        assertEquals(
            "https://api.doorking.example/api/gates/:phone/relays",
            TelemetrySanitizer.sanitizeApiUrl(
                "https://hoa.example.com:443/api/gates/2145550100/relays",
                allowedApiOrigin = "https://hoa.example.com"
            )
        )
    }

    @Test
    fun sanitizeTraceTokenNormalizesCasePunctuationAndLength() {
        assertEquals("gate_buzz_e2e", TelemetrySanitizer.sanitizeTraceToken("  Gate-Buzz / E2E!  "))
        assertEquals("trimmed", TelemetrySanitizer.sanitizeTraceToken("__trimmed__"))
        assertEquals("a".repeat(32), TelemetrySanitizer.sanitizeTraceToken("a".repeat(50)))
        assertEquals("", TelemetrySanitizer.sanitizeTraceToken("___"))
    }

    @Test
    fun scrubTextRedactsTokensEmailsHostsIpsPhonesAndPreservesClassNames() {
        val raw = "GET https://hoa.example.com/api/gates/2145550100/residents/101?code=4829. " +
            "Bearer eyJhbGciOiJIUzI1NiJ9.abc dkg_secret123 dks_session123 dkm_mcp123 dkr_reset123 " +
            "alice@example.com entryCode=9876 host=mygate.doorking.com ip=192.168.10.22:8443 " +
            "v6=[2001:db8::1]:8443 pub=203.0.113.42 phone=(214) 555-0199 " +
            "err=java.io.IOException at com.doorking.gate.MainActivity"
        val cleaned = TelemetrySanitizer.scrubText(raw)

        assertFalse(cleaned, cleaned.contains("hoa.example.com"))
        assertFalse(cleaned, cleaned.contains("2145550100"))
        assertFalse(cleaned, cleaned.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(cleaned, cleaned.contains("dkg_secret123"))
        assertFalse(cleaned, cleaned.contains("dks_session123"))
        assertFalse(cleaned, cleaned.contains("dkm_mcp123"))
        assertFalse(cleaned, cleaned.contains("dkr_reset123"))
        assertFalse(cleaned, cleaned.contains("alice@example.com"))
        assertFalse(cleaned, cleaned.contains("4829"))
        assertFalse(cleaned, cleaned.contains("9876"))
        assertFalse(cleaned, cleaned.contains("mygate.doorking.com"))
        assertFalse(cleaned, cleaned.contains("192.168.10.22"))
        assertFalse(cleaned, cleaned.contains("2001:db8::1"))
        assertFalse(cleaned, cleaned.contains("203.0.113.42"))
        assertFalse(cleaned, cleaned.contains("555-0199"))

        assertTrue(cleaned, cleaned.contains("https://api.doorking.example/api/gates/:phone/residents/:code."))
        assertTrue(cleaned, cleaned.contains("java.io.IOException"))
        assertTrue(cleaned, cleaned.contains("com.doorking.gate.MainActivity"))
    }

    @Test
    fun scrubThrowableScrubsMessageCauseAndSuppressedAndHandlesCircularCause() {
        val clean = IllegalStateException("Safe message")
        assertSame(clean, TelemetrySanitizer.scrubThrowable(clean))

        val cause = IllegalArgumentException("token=dks_abcdefghijkl failed for bob@example.com")
        val suppressed = RuntimeException("phone 214-555-0188")
        val outer = IllegalStateException("Call to myhoa.example.com failed").apply {
            initCause(cause)
            addSuppressed(suppressed)
        }

        val scrubbed = TelemetrySanitizer.scrubThrowable(outer)
        assertTrue(scrubbed.message.orEmpty().startsWith("java.lang.IllegalStateException:"))
        assertFalse(scrubbed.message.orEmpty().contains("myhoa.example.com"))
        assertNotNull(scrubbed.cause)
        assertFalse(scrubbed.cause?.message.orEmpty().contains("dks_abcdefghijkl"))
        assertFalse(scrubbed.cause?.message.orEmpty().contains("bob@example.com"))
        assertEquals(1, scrubbed.suppressed.size)
        assertFalse(scrubbed.suppressed[0].message.orEmpty().contains("555-0188"))
        assertEquals(outer.stackTrace.size, scrubbed.stackTrace.size)
    }

    @Test
    fun scrubbingUncaughtExceptionHandlerForwardsScrubbedThrowableToCallbackAndDelegate() {
        var delegated: Throwable? = null
        var recorded: Throwable? = null
        val handler = ScrubbingUncaughtExceptionHandler(
            delegate = { _, t -> delegated = t },
            onCrash = { _, t -> recorded = t }
        )

        handler.uncaughtException(
            Thread.currentThread(),
            IllegalStateException("Crash for alice@example.com with dks_secretvalue99")
        )

        assertNotNull(recorded)
        assertSame(recorded, delegated)
        assertFalse(recorded?.message.orEmpty().contains("alice@example.com"))
        assertFalse(recorded?.message.orEmpty().contains("dks_secretvalue99"))
    }

    @Test
    fun scrubTextCoversJsonSecretsAuthCookieIpv4MappedIpv6WsDoorkingAndHosts() {
        val raw = """
            {"entryCode": 4821, "refreshToken":"rt_secret_1", "fcmToken":"fcm_secret_2", "clientSecret":"cs_3", "smtpPass":"sp_4", "access_token":"at_5", "id_token":"it_6", "session_token":"st_7", "smtp_pass":"sp_8", "refresh_token":"rt_9", "fcm_token":"ft_10", "client_secret":"cs_11"}
            Authorization: Basic dXNlcjpzZWNyZXQ=
            Authorization: Digest username="alice", realm="gate", response="abcdef123456"
            Cookie: sid=secret1; csrf=secret2; theme=dark
            mapped=::ffff:192.0.2.1 bracket=[::ffff:198.51.100.7]:8443
            ws=wss://stream.internal.corp/live?token=ws_tok deep=doorking://invite?token=inv_tok&server=https://priv.example
            host=panel.home.arpa other=nas.tailnet.ts.net
            pkg=androidx.navigation3.runtime.NavKey kotlin=kotlin.Unit ok=okhttp3.OkHttpClient ret=retrofit2.HttpException
            file=SessionBootstrapViewModel.kt javaFile=Foo.java
            at custom.obf.Pkg.call(MySource.kt:42)
        """.trimIndent()
        val cleaned = TelemetrySanitizer.scrubText(raw)

        for (secret in listOf(
            "4821", "rt_secret_1", "fcm_secret_2", "cs_3", "sp_4",
            "at_5", "it_6", "st_7", "sp_8", "rt_9", "ft_10", "cs_11",
            "dXNlcjpzZWNyZXQ=", "alice", "abcdef123456",
            "secret1", "secret2", "theme=dark",
            "192.0.2.1", ".0.2.1", "198.51.100.7",
            "stream.internal.corp", "ws_tok", "inv_tok", "priv.example",
            "panel.home.arpa", "nas.tailnet.ts.net"
        )) {
            assertFalse("Leaked '$secret' in:\n$cleaned", cleaned.contains(secret))
        }
        for (kept in listOf(
            "androidx.navigation3.runtime.NavKey",
            "kotlin.Unit",
            "okhttp3.OkHttpClient",
            "retrofit2.HttpException",
            "SessionBootstrapViewModel.kt",
            "Foo.java",
            "at custom.obf.Pkg.call(MySource.kt:42)"
        )) {
            assertTrue("Should keep '$kept' in:\n$cleaned", cleaned.contains(kept))
        }
    }

    @Test
    fun sanitizeApiUrlKeepsLiteralApproveAndShouldSkipPerfPathHandlesLiveChannels() {
        assertEquals(
            "https://api.doorking.example/api/bridge/console-auth/approve",
            TelemetrySanitizer.sanitizeApiUrl("https://hoa.example.com/api/bridge/console-auth/approve")
        )
        assertEquals(
            "https://api.doorking.example/api/bridge/console-auth/:code/approve",
            TelemetrySanitizer.sanitizeApiUrl("https://hoa.example.com/api/bridge/console-auth/ABCD-1234/approve")
        )
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/2145550100/cameras/live/3"))
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/2145550100/cameras/live"))
        assertTrue(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/2145550100/events"))
        assertFalse(TelemetrySanitizer.shouldSkipPerfPath("/api/gates/2145550100/cameras"))
    }

    @Test
    fun scrubbingUncaughtExceptionHandlerFallsBackWhenScrubbingThrows() {
        var delegated: Throwable? = null
        val handler = ScrubbingUncaughtExceptionHandler(
            delegate = { _, t -> delegated = t },
            onCrash = { _, _ -> error("onCrash boom") }
        )
        val hostile = object : RuntimeException("boom") {
            override val message: String
                get() = error("hostile message getter")
        }

        handler.uncaughtException(Thread.currentThread(), hostile)

        assertNotNull(delegated)
        assertTrue(delegated?.message.orEmpty().startsWith("[SCRUB_FAILED:"))
    }

    @Test
    fun scrubTextRedactsWave5Round2ConfirmedLeaksWithoutOverRedactingStatusCodesOrPackages() {
        val raw = """
            Failed connecting to mygate.example.com.
            domain=portal.example.pro
            {"secret": "abc\"escaped_secret_value"}
            {"idToken": "tok_after\"escaped_tok"}
            {"newPassword": "pw_value", "masterCode": "7412"}
            Authorization: Bearer tok1 extra_part
            ipv6=2001:db8::1:192.0.2.1
            statusCode=500 errorCode=busy
            pkgs: com.android.ok okio.Buffer org.json.JSONObject dalvik.system.PathClassLoader libcore.io.ErrnoException
        """.trimIndent()
        val cleaned = TelemetrySanitizer.scrubText(raw)

        for (secret in listOf(
            "mygate.example.com",
            "portal.example.pro",
            "escaped_secret_value",
            "escaped_tok",
            "pw_value",
            "7412",
            "tok1",
            "extra_part",
            "2001:db8::1:192.0.2.1",
            "192.0.2.1"
        )) {
            assertFalse("Leaked '$secret' in:\n$cleaned", cleaned.contains(secret))
        }
        assertTrue(cleaned, cleaned.contains("[REDACTED_HOST]."))
        for (kept in listOf(
            "statusCode=500",
            "errorCode=busy",
            "com.android.ok",
            "okio.Buffer",
            "org.json.JSONObject",
            "dalvik.system.PathClassLoader",
            "libcore.io.ErrnoException"
        )) {
            assertTrue("Should keep '$kept' in:\n$cleaned", cleaned.contains(kept))
        }
    }
}
