package io.concordsurge.core.mitm

import io.concordsurge.shared.model.MitmModuleIgnoredInfo
import io.concordsurge.shared.model.MitmModuleResourceInfo
import io.concordsurge.shared.model.MitmModuleRewriteEntry
import io.concordsurge.shared.model.MitmModuleRuleInfo
import io.concordsurge.shared.model.MitmModuleViewInfo
import io.concordsurge.shared.model.MitmScriptItem
import io.concordsurge.shared.model.MitmScriptKind
import io.concordsurge.shared.model.MitmValidateIssue
import io.concordsurge.shared.model.MitmValidateOutput
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Pure-JVM parser for Concord `mitm.readModule` (`MitmModuleView`),
 * `mitm.moduleStatus` (`MitmModuleStatus`), and `mitm.validate` (`MitmValidateResult`).
 */
object MitmModuleViewParser {

    fun parseModuleView(
        moduleName: String,
        viewObj: JsonObject,
        statusObj: JsonObject? = null,
        sourceLabel: String = moduleName,
    ): MitmModuleViewInfo {
        val format = viewObj.str("format").orEmpty()
        val meta = viewObj["meta"] as? JsonObject
        val category = meta?.str("category").orEmpty()
        val author = meta?.str("author").orEmpty()
        val homepage = meta?.str("homepage").orEmpty()
        val system = meta?.str("system").orEmpty()
        val requirement = meta?.str("requirement").orEmpty()
        val argumentsDesc = meta?.str("argumentsDesc").orEmpty()
        val offReason = (viewObj["off"] as? JsonObject)?.str("reason")
        // Strict fail-closed check: `asksConsent` is a required JSON boolean in `MitmModuleView`.
        // Missing, null, or non-boolean values (including string "false") MUST fail closed.
        val rawAsksConsent = viewObj["asksConsent"]
        val asksConsent = (rawAsksConsent as? JsonPrimitive)
            ?.takeIf { it !is JsonNull && !it.isString }
            ?.booleanOrNull
            ?: return MitmModuleViewInfo(
                moduleName = moduleName,
                error = "模块权限响应缺少合法的 asksConsent 布尔字段",
            )

        // Parse views (url-rewrite, header-rewrite, body-rewrite, map-local, script, hostname, etc.)
        val viewsObj = viewObj["views"] as? JsonObject
        val rewrites = mutableListOf<MitmModuleRewriteEntry>()
        val scripts = mutableListOf<MitmScriptItem>()
        val hostnames = mutableListOf<String>()

        viewsObj?.forEach { (section, rawList) ->
            val entries = rawList as? JsonArray ?: return@forEach
            for (el in entries) {
                val entry = el as? JsonObject ?: continue
                val index = entry.int("index") ?: 0
                val view = entry["view"] as? JsonObject ?: continue
                val viewType = view.str("type").orEmpty()
                when (viewType) {
                    "script" -> {
                        parseScriptObject(
                            obj = view,
                            source = sourceLabel.ifBlank { moduleName },
                            sourceModule = moduleName,
                        )?.let(scripts::add)
                    }

                    "hosts" -> {
                        val hostEntries = view["entries"] as? JsonArray
                        hostEntries?.forEach { h ->
                            val hObj = h as? JsonObject ?: return@forEach
                            val pattern = hObj.str("pattern").orEmpty()
                            val exclude = hObj.bool("exclude") ?: false
                            if (pattern.isNotEmpty()) {
                                hostnames += if (exclude) "-$pattern" else pattern
                            }
                        }
                    }

                    "urlRewrite", "headerRewrite", "bodyRewrite", "mapLocal" -> {
                        rewrites += MitmModuleRewriteEntry(
                            section = section,
                            index = index,
                            summary = formatLineViewSummary(view),
                        )
                    }

                    else -> {
                        val summary = formatLineViewSummary(view)
                        if (summary.isNotBlank()) {
                            rewrites += MitmModuleRewriteEntry(
                                section = section,
                                index = index,
                                summary = summary,
                            )
                        }
                    }
                }
            }
        }

        // Parse rules
        val rules = (viewObj["rules"] as? JsonArray)?.mapNotNull { el ->
            val r = el as? JsonObject ?: return@mapNotNull null
            val policyObj = r["policy"] as? JsonObject
            val policy = policyObj?.str("builtin") ?: policyObj?.str("named").orEmpty()
            MitmModuleRuleInfo(
                line = r.int("line") ?: 0,
                rule = r.str("rule").orEmpty(),
                policy = policy,
                noResolve = r.bool("noResolve") ?: false,
                extendedMatching = r.bool("extendedMatching") ?: false,
            )
        } ?: emptyList()

        // Parse ignored lines
        val ignored = (viewObj["ignored"] as? JsonArray)?.mapNotNull { el ->
            val ig = el as? JsonObject ?: return@mapNotNull null
            val reason = ig.str("reason").orEmpty()
            val detail = ig.str("detail")
            MitmModuleIgnoredInfo(
                line = ig.int("line") ?: 0,
                text = ig.str("text").orEmpty(),
                reason = reason,
                reasonLabel = formatIgnoreReason(reason, detail),
                detail = detail,
            )
        } ?: emptyList()

        // Parse issues
        val issues = parseIssuesMap(viewObj["issues"] as? JsonObject)

        // Parse resources: prefer live status from `mitm.moduleStatus` if available, else fall back to `view.resources`.
        val liveResourcesByUrl = LinkedHashMap<String, MitmModuleResourceInfo>()
        (statusObj?.get("resources") as? JsonArray)?.forEach { el ->
            val res = el as? JsonObject ?: return@forEach
            val url = res.str("url").orEmpty()
            if (url.isEmpty()) return@forEach
            val errorObj = res["error"] as? JsonObject
            val errMsg = errorObj?.str("message") ?: errorObj?.str("detail") ?: res.str("error")
            liveResourcesByUrl[url] = MitmModuleResourceInfo(
                url = url,
                kind = res.str("kind").orEmpty(),
                state = res.str("state") ?: "unknown",
                file = res.str("file"),
                error = errMsg,
            )
        }
        val resources = if (liveResourcesByUrl.isNotEmpty()) {
            liveResourcesByUrl.values.toList()
        } else {
            (viewObj["resources"] as? JsonArray)?.mapNotNull { el ->
                val res = el as? JsonObject ?: return@mapNotNull null
                val url = res.str("url").orEmpty()
                if (url.isEmpty()) return@mapNotNull null
                MitmModuleResourceInfo(
                    url = url,
                    kind = res.str("kind").orEmpty(),
                    state = "declared",
                )
            } ?: emptyList()
        }

        val refusedRules = (statusObj?.get("refusedRules") as? JsonArray)?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val line = obj.int("line")
            val rule = obj.str("rule").orEmpty()
            val policy = obj.str("policy").orEmpty()
            val reason = obj.str("reason").orEmpty()
            buildString {
                if (line != null && line > 0) append("#$line ")
                append(rule.ifBlank { policy })
                if (policy.isNotBlank() && rule.isNotBlank()) append(" -> $policy")
                if (reason.isNotBlank()) append(" ($reason)")
            }.takeIf { it.isNotBlank() }
        } ?: emptyList()

