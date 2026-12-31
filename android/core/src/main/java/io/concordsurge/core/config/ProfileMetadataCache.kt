package io.concordsurge.core.config

import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmModuleItem
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, immutable metadata extracted from a single read-only YAML parse.
 *
 * Intentionally holds NO raw SnakeYAML AST maps (`Map<*, *>`) so caching it keeps `:core`
 * PSS low even for multi-megabyte profiles.
 */
data class ParsedProfileMetadata(
    val sha256: String,
    val yamlParseError: String? = null,
    val proxiesParseError: String? = null,
    val rulesParseError: String? = null,
    val dnsMode: DnsMode? = null,
    val mitmConfig: MitmConfigState = MitmConfigState(yamlParseError = yamlParseError),
    val proxyNodes: List<LosslessYamlNodeEditor.YamlProxyMetadata> = emptyList(),
    val yamlGroupNames: List<String> = emptyList(),
    val yamlGroups: List<LosslessYamlNodeEditor.YamlGroupMetadata> = emptyList(),
    val yamlRules: List<String> = emptyList(),
    val rulesDigest: String = "",
    val stormMatcherRules: List<String> = emptyList(),
    val mitmModules: List<MitmModuleItem> = emptyList(),
    val mitmModuleInlineTexts: Map<String, String> = emptyMap(),
    val dialerTargets: List<String> = emptyList(),
    val processModeOverride: String? = null,
    val dnsListenAddress: String = "",
    val dnsEnabled: Boolean = false,
    val customListeners: List<EngineListener> = emptyList(),
) {
    val effectiveProxiesParseError: String?
        get() = yamlParseError ?: proxiesParseError

    val effectiveRulesParseError: String?
        get() = yamlParseError ?: rulesParseError
}

/**
 * Bounded thread-safe metadata cache keyed by YAML content SHA-256.
 * Because the key is the content hash, edits automatically miss and recompute without stale reads.
 */
