package io.concordsurge.core.runtime

import io.concordsurge.shared.model.QuicBlockMode
import io.concordsurge.shared.model.RequestRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuicBlockCleanupTest {

    private fun record(
        id: Long,
        network: String = "udp",
        port: Int = 443,
        exit: String = "HK-01",
        inboundType: String = "tun",
        active: Boolean = true,
    ) = RequestRecord(
        id = id,
        startMs = 1_700_000_000_000L,
        network = network,
        destinationPort = port,
        inboundType = inboundType,
        chains = if (exit.isEmpty()) emptyList() else listOf(exit, "PROXY"),
        active = active,
    )

    @Test
    fun offModeSelectsNothing() {
        val records = listOf(
            record(id = 1, exit = "HK-01"),
            record(id = 2, exit = "DIRECT"),
        )
        assertTrue(QuicBlockCleanup.selectActiveQuicConnectionIds(records, QuicBlockMode.OFF).isEmpty())
    }

    @Test
    fun proxyModeSelectsOnlyActiveProxyUdp443Connections() {
        val records = listOf(
            record(id = 1, exit = "HK-01"), // match
            record(id = 2, exit = "SG-VLESS", inboundType = "socks5"), // match
            record(id = 3, network = "tcp", exit = "HK-01"), // tcp -> skip
            record(id = 4, port = 8443, exit = "HK-01"), // non-443 -> skip
            record(id = 5, exit = "HK-01", active = false), // closed -> skip
            record(id = 6, exit = "DIRECT"), // direct -> skip
            record(id = 7, exit = "REJECT"), // reject -> skip
            record(id = 8, exit = "REJECT-DROP"), // isDropping / reject -> skip
            record(id = 9, exit = "PASS"), // pass -> skip
            record(id = 10, exit = "PASS-RULE"), // pass-rule -> skip
            record(id = 11, exit = "COMPATIBLE"), // compatible -> skip
            record(id = 12, exit = "DNS"), // dns -> skip
            record(id = 13, exit = "TAILSCALE"), // mesh -> skip
            record(id = 14, exit = "EASYTIER"), // mesh -> skip
            record(id = 15, exit = "HK-01", inboundType = "inner"), // core inner -> skip
            record(id = 16, exit = ""), // unknown/empty -> skip
        )

        val selected = QuicBlockCleanup.selectActiveQuicConnectionIds(records, QuicBlockMode.PROXY)
        assertEquals(listOf(1L, 2L), selected)
    }

    @Test
    fun allModeSelectsProxyAndDirectUdp443ButPreservesInnerRejectAndDns() {
        val records = listOf(
            record(id = 1, exit = "HK-01"), // match
            record(id = 2, exit = "DIRECT"), // match in ALL
            record(id = 3, exit = "TAILSCALE"), // match in ALL
            record(id = 4, network = "tcp", exit = "DIRECT"), // tcp -> skip
            record(id = 5, port = 53, exit = "DIRECT"), // non-443 -> skip
            record(id = 6, exit = "REJECT"), // reject -> skip
            record(id = 7, exit = "REJECT-DROP"), // reject-drop -> skip
            record(id = 8, exit = "DNS"), // dns -> skip
            record(id = 9, exit = "DIRECT", inboundType = "inner"), // inner -> skip
            record(id = 10, exit = "DIRECT", active = false), // closed -> skip
        )

        val selected = QuicBlockCleanup.selectActiveQuicConnectionIds(records, QuicBlockMode.ALL)
        assertEquals(listOf(1L, 2L, 3L), selected)
    }

    @Test
    fun closeMatchingConnectionsChunksBatchesAndContinuesBestEffortOnFailure() = runBlocking {
        val records = (1L..5L).map { id -> record(id = id, exit = "JP-01") }
        val batches = mutableListOf<List<Long>>()
        val warnings = mutableListOf<String>()

        val closed = QuicBlockCleanup.closeMatchingConnections(
            mode = QuicBlockMode.PROXY,
            activeRecords = { records },
            closeBatch = { batch ->
                batches.add(batch)
                if (batch.contains(3L)) {
                    throw IllegalStateException("transient rpc error")
                }
            },
            batchSize = 2,
            onWarning = { warnings.add(it.message.orEmpty()) },
        )

        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L), listOf(5L)), batches)
        assertEquals(listOf(1L, 2L, 5L), closed)
        assertEquals(listOf("transient rpc error"), warnings)
    }
}
