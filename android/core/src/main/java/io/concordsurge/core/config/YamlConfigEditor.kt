package io.concordsurge.core.config

import io.concordsurge.shared.model.MitmConfigState

/**
 * Surgical line-based YAML editors that preserve comments, key ordering, and unknown
 * node/rule fields when mutating `rules:` or `mitm:` in Clash YAML profiles.
 */
object YamlConfigEditor {

    /**
     * Prepends [ruleLine] (e.g. `DOMAIN,example.com,DIRECT`) to the top of the top-level
     * `rules:` list. Deduplicates if the exact rule is already first.
     */
    fun prependRuleToYaml(yaml: String, ruleLine: String): String {
        val cleanRule = ruleLine.trim().removePrefix("-").trim()
        require(cleanRule.isNotEmpty()) { "Rule line must not be blank" }

        val lines = normalizeLines(yaml)
        val rulesHeaderIndex = findTopLevelKey(lines, "rules")
        val formattedItem = "- ${formatScalarIfNeeded(cleanRule)}"

        if (rulesHeaderIndex == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) {
                lines.add("")
            }
            lines.add("rules:")
            lines.add("  $formattedItem")
            return lines.joinToString("\n") + "\n"
        }

        val headerLine = lines[rulesHeaderIndex]
        val inlineValue = valueAfterColon(headerLine)
        if (inlineValue == "[]" || inlineValue == "null" || inlineValue == "~") {
            lines[rulesHeaderIndex] = "rules:"
            lines.add(rulesHeaderIndex + 1, "  $formattedItem")
            return lines.joinToString("\n") + "\n"
        }
        if (inlineValue.startsWith("[") && inlineValue.endsWith("]")) {
            val inner = inlineValue.substring(1, inlineValue.length - 1).trim()
            val existing = if (inner.isEmpty()) emptyList() else inner.split(",").map { it.trim() }
            lines[rulesHeaderIndex] = "rules:"
            val expanded = buildList {
                add("  $formattedItem")
                existing.forEach { item ->
                    val stripped = unquoteScalar(item)
                    if (!stripped.equals(cleanRule, ignoreCase = true)) {
                        add("  - $item")
                    }
                }
            }
            lines.addAll(rulesHeaderIndex + 1, expanded)
            return lines.joinToString("\n") + "\n"
        }

        val blockEnd = findBlockEnd(lines, rulesHeaderIndex, parentIndent = 0)
        var firstItemIndex = -1
        var itemIndent = 2
        for (i in (rulesHeaderIndex + 1) until blockEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val trimmed = line.trimStart()
            if (trimmed.startsWith("-")) {
                firstItemIndex = i
                itemIndent = leadingSpaces(line)
                break
            }
        }

