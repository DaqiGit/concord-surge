package io.concordsurge.core.config

/**
 * Pure-JVM runtime rewriter that upgrades `url-test` proxy groups to `smart` in the ephemeral
 * runtime YAML copy when `CoreSettings.smartUrlTest` is enabled, without ever modifying the
 * user's stored profile YAML on disk.
 */
object SmartGroupRuntimeRewriter {

    private val URL_TEST_ALIASES = setOf("url-test", "urltest", "url_test")

    /**
     * Rewrites all `url-test` (including `urltest` / `url_test` case-insensitive variants) entries
     * inside top-level `proxy-groups:` to `type: smart`, preserving all other fields, all other
     * group types, and all other YAML sections and comments untouched.
     *
     * Returns [yaml] verbatim when no `url-test` groups are present or if parsing fails.
     */
    fun rewriteUrlTestToSmart(
        yaml: String,
        parsedRoot: Map<*, *>? = null,
    ): String {
        val root = parsedRoot ?: runCatching {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        }.getOrNull() ?: return yaml

        val rawGroups = root["proxy-groups"] as? List<*> ?: return yaml
        if (rawGroups.isEmpty()) return yaml

        var changed = false
        val rewritten = ArrayList<Any?>(rawGroups.size)
        for (item in rawGroups) {
            val map = item as? Map<*, *>
            if (map == null) {
                rewritten += item
                continue
            }
            val rawType = map["type"]?.toString()?.trim()?.lowercase().orEmpty()
            if (rawType in URL_TEST_ALIASES) {
                val copy = LinkedHashMap<String, Any?>(map.size)
                for ((k, v) in map.entries) {
                    if (k == null) continue
                    val key = k.toString()
                    copy[key] = if (key == "type") "smart" else v
                }
                rewritten += copy
                changed = true
            } else {
                rewritten += copyOrderedMap(map)
            }
        }
        if (!changed) return yaml

        val dumped = LosslessYamlNodeEditor.dumpSection("proxy-groups", rewritten)
        return YamlBlocks.replaceTopLevel(yaml, "proxy-groups", dumped.split("\n"))
    }

    private fun copyOrderedMap(source: Map<*, *>): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>(source.size)
        for ((k, v) in source.entries) {
            if (k != null) out[k.toString()] = v
        }
        return out
    }
}
