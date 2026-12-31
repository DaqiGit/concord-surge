package io.concordsurge.core.runtime

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Separates lightweight RPC session initialization ([rpcInitMutex]) from long-running
 * `config.apply` and lifecycle mutations ([lifecycleMutex]), so read-only endpoints can
 * return immediately or degrade cleanly without stalling behind a 90s `config.apply`.
 *
 * Lock ordering invariant: callers holding [lifecycleMutex] may call [ensureRpcInitialized]
 * (acquiring [rpcInitMutex]), never the reverse.
 */
internal class RpcLifecycleGate<T : Any>(
    private val isOpen: (T) -> Boolean,
) {
    private val rpcInitMutex = Mutex()
    val lifecycleMutex = Mutex()

    @Volatile
    var client: T? = null
        private set

    @Volatile
    var initialized: Boolean = false
        private set

    @Volatile
    var configRunning: Boolean = false

    fun initializedOrNull(): T? = client?.takeIf { isOpen(it) && initialized }

    fun runningOrNull(): T? = client?.takeIf { isOpen(it) && initialized && configRunning }

    suspend fun ensureRpcInitialized(openAndInit: suspend (existing: T?) -> T): T {
        initializedOrNull()?.let { return it }
        return rpcInitMutex.withLock {
            initializedOrNull()?.let { return@withLock it }
            val opened = openAndInit(client)
            client = opened
            initialized = true
            opened
        }
    }

    fun clearIfSame(lost: T): Boolean {
        if (client !== lost) return false
        client = null
        initialized = false
        return true
    }

    fun clearSession() {
        client = null
        initialized = false
        configRunning = false
    }
}
