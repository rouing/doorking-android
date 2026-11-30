package com.doorking.gate.core.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class DateTimeFormattingTest {

    private lateinit var originalLocale: Locale

    @Before
    fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun convertsUtcTimestampAcrossDateBoundaryIntoLocalDateTime() {
        val chicago = ZoneId.of("America/Chicago")
        val now = Instant.parse("2026-11-30T18:00:00Z")

        val formatted = formatLocalDateTime("2026-11-30T05:09:31.000Z", zone = chicago, now = now)

        assertEquals("Nov 29, 11:09 PM", formatted)
        assertTrue(formatted.startsWith("Nov 29"))
        assertFalse(formatted.contains("Nov 30"))
    }

    @Test
    fun convertsUtcTimestampAcrossDateBoundaryIntoLocalDate() {
        val chicago = ZoneId.of("America/Chicago")

        assertEquals("Nov 29, 2026", formatLocalDate("2026-11-30T05:09:31Z", chicago))
    }

    @Test
    fun supportsIsoOffsetTimestampsViaFallback() {
        val chicago = ZoneId.of("America/Chicago")
        val now = Instant.parse("2026-11-30T18:00:00Z")

        // 07:09:31+02:00 == 05:09:31Z == 2026-11-29 23:09:31 CST
        assertEquals(
            "Nov 29, 11:09 PM",
            formatLocalDateTime("2026-11-30T07:09:31+02:00", zone = chicago, now = now),
        )
        assertEquals(
            "Nov 29, 2026",
            formatLocalDate("2026-11-30T07:09:31+02:00", chicago),
        )
    }

    @Test
    fun includesYearWhenTimestampIsInDifferentLocalYear() {
        val chicago = ZoneId.of("America/Chicago")
        val nowIn2026 = Instant.parse("2026-11-30T18:00:00Z")
        val nowIn2027 = Instant.parse("2027-01-05T18:00:00Z")

        assertEquals(
            "Dec 15, 2025 · 12:00 PM",
            formatLocalDateTime("2025-12-15T18:00:00Z", zone = chicago, now = nowIn2026),
        )
        // 2027-01-01T02:30:00Z is Dec 31, 2026 8:30 PM in America/Chicago (different year from 2027)
        assertEquals(
            "Dec 31, 2026 · 8:30 PM",
            formatLocalDateTime("2027-01-01T02:30:00Z", zone = chicago, now = nowIn2027),
        )
    }

    @Test
    fun preservesPlainIsoDateWithoutUtcShift() {
        assertEquals("Nov 29, 2026", formatLocalDate("2026-11-29", ZoneId.of("America/Chicago")))
        assertEquals("Nov 29, 2026", formatLocalDate("2026-11-29", ZoneId.of("Pacific/Honolulu")))
        assertEquals("Nov 29, 2026", formatLocalDate("2026-11-29", ZoneId.of("Pacific/Kiritimati")))

        assertEquals(
            "2026-11-29",
            formatLocalDateTime("2026-11-29", ZoneId.of("America/Chicago"), Instant.parse("2026-11-30T18:00:00Z")),
        )
    }

    @Test
    fun handlesNullBlankAndUnparseableInputsGracefully() {
        val chicago = ZoneId.of("America/Chicago")
        val now = Instant.parse("2026-11-30T18:00:00Z")

        assertEquals("", formatLocalDateTime(null, chicago, now))
        assertEquals("", formatLocalDateTime("", chicago, now))
        assertEquals("", formatLocalDateTime("   ", chicago, now))
        assertEquals("not-a-timestamp", formatLocalDateTime("  not-a-timestamp  ", chicago, now))

        assertEquals("", formatLocalDate(null, chicago))
        assertEquals("", formatLocalDate("", chicago))
        assertEquals("", formatLocalDate("   ", chicago))
        assertEquals("not-a-date", formatLocalDate("  not-a-date  ", chicago))
    }
}
