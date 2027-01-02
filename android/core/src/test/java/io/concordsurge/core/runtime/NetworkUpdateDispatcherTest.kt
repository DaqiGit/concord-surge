package io.concordsurge.core.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkUpdateDispatcherTest {

    @Test
    fun serializesUpdatesAndCoalescesBurstWithoutLosingInterfaceChangedOrNewestDns() = runTest {
        val sent = mutableListOf<Pair<List<String>?, Boolean>>()
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val firstGate = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()

        val dispatcher = NetworkUpdateDispatcher(this) { dns, changed ->
            val current = inFlight.incrementAndGet()
            maxConcurrent.updateAndGet { prev -> maxOf(prev, current) }
            try {
                if (sent.isEmpty()) {
                    firstStarted.complete(Unit)
                    firstGate.await()
                }
                sent += dns to changed
            } finally {
                inFlight.decrementAndGet()
            }
        }

        // First call starts immediately and holds the single in-flight slot.
        dispatcher.enqueue(listOf("1.1.1.1:53"), interfaceChanged = false)
        firstStarted.await()

        // Burst while first call is in flight:
        // 1) sets interfaceChanged=true with DNS B
        // 2) passes null DNS with interfaceChanged=false (must NOT wipe DNS B or interfaceChanged=true)
        // 3) passes empty DNS with interfaceChanged=false (must NOT wipe DNS B or interfaceChanged=true)
        // 4) updates DNS to newest C with interfaceChanged=false (must preserve interfaceChanged=true!)
        dispatcher.enqueue(listOf("2.2.2.2:53"), interfaceChanged = true)
        dispatcher.enqueue(null, interfaceChanged = false)
        dispatcher.enqueue(emptyList(), interfaceChanged = false)
        dispatcher.enqueue(listOf("8.8.8.8:53"), interfaceChanged = false)

        firstGate.complete(Unit)
        advanceUntilIdle()

        assertEquals("At most one network.update RPC may run at a time", 1, maxConcurrent.get())
        assertEquals(
            listOf(
                listOf("1.1.1.1:53") to false,
                listOf("8.8.8.8:53") to true,
            ),
            sent,
        )
    }

    @Test
    fun continuesDrainingAfterFailure() = runTest {
        val delivered = mutableListOf<Pair<List<String>?, Boolean>>()
        val attempts = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()

        val dispatcher = NetworkUpdateDispatcher(this) { dns, changed ->
            if (attempts.incrementAndGet() == 1) {
                firstStarted.complete(Unit)
                gate.await()
                throw IllegalStateException("transient rpc error")
            }
            delivered += dns to changed
        }

        dispatcher.enqueue(listOf("1.1.1.1:53"), interfaceChanged = false)
        firstStarted.await()
        dispatcher.enqueue(listOf("9.9.9.9:53"), interfaceChanged = true)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, attempts.get())
        assertEquals(listOf(listOf("9.9.9.9:53") to true), delivered)
    }

    @Test
    fun debouncedOnAvailableCoalescesWithImmediateLinkPropertiesIntoSingleReset() = runTest {
        val sent = mutableListOf<Pair<List<String>?, Boolean>>()
        val dispatcher = NetworkUpdateDispatcher(this) { dns, changed ->
            sent += dns to changed
        }

        // Initial onAvailable arrives with empty DNS -> debounced 150ms.
        dispatcher.enqueue(null, interfaceChanged = true, debounceMs = 150L)
        // Milliseconds later, onLinkPropertiesChanged delivers the actual DNS -> wakes and merges!
        dispatcher.enqueue(listOf("223.5.5.5:53"), interfaceChanged = false, debounceMs = 0L)
        advanceUntilIdle()

        assertEquals(
            listOf(listOf("223.5.5.5:53") to true),
            sent,
        )
    }
}