class ProfileMetadataCache(
    private val maxEntries: Int = 2,
) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, ParsedProfileMetadata>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ParsedProfileMetadata>?): Boolean =
            size > maxEntries
    }

    private val parses = AtomicLong(0L)
    private val hits = AtomicLong(0L)

    val parseCount: Long
        get() = parses.get()

    val hitCount: Long
        get() = hits.get()

    fun getIfPresent(sha256: String): ParsedProfileMetadata? {
        if (sha256.isEmpty()) return null
        synchronized(lock) {
            val found = entries[sha256]
            if (found != null) hits.incrementAndGet()
            return found
        }
    }

    fun put(metadata: ParsedProfileMetadata) {
        if (metadata.sha256.isEmpty()) return
        synchronized(lock) {
            entries[metadata.sha256] = metadata
        }
    }

    fun getOrParse(sha256: String, yamlProvider: () -> String): ParsedProfileMetadata {
        if (sha256.isNotEmpty()) {
            synchronized(lock) {
                entries[sha256]?.let {
                    hits.incrementAndGet()
                    return it
                }
            }
        }
        val yaml = yamlProvider()
        val effectiveSha = sha256.ifEmpty { sha256Hex(yaml.toByteArray(Charsets.UTF_8)) }
        synchronized(lock) {
            entries[effectiveSha]?.let {
                hits.incrementAndGet()
                return it
            }
        }
        val parsed = parse(yaml, effectiveSha)
        parses.incrementAndGet()
        synchronized(lock) {
            entries[effectiveSha] = parsed
        }
        return parsed
    }

    fun parseAndCache(yaml: String, sha256: String): ParsedProfileMetadata {
        if (sha256.isNotEmpty()) {
            synchronized(lock) {
                entries[sha256]?.let {
                    hits.incrementAndGet()
                    return it
                }
            }
        }
        val effectiveSha = sha256.ifEmpty { sha256Hex(yaml.toByteArray(Charsets.UTF_8)) }
        val parsed = parse(yaml, effectiveSha)
        parses.incrementAndGet()
        synchronized(lock) {
            entries[effectiveSha] = parsed
        }
        return parsed
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    companion object {
        private val STORM_RULE_TYPES = setOf(
            "DOMAIN",
            "DOMAIN-SUFFIX",
            "PROCESS-NAME",
            "IP-CIDR",
            "IP-CIDR6",
        )

        /** Parses [yaml] once in read-only mode and extracts all lightweight metadata. */
        fun parse(yaml: String, sha256: String = ""): ParsedProfileMetadata {
            val root = try {
                LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
            } catch (e: YamlParseException) {
                val err = e.message ?: "配置 YAML 无法解析"
                return ParsedProfileMetadata(
                    sha256 = sha256,
                    yamlParseError = err,
                    mitmConfig = MitmConfigState(yamlParseError = err),
                )
            }
            return fromRoot(root, sha256)
        }

        /** Extracts all lightweight metadata from an already-parsed read-only [root] map. */
        fun fromRoot(root: Map<*, *>, sha256: String = ""): ParsedProfileMetadata {
            val proxiesResult = runCatching { LosslessYamlNodeEditor.extractProxyMetadata(root) }
            val proxyNodes = proxiesResult.getOrDefault(emptyList())
            val proxiesError = proxiesResult.exceptionOrNull()?.let { it.message ?: "配置 YAML 无法解析" }

            val yamlGroups = runCatching { LosslessYamlNodeEditor.extractGroupMetadata(root) }
                .getOrDefault(emptyList())
            val yamlGroupNames = if (yamlGroups.isNotEmpty()) {
                yamlGroups.map { it.name }.distinct()
            } else {
                runCatching { LosslessYamlNodeEditor.extractGroupNames(root) }.getOrDefault(emptyList())
            }

            val rulesResult = runCatching { YamlRuleEditor.rulesOf(root) }
            val yamlRules = rulesResult.getOrDefault(emptyList())
            val rulesError = rulesResult.exceptionOrNull()?.let { it.message ?: "配置 YAML 无法解析" }
            val rulesDigest = if (rulesError == null) YamlRuleEditor.digest(yamlRules) else ""
            val stormRules = filterStormMatcherRules(yamlRules)

            val rawDns = (root["dns"] as? Map<*, *>)?.let(LosslessYamlNodeEditor::expandMergeIfPresent)
            val dnsMode = DnsMode.fromWire(rawDns?.get("enhanced-mode")?.toString())
            val dnsListenAddress = rawDns?.get("listen")?.toString().orEmpty()
            val dnsEnabled = rawDns?.get("enable") == true

            val mitmConfig = YamlConfigEditor.readMitmConfigFromRoot(root)
            val mitmModules = runCatching { YamlConfigEditor.parseMitmModules(root) }.getOrDefault(emptyList())
            val mitmModuleInlineTexts = runCatching { YamlConfigEditor.parseMitmModuleInlineTexts(root) }
                .getOrDefault(emptyMap())

            val dialerTargets = (yamlGroupNames + proxyNodes.map { it.name })
                .distinct()
                .filterNot { it.equals(YamlTailscaleInjector.BUILTIN_POLICY_NAME, ignoreCase = true) }

            val processModeOverride = if (root["find-process-mode"] == null) "always" else null

            val customListeners = buildList {
                for (item in root["listeners"] as? List<*> ?: emptyList<Any?>()) {
                    val rawListener = item as? Map<*, *> ?: continue
                    val listener = LosslessYamlNodeEditor.expandMergeIfPresent(rawListener)
                    val port = listener["port"]?.toString() ?: continue
                    val host = listener["listen"]?.toString() ?: "0.0.0.0"
                    val addr = if (':' in host && !host.startsWith("[")) "[$host]:$port" else "$host:$port"
                    add(
                        EngineListener(
                            service = "listener",
                            address = addr,
                            name = listener["name"]?.toString().orEmpty(),
                        ),
                    )
                }
            }

            return ParsedProfileMetadata(
                sha256 = sha256,
                yamlParseError = null,
                proxiesParseError = proxiesError,
                rulesParseError = rulesError,
                dnsMode = dnsMode,
                mitmConfig = mitmConfig,
                proxyNodes = proxyNodes,
                yamlGroupNames = yamlGroupNames,
                yamlGroups = yamlGroups,
                yamlRules = yamlRules,
                rulesDigest = rulesDigest,
                stormMatcherRules = stormRules,
                mitmModules = mitmModules,
                mitmModuleInlineTexts = mitmModuleInlineTexts,
                dialerTargets = dialerTargets,
                processModeOverride = processModeOverride,
                dnsListenAddress = dnsListenAddress,
                dnsEnabled = dnsEnabled,
                customListeners = customListeners,
            )
        }

        fun filterStormMatcherRules(rules: List<String>): List<String> {
            if (rules.isEmpty()) return emptyList()
            val out = ArrayList<String>()
            for (raw in rules) {
                val trimmed = raw.trim()
                val comma = trimmed.indexOf(',')
                if (comma <= 0) continue
                val type = trimmed.substring(0, comma).trim().uppercase()
                if (type in STORM_RULE_TYPES) {
                    out.add(raw)
                }
            }
            return out
        }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
