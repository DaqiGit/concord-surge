package io.concordsurge.scripting.jni

import android.content.Context
import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.scripting.model.ScriptExecutionResult
import io.concordsurge.scripting.model.ScriptRunStats
import io.concordsurge.scripting.model.ScriptType
import io.concordsurge.scripting.model.TranspileResponse
import io.concordsurge.scripting.model.WidgetFamily
import io.concordsurge.scripting.storage.ScriptRepository
import io.concordsurge.scripting.storage.TranspileException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * High-level orchestrator combining SHA-256 transpilation caching, QuickJS-NG ephemeral execution,
 * host API dispatch, and run telemetry persistence.
 */
class ScriptExecutionEngine(
    private val context: Context?,
    private val repository: ScriptRepository,
    private val concordHost: ConcordScriptingHost = ScriptingHostRegistry.get(),
    private val onReloadAllWidgets: () -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun runScriptById(
        scriptId: String,
        parameter: String? = null,
        family: WidgetFamily = WidgetFamily.MEDIUM,
        envOverrides: Map<String, String> = emptyMap(),
        maxMemoryBytes: Long = DEFAULT_MAX_MEMORY_BYTES,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): ScriptExecutionResult = withContext(Dispatchers.IO) {
        val record = repository.getScript(scriptId)
            ?: return@withContext ScriptExecutionResult(
                ok = false,
                error = "Script '$scriptId' not found",
            )
        val source = repository.readSource(scriptId)
        val effectiveParam = parameter ?: record.defaultParameter
        val mergedEnv = linkedMapOf<String, String>().apply {
            record.envSchema.forEach { field ->
                if (field.defaultValue.isNotEmpty()) put(field.key, field.defaultValue)
            }
            putAll(record.envValues)
            envOverrides.forEach { (k, v) -> if (v.isNotEmpty() || !containsKey(k)) put(k, v) }
        }
        runSource(
            scriptId = record.id,
            scriptName = record.name,
            source = source,
            type = record.type,
            parameter = effectiveParam,
            env = mergedEnv,
            family = family,
            maxMemoryBytes = maxMemoryBytes,
            timeoutMs = timeoutMs,
            persistStats = true,
        )
    }

    suspend fun runSource(
        scriptId: String,
        scriptName: String,
        source: String,
        type: ScriptType,
        parameter: String = "",
        env: Map<String, String> = emptyMap(),
        family: WidgetFamily = WidgetFamily.MEDIUM,
        maxMemoryBytes: Long = DEFAULT_MAX_MEMORY_BYTES,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        persistStats: Boolean = true,
    ): ScriptExecutionResult = withContext(Dispatchers.IO) {
        if (!ScriptingNative.ensureLoaded()) {
            val err = ScriptingNative.getLoadError()?.message ?: "libconcord_scripting.so failed to load"
            return@withContext ScriptExecutionResult(ok = false, error = err)
        }

        val compiledResult = repository.getOrCompile(scriptId, source, type.isTsx) { src, isTsx ->
            val raw = ScriptingNative.nativeTranspile(src, isTsx)
            runCatching { json.decodeFromString<TranspileResponse>(raw) }.getOrElse { e ->
                TranspileResponse(ok = false, error = "Invalid transpiler output: ${e.message}")
            }
        }

        val artifact = compiledResult.getOrElse { ex ->
            val te = ex as? TranspileException
            val failResult = ScriptExecutionResult(
                ok = false,
                error = te?.message ?: ex.message ?: "Transpile error",
                errorLine = te?.line,
                errorColumn = te?.column,
                compileMs = te?.compileMs ?: 0.0,
            )
            if (persistStats) {
                recordStats(scriptId, failResult)
            }
            return@withContext failResult
        }

        val sandbox = repository.fileSandbox(scriptId)
        val dispatcher = ScriptHostDispatcher(
            context = context,
            scriptId = scriptId,
            storageStore = repository.storageStore,
            fileSandbox = sandbox,
            concordHost = concordHost,
            onReloadAllWidgets = onReloadAllWidgets,
        )

        val contextJson = buildJsonObject {
            put("scriptId", scriptId)
            put("scriptName", scriptName)
            put("scriptDirectory", sandbox.sandboxRoot.absolutePath)
            put("parameter", parameter)
            put(
                "env",
                buildJsonObject {
                    env.forEach { (k, v) -> put(k, v) }
                },
            )
            put("family", family.wireName)
            put(
                "displaySize",
                buildJsonObject {
                    val (w, h) = when (family) {
                        WidgetFamily.SMALL -> 155 to 155
                        WidgetFamily.MEDIUM -> 329 to 155
                        WidgetFamily.LARGE -> 329 to 345
                    }
                    put("width", w)
                    put("height", h)
                },
            )
            put("device", ScriptHostDispatcher.buildDeviceInfoJson(context))
        }.toString()

        val rawResult = ScriptingNative.nativeExecute(
            compiledJs = artifact.compiledJs,
            contextJson = contextJson,
            maxMemoryBytes = maxMemoryBytes,
            timeoutMs = timeoutMs,
            hostBridge = dispatcher,
        )

        val parsed = runCatching {
            json.decodeFromString<ScriptExecutionResult>(rawResult)
        }.getOrElse { e ->
            ScriptExecutionResult(ok = false, error = "Failed to decode runtime result: ${e.message}")
        }

        val finalResult = parsed.copy(
            compileMs = artifact.compileMs,
            cacheHit = artifact.cacheHit,
        )

        if (persistStats) {
            recordStats(scriptId, finalResult)
        }
        finalResult
    }

    private fun recordStats(scriptId: String, result: ScriptExecutionResult) {
        repository.updateRunStats(
            scriptId,
            ScriptRunStats(
                lastRunAtMs = System.currentTimeMillis(),
                lastCompileMs = result.compileMs,
                lastRunMs = result.runMs,
                lastPeakMemoryBytes = result.peakMemoryBytes,
                lastCacheHit = result.cacheHit,
                lastOk = result.ok,
                lastError = result.error,
            ),
        )
    }

    companion object {
        const val DEFAULT_MAX_MEMORY_BYTES: Long = 16L * 1024L * 1024L
        const val DEFAULT_TIMEOUT_MS: Long = 5_000L
    }
}
