package io.concordsurge.ui.mitm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.theme.SyntaxColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLDecoder
import java.util.Base64

internal const val MAX_BODY_PREVIEW_BYTES = 256 * 1024 // 256 KB preview cap to protect :app PSS
internal const val AUTO_PRETTY_JSON_MAX_BYTES = 128 * 1024 // Auto pretty-print JSON up to 128 KB
internal const val BODY_CHUNK_LINES = 40

internal enum class SyntaxTokenKind {
    KEY,
    STRING,
    NUMBER,
    BOOL,
    PUNCT,
}

internal data class SyntaxSpan(
    val start: Int,
    val end: Int,
    val kind: SyntaxTokenKind,
)

internal data class ParsedQueryParam(
    val name: String,
    val value: String,
)

internal data class ParsedCookie(
    val name: String,
    val value: String,
    val attributes: String = "",
)

internal data class ParsedGraphQl(
    val operationName: String?,
    val query: String,
    val variablesJson: String?,
)

internal data class DecodedBodyResult(
    val rawText: String,
    val formattedText: String,
    val isJson: Boolean = false,
    val isBinary: Boolean = false,
    val autoPrettyApplied: Boolean = false,
    val note: String = "",
    val totalBytes: Int = 0,
)

internal object HttpInspectorFormatters {

    private val prettyJson = Json { prettyPrint = true }

    /**
     * Decodes standard or MIME-wrapped Base64 without requiring Android framework classes,
     * making it safe both on Android API 26+ and in pure JVM unit tests.
     */
    fun decodeBase64(dataBase64: String): ByteArray? {
        if (dataBase64.isEmpty()) return ByteArray(0)
        return runCatching { Base64.getMimeDecoder().decode(dataBase64) }.getOrNull()
    }

    /**
     * Decodes a [MitmBodyPayload] off the main thread:
     * - Caps preview to [MAX_BODY_PREVIEW_BYTES]
     * - Detects binary payloads and produces a 256-byte hex dump
     * - Detects JSON and auto-pretty-prints payloads <= [AUTO_PRETTY_JSON_MAX_BYTES]
     */
    fun decodeBody(body: MitmBodyPayload?): DecodedBodyResult {
        if (body == null || body.dataBase64.isEmpty()) {
            return DecodedBodyResult(rawText = "", formattedText = "")
        }
        val rawBytes = decodeBase64(body.dataBase64)
            ?: return DecodedBodyResult(rawText = "", formattedText = "", note = "Base64 解码失败")

        val previewTruncated = rawBytes.size > MAX_BODY_PREVIEW_BYTES
        val slice = if (previewTruncated) rawBytes.copyOf(MAX_BODY_PREVIEW_BYTES) else rawBytes

        val notes = mutableListOf<String>()
        if (body.truncated) notes.add("正文过大，只保留了开头部分")
        if (previewTruncated) {
            notes.add("正文共 ${Formatters.formatBytes(rawBytes.size.toLong())}，已截断至 256 KB 预览")
        }
        if (body.encoding.isNotBlank()) notes.add("未解码编码：${body.encoding}")

        if (looksBinary(slice)) {
            val hexPreview = formatHexPreview(slice, maxBytes = 256)
            notes.add("二进制内容 (${Formatters.formatBytes(rawBytes.size.toLong())})，显示前 256 B 十六进制")
            return DecodedBodyResult(
                rawText = hexPreview,
                formattedText = hexPreview,
                isBinary = true,
                note = notes.joinToString(" · "),
                totalBytes = rawBytes.size,
            )
        }

        val text = slice.toString(Charsets.UTF_8)
        val trimmed = text.trim()
        val looksJson = trimmed.length >= 2 && (
            (trimmed.startsWith('{') && trimmed.endsWith('}')) ||
                (trimmed.startsWith('[') && trimmed.endsWith(']'))
            )
        val autoPretty = looksJson && !previewTruncated && slice.size <= AUTO_PRETTY_JSON_MAX_BYTES
        val formatted = if (autoPretty) {
            prettyPrintJsonOrNull(trimmed) ?: text
        } else {
            text
        }
        val verifiedJson = looksJson && (
            (autoPretty && formatted !== text) ||
                (!autoPretty && !previewTruncated && runCatching { Json.parseToJsonElement(trimmed) }.isSuccess)
            )
        if (verifiedJson && !autoPretty && !previewTruncated) {
            notes.add("JSON 大于 128 KB，默认原文展示；可点右上角「格式化」")
        }
        return DecodedBodyResult(
            rawText = text,
            formattedText = formatted,
            isJson = verifiedJson,
            isBinary = false,
            autoPrettyApplied = verifiedJson && autoPretty,
            note = notes.joinToString(" · "),
            totalBytes = rawBytes.size,
        )
    }

