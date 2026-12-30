package io.concordsurge.ui.stats

import io.concordsurge.shared.model.DnsStormTarget
import io.concordsurge.shared.model.HitTargetItem
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.StormAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StormRuleMatcherTest {

    private fun sampleStats(): PolicyStatsSnapshot = PolicyStatsSnapshot(
        totalHits = 120L,
        rejectHits = 60L,
        rejectRecentMinute = 42,
        rejectPeakPerMinute = 42,
        storms = listOf(
            StormAlert(
                policy = "REJECT",
                recentMinuteHits = 42,
                peakPerMinute = 42,
                topHost = "ads.noisy.test",
                topHostRecentHits = 30,
                topApp = "com.noisy.app",
                topAppUid = 10200,
                topAppRecentHits = 35,
                severity = "medium",
            ),
        ),
        hotRejectTargets = listOf(
            HitTargetItem(key = "ads.noisy.test", policy = "REJECT", hits = 30, recentMinuteHits = 30),
            HitTargetItem(key = "other.ad.net", policy = "REJECT", hits = 12, recentMinuteHits = 12),
            HitTargetItem(key = "198.51.100.9", policy = "REJECT", hits = 8, recentMinuteHits = 8),
        ),
        hotRejectApps = listOf(
            HitTargetItem(key = "com.noisy.app", uid = 10200, policy = "REJECT", hits = 35, recentMinuteHits = 35),
            HitTargetItem(key = "com.other.app", uid = 10201, policy = "REJECT", hits = 10, recentMinuteHits = 10),
        ),
        dnsTotalHits = 80L,
        dnsRecentMinute = 35,
        dnsPeakPerMinute = 35,
        dnsFailedHits = 25L,
        hotDnsDomains = listOf(
            DnsStormTarget(domain = "spam.nxdomain.test", hits = 25, recentMinuteHits = 25, failedHits = 20),
            DnsStormTarget(domain = "keep.dns.test", hits = 10, recentMinuteHits = 10, failedHits = 5),
        ),
    )

    @Test
    fun permanentDomainAndSuffixRulesHideMatchingStormOnlyAndPersistAcrossRefresh() {
        val stats = sampleStats()
        // Baseline (cancel/failure -> no rule added): everything stays visible.
        val emptyMatcher = StormRuleMatcher.from(RulesOverview(), PerAppConfig())
        assertTrue(emptyMatcher.hasVisibleActiveRejectStorm(stats))
        assertEquals(3, emptyMatcher.visibleHotRejectTargets(stats).size)
        assertEquals(2, emptyMatcher.visibleHotRejectApps(stats).size)
        assertTrue(emptyMatcher.hasVisibleDnsStorm(stats))

        // Add permanent DOMAIN-SUFFIX remediation rule for noisy.test.
        val withSuffix = RulesOverview(
            yamlRules = listOf(
                "DOMAIN-SUFFIX,noisy.test,REJECT-DROP",
                "RULE-SET,adblock,REJECT",
            ),
        )
        val matcher = StormRuleMatcher.from(withSuffix, PerAppConfig())
        assertFalse(matcher.hasVisibleActiveRejectStorm(stats))
        assertTrue(matcher.visibleRejectStorms(stats).isEmpty())
        // Only ads.noisy.test is hidden; unrelated host & IP remain visible.
        assertEquals(listOf("other.ad.net", "198.51.100.9"), matcher.visibleHotRejectTargets(stats).map { it.key })
        // Unrelated app list is untouched (host rule does not hide app rows).
        assertEquals(2, matcher.visibleHotRejectApps(stats).size)
        // Suffix boundary check: evilnoisy.test must not match noisy.test.
        assertFalse(matcher.isHostHandledForRejectStorm("evilnoisy.test"))
        // Re-creating matcher (simulating refresh / restart) keeps the same result.
        val reloaded = StormRuleMatcher.from(withSuffix, PerAppConfig())
        assertFalse(reloaded.hasVisibleActiveRejectStorm(stats))
        // Raw stats are untouched.
        assertEquals(120L, stats.totalHits)
        assertEquals(60L, stats.rejectHits)
    }

    @Test
    fun broadRulesAndPlainRejectDoNotSuppressRejectStorm() {
        val stats = sampleStats()
        val matcher = StormRuleMatcher.from(
            RulesOverview(
                yamlRules = listOf(
                    "DOMAIN,ads.noisy.test,REJECT",
                    "PROCESS-NAME,com.noisy.app,REJECT",
                    "RULE-SET,adblock,REJECT-DROP",
                    "GEOSITE,category-ads-all,REJECT-DROP",
                    "MATCH,DIRECT",
                ),
            ),
            PerAppConfig(),
        )
        assertTrue(matcher.hasVisibleActiveRejectStorm(stats))
        assertEquals(3, matcher.visibleHotRejectTargets(stats).size)
        assertEquals(2, matcher.visibleHotRejectApps(stats).size)
    }

    @Test
    fun temporaryRuleAndPerAppBypassHideTargetAndReappearWhenRemovedOrSwitched() {
        val stats = sampleStats()
        // Temporary PROCESS-NAME rule hides com.noisy.app & storm alert.
        val tempMatcher = StormRuleMatcher.from(
            RulesOverview(temporaryRules = listOf("PROCESS-NAME,com.noisy.app,DIRECT")),
            PerAppConfig(),
        )
        assertFalse(tempMatcher.hasVisibleActiveRejectStorm(stats))
        assertEquals(listOf("com.other.app"), tempMatcher.visibleHotRejectApps(stats).map { it.key })

        // After core reload / temporary rule expiry -> reappears.
        val afterExpiry = StormRuleMatcher.from(RulesOverview(temporaryRules = emptyList()), PerAppConfig())
        assertTrue(afterExpiry.hasVisibleActiveRejectStorm(stats))
        assertEquals(2, afterExpiry.visibleHotRejectApps(stats).size)

        // Per-app bypass hides com.noisy.app & storm alert.
        val bypassMatcher = StormRuleMatcher.from(
            RulesOverview(),
            PerAppConfig(mode = PerAppMode.BYPASS_SELECTED, packages = listOf("com.noisy.app")),
        )
        assertFalse(bypassMatcher.hasVisibleActiveRejectStorm(stats))
        assertEquals(listOf("com.other.app"), bypassMatcher.visibleHotRejectApps(stats).map { it.key })

        // Removing app from bypass restores storm alert & row.
        val unbypassed = StormRuleMatcher.from(
            RulesOverview(),
            PerAppConfig(mode = PerAppMode.BYPASS_SELECTED, packages = emptyList()),
        )
        assertTrue(unbypassed.hasVisibleActiveRejectStorm(stats))
        assertEquals(2, unbypassed.visibleHotRejectApps(stats).size)
    }

    @Test
    fun ipCidrAndDnsStormRulesFilterAccurately() {
        val stats = sampleStats()
        val matcher = StormRuleMatcher.from(
            RulesOverview(
                yamlRules = listOf(
                    "IP-CIDR,198.51.100.9/32,REJECT-DROP,no-resolve",
                    "DOMAIN,spam.nxdomain.test,REJECT-DROP",
                ),
            ),
            PerAppConfig(),
        )
        // IP target hidden, unrelated domain targets stay.
        assertEquals(listOf("ads.noisy.test", "other.ad.net"), matcher.visibleHotRejectTargets(stats).map { it.key })
        // Handled DNS storm domain hidden, banner hidden, unrelated DNS domain stays.
        assertEquals(listOf("keep.dns.test"), matcher.visibleHotDnsDomains(stats).map { it.domain })
        assertFalse(matcher.hasVisibleDnsStorm(stats))

        // Deleting DNS rule restores DNS storm banner and domain.
        val afterDelete = StormRuleMatcher.from(RulesOverview(), PerAppConfig())
        assertTrue(afterDelete.hasVisibleDnsStorm(stats))
        assertEquals(2, afterDelete.visibleHotDnsDomains(stats).size)
    }
}
