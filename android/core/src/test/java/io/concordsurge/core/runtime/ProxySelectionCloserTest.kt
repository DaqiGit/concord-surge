package io.concordsurge.core.runtime

import io.concordsurge.shared.model.RequestRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProxySelectionCloserTest {

    private fun conn(
        id: Long,
        chains: List<String>,
        active: Boolean = true,
    ): RequestRecord = RequestRecord(
        id = id,
        startMs = 1_700_000_000_000L + id,
        chains = chains,
        active = active,
    )

    @Test
    fun switchingDirectSelectGroupClosesOnlyAffectedStaleConnections() {
        val groups = mapOf(
            "Proxy" to GroupSnapshot("Proxy", "select", "HK-01"),
            "Streaming" to GroupSnapshot("Streaming", "select", "US-01"),
        )
        val active = listOf(
            conn(1L, listOf("HK-01", "Proxy")),          // stale through Proxy -> close
            conn(2L, listOf("JP-01", "Proxy")),          // already on target JP-01 -> keep
            conn(3L, listOf("DIRECT", "直连")),           // direct -> keep
            conn(4L, listOf("US-01", "Streaming")),      // unrelated group -> keep
            conn(5L, listOf("DIRECT")),                  // plain direct -> keep
        )

        val ids = ProxySelectionCloser.findAffectedConnectionIds(
            groupName = "Proxy",
            newProxyName = "JP-01",
            groupsBefore = groups,
            activeConnections = active,
        )
        assertEquals(listOf(1L), ids)
    }

    @Test
    fun nestedGroupsHandleOuterInnerSameFinalExitAndNonDeterministicTargets() {
        val groups = mapOf(
            "Proxy" to GroupSnapshot("Proxy", "select", "香港组"),
            "香港组" to GroupSnapshot("香港组", "url-test", "HK-01"),
            "日本组" to GroupSnapshot("日本组", "url-test", "JP-01"),
            "均衡组" to GroupSnapshot("均衡组", "load-balance", "HK-01"),
            "智能组" to GroupSnapshot("智能组", "smart", "HK-01"),
            "链式组" to GroupSnapshot("链式组", "relay", "HK-01"),
        )
        val active = listOf(
            conn(10L, listOf("HK-01", "香港组", "Proxy")),
            conn(11L, listOf("DIRECT", "直连")),
            conn(12L, listOf("SG-01", "新加坡组")),
        )

        // 1. Switch outer group Proxy: 香港组 -> 日本组 (exit changes HK-01 -> JP-01) -> close.
        assertEquals(
            listOf(10L),
            ProxySelectionCloser.findAffectedConnectionIds("Proxy", "日本组", groups, active),
        )

        // 2. Switch inner group 香港组: HK-01 -> HK-02 -> close because 香港组 is in chains.
        assertEquals(
            listOf(10L),
            ProxySelectionCloser.findAffectedConnectionIds("香港组", "HK-02", groups, active),
        )

        // 3. Switch outer group Proxy: 香港组 (now HK-01) -> direct leaf HK-01 -> same final exit, keep!
        assertEquals(
            emptyList<Long>(),
            ProxySelectionCloser.findAffectedConnectionIds("Proxy", "HK-01", groups, active),
        )

        // 4. Switch outer group Proxy to load-balance / smart / relay (no deterministic exit) -> close!
        for (target in listOf("均衡组", "智能组", "链式组")) {
            assertEquals(
                "Target $target has non-deterministic exit and must close stale connections",
                listOf(10L),
                ProxySelectionCloser.findAffectedConnectionIds("Proxy", target, groups, active),
            )
        }
    }

    @Test
    fun clickingAlreadySelectedProxyOrRpcChangedFalseClosesNothing() {
        val groups = mapOf(
            "Proxy" to GroupSnapshot("Proxy", "select", "HK-01"),
        )
        val active = listOf(
            conn(1L, listOf("HK-01", "Proxy")),
            conn(2L, listOf("OLD-NODE", "Proxy")),
        )

        assertEquals(
            emptyList<Long>(),
            ProxySelectionCloser.findAffectedConnectionIds("Proxy", "HK-01", groups, active),
        )
        assertEquals(
            emptyList<Long>(),
            ProxySelectionCloser.findAffectedConnectionIds(
                groupName = "Proxy",
                newProxyName = "JP-01",
                groupsBefore = groups,
                activeConnections = active,
                rpcChanged = false,
            ),
        )
    }

    @Test
    fun cycleProtectionPreventsInfiniteLoopWhenResolvingFinalExit() {
        val cyclicGroups = mapOf(
            "GroupA" to GroupSnapshot("GroupA", "select", "GroupB"),
            "GroupB" to GroupSnapshot("GroupB", "select", "GroupA"),
            "Proxy" to GroupSnapshot("Proxy", "select", "HK-01"),
        )

        assertNull(ProxySelectionCloser.resolveFinalExit("GroupA", cyclicGroups))

        val active = listOf(conn(99L, listOf("HK-01", "Proxy")))
        // Switching Proxy to a cyclic group cannot prove same exit -> safely returns without hanging and closes stale conn.
        assertEquals(
            listOf(99L),
            ProxySelectionCloser.findAffectedConnectionIds("Proxy", "GroupA", cyclicGroups, active),
        )
    }

    @Test
    fun skipsDroppingAndClosedConnections() {
        val groups = mapOf("Proxy" to GroupSnapshot("Proxy", "select", "HK-01"))
        val active = listOf(
            conn(1L, listOf("HK-01", "Proxy"), active = true),
            conn(2L, listOf("REJECT-DROP", "Proxy"), active = true),  // isDropping -> skip
            conn(3L, listOf("HK-01", "Proxy"), active = false),       // already closed -> skip
        )

        assertEquals(
            listOf(1L),
            ProxySelectionCloser.findAffectedConnectionIds("Proxy", "JP-01", groups, active),
        )
    }

    @Test
    fun parsesProxyGroupsJsonSnapshot() {
        val raw = """
            {
              "order": ["Proxy", "Auto"],
              "groups": [
                { "name": "Proxy", "type": "select", "now": "Auto", "all": ["Auto", "HK-01"] },
                { "name": "Auto", "type": "url-test", "now": "HK-01", "all": ["HK-01", "JP-01"] }
              ]
            }
        """.trimIndent()
        val parsed = ProxySelectionCloser.parseGroupSnapshots(Json.parseToJsonElement(raw).jsonObject)
        assertEquals(2, parsed.size)
        assertEquals("Auto", parsed["Proxy"]?.now)
        assertEquals("url-test", parsed["Auto"]?.type)
        assertEquals("HK-01", ProxySelectionCloser.resolveFinalExit("Proxy", parsed))
    }

    @Test
    fun coordinatorClosesAfterSelectBatchesLargeSetsAndIgnoresCloseFailure() = runBlocking {
        val events = mutableListOf<String>()
        val closedBatches = mutableListOf<List<Long>>()
        val active = (1L..5L).map { id -> conn(id, listOf("HK-01", "Proxy")) }

        // 1. Normal flow: select runs before persist and close, batching at batchSize = 2.
        val outcome = ProxySelectionCloser.selectAndCloseStale(
            groupName = "Proxy",
            proxyName = "JP-01",
            fetchGroups = {
                events += "fetchGroups"
                mapOf("Proxy" to GroupSnapshot("Proxy", "select", "HK-01"))
            },
            performSelect = {
                events += "select"
                true
            },
            persistSelection = { events += "persist" },
            activeConnections = { active },
            closeConnectionsBatch = { batch ->
                events += "close:${batch.size}"
                closedBatches += batch
            },
            batchSize = 2,
        )
        assertTrue(outcome.changed)
        assertEquals(5, outcome.attemptedCloseCount)
        assertEquals(5, outcome.closedCount)
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L), listOf(5L)), closedBatches)
        assertEquals(listOf("fetchGroups", "select", "persist", "close:2", "close:2", "close:1"), events)

        // 2. Close failure does NOT fail selectAndCloseStale; warning callback fires.
        var loggedFailure: Throwable? = null
        val outcomeWithCloseError = ProxySelectionCloser.selectAndCloseStale(
            groupName = "Proxy",
            proxyName = "JP-01",
            fetchGroups = { throw RuntimeException("proxy.groups timeout") }, // also verifies fetchGroups failure doesn't block
            performSelect = { true },
            persistSelection = {},
            activeConnections = { listOf(conn(7L, listOf("HK-01", "Proxy"))) },
            closeConnectionsBatch = { throw IllegalStateException("rpc closed") },
            onCloseFailure = { loggedFailure = it },
        )
        assertTrue(outcomeWithCloseError.changed)
        assertEquals(1, outcomeWithCloseError.attemptedCloseCount)
        assertEquals(0, outcomeWithCloseError.closedCount)
        assertTrue(loggedFailure is IllegalStateException)

        // 3. When performSelect throws, persist and close are never invoked.
        var closeCalled = false
        var persistCalled = false
        try {
            ProxySelectionCloser.selectAndCloseStale(
                groupName = "Proxy",
                proxyName = "JP-01",
                fetchGroups = { mapOf("Proxy" to GroupSnapshot("Proxy", "select", "HK-01")) },
                performSelect = { throw IllegalArgumentException("unknown proxy") },
                persistSelection = { persistCalled = true },
                activeConnections = { active },
                closeConnectionsBatch = { closeCalled = true },
            )
            fail("Expected performSelect exception to propagate")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertEquals(false, persistCalled)
        assertEquals(false, closeCalled)
    }
}
