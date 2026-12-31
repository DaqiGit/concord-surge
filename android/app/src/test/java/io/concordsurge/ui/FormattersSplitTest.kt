package io.concordsurge.ui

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
}
