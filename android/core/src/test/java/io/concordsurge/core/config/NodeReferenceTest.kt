package io.concordsurge.core.config

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeReferenceTest {

    private val yaml = """
        # head comment
        proxies:
          - {name: hk, type: ss, server: a, port: 1, cipher: none, password: x}
          - {name: us, type: ss, server: b, port: 2, cipher: none, password: x, dialer-proxy: hk}
          - {name: any, type: anytls, server: c, port: 3, password: x, idle-session-timeout: 30}
        proxy-groups:
          - {name: PROXY, type: select, proxies: [hk, us]}
        rule-providers:
          ads: {type: http, behavior: domain, url: "https://e.com/x", proxy: hk}
        sub-rules:
          inner:
            - DOMAIN,sub.com,hk
        rules:
          - DOMAIN,a.com,hk
          - IP-CIDR,1.1.1.0/24,hk,no-resolve
          - AND,((DOMAIN,b.com),(NETWORK,udp)),hk
          - DOMAIN,hk,DIRECT
          - SUB-RULE,(NETWORK,tcp),inner
          - MATCH,PROXY
    """.trimIndent() + "\n"

    private fun root(text: String) = LosslessYamlNodeEditor.parseRootMapStrict(text)
    private fun node(text: String, name: String) =
        LosslessYamlNodeEditor.extractProxyNodes(text).first { it.name == name }.rawMap

    @Test
    fun renamingFollowsIntoGroupsRulesSubRulesAndDialers() {
        val (updated, _) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            yaml, "hk", buildJsonObject { put("name", "hk2") }, emptySet(), listOf("PROXY"),
        )
        assertEquals(
            listOf(
                "DOMAIN,a.com,hk2",
                "IP-CIDR,1.1.1.0/24,hk2,no-resolve",
                "AND,((DOMAIN,b.com),(NETWORK,udp)),hk2",
                "DOMAIN,hk,DIRECT",
                "SUB-RULE,(NETWORK,tcp),inner",
                "MATCH,PROXY",
            ),
            YamlRuleEditor.listRules(updated),
        )
        assertEquals(mapOf("inner" to listOf("DOMAIN,sub.com,hk2")), root(updated)["sub-rules"])
        assertEquals("hk2", node(updated, "us")["dialer-proxy"])
        assertTrue(updated.startsWith("# head comment\n"))
    }

    @Test
    fun deletingSendsRulesToTheGroupAndClearsDialers() {
        val refs = LosslessYamlNodeEditor.findReferences(yaml, "hk")
        assertEquals(listOf("PROXY"), refs.groups)
        assertEquals(4, refs.rules.size)
        assertEquals(listOf("us"), refs.dialers)
        assertEquals(listOf("rule-providers.ads.proxy"), refs.others)
        assertEquals("PROXY", refs.ruleFallback)

        val updated = LosslessYamlNodeEditor.deleteNode(yaml, "hk")
        assertEquals("DOMAIN,a.com,PROXY", YamlRuleEditor.listRules(updated).first())
        assertNull(node(updated, "us")["dialer-proxy"])
        val after = LosslessYamlNodeEditor.findReferences(updated, "hk")
        assertTrue(after.groups.isEmpty() && after.rules.isEmpty() && after.dialers.isEmpty())
    }

    @Test
    fun changingTheProtocolKeepsNothingTheNewOneDoesNotKnow() {
        val snell = "proxies:\n  - {name: n, type: snell, server: s, port: 1, psk: k, version: 5, " +
            "obfs-opts: {mode: tls}, dialer-proxy: d, sni: x.com}\n"
        val (_, vless) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            snell, "n", buildJsonObject { put("type", "vless"); put("uuid", "u") }, emptySet(), emptyList(),
        )
        for (gone in listOf("version", "psk", "obfs-opts", "sni")) assertFalse(gone, vless.containsKey(gone))
        assertEquals(true, vless["tls"])
        assertEquals("x.com", vless["servername"])
        assertEquals("d", vless["dialer-proxy"])
        assertEquals("u", vless["uuid"])
    }

    @Test
    fun anUnknownProtocolKeepsItsTypeAndFields() {
        val data = LosslessYamlNodeEditor.getNodeEditData(yaml, "any")
        assertTrue(data.rawYaml.contains("type: anytls"))
        val (updated, _) = LosslessYamlNodeEditor.upsertNodeFromRawYaml(
            yaml, "any", data.rawYaml.replace("port: 3", "port: 4"), emptyList(),
        )
        assertEquals("anytls", node(updated, "any")["type"])
        assertEquals(30, node(updated, "any")["idle-session-timeout"])
        assertEquals(4, node(updated, "any")["port"])
    }

    @Test
    fun mergeKeysKeepWorkingWhenTheBaseIsOutsideTheEditedSections() {
        val merged = "base: &b {type: ss, port: 1, server: s}\nproxies:\n  - {<<: *b, name: one}\n  - {<<: *b, name: two}\n"
        val updated = LosslessYamlNodeEditor.deleteNode(merged, "one")
        assertEquals("ss", node(updated, "two")["type"])
        assertEquals(root(merged)["base"], root(updated)["base"])
    }

    @Test
    fun anAnchorInsideTheNodeListUsedElsewhereIsNotBroken() {
        val shared = "proxies:\n  - &one {name: one, type: ss, server: s, port: 1}\n  - {name: two, type: ss, server: s, port: 1}\nbackup: *one\n"
        val error = runCatching { LosslessYamlNodeEditor.deleteNode(shared, "two") }.exceptionOrNull()
        assertTrue("$error", error is IllegalStateException)
    }
}
