package io.concordsurge.core.observability

import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.SharedJson
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservabilityPerfComparisonTest {

    private fun buildPopulatedStore(
        activeCount: Int = 500,
        closedCount: Int = 3_500,
        dnsCount: Int = 4_000,
    ): ObservabilityStore {
        val store = ObservabilityStore(maxRequests = activeCount + closedCount, maxDns = dnsCount)
        val policies = List(30) { i ->
            when {
                i == 0 -> "REJECT"
                i == 1 -> "DIRECT"
                else -> "HK-Node-%02d".format(i)
            }
        }
        val groups = List(10) { i -> "Group-%02d".format(i) }

        var nextId = 1L
        val baseTime = 1_700_000_000_000L

        // Populate closed requests in batches
        val batchSize = 100
        var createdClosed = 0
        while (createdClosed < closedCount) {
            val count = minOf(batchSize, closedCount - createdClosed)
            val opened = mutableListOf<JsonObject>()
            val ended = mutableListOf<JsonObject>()
            val closed = mutableListOf<JsonPrimitive>()
            for (k in 0 until count) {
                val id = nextId++
                val policy = policies[(id % policies.size).toInt()]
                val group = groups[(id % groups.size).toInt()]
                val host = "api-${id % 300}.service-${id % 25}.example.com"
                val proc = "com.example.app${id % 60}"
                val startMs = baseTime + id * 10L
                opened.add(
                    buildJsonObject {
                        put("id", id)
                        put("start", startMs)
                        put("network", "tcp")
                        put("sourceIp", "172.19.0.1")
                        put("sourcePort", (10000 + (id % 50000)).toInt())
                        put("destinationIp", "93.184.216.${id % 255}")
                        put("destinationPort", 443)
                        put("host", host)
                        put("inboundType", "tun")
                        put("uid", (10000 + (id % 60)).toInt())
                        put("process", proc)
                        put("chains", buildJsonArray {
                            add(JsonPrimitive(policy))
                            if (policy != "DIRECT") add(JsonPrimitive(group))
                        })
                        put("rule", if (policy == "REJECT") "DOMAIN-SUFFIX" else "RULE-SET")
                        put("rulePayload", if (policy == "REJECT") "ads.example.com" else "proxy-list")
                        put("upload", 1024L * (1 + (id % 50)))
                        put("download", 4096L * (1 + (id % 100)))
                        put("mitm", id % 20L == 0L)
                    },
                )
                ended.add(
                    buildJsonObject {
                        put("id", id)
                        put("reason", if (id % 37L == 0L) "failed" else "finished")
                        put("endedAt", startMs + 500L)
                        put("message", if (id % 37L == 0L) "dial timeout" else "")
                    },
                )
                closed.add(JsonPrimitive(id))
            }
            store.applyConnectionDelta(
                buildJsonObject {
                    put("opened", JsonArray(opened))
                    put("ended", JsonArray(ended))
                    put("closed", JsonArray(closed))
                },
            )
            createdClosed += count
        }

        // Populate active requests
        val activeOpened = mutableListOf<JsonObject>()
        for (k in 0 until activeCount) {
            val id = nextId++
            val policy = policies[(id % policies.size).toInt()]
            val group = groups[(id % groups.size).toInt()]
            activeOpened.add(
                buildJsonObject {
                    put("id", id)
                    put("start", baseTime + id * 10L)
                    put("network", "tcp")
                    put("sourceIp", "172.19.0.1")
                    put("sourcePort", (20000 + (id % 40000)).toInt())
                    put("destinationIp", "1.1.1.${id % 255}")
                    put("destinationPort", 443)
                    put("host", "live-${id % 100}.service.example.com")
                    put("inboundType", "tun")
                    put("uid", (10000 + (id % 60)).toInt())
                    put("process", "com.example.live${id % 30}")
                    put("chains", buildJsonArray {
                        add(JsonPrimitive(policy))
                        if (policy != "DIRECT") add(JsonPrimitive(group))
                    })
                    put("rule", "MATCH")
                    put("rulePayload", "")
                    put("upload", 2048L)
                    put("download", 8192L)
                },
            )
        }
        store.applyConnectionDelta(buildJsonObject { put("opened", JsonArray(activeOpened)) })

        // Populate DNS entries
        val dnsBatch = mutableListOf<JsonObject>()
        for (i in 1..dnsCount) {
            dnsBatch.add(
                buildJsonObject {
                    put("id", i.toLong())
                    put("domain", "domain-${i % 250}.sub-${i % 15}.example.net")
                    put("type", if (i % 3 == 0) "AAAA" else "A")
                    put("initiator", if (i % 2 == 0) "app" else "rule")
                    put("upstream", "1.1.1.1")
                    put("cached", i % 4 == 0)
                    put("answers", buildJsonArray { add(JsonPrimitive("198.51.100.${i % 255}")) })
                    put("rcode", if (i % 25 == 0) "NXDOMAIN" else "NOERROR")
                    put("error", "")
                    put("delay", (i % 40).toLong())
                    put("time", baseTime + i * 5L)
                },
            )
        }
        store.appendDnsEntries(dnsBatch)
        return store
    }

    @Test
    fun benchmarkObservabilityOperations() {
        val store = buildPopulatedStore()

        // 1. Request queries
        repeat(20) {
            store.queryRequestsFiltered(query = "", filterMode = RequestFilterMode.ALL, limit = 200)
            store.queryRequestsFiltered(query = "api-17", filterMode = RequestFilterMode.PROXY, limit = 200)
            store.queryRequestsFiltered(query = "", filterMode = RequestFilterMode.REJECT, limit = 200)
        }

        val reqAllStart = System.nanoTime()
        var reqAllTotal = 0
        repeat(200) {
            reqAllTotal += store.queryRequestsFiltered(query = "", filterMode = RequestFilterMode.ALL, limit = 200).totalCount
        }
        val reqAllMs = (System.nanoTime() - reqAllStart) / 1_000_000.0

        val reqSearchStart = System.nanoTime()
        var reqSearchTotal = 0
        repeat(200) {
            reqSearchTotal += store.queryRequestsFiltered(query = "api-17", filterMode = RequestFilterMode.PROXY, limit = 200).totalCount
        }
        val reqSearchMs = (System.nanoTime() - reqSearchStart) / 1_000_000.0

        val reqRejectStart = System.nanoTime()
        var reqRejectTotal = 0
        repeat(200) {
            reqRejectTotal += store.queryRequestsFiltered(query = "", filterMode = RequestFilterMode.REJECT, limit = 200).totalCount
        }
        val reqRejectMs = (System.nanoTime() - reqRejectStart) / 1_000_000.0

        // 2. DNS queries
        repeat(20) {
            store.queryDnsFiltered(query = "", filterMode = DnsFilterMode.ALL, limit = 200)
            store.queryDnsFiltered(query = "domain-42", filterMode = DnsFilterMode.UNCACHED, limit = 200)
        }

        val dnsSearchStart = System.nanoTime()
        var dnsSearchTotal = 0
        repeat(200) {
            dnsSearchTotal += store.queryDnsFiltered(query = "domain-42", filterMode = DnsFilterMode.UNCACHED, limit = 200).totalCount
        }
        val dnsSearchMs = (System.nanoTime() - dnsSearchStart) / 1_000_000.0

        // 3. Concurrent writer latency under 3 continuous reader threads
        val stop = AtomicBoolean(false)
        val readersReady = CountDownLatch(3)
        val readerThreads = List(3) { idx ->
            Thread {
                readersReady.countDown()
                while (!stop.get()) {
                    if (idx % 2 == 0) {
                        store.queryRequestsFiltered(query = "api-17", filterMode = RequestFilterMode.PROXY, limit = 200)
                    } else {
                        store.queryDnsFiltered(query = "domain-42", filterMode = DnsFilterMode.UNCACHED, limit = 200)
                    }
                }
            }.apply { start() }
        }
        assertTrue(readersReady.await(5, TimeUnit.SECONDS))
        Thread.sleep(20)

        val writerLatenciesUs = LongArray(200)
        val writerStart = System.nanoTime()
        for (i in 0 until 200) {
            val delta = buildJsonObject {
                put("counters", buildJsonArray {
                    add(buildJsonObject {
                        put("id", 3501L + (i % 100))
                        put("upload", 4096L + i * 512L)
                        put("download", 16384L + i * 2048L)
                    })
                })
            }
            val t0 = System.nanoTime()
            store.applyConnectionDelta(delta)
            writerLatenciesUs[i] = (System.nanoTime() - t0) / 1_000L
        }
        val writerTotalMs = (System.nanoTime() - writerStart) / 1_000_000.0
        stop.set(true)
        readerThreads.forEach { it.join(5_000L) }
        writerLatenciesUs.sort()
        val writerP50Us = writerLatenciesUs[writerLatenciesUs.size / 2]
        val writerP95Us = writerLatenciesUs[(writerLatenciesUs.size * 95) / 100]
        val writerMaxUs = writerLatenciesUs.last()

        // 4. PolicyStats full vs lightweight snapshot + JSON serialization
        repeat(10) {
            store.policyStatsSnapshot(includeDetails = true)
            store.policyStatsSummary()
        }
        val statsStart = System.nanoTime()
        var fullJsonBytes = 0
        repeat(100) {
            val snap = store.policyStatsSnapshot(includeDetails = true)
            fullJsonBytes = SharedJson.codec.encodeToString(snap).toByteArray().size
        }
        val statsFullMs = (System.nanoTime() - statsStart) / 1_000_000.0

        val statsLightStart = System.nanoTime()
        var lightJsonBytes = 0
        repeat(100) {
            val snap = store.policyStatsSummary()
            lightJsonBytes = SharedJson.codec.encodeToString(snap).toByteArray().size
        }
        val statsLightMs = (System.nanoTime() - statsLightStart) / 1_000_000.0

        // 5. Independent revision selectivity: 100 DNS-only updates vs 100 connection-only updates
        val beforeSelectivity = store.counts()
        repeat(100) { idx ->
            store.appendDnsEntries(
                listOf(
                    buildJsonObject {
                        put("id", 100_000L + idx)
                        put("domain", "sel-$idx.example.net")
                        put("type", "A")
                        put("initiator", "app")
                        put("upstream", "1.1.1.1")
                        put("cached", false)
                        put("answers", buildJsonArray { add(JsonPrimitive("1.1.1.1")) })
                        put("rcode", "NOERROR")
                        put("error", "")
                        put("delay", 5L)
                        put("time", 1_700_000_500_000L + idx)
                    },
                ),
            )
        }
        val afterDnsOnly = store.counts()
        val dnsOnlyReqRevDelta = afterDnsOnly.requestsRevision - beforeSelectivity.requestsRevision
        val dnsOnlyDnsRevDelta = afterDnsOnly.dnsRevision - beforeSelectivity.dnsRevision

        repeat(100) { idx ->
            store.applyConnectionDelta(
                buildJsonObject {
                    put("counters", buildJsonArray {
                        add(buildJsonObject {
                            put("id", 3501L + (idx % 50))
                            put("upload", 100_000L + idx * 10L)
                            put("download", 200_000L + idx * 20L)
                        })
                    })
                },
            )
        }
        val afterConnOnly = store.counts()
        val connOnlyReqRevDelta = afterConnOnly.requestsRevision - afterDnsOnly.requestsRevision
        val connOnlyDnsRevDelta = afterConnOnly.dnsRevision - afterDnsOnly.dnsRevision

        println("=== BENCHMARK_RESULT ===")
        println("reqAll_200_ms=%.2f total=%d".format(reqAllMs, reqAllTotal / 200))
        println("reqSearch_200_ms=%.2f total=%d".format(reqSearchMs, reqSearchTotal / 200))
        println("reqReject_200_ms=%.2f total=%d".format(reqRejectMs, reqRejectTotal / 200))
        println("dnsSearch_200_ms=%.2f total=%d".format(dnsSearchMs, dnsSearchTotal / 200))
        println("writerUnderLoad_200_ms=%.2f p50_us=%d p95_us=%d max_us=%d".format(writerTotalMs, writerP50Us, writerP95Us, writerMaxUs))
        println("policyStatsFull_100_ms=%.2f jsonBytes=%d".format(statsFullMs, fullJsonBytes))
        println("policyStatsLight_100_ms=%.2f jsonBytes=%d".format(statsLightMs, lightJsonBytes))
        println("selectivity_dns100_reqRevDelta=%d dnsRevDelta=%d".format(dnsOnlyReqRevDelta, dnsOnlyDnsRevDelta))
        println("selectivity_conn100_reqRevDelta=%d dnsRevDelta=%d".format(connOnlyReqRevDelta, connOnlyDnsRevDelta))
        println("========================")

        assertTrue(
            reqAllTotal > 0 && reqSearchTotal > 0 && reqRejectTotal > 0 && dnsSearchTotal > 0 &&
                fullJsonBytes > 0 && lightJsonBytes > 0 && lightJsonBytes < fullJsonBytes &&
                dnsOnlyReqRevDelta == 0L && dnsOnlyDnsRevDelta == 100L &&
                connOnlyReqRevDelta == 100L && connOnlyDnsRevDelta == 0L,
        )
    }

    @Test
    fun benchmarkBatchDeltasO1LookupsAndLazyCounters() {
        val store = buildPopulatedStore()

        // 1. O(1) getRequestById lookups across active & closed IDs.
        repeat(500) { idx -> store.getRequestById(1L + (idx % 4000)) }
        val lookupStart = System.nanoTime()
        var foundCount = 0
        repeat(10_000) { idx ->
            if (store.getRequestById(1L + (idx % 4000)) != null) foundCount++
        }
        val lookupMs = (System.nanoTime() - lookupStart) / 1_000_000.0

        // 2. Batch applyConnectionDeltas (including no-op counter ticks).
        val noOpBatch = List(20) { k ->
            buildJsonObject {
                put("counters", buildJsonArray {
                    add(buildJsonObject {
                        put("id", 3501L + k)
                        put("upload", 2048L)
                        put("download", 8192L)
                    })
                })
            }
        }
        val revBeforeNoOp = store.counts().requestsRevision
        val noOpChanged = store.applyConnectionDeltasIfChanged(noOpBatch) != null
        val revAfterNoOp = store.counts().requestsRevision

        val batchStart = System.nanoTime()
        var appliedBatches = 0
        repeat(500) { b ->
            val deltas = List(10) { k ->
                buildJsonObject {
                    put("counters", buildJsonArray {
                        add(buildJsonObject {
                            put("id", 3501L + k)
                            put("upload", 10_000L + (b + 1) * 64L)
                            put("download", 20_000L + (b + 1) * 128L)
                        })
                    })
                }
            }
            if (store.applyConnectionDeltasIfChanged(deltas) != null) appliedBatches++
        }
        val batchMs = (System.nanoTime() - batchStart) / 1_000_000.0

        // 3. Lazy SlidingMinuteCounter memory efficiency across 20 policies x 200 cold hosts.
        val coldStore = ObservabilityStore(maxRequests = 4_500, maxDns = 500)
        val coldOpened = mutableListOf<JsonObject>()
        var nextId = 1L
        val fixedStart = 1_700_000_000_000L
        for (p in 1..20) {
            val policy = "Cold-Node-%02d".format(p)
            for (h in 1..200) {
                val id = nextId++
                coldOpened.add(
                    buildJsonObject {
                        put("id", id)
                        put("start", fixedStart)
                        put("host", "cold-$p-$h.example.com")
                        put("process", "com.example.cold${h % 20}")
                        put("uid", 10000 + (h % 20))
                        put("chains", buildJsonArray {
                            add(JsonPrimitive(policy))
                            add(JsonPrimitive("Cold-Group"))
                        })
                        put("rule", "MATCH")
                    },
                )
            }
        }
        coldStore.applyConnectionDeltas(listOf(buildJsonObject { put("opened", JsonArray(coldOpened)) }))
        val (allocatedArrays, totalCounters) = coldStore.policyStatsSlidingArrayStats()
        val (internedStrings, internedChains) = ObservabilityStore.internPoolSizes()

        println("=== BENCHMARK_EXTENDED ===")
        println("getRequestById_10k_ms=%.2f found=%d".format(lookupMs, foundCount))
        println("applyConnectionDeltas_500x10_ms=%.2f applied=%d noOpChanged=%b".format(batchMs, appliedBatches, noOpChanged))
        println("lazySlidingArrays=%d/%d internedStrings=%d internedChains=%d".format(allocatedArrays, totalCounters, internedStrings, internedChains))
        println("==========================")

        assertTrue(foundCount == 10_000)
        assertTrue(!noOpChanged && revBeforeNoOp == revAfterNoOp)
        assertTrue(appliedBatches == 500)
        assertTrue("Expected zero sliding arrays for single-second cold store, got $allocatedArrays/$totalCounters", allocatedArrays == 0 && totalCounters > 4_000)
        assertTrue(internedStrings <= 512 && internedChains <= 128)
    }
}
