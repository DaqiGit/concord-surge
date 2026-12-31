package io.concordsurge.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlConfigEditorTest {

    @Test
    fun prependRulePreservesCommentsUnknownProxyFieldsAndDeduplicatesTop() {
        val yaml = """
            # User comment must survive
            proxies:
              - name: snell-v6
                type: snell
                server: 1.2.3.4
                port: 443
                version: 6
                userkey: secret-key
                x-custom-unknown-field: keep-me
            rules:
              # Existing rule comment
              - DOMAIN-SUFFIX,google.com,PROXY
              - MATCH,DIRECT
        """.trimIndent()

        val updated = YamlConfigEditor.prependRuleToYaml(yaml, "DOMAIN,api.example.com,DIRECT")
        assertTrue(updated.contains("# User comment must survive"))
        assertTrue(updated.contains("x-custom-unknown-field: keep-me"))
        assertTrue(updated.indexOf("- DOMAIN,api.example.com,DIRECT") < updated.indexOf("- DOMAIN-SUFFIX,google.com,PROXY"))

        // Calling again with identical top rule must not duplicate.
        val deduped = YamlConfigEditor.prependRuleToYaml(updated, "DOMAIN,api.example.com,DIRECT")
        assertEquals(updated, deduped)
    }

    @Test
    fun updateMitmConfigPreservesLimitsRewritesCommentsAndRoundTrips() {
        val yaml = """
            mode: rule
            # Keep top comment
            mitm:
              enable: false
              decrypt-tls: false
              hostname:
                - "old.example.com"
              url-rewrite:
                - "^https://example\\.com/ad - reject"
              limits:
                capture-entries: 700
                capture-bytes: 8388608
            proxies:
              - name: node-1
                type: vless
                x-preserve: yes
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val updated = YamlConfigEditor.updateMitmConfigInYaml(
            yaml = yaml,
            enable = true,
            decryptTls = true,
            caFingerprint = "AA:BB:CC:DD",
            hostnames = listOf("*.api.test", "-apple.com"),
        )

        assertTrue(updated.contains("# Keep top comment"))
        assertTrue(updated.contains("url-rewrite:"))
        assertTrue(updated.contains("capture-entries: 700"))
        assertTrue(updated.contains("x-preserve: yes"))
        assertFalse(updated.contains("old.example.com"))

        val parsed = YamlConfigEditor.readMitmConfigFromYaml(updated)
        assertTrue(parsed.enable)
        assertTrue(parsed.decryptTls)
        assertEquals("AA:BB:CC:DD", parsed.caFingerprint)
        assertEquals(listOf("*.api.test", "-apple.com"), parsed.hostnames)
    }

    @Test
    fun updateMitmConfigAppendsBlockWhenMissing() {
        val yaml = """
            mode: rule
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val updated = YamlConfigEditor.updateMitmConfigInYaml(
            yaml = yaml,
            enable = true,
            decryptTls = false,
            caFingerprint = "",
            hostnames = listOf("*.httpbin.org"),
        )
        val parsed = YamlConfigEditor.readMitmConfigFromYaml(updated)
        assertTrue(parsed.enable)
        assertFalse(parsed.decryptTls)
        assertEquals("", parsed.caFingerprint)
        assertEquals(listOf("*.httpbin.org"), parsed.hostnames)
    }

    @Test
    fun parseMitmModuleInlineTextsExtractsHeaderPayloads() {
        val yaml = """
            mitm:
              modules:
                - name: "inline-demo"
                  enabled: true
                  text: |
                    #!name=内联模块标题
                    #!icon=https://example.com/inline.png
                    [MITM]
                    hostname = %APPEND% example.com
                - name: "file-demo"
                  path: "modules/file-demo.sgmodule"
                  enabled: true
        """.trimIndent()

        val inline = YamlConfigEditor.parseMitmModuleInlineTexts(yaml)
        assertEquals(1, inline.size)
        assertTrue(inline.getValue("inline-demo").contains("#!name=内联模块标题"))
    }

    @Test
    fun updateMitmModulesPreservesInlineTextAttachmentsCommentsAndHandlesArguments() {
        val yaml = """
            mode: rule
            mitm:
              enable: true
              # keep mitm section comment
              modules:
                # keep inline module comment
                - name: "inline-demo"
                  text: |
                    #!name=内联模块
                    [MITM]
                    hostname = %APPEND% example.com
                  enabled: true
                  attachments:
                    "script.js": "scripts/demo.js"
                # keep file module comment
                - name: "file-demo"
                  path: "modules/file-demo.sgmodule"
                  enabled: true
                  arguments:
                    "old": "val"
            rules:
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        // 1. Write custom arguments to inline-demo and clear arguments on file-demo.
        val current = YamlConfigEditor.parseMitmModules(yaml)
        val withArgs = YamlConfigEditor.updateMitmModulesInYaml(
            yaml,
            current.map { mod ->
                when (mod.name) {
                    "inline-demo" -> mod.copy(arguments = mapOf("flag" to "true", "note" to "line1\nline2"))
                    "file-demo" -> mod.copy(arguments = emptyMap())
                    else -> mod
                }
            },
        )

        assertTrue(withArgs.contains("# keep mitm section comment"))
        assertTrue(withArgs.contains("# keep inline module comment"))
        assertTrue(withArgs.contains("# keep file module comment"))
        assertTrue(withArgs.contains("attachments:"))
        assertTrue(withArgs.contains("script.js"))

        val parsed = YamlConfigEditor.parseMitmModules(withArgs)
        val inlineMod = parsed.first { it.name == "inline-demo" }
        val fileMod = parsed.first { it.name == "file-demo" }
        assertEquals(mapOf("flag" to "true", "note" to "line1\nline2"), inlineMod.arguments)
        assertTrue(inlineMod.hasInlineText)
        assertTrue(fileMod.arguments.isEmpty())

        // Inline text stays lossless across updates without growing extra trailing newlines.
        val inlineTextBefore = YamlConfigEditor.parseMitmModuleInlineTexts(yaml).getValue("inline-demo")
        val inlineTextAfter = YamlConfigEditor.parseMitmModuleInlineTexts(withArgs).getValue("inline-demo")
        assertEquals(inlineTextBefore, inlineTextAfter)

        // 2. Clearing inline-demo arguments removes the `arguments:` key completely.
        val cleared = YamlConfigEditor.updateMitmModulesInYaml(
            withArgs,
            parsed.map { it.copy(arguments = emptyMap()) },
        )
        assertFalse(cleared.contains("arguments:"))
        assertTrue(YamlConfigEditor.parseMitmModules(cleared).all { it.arguments.isEmpty() })
        assertEquals(inlineTextBefore, YamlConfigEditor.parseMitmModuleInlineTexts(cleared).getValue("inline-demo"))
    }
}
