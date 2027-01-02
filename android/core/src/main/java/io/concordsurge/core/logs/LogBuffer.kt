package io.concordsurge.core.logs

import io.concordsurge.shared.model.LogLevel
import io.concordsurge.shared.model.LogPage
import io.concordsurge.shared.model.LogRecord
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Bounded ring of core log lines, filled for as long as the core runs. */
class LogBuffer(private val capacity: Int = 2000) {
    private val lock = Any()
    private val ring = ArrayDeque<LogRecord>(minOf(capacity.coerceAtLeast(16), 256))
    private var lastSeq = 0L
    private var dropped = 0L

    /** Appends `log.watch` events; [droppedByCore] is how many the core discarded before them. */
    fun append(events: List<JsonElement>, droppedByCore: Int = 0) = synchronized(lock) {
        dropped += droppedByCore
        for (event in events) {
            val obj = event as? JsonObject ?: continue
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull ?: continue
            ring.addLast(
                LogRecord(
                    seq = ++lastSeq,
                    level = LogLevel.fromWire((obj["level"] as? JsonPrimitive)?.contentOrNull),
                    timeMs = (obj["time"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    text = if (text.length > MAX_TEXT) text.take(MAX_TEXT) + "…" else text,
                ),
            )
            if (ring.size > capacity) ring.removeFirst()
        }
    }

    /** Entries newer than [afterSeq], oldest first. O(1) when up to date, O(new) otherwise. */
    fun since(afterSeq: Long): LogPage = synchronized(lock) {
        if (ring.isEmpty() || afterSeq >= lastSeq) {
            return@synchronized LogPage(items = emptyList(), lastSeq = lastSeq, dropped = dropped)
        }
        val firstSeq = ring.first().seq
        val startIndex = if (afterSeq < firstSeq) {
            0
        } else {
            (afterSeq - firstSeq + 1L).toInt().coerceIn(0, ring.size)
        }
        val count = ring.size - startIndex
        if (count <= 0) {
            return@synchronized LogPage(items = emptyList(), lastSeq = lastSeq, dropped = dropped)
        }
        val items = ArrayList<LogRecord>(count)
        for (i in startIndex until ring.size) {
            items.add(ring[i])
        }
        LogPage(items = items, lastSeq = lastSeq, dropped = dropped)
    }

    fun clear() = synchronized(lock) {
        ring.clear()
        dropped = 0L
    }

    private companion object {
        const val MAX_TEXT = 2000
    }
}
