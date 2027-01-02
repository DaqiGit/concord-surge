package io.concordsurge.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersSplitTest {
    @Test
    fun aFormattedRateSplitsIntoValueAndUnit() {
        assertEquals("0" to "B/s", Formatters.formatRateParts(0L))
        assertEquals("512" to "B/s", Formatters.formatRateParts(512L))
        assertEquals("1.5" to "KB/s", Formatters.formatRateParts(1536L))
        assertEquals("2.00" to "MB/s", Formatters.formatRateParts(2L * 1024 * 1024))
    }

    @Test
    fun theHeroRateNeverTakesMoreThanFourDigits() {
        assertEquals("0" to "B/s", Formatters.formatHeroRateParts(-5L))
        assertEquals("999" to "B/s", Formatters.formatHeroRateParts(999L))
        assertEquals("0.98" to "KB/s", Formatters.formatHeroRateParts(1000L))
        assertEquals("9.99" to "KB/s", Formatters.formatHeroRateParts(10_230L))
        assertEquals("10.0" to "KB/s", Formatters.formatHeroRateParts(10_240L))
        assertEquals("100" to "KB/s", Formatters.formatHeroRateParts(102_400L))
        // 1000 KB/s would need a fifth place, so the unit moves on first.
        assertEquals("0.98" to "MB/s", Formatters.formatHeroRateParts(1000L * 1024))
        assertEquals("2.49" to "MB/s", Formatters.formatHeroRateParts(2_610_000L))
        assertEquals("1.00" to "GB/s", Formatters.formatHeroRateParts(1024L * 1024 * 1024))
    }

    @Test
    fun formattedBytesSplitIntoValueAndUnit() {
        assertEquals("1023" to "B", Formatters.formatBytesParts(1023L))
        assertEquals("1.0" to "MB", Formatters.formatBytesParts(1024L * 1024))
        assertEquals("3.00" to "GB", Formatters.formatBytesParts(3L * 1024 * 1024 * 1024))
    }

    @Test
    fun textWithoutAUnitIsAllValue() {
        assertEquals("42" to "", Formatters.splitValueUnit("42"))
        assertEquals("42" to "", Formatters.splitValueUnit(" 42 "))
        assertEquals("" to "", Formatters.splitValueUnit(""))
        assertEquals("1 2" to "MB", Formatters.splitValueUnit("1 2 MB"))
    }

    @Test
    fun releaseNotesLoseTheirMarkup() {
        val notes = "## What's new\r\n- **Version**: `1.2.7` (`versionCode: 102070`)\r\n- a - b * c\r\n\r\n\r\n\r\n**Full Changelog**: https://example.com/v1...v2\r\n"
        assertEquals(
            "What's new\n• Version: 1.2.7 (versionCode: 102070)\n• a - b * c\n\nFull Changelog: https://example.com/v1...v2",
            Formatters.plainReleaseNotes(notes),
        )
    }

    @Test
    fun fastNumericAndDurationFormattersMatchExactDecimalFormatting() {
        assertEquals("0 B", Formatters.formatBytes(0L))
        assertEquals("1023 B", Formatters.formatBytes(1023L))
        assertEquals("1.0 KB", Formatters.formatBytes(1024L))
        assertEquals("1.5 KB", Formatters.formatBytes(1536L))
        assertEquals("1.0 MB", Formatters.formatBytes(1024L * 1024))
        assertEquals("1.05 GB", Formatters.formatBytes((1.05 * 1024 * 1024 * 1024).toLong()))
        assertEquals("2.00 MB/s", Formatters.formatRate(2L * 1024 * 1024))
        assertEquals("12.5 MB", Formatters.formatKbAsMb(12 * 1024 + 512))
        assertEquals("0.0 MB", Formatters.formatBytesAsMb(0L))
        assertEquals("<1 ms", Formatters.formatElapsedMs(0L))
        assertEquals("42 ms", Formatters.formatElapsedMs(42L))
        assertEquals("1.5 s", Formatters.formatDurationMs(1_500L))
        assertEquals("2m 5s", Formatters.formatDurationMs(125_000L))
    }

    @Test
    fun fastFormatClockMatchesSimpleDateFormatAcrossTimestamps() {
        assertEquals("--:--:--", Formatters.formatClock(0L))
        assertEquals("--:--:--", Formatters.formatClock(-100L))
        val reference = SimpleDateFormat("HH:mm:ss", Locale.US)
        val timestamps = listOf(
            1_704_067_200_000L, // 2024-01-01T00:00:00Z (winter)
            1_719_835_199_000L, // 2024-07-01T11:59:59Z (summer DST)
            1_735_689_599_000L, // 2024-12-31T23:59:59Z
            1_767_256_425_123L, // 2026-01-01T08:33:45.123Z
        )
        for (ts in timestamps) {
            assertEquals("Mismatch for epochMs=$ts", reference.format(Date(ts)), Formatters.formatClock(ts))
        }
    }
}
