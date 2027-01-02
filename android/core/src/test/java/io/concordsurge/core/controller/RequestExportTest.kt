package io.concordsurge.core.controller

import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.shared.model.ControllerAccessMode
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.ControllerStatus
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.SharedJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

class RequestExportTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun openCloseDelta(
        id: Long,
        startMs: Long,
        endedAtMs: Long = startMs + 500L,
        host: String = "ads.example.com",
        destinationIp: String = "1.2.3.4",
        port: Int = 443,
        network: String = "tcp",
        process: String = "com.example.app",
        uid: Int = 10123,
        policy: String = "REJECT-DROP",
        rule: String = "DOMAIN-SUFFIX",
        rulePayload: String = "example.com",
        upload: Long = 0L,
        download: Long = 0L,
        endReason: String = "finished",
        interceptMode: String? = null,
        synCount: Int? = null,
    ): JsonObject = json.parseToJsonElement(
        buildString {
            append("""{"opened":[{"id":$id,"start":$startMs,"network":"$network","sourceIp":"172.19.0.1","sourcePort":${40000 + id},"destinationIp":"$destinationIp","destinationPort":$port,"host":"$host","inboundType":"tun","process":"$process","uid":$uid,"chains":["$policy"],"rule":"$rule","rulePayload":"$rulePayload","upload":$upload,"download":$download""")
            if (interceptMode != null) append(""","interceptMode":"$interceptMode"""")
            if (synCount != null) append(""","synCount":$synCount""")
            append("""}],"ended":[{"id":$id,"reason":"$endReason","endedAt":$endedAtMs}],"closed":[$id]}""")
        },
    ).jsonObject

    @Test
    fun disabledByDefaultDoesNotBufferAndRejectsExport(): Unit = runBlocking {
        val store = ObservabilityStore(maxRequests = 10, maxDns = 10, maxExportRecords = 16)
        assertFalse(store.isExportEnabled())

        store.applyConnectionDelta(openCloseDelta(id = 1, startMs = 1_700_000_000_000L))
        store.applyConnectionDelta(openCloseDelta(id = 2, startMs = 1_700_000_001_000L))

        val page = store.exportClosedConnections(cursor = 0L, limit = 10)
        assertEquals(0, page.bufferedCount)
        assertEquals(0L, page.latestSeq)
        assertTrue(page.items.isEmpty())

        try {
            exportConnectionsResponse(
                store = store,
                exportEnabled = false,
                args = ControllerArgs(JsonObject(emptyMap())),
            )
            fail("Expected export_disabled exception")
        } catch (e: ControllerException) {
            assertEquals(403, e.status)
            assertEquals("export_disabled", e.code)
        }
    }

    @Test
    fun exportsUnfoldedRawClosedConnectionsWithoutAffectingUiFoldingAndPreservesExactSchema(): Unit = runBlocking {
        val store = ObservabilityStore(maxRequests = 5, maxDns = 5, maxExportRecords = 64)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        store.applyConnectionDelta(
            openCloseDelta(
                id = 1,
                startMs = t0,
                host = "direct.example.org",
                policy = "DIRECT",
                rule = "MATCH",
                rulePayload = "",
                upload = 128,
                download = 512,
            ),
        )
        for (i in 2L..6L) {
            store.applyConnectionDelta(
                openCloseDelta(
                    id = i,
                    startMs = t0 + i * 1_000L,
                    host = "ads.xiaomi.com",
                    policy = "REJECT-DROP",
                    upload = 0,
                    download = 0,
                ),
            )
        }

        // UI query still folds the 5 REJECT-DROP events into 1 row (+ 1 DIRECT row = 2 rows).
        val uiPage = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(2, uiPage.totalCount)
        assertEquals(5, uiPage.items.first().collapsedCount)

        // Export returns all 6 raw unfolded closed connections in monotonic seq order across pages.
        val page1 = store.exportClosedConnections(cursor = 0L, limit = 4)
        assertFalse(page1.gap)
        assertNull(page1.gapReason)
        assertEquals(0L, page1.droppedCount)
        assertTrue(page1.hasMore)
        assertEquals(4L, page1.nextCursor)
        assertEquals(listOf(1L, 2L, 3L, 4L), page1.items.map { it.seq })
        assertEquals(listOf(1L, 2L, 3L, 4L), page1.items.map { it.record.id })

        val page2 = store.exportClosedConnections(cursor = page1.nextCursor, limit = 4)
        assertFalse(page2.gap)
        assertFalse(page2.hasMore)
        assertEquals(6L, page2.nextCursor)
        assertEquals(listOf(5L, 6L), page2.items.map { it.seq })

        // Empty non-gap page must never advance cursor.
        val emptyPage = store.exportClosedConnections(cursor = page2.nextCursor, limit = 4)
        assertFalse(emptyPage.gap)
        assertFalse(emptyPage.hasMore)
        assertTrue(emptyPage.items.isEmpty())
        assertEquals(6L, emptyPage.nextCursor)

        // Clearing UI history must NOT disturb export buffer.
        store.clearHistory()
        assertEquals(0, store.closedRecords().size)
        val page3 = store.exportClosedConnections(cursor = 4L, limit = 10)
        assertEquals(listOf(5L, 6L), page3.items.map { it.seq })

        // Verify exact 12 top-level and 34 connection keys in JSON payload.
        val jsonResp = exportConnectionsResponse(
            store = store,
            exportEnabled = true,
            args = ControllerArgs(jsonOf("cursor" to 0, "limit" to 2)),
            packageResolver = { uid -> if (uid == 10123) "com.example.pkg" else null },
        )
        assertEquals(
            setOf(
                "instanceId", "cursor", "nextCursor", "hasMore", "gap", "gapReason",
                "droppedCount", "oldestSeq", "latestSeq", "bufferedCount", "bufferCapacity", "connections",
            ),
            jsonResp.keys,
        )
        assertEquals(store.instanceId, jsonResp.text("instanceId"))
        assertEquals(2L, jsonResp["nextCursor"]?.jsonPrimitive?.longOrNull)
        assertEquals(true, jsonResp["hasMore"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, jsonResp["gap"]?.jsonPrimitive?.booleanOrNull)

        val items = jsonResp.arrayAt("connections")!!
        assertEquals(2, items.size)
        val first = items[0] as JsonObject
        assertEquals(34, first.size)
        assertEquals(1L, first["seq"]?.jsonPrimitive?.longOrNull)
        assertEquals("com.example.pkg", first.text("packageName"))
        assertEquals("DIRECT", first.text("exitNode"))
        assertEquals(128L, first["upload"]?.jsonPrimitive?.longOrNull)
        assertEquals(512L, first["download"]?.jsonPrimitive?.longOrNull)
        assertTrue(first["interceptMode"] is JsonNull)
        val second = items[1] as JsonObject
        assertEquals("post_handshake_hold", second.text("interceptMode"))
        assertEquals("REJECT-DROP", second.text("exitNode"))
    }

    @Test
    fun o1CursorLookupWalksEvictedRingBufferAccurately() {
        val store = ObservabilityStore(maxRequests = 16, maxDns = 16, maxExportRecords = 64)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        for (i in 1L..200L) {
            store.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 100L))
        }

        // Buffer holds seq 137..200 (evictedThroughSeq = 136).
        var cursor = 136L
        val collected = mutableListOf<Long>()
        while (true) {
            val page = store.exportClosedConnections(cursor = cursor, limit = 13)
            assertFalse(page.gap)
            for (item in page.items) collected.add(item.seq)
            cursor = page.nextCursor
            if (!page.hasMore) break
        }
        assertEquals((137L..200L).toList(), collected)
        assertEquals(200L, cursor)
    }

    @Test
    fun boundedBufferReportsExactGapAndDroppedCountWithoutDoubleReporting() {
        val store = ObservabilityStore(maxRequests = 10, maxDns = 10, maxExportRecords = 4)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        for (i in 1L..2L) {
            store.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 1_000L))
        }
        val p1 = store.exportClosedConnections(cursor = 0L, limit = 10)
        assertEquals(2L, p1.nextCursor)
        assertFalse(p1.gap)

        // Produce 7 more events (seq 3..9); buffer keeps [6, 7, 8, 9], evicting 3, 4, 5.
        for (i in 3L..9L) {
            store.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 1_000L))
        }

        val p2 = store.exportClosedConnections(cursor = p1.nextCursor, limit = 2)
        assertTrue(p2.gap)
        assertEquals("cursor_expired", p2.gapReason)
        assertEquals(3L, p2.droppedCount)
        assertEquals(listOf(6L, 7L), p2.items.map { it.seq })
        assertEquals(7L, p2.nextCursor)
        assertTrue(p2.hasMore)
        assertEquals(4, p2.bufferedCount)
        assertEquals(4, p2.bufferCapacity)

        val p3 = store.exportClosedConnections(cursor = p2.nextCursor, limit = 10)
        assertFalse(p3.gap)
        assertNull(p3.gapReason)
        assertEquals(0L, p3.droppedCount)
        assertEquals(listOf(8L, 9L), p3.items.map { it.seq })
        assertFalse(p3.hasMore)
    }

    @Test
    fun disablingAndReenablingClearsBufferAndReportsMissedEventsAsGap() {
        val store = ObservabilityStore(maxRequests = 10, maxDns = 10, maxExportRecords = 16)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        store.applyConnectionDelta(openCloseDelta(id = 1, startMs = t0))
        store.applyConnectionDelta(openCloseDelta(id = 2, startMs = t0 + 1_000L))
        val p1 = store.exportClosedConnections(cursor = 0L, limit = 10)
        assertEquals(2L, p1.nextCursor)

        store.setExportEnabled(false)
        assertEquals(0, store.exportClosedConnections(cursor = 0L).bufferedCount)
        for (i in 3L..5L) {
            store.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 1_000L))
        }
        assertEquals(0, store.exportClosedConnections(cursor = 0L).bufferedCount)

        store.setExportEnabled(true)
        store.applyConnectionDelta(openCloseDelta(id = 6, startMs = t0 + 6_000L))

        val p2 = store.exportClosedConnections(cursor = p1.nextCursor, limit = 10)
        assertTrue(p2.gap)
        assertEquals("cursor_expired", p2.gapReason)
        assertEquals(3L, p2.droppedCount)
        assertEquals(listOf(6L), p2.items.map { it.seq })
        assertEquals(6L, p2.nextCursor)
    }

    @Test
    fun coreRestartChangesInstanceIdAndReportsGapWithOrWithoutInstanceParam() {
        val store1 = ObservabilityStore(maxExportRecords = 16)
        store1.setExportEnabled(true)
        val t0 = 1_700_000_000_000L
        for (i in 1L..5L) {
            store1.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 1_000L))
        }
        val beforeRestart = store1.exportClosedConnections(cursor = 0L, limit = 10)
        assertEquals(5L, beforeRestart.nextCursor)

        val store2 = ObservabilityStore(maxExportRecords = 16)
        store2.setExportEnabled(true)
        assertNotEquals(store1.instanceId, store2.instanceId)
        store2.applyConnectionDelta(openCloseDelta(id = 1, startMs = t0 + 20_000L))
        store2.applyConnectionDelta(openCloseDelta(id = 2, startMs = t0 + 21_000L))

        val withInstance = store2.exportClosedConnections(
            cursor = beforeRestart.nextCursor,
            limit = 10,
            expectedInstanceId = beforeRestart.instanceId,
        )
        assertTrue(withInstance.gap)
        assertEquals("instance_changed", withInstance.gapReason)
        assertEquals(store2.instanceId, withInstance.instanceId)
        assertEquals(listOf(1L, 2L), withInstance.items.map { it.seq })
        assertEquals(2L, withInstance.nextCursor)

        val withoutInstance = store2.exportClosedConnections(cursor = beforeRestart.nextCursor, limit = 10)
        assertTrue(withoutInstance.gap)
        assertEquals("cursor_ahead", withoutInstance.gapReason)
        assertEquals(listOf(1L, 2L), withoutInstance.items.map { it.seq })
        assertEquals(2L, withoutInstance.nextCursor)
    }

    @Test
    fun streamDropGapIsReportedOnceWhenCrossed() {
        val store = ObservabilityStore(maxExportRecords = 16)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        store.applyConnectionDelta(openCloseDelta(id = 1, startMs = t0))
        val p1 = store.exportClosedConnections(cursor = 0L, limit = 10)
        assertEquals(1L, p1.nextCursor)
        assertFalse(p1.gap)

        store.recordExportStreamGap(4L, reason = "stream_dropped")
        store.applyConnectionDelta(openCloseDelta(id = 2, startMs = t0 + 2_000L))

        val p2 = store.exportClosedConnections(cursor = p1.nextCursor, limit = 10)
        assertTrue(p2.gap)
        assertEquals("stream_dropped", p2.gapReason)
        assertEquals(4L, p2.droppedCount)
        assertEquals(listOf(2L), p2.items.map { it.seq })

        store.applyConnectionDelta(openCloseDelta(id = 3, startMs = t0 + 3_000L))
        val p3 = store.exportClosedConnections(cursor = p2.nextCursor, limit = 10)
        assertFalse(p3.gap)
        assertEquals(0L, p3.droppedCount)
        assertEquals(listOf(3L), p3.items.map { it.seq })
    }

    @Test
    fun longPollWakesImmediatelyOnNewClosedConnectionAndTimesOutCleanly(): Unit = runBlocking(Dispatchers.Default) {
        val store = ObservabilityStore(maxExportRecords = 16)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        val waiter = async {
            exportConnectionsResponse(
                store = store,
                exportEnabled = true,
                args = ControllerArgs(jsonOf("cursor" to 0, "limit" to 10, "waitMs" to 5_000)),
            )
        }

        val waitDeadline = System.currentTimeMillis() + 2_000L
        while (store.exportTelemetry().activeWaiters == 0 && System.currentTimeMillis() < waitDeadline) {
            delay(10L)
        }
        assertEquals(1, store.exportTelemetry().activeWaiters)

        val emitStart = System.currentTimeMillis()
        store.applyConnectionDelta(openCloseDelta(id = 42, startMs = t0, host = "wake.example.com"))
        val resp = waiter.await()
        val elapsedMs = System.currentTimeMillis() - emitStart

        assertTrue("Expected immediate wake (<1500ms), got ${elapsedMs}ms", elapsedMs < 1_500L)
        assertEquals(1L, resp["nextCursor"]?.jsonPrimitive?.longOrNull)
        assertEquals(1, resp.arrayAt("connections")?.size)
        val telemetry = store.exportTelemetry()
        assertEquals(0, telemetry.activeWaiters)
        assertEquals(1L, telemetry.totalServed)
        assertTrue(telemetry.lastPollAtMs > 0L)

        val emptyResp = exportConnectionsResponse(
            store = store,
            exportEnabled = true,
            args = ControllerArgs(jsonOf("cursor" to 1, "limit" to 10, "waitMs" to 60)),
        )
        assertEquals(1L, emptyResp["nextCursor"]?.jsonPrimitive?.longOrNull)
        assertEquals(0, emptyResp.arrayAt("connections")?.size)
        assertEquals(0, store.exportTelemetry().activeWaiters)
    }

    @Test
    fun longPollReturns403ImmediatelyWhenDisabledMidWait(): Unit = runBlocking(Dispatchers.Default) {
        val store = ObservabilityStore(maxExportRecords = 16)
        val enabled = AtomicBoolean(true)
        store.setExportEnabled(true)

        val waiter = async {
            try {
                exportConnectionsResponse(
                    store = store,
                    exportEnabled = { enabled.get() },
                    args = ControllerArgs(jsonOf("cursor" to 0, "limit" to 10, "waitMs" to 5_000)),
                )
                null
            } catch (e: ControllerException) {
                e
            }
        }

        val waitDeadline = System.currentTimeMillis() + 2_000L
        while (store.exportTelemetry().activeWaiters == 0 && System.currentTimeMillis() < waitDeadline) {
            delay(10L)
        }
        assertEquals(1, store.exportTelemetry().activeWaiters)

        val disableStart = System.currentTimeMillis()
        enabled.set(false)
        store.setExportEnabled(false)

        val err = waiter.await()
        val elapsedMs = System.currentTimeMillis() - disableStart
        assertNotNull(err)
        assertEquals(403, err!!.status)
        assertEquals("export_disabled", err.code)
        assertTrue("Expected immediate abort on disable (<1500ms), got ${elapsedMs}ms", elapsedMs < 1_500L)
        assertEquals(0, store.exportTelemetry().activeWaiters)
    }

    @Test
    fun longPollOverflowFallsBackImmediatelyWithoutBlocking(): Unit = runBlocking(Dispatchers.Default) {
        val store = ObservabilityStore(maxExportRecords = 16)
        store.setExportEnabled(true)

        val firstWaiter = launch {
            exportConnectionsResponse(
                store = store,
                exportEnabled = true,
                args = ControllerArgs(jsonOf("cursor" to 0, "limit" to 10, "waitMs" to 5_000)),
                maxLongPollWaiters = 1,
            )
        }
        val waitDeadline = System.currentTimeMillis() + 2_000L
        while (store.exportTelemetry().activeWaiters == 0 && System.currentTimeMillis() < waitDeadline) {
            delay(10L)
        }

        val tStart = System.currentTimeMillis()
        val secondResp = exportConnectionsResponse(
            store = store,
            exportEnabled = true,
            args = ControllerArgs(jsonOf("cursor" to 0, "limit" to 10, "waitMs" to 5_000)),
            maxLongPollWaiters = 1,
        )
        val elapsedMs = System.currentTimeMillis() - tStart
        assertTrue("Expected immediate fallback (<1000ms), got ${elapsedMs}ms", elapsedMs < 1_000L)
        assertEquals(0, secondResp.arrayAt("connections")?.size)

        firstWaiter.cancel()
        firstWaiter.join()
        assertEquals(0, store.exportTelemetry().activeWaiters)
    }

    @Test
    fun httpServerEnforcesAuthAllowsReadOnlyAndServesSnakeCaseEtag304GzipAndKeepAlive() {
        val token = "abcdef0123456789abcdef0123456789"
        val store = ObservabilityStore(maxExportRecords = 64)
        var exportEnabled = false
        val server = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            accessMode = { ControllerAccessMode.READ_ONLY },
            run = { tool, args ->
                when (tool.name) {
                    "export_connections" -> exportConnectionsResponse(
                        store = store,
                        exportEnabled = { exportEnabled },
                        args = args,
                    )
                    else -> jsonOf("tool" to tool.name, "args" to args.json)
                }
            },
        )
        server.start()
        try {
            data class HttpRes(val code: Int, val body: ByteArray, val headers: Map<String, String>) {
                fun text(): String = body.toString(Charsets.UTF_8)
                fun json(): JsonObject = controllerJson.parseToJsonElement(text()).jsonObject
            }

            fun get(
                path: String,
                auth: String? = "Bearer $token",
                extraHeaders: Map<String, String> = emptyMap(),
            ): HttpRes {
                val conn = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                // Disable OkHttp/JDK transparent gzip so we can inspect raw Content-Encoding accurately.
                conn.setRequestProperty("Accept-Encoding", extraHeaders["Accept-Encoding"] ?: "identity")
                if (auth != null) conn.setRequestProperty("Authorization", auth)
                extraHeaders.forEach { (k, v) ->
                    if (!k.equals("Accept-Encoding", ignoreCase = true)) conn.setRequestProperty(k, v)
                }
                val code = conn.responseCode
                val rawBytes = if (code == 304) {
                    ByteArray(0)
                } else {
                    runCatching {
                        (if (code < 400) conn.inputStream else conn.errorStream)?.use { it.readBytes() }
                    }.getOrNull() ?: ByteArray(0)
                }
                val headers = LinkedHashMap<String, String>()
                conn.headerFields.forEach { (k, v) ->
                    if (k != null && v.isNotEmpty()) headers[k.lowercase()] = v.joinToString(", ")
                }
                return HttpRes(code, rawBytes, headers)
            }

            // 1. Auth checks.
            assertEquals(401, get("/api/v1/connections/export", auth = null).code)
            assertEquals(401, get("/api/v1/connections/export", auth = "Bearer wrong").code)

            // 2. Disabled returns 403 export_disabled.
            val disabled = get("/api/v1/connections/export")
            assertEquals(403, disabled.code)
            assertEquals("export_disabled", disabled.json().objectAt("error")?.text("code"))

            // 3. Enable export and produce events; READ_ONLY permits GET export; verify snake_case instance_id and ETag.
            exportEnabled = true
            store.setExportEnabled(true)
            val t0 = 1_700_000_000_000L
            store.applyConnectionDelta(
                openCloseDelta(id = 10, startMs = t0, interceptMode = "pre_connect_drop", synCount = 3),
            )
            store.applyConnectionDelta(openCloseDelta(id = 11, startMs = t0 + 1_000L))

            val ok = get("/api/v1/connections/export?cursor=0&limit=1&instance_id=old-instance-id")
            assertEquals(200, ok.code)
            assertEquals("\"${store.instanceId}:1\"", ok.headers["etag"])
            val data = ok.json().objectAt("data")!!
            assertEquals(store.instanceId, data.text("instanceId"))
            assertEquals(true, data["gap"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("instance_changed", data.text("gapReason"))
            assertEquals(1L, data["nextCursor"]?.jsonPrimitive?.longOrNull)
            assertEquals(true, data["hasMore"]?.jsonPrimitive?.booleanOrNull)
            val first = data.arrayAt("connections")!![0] as JsonObject
            assertEquals("pre_connect_drop", first.text("interceptMode"))
            assertEquals(3, first["synCount"]?.jsonPrimitive?.intOrNull)

            // 4. Negative cursor / wait_ms return 400 invalid_argument.
            assertEquals(400, get("/api/v1/connections/export?cursor=-5").code)
            assertEquals(400, get("/api/v1/connections/export?cursor=0&wait_ms=-1").code)

            // 5. ETag / 304 Not Modified: ONLY when If-None-Match matches AND page is empty/non-gap.
            val drain = get("/api/v1/connections/export?cursor=1&limit=10&instance_id=${store.instanceId}")
            assertEquals(200, drain.code)
            val caughtUpEtag = drain.headers["etag"]!!
            assertEquals("\"${store.instanceId}:2\"", caughtUpEtag)

            // Legacy client (no If-None-Match) ALWAYS receives 200 OK JSON.
            val legacyEmpty = get("/api/v1/connections/export?cursor=2&limit=10&instance_id=${store.instanceId}")
            assertEquals(200, legacyEmpty.code)
            assertEquals(0, legacyEmpty.json().objectAt("data")?.arrayAt("connections")?.size)

            // Upgraded client with matching If-None-Match receives 304 Not Modified with 0 bytes.
            val notModified = get(
                "/api/v1/connections/export?cursor=2&limit=10&instance_id=${store.instanceId}",
                extraHeaders = mapOf("If-None-Match" to caughtUpEtag),
            )
            assertEquals(304, notModified.code)
            assertEquals(0, notModified.body.size)
            assertEquals(caughtUpEtag, notModified.headers["etag"])

            // Once a new closed connection arrives, same If-None-Match receives 200 OK with new data & ETag.
            for (i in 12L..25L) {
                store.applyConnectionDelta(
                    openCloseDelta(
                        id = i,
                        startMs = t0 + i * 1_000L,
                        host = "telemetry-endpoint-$i.example.com",
                    ),
                )
            }
            val gzipped = get(
                "/api/v1/connections/export?cursor=2&limit=50&instance_id=${store.instanceId}",
                extraHeaders = mapOf(
                    "If-None-Match" to caughtUpEtag,
                    "Accept-Encoding" to "gzip",
                ),
            )
            assertEquals(200, gzipped.code)
            assertEquals("gzip", gzipped.headers["content-encoding"])
            assertEquals("Accept-Encoding", gzipped.headers["vary"])
            val gunzipped = GZIPInputStream(ByteArrayInputStream(gzipped.body)).use { it.readBytes() }
            assertTrue("Expected gzip (${gzipped.body.size}B) < raw (${gunzipped.size}B)", gzipped.body.size < gunzipped.size)
            val gzipJson = controllerJson.parseToJsonElement(gunzipped.toString(Charsets.UTF_8)).jsonObject
            assertEquals(14, gzipJson.objectAt("data")?.arrayAt("connections")?.size)

            // gzip;q=0 must NOT compress.
            val noGzip = get(
                "/api/v1/connections/export?cursor=2&limit=50&instance_id=${store.instanceId}",
                extraHeaders = mapOf("Accept-Encoding" to "gzip;q=0"),
            )
            assertEquals(200, noGzip.code)
            assertNull(noGzip.headers["content-encoding"])

            // 6. HTTP/1.1 Keep-Alive: reuse one raw TCP socket across 3 sequential requests + final close.
            Socket("127.0.0.1", server.listeningPort).use { sock ->
                sock.soTimeout = 5_000
                val out = sock.getOutputStream()
                val inp = BufferedInputStream(sock.getInputStream())

                fun readHttpResponse(): Pair<Int, Map<String, String>> {
                    fun readLine(): String {
                        val buf = ByteArrayOutputStream()
                        while (true) {
                            val b = inp.read()
                            if (b == -1) break
                            if (b == '\n'.code) break
                            if (b != '\r'.code) buf.write(b)
                        }
                        return buf.toString(Charsets.UTF_8.name())
                    }
                    val statusLine = readLine()
                    val code = statusLine.split(' ')[1].toInt()
                    val hdrs = LinkedHashMap<String, String>()
                    while (true) {
                        val line = readLine()
                        if (line.isEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) hdrs[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                    val len = hdrs["content-length"]?.toIntOrNull() ?: 0
                    if (code != 304 && len > 0) {
                        val discard = ByteArray(len)
                        var read = 0
                        while (read < len) {
                            val n = inp.read(discard, read, len - read)
                            assertTrue(n > 0)
                            read += n
                        }
                    }
                    return code to hdrs
                }

                // Request 1: export 200 keep-alive
                val latestEtag = "\"${store.instanceId}:16\""
                out.write(
                    (
                        "GET /api/v1/connections/export?cursor=16&limit=10&instance_id=${store.instanceId} HTTP/1.1\r\n" +
                            "Host: 127.0.0.1\r\n" +
                            "Authorization: Bearer $token\r\n" +
                            "Connection: keep-alive\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val (c1, h1) = readHttpResponse()
                assertEquals(200, c1)
                assertEquals("keep-alive", h1["connection"])
                assertEquals(latestEtag, h1["etag"])

                // Request 2 on SAME socket: 304 Not Modified keep-alive
                out.write(
                    (
                        "GET /api/v1/connections/export?cursor=16&limit=10&instance_id=${store.instanceId} HTTP/1.1\r\n" +
                            "Host: 127.0.0.1\r\n" +
                            "Authorization: Bearer $token\r\n" +
                            "If-None-Match: $latestEtag\r\n" +
                            "Connection: keep-alive\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val (c2, h2) = readHttpResponse()
                assertEquals(304, c2)
                assertEquals("keep-alive", h2["connection"])

                // Request 3 on SAME socket: ping with Connection: close
                out.write(
                    (
                        "GET /api/v1/ping HTTP/1.1\r\n" +
                            "Host: 127.0.0.1\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val (c3, h3) = readHttpResponse()
                assertEquals(200, c3)
                assertEquals("close", h3["connection"])
                assertEquals(-1, inp.read())
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun legacyControllerConfigAndStatusJsonDecodeSafelyAndRequestRecordOmitsNullDefaults() {
        val legacyConfigJson = """
            {
              "enabled": true,
              "bindAddress": "0.0.0.0",
              "port": 19091,
              "token": "0123456789abcdef",
              "keepAliveInBackground": true,
              "accessMode": "READ_ONLY",
              "redactSecrets": true
            }
        """.trimIndent()
        val decodedConfig = SharedJson.codec.decodeFromString(ControllerConfig.serializer(), legacyConfigJson)
        assertFalse(decodedConfig.requestExportEnabled)

        val legacyStatusJson = """{"running":true,"bindAddress":"0.0.0.0","port":19091}"""
        val decodedStatus = SharedJson.codec.decodeFromString(ControllerStatus.serializer(), legacyStatusJson)
        assertNull(decodedStatus.exportInstanceId)
        assertEquals(0, decodedStatus.exportBufferedCount)
        assertEquals(4096, decodedStatus.exportBufferCapacity)
        assertEquals(0L, decodedStatus.exportLatestSeq)
        assertEquals(0L, decodedStatus.exportTotalServed)
        assertEquals(0L, decodedStatus.exportLastPollAtMs)
        assertEquals(0, decodedStatus.exportActiveWaiters)

        val rec = RequestRecord(id = 1L, startMs = 1_700_000_000_000L, chains = listOf("DIRECT"))
        val encoded = SharedJson.codec.encodeToString(rec)
        assertFalse(encoded.contains("interceptMode"))
        assertFalse(encoded.contains("synCount"))
    }

    @Test
    fun preConnectDropFinalSynCountFromEndedIsExportedAndFoldedInUi() {
        val store = ObservabilityStore(maxRequests = 20, maxDns = 20, maxExportRecords = 32)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        // Two separate pre_connect_drop attempts (0 B) open with synCount=1 and settle with final synCount in `ended`.
        val open1 = json.parseToJsonElement(
            """{"opened":[{"id":1,"start":$t0,"network":"tcp","sourceIp":"172.19.0.1","sourcePort":41001,"destinationPort":443,"host":"ads.xiaomi.com","inboundType":"tun","process":"com.android.deskclock","uid":10100,"chains":["REJECT-DROP"],"rule":"DOMAIN","rulePayload":"ads.xiaomi.com","upload":0,"download":0,"interceptMode":"pre_connect_drop","synCount":1}]}""",
        ).jsonObject
        val close1 = json.parseToJsonElement(
            """{"ended":[{"id":1,"reason":"finished","endedAt":${t0 + 15_000L},"synCount":4}],"closed":[1]}""",
        ).jsonObject
        val open2 = json.parseToJsonElement(
            """{"opened":[{"id":2,"start":${t0 + 20_000L},"network":"tcp","sourceIp":"172.19.0.1","sourcePort":41002,"destinationPort":443,"host":"ads.xiaomi.com","inboundType":"tun","process":"com.android.deskclock","uid":10100,"chains":["REJECT-DROP"],"rule":"DOMAIN","rulePayload":"ads.xiaomi.com","upload":0,"download":0,"interceptMode":"pre_connect_drop","synCount":1}]}""",
        ).jsonObject
        val close2 = json.parseToJsonElement(
            """{"ended":[{"id":2,"reason":"finished","endedAt":${t0 + 35_000L},"synCount":2}],"closed":[2]}""",
        ).jsonObject

        store.applyConnectionDelta(open1)
        store.applyConnectionDelta(close1)
        store.applyConnectionDelta(open2)
        store.applyConnectionDelta(close2)

        // UI folds both attempts within 5-minute window as 0 B REJECT-DROP.
        val ui = store.queryRequestsFiltered(filterMode = RequestFilterMode.ALL)
        assertEquals(1, ui.totalCount)
        val folded = ui.items.first()
        assertEquals(2, folded.collapsedCount)
        assertEquals(0L, folded.upload)
        assertEquals(0L, folded.download)
        assertEquals("pre_connect_drop", folded.effectiveInterceptMode)
        assertEquals(6, folded.synCount)

        // Export sees both raw attempts with exact per-attempt synCount and interceptMode.
        val exported = store.exportClosedConnections(cursor = 0L, limit = 10)
        assertEquals(2, exported.items.size)
        assertEquals(4, exported.items[0].record.synCount)
        assertEquals("pre_connect_drop", exported.items[0].record.effectiveInterceptMode)
        assertEquals(0L, exported.items[0].record.upload)
        assertEquals(2, exported.items[1].record.synCount)
        assertEquals("pre_connect_drop", exported.items[1].record.effectiveInterceptMode)
    }
}
