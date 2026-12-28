package io.concordsurge.core.config

import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.MemoryBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class YamlAuditRegressionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun root(yaml: String) = LosslessYamlNodeEditor.parseRootMapStrict(yaml)

    @Test
    fun rulesWithSequenceAtKeyIndentAreReplacedCompletely() {
        val yaml = "mode: rule\nrules:\n- DOMAIN,a.com,DIRECT\n- MATCH,PROXY\ndns:\n  enable: true\n"
        val updated = YamlRuleEditor.addRule(yaml, "DOMAIN,b.com,PROXY")
        assertEquals(listOf("DOMAIN,b.com,PROXY", "DOMAIN,a.com,DIRECT", "MATCH,PROXY"), YamlRuleEditor.listRules(updated))
        assertEquals(mapOf("enable" to true), root(updated)["dns"])
    }

    @Test
    fun flowStyleRulesKeepTheirCommas() {
        val yaml = "rules: ['DOMAIN,a.com,DIRECT', 'MATCH,PROXY']\n"
        val updated = YamlConfigEditor.prependRuleToYaml(yaml, "DOMAIN,b.com,REJECT")
        assertEquals(listOf("DOMAIN,b.com,REJECT", "DOMAIN,a.com,DIRECT", "MATCH,PROXY"), YamlRuleEditor.listRules(updated))
    }

    @Test
    fun trailingCommentsAreNotPartOfARule() {
        val yaml = "rules:\n  - DOMAIN,a.com,DIRECT # office\n  - MATCH,PROXY\n"
        assertEquals("DOMAIN,a.com,DIRECT", YamlRuleEditor.listRules(yaml).first())
    }

    @Test
    fun editingAnUnreadableProfileFailsInsteadOfDroppingItsContent() {
        val broken = "proxies:\n  - {name: a, type: ss\nrules: [\n"
        assertNotNull(runCatching { YamlRuleEditor.addRule(broken, "MATCH,DIRECT") }.exceptionOrNull())
        assertNotNull(
            runCatching {
                LosslessYamlNodeEditor.upsertNodeFromRawYaml(
                    broken, null, "name: b\ntype: ss\nserver: s\nport: 1\n", emptyList(),
                )
            }.exceptionOrNull(),
        )
    }

    @Test
    fun ambiguousStringsStayQuotedWhenWrittenBack() {
        val yaml = "proxies: []\nproxy-groups: []\n"
        val node = "name: n\ntype: ss\nserver: s\nport: 443\npassword: \"0123\"\nshort-id: \"1e5\"\nflag: \"yes\"\n"
        val (updated, _) = LosslessYamlNodeEditor.upsertNodeFromRawYaml(yaml, null, node, emptyList())
        assertTrue(updated, updated.contains("password: \"0123\""))
        assertTrue(updated, updated.contains("short-id: \"1e5\""))
        assertTrue(updated, updated.contains("flag: \"yes\""))
        assertTrue(updated, updated.contains("port: 443"))
    }

    @Test
    fun mergeKeysAreExpanded() {
        val yaml = "base: &b {type: ss, port: 1}\nproxies:\n  - <<: *b\n    name: one\n    server: s\n"
        val node = (root(yaml)["proxies"] as List<*>).single() as Map<*, *>
        assertEquals("ss", node["type"])
        assertEquals("one", node["name"])
        assertFalse(node.containsKey("<<"))
    }

    @Test
    fun dnsModeIsEditedInEveryLayout() {
        val block = "# keep\ndns:\n  enable: true\n  enhanced-mode: fake-ip # why\n  nameserver:\n  - 1.1.1.1\nmode: rule\n"
        val changed = YamlConfigEditor.setDnsMode(block, DnsMode.REDIR_HOST)
        assertTrue(changed.startsWith("# keep\n"))
        assertEquals("redir-host", (root(changed)["dns"] as Map<*, *>)["enhanced-mode"])
        assertEquals(listOf("1.1.1.1"), (root(changed)["dns"] as Map<*, *>)["nameserver"])
        assertEquals("rule", root(changed)["mode"])

        val flow = YamlConfigEditor.setDnsMode("dns: {enable: true}\nmode: rule\n", DnsMode.FAKE_IP)
        assertEquals(mapOf("enhanced-mode" to "fake-ip", "enable" to true), root(flow)["dns"])

        val absent = YamlConfigEditor.setDnsMode("mode: rule\n", DnsMode.REDIR_HOST)
        assertEquals(true, (root(absent)["dns"] as Map<*, *>)["enable"])
    }

    @Test
    fun memoryBudgetsScaleMitmLimitsButRespectTheUsersOwn() {
        val minimal = YamlMemoryGuard.applyConservativeMitmLimits(
            "mitm:\n  limits:\n    capture-entries: 1234\n    capture-bytes: 8388608\n",
            YamlMemoryGuard.limitsFor(MemoryBudget.MINIMAL),
        )
        val limits = (root(minimal)["mitm"] as Map<*, *>)["limits"] as Map<*, *>
        assertEquals(1234, limits["capture-entries"])
        assertEquals(4 * 1024 * 1024, limits["capture-bytes"])
        val sizes = MemoryBudget.entries.map { YamlMemoryGuard.limitsFor(it).captureBytes }
        assertEquals(sizes.sorted(), sizes)
    }

    @Test
    fun watchdogLimitLeavesRoomForTheBareProcess() {
        val rss = 150L * 1024 * 1024
        for (budget in MemoryBudget.entries) {
            val limit = YamlMemoryGuard.watchdogLimitBytes(budget, rss)
            assertTrue(limit - YamlMemoryGuard.watchdogMarginBytes(budget) > rss)
            assertTrue(limit >= rss + budget.megabytes * 1024L * 1024L)
        }
    }

    @Test
    fun damagedProfileIndexIsRebuiltFromTheFiles() {
        val dir = folder.newFolder("profiles")
        val store = ProfileStore(dir)
        store.createProfile("mine", "mode: direct\n", null, activate = true)
        val index = dir.listFiles().orEmpty().single { it.extension == "json" && "index" in it.name || it.name == "index.json" }
        index.writeText("{ broken")
        val profiles = ProfileStore(File(dir.path)).listProfiles().second
        assertEquals(2, profiles.size)
        assertTrue(profiles.any { ProfileStore(dir).readYaml(it.id) == "mode: direct\n" })
    }
}
