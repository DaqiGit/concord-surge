package io.concordsurge.core.observability

import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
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
            // Do NOT fabricate connection counts from sample entry count; only record an explicit
            // value if the Core protocol supplies one.
            val conns = (e["connections"] as? JsonPrimitive)
                ?.takeIf { it !is JsonNull }
                ?.longOrNull
                ?.coerceAtLeast(0L)
                ?: 0L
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
    data object RpcUnavailable : UsageCollectOutcome
    data class Collected(val batchId: Long, val persistedRows: Int) : UsageCollectOutcome
    data class AckedRetry(val batchId: Long) : UsageCollectOutcome
    data class TakeFailed(val error: Throwable) : UsageCollectOutcome
    data class StoreFailed(val batchId: Long, val error: Throwable) : UsageCollectOutcome
    data class AckFailed(val batchId: Long, val error: Throwable) : UsageCollectOutcome
}

sealed interface UsageClearResult {
    /** Local DB cleared and (if recording is active) Rust recording resumed via `usage.take`. */
    data object Cleared : UsageClearResult
    /**
     * `usage.stop` and local DB clear succeeded, but restarting Rust recording via `usage.take`
     * failed or RPC was temporarily unavailable. Short-backoff compensation retry and reconnect
     * recovery are armed without re-calling `usage.stop`.
     */
    data class ClearedRestartPending(val reason: String) : UsageClearResult
}

/**
 * Periodically pulls traffic accounting batches from Concord (`usage.take`), commits them
 * atomically into [UsageStore] together with a `(coreInstanceId, batchId)` deduplication record
 * in the same transaction, and only then acknowledges (`usage.ack`).
 *
 * Guarantees:
 * - If persistence fails, `usage.ack` is never called so Concord keeps the batch for retry.
 * - Ordinary RPC disconnect/reconnect NEVER resets batch deduplication because Concord shares one
 *   usage ledger across RPC sessions for the lifetime of a Core instance.
 * - Only when the native Core instance itself is recreated should [onCoreInstanceStarted] advance
 *   the instance generation.
 * - [clearAllSerialized] shares [collectMutex] with [collectOnce] so clearing drains pending
 *   batches before wiping the ledger and deduplication table.
 */
