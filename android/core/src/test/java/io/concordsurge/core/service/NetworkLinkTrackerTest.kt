package io.concordsurge.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class NetworkLinkTrackerTest {

    @Test
    fun extractRoutableDnsServersFiltersIpv6LinkLocalAndDeduplicatesInOrder() {
        val globalV6 = InetAddress.getByName("2001:4860:4860::8888")
        val raw = listOf(
            InetAddress.getByName("fe80::1"),
            InetAddress.getByName("223.5.5.5"),
            InetAddress.getByName("fe80::abcd:1234"),
            globalV6,
            InetAddress.getByName("223.5.5.5"),
            InetAddress.getByName("8.8.8.8"),
        )
        val dns = NetworkLinkTracker.extractRoutableDnsServers(raw)
        assertEquals(
            listOf("223.5.5.5:53", "[${globalV6.hostAddress}]:53", "8.8.8.8:53"),
            dns,
        )
    }

    @Test
    fun extractRoutableLocalIpsExcludesLinkLocalLoopbackAnyAndMulticast() {
        val globalV6 = InetAddress.getByName("240e:3b0::1234")
        val raw = listOf(
            InetAddress.getByName("127.0.0.1"),
            InetAddress.getByName("::1"),
            InetAddress.getByName("fe80::1"),
            InetAddress.getByName("169.254.1.2"),
            InetAddress.getByName("0.0.0.0"),
            InetAddress.getByName("224.0.0.1"),
            InetAddress.getByName("192.168.1.42"),
            globalV6,
        )
        val ips = NetworkLinkTracker.extractRoutableLocalIps(raw)
        assertEquals(setOf("192.168.1.42", globalV6.hostAddress), ips)
    }

    @Test
    fun sameNetworkIpChangeTriggersInterfaceChangedAndNoOpUpdatesAreSkipped() {
        val tracker = NetworkLinkTracker<String>()

        // 1. Initial network switch with empty DNS -> dnsServers=null, interfaceChanged=true
        val initial = tracker.onBestNetworkChanged("wifi", emptyList(), emptySet())
        assertNotNull(initial)
        assertNull(initial!!.dnsServers)
        assertTrue(initial.interfaceChanged)

        // Duplicate onBestNetworkChanged for same network -> ignored
        assertNull(tracker.onBestNetworkChanged("wifi", listOf("1.1.1.1:53"), setOf("192.168.1.10")))

        // 2. Subsequent LinkProperties brings first IP & DNS -> dns updated, interfaceChanged=false
        val firstProps = tracker.onLinkPropertiesChanged("wifi", listOf("1.1.1.1:53"), setOf("192.168.1.10"))
        assertNotNull(firstProps)
        assertEquals(listOf("1.1.1.1:53"), firstProps!!.dnsServers)
        assertFalse(firstProps.interfaceChanged)

        // 3. Identical IP & DNS callback -> skipped (null)
        assertNull(tracker.onLinkPropertiesChanged("wifi", listOf("1.1.1.1:53"), setOf("192.168.1.10")))

        // 4. DHCP lease changes local IP on the SAME network -> interfaceChanged=true!
        val ipRotated = tracker.onLinkPropertiesChanged("wifi", listOf("1.1.1.1:53"), setOf("192.168.1.88"))
        assertNotNull(ipRotated)
        assertEquals(listOf("1.1.1.1:53"), ipRotated!!.dnsServers)
        assertTrue(ipRotated.interfaceChanged)

        // 5. DNS-only change with same IP -> interfaceChanged=false
        val dnsOnly = tracker.onLinkPropertiesChanged("wifi", listOf("8.8.8.8:53"), setOf("192.168.1.88"))
        assertNotNull(dnsOnly)
        assertEquals(listOf("8.8.8.8:53"), dnsOnly!!.dnsServers)
        assertFalse(dnsOnly.interfaceChanged)

        // 6. LinkProperties for a non-best network -> ignored
        assertNull(tracker.onLinkPropertiesChanged("cell", listOf("9.9.9.9:53"), setOf("10.0.0.2")))

        // 7. Switching best network to cellular -> interfaceChanged=true with cellular DNS
        val switched = tracker.onBestNetworkChanged("cell", listOf("9.9.9.9:53"), setOf("10.0.0.2"))
        assertNotNull(switched)
        assertEquals(listOf("9.9.9.9:53"), switched!!.dnsServers)
        assertTrue(switched.interfaceChanged)
    }

    @Test
    fun hasMeaningfulIpChangeIgnoresIpv6AdditionsAndOverlappingPrivacyRotations() {
        val v4 = "192.168.1.10"
        val v4New = "192.168.1.99"
        val v6a = "240e:3b0:1::a"
        val v6b = "240e:3b0:1::b"
        val v6c = "240e:3b0:2::c"

        // Adding IPv6 alongside existing IPv4 -> NOT a switch.
        assertFalse(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v4), setOf(v4, v6a)))
        // Adding a second IPv6 temporary/privacy address -> NOT a switch.
        assertFalse(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v4, v6a), setOf(v4, v6a, v6b)))
        // Retiring old privacy IPv6 while another previous IPv6 survives -> NOT a switch.
        assertFalse(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v4, v6a, v6b), setOf(v4, v6b)))
        // Adding IPv4 alongside existing IPv6 -> NOT a switch.
        assertFalse(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v6a), setOf(v4, v6a)))

        // Replacing IPv4 -> IS a switch.
        assertTrue(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v4, v6a), setOf(v4New, v6a)))
        // Losing IPv4 completely -> IS a switch.
        assertTrue(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v4, v6a), setOf(v6a)))
        // All previous IPv6 addresses vanished (prefix rotated to completely new address) -> IS a switch.
        assertTrue(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v4, v6b), setOf(v4, v6c)))
        // All previous IPv6 addresses dropped completely -> IS a switch.
        assertTrue(NetworkLinkTracker.hasMeaningfulIpChange(setOf(v4, v6b), setOf(v4)))
    }

    @Test
    fun sameNetworkIpv6ChurnDoesNotTriggerInterfaceChangedWhilePrefixLossDoes() {
        val tracker = NetworkLinkTracker<String>()
        val dns = listOf("223.5.5.5:53")
        val dns2 = listOf("119.29.29.29:53")

        tracker.onBestNetworkChanged("wifi", dns, setOf("192.168.1.10"))

        // 1. SLAAC adds first IPv6 -> no-op (same DNS, non-meaningful IP add).
        assertNull(tracker.onLinkPropertiesChanged("wifi", dns, setOf("192.168.1.10", "240e::1")))

        // 2. Privacy extension adds second IPv6 -> still no-op.
        assertNull(tracker.onLinkPropertiesChanged("wifi", dns, setOf("192.168.1.10", "240e::1", "240e::2")))

        // 3. Old privacy IPv6 expires while 240e::2 remains, plus DNS changes -> DNS-only update, interfaceChanged=false!
        val dnsOnly = tracker.onLinkPropertiesChanged("wifi", dns2, setOf("192.168.1.10", "240e::2"))
        assertNotNull(dnsOnly)
        assertEquals(dns2, dnsOnly!!.dnsServers)
        assertFalse(dnsOnly.interfaceChanged)

        // 4. All previous IPv6 addresses disappear (240e::2 gone, replaced by 240e::99) -> interfaceChanged=true!
        val prefixRotated = tracker.onLinkPropertiesChanged("wifi", dns2, setOf("192.168.1.10", "240e::99"))
        assertNotNull(prefixRotated)
        assertTrue(prefixRotated!!.interfaceChanged)
    }
}
