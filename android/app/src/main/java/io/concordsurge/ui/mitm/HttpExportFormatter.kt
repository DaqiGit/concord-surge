package io.concordsurge.ui.mitm

import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Writer
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64

data class HarExchangeInput(
    val detail: MitmExchangeDetail,
    val requestBody: MitmBodyPayload? = null,
    val responseBody: MitmBodyPayload? = null,
    val requestBodyOmittedReason: String? = null,
    val responseBodyOmittedReason: String? = null,
)

/**
 * Pure-JVM formatter for HTTP exchange exports:
 * - POSIX shell-safe cURL command generation (full-byte binary detection with stdin base64 replay)
 * - HAR 1.2 JSON serialization (single, batch, and streaming writer)
 * - Quick Rewrite / Map Local rule template generation from captured exchanges
 */
object HttpExportFormatter {

    private val prettyJson = Json { prettyPrint = true }
    private val compactJson = Json { prettyPrint = false }

    private val SKIP_CURL_HEADERS = setOf(
        "content-length",
        "host",
        "connection",
        "proxy-connection",
        "keep-alive",
        "transfer-encoding",
    )

    /** Escapes [value] inside POSIX single quotes (`'` -> `'\''`). */
    fun shellSingleQuote(value: String): String =
        "'${value.replace("'", "'\\''")}'"

    /**
     * Formats [detail] and optional [requestBody] as a runnable POSIX `curl` command.
     * Binary request bodies (any NUL byte, invalid UTF-8, or high control-char ratio across the
     * full payload) are emitted as `printf '%s' '<base64>' | base64 -d | curl ... --data-binary @-`
     * so raw bytes replay faithfully without shell corruption.
     */
    fun formatCurl(
        detail: MitmExchangeDetail,
        requestBody: MitmBodyPayload? = null,
    ): String {
        val method = detail.summary.method.ifBlank { "GET" }.uppercase()
        val url = detail.summary.url
        val decoded = decodeBodyBytes(requestBody)
        val hasBody = decoded != null && decoded.isNotEmpty()
        val isBinary = hasBody && looksBinary(decoded!!)

        val parts = mutableListOf<String>()
        val curlPrefix = if (isBinary) {
            val b64 = Base64.getEncoder().encodeToString(decoded!!)
            "printf '%s' ${shellSingleQuote(b64)} | base64 -d | curl -X ${shellSingleQuote(method)} ${shellSingleQuote(url)}"
        } else {
            "curl -X ${shellSingleQuote(method)} ${shellSingleQuote(url)}"
        }
        parts += curlPrefix

        for ((rawName, values) in detail.requestHeaders) {
            val lower = rawName.trim().lowercase()
            if (lower.isEmpty() || lower.startsWith(":") || lower in SKIP_CURL_HEADERS) continue
            for (v in values) {
                parts += "  -H ${shellSingleQuote("$rawName: $v")}"
            }
        }

        if (hasBody) {
            if (isBinary) {
                parts += "  --data-binary @-"
            } else {
                val text = decoded!!.toString(Charsets.UTF_8)
                parts += "  --data-raw ${shellSingleQuote(text)}"
            }
        }

        return parts.joinToString(" \\\n")
    }

