package io.concordsurge.core.runtime

import io.concordsurge.shared.model.QuicBlockMode
import io.concordsurge.shared.model.RequestRecord
import kotlinx.coroutines.CancellationException

/**
 * Pure-JVM helper for closing already-open UDP/443 (QUIC) sessions when the user switches
 * [QuicBlockMode] to [QuicBlockMode.PROXY] or [QuicBlockMode.ALL], so existing half-open
 * QUIC flows do not stall instead of falling back to TCP.
 */
internal object QuicBlockCleanup {

    const val QUIC_PORT = 443
    const val CLOSE_BATCH_SIZE = 200

    private val NON_PROXY_EXACT = setOf(
        "DIRECT",
        "PASS",
        "PASS-RULE",
        "COMPATIBLE",
        "DNS",
        "TAILSCALE",
        "EASYTIER",
    )

    internal fun isNonProxyExit(exitNode: String): Boolean {
        val clean = exitNode.trim()
        if (clean.isEmpty()) return true
        val upper = clean.uppercase()
        return upper in NON_PROXY_EXACT || upper.startsWith("REJECT")
    }

    /**
     * Selects active UDP/443 connection IDs that should be closed for [mode].
     *
     * Always excludes closed records, `REJECT-DROP` holding records ([RequestRecord.isEffectiveActive]),
     * core-owned `inner` flows, explicit `REJECT*` flows, and `DNS` outbound flows.
     * In [QuicBlockMode.PROXY] mode, also excludes `DIRECT`, `PASS*`, `COMPATIBLE`, and mesh exits.
     */
    fun selectActiveQuicConnectionIds(
        records: List<RequestRecord>,
        mode: QuicBlockMode,
    ): List<Long> {
        if (mode == QuicBlockMode.OFF || records.isEmpty()) return emptyList()
        val ids = ArrayList<Long>()
        val seen = HashSet<Long>()
        for (rec in records) {
            if (!rec.isEffectiveActive) continue
            if (!rec.network.equals("udp", ignoreCase = true)) continue
            if (rec.destinationPort != QUIC_PORT) continue
            if (rec.inboundType.equals("inner", ignoreCase = true)) continue
            val exit = rec.exitNode.trim()
            val matches = when (mode) {
                QuicBlockMode.OFF -> false
                QuicBlockMode.PROXY -> !isNonProxyExit(exit)
                QuicBlockMode.ALL -> !rec.isReject && !exit.equals("DNS", ignoreCase = true)
            }
            if (matches && seen.add(rec.id)) {
                ids.add(rec.id)
            }
        }
        return ids
    }

    /**
     * Best-effort closes matching active UDP/443 connections in chunks of [batchSize].
     * Returns the list of IDs belonging to batches that succeeded.
     */
    suspend fun closeMatchingConnections(
        mode: QuicBlockMode,
        activeRecords: () -> List<RequestRecord>,
        closeBatch: suspend (List<Long>) -> Unit,
        batchSize: Int = CLOSE_BATCH_SIZE,
        onWarning: (Throwable) -> Unit = {},
    ): List<Long> {
        val ids = selectActiveQuicConnectionIds(activeRecords(), mode)
        if (ids.isEmpty()) return emptyList()
        val chunkSize = batchSize.coerceAtLeast(1)
        val closed = ArrayList<Long>(ids.size)
        for (chunk in ids.chunked(chunkSize)) {
            try {
                closeBatch(chunk)
                closed.addAll(chunk)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                onWarning(err)
            }
        }
        return closed
    }
}
