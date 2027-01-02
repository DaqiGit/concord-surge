package io.concordsurge.core.rpc

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class RpcException(
    val kind: String?,
    override val message: String,
    val code: Int = -32000,
) : Exception(message)

interface StreamHandle {
    val subId: JsonElement
    val isActive: Boolean
        get() = true
    fun cancel()
}

private sealed interface SubOwnership {
    data object Waiting : SubOwnership
    data object Registering : SubOwnership
    data object AbandonRequested : SubOwnership
    data object Abandoned : SubOwnership
    class Committed(val sub: JsonElement) : SubOwnership
}

private class PendingCall(
    /** Runs on the frame loop, before the next frame is looked at. */
    val onResult: ((JsonElement) -> Unit)? = null,
    val subscribeOwnership: AtomicReference<SubOwnership>? = null,
) {
    val reply = CompletableDeferred<JsonElement>()
}

private class StreamRegistration(
    val onEvents: (List<JsonElement>, Int) -> Unit,
    val onResync: () -> Unit,
    /** Pre-encoded UTF-8 `$/credit` frame (`n = 1`) reused for every `$/event` batch with zero allocations. */
    val creditFrameBytes: ByteArray,
) {
    val active = AtomicBoolean(true)
    val draining = AtomicBoolean(false)
    val cancelSent = AtomicBoolean(false)
    val resynced = AtomicBoolean(false)
    val deliveredBatches = AtomicLong(0L)
}

