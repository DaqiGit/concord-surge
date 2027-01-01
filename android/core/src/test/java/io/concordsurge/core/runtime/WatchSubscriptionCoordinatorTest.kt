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
        var connectionSnapshotProvider: (Long) -> JsonObject = { buildJsonObject { put("connections", JsonArray(emptyList())) } }
        @Volatile
        var onFlushCredit: ((Long) -> Unit)? = null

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
                    if (sub != null) activeSubs.remove(sub)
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
        val store = ObservabilityStore(maxRequests = 100, maxDns = 100, clockMs = { nowMs })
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
            delay(50L)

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
            delay(60L)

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

            // Verify DNS overlap deduplication & that overlap dedup state is cleared after handoff!
            assertEquals(1, store.queryDns().totalCount)
            assertEquals(1L, store.policyStatsSummary().dnsTotalHits)
            assertFalse("Overlap dedup must be inactive after handoff", store.isWatchHandoffOverlapActive())
            assertEquals(0, store.handoffDedupEntryCount())
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun failedNewSubscriptionPreservesExistingOldSubscription() = runBlocking {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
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
            transport.emitEvent(initialConnSub, listOf(openCloseDelta(99L, 1_700_000_000_000L, up = 10L, down = 999L)))
            delay(60L)
            assertEquals(1, store.closedRecords().size)
            assertEquals(999L, store.closedRecords().first().download)
        } finally {
            client.close()
            scope.cancel()
        }
    }

    @Test
    fun rapidVisibilityToggleDebouncesBackgroundAndAppliesForegroundImmediately() = runBlocking {
        val store = ObservabilityStore(maxRequests = 20, maxDns = 20)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val syncCalls = CopyOnWriteArrayList<Boolean>() // records releaseMemory flag
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = { releaseMem -> syncCalls.add(releaseMem) },
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 150L,
            handoffGraceMs = 10L,
        )
        try {
            // 1. Foreground applies immediately.
            coordinator.setUiVisible(true)
            assertTrue(coordinator.desiredConnectionCounters())
            assertNull(coordinator.desiredBatchMs())
            assertEquals(listOf(false), syncCalls)

            // 2. Rapid screen-off -> screen-on within 150ms debounce: no background switch happens!
            coordinator.setUiVisible(false)
            delay(40L)
            assertTrue("Should still be effectively foreground during debounce", coordinator.desiredConnectionCounters())
            coordinator.setUiVisible(true)
            delay(180L)
            assertTrue("Background switch must be cancelled on quick return to foreground", coordinator.desiredConnectionCounters())
            assertFalse("releaseMemory background sync must not have fired", syncCalls.any { it })

            // 3. Sustained background past debounce fires background sync with releaseMemory=true.
            coordinator.setUiVisible(false)
            delay(220L)
            assertFalse(coordinator.desiredConnectionCounters())
            assertEquals(1000, coordinator.desiredBatchMs())
            assertTrue("Sustained background must trigger releaseMemory sync", syncCalls.last())
        } finally {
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
        val coordinator = WatchSubscriptionCoordinator(
            scope = scope,
            observability = store,
            onCountsUpdated = {},
            onScheduleSync = {},
            onResyncResubscribe = { _, _ -> },
            backgroundDebounceMs = 0L,
            handoffGraceMs = 200L,
        )
        try {
            client.openAndHello()
            coordinator.syncLocked(client)

            // 1. Exception during handoff subscribe must clean up overlap dedup state.
            transport.failNextConnectionWatch = true
            coordinator.setUiVisible(true)
            assertTrue(runCatching { coordinator.syncLocked(client) }.isFailure)
            assertFalse("Overlap dedup must be cleaned after subscribe failure", store.isWatchHandoffOverlapActive())
            assertEquals(0, store.handoffDedupEntryCount())

            // 2. Coroutine cancellation mid-handoff (during grace delay) must also clean up overlap dedup state.
            val syncJob = launch { coordinator.syncLocked(client) }
            delay(40L)
            syncJob.cancel()
            syncJob.join()
            assertFalse("Overlap dedup must be cleaned after coroutine cancellation", store.isWatchHandoffOverlapActive())
            assertEquals(0, store.handoffDedupEntryCount())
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
}
