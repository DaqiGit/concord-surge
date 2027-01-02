package io.concordsurge.core.controller

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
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
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
    fun restNormalizesSnakeCaseTopLevelKeysAndPrefersExplicitCamelCase() {
        val snakeQuery = request("GET", "/api/v1/connections?failed_only=true&state=closed")
        assertEquals(200, snakeQuery.status)
        assertEquals("list_connections", lastTool)
        assertEquals("true", lastArgs?.text("failedOnly"))
        assertEquals("closed", lastArgs?.text("state"))

        val camelQuery = request("GET", "/api/v1/connections?failedOnly=true")
        assertEquals(200, camelQuery.status)
        assertEquals("true", lastArgs?.text("failedOnly"))

        val bothQuerySnakeFirst = request("GET", "/api/v1/connections?failed_only=true&failedOnly=false")
        assertEquals(200, bothQuerySnakeFirst.status)
        assertEquals("false", lastArgs?.text("failedOnly"))

        val bothQueryCamelFirst = request("GET", "/api/v1/connections?failedOnly=false&failed_only=true")
        assertEquals(200, bothQueryCamelFirst.status)
        assertEquals("false", lastArgs?.text("failedOnly"))

        val snakeBody = request(
            "POST",
            "/api/v1/diagnostics/probe",
            """{"url":"https://example.com","timeout_ms":3000,"follow_redirects":true,"headers":{"X_Custom":"1","snake_header":"2"}}""",
        )
        assertEquals(200, snakeBody.status)
        assertEquals("3000", lastArgs?.text("timeoutMs"))
        assertEquals(true, lastArgs?.flag("followRedirects"))
        val headers = lastArgs?.objectAt("headers")!!
        assertEquals("1", headers.text("X_Custom"))
        assertEquals("2", headers.text("snake_header"))

        val bothBody = request(
            "POST",
            "/api/v1/diagnostics/probe",
            """{"url":"https://example.com","follow_redirects":true,"followRedirects":false}""",
        )
        assertEquals(200, bothBody.status)
        assertEquals(false, lastArgs?.flag("followRedirects"))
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

    private fun requestPort(
        port: Int,
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = mapOf("Authorization" to "Bearer $token"),
        timeoutMs: Int = 5_000,
    ): Reply {
        val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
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

    private fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (predicate()) return true
            Thread.sleep(15L)
        }
        return predicate()
    }

    @Test
    fun unauthenticatedLargeContentLengthWithoutBodyReturns401Immediately() {
        val startNs = System.nanoTime()
        Socket("127.0.0.1", server.listeningPort).use { sock ->
            sock.soTimeout = 2_000
            val out = sock.getOutputStream()
            out.write(
                (
                    "POST /mcp HTTP/1.1\r\n" +
                        "Host: 127.0.0.1\r\n" +
                        "Content-Length: 16777216\r\n" +
                        "\r\n"
                    ).toByteArray(Charsets.US_ASCII),
            )
            out.flush()
            val response = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            assertTrue("Expected 401 response, got: $response", response.startsWith("HTTP/1.1 401 "))
            assertTrue("Expected fast 401 without waiting for body, took ${elapsedMs}ms", elapsedMs < 1_500)
        }
        assertEquals(0L, server.currentBodyBytes)

        // Also check huge Content-Length (> 16 MiB) with wrong token still yields 401 before payload checks.
        Socket("127.0.0.1", server.listeningPort).use { sock ->
            sock.soTimeout = 2_000
            val out = sock.getOutputStream()
            out.write(
                (
                    "POST /api/v1/mode HTTP/1.1\r\n" +
                        "Host: 127.0.0.1\r\n" +
                        "Authorization: Bearer wrong-token\r\n" +
                        "Content-Length: 999999999999\r\n" +
                        "\r\n"
                    ).toByteArray(Charsets.US_ASCII),
            )
            out.flush()
            val response = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
            assertTrue("Expected 401 response, got: $response", response.startsWith("HTTP/1.1 401 "))
        }
        assertEquals(0L, server.currentBodyBytes)
    }

    @Test
    fun concurrentBodyMemoryCapRejectsExcessAndReleasesQuota() {
        val handlerEntered = CountDownLatch(1)
        val releaseHandler = CountDownLatch(1)
        val cappedServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            maxTotalBodyBytes = 1024L,
            run = { tool, args ->
                if (tool.name == "replace_profile_section" && args.json.text("section") == "hold") {
                    handlerEntered.countDown()
                    releaseHandler.await(5, TimeUnit.SECONDS)
                }
                jsonOf("ok" to true)
            },
        )
        cappedServer.start()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val payload1 = """{"section":"hold","content":"${"a".repeat(700)}"}"""
            val payload2 = """{"section":"burst","content":"${"b".repeat(500)}"}"""
            val future1 = pool.submit<Reply> {
                requestPort(cappedServer.listeningPort, "POST", "/api/v1/profiles/section", payload1)
            }
            assertTrue("First request did not enter handler", handlerEntered.await(5, TimeUnit.SECONDS))

            val reply2 = requestPort(cappedServer.listeningPort, "POST", "/api/v1/profiles/section", payload2)
            assertEquals(503, reply2.status)
            assertEquals("body_memory_limit_exceeded", reply2.json().objectAt("error")?.text("code"))

            releaseHandler.countDown()
            val reply1 = future1.get(5, TimeUnit.SECONDS)
            assertEquals(200, reply1.status)

            assertTrue(
                "Expected active body quota to return to 0, was ${cappedServer.currentBodyBytes}",
                awaitCondition { cappedServer.currentBodyBytes == 0L },
            )

            // Subsequent request of similar size succeeds once quota is released.
            val reply3 = requestPort(cappedServer.listeningPort, "POST", "/api/v1/profiles/section", payload2)
            assertEquals(200, reply3.status)
            assertTrue(awaitCondition { cappedServer.currentBodyBytes == 0L })
        } finally {
            releaseHandler.countDown()
            pool.shutdownNow()
            cappedServer.stop()
        }
    }

    @Test
    fun bodyQuotaReleasedOnEarlyDisconnectErrorsAndLargeDeclaredContentLength() {
        val cappedServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            maxBodyBytes = 16 * 1024 * 1024,
            maxTotalBodyBytes = 1024L,
            run = { tool, _ ->
                if (tool.name == "reload_profile") throw RuntimeException("handler boom")
                jsonOf("ok" to true)
            },
        )
        cappedServer.start()
        try {
            // 1. Authorized request declares 16 MiB, writes only 100 bytes, then disconnects early.
            Socket("127.0.0.1", cappedServer.listeningPort).use { sock ->
                val out = sock.getOutputStream()
                out.write(
                    (
                        "POST /api/v1/profiles/section HTTP/1.1\r\n" +
                            "Host: 127.0.0.1\r\n" +
                            "Authorization: Bearer $token\r\n" +
                            "Content-Length: 16777216\r\n" +
                            "\r\n" +
                            "x".repeat(100)
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()
            }
            assertTrue(
                "Quota leaked after early EOF: ${cappedServer.currentBodyBytes}",
                awaitCondition { cappedServer.currentBodyBytes == 0L },
            )

            // 2. Invalid JSON (400) releases quota.
            val badJson = requestPort(cappedServer.listeningPort, "POST", "/api/v1/mode", "x".repeat(700))
            assertEquals(400, badJson.status)
            assertTrue(awaitCondition { cappedServer.currentBodyBytes == 0L })

            // 3. Handler exception (500) releases quota.
            val handlerFail = requestPort(
                cappedServer.listeningPort,
                "POST",
                "/api/v1/profiles/reload",
                """{"pad":"${"y".repeat(700)}"}""",
            )
            assertEquals(500, handlerFail.status)
            assertTrue(awaitCondition { cappedServer.currentBodyBytes == 0L })

            // 4. Over-single-request-limit Content-Length still returns 413 without hanging or leaking.
            Socket("127.0.0.1", cappedServer.listeningPort).use { sock ->
                sock.soTimeout = 2_000
                val out = sock.getOutputStream()
                out.write(
                    (
                        "POST /api/v1/profiles/section HTTP/1.1\r\n" +
                            "Host: 127.0.0.1\r\n" +
                            "Authorization: Bearer $token\r\n" +
                            "Content-Length: ${16 * 1024 * 1024 + 1}\r\n" +
                            "\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val response = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                assertTrue("Expected 413 response, got: $response", response.startsWith("HTTP/1.1 413 "))
            }
            assertTrue(awaitCondition { cappedServer.currentBodyBytes == 0L })

            // 5. Healthy request still succeeds after all error paths.
            val okReply = requestPort(
                cappedServer.listeningPort,
                "POST",
                "/api/v1/profiles/section",
                """{"section":"rules","content":"${"z".repeat(800)}"}""",
            )
            assertEquals(200, okReply.status)
            assertTrue(awaitCondition { cappedServer.currentBodyBytes == 0L })
        } finally {
            cappedServer.stop()
        }
    }

    @Test
    fun acceptLoopRecoversAfterTransientSocketAndIoExceptionsWithoutBusySpin() {
        val acceptAttempts = AtomicInteger(0)
        val acceptTimestampsNs = CopyOnWriteArrayList<Long>()
        val flakyServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            acceptBackoffInitialMs = 40L,
            acceptBackoffMaxMs = 200L,
            serverSocketFactory = { host, p ->
                object : ServerSocket(p, 50, InetAddress.getByName(host)) {
                    init {
                        reuseAddress = true
                    }

                    override fun accept(): Socket {
                        acceptTimestampsNs.add(System.nanoTime())
                        return when (acceptAttempts.incrementAndGet()) {
                            1 -> throw SocketException("transient accept socket error")
                            2 -> throw IOException("transient too many open files")
                            else -> super.accept()
                        }
                    }
                }
            },
            run = { _, _ -> jsonOf("ok" to true) },
        )
        flakyServer.start()
        try {
            assertTrue("Expected server to recover past 2 transient accept errors", awaitCondition(2_000L) {
                acceptAttempts.get() >= 3
            })
            val ping = requestPort(flakyServer.listeningPort, "GET", "/api/v1/ping", headers = emptyMap(), timeoutMs = 2_000)
            assertEquals(200, ping.status)
            assertTrue("Server should remain alive after transient accept recovery", flakyServer.isAlive)
            assertTrue("Expected >= 3 accept attempts", acceptTimestampsNs.size >= 3)
            val totalBackoffMs = TimeUnit.NANOSECONDS.toMillis(acceptTimestampsNs[2] - acceptTimestampsNs[0])
            assertTrue(
                "Expected backoff sleep between transient accept errors (>= 80ms), got ${totalBackoffMs}ms",
                totalBackoffMs >= 80L,
            )
        } finally {
            flakyServer.stop()
        }
    }

    @Test
    fun acceptLoopMarksNotAliveWhenListeningSocketDies() {
        // Case 1: Listening socket becomes invalid (Bad file descriptor) even if isClosed wasn't flipped.
        val brokenServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            acceptBackoffInitialMs = 10L,
            acceptBackoffMaxMs = 20L,
            serverSocketFactory = { host, p ->
                object : ServerSocket(p, 50, InetAddress.getByName(host)) {
                    override fun accept(): Socket {
                        throw IOException("Bad file descriptor")
                    }
                }
            },
            run = { _, _ -> jsonOf("ok" to true) },
        )
        brokenServer.start()
        try {
            assertTrue(
                "Server must report isAlive == false once acceptLoop gives up on broken listener",
                awaitCondition(2_000L) { !brokenServer.isAlive },
            )
        } finally {
            brokenServer.stop()
        }

        // Case 2: Underlying ServerSocket is closed externally.
        lateinit var rawSocket: ServerSocket
        val externalCloseServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            serverSocketFactory = { host, p ->
                ServerSocket(p, 50, InetAddress.getByName(host)).also {
                    it.reuseAddress = true
                    rawSocket = it
                }
            },
            run = { _, _ -> jsonOf("ok" to true) },
        )
        externalCloseServer.start()
        try {
            assertTrue(externalCloseServer.isAlive)
            rawSocket.close()
            assertTrue(
                "Server must report isAlive == false when listening socket is closed",
                awaitCondition(2_000L) { !externalCloseServer.isAlive },
            )
        } finally {
            externalCloseServer.stop()
        }
    }

    @Test
    fun stopExitsAcceptLoopPromptlyDuringBackoff() {
        val enteredFailure = CountDownLatch(1)
        val acceptThreadRef = java.util.concurrent.atomic.AtomicReference<Thread?>()
        val slowBackoffServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            acceptBackoffInitialMs = 10_000L,
            acceptBackoffMaxMs = 10_000L,
            serverSocketFactory = { host, p ->
                object : ServerSocket(p, 50, InetAddress.getByName(host)) {
                    override fun accept(): Socket {
                        acceptThreadRef.set(Thread.currentThread())
                        enteredFailure.countDown()
                        throw SocketException("transient error before long backoff")
                    }
                }
            },
            run = { _, _ -> jsonOf("ok" to true) },
        )
        slowBackoffServer.start()
        try {
            assertTrue(enteredFailure.await(2, TimeUnit.SECONDS))
            Thread.sleep(50L)
            val startNs = System.nanoTime()
            slowBackoffServer.stop()
            val thread = acceptThreadRef.get()
            thread?.join(1_000L)
            val stopMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            assertFalse(slowBackoffServer.isAlive)
            assertFalse("accept thread should exit promptly on stop()", thread?.isAlive == true)
            assertTrue("stop() + accept thread exit took too long: ${stopMs}ms", stopMs < 1_000L)
        } finally {
            slowBackoffServer.stop()
        }
    }

    @Test
    fun acceptLoopRecoversAfterMoreThanTenConsecutiveTransientFailuresAndRateLimitsLogs() {
        val acceptAttempts = AtomicInteger(0)
        val logs = CopyOnWriteArrayList<String>()
        val flakyServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = { logs.add(it) },
            acceptBackoffInitialMs = 5L,
            acceptBackoffMaxMs = 20L,
            serverSocketFactory = { host, p ->
                object : ServerSocket(p, 50, InetAddress.getByName(host)) {
                    init {
                        reuseAddress = true
                    }

                    override fun accept(): Socket {
                        val n = acceptAttempts.incrementAndGet()
                        if (n <= 12) {
                            throw IOException("Too many open files (#$n)")
                        }
                        return super.accept()
                    }
                }
            },
            run = { _, _ -> jsonOf("ok" to true) },
        )
        flakyServer.start()
        try {
            assertTrue(
                "Expected server to keep retrying past 12 transient accept errors (got ${acceptAttempts.get()})",
                awaitCondition(3_000L) { acceptAttempts.get() >= 13 },
            )
            val ping = requestPort(flakyServer.listeningPort, "GET", "/api/v1/ping", headers = emptyMap(), timeoutMs = 2_000)
            assertEquals(200, ping.status)
            assertTrue("Server must remain alive after recovering from 12 transient errors", flakyServer.isAlive)
            assertTrue(
                "Expected rate-limited accept error logs (<= 4), got ${logs.size}: $logs",
                logs.size <= 4,
            )
        } finally {
            flakyServer.stop()
        }
    }

    @Test
    fun oversizedTotalHeadersReturn431BeforeAuth() {
        // 8 headers * 10 KiB = 80 KiB total (> 64 KiB cap), each under 16 KiB line cap and < 128 headers.
        val value10k = "a".repeat(10 * 1024)
        val rawRequest = buildString {
            append("GET /api/v1/status HTTP/1.1\r\n")
            append("Host: 127.0.0.1\r\n")
            for (i in 1..8) {
                append("X-Pad-$i: ").append(value10k).append("\r\n")
            }
            append("\r\n")
        }
        Socket("127.0.0.1", server.listeningPort).use { sock ->
            sock.soTimeout = 2_000
            val out = sock.getOutputStream()
            out.write(rawRequest.toByteArray(Charsets.US_ASCII))
            out.flush()
            val response = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
            assertTrue("Expected 431 response for oversized total headers, got: $response", response.startsWith("HTTP/1.1 431 "))
        }
    }

    @Test
    fun slowDripHeadersExceedingTotalDeadlineCloseConnectionPromptly() {
        val fastDeadlineServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            headerReadTimeoutMs = 220L,
            run = { _, _ -> jsonOf("ok" to true) },
        )
        fastDeadlineServer.start()
        try {
            val startNs = System.nanoTime()
            Socket("127.0.0.1", fastDeadlineServer.listeningPort).use { sock ->
                sock.tcpNoDelay = true
                sock.soTimeout = 2_000
                val out = sock.getOutputStream()
                out.write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Slow: ".toByteArray(Charsets.US_ASCII))
                out.flush()
                // Drip 1 byte every 40ms so individual read gaps stay well below 220ms,
                // while total header read time exceeds the 220ms overall deadline.
                val dripThread = Thread {
                    runCatching {
                        repeat(20) {
                            Thread.sleep(40L)
                            out.write('a'.code)
                            out.flush()
                        }
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                val response = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
                dripThread.interrupt()
                assertTrue("Expected 408 response on slow-drip headers, got: $response", response.startsWith("HTTP/1.1 408 "))
                assertTrue("Expected slow-drip header read to abort promptly (< 1000ms), took ${elapsedMs}ms", elapsedMs < 1_000L)
            }
        } finally {
            fastDeadlineServer.stop()
        }
    }

    @Test
    fun early401DrainsDelayedBodySoClientReadsCompleteJsonWithoutReset() {
        // Repeat several times to catch TCP RST races reliably when headers and body arrive in separate packets.
        val bodyBytes = """{"jsonrpc":"2.0","id":1,"method":"tools/list","pad":"${"x".repeat(16 * 1024)}"}"""
            .toByteArray(Charsets.UTF_8)
        repeat(5) { attempt ->
            Socket("127.0.0.1", server.listeningPort).use { sock ->
                sock.tcpNoDelay = true
                sock.soTimeout = 3_000
                val out = sock.getOutputStream()
                val headers = (
                    "POST /mcp HTTP/1.1\r\n" +
                        "Host: 127.0.0.1\r\n" +
                        "Authorization: Bearer wrong-token\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\n" +
                        "\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                out.write(headers)
                out.flush()
                // Let the server process headers, emit 401, and enter graceful drain before body arrives.
                Thread.sleep(40L)
                out.write(bodyBytes)
                out.flush()
                val rawResponse = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                assertTrue(
                    "Attempt $attempt: expected HTTP 401 response, got: $rawResponse",
                    rawResponse.startsWith("HTTP/1.1 401 "),
                )
                val bodyStart = rawResponse.indexOf("\r\n\r\n")
                assertTrue("Attempt $attempt: missing HTTP header/body separator", bodyStart > 0)
                val json = controllerJson.parseToJsonElement(rawResponse.substring(bodyStart + 4)).jsonObject
                assertEquals(false, json.flag("ok"))
                assertEquals("unauthorized", json.objectAt("error")?.text("code"))
            }
        }
    }

    @Test
    fun chunkedBodyHandlesTinySegmentsAndUtf8AcrossChunkBoundariesAndReleasesQuota() {
        val jsonPrefix = """{"section":"rules","content":""""
        val prefixByteLen = jsonPrefix.toByteArray(Charsets.UTF_8).size
        val fourByteEmoji = "🚀"
        val emojiBytes = fourByteEmoji.toByteArray(Charsets.UTF_8)
        assertEquals(4, emojiBytes.size)

        // Test all 3 split offsets across the 8192-byte chunk boundary: 1, 2, and 3 bytes before 8192.
        for (bytesBeforeBoundary in listOf(1, 2, 3)) {
            val fillerLen = 8192 - prefixByteLen - bytesBeforeBoundary
            val expectedContent = "a".repeat(fillerLen) + fourByteEmoji + "香港🇭🇰" + "b".repeat(8300)
            val bodyBytes = """$jsonPrefix$expectedContent"}""".toByteArray(Charsets.UTF_8)
            val boundaryStart = 8192 - bytesBeforeBoundary
            assertTrue(
                "4-byte emoji must genuinely straddle byte 8192 at offset -$bytesBeforeBoundary",
                bodyBytes.copyOfRange(boundaryStart, boundaryStart + 4).contentEquals(emojiBytes),
            )
            assertTrue("Body must span multiple 8 KiB chunks", bodyBytes.size > 16 * 1024)

            Socket("127.0.0.1", server.listeningPort).use { sock ->
                sock.tcpNoDelay = true
                sock.soTimeout = 5_000
                val out = sock.getOutputStream()
                val headers = (
                    "POST /api/v1/profiles/section HTTP/1.1\r\n" +
                        "Host: 127.0.0.1\r\n" +
                        "Authorization: Bearer $token\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\n" +
                        "Connection: close\r\n" +
                        "\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                out.write(headers)
                var offset = 0
                while (offset < bodyBytes.size) {
                    val n = minOf(13, bodyBytes.size - offset)
                    out.write(bodyBytes, offset, n)
                    offset += n
                }
                out.flush()

                val rawResponse = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                assertTrue(
                    "Offset -$bytesBeforeBoundary: expected 200 OK, got: ${rawResponse.take(200)}",
                    rawResponse.startsWith("HTTP/1.1 200 "),
                )
            }
            assertEquals("Decoded content mismatch at split -$bytesBeforeBoundary", expectedContent, lastArgs?.text("content"))
            assertTrue(
                "Expected body quota to return to 0 after chunked read, was ${server.currentBodyBytes}",
                awaitCondition { server.currentBodyBytes == 0L },
            )
        }
    }

    @Test
    fun slowDripBodyExceedingAbsoluteDeadlineReturns408AndReleasesQuota() {
        val fastBodyServer = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            bodyReadTimeoutMs = 240L,
            run = { _, _ -> jsonOf("ok" to true) },
        )
        fastBodyServer.start()
        try {
            val startNs = System.nanoTime()
            Socket("127.0.0.1", fastBodyServer.listeningPort).use { sock ->
                sock.tcpNoDelay = true
                sock.soTimeout = 3_000
                val out = sock.getOutputStream()
                out.write(
                    (
                        "POST /mcp HTTP/1.1\r\n" +
                            "Host: 127.0.0.1\r\n" +
                            "Authorization: Bearer $token\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: 4096\r\n" +
                            "\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val dripThread = Thread {
                    runCatching {
                        repeat(30) {
                            Thread.sleep(35L)
                            out.write('x'.code)
                            out.flush()
                        }
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                val response = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
                dripThread.interrupt()
                assertTrue("Expected 408 on slow-drip body exceeding absolute deadline, got: $response", response.startsWith("HTTP/1.1 408 "))
                assertTrue("Expected prompt abort (< 1200ms), took ${elapsedMs}ms", elapsedMs < 1_200L)
            }
            assertTrue(
                "Expected body quota to be released back to 0 after 408 timeout, was ${fastBodyServer.currentBodyBytes}",
                awaitCondition { fastBodyServer.currentBodyBytes == 0L },
            )
        } finally {
            fastBodyServer.stop()
        }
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
