package io.concordsurge.core.observability

import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.PolicyCategory
import io.concordsurge.shared.model.RequestRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyStatsTrackerTest {

    private fun record(
        id: Long,
        chains: List<String>,
        host: String = "api.example.com",
        process: String? = "com.example.app",
        uid: Int? = 10123,
        startMs: Long = 100_000L,
        up: Long = 0L,
        down: Long = 0L,
    ) = RequestRecord(
        id = id,
        startMs = startMs,
        host = host,
        process = process,
        uid = uid,
        chains = chains,
        upload = up,
        download = down,
    )

    @Test
    fun countsExitAndGroupPoliciesSeparatelyAndDeduplicates() {
        var now = 1_000_000L
        val tracker = PolicyStatsTracker { now }

        val c1 = record(1, listOf("HK-01", "Proxy"), host = "google.com", startMs = now, up = 100, down = 500)
        val c2 = record(2, listOf("DIRECT"), host = "baidu.com", startMs = now, up = 50, down = 200)
        val c3 = record(3, listOf("REJECT", "AdBlock"), host = "ads.sdk.com", startMs = now)

        tracker.recordOpened(c1)
        tracker.recordOpened(c1) // duplicate snapshot resync must not double count
        tracker.recordOpened(c2)
        tracker.recordOpened(c3)
        tracker.recordClosed(c1)

        val snap = tracker.snapshot(activeRecords = listOf(c2, c3))
        assertEquals(3L, snap.totalHits)
        assertEquals(1L, snap.proxyHits)
        assertEquals(1L, snap.directHits)
        assertEquals(1L, snap.rejectHits)

        val hk = snap.exitPolicies.first { it.name == "HK-01" }
        assertEquals(1L, hk.hits)
        assertEquals(0, hk.activeCount)
        assertEquals(600L, hk.totalBytes)
        assertEquals(PolicyCategory.PROXY, hk.category)

        val direct = snap.exitPolicies.first { it.name == "DIRECT" }
        assertEquals(1L, direct.hits)
        assertEquals(1, direct.activeCount)
        assertEquals(250L, direct.totalBytes)

        val proxyGroup = snap.groupPolicies.first { it.name == "Proxy" }
        assertEquals(1L, proxyGroup.hits)
        assertEquals(600L, proxyGroup.totalBytes)
        assertTrue(proxyGroup.isGroup)

        val adBlock = snap.groupPolicies.first { it.name == "AdBlock" }
        assertEquals(1L, adBlock.hits)
    }

    @Test
    fun detectsActiveRejectStormAndRetainsHistoricalPeak() {
        var now = 2_000_000L
        val tracker = PolicyStatsTracker { now }

        for (i in 1..35) {
            val rec = record(
                id = i.toLong(),
                chains = listOf("REJECT", "AdBlock"),
                host = if (i <= 30) "track.noisy.sdk" else "other.ad.net",
                process = "com.noisy.app",
                uid = 10200,
                startMs = now,
            )
            tracker.recordOpened(rec)
            tracker.recordClosed(rec)
            now += 1_000L // 1 hit/sec -> 35 hits within 35s
        }

        val activeSnap = tracker.snapshot(emptyList())
        assertTrue(activeSnap.hasActiveStorm)
        assertEquals(35, activeSnap.rejectRecentMinute)
        assertEquals(35, activeSnap.rejectPeakPerMinute)
        assertEquals(1, activeSnap.storms.size)
        val alert = activeSnap.storms.first()
        assertEquals("REJECT", alert.policy)
        assertEquals("medium", alert.severity)
        assertEquals("track.noisy.sdk", alert.topHost)
        assertEquals("com.noisy.app", alert.topApp)

        // Advance clock past the 60s window: active rate drops to 0, but peak storm remains visible.
        now += 120_000L
        val cooledSnap = tracker.snapshot(emptyList())
        assertFalse(cooledSnap.hasActiveStorm)
        assertEquals(0, cooledSnap.rejectRecentMinute)
        assertEquals(35, cooledSnap.rejectPeakPerMinute)
        assertEquals(1, cooledSnap.storms.size)
        assertEquals("peak", cooledSnap.storms.first().severity)
    }

    @Test
    fun resetClearsCountersWithoutDoubleCountingExistingActive() {
        var now = 3_000_000L
        val tracker = PolicyStatsTracker { now }

        val activeConn = record(10, listOf("DIRECT"), startMs = now)
        tracker.recordOpened(activeConn)
        assertEquals(1L, tracker.snapshot(listOf(activeConn)).totalHits)

        tracker.reset()
        // Re-delivering the already-open active connection on snapshot must not count as new hit.
        tracker.recordOpened(activeConn)
        assertEquals(0L, tracker.snapshot(listOf(activeConn)).totalHits)

        val nextConn = record(11, listOf("REJECT-DROP"), startMs = now + 1000L)
        tracker.recordOpened(nextConn)
        val snap = tracker.snapshot(listOf(activeConn, nextConn))
        assertEquals(1L, snap.totalHits)
        assertEquals(1L, snap.rejectHits)
    }

    @Test
    fun tracksDnsStormFailedCachedBreakdownAndResets() {
        var now = 4_000_000L
        val tracker = PolicyStatsTracker { now }

        for (i in 1..25) {
            tracker.recordDns(
                DnsRecord(
                    id = i.toLong(),
                    domain = "spam.nxdomain.test",
                    cached = i % 5 == 0,
                    rcode = if (i <= 20) "NXDOMAIN" else "NOERROR",
                    timeMs = now,
                ),
            )
            now += 1_000L
        }
        tracker.recordDns(
            DnsRecord(
                id = 26L,
                domain = "normal.example.com",
                cached = true,
                rcode = "NOERROR",
                timeMs = now,
            ),
        )

        val snap = tracker.snapshot(emptyList())
        assertEquals(26L, snap.dnsTotalHits)
        assertEquals(26, snap.dnsRecentMinute)
        assertEquals(26, snap.dnsPeakPerMinute)
        assertEquals(20L, snap.dnsFailedHits)
        assertTrue(snap.hasDnsStorm)
        assertEquals(2, snap.hotDnsDomains.size)

        val top = snap.hotDnsDomains.first()
        assertEquals("spam.nxdomain.test", top.domain)
        assertEquals(25L, top.hits)
        assertEquals(25, top.recentMinuteHits)
        assertEquals(20L, top.failedHits)
        assertEquals(5L, top.cachedHits)

        val second = snap.hotDnsDomains[1]
        assertEquals("normal.example.com", second.domain)
        assertEquals(1L, second.hits)
        assertEquals(0L, second.failedHits)
        assertEquals(1L, second.cachedHits)

        // Advance past 60s window: recent rate drops to 0, storm clears, peak remains.
        now += 120_000L
        val cooled = tracker.snapshot(emptyList())
        assertEquals(0, cooled.dnsRecentMinute)
        assertEquals(26, cooled.dnsPeakPerMinute)
        assertFalse(cooled.hasDnsStorm)

        // Reset clears all DNS counters and hot domains.
        tracker.reset()
        val afterReset = tracker.snapshot(emptyList())
        assertEquals(0L, afterReset.dnsTotalHits)
        assertEquals(0, afterReset.dnsRecentMinute)
        assertEquals(0, afterReset.dnsPeakPerMinute)
        assertEquals(0L, afterReset.dnsFailedHits)
        assertTrue(afterReset.hotDnsDomains.isEmpty())
        assertFalse(afterReset.hasDnsStorm)
    }

    @Test
    fun tracksPeakUploadAndDownloadSpeedPerPolicyAndAmortizesLongGaps() {
        var now = 5_000_000L
        val tracker = PolicyStatsTracker { now }

        val c1 = record(100, listOf("HK-01", "Proxy"), startMs = now)
        val c2 = record(101, listOf("HK-01", "Proxy"), startMs = now)
        tracker.recordOpened(c1)
        tracker.recordOpened(c2)

        // Two concurrent connections in the same 1-second bucket sum to 2.5 MB/s up, 25 MB/s down.
        tracker.recordTrafficDelta(c1, deltaUp = 1_000_000L, deltaDown = 15_000_000L, elapsedMs = 1_000L)
        tracker.recordTrafficDelta(c2, deltaUp = 1_500_000L, deltaDown = 10_000_000L, elapsedMs = 1_000L)

        // Next second has lower throughput: peak must retain the higher 1s values.
        now += 1_000L
        tracker.recordTrafficDelta(c1, deltaUp = 200_000L, deltaDown = 2_000_000L, elapsedMs = 1_000L)

        // A long 10-second gap with 50 MB must amortize to 5 MB/s (below 25 MB/s peak, not 50 MB/s).
        now += 10_000L
        tracker.recordTrafficDelta(c1, deltaUp = 500_000L, deltaDown = 50_000_000L, elapsedMs = 10_000L)

        val snap = tracker.snapshot(listOf(c1, c2))
        val hk = snap.exitPolicies.first { it.name == "HK-01" }
        assertEquals(2_500_000L, hk.peakUploadBps)
        assertEquals(25_000_000L, hk.peakDownloadBps)

        val group = snap.groupPolicies.first { it.name == "Proxy" }
        assertEquals(2_500_000L, group.peakUploadBps)
        assertEquals(25_000_000L, group.peakDownloadBps)

        // Reset clears peaks too.
        tracker.reset()
        assertTrue(tracker.snapshot(emptyList()).exitPolicies.isEmpty())
    }

    @Test
    fun lightweightSnapshotPreservesSummaryMetricsAndStormsWhileOmittingHeavyDetails() {
        var now = 6_000_000L
        val tracker = PolicyStatsTracker { now }

        val activeProxy = record(1, listOf("HK-01", "Proxy"), host = "api.example.com", startMs = now, up = 128, down = 1024)
        tracker.recordOpened(activeProxy)
        tracker.recordTrafficDelta(activeProxy, deltaUp = 128, deltaDown = 1024, elapsedMs = 1_000L)

        for (i in 2..25) {
            val rej = record(
                id = i.toLong(),
                chains = listOf("REJECT", "AdBlock"),
                host = "ads.noisy.test",
                process = "com.noisy.app",
                uid = 10300,
                startMs = now,
            )
            tracker.recordOpened(rej)
            tracker.recordClosed(rej)
            now += 1_000L
        }

        tracker.recordDns(
            DnsRecord(
                id = 1L,
                domain = "dns.example.com",
                cached = false,
                rcode = "NXDOMAIN",
                timeMs = now,
            ),
        )

        val full = tracker.snapshot(listOf(activeProxy), includeDetails = true)
        val light = tracker.snapshot(listOf(activeProxy), includeDetails = false)

        // All top-level counters & storm detection semantics match identically.
        assertEquals(full.sinceMs, light.sinceMs)
        assertEquals(full.totalHits, light.totalHits)
        assertEquals(full.proxyHits, light.proxyHits)
        assertEquals(full.directHits, light.directHits)
        assertEquals(full.rejectHits, light.rejectHits)
        assertEquals(full.rejectRecentMinute, light.rejectRecentMinute)
        assertEquals(full.rejectPeakPerMinute, light.rejectPeakPerMinute)
        assertEquals(full.dnsTotalHits, light.dnsTotalHits)
        assertEquals(full.dnsRecentMinute, light.dnsRecentMinute)
        assertEquals(full.dnsPeakPerMinute, light.dnsPeakPerMinute)
        assertEquals(full.dnsFailedHits, light.dnsFailedHits)
        assertEquals(full.hasActiveStorm, light.hasActiveStorm)
        assertTrue(light.hasActiveStorm)

        // Exit & group policy metrics (hits, bytes, peaks, activeCount) match, while topHosts/topApps are omitted.
        assertEquals(full.exitPolicies.map { it.name }, light.exitPolicies.map { it.name })
        assertEquals(full.groupPolicies.map { it.name }, light.groupPolicies.map { it.name })
        for (i in full.exitPolicies.indices) {
            val f = full.exitPolicies[i]
            val l = light.exitPolicies[i]
            assertEquals(f.hits, l.hits)
            assertEquals(f.recentMinuteHits, l.recentMinuteHits)
            assertEquals(f.peakPerMinute, l.peakPerMinute)
            assertEquals(f.activeCount, l.activeCount)
            assertEquals(f.uploadBytes, l.uploadBytes)
            assertEquals(f.downloadBytes, l.downloadBytes)
            assertEquals(f.peakUploadBps, l.peakUploadBps)
            assertEquals(f.peakDownloadBps, l.peakDownloadBps)
            assertTrue(f.topHosts.isNotEmpty())
            assertTrue(l.topHosts.isEmpty())
            assertTrue(l.topApps.isEmpty())
        }

        // Storms keep policy/severity/rates and topHost/topApp for rule matching, while heavy detail lists are empty in lightweight mode.
        assertEquals(full.storms.size, light.storms.size)
        assertEquals(full.storms.first().policy, light.storms.first().policy)
        assertEquals(full.storms.first().severity, light.storms.first().severity)
        assertEquals(full.storms.first().recentMinuteHits, light.storms.first().recentMinuteHits)
        assertEquals("ads.noisy.test", full.storms.first().topHost)
        assertEquals("ads.noisy.test", light.storms.first().topHost)
        assertEquals("com.noisy.app", light.storms.first().topApp)
        assertTrue(full.hotRejectTargets.isNotEmpty())
        assertTrue(light.hotRejectTargets.isEmpty())
        assertTrue(full.hotRejectApps.isNotEmpty())
        assertTrue(light.hotRejectApps.isEmpty())
        assertTrue(full.hotDnsDomains.isNotEmpty())
        assertTrue(light.hotDnsDomains.isEmpty())
    }

    @Test
    fun slidingMinuteCounterHandlesLazyAllocationExpirationWrapAroundAndOutOfOrderTimestamps() {
        val counter = PolicyStatsTracker.SlidingMinuteCounter()
        assertFalse(counter.hasAllocatedArray)
        assertEquals(0, counter.sum(100L))

        // Single-second hits stay lazy (no 60-slot IntArray allocated).
        assertEquals(1, counter.increment(100L))
        assertEquals(2, counter.increment(100L))
        assertFalse(counter.hasAllocatedArray)
        assertEquals(2, counter.sum(100L))
        assertEquals(2, counter.sum(159L))
        assertEquals(0, counter.sum(160L))
        assertEquals(0, counter.sum(99L))

        // Hitting a second distinct timestamp materializes the compact ring array.
        assertEquals(3, counter.increment(101L))
        assertTrue(counter.hasAllocatedArray)
        assertEquals(3, counter.sum(101L))
        assertEquals(3, counter.sum(131L)) // delta == 30 (half-window boundary)
        assertEquals(3, counter.sum(132L)) // delta == 31 (other half branch)
        assertEquals(3, counter.sum(159L))
        assertEquals(1, counter.sum(160L)) // t=100 expired, t=101 still inside [101..160]
        assertEquals(0, counter.sum(161L))

        // Out-of-order hit inside active window & earlier-timestamp query.
        // 1 hit at t=99, 2 at t=100, 1 at t=101 => sum(99) == 1, sum(100) == 3, sum(101) == 4.
        assertEquals(1, counter.increment(99L))
        assertEquals(1, counter.sum(99L))
        assertEquals(3, counter.sum(100L))
        assertEquals(4, counter.sum(101L))
        assertEquals(4, counter.sum(158L))
        assertEquals(3, counter.sum(159L)) // t=99 expired
        assertEquals(1, counter.sum(160L)) // t=99 and t=100 expired

        // Wrap-around on exact modulo 60 boundary (slot of 160 == slot of 100).
        assertEquals(2, counter.increment(160L)) // t=101 (1) + t=160 (1)
        assertEquals(2, counter.sum(160L))
        assertEquals(1, counter.sum(161L)) // t=101 expired

        // Jump >= 60s drops the ring array back to lazy null.
        assertEquals(1, counter.increment(300L))
        assertFalse(counter.hasAllocatedArray)
        assertEquals(1, counter.sum(300L))

        counter.clear()
        assertFalse(counter.hasAllocatedArray)
        assertEquals(0, counter.sum(300L))
    }

    @Test
    fun lazyCountersAvoidAllocatingRingArraysForSingleSecondColdTargetsAndSelectTopKAccurately() {
        var now = 10_000_000L
        val tracker = PolicyStatsTracker { now }

        var nextId = 1L
        // 20 exit nodes x 200 distinct single-second hosts -> 4,000 cold host buckets.
        for (p in 1..20) {
            val policy = "Node-%02d".format(p)
            for (h in 1..200) {
                tracker.recordOpened(
                    record(
                        id = nextId++,
                        chains = listOf(policy, "Group-01"),
                        host = "cold-$p-$h.example.com",
                        process = "com.app.${h % 10}",
                        uid = 10000 + (h % 10),
                        startMs = now,
                    ),
                )
            }
            // One hot host per policy spanning multiple seconds to confirm top-K picks it first.
            for (s in 1..5) {
                tracker.recordOpened(
                    record(
                        id = nextId++,
                        chains = listOf(policy, "Group-01"),
                        host = "hot-$p.example.com",
                        process = "com.app.hot",
                        uid = 10999,
                        startMs = now + s * 1_000L,
                    ),
                )
            }
        }
        now += 5_000L

        val allocated = tracker.allocatedSlidingArraysCount()
        val total = tracker.totalSlidingCountersCount()
        assertTrue(
            "Expected lazy counters to allocate <10% of ring arrays, got $allocated / $total",
            total > 4_000 && allocated * 10 < total,
        )

        val snap = tracker.snapshot(emptyList(), includeDetails = true)
        assertEquals(20, snap.exitPolicies.size)
        for (policyItem in snap.exitPolicies) {
            assertEquals(10, policyItem.topHosts.size)
            assertTrue(policyItem.topHosts.first().key.startsWith("hot-"))
            assertEquals(5L, policyItem.topHosts.first().hits)
            assertEquals(5, policyItem.topHosts.first().recentMinuteHits)
        }

        tracker.reset()
        assertEquals(0, tracker.allocatedSlidingArraysCount())
    }
}
