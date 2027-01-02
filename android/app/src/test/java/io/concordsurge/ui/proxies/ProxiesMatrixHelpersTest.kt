package io.concordsurge.ui.proxies

import io.concordsurge.shared.model.ProxyGroupItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxiesMatrixHelpersTest {

    @Test
    fun sharedLatencyScaleClampsOutliersAndEmptyDelays() {
        assertEquals(400, computeSharedLatencyScaleMs(emptyList()))
        assertEquals(400, computeSharedLatencyScaleMs(listOf(null, -1, 0)))

        // All fast nodes stay against the 200 ms floor so 40 ms visually reads as fast (20%).
        assertEquals(200, computeSharedLatencyScaleMs(listOf(25, 40, 95)))

        // Mid-range max drives the shared ruler directly.
        assertEquals(420, computeSharedLatencyScaleMs(listOf(35, 180, 420, null)))

        // Extreme outlier is capped at 800 ms so normal nodes remain distinguishable.
        assertEquals(800, computeSharedLatencyScaleMs(listOf(42, 120, 3_500)))
    }

    @Test
    fun latencyBarFractionHandlesUntestedPositiveAndFailedDelays() {
        assertEquals(0f, latencyBarFraction(null, 400), 0.0001f)
        assertEquals(1f, latencyBarFraction(-1, 400), 0.0001f)
        assertEquals(1f, latencyBarFraction(0, 400), 0.0001f)

        // Sub-sliver positive values stay visible at the 6% minimum floor.
        assertEquals(0.06f, latencyBarFraction(2, 400), 0.0001f)
        assertEquals(0.25f, latencyBarFraction(100, 400), 0.0001f)
        assertEquals(1f, latencyBarFraction(900, 400), 0.0001f)
    }

    @Test
    fun computeGroupRoutesResolvesNestedChainsAndBreaksCyclesSafely() {
        val routes = computeGroupRoutes(
            listOf(
                ProxyGroupItem(name = "Proxy", type = "select", now = "Auto"),
                ProxyGroupItem(name = "Auto", type = "url-test", now = "HK-01"),
                ProxyGroupItem(name = "DirectGrp", type = "select", now = "China"),
                ProxyGroupItem(name = "China", type = "select", now = "DIRECT"),
                ProxyGroupItem(name = "LoopA", type = "select", now = "LoopB"),
                ProxyGroupItem(name = "LoopB", type = "select", now = "LoopA"),
                ProxyGroupItem(name = "LB", type = "LoadBalance", now = ""),
                ProxyGroupItem(name = "Empty", type = "select", now = ""),
            ),
        )

        assertEquals(GroupRouteInfo(finalTarget = "HK-01", leadsThroughProxy = true), routes["Proxy"])
        assertEquals(GroupRouteInfo(finalTarget = "HK-01", leadsThroughProxy = true), routes["Auto"])
        assertEquals(GroupRouteInfo(finalTarget = "DIRECT", leadsThroughProxy = false), routes["DirectGrp"])
        assertEquals(GroupRouteInfo(finalTarget = "", leadsThroughProxy = false), routes["LoopA"])
        assertEquals(GroupRouteInfo(finalTarget = "", leadsThroughProxy = false), routes["LoopB"])
        assertEquals(GroupRouteInfo(finalTarget = "", leadsThroughProxy = true), routes["LB"])
        assertEquals(GroupRouteInfo(finalTarget = "", leadsThroughProxy = false), routes["Empty"])
    }

    @Test
    fun stabilizeSortedMembersFreezesOrderWhileTestingAndSettlesAfterward() {
        val all = listOf("US", "HK", "JP", "SG")
        val initialDelays = mapOf("US" to 210, "HK" to 45, "JP" to 90, "SG" to -1)

        // When sortByDelay is off, original order is always preserved.
        assertEquals(
            all,
            stabilizeSortedMembers(all, sortByDelay = false, liveDelays = initialDelays, isTesting = false, previousOrder = emptyList()),
        )

        // Settled sort orders fastest -> slowest -> failed -> untested.
        val settled = stabilizeSortedMembers(
            all = all,
            sortByDelay = true,
            liveDelays = initialDelays,
            isTesting = false,
            previousOrder = emptyList(),
        )
        assertEquals(listOf("HK", "JP", "US", "SG"), settled)

        // While a new batch test is running, arriving delays must NOT shuffle tiles underneath the finger.
        val midTestDelays = mapOf("US" to 30, "HK" to 190, "JP" to 90, "SG" to 55)
        val frozen = stabilizeSortedMembers(
            all = all + "TW",
            sortByDelay = true,
            liveDelays = midTestDelays,
            isTesting = true,
            previousOrder = settled,
        )
        assertEquals(listOf("HK", "JP", "US", "SG", "TW"), frozen)

        // Once testing completes, order re-sorts to reflect fresh measurements.
        val resettled = stabilizeSortedMembers(
            all = all + "TW",
            sortByDelay = true,
            liveDelays = midTestDelays,
            isTesting = false,
            previousOrder = frozen,
        )
        assertEquals(listOf("US", "SG", "JP", "HK", "TW"), resettled)
    }

    @Test
    fun summarizeRttJitterTracksRangeFailuresAndNormalizedBars() {
        val empty = summarizeRttJitter(emptyList())
        assertTrue(empty.samples.isEmpty())
        assertNull(empty.minMs)
        assertNull(empty.jitterMs)

        val steady = summarizeRttJitter(listOf(40, 44, 42, 46, 45))
        assertEquals(5, steady.samples.size)
        assertEquals(40, steady.minMs)
        assertEquals(46, steady.maxMs)
        assertEquals(6, steady.jitterMs)
        assertEquals(0, steady.failCount)
        assertEquals(5, steady.barFractions.size)
        assertTrue(steady.barFractions.all { it in 0.16f..1f })

        // Keeps only the last 5 samples and counts non-positive samples as failures.
        val spiky = summarizeRttJitter(listOf(10, 20, 60, -1, 300, 120, 0))
        assertEquals(listOf(60, -1, 300, 120, 0), spiky.samples)
        assertEquals(60, spiky.minMs)
        assertEquals(300, spiky.maxMs)
        assertEquals(240, spiky.jitterMs)
        assertEquals(2, spiky.failCount)
        assertEquals(1f, spiky.barFractions[1], 0.0001f)
        assertEquals(1f, spiky.barFractions[2], 0.0001f)
        assertEquals(1f, spiky.barFractions[4], 0.0001f)
        assertEquals(0.4f, spiky.barFractions[3], 0.0001f)
    }

    @Test
    fun serviceUnlockClassificationCoversUnlockedPartialBlockedAndUnknown() {
        for (raw in listOf("yes", "YES", "unlocked", "available", "ok", "full")) {
            assertEquals(ServiceUnlockTier.UNLOCKED, classifyServiceUnlockStatus(raw))
            assertEquals("已解锁", serviceUnlockLabel(raw))
        }

        assertEquals(ServiceUnlockTier.PARTIAL, classifyServiceUnlockStatus("originals"))
        assertEquals("仅自制剧", serviceUnlockLabel("originals"))
        assertEquals(ServiceUnlockTier.PARTIAL, classifyServiceUnlockStatus("app-only"))
        assertEquals("仅 App", serviceUnlockLabel("app-only"))
        assertEquals(ServiceUnlockTier.PARTIAL, classifyServiceUnlockStatus("partial"))
        assertEquals("部分支持", serviceUnlockLabel("partial"))

        assertEquals(ServiceUnlockTier.BLOCKED, classifyServiceUnlockStatus("no"))
        assertEquals("不支持", serviceUnlockLabel("no"))
        assertEquals(ServiceUnlockTier.BLOCKED, classifyServiceUnlockStatus("blocked"))
        assertEquals(ServiceUnlockTier.BLOCKED, classifyServiceUnlockStatus("timeout"))
        assertEquals("超时", serviceUnlockLabel("timeout"))
        assertEquals(ServiceUnlockTier.BLOCKED, classifyServiceUnlockStatus("failed"))
        assertEquals("检测失败", serviceUnlockLabel("failed"))

        assertEquals(ServiceUnlockTier.UNKNOWN, classifyServiceUnlockStatus(""))
        assertEquals("未知", serviceUnlockLabel(""))
        assertEquals(ServiceUnlockTier.UNKNOWN, classifyServiceUnlockStatus("pending"))
        assertEquals("pending", serviceUnlockLabel("pending"))
    }
}
