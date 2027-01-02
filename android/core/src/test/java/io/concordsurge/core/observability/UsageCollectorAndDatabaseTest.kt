package io.concordsurge.core.observability

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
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
    fun parsesUsageBatchFromRpcJson() {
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
        assertEquals(1L, batch.entries[0].connections)
        assertEquals(3L, batch.entries[1].connections)
        assertTrue(batch.entries[1].direct)
    }

    @Test
    fun aggregatesAcrossDaysAndRanksAppsDomainsNodes() {
        val store = InMemoryUsageStore(retentionDays = 90, zoneId = utc)
        store.recordBatch(
            listOf(
                UsageRecordRow(baseDayEpoch, "com.app.a", "openai.com", "HK-01", false, 100, 900, 2),
                UsageRecordRow(baseDayEpoch, "com.app.a", "OPENAI.COM", "HK-01", false, 50, 150, 1),
                UsageRecordRow(baseDayEpoch, "com.app.b", "cn.example.com", "DIRECT", true, 200, 300, 4),
                UsageRecordRow(baseDayEpoch - 2, "com.app.a", "github.com", "JP-01", false, 500, 1500, 3),
            ),
            nowDayEpoch = baseDayEpoch,
        )

        val todayReport = store.queryReport(days = 1, nowMs = msAtDay(0))
        assertEquals(1, todayReport.daily.size)
        assertEquals(baseDayEpoch, todayReport.daily[0].dayEpoch)
        assertEquals(1200L, todayReport.proxyBytes)
        assertEquals(500L, todayReport.directBytes)
        assertEquals(1700L, todayReport.totalBytes)
        assertEquals(7L, todayReport.totalConnections)
        assertEquals("com.app.a", todayReport.topApps.first().key)
        assertEquals(1200L, todayReport.topApps.first().totalBytes)
        assertEquals(3L, todayReport.topApps.first().connections)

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
    fun prunesRecordsOlderThanNinetyDays() {
        val store = InMemoryUsageStore(retentionDays = 90, zoneId = utc)
        // Day -89 is the oldest day retained for 90-day retention; Day -90 must be evicted.
        store.recordBatch(
            listOf(
                UsageRecordRow(baseDayEpoch - 90, "com.old", "old.test", "HK-01", false, 100, 100, 1),
                UsageRecordRow(baseDayEpoch - 89, "com.boundary", "keep.test", "HK-01", false, 200, 200, 1),
                UsageRecordRow(baseDayEpoch, "com.now", "now.test", "HK-01", false, 300, 300, 1),
            ),
            nowDayEpoch = baseDayEpoch,
        )

        val remainingDays = store.snapshotRows().map { it.dayEpoch }.toSet()
        assertEquals(setOf(baseDayEpoch - 89, baseDayEpoch), remainingDays)

        // Advance time by 1 day -> previous boundary day (baseDayEpoch - 89) is now 90 days old and gets pruned.
        store.recordBatch(
            listOf(UsageRecordRow(baseDayEpoch + 1, "com.next", "next.test", "HK-01", false, 10, 20, 1)),
            nowDayEpoch = baseDayEpoch + 1,
        )
        val afterAdvance = store.snapshotRows().map { it.dayEpoch }.toSet()
        assertEquals(setOf(baseDayEpoch, baseDayEpoch + 1), afterAdvance)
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
            override fun recordBatch(rows: List<UsageRecordRow>, nowDayEpoch: Long) {
                if (shouldFailStore) throw IOException("disk full")
                backing.recordBatch(rows, nowDayEpoch)
            }
        }
        val acked = mutableListOf<Long>()
        val pendingBatch = UsageBatchPayload(
            id = 7L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.test", "example.com", "www.example.com", "SG-01", false, 400, 600, 2),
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
    fun collectorIsIdempotentWhenAckFailsAndSameBatchIsRedelivered() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        var failAck = true
        val acked = mutableListOf<Long>()
        var currentBatch = UsageBatchPayload(
            id = 11L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.test", "", "api.service.io", "US-01", false, 250, 750, 1),
            ),
        )
        val collector = UsageCollector(
            takeBatch = { currentBatch },
            ackBatch = { id ->
                if (failAck) throw IOException("rpc hiccup")
                acked.add(id)
            },
            store = store,
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        // Attempt 1: persisted to store, but ack fails.
        val first = collector.collectOnce()
        assertTrue(first is UsageCollectOutcome.AckFailed)
        assertTrue(acked.isEmpty())
        assertEquals(1000L, store.queryReport(1, msAtDay(0)).totalBytes)

        // Attempt 2: Core redelivers same batch id 11; collector must NOT double-count, only retry ack.
        failAck = false
        val second = collector.collectOnce()
        assertEquals(UsageCollectOutcome.AckedRetry(11L), second)
        assertEquals(listOf(11L), acked)
        assertEquals(1000L, store.queryReport(1, msAtDay(0)).totalBytes)
        // Host fallback used when domain was empty.
        assertEquals("api.service.io", store.queryReport(1, msAtDay(0)).topDomains.first().key)

        // Attempt 3: Next batch id 12 is persisted normally.
        currentBatch = UsageBatchPayload(
            id = 12L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.test", "service.io", "api.service.io", "US-01", false, 100, 400, 1),
            ),
        )
        val third = collector.flushBeforeStop()
        assertEquals(UsageCollectOutcome.Collected(12L, 1), third)
        assertEquals(listOf(11L, 12L), acked)
        assertEquals(1500L, store.queryReport(1, msAtDay(0)).totalBytes)
    }

    @Test
    fun coreSessionResetAllowsReusedBatchIdsAfterRestart() = runTest {
        val store = InMemoryUsageStore(zoneId = utc)
        var failAck = true
        val batch = UsageBatchPayload(
            id = 1L,
            entries = listOf(
                UsageRawEntry(msAtDay(0), "com.app", "a.com", "a.com", "HK-01", false, 100, 200, 1),
            ),
        )
        val collector = UsageCollector(
            takeBatch = { batch },
            ackBatch = { if (failAck) throw IOException("disconnected") },
            store = store,
            nowMs = { msAtDay(0) },
            zoneId = { utc },
        )

        assertTrue(collector.collectOnce() is UsageCollectOutcome.AckFailed)
        assertEquals(300L, store.queryReport(1, msAtDay(0)).totalBytes)

        // Simulate core restart: batch id starts from 1 again.
        collector.onCoreSessionReset()
        failAck = false
        assertEquals(UsageCollectOutcome.Collected(1L, 1), collector.collectOnce())
        assertEquals(600L, store.queryReport(1, msAtDay(0)).totalBytes)
    }
}
