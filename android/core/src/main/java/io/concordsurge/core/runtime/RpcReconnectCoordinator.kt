package io.concordsurge.core.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Re-entrant-guarded exponential backoff recovery loop for unexpected JSON-RPC callback session
 * drops, restoring the RPC client and stream subscriptions without leaking parallel reconnect loops.
 */
internal class RpcReconnectCoordinator(
    private val scope: CoroutineScope,
    private val backoffDelaysMs: List<Long> = DEFAULT_BACKOFF_MS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val shouldReconnect: () -> Boolean,
    private val reconnectAttempt: suspend () -> Unit,
    private val logger: (String) -> Unit = {},
) {
    private val reconnecting = AtomicBoolean(false)

    val isReconnecting: Boolean
        get() = reconnecting.get()

    fun onUnexpectedDisconnect(): Boolean {
        if (!shouldReconnect()) return false
        if (!reconnecting.compareAndSet(false, true)) return false
        scope.launch {
            try {
                for ((index, waitMs) in backoffDelaysMs.withIndex()) {
                    if (!shouldReconnect()) return@launch
                    if (waitMs > 0L) delayFn(waitMs)
                    if (!shouldReconnect()) return@launch
                    try {
                        reconnectAttempt()
                        return@launch
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        logger("RPC reconnect attempt ${index + 1}/${backoffDelaysMs.size} failed: ${t.message}")
                    }
                }
            } finally {
                reconnecting.set(false)
            }
        }
        return true
    }

    companion object {
        val DEFAULT_BACKOFF_MS = listOf(500L, 1_000L, 2_000L, 5_000L)
    }
}
