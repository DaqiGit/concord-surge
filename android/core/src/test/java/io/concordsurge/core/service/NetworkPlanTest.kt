package io.concordsurge.core.service

import io.concordsurge.core.service.UnderlyingNetworks.Info
import io.concordsurge.core.service.UnderlyingNetworks.Transport
import io.concordsurge.shared.model.Ipv6Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPlanTest {

    @Test
    fun ipv6FollowsTheProfileUnlessOverridden() {
        assertEquals(listOf(true, false), listOf(true, false).map(Ipv6Mode.FOLLOW_PROFILE::resolve))
        assertEquals(listOf(true, true), listOf(true, false).map(Ipv6Mode.FORCE_ON::resolve))
        assertEquals(listOf(false, false), listOf(true, false).map(Ipv6Mode.FORCE_OFF::resolve))
    }

    @Test
    fun withoutIpv6TheTunHasNeitherAddressNorRoute() {
        val off = TunPlan.of(ipv6 = false)
        assertEquals(listOf("172.19.0.1/30"), off.addresses.map { it.toString() })
        assertEquals(listOf("0.0.0.0/0"), off.routes.map { it.toString() })
        val on = TunPlan.of(ipv6 = true)
        assertEquals(2, on.addresses.size)
        assertTrue(on.routes.any { it.toString() == "::/0" })
    }

    @Test
    fun aValidatedNetworkIsPreferredThenWifiOverCellular() {
        val networks = UnderlyingNetworks<String>()
        networks.available("cell", exclusive = false)
        networks.update("cell", Info(validated = true, transport = Transport.CELLULAR))
        networks.available("wifi", exclusive = false)
        networks.update("wifi", Info(validated = false, transport = Transport.WIFI))
        assertEquals(listOf("cell", "wifi"), networks.ranked)
        assertTrue(networks.update("wifi", Info(validated = true, transport = Transport.WIFI)))
        assertFalse(networks.update("wifi", Info(validated = true, transport = Transport.WIFI)))
        assertEquals("wifi", networks.best)
        networks.lost("wifi")
        assertEquals("cell", networks.best)
        networks.lost("cell")
        assertNull(networks.best)
        assertFalse("late news", networks.update("cell", Info(validated = true)))
        assertNull(networks.best)
    }

    @Test
    fun theSystemsOwnPickReplacesTheOldOne() {
        val networks = UnderlyingNetworks<String>()
        networks.available("wifi", exclusive = true)
        networks.available("cell", exclusive = true)
        networks.lost("wifi")
        assertEquals(listOf("cell"), networks.ranked)
    }
}
