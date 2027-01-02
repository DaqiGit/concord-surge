package io.concordsurge.core.config

import io.concordsurge.core.config.YamlBlocks.findBlockEnd
import io.concordsurge.core.config.YamlBlocks.isBlankOrComment
import io.concordsurge.core.config.YamlBlocks.leadingSpaces
import io.concordsurge.core.config.YamlBlocks.valueAfterColon
import io.concordsurge.core.config.YamlBlocks.isKey as isYamlKey
import io.concordsurge.shared.model.MemoryBudget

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

    private const val MIB = 1024L * 1024L

    /**
     * File-backed pages (`libconcord.so` ~41.5 MiB, ART, fonts) keep getting touched after
     * start-up. They are clean and reclaimable, but Concord's watchdog compares the limit with
     * the whole RSS, so leave enough headroom to avoid false high-pressure triggers on cold start.
     */
    internal const val CODE_PAGES_HEADROOM_BYTES = 64L * MIB

    /** Extra headroom for GeoIP/ASN/Geosite databases and rule sets loaded after `core.init`. */
    internal const val GEO_AND_RULES_HEADROOM_BYTES = 48L * MIB

    /** Extra headroom for lazy-loaded `libconcord_tsnet.so` (Go runtime) when Tailscale is enabled. */
    internal const val TSNET_HEADROOM_BYTES = 64L * MIB

    fun limitsFor(budget: MemoryBudget): DefaultMitmLimits = when (budget) {
        MemoryBudget.MINIMAL -> DefaultMitmLimits(
            captureEntries = 200,
            captureBytes = 4L * MIB,
            maxBodySize = 1L * MIB,
            bodyBuffer = 4L * MIB,
            certificateCache = 128,
            scriptConcurrency = 1,
            scriptMemory = 16L * MIB,
        )

        MemoryBudget.BALANCED -> DefaultMitmLimits()
        MemoryBudget.CAPTURE -> DefaultMitmLimits(
            captureEntries = 1500,
            captureBytes = 32L * MIB,
            maxBodySize = 8L * MIB,
            bodyBuffer = 32L * MIB,
            certificateCache = 512,
            scriptConcurrency = 4,
            scriptMemory = 64L * MIB,
        )
    }

    /**
     * `Options.memoryLimit` for [budget].
     *
     * Concord's watchdog measures `/proc/self/statm` RSS, and an Android process already has well
     * over 64 MiB of it from the shared ART/zygote pages before it does any work. Passing the budget
     * on its own would trip the watchdog as soon as the engine starts: it closes every connection
     * and holds MITM in relay mode for good. The budget is therefore what the core may *add* to
     * [baselineRssBytes], the RSS measured once when the core came up.
     */
    fun watchdogLimitBytes(budget: MemoryBudget, baselineRssBytes: Long): Long =
        baselineRssBytes.coerceAtLeast(0L) + CODE_PAGES_HEADROOM_BYTES + budget.megabytes * MIB

    /**
     * Hard enforcement limit for Concord's native memory watchdog (`memoryReportOnly = false`).
     * Reserves realistic headroom for Geo databases, rule sets, and (when enabled) the lazy-loaded
     * Tailscale Go runtime so normal operation never triggers false connection closures while
     * runaway memory growth is reliably bounded.
     */
    fun enforcedWatchdogLimitBytes(
        budget: MemoryBudget,
        baselineRssBytes: Long,
        tailscaleEnabled: Boolean = false,
    ): Long = watchdogLimitBytes(budget, baselineRssBytes) +
        GEO_AND_RULES_HEADROOM_BYTES +
        if (tailscaleEnabled) TSNET_HEADROOM_BYTES else 0L

    fun watchdogMarginBytes(budget: MemoryBudget): Long = when (budget) {
        MemoryBudget.MINIMAL -> 8L * MIB
        MemoryBudget.BALANCED -> 12L * MIB
        MemoryBudget.CAPTURE -> 16L * MIB
    }

    /**
     * Ensures conservative `mitm.limits` defaults exist in [yaml] without overwriting
     * any limit keys explicitly specified by the user. Values equal to the ones older starter
     * templates spelled out count as unset, so those profiles follow the chosen budget too.
     */
    fun applyConservativeMitmLimits(
        yaml: String,
        defaults: DefaultMitmLimits = DefaultMitmLimits(),
    ): String {
        val lines = YamlBlocks.normalizeLines(YamlSections.expandFlowMapping(yaml, "mitm"))
        val mitmHeaderIndex = YamlBlocks.findTopLevelKey(lines, "mitm")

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
        // Normalize `mitm: null` or `mitm: ~` to mapping header before inserting children.
        if (mitmValue == "null" || mitmValue == "~") {
            lines[mitmHeaderIndex] = "mitm:"
        }

        var childIndent = 0
        var limitsHeaderIndex = -1
        for (i in (mitmHeaderIndex + 1) until mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            if (indent > 0) {
                if (childIndent == 0) childIndent = indent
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
            // The user wrote the whole limits mapping inline; take it as deliberate.
            return YamlBlocks.join(lines)
        }
        val limitsIndent = leadingSpaces(limitsLine)
        if (limitsValue == "null" || limitsValue == "~") {
            lines[limitsHeaderIndex] = " ".repeat(limitsIndent) + "limits:"
        }

        val limitsEnd = findBlockEnd(lines, limitsHeaderIndex, parentIndent = limitsIndent)
        var leafIndent = limitsIndent + 2
        val existingKeys = mutableSetOf<String>()
        val templateValues = DefaultMitmLimits().asOrderedEntries().toMap()
        val wanted = defaults.asOrderedEntries().toMap()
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
                    val key = trimmed.substring(0, colon).trim()
                    existingKeys.add(key)
                    if (key in wanted && valueAfterColon(line) == templateValues[key]) {
                        lines[i] = " ".repeat(indent) + "$key: ${wanted[key]}"
                    }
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
}
