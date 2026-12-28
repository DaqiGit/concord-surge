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
        buffer.append(listOf(Json.parseToJsonElement("{}"), entry("x".repeat(5000))))
        assertEquals(2001, buffer.since(0).items.single().text.length)
    }
}
