package io.concordsurge.ui.mitm

import io.concordsurge.data.UiPrefs
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.shared.model.MitmExchangeSummary
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.MitmQueryPage
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.PendingConsentModule
import io.concordsurge.ui.applyMitmSearchStart
import io.concordsurge.ui.canAcceptMitmPagination
import io.concordsurge.ui.consumePendingModuleConsent
import io.concordsurge.ui.dismissPendingModuleConsent
import io.concordsurge.ui.shouldSyncSubscriptionSchedule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter
import java.util.Base64

class HttpExportFormatterTest {

    private fun sampleDetail(
        method: String = "POST",
        url: String = "https://api.example.com/v1/items?q=hello%20world&tag=a'b",
        status: Int = 200,
        contentType: String = "application/json",
    ): MitmExchangeDetail = MitmExchangeDetail(
        summary = MitmExchangeSummary(
            id = 42L,
            start = "2026-05-01T10:00:00Z",
            durationMs = 180L,
            method = method,
            url = url,
            status = status,
            requestSize = 32L,
            responseSize = 64L,
            host = "api.example.com",
            path = "/v1/items?q=hello%20world&tag=a'b",
            contentType = contentType,
            statusClass = "2xx",
        ),
        proto = "h2",
        reason = "OK",
        ttfbMs = 70L,
        requestHeaders = linkedMapOf(
            ":authority" to listOf("api.example.com"),
            "Host" to listOf("api.example.com"),
            "Content-Length" to listOf("32"),
            "Content-Type" to listOf("application/json"),
            "X-Note" to listOf("it's a test"),
        ),
        responseHeaders = linkedMapOf(
            "Content-Type" to listOf("application/json; charset=utf-8"),
            "X-Server" to listOf("concord"),
        ),
    )

    @Test
    fun formatCurlEscapesSingleQuotesSkipsPseudoHeadersAndIncludesBody() {
        val detail = sampleDetail()
        val reqBodyText = """{"name":"O'Brien","ok":true}"""
        val reqBody = MitmBodyPayload(
            dataBase64 = Base64.getEncoder().encodeToString(reqBodyText.toByteArray(Charsets.UTF_8)),
        )

        val curl = HttpExportFormatter.formatCurl(detail, reqBody)

        assertTrue(curl.startsWith("curl -X 'POST' "))
        assertTrue(curl.contains("tag=a'\\''b"))
        assertTrue(curl.contains("-H 'Content-Type: application/json'"))
        assertTrue(curl.contains("-H 'X-Note: it'\\''s a test'"))
        assertFalse(curl.contains(":authority"))
        assertFalse(curl.contains("Content-Length:"))
        assertFalse(curl.contains("-H 'Host:"))
        assertTrue(curl.contains("--data-raw '{\"name\":\"O'\\''Brien\",\"ok\":true}'"))
    }

    @Test
    fun formatHarProducesValidHar12WithTextAndBase64Bodies() {
        val textDetail = sampleDetail()
        val reqText = """{"hello":"world"}"""
        val respText = """{"status":"ok"}"""

        val pngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        )
        val imgDetail = sampleDetail(
            method = "GET",
            url = "https://cdn.example.com/pixel.png",
            contentType = "image/png",
        )

        val harStr = HttpExportFormatter.formatHar(
            listOf(
                HarExchangeInput(
                    detail = textDetail,
                    requestBody = MitmBodyPayload(Base64.getEncoder().encodeToString(reqText.toByteArray())),
                    responseBody = MitmBodyPayload(Base64.getEncoder().encodeToString(respText.toByteArray())),
                ),
                HarExchangeInput(
                    detail = imgDetail,
                    responseBody = MitmBodyPayload(Base64.getEncoder().encodeToString(pngBytes)),
                ),
            ),
        )

