package io.concordsurge.core.config

import io.concordsurge.shared.model.RuleLine
import io.concordsurge.shared.model.RulePlacement
import io.concordsurge.shared.model.ShelvedSubscriptionRule

data class SubscriptionMergeResult(
    val mergedYaml: String,
    val remoteUnchanged: Boolean,
    val shelvedRules: List<ShelvedSubscriptionRule> = emptyList(),
    val newlyShelvedRules: List<ShelvedSubscriptionRule> = emptyList(),
    val restoredRules: List<String> = emptyList(),
    val preservedLocalChanges: Boolean = false,
)

/**
 * Pure-JVM YAML three-way merger for remote subscription updates (`base` vs `local` vs `remote`).
 *
 * All conflicts resolve in favor of `local` while adopting non-conflicting `remote` additions and
 * updates across `proxies`, `proxy-groups`, `rules`, `dns`, `mitm` (including `mitm.modules`),
 * and all remaining top-level Clash YAML keys. Dangling custom rules whose target outbound
 * disappeared from the new subscription are shelved instead of silently deleted, and automatically
 * restored when the target returns in a future update.
 */
object SubscriptionThreeWayMerger {

    private val BUILTIN_TARGETS = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE")
    private val SPECIAL_TOP_KEYS = setOf("proxies", "proxy-groups", "rules", "dns", "mitm")

    private data class PlacedRule(
        val rule: String,
        val placement: RulePlacement,
        val anchorRule: String?,
    )

