package io.concordsurge.core.config

import io.concordsurge.core.runtime.ProxyRpcParser
import io.concordsurge.shared.model.DnsMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileMetadataCacheAndPerfTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildLargeProfileYaml(
        proxyCount: Int = 400,
        groupCount: Int = 12,
        ruleCount: Int = 3_000,
    ): String = buildString {
        appendLine("mode: rule")
        appendLine("ipv6: true")
        appendLine("mixed-port: 7890")
        appendLine("dns:")
        appendLine("  enable: true")
        appendLine("  enhanced-mode: fake-ip")
        appendLine("  listen: 127.0.0.1:1053")
        appendLine("  nameserver:")
        appendLine("    - 223.5.5.5")
        appendLine("mitm:")
        appendLine("  enable: true")
        appendLine("  decrypt-tls: false")
        appendLine("  hostname:")
        appendLine("    - \"*.api.example.com\"")
        appendLine("  modules:")
        appendLine("    - name: inline-mod")
        appendLine("      enabled: true")
        appendLine("      text: |")
        appendLine("        #!name=Demo Module")
        appendLine("        [MITM]")
        appendLine("        hostname = %APPEND% example.com")
        appendLine("proxies:")
        for (i in 1..proxyCount) {
            appendLine(
                "  - {name: \"HK-Node-$i\", type: vless, server: \"s$i.example.com\", port: 443, uuid: \"00000000-0000-0000-0000-000000000001\", udp: true, tls: true, servername: \"cdn.example.com\"}",
            )
        }
        appendLine("proxy-groups:")
        for (g in 1..groupCount) {
            appendLine("  - name: Group-$g")
            appendLine("    type: select")
            appendLine("    proxies:")
            for (i in 1..minOf(proxyCount, 40)) {
                appendLine("      - \"HK-Node-$i\"")
            }
            appendLine("      - DIRECT")
        }
        appendLine("rules:")
        appendLine("  - DOMAIN,ads.noisy.test,REJECT-DROP")
        appendLine("  - PROCESS-NAME,com.noisy.app,DIRECT")
        for (r in 1..ruleCount) {
            appendLine("  - DOMAIN-SUFFIX,site$r.example.net,Group-${(r % groupCount) + 1}")
        }
        appendLine("  - MATCH,Group-1")
    }

    @Test
    fun profileStoreBuildEntryAndRepeatedReadsParseYamlOnlyOnce() {
        val yaml = buildLargeProfileYaml(proxyCount = 200, groupCount = 8, ruleCount = 1_500)
        val cache = ProfileMetadataCache(maxEntries = 2)
        val store = ProfileStore(tempFolder.newFolder("profiles"), metadataCache = cache)

        val beforeParses = cache.parseCount
        val created = store.createProfile("LargeSub.yaml", yaml, activate = true)
        assertEquals("buildEntry must parse YAML exactly once", beforeParses + 1L, cache.parseCount)
        assertEquals(200, created.proxyCount)
        assertEquals(8, created.groupCount)
        assertEquals(1_503, created.ruleCount)
        assertNull(created.yamlParseError)

        // Simulate repeated CoreRuntime reads across Dashboard / Configure / Proxies / Rules / Settings / Tailscale / MITM
        var diskReads = 0
        repeat(20) {
            val active = store.activeProfile()
            val meta = cache.getOrParse(active.sha256) {
                diskReads++
                store.readYaml(active.id)
            }
            assertEquals(DnsMode.FAKE_IP, meta.dnsMode)
            assertTrue(meta.mitmConfig.enable)
            assertEquals(200, meta.proxyNodes.size)
            assertEquals(8, meta.yamlGroupNames.size)
            assertEquals(1_503, meta.yamlRules.size)
            assertEquals(1, meta.mitmModules.size)
            assertEquals(1, meta.mitmModuleInlineTexts.size)
            assertEquals(208, meta.dialerTargets.size)
            assertEquals("always", meta.processModeOverride)
            assertEquals(1_502, meta.stormMatcherRules.size)

            val proxyOverview = ProxyRpcParser.parseProxyOverview(null, null, meta)
            assertEquals(200, proxyOverview.nodes.size)
            assertEquals(8, proxyOverview.groups.size)

            val rulesOverview = ProxyRpcParser.parseRulesOverview(null, meta)
            assertEquals(1_503, rulesOverview.yamlRules.size)
        }

        assertEquals("Cached metadata must trigger zero extra YAML parses", beforeParses + 1L, cache.parseCount)
        assertEquals("Cached metadata must trigger zero YAML disk reads", 0, diskReads)
        assertTrue(cache.hitCount >= 20L)
    }

    @Test
    fun benchmarkLargeYamlUncachedDeepCopyVsCachedMetadata() {
        val yaml = buildLargeProfileYaml(proxyCount = 400, groupCount = 12, ruleCount = 3_000)

        // Warmup JIT
        LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        ProfileMetadataCache.parse(yaml, "warmup")

        // Baseline: simulate legacy uncached repeated parseRootMapStrict calls across a single UI refresh cycle
        // (buildEntry x4 + getProxyOverview x2 + getRulesOverview x2 + getSettingsState + getTailscaleOverview + getMitmConfig + listMitmModules x2 = 13 parses)
        val baselineStart = System.nanoTime()
        var baselineCheck = 0
        repeat(3) {
            baselineCheck += LosslessYamlNodeEditor.parseRootMapStrict(yaml).size
            baselineCheck += LosslessYamlNodeEditor.parseRootMapStrict(yaml).size
            baselineCheck += LosslessYamlNodeEditor.parseRootMapStrict(yaml).size
            baselineCheck += LosslessYamlNodeEditor.parseRootMapStrict(yaml).size
            baselineCheck += LosslessYamlNodeEditor.parseRootMapStrict(yaml).size
        }
        val strict5ParsesMs = (System.nanoTime() - baselineStart) / 1_000_000.0

        // Optimized single read-only parse + 15 metadata reads from cache
        val cache = ProfileMetadataCache(maxEntries = 2)
        val optimizedStart = System.nanoTime()
        var optimizedCheck = 0
        repeat(3) { round ->
            val sha = "round-$round"
            val first = cache.getOrParse(sha) { yaml }
            optimizedCheck += first.proxyNodes.size
            repeat(12) {
                val cached = cache.getOrParse(sha) { error("should hit cache") }
                optimizedCheck += cached.yamlGroupNames.size
            }
        }
        val cachedMs = (System.nanoTime() - optimizedStart) / 1_000_000.0

        // Direct comparison: parseRootMapStrict (deepCopy) vs parseRootMapReadOnly (zero-copy)
        val strictSingleStart = System.nanoTime()
        repeat(5) { LosslessYamlNodeEditor.parseRootMapStrict(yaml) }
        val strictSingleMs = (System.nanoTime() - strictSingleStart) / 1_000_000.0

        val readOnlySingleStart = System.nanoTime()
        repeat(5) { LosslessYamlNodeEditor.parseRootMapReadOnly(yaml) }
        val readOnlySingleMs = (System.nanoTime() - readOnlySingleStart) / 1_000_000.0

        println("=== YAML_PERF_BENCHMARK ===")
        println("yaml_chars=%d".format(yaml.length))
        println("strict_15_parses_ms=%.2f".format(strict5ParsesMs))
        println("cached_3_cold_36_warm_ms=%.2f parseCount=%d hitCount=%d".format(cachedMs, cache.parseCount, cache.hitCount))
        println("parseRootMapStrict_5x_ms=%.2f parseRootMapReadOnly_5x_ms=%.2f".format(strictSingleMs, readOnlySingleMs))
        println("===========================")

        assertEquals(3L, cache.parseCount)
        assertEquals(36L, cache.hitCount)
        assertTrue(baselineCheck > 0 && optimizedCheck > 0)
        assertTrue(
            "Cached workflow (${cachedMs}ms) should be significantly faster than repeated strict parses (${strict5ParsesMs}ms)",
            cachedMs < strict5ParsesMs,
        )
    }
}
