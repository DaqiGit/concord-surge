package io.concordsurge.core.runtime

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class WatchSubscriptionCoordinatorTest {

    private class FakeTransport(
        private val onSend: (FakeTransport, JsonObject) -> Unit,
    ) : ConcordTransport {
        private val parser = Json { ignoreUnknownKeys = true }
        val sentFrames = CopyOnWriteArrayList<JsonObject>()
        @Volatile
        private var receiver: ConcordFrameReceiver? = null

        override fun start(homeDir: String, host: ConcordPlatformHost): Int = 0
        override fun stop(): Int = 0
        override fun isRunning(): Boolean = true
        override fun openCallback(receiver: ConcordFrameReceiver): Long {
            this.receiver = receiver
            return 1L
        }

        override fun send(sessionId: Long, frame: ByteArray): Int {
            val obj = parser.parseToJsonElement(frame.toString(Charsets.UTF_8)).jsonObject
            sentFrames.add(obj)
            onSend(this, obj)
            return 1
        }

        override fun close(sessionId: Long) {
            receiver = null
        }

        fun emit(jsonText: String) {
            receiver?.onFrame(jsonText.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun backgroundUsesCountersFalseAndExportsFinalTotalsOnClose(): Unit = runBlocking(Dispatchers.Default) {
        val nextSub = AtomicInteger(0)
        val connSubs = CopyOnWriteArrayList<Pair<Int, JsonObject>>()
        val transport = FakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> {
                    val sub = nextSub.incrementAndGet()
                    connSubs.add(sub to (req["params"]?.jsonObject ?: JsonObject(emptyMap())))
                    fake.emit("""{"id":$id,"result":{"sub":$sub,"snapshot":{"connections":[]}}}""")
                }
                "dns.watch" -> {
                    val sub = nextSub.incrementAndGet()
                    fake.emit("""{"id":$id,"result":{"sub":$sub}}""")
                }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        val store = ObservabilityStore(maxExportRecords = 64)
        store.setExportEnabled(true)
        try {
            client.openAndHello()
            val coordinator = WatchSubscriptionCoordinator(
                scope = scope,
                observability = store,
                onCountsUpdated = {},
                onScheduleSync = {},
                onResyncResubscribe = { _, _ -> },
                backgroundDebounceMs = 0L,
                handoffGraceMs = 40L,
            )

            // Default state is background -> counters=false, maxBatchMs=1000.
            coordinator.syncLocked(client)
            assertEquals(1, connSubs.size)
            val (subId, params) = connSubs[0]
            assertEquals(false, params["counters"]?.jsonPrimitive?.booleanOrNull)
            assertEquals(WatchSubscriptionCoordinator.BACKGROUND_BATCH_MS, params["maxBatchMs"]?.jsonPrimitive?.intOrNull)

            // Deliver open + final counters + ended + closed while counters=false.
            val t0 = 1_700_000_000_000L
            transport.emit(
                """{"method":"$/event","params":{"sub":$subId,"seq":1,"data":[""" +
                    """{"opened":[{"id":77,"start":$t0,"network":"tcp","sourceIp":"172.19.0.1","sourcePort":51000,"destinationIp":"1.1.1.1","destinationPort":443,"host":"api.example.com","inboundType":"tun","process":"com.example.app","uid":10050,"chains":["DIRECT"],"rule":"MATCH","rulePayload":"","upload":0,"download":0}],""" +
                    """"counters":[{"id":77,"upload":2048,"download":8192}],""" +
                    """"ended":[{"id":77,"reason":"finished","endedAt":${t0 + 400},"synCount":2}],""" +
                    """"closed":[77]}]}}""",
            )
            client.drainInbox()

            val page = store.exportClosedConnections(cursor = 0L, limit = 10)
            assertFalse(page.gap)
            assertEquals(1, page.items.size)
            val rec = page.items[0].record
            assertEquals(77L, rec.id)
            assertEquals(2048L, rec.upload)
            assertEquals(8192L, rec.download)
            assertEquals("finished", rec.end?.reason)
            assertEquals(2, rec.synCount)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun visibilityHandoffSubscribesBeforeCancellingDrainsOldStreamAndDeduplicatesOverlap(): Unit = runBlocking(Dispatchers.Default) {
        val nextSub = AtomicInteger(0)
        val wireOrder = CopyOnWriteArrayList<String>()
        var firstConnSub = -1
        var secondConnSub = -1
        val t0 = 1_700_000_000_000L

        val transport = FakeTransport { fake, req ->
            val method = req["method"]?.jsonPrimitive?.content ?: return@FakeTransport
            val id = req["id"]?.jsonPrimitive?.content
            when (method) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> {
                    val sub = nextSub.incrementAndGet()
                    wireOrder.add("subscribe:conn:$sub")
                    if (firstConnSub == -1) {
                        firstConnSub = sub
                        fake.emit(
                            """{"id":$id,"result":{"sub":$sub,"snapshot":{"connections":[""" +
                                """{"id":50,"start":$t0,"network":"tcp","sourceIp":"172.19.0.1","sourcePort":50000,"destinationIp":"9.9.9.9","destinationPort":443,"host":"handoff.example.com","inboundType":"tun","process":"com.example.app","uid":10051,"chains":["PROXY"],"rule":"MATCH","rulePayload":"","upload":0,"download":0}]}}}""",
                        )
                    } else {
                        secondConnSub = sub
                        // Connection 50 already closed just before new snapshot -> absent from new snapshot!
                        fake.emit("""{"id":$id,"result":{"sub":$sub,"snapshot":{"connections":[]}}}""")
                    }
                }
                "dns.watch" -> {
                    val sub = nextSub.incrementAndGet()
                    fake.emit("""{"id":$id,"result":{"sub":$sub}}""")
                }
                "$/credit" -> {
                    val sub = req["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.intOrNull
                    val n = req["params"]?.jsonObject?.get("n")?.jsonPrimitive?.intOrNull
                    if (n == 0 && sub == firstConnSub) {
                        wireOrder.add("flush:conn:$sub")
                        // Old stream flushes the final counters + closed event for connection 50!
                        fake.emit(
                            """{"method":"$/event","params":{"sub":$firstConnSub,"seq":1,"data":[""" +
                                """{"counters":[{"id":50,"upload":4096,"download":16384}],""" +
                                """"ended":[{"id":50,"reason":"finished","endedAt":${t0 + 900}}],""" +
                                """"closed":[50]}]}}""",
                        )
                        // Duplicate delivery arriving on new stream during overlap must be deduplicated.
                        if (secondConnSub > 0) {
                            fake.emit(
                                """{"method":"$/event","params":{"sub":$secondConnSub,"seq":1,"data":[""" +
                                    """{"opened":[{"id":50,"start":$t0,"network":"tcp","sourceIp":"172.19.0.1","sourcePort":50000,"destinationIp":"9.9.9.9","destinationPort":443,"host":"handoff.example.com","inboundType":"tun","process":"com.example.app","uid":10051,"chains":["PROXY"],"rule":"MATCH","rulePayload":"","upload":4096,"download":16384}],""" +
                                    """"ended":[{"id":50,"reason":"finished","endedAt":${t0 + 900}}],""" +
                                    """"closed":[50]}]}}""",
                            )
                        }
                    }
                }
                "$/cancel" -> {
                    val sub = req["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.intOrNull
                    if (sub == firstConnSub) wireOrder.add("cancel:conn:$sub")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        val store = ObservabilityStore(maxExportRecords = 64)
        store.setExportEnabled(true)
        try {
            client.openAndHello()
            val coordinator = WatchSubscriptionCoordinator(
                scope = scope,
                observability = store,
                onCountsUpdated = {},
                onScheduleSync = {},
                onResyncResubscribe = { _, _ -> },
                backgroundDebounceMs = 0L,
                handoffGraceMs = 40L,
            )

            // Initial background subscription.
            coordinator.syncLocked(client)
            // Transition to foreground -> triggers subscribe-before-cancel handoff.
            assertTrue(coordinator.setUiVisible(true))
            coordinator.syncLocked(client)

            // Verify exact subscribe-before-flush-before-cancel ordering.
            assertEquals(
                listOf(
                    "subscribe:conn:$firstConnSub",
                    "subscribe:conn:$secondConnSub",
                    "flush:conn:$firstConnSub",
                    "cancel:conn:$firstConnSub",
                ),
                wireOrder,
            )

            // Connection 50 must be exported EXACTLY ONCE with its true final totals and ZERO gap!
            val page = store.exportClosedConnections(cursor = 0L, limit = 10)
            assertFalse(page.gap)
            assertEquals(1, page.items.size)
            val rec = page.items[0].record
            assertEquals(50L, rec.id)
            assertEquals(4096L, rec.upload)
            assertEquals(16384L, rec.download)
            assertEquals("finished", rec.end?.reason)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun droppedEventsResyncAndUnconfirmedMissingConnectionRecordExportGaps(): Unit = runBlocking(Dispatchers.Default) {
        val nextSub = AtomicInteger(0)
        val connSubIds = CopyOnWriteArrayList<Int>()
        val t0 = 1_700_000_000_000L

        val transport = FakeTransport { fake, req ->
            val method = req["method"]?.jsonPrimitive?.content ?: return@FakeTransport
            val id = req["id"]?.jsonPrimitive?.content
            when (method) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> {
                    val sub = nextSub.incrementAndGet()
                    connSubIds.add(sub)
                    if (connSubIds.size == 1) {
                        // Active connection 99 present initially.
                        fake.emit(
                            """{"id":$id,"result":{"sub":$sub,"snapshot":{"connections":[""" +
                                """{"id":99,"start":$t0,"network":"tcp","sourceIp":"172.19.0.1","sourcePort":50099,"destinationIp":"8.8.8.8","destinationPort":443,"host":"ghost.example.com","inboundType":"tun","process":"com.example.app","uid":10052,"chains":["DIRECT"],"rule":"MATCH","rulePayload":"","upload":100,"download":200}]}}}""",
                        )
                    } else {
                        // Subsequent snapshot drops 99 without old stream sending a closed delta.
                        fake.emit("""{"id":$id,"result":{"sub":$sub,"snapshot":{"connections":[]}}}""")
                    }
                }
                "dns.watch" -> {
                    val sub = nextSub.incrementAndGet()
                    fake.emit("""{"id":$id,"result":{"sub":$sub}}""")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mutex = Mutex()
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        val store = ObservabilityStore(maxExportRecords = 64)
        store.setExportEnabled(true)
        try {
            client.openAndHello()
            val coordinator = WatchSubscriptionCoordinator(
                scope = scope,
                observability = store,
                onCountsUpdated = {},
                onScheduleSync = {},
                onResyncResubscribe = { c, action ->
                    scope.launch {
                        mutex.withLock { action(c) }
                    }
                },
                backgroundDebounceMs = 0L,
                handoffGraceMs = 30L,
            )

            mutex.withLock { coordinator.syncLocked(client) }
            val sub1 = connSubIds[0]

            // 1. Transition to foreground without old stream closing #99 -> handoff_incomplete gap!
            coordinator.setUiVisible(true)
            mutex.withLock { coordinator.syncLocked(client) }

            val p1 = store.exportClosedConnections(cursor = 0L, limit = 10)
            assertTrue(p1.gap)
            assertEquals("handoff_incomplete", p1.gapReason)
            assertEquals(1, p1.items.size)
            assertEquals(99L, p1.items[0].record.id)

            // 2. Dropped events on active stream record stream_dropped gap when crossed.
            val sub2 = connSubIds[1]
            transport.emit(
                """{"method":"$/event","params":{"sub":$sub2,"seq":1,"dropped":3,"data":[""" +
                    """{"opened":[{"id":100,"start":${t0 + 2000},"network":"tcp","sourceIp":"172.19.0.1","sourcePort":50100,"destinationIp":"8.8.4.4","destinationPort":443,"host":"after-drop.example.com","inboundType":"tun","process":"com.example.app","uid":10052,"chains":["DIRECT"],"rule":"MATCH","rulePayload":"","upload":10,"download":20}],""" +
                    """"ended":[{"id":100,"reason":"finished","endedAt":${t0 + 2100}}],""" +
                    """"closed":[100]}]}}""",
            )
            client.drainInbox()

            val p2 = store.exportClosedConnections(cursor = p1.nextCursor, limit = 10)
            assertTrue(p2.gap)
            assertEquals("stream_dropped", p2.gapReason)
            assertEquals(3L, p2.droppedCount)
            assertEquals(listOf(100L), p2.items.map { it.record.id })

            // 3. $/resync triggers resubscribe and records stream_resync gap.
            transport.emit("""{"method":"$/resync","params":{"sub":$sub2}}""")
            val deadline = System.currentTimeMillis() + 2_000L
            while (connSubIds.size < 3 && System.currentTimeMillis() < deadline) {
                delay(15L)
            }
            assertEquals(3, connSubIds.size)
            val sub3 = connSubIds[2]
            transport.emit(
                """{"method":"$/event","params":{"sub":$sub3,"seq":1,"data":[""" +
                    """{"opened":[{"id":101,"start":${t0 + 3000},"network":"tcp","sourceIp":"172.19.0.1","sourcePort":50101,"destinationIp":"8.8.4.4","destinationPort":443,"host":"after-resync.example.com","inboundType":"tun","process":"com.example.app","uid":10052,"chains":["DIRECT"],"rule":"MATCH","rulePayload":"","upload":10,"download":20}],""" +
                    """"ended":[{"id":101,"reason":"finished","endedAt":${t0 + 3100}}],""" +
                    """"closed":[101]}]}}""",
            )
            client.drainInbox()

            val p3 = store.exportClosedConnections(cursor = p2.nextCursor, limit = 10)
            assertTrue(p3.gap)
            assertEquals("stream_resync", p3.gapReason)
            assertEquals(1L, p3.droppedCount)
            assertEquals(listOf(101L), p3.items.map { it.record.id })
            assertTrue(sub1 < sub2 && sub2 < sub3)
        } finally {
            client.close()
            scope.cancel()
        }
    }
}
