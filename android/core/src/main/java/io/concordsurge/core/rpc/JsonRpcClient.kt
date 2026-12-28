package io.concordsurge.core.rpc

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class RpcException(
    val kind: String?,
    override val message: String,
    val code: Int = -32000,
) : Exception(message)

interface StreamHandle {
    val subId: JsonElement
    fun cancel()
}

private data class StreamRegistration(
    val onEvents: (List<JsonElement>, Int) -> Unit,
    val onResync: () -> Unit,
)

/**
 * Pure-Kotlin JSON-RPC 2.0 client over Concord's callback FFI transport.
 *
 * - Never blocks Concord's worker threads: incoming frames are pushed into an unbounded
 *   channel and processed sequentially on [dispatcher].
 * - Implements full Concord streaming flow control (`$/event`, `$/credit`, `$/resync`, `$/cancel`).
 */
class JsonRpcClient(
    private val transport: ConcordTransport,
    private val clientName: String = "concord-surge-core",
    private val clientVersion: String = "0.1.0",
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val logger: (String) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val nextId = AtomicLong(1L)
    private val sessionId = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
    private val streams = ConcurrentHashMap<String, StreamRegistration>()
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)

    private val receiver = object : ConcordFrameReceiver {
        override fun onFrame(frame: ByteArray): Boolean {
            if (closed.get()) return false
            return inbox.trySend(frame).isSuccess
        }

        override fun onClosed() {
            failAllPending("Concord RPC session closed")
        }
    }

    init {
        scope.launch {
            for (frame in inbox) {
                handleFrame(frame)
            }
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

    fun isOpen(): Boolean = sessionId.get() > 0L && !closed.get()

    suspend fun call(
        method: String,
        params: JsonElement? = null,
        timeoutMs: Long = 30_000L,
    ): JsonElement {
        val sid = sessionId.get()
        if (sid <= 0L || closed.get()) {
            throw RpcException("not_running", "RPC session is not open")
        }
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred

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

        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (t: Throwable) {
            pending.remove(id)
            throw t
        }
    }

    fun notify(method: String, params: JsonElement? = null): Boolean {
        val sid = sessionId.get()
        if (sid <= 0L || closed.get()) return false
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
        val reply = call(method, effectiveParams, timeoutMs).jsonObject
        val sub = reply["sub"] ?: throw RpcException("protocol", "Missing sub in $method reply")
        val subKey = subKeyOf(sub)
        streams[subKey] = StreamRegistration(onEvents = onEvents, onResync = onResync)
        onSnapshot(reply["snapshot"])

        return object : StreamHandle {
            private val cancelled = AtomicBoolean(false)
            override val subId: JsonElement = sub

            override fun cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    streams.remove(subKey)
                    notify(
                        method = "$/cancel",
                        params = buildJsonObject { put("sub", sub) },
                    )
                }
            }
        }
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
        val deferred = pending.remove(id) ?: return
        val error = obj["error"] as? JsonObject
        if (error != null) {
            val code = error["code"]?.jsonPrimitive?.intOrNull ?: -32000
            val message = error["message"]?.jsonPrimitive?.content ?: "RPC error"
            val kind = (error["data"] as? JsonObject)?.get("kind")?.jsonPrimitive?.content
            deferred.completeExceptionally(RpcException(kind = kind, message = message, code = code))
        } else {
            deferred.complete(obj["result"] ?: JsonNull)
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
                val eventsElement = params["events"]
                val eventList: List<JsonElement> = when {
                    eventsElement is JsonArray -> eventsElement.jsonArray
                    params["data"] != null -> listOf(params["data"]!!)
                    else -> emptyList()
                }
                try {
                    reg.onEvents(eventList, dropped)
                } catch (t: Throwable) {
                    logger("Stream consumer error ($subKey): ${t.message}")
                } finally {
                    // Replenish 1 batch credit immediately after consumption.
                    sendCredit(sub, 1)
                }
            }

            "$/resync" -> {
                streams.remove(subKey)
                try {
                    reg.onResync()
                } catch (t: Throwable) {
                    logger("Stream resync handler error ($subKey): ${t.message}")
                }
            }
        }
    }

    private fun failAllPending(reason: String) {
        val entries = pending.entries.toList()
        entries.forEach { (id, deferred) ->
            if (pending.remove(id, deferred)) {
                deferred.completeExceptionally(RpcException("session_closed", reason))
            }
        }
    }

    private fun subKeyOf(sub: JsonElement): String =
        when (sub) {
            is JsonPrimitive -> sub.content
            else -> sub.toString()
        }
}
