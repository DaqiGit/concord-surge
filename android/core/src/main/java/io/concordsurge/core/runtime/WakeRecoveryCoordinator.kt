package io.concordsurge.core.runtime

import io.concordsurge.shared.model.RequestRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

internal enum class WakeRecoveryOutcomeKind {
    RESET_FAILED_FULL_RECOVERY,
    NO_ACTIVE_PROXIES,
    ALL_HEALTHY_FIRST_TRY,
    ALL_RECOVERED_ON_RETRY,
    PARTIAL_NODE_FAILURE_CLOSED,
    ALL_FAILED_FULL_RECOVERY,
}

internal data class WakeRecoveryOutcome(
    val kind: WakeRecoveryOutcomeKind,
    val probedNodes: List<String> = emptyList(),
    val failedNodes: List<String> = emptyList(),
    val closedConnectionIds: List<Long> = emptyList(),
)

/**
 * Pure-JVM coordinator for gentle screen-wake / Doze-exit recovery:
 *
 * 1. Calls `network.reset` (flushes DNS upstream sockets without tearing down user flows or
 *    clearing smart-group memory). If `network.reset` itself fails, immediately falls back to
 *    `network.update(interfaceChanged = true)`.
 * 2. Picks up to 3 active proxy nodes currently carrying traffic (ordered by active connection count,
 *    skipping built-ins like `DIRECT` / `REJECT*` / `PASS` / `COMPATIBLE` and `isDropping` flows).
 * 3. Probes those nodes concurrently; if any fail, waits 1500ms and retries failed nodes once:
 *    - All healthy (first try or retry) -> keep every connection alive.
 *    - All probed nodes fail twice -> trigger full `network.update(interfaceChanged = true)`.
 *    - Some nodes healthy, specific node(s) fail twice -> close only connections on the failed node(s).
 */
internal object WakeRecoveryCoordinator {

    const val MAX_PROBED_NODES = 3
    const val PROBE_TIMEOUT_MS = 3_000
    const val RETRY_DELAY_MS = 1_500L
    const val CLOSE_BATCH_SIZE = 200
    const val PROBE_URL = "https://www.gstatic.com/generate_204"

    private val BUILTIN_EXACT = setOf("DIRECT", "PASS", "PASS-RULE", "COMPATIBLE")

    internal fun isBuiltInOutbound(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return true
        val upper = clean.uppercase()
        return upper in BUILTIN_EXACT || upper.startsWith("REJECT")
    }

    /**
     * Picks up to [maxNodes] active proxy nodes currently carrying traffic, ranked by descending
     * active connection count (stable tie-breaker by name).
     */
    fun selectTopActiveProxyNodes(
        activeRecords: List<RequestRecord>,
        maxNodes: Int = MAX_PROBED_NODES,
    ): List<String> {
        if (maxNodes <= 0 || activeRecords.isEmpty()) return emptyList()
        val counts = LinkedHashMap<String, Int>()
        for (rec in activeRecords) {
            if (!rec.isEffectiveActive) continue
            val node = rec.exitNode.trim()
            if (isBuiltInOutbound(node)) continue
            counts[node] = (counts[node] ?: 0) + 1
        }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(maxNodes)
            .map { it.key }
    }

    /**
     * Selects active non-dropping connections whose [RequestRecord.beganMs] predates [cutoffMs]
     * (i.e. opened before the device entered sleep/Doze and prone to NAT half-open stalls).
     */
    fun selectStaleActiveConnectionIds(
        activeRecords: List<RequestRecord>,
        cutoffMs: Long,
    ): List<Long> {
        if (cutoffMs <= 0L || activeRecords.isEmpty()) return emptyList()
        return activeRecords
            .asSequence()
            .filter { it.isEffectiveActive && it.beganMs in 1L..cutoffMs }
            .map { it.id }
            .distinct()
            .toList()
    }

