package io.concordsurge.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlInternalProxyInjectorTest {

    @Test
    fun injectsInternalHttpListenerWhenProfileHasNoListeners() {
        val yaml = """
            mode: rule
            proxies: []
            rules:
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        val out = YamlInternalProxyInjector.applyOverlay(yaml, 41234)
        val root = LosslessYamlNodeEditor.parseRootMapStrict(out)
        val listeners = root["listeners"] as List<*>
        assertEquals(1, listeners.size)
        val entry = listeners.single() as Map<*, *>
        assertEquals(YamlInternalProxyInjector.INTERNAL_HTTP_LISTENER_NAME, entry["name"])
        assertEquals("http", entry["type"])
        assertEquals("127.0.0.1", entry["listen"])
        assertEquals(41234, (entry["port"] as Number).toInt())
        assertEquals(emptyList<Any>(), entry["users"])
    }

    @Test
    fun preservesExistingListenersAndReplacesPreviousInternalEntryIdempotently() {
        val yaml = """
            mode: rule
            listeners:
              - name: user-socks
                type: socks
                listen: 127.0.0.1
                port: 1080
            proxies: []
        """.trimIndent() + "\n"

        val first = YamlInternalProxyInjector.applyOverlay(yaml, 42001)
        val second = YamlInternalProxyInjector.applyOverlay(first, 42002)
        val root = LosslessYamlNodeEditor.parseRootMapStrict(second)
        val listeners = root["listeners"] as List<*>
        assertEquals(2, listeners.size)
        assertEquals("user-socks", (listeners[0] as Map<*, *>)["name"])
        val internal = listeners[1] as Map<*, *>
        assertEquals(YamlInternalProxyInjector.INTERNAL_HTTP_LISTENER_NAME, internal["name"])
        assertEquals(42002, (internal["port"] as Number).toInt())
    }

    @Test
    fun handlesNullAndInvalidPortGracefully() {
        val yaml = "mode: rule\nlisteners: null\n"
        assertEquals(yaml, YamlInternalProxyInjector.applyOverlay(yaml, 0))
        val out = YamlInternalProxyInjector.applyOverlay(yaml, 43001)
        val listeners = LosslessYamlNodeEditor.parseRootMapStrict(out)["listeners"] as List<*>
        assertEquals(1, listeners.size)
        assertTrue(YamlInternalProxyInjector.pickFreeLoopbackPort() in 1..65535)
    }

    @Test
    fun zeroParseFastPathMatchesFullParserAcrossEdgeCases() {
        val variants = listOf(
            "mode: rule\nproxies: []\nrules:\n  - MATCH,DIRECT", // no trailing newline
            "mode: rule\nproxies: []\nrules:\n  - MATCH,DIRECT\n\n", // trailing blank line
            "---\n# leading comment\nmode: rule\n# listeners: commented out\nrules:\n  - MATCH,DIRECT\n",
            "mode: rule\r\nproxies: []\r\nrules:\r\n  - MATCH,DIRECT\r\n", // CRLF
        )
        for (yaml in variants) {
            val before = SafeYaml.parseCount.get()
            val out = YamlInternalProxyInjector.applyOverlay(yaml, 45678)
            val parses = SafeYaml.parseCount.get() - before
            assertEquals("Expected 0 SnakeYAML parses for fast-path input: $yaml", 0L, parses)

            val root = LosslessYamlNodeEditor.parseRootMapStrict(out)
            val listeners = root["listeners"] as List<*>
            assertEquals(1, listeners.size)
            val entry = listeners.single() as Map<*, *>
            assertEquals(YamlInternalProxyInjector.INTERNAL_HTTP_LISTENER_NAME, entry["name"])
            assertEquals(45678, (entry["port"] as Number).toInt())
        }

        // Fallback edge cases: quoted listeners key (double & single), non-mapping scalars with colons, and sequences
        val quoted = "mode: rule\n\"listeners\":\n  - {name: u, type: socks, listen: 127.0.0.1, port: 1080}\n"
        val quotedOut = YamlInternalProxyInjector.applyOverlay(quoted, 45679)
        assertEquals(2, (LosslessYamlNodeEditor.parseRootMapStrict(quotedOut)["listeners"] as List<*>).size)

        val singleQuoted = "mode: rule\n'listeners':\n  - {name: u, type: socks, listen: 127.0.0.1, port: 1080}\n"
        val singleQuotedOut = YamlInternalProxyInjector.applyOverlay(singleQuoted, 45680)
        assertEquals(2, (LosslessYamlNodeEditor.parseRootMapStrict(singleQuotedOut)["listeners"] as List<*>).size)

        val nonMappingInputs = listOf(
            "- a\n- b\n",
            "http://example.com\n",
            "\"a: b\"\n",
            "'a: b'\n",
        )
        for (nonMapping in nonMappingInputs) {
            assertEquals("Non-mapping input must remain unchanged: $nonMapping", nonMapping, YamlInternalProxyInjector.applyOverlay(nonMapping, 45679))
        }
    }
}
