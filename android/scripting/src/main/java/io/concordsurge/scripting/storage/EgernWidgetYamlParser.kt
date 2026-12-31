package io.concordsurge.scripting.storage

import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.scripting.model.ScriptEnvField
import io.concordsurge.scripting.model.ScriptRecord
import io.concordsurge.scripting.model.ScriptType
import io.concordsurge.scripting.net.ScriptingHttpClient
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

data class ParsedEgernWidget(
    val name: String,
    val description: String,
    val scriptName: String?,
    val scriptUrl: String?,
    val inlineScript: String?,
    val envSchema: List<ScriptEnvField>,
    val envValues: Map<String, String>,
    val timeoutSeconds: Int? = null,
)

data class ParsedEgernModule(
    val moduleName: String,
    val moduleDescription: String,
    val iconUrl: String?,
    val author: String?,
    val envSchema: List<ScriptEnvField>,
    val widgets: List<ParsedEgernWidget>,
)

/**
 * Parses Egern Widget / Module `.yaml` definitions (supporting both `widgets:` referencing
 * `scriptings:` by `script_name` and direct `widgets:` entries with `script_url` / inline `script`,
 * plus `env_schema:` and per-script `env:` defaults).
 */
object EgernWidgetYamlParser {
    private val TOP_LEVEL_EGERN_KEY =
        Regex("""^["']?(widgets|scriptings|env_schema)["']?\s*:(\s|$)""", RegexOption.MULTILINE)

    fun looksLikeEgernYaml(raw: String, sourceHint: String? = null): Boolean {
        val clean = raw.removePrefix("\uFEFF").trim()
        if (clean.isEmpty()) return false
        val hintPath = sourceHint?.substringBefore('?')?.lowercase().orEmpty()
        if (hintPath.endsWith(".yaml") || hintPath.endsWith(".yml")) return true
        // Avoid misidentifying JS/TSX code that contains `export default` or `import `
        if (clean.startsWith("import ") || clean.startsWith("export ") || clean.startsWith("//") || clean.startsWith("/*")) {
            return false
        }
        return TOP_LEVEL_EGERN_KEY.containsMatchIn(clean)
    }

