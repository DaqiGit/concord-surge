package io.concordsurge.scripting.model

import kotlinx.serialization.Serializable

@Serializable
enum class ScriptType(val label: String, val extension: String, val isTsx: Boolean) {
    SCRIPTING_TSX("Scripting TSX", "tsx", true),
    EGERN_JS("Egern JS", "js", false),
}

@Serializable
data class ScriptEnvField(
    val key: String,
    val label: String = "",
    val description: String = "",
    val defaultValue: String = "",
    val options: List<String> = emptyList(),
)

@Serializable
data class ScriptRunStats(
    val lastRunAtMs: Long = 0L,
    val lastCompileMs: Double = 0.0,
    val lastRunMs: Double = 0.0,
    val lastPeakMemoryBytes: Long = 0L,
    val lastCacheHit: Boolean = false,
    val lastOk: Boolean = true,
    val lastError: String? = null,
)

@Serializable
data class ScriptRecord(
    val id: String,
    val name: String,
    val description: String = "",
    val type: ScriptType = ScriptType.SCRIPTING_TSX,
    val enabled: Boolean = true,
    val builtIn: Boolean = false,
    val sourceUrl: String? = null,
    val defaultParameter: String = "",
    val envSchema: List<ScriptEnvField> = emptyList(),
    val envValues: Map<String, String> = emptyMap(),
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val stats: ScriptRunStats = ScriptRunStats(),
)

@Serializable
data class WidgetInstanceConfig(
    val appWidgetId: Int,
    val scriptId: String,
    val parameter: String = "",
    val envOverrides: Map<String, String> = emptyMap(),
    val refreshIntervalMinutes: Long = 30L,
    val lastRenderedJson: String? = null,
    val updatedAtMs: Long = 0L,
)
