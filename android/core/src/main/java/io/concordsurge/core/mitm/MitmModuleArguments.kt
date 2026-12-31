package io.concordsurge.core.mitm

import io.concordsurge.shared.model.MitmModuleArgumentKind
import io.concordsurge.shared.model.MitmModuleArgumentSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure-JVM parser and reconciler for Concord `mitm.readModule` argument specifications.
 */
object MitmModuleArguments {

    data class ParsedModuleArguments(
        val specs: List<MitmModuleArgumentSpec> = emptyList(),
        val argumentsDesc: String = "",
    )

    /**
     * Parses the JSON response of `mitm.readModule` (`MitmModuleView`) into strongly typed
     * [MitmModuleArgumentSpec] definitions.
     */
    fun parseReadModuleResponse(view: JsonObject): ParsedModuleArguments {
        val metaObj = view["meta"] as? JsonObject
        val argumentsDesc = metaObj?.get("argumentsDesc")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawArgs = (view["arguments"] as? JsonArray)
            ?: (metaObj?.get("arguments") as? JsonArray)
            ?: return ParsedModuleArguments(argumentsDesc = argumentsDesc)

        val specsByName = LinkedHashMap<String, MitmModuleArgumentSpec>(rawArgs.size)
        for (element in rawArgs) {
            val obj = element as? JsonObject ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) continue

            val kindObj = obj["kind"] as? JsonObject
            val kindType = kindObj?.get("type")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            val options = (kindObj?.get("options") as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            val kind = when (kindType) {
                "switch" -> MitmModuleArgumentKind.SWITCH
                "select" -> if (options.isNotEmpty()) MitmModuleArgumentKind.SELECT else MitmModuleArgumentKind.TEXT
                else -> MitmModuleArgumentKind.TEXT
            }
            val number = obj["number"]?.jsonPrimitive?.booleanOrNull ?: false
            val rawDefault = obj["default"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val defaultValue = when (kind) {
                MitmModuleArgumentKind.SWITCH -> normalizeSwitchValue(rawDefault) ?: "false"
                else -> rawDefault
            }
            val label = obj["label"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val desc = obj["desc"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val line = obj["line"]?.jsonPrimitive?.intOrNull ?: 0

            specsByName[name] = MitmModuleArgumentSpec(
                name = name,
                kind = kind,
                options = options,
                number = number,
                defaultValue = defaultValue,
                label = label,
                desc = desc,
                line = line,
            )
        }
        return ParsedModuleArguments(
            specs = specsByName.values.toList(),
            argumentsDesc = argumentsDesc,
        )
    }

    /**
     * Reconciles previously saved [previousArgs] against updated module [specs] when updating or
     * reinstalling a module:
     * - Drops parameters removed from the updated module.
     * - Drops invalid `SWITCH` values (anything other than `"true"`/`"false"` ignoring case).
     * - Drops `SELECT` values no longer present in `spec.options` (falling back to default).
     * - Drops invalid numeric values when `spec.number == true`.
     * - Omits entries that now equal the parameter's default value so YAML stays minimal.
     */
    fun reconcileArguments(
        specs: List<MitmModuleArgumentSpec>,
        previousArgs: Map<String, String>,
    ): Map<String, String> {
        if (specs.isEmpty() || previousArgs.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (spec in specs) {
            val raw = previousArgs[spec.name] ?: continue
            when (spec.kind) {
                MitmModuleArgumentKind.SWITCH -> {
                    val normalized = normalizeSwitchValue(raw) ?: continue
                    val defaultNorm = normalizeSwitchValue(spec.defaultValue) ?: "false"
                    if (normalized != defaultNorm) {
                        out[spec.name] = normalized
                    }
                }
                MitmModuleArgumentKind.SELECT -> {
                    if (raw !in spec.options) continue
                    if (raw != spec.defaultValue) {
                        out[spec.name] = raw
                    }
                }
                MitmModuleArgumentKind.TEXT -> {
                    if (spec.number) {
                        val trimmed = raw.trim()
                        if (!isValidNumber(trimmed)) continue
                        if (trimmed != spec.defaultValue.trim()) {
                            out[spec.name] = trimmed
                        }
                    } else if (raw != spec.defaultValue) {
                        out[spec.name] = raw
                    }
                }
            }
        }
        return out
    }

    /**
     * Normalizes and validates user-submitted [formValues] against [specs], returning only minimal
     * overrides that differ from defaults (an empty map when everything is at default).
     * Throws [IllegalArgumentException] when a numeric or constrained argument has an invalid value.
     */
    fun buildOverridesToSave(
        specs: List<MitmModuleArgumentSpec>,
        formValues: Map<String, String>,
    ): Map<String, String> {
        if (specs.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (spec in specs) {
            val raw = formValues[spec.name] ?: continue
            when (spec.kind) {
                MitmModuleArgumentKind.SWITCH -> {
                    val normalized = normalizeSwitchValue(raw)
                        ?: throw IllegalArgumentException("参数「${spec.displayLabel}」必须为开关值（true / false）")
                    val defaultNorm = normalizeSwitchValue(spec.defaultValue) ?: "false"
                    if (normalized != defaultNorm) {
                        out[spec.name] = normalized
                    }
                }
                MitmModuleArgumentKind.SELECT -> {
                    if (raw.isEmpty() && spec.defaultValue.isEmpty()) continue
                    if (raw !in spec.options) {
                        throw IllegalArgumentException("参数「${spec.displayLabel}」的选项无效：$raw")
                    }
                    if (raw != spec.defaultValue) {
                        out[spec.name] = raw
                    }
                }
                MitmModuleArgumentKind.TEXT -> {
                    if (spec.number) {
                        val trimmed = raw.trim()
                        if (trimmed == spec.defaultValue.trim()) continue
                        require(isValidNumber(trimmed)) {
                            "参数「${spec.displayLabel}」必须输入有效数字"
                        }
                        out[spec.name] = trimmed
                    } else if (raw != spec.defaultValue) {
                        out[spec.name] = raw
                    }
                }
            }
        }
        return out
    }

    /** Effective display/edit value for one parameter given saved [overrides]. */
    fun effectiveValue(spec: MitmModuleArgumentSpec, overrides: Map<String, String>): String {
        val raw = overrides[spec.name]
        return when (spec.kind) {
            MitmModuleArgumentKind.SWITCH ->
                normalizeSwitchValue(raw) ?: (normalizeSwitchValue(spec.defaultValue) ?: "false")
            MitmModuleArgumentKind.SELECT -> when {
                raw != null && raw in spec.options -> raw
                spec.defaultValue in spec.options -> spec.defaultValue
                else -> spec.options.firstOrNull() ?: spec.defaultValue
            }
            MitmModuleArgumentKind.TEXT -> raw ?: spec.defaultValue
        }
    }

    internal fun normalizeSwitchValue(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "true" -> "true"
        "false" -> "false"
        else -> null
    }

    internal fun isValidNumber(raw: String): Boolean =
        raw.isNotEmpty() && raw.toBigDecimalOrNull() != null
}
