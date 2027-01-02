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
private const val MAX_SEEN_IDS = 8_192
private const val MAX_HOSTS_PER_POLICY = 256
private const val MAX_APPS_PER_POLICY = 128
private const val MAX_DNS_DOMAINS = 256
private const val PRUNE_SLACK = 64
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
 * Fed directly from `connection.watch` inside [ObservabilityStore] (so counts remain accurate even
 * when the UI is in background or the recent-request ring buffer evicts older rows).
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

    // Dedup guard for snapshot resyncs and duplicate `opened` deltas.
    private val seenIds = LinkedHashSet<Long>()
    private var maxSeenId: Long = 0L

    // Scratch set reused by write-locked mutators (`recordOpened`, `recordTrafficDelta`, `recordClosed`).
    private val scratchSeenGroups = HashSet<String>(8)

    private val exitBuckets = LinkedHashMap<String, PolicyBucket>()
    private val groupBuckets = LinkedHashMap<String, PolicyBucket>()
    private val rejectHostBuckets = LinkedHashMap<String, TargetBucket>()
    private val rejectAppBuckets = LinkedHashMap<String, TargetBucket>()
    private val dnsDomainBuckets = LinkedHashMap<String, DnsDomainBucket>()

    fun recordOpened(rec: RequestRecord) {
        if (!markSeen(rec.id)) return
        val nowMs = rec.beganMs.takeIf { it > 0L } ?: clockMs()
        val nowSec = nowMs / 1000L

        val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
        val category = classifyPolicy(exitName)
        totalHits++
        when (category) {
            PolicyCategory.REJECT -> {
                rejectHits++
                val recent = rejectRate.increment(nowSec)
                if (recent > rejectPeakPerMinute) rejectPeakPerMinute = recent
            }
            PolicyCategory.DIRECT -> directHits++
            PolicyCategory.PROXY -> proxyHits++
        }

        val hostKey = rec.displayHost.takeIf { it.isNotBlank() && it != "unknown" }
        val appKey = rec.process?.takeIf { it.isNotBlank() } ?: rec.uid?.let { "uid:$it" }

        val exitBucket = exitBuckets.getOrPut(exitName) { PolicyBucket(exitName, category, isGroup = false) }
        exitBucket.recordHit(nowMs, nowSec, hostKey, appKey, rec.uid)

        // Concord chains are leaf-first: chains[0] is exit node, chains[1..] are policy groups.
        forEachUniqueGroupWrite(rec.chains) { groupName ->
            val groupCategory = classifyPolicy(groupName)
            val bucket = groupBuckets.getOrPut(groupName) {
                PolicyBucket(groupName, groupCategory, isGroup = true)
            }
            bucket.recordHit(nowMs, nowSec, hostKey, appKey, rec.uid)
        }

        if (category == PolicyCategory.REJECT) {
            if (hostKey != null) {
                val tb = rejectHostBuckets.getOrPut(hostKey) { TargetBucket(hostKey, uid = null, policy = exitName) }
                tb.policy = exitName
                tb.recordHit(nowMs, nowSec)
                pruneTargetsIfNeeded(rejectHostBuckets, MAX_HOSTS_PER_POLICY)
            }
            if (appKey != null) {
                val tb = rejectAppBuckets.getOrPut(appKey) { TargetBucket(appKey, uid = rec.uid, policy = exitName) }
                tb.policy = exitName
                if (tb.uid == null && rec.uid != null) tb.uid = rec.uid
                tb.recordHit(nowMs, nowSec)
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
        val rawSec = nowMs / 1000L
        val prevSec = if (prevSampleMs > 0L) prevSampleMs / 1000L else Long.MIN_VALUE
        // Avoid double-bucketing when a 1s periodic tick jitters slightly under 1000 ms within the same wall-clock second.
        val bucketSec = if (elapsedMs >= 500L && rawSec == prevSec) rawSec + 1L else rawSec
        val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
        val exitCategory = classifyPolicy(exitName)
        val exitBucket = exitBuckets.getOrPut(exitName) { PolicyBucket(exitName, exitCategory, isGroup = false) }
        exitBucket.recordTrafficDelta(bucketSec, up, down, elapsedMs)

        forEachUniqueGroupWrite(rec.chains) { groupName ->
            val groupCategory = classifyPolicy(groupName)
            val bucket = groupBuckets.getOrPut(groupName) {
                PolicyBucket(groupName, groupCategory, isGroup = true)
            }
            bucket.recordTrafficDelta(bucketSec, up, down, elapsedMs)
        }
    }

    fun recordClosed(rec: RequestRecord) {
        // Ensure a connection that appeared only on close (shouldn't happen normally) is still counted.
        if (rec.id !in seenIds && rec.id > maxSeenId) {
            recordOpened(rec)
        }
        val up = rec.upload.coerceAtLeast(0L)
        val down = rec.download.coerceAtLeast(0L)
        if (up == 0L && down == 0L) return

        val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
        exitBuckets[exitName]?.addClosedBytes(up, down)

        forEachUniqueGroupWrite(rec.chains) { groupName ->
            groupBuckets[groupName]?.addClosedBytes(up, down)
        }
    }

    fun recordDns(rec: DnsRecord) {
        val domain = rec.domain.trim().trimEnd('.')
        if (domain.isEmpty()) return
        val nowMs = rec.timeMs.takeIf { it > 0L } ?: clockMs()
        val nowSec = nowMs / 1000L

        dnsTotalHits++
        if (rec.isFailed) dnsFailedHits++
        val recent = dnsRate.increment(nowSec)
        if (recent > dnsPeakPerMinute) dnsPeakPerMinute = recent

        val bucket = dnsDomainBuckets.getOrPut(domain) { DnsDomainBucket(domain) }
        bucket.recordHit(nowMs, nowSec, failed = rec.isFailed, cached = rec.cached)
        pruneDnsDomainsIfNeeded(dnsDomainBuckets, MAX_DNS_DOMAINS)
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
        exitBuckets.clear()
        groupBuckets.clear()
        rejectHostBuckets.clear()
        rejectAppBuckets.clear()
        dnsDomainBuckets.clear()
        // Keep `seenIds` / `maxSeenId` intact so already-open active connections are not double-counted
        // on the next snapshot resync, while every newly opened connection after reset counts from 0.
    }

    /** Count of [SlidingMinuteCounter] instances that have materialized a 60-slot ring array. */
    internal fun allocatedSlidingArraysCount(): Int {
        var count = 0
        if (rejectRate.hasAllocatedArray) count++
        if (dnsRate.hasAllocatedArray) count++
        for (b in exitBuckets.values) {
            if (b.rate.hasAllocatedArray) count++
            for (h in b.hosts.values) if (h.rate.hasAllocatedArray) count++
            for (a in b.apps.values) if (a.rate.hasAllocatedArray) count++
        }
        for (b in groupBuckets.values) {
            if (b.rate.hasAllocatedArray) count++
            for (h in b.hosts.values) if (h.rate.hasAllocatedArray) count++
            for (a in b.apps.values) if (a.rate.hasAllocatedArray) count++
        }
        for (h in rejectHostBuckets.values) if (h.rate.hasAllocatedArray) count++
        for (a in rejectAppBuckets.values) if (a.rate.hasAllocatedArray) count++
        for (d in dnsDomainBuckets.values) if (d.rate.hasAllocatedArray) count++
        return count
    }

    /** Total number of [SlidingMinuteCounter] instances currently live across all buckets. */
    internal fun totalSlidingCountersCount(): Int {
        var count = 2 + exitBuckets.size + groupBuckets.size +
            rejectHostBuckets.size + rejectAppBuckets.size + dnsDomainBuckets.size
        for (b in exitBuckets.values) count += b.hosts.size + b.apps.size
        for (b in groupBuckets.values) count += b.hosts.size + b.apps.size
        return count
    }

    fun snapshot(
        activeRecords: Collection<RequestRecord>,
        includeDetails: Boolean = true,
    ): PolicyStatsSnapshot {
        val nowSec = clockMs() / 1000L

        val activeExitCount = HashMap<String, Int>()
        val activeExitUp = HashMap<String, Long>()
        val activeExitDown = HashMap<String, Long>()
        val activeGroupCount = HashMap<String, Int>()
        val activeGroupUp = HashMap<String, Long>()
        val activeGroupDown = HashMap<String, Long>()

        var seenGroups: HashSet<String>? = null
        for (rec in activeRecords) {
            val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
            val up = rec.upload.coerceAtLeast(0L)
            val down = rec.download.coerceAtLeast(0L)
            activeExitCount[exitName] = (activeExitCount[exitName] ?: 0) + 1
            activeExitUp[exitName] = (activeExitUp[exitName] ?: 0L) + up
            activeExitDown[exitName] = (activeExitDown[exitName] ?: 0L) + down

            val chains = rec.chains
            val chainSize = chains.size
            if (chainSize == 2) {
                val g = chains[1].trim()
                if (g.isNotEmpty()) {
                    activeGroupCount[g] = (activeGroupCount[g] ?: 0) + 1
                    activeGroupUp[g] = (activeGroupUp[g] ?: 0L) + up
                    activeGroupDown[g] = (activeGroupDown[g] ?: 0L) + down
                }
            } else if (chainSize > 2) {
                val set = seenGroups ?: HashSet<String>(4).also { seenGroups = it }
                set.clear()
                for (i in 1 until chainSize) {
                    val g = chains[i].trim()
                    if (g.isEmpty() || !set.add(g)) continue
                    activeGroupCount[g] = (activeGroupCount[g] ?: 0) + 1
                    activeGroupUp[g] = (activeGroupUp[g] ?: 0L) + up
                    activeGroupDown[g] = (activeGroupDown[g] ?: 0L) + down
                }
            }
        }

        val exits = ArrayList<PolicyHitItem>(exitBuckets.size)
        for (b in exitBuckets.values) {
            exits.add(
                b.toModel(
                    nowSec = nowSec,
                    activeCount = activeExitCount[b.name] ?: 0,
                    activeUp = activeExitUp[b.name] ?: 0L,
                    activeDown = activeExitDown[b.name] ?: 0L,
                    includeDetails = includeDetails,
                ),
            )
        }
        exits.sortWith(POLICY_HIT_COMPARATOR)

        val groups = ArrayList<PolicyHitItem>(groupBuckets.size)
        for (b in groupBuckets.values) {
            groups.add(
                b.toModel(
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
            selectTopTargets(rejectHostBuckets.values, TOP_REJECT_TARGETS, nowSec)
        } else {
            emptyList()
        }

        val hotRejectApps = if (includeDetails) {
            selectTopTargets(rejectAppBuckets.values, TOP_REJECT_APPS, nowSec)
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
                    exitBuckets[item.name]?.topHostSummary(nowSec)
                }
                val topApp = if (includeDetails) {
                    item.topApps.firstOrNull()
                } else {
                    exitBuckets[item.name]?.topAppSummary(nowSec)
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
            selectTopDnsDomains(dnsDomainBuckets.values, TOP_DNS_DOMAINS, nowSec)
        } else {
            emptyList()
        }

        return PolicyStatsSnapshot(
            sinceMs = sinceMs,
            totalHits = totalHits,
            rejectHits = rejectHits,
            rejectRecentMinute = rejectRate.sum(nowSec),
            rejectPeakPerMinute = rejectPeakPerMinute,
            directHits = directHits,
            proxyHits = proxyHits,
            exitPolicies = exits,
            groupPolicies = groups,
            hotRejectTargets = hotRejectTargets,
            hotRejectApps = hotRejectApps,
            storms = storms,
            dnsTotalHits = dnsTotalHits,
            dnsRecentMinute = dnsRate.sum(nowSec),
            dnsPeakPerMinute = dnsPeakPerMinute,
            dnsFailedHits = dnsFailedHits,
            hotDnsDomains = hotDnsDomains,
        )
    }

    private inline fun forEachUniqueGroupWrite(chains: List<String>, action: (String) -> Unit) {
        val size = chains.size
        if (size <= 1) return
        if (size == 2) {
            val g = chains[1].trim()
            if (g.isNotEmpty()) action(g)
            return
        }
        scratchSeenGroups.clear()
        for (i in 1 until size) {
            val g = chains[i].trim()
            if (g.isEmpty() || !scratchSeenGroups.add(g)) continue
            action(g)
        }
    }

    private fun markSeen(id: Long): Boolean {
        if (id in seenIds) return false
        // If `id` is far below the high-water mark and already evicted from `seenIds`, ignore duplicate resyncs.
        if (seenIds.size >= MAX_SEEN_IDS && id < maxSeenId - MAX_SEEN_IDS) return false
        seenIds.add(id)
        if (id > maxSeenId) maxSeenId = id
        if (seenIds.size > MAX_SEEN_IDS) {
            val it = seenIds.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
        return true
    }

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

        fun recordTrafficDelta(nowSec: Long, deltaUp: Long, deltaDown: Long, elapsedMs: Long) {
            // Normal 1-second Concord traffic ticks accumulate in the current 1s bucket so concurrent
            // connections on the same node sum cleanly. If a delta spans multiple seconds (e.g. first
            // counter update after a quiet gap or a late close), amortize it to bytes/sec so it cannot
            // produce a synthetic 1-second spike.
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

        fun recordHit(nowMs: Long, nowSec: Long, hostKey: String?, appKey: String?, uid: Int?) {
            hits++
            if (nowMs > lastHitMs) lastHitMs = nowMs
            val recent = rate.increment(nowSec)
            if (recent > peakPerMinute) peakPerMinute = recent

            if (hostKey != null) {
                val tb = hosts.getOrPut(hostKey) { TargetBucket(hostKey, uid = null, policy = name) }
                tb.recordHit(nowMs, nowSec)
                pruneTargetsIfNeeded(hosts, MAX_HOSTS_PER_POLICY)
            }
            if (appKey != null) {
                val tb = apps.getOrPut(appKey) { TargetBucket(appKey, uid = uid, policy = name) }
                if (tb.uid == null && uid != null) tb.uid = uid
                tb.recordHit(nowMs, nowSec)
                pruneTargetsIfNeeded(apps, MAX_APPS_PER_POLICY)
            }
        }

        fun addClosedBytes(up: Long, down: Long) {
            closedUp += up
            closedDown += down
        }

        fun topHostSummary(nowSec: Long): HitTargetItem? =
            maxTargetSummary(hosts.values, nowSec)

        fun topAppSummary(nowSec: Long): HitTargetItem? =
            maxTargetSummary(apps.values, nowSec)

        private fun maxTargetSummary(targets: Collection<TargetBucket>, nowSec: Long): HitTargetItem? {
            var best: TargetBucket? = null
            var bestRecent = -1
            var bestHits = -1L
            for (tb in targets) {
                val recent = tb.rate.sum(nowSec)
                if (best == null || recent > bestRecent || (recent == bestRecent && tb.hits > bestHits)) {
                    best = tb
                    bestRecent = recent
                    bestHits = tb.hits
                }
            }
            return best?.toModelWithRecent(bestRecent)
        }

        fun toModel(
            nowSec: Long,
            activeCount: Int,
            activeUp: Long,
            activeDown: Long,
            includeDetails: Boolean,
        ): PolicyHitItem {
            val recent = rate.sum(nowSec)
            val effectivePeak = maxOf(peakPerMinute, recent)
            val topHosts = if (includeDetails) {
                selectTopTargets(hosts.values, TOP_PER_POLICY, nowSec)
            } else {
                emptyList()
            }
            val topApps = if (includeDetails) {
                selectTopTargets(apps.values, TOP_PER_POLICY, nowSec)
            } else {
                emptyList()
            }
            return PolicyHitItem(
                name = name,
                category = category,
                isGroup = isGroup,
                hits = hits,
                recentMinuteHits = recent,
                peakPerMinute = effectivePeak,
                activeCount = activeCount,
                uploadBytes = closedUp + activeUp,
                downloadBytes = closedDown + activeDown,
                peakUploadBps = peakUploadBps,
                peakDownloadBps = peakDownloadBps,
                lastHitMs = lastHitMs,
                topHosts = topHosts,
                topApps = topApps,
            )
        }
    }

    private class TargetBucket(
        val key: String,
        var uid: Int?,
        var policy: String,
    ) {
        var hits: Long = 0L
        var lastHitMs: Long = 0L
        val rate = SlidingMinuteCounter()

        fun recordHit(nowMs: Long, nowSec: Long) {
            hits++
            if (nowMs > lastHitMs) lastHitMs = nowMs
            rate.incrementOnly(nowSec)
        }

        fun toModelWithRecent(recentMinuteHits: Int): HitTargetItem = HitTargetItem(
            key = key,
            uid = uid,
            policy = policy,
            hits = hits,
            recentMinuteHits = recentMinuteHits,
            lastHitMs = lastHitMs,
        )
    }

    private class DnsDomainBucket(
        val domain: String,
    ) {
        var hits: Long = 0L
        var failedHits: Long = 0L
        var cachedHits: Long = 0L
        var lastHitMs: Long = 0L
        val rate = SlidingMinuteCounter()

        fun recordHit(nowMs: Long, nowSec: Long, failed: Boolean, cached: Boolean) {
            hits++
            if (failed) failedHits++
            if (cached) cachedHits++
            if (nowMs > lastHitMs) lastHitMs = nowMs
            rate.incrementOnly(nowSec)
        }

        fun toModelWithRecent(recentMinuteHits: Int): DnsStormTarget = DnsStormTarget(
            domain = domain,
            hits = hits,
            recentMinuteHits = recentMinuteHits,
            failedHits = failedHits,
            cachedHits = cachedHits,
            lastHitMs = lastHitMs,
        )
    }

    /**
     * Compact O(1)-amortized 60-second sliding counter.
     *
     * Lazily allocates its `IntArray(60)` ring only once hits span at least two distinct seconds
     * inside the 60-second window, keeping cold single-second buckets at ~32 B instead of ~752 B.
     * [sum] is strictly read-only so concurrent `rwLock.read` snapshotters never race.
     */
    internal class SlidingMinuteCounter {
        private var lastSec: Long = Long.MIN_VALUE
        private var windowSum: Int = 0
        private var counts: IntArray? = null

        val hasAllocatedArray: Boolean
            get() = counts != null

        fun increment(nowSec: Long): Int {
            incrementOnly(nowSec)
            return sum(nowSec)
        }

        fun incrementOnly(nowSec: Long) {
            if (lastSec == Long.MIN_VALUE) {
                lastSec = nowSec
                windowSum = 1
                return
            }

            val delta = nowSec - lastSec
            if (delta == 0L) {
                windowSum++
                counts?.let { arr -> arr[slotOf(nowSec)]++ }
                return
            }

            if (delta > 0L) {
                if (delta >= WINDOW_SECONDS) {
                    // Previous window completely expired; drop the ring array back to lazy null.
                    counts = null
                    lastSec = nowSec
                    windowSum = 1
                    return
                }
                val arr = counts ?: IntArray(WINDOW_SECONDS).also { fresh ->
                    fresh[slotOf(lastSec)] = windowSum
                    counts = fresh
                }
                val steps = delta.toInt()
                var s = slotOf(lastSec)
                for (k in 1..steps) {
                    s++
                    if (s == WINDOW_SECONDS) s = 0
                    val old = arr[s]
                    if (old != 0) {
                        windowSum -= old
                        arr[s] = 0
                    }
                }
                arr[s] = 1
                windowSum++
                lastSec = nowSec
                return
            }

            // Out-of-order older timestamp (`nowSec < lastSec`).
            val age = -delta
            if (age >= WINDOW_SECONDS) return
            val arr = counts ?: IntArray(WINDOW_SECONDS).also { fresh ->
                fresh[slotOf(lastSec)] = windowSum
                counts = fresh
            }
            arr[slotOf(nowSec)]++
            windowSum++
        }

        fun sum(nowSec: Long): Int {
            if (lastSec == Long.MIN_VALUE || windowSum == 0) return 0
            val delta = nowSec - lastSec
            if (delta == 0L) return windowSum
            if (delta > 0L) {
                if (delta >= WINDOW_SECONDS) return 0
                val arr = counts ?: return windowSum
                val steps = delta.toInt()
                if (steps <= WINDOW_SECONDS / 2) {
                    var expired = 0
                    var s = slotOf(lastSec)
                    for (k in 1..steps) {
                        s++
                        if (s == WINDOW_SECONDS) s = 0
                        expired += arr[s]
                    }
                    return windowSum - expired
                } else {
                    val remaining = WINDOW_SECONDS - steps
                    var total = 0
                    var s = slotOf(lastSec)
                    for (k in 0 until remaining) {
                        total += arr[s]
                        s--
                        if (s < 0) s = WINDOW_SECONDS - 1
                    }
                    return total
                }
            }

            // Query timestamp earlier than `lastSec`: exclude slots in `(nowSec, lastSec]`.
            val ahead = -delta
            if (ahead >= WINDOW_SECONDS) return 0
            val arr = counts ?: return 0
            val steps = ahead.toInt()
            var excluded = 0
            var s = slotOf(lastSec)
            for (k in 0 until steps) {
                excluded += arr[s]
                s--
                if (s < 0) s = WINDOW_SECONDS - 1
            }
            return windowSum - excluded
        }

        fun clear() {
            lastSec = Long.MIN_VALUE
            windowSum = 0
            counts = null
        }

        private fun slotOf(sec: Long): Int =
            ((sec % WINDOW_SECONDS).toInt() + WINDOW_SECONDS) % WINDOW_SECONDS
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

        internal fun classifyPolicy(name: String): PolicyCategory = when {
            name.startsWith("REJECT", ignoreCase = true) -> PolicyCategory.REJECT
            name.equals("DIRECT", ignoreCase = true) -> PolicyCategory.DIRECT
            else -> PolicyCategory.PROXY
        }

        /**
         * Selects the top [limit] [TargetBucket]s ordered by descending `(recentMinuteHits, hits)`
         * before allocating [HitTargetItem] DTOs.
         */
        private fun selectTopTargets(
            targets: Collection<TargetBucket>,
            limit: Int,
            nowSec: Long,
        ): List<HitTargetItem> {
            if (targets.isEmpty() || limit <= 0) return emptyList()
            val cap = minOf(limit, targets.size)
            val topBuckets = arrayOfNulls<TargetBucket>(cap)
            val topRecent = IntArray(cap)
            val topHits = LongArray(cap)
            var size = 0

            for (tb in targets) {
                val recent = tb.rate.sum(nowSec)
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
                    topBuckets[pos] = topBuckets[prev]
                    topRecent[pos] = topRecent[prev]
                    topHits[pos] = topHits[prev]
                    pos = prev
                }
                topBuckets[pos] = tb
                topRecent[pos] = recent
                topHits[pos] = hits
            }

            val result = ArrayList<HitTargetItem>(size)
            for (i in 0 until size) {
                result.add(topBuckets[i]!!.toModelWithRecent(topRecent[i]))
            }
            return result
        }

        private fun selectTopDnsDomains(
            domains: Collection<DnsDomainBucket>,
            limit: Int,
            nowSec: Long,
        ): List<DnsStormTarget> {
            if (domains.isEmpty() || limit <= 0) return emptyList()
            val cap = minOf(limit, domains.size)
            val topBuckets = arrayOfNulls<DnsDomainBucket>(cap)
            val topRecent = IntArray(cap)
            val topHits = LongArray(cap)
            var size = 0

            for (db in domains) {
                val recent = db.rate.sum(nowSec)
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
                    topBuckets[pos] = topBuckets[prev]
                    topRecent[pos] = topRecent[prev]
                    topHits[pos] = topHits[prev]
                    pos = prev
                }
                topBuckets[pos] = db
                topRecent[pos] = recent
                topHits[pos] = hits
            }

            val result = ArrayList<DnsStormTarget>(size)
            for (i in 0 until size) {
                result.add(topBuckets[i]!!.toModelWithRecent(topRecent[i]))
            }
            return result
        }

        private fun pruneTargetsIfNeeded(map: LinkedHashMap<String, TargetBucket>, cap: Int) {
            if (map.size <= cap + PRUNE_SLACK) return
            val keep = map.values
                .sortedWith(compareByDescending<TargetBucket> { it.hits }.thenByDescending { it.lastHitMs })
                .take(cap)
            map.clear()
            for (item in keep) map[item.key] = item
        }

        private fun pruneDnsDomainsIfNeeded(map: LinkedHashMap<String, DnsDomainBucket>, cap: Int) {
            if (map.size <= cap + PRUNE_SLACK) return
            val keep = map.values
                .sortedWith(compareByDescending<DnsDomainBucket> { it.hits }.thenByDescending { it.lastHitMs })
                .take(cap)
            map.clear()
            for (item in keep) map[item.domain] = item
        }
    }
}
