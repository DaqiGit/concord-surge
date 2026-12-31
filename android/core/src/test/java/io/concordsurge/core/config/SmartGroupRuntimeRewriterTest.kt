package io.concordsurge.core.config

import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.settings.SettingsStore
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.SharedJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SmartGroupRuntimeRewriterTest {

    private fun groupByName(yaml: String, name: String): Map<*, *> {
        val root = LosslessYamlNodeEditor.parseRootMapStrict(yaml)
        val groups = (root["proxy-groups"] as List<*>).map { it as Map<*, *> }
        return groups.first { it["name"] == name }
    }

    @Test
    fun rewritesOnlyUrlTestVariantsToSmartAndPreservesFieldsOtherGroupsAndComments() {
        val yaml = """
            # User header comment
            mode: rule
            proxies:
              - { name: HK-1, type: ss, server: hk.example.com, port: 443, cipher: aes-128-gcm, password: p1 }
              - { name: JP-1, type: ss, server: jp.example.com, port: 443, cipher: aes-128-gcm, password: p2 }
            proxy-groups:
              - name: Proxy
                type: select
                proxies: [Auto, Fallback, LB, Relay, SmartExisting, CustomType]
              - name: Auto
                type: url-test
                url: https://www.gstatic.com/generate_204
                interval: 180
                tolerance: 50
                filter: "HK|JP"
                icon: https://example.com/auto.png
                hidden: true
                lazy: false
                proxies: [HK-1, JP-1]
                use: [provider-a]
              - name: AutoUpper
                type: URL-TEST
                proxies: [HK-1]
              - name: AutoCompact
                type: urltest
                proxies: [JP-1]
              - name: AutoUnderscore
                type: url_test
                proxies: [HK-1]
              - name: Fallback
                type: fallback
                url: https://www.gstatic.com/generate_204
                interval: 300
                proxies: [HK-1, JP-1]
              - name: LB
                type: load-balance
                strategy: consistent-hashing
                proxies: [HK-1, JP-1]
              - name: Relay
                type: relay
                proxies: [HK-1, JP-1]
              - name: SmartExisting
                type: smart
                proxies: [HK-1, JP-1]
              - name: CustomType
                type: my-custom-group
                proxies: [HK-1]
            # Rules comment preserved
            rules:
              - MATCH,Proxy
        """.trimIndent() + "\n"

        val rewritten = SmartGroupRuntimeRewriter.rewriteUrlTestToSmart(yaml)

        // All url-test variants become smart while preserving every attribute.
        val auto = groupByName(rewritten, "Auto")
        assertEquals("smart", auto["type"])
        assertEquals("https://www.gstatic.com/generate_204", auto["url"])
        assertEquals(180, (auto["interval"] as Number).toInt())
        assertEquals(50, (auto["tolerance"] as Number).toInt())
        assertEquals("HK|JP", auto["filter"])
        assertEquals("https://example.com/auto.png", auto["icon"])
        assertEquals(true, auto["hidden"])
        assertEquals(false, auto["lazy"])
        assertEquals(listOf("HK-1", "JP-1"), auto["proxies"])
        assertEquals(listOf("provider-a"), auto["use"])

        assertEquals("smart", groupByName(rewritten, "AutoUpper")["type"])
        assertEquals("smart", groupByName(rewritten, "AutoCompact")["type"])
        assertEquals("smart", groupByName(rewritten, "AutoUnderscore")["type"])

        // Other group types stay untouched.
        assertEquals("select", groupByName(rewritten, "Proxy")["type"])
        assertEquals("fallback", groupByName(rewritten, "Fallback")["type"])
        assertEquals("load-balance", groupByName(rewritten, "LB")["type"])
        assertEquals("consistent-hashing", groupByName(rewritten, "LB")["strategy"])
        assertEquals("relay", groupByName(rewritten, "Relay")["type"])
        assertEquals("smart", groupByName(rewritten, "SmartExisting")["type"])
        assertEquals("my-custom-group", groupByName(rewritten, "CustomType")["type"])

        // Other sections & comments stay untouched.
        assertTrue(rewritten.contains("# User header comment"))
        assertTrue(rewritten.contains("# Rules comment preserved"))
        assertEquals(listOf("MATCH,Proxy"), YamlRuleEditor.listRules(rewritten))
    }

    @Test
    fun returnsOriginalYamlVerbatimWhenNoUrlTestGroupOrUnparseable() {
        val noUrlTest = """
            # Keep exact formatting
            mode: rule
            proxy-groups:
              - name: Proxy
                type: select
                proxies: [DIRECT]
              - name: Auto
                type: smart
                proxies: [DIRECT]
            rules:
              - MATCH,Proxy
        """.trimIndent() + "\n"

        assertSame(noUrlTest, SmartGroupRuntimeRewriter.rewriteUrlTestToSmart(noUrlTest))

        val brokenYaml = "proxy-groups: [\n  unclosed: { "
        assertSame(brokenYaml, SmartGroupRuntimeRewriter.rewriteUrlTestToSmart(brokenYaml))
    }

    @Test
    fun runtimeGuardDoesNotModifyStoredProfileAndRestoresUrlTestWhenDisabled() {
        val rootDir = createTempDirectory("smart-guard-store").toFile()
        try {
            val profileStore = ProfileStore(File(rootDir, "profiles"))
            val originalYaml = """
                mode: rule
                proxies:
                  - { name: HK-1, type: ss, server: hk.example.com, port: 443, cipher: aes-128-gcm, password: p1 }
                proxy-groups:
                  - name: Auto
                    type: url-test
                    url: https://www.gstatic.com/generate_204
                    interval: 300
                    proxies: [HK-1]
                rules:
                  - MATCH,Auto
            """.trimIndent() + "\n"
            val item = profileStore.createProfile("Airport.yaml", originalYaml, activate = true)

            // Enabled: ephemeral runtime copy rewrites url-test -> smart; disk YAML untouched.
            val enabledRuntime = CoreRuntime.applyRuntimeGuards(
                yaml = profileStore.readYaml(item.id),
                settings = CoreSettings(smartUrlTest = true),
            )
            assertEquals("smart", groupByName(enabledRuntime, "Auto")["type"])
            assertEquals(originalYaml, profileStore.readYaml(item.id))

            // Disabled: ephemeral runtime copy preserves original url-test.
            val disabledRuntime = CoreRuntime.applyRuntimeGuards(
                yaml = profileStore.readYaml(item.id),
                settings = CoreSettings(smartUrlTest = false),
            )
            assertEquals("url-test", groupByName(disabledRuntime, "Auto")["type"])
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun blankTemplateAndConvertedSubscriptionDefaultAutoGroupToSmart() {
        val blank = ProfileStore.blankProfileYaml()
        val blankAuto = groupByName(blank, "Auto")
        assertEquals("smart", blankAuto["type"])
        assertEquals("https://www.gstatic.com/generate_204", blankAuto["url"])
        assertEquals(300, (blankAuto["interval"] as Number).toInt())
        assertEquals(listOf("DIRECT"), blankAuto["proxies"])

        val converted = listOf(
            linkedMapOf<String, Any?>(
                "name" to "HK-01",
                "type" to "ss",
                "server" to "hk.example.com",
                "port" to 443,
                "cipher" to "aes-128-gcm",
                "password" to "pass",
            ),
            linkedMapOf<String, Any?>(
                "name" to "JP-01",
                "type" to "ss",
                "server" to "jp.example.com",
                "port" to 443,
                "cipher" to "aes-128-gcm",
                "password" to "pass",
            ),
        )
        val built = LosslessYamlNodeEditor.buildProfileFromConvertedProxies(converted)
        val builtAuto = groupByName(built, "Auto")
        assertEquals("smart", builtAuto["type"])
        assertEquals(listOf("HK-01", "JP-01"), builtAuto["proxies"])
        val builtProxy = groupByName(built, "PROXY")
        assertEquals(listOf("Auto", "DIRECT", "HK-01", "JP-01"), builtProxy["proxies"])
    }

    @Test
    fun coreSettingsDefaultsSmartUrlTestToFalseAndPersistsRoundTrip() {
        assertFalse(CoreSettings().smartUrlTest)

        // Legacy settings JSON without `smartUrlTest` decodes safely to false.
        val legacy = SharedJson.codec.decodeFromString<CoreSettings>("""{"memoryBudget":"BALANCED"}""")
        assertFalse(legacy.smartUrlTest)

        val tempDir = createTempDirectory("smart-settings-store").toFile()
        try {
            val file = File(tempDir, "settings.json")
            val store1 = SettingsStore(file)
            assertFalse(store1.get().smartUrlTest)

            store1.update { it.copy(smartUrlTest = true) }
            assertTrue(store1.get().smartUrlTest)

            // Reload from disk in a fresh SettingsStore instance.
            val store2 = SettingsStore(file)
            assertTrue(store2.get().smartUrlTest)

            store2.update { it.copy(smartUrlTest = false) }
            assertFalse(SettingsStore(file).get().smartUrlTest)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