/**
 * Pure-Kotlin JSON-RPC 2.0 client over Concord's callback FFI transport.
 *
 * - Never blocks Concord's worker threads: incoming frames are pushed into an unbounded
 *   channel and processed sequentially on [dispatcher].
 * - Implements full Concord streaming flow control (`$/event`, `$/credit`, `$/resync`, `$/cancel`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class JsonRpcClient(
    private val transport: ConcordTransport,
    private val clientName: String = "concord-surge-core",
    private val clientVersion: String = "0.1.0",
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val logger: (String) -> Unit = {},
    private val onSessionClosed: (() -> Unit)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val nextId = AtomicLong(1L)
    private val sessionId = AtomicLong(0L)
    private val closed = AtomicBoolean(false)
    private val sessionLost = AtomicBoolean(false)

    private sealed interface InboxItem {
        class Frame(val bytes: ByteArray) : InboxItem
        class Barrier(val done: CompletableDeferred<Unit>) : InboxItem
        class UnregisterStream(
            val subKey: String,
            val expected: StreamRegistration,
            val done: CompletableDeferred<Unit>,
        ) : InboxItem
    }

    internal data class StreamDrainResult(
        val flushSent: Boolean,
        val batchesReceived: Long,
        val timedOutWhileActive: Boolean,
        val drainedCleanly: Boolean,
    )

    private val pending = ConcurrentHashMap<Long, PendingCall>()
    private val streams = ConcurrentHashMap<String, StreamRegistration>()
    private val inbox = Channel<InboxItem>(
        capacity = Channel.UNLIMITED,
        onUndeliveredElement = { completeControlItem(it) },
    )

    private fun completeControlItem(item: InboxItem) {
        when (item) {
            is InboxItem.Barrier -> item.done.complete(Unit)
            is InboxItem.UnregisterStream -> {
                streams.remove(item.subKey, item.expected)
                item.expected.active.set(false)
                item.done.complete(Unit)
            }
            is InboxItem.Frame -> Unit
        }
    }

    private val receiver = object : ConcordFrameReceiver {
        override fun onFrame(frame: ByteArray): Boolean {
            if (closed.get()) return false
            return inbox.trySend(InboxItem.Frame(frame)).isSuccess
        }

        override fun onClosed() {
            // The core dropped the session: this client is finished, so its owner must open another.
            val firstLoss = sessionLost.compareAndSet(false, true)
            failAllPending("Concord RPC session closed")
            if (firstLoss && !closed.get()) {
                onSessionClosed?.invoke()
            }
        }
    }

    init {
        scope.launch {
            try {
                for (item in inbox) {
                    when (item) {
                        is InboxItem.Barrier, is InboxItem.UnregisterStream -> completeControlItem(item)
                        is InboxItem.Frame -> {
                            // One malformed frame must not end the loop, and with it every later reply.
                            try {
                                handleFrame(item.bytes)
                            } catch (t: Throwable) {
                                logger("Failed to handle RPC frame: $t")
                            }
                        }
                    }
                }
            } finally {
                // Complete any barriers still queued if the scope/channel was shut down.
                while (true) {
                    val remaining = inbox.tryReceive().getOrNull() ?: break
                    completeControlItem(remaining)
                }
            }
        }
    }

    /**
     * Suspends until all frames already enqueued in [inbox] (and any currently executing callback
     * on the single frame-loop coroutine) have completed, or returns false if [timeoutMs] elapses.
     */
    internal suspend fun drainInbox(timeoutMs: Long = Long.MAX_VALUE): Boolean {
        if (closed.get()) return true
        val done = CompletableDeferred<Unit>()
        if (!inbox.trySend(InboxItem.Barrier(done)).isSuccess) return true
        return if (timeoutMs == Long.MAX_VALUE) {
            done.await()
            true
        } else {
            withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
                done.await()
                true
            } ?: false
        }
    }

    suspend fun openAndHello(timeoutMs: Long = 10_000L): JsonObject {
        check(!closed.get()) { "JsonRpcClient is closed" }
        val existing = sessionId.get()
        if (existing == 0L) {
            val opened = transport.openCallback(receiver)
            if (opened == 0L) {
                throw RpcException("not_running", "Concord core is not started")
            }
            if (!sessionId.compareAndSet(0L, opened)) {
                transport.close(opened)
            }
        }
        val params = buildJsonObject {
            put("protocol", buildJsonObject {
                put("min", 1)
                put("max", 1)
            })
            put("client", buildJsonObject {
                put("name", clientName)
                put("version", clientVersion)
            })
        }
        return call("core.hello", params, timeoutMs).jsonObject
    }

    fun isOpen(): Boolean = sessionId.get() > 0L && !closed.get() && !sessionLost.get()

    suspend fun call(
        method: String,
        params: JsonElement? = null,
        timeoutMs: Long = 30_000L,
    ): JsonElement = request(method, params, timeoutMs, PendingCall())

    private suspend fun request(
        method: String,
        params: JsonElement?,
        timeoutMs: Long,
        call: PendingCall,
    ): JsonElement {
        val sid = sessionId.get()
        if (!isOpen()) {
            throw RpcException("not_running", "RPC session is not open")
        }
        val id = nextId.getAndIncrement()
        pending[id] = call

        val payload = buildJsonObject {
            put("id", id)
            put("method", method)
            if (params != null && params !is JsonNull) {
                put("params", params)
            }
        }
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        val sent = transport.send(sid, bytes)
        if (sent == 0) {
            pending.remove(id)
            throw RpcException("session_closed", "Failed to send RPC frame for $method")
        }

        // The session may have closed between the check above and `pending[id]`.
        if (!isOpen()) call.reply.completeExceptionally(RpcException("session_closed", "RPC session closed"))

        // A plain timeout is a CancellationException, which callers would mistake for their own
        // cancellation and swallow.
        val keepPendingOnAbort = call.subscribeOwnership != null
        return try {
            withTimeoutOrNull(timeoutMs) { Answer(call.reply.await()) }?.value
                ?: throw RpcException("timeout", "$method 超时（${timeoutMs / 1000} 秒）")
        } finally {
            if (!keepPendingOnAbort || call.reply.isCompleted) {
                pending.remove(id, call)
            }
        }
    }

    private class Answer(val value: JsonElement)

    fun notify(method: String, params: JsonElement? = null): Boolean {
        val sid = sessionId.get()
        if (!isOpen()) return false
        val payload = buildJsonObject {
            put("method", method)
            if (params != null && params !is JsonNull) {
                put("params", params)
            }
        }
        return transport.send(sid, payload.toString().toByteArray(Charsets.UTF_8)) != 0
    }

    suspend fun subscribe(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
        initialCredit: Int = 4,
        onSnapshot: (JsonElement?) -> Unit = {},
        onEvents: (List<JsonElement>, Int) -> Unit,
        onResync: () -> Unit = {},
        timeoutMs: Long = 15_000L,
    ): StreamHandle {
        val effectiveParams = buildJsonObject {
            params.forEach { (k, v) -> put(k, v) }
            if ("credit" !in params) {
                put("credit", initialCredit)
            }
        }
        // Events can follow the reply immediately. Registering the stream and handing over its
        // snapshot on the frame loop itself keeps them from being dropped, or applied before it.
        // Ownership transitions atomically between Waiting/Registering/Committed/Abandoned so a
        // timeout or cancellation can never leak an unmanaged stream or apply a late snapshot.
        val ownership = AtomicReference<SubOwnership>(SubOwnership.Waiting)
        val regRef = AtomicReference<StreamRegistration?>(null)
        val subscribed = PendingCall(
            onResult = { result ->
                val reply = result as? JsonObject
                val sub = reply?.get("sub") ?: return@PendingCall
                val reg = StreamRegistration(
                    onEvents = onEvents,
                    onResync = onResync,
                    creditFrameBytes = buildCreditFrameBytes(sub, 1),
                )
                regRef.set(reg)
                streams[subKeyOf(sub)] = reg
                onSnapshot(reply["snapshot"])
            },
            subscribeOwnership = ownership,
        )
        val reply = try {
            request(method, effectiveParams, timeoutMs, subscribed).jsonObject
        } catch (t: Throwable) {
            while (true) {
                when (val state = ownership.get()) {
                    is SubOwnership.Waiting -> {
                        if (ownership.compareAndSet(state, SubOwnership.Abandoned)) break
                    }
                    is SubOwnership.Registering -> {
                        if (ownership.compareAndSet(state, SubOwnership.AbandonRequested)) break
                    }
                    is SubOwnership.Committed -> {
                        if (ownership.compareAndSet(state, SubOwnership.Abandoned)) {
                            cancelStream(state.sub)
                            break
                        }
                    }
                    is SubOwnership.AbandonRequested, is SubOwnership.Abandoned -> break
                }
            }
            throw t
        }
        val sub = reply["sub"] ?: throw RpcException("protocol", "Missing sub in $method reply")
        val registration = regRef.get()

        return object : StreamHandle {
            private val cancelled = AtomicBoolean(false)
            override val subId: JsonElement = sub
            override val isActive: Boolean
                get() = !cancelled.get() && (registration?.active?.get() ?: false)

            override fun cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    if (registration == null || registration.active.compareAndSet(true, false)) {
                        cancelStream(sub)
                    }
                }
            }
        }
    }

    /**
     * Gracefully drains and cancels one or more streams during a subscribe-before-cancel handoff:
     * 1. Marks each stream draining (keeps `onEvents` and `$/credit(1)` replenishment active so
     *    backlogs exceeding initial credit can finish; suppresses `onResync` resubscribe).
     * 2. Sends `$/credit(n=0)` to end `maxBatchMs` immediately on the server.
     * 3. Waits the full [graceMs] while checking whether batches are still arriving in the final
     *    tail slice (no early quiet exit).
     * 4. Marks `cancelSent` and sends server-side `$/cancel` while local registrations stay active.
     * 5. Unregisters local handlers strictly AFTER all previously enqueued inbox frames finish
     *    (bounded by [totalTimeoutMs] so a wedged frame loop can never deadlock shutdown/handoff).
     */
    internal suspend fun flushAndCancelStreams(
        handles: List<StreamHandle>,
        graceMs: Long,
        totalTimeoutMs: Long = DEFAULT_FLUSH_TOTAL_TIMEOUT_MS,
    ): Map<StreamHandle, StreamDrainResult> {
        if (handles.isEmpty()) return emptyMap()

        val totalDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalTimeoutMs.coerceAtLeast(1L))
        fun remainingTotalMs(): Long = TimeUnit.NANOSECONDS.toMillis(totalDeadlineNs - System.nanoTime())

        data class Tracked(
            val handle: StreamHandle,
            val subKey: String,
            val reg: StreamRegistration?,
            val startBatches: Long,
            var flushSent: Boolean = false,
            var activeAtDeadline: Boolean = false,
            var timedOutDrain: Boolean = false,
        )

        val tracked = handles.map { handle ->
            val key = subKeyOf(handle.subId)
            val reg = streams[key]
            reg?.draining?.set(true)
            Tracked(
                handle = handle,
                subKey = key,
                reg = reg,
                startBatches = reg?.deliveredBatches?.get() ?: 0L,
            )
        }

        for (t in tracked) {
            if (t.reg != null) {
                t.flushSent = sendCredit(t.handle.subId, 0)
            }
        }

        val activeTracked = tracked.filter { it.reg != null && it.flushSent }
        if (activeTracked.isNotEmpty() && graceMs > 0L) {
            val tailMs = minOf(FLUSH_TAIL_OBSERVE_MS, (graceMs / 3L).coerceAtLeast(1L))
            val mainMs = (graceMs - tailMs).coerceAtLeast(0L)
            if (mainMs > 0L) {
                val waitMain = minOf(mainMs, remainingTotalMs().coerceAtLeast(0L))
                if (waitMain > 0L) delay(waitMain)
            }
            val remBeforeTail = remainingTotalMs()
            if (remBeforeTail <= 0L || !drainInbox(remBeforeTail)) {
                activeTracked.forEach { it.timedOutDrain = true }
            }
            val batchesBeforeTail = LongArray(activeTracked.size) { activeTracked[it].reg!!.deliveredBatches.get() }
            val waitTail = minOf(tailMs, remainingTotalMs().coerceAtLeast(0L))
            if (waitTail > 0L) delay(waitTail)
            val remAfterTail = remainingTotalMs()
            if (remAfterTail <= 0L || !drainInbox(remAfterTail)) {
                activeTracked.forEach { it.timedOutDrain = true }
            } else {
                for (i in activeTracked.indices) {
                    if (activeTracked[i].reg!!.deliveredBatches.get() > batchesBeforeTail[i]) {
                        activeTracked[i].activeAtDeadline = true
                    }
                }
            }
        } else {
            val rem = remainingTotalMs()
            if (rem <= 0L || !drainInbox(rem)) {
                tracked.forEach { if (it.reg != null) it.timedOutDrain = true }
            }
        }

        // Send $/cancel on the wire and stop replenishing credit while local registrations remain
        // active so any frame already in inbox before $/cancel takes effect is still processed.
        for (t in tracked) {
            t.reg?.cancelSent?.set(true)
            notify(method = "$/cancel", params = buildJsonObject { put("sub", t.handle.subId) })
        }

        // Unregister strictly AFTER every frame already in inbox finishes on the frame loop,
        // falling back to local cleanup + unclean flag if the total drain budget is exhausted.
        for (t in tracked) {
            val reg = t.reg ?: continue
            val done = CompletableDeferred<Unit>()
            val remMs = remainingTotalMs()
            val unregistered = if (!closed.get() && remMs > 0L &&
                inbox.trySend(InboxItem.UnregisterStream(t.subKey, reg, done)).isSuccess
            ) {
                withTimeoutOrNull(remMs) {
                    done.await()
                    true
                } ?: false
            } else {
                false
            }
            if (!unregistered) {
                streams.remove(t.subKey, reg)
                reg.active.set(false)
                if (!closed.get()) t.timedOutDrain = true
            }
        }

        val results = LinkedHashMap<StreamHandle, StreamDrainResult>(tracked.size)
        for (t in tracked) {
            val reg = t.reg
            if (reg == null) {
                // Stream was already gone (e.g. invalidated by $/resync) before drain started -> unclean!
                results[t.handle] = StreamDrainResult(
                    flushSent = false,
                    batchesReceived = 0L,
                    timedOutWhileActive = false,
                    drainedCleanly = false,
                )
            } else {
                val received = (reg.deliveredBatches.get() - t.startBatches).coerceAtLeast(0L)
                results[t.handle] = StreamDrainResult(
                    flushSent = t.flushSent,
                    batchesReceived = received,
                    timedOutWhileActive = t.activeAtDeadline || t.timedOutDrain,
                    drainedCleanly = t.flushSent && !t.activeAtDeadline && !t.timedOutDrain && !reg.resynced.get(),
                )
            }
        }
        return results
    }

    private fun cancelStream(sub: JsonElement) {
        streams.remove(subKeyOf(sub))?.active?.set(false)
        notify(method = "$/cancel", params = buildJsonObject { put("sub", sub) })
    }

    fun sendCredit(sub: JsonElement, count: Int = 1): Boolean {
        if (count == 1) {
            val cached = streams[subKeyOf(sub)]?.creditFrameBytes
            if (cached != null) return sendRawFrame(cached)
        }
        return sendRawFrame(buildCreditFrameBytes(sub, count))
    }

    private fun sendRawFrame(bytes: ByteArray): Boolean {
        val sid = sessionId.get()
        if (!isOpen()) return false
        return transport.send(sid, bytes) != 0
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val sid = sessionId.getAndSet(0L)
        if (sid > 0L) {
            transport.close(sid)
        }
        streams.clear()
        failAllPending("RPC client closed")
        inbox.close()
        scope.cancel()
    }

    private fun handleFrame(frame: ByteArray) {
        val text = frame.toString(Charsets.UTF_8)
        val obj = try {
            json.parseToJsonElement(text).jsonObject
        } catch (t: Throwable) {
            logger("Failed to parse RPC frame: ${t.message}")
            return
        }

        val method = obj["method"]?.jsonPrimitive?.content
        if (method != null) {
            handleNotification(method, obj["params"] as? JsonObject)
            return
        }

        val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return
        val call = pending.remove(id) ?: return
        val error = obj["error"] as? JsonObject
        if (error != null) {
            val code = error["code"]?.jsonPrimitive?.intOrNull ?: -32000
            val message = error["message"]?.jsonPrimitive?.content ?: "RPC error"
            val kind = (error["data"] as? JsonObject)?.get("kind")?.jsonPrimitive?.content
            call.reply.completeExceptionally(RpcException(kind = kind, message = message, code = code))
        } else {
            val result = obj["result"] ?: JsonNull
            val ownership = call.subscribeOwnership
            if (ownership != null) {
                val sub = (result as? JsonObject)?.get("sub")
                if (sub == null) {
                    call.reply.complete(result)
                    return
                }
                if (!ownership.compareAndSet(SubOwnership.Waiting, SubOwnership.Registering)) {
                    // Caller already timed out or cancelled before frame loop started registration:
                    // cancel server subscription immediately and do NOT apply snapshot.
                    notify(method = "$/cancel", params = buildJsonObject { put("sub", sub) })
                    call.reply.cancel()
                    return
                }
                try {
                    call.onResult?.invoke(result)
                } catch (t: Throwable) {
                    logger("Snapshot consumer error: $t")
                }
                if (ownership.compareAndSet(SubOwnership.Registering, SubOwnership.Committed(sub))) {
                    call.reply.complete(result)
                } else {
                    ownership.set(SubOwnership.Abandoned)
                    cancelStream(sub)
                    call.reply.cancel()
                }
            } else {
                try {
                    call.onResult?.invoke(result)
                } catch (t: Throwable) {
                    logger("Snapshot consumer error: $t")
                }
                call.reply.complete(result)
            }
        }
    }

    private fun handleNotification(method: String, params: JsonObject?) {
        if (params == null) return
        val sub = params["sub"] ?: return
        val subKey = subKeyOf(sub)
        val reg = streams[subKey] ?: return

        when (method) {
            "$/event" -> {
                val dropped = params["dropped"]?.jsonPrimitive?.intOrNull ?: 0
                // Wire format: {"sub":1,"seq":1,"data":[...]}, where `data` is the whole batch.
                val eventList: List<JsonElement> = when (val data = params["data"]) {
                    null, JsonNull -> emptyList()
                    is JsonArray -> data
                    else -> listOf(data)
                }
                try {
                    reg.onEvents(eventList, dropped)
                } catch (t: Throwable) {
                    logger("Stream consumer error ($subKey): ${t.message}")
                } finally {
                    reg.deliveredBatches.incrementAndGet()
                    // Replenish 1 batch credit using pre-encoded frame while active and before $/cancel (including during drain).
                    if (!reg.cancelSent.get() && reg.active.get()) {
                        sendRawFrame(reg.creditFrameBytes)
                    }
                }
            }

            "$/resync" -> {
                streams.remove(subKey, reg)
                reg.resynced.set(true)
                reg.active.set(false)
                if (!reg.draining.get()) {
                    try {
                        reg.onResync()
                    } catch (t: Throwable) {
                        logger("Stream resync handler error ($subKey): ${t.message}")
                    }
                }
            }
        }
    }

    companion object {
        internal const val DEFAULT_FLUSH_TOTAL_TIMEOUT_MS = 2_000L
        private const val FLUSH_TAIL_OBSERVE_MS = 30L

        internal fun buildCreditFrameBytes(sub: JsonElement, count: Int = 1): ByteArray =
            buildJsonObject {
                put("method", "$/credit")
                put(
                    "params",
                    buildJsonObject {
                        put("sub", sub)
                        put("n", count)
                    },
                )
            }.toString().toByteArray(Charsets.UTF_8)
    }

    private fun failAllPending(reason: String) {
        val entries = pending.entries.toList()
        entries.forEach { (id, call) ->
            if (pending.remove(id, call)) {
                call.reply.completeExceptionally(RpcException("session_closed", reason))
            }
        }
    }

    private fun subKeyOf(sub: JsonElement): String =
        when (sub) {
            is JsonPrimitive -> sub.content
            else -> sub.toString()
        }
}
