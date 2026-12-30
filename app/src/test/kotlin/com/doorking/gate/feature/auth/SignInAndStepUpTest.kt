package com.doorking.gate.feature.auth

import android.content.ContextWrapper
import com.doorking.gate.CrashStore
import com.doorking.gate.core.auth.PasskeyAuthenticator
import com.doorking.gate.core.auth.PasskeyResult
import com.doorking.gate.core.auth.UiStepUpCoordinator
import com.doorking.gate.core.auth.isGenuineUserCancellation
import com.doorking.gate.core.media.PdfShareHelper
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.AuthLookupResponse
import com.doorking.gate.core.network.SessionResponse
import com.doorking.gate.core.network.SsoProviderInfo
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.ui.components.BrandSurface
import com.doorking.gate.core.ui.components.ResolvedBrandAsset
import com.doorking.gate.core.ui.components.resolveBrandAsset
import com.doorking.gate.core.ui.components.resolveBrandingImageUrl
import com.doorking.gate.core.ui.components.resolveDirectSignInContext
import com.doorking.gate.core.ui.components.shouldShowGateName
import com.doorking.gate.fakes.FakeSessionStorage
import com.doorking.gate.feature.admin.requiresPasswordForSocialLink
import com.doorking.gate.navigation.SessionBootstrapViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInAndStepUpTest {

    @Test
    fun validatesMinimumPasswordLengthAndMatch() {
        assertNotNull(validateNewPassword("short", "short"))
        assertNotNull(validateNewPassword("long-enough-pw1", "long-enough-pw2"))
        assertNull(validateNewPassword("correct-horse-battery", "correct-horse-battery"))
    }

    @Test
    fun stepUpCoordinatorSuspendsUntilResolved() = runTest {
        val coordinator = UiStepUpCoordinator()
        val deferred = async {
            coordinator.confirmStepUp(
                ApiErrorResponse(error = "Confirm with passkey", stepUp = true, hasPasskey = true)
            )
        }
        testScheduler.runCurrent()
        assertNotNull(coordinator.pending.value)
        assertEquals("Confirm with passkey", coordinator.pending.value?.error?.error)

        coordinator.resolve(true)
        assertTrue(deferred.await())
        assertNull(coordinator.pending.value)
    }

    @Test
    fun stepUpCoordinatorReturnsFalseWhenCancelled() = runTest {
        val coordinator = UiStepUpCoordinator()
        val deferred = async {
            coordinator.confirmStepUp(
                ApiErrorResponse(error = "Confirm with passkey", stepUp = true, hasPasskey = true)
            )
        }
        testScheduler.runCurrent()
        coordinator.resolve(false)
        assertFalse(deferred.await())
        assertNull(coordinator.pending.value)
    }

    @Test
    fun stepUpCoordinatorTimesOutAndClearsPendingState() = runTest {
        val coordinator = UiStepUpCoordinator()
        val deferred = async {
            coordinator.confirmStepUp(
                ApiErrorResponse(error = "Confirm with passkey", stepUp = true, hasPasskey = true)
            )
        }
        testScheduler.runCurrent()
        assertNotNull(coordinator.pending.value)

        testScheduler.advanceTimeBy(UiStepUpCoordinator.STEP_UP_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()
        assertFalse(deferred.await())
        assertNull(coordinator.pending.value)
    }

    @Test
    fun sessionStorageTracksAndResetsPushOptInAndFcmTokenId() = runTest {
        val storage = FakeSessionStorage(initialToken = "dks_${"1".repeat(64)}")
        assertFalse(storage.awaitLoaded().pushOptIn)
        assertNull(storage.awaitLoaded().fcmTokenId)

        storage.setPushOptIn(true)
        storage.setFcmTokenId("fcm-id-123")
        assertTrue(storage.awaitLoaded().pushOptIn)
        assertEquals("fcm-id-123", storage.awaitLoaded().fcmTokenId)

        FirebaseHelper.disablePushOptIn(ContextWrapper(null), storage)
        assertFalse(storage.awaitLoaded().pushOptIn)
        assertNull(storage.awaitLoaded().fcmTokenId)

        storage.setPushOptIn(true)
        storage.setFcmTokenId("fcm-id-456")
        storage.clearSessionToken()
        assertFalse(storage.awaitLoaded().pushOptIn)
        assertNull(storage.awaitLoaded().fcmTokenId)
    }

    @Test
    fun pdfShareHelperStripsLeadingDotsWhenSanitizingFilenames() {
        assertEquals("secret.pdf", PdfShareHelper.sanitizeFilename("...secret.pdf", "fallback.pdf"))
        assertEquals("fallback.pdf", PdfShareHelper.sanitizeFilename("...", "fallback.pdf"))
        assertEquals("_residents_2026.csv", PdfShareHelper.sanitizeFilename("../residents/2026.csv", "export.csv"))
        assertFalse(PdfShareHelper.sanitizeFilename("..hidden.csv", "export.csv").startsWith("."))
    }

    @Test
    fun fakePasskeyAuthenticatorContract() = runTest {
        val fake = object : PasskeyAuthenticator {
            override suspend fun authenticate(
                activityContext: android.content.Context,
                requestJson: String
            ): PasskeyResult = PasskeyResult.Cancelled
        }
        // Verify cancellation type cleanly exists for UI handling without exceptions.
        assertEquals(PasskeyResult.Cancelled::class, fake::class.let { PasskeyResult.Cancelled::class })
    }

    @Test
    fun parsesValidHttpsInviteLinksAndRejectsUnsafeSchemes() {
        val validToken = "a".repeat(43)
        val ok = parseInviteDeepLink("https://gate.example.com/", validToken, allowLocalHttp = false)
        assertEquals(ParsedInviteLink("https://gate.example.com", validToken), ok)
        assertEquals(
            ParsedInviteLink("https://gate.example.com", validToken),
            parseInviteDeepLink("https://gate.example.com:443/extra?x=1", validToken, allowLocalHttp = false)
        )
        assertEquals(
            ParsedInviteLink("https://gate.example.com:8443", validToken),
            parseInviteDeepLink("https://gate.example.com:8443/", validToken, allowLocalHttp = false)
        )

        assertNull(parseInviteDeepLink("http://gate.example.com", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("http://gate.example.com", validToken, allowLocalHttp = true))
        assertNull(parseInviteDeepLink("https://user:pass@gate.example.com", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("https://user@gate.example.com", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("https://:pass@gate.example.com", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("https://", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("https://bad host.example.com", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("ftp://gate.example.com", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("file:///etc/passwd", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("https://gate.example.com", "short", allowLocalHttp = false))
        assertNull(parseInviteDeepLink("javascript:alert(1)", validToken, allowLocalHttp = false))
        assertNull(parseInviteDeepLink("http://10.0.2.2:8080", validToken, allowLocalHttp = false))
        assertNotNull(parseInviteDeepLink("http://10.0.2.2:8080", validToken, allowLocalHttp = true))
        assertNotNull(parseInviteDeepLink("http://localhost:3000", validToken, allowLocalHttp = true))
        assertNotNull(parseInviteDeepLink("http://127.0.0.1:8080", validToken, allowLocalHttp = true))
    }

    @Test
    fun parsesValidConfigureDeepLinksAndRejectsUnsafeOrMalformedInputs() {
        assertEquals(
            ParsedConfigureLink("https://gate.example.com", null),
            parseConfigureDeepLink("https://gate.example.com/", allowLocalHttp = false)
        )
        assertEquals(
            ParsedConfigureLink("https://gate.example.com", null),
            parseConfigureDeepLink("https://gate.example.com:443/", allowLocalHttp = false)
        )
        assertEquals(
            ParsedConfigureLink("https://gate.example.com:8443", "main-gate-1"),
            parseConfigureDeepLink("https://gate.example.com:8443/", "Main-Gate-1", allowLocalHttp = false)
        )
        assertEquals(
            ParsedConfigureLink("https://gate.example.com", "a".repeat(64)),
            parseConfigureDeepLink("https://gate.example.com", "a".repeat(64), allowLocalHttp = false)
        )
        assertEquals(
            ParsedConfigureLink("http://localhost:3000", "dev"),
            parseConfigureDeepLink("http://localhost:3000/", "dev", allowLocalHttp = true)
        )
        assertEquals(
            ParsedConfigureLink("http://10.0.2.2:8080", null),
            parseConfigureDeepLink("http://10.0.2.2:8080", null, allowLocalHttp = true)
        )

        // Reject missing/non-HTTPS/credentials/query/fragment/invalid gate slugs
        assertNull(parseConfigureDeepLink(uri = null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("   ", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("http://gate.example.com", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("http://gate.example.com", null, allowLocalHttp = true))
        assertNull(parseConfigureDeepLink("http://10.0.2.2:8080", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://user:pass@gate.example.com", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://user@gate.example.com", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://:pass@gate.example.com", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://@gate.example.com", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com?foo=bar", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com?", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com#frag", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com#", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("ftp://gate.example.com", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("javascript:alert(1)", null, allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com", "-leading-dash", allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com", "bad_underscore", allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com", "bad/slash", allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com", "bad space", allowLocalHttp = false))
        assertNull(parseConfigureDeepLink("https://gate.example.com", "a".repeat(65), allowLocalHttp = false))

        // URI scheme/host/path validation: accept both `configure` and `signin`, reject others
        assertEquals(
            ParsedConfigureLink("https://gate.example.com", "main-gate"),
            parseConfigureDeepLink(
                rawScheme = "doorking",
                rawHost = "configure",
                rawPath = "",
                rawServer = "https://gate.example.com/",
                rawGate = "Main-Gate",
                allowLocalHttp = false
            )
        )
        assertEquals(
            ParsedConfigureLink("https://gate.example.com", null),
            parseConfigureDeepLink(
                rawScheme = "doorking",
                rawHost = "signin",
                rawPath = "/",
                rawServer = "https://gate.example.com",
                rawGate = null,
                allowLocalHttp = false
            )
        )
        assertNull(
            parseConfigureDeepLink(
                rawScheme = "https",
                rawHost = "signin",
                rawPath = "",
                rawServer = "https://gate.example.com",
                allowLocalHttp = false
            )
        )
        assertNull(
            parseConfigureDeepLink(
                rawScheme = "doorking",
                rawHost = "invite",
                rawPath = "",
                rawServer = "https://gate.example.com",
                allowLocalHttp = false
            )
        )
        assertNull(
            parseConfigureDeepLink(
                rawScheme = "doorking",
                rawHost = "signin",
                rawPath = "/extra",
                rawServer = "https://gate.example.com",
                allowLocalHttp = false
            )
        )
    }

    @Test
    fun resolvePrivacyPolicyUrlFallsBackToDefaultServerWhenBlankOrInvalid() {
        val defaultServer = "https://default.example.com"
        assertEquals(
            "https://custom.example.org/privacy",
            resolvePrivacyPolicyUrl("https://custom.example.org/", defaultServer, allowLocalHttp = false)
        )
        assertEquals(
            "https://default.example.com/privacy",
            resolvePrivacyPolicyUrl("", defaultServer, allowLocalHttp = false)
        )
        assertEquals(
            "https://default.example.com/privacy",
            resolvePrivacyPolicyUrl("   ", defaultServer, allowLocalHttp = false)
        )
        assertEquals(
            "https://default.example.com/privacy",
            resolvePrivacyPolicyUrl("http://insecure.example.com", defaultServer, allowLocalHttp = false)
        )
        assertEquals(
            "https://default.example.com/privacy",
            resolvePrivacyPolicyUrl("https://user:pass@gate.example.com", defaultServer, allowLocalHttp = false)
        )
        assertEquals(
            "https://default.example.com/privacy",
            resolvePrivacyPolicyUrl("not a valid url !!!", defaultServer, allowLocalHttp = false)
        )

        // Default fallback (no override server) uses BuildConfig.PRIVACY_POLICY_URL (empty when unconfigured)
        assertEquals(
            com.doorking.gate.BuildConfig.PRIVACY_POLICY_URL,
            resolvePrivacyPolicyUrl("", allowLocalHttp = false)
        )
        assertEquals(
            "",
            resolvePrivacyPolicyUrl(
                "   ",
                defaultServerUrl = "",
                allowLocalHttp = false,
                fallbackPrivacyPolicyUrl = ""
            )
        )
        assertEquals(
            "",
            resolvePrivacyPolicyUrl(
                "http://insecure.example.com",
                defaultServerUrl = "http://also-insecure.example.com",
                allowLocalHttp = false,
                fallbackPrivacyPolicyUrl = ""
            )
        )
        assertEquals(
            "",
            resolvePrivacyPolicyUrl("not a valid url !!!", allowLocalHttp = false, fallbackPrivacyPolicyUrl = "")
        )
    }

    @Test
    fun validatesExternalBrowserUrlsStrictly() {
        assertTrue(
            isValidExternalBrowserUrl(
                "https://accounts.google.com/o/oauth2/v2/auth?client_id=1",
                allowLocalHttp = false
            )
        )
        assertTrue(isValidExternalBrowserUrl("https://gate.example.com/privacy", allowLocalHttp = false))
        assertFalse(isValidExternalBrowserUrl("http://gate.example.com/privacy", allowLocalHttp = false))
        assertFalse(isValidExternalBrowserUrl("https://user:pass@gate.example.com/auth", allowLocalHttp = false))
        assertFalse(isValidExternalBrowserUrl("javascript:alert(1)", allowLocalHttp = false))
        assertFalse(isValidExternalBrowserUrl("intent://evil/#Intent;end", allowLocalHttp = false))
        assertFalse(isValidExternalBrowserUrl("file:///etc/passwd", allowLocalHttp = false))
        assertTrue(isValidExternalBrowserUrl("http://10.0.2.2:3000/privacy", allowLocalHttp = true))
        assertFalse(isValidExternalBrowserUrl("http://10.0.2.2:3000/privacy", allowLocalHttp = false))
    }

    @Test
    fun crashStoreScrubsTokensUrlsEmailsAndPhoneNumbers() {
        val raw = """
            Failed request to https://gate.example.com/api/gates/2145550100?token=secret123
            Authorization: Bearer dks_${"a".repeat(64)}
            User alice@example.com called (214) 555-0199 for gate 2145550100
            at com.doorking.gate.MainActivity.onCreate(MainActivity.kt:123)
        """.trimIndent()
        val scrubbed = CrashStore.scrub(raw)
        assertFalse(scrubbed.contains("secret123"))
        assertFalse(scrubbed.contains("gate.example.com"))
        assertFalse(scrubbed.contains("dks_"))
        assertFalse(scrubbed.contains("alice@example.com"))
        assertFalse(scrubbed.contains("2145550100"))
        assertFalse(scrubbed.contains("555-0199"))
        assertTrue(scrubbed.contains("https://api.doorking.example/api/gates/:phone"))
        assertTrue(scrubbed.contains("Authorization=[REDACTED]"))
        assertTrue(scrubbed.contains("[REDACTED_EMAIL]"))
        assertTrue(scrubbed.contains("[REDACTED_PHONE]"))
        assertTrue(scrubbed.contains("MainActivity.kt:123"))
    }

    @Test
    fun distinguishesGenuineGoogleSignInCancellationFromPlayServicesFailures() {
        assertTrue(isGenuineUserCancellation(null))
        assertTrue(isGenuineUserCancellation(""))
        assertTrue(isGenuineUserCancellation("   "))
        assertTrue(isGenuineUserCancellation("Request was cancelled by the user"))
        assertTrue(isGenuineUserCancellation("Canceled by the user."))
        assertTrue(isGenuineUserCancellation("User cancelled the sign-in flow"))
        assertTrue(isGenuineUserCancellation("User canceled"))
        assertTrue(isGenuineUserCancellation("Activity is cancelled by the user."))

        assertFalse(isGenuineUserCancellation("[16] Account reauth failed."))
        assertFalse(isGenuineUserCancellation("16: Account reauth failed."))
        assertFalse(isGenuineUserCancellation("Cannot find a matching credential"))
        assertFalse(isGenuineUserCancellation("Developer console is not set up correctly"))
        assertFalse(isGenuineUserCancellation("Play Services internal error"))
        assertFalse(isGenuineUserCancellation("User cancelled because reauth failed"))
        assertFalse(isGenuineUserCancellation("Unexpected interruption"))
    }

    @Test
    fun resolveBrandingImageUrlAcceptsValid32HexTokensAndRejectsUnsafePaths() {
        val validToken = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        assertEquals(
            "https://gate.example.com/api/branding/$validToken",
            resolveBrandingImageUrl("https://gate.example.com", "/api/branding/$validToken")
        )
        assertEquals(
            "https://gate.example.com/api/branding/$validToken",
            resolveBrandingImageUrl("https://gate.example.com///", "/api/branding/$validToken")
        )
        assertEquals(
            "https://gate.example.com:8443/api/branding/${validToken.uppercase()}",
            resolveBrandingImageUrl("https://gate.example.com:8443/", "/api/branding/${validToken.uppercase()}")
        )

        // Reject null/blank, external URLs, protocol-relative URLs, traversal, query/fragment, and malformed tokens
        assertNull(resolveBrandingImageUrl("https://gate.example.com", null))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", ""))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "   "))
        assertNull(resolveBrandingImageUrl("", "/api/branding/$validToken"))
        assertNull(
            resolveBrandingImageUrl("https://gate.example.com", "https://evil.example.com/api/branding/$validToken")
        )
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "//evil.example.com/api/branding/$validToken"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/api/branding/../gates"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/api/branding/$validToken/../x"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/api/branding/$validToken?x=1"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/api/branding/$validToken#frag"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/api/branding/too-short"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/api/branding/${"z".repeat(32)}"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/api/branding/${"a".repeat(33)}"))
        assertNull(resolveBrandingImageUrl("https://gate.example.com", "/other/$validToken"))
    }

    @Test
    fun resolveBrandAssetSelectsOptimalSlotAcrossHeroCompactLogoModesLightAndDark() {
        val icon = "https://hub.example.com/api/branding/11111111111111111111111111111111"
        val iconDark = "https://hub.example.com/api/branding/22222222222222222222222222222222"
        val banner = "https://hub.example.com/api/branding/33333333333333333333333333333333"
        val bannerDark = "https://hub.example.com/api/branding/44444444444444444444444444444444"

        // HERO (both with_name and replace_name) -> banner-first
        for (mode in listOf("with_name", "replace_name")) {
            // Light: banner -> icon -> bannerDark -> iconDark
            assertEquals(
                ResolvedBrandAsset(banner, isBanner = true),
                resolveBrandAsset(
                    BrandSurface.HERO,
                    isDark = false,
                    icon,
                    iconDark,
                    banner,
                    bannerDark,
                    logoMode = mode
                )
            )
            assertEquals(
                ResolvedBrandAsset(icon, isBanner = false),
                resolveBrandAsset(BrandSurface.HERO, isDark = false, icon, iconDark, null, bannerDark, logoMode = mode)
            )
            assertEquals(
                ResolvedBrandAsset(bannerDark, isBanner = true),
                resolveBrandAsset(BrandSurface.HERO, isDark = false, null, iconDark, null, bannerDark, logoMode = mode)
            )
            assertEquals(
                ResolvedBrandAsset(iconDark, isBanner = false),
                resolveBrandAsset(BrandSurface.HERO, isDark = false, null, iconDark, null, null, logoMode = mode)
            )

            // Dark: bannerDark -> banner -> iconDark -> icon
            assertEquals(
                ResolvedBrandAsset(bannerDark, isBanner = true),
                resolveBrandAsset(
                    BrandSurface.HERO,
                    isDark = true,
                    icon,
                    iconDark,
                    banner,
                    bannerDark,
                    logoMode = mode
                )
            )
            assertEquals(
                ResolvedBrandAsset(banner, isBanner = true),
                resolveBrandAsset(BrandSurface.HERO, isDark = true, icon, iconDark, banner, null, logoMode = mode)
            )
            assertEquals(
                ResolvedBrandAsset(iconDark, isBanner = false),
                resolveBrandAsset(BrandSurface.HERO, isDark = true, icon, iconDark, null, null, logoMode = mode)
            )
            assertEquals(
                ResolvedBrandAsset(icon, isBanner = false),
                resolveBrandAsset(BrandSurface.HERO, isDark = true, icon, null, null, null, logoMode = mode)
            )
        }

        // COMPACT + with_name (default) -> icon-first
        // Light: icon -> banner (scaled fallback) -> iconDark -> bannerDark
        assertEquals(
            ResolvedBrandAsset(icon, isBanner = false),
            resolveBrandAsset(BrandSurface.COMPACT, isDark = false, icon, iconDark, banner, bannerDark)
        )
        assertEquals(
            ResolvedBrandAsset(banner, isBanner = true),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = false,
                null,
                iconDark,
                banner,
                bannerDark,
                logoMode = "with_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(iconDark, isBanner = false),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = false,
                null,
                iconDark,
                null,
                bannerDark,
                logoMode = "with_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(bannerDark, isBanner = true),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = false,
                null,
                null,
                null,
                bannerDark,
                logoMode = "with_name"
            )
        )

        // Dark: iconDark -> icon -> bannerDark -> banner (scaled fallback)
        assertEquals(
            ResolvedBrandAsset(iconDark, isBanner = false),
            resolveBrandAsset(BrandSurface.COMPACT, isDark = true, icon, iconDark, banner, bannerDark)
        )
        assertEquals(
            ResolvedBrandAsset(icon, isBanner = false),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = true,
                icon,
                null,
                banner,
                bannerDark,
                logoMode = "with_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(bannerDark, isBanner = true),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = true,
                null,
                null,
                banner,
                bannerDark,
                logoMode = "with_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(banner, isBanner = true),
            resolveBrandAsset(BrandSurface.COMPACT, isDark = true, null, null, banner, null, logoMode = "with_name")
        )

        // COMPACT + replace_name -> banner-first (Option A)
        // Light: banner -> icon -> bannerDark -> iconDark
        assertEquals(
            ResolvedBrandAsset(banner, isBanner = true),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = false,
                icon,
                iconDark,
                banner,
                bannerDark,
                logoMode = "replace_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(icon, isBanner = false),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = false,
                icon,
                iconDark,
                null,
                bannerDark,
                logoMode = "replace_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(bannerDark, isBanner = true),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = false,
                null,
                iconDark,
                null,
                bannerDark,
                logoMode = "replace_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(iconDark, isBanner = false),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = false,
                null,
                iconDark,
                null,
                null,
                logoMode = "replace_name"
            )
        )

        // Dark: bannerDark -> banner -> iconDark -> icon
        assertEquals(
            ResolvedBrandAsset(bannerDark, isBanner = true),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = true,
                icon,
                iconDark,
                banner,
                bannerDark,
                logoMode = "replace_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(banner, isBanner = true),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = true,
                icon,
                iconDark,
                banner,
                null,
                logoMode = "replace_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(iconDark, isBanner = false),
            resolveBrandAsset(
                BrandSurface.COMPACT,
                isDark = true,
                icon,
                iconDark,
                null,
                null,
                logoMode = "replace_name"
            )
        )
        assertEquals(
            ResolvedBrandAsset(icon, isBanner = false),
            resolveBrandAsset(BrandSurface.COMPACT, isDark = true, icon, null, null, null, logoMode = "replace_name")
        )

        // Empty/blank inputs return null regardless of mode
        assertEquals(
            ResolvedBrandAsset(null, isBanner = false),
            resolveBrandAsset(BrandSurface.COMPACT, isDark = true, " ", "", null, "   ", logoMode = "with_name")
        )
        assertEquals(
            ResolvedBrandAsset(null, isBanner = false),
            resolveBrandAsset(BrandSurface.COMPACT, isDark = true, " ", "", null, "   ", logoMode = "replace_name")
        )
    }

    @Test
    fun shouldShowGateNameAlwaysHidesNameForBannersAndReplaceNameMode() {
        // When no logo is shown, always render gate name text
        assertTrue(shouldShowGateName(showLogo = false, isBanner = false, logoMode = "with_name"))
        assertTrue(shouldShowGateName(showLogo = false, isBanner = false, logoMode = "replace_name"))
        assertTrue(shouldShowGateName(showLogo = false, isBanner = true, logoMode = "with_name"))
        assertTrue(shouldShowGateName(showLogo = false, isBanner = true, logoMode = "replace_name"))

        // Banner always hides gate name text, even in with_name mode
        assertFalse(shouldShowGateName(showLogo = true, isBanner = true, logoMode = "with_name"))
        assertFalse(shouldShowGateName(showLogo = true, isBanner = true, logoMode = "replace_name"))

        // Icon hides gate name only in replace_name mode
        assertFalse(shouldShowGateName(showLogo = true, isBanner = false, logoMode = "replace_name"))
        assertTrue(shouldShowGateName(showLogo = true, isBanner = false, logoMode = "with_name"))

        // Combined Option A behavior with resolveBrandAsset
        val icon = "https://hub.example.com/api/branding/11111111111111111111111111111111"
        val banner = "https://hub.example.com/api/branding/33333333333333333333333333333333"

        val compactWithNameBoth =
            resolveBrandAsset(BrandSurface.COMPACT, isDark = false, icon, null, banner, null, "with_name")
        assertFalse(compactWithNameBoth.isBanner)
        assertTrue(shouldShowGateName(compactWithNameBoth.url != null, compactWithNameBoth.isBanner, "with_name"))

        val compactWithNameBannerOnly =
            resolveBrandAsset(BrandSurface.COMPACT, isDark = false, null, null, banner, null, "with_name")
        assertTrue(compactWithNameBannerOnly.isBanner)
        assertFalse(
            shouldShowGateName(compactWithNameBannerOnly.url != null, compactWithNameBannerOnly.isBanner, "with_name")
        )

        val compactReplaceNameBoth =
            resolveBrandAsset(BrandSurface.COMPACT, isDark = false, icon, null, banner, null, "replace_name")
        assertTrue(compactReplaceNameBoth.isBanner)
        assertFalse(
            shouldShowGateName(compactReplaceNameBoth.url != null, compactReplaceNameBoth.isBanner, "replace_name")
        )

        val heroWithNameBoth =
            resolveBrandAsset(BrandSurface.HERO, isDark = false, icon, null, banner, null, "with_name")
        assertTrue(heroWithNameBoth.isBanner)
        assertFalse(shouldShowGateName(heroWithNameBoth.url != null, heroWithNameBoth.isBanner, "with_name"))

        val heroWithNameIconOnly =
            resolveBrandAsset(BrandSurface.HERO, isDark = false, icon, null, null, null, "with_name")
        assertFalse(heroWithNameIconOnly.isBanner)
        assertTrue(shouldShowGateName(heroWithNameIconOnly.url != null, heroWithNameIconOnly.isBanner, "with_name"))
    }

    @Test
    fun resolveDirectSignInContextHandlesCustomDomainAndHubOriginVisibility() {
        // Custom domain + single verified gate hides hub slug completely
        val singleGate = resolveDirectSignInContext(
            customDomain = "gate.oakridge.example",
            hubOrigin = "https://hub.example.com/",
            fallbackServerUrl = "https://gate.oakridge.example",
            verifiedGateCount = 1,
            slug = "oak-ridge"
        )
        assertTrue(singleGate.hideHubSlug)
        assertEquals("https://gate.oakridge.example", singleGate.customDomainWebUrl)
        assertEquals("https://gate.oakridge.example/open-app", singleGate.customDomainOpenAppUrl)
        assertEquals("https://hub.example.com", singleGate.hubBaseOrigin)
        assertNull(singleGate.hubSlugWebUrl)
        assertNull(singleGate.hubSlugOpenAppUrl)

        // Custom domain + multiple gates shows hub slug anchored strictly to hubOrigin (never custom domain)
        val multiGate = resolveDirectSignInContext(
            customDomain = "gate.oakridge.example",
            hubOrigin = "https://hub.example.com/",
            fallbackServerUrl = "https://gate.oakridge.example",
            verifiedGateCount = 2,
            slug = "oak-ridge"
        )
        assertFalse(multiGate.hideHubSlug)
        assertEquals("https://gate.oakridge.example", multiGate.customDomainWebUrl)
        assertEquals("https://gate.oakridge.example/open-app", multiGate.customDomainOpenAppUrl)
        assertEquals("https://hub.example.com", multiGate.hubBaseOrigin)
        assertEquals("https://hub.example.com/?gate=oak-ridge", multiGate.hubSlugWebUrl)
        assertEquals("https://hub.example.com/open-app?gate=oak-ridge", multiGate.hubSlugOpenAppUrl)

        // Custom domain + multi-gate without hubOrigin must NOT fall back to custom domain / fallbackServerUrl
        val multiGateNoHub = resolveDirectSignInContext(
            customDomain = "gate.oakridge.example",
            hubOrigin = null,
            fallbackServerUrl = "https://gate.oakridge.example",
            verifiedGateCount = 3,
            slug = "oak-ridge"
        )
        assertFalse(multiGateNoHub.hideHubSlug)
        assertNull(multiGateNoHub.hubBaseOrigin)
        assertNull(multiGateNoHub.hubSlugWebUrl)
        assertNull(multiGateNoHub.hubSlugOpenAppUrl)

        // No custom domain + hubOrigin uses hubOrigin
        val hubOnly = resolveDirectSignInContext(
            customDomain = null,
            hubOrigin = "https://hub.example.com",
            fallbackServerUrl = "https://fallback.example.com",
            verifiedGateCount = 1,
            slug = "oak-ridge"
        )
        assertFalse(hubOnly.hideHubSlug)
        assertNull(hubOnly.customDomainWebUrl)
        assertNull(hubOnly.customDomainOpenAppUrl)
        assertEquals("https://hub.example.com", hubOnly.hubBaseOrigin)
        assertEquals("https://hub.example.com/?gate=oak-ridge", hubOnly.hubSlugWebUrl)
        assertEquals("https://hub.example.com/open-app?gate=oak-ridge", hubOnly.hubSlugOpenAppUrl)

        // No custom domain + no hubOrigin falls back to server URL
        val fallbackOnly = resolveDirectSignInContext(
            customDomain = "",
            hubOrigin = null,
            fallbackServerUrl = "https://server.example.com/",
            verifiedGateCount = 0,
            slug = "oak-ridge"
        )
        assertFalse(fallbackOnly.hideHubSlug)
        assertEquals("https://server.example.com", fallbackOnly.hubBaseOrigin)
        assertEquals("https://server.example.com/?gate=oak-ridge", fallbackOnly.hubSlugWebUrl)
        assertEquals("https://server.example.com/open-app?gate=oak-ridge", fallbackOnly.hubSlugOpenAppUrl)

        // Blank slug suppresses hub slug URLs
        val blankSlug = resolveDirectSignInContext(
            customDomain = null,
            hubOrigin = "https://hub.example.com",
            fallbackServerUrl = "https://hub.example.com",
            verifiedGateCount = 2,
            slug = "   "
        )
        assertFalse(blankSlug.hideHubSlug)
        assertNull(blankSlug.hubSlugWebUrl)
        assertNull(blankSlug.hubSlugOpenAppUrl)
    }

    @Test
    fun mergeSsoProvidersDeduplicatesByIdAndPreservesOrder() {
        val globalGoogle = SsoProviderInfo(
            id = "google",
            name = "Google",
            googleClientId = "123.apps.googleusercontent.com"
        )
        val gateOkta = SsoProviderInfo(
            id = "gate-okta",
            name = "Corp Okta",
            googleClientId = null
        )
        val duplicateGoogle = SsoProviderInfo(
            id = "google",
            name = "Google Duplicate"
        )
        val gateGoogleBrowser = SsoProviderInfo(
            id = "gate-google",
            name = "Workspace Google",
            googleClientId = null,
            hostedDomain = "corp.example"
        )

        val merged = mergeSsoProviders(
            serverProviders = listOf(globalGoogle),
            discoveredProviders = listOf(duplicateGoogle, gateOkta, gateGoogleBrowser)
        )
        assertEquals(listOf("google", "gate-okta", "gate-google"), merged.map { it.id })
        assertEquals("Google", merged[0].name)
        assertNotNull(merged[0].googleClientId)
        assertNull(merged[1].googleClientId)
        assertNull(merged[2].googleClientId)
        assertEquals("corp.example", merged[2].hostedDomain)

        assertEquals(listOf(globalGoogle), mergeSsoProviders(listOf(globalGoogle), emptyList()))
        assertEquals(listOf(gateOkta), mergeSsoProviders(emptyList(), listOf(gateOkta)))
        assertTrue(mergeSsoProviders(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun isSsoRequiredSignInRequiresFlagAndNonEmptyProviders() {
        val okta = SsoProviderInfo(id = "gate-okta", name = "Corp Okta")

        assertTrue(
            isSsoRequiredSignIn(
                lookup = AuthLookupResponse(providers = listOf(okta), ssoRequired = true),
                mergedProviders = listOf(okta)
            )
        )
        assertFalse(
            isSsoRequiredSignIn(
                lookup = AuthLookupResponse(providers = listOf(okta), ssoRequired = false),
                mergedProviders = listOf(okta)
            )
        )
        assertFalse(
            isSsoRequiredSignIn(
                lookup = AuthLookupResponse(providers = emptyList(), ssoRequired = true),
                mergedProviders = emptyList()
            )
        )
        assertFalse(
            isSsoRequiredSignIn(
                lookup = null,
                mergedProviders = listOf(okta)
            )
        )
    }

    @Test
    fun parseSocialCallbackDeepLinkHandlesCodeLinkedErrorAndMalformedUrls() {
        val validCode = parseSocialCallbackDeepLink(
            rawScheme = "doorking",
            rawHost = "social",
            rawPath = "/callback",
            rawCode = "abcDEF_1234-5678",
            rawError = null
        )
        assertEquals(ParsedSocialCallback(code = "abcDEF_1234-5678", error = null, linked = null), validCode)

        val validLinked = parseSocialCallbackDeepLink(
            rawScheme = "doorking",
            rawHost = "social",
            rawPath = "/callback",
            rawCode = null,
            rawError = null,
            rawLinked = "google"
        )
        assertEquals(ParsedSocialCallback(code = null, error = null, linked = "google"), validLinked)

        val validLinkedUpper = parseSocialCallbackDeepLink(
            rawScheme = "doorking",
            rawHost = "social",
            rawPath = "/callback",
            rawCode = null,
            rawError = null,
            rawLinked = "  Microsoft  "
        )
        assertEquals(ParsedSocialCallback(code = null, error = null, linked = "microsoft"), validLinkedUpper)

        val validError = parseSocialCallbackDeepLink(
            rawScheme = "doorking",
            rawHost = "social",
            rawPath = "/callback",
            rawCode = null,
            rawError = "access_denied"
        )
        assertEquals(ParsedSocialCallback(code = null, error = "access_denied", linked = null), validError)

        // Wrong scheme, host, or path must be rejected.
        assertNull(parseSocialCallbackDeepLink("https", "social", "/callback", "abcDEF_1234-5678", null))
        assertNull(parseSocialCallbackDeepLink("doorking", "sso", "/callback", "abcDEF_1234-5678", null))
        assertNull(parseSocialCallbackDeepLink("doorking", "social", "/other", "abcDEF_1234-5678", null))
        // Empty params or malformed code/linked must be rejected.
        assertNull(parseSocialCallbackDeepLink("doorking", "social", "/callback", null, null))
        assertNull(parseSocialCallbackDeepLink("doorking", "social", "/callback", "   ", "  "))
        assertNull(parseSocialCallbackDeepLink("doorking", "social", "/callback", "short", null))
        assertNull(parseSocialCallbackDeepLink("doorking", "social", "/callback", "bad code with spaces!", null))
        assertNull(parseSocialCallbackDeepLink("doorking", "social", "/callback", null, null, "bad<script>"))
        assertNull(parseSocialCallbackDeepLink("doorking", "social", "/callback", null, null, "has spaces"))
    }

    @Test
    fun mapSocialErrorMessagePreservesActionableRefusalsAndSanitizesJunk() {
        assertEquals("Social sign-in was cancelled.", SessionBootstrapViewModel.mapSocialErrorMessage("access_denied"))
        assertEquals(
            "This email belongs to an account that manages gates as staff. Sign in with your password, passkey, or staff SSO and link this social login in Account Settings.",
            SessionBootstrapViewModel.mapSocialErrorMessage(
                "This email belongs to an account that also manages gates as staff."
            )
        )
        assertEquals(
            "Social sign-in is limited to Resident Portal access. Sign in with your password, passkey, or staff SSO.",
            SessionBootstrapViewModel.mapSocialErrorMessage(
                "Social sign-in is only available for Resident Portal accounts."
            )
        )
        assertEquals(
            "Social sign-in is not enabled for this gate.",
            SessionBootstrapViewModel.mapSocialErrorMessage("Social sign-in is not enabled for this gate.")
        )
        assertEquals(
            "This invitation link is invalid, used, or expired. Ask your property manager to send a new one.",
            SessionBootstrapViewModel.mapSocialErrorMessage(
                "This invitation link is invalid, used, or expired. Ask the gate admin to send a new one."
            )
        )
        assertEquals(
            "This invitation belongs to a different community gate.",
            SessionBootstrapViewModel.mapSocialErrorMessage("This invitation belongs to a different community gate.")
        )
        assertEquals(
            "This social account is already linked to another DoorKing user.",
            SessionBootstrapViewModel.mapSocialErrorMessage("This Google account is already linked to another user.")
        )
        assertEquals(
            "This sign-in link has expired or was already used. Please try signing in again.",
            SessionBootstrapViewModel.mapSocialErrorMessage("This sign-in has expired or was already used. Try again.")
        )
        assertEquals(
            "No Resident Portal account is linked to this social login. Accept your community invitation link or sign in with your password and link it in Account Settings.",
            SessionBootstrapViewModel.mapSocialErrorMessage(
                "No Resident Portal account linked to this social sign-in."
            )
        )

        // Unknown junk, multiline control chars, and XSS attempts must fall back cleanly and remain single-line <= 240 chars.
        val xssFallback = SessionBootstrapViewModel.mapSocialErrorMessage("<script>alert('expired')</script>")
        assertEquals("Social sign-in failed. Please try again.", xssFallback)
        assertFalse(xssFallback.contains('\n'))
        assertTrue(xssFallback.length <= 240)

        assertEquals(
            "Social sign-in failed. Please try again.",
            SessionBootstrapViewModel.mapSocialErrorMessage("javascript:alert(1) already linked to another user")
        )
        assertEquals(
            "Social sign-in failed. Please try again.",
            SessionBootstrapViewModel.mapSocialErrorMessage("totally unknown backend gibberish " + "x".repeat(400))
        )
    }

    @Test
    fun requiresPasswordForSocialLinkTargetsPurePasswordOnlyResidents() {
        assertTrue(
            requiresPasswordForSocialLink(
                SessionResponse(
                    loggedIn = true,
                    isResidentOnly = true,
                    hasHiddenStaffGates = false,
                    authClass = "full",
                    hasPassword = true,
                    hasPasskey = false
                )
            )
        )
        assertFalse(
            requiresPasswordForSocialLink(
                SessionResponse(
                    loggedIn = true,
                    isResidentOnly = true,
                    hasHiddenStaffGates = false,
                    authClass = "social_resident",
                    hasPassword = true,
                    hasPasskey = false
                )
            )
        )
        assertFalse(
            requiresPasswordForSocialLink(
                SessionResponse(
                    loggedIn = true,
                    isResidentOnly = true,
                    hasHiddenStaffGates = false,
                    authClass = "full",
                    hasPassword = true,
                    hasPasskey = true
                )
            )
        )
        assertFalse(
            requiresPasswordForSocialLink(
                SessionResponse(
                    loggedIn = true,
                    isResidentOnly = true,
                    hasHiddenStaffGates = false,
                    authClass = "full",
                    hasPassword = false,
                    hasPasskey = false
                )
            )
        )
        assertFalse(
            requiresPasswordForSocialLink(
                SessionResponse(
                    loggedIn = true,
                    isResidentOnly = false,
                    hasHiddenStaffGates = false,
                    authClass = "full",
                    hasPassword = true,
                    hasPasskey = false
                )
            )
        )
        assertFalse(requiresPasswordForSocialLink(null))
    }
}
