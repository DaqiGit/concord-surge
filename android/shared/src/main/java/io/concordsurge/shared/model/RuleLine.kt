package io.concordsurge.shared.model

/**
 * One rule taken apart the way Concord does it (`crates/config/src/rule.rs`), while keeping the
 * original text, so that changing one field leaves the others exactly as they were written.
 */
class RuleLine private constructor(
    val text: String,
    val type: String,
    val payload: String,
    val target: String,
    /** What follows the target, such as `no-resolve` or `src`. */
    val params: List<String>,
    private val targetRange: IntRange?,
) {
    /** Nested expressions: splitting them at commas would break them, so they are edited as text. */
    val textOnly: Boolean
        get() = type in COMPOSITE || targetRange == null ||
            (',' in payload && type !in TARGET_LAST) || payload.startsWith('"')

    fun withTarget(newTarget: String): String =
        if (targetRange == null) text else text.replaceRange(targetRange, newTarget)

    companion object {
        /** Offered by the editor. Any other type of an existing rule is kept as it is. */
        val COMMON_TYPES = listOf(
            "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-REGEX", "DOMAIN-WILDCARD", "GEOSITE",
            "GEOIP", "IP-CIDR", "IP-CIDR6", "IP-ASN", "SRC-IP-CIDR", "DST-PORT", "SRC-PORT", "NETWORK",
            "PROCESS-NAME", "PROCESS-PATH", "RULE-SET", "AND", "OR", "NOT", "SUB-RULE", "MATCH",
        )
        private val COMPOSITE = setOf("AND", "OR", "NOT", "SUB-RULE")

        /** Their payload may hold commas; the target is whatever follows the last one. */
        private val TARGET_LAST = COMPOSITE + setOf("DOMAIN-REGEX", "PROCESS-NAME-REGEX", "PROCESS-PATH-REGEX")
        private val QUOTED_PAYLOAD = setOf("URL-REGEX", "USER-AGENT")
        private val RESOLVING = setOf("IP-CIDR", "IP-CIDR6", "IP-SUFFIX", "IP-ASN", "GEOIP", "RULE-SET")

        fun isComposite(type: String): Boolean = type.uppercase() in COMPOSITE

        /** Types whose match needs an address, so `no-resolve` means something. */
        fun takesNoResolve(type: String): Boolean = type.uppercase() in RESOLVING

        /** Regular expressions end at the last comma, so nothing may follow their target. */
        fun takesParams(type: String): Boolean = type.uppercase() !in TARGET_LAST

        /** An example to start a composite rule from. */
        fun template(type: String, target: String): String = when (type.uppercase()) {
            "NOT" -> "NOT,((DOMAIN,example.com)),$target"
            "SUB-RULE" -> "SUB-RULE,(NETWORK,tcp),sub-rule-name"
            else -> "${type.uppercase()},((DOMAIN,example.com),(NETWORK,udp)),$target"
        }

        fun parse(raw: String): RuleLine {
            val text = raw.trim()
            val fields = fieldRanges(text)
            val type = text.substring(fields.first()).uppercase()
            val targetIndex = when (type) {
                "MATCH", "FINAL" -> 1
                in TARGET_LAST -> fields.lastIndex
                in QUOTED_PAYLOAD -> quotedPayloadEnd(text, fields) + 1
                else -> 2
            }
            val first = if (type == "MATCH" || type == "FINAL") 1 else 2
            val target = fields.getOrNull(targetIndex)?.takeIf { targetIndex >= first && !it.isEmpty() }
            val payload = when {
                targetIndex <= 1 || fields.size < 2 -> ""
                target == null && type !in TARGET_LAST -> text.substring(fields[1])
                else -> text.substring(fields[1].first, fields[minOf(targetIndex, fields.size) - 1].last + 1)
            }
            return RuleLine(
                text = text,
                type = type,
                payload = payload,
                target = target?.let(text::substring).orEmpty(),
                params = fields.drop(targetIndex + 1).map(text::substring).filter(String::isNotEmpty),
                targetRange = target,
            )
        }

        fun format(type: String, payload: String, target: String, params: List<String>): String {
            val head = type.trim().uppercase()
            val body = if (head == "MATCH" || head == "FINAL") listOf(head) else listOf(head, payload.trim())
            return (body + target.trim() + params.map(String::trim).filter(String::isNotEmpty)).joinToString(",")
        }

        /** Trimmed ranges between the commas. */
        private fun fieldRanges(text: String): List<IntRange> {
            val out = mutableListOf<IntRange>()
            var start = 0
            for (i in 0..text.length) {
                if (i < text.length && text[i] != ',') continue
                var from = start
                var to = i
                while (from < to && text[from].isWhitespace()) from++
                while (to > from && text[to - 1].isWhitespace()) to--
                out += from until to
                start = i + 1
            }
            return out
        }

        /** Index of the field that closes a double-quoted payload, which may hold commas. */
        private fun quotedPayloadEnd(text: String, fields: List<IntRange>): Int {
            val first = fields.getOrNull(1) ?: return 1
            if (first.isEmpty() || text[first.first] != '"') return 1
            for (i in 1..fields.lastIndex) {
                val closes = !fields[i].isEmpty() && text[fields[i].last] == '"'
                if (closes && fields[i].last > first.first) return i
            }
            return 1
        }
    }
}
