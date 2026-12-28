package io.concordsurge.core.config

/**
 * Line-surgical CRUD and reordering for top-level `rules:` in Clash YAML.
 * Preserves comments and formatting across all other YAML sections.
 */
object YamlRuleEditor {

    fun listRules(yaml: String): List<String> {
        val lines = normalizeLines(yaml)
        val headerIdx = findRulesHeader(lines)
        if (headerIdx == -1) return emptyList()

        val inline = valueAfterColon(lines[headerIdx])
        if (inline == "[]" || inline == "null" || inline == "~") return emptyList()
        if (inline.startsWith("[") && inline.endsWith("]")) {
            val inner = inline.substring(1, inline.length - 1).trim()
            if (inner.isEmpty()) return emptyList()
            return inner.split(",").map { unquote(it.trim()) }.filter { it.isNotEmpty() }
        }

        val end = findBlockEnd(lines, headerIdx)
        val out = mutableListOf<String>()
        for (i in (headerIdx + 1) until end) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (trimmed.startsWith("-")) {
                val item = unquote(trimmed.removePrefix("-").trim())
                if (item.isNotEmpty()) out.add(item)
            }
        }
        return out
    }

    fun replaceRules(yaml: String, rules: List<String>): String {
        val cleanRules = rules.map { it.trim().removePrefix("-").trim() }.filter { it.isNotEmpty() }
        val lines = normalizeLines(yaml)
        val headerIdx = findRulesHeader(lines)
        val newBlock = buildList {
            if (cleanRules.isEmpty()) {
                add("rules: []")
            } else {
                add("rules:")
                cleanRules.forEach { rule ->
                    add("  - ${formatRuleScalar(rule)}")
                }
            }
        }

        if (headerIdx == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) {
                lines.add("")
            }
            lines.addAll(newBlock)
            return lines.joinToString("\n") + "\n"
        }

        val end = findBlockEnd(lines, headerIdx)
        for (i in (end - 1) downTo headerIdx) {
            lines.removeAt(i)
        }
        lines.addAll(headerIdx, newBlock)
        return lines.joinToString("\n") + "\n"
    }

    fun addRule(yaml: String, ruleLine: String, atTop: Boolean = true): String {
        val clean = ruleLine.trim().removePrefix("-").trim()
        require(clean.isNotEmpty()) { "规则内容不能为空" }
        val current = listRules(yaml).toMutableList()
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
        val clean = newRuleLine.trim().removePrefix("-").trim()
        require(clean.isNotEmpty()) { "规则内容不能为空" }
        val current = listRules(yaml).toMutableList()
        require(index in current.indices) { "规则索引越界: $index" }
        current[index] = clean
        return replaceRules(yaml, current)
    }

    fun deleteRule(yaml: String, index: Int): String {
        val current = listRules(yaml).toMutableList()
        require(index in current.indices) { "规则索引越界: $index" }
        current.removeAt(index)
        return replaceRules(yaml, current)
    }

    fun moveRule(yaml: String, fromIndex: Int, toIndex: Int): String {
        val current = listRules(yaml).toMutableList()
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

    private fun unquote(raw: String): String {
        val t = raw.trim()
        if (t.length >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
            return t.substring(1, t.length - 1)
        }
        return t
    }

    private fun normalizeLines(yaml: String): MutableList<String> {
        val normalized = yaml.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n").toMutableList()
        if (normalized.endsWith("\n") && lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }
        return lines
    }

    private fun findRulesHeader(lines: List<String>): Int =
        lines.indexOfFirst { line ->
            !line.startsWith(" ") && !line.startsWith("\t") &&
                line.startsWith("rules:") &&
                (line.length == 6 || line[6].isWhitespace() || line[6] == '#')
        }

    private fun valueAfterColon(line: String): String {
        val colon = line.indexOf(':')
        if (colon < 0) return ""
        val raw = line.substring(colon + 1)
        val comment = raw.indexOf('#')
        return (if (comment >= 0) raw.substring(0, comment) else raw).trim()
    }

    private fun findBlockEnd(lines: List<String>, headerIdx: Int): Int {
        var idx = headerIdx + 1
        var lastContent = idx
        while (idx < lines.size) {
            val line = lines[idx]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                idx++
                continue
            }
            if (!line.startsWith(" ") && !line.startsWith("\t")) {
                break
            }
            idx++
            lastContent = idx
        }
        return lastContent
    }
}
