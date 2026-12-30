package io.concordsurge.data.dns

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DnsUpstreamTestControllerTest {

    @Test
    fun deletingUpstreamCancelsInFlightTestAndDiscardsStaleResult() = runTest {
        val gate = CompletableDeferred<DnsUpstreamTestState>()
        var cancelled = false
        val controller = DnsUpstreamTestController(
            scope = this,
            runner = {
                try {
                    gate.await()
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            },
        )
        val upstream = "udp://100.64.0.1:53"
        controller.syncItems(listOf(upstream))
        controller.test(upstream)
        runCurrent()

        assertEquals(DnsUpstreamTestState.Testing, controller.states.value[upstream])

        // Delete item while test is still in flight.
        controller.syncItems(emptyList())
        runCurrent()

        assertTrue("In-flight job must be cancelled on item deletion", cancelled)
        assertNull(controller.states.value[upstream])

        // Even if the deferred completes late, state remains absent.
        gate.complete(DnsUpstreamTestState.Success(12L))
        runCurrent()
        assertNull(controller.states.value[upstream])
    }

    @Test
    fun deleteAndReaddDoesNotAllowOldRunToPopulateFreshEntry() = runTest {
        val oldGate = CompletableDeferred<DnsUpstreamTestState>()
        var invocation = 0
        val controller = DnsUpstreamTestController(
            scope = this,
            runner = {
                val id = ++invocation
                if (id == 1) {
                    // Simulate a stubborn runner that ignores cancellation and returns a late value.
                    try {
                        oldGate.await()
                    } catch (_: CancellationException) {
                        DnsUpstreamTestState.Success(999L, "stale")
                    }
                } else {
                    DnsUpstreamTestState.Success(15L, "fresh")
                }
            },
        )
        val upstream = "udp://100.64.0.1:53"
        controller.syncItems(listOf(upstream))
        controller.test(upstream)
        runCurrent()

        // Delete then immediately re-add the same upstream.
        controller.syncItems(emptyList())
        controller.syncItems(listOf(upstream))
        runCurrent()

        assertNull("Stale completion must not populate re-added item", controller.states.value[upstream])

        // A new explicit test succeeds with fresh data.
        controller.test(upstream)
        runCurrent()
        assertEquals(DnsUpstreamTestState.Success(15L, "fresh"), controller.states.value[upstream])
    }

    @Test
    fun retestingCancelsPreviousRunAndOnlyLatestResultWins() = runTest {
        val firstGate = CompletableDeferred<DnsUpstreamTestState>()
        val secondGate = CompletableDeferred<DnsUpstreamTestState>()
        var firstCancelled = false
        var calls = 0

        val controller = DnsUpstreamTestController(
            scope = this,
            runner = {
                when (++calls) {
                    1 -> try {
                        firstGate.await()
                    } catch (e: CancellationException) {
                        firstCancelled = true
                        throw e
                    }
                    else -> secondGate.await()
                }
            },
        )
        val upstream = "https://dns.alidns.com/dns-query"
        controller.syncItems(listOf(upstream))

        controller.test(upstream)
        runCurrent()
        controller.test(upstream)
        runCurrent()

        assertTrue(firstCancelled)
        assertEquals(DnsUpstreamTestState.Testing, controller.states.value[upstream])

        firstGate.complete(DnsUpstreamTestState.Failed("stale failure"))
        runCurrent()
        assertEquals(DnsUpstreamTestState.Testing, controller.states.value[upstream])

        secondGate.complete(DnsUpstreamTestState.Success(22L, "NOERROR"))
        runCurrent()
        assertEquals(DnsUpstreamTestState.Success(22L, "NOERROR"), controller.states.value[upstream])
    }

    @Test
    fun cancelAllCancelsEveryRunningProbeOnSheetDismiss() = runTest {
        val gates = HashMap<String, CompletableDeferred<DnsUpstreamTestState>>()
        val cancelledKeys = HashSet<String>()

        val controller = DnsUpstreamTestController(
            scope = this,
            runner = { upstream ->
                val gate = gates.getOrPut(upstream) { CompletableDeferred() }
                try {
                    gate.await()
                } catch (e: CancellationException) {
                    cancelledKeys.add(upstream)
                    throw e
                }
            },
        )
        val items = listOf("udp://100.64.0.1:53", "https://1.1.1.1/dns-query")
        controller.testAll(items)
        runCurrent()

        assertEquals(DnsUpstreamTestState.Testing, controller.states.value[items[0]])
        assertEquals(DnsUpstreamTestState.Testing, controller.states.value[items[1]])

        controller.cancelAll()
        runCurrent()

        assertEquals(items.toSet(), cancelledKeys)
        assertTrue(controller.states.value.isEmpty())
    }
}
