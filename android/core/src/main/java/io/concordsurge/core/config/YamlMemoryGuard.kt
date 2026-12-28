package io.concordsurge.core.config

/**
 * Injects conservative MITM memory limits into Clash YAML profiles so the `:core`
 * process stays within the 25–50 MB PSS budget on Android unless the user explicitly
 * overrides specific fields.
 */
object YamlMemoryGuard {
    data class DefaultMitmLimits(
        val captureEntries: Int = 500,
        val captureBytes: Long = 8_388_608L,
        val maxBodySize: Long = 2_097_152L,
        val bodyBuffer: Long = 8_388_608L,
        val certificateCache: Int = 256,
        val scriptConcurrency: Int = 2,
        val scriptMemory: Long = 25_165_824L,
    ) {
        fun asOrderedEntries(): List<Pair<String, String>> = listOf(
            "capture-entries" to captureEntries.toString(),
            "capture-bytes" to captureBytes.toString(),
            "max-body-size" to maxBodySize.toString(),
            "body-buffer" to bodyBuffer.toString(),
            "certificate-cache" to certificateCache.toString(),
            "script-concurrency" to scriptConcurrency.toString(),
            "script-memory" to scriptMemory.toString(),
        )
    }

    const val DEFAULT_MEMORY_LIMIT_BYTES: Long = 67_108_864L // 64 MiB
    const val DEFAULT_MEMORY_SAFETY_MARGIN_BYTES: Long = 12_582_912L // 12 MiB

    fun defaultProfileYaml(): String =
        """
        mixed-port: 7890
        allow-lan: false
        mode: rule
        log-level: info
        ipv6: true
        find-process-mode: always
        dns:
          enable: true
          enhanced-mode: fake-ip
          fake-ip-range: 198.18.0.1/16
          nameserver:
            - 223.5.5.5
            - 119.29.29.29
          fallback:
            - https://1.1.1.1/dns-query
            - https://8.8.8.8/dns-query
        mitm:
          enable: false
          decrypt-tls: false
          limits:
            capture-entries: 500
            capture-bytes: 8388608
            max-body-size: 2097152
            body-buffer: 8388608
            certificate-cache: 256
            script-concurrency: 2
            script-memory: 25165824
        proxies: []
        proxy-groups:
          - name: PROXY
            type: select
            proxies:
              - DIRECT
        rules:
          - MATCH,PROXY
        """.trimIndent() + "\n"

    /**
     * Ensures conservative `mitm.limits` defaults exist in [yaml] without overwriting
     * any limit keys explicitly specified by the user.
     */
    fun applyConservativeMitmLimits(
        yaml: String,
        defaults: DefaultMitmLimits = DefaultMitmLimits(),
    ): String {
        val normalized = yaml.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n").toMutableList()
        val trailingNewline = normalized.endsWith("\n")
        if (trailingNewline && lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }

        val mitmHeaderIndex = lines.indexOfFirst { line ->
            !line.startsWith(" ") && !line.startsWith("\t") && isYamlKey(line, "mitm")
        }

        if (mitmHeaderIndex == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) {
                lines.add("")
            }
            lines.add("mitm:")
            lines.add("  limits:")
            for ((key, value) in defaults.asOrderedEntries()) {
                lines.add("    $key: $value")
            }
            return lines.joinToString("\n") + "\n"
        }

        val mitmEnd = findBlockEnd(lines, mitmHeaderIndex, parentIndent = 0)
        val mitmLine = lines[mitmHeaderIndex]
        val mitmValue = valueAfterColon(mitmLine)
        if (mitmValue.startsWith("{")) {
            // Inline flow mapping; avoid corrupting inline syntax.
            return normalized
        }
        // Normalize `mitm: null` or `mitm: ~` to mapping header before inserting children.
        if (mitmValue == "null" || mitmValue == "~") {
            lines[mitmHeaderIndex] = "mitm:"
        }

        var childIndent = 2
        var limitsHeaderIndex = -1
        for (i in (mitmHeaderIndex + 1) until mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            if (indent > 0) {
                childIndent = minOf(childIndent, indent)
                if (indent == childIndent && isYamlKey(line.trimStart(), "limits")) {
                    limitsHeaderIndex = i
                    break
                }
            }
        }
        if (childIndent <= 0) childIndent = 2

        if (limitsHeaderIndex == -1) {
            val indentStr = " ".repeat(childIndent)
            val leafIndentStr = " ".repeat(childIndent + 2)
            val insertBlock = buildList {
                add("${indentStr}limits:")
                for ((key, value) in defaults.asOrderedEntries()) {
                    add("$leafIndentStr$key: $value")
                }
            }
            lines.addAll(mitmEnd, insertBlock)
            return lines.joinToString("\n") + "\n"
        }

        val limitsLine = lines[limitsHeaderIndex]
        val limitsValue = valueAfterColon(limitsLine)
        if (limitsValue.startsWith("{")) {
            return normalized
        }
        val limitsIndent = leadingSpaces(limitsLine)
        if (limitsValue == "null" || limitsValue == "~") {
            lines[limitsHeaderIndex] = " ".repeat(limitsIndent) + "limits:"
        }

        val limitsEnd = findBlockEnd(lines, limitsHeaderIndex, parentIndent = limitsIndent)
        var leafIndent = limitsIndent + 2
        val existingKeys = mutableSetOf<String>()
        for (i in (limitsHeaderIndex + 1) until limitsEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            if (indent > limitsIndent) {
                if (existingKeys.isEmpty()) {
                    leafIndent = indent
                }
                val trimmed = line.trimStart()
                val colon = trimmed.indexOf(':')
                if (colon > 0) {
                    existingKeys.add(trimmed.substring(0, colon).trim())
                }
            }
        }

        val missing = defaults.asOrderedEntries().filterNot { (key, _) -> key in existingKeys }
        if (missing.isNotEmpty()) {
            val pad = " ".repeat(leafIndent)
            lines.addAll(limitsEnd, missing.map { (k, v) -> "$pad$k: $v" })
        }

        return lines.joinToString("\n") + "\n"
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
