package io.concordsurge.core.service

import io.concordsurge.core.service.LanAddressResolver.InterfaceCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAddressResolverTest {

    @Test
    fun filtersLoopbackTunCgnatFakeIpAndDownInterfacesAndPrioritizesWifiHotspot() {
        val candidates = listOf(
            InterfaceCandidate("lo", "127.0.0.1", isUp = true, isLoopback = true),
            InterfaceCandidate("tun0", "172.19.0.1", isUp = true),
            InterfaceCandidate("wlan0", "172.19.0.5", isUp = true), // Concord TUN range
            InterfaceCandidate("tailscale0", "100.64.0.10", isUp = true),
            InterfaceCandidate("wlan1", "100.100.20.30", isUp = true), // CGNAT/Tailscale 100.64/10
            InterfaceCandidate("wlan2", "169.254.10.20", isUp = true), // link-local
            InterfaceCandidate("wlan3", "198.18.0.1", isUp = true), // fake-ip range
            InterfaceCandidate("wlan4", "224.0.0.1", isUp = true), // multicast
            InterfaceCandidate("wlan5", "192.168.1.99", isUp = false), // interface down
            InterfaceCandidate("rmnet_data0", "10.12.34.56", isUp = true, isPointToPoint = true),
            InterfaceCandidate("eth0", "10.0.0.15", isUp = true),
            InterfaceCandidate("ap0", "192.168.43.1", isUp = true),
            InterfaceCandidate("wlan0", "192.168.1.42", isUp = true),
            InterfaceCandidate("wlan0", "192.168.1.42", isUp = true), // duplicate
        )

        val resolved = LanAddressResolver.resolveLanIpv4Addresses(candidates)
        assertEquals(
            listOf("192.168.1.42", "192.168.43.1", "10.0.0.15"),
            resolved,
        )
    }

    @Test
    fun eligibilityChecksCoverEdgeRanges() {
        assertTrue(LanAddressResolver.isEligibleLanIpv4("192.168.0.10"))
        assertTrue(LanAddressResolver.isEligibleLanIpv4("10.0.1.2"))
        assertTrue(LanAddressResolver.isEligibleLanIpv4("172.16.5.4"))
        assertTrue(LanAddressResolver.isEligibleLanIpv4("172.19.1.5")) // outside 172.19.0.0/24

        assertFalse(LanAddressResolver.isEligibleLanIpv4("127.0.0.1"))
        assertFalse(LanAddressResolver.isEligibleLanIpv4("172.19.0.1"))
        assertFalse(LanAddressResolver.isEligibleLanIpv4("100.64.0.1"))
        assertFalse(LanAddressResolver.isEligibleLanIpv4("100.127.255.254"))
        assertFalse(LanAddressResolver.isEligibleLanIpv4("169.254.1.1"))
        assertFalse(LanAddressResolver.isEligibleLanIpv4("0.0.0.0"))
        assertFalse(LanAddressResolver.isEligibleLanIpv4("239.255.255.250"))
    }
}
