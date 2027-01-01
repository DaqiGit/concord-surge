package io.concordsurge.core.controller

import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.shared.model.ControllerAccessMode
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.SharedJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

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
    fun disabledByDefaultDoesNotBufferAndRejectsExport() {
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
    fun exportsUnfoldedRawClosedConnectionsWithoutAffectingUiFolding() {
        val store = ObservabilityStore(maxRequests = 5, maxDns = 5, maxExportRecords = 64)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        // Burst 5 REJECT-DROP events for the same app/host/port within 5 minutes, plus 1 normal DIRECT.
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
        assertEquals(listOf(5L, 6L), page2.items.map { it.record.id })

        // Clearing UI history does not disturb export buffer.
        store.clearHistory()
        assertEquals(0, store.closedRecords().size)
        val page3 = store.exportClosedConnections(cursor = 4L, limit = 10)
        assertEquals(listOf(5L, 6L), page3.items.map { it.seq })

        // Verify JSON fields on exported items.
        val jsonResp = exportConnectionsResponse(
            store = store,
            exportEnabled = true,
            args = ControllerArgs(jsonOf("cursor" to 0, "limit" to 2)),
            packageResolver = { uid -> if (uid == 10123) "com.example.pkg" else null },
        )
        assertEquals(store.instanceId, jsonResp.text("instanceId"))
        assertEquals(2L, jsonResp["nextCursor"]?.jsonPrimitive?.longOrNull)
        assertEquals(true, jsonResp["hasMore"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, jsonResp["gap"]?.jsonPrimitive?.booleanOrNull)
        val items = jsonResp.arrayAt("connections")!!
        assertEquals(2, items.size)
        val first = items[0] as JsonObject
        assertEquals(1L, first["seq"]?.jsonPrimitive?.longOrNull)
        assertEquals("com.example.pkg", first.text("packageName"))
        assertEquals("DIRECT", first.text("exitNode"))
        assertEquals(128L, first["upload"]?.jsonPrimitive?.longOrNull)
        assertEquals(512L, first["download"]?.jsonPrimitive?.longOrNull)
        assertNull(first.present("interceptMode"))
        val second = items[1] as JsonObject
        assertEquals("post_handshake_hold", second.text("interceptMode"))
        assertEquals("REJECT-DROP", second.text("exitNode"))
    }

    @Test
    fun boundedBufferReportsExactGapAndDroppedCountWithoutDoubleReporting() {
        val store = ObservabilityStore(maxRequests = 10, maxDns = 10, maxExportRecords = 4)
        store.setExportEnabled(true)
        val t0 = 1_700_000_000_000L

        // Produce 2 events and consume them.
        for (i in 1L..2L) {
            store.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 1_000L))
        }
        val p1 = store.exportClosedConnections(cursor = 0L, limit = 10)
        assertEquals(2L, p1.nextCursor)
        assertFalse(p1.gap)

        // Produce 7 more events (seq 3..9); buffer capacity is 4, so buffer keeps [6, 7, 8, 9], evicting 3, 4, 5.
        for (i in 3L..9L) {
            store.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 1_000L))
        }

        val p2 = store.exportClosedConnections(cursor = p1.nextCursor, limit = 2)
        assertTrue(p2.gap)
        assertEquals("cursor_expired", p2.gapReason)
        assertEquals(3L, p2.droppedCount) // seqs 3, 4, 5 lost
        assertEquals(listOf(6L, 7L), p2.items.map { it.seq })
        assertEquals(7L, p2.nextCursor)
        assertTrue(p2.hasMore)
        assertEquals(4, p2.bufferedCount)
        assertEquals(4, p2.bufferCapacity)

        // Next page from nextCursor=7 must NOT re-report the gap.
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

        // Disable: buffer cleared; 3 events occur while disabled (not buffered).
        store.setExportEnabled(false)
        assertEquals(0, store.exportClosedConnections(cursor = 0L).bufferedCount)
        for (i in 3L..5L) {
            store.applyConnectionDelta(openCloseDelta(id = i, startMs = t0 + i * 1_000L))
        }
        assertEquals(0, store.exportClosedConnections(cursor = 0L).bufferedCount)

        // Re-enable and emit 1 new event.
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

        // Simulate core restart -> fresh ObservabilityStore instance.
        val store2 = ObservabilityStore(maxExportRecords = 16)
        store2.setExportEnabled(true)
        assertNotEquals(store1.instanceId, store2.instanceId)
        store2.applyConnectionDelta(openCloseDelta(id = 1, startMs = t0 + 20_000L))
        store2.applyConnectionDelta(openCloseDelta(id = 2, startMs = t0 + 21_000L))

        // With previous instanceId passed: explicit instance_changed gap and starts from seq 1 of new instance.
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

        // Without instanceId passed, cursor=5 > latestSeq=2 still detects cursor_ahead and recovers.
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

        // Upstream watch stream dropped 4 events before event #2 arrived.
        store.recordExportStreamGap(4L, reason = "stream_dropped")
        store.applyConnectionDelta(openCloseDelta(id = 2, startMs = t0 + 2_000L))

        val p2 = store.exportClosedConnections(cursor = p1.nextCursor, limit = 10)
        assertTrue(p2.gap)
        assertEquals("stream_dropped", p2.gapReason)
        assertEquals(4L, p2.droppedCount)
        assertEquals(listOf(2L), p2.items.map { it.seq })

        // Subsequent poll does not re-report the stream gap.
        store.applyConnectionDelta(openCloseDelta(id = 3, startMs = t0 + 3_000L))
        val p3 = store.exportClosedConnections(cursor = p2.nextCursor, limit = 10)
        assertFalse(p3.gap)
        assertEquals(0L, p3.droppedCount)
        assertEquals(listOf(3L), p3.items.map { it.seq })
    }

    @Test
    fun httpServerEnforcesAuthAllowsReadOnlyAndServesExportEndpoint() {
        val token = "abcdef0123456789abcdef0123456789"
        val store = ObservabilityStore(maxExportRecords = 16)
        var exportEnabled = false
        val server = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            accessMode = { ControllerAccessMode.READ_ONLY },
            run = { tool, args ->
                when (tool.name) {
                    "export_connections" -> exportConnectionsResponse(store, exportEnabled, args)
                    else -> jsonOf("tool" to tool.name)
                }
            },
        )
        server.start()
        try {
            fun get(path: String, auth: String? = "Bearer $token"): Pair<Int, JsonObject> {
                val conn = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                if (auth != null) conn.setRequestProperty("Authorization", auth)
                val code = conn.responseCode
                val body = (if (code < 400) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                return code to controllerJson.parseToJsonElement(body).jsonObject
            }

            // Missing or wrong token rejected with 401.
            assertEquals(401, get("/api/v1/connections/export", auth = null).first)
            assertEquals(401, get("/api/v1/connections/export", auth = "Bearer wrong").first)

            // Disabled returns 403 export_disabled.
            val (disabledCode, disabledJson) = get("/api/v1/connections/export")
            assertEquals(403, disabledCode)
            assertEquals("export_disabled", disabledJson.objectAt("error")?.text("code"))

            // Enable export and produce events; READ_ONLY mode permits GET /api/v1/connections/export.
            exportEnabled = true
            store.setExportEnabled(true)
            val t0 = 1_700_000_000_000L
            store.applyConnectionDelta(openCloseDelta(id = 10, startMs = t0, interceptMode = "pre_connect_drop", synCount = 3))
            store.applyConnectionDelta(openCloseDelta(id = 11, startMs = t0 + 1_000L))

            val (okCode, okJson) = get("/api/v1/connections/export?cursor=0&limit=1")
            assertEquals(200, okCode)
            val data = okJson.objectAt("data")!!
            assertEquals(store.instanceId, data.text("instanceId"))
            assertEquals(1L, data["nextCursor"]?.jsonPrimitive?.longOrNull)
            assertEquals(true, data["hasMore"]?.jsonPrimitive?.booleanOrNull)
            val conns = data.arrayAt("connections")!!
            assertEquals(1, conns.size)
            val first = conns[0] as JsonObject
            assertEquals("pre_connect_drop", first.text("interceptMode"))
            assertEquals(3, first["synCount"]?.jsonPrimitive?.intOrNull)

            // Negative cursor returns 400 invalid_argument.
            val (badCode, badJson) = get("/api/v1/connections/export?cursor=-5")
            assertEquals(400, badCode)
            assertEquals("invalid_argument", badJson.objectAt("error")?.text("code"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun legacyControllerConfigJsonDefaultsRequestExportEnabledToFalse() {
        val legacyJson = """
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
        val decoded = SharedJson.codec.decodeFromString(ControllerConfig.serializer(), legacyJson)
        assertFalse(decoded.requestExportEnabled)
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
