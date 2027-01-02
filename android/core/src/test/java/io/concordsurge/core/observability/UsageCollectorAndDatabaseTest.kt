package io.concordsurge.core.observability

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset

class UsageCollectorAndDatabaseTest {

    private val utc = ZoneOffset.UTC
    private val baseDate = LocalDate.of(2026, 6, 15)
    private val baseDayEpoch = baseDate.toEpochDay()
    private fun msAtDay(dayOffset: Long, hour: Int = 12): Long =
        baseDate.plusDays(dayOffset).atTime(hour, 0).toInstant(utc).toEpochMilli()

    @Test
    fun parsesUsageBatchFromRpcJsonWithoutFabricatingConnections() {
        val raw = Json.parseToJsonElement(
            """
            {
              "id": 42,
              "entries": [
                {
                  "slot": ${msAtDay(0)},
                  "app": "com.example.browser",
                  "domain": "openai.com",
                  "host": "api.openai.com",
                  "node": "HK-01",
                  "direct": false,
                  "up": 1000,
                  "down": 4000
                },
                {
                  "slot": ${msAtDay(0)},
                  "app": "",
                  "domain": "",
                  "host": "1.1.1.1",
                  "node": "",
                  "direct": true,
                  "up": 200,
                  "down": 300,
                  "connections": 3
                }
              ]
            }
            """.trimIndent(),
        )

        val batch = UsageBatchParser.parse(raw)
        assertEquals(42L, batch.id)
        assertEquals(2, batch.entries.size)
        assertEquals("com.example.browser", batch.entries[0].app)
        assertEquals("openai.com", batch.entries[0].domain)
        assertEquals(0L, batch.entries[0].connections)
        assertEquals(3L, batch.entries[1].connections)
        assertTrue(batch.entries[1].direct)
    }

    @Test
    fun aggregatesAcrossDaysAndRanksAppsDomainsNodes() {
        val store = InMemoryUsageStore(retentionDays = 90, zoneId = utc)
        store.recordBatch(
            listOf(
                UsageRecordRow(baseDayEpoch, "com.app.a", "openai.com", "HK-01", false, 100, 900, 0),
                UsageRecordRow(baseDayEpoch, "com.app.a", "OPENAI.COM", "HK-01", false, 50, 150, 0),
                UsageRecordRow(baseDayEpoch, "com.app.b", "cn.example.com", "DIRECT", true, 200, 300, 0),
                UsageRecordRow(baseDayEpoch - 2, "com.app.a", "github.com", "JP-01", false, 500, 1500, 0),
            ),
            nowDayEpoch = baseDayEpoch,
        )

        val todayReport = store.queryReport(days = 1, nowMs = msAtDay(0))
        assertEquals(1, todayReport.daily.size)
        assertEquals(baseDayEpoch, todayReport.daily[0].dayEpoch)
        assertEquals(1200L, todayReport.proxyBytes)
        assertEquals(500L, todayReport.directBytes)
        assertEquals(1700L, todayReport.totalBytes)
        assertEquals("com.app.a", todayReport.topApps.first().key)
        assertEquals(1200L, todayReport.topApps.first().totalBytes)

        val weekReport = store.queryReport(days = 7, nowMs = msAtDay(0))
        assertEquals(7, weekReport.daily.size)
        assertEquals(baseDayEpoch - 6, weekReport.daily.first().dayEpoch)
        assertEquals(baseDayEpoch, weekReport.daily.last().dayEpoch)
        assertEquals(3200L, weekReport.proxyBytes)
        assertEquals(500L, weekReport.directBytes)
        assertEquals(3700L, weekReport.totalBytes)
        assertEquals(listOf("com.app.a", "com.app.b"), weekReport.topApps.map { it.key })
        assertEquals(listOf("github.com", "openai.com", "cn.example.com"), weekReport.topDomains.map { it.key })
        assertEquals(listOf("JP-01", "HK-01", "DIRECT"), weekReport.topNodes.map { it.key })
    }

