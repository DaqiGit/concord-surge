package io.concordsurge.core.runtime

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class WatchSubscriptionCoordinatorTest {

    private class ScriptedWatchTransport : ConcordTransport {
        private val json = Json { ignoreUnknownKeys = true }
        private val nextSub = AtomicLong(1L)
        @Volatile
        private var receiver: ConcordFrameReceiver? = null
        val sentFrames = CopyOnWriteArrayList<JsonObject>()
        val activeSubs = CopyOnWriteArrayList<Long>()
        @Volatile
        var failNextConnectionWatch: Boolean = false
        @Volatile
        var onBeforeFailConnectionWatch: (() -> Unit)? = null
        @Volatile
        var connectionSnapshotProvider: (Long) -> JsonObject = { buildJsonObject { put("connections", JsonArray(emptyList())) } }
        @Volatile
        var onFlushCredit: ((Long) -> Unit)? = null
        @Volatile
        var onCancel: ((Long) -> Unit)? = null

        override fun start(): Int = 0

        override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0

        override fun adoptFd(fd: Int): Long = 0L

        override fun openCallback(receiver: ConcordFrameReceiver): Long {
            this.receiver = receiver
            return 1L
        }

        override fun send(sessionId: Long, frame: ByteArray): Int {
            val obj = json.parseToJsonElement(frame.toString(Charsets.UTF_8)).jsonObject
            sentFrames.add(obj)
            val id = obj["id"]?.jsonPrimitive?.longOrNull
            val method = obj["method"]?.jsonPrimitive?.content ?: return 1
            val params = obj["params"] as? JsonObject

            when (method) {
                "core.hello" -> {
                    emit(buildJsonObject {
                        put("id", id!!)
                        put("result", buildJsonObject { put("server", "fake-concord") })
                    })
                }
                "connection.watch" -> {
                    if (failNextConnectionWatch) {
                        failNextConnectionWatch = false
                        onBeforeFailConnectionWatch?.invoke()
                        emit(buildJsonObject {
                            put("id", id!!)
                            put("error", buildJsonObject {
                                put("code", -32000)
                                put("message", "simulated subscribe failure")
                            })
                        })
                    } else {
                        val sub = nextSub.getAndIncrement()
                        activeSubs.add(sub)
                        emit(buildJsonObject {
                            put("id", id!!)
                            put("result", buildJsonObject {
                                put("sub", sub)
                                put("snapshot", connectionSnapshotProvider(sub))
                            })
                        })
                    }
                }
                "dns.watch" -> {
                    val sub = nextSub.getAndIncrement()
                    activeSubs.add(sub)
                    emit(buildJsonObject {
                        put("id", id!!)
                        put("result", buildJsonObject {
                            put("sub", sub)
                            put("snapshot", buildJsonObject {})
                        })
                    })
                }
                "$/cancel" -> {
                    val sub = params?.get("sub")?.jsonPrimitive?.longOrNull
                    if (sub != null) {
                        onCancel?.invoke(sub)
                        activeSubs.remove(sub)
                    }
                }
                "$/credit" -> {
                    val sub = params?.get("sub")?.jsonPrimitive?.longOrNull
                    val n = params?.get("n")?.jsonPrimitive?.intOrNull
                    if (sub != null && n == 0) {
                        onFlushCredit?.invoke(sub)
                    }
                }
            }
            return 1
        }

        override fun close(sessionId: Long) {
            receiver?.onClosed()
            receiver = null
        }

        fun emit(obj: JsonObject) {
            receiver?.onFrame(obj.toString().toByteArray(Charsets.UTF_8))
        }

        fun emitEvent(sub: Long, data: List<JsonElement>, dropped: Int = 0) {
            emit(buildJsonObject {
                put("method", "$/event")
                put("params", buildJsonObject {
                    put("sub", sub)
                    put("seq", 1)
                    put("dropped", dropped)
                    put("data", JsonArray(data))
                })
            })
        }
    }

    private fun openCloseDelta(id: Long, startMs: Long, up: Long, down: Long): JsonObject =
        buildJsonObject {
            put("opened", buildJsonArray {
                add(buildJsonObject {
                    put("id", id)
                    put("start", startMs)
                    put("network", "tcp")
                    put("sourceIp", "10.0.0.1")
                    put("sourcePort", 40000 + id.toInt())
                    put("destinationPort", 443)
                    put("host", "h$id.example.com")
                    put("inboundType", "tun")
                    put("chains", JsonArray(listOf(JsonPrimitive("HK-01"), JsonPrimitive("PROXY"))))
                    put("rule", "MATCH")
                    put("upload", 0L)
                    put("download", 0L)
                })
            })
            put("counters", buildJsonArray {
                add(buildJsonObject { put("id", id); put("upload", up); put("download", down) })
            })
            put("ended", buildJsonArray {
                add(buildJsonObject { put("id", id); put("reason", "finished"); put("endedAt", startMs + 500L) })
            })
            put("closed", buildJsonArray { add(JsonPrimitive(id)) })
        }

    @Test
    fun visibilitySwitchSubscribesBeforeCancelDeduplicatesOverlapAndSetsBatchParams() = runBlocking {
        var nowMs = 1_700_000_000_000L
        val store = ObservabilityStore(maxRequests = 100, maxDns = 100, clockMs = { nowMs }, monotonicMs = { nowMs })
        store.setExportEnabled(true)
        val transport = ScriptedWatchTransport()
        val client = JsonRpcClient(transport = transport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mutex = Mutex()
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 40L,
        )
        try {
            client.openAndHello()

            // 1. Initial sync while UI is invisible (background): counters=false, maxBatchMs=1000.
            mutex.withLock { coordinator.syncLocked(client) }
            val bgConnReq = transport.sentFrames.last { it["method"]?.jsonPrimitive?.content == "connection.watch" }
            val bgConnParams = bgConnReq["params"]!!.jsonObject
            assertEquals(false, bgConnParams["counters"]?.jsonPrimitive?.booleanOrNull)
            assertEquals(1000, bgConnParams["maxBatchMs"]?.jsonPrimitive?.intOrNull)

            val bgDnsReq = transport.sentFrames.last { it["method"]?.jsonPrimitive?.content == "dns.watch" }
            assertEquals(1000, bgDnsReq["params"]!!.jsonObject["maxBatchMs"]?.jsonPrimitive?.intOrNull)

            val oldConnSub = transport.activeSubs[0]
            val oldDnsSub = transport.activeSubs[1]

            // Connection #1 opens and stays active in background (no counter ticks while counters=false).
            transport.emitEvent(
                oldConnSub,
                listOf(
                    buildJsonObject {
                        put("opened", buildJsonArray {
                            add(buildJsonObject {
                                put("id", 1L)
                                put("start", nowMs)
                                put("network", "tcp")
                                put("sourceIp", "10.0.0.1")
                                put("sourcePort", 40001)
                                put("destinationPort", 443)
                                put("host", "long.example.com")
                                put("inboundType", "tun")
                                put("chains", JsonArray(listOf(JsonPrimitive("HK-01"), JsonPrimitive("PROXY"))))
                                put("rule", "MATCH")
                                put("upload", 0L)
                                put("download", 0L)
                            })
                        })
                    },
                ),
            )
            // Connection #2 opens & closes in background with final totals.
            transport.emitEvent(oldConnSub, listOf(openCloseDelta(2L, nowMs + 100L, up = 200L, down = 2000L)))
            client.drainInbox()

            // Advance 30 seconds in background; #1 transfers 30 MB while counters=false.
            nowMs += 30_000L
            // During handoff to foreground:
            // - New snapshot carries #1 with 30 MB accumulated over 30s.
            // - When oldConnSub receives $/credit(n=0) flush, it emits:
            //     * #3 (short-lived conn that opened & closed in oldSub's pending 1000ms batch!)
            //     * #4 (overlapping conn also emitted on newSub!)
            val overlapDelta4 = openCloseDelta(4L, nowMs + 10L, up = 400L, down = 4000L)
            val dnsOverlap = buildJsonObject {
                put("id", 77L)
                put("domain", "overlap.dns.test")
                put("type", "A")
                put("initiator", "app")
                put("upstream", "1.1.1.1")
                put("cached", false)
                put("answers", JsonArray(listOf(JsonPrimitive("1.1.1.1"))))
                put("rcode", "NOERROR")
                put("delay", 10L)
                put("time", nowMs)
            }
            var newConnSubId = -1L
            transport.connectionSnapshotProvider = { sub ->
                newConnSubId = sub
                buildJsonObject {
                    put("connections", buildJsonArray {
                        add(buildJsonObject {
                            put("id", 1L)
                            put("start", nowMs - 30_000L)
                            put("network", "tcp")
                            put("sourceIp", "10.0.0.1")
                            put("sourcePort", 40001)
                            put("destinationPort", 443)
                            put("host", "long.example.com")
                            put("inboundType", "tun")
                            put("chains", JsonArray(listOf(JsonPrimitive("HK-01"), JsonPrimitive("PROXY"))))
                            put("rule", "MATCH")
                            put("upload", 0L)
                            put("download", 30_000_000L)
                        })
                    })
                }
            }
            transport.onFlushCredit = { sub ->
                if (sub == oldConnSub) {
                    transport.emitEvent(sub, listOf(openCloseDelta(3L, nowMs - 200L, up = 300L, down = 3000L), overlapDelta4))
                    if (newConnSubId > 0L) {
                        transport.emitEvent(newConnSubId, listOf(overlapDelta4))
                    }
                } else if (sub == oldDnsSub) {
                    transport.emitEvent(sub, listOf(dnsOverlap))
                    val newDnsSub = transport.activeSubs.last { it != oldConnSub && it != oldDnsSub && it != newConnSubId }
                    transport.emitEvent(newDnsSub, listOf(dnsOverlap))
                }
            }

            // Switch to foreground (visible=true): counters=true, maxBatchMs omitted (default 16ms).
            coordinator.setUiVisible(true)
            mutex.withLock { coordinator.syncLocked(client) }
            client.drainInbox()

            val fgConnReq = transport.sentFrames.last { it["method"]?.jsonPrimitive?.content == "connection.watch" }
            val fgConnParams = fgConnReq["params"]!!.jsonObject
            assertEquals(true, fgConnParams["counters"]?.jsonPrimitive?.booleanOrNull)
            assertNull(fgConnParams["maxBatchMs"])

            val fgDnsReq = transport.sentFrames.last { it["method"]?.jsonPrimitive?.content == "dns.watch" }
            assertNull(fgDnsReq["params"]!!.jsonObject["maxBatchMs"])

            // Verify subscribe-before-cancel order: new connection.watch was sent BEFORE $/cancel(oldConnSub).
            val newConnIdx = transport.sentFrames.indexOfLast { it["method"]?.jsonPrimitive?.content == "connection.watch" }
            val flushOldIdx = transport.sentFrames.indexOfFirst {
                it["method"]?.jsonPrimitive?.content == "$/credit" &&
                    it["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.longOrNull == oldConnSub &&
                    it["params"]?.jsonObject?.get("n")?.jsonPrimitive?.intOrNull == 0
            }
            val cancelOldIdx = transport.sentFrames.indexOfFirst {
                it["method"]?.jsonPrimitive?.content == "$/cancel" &&
                    it["params"]?.jsonObject?.get("sub")?.jsonPrimitive?.longOrNull == oldConnSub
            }
            assertTrue("New subscribe must precede flush & cancel ($newConnIdx < $flushOldIdx < $cancelOldIdx)", newConnIdx in 0 until flushOldIdx && flushOldIdx < cancelOldIdx)

            // Verify zero lost connections (#2, #3, #4 all closed, #1 active) and zero duplicate counting/export!
            assertEquals(1, store.activeRecords().size)
            assertEquals(setOf(2L, 3L, 4L), store.closedRecords().map { it.id }.toSet())
            assertEquals(3, store.closedRecords().size)

            val exported = store.exportClosedConnections(cursor = 0L, limit = 20)
            assertEquals(listOf(2L, 3L, 4L), exported.items.map { it.record.id })
            assertEquals(listOf(2000L, 3000L, 4000L), exported.items.map { it.record.download })
            assertFalse("No export gap should be recorded on clean handoff", exported.gap)

            // Verify cumulative traffic & no fake 30 MB/s spike on foreground recovery!
            val hk = store.policyStatsSummary().exitPolicies.first { it.name == "HK-01" }
            assertEquals(4L, hk.hits)
            assertEquals(200L + 300L + 400L, hk.uploadBytes)
            assertEquals(30_000_000L + 2000L + 3000L + 4000L, hk.downloadBytes)
            assertTrue("30 MB over 30s must amortize (~1 MB/s), not spike: ${hk.peakDownloadBps}", hk.peakDownloadBps <= 1_500_000L)

            // Verify DNS overlap deduplication, live subscription count, and bounded TTL expiry!
            assertEquals(1, store.queryDns().totalCount)
            assertEquals(1L, store.policyStatsSummary().dnsTotalHits)
            assertEquals("Only new foreground conn + dns streams must stay active", 2, transport.activeSubs.size)
            assertFalse("Active overlap recording must end after handoff", store.isWatchHandoffOverlapActive())
            assertTrue("Bounded dedup entries stay retained during post-handoff TTL", store.handoffDedupEntryCount() > 0)
            // After TTL expires, dedup state drops to 0.
            nowMs += ObservabilityStore.DEFAULT_HANDOFF_DEDUP_RETAIN_MS + 1L
            assertEquals(0, store.handoffDedupEntryCount())
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun failedNewSubscriptionPreservesExistingOldSubscription() = runBlocking {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        store.setExportEnabled(true)
        val transport = ScriptedWatchTransport()
        val client = JsonRpcClient(transport = transport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 20L,
        )
        try {
            client.openAndHello()
            coordinator.syncLocked(client)
            val initialConnSub = transport.activeSubs[0]

            // Fail the upcoming foreground subscribe attempt.
            transport.failNextConnectionWatch = true
            coordinator.setUiVisible(true)
            val threw = runCatching { coordinator.syncLocked(client) }.isFailure
            assertTrue("Expected subscribe failure to propagate", threw)

            // Old subscription must NOT have been cancelled and must still deliver events!
            assertTrue("Old connection.watch must remain active", initialConnSub in transport.activeSubs)
            assertEquals(2, transport.activeSubs.size)
            transport.emitEvent(initialConnSub, listOf(openCloseDelta(99L, 1_700_000_000_000L, up = 10L, down = 999L)))
            client.drainInbox()
            assertEquals(1, store.closedRecords().size)
            assertEquals(1, store.exportClosedConnections(0L, 10).items.size)
            assertEquals(999L, store.closedRecords().first().download)
            val hk = store.policyStatsSummary().exitPolicies.first { it.name == "HK-01" }
            assertEquals(10L, hk.uploadBytes)
            assertEquals(999L, hk.downloadBytes)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun rapidVisibilityToggleDebouncesBackgroundAndAppliesForegroundImmediately() = runBlocking {
        val store = ObservabilityStore(maxRequests = 20, maxDns = 20)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val syncCalls = CopyOnWriteArrayList<Boolean>() // records releaseMemory flag
        val gates = List(2) { CompletableDeferred<Unit>() to CompletableDeferred<Unit>() }
        val gateIdx = AtomicInteger(0)
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = { releaseMem -> syncCalls.add(releaseMem) },
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 3_000L,
            handoffGraceMs = 10L,
            debounceDelay = {
                val (entered, release) = gates[gateIdx.getAndIncrement()]
                entered.complete(Unit)
                release.await()
            },
        )
        try {
            // 1. Foreground applies immediately.
            coordinator.setUiVisible(true)
            assertTrue(coordinator.desiredConnectionCounters())
            assertNull(coordinator.desiredBatchMs())
            assertEquals(listOf(false), syncCalls)

            // 2. Rapid screen-off -> screen-on before debounce completes: no background switch happens!
            coordinator.setUiVisible(false)
            gates[0].first.await()
            assertTrue("Should still be effectively foreground during debounce", coordinator.desiredConnectionCounters())
            coordinator.setUiVisible(true)
            gates[0].second.complete(Unit)
            assertTrue("Background switch must be cancelled on quick return to foreground", coordinator.desiredConnectionCounters())
            assertFalse("releaseMemory background sync must not have fired", syncCalls.any { it })

            // 3. Sustained background past debounce fires background sync with releaseMemory=true.
            coordinator.setUiVisible(false)
            gates[1].first.await()
            gates[1].second.complete(Unit)
            assertFalse(coordinator.desiredConnectionCounters())
            assertEquals(1000, coordinator.desiredBatchMs())
            assertTrue("Sustained background must trigger releaseMemory sync", syncCalls.last())
        } finally {
            gates.forEach { it.second.complete(Unit) }
            scope.cancel()
        }
    }

    @Test
    fun sessionResetAllowsIdsRestartingFromOneForConnectionsAndDns() = runBlocking {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        store.setExportEnabled(true)
        val transport1 = ScriptedWatchTransport()
        val client1 = JsonRpcClient(transport = transport1, dispatcher = Dispatchers.Default)
        val transport2 = ScriptedWatchTransport()
        val client2 = JsonRpcClient(transport = transport2, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 20L,
        )
        try {
            // Session 1: conn id=1 (start=1000) and dns id=1 (time=1000).
            client1.openAndHello()
            coordinator.syncLocked(client1)
            val connSub1 = transport1.activeSubs[0]
            val dnsSub1 = transport1.activeSubs[1]
            transport1.emitEvent(connSub1, listOf(openCloseDelta(1L, 1_000L, up = 100L, down = 500L)))
            transport1.emitEvent(
                dnsSub1,
                listOf(
                    buildJsonObject {
                        put("id", 1L)
                        put("domain", "session1.test")
                        put("type", "A")
                        put("initiator", "app")
                        put("upstream", "1.1.1.1")
                        put("cached", false)
                        put("answers", JsonArray(listOf(JsonPrimitive("1.1.1.1"))))
                        put("rcode", "NOERROR")
                        put("delay", 5L)
                        put("time", 1_000L)
                    },
                ),
            )
            client1.drainInbox()
            assertEquals(1, store.closedRecords().size)
            assertEquals(1, store.queryDns().totalCount)

            // Simulate RPC session reset & core restart where IDs start from 1 again (even with same timestamp or new!).
            coordinator.resetSession()
            client1.close()
            assertFalse(store.isWatchHandoffOverlapActive())
            assertEquals(0, store.handoffDedupEntryCount())

            client2.openAndHello()
            coordinator.syncLocked(client2)
            val connSub2 = transport2.activeSubs[0]
            val dnsSub2 = transport2.activeSubs[1]
            transport2.emitEvent(connSub2, listOf(openCloseDelta(1L, 50_000L, up = 200L, down = 700L)))
            transport2.emitEvent(
                dnsSub2,
                listOf(
                    buildJsonObject {
                        put("id", 1L)
                        put("domain", "session2.test")
                        put("type", "A")
                        put("initiator", "app")
                        put("upstream", "1.1.1.1")
                        put("cached", false)
                        put("answers", JsonArray(listOf(JsonPrimitive("2.2.2.2"))))
                        put("rcode", "NOERROR")
                        put("delay", 6L)
                        put("time", 50_000L)
                    },
                ),
            )
            client2.drainInbox()

            // New id=1 connection and DNS must be fully recorded, counted, and exported.
            assertEquals(2, store.closedRecords().size)
            val hk = store.policyStatsSummary().exitPolicies.first { it.name == "HK-01" }
            assertEquals(2L, hk.hits)
            assertEquals(300L, hk.uploadBytes)
            assertEquals(1200L, hk.downloadBytes)
            assertEquals(2, store.exportClosedConnections(cursor = 0L, limit = 10).items.size)
            assertEquals(2, store.queryDns().totalCount)
            assertEquals(2L, store.policyStatsSummary().dnsTotalHits)
        } finally {
            client1.close()
            client2.close()
            scope.cancel()
        }
    }

    @Test
    fun handoffFailureAndCancellationCleanUpOverlapDedupState() = runBlocking {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val transport = ScriptedWatchTransport()
        val client = JsonRpcClient(transport = transport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val flushEntered = CompletableDeferred<Unit>()
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 200L,
            handoffDedupRetainMs = 0L,
        )
        try {
            client.openAndHello()
            coordinator.syncLocked(client)

            // 1. Exception during handoff subscribe must clean up overlap dedup state and preserve 2 active subs.
            transport.failNextConnectionWatch = true
            coordinator.setUiVisible(true)
            assertTrue(runCatching { coordinator.syncLocked(client) }.isFailure)
            assertFalse("Overlap dedup must be cleaned after subscribe failure", store.isWatchHandoffOverlapActive())
            assertEquals(0, store.handoffDedupEntryCount())
            assertEquals(2, transport.activeSubs.size)

            // 2. Coroutine cancellation mid-handoff (triggered deterministically on $/credit(0) phase signal)
            // must finish draining/cancelling old streams and clean up overlap state with zero leaked subs.
            transport.onFlushCredit = { flushEntered.complete(Unit) }
            val syncJob = launch { coordinator.syncLocked(client) }
            flushEntered.await()
            syncJob.cancel()
            syncJob.join()
            assertFalse("Overlap dedup must be cleaned after coroutine cancellation", store.isWatchHandoffOverlapActive())
            assertEquals(0, store.handoffDedupEntryCount())
            assertEquals("Only new foreground conn + dns subs must remain active", 2, transport.activeSubs.size)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun staleBackgroundDebounceCannotOverwriteForegroundStateUnderDeterministicInterleaving() = runBlocking {
        val store = ObservabilityStore(maxRequests = 20, maxDns = 20)
        // Unconfined dispatcher resumes continuations synchronously when a gate completes: zero sleep/delay!
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val syncCalls = CopyOnWriteArrayList<Boolean>()
        val gates = List(3) { CompletableDeferred<Unit>() to CompletableDeferred<Unit>() }
        val gateIdx = AtomicInteger(0)

        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = { releaseMem -> syncCalls.add(releaseMem) },
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 3_000L,
            handoffGraceMs = 10L,
            debounceDelay = {
                val (entered, release) = gates[gateIdx.getAndIncrement()]
                withContext(NonCancellable) {
                    entered.complete(Unit)
                    release.await()
                }
            },
        )
        try {
            // Interleaving 1: false (gen A enters NonCancellable gate 0) -> true -> stale gen A finishes after cancel was too late.
            coordinator.setUiVisible(true)
            assertTrue(coordinator.isUiVisibleNow())
            assertTrue(coordinator.isEffectiveForegroundNow())

            coordinator.setUiVisible(false)
            gates[0].first.await()

            coordinator.setUiVisible(true)
            gates[0].second.complete(Unit)

            assertTrue("uiVisible must stay true", coordinator.isUiVisibleNow())
            assertTrue("stale debounce task must NOT flip effectiveForeground to false", coordinator.isEffectiveForegroundNow())
            assertTrue("counters must remain enabled while visible", coordinator.desiredConnectionCounters())
            assertFalse("stale task must NOT trigger background sync", syncCalls.any { it })

            // Interleaving 2: false (gen B enters gate 1) -> true -> false (gen C enters gate 2) ->
            // stale gen B finishes while uiVisible is false again, MUST still be rejected by generation check!
            coordinator.setUiVisible(false)
            gates[1].first.await()
            coordinator.setUiVisible(true)
            coordinator.setUiVisible(false)
            gates[2].first.await()

            // Release stale gen B: uiVisible happens to be false, but generation moved to C!
            gates[1].second.complete(Unit)
            assertTrue("Stale gen B must NOT prematurely transition to background before gen C elapses", coordinator.isEffectiveForegroundNow())
            assertFalse("Stale gen B must NOT trigger background sync", syncCalls.any { it })

            // Release current gen C: NOW transitions to background cleanly.
            gates[2].second.complete(Unit)
            assertFalse(coordinator.isUiVisibleNow())
            assertFalse("Current gen C must transition effectiveForeground to false", coordinator.isEffectiveForegroundNow())
            assertFalse(coordinator.desiredConnectionCounters())
            assertTrue("Current gen C must trigger background sync", syncCalls.last())
        } finally {
            gates.forEach { it.second.complete(Unit) }
            scope.cancel()
        }
    }

    @Test
    fun f1a_oldStreamQueuedEventsNotDroppedOnCancelAndUnconfirmedMissingRecordsGap() = runBlocking {
        var nowMs = 1_700_000_000_000L
        val store = ObservabilityStore(maxRequests = 100, maxDns = 100, clockMs = { nowMs })
        store.setExportEnabled(true)
        val transport = ScriptedWatchTransport()
        val client = JsonRpcClient(transport = transport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 30L,
        )
        try {
            client.openAndHello()
            coordinator.syncLocked(client)
            val oldConnSub = transport.activeSubs[0]

            // Active #10 and #11 exist before handoff.
            transport.emitEvent(
                oldConnSub,
                listOf(
                    buildJsonObject {
                        put("opened", buildJsonArray {
                            add(buildJsonObject {
                                put("id", 10L); put("start", nowMs); put("network", "tcp")
                                put("sourceIp", "10.0.0.1"); put("sourcePort", 40010); put("destinationPort", 443)
                                put("host", "queued.test"); put("inboundType", "tun")
                                put("chains", JsonArray(listOf(JsonPrimitive("HK-01"), JsonPrimitive("PROXY"))))
                                put("rule", "MATCH"); put("upload", 0L); put("download", 0L)
                            })
                            add(buildJsonObject {
                                put("id", 11L); put("start", nowMs + 1L); put("network", "tcp")
                                put("sourceIp", "10.0.0.1"); put("sourcePort", 40011); put("destinationPort", 443)
                                put("host", "unconfirmed.test"); put("inboundType", "tun")
                                put("chains", JsonArray(listOf(JsonPrimitive("HK-01"), JsonPrimitive("PROXY"))))
                                put("rule", "MATCH"); put("upload", 0L); put("download", 0L)
                            })
                        })
                    },
                ),
            )
            client.drainInbox()

            // New snapshot has neither #10 nor #11.
            transport.connectionSnapshotProvider = { buildJsonObject { put("connections", JsonArray(emptyList())) } }

            // On $/credit(0) flush, pause the frame loop briefly via a slow previous frame or emit #10's close
            // right before $/cancel so it sits in the inbox when cancel runs!
            // Specifically: emit #10 close synchronously inside $/cancel handler (simulating an in-flight frame
            // already delivered to inbox right as cancel is issued) — wait, emit inside onFlushCredit AFTER
            // scheduling a frame, AND test missing #11 (never receives closed -> must record export gap!).
            transport.onFlushCredit = { sub ->
                if (sub == oldConnSub) {
                    // #10 closes with 777 bytes; #11 never arrives (lost in transit) -> must record gap!
                    transport.emitEvent(
                        sub,
                        listOf(
                            buildJsonObject {
                                put("counters", buildJsonArray {
                                    add(buildJsonObject { put("id", 10L); put("upload", 77L); put("download", 700L) })
                                })
                                put("ended", buildJsonArray {
                                    add(buildJsonObject { put("id", 10L); put("reason", "finished"); put("endedAt", nowMs + 250L) })
                                })
                                put("closed", buildJsonArray { add(JsonPrimitive(10L)) })
                            },
                        ),
                    )
                }
            }

            // On $/cancel, emit an in-flight batch for #12 (simulating a frame already pushed into inbox
            // right before the server observes $/cancel): must NOT be dropped before unregistration!
            transport.onCancel = { sub ->
                if (sub == oldConnSub) {
                    transport.emitEvent(sub, listOf(openCloseDelta(12L, nowMs + 20L, up = 120L, down = 1200L)))
                }
            }

            coordinator.setUiVisible(true)
            coordinator.syncLocked(client)

            // #10 must have its true 700 download bytes, #12 (arrived right as $/cancel was sent) must NOT be dropped,
            // and #11 (reconciled synthetically without closed event) MUST trigger an export gap!
            val closed10 = store.closedRecords().first { it.id == 10L }
            assertEquals(700L, closed10.download)
            assertEquals(nowMs + 250L, closed10.end?.endedAt)
            val closed12 = store.closedRecords().first { it.id == 12L }
            assertEquals(1200L, closed12.download)
            assertEquals(3, store.closedRecords().size)
            val exported = store.exportClosedConnections(cursor = 0L, limit = 20)
            assertEquals(3, exported.items.size)
            assertTrue("Unconfirmed synthetic closure during handoff must record export gap", exported.gap)
            val hk = store.policyStatsSummary().exitPolicies.first { it.name == "HK-01" }
            assertEquals(77L + 120L, hk.uploadBytes)
            assertEquals(700L + 1200L, hk.downloadBytes)
            assertEquals(2, transport.activeSubs.size)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun f1b_delayedNewBackgroundBatchAfterOldCancelIsDeduplicatedAndSurvivesRapidSwitches() = runBlocking {
        var nowMs = 1_700_000_000_000L
        val store = ObservabilityStore(maxRequests = 100, maxDns = 100, clockMs = { nowMs }, monotonicMs = { nowMs })
        store.setExportEnabled(true)
        val transport = ScriptedWatchTransport()
        val client = JsonRpcClient(transport = transport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 20L,
        )
        try {
            client.openAndHello()
            // Start in foreground.
            coordinator.setUiVisible(true)
            coordinator.syncLocked(client)
            val fgConnSub = transport.activeSubs[0]
            val fgDnsSub = transport.activeSubs[1]

            // Switch to background (new background stream batches up to 1000ms!).
            val overlapConn = openCloseDelta(42L, nowMs + 10L, up = 500L, down = 5000L)
            val overlapDns = buildJsonObject {
                put("id", 88L); put("domain", "delayed-bg.test"); put("type", "A")
                put("initiator", "app"); put("upstream", "1.1.1.1"); put("cached", false)
                put("answers", JsonArray(listOf(JsonPrimitive("1.1.1.1"))))
                put("rcode", "NOERROR"); put("delay", 8L); put("time", nowMs + 10L)
            }
            transport.onFlushCredit = { sub ->
                if (sub == fgConnSub) transport.emitEvent(sub, listOf(overlapConn))
                if (sub == fgDnsSub) transport.emitEvent(sub, listOf(overlapDns))
            }

            coordinator.setUiVisible(false)
            coordinator.syncLocked(client)
            val bgConnSub = transport.activeSubs.first { it != fgConnSub && it != fgDnsSub }
            val bgDnsSub = transport.activeSubs.last()

            // Rapid second switch (background -> foreground) before delayed batch from switch 1 arrives:
            // Switch 2's beginWatchHandoffOverlap() MUST NOT wipe Switch 1's dedup records!
            nowMs += 200L
            transport.onFlushCredit = null
            coordinator.setUiVisible(true)
            coordinator.syncLocked(client)
            val fg2ConnSub = transport.activeSubs[0]
            val fg2DnsSub = transport.activeSubs[1]

            // Now 800ms later (total 1000ms after Switch 1), delayed duplicate arrives on current stream:
            // must STILL be deduplicated!
            nowMs += 800L
            transport.emitEvent(fg2ConnSub, listOf(overlapConn))
            transport.emitEvent(fg2DnsSub, listOf(overlapDns))
            client.drainInbox()

            assertEquals("Delayed duplicate connection must not duplicate history", 1, store.closedRecords().size)
            assertEquals("Delayed duplicate connection must not duplicate export", 1, store.exportClosedConnections(0L, 20).items.size)
            val hk = store.policyStatsSummary().exitPolicies.first { it.name == "HK-01" }
            assertEquals("Delayed duplicate connection must not double-count hits", 1L, hk.hits)
            assertEquals("Delayed duplicate connection must not double-count upload bytes", 500L, hk.uploadBytes)
            assertEquals("Delayed duplicate connection must not double-count download bytes", 5000L, hk.downloadBytes)
            assertEquals("Delayed duplicate DNS must not duplicate history", 1, store.queryDns().totalCount)
            assertEquals("Delayed duplicate DNS must not double-count hits", 1L, store.policyStatsSummary().dnsTotalHits)
            assertEquals("Exactly 2 live subscriptions (conn + dns) must remain", 2, transport.activeSubs.size)
            assertFalse(bgConnSub in transport.activeSubs)
            assertFalse(bgDnsSub in transport.activeSubs)

            // Also verify direct fg -> bg delayed 1000ms batch (single switch, old stream already cancelled).
            val overlapConn2 = openCloseDelta(43L, nowMs + 10L, up = 200L, down = 1500L)
            transport.onFlushCredit = { sub ->
                if (sub == fg2ConnSub) transport.emitEvent(sub, listOf(overlapConn2))
            }
            coordinator.setUiVisible(false)
            coordinator.syncLocked(client)
            val bg2ConnSub = transport.activeSubs[0]
            nowMs += 1_000L
            transport.emitEvent(bg2ConnSub, listOf(overlapConn2))
            client.drainInbox()

            assertEquals(2, store.closedRecords().size)
            assertEquals(2, store.exportClosedConnections(0L, 20).items.size)
            val hk2 = store.policyStatsSummary().exitPolicies.first { it.name == "HK-01" }
            assertEquals(2L, hk2.hits)
            assertEquals(700L, hk2.uploadBytes)
            assertEquals(6500L, hk2.downloadBytes)
            assertEquals(2, transport.activeSubs.size)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun f1c_resyncBeforeSubscribeReturnsRetriesAndKeepsOldStreamAlive() = runBlocking {
        val store = ObservabilityStore(maxRequests = 100, maxDns = 100)
        store.setExportEnabled(true)
        var resyncNextConnSubscribeCount = 1
        val nextSub = AtomicLong(1L)
        val activeSubs = CopyOnWriteArrayList<Long>()
        val lastConnSub = AtomicLong(-1L)
        val receiverRef = java.util.concurrent.atomic.AtomicReference<ConcordFrameReceiver?>()
        val json = Json { ignoreUnknownKeys = true }

        val customTransport = object : ConcordTransport {
            override fun start(): Int = 0
            override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0
            override fun adoptFd(fd: Int): Long = 0L
            override fun openCallback(receiver: ConcordFrameReceiver): Long {
                receiverRef.set(receiver)
                return 1L
            }

            override fun send(sessionId: Long, frame: ByteArray): Int {
                val obj = json.parseToJsonElement(frame.toString(Charsets.UTF_8)).jsonObject
                val id = obj["id"]?.jsonPrimitive?.longOrNull
                val method = obj["method"]?.jsonPrimitive?.content ?: return 1
                val params = obj["params"] as? JsonObject
                when (method) {
                    "core.hello" -> emit(buildJsonObject { put("id", id!!); put("result", buildJsonObject {}) })
                    "connection.watch" -> {
                        val sub = nextSub.getAndIncrement()
                        lastConnSub.set(sub)
                        activeSubs.add(sub)
                        emit(buildJsonObject {
                            put("id", id!!)
                            put("result", buildJsonObject {
                                put("sub", sub)
                                put("snapshot", buildJsonObject { put("connections", JsonArray(emptyList())) })
                            })
                        })
                        // On foreground handoff, emit $/resync IMMEDIATELY on the frame loop before subscribe() returns!
                        if (params?.get("counters")?.jsonPrimitive?.booleanOrNull == true && resyncNextConnSubscribeCount > 0) {
                            resyncNextConnSubscribeCount--
                            activeSubs.remove(sub)
                            emit(buildJsonObject {
                                put("method", "$/resync")
                                put("params", buildJsonObject { put("sub", sub) })
                            })
                        }
                    }
                    "dns.watch" -> {
                        val sub = nextSub.getAndIncrement()
                        activeSubs.add(sub)
                        emit(buildJsonObject { put("id", id!!); put("result", buildJsonObject { put("sub", sub); put("snapshot", buildJsonObject {}) }) })
                    }
                    "$/cancel" -> {
                        params?.get("sub")?.jsonPrimitive?.longOrNull?.let { activeSubs.remove(it) }
                    }
                }
                return 1
            }

            override fun close(sessionId: Long) {
                receiverRef.getAndSet(null)?.onClosed()
            }

            fun emit(obj: JsonObject) {
                receiverRef.get()?.onFrame(obj.toString().toByteArray(Charsets.UTF_8))
            }
        }

        val client = JsonRpcClient(transport = customTransport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retryBackoffs = CopyOnWriteArrayList<Long>()
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 10L,
            maxEarlyResyncRetries = 2,
            resyncRetryBackoffMs = 25L,
            retryDelay = { ms -> retryBackoffs.add(ms) },
        )
        try {
            client.openAndHello()
            coordinator.syncLocked(client) // initial background sub #1 + dns #2
            val initialConnSub = activeSubs[0]
            assertEquals(2, activeSubs.size)

            // Part 1: Persistent early $/resync exceeding retry cap -> MUST keep old stream #1 alive,
            // record backoff retries, and allow subsequent syncLocked to retry again!
            resyncNextConnSubscribeCount = 3 // exceeds 1 + 2 retries
            coordinator.setUiVisible(true)
            assertTrue("Exhausted early resync retries should throw", runCatching { coordinator.syncLocked(client) }.isFailure)
            assertEquals(listOf(25L, 50L), retryBackoffs)
            assertTrue("Old stream must remain alive when all new attempts resynced", initialConnSub in activeSubs)
            assertEquals(2, activeSubs.size)

            // Part 2: Subsequent syncLocked retries again; 1 early $/resync followed by healthy subscribe succeeds!
            retryBackoffs.clear()
            resyncNextConnSubscribeCount = 1
            coordinator.syncLocked(client)
            client.drainInbox()

            assertEquals(listOf(25L), retryBackoffs)
            assertEquals("Must have 2 live subscriptions (retried conn + dns)", 2, activeSubs.size)
            assertFalse("Old stream should now be cancelled after healthy replacement", initialConnSub in activeSubs)
            val liveConnSub = lastConnSub.get()
            assertTrue("Latest connection.watch sub must be active", liveConnSub in activeSubs)
            customTransport.emit(buildJsonObject {
                put("method", "$/event")
                put("params", buildJsonObject {
                    put("sub", liveConnSub)
                    put("seq", 1)
                    put("data", JsonArray(listOf(openCloseDelta(99L, 1_700_000_000_000L, up = 10L, down = 200L))))
                })
            })
            client.drainInbox()
            assertEquals("Live retried stream must receive subsequent connection events", 1, store.closedRecords().size)
            assertEquals(1, store.exportClosedConnections(0L, 10).items.size)
            val hk = store.policyStatsSummary().exitPolicies.first { it.name == "HK-01" }
            assertEquals(10L, hk.uploadBytes)
            assertEquals(200L, hk.downloadBytes)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun g2a_cancelDuringPostSubscribeDrainCancelsNewStreamWithoutLeak() = runBlocking {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val enteredBlocker = java.util.concurrent.CountDownLatch(1)
        val releaseBlocker = java.util.concurrent.CountDownLatch(1)
        val nextSub = AtomicLong(1L)
        val activeSubs = CopyOnWriteArrayList<Long>()
        val receiverRef = java.util.concurrent.atomic.AtomicReference<ConcordFrameReceiver?>()
        val json = Json { ignoreUnknownKeys = true }

        val blockingTransport = object : ConcordTransport {
            override fun start(): Int = 0
            override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0
            override fun adoptFd(fd: Int): Long = 0L
            override fun openCallback(receiver: ConcordFrameReceiver): Long {
                receiverRef.set(receiver)
                return 1L
            }

            override fun send(sessionId: Long, frame: ByteArray): Int {
                val obj = json.parseToJsonElement(frame.toString(Charsets.UTF_8)).jsonObject
                val id = obj["id"]?.jsonPrimitive?.longOrNull
                val method = obj["method"]?.jsonPrimitive?.content ?: return 1
                val params = obj["params"] as? JsonObject
                when (method) {
                    "core.hello" -> emit(buildJsonObject { put("id", id!!); put("result", buildJsonObject {}) })
                    "connection.watch" -> {
                        val sub = nextSub.getAndIncrement()
                        activeSubs.add(sub)
                        emit(buildJsonObject {
                            put("id", id!!)
                            put("result", buildJsonObject {
                                put("sub", sub)
                                put("snapshot", buildJsonObject { put("connections", JsonArray(emptyList())) })
                            })
                        })
                        // Enqueue an event right after reply that pauses the frame loop so drainInbox() suspends!
                        emit(buildJsonObject {
                            put("method", "$/event")
                            put("params", buildJsonObject {
                                put("sub", sub)
                                put("seq", 1)
                                put("data", JsonArray(listOf(openCloseDelta(1L, 1000L, 1L, 2L))))
                            })
                        })
                    }
                    "$/cancel" -> {
                        params?.get("sub")?.jsonPrimitive?.longOrNull?.let { activeSubs.remove(it) }
                    }
                }
                return 1
            }

            override fun close(sessionId: Long) {
                receiverRef.getAndSet(null)?.onClosed()
            }

            fun emit(obj: JsonObject) {
                receiverRef.get()?.onFrame(obj.toString().toByteArray(Charsets.UTF_8))
            }
        }

        val client = JsonRpcClient(transport = blockingTransport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstUpdate = AtomicInteger(0)
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {
                // Pause on the event callback (2nd counts update, after snapshot) so drainInbox() suspends cleanly!
                if (firstUpdate.incrementAndGet() == 2) {
                    enteredBlocker.countDown()
                    releaseBlocker.await(3, java.util.concurrent.TimeUnit.SECONDS)
                }
            },
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 10L,
        )
        try {
            client.openAndHello()
            val job = launch(Dispatchers.Default) { coordinator.syncLocked(client) }
            assertTrue("Frame loop did not enter post-subscribe event", enteredBlocker.await(2, java.util.concurrent.TimeUnit.SECONDS))
            // Cancel syncLocked while it is suspended inside drainInbox() BEFORE committing newStream!
            job.cancel()
            job.join()
            releaseBlocker.countDown()
            client.drainInbox()

            assertEquals("Uncommitted newStream must be cancelled on cancellation (no leaked sub)", 0, activeSubs.size)
        } finally {
            releaseBlocker.countDown()
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun g2b_g2c_failedConnectionSubscribeStillSubscribesDnsSchedulesRecoveryAndRetainsDedup() = runBlocking {
        var nowMs = 1_700_000_000_000L
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50, clockMs = { nowMs }, monotonicMs = { nowMs })
        store.setExportEnabled(true)
        val transport = ScriptedWatchTransport()
        val client = JsonRpcClient(transport = transport, dispatcher = Dispatchers.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mutex = Mutex()
        val recovered = CompletableDeferred<Unit>()
        val recoveryDelays = CopyOnWriteArrayList<Long>()
        val recoveryGates = List(4) { CompletableDeferred<Unit>() to CompletableDeferred<Unit>() }
        val recoveryIdx = AtomicInteger(0)
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { liveClient, action ->
                scope.launch {
                    mutex.withLock {
                        action(liveClient)
                        if (transport.activeSubs.size == 2) recovered.complete(Unit)
                    }
                }
            },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 10L,
            recoveryBackoffInitialMs = 250L,
            recoveryBackoffMaxMs = 30_000L,
            recoveryDelay = { ms ->
                recoveryDelays.add(ms)
                val (entered, release) = recoveryGates[recoveryIdx.getAndIncrement()]
                entered.complete(Unit)
                release.await()
            },
        )
        try {
            client.openAndHello()

            // G2b Part 1: Initial connection.watch fails -> dns.watch MUST STILL subscribe!
            transport.failNextConnectionWatch = true
            val initialErr = runCatching { mutex.withLock { coordinator.syncLocked(client) } }.exceptionOrNull()
            assertTrue("Expected initial connection.watch failure", initialErr != null)
            assertEquals("dns.watch must still have subscribed despite connection.watch failure", 1, transport.activeSubs.size)

            // Wait for recovery #0 to enter its delay gate, then release -> restores connection.watch!
            recoveryGates[0].first.await()
            recoveryGates[0].second.complete(Unit)
            val gotRecovered = kotlinx.coroutines.withTimeoutOrNull(3_000L) { recovered.await(); true } ?: false
            assertTrue("Recovery job must automatically restore connection.watch", gotRecovered)
            assertEquals(listOf(250L), recoveryDelays)
            assertEquals(2, transport.activeSubs.size)

            // G2c: During handoff overlap (syncLocked is outermost), an event arrives while overlap is active,
            // then connection.watch fails -> dedup MUST still be retained (not wiped with retainMs=0),
            // AND recovery #1 is scheduled for the mismatched-params live old stream!
            val oldConnSub = transport.activeSubs.last()
            val overlapDelta = openCloseDelta(55L, nowMs + 10L, up = 50L, down = 500L)
            transport.onBeforeFailConnectionWatch = {
                transport.emitEvent(oldConnSub, listOf(overlapDelta))
            }
            transport.failNextConnectionWatch = true
            coordinator.setUiVisible(true)
            runCatching { mutex.withLock { coordinator.syncLocked(client) } }
            client.drainInbox()
            assertEquals(1, store.closedRecords().size)
            assertTrue("Failed handoff must still retain overlap dedup entry", store.handoffDedupEntryCount() >= 1)
            // Duplicate delivery right after failed handoff must be deduplicated!
            transport.emitEvent(oldConnSub, listOf(overlapDelta))
            client.drainInbox()
            assertEquals("Duplicate after failed handoff must not double-record history", 1, store.closedRecords().size)
            assertEquals("Duplicate after failed handoff must not double-export", 1, store.exportClosedConnections(0L, 10).items.size)
            assertEquals("Old conn + new fg dns remain active after failed handoff", 2, transport.activeSubs.size)

            // Verify recovery #1 entered its delay gate, and resetSession() cancels it cleanly!
            recoveryGates[1].first.await()
            coordinator.resetSession()
            recoveryGates[1].second.complete(Unit)
            assertEquals("resetSession must clear dedup state immediately", 0, store.handoffDedupEntryCount())
        } finally {
            recoveryGates.forEach { it.second.complete(Unit) }
            client.close()
            scope.cancel()
        }
    }

    private class InlineFakeTransport(
        private val onSend: (InlineFakeTransport, JsonObject) -> Unit,
    ) : ConcordTransport {
        private val parser = Json { ignoreUnknownKeys = true }
        val sentFrames = CopyOnWriteArrayList<JsonObject>()

        @Volatile
        private var receiver: ConcordFrameReceiver? = null

        override fun start(): Int = 0
        override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0
        override fun openCallback(receiver: ConcordFrameReceiver): Long {
            this.receiver = receiver
            return 1L
        }

        override fun send(session: Long, data: ByteArray): Int {
            val obj = parser.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject
            sentFrames.add(obj)
            onSend(this, obj)
            return 1
        }

        override fun close(session: Long) {
            receiver = null
        }

        override fun adoptFd(fd: Int): Long = 0L

        fun emit(jsonText: String) {
            receiver?.onFrame(jsonText.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun backgroundUsesCountersFalseAndExportsFinalTotalsOnClose(): Unit = runBlocking(Dispatchers.Default) {
        val nextSub = AtomicInteger(0)
        val connSubs = CopyOnWriteArrayList<Pair<Int, JsonObject>>()
        val transport = InlineFakeTransport { fake, req ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@InlineFakeTransport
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

        val transport = InlineFakeTransport { fake, req ->
            val method = req["method"]?.jsonPrimitive?.content ?: return@InlineFakeTransport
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

        val transport = InlineFakeTransport { fake, req ->
            val method = req["method"]?.jsonPrimitive?.content ?: return@InlineFakeTransport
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
