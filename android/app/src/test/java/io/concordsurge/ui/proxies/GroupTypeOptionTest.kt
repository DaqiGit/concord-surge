package io.concordsurge.ui.proxies

import io.concordsurge.shared.model.ProxyGroupItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupTypeOptionTest {

    @Test
    fun knownTypesMapCorrectlyWithoutRemovedRelay() {
        assertEquals(GroupTypeOption.SELECT, GroupTypeOption.fromWire("select"))
        assertEquals(GroupTypeOption.SELECT, GroupTypeOption.fromWire("Selector"))
        assertEquals(GroupTypeOption.URL_TEST, GroupTypeOption.fromWire("url-test"))
        assertEquals(GroupTypeOption.URL_TEST, GroupTypeOption.fromWire("urltest"))
        assertEquals(GroupTypeOption.FALLBACK, GroupTypeOption.fromWire("fallback"))
        assertEquals(GroupTypeOption.LOAD_BALANCE, GroupTypeOption.fromWire("load-balance"))
        assertEquals(GroupTypeOption.LOAD_BALANCE, GroupTypeOption.fromWire("load_balance"))
        assertEquals(GroupTypeOption.SMART, GroupTypeOption.fromWire("smart"))
        assertEquals(GroupTypeOption.SMART, GroupTypeOption.fromWire(" SMART "))

        // Relay was removed by the kernel and must not be offered as a creatable option.
        assertNull(GroupTypeOption.fromWire("relay"))
        assertFalse(GroupTypeOption.entries.any { it.wire == "relay" })
        assertTrue(isLegacyRelayGroupType("relay"))
        assertTrue(isLegacyRelayGroupType(" RELAY "))
        assertFalse(isLegacyRelayGroupType("select"))
        assertFalse(isLegacyRelayGroupType(null))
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

    @Test
    fun partitionProxyGroupsPreservesHiddenGroupsAndFiltersBothLists() {
        val groups = listOf(
            ProxyGroupItem(name = "PROXY", type = "select", hidden = false),
            ProxyGroupItem(name = "Internal-Relay", type = "url-test", hidden = true),
            ProxyGroupItem(name = "Auto", type = "smart", hidden = false),
            ProxyGroupItem(name = "Hidden-HK", type = "fallback", hidden = true),
        )

        val all = partitionProxyGroups(groups, "")
        assertEquals(listOf("PROXY", "Auto"), all.visible.map { it.name })
        assertEquals(listOf("Internal-Relay", "Hidden-HK"), all.hidden.map { it.name })

        val byName = partitionProxyGroups(groups, "hk")
        assertTrue(byName.visible.isEmpty())
        assertEquals(listOf("Hidden-HK"), byName.hidden.map { it.name })

        val byType = partitionProxyGroups(groups, "url-test")
        assertTrue(byType.visible.isEmpty())
        assertEquals(listOf("Internal-Relay"), byType.hidden.map { it.name })
    }
}
