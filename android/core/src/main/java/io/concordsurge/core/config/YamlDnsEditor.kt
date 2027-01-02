package io.concordsurge.core.config

import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsFallbackFilterConfig
import io.concordsurge.shared.model.DnsPolicyEntry

/**
 * Lossless reader and section-scoped writer for the top-level `dns:` YAML block.
 * Unknown/advanced keys inside `dns:` (such as `cache-max-size`, `ipv6-timeout`,
 * `listen-routing-mark`) and all other sections/comments outside `dns:` are preserved.
 */
object YamlDnsEditor {

    private val VALID_ENHANCED_MODES = setOf("fake-ip", "redir-host", "normal")
    private val VALID_FILTER_MODES = setOf("blacklist", "whitelist", "rule")
    private val VALID_CACHE_ALGOS = setOf("lru", "arc")
    private val DNS_CHANGED_KEYS = setOf("dns")

    fun readDnsConfig(yaml: String): DnsConfigState {
        val root = try {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        } catch (e: YamlParseException) {
            return DnsConfigState(yamlParseError = e.message ?: "YAML 语法错误")
        }
        return readDnsConfig(root)
    }

    fun readDnsConfig(root: Map<String, Any?>): DnsConfigState {
        val rawDns = (root["dns"] as? Map<*, *>)?.let(LosslessYamlNodeEditor::expandMergeIfPresent)
            ?: return DnsConfigState(
                enable = true,
                enhancedMode = "fake-ip",
                defaultNameserver = listOf("223.5.5.5", "119.29.29.29"),
                nameserver = listOf("https://doh.pub/dns-query", "https://dns.alidns.com/dns-query"),
                hasDnsSection = false,
            )

        val fallbackFilterMap = rawDns["fallback-filter"] as? Map<*, *>
        val fallbackFilter = DnsFallbackFilterConfig(
            geoip = boolOr(fallbackFilterMap?.get("geoip"), true),
            geoipCode = strOr(fallbackFilterMap?.get("geoip-code"), "CN"),
            geosite = stringList(fallbackFilterMap?.get("geosite")),
            ipcidr = stringList(fallbackFilterMap?.get("ipcidr")),
            domain = stringList(fallbackFilterMap?.get("domain")),
        )

        return DnsConfigState(
            enable = boolOr(rawDns["enable"], false),
            enhancedMode = strOr(rawDns["enhanced-mode"], "redir-host").lowercase()
                .takeIf { it in VALID_ENHANCED_MODES } ?: "redir-host",
            ipv6 = boolOr(rawDns["ipv6"], false),
            respectRules = boolOr(rawDns["respect-rules"], false),
            preferH3 = boolOr(rawDns["prefer-h3"], false),
            useHosts = boolOr(rawDns["use-hosts"], true),
            useSystemHosts = boolOr(rawDns["use-system-hosts"], true),
            cacheAlgorithm = strOr(rawDns["cache-algorithm"], "lru").lowercase()
                .takeIf { it in VALID_CACHE_ALGOS } ?: "lru",
            listen = strOr(rawDns["listen"], ""),
            fakeIpRange = strOr(rawDns["fake-ip-range"], "198.18.0.1/16"),
            fakeIpRange6 = strOr(rawDns["fake-ip-range6"], ""),
            fakeIpFilterMode = strOr(rawDns["fake-ip-filter-mode"], "blacklist").lowercase()
                .takeIf { it in VALID_FILTER_MODES } ?: "blacklist",
            fakeIpFilter = stringList(rawDns["fake-ip-filter"]),
            fakeIpTtl = intOrNull(rawDns["fake-ip-ttl"]),
            defaultNameserver = stringList(rawDns["default-nameserver"]),
            nameserver = stringList(rawDns["nameserver"]),
            fallback = stringList(rawDns["fallback"]),
            fallbackLazyQuery = boolOr(rawDns["fallback-lazy-query"], false),
            proxyServerNameserver = stringList(rawDns["proxy-server-nameserver"]),
            directNameserver = stringList(rawDns["direct-nameserver"]),
            directNameserverFollowPolicy = boolOr(rawDns["direct-nameserver-follow-policy"], false),
            nameserverPolicy = policyList(rawDns["nameserver-policy"]),
            proxyServerNameserverPolicy = policyList(rawDns["proxy-server-nameserver-policy"]),
            fallbackFilter = fallbackFilter,
            hasDnsSection = true,
        )
    }

