package io.concordsurge.data.dns

import io.concordsurge.ui.dns.GENERAL_DNS_PRESETS
import io.concordsurge.ui.dns.PURE_IP_DNS_PRESETS
import io.concordsurge.ui.dns.formatUpstreamLatencyLabel
import io.concordsurge.ui.dns.formatUpstreamTimeoutDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsUpstreamSpecTest {

    @Test
    fun parsesExplicitUdpUpstreamAndBareIps() {
        assertEquals(
            DnsUpstreamTarget.Udp("100.64.0.1", 53, proxyName = null),
            DnsUpstreamSpec.parse("udp://100.64.0.1:53"),
        )
        assertEquals(
            DnsUpstreamTarget.Udp("100.64.0.1", 5353, proxyName = null),
            DnsUpstreamSpec.parse("UDP://100.64.0.1:5353"),
        )
        assertEquals(
            DnsUpstreamTarget.Udp("223.5.5.5", 53, proxyName = null),
            DnsUpstreamSpec.parse("223.5.5.5"),
        )
        assertEquals(
            DnsUpstreamTarget.Udp("2606:4700:4700::1111", 53, proxyName = null),
            DnsUpstreamSpec.parse("2606:4700:4700::1111"),
        )
        assertEquals(
            DnsUpstreamTarget.Udp("2606:4700:4700::1111", 5353, proxyName = null),
            DnsUpstreamSpec.parse("udp://[2606:4700:4700::1111]:5353"),
        )
    }

    @Test
    fun parsesTcpDotDohAndSystemUpstreams() {
        assertEquals(
            DnsUpstreamTarget.Tcp("8.8.8.8", 53, proxyName = null),
            DnsUpstreamSpec.parse("tcp://8.8.8.8"),
        )
        assertEquals(
            DnsUpstreamTarget.Dot("8.8.8.8", 853, proxyName = null),
            DnsUpstreamSpec.parse("tls://8.8.8.8"),
        )
        assertEquals(
            DnsUpstreamTarget.Dot("dns.alidns.com", 853, proxyName = null),
            DnsUpstreamSpec.parse("tls://dns.alidns.com:853"),
        )
        assertEquals(
            DnsUpstreamTarget.Doh(
                url = "https://dns.alidns.com/dns-query",
                host = "dns.alidns.com",
                port = 443,
                proxyName = null,
            ),
            DnsUpstreamSpec.parse("https://dns.alidns.com/dns-query"),
        )
        assertEquals(
            DnsUpstreamTarget.Doh(
                url = "https://1.1.1.1/dns-query",
                host = "1.1.1.1",
                port = 443,
                proxyName = null,
            ),
            DnsUpstreamSpec.parse("https://1.1.1.1"),
        )
        assertEquals(DnsUpstreamTarget.SystemDns, DnsUpstreamSpec.parse("system"))
        assertEquals(DnsUpstreamTarget.SystemDns, DnsUpstreamSpec.parse("SYSTEM"))
    }

    @Test
    fun parsesProxyFragmentsWithoutBypassingNonDirectProxies() {
        val directUdp = DnsUpstreamSpec.parse("udp://100.64.0.1:53#DIRECT") as DnsUpstreamTarget.Udp
        assertNull(directUdp.proxyName)

        val proxiedUdp = DnsUpstreamSpec.parse("udp://100.64.0.1:53#ProxyGroup") as DnsUpstreamTarget.Udp
        assertEquals("ProxyGroup", proxiedUdp.proxyName)

        val proxiedDoh = DnsUpstreamSpec.parse("https://dns.google/dns-query#%E9%A6%99%E6%B8%AF&ecs=1.2.3.0/24")
            as DnsUpstreamTarget.Doh
        assertEquals("香港", proxiedDoh.proxyName)
        assertEquals("https://dns.google/dns-query", proxiedDoh.url)

        val directDohWithParams = DnsUpstreamSpec.parse("https://1.1.1.1/dns-query#DIRECT&ecs=1.2.3.0/24")
            as DnsUpstreamTarget.Doh
        assertNull(directDohWithParams.proxyName)
    }

    @Test
    fun marksUnsupportedProtocolsAndOptionsExplicitly() {
        assertTrue(DnsUpstreamSpec.parse("quic://223.5.5.5") is DnsUpstreamTarget.Unsupported)
        assertTrue(DnsUpstreamSpec.parse("h3://dns.google/dns-query") is DnsUpstreamTarget.Unsupported)
        assertTrue(DnsUpstreamSpec.parse("https://dns.google/dns-query#h3=true") is DnsUpstreamTarget.Unsupported)
        assertTrue(DnsUpstreamSpec.parse("https://dns.google/dns-query#skip-cert-verify=true") is DnsUpstreamTarget.Unsupported)
        assertTrue(DnsUpstreamSpec.parse("dhcp://system") is DnsUpstreamTarget.Unsupported)
        assertTrue(DnsUpstreamSpec.parse("rcode://name_error") is DnsUpstreamTarget.Unsupported)
        assertTrue(DnsUpstreamSpec.parse("system#Proxy") is DnsUpstreamTarget.Unsupported)
    }

    @Test
    fun rejectsMalformedUpstreams() {
        assertTrue(DnsUpstreamSpec.parse("") is DnsUpstreamTarget.Invalid)
        assertTrue(DnsUpstreamSpec.parse("   ") is DnsUpstreamTarget.Invalid)
        assertTrue(DnsUpstreamSpec.parse("udp://100.64.0.1:0") is DnsUpstreamTarget.Invalid)
        assertTrue(DnsUpstreamSpec.parse("udp://100.64.0.1:70000") is DnsUpstreamTarget.Invalid)
        assertTrue(DnsUpstreamSpec.parse("udp://:53") is DnsUpstreamTarget.Invalid)
        assertTrue(DnsUpstreamSpec.parse("https://") is DnsUpstreamTarget.Invalid)
        assertTrue(DnsUpstreamSpec.parse("quic://:853") is DnsUpstreamTarget.Invalid)
    }

    @Test
    fun allUiPresetsRemainCanonicalAndCompact() {
        val allPresets = GENERAL_DNS_PRESETS + PURE_IP_DNS_PRESETS
        allPresets.forEach { preset ->
            val parsed = DnsUpstreamSpec.parse(preset.value)
            assertFalse("Preset ${preset.value} should not be invalid", parsed is DnsUpstreamTarget.Invalid)
            assertTrue("Preset label should be concise: ${preset.label}", preset.label.length <= 20)
        }
        // Verify all original preset addresses remain preserved.
        assertEquals(
            listOf(
                "https://dns.alidns.com/dns-query",
                "quic://223.5.5.5",
                "https://doh.pub/dns-query",
                "https://1.1.1.1/dns-query",
                "https://dns.google/dns-query",
                "tls://8.8.8.8",
                "223.5.5.5",
                "119.29.29.29",
                "system",
            ),
            GENERAL_DNS_PRESETS.map { it.value },
        )
        assertEquals(
            listOf("223.5.5.5", "119.29.29.29", "114.114.114.114", "1.1.1.1", "8.8.8.8", "system"),
            PURE_IP_DNS_PRESETS.map { it.value },
        )
        assertEquals("<1 ms", formatUpstreamLatencyLabel(0L))
        assertEquals("24 ms", formatUpstreamLatencyLabel(24L))
        assertEquals("超过 4s 未响应", formatUpstreamTimeoutDetail(4_000L))
        assertEquals("超过 1.5s 未响应", formatUpstreamTimeoutDetail(1_500L))
    }
}
