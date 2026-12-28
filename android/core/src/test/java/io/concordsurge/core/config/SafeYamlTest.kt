package io.concordsurge.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

class SafeYamlTest {

    private val flag = "🇭🇰"

    /** A profile whose first emoji starts exactly at char [at]. */
    private fun profileWithEmojiAt(at: Int): String {
        val head = "mode: rule\n# "
        val tail = "\nproxies:\n  - {name: \"$flag 01\", type: ss, server: s, port: 1, cipher: none, password: x}\n" +
            "rules:\n  - MATCH,DIRECT\n"
        return head + "x".repeat(at - head.length) + "😀" + tail
    }

    @Test
    fun theLibraryItselfStillFailsOnAnEmojiAcrossItsBuffer() {
        // When this stops failing, SafeYamlReader is no longer needed.
        val yaml = profileWithEmojiAt(1024)
        val error = runCatching { Load(LoadSettings.builder().build()).loadFromString(yaml) }.exceptionOrNull()
        assertTrue("$error", error is IndexOutOfBoundsException)
    }

    @Test
    fun emojiMayStartAnywhereAroundEveryBufferBoundary() {
        for (at in (1000..1060) + (2030..2070) + (3050..3090)) {
            val yaml = profileWithEmojiAt(at)
            assertEquals("emoji at $at", listOf("$flag 01"), LosslessYamlNodeEditor.extractProxyNodes(yaml).map { it.name })
            assertEquals(listOf("MATCH,DIRECT"), YamlRuleEditor.listRules(yaml))
        }
    }

    @Test
    fun readerNeverSplitsAPairNorFillsTheBuffer() {
        val text = "a😀b😀😀c"
        for (size in 2..8) {
            val reader = SafeYamlReader(text)
            val buffer = CharArray(size)
            val out = StringBuilder()
            while (true) {
                val n = reader.read(buffer, 0, size)
                if (n < 0) break
                assertTrue(n in 1..maxOf(1, size - 1))
                if (n > 1) assertTrue(!Character.isHighSurrogate(buffer[n - 1]))
                out.append(buffer, 0, n)
            }
            assertEquals(text, out.toString())
        }
    }

    @Test
    fun aRealSizedProfileIsParsedAndEditedWithoutLoss() {
        val names = (1..400).map { "$flag 香港 $it 🚀" }
        val rules = (1..3000).map { "DOMAIN-SUFFIX,site$it.example.com,🚀 节点选择" } + "MATCH,🚀 节点选择"
        val yaml = buildString {
            append("mixed-port: 7890\ndns:\n  enable: true\n")
            append("proxies:\n")
            names.forEach { append("  - {name: \"$it\", type: ss, server: s.example.com, port: 443, cipher: aes-128-gcm, password: \"0123\"}\n") }
            append("proxy-groups:\n  - name: 🚀 节点选择\n    type: select\n    proxies:\n")
            names.forEach { append("      - \"$it\"\n") }
            append("rules:\n")
            rules.forEach { append("  - $it\n") }
        }
        assertTrue(yaml.length > 150_000)
        assertNull(LosslessYamlNodeEditor.parseError(yaml))

        val updated = YamlRuleEditor.addRule(yaml, "DOMAIN,new.example.com,DIRECT")
        assertEquals(listOf("DOMAIN,new.example.com,DIRECT") + rules, YamlRuleEditor.listRules(updated))
        val deleted = LosslessYamlNodeEditor.deleteNode(updated, names[7])
        assertEquals(names - names[7], LosslessYamlNodeEditor.extractProxyNodes(deleted).map { it.name })
        assertEquals(rules.size + 1, YamlRuleEditor.listRules(deleted).size)
    }

    @Test
    fun everyFailureIsReportedAsAReadableParseError() {
        val broken = listOf(
            "proxies: [\n",
            "rules:\n  - a\n b: c\n",
            "a: \uD83D",
            "- just\n- a list\n",
            "a: *missing\n",
            "a: &a\n  b: *a\n",
            "a: \u0001\n",
            "node:\n  <<: 5\n",
            "[".repeat(20_000),
        )
        for (yaml in broken) {
            val error = LosslessYamlNodeEditor.parseError(yaml)
            assertNotNull(yaml.take(40), error)
            try {
                YamlRuleEditor.listRules(yaml)
                fail("accepted ${yaml.take(40)}")
            } catch (_: YamlParseException) {
            }
        }
        assertTrue(LosslessYamlNodeEditor.parseError("a: b\nc: d: e\n")!!.contains("第 2 行"))
        assertSame(null, LosslessYamlNodeEditor.parseError(""))
    }

    @Test
    fun hexLookingShortIdsStayText() {
        val node = LosslessYamlNodeEditor.nodeYamlToJson("name: n\ntype: vless\nshort-id: 12e4\nport: 443\n")
        assertEquals("\"12e4\"", node["short-id"].toString())
        assertEquals("443", node["port"].toString())
    }
}
