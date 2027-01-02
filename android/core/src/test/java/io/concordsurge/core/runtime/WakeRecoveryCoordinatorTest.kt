package io.concordsurge.core.runtime

import io.concordsurge.shared.model.RequestRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeRecoveryCoordinatorTest {

    private fun conn(id: Long, exit: String, active: Boolean = true): RequestRecord = RequestRecord(
        id = id,
        startMs = 1_700_000_000_000L + id,
        chains = listOf(exit, "Proxy"),
        active = active,
    )

    @Test
    fun selectsTopThreeActiveProxyNodesByCountSkippingBuiltInsAndDropping() {
        val records = listOf(
            conn(1L, "DIRECT"),
            conn(2L, "REJECT"),
            conn(3L, "REJECT-DROP"), // isDropping
            conn(4L, "PASS"),
            conn(5L, "COMPATIBLE"),
            conn(6L, "Closed-Node", active = false),
            conn(7L, "SG-01"),
            conn(8L, "HK-01"),
            conn(9L, "HK-01"),
            conn(10L, "HK-01"),
            conn(11L, "JP-01"),
            conn(12L, "JP-01"),
            conn(13L, "US-01"),
            conn(14L, "US-01"),
            conn(15L, "TW-01"),
        )
        // HK-01 (3), JP-01 (2), US-01 (2) win; SG-01 (1) & TW-01 (1) excluded by cap of 3.
        assertEquals(
            listOf("HK-01", "JP-01", "US-01"),
            WakeRecoveryCoordinator.selectTopActiveProxyNodes(records, maxNodes = 3),
        )
    }

    @Test
    fun healthyFirstProbeKeepsAllConnectionsWithoutFullReset() = runBlocking {
        var resetCalled = false
        var fullResetCalled = false
        var closed = false
        val probed = mutableListOf<String>()

        val outcome = WakeRecoveryCoordinator.recover(
            dnsServers = listOf("223.5.5.5:53"),
            resetNetwork = { resetCalled = true },
            triggerFullReset = { fullResetCalled = true },
            activeRecords = { listOf(conn(1L, "HK-01"), conn(2L, "JP-01"), conn(3L, "DIRECT")) },
            probeProxy = { node ->
                probed += node
                true
            },
            closeConnectionsBatch = { closed = true },
            delayFn = { throw AssertionError("Should not delay/retry when first probe succeeds") },
        )

        assertTrue(resetCalled)
        assertFalse(fullResetCalled)
        assertFalse(closed)
        assertEquals(WakeRecoveryOutcomeKind.ALL_HEALTHY_FIRST_TRY, outcome.kind)
        assertEquals(setOf("HK-01", "JP-01"), probed.toSet())
    }

    @Test
    fun firstFailThenRetrySuccessWaits1500msAndKeepsConnections() = runBlocking {
        var fullResetCalled = false
        var waitedMs = 0L
        val attempts = mutableMapOf<String, Int>()

        val outcome = WakeRecoveryCoordinator.recover(
            dnsServers = listOf("223.5.5.5:53"),
            resetNetwork = {},
            triggerFullReset = { fullResetCalled = true },
            activeRecords = { listOf(conn(1L, "HK-01"), conn(2L, "JP-01")) },
            probeProxy = { node ->
                val count = (attempts[node] ?: 0) + 1
                attempts[node] = count
                count >= 2 // fail first, succeed on retry
            },
            closeConnectionsBatch = { throw AssertionError("Should not close when retry succeeds") },
            delayFn = { ms -> waitedMs = ms },
        )

        assertEquals(WakeRecoveryCoordinator.RETRY_DELAY_MS, waitedMs)
        assertFalse(fullResetCalled)
        assertEquals(WakeRecoveryOutcomeKind.ALL_RECOVERED_ON_RETRY, outcome.kind)
        assertEquals(2, attempts["HK-01"])
        assertEquals(2, attempts["JP-01"])
    }

    @Test
    fun allProbedNodesFailingTwiceEscalatesToFullReset() = runBlocking {
        var fullResetDns: List<String>? = null
        var fullResetCount = 0
        var waitedMs = 0L

        val outcome = WakeRecoveryCoordinator.recover(
            dnsServers = listOf("1.1.1.1:53"),
            resetNetwork = {},
            triggerFullReset = { dns ->
                fullResetCount++
                fullResetDns = dns
            },
            activeRecords = { listOf(conn(1L, "HK-01"), conn(2L, "JP-01")) },
            probeProxy = { false },
            closeConnectionsBatch = { throw AssertionError("Full reset handles all connections") },
            delayFn = { ms -> waitedMs = ms },
        )

        assertEquals(WakeRecoveryCoordinator.RETRY_DELAY_MS, waitedMs)
        assertEquals(1, fullResetCount)
        assertEquals(listOf("1.1.1.1:53"), fullResetDns)
        assertEquals(WakeRecoveryOutcomeKind.ALL_FAILED_FULL_RECOVERY, outcome.kind)
        assertEquals(setOf("HK-01", "JP-01"), outcome.failedNodes.toSet())
    }

    @Test
    fun partialNodeFailureClosesOnlyConnectionsOnTwiceFailedNodeWithoutFullReset() = runBlocking {
        var fullResetCalled = false
        val closedBatches = mutableListOf<List<Long>>()
        val active = listOf(
            conn(10L, "HK-01"),    // healthy
            conn(11L, "JP-DEAD"),  // dead twice -> close
            conn(12L, "JP-DEAD"),  // dead twice -> close
            conn(13L, "DIRECT"),   // direct -> keep
        )

        val outcome = WakeRecoveryCoordinator.recover(
            dnsServers = listOf("223.5.5.5:53"),
            resetNetwork = {},
            triggerFullReset = { fullResetCalled = true },
            activeRecords = { active },
            probeProxy = { node -> node == "HK-01" },
            closeConnectionsBatch = { batch -> closedBatches += batch },
            delayFn = {},
        )

        assertFalse(fullResetCalled)
        assertEquals(WakeRecoveryOutcomeKind.PARTIAL_NODE_FAILURE_CLOSED, outcome.kind)
        assertEquals(listOf("JP-DEAD"), outcome.failedNodes)
        assertEquals(listOf(11L, 12L), outcome.closedConnectionIds)
        assertEquals(listOf(listOf(11L, 12L)), closedBatches)
    }

    @Test
    fun noActiveProxyNodesOnlyCallsNetworkResetWithoutFullReset() = runBlocking {
        var resetCalled = false
        var fullResetCalled = false
        var probeCalled = false

        val outcome = WakeRecoveryCoordinator.recover(
            dnsServers = listOf("223.5.5.5:53"),
            resetNetwork = { resetCalled = true },
            triggerFullReset = { fullResetCalled = true },
            activeRecords = { listOf(conn(1L, "DIRECT"), conn(2L, "REJECT-DROP")) },
            probeProxy = {
                probeCalled = true
                true
            },
            closeConnectionsBatch = { throw AssertionError("Should not close connections") },
            delayFn = { throw AssertionError("Should not delay") },
        )

        assertTrue(resetCalled)
        assertFalse(fullResetCalled)
        assertFalse(probeCalled)
        assertEquals(WakeRecoveryOutcomeKind.NO_ACTIVE_PROXIES, outcome.kind)
    }

    @Test
    fun networkResetFailureImmediatelyEscalatesToFullReset() = runBlocking {
        var fullResetCalled = false
        var probeCalled = false

        val outcome = WakeRecoveryCoordinator.recover(
            dnsServers = listOf("8.8.8.8:53"),
            resetNetwork = { throw IllegalStateException("rpc broken") },
            triggerFullReset = { fullResetCalled = true },
            activeRecords = { listOf(conn(1L, "HK-01")) },
            probeProxy = {
                probeCalled = true
                true
            },
            closeConnectionsBatch = {},
            delayFn = {},
        )

        assertTrue(fullResetCalled)
        assertFalse(probeCalled)
        assertEquals(WakeRecoveryOutcomeKind.RESET_FAILED_FULL_RECOVERY, outcome.kind)
    }

    @Test
    fun cancellationDuringRetryDelayAbortsWithoutTriggeringFullResetOrClose() = runBlocking {
        val enteredRetryDelay = CompletableDeferred<Unit>()
        val holdDelay = CompletableDeferred<Unit>()
        var fullResetCalled = false
        var closeCalled = false

        val job = launch {
            WakeRecoveryCoordinator.recover(
                dnsServers = listOf("223.5.5.5:53"),
                resetNetwork = {},
                triggerFullReset = { fullResetCalled = true },
                activeRecords = { listOf(conn(1L, "HK-01")) },
                probeProxy = { false },
                closeConnectionsBatch = { closeCalled = true },
                delayFn = {
                    enteredRetryDelay.complete(Unit)
                    holdDelay.await()
                },
            )
        }

        enteredRetryDelay.await()
        // Simulate a real network switch cancelling the in-flight wake recovery job.
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(fullResetCalled)
        assertFalse(closeCalled)
    }

    @Test
    fun closesPreSleepStaleConnectionsEvenWhenNewProbeSucceeds() = runBlocking {
        val sleepStart = 1_700_000_010_000L
        val preSleepOld = RequestRecord(id = 101L, startMs = sleepStart - 60_000L, chains = listOf("HK-01"), active = true)
        val preSleepDirect = RequestRecord(id = 102L, startMs = sleepStart - 10_000L, chains = listOf("DIRECT"), active = true)
        val postWakeFresh = RequestRecord(id = 103L, startMs = sleepStart + 5_000L, chains = listOf("HK-01"), active = true)
        val alreadyClosed = RequestRecord(id = 104L, startMs = sleepStart - 30_000L, chains = listOf("HK-01"), active = false)

        val closedBatches = mutableListOf<List<Long>>()
        var fullResetCalled = false

        val outcome = WakeRecoveryCoordinator.recover(
            dnsServers = listOf("223.5.5.5:53"),
            resetNetwork = {},
            triggerFullReset = { fullResetCalled = true },
            activeRecords = { listOf(preSleepOld, preSleepDirect, postWakeFresh, alreadyClosed) },
            probeProxy = { true },
            closeConnectionsBatch = { closedBatches += it },
            delayFn = { throw AssertionError("Should not delay on first-try pass") },
            staleConnectionBeforeMs = sleepStart,
        )

        assertFalse(fullResetCalled)
        assertEquals(WakeRecoveryOutcomeKind.ALL_HEALTHY_FIRST_TRY, outcome.kind)
        assertEquals(listOf(101L, 102L), outcome.closedConnectionIds)
        assertEquals(listOf(listOf(101L, 102L)), closedBatches)
    }
}
