package io.concordsurge.data.dns

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Parsed representation of a Clash / Mihomo / Concord DNS upstream entry
 * (`[scheme://]host[:port][/path][?query][#proxyName&param=val]`).
 */
sealed interface DnsUpstreamTarget {
    data class Udp(
        val host: String,
        val port: Int,
        val proxyName: String? = null,
    ) : DnsUpstreamTarget

    data class Tcp(
        val host: String,
        val port: Int,
        val proxyName: String? = null,
    ) : DnsUpstreamTarget

    data class Dot(
        val host: String,
        val port: Int,
        val proxyName: String? = null,
    ) : DnsUpstreamTarget

    data class Doh(
        val url: String,
        val host: String,
        val port: Int,
        val proxyName: String? = null,
    ) : DnsUpstreamTarget

    data object SystemDns : DnsUpstreamTarget

    data class Unsupported(
        val protocol: String,
        val reason: String,
    ) : DnsUpstreamTarget

    data class Invalid(
        val reason: String,
    ) : DnsUpstreamTarget
}

object DnsUpstreamSpec {

    private const val DEFAULT_DNS_PORT = 53
    private const val DEFAULT_TLS_PORT = 853
    private const val DEFAULT_HTTPS_PORT = 443

    private data class FragmentInfo(
        val proxyName: String?,
        val params: Map<String, String>,
    )

    fun parse(rawInput: String): DnsUpstreamTarget {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return DnsUpstreamTarget.Invalid("上游地址为空")

        val hashIdx = raw.indexOf('#')
        val basePart = (if (hashIdx >= 0) raw.substring(0, hashIdx) else raw).trim()
        val fragmentPart = if (hashIdx >= 0) raw.substring(hashIdx + 1).trim() else ""
        if (basePart.isEmpty()) return DnsUpstreamTarget.Invalid("上游地址为空")

        val fragment = parseFragment(fragmentPart)

        // Check `system` first (case-insensitive).
        if (basePart.equals("system", ignoreCase = true)) {
            val proxy = fragment.proxyName
            if (proxy != null) {
                return DnsUpstreamTarget.Unsupported(
                    protocol = "system",
                    reason = "system DNS 不支持指定代理 #$proxy",
                )
            }
            return DnsUpstreamTarget.SystemDns
        }

        // Check explicit fragment options that change transport or TLS semantics.
        if (fragment.params["h3"].equals("true", ignoreCase = true) ||
            fragment.params["force-http3"].equals("true", ignoreCase = true)
        ) {
            return DnsUpstreamTarget.Unsupported(
                protocol = "DoH3",
                reason = "暂不支持 HTTP/3 (DoH3) 连接测试",
            )
        }
        if (fragment.params["skip-cert-verify"].equals("true", ignoreCase = true)) {
            return DnsUpstreamTarget.Unsupported(
                protocol = "TLS",
                reason = "暂不支持 skip-cert-verify 选项测试",
            )
        }

        val schemeSep = basePart.indexOf("://")
        if (schemeSep < 0) {
            val parsed = parseHostPort(basePart, DEFAULT_DNS_PORT)
                ?: return DnsUpstreamTarget.Invalid("无效的 DNS 地址")
            return DnsUpstreamTarget.Udp(
                host = parsed.first,
                port = parsed.second,
                proxyName = fragment.proxyName,
            )
        }

        val scheme = basePart.substring(0, schemeSep).trim().lowercase(Locale.ROOT)
        val remainder = basePart.substring(schemeSep + 3).trim()
        if (remainder.isEmpty()) return DnsUpstreamTarget.Invalid("缺少服务器地址")

        return when (scheme) {
            "udp" -> {
                val parsed = parseHostPort(remainder.trimEnd('/'), DEFAULT_DNS_PORT)
                    ?: return DnsUpstreamTarget.Invalid("无效的 UDP 地址")
                DnsUpstreamTarget.Udp(parsed.first, parsed.second, fragment.proxyName)
            }

            "tcp" -> {
                val parsed = parseHostPort(remainder.trimEnd('/'), DEFAULT_DNS_PORT)
                    ?: return DnsUpstreamTarget.Invalid("无效的 TCP 地址")
                DnsUpstreamTarget.Tcp(parsed.first, parsed.second, fragment.proxyName)
            }

            "tls" -> {
                val parsed = parseHostPort(remainder.trimEnd('/'), DEFAULT_TLS_PORT)
                    ?: return DnsUpstreamTarget.Invalid("无效的 DoT 地址")
                DnsUpstreamTarget.Dot(parsed.first, parsed.second, fragment.proxyName)
            }

            "https" -> parseDohUrl(basePart, fragment.proxyName)

            "quic" -> {
                if (parseHostPort(remainder.trimEnd('/'), DEFAULT_TLS_PORT) == null) {
                    return DnsUpstreamTarget.Invalid("无效的 DoQ 地址")
                }
                DnsUpstreamTarget.Unsupported(
                    protocol = "DoQ",
                    reason = "暂不支持 QUIC (DoQ) 连接测试",
                )
            }

            "h3" -> {
                // Validate host syntax before reporting protocol unsupported.
                val probe = runCatching { URI("https://$remainder") }.getOrNull()
                if (probe?.host.isNullOrBlank()) {
                    return DnsUpstreamTarget.Invalid("无效的 DoH3 地址")
                }
                DnsUpstreamTarget.Unsupported(
                    protocol = "DoH3",
                    reason = "暂不支持 HTTP/3 (DoH3) 连接测试",
                )
            }

            "dhcp" -> DnsUpstreamTarget.Unsupported(
                protocol = "DHCP",
                reason = "暂不支持 dhcp:// 连接测试",
            )

            "rcode" -> DnsUpstreamTarget.Unsupported(
                protocol = "RCODE",
                reason = "rcode:// 为本地固定应答，无需连接测试",
            )

            "http" -> DnsUpstreamTarget.Unsupported(
                protocol = "HTTP",
                reason = "暂不支持明文 http:// DoH 测试",
            )

            else -> DnsUpstreamTarget.Unsupported(
                protocol = scheme,
                reason = "暂不支持 $scheme:// 协议连接测试",
            )
        }
    }

