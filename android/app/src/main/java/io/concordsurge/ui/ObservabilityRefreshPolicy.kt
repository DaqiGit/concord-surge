package io.concordsurge.ui

internal sealed interface ObservabilityRefreshAction {
    data object None : ObservabilityRefreshAction
    data object IncrementPausedRequests : ObservabilityRefreshAction
    data object RefreshRequests : ObservabilityRefreshAction
    data class RefreshRequestDetail(val requestId: Long) : ObservabilityRefreshAction
    data object RefreshDns : ObservabilityRefreshAction
    data class RefreshPolicyStats(val detailed: Boolean, val minIntervalMs: Long) : ObservabilityRefreshAction
}

/**
 * Pure routing policy that decouples request, DNS, and policy-stats refresh triggers and gates
 * UI IPC polling while the app is in the background.
 */
internal object ObservabilityRefreshPolicy {
    const val ACTIVE_OVERLAY_INTERVAL_MS = 250L
    const val SUMMARY_TAB_INTERVAL_MS = 1_500L

    fun needsDetailedPolicyStats(overlay: OverlayScreen): Boolean =
        overlay is OverlayScreen.PolicyStats

    fun decideRequestsTick(
        uiVisible: Boolean,
        overlay: OverlayScreen,
        requestsPaused: Boolean,
    ): ObservabilityRefreshAction {
        if (!uiVisible) return ObservabilityRefreshAction.None
        return when (overlay) {
            OverlayScreen.Requests -> if (requestsPaused) {
                ObservabilityRefreshAction.IncrementPausedRequests
            } else {
                ObservabilityRefreshAction.RefreshRequests
            }
            is OverlayScreen.RequestDetail -> ObservabilityRefreshAction.RefreshRequestDetail(overlay.requestId)
            else -> ObservabilityRefreshAction.None
        }
    }

    fun decideDnsTick(
        uiVisible: Boolean,
        overlay: OverlayScreen,
    ): ObservabilityRefreshAction {
        if (!uiVisible) return ObservabilityRefreshAction.None
        return if (overlay == OverlayScreen.DnsManager) {
            ObservabilityRefreshAction.RefreshDns
        } else {
            ObservabilityRefreshAction.None
        }
    }

    fun decideStatsTick(
        uiVisible: Boolean,
        overlay: OverlayScreen,
        selectedTab: AppTab,
    ): ObservabilityRefreshAction {
        if (!uiVisible) return ObservabilityRefreshAction.None
        return when (overlay) {
            is OverlayScreen.PolicyStats -> ObservabilityRefreshAction.RefreshPolicyStats(
                detailed = true,
                minIntervalMs = ACTIVE_OVERLAY_INTERVAL_MS,
            )
            OverlayScreen.ProxyConfig -> ObservabilityRefreshAction.RefreshPolicyStats(
                detailed = false,
                minIntervalMs = SUMMARY_TAB_INTERVAL_MS,
            )
            OverlayScreen.None -> when (selectedTab) {
                AppTab.DASHBOARD,
                AppTab.PROXIES,
                AppTab.TOOLS,
                -> ObservabilityRefreshAction.RefreshPolicyStats(
                    detailed = false,
                    minIntervalMs = SUMMARY_TAB_INTERVAL_MS,
                )
                else -> ObservabilityRefreshAction.None
            }
            else -> ObservabilityRefreshAction.None
        }
    }
}
