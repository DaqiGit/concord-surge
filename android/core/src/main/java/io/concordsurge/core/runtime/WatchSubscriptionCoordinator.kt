package io.concordsurge.core.runtime

import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.StreamHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Coordinates `connection.watch` and `dns.watch` subscriptions across UI visibility transitions:
 * - B1: Single source of truth for `counters`: enabled only when UI is visible (background relies on
 *   Concord's guaranteed final totals on `closed` events).
 * - B2/C1/C2: Subscribe-before-cancel handoff with overlap-scoped deduplication cleared as soon as
 *   old streams are cancelled and their enqueued RPC callbacks finish draining (including on error
 *   or cancellation); atomic visibility/effectiveForeground/debounce state under a single lock so
 *   stale background debounce jobs can never overwrite a newer foreground transition.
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
    private val backgroundBatchMs: Int = BACKGROUND_BATCH_MS,
    private val debounceDelay: suspend (Long) -> Unit = { delay(it) },
) {
    private val stateLock = Any()

    @Volatile
    private var uiVisible: Boolean = false

    @Volatile
    private var effectiveForeground: Boolean = false

    private var visibilityGeneration: Long = 0L
    private var pendingBackgroundJob: Job? = null

    @Volatile
    private var connectionStream: StreamHandle? = null

    @Volatile
    private var connectionStreamToken: Any? = null
    private var connectionCountersEnabled: Boolean = false
    private var connectionBatchMs: Int? = null

    @Volatile
    private var dnsStream: StreamHandle? = null
    private var dnsBatchMs: Int? = null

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
        connectionStream = null
        connectionStreamToken = null
        connectionCountersEnabled = false
        connectionBatchMs = null
        dnsStream = null
        dnsBatchMs = null
        observability.onWatchSessionReset()
    }

    /**
     * Synchronizes both `connection.watch` and `dns.watch` using subscribe-before-cancel handoff.
     * Caller must hold the runtime lifecycle lock so transitions serialize cleanly.
     */
    suspend fun syncLocked(client: JsonRpcClient) {
        val wantCounters = desiredConnectionCounters()
        val wantBatchMs = desiredBatchMs()

        val connNeedsChange = connectionStream == null ||
            connectionCountersEnabled != wantCounters ||
            connectionBatchMs != wantBatchMs
        val dnsNeedsChange = dnsStream == null || dnsBatchMs != wantBatchMs
        if (!connNeedsChange && !dnsNeedsChange) return

        val isFreshNonHandoff = connectionStream == null && dnsStream == null
        if (isFreshNonHandoff) {
            observability.onWatchSessionReset()
        }

        val overlapStarted = (connNeedsChange && connectionStream != null) || (dnsNeedsChange && dnsStream != null)
        if (overlapStarted) {
            observability.beginWatchHandoffOverlap()
        }

        var oldConnStream: StreamHandle? = null
        var missingConnIds: Set<Long> = emptySet()
        var oldDnsStream: StreamHandle? = null
        var firstError: Throwable? = null

        try {
            if (connNeedsChange) {
                val connHandoff = prepareConnectionWatchLocked(client, counters = wantCounters, batchMs = wantBatchMs)
                oldConnStream = connHandoff?.oldStream
                missingConnIds = connHandoff?.missingActiveIds ?: emptySet()
            }

            if (dnsNeedsChange) {
                try {
                    oldDnsStream = prepareDnsWatchLocked(client, batchMs = wantBatchMs)
                } catch (t: Throwable) {
                    firstError = t
                }
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    if (oldConnStream != null || oldDnsStream != null) {
                        oldConnStream?.let { runCatching { client.sendCredit(it.subId, 0) } }
                        oldDnsStream?.let { runCatching { client.sendCredit(it.subId, 0) } }
                        if (handoffGraceMs > 0L) {
                            delay(handoffGraceMs)
                        }
                        oldConnStream?.let { runCatching { it.cancel() } }
                        oldDnsStream?.let { runCatching { it.cancel() } }
                        // Wait until all callbacks already enqueued on the RPC frame loop finish.
                        runCatching { client.drainInbox() }
                        if (missingConnIds.isNotEmpty()) {
                            onCountsUpdated(observability.reconcileMissingAfterHandoff(missingConnIds))
                        }
                    }
                } finally {
                    if (overlapStarted) {
                        observability.endWatchHandoffOverlap()
                    }
                }
            }
        }
        if (firstError != null) throw firstError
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
        val existing = connectionStream
        if (existing != null && connectionCountersEnabled == counters && connectionBatchMs == batchMs) {
            return null
        }
        val params = buildJsonObject {
            put("counters", counters)
            if (batchMs != null) put("maxBatchMs", batchMs)
        }
        val isHandoff = existing != null
        var capturedMissing: Set<Long> = emptySet()
        val generation = Any()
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
                onCountsUpdated(observability.applyConnectionDeltas(events))
            },
            onResync = {
                // Ignore resync fired by an old stream already replaced by a newer handoff.
                val currentToken = connectionStreamToken
                if (currentToken != null && currentToken !== generation) return@subscribe
                log("connection.watch requested resync; resubscribing")
                observability.recordExportStreamGap(1L, reason = "stream_resync")
                onResyncResubscribe(client) { liveClient ->
                    val tokenNow = connectionStreamToken
                    if (tokenNow != null && tokenNow !== generation) return@onResyncResubscribe
                    connectionStream?.cancel()
                    connectionStream = null
                    connectionStreamToken = null
                    connectionBatchMs = null
                    runCatching { syncLocked(liveClient) }
                        .onFailure { log("Resubscribing connection.watch failed: ${it.message}") }
                }
            },
        )
        connectionStream = newStream
        connectionStreamToken = generation
        connectionCountersEnabled = counters
        connectionBatchMs = batchMs
        return existing?.let { ConnectionHandoff(oldStream = it, missingActiveIds = capturedMissing) }
    }

    private suspend fun prepareDnsWatchLocked(
        client: JsonRpcClient,
        batchMs: Int?,
    ): StreamHandle? {
        val existing = dnsStream
        if (existing != null && dnsBatchMs == batchMs) return null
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
        dnsStream = newStream
        dnsBatchMs = batchMs
        return existing
    }

    companion object {
        const val DEFAULT_BACKGROUND_DEBOUNCE_MS = 3_000L
        const val DEFAULT_HANDOFF_GRACE_MS = 50L
        const val BACKGROUND_BATCH_MS = 1_000
    }
}
