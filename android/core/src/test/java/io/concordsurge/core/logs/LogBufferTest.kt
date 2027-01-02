package io.concordsurge.core.logs

import io.concordsurge.shared.model.LogLevel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogBufferTest {
    private fun entry(text: String, level: String = "info") =
        Json.parseToJsonElement("""{"level":"$level","time":12,"text":"$text"}""")

    @Test
    fun keepsOnlyTheNewestEntriesAndReadsIncrementally() {
        val buffer = LogBuffer(capacity = 3)
        buffer.append((1..5).map { entry("line$it") })
        val all = buffer.since(0)
        assertEquals(listOf("line3", "line4", "line5"), all.items.map { it.text })
        assertEquals(5L, all.lastSeq)
        assertEquals(listOf("line5"), buffer.since(4).items.map { it.text })
        assertTrue(buffer.since(5).items.isEmpty())
    }

    @Test
    fun clearKeepsTheSequenceSoReadersDoNotRepeatLines() {
        val buffer = LogBuffer()
        buffer.append(listOf(entry("a")), droppedByCore = 4)
        assertEquals(4L, buffer.since(0).dropped)
        buffer.clear()
        buffer.append(listOf(entry("b", "error")))
        val page = buffer.since(1)
        assertEquals(LogLevel.ERROR, page.items.single().level)
        assertEquals(2L, page.lastSeq)
        assertEquals(0L, page.dropped)
    }

    @Test
    fun cutsOversizedLinesAndSkipsMalformedOnes() {
        val buffer = LogBuffer()
        buffer.append(
            listOf(
                Json.parseToJsonElement("{}"),
                Json.parseToJsonElement("""{"text":{"nested":true}}"""),
                entry("x".repeat(5000)),
            ),
        )
        assertEquals(2001, buffer.since(0).items.single().text.length)
    }

    @Test
    fun sinceHandlesExactBoundariesAfterWrapAroundAndClear() {
        val buffer = LogBuffer(capacity = 4)
        assertTrue(buffer.since(0).items.isEmpty())
        assertTrue(buffer.since(-10).items.isEmpty())

        buffer.append((1..10).map { entry("line$it") })
        // Ring holds seq 7, 8, 9, 10.
        assertEquals(listOf(7L, 8L, 9L, 10L), buffer.since(-1).items.map { it.seq })
        assertEquals(listOf(7L, 8L, 9L, 10L), buffer.since(6).items.map { it.seq })
        assertEquals(listOf(8L, 9L, 10L), buffer.since(7).items.map { it.seq })
        assertEquals(listOf(9L, 10L), buffer.since(8).items.map { it.seq })
        assertEquals(listOf(10L), buffer.since(9).items.map { it.seq })
        assertTrue(buffer.since(10).items.isEmpty())
        assertTrue(buffer.since(999).items.isEmpty())

        buffer.clear()
        assertTrue(buffer.since(0).items.isEmpty())
        assertEquals(10L, buffer.since(0).lastSeq)

        buffer.append(listOf(entry("after-clear-1"), entry("after-clear-2")))
        assertEquals(listOf(11L, 12L), buffer.since(10).items.map { it.seq })
        assertEquals(listOf(12L), buffer.since(11).items.map { it.seq })
        assertTrue(buffer.since(12).items.isEmpty())
    }
}
