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
import java.util.UUID
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Bounded in-memory ring buffer maintained inside the `:core` process to store both active
 * connections and closed request/DNS history (since Concord itself does not retain history).
 */
class ObservabilityStore(
    private var maxRequests: Int = CoreSettings.DEFAULT_HISTORY,
    private var maxDns: Int = CoreSettings.DEFAULT_HISTORY,
    private val maxExportRecords: Int = DEFAULT_MAX_EXPORT_RECORDS,
    val instanceId: String = UUID.randomUUID().toString(),
) {
    private val rwLock = ReentrantReadWriteLock(true)

    // Active connections keyed by Concord's monotonic connection id.
    private val active = LinkedHashMap<Long, RequestRecord>()

    // Last timestamp (ms) we observed a traffic counter sample for each active connection.
    private val lastCounterSampleMs = HashMap<Long, Long>()

    // Closed historical requests ordered oldest -> newest, capped at maxRequests.
    private val closedHistory = ArrayDeque<RequestRecord>()

    // Bounded raw closed-connection ring buffer for incremental export (unfolded).
    // Empty and unused when exportEnabledFlag is false.
    private val exportBuffer = ArrayDeque<ExportConnectionRecord>()
    private val exportStreamGaps = ArrayDeque<ExportStreamGap>()
    private var exportSeq: Long = 0L
    private var evictedThroughSeq: Long = 0L
    private var exportEverEnabled: Boolean = false

    @Volatile
    private var exportEnabledFlag: Boolean = false

    // Bounded alias index for closed REJECT-DROP entries merged into a newer representative id:
    // oldId -> currentRepresentativeId, plus reverse mapping for O(k) cleanup on eviction/clear.
    private val mergedIntoId = HashMap<Long, Long>()
    private val mergedAliasesByTarget = HashMap<Long, ArrayDeque<Long>>()

    // DNS query entries ordered oldest -> newest, capped at maxDns.
    private val dnsHistory = ArrayDeque<DnsRecord>()

    // Unbounded session counters + 60s rolling storm detector per policy / host / app.
    private val policyStats = PolicyStatsTracker()

    data class ExportConnectionRecord(
        val seq: Long,
        val record: RequestRecord,
    )

    private data class ExportStreamGap(
        val afterSeq: Long,
        val droppedCount: Long,
        val reason: String,
    )

    data class ExportConnectionsPage(
        val instanceId: String,
        val cursor: Long,
        val nextCursor: Long,
        val hasMore: Boolean,
        val gap: Boolean,
        val gapReason: String?,
        val droppedCount: Long,
        val oldestSeq: Long?,
        val latestSeq: Long,
        val bufferedCount: Int,
        val bufferCapacity: Int,
        val items: List<ExportConnectionRecord>,
    )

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

    fun resetPolicyStats(): Counts = rwLock.write {
        policyStats.reset()
        changedLocked(statsChanged = true)
    }

    fun isExportEnabled(): Boolean = exportEnabledFlag

    fun setExportEnabled(enabled: Boolean) {
        if (exportEnabledFlag == enabled) return
        rwLock.write {
            if (exportEnabledFlag == enabled) return@write
            exportEnabledFlag = enabled
            if (enabled) {
                exportEverEnabled = true
            } else {
                if (exportBuffer.isNotEmpty()) {
                    evictedThroughSeq = maxOf(evictedThroughSeq, exportBuffer.last().seq)
                    exportBuffer.clear()
                }
                exportStreamGaps.clear()
            }
        }
    }

    fun recordExportStreamGap(droppedCount: Long, reason: String = "stream_dropped") {
        if (!exportEnabledFlag) return
        rwLock.write {
            if (!exportEnabledFlag) return@write
            val safeDropped = droppedCount.coerceAtLeast(1L)
            exportStreamGaps.addLast(ExportStreamGap(afterSeq = exportSeq, droppedCount = safeDropped, reason = reason))
            while (exportStreamGaps.size > MAX_EXPORT_STREAM_GAPS) {
                exportStreamGaps.removeFirst()
            }
        }
    }

    fun exportClosedConnections(
        cursor: Long = 0L,
        limit: Int = DEFAULT_EXPORT_LIMIT,
        expectedInstanceId: String? = null,
    ): ExportConnectionsPage = rwLock.read {
        val safeCursor = cursor.coerceAtLeast(0L)
        val safeLimit = limit.coerceIn(1, MAX_EXPORT_LIMIT)

        var gap = false
        var gapReason: String? = null
        var droppedCount = 0L
        var effectiveCursor = safeCursor

        val instanceChanged = !expectedInstanceId.isNullOrBlank() && expectedInstanceId != instanceId
        if (instanceChanged) {
            gap = true
            gapReason = "instance_changed"
            effectiveCursor = 0L
            droppedCount = evictedThroughSeq
        } else if (safeCursor > exportSeq) {
            gap = true
            gapReason = "cursor_ahead"
            effectiveCursor = 0L
            droppedCount = evictedThroughSeq
        } else if (safeCursor < evictedThroughSeq) {
            gap = true
            gapReason = "cursor_expired"
            droppedCount = evictedThroughSeq - safeCursor
            effectiveCursor = evictedThroughSeq
        }

        // Binary search for first buffered entry with seq > effectiveCursor.
        var lo = 0
        var hi = exportBuffer.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (exportBuffer[mid].seq <= effectiveCursor) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        val startIdx = lo
        val endIdx = minOf(startIdx + safeLimit, exportBuffer.size)
        val pageItems = if (startIdx < endIdx) {
            ArrayList<ExportConnectionRecord>(endIdx - startIdx).apply {
                for (i in startIdx until endIdx) {
                    add(exportBuffer[i])
                }
            }
        } else {
            emptyList()
        }
        val hasMore = endIdx < exportBuffer.size
        val nextCursor = when {
            pageItems.isNotEmpty() -> pageItems.last().seq
            gap -> exportSeq
            else -> effectiveCursor
        }

        // Include any upstream watch-stream drops strictly crossed by this page.
        val streamGapStart = if (instanceChanged || safeCursor > exportSeq) 0L else safeCursor
        for (sg in exportStreamGaps) {
            if (sg.afterSeq in streamGapStart until nextCursor) {
                gap = true
                if (gapReason == null) gapReason = sg.reason
                droppedCount += sg.droppedCount
            }
        }

        ExportConnectionsPage(
            instanceId = instanceId,
            cursor = safeCursor,
            nextCursor = nextCursor,
            hasMore = hasMore,
            gap = gap,
            gapReason = gapReason,
            droppedCount = droppedCount,
            oldestSeq = exportBuffer.firstOrNull()?.seq,
            latestSeq = exportSeq,
            bufferedCount = exportBuffer.size,
            bufferCapacity = maxExportRecords,
            items = pageItems,
        )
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
            policyStats.recordClosed(closedRecord)
            appendExportLocked(closedRecord)
            appendClosedLocked(closedRecord)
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
        val result = applyConnectionDeltaLocked(deltaObj, now)
        if (result.anyClosed) {
            evictClosedLocked()
        }
        if (result.mutated) {
            changedLocked(requestsChanged = true, statsChanged = true)
        } else {
            countsLocked()
        }
    }

    /**
     * Applies a batch of `connection.watch` delta events under a single write lock, single clock
     * sample, and single eviction pass. Only increments revisions if at least one active/closed
     * record or traffic counter actually changed.
     */
    fun applyConnectionDeltas(events: List<JsonElement>): Counts {
        if (events.isEmpty()) return counts()
        return rwLock.write {
            val now = System.currentTimeMillis()
            var mutated = false
            var anyClosed = false
            var reusableEnded: HashMap<Long, ConnectionEndInfo>? = null
            for (elem in events) {
                val deltaObj = elem as? JsonObject ?: continue
                if (deltaObj["ended"] is JsonArray) {
                    if (reusableEnded == null) {
                        reusableEnded = HashMap()
                    } else {
                        reusableEnded.clear()
                    }
                }
                val r = applyConnectionDeltaLocked(deltaObj, now, reusableEnded)
                if (r.mutated) mutated = true
                if (r.anyClosed) anyClosed = true
            }
            if (anyClosed) {
                evictClosedLocked()
            }
            if (mutated) {
                changedLocked(requestsChanged = true, statsChanged = true)
            } else {
                countsLocked()
            }
        }
    }

    private data class DeltaApplyResult(val mutated: Boolean, val anyClosed: Boolean)

    private fun applyConnectionDeltaLocked(
        deltaObj: JsonObject,
        now: Long,
        reusableEnded: HashMap<Long, ConnectionEndInfo>? = null,
    ): DeltaApplyResult {
        var mutated = false
        var anyClosed = false

        val opened = deltaObj["opened"] as? JsonArray
        if (opened != null) {
            for (elem in opened) {
                val obj = elem as? JsonObject ?: continue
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
                mutated = true
            }
        }

        val counters = deltaObj["counters"] as? JsonArray
        if (counters != null) {
            for (elem in counters) {
                val obj = elem as? JsonObject ?: continue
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
                mutated = true
            }
        }

        val ended = deltaObj["ended"] as? JsonArray
        var endedSynCountById: HashMap<Long, Int>? = null
        val endedById: HashMap<Long, ConnectionEndInfo>? = if (ended != null && ended.isNotEmpty()) {
            (reusableEnded ?: HashMap(ended.size)).also { map ->
                for (elem in ended) {
                    val obj = elem as? JsonObject ?: continue
                    val id = obj.long("id") ?: continue
                    map[id] = ConnectionEndInfo(
                        reason = obj.str("reason") ?: "finished",
                        endedAt = obj.long("endedAt") ?: 0L,
                        message = obj.str("message") ?: "",
                    )
                    val synCount = obj.int("synCount")
                    if (synCount != null) {
                        (endedSynCountById ?: HashMap<Long, Int>().also { endedSynCountById = it })[id] = synCount
                    }
                }
            }
        } else {
            null
        }

        val closed = deltaObj["closed"] as? JsonArray
        if (closed != null) {
            for (elem in closed) {
                val id = elem.jsonPrimitive.longOrNull ?: continue
                val rec = active.remove(id) ?: continue
                lastCounterSampleMs.remove(id)
                val endInfo = endedById?.get(id) ?: rec.end ?: ConnectionEndInfo(
                    reason = if (rec.failure != null) "failed" else "finished",
                    endedAt = now,
                )
                val finalSynCount = endedSynCountById?.get(id) ?: rec.synCount
                val closedRecord = rec.copy(active = false, end = endInfo, synCount = finalSynCount)
                policyStats.recordClosed(closedRecord)
                appendExportLocked(closedRecord)
                appendClosedLocked(closedRecord)
                mutated = true
                anyClosed = true
            }
        }

        return DeltaApplyResult(mutated = mutated, anyClosed = anyClosed)
    }

    fun appendDnsEntries(entries: List<JsonElement>): Counts = rwLock.write {
        var added = 0
        for (elem in entries) {
            val obj = elem as? JsonObject ?: continue
            val rec = parseDnsEntry(obj) ?: continue
            dnsHistory.addLast(rec)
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
        val resolvedId = resolveMergedIdLocked(id)
        var target: RequestRecord? = active[resolvedId]
        if (target == null) {
            for (i in closedHistory.indices.reversed()) {
                val rec = closedHistory[i]
                if (rec.id == resolvedId) {
                    target = rec
                    break
                }
            }
        }
        val found = target ?: return@read null
        if (!found.isRejectDrop) return@read found

        val key = rejectDropFoldKey(found)
        val peers = ArrayList<RequestRecord>(4)
        for (rec in active.values) {
            if (rec.isRejectDrop && rejectDropFoldKey(rec) == key) {
                peers.add(rec)
            }
        }
        for (rec in closedHistory) {
            if (rec.isRejectDrop && rejectDropFoldKey(rec) == key) {
                peers.add(rec)
            }
        }
        if (peers.size <= 1) return@read found
        peers.sortByDescending { it.id }

        var currentBucket: RequestRecord? = null
        var currentContainsTarget = false
        for (rec in peers) {
            val cur = currentBucket
            if (cur == null) {
                currentBucket = rec
                currentContainsTarget = (rec.id == resolvedId)
            } else if (withinFoldWindow(cur, rec)) {
                currentBucket = mergeRejectDropRecords(cur, rec)
                if (rec.id == resolvedId) currentContainsTarget = true
            } else {
                if (currentContainsTarget) return@read cur
                currentBucket = rec
                currentContainsTarget = (rec.id == resolvedId)
            }
        }
        if (currentContainsTarget) currentBucket else found
    }

    internal fun mergedAliasCount(): Int = rwLock.read { mergedIntoId.size }

    fun getDnsByIds(ids: LongArray): List<DnsRecord> = rwLock.read {
        if (ids.isEmpty()) return emptyList()
        val wanted = ids.toHashSet()
        val found = HashMap<Long, DnsRecord>(wanted.size)
        for (i in dnsHistory.indices.reversed()) {
            val rec = dnsHistory[i]
            if (rec.id in wanted) {
                found[rec.id] = rec
                if (found.size == wanted.size) break
            }
        }
        buildList {
            for (id in ids) {
                found[id]?.let(::add)
            }
        }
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
        excludedModes: Set<RequestFilterMode> = emptySet(),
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
        val asciiNeedle = hasNeedle && isAscii(needle)
        val hasExclusions = excludedModes.isNotEmpty()
        val estimatedCapacity = if (filterMode == RequestFilterMode.ALL && !hasExclusions && !hasNeedle) {
            activeSnapshot.size + (closedSnapshot?.size ?: 0)
        } else {
            minOf(activeSnapshot.size + (closedSnapshot?.size ?: 0), 256)
        }
        val filtered = ArrayList<RequestRecord>(estimatedCapacity)
        var effectiveActiveCount = 0
        var hasRejectDrop = false
        for (rec in activeSnapshot) {
            if (rec.isEffectiveActive) effectiveActiveCount++
            if (matchesFilter(rec, filterMode, excludedModes) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                if (rec.isRejectDrop) hasRejectDrop = true
                filtered.add(rec)
            }
        }
        if (closedSnapshot != null) {
            for (rec in closedSnapshot) {
                if (matchesFilter(rec, filterMode, excludedModes) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                    if (rec.isRejectDrop) hasRejectDrop = true
                    filtered.add(rec)
                }
            }
        }
        // Newest first by id, which Concord counts up. Neither a snapshot nor the order in which
        // connections end says anything about when they began, and a row should not jump on ending.
        filtered.sortByDescending { it.id }
        val folded = if (hasRejectDrop) foldRejectDropDescending(filtered) else filtered

        val safeOffset = offset.coerceAtLeast(0).coerceAtMost(folded.size)
        val safeLimit = limit.coerceIn(1, 500)
        val end = (safeOffset + safeLimit).coerceAtMost(folded.size)
        val pageItems = if (safeOffset == 0 && end == folded.size) {
            folded
        } else {
            ArrayList(folded.subList(safeOffset, end))
        }
        return RequestPage(
            items = pageItems,
            activeCount = effectiveActiveCount,
            totalCount = folded.size,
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
        val asciiNeedle = hasNeedle && isAscii(needle)
        val reversed = ArrayList<DnsRecord>(
            if (filterMode == DnsFilterMode.ALL && !hasNeedle) dnsSnapshot.size else minOf(dnsSnapshot.size, 256),
        )
        for (i in dnsSnapshot.lastIndex downTo 0) {
            val rec = dnsSnapshot[i]
            if (matchesDnsFilterMode(rec, filterMode) && (!hasNeedle || matchesDns(rec, needle, asciiNeedle))) {
                reversed.add(rec)
            }
        }
        val safeOffset = offset.coerceAtLeast(0).coerceAtMost(reversed.size)
        val safeLimit = limit.coerceIn(1, 500)
        val end = (safeOffset + safeLimit).coerceAtMost(reversed.size)
        val pageItems = if (safeOffset == 0 && end == reversed.size) {
            reversed
        } else {
            ArrayList(reversed.subList(safeOffset, end))
        }
        return DnsPage(
            items = pageItems,
            totalCount = reversed.size,
        )
    }

    fun clearHistory(): Counts = rwLock.write {
        closedHistory.clear()
        mergedIntoId.clear()
        mergedAliasesByTarget.clear()
        dnsHistory.clear()
        changedLocked(requestsChanged = true, dnsChanged = true)
    }

    private data class RejectDropFoldKey(
        val process: String,
        val network: String,
        val host: String,
        val port: Int,
        val exitNode: String,
    )

    private fun rejectDropFoldKey(rec: RequestRecord): RejectDropFoldKey {
        val appKey = rec.process?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: rec.uid?.let { "uid:$it" }.orEmpty()
        return RejectDropFoldKey(
            process = appKey,
            network = rec.network.trim().lowercase(),
            host = rec.displayHost.trim().lowercase(),
            port = rec.destinationPort,
            exitNode = rec.exitNode.uppercase(),
        )
    }

    private fun foldAnchorMs(rec: RequestRecord): Long =
        rec.beganMs.takeIf { it > 0L } ?: rec.end?.endedAt?.takeIf { it > 0L } ?: 0L

    private fun bucketStartMs(rec: RequestRecord): Long {
        val anchor = foldAnchorMs(rec)
        val since = rec.collapsedSinceMs
        return when {
            since > 0L && anchor > 0L -> minOf(since, anchor)
            since > 0L -> since
            else -> anchor
        }
    }

    private fun withinFoldWindow(a: RequestRecord, b: RequestRecord): Boolean {
        val startA = bucketStartMs(a)
        val startB = bucketStartMs(b)
        val minStart = when {
            startA > 0L && startB > 0L -> minOf(startA, startB)
            startA > 0L -> startA
            startB > 0L -> startB
            else -> return true
        }
        val maxEnd = maxOf(foldAnchorMs(a), foldAnchorMs(b), startA, startB)
        return maxEnd - minStart <= REJECT_DROP_FOLD_WINDOW_MS
    }

    private fun mergeRejectDropRecords(first: RequestRecord, second: RequestRecord): RequestRecord {
        val anyActive = first.active || second.active
        val representative = when {
            first.active && !second.active -> first
            second.active && !first.active -> second
            second.id >= first.id -> second
            else -> first
        }
        val other = if (representative === first) second else first
        val startFirst = bucketStartMs(first)
        val startSecond = bucketStartMs(second)
        val mergedSinceMs = when {
            startFirst > 0L && startSecond > 0L -> minOf(startFirst, startSecond)
            startFirst > 0L -> startFirst
            else -> startSecond
        }
        return representative.copy(
            active = anyActive,
            end = if (anyActive) null else representative.end ?: other.end,
            upload = first.upload + second.upload,
            download = first.download + second.download,
            collapsedCount = first.collapsedCount.coerceAtLeast(1) + second.collapsedCount.coerceAtLeast(1),
            collapsedSinceMs = mergedSinceMs,
            synCount = when {
                first.synCount != null || second.synCount != null ->
                    (first.synCount ?: 0) + (second.synCount ?: 0)
                else -> null
            },
        )
    }

    private fun resolveMergedIdLocked(id: Long): Long {
        var cur = id
        var hops = 0
        while (hops < MAX_ALIAS_RESOLVE_HOPS) {
            val next = mergedIntoId[cur] ?: break
            if (next == cur) break
            cur = next
            hops++
        }
        return cur
    }

    private fun recordMergedAliasLocked(fromId: Long, toId: Long) {
        if (fromId == toId) return
        val targetAliases = mergedAliasesByTarget.getOrPut(toId) { ArrayDeque() }
        val transferred = mergedAliasesByTarget.remove(fromId)
        if (transferred != null) {
            for (oldId in transferred) {
                if (oldId != toId) {
                    mergedIntoId[oldId] = toId
                    targetAliases.addLast(oldId)
                }
            }
        }
        mergedIntoId[fromId] = toId
        targetAliases.addLast(fromId)
        while (targetAliases.size > MAX_ALIASES_PER_BUCKET) {
            val dropped = targetAliases.removeFirst()
            mergedIntoId.remove(dropped)
        }
    }

    private fun clearMergedAliasesForLocked(representativeId: Long) {
        val aliases = mergedAliasesByTarget.remove(representativeId) ?: return
        for (oldId in aliases) {
            mergedIntoId.remove(oldId)
        }
    }

    private fun appendExportLocked(closedRecord: RequestRecord) {
        if (!exportEnabledFlag) {
            if (exportEverEnabled) {
                exportSeq++
                evictedThroughSeq = exportSeq
            }
            return
        }
        val cap = maxExportRecords.coerceAtLeast(1)
        val seq = ++exportSeq
        exportBuffer.addLast(ExportConnectionRecord(seq = seq, record = closedRecord))
        while (exportBuffer.size > cap) {
            val evicted = exportBuffer.removeFirst()
            evictedThroughSeq = maxOf(evictedThroughSeq, evicted.seq)
        }
        while (exportStreamGaps.isNotEmpty() && exportStreamGaps.first().afterSeq < evictedThroughSeq) {
            exportStreamGaps.removeFirst()
        }
    }

    private fun appendClosedLocked(closedRecord: RequestRecord) {
        if (!closedRecord.isRejectDrop) {
            closedHistory.addLast(closedRecord)
            return
        }
        val key = rejectDropFoldKey(closedRecord)
        for (i in closedHistory.lastIndex downTo 0) {
            val existing = closedHistory[i]
            if (!existing.isRejectDrop) continue
            if (rejectDropFoldKey(existing) != key) continue
            if (withinFoldWindow(existing, closedRecord)) {
                val merged = mergeRejectDropRecords(existing, closedRecord)
                val loserId = if (merged.id == existing.id) closedRecord.id else existing.id
                closedHistory.removeAt(i)
                closedHistory.addLast(merged)
                recordMergedAliasLocked(fromId = loserId, toId = merged.id)
                return
            }
            break
        }
        closedHistory.addLast(closedRecord)
    }

    private fun foldRejectDropDescending(sortedDesc: List<RequestRecord>): ArrayList<RequestRecord> {
        val result = ArrayList<RequestRecord>(sortedDesc.size)
        var latestBucketByKey: HashMap<RejectDropFoldKey, Int>? = null
        for (rec in sortedDesc) {
            if (!rec.isRejectDrop) {
                result.add(rec)
                continue
            }
            val map = latestBucketByKey ?: HashMap<RejectDropFoldKey, Int>().also { latestBucketByKey = it }
            val key = rejectDropFoldKey(rec)
            val existingIdx = map[key]
            if (existingIdx != null) {
                val existing = result[existingIdx]
                if (withinFoldWindow(existing, rec)) {
                    result[existingIdx] = mergeRejectDropRecords(existing, rec)
                    continue
                }
            }
            map[key] = result.size
            result.add(rec)
        }
        return result
    }

    private fun evictDnsLocked() {
        while (dnsHistory.size > maxDns) dnsHistory.removeFirst()
    }

    private fun evictClosedLocked() {
        var nonDroppingActive = 0
        var activeDroppingKeys: HashSet<RejectDropFoldKey>? = null
        for (rec in active.values) {
            if (rec.isDropping) {
                val keys = activeDroppingKeys ?: HashSet<RejectDropFoldKey>().also { activeDroppingKeys = it }
                keys.add(rejectDropFoldKey(rec))
            } else {
                nonDroppingActive++
            }
        }
        val effectiveActiveSlots = nonDroppingActive + (activeDroppingKeys?.size ?: 0)
        val allowedClosed = (maxRequests - effectiveActiveSlots).coerceAtLeast(0)
        while (closedHistory.size > allowedClosed) {
            val evicted = closedHistory.removeFirst()
            clearMergedAliasesForLocked(evicted.id)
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

    private fun matchesFilter(
        rec: RequestRecord,
        mode: RequestFilterMode,
        excludedModes: Set<RequestFilterMode>,
    ): Boolean {
        if (!matchesFilterMode(rec, mode)) return false
        if (excludedModes.isNotEmpty()) {
            for (ex in excludedModes) {
                if (ex != RequestFilterMode.ALL && matchesFilterMode(rec, ex)) return false
            }
        }
        return true
    }

    private fun matchesFilterMode(rec: RequestRecord, mode: RequestFilterMode): Boolean =
        when (mode) {
            RequestFilterMode.ALL -> true
            RequestFilterMode.ACTIVE -> rec.isEffectiveActive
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

    private fun matchesRequest(rec: RequestRecord, needleLower: String, asciiNeedle: Boolean): Boolean {
        if (rec.displayHost.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.host?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        if (rec.sniffHost?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        if (rec.destinationIp?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        if (rec.process?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        if (rec.rule.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.rulePayload.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.chains.any { it.containsIgnoreCaseFast(needleLower, asciiNeedle) }) return true
        if (rec.failure?.kind?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        if (rec.failure?.message?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        if (rec.end?.reason?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        if (rec.end?.message?.containsIgnoreCaseFast(needleLower, asciiNeedle) == true) return true
        return false
    }

    private fun matchesDns(rec: DnsRecord, needleLower: String, asciiNeedle: Boolean): Boolean {
        if (rec.domain.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.qtype.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.initiator.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.upstream.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.rcode.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.error.containsIgnoreCaseFast(needleLower, asciiNeedle)) return true
        if (rec.answers.any { it.containsIgnoreCaseFast(needleLower, asciiNeedle) }) return true
        return false
    }

    private fun isAscii(s: String): Boolean {
        for (i in s.indices) {
            if (s[i].code >= 128) return false
        }
        return true
    }

    private fun String.containsIgnoreCaseFast(needleLower: String, asciiNeedle: Boolean): Boolean {
        if (!asciiNeedle) return contains(needleLower, ignoreCase = true)
        val nLen = needleLower.length
        val maxStart = length - nLen
        if (maxStart < 0) return false
        val first = needleLower[0]
        val firstUpper = if (first in 'a'..'z') (first.code - 32).toChar() else first
        var i = 0
        while (i <= maxStart) {
            val c0 = this[i]
            if (c0 == first || c0 == firstUpper) {
                var j = 1
                while (j < nLen) {
                    val hc = this[i + j]
                    val nc = needleLower[j]
                    if (hc != nc && !(nc in 'a'..'z' && hc.code == nc.code - 32)) break
                    j++
                }
                if (j == nLen) return true
            }
            i++
        }
        return false
    }

    companion object {
        const val REJECT_DROP_FOLD_WINDOW_MS: Long = 300_000L
        const val DEFAULT_MAX_EXPORT_RECORDS: Int = 4096
        const val DEFAULT_EXPORT_LIMIT: Int = 200
        const val MAX_EXPORT_LIMIT: Int = 1000
        private const val MAX_EXPORT_STREAM_GAPS: Int = 64
        private const val MAX_ALIAS_RESOLVE_HOPS: Int = 16
        private const val MAX_ALIASES_PER_BUCKET: Int = 512

        fun parseConnectionInfo(obj: JsonObject, isActive: Boolean): RequestRecord? {
            val id = obj.long("id") ?: return null
            val failureObj = obj["failure"] as? JsonObject
            val failure = failureObj?.let {
                ConnectionFailureInfo(
                    kind = it.str("kind") ?: "other",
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
                network = obj.str("network") ?: "tcp",
                sourceIp = obj.str("sourceIp") ?: "",
                sourcePort = obj.int("sourcePort") ?: 0,
                destinationIp = obj.str("destinationIp"),
                destinationPort = obj.int("destinationPort") ?: 0,
                host = obj.str("host"),
                sniffHost = obj.str("sniffHost"),
                inboundType = obj.str("inboundType") ?: "tun",
                dnsMode = obj.str("dnsMode"),
                uid = obj.int("uid"),
                process = obj.str("process"),
                chains = obj.stringList("chains"),
                providerChains = obj.stringList("providerChains"),
                rule = obj.str("rule") ?: "",
                rulePayload = obj.str("rulePayload") ?: "",
                ruleIndex = obj.int("ruleIndex"),
                upload = obj.long("upload") ?: 0L,
                download = obj.long("download") ?: 0L,
                mitm = obj.bool("mitm") ?: false,
                mitmRefused = obj.bool("mitmRefused") ?: false,
                active = isActive,
                timing = timing,
                failure = failure,
                dnsQueries = obj.longList("dnsQueries"),
                interceptMode = obj.str("interceptMode"),
                synCount = obj.int("synCount"),
            )
        }

        fun parseDnsEntry(obj: JsonObject): DnsRecord? {
            val domain = obj.str("domain") ?: return null
            return DnsRecord(
                id = obj.long("id") ?: 0L,
                domain = domain,
                qtype = obj.str("type") ?: "A",
                initiator = obj.str("initiator") ?: "app",
                upstream = obj.str("upstream") ?: "",
                cached = obj.bool("cached") ?: false,
                answers = obj.stringList("answers"),
                rcode = obj.str("rcode") ?: "",
                error = obj.str("error") ?: "",
                delayMs = obj.long("delay") ?: 0L,
                timeMs = obj.long("time") ?: 0L,
            )
        }

        private fun JsonObject.str(key: String): String? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.content
            }

        private fun JsonObject.int(key: String): Int? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.intOrNull
            }

        private fun JsonObject.long(key: String): Long? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.longOrNull
            }

        private fun JsonObject.bool(key: String): Boolean? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.booleanOrNull
            }

        private fun JsonObject.stringList(key: String): List<String> =
            (this[key] as? JsonArray)?.mapNotNull {
                runCatching { it.jsonPrimitive.content }.getOrNull()
            } ?: emptyList()

        private fun JsonObject.longList(key: String): List<Long> =
            (this[key] as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()
    }
}
