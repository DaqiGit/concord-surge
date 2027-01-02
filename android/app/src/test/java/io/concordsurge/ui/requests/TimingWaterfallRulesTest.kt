package io.concordsurge.ui.requests

import io.concordsurge.shared.model.TimingPhaseKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun sharePercentAndSlowStageDiagnosticHintsFollowThreshold() {
        assertEquals(0, waterfallSharePercent(0L, 100_000L))
        assertEquals(0, waterfallSharePercent(50_000L, 0L))
        assertEquals(74, waterfallSharePercent(280_000L, 378_000L))
        assertEquals(100, waterfallSharePercent(500_000L, 200_000L))

        assertNull(slowPhaseDiagnosticHint(TimingPhaseKey.TCP, 149_999L))
        for (phase in TimingPhaseKey.entries) {
            assertNotNull(slowPhaseDiagnosticHint(phase, 150_000L))
        }
    }
}
