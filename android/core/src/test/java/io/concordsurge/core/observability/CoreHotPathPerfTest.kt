package io.concordsurge.core.observability

import io.concordsurge.shared.model.ConnectionEndInfo
import io.concordsurge.shared.model.ConnectionFailureInfo
import io.concordsurge.shared.model.RequestRecord
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CoreHotPathPerfTest {

    @Test
    fun applyConnectionDeltasBatchesUnderSingleRevisionAndSkipsNoOpDeltas() {
        val store = ObservabilityStore(maxRequests = 100, maxDns = 100)
        val c0 = store.counts()

        // Empty list & no-op deltas must not bump revisions.
        assertEquals(c0, store.applyConnectionDeltas(emptyList()))
        val noOpBatch = listOf(
            buildJsonObject {},
            buildJsonObject {
                put("counters", buildJsonArray {
                    add(buildJsonObject { put("id", 999L); put("upload", 10L); put("download", 20L) })
                })
                put("closed", buildJsonArray { add(JsonPrimitive(999L)) })
            },
        )
        assertEquals(c0, store.applyConnectionDeltas(noOpBatch))

        // Batch of 3 deltas: open #1 & #2 -> update #1 counters -> close #2.
        val batch = listOf(
            buildJsonObject {
                put("opened", buildJsonArray {
                    add(sampleOpened(1L, "one.test", "HK-01", "PROXY"))
                    add(sampleOpened(2L, "two.test", "REJECT", "Ads"))
                })
            },
            buildJsonObject {
                put("counters", buildJsonArray {
                    add(buildJsonObject { put("id", 1L); put("upload", 1024L); put("download", 8192L) })
                })
            },
            buildJsonObject {
                put("ended", buildJsonArray {
                    add(buildJsonObject { put("id", 2L); put("reason", "finished"); put("endedAt", 2_000L) })
                })
                put("closed", buildJsonArray { add(JsonPrimitive(2L)) })
            },
        )
        val c1 = store.applyConnectionDeltas(batch)
        assertEquals(1, c1.activeConnections)
        assertEquals(2, c1.recentRequests)
        // Entire batch produces a single revision increment!
        assertEquals(1L, c1.requestsRevision - c0.requestsRevision)
        assertEquals(1L, c1.statsRevision - c0.statsRevision)
        assertEquals(1024L, store.getRequestById(1L)?.upload)
        assertEquals(8192L, store.getRequestById(1L)?.download)
        assertFalse(store.getRequestById(2L)!!.active)

        // Identical counter values must not bump revisions.
        val sameCounters = listOf(
            buildJsonObject {
                put("counters", buildJsonArray {
                    add(buildJsonObject { put("id", 1L); put("upload", 1024L); put("download", 8192L) })
                })
            },
        )
        assertEquals(c1, store.applyConnectionDeltas(sameCounters))
    }

    @Test
    fun slidingMinuteCounterMatchesNaiveReferenceAcrossAllTimestampPatterns() {
        val counter = PolicyStatsTracker.SlidingMinuteCounter()
        val refCounts = IntArray(60)
        val refSecs = LongArray(60)
        fun refIncrement(sec: Long): Int {
            val slot = ((sec % 60) + 60).toInt() % 60
            if (refSecs[slot] != sec) {
                refSecs[slot] = sec
                refCounts[slot] = 1
            } else {
                refCounts[slot]++
            }
            val cutoff = sec - 59
            var total = 0
            for (i in 0 until 60) {
                if (refSecs[i] in cutoff..sec) total += refCounts[i]
            }
            return total
        }

        val rng = Random(42)
        var sec = 1_700_000_000L
        repeat(5_000) { step ->
            val targetSec = when {
                step % 500 == 0 -> {
                    sec += 75 // gap > 60s
                    sec
                }
                step % 37 == 0 -> sec - rng.nextInt(1, 5) // mild out-of-order
                step % 5 == 0 -> {
                    sec += rng.nextInt(1, 4)
                    sec
                }
                else -> sec
            }
            val expected = refIncrement(targetSec)
            val actual = counter.increment(targetSec)
            assertEquals("Mismatch at step=$step sec=$targetSec", expected, actual)
            assertEquals(expected, counter.sum(targetSec))
        }

        // Verify incrementOnly + sum
        counter.clear()
        for (s in 100L..159L) {
            counter.incrementOnly(s)
        }
        assertEquals(60, counter.sum(159L))
        assertEquals(59, counter.sum(160L))
        assertEquals(0, counter.sum(220L))
    }

    @Test
    fun requestRecordIsFailedCoversAllReasonsWithoutRegression() {
        val base = RequestRecord(id = 1L, startMs = 1L, chains = listOf("HK-01"))
        assertFalse(base.isFailed)
        assertTrue(base.copy(failure = ConnectionFailureInfo("timeout", "x")).isFailed)
        assertTrue(base.copy(end = ConnectionEndInfo("failed", 2L)).isFailed)
        assertTrue(base.copy(end = ConnectionEndInfo("reset", 2L)).isFailed)
        assertFalse(base.copy(upload = 1024L, download = 4096L, end = ConnectionEndInfo("reset", 2L)).isFailed)
        assertTrue(base.copy(end = ConnectionEndInfo("error", 2L)).isFailed)
        assertTrue(base.copy(network = "tcp", end = ConnectionEndInfo("timeout", 2L)).isFailed)
        assertFalse(base.copy(network = "udp", end = ConnectionEndInfo("timeout", 2L)).isFailed)
        assertFalse(base.copy(chains = listOf("REJECT"), failure = ConnectionFailureInfo("other")).isFailed)
        assertFalse(base.copy(end = ConnectionEndInfo("finished", 2L)).isFailed)
    }

    @Test
    fun benchmarkBatchedConnectionDeltasAndPolicyStatsHotPath() {
        val batchCount = 200
        val eventsPerBatch = 25
        val batches = List(batchCount) { b ->
            List(eventsPerBatch) { e ->
                val id = (b * eventsPerBatch + e + 1).toLong()
                buildJsonObject {
                    put("opened", buildJsonArray {
                        add(sampleOpened(id, "api-${id % 120}.example.com", if (id % 5L == 0L) "REJECT" else "HK-01", "PROXY"))
                    })
                    put("counters", buildJsonArray {
                        add(buildJsonObject { put("id", id); put("upload", 1024L); put("download", 4096L) })
                    })
                    put("ended", buildJsonArray {
                        add(buildJsonObject { put("id", id); put("reason", "finished"); put("endedAt", 1_700_000_000_000L + id) })
                    })
                    put("closed", buildJsonArray { add(JsonPrimitive(id)) })
                }
            }
        }

        // Per-event legacy loop
        val legacyStore = ObservabilityStore(maxRequests = 1_000, maxDns = 1_000)
        val legacyStart = System.nanoTime()
        for (batch in batches) {
            for (ev in batch) {
                legacyStore.applyConnectionDelta(ev)
            }
        }
        val legacyMs = (System.nanoTime() - legacyStart) / 1_000_000.0

        // Single-lock batched applyConnectionDeltas
        val batchedStore = ObservabilityStore(maxRequests = 1_000, maxDns = 1_000)
        val batchedStart = System.nanoTime()
        for (batch in batches) {
            batchedStore.applyConnectionDeltas(batch)
        }
        val batchedMs = (System.nanoTime() - batchedStart) / 1_000_000.0

        println("=== HOTPATH_PERF_BENCHMARK ===")
        println("events_total=%d legacy_per_event_ms=%.2f legacy_revs=%d".format(
            batchCount * eventsPerBatch,
            legacyMs,
            legacyStore.counts().requestsRevision,
        ))
        println("events_total=%d batched_apply_ms=%.2f batched_revs=%d".format(
            batchCount * eventsPerBatch,
            batchedMs,
            batchedStore.counts().requestsRevision,
        ))
        println("==============================")

        assertEquals(batchCount.toLong(), batchedStore.counts().requestsRevision)
        assertEquals(
            legacyStore.policyStatsSummary().totalHits,
            batchedStore.policyStatsSummary().totalHits,
        )
        assertEquals(
            legacyStore.policyStatsSummary().rejectHits,
            batchedStore.policyStatsSummary().rejectHits,
        )
    }

    private fun sampleOpened(id: Long, host: String, exit: String, group: String): JsonObject =
        buildJsonObject {
            put("id", id)
            put("start", 1_700_000_000_000L + id)
            put("network", "tcp")
            put("sourceIp", "172.19.0.1")
            put("sourcePort", (10000 + (id % 50000)).toInt())
            put("destinationPort", 443)
            put("host", host)
            put("inboundType", "tun")
            put("uid", (10000 + (id % 40)).toInt())
            put("process", "com.example.app${id % 40}")
            put("chains", JsonArray(listOf(JsonPrimitive(exit), JsonPrimitive(group))))
            put("rule", "DOMAIN-SUFFIX")
            put("rulePayload", "example.com")
            put("upload", 0L)
            put("download", 0L)
        }
}
