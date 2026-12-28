package io.concordsurge.shared.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TimingWaterfallTest {

    @Test
    fun aLookupMadeForTheDialIsNeitherRoutingNorConnecting() {
        val data = TimingWaterfall.build(
            ConnectionTiming(accepted = 1, routed = 412, dialStart = 414, dnsStart = 426, dnsEnd = 1_060, connected = 1_450, dialEnd = 1_460),
        )!!
        assertEquals(
            listOf(
                TimingSegment(TimingPhaseKey.ROUTE, 0, 412),
                TimingSegment(TimingPhaseKey.DNS, 426, 1_060),
                TimingSegment(TimingPhaseKey.TCP, 1_060, 1_450),
                TimingSegment(TimingPhaseKey.TLS_HANDSHAKE, 1_450, 1_460),
            ),
            data.segments,
        )
        assertEquals(listOf("routed", "dialStart", "dnsStart", "dnsEnd", "connected", "dialEnd"), data.milestones.map { it.key })
    }

    @Test
    fun foldsFullTenStageMitmTimingIntoFiveSegmentsAndPreservesMilestones() {
        val timing = ConnectionTiming(
            accepted = 1_700_000_000_000L,
            dnsStart = 500L,
            dnsEnd = 12_500L,
            routed = 14_000L,
            dialStart = 14_500L,
            connected = 44_500L,
            tls = 84_500L,
            dialEnd = 86_000L,
            targetTls = 110_000L,
            decrypted = 125_000L,
        )

        val data = TimingWaterfall.build(timing)
        assertNotNull(data)
        data!!
        assertEquals(125_000L, data.totalSetupUs)
        assertEquals(9, data.milestones.size)
        assertEquals(
            listOf(
                TimingPhaseKey.DNS,
                TimingPhaseKey.ROUTE,
                TimingPhaseKey.TCP,
                TimingPhaseKey.TLS_HANDSHAKE,
                TimingPhaseKey.MITM_DECRYPT,
            ),
            data.segments.map { it.phase },
        )
        assertEquals(12_000L, data.segments[0].durationUs)
        assertEquals(1_500L, data.segments[1].durationUs)
        assertEquals(30_000L, data.segments[2].durationUs)
        assertEquals(41_500L, data.segments[3].durationUs)
        assertEquals(39_000L, data.segments[4].durationUs)
    }

    @Test
    fun handlesNullPartialAndOutOfOrderOffsetsSafely() {
        assertNull(TimingWaterfall.build(null))

        val partial = ConnectionTiming(
            accepted = 1000L,
            routed = 200L,
            dialStart = 300L,
            connected = 100L, // Out-of-order edge case must clamp cleanly without negative duration
        )
        val data = TimingWaterfall.build(partial)!!
        assertEquals(2, data.segments.size)
        assertEquals(200L, data.segments[0].durationUs)
        assertEquals(0L, data.segments[1].durationUs)
        assertEquals(300L, data.totalSetupUs)

        assertEquals("450 µs", TimingWaterfall.formatDurationUs(450L))
        assertEquals("1.25 ms", TimingWaterfall.formatDurationUs(1_250L))
        assertEquals("42.5 ms", TimingWaterfall.formatDurationUs(42_500L))
        assertEquals("1.50 s", TimingWaterfall.formatDurationUs(1_500_000L))
    }
}
