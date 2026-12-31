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
}
