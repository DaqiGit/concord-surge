package io.concordsurge.core.config

import io.concordsurge.core.config.YamlBlocks.findBlockEnd
import io.concordsurge.core.config.YamlBlocks.findTopLevelKey
import io.concordsurge.core.config.YamlBlocks.isBlankOrComment
import io.concordsurge.core.config.YamlBlocks.leadingSpaces
import io.concordsurge.core.config.YamlBlocks.normalizeLines
import io.concordsurge.core.config.YamlBlocks.valueAfterColon
import io.concordsurge.core.config.YamlBlocks.isKey as isYamlKey
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.MitmConfigState

/**
 * Surgical line-based YAML editors that preserve comments, key ordering, and unknown
 * node/rule fields when mutating `rules:` or `mitm:` in Clash YAML profiles.
 */
object YamlConfigEditor {

    /** Sets the top-level `mixed-port`. */
    fun setMixedPort(yaml: String, port: Int): String {
        require(port in 1..65535) { "端口必须在 1 到 65535 之间" }
        val updated = YamlBlocks.replaceTopLevel(yaml, "mixed-port", listOf("mixed-port: $port"))
        return YamlEditGuard.verify(yaml, updated, setOf("mixed-port"))
    }

    /** Sets `dns.enhanced-mode`, adding a working `dns` section when the profile has none. */
    fun setDnsMode(yaml: String, mode: DnsMode): String = editSection(yaml, "dns") {
        YamlSections.setScalar(
        yaml = yaml,
        section = "dns",
        key = "enhanced-mode",
        value = mode.wireValue,
        whenAbsent = listOf(
            "dns:",
            "  enable: true",
            "  enhanced-mode: ${mode.wireValue}",
            "  fake-ip-range: 198.18.0.1/16",
            "  nameserver:",
            "    - 223.5.5.5",
            "    - 119.29.29.29",
        ),
        )
    }

    /** Refuses an unreadable profile, and an edit that would touch more than [section]. */
    private fun editSection(yaml: String, section: String, edit: () -> String): String {
        LosslessYamlNodeEditor.parseRootMapStrict(yaml)
        return YamlEditGuard.verify(yaml, edit(), setOf(section))
    }

    /**
     * Prepends [ruleLine] (e.g. `DOMAIN,example.com,DIRECT`) to the top of the top-level
     * `rules:` list. Deduplicates if the exact rule is already first.
     */
    fun prependRuleToYaml(yaml: String, ruleLine: String): String {
        val cleanRule = ruleLine.trim().removePrefix("-").trim()
        require(cleanRule.isNotEmpty()) { "Rule line must not be blank" }
        val before = YamlRuleEditor.listRules(yaml)
        val updated = YamlEditGuard.verify(yaml, insertFirstRule(yaml, cleanRule), setOf("rules"))
        val after = YamlRuleEditor.listRules(updated)
        check(after == before || after == listOf(cleanRule) + before) { "规则写入后与预期不一致，已取消保存" }
        return updated
    }

    private fun insertFirstRule(yaml: String, cleanRule: String): String {
        val lines = normalizeLines(yaml)
        val rulesHeaderIndex = findTopLevelKey(lines, "rules")
        val formattedItem = "- ${YamlRuleEditor.formatRuleScalar(cleanRule)}"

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
        if (inlineValue.startsWith("[")) {
            // Rules contain commas themselves, so a flow list can only be split by a real parser.
            val existing = YamlRuleEditor.listRules(yaml)
            if (existing.firstOrNull().equals(cleanRule, ignoreCase = true)) return yaml
            return YamlRuleEditor.addRule(yaml, cleanRule, atTop = true)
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
            val existingFirst = unquoteScalar(YamlBlocks.stripComment(lines[firstItemIndex].trimStart().removePrefix("-")))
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
        if (valueAfterColon(lines[mitmIndex]).startsWith("{")) {
            return readMitmConfigFromYaml(YamlSections.expandFlowMapping(yaml, "mitm"))
        }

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
                                val value = unquoteScalar(YamlBlocks.stripComment(itemTrimmed.removePrefix("-")))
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
    ): String = editSection(yaml, "mitm") { writeMitmConfig(yaml, enable, decryptTls, caFingerprint, hostnames) }

    private fun writeMitmConfig(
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
        if (headerValue.startsWith("{")) {
            return writeMitmConfig(
                yaml = YamlSections.expandFlowMapping(yaml, "mitm"),
                enable = enable,
                decryptTls = decryptTls,
                caFingerprint = caFingerprint,
                hostnames = hostnames,
            )
        }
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
}
