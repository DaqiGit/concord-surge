package io.concordsurge.core.runtime

import io.concordsurge.core.mitm.MitmTrustStateTracker
import io.concordsurge.shared.model.MitmTrustStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MitmTrustAndLifecycleGateTest {

    @Test
    fun mitmTrustTrackerCachesProbeAndOnlyPatchesWhenTrustedCaChanges() = runBlocking {
        val tracker = MitmTrustStateTracker()
        val probeCalls = AtomicInteger(0)
        val patchedValues = mutableListOf<String>()
        var currentTrust = MitmTrustStatus(caExists = true, trusted = false, fingerprint = "FP-1")

        suspend fun doSync(force: Boolean): MitmTrustStatus = tracker.sync(
            forceRefresh = force,
            probe = {
                probeCalls.incrementAndGet()
                currentTrust
            },
            canPatch = { true },
            patchTrustedCa = { patchedValues += it },
        )

        // 1. Initial non-forced sync probes once and patches initial "" (untrusted).
        val first = doSync(force = false)
        assertEquals(false, first.trusted)
        assertEquals(1, probeCalls.get())
        assertEquals(listOf(""), patchedValues)

        // 2. Subsequent Dashboard/Configure non-forced syncs hit cache (zero probes, zero patches).
        repeat(10) {
            val cached = doSync(force = false)
            assertEquals(first, cached)
        }
        assertEquals(1, probeCalls.get())
        assertEquals(1, patchedValues.size)

        // 3. Forced recheck while CA still untrusted: probes again, but skips redundant config.patch.
        val recheckUntrusted = doSync(force = true)
        assertEquals(false, recheckUntrusted.trusted)
        assertEquals(2, probeCalls.get())
        assertEquals(1, patchedValues.size)

        // 4. User installs CA -> forced recheck detects trusted=true -> patches new fingerprint!
        currentTrust = MitmTrustStatus(caExists = true, trusted = true, fingerprint = "FP-1")
        val recheckTrusted = doSync(force = true)
        assertEquals(true, recheckTrusted.trusted)
        assertEquals(3, probeCalls.get())
        assertEquals(listOf("", "FP-1"), patchedValues)
        assertEquals("FP-1", tracker.trustedCa)

        // 5. Non-forced reads return cached trusted status without probing or patching.
        assertEquals(true, doSync(force = false).trusted)
        assertEquals(3, probeCalls.get())
        assertEquals(2, patchedValues.size)

        // 6. Regenerating CA invalidates cache; next check detects untrusted and clears trustedCa!
        tracker.invalidateCache()
        currentTrust = MitmTrustStatus(caExists = true, trusted = false, fingerprint = "FP-2")
        val afterGen = doSync(force = false)
        assertEquals(false, afterGen.trusted)
        assertEquals(4, probeCalls.get())
        assertEquals(listOf("", "FP-1", ""), patchedValues)
        assertEquals("", tracker.trustedCa)

        // 7. Recording config.apply result warms cache and lastPatchedTrustedCa.
        tracker.recordAppliedTrust(MitmTrustStatus(caExists = true, trusted = true, fingerprint = "FP-2"), appliedToCore = true)
        assertEquals(true, doSync(force = false).trusted)
        assertEquals(4, probeCalls.get())
        assertEquals(3, patchedValues.size)
    }

    @Test
    fun rpcLifecycleGateAllowsNonBlockingReadsWhileConfigApplyHoldsLifecycleMutex() = runBlocking(Dispatchers.Default) {
        val open = AtomicBoolean(true)
        val gate = RpcLifecycleGate<String>(isOpen = { open.get() })
        val applyEntered = CompletableDeferred<Unit>()
        val releaseApply = CompletableDeferred<Unit>()

        // Simulate a long-running 90-second config.apply (e.g., downloading geoip.metadb) holding lifecycleMutex.
        val applyJob = launch {
            gate.lifecycleMutex.withLock {
                gate.ensureRpcInitialized { "rpc-client-1" }
                applyEntered.complete(Unit)
                releaseApply.await()
                gate.configRunning = true
            }
        }
        applyEntered.await()

        // While lifecycleMutex is locked during config.apply:
        val startNs = System.nanoTime()
        val initClient = async { gate.ensureRpcInitialized { error("already initialized") } }.await()
        val runningClientDuringApply = gate.runningOrNull()
        val initializedClientDuringApply = gate.initializedOrNull()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertEquals("rpc-client-1", initClient)
        assertNotNull(initializedClientDuringApply)
        assertNull("Before config.apply finishes, runningOrNull degrades to local YAML without blocking", runningClientDuringApply)
        assertTrue("Read path must not block on lifecycleMutex (took ${elapsedMs}ms)", elapsedMs < 200.0)

        // Release config.apply and verify runningOrNull becomes available immediately without lock contention.
        releaseApply.complete(Unit)
        applyJob.join()
        assertEquals("rpc-client-1", gate.runningOrNull())
    }
}
