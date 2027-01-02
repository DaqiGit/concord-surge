package io.concordsurge.core.controller

import io.concordsurge.shared.model.ControllerAccessMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream

private const val MAX_BODY_BYTES = 16 * 1024 * 1024
private const val MAX_TOTAL_BODY_BYTES = 32L * 1024 * 1024
private const val BODY_READ_CHUNK_BYTES = 8 * 1024
private const val MAX_HEADER_LINE_BYTES = 16 * 1024
private const val MAX_TOTAL_HEADER_BYTES = 64 * 1024
private const val MAX_HEADERS = 128
private const val MAX_CLIENTS = 32
private const val KEEP_ALIVE_HEADROOM = 4
private const val SOCKET_TIMEOUT_MS = 30_000
private const val HEADER_READ_TIMEOUT_MS = 10_000L
private const val BODY_READ_TIMEOUT_MS = 120_000L
private const val KEEP_ALIVE_IDLE_TIMEOUT_MS = 60_000L
private const val MAX_KEEP_ALIVE_REQUESTS = 1_000
private const val GZIP_MIN_BYTES = 512
private const val ERROR_DRAIN_MAX_BYTES = 64 * 1024
private const val ERROR_DRAIN_TIMEOUT_MS = 500L
private const val ERROR_DRAIN_BUFFER_BYTES = 4 * 1024
private const val ACCEPT_BACKOFF_INITIAL_MS = 50L
private const val ACCEPT_BACKOFF_MAX_MS = 5_000L
private const val ACCEPT_ERROR_LOG_INTERVAL_MS = 30_000L
private const val JSON_TYPE = "application/json; charset=utf-8"
private const val PARSE_ERROR = -32700
private const val INTERNAL_ERROR = -32603

/**
 * Zero-dependency HTTP/1.1 + Streamable HTTP `/mcp` server running inside `:core`.
 * Serves `/api/v1/ping` (unauthenticated), `/api/v1/...` REST tools, and `POST /mcp` JSON-RPC 2.0.
 * Supports HTTP/1.1 Keep-Alive, optional gzip response compression, ETag / `304 Not Modified`
 * for incremental export, cancellable long-polling, access-mode guardrails, auth-before-body-read,
 * and chunked body quotas.
 */
