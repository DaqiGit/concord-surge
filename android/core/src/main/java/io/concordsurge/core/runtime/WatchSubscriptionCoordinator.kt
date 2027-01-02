package io.concordsurge.core.runtime

import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.RpcException
import io.concordsurge.core.rpc.StreamHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates `connection.watch` and `dns.watch` subscriptions across UI visibility transitions:
 * - B1: Single source of truth for `counters`: enabled only when UI is visible (background relies on
 *   Concord's guaranteed final totals on `closed` events).
 * - B2/C1/C2/F1:
 *   - Subscribe-before-cancel handoff: new streams subscribe first, then old streams receive
 *     `$/credit(n=0)` and drain in-flight batches while local registrations remain active, before
 *     `$/cancel` and frame-loop-ordered unregistration. Unconfirmed drain or synthetic closure
 *     records an explicit export gap.
 *   - Overlap deduplication is keyed by `(id, beganMs/timeMs)` and retained for a bounded TTL
 *     ([handoffDedupRetainMs] > 1000 ms background batch window) and entry cap across rapid
 *     switches, and cleared immediately on session reset.
 *   - Pre-registered attempt generations guarded by [streamStateLock] detect `$/resync` arriving
 *     before `subscribe()` returns, keeping the old stream alive and retrying with bounded backoff.
 * - B3: Raises `maxBatchMs` to 1000 ms in background for `connection.watch` and `dns.watch`, while
 *   keeping the default 16 ms batching when UI is visible.
 */
internal class WatchSubscriptionCoordinator(
    private val scope: CoroutineScope,
    private val observability: ObservabilityStore,
    private val onCountsUpdated: (ObservabilityStore.Counts) -> Unit,
    private val onScheduleSync: (releaseMemory: Boolean) -> Unit,
    private val onResyncResubscribe: (JsonRpcClient, suspend (JsonRpcClient) -> Unit) -> Unit,
    private val log: (String) -> Unit = {},
    private val backgroundDebounceMs: Long = DEFAULT_BACKGROUND_DEBOUNCE_MS,
    private val handoffGraceMs: Long = DEFAULT_HANDOFF_GRACE_MS,
    private val handoffDedupRetainMs: Long = ObservabilityStore.DEFAULT_HANDOFF_DEDUP_RETAIN_MS,
    private val backgroundBatchMs: Int = BACKGROUND_BATCH_MS,
    private val maxEarlyResyncRetries: Int = DEFAULT_MAX_EARLY_RESYNC_RETRIES,
    private val resyncRetryBackoffMs: Long = DEFAULT_RESYNC_RETRY_BACKOFF_MS,
    private val recoveryBackoffInitialMs: Long = DEFAULT_RECOVERY_BACKOFF_INITIAL_MS,
    private val recoveryBackoffMaxMs: Long = DEFAULT_RECOVERY_BACKOFF_MAX_MS,
    private val debounceDelay: suspend (Long) -> Unit = { delay(it) },
    private val retryDelay: suspend (Long) -> Unit = { delay(it) },
    private val recoveryDelay: suspend (Long) -> Unit = { delay(it) },
) {
    private val stateLock = Any()
    private val streamStateLock = Any()
    private val nextAttemptId = AtomicLong(0L)

    private class StreamAttempt(val id: Long) {
        val resynced = AtomicBoolean(false)
    }

    @Volatile
    private var uiVisible: Boolean = false

    @Volatile
    private var effectiveForeground: Boolean = false

    private var visibilityGeneration: Long = 0L
    private var pendingBackgroundJob: Job? = null

    @Volatile
    private var connectionStream: StreamHandle? = null

    @Volatile
    private var connectionStreamAttempt: StreamAttempt? = null
    private var connectionCountersEnabled: Boolean = false
    private var connectionBatchMs: Int? = null

    @Volatile
    private var dnsStream: StreamHandle? = null
    private var dnsBatchMs: Int? = null

    private var recoveryJob: Job? = null
    private var recoveryClient: JsonRpcClient? = null
    private var recoveryAttemptCount: Int = 0

    fun isUiVisibleNow(): Boolean = uiVisible

    fun isEffectiveForegroundNow(): Boolean = effectiveForeground

    /** Single source of truth for whether `connection.watch` requests per-connection running counters. */
    fun desiredConnectionCounters(): Boolean = effectiveForeground

    /** Foreground uses Concord default (16 ms, omitted); background batches up to [backgroundBatchMs]. */
    fun desiredBatchMs(): Int? = if (effectiveForeground) null else backgroundBatchMs

    fun setUiVisible(visible: Boolean): Boolean {
        var scheduleForegroundSync = false
        var scheduleBackgroundSync = false
        var jobToCancel: Job? = null

        synchronized(stateLock) {
            if (uiVisible == visible) return false
            uiVisible = visible
            val gen = ++visibilityGeneration
            jobToCancel = pendingBackgroundJob
            pendingBackgroundJob = null

            if (visible) {
                effectiveForeground = true
                scheduleForegroundSync = true
            } else {
                val delayMs = backgroundDebounceMs.coerceAtLeast(0L)
                if (delayMs == 0L) {
                    effectiveForeground = false
                    scheduleBackgroundSync = true
                } else {
                    pendingBackgroundJob = scope.launch {
                        debounceDelay(delayMs)
                        onBackgroundDebounceElapsed(gen)
                    }
                }
            }
        }

        // Never invoke external callbacks or cancel jobs while holding stateLock.
        jobToCancel?.cancel()
        if (scheduleForegroundSync) {
            onScheduleSync(false)
        } else if (scheduleBackgroundSync) {
            onScheduleSync(true)
        }
        return true
    }

    internal fun onBackgroundDebounceElapsed(expectedGeneration: Long) {
        val shouldSync = synchronized(stateLock) {
            if (uiVisible || visibilityGeneration != expectedGeneration) {
                false
            } else {
                pendingBackgroundJob = null
                effectiveForeground = false
                true
            }
        }
        if (shouldSync) {
            onScheduleSync(true)
        }
    }

    fun resetSession() {
        val jobToCancel: Job?
        synchronized(streamStateLock) {
            connectionStream = null
            connectionStreamAttempt = null
            connectionCountersEnabled = false
            connectionBatchMs = null
            dnsStream = null
            dnsBatchMs = null
            jobToCancel = recoveryJob
            recoveryJob = null
            recoveryClient = null
            recoveryAttemptCount = 0
        }
        jobToCancel?.cancel()
        observability.onWatchSessionReset()
    }

    private fun cancelRecoveryLocked(): Job? {
        val job = recoveryJob
        recoveryJob = null
        recoveryClient = null
        recoveryAttemptCount = 0
        return job
    }

    private fun scheduleRecovery(client: JsonRpcClient) {
        if (!client.isOpen()) return
        var oldJobToCancel: Job? = null
        synchronized(streamStateLock) {
            if (recoveryClient === client && recoveryJob?.isActive == true) return
            if (recoveryClient !== client) {
                oldJobToCancel = recoveryJob
                recoveryClient = client
                recoveryAttemptCount = 0
            }
            val delayMs = (recoveryBackoffInitialMs.coerceAtLeast(0L) shl recoveryAttemptCount.coerceAtMost(5))
                .coerceAtMost(recoveryBackoffMaxMs.coerceAtLeast(0L))
            recoveryAttemptCount++
            var launchedJob: Job? = null
            launchedJob = scope.launch {
                if (delayMs > 0L) recoveryDelay(delayMs)
                val shouldRun = synchronized(streamStateLock) {
                    if (recoveryClient !== client || recoveryJob !== launchedJob) {
                        false
                    } else {
                        recoveryJob = null
                        true
                    }
                }
                if (!shouldRun || !client.isOpen()) return@launch
                onResyncResubscribe(client) { liveClient ->
                    runCatching { syncLocked(liveClient) }
                        .onFailure { log("Watch recovery sync failed: ${it.message}") }
                }
            }
            recoveryJob = launchedJob
        }
        oldJobToCancel?.cancel()
    }

    /**
     * Synchronizes both `connection.watch` and `dns.watch` using subscribe-before-cancel handoff.
     * Caller must hold the runtime lifecycle lock so transitions serialize cleanly.
     */
    suspend fun syncLocked(client: JsonRpcClient) {
        val wantCounters = desiredConnectionCounters()
        val wantBatchMs = desiredBatchMs()

        val connNeedsChange: Boolean
        val dnsNeedsChange: Boolean
        val isFreshNonHandoff: Boolean
        val overlapStarted: Boolean
        synchronized(streamStateLock) {
            val activeConn = connectionStream?.takeIf { it.isActive }
            if (connectionStream != null && activeConn == null) {
                connectionStream = null
                connectionStreamAttempt = null
                connectionBatchMs = null
            }
            val activeDns = dnsStream?.takeIf { it.isActive }
            if (dnsStream != null && activeDns == null) {
                dnsStream = null
                dnsBatchMs = null
            }
            connNeedsChange = activeConn == null ||
                connectionCountersEnabled != wantCounters ||
                connectionBatchMs != wantBatchMs
            dnsNeedsChange = activeDns == null || dnsBatchMs != wantBatchMs
            isFreshNonHandoff = activeConn == null && activeDns == null
            overlapStarted = (connNeedsChange && activeConn != null) || (dnsNeedsChange && activeDns != null)
        }
        if (!connNeedsChange && !dnsNeedsChange) return

        if (isFreshNonHandoff) {
            observability.onWatchSessionReset()
        }

        if (overlapStarted) {
            observability.beginWatchHandoffOverlap()
        }

        var oldConnStream: StreamHandle? = null
        var missingConnIds: Set<Long> = emptySet()
        var oldDnsStream: StreamHandle? = null
        var firstError: Throwable? = null

        try {
            if (connNeedsChange) {
                try {
                    val connHandoff = prepareConnectionWatchLocked(client, counters = wantCounters, batchMs = wantBatchMs)
                    oldConnStream = connHandoff?.oldStream
                    missingConnIds = connHandoff?.missingActiveIds ?: emptySet()
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    firstError = t
                }
            }

            if (dnsNeedsChange) {
                try {
                    oldDnsStream = prepareDnsWatchLocked(client, batchMs = wantBatchMs)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    if (firstError == null) firstError = t
                }
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    val toDrain = listOfNotNull(oldConnStream, oldDnsStream)
                    if (toDrain.isNotEmpty()) {
                        val drainResults = runCatching {
                            client.flushAndCancelStreams(toDrain, graceMs = handoffGraceMs)
                        }.getOrNull()
                        if (oldConnStream != null) {
                            val connDrain = drainResults?.get(oldConnStream)
                            if (connDrain == null || !connDrain.drainedCleanly) {
                                observability.recordExportStreamGap(1L, reason = "handoff_drain_incomplete")
                            }
                        }
                        if (missingConnIds.isNotEmpty()) {
                            onCountsUpdated(observability.reconcileMissingAfterHandoff(missingConnIds))
                        }
                    }
                } finally {
                    if (overlapStarted) {
                        // Always retain dedup records once overlap began (even if handoff failed) so
                        // events delivered on one stream during overlap are not duplicated by the other.
                        observability.endWatchHandoffOverlap(retainMs = handoffDedupRetainMs)
                    }
                }
            }
        }
        if (firstError != null) {
            scheduleRecovery(client)
            throw firstError
        }
        val toCancel = synchronized(streamStateLock) {
            val allInSync = connectionStream?.isActive == true &&
                connectionCountersEnabled == wantCounters &&
                connectionBatchMs == wantBatchMs &&
                dnsStream?.isActive == true &&
                dnsBatchMs == wantBatchMs
            if (allInSync) cancelRecoveryLocked() else null
        }
        toCancel?.cancel()
    }

    private data class ConnectionHandoff(
        val oldStream: StreamHandle,
        val missingActiveIds: Set<Long>,
    )

    private suspend fun prepareConnectionWatchLocked(
        client: JsonRpcClient,
        counters: Boolean,
        batchMs: Int?,
    ): ConnectionHandoff? {
        val existing = synchronized(streamStateLock) {
            val cur = connectionStream?.takeIf { it.isActive }
            if (cur != null && connectionCountersEnabled == counters && connectionBatchMs == batchMs) {
                return null
            }
            cur
        }
        val params = buildJsonObject {
            put("counters", counters)
            if (batchMs != null) put("maxBatchMs", batchMs)
        }
        val isHandoff = existing != null
        val maxAttempts = 1 + maxEarlyResyncRetries.coerceAtLeast(0)

        for (attemptIdx in 0 until maxAttempts) {
            var capturedMissing: Set<Long> = emptySet()
            // Pre-register attempt identity BEFORE sending subscribe so an immediate $/resync
            // arriving prior to subscribe() returning is captured rather than ignored.
            val attempt = StreamAttempt(nextAttemptId.incrementAndGet())
            val newStream = client.subscribe(
                method = "connection.watch",
                params = params,
                onSnapshot = { snapshot ->
                    if (isHandoff) {
                        val (counts, missing) = observability.applyConnectionSnapshotHandoff(snapshot)
                        capturedMissing = missing
                        onCountsUpdated(counts)
                    } else {
                        onCountsUpdated(observability.applyConnectionSnapshot(snapshot))
                    }
                },
                onEvents = { events, dropped ->
                    if (dropped > 0) {
                        observability.recordExportStreamGap(dropped.toLong(), reason = "stream_dropped")
                    }
                    observability.applyConnectionDeltasIfChanged(events)?.let(onCountsUpdated)
                },
                onResync = {
                    val shouldTriggerResubscribe = synchronized(streamStateLock) {
                        attempt.resynced.set(true)
                        connectionStreamAttempt === attempt
                    }
                    if (!shouldTriggerResubscribe) return@subscribe
                    log("connection.watch requested resync; resubscribing")
                    observability.recordExportStreamGap(1L, reason = "stream_resync")
                    onResyncResubscribe(client) { liveClient ->
                        val stillCurrent = synchronized(streamStateLock) {
                            if (connectionStreamAttempt !== attempt) {
                                false
                            } else {
                                connectionStream?.cancel()
                                connectionStream = null
                                connectionStreamAttempt = null
                                connectionBatchMs = null
                                true
                            }
                        }
                        if (!stillCurrent) return@onResyncResubscribe
                        runCatching { syncLocked(liveClient) }
                            .onFailure { log("Resubscribing connection.watch failed: ${it.message}") }
                    }
                },
            )

            // Cancel newStream on ANY exception or cancellation before it is committed as current.
            var committed = false
            try {
                // Wait for any already-queued frame (such as an immediate $/resync sent back-to-back
                // with the subscribe reply) before committing the handle as current.
                client.drainInbox()

                committed = synchronized(streamStateLock) {
                    if (attempt.resynced.get() || !newStream.isActive) {
                        false
                    } else {
                        connectionStream = newStream
                        connectionStreamAttempt = attempt
                        connectionCountersEnabled = counters
                        connectionBatchMs = batchMs
                        true
                    }
                }
            } finally {
                if (!committed) {
                    runCatching { newStream.cancel() }
                }
            }
            if (committed) {
                return existing?.let { ConnectionHandoff(oldStream = it, missingActiveIds = capturedMissing) }
            }

            // New stream died before commit: keep `existing` alive and retry with backoff.
            log("connection.watch received \$/resync before commit (attempt ${attemptIdx + 1}/$maxAttempts)")
            if (attemptIdx + 1 < maxAttempts) {
                val backoffMs = (resyncRetryBackoffMs.coerceAtLeast(0L) shl attemptIdx.coerceAtMost(4))
                if (backoffMs > 0L) retryDelay(backoffMs)
            }
        }

        observability.recordExportStreamGap(1L, reason = "stream_resync")
        throw RpcException(
            kind = "resync",
            message = "connection.watch invalidated by \$/resync before commit after $maxAttempts attempts",
        )
    }

    private suspend fun prepareDnsWatchLocked(
        client: JsonRpcClient,
        batchMs: Int?,
    ): StreamHandle? {
        val existing = synchronized(streamStateLock) {
            val cur = dnsStream?.takeIf { it.isActive }
            if (cur != null && dnsBatchMs == batchMs) return null
            cur
        }
        val params = if (batchMs != null) {
            buildJsonObject { put("maxBatchMs", batchMs) }
        } else {
            JsonObject(emptyMap())
        }
        val newStream = client.subscribe(
            method = "dns.watch",
            params = params,
            onEvents = { events, _ ->
                onCountsUpdated(observability.appendDnsEntries(events))
            },
        )
        var committed = false
        try {
            synchronized(streamStateLock) {
                dnsStream = newStream
                dnsBatchMs = batchMs
                committed = true
            }
        } finally {
            if (!committed) {
                runCatching { newStream.cancel() }
            }
        }
        return existing
    }

    companion object {
        const val DEFAULT_BACKGROUND_DEBOUNCE_MS = 3_000L
        const val DEFAULT_HANDOFF_GRACE_MS = 150L
        const val BACKGROUND_BATCH_MS = 1_000
        const val DEFAULT_MAX_EARLY_RESYNC_RETRIES = 3
        const val DEFAULT_RESYNC_RETRY_BACKOFF_MS = 100L
        const val DEFAULT_RECOVERY_BACKOFF_INITIAL_MS = 1_000L
        const val DEFAULT_RECOVERY_BACKOFF_MAX_MS = 30_000L
    }
}
