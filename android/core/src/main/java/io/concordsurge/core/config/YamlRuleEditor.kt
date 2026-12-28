package io.concordsurge.core.config

import java.security.MessageDigest

/**
 * Line-surgical CRUD and reordering for top-level `rules:` in Clash YAML.
 * Preserves comments and formatting across all other YAML sections.
 */
object YamlRuleEditor {

    /**
     * Reads rules with a real YAML parser: trailing comments, quoting, flow lists and items written
     * at the same indent as `rules:` all have to come out as the plain rule text. Throws on an
     * unreadable document, so that nobody takes it for one without rules.
     */
    fun listRules(yaml: String): List<String> = rulesOf(LosslessYamlNodeEditor.parseRootMapStrict(yaml))

    private fun mutableRules(yaml: String): MutableList<String> = listRules(yaml).toMutableList()

    internal fun rulesOf(root: Map<String, Any?>): List<String> {
        val list = when (val raw = root["rules"]) {
            null -> return emptyList()
            is List<*> -> raw
            else -> throw YamlParseException("配置中的 rules 必须是列表")
        }
        return list.mapIndexedNotNull { i, item ->
            if (item is Map<*, *> || item is List<*>) throw YamlParseException("第 ${i + 1} 条规则不是文本，请用文本编辑器检查")
            item?.toString()?.trim()?.takeIf(String::isNotEmpty)
        }
    }

    /** Names a list of rules, for [replaceRulesIfUnchanged]. */
    fun digest(rules: List<String>): String =
        MessageDigest.getInstance("SHA-256")
            .digest(rules.joinToString("\n", prefix = "${rules.size}\n").toByteArray())
            .joinToString("") { "%02x".format(it) }

    /**
     * Saves an edited list, provided the profile still holds the rules the edit started from. An
     * editor that never got to see them (a failed read, a lost connection) has no valid
     * [baseDigest], and so cannot replace a whole list with the one rule it knows.
     */
    fun replaceRulesIfUnchanged(yaml: String, rules: List<String>, baseDigest: String): String {
        val current = listRules(yaml)
        if (baseDigest != digest(current)) {
            throw IllegalStateException(
                if (baseDigest.isBlank()) {
                    "规则列表没有成功加载，已拒绝保存，原有 ${current.size} 条规则未改动。请重新打开规则页。"
                } else {
                    "配置里的规则已被其他操作修改（现有 ${current.size} 条），已拒绝保存。请重新打开规则页再编辑。"
                },
            )
        }
        return replaceRules(yaml, rules)
    }

    fun replaceRules(yaml: String, rules: List<String>): String {
        val cleanRules = rules.map(::cleanRule).filter { it.isNotEmpty() }
        val updated = YamlBlocks.replaceTopLevel(yaml, "rules", ruleBlock(cleanRules))
        YamlEditGuard.verify(yaml, updated, setOf("rules"))
        check(listRules(updated) == cleanRules) { "规则写入后与编辑内容不一致，已取消保存" }
        return updated
    }

    internal fun ruleBlock(rules: List<String>): List<String> =
        if (rules.isEmpty()) listOf("rules: []") else listOf("rules:") + rules.map { "  - ${formatRuleScalar(it)}" }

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

    /** [rule] as a YAML scalar: plain when that reads back as the same text. */
    internal fun formatRuleScalar(rule: String): String {
        val needsQuote = rule.isEmpty() || rule.first() in "*-!&?|>%@`\"'[]{}#:, " || rule.endsWith(":") ||
            rule.contains(": ") || rule.contains("#") || rule.any { it < ' ' }
        return if (needsQuote) {
            "\"${rule.replace("\\", "\\\\").replace("\"", "\\\"").replace("\t", "\\t")}\""
        } else {
            rule
        }
    }
}
