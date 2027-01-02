package io.concordsurge.core.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serializes `network.update` RPC calls so at most one is in flight at any time and bursts of
 * concurrent network events coalesce into a single follow-up update without losing
 * `interfaceChanged = true` or letting older DNS lists overwrite newer ones.
 *
 * Also supports an optional short settle debounce (`debounceMs`) for initial `onAvailable`
 * callbacks whose `LinkProperties` (DNS/IPs) arrive milliseconds later, preventing double resets.
 */
internal class NetworkUpdateDispatcher(
    private val scope: CoroutineScope,
    private val sendUpdate: suspend (dnsServers: List<String>?, interfaceChanged: Boolean) -> Unit,
) {
    private data class PendingUpdate(
        val dnsServers: List<String>?,
        val interfaceChanged: Boolean,
        val debounceMs: Long,
    )

    private val lock = Any()
    private var inFlight = false
    private var pending: PendingUpdate? = null
    private var debounceWake: CompletableDeferred<Unit>? = null

    fun enqueue(
        dnsServers: List<String>?,
        interfaceChanged: Boolean,
        debounceMs: Long = 0L,
    ) {
        val normalizedDns = dnsServers?.takeIf { it.isNotEmpty() }
        val safeDebounce = debounceMs.coerceAtLeast(0L)
        var wakeSignal: CompletableDeferred<Unit>? = null
        val startLoop = synchronized(lock) {
            val existing = pending
            pending = if (existing == null) {
                PendingUpdate(normalizedDns, interfaceChanged, safeDebounce)
            } else {
                // If the follow-up carries concrete DNS or asks for immediate dispatch, flush now.
                val nextDebounce = if (safeDebounce == 0L || normalizedDns != null) 0L else minOf(existing.debounceMs, safeDebounce)
                PendingUpdate(
                    dnsServers = normalizedDns ?: existing.dnsServers,
                    interfaceChanged = existing.interfaceChanged || interfaceChanged,
                    debounceMs = nextDebounce,
                )
            }
            if (safeDebounce == 0L || normalizedDns != null) {
                wakeSignal = debounceWake
            }
            if (!inFlight) {
                inFlight = true
                true
            } else {
                false
            }
        }
        wakeSignal?.complete(Unit)
        if (startLoop) {
            scope.launch { drainLoop() }
        }
    }

    private suspend fun drainLoop() {
        while (true) {
            val initialWaitMs = synchronized(lock) {
                val item = pending
                if (item == null) {
                    inFlight = false
                    debounceWake = null
                    return
                }
                if (item.debounceMs > 0L) {
                    val wake = CompletableDeferred<Unit>()
                    debounceWake = wake
                    item.debounceMs to wake
                } else {
                    0L to null
                }
            }

            val waitMs = initialWaitMs.first
            val wake = initialWaitMs.second
            if (waitMs > 0L && wake != null) {
                try {
                    withTimeoutOrNull(waitMs) { wake.await() }
                } catch (ce: CancellationException) {
                    synchronized(lock) {
                        inFlight = false
                        debounceWake = null
                    }
                    throw ce
                }
            }

            val next = synchronized(lock) {
                debounceWake = null
                val item = pending
                if (item == null) {
                    inFlight = false
                    null
                } else {
                    pending = null
                    item
                }
            } ?: return

            try {
                sendUpdate(next.dnsServers, next.interfaceChanged)
            } catch (ce: CancellationException) {
                synchronized(lock) { inFlight = false }
                throw ce
            } catch (_: Throwable) {
                // Error logging is handled by sendUpdate; keep draining newer updates.
            }
        }
    }
}
