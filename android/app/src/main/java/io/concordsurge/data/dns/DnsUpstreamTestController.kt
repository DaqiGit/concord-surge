package io.concordsurge.data.dns

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Manages per-upstream connectivity tests for the DNS list editor sheet.
 *
 * Guarantees:
 * - Re-testing an upstream cancels any previous in-flight job for that upstream.
 * - Removing an upstream (via [syncItems]) cancels its in-flight job and drops its state.
 * - Deleting and re-adding the same upstream never lets a stale completion overwrite the fresh entry.
 * - [cancelAll] cancels every in-flight probe (called on sheet dismiss / field switch).
 */
class DnsUpstreamTestController(
    private val scope: CoroutineScope,
    private val runner: suspend (String) -> DnsUpstreamTestState,
) {
    private val lock = Any()
    private val tokenSeq = AtomicLong(0L)
    private val activeItems = LinkedHashSet<String>()
    private val activeTokens = HashMap<String, Long>()
    private val jobs = HashMap<String, Job>()

    private val _states = MutableStateFlow<Map<String, DnsUpstreamTestState>>(emptyMap())
    val states: StateFlow<Map<String, DnsUpstreamTestState>> = _states.asStateFlow()

    fun syncItems(upstreams: List<String>) {
        val nextSet = upstreams.map(String::trim).filter(String::isNotEmpty).toSet()
        val toCancel = ArrayList<Job>()
        synchronized(lock) {
            activeItems.clear()
            activeItems.addAll(nextSet)
            val staleKeys = (jobs.keys + activeTokens.keys + _states.value.keys) - nextSet
            if (staleKeys.isNotEmpty()) {
                for (key in staleKeys) {
                    activeTokens.remove(key)
                    jobs.remove(key)?.let(toCancel::add)
                }
                _states.update { it - staleKeys }
            }
        }
        toCancel.forEach(Job::cancel)
    }

    fun test(rawUpstream: String) {
        val key = rawUpstream.trim()
        if (key.isEmpty()) return
        val token = tokenSeq.incrementAndGet()
        var previousJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val outcome = try {
                runner(key)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                DnsUpstreamTestState.Failed(
                    t.message?.takeIf(String::isNotBlank)?.take(64) ?: t.javaClass.simpleName,
                )
            }
            commitIfCurrent(key, token, outcome)
        }
        synchronized(lock) {
            activeItems.add(key)
            previousJob = jobs.put(key, job)
            activeTokens[key] = token
            _states.update { it + (key to DnsUpstreamTestState.Testing) }
        }
        previousJob?.cancel()
        job.invokeOnCompletion {
            synchronized(lock) {
                if (jobs[key] === job) jobs.remove(key)
            }
        }
        job.start()
    }

    fun testAll(upstreams: List<String>) {
        val normalized = upstreams.map(String::trim).filter(String::isNotEmpty).distinct()
        syncItems(normalized)
        normalized.forEach(::test)
    }

    fun cancel(rawUpstream: String) {
        val key = rawUpstream.trim()
        if (key.isEmpty()) return
        val job: Job?
        synchronized(lock) {
            activeTokens.remove(key)
            job = jobs.remove(key)
            _states.update { map ->
                if (map[key] is DnsUpstreamTestState.Testing) map - key else map
            }
        }
        job?.cancel()
    }

    fun cancelAll() {
        val toCancel: List<Job>
        synchronized(lock) {
            activeTokens.clear()
            toCancel = jobs.values.toList()
            jobs.clear()
            _states.update { map -> map.filterValues { it !is DnsUpstreamTestState.Testing } }
        }
        toCancel.forEach(Job::cancel)
    }

    private fun commitIfCurrent(key: String, token: Long, outcome: DnsUpstreamTestState) {
        synchronized(lock) {
            if (activeTokens[key] != token || key !in activeItems) return
            _states.update { it + (key to outcome) }
        }
    }
}
