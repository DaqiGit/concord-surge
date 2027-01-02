package io.concordsurge.core.observability

import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.RequestFilterMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservabilityStoreTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun deltaAppliesOpenedCountersEndedClosedAndHandlesFailedDials() {
        val store = ObservabilityStore(maxRequests = 10, maxDns = 10)

        val snapshot = json.parseToJsonElement(
            """
            {
              "connections": [
                {
                  "id": 1,
                  "start": 1000,
                  "network": "tcp",
                  "sourceIp": "172.19.0.1",
                  "sourcePort": 50000,
                  "destinationPort": 443,
                  "host": "api.example.com",
                  "inboundType": "tun",
                  "process": "com.example.app",
                  "chains": ["HK-01", "PROXY"],
                  "rule": "DOMAIN-SUFFIX",
                  "rulePayload": "example.com",
                  "upload": 100,
                  "download": 200
                }
              ]
            }
            """.trimIndent(),
        )
        val c0 = store.applyConnectionSnapshot(snapshot)
        assertEquals(1, c0.activeConnections)
        assertEquals(1, c0.recentRequests)

        // Same delta updates counters for #1, opens+closes failed #2, and closes #1.
        val delta = json.parseToJsonElement(
            """
            {
              "opened": [
                {
                  "id": 2,
                  "start": 1050,
                  "network": "tcp",
                  "sourceIp": "172.19.0.1",
                  "sourcePort": 50001,
                  "destinationPort": 443,
                  "host": "dead.example.com",
                  "inboundType": "tun",
                  "chains": ["HK-01", "PROXY"],
                  "rule": "MATCH",
                  "rulePayload": "",
                  "upload": 0,
                  "download": 0,
                  "failure": {"kind": "timeout", "message": "dial timed out"}
                }
              ],
              "counters": [
                {"id": 1, "upload": 512, "download": 4096},
                {"id": 2, "upload": 0, "download": 0}
              ],
              "ended": [
                {"id": 1, "reason": "remote", "endedAt": 2000, "message": ""},
                {"id": 2, "reason": "failed", "endedAt": 1200, "message": "dial timed out"}
              ],
              "closed": [1, 2]
            }
            """.trimIndent(),
        ).jsonObject

        val c1 = store.applyConnectionDelta(delta)
        assertEquals(0, c1.activeConnections)
        assertEquals(2, c1.recentRequests)

        val page = store.queryRequests()
        assertEquals(2, page.items.size)
        // Newest closed first (#2 then #1)
        val failed = page.items[0]
        assertEquals(2L, failed.id)
        assertFalse(failed.active)
        assertEquals("timeout", failed.failure?.kind)
        assertEquals("failed", failed.end?.reason)

        val closedOne = page.items[1]
        assertEquals(1L, closedOne.id)
        assertFalse(closedOne.active)
        assertEquals(512L, closedOne.upload)
        assertEquals(4096L, closedOne.download)
        assertEquals("remote", closedOne.end?.reason)
        assertNotNull(closedOne.process)
    }

    @Test
    fun ringBufferEvictsOldestClosedRequestsAndPreservesActiveConnections() {
        val store = ObservabilityStore(maxRequests = 3, maxDns = 2)

        // Open #1 (stays active) and open+close #2, #3, #4, #5.
        val open1 = json.parseToJsonElement(
            """{"opened":[{"id":1,"start":1,"network":"tcp","sourceIp":"10.0.0.1","sourcePort":1,"destinationPort":443,"host":"live.test","inboundType":"tun","chains":["DIRECT"],"rule":"MATCH","upload":0,"download":0}]}""",
        ).jsonObject
        store.applyConnectionDelta(open1)

        for (id in 2L..5L) {
            val delta = json.parseToJsonElement(
                """{"opened":[{"id":$id,"start":$id,"network":"tcp","sourceIp":"10.0.0.1","sourcePort":$id,"destinationPort":443,"host":"closed-$id.test","inboundType":"tun","chains":["DIRECT"],"rule":"MATCH","upload":0,"download":0}],"ended":[{"id":$id,"reason":"finished","endedAt":${id + 10}}],"closed":[$id]}""",
            ).jsonObject
            store.applyConnectionDelta(delta)
        }

        val all = store.queryRequests()
        assertEquals(1, all.activeCount)
        assertEquals(3, all.totalCount)
        // Active #1 must still be present, plus the 2 newest closed (#5, #4), in the order they began.
        assertEquals(listOf(5L, 4L, 1L), all.items.map { it.id })
        assertTrue(all.items.last().active)

        // DNS ring buffer eviction (capacity 2)
        val dnsBatch = json.parseToJsonElement(
            """
            [
              {"id":1,"domain":"one.test","type":"A","initiator":"app","upstream":"1.1.1.1","cached":false,"answers":["1.1.1.1"],"rcode":"NOERROR","error":"","delay":12,"time":100},
              {"id":2,"domain":"two.test","type":"AAAA","initiator":"rule","upstream":"8.8.8.8","cached":true,"answers":["::1"],"rcode":"NOERROR","error":"","delay":0,"time":200},
              {"id":3,"domain":"three.test","type":"A","initiator":"direct","upstream":"223.5.5.5","cached":false,"answers":["2.2.2.2"],"rcode":"NOERROR","error":"","delay":8,"time":300}
            ]
            """.trimIndent(),
        ).jsonArray
        val counts = store.appendDnsEntries(dnsBatch)
        assertEquals(2, counts.recentDns)
        val dnsPage = store.queryDns()
        assertEquals(listOf("three.test", "two.test"), dnsPage.items.map { it.domain })

        val filtered = store.queryDns(query = "two.test")
        assertEquals(1, filtered.totalCount)
        assertTrue(filtered.items.first().cached)
    }

    @Test
    fun multiDimensionalRequestAndDnsFilteringAndIdLookupsWork() {
        val store = ObservabilityStore(maxRequests = 20, maxDns = 20)
        val delta = json.parseToJsonElement(
            """
            {
              "opened": [
                {"id": 10, "start": 100, "network": "tcp", "sourceIp": "10.0.0.1", "sourcePort": 1000, "destinationPort": 443, "host": "proxy.app", "inboundType": "tun", "chains": ["HK-01", "PROXY"], "rule": "DOMAIN", "rulePayload": "proxy.app", "upload": 10, "download": 20, "mitm": true, "dnsQueries": [101]},
                {"id": 11, "start": 110, "network": "tcp", "sourceIp": "10.0.0.1", "sourcePort": 1001, "destinationPort": 443, "host": "direct.cn", "inboundType": "tun", "chains": ["DIRECT"], "rule": "GEOIP", "rulePayload": "CN", "upload": 5, "download": 5, "mitm": false},
                {"id": 12, "start": 120, "network": "tcp", "sourceIp": "10.0.0.1", "sourcePort": 1002, "destinationPort": 443, "host": "ads.track", "inboundType": "tun", "chains": ["REJECT"], "rule": "DOMAIN", "rulePayload": "ads.track", "upload": 0, "download": 0, "mitm": false},
                {"id": 13, "start": 130, "network": "tcp", "sourceIp": "10.0.0.1", "sourcePort": 1003, "destinationPort": 443, "host": "broken.io", "inboundType": "tun", "chains": ["US-02", "PROXY"], "rule": "MATCH", "rulePayload": "", "upload": 0, "download": 0, "failure": {"kind": "refused", "message": "connection refused"}}
              ],
              "ended": [
                {"id": 12, "reason": "core", "endedAt": 125},
                {"id": 13, "reason": "failed", "endedAt": 135, "message": "connection refused"}
              ],
              "closed": [12, 13]
            }
            """.trimIndent(),
        ).jsonObject
        store.applyConnectionDelta(delta)

        assertEquals(listOf(11L, 10L), store.queryRequestsFiltered(filterMode = RequestFilterMode.ACTIVE).items.map { it.id })
        assertEquals(listOf(13L, 10L), store.queryRequestsFiltered(filterMode = RequestFilterMode.PROXY).items.map { it.id })
        assertEquals(listOf(11L), store.queryRequestsFiltered(filterMode = RequestFilterMode.DIRECT).items.map { it.id })
        assertEquals(listOf(12L), store.queryRequestsFiltered(filterMode = RequestFilterMode.REJECT).items.map { it.id })
        assertEquals(listOf(13L), store.queryRequestsFiltered(filterMode = RequestFilterMode.FAILED).items.map { it.id })
        assertEquals(listOf(10L), store.queryRequestsFiltered(filterMode = RequestFilterMode.MITM).items.map { it.id })
        assertEquals(listOf(13L), store.queryRequestsFiltered(query = "refused").items.map { it.id })
        assertEquals("broken.io", store.getRequestById(13L)?.host)

        val dnsBatch = json.parseToJsonElement(
            """
            [
              {"id": 101, "domain": "proxy.app", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["1.2.3.4"], "rcode": "NOERROR", "error": "", "delay": 25, "time": 100},
              {"id": 102, "domain": "cached.app", "type": "AAAA", "initiator": "rule", "upstream": "8.8.8.8", "cached": true, "answers": ["::1"], "rcode": "NOERROR", "error": "", "delay": 0, "time": 110},
              {"id": 103, "domain": "bad.invalid", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": [], "rcode": "NXDOMAIN", "error": "", "delay": 18, "time": 120}
            ]
            """.trimIndent(),
        ).jsonArray
        store.appendDnsEntries(dnsBatch)

        assertEquals(listOf(103L, 101L), store.queryDnsFiltered(filterMode = DnsFilterMode.UNCACHED).items.map { it.id })
        assertEquals(listOf(103L), store.queryDnsFiltered(filterMode = DnsFilterMode.FAILED).items.map { it.id })
        assertEquals(listOf(103L, 101L), store.queryDnsFiltered(filterMode = DnsFilterMode.APP).items.map { it.id })
        assertEquals(listOf(101L), store.getDnsByIds(longArrayOf(101L, 999L)).map { it.id })
    }

    @Test
    fun aSnapshotInAnyOrderIsListedNewestFirst() {
        val store = ObservabilityStore()
        val rows = listOf(7, 3, 9).joinToString(",") { """{"id":$it,"start":$it,"chains":["DIRECT"]}""" }
        store.applyConnectionSnapshot(json.parseToJsonElement("""{"connections":[$rows]}"""))
        assertEquals(listOf(9L, 7L, 3L), store.queryRequests().items.map { it.id })
    }

    @Test
    fun resubscribingMovesConnectionsThatEndedMeanwhileToHistory() {
        val store = ObservabilityStore()
        fun snapshot(vararg ids: Int) = kotlinx.serialization.json.Json.parseToJsonElement(
            ids.joinToString(",", """{"connections":[""", "]}") {
                """{"id":$it,"start":1,"metadata":{"network":"tcp","host":"h$it"},"chains":["DIRECT"]}"""
            },
        )
        store.applyConnectionSnapshot(snapshot(1, 2))
        val before = store.counts().revision
        val counts = store.applyConnectionSnapshot(snapshot(2))
        assertEquals(1, counts.activeConnections)
        assertEquals(2, counts.recentRequests)
        assertTrue(counts.revision > before)
        assertEquals(false, store.getRequestById(1)!!.active)
        assertEquals(1, store.setLimits(maxRequests = 1, maxDns = 1).recentRequests)
    }

    @Test
    fun revisionsMoveIndependentlyForRequestsDnsAndPolicyStats() {
        val store = ObservabilityStore(maxRequests = 20, maxDns = 20)
        val c0 = store.counts()
        assertEquals(0L, c0.requestsRevision)
        assertEquals(0L, c0.dnsRevision)
        assertEquals(0L, c0.statsRevision)

        val connDelta = json.parseToJsonElement(
            """{"opened":[{"id":1,"start":100,"network":"tcp","sourceIp":"10.0.0.1","sourcePort":1000,"destinationPort":443,"host":"a.test","inboundType":"tun","chains":["DIRECT"],"rule":"MATCH","upload":0,"download":0}]}""",
        ).jsonObject
        val c1 = store.applyConnectionDelta(connDelta)
        assertEquals(1L, c1.requestsRevision)
        assertEquals(0L, c1.dnsRevision)
        assertEquals(1L, c1.statsRevision)

        val dnsBatch = json.parseToJsonElement(
            """[{"id":10,"domain":"a.test","type":"A","initiator":"app","upstream":"1.1.1.1","cached":false,"answers":["1.1.1.1"],"rcode":"NOERROR","error":"","delay":5,"time":100}]""",
        ).jsonArray
        val c2 = store.appendDnsEntries(dnsBatch)
        assertEquals(1L, c2.requestsRevision)
        assertEquals(1L, c2.dnsRevision)
        assertEquals(2L, c2.statsRevision)

        // Empty DNS batch must not bump any revision.
        val c2Empty = store.appendDnsEntries(emptyList())
        assertEquals(c2, c2Empty)

        // Resetting policy stats only bumps statsRevision.
        val c3 = store.resetPolicyStats()
        assertEquals(1L, c3.requestsRevision)
        assertEquals(1L, c3.dnsRevision)
        assertEquals(3L, c3.statsRevision)

        // Clearing history bumps both request and DNS revisions.
        val c4 = store.clearHistory()
        assertEquals(2L, c4.requestsRevision)
        assertEquals(2L, c4.dnsRevision)
        assertEquals(3L, c4.statsRevision)
    }

    @Test
    fun paginationCaseInsensitiveSearchAndActiveCountSemanticsArePreserved() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        // Open 1..6; close 2 and 5 out of order; keep 1, 3, 4, 6 active.
        val delta = json.parseToJsonElement(
            """
            {
              "opened": [
                {"id": 1, "start": 10, "host": "Alpha.Example.COM", "chains": ["HK-01", "PROXY"], "rule": "DOMAIN", "process": "com.AppOne"},
                {"id": 2, "start": 20, "host": "beta.example.com", "chains": ["DIRECT"], "rule": "GEOIP"},
                {"id": 3, "start": 30, "host": "Gamma.Example.com", "chains": ["HK-01", "PROXY"], "rule": "DOMAIN"},
                {"id": 4, "start": 40, "host": "delta.other.org", "chains": ["REJECT"], "rule": "DOMAIN"},
                {"id": 5, "start": 50, "host": "epsilon.Example.com", "chains": ["HK-01", "PROXY"], "rule": "DOMAIN"},
                {"id": 6, "start": 60, "host": "zeta.example.com", "chains": ["HK-01", "PROXY"], "rule": "DOMAIN"}
              ],
              "ended": [
                {"id": 5, "reason": "finished", "endedAt": 55},
                {"id": 2, "reason": "finished", "endedAt": 65}
              ],
              "closed": [5, 2]
            }
            """.trimIndent(),
        ).jsonObject
        store.applyConnectionDelta(delta)

        // Filter PROXY + case-insensitive query "EXAMPLE.COM": matches 6, 5, 3, 1 (total 4), activeCount is still 4.
        val page1 = store.queryRequestsFiltered(
            query = "  EXAMPLE.COM ",
            filterMode = RequestFilterMode.PROXY,
            limit = 2,
            offset = 0,
        )
        assertEquals(4, page1.activeCount)
        assertEquals(4, page1.totalCount)
        assertEquals(listOf(6L, 5L), page1.items.map { it.id })

        val page2 = store.queryRequestsFiltered(
            query = "example.com",
            filterMode = RequestFilterMode.PROXY,
            limit = 2,
            offset = 2,
        )
        assertEquals(4, page2.activeCount)
        assertEquals(4, page2.totalCount)
        assertEquals(listOf(3L, 1L), page2.items.map { it.id })

        // Out-of-bounds offset clamps cleanly.
        val pageEmpty = store.queryRequestsFiltered(
            query = "example.com",
            filterMode = RequestFilterMode.PROXY,
            limit = 2,
            offset = 99,
        )
        assertEquals(4, pageEmpty.totalCount)
        assertTrue(pageEmpty.items.isEmpty())

        // DNS pagination + case-insensitive query.
        val dnsBatch = json.parseToJsonElement(
            """
            [
              {"id": 1, "domain": "One.Test", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["1.1.1.1"], "rcode": "NOERROR", "error": "", "delay": 5, "time": 100},
              {"id": 2, "domain": "Two.TEST", "type": "AAAA", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["::1"], "rcode": "NOERROR", "error": "", "delay": 6, "time": 200},
              {"id": 3, "domain": "Three.test", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["2.2.2.2"], "rcode": "NOERROR", "error": "", "delay": 7, "time": 300}
            ]
            """.trimIndent(),
        ).jsonArray
        store.appendDnsEntries(dnsBatch)

        val dnsPage = store.queryDnsFiltered(query = "TEST", filterMode = DnsFilterMode.APP, limit = 2, offset = 1)
        assertEquals(3, dnsPage.totalCount)
        assertEquals(listOf(2L, 1L), dnsPage.items.map { it.id })
    }

    @Test
    fun concurrentReadersAndWritersRemainConsistent() {
        val store = ObservabilityStore(maxRequests = 200, maxDns = 200)
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val writer = Thread {
            runCatching {
                for (i in 1..150) {
                    val delta = json.parseToJsonElement(
                        """{"opened":[{"id":$i,"start":$i,"host":"h$i.test","chains":["HK-01","PROXY"],"rule":"MATCH","upload":10,"download":20}],"closed":[${if (i > 10) i - 10 else 0}]}""",
                    ).jsonObject
                    store.applyConnectionDelta(delta)
                    val dns = json.parseToJsonElement(
                        """[{"id":$i,"domain":"d$i.test","type":"A","initiator":"app","upstream":"1.1.1.1","cached":false,"answers":["1.1.1.1"],"rcode":"NOERROR","error":"","delay":3,"time":$i}]""",
                    ).jsonArray
                    store.appendDnsEntries(dns)
                }
            }.onFailure(errors::add)
        }
        val readers = List(3) {
            Thread {
                runCatching {
                    repeat(150) {
                        val reqPage = store.queryRequestsFiltered(query = "test", limit = 50)
                        assertTrue(reqPage.items.size <= 50)
                        val dnsPage = store.queryDnsFiltered(query = "test", limit = 50)
                        assertTrue(dnsPage.items.size <= 50)
                        val summary = store.policyStatsSummary()
                        val full = store.policyStatsSnapshot(includeDetails = true)
                        assertTrue(full.totalHits >= 0L && summary.totalHits >= 0L)
                    }
                }.onFailure(errors::add)
            }
        }
        writer.start()
        readers.forEach { it.start() }
        writer.join(10_000L)
        readers.forEach { it.join(10_000L) }
        assertTrue("Unexpected concurrency errors: $errors", errors.isEmpty())
    }

    @Test
    fun batchDeltasSkipNoOpCounterTicksAndKeepIndexesInSyncWithEviction() {
        ObservabilityStore.clearInternPoolsForTest()
        val store = ObservabilityStore(maxRequests = 4, maxDns = 3)
        assertFalse(store.applyConnectionDeltas(emptyList()))
        assertEquals(0L, store.counts().requestsRevision)

        val batch1 = listOf(
            json.parseToJsonElement(
                """{"opened":[{"id":1,"start":100,"host":"a.test","process":"com.app.a","chains":["HK-01","PROXY"],"rule":"MATCH","upload":10,"download":20}]}""",
            ).jsonObject,
            json.parseToJsonElement(
                """{"opened":[{"id":2,"start":110,"host":"b.test","process":"com.app.a","chains":["HK-01","PROXY"],"rule":"MATCH","upload":5,"download":15}]}""",
            ).jsonObject,
            json.parseToJsonElement(
                """{"counters":[{"id":1,"upload":100,"download":200}]}""",
            ).jsonObject,
        )
        assertTrue(store.applyConnectionDeltas(batch1))
        val c1 = store.counts()
        assertEquals(1L, c1.requestsRevision)
        assertEquals(2, c1.activeConnections)
        assertEquals(100L, store.getRequestById(1L)?.upload)

        // Exact same counter values -> no-op, must return false and not bump requestsRevision.
        val noOpBatch = listOf(
            json.parseToJsonElement("""{"counters":[{"id":1,"upload":100,"download":200},{"id":2,"upload":5,"download":15}]}""").jsonObject,
        )
        assertFalse(store.applyConnectionDeltas(noOpBatch))
        assertEquals(1L, store.counts().requestsRevision)

        // Interning: identical low-card strings and chain lists share canonical references.
        val r1 = store.getRequestById(1L)!!
        val r2 = store.getRequestById(2L)!!
        assertTrue(r1.process === r2.process)
        assertTrue(r1.rule === r2.rule)
        assertTrue(r1.chains === r2.chains)

        // Close #1 and #2, then open+close #3..#7 so older closed entries get evicted from both ring and O(1) map.
        val closeBatch = (3L..7L).map { id ->
            json.parseToJsonElement(
                """{"opened":[{"id":$id,"start":${100 + id},"host":"h$id.test","chains":["DIRECT"],"rule":"MATCH"}],"closed":[$id]}""",
            ).jsonObject
        } + json.parseToJsonElement("""{"closed":[1,2]}""").jsonObject
        assertTrue(store.applyConnectionDeltas(closeBatch))
        assertEquals(4, store.counts().recentRequests)
        // Oldest evicted (#3, #4, #5) must no longer be found by getRequestById, while latest 4 (#6, #7, #1, #2) are found.
        assertEquals(null, store.getRequestById(3L))
        assertNotNull(store.getRequestById(1L))
        assertNotNull(store.getRequestById(2L))

        // DNS O(1) index eviction & order preservation (including duplicate requested IDs).
        val dnsBatch = json.parseToJsonElement(
            """
            [
              {"id": 1, "domain": "d1.test", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["1.1.1.1"], "rcode": "NOERROR", "error": "", "delay": 5, "time": 10},
              {"id": 2, "domain": "d2.test", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["1.1.1.2"], "rcode": "NOERROR", "error": "", "delay": 5, "time": 20},
              {"id": 3, "domain": "d3.test", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["1.1.1.3"], "rcode": "NOERROR", "error": "", "delay": 5, "time": 30},
              {"id": 4, "domain": "d4.test", "type": "A", "initiator": "app", "upstream": "1.1.1.1", "cached": false, "answers": ["1.1.1.4"], "rcode": "NOERROR", "error": "", "delay": 5, "time": 40}
            ]
            """.trimIndent(),
        ).jsonArray
        store.appendDnsEntries(dnsBatch)
        // Capacity 3 -> id 1 evicted, 2..4 kept.
        assertEquals(listOf(4L, 2L, 4L), store.getDnsByIds(longArrayOf(1L, 4L, 2L, 4L, 999L)).map { it.id })

        store.clearHistory()
        assertEquals(null, store.getRequestById(1L))
        assertTrue(store.getDnsByIds(longArrayOf(2L, 3L, 4L)).isEmpty())
    }

    @Test
    fun topKPaginationAndHorspoolSearchMatchBruteForceOnOutOfOrderDataset() {
        val store = ObservabilityStore(maxRequests = 800, maxDns = 200)
        // Insert 600 connections in shuffled order (including non-ASCII host/process) to exercise TopKById thoroughly.
        val ids = (1L..600L).toList().shuffled(java.util.Random(42))
        val opened = ids.map { id ->
            val chain = when {
                id % 7L == 0L -> """["REJECT"]"""
                id % 5L == 0L -> """["DIRECT"]"""
                else -> """["HK-01","PROXY"]"""
            }
            val host = if (id % 23L == 0L) "中文域名-$id.example.com" else "service-${id % 31}.Example.COM"
            """{"id":$id,"start":$id,"host":"$host","chains":$chain,"rule":"MATCH"}"""
        }
        store.applyConnectionDelta(json.parseToJsonElement("""{"opened":[${opened.joinToString(",")}]}""").jsonObject)
        // Close half of them in another shuffled order.
        val toClose = ids.take(300)
        store.applyConnectionDelta(json.parseToJsonElement("""{"closed":[${toClose.joinToString(",")}]}""").jsonObject)

        // Verify ALL page 1 (top 50) and page 2 (offset 50, limit 50) are strictly descending 600..551 and 550..501.
        val p1 = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL, limit = 50, offset = 0)
        assertEquals(600, p1.totalCount)
        assertEquals(300, p1.activeCount)
        assertEquals((600L downTo 551L).toList(), p1.items.map { it.id })

        val p2 = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL, limit = 50, offset = 50)
        assertEquals(600, p2.totalCount)
        assertEquals((550L downTo 501L).toList(), p2.items.map { it.id })

        // Verify ASCII Horspool search with mixed case & PROXY filter matches brute-force expected IDs.
        val expectedProxy17 = (600L downTo 1L).filter { id ->
            id % 7L != 0L && id % 5L != 0L && id % 23L != 0L && (id % 31L) == 17L
        }
        val searched = store.queryRequestsFiltered(query = "SERVICE-17", filterMode = RequestFilterMode.PROXY, limit = 10, offset = 2)
        assertEquals(expectedProxy17.size, searched.totalCount)
        assertEquals(expectedProxy17.drop(2).take(10), searched.items.map { it.id })

        // Verify non-ASCII Unicode fallback search works cleanly.
        val expectedUnicode = (600L downTo 1L).filter { it % 23L == 0L }
        val unicodePage = store.queryRequestsFiltered(query = "中文域名", limit = 10, offset = 0)
        assertEquals(expectedUnicode.size, unicodePage.totalCount)
        assertEquals(expectedUnicode.take(10), unicodePage.items.map { it.id })

        // Verify intern pools stay strictly bounded.
        val (strSize, chainSize) = ObservabilityStore.internPoolSizes()
        assertTrue("String intern pool exceeded cap: $strSize", strSize <= 512)
        assertTrue("Chain intern pool exceeded cap: $chainSize", chainSize <= 128)
    }
}
