package io.concordsurge.ui

import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.AppVisualInfo
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.RuleLine
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.StormAlert
import io.concordsurge.shared.model.StormMatcherRules
import io.concordsurge.ui.rules.RuleTargetFilter
import io.concordsurge.ui.rules.filterDraftRules
import io.concordsurge.ui.stats.StormRuleMatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class UiPerfAndConcurrencyTest {

    @Test
    fun debouncedSearchControllerCancelsRapidQueriesAndRunsEmptyImmediately() = runTest {
        val executed = mutableListOf<String>()
        val controller = DebouncedSearchController(this, debounceMs = 130L)

        // Rapid typing: "a" -> "ap" -> "api" within 90ms should execute only "api".
        controller.submit(immediate = false) { executed += "a" }
        advanceTimeBy(40L)
        controller.submit(immediate = false) { executed += "ap" }
        advanceTimeBy(40L)
        controller.submit(immediate = false) { executed += "api" }
        advanceTimeBy(100L)
        assertTrue("Debounce window not yet elapsed", executed.isEmpty())

        advanceTimeBy(50L)
        assertEquals(listOf("api"), executed)

        // Clearing search runs immediately without waiting for debounce.
        controller.submit(immediate = true) { executed += "" }
        advanceUntilIdle()
        assertEquals(listOf("api", ""), executed)

        // In-flight slow query is cancelled when a newer query arrives.
        val slowStarted = CompletableDeferred<Unit>()
        controller.submit(immediate = true) {
            slowStarted.complete(Unit)
            delay(500L)
            executed += "stale-slow"
        }
        advanceTimeBy(10L)
        slowStarted.await()
        controller.submit(immediate = true) { executed += "fresh-fast" }
        advanceUntilIdle()
        assertEquals(listOf("api", "", "fresh-fast"), executed)
    }

    @Test
    fun appInfoCacheDeduplicatesConcurrentLoadsForSamePackage() = runTest {
        val loadCount = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val cache = AppInfoCache(
            loader = { pkg ->
                loadCount.incrementAndGet()
                gate.await()
                AppVisualInfo(packageName = pkg, label = "App:$pkg", icon = null)
            },
            maxEntries = 4,
        )

        val jobs = List(20) { async { cache.load("com.example.noisy") } }
        advanceUntilIdle()
        gate.complete(Unit)
        val results = jobs.awaitAll()

        assertEquals("20 concurrent callers must trigger only 1 loader invocation", 1, loadCount.get())
        assertTrue(results.all { it?.label == "App:com.example.noisy" })

        // Subsequent cached call also triggers zero loader invocations.
        assertEquals("App:com.example.noisy", cache.load("com.example.noisy")?.label)
        assertEquals(1, loadCount.get())

        // trimToSize / evictAll work cleanly.
        cache.trimToSize(0)
        assertNull(cache.getCached("com.example.noisy"))
    }

    @Test
    fun configureRulesSummaryPrefersActiveProfileWithoutFullRulesFetch() {
        val active = ProfileItem(id = "p1", name = "Main", ruleCount = 4280, active = true)
        val emptyOverview = RulesOverview()

        val summary = resolveConfigureRulesSummary(activeProfile = active, rulesOverview = emptyOverview)
        assertEquals("4280 条", summary.value)
        assertNull(summary.parseError)

        val broken = active.copy(yamlParseError = "syntax error")
        val brokenSummary = resolveConfigureRulesSummary(activeProfile = broken, rulesOverview = emptyOverview)
        assertEquals("", brokenSummary.value)
        assertEquals("syntax error", brokenSummary.parseError)

        val fallback = resolveConfigureRulesSummary(
            activeProfile = null,
            rulesOverview = RulesOverview(yamlRules = listOf("MATCH,DIRECT"), rulesDigest = "abc"),
        )
        assertEquals("1 条", fallback.value)
        assertNull(fallback.parseError)
    }

    @Test
    fun filterDraftRulesAvoidsRuleParsingWhenTargetFilterIsAllAndCachesParsedLines() {
        val rules = List(2_000) { idx ->
            when (idx % 3) {
                0 -> "DOMAIN-SUFFIX,site$idx.example.com,PROXY"
                1 -> "DOMAIN,direct$idx.cn,DIRECT"
                else -> "DOMAIN,ads$idx.tracker.net,REJECT-DROP"
            }
        }
        val parseCalls = AtomicInteger(0)
        val cache = HashMap<String, RuleLine>()
        val countingParser: (String) -> RuleLine = { raw ->
            parseCalls.incrementAndGet()
            RuleLine.parse(raw)
        }

        // ALL + empty query -> ZERO parses!
        val all = filterDraftRules(rules, needle = "", targetFilter = RuleTargetFilter.ALL, parsedCache = cache, parser = countingParser)
        assertEquals(2_000, all.size)
        assertEquals(0, parseCalls.get())

        // ALL + text search -> still ZERO parses!
        val searched = filterDraftRules(rules, needle = "ads99", targetFilter = RuleTargetFilter.ALL, parsedCache = cache, parser = countingParser)
        assertTrue(searched.isNotEmpty())
        assertEquals(0, parseCalls.get())

        // REJECT + text search -> only parses rows matching the text needle!
        val rejectSearched = filterDraftRules(rules, needle = "ads99", targetFilter = RuleTargetFilter.REJECT, parsedCache = cache, parser = countingParser)
        assertEquals(searched.size, rejectSearched.size)
        assertEquals(searched.size, parseCalls.get())

        // Repeating the same filter hits parsedCache -> ZERO additional parses!
        val beforeRepeat = parseCalls.get()
        filterDraftRules(rules, needle = "ads99", targetFilter = RuleTargetFilter.REJECT, parsedCache = cache, parser = countingParser)
        assertEquals(beforeRepeat, parseCalls.get())
    }

    @Test
    fun stormRuleMatcherFromLightweightStormMatcherRulesMatchesFullOverviewBehavior() {
        val stats = PolicyStatsSnapshot(
            totalHits = 200L,
            rejectHits = 90L,
            rejectRecentMinute = 45,
            rejectPeakPerMinute = 45,
            storms = listOf(
                StormAlert(
                    policy = "REJECT",
                    recentMinuteHits = 45,
                    peakPerMinute = 45,
                    topHost = "ads.noisy.test",
                    topHostRecentHits = 40,
                    topApp = "com.noisy.app",
                    topAppRecentHits = 38,
                    severity = "medium",
                ),
            ),
        )
        val fullOverview = RulesOverview(
            yamlRules = listOf(
                "RULE-SET,adblock,REJECT-DROP",
                "GEOSITE,ads,REJECT-DROP",
                "DOMAIN-SUFFIX,noisy.test,REJECT-DROP",
                "MATCH,PROXY",
            ),
            temporaryRules = listOf("PROCESS-NAME,com.other.app,DIRECT"),
        )
        val projected = StormRuleMatcher.toStormMatcherRules(fullOverview)
        assertEquals(listOf("DOMAIN-SUFFIX,noisy.test,REJECT-DROP"), projected.explicitYamlRules)
        assertEquals(listOf("PROCESS-NAME,com.other.app,DIRECT"), projected.temporaryRules)

        val fullMatcher = StormRuleMatcher.from(fullOverview, PerAppConfig())
        val lightMatcher = StormRuleMatcher.from(projected, PerAppConfig())
        assertEquals(fullMatcher.visibleRejectStorms(stats), lightMatcher.visibleRejectStorms(stats))
        assertFalse(lightMatcher.hasVisibleActiveRejectStorm(stats))

        // Plain REJECT in StormMatcherRules still does not suppress storm.
        val plainRejectMatcher = StormRuleMatcher.from(
            StormMatcherRules(explicitYamlRules = listOf("DOMAIN,ads.noisy.test,REJECT")),
            PerAppConfig(),
        )
        assertTrue(plainRejectMatcher.hasVisibleActiveRejectStorm(stats))
    }
}
