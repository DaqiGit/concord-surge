package io.concordsurge.core.observability

import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.RequestRecord
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Repeatable JVM benchmark for Batch B (memory & performance).
 * Prints median metrics after warmup; intentionally has no wall-clock or memory threshold assertions
 * so it never flakes due to host load.
 */
class BatchBMetricsBenchmarkTest {

    private fun forceGcUsedBytes(): Long {
        val rt = Runtime.getRuntime()
        repeat(4) {
            System.gc()
            System.runFinalization()
            Thread.sleep(30L)
        }
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun median(values: LongArray): Long {
        val sorted = values.copyOf().also { it.sort() }
        return sorted[sorted.size / 2]
    }

    private fun medianDouble(values: DoubleArray): Double {
        val sorted = values.copyOf().also { it.sort() }
        return sorted[sorted.size / 2]
    }

    private fun buildFullLoadPolicyTracker(
        distinctSecondsPerTarget: Int,
        advanceIdleMs: Long = 0L,
    ): PolicyStatsTracker {
        var now = 1_700_000_000_000L
        val tracker = PolicyStatsTracker { now }
        var connId = 1L
        val policies = List(20) { i -> if (i == 0) "REJECT" else "Node-%02d".format(i) }

        for (round in 0 until distinctSecondsPerTarget) {
            now = 1_700_000_000_000L + round * 1_000L
            for ((pIdx, policy) in policies.withIndex()) {
                val group = "Group-%02d".format(pIdx % 5)
                for (h in 0 until 256) {
                    val rec = RequestRecord(
                        id = connId++,
                        startMs = now,
                        host = "host-$pIdx-$h.example.com",
                        process = "com.example.app${h % 128}",
                        uid = 10000 + (h % 128),
                        chains = listOf(policy, group),
                        upload = 128L,
                        download = 512L,
                    )
                    tracker.recordOpened(rec)
                    tracker.recordClosed(rec)
                }
            }
            for (d in 0 until 256) {
                tracker.recordDns(
                    DnsRecord(
                        id = connId++,
                        domain = "dns-$d.example.net",
                        cached = d % 3 == 0,
                        rcode = if (d % 10 == 0) "NXDOMAIN" else "NOERROR",
                        timeMs = now,
                    ),
                )
            }
        }
        if (advanceIdleMs > 0L) {
            now += advanceIdleMs
            // Trigger one lightweight event so periodic idle compaction (if present) can run.
            val ping = RequestRecord(
                id = connId++,
                startMs = now,
                host = "keepalive.example.com",
                process = "com.example.keepalive",
                uid = 10999,
                chains = listOf("DIRECT"),
            )
            tracker.recordOpened(ping)
            tracker.recordClosed(ping)
        }
        return tracker
    }

    private fun measureTrackerMemoryKiB(
        distinctSecondsPerTarget: Int,
        advanceIdleMs: Long = 0L,
        instancesPerTrial: Int = 5,
        trials: Int = 3,
    ): Double {
        // Warmup once
        val warm = buildFullLoadPolicyTracker(distinctSecondsPerTarget, advanceIdleMs)
        assertTrue(warm.snapshot(emptyList(), includeDetails = false).totalHits > 0L)

        val perInstanceKiB = DoubleArray(trials)
        for (t in 0 until trials) {
            val before = forceGcUsedBytes()
            val held = Array(instancesPerTrial) {
                buildFullLoadPolicyTracker(distinctSecondsPerTarget, advanceIdleMs)
            }
            val after = forceGcUsedBytes()
            // Keep `held` strongly reachable until after measurement.
            var checksum = 0L
            for (tr in held) {
                checksum += tr.snapshot(emptyList(), includeDetails = false).totalHits
            }
            assertTrue(checksum > 0L)
            perInstanceKiB[t] = ((after - before).coerceAtLeast(0L).toDouble() / instancesPerTrial) / 1024.0
        }
        return medianDouble(perInstanceKiB)
    }

    private fun buildPopulatedStoreForLockBench(): ObservabilityStore {
        val store = ObservabilityStore(maxRequests = 5_000, maxDns = 500)
        val policies = List(20) { i -> if (i == 0) "REJECT" else "Node-%02d".format(i) }
        var id = 1L
        val baseTime = 1_700_000_000_000L
        for ((pIdx, policy) in policies.withIndex()) {
            val group = "Group-%02d".format(pIdx % 5)
            val opened = ArrayList<JsonObject>(256)
            val ended = ArrayList<JsonObject>(256)
            val closed = ArrayList<JsonPrimitive>(256)
            for (h in 0 until 256) {
                val cid = id++
                val ts = baseTime + (h % 30) * 1_000L
                opened.add(
                    buildJsonObject {
                        put("id", cid)
                        put("start", ts)
                        put("network", "tcp")
                        put("sourceIp", "172.19.0.1")
                        put("sourcePort", 20000 + (h % 30000))
                        put("destinationPort", 443)
                        put("host", "host-$pIdx-$h.example.com")
                        put("inboundType", "tun")
                        put("uid", 10000 + (h % 128))
                        put("process", "com.example.app${h % 128}")
                        put("chains", JsonArray(listOf(JsonPrimitive(policy), JsonPrimitive(group))))
                        put("rule", "DOMAIN")
                        put("upload", 256L)
                        put("download", 1024L)
                    },
                )
                ended.add(buildJsonObject { put("id", cid); put("reason", "finished"); put("endedAt", ts + 100L) })
                closed.add(JsonPrimitive(cid))
            }
            store.applyConnectionDelta(
                buildJsonObject {
                    put("opened", JsonArray(opened))
                    put("ended", JsonArray(ended))
                    put("closed", JsonArray(closed))
                },
            )
        }
        // Add 200 active connections
        val activeOpened = List(200) { k ->
            val cid = id++
            buildJsonObject {
                put("id", cid)
                put("start", baseTime + 50_000L)
                put("network", "tcp")
                put("sourceIp", "172.19.0.1")
                put("sourcePort", 40000 + k)
                put("destinationPort", 443)
                put("host", "active-$k.example.com")
                put("inboundType", "tun")
                put("uid", 10000 + (k % 64))
                put("process", "com.example.app${k % 64}")
                put("chains", JsonArray(listOf(JsonPrimitive(policies[k % policies.size]), JsonPrimitive("Group-00"))))
                put("rule", "MATCH")
                put("upload", 1024L)
                put("download", 4096L)
            }
        }
        store.applyConnectionDelta(buildJsonObject { put("opened", JsonArray(activeOpened)) })
        return store
    }

    private fun buildPrefilledHistoryStore(historySize: Int = 5_000): ObservabilityStore {
        val store = ObservabilityStore(maxRequests = historySize, maxDns = 500)
        val baseTime = 1_700_000_000_000L
        val batchSize = 200
        var id = 1L
        while (id <= historySize) {
            val end = minOf(id + batchSize - 1, historySize.toLong())
            val opened = ArrayList<JsonObject>(batchSize)
            val ended = ArrayList<JsonObject>(batchSize)
            val closed = ArrayList<JsonPrimitive>(batchSize)
            for (cid in id..end) {
                val isDrop = cid % 5L == 0L
                val policy = if (isDrop) "REJECT-DROP" else "DIRECT"
                val host = if (isDrop) "ad-${cid % 1000}.track.test" else "normal-$cid.example.com"
                val ts = baseTime - 600_000L + cid * 10L
                opened.add(
                    buildJsonObject {
                        put("id", cid)
                        put("start", ts)
                        put("network", "tcp")
                        put("sourceIp", "172.19.0.1")
                        put("sourcePort", 10000 + (cid % 40000).toInt())
                        put("destinationPort", 443)
                        put("host", host)
                        put("inboundType", "tun")
                        put("uid", 10000 + (cid % 50).toInt())
                        put("process", "com.example.app${cid % 50}")
                        put("chains", JsonArray(listOf(JsonPrimitive(policy))))
                        put("rule", "DOMAIN")
                        put("upload", 517L)
                        put("download", 0L)
                    },
                )
                ended.add(buildJsonObject { put("id", cid); put("reason", "finished"); put("endedAt", ts + 100L) })
                closed.add(JsonPrimitive(cid))
            }
            store.applyConnectionDelta(
                buildJsonObject {
                    put("opened", JsonArray(opened))
                    put("ended", JsonArray(ended))
                    put("closed", JsonArray(closed))
                },
            )
            id = end + 1
        }
        return store
    }

    private fun prebuildRejectDropDeltas(count: Int, startId: Long = 10_000L): List<JsonObject> {
        val baseTime = 1_700_000_000_000L
        return List(count) { i ->
            val cid = startId + i
            val keyIdx = i % 200
            val ts = baseTime + (i / 50) * 1_000L
            buildJsonObject {
                put(
                    "opened",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("id", cid)
                                put("start", ts)
                                put("network", if (keyIdx % 2 == 0) "tcp" else "udp")
                                put("sourceIp", "172.19.0.1")
                                put("sourcePort", 20000 + (i % 30000))
                                put("destinationPort", if (keyIdx % 3 == 0) 80 else 443)
                                put("host", "SDKConfig-${keyIdx}.Ad.Example.COM")
                                put("inboundType", "tun")
                                put("uid", 10000 + (keyIdx % 25))
                                put("process", "Com.Example.App${keyIdx % 25}")
                                put("chains", JsonArray(listOf(JsonPrimitive("REJECT-DROP"))))
                                put("rule", "DOMAIN")
                                put("upload", 517L)
                                put("download", 0L)
                            },
                        )
                    },
                )
                put(
                    "ended",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("id", cid)
                                put("reason", "finished")
                                put("endedAt", ts + 50L)
                                put("synCount", 2)
                            },
                        )
                    },
                )
                put("closed", buildJsonArray { add(JsonPrimitive(cid)) })
            }
        }
    }

    @Test
    fun runBatchBMetrics() {
        val enabled = System.getenv("CONCORD_RUN_BENCHMARKS").equals("true", ignoreCase = true) ||
            java.lang.Boolean.getBoolean("concord.runBenchmarks")
        assumeTrue(
            "BatchBMetricsBenchmarkTest skipped by default (~12s); run with CONCORD_RUN_BENCHMARKS=true or -Dconcord.runBenchmarks=true",
            enabled,
        )

        // 1. PolicyStatsTracker memory at 20 full-load buckets (7,680 targets + 256 DNS)
        val memSingleSecKiB = measureTrackerMemoryKiB(distinctSecondsPerTarget = 1)
        val memMultiSec4KiB = measureTrackerMemoryKiB(distinctSecondsPerTarget = 4)
        val memHot20SecKiB = measureTrackerMemoryKiB(distinctSecondsPerTarget = 20)
        val memIdleAfterHotKiB = measureTrackerMemoryKiB(distinctSecondsPerTarget = 20, advanceIdleMs = 120_000L)

        // 2. Detailed policyStatsSnapshot latency & concurrent writer lock-blocking latency
        val lockStore = buildPopulatedStoreForLockBench()
        repeat(15) { lockStore.policyStatsSnapshot(includeDetails = true) }
        val snapTimesUs = LongArray(41)
        for (i in snapTimesUs.indices) {
            val t0 = System.nanoTime()
            val snap = lockStore.policyStatsSnapshot(includeDetails = true)
            snapTimesUs[i] = (System.nanoTime() - t0) / 1_000L
            assertTrue(snap.exitPolicies.size == 20)
        }
        val snapMedianUs = median(snapTimesUs)

        // Measure writer lock-wait latency while 2 reader threads continuously call detailed policyStatsSnapshot
        val stopReaders = AtomicBoolean(false)
        val readersReady = CountDownLatch(2)
        val readers = List(2) {
            Thread {
                readersReady.countDown()
                while (!stopReaders.get()) {
                    lockStore.policyStatsSnapshot(includeDetails = true)
                }
            }.apply {
                isDaemon = true
                start()
            }
        }
        assertTrue(readersReady.await(5, TimeUnit.SECONDS))
        Thread.sleep(20L)

        // Warmup writers
        val baseActiveId = lockStore.activeRecords().first().id
        repeat(20) { i ->
            lockStore.applyConnectionDelta(
                buildJsonObject {
                    put("counters", buildJsonArray {
                        add(buildJsonObject { put("id", baseActiveId); put("upload", 2000L + i); put("download", 5000L + i) })
                    })
                },
            )
        }
        val writerWaitUs = LongArray(101)
        for (i in writerWaitUs.indices) {
            val delta = buildJsonObject {
                put("counters", buildJsonArray {
                    add(buildJsonObject { put("id", baseActiveId); put("upload", 10_000L + i * 10L); put("download", 20_000L + i * 20L) })
                })
            }
            val t0 = System.nanoTime()
            lockStore.applyConnectionDelta(delta)
            writerWaitUs[i] = (System.nanoTime() - t0) / 1_000L
        }
        stopReaders.set(true)
        readers.forEach { it.join(5_000L) }
        val writerSorted = writerWaitUs.copyOf().also { it.sort() }
        val writerMedianUs = writerSorted[writerSorted.size / 2]
        val writerP95Us = writerSorted[(writerSorted.size * 95) / 100]
        val writerMaxUs = writerSorted.last()

        // 3. 10,000 REJECT-DROP closes against 5,000-entry history
        val dropDeltas = prebuildRejectDropDeltas(count = 10_000)
        // Warmup 2 runs
        repeat(2) {
            val s = buildPrefilledHistoryStore(5_000)
            for (d in dropDeltas) s.applyConnectionDelta(d)
        }
        val dropTimesMs = DoubleArray(5)
        for (run in dropTimesMs.indices) {
            val s = buildPrefilledHistoryStore(5_000)
            val t0 = System.nanoTime()
            for (d in dropDeltas) {
                s.applyConnectionDelta(d)
            }
            dropTimesMs[run] = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(s.closedRecords().size <= 5_000)
        }
        val dropMedianMs = medianDouble(dropTimesMs)

        println("=== BATCH_B_METRICS ===")
        println("B4_mem_20buckets_1sec_KiB=%.1f".format(memSingleSecKiB))
        println("B4_mem_20buckets_4sec_KiB=%.1f".format(memMultiSec4KiB))
        println("B4_mem_20buckets_20sec_KiB=%.1f".format(memHot20SecKiB))
        println("B4_mem_20buckets_idle120s_KiB=%.1f".format(memIdleAfterHotKiB))
        println("B5_detailed_snapshot_median_us=%d".format(snapMedianUs))
        println("B5_writer_blocked_by_detailed_snapshot_median_us=%d p95_us=%d max_us=%d".format(writerMedianUs, writerP95Us, writerMaxUs))
        println("B6_10k_reject_drop_5k_history_median_ms=%.2f".format(dropMedianMs))
        println("=======================")
    }
}
