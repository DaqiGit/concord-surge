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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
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
    private val maxExportRecords: Int = DEFAULT_MAX_EXPORT_RECORDS,
    val instanceId: String = UUID.randomUUID().toString(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    // Non-fair lock avoids thread convoying; read locks only copy immutable references (~us).
    private val rwLock = ReentrantReadWriteLock(false)

    // Active connections keyed by Concord's monotonic connection id.
    private val active = LinkedHashMap<Long, RequestRecord>()

    // Last timestamp (ms) we observed a traffic counter sample for each active connection.
    private val lastCounterSampleMs = HashMap<Long, Long>()

    // Bounded dedup maps for subscription handoff overlap + post-handoff retention (covering
    // delayed 1000 ms background batches). Keyed by (id -> beganMs/timeMs) so restarted IDs with
    // different timestamps never collide; never expires by time while overlap is active, and
    // expires uniformly via a single monotonic deadline starting when outermost overlap ends.
    private var handoffOverlapDepth: Int = 0
    private var handoffDedupExpiresAtMonoMs: Long = Long.MIN_VALUE
    private var handoffClosedById: LinkedHashMap<Long, Long>? = null
    private var handoffSeenDnsById: LinkedHashMap<Long, Long>? = null

    private class ClosedNode(
        var record: RequestRecord,
        val foldKey: RejectDropFoldKey?,
        var prev: ClosedNode? = null,
        var next: ClosedNode? = null,
    )

    // Closed historical requests ordered oldest -> newest in an intrusive doubly-linked list,
    // capped at maxRequests, paired with O(1) id -> node index and O(1) key -> latest REJECT-DROP index.
    private var closedHead: ClosedNode? = null
    private var closedTail: ClosedNode? = null
    private var closedCount: Int = 0
    private var closedRejectDropCount: Int = 0
    private val closedNodeById = HashMap<Long, ClosedNode>()
    private val latestRejectDropByKey = HashMap<RejectDropFoldKey, ClosedNode>()

    // Bounded raw closed-connection ring buffer for incremental export (unfolded).
    // Empty and unused when exportEnabledFlag is false.
    private val exportBuffer = ArrayDeque<ExportConnectionRecord>()
    private val exportStreamGaps = ArrayDeque<ExportStreamGap>()
    private var exportSeq: Long = 0L
    private var evictedThroughSeq: Long = 0L
    private var exportEverEnabled: Boolean = false
    private var exportChangeSignal: CompletableDeferred<Unit> = CompletableDeferred()

    @Volatile
    private var exportEnabledFlag: Boolean = false

    private val exportTotalServedCount = AtomicLong(0L)
    private val exportLastPollAtMs = AtomicLong(0L)
    private val exportActiveWaitersCount = AtomicInteger(0)

    // Bounded alias index for closed REJECT-DROP entries merged into a newer representative id:
    // oldId -> currentRepresentativeId, plus reverse mapping for O(k) cleanup on eviction/clear.
    private val mergedIntoId = HashMap<Long, Long>()
    private val mergedAliasesByTarget = HashMap<Long, ArrayDeque<Long>>()

    // DNS query entries ordered oldest -> newest, capped at maxDns, plus O(1) index.
    private val dnsHistory = ArrayDeque<DnsRecord>()
    private val dnsById = HashMap<Long, DnsRecord>()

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

    data class ExportReadResult(
        val page: ExportConnectionsPage,
        val changeSignal: CompletableDeferred<Unit>,
    )

    data class ExportTelemetry(
        val enabled: Boolean,
        val instanceId: String,
        val bufferedCount: Int,
        val bufferCapacity: Int,
        val latestSeq: Long,
        val totalServed: Long,
        val lastPollAtMs: Long,
        val activeWaiters: Int,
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

    internal fun policyStatsSlidingArrayStats(): Pair<Int, Int> = rwLock.read {
        policyStats.allocatedSlidingArraysCount() to policyStats.totalSlidingCountersCount()
    }

    internal fun compactIdlePolicyStats(nowSec: Long = clockMs() / 1000L) = rwLock.write {
        policyStats.compactIdle(nowSec)
    }

    internal fun rejectDropIndexSize(): Int = rwLock.read { latestRejectDropByKey.size }

    // ---- Watch Subscription Handoff Overlap Dedup ----

    /** Activates or nests overlap deduplication while old and new watch streams coexist, preserving prior unexpired entries. */
    internal fun beginWatchHandoffOverlap() = rwLock.write {
        if (handoffOverlapDepth == 0) {
            clearExpiredHandoffDedupLocked(monotonicMs())
        }
        handoffOverlapDepth++
        // Do not expire entries by time while an overlap is in progress.
        handoffDedupExpiresAtMonoMs = Long.MIN_VALUE
        if (handoffClosedById == null) handoffClosedById = LinkedHashMap()
        if (handoffSeenDnsById == null) handoffSeenDnsById = LinkedHashMap()
    }

    /**
     * Ends an overlap level. When the outermost overlap ends, starts a single monotonic [retainMs]
     * retention window from that moment so delayed background batches are still deduplicated.
     */
    internal fun endWatchHandoffOverlap(retainMs: Long = DEFAULT_HANDOFF_DEDUP_RETAIN_MS) = rwLock.write {
        if (handoffOverlapDepth > 0) handoffOverlapDepth--
        if (handoffOverlapDepth > 0) return@write
        val hasEntries = (handoffClosedById?.isNotEmpty() == true) || (handoffSeenDnsById?.isNotEmpty() == true)
        if (retainMs <= 0L || !hasEntries) {
            handoffClosedById = null
            handoffSeenDnsById = null
            handoffDedupExpiresAtMonoMs = Long.MIN_VALUE
        } else {
            handoffDedupExpiresAtMonoMs = monotonicMs() + retainMs
        }
    }

    /** Clears transient handoff overlap and retained dedup state immediately on RPC session reset. */
    internal fun onWatchSessionReset() = rwLock.write {
        handoffOverlapDepth = 0
        handoffDedupExpiresAtMonoMs = Long.MIN_VALUE
        handoffClosedById = null
        handoffSeenDnsById = null
    }

    internal fun isWatchHandoffOverlapActive(): Boolean = rwLock.read { handoffOverlapDepth > 0 }

    internal fun handoffDedupEntryCount(): Int = rwLock.write {
        clearExpiredHandoffDedupLocked(monotonicMs())
        (handoffClosedById?.size ?: 0) + (handoffSeenDnsById?.size ?: 0)
    }

    fun resetPolicyStats(): Counts = rwLock.write {
        policyStats.reset()
        changedLocked(statsChanged = true)
    }

    // ---- Incremental Request Export (unfolded closed connections) ----

    fun isExportEnabled(): Boolean = exportEnabledFlag

    fun setExportEnabled(enabled: Boolean) {
        if (exportEnabledFlag == enabled) return
        var signalToWake: CompletableDeferred<Unit>? = null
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
                signalToWake = swapExportSignalLocked()
            }
        }
        signalToWake?.complete(Unit)
    }

    fun recordExportStreamGap(droppedCount: Long, reason: String = "stream_dropped") {
        if (!exportEnabledFlag) return
        var signalToWake: CompletableDeferred<Unit>? = null
        rwLock.write {
            if (recordExportStreamGapLocked(droppedCount, reason)) {
                signalToWake = swapExportSignalLocked()
            }
        }
        signalToWake?.complete(Unit)
    }

    private fun recordExportStreamGapLocked(droppedCount: Long, reason: String): Boolean {
        if (!exportEnabledFlag) return false
        val safeDropped = droppedCount.coerceAtLeast(1L)
        exportStreamGaps.addLast(ExportStreamGap(afterSeq = exportSeq, droppedCount = safeDropped, reason = reason))
        while (exportStreamGaps.size > MAX_EXPORT_STREAM_GAPS) {
            exportStreamGaps.removeFirst()
        }
        return true
    }

    fun exportClosedConnections(
        cursor: Long = 0L,
        limit: Int = DEFAULT_EXPORT_LIMIT,
        expectedInstanceId: String? = null,
    ): ExportConnectionsPage = rwLock.read {
        exportClosedConnectionsLocked(cursor, limit, expectedInstanceId)
    }

    fun exportClosedConnectionsWithSignal(
        cursor: Long = 0L,
        limit: Int = DEFAULT_EXPORT_LIMIT,
        expectedInstanceId: String? = null,
    ): ExportReadResult = rwLock.read {
        ExportReadResult(
            page = exportClosedConnectionsLocked(cursor, limit, expectedInstanceId),
            changeSignal = exportChangeSignal,
        )
    }

    suspend fun awaitExportChange(signal: CompletableDeferred<Unit>, waitMs: Long): Boolean {
        if (waitMs <= 0L) return false
        return withTimeoutOrNull(waitMs) {
            signal.await()
            true
        } ?: false
    }

    fun exportTelemetry(): ExportTelemetry {
        val buffered: Int
        val latest: Long
        rwLock.read {
            buffered = exportBuffer.size
            latest = exportSeq
        }
        return ExportTelemetry(
            enabled = exportEnabledFlag,
            instanceId = instanceId,
            bufferedCount = buffered,
            bufferCapacity = maxExportRecords.coerceAtLeast(1),
            latestSeq = latest,
            totalServed = exportTotalServedCount.get(),
            lastPollAtMs = exportLastPollAtMs.get(),
            activeWaiters = exportActiveWaitersCount.get(),
        )
    }

    fun recordExportServed(itemCount: Int, nowMs: Long = clockMs()) {
        exportLastPollAtMs.set(nowMs)
        if (itemCount > 0) {
            exportTotalServedCount.addAndGet(itemCount.toLong())
        }
    }

    fun tryAcquireExportWaiter(maxWaiters: Int): Boolean {
        if (maxWaiters <= 0) return false
        while (true) {
            val current = exportActiveWaitersCount.get()
            if (current >= maxWaiters) return false
            if (exportActiveWaitersCount.compareAndSet(current, current + 1)) return true
        }
    }

    fun releaseExportWaiter() {
        while (true) {
            val current = exportActiveWaitersCount.get()
            if (current <= 0) return
            if (exportActiveWaitersCount.compareAndSet(current, current - 1)) return
        }
    }

    private fun swapExportSignalLocked(): CompletableDeferred<Unit> {
        val prev = exportChangeSignal
        exportChangeSignal = CompletableDeferred()
        return prev
    }

    private fun exportClosedConnectionsLocked(
        cursor: Long,
        limit: Int,
        expectedInstanceId: String?,
    ): ExportConnectionsPage {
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

        // O(1) direct index lookup using contiguous seq invariant (with O(log N) fallback).
        val startIdx = findExportStartIndexLocked(effectiveCursor)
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

        return ExportConnectionsPage(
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
            bufferCapacity = maxExportRecords.coerceAtLeast(1),
            items = pageItems,
        )
    }

    private fun findExportStartIndexLocked(effectiveCursor: Long): Int {
        val size = exportBuffer.size
        if (size == 0) return 0
        val firstSeq = exportBuffer.first().seq
        if (effectiveCursor < firstSeq) return 0
        val candidate = (effectiveCursor - firstSeq + 1L).coerceAtMost(size.toLong()).toInt()
        val valid = (candidate == size || exportBuffer[candidate].seq > effectiveCursor) &&
            (candidate == 0 || exportBuffer[candidate - 1].seq <= effectiveCursor)
        if (valid) return candidate
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (exportBuffer[mid].seq <= effectiveCursor) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    fun setLimits(maxRequests: Int, maxDns: Int): Counts = rwLock.write {
        this.maxRequests = maxRequests
        this.maxDns = maxDns
        evictClosedLocked()
        evictDnsLocked()
        changedLocked(requestsChanged = true, dnsChanged = true)
    }

    fun applyConnectionSnapshot(snapshot: JsonElement?): Counts {
        var signalToWake: CompletableDeferred<Unit>? = null
        val counts = rwLock.write {
            val res = applyConnectionSnapshotLocked(snapshot, closeMissing = true)
            if (res.exportChanged) {
                signalToWake = swapExportSignalLocked()
            }
            res.counts
        }
        signalToWake?.complete(Unit)
        return counts
    }

    /**
     * Applies a snapshot from a newly opened overlapping `connection.watch` subscription without
     * prematurely closing connections whose final `closed` event may still be buffered on the
     * outgoing subscription. Returns updated counts plus active IDs absent from the snapshot.
     */
    internal fun applyConnectionSnapshotHandoff(snapshot: JsonElement?): Pair<Counts, Set<Long>> {
        var signalToWake: CompletableDeferred<Unit>? = null
        val pair = rwLock.write {
            val res = applyConnectionSnapshotLocked(snapshot, closeMissing = false)
            if (res.exportChanged) {
                signalToWake = swapExportSignalLocked()
            }
            res.counts to res.missingIds
        }
        signalToWake?.complete(Unit)
        return pair
    }

    /**
     * Closes any active connections that were absent from the handoff snapshot and still did not
     * receive a `closed` delta after the old subscription flushed and closed. Records an explicit
     * export gap whenever synthetic closure is needed because true final counters/end time could
     * not be confirmed from the old stream.
     */
    internal fun reconcileMissingAfterHandoff(candidateIds: Set<Long>): Counts {
        if (candidateIds.isEmpty()) return counts()
        var signalToWake: CompletableDeferred<Unit>? = null
        val counts = rwLock.write {
            val now = clockMs()
            var closedAny = false
            var exportChanged = false
            for (id in candidateIds) {
                val record = active[id] ?: continue
                if (isClosedDuringOverlapLocked(id, record.beganMs)) continue
                active.remove(id)
                lastCounterSampleMs.remove(id)
                recordClosedDuringOverlapLocked(id, record.beganMs)
                val closedRecord = record.copy(active = false, end = record.end ?: ConnectionEndInfo(endedAt = now))
                policyStats.recordClosed(closedRecord, alreadyOpened = true)
                if (recordExportStreamGapLocked(1L, reason = "handoff_incomplete")) exportChanged = true
                if (appendExportLocked(closedRecord)) exportChanged = true
                appendClosedLocked(closedRecord)
                closedAny = true
            }
            if (exportChanged) {
                signalToWake = swapExportSignalLocked()
            }
            if (closedAny) {
                evictClosedLocked()
                changedLocked(requestsChanged = true, statsChanged = true)
            } else {
                countsLocked()
            }
        }
        signalToWake?.complete(Unit)
        return counts
    }

    private data class SnapshotApplyResult(
        val counts: Counts,
        val missingIds: Set<Long>,
        val exportChanged: Boolean,
    )

    private fun applyConnectionSnapshotLocked(
        snapshot: JsonElement?,
        closeMissing: Boolean,
    ): SnapshotApplyResult {
        val previous = LinkedHashMap(active)
        val snapshotIds = HashSet<Long>()
        if (closeMissing) {
            active.clear()
        }
        val now = clockMs()
        var exportChanged = false
        val connections = (snapshot as? JsonObject)?.get("connections") as? JsonArray
        if (connections != null) {
            for (i in 0 until connections.size) {
                val obj = connections[i] as? JsonObject ?: continue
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
                        if (appendExportLocked(closedPrev)) exportChanged = true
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
                if (appendExportLocked(closedRecord)) exportChanged = true
                appendClosedLocked(closedRecord)
            } else if (id in active) {
                missingIds.add(id)
            }
        }
        if (closeMissing) {
            evictClosedLocked()
        }
        return SnapshotApplyResult(
            counts = changedLocked(requestsChanged = true, statsChanged = true),
            missingIds = missingIds,
            exportChanged = exportChanged,
        )
    }

    /**
     * Applies a Concord `ConnectionDelta` following the exact ordering contract in `schema/api.json`:
     * 1. `opened` (replaces existing entry if repeated)
     * 2. `counters` (updates upload/download totals)
     * 3. `ended` (attaches end reason / timestamp / message)
     * 4. `closed` (moves entry from active table into bounded history ring buffer)
     */
    fun applyConnectionDelta(deltaObj: JsonObject): Counts {
        var signalToWake: CompletableDeferred<Unit>? = null
        val counts = rwLock.write {
            val now = clockMs()
            val result = applyConnectionDeltaLocked(deltaObj, now)
            if (result.anyClosed) {
                evictClosedLocked()
            }
            if (result.exportChanged) {
                signalToWake = swapExportSignalLocked()
            }
            if (result.mutated) {
                changedLocked(requestsChanged = true, statsChanged = true)
            } else {
                countsLocked()
            }
        }
        signalToWake?.complete(Unit)
        return counts
    }

    /**
     * Applies a batch of `connection.watch` delta events under a single write lock, single clock
     * sample, single eviction pass, and single export-waiter wake. Only increments revisions if
     * at least one active/closed record or traffic counter actually changed.
     */
    fun applyConnectionDeltas(events: List<JsonElement>): Counts =
        applyConnectionDeltasIfChanged(events) ?: counts()

    /**
     * Same single-lock batch apply as [applyConnectionDeltas], returning updated [Counts] when at
     * least one connection or counter changed and `null` for a pure no-op batch.
     */
    fun applyConnectionDeltasIfChanged(events: List<JsonElement>): Counts? {
        if (events.isEmpty()) return null
        var signalToWake: CompletableDeferred<Unit>? = null
        val updated = rwLock.write {
            val now = clockMs()
            var mutated = false
            var anyClosed = false
            var exportChanged = false
            var reusableEnded: HashMap<Long, ConnectionEndInfo>? = null
            for (i in 0 until events.size) {
                val deltaObj = events[i] as? JsonObject ?: continue
                if (deltaObj["closed"] is JsonArray && deltaObj["ended"] is JsonArray) {
                    if (reusableEnded == null) {
                        reusableEnded = HashMap()
                    } else {
                        reusableEnded.clear()
                    }
                }
                val r = applyConnectionDeltaLocked(deltaObj, now, reusableEnded)
                if (r.mutated) mutated = true
                if (r.anyClosed) anyClosed = true
                if (r.exportChanged) exportChanged = true
            }
            if (anyClosed) {
                evictClosedLocked()
            }
            if (exportChanged) {
                signalToWake = swapExportSignalLocked()
            }
            if (mutated) {
                changedLocked(requestsChanged = true, statsChanged = true)
            } else {
                null
            }
        }
        signalToWake?.complete(Unit)
        return updated
    }

    private data class DeltaApplyResult(
        val mutated: Boolean,
        val anyClosed: Boolean,
        val exportChanged: Boolean,
    )

    private fun applyConnectionDeltaLocked(
        deltaObj: JsonObject,
        now: Long,
        reusableEnded: HashMap<Long, ConnectionEndInfo>? = null,
    ): DeltaApplyResult {
        var mutated = false
        var anyClosed = false
        var exportChanged = false

        val opened = deltaObj["opened"] as? JsonArray
        if (opened != null) {
            for (i in 0 until opened.size) {
                val obj = opened[i] as? JsonObject ?: continue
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
                        if (appendExportLocked(closedPrev)) exportChanged = true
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
            for (i in 0 until counters.size) {
                val obj = counters[i] as? JsonObject ?: continue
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

        val closed = deltaObj["closed"] as? JsonArray
        if (closed != null && closed.isNotEmpty()) {
            val ended = deltaObj["ended"] as? JsonArray
            var endedSynCountById: HashMap<Long, Int>? = null
            val endedById: HashMap<Long, ConnectionEndInfo>? = if (ended != null && ended.isNotEmpty()) {
                (reusableEnded ?: HashMap(ended.size)).also { map ->
                    for (i in 0 until ended.size) {
                        val obj = ended[i] as? JsonObject ?: continue
                        val id = obj.long("id") ?: continue
                        map[id] = ConnectionEndInfo(
                            reason = internLowCard(obj.str("reason") ?: "finished"),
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

            for (i in 0 until closed.size) {
                val id = (closed[i] as? JsonPrimitive)?.longOrNull ?: continue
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
                if (appendExportLocked(closedRecord)) exportChanged = true
                appendClosedLocked(closedRecord)
                mutated = true
                anyClosed = true
            }
        }

        return DeltaApplyResult(mutated = mutated, anyClosed = anyClosed, exportChanged = exportChanged)
    }

    fun appendDnsEntries(entries: List<JsonElement>): Counts = rwLock.write {
        var added = 0
        for (i in 0 until entries.size) {
            val obj = entries[i] as? JsonObject ?: continue
            val rec = parseDnsEntry(obj) ?: continue
            if (rec.id > 0L && !acceptDnsDuringHandoffLocked(rec.id, rec.timeMs)) continue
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
        val resolvedId = resolveMergedIdLocked(id)
        val found = active[resolvedId] ?: closedNodeById[resolvedId]?.record ?: return@read null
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
        peers.sortWith(REQUEST_ID_DESC_COMPARATOR)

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
        excludedModes: Set<RequestFilterMode> = emptySet(),
        limit: Int = 100,
        offset: Int = 0,
    ): RequestPage {
        // Hold read lock only long enough to snapshot immutable record references; filtering,
        // sorting, folding, and pagination happen outside the lock so writers are never blocked.
        val activeSnapshot: ArrayList<RequestRecord>
        val closedSnapshot: ArrayList<RequestRecord>?
        val hasClosedRejectDrop: Boolean
        rwLock.read {
            activeSnapshot = ArrayList(active.values)
            closedSnapshot = if (filterMode == RequestFilterMode.ACTIVE) null else copyClosedRecordsLocked()
            hasClosedRejectDrop = closedSnapshot != null && closedRejectDropCount > 0
        }

        var effectiveActiveCount = 0
        var hasActiveRejectDrop = false
        for (i in 0 until activeSnapshot.size) {
            val rec = activeSnapshot[i]
            if (rec.isEffectiveActive) effectiveActiveCount++
            if (rec.isRejectDrop) hasActiveRejectDrop = true
        }

        val needle = query.trim().lowercase()
        val hasNeedle = needle.isNotEmpty()
        val asciiNeedle = if (hasNeedle && isAscii(needle)) AsciiNeedle(needle) else null
        val hasExclusions = excludedModes.isNotEmpty()
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 500)
        val maxCandidates = activeSnapshot.size + (closedSnapshot?.size ?: 0)
        val need = (safeOffset.toLong() + safeLimit.toLong()).coerceAtMost(maxCandidates.toLong()).toInt()

        val canMatchRejectDrop = (hasActiveRejectDrop || hasClosedRejectDrop) &&
            RequestFilterMode.REJECT !in excludedModes &&
            filterMode != RequestFilterMode.ACTIVE &&
            filterMode != RequestFilterMode.DIRECT &&
            filterMode != RequestFilterMode.PROXY &&
            filterMode != RequestFilterMode.FAILED

        // When no matching record can be REJECT-DROP, use the O(N log K) TopKById fast path.
        if (!canMatchRejectDrop) {
            if (filterMode == RequestFilterMode.ALL && !hasExclusions && !hasNeedle) {
                if (safeOffset >= maxCandidates) {
                    return RequestPage(items = emptyList(), activeCount = effectiveActiveCount, totalCount = maxCandidates)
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
                        activeCount = effectiveActiveCount,
                        totalCount = maxCandidates,
                    )
                }
            }

            if (need in 1..TOP_K_HEAP_THRESHOLD && need * 2 < maxCandidates) {
                val heap = TopKById(need)
                var totalMatched = 0
                for (i in activeSnapshot.lastIndex downTo 0) {
                    val rec = activeSnapshot[i]
                    if (matchesFilter(rec, filterMode, excludedModes) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                        totalMatched++
                        heap.offer(rec)
                    }
                }
                if (closedSnapshot != null) {
                    for (i in closedSnapshot.lastIndex downTo 0) {
                        val rec = closedSnapshot[i]
                        if (matchesFilter(rec, filterMode, excludedModes) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                            totalMatched++
                            heap.offer(rec)
                        }
                    }
                }
                if (safeOffset >= totalMatched) {
                    return RequestPage(items = emptyList(), activeCount = effectiveActiveCount, totalCount = totalMatched)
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
                    activeCount = effectiveActiveCount,
                    totalCount = totalMatched,
                )
            }
        }

        val estimatedCapacity = if (filterMode == RequestFilterMode.ALL && !hasExclusions && !hasNeedle) {
            maxCandidates
        } else {
            minOf(maxCandidates, 256)
        }
        val filtered = ArrayList<RequestRecord>(estimatedCapacity)
        var matchedRejectDrop = false
        for (i in 0 until activeSnapshot.size) {
            val rec = activeSnapshot[i]
            if (matchesFilter(rec, filterMode, excludedModes) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                if (rec.isRejectDrop) matchedRejectDrop = true
                filtered.add(rec)
            }
        }
        if (closedSnapshot != null) {
            for (i in 0 until closedSnapshot.size) {
                val rec = closedSnapshot[i]
                if (matchesFilter(rec, filterMode, excludedModes) && (!hasNeedle || matchesRequest(rec, needle, asciiNeedle))) {
                    if (rec.isRejectDrop) matchedRejectDrop = true
                    filtered.add(rec)
                }
            }
        }
        // Newest first by id, which Concord counts up. Neither a snapshot nor the order in which
        // connections end says anything about when they began, and a row should not jump on ending.
        filtered.sortWith(REQUEST_ID_DESC_COMPARATOR)
        val folded = if (matchedRejectDrop) foldRejectDropDescending(filtered) else filtered

        val clampedOffset = safeOffset.coerceAtMost(folded.size)
        val end = (clampedOffset + safeLimit).coerceAtMost(folded.size)
        val pageItems = if (clampedOffset == 0 && end == folded.size) {
            folded
        } else {
            ArrayList(folded.subList(clampedOffset, end))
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
        closedHead = null
        closedTail = null
        closedCount = 0
        closedRejectDropCount = 0
        closedNodeById.clear()
        latestRejectDropByKey.clear()
        mergedIntoId.clear()
        mergedAliasesByTarget.clear()
        dnsHistory.clear()
        dnsById.clear()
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

    private fun appendExportLocked(closedRecord: RequestRecord): Boolean {
        if (!exportEnabledFlag) {
            if (exportEverEnabled) {
                exportSeq++
                evictedThroughSeq = exportSeq
            }
            return false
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
        return true
    }

    private fun isSameConnection(a: RequestRecord, b: RequestRecord): Boolean =
        a.id == b.id && a.beganMs == b.beganMs

    private fun clearExpiredHandoffDedupLocked(nowMono: Long) {
        if (handoffOverlapDepth == 0 &&
            handoffDedupExpiresAtMonoMs != Long.MIN_VALUE &&
            nowMono >= handoffDedupExpiresAtMonoMs
        ) {
            handoffClosedById = null
            handoffSeenDnsById = null
            handoffDedupExpiresAtMonoMs = Long.MIN_VALUE
        }
    }

    private fun isClosedDuringOverlapLocked(id: Long, beganMs: Long): Boolean {
        if (handoffClosedById == null) return false
        clearExpiredHandoffDedupLocked(monotonicMs())
        val recordedBegan = handoffClosedById?.get(id) ?: return false
        return recordedBegan == beganMs
    }

    private fun recordClosedDuringOverlapLocked(id: Long, beganMs: Long) {
        if (handoffOverlapDepth <= 0) return
        val map = handoffClosedById ?: LinkedHashMap<Long, Long>().also { handoffClosedById = it }
        map.remove(id)
        map[id] = beganMs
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
        clearExpiredHandoffDedupLocked(monotonicMs())
        val map = handoffSeenDnsById
        if (map != null) {
            val existing = map[id]
            if (existing != null && existing == timeMs) {
                return false
            }
        }
        if (handoffOverlapDepth > 0) {
            val target = map ?: LinkedHashMap<Long, Long>().also { handoffSeenDnsById = it }
            target.remove(id)
            target[id] = timeMs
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
        if (foldKey != null) closedRejectDropCount++
        closedNodeById[record.id] = node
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
        if (head.foldKey != null) closedRejectDropCount--
        if (closedNodeById[head.record.id] === head) {
            closedNodeById.remove(head.record.id)
        }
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
            if (merged.id != existing.id) {
                if (closedNodeById[existing.id] === existingNode) {
                    closedNodeById.remove(existing.id)
                }
                closedNodeById[merged.id] = existingNode
            }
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
        for (i in 0 until sortedDesc.size) {
            val rec = sortedDesc[i]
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
        while (dnsHistory.size > maxDns) {
            val removed = dnsHistory.removeFirst()
            if (dnsById[removed.id] === removed) {
                dnsById.remove(removed.id)
            }
        }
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
        const val REJECT_DROP_FOLD_WINDOW_MS: Long = 300_000L
        const val DEFAULT_MAX_EXPORT_RECORDS: Int = 4096
        const val DEFAULT_EXPORT_LIMIT: Int = 200
        const val MAX_EXPORT_LIMIT: Int = 1000
        internal const val DEFAULT_HANDOFF_DEDUP_RETAIN_MS: Long = 5_000L
        private const val MAX_HANDOFF_CLOSED_DEDUP_ENTRIES: Int = 4_096
        private const val MAX_HANDOFF_DNS_DEDUP_ENTRIES: Int = 2_048
        private const val MAX_EXPORT_STREAM_GAPS: Int = 64
        private const val MAX_ALIAS_RESOLVE_HOPS: Int = 16
        private const val MAX_ALIASES_PER_BUCKET: Int = 512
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
                interceptMode = obj.str("interceptMode")?.let(::internLowCard),
                synCount = obj.int("synCount"),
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
