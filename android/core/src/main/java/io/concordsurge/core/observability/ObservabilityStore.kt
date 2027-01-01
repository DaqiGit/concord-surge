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
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val rwLock = ReentrantReadWriteLock(true)

    // Active connections keyed by Concord's monotonic connection id.
    private val active = LinkedHashMap<Long, RequestRecord>()

    // Last timestamp (ms) we observed a traffic counter sample for each active connection.
    private val lastCounterSampleMs = HashMap<Long, Long>()

    private data class HandoffDedupEntry(val timestampMs: Long, val expiresAtMs: Long)

    // Bounded dedup maps for subscription handoff overlap + post-handoff retention (covering
    // delayed 1000 ms background batches). Keyed by (id -> beganMs/timeMs) so restarted IDs with
    // different timestamps never collide; cleared immediately on onWatchSessionReset().
    private var handoffOverlapDepth: Int = 0
    private var handoffDedupRetainUntilMs: Long = 0L
    private var handoffClosedById: LinkedHashMap<Long, HandoffDedupEntry>? = null
    private var handoffSeenDnsById: LinkedHashMap<Long, HandoffDedupEntry>? = null

    private class ClosedNode(
        var record: RequestRecord,
        val foldKey: RejectDropFoldKey?,
        var prev: ClosedNode? = null,
        var next: ClosedNode? = null,
    )

    // Closed historical requests ordered oldest -> newest in an intrusive doubly-linked list,
    // capped at maxRequests, paired with O(1) key -> latest REJECT-DROP node index.
    private var closedHead: ClosedNode? = null
    private var closedTail: ClosedNode? = null
    private var closedCount: Int = 0
    private val latestRejectDropByKey = HashMap<RejectDropFoldKey, ClosedNode>()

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
    private val policyStats = PolicyStatsTracker(clockMs)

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

    fun closedRecords(): List<RequestRecord> = rwLock.read { copyClosedRecordsLocked() }

    fun policyStatsSnapshot(includeDetails: Boolean = true): PolicyStatsSnapshot {
        val activeSnapshot: ArrayList<RequestRecord>
        val rawStats: PolicyStatsTracker.RawSnapshot
        rwLock.read {
            activeSnapshot = ArrayList(active.values)
            rawStats = policyStats.captureSnapshotState(includeDetails = includeDetails)
        }
        return PolicyStatsTracker.materializeSnapshot(rawStats, activeSnapshot)
    }

    fun policyStatsSummary(): PolicyStatsSnapshot = policyStatsSnapshot(includeDetails = false)

    internal fun compactIdlePolicyStats(nowSec: Long = clockMs() / 1000L) = rwLock.write {
        policyStats.compactIdle(nowSec)
    }

    internal fun rejectDropIndexSize(): Int = rwLock.read { latestRejectDropByKey.size }

    /** Activates or nests overlap deduplication while old and new watch streams coexist, preserving prior unexpired entries. */
    internal fun beginWatchHandoffOverlap() = rwLock.write {
        val now = clockMs()
        pruneExpiredHandoffDedupLocked(now)
        handoffOverlapDepth++
        if (handoffClosedById == null) handoffClosedById = LinkedHashMap()
        if (handoffSeenDnsById == null) handoffSeenDnsById = LinkedHashMap()
    }

    /**
     * Ends active overlap recording and optionally retains existing dedup entries for [retainMs]
     * so delayed background batches (e.g. 1000 ms `maxBatchMs`) delivered after old-stream cancel
     * are still deduplicated. Pass `retainMs = 0L` when no stream switch occurred.
     */
    internal fun endWatchHandoffOverlap(retainMs: Long = DEFAULT_HANDOFF_DEDUP_RETAIN_MS) = rwLock.write {
        if (handoffOverlapDepth > 0) handoffOverlapDepth--
        val now = clockMs()
        if (retainMs > 0L) {
            val retainUntil = now + retainMs
            if (retainUntil > handoffDedupRetainUntilMs) {
                handoffDedupRetainUntilMs = retainUntil
            }
        }
        pruneExpiredHandoffDedupLocked(now)
        if (handoffOverlapDepth == 0 &&
            (handoffDedupRetainUntilMs <= now || ((handoffClosedById?.isEmpty() != false) && (handoffSeenDnsById?.isEmpty() != false)))
        ) {
            handoffClosedById = null
            handoffSeenDnsById = null
            if (handoffDedupRetainUntilMs <= now) {
                handoffDedupRetainUntilMs = 0L
            }
        }
    }

    /** Clears transient handoff overlap and retained dedup state immediately on RPC session reset. */
    internal fun onWatchSessionReset() = rwLock.write {
        handoffOverlapDepth = 0
        handoffDedupRetainUntilMs = 0L
        handoffClosedById = null
        handoffSeenDnsById = null
    }

    internal fun isWatchHandoffOverlapActive(): Boolean = rwLock.read { handoffOverlapDepth > 0 }

    internal fun handoffDedupEntryCount(): Int = rwLock.write {
        pruneExpiredHandoffDedupLocked(clockMs())
        (handoffClosedById?.size ?: 0) + (handoffSeenDnsById?.size ?: 0)
    }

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
            recordExportStreamGapLocked(droppedCount, reason)
        }
    }

    private fun recordExportStreamGapLocked(droppedCount: Long, reason: String) {
        if (!exportEnabledFlag) return
        val safeDropped = droppedCount.coerceAtLeast(1L)
        exportStreamGaps.addLast(ExportStreamGap(afterSeq = exportSeq, droppedCount = safeDropped, reason = reason))
        while (exportStreamGaps.size > MAX_EXPORT_STREAM_GAPS) {
            exportStreamGaps.removeFirst()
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
        applyConnectionSnapshotLocked(snapshot, closeMissing = true).first
    }

    /**
     * Applies a snapshot from a newly opened overlapping `connection.watch` subscription without
     * prematurely closing connections whose final `closed` event may still be buffered on the
     * outgoing subscription. Returns updated counts plus active IDs absent from the snapshot.
     */
    internal fun applyConnectionSnapshotHandoff(snapshot: JsonElement?): Pair<Counts, Set<Long>> = rwLock.write {
        applyConnectionSnapshotLocked(snapshot, closeMissing = false)
    }

    /**
     * Closes any active connections that were absent from the handoff snapshot and still did not
     * receive a `closed` delta after the old subscription flushed and closed. Records an explicit
     * export gap whenever synthetic closure is needed because true final counters/end time could
     * not be confirmed from the old stream.
     */
    internal fun reconcileMissingAfterHandoff(candidateIds: Set<Long>): Counts {
        if (candidateIds.isEmpty()) return counts()
        return rwLock.write {
            val now = clockMs()
            var closedAny = false
            for (id in candidateIds) {
                val record = active[id] ?: continue
                if (isClosedDuringOverlapLocked(id, record.beganMs)) continue
                active.remove(id)
                lastCounterSampleMs.remove(id)
                recordClosedDuringOverlapLocked(id, record.beganMs)
                val closedRecord = record.copy(active = false, end = record.end ?: ConnectionEndInfo(endedAt = now))
                policyStats.recordClosed(closedRecord, alreadyOpened = true)
                recordExportStreamGapLocked(1L, reason = "handoff_incomplete")
                appendExportLocked(closedRecord)
                appendClosedLocked(closedRecord)
                closedAny = true
            }
            if (closedAny) {
                evictClosedLocked()
                changedLocked(requestsChanged = true, statsChanged = true)
            } else {
                countsLocked()
            }
        }
    }

    private fun applyConnectionSnapshotLocked(
        snapshot: JsonElement?,
        closeMissing: Boolean,
    ): Pair<Counts, Set<Long>> {
        val previous = LinkedHashMap(active)
        val snapshotIds = HashSet<Long>()
        if (closeMissing) {
            active.clear()
        }
        val now = clockMs()
        val connections = (snapshot as? JsonObject)?.get("connections") as? JsonArray
        if (connections != null) {
            for (item in connections) {
                val obj = item as? JsonObject ?: continue
                val record = parseConnectionInfo(obj, isActive = true) ?: continue
                if (isClosedDuringOverlapLocked(record.id, record.beganMs)) continue
                snapshotIds.add(record.id)
                val prev = previous[record.id]
                if (prev != null && isSameConnection(prev, record)) {
                    val mergedUp = maxOf(prev.upload, record.upload)
                    val mergedDown = maxOf(prev.download, record.download)
                    val mergedRecord = if (mergedUp != record.upload || mergedDown != record.download) {
                        record.copy(upload = mergedUp, download = mergedDown)
                    } else {
                        record
                    }
                    active[record.id] = mergedRecord
                    val deltaUp = (mergedUp - prev.upload).coerceAtLeast(0L)
                    val deltaDown = (mergedDown - prev.download).coerceAtLeast(0L)
                    val prevAt = lastCounterSampleMs[record.id] ?: prev.beganMs.takeIf { it > 0L } ?: now
                    if (deltaUp > 0L || deltaDown > 0L) {
                        policyStats.recordTrafficDelta(
                            mergedRecord,
                            deltaUp,
                            deltaDown,
                            (now - prevAt).coerceAtLeast(1_000L),
                            prevAt,
                        )
                        lastCounterSampleMs[record.id] = now
                    } else if (record.id !in lastCounterSampleMs) {
                        lastCounterSampleMs[record.id] = prevAt
                    }
                } else {
                    if (prev != null) {
                        // Same numeric ID but different start time: close previous connection cleanly
                        // without merging traffic into the new connection.
                        lastCounterSampleMs.remove(prev.id)
                        val closedPrev = prev.copy(active = false, end = prev.end ?: ConnectionEndInfo(endedAt = now))
                        policyStats.recordClosed(closedPrev, alreadyOpened = true)
                        appendExportLocked(closedPrev)
                        appendClosedLocked(closedPrev)
                    }
                    active[record.id] = record
                    policyStats.recordOpened(record)
                    val began = record.beganMs.takeIf { it > 0L } ?: now
                    if (record.upload > 0L || record.download > 0L) {
                        policyStats.recordTrafficDelta(
                            record,
                            record.upload,
                            record.download,
                            (now - began).coerceAtLeast(1_000L),
                            began,
                        )
                        lastCounterSampleMs[record.id] = now
                    } else {
                        lastCounterSampleMs[record.id] = began
                    }
                }
            }
        }
        val missingIds = LinkedHashSet<Long>()
        // Connections that ended while nobody was subscribed belong in the history.
        for ((id, record) in previous) {
            if (id in snapshotIds) continue
            if (closeMissing) {
                if (isClosedDuringOverlapLocked(id, record.beganMs)) continue
                lastCounterSampleMs.remove(id)
                recordClosedDuringOverlapLocked(id, record.beganMs)
                val closedRecord = record.copy(active = false, end = record.end ?: ConnectionEndInfo(endedAt = now))
                policyStats.recordClosed(closedRecord, alreadyOpened = true)
                appendExportLocked(closedRecord)
                appendClosedLocked(closedRecord)
            } else if (id in active) {
                missingIds.add(id)
            }
        }
        if (closeMissing) {
            evictClosedLocked()
        }
        return changedLocked(requestsChanged = true, statsChanged = true) to missingIds
    }

    /**
     * Applies a Concord `ConnectionDelta` following the exact ordering contract in `schema/api.json`:
     * 1. `opened` (replaces existing entry if repeated)
     * 2. `counters` (updates upload/download totals)
     * 3. `ended` (attaches end reason / timestamp / message)
     * 4. `closed` (moves entry from active table into bounded history ring buffer)
     */
    fun applyConnectionDelta(deltaObj: JsonObject): Counts = rwLock.write {
        val now = clockMs()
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
            val now = clockMs()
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
                if (isClosedDuringOverlapLocked(rec.id, rec.beganMs)) continue
                val prev = active[rec.id]
                if (prev != null && isSameConnection(prev, rec)) {
                    val mergedUp = maxOf(prev.upload, rec.upload)
                    val mergedDown = maxOf(prev.download, rec.download)
                    val merged = if (mergedUp != rec.upload || mergedDown != rec.download) {
                        rec.copy(upload = mergedUp, download = mergedDown)
                    } else {
                        rec
                    }
                    active[rec.id] = merged
                    val deltaUp = (mergedUp - prev.upload).coerceAtLeast(0L)
                    val deltaDown = (mergedDown - prev.download).coerceAtLeast(0L)
                    val prevAt = lastCounterSampleMs[rec.id] ?: prev.beganMs.takeIf { it > 0L } ?: now
                    if (deltaUp > 0L || deltaDown > 0L) {
                        policyStats.recordTrafficDelta(merged, deltaUp, deltaDown, (now - prevAt).coerceAtLeast(1_000L), prevAt)
                        lastCounterSampleMs[rec.id] = now
                    } else if (rec.id !in lastCounterSampleMs) {
                        lastCounterSampleMs[rec.id] = prevAt
                    }
                } else {
                    if (prev != null) {
                        // Same numeric ID with different start time: finalize old connection instead of merging.
                        lastCounterSampleMs.remove(prev.id)
                        val closedPrev = prev.copy(active = false, end = prev.end ?: ConnectionEndInfo(endedAt = now))
                        policyStats.recordClosed(closedPrev, alreadyOpened = true)
                        appendExportLocked(closedPrev)
                        appendClosedLocked(closedPrev)
                        anyClosed = true
                    }
                    active[rec.id] = rec
                    val began = rec.beganMs.takeIf { it > 0L } ?: now
                    lastCounterSampleMs[rec.id] = began
                    policyStats.recordOpened(rec)
                    if (rec.upload > 0L || rec.download > 0L) {
                        val elapsed = (now - began).coerceAtLeast(1_000L)
                        policyStats.recordTrafficDelta(rec, rec.upload, rec.download, elapsed, began)
                        lastCounterSampleMs[rec.id] = now
                    }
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
                val newUp = maxOf(existing.upload, up)
                val newDown = maxOf(existing.download, down)
                if (newUp == existing.upload && newDown == existing.download) continue
                val deltaUp = (newUp - existing.upload).coerceAtLeast(0L)
                val deltaDown = (newDown - existing.download).coerceAtLeast(0L)
                val prevAt = lastCounterSampleMs[id] ?: existing.beganMs.takeIf { it > 0L } ?: now
                val elapsedMs = (now - prevAt).coerceAtLeast(1_000L)
                val updated = existing.copy(upload = newUp, download = newDown)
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
                recordClosedDuringOverlapLocked(id, rec.beganMs)
                val endInfo = endedById?.get(id) ?: rec.end ?: ConnectionEndInfo(
                    reason = if (rec.failure != null) "failed" else "finished",
                    endedAt = now,
                )
                val finalSynCount = endedSynCountById?.get(id) ?: rec.synCount
                val closedRecord = rec.copy(active = false, end = endInfo, synCount = finalSynCount)
                policyStats.recordClosed(closedRecord, alreadyOpened = true)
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
            if (rec.id > 0L && !acceptDnsDuringHandoffLocked(rec.id, rec.timeMs)) continue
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
            target = findClosedByIdReversedLocked(resolvedId)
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
        var node = closedHead
        while (node != null) {
            if (node.foldKey == key) {
                peers.add(node.record)
            }
            node = node.next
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
            closedSnapshot = if (filterMode == RequestFilterMode.ACTIVE) null else copyClosedRecordsLocked()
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
        closedHead = null
        closedTail = null
        closedCount = 0
        latestRejectDropByKey.clear()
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

    private fun isSameConnection(a: RequestRecord, b: RequestRecord): Boolean =
        a.id == b.id && a.beganMs == b.beganMs

    private fun pruneExpiredHandoffDedupLocked(now: Long) {
        if (handoffOverlapDepth == 0 && (handoffDedupRetainUntilMs <= now || handoffDedupRetainUntilMs - now > MAX_HANDOFF_DEDUP_RETAIN_MS)) {
            handoffClosedById = null
            handoffSeenDnsById = null
            handoffDedupRetainUntilMs = 0L
            return
        }
        pruneDedupMapLocked(handoffClosedById, now)
        pruneDedupMapLocked(handoffSeenDnsById, now)
    }

    private fun pruneDedupMapLocked(map: LinkedHashMap<Long, HandoffDedupEntry>?, now: Long) {
        if (map == null || map.isEmpty()) return
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value
            if (entry.expiresAtMs <= now || entry.expiresAtMs - now > MAX_HANDOFF_DEDUP_RETAIN_MS) {
                it.remove()
            } else {
                break
            }
        }
    }

    private fun isClosedDuringOverlapLocked(id: Long, beganMs: Long): Boolean {
        val map = handoffClosedById ?: return false
        val now = clockMs()
        pruneExpiredHandoffDedupLocked(now)
        val entry = map[id] ?: return false
        return entry.timestampMs == beganMs && entry.expiresAtMs > now
    }

    private fun recordClosedDuringOverlapLocked(id: Long, beganMs: Long) {
        if (handoffOverlapDepth <= 0) return
        val map = handoffClosedById ?: LinkedHashMap<Long, HandoffDedupEntry>().also { handoffClosedById = it }
        val now = clockMs()
        pruneDedupMapLocked(map, now)
        val expiresAt = maxOf(handoffDedupRetainUntilMs, now + DEFAULT_HANDOFF_DEDUP_RETAIN_MS)
        map.remove(id)
        map[id] = HandoffDedupEntry(timestampMs = beganMs, expiresAtMs = expiresAt)
        while (map.size > MAX_HANDOFF_CLOSED_DEDUP_ENTRIES) {
            val it = map.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
    }

    private fun acceptDnsDuringHandoffLocked(id: Long, timeMs: Long): Boolean {
        if (handoffOverlapDepth <= 0 && handoffSeenDnsById == null) return true
        val now = clockMs()
        pruneExpiredHandoffDedupLocked(now)
        val map = handoffSeenDnsById
        if (map != null) {
            val existing = map[id]
            if (existing != null && existing.timestampMs == timeMs && existing.expiresAtMs > now) {
                return false
            }
        }
        if (handoffOverlapDepth > 0) {
            val target = map ?: LinkedHashMap<Long, HandoffDedupEntry>().also { handoffSeenDnsById = it }
            val expiresAt = maxOf(handoffDedupRetainUntilMs, now + DEFAULT_HANDOFF_DEDUP_RETAIN_MS)
            target.remove(id)
            target[id] = HandoffDedupEntry(timestampMs = timeMs, expiresAtMs = expiresAt)
            while (target.size > MAX_HANDOFF_DNS_DEDUP_ENTRIES) {
                val it = target.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                } else {
                    break
                }
            }
        }
        return true
    }

    private fun appendClosedNodeLocked(record: RequestRecord, foldKey: RejectDropFoldKey?): ClosedNode {
        val node = ClosedNode(record = record, foldKey = foldKey, prev = closedTail, next = null)
        val tail = closedTail
        if (tail == null) {
            closedHead = node
        } else {
            tail.next = node
        }
        closedTail = node
        closedCount++
        return node
    }

    private fun moveClosedNodeToTailLocked(node: ClosedNode) {
        if (node === closedTail) return
        val p = node.prev
        val n = node.next
        if (p != null) p.next = n else closedHead = n
        if (n != null) n.prev = p
        val tail = closedTail
        node.prev = tail
        node.next = null
        if (tail != null) tail.next = node else closedHead = node
        closedTail = node
    }

    private fun removeFirstClosedNodeLocked(): ClosedNode? {
        val head = closedHead ?: return null
        val next = head.next
        closedHead = next
        if (next != null) {
            next.prev = null
        } else {
            closedTail = null
        }
        head.prev = null
        head.next = null
        closedCount--
        return head
    }

    private fun copyClosedRecordsLocked(): ArrayList<RequestRecord> {
        val list = ArrayList<RequestRecord>(closedCount)
        var node = closedHead
        while (node != null) {
            list.add(node.record)
            node = node.next
        }
        return list
    }

    private fun findClosedByIdReversedLocked(id: Long): RequestRecord? {
        var node = closedTail
        while (node != null) {
            if (node.record.id == id) return node.record
            node = node.prev
        }
        return null
    }

    private fun appendClosedLocked(closedRecord: RequestRecord) {
        if (!closedRecord.isRejectDrop) {
            appendClosedNodeLocked(closedRecord, foldKey = null)
            return
        }
        val key = rejectDropFoldKey(closedRecord)
        val existingNode = latestRejectDropByKey[key]
        if (existingNode != null && withinFoldWindow(existingNode.record, closedRecord)) {
            val existing = existingNode.record
            val merged = mergeRejectDropRecords(existing, closedRecord)
            val loserId = if (merged.id == existing.id) closedRecord.id else existing.id
            existingNode.record = merged
            moveClosedNodeToTailLocked(existingNode)
            recordMergedAliasLocked(fromId = loserId, toId = merged.id)
            return
        }
        val node = appendClosedNodeLocked(closedRecord, foldKey = key)
        latestRejectDropByKey[key] = node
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
        while (closedCount > allowedClosed) {
            val evicted = removeFirstClosedNodeLocked() ?: break
            clearMergedAliasesForLocked(evicted.record.id)
            val key = evicted.foldKey
            if (key != null && latestRejectDropByKey[key] === evicted) {
                latestRejectDropByKey.remove(key)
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
        recentRequests = active.size + closedCount,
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
        internal const val DEFAULT_HANDOFF_DEDUP_RETAIN_MS: Long = 5_000L
        private const val MAX_HANDOFF_DEDUP_RETAIN_MS: Long = 60_000L
        private const val MAX_HANDOFF_CLOSED_DEDUP_ENTRIES: Int = 4_096
        private const val MAX_HANDOFF_DNS_DEDUP_ENTRIES: Int = 2_048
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