    @Test
    fun prunesRecordsOlderThanNinetyDaysOnWriteAndDailyFirstQuery() {
        val store = InMemoryUsageStore(retentionDays = 90, zoneId = utc)
        // Day -89 is the oldest day retained for 90-day retention; Day -90 must be evicted.
        store.recordBatch(
            listOf(
                UsageRecordRow(baseDayEpoch - 90, "com.old", "old.test", "HK-01", false, 100, 100, 0),
                UsageRecordRow(baseDayEpoch - 89, "com.boundary", "keep.test", "HK-01", false, 200, 200, 0),
                UsageRecordRow(baseDayEpoch, "com.now", "now.test", "HK-01", false, 300, 300, 0),
            ),
            nowDayEpoch = baseDayEpoch,
        )

        val remainingDays = store.snapshotRows().map { it.dayEpoch }.toSet()
        assertEquals(setOf(baseDayEpoch - 89, baseDayEpoch), remainingDays)

        // Advance time by 2 days with NO new traffic writes; querying triggers daily retention pruning.
        store.queryReport(days = 7, nowMs = msAtDay(2))
        val afterQueryPrune = store.snapshotRows().map { it.dayEpoch }.toSet()
        assertEquals(setOf(baseDayEpoch), afterQueryPrune)
    }

    @Test
    fun collectorSkipsAckWhenBatchIsEmpty() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        val acked = mutableListOf<Long>()
        val collector = UsageCollector(
            takeBatch = { UsageBatchPayload(id = 0L, entries = emptyList()) },
            ackBatch = { acked.add(it) },
            store = store,
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        val outcome = collector.collectOnce()
        assertEquals(UsageCollectOutcome.Empty, outcome)
        assertTrue(acked.isEmpty())
        assertTrue(store.snapshotRows().isEmpty())
    }

    @Test
    fun collectorDoesNotAckWhenStoreFailsAndRetriesCleanly() = runTest {
        val backing = InMemoryUsageStore(zoneId = utc)
        var shouldFailStore = true
        val flakyStore = object : UsageStore by backing {
            override fun recordBatchIfAbsent(
                coreInstanceId: String,
                batchId: Long,
                rows: List<UsageRecordRow>,
                nowDayEpoch: Long,
            ): Boolean {
                if (shouldFailStore) throw IOException("disk full")
                return backing.recordBatchIfAbsent(coreInstanceId, batchId, rows, nowDayEpoch)
            }
        }
        val acked = mutableListOf<Long>()
        val pendingBatch = UsageBatchPayload(
            id = 7L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.test", "example.com", "www.example.com", "SG-01", false, 400, 600, 0),
            ),
        )
        val collector = UsageCollector(
            takeBatch = { pendingBatch },
            ackBatch = { acked.add(it) },
            store = flakyStore,
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        val first = collector.collectOnce()
        assertTrue(first is UsageCollectOutcome.StoreFailed)
        assertTrue("usage.ack must not be called when persistence fails", acked.isEmpty())
        assertEquals(0L, backing.queryReport(1, msAtDay(0)).totalBytes)

        // Store recovers: next collectOnce persists and acks batch 7.
        shouldFailStore = false
        val second = collector.collectOnce()
        assertEquals(UsageCollectOutcome.Collected(7L, 1), second)
        assertEquals(listOf(7L), acked)
        assertEquals(1000L, backing.queryReport(1, msAtDay(0)).totalBytes)
    }

