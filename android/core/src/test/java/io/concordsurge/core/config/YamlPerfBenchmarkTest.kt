package io.concordsurge.core.config

import io.concordsurge.core.runtime.ProxyRpcParser
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.TailscaleConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory

/**
 * Quantitative verification and microbenchmarks for single-pass YAML parsing, read-only zero-copy
 * AST normalization, `ProfileStore` in-memory caching, and 0-parse overlay fast paths on a
 * realistic large Clash subscription profile (500 nodes, 30 groups, 5,000 rules).
 */
class YamlPerfBenchmarkTest {

    private fun buildLargeProfile(
        nodeCount: Int = 500,
        groupCount: Int = 30,
        ruleCount: Int = 5_000,
    ): String = buildString(400_000) {
        append("# Realistic large Clash subscription profile\n")
        append("mixed-port: 7890\n")
        append("allow-lan: false\n")
        append("mode: rule\n")
        append("log-level: info\n")
        append("ipv6: true\n")
        append("dns:\n")
        append("  enable: true\n")
        append("  enhanced-mode: fake-ip\n")
        append("  fake-ip-range: 198.18.0.1/16\n")
        append("  nameserver:\n")
        append("    - 223.5.5.5\n")
        append("    - 119.29.29.29\n")
        append("mitm:\n")
        append("  enable: false\n")
        append("  decrypt-tls: false\n")
        append("  modules:\n")
        append("    - name: \"Sample-Mod\"\n")
        append("      path: \"modules/sample.sgmodule\"\n")
        append("      enabled: true\n")
        append("proxies:\n")
        for (i in 1..nodeCount) {
            append("  - name: \"Node-%03d\"\n".format(i))
            append("    type: vless\n")
            append("    server: node-%03d.example.com\n".format(i))
            append("    port: 443\n")
            append("    uuid: 11111111-1111-1111-1111-%012d\n".format(i))
            append("    tls: true\n")
            append("    udp: true\n")
            append("    servername: cdn-%03d.example.com\n".format(i % 25))
            append("    reality-opts:\n")
            append("      public-key: pubkey-%03d\n".format(i))
            append("      short-id: \"12e4\"\n")
            if (i == 2) {
                append("    dialer-proxy: \"Node-001\"\n")
            }
        }
        append("proxy-groups:\n")
        for (g in 1..groupCount) {
            append("  - name: \"Group-%02d\"\n".format(g))
            append("    type: ${if (g % 2 == 0) "url-test" else "select"}\n")
            append("    proxies:\n")
            val base = ((g - 1) * 15) % nodeCount
            for (k in 0 until 20) {
                val nodeIdx = ((base + k) % nodeCount) + 1
                append("      - \"Node-%03d\"\n".format(nodeIdx))
            }
            if (g == 1) append("      - DIRECT\n")
        }
        append("sub-rules:\n")
        append("  sub-alpha:\n")
        append("    - DOMAIN,sub-a.example.com,Node-001\n")
        append("    - DOMAIN,sub-b.example.com,Group-01\n")
        append("  sub-beta:\n")
        append("    - IP-CIDR,10.0.0.0/8,DIRECT,no-resolve\n")
        append("rules:\n")
        for (r in 1 until ruleCount) {
            val target = if (r % 500 == 0) "Node-001" else "Group-%02d".format((r % groupCount) + 1)
            append("  - DOMAIN-SUFFIX,site-%05d.example.org,%s\n".format(r, target))
        }
        append("  - MATCH,Group-01\n")
    }

    private inline fun <T> measureParsesAndMs(block: () -> T): Triple<T, Long, Double> {
        val parsesBefore = SafeYaml.parseCount.get()
        val t0 = System.nanoTime()
        val result = block()
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        val parses = SafeYaml.parseCount.get() - parsesBefore
        return Triple(result, parses, ms)
    }

    @Test
    fun singlePassParseCountsAndZeroParseOverlaysOnLargeProfile() {
        val yaml = buildLargeProfile(nodeCount = 500, groupCount = 30, ruleCount = 5_000)
        assertTrue("Profile should be >300 KiB, was ${yaml.length}", yaml.length > 300_000)

        // Warmup JVM JIT once
        LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)

