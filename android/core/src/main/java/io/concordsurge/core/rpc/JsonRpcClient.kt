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
) {
    val active = AtomicBoolean(true)
    val draining = AtomicBoolean(false)
    val deliveredBatches = AtomicLong(0L)
    val lastBatchAtNs = AtomicLong(0L)
    @Volatile
    var batchSignal: CompletableDeferred<Unit>? = null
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
    private val inbox = Channel<InboxItem>(Channel.UNLIMITED)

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
                        is InboxItem.Barrier -> item.done.complete(Unit)
                        is InboxItem.UnregisterStream -> {
                            streams.remove(item.subKey, item.expected)
                            item.expected.active.set(false)
                            item.done.complete(Unit)
                        }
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
                    when (remaining) {
                        is InboxItem.Barrier -> remaining.done.complete(Unit)
                        is InboxItem.UnregisterStream -> {
                            streams.remove(remaining.subKey, remaining.expected)
                            remaining.expected.active.set(false)
                            remaining.done.complete(Unit)
                        }
                        is InboxItem.Frame -> Unit
                    }
                }
            }
        }
    }

    /**
     * Suspends until all frames already enqueued in [inbox] (and any currently executing callback
     * on the single frame-loop coroutine) have completed. Returns immediately if closed.
     */
    internal suspend fun drainInbox() {
        if (closed.get()) return
        val done = CompletableDeferred<Unit>()
        if (inbox.trySend(InboxItem.Barrier(done)).isSuccess) {
            done.await()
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
                val reg = StreamRegistration(onEvents = onEvents, onResync = onResync)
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
     * 1. Marks each stream draining (keeps local handlers active while stopping credit replenishment).
     * 2. Sends `$/credit(n=0)` to end `maxBatchMs` immediately on the server.
     * 3. Waits up to [graceMs] (draining the inbox) while registrations remain active.
     * 4. Sends server-side `$/cancel` while local registrations are STILL active.
     * 5. Unregisters local handlers strictly AFTER all previously enqueued inbox frames finish.
     */
    internal suspend fun flushAndCancelStreams(
        handles: List<StreamHandle>,
        graceMs: Long,
        quietWindowMs: Long = 15L,
    ): Map<StreamHandle, StreamDrainResult> {
        if (handles.isEmpty()) return emptyMap()

        data class Tracked(
            val handle: StreamHandle,
            val subKey: String,
            val reg: StreamRegistration?,
            val startBatches: Long,
            var flushSent: Boolean = false,
            var timedOutWhileActive: Boolean = false,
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

        // Process any frames already queued before waiting.
        drainInbox()

        val activeTracked = tracked.filter { it.reg != null && it.flushSent }
        if (activeTracked.isNotEmpty() && graceMs > 0L) {
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(graceMs)
            val quietNs = TimeUnit.MILLISECONDS.toNanos(quietWindowMs.coerceAtLeast(1L))
            while (true) {
                val nowNs = System.nanoTime()
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - nowNs)
                if (remainingMs <= 0L) {
                    for (t in activeTracked) {
                        val lastNs = t.reg!!.lastBatchAtNs.get()
                        if (lastNs > 0L && (nowNs - lastNs) < quietNs) {
                            t.timedOutWhileActive = true
                        }
                    }
                    break
                }
                val anyReceived = activeTracked.any { it.reg!!.deliveredBatches.get() > it.startBatches }
                val allQuiet = activeTracked.all { t ->
                    val reg = t.reg!!
                    val received = reg.deliveredBatches.get() > t.startBatches
                    val lastNs = reg.lastBatchAtNs.get()
                    received && lastNs > 0L && (nowNs - lastNs) >= quietNs
                }
                if (allQuiet) break

                val waitSliceMs = if (anyReceived) minOf(remainingMs, quietWindowMs.coerceAtLeast(1L)) else remainingMs
                val signal = CompletableDeferred<Unit>()
                val countsBefore = LongArray(activeTracked.size)
                for (i in activeTracked.indices) {
                    val reg = activeTracked[i].reg!!
                    countsBefore[i] = reg.deliveredBatches.get()
                    reg.batchSignal = signal
                }
                val changedImmediately = activeTracked.indices.any { i ->
                    activeTracked[i].reg!!.deliveredBatches.get() != countsBefore[i]
                }
                if (!changedImmediately) {
                    withTimeoutOrNull(waitSliceMs) { signal.await() }
                }
                for (t in activeTracked) {
                    if (t.reg?.batchSignal === signal) t.reg.batchSignal = null
                }
                drainInbox()
            }
        }

        // Send $/cancel on the wire while local registrations are STILL present so any frame
        // emitted before the core observes $/cancel is still delivered and not dropped.
        for (t in tracked) {
            notify(method = "$/cancel", params = buildJsonObject { put("sub", t.handle.subId) })
        }

        // Unregister strictly AFTER every frame already in inbox has been processed on the frame loop.
        for (t in tracked) {
            val reg = t.reg
            if (reg != null) {
                val done = CompletableDeferred<Unit>()
                if (!closed.get() && inbox.trySend(InboxItem.UnregisterStream(t.subKey, reg, done)).isSuccess) {
                    done.await()
                } else {
                    streams.remove(t.subKey, reg)
                    reg.active.set(false)
                }
            }
        }

        val results = LinkedHashMap<StreamHandle, StreamDrainResult>(tracked.size)
        for (t in tracked) {
            val reg = t.reg
            if (reg == null) {
                results[t.handle] = StreamDrainResult(
                    flushSent = false,
                    batchesReceived = 0L,
                    timedOutWhileActive = false,
                    drainedCleanly = true,
                )
            } else {
                val received = (reg.deliveredBatches.get() - t.startBatches).coerceAtLeast(0L)
                results[t.handle] = StreamDrainResult(
                    flushSent = t.flushSent,
                    batchesReceived = received,
                    timedOutWhileActive = t.timedOutWhileActive,
                    drainedCleanly = t.flushSent && !t.timedOutWhileActive,
                )
            }
        }
        return results
    }

    private fun cancelStream(sub: JsonElement) {
        streams.remove(subKeyOf(sub))?.active?.set(false)
        notify(method = "$/cancel", params = buildJsonObject { put("sub", sub) })
    }

    fun sendCredit(sub: JsonElement, count: Int = 1): Boolean =
        notify(
            method = "$/credit",
            params = buildJsonObject {
                put("sub", sub)
                put("n", count)
            },
        )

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
                    reg.lastBatchAtNs.set(System.nanoTime())
                    reg.deliveredBatches.incrementAndGet()
                    reg.batchSignal?.complete(Unit)
                    // Replenish 1 batch credit immediately after consumption, unless draining for cancel.
                    if (!reg.draining.get() && reg.active.get()) {
                        sendCredit(sub, 1)
                    }
                }
            }

            "$/resync" -> {
                streams.remove(subKey, reg)
                reg.active.set(false)
                reg.batchSignal?.complete(Unit)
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