    @Test
    fun rpcReconnectRedeliveryDoesNotDoubleCountSameCoreInstanceBatch() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        var failAck = true
        val acked = mutableListOf<Long>()
        var currentBatch = UsageBatchPayload(
            id = 11L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.test", "", "api.service.io", "US-01", false, 250, 750, 0),
            ),
        )
        val collector = UsageCollector(
            takeBatch = { currentBatch },
            ackBatch = { id ->
                if (failAck) throw IOException("rpc disconnected before ack")
                acked.add(id)
            },
            store = store,
            nowMs = { msAtDay(0) },
            zoneId = { utc },
            initialCoreInstanceId = "core-instance-1",
        )

        // Attempt 1: persisted atomically with (core-instance-1, 11), then RPC disconnects before ack.
        val first = collector.collectOnce()
        assertTrue(first is UsageCollectOutcome.AckFailed)
        assertTrue(acked.isEmpty())
        assertEquals(1000L, store.queryReport(1, msAtDay(0)).totalBytes)

        // Attempt 2: RPC reconnects (same Core instance, NO onCoreInstanceStarted), Core redelivers batch 11.
        // Collector must NOT double-count, only retry ack.
        failAck = false
        val second = collector.collectOnce()
        assertEquals(UsageCollectOutcome.AckedRetry(11L), second)
        assertEquals(listOf(11L), acked)
        assertEquals(1000L, store.queryReport(1, msAtDay(0)).totalBytes)
        assertEquals("api.service.io", store.queryReport(1, msAtDay(0)).topDomains.first().key)

        // Even if a fresh collector attaches to the same Core instance & DB, dedup persists in store.
        val reattachedCollector = UsageCollector(
            takeBatch = { currentBatch },
            ackBatch = { acked.add(it) },
            store = store,
            nowMs = { msAtDay(0) },
            zoneId = { utc },
            initialCoreInstanceId = "core-instance-1",
        )
        assertEquals(UsageCollectOutcome.AckedRetry(11L), reattachedCollector.collectOnce())
        assertEquals(1000L, store.queryReport(1, msAtDay(0)).totalBytes)

        // Actual Core restart rotates instance generation -> batch id 11 from new Core is recorded.
        collector.onCoreInstanceStarted("core-instance-2")
        val afterRestart = collector.collectOnce()
        assertEquals(UsageCollectOutcome.Collected(11L, 1), afterRestart)
        assertEquals(2000L, store.queryReport(1, msAtDay(0)).totalBytes)
    }

    @Test
    fun clearAllSerializedStopsServerRecordingAndRefusesToClearWhenRpcFails() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        val takeEntered = CompletableDeferred<Unit>()
        val allowTakeFinish = CompletableDeferred<Unit>()
        var failStop = true
        var stopCalls = 0
        var firstTake = true

        val batch = UsageBatchPayload(
            id = 5L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.pre", "old.com", "old.com", "HK-01", false, 500, 500, 0),
            ),
        )

        val collector = UsageCollector(
            takeBatch = {
                if (firstTake) {
                    firstTake = false
                    takeEntered.complete(Unit)
                    allowTakeFinish.await()
                }
                batch
            },
            ackBatch = {},
            store = store,
            stopUsageRecording = {
                stopCalls++
                if (failStop) throw IOException("usage.stop RPC failed")
            },
            nowMs = { msAtDay(0) },
            zoneId = { utc },
            initialCoreInstanceId = "core-instance-clear",
        )

        val collectJob = async { collector.collectOnce() }
        takeEntered.await()

        // Invoke clearAllSerialized concurrently while RPC usage.stop fails:
        // must wait for collectOnce, fail without wiping local DB, and preserve dedup state.
        val failedClearJob = async { runCatching { collector.clearAllSerialized() } }
        allowTakeFinish.complete(Unit)

        assertEquals(UsageCollectOutcome.Collected(5L, 1), collectJob.await())
        assertTrue("clearAllSerialized must fail when usage.stop fails", failedClearJob.await().isFailure)
        assertEquals(1, stopCalls)
        assertEquals(1000L, store.queryReport(1, msAtDay(0)).totalBytes)
        assertEquals(1, store.committedBatchCount())

        // Once usage.stop succeeds, local DB and dedup table are wiped and generation rotates.
        val prevGen = collector.coreInstanceId()
        failStop = false
        collector.clearAllSerialized()
        assertEquals(2, stopCalls)
        assertEquals(0L, store.queryReport(1, msAtDay(0)).totalBytes)
        assertEquals(0, store.committedBatchCount())
        assertTrue("Core instance generation must rotate after clear", collector.coreInstanceId() != prevGen)
    }

    @Test
    fun clearAllSerializedImmediatelyRestartsRecordingAndPersistsNewPostClearTraffic() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        store.recordBatch(
            listOf(UsageRecordRow(baseDayEpoch, "com.old", "old.com", "HK-01", false, 300, 700, 0)),
            nowDayEpoch = baseDayEpoch,
        )
        val events = mutableListOf<String>()
        var postClearBatch: UsageBatchPayload = UsageBatchPayload(
            id = 99L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.new", "new.com", "new.com", "HK-01", false, 10, 20, 0),
            ),
        )
        val collector = UsageCollector(
            takeBatch = {
                events += "take"
                postClearBatch
            },
            ackBatch = { id ->
                // Confirm new post-clear traffic was persisted BEFORE usage.ack is sent.
                assertEquals(30L, store.queryReport(1, msAtDay(0)).totalBytes)
                events += "ack:$id"
            },
            store = store,
            stopUsageRecording = { events += "stop" },
            isRecordingActive = { true },
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        val result = collector.clearAllSerialized()

        assertEquals(UsageClearResult.Cleared, result)
        assertFalse(collector.isPendingRecordingRestart())
        assertEquals(listOf("stop", "take", "ack:99"), events)
        // Old 1000B traffic is gone; post-clear 30B traffic from restarted recording is preserved!
        val report = store.queryReport(1, msAtDay(0))
        assertEquals(30L, report.totalBytes)
        assertEquals(listOf("com.new"), report.topApps.map { it.key })
        assertEquals(1, store.committedBatchCount())

        // When restart usage.take returns an empty batch (id = 0), clear succeeds cleanly without ack.
        events.clear()
        postClearBatch = UsageBatchPayload(id = 0L, entries = emptyList())
        val emptyResult = collector.clearAllSerialized()
        assertEquals(UsageClearResult.Cleared, emptyResult)
        assertFalse(collector.isPendingRecordingRestart())
        assertEquals(listOf("stop", "take"), events)
        assertEquals(0L, store.queryReport(1, msAtDay(0)).totalBytes)
        assertEquals(0, store.committedBatchCount())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearAllSerializedRestartFailureArmsBackoffRetryAndReconnectRecoveryWithoutReCallingStop() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        store.recordBatch(
            listOf(UsageRecordRow(baseDayEpoch, "com.old", "old.com", "HK-01", false, 400, 600, 0)),
            nowDayEpoch = baseDayEpoch,
        )

        var stopCalls = 0
        var takeAttempt = 0
        val acked = mutableListOf<Long>()

        val collector = UsageCollector(
            takeBatch = {
                takeAttempt++
                when (takeAttempt) {
                    1 -> throw IOException("rpc dropped right after usage.stop")
                    2 -> null // RPC still reconnecting on first backoff retry
                    else -> UsageBatchPayload(
                        id = 101L,
                        entries = listOf(
                            UsageRawEntry(msAtDay(0), "com.recovered", "rec.com", "rec.com", "JP-01", false, 200, 300, 0),
                        ),
                    )
                }
            },
            ackBatch = { id -> acked += id },
            store = store,
            stopUsageRecording = { stopCalls++ },
            isRecordingActive = { true },
            retryScope = backgroundScope,
            restartRetryDelaysMs = listOf(2_000L, 5_000L, 15_000L),
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        // 1. Clear wipes old DB, initial usage.take fails -> ClearedRestartPending + armed backoff retry!
        val clearRes = collector.clearAllSerialized()
        assertTrue("Expected ClearedRestartPending, got $clearRes", clearRes is UsageClearResult.ClearedRestartPending)
        assertTrue(collector.isPendingRecordingRestart())
        assertEquals(1, stopCalls)
        assertEquals(1, takeAttempt)
        assertEquals(0L, store.queryReport(1, msAtDay(0)).totalBytes)

        // 2. First backoff (2s) sees RpcUnavailable -> stays pending.
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(2, takeAttempt)
        assertTrue(collector.isPendingRecordingRestart())
        assertEquals(1, stopCalls)

        // 3. Second backoff (5s) succeeds -> persists post-clear traffic, acks, clears pending flag, NEVER re-calls stop!
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(3, takeAttempt)
        assertFalse(collector.isPendingRecordingRestart())
        assertEquals(1, stopCalls)
        assertEquals(listOf(101L), acked)
        assertEquals(500L, store.queryReport(1, msAtDay(0)).totalBytes)

        // 4. Separate RPC-reconnect recovery path when takeBatch returns null right after clear:
        var rpcReady = false
        var reconnectStopCalls = 0
        val reconnectAcked = mutableListOf<Long>()
        val reconnectStore = InMemoryUsageStore(zoneId = utc)
        val reconnectCollector = UsageCollector(
            takeBatch = {
                if (!rpcReady) {
                    null
                } else {
                    UsageBatchPayload(
                        id = 202L,
                        entries = listOf(
                            UsageRawEntry(msAtDay(0), "com.reconn", "reconn.com", "reconn.com", "SG-01", false, 50, 150, 0),
                        ),
                    )
                }
            },
            ackBatch = { reconnectAcked += it },
            store = reconnectStore,
            stopUsageRecording = { reconnectStopCalls++ },
            isRecordingActive = { true },
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        val pendingRes = reconnectCollector.clearAllSerialized()
        assertTrue(pendingRes is UsageClearResult.ClearedRestartPending)
        assertTrue(reconnectCollector.isPendingRecordingRestart())
        assertEquals(1, reconnectStopCalls)

        // RPC reconnects -> proactive recovery immediately restarts recording without calling usage.stop again!
        rpcReady = true
        val outcome = reconnectCollector.retryPendingRecordingRestartNow()
        assertEquals(UsageCollectOutcome.Collected(202L, 1), outcome)
        assertFalse(reconnectCollector.isPendingRecordingRestart())
        assertEquals(1, reconnectStopCalls)
        assertEquals(listOf(202L), reconnectAcked)
        assertEquals(200L, reconnectStore.queryReport(1, msAtDay(0)).totalBytes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun backoffRestartJobRemainsActiveAcrossSuspendingAckWithoutSelfCancellation() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        var stopCalls = 0
        var takeAttempt = 0
        var ackStarted = false
        var ackCompleted = false
        var ackCoroutineWasActive = false
        val acked = mutableListOf<Long>()

        val collector = UsageCollector(
            takeBatch = {
                takeAttempt++
                if (takeAttempt == 1) {
                    throw IOException("initial restart take failed")
                } else {
                    UsageBatchPayload(
                        id = 303L,
                        entries = listOf(
                            UsageRawEntry(msAtDay(0), "com.suspend", "ack.test", "ack.test", "US-01", false, 250, 500, 0),
                        ),
                    )
                }
            },
            ackBatch = { id ->
                ackStarted = true
                // Real suspension points matching JsonRpcClient.call("usage.ack"):
                // would throw CancellationException if clearPendingRecordingRestart() cancelled self!
                yield()
                delay(10L)
                ackCoroutineWasActive = currentCoroutineContext().isActive
                acked += id
                ackCompleted = true
            },
            store = store,
            stopUsageRecording = { stopCalls++ },
            isRecordingActive = { true },
            retryScope = backgroundScope,
            restartRetryDelaysMs = listOf(2_000L, 5_000L, 15_000L),
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        val clearRes = collector.clearAllSerialized()
        assertTrue(clearRes is UsageClearResult.ClearedRestartPending)
        assertTrue(collector.isPendingRecordingRestart())
        assertEquals(1, stopCalls)

        // Trigger the 2s backoff compensation job and let its suspending ackBatch finish.
        advanceTimeBy(2_000L)
        runCurrent()
        assertTrue("Expected suspending ackBatch to start during backoff recovery", ackStarted)
        advanceTimeBy(20L)
        runCurrent()

        assertTrue("Compensation coroutine must remain active across suspending usage.ack", ackCoroutineWasActive)
        assertTrue("Suspending usage.ack must complete without CancellationException", ackCompleted)
        assertEquals(listOf(303L), acked)
        assertEquals(750L, store.queryReport(1, msAtDay(0)).totalBytes)
        assertFalse(collector.isPendingRecordingRestart())
        assertEquals(1, stopCalls)
    }

    @Test
    fun nativeCoreInitializedWithDisconnectedRpcRefusesFakeLocalClearEvenWhenVpnStopped() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        store.recordBatch(
            listOf(UsageRecordRow(baseDayEpoch, "com.app", "keep.com", "HK-01", false, 500, 500, 0)),
            nowDayEpoch = baseDayEpoch,
        )

        var rpcAvailable = false
        var nativeCoreInitialized = true
        var vpnOrProxyRunning = false
        var stopCalled = 0

        val collector = UsageCollector(
            takeBatch = { null },
            ackBatch = {},
            store = store,
            stopUsageRecording = {
                stopUsageRecordingForCoreBoundary(
                    rpcAvailable = rpcAvailable,
                    nativeCoreInitialized = nativeCoreInitialized,
                    vpnOrProxyRunning = vpnOrProxyRunning,
                    callUsageStop = { stopCalled++ },
                )
            },
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        // Native Core was started earlier, VPN is now stopped, and RPC is disconnected -> MUST refuse!
        val refused = runCatching { collector.clearAllSerialized() }
        assertTrue("Must refuse local clear when native Core was initialized but RPC is unavailable", refused.isFailure)
        assertEquals(0, stopCalled)
        assertEquals(1000L, store.queryReport(1, msAtDay(0)).totalBytes)

        // Once RPC reconnects (even with VPN still stopped), usage.stop is sent and local DB clears.
        rpcAvailable = true
        collector.clearAllSerialized()
        assertEquals(1, stopCalled)
        assertEquals(0L, store.queryReport(1, msAtDay(0)).totalBytes)

        // Fresh process where native Core was NEVER initialized -> pure local clear succeeds without RPC.
        store.recordBatch(
            listOf(UsageRecordRow(baseDayEpoch, "com.cold", "cold.com", "HK-01", false, 200, 200, 0)),
            nowDayEpoch = baseDayEpoch,
        )
        rpcAvailable = false
        nativeCoreInitialized = false
        vpnOrProxyRunning = false
        collector.clearAllSerialized()
        assertEquals(1, stopCalled)
        assertEquals(0L, store.queryReport(1, msAtDay(0)).totalBytes)
    }
}
