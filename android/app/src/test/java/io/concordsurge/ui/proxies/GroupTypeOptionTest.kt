package io.concordsurge.ui.proxies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupTypeOptionTest {

    @Test
    fun knownTypesMapCorrectlyIncludingSmart() {
        assertEquals(GroupTypeOption.SELECT, GroupTypeOption.fromWire("select"))
        assertEquals(GroupTypeOption.SELECT, GroupTypeOption.fromWire("Selector"))
        assertEquals(GroupTypeOption.URL_TEST, GroupTypeOption.fromWire("url-test"))
        assertEquals(GroupTypeOption.URL_TEST, GroupTypeOption.fromWire("urltest"))
        assertEquals(GroupTypeOption.FALLBACK, GroupTypeOption.fromWire("fallback"))
        assertEquals(GroupTypeOption.LOAD_BALANCE, GroupTypeOption.fromWire("load-balance"))
        assertEquals(GroupTypeOption.LOAD_BALANCE, GroupTypeOption.fromWire("load_balance"))
        assertEquals(GroupTypeOption.RELAY, GroupTypeOption.fromWire("relay"))
        assertEquals(GroupTypeOption.SMART, GroupTypeOption.fromWire("smart"))
        assertEquals(GroupTypeOption.SMART, GroupTypeOption.fromWire(" SMART "))
    }

    @Test
    fun unknownTypesDoNotFallbackToSelect() {
        assertNull(GroupTypeOption.fromWire("my-custom-group"))
        assertNull(GroupTypeOption.fromWire("experimental"))
        assertNull(GroupTypeOption.fromWire(""))
    }

    @Test
    fun healthCheckSupportMatchesExpectedTypes() {
        assertFalse(GroupTypeOption.SELECT.supportsHealthCheck)
        assertFalse(GroupTypeOption.RELAY.supportsHealthCheck)
        assertTrue(GroupTypeOption.URL_TEST.supportsHealthCheck)
        assertTrue(GroupTypeOption.FALLBACK.supportsHealthCheck)
        assertTrue(GroupTypeOption.LOAD_BALANCE.supportsHealthCheck)
        assertTrue(GroupTypeOption.SMART.supportsHealthCheck)
    }

    @Test
    fun smartSummaryDoesNotClaimUnsupportedFeatures() {
        val summary = GroupTypeOption.SMART.summary.lowercase()
        assertFalse(summary.contains("lightgbm"))
        assertFalse(summary.contains("prefer-asn"))
        assertFalse(summary.contains("asn"))
        assertFalse(summary.contains("采集"))
    }
}
