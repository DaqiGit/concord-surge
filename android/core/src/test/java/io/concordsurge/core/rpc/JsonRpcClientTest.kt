package io.concordsurge.core.rpc

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class JsonRpcClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    private class FakeTransport(
        private val onSend: (FakeTransport, JsonObject) -> Unit,
    ) : ConcordTransport {
        val sentFrames = CopyOnWriteArrayList<JsonObject>()
        private val receiverRef = AtomicReference<ConcordFrameReceiver?>()

        override fun start(): Int = 0
        override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0
        override fun openCallback(receiver: ConcordFrameReceiver): Long {
            receiverRef.set(receiver)
            return 42L
        }

        override fun send(session: Long, data: ByteArray): Int {
            val obj = Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject
            sentFrames.add(obj)
            onSend(this, obj)
            return 1
        }

        override fun close(session: Long) {
            receiverRef.getAndSet(null)?.onClosed()
        }

        override fun adoptFd(fd: Int): Long = 100L

        fun emit(payload: String) {
            receiverRef.get()?.onFrame(payload.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun openAndHelloCorrelatesResponseAndPropagatesStructuredErrors() = runBlocking {
        val transport = FakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1,"server":{"implementation":"concord"}}}""")
                "config.patch" -> fake.emit("""{"id":$id,"error":{"code":-32602,"message":"bad mode","data":{"kind":"invalid_params"}}}""")
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            val hello = client.openAndHello()
            assertEquals(1, hello["protocol"]?.jsonPrimitive?.int)

            val helloReq = transport.sentFrames.first()
            assertEquals("core.hello", helloReq["method"]?.jsonPrimitive?.content)
            assertEquals(1, helloReq["params"]?.jsonObject?.get("protocol")?.jsonObject?.get("min")?.jsonPrimitive?.int)

            try {
                client.call("config.patch", buildJsonObject { put("mode", "invalid") })
                fail("Expected RpcException")
            } catch (e: RpcException) {
                assertEquals("invalid_params", e.kind)
                assertEquals("bad mode", e.message)
                assertEquals(-32602, e.code)
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun streamSubscribeDeliversSnapshotReplenishesCreditAndHandlesResyncAndCancel() = runBlocking {
        val transport = FakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> fake.emit("""{"id":$id,"result":{"sub":7,"snapshot":{"connections":[{"id":1}]}}}""")
                "dns.watch" -> fake.emit("""{"id":$id,"result":{"sub":8}}""")
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()

            val snapshots = CopyOnWriteArrayList<JsonElement?>()
            val receivedEvents = CopyOnWriteArrayList<JsonElement>()
            val resynced = AtomicBoolean(false)

            val connHandle = client.subscribe(
                method = "connection.watch",
                params = buildJsonObject { put("counters", true) },
                initialCredit = 4,
                onSnapshot = { snapshots.add(it) },
                onEvents = { events, _ -> receivedEvents.addAll(events) },
                onResync = { resynced.set(true) },
            )

            assertEquals(1, snapshots.size)

            // Push an $/event batch and verify automatic $/credit replenishment.
            transport.emit("""{"method":"$/event","params":{"sub":7,"seq":1,"data":[{"opened":[{"id":2}]}]}}""")
            waitUntil { receivedEvents.size == 1 && transport.sentFrames.any { it["method"]?.jsonPrimitive?.content == "$/credit" } }

            val creditFrame = transport.sentFrames.first { it["method"]?.jsonPrimitive?.content == "$/credit" }
            assertEquals(7, creditFrame["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.int)
            assertEquals(1, creditFrame["params"]?.jsonObject?.get("n")?.jsonPrimitive?.int)

            assertEquals(listOf("opened"), receivedEvents.single().jsonObject.keys.toList())

            // Push $/resync and verify callback fires.
            transport.emit("""{"method":"$/resync","params":{"sub":7}}""")
            waitUntil { resynced.get() }
            assertTrue(resynced.get())

            // Subscribe to dns.watch and cancel it; verify $/cancel is sent.
            val dnsHandle = client.subscribe(
                method = "dns.watch",
                onEvents = { _, _ -> },
            )
            dnsHandle.cancel()
            connHandle.cancel()
            assertTrue(
                transport.sentFrames.any {
                    it["method"]?.jsonPrimitive?.content == "$/cancel" &&
                        it["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.int == 8
                },
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun eventsSentRightAfterTheSubscribeReplyAreDelivered() = runBlocking {
        val transport = FakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> {
                    fake.emit("""{"id":$id,"result":{"sub":7,"snapshot":{"n":0}}}""")
                    repeat(20) { fake.emit("""{"method":"$/event","params":{"sub":7,"seq":${it + 1},"data":[{"n":${it + 1}}]}}""") }
                }
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()
            val seen = CopyOnWriteArrayList<Int>()
            fun number(e: JsonElement?) = e!!.jsonObject.getValue("n").jsonPrimitive.int
            client.subscribe(
                method = "connection.watch",
                onSnapshot = { seen.add(number(it)) },
                onEvents = { events, _ -> events.forEach { seen.add(number(it)) } },
            )
            waitUntil { seen.size == 21 }
            assertEquals((0..20).toList(), seen.toList())
            waitUntil { transport.sentFrames.count { it["method"]?.jsonPrimitive?.content == "$/credit" } == 20 }
            assertEquals(20, transport.sentFrames.count { it["method"]?.jsonPrimitive?.content == "$/credit" })
        } finally {
            client.close()
        }
    }

    @Test
    fun timeoutIsAnRpcErrorAndNotACancellation() = runBlocking {
        val transport = FakeTransport { fake, req ->
            if (req["method"]?.jsonPrimitive?.content == "core.hello") {
                fake.emit("""{"id":${req["id"]},"result":{}}""")
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()
            val error = runCatching { client.call("proxy.groups", timeoutMs = 50) }.exceptionOrNull()
            assertEquals("timeout", (error as RpcException).kind)
        } finally {
            client.close()
        }
    }

    @Test
    fun aSessionClosedByTheCoreIsNoLongerOpen() = runBlocking {
        val transport = FakeTransport { fake, req ->
            fake.emit("""{"id":${req["id"]},"result":{}}""")
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()
            assertTrue(client.isOpen())
            transport.close(42L)
            assertEquals(false, client.isOpen())
            assertTrue(runCatching { client.call("core.stats") }.exceptionOrNull() is RpcException)
        } finally {
            client.close()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(10L)
        }
    }

    @Test
    fun abandonedSubscribeCancelsLateReplyAndInFlightRegistrationWithoutApplyingSnapshot() = runBlocking {
        val pendingReqIds = CopyOnWriteArrayList<Long>()
        val transport = FakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content?.toLongOrNull() ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> pendingReqIds.add(id)
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()

            // Case 1: subscribe times out BEFORE server reply arrives; late reply must NOT apply snapshot and MUST send $/cancel.
            val snapshotCalled = AtomicBoolean(false)
            val err = runCatching {
                client.subscribe(
                    method = "connection.watch",
                    onSnapshot = { snapshotCalled.set(true) },
                    onEvents = { _, _ -> },
                    timeoutMs = 50L,
                )
            }.exceptionOrNull()
            assertTrue("Expected timeout RpcException, got $err", err is RpcException && err.kind == "timeout")
            val timedOutId = pendingReqIds.removeAt(0)

            // Server sends late reply after timeout!
            transport.emit("""{"id":$timedOutId,"result":{"sub":99,"snapshot":{"connections":[{"id":1}]}}}""")
            client.drainInbox()

            assertTrue("Snapshot must NOT be applied after caller timed out", !snapshotCalled.get())
            assertTrue(
                "Late reply for abandoned subscribe must send \$/cancel(99)",
                transport.sentFrames.any {
                    it["method"]?.jsonPrimitive?.content == "$/cancel" &&
                        it["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.int == 99
                },
            )

            // Case 2: caller cancels WHILE frame loop is executing onSnapshot -> must cancel stream 100 and never replenish credit.
            val enteredSnapshot = java.util.concurrent.CountDownLatch(1)
            val releaseSnapshot = java.util.concurrent.CountDownLatch(1)
            val eventsOnAbandoned = CopyOnWriteArrayList<JsonElement>()
            val job = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                client.subscribe(
                    method = "connection.watch",
                    onSnapshot = {
                        enteredSnapshot.countDown()
                        releaseSnapshot.await(2, java.util.concurrent.TimeUnit.SECONDS)
                    },
                    onEvents = { events, _ -> eventsOnAbandoned.addAll(events) },
                    timeoutMs = 5_000L,
                )
            }
            waitUntil { pendingReqIds.isNotEmpty() }
            val inflightId = pendingReqIds.removeAt(0)
            transport.emit("""{"id":$inflightId,"result":{"sub":100,"snapshot":{"connections":[]}}}""")
            assertTrue("Frame loop did not enter onSnapshot", enteredSnapshot.await(2, java.util.concurrent.TimeUnit.SECONDS))

            // Cancel caller while frame loop is paused inside onSnapshot.
            job.cancel()
            job.join()
            releaseSnapshot.countDown()

            // Push an event on sub 100 after snapshot completes: must be ignored and no $/credit sent.
            transport.emit("""{"method":"$/event","params":{"sub":100,"seq":1,"data":[{"opened":[{"id":5}]}]}}""")
            client.drainInbox()

            assertTrue(
                "Stream abandoned mid-registration must send \$/cancel(100)",
                transport.sentFrames.any {
                    it["method"]?.jsonPrimitive?.content == "$/cancel" &&
                        it["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.int == 100
                },
            )
            assertTrue("Abandoned stream must not deliver subsequent events", eventsOnAbandoned.isEmpty())
            assertTrue(
                "Abandoned stream must not replenish credit",
                transport.sentFrames.none {
                    it["method"]?.jsonPrimitive?.content == "$/credit" &&
                        it["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.int == 100
                },
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun flushAndCancelStreamsDrainsMoreThanFourBackloggedBatchesUnderStrictCreditAndFlagsResyncUnclean() = runBlocking {
        // Simulate a server enforcing strict credit accounting (initialCredit = 4, 6 unique backlogged batches!).
        val creditLock = Any()
        var remainingCredit = 0
        val backlog = ArrayDeque<Int>((1..6).toList())
        var activeSub = -1L

        lateinit var transport: FakeTransport
        fun flushIfAllowed() {
            while (true) {
                val seq = synchronized(creditLock) {
                    if (remainingCredit <= 0 || backlog.isEmpty()) return
                    remainingCredit--
                    backlog.removeFirst()
                }
                transport.emit("""{"method":"$/event","params":{"sub":$activeSub,"seq":$seq,"data":[{"n":$seq}]}}""")
            }
        }

        transport = FakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> {
                    activeSub = 11L
                    synchronized(creditLock) { remainingCredit = 4 }
                    fake.emit("""{"id":$id,"result":{"sub":11,"snapshot":{"connections":[]}}}""")
                }
                "dns.watch" -> {
                    fake.emit("""{"id":$id,"result":{"sub":12,"snapshot":{}}}""")
                }
                "$/credit" -> {
                    val sub = req["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.int ?: return@FakeTransport
                    val n = req["params"]?.jsonObject?.get("n")?.jsonPrimitive?.int ?: return@FakeTransport
                    if (sub == 11) {
                        synchronized(creditLock) { remainingCredit += n }
                        flushIfAllowed()
                    }
                }
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()
            val delivered = CopyOnWriteArrayList<Int>()
            val handle = client.subscribe(
                method = "connection.watch",
                initialCredit = 4,
                onEvents = { events, _ ->
                    events.forEach { delivered.add(it.jsonObject["n"]!!.jsonPrimitive.int) }
                },
            )

            // Drain old stream: server only sends batches on $/credit(0) + subsequent $/credit(1) replenishments.
            // With 6 backlogged batches and initialCredit=4, batches 5 & 6 REQUIRE credit replenishment during drain!
            val res = client.flushAndCancelStreams(listOf(handle), graceMs = 120L)
            assertEquals("All 6 backlogged batches must be delivered before cancel", listOf(1, 2, 3, 4, 5, 6), delivered.toList())
            assertTrue("Clean drain after all 6 batches settle", res[handle]?.drainedCleanly == true)

            // G1d: If an old stream already received $/resync before drain starts, drainedCleanly MUST be false!
            val resyncedHandle = client.subscribe(
                method = "dns.watch",
                onEvents = { _, _ -> },
            )
            transport.emit("""{"method":"$/resync","params":{"sub":12}}""")
            client.drainInbox()
            val resyncedDrain = client.flushAndCancelStreams(listOf(resyncedHandle), graceMs = 20L)
            assertTrue("Already-resynced old stream must report drainedCleanly=false", resyncedDrain[resyncedHandle]?.drainedCleanly == false)
        } finally {
            client.close()
        }
    }

    @Test
    fun flushAndCancelStreamsBoundsTotalWaitOnWedgedLoopAndCompletesOnClientClose() = runBlocking {
        val enteredSlow = java.util.concurrent.CountDownLatch(1)
        val releaseSlow = java.util.concurrent.CountDownLatch(1)
        val transport = FakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> fake.emit("""{"id":$id,"result":{"sub":21,"snapshot":{"connections":[]}}}""")
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()
            val handle = client.subscribe(
                method = "connection.watch",
                onEvents = { _, _ ->
                    enteredSlow.countDown()
                    releaseSlow.await(5, java.util.concurrent.TimeUnit.SECONDS)
                },
            )
            // Wedge the frame loop in a slow event consumer and verify flushAndCancelStreams respects totalTimeoutMs!
            transport.emit("""{"method":"$/event","params":{"sub":21,"seq":1,"data":[{"n":1}]}}""")
            assertTrue(enteredSlow.await(2, java.util.concurrent.TimeUnit.SECONDS))

            val res = client.flushAndCancelStreams(listOf(handle), graceMs = 10L, totalTimeoutMs = 80L)
            assertTrue("Timed-out drain on wedged frame loop must report drainedCleanly=false", res[handle]?.drainedCleanly == false)
            assertTrue("Forced local cleanup must mark handle inactive", !handle.isActive)

            // Closing client while barriers are enqueued must never hang.
            releaseSlow.countDown()
            client.close()
            val completed = kotlinx.coroutines.withTimeoutOrNull(500L) {
                client.drainInbox()
                true
            } ?: false
            assertTrue("drainInbox after close must return promptly", completed)
        } finally {
            releaseSlow.countDown()
            client.close()
        }
    }
}
