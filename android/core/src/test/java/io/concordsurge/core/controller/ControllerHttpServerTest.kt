package io.concordsurge.core.controller

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ControllerHttpServerTest {
    private val token = "0123456789abcdef0123456789abcdef"
    private lateinit var server: ControllerHttpServer
    private var lastTool: String? = null
    private var lastArgs: JsonObject? = null

    @Before
    fun setUp() {
        server = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            run = { tool, args ->
                lastTool = tool.name
                lastArgs = args.json
                when (tool.name) {
                    "switch_profile" -> throw notFound("profile", args.required("id"))
                    "reload_profile" -> throw RuntimeException("boom")
                    else -> jsonOf("tool" to tool.name, "args" to args.json)
                }
            },
        )
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private data class Reply(val status: Int, val body: String, val allow: String?) {
        fun json(): JsonObject = controllerJson.parseToJsonElement(body).jsonObject
    }

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = mapOf("Authorization" to "Bearer $token"),
    ): Reply {
        val conn = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (body != null) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(bytes) }
        }
        val status = conn.responseCode
        val stream = if (status < 400) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        return Reply(status, text, conn.getHeaderField("Allow"))
    }

    @Test
    fun pingIsUnauthenticatedAndReportsService() {
        val ping = request("GET", "/api/v1/ping", headers = emptyMap())
        assertEquals(200, ping.status)
        val data = ping.json().objectAt("data")!!
        assertEquals("concord-surge-mcp", data.text("service"))
        assertEquals(true, data.flag("authRequired"))
    }

    @Test
    fun authRejectsMissingAndWrongTokensAndAcceptsBearerOrXKey() {
        assertEquals(401, request("GET", "/api/v1/status", headers = emptyMap()).status)
        assertEquals(401, request("GET", "/api/v1/status", headers = mapOf("X-Key" to "wrong")).status)
        assertEquals(401, request("POST", "/mcp", "{}", headers = emptyMap()).status)

        assertEquals(200, request("GET", "/api/v1/status").status)
        assertEquals(200, request("GET", "/api/v1/status", headers = mapOf("X-Key" to token)).status)
    }

    @Test
    fun restParsesQueryAndUtf8JsonBodyAndErrors() {
        val query = request("GET", "/api/v1/profiles/section?section=proxy-groups&offsetLine=5")
        assertEquals(200, query.status)
        assertEquals("get_profile_section", lastTool)
        assertEquals("proxy-groups", lastArgs?.text("section"))
        assertEquals("5", lastArgs?.text("offsetLine"))

        val utf8 = request("POST", "/api/v1/profiles/section", """{"section":"rules","content":"香港 🇭🇰"}""")
        assertEquals(200, utf8.status)
        assertEquals("香港 🇭🇰", lastArgs?.text("content"))

        assertEquals(404, request("POST", "/api/v1/profiles/select", """{"id":"missing"}""").status)
        assertEquals(500, request("POST", "/api/v1/profiles/reload", "{}").status)
        assertEquals(400, request("POST", "/api/v1/mode", "[1]").status)
        val wrongMethod = request("DELETE", "/api/v1/status")
        assertEquals(405, wrongMethod.status)
        assertTrue(wrongMethod.allow?.contains("GET") == true)
        assertEquals(404, request("GET", "/api/v1/does-not-exist").status)
    }

    @Test
    fun mcpInitializeToolsListCallNotificationAndErrors() {
        assertEquals(405, request("GET", "/mcp").status)

        val init = request(
            "POST",
            "/mcp",
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
        )
        assertEquals(200, init.status)
        val initRes = init.json().objectAt("result")!!
        assertEquals("2025-03-26", initRes.text("protocolVersion"))
        assertEquals("concord-surge-mcp", initRes.objectAt("serverInfo")?.text("name"))

        val notify = request("POST", "/mcp", """{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        assertEquals(202, notify.status)
        assertEquals("", notify.body)

        val list = request("POST", "/mcp", """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        assertEquals(200, list.status)
        val tools = list.json().objectAt("result")?.arrayAt("tools")!!
        assertEquals(controllerTools.size, tools.size)
        assertTrue(tools.any { (it as JsonObject).text("name") == "match_rule" })
        assertTrue(tools.any { (it as JsonObject).text("name") == "edit_module" })
        assertTrue(tools.any { (it as JsonObject).text("name") == "get_tailscale_status" })
        assertTrue(tools.any { (it as JsonObject).text("name") == "edit_tailscale" })
        assertTrue(tools.any { (it as JsonObject).text("name") == "tailscale_auth" })
        assertTrue(tools.any { (it as JsonObject).text("name") == "tailscale_ping" })

        val call = request(
            "POST",
            "/mcp",
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_proxy_groups","arguments":{"include_nodes":true}}}""",
        )
        assertEquals(200, call.status)
        assertEquals("list_proxy_groups", lastTool)
        assertEquals(true, lastArgs?.flag("includeNodes"))
        assertFalse(call.json().objectAt("result")?.flag("isError") == true)

        val toolErr = request(
            "POST",
            "/mcp",
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"switch_profile","arguments":{"id":"nope"}}}""",
        )
        assertEquals(200, toolErr.status)
        assertTrue(toolErr.json().objectAt("result")?.flag("isError") == true)

        val badJson = request("POST", "/mcp", "{not-json")
        assertEquals(400, badJson.status)
        assertEquals(-32700, badJson.json().objectAt("error")?.present("code")?.jsonPrimitive?.intOrNull)
    }

    @Test
    fun restNormalizesSnakeCaseWhilePreferringExplicitCamelCase() {
        val snakeOnly = request("GET", "/api/v1/profiles/section?section=rules&offset_line=7&limit_lines=20")
        assertEquals(200, snakeOnly.status)
        assertEquals("7", lastArgs?.text("offsetLine"))
        assertEquals("20", lastArgs?.text("limitLines"))

        val both = request("GET", "/api/v1/profiles/section?section=rules&offset_line=7&offsetLine=99")
        assertEquals(200, both.status)
        assertEquals("99", lastArgs?.text("offsetLine"))
    }

    @Test
    fun authCheckedBeforeBodyReadAndConflictingContentLengthRejected() {
        Socket("127.0.0.1", server.listeningPort).use { sock ->
            sock.soTimeout = 5_000
            val out = OutputStreamWriter(sock.getOutputStream(), Charsets.US_ASCII)
            out.write(
                "POST /api/v1/mode HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Content-Length: 999999999\r\n" +
                    "Connection: close\r\n\r\n",
            )
            out.flush()
            val statusLine = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.US_ASCII)).readLine()
            assertTrue("Expected 401 before body read, got $statusLine", statusLine.contains(" 401 "))
            assertEquals(0L, server.currentBodyBytes)
        }

        Socket("127.0.0.1", server.listeningPort).use { sock ->
            sock.soTimeout = 5_000
            val out = OutputStreamWriter(sock.getOutputStream(), Charsets.US_ASCII)
            out.write(
                "POST /api/v1/mode HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $token\r\n" +
                    "Content-Length: 2\r\n" +
                    "Content-Length: 4\r\n" +
                    "Connection: close\r\n\r\n{}",
            )
            out.flush()
            val statusLine = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.US_ASCII)).readLine()
            assertTrue("Expected 400 on conflicting Content-Length, got $statusLine", statusLine.contains(" 400 "))
        }
    }

    @Test
    fun keepAliveGzipAndEtagHelperParsing() {
        assertTrue(wantsKeepAlive("HTTP/1.1", null))
        assertTrue(wantsKeepAlive("HTTP/1.1", "keep-alive"))
        assertFalse(wantsKeepAlive("HTTP/1.1", "close"))
        assertFalse(wantsKeepAlive("HTTP/1.0", null))
        assertTrue(wantsKeepAlive("HTTP/1.0", "Keep-Alive"))

        assertTrue(acceptsGzip("gzip"))
        assertTrue(acceptsGzip("deflate, gzip;q=0.8"))
        assertFalse(acceptsGzip("gzip;q=0"))
        assertFalse(acceptsGzip("deflate, br"))
        assertFalse(acceptsGzip(null))

        assertTrue(matchesIfNoneMatch("\"inst:10\"", "\"inst:10\""))
        assertTrue(matchesIfNoneMatch("W/\"inst:10\"", "\"inst:10\""))
        assertTrue(matchesIfNoneMatch("\"other:1\", \"inst:10\"", "\"inst:10\""))
        assertTrue(matchesIfNoneMatch("*", "\"inst:10\""))
        assertFalse(matchesIfNoneMatch("\"inst:9\"", "\"inst:10\""))
        assertFalse(matchesIfNoneMatch(null, "\"inst:10\""))
    }

    @Test
    fun serverStopCancelsInFlightLongPollImmediately() {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val slowServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            run = { _, _ ->
                entered.countDown()
                try {
                    delay(30_000L)
                    jsonOf("ok" to true)
                } finally {
                    cancelled.countDown()
                }
            },
        )
        slowServer.start()
        val clientThread = Thread {
            runCatching {
                val conn = URL("http://127.0.0.1:${slowServer.listeningPort}/api/v1/status").openConnection() as HttpURLConnection
                conn.connectTimeout = 2_000
                conn.readTimeout = 5_000
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.responseCode
            }
        }.apply { start() }

        assertTrue("Expected handler to enter", entered.await(2, TimeUnit.SECONDS))
        val stopStart = System.currentTimeMillis()
        slowServer.stop()
        assertTrue("Expected in-flight handler to cancel on stop", cancelled.await(2, TimeUnit.SECONDS))
        val elapsedMs = System.currentTimeMillis() - stopStart
        assertTrue("Expected stop cancellation <1500ms, got ${elapsedMs}ms", elapsedMs < 1_500L)
        clientThread.join(2_000)
    }
}
