package io.concordsurge.core.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyRpcParserTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesProxyGroupsAndStatesMergedWithYamlMetadata() {
        val groupsJson = json.parseToJsonElement(
            """
            {
              "order": ["GLOBAL", "PROXY", "Auto"],
              "groups": [
                {
                  "name": "GLOBAL",
                  "type": "select",
                  "now": "PROXY",
                  "all": ["PROXY", "HK-Snell", "Sub-Provider-Node", "DIRECT"],
                  "testUrl": "",
                  "hidden": false,
                  "icon": "",
                  "emptyFallback": "DIRECT"
                },
                {
                  "name": "PROXY",
                  "type": "select",
                  "now": "HK-Snell",
                  "all": ["Auto", "HK-Snell", "Sub-Provider-Node", "DIRECT"],
                  "testUrl": "https://www.gstatic.com/generate_204",
                  "hidden": false,
                  "icon": "",
                  "emptyFallback": "DIRECT"
                },
                {
                  "name": "Auto",
                  "type": "url-test",
                  "now": "HK-Snell",
                  "all": ["HK-Snell", "Sub-Provider-Node"],
                  "testUrl": "https://www.gstatic.com/generate_204",
                  "hidden": false,
                  "icon": "",
                  "emptyFallback": "DIRECT"
                }
              ],
              "nodes": [
                { "name": "HK-Snell", "type": "snell", "provider": null },
                { "name": "Sub-Provider-Node", "type": "vless", "provider": "AirportA" },
                { "name": "DIRECT", "type": "direct", "provider": null }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val statesJson = json.parseToJsonElement(
            """
            {
              "proxies": [
                {
                  "name": "HK-Snell",
                  "udp": true,
                  "alive": true,
                  "history": [{ "time": 1700000000000, "delay": 68 }],
                  "extra": []
                },
                {
                  "name": "Sub-Provider-Node",
                  "udp": true,
                  "alive": false,
                  "history": [{ "time": 1700000000000, "delay": 0 }],
                  "extra": []
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val yaml = """
            proxies:
              - name: HK-Snell
                type: snell
                server: hk.example.com
                port: 10086
                version: 5
                psk: abc
                udp: true
            proxy-groups:
              - name: PROXY
                type: select
                proxies: [Auto, HK-Snell, DIRECT]
              - name: Auto
                type: url-test
                proxies: [HK-Snell]
        """.trimIndent()

        val overview = ProxyRpcParser.parseProxyOverview(groupsJson, statesJson, yaml)
        assertEquals(listOf("GLOBAL", "PROXY", "Auto"), overview.groups.map { it.name })
        assertEquals(2, overview.nodes.size)

        val snell = overview.nodes[0]
        assertEquals("HK-Snell", snell.name)
        assertEquals("SNELL v5", snell.protocolBadge)
        assertEquals("hk.example.com", snell.server)
        assertEquals(10086, snell.port)
        assertEquals(68, snell.delayMs)
        assertTrue(snell.editable)
        assertEquals(listOf("PROXY", "Auto"), snell.groups)

        val providerNode = overview.nodes[1]
        assertEquals("Sub-Provider-Node", providerNode.name)
        assertEquals("AirportA", providerNode.provider)
        assertEquals(-1, providerNode.delayMs) // delay == 0 mapped to failed/timeout
        assertFalse(providerNode.editable)
        assertEquals(listOf("PROXY", "Auto"), providerNode.groups)
    }

    @Test
    fun parsesDelayRunEventsAndDecodedLinksAndValidationIssues() {
        val evResult = ProxyRpcParser.parseDelayRunEvent(
            json.parseToJsonElement("""{"type":"result","name":"HK-Snell","url":"https://test","value":84}""").jsonObject,
        )
        assertEquals(ProxyRpcParser.DelayRunParsedEvent.Result("HK-Snell", "https://test", 84), evResult)

        val evDone = ProxyRpcParser.parseDelayRunEvent(
            json.parseToJsonElement("""{"type":"done"}""").jsonObject,
        )
        assertEquals(ProxyRpcParser.DelayRunParsedEvent.Done, evDone)

        val decoded = ProxyRpcParser.parseDecodedLinks(
            json.parseToJsonElement(
                """
                {
                  "results": [
                    [{"name":"JP-01","type":"vless","server":"jp.example.com","port":443}],
                    [],
                    [{"name":"SG-01","type":"ss","server":"sg.example.com","port":8388}]
                  ]
                }
                """.trimIndent(),
            ).jsonObject,
        )
        assertEquals(2, decoded.size)
        assertEquals("JP-01", decoded[0].name)
        assertEquals(8388, decoded[1].port)

        val issues = ProxyRpcParser.parseValidationIssues(
            json.parseToJsonElement(
                """{"issues":[{"path":"proxies[0].port","line":12,"message":"port out of range"}]}""",
            ).jsonObject,
            indexed = false,
        )
        assertEquals(listOf("L12 [proxies[0].port] port out of range"), issues)
    }
}
