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
    fun droppingConnectionsAreExcludedFromActiveAndExcludedModesCombine() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val delta = json.parseToJsonElement(
            """
            {
              "opened": [
                {"id": 1, "start": 100, "host": "proxy.test", "chains": ["HK-01", "PROXY"], "rule": "MATCH"},
                {"id": 2, "start": 200, "host": "direct.test", "chains": ["DIRECT"], "rule": "GEOIP"},
                {"id": 3, "start": 300, "host": "drop.test", "chains": ["REJECT-DROP"], "rule": "DOMAIN"}
              ]
            }
            """.trimIndent(),
        ).jsonObject
        store.applyConnectionDelta(delta)

        val allPage = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(listOf(3L, 2L, 1L), allPage.items.map { it.id })
        // Active count excludes active REJECT-DROP (id=3).
        assertEquals(2, allPage.activeCount)

        val activePage = store.queryRequestsFiltered(filterMode = RequestFilterMode.ACTIVE)
        assertEquals(listOf(2L, 1L), activePage.items.map { it.id })
        assertEquals(2, activePage.activeCount)

        // REJECT filter still includes active REJECT-DROP.
        val rejectPage = store.queryRequestsFiltered(filterMode = RequestFilterMode.REJECT)
        assertEquals(listOf(3L), rejectPage.items.map { it.id })

        // Multiple excluded modes with ALL.
        val excludeRejectAndDirect = store.queryRequestsFiltered(
            filterMode = RequestFilterMode.ALL,
            excludedModes = setOf(RequestFilterMode.REJECT, RequestFilterMode.DIRECT),
        )
        assertEquals(listOf(1L), excludeRejectAndDirect.items.map { it.id })

        // Positive ACTIVE combined with excluding DIRECT.
        val activeExcludeDirect = store.queryRequestsFiltered(
            filterMode = RequestFilterMode.ACTIVE,
            excludedModes = setOf(RequestFilterMode.DIRECT),
        )
        assertEquals(listOf(1L), activeExcludeDirect.items.map { it.id })
    }

    private fun rejectDropOpenCloseDelta(
        id: Long,
        startMs: Long,
        endedAtMs: Long = startMs + 1_000L,
        network: String = "tcp",
        host: String = "sdkconfig.ad.xiaomi.com",
        port: Int = 443,
        process: String? = "com.android.deskclock",
        uid: Int? = null,
        policy: String = "REJECT-DROP",
        upload: Long = 517L,
        download: Long = 0L,
        close: Boolean = true,
    ) = json.parseToJsonElement(
        buildString {
            append("""{"opened":[{"id":$id,"start":$startMs,"network":"$network","sourceIp":"172.19.0.1","sourcePort":${40000 + id},"destinationPort":$port,"host":"$host","inboundType":"tun",""")
            if (process != null) append(""""process":"$process",""")
            if (uid != null) append(""""uid":$uid,""")
            append(""""chains":["$policy"],"rule":"DOMAIN","rulePayload":"$host","upload":$upload,"download":$download}]""")
            if (close) {
                append(""","ended":[{"id":$id,"reason":"finished","endedAt":$endedAtMs}],"closed":[$id]""")
            }
            append("}")
        },
    ).jsonObject

    @Test
    fun rejectDropFoldsWithinFiveMinuteWindowAndKeepsLatestIdAndTime() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 10, startMs = t0, upload = 500))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 11, startMs = t0 + 60_000L, host = "SDKConfig.Ad.Xiaomi.com", upload = 517))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 12, startMs = t0 + 180_000L, upload = 520))

        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(1, page.totalCount)
        assertEquals(1, page.items.size)
        val folded = page.items.first()
        assertEquals(12L, folded.id)
        assertEquals(t0 + 180_000L, folded.beganMs)
        assertEquals(3, folded.collapsedCount)
        assertEquals(500L + 517L + 520L, folded.upload)
        assertFalse(folded.active)
        assertEquals("已拒绝", folded.statusLabel)
        assertEquals(3, store.getRequestById(12L)?.collapsedCount)

        // PolicyStatsTracker counts every raw attempt before folding.
        val stats = store.policyStatsSnapshot()
        assertEquals(3L, stats.totalHits)
        assertEquals(3L, stats.rejectHits)
        assertEquals(3L, stats.exitPolicies.first { it.name == "REJECT-DROP" }.hits)
    }

    @Test
    fun highFrequencyRejectDropDoesNotEvictNormalHistoryFromRingBuffer() {
        val store = ObservabilityStore(maxRequests = 5, maxDns = 5)
        val t0 = 1_700_000_000_000L

        // Record 3 normal DIRECT/PROXY requests first.
        for (id in 1L..3L) {
            val policy = if (id % 2L == 0L) "DIRECT" else "HK-01"
            store.applyConnectionDelta(
                rejectDropOpenCloseDelta(
                    id = id,
                    startMs = t0 + id * 1_000L,
                    host = "normal-$id.example.com",
                    process = "com.example.browser",
                    policy = policy,
                    upload = 100,
                    download = 200,
                ),
            )
        }

        // Now burst 50 REJECT-DROP hits for the same (App, host, port) within 5 minutes.
        for (i in 1..50) {
            store.applyConnectionDelta(
                rejectDropOpenCloseDelta(
                    id = 100L + i,
                    startMs = t0 + 10_000L + i * 1_000L,
                    host = "ads.xiaomi.com",
                    process = "com.android.deskclock",
                    policy = "REJECT-DROP",
                ),
            )
        }

        // Ring buffer capacity is 5; all 3 normal requests survive + 1 folded REJECT-DROP row!
        val all = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(4, all.totalCount)
        assertEquals(listOf(150L, 3L, 2L, 1L), all.items.map { it.id })
        assertEquals(50, all.items.first().collapsedCount)
        assertEquals(53L, store.policyStatsSummary().totalHits)
        assertEquals(50L, store.policyStatsSummary().rejectHits)
    }

    @Test
    fun rejectDropFoldsIndependentlyPerAppAndPerPort() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        // Clock app hits sdkconfig.ad.xiaomi.com:443 twice.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 1, startMs = t0, process = "com.android.deskclock", port = 443))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 2, startMs = t0 + 10_000L, process = "com.android.deskclock", port = 443))

        // Xiaomi Cloud Service hits the SAME domain:port three times.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 3, startMs = t0 + 15_000L, process = "com.miui.cloudservice", port = 443))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 4, startMs = t0 + 20_000L, process = "com.miui.cloudservice", port = 443))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 5, startMs = t0 + 25_000L, process = "com.miui.cloudservice", port = 443))

        // Clock app hits the SAME domain on port 80 (different port -> separate entry).
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 6, startMs = t0 + 30_000L, process = "com.android.deskclock", port = 80))

        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.REJECT)
        assertEquals(3, page.totalCount)
        assertEquals(listOf(6L, 5L, 2L), page.items.map { it.id })
        assertEquals(1, page.items[0].collapsedCount)
        assertEquals(80, page.items[0].destinationPort)
        assertEquals(3, page.items[1].collapsedCount)
        assertEquals("com.miui.cloudservice", page.items[1].process)
        assertEquals(2, page.items[2].collapsedCount)
        assertEquals("com.android.deskclock", page.items[2].process)
    }

    @Test
    fun rejectDropCreatesNewEntryAfterFiveMinuteWindowExpires() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 1, startMs = t0))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 2, startMs = t0 + 120_000L))
        // More than 5 minutes (300_001 ms) after id=2 -> starts a new row.
        val tAfterWindow = t0 + 120_000L + ObservabilityStore.REJECT_DROP_FOLD_WINDOW_MS + 1L
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 3, startMs = tAfterWindow))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 4, startMs = tAfterWindow + 30_000L))

        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(2, page.totalCount)
        assertEquals(listOf(4L, 2L), page.items.map { it.id })
        assertEquals(2, page.items[0].collapsedCount)
        assertEquals(2, page.items[1].collapsedCount)
        assertEquals(2, store.getRequestById(4L)?.collapsedCount)
        assertEquals(2, store.getRequestById(2L)?.collapsedCount)
    }

    @Test
    fun concurrentActiveDroppingAndClosedRejectDropFoldWithCorrectStatusAndActiveCount() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        // 1 normal active connection so activeCount == 1.
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(
                id = 1,
                startMs = t0,
                host = "api.github.com",
                process = "com.example.app",
                policy = "HK-01",
                close = false,
            ),
        )
        // 2 closed REJECT-DROP entries for the same group.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 2, startMs = t0 + 1_000L))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 3, startMs = t0 + 2_000L))
        // 2 concurrent active (dropping) REJECT-DROP entries for the same group.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 4, startMs = t0 + 3_000L, close = false))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 5, startMs = t0 + 4_000L, close = false))

        val whileDropping = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(1, whileDropping.activeCount)
        assertEquals(2, whileDropping.totalCount)
        val mergedDropping = whileDropping.items.first()
        assertEquals(5L, mergedDropping.id)
        assertEquals(4, mergedDropping.collapsedCount)
        assertTrue(mergedDropping.active)
        assertTrue(mergedDropping.isDropping)
        assertEquals("丢弃中", mergedDropping.statusLabel)

        // getRequestById preserves folded count and dropping status for detail screen.
        val detailWhileDropping = store.getRequestById(5L)
        assertNotNull(detailWhileDropping)
        assertEquals(4, detailWhileDropping!!.collapsedCount)
        assertTrue(detailWhileDropping.isDropping)

        // Excluding REJECT hides the folded REJECT-DROP row completely.
        val excludeReject = store.queryRequestsFiltered(
            filterMode = RequestFilterMode.ALL,
            excludedModes = setOf(RequestFilterMode.REJECT),
        )
        assertEquals(1, excludeReject.totalCount)
        assertEquals(listOf(1L), excludeReject.items.map { it.id })

        // Close both active REJECT-DROP entries via snapshot resync (exercises snapshot close path too).
        val snapshotWithoutDrops = json.parseToJsonElement(
            """{"connections":[{"id":1,"start":$t0,"network":"tcp","sourceIp":"172.19.0.1","sourcePort":40001,"destinationPort":443,"host":"api.github.com","inboundType":"tun","process":"com.example.app","chains":["HK-01"],"rule":"DOMAIN"}]}""",
        )
        store.applyConnectionSnapshot(snapshotWithoutDrops)

        val afterClosed = store.queryRequestsFiltered(filterMode = RequestFilterMode.REJECT)
        assertEquals(1, afterClosed.activeCount)
        assertEquals(1, afterClosed.totalCount)
        val mergedClosed = afterClosed.items.first()
        assertEquals(5L, mergedClosed.id)
        assertEquals(4, mergedClosed.collapsedCount)
        assertFalse(mergedClosed.active)
        assertFalse(mergedClosed.isDropping)
        assertEquals("已拒绝", mergedClosed.statusLabel)
        assertEquals(4, store.getRequestById(5L)?.collapsedCount)
        assertEquals(4L, store.policyStatsSummary().rejectHits)
    }

    @Test
    fun nonRejectDropPoliciesAreNeverFolded() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        // Same app, host, port within 5 minutes across DIRECT, PROXY, and ordinary REJECT.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 1, startMs = t0, host = "a.test", policy = "DIRECT"))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 2, startMs = t0 + 1_000L, host = "a.test", policy = "DIRECT"))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 3, startMs = t0 + 2_000L, host = "b.test", policy = "HK-01"))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 4, startMs = t0 + 3_000L, host = "b.test", policy = "HK-01"))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 5, startMs = t0 + 4_000L, host = "c.test", policy = "REJECT"))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 6, startMs = t0 + 5_000L, host = "c.test", policy = "REJECT"))

        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(6, page.totalCount)
        assertTrue(page.items.all { it.collapsedCount == 1 })
    }

    @Test
    fun continuousRejectDropRetriesDoNotSlideBucketPastFiveMinutes() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        // Continuous retries every 60s across 6 minutes:
        // #1..#6 are at t0 + 0s, 60s, 120s, 180s, 240s, 300s (total span 300s <= 5m -> bucket 1).
        for (i in 0 until 6) {
            store.applyConnectionDelta(
                rejectDropOpenCloseDelta(
                    id = (i + 1).toLong(),
                    startMs = t0 + i * 60_000L,
                ),
            )
        }

        // #7 arrives at t0 + 360s (6m after #1, even though only 60s after #6).
        // First keep #7 active (isDropping) to verify queryRequestsFiltered & getRequestById
        // do not merge it back into bucket 1.
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(
                id = 7L,
                startMs = t0 + 360_000L,
                close = false,
            ),
        )
        val whileSeventhActive = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(2, whileSeventhActive.totalCount)
        assertEquals(listOf(7L, 6L), whileSeventhActive.items.map { it.id })
        assertEquals(1, whileSeventhActive.items[0].collapsedCount)
        assertTrue(whileSeventhActive.items[0].isDropping)
        assertEquals(6, whileSeventhActive.items[1].collapsedCount)
        assertEquals(t0, whileSeventhActive.items[1].collapsedSinceMs)
        assertEquals(1, store.getRequestById(7L)?.collapsedCount)
        assertEquals(6, store.getRequestById(6L)?.collapsedCount)

        // Close #7 and add #8 at t0 + 420s -> #8 folds into #7's new bucket, not bucket 1.
        val closeSeventh = json.parseToJsonElement(
            """{"ended":[{"id":7,"reason":"finished","endedAt":${t0 + 361_000L}}],"closed":[7]}""",
        ).jsonObject
        store.applyConnectionDelta(closeSeventh)
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(
                id = 8L,
                startMs = t0 + 420_000L,
            ),
        )

        val afterEighth = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(2, afterEighth.totalCount)
        assertEquals(listOf(8L, 6L), afterEighth.items.map { it.id })
        assertEquals(2, afterEighth.items[0].collapsedCount)
        assertEquals(t0 + 360_000L, afterEighth.items[0].collapsedSinceMs)
        assertEquals(6, afterEighth.items[1].collapsedCount)
        assertEquals(t0, afterEighth.items[1].collapsedSinceMs)
        assertEquals(8L, store.policyStatsSummary().rejectHits)
    }

    @Test
    fun unknownProcessRejectDropFallsBackToUidInFoldKey() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        // Native/system process uid=1000 without package name hits twice (null and blank process).
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(id = 1, startMs = t0, process = null, uid = 1000),
        )
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(id = 2, startMs = t0 + 10_000L, process = "   ", uid = 1000),
        )
        // Different native process uid=10200 without package name hits the same host:port.
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(id = 3, startMs = t0 + 15_000L, process = null, uid = 10200),
        )
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(id = 4, startMs = t0 + 20_000L, process = "", uid = 10200),
        )
        // Process with neither package name nor uid stays separate from uid-tagged buckets.
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(id = 5, startMs = t0 + 25_000L, process = null, uid = null),
        )

        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.REJECT)
        assertEquals(3, page.totalCount)
        assertEquals(listOf(5L, 4L, 2L), page.items.map { it.id })
        assertEquals(1, page.items[0].collapsedCount)
        assertEquals(2, page.items[1].collapsedCount)
        assertEquals(10200, page.items[1].uid)
        assertEquals(2, page.items[2].collapsedCount)
        assertEquals(1000, page.items[2].uid)
    }

    @Test
    fun mergedOldIdResolvesToCurrentRepresentativeAndCleansUpOnEvictionAndClear() {
        val store = ObservabilityStore(maxRequests = 3, maxDns = 5)
        val t0 = 1_700_000_000_000L

        // #5 closes; user opens detail screen holding requestId = 5.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 5, startMs = t0))
        assertEquals(5L, store.getRequestById(5L)?.id)

        // #6 opens (same group, within 5m): detail for id=5 reflects active dropping state.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 6, startMs = t0 + 5_000L, close = false))
        val whileSixActive = store.getRequestById(5L)
        assertNotNull(whileSixActive)
        assertEquals(6L, whileSixActive!!.id)
        assertTrue(whileSixActive.active)
        assertTrue(whileSixActive.isDropping)
        assertEquals(2, whileSixActive.collapsedCount)

        // #6 closes and merges with #5 -> closedHistory only contains id=6.
        store.applyConnectionDelta(
            json.parseToJsonElement(
                """{"ended":[{"id":6,"reason":"finished","endedAt":${t0 + 6_000L}}],"closed":[6]}""",
            ).jsonObject,
        )
        val afterSixClosed = store.getRequestById(5L)
        assertNotNull(afterSixClosed)
        assertEquals(6L, afterSixClosed!!.id)
        assertFalse(afterSixClosed.active)
        assertEquals(2, afterSixClosed.collapsedCount)
        assertEquals(1, store.mergedAliasCount())

        // Transitive merge with #7: old id=5 and id=6 both resolve to id=7.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 7, startMs = t0 + 10_000L))
        assertEquals(7L, store.getRequestById(5L)?.id)
        assertEquals(3, store.getRequestById(5L)?.collapsedCount)
        assertEquals(7L, store.getRequestById(6L)?.id)
        assertEquals(2, store.mergedAliasCount())

        // Evict the bucket by pushing 3 normal closed records (maxRequests = 3).
        for (id in 10L..12L) {
            store.applyConnectionDelta(
                rejectDropOpenCloseDelta(
                    id = id,
                    startMs = t0 + id * 1_000L,
                    host = "normal-$id.example.com",
                    policy = "DIRECT",
                ),
            )
        }
        assertEquals(0, store.mergedAliasCount())
        assertEquals(null, store.getRequestById(5L))
        assertEquals(null, store.getRequestById(6L))

        // Verify clearHistory() also clears merged alias maps.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 20, startMs = t0 + 30_000L))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 21, startMs = t0 + 31_000L))
        assertEquals(1, store.mergedAliasCount())
        store.clearHistory()
        assertEquals(0, store.mergedAliasCount())
        assertEquals(null, store.getRequestById(20L))
    }

    @Test
    fun mergedRejectDropPrefersActiveMemberAsRepresentativeOverNewerClosedPeer() {
        val store = ObservabilityStore(maxRequests = 20, maxDns = 20)
        val t0 = 1_700_000_000_000L

        // #10 stays active (dropping), while newer #11 opens and closes quickly.
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 10, startMs = t0 + 1_000L, close = false))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 11, startMs = t0 + 2_000L, close = true))

        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.REJECT)
        assertEquals(1, page.totalCount)
        val merged = page.items.first()
        assertEquals(10L, merged.id)
        assertEquals(t0 + 1_000L, merged.beganMs)
        assertTrue(merged.active)
        assertTrue(merged.isDropping)
        assertEquals(null, merged.end)
        assertEquals(2, merged.collapsedCount)

        // Both ids resolve to the active representative while #10 is dropping.
        assertEquals(10L, store.getRequestById(10L)?.id)
        assertEquals(10L, store.getRequestById(11L)?.id)

        // Once #10 closes, it merges into #11 (max id) and id=10 aliases to #11.
        store.applyConnectionDelta(
            json.parseToJsonElement(
                """{"ended":[{"id":10,"reason":"finished","endedAt":${t0 + 5_000L}}],"closed":[10]}""",
            ).jsonObject,
        )
        val closed = store.getRequestById(10L)
        assertNotNull(closed)
        assertEquals(11L, closed!!.id)
        assertFalse(closed.active)
        assertEquals(2, closed.collapsedCount)
    }

    @Test
    fun concurrentActiveRejectDropBurstDoesNotEvictNormalClosedHistory() {
        val store = ObservabilityStore(maxRequests = 5, maxDns = 5)
        val t0 = 1_700_000_000_000L

        // Populate 3 normal closed requests.
        for (id in 1L..3L) {
            store.applyConnectionDelta(
                rejectDropOpenCloseDelta(
                    id = id,
                    startMs = t0 + id * 1_000L,
                    host = "normal-$id.example.com",
                    process = "com.example.browser",
                    policy = if (id == 2L) "DIRECT" else "HK-01",
                ),
            )
        }

        // Open 20 concurrent active REJECT-DROP connections for the same fold group.
        val activeConnsJson = (101L..120L).joinToString(",") { id ->
            """{"id":$id,"start":${t0 + id * 100L},"network":"tcp","sourceIp":"172.19.0.1","sourcePort":${40000 + id},"destinationPort":443,"host":"ads.xiaomi.com","inboundType":"tun","process":"com.android.deskclock","chains":["REJECT-DROP"],"rule":"DOMAIN","upload":517,"download":0}"""
        }
        store.applyConnectionSnapshot(json.parseToJsonElement("""{"connections":[$activeConnsJson]}"""))

        // Also trigger eviction via a normal delta close while all 20 drops remain active.
        store.applyConnectionDelta(
            rejectDropOpenCloseDelta(
                id = 4L,
                startMs = t0 + 4_000L,
                host = "normal-4.example.com",
                process = "com.example.browser",
                policy = "DIRECT",
            ),
        )

        // maxRequests=5, 1 distinct active dropping group -> allowedClosed=4 -> all 4 normal closed survive!
        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(5, page.totalCount)
        assertEquals(listOf(120L, 4L, 3L, 2L, 1L), page.items.map { it.id })
        assertEquals(20, page.items.first().collapsedCount)
        assertTrue(page.items.first().isDropping)
        assertEquals(0, page.activeCount)
    }

    @Test
    fun rejectDropFoldsTcpAndUdpSeparatelyOnSameHostAndPort() {
        val store = ObservabilityStore(maxRequests = 50, maxDns = 50)
        val t0 = 1_700_000_000_000L

        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 1, startMs = t0, network = "tcp", port = 443))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 2, startMs = t0 + 1_000L, network = "udp", port = 443))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 3, startMs = t0 + 2_000L, network = "tcp", port = 443))
        store.applyConnectionDelta(rejectDropOpenCloseDelta(id = 4, startMs = t0 + 3_000L, network = "UDP", port = 443))

        val page = store.queryRequestsFiltered(filterMode = RequestFilterMode.REJECT)
        assertEquals(2, page.totalCount)
        assertEquals(listOf(4L, 3L), page.items.map { it.id })
        assertEquals("UDP", page.items[0].network)
        assertEquals(2, page.items[0].collapsedCount)
        assertEquals("tcp", page.items[1].network)
        assertEquals(2, page.items[1].collapsedCount)
    }
}
