package io.concordsurge.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Serializes user-driven search queries by cancelling any in-flight or pending request whenever
 * a newer query arrives, with optional debouncing to avoid per-keystroke IPC storms.
 */
internal class DebouncedSearchController(
    private val scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private var activeJob: Job? = null

    fun submit(immediate: Boolean = false, block: suspend () -> Unit) {
        activeJob?.cancel()
        activeJob = scope.launch {
            if (!immediate && debounceMs > 0L) {
                delay(debounceMs)
            }
            block()
        }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 130L
    }
}