    private fun parseDohUrl(baseUrl: String, proxyName: String?): DnsUpstreamTarget {
        val uri = runCatching { URI(baseUrl) }.getOrNull()
            ?: return DnsUpstreamTarget.Invalid("无效的 DoH URL")
        val rawHost = uri.host?.takeIf(String::isNotBlank)
            ?: return DnsUpstreamTarget.Invalid("DoH 地址缺少主机名")
        val port = when {
            uri.port == -1 -> DEFAULT_HTTPS_PORT
            uri.port in 1..65535 -> uri.port
            else -> return DnsUpstreamTarget.Invalid("端口无效")
        }
        val cleanHost = rawHost.removePrefix("[").removeSuffix("]")
        val normalizedPath = uri.rawPath?.takeIf(String::isNotEmpty) ?: "/dns-query"
        val hostPart = if (':' in cleanHost) "[$cleanHost]" else cleanHost
        val portPart = if (uri.port != -1) ":${uri.port}" else ""
        val queryPart = uri.rawQuery?.let { "?$it" }.orEmpty()
        val normalizedUrl = "https://$hostPart$portPart$normalizedPath$queryPart"
        return DnsUpstreamTarget.Doh(
            url = normalizedUrl,
            host = cleanHost,
            port = port,
            proxyName = proxyName,
        )
    }

    private fun parseFragment(fragment: String): FragmentInfo {
        if (fragment.isEmpty()) return FragmentInfo(proxyName = null, params = emptyMap())
        var proxyName: String? = null
        val params = LinkedHashMap<String, String>()
        fragment.split('&').forEach { part ->
            val token = part.trim()
            if (token.isEmpty()) return@forEach
            val eqIdx = token.indexOf('=')
            if (eqIdx > 0) {
                val key = token.substring(0, eqIdx).trim().lowercase(Locale.ROOT)
                val value = decodeFragmentToken(token.substring(eqIdx + 1).trim())
                params[key] = value
            } else if (proxyName == null) {
                val decoded = decodeFragmentToken(token)
                // `DIRECT` explicitly requests direct egress; any other non-empty token is a proxy/outbound.
                if (!decoded.equals("DIRECT", ignoreCase = true)) {
                    proxyName = decoded
                }
            }
        }
        return FragmentInfo(proxyName = proxyName, params = params)
    }

    private fun decodeFragmentToken(token: String): String =
        runCatching { URLDecoder.decode(token.replace("+", "%2B"), "UTF-8") }
            .getOrDefault(token)
            .trim()

    /**
     * Parses `host`, `host:port`, `[ipv6]`, `[ipv6]:port`, or bare unbracketed `ipv6`.
     * Returns `Pair(cleanHost, port)` or null if malformed.
     */
    internal fun parseHostPort(input: String, defaultPort: Int): Pair<String, Int>? {
        val text = input.trim()
        if (text.isEmpty() || text.any(Char::isWhitespace) || '/' in text || '?' in text) return null

        if (text.startsWith('[')) {
            val closeIdx = text.indexOf(']')
            if (closeIdx <= 1) return null
            val host = text.substring(1, closeIdx)
            val rest = text.substring(closeIdx + 1)
            val port = when {
                rest.isEmpty() -> defaultPort
                rest.startsWith(':') -> parsePort(rest.substring(1)) ?: return null
                else -> return null
            }
            return if (isPlausibleHost(host)) host to port else null
        }

        val firstColon = text.indexOf(':')
        val lastColon = text.lastIndexOf(':')
        return when {
            firstColon < 0 -> {
                if (isPlausibleHost(text)) text to defaultPort else null
            }
            firstColon != lastColon -> {
                // Multiple colons without brackets => bare IPv6 literal.
                if (isPlausibleIpv6(text)) text to defaultPort else null
            }
            else -> {
                val host = text.substring(0, firstColon)
                val port = parsePort(text.substring(firstColon + 1)) ?: return null
                if (isPlausibleHost(host)) host to port else null
            }
        }
    }

    private fun parsePort(raw: String): Int? =
        raw.toIntOrNull()?.takeIf { it in 1..65535 }

    private fun isPlausibleHost(host: String): Boolean {
        if (host.isEmpty() || host.startsWith('.') || host.endsWith('.')) return false
        if (':' in host) return isPlausibleIpv6(host)
        return host.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == '-' || ch == '_' }
    }

    private fun isPlausibleIpv6(host: String): Boolean =
        host.isNotEmpty() && host.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.' }
}
