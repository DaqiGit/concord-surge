package io.concordsurge.core.config

import io.concordsurge.core.runtime.SubscriptionUpdateCoordinator
import io.concordsurge.shared.model.ProfileHistorySource
import io.concordsurge.shared.model.RulePlacement
import io.concordsurge.shared.model.SUBSCRIPTION_NEEDS_CONFIRMATION
import io.concordsurge.shared.model.SubscriptionUsage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SubscriptionThreeWayMergerTest {

    @Suppress("UNCHECKED_CAST")
    private fun parseMap(yaml: String): Map<String, Any?> =
        LosslessYamlNodeEditor.parseRootMapStrict(yaml)

    @Suppress("UNCHECKED_CAST")
    private fun proxyByName(root: Map<String, Any?>, name: String): Map<String, Any?>? =
        (root["proxies"] as? List<Map<String, Any?>>)?.firstOrNull { it["name"] == name }

    @Suppress("UNCHECKED_CAST")
    private fun groupByName(root: Map<String, Any?>, name: String): Map<String, Any?>? =
        (root["proxy-groups"] as? List<Map<String, Any?>>)?.firstOrNull { it["name"] == name }

    @Test
    fun consecutiveTwoUpdatesPreserveAllLocalEditsWhileAdoptingRemoteChanges() {
        val baseV1 = """
            # Provider header comment
            mixed-port: 7890
            mode: rule
            ipv6: false
            dns:
              enable: true
              enhanced-mode: fake-ip
              nameserver:
                - https://dns.alidns.com/dns-query
            proxies:
              - { name: HK-1, type: ss, server: hk1.example.com, port: 8388, cipher: aes-128-gcm, password: p1 }
              - { name: JP-1, type: ss, server: jp1.example.com, port: 8388, cipher: aes-128-gcm, password: p2 }
              - { name: SG-1, type: ss, server: sg1.example.com, port: 8388, cipher: aes-128-gcm, password: p3 }
            proxy-groups:
              - name: Proxy
                type: select
                proxies:
                  - HK-1
                  - JP-1
                  - SG-1
            rules:
              - DOMAIN-SUFFIX,google.com,Proxy
              - DOMAIN-SUFFIX,cn,DIRECT
              - MATCH,Proxy
        """.trimIndent() + "\n"

        // User edits local:
        // - adds custom proxy My-VPS, modifies HK-1 port -> 9443, deletes SG-1
        // - modifies Proxy group (adds My-VPS at top, removes SG-1) and adds custom group AI
        // - adds top rule, adds bottom rule before MATCH, deletes DOMAIN-SUFFIX,cn,DIRECT
        // - modifies dns.enable/ipv6, adds mitm with a locally installed module + arguments
        val localAfterEdits = """
            mixed-port: 7890
            mode: rule
            ipv6: true
            dns:
              enable: true
              enhanced-mode: fake-ip
              use-hosts: true
              nameserver:
                - https://dns.alidns.com/dns-query
            mitm:
              enable: true
              modules:
                - name: adblock
                  path: modules/adblock.sgmodule
                  enabled: true
                  arguments:
                    mode: strict
            proxies:
              - { name: HK-1, type: ss, server: hk1.example.com, port: 9443, cipher: aes-128-gcm, password: p1 }
              - { name: JP-1, type: ss, server: jp1.example.com, port: 8388, cipher: aes-128-gcm, password: p2 }
              - { name: My-VPS, type: ss, server: vps.me, port: 443, cipher: aes-256-gcm, password: mine }
            proxy-groups:
              - name: Proxy
                type: select
                proxies:
                  - My-VPS
                  - HK-1
                  - JP-1
              - name: AI
                type: select
                proxies:
                  - My-VPS
                  - JP-1
            rules:
              - DOMAIN-SUFFIX,my-top.dev,My-VPS
              - DOMAIN-SUFFIX,google.com,Proxy
              - DOMAIN-SUFFIX,my-bottom.dev,DIRECT
              - MATCH,Proxy
        """.trimIndent() + "\n"

        // Remote update #1: updates JP-1 server, adds US-1, updates Proxy members, adds remote rule, updates dns.listen
        val remoteV2 = """
            # Provider v2 comment
            mixed-port: 7890
            mode: rule
            ipv6: false
            dns:
              enable: true
              listen: 0.0.0.0:1053
              enhanced-mode: fake-ip
              nameserver:
                - https://dns.alidns.com/dns-query
            proxies:
              - { name: HK-1, type: ss, server: hk1-new.example.com, port: 8388, cipher: aes-128-gcm, password: p1 }
              - { name: JP-1, type: ss, server: jp1-v2.example.com, port: 8388, cipher: aes-128-gcm, password: p2 }
              - { name: SG-1, type: ss, server: sg1.example.com, port: 8388, cipher: aes-128-gcm, password: p3 }
              - { name: US-1, type: ss, server: us1.example.com, port: 8388, cipher: aes-128-gcm, password: p4 }
            proxy-groups:
              - name: Proxy
                type: select
                proxies:
                  - HK-1
                  - JP-1
                  - SG-1
                  - US-1
            rules:
              - DOMAIN-SUFFIX,google.com,Proxy
              - DOMAIN-SUFFIX,github.com,Proxy
              - DOMAIN-SUFFIX,cn,DIRECT
              - MATCH,Proxy
        """.trimIndent() + "\n"

        val merge1 = SubscriptionThreeWayMerger.merge(baseV1, localAfterEdits, remoteV2)
        assertFalse(merge1.remoteUnchanged)
        assertTrue(merge1.preservedLocalChanges)
        assertTrue(merge1.mergedYaml.contains("# Provider v2 comment"))

        val root1 = parseMap(merge1.mergedYaml)
        assertEquals(true, root1["ipv6"])
        // Proxies: HK-1 keeps local port 9443 AND adopts remote server hk1-new.example.com!
        val hk1 = proxyByName(root1, "HK-1")!!
        assertEquals(9443, (hk1["port"] as Number).toInt())
        assertEquals("hk1-new.example.com", hk1["server"])
        assertEquals("jp1-v2.example.com", proxyByName(root1, "JP-1")!!["server"])
        assertNotNull(proxyByName(root1, "My-VPS"))
        assertNotNull(proxyByName(root1, "US-1"))
        assertEquals(null, proxyByName(root1, "SG-1")) // locally deleted stays deleted

        // Proxy groups: Proxy has My-VPS (top), HK-1, JP-1, US-1 (remote added), without SG-1; AI group preserved.
        val proxyMembers1 = (groupByName(root1, "Proxy")!!["proxies"] as List<*>).map { it.toString() }
        assertEquals(listOf("My-VPS", "HK-1", "JP-1", "US-1"), proxyMembers1)
        assertNotNull(groupByName(root1, "AI"))

        // Rules: top rule at top, remote github.com adopted, deleted cn rule stays deleted, bottom rule before MATCH.
        val rules1 = YamlRuleEditor.rulesOf(root1)
        assertEquals("DOMAIN-SUFFIX,my-top.dev,My-VPS", rules1.first())
        assertTrue("DOMAIN-SUFFIX,github.com,Proxy" in rules1)
        assertFalse("DOMAIN-SUFFIX,cn,DIRECT" in rules1)
        assertEquals("DOMAIN-SUFFIX,my-bottom.dev,DIRECT", rules1[rules1.size - 2])
        assertEquals("MATCH,Proxy", rules1.last())

        // DNS & MITM: local use-hosts + remote listen both present; local mitm.modules preserved.
        val dns1 = root1["dns"] as Map<*, *>
        assertEquals(true, dns1["use-hosts"])
        assertEquals("0.0.0.0:1053", dns1["listen"])
        val mitm1 = root1["mitm"] as Map<*, *>
        assertEquals(true, mitm1["enable"])
        val modules1 = (mitm1["modules"] as List<*>).map { it as Map<*, *> }
        assertEquals("adblock", modules1.single()["name"])
        assertEquals("strict", (modules1.single()["arguments"] as Map<*, *>)["mode"])

        // Remote update #2 (consecutive update with remoteV2 as new base, merge1.mergedYaml as local):
        val remoteV3 = """
            # Provider v3 comment
            mixed-port: 7890
            mode: rule
            ipv6: false
            dns:
              enable: true
              listen: 0.0.0.0:1053
              enhanced-mode: fake-ip
              nameserver:
                - https://dns.alidns.com/dns-query
            proxies:
              - { name: HK-1, type: ss, server: hk1-v3.example.com, port: 8388, cipher: aes-128-gcm, password: p1 }
              - { name: JP-1, type: ss, server: jp1-v2.example.com, port: 8388, cipher: aes-128-gcm, password: p2 }
              - { name: SG-1, type: ss, server: sg1.example.com, port: 8388, cipher: aes-128-gcm, password: p3 }
              - { name: US-1, type: ss, server: us1.example.com, port: 8388, cipher: aes-128-gcm, password: p4 }
              - { name: TW-1, type: ss, server: tw1.example.com, port: 8388, cipher: aes-128-gcm, password: p5 }
            proxy-groups:
              - name: Proxy
                type: select
                proxies:
                  - HK-1
                  - JP-1
                  - SG-1
                  - US-1
                  - TW-1
            rules:
              - DOMAIN-SUFFIX,google.com,Proxy
              - DOMAIN-SUFFIX,github.com,Proxy
              - DOMAIN-SUFFIX,youtube.com,Proxy
              - DOMAIN-SUFFIX,cn,DIRECT
              - MATCH,Proxy
        """.trimIndent() + "\n"

        val merge2 = SubscriptionThreeWayMerger.merge(remoteV2, merge1.mergedYaml, remoteV3, merge1.shelvedRules)
        val root2 = parseMap(merge2.mergedYaml)
        assertEquals(true, root2["ipv6"])
        assertEquals(9443, (proxyByName(root2, "HK-1")!!["port"] as Number).toInt())
        assertEquals("hk1-v3.example.com", proxyByName(root2, "HK-1")!!["server"])
        assertNotNull(proxyByName(root2, "My-VPS"))
        assertNotNull(proxyByName(root2, "TW-1"))
        assertEquals(null, proxyByName(root2, "SG-1"))
        val proxyMembers2 = (groupByName(root2, "Proxy")!!["proxies"] as List<*>).map { it.toString() }
        assertEquals(listOf("My-VPS", "HK-1", "JP-1", "US-1", "TW-1"), proxyMembers2)
        assertNotNull(groupByName(root2, "AI"))
        val rules2 = YamlRuleEditor.rulesOf(root2)
        assertEquals("DOMAIN-SUFFIX,my-top.dev,My-VPS", rules2.first())
        assertTrue("DOMAIN-SUFFIX,youtube.com,Proxy" in rules2)
        assertFalse("DOMAIN-SUFFIX,cn,DIRECT" in rules2)
        assertEquals("DOMAIN-SUFFIX,my-bottom.dev,DIRECT", rules2[rules2.size - 2])
        assertEquals("MATCH,Proxy", rules2.last())
        val modules2 = ((root2["mitm"] as Map<*, *>)["modules"] as List<*>).map { it as Map<*, *> }
        assertEquals("adblock", modules2.single()["name"])
    }

    @Test
    fun sameFieldConflictsResolveInFavorOfLocal() {
        val base = """
            mode: rule
            dns:
              enhanced-mode: redir-host
              default-nameserver: [223.5.5.5]
            proxies:
              - { name: HK-1, type: ss, server: a.com, port: 8388, cipher: aes-128-gcm, password: old }
            proxy-groups:
              - name: Auto
                type: url-test
                interval: 300
                proxies: [HK-1]
            rules:
              - MATCH,Auto
        """.trimIndent() + "\n"

        val local = """
            mode: global
            dns:
              enhanced-mode: fake-ip
              default-nameserver: [1.1.1.1]
            proxies:
              - { name: HK-1, type: ss, server: a.com, port: 10086, cipher: aes-128-gcm, password: old }
            proxy-groups:
              - name: Auto
                type: url-test
                interval: 120
                proxies: [HK-1]
            rules:
              - MATCH,Auto
        """.trimIndent() + "\n"

        val remote = """
            mode: direct
            dns:
              enhanced-mode: normal
              default-nameserver: [8.8.8.8]
            proxies:
              - { name: HK-1, type: ss, server: a.com, port: 443, cipher: aes-128-gcm, password: new }
            proxy-groups:
              - name: Auto
                type: url-test
                interval: 600
                proxies: [HK-1]
            rules:
              - MATCH,Auto
        """.trimIndent() + "\n"

        val merged = SubscriptionThreeWayMerger.merge(base, local, remote)
        val root = parseMap(merged.mergedYaml)
        assertEquals("global", root["mode"])
        val dns = root["dns"] as Map<*, *>
        assertEquals("fake-ip", dns["enhanced-mode"])
        assertEquals(listOf("1.1.1.1"), dns["default-nameserver"])
        val hk = proxyByName(root, "HK-1")!!
        assertEquals(10086, (hk["port"] as Number).toInt()) // conflict -> local wins
        assertEquals("new", hk["password"]) // non-conflicting remote change adopted
        val auto = groupByName(root, "Auto")!!
        assertEquals(120, (auto["interval"] as Number).toInt()) // conflict -> local wins
    }

    @Test
    fun shelvesDanglingRulesAndAutoRestoresWhenTargetReturnsAndGuardsEmptyGroup() {
        val baseV1 = """
            proxies:
              - { name: HK-1, type: ss, server: hk.com, port: 443, cipher: aes-128-gcm, password: p }
              - { name: US-Special, type: ss, server: us.com, port: 443, cipher: aes-128-gcm, password: p }
            proxy-groups:
              - name: Proxy
                type: select
                proxies: [HK-1, US-Special]
            rules:
              - DOMAIN-SUFFIX,google.com,Proxy
              - MATCH,Proxy
        """.trimIndent() + "\n"

        // User pins a custom top rule targeting US-Special and a custom group whose only member is US-Special.
        val localV1 = """
            proxies:
              - { name: HK-1, type: ss, server: hk.com, port: 443, cipher: aes-128-gcm, password: p }
              - { name: US-Special, type: ss, server: us.com, port: 443, cipher: aes-128-gcm, password: p }
            proxy-groups:
              - name: Proxy
                type: select
                proxies: [HK-1, US-Special]
              - name: USOnly
                type: select
                proxies: [US-Special]
            rules:
              - DOMAIN-SUFFIX,openai.com,US-Special
              - DOMAIN-SUFFIX,google.com,Proxy
              - DOMAIN-SUFFIX,claude.ai,US-Special
              - MATCH,Proxy
        """.trimIndent() + "\n"

        // Remote update #1 temporarily removes US-Special.
        val remoteWithoutUs = """
            proxies:
              - { name: HK-1, type: ss, server: hk.com, port: 443, cipher: aes-128-gcm, password: p }
            proxy-groups:
              - name: Proxy
                type: select
                proxies: [HK-1]
            rules:
              - DOMAIN-SUFFIX,google.com,Proxy
              - MATCH,Proxy
        """.trimIndent() + "\n"

        val step1 = SubscriptionThreeWayMerger.merge(baseV1, localV1, remoteWithoutUs, nowMs = 1_000L)
        assertEquals(2, step1.newlyShelvedRules.size)
        assertEquals(2, step1.shelvedRules.size)
        assertEquals(RulePlacement.TOP, step1.shelvedRules[0].placement)
        assertEquals(RulePlacement.BOTTOM, step1.shelvedRules[1].placement)

        val root1 = parseMap(step1.mergedYaml)
        val rules1 = YamlRuleEditor.rulesOf(root1)
        assertEquals(listOf("DOMAIN-SUFFIX,google.com,Proxy", "MATCH,Proxy"), rules1)
        // USOnly group had all explicit members disappear -> falls back to DIRECT so validation never fails.
        assertEquals(listOf("DIRECT"), groupByName(root1, "USOnly")!!["proxies"])

        // Remote update #2 restores US-Special!
        val remoteWithUsBack = """
            proxies:
              - { name: HK-1, type: ss, server: hk.com, port: 443, cipher: aes-128-gcm, password: p }
              - { name: US-Special, type: ss, server: us2.com, port: 443, cipher: aes-128-gcm, password: p }
            proxy-groups:
              - name: Proxy
                type: select
                proxies: [HK-1, US-Special]
            rules:
              - DOMAIN-SUFFIX,google.com,Proxy
              - DOMAIN-SUFFIX,github.com,Proxy
              - MATCH,Proxy
        """.trimIndent() + "\n"

        val step2 = SubscriptionThreeWayMerger.merge(
            baseYaml = remoteWithoutUs,
            localYaml = step1.mergedYaml,
            remoteYaml = remoteWithUsBack,
            previouslyShelvedRules = step1.shelvedRules,
            nowMs = 2_000L,
        )
        assertTrue(step2.shelvedRules.isEmpty())
        assertEquals(
            listOf("DOMAIN-SUFFIX,openai.com,US-Special", "DOMAIN-SUFFIX,claude.ai,US-Special"),
            step2.restoredRules,
        )
        val rules2 = YamlRuleEditor.rulesOf(parseMap(step2.mergedYaml))
        assertEquals("DOMAIN-SUFFIX,openai.com,US-Special", rules2.first())
        assertEquals("DOMAIN-SUFFIX,claude.ai,US-Special", rules2[rules2.size - 2])
        assertEquals("MATCH,Proxy", rules2.last())
    }

    @Test
    fun unchangedRemoteShaSkipsMergeAndReload() {
        val base = "mode: rule\nproxies:\n  - { name: HK-1, type: ss, server: a.com, port: 443 }\n"
        val local = "mode: global\nproxies:\n  - { name: HK-1, type: ss, server: a.com, port: 443 }\n"

        val res = SubscriptionThreeWayMerger.merge(base, local, base)
        assertTrue(res.remoteUnchanged)
        assertEquals(local, res.mergedYaml)
        assertTrue(res.preservedLocalChanges)
    }

    @Test
    fun coordinatorHandlesValidationFailureWithoutOverwritingBaseline() = runBlocking {
        val root = createTempDirectory("sub-coord-fail").toFile()
        try {
            val baseStore = SubscriptionBaseStore(File(root, "base"))
            val profileStore = ProfileStore(File(root, "profiles"), subscriptionBaseStore = baseStore)
            val baseYaml = "mode: rule\nproxies:\n  - { name: HK-1, type: ss, server: a.com, port: 443 }\n"
            val item = profileStore.createProfile(
                name = "Airport",
                yamlContent = baseYaml,
                sourceUrl = "https://example.com/sub",
                activate = true,
            )
            baseStore.saveBase(item.id, baseYaml, timestampMs = 100L)

            val coordinator = SubscriptionUpdateCoordinator(profileStore, baseStore, nowMs = { 200L })
            val remoteV2 = "mode: rule\nproxies:\n  - { name: HK-1, type: ss, server: b.com, port: 443 }\n"

            val failure = runCatching {
                coordinator.applyDownloadedUpdate(
                    target = item,
                    remoteYaml = remoteV2,
                    usage = null,
                    source = ProfileHistorySource.SUBSCRIPTION,
                ) { _, _, _, _ ->
                    throw IllegalStateException("core validation failed")
                }
            }
            assertTrue(failure.isFailure)
            // Old config and old baseline remain completely intact.
            assertEquals(baseYaml, profileStore.readYaml(item.id))
            assertEquals(baseYaml, baseStore.readBase(item.id)!!.baseYaml)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun coordinatorRequiresFirstTimeConfirmationForLegacyProfileThenAutoMergesNextTime() = runBlocking {
        val root = createTempDirectory("sub-coord-legacy").toFile()
        try {
            var now = 10_000L
            val baseStore = SubscriptionBaseStore(File(root, "base"))
            val profileStore = ProfileStore(File(root, "profiles"), subscriptionBaseStore = baseStore)

            val initialLocal = """
                mode: rule
                proxies:
                  - { name: Old-Node, type: ss, server: old.com, port: 443 }
                rules:
                  - MATCH,Old-Node
            """.trimIndent() + "\n"
            val item = profileStore.createProfile(
                name = "LegacySub",
                yamlContent = initialLocal,
                sourceUrl = "https://example.com/legacy",
                activate = true,
            )
            assertFalse(baseStore.hasBase(item.id))

            val coordinator = SubscriptionUpdateCoordinator(profileStore, baseStore, nowMs = { now })

            // Case A: identical content silently establishes baseline without prompting.
            val sameRes = coordinator.applyDownloadedUpdate(
                target = item,
                remoteYaml = initialLocal,
                usage = SubscriptionUsage(upload = 10, download = 20, total = 100),
                source = ProfileHistorySource.SUBSCRIPTION,
            ) { _, _, _, _ -> error("should not commit when content is identical") }
            assertTrue(sameRes.ok)
            assertTrue(baseStore.hasBase(item.id))

            // Reset baseline to test Case B: differing content triggers first-time diff confirmation.
            baseStore.deleteBase(item.id)
            assertFalse(baseStore.hasBase(item.id))

            val remoteV1 = """
                mode: rule
                proxies:
                  - { name: HK-1, type: ss, server: hk1.com, port: 443 }
                rules:
                  - DOMAIN-SUFFIX,google.com,HK-1
                  - MATCH,HK-1
            """.trimIndent() + "\n"

            var commitCount = 0
            val firstAttempt = coordinator.applyDownloadedUpdate(
                target = item,
                remoteYaml = remoteV1,
                usage = SubscriptionUsage(upload = 1, download = 2, total = 10),
                source = ProfileHistorySource.SUBSCRIPTION,
            ) { _, _, _, _ ->
                commitCount++
                emptyList()
            }
            assertFalse(firstAttempt.ok)
            assertEquals(SUBSCRIPTION_NEEDS_CONFIRMATION, firstAttempt.data)
            assertEquals(0, commitCount)
            assertEquals(initialLocal, profileStore.readYaml(item.id))
            assertFalse(baseStore.hasBase(item.id))

            // Diff preview is generated on-demand and contains non-empty hunks.
            val preview = coordinator.getPendingPreview(item.id)
            assertEquals(null, preview.error)
            assertEquals("LegacySub", preview.profileName)
            assertTrue(preview.addedLines > 0)
            assertTrue(preview.removedLines > 0)
            assertTrue(preview.hunks.isNotEmpty())

            // User confirms -> commits remoteV1 and establishes baseline.
            val confirmed = coordinator.confirmPendingUpdate(item.id) { target, yaml, usage, _ ->
                commitCount++
                profileStore.updateProfileYaml(target.id, yaml, subscription = usage)
                emptyList()
            }
            assertTrue(confirmed.ok)
            assertEquals(1, commitCount)
            assertEquals(remoteV1, profileStore.readYaml(item.id))
            assertEquals(remoteV1, baseStore.readBase(item.id)!!.baseYaml)

            // User now makes a local edit (adds custom top rule), then triggers a second update.
            val locallyEdited = """
                mode: rule
                proxies:
                  - { name: HK-1, type: ss, server: hk1.com, port: 443 }
                rules:
                  - DOMAIN-SUFFIX,my-local.dev,DIRECT
                  - DOMAIN-SUFFIX,google.com,HK-1
                  - MATCH,HK-1
            """.trimIndent() + "\n"
            profileStore.updateProfileYaml(item.id, locallyEdited)

            val remoteV2 = """
                mode: rule
                proxies:
                  - { name: HK-1, type: ss, server: hk1.com, port: 443 }
                  - { name: JP-1, type: ss, server: jp1.com, port: 443 }
                rules:
                  - DOMAIN-SUFFIX,google.com,HK-1
                  - DOMAIN-SUFFIX,github.com,JP-1
                  - MATCH,HK-1
            """.trimIndent() + "\n"

            // Second update automatically runs three-way merge without prompting!
            val secondUpdate = coordinator.applyDownloadedUpdate(
                target = item,
                remoteYaml = remoteV2,
                usage = SubscriptionUsage(upload = 5, download = 6, total = 10),
                source = ProfileHistorySource.SUBSCRIPTION,
            ) { target, yaml, usage, _ ->
                commitCount++
                profileStore.updateProfileYaml(target.id, yaml, subscription = usage)
                emptyList()
            }
            assertTrue(secondUpdate.ok)
            assertEquals(2, commitCount)
            val finalRoot = parseMap(profileStore.readYaml(item.id))
            assertNotNull(proxyByName(finalRoot, "JP-1"))
            val finalRules = YamlRuleEditor.rulesOf(finalRoot)
            assertEquals("DOMAIN-SUFFIX,my-local.dev,DIRECT", finalRules.first())
            assertTrue("DOMAIN-SUFFIX,github.com,JP-1" in finalRules)

            // Remote unchanged on third update -> skips commit, updates metadata only.
            now += 1_000L
            val thirdUpdate = coordinator.applyDownloadedUpdate(
                target = item,
                remoteYaml = remoteV2,
                usage = SubscriptionUsage(upload = 9, download = 9, total = 10),
                source = ProfileHistorySource.SUBSCRIPTION,
            ) { _, _, _, _ ->
                commitCount++
                emptyList()
            }
            assertTrue(thirdUpdate.ok)
            assertEquals(2, commitCount)
            val refreshedMeta = profileStore.listProfiles().second.first { it.id == item.id }
            assertEquals(9L, refreshedMeta.subscription?.upload)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun coordinatorClearsPendingOnCancelAndTtlExpiry() = runBlocking {
        val root = createTempDirectory("sub-coord-ttl").toFile()
        try {
            var now = 1_000L
            val baseStore = SubscriptionBaseStore(File(root, "base"))
            val profileStore = ProfileStore(File(root, "profiles"), subscriptionBaseStore = baseStore)
            val item = profileStore.createProfile(
                name = "LegacyTtl",
                yamlContent = "mode: rule\n",
                sourceUrl = "https://example.com/sub",
                activate = true,
            )
            val coordinator = SubscriptionUpdateCoordinator(
                profileStore = profileStore,
                baseStore = baseStore,
                nowMs = { now },
                pendingTtlMs = 5_000L,
            )

            val pendingRes = coordinator.applyDownloadedUpdate(
                target = item,
                remoteYaml = "mode: global\n",
                usage = null,
                source = ProfileHistorySource.SUBSCRIPTION,
            ) { _, _, _, _ -> emptyList() }
            assertEquals(SUBSCRIPTION_NEEDS_CONFIRMATION, pendingRes.data)
            assertEquals(null, coordinator.getPendingPreview(item.id).error)

            // Cancel immediately clears pending slot.
            coordinator.clearPending(item.id)
            assertNotNull(coordinator.getPendingPreview(item.id).error)

            // Re-stage and advance past TTL -> preview and confirm both expire cleanly.
            coordinator.applyDownloadedUpdate(
                target = item,
                remoteYaml = "mode: direct\n",
                usage = null,
                source = ProfileHistorySource.SUBSCRIPTION,
            ) { _, _, _, _ -> emptyList() }
            now += 10_000L
            assertNotNull(coordinator.getPendingPreview(item.id).error)
            val expiredConfirm = coordinator.confirmPendingUpdate(item.id) { _, _, _, _ -> emptyList() }
            assertFalse(expiredConfirm.ok)
        } finally {
            root.deleteRecursively()
        }
    }
}
