package io.concordsurge.ui

import io.concordsurge.shared.model.SubscriptionUsage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formatters {
    private val timeFmt = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    private val dateTimeFmt = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    }

    fun formatDateTime(epochMs: Long): String =
        if (epochMs <= 0L) "--" else dateTimeFmt.get()?.format(Date(epochMs)) ?: "--"

    /** `已用 1.2 GB / 100 GB，2027-01-01 到期`, leaving out what the provider did not say. */
    fun formatUsage(usage: SubscriptionUsage): String? {
        val used = if (usage.upload == null && usage.download == null) null else formatBytes(usage.used)
        val total = usage.total?.takeIf { it > 0 }?.let(::formatBytes)
        val traffic = when {
            used != null && total != null -> "已用 $used / $total"
            used != null -> "已用 $used"
            total != null -> "共 $total"
            else -> null
        }
        val expiry = usage.expireAtSec?.let { "${formatDateTime(it * 1000).substringBefore(' ')} 到期" }
        return listOfNotNull(traffic, expiry).joinToString("，").ifEmpty { null }
    }

    fun formatRate(bps: Long): String {
        if (bps < 1024L) return "$bps B/s"
        val kb = bps / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB/s", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.2f MB/s", mb)
    }

    /** [formatRate] split into its number and unit, for a large value with a small unit beside it. */
    fun formatRateParts(bps: Long): Pair<String, String> = splitValueUnit(formatRate(bps))

    /**
     * The rate of the home hero in at most four digits, so that the large figure keeps its width:
     * `9.42 MB/s`, `94.2 MB/s`, `942 KB/s`.
     */
    fun formatHeroRateParts(bps: Long): Pair<String, String> {
        val safe = bps.coerceAtLeast(0L)
        if (safe < 1000L) return safe.toString() to "B/s"
        var value = safe / 1024.0
        var unit = "KB/s"
        // Moves on before a value would be rounded to 1000.
        if (value >= 999.5) {
            value /= 1024.0
            unit = "MB/s"
        }
        if (value >= 999.5) {
            value /= 1024.0
            unit = "GB/s"
        }
        val digits = when {
            value >= 99.95 -> 0
            value >= 9.995 -> 1
            else -> 2
        }
        return String.format(Locale.US, "%.${digits}f", value) to unit
    }

    /** [formatBytes] split into its number and unit. */
    fun formatBytesParts(bytes: Long): Pair<String, String> = splitValueUnit(formatBytes(bytes))

    /**
     * `"1.2 KB/s"` -> `"1.2" to "KB/s"`: splits at the last space. Text without a space is all value
     * with an empty unit.
     */
    fun splitValueUnit(text: String): Pair<String, String> {
        val trimmed = text.trim()
        val idx = trimmed.lastIndexOf(' ')
        if (idx <= 0 || idx == trimmed.lastIndex) return trimmed to ""
        return trimmed.substring(0, idx).trimEnd() to trimmed.substring(idx + 1)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatKbAsMb(kb: Int): String =
        String.format(Locale.US, "%.1f MB", kb / 1024.0)

    fun formatBytesAsMb(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

    fun formatClock(epochMs: Long): String {
        if (epochMs <= 0L) return "--:--:--"
        return timeFmt.get()?.format(Date(epochMs)) ?: "--:--:--"
    }

    fun formatDurationMs(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        return when {
            safe < 1_000L -> "${safe} ms"
            safe < 60_000L -> String.format(Locale.US, "%.1f s", safe / 1000.0)
            else -> {
                val mins = safe / 60_000L
                val secs = (safe % 60_000L) / 1000L
                "${mins}m ${secs}s"
            }
        }
    }

    /** For times measured in whole milliseconds, where 0 only means "less than one". */
    fun formatElapsedMs(ms: Long): String = if (ms <= 0L) "<1 ms" else formatDurationMs(ms)

    /**
     * Release notes as plain text: GitHub sends Markdown, and the notes card shows no markup. Drops
     * heading marks, bold and code quotes, turns list dashes into bullets and closes up blank runs.
     */
    fun plainReleaseNotes(markdown: String): String =
        markdown.replace("\r\n", "\n")
            .lineSequence()
            .map { line ->
                line.trimEnd()
                    .replace(Regex("^#{1,6}\\s+"), "")
                    .replace(Regex("^(\\s*)[-*]\\s+"), "$1• ")
                    .replace("**", "")
                    .replace("`", "")
            }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

    fun rcodeLabel(rcode: Int): String =
        when (rcode) {
            0 -> "NOERROR"
            1 -> "FORMERR"
            2 -> "SERVFAIL"
            3 -> "NXDOMAIN"
            4 -> "NOTIMPL"
            5 -> "REFUSED"
            else -> "RCODE$rcode"
        }

    fun rtypeLabel(rtype: Int): String =
        when (rtype) {
            1 -> "A"
            2 -> "NS"
            5 -> "CNAME"
            6 -> "SOA"
            12 -> "PTR"
            15 -> "MX"
            16 -> "TXT"
            28 -> "AAAA"
            33 -> "SRV"
            64 -> "SVCB"
            65 -> "HTTPS"
            else -> "TYPE$rtype"
        }
}
