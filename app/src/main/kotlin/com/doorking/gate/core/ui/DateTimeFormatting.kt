package com.doorking.gate.core.ui

import com.doorking.gate.core.coroutines.runCatchingNonFatal
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private data class LocaleDateTimeFormatters(
    val sameYearDateTime: DateTimeFormatter,
    val otherYearDateTime: DateTimeFormatter,
    val localDate: DateTimeFormatter,
    val localTime: DateTimeFormatter
)

private val formattersByLocale = ConcurrentHashMap<Locale, LocaleDateTimeFormatters>()

private fun formattersFor(locale: Locale): LocaleDateTimeFormatters =
    formattersByLocale.computeIfAbsent(locale) { loc ->
        LocaleDateTimeFormatters(
            sameYearDateTime = DateTimeFormatter.ofPattern("MMM d, h:mm a", loc),
            otherYearDateTime = DateTimeFormatter.ofPattern("MMM d, yyyy · h:mm a", loc),
            localDate = DateTimeFormatter.ofPattern("MMM d, yyyy", loc),
            localTime = DateTimeFormatter.ofPattern("h:mm a", loc)
        )
    }

private fun parseIsoInstant(raw: String): Instant? = runCatchingNonFatal { Instant.parse(raw) }.getOrNull()
    ?: runCatchingNonFatal { OffsetDateTime.parse(raw).toInstant() }.getOrNull()

internal fun formatLocalTime(
    instant: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault()
): String = instant.atZone(zone).format(formattersFor(locale).localTime)

/**
 * Formats a server ISO-8601 UTC/offset timestamp into the device's local timezone.
 *
 * Uses `MMM d, h:mm a` when the local timestamp falls in the same calendar year as [now] in [zone],
 * and `MMM d, yyyy · h:mm a` otherwise. Returns `""` for null/blank inputs, and falls back to the
 * trimmed input without throwing for plain dates (`YYYY-MM-DD`) or unparseable strings.
 */
fun formatLocalDateTime(
    iso: String?,
    zone: ZoneId = ZoneId.systemDefault(),
    now: Instant = Instant.now(),
    locale: Locale = Locale.getDefault()
): String {
    val trimmed = iso?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val instant = parseIsoInstant(trimmed) ?: return trimmed
    val local = instant.atZone(zone)
    val nowYear = now.atZone(zone).year
    val formatters = formattersFor(locale)
    val formatter = if (local.year == nowYear) formatters.sameYearDateTime else formatters.otherYearDateTime
    return local.format(formatter)
}

/**
 * Formats a server ISO-8601 UTC/offset timestamp (or plain `YYYY-MM-DD` date) as a local calendar
 * date (`MMM d, yyyy`). Plain dates are parsed directly via [LocalDate.parse] without timezone
 * shifting. Returns `""` for null/blank inputs and falls back to the trimmed input if unparseable.
 */
fun formatLocalDate(iso: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val trimmed = iso?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val localDate = parseIsoInstant(trimmed)?.atZone(zone)?.toLocalDate()
        ?: runCatchingNonFatal { LocalDate.parse(trimmed) }.getOrNull()
        ?: return trimmed
    return localDate.format(formattersFor(locale).localDate)
}
