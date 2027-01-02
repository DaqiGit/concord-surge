package io.concordsurge.ui.diagnostics

import io.concordsurge.data.ProxyConfigLineFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URI

enum class RouteTestProtocol(val label: String, val wire: String) {
    TCP("TCP", "tcp"),
    UDP("UDP", "udp"),
}

data class ParsedRouteTarget(
    val host: String,
    val port: Int,
    val scheme: String? = null,
    val isUrl: Boolean = false,
    val normalizedUrl: String? = null,
)

data class RouteMatchRequest(
    val target: String,
    val port: Int? = null,
    val protocol: RouteTestProtocol = RouteTestProtocol.TCP,
    val process: String? = null,
    val uid: Long? = null,
    val sni: String? = null,
    val httpHost: String? = null,
    val resolve: Boolean = true,
    val explain: Boolean = true,
)

data class MatchedRuleInfo(
    val type: String,
    val payload: String,
    val target: String,
    val index: Int? = null,
    val source: String = "profile",
) {
    val sourceLabel: String
        get() = when {
            source.equals("temporary", ignoreCase = true) -> "临时规则"
            source.equals("profile", ignoreCase = true) -> "配置规则"
            source.startsWith("module:", ignoreCase = true) -> "模块 ${source.substringAfter(':')}"
            source.startsWith("provider:", ignoreCase = true) -> "规则集 ${source.substringAfter(':')}"
            source.isBlank() -> "未知来源"
            else -> source
        }

    val displayIndex: String?
        get() = index?.let { "#${it + 1}" }
}

data class RouteHopInfo(
    val name: String,
    val kind: String,
    val picked: String? = null,
    val delayMs: Int? = null,
    val reason: String = "",
)

data class RouteMatchResultModel(
    val target: String,
    val port: Int,
    val protocol: String,
    val mode: String,
    val resolvedIps: List<String> = emptyList(),
    val fakeIp: String? = null,
    val matched: Boolean = false,
    val rule: MatchedRuleInfo? = null,
    val finalOutbound: String = "",
    val outboundKind: String = "",
    val chains: List<String> = emptyList(),
    val hops: List<RouteHopInfo> = emptyList(),
    val notes: List<String> = emptyList(),
)

data class DnsTraceResultModel(
    val query: String,
    val qtype: String = "ALL",
    val addresses: List<String> = emptyList(),
    val fakeIp: String? = null,
    val reverseHost: String? = null,
    val hostsHit: Boolean = false,
    val upstream: String? = null,
    val cached: Boolean = false,
    val delayMs: Long = 0L,
    val rcode: String = "",
)