    /**
     * Formats one or more [entries] into a valid HAR 1.2 JSON document.
     */
    fun formatHar(
        entries: List<HarExchangeInput>,
        creatorName: String = "Concord Surge",
        creatorVersion: String = "1.2",
    ): String {
        val root = buildJsonObject {
            put("log", buildJsonObject {
                put("version", "1.2")
                put("creator", buildJsonObject {
                    put("name", creatorName)
                    put("version", creatorVersion)
                })
                put("entries", buildJsonArray {
                    for (entry in entries) {
                        add(buildHarEntry(entry))
                    }
                })
            })
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    /**
     * Streaming HAR 1.2 writer that serializes each entry directly into [writer] without holding
     * the full JSON document or all decoded bodies simultaneously in heap memory.
     */
    class HarStreamWriter(
        private val writer: Writer,
        creatorName: String = "Concord Surge",
        creatorVersion: String = "1.2",
    ) : AutoCloseable {
        private var headerWritten = false
        private var entryCount = 0
        private var closed = false

        val count: Int
            get() = entryCount

        private val creatorObj = buildJsonObject {
            put("name", creatorName)
            put("version", creatorVersion)
        }

        private fun ensureHeader() {
            if (headerWritten) return
            headerWritten = true
            writer.write("{\"log\":{\"version\":\"1.2\",\"creator\":")
            writer.write(compactJson.encodeToString(JsonObject.serializer(), creatorObj))
            writer.write(",\"entries\":[")
        }

        fun writeEntry(input: HarExchangeInput) {
            check(!closed) { "HarStreamWriter already closed" }
            ensureHeader()
            if (entryCount > 0) {
                writer.write(",")
            }
            val entryObj = buildHarEntry(input)
            writer.write(compactJson.encodeToString(JsonObject.serializer(), entryObj))
            entryCount++
        }

        override fun close() {
            if (closed) return
            closed = true
            ensureHeader()
            writer.write("]}}")
            writer.flush()
        }
    }

    internal fun buildHarEntry(input: HarExchangeInput): JsonObject {
        val detail = input.detail
        val s = detail.summary
        val reqBytes = decodeBodyBytes(input.requestBody)
        val respBytes = decodeBodyBytes(input.responseBody)
        val httpVersion = normalizeHttpVersion(detail.proto)
        val reqMime = firstHeaderValue(detail.requestHeaders, "content-type").orEmpty()
        val respMime = s.contentType.ifBlank {
            firstHeaderValue(detail.responseHeaders.orEmpty(), "content-type")
                ?.substringBefore(';')?.trim().orEmpty()
        }.ifBlank { "application/octet-stream" }

        val ttfb = detail.ttfbMs.coerceAtLeast(0L)
        val total = s.durationMs.coerceAtLeast(ttfb)
        val receive = (total - ttfb).coerceAtLeast(0L)

        return buildJsonObject {
            put("startedDateTime", s.start.ifBlank { "1970-01-01T00:00:00Z" })
            put("time", total)
            put("request", buildJsonObject {
                put("method", s.method.ifBlank { "GET" }.uppercase())
                put("url", s.url)
                put("httpVersion", httpVersion)
                put("cookies", buildJsonArray {})
                put("headers", buildHarHeaders(detail.requestHeaders))
                put("queryString", buildHarQueryString(s.url))
                put("headersSize", -1)
                put("bodySize", s.requestSize)
                if (reqBytes != null && reqBytes.isNotEmpty()) {
                    put("postData", buildJsonObject {
                        put("mimeType", reqMime.ifBlank { "application/octet-stream" })
                        if (looksBinary(reqBytes)) {
                            put("text", Base64.getEncoder().encodeToString(reqBytes))
                            put("comment", "base64")
                        } else {
                            put("text", reqBytes.toString(Charsets.UTF_8))
                        }
                    })
                } else if (!input.requestBodyOmittedReason.isNullOrBlank()) {
                    put("postData", buildJsonObject {
                        put("mimeType", reqMime.ifBlank { "application/octet-stream" })
                        put("comment", input.requestBodyOmittedReason)
                    })
                }
            })
            put("response", buildJsonObject {
                put("status", s.status)
                put("statusText", detail.reason)
                put("httpVersion", httpVersion)
                put("cookies", buildJsonArray {})
                put("headers", buildHarHeaders(detail.responseHeaders.orEmpty()))
                put("content", buildJsonObject {
                    put("size", s.responseSize)
                    put("mimeType", respMime)
                    when {
                        respBytes != null && respBytes.isNotEmpty() -> {
                            if (looksBinary(respBytes)) {
                                put("text", Base64.getEncoder().encodeToString(respBytes))
                                put("encoding", "base64")
                            } else {
                                put("text", respBytes.toString(Charsets.UTF_8))
                            }
                        }

                        !input.responseBodyOmittedReason.isNullOrBlank() -> {
                            put("comment", input.responseBodyOmittedReason)
                        }

                        s.responseSize > 0L -> {
                            put("comment", "response body unavailable or evicted")
                        }

                        else -> {
                            put("text", "")
                        }
                    }
                })
                put("redirectURL", firstHeaderValue(detail.responseHeaders.orEmpty(), "location").orEmpty())
                put("headersSize", -1)
                put("bodySize", s.responseSize)
            })
            put("cache", buildJsonObject {})
            put("timings", buildJsonObject {
                put("send", 0)
                put("wait", ttfb)
                put("receive", receive)
            })
            if (s.error.isNotBlank()) {
                put("comment", s.error)
            }
        }
    }

    private fun buildHarHeaders(headers: Map<String, List<String>>) = buildJsonArray {
        for ((name, values) in headers) {
            if (name.startsWith(":")) continue
            for (v in values) {
                add(buildJsonObject {
                    put("name", name)
                    put("value", v)
                })
            }
        }
    }

    private fun buildHarQueryString(url: String) = buildJsonArray {
        val rawQuery = runCatching { URI(url).rawQuery }.getOrNull()
            ?: url.substringAfter('?', "").substringBefore('#').takeIf { it.isNotEmpty() }
        if (!rawQuery.isNullOrEmpty()) {
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val rawK = if (eq >= 0) pair.substring(0, eq) else pair
                val rawV = if (eq >= 0) pair.substring(eq + 1) else ""
                val k = runCatching { URLDecoder.decode(rawK, "UTF-8") }.getOrDefault(rawK)
                val v = runCatching { URLDecoder.decode(rawV, "UTF-8") }.getOrDefault(rawV)
                add(buildJsonObject {
                    put("name", k)
                    put("value", v)
                })
            }
        }
    }

    fun buildUrlRegexFromUrl(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#')
        return "^${escapeRegex(clean)}"
    }

    fun buildUrlRewriteTemplate(detail: MitmExchangeDetail): String {
        val pattern = buildUrlRegexFromUrl(detail.summary.url)
        return "$pattern - reject"
    }

    fun buildHeaderRewriteTemplate(detail: MitmExchangeDetail): String {
        val pattern = buildUrlRegexFromUrl(detail.summary.url)
        return "http-request $pattern header-add X-Concord-Debug 1"
    }

    fun buildMapLocalTemplate(
        detail: MitmExchangeDetail,
        responseBody: MitmBodyPayload? = null,
    ): String {
        val pattern = buildUrlRegexFromUrl(detail.summary.url)
        val status = detail.summary.status.takeIf { it in 100..599 } ?: 200
        val contentType = detail.summary.contentType.lowercase()
        if (contentType.startsWith("image/")) {
            return "$pattern data-type=tiny-gif status-code=$status"
        }
        val bytes = decodeBodyBytes(responseBody)
        val snippet = if (bytes != null && bytes.isNotEmpty() && !looksBinary(bytes)) {
            bytes.toString(Charsets.UTF_8)
                .replace("\r", "")
                .replace("\n", " ")
                .trim()
                .take(240)
        } else {
            "{\"ok\":true}"
        }
        val escapedData = snippet.replace("\\", "\\\\").replace("\"", "\\\"")
        return "$pattern data-type=text data=\"$escapedData\" status-code=$status"
    }

    fun decodeBodyBytes(payload: MitmBodyPayload?): ByteArray? {
        val b64 = payload?.dataBase64?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Base64.getMimeDecoder().decode(b64) }.getOrNull()
    }