    fun prettyPrintJsonOrNull(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val parsed = Json.parseToJsonElement(trimmed)
            prettyJson.encodeToString(JsonElement.serializer(), parsed)
        }.getOrNull()
    }

    fun looksBinary(bytes: ByteArray): Boolean {
        val checkLen = minOf(bytes.size, 512)
        var nonText = 0
        for (i in 0 until checkLen) {
            val u = bytes[i].toInt() and 0xFF
            if (u == 0 || u < 0x09 || u in 0x0E..0x1F) {
                nonText++
                if (nonText > 12) return true
            }
        }
        return false
    }

    fun formatHexPreview(bytes: ByteArray, maxBytes: Int = 256): String {
        val count = minOf(bytes.size, maxBytes)
        if (count <= 0) return ""
        val hexDigits = "0123456789ABCDEF"
        return buildString(count * 3) {
            for (i in 0 until count) {
                if (i > 0) append(if (i % 16 == 0) '\n' else ' ')
                val v = bytes[i].toInt() and 0xFF
                append(hexDigits[v ushr 4])
                append(hexDigits[v and 0x0F])
            }
        }
    }

    /**
     * Splits [text] into virtualizable chunks of at most [linesPerChunk] lines each so `LazyColumn`
     * never feeds a 10,000-line string into a single Android `StaticLayout`.
     * Rejoining chunks with `"\n"` reproduces [text] losslessly.
     */
    fun chunkBodyLines(text: String, linesPerChunk: Int = BODY_CHUNK_LINES): List<String> {
        if (text.isEmpty()) return emptyList()
        val safePerChunk = linesPerChunk.coerceAtLeast(1)
        val lines = text.split('\n')
        if (lines.size <= safePerChunk) return listOf(text)
        val chunks = ArrayList<String>((lines.size + safePerChunk - 1) / safePerChunk)
        var idx = 0
        while (idx < lines.size) {
            val end = minOf(idx + safePerChunk, lines.size)
            chunks.add(lines.subList(idx, end).joinToString("\n"))
            idx = end
        }
        return chunks
    }

    /**
     * Fast linear O(N) JSON syntax tokenizer for a single chunk (zero regex backtracking).
     * Classifies object keys, string values, numbers, booleans/null, and structural punctuation.
     */
    fun tokenizeJson(text: String): List<SyntaxSpan> {
        val n = text.length
        if (n == 0) return emptyList()
        val out = ArrayList<SyntaxSpan>(n / 6 + 4)
        var i = 0
        while (i < n) {
            val ch = text[i]
            when {
                ch == '"' -> {
                    val start = i
                    i++
                    while (i < n) {
                        val c = text[i]
                        if (c == '\\' && i + 1 < n) {
                            i += 2
                        } else if (c == '"') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                    // Look ahead past whitespace to distinguish object keys (`"k":`) from string values.
                    var look = i
                    while (look < n && text[look].isWhitespace()) look++
                    val kind = if (look < n && text[look] == ':') SyntaxTokenKind.KEY else SyntaxTokenKind.STRING
                    out.add(SyntaxSpan(start, i, kind))
                }

                ch == '-' || ch in '0'..'9' -> {
                    val start = i
                    if (ch == '-') i++
                    while (i < n && text[i] in '0'..'9') i++
                    if (i < n && text[i] == '.') {
                        i++
                        while (i < n && text[i] in '0'..'9') i++
                    }
                    if (i < n && (text[i] == 'e' || text[i] == 'E')) {
                        i++
                        if (i < n && (text[i] == '+' || text[i] == '-')) i++
                        while (i < n && text[i] in '0'..'9') i++
                    }
                    if (i > start && !(i == start + 1 && ch == '-')) {
                        out.add(SyntaxSpan(start, i, SyntaxTokenKind.NUMBER))
                    }
                }

                ch == 't' && text.startsWith("true", i) && isTokenBoundary(text, i - 1) && isTokenBoundary(text, i + 4) -> {
                    out.add(SyntaxSpan(i, i + 4, SyntaxTokenKind.BOOL))
                    i += 4
                }

                ch == 'f' && text.startsWith("false", i) && isTokenBoundary(text, i - 1) && isTokenBoundary(text, i + 5) -> {
                    out.add(SyntaxSpan(i, i + 5, SyntaxTokenKind.BOOL))
                    i += 5
                }

                ch == 'n' && text.startsWith("null", i) && isTokenBoundary(text, i - 1) && isTokenBoundary(text, i + 4) -> {
                    out.add(SyntaxSpan(i, i + 4, SyntaxTokenKind.BOOL))
                    i += 4
                }

                ch == '{' || ch == '}' || ch == '[' || ch == ']' || ch == ':' || ch == ',' -> {
                    out.add(SyntaxSpan(i, i + 1, SyntaxTokenKind.PUNCT))
                    i++
                }

                else -> i++
            }
        }
        return out
    }

    private fun isTokenBoundary(text: String, index: Int): Boolean {
        if (index < 0 || index >= text.length) return true
        val c = text[index]
        return !c.isLetterOrDigit() && c != '_'
    }

    /**
     * Builds an [AnnotatedString] for a body chunk applying Tide 2.0 [SyntaxColors] for JSON
     * and optional case-insensitive search match highlighting.
     */
    fun highlightChunk(
        chunk: String,
        syntax: SyntaxColors,
        isJson: Boolean,
        searchQuery: String = "",
        matchBackground: Color = Color.Unspecified,
        matchForeground: Color = Color.Unspecified,
    ): AnnotatedString = buildAnnotatedString {
        append(chunk)
        if (isJson) {
            val spans = tokenizeJson(chunk)
            for (span in spans) {
                val color = when (span.kind) {
                    SyntaxTokenKind.KEY -> syntax.key
                    SyntaxTokenKind.STRING -> syntax.string
                    SyntaxTokenKind.NUMBER -> syntax.number
                    SyntaxTokenKind.BOOL -> syntax.bool
                    SyntaxTokenKind.PUNCT -> syntax.punct
                }
                addStyle(
                    style = SpanStyle(
                        color = color,
                        fontWeight = if (span.kind == SyntaxTokenKind.KEY) FontWeight.Medium else null,
                    ),
                    start = span.start,
                    end = span.end,
                )
            }
        }
        val needle = searchQuery.trim()
        if (needle.isNotEmpty() && matchBackground != Color.Unspecified) {
            var from = 0
            while (from < chunk.length) {
                val found = chunk.indexOf(needle, startIndex = from, ignoreCase = true)
                if (found < 0) break
                val end = found + needle.length
                addStyle(
                    style = SpanStyle(
                        background = matchBackground,
                        color = if (matchForeground != Color.Unspecified) matchForeground else Color.Unspecified,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    start = found,
                    end = end,
                )
                from = end
            }
        }
    }

    fun countSearchMatches(chunks: List<String>, searchQuery: String): Int {
        val needle = searchQuery.trim()
        if (needle.isEmpty()) return 0
        var count = 0
        for (chunk in chunks) {
            var from = 0
            while (from < chunk.length) {
                val found = chunk.indexOf(needle, startIndex = from, ignoreCase = true)
                if (found < 0) break
                count++
                from = found + needle.length
            }
        }
        return count
    }

    /** Parses URL query parameters safely, tolerating malformed percent-escapes. */
    fun parseQueryParams(url: String): List<ParsedQueryParam> {
        val qIdx = url.indexOf('?')
        if (qIdx < 0 || qIdx == url.lastIndex) return emptyList()
        val hashIdx = url.indexOf('#', startIndex = qIdx + 1)
        val rawQuery = if (hashIdx >= 0) url.substring(qIdx + 1, hashIdx) else url.substring(qIdx + 1)
        if (rawQuery.isBlank()) return emptyList()
        return rawQuery.split('&')
            .filter { it.isNotEmpty() }
            .map { part ->
                val eq = part.indexOf('=')
                if (eq < 0) {
                    ParsedQueryParam(name = safeUrlDecode(part), value = "")
                } else {
                    ParsedQueryParam(
                        name = safeUrlDecode(part.substring(0, eq)),
                        value = safeUrlDecode(part.substring(eq + 1)),
                    )
                }
            }
    }

    private fun safeUrlDecode(raw: String): String =
        runCatching { URLDecoder.decode(raw, Charsets.UTF_8.name()) }.getOrDefault(raw)

    /** Extracts request cookies from any `Cookie` header(s). */
    fun parseRequestCookies(headers: Map<String, List<String>>): List<ParsedCookie> {
        val out = mutableListOf<ParsedCookie>()
        for ((k, values) in headers) {
            if (!k.equals("cookie", ignoreCase = true)) continue
            for (line in values) {
                for (pair in line.split(';')) {
                    val trimmed = pair.trim()
                    if (trimmed.isEmpty()) continue
                    val eq = trimmed.indexOf('=')
                    if (eq <= 0) {
                        out.add(ParsedCookie(name = trimmed, value = ""))
                    } else {
                        out.add(
                            ParsedCookie(
                                name = trimmed.substring(0, eq).trim(),
                                value = trimmed.substring(eq + 1).trim(),
                            ),
                        )
                    }
                }
            }
        }
        return out
    }

    /** Extracts response cookies from `Set-Cookie` header(s), separating attributes. */
    fun parseResponseCookies(headers: Map<String, List<String>>): List<ParsedCookie> {
        val out = mutableListOf<ParsedCookie>()
        for ((k, values) in headers) {
            if (!k.equals("set-cookie", ignoreCase = true)) continue
            for (line in values) {
                val parts = line.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.isEmpty()) continue
                val first = parts.first()
                val eq = first.indexOf('=')
                val name = if (eq > 0) first.substring(0, eq).trim() else first
                val value = if (eq > 0) first.substring(eq + 1).trim() else ""
                val attrs = if (parts.size > 1) parts.drop(1).joinToString("; ") else ""
                out.add(ParsedCookie(name = name, value = value, attributes = attrs))
            }
        }
        return out
    }

    /** Detects a JSON GraphQL request payload (`POST` with non-blank string `"query"`). */
    fun parseGraphQl(method: String, bodyText: String): ParsedGraphQl? {
        if (!method.equals("POST", ignoreCase = true)) return null
        val trimmed = bodyText.trim()
        if (!trimmed.startsWith('{') || !trimmed.endsWith('}')) return null
        val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return null
        val queryPrim = obj["query"] as? JsonPrimitive ?: return null
        if (!queryPrim.isString || queryPrim.content.isBlank()) return null
        val opName = (obj["operationName"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf { it.isNotBlank() }
        val varsEl = obj["variables"]
        val varsPretty = if (varsEl != null && varsEl !is JsonNull) {
            runCatching {
                prettyJson.encodeToString(JsonElement.serializer(), varsEl)
            }.getOrNull()
        } else {
            null
        }
        return ParsedGraphQl(
            operationName = opName,
            query = queryPrim.content.trim(),
            variablesJson = varsPretty,
        )
    }

    /** POSIX single-quote shell escaping: `'foo'\''bar'`. */
    fun shellQuoteSingle(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    /**
     * Generates a copy-ready `curl` command with proper POSIX single-quote escaping, omitting
     * HTTP/2 pseudo-headers and auto-computed `content-length`.
     */
    fun buildCurlCommand(
        detail: MitmExchangeDetail,
        requestBodyText: String? = null,
    ): String {
        val method = detail.summary.method.ifBlank { "GET" }.uppercase()
        val url = detail.summary.url.ifBlank { detail.originalUrl }
        val parts = mutableListOf<String>()
        parts.add("curl")
        if (method != "GET" || !requestBodyText.isNullOrEmpty()) {
            parts.add("-X $method")
        }
        parts.add(shellQuoteSingle(url))
        for ((name, values) in detail.requestHeaders) {
            if (name.startsWith(':')) continue
            if (name.equals("content-length", ignoreCase = true)) continue
            for (v in values) {
                parts.add("-H ${shellQuoteSingle("$name: $v")}")
            }
        }
        if (!requestBodyText.isNullOrEmpty()) {
            parts.add("--data-raw ${shellQuoteSingle(requestBodyText)}")
        }
        return parts.joinToString(" \\\n  ")
    }
}