        if (firstItemIndex != -1) {
            val existingFirst = unquoteScalar(lines[firstItemIndex].trimStart().removePrefix("-").trim())
            if (existingFirst.equals(cleanRule, ignoreCase = true)) {
                return lines.joinToString("\n") + "\n"
            }
            lines.add(firstItemIndex, " ".repeat(itemIndent) + formattedItem)
        } else {
            lines.add(rulesHeaderIndex + 1, "  $formattedItem")
        }
        return lines.joinToString("\n") + "\n"
    }

    /**
     * Reads `enable`, `decrypt-tls`, `ca-fingerprint`, and `hostname` from the top-level
     * `mitm:` section of [yaml].
     */
    fun readMitmConfigFromYaml(yaml: String): MitmConfigState {
        val lines = normalizeLines(yaml)
        val mitmIndex = findTopLevelKey(lines, "mitm")
        if (mitmIndex == -1) return MitmConfigState()

        val mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
        var enable = false
        var decryptTls = false
        var caFingerprint = ""
        val hostnames = mutableListOf<String>()

        var i = mitmIndex + 1
        while (i < mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) {
                i++
                continue
            }
            val indent = leadingSpaces(line)
            val trimmed = line.trimStart()
            when {
                isYamlKey(trimmed, "enable") -> {
                    enable = valueAfterColon(trimmed).equals("true", ignoreCase = true)
                    i++
                }

                isYamlKey(trimmed, "decrypt-tls") -> {
                    decryptTls = valueAfterColon(trimmed).equals("true", ignoreCase = true)
                    i++
                }

                isYamlKey(trimmed, "ca-fingerprint") -> {
                    caFingerprint = unquoteScalar(valueAfterColon(trimmed))
                    i++
                }

                isYamlKey(trimmed, "hostname") -> {
                    val inline = valueAfterColon(trimmed)
                    if (inline.startsWith("[") && inline.endsWith("]")) {
                        val inner = inline.substring(1, inline.length - 1).trim()
                        if (inner.isNotEmpty()) {
                            inner.split(",").map { unquoteScalar(it.trim()) }
                                .filter { it.isNotEmpty() }
                                .forEach(hostnames::add)
                        }
                        i++
                    } else {
                        val listEnd = findBlockEnd(lines, i, parentIndent = indent)
                        for (j in (i + 1) until listEnd) {
                            val itemLine = lines[j]
                            if (isBlankOrComment(itemLine)) continue
                            val itemTrimmed = itemLine.trimStart()
                            if (itemTrimmed.startsWith("-")) {
                                val value = unquoteScalar(itemTrimmed.removePrefix("-").trim())
                                if (value.isNotEmpty()) hostnames.add(value)
                            }
                        }
                        i = listEnd
                    }
                }

                else -> {
                    // Skip nested block safely so we don't confuse child keys (e.g. inside modules/limits)
                    val childEnd = findBlockEnd(lines, i, parentIndent = indent)
                    i = maxOf(i + 1, childEnd)
                }
            }
        }

        return MitmConfigState(
            enable = enable,
            decryptTls = decryptTls,
            caFingerprint = caFingerprint,
            hostnames = hostnames,
        )
    }

    /**
     * Locally updates `enable`, `decrypt-tls`, `ca-fingerprint`, and `hostname` inside
     * top-level `mitm:`, preserving `limits:`, rewrite rules, scripts, modules, comments,
     * and all other sections of the YAML file.
     */
    fun updateMitmConfigInYaml(
        yaml: String,
        enable: Boolean,
        decryptTls: Boolean,
        caFingerprint: String,
        hostnames: List<String>,
    ): String {
        val cleanHosts = hostnames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanFp = caFingerprint.trim()
        val lines = normalizeLines(yaml)
        val mitmIndex = findTopLevelKey(lines, "mitm")

        if (mitmIndex == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) {
                lines.add("")
            }
            lines.add("mitm:")
            lines.add("  enable: $enable")
            lines.add("  decrypt-tls: $decryptTls")
            if (cleanFp.isNotEmpty()) {
                lines.add("  ca-fingerprint: ${quoteYaml(cleanFp)}")
            }
            appendHostnameBlock(lines, indent = 2, hostnames = cleanHosts)
            return lines.joinToString("\n") + "\n"
        }

        val headerValue = valueAfterColon(lines[mitmIndex])
        if (headerValue == "null" || headerValue == "~") {
            lines[mitmIndex] = "mitm:"
        }

        var mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
        var childIndent = 2
        for (i in (mitmIndex + 1) until mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            if (indent > 0) {
                childIndent = indent
                break
            }
        }
        val pad = " ".repeat(childIndent)

        // Helper to replace or insert a single scalar key at childIndent inside mitm:.
        fun upsertScalar(key: String, formattedValue: String?) {
            mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
            var foundIdx = -1
            for (i in (mitmIndex + 1) until mitmEnd) {
                val line = lines[i]
                if (isBlankOrComment(line)) continue
                if (leadingSpaces(line) == childIndent && isYamlKey(line.trimStart(), key)) {
                    foundIdx = i
                    break
                }
            }
            if (formattedValue == null) {
                if (foundIdx != -1) {
                    lines.removeAt(foundIdx)
                }
                return
            }
            val newLine = "$pad$key: $formattedValue"
            if (foundIdx != -1) {
                lines[foundIdx] = newLine
            } else {
                lines.add(mitmIndex + 1, newLine)
            }
        }

        // Helper to replace or insert `hostname:` list block inside mitm:.
        fun upsertHostnames() {
            mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
            var foundIdx = -1
            for (i in (mitmIndex + 1) until mitmEnd) {
                val line = lines[i]
                if (isBlankOrComment(line)) continue
                if (leadingSpaces(line) == childIndent && isYamlKey(line.trimStart(), "hostname")) {
                    foundIdx = i
                    break
                }
            }
            val block = mutableListOf<String>()
            appendHostnameBlock(block, indent = childIndent, hostnames = cleanHosts)
            if (foundIdx != -1) {
                val hostBlockEnd = findBlockEnd(lines, foundIdx, parentIndent = childIndent)
                for (r in (hostBlockEnd - 1) downTo foundIdx) {
                    lines.removeAt(r)
                }
                lines.addAll(foundIdx, block)
            } else {
                val insertAt = findBlockEnd(lines, mitmIndex, parentIndent = 0)
                lines.addAll(insertAt, block)
            }
        }

        // Insert in reverse order when missing so final order is enable, decrypt-tls, ca-fingerprint.
        upsertScalar("ca-fingerprint", cleanFp.takeIf { it.isNotEmpty() }?.let(::quoteYaml))
        upsertScalar("decrypt-tls", decryptTls.toString())
        upsertScalar("enable", enable.toString())
        upsertHostnames()

        return lines.joinToString("\n") + "\n"
    }

    private fun appendHostnameBlock(target: MutableList<String>, indent: Int, hostnames: List<String>) {
        val pad = " ".repeat(indent)
        if (hostnames.isEmpty()) {
            target.add("${pad}hostname: []")
        } else {
            target.add("${pad}hostname:")
            val itemPad = " ".repeat(indent + 2)
            hostnames.forEach { host ->
                target.add("$itemPad- ${quoteYaml(host)}")
            }
        }
    }

    private fun formatScalarIfNeeded(text: String): String {
        val needsQuote = text.startsWith("*") || text.startsWith("-") || text.startsWith("!") ||
            text.contains(": ") || text.contains("#")
        return if (needsQuote) quoteYaml(text) else text
    }

    private fun quoteYaml(text: String): String {
        val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }

    private fun unquoteScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length >= 2) {
            if ((trimmed.startsWith("\"") && trimmed.endsWith("\"")) ||
                (trimmed.startsWith("'") && trimmed.endsWith("'"))
            ) {
                return trimmed.substring(1, trimmed.length - 1)
            }
        }
        return trimmed
    }

    private fun normalizeLines(yaml: String): MutableList<String> {
        val normalized = yaml.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n").toMutableList()
        if (normalized.endsWith("\n") && lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }
        return lines
    }

    private fun findTopLevelKey(lines: List<String>, key: String): Int =
        lines.indexOfFirst { line ->
            !line.startsWith(" ") && !line.startsWith("\t") && isYamlKey(line, key)
        }

    private fun isBlankOrComment(line: String): Boolean {
        val trimmed = line.trim()
        return trimmed.isEmpty() || trimmed.startsWith("#")
    }

    private fun leadingSpaces(line: String): Int {
        var count = 0
        for (ch in line) {
            if (ch == ' ') count++ else break
        }
        return count
    }

    private fun isYamlKey(trimmedLine: String, key: String): Boolean {
        if (!trimmedLine.startsWith("$key:")) return false
        val rest = trimmedLine.substring(key.length + 1)
        return rest.isEmpty() || rest.first().isWhitespace() || rest.first() == '#'
    }

    private fun valueAfterColon(line: String): String {
        val colon = line.indexOf(':')
        if (colon < 0) return ""
        val raw = line.substring(colon + 1)
        val comment = raw.indexOf('#')
        val clean = if (comment >= 0) raw.substring(0, comment) else raw
        return clean.trim()
    }

    private fun findBlockEnd(lines: List<String>, headerIndex: Int, parentIndent: Int): Int {
        var idx = headerIndex + 1
        var lastContent = idx
        while (idx < lines.size) {
            val line = lines[idx]
            if (isBlankOrComment(line)) {
                idx++
                continue
            }
            val indent = leadingSpaces(line)
            if (indent <= parentIndent) {
                break
            }
            idx++
            lastContent = idx
        }
        return lastContent
    }
}
