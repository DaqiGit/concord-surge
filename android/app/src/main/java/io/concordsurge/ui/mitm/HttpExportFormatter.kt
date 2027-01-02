package io.concordsurge.ui.mitm

import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

data class HarExchangeInput(
    val detail: MitmExchangeDetail,
    val requestBody: MitmBodyPayload? = null,
    val responseBody: MitmBodyPayload? = null,
)

/**
 * Pure-JVM formatter for HTTP exchange exports:
 * - POSIX shell-safe cURL command generation
 * - HAR 1.2 JSON serialization (single or batch, text & base64 bodies)
 * - Quick Rewrite / Map Local rule template generation from captured exchanges
 */
object HttpExportFormatter {

    private val prettyJson = Json { prettyPrint = true }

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
     */
    fun formatCurl(
        detail: MitmExchangeDetail,
        requestBody: MitmBodyPayload? = null,
    ): String {
        val method = detail.summary.method.ifBlank { "GET" }.uppercase()
        val url = detail.summary.url
        val parts = mutableListOf<String>()
        parts += "curl -X ${shellSingleQuote(method)} ${shellSingleQuote(url)}"

        for ((rawName, values) in detail.requestHeaders) {
            val lower = rawName.trim().lowercase()
            if (lower.isEmpty() || lower.startsWith(":") || lower in SKIP_CURL_HEADERS) continue
            for (v in values) {
                parts += "  -H ${shellSingleQuote("$rawName: $v")}"
            }
        }

        val decoded = decodeBodyBytes(requestBody)
        if (decoded != null && decoded.isNotEmpty()) {
            if (looksBinary(decoded)) {
                val b64 = Base64.getEncoder().encodeToString(decoded)
                parts += "  --data-binary ${shellSingleQuote("base64:$b64")}"
            } else {
                val text = decoded.toString(Charsets.UTF_8)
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

    private fun buildHarEntry(input: HarExchangeInput): JsonObject {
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
                    if (respBytes != null && respBytes.isNotEmpty()) {
                        if (looksBinary(respBytes)) {
                            put("text", Base64.getEncoder().encodeToString(respBytes))
                            put("encoding", "base64")
                        } else {
                            put("text", respBytes.toString(Charsets.UTF_8))
                        }
                    } else {
                        put("text", "")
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

    fun looksBinary(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val sample = minOf(bytes.size, 512)
        var nonText = 0
        for (i in 0 until sample) {
            val u = bytes[i].toInt() and 0xFF
            if (u == 0 || (u < 0x09) || (u in 0x0E..0x1F)) {
                nonText++
            }
        }
        return nonText > 12 || (sample > 0 && nonText * 10 > sample)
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
