package io.concordsurge.ui.mitm

import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.shared.model.MitmExchangeSummary
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpBodyChunkingTest {

    @Test
    fun chunkBodyLinesPreservesAllContentAcrossBoundaries() {
        assertEquals(emptyList<String>(), HttpInspectorFormatters.chunkBodyLines(""))

        val single = "hello world"
        assertEquals(listOf(single), HttpInspectorFormatters.chunkBodyLines(single, linesPerChunk = 40))

        val exact40 = (1..40).joinToString("\n") { "line-$it" }
        val exactChunks = HttpInspectorFormatters.chunkBodyLines(exact40, linesPerChunk = 40)
        assertEquals(1, exactChunks.size)
        assertEquals(exact40, exactChunks.joinToString("\n"))

        val lines125 = (1..125).joinToString("\n") { "row $it: payload" } + "\n"
        val chunks = HttpInspectorFormatters.chunkBodyLines(lines125, linesPerChunk = 40)
        // 126 split lines (including trailing empty line) -> 4 chunks (40 + 40 + 40 + 6)
        assertEquals(4, chunks.size)
        assertEquals(40, chunks[0].split('\n').size)
        assertEquals(40, chunks[1].split('\n').size)
        assertEquals(40, chunks[2].split('\n').size)
        assertEquals(6, chunks[3].split('\n').size)
        assertEquals(lines125, chunks.joinToString("\n"))
    }

    @Test
    fun decodeBodyHandlesJsonAutoPrettyLargeJsonAndBinaryHexPreview() {
        // Small JSON auto-pretty-prints
        val jsonRaw = """{"ok":true,"count":42,"items":["a","b"]}"""
        val jsonPayload = MitmBodyPayload(dataBase64 = b64(jsonRaw.toByteArray(Charsets.UTF_8)))
        val decodedJson = HttpInspectorFormatters.decodeBody(jsonPayload)
        assertTrue(decodedJson.isJson)
        assertFalse(decodedJson.isBinary)
        assertTrue(decodedJson.autoPrettyApplied)
        assertEquals(jsonRaw, decodedJson.rawText)
        assertTrue(decodedJson.formattedText.contains("\n"))
        assertTrue(decodedJson.formattedText.contains("\"count\": 42"))

        // Large JSON (> 128 KB, <= 256 KB) skips auto-pretty-print to keep fast decode
        val bigPad = "x".repeat(AUTO_PRETTY_JSON_MAX_BYTES + 2048)
        val bigJson = """{"blob":"$bigPad"}"""
        val decodedBig = HttpInspectorFormatters.decodeBody(
            MitmBodyPayload(dataBase64 = b64(bigJson.toByteArray(Charsets.UTF_8))),
        )
        assertTrue(decodedBig.isJson)
        assertFalse(decodedBig.autoPrettyApplied)
        assertEquals(bigJson, decodedBig.formattedText)
        assertTrue(decodedBig.note.contains("128 KB"))

        // Binary payload produces hex preview
        val bin = ByteArray(300) { idx -> (idx % 16).toByte() }
        val decodedBin = HttpInspectorFormatters.decodeBody(MitmBodyPayload(dataBase64 = b64(bin)))
        assertTrue(decodedBin.isBinary)
        assertFalse(decodedBin.isJson)
        assertTrue(decodedBin.rawText.startsWith("00 01 02 03"))
        assertTrue(decodedBin.note.contains("十六进制"))

        // Truncated > 256 KB preview cap
        val hugeText = "A".repeat(MAX_BODY_PREVIEW_BYTES + 1024)
        val decodedHuge = HttpInspectorFormatters.decodeBody(
            MitmBodyPayload(dataBase64 = b64(hugeText.toByteArray(Charsets.UTF_8))),
        )
        assertEquals(MAX_BODY_PREVIEW_BYTES, decodedHuge.rawText.length)
        assertTrue(decodedHuge.note.contains("256 KB"))
    }

    @Test
    fun buildCurlCommandEscapesSingleQuotesAndSkipsPseudoHeaders() {
        assertEquals("'hello'\\''world'", HttpInspectorFormatters.shellQuoteSingle("hello'world"))

        val detail = MitmExchangeDetail(
            summary = MitmExchangeSummary(
                id = 7L,
                method = "POST",
                url = "https://api.example.com/v1/items?q=o'reilly",
            ),
            requestHeaders = linkedMapOf(
                ":method" to listOf("POST"),
                ":authority" to listOf("api.example.com"),
                "Content-Type" to listOf("application/json"),
                "Content-Length" to listOf("19"),
                "X-Note" to listOf("don't panic"),
            ),
        )
        val cmd = HttpInspectorFormatters.buildCurlCommand(detail, """{"name":"O'Neil"}""")
        assertTrue(cmd.startsWith("curl \\\n  -X POST \\\n  'https://api.example.com/v1/items?q=o'\\''reilly'"))
        assertFalse(cmd.contains(":method"))
        assertFalse(cmd.contains(":authority"))
        assertFalse(cmd.contains("Content-Length"))
        assertTrue(cmd.contains("-H 'Content-Type: application/json'"))
        assertTrue(cmd.contains("-H 'X-Note: don'\\''t panic'"))
        assertTrue(cmd.contains("--data-raw '{\"name\":\"O'\\''Neil\"}'"))
    }

    @Test
    fun parseQueryParamsAndCookiesHandleEncodingAndAttributes() {
        val params = HttpInspectorFormatters.parseQueryParams(
            "https://example.com/search?q=hello+world&lang=zh%2DCN&empty=&flag&bad=%ZZ#top",
        )
        assertEquals(
            listOf(
                ParsedQueryParam("q", "hello world"),
                ParsedQueryParam("lang", "zh-CN"),
                ParsedQueryParam("empty", ""),
                ParsedQueryParam("flag", ""),
                ParsedQueryParam("bad", "%ZZ"),
            ),
            params,
        )
        assertEquals(emptyList<ParsedQueryParam>(), HttpInspectorFormatters.parseQueryParams("https://example.com/noquery"))

        val reqCookies = HttpInspectorFormatters.parseRequestCookies(
            mapOf("Cookie" to listOf("sid=abc123; theme=tide; bare")),
        )
        assertEquals(
            listOf(
                ParsedCookie("sid", "abc123"),
                ParsedCookie("theme", "tide"),
                ParsedCookie("bare", ""),
            ),
            reqCookies,
        )

        val respCookies = HttpInspectorFormatters.parseResponseCookies(
            mapOf("Set-Cookie" to listOf("token=xyz=1; Path=/; HttpOnly; Secure")),
        )
        assertEquals(
            listOf(ParsedCookie("token", "xyz=1", "Path=/; HttpOnly; Secure")),
            respCookies,
        )
    }

    @Test
    fun parseGraphQlDetectsPostQueriesAndFormatsVariables() {
        val body = """{"operationName":"GetUser","query":"query GetUser(${'$'}id: ID!) { user(id: ${'$'}id) { name } }","variables":{"id":"42"}}"""
        val parsed = HttpInspectorFormatters.parseGraphQl("POST", body)
        assertNotNull(parsed)
        assertEquals("GetUser", parsed!!.operationName)
        assertTrue(parsed.query.startsWith("query GetUser"))
        assertNotNull(parsed.variablesJson)
        assertTrue(parsed.variablesJson!!.contains("\"id\": \"42\""))

        assertNull(HttpInspectorFormatters.parseGraphQl("GET", body))
        assertNull(HttpInspectorFormatters.parseGraphQl("POST", """{"notGraphQl": 123}"""))
    }

    @Test
    fun tokenizeJsonClassifiesKeysStringsNumbersBooleansPunctAndCountsSearchMatches() {
        val sample = """{"msg": "hi \"bob\"", "n": -3.14e+2, "ok": true, "err": null}"""
        val spans = HttpInspectorFormatters.tokenizeJson(sample)
        val byText = spans.associate { sample.substring(it.start, it.end) to it.kind }

        assertEquals(SyntaxTokenKind.KEY, byText["\"msg\""])
        assertEquals(SyntaxTokenKind.STRING, byText["\"hi \\\"bob\\\"\""])
        assertEquals(SyntaxTokenKind.KEY, byText["\"n\""])
        assertEquals(SyntaxTokenKind.NUMBER, byText["-3.14e+2"])
        assertEquals(SyntaxTokenKind.BOOL, byText["true"])
        assertEquals(SyntaxTokenKind.BOOL, byText["null"])
        assertEquals(SyntaxTokenKind.PUNCT, byText["{"])

        val chunks = listOf("Alpha beta ALPHA", "gamma alpha")
        assertEquals(3, HttpInspectorFormatters.countSearchMatches(chunks, "alpha"))
        assertEquals(0, HttpInspectorFormatters.countSearchMatches(chunks, "   "))
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
}
