package io.concordsurge.core.observability

import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.DnsStormTarget
import io.concordsurge.shared.model.HitTargetItem
import io.concordsurge.shared.model.PolicyCategory
import io.concordsurge.shared.model.PolicyHitItem
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.StormAlert

private const val WINDOW_SECONDS = 60
private const val SPARSE_MAX_ENTRIES = 8
private const val SPARSE_INITIAL_CAP = 4
private const val SPARSE_COUNT_MASK = 0x03FF_FFFF
private const val SPARSE_AGE_SHIFT = 26
private const val COMPACT_INTERVAL_SEC = 60L
private const val EMPTY_RING_SEC_OFFSET = Int.MIN_VALUE

private const val MAX_SEEN_IDS = 8_192
private const val MAX_HOSTS_PER_POLICY = 256
private const val MAX_APPS_PER_POLICY = 128
private const val MAX_DNS_DOMAINS = 256
private const val TOP_PER_POLICY = 10
private const val TOP_REJECT_TARGETS = 25
private const val TOP_REJECT_APPS = 15
private const val TOP_DNS_DOMAINS = 25

internal const val STORM_MEDIUM_PER_MIN = 20
internal const val STORM_HIGH_PER_MIN = 60
internal const val STORM_PEAK_PER_MIN = 30

/**
 * Unbounded-count, bounded-memory per-policy hit tracker and REJECT storm detector.
 *
 * Thread-safety contract:
 * - Mutated and captured exclusively under [ObservabilityStore]'s `rwLock` (write lock for
 *   mutations, read lock for [captureSnapshotState]).
 * - [captureSnapshotState] produces an immutable [RawSnapshot] with zero shared mutable references
 *   so [materializeSnapshot] can aggregate, sum shifted windows, and sort completely outside locks.
 */