        val problem = statusObj?.get("problem")?.let { p ->
            when (p) {
                is JsonPrimitive -> p.contentOrNull
                is JsonObject -> {
                    val reason = p.str("reason").orEmpty()
                    val detail = p.str("detail").orEmpty()
                    listOf(reason, detail).filter { it.isNotBlank() }.joinToString(": ")
                }
                else -> null
            }
        }?.takeIf { it.isNotBlank() && it != "null" }

        val enabled = statusObj?.bool("enabled") ?: true
        val inForce = statusObj?.bool("inForce") ?: statusObj?.bool("in-force") ?: (offReason == null && problem == null)

        return MitmModuleViewInfo(
            moduleName = moduleName,
            format = format,
            category = category,
            author = author,
            homepage = homepage,
            system = system,
            requirement = requirement,
            argumentsDesc = argumentsDesc,
            offReason = offReason,
            asksConsent = asksConsent,
            enabled = enabled,
            inForce = inForce,
            problem = problem,
            hostnames = hostnames.distinct(),
            rules = rules,
            rewrites = rewrites,
            scripts = scripts,
            ignored = ignored,
            issues = issues,
            resources = resources,
            refusedRules = refusedRules,
        )
    }

    /**
     * Strictly validates `mitm.validate` responses against Concord schema (`issues` is required
     * and must be a JSON object mapping section names to arrays of issue objects). Malformed
     * structures fail closed with a non-null [MitmValidateOutput.error].
     */
    fun parseValidateResult(obj: JsonObject): MitmValidateOutput {
        val rawIssues = obj["issues"]
            ?: return MitmValidateOutput(error = "校验响应缺少必需的 issues 字段")
        val issuesObj = rawIssues as? JsonObject
            ?: return MitmValidateOutput(error = "校验响应中 issues 字段类型无效")
        val out = mutableListOf<MitmValidateIssue>()
        for ((section, rawSection) in issuesObj) {
            val arr = rawSection as? JsonArray
                ?: return MitmValidateOutput(error = "校验响应中 issues.$section 不是数组")
            for (el in arr) {
                val issueObj = el as? JsonObject
                    ?: return MitmValidateOutput(error = "校验响应中 issues.$section 包含非对象条目")
                val idxPrim = issueObj["index"] as? JsonPrimitive
                val idx = idxPrim?.takeIf { it !is JsonNull && !it.isString }?.intOrNull
                    ?: return MitmValidateOutput(error = "校验响应中 issues.$section 条目缺少合法 index")
                out += MitmValidateIssue(
                    section = section,
                    index = idx,
                    kind = issueObj.str("kind").orEmpty(),
                    message = issueObj.str("message").orEmpty(),
                )
            }
        }
        return MitmValidateOutput(issues = out)
    }

    fun parseScriptsFromValidateViews(
        validateObj: JsonObject,
        source: String,
    ): List<MitmScriptItem> {
        val views = validateObj["views"] as? JsonObject ?: return emptyList()
        val scriptEntries = views["script"] as? JsonArray ?: return emptyList()
        return scriptEntries.mapNotNull { el ->
            val entry = el as? JsonObject ?: return@mapNotNull null
            val view = entry["view"] as? JsonObject ?: return@mapNotNull null
            parseScriptObject(view, source = source, sourceModule = null)
        }
    }

    fun parseScriptObject(
        obj: JsonObject,
        source: String,
        sourceModule: String?,
    ): MitmScriptItem? {
        val name = obj.str("name").orEmpty()
        val path = obj.str("path").orEmpty()
        if (name.isEmpty() && path.isEmpty()) return null
        return MitmScriptItem(
            name = name.ifBlank { path.substringAfterLast('/') },
            kind = MitmScriptKind.fromWire(obj.str("kind")),
            source = source,
            sourceModule = sourceModule,
            path = path,
            pattern = obj.str("pattern"),
            requestHead = obj.str("requestHead"),
            responseHead = obj.str("responseHead"),
            cronexp = obj.str("cronexp"),
            event = obj.str("event"),
            requiresBody = obj.bool("requiresBody") ?: false,
            binaryBody = obj.bool("binaryBody") ?: false,
            maxSize = obj.long("maxSize"),
            timeoutMs = obj.long("timeoutMs") ?: 0L,
        )
    }

    /**
     * Pure-Kotlin fallback for profile-level `mitm.script` lines when `mitm.validate` is unavailable
     * (e.g. core not yet running). Supports Surge key=value script syntax.
     */
    fun parseFallbackScriptLines(lines: List<String>, source: String): List<MitmScriptItem> {
        return lines.mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@mapNotNull null
            val eq = trimmed.indexOf('=')
            val (namePart, bodyPart) = if (eq > 0 && !trimmed.substring(0, eq).contains(',')) {
                trimmed.substring(0, eq).trim() to trimmed.substring(eq + 1).trim()
            } else {
                "" to trimmed
            }
            val kv = LinkedHashMap<String, String>()
            for (token in splitTopLevelCommas(bodyPart)) {
                val sep = token.indexOf('=')
                if (sep > 0) {
                    val k = token.substring(0, sep).trim().lowercase()
                    val v = token.substring(sep + 1).trim().trim('"', '\'')
                    kv[k] = v
                }
            }
            val path = kv["script-path"].orEmpty()
            val name = namePart.ifBlank { path.substringAfterLast('/').ifBlank { trimmed.take(32) } }
            val kind = MitmScriptKind.fromWire(kv["type"])
            val timeoutSec = kv["timeout"]?.toLongOrNull()
            MitmScriptItem(
                name = name,
                kind = kind,
                source = source,
                sourceModule = null,
                path = path,
                pattern = kv["pattern"],
                cronexp = kv["cronexp"],
                event = kv["event-name"],
                requiresBody = kv["requires-body"].equals("true", true) || kv["requires-body"] == "1",
                binaryBody = kv["binary-body-mode"].equals("true", true) || kv["binary-body-mode"] == "1",
                maxSize = kv["max-size"]?.toLongOrNull(),
                timeoutMs = (timeoutSec ?: 10L) * 1000L,
            )
        }
    }

    fun formatIgnoreReason(reason: String, detail: String? = null): String {
        val base = when (reason) {
            "section" -> "不支持的配置节"
            "appOnly" -> "原客户端专属功能"
            "proxies" -> "模块不可修改代理节点/策略组"
            "setting" -> "不支持的全局或 MITM 选项"
            "managedCa" -> "CA 证书由宿主统一管理"
            "requirement" -> "不满足运行条件 (#!requirement)"
            "requirementUnreadable" -> "无法解析的运行条件"
            "scriptType" -> "不支持此脚本类型"
            "event" -> "内核未触发此事件类型"
            "disabled" -> "行内已禁用"
            "finalRule" -> "忽略 FINAL 兜底规则"
            "deviceRule" -> "仅 Apple 设备可用的规则"
            "ruleType" -> "不支持的规则类型"
            "policy" -> "未展开或无效的策略名"
            "nestedRuleSet" -> "不支持嵌套规则集"
            "reflect" -> "不支持 IP Rewrite reflect"
            "skipVerifyAll" -> "全局跳过证书校验已被安全忽略"
            "noAttachment" -> "缺少相对路径附件"
            "unreadable" -> "语法无法解析"
            "condition" -> "不支持的复合条件表达式"
            "runtimeValue" -> "包含不支持的运行时占位符"
            else -> reason.ifBlank { "已忽略" }
        }
        return if (!detail.isNullOrBlank()) "$base（$detail）" else base
    }

    fun formatLineViewSummary(view: JsonObject): String = when (view.str("type")) {
        "urlRewrite" -> {
            val pattern = view.str("pattern").orEmpty()
            val action = view.str("action").orEmpty()
            val replacement = view.str("replacement")
            listOfNotNull(pattern, replacement, action.takeIf { it.isNotBlank() }).joinToString(" → ")
        }

        "headerRewrite" -> {
            val phase = view.str("phase").orEmpty()
            val pattern = view.str("pattern").orEmpty()
            val action = view.str("action").orEmpty()
            val name = view.str("name")
            val value = view.str("value") ?: view.str("replacement")
            buildString {
                if (phase.isNotBlank()) append("[$phase] ")
                append(pattern)
                append(" · ")
                append(action)
                if (!name.isNullOrBlank()) append(" $name")
                if (!value.isNullOrBlank()) append("=$value")
            }
        }

        "bodyRewrite" -> {
            val phase = view.str("phase").orEmpty()
            val pattern = view.str("pattern").orEmpty()
            val jq = view.str("jq")
            val reps = (view["replacements"] as? JsonArray)?.size ?: 0
            buildString {
                if (phase.isNotBlank()) append("[$phase] ")
                append(pattern)
                if (!jq.isNullOrBlank()) {
                    append(" · jq: $jq")
                } else if (reps > 0) {
                    append(" · $reps 组正则替换")
                }
            }
        }

        "mapLocal" -> {
            val pattern = view.str("pattern").orEmpty()
            val dataType = view.str("dataType").orEmpty()
            val status = view.int("status")
            buildString {
                append(pattern)
                if (dataType.isNotBlank()) append(" · $dataType")
                if (status != null) append(" (HTTP $status)")
            }
        }

        "sources" -> {
            val entries = (view["entries"] as? JsonArray)?.mapNotNull {
                val e = it as? JsonObject ?: return@mapNotNull null
                val net = e.str("network").orEmpty()
                if (net.isEmpty()) null else if (e.bool("exclude") == true) "-$net" else net
            }.orEmpty()
            entries.joinToString(", ")
        }

        else -> ""
    }

    private fun parseIssuesMap(issuesObj: JsonObject?): List<MitmValidateIssue> {
        if (issuesObj == null) return emptyList()
        val out = mutableListOf<MitmValidateIssue>()
        issuesObj.forEach { (section, rawArr) ->
            val arr = rawArr as? JsonArray ?: return@forEach
            arr.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                out += MitmValidateIssue(
                    section = section,
                    index = obj.int("index") ?: 0,
                    kind = obj.str("kind").orEmpty(),
                    message = obj.str("message").orEmpty(),
                )
            }
        }
        return out
    }

    private fun splitTopLevelCommas(input: String): List<String> {
        val out = mutableListOf<String>()
        val buf = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (ch in input) {
            when {
                escaped -> {
                    buf.append(ch)
                    escaped = false
                }
                quote != null -> {
                    if (ch == '\\' && quote == '"') {
                        escaped = true
                        buf.append(ch)
                    } else if (ch == quote) {
                        quote = null
                        buf.append(ch)
                    } else {
                        buf.append(ch)
                    }
                }
                ch == '"' || ch == '\'' -> {
                    quote = ch
                    buf.append(ch)
                }
                ch == ',' -> {
                    out += buf.toString()
                    buf.setLength(0)
                }
                else -> buf.append(ch)
            }
        }
        if (buf.isNotEmpty()) out += buf.toString()
        return out
    }

    private fun JsonObject.str(key: String): String? =
        this[key]?.let { if (it is JsonNull) null else (it as? JsonPrimitive)?.contentOrNull }

    private fun JsonObject.int(key: String): Int? =
        this[key]?.let { if (it is JsonNull) null else (it as? JsonPrimitive)?.intOrNull }

    private fun JsonObject.long(key: String): Long? =
        this[key]?.let { if (it is JsonNull) null else (it as? JsonPrimitive)?.longOrNull }

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.let { if (it is JsonNull) null else (it as? JsonPrimitive)?.booleanOrNull }
}
