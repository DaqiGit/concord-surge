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
}
