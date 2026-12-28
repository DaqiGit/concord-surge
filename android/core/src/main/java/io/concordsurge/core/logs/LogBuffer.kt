package io.concordsurge.core.logs

import io.concordsurge.shared.model.LogLevel
import io.concordsurge.shared.model.LogPage
import io.concordsurge.shared.model.LogRecord
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Bounded ring of core log lines; it only fills while the log page is open. */
class LogBuffer(private val capacity: Int = 500) {
    private val lock = Any()
    private val ring = ArrayDeque<LogRecord>()
    private var lastSeq = 0L
    private var dropped = 0L

    /** Appends `log.watch` events; [droppedByCore] is how many the core discarded before them. */
    fun append(events: List<JsonElement>, droppedByCore: Int = 0) = synchronized(lock) {
        dropped += droppedByCore
        for (event in events) {
            val obj = event as? JsonObject ?: continue
            val text = obj["text"]?.jsonPrimitive?.contentOrNull ?: continue
            ring.addLast(
                LogRecord(
                    seq = ++lastSeq,
                    level = LogLevel.fromWire(obj["level"]?.jsonPrimitive?.contentOrNull),
                    timeMs = obj["time"]?.jsonPrimitive?.longOrNull ?: 0L,
                    text = if (text.length > MAX_TEXT) text.take(MAX_TEXT) + "…" else text,
                ),
            )
            if (ring.size > capacity) ring.removeFirst()
        }
    }

    /** Entries newer than [afterSeq], oldest first. */
    fun since(afterSeq: Long): LogPage = synchronized(lock) {
        LogPage(items = ring.filter { it.seq > afterSeq }, lastSeq = lastSeq, dropped = dropped)
    }

    fun clear() = synchronized(lock) {
        ring.clear()
        dropped = 0L
    }

    private companion object {
        const val MAX_TEXT = 2000
    }
}
