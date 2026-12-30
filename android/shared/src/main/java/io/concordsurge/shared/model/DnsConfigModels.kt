package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

@Serializable
data class DnsFallbackFilterConfig(
    val geoip: Boolean = true,
    val geoipCode: String = "CN",
    val geosite: List<String> = emptyList(),
    val ipcidr: List<String> = emptyList(),
    val domain: List<String> = emptyList(),
)

@Serializable
data class DnsPolicyEntry(
    val match: String = "",
    val servers: List<String> = emptyList(),
)

/** Editable view of the active profile's top-level `dns:` YAML section. */
@Serializable
data class DnsConfigState(
    val enable: Boolean = true,
    val enhancedMode: String = "fake-ip",
    val ipv6: Boolean = false,
    val respectRules: Boolean = false,
    val preferH3: Boolean = false,
    val useHosts: Boolean = true,
    val useSystemHosts: Boolean = true,
    val cacheAlgorithm: String = "lru",
    val listen: String = "",
    val fakeIpRange: String = "198.18.0.1/16",
    val fakeIpRange6: String = "",
    val fakeIpFilterMode: String = "blacklist",
    val fakeIpFilter: List<String> = emptyList(),
    val fakeIpTtl: Int? = null,
    val defaultNameserver: List<String> = emptyList(),
    val nameserver: List<String> = emptyList(),
    val fallback: List<String> = emptyList(),
    val fallbackLazyQuery: Boolean = false,
    val proxyServerNameserver: List<String> = emptyList(),
    val directNameserver: List<String> = emptyList(),
    val directNameserverFollowPolicy: Boolean = false,
    val nameserverPolicy: List<DnsPolicyEntry> = emptyList(),
    val proxyServerNameserverPolicy: List<DnsPolicyEntry> = emptyList(),
    val fallbackFilter: DnsFallbackFilterConfig = DnsFallbackFilterConfig(),
    val hasDnsSection: Boolean = false,
    val yamlParseError: String? = null,
)
