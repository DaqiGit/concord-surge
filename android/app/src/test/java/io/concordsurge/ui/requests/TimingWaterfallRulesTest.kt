package io.concordsurge.ui.requests

import org.junit.Assert.assertEquals
import org.junit.Test

class TimingWaterfallRulesTest {
    @Test
    fun bottleneckIsTheLongestPhase() {
        assertEquals(2, waterfallBottleneckIndex(listOf(1_000L, 20_000L, 90_000L, 5_000L)))
    }

    @Test
    fun bottleneckPrefersTheFirstOnTies() {
        assertEquals(0, waterfallBottleneckIndex(listOf(40_000L, 40_000L)))
    }

    @Test
    fun noSegmentsMeansNoBottleneck() {
        assertEquals(-1, waterfallBottleneckIndex(emptyList()))
    }

    @Test
    fun severityFollowsTheLatencyScale() {
        assertEquals(WaterfallSeverity.NORMAL, waterfallSeverity(149_999L))
        assertEquals(WaterfallSeverity.SLOW, waterfallSeverity(150_000L))
        assertEquals(WaterfallSeverity.SLOW, waterfallSeverity(399_999L))
        assertEquals(WaterfallSeverity.CRITICAL, waterfallSeverity(400_000L))
    }
}
