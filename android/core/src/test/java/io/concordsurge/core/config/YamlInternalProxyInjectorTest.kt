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
}
