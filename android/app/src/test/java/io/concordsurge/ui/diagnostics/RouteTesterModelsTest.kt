package io.concordsurge.ui.diagnostics

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTesterModelsTest {

    @Test
    fun parsesDomainsIpsAndUrls() {
        val domain = RouteTesterParser.parseTarget("api.openai.com")
        assertEquals(ParsedRouteTarget("api.openai.com", 443), domain)

        val domainPort = RouteTesterParser.parseTarget("example.com:8443")
        assertEquals(ParsedRouteTarget("example.com", 8443), domainPort)

        val ipv4Port = RouteTesterParser.parseTarget("1.1.1.1:53")
        assertEquals(ParsedRouteTarget("1.1.1.1", 53), ipv4Port)

        val ipv6Bare = RouteTesterParser.parseTarget("2001:db8::1")
        assertEquals(ParsedRouteTarget("2001:db8::1", 443), ipv6Bare)

        val ipv6Bracket = RouteTesterParser.parseTarget("[2001:db8::1]:8080")
        assertEquals(ParsedRouteTarget("2001:db8::1", 8080), ipv6Bracket)

        val httpsUrl = RouteTesterParser.parseTarget("https://claude.ai/chats?x=1")
        assertNotNull(httpsUrl)
        assertEquals("claude.ai", httpsUrl!!.host)
        assertEquals(443, httpsUrl.port)
        assertEquals("https", httpsUrl.scheme)
        assertTrue(httpsUrl.isUrl)
        assertEquals("https://claude.ai/chats?x=1", httpsUrl.normalizedUrl)

        val httpUrl = RouteTesterParser.parseTarget("http://neverssl.com/test")
        assertNotNull(httpUrl)
        assertEquals("neverssl.com", httpUrl!!.host)
        assertEquals(80, httpUrl.port)
        assertEquals("http", httpUrl.scheme)

        assertNull(RouteTesterParser.parseTarget("   "))
        assertNull(RouteTesterParser.parseTarget("example.com:99999"))
        assertNull(RouteTesterParser.parseTarget("bad host.com"))
    }

    @Test
    fun buildsProbeUrlsProperly() {
        assertEquals(
            "https://api.openai.com",
            RouteTesterParser.buildProbeUrl(ParsedRouteTarget("api.openai.com", 443)),
        )
        assertEquals(
            "http://example.com",
            RouteTesterParser.buildProbeUrl(ParsedRouteTarget("example.com", 80)),
        )
        assertEquals(
            "https://example.com:8443",
            RouteTesterParser.buildProbeUrl(ParsedRouteTarget("example.com", 8443)),
        )
        assertEquals(
            "https://[2001:db8::1]",
            RouteTesterParser.buildProbeUrl(ParsedRouteTarget("2001:db8::1", 443)),
        )
        assertEquals(
            "https://claude.ai/chat",
            RouteTesterParser.buildProbeUrl(
                ParsedRouteTarget("claude.ai", 443, "https", isUrl = true, normalizedUrl = "https://claude.ai/chat"),
            ),
        )
    }

    @Test
    fun buildsRuleMatchParamsWithResolveAndExplain() {
        val params = RouteTesterParser.buildRuleMatchParams(
            RouteMatchRequest(
                target = "api.openai.com",
                port = 443,
                protocol = RouteTestProtocol.UDP,
                process = "com.openai.chatgpt",
                uid = 10234L,
                sni = "api.openai.com",
                resolve = true,
                explain = true,
            ),
        )
        assertEquals("api.openai.com", params["target"]?.jsonPrimitive?.content)
        assertEquals(443, params["port"]?.jsonPrimitive?.intOrNull)
        assertEquals("udp", params["protocol"]?.jsonPrimitive?.content)
        assertEquals("com.openai.chatgpt", params["process"]?.jsonPrimitive?.content)
        assertEquals(10234L, params["uid"]?.jsonPrimitive?.longOrNull)
        assertEquals("api.openai.com", params["sni"]?.jsonPrimitive?.content)
        assertEquals(true, params["resolve"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(true, params["explain"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun parsesFullRuleMatchResult() {
        val raw = """
            {
              "target": "api.openai.com",
              "port": 443,
              "protocol": "tcp",
              "mode": "rule",
              "resolvedIps": ["104.18.7.192", "104.18.6.192"],
              "fakeIp": "198.18.0.42",
              "matched": true,
              "rule": {
                "type": "DOMAIN-SUFFIX",
                "payload": "openai.com",
                "target": "AI",
                "index": 12,
                "source": "provider:ai-rules"
              },
              "finalOutbound": "US-SanJose-01",
              "outboundKind": "snell",
              "chains": ["AI", "US-Auto", "US-SanJose-01"],
              "hops": [
                {
                  "name": "AI",
                  "kind": "select",
                  "picked": "US-Auto",
                  "delayMs": null,
                  "reason": "manual selection"
                },
                {
                  "name": "US-Auto",
                  "kind": "url-test",
                  "picked": "US-SanJose-01",
                  "delayMs": 132,
                  "reason": "lowest delay"
                }
              ],
              "notes": ["DNS resolved via fake-ip pool"]
            }
        """.trimIndent()

        val result = RouteTesterParser.parseRuleMatchResult(raw)
        assertEquals("api.openai.com", result.target)
        assertEquals(443, result.port)
        assertEquals("tcp", result.protocol)
        assertEquals("rule", result.mode)
        assertEquals(listOf("104.18.7.192", "104.18.6.192"), result.resolvedIps)
        assertEquals("198.18.0.42", result.fakeIp)
        assertTrue(result.matched)
        assertNotNull(result.rule)
        assertEquals("DOMAIN-SUFFIX", result.rule!!.type)
        assertEquals("openai.com", result.rule!!.payload)
        assertEquals("AI", result.rule!!.target)
        assertEquals(12, result.rule!!.index)
        assertEquals("#13", result.rule!!.displayIndex)
        assertEquals("规则集 ai-rules", result.rule!!.sourceLabel)
        assertEquals("US-SanJose-01", result.finalOutbound)
        assertEquals("snell", result.outboundKind)
        assertEquals(listOf("AI", "US-Auto", "US-SanJose-01"), result.chains)
        assertEquals(2, result.hops.size)
        assertEquals(132, result.hops[1].delayMs)
        assertEquals(listOf("DNS resolved via fake-ip pool"), result.notes)
    }

    @Test
    fun parsesUnmatchedDirectModeResult() {
        val raw = """
            {
              "target": "example.cn",
              "port": 443,
              "protocol": "tcp",
              "mode": "direct",
              "resolvedIps": [],
              "fakeIp": null,
              "matched": false,
              "rule": null,
              "finalOutbound": "DIRECT",
              "outboundKind": "direct",
              "chains": ["DIRECT"],
              "hops": [],
              "notes": []
            }
        """.trimIndent()

        val result = RouteTesterParser.parseRuleMatchResult(raw)
        assertFalse(result.matched)
        assertNull(result.rule)
        assertEquals("DIRECT", result.finalOutbound)
        assertEquals("direct", result.mode)
    }

    @Test
    fun buildsAndParsesDnsLookupTrace() {
        val params = RouteTesterParser.buildDnsLookupParams("  openai.com ", "all")
        assertEquals("openai.com", params["name"]?.jsonPrimitive?.content)
        assertEquals("ALL", params["qtype"]?.jsonPrimitive?.content)

        val fallbackParams = RouteTesterParser.buildDnsLookupParams("openai.com", "INVALID")
        assertEquals("ALL", fallbackParams["qtype"]?.jsonPrimitive?.content)

        val raw = """
            {
              "query": "openai.com",
              "qtype": "ALL",
              "addresses": ["104.18.7.192", "2606:4700::1"],
              "fakeIp": "198.18.0.5",
              "reverseHost": "openai.com",
              "hostsHit": false,
              "upstream": "https://1.1.1.1/dns-query",
              "cached": true,
              "delayMs": 14,
              "rcode": "NOERROR"
            }
        """.trimIndent()

        val trace = RouteTesterParser.parseDnsLookupResult(raw)
        assertEquals("openai.com", trace.query)
        assertEquals("ALL", trace.qtype)
        assertEquals(listOf("104.18.7.192", "2606:4700::1"), trace.addresses)
        assertEquals("198.18.0.5", trace.fakeIp)
        assertEquals("openai.com", trace.reverseHost)
        assertFalse(trace.hostsHit)
        assertEquals("https://1.1.1.1/dns-query", trace.upstream)
        assertTrue(trace.cached)
        assertEquals(14L, trace.delayMs)
        assertEquals("NOERROR", trace.rcode)
    }
}
