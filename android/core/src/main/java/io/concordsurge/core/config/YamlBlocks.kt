package io.concordsurge.core.config

/**
 * Shared line-level primitives for locating block-style YAML sections.
 *
 * The important rule is [findBlockEnd]: YAML allows the items of a sequence to sit at the *same*
 * indent as the key that owns them, which is how many Clash profiles are written:
 *
 * ```yaml
 * proxies:
 * - name: a
 * rules:
 * - MATCH,PROXY
 * ```
 */
internal object YamlBlocks {

    fun normalizeLines(yaml: String): MutableList<String> {
        val normalized = yaml.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n").toMutableList()
        if (normalized.endsWith("\n") && lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }
        return lines
    }

    fun join(lines: List<String>): String = lines.joinToString("\n") + "\n"

    fun isBlankOrComment(line: String): Boolean {
        val trimmed = line.trim()
        return trimmed.isEmpty() || trimmed.startsWith("#")
    }

    fun leadingSpaces(line: String): Int = line.length - line.trimStart(' ').length

    fun isKey(trimmedLine: String, key: String): Boolean {
        if (!trimmedLine.startsWith("$key:")) return false
        val rest = trimmedLine.substring(key.length + 1)
        return rest.isEmpty() || rest.first().isWhitespace()
    }

    fun findTopLevelKey(lines: List<String>, key: String): Int =
        lines.indexOfFirst { isKey(it, key) }

    /** Value after the first `:`, without a trailing comment (`#` starts one only after a space). */
    fun valueAfterColon(line: String): String {
        val colon = line.indexOf(':')
        if (colon < 0) return ""
        return stripComment(line.substring(colon + 1)).trim()
    }

    fun stripComment(raw: String): String {
        var quote: Char? = null
        for (i in raw.indices) {
            val ch = raw[i]
            when {
                quote != null -> if (ch == quote && !(quote == '"' && raw[i - 1] == '\\')) quote = null
                (ch == '"' || ch == '\'') && raw.substring(0, i).isBlank() -> quote = ch
                ch == '#' && (i == 0 || raw[i - 1].isWhitespace()) -> return raw.substring(0, i)
            }
        }
        return raw
    }

    /** Exclusive end of the block opened at [headerIndex], excluding trailing blanks and comments. */
    fun findBlockEnd(lines: List<String>, headerIndex: Int, parentIndent: Int = 0): Int {
        var lastContent = headerIndex + 1
        for (idx in (headerIndex + 1) until lines.size) {
            val line = lines[idx]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            val belongs = indent > parentIndent || line.startsWith("\t") ||
                (indent == parentIndent && continuesAtSameIndent(line.trimStart()))
            if (!belongs) break
            lastContent = idx + 1
        }
        return lastContent
    }

    private fun continuesAtSameIndent(trimmed: String): Boolean =
        trimmed == "-" || trimmed.startsWith("- ") || trimmed.startsWith("]") || trimmed.startsWith("}")

    /** Replaces the top-level [key] section, or appends it when the document has none. */
    fun replaceTopLevel(yaml: String, key: String, block: List<String>): String {
        val lines = normalizeLines(yaml)
        val header = findTopLevelKey(lines, key)
        if (header == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
            lines.addAll(block)
        } else {
            lines.subList(header, findBlockEnd(lines, header)).clear()
            lines.addAll(header, block)
        }
        return join(lines)
    }

    /** Removes the top-level [key] section when present, preserving surrounding lines and comments. */
    fun removeTopLevel(yaml: String, key: String): String {
        val lines = normalizeLines(yaml)
        val header = findTopLevelKey(lines, key)
        if (header == -1) return yaml
        lines.subList(header, findBlockEnd(lines, header)).clear()
        return if (lines.isEmpty()) "\n" else join(lines)
    }
}
