package io.concordsurge.core.controller

/** Edits to the list Concord keeps in memory ahead of the profile's rules, the newest rule first. */
internal object TemporaryRules {
    private val commaPayloads = setOf(
        "AND", "OR", "NOT", "SUB-RULE", "DOMAIN-REGEX", "PROCESS-NAME-REGEX", "PROCESS-PATH-REGEX",
    )

    private class Line(val head: List<String>, val policy: String?, val options: List<String>) {
        val rule get() = head.joinToString(",")

        fun withPolicy(value: String) = (head + value + options).joinToString(",")
    }

    fun normalize(rule: String): String = rule.split(',').joinToString(",", transform = String::trim).also {
        if (it.isEmpty() || it.any { char -> char == '\n' || char == '\r' }) {
            throw invalidArgument("A rule is one non-empty line")
        }
    }

    private fun parse(rule: String): Line {
        val fields = normalize(rule).split(',')
        val type = fields.first().uppercase()
        val policyAt = when {
            type == "MATCH" -> 1
            type in commaPayloads -> fields.lastIndex.takeIf { it >= 2 } ?: fields.size
            else -> 2
        }
        return Line(fields.take(policyAt), fields.getOrNull(policyAt), fields.drop(policyAt + 1))
    }

    fun add(current: List<String>, rules: List<String>, policy: String?): List<String> {
        if (rules.isEmpty()) throw invalidArgument("rule is required")
        val added = rules.map { rule ->
            val line = parse(rule)
            when {
                line.policy != null -> normalize(rule)
                policy != null -> line.withPolicy(policy.trim())
                else -> throw invalidArgument("The rule names no policy: $rule")
            }
        }.distinct()
        return added.filterNot(current::contains) + current
    }

    fun remove(current: List<String>, rules: List<String>): List<String> {
        if (rules.isEmpty()) throw invalidArgument("rule is required")
        return rules.fold(current) { list, rule -> list - matching(list, rule).toSet() }
    }

    fun setPolicy(current: List<String>, rule: String, policy: String): List<String> {
        val matched = matching(current, rule).toSet()
        return current.map { if (it in matched) parse(it).withPolicy(policy.trim()) else it }.distinct()
    }

    /** The exact line, or every line with the same type and payload when none is. */
    private fun matching(current: List<String>, rule: String): List<String> {
        val wanted = normalize(rule)
        if (wanted in current) return listOf(wanted)
        val heads = setOf(parse(wanted).rule, wanted)
        return current.filter { parse(it).rule in heads }.ifEmpty {
            throw ControllerException(404, "rule_not_found", "No temporary rule matches: $rule")
        }
    }
}