object RouteTesterParser {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses a user-entered domain, `host:port`, `[ipv6]:port`, bare IPv4/IPv6, or full URL
     * into host, port, and optional scheme/URL metadata. Returns null when the input is blank
     * or cannot yield a valid host.
     */
    fun parseTarget(raw: String): ParsedRouteTarget? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        // Full URL with scheme (e.g. https://api.openai.com:8443/v1/models)
        if ("://" in trimmed) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            val rawHost = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]")?.takeIf { it.isNotEmpty() }
                ?: return null
            val defaultPort = when (scheme) {
                "http", "ws" -> 80
                "https", "wss" -> 443
                "ftp" -> 21
                "ssh" -> 22
                else -> 443
            }
            val port = if (uri.port in 1..65535) uri.port else defaultPort
            return ParsedRouteTarget(
                host = rawHost,
                port = port,
                scheme = scheme,
                isUrl = true,
                normalizedUrl = trimmed,
            )
        }

        // Strip accidental trailing path when user pastes `example.com/path` without scheme
        val authority = trimmed.substringBefore('/').substringBefore('?').substringBefore('#').trim()
        if (authority.isEmpty()) return null

        // Bracketed IPv6: `[2001:db8::1]` or `[2001:db8::1]:443`
        if (authority.startsWith("[")) {
            val closeIdx = authority.indexOf(']')
            if (closeIdx <= 1) return null
            val host = authority.substring(1, closeIdx).trim()
            if (host.isEmpty()) return null
            val rest = authority.substring(closeIdx + 1)
            val port = if (rest.startsWith(":")) {
                val parsedPort = rest.substring(1).toIntOrNull()
                if (parsedPort == null || parsedPort !in 1..65535) return null
                parsedPort
            } else if (rest.isEmpty()) {
                443
            } else {
                return null
            }
            return ParsedRouteTarget(host = host, port = port)
        }

        // Bare IPv6 literal (contains multiple colons)
        if (authority.count { it == ':' } >= 2) {
            if (!ProxyConfigLineFormatter.isIpLiteral(authority)) return null
            return ParsedRouteTarget(host = authority, port = 443)
        }

        // Domain or IPv4 with optional `:port`
        val colonIdx = authority.lastIndexOf(':')
        if (colonIdx > 0) {
            val host = authority.substring(0, colonIdx).trim().trimEnd('.')
            val port = authority.substring(colonIdx + 1).toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) return null
            if (host.any(Char::isWhitespace)) return null
            return ParsedRouteTarget(host = host, port = port)
        }

        val cleanHost = authority.trimEnd('.')
        if (cleanHost.isEmpty() || cleanHost.any(Char::isWhitespace)) return null
        return ParsedRouteTarget(host = cleanHost, port = 443)
    }

    /** Builds a probe URL suitable for `probe.http` from a parsed target. */
    fun buildProbeUrl(parsed: ParsedRouteTarget): String {
        if (parsed.isUrl && !parsed.normalizedUrl.isNullOrBlank()) {
            val lower = parsed.normalizedUrl.lowercase()
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                return parsed.normalizedUrl
            }
        }
        val scheme = when (parsed.scheme) {
            "http" -> "http"
            "https" -> "https"
            else -> if (parsed.port == 80) "http" else "https"
        }
        val hostPart = if (':' in parsed.host && !parsed.host.startsWith("[")) {
            "[${parsed.host}]"
        } else {
            parsed.host
        }
        val includePort = !((scheme == "https" && parsed.port == 443) || (scheme == "http" && parsed.port == 80))
        return if (includePort) "$scheme://$hostPart:${parsed.port}" else "$scheme://$hostPart"
    }

    fun buildRuleMatchParams(request: RouteMatchRequest): JsonObject = buildJsonObject {
        put("target", request.target.trim())
        request.port?.takeIf { it in 1..65535 }?.let { put("port", it) }
        put("protocol", request.protocol.wire)
        request.process?.trim()?.takeIf { it.isNotEmpty() }?.let { put("process", it) }
        request.uid?.takeIf { it >= 0L }?.let { put("uid", it) }
        request.sni?.trim()?.takeIf { it.isNotEmpty() }?.let { put("sni", it) }
        request.httpHost?.trim()?.takeIf { it.isNotEmpty() }?.let { put("httpHost", it) }
        put("resolve", request.resolve)
        put("explain", request.explain)
    }

    fun parseRuleMatchResult(jsonText: String): RouteMatchResultModel {
        val obj = json.parseToJsonElement(jsonText).jsonObject
        val ruleObj = obj["rule"] as? JsonObject
        val matchedRule = ruleObj?.let { r ->
            MatchedRuleInfo(
                type = r.str("type").orEmpty(),
                payload = r.str("payload").orEmpty(),
                target = r.str("target").orEmpty(),
                index = r.int("index"),
                source = r.str("source").orEmpty(),
            )
        }
        val hops = (obj["hops"] as? JsonArray).orEmpty().mapNotNull { el ->
            val h = el as? JsonObject ?: return@mapNotNull null
            RouteHopInfo(
                name = h.str("name").orEmpty(),
                kind = h.str("kind").orEmpty(),
                picked = h.str("picked")?.takeIf { it.isNotBlank() },
                delayMs = h.int("delayMs"),
                reason = h.str("reason").orEmpty(),
            )
        }
        return RouteMatchResultModel(
            target = obj.str("target").orEmpty(),
            port = obj.int("port") ?: 0,
            protocol = obj.str("protocol").orEmpty(),
            mode = obj.str("mode").orEmpty(),
            resolvedIps = obj.strList("resolvedIps"),
            fakeIp = obj.str("fakeIp")?.takeIf { it.isNotBlank() },
            matched = obj.bool("matched") ?: (matchedRule != null),
            rule = matchedRule,
            finalOutbound = obj.str("finalOutbound").orEmpty(),
            outboundKind = obj.str("outboundKind").orEmpty(),
            chains = obj.strList("chains"),
            hops = hops,
            notes = obj.strList("notes"),
        )
    }

    fun buildDnsLookupParams(name: String, qtype: String = "ALL"): JsonObject = buildJsonObject {
        put("name", name.trim())
        put("qtype", qtype.uppercase().takeIf { it in setOf("A", "AAAA", "ALL") } ?: "ALL")
    }

    fun parseDnsLookupResult(jsonText: String): DnsTraceResultModel {
        val obj = json.parseToJsonElement(jsonText).jsonObject
        return DnsTraceResultModel(
            query = obj.str("query").orEmpty(),
            qtype = obj.str("qtype").orEmpty().ifBlank { "A" },
            addresses = obj.strList("addresses"),
            fakeIp = obj.str("fakeIp")?.takeIf { it.isNotBlank() },
            reverseHost = obj.str("reverseHost")?.takeIf { it.isNotBlank() },
            hostsHit = obj.bool("hostsHit") ?: false,
            upstream = obj.str("upstream")?.takeIf { it.isNotBlank() },
            cached = obj.bool("cached") ?: false,
            delayMs = obj.long("delayMs") ?: 0L,
            rcode = obj.str("rcode").orEmpty(),
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull

    private fun JsonObject.strList(key: String): List<String> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }
        }
}
