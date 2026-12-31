package io.concordsurge.core.rpc

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import io.concordsurge.core.runtime.RpcReconnectCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class JsonRpcReconnectTest {

    private class ControllableTransport : ConcordTransport {
        private val receiverRef = AtomicReference<ConcordFrameReceiver?>()

        override fun start(): Int = 0
        override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0
        override fun openCallback(receiver: ConcordFrameReceiver): Long {
            receiverRef.set(receiver)
            return 99L
        }

        override fun send(session: Long, data: ByteArray): Int {
            val obj = Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject
            val id = obj["id"]?.jsonPrimitive?.content ?: return 1
            receiverRef.get()?.onFrame("""{"id":$id,"result":{"protocol":1}}""".toByteArray(Charsets.UTF_8))
            return 1
        }

        override fun close(session: Long) {
            receiverRef.getAndSet(null)?.onClosed()
        }

        override fun adoptFd(fd: Int): Long = 1L

        fun simulateUnexpectedDrop() {
            receiverRef.getAndSet(null)?.onClosed()
        }
    }

    @Test
    fun onSessionClosedFiresOnceOnUnexpectedDropAndNeverOnDeliberateClose() = runBlocking {
        // 1. Unexpected drop from core invokes callback exactly once.
        val unexpectedCount = AtomicInteger(0)
        val t1 = ControllableTransport()
        val c1 = JsonRpcClient(
            transport = t1,
            dispatcher = Dispatchers.Default,
            onSessionClosed = { unexpectedCount.incrementAndGet() },
        )
        c1.openAndHello()
        t1.simulateUnexpectedDrop()
        assertFalse(c1.isOpen())
        assertEquals(1, unexpectedCount.get())
        c1.close()
        assertEquals(1, unexpectedCount.get())

        // 2. Deliberate close() must NOT invoke onSessionClosed.
        val deliberateCount = AtomicInteger(0)
        val t2 = ControllableTransport()
        val c2 = JsonRpcClient(
            transport = t2,
            dispatcher = Dispatchers.Default,
            onSessionClosed = { deliberateCount.incrementAndGet() },
        )
        c2.openAndHello()
        c2.close()
        assertEquals(0, deliberateCount.get())
    }

    @Test
    fun reconnectCoordinatorUsesExponentialBackoffDeduplicatesAndRecovers() = runTest {
        val observedDelays = mutableListOf<Long>()
        val attempts = AtomicInteger(0)
        val active = AtomicBoolean(true)

        val coordinator = RpcReconnectCoordinator(
            scope = this,
            backoffDelaysMs = listOf(500L, 1_000L, 2_000L, 5_000L),
            delayFn = { observedDelays += it },
            shouldReconnect = { active.get() },
            reconnectAttempt = {
                val n = attempts.incrementAndGet()
                if (n < 3) throw IllegalStateException("core restarting #$n")
            },
        )

        assertTrue(coordinator.onUnexpectedDisconnect())
        // Concurrent disconnect notification while loop is already running is ignored.
        assertFalse(coordinator.onUnexpectedDisconnect())

        advanceUntilIdle()

        assertEquals(3, attempts.get())
        assertEquals(listOf(500L, 1_000L, 2_000L), observedDelays)
        assertFalse(coordinator.isReconnecting)
    }

    @Test
    fun reconnectCoordinatorStopsWhenShouldReconnectBecomesFalseAndCapsAtFourAttempts() = runTest {
        // Case A: stops immediately when core is stopped (shouldReconnect == false)
        val stoppedAttempts = AtomicInteger(0)
        val stoppedCoordinator = RpcReconnectCoordinator(
            scope = this,
            delayFn = {},
            shouldReconnect = { false },
            reconnectAttempt = { stoppedAttempts.incrementAndGet() },
        )
        assertFalse(stoppedCoordinator.onUnexpectedDisconnect())
        advanceUntilIdle()
        assertEquals(0, stoppedAttempts.get())

        // Case B: exhausts 4 retries cleanly and resets reconnecting flag for future recovery
        val failedDelays = mutableListOf<Long>()
        val failedAttempts = AtomicInteger(0)
        val failingCoordinator = RpcReconnectCoordinator(
            scope = this,
            delayFn = { failedDelays += it },
            shouldReconnect = { true },
            reconnectAttempt = {
                failedAttempts.incrementAndGet()
                throw IllegalStateException("still down")
            },
        )
        assertTrue(failingCoordinator.onUnexpectedDisconnect())
        advanceUntilIdle()
        assertEquals(4, failedAttempts.get())
        assertEquals(RpcReconnectCoordinator.DEFAULT_BACKOFF_MS, failedDelays)
        assertFalse(failingCoordinator.isReconnecting)
    }
}
