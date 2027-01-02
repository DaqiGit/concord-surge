package io.concordsurge.ui.mitm

import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.shared.model.MitmExchangeSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
}
