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

    @Test
    fun parsesServiceProbeResultFromNativeApiSchema() {
        val obj = Json.parseToJsonElement(
            """
            {
              "items": [
                {
                  "name": "ChatGPT",
                  "status": "yes",
                  "region": "US",
                  "ip": "203.0.113.9",
                  "delay": 142,
                  "chains": ["Proxy", "US-01"],
                  "checkedAt": 1735689600000,
                  "epoch": 3,
                  "version": 12
                },
                {
                  "name": "Netflix",
                  "status": "originals",
                  "region": "JP",
                  "delay": 88,
                  "checkedAt": 1735689600500,
                  "epoch": 3,
                  "version": 12
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val result = ProxyDiagnosticsParser.parseServiceProbeResult("US-01", obj)
        assertEquals("US-01", result.proxyName)
        assertEquals(2, result.items.size)
        assertEquals("ChatGPT", result.items[0].name)
        assertEquals("US", result.items[0].region)
        assertEquals("203.0.113.9", result.items[0].ip)
        assertEquals(142L, result.items[0].delayMs)
        assertEquals(listOf("Proxy", "US-01"), result.items[0].chains)
        assertTrue(result.items[0].isUnlocked)

        assertEquals("Netflix", result.items[1].name)
        assertEquals("originals", result.items[1].status)
        assertFalse(result.items[1].isUnlocked)
    }

    @Test
    fun parsesRuleMatchResultIncludingRuleHopsAndNotes() {
        val obj = Json.parseToJsonElement(
            """
            {
              "target": "api.openai.com",
              "port": 443,
              "protocol": "tcp",
              "mode": "rule",
              "resolvedIps": ["104.18.7.192"],
              "fakeIp": "198.18.0.42",
              "matched": true,
              "rule": {
                "type": "DOMAIN-SUFFIX",
                "payload": "openai.com",
                "target": "AI",
                "index": 4,
                "source": "profile"
              },
              "finalOutbound": "US-West",
              "outboundKind": "vless",
              "chains": ["US-West", "AI"],
              "hops": [
                {
                  "name": "AI",
                  "kind": "Selector",
                  "picked": "US-West",
                  "delayMs": 128,
                  "reason": "selected"
                }
              ],
              "notes": ["resolved via Fake-IP"]
            }
            """.trimIndent(),
        ).jsonObject

        val result = ProxyDiagnosticsParser.parseRuleMatchResult(obj)
        assertEquals("api.openai.com", result.target)
        assertEquals(443, result.port)
        assertEquals("tcp", result.protocol)
        assertEquals("rule", result.mode)
        assertEquals(listOf("104.18.7.192"), result.resolvedIps)
        assertEquals("198.18.0.42", result.fakeIp)
        assertTrue(result.matched)
        assertEquals("DOMAIN-SUFFIX", result.rule?.type)
        assertEquals("openai.com", result.rule?.payload)
        assertEquals("AI", result.rule?.target)
        assertEquals(4, result.rule?.index)
        assertEquals("profile", result.rule?.source)
        assertEquals("US-West", result.finalOutbound)
        assertEquals("vless", result.outboundKind)
        assertEquals(listOf("US-West", "AI"), result.chains)
        assertEquals(1, result.hops.size)
        assertEquals("US-West", result.hops[0].picked)
        assertEquals(128, result.hops[0].delayMs)
        assertEquals(listOf("resolved via Fake-IP"), result.notes)

        val unmatched = ProxyDiagnosticsParser.parseRuleMatchResult(
            Json.parseToJsonElement("""{"matched":false,"rule":null,"finalOutbound":"DIRECT"}""").jsonObject,
            fallbackTarget = "1.1.1.1",
        )
        assertEquals("1.1.1.1", unmatched.target)
        assertFalse(unmatched.matched)
        assertEquals(null, unmatched.rule)
        assertEquals("DIRECT", unmatched.finalOutbound)
    }
}
