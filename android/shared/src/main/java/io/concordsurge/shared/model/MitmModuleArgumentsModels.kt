package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

@Serializable
enum class MitmModuleArgumentKind {
    TEXT,
    SWITCH,
    SELECT,
}

@Serializable
data class MitmModuleArgumentSpec(
    val name: String,
    val kind: MitmModuleArgumentKind = MitmModuleArgumentKind.TEXT,
    val options: List<String> = emptyList(),
    val number: Boolean = false,
    val defaultValue: String = "",
    val label: String? = null,
    val desc: String? = null,
    val line: Int = 0,
) {
    val displayLabel: String
        get() = label?.takeIf { it.isNotBlank() } ?: name
}

@Serializable
data class MitmModuleArgumentsState(
    val moduleName: String = "",
    val specs: List<MitmModuleArgumentSpec> = emptyList(),
    /** Persisted override values from `mitm.modules[].arguments`. */
    val currentValues: Map<String, String> = emptyMap(),
    /** Optional module-level `arguments-desc` from `meta.argumentsDesc`. */
    val argumentsDesc: String = "",
    val error: String? = null,
)