    fun updateDnsConfigInYaml(yaml: String, config: DnsConfigState): String {
        val root = LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        val enhancedMode = config.enhancedMode.trim().lowercase().also {
            require(it in VALID_ENHANCED_MODES) { "不支持的 DNS 增强模式：$it" }
        }
        val filterMode = config.fakeIpFilterMode.trim().lowercase().also {
            require(it in VALID_FILTER_MODES) { "不支持的 Fake-IP 过滤模式：$it" }
        }
        val cacheAlgo = config.cacheAlgorithm.trim().lowercase().also {
            require(it in VALID_CACHE_ALGOS) { "不支持的缓存算法：$it" }
        }

        val cleanNameserver = cleanList(config.nameserver)
        val cleanDefault = cleanList(config.defaultNameserver)
        val cleanFallback = cleanList(config.fallback)
        val cleanProxyServerNs = cleanList(config.proxyServerNameserver)
        val cleanDirectNs = cleanList(config.directNameserver)
        val cleanFakeIpFilter = cleanList(config.fakeIpFilter)
        val cleanNsPolicy = cleanPolicy(config.nameserverPolicy)
        val cleanProxyPolicy = cleanPolicy(config.proxyServerNameserverPolicy)

        if (config.enable) {
            require(cleanNameserver.isNotEmpty()) { "启用 DNS 时，默认 Nameserver 不能为空" }
        }
        if (config.respectRules) {
            require(cleanProxyServerNs.isNotEmpty()) { "开启「遵循分流规则 (respect-rules)」时，Proxy Server Nameserver 不能为空" }
        }
        if (cleanProxyPolicy.isNotEmpty()) {
            require(cleanProxyServerNs.isNotEmpty()) { "配置 Proxy Server Nameserver Policy 时，Proxy Server Nameserver 不能为空" }
        }

        // Preserve any untouched keys inside `dns:` (e.g. ipv6-timeout, cache-max-size, listen-routing-mark).
        val existingDns = LinkedHashMap<String, Any?>()
        (root["dns"] as? Map<*, *>)?.let(LosslessYamlNodeEditor::expandMergeIfPresent)?.forEach { (k, v) ->
            if (k != null) existingDns[k.toString()] = v
        }

        val dnsMap = LinkedHashMap<String, Any?>()
        dnsMap["enable"] = config.enable
        dnsMap["enhanced-mode"] = enhancedMode
        dnsMap["ipv6"] = config.ipv6
        if (config.listen.isNotBlank()) dnsMap["listen"] = config.listen.trim()
        dnsMap["use-hosts"] = config.useHosts
        dnsMap["use-system-hosts"] = config.useSystemHosts
        dnsMap["respect-rules"] = config.respectRules
        dnsMap["prefer-h3"] = config.preferH3
        if (cacheAlgo != "lru" || existingDns.containsKey("cache-algorithm")) {
            dnsMap["cache-algorithm"] = cacheAlgo
        }

        val range4 = config.fakeIpRange.trim()
        if (range4.isNotEmpty()) dnsMap["fake-ip-range"] = range4
        val range6 = config.fakeIpRange6.trim()
        if (range6.isNotEmpty()) dnsMap["fake-ip-range6"] = range6
        if (filterMode != "blacklist" || existingDns.containsKey("fake-ip-filter-mode")) {
            dnsMap["fake-ip-filter-mode"] = filterMode
        }
        if (cleanFakeIpFilter.isNotEmpty()) {
            dnsMap["fake-ip-filter"] = cleanFakeIpFilter
        }
        val fakeIpTtl = config.fakeIpTtl
        if (fakeIpTtl != null && fakeIpTtl > 0) {
            dnsMap["fake-ip-ttl"] = fakeIpTtl
        }

        if (cleanDefault.isNotEmpty()) dnsMap["default-nameserver"] = cleanDefault
        if (cleanNameserver.isNotEmpty()) dnsMap["nameserver"] = cleanNameserver
        if (cleanProxyServerNs.isNotEmpty()) dnsMap["proxy-server-nameserver"] = cleanProxyServerNs
        if (cleanDirectNs.isNotEmpty()) dnsMap["direct-nameserver"] = cleanDirectNs
        if (config.directNameserverFollowPolicy || existingDns.containsKey("direct-nameserver-follow-policy")) {
            dnsMap["direct-nameserver-follow-policy"] = config.directNameserverFollowPolicy
        }
        if (cleanNsPolicy.isNotEmpty()) dnsMap["nameserver-policy"] = policyToYamlMap(cleanNsPolicy)
        if (cleanProxyPolicy.isNotEmpty()) dnsMap["proxy-server-nameserver-policy"] = policyToYamlMap(cleanProxyPolicy)
        if (cleanFallback.isNotEmpty()) {
            dnsMap["fallback"] = cleanFallback
            if (config.fallbackLazyQuery || existingDns.containsKey("fallback-lazy-query")) {
                dnsMap["fallback-lazy-query"] = config.fallbackLazyQuery
            }
            val ff = buildFallbackFilterMap(config.fallbackFilter, existingDns["fallback-filter"] as? Map<*, *>)
            if (ff.isNotEmpty()) dnsMap["fallback-filter"] = ff
        } else if (existingDns.containsKey("fallback-filter")) {
            val ff = buildFallbackFilterMap(config.fallbackFilter, existingDns["fallback-filter"] as? Map<*, *>)
            if (ff.isNotEmpty()) dnsMap["fallback-filter"] = ff
        }

        // Copy back any unknown keys from the original `dns:` block so nothing custom is lost.
        existingDns.forEach { (k, v) ->
            if (k !in MANAGED_KEYS && !dnsMap.containsKey(k)) {
                dnsMap[k] = v
            }
        }

        val blockLines = LosslessYamlNodeEditor.dumpSection("dns", dnsMap).split("\n")
        val updated = YamlBlocks.replaceTopLevel(yaml, "dns", blockLines)
        return YamlEditGuard.verifyWithParsedBefore(root, updated, DNS_CHANGED_KEYS).yaml
    }

