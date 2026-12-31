package io.concordsurge.scripting.model

import kotlinx.serialization.Serializable

@Serializable
enum class ScriptType(val label: String, val extension: String, val isTsx: Boolean) {
    SCRIPTING_TSX("Scripting TSX", "tsx", true),
    EGERN_JS("Egern JS", "js", false),
}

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
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val stats: ScriptRunStats = ScriptRunStats(),
)

@Serializable
data class WidgetInstanceConfig(
    val appWidgetId: Int,
    val scriptId: String,
    val parameter: String = "",
    val refreshIntervalMinutes: Long = 30L,
    val lastRenderedJson: String? = null,
    val updatedAtMs: Long = 0L,
)
