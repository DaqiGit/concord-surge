package io.concordsurge.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyDiagnosticsModelsTest {

    @Test
    fun formatsProxyConfigLineInPreferredOrderWithYamlSafeQuoting() {
        val obj = Json.parseToJsonElement(
            """
            {
              "port": 443,
              "type": "vless",
              "name": "🇭🇰 x-CFT-h2-stream",
              "server": "edge.example.com",
              "udp": true,
              "alpn": ["h2", "http/1.1"],
              "xhttp-opts": {"path": "/abc", "mode": "stream-one"}
            }
            """.trimIndent(),
        ).jsonObject

        val line = ProxyConfigLineFormatter.format(obj)
        assertTrue(line.startsWith("- {name: \"🇭🇰 x-CFT-h2-stream\", type: vless, server: edge.example.com, port: 443, udp: true, alpn: [h2, http/1.1], xhttp-opts: {path: /abc, mode: stream-one}}"))
    }

    @Test
    fun parsesPlainAndCloudflareTraceOutboundIps() {
        assertEquals("203.0.113.42" to null, ProxyConfigLineFormatter.parseOutboundIpBody("203.0.113.42\n"))
        assertEquals(
            "198.51.100.8" to "HK",
            ProxyConfigLineFormatter.parseOutboundIpBody("fl=123\nip=198.51.100.8\nloc=hk\n"),
        )
        assertTrue(ProxyConfigLineFormatter.isIpLiteral("198.51.100.8"))
        assertTrue(ProxyConfigLineFormatter.isIpLiteral("2001:db8::1"))
        assertFalse(ProxyConfigLineFormatter.isIpLiteral("edge.example.com"))
    }
}