        // 1. ProfileStore.createProfile & updateProfileYaml: 1 parse each (was 4!)
        val tempDir = createTempDirectory("yaml-perf-bench").toFile()
        try {
            val store = ProfileStore(tempDir)
            val (created, createParses, createMs) = measureParsesAndMs {
                store.createProfile("Large-Sub", yaml, activate = true)
            }
            assertEquals("ProfileStore.createProfile should parse YAML once", 1L, createParses)
            assertEquals(500, created.proxyCount)
            assertEquals(30, created.groupCount)
            assertEquals(5_000, created.ruleCount)

            val (updatedItem, updateParses, updateMs) = measureParsesAndMs {
                store.updateProfileYaml(created.id, yaml)
            }
            assertEquals("ProfileStore.updateProfileYaml should parse YAML once", 1L, updateParses)
            assertEquals(500, updatedItem.proxyCount)

            // Cached ProfileStore metadata reads (1,000 calls, 0 parses, 0 disk JSON decodes)
            val (_, listParses, list1000Ms) = measureParsesAndMs {
                repeat(1_000) {
                    val active = store.activeProfile()
                    assertEquals(created.id, active.id)
                }
            }
            assertEquals(0L, listParses)

            // 2. ProxyRpcParser.parseProxyOverview: 1 parse (was 2!)
            val groupsJson = buildJsonObject {
                put("order", buildJsonArray { add(JsonPrimitive("Group-01")) })
                put("groups", JsonArray(emptyList()))
                put("nodes", JsonArray(emptyList()))
            }
            val (proxyOverview, proxyOverviewParses, proxyOverviewMs) = measureParsesAndMs {
                ProxyRpcParser.parseProxyOverview(groupsJson, null, yaml)
            }
            assertEquals("parseProxyOverview should parse YAML once", 1L, proxyOverviewParses)
            assertEquals(500, proxyOverview.nodes.size)
            assertEquals(30, proxyOverview.yamlGroupNames.size)

            // 3. ProxyRpcParser.parseRulesOverview: 1 parse (was 2!)
            val (rulesOverview, rulesOverviewParses, rulesOverviewMs) = measureParsesAndMs {
                ProxyRpcParser.parseRulesOverview(null, yaml)
            }
            assertEquals("parseRulesOverview should parse YAML once", 1L, rulesOverviewParses)
            assertEquals(5_000, rulesOverview.yamlRules.size)
            assertEquals(33, rulesOverview.availableTargets.size) // 30 groups + 3 built-in targets

            // 4. LosslessYamlNodeEditor.getNodeEditData: 1 parse (was 2!)
            val (nodeEdit, nodeEditParses, nodeEditMs) = measureParsesAndMs {
                LosslessYamlNodeEditor.getNodeEditData(yaml, "Node-001")
            }
            assertEquals("getNodeEditData should parse YAML once", 1L, nodeEditParses)
            assertTrue(nodeEdit.found)
            assertEquals(30, nodeEdit.availableGroups.size)

            // 5. LosslessYamlNodeEditor.findReferences: 1 parse + hoisted subRules + fast retarget pre-check
            val (refs, refsParses, refsMs) = measureParsesAndMs {
                LosslessYamlNodeEditor.findReferences(yaml, "Node-001")
            }
            assertEquals("findReferences should parse YAML once", 1L, refsParses)
            assertEquals(listOf("Node-002"), refs.dialers)
            assertEquals(10, refs.rules.size) // 9 main rules (500..4500) + 1 sub-rule

            // 6. YamlRuleEditor.replaceRulesIfUnchanged: 2 parses (before + after; was 4!)
            val editedRules = listOf("DOMAIN,fast.example.com,DIRECT") + rulesOverview.yamlRules
            val (savedRulesYaml, ruleSaveParses, ruleSaveMs) = measureParsesAndMs {
                YamlRuleEditor.replaceRulesIfUnchanged(yaml, editedRules, rulesOverview.rulesDigest)
            }
            assertEquals("replaceRulesIfUnchanged should parse twice (before+after)", 2L, ruleSaveParses)
            assertTrue(savedRulesYaml.contains("DOMAIN,fast.example.com,DIRECT"))

            // 7. YamlConfigEditor.prependRuleToYaml: 2 parses on insert, 1 parse when already top (was 4!)
            val (prependedYaml, prependParses, prependMs) = measureParsesAndMs {
                YamlConfigEditor.prependRuleToYaml(yaml, "DOMAIN,top.example.com,DIRECT")
            }
            assertEquals("prependRuleToYaml should parse twice on insert", 2L, prependParses)
            val (_, dedupPrependParses, dedupPrependMs) = measureParsesAndMs {
                YamlConfigEditor.prependRuleToYaml(prependedYaml, "DOMAIN,top.example.com,DIRECT")
            }
            assertEquals("prependRuleToYaml should parse once when already first", 1L, dedupPrependParses)

            // 8. YamlConfigEditor.updateMitmModulesInYaml: 2 parses (was 4!)
            val (_, mitmModParses, mitmModMs) = measureParsesAndMs {
                YamlConfigEditor.updateMitmModulesInYaml(
                    yaml,
                    listOf(MitmModuleItem(name = "Sample-Mod", path = "modules/sample.sgmodule", enabled = false)),
                )
            }
            assertEquals("updateMitmModulesInYaml should parse twice (before+after)", 2L, mitmModParses)

            // 9. YamlDnsEditor.updateDnsConfigInYaml: 2 parses (was 3!)
            val dnsCfg = YamlDnsEditor.readDnsConfig(yaml).copy(enhancedMode = "redir-host")
            val (_, dnsUpdateParses, dnsUpdateMs) = measureParsesAndMs {
                YamlDnsEditor.updateDnsConfigInYaml(yaml, dnsCfg)
            }
            assertEquals("updateDnsConfigInYaml should parse twice (before+after)", 2L, dnsUpdateParses)

            // 10. YamlInternalProxyInjector.applyOverlay: 0 parses when `listeners:` absent!
            val (withInternal, internalParses, internal100Ms) = measureParsesAndMs {
                var out = ""
                repeat(100) {
                    out = YamlInternalProxyInjector.applyOverlay(yaml, 49152)
                }
                out
            }
            assertEquals("YamlInternalProxyInjector fast path must do 0 SnakeYAML parses", 0L, internalParses)
            assertTrue(withInternal.contains("name: ${YamlInternalProxyInjector.INTERNAL_HTTP_LISTENER_NAME}"))

            // 11. YamlTailscaleInjector.applyOverlay: 0 parses when `mesh:` absent and no custom dialer!
            val tsCfg = TailscaleConfig(enable = true, hostname = "bench-device", acceptRoutes = true)
            val (withTs, tsParses, ts100Ms) = measureParsesAndMs {
                var out = ""
                repeat(100) {
                    out = YamlTailscaleInjector.applyOverlay(yaml, tsCfg)
                }
                out
            }
            assertEquals("YamlTailscaleInjector fast path must do 0 SnakeYAML parses", 0L, tsParses)
            assertTrue(withTs.contains("hostname: bench-device"))

            // 12. parseRootMapReadOnly vs parseRootMapStrict wall-time comparison
            val (_, roParses, roMs) = measureParsesAndMs { LosslessYamlNodeEditor.parseRootMapReadOnly(yaml) }
            val (_, strictParses, strictMs) = measureParsesAndMs { LosslessYamlNodeEditor.parseRootMapStrict(yaml) }
            assertEquals(1L, roParses)
            assertEquals(1L, strictParses)

            println("=== YAML_BENCHMARK_RESULT (500 nodes / 30 groups / 5000 rules, ${yaml.length / 1024} KiB) ===")
            println("profileStore_create_ms=%.2f parses=%d".format(createMs, createParses))
            println("profileStore_update_ms=%.2f parses=%d".format(updateMs, updateParses))
            println("profileStore_cachedActive_1000_ms=%.2f parses=%d".format(list1000Ms, listParses))
            println("parseProxyOverview_ms=%.2f parses=%d".format(proxyOverviewMs, proxyOverviewParses))
            println("parseRulesOverview_ms=%.2f parses=%d".format(rulesOverviewMs, rulesOverviewParses))
            println("getNodeEditData_ms=%.2f parses=%d".format(nodeEditMs, nodeEditParses))
            println("findReferences_ms=%.2f parses=%d".format(refsMs, refsParses))
            println("replaceRulesIfUnchanged_ms=%.2f parses=%d".format(ruleSaveMs, ruleSaveParses))
            println("prependRule_insert_ms=%.2f parses=%d | dedup_ms=%.2f parses=%d".format(prependMs, prependParses, dedupPrependMs, dedupPrependParses))
            println("updateMitmModules_ms=%.2f parses=%d".format(mitmModMs, mitmModParses))
            println("updateDnsConfig_ms=%.2f parses=%d".format(dnsUpdateMs, dnsUpdateParses))
            println("internalProxyOverlay_100x_ms=%.2f parses=%d".format(internal100Ms, internalParses))
            println("tailscaleOverlay_100x_ms=%.2f parses=%d".format(ts100Ms, tsParses))
            println("parseRootMapReadOnly_ms=%.2f vs parseRootMapStrict_ms=%.2f".format(roMs, strictMs))
            println("=========================================================================")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun fastHexAndIncrementalRuleDigestMatchLegacyFormatExactly() {
        val sampleRules = List(200) { i -> "DOMAIN-SUFFIX,host-$i.example.com,Group-${i % 5}" }
        val legacyDigest = MessageDigest.getInstance("SHA-256")
            .digest(sampleRules.joinToString("\n", prefix = "${sampleRules.size}\n").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(legacyDigest, YamlRuleEditor.digest(sampleRules))

        val emptyLegacy = MessageDigest.getInstance("SHA-256")
            .digest("0\n".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(emptyLegacy, YamlRuleEditor.digest(emptyList()))

        val allBytes = ByteArray(256) { it.toByte() }
        val expectedHex = allBytes.joinToString("") { "%02x".format(it) }
        assertEquals(expectedHex, bytesToHexLower(allBytes))
    }
}
