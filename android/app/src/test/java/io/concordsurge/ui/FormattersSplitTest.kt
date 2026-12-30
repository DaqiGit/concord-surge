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
}
