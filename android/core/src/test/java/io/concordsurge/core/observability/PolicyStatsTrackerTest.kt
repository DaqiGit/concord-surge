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
    fun compactIdleReleasesWindowArraysAndEvictsEmptyBucketsWithoutLosingCumulativeData() {
        var now = 7_000_000L
        val tracker = PolicyStatsTracker { now }

        // Single-second targets allocate zero sliding-window backing arrays.
        val singleHit = record(1, listOf("HK-01", "Proxy"), host = "single.example.com", startMs = now, up = 100, down = 500)
        tracker.recordOpened(singleHit)
        tracker.recordClosed(singleHit)
        assertEquals(0, tracker.allocatedCounterArrayCountForTest())

        // Multi-second traffic promotes counters to compact arrays.
        for (i in 2..15) {
            now += 1_000L
            val rec = record(
                id = i.toLong(),
                chains = listOf("REJECT", "AdBlock"),
                host = "burst.ads.test",
                process = "com.burst.app",
                uid = 10400,
                startMs = now,
                up = 10L,
                down = 20L,
            )
            tracker.recordOpened(rec)
            tracker.recordTrafficDelta(rec, deltaUp = 1000L, deltaDown = 2000L, elapsedMs = 1_000L)
            tracker.recordClosed(rec)
        }
        assertTrue("Active multi-second burst should allocate compact arrays", tracker.allocatedCounterArrayCountForTest() > 0)

        // Add empty idle buckets carrying zero cumulative data.
        tracker.ensureEmptyBucketForTest("Ghost-Exit", isGroup = false)
        tracker.ensureEmptyBucketForTest("Ghost-Group", isGroup = true)
        assertEquals(3, tracker.exitBucketCountForTest())
        assertEquals(3, tracker.groupBucketCountForTest())

        val beforeCompact = tracker.snapshot(emptyList(), includeDetails = true)

        // Advance past 60s window and compact idle state.
        now += 120_000L
        tracker.compactIdle(now / 1000L)

        // All sliding-window backing arrays are released and zero-data empty buckets are evicted.
        assertEquals(0, tracker.allocatedCounterArrayCountForTest())
        assertEquals(2, tracker.exitBucketCountForTest())
        assertEquals(2, tracker.groupBucketCountForTest())

        // Every cumulative metric visible on UI / Controller API remains intact!
        val afterCompact = tracker.snapshot(emptyList(), includeDetails = true)
        assertEquals(beforeCompact.totalHits, afterCompact.totalHits)
        assertEquals(beforeCompact.proxyHits, afterCompact.proxyHits)
        assertEquals(beforeCompact.rejectHits, afterCompact.rejectHits)
        assertEquals(beforeCompact.rejectPeakPerMinute, afterCompact.rejectPeakPerMinute)
        assertEquals(0, afterCompact.rejectRecentMinute)

        val hkBefore = beforeCompact.exitPolicies.first { it.name == "HK-01" }
        val hkAfter = afterCompact.exitPolicies.first { it.name == "HK-01" }
        assertEquals(hkBefore.hits, hkAfter.hits)
        assertEquals(hkBefore.uploadBytes, hkAfter.uploadBytes)
        assertEquals(hkBefore.downloadBytes, hkAfter.downloadBytes)
        assertEquals(hkBefore.topHosts.map { it.key to it.hits }, hkAfter.topHosts.map { it.key to it.hits })

        val rejBefore = beforeCompact.exitPolicies.first { it.name == "REJECT" }
        val rejAfter = afterCompact.exitPolicies.first { it.name == "REJECT" }
        assertEquals(rejBefore.hits, rejAfter.hits)
        assertEquals(rejBefore.peakPerMinute, rejAfter.peakPerMinute)
        assertEquals(rejBefore.peakUploadBps, rejAfter.peakUploadBps)
        assertEquals(rejBefore.peakDownloadBps, rejAfter.peakDownloadBps)
        assertEquals(rejBefore.uploadBytes, rejAfter.uploadBytes)
        assertEquals(rejBefore.downloadBytes, rejAfter.downloadBytes)
        assertEquals(rejBefore.topHosts.map { it.key to it.hits }, rejAfter.topHosts.map { it.key to it.hits })
    }

    @Test
    fun deferredRateSnapshotMatchesDirectSumAcrossSparseAndDenseShiftedWindows() {
        var now = 8_000_000L
        val tracker = PolicyStatsTracker { now }

        // Sparse target (4 distinct seconds) + dense target (15 distinct seconds).
        var id = 1L
        for (s in 0 until 4) {
            now = 8_000_000L + s * 2_000L
            val rec = record(id++, listOf("HK-01", "Proxy"), host = "sparse.test", startMs = now)
            tracker.recordOpened(rec)
            tracker.recordClosed(rec)
        }
        for (s in 0 until 15) {
            now = 8_000_000L + s * 2_000L
            val rec = record(id++, listOf("HK-01", "Proxy"), host = "dense.test", startMs = now)
            tracker.recordOpened(rec)
            tracker.recordClosed(rec)
        }

        // Advance clock by 40s (so some early seconds fall out of the 60s window, exercising deferred array sum!).
        now = 8_000_000L + 65_000L
        val snap = tracker.snapshot(emptyList(), includeDetails = true)
        val hk = snap.exitPolicies.first { it.name == "HK-01" }
        val sparseItem = hk.topHosts.first { it.key == "sparse.test" }
        val denseItem = hk.topHosts.first { it.key == "dense.test" }

        // Window covers [8000 + 6, 8000 + 65]:
        // sparse hits were at +0, +2, +4, +6 -> only +6 is in window (1 hit).
        assertEquals(4L, sparseItem.hits)
        assertEquals(1, sparseItem.recentMinuteHits)
        // dense hits were at +0, +2, +4, +6..+28 -> +6..+28 = 12 hits in window.
        assertEquals(15L, denseItem.hits)
        assertEquals(12, denseItem.recentMinuteHits)
    }

    @Test
    fun recordClosedFallbackAvoidsDoubleCountAfterEvictionAndCountsRenumberedCloseOnly() {
        var now = 9_000_000L
        val tracker = PolicyStatsTracker { now }

        // 1. Open long-lived connection #1 on HK-01.
        val longLived = record(1L, listOf("HK-01", "Proxy"), host = "long.test", startMs = now, up = 100L, down = 400L)
        tracker.recordOpened(longLived)

        // 2. Evict #1 from seenIds (> 8192 newer connections).
        for (i in 2L..8_501L) {
            now += 1L
            val shortConn = record(i, listOf("DIRECT"), host = "short.test", startMs = now)
            tracker.recordOpened(shortConn)
            tracker.recordClosed(shortConn)
        }

        // 3. Long-lived #1 closes via direct recordClosed: must NOT double-count hit, and MUST record bytes.
        tracker.recordClosed(longLived)
        val hkAfterLongClose = tracker.snapshot(emptyList()).exitPolicies.first { it.name == "HK-01" }
        assertEquals("Evicted long-lived connection must not double-count on close", 1L, hkAfterLongClose.hits)
        assertEquals(500L, hkAfterLongClose.totalBytes)

        // 4. Core restarts and IDs renumber from 1; a connection appears ONLY on close with newer startMs: must NOT be missed.
        val renumberedCloseOnly = record(1L, listOf("HK-01", "Proxy"), host = "restarted.test", startMs = now + 50_000L, up = 50L, down = 150L)
        tracker.recordClosed(renumberedCloseOnly)
        val hkAfterRenumber = tracker.snapshot(emptyList()).exitPolicies.first { it.name == "HK-01" }
        assertEquals("Renumbered close-only connection must be counted once", 2L, hkAfterRenumber.hits)
        assertEquals(700L, hkAfterRenumber.totalBytes)
    }

    @Test
    fun slidingMinuteCounterRebaseLateEventAndClockRollbackStayExact() {
        // F2a: continuous progression past 125+ minutes (old epoch rebase boundary: 7430 -> 7470 -> 7500).
        val longCounter = PolicyStatsTracker.SlidingMinuteCounter()
        // Promote to ring starting at sec 0 (9 distinct seconds), then walk forward every 30s
        // landing on 7400 -> 7430 -> 7470 -> 7500 so ring stays alive continuously past 125 minutes.
        for (s in 0L..8L) {
            longCounter.increment(s)
        }
        var cur = 20L
        longCounter.increment(cur)
        while (cur < 7430L) {
            cur += 30L
            longCounter.increment(cur)
        }
        longCounter.increment(7470L)
        // Window at 7470 covers [7411..7470]: contains 7430 (1) and 7470 (1) -> sum must be 2.
        assertEquals(2, longCounter.sum(7470L))
        val sumAt7500 = longCounter.increment(7500L)
        // Window at 7500 covers [7441..7500]: 7430 expired, contains 7470 (1) and 7500 (1) -> sum MUST be 2 (not 3!).
        assertEquals("Sliding sum after >125m progression must not drift", 2, sumAt7500)
        assertEquals(2, longCounter.sum(7500L))

        // F2b: ring mode late event before 60s window (120..128 then write 68 -> same slot as 128!).
        val lateCounter = PolicyStatsTracker.SlidingMinuteCounter()
        for (s in 120L..128L) {
            lateCounter.increment(s)
        }
        assertEquals(9, lateCounter.sum(128L))
        lateCounter.increment(68L) // 60s before 128 -> outside [69..128], must NOT overwrite slot 8 (sec 128)!
        assertEquals("Late event outside window must not overwrite valid slot", 9, lateCounter.sum(128L))
        assertEquals("Slot for sec 128 must still have count 1", 1, lateCounter.sum(187L))

        // Counter itself never guesses rollback on old timestamps (even 5000s old -> ignored without wiping window).
        val oldIgnored = PolicyStatsTracker.SlidingMinuteCounter()
        oldIgnored.increment(10_000L)
        oldIgnored.increment(5_000L)
        assertEquals(1, oldIgnored.sum(10_000L))
        assertEquals(0, oldIgnored.sum(5_000L))

        // System clock rollback is detected solely from clockMs() in PolicyStatsTracker -> resets windows & frees arrays.
        var clockMs = 10_000_000L
        val tracker = PolicyStatsTracker { clockMs }
        for (i in 1..10) {
            val r = record(i.toLong(), listOf("REJECT"), host = "rb.test", startMs = clockMs)
            tracker.recordOpened(r)
            tracker.recordClosed(r)
            clockMs += 1_000L
        }
        assertTrue(tracker.allocatedCounterArrayCountForTest() > 0)
        // Roll system clock back by 1 hour: next hit resets stale windows and counts immediately.
        clockMs = 6_400_000L
        val afterRollback = record(100L, listOf("DIRECT"), host = "after-rb.test", startMs = clockMs)
        tracker.recordOpened(afterRollback)
        tracker.recordClosed(afterRollback)
        assertEquals(0, tracker.allocatedCounterArrayCountForTest())
        assertEquals(1, tracker.snapshot(emptyList()).exitPolicies.first { it.name == "DIRECT" }.recentMinuteHits)
    }

    @Test
    fun slidingMinuteCounterMatchesNaiveOracleAcrossLongSequenceGapsOutOfOrderAndRollbacks() {
        // Naive reference matching G4 model: counter ignores events strictly older than [headSec - 59],
        // and external system clock rollback invokes clear() on both SUT and oracle.
        class NaiveOracle {
            var headSec: Long = Long.MIN_VALUE
            val counts = HashMap<Long, Int>()

            fun increment(nowSec: Long): Int {
                val h = headSec
                if (h == Long.MIN_VALUE || nowSec >= h + 60L) {
                    counts.clear()
                    headSec = nowSec
                    counts[nowSec] = 1
                    return 1
                }
                if (h - nowSec >= 60L) {
                    return sum(headSec)
                }
                counts[nowSec] = (counts[nowSec] ?: 0) + 1
                if (nowSec > h) {
                    headSec = nowSec
                    val cutoff = headSec - 59L
                    counts.keys.removeIf { it < cutoff }
                }
                return sum(headSec)
            }

            fun sum(querySec: Long): Int {
                if (headSec == Long.MIN_VALUE) return 0
                if (querySec >= headSec + 60L) return 0
                val cutoff = querySec - 59L
                var total = 0
                for ((sec, cnt) in counts) {
                    if (sec in cutoff..querySec) total += cnt
                }
                return total
            }

            fun compact(nowSec: Long) {
                val h = headSec
                if (h != Long.MIN_VALUE && nowSec >= h + 60L) {
                    clear()
                }
            }

            fun clear() {
                counts.clear()
                headSec = Long.MIN_VALUE
            }
        }

        val rng = java.util.Random(20270102L)
        val sut = PolicyStatsTracker.SlidingMinuteCounter()
        val oracle = NaiveOracle()

        // Phase 1: > 130 minutes (> 7,800s) monotonic/out-of-order/gap progression (no rollbacks).
        // Phase 2: additional 2,000 steps mixing gaps, out-of-order, ancient events (ignored), and
        // external system clock rollbacks (resetting counter via clear() just like PolicyStatsTracker).
        var curSec = 10_000L
        var maxSecReached = curSec
        var sawSingle = false
        var sawSparse = false
        var sawRing = false

        for (step in 0 until 5_000) {
            val allowRollback = step >= 3_000
            val roll = rng.nextInt(100)
            val eventSec: Long = when {
                roll < 10 -> {
                    curSec += 1L
                    curSec
                }
                roll < 58 -> {
                    curSec += rng.nextInt(7).toLong()
                    curSec
                }
                roll < 72 -> {
                    curSec - (1 + rng.nextInt(59)).toLong()
                }
                roll < 84 -> {
                    // Late or very old event (60..2000s behind curSec): must be ignored without wiping window.
                    curSec - (60 + rng.nextInt(1941)).toLong()
                }
                roll < 93 || !allowRollback -> {
                    curSec += (60 + rng.nextInt(120)).toLong()
                    curSec
                }
                else -> {
                    // System clock rollback detected by clockMs(): clears windows before recording new clock time.
                    curSec -= (400 + rng.nextInt(3200)).toLong()
                    sut.clear()
                    oracle.clear()
                    curSec
                }
            }
            if (curSec > maxSecReached) maxSecReached = curSec

            if (step % 73 == 0) {
                sut.compact(curSec)
                oracle.compact(curSec)
            }

            val actualInc = sut.increment(eventSec)
            val expectedHeadSum = oracle.increment(eventSec)
            if (eventSec == oracle.headSec) {
                assertEquals("Mismatch on head increment at step=$step eventSec=$eventSec", expectedHeadSum, actualInc)
            }

            val head = oracle.headSec
            if (head != Long.MIN_VALUE) {
                for (q in longArrayOf(head, head + 15L, head + 65L)) {
                    val expectedSum = oracle.sum(q)
                    assertEquals("sum($q) mismatch at step=$step", expectedSum, sut.sum(q))
                    val snap = sut.captureForSnapshot(q)
                    assertEquals("captureForSnapshot($q).sum($q) mismatch at step=$step", expectedSum, snap.sum(q))
                    if (snap.deferredSparse != null) sawSparse = true
                    if (snap.deferredRing != null) sawRing = true
                    if (!sut.hasBackingArrayForTest() && !sut.isEmpty()) sawSingle = true
                }
            }
        }
        assertTrue("Random test must span > 125 minutes (7500s), spanned ${maxSecReached - 10_000L}s", maxSecReached - 10_000L > 7_500L)
        assertTrue("Random test must exercise single-second mode", sawSingle)
        assertTrue("Random test must exercise sparse mode", sawSparse)
        assertTrue("Random test must exercise ring mode", sawRing)
    }

    @Test
    fun unseenOldConnectionDoesNotTriggerClockRollbackAndRealRollbackResetsWindows() {
        var nowMs = 10_000_000L // 10,000s
        val tracker = PolicyStatsTracker { nowMs }

        // Populate multiple policies and DNS within the last minute.
        for (i in 1..5) {
            val rej = record(i.toLong(), listOf("REJECT", "AdBlock"), host = "ads.test", startMs = nowMs)
            tracker.recordOpened(rej)
            tracker.recordClosed(rej)
            val proxy = record(100L + i, listOf("HK-01", "Proxy"), host = "api.test", startMs = nowMs)
            tracker.recordOpened(proxy)
            tracker.recordClosed(proxy)
            tracker.recordDns(DnsRecord(id = i.toLong(), domain = "dns.test", cached = false, rcode = "NOERROR", timeMs = nowMs))
            nowMs += 1_000L
        }
        val before = tracker.snapshot(emptyList(), includeDetails = true)
        assertEquals(5, before.rejectRecentMinute)
        assertEquals(5, before.dnsRecentMinute)
        assertEquals(5, before.exitPolicies.first { it.name == "HK-01" }.recentMinuteHits)

        // System clock stays unchanged; an unseen long-lived connection that began 1,000 seconds ago arrives in snapshot!
        val ancientConn = record(999L, listOf("DIRECT"), host = "ancient.test", startMs = nowMs - 1_000_000L)
        tracker.recordOpened(ancientConn)

        // All existing recent-minute stats across policies & DNS MUST remain intact, while cumulative hit increments!
        val afterAncient = tracker.snapshot(listOf(ancientConn), includeDetails = true)
        assertEquals(11L, afterAncient.totalHits)
        assertEquals(1L, afterAncient.directHits)
        assertEquals("Ancient connection must NOT wipe REJECT recent-minute rate", 5, afterAncient.rejectRecentMinute)
        assertEquals("Ancient connection must NOT wipe DNS recent-minute rate", 5, afterAncient.dnsRecentMinute)
        assertEquals("Ancient connection must NOT wipe HK-01 recent-minute rate", 5, afterAncient.exitPolicies.first { it.name == "HK-01" }.recentMinuteHits)
        assertEquals("Ancient connection outside 60s window should have 0 recent hits", 0, afterAncient.exitPolicies.first { it.name == "DIRECT" }.recentMinuteHits)

        // Future-timestamped event must be clamped to current clockMs() (never push windows into the future).
        val futureConn = record(1000L, listOf("DIRECT"), host = "future.test", startMs = nowMs + 600_000L)
        tracker.recordOpened(futureConn)
        val afterFuture = tracker.snapshot(listOf(ancientConn, futureConn), includeDetails = true)
        assertEquals("Clamped future event must appear in current minute", 1, afterFuture.exitPolicies.first { it.name == "DIRECT" }.recentMinuteHits)
        nowMs += 65_000L
        val afterWindowPassed = tracker.snapshot(emptyList(), includeDetails = true)
        assertEquals("Clamped future event must expire after 65s, not stay pinned in future", 0, afterWindowPassed.exitPolicies.first { it.name == "DIRECT" }.recentMinuteHits)

        // Real system clock rollback by 1 hour: new hits must immediately count in the rolled-back window!
        nowMs -= 3_600_000L
        val postRollback = record(1001L, listOf("REJECT"), host = "post-rb.test", startMs = nowMs)
        tracker.recordOpened(postRollback)
        val afterRollback = tracker.snapshot(listOf(postRollback), includeDetails = true)
        assertEquals(1, afterRollback.rejectRecentMinute)
        assertEquals(1, afterRollback.exitPolicies.first { it.name == "REJECT" }.recentMinuteHits)
    }

    @Test
    fun slidingMinuteCounterHandlesLazyAllocationExpirationWrapAroundAndOutOfOrderTimestamps() {
        val counter = PolicyStatsTracker.SlidingMinuteCounter()
        assertFalse(counter.hasAllocatedArray)
        assertEquals(0, counter.sum(100L))

        // Single-second hits stay lazy (no backing array allocated).
        assertEquals(1, counter.increment(100L))
        assertEquals(2, counter.increment(100L))
        assertFalse(counter.hasAllocatedArray)
        assertEquals(2, counter.sum(100L))
        assertEquals(2, counter.sum(159L))
        assertEquals(0, counter.sum(160L))
        assertEquals(0, counter.sum(99L))

        // Hitting a second distinct timestamp materializes the compact backing array.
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

        // Jump >= 60s drops the backing array back to lazy null.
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
