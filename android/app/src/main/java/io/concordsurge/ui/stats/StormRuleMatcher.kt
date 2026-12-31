package io.concordsurge.ui.stats

import io.concordsurge.shared.model.DnsStormTarget
import io.concordsurge.shared.model.HitTargetItem
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.RuleLine
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.StormAlert
import io.concordsurge.shared.model.StormMatcherRules
import io.concordsurge.ui.rules.isIpLiteral

/**
 * Evaluates whether storm alerts / storm list items are already handled by active explicit rules
 * in the current profile (permanent YAML rules or live temporary rules) or per-app bypass settings.
 *
 * Matching is intentionally scoped to explicit per-target rules (`DOMAIN`, `DOMAIN-SUFFIX`,
 * `PROCESS-NAME`, `IP-CIDR`, `IP-CIDR6`) and `PerAppConfig` bypasses so broad pre-existing rules
 * (`RULE-SET`, `GEOSITE`, `MATCH`, etc.) or plain `REJECT` rules never suppress REJECT storms.
 */
internal class StormRuleMatcher private constructor(
    private val explicitRules: List<ExplicitRule>,
    private val perApp: PerAppConfig,
) {
    private data class ExplicitRule(
        val type: String,
        val payloadLower: String,
        val targetUpper: String,
    )

    fun isHostHandledForRejectStorm(host: String): Boolean =
        matchesHost(host = host, requireRemediationTarget = true)

    fun isDnsDomainHandled(domain: String): Boolean =
        matchesHost(host = domain, requireRemediationTarget = false)

    fun isAppHandledForRejectStorm(appKey: String): Boolean {
        val clean = appKey.trim()
        if (clean.isEmpty() || clean.startsWith("uid:", ignoreCase = true)) return false
        if (isAppBypassed(clean)) return true
        val lower = clean.lowercase()
        return explicitRules.any { rule ->
            rule.type == "PROCESS-NAME" &&
                rule.payloadLower == lower &&
                isRemediationTarget(rule.targetUpper)
        }
    }

    fun isRejectStormHandled(alert: StormAlert): Boolean {
        val hostHandled = !alert.topHost.isNullOrBlank() && isHostHandledForRejectStorm(alert.topHost!!)
        val appHandled = !alert.topApp.isNullOrBlank() && isAppHandledForRejectStorm(alert.topApp!!)
        return hostHandled || appHandled
    }

    fun visibleRejectStorms(stats: PolicyStatsSnapshot): List<StormAlert> =
        stats.storms.filterNot(::isRejectStormHandled)

    fun hasVisibleActiveRejectStorm(stats: PolicyStatsSnapshot): Boolean =
        visibleRejectStorms(stats).any { it.severity == "high" || it.severity == "medium" }

    fun visibleHotRejectTargets(stats: PolicyStatsSnapshot): List<HitTargetItem> =
        stats.hotRejectTargets.filterNot { isHostHandledForRejectStorm(it.key) }

    fun visibleHotRejectApps(stats: PolicyStatsSnapshot): List<HitTargetItem> =
        stats.hotRejectApps.filterNot { isAppHandledForRejectStorm(it.key) }

    fun visibleHotDnsDomains(stats: PolicyStatsSnapshot): List<DnsStormTarget> =
        stats.hotDnsDomains.filterNot { isDnsDomainHandled(it.domain) }

    fun hasVisibleDnsStorm(stats: PolicyStatsSnapshot): Boolean {
        if (!stats.hasDnsStorm) return false
        val visibleDomains = visibleHotDnsDomains(stats)
        if (visibleDomains.any { it.recentMinuteHits >= 20 }) return true
        val topDomain = stats.hotDnsDomains.firstOrNull() ?: return stats.dnsRecentMinute >= 60
        return if (isDnsDomainHandled(topDomain.domain)) {
            false
        } else {
            stats.dnsRecentMinute >= 60
        }
    }

    private fun isAppBypassed(packageName: String): Boolean = when (perApp.mode) {
        PerAppMode.ALL -> false
        PerAppMode.BYPASS_SELECTED -> perApp.packages.any { it.equals(packageName, ignoreCase = true) }
        PerAppMode.ONLY_SELECTED -> perApp.packages.none { it.equals(packageName, ignoreCase = true) }
    }

    private fun matchesHost(host: String, requireRemediationTarget: Boolean): Boolean {
        val clean = host.trim().trimEnd('.').removePrefix("[").removeSuffix("]").lowercase()
        if (clean.isEmpty() || clean == "unknown") return false
        val isIp = isIpLiteral(clean)
        return explicitRules.any { rule ->
            if (requireRemediationTarget && !isRemediationTarget(rule.targetUpper)) return@any false
            when (rule.type) {
                "DOMAIN" -> !isIp && rule.payloadLower == clean
                "DOMAIN-SUFFIX" -> !isIp && matchesDomainSuffix(clean, rule.payloadLower)
                "IP-CIDR", "IP-CIDR6" -> isIp && matchesExactIpCidr(clean, rule.payloadLower)
                else -> false
            }
        }
    }

    private fun matchesDomainSuffix(host: String, rawSuffix: String): Boolean {
        val suffix = rawSuffix.removePrefix(".").trimEnd('.')
        if (suffix.isEmpty()) return false
        return host == suffix || host.endsWith(".$suffix")
    }

    private fun matchesExactIpCidr(ip: String, cidr: String): Boolean {
        val slash = cidr.indexOf('/')
        val addr = (if (slash >= 0) cidr.substring(0, slash) else cidr)
            .trim()
            .removePrefix("[")
            .removeSuffix("]")
        val prefix = if (slash >= 0) cidr.substring(slash + 1).trim().toIntOrNull() else null
        val isHostPrefix = prefix == null || (ip.contains(':') && prefix == 128) || (!ip.contains(':') && prefix == 32)
        return isHostPrefix && addr == ip
    }

    private fun isRemediationTarget(targetUpper: String): Boolean =
        targetUpper.isNotEmpty() && targetUpper != "REJECT"

    companion object {
        private val SUPPORTED_TYPES = setOf("DOMAIN", "DOMAIN-SUFFIX", "PROCESS-NAME", "IP-CIDR", "IP-CIDR6")

        fun from(rulesOverview: RulesOverview, perApp: PerAppConfig): StormRuleMatcher =
            fromRuleLines(rulesOverview.yamlRules, rulesOverview.temporaryRules, perApp)

        fun from(stormRules: StormMatcherRules, perApp: PerAppConfig): StormRuleMatcher =
            fromRuleLines(stormRules.explicitYamlRules, stormRules.temporaryRules, perApp)

        fun toStormMatcherRules(rulesOverview: RulesOverview): StormMatcherRules = StormMatcherRules(
            explicitYamlRules = rulesOverview.yamlRules.filter { raw ->
                val trimmed = raw.trim()
                val comma = trimmed.indexOf(',')
                comma > 0 && trimmed.substring(0, comma).trim().uppercase() in SUPPORTED_TYPES
            },
            temporaryRules = rulesOverview.temporaryRules,
        )

        private fun fromRuleLines(
            yamlRules: List<String>,
            temporaryRules: List<String>,
            perApp: PerAppConfig,
        ): StormRuleMatcher {
            val combined = ArrayList<String>(yamlRules.size + temporaryRules.size)
            combined.addAll(yamlRules)
            combined.addAll(temporaryRules)
            val parsed = combined.mapNotNull { raw ->
                val line = RuleLine.parse(raw)
                if (line.type !in SUPPORTED_TYPES) return@mapNotNull null
                val payload = line.payload.trim().trimEnd('.').lowercase()
                val target = line.target.trim().uppercase()
                if (payload.isEmpty() || target.isEmpty()) return@mapNotNull null
                ExplicitRule(type = line.type, payloadLower = payload, targetUpper = target)
            }
            return StormRuleMatcher(explicitRules = parsed, perApp = perApp)
        }
    }
}
