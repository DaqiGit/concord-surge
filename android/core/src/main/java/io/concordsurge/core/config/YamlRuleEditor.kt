package io.concordsurge.core.config

/**
 * Line-surgical CRUD and reordering for top-level `rules:` in Clash YAML.
 * Preserves comments and formatting across all other YAML sections.
 */
object YamlRuleEditor {

    /**
     * Reads rules with a real YAML parser: trailing comments, quoting, flow lists and items written
     * at the same indent as `rules:` all have to come out as the plain rule text.
     */
    fun listRules(yaml: String): List<String> = rulesOf(LosslessYamlNodeEditor.parseRootMap(yaml))

    /** For edits: an unreadable document must fail instead of being rewritten without its rules. */
    private fun mutableRules(yaml: String): MutableList<String> =
        rulesOf(LosslessYamlNodeEditor.parseRootMapStrict(yaml)).toMutableList()

    private fun rulesOf(root: Map<String, Any?>): List<String> =
        (root["rules"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()

    fun replaceRules(yaml: String, rules: List<String>): String {
        val cleanRules = rules.map(::cleanRule).filter { it.isNotEmpty() }
        val block = if (cleanRules.isEmpty()) {
            listOf("rules: []")
        } else {
            listOf("rules:") + cleanRules.map { "  - ${formatRuleScalar(it)}" }
        }
        return YamlBlocks.replaceTopLevel(yaml, "rules", block)
    }

    private fun cleanRule(raw: String): String = raw.trim().removePrefix("- ").trim()

    fun addRule(yaml: String, ruleLine: String, atTop: Boolean = true): String {
        val clean = cleanRule(ruleLine)
        require(clean.isNotEmpty()) { "规则内容不能为空" }
        val current = mutableRules(yaml)
        if (atTop) {
            current.add(0, clean)
        } else {
            // Keep MATCH rule at the very bottom if present when appending.
            val matchIdx = current.indexOfFirst { it.startsWith("MATCH,", ignoreCase = true) }
            if (matchIdx >= 0 && !clean.startsWith("MATCH,", ignoreCase = true)) {
                current.add(matchIdx, clean)
            } else {
                current.add(clean)
            }
        }
        return replaceRules(yaml, current)
    }

    fun updateRule(yaml: String, index: Int, newRuleLine: String): String {
        val clean = cleanRule(newRuleLine)
        require(clean.isNotEmpty()) { "规则内容不能为空" }
        val current = mutableRules(yaml)
        require(index in current.indices) { "规则索引越界: $index" }
        current[index] = clean
        return replaceRules(yaml, current)
    }

    fun deleteRule(yaml: String, index: Int): String {
        val current = mutableRules(yaml)
        require(index in current.indices) { "规则索引越界: $index" }
        current.removeAt(index)
        return replaceRules(yaml, current)
    }

    fun moveRule(yaml: String, fromIndex: Int, toIndex: Int): String {
        val current = mutableRules(yaml)
        require(fromIndex in current.indices && toIndex in current.indices) {
            "规则移动索引越界: $fromIndex -> $toIndex"
        }
        if (fromIndex == toIndex) return yaml
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        return replaceRules(yaml, current)
    }

    private fun formatRuleScalar(rule: String): String {
        val needsQuote = rule.startsWith("*") || rule.startsWith("-") || rule.startsWith("!") ||
            rule.contains(": ") || rule.contains("#")
        return if (needsQuote) {
            "\"${rule.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        } else {
            rule
        }
    }
}