    fun merge(
        baseYaml: String,
        localYaml: String,
        remoteYaml: String,
        previouslyShelvedRules: List<ShelvedSubscriptionRule> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ): SubscriptionMergeResult {
        val baseSha = SubscriptionBaseStore.sha256Hex(baseYaml.toByteArray(Charsets.UTF_8))
        val localSha = SubscriptionBaseStore.sha256Hex(localYaml.toByteArray(Charsets.UTF_8))
        val remoteSha = SubscriptionBaseStore.sha256Hex(remoteYaml.toByteArray(Charsets.UTF_8))

        // 1. Remote subscription did not change -> skip merge & core reload completely.
        if (remoteSha == baseSha) {
            return SubscriptionMergeResult(
                mergedYaml = localYaml,
                remoteUnchanged = true,
                shelvedRules = previouslyShelvedRules,
                preservedLocalChanges = localSha != baseSha,
            )
        }

        // 2. Local config was never edited and has no shelved rules -> keep remote YAML verbatim.
        if (localSha == baseSha && previouslyShelvedRules.isEmpty()) {
            return SubscriptionMergeResult(
                mergedYaml = remoteYaml,
                remoteUnchanged = false,
                shelvedRules = emptyList(),
                preservedLocalChanges = false,
            )
        }

        val baseRoot = LosslessYamlNodeEditor.parseRootMapStrict(baseYaml)
        val localRoot = LosslessYamlNodeEditor.parseRootMapStrict(localYaml)
        val remoteRoot = LosslessYamlNodeEditor.parseRootMapStrict(remoteYaml)

        // 3. Merge other top-level keys first (so `sub-rules` / `proxy-providers` names are known).
        val mergedOtherKeys = LinkedHashMap<String, Any?>()
        val deletedTopKeys = LinkedHashSet<String>()
        val allOtherKeys = LinkedHashSet<String>().apply {
            remoteRoot.keys.filterNot { it in SPECIAL_TOP_KEYS }.forEach(::add)
            localRoot.keys.filterNot { it in SPECIAL_TOP_KEYS }.forEach(::add)
            baseRoot.keys.filterNot { it in SPECIAL_TOP_KEYS }.forEach(::add)
        }
        for (key in allOtherKeys) {
            val inBase = baseRoot.containsKey(key)
            val inLocal = localRoot.containsKey(key)
            val inRemote = remoteRoot.containsKey(key)
            val baseVal = baseRoot[key]
            val localVal = localRoot[key]
            val remoteVal = remoteRoot[key]

            when {
                inLocal && inRemote -> {
                    mergedOtherKeys[key] = mergeValueThreeWay(
                        inBase = inBase,
                        baseVal = baseVal,
                        localVal = localVal,
                        remoteVal = remoteVal,
                    )
                }
                inLocal && !inRemote -> {
                    // Keep if locally added or locally modified after remote removed it.
                    if (!inBase || !deepEquals(localVal, baseVal)) {
                        mergedOtherKeys[key] = localVal
                    }
                }
                !inLocal && inRemote -> {
                    if (inBase) {
                        // Locally deleted top-level key: do not resurrect.
                        deletedTopKeys += key
                    } else {
                        mergedOtherKeys[key] = remoteVal
                    }
                }
                else -> Unit
            }
        }

        // 4. Merge `proxies` by `name`.
        val baseProxies = namedListOf(baseRoot["proxies"])
        val localProxies = namedListOf(localRoot["proxies"])
        val remoteProxies = namedListOf(remoteRoot["proxies"])
        val hasProxiesSection = baseRoot.containsKey("proxies") || localRoot.containsKey("proxies") || remoteRoot.containsKey("proxies")
        val mergedProxies = mergeNamedMapList(baseProxies, localProxies, remoteProxies)
        val validProxyNames = mergedProxies.mapNotNullTo(HashSet()) { it["name"]?.toString()?.trim()?.takeIf(String::isNotEmpty) }

        // 5. Merge `proxy-groups` by `name` (attributes + member list + dangling filter + empty fallback).
        val baseGroups = namedListOf(baseRoot["proxy-groups"])
        val localGroups = namedListOf(localRoot["proxy-groups"])
        val remoteGroups = namedListOf(remoteRoot["proxy-groups"])
        val hasGroupsSection = baseRoot.containsKey("proxy-groups") || localRoot.containsKey("proxy-groups") || remoteRoot.containsKey("proxy-groups")
        val mergedGroups = mergeProxyGroups(
            baseGroups = baseGroups,
            localGroups = localGroups,
            remoteGroups = remoteGroups,
            validProxyNames = validProxyNames,
        )
        val validGroupNames = mergedGroups.mapNotNullTo(HashSet()) { it["name"]?.toString()?.trim()?.takeIf(String::isNotEmpty) }

        // 6. Merge `rules` (line-based 3-way merge + placement + dangling rule shelving/restoration).
        val validSubRuleNames = (mergedOtherKeys["sub-rules"] as? Map<*, *>)
            ?.keys
            ?.mapNotNullTo(HashSet()) { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        val validOutbounds = HashSet<String>(validProxyNames.size + validGroupNames.size + BUILTIN_TARGETS.size).apply {
            addAll(validProxyNames)
            addAll(validGroupNames)
        }
        val baseRules = YamlRuleEditor.rulesOf(baseRoot)
        val localRules = YamlRuleEditor.rulesOf(localRoot)
        val remoteRules = YamlRuleEditor.rulesOf(remoteRoot)
        val hasRulesSection = baseRoot.containsKey("rules") || localRoot.containsKey("rules") || remoteRoot.containsKey("rules")
        val rulesOutcome = mergeRules(
            baseRules = baseRules,
            localRules = localRules,
            remoteRules = remoteRules,
            previouslyShelved = previouslyShelvedRules,
            validOutbounds = validOutbounds,
            validSubRules = validSubRuleNames,
            nowMs = nowMs,
        )

        // 7. Merge `dns` (recursive map 3-way merge) and `mitm` (map 3-way merge + `modules` by name).
        val mergedDns = mergeOptionalMapSection(
            inBase = baseRoot.containsKey("dns"),
            baseVal = baseRoot["dns"],
            inLocal = localRoot.containsKey("dns"),
            localVal = localRoot["dns"],
            inRemote = remoteRoot.containsKey("dns"),
            remoteVal = remoteRoot["dns"],
        )
        val mergedMitm = mergeMitmSection(
            inBase = baseRoot.containsKey("mitm"),
            baseVal = baseRoot["mitm"],
            inLocal = localRoot.containsKey("mitm"),
            localVal = localRoot["mitm"],
            inRemote = remoteRoot.containsKey("mitm"),
            remoteVal = remoteRoot["mitm"],
        )

        // 8. Surgically apply only changed sections onto `remoteYaml` to preserve comments & formatting.
        var workingYaml = remoteYaml
        for (delKey in deletedTopKeys) {
            workingYaml = YamlBlocks.removeTopLevel(workingYaml, delKey)
        }
        for ((key, mergedVal) in mergedOtherKeys) {
            val remoteHas = remoteRoot.containsKey(key)
            if (!remoteHas || !deepEquals(mergedVal, remoteRoot[key])) {
                workingYaml = replaceSectionFromValue(workingYaml, key, mergedVal)
            }
        }
        if (hasProxiesSection && (!remoteRoot.containsKey("proxies") || !deepEquals(mergedProxies, remoteRoot["proxies"]))) {
            workingYaml = replaceSectionFromValue(workingYaml, "proxies", mergedProxies)
        }
        if (hasGroupsSection && (!remoteRoot.containsKey("proxy-groups") || !deepEquals(mergedGroups, remoteRoot["proxy-groups"]))) {
            workingYaml = replaceSectionFromValue(workingYaml, "proxy-groups", mergedGroups)
        }
        if (hasRulesSection && (!remoteRoot.containsKey("rules") || rulesOutcome.mergedRules != remoteRules)) {
            workingYaml = YamlBlocks.replaceTopLevel(workingYaml, "rules", YamlRuleEditor.ruleBlock(rulesOutcome.mergedRules))
        }
        workingYaml = applyOptionalSection(workingYaml, "dns", mergedDns, remoteRoot)
        workingYaml = applyOptionalSection(workingYaml, "mitm", mergedMitm, remoteRoot)

        val mergedSha = SubscriptionBaseStore.sha256Hex(workingYaml.toByteArray(Charsets.UTF_8))
        return SubscriptionMergeResult(
            mergedYaml = workingYaml,
            remoteUnchanged = false,
            shelvedRules = rulesOutcome.shelvedRules,
            newlyShelvedRules = rulesOutcome.newlyShelvedRules,
            restoredRules = rulesOutcome.restoredRules,
            preservedLocalChanges = mergedSha != remoteSha || rulesOutcome.newlyShelvedRules.isNotEmpty() || rulesOutcome.restoredRules.isNotEmpty(),
        )
    }

    private fun replaceSectionFromValue(yaml: String, key: String, value: Any?): String {
        val dumped = LosslessYamlNodeEditor.dumpSection(key, value)
        return YamlBlocks.replaceTopLevel(yaml, key, dumped.split("\n"))
    }

    private fun applyOptionalSection(
        yaml: String,
        key: String,
        merged: OptionalSection,
        remoteRoot: Map<String, Any?>,
    ): String = when {
        !merged.present -> if (remoteRoot.containsKey(key)) YamlBlocks.removeTopLevel(yaml, key) else yaml
        !remoteRoot.containsKey(key) || !deepEquals(merged.value, remoteRoot[key]) ->
            replaceSectionFromValue(yaml, key, merged.value)
        else -> yaml
    }

    private data class OptionalSection(
        val present: Boolean,
        val value: Any? = null,
    )

    private fun mergeOptionalMapSection(
        inBase: Boolean,
        baseVal: Any?,
        inLocal: Boolean,
        localVal: Any?,
        inRemote: Boolean,
        remoteVal: Any?,
    ): OptionalSection = when {
        inLocal && inRemote -> OptionalSection(
            present = true,
            value = mergeValueThreeWay(inBase, baseVal, localVal, remoteVal),
        )
        inLocal && !inRemote -> if (!inBase || !deepEquals(localVal, baseVal)) {
            OptionalSection(present = true, value = localVal)
        } else {
            OptionalSection(present = false)
        }
        !inLocal && inRemote -> if (inBase) {
            OptionalSection(present = false)
        } else {
            OptionalSection(present = true, value = remoteVal)
        }
        else -> OptionalSection(present = false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun mergeMitmSection(
        inBase: Boolean,
        baseVal: Any?,
        inLocal: Boolean,
        localVal: Any?,
        inRemote: Boolean,
        remoteVal: Any?,
    ): OptionalSection {
        val baseMap = baseVal as? Map<String, Any?>
        val localMap = localVal as? Map<String, Any?>
        val remoteMap = remoteVal as? Map<String, Any?>

        if (!inLocal && !inRemote) return OptionalSection(present = false)
        if (!inLocal && inRemote) {
            return if (inBase) OptionalSection(present = false) else OptionalSection(present = true, value = remoteVal)
        }
        if (inLocal && !inRemote) {
            return if (!inBase || !deepEquals(localVal, baseVal)) {
                OptionalSection(present = true, value = localVal)
            } else {
                OptionalSection(present = false)
            }
        }
        if (localMap == null || remoteMap == null) {
            return OptionalSection(present = true, value = mergeValueThreeWay(inBase, baseVal, localVal, remoteVal))
        }

        val baseNoModules = baseMap?.filterKeys { it != "modules" }
        val localNoModules = localMap.filterKeys { it != "modules" }
        val remoteNoModules = remoteMap.filterKeys { it != "modules" }
        val merged = mergeMapThreeWay(baseNoModules, localNoModules, remoteNoModules)

        val hasModules = baseMap?.containsKey("modules") == true ||
            localMap.containsKey("modules") ||
            remoteMap.containsKey("modules")
        if (hasModules) {
            val mergedModules = mergeNamedMapList(
                baseList = namedListOf(baseMap?.get("modules")),
                localList = namedListOf(localMap["modules"]),
                remoteList = namedListOf(remoteMap["modules"]),
            )
            if (mergedModules.isNotEmpty()) {
                merged["modules"] = mergedModules
            }
        }
        return OptionalSection(present = true, value = merged)
    }

    private fun mergeProxyGroups(
        baseGroups: List<LinkedHashMap<String, Any?>>,
        localGroups: List<LinkedHashMap<String, Any?>>,
        remoteGroups: List<LinkedHashMap<String, Any?>>,
        validProxyNames: Set<String>,
    ): List<LinkedHashMap<String, Any?>> {
        val baseByName = baseGroups.associateBy { nameOf(it) }
        val localByName = localGroups.associateBy { nameOf(it) }
        val remoteByName = remoteGroups.associateBy { nameOf(it) }

        // Determine surviving group names in order: remote surviving first, then locally added/preserved.
        val survivingNames = LinkedHashSet<String>()
        for (remote in remoteGroups) {
            val name = nameOf(remote)
            if (name.isEmpty()) continue
            val inLocal = localByName.containsKey(name)
            val inBase = baseByName.containsKey(name)
            if (!inLocal && inBase) continue // locally deleted
            survivingNames += name
        }
        for (local in localGroups) {
            val name = nameOf(local)
            if (name.isEmpty() || name in survivingNames) continue
            val base = baseByName[name]
            if (base == null || !deepEquals(local, base)) {
                survivingNames += name
            }
        }

        val validTargets = HashSet<String>(validProxyNames.size + survivingNames.size + BUILTIN_TARGETS.size).apply {
            addAll(validProxyNames)
            addAll(survivingNames)
            addAll(BUILTIN_TARGETS)
        }

        val out = ArrayList<LinkedHashMap<String, Any?>>(survivingNames.size)
        for (name in survivingNames) {
            val base = baseByName[name]
            val local = localByName[name]
            val remote = remoteByName[name]

            val mergedMap = when {
                local != null && remote != null -> {
                    val baseAttrs = base?.filterKeys { it != "proxies" }
                    val localAttrs = local.filterKeys { it != "proxies" }
                    val remoteAttrs = remote.filterKeys { it != "proxies" }
                    mergeMapThreeWay(baseAttrs, localAttrs, remoteAttrs)
                }
                local != null -> LinkedHashMap(local).apply { remove("proxies") }
                remote != null -> LinkedHashMap(remote).apply { remove("proxies") }
                else -> continue
            }

            val hasMembersKey = (base?.containsKey("proxies") == true) ||
                (local?.containsKey("proxies") == true) ||
                (remote?.containsKey("proxies") == true)
            if (hasMembersKey) {
                val baseMembers = stringListOf(base?.get("proxies"))
                val localMembers = stringListOf(local?.get("proxies"))
                val remoteMembers = stringListOf(remote?.get("proxies"))
                val rawMergedMembers = when {
                    local != null && remote != null -> mergeGroupMembers(baseMembers, localMembers, remoteMembers)
                    local != null -> localMembers
                    else -> remoteMembers
                }
                val filteredMembers = rawMergedMembers
                    .asSequence()
                    .filter { member ->
                        member != name && (isBuiltInTarget(member) || member in validTargets)
                    }
                    .distinct()
                    .toMutableList()
                val hasDynamicSources = hasDynamicGroupSource(mergedMap)
                if (filteredMembers.isEmpty() && !hasDynamicSources) {
                    filteredMembers += "DIRECT"
                }
                if (filteredMembers.isNotEmpty()) {
                    mergedMap["proxies"] = filteredMembers
                }
            } else if (!hasDynamicGroupSource(mergedMap)) {
                mergedMap["proxies"] = listOf("DIRECT")
            }

            out += mergedMap
        }
        return out
    }

    private fun mergeGroupMembers(
        baseMembers: List<String>,
        localMembers: List<String>,
        remoteMembers: List<String>,
    ): List<String> {
        if (localMembers == baseMembers) return remoteMembers
        val baseSet = baseMembers.toSet()
        val localSet = localMembers.toSet()
        val localRemoved = baseSet - localSet

        val result = remoteMembers.filterNot { it in localRemoved }.toMutableList()
        val firstSurvivingBaseIdx = localMembers.indexOfFirst { it in baseSet }
        val topAdds = mutableListOf<String>()
        val tailAdds = mutableListOf<String>()
        localMembers.forEachIndexed { idx, member ->
            if (member !in baseSet) {
                if (firstSurvivingBaseIdx >= 0 && idx < firstSurvivingBaseIdx) {
                    topAdds += member
                } else {
                    tailAdds += member
                }
            }
        }
        var topCursor = 0
        for (member in topAdds) {
            if (member !in result) {
                result.add(topCursor++, member)
            }
        }
        for (member in tailAdds) {
            if (member !in result) {
                result += member
            }
        }
        return result
    }

    private fun hasDynamicGroupSource(groupMap: Map<String, Any?>): Boolean {
        val useList = stringListOf(groupMap["use"])
        if (useList.isNotEmpty()) return true
        for (flagKey in listOf("include-all", "include-all-proxies", "include-all-providers")) {
            val raw = groupMap[flagKey]
            if (raw == true || raw?.toString()?.equals("true", ignoreCase = true) == true) return true
        }
        return false
    }

    private data class RulesMergeOutcome(
        val mergedRules: List<String>,
        val shelvedRules: List<ShelvedSubscriptionRule>,
        val newlyShelvedRules: List<ShelvedSubscriptionRule>,
        val restoredRules: List<String>,
    )

    private fun mergeRules(
        baseRules: List<String>,
        localRules: List<String>,
        remoteRules: List<String>,
        previouslyShelved: List<ShelvedSubscriptionRule>,
        validOutbounds: Set<String>,
        validSubRules: Set<String>,
        nowMs: Long,
    ): RulesMergeOutcome {
        val baseSet = baseRules.toSet()
        val localSet = localRules.toSet()
        val localDeleted = baseSet - localSet

        // Start from remote rules minus locally deleted ones.
        val working = remoteRules.filterNot { it in localDeleted }.toMutableList()

        // Classify locally added rules with their placement relative to base rules.
        val firstBaseIdx = localRules.indexOfFirst { it in baseSet }
        val lastBaseIdx = localRules.indexOfLast { it in baseSet }
        val lastNonMatchBaseIdx = localRules.indexOfLast { it in baseSet && !isMatchRule(it) }

        val localAdded = mutableListOf<PlacedRule>()
        for (i in localRules.indices) {
            val r = localRules[i]
            if (r in baseSet) continue
            val (placement, anchor) = when {
                isMatchRule(r) -> RulePlacement.BOTTOM to null
                firstBaseIdx < 0 -> RulePlacement.TOP to null
                i < firstBaseIdx -> RulePlacement.TOP to null
                i > lastBaseIdx -> RulePlacement.BOTTOM to null
                lastNonMatchBaseIdx in 0 until i && isMatchRule(localRules[lastBaseIdx]) ->
                    RulePlacement.BOTTOM to null
                else -> {
                    val prevBase = ((i - 1) downTo 0).firstOrNull { localRules[it] in baseSet }?.let { localRules[it] }
                    val nextBase = ((i + 1) until localRules.size).firstOrNull { localRules[it] in baseSet }?.let { localRules[it] }
                    when {
                        prevBase != null -> RulePlacement.AFTER_ANCHOR to prevBase
                        nextBase != null -> RulePlacement.BEFORE_ANCHOR to nextBase
                        else -> RulePlacement.TOP to null
                    }
                }
            }
            localAdded += PlacedRule(rule = r, placement = placement, anchorRule = anchor)
        }

        // If local explicitly replaced the base MATCH/FINAL rule, replace remote's trailing MATCH too.
        val localReplacedMatch = localDeleted.any(::isMatchRule) && localAdded.any { isMatchRule(it.rule) }
        if (localReplacedMatch) {
            working.removeAll(::isMatchRule)
        }

        val nextShelved = mutableListOf<ShelvedSubscriptionRule>()
        val newlyShelved = mutableListOf<ShelvedSubscriptionRule>()
        val restored = mutableListOf<String>()

        var topCursor = 0
        val afterAnchorCursors = HashMap<String, Int>()

        fun insertRule(rule: String, placement: RulePlacement, anchorRule: String?) {
            if (rule in working) return
            when (placement) {
                RulePlacement.TOP -> {
                    val idx = topCursor.coerceIn(0, working.size)
                    working.add(idx, rule)
                    topCursor++
                }
                RulePlacement.AFTER_ANCHOR -> {
                    val anchorIdx = anchorRule?.let { working.indexOf(it) } ?: -1
                    if (anchorIdx >= 0) {
                        val prevOffset = afterAnchorCursors[anchorRule] ?: 0
                        val insertAt = (anchorIdx + 1 + prevOffset).coerceIn(0, working.size)
                        working.add(insertAt, rule)
                        afterAnchorCursors[anchorRule!!] = prevOffset + 1
                    } else {
                        insertAtBottom(working, rule)
                    }
                }
                RulePlacement.BEFORE_ANCHOR -> {
                    val anchorIdx = anchorRule?.let { working.indexOf(it) } ?: -1
                    if (anchorIdx >= 0) {
                        working.add(anchorIdx, rule)
                    } else {
                        insertAtBottom(working, rule)
                    }
                }
                RulePlacement.BOTTOM -> insertAtBottom(working, rule)
            }
        }

        // 1. Re-evaluate previously shelved rules first: auto-restore when target returns.
        val shelvedSeen = HashSet<String>()
        for (shelved in previouslyShelved) {
            if (!shelvedSeen.add(shelved.rule)) continue
            if (shelved.rule in localSet) continue // already re-added manually by user; handled in localAdded
            if (shelved.rule in working) continue
            val (valid, _) = checkRuleTarget(shelved.rule, validOutbounds, validSubRules)
            if (valid) {
                insertRule(shelved.rule, shelved.placement, shelved.anchorRule)
                restored += shelved.rule
            } else {
                nextShelved += shelved
            }
        }

        // 2. Apply locally added rules; shelve any whose target outbound vanished from new subscription.
        for (added in localAdded) {
            if (added.rule in working) continue
            val (valid, target) = checkRuleTarget(added.rule, validOutbounds, validSubRules)
            if (valid) {
                insertRule(added.rule, added.placement, added.anchorRule)
            } else {
                val entry = ShelvedSubscriptionRule(
                    rule = added.rule,
                    target = target,
                    placement = added.placement,
                    anchorRule = added.anchorRule,
                    shelvedAtMs = nowMs,
                )
                if (shelvedSeen.add(entry.rule)) {
                    nextShelved += entry
                    newlyShelved += entry
                }
            }
        }

        return RulesMergeOutcome(
            mergedRules = working,
            shelvedRules = nextShelved,
            newlyShelvedRules = newlyShelved,
            restoredRules = restored,
        )
    }

    private fun insertAtBottom(working: MutableList<String>, rule: String) {
        if (isMatchRule(rule)) {
            working.add(rule)
            return
        }
        val matchIdx = working.indexOfFirst(::isMatchRule)
        if (matchIdx >= 0) {
            working.add(matchIdx, rule)
        } else {
            working.add(rule)
        }
    }

    private fun isMatchRule(rule: String): Boolean {
        val type = RuleLine.parse(rule).type
        return type == "MATCH" || type == "FINAL"
    }

    private fun checkRuleTarget(
        rule: String,
        validOutbounds: Set<String>,
        validSubRules: Set<String>,
    ): Pair<Boolean, String> {
        val parsed = RuleLine.parse(rule)
        val target = parsed.target.trim()
        if (target.isEmpty()) return true to ""
        if (parsed.type == "SUB-RULE") {
            return (target in validSubRules) to target
        }
        if (isBuiltInTarget(target)) return true to target
        return (target in validOutbounds) to target
    }

    private fun isBuiltInTarget(target: String): Boolean {
        val upper = target.trim().uppercase()
        return upper in BUILTIN_TARGETS || upper.startsWith("REJECT")
    }

    /** Named-list 3-way merge (for `proxies` and `mitm.modules`). */
    private fun mergeNamedMapList(
        baseList: List<LinkedHashMap<String, Any?>>,
        localList: List<LinkedHashMap<String, Any?>>,
        remoteList: List<LinkedHashMap<String, Any?>>,
    ): List<LinkedHashMap<String, Any?>> {
        val baseByName = baseList.associateBy { nameOf(it) }
        val localByName = localList.associateBy { nameOf(it) }
        val out = ArrayList<LinkedHashMap<String, Any?>>(maxOf(remoteList.size, localList.size))
        val emitted = HashSet<String>()

        for (remote in remoteList) {
            val name = nameOf(remote)
            if (name.isEmpty()) continue
            val local = localByName[name]
            val base = baseByName[name]
            when {
                local != null && base != null -> {
                    val merged = if (deepEquals(local, base)) {
                        LinkedHashMap(remote)
                    } else {
                        mergeMapThreeWay(base, local, remote)
                    }
                    out += merged
                    emitted += name
                }
                local != null && base == null -> {
                    // Both local and remote added same name -> local wins on conflicting fields.
                    out += mergeMapThreeWay(emptyMap(), local, remote)
                    emitted += name
                }
                local == null && base != null -> {
                    // Locally deleted -> do not resurrect.
                }
                else -> {
                    // Brand-new remote item.
                    out += LinkedHashMap(remote)
                    emitted += name
                }
            }
        }

        // Preserve locally added items and locally modified items that remote removed.
        for (local in localList) {
            val name = nameOf(local)
            if (name.isEmpty() || name in emitted) continue
            val base = baseByName[name]
            if (base == null || !deepEquals(local, base)) {
                out += LinkedHashMap(local)
                emitted += name
            }
        }
        return out
    }

    /** Recursive field-level 3-way map merge; conflicts always resolve in favor of [local]. */
    @Suppress("UNCHECKED_CAST")
    private fun mergeMapThreeWay(
        base: Map<String, Any?>?,
        local: Map<String, Any?>,
        remote: Map<String, Any?>,
    ): LinkedHashMap<String, Any?> {
        val baseMap = base.orEmpty()
        val keys = LinkedHashSet<String>().apply {
            remote.keys.forEach(::add)
            local.keys.forEach(::add)
            baseMap.keys.forEach(::add)
        }
        val out = LinkedHashMap<String, Any?>(keys.size)
        for (k in keys) {
            val inBase = baseMap.containsKey(k)
            val inLocal = local.containsKey(k)
            val inRemote = remote.containsKey(k)
            val b = baseMap[k]
            val l = local[k]
            val r = remote[k]

            when {
                inLocal && inRemote -> out[k] = mergeValueThreeWay(inBase, b, l, r)
                inLocal && !inRemote -> if (!inBase || !deepEquals(l, b)) out[k] = l
                !inLocal && inRemote -> if (!inBase) out[k] = r
                else -> Unit
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun mergeValueThreeWay(
        inBase: Boolean,
        baseVal: Any?,
        localVal: Any?,
        remoteVal: Any?,
    ): Any? {
        if (deepEquals(localVal, remoteVal)) return localVal
        if (inBase && deepEquals(localVal, baseVal)) return remoteVal
        if (inBase && deepEquals(remoteVal, baseVal)) return localVal
        if (localVal is Map<*, *> && remoteVal is Map<*, *>) {
            return mergeMapThreeWay(
                base = baseVal as? Map<String, Any?>,
                local = localVal as Map<String, Any?>,
                remote = remoteVal as Map<String, Any?>,
            )
        }
        // True conflict: local wins.
        return localVal
    }

    private fun namedListOf(raw: Any?): List<LinkedHashMap<String, Any?>> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            val map = item as? Map<*, *> ?: return@mapNotNull null
            val copy = LinkedHashMap<String, Any?>(map.size)
            for ((k, v) in map.entries) {
                if (k != null) copy[k.toString()] = v
            }
            copy.takeIf { nameOf(it).isNotEmpty() }
        }
    }

    private fun nameOf(map: Map<String, Any?>): String =
        map["name"]?.toString()?.trim().orEmpty()

    private fun stringListOf(raw: Any?): List<String> =
        (raw as? List<*>)?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()

    private fun deepEquals(a: Any?, b: Any?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return when {
            a is Map<*, *> && b is Map<*, *> ->
                a.size == b.size && a.entries.all { (k, v) -> b.containsKey(k) && deepEquals(v, b[k]) }
            a is List<*> && b is List<*> ->
                a.size == b.size && a.indices.all { i -> deepEquals(a[i], b[i]) }
            a is Number && b is Number -> a.toString() == b.toString()
            else -> a == b
        }
    }
}
