package io.concordsurge.core.runtime

import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.StreamHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates `connection.watch` and `dns.watch` subscriptions across UI visibility transitions:
 * - B1: Single source of truth for `counters`: enabled only when UI is visible (background relies on
 *   Concord's guaranteed final totals on `closed` events).
 * - B2: Subscribe-before-cancel handoff with bounded flush grace window so connections opened/closed
 *   during subscription switch are never lost and old subscriptions stay alive if the new one fails;
 *   debounces transitions to background while applying foreground transitions immediately.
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
) {
    private val uiVisible = AtomicBoolean(false)
    private val effectiveForeground = AtomicBoolean(false)

    private val debounceLock = Any()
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

    fun isUiVisibleNow(): Boolean = uiVisible.get()

    fun isEffectiveForegroundNow(): Boolean = effectiveForeground.get()

    /** Single source of truth for whether `connection.watch` requests per-connection running counters. */
    fun desiredConnectionCounters(): Boolean = effectiveForeground.get()

    /** Foreground uses Concord default (16 ms, omitted); background batches up to [backgroundBatchMs]. */
    fun desiredBatchMs(): Int? = if (effectiveForeground.get()) null else backgroundBatchMs

    fun setUiVisible(visible: Boolean): Boolean {
        val changed = uiVisible.getAndSet(visible) != visible
        if (!changed) return false
        if (visible) {
            synchronized(debounceLock) {
                pendingBackgroundJob?.cancel()
                pendingBackgroundJob = null
            }
            effectiveForeground.set(true)
            onScheduleSync(false)
        } else {
            val delayMs = backgroundDebounceMs.coerceAtLeast(0L)
            if (delayMs == 0L) {
                synchronized(debounceLock) {
                    pendingBackgroundJob?.cancel()
                    pendingBackgroundJob = null
                }
                effectiveForeground.set(false)
                onScheduleSync(true)
            } else {
                synchronized(debounceLock) {
                    pendingBackgroundJob?.cancel()
                    pendingBackgroundJob = scope.launch {
                        delay(delayMs)
                        if (!uiVisible.get()) {
                            effectiveForeground.set(false)
                            onScheduleSync(true)
                        }
                    }
                }
            }
        }
        return true
    }

    fun resetSession() {
        connectionStream = null
        connectionStreamToken = null
        connectionCountersEnabled = false
        connectionBatchMs = null
        dnsStream = null
        dnsBatchMs = null
    }

    /**
     * Synchronizes both `connection.watch` and `dns.watch` using subscribe-before-cancel handoff.
     * Caller must hold the runtime lifecycle lock so transitions serialize cleanly.
     */
    suspend fun syncLocked(client: JsonRpcClient) {
        val wantCounters = desiredConnectionCounters()
        val wantBatchMs = desiredBatchMs()

        var oldConnStream: StreamHandle? = null
        var missingConnIds: Set<Long> = emptySet()
        var oldDnsStream: StreamHandle? = null
        var firstError: Throwable? = null

        try {
            val connHandoff = prepareConnectionWatchLocked(client, counters = wantCounters, batchMs = wantBatchMs)
            oldConnStream = connHandoff?.oldStream
            missingConnIds = connHandoff?.missingActiveIds ?: emptySet()

            try {
                oldDnsStream = prepareDnsWatchLocked(client, batchMs = wantBatchMs)
            } catch (t: Throwable) {
                firstError = t
            }
        } finally {
            if (oldConnStream != null || oldDnsStream != null) {
                oldConnStream?.let { runCatching { client.sendCredit(it.subId, 0) } }
                oldDnsStream?.let { runCatching { client.sendCredit(it.subId, 0) } }
                if (handoffGraceMs > 0L) {
                    delay(handoffGraceMs)
                }
                oldConnStream?.let { runCatching { it.cancel() } }
                oldDnsStream?.let { runCatching { it.cancel() } }
                if (missingConnIds.isNotEmpty()) {
                    onCountsUpdated(observability.reconcileMissingAfterHandoff(missingConnIds))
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