internal class PolicyStatsTracker(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private var sinceMs: Long = clockMs()
    private var totalHits: Long = 0L
    private var rejectHits: Long = 0L
    private var directHits: Long = 0L
    private var proxyHits: Long = 0L
    private val rejectRate = SlidingMinuteCounter()
    private var rejectPeakPerMinute: Int = 0

    private var dnsTotalHits: Long = 0L
    private var dnsFailedHits: Long = 0L
    private val dnsRate = SlidingMinuteCounter()
    private var dnsPeakPerMinute: Int = 0
    private var lastClockSec: Long = Long.MIN_VALUE
    private var lastCompactSec: Long = Long.MIN_VALUE

    // Dedup guard for snapshot resyncs and duplicate `opened` deltas: id -> beganMs.
    private val seenIds = LinkedHashMap<Long, Long>()
    private var maxSeenId: Long = 0L
    private var hasEvictedSeenIds: Boolean = false
    private var maxEvictedBeganMs: Long = Long.MIN_VALUE

    private val exitBuckets = LinkedHashMap<String, PolicyBucket>()
    private val groupBuckets = LinkedHashMap<String, PolicyBucket>()
    private val rejectHostBuckets = LinkedHashMap<String, TargetBucket>()
    private val rejectAppBuckets = LinkedHashMap<String, TargetBucket>()
    private val dnsDomainBuckets = LinkedHashMap<String, DnsDomainBucket>()

    fun recordOpened(rec: RequestRecord) {
        if (!markSeen(rec.id, rec.beganMs)) return
        val clockNowMs = clockMs()
        val clockSec = observeSystemClock(clockNowMs)
        val rawEventMs = rec.beganMs.takeIf { it > 0L } ?: clockNowMs
        // Clamp future timestamps to current system clock so skewed events cannot push windows forward.
        val eventMs = minOf(rawEventMs, clockNowMs)
        val eventSec = eventMs / 1000L
        val inWindow = eventSec > clockSec - WINDOW_SECONDS

        val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
        val category = classifyPolicy(exitName)
        totalHits++
        when (category) {
            PolicyCategory.REJECT -> {
                rejectHits++
                if (inWindow) {
                    val recent = rejectRate.increment(eventSec)
                    if (recent > rejectPeakPerMinute) rejectPeakPerMinute = recent
                }
            }
            PolicyCategory.DIRECT -> directHits++
            PolicyCategory.PROXY -> proxyHits++
        }

        val hostKey = rec.displayHost.takeIf { it.isNotBlank() && it != "unknown" }
        val appKey = rec.process?.takeIf { it.isNotBlank() } ?: rec.uid?.let { "uid:$it" }

        val exitBucket = exitBuckets.getOrPut(exitName) { PolicyBucket(exitName, category, isGroup = false) }
        exitBucket.recordHit(eventMs, eventSec, inWindow, hostKey, appKey, rec.uid)

        // Concord chains are leaf-first: chains[0] is exit node, chains[1..] are policy groups.
        forEachDistinctGroup(rec.chains) { groupName ->
            val groupCategory = classifyPolicy(groupName)
            val bucket = groupBuckets.getOrPut(groupName) {
                PolicyBucket(groupName, groupCategory, isGroup = true)
            }
            bucket.recordHit(eventMs, eventSec, inWindow, hostKey, appKey, rec.uid)
        }

        if (category == PolicyCategory.REJECT) {
            if (hostKey != null) {
                val tb = rejectHostBuckets.getOrPut(hostKey) { TargetBucket(hostKey, uid = null, policy = exitName) }
                tb.policy = exitName
                tb.recordHit(eventMs, eventSec, inWindow)
                pruneTargetsIfNeeded(rejectHostBuckets, MAX_HOSTS_PER_POLICY)
            }
            if (appKey != null) {
                val tb = rejectAppBuckets.getOrPut(appKey) { TargetBucket(appKey, uid = rec.uid, policy = exitName) }
                tb.policy = exitName
                if (tb.uid == null && rec.uid != null) tb.uid = rec.uid
                tb.recordHit(eventMs, eventSec, inWindow)
                pruneTargetsIfNeeded(rejectAppBuckets, MAX_APPS_PER_POLICY)
            }
        }
    }

    fun recordTrafficDelta(
        rec: RequestRecord,
        deltaUp: Long,
        deltaDown: Long,
        elapsedMs: Long,
        prevSampleMs: Long = 0L,
    ) {
        val up = deltaUp.coerceAtLeast(0L)
        val down = deltaDown.coerceAtLeast(0L)
        if (up == 0L && down == 0L) return

        val nowMs = clockMs()
        val rawSec = observeSystemClock(nowMs)
        val prevSec = if (prevSampleMs > 0L) prevSampleMs / 1000L else Long.MIN_VALUE
        // Avoid double-bucketing when a 1s periodic tick jitters slightly under 1000 ms within the same wall-clock second.
        val bucketSec = if (elapsedMs >= 500L && rawSec == prevSec) rawSec + 1L else rawSec
        val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
        val exitCategory = classifyPolicy(exitName)
        val exitBucket = exitBuckets.getOrPut(exitName) { PolicyBucket(exitName, exitCategory, isGroup = false) }
        exitBucket.recordTrafficDelta(bucketSec, up, down, elapsedMs)

        forEachDistinctGroup(rec.chains) { groupName ->
            val groupCategory = classifyPolicy(groupName)
            val bucket = groupBuckets.getOrPut(groupName) {
                PolicyBucket(groupName, groupCategory, isGroup = true)
            }
            bucket.recordTrafficDelta(bucketSec, up, down, elapsedMs)
        }
    }

    fun recordClosed(rec: RequestRecord, alreadyOpened: Boolean = false) {
        // Ensure a connection that appeared only on close (shouldn't happen normally) is still counted,
        // without double-counting long-lived connections evicted from `seenIds` and without missing
        // renumbered connections after a core restart.
        if (!alreadyOpened) {
            val recordedBegan = seenIds[rec.id]
            val alreadySeen = recordedBegan != null && recordedBegan == rec.beganMs
            if (!alreadySeen) {
                val neverOpened = !hasEvictedSeenIds ||
                    rec.id > maxSeenId ||
                    (rec.beganMs > 0L && rec.beganMs > maxEvictedBeganMs)
                if (neverOpened) {
                    recordOpened(rec)
                }
            }
        }
        val up = rec.upload.coerceAtLeast(0L)
        val down = rec.download.coerceAtLeast(0L)
        if (up == 0L && down == 0L) return

        val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
        exitBuckets[exitName]?.addClosedBytes(up, down)

        forEachDistinctGroup(rec.chains) { groupName ->
            groupBuckets[groupName]?.addClosedBytes(up, down)
        }
    }

    fun recordDns(rec: DnsRecord) {
        val domain = rec.domain.trim().trimEnd('.')
        if (domain.isEmpty()) return
        val clockNowMs = clockMs()
        val clockSec = observeSystemClock(clockNowMs)
        val rawEventMs = rec.timeMs.takeIf { it > 0L } ?: clockNowMs
        val eventMs = minOf(rawEventMs, clockNowMs)
        val eventSec = eventMs / 1000L
        val inWindow = eventSec > clockSec - WINDOW_SECONDS

        dnsTotalHits++
        if (rec.isFailed) dnsFailedHits++
        if (inWindow) {
            val recent = dnsRate.increment(eventSec)
            if (recent > dnsPeakPerMinute) dnsPeakPerMinute = recent
        }

        val bucket = dnsDomainBuckets.getOrPut(domain) { DnsDomainBucket(domain) }
        bucket.recordHit(eventMs, eventSec, inWindow, failed = rec.isFailed, cached = rec.cached)
        pruneDnsDomainsIfNeeded(dnsDomainBuckets, MAX_DNS_DOMAINS)
    }

    /**
     * Releases expired sliding-window arrays across all buckets and evicts idle buckets that carry
     * no user-visible cumulative data (hits, bytes, peaks, lastHitMs, or retained targets).
     * Never deletes buckets holding cumulative session metrics visible in UI or Controller API.
     */
    internal fun compactIdle(nowSec: Long = clockMs() / 1000L) {
        lastCompactSec = nowSec
        rejectRate.compact(nowSec)
        dnsRate.compact(nowSec)
        compactPolicyMap(exitBuckets, nowSec)
        compactPolicyMap(groupBuckets, nowSec)
        compactTargetMap(rejectHostBuckets, nowSec)
        compactTargetMap(rejectAppBuckets, nowSec)
        compactDnsMap(dnsDomainBuckets, nowSec)
    }

    /**
     * Detects real system wall-clock rollbacks using ONLY [clockMs] (never event timestamps like
     * `rec.beganMs`), resetting all sliding windows uniformly when the system clock moves back
     * by >= 1 minute while preserving all cumulative metrics.
     */
    private fun observeSystemClock(clockNowMs: Long): Long {
        val clockSec = clockNowMs / 1000L
        val prevClock = lastClockSec
        if (prevClock != Long.MIN_VALUE && clockSec < prevClock) {
            if (prevClock - clockSec >= WINDOW_SECONDS) {
                resetAllWindows(clockSec)
            } else if (lastCompactSec != Long.MIN_VALUE && clockSec < lastCompactSec) {
                lastCompactSec = clockSec
            }
        } else {
            maybeCompactIdle(clockSec)
        }
        lastClockSec = clockSec
        return clockSec
    }

    private fun resetAllWindows(nowSec: Long) {
        lastCompactSec = nowSec
        rejectRate.clear()
        dnsRate.clear()
        for (b in exitBuckets.values) b.clearWindow()
        for (b in groupBuckets.values) b.clearWindow()
        for (tb in rejectHostBuckets.values) tb.clearWindow()
        for (tb in rejectAppBuckets.values) tb.clearWindow()
        for (db in dnsDomainBuckets.values) db.clearWindow()
    }

    private fun maybeCompactIdle(nowSec: Long) {
        if (lastCompactSec == Long.MIN_VALUE) {
            lastCompactSec = nowSec
            return
        }
        if (nowSec - lastCompactSec >= COMPACT_INTERVAL_SEC) {
            compactIdle(nowSec)
        }
    }

    /** Exposed for unit testing idle-bucket eviction & memory-compaction invariants. */
    internal fun ensureEmptyBucketForTest(name: String, isGroup: Boolean = false) {
        val map = if (isGroup) groupBuckets else exitBuckets
        map.getOrPut(name) { PolicyBucket(name, classifyPolicy(name), isGroup = isGroup) }
    }

    internal fun exitBucketCountForTest(): Int = exitBuckets.size
    internal fun groupBucketCountForTest(): Int = groupBuckets.size
    internal fun allocatedCounterArrayCountForTest(): Int {
        var count = 0
        if (rejectRate.hasBackingArrayForTest()) count++
        if (dnsRate.hasBackingArrayForTest()) count++
        for (b in exitBuckets.values) count += b.allocatedArrayCountForTest()
        for (b in groupBuckets.values) count += b.allocatedArrayCountForTest()
        for (tb in rejectHostBuckets.values) if (tb.hasBackingArrayForTest()) count++
        for (tb in rejectAppBuckets.values) if (tb.hasBackingArrayForTest()) count++
        for (db in dnsDomainBuckets.values) if (db.hasBackingArrayForTest()) count++
        return count
    }

    /** Count of sliding-window counters that currently hold an allocated backing array. */
    internal fun allocatedSlidingArraysCount(): Int = allocatedCounterArrayCountForTest()

    /** Total number of logical sliding-window counters currently live across all buckets. */
    internal fun totalSlidingCountersCount(): Int {
        var count = 2 + exitBuckets.size + groupBuckets.size +
            rejectHostBuckets.size + rejectAppBuckets.size + dnsDomainBuckets.size
        for (b in exitBuckets.values) count += b.hosts.size + b.apps.size
        for (b in groupBuckets.values) count += b.hosts.size + b.apps.size
        return count
    }

    fun reset() {
        sinceMs = clockMs()
        totalHits = 0L
        rejectHits = 0L
        directHits = 0L
        proxyHits = 0L
        rejectRate.clear()
        rejectPeakPerMinute = 0
        dnsTotalHits = 0L
        dnsFailedHits = 0L
        dnsRate.clear()
        dnsPeakPerMinute = 0
        lastClockSec = Long.MIN_VALUE
        lastCompactSec = Long.MIN_VALUE
        exitBuckets.clear()
        groupBuckets.clear()
        rejectHostBuckets.clear()
        rejectAppBuckets.clear()
        dnsDomainBuckets.clear()
        // Keep `seenIds` / `maxSeenId` intact so already-open active connections are not double-counted
        // on the next snapshot resync, while every newly opened connection after reset counts from 0.
    }

    /**
     * Captures a minimal point-in-time copy of tracker state under the caller's read lock.
     * Performs no sorting, no active-connection aggregation, and no 60-slot ring summation.
     */
    fun captureSnapshotState(includeDetails: Boolean = true): RawSnapshot {
        val nowSec = clockMs() / 1000L
        val exits = ArrayList<RawPolicyBucket>(exitBuckets.size)
        for (b in exitBuckets.values) {
            val rateSnap = b.rate.captureForSnapshot(nowSec)
            val needsTargetsForStorm = !includeDetails &&
                b.category == PolicyCategory.REJECT &&
                (b.peakPerMinute >= STORM_PEAK_PER_MIN || rateSnap.upperBound >= STORM_MEDIUM_PER_MIN)
            val copyTargets = includeDetails || needsTargetsForStorm
            exits.add(b.captureRaw(nowSec, rateSnap, copyTargets = copyTargets))
        }
        val groups = ArrayList<RawPolicyBucket>(groupBuckets.size)
        for (b in groupBuckets.values) {
            val rateSnap = b.rate.captureForSnapshot(nowSec)
            groups.add(b.captureRaw(nowSec, rateSnap, copyTargets = includeDetails))
        }
        val rejectHosts = if (includeDetails) {
            ArrayList<RawTarget>(rejectHostBuckets.size).apply {
                for (tb in rejectHostBuckets.values) add(tb.captureRaw(nowSec))
            }
        } else {
            emptyList()
        }
        val rejectApps = if (includeDetails) {
            ArrayList<RawTarget>(rejectAppBuckets.size).apply {
                for (tb in rejectAppBuckets.values) add(tb.captureRaw(nowSec))
            }
        } else {
            emptyList()
        }
        val dnsDomains = if (includeDetails) {
            ArrayList<RawDnsDomain>(dnsDomainBuckets.size).apply {
                for (db in dnsDomainBuckets.values) add(db.captureRaw(nowSec))
            }
        } else {
            emptyList()
        }
        return RawSnapshot(
            nowSec = nowSec,
            includeDetails = includeDetails,
            sinceMs = sinceMs,
            totalHits = totalHits,
            rejectHits = rejectHits,
            rejectRate = rejectRate.captureForSnapshot(nowSec),
            rejectPeakPerMinute = rejectPeakPerMinute,
            directHits = directHits,
            proxyHits = proxyHits,
            dnsTotalHits = dnsTotalHits,
            dnsRate = dnsRate.captureForSnapshot(nowSec),
            dnsPeakPerMinute = dnsPeakPerMinute,
            dnsFailedHits = dnsFailedHits,
            exits = exits,
            groups = groups,
            rejectHosts = rejectHosts,
            rejectApps = rejectApps,
            dnsDomains = dnsDomains,
        )
    }

    fun snapshot(
        activeRecords: Collection<RequestRecord>,
        includeDetails: Boolean = true,
    ): PolicyStatsSnapshot = materializeSnapshot(captureSnapshotState(includeDetails), activeRecords)

    private fun markSeen(id: Long, beganMs: Long): Boolean {
        val existing = seenIds[id]
        if (existing != null && existing == beganMs) return false
        if (existing != null) {
            // Re-insert so a renumbered ID moves to the newest position in insertion order.
            seenIds.remove(id)
        }
        seenIds[id] = beganMs
        if (id > maxSeenId) maxSeenId = id
        if (seenIds.size > MAX_SEEN_IDS) {
            val it = seenIds.entries.iterator()
            if (it.hasNext()) {
                val evicted = it.next()
                hasEvictedSeenIds = true
                if (evicted.value > maxEvictedBeganMs) maxEvictedBeganMs = evicted.value
                it.remove()
            }
        }
        return true
    }

    internal class RateSnapshot(
        val immediateSum: Int,
        val headSec: Long,
        val deferredSparse: IntArray?,
        val deferredRing: IntArray?,
        val deferredRingSecOffsets: IntArray?,
        val deferredRingBaseSec: Long,
    ) {
        val upperBound: Int
            get() = immediateSum

        fun sum(nowSec: Long): Int {
            val sparse = deferredSparse
            if (sparse != null) {
                val cutoff = nowSec - (WINDOW_SECONDS - 1)
                var total = 0
                for (entry in sparse) {
                    val sec = headSec - (entry ushr SPARSE_AGE_SHIFT)
                    if (sec in cutoff..nowSec) total += (entry and SPARSE_COUNT_MASK)
                }
                return total
            }
            val ring = deferredRing
            val secOffsets = deferredRingSecOffsets
            if (ring != null && secOffsets != null) {
                val cutoff = nowSec - (WINDOW_SECONDS - 1)
                var total = 0
                for (i in 0 until WINDOW_SECONDS) {
                    val off = secOffsets[i]
                    if (off == EMPTY_RING_SEC_OFFSET) continue
                    val sec = deferredRingBaseSec + off.toLong()
                    if (sec in cutoff..nowSec) total += ring[i]
                }
                return total
            }
            return immediateSum
        }
    }

    internal class RawTarget(
        val key: String,
        val uid: Int?,
        val policy: String,
        val hits: Long,
        val lastHitMs: Long,
        val recentImmediate: Int,
        val deferredRate: RateSnapshot?,
    ) {
        fun recentAt(nowSec: Long): Int = deferredRate?.sum(nowSec) ?: recentImmediate

        fun toModelWithRecent(recentMinuteHits: Int): HitTargetItem = HitTargetItem(
            key = key,
            uid = uid,
            policy = policy,
            hits = hits,
            recentMinuteHits = recentMinuteHits,
            lastHitMs = lastHitMs,
        )

        fun toModel(nowSec: Long): HitTargetItem = toModelWithRecent(recentAt(nowSec))
    }

    internal class RawDnsDomain(
        val domain: String,
        val hits: Long,
        val failedHits: Long,
        val cachedHits: Long,
        val lastHitMs: Long,
        val recentImmediate: Int,
        val deferredRate: RateSnapshot?,
    ) {
        fun recentAt(nowSec: Long): Int = deferredRate?.sum(nowSec) ?: recentImmediate

        fun toModelWithRecent(recentMinuteHits: Int): DnsStormTarget = DnsStormTarget(
            domain = domain,
            hits = hits,
            recentMinuteHits = recentMinuteHits,
            failedHits = failedHits,
            cachedHits = cachedHits,
            lastHitMs = lastHitMs,
        )

        fun toModel(nowSec: Long): DnsStormTarget = toModelWithRecent(recentAt(nowSec))
    }

    internal class RawPolicyBucket(
        val name: String,
        val category: PolicyCategory,
        val isGroup: Boolean,
        val hits: Long,
        val peakPerMinute: Int,
        val closedUp: Long,
        val closedDown: Long,
        val peakUploadBps: Long,
        val peakDownloadBps: Long,
        val lastHitMs: Long,
        val rate: RateSnapshot,
        val hosts: List<RawTarget>,
        val apps: List<RawTarget>,
    )

    internal class RawSnapshot(
        val nowSec: Long,
        val includeDetails: Boolean,
        val sinceMs: Long,
        val totalHits: Long,
        val rejectHits: Long,
        val rejectRate: RateSnapshot,
        val rejectPeakPerMinute: Int,
        val directHits: Long,
        val proxyHits: Long,
        val dnsTotalHits: Long,
        val dnsRate: RateSnapshot,
        val dnsPeakPerMinute: Int,
        val dnsFailedHits: Long,
        val exits: List<RawPolicyBucket>,
        val groups: List<RawPolicyBucket>,
        val rejectHosts: List<RawTarget>,
        val rejectApps: List<RawTarget>,
        val dnsDomains: List<RawDnsDomain>,
    )

    private class PolicyBucket(
        val name: String,
        val category: PolicyCategory,
        val isGroup: Boolean,
    ) {
        var hits: Long = 0L
        var peakPerMinute: Int = 0
        var closedUp: Long = 0L
        var closedDown: Long = 0L
        var peakUploadBps: Long = 0L
        var peakDownloadBps: Long = 0L
        private var rateSec: Long = Long.MIN_VALUE
        private var rateSecUp: Long = 0L
        private var rateSecDown: Long = 0L
        var lastHitMs: Long = 0L
        val rate = SlidingMinuteCounter()
        val hosts = LinkedHashMap<String, TargetBucket>()
        val apps = LinkedHashMap<String, TargetBucket>()

        fun hasCumulativeData(): Boolean =
            hits > 0L ||
                closedUp > 0L ||
                closedDown > 0L ||
                peakPerMinute > 0 ||
                peakUploadBps > 0L ||
                peakDownloadBps > 0L ||
                lastHitMs > 0L ||
                hosts.isNotEmpty() ||
                apps.isNotEmpty()

        fun isWindowEmpty(nowSec: Long): Boolean = rate.isWindowEmpty(nowSec)

        fun compact(nowSec: Long) {
            rate.compact(nowSec)
            compactTargetMap(hosts, nowSec)
            compactTargetMap(apps, nowSec)
        }

        fun allocatedArrayCountForTest(): Int {
            var count = if (rate.hasBackingArrayForTest()) 1 else 0
            for (tb in hosts.values) if (tb.hasBackingArrayForTest()) count++
            for (tb in apps.values) if (tb.hasBackingArrayForTest()) count++
            return count
        }

        fun recordTrafficDelta(nowSec: Long, deltaUp: Long, deltaDown: Long, elapsedMs: Long) {
            if (elapsedMs > 1_500L) {
                val upBps = (deltaUp * 1_000L) / elapsedMs
                val downBps = (deltaDown * 1_000L) / elapsedMs
                if (upBps > peakUploadBps) peakUploadBps = upBps
                if (downBps > peakDownloadBps) peakDownloadBps = downBps
                return
            }
            if (rateSec != nowSec) {
                rateSec = nowSec
                rateSecUp = deltaUp
                rateSecDown = deltaDown
            } else {
                rateSecUp += deltaUp
                rateSecDown += deltaDown
            }
            if (rateSecUp > peakUploadBps) peakUploadBps = rateSecUp
            if (rateSecDown > peakDownloadBps) peakDownloadBps = rateSecDown
        }

        fun clearWindow() {
            rate.clear()
            for (tb in hosts.values) tb.clearWindow()
            for (tb in apps.values) tb.clearWindow()
        }

        fun recordHit(nowMs: Long, nowSec: Long, inWindow: Boolean, hostKey: String?, appKey: String?, uid: Int?) {
            hits++
            if (nowMs > lastHitMs) lastHitMs = nowMs
            if (inWindow) {
                val recent = rate.increment(nowSec)
                if (recent > peakPerMinute) peakPerMinute = recent
            }

            if (hostKey != null) {
                val tb = hosts.getOrPut(hostKey) { TargetBucket(hostKey, uid = null, policy = name) }
                tb.recordHit(nowMs, nowSec, inWindow)
                pruneTargetsIfNeeded(hosts, MAX_HOSTS_PER_POLICY)
            }
            if (appKey != null) {
                val tb = apps.getOrPut(appKey) { TargetBucket(appKey, uid = uid, policy = name) }
                if (tb.uid == null && uid != null) tb.uid = uid
                tb.recordHit(nowMs, nowSec, inWindow)
                pruneTargetsIfNeeded(apps, MAX_APPS_PER_POLICY)
            }
        }

        fun addClosedBytes(up: Long, down: Long) {
            closedUp += up
            closedDown += down
        }

        fun captureRaw(nowSec: Long, rateSnap: RateSnapshot, copyTargets: Boolean): RawPolicyBucket {
            val rawHosts = if (copyTargets && hosts.isNotEmpty()) {
                ArrayList<RawTarget>(hosts.size).apply {
                    for (tb in hosts.values) add(tb.captureRaw(nowSec))
                }
            } else {
                emptyList()
            }
            val rawApps = if (copyTargets && apps.isNotEmpty()) {
                ArrayList<RawTarget>(apps.size).apply {
                    for (tb in apps.values) add(tb.captureRaw(nowSec))
                }
            } else {
                emptyList()
            }
            return RawPolicyBucket(
                name = name,
                category = category,
                isGroup = isGroup,
                hits = hits,
                peakPerMinute = peakPerMinute,
                closedUp = closedUp,
                closedDown = closedDown,
                peakUploadBps = peakUploadBps,
                peakDownloadBps = peakDownloadBps,
                lastHitMs = lastHitMs,
                rate = rateSnap,
                hosts = rawHosts,
                apps = rawApps,
            )
        }
    }

    /**
     * Target bucket with zero-allocation inline single-second window state; only allocates a
     * [SlidingMinuteCounter] when hits span >= 2 distinct seconds within the same 60-second window,
     * and releases it once expired.
     */
    private class TargetBucket(
        val key: String,
        var uid: Int?,
        var policy: String,
    ) {
        var hits: Long = 0L
        var lastHitMs: Long = 0L
        private var inlineSec: Long = Long.MIN_VALUE
        private var inlineCount: Int = 0
        private var rate: SlidingMinuteCounter? = null

        fun clearWindow() {
            rate = null
            inlineSec = Long.MIN_VALUE
            inlineCount = 0
        }

        fun recordHit(nowMs: Long, nowSec: Long, inWindow: Boolean) {
            hits++
            if (nowMs > lastHitMs) lastHitMs = nowMs
            if (!inWindow) return
            val counter = rate
            if (counter != null) {
                counter.incrementOnly(nowSec)
                if (!counter.hasBackingArrayForTest()) {
                    // Counter collapsed back to single-second mode after a >= 60s gap; drop wrapper object.
                    inlineSec = counter.singleSecOrMin()
                    inlineCount = counter.singleCountOrZero()
                    rate = null
                }
                return
            }
            val curSec = inlineSec
            if (curSec == Long.MIN_VALUE || nowSec >= curSec + WINDOW_SECONDS) {
                inlineSec = nowSec
                inlineCount = 1
            } else if (nowSec == curSec) {
                inlineCount++
            } else if (curSec - nowSec >= WINDOW_SECONDS) {
                // Out-of-order hit strictly older than the 60s window ending at curSec.
                return
            } else {
                val promoted = SlidingMinuteCounter.fromSingle(curSec, inlineCount)
                promoted.incrementOnly(nowSec)
                rate = promoted
                inlineSec = Long.MIN_VALUE
                inlineCount = 0
            }
        }

        fun isWindowEmpty(nowSec: Long): Boolean {
            val counter = rate
            if (counter != null) return counter.isWindowEmpty(nowSec)
            val curSec = inlineSec
            return curSec == Long.MIN_VALUE || nowSec >= curSec + WINDOW_SECONDS || nowSec < curSec
        }

        fun compact(nowSec: Long) {
            val counter = rate
            if (counter != null) {
                counter.compact(nowSec)
                if (counter.isEmpty()) {
                    rate = null
                    inlineSec = Long.MIN_VALUE
                    inlineCount = 0
                }
            } else if (inlineSec != Long.MIN_VALUE && nowSec >= inlineSec + WINDOW_SECONDS) {
                inlineSec = Long.MIN_VALUE
                inlineCount = 0
            }
        }

        fun hasBackingArrayForTest(): Boolean = rate?.hasBackingArrayForTest() == true

        fun captureRaw(nowSec: Long): RawTarget {
            val counter = rate
            if (counter == null) {
                val curSec = inlineSec
                val recent = if (curSec != Long.MIN_VALUE && curSec in (nowSec - (WINDOW_SECONDS - 1))..nowSec) {
                    inlineCount
                } else {
                    0
                }
                return RawTarget(
                    key = key,
                    uid = uid,
                    policy = policy,
                    hits = hits,
                    lastHitMs = lastHitMs,
                    recentImmediate = recent,
                    deferredRate = null,
                )
            }
            val snap = counter.captureForSnapshot(nowSec)
            return RawTarget(
                key = key,
                uid = uid,
                policy = policy,
                hits = hits,
                lastHitMs = lastHitMs,
                recentImmediate = snap.immediateSum,
                deferredRate = if (snap.deferredSparse != null || snap.deferredRing != null) snap else null,
            )
        }
    }

    private class DnsDomainBucket(
        val domain: String,
    ) {
        var hits: Long = 0L
        var failedHits: Long = 0L
        var cachedHits: Long = 0L
        var lastHitMs: Long = 0L
        private var inlineSec: Long = Long.MIN_VALUE
        private var inlineCount: Int = 0
        private var rate: SlidingMinuteCounter? = null

        fun clearWindow() {
            rate = null
            inlineSec = Long.MIN_VALUE
            inlineCount = 0
        }

        fun recordHit(nowMs: Long, nowSec: Long, inWindow: Boolean, failed: Boolean, cached: Boolean) {
            hits++
            if (failed) failedHits++
            if (cached) cachedHits++
            if (nowMs > lastHitMs) lastHitMs = nowMs
            if (!inWindow) return
            val counter = rate
            if (counter != null) {
                counter.incrementOnly(nowSec)
                if (!counter.hasBackingArrayForTest()) {
                    inlineSec = counter.singleSecOrMin()
                    inlineCount = counter.singleCountOrZero()
                    rate = null
                }
                return
            }
            val curSec = inlineSec
            if (curSec == Long.MIN_VALUE || nowSec >= curSec + WINDOW_SECONDS) {
                inlineSec = nowSec
                inlineCount = 1
            } else if (nowSec == curSec) {
                inlineCount++
            } else if (curSec - nowSec >= WINDOW_SECONDS) {
                return
            } else {
                val promoted = SlidingMinuteCounter.fromSingle(curSec, inlineCount)
                promoted.incrementOnly(nowSec)
                rate = promoted
                inlineSec = Long.MIN_VALUE
                inlineCount = 0
            }
        }

        fun isWindowEmpty(nowSec: Long): Boolean {
            val counter = rate
            if (counter != null) return counter.isWindowEmpty(nowSec)
            val curSec = inlineSec
            return curSec == Long.MIN_VALUE || nowSec >= curSec + WINDOW_SECONDS || nowSec < curSec
        }

        fun compact(nowSec: Long) {
            val counter = rate
            if (counter != null) {
                counter.compact(nowSec)
                if (counter.isEmpty()) {
                    rate = null
                    inlineSec = Long.MIN_VALUE
                    inlineCount = 0
                }
            } else if (inlineSec != Long.MIN_VALUE && nowSec >= inlineSec + WINDOW_SECONDS) {
                inlineSec = Long.MIN_VALUE
                inlineCount = 0
            }
        }

        fun hasBackingArrayForTest(): Boolean = rate?.hasBackingArrayForTest() == true

        fun captureRaw(nowSec: Long): RawDnsDomain {
            val counter = rate
            if (counter == null) {
                val curSec = inlineSec
                val recent = if (curSec != Long.MIN_VALUE && curSec in (nowSec - (WINDOW_SECONDS - 1))..nowSec) {
                    inlineCount
                } else {
                    0
                }
                return RawDnsDomain(
                    domain = domain,
                    hits = hits,
                    failedHits = failedHits,
                    cachedHits = cachedHits,
                    lastHitMs = lastHitMs,
                    recentImmediate = recent,
                    deferredRate = null,
                )
            }
            val snap = counter.captureForSnapshot(nowSec)
            return RawDnsDomain(
                domain = domain,
                hits = hits,
                failedHits = failedHits,
                cachedHits = cachedHits,
                lastHitMs = lastHitMs,
                recentImmediate = snap.immediateSum,
                deferredRate = if (snap.deferredSparse != null || snap.deferredRing != null) snap else null,
            )
        }
    }

    /**
     * Compact, on-demand 60-second sliding counter:
     * - Empty / single-second: 0 backing arrays.
     * - 2..8 distinct seconds in 60s window: packed `IntArray` of 4 or 8 ints (`age<<26 | count`).
     * - 9..60 distinct seconds in 60s window: dense `IntArray(60)` counts + `IntArray(60)` relative
     *   second offsets from [ringBaseSec] (512 B total vs 752 B for `IntArray(60) + LongArray(60)`),
     *   spanning +/-68 years with zero epoch-rebase drift.
     * Distinguishes late out-of-order events (`60..300s` behind head -> ignored without overwriting
     * valid slots) from large system clock rollbacks (`> 300s` behind head -> re-anchored cleanly).
     * Automatically collapses back to 0 arrays after >= 60s idle or via [compact].
     */
    internal class SlidingMinuteCounter {
        private var headSec: Long = Long.MIN_VALUE
        private var headCount: Int = 0
        private var cachedSum: Int = 0
        private var sparseSize: Int = 0
        private var sparse: IntArray? = null
        private var ring: IntArray? = null
        private var ringSecOffsets: IntArray? = null
        private var ringBaseSec: Long = 0L

        fun isEmpty(): Boolean = headSec == Long.MIN_VALUE

        val hasAllocatedArray: Boolean
            get() = sparse != null || ring != null

        fun hasBackingArrayForTest(): Boolean = hasAllocatedArray

        internal fun singleSecOrMin(): Long = headSec
        internal fun singleCountOrZero(): Int = headCount

        fun isWindowEmpty(nowSec: Long): Boolean {
            val h = headSec
            if (h == Long.MIN_VALUE) return true
            if (nowSec >= h + WINDOW_SECONDS) return true
            if (nowSec < h - (WINDOW_SECONDS - 1)) return true
            return sum(nowSec) == 0
        }

        fun compact(nowSec: Long) {
            val h = headSec
            if (h != Long.MIN_VALUE && nowSec >= h + WINDOW_SECONDS) {
                clear()
            }
        }

        /** O(1) amortized increment when caller only reads [sum] later (e.g. during snapshot). */
        fun incrementOnly(nowSec: Long) {
            incrementInternal(nowSec)
        }

        /** Increments and returns the sliding 60-second total ending at [nowSec]. */
        fun increment(nowSec: Long): Int {
            incrementInternal(nowSec)
            return if (nowSec == headSec) cachedSum else sum(nowSec)
        }

        private fun incrementInternal(nowSec: Long) {
            val h = headSec
            if (h == Long.MIN_VALUE) {
                headSec = nowSec
                headCount = 1
                cachedSum = 1
                return
            }

            // Forward jump past full 60s window: collapse back to 0-array single-second mode.
            if (nowSec >= h + WINDOW_SECONDS) {
                clear()
                headSec = nowSec
                headCount = 1
                cachedSum = 1
                return
            }

            // Late event strictly older than the 60s window ending at h: ignore without touching slots.
            // System clock rollbacks are detected externally from clockMs() via resetAllWindows().
            if (h - nowSec >= WINDOW_SECONDS) {
                return
            }

            val r = ring
            val secs = ringSecOffsets
            if (r != null && secs != null) {
                incrementRing(r, secs, nowSec)
                return
            }

            val sp = sparse
            if (sp != null) {
                incrementSparse(sp, nowSec)
                return
            }

            // Single-second inline mode (nowSec is guaranteed within [h - 59, h + 59]).
            if (nowSec == h) {
                headCount++
                cachedSum++
                return
            }
            if (headCount >= SPARSE_COUNT_MASK) {
                promoteSingleToRing(h, headCount, nowSec)
                return
            }
            val arr = IntArray(SPARSE_INITIAL_CAP)
            if (nowSec > h) {
                val oldAge = (nowSec - h).toInt()
                arr[0] = (oldAge shl SPARSE_AGE_SHIFT) or headCount
                arr[1] = 1 // age = 0, count = 1
                headSec = nowSec
            } else {
                val newAge = (h - nowSec).toInt()
                arr[0] = headCount // age = 0, count = headCount
                arr[1] = (newAge shl SPARSE_AGE_SHIFT) or 1
            }
            sparse = arr
            sparseSize = 2
            headCount = 0
            cachedSum++
        }

        private fun incrementSparse(sp: IntArray, nowSec: Long) {
            val h = headSec
            if (nowSec > h) {
                val shiftInt = (nowSec - h).toInt()
                var writeIdx = 0
                var sumAcc = 0
                for (i in 0 until sparseSize) {
                    val entry = sp[i]
                    val newAge = (entry ushr SPARSE_AGE_SHIFT) + shiftInt
                    if (newAge < WINDOW_SECONDS) {
                        val cnt = entry and SPARSE_COUNT_MASK
                        sp[writeIdx++] = (newAge shl SPARSE_AGE_SHIFT) or cnt
                        sumAcc += cnt
                    }
                }
                headSec = nowSec
                if (writeIdx == 0) {
                    sparse = null
                    sparseSize = 0
                    headCount = 1
                    cachedSum = 1
                    return
                }
                if (writeIdx < sp.size) {
                    sp[writeIdx++] = 1
                    sparseSize = writeIdx
                    cachedSum = sumAcc + 1
                    return
                }
                if (writeIdx < SPARSE_MAX_ENTRIES) {
                    val grown = sp.copyOf(SPARSE_MAX_ENTRIES)
                    grown[writeIdx++] = 1
                    sparse = grown
                    sparseSize = writeIdx
                    cachedSum = sumAcc + 1
                    return
                }
                sparseSize = writeIdx
                cachedSum = sumAcc
                promoteSparseToRing(sp, writeIdx, nowSec)
                return
            }

            val targetAge = (h - nowSec).toInt()
            for (i in 0 until sparseSize) {
                val entry = sp[i]
                if ((entry ushr SPARSE_AGE_SHIFT) == targetAge) {
                    val cnt = entry and SPARSE_COUNT_MASK
                    if (cnt >= SPARSE_COUNT_MASK) {
                        promoteSparseToRing(sp, sparseSize, nowSec)
                        return
                    }
                    sp[i] = (targetAge shl SPARSE_AGE_SHIFT) or (cnt + 1)
                    cachedSum++
                    return
                }
            }
            if (sparseSize < sp.size) {
                sp[sparseSize++] = (targetAge shl SPARSE_AGE_SHIFT) or 1
                cachedSum++
                return
            }
            if (sparseSize < SPARSE_MAX_ENTRIES) {
                val grown = sp.copyOf(SPARSE_MAX_ENTRIES)
                grown[sparseSize++] = (targetAge shl SPARSE_AGE_SHIFT) or 1
                sparse = grown
                cachedSum++
                return
            }
            promoteSparseToRing(sp, sparseSize, nowSec)
        }

        private fun promoteSingleToRing(h: Long, hCount: Int, nowSec: Long) {
            val r = IntArray(WINDOW_SECONDS)
            val secs = IntArray(WINDOW_SECONDS) { EMPTY_RING_SEC_OFFSET }
            val slot = slotOf(h)
            r[slot] = hCount
            secs[slot] = 0
            ring = r
            ringSecOffsets = secs
            ringBaseSec = h
            headCount = 0
            cachedSum = hCount
            incrementRing(r, secs, nowSec)
        }

        private fun promoteSparseToRing(sp: IntArray, count: Int, nowSec: Long) {
            val h = headSec
            val r = IntArray(WINDOW_SECONDS)
            val secs = IntArray(WINDOW_SECONDS) { EMPTY_RING_SEC_OFFSET }
            var sumAcc = 0
            for (i in 0 until count) {
                val entry = sp[i]
                val sec = h - (entry ushr SPARSE_AGE_SHIFT)
                val cnt = entry and SPARSE_COUNT_MASK
                val slot = slotOf(sec)
                val rel = (sec - h).toInt()
                if (secs[slot] == rel) {
                    r[slot] += cnt
                } else {
                    secs[slot] = rel
                    r[slot] = cnt
                }
                sumAcc += cnt
            }
            sparse = null
            sparseSize = 0
            ring = r
            ringSecOffsets = secs
            ringBaseSec = h
            cachedSum = sumAcc
            incrementRing(r, secs, nowSec)
        }

        private fun reanchorRingBase(r: IntArray, secs: IntArray, newBase: Long) {
            val oldBase = ringBaseSec
            val cutoff = headSec - (WINDOW_SECONDS - 1)
            var recomputed = 0
            for (i in 0 until WINDOW_SECONDS) {
                val off = secs[i]
                if (off == EMPTY_RING_SEC_OFFSET) continue
                val sec = oldBase + off.toLong()
                if (sec in cutoff..headSec) {
                    secs[i] = (sec - newBase).toInt()
                    recomputed += r[i]
                } else {
                    secs[i] = EMPTY_RING_SEC_OFFSET
                    r[i] = 0
                }
            }
            ringBaseSec = newBase
            cachedSum = recomputed
        }

        private fun incrementRing(r: IntArray, secs: IntArray, nowSec: Long) {
            val h = headSec
            // Guard against Int overflow only after ~68 years of uninterrupted per-minute traffic.
            val relLong = nowSec - ringBaseSec
            if (relLong <= Int.MIN_VALUE.toLong() + 1L || relLong >= Int.MAX_VALUE.toLong()) {
                reanchorRingBase(r, secs, h)
            }
            val rel = (nowSec - ringBaseSec).toInt()
            val slot = slotOf(nowSec)

            if (nowSec == h) {
                if (secs[slot] == rel) {
                    r[slot]++
                } else {
                    secs[slot] = rel
                    r[slot] = 1
                }
                cachedSum++
                return
            }
            if (nowSec > h) {
                val expireStart = h - (WINDOW_SECONDS - 1)
                val expireEnd = nowSec - WINDOW_SECONDS
                var s = expireStart
                while (s <= expireEnd) {
                    val oldSlot = slotOf(s)
                    val expectedRel = (s - ringBaseSec).toInt()
                    if (secs[oldSlot] == expectedRel) {
                        cachedSum -= r[oldSlot]
                    }
                    s++
                }
                if (secs[slot] == rel) {
                    r[slot]++
                } else {
                    secs[slot] = rel
                    r[slot] = 1
                }
                headSec = nowSec
                cachedSum++
                return
            }
            // In-window out-of-order (nowSec in [h - 59, h - 1]): each second in window owns a unique slot.
            if (secs[slot] == rel) {
                r[slot]++
            } else {
                secs[slot] = rel
                r[slot] = 1
            }
            cachedSum++
        }

        private fun sumRing(r: IntArray, secs: IntArray, nowSec: Long): Int {
            val cutoff = nowSec - (WINDOW_SECONDS - 1)
            var total = 0
            for (i in 0 until WINDOW_SECONDS) {
                val off = secs[i]
                if (off == EMPTY_RING_SEC_OFFSET) continue
                val sec = ringBaseSec + off.toLong()
                if (sec in cutoff..nowSec) total += r[i]
            }
            return total
        }

        fun sum(nowSec: Long): Int {
            val h = headSec
            if (h == Long.MIN_VALUE) return 0
            if (nowSec == h) return cachedSum
            if (nowSec >= h + WINDOW_SECONDS) return 0
            val r = ring
            val secs = ringSecOffsets
            if (r != null && secs != null) {
                return sumRing(r, secs, nowSec)
            }
            val cutoff = nowSec - (WINDOW_SECONDS - 1)
            val sp = sparse
            if (sp != null) {
                var total = 0
                for (i in 0 until sparseSize) {
                    val entry = sp[i]
                    val sec = h - (entry ushr SPARSE_AGE_SHIFT)
                    if (sec in cutoff..nowSec) total += (entry and SPARSE_COUNT_MASK)
                }
                return total
            }
            return if (h in cutoff..nowSec) headCount else 0
        }

        /**
         * O(1) lock-side capture: returns immediate sum if empty/expired/single-second/current-second,
         * otherwise copies only the compact backing array so summation runs outside the lock.
         */
        fun captureForSnapshot(nowSec: Long): RateSnapshot {
            val h = headSec
            if (h == Long.MIN_VALUE || nowSec >= h + WINDOW_SECONDS) {
                return ZERO_RATE_SNAPSHOT
            }
            if (nowSec == h) {
                return RateSnapshot(
                    immediateSum = cachedSum,
                    headSec = h,
                    deferredSparse = null,
                    deferredRing = null,
                    deferredRingSecOffsets = null,
                    deferredRingBaseSec = 0L,
                )
            }
            val r = ring
            val secs = ringSecOffsets
            if (r != null && secs != null) {
                return RateSnapshot(
                    immediateSum = cachedSum,
                    headSec = h,
                    deferredSparse = null,
                    deferredRing = r.copyOf(),
                    deferredRingSecOffsets = secs.copyOf(),
                    deferredRingBaseSec = ringBaseSec,
                )
            }
            val sp = sparse
            if (sp != null) {
                return RateSnapshot(
                    immediateSum = cachedSum,
                    headSec = h,
                    deferredSparse = sp.copyOf(sparseSize),
                    deferredRing = null,
                    deferredRingSecOffsets = null,
                    deferredRingBaseSec = 0L,
                )
            }
            val cutoff = nowSec - (WINDOW_SECONDS - 1)
            val immediate = if (h in cutoff..nowSec) headCount else 0
            return RateSnapshot(
                immediateSum = immediate,
                headSec = h,
                deferredSparse = null,
                deferredRing = null,
                deferredRingSecOffsets = null,
                deferredRingBaseSec = 0L,
            )
        }

        fun clear() {
            headSec = Long.MIN_VALUE
            headCount = 0
            cachedSum = 0
            sparseSize = 0
            sparse = null
            ring = null
            ringSecOffsets = null
            ringBaseSec = 0L
        }

        companion object {
            private val ZERO_RATE_SNAPSHOT = RateSnapshot(0, Long.MIN_VALUE, null, null, null, 0L)

            fun fromSingle(sec: Long, count: Int): SlidingMinuteCounter = SlidingMinuteCounter().apply {
                headSec = sec
                headCount = count
                cachedSum = count
            }
        }
    }

    companion object {
        private val POLICY_HIT_COMPARATOR = Comparator<PolicyHitItem> { a, b ->
            val cmpHits = b.hits.compareTo(a.hits)
            if (cmpHits != 0) return@Comparator cmpHits
            val cmpRecent = b.recentMinuteHits.compareTo(a.recentMinuteHits)
            if (cmpRecent != 0) return@Comparator cmpRecent
            a.name.compareTo(b.name)
        }

        private val STORM_ALERT_COMPARATOR = Comparator<StormAlert> { a, b ->
            val cmpRecent = b.recentMinuteHits.compareTo(a.recentMinuteHits)
            if (cmpRecent != 0) return@Comparator cmpRecent
            b.peakPerMinute.compareTo(a.peakPerMinute)
        }

        private fun slotOf(sec: Long): Int =
            ((sec % WINDOW_SECONDS) + WINDOW_SECONDS).toInt() % WINDOW_SECONDS

        internal fun materializeSnapshot(
            raw: RawSnapshot,
            activeRecords: Collection<RequestRecord>,
        ): PolicyStatsSnapshot {
            val nowSec = raw.nowSec
            val includeDetails = raw.includeDetails

            val activeExitCount = HashMap<String, Int>()
            val activeExitUp = HashMap<String, Long>()
            val activeExitDown = HashMap<String, Long>()
            val activeGroupCount = HashMap<String, Int>()
            val activeGroupUp = HashMap<String, Long>()
            val activeGroupDown = HashMap<String, Long>()

            for (rec in activeRecords) {
                val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
                val up = rec.upload.coerceAtLeast(0L)
                val down = rec.download.coerceAtLeast(0L)
                activeExitCount[exitName] = (activeExitCount[exitName] ?: 0) + 1
                activeExitUp[exitName] = (activeExitUp[exitName] ?: 0L) + up
                activeExitDown[exitName] = (activeExitDown[exitName] ?: 0L) + down

                forEachDistinctGroup(rec.chains) { g ->
                    activeGroupCount[g] = (activeGroupCount[g] ?: 0) + 1
                    activeGroupUp[g] = (activeGroupUp[g] ?: 0L) + up
                    activeGroupDown[g] = (activeGroupDown[g] ?: 0L) + down
                }
            }

            val rawExitsByName = if (!includeDetails) {
                HashMap<String, RawPolicyBucket>(raw.exits.size).apply {
                    for (b in raw.exits) put(b.name, b)
                }
            } else {
                null
            }

            val exits = ArrayList<PolicyHitItem>(raw.exits.size)
            for (b in raw.exits) {
                exits.add(
                    materializePolicyItem(
                        raw = b,
                        nowSec = nowSec,
                        activeCount = activeExitCount[b.name] ?: 0,
                        activeUp = activeExitUp[b.name] ?: 0L,
                        activeDown = activeExitDown[b.name] ?: 0L,
                        includeDetails = includeDetails,
                    ),
                )
            }
            exits.sortWith(POLICY_HIT_COMPARATOR)

            val groups = ArrayList<PolicyHitItem>(raw.groups.size)
            for (b in raw.groups) {
                groups.add(
                    materializePolicyItem(
                        raw = b,
                        nowSec = nowSec,
                        activeCount = activeGroupCount[b.name] ?: 0,
                        activeUp = activeGroupUp[b.name] ?: 0L,
                        activeDown = activeGroupDown[b.name] ?: 0L,
                        includeDetails = includeDetails,
                    ),
                )
            }
            groups.sortWith(POLICY_HIT_COMPARATOR)

            val hotRejectTargets = if (includeDetails) {
                selectTopRawTargets(raw.rejectHosts, TOP_REJECT_TARGETS, nowSec)
            } else {
                emptyList()
            }

            val hotRejectApps = if (includeDetails) {
                selectTopRawTargets(raw.rejectApps, TOP_REJECT_APPS, nowSec)
            } else {
                emptyList()
            }

            val storms = buildList {
                for (item in exits) {
                    if (item.category != PolicyCategory.REJECT) continue
                    val severity = when {
                        item.recentMinuteHits >= STORM_HIGH_PER_MIN -> "high"
                        item.recentMinuteHits >= STORM_MEDIUM_PER_MIN -> "medium"
                        item.peakPerMinute >= STORM_PEAK_PER_MIN -> "peak"
                        else -> null
                    } ?: continue
                    val topHost = if (includeDetails) {
                        item.topHosts.firstOrNull()
                    } else {
                        rawExitsByName?.get(item.name)?.let { maxRawTargetSummary(it.hosts, nowSec) }
                    }
                    val topApp = if (includeDetails) {
                        item.topApps.firstOrNull()
                    } else {
                        rawExitsByName?.get(item.name)?.let { maxRawTargetSummary(it.apps, nowSec) }
                    }
                    add(
                        StormAlert(
                            policy = item.name,
                            recentMinuteHits = item.recentMinuteHits,
                            peakPerMinute = item.peakPerMinute,
                            topHost = topHost?.key,
                            topHostRecentHits = topHost?.recentMinuteHits ?: 0,
                            topApp = topApp?.key,
                            topAppUid = topApp?.uid,
                            topAppRecentHits = topApp?.recentMinuteHits ?: 0,
                            severity = severity,
                        ),
                    )
                }
            }.sortedWith(STORM_ALERT_COMPARATOR)

            val hotDnsDomains = if (includeDetails) {
                selectTopRawDnsDomains(raw.dnsDomains, TOP_DNS_DOMAINS, nowSec)
            } else {
                emptyList()
            }

            return PolicyStatsSnapshot(
                sinceMs = raw.sinceMs,
                totalHits = raw.totalHits,
                rejectHits = raw.rejectHits,
                rejectRecentMinute = raw.rejectRate.sum(nowSec),
                rejectPeakPerMinute = raw.rejectPeakPerMinute,
                directHits = raw.directHits,
                proxyHits = raw.proxyHits,
                exitPolicies = exits,
                groupPolicies = groups,
                hotRejectTargets = hotRejectTargets,
                hotRejectApps = hotRejectApps,
                storms = storms,
                dnsTotalHits = raw.dnsTotalHits,
                dnsRecentMinute = raw.dnsRate.sum(nowSec),
                dnsPeakPerMinute = raw.dnsPeakPerMinute,
                dnsFailedHits = raw.dnsFailedHits,
                hotDnsDomains = hotDnsDomains,
            )
        }

        private fun materializePolicyItem(
            raw: RawPolicyBucket,
            nowSec: Long,
            activeCount: Int,
            activeUp: Long,
            activeDown: Long,
            includeDetails: Boolean,
        ): PolicyHitItem {
            val recent = raw.rate.sum(nowSec)
            val effectivePeak = maxOf(raw.peakPerMinute, recent)
            val topHosts = if (includeDetails) {
                selectTopRawTargets(raw.hosts, TOP_PER_POLICY, nowSec)
            } else {
                emptyList()
            }
            val topApps = if (includeDetails) {
                selectTopRawTargets(raw.apps, TOP_PER_POLICY, nowSec)
            } else {
                emptyList()
            }
            return PolicyHitItem(
                name = raw.name,
                category = raw.category,
                isGroup = raw.isGroup,
                hits = raw.hits,
                recentMinuteHits = recent,
                peakPerMinute = effectivePeak,
                activeCount = activeCount,
                uploadBytes = raw.closedUp + activeUp,
                downloadBytes = raw.closedDown + activeDown,
                peakUploadBps = raw.peakUploadBps,
                peakDownloadBps = raw.peakDownloadBps,
                lastHitMs = raw.lastHitMs,
                topHosts = topHosts,
                topApps = topApps,
            )
        }

        /**
         * Selects the top [limit] [RawTarget]s ordered by descending `(recentMinuteHits, hits)`
         * before allocating [HitTargetItem] DTOs.
         */
        private fun selectTopRawTargets(
            targets: List<RawTarget>,
            limit: Int,
            nowSec: Long,
        ): List<HitTargetItem> {
            if (targets.isEmpty() || limit <= 0) return emptyList()
            val cap = minOf(limit, targets.size)
            val topTargets = arrayOfNulls<RawTarget>(cap)
            val topRecent = IntArray(cap)
            val topHits = LongArray(cap)
            var size = 0

            for (i in 0 until targets.size) {
                val tb = targets[i]
                val recent = tb.recentAt(nowSec)
                val hits = tb.hits
                if (size == cap) {
                    val last = cap - 1
                    if (recent < topRecent[last] || (recent == topRecent[last] && hits <= topHits[last])) {
                        continue
                    }
                }
                var pos = if (size < cap) size++ else cap - 1
                while (pos > 0) {
                    val prev = pos - 1
                    if (recent < topRecent[prev] || (recent == topRecent[prev] && hits <= topHits[prev])) {
                        break
                    }
                    topTargets[pos] = topTargets[prev]
                    topRecent[pos] = topRecent[prev]
                    topHits[pos] = topHits[prev]
                    pos = prev
                }
                topTargets[pos] = tb
                topRecent[pos] = recent
                topHits[pos] = hits
            }

            val result = ArrayList<HitTargetItem>(size)
            for (i in 0 until size) {
                result.add(topTargets[i]!!.toModelWithRecent(topRecent[i]))
            }
            return result
        }

        private fun selectTopRawDnsDomains(
            domains: List<RawDnsDomain>,
            limit: Int,
            nowSec: Long,
        ): List<DnsStormTarget> {
            if (domains.isEmpty() || limit <= 0) return emptyList()
            val cap = minOf(limit, domains.size)
            val topDomains = arrayOfNulls<RawDnsDomain>(cap)
            val topRecent = IntArray(cap)
            val topHits = LongArray(cap)
            var size = 0

            for (i in 0 until domains.size) {
                val db = domains[i]
                val recent = db.recentAt(nowSec)
                val hits = db.hits
                if (size == cap) {
                    val last = cap - 1
                    if (recent < topRecent[last] || (recent == topRecent[last] && hits <= topHits[last])) {
                        continue
                    }
                }
                var pos = if (size < cap) size++ else cap - 1
                while (pos > 0) {
                    val prev = pos - 1
                    if (recent < topRecent[prev] || (recent == topRecent[prev] && hits <= topHits[prev])) {
                        break
                    }
                    topDomains[pos] = topDomains[prev]
                    topRecent[pos] = topRecent[prev]
                    topHits[pos] = topHits[prev]
                    pos = prev
                }
                topDomains[pos] = db
                topRecent[pos] = recent
                topHits[pos] = hits
            }

            val result = ArrayList<DnsStormTarget>(size)
            for (i in 0 until size) {
                result.add(topDomains[i]!!.toModelWithRecent(topRecent[i]))
            }
            return result
        }

        private fun maxRawTargetSummary(targets: List<RawTarget>, nowSec: Long): HitTargetItem? {
            var best: RawTarget? = null
            var bestRecent = -1
            var bestHits = -1L
            for (i in 0 until targets.size) {
                val tb = targets[i]
                val recent = tb.recentAt(nowSec)
                if (best == null || recent > bestRecent || (recent == bestRecent && tb.hits > bestHits)) {
                    best = tb
                    bestRecent = recent
                    bestHits = tb.hits
                }
            }
            return best?.toModelWithRecent(bestRecent)
        }

        private fun compactPolicyMap(map: LinkedHashMap<String, PolicyBucket>, nowSec: Long) {
            val it = map.values.iterator()
            while (it.hasNext()) {
                val bucket = it.next()
                bucket.compact(nowSec)
                if (!bucket.hasCumulativeData() && bucket.isWindowEmpty(nowSec)) {
                    it.remove()
                }
            }
        }

        private fun compactTargetMap(map: LinkedHashMap<String, TargetBucket>, nowSec: Long) {
            val it = map.values.iterator()
            while (it.hasNext()) {
                val tb = it.next()
                tb.compact(nowSec)
                if (tb.hits == 0L && tb.isWindowEmpty(nowSec)) {
                    it.remove()
                }
            }
        }

        private fun compactDnsMap(map: LinkedHashMap<String, DnsDomainBucket>, nowSec: Long) {
            val it = map.values.iterator()
            while (it.hasNext()) {
                val db = it.next()
                db.compact(nowSec)
                if (db.hits == 0L && db.isWindowEmpty(nowSec)) {
                    it.remove()
                }
            }
        }

        private inline fun forEachDistinctGroup(chains: List<String>, action: (String) -> Unit) {
            val size = chains.size
            if (size <= 1) return
            if (size == 2) {
                val g = chains[1].trim()
                if (g.isNotEmpty()) action(g)
                return
            }
            if (size == 3) {
                val g1 = chains[1].trim()
                if (g1.isNotEmpty()) action(g1)
                val g2 = chains[2].trim()
                if (g2.isNotEmpty() && g2 != g1) action(g2)
                return
            }
            val seen = HashSet<String>(size)
            for (i in 1 until size) {
                val g = chains[i].trim()
                if (g.isNotEmpty() && seen.add(g)) action(g)
            }
        }

        internal fun classifyPolicy(name: String): PolicyCategory = when {
            name.startsWith("REJECT", ignoreCase = true) -> PolicyCategory.REJECT
            name.equals("DIRECT", ignoreCase = true) -> PolicyCategory.DIRECT
            else -> PolicyCategory.PROXY
        }

        private fun pruneTargetsIfNeeded(map: LinkedHashMap<String, TargetBucket>, cap: Int) {
            if (map.size <= cap * 2) return
            val keep = map.values
                .sortedWith(compareByDescending<TargetBucket> { it.hits }.thenByDescending { it.lastHitMs })
                .take(cap)
            map.clear()
            for (item in keep) map[item.key] = item
        }

        private fun pruneDnsDomainsIfNeeded(map: LinkedHashMap<String, DnsDomainBucket>, cap: Int) {
            if (map.size <= cap * 2) return
            val keep = map.values
                .sortedWith(compareByDescending<DnsDomainBucket> { it.hits }.thenByDescending { it.lastHitMs })
                .take(cap)
            map.clear()
            for (item in keep) map[item.domain] = item
        }
    }
}