    private fun buildFallbackFilterMap(
        filter: DnsFallbackFilterConfig,
        existing: Map<*, *>?,
    ): LinkedHashMap<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        val geosite = cleanList(filter.geosite)
        val ipcidr = cleanList(filter.ipcidr)
        val domain = cleanList(filter.domain)
        val code = filter.geoipCode.trim().uppercase()
        map["geoip"] = filter.geoip
        if (code.isNotEmpty()) map["geoip-code"] = code
        if (geosite.isNotEmpty()) map["geosite"] = geosite
        if (ipcidr.isNotEmpty()) map["ipcidr"] = ipcidr
        if (domain.isNotEmpty()) map["domain"] = domain
        existing?.forEach { (k, v) ->
            val key = k?.toString() ?: return@forEach
            if (key !in FALLBACK_FILTER_MANAGED_KEYS && !map.containsKey(key)) {
                map[key] = v
            }
        }
        return map
    }

    private fun policyToYamlMap(entries: List<DnsPolicyEntry>): LinkedHashMap<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        entries.forEach { entry ->
            map[entry.match] = if (entry.servers.size == 1) entry.servers.first() else entry.servers
        }
        return map
    }

    private fun cleanList(items: List<String>): List<String> =
        items.map(String::trim).filter(String::isNotEmpty).distinct()

    private fun cleanPolicy(entries: List<DnsPolicyEntry>): List<DnsPolicyEntry> =
        entries.mapNotNull { entry ->
            val key = entry.match.trim()
            val servers = cleanList(entry.servers)
            if (key.isEmpty() || servers.isEmpty()) null else DnsPolicyEntry(key, servers)
        }

    private fun boolOr(raw: Any?, default: Boolean): Boolean = when (raw) {
        is Boolean -> raw
        is String -> when (raw.trim().lowercase()) {
            "true", "yes", "on" -> true
            "false", "no", "off" -> false
            else -> default
        }
        else -> default
    }

    private fun strOr(raw: Any?, default: String): String =
        raw?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: default

    private fun intOrNull(raw: Any?): Int? = when (raw) {
        is Number -> raw.toInt()
        is String -> raw.trim().toIntOrNull()
        else -> null
    }

    private fun stringList(raw: Any?): List<String> = when (raw) {
        is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
        is String -> raw.trim().takeIf(String::isNotEmpty)?.let(::listOf) ?: emptyList()
        else -> emptyList()
    }

    private fun policyList(raw: Any?): List<DnsPolicyEntry> {
        val map = raw as? Map<*, *> ?: return emptyList()
        return map.entries.mapNotNull { (k, v) ->
            val key = k?.toString()?.trim().orEmpty()
            val servers = stringList(v)
            if (key.isEmpty() || servers.isEmpty()) null else DnsPolicyEntry(key, servers)
        }
    }

    private val MANAGED_KEYS = setOf(
        "enable",
        "enhanced-mode",
        "ipv6",
        "listen",
        "use-hosts",
        "use-system-hosts",
        "respect-rules",
        "prefer-h3",
        "cache-algorithm",
        "fake-ip-range",
        "fake-ip-range6",
        "fake-ip-filter-mode",
        "fake-ip-filter",
        "fake-ip-ttl",
        "default-nameserver",
        "nameserver",
        "fallback",
        "fallback-lazy-query",
        "proxy-server-nameserver",
        "direct-nameserver",
        "direct-nameserver-follow-policy",
        "nameserver-policy",
        "proxy-server-nameserver-policy",
        "fallback-filter",
    )

    private val FALLBACK_FILTER_MANAGED_KEYS = setOf(
        "geoip",
        "geoip-code",
        "geosite",
        "ipcidr",
        "domain",
    )
}
