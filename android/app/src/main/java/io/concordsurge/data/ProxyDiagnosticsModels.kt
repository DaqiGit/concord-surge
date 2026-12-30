package io.concordsurge.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

data class ProxyDnsLookupResult(
    val query: String,
    val addresses: List<String> = emptyList(),
    val upstream: String? = null,
    val cached: Boolean = false,
    val hostsHit: Boolean = false,
    val delayMs: Long = 0L,
    val rcode: String = "",
)

data class ProxyOutboundIpResult(
    val ip: String = "",
    val url: String = "",
    val delayMs: Long = 0L,
    val chains: List<String> = emptyList(),
    val countryCodes: List<String> = emptyList(),
    val asn: Long? = null,
    val asOrg: String? = null,
    val error: String? = null,
)

data class ProxyHttpProbeResult(
    val url: String,
    val finalUrl: String = url,
    val status: Int? = null,
    val delayMs: Long? = null,
    val chains: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val errorKind: String? = null,
    val error: String? = null,
)

/**
 * Formats a proxy JSON definition as a compact, single-line YAML sequence entry
 * (`- {name: ..., type: ..., server: ..., port: ...}`) suitable for Clash / Mihomo / Concord `proxies:`.
 */
object ProxyConfigLineFormatter {

    private val PREFERRED_KEY_ORDER = listOf(
        "name",
        "type",
        "server",
        "port",
        "uuid",
        "password",
        "psk",
        "cipher",
        "version",
        "udp",
        "tls",
        "sni",
        "servername",
        "flow",
        "network",
        "alpn",
        "client-fingerprint",
        "skip-cert-verify",
        "dialer-proxy",
    )

    private val UNQUOTED_SAFE = Regex("""^[A-Za-z0-9._/@:+-]+$""")
    private val YAML_RESERVED = setOf(
        "true", "false", "null", "~", "yes", "no", "on", "off",
        "y", "n",
    )

    fun format(proxyObject: JsonObject): String {
        val orderedKeys = buildList {
            for (k in PREFERRED_KEY_ORDER) {
                if (k in proxyObject) add(k)
            }
            for (k in proxyObject.keys) {
                if (k !in this) add(k)
            }
        }
        val fields = orderedKeys.joinToString(", ") { key ->
            "${formatKey(key)}: ${formatElement(proxyObject[key] ?: JsonNull)}"
        }
        return "- {$fields}"
    }

    private fun formatKey(key: String): String =
        if (UNQUOTED_SAFE.matches(key) && key.lowercase() !in YAML_RESERVED) key else quoteString(key)

    private fun formatElement(el: JsonElement): String = when (el) {
        JsonNull -> "null"
        is JsonPrimitive -> {
            if (el.isString) {
                formatScalarString(el.content)
            } else if (el.booleanOrNull != null || el.longOrNull != null || el.doubleOrNull != null) {
                el.content
            } else {
                quoteString(el.content)
            }
        }
        is JsonArray -> el.joinToString(prefix = "[", postfix = "]", separator = ", ") { formatElement(it) }
        is JsonObject -> el.entries.joinToString(prefix = "{", postfix = "}", separator = ", ") { (k, v) ->
            "${formatKey(k)}: ${formatElement(v)}"
        }
    }

    private fun formatScalarString(value: String): String {
        if (value.isEmpty()) return "\"\""
        val lower = value.lowercase()
        val looksNumeric = value.toLongOrNull() != null || value.toDoubleOrNull() != null
        val startsWithUnsafe = value[0] in setOf('-', '?', ':', ',', '[', ']', '{', '}', '#', '&', '*', '!', '|', '>', '\'', '"', '%', '@', '`')
        return if (!startsWithUnsafe && !looksNumeric && lower !in YAML_RESERVED && UNQUOTED_SAFE.matches(value)) {
            value
        } else {
            quoteString(value)
        }
    }

    private fun quoteString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    private val IPV4_REGEX = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
    private val IPV6_REGEX = Regex("""\b(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}\b""")

    /** Extracts a public IP address (and optional Cloudflare trace `loc=XX`) from an outbound IP response body. */
    fun parseOutboundIpBody(body: String): Pair<String, String?> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return "" to null
        var traceIp: String? = null
        var traceLoc: String? = null
        for (rawLine in trimmed.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("ip=", ignoreCase = true)) {
                traceIp = line.substringAfter('=').trim()
            } else if (line.startsWith("loc=", ignoreCase = true)) {
                traceLoc = line.substringAfter('=').trim().uppercase().takeIf { it.length == 2 }
            }
        }
        if (!traceIp.isNullOrBlank()) return traceIp to traceLoc
        IPV4_REGEX.find(trimmed)?.value?.let { return it to traceLoc }
        IPV6_REGEX.find(trimmed)?.value?.takeIf { ':' in it }?.let { return it to traceLoc }
        return trimmed.lineSequence().firstOrNull()?.trim().orEmpty().take(64) to traceLoc
    }

    /** True when [host] is already an IPv4 or IPv6 literal rather than a hostname needing DNS lookup. */
    fun isIpLiteral(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        if (h.isEmpty()) return false
        if (IPV4_REGEX.matches(h)) {
            return h.split('.').all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }
        }
        return ':' in h && h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
    }
}
