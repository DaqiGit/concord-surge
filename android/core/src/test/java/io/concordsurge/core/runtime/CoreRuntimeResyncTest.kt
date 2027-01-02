package io.concordsurge.core.runtime

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import io.concordsurge.core.rpc.JsonRpcClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class CoreRuntimeResyncTest {

    private class FakeRpcTransport : ConcordTransport {
        private val json = Json { ignoreUnknownKeys = true }
        private val nextSub = AtomicLong(100L)

        @Volatile
        private var receiver: ConcordFrameReceiver? = null
        val subscribedMethods = CopyOnWriteArrayList<String>()
        val subIdByMethod = mutableMapOf<String, MutableList<Long>>()

        override fun start(): Int = 0

        override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0

        override fun adoptFd(fd: Int): Long = 0L

        override fun openCallback(receiver: ConcordFrameReceiver): Long {
            this.receiver = receiver
            return 1L
        }

        override fun send(sessionId: Long, frame: ByteArray): Int {
            val obj = json.parseToJsonElement(frame.toString(Charsets.UTF_8)).jsonObject
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return 1
            val method = obj["method"]?.jsonPrimitive?.content.orEmpty()
            val reply = when (method) {
                "core.hello" -> buildJsonObject {
                    put("id", id)
                    put("result", buildJsonObject { put("server", "fake") })
                }
                "traffic.watch", "log.watch", "engine.state", "mesh.watch" -> {
                    val subId = nextSub.getAndIncrement()
                    subscribedMethods += method
                    synchronized(subIdByMethod) {
                        subIdByMethod.getOrPut(method) { mutableListOf() }.add(subId)
                    }
                    buildJsonObject {
                        put("id", id)
                        put("result", buildJsonObject {
                            put("sub", subId)
                            put("snapshot", JsonObject(emptyMap()))
                        })
                    }
                }
                else -> buildJsonObject {
                    put("id", id)
                    put("result", JsonObject(emptyMap()))
                }
            }
            receiver?.onFrame(reply.toString().toByteArray(Charsets.UTF_8))
            return 1
        }

        fun emitResync(subId: Long) {
            val notif = buildJsonObject {
                put("method", "$/resync")
                put("params", buildJsonObject { put("sub", subId) })
            }
            receiver?.onFrame(notif.toString().toByteArray(Charsets.UTF_8))
        }

        override fun close(sessionId: Long) {
            receiver = null
        }
    }

    @Test
    fun resyncOnTrafficEngineLogAndMeshTriggersRecoveryAndResubscribes() = runBlocking {
        val transport = FakeRpcTransport()
        val client = JsonRpcClient(transport)
        val resyncSignals = AtomicInteger(0)
        val coordinator = CoreWatchResyncCoordinator { resyncSignals.incrementAndGet() }

        try {
            client.openAndHello()

            // Initial subscribe for all 4 streams.
            coordinator.ensureTrafficWatchLocked(client, 1000) {}
            coordinator.ensureLogWatchLocked(client, "info") { _, _ -> }
            coordinator.ensureEngineWatchIfNeededLocked(client, configRunning = true) {}
            coordinator.ensureMeshWatchLocked(client) {}

            assertTrue(coordinator.trafficStream!!.isActive)
            assertTrue(coordinator.logStream!!.isActive)
            assertTrue(coordinator.engineStream!!.isActive)
            assertTrue(coordinator.meshStream!!.isActive)

            val trafficSub1 = transport.subIdByMethod["traffic.watch"]!!.last()
            val logSub1 = transport.subIdByMethod["log.watch"]!!.last()
            val engineSub1 = transport.subIdByMethod["engine.state"]!!.last()
            val meshSub1 = transport.subIdByMethod["mesh.watch"]!!.last()

            // Repeated ensure calls while active must be no-ops.
            coordinator.ensureTrafficWatchLocked(client, 1000) {}
            coordinator.ensureLogWatchLocked(client, "info") { _, _ -> }
            coordinator.ensureEngineWatchIfNeededLocked(client, configRunning = true) {}
            coordinator.ensureMeshWatchLocked(client) {}
            assertEquals(4, transport.subscribedMethods.size)

            // Emit $/resync on all 4 streams.
            transport.emitResync(trafficSub1)
            transport.emitResync(logSub1)
            transport.emitResync(engineSub1)
            transport.emitResync(meshSub1)
            client.drainInbox()

            // Every single stream must have invoked onScheduleResync and cleared its dead handle.
            assertEquals(4, resyncSignals.get())
            assertNull(coordinator.trafficStream)
            assertNull(coordinator.logStream)
            assertNull(coordinator.engineStream)
            assertNull(coordinator.meshStream)

            // Re-sync pass must re-establish all 4 streams cleanly.
            coordinator.ensureTrafficWatchLocked(client, 1000) {}
            coordinator.ensureLogWatchLocked(client, "info") { _, _ -> }
            coordinator.ensureEngineWatchIfNeededLocked(client, configRunning = true) {}
            coordinator.ensureMeshWatchLocked(client) {}

            assertEquals(8, transport.subscribedMethods.size)
            assertNotNull(coordinator.trafficStream)
            assertTrue(coordinator.trafficStream!!.isActive)
            assertTrue(coordinator.logStream!!.isActive)
            assertTrue(coordinator.engineStream!!.isActive)
            assertTrue(coordinator.meshStream!!.isActive)
        } finally {
            coordinator.clearAll()
            client.close()
        }
    }

    @Test
    fun cancelledStreamHandleWithNonNullReferenceIsDetectedViaIsActiveAndResubscribed() = runBlocking {
        val transport = FakeRpcTransport()
        val client = JsonRpcClient(transport)
        val coordinator = CoreWatchResyncCoordinator {}

        try {
            client.openAndHello()
            coordinator.ensureTrafficWatchLocked(client, 1000) {}
            coordinator.ensureLogWatchLocked(client, "info") { _, _ -> }
            coordinator.ensureMeshWatchLocked(client) {}

            // Cancel handles directly without nulling coordinator fields (simulates stale handle).
            coordinator.trafficStream!!.cancel()
            coordinator.logStream!!.cancel()
            coordinator.meshStream!!.cancel()
            assertFalse(coordinator.trafficStream!!.isActive)
            assertFalse(coordinator.logStream!!.isActive)
            assertFalse(coordinator.meshStream!!.isActive)

            // Because guards check `?.isActive == true`, all three re-subscribe cleanly.
            coordinator.ensureTrafficWatchLocked(client, 1000) {}
            coordinator.ensureLogWatchLocked(client, "info") { _, _ -> }
            coordinator.ensureMeshWatchLocked(client) {}

            assertEquals(6, transport.subscribedMethods.size)
            assertTrue(coordinator.trafficStream!!.isActive)
            assertTrue(coordinator.logStream!!.isActive)
            assertTrue(coordinator.meshStream!!.isActive)
        } finally {
            coordinator.clearAll()
            client.close()
        }
    }
}
