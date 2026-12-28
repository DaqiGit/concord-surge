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
}
