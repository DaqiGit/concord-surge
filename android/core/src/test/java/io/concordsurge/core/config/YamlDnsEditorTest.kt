package io.concordsurge.core.config

import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsFallbackFilterConfig
import io.concordsurge.shared.model.DnsPolicyEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlDnsEditorTest {

    private val baseProfile = """
        # Keep top comment
        mixed-port: 7890
        mode: rule
        dns:
          enable: true
          enhanced-mode: fake-ip
          ipv6: true
          cache-max-size: 4096
          fake-ip-range: 198.18.0.1/16
          default-nameserver:
            - 223.5.5.5
          nameserver:
            - https://doh.pub/dns-query
          nameserver-policy:
            "geosite:cn": 223.5.5.5
            "example.com":
              - 1.1.1.1
              - 8.8.8.8
        proxies:
          - name: NodeA
            type: ss
            server: 1.2.3.4
            port: 8388
            cipher: aes-256-gcm
            password: secret
        rules:
          - MATCH,DIRECT
    """.trimIndent() + "\n"

    @Test
    fun readsAndUpdatesDnsSectionWithoutTouchingOtherSections() {
        val initial = YamlDnsEditor.readDnsConfig(baseProfile)
        assertTrue(initial.hasDnsSection)
        assertTrue(initial.enable)
        assertEquals("fake-ip", initial.enhancedMode)
        assertTrue(initial.ipv6)
        assertEquals(listOf("223.5.5.5"), initial.defaultNameserver)
        assertEquals(listOf("https://doh.pub/dns-query"), initial.nameserver)
        assertEquals(2, initial.nameserverPolicy.size)

        val edited = initial.copy(
            enhancedMode = "redir-host",
            preferH3 = true,
            nameserver = listOf("https://dns.alidns.com/dns-query", "https://1.1.1.1/dns-query"),
            fallback = listOf("tls://8.8.8.8"),
            fallbackFilter = DnsFallbackFilterConfig(geoip = true, geoipCode = "CN", domain = listOf("+.google.com")),
            nameserverPolicy = listOf(DnsPolicyEntry("geosite:cn", listOf("223.5.5.5"))),
        )
        val updatedYaml = YamlDnsEditor.updateDnsConfigInYaml(baseProfile, edited)

        assertTrue(updatedYaml.contains("# Keep top comment"))
        assertTrue(updatedYaml.contains("cache-max-size: 4096"))
        assertTrue(updatedYaml.contains("password: secret"))

        val reread = YamlDnsEditor.readDnsConfig(updatedYaml)
        assertEquals("redir-host", reread.enhancedMode)
        assertTrue(reread.preferH3)
        assertEquals(listOf("https://dns.alidns.com/dns-query", "https://1.1.1.1/dns-query"), reread.nameserver)
        assertEquals(listOf("tls://8.8.8.8"), reread.fallback)
        assertEquals(listOf("+.google.com"), reread.fallbackFilter.domain)
        assertEquals(1, reread.nameserverPolicy.size)
    }

    @Test
    fun insertsDnsSectionWhenAbsent() {
        val minimal = "mode: rule\nrules:\n  - MATCH,DIRECT\n"
        val read = YamlDnsEditor.readDnsConfig(minimal)
        assertFalse(read.hasDnsSection)

        val updated = YamlDnsEditor.updateDnsConfigInYaml(
            minimal,
            DnsConfigState(
                enable = true,
                enhancedMode = "fake-ip",
                nameserver = listOf("223.5.5.5"),
                defaultNameserver = listOf("223.5.5.5"),
            ),
        )
        val reread = YamlDnsEditor.readDnsConfig(updated)
        assertTrue(reread.hasDnsSection)
        assertEquals(listOf("223.5.5.5"), reread.nameserver)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsRespectRulesWithoutProxyServerNameserver() {
        YamlDnsEditor.updateDnsConfigInYaml(
            baseProfile,
            DnsConfigState(
                enable = true,
                respectRules = true,
                nameserver = listOf("223.5.5.5"),
                proxyServerNameserver = emptyList(),
            ),
        )
    }
}
