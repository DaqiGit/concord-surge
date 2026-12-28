package io.concordsurge.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlRuleEditorTest {

    private val baseYaml = """
        # Keep this header comment
        mixed-port: 7890
        proxies:
          - name: NodeA
            type: snell
            server: a.example.com
            port: 443
            psk: abc
        rules:
          - DOMAIN-SUFFIX,apple.com,DIRECT
          - GEOIP,CN,DIRECT
          - MATCH,PROXY
    """.trimIndent() + "\n"

    @Test
    fun addUpdateMoveDeleteRulesPreserveOtherSections() {
        val withTop = YamlRuleEditor.addRule(baseYaml, "DOMAIN,openai.com,PROXY", atTop = true)
        assertEquals(
            listOf("DOMAIN,openai.com,PROXY", "DOMAIN-SUFFIX,apple.com,DIRECT", "GEOIP,CN,DIRECT", "MATCH,PROXY"),
            YamlRuleEditor.listRules(withTop),
        )

        // Adding at bottom should insert right BEFORE MATCH
        val withBottom = YamlRuleEditor.addRule(withTop, "IP-CIDR,1.1.1.1/32,PROXY,no-resolve", atTop = false)
        assertEquals(
            listOf(
                "DOMAIN,openai.com,PROXY",
                "DOMAIN-SUFFIX,apple.com,DIRECT",
                "GEOIP,CN,DIRECT",
                "IP-CIDR,1.1.1.1/32,PROXY,no-resolve",
                "MATCH,PROXY",
            ),
            YamlRuleEditor.listRules(withBottom),
        )

        // Move index 2 -> 0
        val moved = YamlRuleEditor.moveRule(withBottom, 2, 0)
        assertEquals("GEOIP,CN,DIRECT", YamlRuleEditor.listRules(moved).first())

        // Update index 1
        val updated = YamlRuleEditor.updateRule(moved, 1, "DOMAIN,chatgpt.com,PROXY")
        assertEquals("DOMAIN,chatgpt.com,PROXY", YamlRuleEditor.listRules(updated)[1])

        // Delete index 2
        val deleted = YamlRuleEditor.deleteRule(updated, 2)
        assertEquals(4, YamlRuleEditor.listRules(deleted).size)

        // Other sections & comments preserved
        assertTrue(deleted.contains("# Keep this header comment"))
        assertTrue(deleted.contains("name: NodeA"))
    }
}
