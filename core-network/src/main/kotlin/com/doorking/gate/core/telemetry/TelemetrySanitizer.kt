package com.doorking.gate.core.telemetry

import com.doorking.gate.core.auth.originOf
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Shared PII/secret sanitizer for Firebase Performance, Crashlytics, Analytics, and local crash
 * diagnostics across `:app` and `:wear`.
 */
object TelemetrySanitizer {
    const val SYNTHETIC_ORIGIN = "https://api.doorking.example"
    private const val MAX_THROWABLE_DEPTH = 8

    private val NON_TOKEN_CHAR_REGEX = Regex("[^a-z0-9_]")
    private val MULTI_UNDERSCORE_REGEX = Regex("_+")

    private const val QUOTED_VALUE = """"[^"\\]*+(?:\\[\s\S][^"\\]*+)*+(?:"|$)|'[^'\\]*+(?:\\[\s\S][^'\\]*+)*+(?:'|$)"""

    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(authorization)["']?\s*[:=]\s*(?:$QUOTED_VALUE|[^\r\n}\]]+)"""
    )
    private val COOKIE_HEADER_REGEX = Regex(
        """(?i)\b(set-cookie|cookie)["']?\s*[:=]\s*(?:$QUOTED_VALUE|[^\r\n}\]]+)"""
    )
    private val BEARER_REGEX = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+")
    private val DOORKING_TOKEN_REGEX = Regex("\\bdk[gskmr]_[A-Za-z0-9_-]{6,}\\b")
    private val SECRET_KV_REGEX = Regex(
        """(?i)\b([A-Za-z0-9_]*(?:password|token|secret|verifier|smtp_?pass)|(?:entry|setup|master|claim|access|portal)_?code|code|pin|api_?key|session_?key)["']?\s*[:=]\s*(?!Bearer\s+\[REDACTED\])($QUOTED_VALUE|[^\s&,;)}\]]+)"""
    )
    private val URL_REGEX = Regex("""(?i)(?:https?|wss?|doorking)://[^\s"'<>)]+""")
    private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val IPV4_MAPPED_IPV6_BRACKETED_REGEX = Regex(
        """(?i)\[(?:[0-9a-f]{0,4}:){1,6}\d{1,3}(?:\.\d{1,3}){3}(?:%[A-Za-z0-9._-]+)?\](?::\d{1,5})?"""
    )
    private val IPV4_MAPPED_IPV6_REGEX = Regex(
        """(?i)(?<![0-9a-f:])(?:::(?:[0-9a-f]{1,4}:){0,5}|(?:[0-9a-f]{1,4}:){1,6}(?::(?:[0-9a-f]{1,4}:){0,4})?)\d{1,3}(?:\.\d{1,3}){3}(?::\d{1,5})?(?!\.?[0-9a-f])"""
    )
    private val IPV6_BRACKETED_REGEX = Regex(
        """\[(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?:%[A-Za-z0-9._-]+)?\](?::\d{1,5})?"""
    )
    private val IPV6_FULL_REGEX = Regex("""(?<![0-9A-Fa-f:])(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}(?![0-9A-Fa-f:])""")
    private val IPV6_COMPRESSED_REGEX = Regex(
        """(?<![0-9A-Fa-f:])(?:(?:[0-9A-Fa-f]{1,4}:){1,6}:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,5}|::(?:[0-9A-Fa-f]{1,4}:){0,6}[0-9A-Fa-f]{1,4}|(?:[0-9A-Fa-f]{1,4}:){1,6}::)(?![0-9A-Fa-f:])"""
    )
    private val IPV4_REGEX = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::\d{1,5})?\b""")
    private val FORMATTED_PHONE_REGEX =
        Regex("""(?<!\d)(?:\+?1[-.\s])?(?:\(\d{3}\)|\d{3})[-.\s]\d{3}[-.\s]\d{4}(?!\d)""")
    private val DIGITS_PHONE_REGEX = Regex("""(?<![\dA-Fa-f])\d{10,15}(?![\dA-Fa-f])""")
    private val LONG_HEX_REGEX = Regex("""\b[0-9a-fA-F]{32,}\b""")
    private val BARE_HOST_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9_./@-])(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,24}(?::\d{1,5})?(?!\.?[A-Za-z0-9_-])"""
    )
    private val STACK_FRAME_REGEX = Regex("""(?m)^\s*at\s+[A-Za-z0-9_.$]+\([^)\r\n]*\)""")

    private val EXEMPT_PACKAGE_PREFIXES = listOf(
        "com.doorking.",
        "androidx.",
        "android.",
        "com.android.",
        "java.",
        "javax.",
        "kotlin.",
        "kotlinx.",
        "okhttp3.",
        "okio.",
        "retrofit2.",
        "com.google.",
        "org.json.",
        "org.junit.",
        "coil3.",
        "dalvik.",
        "libcore."
    )
    private val EXEMPT_SOURCE_SUFFIXES = listOf(".kt", ".java", ".kts", ".xml", ".json")

    private val UUID_SEGMENT_REGEX =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val HEX_ID_SEGMENT_REGEX = Regex("^[0-9a-fA-F]{16,}$")
    private val NUMERIC_ID_SEGMENT_REGEX = Regex("^\\d{7,}$")
    private val SNAPSHOT_MINUTE_REGEX = Regex("^\\d{8}-\\d{4}$")
    private val MEDIA_EXT_REGEX = Regex("(?i)\\.(?:jpg|jpeg|png|webp|mp4|mov|bin|zip|pdf)$")

    private val RESOURCE_ID_PARENTS = setOf(
        "passkeys",
        "biometric-keys",
        "ai-clients",
        "fcm",
        "push",
        "api-keys",
        "webhooks",
        "schedules",
        "history",
        "pull-archive",
        "suspicious-reports",
        "resident-requests",
        "passkey-approval-requests",
        "share-invites",
        "users",
        "pending",
        "releases",
        "devices",
        "sessions",
        "invites",
        "sso-providers",
        "domains",
        "branding"
    )

    private val BRIDGE_STATIC_SEGMENTS = setOf(
        "pending",
        "ota",
        "console-auth",
        "releases",
        "github-latest",
        "github-import"
    )

    /**
     * Normalizes trace/metric/analytics tokens to lowercase `[a-z0-9_]` (max 32 chars).
     */
    fun sanitizeTraceToken(raw: String): String = raw.trim()
        .lowercase(Locale.ROOT)
        .replace(NON_TOKEN_CHAR_REGEX, "_")
        .replace(MULTI_UNDERSCORE_REGEX, "_")
        .trim('_')
        .take(32)
        .trimEnd('_')

    /**
     * Returns true for long-lived streaming API paths (SSE `/events` and live camera `/cameras/live`
     * or `/cameras/live/:ch`) that should be excluded from latency histograms.
     */
    fun shouldSkipPerfPath(encodedPath: String): Boolean {
        val normalized = encodedPath.trimEnd('/')
        return normalized.endsWith("/events") ||
            normalized.endsWith("/cameras/live") ||
            normalized.contains("/cameras/live/")
    }

    /**
     * Rewrites an API URL onto [SYNTHETIC_ORIGIN] with query/fragment stripped and PII/ID path
     * segments replaced by placeholders. Returns `null` for unparseable URLs, non-API paths, or
     * hosts that do not match [allowedApiOrigin] (when supplied).
     */
    fun sanitizeApiUrl(rawUrl: String, allowedApiOrigin: String? = null): String? {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        if (allowedApiOrigin != null) {
            val allowed = allowedApiOrigin.trim().toHttpUrlOrNull() ?: return null
            if (!originOf(parsed).equals(originOf(allowed), ignoreCase = true)) {
                return null
            }
        }
        val segments = parsed.encodedPathSegments.filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments[0] != "api") return null

        val out = MutableList(segments.size) { i -> scrubSegment(segments, i) }
        return "$SYNTHETIC_ORIGIN/${out.joinToString("/")}"
    }

    private fun scrubSegment(segments: List<String>, index: Int): String {
        val seg = segments[index]
        val prev = segments.getOrNull(index - 1)
        val prev2 = segments.getOrNull(index - 2)
        val prev3 = segments.getOrNull(index - 3)

        return when {
            prev == "gates" -> ":phone"
            prev == "residents" -> ":code"
            prev == "console-auth" && seg != "approve" -> ":code"
            prev2 == "cameras" && prev == "live" -> ":ch"
            prev == "cameras" && seg.all(Char::isDigit) -> ":ch"
            prev2 == "snapshots" && prev != null && SNAPSHOT_MINUTE_REGEX.matches(prev) -> ":file"
            prev == "snapshots" && SNAPSHOT_MINUTE_REGEX.matches(seg) -> ":minute"
            prev == "snapshots" && MEDIA_EXT_REGEX.containsMatchIn(seg) -> ":file"
            prev2 == "sso" && prev3 == "me" -> ":subject"
            prev2 == "social" && prev3 == "me" -> ":subject"
            prev == "bridges" && seg !in BRIDGE_STATIC_SEGMENTS -> ":id"
            prev in RESOURCE_ID_PARENTS -> ":id"
            DOORKING_TOKEN_REGEX.matches(seg) -> ":token"
            UUID_SEGMENT_REGEX.matches(seg) -> ":id"
            HEX_ID_SEGMENT_REGEX.matches(seg) -> ":id"
            NUMERIC_ID_SEGMENT_REGEX.matches(seg) -> ":id"
            seg.contains('@') || seg.contains("%40", ignoreCase = true) -> ":id"
            MEDIA_EXT_REGEX.containsMatchIn(seg) -> ":file"
            else -> seg
        }
    }

    private fun isExemptIdentifier(value: String): Boolean {
        val lower = value.lowercase(Locale.ROOT)
        if (EXEMPT_PACKAGE_PREFIXES.any { lower.startsWith(it) }) return true
        if (EXEMPT_SOURCE_SUFFIXES.any { lower.endsWith(it) }) return true
        return false
    }

    /**
     * Scrubs authorization/cookie headers, bearer/session tokens (`dkg_`, `dks_`, `dkm_`, `dkr_`),
     * secret key/value pairs (including JSON numeric values), URLs (`http`, `https`, `ws`, `wss`,
     * `doorking`), emails, IPv4/IPv6/IPv4-mapped-IPv6 literals, bare hostnames (exempting
     * Android/Java packages, source filenames, and stack frames), long hex IDs, and phone numbers.
     */
    fun scrubText(input: String): String {
        if (input.isEmpty()) return input
        var text = input.replace(AUTH_HEADER_REGEX, "$1=[REDACTED]")
        text = text.replace(COOKIE_HEADER_REGEX, "$1=[REDACTED]")
        text = text.replace(BEARER_REGEX, "Bearer [REDACTED]")
        text = text.replace(DOORKING_TOKEN_REGEX, "[REDACTED_TOKEN]")
        text = text.replace(URL_REGEX) { match ->
            val trimmed = match.value.trimEnd('.', ',', ';', ':', '!', '?')
            val suffix = match.value.substring(trimmed.length)
            val sanitized = sanitizeApiUrl(trimmed)
            (sanitized ?: "[REDACTED_URL]") + suffix
        }
        text = text.replace(SECRET_KV_REGEX, "$1=[REDACTED]")
        text = text.replace(EMAIL_REGEX, "[REDACTED_EMAIL]")
        text = text.replace(IPV4_MAPPED_IPV6_BRACKETED_REGEX, "[REDACTED_IP]")
        text = text.replace(IPV4_MAPPED_IPV6_REGEX, "[REDACTED_IP]")
        text = text.replace(IPV6_BRACKETED_REGEX, "[REDACTED_IP]")
        text = text.replace(IPV6_FULL_REGEX, "[REDACTED_IP]")
        text = text.replace(IPV6_COMPRESSED_REGEX, "[REDACTED_IP]")
        text = text.replace(IPV4_REGEX) { match ->
            val valid = (1..4).all { idx ->
                match.groupValues[idx].toIntOrNull()?.let { it in 0..255 } == true
            }
            if (valid) "[REDACTED_IP]" else match.value
        }
        text = text.replace(FORMATTED_PHONE_REGEX, "[REDACTED_PHONE]")
        text = text.replace(DIGITS_PHONE_REGEX, "[REDACTED_PHONE]")
        text = text.replace(LONG_HEX_REGEX, "[REDACTED_TOKEN]")
        val stackFrameRanges = STACK_FRAME_REGEX.findAll(text).map { it.range }.toList()
        text = text.replace(BARE_HOST_REGEX) { match ->
            val inStackFrame = stackFrameRanges.any { frame ->
                match.range.first >= frame.first && match.range.last <= frame.last
            }
            if (inStackFrame || isExemptIdentifier(match.value)) {
                match.value
            } else {
                "[REDACTED_HOST]"
            }
        }
        return text
    }

    /**
     * Returns a copy of [throwable] with its message, cause chain, and suppressed exceptions
     * scrubbed via [scrubText] while preserving original stack frames and type names.
     */
    fun scrubThrowable(throwable: Throwable): Throwable =
        scrubThrowableInternal(throwable, depth = 0, visited = Collections.newSetFromMap(IdentityHashMap()))

    private fun scrubThrowableInternal(throwable: Throwable, depth: Int, visited: MutableSet<Throwable>): Throwable {
        if (!visited.add(throwable)) return RuntimeException("[CIRCULAR_CAUSE]")
        val originalMessage = throwable.message
        val scrubbedMessage = originalMessage?.let(::scrubText)
        val originalCause = throwable.cause?.takeIf { it !== throwable }
        val scrubbedCause = if (depth < MAX_THROWABLE_DEPTH && originalCause != null) {
            scrubThrowableInternal(originalCause, depth + 1, visited)
        } else {
            null
        }
        val suppressed = throwable.suppressed
        val hasChangedMessage = originalMessage != scrubbedMessage
        val hasChangedCause = originalCause !== scrubbedCause
        val hasSuppressed = suppressed.isNotEmpty()
        if (!hasChangedMessage && !hasChangedCause && !hasSuppressed) {
            return throwable
        }
        val typeName = throwable.javaClass.name
        val wrapperMessage = if (scrubbedMessage.isNullOrBlank()) typeName else "$typeName: $scrubbedMessage"
        return RuntimeException(wrapperMessage, scrubbedCause).apply {
            stackTrace = throwable.stackTrace
            if (depth < MAX_THROWABLE_DEPTH) {
                for (sup in suppressed) {
                    if (sup !== throwable) {
                        addSuppressed(scrubThrowableInternal(sup, depth + 1, visited))
                    }
                }
            }
        }
    }
}

/**
 * Uncaught exception handler that scrubs throwables via [TelemetrySanitizer.scrubThrowable]
 * before forwarding to [onCrash] and the previous default [delegate].
 */
class ScrubbingUncaughtExceptionHandler(
    private val delegate: Thread.UncaughtExceptionHandler? = null,
    private val onCrash: (threadName: String, scrubbed: Throwable) -> Unit = { _, _ -> }
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        val scrubbed = try {
            TelemetrySanitizer.scrubThrowable(throwable)
        } catch (_: Throwable) {
            RuntimeException("[SCRUB_FAILED: ${throwable.javaClass.simpleName}]")
        }
        try {
            onCrash(thread.name, scrubbed)
        } catch (_: Throwable) {
            // Never prevent the delegate handler from running.
        } finally {
            delegate?.uncaughtException(thread, scrubbed)
        }
    }

    companion object {
        fun install(
            onCrash: (threadName: String, scrubbed: Throwable) -> Unit = { _, _ -> }
        ): ScrubbingUncaughtExceptionHandler {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            val handler = ScrubbingUncaughtExceptionHandler(previous, onCrash)
            Thread.setDefaultUncaughtExceptionHandler(handler)
            return handler
        }
    }
}