    /**
     * Scans the ENTIRE byte array for binary indicators:
     * 1. Any NUL (`0x00`) byte anywhere in the payload immediately marks it binary.
     * 2. Strict UTF-8 validation (malformed or unmappable byte sequences -> binary).
     * 3. Excessive C0 control characters (outside `\t`, `\n`, `\r`) -> binary.
     */
    fun looksBinary(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        var controlChars = 0
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            if (u == 0) return true
            if (u < 0x09 || (u in 0x0E..0x1F) || u == 0x7F) {
                controlChars++
            }
        }
        if (controlChars > 12 || controlChars * 10 > bytes.size) return true
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes))
            false
        } catch (_: CharacterCodingException) {
            true
        }
    }

    fun parseJsonElementOrNull(text: String): JsonElement? {
        val trimmed = text.trim()
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return null
        return runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
    }

    fun escapeRegex(literal: String): String {
        val meta = "\\.^$*+?()[]{}|"
        return buildString(literal.length + 16) {
            for (c in literal) {
                if (c in meta) append('\\')
                append(c)
            }
        }
    }

    private fun normalizeHttpVersion(proto: String): String {
        val p = proto.trim()
        return when {
            p.isEmpty() -> "HTTP/1.1"
            p.startsWith("HTTP/", ignoreCase = true) -> p.uppercase()
            p.equals("h2", ignoreCase = true) -> "HTTP/2"
            p.equals("h3", ignoreCase = true) -> "HTTP/3"
            else -> p
        }
    }

    private fun firstHeaderValue(headers: Map<String, List<String>>, name: String): String? =
        headers.entries.firstOrNull { (k, _) -> k.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}
