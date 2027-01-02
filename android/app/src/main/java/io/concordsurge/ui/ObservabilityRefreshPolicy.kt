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
    const val POLICY_STATS_DECAY_POLL_MS = 2_000L
    const val POLICY_STATS_DECAY_SKIP_MS = 1_800L
    const val SEARCH_DEBOUNCE_MS = 150L

    fun needsDetailedPolicyStats(overlay: OverlayScreen): Boolean =
        overlay is OverlayScreen.PolicyStats

    /**
     * Avoids firing a redundant 2s decay poll when an event-driven `statsRevision` tick already
     * refreshed policy stats within [POLICY_STATS_DECAY_SKIP_MS].
     */
    fun shouldRunPolicyStatsDecayPoll(
        nowElapsedMs: Long,
        lastRefreshElapsedMs: Long,
    ): Boolean = lastRefreshElapsedMs <= 0L || (nowElapsedMs - lastRefreshElapsedMs) >= POLICY_STATS_DECAY_SKIP_MS

    /** Debounces non-empty search text to coalesce typing bursts; clears immediately when empty. */
    fun searchDebounceDelayMs(query: String): Long =
        if (query.isEmpty()) 0L else SEARCH_DEBOUNCE_MS

    /**
     * Computes an accurate paused-new-requests badge count across conflated `StateFlow` revision
     * jumps, ring-buffer count growth, and `:core` process restarts.
     */
    fun computePausedNewRequests(
        currentPausedCount: Int,
        previousRevision: Long,
        currentRevision: Long,
        baseRecentCount: Int = 0,
        currentRecentCount: Int = 0,
    ): Int {
        val revDelta = when {
            previousRevision <= 0L -> if (currentRevision > 0L) 1L else 0L
            currentRevision > previousRevision -> currentRevision - previousRevision
            // Core restarted and reset its monotonic counter; count the fresh ticks safely.
            currentRevision in 1L until previousRevision -> currentRevision
            else -> 0L
        }
        val byRevision = (currentPausedCount.coerceAtLeast(0).toLong() + revDelta)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        val byCount = (currentRecentCount - baseRecentCount).coerceAtLeast(0)
        return maxOf(byRevision, byCount)
    }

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