internal class ControllerHttpServer(
    private val bindAddress: String,
    private val port: Int,
    private val token: () -> String,
    private val log: (String) -> Unit,
    private val tools: List<ControllerTool> = controllerTools,
    private val accessMode: () -> ControllerAccessMode = { ControllerAccessMode.FULL_CONTROL },
    private val maxBodyBytes: Int = MAX_BODY_BYTES,
    private val maxTotalBodyBytes: Long = MAX_TOTAL_BODY_BYTES,
    private val maxTotalHeaderBytes: Int = MAX_TOTAL_HEADER_BYTES,
    private val headerReadTimeoutMs: Long = HEADER_READ_TIMEOUT_MS,
    private val bodyReadTimeoutMs: Long = BODY_READ_TIMEOUT_MS,
    private val keepAliveIdleTimeoutMs: Long = KEEP_ALIVE_IDLE_TIMEOUT_MS,
    private val maxKeepAliveRequests: Int = MAX_KEEP_ALIVE_REQUESTS,
    private val acceptBackoffInitialMs: Long = ACCEPT_BACKOFF_INITIAL_MS,
    private val acceptBackoffMaxMs: Long = ACCEPT_BACKOFF_MAX_MS,
    private val acceptErrorLogIntervalMs: Long = ACCEPT_ERROR_LOG_INTERVAL_MS,
    private val serverSocketFactory: (String, Int) -> ServerSocket = { host, p ->
        ServerSocket(p, 50, InetAddress.getByName(host)).apply { reuseAddress = true }
    },
    private val run: suspend (ControllerTool, ControllerArgs) -> JsonElement,
) {
    private val mcp = ControllerMcp(tools, ::runLogged)
    private val running = AtomicBoolean(false)
    private val activeClients = AtomicInteger(0)
    private val activeBodyBytes = AtomicLong(0L)

    @Volatile
    private var serverJob: CompletableJob = SupervisorJob()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    internal val currentBodyBytes: Long
        get() = activeBodyBytes.get()

    private val executor = ThreadPoolExecutor(
        0,
        MAX_CLIENTS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
    ) { task ->
        Thread(task, "concord-controller-http").apply { isDaemon = true }
    }

    val isAlive: Boolean
        get() = running.get() && serverSocket?.isClosed == false && acceptThread?.isAlive == true

    val listeningPort: Int
        get() = serverSocket?.localPort ?: port

    fun start() {
        val socket = serverSocketFactory(bindAddress, port)
        serverSocket = socket
        serverJob = SupervisorJob()
        running.set(true)
        val thread = Thread({ acceptLoop(socket) }, "concord-controller-accept").apply {
            isDaemon = true
        }
        acceptThread = thread
        thread.start()
    }

    fun stop() {
        running.set(false)
        serverJob.cancel()
        val socket = serverSocket
        val thread = acceptThread
        serverSocket = null
        acceptThread = null
        runCatching { socket?.close() }
        thread?.interrupt()
        executor.shutdownNow()
    }

    private fun acceptLoop(server: ServerSocket) {
        var consecutiveErrors = 0
        var suppressedLogs = 0
        var lastLogNs = 0L
        val logIntervalNs = TimeUnit.MILLISECONDS.toNanos(acceptErrorLogIntervalMs.coerceAtLeast(0L))
        try {
            while (running.get() && !server.isClosed) {
                val client = try {
                    val accepted = server.accept()
                    if (consecutiveErrors > 0) {
                        log("accept recovered after $consecutiveErrors errors")
                        consecutiveErrors = 0
                        suppressedLogs = 0
                        lastLogNs = 0L
                    }
                    accepted
                } catch (e: IOException) {
                    if (!running.get() || isFatalAcceptError(server, e)) {
                        if (running.get()) {
                            log("accept stopped on invalid listening socket: ${e.message}")
                        }
                        break
                    }
                    consecutiveErrors++
                    val nowNs = System.nanoTime()
                    if (consecutiveErrors == 1 || nowNs - lastLogNs >= logIntervalNs) {
                        val suffix = if (suppressedLogs > 0) " (suppressed $suppressedLogs)" else ""
                        log("accept failed (#$consecutiveErrors)$suffix: ${e.message}")
                        lastLogNs = nowNs
                        suppressedLogs = 0
                    } else {
                        suppressedLogs++
                    }
                    val shift = (consecutiveErrors - 1).coerceAtMost(10)
                    val delayMs = (acceptBackoffInitialMs shl shift).coerceAtMost(acceptBackoffMaxMs)
                    try {
                        Thread.sleep(delayMs)
                    } catch (_: InterruptedException) {
                        if (!running.get()) break
                    }
                    continue
                }
                try {
                    executor.execute { handleConnection(client) }
                } catch (_: RejectedExecutionException) {
                    runCatching { client.close() }
                }
            }
        } finally {
            if (serverSocket === server) {
                running.set(false)
                runCatching { server.close() }
            }
        }
    }

    private fun isFatalAcceptError(server: ServerSocket, error: IOException): Boolean {
        if (server.isClosed || !server.isBound) return true
        val msg = error.message?.lowercase().orEmpty()
        return "socket closed" in msg || "bad file descriptor" in msg || "ebadf" in msg
    }

    private inner class BodyQuotaLease : AutoCloseable {
        private var reserved = 0L

        fun tryAcquire(bytes: Long): Boolean {
            if (bytes <= 0L) return true
            if (!tryReserveBodyQuota(bytes)) return false
            reserved += bytes
            return true
        }

        override fun close() {
            val toRelease = reserved
            if (toRelease > 0L) {
                reserved = 0L
                activeBodyBytes.addAndGet(-toRelease)
            }
        }
    }

    private fun tryReserveBodyQuota(bytes: Long): Boolean {
        while (true) {
            val current = activeBodyBytes.get()
            val next = current + bytes
            if (next > maxTotalBodyBytes) return false
            if (activeBodyBytes.compareAndSet(current, next)) return true
        }
    }

    private fun handleConnection(socket: Socket) {
        activeClients.incrementAndGet()
        try {
            socket.use { conn ->
                runCatching { conn.tcpNoDelay = true }
                val input = BufferedInputStream(conn.getInputStream(), 8192)
                val output = conn.getOutputStream()
                var requestsServed = 0

                while (running.get()) {
                    val isKeepAliveFollowUp = requestsServed > 0
                    var bodyConsumed = false
                    var shouldDrainAfterError = false
                    var keepAlive = false
                    var acceptGzip = false

                    val continueLoop = BodyQuotaLease().use { lease ->
                        try {
                            val head = readRequestHead(conn, input, isKeepAliveFollowUp) ?: return@use false
                            conn.soTimeout = SOCKET_TIMEOUT_MS
                            val clientWantsKeepAlive = wantsKeepAlive(head.httpVersion, head.header("connection"))
                            acceptGzip = acceptsGzip(head.header("accept-encoding"))

                            val response = if (head.path == "/api/v1/ping" && head.method == "GET") {
                                val hasBodyOrTe = head.header("transfer-encoding") != null ||
                                    (head.header("content-length")?.toLongOrNull() ?: 0L) > 0L
                                if (hasBodyOrTe) {
                                    shouldDrainAfterError = true
                                } else {
                                    bodyConsumed = true
                                }
                                pingResponse()
                            } else {
                                if (!isAuthorized(head.header("authorization"), head.header("x-key"), token())) {
                                    throw ControllerException(401, "unauthorized", "Invalid or missing controller token")
                                }
                                val body = readRequestBody(conn, input, head, lease)
                                conn.soTimeout = SOCKET_TIMEOUT_MS
                                bodyConsumed = true
                                val request = HttpRequest(
                                    method = head.method,
                                    path = head.path,
                                    query = head.query,
                                    headers = head.headers,
                                    body = body,
                                )
                                try {
                                    routeAuthorized(request)
                                } catch (error: ControllerException) {
                                    rejected(error)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Exception) {
                                    log("${request.path} failed: $error")
                                    rejected(internalError(error))
                                }
                            }

                            val nextServed = requestsServed + 1
                            keepAlive = running.get() &&
                                clientWantsKeepAlive &&
                                bodyConsumed &&
                                !shouldDrainAfterError &&
                                nextServed < maxKeepAliveRequests &&
                                activeClients.get() <= (MAX_CLIENTS - KEEP_ALIVE_HEADROOM)

                            writeResponse(
                                output = output,
                                response = response,
                                keepAlive = keepAlive,
                                remainingKeepAlive = (maxKeepAliveRequests - nextServed).coerceAtLeast(1),
                                acceptGzip = acceptGzip,
                            )
                            requestsServed = nextServed
                            keepAlive
                        } catch (error: ControllerException) {
                            runCatching {
                                writeResponse(
                                    output = output,
                                    response = rejected(error),
                                    keepAlive = false,
                                    remainingKeepAlive = 0,
                                    acceptGzip = acceptGzip,
                                )
                            }
                            if (!bodyConsumed) shouldDrainAfterError = true
                            false
                        } catch (_: CancellationException) {
                            false
                        } catch (_: SocketTimeoutException) {
                            runCatching {
                                writeResponse(
                                    output = output,
                                    response = rejected(
                                        ControllerException(408, "request_timeout", "Timed out reading HTTP request"),
                                    ),
                                    keepAlive = false,
                                    remainingKeepAlive = 0,
                                    acceptGzip = false,
                                )
                            }
                            false
                        } catch (_: EOFException) {
                            false
                        } catch (_: SocketException) {
                            false
                        } catch (error: Exception) {
                            log("connection error: ${error.message}")
                            runCatching {
                                writeResponse(
                                    output = output,
                                    response = rejected(internalError(error)),
                                    keepAlive = false,
                                    remainingKeepAlive = 0,
                                    acceptGzip = false,
                                )
                            }
                            false
                        }
                    }

                    if (shouldDrainAfterError) {
                        gracefulCloseAfterEarlyResponse(conn, input)
                        break
                    }
                    if (!continueLoop) break
                }
            }
        } finally {
            activeClients.decrementAndGet()
        }
    }

    private fun gracefulCloseAfterEarlyResponse(conn: Socket, input: BufferedInputStream) {
        runCatching { conn.shutdownOutput() }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ERROR_DRAIN_TIMEOUT_MS)
        val discard = ByteArray(ERROR_DRAIN_BUFFER_BYTES)
        var drained = 0
        while (drained < ERROR_DRAIN_MAX_BYTES) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs <= 0L) break
            try {
                conn.soTimeout = remainingMs.coerceIn(1L, ERROR_DRAIN_TIMEOUT_MS).toInt()
                val toRead = minOf(discard.size, ERROR_DRAIN_MAX_BYTES - drained)
                val n = input.read(discard, 0, toRead)
                if (n < 0) break
                drained += n
            } catch (_: IOException) {
                break
            }
        }
    }

    private data class HttpRequestHead(
        val method: String,
        val path: String,
        val httpVersion: String,
        val query: JsonObject,
        val headers: Map<String, String>,
    ) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val query: JsonObject,
        val headers: Map<String, String>,
        val body: String,
    ) {
        fun header(name: String): String? = headers[name.lowercase()]

        fun jsonBody(): JsonObject {
            if (body.isBlank()) return JsonObject(emptyMap())
            return try {
                controllerJson.parseToJsonElement(body) as? JsonObject
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } ?: throw ControllerException(400, "invalid_json", "The body must be a JSON object")
        }
    }

    private data class HttpResponse(
        val status: Int,
        val contentType: String?,
        val body: ByteArray,
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private fun readRequestHead(
        conn: Socket,
        input: BufferedInputStream,
        isKeepAliveFollowUp: Boolean,
    ): HttpRequestHead? {
        val totalHeaderBytes = IntArray(1)
        val firstTimeoutMs = if (isKeepAliveFollowUp) keepAliveIdleTimeoutMs else headerReadTimeoutMs
        conn.soTimeout = firstTimeoutMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        val firstByte = try {
            input.read()
        } catch (e: SocketTimeoutException) {
            if (isKeepAliveFollowUp) return null
            throw e
        }
        if (firstByte == -1) return null

        val headerDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(headerReadTimeoutMs.coerceAtLeast(1L))
        val requestLine = readLineCrlf(conn, input, headerDeadlineNs, totalHeaderBytes, initialByte = firstByte)
            ?: return null
        if (requestLine.isEmpty()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) throw ControllerException(400, "bad_request", "Malformed HTTP request line")
        val method = parts[0].uppercase()
        val rawTarget = parts[1]
        val httpVersion = parts.getOrNull(2)?.uppercase() ?: "HTTP/1.0"
        val qIdx = rawTarget.indexOf('?')
        val rawPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val rawQuery = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
        val path = rawPath.trimEnd('/').ifEmpty { "/" }

        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val line = readLineCrlf(conn, input, headerDeadlineNs, totalHeaderBytes) ?: break
            if (line.isEmpty()) break
            if (++count > MAX_HEADERS) throw ControllerException(431, "headers_too_large", "Too many HTTP headers")
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            if (name == "content-length" && headers.containsKey(name) && headers[name] != value) {
                throw ControllerException(400, "bad_request", "Conflicting Content-Length headers")
            }
            if ((name == "connection" || name == "accept-encoding" || name == "if-none-match") &&
                headers.containsKey(name)
            ) {
                headers[name] = "${headers[name]}, $value"
            } else {
                headers[name] = value
            }
        }

        return HttpRequestHead(
            method = method,
            path = path,
            httpVersion = httpVersion,
            query = parseQuery(rawQuery),
            headers = headers,
        )
    }

    private fun readRequestBody(
        conn: Socket,
        input: BufferedInputStream,
        head: HttpRequestHead,
        lease: BodyQuotaLease,
    ): String {
        if (head.header("transfer-encoding") != null) {
            throw ControllerException(411, "length_required", "Send the body with a Content-Length")
        }
        val contentLengthHeader = head.header("content-length")
        val length = if (contentLengthHeader == null) {
            0L
        } else {
            val parsed = contentLengthHeader.toLongOrNull()
            if (parsed == null) {
                if (contentLengthHeader.isNotEmpty() && contentLengthHeader.all { it.isDigit() }) {
                    throw ControllerException(413, "payload_too_large", "The body is over $maxBodyBytes bytes")
                }
                throw ControllerException(400, "bad_request", "Invalid Content-Length header")
            }
            if (parsed < 0L) {
                throw ControllerException(400, "bad_request", "Invalid Content-Length header")
            }
            parsed
        }
        if (length > maxBodyBytes) {
            throw ControllerException(413, "payload_too_large", "The body is over $maxBodyBytes bytes")
        }
        if (length == 0L) return ""

        val bodyDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(bodyReadTimeoutMs.coerceAtLeast(1L))
        val chunks = ArrayList<ByteArray?>()
        var currentChunk: ByteArray? = null
        var currentOffset = 0
        var remaining = length
        var totalRead = 0
        while (remaining > 0L) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(bodyDeadlineNs - System.nanoTime())
            if (remainingMs <= 0L) {
                throw SocketTimeoutException("Timed out reading HTTP request body")
            }
            conn.soTimeout = minOf(SOCKET_TIMEOUT_MS.toLong(), remainingMs).coerceAtLeast(1L).toInt()

            var chunk = currentChunk
            if (chunk == null) {
                val chunkCapacity = minOf(remaining, BODY_READ_CHUNK_BYTES.toLong()).toInt()
                if (!lease.tryAcquire(chunkCapacity.toLong())) {
                    throw ControllerException(
                        503,
                        "body_memory_limit_exceeded",
                        "Concurrent request body memory limit exceeded",
                    )
                }
                chunk = ByteArray(chunkCapacity)
                currentChunk = chunk
                currentOffset = 0
            }

            val n = input.read(chunk, currentOffset, chunk.size - currentOffset)
            if (n < 0) throw EOFException("The body ended early")
            if (n == 0) continue
            currentOffset += n
            remaining -= n
            totalRead += n
            if (currentOffset == chunk.size) {
                chunks.add(chunk)
                currentChunk = null
                currentOffset = 0
            }
        }
        if (currentChunk != null && currentOffset > 0) {
            chunks.add(currentChunk)
            currentChunk = null
        }
        if (chunks.isEmpty()) return ""
        if (chunks.size == 1) {
            val only = chunks[0]!!
            chunks[0] = null
            chunks.clear()
            return String(only, 0, totalRead, Charsets.UTF_8)
        }
        return decodeUtf8ChunksAndRelease(chunks, totalRead)
    }

    private fun decodeUtf8ChunksAndRelease(chunks: ArrayList<ByteArray?>, totalRead: Int): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val sb = StringBuilder(totalRead)
        val outBuf = CharBuffer.allocate(BODY_READ_CHUNK_BYTES)
        var carry = ByteArray(0)
        for (i in chunks.indices) {
            val raw = chunks[i] ?: continue
            // Release each chunk reference immediately so it can be reclaimed during decoding.
            chunks[i] = null
            val isLast = (i == chunks.lastIndex)
            val inBuf = if (carry.isEmpty()) {
                ByteBuffer.wrap(raw)
            } else {
                val merged = ByteArray(carry.size + raw.size)
                System.arraycopy(carry, 0, merged, 0, carry.size)
                System.arraycopy(raw, 0, merged, carry.size, raw.size)
                carry = ByteArray(0)
                ByteBuffer.wrap(merged)
            }
            while (true) {
                outBuf.clear()
                val res = decoder.decode(inBuf, outBuf, isLast)
                outBuf.flip()
                if (outBuf.hasRemaining()) sb.append(outBuf)
                if (res.isOverflow) continue
                break
            }
            if (isLast) {
                while (true) {
                    outBuf.clear()
                    val res = decoder.flush(outBuf)
                    outBuf.flip()
                    if (outBuf.hasRemaining()) sb.append(outBuf)
                    if (res.isOverflow) continue
                    break
                }
            } else if (inBuf.hasRemaining()) {
                carry = ByteArray(inBuf.remaining())
                inBuf.get(carry)
            }
        }
        chunks.clear()
        return sb.toString()
    }

    private fun readLineCrlf(
        conn: Socket,
        input: BufferedInputStream,
        deadlineNs: Long,
        totalHeaderBytes: IntArray,
        initialByte: Int = -2,
    ): String? {
        val out = ByteArrayOutputStream(128)
        var pendingFirst = initialByte
        while (true) {
            val b = if (pendingFirst != -2) {
                val v = pendingFirst
                pendingFirst = -2
                v
            } else {
                if (input.available() == 0) {
                    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                    if (remainingMs <= 0L) {
                        throw SocketTimeoutException("Timed out reading HTTP request headers")
                    }
                    conn.soTimeout = remainingMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                }
                input.read()
            }
            if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
            if (++totalHeaderBytes[0] > maxTotalHeaderBytes) {
                throw ControllerException(431, "headers_too_large", "HTTP headers exceed $maxTotalHeaderBytes bytes")
            }
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            if (out.size() >= MAX_HEADER_LINE_BYTES) {
                throw ControllerException(431, "headers_too_large", "Header line too long")
            }
            out.write(b)
        }
    }

    private fun parseQuery(raw: String): JsonObject {
        if (raw.isEmpty()) return JsonObject(emptyMap())
        val map = LinkedHashMap<String, JsonElement>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = urlDecode(if (eq >= 0) pair.substring(0, eq) else pair)
            val value = if (eq >= 0) urlDecode(pair.substring(eq + 1)) else ""
            if (key.isNotEmpty() && !map.containsKey(key)) {
                map[key] = JsonPrimitive(value)
            }
        }
        return JsonObject(map)
    }

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun pingResponse(): HttpResponse = succeeded(
        jsonOf(
            "service" to "concord-surge-mcp",
            "version" to CONTROLLER_VERSION,
            "authRequired" to true,
        ),
    )

    private fun routeAuthorized(request: HttpRequest): HttpResponse {
        val path = request.path
        if (path == "/mcp") return serveMcp(request)

        val matching = tools.filter { it.path == path }
        if (matching.isEmpty()) throw ControllerException(404, "unknown_endpoint", "No such endpoint: $path")
        val tool = matching.find { it.method == request.method }
            ?: return rejected(
                ControllerException(405, "method_not_allowed", "$path does not take ${request.method}"),
                extraHeaders = mapOf("Allow" to matching.joinToString { it.method }),
            )
        val arguments = if (tool.method == "GET") request.query else request.jsonBody()
        val data = runCancellable { runLogged(tool, restArguments(arguments)) }

        if (tool.name == "export_connections") {
            val obj = data as? JsonObject
            val instanceId = obj?.text("instanceId")
            val nextCursor = (obj?.get("nextCursor") as? JsonPrimitive)?.longOrNull
            if (instanceId != null && nextCursor != null) {
                val etag = "\"$instanceId:$nextCursor\""
                val connections = obj.arrayAt("connections")
                val gap = obj.flag("gap") == true
                val hasMore = obj.flag("hasMore") == true
                if (connections != null && connections.isEmpty() && !gap && !hasMore &&
                    matchesIfNoneMatch(request.header("if-none-match"), etag)
                ) {
                    return HttpResponse(
                        status = 304,
                        contentType = null,
                        body = ByteArray(0),
                        extraHeaders = mapOf("ETag" to etag),
                    )
                }
                return succeeded(data, extraHeaders = mapOf("ETag" to etag))
            }
        }
        return succeeded(data)
    }

    private fun serveMcp(request: HttpRequest): HttpResponse {
        if (request.method != "POST") {
            return rejected(
                ControllerException(405, "method_not_allowed", "/mcp takes POST only"),
                extraHeaders = mapOf("Allow" to "POST"),
            )
        }
        val message = try {
            controllerJson.parseToJsonElement(request.body)
        } catch (_: Exception) {
            return jsonResponse(400, mcpFailure(JsonNull, PARSE_ERROR, "The body is not JSON"))
        }
        val answer = try {
            runCancellable { mcp.answer(message) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log("/mcp failed: $error")
            mcpFailure((message as? JsonObject)?.get("id") ?: JsonNull, INTERNAL_ERROR, error.toString())
        }
        return if (answer == null) {
            HttpResponse(202, JSON_TYPE, ByteArray(0))
        } else {
            jsonResponse(200, answer)
        }
    }

    private fun <T> runCancellable(block: suspend () -> T): T = runBlocking {
        val currentJob = coroutineContext[Job]!!
        val parent = serverJob
        val handle = parent.invokeOnCompletion {
            currentJob.cancel(CancellationException("ControllerHttpServer stopped"))
        }
        try {
            if (!running.get()) {
                throw CancellationException("ControllerHttpServer stopped")
            }
            block()
        } finally {
            handle.dispose()
        }
    }

    private suspend fun runLogged(tool: ControllerTool, arguments: ControllerArgs): JsonElement {
        if (accessMode() == ControllerAccessMode.READ_ONLY && tool.access == ControllerAccessMode.FULL_CONTROL) {
            throw ControllerException(
                403,
                "forbidden",
                "当前远程控制器处于只读模式，请在应用内切换为「完全控制」后重试",
            )
        }
        return try {
            run(tool, arguments)
        } catch (error: ControllerException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log("${tool.name} failed: ${error.javaClass.simpleName}")
            throw internalError(error)
        }
    }

    private fun internalError(error: Exception): ControllerException =
        ControllerException(500, "internal_error", error.message ?: error.toString())

    private fun succeeded(
        data: JsonElement,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpResponse =
        jsonResponse(200, jsonOf("ok" to true, "data" to data), extraHeaders)

    private fun rejected(
        error: ControllerException,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpResponse =
        jsonResponse(error.status, jsonOf("ok" to false, "error" to error.toJson()), extraHeaders)

    private fun jsonResponse(
        status: Int,
        body: JsonElement,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpResponse = HttpResponse(
        status = status,
        contentType = JSON_TYPE,
        body = controllerJson.encodeToString(JsonElement.serializer(), body).toByteArray(Charsets.UTF_8),
        extraHeaders = extraHeaders,
    )

    private fun writeResponse(
        output: OutputStream,
        response: HttpResponse,
        keepAlive: Boolean,
        remainingKeepAlive: Int,
        acceptGzip: Boolean,
    ) {
        val isBodyless = response.status == 304 || response.status == 204
        var payload = if (isBodyless) ByteArray(0) else response.body
        var gzipped = false
        if (!isBodyless && response.status != 202 && acceptGzip && payload.size >= GZIP_MIN_BYTES) {
            val compressed = gzipBytes(payload)
            if (compressed.size < payload.size) {
                payload = compressed
                gzipped = true
            }
        }
        val header = buildString {
            append("HTTP/1.1 ").append(response.status).append(' ').append(reasonPhrase(response.status)).append("\r\n")
            if (!isBodyless) {
                response.contentType?.let { append("Content-Type: ").append(it).append("\r\n") }
                append("Content-Length: ").append(payload.size).append("\r\n")
            }
            if (gzipped) {
                append("Content-Encoding: gzip\r\n")
                append("Vary: Accept-Encoding\r\n")
            }
            append("Cache-Control: no-store\r\n")
            if (keepAlive) {
                append("Connection: keep-alive\r\n")
                val timeoutSec = (keepAliveIdleTimeoutMs / 1000L).coerceAtLeast(1L)
                append("Keep-Alive: timeout=").append(timeoutSec)
                    .append(", max=").append(remainingKeepAlive.coerceAtLeast(1)).append("\r\n")
            } else {
                append("Connection: close\r\n")
            }
            response.extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (payload.isNotEmpty()) output.write(payload)
        output.flush()
    }

    private fun gzipBytes(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(minOf(raw.size, 8192))
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        204 -> "No Content"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        408 -> "Request Timeout"
        409 -> "Conflict"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "Error"
    }
}

internal fun isAuthorized(authorization: String?, key: String?, token: String): Boolean {
    if (token.isEmpty()) return false
    val bearer = authorization
        ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
        ?.substring("Bearer ".length)
        ?.trim()
    return listOfNotNull(bearer, key?.trim())
        .any { MessageDigest.isEqual(it.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8)) }
}

internal fun wantsKeepAlive(httpVersion: String, connectionHeader: String?): Boolean {
    val tokens = connectionHeader
        ?.split(',')
        ?.map { it.trim().lowercase() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
    if ("close" in tokens) return false
    if (httpVersion.equals("HTTP/1.1", ignoreCase = true)) return true
    if (httpVersion.equals("HTTP/1.0", ignoreCase = true)) return "keep-alive" in tokens
    return false
}

internal fun acceptsGzip(acceptEncoding: String?): Boolean {
    if (acceptEncoding.isNullOrBlank()) return false
    for (part in acceptEncoding.split(',')) {
        val segments = part.split(';')
        val name = segments.firstOrNull()?.trim()?.lowercase().orEmpty()
        if (name != "gzip" && name != "x-gzip") continue
        var q = 1.0
        for (i in 1 until segments.size) {
            val param = segments[i].trim()
            if (param.startsWith("q=", ignoreCase = true)) {
                q = param.substring(2).trim().toDoubleOrNull() ?: 0.0
            }
        }
        if (q > 0.0) return true
    }
    return false
}

internal fun matchesIfNoneMatch(ifNoneMatch: String?, etag: String): Boolean {
    if (ifNoneMatch.isNullOrBlank()) return false
    val normalizedTarget = stripWeakPrefix(etag.trim())
    for (rawToken in ifNoneMatch.split(',')) {
        val token = rawToken.trim()
        if (token.isEmpty()) continue
        if (token == "*") return true
        if (stripWeakPrefix(token) == normalizedTarget) return true
    }
    return false
}

private fun stripWeakPrefix(etag: String): String =
    if (etag.startsWith("W/", ignoreCase = true)) etag.substring(2).trim() else etag