    fun parse(yamlText: String): ParsedEgernModule {
        val settings = LoadSettings.builder()
            .setAllowDuplicateKeys(true)
            .setMaxAliasesForCollections(50)
            .build()
        val loaded = Load(settings).loadFromString(yamlText.removePrefix("\uFEFF"))
        val root = asStringMap(loaded)
            ?: throw IllegalArgumentException("无法解析 Egern YAML 模块（顶层必须为映射对象）")

        val moduleName = str(root["name"]).orEmpty()
        val moduleDesc = str(root["description"]).orEmpty()
        val iconUrl = str(root["icon"])
        val author = str(root["author"])

        // 1. Parse module-level `env_schema`
        val envSchema = mutableListOf<ScriptEnvField>()
        val schemaDefaults = linkedMapOf<String, String>()
        val rawSchema = asStringMap(root["env_schema"])
        rawSchema?.forEach { (key, value) ->
            val spec = asStringMap(value)
            val label = str(spec?.get("name")) ?: key
            val desc = str(spec?.get("description")).orEmpty()
            val defaultVal = str(spec?.get("default_value")) ?: str(spec?.get("default")) ?: ""
            val options = asStringList(spec?.get("options"))
            envSchema += ScriptEnvField(
                key = key,
                label = label,
                description = desc,
                defaultValue = defaultVal,
                options = options,
            )
            schemaDefaults[key] = defaultVal
        }

        // 2. Parse `scriptings:` entries (generic / schedule / http_request / http_response / flat)
        data class ScriptingEntry(
            val kind: String,
            val name: String,
            val scriptUrl: String?,
            val inlineScript: String?,
            val env: Map<String, String>,
            val timeoutSeconds: Int?,
        )

        val scriptings = mutableListOf<ScriptingEntry>()
        val rawScriptings = root["scriptings"] as? List<*>
        rawScriptings?.forEach { item ->
            val itemMap = asStringMap(item) ?: return@forEach
            val kindKeys = listOf("generic", "widget", "schedule", "http_request", "http_response", "dns")
            val matchedKind = kindKeys.firstOrNull { itemMap[it] is Map<*, *> }
            val body = if (matchedKind != null) asStringMap(itemMap[matchedKind]) else itemMap
            if (body != null) {
                val entryName = str(body["name"]).orEmpty()
                val scriptUrl = str(body["script_url"]) ?: str(body["url"])
                val inlineScript = str(body["script"]) ?: str(body["code"])
                val env = parseEnvMap(body["env"])
                val timeout = (body["timeout"] as? Number)?.toInt()
                scriptings += ScriptingEntry(
                    kind = matchedKind ?: "generic",
                    name = entryName,
                    scriptUrl = scriptUrl,
                    inlineScript = inlineScript,
                    env = env,
                    timeoutSeconds = timeout,
                )
            }
        }

        // 3. Parse `widgets:` entries and resolve each against `scriptings`
        val widgets = mutableListOf<ParsedEgernWidget>()
        val rawWidgets = root["widgets"] as? List<*>
        rawWidgets?.forEach { item ->
            val wMap = asStringMap(item) ?: return@forEach
            val widgetName = str(wMap["name"]).orEmpty().ifBlank { moduleName.ifBlank { "Egern Widget" } }
            val widgetDesc = str(wMap["description"]).orEmpty().ifBlank { moduleDesc }
            val scriptName = str(wMap["script_name"])
            val linked = scriptings.firstOrNull { it.name == scriptName && it.kind == "generic" }
                ?: scriptings.firstOrNull { it.name == scriptName }
                ?: scriptings.firstOrNull { it.kind == "generic" }

            val scriptUrl = str(wMap["script_url"]) ?: str(wMap["url"]) ?: linked?.scriptUrl
            val inlineScript = str(wMap["script"]) ?: str(wMap["code"]) ?: linked?.inlineScript
            val mergedEnv = linkedMapOf<String, String>()
            mergedEnv.putAll(schemaDefaults)
            linked?.env?.let { mergedEnv.putAll(it) }
            mergedEnv.putAll(parseEnvMap(wMap["env"]))
            mergedEnv.putAll(parseEnvMap(wMap["arguments"]))

            // Ensure any env keys declared in `env:` but omitted from `env_schema:` also appear editable
            val combinedSchema = envSchema.toMutableList()
            val schemaKeys = combinedSchema.mapTo(mutableSetOf()) { it.key }
            for ((k, v) in mergedEnv) {
                if (k !in schemaKeys) {
                    combinedSchema += ScriptEnvField(key = k, label = k, defaultValue = v)
                    schemaKeys += k
                }
            }

            if (!scriptUrl.isNullOrBlank() || !inlineScript.isNullOrBlank()) {
                widgets += ParsedEgernWidget(
                    name = if (rawWidgets.size == 1 && moduleName.isNotBlank()) moduleName else widgetName,
                    description = widgetDesc,
                    scriptName = scriptName ?: linked?.name,
                    scriptUrl = scriptUrl,
                    inlineScript = inlineScript,
                    envSchema = combinedSchema,
                    envValues = mergedEnv,
                    timeoutSeconds = linked?.timeoutSeconds,
                )
            }
        }

        // Fallback: YAML had `scriptings:` (with generic entry) or top-level `script_url`, without explicit `widgets:`
        if (widgets.isEmpty()) {
            val generic = scriptings.firstOrNull { it.kind == "generic" } ?: scriptings.firstOrNull()
            val topUrl = str(root["script_url"]) ?: generic?.scriptUrl
            val topCode = str(root["script"]) ?: generic?.inlineScript
            if (!topUrl.isNullOrBlank() || !topCode.isNullOrBlank()) {
                val mergedEnv = linkedMapOf<String, String>()
                mergedEnv.putAll(schemaDefaults)
                generic?.env?.let { mergedEnv.putAll(it) }
                mergedEnv.putAll(parseEnvMap(root["env"]))
                widgets += ParsedEgernWidget(
                    name = moduleName.ifBlank { generic?.name.orEmpty().ifBlank { "Egern Script" } },
                    description = moduleDesc,
                    scriptName = generic?.name,
                    scriptUrl = topUrl,
                    inlineScript = topCode,
                    envSchema = envSchema,
                    envValues = mergedEnv,
                    timeoutSeconds = generic?.timeoutSeconds,
                )
            }
        }

        if (widgets.isEmpty()) {
            throw IllegalArgumentException("该 YAML 模块未包含可运行的 widget 或 generic script_url 定义")
        }

        return ParsedEgernModule(
            moduleName = moduleName,
            moduleDescription = moduleDesc,
            iconUrl = iconUrl,
            author = author,
            envSchema = envSchema,
            widgets = widgets,
        )
    }

