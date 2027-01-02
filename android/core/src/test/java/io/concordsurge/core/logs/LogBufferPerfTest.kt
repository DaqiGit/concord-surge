package io.concordsurge.core.logs

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogBufferPerfTest {

    @Test
    fun sinceIsConstantTimeWhenUpToDateAndProportionalToNewTail() {
        val buffer = LogBuffer(capacity = 2000)
        val batch = List(5000) { i ->
            buildJsonObject {
                put("level", if (i % 10 == 0) "warning" else "info")
                put("time", 1_700_000_000_000L + i)
                put("text", "log-line-$i")
            }
        }
        buffer.append(batch)

        // Warmup
        repeat(1_000) {
            buffer.since(5000L)
            buffer.since(4995L)
        }

        val idleStart = System.nanoTime()
        var emptyTotal = 0
        repeat(100_000) {
            val page = buffer.since(5000L)
            emptyTotal += page.items.size
        }
        val idleMs = (System.nanoTime() - idleStart) / 1_000_000.0

        val tailStart = System.nanoTime()
        var tailTotal = 0
        repeat(20_000) {
            val page = buffer.since(4995L)
            tailTotal += page.items.size
        }
        val tailMs = (System.nanoTime() - tailStart) / 1_000_000.0

        println("LogBufferPerf: sinceUpToDate_100k_ms=%.2f sinceTail5_20k_ms=%.2f".format(idleMs, tailMs))
        assertEquals(0, emptyTotal)
        assertEquals(20_000 * 5, tailTotal)
        assertEquals(listOf(4996L, 4997L, 4998L, 4999L, 5000L), buffer.since(4995L).items.map { it.seq })
        assertTrue("Expected fast O(1) up-to-date poll, took %.2f ms".format(idleMs), idleMs < 2_000.0)
    }
}
