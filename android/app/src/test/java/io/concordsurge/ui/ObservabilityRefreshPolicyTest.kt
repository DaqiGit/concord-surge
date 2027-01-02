package io.concordsurge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservabilityRefreshPolicyTest {

    @Test
    fun requestsAndDnsTicksAreStrictlyDecoupled() {
        // DNS tick while viewing Requests or RequestDetail must do nothing.
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideDnsTick(uiVisible = true, overlay = OverlayScreen.Requests),
        )
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideDnsTick(uiVisible = true, overlay = OverlayScreen.RequestDetail(42L)),
        )

        // Request tick while viewing DnsManager must do nothing.
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideRequestsTick(
                uiVisible = true,
                overlay = OverlayScreen.DnsManager,
                requestsPaused = false,
            ),
        )

        // Matching channels trigger the right action.
        assertEquals(
            ObservabilityRefreshAction.RefreshRequests,
            ObservabilityRefreshPolicy.decideRequestsTick(
                uiVisible = true,
                overlay = OverlayScreen.Requests,
                requestsPaused = false,
            ),
        )
        assertEquals(
            ObservabilityRefreshAction.IncrementPausedRequests,
            ObservabilityRefreshPolicy.decideRequestsTick(
                uiVisible = true,
                overlay = OverlayScreen.Requests,
                requestsPaused = true,
            ),
        )
        assertEquals(
            ObservabilityRefreshAction.RefreshRequestDetail(42L),
            ObservabilityRefreshPolicy.decideRequestsTick(
                uiVisible = true,
                overlay = OverlayScreen.RequestDetail(42L),
                requestsPaused = false,
            ),
        )
        assertEquals(
            ObservabilityRefreshAction.RefreshDns,
            ObservabilityRefreshPolicy.decideDnsTick(uiVisible = true, overlay = OverlayScreen.DnsManager),
        )
    }

    @Test
    fun policyStatsUsesLightweightOnTabsAndFullOnlyOnPolicyStatsOverlay() {
        assertTrue(ObservabilityRefreshPolicy.needsDetailedPolicyStats(OverlayScreen.PolicyStats()))
        assertFalse(ObservabilityRefreshPolicy.needsDetailedPolicyStats(OverlayScreen.None))
        assertFalse(ObservabilityRefreshPolicy.needsDetailedPolicyStats(OverlayScreen.ProxyConfig))

        assertEquals(
            ObservabilityRefreshAction.RefreshPolicyStats(
                detailed = true,
                minIntervalMs = ObservabilityRefreshPolicy.ACTIVE_OVERLAY_INTERVAL_MS,
            ),
            ObservabilityRefreshPolicy.decideStatsTick(
                uiVisible = true,
                overlay = OverlayScreen.PolicyStats(),
                selectedTab = AppTab.DASHBOARD,
            ),
        )

        for (tab in listOf(AppTab.DASHBOARD, AppTab.PROXIES)) {
            assertEquals(
                ObservabilityRefreshAction.RefreshPolicyStats(
                    detailed = false,
                    minIntervalMs = ObservabilityRefreshPolicy.SUMMARY_TAB_INTERVAL_MS,
                ),
                ObservabilityRefreshPolicy.decideStatsTick(
                    uiVisible = true,
                    overlay = OverlayScreen.None,
                    selectedTab = tab,
                ),
            )
        }

        assertEquals(
            ObservabilityRefreshAction.RefreshPolicyStats(
                detailed = false,
                minIntervalMs = ObservabilityRefreshPolicy.SUMMARY_TAB_INTERVAL_MS,
            ),
            ObservabilityRefreshPolicy.decideStatsTick(
                uiVisible = true,
                overlay = OverlayScreen.ProxyConfig,
                selectedTab = AppTab.PROXIES,
            ),
        )

        // Unrelated tabs/overlays do not refresh policy stats.
        for (tab in listOf(AppTab.CONFIGURE, AppTab.MORE)) {
            assertEquals(
                ObservabilityRefreshAction.None,
                ObservabilityRefreshPolicy.decideStatsTick(
                    uiVisible = true,
                    overlay = OverlayScreen.None,
                    selectedTab = tab,
                ),
            )
        }
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideStatsTick(
                uiVisible = true,
                overlay = OverlayScreen.Logs,
                selectedTab = AppTab.MORE,
            ),
        )
    }

    @Test
    fun backgroundStateSuppressesUiRefreshesAndForegroundRestoresThem() {
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideRequestsTick(
                uiVisible = false,
                overlay = OverlayScreen.Requests,
                requestsPaused = false,
            ),
        )
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideRequestsTick(
                uiVisible = false,
                overlay = OverlayScreen.Requests,
                requestsPaused = true,
            ),
        )
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideDnsTick(uiVisible = false, overlay = OverlayScreen.DnsManager),
        )
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideStatsTick(
                uiVisible = false,
                overlay = OverlayScreen.PolicyStats(),
                selectedTab = AppTab.DASHBOARD,
            ),
        )
        assertEquals(
            ObservabilityRefreshAction.None,
            ObservabilityRefreshPolicy.decideStatsTick(
                uiVisible = false,
                overlay = OverlayScreen.None,
                selectedTab = AppTab.DASHBOARD,
            ),
        )
    }

    @Test
    fun policyStatsDecayPollSkipsWhenRecentlyRefreshedByRevisionEvent() {
        assertTrue(ObservabilityRefreshPolicy.shouldRunPolicyStatsDecayPoll(nowElapsedMs = 5_000L, lastRefreshElapsedMs = 0L))
        assertFalse(ObservabilityRefreshPolicy.shouldRunPolicyStatsDecayPoll(nowElapsedMs = 5_000L, lastRefreshElapsedMs = 3_500L))
        assertFalse(ObservabilityRefreshPolicy.shouldRunPolicyStatsDecayPoll(nowElapsedMs = 5_000L, lastRefreshElapsedMs = 3_201L))
        assertTrue(ObservabilityRefreshPolicy.shouldRunPolicyStatsDecayPoll(nowElapsedMs = 5_000L, lastRefreshElapsedMs = 3_200L))
    }

    @Test
    fun searchDebounceClearsImmediatelyAndCoalescesTyping() {
        assertEquals(0L, ObservabilityRefreshPolicy.searchDebounceDelayMs(""))
        assertEquals(ObservabilityRefreshPolicy.SEARCH_DEBOUNCE_MS, ObservabilityRefreshPolicy.searchDebounceDelayMs("a"))
        assertEquals(ObservabilityRefreshPolicy.SEARCH_DEBOUNCE_MS, ObservabilityRefreshPolicy.searchDebounceDelayMs("openai.com"))
    }

    @Test
    fun pausedNewRequestsTracksConflatedRevisionJumpsCountGrowthAndCoreRestarts() {
        // Conflated StateFlow jump from rev 100 -> 110 reports all 10 updates.
        assertEquals(
            10,
            ObservabilityRefreshPolicy.computePausedNewRequests(
                currentPausedCount = 0,
                previousRevision = 100L,
                currentRevision = 110L,
                baseRecentCount = 500,
                currentRecentCount = 500,
            ),
        )
        // Batch delta bumps revision by 1 while recentRequests grew by 14 -> reports 14.
        assertEquals(
            14,
            ObservabilityRefreshPolicy.computePausedNewRequests(
                currentPausedCount = 0,
                previousRevision = 100L,
                currentRevision = 101L,
                baseRecentCount = 120,
                currentRecentCount = 134,
            ),
        )
        // Core restart resets revision from 500 -> 3 without going negative.
        assertEquals(
            15,
            ObservabilityRefreshPolicy.computePausedNewRequests(
                currentPausedCount = 12,
                previousRevision = 500L,
                currentRevision = 3L,
                baseRecentCount = 500,
                currentRecentCount = 3,
            ),
        )
        // No change in revision or count keeps badge stable.
        assertEquals(
            7,
            ObservabilityRefreshPolicy.computePausedNewRequests(
                currentPausedCount = 7,
                previousRevision = 200L,
                currentRevision = 200L,
                baseRecentCount = 500,
                currentRecentCount = 500,
            ),
        )
    }

    @Test
    fun appendRttSamplesCapsHistoryPerNodeAndEvictsEldestNodes() {
        var history = emptyMap<String, List<Int>>()
        for (ms in listOf(42, 55, 61, 48, 53, 95)) {
            history = appendRttSamples(history, mapOf("HK-01" to ms), maxSamples = 5, maxNodes = 2)
        }
        assertEquals(listOf(55, 61, 48, 53, 95), history["HK-01"])

        history = appendRttSamples(history, mapOf("JP-01" to 38, "US-01" to -1), maxSamples = 5, maxNodes = 2)
        assertEquals(2, history.size)
        assertFalse("HK-01" in history)
        assertEquals(listOf(38), history["JP-01"])
        assertEquals(listOf(-1), history["US-01"])
    }
}
