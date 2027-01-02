package io.concordsurge.core.observability

import io.concordsurge.shared.model.ConnectionEndInfo
import io.concordsurge.shared.model.ConnectionFailureInfo
import io.concordsurge.shared.model.ConnectionTiming
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestPage
import io.concordsurge.shared.model.RequestRecord
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Bounded in-memory ring buffer maintained inside the `:core` process to store both active
 * connections and closed request/DNS history (since Concord itself does not retain history).
 */
class ObservabilityStore(
    private var maxRequests: Int = CoreSettings.DEFAULT_HISTORY,
    private var maxDns: Int = CoreSettings.DEFAULT_HISTORY,
) {
    // Non-fair lock avoids thread convoying; read locks only copy immutable references (~us).
    private val rwLock = ReentrantReadWriteLock(false)

    // Active connections keyed by Concord's monotonic connection id.
    private val active = LinkedHashMap<Long, RequestRecord>()

    // Last timestamp (ms) we observed a traffic counter sample for each active connection.
    private val lastCounterSampleMs = HashMap<Long, Long>()

    // Closed historical requests ordered oldest -> newest, capped at maxRequests, plus O(1) index.
    private val closedHistory = ArrayDeque<RequestRecord>()
    private val closedById = HashMap<Long, RequestRecord>()

    // DNS query entries ordered oldest -> newest, capped at maxDns, plus O(1) index.
    private val dnsHistory = ArrayDeque<DnsRecord>()
    private val dnsById = HashMap<Long, DnsRecord>()

    // Unbounded session counters + 60s rolling storm detector per policy / host / app.
    private val policyStats = PolicyStatsTracker()

    data class Counts(
        val activeConnections: Int,
        val recentRequests: Int,
        val recentDns: Int,
        /** Moves with every change: once the rings are full the sizes alone stand still. */
        val revision: Long = 0L,
        /** Moves only when connection/request records change. */
        val requestsRevision: Long = 0L,
        /** Moves only when DNS records change. */
        val dnsRevision: Long = 0L,
        /** Moves when policy stats change (connections, DNS, or policy stats reset). */
        val statsRevision: Long = 0L,
    )

    private var revision = 0L
    private var requestsRevision = 0L
    private var dnsRevision = 0L
    private var statsRevision = 0L

    fun counts(): Counts = rwLock.read { countsLocked() }

    fun activeRecords(): List<RequestRecord> = rwLock.read { active.values.toList() }

    fun closedRecords(): List<RequestRecord> = rwLock.read { closedHistory.toList() }

    fun policyStatsSnapshot(includeDetails: Boolean = true): PolicyStatsSnapshot = rwLock.read {
        policyStats.snapshot(active.values, includeDetails = includeDetails)
    }

    fun policyStatsSummary(): PolicyStatsSnapshot = policyStatsSnapshot(includeDetails = false)

    internal fun policyStatsSlidingArrayStats(): Pair<Int, Int> = rwLock.read {
        policyStats.allocatedSlidingArraysCount() to policyStats.totalSlidingCountersCount()
    }

    fun resetPolicyStats(): Counts = rwLock.write {
        policyStats.reset()
        changedLocked(statsChanged = true)
    }

    fun setLimits(maxRequests: Int, maxDns: Int): Counts = rwLock.write {
        this.maxRequests = maxRequests
        this.maxDns = maxDns
        evictClosedLocked()
        evictDnsLocked()
        changedLocked(requestsChanged = true, dnsChanged = true)
    }

    fun applyConnectionSnapshot(snapshot: JsonElement?): Counts = rwLock.write {
        val previous = LinkedHashMap(active)
        active.clear()
        val now = System.currentTimeMillis()
        val connections = (snapshot as? JsonObject)?.get("connections") as? JsonArray
        if (connections != null) {
            for (item in connections) {
                val obj = item as? JsonObject ?: continue
                val record = parseConnectionInfo(obj, isActive = true) ?: continue
                val prev = previous[record.id]
                active[record.id] = record
                policyStats.recordOpened(record)
                if (prev != null) {
                    val deltaUp = (record.upload - prev.upload).coerceAtLeast(0L)
                    val deltaDown = (record.download - prev.download).coerceAtLeast(0L)
                    val prevAt = lastCounterSampleMs[record.id] ?: prev.beganMs.takeIf { it > 0L } ?: now
                    if (deltaUp > 0L || deltaDown > 0L) {
                        policyStats.recordTrafficDelta(record, deltaUp, deltaDown, (now - prevAt).coerceAtLeast(1_000L), prevAt)
                    }
                } else if (record.upload > 0L || record.download > 0L) {
                    val began = record.beganMs.takeIf { it > 0L } ?: now
                    policyStats.recordTrafficDelta(record, record.upload, record.download, (now - began).coerceAtLeast(1_000L), began)
                }
                lastCounterSampleMs[record.id] = now
            }
        }
        // Connections that ended while nobody was subscribed belong in the history.
        for ((id, record) in previous) {
            if (id in active) continue
            lastCounterSampleMs.remove(id)
            val closedRecord = record.copy(active = false, end = record.end ?: ConnectionEndInfo(endedAt = now))
            addClosedLocked(closedRecord)
            policyStats.recordClosed(closedRecord)
        }
        evictClosedLocked()
        changedLocked(requestsChanged = true, statsChanged = true)
    }

    /**
     * Applies a Concord `ConnectionDelta` following the exact ordering contract in `schema/api.json`:
     * 1. `opened` (replaces existing entry if repeated)
     * 2. `counters` (updates upload/download totals)
     * 3. `ended` (attaches end reason / timestamp / message)
     * 4. `closed` (moves entry from active table into bounded history ring buffer)
     */
    fun applyConnectionDelta(deltaObj: JsonObject): Counts = rwLock.write {
        val now = System.currentTimeMillis()
        if (applyConnectionDeltaLocked(deltaObj, now)) {
            changedLocked(requestsChanged = true, statsChanged = true)
        } else {
            countsLocked()
        }
    }

    /**
     * Applies a batch of Concord `ConnectionDelta` frames under a single write lock and timestamp,
     * skipping redundant record copies and revision bumps when counters are unchanged.
     *
     * @return `true` if any active connection, closed history entry, or counter actually changed.
     */
    fun applyConnectionDeltas(deltas: List<JsonObject>): Boolean {
        if (deltas.isEmpty()) return false
        return rwLock.write {
            val now = System.currentTimeMillis()
            var anyChanged = false
            for (i in 0 until deltas.size) {
                if (applyConnectionDeltaLocked(deltas[i], now)) {
                    anyChanged = true
                }
            }
            if (anyChanged) {
                changedLocked(requestsChanged = true, statsChanged = true)
            }
            anyChanged
        }
    }

    private fun applyConnectionDeltaLocked(deltaObj: JsonObject, now: Long): Boolean {
        var changed = false

        val opened = deltaObj["opened"] as? JsonArray
        if (opened != null) {
            for (i in 0 until opened.size) {
                val obj = opened[i] as? JsonObject ?: continue
                val rec = parseConnectionInfo(obj, isActive = true) ?: continue
                active[rec.id] = rec
                lastCounterSampleMs[rec.id] = rec.beganMs.takeIf { it > 0L } ?: now
                policyStats.recordOpened(rec)
                if (rec.upload > 0L || rec.download > 0L) {
                    val began = rec.beganMs.takeIf { it > 0L } ?: now
                    val elapsed = (now - began).coerceAtLeast(1_000L)
                    policyStats.recordTrafficDelta(rec, rec.upload, rec.download, elapsed, began)
                    lastCounterSampleMs[rec.id] = now
                }
                changed = true
            }
        }

        val counters = deltaObj["counters"] as? JsonArray
        if (counters != null) {
            for (i in 0 until counters.size) {
                val obj = counters[i] as? JsonObject ?: continue
                val id = obj.long("id") ?: continue
                val up = obj.long("upload") ?: 0L
                val down = obj.long("download") ?: 0L
                val existing = active[id] ?: continue
                if (up == existing.upload && down == existing.download) continue
                val deltaUp = (up - existing.upload).coerceAtLeast(0L)
                val deltaDown = (down - existing.download).coerceAtLeast(0L)
                val prevAt = lastCounterSampleMs[id] ?: existing.beganMs.takeIf { it > 0L } ?: now
                val elapsedMs = (now - prevAt).coerceAtLeast(1_000L)
                val updated = existing.copy(upload = up, download = down)
                active[id] = updated
                if (deltaUp > 0L || deltaDown > 0L) {
                    policyStats.recordTrafficDelta(updated, deltaUp, deltaDown, elapsedMs, prevAt)
                    lastCounterSampleMs[id] = now
                }
                changed = true
            }
        }

        val closed = deltaObj["closed"] as? JsonArray
        if (closed != null && closed.isNotEmpty()) {
            var endedById: HashMap<Long, ConnectionEndInfo>? = null
            val ended = deltaObj["ended"] as? JsonArray
            if (ended != null && ended.isNotEmpty()) {
                val map = HashMap<Long, ConnectionEndInfo>(ended.size)
                for (i in 0 until ended.size) {
                    val obj = ended[i] as? JsonObject ?: continue
                    val id = obj.long("id") ?: continue
                    map[id] = ConnectionEndInfo(
                        reason = internLowCard(obj.str("reason") ?: "finished"),
                        endedAt = obj.long("endedAt") ?: 0L,
                        message = obj.str("message") ?: "",
                    )
                }
                endedById = map
            }

            var closedAny = false
            for (i in 0 until closed.size) {
                val id = (closed[i] as? JsonPrimitive)?.longOrNull ?: continue
                val rec = active.remove(id) ?: continue
                lastCounterSampleMs.remove(id)
                val endInfo = endedById?.get(id) ?: rec.end ?: ConnectionEndInfo(
                    reason = if (rec.failure != null) "failed" else "finished",
                    endedAt = now,
                )
                val closedRecord = rec.copy(active = false, end = endInfo)
                addClosedLocked(closedRecord)
                policyStats.recordClosed(closedRecord)
                closedAny = true
            }
            if (closedAny) {
                evictClosedLocked()
                changed = true
            }
        }

        return changed
    }

    fun appendDnsEntries(entries: List<JsonElement>): Counts = rwLock.write {
        var added = 0
        for (i in 0 until entries.size) {
            val obj = entries[i] as? JsonObject ?: continue
            val rec = parseDnsEntry(obj) ?: continue
            dnsHistory.addLast(rec)
            dnsById[rec.id] = rec
            policyStats.recordDns(rec)
            added++
        }
        evictDnsLocked()
        if (added > 0) {
            changedLocked(dnsChanged = true, statsChanged = true)
        } else {
            countsLocked()
        }
    }

    fun getRequestById(id: Long): RequestRecord? = rwLock.read {
        active[id] ?: closedById[id]
    }

    fun getDnsByIds(ids: LongArray): List<DnsRecord> = rwLock.read {
        if (ids.isEmpty()) return emptyList()
        val out = ArrayList<DnsRecord>(ids.size)
        for (id in ids) {
            dnsById[id]?.let(out::add)
        }
        out
    }

    fun queryRequests(
        query: String = "",
        activeOnly: Boolean = false,
        limit: Int = 100,
        offset: Int = 0,
    ): RequestPage = queryRequestsFiltered(
        query = query,
        filterMode = if (activeOnly) RequestFilterMode.ACTIVE else RequestFilterMode.ALL,
        limit = limit,
        offset = offset,
    )

    fun queryRequestsFiltered(
        query: String = "",
        filterMode: RequestFilterMode = RequestFilterMode.ALL,
        limit: Int = 100,
        offset: Int = 0,
    ): RequestPage {
        // Hold read lock only long enough to snapshot immutable record references; filtering,
        // sorting, and pagination happen outside the lock so writers are never blocked.
        val activeSnapshot: ArrayList<RequestRecord>
        val closedSnapshot: ArrayList<RequestRecord>?
        rwLock.read {
            activeSnapshot = ArrayList(active.values)
            closedSnapshot = if (filterMode == RequestFilterMode.ACTIVE) null else ArrayList(closedHistory)
        }

        val needle = query.trim().lowercase()
        val hasNeedle = needle.isNotEmpty()
        val asciiNeedle = if (hasNeedle && isAscii(needle)) AsciiNeedle(needle) else null
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 500)
        val maxCandidates = activeSnapshot.size + (closedSnapshot?.size ?: 0)
        val need = (safeOffset.toLong() + safeLimit.toLong()).coerceAtMost(maxCandidates.toLong()).toInt()

        // Fast path: unfiltered ALL query already knows exact totalCount in O(1).
        if (filterMode == RequestFilterMode.ALL && !hasNeedle) {
            if (safeOffset >= maxCandidates) {
                return RequestPage(items = emptyList(), activeCount = activeSnapshot.size, totalCount = maxCandidates)
            }
            if (need in 1..TOP_K_HEAP_THRESHOLD && need * 2 < maxCandidates) {
                val heap = TopKById(need)
                for (i in activeSnapshot.lastIndex downTo 0) heap.offer(activeSnapshot[i])
                if (closedSnapshot != null) {
                    for (i in closedSnapshot.lastIndex downTo 0) heap.offer(closedSnapshot[i])
                }
                val sortedTop = heap.toDescendingList()
                val pageItems = if (safeOffset == 0) sortedTop else ArrayList(sortedTop.subList(safeOffset, sortedTop.size))
                return RequestPage(
                    items = pageItems,
                    activeCount = activeSnapshot.size,
                    totalCount = maxCandidates,
                )
            }
        }

        // Filtered or large-page path: use primitive min-heap top-K when result window is small
        // relative to candidate count, scanning newest -> oldest so older records fail in 1 comparison.
        if (need in 1..TOP_K_HEAP_THRESHOLD && need * 2 < maxCandidates) {
            val heap = TopKById(need)
            var totalMatched = 0
            for (i in activeSnapshot.lastIndex downTo 0) {
                val rec = activeSnapshot[i]
                if (matchesFilterMode(rec, filterMode) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                    totalMatched++
                    heap.offer(rec)
                }
            }
            if (closedSnapshot != null) {
                for (i in closedSnapshot.lastIndex downTo 0) {
                    val rec = closedSnapshot[i]
                    if (matchesFilterMode(rec, filterMode) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                        totalMatched++
                        heap.offer(rec)
                    }
                }
            }
            if (safeOffset >= totalMatched) {
                return RequestPage(items = emptyList(), activeCount = activeSnapshot.size, totalCount = totalMatched)
            }
            val sortedTop = heap.toDescendingList()
            val end = minOf(safeOffset + safeLimit, sortedTop.size)
            val pageItems = if (safeOffset == 0 && end == sortedTop.size) {
                sortedTop
            } else {
                ArrayList(sortedTop.subList(safeOffset, end))
            }
            return RequestPage(
                items = pageItems,
                activeCount = activeSnapshot.size,
                totalCount = totalMatched,
            )
        }

        val estimatedCapacity = if (filterMode == RequestFilterMode.ALL && !hasNeedle) {
            maxCandidates
        } else {
            minOf(maxCandidates, 256)
        }
        val filtered = ArrayList<RequestRecord>(estimatedCapacity)
        for (i in 0 until activeSnapshot.size) {
            val rec = activeSnapshot[i]
            if (matchesFilterMode(rec, filterMode) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                filtered.add(rec)
            }
        }
        if (closedSnapshot != null) {
            for (i in 0 until closedSnapshot.size) {
                val rec = closedSnapshot[i]
                if (matchesFilterMode(rec, filterMode) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                    filtered.add(rec)
                }
            }
        }
        // Newest first by id, which Concord counts up. Neither a snapshot nor the order in which
        // connections end says anything about when they began, and a row should not jump on ending.
        filtered.sortWith(REQUEST_ID_DESC_COMPARATOR)

        val clampedOffset = safeOffset.coerceAtMost(filtered.size)
        val end = (clampedOffset + safeLimit).coerceAtMost(filtered.size)
        val pageItems = if (clampedOffset == 0 && end == filtered.size) {
            filtered
        } else {
            ArrayList(filtered.subList(clampedOffset, end))
        }
        return RequestPage(
            items = pageItems,
            activeCount = activeSnapshot.size,
            totalCount = filtered.size,
        )
    }

    fun queryDns(
        query: String = "",
        limit: Int = 100,
        offset: Int = 0,
    ): DnsPage = queryDnsFiltered(
        query = query,
        filterMode = DnsFilterMode.ALL,
        limit = limit,
        offset = offset,
    )

    fun queryDnsFiltered(
        query: String = "",
        filterMode: DnsFilterMode = DnsFilterMode.ALL,
        limit: Int = 100,
        offset: Int = 0,
    ): DnsPage {
        val dnsSnapshot = rwLock.read { ArrayList(dnsHistory) }
        val needle = query.trim().lowercase()
        val hasNeedle = needle.isNotEmpty()
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 500)

        // O(limit) fast path when returning unfiltered newest-first DNS records.
        if (filterMode == DnsFilterMode.ALL && !hasNeedle) {
            val total = dnsSnapshot.size
            if (safeOffset >= total) {
                return DnsPage(items = emptyList(), totalCount = total)
            }
            val startIdx = dnsSnapshot.lastIndex - safeOffset
            val count = minOf(safeLimit, startIdx + 1)
            val pageItems = ArrayList<DnsRecord>(count)
            var idx = startIdx
            repeat(count) {
                pageItems.add(dnsSnapshot[idx--])
            }
            return DnsPage(items = pageItems, totalCount = total)
        }

        val asciiNeedle = if (hasNeedle && isAscii(needle)) AsciiNeedle(needle) else null
        val pageItems = ArrayList<DnsRecord>(minOf(safeLimit, dnsSnapshot.size))
        var totalMatched = 0
        for (i in dnsSnapshot.lastIndex downTo 0) {
            val rec = dnsSnapshot[i]
            if (matchesDnsFilterMode(rec, filterMode) && (!hasNeedle || matchesDns(rec, needle, asciiNeedle))) {
                if (totalMatched >= safeOffset && pageItems.size < safeLimit) {
                    pageItems.add(rec)
                }
                totalMatched++
            }
        }
        return DnsPage(
            items = pageItems,
            totalCount = totalMatched,
        )
    }

    fun clearHistory(): Counts = rwLock.write {
        closedHistory.clear()
        closedById.clear()
        dnsHistory.clear()
        dnsById.clear()
        changedLocked(requestsChanged = true, dnsChanged = true)
    }

    private fun addClosedLocked(record: RequestRecord) {
        closedHistory.addLast(record)
        closedById[record.id] = record
    }

    private fun evictDnsLocked() {
        while (dnsHistory.size > maxDns) {
            val removed = dnsHistory.removeFirst()
            if (dnsById[removed.id] === removed) {
                dnsById.remove(removed.id)
            }
        }
    }

    private fun evictClosedLocked() {
        val allowedClosed = (maxRequests - active.size).coerceAtLeast(0)
        while (closedHistory.size > allowedClosed) {
            val removed = closedHistory.removeFirst()
            if (closedById[removed.id] === removed) {
                closedById.remove(removed.id)
            }
        }
    }

    private fun changedLocked(
        requestsChanged: Boolean = false,
        dnsChanged: Boolean = false,
        statsChanged: Boolean = false,
    ): Counts {
        revision++
        if (requestsChanged) requestsRevision++
        if (dnsChanged) dnsRevision++
        if (statsChanged) statsRevision++
        return countsLocked()
    }

    private fun countsLocked(): Counts = Counts(
        activeConnections = active.size,
        recentRequests = active.size + closedHistory.size,
        recentDns = dnsHistory.size,
        revision = revision,
        requestsRevision = requestsRevision,
        dnsRevision = dnsRevision,
        statsRevision = statsRevision,
    )

    private fun matchesFilterMode(rec: RequestRecord, mode: RequestFilterMode): Boolean =
        when (mode) {
            RequestFilterMode.ALL -> true
            RequestFilterMode.ACTIVE -> rec.active
            RequestFilterMode.PROXY -> rec.isProxy
            RequestFilterMode.DIRECT -> rec.isDirect
            RequestFilterMode.REJECT -> rec.isReject
            RequestFilterMode.FAILED -> rec.isFailed
            RequestFilterMode.MITM -> rec.mitm
        }

    private fun matchesDnsFilterMode(rec: DnsRecord, mode: DnsFilterMode): Boolean =
        when (mode) {
            DnsFilterMode.ALL -> true
            DnsFilterMode.UNCACHED -> !rec.cached
            DnsFilterMode.FAILED -> rec.isFailed
            DnsFilterMode.APP -> rec.initiator.equals("app", ignoreCase = true)
        }

    private fun matchesRequest(rec: RequestRecord, needleLower: String, asciiNeedle: AsciiNeedle?): Boolean {
        val host = rec.host
        val sniffHost = rec.sniffHost
        val destIp = rec.destinationIp
        if (host != null && matchesString(host, needleLower, asciiNeedle)) return true
        if (sniffHost != null && sniffHost !== host && matchesString(sniffHost, needleLower, asciiNeedle)) return true
        if (destIp != null && matchesString(destIp, needleLower, asciiNeedle)) return true
        if (host.isNullOrBlank() && sniffHost.isNullOrBlank() && destIp.isNullOrBlank() &&
            matchesString("unknown", needleLower, asciiNeedle)
        ) {
            return true
        }
        val process = rec.process
        if (process != null && matchesString(process, needleLower, asciiNeedle)) return true
        if (matchesString(rec.rule, needleLower, asciiNeedle)) return true
        if (matchesString(rec.rulePayload, needleLower, asciiNeedle)) return true
        val chains = rec.chains
        for (i in 0 until chains.size) {
            if (matchesString(chains[i], needleLower, asciiNeedle)) return true
        }
        val failure = rec.failure
        if (failure != null) {
            if (matchesString(failure.kind, needleLower, asciiNeedle)) return true
            if (matchesString(failure.message, needleLower, asciiNeedle)) return true
        }
        val end = rec.end
        if (end != null) {
            if (matchesString(end.reason, needleLower, asciiNeedle)) return true
            if (matchesString(end.message, needleLower, asciiNeedle)) return true
        }
        return false
    }

    private fun matchesDns(rec: DnsRecord, needleLower: String, asciiNeedle: AsciiNeedle?): Boolean {
        if (matchesString(rec.domain, needleLower, asciiNeedle)) return true
        if (matchesString(rec.qtype, needleLower, asciiNeedle)) return true
        if (matchesString(rec.initiator, needleLower, asciiNeedle)) return true
        if (matchesString(rec.upstream, needleLower, asciiNeedle)) return true
        if (matchesString(rec.rcode, needleLower, asciiNeedle)) return true
        if (matchesString(rec.error, needleLower, asciiNeedle)) return true
        val answers = rec.answers
        for (i in 0 until answers.size) {
            if (matchesString(answers[i], needleLower, asciiNeedle)) return true
        }
        return false
    }

    private fun matchesString(haystack: String, needleLower: String, asciiNeedle: AsciiNeedle?): Boolean =
        if (asciiNeedle != null) {
            asciiNeedle.matchesIn(haystack)
        } else {
            haystack.contains(needleLower, ignoreCase = true)
        }

    private fun isAscii(s: String): Boolean {
        for (i in 0 until s.length) {
            if (s[i].code >= 128) return false
        }
        return true
    }

    /** Case-insensitive Boyer-Moore-Horspool matcher compiled once per ASCII search query. */
    private class AsciiNeedle(needleLower: String) {
        private val len = needleLower.length
        private val lower = CharArray(len)
        private val upper = CharArray(len)
        private val skip = IntArray(128) { len }
        private val firstLower: Char
        private val firstUpper: Char
        private val lastIdx = len - 1
        private val lastLower: Char
        private val lastUpper: Char

        init {
            for (k in 0 until len) {
                val c = needleLower[k]
                val u = if (c in 'a'..'z') (c.code - 32).toChar() else c
                lower[k] = c
                upper[k] = u
                if (k < lastIdx) {
                    val shift = lastIdx - k
                    skip[c.code] = shift
                    skip[u.code] = shift
                }
            }
            firstLower = lower[0]
            firstUpper = upper[0]
            lastLower = lower[lastIdx]
            lastUpper = upper[lastIdx]
        }

        fun matchesIn(haystack: String): Boolean {
            val hLen = haystack.length
            if (hLen < len) return false
            if (len == 1) {
                val fl = firstLower
                val fu = firstUpper
                for (i in 0 until hLen) {
                    val c = haystack[i]
                    if (c == fl || c == fu) return true
                }
                return false
            }
            var i = 0
            val maxStart = hLen - len
            val lastIdx = this.lastIdx
            val lastL = lastLower
            val lastU = lastUpper
            val lower = this.lower
            val upper = this.upper
            val skip = this.skip
            while (i <= maxStart) {
                val tail = haystack[i + lastIdx]
                if (tail == lastL || tail == lastU) {
                    var j = lastIdx - 1
                    while (j >= 0) {
                        val hc = haystack[i + j]
                        if (hc != lower[j] && hc != upper[j]) break
                        j--
                    }
                    if (j < 0) return true
                }
                val code = tail.code
                i += if (code < 128) skip[code] else len
            }
            return false
        }
    }

    /** Primitive-long min-heap retaining the top [capacity] records by descending `id`. */
    private class TopKById(private val capacity: Int) {
        private val recs = arrayOfNulls<RequestRecord>(capacity)
        private val ids = LongArray(capacity)
        private var size = 0

        fun offer(rec: RequestRecord) {
            val id = rec.id
            if (size < capacity) {
                var idx = size++
                while (idx > 0) {
                    val parent = (idx - 1) ushr 1
                    if (ids[parent] <= id) break
                    ids[idx] = ids[parent]
                    recs[idx] = recs[parent]
                    idx = parent
                }
                ids[idx] = id
                recs[idx] = rec
            } else if (id > ids[0]) {
                var idx = 0
                val half = capacity ushr 1
                while (idx < half) {
                    var child = (idx shl 1) + 1
                    val right = child + 1
                    var childId = ids[child]
                    if (right < capacity && ids[right] < childId) {
                        child = right
                        childId = ids[right]
                    }
                    if (id <= childId) break
                    ids[idx] = childId
                    recs[idx] = recs[child]
                    idx = child
                }
                ids[idx] = id
                recs[idx] = rec
            }
        }

        fun toDescendingList(): ArrayList<RequestRecord> {
            val out = ArrayList<RequestRecord>(size)
            for (i in 0 until size) {
                out.add(recs[i]!!)
            }
            out.sortWith(REQUEST_ID_DESC_COMPARATOR)
            return out
        }
    }

    companion object {
        private const val TOP_K_HEAP_THRESHOLD = 1024
        private const val MAX_LOW_CARD_STRINGS = 256
        private const val MAX_HIGH_CARD_STRINGS = 256
        private const val MAX_INTERNED_CHAINS = 128

        private val REQUEST_ID_DESC_COMPARATOR = Comparator<RequestRecord> { a, b ->
            b.id.compareTo(a.id)
        }

        // Split bounded intern pools (<=512 strings total, <=128 chain lists) ensure high-cardinality
        // domains/IPs can never crowd out low-cardinality process/rule/network/proxy strings.
        private val lowCardStrings = ConcurrentHashMap<String, String>(128)
        private val highCardStrings = ConcurrentHashMap<String, String>(128)
        private val internedChains = ConcurrentHashMap<List<String>, List<String>>(64)

        internal fun internLowCard(value: String): String {
            if (value.isEmpty()) return ""
            lowCardStrings[value]?.let { return it }
            if (lowCardStrings.size < MAX_LOW_CARD_STRINGS) {
                return lowCardStrings.putIfAbsent(value, value) ?: value
            }
            return value
        }

        internal fun internHighCard(value: String): String {
            if (value.isEmpty()) return ""
            highCardStrings[value]?.let { return it }
            if (highCardStrings.size < MAX_HIGH_CARD_STRINGS) {
                return highCardStrings.putIfAbsent(value, value) ?: value
            }
            return value
        }

        internal fun internChainList(list: List<String>): List<String> {
            if (list.isEmpty()) return emptyList()
            internedChains[list]?.let { return it }
            if (internedChains.size < MAX_INTERNED_CHAINS) {
                val canonical = if (list.size == 1) listOf(list[0]) else ArrayList(list)
                return internedChains.putIfAbsent(canonical, canonical) ?: canonical
            }
            return list
        }

        internal fun clearInternPoolsForTest() {
            lowCardStrings.clear()
            highCardStrings.clear()
            internedChains.clear()
        }

        internal fun internPoolSizes(): Pair<Int, Int> =
            (lowCardStrings.size + highCardStrings.size) to internedChains.size

        fun parseConnectionInfo(obj: JsonObject, isActive: Boolean): RequestRecord? {
            val id = obj.long("id") ?: return null
            val failureObj = obj["failure"] as? JsonObject
            val failure = failureObj?.let {
                ConnectionFailureInfo(
                    kind = internLowCard(it.str("kind") ?: "other"),
                    message = it.str("message") ?: "",
                )
            }
            val timingObj = obj["timing"] as? JsonObject
            val timing = timingObj?.let {
                ConnectionTiming(
                    accepted = it.long("accepted") ?: 0L,
                    dnsStart = it.long("dnsStart"),
                    dnsEnd = it.long("dnsEnd"),
                    routed = it.long("routed"),
                    dialStart = it.long("dialStart"),
                    connected = it.long("connected"),
                    tls = it.long("tls"),
                    dialEnd = it.long("dialEnd"),
                    targetTls = it.long("targetTls"),
                    decrypted = it.long("decrypted"),
                )
            }
            return RequestRecord(
                id = id,
                startMs = obj.long("start") ?: 0L,
                network = internLowCard(obj.str("network") ?: "tcp"),
                sourceIp = internLowCard(obj.str("sourceIp") ?: ""),
                sourcePort = obj.int("sourcePort") ?: 0,
                destinationIp = obj.str("destinationIp")?.let(::internHighCard),
                destinationPort = obj.int("destinationPort") ?: 0,
                host = obj.str("host")?.let(::internHighCard),
                sniffHost = obj.str("sniffHost")?.let(::internHighCard),
                inboundType = internLowCard(obj.str("inboundType") ?: "tun"),
                dnsMode = obj.str("dnsMode")?.let(::internLowCard),
                uid = obj.int("uid"),
                process = obj.str("process")?.let(::internLowCard),
                chains = obj.internedChainList("chains"),
                providerChains = obj.internedChainList("providerChains"),
                rule = internLowCard(obj.str("rule") ?: ""),
                rulePayload = internLowCard(obj.str("rulePayload") ?: ""),
                ruleIndex = obj.int("ruleIndex"),
                upload = obj.long("upload") ?: 0L,
                download = obj.long("download") ?: 0L,
                mitm = obj.bool("mitm") ?: false,
                mitmRefused = obj.bool("mitmRefused") ?: false,
                active = isActive,
                timing = timing,
                failure = failure,
                dnsQueries = obj.longList("dnsQueries"),
            )
        }

        fun parseDnsEntry(obj: JsonObject): DnsRecord? {
            val domain = obj.str("domain")?.let(::internHighCard) ?: return null
            return DnsRecord(
                id = obj.long("id") ?: 0L,
                domain = domain,
                qtype = internLowCard(obj.str("type") ?: "A"),
                initiator = internLowCard(obj.str("initiator") ?: "app"),
                upstream = internLowCard(obj.str("upstream") ?: ""),
                cached = obj.bool("cached") ?: false,
                answers = obj.internedAnswers("answers"),
                rcode = internLowCard(obj.str("rcode") ?: ""),
                error = obj.str("error") ?: "",
                delayMs = obj.long("delay") ?: 0L,
                timeMs = obj.long("time") ?: 0L,
            )
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.int(key: String): Int? =
            (this[key] as? JsonPrimitive)?.intOrNull

        private fun JsonObject.long(key: String): Long? =
            (this[key] as? JsonPrimitive)?.longOrNull

        private fun JsonObject.bool(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.booleanOrNull

        private fun JsonObject.internedChainList(key: String): List<String> {
            val arr = this[key] as? JsonArray ?: return emptyList()
            if (arr.isEmpty()) return emptyList()
            if (arr.size == 1) {
                val single = (arr[0] as? JsonPrimitive)?.contentOrNull ?: return emptyList()
                return internChainList(listOf(internLowCard(single)))
            }
            val list = ArrayList<String>(arr.size)
            for (i in 0 until arr.size) {
                val s = (arr[i] as? JsonPrimitive)?.contentOrNull ?: continue
                list.add(internLowCard(s))
            }
            return if (list.isEmpty()) emptyList() else internChainList(list)
        }

        private fun JsonObject.internedAnswers(key: String): List<String> {
            val arr = this[key] as? JsonArray ?: return emptyList()
            if (arr.isEmpty()) return emptyList()
            if (arr.size == 1) {
                val single = (arr[0] as? JsonPrimitive)?.contentOrNull ?: return emptyList()
                return listOf(internHighCard(single))
            }
            val list = ArrayList<String>(arr.size)
            for (i in 0 until arr.size) {
                val s = (arr[i] as? JsonPrimitive)?.contentOrNull ?: continue
                list.add(internHighCard(s))
            }
            return if (list.isEmpty()) emptyList() else list
        }

        private fun JsonObject.longList(key: String): List<Long> {
            val arr = this[key] as? JsonArray ?: return emptyList()
            if (arr.isEmpty()) return emptyList()
            val list = ArrayList<Long>(arr.size)
            for (i in 0 until arr.size) {
                val v = (arr[i] as? JsonPrimitive)?.longOrNull ?: continue
                list.add(v)
            }
            return if (list.isEmpty()) emptyList() else list
        }
    }
}