        val root = Json.parseToJsonElement(harStr).jsonObject
        val log = root["log"]!!.jsonObject
        assertEquals("1.2", log["version"]!!.jsonPrimitive.content)
        assertEquals("Concord Surge", log["creator"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val entries = log["entries"]!!.jsonArray
        assertEquals(2, entries.size)

        // Entry 0: JSON text
        val e0 = entries[0].jsonObject
        assertEquals("2026-05-01T10:00:00Z", e0["startedDateTime"]!!.jsonPrimitive.content)
        assertEquals(180L, e0["time"]!!.jsonPrimitive.content.toLong())
        val req0 = e0["request"]!!.jsonObject
        assertEquals("HTTP/2", req0["httpVersion"]!!.jsonPrimitive.content)
        val qs = req0["queryString"]!!.jsonArray
        assertEquals(2, qs.size)
        assertEquals("q", qs[0].jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("hello world", qs[0].jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals(reqText, req0["postData"]!!.jsonObject["text"]!!.jsonPrimitive.content)
        val resp0Content = e0["response"]!!.jsonObject["content"]!!.jsonObject
        assertEquals(respText, resp0Content["text"]!!.jsonPrimitive.content)
        assertNull(resp0Content["encoding"])

        // Entry 1: binary PNG encoded as base64
        val e1 = entries[1].jsonObject
        val resp1Content = e1["response"]!!.jsonObject["content"]!!.jsonObject
        assertEquals("base64", resp1Content["encoding"]!!.jsonPrimitive.content)
        assertEquals(Base64.getEncoder().encodeToString(pngBytes), resp1Content["text"]!!.jsonPrimitive.content)
        assertEquals("image/png", resp1Content["mimeType"]!!.jsonPrimitive.content)
    }

    @Test
    fun rewriteAndMapLocalTemplatesEscapeRegexAndUseResponseSnippet() {
        val detail = sampleDetail(url = "https://api.example.com/v1/ads.json?foo=1")
        val urlTpl = HttpExportFormatter.buildUrlRewriteTemplate(detail)
        assertEquals("^https://api\\.example\\.com/v1/ads\\.json - reject", urlTpl)

        val headerTpl = HttpExportFormatter.buildHeaderRewriteTemplate(detail)
        assertTrue(headerTpl.startsWith("http-request ^https://api\\.example\\.com/v1/ads\\.json header-add"))

        val mapLocalTpl = HttpExportFormatter.buildMapLocalTemplate(
            detail,
            MitmBodyPayload(Base64.getEncoder().encodeToString("""{"ads":[]}""".toByteArray())),
        )
        assertTrue(mapLocalTpl.contains("data-type=text"))
        assertTrue(mapLocalTpl.contains("status-code=200"))
        assertTrue(mapLocalTpl.contains("""data="{\"ads\":[]}""""))
    }

    @Test
    fun formatCurlHandlesNewlinesSparseNulNulAtByte513AndInvalidUtf8Safely() {
        val detail = sampleDetail()

        // Multiline text with single quotes stays single-quoted --data-raw.
        val multiline = "line1 'quoted'\nline2\nline3"
        val multilineCurl = HttpExportFormatter.formatCurl(
            detail,
            MitmBodyPayload(Base64.getEncoder().encodeToString(multiline.toByteArray(Charsets.UTF_8))),
        )
        assertTrue(multilineCurl.contains("--data-raw 'line1 '\\''quoted'\\''\nline2\nline3'"))
        assertFalse(multilineCurl.contains("base64 -d"))

        // Sparse NUL (1 NUL in 1000 ASCII bytes) must be detected as binary and piped via printf | base64 -d.
        val sparseNul = ByteArray(1000) { 'x'.code.toByte() }.also { it[50] = 0x00 }
        assertTrue(HttpExportFormatter.looksBinary(sparseNul))
        val sparseCurl = HttpExportFormatter.formatCurl(
            detail,
            MitmBodyPayload(Base64.getEncoder().encodeToString(sparseNul)),
        )
        val sparseB64 = Base64.getEncoder().encodeToString(sparseNul)
        assertTrue(sparseCurl.startsWith("printf '%s' '$sparseB64' | base64 -d | curl -X 'POST'"))
        assertTrue(sparseCurl.endsWith("--data-binary @-"))

        // NUL at 513th byte (index 512, past old 512B sampling window) must be detected as binary.
        val nulAt513 = ByteArray(600) { 'a'.code.toByte() }.also { it[512] = 0x00 }
        assertTrue(HttpExportFormatter.looksBinary(nulAt513))
        val curl513 = HttpExportFormatter.formatCurl(
            detail,
            MitmBodyPayload(Base64.getEncoder().encodeToString(nulAt513)),
        )
        assertTrue(curl513.contains("| base64 -d | curl "))
        assertTrue(curl513.endsWith("--data-binary @-"))

        // Invalid UTF-8 bytes must be detected as binary.
        val invalidUtf8 = byteArrayOf('h'.code.toByte(), 'i'.code.toByte(), 0xFF.toByte(), 0xFE.toByte())
        assertTrue(HttpExportFormatter.looksBinary(invalidUtf8))
        val invalidUtf8Curl = HttpExportFormatter.formatCurl(
            detail,
            MitmBodyPayload(Base64.getEncoder().encodeToString(invalidUtf8)),
        )
        assertTrue(invalidUtf8Curl.contains("| base64 -d | curl "))
        assertTrue(invalidUtf8Curl.endsWith("--data-binary @-"))
    }

    @Test
    fun harStreamingAndMissingBodyCommentsDifferentiateEmptyFromOmitted() {
        val detailWithOmitted = sampleDetail()
        val detailEmptyResp = sampleDetail().copy(
            summary = sampleDetail().summary.copy(id = 43L, requestSize = 0L, responseSize = 0L),
        )

        val sw = StringWriter()
        HttpExportFormatter.HarStreamWriter(sw).use { writer ->
            writer.writeEntry(
                HarExchangeInput(
                    detail = detailWithOmitted,
                    requestBody = null,
                    responseBody = null,
                    requestBodyOmittedReason = "request body omitted: exceeded budget",
                    responseBodyOmittedReason = "response body omitted: exceeded budget",
                ),
            )
            writer.writeEntry(
                HarExchangeInput(
                    detail = detailEmptyResp,
                    requestBody = null,
                    responseBody = null,
                ),
            )
            assertEquals(2, writer.count)
        }

        val root = Json.parseToJsonElement(sw.toString()).jsonObject
        val entries = root["log"]!!.jsonObject["entries"]!!.jsonArray
        assertEquals(2, entries.size)

        // Entry 0: omitted bodies have explicit comments instead of fake text="".
        val e0ReqPost = entries[0].jsonObject["request"]!!.jsonObject["postData"]!!.jsonObject
        assertEquals("request body omitted: exceeded budget", e0ReqPost["comment"]!!.jsonPrimitive.content)
        val e0RespContent = entries[0].jsonObject["response"]!!.jsonObject["content"]!!.jsonObject
        assertNull(e0RespContent["text"])
        assertEquals("response body omitted: exceeded budget", e0RespContent["comment"]!!.jsonPrimitive.content)

        // Entry 1: genuinely 0-byte response writes text="".
        val e1RespContent = entries[1].jsonObject["response"]!!.jsonObject["content"]!!.jsonObject
        assertEquals("", e1RespContent["text"]!!.jsonPrimitive.content)
        assertNull(e1RespContent["comment"])
    }

    @Test
    fun flattenJsonTreeDeterministicallyCapsAtLimitAndUiPrefsDistinguishesDefaultLayout() {
        val bigArray = buildJsonArray {
            repeat(800) { idx ->
                add(buildJsonObject { put("i", idx) })
            }
        }
        val flat = flattenJsonTree(bigArray, expanded = mapOf("$" to true), maxNodes = 600)
        assertEquals(600, flat.rows.size)
        assertTrue(flat.truncated)
        assertEquals("$", flat.rows.first().path)

        val collapsed = flattenJsonTree(bigArray, expanded = mapOf("$" to false), maxNodes = 600)
        assertEquals(1, collapsed.rows.size)
        assertFalse(collapsed.truncated)

        // UiPrefs snapshot distinguishes explicit default layout from legacy backup omitting the field.
        val defaultSnapJson = UiPrefs.encodeSnapshot(
            batteryHintDismissed = true,
            dnsHintDismissed = false,
            rawHomeCardLayout = null,
        )
        val decodedDefault = UiPrefs.decodeSnapshot(defaultSnapJson)!!
        assertNull(decodedDefault.homeCardLayoutEncoded)
        assertTrue(decodedDefault.resetHomeCardLayoutToDefault)

        val legacySnap = UiPrefs.decodeSnapshot("""{"batteryHintDismissed":true}""")!!
        assertNull(legacySnap.homeCardLayoutEncoded)
        assertFalse(legacySnap.resetHomeCardLayoutToDefault)
    }

    @Test
    fun flattenJsonTreePreventsPathCollisionsAcrossDotsBracketsSlashesTildesAndEmptyKeys() {
        val tricky = Json.parseToJsonElement(
            """
            {
              "a.b": 1,
              "a": { "b": 2 },
              "arr[0]": 3,
              "arr": [4],
              "x/y": 5,
              "x~1y": 6,
              "x": { "y": 7 },
              "": 8,
              "k:": 9,
              "0": 10
            }
            """.trimIndent(),
        )
        // Expand every single container node so every leaf & container enters LazyColumn simultaneously.
        val expandedAll = mapOf(
            "$" to true,
            "$/k:a" to true,
            "$/k:arr" to true,
            "$/k:x" to true,
        )
        val flat = flattenJsonTree(tricky, expanded = expandedAll, maxNodes = 600)
        val paths = flat.rows.map { it.path }
        assertEquals("Every JSON tree row must have a unique LazyColumn key path: $paths", paths.size, paths.toSet().size)
        // Confirm all nested children are present alongside colliding top-level keys.
        assertTrue("$/k:a.b" in paths)
        assertTrue("$/k:a/k:b" in paths)
        assertTrue("$/k:arr[0]" in paths)
        assertTrue("$/k:arr/i:0" in paths)
        assertTrue("$/k:x~1y" in paths)
        assertTrue("$/k:x~01y" in paths)
        assertTrue("$/k:x/k:y" in paths)
        assertTrue("$/k:" in paths)
    }

    @Test
    fun moduleConsentStateConsumesAtomicallyAndHarExportBlocksStaleFailedFilter() {
        val mod = MitmModuleItem(name = "high-priv", title = "High Priv")
        val state = MutableStateFlow(
            MainUiState(
                pendingConsentModule = PendingConsentModule(module = mod, contentSha256 = "sha-abc"),
            ),
        )

        // Confirm with matching (name, sha) succeeds and atomically clears pending consent.
        val consumed = consumePendingModuleConsent(state, "high-priv", "sha-abc")
        assertEquals("sha-abc", consumed?.contentSha256)
        assertNull(state.value.pendingConsentModule)

        // Re-confirming after consumption fails closed.
        assertNull(consumePendingModuleConsent(state, "high-priv", "sha-abc"))

        // Mismatched sha clears pending consent and refuses.
        state.value = state.value.copy(
            pendingConsentModule = PendingConsentModule(module = mod, contentSha256 = "sha-v2"),
        )
        assertNull(consumePendingModuleConsent(state, "high-priv", "sha-v1"))
        assertNull(state.value.pendingConsentModule)

        // Dismiss clears pending consent cleanly.
        state.value = state.value.copy(
            pendingConsentModule = PendingConsentModule(module = mod, contentSha256 = "sha-v3"),
        )
        dismissPendingModuleConsent(state)
        assertNull(state.value.pendingConsentModule)

        // HAR export gating: must be disabled when query failed or generation mismatches.
        val sampleEx = sampleDetail().summary
        val staleFailed = MainUiState(
            mitmGlobalExchanges = listOf(sampleEx),
            mitmSearchLoading = false,
            mitmSearchGeneration = 2L,
            mitmSearchSucceededGeneration = 1L,
            mitmSearchError = "RPC failed",
        )
        assertFalse(staleFailed.canExportFilteredMitmHar)

        val validFresh = MainUiState(
            mitmGlobalExchanges = listOf(sampleEx),
            mitmSearchLoading = false,
            mitmSearchGeneration = 2L,
            mitmSearchSucceededGeneration = 2L,
            mitmSearchError = null,
        )
        assertTrue(validFresh.canExportFilteredMitmHar)
    }

    @Test
    fun settingsLoadErrorBlocksSubscriptionScheduleSync() {
        val profiles = listOf(
            ProfileItem(id = "p1", name = "sub.yaml", sourceUrl = "https://sub.example.com/1", active = true),
        )
        assertFalse(shouldSyncSubscriptionSchedule(null, profiles))
        assertFalse(shouldSyncSubscriptionSchedule(SettingsState(loadError = "core IPC error"), profiles))
        assertFalse(shouldSyncSubscriptionSchedule(SettingsState(loadError = null), emptyList()))
        assertTrue(shouldSyncSubscriptionSchedule(SettingsState(loadError = null), profiles))
    }

    @Test
    fun mitmFilterSwitchClearsStaleCursorAndRejectsStaleOrCompetingPagination() {
        val sampleEx = sampleDetail().summary
        val healthyFilterA = MainUiState(
            mitmSearchText = "filterA",
            mitmGlobalExchanges = listOf(sampleEx),
            mitmQueryPage = MitmQueryPage(
                exchanges = listOf(sampleEx),
                nextBefore = 100L,
            ),
            mitmSearchLoading = false,
            mitmSearchError = null,
            mitmSearchGeneration = 3L,
            mitmSearchSucceededGeneration = 3L,
        )

        // Valid pagination cursor on healthy state is accepted.
        assertTrue(canAcceptMitmPagination(healthyFilterA, before = 100L))
        // Stale/wrong cursor is rejected.
        assertFalse(canAcceptMitmPagination(healthyFilterA, before = 99L))

        // Switching to Filter B (before == null) immediately clears mitmQueryPage (drops nextBefore)
        // and mitmGlobalExchanges, and bumps mitmSearchGeneration.
        val startedFilterB = applyMitmSearchStart(
            cur = healthyFilterA,
            text = "filterB",
            method = "GET",
            status = null,
            kind = null,
            host = null,
            app = null,
            rewritten = null,
            slowMs = null,
            before = null,
        )
        assertEquals(4L, startedFilterB.mitmSearchGeneration)
        assertTrue(startedFilterB.mitmSearchLoading)
        assertNull(startedFilterB.mitmQueryPage.nextBefore)
        assertTrue(startedFilterB.mitmQueryPage.exchanges.isEmpty())
        assertTrue(startedFilterB.mitmGlobalExchanges.isEmpty())

        // Old Filter A cursor (100L) MUST be rejected while Filter B is loading or if Filter B fails!
        assertFalse(canAcceptMitmPagination(startedFilterB, before = 100L))
        val failedFilterB = startedFilterB.copy(
            mitmSearchLoading = false,
            mitmSearchError = "RPC timeout",
        )
        assertFalse(canAcceptMitmPagination(failedFilterB, before = 100L))

        // Even if error were somehow null while generations mismatch, pagination is still rejected.
        val genMismatch = healthyFilterA.copy(mitmSearchGeneration = 4L, mitmSearchSucceededGeneration = 3L)
        assertFalse(canAcceptMitmPagination(genMismatch, before = 100L))

        // Valid pagination start (before = 100L) preserves existing rows & cursor until page arrives.
        val paginatingFilterA = applyMitmSearchStart(
            cur = healthyFilterA,
            text = "filterA",
            method = null,
            status = null,
            kind = null,
            host = null,
            app = null,
            rewritten = null,
            slowMs = null,
            before = 100L,
        )
        assertEquals(4L, paginatingFilterA.mitmSearchGeneration)
        assertEquals(1, paginatingFilterA.mitmGlobalExchanges.size)
        assertEquals(100L, paginatingFilterA.mitmQueryPage.nextBefore)
        // Duplicate click while pagination is in flight is rejected.
        assertFalse(canAcceptMitmPagination(paginatingFilterA, before = 100L))
    }
}