    private fun parseEnvMap(raw: Any?): Map<String, String> {
        val map = asStringMap(raw) ?: return emptyMap()
        val out = linkedMapOf<String, String>()
        map.forEach { (k, v) -> out[k] = str(v).orEmpty() }
        return out
    }

    private fun asStringMap(raw: Any?): Map<String, Any?>? {
        val m = raw as? Map<*, *> ?: return null
        val out = linkedMapOf<String, Any?>()
        m.forEach { (k, v) -> if (k != null) out[k.toString()] = v }
        return out
    }

    private fun asStringList(raw: Any?): List<String> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { str(it) }
    }

    private fun str(raw: Any?): String? = when (raw) {
        null -> null
        is String -> raw
        is Number, is Boolean -> raw.toString()
        else -> raw.toString()
    }
}

/**
 * High-level importer handling plain `.tsx`/`.ts`/`.js` scripts as well as Egern Widget `.yaml`
 * modules (automatically downloading referenced `script_url` via proxy-aware [ScriptingHttpClient]
 * and pinning everything locally on disk).
 */
object EgernModuleImporter {
    fun importContent(
        repository: ScriptRepository,
        rawContent: String,
        preferredName: String = "",
        sourceUrl: String? = null,
        fileNameHint: String? = null,
        host: ConcordScriptingHost = ScriptingHostRegistry.get(),
        downloader: (String) -> String = { url -> ScriptingHttpClient.downloadText(url, host).bodyText },
    ): Result<List<ScriptRecord>> = runCatching {
        val hint = fileNameHint ?: sourceUrl
        if (!EgernWidgetYamlParser.looksLikeEgernYaml(rawContent, hint)) {
            val isJs = hint?.substringBefore('?')?.endsWith(".js", ignoreCase = true) == true
            val derivedName = preferredName.ifBlank {
                hint?.substringBefore('?')?.substringAfterLast('/')?.substringBeforeLast('.')
                    ?.ifBlank { null } ?: "Imported Script"
            }
            val created = repository.createScript(
                name = derivedName,
                type = if (isJs) ScriptType.EGERN_JS else ScriptType.SCRIPTING_TSX,
                source = rawContent,
                description = if (sourceUrl != null) "固定导入自 URL（无自动更新）" else "导入脚本",
                sourceUrl = sourceUrl,
            )
            return@runCatching listOf(created)
        }

        val parsed = EgernWidgetYamlParser.parse(rawContent)
        val createdList = mutableListOf<ScriptRecord>()
        val downloadedCache = mutableMapOf<String, String>()

        for (widget in parsed.widgets) {
            val scriptCode = when {
                !widget.inlineScript.isNullOrBlank() -> widget.inlineScript
                !widget.scriptUrl.isNullOrBlank() -> {
                    downloadedCache.getOrPut(widget.scriptUrl) {
                        downloader(widget.scriptUrl)
                    }
                }
                else -> continue
            }
            val finalName = if (parsed.widgets.size == 1 && preferredName.isNotBlank()) {
                preferredName
            } else {
                widget.name
            }
            val created = repository.createScript(
                name = finalName,
                type = ScriptType.EGERN_JS,
                source = scriptCode,
                description = widget.description.ifBlank { "Egern Widget 模块" },
                sourceUrl = widget.scriptUrl ?: sourceUrl,
                envSchema = widget.envSchema,
                envValues = widget.envValues,
            )
            createdList += created
        }

        if (createdList.isEmpty()) {
            error("未能从 Egern YAML 模块中提取有效脚本")
        }
        createdList
    }
}