class UsageCollector(
    private val takeBatch: suspend () -> UsageBatchPayload?,
    private val ackBatch: suspend (Long) -> Unit,
    private val store: UsageStore,
    private val stopUsageRecording: suspend () -> Unit = {},
    private val isRecordingActive: () -> Boolean = { false },
    private val retryScope: CoroutineScope? = null,
    private val restartRetryDelaysMs: List<Long> = DEFAULT_RESTART_RETRY_DELAYS_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val zoneId: () -> ZoneId = ZoneId::systemDefault,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val onWarning: (String) -> Unit = {},
    initialCoreInstanceId: String = UUID.randomUUID().toString(),
) {
    private val collectMutex = Mutex()
    private val jobLock = Any()
    private var periodicJob: Job? = null
    private var periodicScope: CoroutineScope? = null
    private var restartRetryJob: Job? = null

    @Volatile
    private var pendingRecordingRestart: Boolean = false

    @Volatile
    private var currentCoreInstanceId: String = initialCoreInstanceId.ifBlank { UUID.randomUUID().toString() }

    fun coreInstanceId(): String = currentCoreInstanceId

    fun isPendingRecordingRestart(): Boolean = pendingRecordingRestart

    fun startPeriodic(scope: CoroutineScope) {
        synchronized(jobLock) {
            periodicScope = scope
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

    /**
     * Advances the Core instance generation ONLY when the native Core engine itself has been
     * freshly created/restarted (not on ordinary RPC reconnects).
     */
    fun onCoreInstanceStarted(newInstanceId: String = UUID.randomUUID().toString()) {
        currentCoreInstanceId = newInstanceId.ifBlank { UUID.randomUUID().toString() }
    }

    /**
     * Serializes stats clearing with ongoing [collectOnce] calls under [collectMutex]:
     * 1. Resets the Core server-side accounting boundary via [stopUsageRecording] (`usage.stop`),
     *    failing without wiping the local DB if the Core boundary cannot be reliably reset.
     * 2. Atomically clears local persisted traffic rows + deduplication table and rotates the
     *    instance generation.
     * 3. If [isRecordingActive] is true, immediately invokes [collectOnceLocked] (`usage.take`):
     *    - Empty batch -> recording resumed cleanly.
     *    - Non-empty batch (new traffic arriving right after `usage.stop`) -> persisted via the
     *      normal SQLite deduplicated transaction BEFORE `usage.ack` so zero post-clear traffic is lost.
     *    - RPC unavailable or `usage.take` failure -> marks [pendingRecordingRestart] = true and
     *      arms short-backoff background retries + RPC reconnect recovery without re-calling `usage.stop`.
     */
    suspend fun clearAllSerialized(): UsageClearResult = collectMutex.withLock {
        stopUsageRecording()
        store.clearAll()
        currentCoreInstanceId = UUID.randomUUID().toString()
        if (!isRecordingActive()) {
            clearPendingRecordingRestart()
            return@withLock UsageClearResult.Cleared
        }
        when (val outcome = collectOnceLocked()) {
            is UsageCollectOutcome.TakeFailed -> {
                val reason = outcome.error.message ?: outcome.error.javaClass.simpleName
                markPendingRecordingRestart()
                scheduleRestartRetries()
                UsageClearResult.ClearedRestartPending(reason)
            }
            UsageCollectOutcome.RpcUnavailable -> {
                markPendingRecordingRestart()
                scheduleRestartRetries()
                UsageClearResult.ClearedRestartPending("Core RPC temporarily unavailable")
            }
            UsageCollectOutcome.Empty,
            is UsageCollectOutcome.Collected,
            is UsageCollectOutcome.AckedRetry,
            is UsageCollectOutcome.StoreFailed,
            is UsageCollectOutcome.AckFailed -> {
                // `usage.take` reached Concord and restarted native recording.
                clearPendingRecordingRestart()
                UsageClearResult.Cleared
            }
        }
    }

    /**
     * Immediately triggers a non-blocking compensation `collectOnce()` on RPC reconnect or
     * collector state sync when [pendingRecordingRestart] is armed (never re-calls `usage.stop`).
     */
    fun triggerPendingRecordingRestart(targetScope: CoroutineScope? = null) {
        if (!pendingRecordingRestart) return
        val launchScope = targetScope ?: retryScope ?: synchronized(jobLock) { periodicScope } ?: return
        launchScope.launch {
            retryPendingRecordingRestartNow()
        }
    }

    /**
     * Attempts once immediately to resume recording via `collectOnce()` if [pendingRecordingRestart]
     * is set (never re-calling `usage.stop`). Re-arms backoff retries if RPC is still unavailable.
     */
    suspend fun retryPendingRecordingRestartNow(): UsageCollectOutcome? {
        if (!pendingRecordingRestart || !isRecordingActive()) return null
        val outcome = collectOnce()
        if (pendingRecordingRestart) {
            scheduleRestartRetries()
        }
        return outcome
    }

    private fun markPendingRecordingRestart() {
        pendingRecordingRestart = true
    }

    private suspend fun clearPendingRecordingRestart() {
        pendingRecordingRestart = false
        val currentJob = currentCoroutineContext()[Job]
        synchronized(jobLock) {
            val scheduled = restartRetryJob
            // Never cancel the currently executing compensation coroutine before it finishes
            // persisting and acking the recovered batch; let it exit naturally after collectOnce().
            if (scheduled != null && scheduled !== currentJob) {
                scheduled.cancel()
                restartRetryJob = null
            }
        }
    }

    private fun scheduleRestartRetries(targetScope: CoroutineScope? = null) {
        val launchScope = targetScope ?: retryScope ?: synchronized(jobLock) { periodicScope } ?: return
        synchronized(jobLock) {
            if (restartRetryJob?.isActive == true) return
            restartRetryJob = launchScope.launch {
                val selfJob = currentCoroutineContext()[Job]
                try {
                    for (delayMs in restartRetryDelaysMs) {
                        if (!pendingRecordingRestart) return@launch
                        delay(delayMs)
                        if (!pendingRecordingRestart) return@launch
                        if (!isRecordingActive()) continue
                        val outcome = collectOnce()
                        if (!pendingRecordingRestart) return@launch
                        if (outcome !is UsageCollectOutcome.TakeFailed &&
                            outcome !is UsageCollectOutcome.RpcUnavailable
                        ) {
                            return@launch
                        }
                    }
                } finally {
                    synchronized(jobLock) {
                        if (restartRetryJob === selfJob) {
                            restartRetryJob = null
                        }
                    }
                }
            }
        }
    }

    /** Best-effort final collection right before the Core engine or TUN stops. */
    suspend fun flushBeforeStop(): UsageCollectOutcome = collectOnce()

    suspend fun collectOnce(): UsageCollectOutcome = collectMutex.withLock {
        collectOnceLocked()
    }

    private suspend fun collectOnceLocked(): UsageCollectOutcome {
        val batch = try {
            takeBatch()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onWarning("usage.take failed: ${t.message}")
            return UsageCollectOutcome.TakeFailed(t)
        } ?: return UsageCollectOutcome.RpcUnavailable

        // `usage.take` succeeded against Concord, so native recording is definitely active again.
        if (pendingRecordingRestart) {
            clearPendingRecordingRestart()
        }

        // Concord schema: id == 0 is the empty batch (nothing to store or ack).
        if (batch.id <= 0L) {
            return UsageCollectOutcome.Empty
        }

        val instanceId = currentCoreInstanceId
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

        val committedNow = try {
            store.recordBatchIfAbsent(
                coreInstanceId = instanceId,
                batchId = batch.id,
                rows = rows,
                nowDayEpoch = nowDay,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onWarning("Usage persistence failed for batch ${batch.id}: ${t.message}")
            return UsageCollectOutcome.StoreFailed(batch.id, t)
        }

        return try {
            ackBatch(batch.id)
            if (committedNow) {
                UsageCollectOutcome.Collected(batch.id, rows.size)
            } else {
                UsageCollectOutcome.AckedRetry(batch.id)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onWarning("usage.ack failed for batch ${batch.id}: ${t.message}")
            UsageCollectOutcome.AckFailed(batch.id, t)
        }
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 120_000L
        val DEFAULT_RESTART_RETRY_DELAYS_MS = listOf(2_000L, 5_000L, 15_000L)
    }
}

/**
 * Pure boundary decision for `usage.stop` before wiping local SQLite usage history:
 * - If an initialized Core RPC client is reachable, always call `usage.stop`.
 * - Otherwise, if the native Core instance has been initialized (or VPN/local proxy is running),
 *   refuse to clear locally so old uncollected Rust batches cannot reappear after reconnect.
 * - Only when the native Core has never been started in this process is a pure local clear safe.
 */
internal suspend fun stopUsageRecordingForCoreBoundary(
    rpcAvailable: Boolean,
    nativeCoreInitialized: Boolean,
    vpnOrProxyRunning: Boolean,
    callUsageStop: suspend () -> Unit,
) {
    when {
        rpcAvailable -> callUsageStop()
        nativeCoreInitialized || vpnOrProxyRunning ->
            throw IllegalStateException("原生核心已启动但 RPC 暂不可用，无法重置流量计量边界")
        else -> Unit
    }
}
