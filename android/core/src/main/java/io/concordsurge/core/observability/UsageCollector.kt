package io.concordsurge.core.observability

import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** Parsed `UsageEntry` from Concord's `usage.take` RPC response. */
data class UsageRawEntry(
    val slotMs: Long,
    val app: String,
    val domain: String,
    val host: String,
    val node: String,
    val direct: Boolean,
    val up: Long,
    val down: Long,
    val connections: Long = 0L,
)

/** Parsed `UsageBatch` from Concord's `usage.take` RPC response. */
data class UsageBatchPayload(
    val id: Long,
    val entries: List<UsageRawEntry>,
)

object UsageBatchParser {
    fun parse(element: JsonElement?): UsageBatchPayload {
        val obj = element as? JsonObject ?: return UsageBatchPayload(id = 0L, entries = emptyList())
        val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: 0L
        val entriesArr = obj["entries"] as? JsonArray ?: JsonArray(emptyList())
        val entries = entriesArr.mapNotNull { item ->
            val e = item as? JsonObject ?: return@mapNotNull null
            val up = e.longOrZero("up").coerceAtLeast(0L)
            val down = e.longOrZero("down").coerceAtLeast(0L)
            val explicitConns = (e["connections"] as? JsonPrimitive)
                ?.takeIf { it !is JsonNull }
                ?.longOrNull
                ?.coerceAtLeast(0L)
            val conns = explicitConns ?: if (up > 0L || down > 0L) 1L else 0L
            UsageRawEntry(
                slotMs = e.longOrZero("slot"),
                app = e.stringOrEmpty("app"),
                domain = e.stringOrEmpty("domain"),
                host = e.stringOrEmpty("host"),
                node = e.stringOrEmpty("node"),
                direct = (e["direct"] as? JsonPrimitive)?.booleanOrNull ?: false,
                up = up,
                down = down,
                connections = conns,
            )
        }
        return UsageBatchPayload(id = id, entries = entries)
    }

    private fun JsonObject.longOrZero(key: String): Long =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull ?: 0L

    private fun JsonObject.stringOrEmpty(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty()
}

sealed interface UsageCollectOutcome {
    data object Empty : UsageCollectOutcome
    data class Collected(val batchId: Long, val persistedRows: Int) : UsageCollectOutcome
    data class AckedRetry(val batchId: Long) : UsageCollectOutcome
    data class TakeFailed(val error: Throwable) : UsageCollectOutcome
    data class StoreFailed(val batchId: Long, val error: Throwable) : UsageCollectOutcome
    data class AckFailed(val batchId: Long, val error: Throwable) : UsageCollectOutcome
}

/**
 * Periodically pulls traffic accounting batches from Concord (`usage.take`), commits them
 * atomically into [UsageStore], and only then acknowledges (`usage.ack`).
 *
 * Guarantees:
 * - If persistence fails, `usage.ack` is never called so Concord keeps the batch for retry.
 * - If `usage.ack` fails after persistence succeeded, [lastCommittedBatchId] prevents
 *   double-writing the same batch when Concord re-delivers it on the next `usage.take`.
 */
class UsageCollector(
    private val takeBatch: suspend () -> UsageBatchPayload?,
    private val ackBatch: suspend (Long) -> Unit,
    private val store: UsageStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val zoneId: () -> ZoneId = ZoneId::systemDefault,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val onWarning: (String) -> Unit = {},
) {
    private val collectMutex = Mutex()
    private val jobLock = Any()
    private var periodicJob: Job? = null

    /**
     * Tracks a batch id that was already committed to [store] in the current Core session
     * but whose `usage.ack` has not succeeded yet. Cleared once `ack` succeeds or on session reset.
     */
    @Volatile
    private var lastCommittedBatchId: Long = NO_BATCH_ID

    fun startPeriodic(scope: CoroutineScope) {
        synchronized(jobLock) {
            if (periodicJob?.isActive == true) return
            periodicJob = scope.launch {
                while (isActive) {
                    collectOnce()
                    delay(intervalMs)
                }
            }
        }
    }

    fun stopPeriodic() {
        synchronized(jobLock) {
            periodicJob?.cancel()
            periodicJob = null
        }
    }

    fun isRunning(): Boolean = synchronized(jobLock) { periodicJob?.isActive == true }

    /** Must be called when the Core RPC session resets so batch id tracking starts fresh. */
    fun onCoreSessionReset() {
        lastCommittedBatchId = NO_BATCH_ID
    }

    /** Best-effort final collection right before the Core engine or TUN stops. */
    suspend fun flushBeforeStop(): UsageCollectOutcome = collectOnce()

    suspend fun collectOnce(): UsageCollectOutcome = collectMutex.withLock {
        val batch = try {
            takeBatch()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onWarning("usage.take failed: ${t.message}")
            return@withLock UsageCollectOutcome.TakeFailed(t)
        } ?: return@withLock UsageCollectOutcome.Empty

        // Concord schema: id == 0 is the empty batch (nothing to store or ack).
        if (batch.id <= 0L) {
            return@withLock UsageCollectOutcome.Empty
        }

        // Previous attempt persisted this exact batch, then ack failed. Retry ack without re-inserting.
        if (batch.id == lastCommittedBatchId) {
            return@withLock try {
                ackBatch(batch.id)
                lastCommittedBatchId = NO_BATCH_ID
                UsageCollectOutcome.AckedRetry(batch.id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                onWarning("usage.ack retry failed for batch ${batch.id}: ${t.message}")
                UsageCollectOutcome.AckFailed(batch.id, t)
            }
        }

        val currentMs = nowMs()
        val zone = zoneId()
        val nowDay = UsageAggregator.dayEpochOf(currentMs, zone)
        val rows = batch.entries.map { entry ->
            val slotMs = if (entry.slotMs > 0L) entry.slotMs else currentMs
            val domain = entry.domain.trim().ifEmpty { entry.host.trim() }
            UsageRecordRow(
                dayEpoch = UsageAggregator.dayEpochOf(slotMs, zone),
                app = entry.app.trim(),
                domain = domain.lowercase(),
                node = entry.node.trim(),
                direct = entry.direct,
                upBytes = entry.up,
                downBytes = entry.down,
                connections = entry.connections,
            )
        }

        try {
            if (rows.isNotEmpty()) {
                store.recordBatch(rows, nowDay)
            }
            lastCommittedBatchId = batch.id
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onWarning("Usage persistence failed for batch ${batch.id}: ${t.message}")
            return@withLock UsageCollectOutcome.StoreFailed(batch.id, t)
        }

        try {
            ackBatch(batch.id)
            lastCommittedBatchId = NO_BATCH_ID
            UsageCollectOutcome.Collected(batch.id, rows.size)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onWarning("usage.ack failed for batch ${batch.id}: ${t.message}")
            UsageCollectOutcome.AckFailed(batch.id, t)
        }
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 120_000L
        private const val NO_BATCH_ID = -1L
    }
}