    suspend fun recover(
        dnsServers: List<String>?,
        resetNetwork: suspend () -> Unit,
        syncDnsOnly: suspend (List<String>) -> Unit = {},
        triggerFullReset: (List<String>?) -> Unit,
        activeRecords: () -> List<RequestRecord>,
        probeProxy: suspend (String) -> Boolean,
        closeConnectionsBatch: suspend (List<Long>) -> Unit,
        delayFn: suspend (Long) -> Unit = { delay(it) },
        onWarning: (String, Throwable) -> Unit = { _, _ -> },
        retryDelayMs: Long = RETRY_DELAY_MS,
        maxProbedNodes: Int = MAX_PROBED_NODES,
        closeBatchSize: Int = CLOSE_BATCH_SIZE,
        staleConnectionBeforeMs: Long? = null,
    ): WakeRecoveryOutcome {
        // 1. Gentle DNS/upstream socket reset first; escalate immediately if RPC itself fails.
        try {
            resetNetwork()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            onWarning("network.reset failed, escalating to full reset", err)
            triggerFullReset(dnsServers)
            return WakeRecoveryOutcome(kind = WakeRecoveryOutcomeKind.RESET_FAILED_FULL_RECOVERY)
        }

        if (!dnsServers.isNullOrEmpty()) {
            try {
                syncDnsOnly(dnsServers)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                onWarning("wake DNS sync warning", err)
            }
        }

        // 2. Choose up to 3 active proxy nodes carrying traffic.
        val targets = selectTopActiveProxyNodes(activeRecords(), maxNodes = maxProbedNodes)
        if (targets.isEmpty()) {
            val staleIds = closeStaleIfRequested(
                activeRecords = activeRecords,
                cutoffMs = staleConnectionBeforeMs,
                closeBatchSize = closeBatchSize,
                closeConnectionsBatch = closeConnectionsBatch,
                onWarning = onWarning,
            )
            return WakeRecoveryOutcome(
                kind = WakeRecoveryOutcomeKind.NO_ACTIVE_PROXIES,
                closedConnectionIds = staleIds,
            )
        }

        // 3. First concurrent probe.
        val firstFailed = probeAll(targets, probeProxy)
        if (firstFailed.isEmpty()) {
            val staleIds = closeStaleIfRequested(
                activeRecords = activeRecords,
                cutoffMs = staleConnectionBeforeMs,
                closeBatchSize = closeBatchSize,
                closeConnectionsBatch = closeConnectionsBatch,
                onWarning = onWarning,
            )
            return WakeRecoveryOutcome(
                kind = WakeRecoveryOutcomeKind.ALL_HEALTHY_FIRST_TRY,
                probedNodes = targets,
                closedConnectionIds = staleIds,
            )
        }

        // 4. Wait and retry failed nodes once.
        delayFn(retryDelayMs)
        val stillFailed = probeAll(firstFailed, probeProxy)
        if (stillFailed.isEmpty()) {
            val staleIds = closeStaleIfRequested(
                activeRecords = activeRecords,
                cutoffMs = staleConnectionBeforeMs,
                closeBatchSize = closeBatchSize,
                closeConnectionsBatch = closeConnectionsBatch,
                onWarning = onWarning,
            )
            return WakeRecoveryOutcome(
                kind = WakeRecoveryOutcomeKind.ALL_RECOVERED_ON_RETRY,
                probedNodes = targets,
                closedConnectionIds = staleIds,
            )
        }

        // 5. All probed nodes failed twice -> link/NAT is dead; escalate to full reset.
        if (stillFailed.size >= targets.size) {
            triggerFullReset(dnsServers)
            return WakeRecoveryOutcome(
                kind = WakeRecoveryOutcomeKind.ALL_FAILED_FULL_RECOVERY,
                probedNodes = targets,
                failedNodes = stillFailed,
            )
        }

        // 6. Partial failure -> close active connections on twice-failed nodes (plus any pre-sleep stale flows).
        val failedSet = stillFailed.toSet()
        val currentActive = activeRecords()
        val failedIds = currentActive
            .asSequence()
            .filter { it.isEffectiveActive && it.exitNode.trim() in failedSet }
            .map { it.id }
            .toList()
        val staleIds = staleConnectionBeforeMs?.let { selectStaleActiveConnectionIds(currentActive, it) }.orEmpty()
        val idsToClose = (failedIds + staleIds).distinct()
        if (idsToClose.isNotEmpty()) {
            val safeBatch = closeBatchSize.coerceAtLeast(1)
            for (batch in idsToClose.chunked(safeBatch)) {
                try {
                    closeConnectionsBatch(batch)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    onWarning("partial wake connection.close warning", err)
                }
            }
        }
        return WakeRecoveryOutcome(
            kind = WakeRecoveryOutcomeKind.PARTIAL_NODE_FAILURE_CLOSED,
            probedNodes = targets,
            failedNodes = stillFailed,
            closedConnectionIds = idsToClose,
        )
    }

    private suspend fun closeStaleIfRequested(
        activeRecords: () -> List<RequestRecord>,
        cutoffMs: Long?,
        closeBatchSize: Int,
        closeConnectionsBatch: suspend (List<Long>) -> Unit,
        onWarning: (String, Throwable) -> Unit,
    ): List<Long> {
        if (cutoffMs == null || cutoffMs <= 0L) return emptyList()
        val staleIds = selectStaleActiveConnectionIds(activeRecords(), cutoffMs)
        if (staleIds.isEmpty()) return emptyList()
        val safeBatch = closeBatchSize.coerceAtLeast(1)
        for (batch in staleIds.chunked(safeBatch)) {
            try {
                closeConnectionsBatch(batch)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                onWarning("stale wake connection.close warning", err)
            }
        }
        return staleIds
    }

    private suspend fun probeAll(
        nodes: List<String>,
        probeProxy: suspend (String) -> Boolean,
    ): List<String> = coroutineScope {
        val results = nodes.map { node ->
            async {
                val ok = try {
                    probeProxy(node)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
                node to ok
            }
        }.awaitAll()
        results.filterNot { it.second }.map { it.first }
    }
}
