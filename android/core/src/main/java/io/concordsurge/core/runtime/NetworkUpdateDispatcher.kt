package io.concordsurge.core.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Serializes `network.update` RPC calls so at most one is in flight at any time and bursts of
 * concurrent network events coalesce into a single follow-up update without losing
 * `interfaceChanged = true` or letting older DNS lists overwrite newer ones.
 */
internal class NetworkUpdateDispatcher(
    private val scope: CoroutineScope,
    private val sendUpdate: suspend (dnsServers: List<String>?, interfaceChanged: Boolean) -> Unit,
) {
    private data class PendingUpdate(
        val dnsServers: List<String>?,
        val interfaceChanged: Boolean,
    )

    private val lock = Any()
    private var inFlight = false
    private var pending: PendingUpdate? = null

    fun enqueue(dnsServers: List<String>?, interfaceChanged: Boolean) {
        val normalizedDns = dnsServers?.takeIf { it.isNotEmpty() }
        val startLoop = synchronized(lock) {
            val existing = pending
            pending = if (existing == null) {
                PendingUpdate(normalizedDns, interfaceChanged)
            } else {
                PendingUpdate(
                    dnsServers = normalizedDns ?: existing.dnsServers,
                    interfaceChanged = existing.interfaceChanged || interfaceChanged,
                )
            }
            if (!inFlight) {
                inFlight = true
                true
            } else {
                false
            }
        }
        if (startLoop) {
            scope.launch { drainLoop() }
        }
    }

    private suspend fun drainLoop() {
        while (true) {
            val next = synchronized(lock) {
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
