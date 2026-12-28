package io.concordsurge.core.observability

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
        // Active #1 must still be present, plus the 2 newest closed (#5, #4).
        assertEquals(listOf(1L, 5L, 4L), all.items.map { it.id })
        assertTrue(all.items.first().active)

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
}
