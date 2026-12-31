package io.concordsurge.core.controller

import io.concordsurge.shared.model.ControllerAccessMode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val MAX_BODY_BYTES = 16 * 1024 * 1024
private const val MAX_HEADER_LINE_BYTES = 16 * 1024
private const val MAX_HEADERS = 128
private const val MAX_CLIENTS = 32
private const val SOCKET_TIMEOUT_MS = 30_000
private const val JSON_TYPE = "application/json; charset=utf-8"
private const val PARSE_ERROR = -32700
private const val INTERNAL_ERROR = -32603

/**
 * Zero-dependency HTTP/1.1 + Streamable HTTP `/mcp` server running inside `:core`.
 * Serves `/api/v1/ping` (unauthenticated), `/api/v1/...` REST tools, and `POST /mcp` JSON-RPC 2.0.
 */
internal class ControllerHttpServer(
    private val bindAddress: String,
    private val port: Int,
    private val token: () -> String,
    private val log: (String) -> Unit,
    private val tools: List<ControllerTool> = controllerTools,
    private val accessMode: () -> ControllerAccessMode = { ControllerAccessMode.FULL_CONTROL },
    private val run: suspend (ControllerTool, ControllerArgs) -> JsonElement,
) {
    private val mcp = ControllerMcp(tools, ::runLogged)
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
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
        get() = running.get() && serverSocket?.isClosed == false

    val listeningPort: Int
        get() = serverSocket?.localPort ?: port

    fun start() {
        val socket = ServerSocket(port, 50, InetAddress.getByName(bindAddress)).apply {
            reuseAddress = true
        }
        serverSocket = socket
        running.set(true)
        acceptThread = Thread({ acceptLoop(socket) }, "concord-controller-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        executor.shutdownNow()
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get() && !server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: SocketException) {
                break
            } catch (e: IOException) {
                if (running.get()) log("accept failed: ${e.message}")
                break
            }
            try {
                executor.execute { handleConnection(client) }
            } catch (_: RejectedExecutionException) {
                runCatching { client.close() }
            }
        }
    }

    private fun handleConnection(socket: Socket) {
        socket.use { conn ->
            conn.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(conn.getInputStream(), 8192)
            val output = conn.getOutputStream()
            try {
                val request = readRequest(input) ?: return
                val response = try {
                    route(request)
                } catch (error: ControllerException) {
                    rejected(error)
                } catch (error: Exception) {
                    log("${request.path} failed: $error")
                    rejected(internalError(error))
                }
                writeResponse(output, response)
            } catch (error: ControllerException) {
                runCatching { writeResponse(output, rejected(error)) }
            } catch (_: EOFException) {
                // Client disconnected before finishing request.
            } catch (_: SocketException) {
                // Socket closed or timed out.
            } catch (error: Exception) {
                log("connection error: ${error.message}")
                runCatching { writeResponse(output, rejected(internalError(error))) }
            }
        }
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
        val contentType: String,
        val body: ByteArray,
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private fun readRequest(input: BufferedInputStream): HttpRequest? {
        val requestLine = readLineCrlf(input) ?: return null
        if (requestLine.isEmpty()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) throw ControllerException(400, "bad_request", "Malformed HTTP request line")
        val method = parts[0].uppercase()
        val rawTarget = parts[1]
        val qIdx = rawTarget.indexOf('?')
        val rawPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val rawQuery = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
        val path = rawPath.trimEnd('/').ifEmpty { "/" }

        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val line = readLineCrlf(input) ?: break
            if (line.isEmpty()) break
            if (++count > MAX_HEADERS) throw ControllerException(431, "headers_too_large", "Too many HTTP headers")
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers[name] = value
        }

        if (headers["transfer-encoding"] != null) {
            throw ControllerException(411, "length_required", "Send the body with a Content-Length")
        }
        val length = headers["content-length"]?.toLongOrNull() ?: 0L
        if (length !in 0L..MAX_BODY_BYTES) {
            throw ControllerException(413, "payload_too_large", "The body is over $MAX_BODY_BYTES bytes")
        }
        val bodyBytes = ByteArray(length.toInt())
        var read = 0
        while (read < bodyBytes.size) {
            val n = input.read(bodyBytes, read, bodyBytes.size - read)
            if (n < 0) throw EOFException("The body ended early")
            read += n
        }
        return HttpRequest(
            method = method,
            path = path,
            query = parseQuery(rawQuery),
            headers = headers,
            body = bodyBytes.toString(Charsets.UTF_8),
        )
    }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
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

    private fun route(request: HttpRequest): HttpResponse {
        val path = request.path
        if (path == "/api/v1/ping" && request.method == "GET") {
            return succeeded(
                jsonOf(
                    "service" to "concord-surge-mcp",
                    "version" to CONTROLLER_VERSION,
                    "authRequired" to true,
                ),
            )
        }
        if (!isAuthorized(request.header("authorization"), request.header("x-key"), token())) {
            throw ControllerException(401, "unauthorized", "Invalid or missing controller token")
        }
        if (path == "/mcp") return serveMcp(request)

        val matching = tools.filter { it.path == path }
        if (matching.isEmpty()) throw ControllerException(404, "unknown_endpoint", "No such endpoint: $path")
        val tool = matching.find { it.method == request.method }
            ?: return rejected(
                ControllerException(405, "method_not_allowed", "$path does not take ${request.method}"),
                extraHeaders = mapOf("Allow" to matching.joinToString { it.method }),
            )
        val arguments = if (tool.method == "GET") request.query else request.jsonBody()
        return succeeded(runBlocking { runLogged(tool, restArguments(arguments)) })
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
            runBlocking { mcp.answer(message) }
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
        } catch (error: Exception) {
            log("${tool.name} failed: ${error.javaClass.simpleName}")
            throw internalError(error)
        }
    }

    private fun internalError(error: Exception): ControllerException =
        ControllerException(500, "internal_error", error.message ?: error.toString())

    private fun succeeded(data: JsonElement): HttpResponse =
        jsonResponse(200, jsonOf("ok" to true, "data" to data))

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

    private fun writeResponse(output: OutputStream, response: HttpResponse) {
        val header = buildString {
            append("HTTP/1.1 ").append(response.status).append(' ').append(reasonPhrase(response.status)).append("\r\n")
            append("Content-Type: ").append(response.contentType).append("\r\n")
            append("Content-Length: ").append(response.body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            response.extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (response.body.isNotEmpty()) output.write(response.body)
        output.flush()
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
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
