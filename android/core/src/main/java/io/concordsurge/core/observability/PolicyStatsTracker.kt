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
        forEachDistinctGroup(rec.chains) { groupName ->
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

        forEachDistinctGroup(rec.chains) { groupName ->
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

        forEachDistinctGroup(rec.chains) { groupName ->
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

        for (rec in activeRecords) {
            val exitName = rec.exitNode.ifBlank { "UNKNOWN" }
            activeExitCount[exitName] = (activeExitCount[exitName] ?: 0) + 1
            activeExitUp[exitName] = (activeExitUp[exitName] ?: 0L) + rec.upload.coerceAtLeast(0L)
            activeExitDown[exitName] = (activeExitDown[exitName] ?: 0L) + rec.download.coerceAtLeast(0L)

            forEachDistinctGroup(rec.chains) { g ->
                activeGroupCount[g] = (activeGroupCount[g] ?: 0) + 1
                activeGroupUp[g] = (activeGroupUp[g] ?: 0L) + rec.upload.coerceAtLeast(0L)
                activeGroupDown[g] = (activeGroupDown[g] ?: 0L) + rec.download.coerceAtLeast(0L)
            }
        }

        val exits = exitBuckets.values
            .map { b ->
                b.toModel(
                    nowSec = nowSec,
                    activeCount = activeExitCount[b.name] ?: 0,
                    activeUp = activeExitUp[b.name] ?: 0L,
                    activeDown = activeExitDown[b.name] ?: 0L,
                    includeDetails = includeDetails,
                )
            }
            .sortedWith(compareByDescending<PolicyHitItem> { it.hits }.thenByDescending { it.recentMinuteHits }.thenBy { it.name })

        val groups = groupBuckets.values
            .map { b ->
                b.toModel(
                    nowSec = nowSec,
                    activeCount = activeGroupCount[b.name] ?: 0,
                    activeUp = activeGroupUp[b.name] ?: 0L,
                    activeDown = activeGroupDown[b.name] ?: 0L,
                    includeDetails = includeDetails,
                )
            }
            .sortedWith(compareByDescending<PolicyHitItem> { it.hits }.thenByDescending { it.recentMinuteHits }.thenBy { it.name })

        val hotRejectTargets = if (includeDetails) {
            rejectHostBuckets.values
                .map { it.toModel(nowSec) }
                .sortedWith(compareByDescending<HitTargetItem> { it.recentMinuteHits }.thenByDescending { it.hits })
                .take(TOP_REJECT_TARGETS)
        } else {
            emptyList()
        }

        val hotRejectApps = if (includeDetails) {
            rejectAppBuckets.values
                .map { it.toModel(nowSec) }
                .sortedWith(compareByDescending<HitTargetItem> { it.recentMinuteHits }.thenByDescending { it.hits })
                .take(TOP_REJECT_APPS)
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
                    item.topHosts.maxWithOrNull(
                        compareBy<HitTargetItem> { it.recentMinuteHits }.thenBy { it.hits },
                    )
                } else {
                    exitBuckets[item.name]?.topHostSummary(nowSec)
                }
                val topApp = if (includeDetails) {
                    item.topApps.maxWithOrNull(
                        compareBy<HitTargetItem> { it.recentMinuteHits }.thenBy { it.hits },
                    )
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
        }.sortedWith(compareByDescending<StormAlert> { it.recentMinuteHits }.thenByDescending { it.peakPerMinute })

        val hotDnsDomains = if (includeDetails) {
            dnsDomainBuckets.values
                .map { it.toModel(nowSec) }
                .sortedWith(compareByDescending<DnsStormTarget> { it.recentMinuteHits }.thenByDescending { it.hits })
                .take(TOP_DNS_DOMAINS)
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
            var best: HitTargetItem? = null
            for (tb in targets) {
                val candidate = tb.toModel(nowSec)
                val cur = best
                if (
                    cur == null ||
                    candidate.recentMinuteHits > cur.recentMinuteHits ||
                    (candidate.recentMinuteHits == cur.recentMinuteHits && candidate.hits > cur.hits)
                ) {
                    best = candidate
                }
            }
            return best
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
                hosts.values
                    .map { it.toModel(nowSec) }
                    .sortedWith(compareByDescending<HitTargetItem> { it.recentMinuteHits }.thenByDescending { it.hits })
                    .take(TOP_PER_POLICY)
            } else {
                emptyList()
            }
            val topApps = if (includeDetails) {
                apps.values
                    .map { it.toModel(nowSec) }
                    .sortedWith(compareByDescending<HitTargetItem> { it.recentMinuteHits }.thenByDescending { it.hits })
                    .take(TOP_PER_POLICY)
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

        fun toModel(nowSec: Long): HitTargetItem = HitTargetItem(
            key = key,
            uid = uid,
            policy = policy,
            hits = hits,
            recentMinuteHits = rate.sum(nowSec),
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

        fun toModel(nowSec: Long): DnsStormTarget = DnsStormTarget(
            domain = domain,
            hits = hits,
            recentMinuteHits = rate.sum(nowSec),
            failedHits = failedHits,
            cachedHits = cachedHits,
            lastHitMs = lastHitMs,
        )
    }

    /** Zero-allocation 60-second sliding counter backed by 1-second buckets. */
    internal class SlidingMinuteCounter {
        private val counts = IntArray(WINDOW_SECONDS)
        private val secs = LongArray(WINDOW_SECONDS)
        private var lastSec: Long = Long.MIN_VALUE
        private var cachedSum: Int = 0
        private var hasUnmaintainedIncrement: Boolean = false

        private fun slotOf(sec: Long): Int =
            ((sec % WINDOW_SECONDS) + WINDOW_SECONDS).toInt() % WINDOW_SECONDS

        /** O(1) increment when the caller only reads [sum] later (e.g. during snapshot). */
        fun incrementOnly(nowSec: Long) {
            val slot = slotOf(nowSec)
            if (secs[slot] != nowSec) {
                secs[slot] = nowSec
                counts[slot] = 1
            } else {
                counts[slot]++
            }
            hasUnmaintainedIncrement = true
        }

        /** Increments and returns the sliding 60-second total in amortized O(1) time. */
        fun increment(nowSec: Long): Int {
            val slot = slotOf(nowSec)
            if (hasUnmaintainedIncrement) {
                if (secs[slot] != nowSec) {
                    secs[slot] = nowSec
                    counts[slot] = 1
                } else {
                    counts[slot]++
                }
                hasUnmaintainedIncrement = false
                lastSec = maxOf(lastSec, nowSec)
                cachedSum = sum(lastSec)
                return if (nowSec == lastSec) cachedSum else sum(nowSec)
            }
            if (lastSec == Long.MIN_VALUE) {
                secs[slot] = nowSec
                counts[slot] = 1
                lastSec = nowSec
                cachedSum = 1
                return 1
            }
            if (nowSec == lastSec) {
                if (secs[slot] != nowSec) {
                    secs[slot] = nowSec
                    counts[slot] = 1
                } else {
                    counts[slot]++
                }
                cachedSum++
                return cachedSum
            }
            if (nowSec > lastSec) {
                val diff = nowSec - lastSec
                if (diff >= WINDOW_SECONDS) {
                    secs[slot] = nowSec
                    counts[slot] = 1
                    lastSec = nowSec
                    cachedSum = 1
                    return 1
                }
                val expireStart = lastSec - (WINDOW_SECONDS - 1)
                val expireEnd = nowSec - WINDOW_SECONDS
                var s = expireStart
                while (s <= expireEnd) {
                    val oldSlot = slotOf(s)
                    if (secs[oldSlot] == s) {
                        cachedSum -= counts[oldSlot]
                    }
                    s++
                }
                secs[slot] = nowSec
                counts[slot] = 1
                cachedSum++
                lastSec = nowSec
                return cachedSum
            }
            // Rare out-of-order timestamp earlier than lastSec: update slot and recompute exact sums.
            if (secs[slot] != nowSec) {
                secs[slot] = nowSec
                counts[slot] = 1
            } else {
                counts[slot]++
            }
            cachedSum = sum(lastSec)
            return sum(nowSec)
        }

        fun sum(nowSec: Long): Int {
            val cutoff = nowSec - (WINDOW_SECONDS - 1)
            var total = 0
            for (i in 0 until WINDOW_SECONDS) {
                if (secs[i] in cutoff..nowSec) total += counts[i]
            }
            return total
        }

        fun clear() {
            counts.fill(0)
            secs.fill(0L)
            lastSec = Long.MIN_VALUE
            cachedSum = 0
            hasUnmaintainedIncrement = false
        }
    }

    companion object {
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
